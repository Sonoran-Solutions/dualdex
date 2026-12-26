/* Clean-room Game Boy Color Gen 2 WRAM reader. See gbc_gen2_reader.h. */
#include "gbc_gen2_reader.h"

#include <string.h>

enum { GBC_GEN2_NAME_END = 0x50 }; /* text terminator */

/* Addresses match the pret pokegold / pokesilver / pokecrystal symbol files. */
static const GbcGen2MemoryConfig k_configs[] = {
    [GBC_GEN2_GOLD_SILVER] = {
        .party_count = 0xDA22,
        .party_species = 0xDA23,
        .party_mons = 0xDA2A,
        .party_mon_ot = 0xDB4A,
        .party_mon_nicks = 0xDB8C,
        .battle_mode = 0xD116,
        .cur_battle_mon = 0xCFC6,
        .battle_mon = 0xCB0C,
        .enemy_mon = 0xD0EF,
        .player_stat_levels = 0xCBAA,
        .enemy_stat_levels = 0xCBB2,
        .johto_badges = 0xD57C,
        .map_group = 0xDA00,
        .time_of_day = 0xD157,
        .cur_box = 0xD8BC,
        .player_screens = 0xCBDD,
        .player_screen_counts = 0xCBDF,
        .enemy_screen_counts = 0xCBE3,
        .battle_weather = 0xCBE8,
        .sram_active_box = 0xAD6C,
        .map_counts = {14, 7, 82, 9, 10, 8, 17, 7, 6, 17, 22, 13, 6,
                       8, 12, 8, 13, 14, 4, 4, 26, 9, 13, 13, 15, 11},
    },
    [GBC_GEN2_CRYSTAL] = {
        .party_count = 0xDCD7,
        .party_species = 0xDCD8,
        .party_mons = 0xDCDF,
        .party_mon_ot = 0xDDFF,
        .party_mon_nicks = 0xDE41,
        .battle_mode = 0xD22D,
        .cur_battle_mon = 0xD0D4,
        .battle_mon = 0xC62C,
        .enemy_mon = 0xD206,
        .player_stat_levels = 0xC6CC,
        .enemy_stat_levels = 0xC6D4,
        .johto_badges = 0xD857,
        .map_group = 0xDCB5,
        .time_of_day = 0xD269,
        .cur_box = 0xDB72,
        .player_screens = 0xC6FF,
        .player_screen_counts = 0xC701,
        .enemy_screen_counts = 0xC705,
        .battle_weather = 0xC70A,
        .sram_active_box = 0xAD10,
        .map_counts = {14, 7, 91, 9, 10, 8, 17, 7, 6, 17, 24, 13, 6,
                       8, 12, 8, 13, 14, 4, 6, 26, 16, 13, 13, 15, 11},
    },
};

const GbcGen2MemoryConfig* gbc_gen2_memory_config(GbcGen2Variant variant)
{
    if (variant != GBC_GEN2_GOLD_SILVER && variant != GBC_GEN2_CRYSTAL) {
        return NULL;
    }
    return &k_configs[variant];
}

bool gbc_gen2_wram_bank_to_linear_addr(uint8_t bank, uint16_t cpu_addr, uint32_t* out_addr)
{
    if (!out_addr) {
        return false;
    }
    if (bank == 0) {
        if (cpu_addr < 0xC000u || cpu_addr > 0xCFFFu) {
            return false;
        }
        *out_addr = cpu_addr;
        return true;
    }
    if (bank > 7 || cpu_addr < 0xD000u || cpu_addr > 0xDFFFu) {
        return false;
    }
    if (bank == 1) {
        *out_addr = cpu_addr;
    } else {
        *out_addr = 0x10000u + ((uint32_t)(bank - 2u) * 0x1000u) + (uint32_t)(cpu_addr - 0xD000u);
    }
    return true;
}

bool gbc_gen2_read_wram_bank(GbcGen2MemoryReadFn read, void* user, uint8_t bank,
                             uint16_t cpu_addr, void* out, size_t length)
{
    uint32_t linear;
    if (!read || !out || length == 0 ||
        !gbc_gen2_wram_bank_to_linear_addr(bank, cpu_addr, &linear)) {
        return false;
    }
    uint32_t bank_base = bank == 0 ? 0xC000u : 0xD000u;
    if (length > GBC_GEN2_WRAM_BANK_BYTES - (size_t)(cpu_addr - bank_base)) {
        return false;
    }
    return read(user, linear, out, length);
}

/* Fixed (non-SVBK) WRAM read: bank 0 below 0xD000, physical bank 1 above. */
static bool read_wram(GbcGen2MemoryReadFn read, void* user, uint32_t cpu_addr, void* out,
                      size_t length)
{
    if (cpu_addr < 0xC000u || cpu_addr > 0xDFFFu) {
        return false;
    }
    return gbc_gen2_read_wram_bank(read, user, cpu_addr < 0xD000u ? 0 : 1, (uint16_t)cpu_addr,
                                   out, length);
}

static uint16_t be16(const uint8_t* p)
{
    return (uint16_t)(((uint16_t)p[0] << 8) | p[1]);
}

static GbcGen2Dvs decode_dvs(const uint8_t* p)
{
    GbcGen2Dvs d;
    d.attack = (uint8_t)(p[0] >> 4);
    d.defense = (uint8_t)(p[0] & 0x0F);
    d.speed = (uint8_t)(p[1] >> 4);
    d.special = (uint8_t)(p[1] & 0x0F);
    d.hp = (uint8_t)(((d.attack & 1) << 3) | ((d.defense & 1) << 2) |
                     ((d.speed & 1) << 1) | (d.special & 1));
    return d;
}

bool gbc_gen2_dvs_are_shiny(const GbcGen2Dvs* dvs)
{
    return dvs && dvs->defense == 10 && dvs->speed == 10 && dvs->special == 10 &&
           (dvs->attack & 0x02) != 0;
}

static void decode_pp(const uint8_t* p, uint8_t* pp, uint8_t* pp_ups)
{
    for (int i = 0; i < GBC_GEN2_MOVE_SLOTS; i++) {
        pp[i] = (uint8_t)(p[i] & 0x3F);
        pp_ups[i] = (uint8_t)((p[i] >> 6) & 0x03);
    }
}

static bool species_level_valid(uint8_t species, uint8_t level)
{
    return species >= 1 && species <= GBC_GEN2_SPECIES_MAX && level >= 1 && level <= 100;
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
    case 0xC0: return "\xC3\x84"; /* A-umlaut */
    case 0xC1: return "\xC3\x96"; /* O-umlaut */
    case 0xC2: return "\xC3\x9C"; /* U-umlaut */
    case 0xC3: return "\xC3\xA4"; /* a-umlaut */
    case 0xC4: return "\xC3\xB6"; /* o-umlaut */
    case 0xC5: return "\xC3\xBC"; /* u-umlaut */
    case 0xD0: return "'d";
    case 0xD1: return "'l";
    case 0xD2: return "'m";
    case 0xD3: return "'r";
    case 0xD4: return "'s";
    case 0xD5: return "'t";
    case 0xD6: return "'v";
    case 0xE0: return "'";
    case 0xE1: return "PK";
    case 0xE2: return "MN";
    case 0xE3: return "-";
    case 0xE6: return "?";
    case 0xE7: return "!";
    case 0xE8: return ".";
    case 0xE9: return "&";
    case 0xEA: return "\xC3\xA9";     /* e-acute */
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

size_t gbc_gen2_decode_text(const uint8_t* raw, size_t raw_length, char* out, size_t out_size)
{
    size_t n = 0;
    if (!out || out_size == 0) {
        return 0;
    }
    out[0] = '\0';
    if (!raw) {
        return 0;
    }
    for (size_t i = 0; i < raw_length && raw[i] != GBC_GEN2_NAME_END; i++) {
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

/* The first 32 bytes of party_struct are exactly box_struct. */
static void decode_box_common(const uint8_t* bytes, bool is_egg, GbcGen2Pokemon* m)
{
    m->species = bytes[0x00];
    m->is_egg = is_egg;
    m->held_item = bytes[0x01];
    memcpy(m->moves, bytes + 0x02, GBC_GEN2_MOVE_SLOTS);
    m->ot_id = be16(bytes + 0x06);
    m->experience = ((uint32_t)bytes[0x08] << 16) | ((uint32_t)bytes[0x09] << 8) | bytes[0x0A];
    for (int i = 0; i < 5; i++) {
        m->stat_exp[i] = be16(bytes + 0x0B + 2 * i);
    }
    m->dvs = decode_dvs(bytes + 0x15);
    m->is_shiny = gbc_gen2_dvs_are_shiny(&m->dvs);
    decode_pp(bytes + 0x17, m->pp, m->pp_ups);
    m->happiness = bytes[0x1B];
    m->pokerus = bytes[0x1C];
    m->caught_data = be16(bytes + 0x1D);
    m->level = bytes[0x1F];
}

bool gbc_gen2_parse_party_struct(const uint8_t* bytes, size_t length, bool is_egg,
                                 GbcGen2Pokemon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!bytes || length != GBC_GEN2_PARTY_STRUCT_BYTES) {
        return false;
    }
    GbcGen2Pokemon m;
    memset(&m, 0, sizeof(m));
    decode_box_common(bytes, is_egg, &m);
    m.status = bytes[0x20];
    /* 0x21: unused */
    m.current_hp = be16(bytes + 0x22);
    m.max_hp = be16(bytes + 0x24);
    m.attack = be16(bytes + 0x26);
    m.defense = be16(bytes + 0x28);
    m.speed = be16(bytes + 0x2A);
    m.sp_attack = be16(bytes + 0x2C);
    m.sp_defense = be16(bytes + 0x2E);
    if (!species_level_valid(m.species, m.level)) {
        return false;
    }
    if (!is_egg && (m.max_hp == 0 || m.current_hp > m.max_hp)) {
        return false;
    }
    *out = m;
    return true;
}

bool gbc_gen2_parse_box_struct(const uint8_t* bytes, size_t length, bool is_egg,
                               GbcGen2Pokemon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!bytes || length != GBC_GEN2_BOX_STRUCT_BYTES) {
        return false;
    }
    GbcGen2Pokemon m;
    memset(&m, 0, sizeof(m));
    decode_box_common(bytes, is_egg, &m);
    if (!species_level_valid(m.species, m.level)) {
        return false;
    }
    *out = m;
    return true;
}

bool gbc_gen2_parse_battle_struct(const uint8_t* bytes, size_t length, GbcGen2BattleMon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!bytes || length != GBC_GEN2_BATTLE_STRUCT_BYTES) {
        return false;
    }
    GbcGen2BattleMon m;
    memset(&m, 0, sizeof(m));
    m.species = bytes[0];
    m.held_item = bytes[1];
    memcpy(m.moves, bytes + 2, GBC_GEN2_MOVE_SLOTS);
    m.dvs = decode_dvs(bytes + 6);
    m.is_shiny = gbc_gen2_dvs_are_shiny(&m.dvs);
    decode_pp(bytes + 8, m.pp, m.pp_ups);
    m.happiness = bytes[12];
    m.level = bytes[13];
    m.status = bytes[14];
    /* 15: unused */
    m.current_hp = be16(bytes + 16);
    m.max_hp = be16(bytes + 18);
    m.attack = be16(bytes + 20);
    m.defense = be16(bytes + 22);
    m.speed = be16(bytes + 24);
    m.sp_attack = be16(bytes + 26);
    m.sp_defense = be16(bytes + 28);
    m.type1 = bytes[30];
    m.type2 = bytes[31];
    if (!species_level_valid(m.species, m.level) || m.max_hp == 0 || m.current_hp > m.max_hp) {
        return false;
    }
    *out = m;
    return true;
}

bool gbc_gen2_read_party(GbcGen2MemoryReadFn read, void* user, GbcGen2Variant variant,
                         GbcGen2PartySnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    if (!read || !cfg) {
        return false;
    }

    GbcGen2PartySnapshot snap;
    memset(&snap, 0, sizeof(snap));
    uint8_t species[GBC_GEN2_PARTY_CAPACITY + 1];
    if (!read_wram(read, user, cfg->party_count, &snap.count, 1) ||
        snap.count > GBC_GEN2_PARTY_CAPACITY ||
        !read_wram(read, user, cfg->party_species, species, sizeof(species)) ||
        species[snap.count] != GBC_GEN2_SPECIES_LIST_END) {
        return false;
    }
    for (uint8_t i = 0; i < snap.count; i++) {
        uint8_t raw[GBC_GEN2_PARTY_STRUCT_BYTES];
        uint8_t name[GBC_GEN2_NAME_BYTES];
        GbcGen2Pokemon* m = &snap.members[i];
        bool is_egg = species[i] == GBC_GEN2_SPECIES_EGG;
        if (!read_wram(read, user, (uint32_t)cfg->party_mons + i * GBC_GEN2_PARTY_STRUCT_BYTES,
                       raw, sizeof(raw)) ||
            !gbc_gen2_parse_party_struct(raw, sizeof(raw), is_egg, m) ||
            (!is_egg && m->species != species[i])) {
            return false;
        }
        if (!read_wram(read, user, (uint32_t)cfg->party_mon_ot + i * GBC_GEN2_NAME_BYTES, name,
                       sizeof(name))) {
            return false;
        }
        gbc_gen2_decode_text(name, sizeof(name), m->ot_name, sizeof(m->ot_name));
        if (!read_wram(read, user, (uint32_t)cfg->party_mon_nicks + i * GBC_GEN2_NAME_BYTES, name,
                       sizeof(name))) {
            return false;
        }
        gbc_gen2_decode_text(name, sizeof(name), m->nickname, sizeof(m->nickname));
    }
    *out = snap;
    return true;
}

static bool read_stages(GbcGen2MemoryReadFn read, void* user, uint32_t address,
                        GbcGen2StatStages* out)
{
    uint8_t raw[7];
    int8_t stage[7];
    if (!read_wram(read, user, address, raw, sizeof(raw))) {
        return false;
    }
    for (int i = 0; i < 7; i++) {
        if (raw[i] < 1 || raw[i] > 13) {
            return false;
        }
        stage[i] = (int8_t)(raw[i] - 7);
    }
    out->attack = stage[0];
    out->defense = stage[1];
    out->speed = stage[2];
    out->sp_attack = stage[3];
    out->sp_defense = stage[4];
    out->accuracy = stage[5];
    out->evasion = stage[6];
    return true;
}

bool gbc_gen2_read_battle(GbcGen2MemoryReadFn read, void* user, GbcGen2Variant variant,
                          GbcGen2BattleSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    if (!read || !cfg) {
        return false;
    }

    GbcGen2BattleSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    if (!read_wram(read, user, cfg->battle_mode, &snap.battle_mode, 1) || snap.battle_mode > 2) {
        return false;
    }
    if (snap.battle_mode == 0) {
        *out = snap;
        return true;
    }
    snap.in_battle = true;

    uint8_t raw[GBC_GEN2_BATTLE_STRUCT_BYTES];
    if (!read_wram(read, user, cfg->party_count, &snap.party_count, 1) ||
        snap.party_count > GBC_GEN2_PARTY_CAPACITY ||
        !read_wram(read, user, cfg->cur_battle_mon, &snap.active_party_slot, 1) ||
        snap.active_party_slot >= snap.party_count ||
        !read_wram(read, user, cfg->battle_mon, raw, sizeof(raw)) ||
        !gbc_gen2_parse_battle_struct(raw, sizeof(raw), &snap.player) ||
        !read_wram(read, user, cfg->enemy_mon, raw, sizeof(raw)) ||
        !gbc_gen2_parse_battle_struct(raw, sizeof(raw), &snap.enemy) ||
        !read_stages(read, user, cfg->player_stat_levels, &snap.player_stages) ||
        !read_stages(read, user, cfg->enemy_stat_levels, &snap.enemy_stages)) {
        return false;
    }
    *out = snap;
    return true;
}

bool gbc_gen2_read_badges_and_location(GbcGen2MemoryReadFn read, void* user,
                                       GbcGen2Variant variant, GbcGen2LocationSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    if (!read || !cfg) {
        return false;
    }

    uint8_t badges[2];
    uint8_t map[4]; /* group, number, y, x */
    uint8_t time_of_day;
    uint8_t box;
    if (!read_wram(read, user, cfg->johto_badges, badges, sizeof(badges)) ||
        !read_wram(read, user, cfg->map_group, map, sizeof(map)) ||
        map[0] < 1 || map[0] > GBC_GEN2_MAP_GROUP_COUNT ||
        map[1] < 1 || map[1] > cfg->map_counts[map[0] - 1] ||
        !read_wram(read, user, cfg->time_of_day, &time_of_day, 1) ||
        time_of_day > GBC_GEN2_TIME_DARKNESS ||
        !read_wram(read, user, cfg->cur_box, &box, 1) || box >= GBC_GEN2_BOX_COUNT) {
        return false;
    }
    out->johto_badges = badges[0];
    out->kanto_badges = badges[1];
    out->map_group = map[0];
    out->map_number = map[1];
    out->y = map[2];
    out->x = map[3];
    out->time_of_day = (GbcGen2TimeOfDay)time_of_day;
    out->current_box = (uint8_t)(box + 1);
    return true;
}

static bool read_side(GbcGen2MemoryReadFn read, void* user, uint32_t counts_address, uint8_t raw,
                      GbcGen2SideConditions* out)
{
    uint8_t turns[3]; /* safeguard, light screen, reflect */
    if (!read_wram(read, user, counts_address, turns, sizeof(turns))) {
        return false;
    }
    out->raw = raw;
    out->spikes = (raw & (1u << 0)) != 0;
    out->safeguard = (raw & (1u << 2)) != 0;
    out->light_screen = (raw & (1u << 3)) != 0;
    out->reflect = (raw & (1u << 4)) != 0;
    out->safeguard_turns = out->safeguard ? turns[0] : 0;
    out->light_screen_turns = out->light_screen ? turns[1] : 0;
    out->reflect_turns = out->reflect ? turns[2] : 0;
    return true;
}

bool gbc_gen2_read_battle_field(GbcGen2MemoryReadFn read, void* user, GbcGen2Variant variant,
                                GbcGen2BattleFieldSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));

    GbcGen2BattleFieldSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    if (!gbc_gen2_read_battle(read, user, variant, &snap.battle)) {
        return false;
    }
    if (snap.battle.in_battle) {
        const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
        uint8_t weather[2]; /* kind, turns */
        uint8_t screens[2]; /* player, enemy */
        if (!read_wram(read, user, cfg->battle_weather, weather, sizeof(weather)) ||
            weather[0] > GBC_GEN2_WEATHER_SANDSTORM ||
            !read_wram(read, user, cfg->player_screens, screens, sizeof(screens)) ||
            !read_side(read, user, cfg->player_screen_counts, screens[0], &snap.player_side) ||
            !read_side(read, user, cfg->enemy_screen_counts, screens[1], &snap.enemy_side)) {
            return false;
        }
        snap.weather = (GbcGen2Weather)weather[0];
        snap.weather_turns = weather[0] == GBC_GEN2_WEATHER_NONE ? 0 : weather[1];
    }
    *out = snap;
    return true;
}

/* Layout of the `box` struct: count, 21-byte species list, structs, OTs, names. */
enum {
    BOX_SPECIES = 1,
    BOX_MONS = BOX_SPECIES + GBC_GEN2_BOX_CAPACITY + 1,
    BOX_OTS = BOX_MONS + GBC_GEN2_BOX_CAPACITY * GBC_GEN2_BOX_STRUCT_BYTES,
    BOX_NICKS = BOX_OTS + GBC_GEN2_BOX_CAPACITY * GBC_GEN2_NAME_BYTES,
    BOX_BYTES = BOX_NICKS + GBC_GEN2_BOX_CAPACITY * GBC_GEN2_NAME_BYTES,
    BOX_STRIDE = BOX_BYTES + 2, /* padded */
    BOXES_PER_BANK = 7
};

bool gbc_gen2_read_pc_box_sram(GbcGen2SramReadFn read, void* user, size_t sram_size,
                               GbcGen2Variant variant, uint8_t box_number,
                               GbcGen2PcBoxSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const GbcGen2MemoryConfig* cfg = gbc_gen2_memory_config(variant);
    if (!read || !cfg || box_number > GBC_GEN2_BOX_COUNT || sram_size < GBC_GEN2_SRAM_BYTES) {
        return false;
    }

    /* Boxes 1..7 start at bank 2, 8..14 at bank 3, both from 0xA000. */
    uint32_t base;
    if (box_number == GBC_GEN2_ACTIVE_BOX) {
        base = GBC_GEN2_SRAM_BANK_BYTES + (uint32_t)(cfg->sram_active_box - 0xA000u);
    } else {
        uint32_t index = box_number - 1u;
        base = (2u + index / BOXES_PER_BANK) * GBC_GEN2_SRAM_BANK_BYTES +
               (index % BOXES_PER_BANK) * BOX_STRIDE;
    }

    GbcGen2PcBoxSnapshot snap;
    uint8_t species[GBC_GEN2_BOX_CAPACITY + 1];
    memset(&snap, 0, sizeof(snap));
    snap.box_number = box_number;
    if (!read(user, base, &snap.count, 1) || snap.count > GBC_GEN2_BOX_CAPACITY ||
        !read(user, base + BOX_SPECIES, species, sizeof(species)) ||
        species[snap.count] != GBC_GEN2_SPECIES_LIST_END) {
        return false;
    }
    for (uint8_t i = 0; i < snap.count; i++) {
        uint8_t raw[GBC_GEN2_BOX_STRUCT_BYTES];
        uint8_t ot[GBC_GEN2_NAME_BYTES];
        uint8_t nick[GBC_GEN2_NAME_BYTES];
        GbcGen2Pokemon* m = &snap.members[i];
        bool is_egg = species[i] == GBC_GEN2_SPECIES_EGG;
        if (!read(user, base + BOX_MONS + i * GBC_GEN2_BOX_STRUCT_BYTES, raw, sizeof(raw)) ||
            !gbc_gen2_parse_box_struct(raw, sizeof(raw), is_egg, m) ||
            (!is_egg && m->species != species[i]) ||
            !read(user, base + BOX_OTS + i * GBC_GEN2_NAME_BYTES, ot, sizeof(ot)) ||
            !memchr(ot, GBC_GEN2_NAME_END, sizeof(ot)) ||
            !read(user, base + BOX_NICKS + i * GBC_GEN2_NAME_BYTES, nick, sizeof(nick)) ||
            !memchr(nick, GBC_GEN2_NAME_END, sizeof(nick))) {
            return false;
        }
        gbc_gen2_decode_text(ot, sizeof(ot), m->ot_name, sizeof(m->ot_name));
        gbc_gen2_decode_text(nick, sizeof(nick), m->nickname, sizeof(m->nickname));
    }
    *out = snap;
    return true;
}
