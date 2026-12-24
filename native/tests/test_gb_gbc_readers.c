/* ROM-free synthetic WRAM fixture tests for the clean-room Gen 1 (GB) and
 * Gen 2 (GBC) readers. Every fixture byte is authored here; no ROM, save, or
 * emulator core is involved. */
#include "gb_gen1_reader.h"
#include "gbc_gen2_reader.h"

#include <stdio.h>
#include <string.h>

static int g_checks = 0;
static int g_failures = 0;

#define CHECK(cond) \
    do { \
        g_checks++; \
        if (!(cond)) { \
            g_failures++; \
            printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
        } \
    } while (0)

/* ---- synthetic WRAM ------------------------------------------------------ */

typedef struct {
    uint8_t low[0x2000];  /* 0xC000..0xDFFF: bank 0 + physical bank 1 */
    uint8_t high[0x6000]; /* 0x10000..0x15FFF: CGB banks 2..7 */
    int calls;
    int fail_at_call; /* fail the Nth callback (0-based); -1 = never */
    uint32_t last_address;
} Wram;

static void wram_init(Wram* w)
{
    memset(w, 0, sizeof(*w));
    w->fail_at_call = -1;
}

static uint8_t* wram_ptr(Wram* w, uint32_t address, size_t length)
{
    if (address >= 0xC000u && address < 0xE000u && length <= 0xE000u - address) {
        return w->low + (address - 0xC000u);
    }
    if (address >= 0x10000u && address < 0x16000u && length <= 0x16000u - address) {
        return w->high + (address - 0x10000u);
    }
    return NULL;
}

/* Deliberately strict: a single read may not cross a 0x1000 bank boundary. */
static bool wram_read(void* user, uint32_t address, void* out, size_t length)
{
    Wram* w = (Wram*)user;
    int call = w->calls++;
    w->last_address = address;
    if (call == w->fail_at_call || length == 0) {
        return false;
    }
    if ((address & 0xFFFu) + length > 0x1000u) {
        return false;
    }
    const uint8_t* p = wram_ptr(w, address, length);
    if (!p) {
        return false;
    }
    memcpy(out, p, length);
    return true;
}

static void w8(Wram* w, uint32_t address, uint8_t value)
{
    *wram_ptr(w, address, 1) = value;
}

static void wbytes(Wram* w, uint32_t address, const uint8_t* bytes, size_t length)
{
    memcpy(wram_ptr(w, address, length), bytes, length);
}

static void put16(uint8_t* p, uint16_t v)
{
    p[0] = (uint8_t)(v >> 8);
    p[1] = (uint8_t)(v & 0xFF);
}

/* Encodes ASCII letters/digits/space into an 11-byte 0x50-padded name. */
static void wname(Wram* w, uint32_t address, const char* text)
{
    uint8_t raw[11];
    memset(raw, 0x50, sizeof(raw));
    for (size_t i = 0; text[i] && i < 10; i++) {
        char c = text[i];
        if (c >= 'A' && c <= 'Z') raw[i] = (uint8_t)(0x80 + (c - 'A'));
        else if (c >= 'a' && c <= 'z') raw[i] = (uint8_t)(0xA0 + (c - 'a'));
        else if (c >= '0' && c <= '9') raw[i] = (uint8_t)(0xF6 + (c - '0'));
        else raw[i] = 0x7F;
    }
    wbytes(w, address, raw, sizeof(raw));
}

/* Eleven 'A' glyphs: a full name field with no 0x50 terminator. */
static const uint8_t k_unterminated_name[11] = {0x80, 0x80, 0x80, 0x80, 0x80, 0x80,
                                                0x80, 0x80, 0x80, 0x80, 0x80};

static bool all_zero(const void* p, size_t n)
{
    const uint8_t* b = (const uint8_t*)p;
    for (size_t i = 0; i < n; i++) {
        if (b[i] != 0) return false;
    }
    return true;
}

/* ---- Gen 1 fixtures ------------------------------------------------------ */

typedef struct {
    uint8_t species;
    uint16_t hp;
    uint8_t box_level, status, type1, type2, catch_rate;
    uint8_t moves[4];
    uint16_t ot_id;
    uint32_t exp;
    uint16_t stat_exp[5];
    uint8_t dv[2];
    uint8_t pp[4];
    uint8_t level;
    uint16_t stats[5]; /* MaxHP, Atk, Def, Spd, Spc */
} G1Mon;

static void g1_encode_party(const G1Mon* m, uint8_t out[44])
{
    memset(out, 0, 44);
    out[0x00] = m->species;
    put16(out + 0x01, m->hp);
    out[0x03] = m->box_level;
    out[0x04] = m->status;
    out[0x05] = m->type1;
    out[0x06] = m->type2;
    out[0x07] = m->catch_rate;
    memcpy(out + 0x08, m->moves, 4);
    put16(out + 0x0C, m->ot_id);
    out[0x0E] = (uint8_t)(m->exp >> 16);
    out[0x0F] = (uint8_t)(m->exp >> 8);
    out[0x10] = (uint8_t)m->exp;
    for (int i = 0; i < 5; i++) put16(out + 0x11 + 2 * i, m->stat_exp[i]);
    out[0x1B] = m->dv[0];
    out[0x1C] = m->dv[1];
    memcpy(out + 0x1D, m->pp, 4);
    out[0x21] = m->level;
    for (int i = 0; i < 5; i++) put16(out + 0x22 + 2 * i, m->stats[i]);
}

static void g1_encode_battle(const G1Mon* m, uint8_t party_pos, uint8_t out[29])
{
    memset(out, 0, 29);
    out[0] = m->species;
    put16(out + 1, m->hp);
    out[3] = party_pos;
    out[4] = m->status;
    out[5] = m->type1;
    out[6] = m->type2;
    out[7] = m->catch_rate;
    memcpy(out + 8, m->moves, 4);
    out[12] = m->dv[0];
    out[13] = m->dv[1];
    out[14] = m->level;
    for (int i = 0; i < 5; i++) put16(out + 15 + 2 * i, m->stats[i]);
    memcpy(out + 25, m->pp, 4);
}

static const G1Mon k_g1_pikachu = {
    .species = 0x54, .hp = 0x0123, .box_level = 41, .status = 0x40, .type1 = 23, .type2 = 23,
    .catch_rate = 190, .moves = {84, 85, 86, 98}, .ot_id = 0xBEEF, .exp = 0x012345,
    .stat_exp = {0x1122, 0x3344, 0x5566, 0x7788, 0x99AA}, .dv = {0xF7, 0x3C},
    .pp = {0x1E, 0x4F, 0x94, 0xFF}, .level = 42,
    .stats = {0x0134, 0x0101, 0x0099, 0x0156, 0x0088},
};
static const G1Mon k_g1_charizard = {
    .species = 0xB4, .hp = 0, .box_level = 36, .status = 0, .type1 = 20, .type2 = 2,
    .catch_rate = 45, .moves = {52, 53, 0, 0}, .ot_id = 0x0001, .exp = 0x00FFFF,
    .stat_exp = {1, 2, 3, 4, 5}, .dv = {0x00, 0x00}, .pp = {25, 15, 0, 0}, .level = 100,
    .stats = {360, 293, 280, 328, 295},
};
static const G1Mon k_g1_mew = {
    .species = 0x15, .hp = 25, .box_level = 5, .status = 0x08, .type1 = 24, .type2 = 24,
    .catch_rate = 45, .moves = {1, 0, 0, 0}, .ot_id = 0xFFFF, .exp = 135,
    .stat_exp = {0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF, 0xFFFF}, .dv = {0xFF, 0xFF},
    .pp = {35, 0, 0, 0}, .level = 1, .stats = {25, 15, 14, 13, 12},
};
static const G1Mon k_g1_rhydon_enemy = {
    .species = 0x01, .hp = 0x0200, .status = 0x04, .type1 = 4, .type2 = 5, .catch_rate = 60,
    .moves = {30, 23, 39, 43}, .dv = {0x98, 0x88}, .pp = {0x59, 20, 30, 30}, .level = 60,
    .stats = {0x0201, 0x0180, 0x0170, 0x0060, 0x0070},
};

static void g1_put_party_mon(Wram* w, const GbGen1MemoryConfig* cfg, int slot, const G1Mon* m,
                             const char* nick, const char* ot)
{
    uint8_t raw[44];
    g1_encode_party(m, raw);
    wbytes(w, (uint32_t)cfg->party_mons + (uint32_t)slot * 44u, raw, sizeof(raw));
    w8(w, (uint32_t)cfg->party_species + (uint32_t)slot, m->species);
    wname(w, (uint32_t)cfg->party_mon_nicks + (uint32_t)slot * 11u, nick);
    wname(w, (uint32_t)cfg->party_mon_ot + (uint32_t)slot * 11u, ot);
}

static void g1_setup(Wram* w, GbGen1Variant variant, uint8_t battle_type)
{
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    static const uint8_t player_stages[6] = {1, 7, 13, 4, 10, 7};
    static const uint8_t enemy_stages[6] = {7, 8, 6, 13, 1, 2};
    uint8_t raw[29];
    wram_init(w);
    w8(w, cfg->party_count, 3);
    g1_put_party_mon(w, cfg, 0, &k_g1_pikachu, "SPARKY", "RED");
    g1_put_party_mon(w, cfg, 1, &k_g1_charizard, "CHARIZARD", "Blue7");
    g1_put_party_mon(w, cfg, 2, &k_g1_mew, "MEW", "ASH");
    w8(w, (uint32_t)cfg->party_species + 3, 0xFF);
    w8(w, cfg->obtained_badges, 0xA5);

    w8(w, cfg->is_in_battle, battle_type);
    w8(w, cfg->player_mon_number, 2);
    g1_encode_battle(&k_g1_pikachu, 2, raw);
    wbytes(w, cfg->battle_mon, raw, sizeof(raw));
    g1_encode_battle(&k_g1_rhydon_enemy, 0, raw);
    wbytes(w, cfg->enemy_mon, raw, sizeof(raw));
    wbytes(w, cfg->player_stat_levels, player_stages, 6);
    wbytes(w, cfg->enemy_stat_levels, enemy_stages, 6);
}

/* ---- Gen 1 tests --------------------------------------------------------- */

static void test_gen1_species_table(void)
{
    int seen[152];
    int zeros = 0;
    memset(seen, 0, sizeof(seen));
    for (int i = 0; i < 256; i++) {
        uint16_t n = gb_gen1_internal_to_national_species((uint8_t)i);
        CHECK(n <= 151);
        if (n == 0) zeros++;
        else if (n <= 151) seen[n]++;
    }
    for (int n = 1; n <= 151; n++) CHECK(seen[n] == 1);
    CHECK(zeros == 105);

    static const struct { uint8_t id; uint16_t national; } spot[] = {
        {0x00, 0},   {0x01, 112}, {0x02, 115}, {0x03, 32},  {0x04, 35},  {0x05, 21},
        {0x06, 100}, {0x07, 34},  {0x08, 80},  {0x09, 2},   {0x0A, 103}, {0x15, 151},
        {0x1C, 9},   {0x1F, 0},   {0x54, 25},  {0x55, 26},  {0x83, 150}, {0x99, 1},
        {0x9A, 3},   {0xB0, 4},   {0xB1, 7},   {0xB2, 5},   {0xB3, 8},   {0xB4, 6},
        {0x66, 133}, {0x67, 136}, {0x68, 135}, {0x69, 134}, /* Eevee, Flareon, Jolteon, Vaporeon */
        {0xBC, 69},  {0xBD, 70},  {0xBE, 71},  /* Bellsprout line ends the table */
        {0xBF, 0},   {0xC0, 0},   {0xFF, 0},   {0x20, 0},   {0x32, 0},   {0xB5, 0},
        {0x84, 143}, {0x4C, 132}, {0x94, 63},  {0xAA, 137},
    };
    for (size_t i = 0; i < sizeof(spot) / sizeof(spot[0]); i++) {
        CHECK(gb_gen1_internal_to_national_species(spot[i].id) == spot[i].national);
    }
}

static void test_gen1_config(void)
{
    const GbGen1MemoryConfig* rb = gb_gen1_memory_config(GB_GEN1_RED_BLUE);
    const GbGen1MemoryConfig* y = gb_gen1_memory_config(GB_GEN1_YELLOW);
    CHECK(rb && y);
    CHECK(gb_gen1_memory_config((GbGen1Variant)2) == NULL);
    CHECK(gb_gen1_memory_config((GbGen1Variant)-1) == NULL);
    if (!rb || !y) return;
    CHECK(rb->party_count == 0xD163 && rb->party_species == 0xD164 && rb->party_mons == 0xD16B);
    CHECK(rb->party_mon_ot == 0xD273 && rb->party_mon_nicks == 0xD2B5);
    CHECK(rb->is_in_battle == 0xD057 && rb->battle_mon == 0xD014 && rb->enemy_mon == 0xCFE5);
    CHECK(rb->player_mon_number == 0xCC2F && rb->obtained_badges == 0xD356);
    CHECK(rb->player_stat_levels == 0xCD1A && rb->enemy_stat_levels == 0xCD2E);
    CHECK(y->party_count == 0xD162 && y->party_species == 0xD163 && y->party_mons == 0xD16A);
    CHECK(y->party_mon_ot == 0xD272 && y->party_mon_nicks == 0xD2B4);
    CHECK(y->is_in_battle == 0xD056 && y->battle_mon == 0xD013 && y->enemy_mon == 0xCFE4);
    CHECK(y->player_mon_number == 0xCC2F && y->obtained_badges == 0xD355);
    CHECK(y->player_stat_levels == 0xCD1A && y->enemy_stat_levels == 0xCD2E);
    /* Structural consistency: the species list, structs and names are adjacent. */
    CHECK(rb->party_mon_ot == rb->party_mons + 6 * 44 && rb->party_mon_nicks == rb->party_mon_ot + 66);
    CHECK(y->party_mon_ot == y->party_mons + 6 * 44 && y->party_mon_nicks == y->party_mon_ot + 66);
}

static void test_gen1_text(void)
{
    char out[GB_GEN1_NAME_UTF8_BYTES];
    static const uint8_t nido[] = {0x8D, 0x88, 0x83, 0x8E, 0x91, 0x80, 0x8D, 0xEF, 0x50, 0x80, 0x80};
    CHECK(gb_gen1_decode_text(nido, sizeof(nido), out, sizeof(out)) == 10);
    CHECK(strcmp(out, "NIDORAN\xE2\x99\x82") == 0);
    static const uint8_t mixed[] = {0x8C, 0x91, 0xE8, 0x7F, 0x8C, 0xA8, 0xAC, 0xA4, 0xF5, 0xF6, 0xFF};
    CHECK(gb_gen1_decode_text(mixed, sizeof(mixed), out, sizeof(out)) == 13);
    CHECK(strcmp(out, "MR. Mime\xE2\x99\x80" "09") == 0); /* no terminator: all 11 glyphs */
    static const uint8_t punct[] = {0xBA, 0xE1, 0xE2, 0xE3, 0xE6, 0xE7, 0xBD, 0x00, 0x50};
    gb_gen1_decode_text(punct, sizeof(punct), out, sizeof(out));
    CHECK(strcmp(out, "\xC3\xA9PKMN-?!'s?") == 0);
    static const uint8_t empty[] = {0x50};
    CHECK(gb_gen1_decode_text(empty, 1, out, sizeof(out)) == 0 && out[0] == '\0');
    /* Truncation never splits a multi-byte glyph and always terminates. */
    char tiny[4];
    static const uint8_t wide[] = {0x80, 0xEF, 0xEF, 0x50};
    CHECK(gb_gen1_decode_text(wide, sizeof(wide), tiny, sizeof(tiny)) == 1);
    CHECK(strcmp(tiny, "A") == 0);
    CHECK(gb_gen1_decode_text(wide, sizeof(wide), NULL, 8) == 0);
    CHECK(gb_gen1_decode_text(wide, sizeof(wide), tiny, 0) == 0);
    CHECK(gb_gen1_decode_text(NULL, 3, tiny, sizeof(tiny)) == 0 && tiny[0] == '\0');
}

static void test_gen1_struct_parsers(void)
{
    uint8_t raw[44];
    GbGen1Pokemon mon;
    /* Derived HP DV: every combination of the four low bits. */
    for (int bits = 0; bits < 16; bits++) {
        G1Mon m = k_g1_pikachu;
        uint8_t atk = (uint8_t)(0xE | ((bits >> 3) & 1));
        uint8_t def = (uint8_t)(0x4 | ((bits >> 2) & 1));
        uint8_t spd = (uint8_t)(0x8 | ((bits >> 1) & 1));
        uint8_t spc = (uint8_t)(0x2 | (bits & 1));
        m.dv[0] = (uint8_t)((atk << 4) | def);
        m.dv[1] = (uint8_t)((spd << 4) | spc);
        g1_encode_party(&m, raw);
        CHECK(gb_gen1_parse_party_struct(raw, sizeof(raw), &mon));
        CHECK(mon.dvs.attack == atk && mon.dvs.defense == def);
        CHECK(mon.dvs.speed == spd && mon.dvs.special == spc);
        CHECK(mon.dvs.hp == bits);
    }
    g1_encode_party(&k_g1_pikachu, raw);
    CHECK(!gb_gen1_parse_party_struct(raw, 43, &mon) && all_zero(&mon, sizeof(mon)));
    CHECK(!gb_gen1_parse_party_struct(raw, 45, &mon));
    CHECK(!gb_gen1_parse_party_struct(NULL, 44, &mon));
    CHECK(!gb_gen1_parse_party_struct(raw, 44, NULL));

    uint8_t braw[29];
    GbGen1BattleMon bmon;
    g1_encode_battle(&k_g1_pikachu, 0, braw);
    CHECK(gb_gen1_parse_battle_struct(braw, sizeof(braw), &bmon));
    CHECK(!gb_gen1_parse_battle_struct(braw, 28, &bmon) && all_zero(&bmon, sizeof(bmon)));
    CHECK(!gb_gen1_parse_battle_struct(NULL, 29, &bmon));
    CHECK(!gb_gen1_parse_battle_struct(braw, 29, NULL));
}

static void test_gen1_party(GbGen1Variant variant)
{
    Wram w;
    GbGen1PartySnapshot p;
    g1_setup(&w, variant, 0);
    CHECK(gb_gen1_read_party(wram_read, &w, variant, &p));
    CHECK(p.count == 3);
    CHECK(p.badges_mask == 0xA5);

    const GbGen1Pokemon* a = &p.members[0];
    CHECK(a->internal_species == 0x54 && a->national_species == 25);
    CHECK(a->current_hp == 0x0123 && a->max_hp == 0x0134);
    CHECK(a->box_level == 41 && a->level == 42 && a->status == 0x40);
    CHECK(a->type1 == 23 && a->type2 == 23 && a->catch_rate_or_held_item == 190);
    CHECK(a->moves[0] == 84 && a->moves[1] == 85 && a->moves[2] == 86 && a->moves[3] == 98);
    CHECK(a->ot_id == 0xBEEF && a->experience == 0x012345);
    CHECK(a->stat_exp[0] == 0x1122 && a->stat_exp[1] == 0x3344 && a->stat_exp[2] == 0x5566);
    CHECK(a->stat_exp[3] == 0x7788 && a->stat_exp[4] == 0x99AA);
    CHECK(a->dvs.attack == 15 && a->dvs.defense == 7 && a->dvs.speed == 3 && a->dvs.special == 12);
    CHECK(a->dvs.hp == 0xE); /* atk odd, def odd, spd odd, spc even */
    CHECK(a->pp[0] == 30 && a->pp_ups[0] == 0);
    CHECK(a->pp[1] == 15 && a->pp_ups[1] == 1);
    CHECK(a->pp[2] == 20 && a->pp_ups[2] == 2);
    CHECK(a->pp[3] == 63 && a->pp_ups[3] == 3);
    CHECK(a->attack == 0x0101 && a->defense == 0x0099 && a->speed == 0x0156 && a->special == 0x0088);
    CHECK(strcmp(a->nickname, "SPARKY") == 0 && strcmp(a->ot_name, "RED") == 0);

    const GbGen1Pokemon* b = &p.members[1];
    CHECK(b->internal_species == 0xB4 && b->national_species == 6);
    CHECK(b->current_hp == 0 && b->max_hp == 360 && b->level == 100); /* fainted is valid */
    CHECK(b->experience == 0x00FFFF && b->ot_id == 1);
    CHECK(b->dvs.attack == 0 && b->dvs.hp == 0);
    CHECK(b->attack == 293 && b->defense == 280 && b->speed == 328 && b->special == 295);
    CHECK(strcmp(b->nickname, "CHARIZARD") == 0 && strcmp(b->ot_name, "Blue7") == 0);

    const GbGen1Pokemon* c = &p.members[2];
    CHECK(c->internal_species == 0x15 && c->national_species == 151);
    CHECK(c->current_hp == 25 && c->max_hp == 25 && c->level == 1);
    CHECK(c->dvs.attack == 15 && c->dvs.special == 15 && c->dvs.hp == 15);
    CHECK(c->stat_exp[4] == 0xFFFF && c->ot_id == 0xFFFF);
    CHECK(strcmp(c->nickname, "MEW") == 0 && strcmp(c->ot_name, "ASH") == 0);
    CHECK(all_zero(&p.members[3], sizeof(p.members[3]) * 3));

    /* Empty party. */
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    w8(&w, cfg->party_count, 0);
    w8(&w, cfg->party_species, 0xFF);
    CHECK(gb_gen1_read_party(wram_read, &w, variant, &p));
    CHECK(p.count == 0 && p.badges_mask == 0xA5 && all_zero(p.members, sizeof(p.members)));

    /* Full party of six. */
    g1_setup(&w, variant, 0);
    w8(&w, cfg->party_count, 6);
    g1_put_party_mon(&w, cfg, 3, &k_g1_mew, "D", "E");
    g1_put_party_mon(&w, cfg, 4, &k_g1_pikachu, "F", "G");
    g1_put_party_mon(&w, cfg, 5, &k_g1_charizard, "LASTONE", "H");
    w8(&w, (uint32_t)cfg->party_species + 6, 0xFF);
    CHECK(gb_gen1_read_party(wram_read, &w, variant, &p));
    CHECK(p.count == 6 && p.members[5].national_species == 6);
    CHECK(strcmp(p.members[5].nickname, "LASTONE") == 0);
}

static void test_gen1_battle(GbGen1Variant variant)
{
    Wram w;
    GbGen1BattleSnapshot b;
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);

    for (uint8_t type = 1; type <= 2; type++) {
        g1_setup(&w, variant, type);
        CHECK(gb_gen1_read_battle(wram_read, &w, variant, &b));
        CHECK(b.in_battle && b.is_in_battle_raw == type);
        CHECK(b.party_count == 3 && b.active_party_slot == 2 && b.badges_mask == 0xA5);

        CHECK(b.player.internal_species == 0x54 && b.player.national_species == 25);
        CHECK(b.player.current_hp == 0x0123 && b.player.max_hp == 0x0134);
        CHECK(b.player.party_pos == 2 && b.player.level == 42 && b.player.status == 0x40);
        CHECK(b.player.type1 == 23 && b.player.type2 == 23 && b.player.catch_rate == 190);
        CHECK(b.player.moves[0] == 84 && b.player.moves[3] == 98);
        CHECK(b.player.dvs.attack == 15 && b.player.dvs.defense == 7);
        CHECK(b.player.dvs.speed == 3 && b.player.dvs.special == 12 && b.player.dvs.hp == 0xE);
        CHECK(b.player.attack == 0x0101 && b.player.defense == 0x0099);
        CHECK(b.player.speed == 0x0156 && b.player.special == 0x0088);
        CHECK(b.player.pp[1] == 15 && b.player.pp_ups[1] == 1);
        CHECK(b.player.pp[3] == 63 && b.player.pp_ups[3] == 3);

        CHECK(b.enemy.internal_species == 0x01 && b.enemy.national_species == 112);
        CHECK(b.enemy.current_hp == 0x0200 && b.enemy.max_hp == 0x0201);
        CHECK(b.enemy.level == 60 && b.enemy.status == 0x04);
        CHECK(b.enemy.type1 == 4 && b.enemy.type2 == 5 && b.enemy.catch_rate == 60);
        CHECK(b.enemy.moves[0] == 30 && b.enemy.moves[1] == 23);
        CHECK(b.enemy.moves[2] == 39 && b.enemy.moves[3] == 43);
        CHECK(b.enemy.dvs.attack == 9 && b.enemy.dvs.defense == 8);
        CHECK(b.enemy.dvs.speed == 8 && b.enemy.dvs.special == 8 && b.enemy.dvs.hp == 8);
        CHECK(b.enemy.attack == 0x0180 && b.enemy.defense == 0x0170);
        CHECK(b.enemy.speed == 0x0060 && b.enemy.special == 0x0070);
        CHECK(b.enemy.pp[0] == 25 && b.enemy.pp_ups[0] == 1 && b.enemy.pp[3] == 30);

        CHECK(b.player_stages.attack == -6 && b.player_stages.defense == 0);
        CHECK(b.player_stages.speed == 6 && b.player_stages.special == -3);
        CHECK(b.player_stages.accuracy == 3 && b.player_stages.evasion == 0);
        CHECK(b.enemy_stages.attack == 0 && b.enemy_stages.defense == 1);
        CHECK(b.enemy_stages.speed == -1 && b.enemy_stages.special == 6);
        CHECK(b.enemy_stages.accuracy == -6 && b.enemy_stages.evasion == -5);
    }

    /* Inactive: 0, 0xFF (lost) and any other value are "not in battle", and
     * the (garbage) battle state behind them is never read or validated. */
    static const uint8_t inactive[] = {0, 0xFF, 3, 0x80};
    for (size_t i = 0; i < sizeof(inactive); i++) {
        g1_setup(&w, variant, inactive[i]);
        w8(&w, cfg->battle_mon, 0x00);
        w8(&w, cfg->player_stat_levels, 0);
        CHECK(gb_gen1_read_battle(wram_read, &w, variant, &b));
        CHECK(!b.in_battle && b.is_in_battle_raw == inactive[i]);
        CHECK(b.party_count == 0 && all_zero(&b.player, sizeof(b.player)));
        CHECK(all_zero(&b.enemy, sizeof(b.enemy)));
        CHECK(w.calls == 1);
    }
}

/* Runs `read` with the Nth callback failing, for every N the reader reaches. */
#define CHECK_EVERY_READ_FAILURE(w, call_expr, out_ptr, min_reads) \
    do { \
        int n_ = 0; \
        for (;; n_++) { \
            (w)->calls = 0; \
            (w)->fail_at_call = n_; \
            bool ok_ = (call_expr); \
            if ((w)->calls <= n_) { \
                CHECK(ok_); \
                break; \
            } \
            CHECK(!ok_); \
            CHECK(all_zero((out_ptr), sizeof(*(out_ptr)))); \
        } \
        (w)->fail_at_call = -1; \
        CHECK(n_ >= (min_reads)); \
    } while (0)

static void test_gen1_negative(GbGen1Variant variant)
{
    Wram w;
    GbGen1PartySnapshot p;
    GbGen1BattleSnapshot b;
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    const uint32_t mon0 = cfg->party_mons;

#define G1_PARTY_REJECTS(mutation) \
    do { \
        g1_setup(&w, variant, 0); \
        mutation; \
        memset(&p, 0xAA, sizeof(p)); \
        CHECK(!gb_gen1_read_party(wram_read, &w, variant, &p)); \
        CHECK(all_zero(&p, sizeof(p))); \
    } while (0)
#define G1_BATTLE_REJECTS(mutation) \
    do { \
        g1_setup(&w, variant, 2); \
        mutation; \
        memset(&b, 0xAA, sizeof(b)); \
        CHECK(!gb_gen1_read_battle(wram_read, &w, variant, &b)); \
        CHECK(all_zero(&b, sizeof(b))); \
    } while (0)

    /* NULL inputs / unknown variant. */
    g1_setup(&w, variant, 1);
    CHECK(!gb_gen1_read_party(NULL, &w, variant, &p) && all_zero(&p, sizeof(p)));
    CHECK(!gb_gen1_read_party(wram_read, &w, variant, NULL));
    CHECK(!gb_gen1_read_party(wram_read, &w, (GbGen1Variant)7, &p));
    CHECK(!gb_gen1_read_battle(NULL, &w, variant, &b) && all_zero(&b, sizeof(b)));
    CHECK(!gb_gen1_read_battle(wram_read, &w, variant, NULL));
    CHECK(!gb_gen1_read_battle(wram_read, &w, (GbGen1Variant)7, &b));

    /* Every individual callback failure. */
    CHECK_EVERY_READ_FAILURE(&w, gb_gen1_read_party(wram_read, &w, variant, &p), &p, 12);
    CHECK_EVERY_READ_FAILURE(&w, gb_gen1_read_battle(wram_read, &w, variant, &b), &b, 9);

    /* Party validation. */
    G1_PARTY_REJECTS(w8(&w, cfg->party_count, 7));
    G1_PARTY_REJECTS(w8(&w, cfg->party_count, 0xFF));
    G1_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 3, 0x54)); /* no terminator */
    G1_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 3, 0x00));
    G1_PARTY_REJECTS(w8(&w, cfg->party_count, 2)); /* terminator in the wrong place */
    G1_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 1, 0x99)); /* list mismatch */
    G1_PARTY_REJECTS(w8(&w, mon0 + 44, 0x99));                        /* struct mismatch */
    G1_PARTY_REJECTS((w8(&w, mon0, 0x1F), w8(&w, cfg->party_species, 0x1F))); /* MissingNo. */
    G1_PARTY_REJECTS((w8(&w, mon0, 0x00), w8(&w, cfg->party_species, 0x00)));
    G1_PARTY_REJECTS((w8(&w, mon0, 0xBF), w8(&w, cfg->party_species, 0xBF)));
    G1_PARTY_REJECTS(w8(&w, mon0 + 0x21, 0));
    G1_PARTY_REJECTS(w8(&w, mon0 + 0x21, 101));
    G1_PARTY_REJECTS(w8(&w, mon0 + 0x21, 255));
    G1_PARTY_REJECTS(w8(&w, mon0 + 0x02, 0x35)); /* hp 0x0135 > max 0x0134 */
    G1_PARTY_REJECTS(w8(&w, mon0 + 0x01, 0x02));
    G1_PARTY_REJECTS((w8(&w, mon0 + 0x22, 0), w8(&w, mon0 + 0x23, 0))); /* max hp 0 */
    G1_PARTY_REJECTS((w8(&w, mon0 + 0x01, 0), w8(&w, mon0 + 0x02, 0), w8(&w, mon0 + 0x22, 0),
                      w8(&w, mon0 + 0x23, 0)));
    G1_PARTY_REJECTS(w8(&w, mon0 + 2 * 44 + 0x21, 0)); /* last slot is validated too */

    /* Battle validation. */
    G1_BATTLE_REJECTS(w8(&w, cfg->party_count, 7));
    G1_BATTLE_REJECTS(w8(&w, cfg->player_mon_number, 3)); /* == party_count */
    G1_BATTLE_REJECTS(w8(&w, cfg->player_mon_number, 0xFF));
    G1_BATTLE_REJECTS(w8(&w, cfg->party_count, 0));
    G1_BATTLE_REJECTS(w8(&w, cfg->battle_mon, 0x00));
    G1_BATTLE_REJECTS(w8(&w, cfg->battle_mon, 0x1F));
    G1_BATTLE_REJECTS(w8(&w, cfg->enemy_mon, 0xBF));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 14, 0));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 14, 101));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 14, 0));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 14, 101));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 2, 0x35));
    G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 2, 0x02));
    G1_BATTLE_REJECTS((w8(&w, (uint32_t)cfg->enemy_mon + 15, 0),
                       w8(&w, (uint32_t)cfg->enemy_mon + 16, 0)));
    for (uint32_t i = 0; i < 6; i++) {
        G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->player_stat_levels + i, 0));
        G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->player_stat_levels + i, 14));
        G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 0));
        G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 14));
        G1_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 0xFF));
    }
#undef G1_PARTY_REJECTS
#undef G1_BATTLE_REJECTS
}

/* ---- Gen 1 location, PC box and battle field ------------------------------ */

static void g1_setup_box(Wram* w, const GbGen1MemoryConfig* cfg, uint8_t count)
{
    static const G1Mon* const mons[3] = {&k_g1_pikachu, &k_g1_charizard, &k_g1_mew};
    wram_init(w);
    w8(w, cfg->current_box_num, 0x80 | 11);
    w8(w, cfg->box_count, count);
    for (uint32_t i = 0; i < count; i++) {
        uint8_t raw[44];
        g1_encode_party(mons[i % 3], raw);
        wbytes(w, cfg->box_mons + i * 33u, raw, 33);
        w8(w, cfg->box_species + i, mons[i % 3]->species);
        wname(w, cfg->box_mon_ot + i * 11u, i == 19 ? "LASTOT" : "RED");
        wname(w, cfg->box_mon_nicks + i * 11u, i == 19 ? "LASTNICK" : "SPARKY");
    }
    w8(w, (uint32_t)cfg->box_species + count, 0xFF);
}

static void test_gen1_location(GbGen1Variant variant)
{
    Wram w;
    GbGen1LocationSnapshot l;
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    const uint32_t d = variant == GB_GEN1_YELLOW ? 1 : 0;
    CHECK(cfg->cur_map == 0xD35E - d && cfg->y_coord == 0xD361 - d && cfg->x_coord == 0xD362 - d);
    CHECK(cfg->current_box_num == 0xD5A0 - d);

    /* One badge at a time, so a mis-ordered or masked bit cannot hide. */
    for (int bit = 0; bit < 8; bit++) {
        wram_init(&w);
        w8(&w, cfg->obtained_badges, (uint8_t)(1u << bit));
        w8(&w, cfg->cur_map, 0x06);
        w8(&w, cfg->x_coord, 41);
        w8(&w, cfg->y_coord, 10);
        w8(&w, cfg->current_box_num, 0x03);
        CHECK(gb_gen1_read_badges_and_location(wram_read, &w, variant, &l));
        CHECK(l.badges_mask == 1u << bit && l.map_id == 6 && l.x == 41 && l.y == 10);
        CHECK(l.current_box == 4 && !l.has_changed_boxes);
    }
    CHECK(GB_GEN1_BADGE_BOULDER == 0x01 && GB_GEN1_BADGE_EARTH == 0x80);
    w8(&w, cfg->current_box_num, 0x80 | 11);
    CHECK(gb_gen1_read_badges_and_location(wram_read, &w, variant, &l));
    CHECK(l.current_box == 12 && l.has_changed_boxes);

    /* The last map id is 0xF7 in Red/Blue and 0xF8 (beach house) in Yellow. */
    for (int id = 0; id < 256; id++) {
        w8(&w, cfg->cur_map, (uint8_t)id);
        memset(&l, 0xAA, sizeof(l));
        bool ok = gb_gen1_read_badges_and_location(wram_read, &w, variant, &l);
        CHECK(ok == (id < (variant == GB_GEN1_YELLOW ? 0xF9 : 0xF8)));
        CHECK(ok ? l.map_id == id : all_zero(&l, sizeof(l)));
    }
    w8(&w, cfg->cur_map, 0);
    for (int box = 0; box < 256; box++) {
        w8(&w, cfg->current_box_num, (uint8_t)box);
        CHECK(gb_gen1_read_badges_and_location(wram_read, &w, variant, &l) == ((box & 0x7F) < 12));
    }
    w8(&w, cfg->current_box_num, 0);
    CHECK_EVERY_READ_FAILURE(&w, gb_gen1_read_badges_and_location(wram_read, &w, variant, &l), &l, 5);
    memset(&l, 0xAA, sizeof(l));
    CHECK(!gb_gen1_read_badges_and_location(NULL, &w, variant, &l) && all_zero(&l, sizeof(l)));
    CHECK(!gb_gen1_read_badges_and_location(wram_read, &w, variant, NULL));
    CHECK(!gb_gen1_read_badges_and_location(wram_read, &w, (GbGen1Variant)7, &l));
}

static void test_gen1_pc_box(GbGen1Variant variant)
{
    static Wram w;
    static GbGen1PcBoxSnapshot b;
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    CHECK(cfg->box_count == (variant == GB_GEN1_YELLOW ? 0xDA7F : 0xDA80));
    CHECK(cfg->box_species == cfg->box_count + 1 && cfg->box_mons == cfg->box_species + 21);
    CHECK(cfg->box_mon_ot == cfg->box_mons + 20 * 33 && cfg->box_mon_nicks == cfg->box_mon_ot + 220);

    g1_setup_box(&w, cfg, 3);
    CHECK(gb_gen1_read_current_pc_box(wram_read, &w, variant, &b));
    CHECK(b.box_number == 12 && b.count == 3);
    const GbGen1Pokemon* a = &b.members[0];
    CHECK(a->internal_species == 0x54 && a->national_species == 25 && a->current_hp == 0x0123);
    CHECK(a->box_level == 41 && a->level == 41 && a->status == 0x40); /* box level, not 42 */
    CHECK(a->type1 == 23 && a->catch_rate_or_held_item == 190 && a->moves[3] == 98);
    CHECK(a->ot_id == 0xBEEF && a->experience == 0x012345 && a->stat_exp[4] == 0x99AA);
    CHECK(a->dvs.attack == 15 && a->dvs.special == 12 && a->dvs.hp == 0xE);
    CHECK(a->pp[3] == 63 && a->pp_ups[3] == 3);
    CHECK(a->max_hp == 0 && a->attack == 0 && a->defense == 0 && a->speed == 0 && a->special == 0);
    CHECK(strcmp(a->nickname, "SPARKY") == 0 && strcmp(a->ot_name, "RED") == 0);
    CHECK(b.members[1].national_species == 6 && b.members[2].national_species == 151);
    CHECK(all_zero(&b.members[3], sizeof(b.members[3]) * 17));

    g1_setup_box(&w, cfg, 0);
    CHECK(gb_gen1_read_current_pc_box(wram_read, &w, variant, &b));
    CHECK(b.count == 0 && all_zero(b.members, sizeof(b.members)));

    g1_setup_box(&w, cfg, 20);
    CHECK(gb_gen1_read_current_pc_box(wram_read, &w, variant, &b));
    CHECK(b.count == 20 && b.members[19].national_species == 6);
    CHECK(strcmp(b.members[19].nickname, "LASTNICK") == 0);
    CHECK(strcmp(b.members[19].ot_name, "LASTOT") == 0);

#define G1_BOX_REJECTS(mutation) \
    do { \
        g1_setup_box(&w, cfg, 3); \
        mutation; \
        memset(&b, 0xAA, sizeof(b)); \
        CHECK(!gb_gen1_read_current_pc_box(wram_read, &w, variant, &b)); \
        CHECK(all_zero(&b, sizeof(b))); \
    } while (0)
    G1_BOX_REJECTS(w8(&w, cfg->box_count, 21));
    G1_BOX_REJECTS(w8(&w, cfg->box_count, 0xFF));
    G1_BOX_REJECTS(w8(&w, cfg->box_count, 2));
    G1_BOX_REJECTS(w8(&w, cfg->box_count, 4));
    G1_BOX_REJECTS(w8(&w, cfg->current_box_num, 12));
    G1_BOX_REJECTS(w8(&w, (uint32_t)cfg->box_species + 3, 0x54));
    G1_BOX_REJECTS(w8(&w, (uint32_t)cfg->box_species + 1, 0x99)); /* list mismatch */
    G1_BOX_REJECTS((w8(&w, cfg->box_species, 0x1F), w8(&w, cfg->box_mons, 0x1F))); /* MissingNo. */
    G1_BOX_REJECTS(w8(&w, (uint32_t)cfg->box_mons + 3, 0));
    G1_BOX_REJECTS(w8(&w, (uint32_t)cfg->box_mons + 2 * 33 + 3, 101));
    /* An OT or nickname with no 0x50 terminator, in the first and last occupied slot. */
    for (uint32_t slot = 0; slot < 3; slot += 2) {
        G1_BOX_REJECTS(wbytes(&w, cfg->box_mon_ot + slot * 11, k_unterminated_name, 11));
        G1_BOX_REJECTS(wbytes(&w, cfg->box_mon_nicks + slot * 11, k_unterminated_name, 11));
    }
#undef G1_BOX_REJECTS
    /* A terminator in the last byte is enough, and unoccupied slots are not validated. */
    g1_setup_box(&w, cfg, 3);
    wbytes(&w, cfg->box_mon_nicks, k_unterminated_name, 10);
    wbytes(&w, cfg->box_mon_ot + 3 * 11, k_unterminated_name, 11);
    wbytes(&w, cfg->box_mon_nicks + 3 * 11, k_unterminated_name, 11);
    CHECK(gb_gen1_read_current_pc_box(wram_read, &w, variant, &b) && b.count == 3);
    CHECK(strcmp(b.members[0].nickname, "AAAAAAAAAA") == 0);

    g1_setup_box(&w, cfg, 3);
    CHECK_EVERY_READ_FAILURE(&w, gb_gen1_read_current_pc_box(wram_read, &w, variant, &b), &b, 12);
    CHECK(!gb_gen1_read_current_pc_box(NULL, &w, variant, &b) && all_zero(&b, sizeof(b)));
    CHECK(!gb_gen1_read_current_pc_box(wram_read, &w, variant, NULL));
    CHECK(!gb_gen1_read_current_pc_box(wram_read, &w, (GbGen1Variant)7, &b));

    uint8_t raw[44];
    GbGen1Pokemon mon;
    g1_encode_party(&k_g1_pikachu, raw);
    CHECK(gb_gen1_parse_box_struct(raw, 33, &mon));
    CHECK(!gb_gen1_parse_box_struct(raw, 32, &mon) && all_zero(&mon, sizeof(mon)));
    CHECK(!gb_gen1_parse_box_struct(raw, 44, &mon));
    CHECK(!gb_gen1_parse_box_struct(NULL, 33, &mon) && !gb_gen1_parse_box_struct(raw, 33, NULL));
}

static uint32_t g1_volatile_bits(const GbGen1BattleVolatiles* v)
{
    const bool flags[14] = {v->charging, v->invulnerable, v->confused, v->x_accuracy, v->mist,
                            v->focus_energy, v->substitute, v->must_recharge, v->raging, v->seeded,
                            v->badly_poisoned, v->light_screen, v->reflect, v->transformed};
    uint32_t bits = 0;
    for (int i = 0; i < 14; i++) bits |= (uint32_t)flags[i] << i;
    return bits;
}

static void test_gen1_battle_field(GbGen1Variant variant)
{
    /* Expected flag index for each status bit; -1 = not surfaced. */
    static const int expect[24] = {-1, -1, -1, -1, 0, -1, 1, 2, 3, 4, 5, -1, 6, 7, 8, 9,
                                   10, 11, 12, 13, -1, -1, -1, -1};
    Wram w;
    GbGen1BattleFieldSnapshot f;
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    CHECK(cfg->player_battle_status == (variant == GB_GEN1_YELLOW ? 0xD061 : 0xD062));
    CHECK(cfg->enemy_battle_status == cfg->player_battle_status + 5);
    for (int side = 0; side < 2; side++) {
        for (uint32_t bit = 0; bit < 24; bit++) {
            g1_setup(&w, variant, 2);
            w8(&w, (side ? cfg->enemy_battle_status : cfg->player_battle_status) + bit / 8,
               (uint8_t)(1u << (bit % 8)));
            CHECK(gb_gen1_read_battle_field(wram_read, &w, variant, &f));
            const GbGen1BattleVolatiles* set = side ? &f.enemy : &f.player;
            const GbGen1BattleVolatiles* other = side ? &f.player : &f.enemy;
            CHECK(g1_volatile_bits(set) == (expect[bit] < 0 ? 0u : 1u << expect[bit]));
            CHECK((set->status1 | (uint32_t)set->status2 << 8 | (uint32_t)set->status3 << 16) ==
                  1u << bit);
            CHECK(all_zero(other, sizeof(*other)));
        }
    }
    g1_setup(&w, variant, 1);
    w8(&w, (uint32_t)cfg->enemy_battle_status + 2, 0x06);
    CHECK(gb_gen1_read_battle_field(wram_read, &w, variant, &f));
    CHECK(f.enemy.light_screen && f.enemy.reflect && !f.player.reflect);
    CHECK(f.battle.in_battle && f.battle.player.national_species == 25);
    CHECK(f.battle.badges_mask == 0xA5 && f.battle.player_stages.attack == -6);
    CHECK(f.battle.enemy_stages.special == 6);
    CHECK_EVERY_READ_FAILURE(&w, gb_gen1_read_battle_field(wram_read, &w, variant, &f), &f, 11);

    /* Stale volatile flags are not reported outside battle. */
    g1_setup(&w, variant, 0);
    w8(&w, (uint32_t)cfg->player_battle_status + 2, 0xFF);
    CHECK(gb_gen1_read_battle_field(wram_read, &w, variant, &f));
    CHECK(!f.battle.in_battle && all_zero(&f, sizeof(f)));
    /* An invalid battle fails the whole field read. */
    g1_setup(&w, variant, 1);
    w8(&w, cfg->enemy_stat_levels, 14);
    memset(&f, 0xAA, sizeof(f));
    CHECK(!gb_gen1_read_battle_field(wram_read, &w, variant, &f) && all_zero(&f, sizeof(f)));
    CHECK(!gb_gen1_read_battle_field(NULL, &w, variant, &f));
    CHECK(!gb_gen1_read_battle_field(wram_read, &w, variant, NULL));
    CHECK(!gb_gen1_read_battle_field(wram_read, &w, (GbGen1Variant)7, &f));
}

/* ---- Gen 2 fixtures ------------------------------------------------------ */

typedef struct {
    uint8_t species, item;
    uint8_t moves[4];
    uint16_t ot_id;
    uint32_t exp;
    uint16_t stat_exp[5];
    uint8_t dv[2];
    uint8_t pp[4];
    uint8_t happiness, pokerus;
    uint16_t caught;
    uint8_t level, status;
    uint16_t hp;
    uint16_t stats[6]; /* MaxHP, Atk, Def, Spd, SpAtk, SpDef */
    uint8_t type1, type2;
} G2Mon;

static void g2_encode_party(const G2Mon* m, uint8_t out[48])
{
    memset(out, 0, 48);
    out[0x00] = m->species;
    out[0x01] = m->item;
    memcpy(out + 0x02, m->moves, 4);
    put16(out + 0x06, m->ot_id);
    out[0x08] = (uint8_t)(m->exp >> 16);
    out[0x09] = (uint8_t)(m->exp >> 8);
    out[0x0A] = (uint8_t)m->exp;
    for (int i = 0; i < 5; i++) put16(out + 0x0B + 2 * i, m->stat_exp[i]);
    out[0x15] = m->dv[0];
    out[0x16] = m->dv[1];
    memcpy(out + 0x17, m->pp, 4);
    out[0x1B] = m->happiness;
    out[0x1C] = m->pokerus;
    put16(out + 0x1D, m->caught);
    out[0x1F] = m->level;
    out[0x20] = m->status;
    out[0x21] = 0xEE; /* unused byte must be ignored */
    put16(out + 0x22, m->hp);
    for (int i = 0; i < 6; i++) put16(out + 0x24 + 2 * i, m->stats[i]);
}

static void g2_encode_battle(const G2Mon* m, uint8_t out[32])
{
    memset(out, 0, 32);
    out[0] = m->species;
    out[1] = m->item;
    memcpy(out + 2, m->moves, 4);
    out[6] = m->dv[0];
    out[7] = m->dv[1];
    memcpy(out + 8, m->pp, 4);
    out[12] = m->happiness;
    out[13] = m->level;
    out[14] = m->status;
    out[15] = 0xEE; /* unused */
    put16(out + 16, m->hp);
    for (int i = 0; i < 6; i++) put16(out + 18 + 2 * i, m->stats[i]);
    out[30] = m->type1;
    out[31] = m->type2;
}

static const G2Mon k_g2_typhlosion = {
    .species = 157, .item = 0x8A, .moves = {53, 172, 98, 108}, .ot_id = 0xC0DE, .exp = 0x0ABCDE,
    .stat_exp = {0x0102, 0x0304, 0x0506, 0x0708, 0x090A}, .dv = {0xDA, 0xA9},
    .pp = {0xCF, 0x59, 0x9E, 0x14}, .happiness = 200, .pokerus = 0x12, .caught = 0x8A1B,
    .level = 55, .status = 0x10, .hp = 0x00A1,
    .stats = {0x00B4, 0x0085, 0x0072, 0x0093, 0x00A0, 0x0081}, .type1 = 20, .type2 = 20,
};
static const G2Mon k_g2_togepi_egg = { /* struct species is the hatchling */
    .species = 175, .item = 0, .moves = {45, 204, 0, 0}, .ot_id = 0xC0DE, .exp = 125,
    .dv = {0x12, 0x34}, .pp = {40, 20, 0, 0}, .happiness = 20, .level = 5, .hp = 0,
    .stats = {0, 0, 0, 0, 0, 0},
};
static const G2Mon k_g2_shiny_gyarados = {
    .species = 130, .item = 0, .moves = {56, 82, 43, 37}, .ot_id = 0x0000, .exp = 0xFFFFFF,
    .stat_exp = {0xFFFF, 0, 0xFFFF, 0, 0xFFFF}, .dv = {0xEA, 0xAA},
    .pp = {5, 10, 30, 20}, .happiness = 70, .level = 30, .hp = 100,
    .stats = {100, 0x0141, 0x0062, 0x0063, 0x0041, 0x0142}, .type1 = 21, .type2 = 2,
};
static const G2Mon k_g2_celebi_enemy = {
    .species = 251, .item = 0x6D, .moves = {73, 105, 246, 248}, .dv = {0xFF, 0xFF},
    .pp = {10, 0x45, 5, 15}, .happiness = 100, .level = 100, .status = 0x03, .hp = 1,
    .stats = {0x0194, 0x012C, 0x012D, 0x012E, 0x012F, 0x0130}, .type1 = 24, .type2 = 22,
};

static void g2_put_party_mon(Wram* w, const GbcGen2MemoryConfig* cfg, int slot, const G2Mon* m,
                             uint8_t list_species, const char* nick, const char* ot)
{
    uint8_t raw[48];
    g2_encode_party(m, raw);
    wbytes(w, (uint32_t)cfg->party_mons + (uint32_t)slot * 48u, raw, sizeof(raw));
    w8(w, (uint32_t)cfg->party_species + (uint32_t)slot, list_species);
    wname(w, (uint32_t)cfg->party_mon_nicks + (uint32_t)slot * 11u, nick);
    wname(w, (uint32_t)cfg->party_mon_ot + (uint32_t)slot * 11u, ot);
}

static void g2_setup(Wram* w, GbcGen2Variant variant, uint8_t battle_mode)
{
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    static const uint8_t player_stages[7] = {13, 1, 7, 9, 5, 8, 6};
    static const uint8_t enemy_stages[7] = {7, 7, 7, 1, 13, 2, 12};
    uint8_t raw[32];
    wram_init(w);
    /* Poison CGB banks 2..7: fixed-bank reads must never land there. */
    memset(w->high, 0xCC, sizeof(w->high));
    w8(w, cfg->party_count, 3);
    g2_put_party_mon(w, cfg, 0, &k_g2_typhlosion, 157, "BLAZE", "GOLD");
    g2_put_party_mon(w, cfg, 1, &k_g2_togepi_egg, 0xFD, "EGG", "GOLD");
    g2_put_party_mon(w, cfg, 2, &k_g2_shiny_gyarados, 130, "GYARADOS", "Lance");
    w8(w, (uint32_t)cfg->party_species + 3, 0xFF);

    w8(w, cfg->battle_mode, battle_mode);
    w8(w, cfg->cur_battle_mon, 2);
    g2_encode_battle(&k_g2_typhlosion, raw);
    wbytes(w, cfg->battle_mon, raw, sizeof(raw));
    g2_encode_battle(&k_g2_celebi_enemy, raw);
    wbytes(w, cfg->enemy_mon, raw, sizeof(raw));
    wbytes(w, cfg->player_stat_levels, player_stages, 7);
    wbytes(w, cfg->enemy_stat_levels, enemy_stages, 7);
}

/* ---- Gen 2 tests --------------------------------------------------------- */

static void test_gen2_bank_addressing(void)
{
    uint32_t addr = 0xDEADBEEF;
    CHECK(gbc_gen2_wram_bank_to_linear_addr(0, 0xC000, &addr) && addr == 0xC000);
    CHECK(gbc_gen2_wram_bank_to_linear_addr(0, 0xCFFF, &addr) && addr == 0xCFFF);
    CHECK(gbc_gen2_wram_bank_to_linear_addr(1, 0xD000, &addr) && addr == 0xD000);
    CHECK(gbc_gen2_wram_bank_to_linear_addr(1, 0xDFFF, &addr) && addr == 0xDFFF);
    for (uint8_t bank = 2; bank <= 7; bank++) {
        uint32_t base = 0x10000u + (uint32_t)(bank - 2) * 0x1000u;
        CHECK(gbc_gen2_wram_bank_to_linear_addr(bank, 0xD000, &addr) && addr == base);
        CHECK(gbc_gen2_wram_bank_to_linear_addr(bank, 0xD123, &addr) && addr == base + 0x123);
        CHECK(gbc_gen2_wram_bank_to_linear_addr(bank, 0xDFFF, &addr) && addr == base + 0xFFF);
    }
    CHECK(gbc_gen2_wram_bank_to_linear_addr(2, 0xD000, &addr) && addr == 0x10000);
    CHECK(gbc_gen2_wram_bank_to_linear_addr(7, 0xDFFF, &addr) && addr == 0x15FFF);

    /* Rejections leave the output untouched. */
    addr = 0xDEADBEEF;
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(0, 0xD000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(0, 0xBFFF, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(1, 0xC000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(1, 0xCFFF, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(1, 0xE000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(2, 0xC000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(7, 0xE000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(7, 0xFFFF, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(8, 0xD000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(9, 0xC000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(0xFF, 0xD000, &addr));
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(0, 0x0000, &addr));
    CHECK(addr == 0xDEADBEEF);
    CHECK(!gbc_gen2_wram_bank_to_linear_addr(1, 0xD000, NULL));

    /* Banked reads against distinct per-bank content. */
    Wram w;
    uint8_t buf[4];
    wram_init(&w);
    w8(&w, 0xC000, 0xB0);
    w8(&w, 0xCFFF, 0x0F);
    w8(&w, 0xD000, 0xB1);
    w8(&w, 0xDFFE, 0x1E);
    w8(&w, 0xDFFF, 0x1F);
    for (uint8_t bank = 2; bank <= 7; bank++) {
        uint32_t base = 0x10000u + (uint32_t)(bank - 2) * 0x1000u;
        w8(&w, base, (uint8_t)(0xB0 + bank));
        w8(&w, base + 0x777, (uint8_t)(0x70 + bank));
        w8(&w, base + 0xFFE, (uint8_t)(0xE0 + bank));
        w8(&w, base + 0xFFF, (uint8_t)(0xF0 + bank));
    }
    CHECK(gbc_gen2_read_wram_bank(wram_read, &w, 0, 0xC000, buf, 1) && buf[0] == 0xB0);
    CHECK(w.last_address == 0xC000);
    CHECK(gbc_gen2_read_wram_bank(wram_read, &w, 0, 0xCFFF, buf, 1) && buf[0] == 0x0F);
    CHECK(gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xD000, buf, 1) && buf[0] == 0xB1);
    CHECK(w.last_address == 0xD000);
    CHECK(gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xDFFE, buf, 2));
    CHECK(buf[0] == 0x1E && buf[1] == 0x1F);
    for (uint8_t bank = 2; bank <= 7; bank++) {
        uint32_t base = 0x10000u + (uint32_t)(bank - 2) * 0x1000u;
        CHECK(gbc_gen2_read_wram_bank(wram_read, &w, bank, 0xD000, buf, 1));
        CHECK(buf[0] == 0xB0 + bank && w.last_address == base);
        CHECK(gbc_gen2_read_wram_bank(wram_read, &w, bank, 0xD777, buf, 1));
        CHECK(buf[0] == 0x70 + bank && w.last_address == base + 0x777);
        CHECK(gbc_gen2_read_wram_bank(wram_read, &w, bank, 0xDFFE, buf, 2));
        CHECK(buf[0] == 0xE0 + bank && buf[1] == 0xF0 + bank);
    }
    /* A whole bank in one read is the largest legal request. */
    static uint8_t whole[0x1000];
    CHECK(gbc_gen2_read_wram_bank(wram_read, &w, 7, 0xD000, whole, sizeof(whole)));
    CHECK(whole[0] == 0xB7 && whole[0x777] == 0x77 && whole[0xFFF] == 0xF7);

    /* Rejections never reach the callback. */
    w.calls = 0;
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xDFFF, buf, 2)); /* spill */
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 0, 0xCFFF, buf, 2)); /* into bank 1 */
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 2, 0xDFFF, buf, 2)); /* into bank 3 */
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 7, 0xDFFD, buf, 4));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 7, 0xD001, whole, sizeof(whole)));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 8, 0xD000, buf, 1));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 0, 0xD000, buf, 1));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 2, 0xC000, buf, 1));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xD000, buf, 0));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xD000, buf, (size_t)-1));
    CHECK(!gbc_gen2_read_wram_bank(NULL, &w, 1, 0xD000, buf, 1));
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 1, 0xD000, NULL, 1));
    CHECK(w.calls == 0);
    /* Callback failure propagates. */
    w.fail_at_call = 0;
    CHECK(!gbc_gen2_read_wram_bank(wram_read, &w, 3, 0xD000, buf, 1));
}

static void test_gen2_config(void)
{
    const GbcGen2MemoryConfig* gs = gbc_gen2_memory_config(GBC_GEN2_GOLD_SILVER);
    const GbcGen2MemoryConfig* c = gbc_gen2_memory_config(GBC_GEN2_CRYSTAL);
    CHECK(gs && c);
    CHECK(gbc_gen2_memory_config((GbcGen2Variant)2) == NULL);
    CHECK(gbc_gen2_memory_config((GbcGen2Variant)-1) == NULL);
    if (!gs || !c) return;
    CHECK(gs->party_count == 0xDA22 && gs->party_species == 0xDA23 && gs->party_mons == 0xDA2A);
    CHECK(gs->party_mon_ot == 0xDB4A && gs->party_mon_nicks == 0xDB8C);
    CHECK(gs->battle_mode == 0xD116 && gs->enemy_mon == 0xD0EF);
    CHECK(gs->battle_mon == 0xCB0C && gs->cur_battle_mon == 0xCFC6);
    CHECK(gs->player_stat_levels == 0xCBAA && gs->enemy_stat_levels == 0xCBB2);
    CHECK(c->party_count == 0xDCD7 && c->party_species == 0xDCD8 && c->party_mons == 0xDCDF);
    CHECK(c->party_mon_ot == 0xDDFF && c->party_mon_nicks == 0xDE41);
    CHECK(c->battle_mode == 0xD22D && c->enemy_mon == 0xD206);
    CHECK(c->battle_mon == 0xC62C && c->cur_battle_mon == 0xD0D4);
    CHECK(c->player_stat_levels == 0xC6CC && c->enemy_stat_levels == 0xC6D4);
    CHECK(gs->party_mon_ot == gs->party_mons + 6 * 48 && gs->party_mon_nicks == gs->party_mon_ot + 66);
    CHECK(c->party_mon_ot == c->party_mons + 6 * 48 && c->party_mon_nicks == c->party_mon_ot + 66);
}

static void test_gen2_text_and_shiny(void)
{
    char out[GBC_GEN2_NAME_UTF8_BYTES];
    static const uint8_t raw[] = {0x85, 0xA0, 0xB1, 0xA5, 0xA4, 0xB3, 0xA2, 0xA7, 0xD0, 0x50, 0x80};
    CHECK(gbc_gen2_decode_text(raw, sizeof(raw), out, sizeof(out)) == 10);
    CHECK(strcmp(out, "Farfetch'd") == 0);
    static const uint8_t punct[] = {0xEA, 0xE9, 0xC0, 0xC5, 0xEF, 0xF5, 0xE1, 0xE2, 0x7F, 0xF6, 0xBA};
    gbc_gen2_decode_text(punct, sizeof(punct), out, sizeof(out));
    /* 0xBA is e-acute only in Gen 1; in Gen 2 it is unmapped. */
    CHECK(strcmp(out, "\xC3\xA9&\xC3\x84\xC3\xBC\xE2\x99\x82\xE2\x99\x80PKMN 0?") == 0);
    char tiny[3];
    CHECK(gbc_gen2_decode_text(punct, sizeof(punct), tiny, sizeof(tiny)) == 2);
    CHECK(strcmp(tiny, "\xC3\xA9") == 0);
    CHECK(gbc_gen2_decode_text(punct, sizeof(punct), NULL, 4) == 0);
    CHECK(gbc_gen2_decode_text(NULL, 4, tiny, sizeof(tiny)) == 0 && tiny[0] == '\0');

    /* Exhaustive shiny rule over all 65536 DV words: exactly 8 are shiny. */
    int shiny = 0;
    for (uint32_t word = 0; word < 0x10000u; word++) {
        G2Mon m = k_g2_typhlosion;
        uint8_t enc[48];
        GbcGen2Pokemon mon;
        m.dv[0] = (uint8_t)(word >> 8);
        m.dv[1] = (uint8_t)word;
        g2_encode_party(&m, enc);
        if (!gbc_gen2_parse_party_struct(enc, sizeof(enc), false, &mon)) {
            CHECK(false);
            break;
        }
        uint8_t atk = (uint8_t)(word >> 12);
        bool expect = (word & 0x0FFFu) == 0x0AAAu &&
                      (atk == 2 || atk == 3 || atk == 6 || atk == 7 || atk == 10 || atk == 11 ||
                       atk == 14 || atk == 15);
        if (mon.is_shiny != expect || gbc_gen2_dvs_are_shiny(&mon.dvs) != expect) {
            CHECK(false);
            break;
        }
        if (mon.is_shiny) shiny++;
    }
    CHECK(shiny == 8);
    CHECK(!gbc_gen2_dvs_are_shiny(NULL));
    GbcGen2Dvs d = {.attack = 13, .defense = 10, .speed = 10, .special = 10, .hp = 0};
    CHECK(!gbc_gen2_dvs_are_shiny(&d)); /* attack bit 1 clear */
    d.attack = 2;
    CHECK(gbc_gen2_dvs_are_shiny(&d));
    d.special = 9;
    CHECK(!gbc_gen2_dvs_are_shiny(&d));
}

static void test_gen2_party(GbcGen2Variant variant)
{
    Wram w;
    GbcGen2PartySnapshot p;
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    g2_setup(&w, variant, 0);
    CHECK(cfg->party_count >= 0xD000); /* party lives in physical bank 1 */
    CHECK(gbc_gen2_read_party(wram_read, &w, variant, &p));
    CHECK(p.count == 3);

    const GbcGen2Pokemon* a = &p.members[0];
    CHECK(a->species == 157 && !a->is_egg && a->held_item == 0x8A);
    CHECK(a->moves[0] == 53 && a->moves[1] == 172 && a->moves[2] == 98 && a->moves[3] == 108);
    CHECK(a->ot_id == 0xC0DE && a->experience == 0x0ABCDE);
    CHECK(a->stat_exp[0] == 0x0102 && a->stat_exp[1] == 0x0304 && a->stat_exp[2] == 0x0506);
    CHECK(a->stat_exp[3] == 0x0708 && a->stat_exp[4] == 0x090A);
    CHECK(a->dvs.attack == 13 && a->dvs.defense == 10 && a->dvs.speed == 10 && a->dvs.special == 9);
    CHECK(a->dvs.hp == 0x9 && !a->is_shiny);
    CHECK(a->pp[0] == 15 && a->pp_ups[0] == 3);
    CHECK(a->pp[1] == 25 && a->pp_ups[1] == 1);
    CHECK(a->pp[2] == 30 && a->pp_ups[2] == 2);
    CHECK(a->pp[3] == 20 && a->pp_ups[3] == 0);
    CHECK(a->happiness == 200 && a->pokerus == 0x12 && a->caught_data == 0x8A1B);
    CHECK(a->level == 55 && a->status == 0x10);
    CHECK(a->current_hp == 0x00A1 && a->max_hp == 0x00B4);
    CHECK(a->attack == 0x0085 && a->defense == 0x0072 && a->speed == 0x0093);
    CHECK(a->sp_attack == 0x00A0 && a->sp_defense == 0x0081); /* split Special */
    CHECK(strcmp(a->nickname, "BLAZE") == 0 && strcmp(a->ot_name, "GOLD") == 0);

    const GbcGen2Pokemon* e = &p.members[1];
    CHECK(e->is_egg && e->species == 175); /* 0xFD in the list, hatchling in the struct */
    CHECK(e->happiness == 20 && e->level == 5);
    CHECK(e->current_hp == 0 && e->max_hp == 0);
    CHECK(e->moves[0] == 45 && e->moves[1] == 204);
    CHECK(strcmp(e->nickname, "EGG") == 0);

    const GbcGen2Pokemon* s = &p.members[2];
    CHECK(s->species == 130 && !s->is_egg && s->held_item == 0);
    CHECK(s->dvs.attack == 14 && s->dvs.defense == 10 && s->dvs.speed == 10 && s->dvs.special == 10);
    CHECK(s->is_shiny && s->dvs.hp == 0);
    CHECK(s->experience == 0xFFFFFF && s->stat_exp[0] == 0xFFFF && s->stat_exp[1] == 0);
    CHECK(s->current_hp == 100 && s->max_hp == 100 && s->level == 30);
    CHECK(s->sp_attack == 0x0041 && s->sp_defense == 0x0142);
    CHECK(strcmp(s->nickname, "GYARADOS") == 0 && strcmp(s->ot_name, "Lance") == 0);
    CHECK(all_zero(&p.members[3], sizeof(p.members[3]) * 3));

    /* Empty party, and species boundary 251. */
    w8(&w, cfg->party_count, 0);
    w8(&w, cfg->party_species, 0xFF);
    CHECK(gbc_gen2_read_party(wram_read, &w, variant, &p) && p.count == 0);
    g2_setup(&w, variant, 0);
    w8(&w, cfg->party_mons, 251);
    w8(&w, cfg->party_species, 251);
    CHECK(gbc_gen2_read_party(wram_read, &w, variant, &p) && p.members[0].species == 251);
    /* An egg may also carry stale HP > max HP without failing the party. */
    g2_setup(&w, variant, 0);
    w8(&w, (uint32_t)cfg->party_mons + 48 + 0x23, 9);
    CHECK(gbc_gen2_read_party(wram_read, &w, variant, &p) && p.members[1].is_egg);
}

static void test_gen2_battle(GbcGen2Variant variant)
{
    Wram w;
    GbcGen2BattleSnapshot b;
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);

    for (uint8_t mode = 1; mode <= 2; mode++) {
        g2_setup(&w, variant, mode);
        CHECK(gbc_gen2_read_battle(wram_read, &w, variant, &b));
        CHECK(b.in_battle && b.battle_mode == mode);
        CHECK(b.party_count == 3 && b.active_party_slot == 2);

        CHECK(b.player.species == 157 && b.player.held_item == 0x8A);
        CHECK(b.player.moves[0] == 53 && b.player.moves[3] == 108);
        CHECK(b.player.dvs.attack == 13 && b.player.dvs.special == 9 && !b.player.is_shiny);
        CHECK(b.player.pp[0] == 15 && b.player.pp_ups[0] == 3 && b.player.pp[3] == 20);
        CHECK(b.player.happiness == 200 && b.player.level == 55 && b.player.status == 0x10);
        CHECK(b.player.current_hp == 0x00A1 && b.player.max_hp == 0x00B4);
        CHECK(b.player.attack == 0x0085 && b.player.defense == 0x0072 && b.player.speed == 0x0093);
        CHECK(b.player.sp_attack == 0x00A0 && b.player.sp_defense == 0x0081);
        CHECK(b.player.type1 == 20 && b.player.type2 == 20);

        CHECK(b.enemy.species == 251 && b.enemy.held_item == 0x6D);
        CHECK(b.enemy.moves[0] == 73 && b.enemy.moves[1] == 105);
        CHECK(b.enemy.moves[2] == 246 && b.enemy.moves[3] == 248);
        CHECK(b.enemy.dvs.attack == 15 && b.enemy.dvs.hp == 15 && !b.enemy.is_shiny);
        CHECK(b.enemy.pp[1] == 5 && b.enemy.pp_ups[1] == 1);
        CHECK(b.enemy.level == 100 && b.enemy.status == 0x03 && b.enemy.happiness == 100);
        CHECK(b.enemy.current_hp == 1 && b.enemy.max_hp == 0x0194);
        CHECK(b.enemy.attack == 0x012C && b.enemy.defense == 0x012D && b.enemy.speed == 0x012E);
        CHECK(b.enemy.sp_attack == 0x012F && b.enemy.sp_defense == 0x0130);
        CHECK(b.enemy.type1 == 24 && b.enemy.type2 == 22);

        CHECK(b.player_stages.attack == 6 && b.player_stages.defense == -6);
        CHECK(b.player_stages.speed == 0 && b.player_stages.sp_attack == 2);
        CHECK(b.player_stages.sp_defense == -2 && b.player_stages.accuracy == 1);
        CHECK(b.player_stages.evasion == -1);
        CHECK(b.enemy_stages.attack == 0 && b.enemy_stages.defense == 0);
        CHECK(b.enemy_stages.speed == 0 && b.enemy_stages.sp_attack == -6);
        CHECK(b.enemy_stages.sp_defense == 6 && b.enemy_stages.accuracy == -5);
        CHECK(b.enemy_stages.evasion == 5);
    }

    /* Not in battle: stale battle state is never read. */
    g2_setup(&w, variant, 0);
    w8(&w, cfg->battle_mon, 0);
    w8(&w, cfg->player_stat_levels, 0);
    CHECK(gbc_gen2_read_battle(wram_read, &w, variant, &b));
    CHECK(!b.in_battle && b.battle_mode == 0 && w.calls == 1);
    CHECK(all_zero(&b.player, sizeof(b.player)) && all_zero(&b.enemy, sizeof(b.enemy)));
}

static void test_gen2_negative(GbcGen2Variant variant)
{
    Wram w;
    GbcGen2PartySnapshot p;
    GbcGen2BattleSnapshot b;
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    const uint32_t mon0 = cfg->party_mons;
    const uint32_t egg = mon0 + 48;

#define G2_PARTY_REJECTS(mutation) \
    do { \
        g2_setup(&w, variant, 0); \
        mutation; \
        memset(&p, 0xAA, sizeof(p)); \
        CHECK(!gbc_gen2_read_party(wram_read, &w, variant, &p)); \
        CHECK(all_zero(&p, sizeof(p))); \
    } while (0)
#define G2_BATTLE_REJECTS(mutation) \
    do { \
        g2_setup(&w, variant, 1); \
        mutation; \
        memset(&b, 0xAA, sizeof(b)); \
        CHECK(!gbc_gen2_read_battle(wram_read, &w, variant, &b)); \
        CHECK(all_zero(&b, sizeof(b))); \
    } while (0)

    g2_setup(&w, variant, 2);
    CHECK(!gbc_gen2_read_party(NULL, &w, variant, &p) && all_zero(&p, sizeof(p)));
    CHECK(!gbc_gen2_read_party(wram_read, &w, variant, NULL));
    CHECK(!gbc_gen2_read_party(wram_read, &w, (GbcGen2Variant)7, &p));
    CHECK(!gbc_gen2_read_battle(NULL, &w, variant, &b) && all_zero(&b, sizeof(b)));
    CHECK(!gbc_gen2_read_battle(wram_read, &w, variant, NULL));
    CHECK(!gbc_gen2_read_battle(wram_read, &w, (GbcGen2Variant)7, &b));

    uint8_t raw[48];
    GbcGen2Pokemon mon;
    GbcGen2BattleMon bmon;
    g2_encode_party(&k_g2_typhlosion, raw);
    CHECK(gbc_gen2_parse_party_struct(raw, 48, false, &mon));
    CHECK(!gbc_gen2_parse_party_struct(raw, 47, false, &mon) && all_zero(&mon, sizeof(mon)));
    CHECK(!gbc_gen2_parse_party_struct(NULL, 48, false, &mon));
    CHECK(!gbc_gen2_parse_party_struct(raw, 48, false, NULL));
    g2_encode_battle(&k_g2_typhlosion, raw);
    CHECK(gbc_gen2_parse_battle_struct(raw, 32, &bmon));
    CHECK(!gbc_gen2_parse_battle_struct(raw, 31, &bmon) && all_zero(&bmon, sizeof(bmon)));
    CHECK(!gbc_gen2_parse_battle_struct(NULL, 32, &bmon));
    CHECK(!gbc_gen2_parse_battle_struct(raw, 32, NULL));

    CHECK_EVERY_READ_FAILURE(&w, gbc_gen2_read_party(wram_read, &w, variant, &p), &p, 11);
    CHECK_EVERY_READ_FAILURE(&w, gbc_gen2_read_battle(wram_read, &w, variant, &b), &b, 7);

    /* Party validation. */
    G2_PARTY_REJECTS(w8(&w, cfg->party_count, 7));
    G2_PARTY_REJECTS(w8(&w, cfg->party_count, 0xFF));
    G2_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 3, 25)); /* no terminator */
    G2_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 3, 0xFD));
    G2_PARTY_REJECTS(w8(&w, cfg->party_count, 2));
    G2_PARTY_REJECTS(w8(&w, cfg->party_species, 156)); /* list mismatch */
    G2_PARTY_REJECTS(w8(&w, mon0, 156));               /* struct mismatch */
    G2_PARTY_REJECTS((w8(&w, mon0, 0), w8(&w, cfg->party_species, 0)));
    G2_PARTY_REJECTS((w8(&w, mon0, 252), w8(&w, cfg->party_species, 252)));
    G2_PARTY_REJECTS((w8(&w, mon0, 255), w8(&w, cfg->party_species, 255)));
    G2_PARTY_REJECTS(w8(&w, mon0 + 0x1F, 0));
    G2_PARTY_REJECTS(w8(&w, mon0 + 0x1F, 101));
    G2_PARTY_REJECTS(w8(&w, mon0 + 0x23, 0xB5)); /* hp 0x00B5 > max 0x00B4 */
    G2_PARTY_REJECTS(w8(&w, mon0 + 0x22, 0x01));
    G2_PARTY_REJECTS(w8(&w, mon0 + 0x25, 0)); /* max hp 0 */
    /* Eggs still need a valid hatchling species and level. */
    G2_PARTY_REJECTS(w8(&w, egg, 0));
    G2_PARTY_REJECTS(w8(&w, egg, 252));
    G2_PARTY_REJECTS(w8(&w, egg, 0xFD));
    G2_PARTY_REJECTS(w8(&w, egg + 0x1F, 0));
    G2_PARTY_REJECTS(w8(&w, egg + 0x1F, 101));
    /* A non-egg list entry over a zero-HP struct is not excused as an egg. */
    G2_PARTY_REJECTS(w8(&w, (uint32_t)cfg->party_species + 1, 175));

    /* Battle validation. */
    G2_BATTLE_REJECTS(w8(&w, cfg->battle_mode, 3));
    G2_BATTLE_REJECTS(w8(&w, cfg->battle_mode, 0xFF));
    G2_BATTLE_REJECTS(w8(&w, cfg->party_count, 7));
    G2_BATTLE_REJECTS(w8(&w, cfg->party_count, 0));
    G2_BATTLE_REJECTS(w8(&w, cfg->cur_battle_mon, 3));
    G2_BATTLE_REJECTS(w8(&w, cfg->cur_battle_mon, 0xFF));
    G2_BATTLE_REJECTS(w8(&w, cfg->battle_mon, 0));
    G2_BATTLE_REJECTS(w8(&w, cfg->battle_mon, 252));
    G2_BATTLE_REJECTS(w8(&w, cfg->enemy_mon, 0));
    G2_BATTLE_REJECTS(w8(&w, cfg->enemy_mon, 253));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 13, 0));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 13, 101));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 13, 0));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 13, 101));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 17, 0xB5));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_mon + 16, 0x02));
    G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->battle_mon + 19, 0xA0)); /* max < hp */
    G2_BATTLE_REJECTS((w8(&w, (uint32_t)cfg->enemy_mon + 16, 0), w8(&w, (uint32_t)cfg->enemy_mon + 17, 0),
                       w8(&w, (uint32_t)cfg->enemy_mon + 18, 0), w8(&w, (uint32_t)cfg->enemy_mon + 19, 0)));
    for (uint32_t i = 0; i < 7; i++) {
        G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->player_stat_levels + i, 0));
        G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->player_stat_levels + i, 14));
        G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 0));
        G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 14));
        G2_BATTLE_REJECTS(w8(&w, (uint32_t)cfg->enemy_stat_levels + i, 0xFF));
    }
#undef G2_PARTY_REJECTS
#undef G2_BATTLE_REJECTS
}

/* ---- Gen 2 location, battle field and SRAM PC box ------------------------- */

static void test_gen2_location(GbcGen2Variant variant)
{
    static const uint8_t gs_counts[26] = {14, 7, 82, 9, 10, 8, 17, 7, 6, 17, 22, 13, 6,
                                          8, 12, 8, 13, 14, 4, 4, 26, 9, 13, 13, 15, 11};
    static const uint8_t c_counts[26] = {14, 7, 91, 9, 10, 8, 17, 7, 6, 17, 24, 13, 6,
                                          8, 12, 8, 13, 14, 4, 6, 26, 16, 13, 13, 15, 11};
    const uint8_t* counts = variant == GBC_GEN2_CRYSTAL ? c_counts : gs_counts;
    Wram w;
    GbcGen2LocationSnapshot l;
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    if (variant == GBC_GEN2_CRYSTAL) {
        CHECK(cfg->johto_badges == 0xD857 && cfg->map_group == 0xDCB5);
        CHECK(cfg->time_of_day == 0xD269 && cfg->cur_box == 0xDB72);
    } else {
        CHECK(cfg->johto_badges == 0xD57C && cfg->map_group == 0xDA00);
        CHECK(cfg->time_of_day == 0xD157 && cfg->cur_box == 0xD8BC);
    }
    wram_init(&w);
    /* All-zero WRAM (no save loaded) is not a location. */
    CHECK(!gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l));
    w8(&w, (uint32_t)cfg->map_group + 0, 24);
    w8(&w, (uint32_t)cfg->map_group + 1, 4);
    w8(&w, (uint32_t)cfg->map_group + 2, 6);  /* y */
    w8(&w, (uint32_t)cfg->map_group + 3, 13); /* x */
    w8(&w, cfg->cur_box, 13);
    for (int bit = 0; bit < 16; bit++) {
        uint16_t mask = (uint16_t)(1u << bit);
        w8(&w, cfg->johto_badges, (uint8_t)mask);
        w8(&w, (uint32_t)cfg->johto_badges + 1, (uint8_t)(mask >> 8));
        CHECK(gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l));
        CHECK((l.johto_badges | l.kanto_badges << 8) == mask);
        CHECK(l.map_group == 24 && l.map_number == 4 && l.x == 13 && l.y == 6);
        CHECK(l.time_of_day == GBC_GEN2_TIME_MORNING && l.current_box == 14);
    }
    for (int t = 0; t < 256; t++) {
        w8(&w, cfg->time_of_day, (uint8_t)t);
        CHECK(gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l) == (t <= 3));
        CHECK(l.time_of_day == (GbcGen2TimeOfDay)(t <= 3 ? t : 0));
    }
    w8(&w, cfg->time_of_day, GBC_GEN2_TIME_NITE);
    for (int box = 0; box < 256; box++) {
        w8(&w, cfg->cur_box, (uint8_t)box);
        CHECK(gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l) == (box < 14));
    }
    w8(&w, cfg->cur_box, 0);
    /* Every (group, number): accepted exactly when it is in the map table. */
    for (int g = 0; g < 256; g++) {
        for (int n = 0; n < 256; n++) {
            w8(&w, cfg->map_group, (uint8_t)g);
            w8(&w, (uint32_t)cfg->map_group + 1, (uint8_t)n);
            bool expect = g >= 1 && g <= 26 && n >= 1 && n <= counts[(g - 1) % 26];
            memset(&l, 0xAA, sizeof(l));
            bool ok = gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l);
            if (ok != expect || (ok ? l.map_group != g || l.map_number != n
                                    : !all_zero(&l, sizeof(l)))) {
                CHECK(false);
            }
        }
    }
    w8(&w, cfg->map_group, 1);
    w8(&w, (uint32_t)cfg->map_group + 1, 1);
    CHECK_EVERY_READ_FAILURE(&w, gbc_gen2_read_badges_and_location(wram_read, &w, variant, &l), &l, 4);
    CHECK(!gbc_gen2_read_badges_and_location(NULL, &w, variant, &l) && all_zero(&l, sizeof(l)));
    CHECK(!gbc_gen2_read_badges_and_location(wram_read, &w, variant, NULL));
    CHECK(!gbc_gen2_read_badges_and_location(wram_read, &w, (GbcGen2Variant)7, &l));
}

static void test_gen2_battle_field(GbcGen2Variant variant)
{
    Wram w;
    GbcGen2BattleFieldSnapshot f;
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    static const uint8_t player_turns[3] = {5, 4, 3}; /* safeguard, light screen, reflect */
    static const uint8_t enemy_turns[3] = {2, 1, 5};
    if (variant == GBC_GEN2_CRYSTAL) {
        CHECK(cfg->player_screens == 0xC6FF && cfg->player_screen_counts == 0xC701);
        CHECK(cfg->enemy_screen_counts == 0xC705 && cfg->battle_weather == 0xC70A);
    } else {
        CHECK(cfg->player_screens == 0xCBDD && cfg->player_screen_counts == 0xCBDF);
        CHECK(cfg->enemy_screen_counts == 0xCBE3 && cfg->battle_weather == 0xCBE8);
    }
    for (int raw = 0; raw < 256; raw++) {
        g2_setup(&w, variant, 1);
        w8(&w, cfg->player_screens, (uint8_t)raw);
        w8(&w, (uint32_t)cfg->player_screens + 1, (uint8_t)~raw);
        wbytes(&w, cfg->player_screen_counts, player_turns, 3);
        wbytes(&w, cfg->enemy_screen_counts, enemy_turns, 3);
        CHECK(gbc_gen2_read_battle_field(wram_read, &w, variant, &f));
        CHECK(f.player_side.raw == raw && f.enemy_side.raw == (uint8_t)~raw);
        CHECK(f.player_side.spikes == ((raw & 0x01) != 0));
        CHECK(f.player_side.safeguard == ((raw & 0x04) != 0));
        CHECK(f.player_side.light_screen == ((raw & 0x08) != 0));
        CHECK(f.player_side.reflect == ((raw & 0x10) != 0));
        CHECK(f.player_side.safeguard_turns == ((raw & 0x04) ? 5 : 0));
        CHECK(f.player_side.light_screen_turns == ((raw & 0x08) ? 4 : 0));
        CHECK(f.player_side.reflect_turns == ((raw & 0x10) ? 3 : 0));
        CHECK(f.enemy_side.spikes == !(raw & 0x01) && f.enemy_side.reflect == !(raw & 0x10));
        CHECK(f.enemy_side.light_screen_turns == ((raw & 0x08) ? 0 : 1));
        CHECK(f.enemy_side.reflect_turns == ((raw & 0x10) ? 0 : 5));
    }
    for (int kind = 0; kind < 256; kind++) {
        g2_setup(&w, variant, 2);
        w8(&w, cfg->battle_weather, (uint8_t)kind);
        w8(&w, (uint32_t)cfg->battle_weather + 1, 4);
        memset(&f, 0xAA, sizeof(f));
        bool ok = gbc_gen2_read_battle_field(wram_read, &w, variant, &f);
        CHECK(ok == (kind <= 3));
        if (ok) {
            CHECK(f.weather == (GbcGen2Weather)kind && f.weather_turns == (kind ? 4 : 0));
            CHECK(f.battle.player.species == 157 && f.battle.enemy.species == 251);
            CHECK(f.battle.player_stages.attack == 6 && f.battle.enemy_stages.evasion == 5);
        } else {
            CHECK(all_zero(&f, sizeof(f)));
        }
    }
    g2_setup(&w, variant, 1);
    CHECK_EVERY_READ_FAILURE(&w, gbc_gen2_read_battle_field(wram_read, &w, variant, &f), &f, 11);
    /* Stale field state is not reported (or validated) outside battle. */
    g2_setup(&w, variant, 0);
    w8(&w, cfg->battle_weather, 0xFF);
    w8(&w, cfg->player_screens, 0xFF);
    CHECK(gbc_gen2_read_battle_field(wram_read, &w, variant, &f) && all_zero(&f, sizeof(f)));
    g2_setup(&w, variant, 1);
    w8(&w, cfg->enemy_mon, 0);
    CHECK(!gbc_gen2_read_battle_field(wram_read, &w, variant, &f) && all_zero(&f, sizeof(f)));
    CHECK(!gbc_gen2_read_battle_field(NULL, &w, variant, &f));
    CHECK(!gbc_gen2_read_battle_field(wram_read, &w, variant, NULL));
    CHECK(!gbc_gen2_read_battle_field(wram_read, &w, (GbcGen2Variant)7, &f));
}

typedef struct {
    uint8_t bytes[0x8000];
    int calls;
    int fail_at_call;
} Sram;

/* Strict: rejects reads outside the image or across an 8 KiB bank. */
static bool sram_read(void* user, uint32_t offset, void* out, size_t length)
{
    Sram* s = (Sram*)user;
    if (s->calls++ == s->fail_at_call || length == 0 || offset >= sizeof(s->bytes) ||
        (offset & 0x1FFFu) + length > 0x2000u) {
        return false;
    }
    memcpy(out, s->bytes + offset, length);
    return true;
}

static void sram_name(uint8_t* p, const char* text)
{
    Wram w;
    wram_init(&w);
    wname(&w, 0xC000, text);
    memcpy(p, w.low, 11);
}

/* Writes a box holding `count` mons; slot 1 is an Egg. */
static void g2_put_box(uint8_t* box, uint8_t count, const char* last_nick)
{
    static const G2Mon* const mons[3] = {&k_g2_typhlosion, &k_g2_togepi_egg, &k_g2_shiny_gyarados};
    box[0] = count;
    for (int i = 0; i < count; i++) {
        uint8_t raw[48];
        const G2Mon* m = mons[i % 3];
        g2_encode_party(m, raw);
        memcpy(box + 22 + i * 32, raw, 32);
        box[1 + i] = i % 3 == 1 ? 0xFD : m->species;
        sram_name(box + 662 + i * 11, "GOLD");
        sram_name(box + 882 + i * 11, i == count - 1 ? last_nick : "BLAZE");
    }
    box[1 + count] = 0xFF;
}

static void test_gen2_pc_box(GbcGen2Variant variant)
{
    /* Linear offsets of sBox1..sBox14 (bank * 0x2000 + address - 0xA000). */
    static const uint16_t offsets[14] = {0x4000, 0x4450, 0x48A0, 0x4CF0, 0x5140, 0x5590, 0x59E0,
                                         0x6000, 0x6450, 0x68A0, 0x6CF0, 0x7140, 0x7590, 0x79E0};
    static Sram s;
    static GbcGen2PcBoxSnapshot b;
    const uint32_t active = variant == GBC_GEN2_CRYSTAL ? 0x2D10 : 0x2D6C;
    memset(&s, 0, sizeof(s));
    s.fail_at_call = -1;
    for (uint8_t i = 0; i < 14; i++) {
        char nick[] = {'B', 'O', 'X', (char)('A' + i), 0};
        g2_put_box(s.bytes + offsets[i], (uint8_t)(i + 1), nick);
    }
    g2_put_box(s.bytes + active, 20, "ACTIVE");
    for (uint8_t i = 0; i < 14; i++) {
        char nick[] = {'B', 'O', 'X', (char)('A' + i), 0};
        CHECK(gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, (uint8_t)(i + 1), &b));
        CHECK(b.box_number == i + 1 && b.count == i + 1);
        CHECK(strcmp(b.members[i].nickname, nick) == 0);
        CHECK(all_zero(&b.members[i + 1], sizeof(b.members[0]) * (size_t)(19 - i)));
    }
    CHECK(gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000 + 48, variant, GBC_GEN2_ACTIVE_BOX, &b));
    CHECK(b.box_number == 0 && b.count == 20 && strcmp(b.members[19].nickname, "ACTIVE") == 0);
    const GbcGen2Pokemon* a = &b.members[0];
    CHECK(a->species == 157 && !a->is_egg && a->held_item == 0x8A && a->moves[0] == 53);
    CHECK(a->ot_id == 0xC0DE && a->experience == 0x0ABCDE && a->stat_exp[4] == 0x090A);
    CHECK(a->dvs.attack == 13 && a->pp_ups[0] == 3 && a->happiness == 200 && a->pokerus == 0x12);
    CHECK(a->caught_data == 0x8A1B && a->level == 55);
    CHECK(a->status == 0 && a->current_hp == 0 && a->max_hp == 0 && a->sp_defense == 0);
    CHECK(strcmp(a->ot_name, "GOLD") == 0);
    CHECK(b.members[1].is_egg && b.members[1].species == 175 && b.members[2].is_shiny);

    /* Empty box. */
    s.bytes[active] = 0;
    s.bytes[active + 1] = 0xFF;
    CHECK(gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 0, &b));
    CHECK(b.count == 0 && all_zero(b.members, sizeof(b.members)));

    /* Bounds: bad box numbers and short images never reach the callback. */
    s.calls = 0;
    memset(&b, 0xAA, sizeof(b));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 15, &b));
    CHECK(all_zero(&b, sizeof(b)));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 0xFF, &b));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0, variant, 1, &b));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x2000, variant, 1, &b));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x7FFF, variant, 0, &b));
    CHECK(!gbc_gen2_read_pc_box_sram(NULL, &s, 0x8000, variant, 1, &b));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 1, NULL));
    CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, (GbcGen2Variant)7, 1, &b));
    CHECK(s.calls == 0);

#define G2_BOX_REJECTS(offset, value) \
    do { \
        uint8_t* p_ = s.bytes + offsets[2] + (offset); \
        uint8_t saved_ = *p_; \
        *p_ = (value); \
        memset(&b, 0xAA, sizeof(b)); \
        CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 3, &b)); \
        CHECK(all_zero(&b, sizeof(b))); \
        *p_ = saved_; \
    } while (0)
    G2_BOX_REJECTS(0, 21);
    G2_BOX_REJECTS(0, 0xFF);
    G2_BOX_REJECTS(0, 2);
    G2_BOX_REJECTS(0, 4);
    G2_BOX_REJECTS(1 + 3, 25);            /* no terminator */
    G2_BOX_REJECTS(1, 156);               /* list mismatch */
    G2_BOX_REJECTS(22, 0);                /* species 0 */
    G2_BOX_REJECTS(22 + 32, 252);         /* egg with an unknown hatchling */
    G2_BOX_REJECTS(22 + 2 * 32 + 31, 0);  /* level 0 in the last slot */
    G2_BOX_REJECTS(22 + 2 * 32 + 31, 101);
#undef G2_BOX_REJECTS
    /* An OT or nickname with no 0x50 terminator, in every occupied slot (slot 1 is an Egg). */
    for (int slot = 0; slot < 3; slot++) {
        for (int field = 0; field < 2; field++) {
            uint8_t* name = s.bytes + offsets[2] + (field ? 882 : 662) + slot * 11;
            uint8_t saved[11];
            memcpy(saved, name, sizeof(saved));
            memcpy(name, k_unterminated_name, sizeof(saved));
            memset(&b, 0xAA, sizeof(b));
            CHECK(!gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 3, &b));
            CHECK(all_zero(&b, sizeof(b)));
            name[10] = 0x50; /* a terminator in the last byte is enough */
            CHECK(gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 3, &b));
            CHECK(strcmp(field ? b.members[slot].nickname : b.members[slot].ot_name,
                         "AAAAAAAAAA") == 0);
            memcpy(name, saved, sizeof(saved));
        }
    }
    /* Unoccupied slots are not validated. */
    memcpy(s.bytes + offsets[2] + 662 + 3 * 11, k_unterminated_name, 11);
    memcpy(s.bytes + offsets[2] + 882 + 3 * 11, k_unterminated_name, 11);
    CHECK(gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 3, &b) && b.count == 3);
    CHECK_EVERY_READ_FAILURE(&s, gbc_gen2_read_pc_box_sram(sram_read, &s, 0x8000, variant, 3, &b), &b, 11);

    uint8_t raw[48];
    GbcGen2Pokemon mon;
    g2_encode_party(&k_g2_typhlosion, raw);
    CHECK(gbc_gen2_parse_box_struct(raw, 32, false, &mon) && mon.level == 55);
    CHECK(!gbc_gen2_parse_box_struct(raw, 31, false, &mon) && all_zero(&mon, sizeof(mon)));
    CHECK(!gbc_gen2_parse_box_struct(raw, 48, false, &mon));
    CHECK(!gbc_gen2_parse_box_struct(NULL, 32, false, &mon));
    CHECK(!gbc_gen2_parse_box_struct(raw, 32, false, NULL));
}

int main(void)
{
    test_gen1_species_table();
    test_gen1_config();
    test_gen1_text();
    test_gen1_struct_parsers();
    for (int v = GB_GEN1_RED_BLUE; v <= GB_GEN1_YELLOW; v++) {
        test_gen1_party((GbGen1Variant)v);
        test_gen1_battle((GbGen1Variant)v);
        test_gen1_negative((GbGen1Variant)v);
        test_gen1_location((GbGen1Variant)v);
        test_gen1_pc_box((GbGen1Variant)v);
        test_gen1_battle_field((GbGen1Variant)v);
    }

    test_gen2_bank_addressing();
    test_gen2_config();
    test_gen2_text_and_shiny();
    for (int v = GBC_GEN2_GOLD_SILVER; v <= GBC_GEN2_CRYSTAL; v++) {
        test_gen2_party((GbcGen2Variant)v);
        test_gen2_battle((GbcGen2Variant)v);
        test_gen2_negative((GbcGen2Variant)v);
        test_gen2_location((GbcGen2Variant)v);
        test_gen2_battle_field((GbcGen2Variant)v);
        test_gen2_pc_box((GbcGen2Variant)v);
    }

    printf("gb/gbc reader tests: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
