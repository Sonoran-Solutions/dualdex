/*
 * DualDex native QuickJS Gen 1-2 calculator suite + multi-ruleset engine tests.
 *
 * Runs the REAL engine (native/src/js_calc_engine.c) against the pinned QuickJS
 * submodule and the shipped bundles:
 *   - app/src/main/assets/gen12_calc_bundle.js in JS_CALC_RULESET_GEN12
 *   - app/src/main/assets/calc_bundle.js       in JS_CALC_RULESET_DEFAULT
 * Driven by `./ci.sh test` (calc_test()), which fails closed when this binary
 * exits non-zero. ROM-free.
 *
 * Expected-value provenance
 * -------------------------
 * Every golden is hand-derived from the Gen 1-2 cartridge formulas (pokered /
 * pokecrystal), independently of the engine, and the full 39-roll vector is
 * asserted, not just min/max:
 *
 *   Stat Exp term t = floor(min(255, ceil(sqrt(StatExp))) / 4)       (0..63)
 *   HP     = floor(((2*(base + HP_DV) + t) * L) / 100) + L + 10
 *   other  = floor(((2*(base + DV)    + t) * L) / 100) + 5
 *   HP_DV  = (Atk&1)<<3 | (Def&1)<<2 | (Spe&1)<<1 | (Spc&1)
 *   Gen 1: one Special (base Spc, Spc DV, Spc Stat Exp) for attack and defense.
 *   Gen 2: SpA/SpD bases split, both still use the Spc DV and Spc Stat Exp.
 *
 *   stages (non-crit): x[1,1.5,2,..,4] or x[66,50,40,33,28,25]/100, 1..999
 *   Gen 1 badge (non-crit): floor(stat * 9 / 8); burn: floor(Atk / 2) (non-crit)
 *   crit ignoring modifiers: party (raw) stats; Gen 1 also doubles the level
 *   base   = floor(floor(floor(2*L/5 + 2) * A * BP / D) / 50)
 *          -> Gen 2 crit x2 -> Gen 2 type item floor(x * 1.1)
 *          -> min(997, x) + 2 -> STAB floor(x * 1.5) -> type effectiveness
 *   rolls  = floor(base * r / 255) for r = 217..255 (Gen 2: minimum 1)
 *
 * The arithmetic is written next to each fixture. A regression to stock
 * @smogon/calc 0.11.0 behaviour (Stats.calcStatRBYFromDV hard-codes the
 * maximum +63 term, and calculate()'s attacker.clone()/defender.clone() would
 * rebuild that) changes the Stat Exp 0 vectors and the raw stats.
 */

#include "js_calc_engine.h"
#include "json_lite.h"

#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define ANSI_GREEN "\033[0;32m"
#define ANSI_RED   "\033[0;31m"
#define ANSI_RESET "\033[0m"

#define DEFAULT_BUNDLE_PATH "app/src/main/assets/calc_bundle.js"
#define GEN12_BUNDLE_PATH "app/src/main/assets/gen12_calc_bundle.js"

#define GEN12_ROLLS 39
#define GEN3_ROLLS 16

static int g_passed = 0;
static int g_failed = 0;
static const char* g_fixture = "(suite)";

static void check_condition(const char* field, int condition) {
    if (condition) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s: condition not satisfied" ANSI_RESET "\n", g_fixture, field);
}

static void check_int(const char* field, long expected, long actual) {
    if (expected == actual) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s: expected %ld, got %ld" ANSI_RESET "\n", g_fixture, field, expected, actual);
}

static void check_str(const char* field, const char* expected, const char* actual) {
    if (actual && strcmp(expected, actual) == 0) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s: expected \"%s\", got \"%s\"" ANSI_RESET "\n",
           g_fixture, field, expected, actual ? actual : "(missing)");
}

/* Reads an exact integer: a finite, integral JSON number within int range.
 * Returns 0 (and leaves *out untouched) for anything else, so a fractional
 * value can never be truncated into a pass. */
static int read_int(const jl_value* value, long* out) {
    if (!jl_is_num(value)) return 0;
    double number = jl_num(value);
    if (!isfinite(number) || number != floor(number)) return 0;
    if (number < -2147483648.0 || number > 2147483647.0) return 0;
    *out = (long)number;
    return 1;
}

static void check_json_int(const char* field, long expected, const jl_value* value) {
    long actual = 0;
    if (!read_int(value, &actual)) {
        g_failed++;
        printf(ANSI_RED "  [FAIL] %s / %s: expected integer %ld, value missing or not an exact integer"
               ANSI_RESET "\n", g_fixture, field, expected);
        return;
    }
    check_int(field, expected, actual);
}

static char* read_file_to_string(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) return NULL;
    if (fseek(f, 0, SEEK_END) != 0) { fclose(f); return NULL; }
    long sz = ftell(f);
    if (sz < 0) { fclose(f); return NULL; }
    if (fseek(f, 0, SEEK_SET) != 0) { fclose(f); return NULL; }
    char* buf = (char*)malloc((size_t)sz + 1);
    if (!buf) { fclose(f); return NULL; }
    size_t rd = fread(buf, 1, (size_t)sz, f);
    buf[rd] = '\0';
    fclose(f);
    return buf;
}

/* Asserts every roll, plus min/max/range consistency. */
static void check_rolls(const jl_value* doc, const int* expected, int count) {
    const jl_value* damage = jl_get(doc, "damage");
    check_condition("damage is an array", jl_is_arr(damage));
    check_int("damage roll count", count, jl_len(damage));
    if (jl_len(damage) != count) return;
    char field[32];
    for (int i = 0; i < count; i++) {
        snprintf(field, sizeof(field), "damage[%d]", i);
        check_json_int(field, expected[i], jl_at(damage, i));
    }
    check_json_int("minDamage", expected[0], jl_get(doc, "minDamage"));
    check_json_int("maxDamage", expected[count - 1], jl_get(doc, "maxDamage"));
    const jl_value* range = jl_get(doc, "range");
    check_int("range length", 2, jl_len(range));
    if (jl_len(range) == 2) {
        check_json_int("range[0]", expected[0], jl_at(range, 0));
        check_json_int("range[1]", expected[count - 1], jl_at(range, 1));
    }
}

/* Stat order everywhere below: hp, atk, def, spa, spd, spe. */
static const char* const STAT_KEYS[6] = {"hp", "atk", "def", "spa", "spd", "spe"};

static void check_stats(const jl_value* doc, const char* key, const int expected[6]) {
    const jl_value* stats = jl_get(doc, key);
    check_condition(key, stats != NULL && stats->type == JL_OBJ);
    char field[64];
    for (int i = 0; i < 6; i++) {
        snprintf(field, sizeof(field), "%s.%s", key, STAT_KEYS[i]);
        check_json_int(field, expected[i], jl_get(stats, STAT_KEYS[i]));
    }
}

/* ------------------------------------------------------------------ */
/* Request building blocks.                                            */
/* ------------------------------------------------------------------ */

#define TAUROS(extra) "\"attacker\":{\"species\":\"Tauros\",\"level\":50" extra "},"
#define SNORLAX_DEF(extra) "\"defender\":{\"species\":\"Snorlax\",\"level\":50" extra "},"
#define BODY_SLAM "\"move\":{\"name\":\"Body Slam\"}"
#define BODY_SLAM_CRIT "\"move\":{\"name\":\"Body Slam\",\"isCrit\":true}"
#define GEN1_TAUROS_VS_SNORLAX(atk_extra, def_extra, move) \
    "{\"gen\":1," TAUROS(atk_extra) SNORLAX_DEF(def_extra) move "}"

/* L50 Tauros, Gen 1 base HP 75 / Atk 100 / Def 95 / Spc 70 / Spe 110, all DVs 15
 * (HP DV 1111b = 15), Stat Exp 0 (t = 0):
 *   HP  floor((2*90)*50/100) + 60 = 150     Atk floor((2*115)*50/100) + 5 = 120
 *   Def floor((2*110)*50/100) + 5 = 115     Spc floor((2*85)*50/100) + 5 = 90
 *   Spe floor((2*125)*50/100) + 5 = 130
 * Stock @smogon/calc would report Atk floor((230+63)*50/100)+5 = 151. */
static const int TAUROS_RAW[6] = {150, 120, 115, 90, 90, 130};

/* L50 Snorlax, Gen 1 base 160 / 110 / 65 / Spc 65 / 30, DVs 15, Stat Exp 0:
 *   HP floor(350*50/100) + 60 = 235, Atk 130, Def floor(160*50/100) + 5 = 85,
 *   Spc 85, Spe 50. */
static const int SNORLAX_G1_RAW[6] = {235, 130, 85, 85, 85, 50};

/* Body Slam: Normal, 85 BP, physical; Tauros gets STAB; Normal vs Normal x1.
 * L50 non-crit level factor floor(2*50/5 + 2) = 22; Gen 1 crit uses L = 100:
 * floor(2*100/5 + 2) = 42. */

/* (1) Stat Exp 0: A 120, D 85: floor(22*120*85/85) = 2640 -> floor(2640/50) = 52
 *     -> +2 = 54 -> STAB floor(54*1.5) = 81; rolls floor(81*r/255). */
static const int ROLLS_81[GEN12_ROLLS] = {
    68, 69, 69, 69, 70, 70, 70, 71, 71, 71, 72, 72, 72, 73, 73, 73, 74, 74, 74, 74,
    75, 75, 75, 76, 76, 76, 77, 77, 77, 78, 78, 78, 79, 79, 79, 80, 80, 80, 81};

/* (1) Stat Exp 65535 on Atk: t = floor(min(255, 256)/4) = 63, A = floor(293*50/100)+5 = 151:
 *     floor(22*151*85/85) = 3322 -> 66 -> 68 -> STAB 102. */
static const int ROLLS_102[GEN12_ROLLS] = {
    86, 87, 87, 88, 88, 88, 89, 89, 90, 90, 90, 91, 91, 92, 92, 92, 93, 93, 94, 94,
    94, 95, 95, 96, 96, 96, 97, 97, 98, 98, 98, 99, 99, 100, 100, 100, 101, 101, 102};

/* (3) +2 Atk non-crit: A = floor(120*2) = 240: floor(22*240*85/85) = 5280 -> 105 -> 107
 *     -> STAB floor(160.5) = 160. */
static const int ROLLS_160[GEN12_ROLLS] = {
    136, 136, 137, 138, 138, 139, 139, 140, 141, 141, 142, 143, 143, 144, 144, 145, 146, 146, 147, 148,
    148, 149, 149, 150, 151, 151, 152, 153, 153, 154, 154, 155, 156, 156, 157, 158, 158, 159, 160};

/* (3)(4)(5) Gen 1 crit: stages, badges, burn and liveStats are all ignored; the
 *     party stats A = 120 (Stat Exp 0, NOT 151) and D = 85 are used with L doubled:
 *     floor(42*120*85/85) = 5040 -> 100 -> 102 -> STAB 153. */
static const int ROLLS_153[GEN12_ROLLS] = {
    130, 130, 131, 132, 132, 133, 133, 134, 135, 135, 136, 136, 137, 138, 138, 139, 139, 140, 141, 141,
    142, 142, 143, 144, 144, 145, 145, 146, 147, 147, 148, 148, 149, 150, 150, 151, 151, 152, 153};

/* (4) Atk badge non-crit: A = floor(120*9/8) = 135: 22*135*85/85 = 2970 -> 59 -> 61 -> STAB 91. */
static const int ROLLS_91[GEN12_ROLLS] = {
    77, 77, 78, 78, 78, 79, 79, 79, 80, 80, 81, 81, 81, 82, 82, 82, 83, 83, 83, 84,
    84, 84, 85, 85, 86, 86, 86, 87, 87, 87, 88, 88, 88, 89, 89, 89, 90, 90, 91};

/* (4) Atk badge + defender Def badge: D = floor(85*9/8) = 95:
 *     floor(22*135*85/95) = floor(252450/95) = 2657 -> 53 -> 55 -> STAB floor(82.5) = 82. */
static const int ROLLS_82[GEN12_ROLLS] = {
    69, 70, 70, 70, 71, 71, 71, 72, 72, 72, 72, 73, 73, 73, 74, 74, 74, 75, 75, 75,
    76, 76, 76, 77, 77, 77, 78, 78, 78, 79, 79, 79, 80, 80, 80, 81, 81, 81, 82};

/* (4) liveStats Atk 200 (e.g. a re-applied badge boost read from the battle struct):
 *     floor(22*200*85/85) = 4400 -> 88 -> 90 -> STAB 135. */
static const int ROLLS_135[GEN12_ROLLS] = {
    114, 115, 115, 116, 117, 117, 118, 118, 119, 119, 120, 120, 121, 121, 122, 122, 123, 123, 124, 124,
    125, 126, 126, 127, 127, 128, 128, 129, 129, 130, 130, 131, 131, 132, 132, 133, 133, 134, 135};

/* (5) Burned non-crit: A = floor(120/2) = 60: 22*60*85/85 = 1320 -> 26 -> 28 -> STAB 42. */
static const int ROLLS_42[GEN12_ROLLS] = {
    35, 35, 36, 36, 36, 36, 36, 36, 37, 37, 37, 37, 37, 37, 38, 38, 38, 38, 38, 38,
    39, 39, 39, 39, 39, 39, 40, 40, 40, 40, 40, 40, 41, 41, 41, 41, 41, 41, 42};

/* (6) L50 Alakazam (Spc / SpA 135 -> floor(2*150*50/100)+5 = 155) Psychic (90 BP, special,
 *     STAB) vs Snorlax. Same DVs (15) and Stat Exp (0) in both generations.
 *     Gen 1: unified Spc 65 -> D = 85: floor(22*155*90/85) = floor(306900/85) = 3610
 *            -> 72 -> 74 -> STAB 111.
 *     Gen 2: split SpD 110 -> D = floor(2*125*50/100)+5 = 130: floor(306900/130) = 2360
 *            -> 47 -> 49 -> STAB floor(73.5) = 73. */
static const int ROLLS_G1_PSYCHIC_111[GEN12_ROLLS] = {
    94, 94, 95, 95, 96, 96, 97, 97, 97, 98, 98, 99, 99, 100, 100, 100, 101, 101, 102, 102,
    103, 103, 104, 104, 104, 105, 105, 106, 106, 107, 107, 107, 108, 108, 109, 109, 110, 110, 111};
static const int ROLLS_G2_PSYCHIC_73[GEN12_ROLLS] = {
    62, 62, 62, 62, 63, 63, 63, 64, 64, 64, 64, 65, 65, 65, 66, 66, 66, 66, 67, 67,
    67, 68, 68, 68, 68, 69, 69, 69, 70, 70, 70, 70, 71, 71, 71, 72, 72, 72, 73};
static const int ALAKAZAM_G1_RAW[6] = {130, 70, 65, 155, 155, 140};
static const int ALAKAZAM_G2_RAW[6] = {130, 70, 65, 155, 105, 140};
static const int SNORLAX_G2_RAW[6] = {235, 130, 85, 85, 130, 50};

/* (7) Gen 2 Hidden Power, DVs Atk 15 / Def 13 / Spe 15 / Spc 15:
 *     type index (15&3)*4 + (13&3) = 13 -> Ice; MSBs 1111b = 15:
 *     power floor((5*15 + (15&3)) / 2) + 31 = floor(78/2) + 31 = 70.
 *     L50 Snorlax SpA 85 (Spc DV 15) vs L50 Dragonite SpD floor(2*115*50/100)+5 = 120:
 *     floor(22*85*70/120) = floor(130900/120) = 1090 -> 21 -> 23; no STAB;
 *     Ice vs Dragon x2, vs Flying x2 -> 92. */
static const int ROLLS_G2_HP_ICE_92[GEN12_ROLLS] = {
    78, 78, 79, 79, 79, 80, 80, 80, 81, 81, 81, 82, 82, 82, 83, 83, 84, 84, 84, 85,
    85, 85, 86, 86, 86, 87, 87, 88, 88, 88, 89, 89, 89, 90, 90, 90, 91, 91, 92};

/* (7) Gen 2 Hidden Power, DVs Atk 14 / Def 10 / Spe 3 / Spc 9:
 *     type (14&3)*4 + (10&3) = 10 -> Grass; MSBs 1,1,0,1 = 13:
 *     power floor((65 + (9&3)) / 2) + 31 = 33 + 31 = 64.
 *     Snorlax SpA floor(2*(65+9)*50/100)+5 = 79 vs Golem SpD floor(2*80*50/100)+5 = 85:
 *     floor(22*79*64/85) = floor(111232/85) = 1308 -> 26 -> 28; Grass vs Rock x2, Ground x2 -> 112. */
static const int ROLLS_G2_HP_GRASS_112[GEN12_ROLLS] = {
    95, 95, 96, 96, 97, 97, 97, 98, 98, 99, 99, 100, 100, 101, 101, 101, 102, 102, 103, 103,
    104, 104, 104, 105, 105, 106, 106, 107, 107, 108, 108, 108, 109, 109, 110, 110, 111, 111, 112};

/* (7) Gen 2 L50 Arcanine (SpA 100 -> 120) Flamethrower (Fire 95, special, STAB) vs Snorlax SpD 130:
 *     floor(22*120*95/130) = floor(250800/130) = 1929 -> 38.
 *     No item:  38 + 2 = 40 -> STAB 60.
 *     Charcoal: floor(38*1.1) = 41 -> 43 -> STAB floor(64.5) = 64. */
static const int ROLLS_G2_FLAME_60[GEN12_ROLLS] = {
    51, 51, 51, 51, 52, 52, 52, 52, 52, 53, 53, 53, 53, 54, 54, 54, 54, 55, 55, 55,
    55, 56, 56, 56, 56, 56, 57, 57, 57, 57, 58, 58, 58, 58, 59, 59, 59, 59, 60};
static const int ROLLS_G2_FLAME_CHARCOAL_64[GEN12_ROLLS] = {
    54, 54, 54, 55, 55, 55, 55, 56, 56, 56, 56, 57, 57, 57, 57, 58, 58, 58, 58, 59,
    59, 59, 59, 60, 60, 60, 60, 61, 61, 61, 61, 62, 62, 62, 62, 63, 63, 63, 64};

/* Effective-stat expectations (non-crit battle stats). */
static const int TAUROS_EFF_PLUS2[6] = {150, 240, 115, 90, 90, 130};
static const int TAUROS_EFF_ATK_BADGE[6] = {150, 135, 115, 90, 90, 130};
/* Spc badge floor(90*9/8) = 101 on spa and spd; Spe badge floor(130*9/8) = 146. */
static const int TAUROS_EFF_SPC_SPE_BADGE[6] = {150, 120, 115, 101, 101, 146};
static const int SNORLAX_EFF_DEF_BADGE[6] = {235, 130, 95, 85, 85, 50};
/* A status-screen Attack of 200 replaces the computed 120 as the raw stat. */
static const int TAUROS_RAW_ATK_200[6] = {150, 200, 115, 90, 90, 130};
static const int TAUROS_EFF_LIVE_ATK[6] = {150, 200, 115, 90, 90, 130};
/* Paralysis: Spe floor(130/4) = 32; damage is unchanged (Speed is not a damage input). */
static const int TAUROS_EFF_PAR[6] = {150, 120, 115, 90, 90, 32};
static const int TAUROS_RAW_SE65535_ATK[6] = {150, 151, 115, 90, 90, 130};

typedef struct {
    const char* name;
    const char* request;
    int gen;
    const int* rolls;
    const int* attacker_raw;   /* NULL to skip */
    const int* defender_raw;
    const int* attacker_eff;
    const int* defender_eff;
    int move_power;            /* < 0 to skip */
    const char* move_type;     /* NULL to skip */
} gen12_fixture;

static const gen12_fixture FIXTURES[] = {
    /* (1) Stat Exp 0 vs 65535 (+63 regression proof) */
    {"gen1_stat_exp_0_body_slam",
     GEN1_TAUROS_VS_SNORLAX("", "", BODY_SLAM), 1, ROLLS_81,
     TAUROS_RAW, SNORLAX_G1_RAW, TAUROS_RAW, SNORLAX_G1_RAW, 85, "Normal"},
    {"gen1_stat_exp_65535_body_slam",
     GEN1_TAUROS_VS_SNORLAX(",\"statExp\":{\"atk\":65535}", "", BODY_SLAM), 1, ROLLS_102,
     TAUROS_RAW_SE65535_ATK, SNORLAX_G1_RAW, TAUROS_RAW_SE65535_ATK, NULL, 85, "Normal"},
    /* (3) clone() preservation + ignoreMods on crit */
    {"gen1_plus2_atk_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"boosts\":{\"atk\":2}", "", BODY_SLAM), 1, ROLLS_160,
     TAUROS_RAW, NULL, TAUROS_EFF_PLUS2, NULL, -1, NULL},
    {"gen1_plus2_atk_crit_uses_true_raw_stats",
     GEN1_TAUROS_VS_SNORLAX(",\"boosts\":{\"atk\":2}", "", BODY_SLAM_CRIT), 1, ROLLS_153,
     TAUROS_RAW, SNORLAX_G1_RAW, TAUROS_EFF_PLUS2, NULL, -1, NULL},
    /* (4) Gen 1 badge boosts and liveStats */
    {"gen1_atk_badge_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"badges\":{\"atk\":true}", "", BODY_SLAM), 1, ROLLS_91,
     TAUROS_RAW, NULL, TAUROS_EFF_ATK_BADGE, NULL, -1, NULL},
    {"gen1_atk_and_def_badges_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"badges\":{\"atk\":true}", ",\"badges\":{\"def\":true}", BODY_SLAM), 1, ROLLS_82,
     TAUROS_RAW, SNORLAX_G1_RAW, TAUROS_EFF_ATK_BADGE, SNORLAX_EFF_DEF_BADGE, -1, NULL},
    {"gen1_badges_ignored_on_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"badges\":{\"atk\":true}", ",\"badges\":{\"def\":true}", BODY_SLAM_CRIT), 1, ROLLS_153,
     TAUROS_RAW, SNORLAX_G1_RAW, TAUROS_EFF_ATK_BADGE, SNORLAX_EFF_DEF_BADGE, -1, NULL},
    {"gen1_spc_and_spe_badges",
     GEN1_TAUROS_VS_SNORLAX(",\"badges\":{\"spc\":true,\"spe\":true}", "", BODY_SLAM), 1, ROLLS_81,
     TAUROS_RAW, NULL, TAUROS_EFF_SPC_SPE_BADGE, NULL, -1, NULL},
    {"gen1_live_stats_atk_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"liveStats\":{\"atk\":200}", "", BODY_SLAM), 1, ROLLS_135,
     TAUROS_RAW, NULL, TAUROS_EFF_LIVE_ATK, NULL, -1, NULL},
    {"gen1_live_stats_crit_keeps_raw_stats",
     GEN1_TAUROS_VS_SNORLAX(",\"liveStats\":{\"atk\":200}", "", BODY_SLAM_CRIT), 1, ROLLS_153,
     TAUROS_RAW, NULL, TAUROS_EFF_LIVE_ATK, NULL, -1, NULL},
    /* (4) a status-screen stat, unlike a live one, is the base that burn halves: 120 -> 60 */
    {"gen1_raw_stats_atk_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"rawStats\":{\"atk\":200}", "", BODY_SLAM), 1, ROLLS_135,
     TAUROS_RAW_ATK_200, NULL, TAUROS_RAW_ATK_200, NULL, -1, NULL},
    {"gen1_raw_stats_atk_burned",
     GEN1_TAUROS_VS_SNORLAX(",\"rawStats\":{\"atk\":120},\"status\":\"brn\"", "", BODY_SLAM), 1, ROLLS_42,
     TAUROS_RAW, NULL, TAUROS_RAW, NULL, -1, NULL},
    /* (5) burn and paralysis */
    {"gen1_burn_halves_atk_non_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"status\":\"brn\"", "", BODY_SLAM), 1, ROLLS_42,
     TAUROS_RAW, NULL, TAUROS_RAW, NULL, -1, NULL},
    {"gen1_burn_ignored_on_crit",
     GEN1_TAUROS_VS_SNORLAX(",\"status\":\"brn\"", "", BODY_SLAM_CRIT), 1, ROLLS_153,
     TAUROS_RAW, NULL, NULL, NULL, -1, NULL},
    {"gen1_paralysis_quarters_speed",
     GEN1_TAUROS_VS_SNORLAX(",\"status\":\"par\"", "", BODY_SLAM), 1, ROLLS_81,
     TAUROS_RAW, NULL, TAUROS_EFF_PAR, NULL, -1, NULL},
    /* (6) unified vs split Special */
    {"gen1_unified_special_psychic",
     "{\"gen\":1,\"attacker\":{\"species\":\"Alakazam\",\"level\":50}," SNORLAX_DEF("") "\"move\":{\"name\":\"Psychic\"}}",
     1, ROLLS_G1_PSYCHIC_111, ALAKAZAM_G1_RAW, SNORLAX_G1_RAW, NULL, NULL, 90, "Psychic"},
    {"gen2_split_special_psychic",
     "{\"gen\":2,\"attacker\":{\"species\":\"Alakazam\",\"level\":50}," SNORLAX_DEF("") "\"move\":{\"name\":\"Psychic\"}}",
     2, ROLLS_G2_PSYCHIC_73, ALAKAZAM_G2_RAW, SNORLAX_G2_RAW, NULL, NULL, 90, "Psychic"},
    /* (7) Hidden Power and type-boosting item */
    {"gen2_hidden_power_ice_70",
     "{\"gen\":2,\"attacker\":{\"species\":\"Snorlax\",\"level\":50,\"dvs\":{\"atk\":15,\"def\":13,\"spe\":15,\"spc\":15}},"
     "\"defender\":{\"species\":\"Dragonite\",\"level\":50},\"move\":{\"name\":\"Hidden Power\"}}",
     2, ROLLS_G2_HP_ICE_92, NULL, NULL, NULL, NULL, 70, "Ice"},
    {"gen2_hidden_power_grass_64",
     "{\"gen\":2,\"attacker\":{\"species\":\"Snorlax\",\"level\":50,\"dvs\":{\"atk\":14,\"def\":10,\"spe\":3,\"spc\":9}},"
     "\"defender\":{\"species\":\"Golem\",\"level\":50},\"move\":{\"name\":\"Hidden Power\"}}",
     2, ROLLS_G2_HP_GRASS_112, NULL, NULL, NULL, NULL, 64, "Grass"},
    {"gen2_flamethrower_no_item",
     "{\"gen\":2,\"attacker\":{\"species\":\"Arcanine\",\"level\":50}," SNORLAX_DEF("") "\"move\":{\"name\":\"Flamethrower\"}}",
     2, ROLLS_G2_FLAME_60, NULL, NULL, NULL, NULL, 95, "Fire"},
    {"gen2_flamethrower_charcoal",
     "{\"gen\":2,\"attacker\":{\"species\":\"Arcanine\",\"level\":50,\"item\":\"Charcoal\"}," SNORLAX_DEF("")
     "\"move\":{\"name\":\"Flamethrower\"}}",
     2, ROLLS_G2_FLAME_CHARCOAL_64, NULL, NULL, NULL, NULL, 95, "Fire"},
};
#define FIXTURE_COUNT ((int)(sizeof(FIXTURES) / sizeof(FIXTURES[0])))

static void run_fixture(const gen12_fixture* f) {
    g_fixture = f->name;
    char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, f->request);
    check_condition("engine returned a response", out != NULL);
    if (!out) return;
    jl_value* doc = jl_parse(out);
    check_condition("response is valid JSON", doc != NULL);
    if (doc) {
        const jl_value* success = jl_get(doc, "success");
        check_condition("success is true", jl_is_bool(success) && jl_bool(success));
        if (!jl_bool(success)) {
            const char* error = jl_str(jl_get(doc, "error"));
            printf("    error: %s\n", error ? error : "(none)");
        }
        check_json_int("gen", f->gen, jl_get(doc, "gen"));
        check_str("ruleset", f->gen == 1 ? "gen1_rby" : "gen2_gsc", jl_str(jl_get(doc, "ruleset")));
        check_rolls(doc, f->rolls, GEN12_ROLLS);
        if (f->attacker_raw) check_stats(doc, "attackerRawStats", f->attacker_raw);
        if (f->defender_raw) check_stats(doc, "defenderRawStats", f->defender_raw);
        if (f->attacker_eff) check_stats(doc, "attackerEffectiveStats", f->attacker_eff);
        if (f->defender_eff) check_stats(doc, "defenderEffectiveStats", f->defender_eff);
        if (f->move_power >= 0) check_json_int("movePower", f->move_power, jl_get(doc, "movePower"));
        if (f->move_type) check_str("moveType", f->move_type, jl_str(jl_get(doc, "moveType")));
        jl_free(doc);
    }
    free(out);
}

/* (2) Intermediate Stat Exp rounding. At L100 every term point is exactly one stat point:
 * Tauros L100, DVs 15 -> HP 290+t, Atk 235+t, Def 225+t, Spe 255+t, Spc (spa = spd) 175+t,
 * with t = floor(min(255, ceil(sqrt(x))) / 4):
 *   0 -> 0, 1 -> 1 -> 0, 9 -> 3 -> 0, 10 -> ceil(3.16) = 4 -> 1 (a floor-sqrt would give 0),
 *   16 -> 4 -> 1, 17 -> ceil(4.12) = 5 -> 1, 49 -> 7 -> 1, 50 -> ceil(7.07) = 8 -> 2,
 *   10000 -> 100 -> 25, 63001 = 251^2 -> 62, 63002 -> 252 -> 63, 65025 = 255^2 -> 63,
 *   65535 -> 256 capped at 255 -> 63. */
typedef struct {
    const char* name;
    const char* request;
    int raw[6];
} stat_exp_row;

#define STAT_EXP_REQUEST(se) \
    "{\"gen\":1,\"attacker\":{\"species\":\"Tauros\",\"level\":100,\"statExp\":" se "}," \
    SNORLAX_DEF("") BODY_SLAM "}"

static const stat_exp_row STAT_EXP_ROWS[] = {
    {"stat_exp_0_1_9_10_16",
     STAT_EXP_REQUEST("{\"hp\":0,\"atk\":1,\"def\":9,\"spe\":10,\"spc\":16}"),
     {290, 235, 225, 176, 176, 256}},
    {"stat_exp_17_49_50_10000_63001",
     STAT_EXP_REQUEST("{\"hp\":17,\"atk\":49,\"def\":50,\"spe\":10000,\"spc\":63001}"),
     {291, 236, 227, 237, 237, 280}},
    {"stat_exp_63002_65025_65535_0_65535",
     STAT_EXP_REQUEST("{\"hp\":63002,\"atk\":65025,\"def\":65535,\"spe\":0,\"spc\":65535}"),
     {353, 298, 288, 238, 238, 255}},
};
#define STAT_EXP_ROW_COUNT ((int)(sizeof(STAT_EXP_ROWS) / sizeof(STAT_EXP_ROWS[0])))

static void check_stat_exp_rounding(void) {
    for (int i = 0; i < STAT_EXP_ROW_COUNT; i++) {
        g_fixture = STAT_EXP_ROWS[i].name;
        char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, STAT_EXP_ROWS[i].request);
        check_condition("engine returned a response", out != NULL);
        if (!out) continue;
        jl_value* doc = jl_parse(out);
        check_condition("response is valid JSON", doc != NULL);
        if (doc) {
            check_condition("success is true", jl_bool(jl_get(doc, "success")));
            check_stats(doc, "attackerRawStats", STAT_EXP_ROWS[i].raw);
            jl_free(doc);
        }
        free(out);
    }
}

/* (9) Fail-closed validation: every request must produce {"success":false,"error":"..."}. */
static const char* const REJECTED_REQUESTS[] = {
    /* gen 3 is not a Gen 1-2 ruleset */
    "{\"gen\":3," TAUROS("") SNORLAX_DEF("") BODY_SLAM "}",
    /* DV 16 / -1 */
    GEN1_TAUROS_VS_SNORLAX(",\"dvs\":{\"atk\":16}", "", BODY_SLAM),
    GEN1_TAUROS_VS_SNORLAX(",\"dvs\":{\"def\":-1}", "", BODY_SLAM),
    /* Stat Exp 65536 / -1 */
    GEN1_TAUROS_VS_SNORLAX(",\"statExp\":{\"atk\":65536}", "", BODY_SLAM),
    GEN1_TAUROS_VS_SNORLAX(",\"statExp\":{\"hp\":-1}", "", BODY_SLAM),
    /* explicit HP DV that contradicts the derived one (Atk DV 14 -> HP DV 7) */
    GEN1_TAUROS_VS_SNORLAX(",\"dvs\":{\"atk\":14,\"hp\":15}", "", BODY_SLAM),
    /* malformed JSON */
    "{\"gen\":1,",
    "not json",
    /* unknown species / Gen 2 species in Gen 1 / unknown move */
    "{\"gen\":1,\"attacker\":{\"species\":\"NotAMon\",\"level\":50}," SNORLAX_DEF("") BODY_SLAM "}",
    "{\"gen\":1,\"attacker\":{\"species\":\"Chikorita\",\"level\":50}," SNORLAX_DEF("") BODY_SLAM "}",
    GEN1_TAUROS_VS_SNORLAX("", "", "\"move\":{\"name\":\"Not A Move\"}"),
    /* held item in Gen 1, badge boost in Gen 2 */
    GEN1_TAUROS_VS_SNORLAX(",\"item\":\"Charcoal\"", "", BODY_SLAM),
    "{\"gen\":2," TAUROS(",\"badges\":{\"atk\":true}") SNORLAX_DEF("") BODY_SLAM "}",
};
#define REJECTED_COUNT ((int)(sizeof(REJECTED_REQUESTS) / sizeof(REJECTED_REQUESTS[0])))

static void check_fail_closed(void) {
    char field[48];
    for (int i = 0; i < REJECTED_COUNT; i++) {
        g_fixture = "gen12_fail_closed";
        snprintf(field, sizeof(field), "rejected request #%d", i);
        char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, REJECTED_REQUESTS[i]);
        jl_value* doc = out ? jl_parse(out) : NULL;
        const jl_value* success = jl_get(doc, "success");
        const jl_value* error = jl_get(doc, "error");
        check_condition(field, doc != NULL && jl_is_bool(success) && !jl_bool(success)
                                   && jl_is_str(error) && jl_str(error)[0] != '\0');
        jl_free(doc);
        free(out);
    }
}

/* ------------------------------------------------------------------ */
/* (8) Multi-ruleset isolation and thread safety.                      */
/* ------------------------------------------------------------------ */

/* Gen III Machamp (Hardy L50, IV 31, EV 0: Atk 150) Rock Slide vs Snorlax (Def 85) on the DEFAULT
 * ruleset, the same golden as test_js_calc.c's gen3_spread_move_* fixtures:
 *   floor(floor(22*75*150/85)/50) = floor(2911/50) = 58 -> +2 = 60; rolls floor(60*r/100), r = 85..100. */
#define IVS_MAX "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}"
#define EVS_ZERO "\"evs\":{\"hp\":0,\"atk\":0,\"def\":0,\"spa\":0,\"spd\":0,\"spe\":0}"
static const char GEN3_REQUEST[] =
    "{\"gen\":3,"
    "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
    "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
    "\"move\":{\"name\":\"Rock Slide\"}}";
static const int ROLLS_GEN3_ROCK_SLIDE[GEN3_ROLLS] =
    {51, 51, 52, 52, 53, 54, 54, 55, 55, 56, 57, 57, 58, 58, 59, 60};

static const char GEN1_REQUEST[] = GEN1_TAUROS_VS_SNORLAX("", "", BODY_SLAM);

static void check_default_gen3(const char* fixture) {
    g_fixture = fixture;
    char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, GEN3_REQUEST);
    check_condition("DEFAULT returned a response", out != NULL);
    if (!out) return;
    /* The legacy entry point must address the same DEFAULT slot. */
    char* legacy = js_calc_calculate(GEN3_REQUEST);
    check_condition("js_calc_calculate() matches the DEFAULT ruleset", legacy && strcmp(legacy, out) == 0);
    free(legacy);
    jl_value* doc = jl_parse(out);
    check_condition("DEFAULT response is valid JSON", doc != NULL);
    if (doc) {
        check_condition("DEFAULT success", jl_bool(jl_get(doc, "success")));
        check_rolls(doc, ROLLS_GEN3_ROCK_SLIDE, GEN3_ROLLS);
        jl_free(doc);
    }
    free(out);
}

static void check_gen12_gen1(const char* fixture) {
    g_fixture = fixture;
    char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST);
    check_condition("GEN12 returned a response", out != NULL);
    if (!out) return;
    jl_value* doc = jl_parse(out);
    check_condition("GEN12 response is valid JSON", doc != NULL);
    if (doc) {
        check_condition("GEN12 success", jl_bool(jl_get(doc, "success")));
        check_rolls(doc, ROLLS_81, GEN12_ROLLS);
        check_stats(doc, "attackerRawStats", TAUROS_RAW);
        jl_free(doc);
    }
    free(out);
}

#define CROSS_THREAD_CALLS 25
typedef struct {
    const char* request;
    const char* expected;
    int mismatches;
} Gen12ThreadJob;

static void* run_gen12_thread(void* arg) {
    Gen12ThreadJob* job = (Gen12ThreadJob*)arg;
    for (int i = 0; i < CROSS_THREAD_CALLS; i++) {
        char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, job->request);
        if (!out || strcmp(out, job->expected) != 0) job->mismatches++;
        free(out);
    }
    return NULL;
}

static void check_ruleset_api_errors(const char* gen12_bundle) {
    g_fixture = "ruleset_api_error_paths";
    check_condition("init(-1) fails", !js_calc_init_ruleset((JsCalcRuleset)-1, gen12_bundle));
    check_condition("init(COUNT) fails", !js_calc_init_ruleset(JS_CALC_RULESET_COUNT, gen12_bundle));
    check_condition("init(99) fails", !js_calc_init_ruleset((JsCalcRuleset)99, gen12_bundle));
    check_condition("calculate(-1) returns NULL", js_calc_calculate_ruleset((JsCalcRuleset)-1, GEN1_REQUEST) == NULL);
    check_condition("calculate(COUNT) returns NULL",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_COUNT, GEN1_REQUEST) == NULL);
    /* Out-of-range cleanup must be a harmless no-op. */
    js_calc_cleanup_ruleset((JsCalcRuleset)-1);
    js_calc_cleanup_ruleset(JS_CALC_RULESET_COUNT);
    check_condition("init(GEN12, NULL) fails", !js_calc_init_ruleset(JS_CALC_RULESET_GEN12, NULL));
    check_condition("uninitialized GEN12 returns NULL",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST) == NULL);
    check_condition("uninitialized DEFAULT returns NULL",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, GEN3_REQUEST) == NULL);
    check_condition("a bundle that throws fails init", !js_calc_init_ruleset(JS_CALC_RULESET_GEN12, "throw new Error('x');"));
    check_condition("a failed init leaves GEN12 uninitialized",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST) == NULL);
}

static void check_multi_ruleset(const char* default_bundle, const char* gen12_bundle) {
    g_fixture = "multi_ruleset_init";
    check_condition("DEFAULT init", js_calc_init_ruleset(JS_CALC_RULESET_DEFAULT, default_bundle));
    check_condition("GEN12 init", js_calc_init_ruleset(JS_CALC_RULESET_GEN12, gen12_bundle));
    check_condition("GEN12 init is idempotent", js_calc_init_ruleset(JS_CALC_RULESET_GEN12, gen12_bundle));
    check_condition("GEN12 calculate(NULL) returns NULL", js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, NULL) == NULL);

    check_default_gen3("multi_ruleset_default_gen3_while_both_live");
    check_gen12_gen1("multi_ruleset_gen12_gen1_while_both_live");

    /* The contexts are separate: the same Gen 1 request on DEFAULT runs stock @smogon/calc,
     * whose +63 Stat Exp term gives Atk 151 and Snorlax Def floor((2*80+63)*50/100)+5 = 116:
     * floor(22*151*85/116) = 2434 -> 48 -> 50 -> STAB 75, i.e. max 75 instead of GEN12's 81. */
    g_fixture = "multi_ruleset_contexts_are_isolated";
    char* stock = js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, GEN1_REQUEST);
    jl_value* stock_doc = stock ? jl_parse(stock) : NULL;
    check_condition("DEFAULT answers a Gen 1 request", stock_doc != NULL && jl_bool(jl_get(stock_doc, "success")));
    check_json_int("DEFAULT (stock +63) Gen 1 maxDamage", 75, jl_get(stock_doc, "maxDamage"));
    jl_free(stock_doc);
    free(stock);
    char* refused = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN3_REQUEST);
    jl_value* refused_doc = refused ? jl_parse(refused) : NULL;
    check_condition("GEN12 refuses a Gen 3 request",
                    refused_doc != NULL && jl_is_bool(jl_get(refused_doc, "success"))
                        && !jl_bool(jl_get(refused_doc, "success")));
    jl_free(refused_doc);
    free(refused);

    /* Cleaning GEN12 must leave DEFAULT intact. */
    g_fixture = "multi_ruleset_cleanup_gen12_only";
    js_calc_cleanup_ruleset(JS_CALC_RULESET_GEN12);
    check_condition("GEN12 is gone after its cleanup",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST) == NULL);
    check_default_gen3("multi_ruleset_default_survives_gen12_cleanup");

    /* Re-init GEN12, then 2 worker threads against the main-thread baseline (#177). */
    g_fixture = "multi_ruleset_gen12_reinit";
    check_condition("GEN12 re-init", js_calc_init_ruleset(JS_CALC_RULESET_GEN12, gen12_bundle));
    check_gen12_gen1("multi_ruleset_gen12_after_reinit");

    g_fixture = "multi_ruleset_gen12_other_threads";
    char* expected = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST);
    check_condition("main-thread baseline calculates", expected != NULL);
    if (expected) {
        Gen12ThreadJob jobs[2] = {{GEN1_REQUEST, expected, 0}, {GEN1_REQUEST, expected, 0}};
        pthread_t threads[2];
        int started = 0;
        for (; started < 2; started++) {
            if (pthread_create(&threads[started], NULL, run_gen12_thread, &jobs[started]) != 0) break;
        }
        check_condition("worker threads start", started == 2);
        for (int i = 0; i < started; i++) pthread_join(threads[i], NULL);
        check_int("concurrent GEN12 results differing from the baseline", 0,
                  jobs[0].mismatches + jobs[1].mismatches);
        free(expected);
    }

    /* js_calc_cleanup() is DEFAULT-only. */
    g_fixture = "multi_ruleset_legacy_cleanup_default_only";
    js_calc_cleanup();
    check_condition("DEFAULT is gone after js_calc_cleanup()",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, GEN3_REQUEST) == NULL);
    check_gen12_gen1("multi_ruleset_gen12_survives_default_cleanup");
}

int main(void) {
    printf("===================================================\n");
    printf("  DualDex QuickJS Gen 1-2 calculator suite (host)\n");
    printf("===================================================\n");

    char* default_bundle = read_file_to_string(DEFAULT_BUNDLE_PATH);
    char* gen12_bundle = read_file_to_string(GEN12_BUNDLE_PATH);
    if (!default_bundle || !gen12_bundle) {
        printf(ANSI_RED "Failed to read %s / %s - the shipped bundles must be present\n" ANSI_RESET,
               DEFAULT_BUNDLE_PATH, GEN12_BUNDLE_PATH);
        free(default_bundle);
        free(gen12_bundle);
        return 1;
    }

    printf("-- ruleset API error paths --\n");
    check_ruleset_api_errors(gen12_bundle);

    printf("-- multi-ruleset isolation, cleanup and threads --\n");
    check_multi_ruleset(default_bundle, gen12_bundle);

    printf("-- Gen 1-2 cartridge goldens (39 rolls each) --\n");
    for (int i = 0; i < FIXTURE_COUNT; i++) run_fixture(&FIXTURES[i]);

    printf("-- Stat Exp ceil(sqrt) rounding --\n");
    check_stat_exp_rounding();

    printf("-- fail-closed validation --\n");
    check_fail_closed();

    js_calc_cleanup_all();
    g_fixture = "cleanup_all";
    check_condition("GEN12 is gone after cleanup_all",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN12, GEN1_REQUEST) == NULL);
    check_condition("DEFAULT is gone after cleanup_all",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, GEN3_REQUEST) == NULL);

    free(default_bundle);
    free(gen12_bundle);

    printf("---------------------------------------------------\n");
    if (g_failed == 0 && g_passed > 0) {
        printf(ANSI_GREEN "Gen 1-2 calculator suite: %d checks passed" ANSI_RESET "\n", g_passed);
        return 0;
    }
    printf(ANSI_RED "Gen 1-2 calculator suite: %d passed, %d FAILED" ANSI_RESET "\n", g_passed, g_failed);
    return 1;
}
