/* Authored adapter for the optional operands of unbound-cfru.js; no engine code is stored here.
 * extended_oracle.py compiles it against the external pinned source and generates the three
 * extended_*.h headers in its scratch directory (functions and tables taken from that source). */
#include <stdio.h>
#include <stdlib.h>
#include <assert.h>
#include "src/defines.h"
#include "src/defines_battle.h"
#include "include/new/move_tables.h"
#include "include/new/ability_tables.h"
#include "include/constants/moves.h"
#include "include/constants/pokedex.h"
#include "include/constants/species.h"
#include "include/constants/items.h"

static struct BattleMove host_moves[MOVES_COUNT];
static struct SpecialMoveFlags host_move_flags[MOVES_COUNT];
#define gBattleMoves host_moves
#define gSpecialMoveFlags host_move_flags
#undef gTerrainType
static u8 host_terrain;
#define gTerrainType host_terrain
#undef gBitTable
static const u32 host_bits[4] = {1,2,4,8};
#define gBitTable host_bits

/* Operand order is shared with extended_matrix.FIELDS through extended_fields.h. */
enum {
#include "extended_fields.h"
    FIELD_COUNT
};
static int v[FIELD_COUNT];

#include "src/damage_calc.c"

#define STATE(name) __typeof__(name) name
STATE(gBankAttacker); STATE(gBankTarget); STATE(gBattleMons); STATE(gBattleMoveDamage);
STATE(gBattleMovePower); STATE(gBattleScripting); STATE(gBattleTypeFlags); STATE(gBattleWeather);
STATE(gBattlersCount); STATE(gBattlescriptCurrInstr); STATE(gChosenMovesByBanks);
STATE(gCritMultiplier); STATE(gCurrentMove); STATE(gDisableStructs); STATE(gDynamicBasePower);
STATE(gEnemyParty); STATE(gLastHitByType); STATE(gLastLandedMoves); STATE(gLastPrintedMoves);
STATE(gLastUsedAbility); STATE(gMain); STATE(gMoveResultFlags); STATE(gMultiHitCounter);
STATE(gPlayerParty); STATE(gProtectStructs); STATE(gSideStatuses); STATE(gSideTimers);
STATE(gStatuses3); STATE(gAbsentBattlerFlags);
u8 gBattleCommunication[8];
static struct NewBattleStruct new_battle;
struct NewBattleStruct *gNewBS = &new_battle;
static struct BattleStruct battle;
struct BattleStruct *gBattleStruct = &battle;
static struct UnknownFlags resource_flags;
static struct BattleResources resources = {.flags = &resource_flags};
struct BattleResources *gBattleResources = &resources;
const struct NaturalGiftStruct gNaturalGiftTable[1] = {0};
const struct FlingStruct gFlingTable[1] = {0};
struct AlternateSize gAlternateSpeciesSizeTable[1] = {{.species = SPECIES_TABLES_TERMIN}};
const u8 gDynamaxMovePowers[1] = {0};
const u8 gStatStageRatios[13][2] = {
    {2,8},{2,7},{2,6},{2,5},{2,4},{2,3},{2,2},
    {3,2},{4,2},{5,2},{6,2},{7,2},{8,2}
};
static u8 effects[4], qualities[4];
static u16 random_operand;
u32 udivsi(u32 a, u32 b) { assert(b); return a / b; }
u32 MathMax(u32 a, u32 b) { return a > b ? a : b; }
u32 MathMin(u32 a, u32 b) { return a < b ? a : b; }
u16 Random(void) { return random_operand; }
u8 GetBattlerSide(u8 bank) { assert(bank < 4); return bank & 1; }
u8 GetBaseMoveTarget(u16 move, u8 bank) { (void)bank; return gBattleMoves[move].target; }
u8 GetBankItemEffect(u8 bank) { assert(bank < 4); return effects[bank]; }
u8 ItemId_GetHoldEffect(u16 item) { assert(item <= 4); return item ? effects[item-1] : 0; }
u8 ItemId_GetHoldEffectParam(u16 item) { assert(item <= 4); return item ? qualities[item-1] : 0; }
u16 GetBaseCurrentHP(u8 bank) { return gBattleMons[bank].hp; }
bool8 IsOfType(u8 bank, u8 type) {
    return gBattleMons[bank].type1 == type || gBattleMons[bank].type2 == type;
}
bool8 WeatherHasEffect(void) { return TRUE; } /* No suppression abilities admitted. */
bool8 IsInverseBattle(void) { return FALSE; }
bool8 IsWonderRoomActive(void) { return FALSE; }
bool8 IsScaleMonsBattle(void) { return FALSE; }
bool8 IsZMove(u16 move) { (void)move; return FALSE; }
bool8 IsAnyMaxMove(u16 move) { (void)move; return FALSE; }
bool8 IsDynamaxed(u8 bank) { (void)bank; return FALSE; }
bool8 IsFloatingWithMagnetism(u8 bank) { (void)bank; return FALSE; }
bool8 IsAffectedByShadowShieldBattle(u8 bank) { (void)bank; return FALSE; }
bool8 IsIonDelugeActive(void) { return FALSE; }
bool8 IsWaterSportActive(void) { return FALSE; }
bool8 IsMudSportActive(void) { return FALSE; }
bool8 IsGravityActive(void) { return FALSE; }
bool8 BankSideHasSwamp(u8 bank) { (void)bank; return FALSE; }
/* Wonder Guard only asks whether this is a two-turn move's charging turn; none is admitted. */
u8 AttacksThisTurn(u8 bank, u16 move) { (void)bank; (void)move; return 2; }
/* Operands that the engine would otherwise read from out-of-scope state. */
bool8 BankHasTailwind(u8 bank) { return v[bank == 0 ? F_attacker_tailwind : F_defender_tailwind] == 1; }
bool8 BankMovedBefore(u8 a, u8 b) { (void)a; (void)b; return v[F_defender_already_moved] == 1; }
bool8 CanKnockOffItem(u8 bank) { (void)bank; return v[F_defender_item_removable] == 1; }
bool8 CanSpeciesEvolve(u16 species) { (void)species; return v[F_defender_can_evolve] == 1; }
void RecordAbilityBattle(u8 bank, u8 ability) { (void)bank; (void)ability; }
u8 AbilityBattleEffects(u8 case_id, u8 bank, u8 ability, u8 special, u16 move) {
    (void)special; (void)move;
    for (int b = 0; b < gBattlersCount; ++b) {
        if (gBattleMons[b].ability != ability || !gBattleMons[b].hp) continue;
        if (case_id == ABILITYEFFECT_CHECK_ON_FIELD) return b + 1;
        if (case_id == ABILITYEFFECT_CHECK_OTHER_SIDE && (b & 1) != (bank & 1)) return b + 1;
    }
    return 0;
}
u16 SpeciesToNationalPokedexNum(u16 species) {
    switch (species) {
        case SPECIES_PIKACHU: return NATIONAL_DEX_PIKACHU;
        case SPECIES_LATIOS: return NATIONAL_DEX_LATIOS;
        default: return species;
    }
}
u16 GetPokedexHeightWeight(u16 dex, u8 data) {
    (void)data;
    return v[dex == SpeciesToNationalPokedexNum(gBattleMons[0].species) ? F_attacker_weight : F_defender_weight];
}

__attribute__((noreturn)) static void unexpected(void) {
    fputs("out-of-scope engine helper reached\n", stderr); exit(3);
}
#include "extended_tables.h"
#include "extended_source.h"
#include "extended_unsupported.h"
extern __typeof__(ProtectsAgainstZMoves) ProtectsAgainstZMoves __attribute__((alias("unexpected")));

static int given(int field, int fallback) { return v[field] < 0 ? fallback : v[field]; }

static u16 item_species(int effect, int active) {
    if (active != 1) return 0;
    switch (effect) {
        case ITEM_EFFECT_LIGHT_BALL: return SPECIES_PIKACHU;
        case ITEM_EFFECT_THICK_CLUB: return SPECIES_MAROWAK;
        case ITEM_EFFECT_SOUL_DEW: return SPECIES_LATIOS;
        case ITEM_EFFECT_DEEP_SEA_TOOTH: case ITEM_EFFECT_DEEP_SEA_SCALE: return SPECIES_CLAMPERL;
        default: return 0;
    }
}

static const u16 kind_moves[] = {
    MOVE_POUND, MOVE_SONICBOOM, MOVE_SEISMICTOSS, MOVE_SUPERFANG, MOVE_PSYSHOCK, MOVE_BODYPRESS,
    MOVE_FOULPLAY, MOVE_PHOTONGEYSER, MOVE_CHIPAWAY, MOVE_KNOCKOFF, MOVE_ACROBATICS, MOVE_ERUPTION,
    MOVE_FLAIL, MOVE_FACADE, MOVE_BRINE, MOVE_VENOSHOCK, MOVE_HEX, MOVE_LOWKICK, MOVE_HEAVYSLAM,
    MOVE_GYROBALL, MOVE_ELECTROBALL, MOVE_STOREDPOWER, MOVE_WEATHERBALL, MOVE_FREEZEDRY,
    MOVE_FLYINGPRESS, MOVE_BRICKBREAK, MOVE_SOLARBEAM, MOVE_EARTHQUAKE,
};

static void setup(void) {
    memset(gBattleMons, 0, sizeof(gBattleMons));
    memset(&new_battle, 0, sizeof(new_battle));
    memset(&battle, 0, sizeof(battle));
    memset(&resource_flags, 0, sizeof(resource_flags));
    memset(gProtectStructs, 0, sizeof(gProtectStructs));
    memset(gStatuses3, 0, sizeof(gStatuses3));
    memset(gSideStatuses, 0, sizeof(gSideStatuses));
    memset(gDisableStructs, 0, sizeof(gDisableStructs));
    gBankAttacker = 0; gBankTarget = 1;
    gBattlersCount = v[F_doubles] ? 4 : 2;
    gBattleTypeFlags = v[F_doubles] ? BATTLE_TYPE_DOUBLE : 0;
    gDynamicBasePower = 0; gMultiHitCounter = 0; gMoveResultFlags = 0;
    gBattleWeather = v[F_weather];
    host_terrain = given(F_terrain, 0);
    for (int b = 0; b < 4; ++b) {
        gBattleMons[b].species = 1 + b;
        gBattleMons[b].level = 50;
        gBattleMons[b].hp = gBattleMons[b].maxHP = 300;
        gBattleMons[b].attack = gBattleMons[b].defense = gBattleMons[b].speed = 100;
        gBattleMons[b].spAttack = gBattleMons[b].spDefense = 100;
        gBattleMons[b].type3 = TYPE_BLANK;
        gBattleMons[b].item = b + 1;
        effects[b] = qualities[b] = 0;
        memset(gBattleMons[b].statStages, 6, sizeof(gBattleMons[b].statStages));
        gNewBS->criticalMultiplier[b] = v[F_critical] ? CRIT_MULTIPLIER : BASE_CRIT_MULTIPLIER;
    }

    struct BattlePokemon *atk = &gBattleMons[0], *def = &gBattleMons[1];
    int kind = given(F_move_kind, 0), flags = given(F_move_flags, 0);
    assert((size_t)kind < sizeof(kind_moves) / sizeof(kind_moves[0]));
    gCurrentMove = kind_moves[kind];
    host_moves[gCurrentMove] = (struct BattleMove){
        .power = v[F_power], .type = v[F_move_type], .split = v[F_category],
        .effect = kind == 25 ? EFFECT_BRICK_BREAK : EFFECT_HIT, .target = MOVE_TARGET_SELECTED,
        .flags = flags & 2 ? FLAG_MAKES_CONTACT : 0};
    host_move_flags[gCurrentMove] = source_move_flags[gCurrentMove];
    host_move_flags[gCurrentMove].gSheerForceBoostedMoves = !!(flags & 1);
    host_move_flags[gCurrentMove].gPunchingMoves = !!(flags & 4);
    host_move_flags[gCurrentMove].gBitingMoves = !!(flags & 8);
    host_move_flags[gCurrentMove].gPercent33RecoilMoves = !!(flags & 16);
    host_move_flags[gCurrentMove].gPulseAuraMoves = !!(flags & 32);
    host_move_flags[gCurrentMove].gSoundMoves = !!(flags & 64);
    /* Bit 128 marks a stat-changing move; the calculator refuses it with Parental Bond. */
    assert(v[F_parental_bond_active] != 1 || !(flags & 128));
    host_move_flags[gCurrentMove].gMovesCanUnfreezeAttacker = !!(flags & 256);

    atk->level = v[F_level];
    atk->attack = v[F_attack]; atk->spAttack = v[F_sp_attack];
    atk->defense = given(F_attacker_defense, 100); atk->speed = given(F_attacker_speed, 100);
    def->defense = v[F_defense]; def->spDefense = v[F_sp_defense];
    def->attack = given(F_defender_attack, 100); def->speed = given(F_defender_speed, 100);
    atk->type1 = v[F_attacker_type_1]; atk->type2 = v[F_attacker_type_2];
    def->type1 = v[F_defender_type_1]; def->type2 = v[F_defender_type_2];
    /* Put counted boosts on stats the damage step never reads. */
    static const u8 unread[] = {STAT_STAGE_DEF, STAT_STAGE_SPEED, STAT_STAGE_SPDEF, STAT_STAGE_ACC};
    int boosts = given(F_attacker_positive_stages, 0);
    for (size_t s = 0; s < sizeof(unread); ++s) {
        int step = boosts > 6 ? 6 : boosts;
        STAT_STAGE(0, unread[s]) = 6 + step; boosts -= step;
    }
    assert(!boosts);
    STAT_STAGE(0, STAT_STAGE_ATK) = v[F_attack_stage]; STAT_STAGE(0, STAT_STAGE_SPATK) = v[F_sp_attack_stage];
    STAT_STAGE(1, STAT_STAGE_DEF) = v[F_defense_stage]; STAT_STAGE(1, STAT_STAGE_SPDEF) = v[F_sp_defense_stage];
    if (v[F_attacker_defense_stage] >= 0) STAT_STAGE(0, STAT_STAGE_DEF) = v[F_attacker_defense_stage];
    if (v[F_defender_attack_stage] >= 0) STAT_STAGE(1, STAT_STAGE_ATK) = v[F_defender_attack_stage];
    if (v[F_attacker_speed_stage] >= 0) STAT_STAGE(0, STAT_STAGE_SPEED) = v[F_attacker_speed_stage];
    if (v[F_defender_speed_stage] >= 0) STAT_STAGE(1, STAT_STAGE_SPEED) = v[F_defender_speed_stage];
    atk->status1 = v[F_attacker_status]; def->status1 = given(F_defender_status, 0);
    atk->maxHP = given(F_attacker_max_hp, 300);
    atk->hp = given(F_attacker_hp, v[F_attacker_pinch_active] == 1 ? 100 : 300);
    def->maxHP = given(F_defender_max_hp, 999);
    def->hp = given(F_defender_hp, v[F_defender_full_hp] == 0 ? 998 : 999);
    gSideStatuses[1] = v[F_screens];

    atk->ability = v[F_attacker_ability]; def->ability = v[F_defender_ability];
    effects[0] = v[F_attacker_hold_effect]; qualities[0] = given(F_attacker_item_param, 0);
    effects[1] = v[F_defender_hold_effect]; qualities[1] = given(F_defender_item_param, 0);
    u16 species = item_species(effects[0], v[F_attacker_species_item_active]);
    if (species) atk->species = species;
    species = item_species(effects[1], v[F_defender_species_item_active]);
    if (species) def->species = species;
    if (v[F_attacker_itemless] == 1) atk->item = 0;
    gNewBS->MetronomeCounter[0] = given(F_attacker_metronome_percent, 0);
    gNewBS->SlowStartTimers[0] = v[F_slow_start_active] == 1;
    gNewBS->StakeoutCounters[1] = v[F_stakeout_active] == 1;
    if (v[F_flash_fire_active] == 1) resource_flags.flags[0] |= RESOURCE_FLAG_FLASH_FIRE;

    if (v[F_doubles]) {
        int side = v[F_defender_side_count], targets = v[F_target_count];
        if (side == 1) gBattleMons[3].hp = 0;
        if (v[F_is_spread]) {
            assert(targets == side || targets == side + 1);
            host_moves[gCurrentMove].target = targets == side ? MOVE_TARGET_BOTH : MOVE_TARGET_FOES_AND_ALLY;
        }
        if (v[F_battery]) gBattleMons[2].ability = ABILITY_BATTERY;
        if (v[F_power_spot]) gBattleMons[2].ability = ABILITY_POWERSPOT;
        if (v[F_steely_spirit]) gBattleMons[2].ability = ABILITY_STEELYSPIRIT;
        if (v[F_friend_guard]) gBattleMons[3].ability = ABILITY_FRIENDGUARD;
        gProtectStructs[0].helpingHand = v[F_helping_hand];
    }

    /* attackcanceler hides every other battler's ignored ability, the target's ally included, for the
     * whole move (DisabledMoldBreakerAbilities). */
    for (int b = 1; b < gBattlersCount; ++b)
        if (IsTargetAbilityIgnored(gBattleMons[b].ability, atk->ability, gCurrentMove))
            gBattleMons[b].ability = ABILITY_NONE;
    /* CANCELLER_THAW cures the attacker before damage. */
    if ((atk->status1 & STATUS1_FREEZE) && gSpecialMoveFlags[gCurrentMove].gMovesCanUnfreezeAttacker)
        atk->status1 &= ~STATUS1_FREEZE;
    /* Force the observed grounding when it differs from what type and ability already imply. */
    for (int b = 0; b < 2; ++b) {
        int grounded = v[b ? F_defender_grounded : F_attacker_grounded];
        if (grounded >= 0 && CheckGrounding(b) != grounded)
            gStatuses3[b] |= grounded ? STATUS3_ROOTED : STATUS3_LEVITATING;
    }
    /* TryActivateGemBattlescript consumes a matching Gem before damage. */
    if (effects[0] == ITEM_EFFECT_GEM) {
        gNewBS->consumedGem = qualities[0] == GetMoveTypeSpecial(0, gCurrentMove);
        if (gNewBS->consumedGem) { effects[0] = 0; atk->item = 0; }
    }
}

static void strike(int *rolls) {
    static const u8 script[16] = {0};
    int kind = given(F_move_kind, 0);
    gBattlescriptCurrInstr = script;
    gMoveResultFlags = 0;
    if (kind >= 1 && kind <= 3) {
        gBattleStruct->dynamicMoveType = GetMoveTypeSpecial(0, gCurrentMove);
        atk4A_typecalc2();
        if (kind == 3) atk94_damagetohalftargethp();
        else gBattleMoveDamage = kind == 1 ? v[F_fixed_damage] : gBattleMons[0].level;
        for (int i = 0; i < 16; ++i)
            rolls[i] = gMoveResultFlags & MOVE_RESULT_NO_EFFECT ? 0 : gBattleMoveDamage;
        return;
    }
    atk05_damagecalc();
    atk06_typecalc();
    s32 before_random = (gMoveResultFlags & MOVE_RESULT_NO_EFFECT) ? 0 : gBattleMoveDamage;
    for (int i = 0; i < 16; ++i) {
        gBattleMoveDamage = before_random; random_operand = 15 - i;
        ApplyRandomDmgMultiplier();
        rolls[i] = gBattleMoveDamage;
    }
}

int main(void) {
    while (1) {
        for (int i = 0; i < FIELD_COUNT; ++i) {
            int got = scanf("%d", &v[i]);
            if (got == EOF && i == 0) return ferror(stdout) ? 2 : 0;
            if (got != 1) return 2;
        }
        int first[16], later[16];
        int parental = v[F_parental_bond_active] == 1;
        int strikes = parental ? 2 : given(F_hits_min, 1);
        setup();
        gNewBS->ParentalBondOn = parental ? 2 : 0;
        strike(first);
        if (strikes > 1) {
            /* The first strike leaves the target below full HP and eats its resist berry. */
            if (gBattleMons[1].hp == gBattleMons[1].maxHP && gBattleMons[1].hp > 1) --gBattleMons[1].hp;
            if (effects[1] == ITEM_EFFECT_WEAKNESS_BERRY) effects[1] = 0;
            gNewBS->ParentalBondOn = parental;
            memset(gNewBS->ResultFlags, 0, sizeof(gNewBS->ResultFlags));
            strike(later);
        }
        for (int i = 0; i < 16; ++i)
            printf("%s%d", i ? " " : "", first[i] + (strikes > 1 ? (strikes - 1) * later[i] : 0));
        puts("");
    }
}
