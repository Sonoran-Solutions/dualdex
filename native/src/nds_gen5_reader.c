/* Clean-room Gen 5 main-RAM reader. See nds_gen5_reader.h. */
#include "nds_gen5_reader.h"

#include <string.h>

/* Save offsets common to all four games. */
#define SAVE_BOXES 0x400
#define SAVE_BOX_STRIDE 0x1000
#define SAVE_PARTY 0x18E00

/* US releases only. `first_party_mon` is the published RAM address of party
 * slot 1, which sits 8 bytes into the Party struct. */
#define GEN5_LAYOUT(first_party_mon, badges)                 \
    {                                                        \
        .save_image = (first_party_mon) - 8u - SAVE_PARTY,   \
        .party_offset = SAVE_PARTY,                          \
        .boxes_offset = SAVE_BOXES,                          \
        .box_stride = SAVE_BOX_STRIDE,                       \
        .badges_offset = (badges),                           \
    }

static const NdsGen5Layout k_black = GEN5_LAYOUT(0x022349B4u, 0x21204);
static const NdsGen5Layout k_white = GEN5_LAYOUT(0x022349D4u, 0x21204);
static const NdsGen5Layout k_black2 = GEN5_LAYOUT(0x0221E3ECu, 0x21104);
static const NdsGen5Layout k_white2 = GEN5_LAYOUT(0x0221E42Cu, 0x21104);

static const NdsRecordFormat k_format = {
    .party_record_bytes = NDS_GEN5_PARTY_RECORD_BYTES,
    .species_max = NDS_GEN5_SPECIES_MAX,
    .move_max = NDS_GEN5_MOVE_MAX,
    .has_nature_byte = true,
    .decode_text = nds_gen5_decode_text,
};

const NdsGen5Layout* nds_gen5_layout(NdsGen5Variant variant)
{
    switch (variant) {
    case NDS_GEN5_BLACK_US:
        return &k_black;
    case NDS_GEN5_WHITE_US:
        return &k_white;
    case NDS_GEN5_BLACK2_US:
    case NDS_GEN5_BLAZE_BLACK2_REDUX:
        return &k_black2;
    case NDS_GEN5_WHITE2_US:
    case NDS_GEN5_VOLT_WHITE2_REDUX:
        return &k_white2;
    }
    return NULL;
}

bool nds_gen5_parse_box_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out)
{
    return nds_parse_record(&k_format, length == NDS_BOX_RECORD_BYTES ? bytes : NULL, length, out);
}

bool nds_gen5_parse_party_pokemon(const uint8_t* bytes, size_t length, NdsPokemon* out)
{
    return nds_parse_record(&k_format, length == NDS_GEN5_PARTY_RECORD_BYTES ? bytes : NULL,
                            length, out);
}

/* base + offset without wraparound, inside main RAM. */
static bool ram_address(uint32_t base, uint32_t offset, uint32_t* out)
{
    if (!nds_range_valid(base, 1) || offset >= NDS_MAIN_RAM_END - base) {
        return false;
    }
    *out = base + offset;
    return true;
}

bool nds_gen5_read_party(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                         NdsPartySnapshot* out)
{
    uint32_t party;
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    return layout && ram_address(layout->save_image, layout->party_offset, &party) &&
           nds_read_party(read, user, &k_format, party, out);
}

bool nds_gen5_read_box(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                       uint8_t box_index, NdsBoxSnapshot* out)
{
    uint32_t boxes, box;
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!layout || box_index >= NDS_GEN5_BOX_COUNT ||
        layout->box_stride < NDS_BOX_SLOTS * NDS_BOX_RECORD_BYTES ||
        layout->box_stride > NDS_MAIN_RAM_SIZE / NDS_GEN5_BOX_COUNT ||
        !ram_address(layout->save_image, layout->boxes_offset, &boxes) ||
        !ram_address(boxes, box_index * layout->box_stride, &box) ||
        !nds_read_box(read, user, &k_format, box, box_index, out)) {
        return false;
    }
    /* Checked after the box, so a game reset in between is caught too. */
    NdsPartySnapshot party;
    if (!nds_gen5_read_party(read, user, layout, &party)) {
        memset(out, 0, sizeof(*out));
        return false;
    }
    return true;
}

bool nds_gen5_read_progress(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                            NdsGen5Progress* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    NdsPartySnapshot party;
    uint32_t badges;
    uint8_t badge_mask;
    uint8_t map_id[2] = {0, 0};
    if (!nds_gen5_read_party(read, user, layout, &party) ||
        !ram_address(layout->save_image, layout->badges_offset, &badges) ||
        !nds_read_consistent(read, user, badges, &badge_mask, 1) ||
        (layout->map_id_ptr != 0 &&
         !nds_read_consistent(read, user, layout->map_id_ptr, map_id, sizeof(map_id)))) {
        return false;
    }
    out->badges_mask = badge_mask;
    out->map_id_known = layout->map_id_ptr != 0;
    out->map_id = nds_le16(map_id);
    return true;
}

/* ---- live battle --------------------------------------------------------- */

typedef struct {
    NdsMemoryReadFn read;
    void* user;
    uint32_t base;
    uint32_t bytes;
    bool ok; /* sticky: cleared by the first failed read */
} Region;

static void region_read(Region* r, uint32_t offset, uint8_t* out, uint32_t length)
{
    memset(out, 0, length);
    r->ok = r->ok && length <= r->bytes && offset <= r->bytes - length &&
            nds_read_consistent(r->read, r->user, r->base + offset, out, length);
}

static uint8_t region_u8(Region* r, uint32_t offset)
{
    uint8_t raw[1];
    region_read(r, offset, raw, sizeof(raw));
    return raw[0];
}

static uint16_t region_u16(Region* r, uint32_t offset)
{
    uint8_t raw[2];
    region_read(r, offset, raw, sizeof(raw));
    return nds_le16(raw);
}

/* Record `index` of an array inside `parent`; fails unless it fits. */
static Region region_element(const Region* parent, uint32_t offset, uint32_t stride, uint32_t index)
{
    Region r = *parent;
    r.ok = r.ok && stride != 0 && offset <= r.bytes && stride <= (r.bytes - offset) / (index + 1);
    r.base = r.ok ? r.base + offset + index * stride : 0;
    r.bytes = r.ok ? stride : 0;
    return r;
}

static bool read_side(Region r, const NdsGen5BattleLayout* b, NdsSideState* out)
{
    out->reflect_turns = region_u8(&r, b->side_reflect);
    out->light_screen_turns = region_u8(&r, b->side_light_screen);
    out->safeguard_turns = region_u8(&r, b->side_safeguard);
    out->mist_turns = region_u8(&r, b->side_mist);
    out->tailwind_turns = region_u8(&r, b->side_tailwind);
    out->lucky_chant_turns = region_u8(&r, b->side_lucky_chant);
    out->spikes_layers = region_u8(&r, b->side_spikes);
    out->toxic_spikes_layers = region_u8(&r, b->side_toxic_spikes);
    uint8_t stealth_rock = region_u8(&r, b->side_stealth_rock);
    out->reflect = out->reflect_turns != 0;
    out->light_screen = out->light_screen_turns != 0;
    out->safeguard = out->safeguard_turns != 0;
    out->mist = out->mist_turns != 0;
    out->stealth_rock = stealth_rock != 0;
    /* Light Clay gives the longest duration, 8 turns. */
    return r.ok && out->reflect_turns <= 8 && out->light_screen_turns <= 8 &&
           out->safeguard_turns <= 8 && out->mist_turns <= 8 && out->tailwind_turns <= 8 &&
           out->lucky_chant_turns <= 8 && out->spikes_layers <= 3 &&
           out->toxic_spikes_layers <= 2 && stealth_rock <= 1;
}

static bool read_battler(Region r, const NdsGen5BattleLayout* b, uint8_t position, NdsBattler* out)
{
    uint8_t stats[10], moves[2 * NDS_MOVE_SLOTS], stages[NDS_STAGE_COUNT], types[2], status[4];
    NdsBattler m;
    memset(&m, 0, sizeof(m));
    m.species = region_u16(&r, b->mon_species);
    if (m.species == 0) {
        return r.ok; /* position not filled */
    }
    m.present = true;
    m.side = position & 1u;
    m.held_item = region_u16(&r, b->mon_held_item);
    m.ability = region_u16(&r, b->mon_ability);
    m.current_hp = region_u16(&r, b->mon_current_hp);
    m.max_hp = region_u16(&r, b->mon_max_hp);
    m.level = region_u8(&r, b->mon_level);
    m.form = region_u8(&r, b->mon_form);
    m.gender = region_u8(&r, b->mon_gender);
    m.party_slot = region_u8(&r, b->mon_party_slot);
    uint8_t transformed = region_u8(&r, b->mon_transformed);
    uint8_t illusion = region_u8(&r, b->mon_illusion);
    m.substitute_hp = region_u16(&r, b->mon_substitute_hp);
    region_read(&r, b->mon_stats, stats, sizeof(stats));
    region_read(&r, b->mon_moves, moves, sizeof(moves));
    region_read(&r, b->mon_pp, m.pp, sizeof(m.pp));
    region_read(&r, b->mon_stages, stages, sizeof(stages));
    region_read(&r, b->mon_types, types, sizeof(types));
    region_read(&r, b->mon_status, status, sizeof(status));
    m.attack = nds_le16(stats);
    m.defense = nds_le16(stats + 2);
    m.speed = nds_le16(stats + 4);
    m.sp_attack = nds_le16(stats + 6);
    m.sp_defense = nds_le16(stats + 8);
    for (size_t i = 0; i < NDS_MOVE_SLOTS; i++) {
        m.moves[i] = nds_le16(moves + 2 * i);
    }
    m.type1 = types[0];
    m.type2 = types[1];
    m.status = nds_decode_status(nds_le32(status));
    m.transformed = transformed != 0;
    m.illusion = illusion != 0;
    m.substitute = m.substitute_hp != 0;
    /* substitute_hp may exceed max_hp: Baton Pass hands over the user's value. */
    if (!r.ok || transformed > 1 || illusion > 1 ||
        !nds_decode_stages(stages, &m.stages) ||
        !nds_battler_valid(&m, NDS_GEN5_SPECIES_MAX, NDS_GEN5_MOVE_MAX, NDS_GEN5_TYPE_MAX)) {
        return false;
    }
    *out = m;
    return true;
}

static bool read_field(Region* r, const NdsGen5BattleLayout* b, NdsBattleSnapshot* out)
{
    static const NdsWeather k_weather[] = {NDS_WEATHER_NONE, NDS_WEATHER_SUN, NDS_WEATHER_RAIN,
                                           NDS_WEATHER_HAIL, NDS_WEATHER_SANDSTORM};
    uint8_t mode = region_u8(r, b->mode);
    uint8_t weather = region_u8(r, b->weather);
    uint8_t weather_turns = region_u8(r, b->weather_turns);
    out->trick_room_turns = region_u8(r, b->trick_room_turns);
    out->gravity_turns = region_u8(r, b->gravity_turns);
    if (!r->ok || mode > NDS_GEN5_MODE_DOUBLE ||
        weather >= sizeof(k_weather) / sizeof(k_weather[0]) || out->trick_room_turns > 5 ||
        out->gravity_turns > 5) {
        return false;
    }
    out->is_doubles = mode == NDS_GEN5_MODE_DOUBLE;
    out->battler_count = out->is_doubles ? 4 : 2;
    out->weather = k_weather[weather];
    out->weather_permanent = weather != 0 && weather_turns == 0xFF;
    out->weather_turns = weather != 0 && weather_turns != 0xFF ? weather_turns : 0;
    return true;
}

bool nds_gen5_read_battle(NdsMemoryReadFn read, void* user, const NdsGen5Layout* layout,
                          NdsBattleSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    uint32_t context, again;
    if (!layout || !layout->battle.available ||
        !nds_read_u32(read, user, layout->battle.context_ptr, &context)) {
        return false;
    }
    const NdsGen5BattleLayout* b = &layout->battle;
    if (context == 0) {
        return true;
    }
    if (!nds_pointer_valid(context) || !nds_range_valid(context, b->context_bytes)) {
        return false;
    }

    NdsBattleSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    snap.in_battle = true;
    Region r = {read, user, context, b->context_bytes, true};
    if (!read_field(&r, b, &snap)) {
        return false;
    }
    for (uint8_t i = 0; i < NDS_SIDES; i++) {
        if (!read_side(region_element(&r, b->sides, b->side_stride, i), b, &snap.sides[i])) {
            return false;
        }
    }
    for (uint8_t i = 0; i < snap.battler_count; i++) {
        if (!read_battler(region_element(&r, b->battlers, b->battler_stride, i), b, i,
                          &snap.battlers[i])) {
            return false;
        }
    }
    if (!nds_battle_sides_present(&snap) ||
        !nds_read_u32(read, user, b->context_ptr, &again) || again != context) {
        return false;
    }
    *out = snap;
    return true;
}
