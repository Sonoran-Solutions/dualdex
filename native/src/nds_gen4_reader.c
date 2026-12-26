/* Clean-room Gen 4 main-RAM reader. See nds_gen4_reader.h. */
#include "nds_gen4_reader.h"

#include <string.h>

/* Static addresses: Platinum and HeartGold / SoulSilver from the linker maps
 * published on the pret `xmap` branches; Diamond / Pearl from the address
 * labels in the pret `pokediamond` disassembly. */
static const NdsGen4Layout k_diamond_pearl = {
    .save_data_ptr = 0x021C59C8,
    .field_system_ptr = 0x021C5A08,
    .battle_template = 0x020F2D94,
    .save_body_offset = 0x214,
    .save_body_bytes = 0x20000,
    .save_page_table_offset = 0x20224,
    .page_player = 1,
    .page_party = 2,
    .page_field_state = 6,
    .page_boxes = 35,
    .box_records_offset = 4,
    .box_stride = NDS_BOX_SLOTS * NDS_BOX_RECORD_BYTES,
    .has_kanto_badges = false,
    .field_conditions_offset = 0x180,
    .selected_slots_offset = 0x219C,
    .battle_mons_offset = 0x2D40,
};

static const NdsGen4Layout k_platinum = {
    .save_data_ptr = 0x021C0794,
    .field_system_ptr = 0x021C07DC,
    .battle_template = 0x020EA358,
    .save_body_offset = 0x14,
    .save_body_bytes = 0x20000,
    .save_page_table_offset = 0x20024,
    .page_player = 1,
    .page_party = 2,
    .page_field_state = 6,
    .page_boxes = 37,
    .box_records_offset = 4,
    .box_stride = NDS_BOX_SLOTS * NDS_BOX_RECORD_BYTES,
    .has_kanto_badges = false,
    .field_conditions_offset = 0x180,
    .selected_slots_offset = 0x219C,
    .battle_mons_offset = 0x2D40,
};

static const NdsGen4Layout k_heartgold_soulsilver = {
    .save_data_ptr = 0x021D2228,
    .field_system_ptr = 0x021D4158,
    .battle_template = 0x020FA484,
    .save_body_offset = 0x10,
    .save_body_bytes = 0x23000,
    .save_page_table_offset = 0x23014,
    .page_player = 1,
    .page_party = 2,
    .page_field_state = 5,
    .page_boxes = 41,
    .box_records_offset = 0,
    .box_stride = 0x1000,
    .has_kanto_badges = true,
    .field_conditions_offset = 0x180,
    .selected_slots_offset = 0x219C,
    .battle_mons_offset = 0x2D40,
};

static const NdsRecordFormat k_format = {
    .party_record_bytes = NDS_GEN4_PARTY_RECORD_BYTES,
    .species_max = NDS_GEN4_SPECIES_MAX,
    .move_max = NDS_GEN4_MOVE_MAX,
    .has_nature_byte = false,
    .decode_text = nds_gen4_decode_text,
};

const NdsGen4Layout* nds_gen4_layout(NdsGen4Variant variant)
{
    switch (variant) {
    case NDS_GEN4_DIAMOND_US:
    case NDS_GEN4_PEARL_US:
        return &k_diamond_pearl;
    case NDS_GEN4_PLATINUM_US:
    case NDS_GEN4_RENEGADE_PLATINUM:
    case NDS_GEN4_PLATINUM_KAIZO:
        return &k_platinum;
    case NDS_GEN4_HEARTGOLD_US:
    case NDS_GEN4_SOULSILVER_US:
    case NDS_GEN4_SACRED_GOLD_STORM_SILVER:
        return &k_heartgold_soulsilver;
    }
    return NULL;
}

bool nds_gen4_parse_box_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out)
{
    return nds_parse_record(&k_format, length == NDS_BOX_RECORD_BYTES ? bytes : NULL, length, out);
}

bool nds_gen4_parse_party_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out)
{
    return nds_parse_record(&k_format, length == NDS_GEN4_PARTY_RECORD_BYTES ? bytes : NULL,
                            length, out);
}

/* ---- save block ---------------------------------------------------------- */

/* Bounds the caller-supplied save offsets. Added to a valid RAM address they
 * then stay far below UINT32_MAX, so the sums in resolve_save_page() cannot
 * wrap. */
static bool save_layout_valid(const NdsGen4Layout* layout)
{
    return layout && layout->save_body_bytes <= NDS_MAIN_RAM_SIZE &&
           layout->save_body_offset <= NDS_MAIN_RAM_SIZE &&
           layout->save_page_table_offset <= NDS_MAIN_RAM_SIZE;
}

/* Resolves sSaveDataPtr -> SaveData.pageInfo[page] -> body address. The entry
 * must carry its own id and describe a range inside the body, which rejects a
 * stale pointer or the wrong game before any record is read. */
static bool resolve_save_page(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                              uint8_t page, uint32_t min_bytes, uint32_t* out)
{
    uint32_t save;
    uint8_t entry[16]; /* s32 id; u32 size; u32 offset; u16 crc; u16 slot */
    if (!save_layout_valid(layout) ||
        !nds_read_pointer(read, user, layout->save_data_ptr, &save) ||
        !nds_range_valid(save + layout->save_body_offset, layout->save_body_bytes) ||
        !nds_read_consistent(read, user,
                             save + layout->save_page_table_offset + page * 16u, entry,
                             sizeof(entry))) {
        return false;
    }
    uint32_t size = nds_le32(entry + 4);
    uint32_t offset = nds_le32(entry + 8);
    if (nds_le32(entry) != page || size < min_bytes || offset > layout->save_body_bytes ||
        size > layout->save_body_bytes - offset) {
        return false;
    }
    *out = save + layout->save_body_offset + offset;
    return nds_pointer_valid(*out) && nds_range_valid(*out, size);
}

/* True when the page still resolves to `address` after its data was read. */
static bool save_page_unchanged(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                                uint8_t page, uint32_t min_bytes, uint32_t address)
{
    uint32_t again;
    return resolve_save_page(read, user, layout, page, min_bytes, &again) && again == address;
}

bool nds_gen4_read_party(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                         NdsPartySnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    const uint32_t bytes = 8 + NDS_PARTY_CAPACITY * NDS_GEN4_PARTY_RECORD_BYTES;
    uint32_t party;
    if (!resolve_save_page(read, user, layout, layout ? layout->page_party : 0, bytes, &party) ||
        !nds_read_party(read, user, &k_format, party, out)) {
        return false;
    }
    if (!save_page_unchanged(read, user, layout, layout->page_party, bytes, party)) {
        memset(out, 0, sizeof(*out));
        return false;
    }
    return true;
}

bool nds_gen4_read_box(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                       uint8_t box_index, NdsBoxSnapshot* out)
{
    const uint32_t box_bytes = NDS_BOX_SLOTS * NDS_BOX_RECORD_BYTES;
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!save_layout_valid(layout) || box_index >= NDS_GEN4_BOX_COUNT ||
        layout->box_stride < box_bytes ||
        layout->box_stride > layout->save_body_bytes / NDS_GEN4_BOX_COUNT) {
        return false;
    }
    /* The stride check above also guarantees save_body_bytes > box_bytes. */
    uint64_t offset = (uint64_t)layout->box_records_offset +
                      (uint64_t)box_index * layout->box_stride;
    if (offset > layout->save_body_bytes - box_bytes) {
        return false;
    }
    uint32_t box_offset = (uint32_t)offset;
    uint32_t page;
    if (!resolve_save_page(read, user, layout, layout->page_boxes, box_offset + box_bytes,
                           &page) ||
        !nds_read_box(read, user, &k_format, page + box_offset, box_index, out)) {
        return false;
    }
    if (!save_page_unchanged(read, user, layout, layout->page_boxes, box_offset + box_bytes,
                             page)) {
        memset(out, 0, sizeof(*out));
        return false;
    }
    return true;
}

bool nds_gen4_read_progress(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                            NdsGen4Progress* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    uint8_t player[4 + 0x20]; /* Options (padded to 4), then TrainerInfo */
    uint8_t location[0x14];   /* map, warp, x, z, direction */
    uint32_t player_page, field_page;
    if (!layout ||
        !resolve_save_page(read, user, layout, layout->page_player, sizeof(player),
                           &player_page) ||
        !nds_read_consistent(read, user, player_page, player, sizeof(player)) ||
        !resolve_save_page(read, user, layout, layout->page_field_state, sizeof(location),
                           &field_page) ||
        !nds_read_consistent(read, user, field_page, location, sizeof(location)) ||
        !save_page_unchanged(read, user, layout, layout->page_player, sizeof(player),
                             player_page) ||
        !save_page_unchanged(read, user, layout, layout->page_field_state, sizeof(location),
                             field_page)) {
        return false;
    }
    const uint8_t* trainer = player + 4;
    uint32_t map_id = nds_le32(location);
    if (trainer[0x18] > 1 /* gender */ || map_id > 0xFFFFu) {
        return false;
    }
    out->trainer_id = nds_le16(trainer + 0x10);
    out->trainer_secret_id = nds_le16(trainer + 0x12);
    out->badges_mask = trainer[0x1A];
    out->kanto_badges_mask = layout->has_kanto_badges ? trainer[0x1F] : 0;
    out->map_id = (uint16_t)map_id;
    out->x = (int32_t)nds_le32(location + 0x08);
    out->z = (int32_t)nds_le32(location + 0x0C);
    return true;
}

/* ---- live battle --------------------------------------------------------- */

enum {
    APP_MANAGER_BYTES = 0x20, /* template[4], execState, procState, args, data */
    BATTLE_PROC_STATE_MAIN = 9,

    BATTLE_TYPE_DOUBLES = 1 << 1,
    BATTLE_TYPE_LINK = 1 << 2,
    BATTLE_TYPE_SAFARI = 1 << 5,
    BATTLE_TYPE_PAL_PARK = 1 << 9,

    VOLATILE_TRANSFORM = 1 << 21,
    VOLATILE_SUBSTITUTE = 1 << 24,

    /* fieldConditionsMask, FieldConditions, sideConditionsMask[2],
     * SideConditions[2]: one contiguous block. */
    FIELD_BLOCK_BYTES = 0x54,
    FIELD_WEATHER_TURNS = 0x04,
    FIELD_SIDE_MASKS = 0x3C,
    FIELD_SIDE_CONDITIONS = 0x44
};

typedef struct {
    bool running;
    uint32_t system;
    uint32_t context;
} BattleChain;

/* sFieldSystem -> processManager -> child application -> BattleSystem ->
 * BattleContext. The child is the battle only if its embedded template equals
 * the game's own battle template, which also rejects freed or reused heap. */
static bool resolve_battle(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                           BattleChain* out)
{
    uint8_t battle_template[16];
    uint8_t app[APP_MANAGER_BYTES];
    uint32_t field_system, process_manager, child;
    memset(out, 0, sizeof(*out));
    if (!nds_pointer_valid(layout->field_system_ptr) ||
        !nds_read_u32(read, user, layout->field_system_ptr, &field_system)) {
        return false;
    }
    if (field_system == 0) {
        return true; /* title screen: no field session yet */
    }
    if (!nds_pointer_valid(field_system) ||
        !nds_read_pointer(read, user, field_system, &process_manager) ||
        !nds_read_u32(read, user, process_manager + 4, &child)) {
        return false;
    }
    if (child == 0) {
        return true; /* overworld */
    }
    if (!nds_pointer_valid(child) || !nds_read_consistent(read, user, child, app, sizeof(app)) ||
        !nds_read_consistent(read, user, layout->battle_template, battle_template,
                             sizeof(battle_template)) ||
        !nds_range_valid(nds_le32(battle_template) & ~1u, 2)) {
        return false;
    }
    if (memcmp(app, battle_template, sizeof(battle_template)) != 0 ||
        nds_le32(app + 0x14) != BATTLE_PROC_STATE_MAIN) {
        return true; /* another application, or battle intro / result phase */
    }
    out->system = nds_le32(app + 0x1C);
    if (!nds_pointer_valid(out->system) ||
        !nds_read_pointer(read, user, out->system + 0x30, &out->context)) {
        return false;
    }
    out->running = true;
    return true;
}

static bool decode_battler(const uint8_t* p, uint8_t position, uint8_t party_slot, NdsBattler* out)
{
    NdsBattler b;
    memset(&b, 0, sizeof(b));
    b.species = nds_le16(p);
    if (b.species == 0) {
        return true; /* position not filled */
    }
    b.present = true;
    b.side = position & 1u;
    b.party_slot = party_slot;
    b.attack = nds_le16(p + 0x02);
    b.defense = nds_le16(p + 0x04);
    b.speed = nds_le16(p + 0x06);
    b.sp_attack = nds_le16(p + 0x08);
    b.sp_defense = nds_le16(p + 0x0A);
    for (size_t i = 0; i < NDS_MOVE_SLOTS; i++) {
        b.moves[i] = nds_le16(p + 0x0C + 2 * i);
        b.pp[i] = p[0x2C + i];
    }
    /* 0x18: statBoosts[8], index 0 is the unused HP stage */
    b.type1 = p[0x24];
    b.type2 = p[0x25];
    b.form = p[0x26] & 0x1F;
    b.is_shiny = (p[0x26] & 0x20) != 0;
    b.ability = p[0x27];
    b.level = p[0x34];
    uint32_t current_hp = nds_le32(p + 0x4C);
    uint32_t max_hp = nds_le32(p + 0x50);
    if (current_hp == 0 && party_slot >= NDS_PARTY_CAPACITY) {
        return true; /* fainted with no replacement: stale record, no party slot */
    }
    b.status = nds_decode_status(nds_le32(p + 0x6C));
    b.volatile_raw = nds_le32(p + 0x70);
    b.held_item = nds_le16(p + 0x78);
    b.gender = p[0x7E] & 0x0F;
    b.transformed = (b.volatile_raw & VOLATILE_TRANSFORM) != 0;
    b.substitute = (b.volatile_raw & VOLATILE_SUBSTITUTE) != 0;
    uint32_t substitute_hp = b.substitute ? nds_le32(p + 0xA0) : 0;
    bool is_egg = (nds_le32(p + 0x14) & (1u << 30)) != 0;
    /* Not compared with max_hp: Baton Pass hands over the user's Substitute HP. */
    if (is_egg || max_hp > 0xFFFFu || current_hp > max_hp || substitute_hp > 0xFFFFu ||
        (b.substitute && substitute_hp == 0) ||
        !nds_decode_stages(p + 0x19, &b.stages)) {
        return false;
    }
    b.current_hp = (uint16_t)current_hp;
    b.max_hp = (uint16_t)max_hp;
    b.substitute_hp = (uint16_t)substitute_hp;
    if (!nds_battler_valid(&b, NDS_GEN4_SPECIES_MAX, NDS_GEN4_MOVE_MAX, NDS_GEN4_TYPE_MAX)) {
        return false;
    }
    *out = b;
    return true;
}

static bool decode_side(uint32_t mask, uint32_t screens, uint32_t hazards, NdsSideState* out)
{
    out->reflect = (mask & (1u << 0)) != 0;
    out->light_screen = (mask & (1u << 1)) != 0;
    out->safeguard = (mask & (1u << 3)) != 0;
    out->mist = (mask & (1u << 6)) != 0;
    out->stealth_rock = (mask & (1u << 7)) != 0;
    out->tailwind_turns = (uint8_t)((mask >> 8) & 3u);
    out->lucky_chant_turns = (uint8_t)((mask >> 12) & 7u);
    out->reflect_turns = out->reflect ? (uint8_t)((screens >> 2) & 7u) : 0;
    out->light_screen_turns = out->light_screen ? (uint8_t)((screens >> 7) & 7u) : 0;
    out->mist_turns = out->mist ? (uint8_t)((screens >> 12) & 7u) : 0;
    out->safeguard_turns = out->safeguard ? (uint8_t)((screens >> 17) & 7u) : 0;
    out->spikes_layers = (uint8_t)(hazards & 3u);
    out->toxic_spikes_layers = (uint8_t)((hazards >> 2) & 3u);
    return out->toxic_spikes_layers <= 2;
}

/* fieldConditionsMask bits 0-7 are {temporary, permanent} pairs for rain,
 * sandstorm, sun, hail; bit 15 is fog. Two weathers at once is invalid. */
static bool decode_weather(uint32_t mask, uint32_t turns, NdsBattleSnapshot* out)
{
    int active = 0;
    for (unsigned i = 0; i < 4; i++) {
        uint32_t pair = (mask >> (2 * i)) & 3u;
        if (pair != 0) {
            active++;
            out->weather = (NdsWeather)(NDS_WEATHER_RAIN + i);
            out->weather_permanent = (pair & 2u) != 0;
        }
    }
    if ((mask & (1u << 15)) != 0) {
        active++;
        out->weather = NDS_WEATHER_FOG;
        out->weather_permanent = true;
    }
    out->weather_turns = active != 0 && !out->weather_permanent ? turns : 0;
    return active <= 1;
}

static bool decode_battle(const uint8_t* field, const uint8_t* slots, const uint8_t* mons,
                          NdsBattleSnapshot* out)
{
    uint32_t mask = nds_le32(field);
    if (!decode_weather(mask, nds_le32(field + FIELD_WEATHER_TURNS), out)) {
        return false;
    }
    out->gravity_turns = (uint8_t)((mask >> 12) & 7u);
    out->trick_room_turns = (uint8_t)((mask >> 16) & 7u);
    for (size_t i = 0; i < NDS_SIDES; i++) {
        const uint8_t* conditions = field + FIELD_SIDE_CONDITIONS + 8 * i;
        if (!decode_side(nds_le32(field + FIELD_SIDE_MASKS + 4 * i), nds_le32(conditions),
                         nds_le32(conditions + 4), &out->sides[i])) {
            return false;
        }
    }
    for (uint8_t i = 0; i < out->battler_count; i++) {
        if (!decode_battler(mons + (size_t)i * NDS_GEN4_BATTLE_MON_BYTES, i, slots[i],
                            &out->battlers[i])) {
            return false;
        }
    }
    return nds_battle_sides_present(out);
}

bool nds_gen4_read_battle(NdsMemoryReadFn read, void* user, const NdsGen4Layout* layout,
                          NdsBattleSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    BattleChain chain, again;
    if (!layout || layout->field_conditions_offset > NDS_MAIN_RAM_SIZE ||
        layout->selected_slots_offset > NDS_MAIN_RAM_SIZE ||
        layout->battle_mons_offset > NDS_MAIN_RAM_SIZE ||
        !resolve_battle(read, user, layout, &chain)) {
        return false;
    }
    if (!chain.running) {
        return true;
    }

    uint32_t battle_type, max_battlers;
    uint8_t field[FIELD_BLOCK_BYTES];
    uint8_t slots[NDS_MAX_BATTLERS];
    uint8_t mons[NDS_MAX_BATTLERS * NDS_GEN4_BATTLE_MON_BYTES];
    if (!nds_read_u32(read, user, chain.system + 0x2C, &battle_type) ||
        !nds_read_u32(read, user, chain.system + 0x44, &max_battlers) ||
        (battle_type & (BATTLE_TYPE_LINK | BATTLE_TYPE_SAFARI | BATTLE_TYPE_PAL_PARK)) != 0 ||
        max_battlers != ((battle_type & BATTLE_TYPE_DOUBLES) != 0 ? 4u : 2u) ||
        !nds_read_consistent(read, user, chain.context + layout->field_conditions_offset, field,
                             sizeof(field)) ||
        !nds_read_consistent(read, user, chain.context + layout->selected_slots_offset, slots,
                             sizeof(slots)) ||
        !nds_read_consistent(read, user, chain.context + layout->battle_mons_offset, mons,
                             sizeof(mons)) ||
        !resolve_battle(read, user, layout, &again) || !again.running ||
        again.system != chain.system || again.context != chain.context) {
        return false;
    }

    NdsBattleSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    snap.in_battle = true;
    snap.battler_count = (uint8_t)max_battlers;
    snap.is_doubles = max_battlers == 4;
    if (!decode_battle(field, slots, mons, &snap)) {
        return false;
    }
    *out = snap;
    return true;
}
