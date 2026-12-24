#include "nds_wire.h"

#include <string.h>

static void put_bytes(NdsWire* w, const void* src, size_t n)
{
    if (w->overflow || n > sizeof(w->bytes) - w->size) {
        w->overflow = true;
        return;
    }
    memcpy(w->bytes + w->size, src, n);
    w->size += n;
}

static void put_u8(NdsWire* w, uint8_t v) { put_bytes(w, &v, 1); }

static void put_u16(NdsWire* w, uint16_t v)
{
    const uint8_t le[2] = {(uint8_t)v, (uint8_t)(v >> 8)};
    put_bytes(w, le, sizeof(le));
}

static void put_u32(NdsWire* w, uint32_t v)
{
    put_u16(w, (uint16_t)v);
    put_u16(w, (uint16_t)(v >> 16));
}

static void start(NdsWire* w, uint8_t generation, uint8_t kind)
{
    w->size = 0;
    w->overflow = false;
    put_u8(w, generation);
    put_u8(w, kind);
}

static void put_stat_bytes(NdsWire* w, const NdsStatBytes* s)
{
    const uint8_t v[6] = {s->hp, s->attack, s->defense, s->speed, s->sp_attack, s->sp_defense};
    put_bytes(w, v, sizeof(v));
}

static void put_moves(NdsWire* w, const uint16_t* moves, const uint8_t* pp)
{
    for (int i = 0; i < NDS_MOVE_SLOTS; i++) put_u16(w, moves[i]);
    put_bytes(w, pp, NDS_MOVE_SLOTS);
}

/* An empty slot is the single byte 0. */
static void put_pokemon(NdsWire* w, const NdsPokemon* p)
{
    put_u8(w, p->present ? 1 : 0);
    if (!p->present) return;
    put_u32(w, p->pid);
    put_u16(w, p->ot_id);
    put_u16(w, p->ot_secret_id);
    put_u8(w, p->is_shiny ? 1 : 0);
    put_u16(w, p->species);
    put_u16(w, p->held_item);
    put_u32(w, p->experience);
    put_u8(w, p->friendship);
    put_u8(w, p->ability);
    put_u8(w, p->hidden_ability ? 1 : 0);
    put_u8(w, p->nature);
    put_moves(w, p->moves, p->pp);
    put_bytes(w, p->pp_ups, sizeof(p->pp_ups));
    put_stat_bytes(w, &p->ivs);
    put_stat_bytes(w, &p->evs);
    put_u8(w, p->is_egg ? 1 : 0);
    put_u8(w, p->is_nicknamed ? 1 : 0);
    put_u8(w, p->fateful_encounter ? 1 : 0);
    put_u8(w, p->gender);
    put_u8(w, p->form);
    put_u8(w, p->pokerus);
    put_bytes(w, p->nickname, sizeof(p->nickname));
    put_bytes(w, p->ot_name, sizeof(p->ot_name));
    put_u8(w, p->has_party_stats ? 1 : 0);
    if (!p->has_party_stats) return;
    put_u32(w, p->status.raw);
    put_u8(w, p->level);
    put_u16(w, p->current_hp);
    put_u16(w, p->max_hp);
    put_u16(w, p->attack);
    put_u16(w, p->defense);
    put_u16(w, p->speed);
    put_u16(w, p->sp_attack);
    put_u16(w, p->sp_defense);
}

bool nds_wire_party(NdsWire* w, uint8_t generation, const NdsPartySnapshot* party)
{
    start(w, generation, NDS_WIRE_PARTY);
    put_u8(w, party->count);
    for (int i = 0; i < party->count && i < NDS_PARTY_CAPACITY; i++) put_pokemon(w, &party->members[i]);
    return !w->overflow;
}

bool nds_wire_box(NdsWire* w, uint8_t generation, const NdsBoxSnapshot* box)
{
    start(w, generation, NDS_WIRE_BOX);
    put_u8(w, box->box_index);
    for (int i = 0; i < NDS_BOX_SLOTS; i++) put_pokemon(w, &box->slots[i]);
    return !w->overflow;
}

static void put_battler(NdsWire* w, const NdsBattler* b)
{
    put_u8(w, b->present ? 1 : 0);
    if (!b->present) return;
    put_u8(w, b->side);
    put_u8(w, b->party_slot);
    put_u16(w, b->species);
    put_u8(w, b->form);
    put_u8(w, b->is_shiny ? 1 : 0);
    put_u8(w, b->gender);
    put_u16(w, b->held_item);
    put_u16(w, b->ability);
    put_u8(w, b->type1);
    put_u8(w, b->type2);
    put_u8(w, b->level);
    put_u16(w, b->current_hp);
    put_u16(w, b->max_hp);
    put_u16(w, b->attack);
    put_u16(w, b->defense);
    put_u16(w, b->speed);
    put_u16(w, b->sp_attack);
    put_u16(w, b->sp_defense);
    put_moves(w, b->moves, b->pp);
    const int8_t stages[NDS_STAGE_COUNT] = {
        b->stages.attack, b->stages.defense, b->stages.speed, b->stages.sp_attack,
        b->stages.sp_defense, b->stages.accuracy, b->stages.evasion};
    put_bytes(w, stages, sizeof(stages));
    put_u32(w, b->status.raw);
    put_u32(w, b->volatile_raw);
    put_u8(w, b->transformed ? 1 : 0);
    put_u8(w, b->illusion ? 1 : 0);
    put_u8(w, b->substitute ? 1 : 0);
    put_u16(w, b->substitute_hp);
}

static void put_side(NdsWire* w, const NdsSideState* s)
{
    put_u8(w, s->reflect ? 1 : 0);
    put_u8(w, s->light_screen ? 1 : 0);
    put_u8(w, s->safeguard ? 1 : 0);
    put_u8(w, s->mist ? 1 : 0);
    put_u8(w, s->stealth_rock ? 1 : 0);
    put_u8(w, s->reflect_turns);
    put_u8(w, s->light_screen_turns);
    put_u8(w, s->safeguard_turns);
    put_u8(w, s->mist_turns);
    put_u8(w, s->tailwind_turns);
    put_u8(w, s->lucky_chant_turns);
    put_u8(w, s->spikes_layers);
    put_u8(w, s->toxic_spikes_layers);
}

bool nds_wire_battle(NdsWire* w, uint8_t generation, const NdsBattleSnapshot* battle)
{
    start(w, generation, NDS_WIRE_BATTLE);
    put_u8(w, battle->in_battle ? 1 : 0);
    if (!battle->in_battle) return !w->overflow;
    put_u8(w, battle->is_doubles ? 1 : 0);
    put_u8(w, battle->battler_count);
    for (int i = 0; i < battle->battler_count && i < NDS_MAX_BATTLERS; i++) put_battler(w, &battle->battlers[i]);
    put_u8(w, (uint8_t)battle->weather);
    put_u8(w, battle->weather_permanent ? 1 : 0);
    put_u32(w, battle->weather_turns);
    put_u8(w, battle->trick_room_turns);
    put_u8(w, battle->gravity_turns);
    for (int i = 0; i < NDS_SIDES; i++) put_side(w, &battle->sides[i]);
    return !w->overflow;
}

bool nds_wire_gen4_progress(NdsWire* w, const NdsGen4Progress* progress)
{
    start(w, 4, NDS_WIRE_PROGRESS);
    put_u16(w, progress->trainer_id);
    put_u16(w, progress->trainer_secret_id);
    put_u8(w, progress->badges_mask);
    put_u8(w, progress->kanto_badges_mask);
    put_u16(w, progress->map_id);
    put_u32(w, (uint32_t)progress->x);
    put_u32(w, (uint32_t)progress->z);
    return !w->overflow;
}

bool nds_wire_gen5_progress(NdsWire* w, const NdsGen5Progress* progress)
{
    start(w, 5, NDS_WIRE_PROGRESS);
    put_u8(w, progress->badges_mask);
    put_u8(w, progress->map_id_known ? 1 : 0);
    put_u16(w, progress->map_id_known ? progress->map_id : 0);
    return !w->overflow;
}
