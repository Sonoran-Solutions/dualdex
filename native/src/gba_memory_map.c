#include "gba_memory_map.h"

#include <string.h>

void gba_memory_map_clear(DualDexGbaRegionTable* table) {
    if (!table) return;
    memset(table, 0, sizeof(*table));
}

bool gba_memory_map_add(
    DualDexGbaRegionTable* table,
    const uint8_t* base,
    uint32_t start,
    uint32_t length,
    uint32_t select,
    uint32_t disconnect,
    uint32_t offset,
    uint64_t flags
) {
    return gba_memory_map_add_tagged(table, base, start, length, select, disconnect, offset, flags,
                                     DUALDEX_ADDR_SPACE_UNKNOWN);
}

bool gba_memory_map_add_tagged(
    DualDexGbaRegionTable* table,
    const uint8_t* base,
    uint32_t start,
    uint32_t length,
    uint32_t select,
    uint32_t disconnect,
    uint32_t offset,
    uint64_t flags,
    DualDexAddressSpaceKind address_space
) {
    if (!table) return false;
    if (!base || length == 0) return false;
    if (table->count >= DUALDEX_GBA_REGION_CAPACITY) return false;

    DualDexGbaRegion* region = &table->regions[table->count];
    region->base = base;
    region->start = start;
    region->length = length;
    region->select = select;
    region->disconnect = disconnect;
    region->offset = offset;
    region->flags = flags;
    region->present = true;
    region->address_space = address_space;
    table->count++;
    return true;
}

size_t gba_memory_map_count(const DualDexGbaRegionTable* table) {
    return table ? table->count : 0;
}

bool gba_memory_map_get(const DualDexGbaRegionTable* table, size_t index, DualDexGbaRegion* out) {
    if (!table || !out) return false;
    if (index >= table->count) return false;
    *out = table->regions[index];
    return true;
}

const uint8_t* gba_memory_map_resolve(
    const DualDexGbaRegionTable* table,
    uint32_t address,
    size_t length,
    const uint8_t** out_base
) {
    if (out_base) *out_base = NULL;
    if (!table || length == 0) return NULL;

    // Reject requests that wrap the 32-bit address space before any arithmetic.
    // `length - 1` (length >= 1) avoids `(size_t)0xFFFFFFFF + 1` wrapping to 0 on 32-bit size_t.
    if (length - 1u > (size_t)(0xFFFFFFFFu - address)) return NULL;

    for (size_t i = 0; i < table->count; i++) {
        const DualDexGbaRegion* region = &table->regions[i];
        if (!region->present || !region->base) continue;

        // `select` names the address bits that must equal the region's `start` bits. A zero
        // select is documented as "the whole address space is described by start/length", so
        // the exact range check below is what keeps such a region honest.
        if (region->select != 0 && (address & region->select) != (region->start & region->select)) {
            continue;
        }

        uint32_t masked = address & ~region->disconnect;
        if (masked < region->start) continue;

        // `length` bounds the guest window; `offset` indexes the backing host buffer. The two
        // are independent (libretro retro_memory_descriptor), so the guest range is validated
        // against the window first and only then translated into the backing buffer.
        uint32_t delta = masked - region->start;
        if (delta >= region->length) continue;
        if (length > (size_t)(region->length - delta)) continue;
        // Here 1 <= length <= region->length - delta, so `delta + length` fits in 32 bits. The
        // whole backing range [offset + delta, offset + delta + length) must not overflow 32
        // bits nor size_t.
        uint32_t span = delta + (uint32_t)length;
        if (region->offset > 0xFFFFFFFFu - span) continue;
        if ((size_t)region->offset + (size_t)delta > SIZE_MAX - length) continue;

        const uint8_t* host = region->base + ((size_t)region->offset + (size_t)delta);
        if (out_base) *out_base = host;
        return host;
    }

    return NULL;
}

bool gba_memory_map_read(
    const DualDexGbaRegionTable* table,
    uint32_t address,
    void* out,
    size_t length
) {
    if (!out || length == 0) return false;

    const uint8_t* base = NULL;
    if (!gba_memory_map_resolve(table, address, length, &base) || !base) return false;

    memcpy(out, base, length);
    return true;
}
