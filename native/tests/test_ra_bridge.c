#include "ra_bridge.h"
#include "gba_memory_map.h"
#include "rc_consoles.h"

#include <assert.h>
#include <dlfcn.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#if defined(DUALDEX_WRAP_MALLOC) || (defined(__GLIBC__) && !defined(__SANITIZE_ADDRESS__))
#define CAN_FAIL_MALLOC 1
static int g_fail_malloc_countdown = 0;

/* Replacing malloc itself would take it away from AddressSanitizer, so the sanitized build links with
 * -Wl,--wrap=malloc instead: the same injection in front of the sanitizer's own allocator. */
#if defined(DUALDEX_WRAP_MALLOC)
extern void* __real_malloc(size_t size);
#define MALLOC_HOOK __wrap_malloc
#define MALLOC_NEXT __real_malloc
void* __wrap_malloc(size_t size);
#else
extern void* __libc_malloc(size_t size);
#define MALLOC_HOOK malloc
#define MALLOC_NEXT __libc_malloc
#endif

void* MALLOC_HOOK(size_t size) {
    if (g_fail_malloc_countdown > 0 && --g_fail_malloc_countdown == 0) {
        return NULL;
    }
    return MALLOC_NEXT(size);
}
#endif

static uint8_t iwram[DUALDEX_GBA_IWRAM_SIZE];
static uint8_t ewram[DUALDEX_GBA_EWRAM_SIZE];
static uint8_t sram[0x10000];

static bool read_gba(void* user, uint32_t address, uint8_t* out, size_t count) {
    return gba_memory_map_read(user, address, out, count);
}

static uint64_t request(RaBridge* bridge, const char* expected) {
    RaServerRequest pending;
    assert(ra_bridge_next_request(bridge, &pending));
    assert(strcmp(pending.url, "https://retroachievements.org/dorequest.php") == 0);
    assert(strncmp(pending.post_data, expected, strlen(expected)) == 0);
    ra_bridge_mark_dispatched(bridge, pending.id);
    return pending.id;
}

static void reply(RaBridge* bridge, uint64_t id, const char* body) {
    ra_bridge_complete_request(bridge, id, 200, body, strlen(body));
}

static void check_memory(RaBridge* bridge) {
    iwram[0] = 0x31;
    iwram[0x7fff] = 0x32;
    ewram[0] = 0x21;
    ewram[0x3ffff] = 0x22;
    sram[0] = 0x41;
    sram[0xffff] = 0x42;
    uint8_t out[4] = {0};

    assert(ra_bridge_read_memory(bridge, 0x000000, out, 1) == 1 && out[0] == 0x31);
    assert(ra_bridge_read_memory(bridge, 0x007fff, out, 1) == 1 && out[0] == 0x32);
    assert(ra_bridge_read_memory(bridge, 0x008000, out, 4) == 4 && out[0] == 0x21);
    assert(ra_bridge_read_memory(bridge, 0x047fff, out, 1) == 1 && out[0] == 0x22);
    assert(ra_bridge_read_memory(bridge, 0x048000, out, 1) == 1 && out[0] == 0x41);
    assert(ra_bridge_read_memory(bridge, 0x057fff, out, 1) == 1 && out[0] == 0x42);
    assert(ra_bridge_read_memory(bridge, 0x007fff, out, 2) == 0 && out[0] == 0x42);
    assert(ra_bridge_read_memory(bridge, 0x047fff, out, 2) == 0);
    assert(ra_bridge_read_memory(bridge, 0x057fff, out, 2) == 0);
    assert(ra_bridge_read_memory(bridge, 0x058000, out, 1) == 0);
    assert(ra_bridge_read_memory(bridge, UINT32_MAX, out, 1) == 0);
    assert(ra_bridge_read_memory(bridge, 0, out, UINT32_MAX) == 0);
    assert(ra_bridge_read_memory(bridge, 0, out, 0) == 0);
}

static void check_client(RaBridge* bridge) {
    assert(ra_bridge_login_status(bridge) == RA_LOGIN_SIGNED_OUT);
    assert(!ra_bridge_is_hardcore(bridge));
    ra_bridge_set_hardcore(bridge, true);
    assert(ra_bridge_is_hardcore(bridge));

    ra_bridge_begin_login(bridge, "SyntheticUser", "test-password", false);
    assert(ra_bridge_login_status(bridge) == RA_LOGIN_PENDING);
    reply(bridge, request(bridge, "r=login2&"), "{\"Success\":true,\"User\":\"SyntheticUser\",\"Token\":\"test-token\"}");
    assert(ra_bridge_login_status(bridge) == RA_LOGIN_READY);
    assert(strcmp(ra_bridge_user(bridge)->token, "test-token") == 0);

    ra_bridge_load_game(bridge, "0123456789abcdef0123456789abcdef", RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA);
    assert(ra_bridge_game_status(bridge) == RA_GAME_LOADING);
    reply(bridge, request(bridge, "r=achievementsets&"),
        "{\"Success\":true,\"GameId\":7,\"Title\":\"Synthetic GBA\",\"ConsoleId\":5,"
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"RichPresencePatch\":\"Display:\\nPlaying synthetic GBA\","
        "\"Sets\":[{\"AchievementSetId\":7,\"GameId\":7,\"Title\":\"Core\",\"Type\":\"core\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":42,\"Title\":\"Synthetic Award\",\"Description\":\"Read both RAM banks\","
        "\"Flags\":3,\"Points\":5,\"MemAddr\":\"0xH0000=7_0xH8000=8\",\"Author\":\"Test\","
        "\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1,\"Type\":\"missable\"}],\"Leaderboards\":[]}]}");
    reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_is_active(bridge));
    assert(strcmp(ra_bridge_game_title(bridge), "Synthetic GBA") == 0);
    char presence[64];
    assert(ra_bridge_rich_presence(bridge, presence, sizeof(presence)) > 0);
    assert(strcmp(presence, "Playing synthetic GBA") == 0);

    RaUnlockEvent event;
    ra_bridge_do_frame(bridge);
    assert(!ra_bridge_pop_unlock(bridge, &event));
    iwram[0] = 7;
    ewram[0] = 8;
    ra_bridge_do_frame(bridge);
    assert(ra_bridge_pop_unlock(bridge, &event));
    assert(event.id == 42 && event.points == 5 && strcmp(event.title, "Synthetic Award") == 0);
    assert(!ra_bridge_pop_unlock(bridge, &event));

    rc_client_achievement_list_t* list = ra_bridge_achievements(bridge);
    assert(list && list->num_buckets == 1 && list->buckets[0].num_achievements == 1);
    const rc_client_achievement_t* achievement = list->buckets[0].achievements[0];
    assert(achievement->unlocked & RC_CLIENT_ACHIEVEMENT_UNLOCKED_HARDCORE);
    assert(achievement->type == RC_CLIENT_ACHIEVEMENT_TYPE_MISSABLE);
    rc_client_destroy_achievement_list(list);

    uint64_t submission = request(bridge, "r=awardachievement&");
    ra_bridge_unload_game(bridge);
    assert(!ra_bridge_is_active(bridge));
    ra_bridge_complete_request(bridge, submission, RC_API_SERVER_RESPONSE_RETRYABLE_CLIENT_ERROR,
        "Offline", sizeof("Offline") - 1);
    uint64_t retry = request(bridge, "r=awardachievement&");
    assert(retry != submission);
    /* Successful delivery after unload must not dereference the previous game. */
    reply(bridge, retry, "{\"Success\":true,\"AchievementID\":42,\"AchievementsRemaining\":0}");

    ra_bridge_set_hardcore(bridge, false);
    assert(!ra_bridge_is_hardcore(bridge));
    /* Loading a game in Softcore and then reconciling to Hardcore once active must request a reset. */
    ra_bridge_load_game(bridge, "0123456789abcdef0123456789abcdef", RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA);
    assert(ra_bridge_game_status(bridge) == RA_GAME_LOADING);
    reply(bridge, request(bridge, "r=achievementsets&"),
        "{\"Success\":true,\"GameId\":7,\"Title\":\"Synthetic GBA\",\"ConsoleId\":5,"
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Sets\":[{\"AchievementSetId\":7,\"GameId\":7,\"Title\":\"Core\",\"Type\":\"core\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":43,\"Title\":\"Reconciled Award\",\"Description\":\"Hardcore after load\","
        "\"Flags\":3,\"Points\":5,\"MemAddr\":\"0xH0000=9\",\"Author\":\"Test\","
        "\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1}],\"Leaderboards\":[]}]}");
    reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_is_active(bridge));
    assert(!ra_bridge_is_hardcore(bridge));
    assert(!ra_bridge_take_reset_request(bridge));
    ra_bridge_set_hardcore(bridge, true);
    assert(ra_bridge_is_hardcore(bridge));
    assert(ra_bridge_take_reset_request(bridge));
    assert(!ra_bridge_take_reset_request(bridge));
    ra_bridge_reset(bridge);
    iwram[0] = 0;
    ra_bridge_do_frame(bridge);
    assert(!ra_bridge_pop_unlock(bridge, &event));
    iwram[0] = 9;
    ra_bridge_do_frame(bridge);
    assert(ra_bridge_pop_unlock(bridge, &event));
    assert(event.id == 43);
    list = ra_bridge_achievements(bridge);
    assert(list && list->num_buckets == 1 && list->buckets[0].num_achievements == 1);
    assert(list->buckets[0].achievements[0]->unlocked & RC_CLIENT_ACHIEVEMENT_UNLOCKED_HARDCORE);
    rc_client_destroy_achievement_list(list);
    reply(bridge, request(bridge, "r=awardachievement&"),
        "{\"Success\":true,\"AchievementID\":43,\"AchievementsRemaining\":0}");
    ra_bridge_unload_game(bridge);

    ra_bridge_set_hardcore(bridge, false);
    assert(!ra_bridge_is_hardcore(bridge));
    ra_bridge_load_game(bridge, "abcdef0123456789abcdef0123456789", RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA);
    reply(bridge, request(bridge, "r=achievementsets&"),
        "{\"Success\":true,\"GameId\":0,\"Title\":\"Unknown\",\"ConsoleId\":5,\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\"}");
    assert(ra_bridge_game_status(bridge) == RA_GAME_NO_SET);
    assert(ra_bridge_achievements(bridge) == NULL);
    assert(!ra_bridge_is_active(bridge));
}

/* mGBA's GB/GBC descriptors: every WRAM bank lives in one buffer, reached through offsets. */
static uint8_t gb_wram[0x8000];
static uint8_t gb_hram[0x7f];
static uint8_t gb_cart_ram[0x8000];

static void map_gb(DualDexGbaRegionTable* memory, bool cgb) {
    gba_memory_map_clear(memory);
    assert(gba_memory_map_add(memory, gb_wram, 0xC000, 0x1000, 0, 0, 0, 0));
    assert(gba_memory_map_add(memory, gb_wram, 0xD000, 0x1000, 0, 0, 0x1000, 0));
    assert(gba_memory_map_add(memory, gb_hram, 0xFF80, sizeof(gb_hram), 0xFFFFFF80, 0, 0, 0));
    assert(gba_memory_map_add(memory, gb_cart_ram, 0xA000, 0x2000, 0, 0, 0, 0));
    assert(gba_memory_map_add(memory, gb_cart_ram, 0x16000, 0x6000, 0, 0, 0x2000, 0));
    if (cgb) assert(gba_memory_map_add(memory, gb_wram + 0x2000, 0x10000, 0x6000, 0, 0, 0, 0));
}

static void expect_byte(RaBridge* bridge, uint32_t address, uint8_t expected) {
    uint8_t value = (uint8_t)~expected;
    assert(ra_bridge_read_memory(bridge, address, &value, 1) == 1 && value == expected);
}

static void expect_unmapped(RaBridge* bridge, uint32_t address, uint32_t length) {
    uint8_t out[4] = {0xA5, 0xA5, 0xA5, 0xA5};
    assert(length <= sizeof(out));
    assert(ra_bridge_read_memory(bridge, address, out, length) == 0);
    for (size_t i = 0; i < sizeof(out); i++) assert(out[i] == 0xA5);
}

static DualDexSystemId gb_system(uint32_t console_id) {
    return console_id == RC_CONSOLE_GAMEBOY_COLOR ? DUALDEX_SYSTEM_GBC : DUALDEX_SYSTEM_GB;
}

static void check_gb_memory(uint32_t console_id) {
    const bool cgb = console_id == RC_CONSOLE_GAMEBOY_COLOR;
    /* Distinct from its neighbours in every bank, so a wrong bank cannot pass. */
    for (size_t i = 0; i < sizeof(gb_wram); i++) gb_wram[i] = (uint8_t)((i >> 12) * 16 + (i & 0xF) + (i >> 8 & 0xF));
    gb_wram[0x0000] = 0x10; gb_wram[0x0FFF] = 0x11;
    gb_wram[0x1000] = 0x20; gb_wram[0x1DFF] = 0x22; gb_wram[0x1FFF] = 0x21;
    for (unsigned bank = 2; bank < 8; bank++) {
        gb_wram[bank * 0x1000] = (uint8_t)(0x80 + bank);
        gb_wram[bank * 0x1000 + 0xFFF] = (uint8_t)(0x90 + bank);
    }
    gb_hram[0] = 0x31; gb_hram[0x7e] = 0x32;
    gb_cart_ram[0] = 0x41; gb_cart_ram[0x1fff] = 0x42; gb_cart_ram[0x2000] = 0x43; gb_cart_ram[0x7fff] = 0x44;

    DualDexGbaRegionTable memory;
    map_gb(&memory, cgb);
    RaBridge* bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    expect_unmapped(bridge, 0xC000, 1); /* no console chosen yet */
    assert(ra_bridge_set_console(bridge, console_id, gb_system(console_id)));

    expect_byte(bridge, 0xC000, 0x10);
    expect_byte(bridge, 0xCFFF, 0x11);
    expect_byte(bridge, 0xD000, 0x20);
    expect_byte(bridge, 0xDFFF, 0x21);
    expect_byte(bridge, 0xE000, 0x10); /* echo RAM */
    expect_byte(bridge, 0xF000, 0x20);
    expect_byte(bridge, 0xFDFF, 0x22);
    expect_byte(bridge, 0xFF80, 0x31);
    expect_byte(bridge, 0xFFFE, 0x32);
    expect_byte(bridge, 0xA000, 0x41);
    expect_byte(bridge, 0xBFFF, 0x42);
    expect_byte(bridge, 0x16000, 0x43);
    expect_byte(bridge, 0x1BFFF, 0x44);
    for (unsigned bank = 2; bank < 8; bank++) {
        const uint32_t base = 0x10000 + (bank - 2) * 0x1000;
        if (cgb) {
            expect_byte(bridge, base, (uint8_t)(0x80 + bank));
            expect_byte(bridge, base + 0xFFF, (uint8_t)(0x90 + bank));
        } else {
            expect_unmapped(bridge, base, 1);
        }
    }

    expect_unmapped(bridge, 0xCFFF, 2);  /* leaves the region */
    expect_unmapped(bridge, 0xDFFF, 2);
    expect_unmapped(bridge, 0xFFFE, 2);
    expect_unmapped(bridge, 0x0000, 4);  /* regions the core did not map */
    expect_unmapped(bridge, 0x8000, 1);
    expect_unmapped(bridge, 0xFEA0, 1);
    expect_unmapped(bridge, 0xFFFF, 1);
    expect_unmapped(bridge, 0x1C000, 1); /* past this cartridge's RAM */
    expect_unmapped(bridge, 0x34000, 1); /* past the console's map */
    expect_unmapped(bridge, 0x02000000, 1);
    expect_unmapped(bridge, UINT32_MAX, 1);

    /* The DMG layout marks 0x10000 as nonexistent even if a core maps it. */
    if (!cgb) {
        map_gb(&memory, true);
        expect_unmapped(bridge, 0x10000, 1);
    }

    /* An unsupported console leaves no layout behind. */
    assert(!ra_bridge_set_console(bridge, RC_CONSOLE_UNKNOWN, DUALDEX_SYSTEM_UNKNOWN));
    expect_unmapped(bridge, 0xC000, 1);
    assert(!ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_64, gb_system(console_id)));
    assert(ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_NDS));
    expect_unmapped(bridge, 0x000000, 1); /* 0x02000000 on DS: not in a GB map */
    assert(!ra_bridge_set_console(NULL, console_id, gb_system(console_id)));
    ra_bridge_destroy(bridge);
}

static void load_synthetic_gb_game(RaBridge* bridge, uint32_t requested, unsigned reported) {
    char body[1024];
    ra_bridge_load_game(bridge, "0123456789abcdef0123456789abcdef", requested, gb_system(requested));
    assert(ra_bridge_game_status(bridge) == RA_GAME_LOADING);
    int written = snprintf(body, sizeof(body),
        "{\"Success\":true,\"GameId\":9,\"Title\":\"Synthetic GB\",\"ConsoleId\":%u,"
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Sets\":[{\"AchievementSetId\":9,\"GameId\":9,\"Title\":\"Core\",\"Type\":\"core\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":77,\"Title\":\"Bank One\",\"Description\":\"Reads bank 1\","
        "\"Flags\":3,\"Points\":5,\"MemAddr\":\"0xHd000=7\",\"Author\":\"Test\","
        "\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1}],\"Leaderboards\":[]}]}", reported);
    assert(written > 0 && (size_t)written < sizeof(body));
    reply(bridge, request(bridge, "r=achievementsets&"), body);
}

static void check_gb_game(uint32_t console_id) {
    DualDexGbaRegionTable memory;
    map_gb(&memory, console_id == RC_CONSOLE_GAMEBOY_COLOR);
    RaBridge* bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    ra_bridge_begin_login(bridge, "SyntheticUser", "test-token", true);
    reply(bridge, request(bridge, "r=login2&"), "{\"Success\":true,\"User\":\"SyntheticUser\",\"Token\":\"test-token\"}");

    /* No request may leave for a console the bridge cannot read. */
    RaServerRequest none;
    ra_bridge_load_game(bridge, "0123456789abcdef0123456789abcdef", RC_CONSOLE_NINTENDO_64, gb_system(console_id));
    assert(ra_bridge_game_status(bridge) == RA_GAME_NO_SET && !ra_bridge_next_request(bridge, &none));

    gb_wram[0x1000] = 0;
    load_synthetic_gb_game(bridge, console_id, console_id);
    reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_is_active(bridge));
    RaUnlockEvent event;
    ra_bridge_do_frame(bridge);
    assert(!ra_bridge_pop_unlock(bridge, &event));
    gb_wram[0x1000] = 7;
    ra_bridge_do_frame(bridge);
    assert(ra_bridge_pop_unlock(bridge, &event) && event.id == 77);
    ra_bridge_destroy(bridge);

    /* A set for another console would be evaluated against the wrong memory layout. */
    bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    ra_bridge_begin_login(bridge, "SyntheticUser", "test-token", true);
    reply(bridge, request(bridge, "r=login2&"), "{\"Success\":true,\"User\":\"SyntheticUser\",\"Token\":\"test-token\"}");
    load_synthetic_gb_game(bridge, console_id, RC_CONSOLE_GAMEBOY_ADVANCE);
    if (ra_bridge_game_status(bridge) == RA_GAME_LOADING)
        reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_game_status(bridge) == RA_GAME_NO_SET && !ra_bridge_is_active(bridge));
    ra_bridge_destroy(bridge);
}

static void check_multisubset_bucket_label_oom(RaBridge* bridge) {
    /* Subset titles > 4 KiB exceed any pre-reserved rc_buffer_t slack from loading the 1-item sets,
     * guaranteeing rc_buffer_alloc() must invoke malloc() for each subset bucket label. */
    char core_title[4096];
    char bonus_title[4096];
    memset(core_title, 'C', sizeof(core_title) - 1);
    core_title[sizeof(core_title) - 1] = '\0';
    memcpy(core_title, "Core_", 5);
    memset(bonus_title, 'B', sizeof(bonus_title) - 1);
    bonus_title[sizeof(bonus_title) - 1] = '\0';
    memcpy(bonus_title, "Bonus_", 6);

    char payload[12288];
    int written = snprintf(payload, sizeof(payload),
        "{\"Success\":true,\"GameId\":100,\"Title\":\"MultiSubset GBA\",\"ConsoleId\":5,"
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Sets\":["
        "{\"AchievementSetId\":100,\"GameId\":100,\"Title\":\"%s\",\"Type\":\"core\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":101,\"Title\":\"Core Ach\",\"Description\":\"Core desc\","
        "\"Flags\":3,\"Points\":5,\"MemAddr\":\"0xH0000=1\",\"Author\":\"Test\","
        "\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1}],"
        "\"Leaderboards\":[{\"ID\":201,\"Title\":\"Core LB\",\"Description\":\"Core LB desc\","
        "\"Mem\":\"STA:0xH0000=1::CAN:0xH0000=2::SUB:0xH0000=3::VAL:0xH0000\","
        "\"Format\":\"VALUE\",\"LowerIsBetter\":false,\"Hidden\":false}]},"
        "{\"AchievementSetId\":101,\"GameId\":101,\"Title\":\"%s\",\"Type\":\"bonus\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":102,\"Title\":\"Bonus Ach\",\"Description\":\"Bonus desc\","
        "\"Flags\":3,\"Points\":10,\"MemAddr\":\"0xH0000=2\",\"Author\":\"Test\","
        "\"BadgeName\":\"2\",\"Created\":1,\"Modified\":1}],"
        "\"Leaderboards\":[{\"ID\":202,\"Title\":\"Bonus LB\",\"Description\":\"Bonus LB desc\","
        "\"Mem\":\"STA:0xH0000=1::CAN:0xH0000=2::SUB:0xH0000=3::VAL:0xH0000\","
        "\"Format\":\"VALUE\",\"LowerIsBetter\":false,\"Hidden\":false}]}"
        "]}",
        core_title, bonus_title);
    assert(written > 0 && (size_t)written < sizeof(payload));

    ra_bridge_load_game(bridge, "11111111111111111111111111111111", RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA);
    assert(ra_bridge_game_status(bridge) == RA_GAME_LOADING);
    reply(bridge, request(bridge, "r=achievementsets&"), payload);
    reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_is_active(bridge));

#ifdef CAN_FAIL_MALLOC
    /* Fail the main list allocation (#1): must return NULL and unlock cleanly. */
    g_fail_malloc_countdown = 1;
    rc_client_achievement_list_t* oom_ach_list = ra_bridge_achievements(bridge);
    int rem = g_fail_malloc_countdown;
    g_fail_malloc_countdown = 0;
    assert(rem == 0 && oom_ach_list == NULL);

    g_fail_malloc_countdown = 1;
    rc_client_leaderboard_list_t* oom_lb_list = ra_bridge_leaderboards(bridge);
    rem = g_fail_malloc_countdown;
    g_fail_malloc_countdown = 0;
    assert(rem == 0 && oom_lb_list == NULL);

    /* Fail the rc_buffer_alloc bucket label allocation (#2) AFTER list allocation (#1) succeeds. */
    g_fail_malloc_countdown = 2;
    rc_client_achievement_list_t* ach_list = ra_bridge_achievements(bridge);
    rem = g_fail_malloc_countdown;
    g_fail_malloc_countdown = 0;
    assert(rem == 0);
    assert(ach_list != NULL && ach_list->num_buckets == 2);
    assert(ach_list->buckets[0].label != NULL && strcmp(ach_list->buckets[0].label, "Locked") == 0);
    assert(ach_list->buckets[1].label != NULL && strstr(ach_list->buckets[1].label, " - Locked") != NULL);
    rc_client_destroy_achievement_list(ach_list);

    /* Subsequent call with memory available allocates the full subset-qualified label. */
    ach_list = ra_bridge_achievements(bridge);
    assert(ach_list != NULL && ach_list->num_buckets == 2);
    assert(ach_list->buckets[0].label != NULL && strstr(ach_list->buckets[0].label, " - Locked") != NULL);
    assert(ach_list->buckets[1].label != NULL && strstr(ach_list->buckets[1].label, " - Locked") != NULL);
    rc_client_destroy_achievement_list(ach_list);

    /* Same label-allocation OOM check for rc_client_create_leaderboard_list. */
    g_fail_malloc_countdown = 2;
    rc_client_leaderboard_list_t* lb_list = ra_bridge_leaderboards(bridge);
    rem = g_fail_malloc_countdown;
    g_fail_malloc_countdown = 0;
    assert(rem == 0);
    assert(lb_list != NULL && lb_list->num_buckets == 2);
    assert(lb_list->buckets[0].label != NULL && strcmp(lb_list->buckets[0].label, "Inactive") == 0);
    assert(lb_list->buckets[1].label != NULL && strstr(lb_list->buckets[1].label, " - Inactive") != NULL);
    rc_client_destroy_leaderboard_list(lb_list);

    lb_list = ra_bridge_leaderboards(bridge);
    assert(lb_list != NULL && lb_list->num_buckets == 2);
    assert(lb_list->buckets[0].label != NULL && strstr(lb_list->buckets[0].label, " - Inactive") != NULL);
    assert(lb_list->buckets[1].label != NULL && strstr(lb_list->buckets[1].label, " - Inactive") != NULL);
    rc_client_destroy_leaderboard_list(lb_list);
#else
    rc_client_achievement_list_t* ach_list = ra_bridge_achievements(bridge);
    assert(ach_list != NULL && ach_list->num_buckets == 2);
    rc_client_destroy_achievement_list(ach_list);
    rc_client_leaderboard_list_t* lb_list = ra_bridge_leaderboards(bridge);
    assert(lb_list != NULL && lb_list->num_buckets == 2);
    rc_client_destroy_leaderboard_list(lb_list);
#endif

    ra_bridge_unload_game(bridge);
}

/* GBA EWRAM and DS main RAM are both 0x02000000, so a DS layout over a GBA session would read. */
static void check_console_bound_to_system(DualDexGbaRegionTable* memory) {
    ewram[0] = 0x21;
    RaBridge* bridge = ra_bridge_create(read_gba, memory);
    assert(bridge);

    const DualDexSystemId systems[] = {
        DUALDEX_SYSTEM_UNKNOWN, DUALDEX_SYSTEM_GBA, DUALDEX_SYSTEM_GB, DUALDEX_SYSTEM_GBC, DUALDEX_SYSTEM_NDS
    };
    const uint32_t consoles[] = {
        RC_CONSOLE_UNKNOWN, RC_CONSOLE_GAMEBOY_ADVANCE, RC_CONSOLE_GAMEBOY, RC_CONSOLE_GAMEBOY_COLOR, RC_CONSOLE_NINTENDO_DS
    };
    for (size_t s = 0; s < 5; s++)
        for (size_t c = 0; c < 5; c++)
            assert(ra_bridge_set_console(bridge, consoles[c], systems[s]) == (s == c && s != 0));

    /* Control: the overlap is real, only the binding prevents it. */
    assert(ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_NDS));
    expect_byte(bridge, 0x000000, 0x21);
    assert(!ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_GBA));
    expect_unmapped(bridge, 0x000000, 1);

    ra_bridge_begin_login(bridge, "SyntheticUser", "test-token", true);
    reply(bridge, request(bridge, "r=login2&"), "{\"Success\":true,\"User\":\"SyntheticUser\",\"Token\":\"test-token\"}");

    /* Neither a foreign console nor an unconfirmed system reaches the server or memory. */
    RaServerRequest none;
    const char* md5 = "0123456789abcdef0123456789abcdef";
    ra_bridge_load_game(bridge, md5, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_GBA);
    assert(ra_bridge_game_status(bridge) == RA_GAME_NO_SET && !ra_bridge_next_request(bridge, &none));
    expect_unmapped(bridge, 0x000000, 1);
    ra_bridge_load_game(bridge, md5, RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_UNKNOWN);
    assert(ra_bridge_game_status(bridge) == RA_GAME_NO_SET && !ra_bridge_next_request(bridge, &none));

    /* The layout is fixed from the lookup until the game is unloaded. */
    ra_bridge_load_game(bridge, md5, RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA);
    for (int active = 0; active < 2; active++) {
        assert(ra_bridge_is_active(bridge) == (active == 1));
        assert(!ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_NDS));
        assert(!ra_bridge_set_console(bridge, RC_CONSOLE_UNKNOWN, DUALDEX_SYSTEM_UNKNOWN));
        assert(ra_bridge_set_console(bridge, RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA));
        expect_byte(bridge, 0x008000, 0x21); /* EWRAM in the GBA layout */
        if (active) break;
        reply(bridge, request(bridge, "r=achievementsets&"),
            "{\"Success\":true,\"GameId\":7,\"Title\":\"Synthetic GBA\",\"ConsoleId\":5,"
            "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
            "\"Sets\":[{\"AchievementSetId\":7,\"GameId\":7,\"Title\":\"Core\",\"Type\":\"core\","
            "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
            "\"Achievements\":[{\"ID\":42,\"Title\":\"A\",\"Description\":\"B\",\"Flags\":3,\"Points\":5,"
            "\"MemAddr\":\"0xH0000=7\",\"Author\":\"Test\",\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1}],"
            "\"Leaderboards\":[]}]}");
        reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    }
    ra_bridge_unload_game(bridge);
    expect_unmapped(bridge, 0x008000, 1);
    assert(ra_bridge_set_console(bridge, RC_CONSOLE_GAMEBOY, DUALDEX_SYSTEM_GB));
    ra_bridge_destroy(bridge);
}

/*
 * The real host, compiled into this file: its core entry points are set directly, so nothing is
 * dlopened and the suite's link line stays the same.
 */
#define DUALDEX_WITH_RCHEEVOS
static void* no_dlopen(const char* path, int flags) { (void)path; (void)flags; return NULL; }
static void* no_dlsym(void* handle, const char* name) { (void)handle; (void)name; return NULL; }
static int no_dlclose(void* handle) { (void)handle; return 0; }
static char* no_dlerror(void) { return NULL; }
#define dlopen no_dlopen
#define dlsym no_dlsym
#define dlclose no_dlclose
#define dlerror no_dlerror
#include "../src/libretro_core_options.c"
#include "../src/libretro_rtc.c"
#include "../src/libretro_host.c"

void pokemon_reader_reset(void) {}

static struct { bool gba, mapped; unsigned forced; } deferred;

/* Like mGBA, publishes the memory map on the first serialize call or frame, not at load. */
static void deferred_setup(void) {
    if (deferred.mapped) return;
    deferred.mapped = true;
    struct retro_memory_descriptor d[2];
    memset(d, 0, sizeof(d));
    if (deferred.gba) {
        d[0].ptr = iwram; d[0].start = DUALDEX_GBA_IWRAM_BASE; d[0].len = sizeof(iwram);
        d[1].ptr = ewram; d[1].start = DUALDEX_GBA_EWRAM_BASE; d[1].len = sizeof(ewram);
    } else {
        d[0].ptr = gb_wram; d[0].start = 0xC000; d[0].len = 0x1000;
        d[1].ptr = gb_wram; d[1].start = 0xD000; d[1].len = 0x1000; d[1].offset = 0x1000;
    }
    struct retro_memory_map map = { d, 2 };
    assert(core_environment_cb(RETRO_ENVIRONMENT_SET_MEMORY_MAPS, &map));
}

static size_t deferred_serialize_size(void) { deferred.forced++; deferred_setup(); return 16; }
static bool deferred_load(const struct retro_game_info* game) { (void)game; deferred.mapped = false; deferred.forced = 0; return true; }
static void deferred_unload(void) {}
static void deferred_port(unsigned port, unsigned device) { (void)port; (void)device; }
static void deferred_av_info(struct retro_system_av_info* info) {
    info->geometry.base_width = deferred.gba ? 240 : 160;
    info->geometry.base_height = deferred.gba ? 160 : 144;
}

/* Loads the ROM and its set without running a frame, as when the game stays paused after a switch. */
static void check_deferred_map(DualDexSystemId system, uint32_t console_id, bool through_host) {
    char rom[] = "/tmp/dualdex_ra_rom_XXXXXX";
    int fd = mkstemp(rom);
    assert(fd >= 0 && write(fd, "x", 1) == 1 && close(fd) == 0);
    deferred.gba = system == DUALDEX_SYSTEM_GBA;
    assert(libretro_host_load_rom_for_system(rom, system));
    assert(unlink(rom) == 0);
    assert(libretro_host_get_gba_region_count() == 0 && libretro_host_get_confirmed_system() == system);

    const char* md5 = "0123456789abcdef0123456789abcdef";
    libretro_host_ra_load_game(md5, console_id); /* no client yet: the core is left alone */
    assert(deferred.forced == 0);
    RaBridge* bridge = libretro_host_ra_client(true);
    assert(bridge);
    ra_bridge_begin_login(bridge, "SyntheticUser", "test-token", true);
    reply(bridge, request(bridge, "r=login2&"), "{\"Success\":true,\"User\":\"SyntheticUser\",\"Token\":\"test-token\"}");

    if (through_host) libretro_host_ra_load_game(md5, console_id);
    else ra_bridge_load_game(bridge, md5, console_id, libretro_host_get_confirmed_system());
    assert(ra_bridge_game_status(bridge) == RA_GAME_LOADING);
    assert(deferred.forced == (through_host ? 1u : 0u));

    uint8_t* watched = deferred.gba ? &ewram[0] : &gb_wram[0x1000];
    *watched = 0;
    char body[1024];
    int written = snprintf(body, sizeof(body),
        "{\"Success\":true,\"GameId\":9,\"Title\":\"Paused\",\"ConsoleId\":%u,"
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Sets\":[{\"AchievementSetId\":9,\"GameId\":9,\"Title\":\"Core\",\"Type\":\"core\","
        "\"ImageIconUrl\":\"https://media.retroachievements.org/Images/001.png\","
        "\"Achievements\":[{\"ID\":88,\"Title\":\"A\",\"Description\":\"B\",\"Flags\":3,\"Points\":5,"
        "\"MemAddr\":\"0xH%s=7\",\"Author\":\"Test\",\"BadgeName\":\"1\",\"Created\":1,\"Modified\":1}],"
        "\"Leaderboards\":[]}]}", (unsigned)console_id, deferred.gba ? "8000" : "d000");
    assert(written > 0 && (size_t)written < sizeof(body));
    reply(bridge, request(bridge, "r=achievementsets&"), body);
    reply(bridge, request(bridge, "r=startsession&"), "{\"Success\":true}");
    assert(ra_bridge_is_active(bridge));

    rc_client_achievement_list_t* list = ra_bridge_achievements(bridge);
    assert(list && list->num_buckets == 1 && list->buckets[0].num_achievements == 1);
    assert(list->buckets[0].bucket_type == (through_host ? RC_CLIENT_ACHIEVEMENT_BUCKET_LOCKED
                                                         : RC_CLIENT_ACHIEVEMENT_BUCKET_UNSUPPORTED));
    rc_client_destroy_achievement_list(list);

    /* Resuming cannot revive a disabled achievement; an enabled one triggers. */
    deferred_setup();
    RaUnlockEvent event;
    ra_bridge_do_frame(bridge);
    assert(!ra_bridge_pop_unlock(bridge, &event));
    *watched = 7;
    ra_bridge_do_frame(bridge);
    assert(ra_bridge_pop_unlock(bridge, &event) == through_host);

    /* A map the core already published is not asked for again. */
    if (through_host) {
        libretro_host_ra_load_game(md5, console_id);
        assert(deferred.forced == 1);
    }
    libretro_host_ra_logout();
    assert(libretro_host_unload_rom());
}

static void check_deferred_maps(void) {
    int core;
    g_core_handle = &core;
    p_retro_load_game = deferred_load;
    p_retro_unload_game = deferred_unload;
    p_retro_deinit = deferred_unload;
    p_retro_set_controller_port_device = deferred_port;
    p_retro_get_system_av_info = deferred_av_info;
    p_retro_serialize_size = deferred_serialize_size;
    for (int through_host = 0; through_host < 2; through_host++) {
        check_deferred_map(DUALDEX_SYSTEM_GBA, RC_CONSOLE_GAMEBOY_ADVANCE, through_host);
        check_deferred_map(DUALDEX_SYSTEM_GB, RC_CONSOLE_GAMEBOY, through_host);
        check_deferred_map(DUALDEX_SYSTEM_GBC, RC_CONSOLE_GAMEBOY_COLOR, through_host);
    }
    libretro_host_cleanup();
}

/* Unloading a DS game leaves GBA EWRAM where its main RAM was; only a new binding may read it. */
static void check_unload_forgets_console(DualDexGbaRegionTable* memory) {
    ewram[0] = 0x21;
    RaBridge* bridge = ra_bridge_create(read_gba, memory);
    assert(bridge);
    for (int round = 0; round < 2; round++) {
        assert(ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_NDS));
        expect_byte(bridge, 0x000000, 0x21);
        ra_bridge_unload_game(bridge);
        expect_unmapped(bridge, 0x000000, 1);
        assert(!ra_bridge_set_console(bridge, RC_CONSOLE_NINTENDO_DS, DUALDEX_SYSTEM_GBA));
        expect_unmapped(bridge, 0x000000, 1);
        assert(ra_bridge_set_console(bridge, RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA));
        expect_byte(bridge, 0x008000, 0x21); /* EWRAM in the GBA layout */
        ra_bridge_unload_game(bridge);
        expect_unmapped(bridge, 0x008000, 1);
    }
    ra_bridge_destroy(bridge);
}

/* DS achievement addresses 0..0x3FFFFF are main RAM; nothing else of the layout is readable. */
static void check_nds_memory(void) {
    static uint8_t main_ram[DUALDEX_NDS_MAIN_RAM_BYTES], dtcm[0x4000];
    DualDexGbaRegionTable memory = {0};
    main_ram[0] = 0x61;
    main_ram[0x40000] = 0x62; /* past the end of a GBA EWRAM */
    main_ram[sizeof(main_ram) - 1] = 0x63;
    dtcm[0] = 0x64;
    /* Mapped well past main RAM, so only the bridge's own bounds can refuse those reads. */
    assert(gba_memory_map_add(&memory, main_ram, 0x02000000, sizeof(main_ram), 0xFF000000, 0x00C00000, 0, 0));
    assert(gba_memory_map_add(&memory, dtcm, 0x0E000000, sizeof(dtcm), 0, 0, 0, 0));
    RaBridge* bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    assert(RC_CONSOLE_NINTENDO_DS == 18);
    assert(!ra_bridge_set_console(bridge, 18, DUALDEX_SYSTEM_UNKNOWN)); /* unconfirmed session */
    expect_unmapped(bridge, 0x000000, 1);
    assert(ra_bridge_set_console(bridge, 18, DUALDEX_SYSTEM_NDS));
    expect_byte(bridge, 0x000000, 0x61);
    expect_byte(bridge, 0x040000, 0x62);
    expect_byte(bridge, 0x3FFFFF, 0x63);
    expect_unmapped(bridge, 0x3FFFFF, 2);
    expect_unmapped(bridge, 0x400000, 1);  /* DSi-only RAM */
    expect_unmapped(bridge, 0x1000000, 1); /* DTCM placeholder */
    expect_unmapped(bridge, 0x02000000, 1);
    expect_unmapped(bridge, UINT32_MAX, 1);
    ra_bridge_destroy(bridge);
}

int main(void) {
    DualDexGbaRegionTable memory = {0};
    assert(gba_memory_map_add(&memory, iwram, DUALDEX_GBA_IWRAM_BASE, sizeof(iwram), 0, 0, 0, 0));
    assert(gba_memory_map_add(&memory, ewram, DUALDEX_GBA_EWRAM_BASE, sizeof(ewram), 0, 0, 0, 0));
    assert(gba_memory_map_add(&memory, sram, 0x0e000000, sizeof(sram), 0, 0, 0, 0));

    RaBridge* bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    assert(ra_bridge_set_console(bridge, RC_CONSOLE_GAMEBOY_ADVANCE, DUALDEX_SYSTEM_GBA));
    check_memory(bridge);
    check_client(bridge);
    check_multisubset_bucket_label_oom(bridge);
    ra_bridge_destroy(bridge);

    bridge = ra_bridge_create(read_gba, &memory);
    assert(bridge);
    ra_bridge_begin_login(bridge, "SyntheticUser", "test-token", true);
    (void)request(bridge, "r=login2&");
    ra_bridge_destroy(bridge); /* signed out while the request is outstanding */
    ra_bridge_destroy(NULL);

    check_console_bound_to_system(&memory);
    check_unload_forgets_console(&memory);
    check_nds_memory();
    check_gb_memory(RC_CONSOLE_GAMEBOY);
    check_gb_memory(RC_CONSOLE_GAMEBOY_COLOR);
    check_gb_game(RC_CONSOLE_GAMEBOY);
    check_gb_game(RC_CONSOLE_GAMEBOY_COLOR);
    check_deferred_maps();
    puts("RetroAchievements bridge checks passed");
    return 0;
}
