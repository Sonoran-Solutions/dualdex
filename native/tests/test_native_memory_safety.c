/*
 * ROM-free, core-free host tests for native memory safety:
 *   - gba_memory_map descriptor offset semantics (libretro `offset` indexes the backing buffer,
 *     `len` bounds the guest window) and address-space tags;
 *   - fail-closed memory-map capture (capacity overflow never publishes a partial map);
 *   - system/core identity, memory capabilities, and the GBA-only mGBA EWRAM size workaround;
 *   - physical GB/GBC WRAM bank reads and their system/bank/window gating;
 *   - video frame geometry validation, ingestion and copy bounds;
 *   - whole sessions against a fake in-process core: a Game Boy ROM misnamed `.bin`, serialize-size
 *     bookkeeping before a battery load, RTC size, and frame withdrawal on unload;
 *   - consecutive DS games on a core that keeps battery state across retro_unload_game, and both values
 *     of need_fullpath;
 *   - switching between that core and a fake DS core, confirmation and bounds of DS main RAM, ROM
 *     path validation, and DS touch, microphone and lid input.
 *
 * Nothing here dlopens a real core or loads a real ROM; every buffer is synthetic.
 */
#include "gba_memory_map.h"
#include "libretro.h"
#include "libretro_host.h"

#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

static int g_failures = 0;
static int g_checks = 0;

#define CHECK(cond, msg) do { \
    g_checks++; \
    if (!(cond)) { \
        g_failures++; \
        fprintf(stderr, "FAIL %s:%d: %s (%s)\n", __FILE__, __LINE__, msg, #cond); \
    } \
} while (0)

// ---------------------------------------------------------------------------
// 1. Non-zero descriptor offset (mGBA GB WRAM bank 1)
// ---------------------------------------------------------------------------
static void test_gb_wram_bank1_offset(void) {
    static uint8_t wram[0x2000];  // 8 KiB DMG WRAM: bank 0 at [0,0x1000), bank 1 at [0x1000,0x2000)
    for (size_t i = 0; i < sizeof(wram); i++) wram[i] = (uint8_t)((i * 7u) ^ (i >> 8));

    DualDexGbaRegionTable t;
    gba_memory_map_clear(&t);
    CHECK(gba_memory_map_add(&t, wram, 0xC000u, 0x1000u, 0, 0, 0, 0), "bank 0 accepted");
    CHECK(gba_memory_map_add(&t, wram, 0xD000u, 0x1000u, 0, 0, 0x1000u, 0), "bank 1 (offset 0x1000) accepted");

    uint8_t b = 0;
    CHECK(gba_memory_map_read(&t, 0xD000u, &b, 1) && b == wram[0x1000], "0xD000 -> wram[0x1000]");
    CHECK(gba_memory_map_read(&t, 0xD555u, &b, 1) && b == wram[0x1555], "0xD555 -> wram[0x1555]");
    CHECK(gba_memory_map_read(&t, 0xDFFFu, &b, 1) && b == wram[0x1FFF], "0xDFFF -> wram[0x1FFF]");
    CHECK(gba_memory_map_read(&t, 0xC123u, &b, 1) && b == wram[0x0123], "bank 0 unchanged");

    const uint8_t* p = NULL;
    CHECK(gba_memory_map_resolve(&t, 0xD000u, 0x1000u, &p) == wram + 0x1000 && p == wram + 0x1000,
          "whole bank 1 resolves to wram + 0x1000");

    uint8_t two[2] = {0xAA, 0xBB};
    CHECK(!gba_memory_map_read(&t, 0xE000u, &b, 1), "0xE000 (past bank 1 window) rejected");
    CHECK(!gba_memory_map_read(&t, 0xDFFFu, two, 2), "0xDFFF len 2 crosses window end: rejected");
    CHECK(two[0] == 0xAA && two[1] == 0xBB, "rejected read leaves output untouched");
    CHECK(!gba_memory_map_read(&t, 0xCFFFu, two, 2), "no cross-region stitching across banks");
}

// ---------------------------------------------------------------------------
// 2. Boundaries, overflow, tags, select/disconnect
// ---------------------------------------------------------------------------
static void test_resolve_boundaries_and_tags(void) {
    static uint8_t buf[0x100];
    for (size_t i = 0; i < sizeof(buf); i++) buf[i] = (uint8_t)i;
    uint8_t b = 0;

    DualDexGbaRegionTable t;
    gba_memory_map_clear(&t);
    CHECK(gba_memory_map_add_tagged(&t, buf, 0x02000000u, 0x10u, 0, 0, 0, 0, DUALDEX_ADDR_SPACE_FIXED),
          "fixed region accepted");
    CHECK(gba_memory_map_read(&t, 0x0200000Fu, &b, 1) && b == 0x0F, "last byte (delta == len-1) readable");
    CHECK(!gba_memory_map_read(&t, 0x02000010u, &b, 1), "delta == len rejected");
    uint8_t four[4];
    CHECK(gba_memory_map_read(&t, 0x0200000Cu, four, 4), "exact-fit tail read accepted");
    CHECK(!gba_memory_map_read(&t, 0x0200000Du, four, 4), "length > len - delta rejected");
    CHECK(!gba_memory_map_read(&t, 0x01FFFFFFu, &b, 1), "below start rejected");

    // offset + delta overflowing 32 bits must be rejected, never wrapped into the buffer.
    DualDexGbaRegionTable ov;
    gba_memory_map_clear(&ov);
    CHECK(gba_memory_map_add(&ov, buf, 0x1000u, 0x100u, 0, 0, 0xFFFFFFF0u, 0), "huge-offset region stored");
    CHECK(gba_memory_map_resolve(&ov, 0x1000u + 0x20u, 1, NULL) == NULL, "offset 0xFFFFFFF0 + delta 0x20 rejected");
    // delta 0 alone fits, but the multi-byte slice end offset + delta + length passes 32 bits.
    CHECK(gba_memory_map_resolve(&ov, 0x1000u, 0x20u, NULL) == NULL, "offset + delta + length past 32 bits rejected");
    CHECK(gba_memory_map_resolve(&ov, 0x1008u, 0x10u, NULL) == NULL, "offset + delta 8 + length 0x10 past 32 bits rejected");

    // A slice whose full backing range fits cleanly resolves exactly.
    DualDexGbaRegionTable fit;
    gba_memory_map_clear(&fit);
    CHECK(gba_memory_map_add(&fit, buf, 0x1000u, 0x80u, 0, 0, 0x80u, 0), "offset 0x80 region stored");
    CHECK(gba_memory_map_resolve(&fit, 0x1000u, 0x80u, NULL) == buf + 0x80, "offset + delta + length == buffer end resolves");
    CHECK(gba_memory_map_resolve(&fit, 0x1010u, 0x70u, NULL) == buf + 0x90, "tail slice resolves");
    CHECK(gba_memory_map_resolve(&fit, 0x1010u, 0x71u, NULL) == NULL, "tail slice one byte over rejected");

    // 32-bit guest wrap rejection and NULL/zero rejection are unchanged.
    CHECK(gba_memory_map_resolve(&t, 0xFFFFFFFFu, 2, NULL) == NULL, "32-bit wrap rejected");
    CHECK(gba_memory_map_resolve(&t, 1u, 0xFFFFFFFFu, NULL) == NULL, "address 1 + full 32-bit length rejected");
    CHECK(gba_memory_map_resolve(&t, 0x02000000u, 0, NULL) == NULL, "zero length rejected");
    CHECK(gba_memory_map_resolve(NULL, 0x02000000u, 1, NULL) == NULL, "NULL table rejected");
    CHECK(!gba_memory_map_add(&t, NULL, 0, 1, 0, 0, 0, 0), "NULL base rejected");
    CHECK(!gba_memory_map_add(&t, buf, 0, 0, 0, 0, 0, 0), "zero length region rejected");

    // select/disconnect behaviour preserved.
    DualDexGbaRegionTable sel;
    gba_memory_map_clear(&sel);
    CHECK(gba_memory_map_add(&sel, buf, 0x03000000u, 0x100u, 0xFF000000u, 0x00FFFF00u, 0, 0), "select/disconnect region");
    CHECK(gba_memory_map_read(&sel, 0x03001234u, &b, 1) && b == 0x34, "disconnect bits masked before translation");
    CHECK(!gba_memory_map_read(&sel, 0x02000034u, &b, 1), "select mismatch rejected");

    // Tags round-trip; the legacy add() defaults to UNKNOWN.
    DualDexGbaRegionTable tags;
    gba_memory_map_clear(&tags);
    CHECK(gba_memory_map_add(&tags, buf, 0x0000u, 0x10u, 0, 0, 0, 0), "legacy add");
    CHECK(gba_memory_map_add_tagged(&tags, buf, 0x1000u, 0x10u, 0, 0, 0, 0, DUALDEX_ADDR_SPACE_FIXED), "fixed");
    CHECK(gba_memory_map_add_tagged(&tags, buf, 0x2000u, 0x10u, 0, 0, 0x10u, 0, DUALDEX_ADDR_SPACE_PHYSICAL_BANK), "bank");
    CHECK(gba_memory_map_add_tagged(&tags, buf, 0x3000u, 0x10u, 0, 0, 0, 0, DUALDEX_ADDR_SPACE_SWITCHED_WINDOW), "window");
    DualDexSystemRegion r;
    CHECK(gba_memory_map_get(&tags, 0, &r) && r.address_space == DUALDEX_ADDR_SPACE_UNKNOWN, "legacy add is UNKNOWN");
    CHECK(gba_memory_map_get(&tags, 1, &r) && r.address_space == DUALDEX_ADDR_SPACE_FIXED, "FIXED tag stored");
    CHECK(gba_memory_map_get(&tags, 2, &r) && r.address_space == DUALDEX_ADDR_SPACE_PHYSICAL_BANK, "PHYSICAL_BANK tag stored");
    CHECK(gba_memory_map_get(&tags, 3, &r) && r.address_space == DUALDEX_ADDR_SPACE_SWITCHED_WINDOW, "SWITCHED_WINDOW tag stored");

    // Inference from descriptor geometry.
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GBA, 0x02000000u, 0) == DUALDEX_ADDR_SPACE_FIXED, "GBA EWRAM fixed");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GBA, 0x03000000u, 0) == DUALDEX_ADDR_SPACE_FIXED, "GBA IWRAM fixed");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GB, 0xD000u, 0x1000u) == DUALDEX_ADDR_SPACE_PHYSICAL_BANK, "GB bank 1 physical");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GBC, 0xD000u, 0) == DUALDEX_ADDR_SPACE_SWITCHED_WINDOW, "GBC D000 window switched");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GBC, 0x4000u, 0) == DUALDEX_ADDR_SPACE_SWITCHED_WINDOW, "MBC ROM window switched");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GB, 0xC000u, 0) == DUALDEX_ADDR_SPACE_FIXED, "GB WRAM0 fixed");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_GBC, 0x10000u, 0x2000u) == DUALDEX_ADDR_SPACE_PHYSICAL_BANK, "beyond 16-bit bus physical");
    CHECK(libretro_host_infer_address_space(DUALDEX_SYSTEM_NDS, 0x02000000u, 0) == DUALDEX_ADDR_SPACE_UNKNOWN, "NDS unclassified");
}

// ---------------------------------------------------------------------------
// 3. Fail-closed memory-map capture
// ---------------------------------------------------------------------------
static void test_capture_fail_closed(void) {
    static uint8_t ram[DUALDEX_GBA_REGION_CAPACITY + 2][0x100];
    struct retro_memory_descriptor descs[DUALDEX_GBA_REGION_CAPACITY + 4];
    memset(descs, 0, sizeof(descs));
    for (unsigned i = 0; i < DUALDEX_GBA_REGION_CAPACITY + 1; i++) {
        ram[i][0] = (uint8_t)(0x40 + i);
        descs[i].ptr = ram[i];
        descs[i].start = 0x02000000u + i * 0x1000u;
        descs[i].len = 0x100;
    }
    struct retro_memory_map mmap = { descs, DUALDEX_GBA_REGION_CAPACITY + 1 };

    DualDexGbaRegionTable t;
    CHECK(!libretro_host_capture_memory_map_table(&mmap, DUALDEX_SYSTEM_GBA, &t), "capacity overflow fails");
    CHECK(gba_memory_map_count(&t) == 0, "overflow leaves the table empty (no partial map)");
    uint8_t b = 0;
    CHECK(!gba_memory_map_read(&t, 0x02000000u, &b, 1), "no read succeeds after overflow");

    // Exactly capacity mappable descriptors plus unmappable ones (NULL ptr / zero len) succeed.
    struct retro_memory_descriptor mixed[DUALDEX_GBA_REGION_CAPACITY + 2];
    memcpy(mixed, descs, sizeof(struct retro_memory_descriptor) * DUALDEX_GBA_REGION_CAPACITY);
    memset(&mixed[DUALDEX_GBA_REGION_CAPACITY], 0, sizeof(mixed[0]) * 2);
    mixed[DUALDEX_GBA_REGION_CAPACITY].start = 0x0E000000u;      // NULL ptr: open bus
    mixed[DUALDEX_GBA_REGION_CAPACITY].len = 0x10000;
    mixed[DUALDEX_GBA_REGION_CAPACITY + 1].ptr = ram[DUALDEX_GBA_REGION_CAPACITY + 1];
    mixed[DUALDEX_GBA_REGION_CAPACITY + 1].start = 0x05000000u;  // zero len
    struct retro_memory_map ok_map = { mixed, DUALDEX_GBA_REGION_CAPACITY + 2 };
    CHECK(libretro_host_capture_memory_map_table(&ok_map, DUALDEX_SYSTEM_GBA, &t), "unmappable descriptors skipped");
    CHECK(gba_memory_map_count(&t) == DUALDEX_GBA_REGION_CAPACITY, "all mappable descriptors kept");
    CHECK(gba_memory_map_read(&t, 0x02003000u, &b, 1) && b == 0x43, "captured region readable");
    DualDexGbaRegion r;
    CHECK(gba_memory_map_get(&t, 0, &r) && r.address_space == DUALDEX_ADDR_SPACE_FIXED, "GBA capture tagged FIXED");

    // Unrepresentable (> 32-bit) geometry fails closed instead of being clamped.
#if SIZE_MAX > 0xFFFFFFFFu
    {
        struct retro_memory_descriptor big = {0};
        big.ptr = ram[0];
        big.start = 0x02000000u;
        big.len = (size_t)0xFFFFFFFFu + 1u;
        struct retro_memory_map big_map = { &big, 1 };
        CHECK(!libretro_host_capture_memory_map_table(&big_map, DUALDEX_SYSTEM_GBA, &t), "len > 32 bits fails");
        CHECK(gba_memory_map_count(&t) == 0, "len > 32 bits leaves table empty");
        big.len = 0x100;
        big.offset = (size_t)0xFFFFFFFFu + 1u;
        CHECK(!libretro_host_capture_memory_map_table(&big_map, DUALDEX_SYSTEM_GBA, &t), "offset > 32 bits fails");
    }
#endif

    // GB bank-1 descriptor captured with a PHYSICAL_BANK tag and correct bytes.
    static uint8_t wram[0x2000];
    wram[0x1555] = 0x99;
    struct retro_memory_descriptor gb[2];
    memset(gb, 0, sizeof(gb));
    gb[0].ptr = wram; gb[0].start = 0xC000; gb[0].len = 0x1000;
    gb[1].ptr = wram; gb[1].start = 0xD000; gb[1].len = 0x1000; gb[1].offset = 0x1000;
    struct retro_memory_map gb_map = { gb, 2 };
    CHECK(libretro_host_capture_memory_map_table(&gb_map, DUALDEX_SYSTEM_GB, &t), "GB map captured");
    CHECK(gba_memory_map_get(&t, 1, &r) && r.address_space == DUALDEX_ADDR_SPACE_PHYSICAL_BANK, "GB bank 1 tagged PHYSICAL_BANK");
    CHECK(gba_memory_map_get(&t, 0, &r) && r.address_space == DUALDEX_ADDR_SPACE_FIXED, "GB bank 0 tagged FIXED");
    CHECK(gba_memory_map_read(&t, 0xD555u, &b, 1) && b == 0x99, "captured GB bank 1 reads wram[0x1555]");

    // Published host table: a good map is visible, then an overflowing map clears it entirely.
    libretro_host_set_active_system(DUALDEX_SYSTEM_GBA);
    CHECK(libretro_host_capture_memory_map(&ok_map), "publish good map");
    CHECK(libretro_host_get_gba_region_count() == DUALDEX_GBA_REGION_CAPACITY, "published count");
    CHECK(libretro_host_read_gba_address(0x02003000u, &b, 1) && b == 0x43, "published map readable");
    DualDexGbaMemoryRegion hr;
    CHECK(libretro_host_get_gba_region(0, &hr) && hr.address_space == DUALDEX_ADDR_SPACE_FIXED, "host region tag mirrored");

    // GBA address reads are gated on the active system alone, with or without a loaded game.
    libretro_host_set_active_system(DUALDEX_SYSTEM_GB);
    b = 0;
    CHECK(!libretro_host_read_gba_address(0x02003000u, &b, 1) && b == 0, "GB active: GBA read fails closed");
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
    CHECK(!libretro_host_read_gba_address(0x02003000u, &b, 1) && b == 0, "UNKNOWN active: GBA read fails closed");
    libretro_host_set_active_system(DUALDEX_SYSTEM_GBA);
    CHECK(libretro_host_read_gba_address(0x02003000u, &b, 1) && b == 0x43, "GBA active: GBA read succeeds");
    CHECK(!libretro_host_capture_memory_map(&mmap), "publish overflowing map fails");
    CHECK(libretro_host_get_gba_region_count() == 0, "overflow clears the published table");
    CHECK(!libretro_host_read_gba_address(0x02003000u, &b, 1), "no stale read after overflow");
    CHECK(!libretro_host_capture_memory_map(NULL), "NULL map clears");
    CHECK(libretro_host_get_gba_region_count() == 0, "NULL map leaves table empty");
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
}

// ---------------------------------------------------------------------------
// 4. System / core identity, capabilities, EWRAM size
// ---------------------------------------------------------------------------
static void test_identity_and_capabilities(void) {
    CHECK(libretro_host_detect_system_from_path("/roms/fire.gba") == DUALDEX_SYSTEM_GBA, ".gba");
    CHECK(libretro_host_detect_system_from_path("/roms/red.gb") == DUALDEX_SYSTEM_GB, ".gb");
    CHECK(libretro_host_detect_system_from_path("/roms/crystal.gbc") == DUALDEX_SYSTEM_GBC, ".gbc");
    CHECK(libretro_host_detect_system_from_path("/roms/plat.nds") == DUALDEX_SYSTEM_NDS, ".nds");
    CHECK(libretro_host_detect_system_from_path("EMERALD.GBA") == DUALDEX_SYSTEM_GBA, ".GBA");
    CHECK(libretro_host_detect_system_from_path("GOLD.GBC") == DUALDEX_SYSTEM_GBC, ".GBC");
    CHECK(libretro_host_detect_system_from_path("BLUE.Gb") == DUALDEX_SYSTEM_GB, ".Gb");
    CHECK(libretro_host_detect_system_from_path("/roms/game.zip") == DUALDEX_SYSTEM_UNKNOWN, "unknown ext");
    CHECK(libretro_host_detect_system_from_path("/roms.gba/noext") == DUALDEX_SYSTEM_UNKNOWN, "dir ext ignored");
    CHECK(libretro_host_detect_system_from_path("/roms/.gba") == DUALDEX_SYSTEM_UNKNOWN, "dotfile has no ext");
    CHECK(libretro_host_detect_system_from_path("/roms/x.gbax") == DUALDEX_SYSTEM_UNKNOWN, "suffix must match exactly");
    CHECK(libretro_host_detect_system_from_path(NULL) == DUALDEX_SYSTEM_UNKNOWN, "NULL path");

    CHECK(libretro_host_detect_core_from_name("mgba") == DUALDEX_CORE_MGBA, "mgba");
    CHECK(libretro_host_detect_core_from_name("mGBA") == DUALDEX_CORE_MGBA, "mGBA");
    CHECK(libretro_host_detect_core_from_name("libmgba_libretro.so") == DUALDEX_CORE_MGBA, "libmgba_libretro.so");
    CHECK(libretro_host_detect_core_from_name("melonds") == DUALDEX_CORE_OTHER, "melonds");
    CHECK(libretro_host_detect_core_from_name("melonDS DS") == DUALDEX_CORE_MELONDSDS, "melonDS DS");
    CHECK(libretro_host_detect_core_from_name("libmelondsds_libretro.so") == DUALDEX_CORE_MELONDSDS, "melondsds library");
    CHECK(libretro_host_detect_core_from_name(NULL) == DUALDEX_CORE_UNKNOWN, "NULL core");
    CHECK(libretro_host_detect_core_from_name("") == DUALDEX_CORE_UNKNOWN, "empty core");

    DualDexMemoryCapabilities c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA);
    CHECK(c.system_id == DUALDEX_SYSTEM_GBA && c.core_id == DUALDEX_CORE_MGBA, "GBA ids");
    CHECK(c.supports_gba_ewram_direct && c.supports_gba_address_map && !c.supports_gb_wram_banks, "GBA flags");
    CHECK(c.expected_system_ram_bytes == 0x40000 && c.apply_mgba_gba_ewram_size_workaround, "GBA+mGBA workaround");
    c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_OTHER);
    CHECK(!c.apply_mgba_gba_ewram_size_workaround && c.supports_gba_address_map, "GBA+other: no workaround");
    c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_GB, DUALDEX_CORE_MGBA);
    CHECK(!c.supports_gba_ewram_direct && !c.supports_gba_address_map && c.supports_gb_wram_banks, "GB flags");
    CHECK(c.expected_system_ram_bytes == 0x2000 && !c.apply_mgba_gba_ewram_size_workaround, "GB size");
    c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_GBC, DUALDEX_CORE_MGBA);
    CHECK(c.expected_system_ram_bytes == 0x8000 && c.supports_gb_wram_banks && !c.supports_gba_address_map, "GBC");
    c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_NDS, DUALDEX_CORE_OTHER);
    CHECK(c.expected_system_ram_bytes == 0x400000 && !c.supports_gba_ewram_direct && !c.supports_gb_wram_banks, "NDS");
    CHECK(c.supports_nds_main_ram, "NDS main RAM");
    CHECK(!libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA).supports_nds_main_ram, "GBA has no DS main RAM");
    c = libretro_host_get_memory_capabilities_for(DUALDEX_SYSTEM_UNKNOWN, DUALDEX_CORE_MGBA);
    CHECK(c.expected_system_ram_bytes == 0 && !c.supports_gba_ewram_direct && !c.supports_gba_address_map &&
          !c.apply_mgba_gba_ewram_size_workaround, "UNKNOWN");
    c = libretro_host_get_memory_capabilities_for((DualDexSystemId)99, DUALDEX_CORE_MGBA);
    CHECK(c.system_id == DUALDEX_SYSTEM_UNKNOWN && !c.supports_gba_address_map, "out-of-range system is UNKNOWN");

    static uint8_t ram[16];
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA, ram, 0x8000, ram) == 0x40000, "GBA+mGBA 32K -> 256K");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA, ram, 0x40000, ram) == 0x40000, "GBA+mGBA 256K kept");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA, ram, 0x8000, NULL) == 0, "GBA+mGBA without mapped EWRAM refused");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA, ram, 0x8000, ram + 1) == 0, "a different mapped block refused");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_OTHER, ram, 0x8000, NULL) == 0x8000, "GBA+other not clamped");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GB, DUALDEX_CORE_MGBA, ram, 0x8000, ram) == 0, "GB refused (no 8x OOB)");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBC, DUALDEX_CORE_MGBA, ram, 0x8000, ram) == 0, "GBC refused");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_NDS, DUALDEX_CORE_OTHER, ram, 0x400000, ram) == 0, "NDS refused");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_UNKNOWN, DUALDEX_CORE_MGBA, ram, 0x8000, ram) == 0, "UNKNOWN refused");
    CHECK(libretro_host_effective_ewram_size(DUALDEX_SYSTEM_GBA, DUALDEX_CORE_MGBA, NULL, 0x8000, NULL) == 0, "NULL ptr refused");

    // Active-system tracking and the no-core EWRAM path.
    CHECK(libretro_host_get_active_system() == DUALDEX_SYSTEM_UNKNOWN, "initially UNKNOWN");
    libretro_host_set_active_system(DUALDEX_SYSTEM_GBC);
    CHECK(libretro_host_get_active_system() == DUALDEX_SYSTEM_GBC, "set active system");
    CHECK(libretro_host_get_memory_capabilities().system_id == DUALDEX_SYSTEM_GBC, "active caps follow system");
    size_t sz = 123;
    CHECK(libretro_host_get_ewram(&sz) == NULL && sz == 0, "no core loaded: EWRAM refused, size 0");
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);
}

// ---------------------------------------------------------------------------
// 5. Video frame validation, ingestion and copy bounds
// ---------------------------------------------------------------------------
static void expect_frame(unsigned w, unsigned h, size_t pitch, int fmt, const char* msg) {
    EmulatorVideoFrame f;
    CHECK(libretro_host_get_video_frame(&f), msg);
    CHECK(f.width == w && f.height == h && f.pitch == pitch && f.pixel_format == fmt, msg);
}

static void test_video_frames(void) {
    const size_t cap = DUALDEX_VIDEO_FRAME_CAPACITY_BYTES;
    size_t row = 99, total = 99;

    CHECK(libretro_host_validate_video_frame(240, 160, 480, RETRO_PIXEL_FORMAT_RGB565, cap, &row, &total) &&
          row == 480 && total == 480u * 160u, "GBA 240x160 RGB565");
    CHECK(libretro_host_validate_video_frame(160, 144, 640, RETRO_PIXEL_FORMAT_XRGB8888, cap, &row, &total) &&
          row == 640 && total == 640u * 144u, "GB 160x144 XRGB8888");
    CHECK(libretro_host_validate_video_frame(256, 384, 1024, RETRO_PIXEL_FORMAT_XRGB8888, cap, &row, &total) &&
          total == 1024u * 384u, "DS 256x384 XRGB8888");
    CHECK(libretro_host_validate_video_frame(2048, 1024, 8192, RETRO_PIXEL_FORMAT_XRGB8888, cap, &row, &total) &&
          total == cap, "exact-capacity 2048x1024 XRGB8888");
    CHECK(libretro_host_validate_video_frame(240, 160, 512, RETRO_PIXEL_FORMAT_0RGB1555, cap, &row, &total) &&
          row == 480, "0RGB1555 with padded pitch");
    CHECK(!libretro_host_validate_video_frame(2049, 1024, 8196, RETRO_PIXEL_FORMAT_XRGB8888, cap, &row, &total) &&
          row == 0 && total == 0, "2049x1024 XRGB8888 rejected");
    CHECK(!libretro_host_validate_video_frame(2048, 2049, 4096, RETRO_PIXEL_FORMAT_RGB565, cap, NULL, NULL), "2048x2049 RGB565 rejected");
    CHECK(!libretro_host_validate_video_frame(0x80000000u, 4, SIZE_MAX, RETRO_PIXEL_FORMAT_XRGB8888, cap, NULL, NULL), "0x80000000x4 overflow rejected");
    // Even with an unbounded capacity, width * bpp * height overflowing size_t is rejected.
    CHECK(!libretro_host_validate_video_frame(UINT32_MAX, UINT32_MAX, SIZE_MAX, RETRO_PIXEL_FORMAT_XRGB8888, SIZE_MAX, NULL, NULL),
          "UINT32_MAX x UINT32_MAX x 4 overflow rejected");
    CHECK(!libretro_host_validate_video_frame(240, 160, 479, RETRO_PIXEL_FORMAT_RGB565, cap, NULL, NULL), "undersized pitch rejected");
    CHECK(!libretro_host_validate_video_frame(0, 160, 480, RETRO_PIXEL_FORMAT_RGB565, cap, NULL, NULL), "zero width rejected");
    CHECK(!libretro_host_validate_video_frame(240, 0, 480, RETRO_PIXEL_FORMAT_RGB565, cap, NULL, NULL), "zero height rejected");
    CHECK(!libretro_host_validate_video_frame(240, 160, 960, 3, cap, NULL, NULL), "invalid pixel format rejected");
    CHECK(!libretro_host_validate_video_frame(240, 160, 960, RETRO_PIXEL_FORMAT_UNKNOWN, cap, NULL, NULL), "UNKNOWN format rejected");

    // Ingest a padded-pitch GBA frame and verify exact packed pixels.
    const size_t src_pitch = 512;  // 240*2 = 480 bytes of pixels + 32 bytes padding
    uint8_t* src = malloc(src_pitch * 160);
    uint8_t* dst = malloc(cap);
    uint8_t* big = calloc(1, 4u * 1024u * 1024u);
    CHECK(src && dst && big, "allocations");
    if (!src || !dst || !big) { free(src); free(dst); free(big); return; }
    for (size_t y = 0; y < 160; y++)
        for (size_t x = 0; x < src_pitch; x++) src[y * src_pitch + x] = (uint8_t)(x < 480 ? (x + y * 3) : 0xEE);

    CHECK(libretro_host_ingest_video_frame(src, 240, 160, src_pitch, RETRO_PIXEL_FORMAT_RGB565), "ingest GBA frame");
    expect_frame(240, 160, 480, RETRO_PIXEL_FORMAT_RGB565, "GBA frame metadata packed");
    unsigned w = 0, h = 0; size_t pitch = 0; int fmt = -1;
    CHECK(libretro_host_copy_video_frame(dst, cap, &w, &h, &pitch, &fmt) &&
          w == 240 && h == 160 && pitch == 480 && fmt == RETRO_PIXEL_FORMAT_RGB565, "copy GBA frame");
    bool exact = true;
    for (size_t y = 0; y < 160 && exact; y++)
        for (size_t x = 0; x < 480; x++)
            if (dst[y * 480 + x] != (uint8_t)(x + y * 3)) { exact = false; break; }
    CHECK(exact, "copied pixels are exact and padding stripped");

    // Fail-closed copy: undersized destination returns false and leaves outputs untouched.
    memset(dst, 0x5A, 16);
    w = 7; h = 7; pitch = 7; fmt = 7;
    CHECK(!libretro_host_copy_video_frame(dst, 480u * 160u - 1u, &w, &h, &pitch, &fmt), "undersized dst rejected");
    CHECK(w == 7 && h == 7 && pitch == 7 && fmt == 7 && dst[0] == 0x5A, "no partial copy or metadata on reject");
    CHECK(libretro_host_copy_video_frame(dst, 480u * 160u, &w, &h, &pitch, &fmt), "exact-size dst accepted");

    // GB and DS frames are accepted with exact geometry.
    CHECK(libretro_host_ingest_video_frame(big, 160, 144, 640, RETRO_PIXEL_FORMAT_XRGB8888), "ingest GB frame");
    expect_frame(160, 144, 640, RETRO_PIXEL_FORMAT_XRGB8888, "GB frame metadata");
    big[1024 * 383 + 1023] = 0x7C;
    CHECK(libretro_host_ingest_video_frame(big, 256, 384, 1024, RETRO_PIXEL_FORMAT_XRGB8888), "ingest DS frame");
    expect_frame(256, 384, 1024, RETRO_PIXEL_FORMAT_XRGB8888, "DS frame metadata");
    CHECK(libretro_host_copy_video_frame(dst, cap, &w, &h, &pitch, &fmt) && dst[1024 * 383 + 1023] == 0x7C, "DS last pixel byte");

    // Every invalid frame is rejected whole and leaves the DS frame's metadata intact.
    CHECK(!libretro_host_ingest_video_frame(big, 2049, 1024, 8196, RETRO_PIXEL_FORMAT_XRGB8888), "2049x1024 rejected");
    CHECK(!libretro_host_ingest_video_frame(big, 2048, 2049, 4096, RETRO_PIXEL_FORMAT_RGB565), "2048x2049 RGB565 rejected");
    CHECK(!libretro_host_ingest_video_frame(big, 0x80000000u, 4, SIZE_MAX, RETRO_PIXEL_FORMAT_XRGB8888), "overflow dims rejected");
    CHECK(!libretro_host_ingest_video_frame(big, 240, 160, 100, RETRO_PIXEL_FORMAT_RGB565), "undersized pitch rejected");
    CHECK(!libretro_host_ingest_video_frame(big, 0, 0, 0, RETRO_PIXEL_FORMAT_RGB565), "zero dims rejected");
    CHECK(!libretro_host_ingest_video_frame(big, 240, 160, 480, 3), "invalid format rejected");
    CHECK(!libretro_host_ingest_video_frame(NULL, 240, 160, 480, RETRO_PIXEL_FORMAT_RGB565), "NULL (dupe) not published");
    // height * pitch overflowing size_t is rejected even though the packed pixels would fit.
    const size_t huge_pitches[2] = { SIZE_MAX, (SIZE_MAX / 160u) + 1u };
    for (size_t i = 0; i < 2; i++) {
        CHECK(!libretro_host_validate_video_frame(240, 160, huge_pitches[i], RETRO_PIXEL_FORMAT_RGB565, cap, &row, &total) &&
              row == 0 && total == 0, "validate: height * pitch overflow rejected");
        CHECK(!libretro_host_ingest_video_frame(big, 240, 160, huge_pitches[i], RETRO_PIXEL_FORMAT_RGB565),
              "ingest: height * pitch overflow rejected");
    }
    // The largest non-overflowing span is still a valid wide-stride surface.
    CHECK(libretro_host_validate_video_frame(240, 160, SIZE_MAX / 160u, RETRO_PIXEL_FORMAT_RGB565, cap, &row, &total) &&
          row == 480 && total == 480u * 160u, "validate: height * pitch == SIZE_MAX / 160 * 160 accepted");
    expect_frame(256, 384, 1024, RETRO_PIXEL_FORMAT_XRGB8888, "rejected frames never mutate stored metadata");
    CHECK(libretro_host_copy_video_frame(dst, cap, &w, &h, &pitch, &fmt) &&
          w == 256 && h == 384 && dst[1024 * 383 + 1023] == 0x7C, "previous valid frame still intact");

    free(src);
    free(dst);
    free(big);
}

// Both DS screens stacked, at every internal scale the composer lays out, from a padded core surface.
static void test_scaled_nds_frames(void) {
    for (unsigned scale = 1; scale <= 4; scale++) {
        const unsigned width = 256u * scale, height = 384u * scale;
        const size_t row = width * 4u, src_pitch = row + 64u, total = row * height;
        // Exact sizes, so ASan sees any access past either one.
        uint8_t* src = malloc(src_pitch * height);
        uint8_t* dst = malloc(total);
        CHECK(src && dst, "scaled frame allocations");
        if (src && dst) {
            memset(src, 0xEE, src_pitch * height);
            for (size_t y = 0; y < height; y++) {
                for (size_t x = 0; x < row; x++) src[y * src_pitch + x] = (uint8_t)(x * 5u + y * 3u + (x >> 8) + scale);
            }
            CHECK(libretro_host_ingest_video_frame(src, width, height, src_pitch, RETRO_PIXEL_FORMAT_XRGB8888), "scaled DS frame ingested");
            expect_frame(width, height, row, RETRO_PIXEL_FORMAT_XRGB8888, "scaled DS frame metadata");
            unsigned w = 0, h = 0;
            size_t pitch = 0;
            int fmt = -1;
            CHECK(!libretro_host_copy_video_frame(dst, total - 1u, &w, &h, &pitch, &fmt) && w == 0, "one byte short is refused");
            CHECK(libretro_host_copy_video_frame(dst, total, &w, &h, &pitch, &fmt) && w == width && h == height && pitch == row,
                  "scaled DS frame copied");
            bool exact = true;
            for (size_t y = 0; y < height && exact; y++) exact = memcmp(dst + y * row, src + y * src_pitch, row) == 0;
            CHECK(exact, "every scaled DS pixel arrives");
        }
        free(src);
        free(dst);
    }
}

// ---------------------------------------------------------------------------
// 6. Physical GB/GBC WRAM reads
// ---------------------------------------------------------------------------
static bool wram_byte_is(uint32_t address, uint8_t expected) {
    uint8_t b = (uint8_t)~expected;
    return libretro_host_read_gb_wram(address, &b, 1) && b == expected;
}

static void test_gb_wram_reads(void) {
    static uint8_t wram[0x8000];
    static uint8_t hram[0x7F];
    for (unsigned bank = 0; bank < 8; bank++) memset(wram + bank * 0x1000, 0x10 + (int)bank, 0x1000);
    hram[0] = 0x55;

    struct retro_memory_descriptor d[4];
    memset(d, 0, sizeof(d));
    d[0].ptr = wram; d[0].start = 0xC000; d[0].len = 0x1000;
    d[1].ptr = wram; d[1].start = 0xD000; d[1].len = 0x1000; d[1].offset = 0x1000;
    d[2].ptr = hram; d[2].start = 0xFF80; d[2].len = sizeof(hram);
    d[3].ptr = wram + 0x2000; d[3].start = 0x10000; d[3].len = 0x6000;
    struct retro_memory_map cgb = { d, 4 };
    struct retro_memory_map dmg = { d, 3 };
    uint8_t two[2] = {0xAA, 0xBB};
    uint8_t b = 0;

    libretro_host_set_active_system(DUALDEX_SYSTEM_GBC);
    CHECK(libretro_host_capture_memory_map(&cgb), "CGB map published");
    CHECK(wram_byte_is(0xC000, 0x10) && wram_byte_is(0xCFFF, 0x10), "CGB bank 0");
    CHECK(wram_byte_is(0xD000, 0x11) && wram_byte_is(0xDFFF, 0x11), "CGB physical bank 1");
    for (unsigned bank = 2; bank < 8; bank++) {
        uint32_t base = 0x10000u + (bank - 2u) * 0x1000u;
        CHECK(wram_byte_is(base, (uint8_t)(0x10 + bank)) && wram_byte_is(base + 0xFFFu, (uint8_t)(0x10 + bank)),
              "CGB linear bank 2..7");
    }
    static uint8_t bank_copy[0x1001];
    CHECK(libretro_host_read_gb_wram(0x15000u, bank_copy, 0x1000) && bank_copy[0xFFF] == 0x17, "whole last bank");
    CHECK(!libretro_host_read_gb_wram(0x15000u, bank_copy, 0x1001), "past the last bank rejected");
    CHECK(!libretro_host_read_gb_wram(0xCFFFu, two, 2), "bank 0/1 crossing rejected");
    CHECK(!libretro_host_read_gb_wram(0x10FFFu, two, 2), "bank 2/3 crossing rejected inside one region");
    CHECK(!libretro_host_read_gb_wram(0xC000u, two, SIZE_MAX), "huge length rejected");
    CHECK(!libretro_host_read_gb_wram(0xC000u, two, 0), "zero length rejected");
    CHECK(!libretro_host_read_gb_wram(0xC000u, NULL, 1), "NULL output rejected");
    const uint32_t outside[] = { 0x0000u, 0xBFFFu, 0xE000u, 0xFF80u, 0xFFFFu, 0x16000u, 0x02000000u, 0xFFFFFFFFu };
    for (size_t i = 0; i < sizeof(outside) / sizeof(outside[0]); i++) {
        CHECK(!libretro_host_read_gb_wram(outside[i], two, 1), "non-WRAM address rejected");
    }
    CHECK(two[0] == 0xAA && two[1] == 0xBB, "rejected WRAM reads leave output untouched");
    CHECK(libretro_host_read_gb_address(0xFF80u, &b, 1) && b == 0x55, "HRAM readable as a GB address");
    CHECK(libretro_host_read_gb_address(0xD000u, &b, 1) && b == 0x11, "WRAM readable as a GB address");
    CHECK(!libretro_host_read_gb_address(0x8000u, &b, 1), "unmapped VRAM rejected");
    CHECK(!libretro_host_read_gb_address(0xE000u, &b, 1), "unmapped echo RAM rejected");

    // The GB map stays published while the system changes: only the gate may stop these reads.
    const DualDexSystemId foreign[] = { DUALDEX_SYSTEM_GBA, DUALDEX_SYSTEM_NDS, DUALDEX_SYSTEM_UNKNOWN };
    for (size_t i = 0; i < sizeof(foreign) / sizeof(foreign[0]); i++) {
        libretro_host_set_active_system(foreign[i]);
        CHECK(!libretro_host_read_gb_wram(0xC000u, &b, 1), "WRAM refused outside GB/GBC");
        CHECK(!libretro_host_read_gb_address(0xFF80u, &b, 1), "GB address refused outside GB/GBC");
    }
    libretro_host_set_active_system(DUALDEX_SYSTEM_GB);
    CHECK(!libretro_host_read_gb_wram(0x10000u, &b, 1), "CGB banks refused on a GB session even if mapped");
    CHECK(!libretro_host_read_gb_address(0x10000u, &b, 1), "CGB banks refused as GB addresses too");

    CHECK(libretro_host_capture_memory_map(&dmg), "DMG map published");
    CHECK(wram_byte_is(0xC000, 0x10) && wram_byte_is(0xDFFF, 0x11), "DMG banks 0 and 1");

    // A CGB core that publishes 0xD000 as the live SVBK window must not pass for bank 1.
    struct retro_memory_descriptor window[2];
    memset(window, 0, sizeof(window));
    window[0].ptr = wram; window[0].start = 0xC000; window[0].len = 0x1000;
    window[1].ptr = wram + 0x3000; window[1].start = 0xD000; window[1].len = 0x1000;
    struct retro_memory_map switched = { window, 2 };
    libretro_host_set_active_system(DUALDEX_SYSTEM_GBC);
    CHECK(libretro_host_capture_memory_map(&switched), "switched-window map published");
    CHECK(wram_byte_is(0xC000, 0x10), "bank 0 unaffected");
    CHECK(!libretro_host_read_gb_wram(0xD000u, &b, 1), "switched window rejected as bank 1");

    libretro_host_clear_memory_regions();
    CHECK(!libretro_host_read_gb_wram(0xC000u, &b, 1), "no map: rejected");
    libretro_host_set_active_system(DUALDEX_SYSTEM_UNKNOWN);

    CHECK(!libretro_host_load_rom_for_system("/nonexistent.gbc", DUALDEX_SYSTEM_GBC), "no core: load refused");
    CHECK(libretro_host_get_rtc_size() == 0, "no core: RTC size 0");
}

// ---------------------------------------------------------------------------
// 7. Sessions against a fake core
// ---------------------------------------------------------------------------
// Like the packaged mGBA, the fake picks its hardware from the ROM's contents (first byte), always
// reports 32 KiB of system RAM, and runs its deferred setup (parse battery + RTC, publish the memory
// map) on the first retro_run or serialize-size call and again on retro_reset.
static bool g_need_fullpath = false;  // what both fake cores report

// The first bytes of the ROM, zero padded, from wherever the host has to supply them.
static void read_rom_head(const struct retro_game_info* game, uint8_t head[2]) {
    memset(head, 0, 2);
    CHECK(game->path && game->path[0] == '/', "a core always gets the path");
    CHECK(!g_need_fullpath == (game->data != NULL) && !g_need_fullpath == (game->size != 0), "data unless need_fullpath");
    if (!g_need_fullpath) {
        memcpy(head, game->data, game->size < 2 ? game->size : 2);
        return;
    }
    FILE* f = fopen(game->path, "rb");
    CHECK(f && fread(head, 1, 2, f) > 0, "a need_fullpath core can open the ROM");
    if (f) fclose(f);
}

static struct {
    retro_environment_t env;
    retro_video_refresh_t video;
    bool gba, rtc, setup_done;
    unsigned resets;
    uint8_t parsed_rtc;             // first RTC byte the last setup saw
    uint8_t ewram[0x40000];
    uint8_t wram[0x8000];           // exact size, so ASan sees any read past it
    uint8_t save[0x8000 + 48];
} fake;

static void fake_setup(void) {
    struct retro_memory_descriptor d[2];
    memset(d, 0, sizeof(d));
    if (fake.gba) {
        d[0].ptr = fake.save; d[0].start = 0x03000000; d[0].len = 0x8000; d[0].select = 0xFF000000;
        d[1].ptr = fake.ewram; d[1].start = 0x02000000; d[1].len = 0x40000; d[1].select = 0xFF000000;
    } else {
        d[0].ptr = fake.wram; d[0].start = 0xC000; d[0].len = 0x1000;
        d[1].ptr = fake.wram; d[1].start = 0xD000; d[1].len = 0x1000; d[1].offset = 0x1000;
    }
    struct retro_memory_map map = { d, 2 };
    fake.parsed_rtc = fake.save[0x8000];
    fake.setup_done = true;
    fake.env(RETRO_ENVIRONMENT_SET_MEMORY_MAPS, &map);
}

static void fake_deferred_setup(void) { if (!fake.setup_done) fake_setup(); }

static void fake_noop(void) {}
static unsigned fake_api_version(void) { return 1; }
static void fake_set_environment(retro_environment_t cb) { fake.env = cb; }
static void fake_set_video(retro_video_refresh_t cb) { fake.video = cb; }
static void fake_set_audio(retro_audio_sample_t cb) { (void)cb; }
static void fake_set_audio_batch(retro_audio_sample_batch_t cb) { (void)cb; }
static void fake_set_poll(retro_input_poll_t cb) { (void)cb; }
static void fake_set_input(retro_input_state_t cb) { (void)cb; }
static void fake_set_port(unsigned port, unsigned device) { (void)port; (void)device; }
static void fake_reset(void) { fake.resets++; fake_setup(); }
static void fake_run(void) {
    static const uint16_t pixels[240 * 160];
    fake_deferred_setup();
    unsigned w = fake.gba ? 240 : 160, h = fake.gba ? 160 : 144;
    fake.video(pixels, w, h, w * 2u);
}
static size_t fake_serialize_size(void) { fake_deferred_setup(); return 16; }
static bool fake_serialize(void* out, size_t size) { memset(out, 0x5C, size); return true; }
static bool fake_unserialize(const void* in, size_t size) { (void)in; return size == 16; }
static bool fake_load_game(const struct retro_game_info* game) {
    uint8_t head[2];
    read_rom_head(game, head);
    const uint8_t kind = head[0];
    fake.gba = kind == 'A';
    fake.rtc = kind == 'R';
    fake.setup_done = false;
    fake.resets = 0;
    fake.parsed_rtc = 0;
    memset(fake.save, 0, sizeof(fake.save));
    return true;
}
static void fake_system_info(struct retro_system_info* info) { info->library_name = "mGBA"; info->need_fullpath = g_need_fullpath; }
static void fake_av_info(struct retro_system_av_info* info) {
    info->geometry.base_width = fake.gba ? 240 : 160;
    info->geometry.base_height = fake.gba ? 160 : 144;
}
static void* fake_memory_data(unsigned id) {
    switch (id) {
        case RETRO_MEMORY_SYSTEM_RAM: return fake.gba ? fake.ewram : fake.wram;
        case RETRO_MEMORY_SAVE_RAM: return fake.save;
        case RETRO_MEMORY_RTC: return fake.rtc ? fake.save + 0x8000 : NULL;
        default: return NULL;
    }
}
static size_t fake_memory_size(unsigned id) {
    if (id == RETRO_MEMORY_RTC) return fake.rtc ? 48 : 0;
    return id == RETRO_MEMORY_SYSTEM_RAM || id == RETRO_MEMORY_SAVE_RAM ? 0x8000 : 0;
}

// A second core shaped like melonDS DS: stacked 256x384 XRGB8888, its map published from
// retro_load_game, and all input sampled once per frame. The first ROM byte picks what it exposes, and a
// second byte gives the card save memory. Like the real core it allocates the battery buffer only for a
// card that has one, installs it in the first frame, forgets neither in retro_unload_game, and drops
// everything, its callbacks included, in retro_deinit.
enum { DS_MAPPED = 'M', DS_RAM_ONLY = 'S', DS_SHORT_RAM = 'T', DS_MAP_WITHOUT_RAM = 'I', DS_REFUSED = 'X' };
#define DS_RAM_BYTES 0x400000u
#define DS_SAVE_BYTES 0x2000u
static struct {
    retro_environment_t env;
    retro_video_refresh_t video;
    retro_input_state_t input;
    uint8_t* ram;                   // exactly 4 MiB on the heap, so ASan sees any read past it
    uint8_t itcm[0x8000];
    char kind, jit[16], layout[16], system_dir[64];
    size_t rom_size;
    unsigned loads, unloads, inits, deinits, lid_toggles;
    size_t save_size;
    bool save_installed;
    uint8_t save[DS_SAVE_BYTES], cartridge_save[DS_SAVE_BYTES];
    bool lid_key, joypad[16];
    int16_t x, y, pressed;
} ds;

static void ds_option(const char* key, char* out, size_t cap) {
    struct retro_variable var = { key, NULL };
    snprintf(out, cap, "%s", ds.env(RETRO_ENVIRONMENT_GET_VARIABLE, &var) && var.value ? var.value : "");
}
static void ds_set_environment(retro_environment_t cb) {
    // More options than the host's table holds; the overrides have to survive that.
    static char keys[80][32];
    static struct retro_variable vars[83];
    for (int i = 0; i < 80; i++) {
        snprintf(keys[i], sizeof(keys[i]), "melonds_filler_%d", i);
        vars[i].key = keys[i];
        vars[i].value = "Filler; a|b";
    }
    vars[80].key = "melonds_screen_layout1"; vars[80].value = "Layout; left-right|top-bottom";
    vars[81].key = "melonds_jit_enable";     vars[81].value = "JIT; enabled|disabled";
    ds.env = cb;
    cb(RETRO_ENVIRONMENT_SET_VARIABLES, vars);
    const char* dir = NULL;
    snprintf(ds.system_dir, sizeof(ds.system_dir), "%s", cb(RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY, &dir) ? dir : "");
}
static void ds_set_video(retro_video_refresh_t cb) { ds.video = cb; }
static void ds_set_input(retro_input_state_t cb) { ds.input = cb; }
static void ds_init(void) {
    CHECK(ds.env && ds.video && ds.input, "callbacks are set before retro_init");
    ds.inits++;
    ds.save_size = 0;
    ds.save_installed = false;
}
static void ds_deinit(void) {
    CHECK(!ds.ram, "the game is unloaded before retro_deinit");
    ds.deinits++;
    ds.env = NULL;
    ds.video = NULL;
    ds.input = NULL;
}
static void ds_reset(void) { ds.save_installed = false; }
static bool ds_load_game(const struct retro_game_info* game) {
    uint8_t head[2];
    read_rom_head(game, head);
    ds.kind = (char)head[0];
    ds.rom_size = game->size;
    memset(ds.cartridge_save, 0xFF, sizeof(ds.cartridge_save));
    if (head[1]) {
        ds.save_size = DS_SAVE_BYTES;
        memset(ds.save, 0, sizeof(ds.save));
    }
    ds.lid_key = false;
    ds.lid_toggles = 0;
    ds_option("melonds_jit_enable", ds.jit, sizeof(ds.jit));
    ds_option("melonds_screen_layout1", ds.layout, sizeof(ds.layout));
    if (ds.kind == DS_REFUSED) return false;
    enum retro_pixel_format format = RETRO_PIXEL_FORMAT_XRGB8888;
    ds.env(RETRO_ENVIRONMENT_SET_PIXEL_FORMAT, &format);
    ds.ram = malloc(DS_RAM_BYTES);
    if (!ds.ram) return false;
    memset(ds.ram, 0xD5, DS_RAM_BYTES);
    ds.loads++;
    struct retro_memory_descriptor d[2];
    memset(d, 0, sizeof(d));
    d[0].ptr = ds.itcm; d[0].start = 0x01000000; d[0].len = sizeof(ds.itcm); d[0].select = 0xFF000000;
    d[1].ptr = ds.ram; d[1].start = 0x02000000; d[1].len = DS_RAM_BYTES; d[1].select = 0xFF000000;
    d[1].disconnect = 0x00C00000;  // mirrored through 0x02FFFFFF
    struct retro_memory_map map = { d, ds.kind == DS_MAPPED ? 2 : 1 };
    if (ds.kind == DS_MAPPED || ds.kind == DS_MAP_WITHOUT_RAM) ds.env(RETRO_ENVIRONMENT_SET_MEMORY_MAPS, &map);
    return true;
}
static void ds_unload_game(void) { ds.unloads++; free(ds.ram); ds.ram = NULL; }
static void ds_run(void) {
    static uint32_t pixels[256 * 384];
    if (!ds.save_installed) memcpy(ds.cartridge_save, ds.save, ds.save_size);
    ds.save_installed = true;
    for (unsigned id = 0; id < 16; id++) ds.joypad[id] = ds.input(0, RETRO_DEVICE_JOYPAD, 0, id) != 0;
    ds.x = ds.input(0, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_X);
    ds.y = ds.input(0, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_Y);
    ds.pressed = ds.input(0, RETRO_DEVICE_POINTER, 0, RETRO_DEVICE_ID_POINTER_PRESSED);
    const bool lid_key = ds.joypad[RETRO_DEVICE_ID_JOYPAD_L2] && ds.joypad[RETRO_DEVICE_ID_JOYPAD_Y];
    if (lid_key && !ds.lid_key) ds.lid_toggles++;
    ds.lid_key = lid_key;
    ds.video(pixels, 256, 384, 1024);
}
static void ds_system_info(struct retro_system_info* info) { info->library_name = "melonDS DS"; info->need_fullpath = g_need_fullpath; }
static void ds_av_info(struct retro_system_av_info* info) {
    info->geometry.base_width = 256;
    info->geometry.base_height = 384;
    info->timing.fps = 59.8261;
}
static void* ds_memory_data(unsigned id) {
    if (id == RETRO_MEMORY_SAVE_RAM) return ds.save_size ? ds.save : NULL;
    return id == RETRO_MEMORY_SYSTEM_RAM ? ds.ram : NULL;
}
static size_t ds_memory_size(unsigned id) {
    if (id == RETRO_MEMORY_SAVE_RAM) return ds.save_size;
    return id != RETRO_MEMORY_SYSTEM_RAM ? 0 : ds.kind == DS_SHORT_RAM ? DS_RAM_BYTES - 1 : DS_RAM_BYTES;
}

// Hidden definitions satisfy only libretro_host.c's references inside this executable; libc and any
// sanitizer runtime keep their own.
#define HIDDEN __attribute__((visibility("hidden")))
HIDDEN void* dlopen(const char* path, int flags);
HIDDEN void* dlsym(void* handle, const char* name);
HIDDEN int dlclose(void* handle);
HIDDEN char* dlerror(void);

static int g_open_cores = 0;
static const char* g_missing_symbol = NULL;

void* dlopen(const char* path, int flags) {
    (void)flags;
    void* handle = strcmp(path, "fake") == 0 ? (void*)&fake
        : strcmp(path, "fake-ds") == 0 || strcmp(path, "broken-ds") == 0 ? (void*)&ds : NULL;
    g_missing_symbol = strcmp(path, "broken-ds") == 0 ? "retro_run" : NULL;
    if (handle) g_open_cores++;
    return handle;
}
int dlclose(void* handle) { (void)handle; g_open_cores--; return 0; }
char* dlerror(void) { return NULL; }

typedef void (*Fn)(void);
typedef struct { const char* name; Fn fn; } Symbol;

void* dlsym(void* handle, const char* name) {
    static const Symbol ds_symbols[] = {
        { "retro_init", ds_init }, { "retro_deinit", ds_deinit }, { "retro_set_environment", (Fn)ds_set_environment },
        { "retro_set_video_refresh", (Fn)ds_set_video }, { "retro_set_input_state", (Fn)ds_set_input },
        { "retro_reset", ds_reset }, { "retro_run", ds_run }, { "retro_load_game", (Fn)ds_load_game },
        { "retro_unload_game", ds_unload_game }, { "retro_get_system_info", (Fn)ds_system_info },
        { "retro_get_system_av_info", (Fn)ds_av_info }, { "retro_get_memory_data", (Fn)ds_memory_data },
        { "retro_get_memory_size", (Fn)ds_memory_size },
    };
    static const Symbol symbols[] = {
        { "retro_init", fake_noop }, { "retro_deinit", fake_noop },
        { "retro_api_version", (Fn)fake_api_version },
        { "retro_set_environment", (Fn)fake_set_environment },
        { "retro_set_video_refresh", (Fn)fake_set_video },
        { "retro_set_audio_sample", (Fn)fake_set_audio },
        { "retro_set_audio_sample_batch", (Fn)fake_set_audio_batch },
        { "retro_set_input_poll", (Fn)fake_set_poll }, { "retro_set_input_state", (Fn)fake_set_input },
        { "retro_set_controller_port_device", (Fn)fake_set_port },
        { "retro_reset", fake_reset }, { "retro_run", fake_run },
        { "retro_serialize_size", (Fn)fake_serialize_size }, { "retro_serialize", (Fn)fake_serialize },
        { "retro_unserialize", (Fn)fake_unserialize }, { "retro_load_game", (Fn)fake_load_game },
        { "retro_unload_game", fake_noop }, { "retro_get_system_info", (Fn)fake_system_info },
        { "retro_get_system_av_info", (Fn)fake_av_info }, { "retro_get_memory_data", (Fn)fake_memory_data },
        { "retro_get_memory_size", (Fn)fake_memory_size },
    };
    if (g_missing_symbol && strcmp(name, g_missing_symbol) == 0) return NULL;
    const size_t ds_count = handle == &ds ? sizeof(ds_symbols) / sizeof(ds_symbols[0]) : 0;
    const size_t count = sizeof(symbols) / sizeof(symbols[0]);
    // The DS core shares every symbol it does not define itself.
    for (size_t i = 0; i < ds_count + count; i++) {
        const Symbol* symbol = i < ds_count ? &ds_symbols[i] : &symbols[i - ds_count];
        void* p;
        if (strcmp(name, symbol->name) != 0) continue;
        memcpy(&p, &symbol->fn, sizeof(p));
        return p;
    }
    return NULL;
}

static char g_tmp_dir[] = "/tmp/dualdex_fake_core_XXXXXX";

static const char* tmp_file(const char* name, const void* data, size_t size) {
    static char path[128];
    snprintf(path, sizeof(path), "%s/%s", g_tmp_dir, name);
    FILE* f = fopen(path, "wb");
    CHECK(f && fwrite(data, 1, size, f) == size, "temp file written");
    if (f) fclose(f);
    return path;
}

// kind: 'A' GBA, 'G' Game Boy, 'R' Game Boy with MBC3 RTC.
static void load_fake(char kind, DualDexSystemId system) {
    CHECK(libretro_host_load_rom_for_system(tmp_file("rom.bin", &kind, 1), system), "fake ROM loads");
}

static void test_misidentified_gb_rom(void) {
    size_t size = 123;
    uint8_t b = 0x7E;

    // The frontend calls every `.bin` GBA; the core sees a Game Boy cartridge.
    load_fake('G', DUALDEX_SYSTEM_GBA);
    CHECK(libretro_host_get_active_system() == DUALDEX_SYSTEM_GBA, "frontend's opinion");
    for (int frame = 0; frame < 2; frame++) {  // before and after the core publishes its map
        CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN, "GB core contradicts GBA");
        CHECK(libretro_host_get_ewram(&size) == NULL && size == 0, "32 KiB GB WRAM never becomes GBA EWRAM");
        CHECK(!libretro_host_read_gba_address(0x020244E9u, &b, 1) && b == 0x7E, "no GBA address read");
        libretro_host_step_frame();
    }
    libretro_host_reset();
    CHECK(libretro_host_get_ewram(&size) == NULL && size == 0, "still refused after a reset");

    // The opposite mistake, and both correct identifications.
    load_fake('A', DUALDEX_SYSTEM_GB);
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN, "GBA core contradicts GB");
    libretro_host_step_frame();
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN, "GBA map contradicts GB");
    CHECK(libretro_host_get_ewram(NULL) == NULL, "a GB session has no EWRAM");

    load_fake('G', DUALDEX_SYSTEM_GB);
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_GB, "GB confirmed by geometry");
    libretro_host_step_frame();
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_GB, "GB confirmed by map");

    load_fake('A', DUALDEX_SYSTEM_GBA);
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_GBA, "GBA confirmed by geometry");
    CHECK(libretro_host_get_ewram(&size) == NULL && size == 0, "no EWRAM before the core maps it");
    libretro_host_step_frame();
    CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_GBA, "GBA confirmed by map");
    uint8_t* ewram = libretro_host_get_ewram(&size);
    CHECK(ewram == fake.ewram && size == 0x40000, "real GBA session keeps its 256 KiB");
}

static void test_serialize_size_bookkeeping(void) {
    static uint8_t save[0x8000 + 48];
    save[0x8000] = 0x2A;
    uint8_t state[16];
    size_t written = 0;
    // Each path asks for the serialize size, so the core parses its blank RTC block; the battery
    // loaded afterwards must be parsed again, which takes a reset.
    for (int path = 0; path < 6; path++) {
        load_fake('R', DUALDEX_SYSTEM_GBC);
        CHECK(libretro_host_get_save_ram_size() == 0x8000 && libretro_host_get_rtc_size() == 48, "SRAM and RTC sizes are separate");
        memset(state, 0x5C, sizeof(state));
        switch (path) {
            case 0: break;  // nothing touched the core
            case 1: CHECK(libretro_host_get_save_state_size() == 16, "state size"); break;
            case 2: CHECK(libretro_host_save_state(tmp_file("a.state", "", 0)), "save state"); break;
            case 3: CHECK(libretro_host_load_state(tmp_file("a.state", state, sizeof(state))), "load state"); break;
            case 4: CHECK(libretro_host_serialize_state_bytes(state, sizeof(state), &written) && written == 16, "serialize"); break;
            case 5: CHECK(libretro_host_unserialize_state_bytes(state, sizeof(state)), "unserialize"); break;
        }
        CHECK(libretro_host_load_save_ram(tmp_file("battery.sav", save, sizeof(save))), "battery loads");
        CHECK(fake.resets == (path == 0 ? 0u : 1u), "reset exactly when the core had already parsed its RTC");
        libretro_host_step_frame();
        CHECK(fake.parsed_rtc == 0x2A, "core parsed the loaded RTC");
    }
}

static void test_unload_withdraws_frame(void) {
    static uint8_t pixels[240 * 160 * 2];
    EmulatorVideoFrame f;
    unsigned w = 7, h = 7;
    load_fake('A', DUALDEX_SYSTEM_GBA);
    libretro_host_step_frame();
    expect_frame(240, 160, 480, RETRO_PIXEL_FORMAT_RGB565, "GBA frame published");

    load_fake('G', DUALDEX_SYSTEM_GB);
    CHECK(!libretro_host_get_video_frame(&f), "previous session's frame withdrawn before the first GB frame");
    CHECK(!libretro_host_copy_video_frame(pixels, sizeof(pixels), &w, &h, NULL, NULL) && w == 7 && h == 7, "nothing to copy");
    libretro_host_step_frame();
    expect_frame(160, 144, 320, RETRO_PIXEL_FORMAT_RGB565, "GB frame published");

    CHECK(libretro_host_unload_rom(), "unload");
    CHECK(!libretro_host_get_video_frame(&f), "no frame after unload");
}

static void load_ds(char kind) {
    CHECK(libretro_host_load_game_path(tmp_file("game.nds", &kind, 1), DUALDEX_SYSTEM_NDS), "fake DS game loads");
}

static bool nds_unreadable(uint32_t addr, size_t len) {
    uint8_t b[4] = { 0xA1, 0xA2, 0xA3, 0xA4 };
    return !libretro_host_read_nds_main_ram(addr, b, len) && b[0] == 0xA1 && b[1] == 0xA2 && b[2] == 0xA3 && b[3] == 0xA4;
}

static void test_core_switching(void) {
    EmulatorVideoFrame f;
    uint8_t b = 0;
    size_t size = 1;

    CHECK(libretro_host_set_system_directory("/system"), "system directory");
    CHECK(libretro_host_load_core("fake") && libretro_host_get_active_core() == DUALDEX_CORE_MGBA, "mGBA");
    CHECK(libretro_host_load_core("fake") && libretro_host_init("fake") && g_open_cores == 1, "the same core is not reloaded");
    CHECK(!libretro_host_load_core(NULL) && !libretro_host_load_core("") && g_open_cores == 1, "no path keeps the core");
    load_fake('A', DUALDEX_SYSTEM_GBA);
    libretro_host_set_input_buttons(DUALDEX_BTN_A);
    libretro_host_step_frame();
    CHECK(libretro_host_get_ewram(NULL) != NULL, "GBA session is live");
    CHECK(!libretro_host_load_rom_for_system(tmp_file("game.nds", "M", 1), DUALDEX_SYSTEM_NDS) &&
          !libretro_host_load_game_path(tmp_file("game.nds", "M", 1), DUALDEX_SYSTEM_UNKNOWN), "mGBA refuses a DS game");
    CHECK(libretro_host_get_ewram(NULL) != NULL, "a refused DS game leaves the GBA session running");

    // mGBA -> melonDS DS
    CHECK(libretro_host_load_core("fake-ds") && g_open_cores == 1, "one core at a time");
    CHECK(libretro_host_get_active_core() == DUALDEX_CORE_MELONDSDS, "identified as melonDS DS");
    CHECK(strcmp(ds.system_dir, "/system") == 0, "directories survive the switch");
    CHECK(!libretro_host_get_video_frame(&f), "GBA frame withdrawn");
    CHECK(libretro_host_get_gba_region_count() == 0 && libretro_host_get_ewram(&size) == NULL && size == 0 &&
          !libretro_host_read_gba_address(0x02000000u, &b, 1), "GBA memory withdrawn");
    CHECK(libretro_host_get_save_ram_size() == 0 && libretro_host_get_rtc_size() == 0 &&
          libretro_host_get_save_state_size() == 0, "no game, no save data");
    libretro_host_step_frame();
    libretro_host_reset();
    const DualDexSystemId not_ds[] = { DUALDEX_SYSTEM_GBA, DUALDEX_SYSTEM_GB, DUALDEX_SYSTEM_GBC, DUALDEX_SYSTEM_UNKNOWN };
    for (size_t i = 0; i < 4; i++) {
        CHECK(!libretro_host_load_rom_for_system(tmp_file("rom.bin", "A", 1), not_ds[i]), "melonDS DS takes DS games only");
    }
    load_ds(DS_MAPPED);
    CHECK(strcmp(ds.jit, "disabled") == 0 && strcmp(ds.layout, "top-bottom") == 0, "DS options reach a core with 82 options");
    CHECK(libretro_host_get_target_fps() == 59.8261, "DS timing");
    libretro_host_step_frame();
    CHECK(!ds.joypad[RETRO_DEVICE_ID_JOYPAD_A], "buttons held on the old core are released");
    expect_frame(256, 384, 1024, RETRO_PIXEL_FORMAT_XRGB8888, "stacked DS frame");
    CHECK(libretro_host_set_core_option("melonds_filler_0", "b"), "an option of the DS session");

    // melonDS DS -> mGBA. A core that fails to load leaves nothing half-loaded behind.
    const unsigned unloads = ds.unloads, deinits = ds.deinits;
    CHECK(!libretro_host_load_core("missing") && g_open_cores == 0, "missing core");
    CHECK(ds.unloads == unloads + 1 && ds.deinits == deinits + 1, "game unloaded and core deinitialized once");
    CHECK(!libretro_host_load_core("broken-ds") && g_open_cores == 0, "core without retro_run");
    CHECK(libretro_host_get_active_core() == DUALDEX_CORE_UNKNOWN && nds_unreadable(0x02000000u, 1), "nothing loaded");
    CHECK(!libretro_host_load_rom_for_system(tmp_file("rom.bin", "A", 1), DUALDEX_SYSTEM_GBA), "no core, no game");
    libretro_host_step_frame();
    libretro_host_unload_core();  // harmless without a core
    CHECK(libretro_host_load_core("fake"), "back to mGBA");
    CHECK(libretro_host_get_target_fps() == 59.7275, "GBA timing restored");
    struct retro_variable leaked = { "melonds_filler_0", NULL }, layout = { "melonds_screen_layout1", NULL };
    struct retro_variable borders = { "mgba_sgb_borders", NULL };
    CHECK(!fake.env(RETRO_ENVIRONMENT_GET_VARIABLE, &leaked) && !fake.env(RETRO_ENVIRONMENT_GET_VARIABLE, &layout), "DS options gone");
    CHECK(fake.env(RETRO_ENVIRONMENT_GET_VARIABLE, &borders) && strcmp(borders.value, "OFF") == 0, "mGBA default back");
    load_fake('A', DUALDEX_SYSTEM_GBA);
    libretro_host_step_frame();
    CHECK(libretro_host_get_ewram(&size) == fake.ewram && size == 0x40000, "GBA EWRAM after the round trip");
    expect_frame(240, 160, 480, RETRO_PIXEL_FORMAT_RGB565, "RGB565 again");
}

static void test_nds_main_ram(void) {
    uint8_t b = 0, four[4];
    size_t size = 1;
    CHECK(libretro_host_load_core("fake-ds"), "DS core");

    const char confirmed[] = { DS_MAPPED, DS_RAM_ONLY };
    for (size_t i = 0; i < 2; i++) {
        load_ds(confirmed[i]);
        ds.ram[0] = 0x01; ds.ram[0x40000] = 0x02; ds.ram[DS_RAM_BYTES - 1] = 0x03;
        CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_NDS, "4 MiB confirm NDS");
        CHECK(libretro_host_read_nds_main_ram(0x02000000u, &b, 1) && b == 0x01, "first byte");
        CHECK(libretro_host_read_nds_main_ram(0x02040000u, &b, 1) && b == 0x02, "past the end of GBA EWRAM");
        CHECK(libretro_host_read_nds_main_ram(0x023FFFFFu, &b, 1) && b == 0x03, "last byte");
        CHECK(libretro_host_read_nds_main_ram(0x023FFFFCu, four, 4) && four[3] == 0x03, "last word");
        uint8_t* all = malloc(DS_RAM_BYTES);
        CHECK(all && libretro_host_read_nds_main_ram(0x02000000u, all, DS_RAM_BYTES) && all[DS_RAM_BYTES - 1] == 0x03, "all 4 MiB");
        free(all);
        CHECK(nds_unreadable(0x023FFFFDu, 4), "crossing the end");
        CHECK(nds_unreadable(0x01FFFFFFu, 1) && nds_unreadable(0x01FFFFFFu, 4) && nds_unreadable(0, 1), "below main RAM");
        CHECK(nds_unreadable(0x02400000u, 1) && nds_unreadable(0x027FFFFFu, 1), "mirrors are not translated");
        CHECK(nds_unreadable(0x02000000u, DS_RAM_BYTES + 1u) && nds_unreadable(0x02000001u, DS_RAM_BYTES), "one byte too long");
        CHECK(nds_unreadable(0xFFFFFFFFu, 4) && nds_unreadable(0x02000004u, SIZE_MAX) && nds_unreadable(0x02000001u, SIZE_MAX), "wraparound");
        CHECK(nds_unreadable(0x02000000u, 0) && !libretro_host_read_nds_main_ram(0x02000000u, NULL, 1), "empty reads");
        CHECK(!libretro_host_read_gba_address(0x02000000u, &b, 1) && libretro_host_get_ewram(&size) == NULL && size == 0, "no GBA view of a DS game");

        // The same memory under a GBA label is neither GBA nor DS memory.
        libretro_host_set_active_system(DUALDEX_SYSTEM_GBA);
        CHECK(nds_unreadable(0x02000000u, 1), "DS RAM refused outside NDS");
        if (confirmed[i] == DS_MAPPED) {
            CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN, "a 4 MiB region does not confirm GBA");
            CHECK(libretro_host_get_ewram(&size) == NULL && !libretro_host_read_gba_address(0x02000000u, &b, 1), "4 MiB are not EWRAM");
        }
        libretro_host_unload_rom();
        CHECK(nds_unreadable(0x02000000u, 1), "unreadable after unload");
    }

    const char unconfirmed[] = { DS_SHORT_RAM, DS_MAP_WITHOUT_RAM };
    for (size_t i = 0; i < 2; i++) {
        load_ds(unconfirmed[i]);
        CHECK(libretro_host_get_active_system() == DUALDEX_SYSTEM_NDS &&
              libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN, "not confirmed without 4 MiB");
        CHECK(nds_unreadable(0x02000000u, 1), "unconfirmed main RAM refused");
    }
    CHECK(!libretro_host_load_game_path(tmp_file("game.nds", "X", 1), DUALDEX_SYSTEM_NDS), "core refuses the ROM");
    CHECK(libretro_host_get_active_system() == DUALDEX_SYSTEM_UNKNOWN && nds_unreadable(0x02000000u, 1), "refused ROM is not a session");

    // A GBA game's 256 KiB at the same address never pass as DS main RAM.
    CHECK(libretro_host_load_core("fake"), "mGBA");
    load_fake('A', DUALDEX_SYSTEM_GBA);
    for (int frame = 0; frame < 2; frame++) {
        libretro_host_set_active_system(DUALDEX_SYSTEM_NDS);
        CHECK(libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_UNKNOWN && nds_unreadable(0x02000000u, 1), "EWRAM is not DS RAM");
        libretro_host_set_active_system(DUALDEX_SYSTEM_GBA);
        libretro_host_step_frame();
    }
}

static void test_game_path_validation(void) {
    char link[128], traversal[160], fifo[128];
    CHECK(libretro_host_load_core("fake-ds"), "DS core");
    load_ds(DS_MAPPED);
    const unsigned loads = ds.loads;
    const char* path = tmp_file("game.nds", "M", 1);
    snprintf(link, sizeof(link), "%s/link.nds", g_tmp_dir);
    snprintf(fifo, sizeof(fifo), "%s/fifo.nds", g_tmp_dir);
    snprintf(traversal, sizeof(traversal), "%s/../%s", g_tmp_dir, strrchr(g_tmp_dir, '/') + 1);
    strcat(traversal, "/game.nds");
    CHECK(symlink(path, link) == 0 && mkfifo(fifo, 0600) == 0, "link and FIFO");
    const char* refused[] = { NULL, "", "game.nds", "../game.nds", link, fifo, traversal, g_tmp_dir, "/nonexistent.nds" };
    for (size_t i = 0; i < sizeof(refused) / sizeof(refused[0]); i++) {
        CHECK(!libretro_host_load_game_path(refused[i], DUALDEX_SYSTEM_NDS), "unsafe path refused");
    }
    CHECK(!libretro_host_load_rom_for_system(link, DUALDEX_SYSTEM_NDS), "a DS load by the other entry point is no laxer");
    CHECK(!libretro_host_load_game_path(tmp_file("empty.nds", "", 0), DUALDEX_SYSTEM_NDS), "empty file refused");
    CHECK(!libretro_host_load_game_path(path, (DualDexSystemId)5), "invalid system refused");

    // Sparse, so neither size takes disk space.
    path = tmp_file("game..v1.nds", "M", 1);
    CHECK(truncate(path, DUALDEX_MAX_GAME_PATH_BYTES + 1L) == 0, "oversized file");
    CHECK(!libretro_host_load_game_path(path, DUALDEX_SYSTEM_NDS), "over 512 MiB refused");
    CHECK(ds.loads == loads && ds.ram && libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_NDS, "refusals keep the running game");
    CHECK(truncate(path, DUALDEX_MAX_GAME_PATH_BYTES) == 0, "largest file");
    CHECK(libretro_host_load_game_path(path, DUALDEX_SYSTEM_NDS) && ds.rom_size == 512u * 1024u * 1024u, "exactly 512 MiB loads");
}

static void test_nds_input(void) {
    CHECK(libretro_host_load_core("fake-ds"), "DS core");
    load_ds(DS_MAPPED);

    libretro_host_set_pointer(INT16_MIN, INT16_MAX, true);
    libretro_host_step_frame();
    CHECK(ds.x == -0x7fff && ds.y == 0x7fff && ds.pressed == 1, "pointer clamped to the libretro range");
    libretro_host_set_pointer(-5, INT16_MIN, true);
    libretro_host_step_frame();
    CHECK(ds.x == -5 && ds.y == -0x7fff && ds.pressed == 1, "pointer moves");
    libretro_host_set_pointer(-5, 7, false);
    libretro_host_step_frame();
    CHECK(ds.pressed == 0 && ds.y == 7, "pointer released on the next frame");
    libretro_host_set_pointer(100, 200, true);
    libretro_host_set_pointer(300, 400, false);
    libretro_host_step_frame();
    CHECK(ds.pressed == 1 && ds.x == 100 && ds.y == 200, "a tap between two frames is not lost");
    libretro_host_step_frame();
    CHECK(ds.pressed == 0, "and lasts one frame");

    libretro_host_set_mic_active(true);
    libretro_host_step_frame();
    libretro_host_step_frame();
    CHECK(ds.joypad[RETRO_DEVICE_ID_JOYPAD_L3], "microphone held");
    libretro_host_set_mic_active(false);
    libretro_host_step_frame();
    CHECK(!ds.joypad[RETRO_DEVICE_ID_JOYPAD_L3], "microphone released");

    libretro_host_set_lid_closed(true);
    for (int i = 0; i < 4; i++) libretro_host_step_frame();
    CHECK(ds.lid_toggles == 1 && !ds.lid_key && libretro_host_is_lid_closed(), "one toggle closes the lid");
    libretro_host_set_lid_closed(false);
    libretro_host_step_frame();
    libretro_host_set_lid_closed(true);  // while the hotkey is down: needs a release in between
    for (int i = 0; i < 4; i++) libretro_host_step_frame();
    CHECK(ds.lid_toggles == 3, "two more edges leave it closed");
    libretro_host_reset();
    for (int i = 0; i < 4; i++) libretro_host_step_frame();
    CHECK(ds.lid_toggles == 3 && !libretro_host_is_lid_closed(), "a reset console starts open");

    libretro_host_set_input_buttons(DUALDEX_BTN_X | DUALDEX_BTN_Y | DUALDEX_BTN_L2 | DUALDEX_BTN_R2);
    libretro_host_step_frame();
    CHECK(ds.joypad[RETRO_DEVICE_ID_JOYPAD_X] && ds.joypad[RETRO_DEVICE_ID_JOYPAD_Y], "X and Y");
    CHECK(!ds.joypad[RETRO_DEVICE_ID_JOYPAD_L2] && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_R2] && ds.lid_toggles == 3,
          "the player's L2 cannot close the lid");

    libretro_host_set_pointer(1, 1, true);
    libretro_host_set_mic_active(true);
    libretro_host_set_lid_closed(true);
    load_ds(DS_MAPPED);  // the same core stays loaded
    libretro_host_step_frame();
    CHECK(!ds.joypad[RETRO_DEVICE_ID_JOYPAD_X] && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_Y], "X and Y are released with the game");
    CHECK(!ds.pressed && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_L3] && ds.lid_toggles == 0, "touch, microphone and lid end with the game");

    // Any other DS core gets the lid on R3; outside NDS nothing of this is reported.
    libretro_host_set_input_buttons(DUALDEX_BTN_L2);
    libretro_host_set_active_core(DUALDEX_CORE_OTHER);
    libretro_host_set_lid_closed(true);
    libretro_host_step_frame();
    CHECK(ds.joypad[RETRO_DEVICE_ID_JOYPAD_R3] && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_L2], "R3 lid hotkey");
    libretro_host_step_frame();
    CHECK(!ds.joypad[RETRO_DEVICE_ID_JOYPAD_R3], "R3 released");
    libretro_host_set_active_system(DUALDEX_SYSTEM_GBA);
    libretro_host_set_pointer(9, 9, true);
    libretro_host_set_mic_active(true);
    libretro_host_set_lid_closed(false);
    libretro_host_step_frame();
    CHECK(!ds.x && !ds.pressed && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_L3] && !ds.joypad[RETRO_DEVICE_ID_JOYPAD_R3], "GBA sessions see none of it");
    CHECK(ds.joypad[RETRO_DEVICE_ID_JOYPAD_L2], "L2 still reaches other systems");
}

static bool all_bytes(const uint8_t* data, size_t size, uint8_t value) {
    for (size_t i = 0; i < size; i++) if (data[i] != value) return false;
    return true;
}

// Loads a DS game with save memory, restores a battery filled with `battery` and runs its first frame.
static void play_ds_with_battery(uint8_t battery) {
    static uint8_t save[DS_SAVE_BYTES];
    CHECK(libretro_host_load_game_path(tmp_file("game.nds", "MS", 2), DUALDEX_SYSTEM_NDS), "DS game with save memory");
    CHECK(libretro_host_get_save_ram_size() == DS_SAVE_BYTES && all_bytes(ds.save, DS_SAVE_BYTES, 0), "a blank battery of its own");
    memset(save, battery, sizeof(save));
    CHECK(libretro_host_load_save_ram(tmp_file("battery.sav", save, sizeof(save))), "battery restored");
    libretro_host_step_frame();
    CHECK(all_bytes(ds.cartridge_save, DS_SAVE_BYTES, battery), "this game's battery is in the cartridge");
}

static void test_consecutive_nds_batteries(void) {
    libretro_host_unload_core();  // the test before this one relabelled the core
    CHECK(libretro_host_load_core("fake-ds"), "DS core");
    // Directly one after the other, with an unload in between, and after a game the core refused.
    play_ds_with_battery(0xA1);
    const unsigned inits = ds.inits, opened = (unsigned)g_open_cores;
    play_ds_with_battery(0xB2);
    CHECK(ds.inits == inits + 1 && (unsigned)g_open_cores == opened, "reinitialized once, not reopened");
    CHECK(libretro_host_unload_rom(), "unload");
    play_ds_with_battery(0xC3);
    CHECK(!libretro_host_load_game_path(tmp_file("game.nds", "XS", 2), DUALDEX_SYSTEM_NDS), "refused game with save memory");

    // Homebrew without save memory, after the refused game and then after a played one.
    for (int i = 0; i < 2; i++) {
        load_ds(DS_MAPPED);
        libretro_host_step_frame();
        CHECK(libretro_host_get_save_ram_size() == 0, "no save memory");
        CHECK(all_bytes(ds.cartridge_save, DS_SAVE_BYTES, 0xFF), "nothing installed in the cartridge");
        CHECK(!libretro_host_flush_save_ram(tmp_file("battery.sav", "keep", 4)), "nothing to flush");
        CHECK(!libretro_host_load_save_ram(tmp_file("battery.sav", "keep", 4)), "nowhere to restore a battery");
        if (i == 0) play_ds_with_battery(0xD4);
    }
    play_ds_with_battery(0xE5);

    // The options and directories the core was opened with are still there after all those restarts.
    CHECK(strcmp(ds.jit, "disabled") == 0 && strcmp(ds.layout, "top-bottom") == 0 && strcmp(ds.system_dir, "/system") == 0,
          "options and directories survive reinitialization");
    CHECK(ds.inits == ds.deinits + 1, "initialized exactly once at a time");
}

static void test_need_fullpath(void) {
    for (int fullpath = 1; fullpath >= 0; fullpath--) {  // read_rom_head() checks what the core gets
        libretro_host_unload_core();
        g_need_fullpath = fullpath != 0;
        CHECK(libretro_host_load_core("fake"), "mGBA");
        load_fake('G', DUALDEX_SYSTEM_GB);
        load_fake('A', DUALDEX_SYSTEM_GBA);
        libretro_host_step_frame();
        CHECK(libretro_host_get_ewram(NULL) != NULL, "GBA session");
        CHECK(!libretro_host_load_rom_for_system("/nonexistent.gba", DUALDEX_SYSTEM_GBA), "missing ROM");

        CHECK(libretro_host_load_core("fake-ds"), "DS core");
        load_ds(DS_MAPPED);
        CHECK(ds.rom_size == (fullpath ? 0u : 1u) && libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_NDS, "DS session");
        const unsigned loads = ds.loads;
        CHECK(!libretro_host_load_game_path("/nonexistent.nds", DUALDEX_SYSTEM_NDS) &&
              !libretro_host_load_game_path(tmp_file("empty.nds", "", 0), DUALDEX_SYSTEM_NDS) &&
              !libretro_host_load_game_path(g_tmp_dir, DUALDEX_SYSTEM_NDS), "paths are checked either way");
        CHECK(ds.loads == loads && ds.ram, "and the running game is kept");
    }
}

static void test_fake_core_sessions(void) {
    if (!mkdtemp(g_tmp_dir)) {
        CHECK(false, "temp directory");
        return;
    }
    CHECK(libretro_host_init("fake"), "fake core initializes");
    CHECK(libretro_host_get_active_core() == DUALDEX_CORE_MGBA, "identified as mGBA");
    test_misidentified_gb_rom();
    test_serialize_size_bookkeeping();
    test_unload_withdraws_frame();
    libretro_host_cleanup();
    test_core_switching();
    test_nds_main_ram();
    test_game_path_validation();
    test_nds_input();
    test_consecutive_nds_batteries();
    test_need_fullpath();
    libretro_host_cleanup();
    CHECK(g_open_cores == 0 && ds.ram == NULL, "every core closed, every game unloaded");
    CHECK(libretro_host_load_core("fake-ds") && ds.system_dir[0] == '\0', "cleanup also clears the directories");
    libretro_host_cleanup();
    const char* names[] = { "rom.bin", "a.state", "battery.sav", "game.nds", "game..v1.nds", "empty.nds", "link.nds", "fifo.nds" };
    for (size_t i = 0; i < sizeof(names) / sizeof(names[0]); i++) {
        char path[128];
        snprintf(path, sizeof(path), "%s/%s", g_tmp_dir, names[i]);
        CHECK(unlink(path) == 0, "temp file removed");
    }
    CHECK(rmdir(g_tmp_dir) == 0, "temp directory removed");
}

int main(void) {
    test_gb_wram_bank1_offset();
    test_resolve_boundaries_and_tags();
    test_capture_fail_closed();
    test_identity_and_capabilities();
    test_video_frames();
    test_scaled_nds_frames();
    test_gb_wram_reads();
    test_fake_core_sessions();
    printf("native memory safety: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
