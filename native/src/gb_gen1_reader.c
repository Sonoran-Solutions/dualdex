/* Clean-room Game Boy Gen 1 WRAM reader. See gb_gen1_reader.h. */
#include "gb_gen1_reader.h"

#include <string.h>

/* Addresses match the pret pokered / pokeblue / pokeyellow symbol files.
 * Yellow's WRAM is shifted down by one byte only from the 0xCFxx region
 * onwards; wPlayerMonNumber and the stat-modifier arrays are NOT shifted. */
static const GbGen1MemoryConfig k_configs[] = {
    [GB_GEN1_RED_BLUE] = {
        .party_count = 0xD163,
        .party_species = 0xD164,
        .party_mons = 0xD16B,
        .party_mon_ot = 0xD273,
        .party_mon_nicks = 0xD2B5,
        .is_in_battle = 0xD057,
        .battle_mon = 0xD014,
        .enemy_mon = 0xCFE5,
        .player_mon_number = 0xCC2F,
        .player_stat_levels = 0xCD1A,
        .enemy_stat_levels = 0xCD2E,
        .obtained_badges = 0xD356,
    },
    [GB_GEN1_YELLOW] = {
        .party_count = 0xD162,
        .party_species = 0xD163,
        .party_mons = 0xD16A,
        .party_mon_ot = 0xD272,
        .party_mon_nicks = 0xD2B4,
        .is_in_battle = 0xD056,
        .battle_mon = 0xD013,
        .enemy_mon = 0xCFE4,
        .player_mon_number = 0xCC2F,
        .player_stat_levels = 0xCD1A,
        .enemy_stat_levels = 0xCD2E,
        .obtained_badges = 0xD355,
    },
};

const GbGen1MemoryConfig* gb_gen1_memory_config(GbGen1Variant variant)
{
    if (variant != GB_GEN1_RED_BLUE && variant != GB_GEN1_YELLOW) {
        return NULL;
    }
    return &k_configs[variant];
}

/* Internal index -> National Dex number; 0 = MissingNo. / unused. */
static const uint8_t k_internal_to_national[256] = {
      0, 112, 115,  32,  35,  21, 100,  34,  80,   2, 103, 108, 102,  88,  94,  29, /* 0x00 */
     31, 104, 111, 131,  59, 151, 130,  90,  72,  92, 123, 120,   9, 127, 114,   0, /* 0x10 */
      0,  58,  95,  22,  16,  79,  64,  75, 113,  67, 122, 106, 107,  24,  47,  54, /* 0x20 */
     96,  76,   0, 126,   0, 125,  82, 109,   0,  56,  86,  50, 128,   0,   0,   0, /* 0x30 */
     83,  48, 149,   0,   0,   0,  84,  60, 124, 146, 144, 145, 132,  52,  98,   0, /* 0x40 */
      0,   0,  37,  38,  25,  26,   0,   0, 147, 148, 140, 141, 116, 117,   0,   0, /* 0x50 */
     27,  28, 138, 139,  39,  40, 133, 136, 135, 134,  66,  41,  23,  46,  61,  62, /* 0x60 */
     13,  14,  15,   0,  85,  57,  51,  49,  87,   0,   0,  10,  11,  12,  68,   0, /* 0x70 */
     55,  97,  42, 150, 143, 129,   0,   0,  89,   0,  99,  91,   0, 101,  36, 110, /* 0x80 */
     53, 105,   0,  93,  63,  65,  17,  18, 121,   1,   3,  73,   0, 118, 119,   0, /* 0x90 */
      0,   0,   0,  77,  78,  19,  20,  33,  30,  74, 137, 142,   0,  81,   0,   0, /* 0xA0 */
      4,   7,   5,   8,   6,   0,   0,   0,   0,  43,  44,  45,  69,  70,  71,   0, /* 0xB0 */
      /* 0xC0..0xFF: unused, zero-initialised */
};

uint16_t gb_gen1_internal_to_national_species(uint8_t internal_id)
{
    return k_internal_to_national[internal_id];
}

static uint16_t be16(const uint8_t* p)
{
    return (uint16_t)(((uint16_t)p[0] << 8) | p[1]);
}

static GbGen1Dvs decode_dvs(const uint8_t* p)
{
    GbGen1Dvs d;
    d.attack = (uint8_t)(p[0] >> 4);
    d.defense = (uint8_t)(p[0] & 0x0F);
    d.speed = (uint8_t)(p[1] >> 4);
    d.special = (uint8_t)(p[1] & 0x0F);
    d.hp = (uint8_t)(((d.attack & 1) << 3) | ((d.defense & 1) << 2) |
                     ((d.speed & 1) << 1) | (d.special & 1));
    return d;
}

static void decode_pp(const uint8_t* p, uint8_t* pp, uint8_t* pp_ups)
{
    for (int i = 0; i < GB_GEN1_MOVE_SLOTS; i++) {
        pp[i] = (uint8_t)(p[i] & 0x3F);
        pp_ups[i] = (uint8_t)((p[i] >> 6) & 0x03);
    }
}

static bool vitals_valid(uint16_t national, uint8_t level, uint16_t hp, uint16_t max_hp)
{
    return national != 0 && level >= 1 && level <= 100 && max_hp != 0 && hp <= max_hp;
}

static const char* glyph_utf8(uint8_t c)
{
    switch (c) {
    case 0x7F: return " ";
    case 0x9A: return "(";
    case 0x9B: return ")";
    case 0x9C: return ":";
    case 0x9D: return ";";
    case 0x9E: return "[";
    case 0x9F: return "]";
    case 0xBA: return "\xC3\xA9"; /* e-acute */
    case 0xBB: return "'d";
    case 0xBC: return "'l";
    case 0xBD: return "'s";
    case 0xBE: return "'t";
    case 0xBF: return "'v";
    case 0xE0: return "'";
    case 0xE1: return "PK";
    case 0xE2: return "MN";
    case 0xE3: return "-";
    case 0xE4: return "'r";
    case 0xE5: return "'m";
    case 0xE6: return "?";
    case 0xE7: return "!";
    case 0xE8: return ".";
    case 0xEF: return "\xE2\x99\x82"; /* male sign */
    case 0xF0: return "$";            /* Pokedollar sign */
    case 0xF1: return "\xC3\x97";     /* multiplication sign */
    case 0xF2: return ".";
    case 0xF3: return "/";
    case 0xF4: return ",";
    case 0xF5: return "\xE2\x99\x80"; /* female sign */
    default: return "?";
    }
}

size_t gb_gen1_decode_text(const uint8_t* raw, size_t raw_length, char* out, size_t out_size)
{
    size_t n = 0;
    if (!out || out_size == 0) {
        return 0;
    }
    out[0] = '\0';
    if (!raw) {
        return 0;
    }
    for (size_t i = 0; i < raw_length && raw[i] != 0x50; i++) {
        uint8_t c = raw[i];
        char single[2] = {0, 0};
        const char* glyph = single;
        if (c >= 0x80 && c <= 0x99) {
            single[0] = (char)('A' + (c - 0x80));
        } else if (c >= 0xA0 && c <= 0xB9) {
            single[0] = (char)('a' + (c - 0xA0));
        } else if (c >= 0xF6) {
            single[0] = (char)('0' + (c - 0xF6));
        } else {
            glyph = glyph_utf8(c);
        }
        size_t glyph_len = strlen(glyph);
        if (n + glyph_len + 1 > out_size) {
            break;
        }
        memcpy(out + n, glyph, glyph_len);
        n += glyph_len;
    }
    out[n] = '\0';
    return n;
}

bool gb_gen1_parse_party_struct(const uint8_t* bytes, size_t length, GbGen1Pokemon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!bytes || length != GB_GEN1_PARTY_STRUCT_BYTES) {
        return false;
    }
    GbGen1Pokemon m;
    memset(&m, 0, sizeof(m));
    m.internal_species = bytes[0x00];
    m.national_species = gb_gen1_internal_to_national_species(bytes[0x00]);
    m.current_hp = be16(bytes + 0x01);
    m.box_level = bytes[0x03];
    m.status = bytes[0x04];
    m.type1 = bytes[0x05];
    m.type2 = bytes[0x06];
    m.catch_rate_or_held_item = bytes[0x07];
    memcpy(m.moves, bytes + 0x08, GB_GEN1_MOVE_SLOTS);
    m.ot_id = be16(bytes + 0x0C);
    m.experience = ((uint32_t)bytes[0x0E] << 16) | ((uint32_t)bytes[0x0F] << 8) | bytes[0x10];
    for (int i = 0; i < 5; i++) {
        m.stat_exp[i] = be16(bytes + 0x11 + 2 * i);
    }
    m.dvs = decode_dvs(bytes + 0x1B);
    decode_pp(bytes + 0x1D, m.pp, m.pp_ups);
    m.level = bytes[0x21];
    m.max_hp = be16(bytes + 0x22);
    m.attack = be16(bytes + 0x24);
    m.defense = be16(bytes + 0x26);
    m.speed = be16(bytes + 0x28);
    m.special = be16(bytes + 0x2A);
    if (!vitals_valid(m.national_species, m.level, m.current_hp, m.max_hp)) {
        return false;
    }
    *out = m;
    return true;
}

bool gb_gen1_parse_battle_struct(const uint8_t* bytes, size_t length, GbGen1BattleMon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!bytes || length != GB_GEN1_BATTLE_STRUCT_BYTES) {
        return false;
    }
    GbGen1BattleMon m;
    memset(&m, 0, sizeof(m));
    m.internal_species = bytes[0];
    m.national_species = gb_gen1_internal_to_national_species(bytes[0]);
    m.current_hp = be16(bytes + 1);
    m.party_pos = bytes[3];
    m.status = bytes[4];
    m.type1 = bytes[5];
    m.type2 = bytes[6];
    m.catch_rate = bytes[7];
    memcpy(m.moves, bytes + 8, GB_GEN1_MOVE_SLOTS);
    m.dvs = decode_dvs(bytes + 12);
    m.level = bytes[14];
    m.max_hp = be16(bytes + 15);
    m.attack = be16(bytes + 17);
    m.defense = be16(bytes + 19);
    m.speed = be16(bytes + 21);
    m.special = be16(bytes + 23);
    decode_pp(bytes + 25, m.pp, m.pp_ups);
    if (!vitals_valid(m.national_species, m.level, m.current_hp, m.max_hp)) {
        return false;
    }
    *out = m;
    return true;
}

/* Bounds-checked WRAM read; splits at the bank 0 / bank 1 boundary. */
static bool read_wram(GbGen1MemoryReadFn read, void* user, uint32_t address, void* out,
                      size_t length)
{
    if (length == 0 || address < 0xC000u || address > 0xDFFFu || length > 0xE000u - address) {
        return false;
    }
    if (address < 0xD000u && length > 0xD000u - address) {
        size_t first = 0xD000u - address;
        return read(user, address, out, first) &&
               read(user, 0xD000u, (uint8_t*)out + first, length - first);
    }
    return read(user, address, out, length);
}

bool gb_gen1_read_party(GbGen1MemoryReadFn read, void* user, GbGen1Variant variant,
                        GbGen1PartySnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    if (!read || !cfg) {
        return false;
    }

    GbGen1PartySnapshot snap;
    memset(&snap, 0, sizeof(snap));
    uint8_t species[GB_GEN1_PARTY_CAPACITY + 1];
    if (!read_wram(read, user, cfg->party_count, &snap.count, 1) ||
        snap.count > GB_GEN1_PARTY_CAPACITY ||
        !read_wram(read, user, cfg->party_species, species, sizeof(species)) ||
        species[snap.count] != GB_GEN1_SPECIES_LIST_END ||
        !read_wram(read, user, cfg->obtained_badges, &snap.badges_mask, 1)) {
        return false;
    }
    for (uint8_t i = 0; i < snap.count; i++) {
        uint8_t raw[GB_GEN1_PARTY_STRUCT_BYTES];
        uint8_t name[GB_GEN1_NAME_BYTES];
        GbGen1Pokemon* m = &snap.members[i];
        if (!read_wram(read, user, (uint32_t)cfg->party_mons + i * GB_GEN1_PARTY_STRUCT_BYTES,
                       raw, sizeof(raw)) ||
            !gb_gen1_parse_party_struct(raw, sizeof(raw), m) ||
            m->internal_species != species[i]) {
            return false;
        }
        if (!read_wram(read, user, (uint32_t)cfg->party_mon_ot + i * GB_GEN1_NAME_BYTES, name,
                       sizeof(name))) {
            return false;
        }
        gb_gen1_decode_text(name, sizeof(name), m->ot_name, sizeof(m->ot_name));
        if (!read_wram(read, user, (uint32_t)cfg->party_mon_nicks + i * GB_GEN1_NAME_BYTES, name,
                       sizeof(name))) {
            return false;
        }
        gb_gen1_decode_text(name, sizeof(name), m->nickname, sizeof(m->nickname));
    }
    *out = snap;
    return true;
}

static bool read_stages(GbGen1MemoryReadFn read, void* user, uint32_t address,
                        GbGen1StatStages* out)
{
    uint8_t raw[6];
    int8_t stage[6];
    if (!read_wram(read, user, address, raw, sizeof(raw))) {
        return false;
    }
    for (int i = 0; i < 6; i++) {
        if (raw[i] < 1 || raw[i] > 13) {
            return false;
        }
        stage[i] = (int8_t)(raw[i] - 7);
    }
    out->attack = stage[0];
    out->defense = stage[1];
    out->speed = stage[2];
    out->special = stage[3];
    out->accuracy = stage[4];
    out->evasion = stage[5];
    return true;
}

bool gb_gen1_read_battle(GbGen1MemoryReadFn read, void* user, GbGen1Variant variant,
                         GbGen1BattleSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbGen1MemoryConfig* cfg = gb_gen1_memory_config(variant);
    if (!read || !cfg) {
        return false;
    }

    GbGen1BattleSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    if (!read_wram(read, user, cfg->is_in_battle, &snap.is_in_battle_raw, 1)) {
        return false;
    }
    if (snap.is_in_battle_raw != 1 && snap.is_in_battle_raw != 2) {
        *out = snap;
        return true;
    }
    snap.in_battle = true;

    uint8_t raw[GB_GEN1_BATTLE_STRUCT_BYTES];
    if (!read_wram(read, user, cfg->party_count, &snap.party_count, 1) ||
        snap.party_count > GB_GEN1_PARTY_CAPACITY ||
        !read_wram(read, user, cfg->player_mon_number, &snap.active_party_slot, 1) ||
        snap.active_party_slot >= snap.party_count ||
        !read_wram(read, user, cfg->obtained_badges, &snap.badges_mask, 1) ||
        !read_wram(read, user, cfg->battle_mon, raw, sizeof(raw)) ||
        !gb_gen1_parse_battle_struct(raw, sizeof(raw), &snap.player) ||
        !read_wram(read, user, cfg->enemy_mon, raw, sizeof(raw)) ||
        !gb_gen1_parse_battle_struct(raw, sizeof(raw), &snap.enemy) ||
        !read_stages(read, user, cfg->player_stat_levels, &snap.player_stages) ||
        !read_stages(read, user, cfg->enemy_stat_levels, &snap.enemy_stages)) {
        return false;
    }
    *out = snap;
    return true;
}
