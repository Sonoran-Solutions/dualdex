/*
 * DualDex native QuickJS damage-calculator suite.
 *
 * Runs the REAL native calculator (native/src/js_calc_engine.c) against the
 * pinned QuickJS submodule (native/quickjs) and the calculator bundle the
 * application actually ships (app/src/main/assets/calc_bundle.js). No device,
 * emulator, ROM, save file, or live battle is involved. Driven by
 * `./ci.sh test` (calc_test()), which fails closed when this binary exits
 * non-zero.
 *
 * Expected-value provenance
 * -------------------------
 * Every golden number below is derived from the documented Generation III
 * mechanics - stat formula, damage formula, then the modifier chain in the
 * order the pinned @smogon/calc 0.11.0 ADV implementation applies it:
 *
 *   A/D stats (IV 31, EV 0 unless stated, nature applied then floored)
 *     -> base damage = floor(floor(floor(2*L/5 + 2) * BP * A / D) / 50)
 *     -> attack-form modifiers routed through the damage value: burn x1/2,
 *        Reflect/Light Screen x1/2 in singles, spread move x1/2 when the field
 *        is not singles
 *     -> +2
 *     -> critical hit x2
 *     -> STAB x1.5
 *     -> type effectiveness applied per defending type, floored each time
 *     -> 16 rolls of floor(damage * r / 100) for r = 85..100, minimum 1
 *
 * The arithmetic for each fixture is written next to it. The expectations were
 * computed independently of this engine and then cross-checked against it; the
 * full 16-roll vector is asserted for every Generation III golden fixture so a
 * rounding change cannot slip through a min/max-only comparison.
 *
 * These tests establish calculator execution and regression coverage. They do
 * NOT establish H&S 2.0.5 calculator compatibility: issue #9 owns the H&S
 * fixtures, which need the hack's own species/move/item data. The single Gen 8
 * fixture at the bottom is generic engine smoke coverage, not H&S coverage.
 *
 * Scope note (issue #29): this suite also pins the field.gameType input
 * contract. The application used to send the lowercase "singles", which
 * @smogon/calc (which compares case-sensitively against "Singles") interpreted
 * as a doubles field, halving every Generation III spread move such as Rock
 * Slide. `gen3_spread_move_lowercase_singles` reproduces the historical
 * application request and now requires the correct singles damage.
 */

#include "js_calc_engine.h"
#include "json_lite.h"

#include <limits.h>
#include <math.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define ANSI_GREEN "\033[0;32m"
#define ANSI_RED   "\033[0;31m"
#define ANSI_RESET "\033[0m"

#define BUNDLE_PATH "app/src/main/assets/calc_bundle.js"
#define UNBOUND_ADDON_PATH "app/src/main/assets/unbound_calc_bundle.js"
#define EXPANSION_TIERB_ADDON_PATH "app/src/main/assets/expansion_tierb_calc_bundle.js"

static int g_checks_passed = 0;
static int g_checks_failed = 0;
static const char* g_fixture = "(suite)";

/* Set only while a checker self-test runs, so the deliberate inner failure is
 * not printed as if a real fixture had failed. */
static int g_quiet_checks = 0;

/* ------------------------------------------------------------------ */
/* Checks: plain conditionals with counters, so nothing can be compiled
 * away (no NDEBUG-dependent assert()) and every failure names the fixture,
 * the field, the expected value, and the actual value.                 */
/* ------------------------------------------------------------------ */

static void check_condition(const char* field, int condition) {
    if (condition) {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: condition not satisfied" ANSI_RESET "\n", g_fixture, field);
    }
}

static void check_int(const char* field, long expected, long actual) {
    if (expected == actual) {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: expected %ld, got %ld" ANSI_RESET "\n",
               g_fixture, field, expected, actual);
    }
}

/* Integers a JSON response may carry through this oracle. Anything outside
 * this range could not have come from the calculator contract, and converting
 * it would be undefined. */
#define NUMBER_LIMIT_MAX 2147483647.0
#define NUMBER_LIMIT_MIN (-2147483648.0)

/* Returns NULL when the value can be compared exactly, otherwise the reason it
 * cannot. Finiteness, integrality, and representable bounds are checked BEFORE
 * any conversion, so a response that is off by a fraction - precisely what a
 * lost flooring or rounding step produces - cannot be truncated into a pass. */
static const char* number_reject_reason(const jl_value* value) {
    if (!value) return "missing";
    if (!jl_is_num(value)) return "not a JSON number";
    double number = jl_num(value);
    if (!isfinite(number)) return "not finite";
    if (number != floor(number)) return "not an integer (a truncated comparison would hide this)";
    if (number < NUMBER_LIMIT_MIN || number > NUMBER_LIMIT_MAX) return "outside the representable range";
    return NULL;
}

/* Mandatory shape validation for any asserted numeric field: the JSON number
 * type, a finite value, exact integrality, and representable bounds. Every
 * successful response must satisfy this for its damage elements, minDamage,
 * maxDamage, and range, whether or not a golden vector exists. Returns 1 when
 * the value is usable. */
static int check_number_shape(const char* field, const jl_value* value) {
    const char* reason = number_reject_reason(value);
    if (!reason) {
        g_checks_passed++;
        return 1;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        if (value && jl_is_num(value)) {
            printf(ANSI_RED "  [FAIL] %s / %s: expected a finite integral number, got %.17g (%s)"
                   ANSI_RESET "\n", g_fixture, field, jl_num(value), reason);
        } else {
            printf(ANSI_RED "  [FAIL] %s / %s: expected a finite integral number, but the value is %s"
                   ANSI_RESET "\n", g_fixture, field, reason);
        }
    }
    return 0;
}

/* The exact numeric assertion: the expected integer is compared against the
 * ORIGINAL parsed value, never against a cast of it. Missing fields and wrong
 * types fail even when the expectation is zero, so jl_num()'s zero fallback can
 * never fake a match. */
static void check_number(const char* field, long expected, const jl_value* value) {
    if (!check_number_shape(field, value)) return;
    double actual = jl_num(value);
    if (actual == (double)expected) {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: expected %ld, got %.17g" ANSI_RESET "\n",
               g_fixture, field, expected, actual);
    }
}

static void check_double(const char* field, double expected, const jl_value* value) {
    if (!value || !jl_is_num(value)) {
        g_checks_failed++;
        if (!g_quiet_checks) {
            printf(ANSI_RED "  [FAIL] %s / %s: expected JSON number %.4f, but value is missing or not a number" ANSI_RESET "\n",
                   g_fixture, field, expected);
        }
        return;
    }
    double actual = jl_num(value);
    if (fabs(actual - expected) < 1e-6) {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: expected %.4f, got %.4f" ANSI_RESET "\n",
               g_fixture, field, expected, actual);
    }
}

static void check_str(const char* field, const char* expected, const char* actual) {
    if (actual && strcmp(expected, actual) == 0) {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: expected \"%s\", got \"%s\"" ANSI_RESET "\n",
               g_fixture, field, expected, actual ? actual : "(null)");
    }
}

/* Missing / non-string / empty values must be reported as such, not as a
 * default-looking comparison failure. */
static void check_string_present(const char* field, const jl_value* value) {
    if (jl_is_str(value) && jl_str(value)[0] != '\0') {
        g_checks_passed++;
        return;
    }
    g_checks_failed++;
    if (!g_quiet_checks) {
        printf(ANSI_RED "  [FAIL] %s / %s: expected a non-empty JSON string" ANSI_RESET "\n",
               g_fixture, field);
    }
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

/* Copies the 16-element damage roll vector; returns the count, or -1 when the
 * response does not carry a 16-element numeric array. Elements are NOT cast to
 * int: each one is asserted through check_number() against the original parsed
 * value, so a fractional or out-of-range element fails instead of being
 * truncated into a pass. */
#define ROLL_COUNT 16
static int response_rolls(const jl_value* doc, double out[ROLL_COUNT]) {
    const jl_value* damage = jl_get(doc, "damage");
    if (!jl_is_arr(damage)) return -1;
    int count = jl_len(damage);
    if (count != ROLL_COUNT) return -1;
    for (int i = 0; i < count; i++) {
        const jl_value* item = jl_at(damage, i);
        if (!jl_is_num(item)) return -1;
        out[i] = jl_num(item);
    }
    return count;
}

/* The damage array of a response, or NULL when it is missing or not an array.
 * Per-element validity is the caller's business (check_number reports it with
 * the offending index). */
static const jl_value* damage_array(const jl_value* doc) {
    const jl_value* damage = jl_get(doc, "damage");
    return jl_is_arr(damage) ? damage : NULL;
}

/* ------------------------------------------------------------------ */
/* Fixture table                                                       */
/* ------------------------------------------------------------------ */

/* Every fixture states its inputs explicitly (generation, level, nature, IVs,
 * EVs, ability, item, move, field) so no expectation depends on a hidden
 * default. @smogon/calc defaults omitted IVs to 31 and EVs to 0; the IV/EV
 * blocks are still spelled out where the numbers matter. */
#define IVS_MAX "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}"
#define EVS_ZERO "\"evs\":{\"hp\":0,\"atk\":0,\"def\":0,\"spa\":0,\"spd\":0,\"spe\":0}"

/* Machamp (Hardy L50, Atk 150 / SpA 85) vs Snorlax (Hardy L50, Def 85 / SpD 130, HP 235).
 *
 *   A(atk) = floor((2*130 + 31 + 0)*50/100) + 5 = 150
 *   A(spa) = floor((2*65  + 31 + 0)*50/100) + 5 = 85
 *   D(def) = floor((2*65  + 31 + 0)*50/100) + 5 = 85
 *   D(spd) = floor((2*110 + 31 + 0)*50/100) + 5 = 130
 *   HP     = floor((2*160 + 31 + 0)*50/100) + 50 + 10 = 235
 */
#define MACHAMP_VS_SNORLAX_HEAD \
    "\"gen\":3," \
    "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "}," \
    "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"

/* Rock Slide: Rock, 75 BP, physical, and a Gen III spread move
 * (target allAdjacentFoes), which is what makes the field format observable.
 *   Singles: floor(22*75*150/85) = 2911 -> floor(2911/50) + 2 = 60; type x1
 *   Doubles: the same move is halved (floor(60/2)... applied to the pre-+2
 *            damage: floor(58/2) = 29 -> +2 = 31) */
#define ROCK_SLIDE_BODY "\"move\":{\"name\":\"Rock Slide\"}"

static const int ROLLS_MACHAMP_ROCK_SLIDE_SINGLES[ROLL_COUNT] =
    {51, 51, 52, 52, 53, 54, 54, 55, 55, 56, 57, 57, 58, 58, 59, 60};
static const int ROLLS_MACHAMP_ROCK_SLIDE_DOUBLES[ROLL_COUNT] =
    {26, 26, 26, 27, 27, 27, 28, 28, 28, 29, 29, 29, 30, 30, 30, 31};

/* Machamp Strength (Normal 80) vs Snorlax: floor(22*80*150/85) = 3105 ->
 * floor(3105/50) + 2 = 64.
 * With Reflect in singles the attack form is halved before +2:
 * floor(62/2) = 31 -> +2 = 33.
 *
 * Doubles Reflect is NOT the same arithmetic as singles, and the difference is
 * an integer operation order, not a different multiplier fraction:
 *
 *     pret/pokefirered src/pokemon.c CalculateBaseDamage (and the identical
 *     text in pret/pokeemerald src/pokemon.c):
 *
 *         if ((sideStatus & SIDE_STATUS_REFLECT) && gCritMultiplier == 1)
 *         {
 *             if ((gBattleTypeFlags & BATTLE_TYPE_DOUBLE)
 *              && CountAliveMonsInBattle(BATTLE_ALIVE_DEF_SIDE) == 2)
 *                 damage = 2 * (damage / 3);
 *             else
 *                 damage /= 2;
 *         }
 *
 * The division by 3 is INTEGER division applied to the pre-roll damage, so the
 * two steps floor separately: 2 * floor(62/3) = 2 * 20 = 40 -> +2 = 42, and the
 * roll vector is 35-42. Writing the same intent as the single expression
 * floor(damage * 2 / 3) yields floor(124/3) = 41 -> +2 = 43 and the vector
 * 36-43, which is ONE POINT HIGHER on fourteen of the sixteen rolls. The shipped
 * @smogon/calc 0.11.0 ADV pipeline applies the screen to the ROLLED value as
 * floor(rolled * 2/3), so for the same fixture it produces
 * {36,36,37,37,38,38,39,39,39,40,40,41,41,42,42,43} - the vector this fixture
 * used to assert as "what the games do".
 *
 * That vector is NOT the cartridge's. Because the vanilla ruleset advertises
 * CalcSupport.VERIFIED, the production gate refuses the whole shape instead of
 * publishing a wrong number under a verified label:
 * CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED, asserted by
 * CalcVanillaGoldenBoundaryTest. The values below therefore pin the shipped
 * library's documented pipeline order - the branch production cannot reach -
 * so a bundle change cannot alter it silently while the gate is in place.
 * The checked-in SRC_EXACT_CARTRIDGE vector is the source-derived expectation
 * this branch would have to reproduce before the gate could be lifted, and
 * check_vanilla_doubles_cartridge_divergence() below asserts the
 * two genuinely differ (i.e. that the gate is still necessary). */
static const int ROLLS_STRENGTH_REFLECT_SINGLES[ROLL_COUNT] =
    {28, 28, 28, 29, 29, 29, 30, 30, 30, 31, 31, 31, 32, 32, 32, 33};
static const int ROLLS_STRENGTH_REFLECT_DOUBLES[ROLL_COUNT] =
    {36, 36, 37, 37, 38, 38, 39, 39, 39, 40, 40, 41, 41, 42, 42, 43};

/* The source-exact cartridge vector for the same fixture - 2 * (damage / 3) = 2 * floor(62/3) = 40,
 * +2 = 42, so rolls 35-42 - is NOT restated here. It lives in
 * tools/calc-goldens/vanilla_gen3_goldens.json under `cartridgeReferences`, derived there by
 * gen3_reference.doubles_cartridge_rolls() (the same independent oracle that derives every golden
 * fixture), and check_vanilla_doubles_cartridge_divergence() below asserts that the shipped
 * engine does not produce it. Keeping one copy keeps the two from drifting apart. */

/* Machamp Crunch (Dark 80) vs Snorlax: Dark is a SPECIAL type in Gen III, so
 * the SpA/SpD pair is used even though Machamp is a physical attacker.
 * floor(22*80*85/130) = 1150 -> floor(1150/50) + 2 = 25. If the engine used
 * Attack here the result would be ~42, so this fixture also pins the
 * generation's type-based physical/special split. */
static const int ROLLS_CRUNCH_SPECIAL[ROLL_COUNT] =
    {21, 21, 21, 22, 22, 22, 22, 23, 23, 23, 23, 24, 24, 24, 24, 25};

/* Machamp Karate Chop (Fighting 50, STAB) vs Snorlax, 2x super effective.
 * base floor(22*50*150/85) = 1941 -> floor(1941/50) + 2 = 40
 * STAB floor(40*1.5) = 60 -> Fighting vs Normal x2 = 120. */
static const int ROLLS_KARATE_CHOP_STAB_2X[ROLL_COUNT] =
    {102, 103, 104, 105, 106, 108, 109, 110, 111, 112, 114, 115, 116, 117, 118, 120};

/* Salamence (Adamant L50, 252 Atk EV, Choice Band) Rock Slide vs
 * Skarmory (Impish L50, 252 HP/Def EV):
 *   A = floor(((2*135 + 31 + 63)*50/100) + 5) = 187, x1.1 nature = 205,
 *       Choice Band floor(205*1.5) = 307
 *   D = floor(((2*140 + 31 + 63)*50/100) + 5) = 192, x1.1 nature = 211
 *   HP = floor((2*65 + 31 + 63)*50/100) + 50 + 10 = 172
 *   base floor(22*75*307/211) = 2400 -> floor(2400/50) + 2 = 50
 *   Rock vs Steel (0.5) x Flying (2) = 1.0 */
static const int ROLLS_CHOICE_BAND_SALAMENCE[ROLL_COUNT] =
    {42, 43, 43, 44, 44, 45, 45, 46, 46, 47, 47, 48, 48, 49, 49, 50};

/* Machamp Flamethrower (Fire 95, special) vs Snorlax, with and without the
 * defender's Thick Fat (halves the attack form for Fire/Ice in Gen III):
 *   without: floor(22*95*85/130) = 1366 -> floor(1366/50) + 2 = 29
 *   with:    A = floor(85/2) = 42 -> floor(22*95*42/130) = 675 -> 13 + 2 = 15 */
static const int ROLLS_FLAMETHROWER_NO_THICK_FAT[ROLL_COUNT] =
    {24, 24, 25, 25, 25, 26, 26, 26, 26, 27, 27, 27, 28, 28, 28, 29};
static const int ROLLS_FLAMETHROWER_THICK_FAT[ROLL_COUNT] =
    {12, 12, 13, 13, 13, 13, 13, 13, 13, 14, 14, 14, 14, 14, 14, 15};

/* Machamp Hydro Pump (Water 120, special) vs Snorlax with Light Screen:
 * floor(22*120*85/130) = 1726 -> floor(1726/50) = 34; Light Screen in singles
 * halves the pre-+2 value: floor(34/2) = 17 -> +2 = 19. */
static const int ROLLS_HYDRO_PUMP_LIGHT_SCREEN[ROLL_COUNT] =
    {16, 16, 16, 16, 16, 17, 17, 17, 17, 17, 18, 18, 18, 18, 18, 19};

/* Machamp Flamethrower (Fire 95, special) vs Snorlax in Rain. Rain halves a
 * Fire attack's damage, on the same pre-+2 value Light Screen halves:
 *   floor(22*95*85/130) = 1366 -> floor(1366/50) = 27; floor(27/2) = 13 -> +2 = 15
 * Deliberately the same vector as the Light Screen fixture above, since both are
 * a x1/2 attack-form modifier in singles - but reached through the weather path,
 * which the engine reads with an EXACT string compare (`weathers.includes(...)`).
 * "rain" and "RAIN" therefore produce the no-weather vector 24-29 instead, which
 * is why CalcCapabilityPolicy canonicalises the spelling before authorising. */
static const int ROLLS_FLAMETHROWER_IN_RAIN[ROLL_COUNT] =
    {12, 12, 13, 13, 13, 13, 13, 13, 13, 14, 14, 14, 14, 14, 14, 15};

/* Critical hits double the attack form AFTER the +2, so the roll vector is
 * exactly twice the non-critical Rock Slide vector:
 *   floor(22*75*150/85) = 2911 -> floor(2911/50) = 58 -> +2 = 60 -> x2 = 120
 * Rock vs Normal is 1.0, so no type step follows. The Generation III multiplier
 * is x2, not the modern x1.5 (which would give 76-90). */
static const int ROLLS_MACHAMP_ROCK_SLIDE_SINGLES_CRIT[ROLL_COUNT] =
    {102, 103, 104, 105, 106, 108, 109, 110, 111, 112, 114, 115, 116, 117, 118, 120};

/* Machamp Rock Slide while burned and holding Guts. Guts cancels the burn's
 * halving and multiplies attack by 1.5 in the same step, and the attack form is
 * floored after both:
 *   A = 150, burn + Guts -> floor(150 * 1.5) = 225
 *   floor(22*75*225/85) = 4367 -> floor(4367/50) = 87 -> +2 = 89
 * (The halving is skipped, not applied and then undone: 150/2 = 75 does not
 * appear anywhere in the result.) */
static const int ROLLS_MACHAMP_ROCK_SLIDE_GUTS_BURN[ROLL_COUNT] =
    {75, 76, 77, 78, 79, 80, 80, 81, 82, 83, 84, 85, 86, 87, 88, 89};

typedef struct {
    const char* name;              /* fixture id, reported on failure */
    const char* request;           /* exact JSON request sent to the engine */
    int expect_success;            /* 1: success must be true, 0: must be false */
    const char* expect_error_contains; /* required substring when expect_success == 0 */
    const char* expect_move_type;
    const char* expect_move_category;
    int expect_move_power;         /* < 0 to skip */
    int expect_defender_hp;        /* < 0 to skip */
    const int* expect_rolls;       /* 16 rolls for exact equality, or NULL to check
                                    * structure and internal consistency only
                                    * (elements, min/max and range are still
                                    * validated; only golden equality is optional) */
    const char* provenance;        /* where the expected numbers come from */
} calc_fixture;

static const calc_fixture FIXTURES[] = {
    /* --- battle-format (field.gameType) contract ------------------- */
    {
        "gen3_spread_move_no_field",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY "}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "no field at all must behave as singles (the bundle's documented default)"
    },
    {
        "gen3_spread_move_empty_field",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "field present without gameType must behave as singles"
    },
    {
        "gen3_spread_move_null_game_type",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":null}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "explicit null means 'not specified' and must behave as singles"
    },
    {
        "gen3_spread_move_empty_game_type",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "explicit empty string means 'not specified' and must behave as singles"
    },
    {
        "gen3_spread_move_lowercase_singles",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"singles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "the lowercase spelling the application historically sent must be normalised to singles"
    },
    {
        "gen3_spread_move_canonical_singles",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "canonical singles: core golden fixture for the spread-move regression"
    },
    {
        "gen3_spread_move_lowercase_doubles",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"doubles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_DOUBLES,
        "lowercase doubles must keep the library's distinct doubles behaviour"
    },
    {
        "gen3_spread_move_canonical_doubles",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Doubles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_DOUBLES,
        "canonical doubles: spread moves are halved (library boundary coverage, "
        "not a claim that DualDex supports live doubles battles)"
    },
    {
        "gen3_spread_move_uppercase_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"SINGLES\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "only 'singles'/'Singles'/'doubles'/'Doubles' are accepted; other casings are rejected"
    },
    {
        "gen3_spread_move_unsupported_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"triples\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "an unsupported format must error instead of being coerced"
    },
    {
        "gen3_spread_move_non_string_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":5}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "a non-string gameType must error instead of being coerced"
    },
    {
        "gen3_spread_move_proto_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"__proto__\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "an inherited Object.prototype name must not pass the format whitelist: before the "
        "own-property-safe lookup it was accepted and silently selected the doubles path (26-31)"
    },
    {
        "gen3_spread_move_constructor_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"constructor\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "inherited property names resolve to functions on a plain object lookup"
    },
    {
        "gen3_spread_move_to_string_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"toString\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "inherited property names resolve to functions on a plain object lookup"
    },
    {
        "gen3_spread_move_has_own_property_rejected",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"hasOwnProperty\"}}",
        0, "gameType", NULL, NULL, -1, -1, NULL,
        "inherited property names resolve to functions on a plain object lookup"
    },

    /* --- Generation III mechanics --------------------------------- */
    {
        "gen3_special_type_split_crunch",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Crunch\"},"
        "\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Dark", "Special", 80, 235, ROLLS_CRUNCH_SPECIAL,
        "Gen III type-based split: Dark is special, so SpA/SpD are used"
    },
    {
        "gen3_stab_and_type_effectiveness",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Karate Chop\"},"
        "\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Fighting", "Physical", 50, 235, ROLLS_KARATE_CHOP_STAB_2X,
        "STAB x1.5 then 2x type effectiveness, floored in that order"
    },
    {
        "gen3_choice_band_item",
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"Salamence\",\"level\":50,\"nature\":\"Adamant\","
        "\"item\":\"Choice Band\",\"evs\":{\"hp\":0,\"atk\":252,\"def\":0,\"spa\":0,\"spd\":0,\"spe\":0},"
        "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}},"
        "\"defender\":{\"species\":\"Skarmory\",\"level\":50,\"nature\":\"Impish\","
        "\"evs\":{\"hp\":252,\"atk\":0,\"def\":252,\"spa\":0,\"spd\":0,\"spe\":0},"
        "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}},"
        ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Rock", "Physical", 75, 172, ROLLS_CHOICE_BAND_SALAMENCE,
        "Choice Band x1.5 attack, Adamant/Impish natures, Rock vs Steel x Flying = 1.0"
    },
    {
        "gen3_ability_thick_fat_fire",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Flamethrower\"},"
        "\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Fire", "Special", 95, 235, ROLLS_FLAMETHROWER_NO_THICK_FAT,
        "defender ability not specified: Snorlax's default (Immunity) leaves Fire unmodified"
    },
    {
        "gen3_ability_thick_fat_halves_fire",
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Thick Fat\","
        IVS_MAX "," EVS_ZERO "},"
        "\"move\":{\"name\":\"Flamethrower\"},\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Fire", "Special", 95, 235, ROLLS_FLAMETHROWER_THICK_FAT,
        "Gen III Thick Fat halves the attack form for Fire/Ice"
    },
    {
        "gen3_reflect_physical_singles",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Strength\"},"
        "\"field\":{\"gameType\":\"Singles\",\"defenderSide\":{\"isReflect\":true}}}",
        1, NULL, "Normal", "Physical", 80, 235, ROLLS_STRENGTH_REFLECT_SINGLES,
        "Gen III singles Reflect halves the physical attack form (x1/2)"
    },
    {
        "gen3_reflect_doubles_pipeline_arithmetic",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Strength\"},"
        "\"field\":{\"gameType\":\"Doubles\",\"defenderSide\":{\"isReflect\":true}}}",
        1, NULL, "Normal", "Physical", 80, 235, ROLLS_STRENGTH_REFLECT_DOUBLES,
        "the shipped @smogon/calc pipeline applies the Doubles screen to the ROLLED value; the "
        "cartridge instead uses 2 * (damage / 3) on the pre-roll value (36-43 here vs 35-42), so "
        "this row pins the pipeline branch that production REFUSES for exact-trusted vanilla "
        "(CalcLimitation.VANILLA_DOUBLES_SCREEN_NOT_MODELLED, asserted by "
        "CalcVanillaGoldenBoundaryTest and by check_vanilla_doubles_cartridge_divergence)"
    },
    {
        "gen3_light_screen_special_singles",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Hydro Pump\"},"
        "\"field\":{\"gameType\":\"Singles\",\"defenderSide\":{\"isLightScreen\":true}}}",
        1, NULL, "Water", "Special", 120, 235, ROLLS_HYDRO_PUMP_LIGHT_SCREEN,
        "Gen III singles Light Screen halves the special attack form (x1/2)"
    },

    /* --- critical hits -------------------------------------------- *
     * The Crit checkbox on the Calc screen is a live production input, and the multiplier is the
     * one damage constant Heart & Soul 2.0.5 deliberately keeps at its Generation III value
     * (B_CRIT_MULTIPLIER == GEN_3 in the pinned upstream source), so a drift to the modern x1.5
     * would silently understate every critical hit in both supported builds. */
    {
        "gen3_crit_doubles_the_attack_form",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Rock Slide\",\"isCrit\":true},"
        "\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES_CRIT,
        "Gen III critical hits double the attack form after +2: 102-120, not the modern 76-90"
    },

    /* --- weather is an exact-match input --------------------------- *
     * The engine reads weather with `weathers.includes(this.weather)`, so a spelling it does not
     * recognise is not an error - it behaves as no weather at all. The canonical spelling is
     * therefore part of the accepted-input contract, not cosmetic, and the capability policy
     * rewrites accepted spelling to these values before authorising a request. */
    {
        "gen3_rain_halves_a_fire_attack",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Flamethrower\"},"
        "\"field\":{\"gameType\":\"Singles\",\"weather\":\"Rain\"}}",
        1, NULL, "Fire", "Special", 95, 235, ROLLS_FLAMETHROWER_IN_RAIN,
        "canonical 'Rain' is applied: a Fire attack is halved to 12-15"
    },
    {
        "gen3_lowercase_rain_is_ignored_by_the_engine",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"Flamethrower\"},"
        "\"field\":{\"gameType\":\"Singles\",\"weather\":\"rain\"}}",
        1, NULL, "Fire", "Special", 95, 235, ROLLS_FLAMETHROWER_NO_THICK_FAT,
        "negative control for the canonicalisation above: 'rain' is silently treated as NO weather "
        "and returns the unmodified 24-29, so a validator that accepted it case-insensitively while "
        "forwarding it verbatim would approve a request the engine reads differently"
    },

    /* --- ability input contract (issue #9) ------------------------ *
     * CalcCapabilityPolicy keeps an ability whitelist because this engine IGNORES an ability it
     * does not model instead of erroring - a silent wrong-number path. Both halves of that are
     * pinned here: a whitelisted ability must change the number, and an ability outside the
     * Generation III pipeline must NOT be doing what the caller assumes it does. */
    {
        "gen3_explicit_guts_boosts_a_statused_attacker",
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Guts\","
        "\"status\":\"brn\"," IVS_MAX "," EVS_ZERO "},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
        ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_GUTS_BURN,
        "an explicitly supplied whitelisted ability reaches the pipeline: Guts cancels the burn halving and adds x1.5"
    },
    {
        "gen3_unmodelled_ability_is_silently_ignored",
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Multiscale\","
        IVS_MAX "," EVS_ZERO "},"
        ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Rock", "Physical", 75, 235, ROLLS_MACHAMP_ROCK_SLIDE_SINGLES,
        "proof of the silent-degradation path the policy gates: a post-Gen-III defender ability "
        "returns the unmodified number with no error, so the boundary must refuse it rather than "
        "let it be reported as verified"
    },

    /* --- generic engine coverage (NOT H&S 2.0.5 coverage) --------- */
    {
        "gen8_generic_engine_smoke",
        "{\"gen\":8,"
        "\"attacker\":{\"species\":\"Sylveon\",\"level\":50,\"nature\":\"Modest\","
        "\"evs\":{\"hp\":0,\"atk\":0,\"def\":0,\"spa\":252,\"spd\":0,\"spe\":0},"
        "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}},"
        "\"defender\":{\"species\":\"Dragonite\",\"level\":50,\"nature\":\"Adamant\"," IVS_MAX "," EVS_ZERO "},"
        "\"move\":{\"name\":\"Moonblast\"},\"field\":{\"gameType\":\"Singles\"}}",
        1, NULL, "Fairy", "Special", 95, 166, NULL,
        "generic modern-generation coverage only; H&S 2.0.5 fixtures belong to issue #9"
    },

    /* --- error paths ---------------------------------------------- */
    {
        "invalid_json_input",
        "{not json",
        0, NULL, NULL, NULL, -1, -1, NULL,
        "malformed request must come back through the error contract"
    },
    {
        "unknown_species",
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"NotAPokemon\",\"level\":50},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
        ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
        0, NULL, NULL, NULL, -1, -1, NULL,
        "an unresolvable species must fail rather than fabricate a result"
    },
    {
        "unknown_move",
        "{" MACHAMP_VS_SNORLAX_HEAD "\"move\":{\"name\":\"NotAMove\"},"
        "\"field\":{\"gameType\":\"Singles\"}}",
        0, NULL, NULL, NULL, -1, -1, NULL,
        "an unresolvable move must fail rather than fabricate a result"
    },
};

#define FIXTURE_COUNT ((int)(sizeof(FIXTURES) / sizeof(FIXTURES[0])))

/* Validates a SUCCESSFUL response against a fixture.
 *
 * This is the only response-validation path: run_fixture() uses it for real
 * engine responses, and the self-tests feed it synthetic responses so that
 * every branch - including the no-golden-vector branch used by the Gen 8 smoke
 * fixture - is exercised negatively as well.
 *
 * Mandatory for every successful response:
 *   - every damage element is a finite integral number within range;
 *   - minDamage and maxDamage are present and valid;
 *   - minDamage == damage[0], maxDamage == damage[last], range == both.
 * Additional when a golden vector exists: exact equality with the golden.
 */
static void validate_success_response(const calc_fixture* fx, const jl_value* doc) {
    if (fx->expect_move_type) check_str("moveType", fx->expect_move_type, jl_str(jl_get(doc, "moveType")));
    if (fx->expect_move_category) check_str("moveCategory", fx->expect_move_category, jl_str(jl_get(doc, "moveCategory")));
    if (fx->expect_move_power >= 0) {
        check_number("movePower", fx->expect_move_power, jl_get(doc, "movePower"));
    }
    if (fx->expect_defender_hp >= 0) {
        check_number("defenderMaxHP", fx->expect_defender_hp, jl_get(doc, "defenderMaxHP"));
    }

    const jl_value* damage = damage_array(doc);
    check_condition("damage is an array", damage != NULL);
    check_int("damage roll count", ROLL_COUNT, damage ? jl_len(damage) : -1);
    if (!damage || jl_len(damage) != ROLL_COUNT) return;

    /* Every element is validated, with or without a golden vector. */
    int elements_usable = 1;
    for (int i = 0; i < ROLL_COUNT; i++) {
        char field[32];
        snprintf(field, sizeof(field), "damage[%d]", i);
        const jl_value* element = jl_at(damage, i);
        if (!check_number_shape(field, element)) {
            elements_usable = 0;
            continue;
        }
        if (fx->expect_rolls) check_number(field, fx->expect_rolls[i], element);
    }

    const double first = elements_usable ? jl_num(jl_at(damage, 0)) : 0.0;
    const double last = elements_usable ? jl_num(jl_at(damage, ROLL_COUNT - 1)) : 0.0;

    if (fx->expect_rolls) {
        check_number("minDamage", fx->expect_rolls[0], jl_get(doc, "minDamage"));
        check_number("maxDamage", fx->expect_rolls[ROLL_COUNT - 1], jl_get(doc, "maxDamage"));
    } else if (elements_usable) {
        /* No golden: min/max must still match the observed, validated bounds. */
        check_number("minDamage", (long)first, jl_get(doc, "minDamage"));
        check_number("maxDamage", (long)last, jl_get(doc, "maxDamage"));
    } else {
        /* The vector itself already failed; still require present, valid
         * min/max rather than letting missing fields pass unnoticed. */
        check_number_shape("minDamage", jl_get(doc, "minDamage"));
        check_number_shape("maxDamage", jl_get(doc, "maxDamage"));
    }

    const jl_value* range = jl_get(doc, "range");
    check_condition("range is a 2-element array", jl_is_arr(range) && jl_len(range) == 2);
    if (jl_is_arr(range) && jl_len(range) == 2) {
        const jl_value* low = jl_at(range, 0);
        const jl_value* high = jl_at(range, 1);
        if (elements_usable) {
            check_number("range[0] vs damage[0]", (long)first, low);
            check_number("range[1] vs damage[last]", (long)last, high);
        } else {
            check_number_shape("range[0]", low);
            check_number_shape("range[1]", high);
        }
    }
}

static void run_fixture(const calc_fixture* fx) {
    g_fixture = fx->name;

    char* raw = js_calc_calculate(fx->request);
    if (!raw) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] %s: engine returned NULL (no response at all)" ANSI_RESET "\n", fx->name);
        return;
    }

    jl_value* doc = jl_parse(raw);
    if (!doc) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] %s: response is not valid JSON: %.160s" ANSI_RESET "\n", fx->name, raw);
        free(raw);
        return;
    }

    const jl_value* success = jl_get(doc, "success");
    if (!jl_is_bool(success)) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] %s / success: missing or non-boolean" ANSI_RESET "\n", fx->name);
        jl_free(doc);
        free(raw);
        return;
    }

    check_int("success", fx->expect_success, jl_bool(success) ? 1 : 0);

    if (!fx->expect_success) {
        const jl_value* error = jl_get(doc, "error");
        check_string_present("error", error);
        if (fx->expect_error_contains && jl_is_str(error)) {
            check_condition("error mentions the rejected field",
                            strstr(jl_str(error), fx->expect_error_contains) != NULL);
        }
        jl_free(doc);
        free(raw);
        return;
    }

    validate_success_response(fx, doc);

    jl_free(doc);
    free(raw);
}

/* Equivalent singles inputs must not merely be mutually consistent: each must
 * equal the independently derived singles damage vector. */
static void check_singles_equivalence(void) {
    static const char* labels[] = {
        "no field",
        "empty field",
        "gameType null",
        "gameType empty",
        "gameType \"singles\"",
        "gameType \"Singles\"",
    };
    static const char* requests[] = {
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY "}",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{}}",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":null}}",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"\"}}",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"singles\"}}",
        "{" MACHAMP_VS_SNORLAX_HEAD ROCK_SLIDE_BODY ",\"field\":{\"gameType\":\"Singles\"}}",
    };
    double reference[ROLL_COUNT];
    int have_reference = 0;

    for (int i = 0; i < (int)(sizeof(requests) / sizeof(requests[0])); i++) {
        g_fixture = labels[i];
        char* raw = js_calc_calculate(requests[i]);
        jl_value* doc = raw ? jl_parse(raw) : NULL;
        const jl_value* damage = doc ? damage_array(doc) : NULL;
        if (!doc || !jl_is_bool(jl_get(doc, "success")) || !jl_bool(jl_get(doc, "success")) ||
            !damage || jl_len(damage) != ROLL_COUNT) {
            g_checks_failed++;
            if (!g_quiet_checks) {
                printf(ANSI_RED "  [FAIL] singles equivalence / %s: no usable damage vector" ANSI_RESET "\n", labels[i]);
            }
            jl_free(doc);
            free(raw);
            continue;
        }
        for (int r = 0; r < ROLL_COUNT; r++) {
            check_number("equivalence roll vs independent expectation",
                         ROLLS_MACHAMP_ROCK_SLIDE_SINGLES[r], jl_at(damage, r));
        }
        /* Cross-input identity only compares values that passed the oracle. */
        double rolls[ROLL_COUNT];
        int validated = response_rolls(doc, rolls) == ROLL_COUNT;
        for (int r = 0; validated && r < ROLL_COUNT; r++) {
            if (number_reject_reason(jl_at(damage, r)) != NULL) validated = 0;
        }
        check_condition("damage vector is comparable", validated);
        if (!validated) {
            jl_free(doc);
            free(raw);
            continue;
        }
        if (!have_reference) {
            memcpy(reference, rolls, sizeof(reference));
            have_reference = 1;
        } else {
            check_condition("damage vector identical to the other singles inputs",
                            memcmp(reference, rolls, sizeof(reference)) == 0);
        }
        jl_free(doc);
        free(raw);
    }
}

/* ------------------------------------------------------------------ */
/* Vanilla Gen III golden matrix (FireRed + Emerald)                    */
/*                                                                     */
/* The committed fixture file is the single source of truth shared by   */
/* the independent oracle (tools/calc-goldens/gen3_reference.py), the   */
/* production-boundary test (CalcVanillaGoldenBoundaryTest.kt) and this */
/* harness. Each fixture carries the EXACT request the production       */
/* boundary serialises, so executing it here checks the shipped engine  */
/* against the same matrix the boundary and the oracle use.             */
/* ------------------------------------------------------------------ */
#define VANILLA_GOLDEN_PATH "tools/calc-goldens/vanilla_gen3_goldens.json"

static void run_vanilla_golden_matrix(void) {
    g_fixture = "vanilla_gen3_golden_matrix";
    char* text = read_file_to_string(VANILLA_GOLDEN_PATH);
    if (!text) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] vanilla golden matrix: cannot read %s (run from the repo root)"
               ANSI_RESET "\n", VANILLA_GOLDEN_PATH);
        return;
    }
    jl_value* doc = jl_parse(text);
    free(text);
    if (!doc) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] vanilla golden matrix: fixture file is not valid JSON" ANSI_RESET "\n");
        return;
    }
    const jl_value* fixtures = jl_get(doc, "fixtures");
    if (!jl_is_arr(fixtures) || jl_len(fixtures) == 0) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] vanilla golden matrix: missing 'fixtures' array" ANSI_RESET "\n");
        jl_free(doc);
        return;
    }
    g_checks_passed++;

    int fixture_count = jl_len(fixtures);
    for (int i = 0; i < fixture_count; i++) {
        const jl_value* fx = jl_at(fixtures, i);
        const char* id = jl_str(jl_get(fx, "id"));
        g_fixture = id ? id : "(unnamed fixture)";

        const jl_value* request = jl_get(fx, "request");
        const jl_value* expected = jl_get(fx, "expected");
        const jl_value* expected_damage = expected ? jl_get(expected, "damage") : NULL;
        if (!jl_is_str(request) || !jl_is_arr(expected_damage) ||
            jl_len(expected_damage) != ROLL_COUNT ||
            !jl_is_str(jl_get(expected, "moveType")) ||
            !jl_is_str(jl_get(expected, "moveCategory")) ||
            !jl_is_num(jl_get(expected, "movePower")) ||
            !jl_is_num(jl_get(expected, "minDamage")) ||
            !jl_is_num(jl_get(expected, "maxDamage"))) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: malformed fixture (request/expected fields)" ANSI_RESET "\n", g_fixture);
            continue;
        }

        char* raw = js_calc_calculate(jl_str(request));
        jl_value* resp = raw ? jl_parse(raw) : NULL;
        if (!resp) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: engine returned no/invalid JSON" ANSI_RESET "\n", g_fixture);
            free(raw);
            continue;
        }
        const jl_value* success = jl_get(resp, "success");
        if (!jl_is_bool(success) || !jl_bool(success)) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: engine refused a golden request: %s" ANSI_RESET "\n",
                   g_fixture,
                   jl_is_str(jl_get(resp, "error")) ? jl_str(jl_get(resp, "error")) : "(no error)");
            jl_free(resp);
            free(raw);
            continue;
        }

        check_str("moveType", jl_str(jl_get(expected, "moveType")), jl_str(jl_get(resp, "moveType")));
        check_str("moveCategory", jl_str(jl_get(expected, "moveCategory")),
                  jl_str(jl_get(resp, "moveCategory")));
        check_number("movePower", (long)jl_num(jl_get(expected, "movePower")), jl_get(resp, "movePower"));

        const jl_value* damage = damage_array(resp);
        if (!damage || jl_len(damage) != ROLL_COUNT) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: response has no 16-roll vector" ANSI_RESET "\n", g_fixture);
            jl_free(resp);
            free(raw);
            continue;
        }
        for (int r = 0; r < ROLL_COUNT; r++) {
            char field[32];
            snprintf(field, sizeof(field), "damage[%d]", r);
            check_number(field, (long)jl_num(jl_at(expected_damage, r)), jl_at(damage, r));
        }
        check_number("minDamage", (long)jl_num(jl_get(expected, "minDamage")), jl_get(resp, "minDamage"));
        check_number("maxDamage", (long)jl_num(jl_get(expected, "maxDamage")), jl_get(resp, "maxDamage"));

        if (!g_quiet_checks) printf("  [PASS] %s\n", g_fixture);
        jl_free(resp);
        free(raw);
    }
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Doubles format branches: cartridge arithmetic vs the shipped engine  */
/*                                                                     */
/* `gen3_reflect_doubles_pipeline_arithmetic` above pins what the        */
/* @smogon/calc 0.11.0 ADV pipeline computes for a Doubles Reflect, and   */
/* the pipeline also reduces every Doubles spread move. NEITHER is the    */
/* cartridge's number. The pinned engines apply the screen with INTEGER  */
/* division on the pre-roll value                                        */
/*                                                                     */
/*     damage = 2 * (damage / 3);      (both defending battlers alive)   */
/*     damage /= 2;                    (otherwise)                       */
/*                                                                     */
/* so `2 * floor(62/3) = 40` and the post-+2 value is 42, while the      */
/* pipeline's `floor(rolled * 2/3)` reaches 43. They halve a spread move  */
/* only while both opposing battlers are present, so Rock Slide against   */
/* one remaining foe is NOT reduced (58 -> +2 = 60, not 29 -> +2 = 31).   */
/* The production gates refuse both shapes                                */
/* (VANILLA_DOUBLES_SCREEN_NOT_MODELLED and                               */
/* VANILLA_DOUBLES_SPREAD_NOT_MODELLED), so no user can receive a         */
/* pipeline number under a Verified label.                                */
/*                                                                     */
/* This check reads the same fixture file the oracle and the Kotlin      */
/* boundary test read, and asserts BOTH halves of that statement: the    */
/* engine really is off the cartridge vector in every state where the     */
/* pipeline and the cartridge disagree (three of the four committed       */
/* states - the both-defenders spread state agrees, which is why the gate */
/* rests on the other three), and the committed vectors really differ     */
/* from each other. If a future bundle ever reproduces the cartridge      */
/* arithmetic, this fails and the gate (not this test) is what changes.   */
/* ------------------------------------------------------------------ */
static void check_vanilla_doubles_cartridge_divergence(void) {
    g_fixture = "vanilla_doubles_cartridge_divergence";
    char* text = read_file_to_string(VANILLA_GOLDEN_PATH);
    if (!text) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] cartridge references: cannot read %s" ANSI_RESET "\n",
               VANILLA_GOLDEN_PATH);
        return;
    }
    jl_value* doc = jl_parse(text);
    free(text);
    const jl_value* refs = doc ? jl_get(doc, "cartridgeReferences") : NULL;
    if (!jl_is_arr(refs) || jl_len(refs) < 2) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] cartridge references: missing 'cartridgeReferences' array"
               ANSI_RESET "\n");
        jl_free(doc);
        return;
    }
    g_checks_passed++;

    int engine_vector_seen = 0;
    int distinct_vectors = 0;
    double first_vector[ROLL_COUNT];
    int have_first = 0;

    for (int i = 0; i < jl_len(refs); i++) {
        const jl_value* ref = jl_at(refs, i);
        const char* id = jl_str(jl_get(ref, "id"));
        const jl_value* request = jl_get(ref, "request");
        const jl_value* expected = jl_get(ref, "expected");
        const jl_value* expected_damage = expected ? jl_get(expected, "damage") : NULL;
        const char* refused_by = jl_str(jl_get(ref, "refusedBy"));
        g_fixture = id ? id : "(unnamed cartridge reference)";

        if (!jl_is_str(request) || !jl_is_arr(expected_damage) ||
            jl_len(expected_damage) != ROLL_COUNT) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: malformed cartridge reference" ANSI_RESET "\n", g_fixture);
            continue;
        }
        if (!refused_by ||
            (strstr(refused_by, "VANILLA_DOUBLES_SCREEN_NOT_MODELLED") == NULL &&
             strstr(refused_by, "VANILLA_DOUBLES_SPREAD_NOT_MODELLED") == NULL)) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: cartridge reference must name a limitation that refuses "
                   "it (got %s)" ANSI_RESET "\n", g_fixture, refused_by ? refused_by : "(none)");
        }
        check_condition("cartridge reference names the cartridge operation order",
                        jl_is_str(jl_get(ref, "screenOperation")));

        /* The engine must still accept the request (it is the engine's own pipeline path) and
         * must NOT produce the cartridge vector. */
        char* raw = js_calc_calculate(jl_str(request));
        jl_value* resp = raw ? jl_parse(raw) : NULL;
        const jl_value* success = resp ? jl_get(resp, "success") : NULL;
        if (!jl_is_bool(success) || !jl_bool(success)) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: engine refused the request outright" ANSI_RESET "\n",
                   g_fixture);
            jl_free(resp);
            free(raw);
            continue;
        }
        const jl_value* damage = damage_array(resp);
        if (!damage || jl_len(damage) != ROLL_COUNT) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: engine response has no 16-roll vector" ANSI_RESET "\n",
                   g_fixture);
            jl_free(resp);
            free(raw);
            continue;
        }

        double cartridge[ROLL_COUNT];
        int matches_cartridge = 1;
        for (int r = 0; r < ROLL_COUNT; r++) {
            cartridge[r] = jl_num(jl_at(expected_damage, r));
            if ((long)jl_num(jl_at(damage, r)) != (long)cartridge[r]) {
                matches_cartridge = 0;
            }
        }

        if (have_first) {
            int same = 1;
            for (int r = 0; r < ROLL_COUNT; r++) {
                if ((long)cartridge[r] != (long)first_vector[r]) same = 0;
            }
            if (!same) distinct_vectors++;
        } else {
            for (int r = 0; r < ROLL_COUNT; r++) first_vector[r] = cartridge[r];
            have_first = 1;
        }

        /* With BOTH defending battlers present the cartridge and the pipeline agree on the spread
         * branch: both halve the pre-roll value, so that state cannot be the reason the gate
         * exists. Every state where only one defending battler is present must diverge, on both
         * branches: the pipeline still reduces (spread) or still applies a screen, while the
         * cartridge does not. Scoring the two states against the wrong expectation would have
         * hidden exactly the divergence the gate is for. */
        const jl_value* both = jl_get(ref, "bothDefendersPresent");
        const int both_present = jl_is_bool(both) && jl_bool(both);
        const jl_value* is_spread = jl_get(ref, "isSpread");
        const int spread_reference = jl_is_bool(is_spread) && jl_bool(is_spread);

        if (both_present && spread_reference) {
            if (!matches_cartridge) {
                g_checks_failed++;
                printf(ANSI_RED "  [FAIL] %s: with both defenders present the cartridge and the "
                       "pipeline both halve a spread move, so the engine must match here"
                       ANSI_RESET "\n", g_fixture);
            }
        } else if (matches_cartridge) {
            g_checks_failed++;
            printf(ANSI_RED "  [FAIL] %s: the shipped engine now matches the cartridge vector; the "
                   "production gate for this Doubles branch must be reviewed" ANSI_RESET "\n",
                   g_fixture);
        } else {
            engine_vector_seen++;
        }

        if (!g_quiet_checks) {
            printf("  [PASS] %s (engine %s the cartridge vector)\n", g_fixture,
                   matches_cartridge ? "matches" : "differs from");
        }
        jl_free(resp);
        free(raw);
    }

    g_fixture = "vanilla_doubles_cartridge_divergence";
    /* The references whose target-presence state the pipeline gets wrong: both single-defender
     * screen states and the single-defender spread state. The both-defenders spread state is
     * deliberately excluded - there the pipeline happens to agree, which is why the gate rests on
     * the other three. Each committed pair must also differ from each other, which is what makes
     * the missing operand observable. */
    check_condition("every cartridge state the pipeline gets wrong diverges from the shipped engine",
                    engine_vector_seen >= 3);
    check_condition("the target-presence operand changes each committed cartridge branch",
                    distinct_vectors >= 2);
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Gen III spread-move table vs the shipped engine                      */
/*                                                                     */
/* `CalcCapabilityPolicy` refuses a vanilla Doubles request whenever the */
/* move is one the shipped pipeline reduces, using the table in         */
/* `Gen3DoublesSpreadMoves` (derived from the pinned decompilation).     */
/* That table is only safe while it covers EVERY move the pipeline       */
/* actually reduces: a name it omits would be published as VERIFIED      */
/* with a reduction the cartridge does not apply to a lone opponent.     */
/*                                                                     */
/* This check closes that gap against the engine itself rather than      */
/* against another copy of the same list. For every Generation III move  */
/* in the committed `gen3_move_targets.json` it recovers the pre-roll    */
/* damage from a Singles and a Doubles calculation and requires:         */
/*                                                                     */
/*   * engine-halved  ==  (target class MOVE_TARGET_BOTH && power > 0)   */
/*                                                                     */
/* i.e. the engine reduces exactly the moves the pinned source says hit  */
/* both opposing battlers for damage, and nothing else. The pre-roll     */
/* recovery is what makes this exact: the pipeline halves the pre-roll   */
/* value, so `doublesBase == singlesBase / 2` identifies the branch      */
/* independently of how the rolls and the `+2` compose.                  */
/* ------------------------------------------------------------------ */
#define GEN3_MOVE_TARGETS_PATH "tools/calc-goldens/gen3_move_targets.json"
#define SPREAD_PROBE_MAX_MOVES 512

/* Recover the pre-roll damage `base` such that every roll equals
 * floor(base * r / 100) for r = 85..100. Returns 0 when no such base exists. */
static int recover_pre_roll_roll(const long* rolls, long* out_base) {
    for (long base = 1; base <= 8000; base++) {
        int matches = 1;
        for (int r = 0; r < ROLL_COUNT; r++) {
            long expected = (long)((double)base * (85 + r) / 100.0);
            if (expected < 1) expected = 1;
            if (rolls[r] != expected) {
                matches = 0;
                break;
            }
        }
        if (matches) {
            *out_base = base;
            return 1;
        }
    }
    return 0;
}

/* One Singles and one Doubles calculation for `move`; returns 0 when either
 * side does not produce a 16-roll damage vector (status moves and immunities). */
static int probe_move_rolls(const char* move, long singles[ROLL_COUNT], long doubles[ROLL_COUNT]) {
    static const char* HEAD =
        "{\"gen\":3,"
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\","
        "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31},"
        "\"evs\":{\"hp\":0,\"atk\":0,\"def\":0,\"spa\":0,\"spd\":0,\"spe\":0}},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\","
        "\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31},"
        "\"evs\":{\"hp\":0,\"atk\":0,\"def\":0,\"spa\":0,\"spd\":0,\"spe\":0}},";
    const char* game_types[2] = {"Singles", "Doubles"};
    long* out[2] = {singles, doubles};

    for (int side = 0; side < 2; side++) {
        char request[2048];
        snprintf(request, sizeof(request), "%s\"move\":{\"name\":\"%s\"},\"field\":{\"gameType\":\"%s\"}}",
                 HEAD, move, game_types[side]);
        char* raw = js_calc_calculate(request);
        jl_value* doc = raw ? jl_parse(raw) : NULL;
        const jl_value* success = doc ? jl_get(doc, "success") : NULL;
        int ok = 0;
        if (jl_is_bool(success) && jl_bool(success)) {
            const jl_value* damage = damage_array(doc);
            if (damage && jl_len(damage) == ROLL_COUNT) {
                for (int r = 0; r < ROLL_COUNT; r++) out[side][r] = (long)jl_num(jl_at(damage, r));
                ok = 1;
            }
        }
        jl_free(doc);
        free(raw);
        if (!ok) return 0;
    }
    return 1;
}

static void check_gen3_spread_move_table_matches_engine(void) {
    g_fixture = "gen3_spread_move_table_matches_engine";

    char* text = read_file_to_string(GEN3_MOVE_TARGETS_PATH);
    if (!text) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] spread table: cannot read %s (run from the repo root)"
               ANSI_RESET "\n", GEN3_MOVE_TARGETS_PATH);
        return;
    }
    jl_value* doc = jl_parse(text);
    free(text);
    const jl_value* moves = doc ? jl_get(doc, "moves") : NULL;
    if (!jl_is_arr(moves) || jl_len(moves) == 0) {
        g_checks_failed++;
        printf(ANSI_RED "  [FAIL] spread table: missing 'moves' array" ANSI_RESET "\n");
        jl_free(doc);
        return;
    }
    g_checks_passed++;

    int examined = 0;
    int engine_halved = 0;
    int source_halved = 0;
    int mismatches = 0;
    /* Accounting so the probe can prove it looked at the whole list rather than a subset that
     * happened to agree: every entry lands in exactly one of these buckets. */
    int zero_power = 0;
    int no_roll_vector = 0;
    char first_mismatch[256];
    first_mismatch[0] = '\0';

    const int count = jl_len(moves);
    for (int i = 0; i < count; i++) {
        const jl_value* entry = jl_at(moves, i);
        const char* name = jl_str(jl_get(entry, "name"));
        const char* target = jl_str(jl_get(entry, "target"));
        const jl_value* power_value = jl_get(entry, "power");
        if (!name || !target || !jl_is_num(power_value)) continue;
        if ((long)jl_num(power_value) <= 0) {
            zero_power++; /* status/zero-power moves deal no damage and never take the branch */
            continue;
        }

        long singles[ROLL_COUNT];
        long doubles[ROLL_COUNT];
        if (!probe_move_rolls(name, singles, doubles)) {
            no_roll_vector++; /* multi-hit and fixed-damage moves do not emit 16 rolls */
            continue;
        }

        long singles_base = 0;
        long doubles_base = 0;
        if (!recover_pre_roll_roll(singles, &singles_base) ||
            !recover_pre_roll_roll(doubles, &doubles_base)) {
            mismatches++;
            if (!first_mismatch[0]) {
                snprintf(first_mismatch, sizeof(first_mismatch),
                         "%s: could not recover a pre-roll damage value (singles %ld-%ld, doubles %ld-%ld)",
                         name, singles[0], singles[15], doubles[0], doubles[15]);
            }
            continue;
        }

        examined++;
        /* The pipeline halves the pre-roll damage and adds the `+2` afterwards, so a reduced
         * Doubles pre-roll value is `floor(singlesBase / 2) + 1`: exactly one more than the naive
         * halving whenever that halving has to round down. */
        const int reduced = (doubles_base < singles_base) &&
                            (doubles_base >= singles_base / 2) &&
                            (doubles_base <= singles_base / 2 + 1);
        const int expected = strcmp(target, "MOVE_TARGET_BOTH") == 0;
        if (expected) source_halved++;
        if (reduced) engine_halved++;

        if (reduced != expected) {
            mismatches++;
            if (!first_mismatch[0]) {
                snprintf(first_mismatch, sizeof(first_mismatch),
                         "%s (%s): engine %s reduce, pinned source says %s",
                         name, target, reduced ? "DOES" : "does NOT",
                         expected ? "it should" : "it should not");
            }
        }
    }

    g_fixture = "gen3_spread_move_table_matches_engine";
    check_condition("the probe examined every move that emits a single-hit roll vector",
                    examined + zero_power + no_roll_vector == count);
    check_condition("the probe examined a plausible share of the move list", examined >= 170);
    check_condition("the engine reduces a non-trivial number of moves in Doubles", engine_halved >= 10);
    check_condition("the engine reduces exactly the pinned MOVE_TARGET_BOTH damaging moves",
                    mismatches == 0 && engine_halved == source_halved);
    if (mismatches != 0) {
        printf(ANSI_RED "  [FAIL] spread table: %d move(s) disagree with the engine; first: %s"
               ANSI_RESET "\n", mismatches, first_mismatch);
    } else if (!g_quiet_checks) {
        printf("  [PASS] %d moves probed (%d zero-power, %d without a 16-roll vector): engine "
               "reduces %d, pinned source marks %d, no disagreement\n",
               examined, zero_power, no_roll_vector, engine_halved, source_halved);
    }
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Checker and parser self-tests                                       */
/*                                                                     */
/* The assertion helpers and the test-only JSON reader are part of the  */
/* fail-closed contract, so they are tested alongside the engine. Each  */
/* "rejected" case below MUST make its checker fail; if a future change */
/* reintroduces truncation, a zero fallback, or lenient parsing, these  */
/* cases fail ./ci.sh test instead of quietly weakening every golden.   */
/* They are opposed by "accepted" cases so a checker that rejected      */
/* everything could not pass this section either.                       */
/* ------------------------------------------------------------------ */

/* Runs a real scalar check against a synthetic response and returns 1 only
 * when it failed exactly once and passed nothing. Counters are restored so the
 * self-tests do not distort the suite totals. */
static int checker_rejects_scalar(const char* json, const char* key, long expected) {
    const int failed_before = g_checks_failed;
    const int passed_before = g_checks_passed;
    jl_value* doc = jl_parse(json);
    g_quiet_checks = 1;
    check_number(key, expected, doc ? jl_get(doc, key) : NULL);
    g_quiet_checks = 0;
    const int rejected = (g_checks_failed > failed_before) && (g_checks_passed == passed_before);
    g_checks_failed = failed_before;
    g_checks_passed = passed_before;
    jl_free(doc);
    return rejected;
}

static int checker_accepts_scalar(const char* json, const char* key, long expected) {
    const int failed_before = g_checks_failed;
    const int passed_before = g_checks_passed;
    jl_value* doc = jl_parse(json);
    g_quiet_checks = 1;
    check_number(key, expected, doc ? jl_get(doc, key) : NULL);
    g_quiet_checks = 0;
    const int accepted = (g_checks_failed == failed_before) && (g_checks_passed > passed_before);
    g_checks_failed = failed_before;
    g_checks_passed = passed_before;
    jl_free(doc);
    return accepted;
}

/* Same, for one element of an array field. */
static int checker_rejects_element(const char* json, const char* key, int index, long expected) {
    const int failed_before = g_checks_failed;
    const int passed_before = g_checks_passed;
    jl_value* doc = jl_parse(json);
    const jl_value* array = doc ? jl_get(doc, key) : NULL;
    g_quiet_checks = 1;
    check_number(key, expected, (array && jl_is_arr(array)) ? jl_at(array, index) : NULL);
    g_quiet_checks = 0;
    const int rejected = (g_checks_failed > failed_before) && (g_checks_passed == passed_before);
    g_checks_failed = failed_before;
    g_checks_passed = passed_before;
    jl_free(doc);
    return rejected;
}

/* The reviewer's reproduction: every numeric field off by +0.9. The previous
 * oracle cast these to int/long first and accepted all of them. */
#define FRACTIONAL_RESPONSE \
    "{\"success\":true," \
    "\"damage\":[51.9,51.9,52.9,52.9,53.9,54.9,54.9,55.9,55.9,56.9,57.9,57.9,58.9,58.9,59.9,60.9]," \
    "\"minDamage\":51.9,\"maxDamage\":60.9,\"range\":[51.9,60.9]," \
    "\"movePower\":75.9,\"defenderMaxHP\":235.9}"

static void check_oracle_self_tests(void) {
    g_fixture = "oracle_self_test";

    /* Fractional values must be rejected everywhere they are asserted. */
    check_condition("fractional first damage roll is rejected",
                    checker_rejects_element(FRACTIONAL_RESPONSE, "damage", 0, 51));
    check_condition("fractional last damage roll is rejected",
                    checker_rejects_element(FRACTIONAL_RESPONSE, "damage", 15, 60));
    check_condition("fractional range lower bound is rejected",
                    checker_rejects_element(FRACTIONAL_RESPONSE, "range", 0, 51));
    check_condition("fractional range upper bound is rejected",
                    checker_rejects_element(FRACTIONAL_RESPONSE, "range", 1, 60));
    check_condition("fractional minDamage is rejected",
                    checker_rejects_scalar(FRACTIONAL_RESPONSE, "minDamage", 51));
    check_condition("fractional maxDamage is rejected",
                    checker_rejects_scalar(FRACTIONAL_RESPONSE, "maxDamage", 60));
    check_condition("fractional movePower is rejected",
                    checker_rejects_scalar(FRACTIONAL_RESPONSE, "movePower", 75));
    check_condition("fractional defenderMaxHP is rejected",
                    checker_rejects_scalar(FRACTIONAL_RESPONSE, "defenderMaxHP", 235));

    /* A fractional element inside an otherwise integral vector. */
    check_condition("fractional element in an integral roll vector is rejected",
                    checker_rejects_element(
                        "{\"damage\":[51,51,52,52,53,54,54,55,55,56,57,57,58,58,59,60.9]}",
                        "damage", 15, 60));

    /* Missing fields must fail even against a zero expectation: jl_num()'s
     * zero fallback must never fake a match. */
    check_condition("missing field is rejected even when zero is expected",
                    checker_rejects_scalar("{}", "minDamage", 0));
    check_condition("missing array element is rejected",
                    checker_rejects_element("{\"damage\":[51,51]}", "damage", 5, 53));

    /* Wrong types. */
    check_condition("string where a number is expected is rejected",
                    checker_rejects_scalar("{\"minDamage\":\"51\"}", "minDamage", 51));
    check_condition("boolean where a number is expected is rejected",
                    checker_rejects_scalar("{\"minDamage\":true}", "minDamage", 1));
    check_condition("null where a number is expected is rejected",
                    checker_rejects_scalar("{\"minDamage\":null}", "minDamage", 0));
    check_condition("array where a number is expected is rejected",
                    checker_rejects_scalar("{\"minDamage\":[51]}", "minDamage", 51));
    check_condition("object where a number is expected is rejected",
                    checker_rejects_scalar("{\"minDamage\":{\"value\":51}}", "minDamage", 51));
    check_condition("non-numeric array element is rejected",
                    checker_rejects_element("{\"damage\":[\"51\",51]}", "damage", 0, 51));

    /* Out-of-range values that could not come from the engine contract. */
    check_condition("value above the representable range is rejected",
                    checker_rejects_scalar("{\"minDamage\":2147483648}", "minDamage", 2147483647));
    check_condition("value below the representable range is rejected",
                    checker_rejects_scalar("{\"minDamage\":-2147483649}", "minDamage", -2147483648));

    /* Positive controls: a checker that rejected everything would fail here. */
    check_condition("exact integral value is accepted",
                    checker_accepts_scalar("{\"minDamage\":51}", "minDamage", 51));
    check_condition("exact zero is accepted when zero is expected",
                    checker_accepts_scalar("{\"minDamage\":0}", "minDamage", 0));
    check_condition("negative integral value is accepted",
                    checker_accepts_scalar("{\"minDamage\":-1}", "minDamage", -1));
    check_condition("integral value equal to the range limit is accepted",
                    checker_accepts_scalar("{\"minDamage\":2147483647}", "minDamage", 2147483647));

    /* Wrong-length roll vectors must not satisfy the full-vector assertion. */
    jl_value* short_vector = jl_parse("{\"damage\":[51,51,52,52,53,54,54,55,55,56,57,57,58,58,59]}");
    check_condition("a 15-element damage vector is rejected",
                    short_vector && jl_len(damage_array(short_vector)) != ROLL_COUNT);
    jl_free(short_vector);
    jl_value* string_vector = jl_parse("{\"damage\":\"51\"}");
    check_condition("a non-array damage field is rejected", damage_array(string_vector) == NULL);
    jl_free(string_vector);
}

/* ------------------------------------------------------------------ */
/* Smoke-path (no golden vector) response validation                   */
/*                                                                     */
/* gen8_generic_engine_smoke carries no golden damage vector, so its    */
/* branch of validate_success_response() must still validate every      */
/* damage element, minDamage, maxDamage, and range. These self-tests    */
/* drive that exact function with synthetic responses, so the branch is */
/* covered negatively as well as the helper.                           */
/* ------------------------------------------------------------------ */

/* Mirrors the smoke fixture's metadata: no golden vector, and expectations
 * that match SYNTHETIC_SMOKE_OK. The request string is unused by
 * validate_success_response. */
static const calc_fixture SMOKE_PROBE_FIXTURE = {
    "smoke_path_self_test",
    "{}",
    1, NULL, "Fairy", "Special", 95, 166, NULL,
    "synthetic metadata for the no-golden-vector validation path"
};

/* Deliberately arbitrary values: inputs for the checker, not Gen 8 goldens.
 * min/max/range are internally consistent with the vector. */
#define SYNTHETIC_SMOKE_VECTOR \
    "10,11,12,13,14,15,16,17,18,19,20,21,22,23,24,25"
#define SYNTHETIC_SMOKE_OK \
    "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "]," \
    "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25]," \
    "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95," \
    "\"defenderMaxHP\":166}"

/* Runs the real validation path (no golden vector) and reports whether it
 * rejected the response. */
static int smoke_response_rejected(const char* json) {
    jl_value* doc = jl_parse(json);
    if (!doc) return 1; /* malformed input cannot pass validation either */
    const int failed_before = g_checks_failed;
    const int passed_before = g_checks_passed;
    g_quiet_checks = 1;
    validate_success_response(&SMOKE_PROBE_FIXTURE, doc);
    g_quiet_checks = 0;
    const int rejected = (g_checks_failed > failed_before);
    g_checks_failed = failed_before;
    g_checks_passed = passed_before;
    jl_free(doc);
    return rejected;
}

static int smoke_response_accepted(const char* json) {
    jl_value* doc = jl_parse(json);
    if (!doc) return 0;
    const int failed_before = g_checks_failed;
    const int passed_before = g_checks_passed;
    g_quiet_checks = 1;
    validate_success_response(&SMOKE_PROBE_FIXTURE, doc);
    g_quiet_checks = 0;
    const int clean = (g_checks_failed == failed_before) && (g_checks_passed > passed_before);
    g_checks_failed = failed_before;
    g_checks_passed = passed_before;
    jl_free(doc);
    return clean;
}

static void check_smoke_path_self_tests(void) {
    g_fixture = "smoke_path_self_test";

    /* Positive control: an internally consistent response must pass. */
    check_condition("internally consistent response is accepted",
                    smoke_response_accepted(SYNTHETIC_SMOKE_OK));

    /* minDamage / maxDamage are mandatory and must match the observed bounds. */
    check_condition("wrong minDamage/maxDamage is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":999,\"maxDamage\":1000,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("missing minDamage/maxDamage is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"range\":[10,25],\"moveType\":\"Fairy\",\"moveCategory\":\"Special\","
                        "\"movePower\":95,\"defenderMaxHP\":166}"));
    check_condition("string minDamage/maxDamage is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":\"oops\",\"maxDamage\":\"oops\",\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("null minDamage/maxDamage is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":null,\"maxDamage\":null,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));

    /* Interior damage elements are validated even without a golden vector. */
    check_condition("string interior damage element is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[10,11,12,13,14,\"oops\",16,17,18,19,20,21,22,23,24,25],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("fractional interior damage element is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[10,11,12,13,14,15.9,16,17,18,19,20,21,22,23,24,25],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("missing interior damage element is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[10,11,12,13,14],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("damage vector that is not an array is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":\"10-25\",\"minDamage\":10,\"maxDamage\":25,"
                        "\"range\":[10,25],\"moveType\":\"Fairy\",\"moveCategory\":\"Special\","
                        "\"movePower\":95,\"defenderMaxHP\":166}"));

    /* range is mandatory and must agree with the validated vector. */
    check_condition("range inconsistent with the damage vector is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,99],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
    check_condition("missing range is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":10,\"maxDamage\":25,"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));

    /* The scalar metadata of the smoke branch stays validated as well. */
    check_condition("wrong movePower is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25],"
                        "\"moveType\":\"Fairy\",\"moveCategory\":\"Special\",\"movePower\":75,"
                        "\"defenderMaxHP\":166}"));
    check_condition("wrong moveType is rejected",
                    smoke_response_rejected(
                        "{\"success\":true,\"damage\":[" SYNTHETIC_SMOKE_VECTOR "],"
                        "\"minDamage\":10,\"maxDamage\":25,\"range\":[10,25],"
                        "\"moveType\":\"Normal\",\"moveCategory\":\"Special\",\"movePower\":95,"
                        "\"defenderMaxHP\":166}"));
}

static void check_parser_self_tests(void) {
    g_fixture = "parser_self_test";

    /* Invalid JSON number spellings the previous lenient parser accepted. */
    check_condition("leading zero is rejected", jl_parse("{\"minDamage\":051}") == NULL);
    check_condition("trailing decimal point is rejected", jl_parse("{\"minDamage\":51.}") == NULL);
    check_condition("bare fraction is rejected", jl_parse("{\"minDamage\":-.1}") == NULL);
    check_condition("leading plus is rejected", jl_parse("{\"minDamage\":+5}") == NULL);
    check_condition("exponent without digits is rejected", jl_parse("{\"minDamage\":1e}") == NULL);
    check_condition("lone minus is rejected", jl_parse("{\"minDamage\":-}") == NULL);
    check_condition("non-finite number is rejected", jl_parse("{\"minDamage\":1e999}") == NULL);
    check_condition("not-a-number literal is rejected", jl_parse("{\"minDamage\":NaN}") == NULL);

    /* Embedded NULs must not alias a shorter value or key. */
    check_condition("NUL inside a string value is rejected",
                    jl_parse("{\"moveType\":\"Rock\\u0000not-Rock\"}") == NULL);
    check_condition("NUL inside an object key is rejected",
                    jl_parse("{\"success\\u0000not-success\":true}") == NULL);

    /* Structural nonsense stays rejected. */
    check_condition("trailing comma is rejected", jl_parse("{\"a\":1,}") == NULL);
    check_condition("missing colon is rejected", jl_parse("{\"a\" 1}") == NULL);
    check_condition("unterminated array is rejected", jl_parse("[1,2") == NULL);
    check_condition("trailing garbage is rejected", jl_parse("{\"a\":1}garbage") == NULL);

    /* Positive controls for the supported subset. */
    jl_value* doc = jl_parse(
        "{\"a\":0,\"b\":-0.5,\"c\":1e3,\"d\":1.5e-3,\"e\":-2147483648,"
        "\"f\":\"Rock\",\"g\":[1,2,3],\"h\":{\"i\":true},\"j\":null,\"k\":\"caf\\u00e9\"}");
    check_condition("valid document is accepted", doc != NULL);
    if (doc) {
        check_number("integer zero", 0, jl_get(doc, "a"));
        check_condition("fractional value parses", jl_is_num(jl_get(doc, "b")) &&
                        jl_num(jl_get(doc, "b")) == -0.5);
        check_number("exponent form", 1000, jl_get(doc, "c"));
        check_condition("negative exponent form parses", jl_is_num(jl_get(doc, "d")) &&
                        jl_num(jl_get(doc, "d")) == 0.0015);
        check_number("minimum representable integer", -2147483648L, jl_get(doc, "e"));
        check_str("string value", "Rock", jl_str(jl_get(doc, "f")));
        check_int("array length", 3, jl_len(jl_get(doc, "g")));
        check_condition("nested boolean", jl_is_bool(jl_get(jl_get(doc, "h"), "i")) &&
                        jl_bool(jl_get(jl_get(doc, "h"), "i")) == 1);
        check_condition("escape decodes to UTF-8", jl_is_str(jl_get(doc, "k")) &&
                        strcmp(jl_str(jl_get(doc, "k")), "caf\xc3\xa9") == 0);
    }
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Engine lifecycle and API error paths                                */
/* ------------------------------------------------------------------ */

static void check_api_error_paths(void) {
    g_fixture = "api_calculate_before_init";
    char* out = js_calc_calculate("{\"gen\":3}");
    check_condition("returns NULL before js_calc_init", out == NULL);
    free(out);

    g_fixture = "api_init_null_bundle";
    check_condition("js_calc_init(NULL) returns false", js_calc_init(NULL) == false);

    g_fixture = "api_init_invalid_bundle";
    check_condition("js_calc_init(broken bundle) returns false",
                    js_calc_init("this is not valid javascript {{{") == false);

    g_fixture = "api_calculate_after_failed_init";
    out = js_calc_calculate("{\"gen\":3}");
    check_condition("engine is not left half-initialised by a failed bundle load", out == NULL);
    free(out);

    g_fixture = "api_calculate_null_input";
    check_condition("js_calc_calculate(NULL) returns NULL", js_calc_calculate(NULL) == NULL);
}

/* The app calls the engine through JNI from several threads (#177). Before the
 * engine serialised calls and re-anchored the stack limit, a calculation on any
 * thread but the initialising one failed with "Maximum call stack size exceeded",
 * and concurrent calls corrupted the shared runtime's heap. */
#define CROSS_THREAD_CALLS 25
typedef struct { const char* request; const char* expected; int mismatches; } CalcThreadJob;

static void* run_calc_thread(void* arg) {
    CalcThreadJob* job = arg;
    for (int i = 0; i < CROSS_THREAD_CALLS; i++) {
        char* out = js_calc_calculate(job->request);
        if (!out || strcmp(out, job->expected) != 0) job->mismatches++;
        free(out);
    }
    return NULL;
}

static void check_calls_from_other_threads(const char* request) {
    g_fixture = "api_calculate_from_other_threads";
    char* expected = js_calc_calculate(request);
    check_condition("initialising-thread baseline calculates", expected != NULL);
    if (!expected) return;
    CalcThreadJob jobs[2] = {{request, expected, 0}, {request, expected, 0}};
    pthread_t threads[2];
    int started = 0;
    for (; started < 2; started++) {
        if (pthread_create(&threads[started], NULL, run_calc_thread, &jobs[started]) != 0) break;
    }
    check_condition("worker threads start", started == 2);
    for (int i = 0; i < started; i++) pthread_join(threads[i], NULL);
    check_int("concurrent other-thread results differing from the baseline", 0,
              jobs[0].mismatches + jobs[1].mismatches);
    free(expected);
}

static int load_bundle(void) {
    char* bundle_js = read_file_to_string(BUNDLE_PATH);
    if (!bundle_js) {
        printf(ANSI_RED "Failed to read %s - the shipped calculator bundle must be present\n" ANSI_RESET,
               BUNDLE_PATH);
        return 1;
    }
    char* addon_js = read_file_to_string(UNBOUND_ADDON_PATH);
    if (!addon_js) {
        printf(ANSI_RED "Failed to read %s - the shipped Unbound addon bundle must be present\n" ANSI_RESET,
               UNBOUND_ADDON_PATH);
        free(bundle_js);
        return 1;
    }
    char* expansion_addon_js = read_file_to_string(EXPANSION_TIERB_ADDON_PATH);
    if (!expansion_addon_js) {
        printf(ANSI_RED "Failed to read %s - the shipped Expansion Tier-B addon bundle must be present\n" ANSI_RESET,
               EXPANSION_TIERB_ADDON_PATH);
        free(bundle_js);
        free(addon_js);
        return 1;
    }
    size_t base_len = strlen(bundle_js);
    size_t addon_len = strlen(addon_js);
    size_t expansion_len = strlen(expansion_addon_js);
    char* combined = (char*)malloc(base_len + addon_len + expansion_len + 5);
    if (!combined) {
        free(bundle_js);
        free(addon_js);
        free(expansion_addon_js);
        return 1;
    }
    memcpy(combined, bundle_js, base_len);
    combined[base_len] = '\n';
    combined[base_len + 1] = ';';
    memcpy(combined + base_len + 2, addon_js, addon_len);
    combined[base_len + 2 + addon_len] = '\n';
    combined[base_len + 3 + addon_len] = ';';
    memcpy(combined + base_len + 4 + addon_len, expansion_addon_js, expansion_len + 1);
    free(bundle_js);
    free(addon_js);
    free(expansion_addon_js);
    printf("Initializing QuickJS with %s + %s + %s (%zu bytes)...\n",
           BUNDLE_PATH, UNBOUND_ADDON_PATH, EXPANSION_TIERB_ADDON_PATH,
           base_len + addon_len + expansion_len + 4);
    bool ok = js_calc_init(combined);
    free(combined);
    if (!ok) {
        printf(ANSI_RED "js_calc_init failed: the shipped bundle did not evaluate\n" ANSI_RESET);
        return 1;
    }
    printf(ANSI_GREEN "  bundle evaluated by the pinned QuickJS runtime\n" ANSI_RESET);
    return 0;
}

static void check_gap_b_data_overrides(void) {
    g_fixture = "gap_b_species_base_stat_override";
    {
        /*
         * Test A: Species base-stat override is consumed.
         *
         * Attacker: Arbok L50 Hardy (IV 31, EV 0).
         * Defender: Swampert L50 Hardy (IV 31, EV 0; HP 175, Def 110).
         * Move: Sludge Bomb (Poison, 90 BP, physical in Gen 3; Ground resists -> x0.5).
         *
         * Vanilla Gen 3 Arbok base Atk: 85 -> Atk stat 105.
         *   Damage: [24, 24, 25, 25, 25, 26, 26, 26, 26, 27, 27, 27, 28, 28, 28, 29]
         *
         * H&S 2.0.5 Arbok base Atk: 95 (authoritative H&S increase) -> Atk stat 115.
         *   Damage: [27, 27, 27, 28, 28, 28, 29, 29, 29, 30, 30, 30, 31, 31, 31, 32]
         *
         * The override must strictly increase damage in accordance with the supplied base stat.
         */
        const char* req_vanilla =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Sludge Bomb\"}}";

        const char* req_override =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO ","
            "\"overrides\":{\"baseStats\":{\"hp\":60,\"atk\":95,\"def\":69,\"spa\":65,\"spd\":79,\"spe\":80}}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Sludge Bomb\"}}";

        char* out_vanilla = js_calc_calculate(req_vanilla);
        char* out_override = js_calc_calculate(req_override);

        check_condition("vanilla Arbok calculation succeeds", out_vanilla != NULL);
        check_condition("overridden Arbok calculation succeeds", out_override != NULL);

        if (out_vanilla && out_override) {
            jl_value* doc_v = jl_parse(out_vanilla);
            jl_value* doc_o = jl_parse(out_override);

            check_condition("vanilla response is valid JSON", doc_v != NULL);
            check_condition("overridden response is valid JSON", doc_o != NULL);

            if (doc_v && doc_o) {
                check_number("vanilla minDamage", 24, jl_get(doc_v, "minDamage"));
                check_number("vanilla maxDamage", 29, jl_get(doc_v, "maxDamage"));

                check_number("overridden minDamage", 27, jl_get(doc_o, "minDamage"));
                check_number("overridden maxDamage", 32, jl_get(doc_o, "maxDamage"));

                check_condition("overridden base stat strictly increases min damage",
                                jl_num(jl_get(doc_o, "minDamage")) > jl_num(jl_get(doc_v, "minDamage")));
                check_condition("overridden base stat strictly increases max damage",
                                jl_num(jl_get(doc_o, "maxDamage")) > jl_num(jl_get(doc_v, "maxDamage")));
            }
            jl_free(doc_v);
            jl_free(doc_o);
        }
        free(out_vanilla);
        free(out_override);
    }

    g_fixture = "gap_b_species_type_override";
    {
        /*
         * Test B: Species type override is consumed.
         * Charizard default typing: Fire / Flying.
         * Override typing: Fire / Dragon.
         * Assert returned attackerTypes array contains ["Fire", "Dragon"].
         */
        const char* req =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50,"
            "\"overrides\":{\"types\":[\"Fire\",\"Dragon\"]}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        char* out = js_calc_calculate(req);
        check_condition("type override calculation succeeds", out != NULL);
        if (out) {
            jl_value* doc = jl_parse(out);
            check_condition("type override response is valid JSON", doc != NULL);
            if (doc) {
                check_condition("response success is true", jl_bool(jl_get(doc, "success")) == 1);
                const jl_value* types = jl_get(doc, "attackerTypes");
                check_condition("attackerTypes is an array", jl_is_arr(types));
                if (jl_is_arr(types)) {
                    check_int("attackerTypes length", 2, jl_len(types));
                    check_str("attackerTypes[0]", "Fire", jl_str(jl_at(types, 0)));
                    check_str("attackerTypes[1]", "Dragon", jl_str(jl_at(types, 1)));
                }
            }
            jl_free(doc);
        }
        free(out);
    }

    g_fixture = "gap_b_move_base_power_override";
    {
        /*
         * Test C: Move base-power override is consumed.
         * Tackle: Gen 3 library power = 35. H&S 2.0.5 authoritative power = 40.
         * Attacker: Snorlax L50. Defender: Swampert L50.
         *
         * Vanilla (35 BP): damage [25..30], movePower = 35.
         * Overridden (40 BP): damage [28..33], movePower = 40.
         */
        const char* req_vanilla =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\"}}";

        const char* req_override =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"basePower\":40}}}";

        char* out_vanilla = js_calc_calculate(req_vanilla);
        char* out_override = js_calc_calculate(req_override);

        check_condition("vanilla Tackle calculation succeeds", out_vanilla != NULL);
        check_condition("overridden Tackle calculation succeeds", out_override != NULL);

        if (out_vanilla && out_override) {
            jl_value* doc_v = jl_parse(out_vanilla);
            jl_value* doc_o = jl_parse(out_override);

            if (doc_v && doc_o) {
                check_number("vanilla movePower", 35, jl_get(doc_v, "movePower"));
                check_number("vanilla minDamage", 25, jl_get(doc_v, "minDamage"));
                check_number("vanilla maxDamage", 30, jl_get(doc_v, "maxDamage"));

                check_number("overridden movePower", 40, jl_get(doc_o, "movePower"));
                check_number("overridden minDamage", 28, jl_get(doc_o, "minDamage"));
                check_number("overridden maxDamage", 33, jl_get(doc_o, "maxDamage"));

                check_condition("overridden base power strictly increases damage",
                                jl_num(jl_get(doc_o, "minDamage")) > jl_num(jl_get(doc_v, "minDamage")));
            }
            jl_free(doc_v);
            jl_free(doc_o);
        }
        free(out_vanilla);
        free(out_override);
    }

    g_fixture = "gap_b_move_type_override";
    {
        /*
         * Test D: Move type override is consumed.
         * Tackle overridden to type Fighting (super-effective vs Normal Snorlax).
         */
        const char* req =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Swampert\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"type\":\"Fighting\",\"basePower\":40}}}";

        char* out = js_calc_calculate(req);
        check_condition("move type override calculation succeeds", out != NULL);
        if (out) {
            jl_value* doc = jl_parse(out);
            if (doc) {
                check_str("moveType is Fighting", "Fighting", jl_str(jl_get(doc, "moveType")));
                check_number("minDamage reflects super-effective hit", 47, jl_get(doc, "minDamage"));
                check_number("maxDamage reflects super-effective hit", 56, jl_get(doc, "maxDamage"));
            }
            jl_free(doc);
        }
        free(out);
    }

    g_fixture = "gap_b_move_category_behavior";
    {
        /*
         * Test E: Move category behavior is pinned honestly at Gen 3.
         * In Gen 3, Ghost is naturally Physical.
         * Attacker: Alakazam (Modest, 135 SpA, 50 Atk).
         * Defender: Swampert (Def 110, SpD 110).
         *
         * 1. Without category override: Shadow Ball defaults to Physical (20..24 dmg).
         * 2. With category override "Special": Shadow Ball uses SpA (43..51 dmg).
         */
        const char* req_default =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Alakazam\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\"}}";

        const char* req_special =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Alakazam\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\",\"overrides\":{\"category\":\"Special\"}}}";

        char* out_default = js_calc_calculate(req_default);
        char* out_special = js_calc_calculate(req_special);

        check_condition("default Shadow Ball calculation succeeds", out_default != NULL);
        check_condition("Special Shadow Ball calculation succeeds", out_special != NULL);

        if (out_default && out_special) {
            jl_value* doc_def = jl_parse(out_default);
            jl_value* doc_spc = jl_parse(out_special);

            if (doc_def && doc_spc) {
                check_str("default category is Physical", "Physical", jl_str(jl_get(doc_def, "moveCategory")));
                check_number("default minDamage (Physical)", 20, jl_get(doc_def, "minDamage"));
                check_number("default maxDamage (Physical)", 24, jl_get(doc_def, "maxDamage"));

                check_str("overridden category is Special", "Special", jl_str(jl_get(doc_spc, "moveCategory")));
                check_number("overridden minDamage (Special)", 43, jl_get(doc_spc, "minDamage"));
                check_number("overridden maxDamage (Special)", 51, jl_get(doc_spc, "maxDamage"));
            }
            jl_free(doc_def);
            jl_free(doc_spc);
        }
        free(out_default);
        free(out_special);
    }

    g_fixture = "gap_b_request_isolation";
    {
        /*
         * Negative isolation control:
         * 1. Execute request with overrides.
         * 2. Execute equivalent request without overrides.
         * 3. Second result must use normal library data again (no table leakage or mutation).
         */
        const char* req_with_override =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"basePower\":99}}}";

        const char* req_without_override =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\"}}";

        char* out1 = js_calc_calculate(req_with_override);
        char* out2 = js_calc_calculate(req_without_override);

        check_condition("first request succeeds", out1 != NULL);
        check_condition("second request succeeds", out2 != NULL);

        if (out1 && out2) {
            jl_value* doc1 = jl_parse(out1);
            jl_value* doc2 = jl_parse(out2);

            if (doc1 && doc2) {
                check_number("first request has overridden BP 99", 99, jl_get(doc1, "movePower"));
                check_number("second request returns to library default BP 35", 35, jl_get(doc2, "movePower"));
                check_number("second request returns to library default minDamage 25", 25, jl_get(doc2, "minDamage"));
            }
            jl_free(doc1);
            jl_free(doc2);
        }
        free(out1);
        free(out2);
    }

    g_fixture = "gap_b_malformed_overrides";
    {
        /* Missing required base stat */
        const char* req_missing_stat =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50,"
            "\"overrides\":{\"baseStats\":{\"hp\":60,\"atk\":95}}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Sludge Bomb\"}}";
        char* out_ms = js_calc_calculate(req_missing_stat);
        check_condition("missing base stat returns response", out_ms != NULL);
        if (out_ms) {
            jl_value* doc = jl_parse(out_ms);
            if (doc) {
                check_condition("missing base stat is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("missing base stat error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_ms);

        /* Negative base power */
        const char* req_neg_bp =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Sludge Bomb\",\"overrides\":{\"basePower\":-10}}}";
        char* out_nbp = js_calc_calculate(req_neg_bp);
        check_condition("negative base power returns response", out_nbp != NULL);
        if (out_nbp) {
            jl_value* doc = jl_parse(out_nbp);
            if (doc) {
                check_condition("negative base power is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("negative base power error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_nbp);

        /* Unknown type name */
        const char* req_unk_type =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50,"
            "\"overrides\":{\"types\":[\"NotAType\"]}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Sludge Bomb\"}}";
        char* out_ut = js_calc_calculate(req_unk_type);
        check_condition("unknown type returns response", out_ut != NULL);
        if (out_ut) {
            jl_value* doc = jl_parse(out_ut);
            if (doc) {
                check_condition("unknown type is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("unknown type error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_ut);

        /* Unsupported category encoding */
        const char* req_bad_cat =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Sludge Bomb\",\"overrides\":{\"category\":\"PHYSICAL\"}}}";
        char* out_bc = js_calc_calculate(req_bad_cat);
        check_condition("unsupported category returns response", out_bc != NULL);
        if (out_bc) {
            jl_value* doc = jl_parse(out_bc);
            if (doc) {
                check_condition("unsupported category is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("unsupported category error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_bc);

        /* The explicit ateBoost authority must be boolean, never a truthy caller value. */
        const char* req_bad_ate_boost =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"ateBoost\":\"true\"}}}";
        char* out_bad_ate_boost = js_calc_calculate(req_bad_ate_boost);
        check_condition("malformed ateBoost returns response", out_bad_ate_boost != NULL);
        if (out_bad_ate_boost) {
            jl_value* doc = jl_parse(out_bad_ate_boost);
            if (doc) {
                check_condition("malformed ateBoost is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("malformed ateBoost error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_bad_ate_boost);

        /* Extra unknown field in override */
        const char* req_extra_field =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Arbok\",\"level\":50,"
            "\"overrides\":{\"unknownKey\":123}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Sludge Bomb\"}}";
        char* out_ef = js_calc_calculate(req_extra_field);
        check_condition("extra unknown field returns response", out_ef != NULL);
        if (out_ef) {
            jl_value* doc = jl_parse(out_ef);
            if (doc) {
                check_condition("extra unknown field is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("extra unknown field error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_ef);
    }
}

static void check_gap_c1_type_system(void) {
    printf("-- Gap C1: H&S exact type system, Fairy toggle, request isolation --\n");

    /*
     * Test A: Ghost -> Steel effectiveness.
     * Gen 3 vanilla: Ghost -> Steel is resisted (0.5x).
     * H&S 2.0.5: Ghost -> Steel is neutral (1.0x).
     * Attacker: Gengar (level 50, SpA 150), Move: Shadow Ball (overrides: category: Special).
     * Defender: Registeel (level 50, SpD 170).
     * Vanilla ADV: 20..24 dmg (eff 0.5).
     * H&S 2.0.5:  42..49 dmg (eff 1.0, exact UQ4.12 roll-first pipeline).
     */
    g_fixture = "gap_c1_ghost_steel_matchup";
    {
        const char* req_adv =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Gengar\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\",\"overrides\":{\"category\":\"Special\"}}}";

        const char* req_hns =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Gengar\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\",\"overrides\":{\"category\":\"Special\"}}}";

        char* out_adv = js_calc_calculate(req_adv);
        char* out_hns = js_calc_calculate(req_hns);

        check_condition("ADV Ghost->Steel succeeds", out_adv != NULL);
        check_condition("H&S Ghost->Steel succeeds", out_hns != NULL);

        if (out_adv && out_hns) {
            jl_value* doc_adv = jl_parse(out_adv);
            jl_value* doc_hns = jl_parse(out_hns);

            if (doc_adv && doc_hns) {
                check_double("ADV effectiveness is 0.5", 0.5, jl_get(doc_adv, "effectiveness"));
                check_number("ADV minDamage is 20", 20, jl_get(doc_adv, "minDamage"));
                check_number("ADV maxDamage is 24", 24, jl_get(doc_adv, "maxDamage"));

                check_double("H&S effectiveness is 1.0", 1.0, jl_get(doc_hns, "effectiveness"));
                check_number("H&S minDamage is 42", 42, jl_get(doc_hns, "minDamage"));
                check_number("H&S maxDamage is 49", 49, jl_get(doc_hns, "maxDamage"));
            }
            jl_free(doc_adv);
            jl_free(doc_hns);
        }
        free(out_adv);
        free(out_hns);
    }

    /*
     * Test B: Dark -> Steel effectiveness.
     * Gen 3 vanilla: Dark -> Steel is resisted (0.5x).
     * H&S 2.0.5: Dark -> Steel is neutral (1.0x).
     * Attacker: Houndoom (level 50, SpA 130), Move: Crunch (80 BP, Special in Gen 3).
     * Defender: Registeel (level 50, SpD 170).
     * Vanilla ADV: 17..21 dmg (eff 0.5).
     * H&S 2.0.5:  34..42 dmg (eff 1.0, exact UQ4.12 roll-first pipeline).
     */
    g_fixture = "gap_c1_dark_steel_matchup";
    {
        const char* req_adv =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Houndoom\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Crunch\"}}";

        const char* req_hns =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Houndoom\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Crunch\"}}";

        char* out_adv = js_calc_calculate(req_adv);
        char* out_hns = js_calc_calculate(req_hns);

        check_condition("ADV Dark->Steel succeeds", out_adv != NULL);
        check_condition("H&S Dark->Steel succeeds", out_hns != NULL);

        if (out_adv && out_hns) {
            jl_value* doc_adv = jl_parse(out_adv);
            jl_value* doc_hns = jl_parse(out_hns);

            if (doc_adv && doc_hns) {
                check_double("ADV effectiveness is 0.5", 0.5, jl_get(doc_adv, "effectiveness"));
                check_number("ADV minDamage is 17", 17, jl_get(doc_adv, "minDamage"));
                check_number("ADV maxDamage is 21", 21, jl_get(doc_adv, "maxDamage"));

                check_double("H&S effectiveness is 1.0", 1.0, jl_get(doc_hns, "effectiveness"));
                check_number("H&S minDamage is 34", 34, jl_get(doc_hns, "minDamage"));
                check_number("H&S maxDamage is 42", 42, jl_get(doc_hns, "maxDamage"));
            }
            jl_free(doc_adv);
            jl_free(doc_hns);
        }
        free(out_adv);
        free(out_hns);
    }

    /*
     * Test C: Fairy type super-effectiveness and category defaulting.
     * Attacker: Clefable (level 50, overrides: types: ["Fairy"], baseStats: hp 95, atk 70, def 73, spa 95, spd 90, spe 60).
     * Defender: Dragonite (level 50, Dragon/Flying, Def 115, SpD 120).
     * Move: Moonblast (overrides: type: "Fairy", basePower: 95; category omitted).
     * In H&S, Moonblast is Fairy (Special). Fairy vs Dragon/Flying is 2.0x (2.0 x 1.0).
     * Expected: minDamage 104, maxDamage 126, eff 2.0, category "Special".
     */
    g_fixture = "gap_c1_fairy_offensive_matchup";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50,"
            "\"overrides\":{\"types\":[\"Fairy\"],\"baseStats\":{\"hp\":95,\"atk\":70,\"def\":73,\"spa\":95,\"spd\":90,\"spe\":60}}},"
            "\"defender\":{\"species\":\"Dragonite\",\"level\":50},"
            "\"move\":{\"name\":\"Moonblast\",\"overrides\":{\"type\":\"Fairy\",\"basePower\":95}}}";

        char* out = js_calc_calculate(req);
        check_condition("Fairy Moonblast succeeds", out != NULL);
        if (out) {
            jl_value* doc = jl_parse(out);
            if (doc) {
                check_str("category defaulted to Special", "Special", jl_str(jl_get(doc, "moveCategory")));
                check_double("effectiveness is 2.0", 2.0, jl_get(doc, "effectiveness"));
                check_number("minDamage is 104", 104, jl_get(doc, "minDamage"));
                check_number("maxDamage is 126", 126, jl_get(doc, "maxDamage"));
            }
            jl_free(doc);
        }
        free(out);
    }

    /*
     * Test D: Fairy type defensive immunity (0x).
     * Attacker: Dragonite (level 50).
     * Defender: Clefable (level 50, overrides: types: ["Fairy"]).
     * Move: Dragon Claw (Dragon type).
     * In H&S, Dragon -> Fairy is 0.0x immune.
     * Expected: minDamage 0, maxDamage 0, eff 0.0, success true.
     */
    g_fixture = "gap_c1_fairy_defensive_immunity";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Dragonite\",\"level\":50},"
            "\"defender\":{\"species\":\"Clefable\",\"level\":50,\"overrides\":{\"types\":[\"Fairy\"]}},"
            "\"move\":{\"name\":\"Dragon Claw\"}}";

        char* out = js_calc_calculate(req);
        check_condition("Dragon vs Fairy succeeds", out != NULL);
        if (out) {
            jl_value* doc = jl_parse(out);
            if (doc) {
                check_condition("success is true on immunity", jl_bool(jl_get(doc, "success")) == 1);
                check_double("effectiveness is 0.0", 0.0, jl_get(doc, "effectiveness"));
                check_number("minDamage is 0", 0, jl_get(doc, "minDamage"));
                check_number("maxDamage is 0", 0, jl_get(doc, "maxDamage"));
            }
            jl_free(doc);
        }
        free(out);
    }

    /*
     * Test E: optionStyle category coupling on retyped move.
     * Attacker: Clefable (level 50, overrides: types: ["Normal"], baseStats: hp 95, atk 70, def 73, spa 95, spd 90, spe 60).
     * Defender: Swampert (level 50).
     * Move: Dazzling Gleam retyped to Normal (BP 80).
     * Case 1: PER_MOVE_SPLIT (category = "Special") -> 48..57 dmg.
     * Case 2: TYPE_BASED (category = "Physical") -> 38..45 dmg.
     */
    g_fixture = "gap_c1_option_style_category_coupling";
    {
        const char* req_split =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50,"
            "\"overrides\":{\"types\":[\"Normal\"],\"baseStats\":{\"hp\":95,\"atk\":70,\"def\":73,\"spa\":95,\"spd\":90,\"spe\":60}}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Dazzling Gleam\",\"overrides\":{\"type\":\"Normal\",\"basePower\":80,\"category\":\"Special\"}}}";

        const char* req_type_based =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50,"
            "\"overrides\":{\"types\":[\"Normal\"],\"baseStats\":{\"hp\":95,\"atk\":70,\"def\":73,\"spa\":95,\"spd\":90,\"spe\":60}}},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Dazzling Gleam\",\"overrides\":{\"type\":\"Normal\",\"basePower\":80,\"category\":\"Physical\"}}}";

        char* out_split = js_calc_calculate(req_split);
        char* out_tb = js_calc_calculate(req_type_based);

        check_condition("split calculation succeeds", out_split != NULL);
        check_condition("type-based calculation succeeds", out_tb != NULL);

        if (out_split && out_tb) {
            jl_value* doc_split = jl_parse(out_split);
            jl_value* doc_tb = jl_parse(out_tb);

            if (doc_split && doc_tb) {
                check_str("split category is Special", "Special", jl_str(jl_get(doc_split, "moveCategory")));
                check_number("split minDamage is 48", 48, jl_get(doc_split, "minDamage"));
                check_number("split maxDamage is 57", 57, jl_get(doc_split, "maxDamage"));

                check_str("type-based category is Physical", "Physical", jl_str(jl_get(doc_tb, "moveCategory")));
                check_number("type-based minDamage is 37", 37, jl_get(doc_tb, "minDamage"));
                check_number("type-based maxDamage is 45", 45, jl_get(doc_tb, "maxDamage"));
            }
            jl_free(doc_split);
            jl_free(doc_tb);
        }
        free(out_split);
        free(out_tb);
    }

    /*
     * Test F: Request isolation (zero state leakage or global mutation).
     * Sequence: H&S -> Vanilla -> H&S -> Vanilla
     * Verify neither mutates the shared engine state.
     */
    g_fixture = "gap_c1_request_isolation";
    {
        const char* req_hns =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Gengar\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\",\"overrides\":{\"category\":\"Special\"}}}";

        const char* req_adv =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Gengar\",\"level\":50},"
            "\"defender\":{\"species\":\"Registeel\",\"level\":50},"
            "\"move\":{\"name\":\"Shadow Ball\",\"overrides\":{\"category\":\"Special\"}}}";

        char* out1 = js_calc_calculate(req_hns);
        char* out2 = js_calc_calculate(req_adv);
        char* out3 = js_calc_calculate(req_hns);
        char* out4 = js_calc_calculate(req_adv);

        check_condition("isolation run 1 succeeds", out1 != NULL);
        check_condition("isolation run 2 succeeds", out2 != NULL);
        check_condition("isolation run 3 succeeds", out3 != NULL);
        check_condition("isolation run 4 succeeds", out4 != NULL);

        if (out1 && out2 && out3 && out4) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            jl_value* d3 = jl_parse(out3);
            jl_value* d4 = jl_parse(out4);

            if (d1 && d2 && d3 && d4) {
                check_number("run 1 H&S minDamage", 42, jl_get(d1, "minDamage"));
                check_number("run 2 ADV minDamage", 20, jl_get(d2, "minDamage"));
                check_number("run 3 H&S minDamage", 42, jl_get(d3, "minDamage"));
                check_number("run 4 ADV minDamage", 20, jl_get(d4, "minDamage"));
            }
            jl_free(d1);
            jl_free(d2);
            jl_free(d3);
            jl_free(d4);
        }
        free(out1);
        free(out2);
        free(out3);
        free(out4);
    }

    /*
     * Test G: Unsupported typeSystem is rejected with success=false.
     */
    g_fixture = "gap_c1_unsupported_type_system";
    {
        const char* req_bad =
            "{\"gen\":3,\"typeSystem\":\"invalid_type_sys\","
            "\"attacker\":{\"species\":\"Swampert\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Tackle\"}}";

        char* out_bad = js_calc_calculate(req_bad);
        check_condition("unsupported typeSystem returns response", out_bad != NULL);
        if (out_bad) {
            jl_value* doc = jl_parse(out_bad);
            if (doc) {
                check_condition("unsupported typeSystem is rejected with success=false", jl_bool(jl_get(doc, "success")) == 0);
                check_string_present("unsupported typeSystem error string", jl_get(doc, "error"));
            }
            jl_free(doc);
        }
        free(out_bad);
    }

    /*
     * Test H: Status move category preservation (Status wins before optionStyle).
     * Charm (MOVE_CHARM, id 204) in H&S is Fairy / Status / 0 BP.
     * When Fairy ON:  type Fairy, category Status.
     * When Fairy OFF: type Normal, category Status.
     * Under TYPE_BASED optionStyle, Status moves MUST remain Status, never converted to
     * Special (Fairy ON) or Physical (Fairy OFF).
     */
    g_fixture = "gap_c1_charm_status_category_preservation";
    {
        // Case 1: Charm with Fairy ON and category Status
        const char* req_fairy_on =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Charm\",\"overrides\":{\"type\":\"Fairy\",\"category\":\"Status\",\"basePower\":0}}}";

        // Case 2: Charm with Fairy OFF and category Status
        const char* req_fairy_off =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Charm\",\"overrides\":{\"type\":\"Normal\",\"category\":\"Status\",\"basePower\":0}}}";

        // Case 3: Charm with Fairy ON and category omitted (must NOT default to Special)
        const char* req_fairy_on_no_cat =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Charm\",\"overrides\":{\"type\":\"Fairy\"}}}";

        // Case 4: Vanilla ADV control
        const char* req_vanilla =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Clefable\",\"level\":50},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Charm\"}}";

        char* out1 = js_calc_calculate(req_fairy_on);
        char* out2 = js_calc_calculate(req_fairy_off);
        char* out3 = js_calc_calculate(req_fairy_on_no_cat);
        char* out4 = js_calc_calculate(req_vanilla);

        check_condition("Charm Fairy ON succeeds", out1 != NULL);
        check_condition("Charm Fairy OFF succeeds", out2 != NULL);
        check_condition("Charm Fairy ON no category succeeds", out3 != NULL);
        check_condition("Charm vanilla control succeeds", out4 != NULL);

        if (out1 && out2 && out3 && out4) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            jl_value* d3 = jl_parse(out3);
            jl_value* d4 = jl_parse(out4);

            if (d1 && d2 && d3 && d4) {
                check_str("Charm Fairy ON category is Status", "Status", jl_str(jl_get(d1, "moveCategory")));
                check_number("Charm Fairy ON minDamage is 0", 0, jl_get(d1, "minDamage"));
                check_number("Charm Fairy ON maxDamage is 0", 0, jl_get(d1, "maxDamage"));

                check_str("Charm Fairy OFF category is Status", "Status", jl_str(jl_get(d2, "moveCategory")));
                check_number("Charm Fairy OFF minDamage is 0", 0, jl_get(d2, "minDamage"));
                check_number("Charm Fairy OFF maxDamage is 0", 0, jl_get(d2, "maxDamage"));

                check_str("Charm Fairy ON without category remains Status", "Status", jl_str(jl_get(d3, "moveCategory")));
                check_number("Charm Fairy ON no category minDamage is 0", 0, jl_get(d3, "minDamage"));
                check_number("Charm Fairy ON no category maxDamage is 0", 0, jl_get(d3, "maxDamage"));

                check_str("Charm vanilla category is Status", "Status", jl_str(jl_get(d4, "moveCategory")));
                check_number("Charm vanilla minDamage is 0", 0, jl_get(d4, "minDamage"));
                check_number("Charm vanilla maxDamage is 0", 0, jl_get(d4, "maxDamage"));
            }
            jl_free(d1);
            jl_free(d2);
            jl_free(d3);
            jl_free(d4);
        }
        free(out1);
        free(out2);
        free(out3);
        free(out4);
    }
}

static void check_gap_c2_abilities(void) {
    /*
     * Test A: Guts physical boost with odd attack stat in ADV engine.
     * Note: While ADV computes floor(105 * 1.5) = 157, in H&S, ability multipliers are
     * combined in fixed-point and stat stages are applied before ability modifiers.
     * When interacting with other abilities (e.g. Thick Fat) or non-neutral stat stages,
     * compound rounding diverges (e.g. Guts 105 Atk vs Thick Fat: H&S 79 vs ADV 78).
     * Therefore, Kotlin CalcCapabilityPolicy marks Guts UNSUPPORTED_DAMAGE_RELEVANT for H&S
     * production calculations, pending future modifier-layer modeling.
     * Attacker: Swellow L50 Hardy (IV 31, EV 0; Base Atk 85 -> Atk stat 105, which is odd).
     * Defender: Swampert L50 Hardy (IV 31, EV 0; HP 175, Def 110).
     * Move: Wing Attack (Flying, 60 BP, Physical).
     */
    g_fixture = "gap_c2_guts_status_boost_odd_attack";
    {
        const char* req_unboosted =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Swellow\",\"level\":50,\"ability\":\"Guts\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        const char* req_guts_brn =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Swellow\",\"level\":50,\"ability\":\"Guts\",\"status\":\"brn\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        char* out1 = js_calc_calculate(req_unboosted);
        char* out2 = js_calc_calculate(req_guts_brn);

        check_condition("Swellow unboosted succeeds", out1 != NULL);
        check_condition("Swellow Guts+brn succeeds", out2 != NULL);

        if (out1 && out2) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            if (d1 && d2) {
                check_number("Swellow unboosted minDamage", 33, jl_get(d1, "minDamage"));
                check_number("Swellow unboosted maxDamage", 40, jl_get(d1, "maxDamage"));

                check_number("Swellow Guts+brn minDamage", 49, jl_get(d2, "minDamage"));
                check_number("Swellow Guts+brn maxDamage", 58, jl_get(d2, "maxDamage"));
            }
            jl_free(d1);
            jl_free(d2);
        }
        free(out1);
        free(out2);
    }

    /*
     * Test B: Prevention of default species ability substitution under H&S 2.0.5.
     * Machamp's 0th ability in Gen 3 is Guts.
     * When Machamp has status "brn" and NO ability is specified (or ability is "None"):
     * Under H&S 2.0.5: ability defaults to '(other)', so Guts is NOT substituted.
     * Burn halves physical attack -> Cross Chop deals 39-46 damage in H&S UQ4.12.
     * Under Vanilla Gen 3 control: @smogon/calc substitutes Guts -> Cross Chop deals 117-138 damage.
     */
    g_fixture = "gap_c2_default_ability_substitution_prevention";
    {
        const char* req_hns_omitted =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"status\":\"brn\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Cross Chop\"}}";

        const char* req_hns_none =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"ability\":\"None\",\"status\":\"brn\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Cross Chop\"}}";

        const char* req_vanilla_omitted =
            "{\"gen\":3,"
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"status\":\"brn\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Cross Chop\"}}";

        char* out1 = js_calc_calculate(req_hns_omitted);
        char* out2 = js_calc_calculate(req_hns_none);
        char* out3 = js_calc_calculate(req_vanilla_omitted);

        check_condition("Machamp H&S omitted succeeds", out1 != NULL);
        check_condition("Machamp H&S None succeeds", out2 != NULL);
        check_condition("Machamp Vanilla omitted succeeds", out3 != NULL);

        if (out1 && out2 && out3) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            jl_value* d3 = jl_parse(out3);
            if (d1 && d2 && d3) {
                check_number("Machamp H&S omitted minDamage is halved by burn", 39, jl_get(d1, "minDamage"));
                check_number("Machamp H&S omitted maxDamage is halved by burn", 46, jl_get(d1, "maxDamage"));

                check_number("Machamp H&S None minDamage matches omitted", 39, jl_get(d2, "minDamage"));
                check_number("Machamp H&S None maxDamage matches omitted", 46, jl_get(d2, "maxDamage"));

                check_number("Machamp Vanilla omitted minDamage gets Guts boost", 117, jl_get(d3, "minDamage"));
                check_number("Machamp Vanilla omitted maxDamage gets Guts boost", 138, jl_get(d3, "maxDamage"));
            }
            jl_free(d1);
            jl_free(d2);
            jl_free(d3);
        }
        free(out1);
        free(out2);
        free(out3);
    }

    /*
     * Test C: Thick Fat halves incoming Fire and Ice moves; unaffected for other types.
     * Attacker: Charizard L50 Hardy. Defender: Snorlax L50 Hardy.
     * Move 1: Flamethrower (Fire, Special, 95 BP).
     * Thick Fat Snorlax: damage 27-33 (50% reduction in H&S UQ4.12).
     * Immunity Snorlax: damage 54-64.
     * Move 2: Wing Attack (Flying, Physical, 60 BP).
     * Thick Fat Snorlax: damage 42-51.
     * Immunity Snorlax: damage 42-51 (identical, control).
     */
    g_fixture = "gap_c2_thick_fat_fire_ice";
    {
        const char* req_thick_fat_fire =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Thick Fat\"},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        const char* req_immunity_fire =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Immunity\"},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        const char* req_thick_fat_fly =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Thick Fat\"},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        const char* req_immunity_fly =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Immunity\"},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        char* out1 = js_calc_calculate(req_thick_fat_fire);
        char* out2 = js_calc_calculate(req_immunity_fire);
        char* out3 = js_calc_calculate(req_thick_fat_fly);
        char* out4 = js_calc_calculate(req_immunity_fly);

        check_condition("Thick Fat Flamethrower succeeds", out1 != NULL);
        check_condition("Immunity Flamethrower succeeds", out2 != NULL);
        check_condition("Thick Fat Wing Attack succeeds", out3 != NULL);
        check_condition("Immunity Wing Attack succeeds", out4 != NULL);

        if (out1 && out2 && out3 && out4) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            jl_value* d3 = jl_parse(out3);
            jl_value* d4 = jl_parse(out4);
            if (d1 && d2 && d3 && d4) {
                check_number("Thick Fat Fire minDamage", 27, jl_get(d1, "minDamage"));
                check_number("Thick Fat Fire maxDamage", 33, jl_get(d1, "maxDamage"));

                check_number("Immunity Fire minDamage", 54, jl_get(d2, "minDamage"));
                check_number("Immunity Fire maxDamage", 64, jl_get(d2, "maxDamage"));

                check_number("Thick Fat Flying minDamage", 42, jl_get(d3, "minDamage"));
                check_number("Thick Fat Flying maxDamage", 51, jl_get(d3, "maxDamage"));

                check_number("Immunity Flying minDamage", 42, jl_get(d4, "minDamage"));
                check_number("Immunity Flying maxDamage", 51, jl_get(d4, "maxDamage"));
            }
            jl_free(d1);
            jl_free(d2);
            jl_free(d3);
            jl_free(d4);
        }
        free(out1);
        free(out2);
        free(out3);
        free(out4);
    }

    /*
     * Test D: Proven no-damage-effect abilities (Keen Eye, Insomnia, None).
     * Attacker: Pidgeot L50 Hardy. Defender: Swampert L50 Hardy. Move: Wing Attack.
     * All three must produce identical damage bounds: [33..39].
     */
    g_fixture = "gap_c2_proven_no_damage_effect";
    {
        const char* req_keen_eye =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Pidgeot\",\"level\":50,\"ability\":\"Keen Eye\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        const char* req_insomnia =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Pidgeot\",\"level\":50,\"ability\":\"Insomnia\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        const char* req_none =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Pidgeot\",\"level\":50,\"ability\":\"None\"},"
            "\"defender\":{\"species\":\"Swampert\",\"level\":50},"
            "\"move\":{\"name\":\"Wing Attack\"}}";

        char* out1 = js_calc_calculate(req_keen_eye);
        char* out2 = js_calc_calculate(req_insomnia);
        char* out3 = js_calc_calculate(req_none);

        check_condition("Keen Eye succeeds", out1 != NULL);
        check_condition("Insomnia succeeds", out2 != NULL);
        check_condition("None succeeds", out3 != NULL);

        if (out1 && out2 && out3) {
            jl_value* d1 = jl_parse(out1);
            jl_value* d2 = jl_parse(out2);
            jl_value* d3 = jl_parse(out3);
            if (d1 && d2 && d3) {
                check_number("Keen Eye minDamage", 33, jl_get(d1, "minDamage"));
                check_number("Keen Eye maxDamage", 39, jl_get(d1, "maxDamage"));

                check_number("Insomnia minDamage", 33, jl_get(d2, "minDamage"));
                check_number("Insomnia maxDamage", 39, jl_get(d2, "maxDamage"));

                check_number("None minDamage", 33, jl_get(d3, "minDamage"));
                check_number("None maxDamage", 39, jl_get(d3, "maxDamage"));
            }
            jl_free(d1);
            jl_free(d2);
            jl_free(d3);
        }
        free(out1);
        free(out2);
        free(out3);
    }
}

/*
 * Gap C3: held items are never forwarded to the engine as raw H&S source names.
 *
 * The production policy (Kotlin) classifies an H&S item by its exact numeric ID and
 * omits it from the engine request: ITEM_NONE and a proven no-damage item both mean
 * "no item effect", and an unsupported damage item refuses the request before it is
 * built. These host checks pin the engine behaviour that policy depends on:
 *   - an omitted item and `"item": "None"` are the same calculation;
 *   - a name the engine does not model is silently a no-op (so omission is safe);
 *   - a name the engine DOES model changes damage (so an H&S source name must never
 *     be forwarded raw — the policy must refuse it).
 */
static void check_gap_c3_items(void) {
    g_fixture = "gap_c3_item_none_is_no_item";
    {
        const char* req_omitted =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        const char* req_none =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50,\"item\":\"None\"},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        const char* req_unknown_name =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50,\"item\":\"Amulet Coin\"},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        const char* req_modelled_name =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50,\"item\":\"Charcoal\"},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50},"
            "\"move\":{\"name\":\"Flamethrower\"}}";

        char* out_omitted = js_calc_calculate(req_omitted);
        char* out_none = js_calc_calculate(req_none);
        char* out_unknown = js_calc_calculate(req_unknown_name);
        char* out_modelled = js_calc_calculate(req_modelled_name);

        check_condition("H&S omitted item succeeds", out_omitted != NULL);
        check_condition("H&S item None succeeds", out_none != NULL);
        check_condition("H&S unknown item name succeeds", out_unknown != NULL);
        check_condition("H&S modelled item name succeeds", out_modelled != NULL);

        if (out_omitted && out_none && out_unknown && out_modelled) {
            jl_value* d_omitted = jl_parse(out_omitted);
            jl_value* d_none = jl_parse(out_none);
            jl_value* d_unknown = jl_parse(out_unknown);
            jl_value* d_modelled = jl_parse(out_modelled);
            if (d_omitted && d_none && d_unknown && d_modelled) {
                check_condition(
                    "ITEM_NONE equals an omitted item (omission is an explicit no-item)",
                    jl_num(jl_get(d_none, "minDamage")) == jl_num(jl_get(d_omitted, "minDamage")) &&
                        jl_num(jl_get(d_none, "maxDamage")) == jl_num(jl_get(d_omitted, "maxDamage")));
                check_condition(
                    "an unmodelled item name is a silent no-op",
                    jl_num(jl_get(d_unknown, "minDamage")) == jl_num(jl_get(d_omitted, "minDamage")) &&
                        jl_num(jl_get(d_unknown, "maxDamage")) == jl_num(jl_get(d_omitted, "maxDamage")));
                check_condition(
                    "a name the engine models changes damage (raw H&S names must never be forwarded)",
                    jl_num(jl_get(d_modelled, "minDamage")) > jl_num(jl_get(d_omitted, "minDamage")));
            }
            jl_free(d_omitted);
            jl_free(d_none);
            jl_free(d_unknown);
            jl_free(d_modelled);
        }
        free(out_omitted);
        free(out_none);
        free(out_unknown);
        free(out_modelled);
    }
}

/* ------------------------------------------------------------------ */
/* Gap C4a: independent H&S ordinary-damage arithmetic oracle          */
/* ------------------------------------------------------------------ */

/* This is a deliberately independent reference, transcribed from the pinned
 * H&S source and fpmath.h, NOT a second call into the QuickJS/ADV engine:
 *
 *   src/battle_util.c: CalculateBaseDamage
 *     power * atk * (2*level/5 + 2) / def / 50 + 2
 *   src/battle_util.c: DoMoveDamageCalcVars
 *     base(already +2) -> spread -> weather -> critical -> random roll
 *   src/battle_util.c: ApplyModifiersAfterDmgRoll
 *     -> STAB -> type effectiveness -> burn/frostbite -> screens/other
 *   include/fpmath.h: uq4_12_multiply_by_int_half_down(mod, v)
 *     (mod * v + 2047) / 4096, integer division
 *
 * The audit result this pins: the bare base path matches the ADV host exactly
 * for both the physical and special stat pairs (neutral stages), but H&S's
 * roll-before-STAB/type/burn/screens placement and UQ4.12 half-down composition
 * do NOT, so a request that exercises those modifiers is refused by
 * HNS_DAMAGE_MODIFIER_ORDER_NOT_MODELLED.
 *
 * Non-neutral stat stages are deliberately NOT given a positive fixture: H&S
 * applies stages before its fixed-point ability/item composition while ADV
 * applies ability modifiers before stages, and the staged-stat rounding has not
 * been independently proven, so the policy blocks non-neutral stages (R2). */
static long hns_uq12(double v) { return (long)(v * 4096.0 + 0.5); }
static long hns_int_half_down(long modifier, long value) {
    return (modifier * value + 2047) / 4096;
}

static long hns_base_damage(int level, int bp, int atk, int def) {
    return (long)bp * atk * ((2 * level) / 5 + 2) / def / 50 + 2;
}

static void hns_calc_rolls(int level, int bp, int atk, int def,
                           int stab, double type_eff, int crit, int burn,
                           long weather_mod, long screen_mod,
                           long out[ROLL_COUNT]) {
    long dmg = hns_base_damage(level, bp, atk, def);
    if (weather_mod != 0) dmg = hns_int_half_down(weather_mod, dmg);
    if (crit) dmg = hns_int_half_down(hns_uq12(2.0), dmg);
    for (int i = 0; i < ROLL_COUNT; i++) {
        long x = (dmg * (85 + i)) / 100;
        if (stab) x = hns_int_half_down(hns_uq12(1.5), x);
        if (type_eff != 1.0) x = hns_int_half_down(hns_uq12(type_eff), x);
        if (burn) x = hns_int_half_down(hns_uq12(0.5), x);
        if (screen_mod != 0) x = hns_int_half_down(screen_mod, x);
        if (x == 0 && type_eff > 0.0) x = 1;
        out[i] = x;
    }
}

static void hns_ordinary_rolls(int level, int bp, int atk, int def,
                               int stab, double type_eff, int crit, int burn,
                               long out[ROLL_COUNT]) {
    hns_calc_rolls(level, bp, atk, def, stab, type_eff, crit, burn, 0, 0, out);
}

static int rolls_equal(const double* engine, const long* oracle) {
    for (int i = 0; i < ROLL_COUNT; i++) {
        if ((long)engine[i] != oracle[i]) return 0;
    }
    return 1;
}

static int double_rolls_equal(const double* a, const double* b) {
    for (int i = 0; i < ROLL_COUNT; i++) {
        if ((long)a[i] != (long)b[i]) return 0;
    }
    return 1;
}

/* H&S terrain abilities may read only the boundary-owned raw field word. Caller terrain strings
 * must not manufacture Grass Pelt or Hadron Engine activation. */
static void check_hns_field_ability_authority(void) {
    const char* grass_base =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"ability\":\"(other)\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Grass Pelt\"},"
        "\"move\":{\"name\":\"Strength\"},\"field\":{\"gameType\":\"Singles\",\"hnsFieldStatuses\":0}}";
    const char* grass_spoof =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"ability\":\"(other)\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Grass Pelt\"},"
        "\"move\":{\"name\":\"Strength\"},\"field\":{\"gameType\":\"Singles\",\"terrain\":\"Grassy\",\"hnsFieldStatuses\":0}}";
    const char* grass_live =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"ability\":\"(other)\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"Grass Pelt\"},"
        "\"move\":{\"name\":\"Strength\"},\"field\":{\"gameType\":\"Singles\",\"hnsFieldStatuses\":64}}";
    const char* hadron_base =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Alakazam\",\"level\":50,\"ability\":\"Hadron Engine\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"(other)\"},"
        "\"move\":{\"name\":\"Psychic\"},\"field\":{\"gameType\":\"Singles\",\"hnsFieldStatuses\":0}}";
    const char* hadron_spoof =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Alakazam\",\"level\":50,\"ability\":\"Hadron Engine\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"(other)\"},"
        "\"move\":{\"name\":\"Psychic\"},\"field\":{\"gameType\":\"Singles\",\"terrain\":\"Electric\",\"hnsFieldStatuses\":0}}";
    const char* hadron_live =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Alakazam\",\"level\":50,\"ability\":\"Hadron Engine\"},"
        "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"(other)\"},"
        "\"move\":{\"name\":\"Psychic\"},\"field\":{\"gameType\":\"Singles\",\"hnsFieldStatuses\":256}}";
    const char* labels[] = {"grass_pelt", "hadron_engine"};
    const char* requests[][3] = {
        {grass_base, grass_spoof, grass_live},
        {hadron_base, hadron_spoof, hadron_live},
    };
    for (int ability = 0; ability < 2; ability++) {
        double rolls[3][ROLL_COUNT];
        int valid = 1;
        for (int i = 0; i < 3; i++) {
            g_fixture = labels[ability];
            char* raw = js_calc_calculate(requests[ability][i]);
            jl_value* doc = raw ? jl_parse(raw) : NULL;
            if (!doc || response_rolls(doc, rolls[i]) != ROLL_COUNT) valid = 0;
            if (doc) jl_free(doc);
            free(raw);
        }
        check_condition("field ability requests produced three complete roll vectors", valid);
        if (valid) {
            check_condition("caller terrain string cannot activate the H&S modifier",
                            double_rolls_equal(rolls[0], rolls[1]));
            check_condition("authoritative live field bit activates the H&S modifier",
                            !double_rolls_equal(rolls[0], rolls[2]));
        }
    }
}

/* Machamp (Atk 150) vs Snorlax (Def 85), Hardy L50 31 IV / 0 EV, ability ignored. */
#define C4A_MACHAMP_ATTACKER \
    "\"gen\":3,\"typeSystem\":\"hns_2_0_5\"," \
    "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"

#define C4A_MACHAMP_SNORLAX_HEAD \
    C4A_MACHAMP_ATTACKER \
    "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"

static void check_gap_c4a_arithmetic_parity(void) {
    double engine[ROLL_COUNT];
    long oracle[ROLL_COUNT];

    /* Neutral base: Rock Slide (Rock, 75) has no STAB vs Normal and is 1x. */
    g_fixture = "gap_c4a_parity_neutral_base_matches";
    {
        const char* req =
            "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Rock Slide\"}}";
        char* out = js_calc_calculate(req);
        check_condition("neutral request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 75, 150, 85, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "bare base damage matches the independent H&S oracle exactly",
                    rolls_equal(engine, oracle));
                check_int("neutral max roll", 60, (long)engine[ROLL_COUNT - 1]);
            } else {
                check_condition("neutral response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* Neutral special path (Gap C4a R2): Alakazam Thunderbolt vs Snorlax. Thunderbolt is special
     * under H&S per-move split, has no STAB (Alakazam is Psychic) and is 1x vs Normal.
     *   SpA = floor((2*135 + 31 + 0)*50/100) + 5 = 155
     *   SpD = floor((2*110 + 31 + 0)*50/100) + 5 = 130
     *   base = floor(95*155*22/130/50) + 2 = 51
     * This broadens the positive parity proof beyond the physical case. */
    g_fixture = "gap_c4a_parity_neutral_special_matches";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Alakazam\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Thunderbolt\",\"overrides\":{\"basePower\":95,\"type\":\"Electric\",\"category\":\"Special\"}}}";
        char* out = js_calc_calculate(req);
        check_condition("neutral special request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 95, 155, 130, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "neutral special base damage matches the independent H&S oracle exactly",
                    rolls_equal(engine, oracle));
                check_int("neutral special min roll", 43, (long)engine[0]);
                check_int("neutral special max roll", 51, (long)engine[ROLL_COUNT - 1]);
            } else {
                check_condition("neutral special response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* STAB + 2x: In H&S 2.0.5, STAB and type effectiveness are applied after the roll in UQ4.12. */
    g_fixture = "gap_c4a_parity_stab_matches";
    {
        const char* req =
            "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Karate Chop\"}}";
        char* out = js_calc_calculate(req);
        check_condition("STAB request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 50, 150, 85, 1, 2.0, 0, 0, oracle);
                check_condition(
                    "STAB/type damage matches the independent H&S oracle exactly",
                    rolls_equal(engine, oracle));
                check_int("STAB engine min", 102, (long)engine[0]);
                check_int("STAB oracle min", 102, oracle[0]);
            } else {
                check_condition("STAB response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* Critical hit combined with STAB/type: H&S doubles before the roll and applies STAB/type after. */
    g_fixture = "gap_c4a_parity_crit_stab_matches";
    {
        const char* req =
            "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Karate Chop\",\"isCrit\":true}}";
        char* out = js_calc_calculate(req);
        check_condition("crit request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 50, 150, 85, 1, 2.0, 1, 0, oracle);
                check_condition(
                    "critical-hit + STAB/type damage matches the independent H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("crit response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }
}

static void check_gap_c4b_arithmetic_coverage(void) {
    double engine[ROLL_COUNT];
    long oracle[ROLL_COUNT];

    /* 1. Stat stages: +2 Atk on Machamp, -1 Def on Snorlax.
     * Atk 150 * (20/10) = 300
     * Def 85 * (10/15) = 56
     * Rock Slide (75 BP, neutral). */
    g_fixture = "gap_c4b_stat_stages_boosted";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"statStages\":[0,2,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"statStages\":[0,0,-1,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Rock Slide\"}}";
        char* out = js_calc_calculate(req);
        check_condition("boosted stages request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 75, 300, 56, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "boosted stat stages (+2 Atk, -1 Def) match the H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("boosted stages response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 2. Crit stage-drop ignore: Atk -2, Def +2 with isCrit: true.
     * In H&S, a critical hit ignores attacker's negative stat stages and defender's positive stat stages.
     * Effective Atk is 150, effective Def is 85. Crit doubles base damage before roll. */
    g_fixture = "gap_c4b_crit_ignores_negative_stages";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"statStages\":[0,-2,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"statStages\":[0,0,2,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Rock Slide\",\"isCrit\":true}}";
        char* out = js_calc_calculate(req);
        check_condition("crit ignore stages request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 75, 150, 85, 0, 1.0, 1, 0, oracle);
                check_condition(
                    "crit correctly ignores attacker penalty and defender boost",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("crit ignore stages response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 3. Badge boosts: Atk badge boost on attacker, Def badge boost on defender.
     * Atk: halfDown(4506, 150) = 165
     * Def: halfDown(4506, 85) = 94
     * Rock Slide (75 BP). */
    g_fixture = "gap_c4b_badge_boosts";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"badgeBoosts\":{\"atk\":true}},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"badgeBoosts\":{\"def\":true}},"
            "\"move\":{\"name\":\"Rock Slide\"}}";
        char* out = js_calc_calculate(req);
        check_condition("badge boosts request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 75, 165, 94, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "badge boosts (Atk + Def) match the H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("badge boosts response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 4. Weather: Sun boost (1.5x, 6144) on Fire move.
     * Attacker: Charizard (SpA 129 L50 Hardy 31 IV / 0 EV).
     * Defender: Snorlax (SpD 130 L50 Hardy 31 IV / 0 EV).
     * Move: Flamethrower (95 BP, Fire, Special). */
    g_fixture = "gap_c4b_weather_sun";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Charizard\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Flamethrower\",\"overrides\":{\"basePower\":95,\"type\":\"Fire\",\"category\":\"Special\"}},"
            "\"field\":{\"weather\":\"Sun\"}}";
        char* out = js_calc_calculate(req);
        check_condition("weather request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_calc_rolls(50, 95, 129, 130, 1, 1.0, 0, 0, 6144, 0, oracle);
                check_condition(
                    "weather sun boost matches the H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("weather response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 5. Screens: Reflect on defender (singles: 0.5x, 2048 after roll).
     * Attacker: Machamp (Atk 150), Defender: Snorlax (Def 85).
     * Move: Rock Slide (75 BP, neutral). */
    g_fixture = "gap_c4b_screen_reflect";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Rock Slide\"},"
            "\"field\":{\"defenderSide\":{\"isReflect\":true}}}";
        char* out = js_calc_calculate(req);
        check_condition("reflect screen request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_calc_rolls(50, 75, 150, 85, 0, 1.0, 0, 0, 0, 2048, oracle);
                check_condition(
                    "reflect screen reduction matches the H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("reflect screen response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 6. Explicit rawStats: Overriding computed stats directly from memory words.
     * Attacker Atk: 200, Defender Def: 100.
     * Move: Rock Slide (75 BP, neutral). */
    g_fixture = "gap_c4b_explicit_raw_stats";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"rawStats\":{\"attack\":200,\"defense\":100,\"speed\":100,\"spAttack\":100,\"spDefense\":100}},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO ",\"rawStats\":{\"attack\":100,\"defense\":100,\"speed\":100,\"spAttack\":100,\"spDefense\":100}},"
            "\"move\":{\"name\":\"Rock Slide\"}}";
        char* out = js_calc_calculate(req);
        check_condition("rawStats request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_calc_rolls(50, 75, 200, 100, 0, 1.0, 0, 0, 0, 0, oracle);
                check_condition(
                    "explicit rawStats match the H&S oracle exactly",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("rawStats response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 7. Doubles single-target move: Strength (80 BP, single-target).
     * Upstream H&S only halves damage when GetMoveTargetCount(ctx) == 2.
     * A single-target move in Doubles must NOT be halved. */
    g_fixture = "gap_c4b_doubles_single_target_not_halved";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Strength\"},"
            "\"field\":{\"gameType\":\"Doubles\",\"targetCount\":1}}";
        char* out = js_calc_calculate(req);
        check_condition("doubles single-target request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                /* Same damage as singles (not halved) */
                hns_ordinary_rolls(50, 80, 150, 85, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "single-target move in doubles is not halved",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("doubles single-target response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 8. Doubles spread move: Rock Slide (75 BP, multi-target allAdjacentFoes) with an explicit
     * GetMoveTargetCount of 2. H&S halves the move via halfDown(2048, dmg) only for count 2. */
    g_fixture = "gap_c4b_doubles_spread_two_targets_halved";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Rock Slide\"},"
            "\"field\":{\"gameType\":\"Doubles\",\"targetCount\":2}}";
        char* out = js_calc_calculate(req);
        check_condition("doubles spread move request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                long base_dmg = hns_base_damage(50, 75, 150, 85);
                long spread_dmg = hns_int_half_down(2048, base_dmg);
                for (int i = 0; i < ROLL_COUNT; i++) {
                    oracle[i] = (spread_dmg * (85 + i)) / 100;
                }
                check_condition(
                    "spread move with two present targets is halved",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("doubles two-target response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 9. Doubles spread move against only ONE remaining foe. GetMoveTargetCount == 1, so H&S
     * does NOT apply the x0.5 spread reduction; the damage must equal the singles value. */
    g_fixture = "gap_c4b_doubles_spread_one_target_not_halved";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Rock Slide\"},"
            "\"field\":{\"gameType\":\"Doubles\",\"targetCount\":1}}";
        char* out = js_calc_calculate(req);
        check_condition("doubles one-target request produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            if (doc != NULL && response_rolls(doc, engine) == ROLL_COUNT) {
                hns_ordinary_rolls(50, 75, 150, 85, 0, 1.0, 0, 0, oracle);
                check_condition(
                    "spread move with one present target is NOT halved",
                    rolls_equal(engine, oracle));
            } else {
                check_condition("doubles one-target response carried 16 rolls", 0);
            }
            jl_free(doc);
            free(out);
        }
    }

    /* 10. Doubles spread move with no target count at all must fail closed: the engine must not
     * infer the spread modifier from gameType + move class. */
    g_fixture = "gap_c4b_doubles_spread_missing_target_count_refused";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\"," IVS_MAX "," EVS_ZERO "},"
            "\"move\":{\"name\":\"Rock Slide\"},"
            "\"field\":{\"gameType\":\"Doubles\"}}";
        char* out = js_calc_calculate(req);
        check_condition("doubles spread move without target count produced a response", out != NULL);
        if (out != NULL) {
            jl_value* doc = jl_parse(out);
            check_condition(
                "missing target count must refuse rather than guess the spread modifier",
                doc != NULL && jl_is_bool(jl_get(doc, "success")) &&
                    !jl_bool(jl_get(doc, "success")) && jl_get(doc, "error") != NULL);
            jl_free(doc);
            free(out);
        }
    }
}

/* ------------------------------------------------------------------ */
/* Gap C4d — official H&S 2.0.5 ROM damage goldens                     */
/* ------------------------------------------------------------------ */

/*
 * These fixtures are the HOST half of the Gap C4d official-ROM goldens. Each one reproduces the
 * authoritative operands captured by `tools/hns-runtime-probe` (`golden-state` + `party-stats`)
 * immediately before a real attack in the official H&S 2.0.5 release ROM, and asserts that the
 * observed ROM damage is one of the 16 rolls `calculateHnsDamage` produces for those operands.
 *
 * Evidence chain, stated precisely:
 *   - the operands (species, level, raw battle stat words, stat stages, types) are RUNTIME
 *     OBSERVED from the exact H&S 2.0.5 release ROM by the production native readers;
 *   - the expected roll vector is recomputed here by an INDEPENDENT oracle that shares no code
 *     with `entry.js`, so a change in either the engine or the oracle alone fails the fixture;
 *   - the observed ROM damage must be a member of the engine's rolls.
 *
 * The raw probe records live in tools/hns-runtime-probe/evidence/; the scenarios that produced them
 * are committed next to them. Scenarios whose hit fainted the defender are deliberately excluded,
 * because a faint caps the observed delta at the remaining HP and no longer measures the roll.
 */
static int hns_request_rolls(const char* req, double out[ROLL_COUNT]) {
    char* raw = js_calc_calculate(req);
    if (raw == NULL) return 0;
    jl_value* doc = jl_parse(raw);
    int ok = (doc != NULL && response_rolls(doc, out) == ROLL_COUNT);
    jl_free(doc);
    free(raw);
    return ok;
}

/* Group A depends on this exact H&S result shape. A new output field forces the
 * irrelevance proofs to be revisited, especially a KO or crit probability. */
/* Rolls of one hit as the shipped engine reports them, against the expected 16. */
static void check_hit_rolls(const char* field, const double expected[ROLL_COUNT], const jl_value* hit) {
    check_int(field, ROLL_COUNT, jl_len(hit));
    for (int i = 0; i < ROLL_COUNT && i < jl_len(hit); i++) check_number(field, (long)expected[i], jl_at(hit, i));
}

/* Multi-hit moves keep @smogon/calc's per-hit shape. Its Gen III hit count and Triple Kick power are not
 * the cartridge's, so minDamage/maxDamage must never become a summed total that callers would show. */
static void check_multi_hit_response_shapes(void) {
    static const struct { const char* name; const char* request; double hit[ROLL_COUNT]; int low, high; } moves[] = {
        {"gen3_fury_attack_per_hit",
         "{\"gen\":3,\"attacker\":{\"species\":\"Fearow\",\"level\":50},\"defender\":{\"species\":\"Swampert\",\"level\":50},"
         "\"move\":{\"name\":\"Fury Attack\"}}",
         {10, 10, 10, 10, 10, 10, 10, 11, 11, 11, 11, 11, 11, 11, 11, 12}, 30, 36},
        {"gen3_triple_kick_per_hit",
         "{\"gen\":3,\"attacker\":{\"species\":\"Hitmontop\",\"level\":50},\"defender\":{\"species\":\"Swampert\",\"level\":50},"
         "\"move\":{\"name\":\"Triple Kick\"}}",
         {7, 7, 7, 7, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 8, 9}, 21, 27}
    };
    for (size_t m = 0; m < sizeof(moves) / sizeof(moves[0]); m++) {
        g_fixture = moves[m].name;
        char* raw = js_calc_calculate(moves[m].request);
        jl_value* doc = raw ? jl_parse(raw) : NULL;
        check_condition("multi-hit response succeeds", jl_bool(jl_get(doc, "success")) == 1);
        const jl_value* damage = jl_get(doc, "damage");
        check_int("hit count", 3, jl_len(damage));
        for (int i = 0; i < 3; i++) check_hit_rolls("damage[hit]", moves[m].hit, jl_at(damage, i));
        check_hit_rolls("minDamage", moves[m].hit, jl_get(doc, "minDamage"));
        check_hit_rolls("maxDamage", moves[m].hit, jl_get(doc, "maxDamage"));
        check_number("range[0]", moves[m].low, jl_at(jl_get(doc, "range"), 0));
        check_number("range[1]", moves[m].high, jl_at(jl_get(doc, "range"), 1));
        jl_free(doc);
        free(raw);
    }

    g_fixture = "gen6_parental_bond_seismic_toss";
    char* raw = js_calc_calculate(
        "{\"gen\":6,\"attacker\":{\"species\":\"Kangaskhan-Mega\",\"level\":50,\"ability\":\"Parental Bond\"},"
        "\"defender\":{\"species\":\"Swampert\",\"level\":50},\"move\":{\"name\":\"Seismic Toss\"}}");
    jl_value* doc = raw ? jl_parse(raw) : NULL;
    check_condition("fixed-damage multi-hit succeeds", jl_bool(jl_get(doc, "success")) == 1);
    check_int("hit count", 2, jl_len(jl_get(doc, "damage")));
    check_int("range length", 2, jl_len(jl_get(doc, "range")));
    for (int i = 0; i < 2; i++) {
        check_number("damage[hit]", 50, jl_at(jl_get(doc, "damage"), i));
        check_number("range", 100, jl_at(jl_get(doc, "range"), i));
    }
    check_number("minDamage", 50, jl_get(doc, "minDamage"));
    check_number("maxDamage", 50, jl_get(doc, "maxDamage"));
    jl_free(doc);
    free(raw);
}

/* H&S raw stats and stat stages are bounded before arithmetic, like the vanilla operands. */
static void check_hns_operand_bounds(void) {
    static const struct { const char* attack; const char* stage; int success; } cases[] = {
        {"100", "0", 1}, {"65535", "6", 1}, {"1", "-6", 1},
        {"65536", "0", 0}, {"1000000", "0", 0}, {"-1", "0", 0}, {"0", "0", 0}, {"1.5", "0", 0}, {"null", "0", 0},
        {"100", "255", 0}, {"100", "7", 0}, {"100", "-7", 0}, {"100", "0.5", 0}, {"100", "null", 0}
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        g_fixture = "hns_operand_bounds";
        char request[768];
        snprintf(request, sizeof(request),
                 "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\",\"attacker\":{\"species\":\"Swampert\",\"level\":50,\"ability\":\"(other)\","
                 "\"rawStats\":{\"attack\":%s,\"defense\":100,\"speed\":100,\"spAttack\":100,\"spDefense\":100},"
                 "\"statStages\":[0,%s,0,0,0,0,0,0]},"
                 "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"(other)\"},\"move\":{\"name\":\"Earthquake\",\"hnsMoveId\":89}}",
                 cases[i].attack, cases[i].stage);
        char* raw = js_calc_calculate(request);
        jl_value* doc = raw ? jl_parse(raw) : NULL;
        check_condition("H&S operand response is well formed", jl_is_bool(jl_get(doc, "success")));
        check_int(cases[i].attack, cases[i].success, jl_bool(jl_get(doc, "success")));
        if (!cases[i].success) check_condition("refusal publishes no damage", jl_get(doc, "damage") == NULL);
        jl_free(doc);
        free(raw);
    }
}

static void check_hns_single_hit_output_contract(void) {
    static const char* keys[] = {
        "success", "damage", "minDamage", "maxDamage", "range", "desc", "moveName",
        "moveCategory", "moveType", "movePower", "attackerName", "attackerTypes",
        "defenderName", "defenderTypes", "defenderMaxHP", "koChanceText", "effectiveness",
        "immunityCause", "immunityCauses", "attackerAbility", "defenderAbility", "attackerItem", "defenderItem"
    };
    const char* requests[] = {
        "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Rock Slide\",\"isCrit\":false}}",
        "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Rock Slide\",\"isCrit\":true}}",
        "{" C4A_MACHAMP_SNORLAX_HEAD "\"move\":{\"name\":\"Splash\"}}"
    };
    double noncrit[ROLL_COUNT] = {0};
    double crit[ROLL_COUNT] = {0};
    double zero[ROLL_COUNT] = {0};
    for (int n = 0; n < 3; n++) {
        g_fixture = n == 0 ? "hns_output_contract_noncrit" :
                    n == 1 ? "hns_output_contract_crit" : "hns_output_contract_zero";
        char* raw = js_calc_calculate(requests[n]);
        check_condition("H&S request returned JSON", raw != NULL);
        if (!raw) continue;
        jl_value* doc = jl_parse(raw);
        check_condition("H&S response parses", doc != NULL && doc->type == JL_OBJ);
        if (doc && doc->type == JL_OBJ) {
            check_int("exact H&S result field count", (int)(sizeof(keys) / sizeof(keys[0])), doc->pair_count);
            for (int i = 0; i < doc->pair_count; i++) {
                int allowed = 0;
                for (size_t j = 0; j < sizeof(keys) / sizeof(keys[0]); j++) {
                    if (strcmp(doc->keys[i], keys[j]) == 0) { allowed = 1; break; }
                }
                check_condition("no new H&S output field without Group A review", allowed);
            }
            for (size_t j = 0; j < sizeof(keys) / sizeof(keys[0]); j++) {
                int occurrences = 0;
                for (int i = 0; i < doc->pair_count; i++) {
                    if (strcmp(doc->keys[i], keys[j]) == 0) occurrences++;
                }
                check_int("each H&S output field occurs once", 1, occurrences);
            }
            const jl_value* ko = jl_get(doc, "koChanceText");
            check_condition("H&S emits no KO probability", jl_is_str(ko) && jl_str(ko)[0] == '\0');
            double* rolls = n == 0 ? noncrit : n == 1 ? crit : zero;
            check_int("H&S emits exactly 16 single-hit rolls", ROLL_COUNT, response_rolls(doc, rolls));
            if (n == 2) {
                check_number("zero damage path has a zero roll", 0, jl_at(jl_get(doc, "damage"), 0));
                check_condition("non-immunity zero path has no causal record",
                                jl_get(doc, "immunityCause")->type == JL_NULL && jl_len(jl_get(doc, "immunityCauses")) == 0);
            } else {
                check_condition("damaging path has no causal record",
                                jl_get(doc, "immunityCause")->type == JL_NULL && jl_len(jl_get(doc, "immunityCauses")) == 0);
            }
        }
        jl_free(doc);
        free(raw);
    }
    g_fixture = "hns_output_contract_fixed_crit_operand";
    check_condition("fixed isCrit changes the selected hit's rolls", !double_rolls_equal(noncrit, crit));
}

static void check_group_c_immunity_causes(void) {
    printf("-- Group C: source-backed immunity causes and exact zero rolls --\n");
    struct immunity_case {
        const char* fixture;
        const char* request;
        const char* kind;
        const char* source;
        const char* name;
    } cases[] = {
        {"groupc_volt_absorb", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Volt Absorb\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Thunderbolt\"}}", "ability", "src/battle_util.c:2444", "Volt Absorb"},
        {"groupc_soundproof", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Soundproof\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Hyper Voice\",\"hnsMoveFlags\":[\"soundMove\"]}}", "ability", "src/battle_util.c:2485", "Soundproof"},
        {"groupc_bulletproof", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Bulletproof\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Egg Bomb\",\"hnsMoveFlags\":[\"ballisticMove\"]}}", "ability", "src/battle_util.c:2489", "Bulletproof"},
        {"groupc_priority", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Dazzling\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Quick Attack\",\"effectivePriority\":1,\"hnsTargetClass\":1}}", "ability", "src/battle_move_resolution.c:1406", "Dazzling"},
        {"groupc_wonder_guard", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Shedinja\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Wonder Guard\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Thunderbolt\"}}", "ability", "src/battle_util.c:8421", "Wonder Guard"},
        {"groupc_levitate", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Levitate\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Earthquake\",\"hnsMoveId\":89}}", "ability", "src/battle_util.c:8385", "Levitate"},
        {"groupc_air_balloon", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"(other)\",\"item\":\"Air Balloon\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Earthquake\",\"hnsMoveId\":89}}", "item", "src/battle_util.c:8392", "Air Balloon"},
        {"groupc_wind_rider", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Wind Rider\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Gust\",\"hnsMoveFlags\":[\"windMove\"]}}", "ability", "src/battle_util.c:2477", "Wind Rider"},
        {"groupc_ring_target_ability_kept", "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Volt Absorb\",\"item\":\"Ring Target\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Thunderbolt\"}}", "ability", "src/battle_util.c:2444", "Volt Absorb"},
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        g_fixture = cases[i].fixture;
        char* raw = js_calc_calculate(cases[i].request);
        check_condition("Group C immunity request returns JSON", raw != NULL);
        if (!raw) continue;
        jl_value* doc = jl_parse(raw);
            check_condition("Group C immunity response parses", doc != NULL && doc->type == JL_OBJ);
        if (doc && doc->type == JL_OBJ) {
            check_condition("modeled immunity is a successful result", jl_bool(jl_get(doc, "success")) == 1);
            check_number("modeled immunity minimum is zero", 0, jl_get(doc, "minDamage"));
            check_number("modeled immunity maximum is zero", 0, jl_get(doc, "maxDamage"));
            check_int("modeled immunity has exactly 16 zero rolls", 16, response_rolls(doc, (double[ROLL_COUNT]){0}));
            for (int r = 0; r < ROLL_COUNT; r++) check_number("immunity roll is zero", 0, jl_at(jl_get(doc, "damage"), r));
            check_double("modeled immunity effectiveness is zero", 0.0, jl_get(doc, "effectiveness"));
            const jl_value* cause = jl_get(doc, "immunityCause");
            check_str("cause kind", cases[i].kind, jl_str(jl_get(cause, "kind")));
            check_str("cause source", cases[i].source, jl_str(jl_get(cause, "source")));
            check_str("cause name", cases[i].name, jl_str(jl_get(cause, "name")));
            check_int("primary cause is retained in cause list", 1, jl_len(jl_get(doc, "immunityCauses")));
        }
        jl_free(doc);
        free(raw);
    }

    g_fixture = "groupc_unflagged_soundproof_control";
    {
        const char* request = "{" C4A_MACHAMP_ATTACKER "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\",\"ability\":\"Soundproof\"," IVS_MAX "," EVS_ZERO "},\"move\":{\"name\":\"Thunderbolt\"}}";
        char* raw = js_calc_calculate(request);
        check_condition("unflagged move control is damaging", raw != NULL);
        if (raw) {
            jl_value* doc = jl_parse(raw);
            check_condition("unflagged move is not blocked by Soundproof", jl_num(jl_get(doc, "minDamage")) > 0);
            jl_free(doc);
            free(raw);
        }
    }

    g_fixture = "groupc_ring_target_clears_only_type_chart";
    {
        const char* request =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Dragonite\",\"level\":50},"
            "\"defender\":{\"species\":\"Clefable\",\"level\":50,\"item\":\"Ring Target\"},"
            "\"move\":{\"name\":\"Dragon Claw\"}}";
        char* raw = js_calc_calculate(request);
        check_condition("Ring Target chart rewrite produces a response", raw != NULL);
        if (raw) {
            jl_value* doc = jl_parse(raw);
            check_condition("Ring Target clears the type-only immunity", jl_num(jl_get(doc, "minDamage")) > 0);
            check_double("Ring Target changes the zero chart cell to neutral", 1.0, jl_get(doc, "effectiveness"));
            check_condition("Ring Target leaves no false immunity cause",
                            jl_get(doc, "immunityCause")->type == JL_NULL && jl_len(jl_get(doc, "immunityCauses")) == 0);
            jl_free(doc);
            free(raw);
        }
    }

    g_fixture = "groupc_ring_target_rewrites_each_type_cell";
    {
        const char* request =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Machamp\",\"level\":50},"
            "\"defender\":{\"species\":\"Sableye\",\"level\":50,\"item\":\"Ring Target\"},"
            "\"move\":{\"name\":\"Karate Chop\"}}";
        char* raw = js_calc_calculate(request);
        check_condition("dual-type Ring Target rewrite produces a response", raw != NULL);
        if (raw) {
            jl_value* doc = jl_parse(raw);
            check_condition("Ring Target preserves the super-effective nonimmune type cell",
                            jl_num(jl_get(doc, "minDamage")) > 0);
            check_double("dual-type Ring Target keeps the 2x nonimmune cell", 2.0, jl_get(doc, "effectiveness"));
            check_condition("dual-type Ring Target leaves no false immunity cause",
                            jl_get(doc, "immunityCause")->type == JL_NULL && jl_len(jl_get(doc, "immunityCauses")) == 0);
            jl_free(doc);
            free(raw);
        }
    }

    g_fixture = "groupc_iron_ball_overrides_flying_ground_immunity";
    {
        const char* request =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Dragonite\",\"level\":50},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":50,\"item\":\"Iron Ball\"},"
            "\"move\":{\"name\":\"Earthquake\",\"hnsMoveId\":89}}";
        char* raw = js_calc_calculate(request);
        check_condition("Iron Ball Ground override produces a response", raw != NULL);
        if (raw) {
            jl_value* doc = jl_parse(raw);
            check_condition("Iron Ball makes Ground hit Flying type", jl_num(jl_get(doc, "minDamage")) > 0);
            check_double("Iron Ball removes the Flying type zero", 1.0, jl_get(doc, "effectiveness"));
            check_condition("Iron Ball does not invent an immunity cause",
                            jl_get(doc, "immunityCause")->type == JL_NULL && jl_len(jl_get(doc, "immunityCauses")) == 0);
            jl_free(doc);
            free(raw);
        }
    }
}

static int rolls_contain(const double* rolls, int observed) {
    for (int i = 0; i < ROLL_COUNT; i++) {
        if ((int)rolls[i] == observed) return 1;
    }
    return 0;
}

static void check_gap_c4d_rom_damage_goldens(void) {
    printf("-- Gap C4d: official H&S 2.0.5 ROM damage goldens --\n");

    long oracle[ROLL_COUNT];

    /* Golden A — neutral ordinary damage.
     *
     * ROM record: scenarios/golden-a; starter Chikorita L5 (Atk 12) used Tackle (Normal, 40 BP,
     * physical) on a wild Pidgey L3 (Def 7, Normal/Flying). No STAB (Grass attacker), no type
     * modifier (Normal vs Normal/Flying = 1.0), no stages, no badges, no weather/screen/burn.
     * Observed non-fainting hit: 6 damage (15 -> 9 HP). A hit that faints the target is excluded.
     *
     * base = floor(floor(floor(2*5/5+2) * 40 * 12 / 7) / 50) + 2 = floor(274/50) + 2 = 7
     * rolls(85..100) = floor(7*r/100) -> 5..7; the observed 6 is roll 86-99.
     */
    g_fixture = "gap_c4d_rom_golden_a_neutral_tackle";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":5,\"ability\":\"(other)\","
            "\"rawStats\":{\"attack\":12,\"defense\":12,\"speed\":8,\"spAttack\":11,\"spDefense\":11},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":9,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        double engine[ROLL_COUNT];
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(5, 40, 12, 7, 0, 1.0, 0, 0, oracle);
            check_condition("Golden A engine matches the independent oracle", rolls_equal(engine, oracle));
            check_condition("Golden A oracle range is exactly 5..7", oracle[0] == 5 && oracle[15] == 7);
            check_condition("Golden A ROM damage 6 is a valid H&S roll", rolls_contain(engine, 6));
        } else {
            check_condition("Golden A request produced a response", 0);
        }
    }

    /* Golden B — STAB and type effectiveness in the same hit.
     *
     * ROM record: scenarios/golden-b; Chikorita L6 (Atk 13, Grass; 11/23 HP, so Overgrow is above
     * its 1/3-HP pinch threshold and is neutral) used Razor Leaf (Grass, 55 BP, physical) on a wild
     * Pidgey (Def 7, Normal/Flying). Grass is super-effective on nothing here and RESISTED by
     * Flying, so the post-roll chain is STAB x1.5 then type x0.5. Observed non-fainting hit: 6
     * damage (15 -> 9 HP).
     *
     * base = floor(floor(4 * 55 * 13 / 7) / 50) + 2 = floor(408/50) + 2 = 10
     * rolls = 8..10; STAB -> 12..15; type x0.5 -> 6..7. The observed 6 is the low roll.
     * A non-STAB or non-resisted reading is excluded: without STAB the range would be 4..5 and
     * without the resistance it would be 12..15.
     */
    g_fixture = "gap_c4d_rom_golden_b_stab_and_effectiveness";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"(other)\","
            "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Razor Leaf\",\"overrides\":{\"basePower\":55,\"type\":\"Grass\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        double engine[ROLL_COUNT];
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(6, 55, 13, 7, 1, 0.5, 0, 0, oracle);
            check_condition("Golden B engine matches the independent oracle", rolls_equal(engine, oracle));
            check_condition("Golden B oracle range is exactly 6..7", oracle[0] == 6 && oracle[15] == 7);
            check_condition("Golden B ROM damage 6 is a valid H&S roll", rolls_contain(engine, 6));
            /* The two modifiers are both material: neither the no-STAB nor the no-resist reading
             * contains 6. */
            hns_ordinary_rolls(6, 55, 13, 7, 0, 0.5, 0, 0, oracle);
            check_condition("Golden B without STAB would be 4..5 (excludes 6)",
                            oracle[0] == 4 && oracle[15] == 5);
            hns_ordinary_rolls(6, 55, 13, 7, 1, 1.0, 0, 0, oracle);
            check_condition("Golden B without the type resistance would be 12..15 (excludes 6)",
                            oracle[0] == 12 && oracle[15] == 15);
        } else {
            check_condition("Golden B request produced a response", 0);
        }
    }

    /* Golden E — critical hit, observed INDIRECTLY because the hit fainted the target.
     *
     * ROM record: the preserved original Golden A capture (`evidence/golden-e-crit-indirect.log`);
     * on the second Tackle of that battle the wild Pidgey went
     * from 10 HP to 0. The non-critical maximum for that exact request is 7 (Golden A above), so a
     * non-critical hit cannot account for a full 10-HP drop: the critical modifier (x2 before the
     * roll in H&S) must have applied. The exact critical roll (11..14) is unknowable because the
     * faint caps the observable delta at the target's remaining HP, so this fixture is recorded as
     * RUNTIME OBSERVED (indirect) rather than a clean roll match; it asserts the exclusion of the
     * non-critical range and that the critical range can produce the observed magnitude.
     */
    g_fixture = "gap_c4d_rom_golden_e_crit_indirect";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":5,\"ability\":\"(other)\","
            "\"rawStats\":{\"attack\":12,\"defense\":12,\"speed\":8,\"spAttack\":11,\"spDefense\":11},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":8,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Tackle\",\"isCrit\":true,"
            "\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        double engine[ROLL_COUNT];
        if (hns_request_rolls(req, engine)) {
            hns_calc_rolls(5, 40, 12, 7, 0, 1.0, 1, 0, 0, 0, oracle);
            check_condition("Golden E engine matches the independent crit oracle", rolls_equal(engine, oracle));
            check_condition("Golden E crit range is exactly 11..14", oracle[0] == 11 && oracle[15] == 14);
            /* Non-crit max was 7 (Golden A); the observed 10-HP drop therefore excludes non-crit. */
            check_condition("Golden E observed 10 exceeds the non-critical maximum 7", 10 > 7);
            check_condition("Golden E crit range can account for the observed 10", 10 <= oracle[15]);
            /* Stronger faint-cap relation: the remaining HP (10) is itself no more than the minimum
             * critical roll (11), so the faint could not have come from a below-range critical. */
            check_condition("Golden E remaining HP 10 is no more than the minimum crit roll 11",
                            10 <= oracle[0]);
        } else {
            check_condition("Golden E request produced a response", 0);
        }
    }

    /* Golden C — live non-neutral stat stage.
     *
     * ROM record: scenarios/golden-c; starter Totodile L5 (Atk 12) used Leer (Defense -1) and then
     * Scratch (Normal, 40 BP, physical) on a wild Pidgey L2 (Def 6, stage -1). The golden-state
     * probe record shows the defender's live Defense stage at -1 when Scratch landed.
     * Observed non-fainting hit: 10 damage (13 -> 3 HP).
     *
     * The -1 stage is material: raw Def 6 -> floor(6 * 10/15) = 4, base = 11 -> rolls 9..11. With
     * stage 0 (Def 6) the base is 8 and the rolls are 6..8, which EXCLUDES the observed 10. That
     * exclusion is asserted below, so a regression that ignored the live stage would fail.
     */
    g_fixture = "gap_c4d_rom_golden_c_stat_stage";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Totodile\",\"level\":5,\"ability\":\"(other)\","
            "\"rawStats\":{\"attack\":12,\"defense\":13,\"speed\":9,\"spAttack\":9,\"spDefense\":10},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":2,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":7,\"defense\":6,\"speed\":7,\"spAttack\":5,\"spDefense\":6},"
            "\"statStages\":[0,0,-1,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Scratch\",\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        double engine[ROLL_COUNT];
        if (hns_request_rolls(req, engine)) {
            /* stage -1: raw Def 6 -> 4 */
            hns_ordinary_rolls(5, 40, 12, 4, 0, 1.0, 0, 0, oracle);
            check_condition("Golden C engine matches the independent oracle", rolls_equal(engine, oracle));
            check_condition("Golden C oracle range is exactly 9..11", oracle[0] == 9 && oracle[15] == 11);
            check_condition("Golden C ROM damage 10 is a valid H&S roll", rolls_contain(engine, 10));
            /* The same hit at stage 0 must NOT contain the observed damage: the stage is required. */
            hns_ordinary_rolls(5, 40, 12, 6, 0, 1.0, 0, 0, oracle);
            check_condition("Golden C stage-0 rolls are 6..8", oracle[0] == 6 && oracle[15] == 8);
            int stage0_excludes_10 = 1;
            for (int i = 0; i < ROLL_COUNT; i++) {
                if (oracle[i] == 10) stage0_excludes_10 = 0;
            }
            check_condition("Golden C observed 10 is excluded without the live -1 stage",
                            stage0_excludes_10);
        } else {
            check_condition("Golden C request produced a response", 0);
        }
    }
}

static void check_gap_c4e_pinch_abilities(void) {
    printf("-- Gap C4e: pinch ability (Overgrow) condition uses live HP --\n");

    long oracle[ROLL_COUNT];
    double engine[ROLL_COUNT];

    /* Chikorita L6, Atk 13, Overgrow, Razor Leaf (Grass, 55) vs Pidgey Def 7 (Normal/Flying).
     * Pinned H&S CalcAttackStat applies x1.5 to the Attack stat when hp <= maxHP/3. */

    /* Inactive: 11/23 HP -> floor(23/3)=7, 11 > 7, so no boost. Golden B's 6..7. */
    g_fixture = "gap_c4e_overgrow_inactive_above_threshold";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"Overgrow\",\"hp\":11,\"maxHP\":23,"
            "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Razor Leaf\",\"overrides\":{\"basePower\":55,\"type\":\"Grass\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(6, 55, 13, 7, 1, 0.5, 0, 0, oracle);
            check_condition("C4e inactive Overgrow matches the unboosted oracle", rolls_equal(engine, oracle));
            check_condition("C4e inactive Overgrow range is 6..7", oracle[0] == 6 && oracle[15] == 7);
        } else {
            check_condition("C4e inactive Overgrow request produced a response", 0);
        }
    }

    /* Active at the threshold edge: 7/23 HP -> 7 <= 7 -> x1.5 on Atk 13 -> 19. */
    g_fixture = "gap_c4e_overgrow_active_at_threshold";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"Overgrow\",\"hp\":7,\"maxHP\":23,"
            "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Razor Leaf\",\"overrides\":{\"basePower\":55,\"type\":\"Grass\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(6, 55, 19, 7, 1, 0.5, 0, 0, oracle); /* floor(13*1.5)=19 */
            check_condition("C4e active Overgrow matches the boosted oracle", rolls_equal(engine, oracle));
            check_condition("C4e active Overgrow range is 8..9", oracle[0] == 8 && oracle[15] == 9);
            /* The unboosted reading (6..7) excludes the active range: the boost is material. */
            hns_ordinary_rolls(6, 55, 13, 7, 1, 0.5, 0, 0, oracle);
            check_condition("C4e unboosted range 6..7 excludes the active minimum 8", oracle[15] == 7);
        } else {
            check_condition("C4e active Overgrow request produced a response", 0);
        }
    }

    /* Just above the threshold: 8/23 HP -> inactive, so no boost even though HP is low. */
    g_fixture = "gap_c4e_overgrow_threshold_edge_inactive";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"Overgrow\",\"hp\":8,\"maxHP\":23,"
            "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Razor Leaf\",\"overrides\":{\"basePower\":55,\"type\":\"Grass\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(6, 55, 13, 7, 1, 0.5, 0, 0, oracle);
            check_condition("C4e one-HP-above-threshold Overgrow is unboosted", rolls_equal(engine, oracle));
        } else {
            check_condition("C4e threshold-edge Overgrow request produced a response", 0);
        }
    }

    /* Wrong type: Overgrow must not boost a Normal move even at 1 HP. */
    g_fixture = "gap_c4e_overgrow_wrong_type_no_boost";
    {
        const char* req =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"Overgrow\",\"hp\":1,\"maxHP\":23,"
            "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]},"
            "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";
        if (hns_request_rolls(req, engine)) {
            hns_ordinary_rolls(6, 40, 13, 7, 0, 1.0, 0, 0, oracle);
            check_condition("C4e wrong-type Overgrow does not boost a Normal move", rolls_equal(engine, oracle));
        } else {
            check_condition("C4e wrong-type Overgrow request produced a response", 0);
        }
    }
}

#define GROUP_D_OVERGROW_REQUEST(HP, BADGE) \
    "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\",\"attacker\":{\"species\":\"Venusaur\",\"level\":50,\"ability\":\"Overgrow\",\"hp\":" #HP ",\"maxHP\":150," \
    "\"badgeBoosts\":{\"atk\":" BADGE "},\"rawStats\":{\"attack\":255,\"defense\":100,\"speed\":100,\"spAttack\":100,\"spDefense\":100}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"ability\":\"(other)\"," \
    "\"rawStats\":{\"attack\":100,\"defense\":90,\"speed\":100,\"spAttack\":100,\"spDefense\":90}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"move\":{\"name\":\"Leaf Blade\",\"overrides\":{\"basePower\":90,\"type\":\"Grass\",\"category\":\"Physical\"}}," \
    "\"field\":{\"gameType\":\"Singles\"}}"

static void check_group_d_attack_modifier_accumulation(void) {
    printf("-- Group D: accumulated Attack modifiers and Hustle/Guts stage controls --\n");
    double engine[ROLL_COUNT];
    long expected[ROLL_COUNT];
    long sequential[ROLL_COUNT];

    /* Pinned CalcAttackStat combines Overgrow x1.5 and the offensive badge x1.1 in UQ4.12,
     * then applies the product once: raw 255 -> 421. Repeated integer rounding gives 420. */
    const char* combined = GROUP_D_OVERGROW_REQUEST(50, "true");
    g_fixture = "group_d_pinch_badge_accumulator_matches_421_not_sequential_420";
    if (hns_request_rolls(combined, engine)) {
        hns_ordinary_rolls(50, 90, 421, 90, 1, 1.0, 0, 0, expected);
        hns_ordinary_rolls(50, 90, 420, 90, 1, 1.0, 0, 0, sequential);
        check_condition("Overgrow plus badge matches all 16 accumulated-modifier rolls",
                        rolls_equal(engine, expected));
        check_condition("fixture distinguishes accumulated from sequential rounding",
                        !rolls_equal(engine, sequential));
    } else {
        check_condition("combined Overgrow and badge request produced a response", 0);
    }

    /* Negative controls keep the two modifiers independently observable. */
    g_fixture = "group_d_overgrow_only_control";
    if (hns_request_rolls(GROUP_D_OVERGROW_REQUEST(50, "false"), engine)) {
        hns_ordinary_rolls(50, 90, 382, 90, 1, 1.0, 0, 0, expected);
        check_condition("Overgrow without a badge applies only the pinch modifier",
                        rolls_equal(engine, expected));
    } else {
        check_condition("Overgrow-only request produced a response", 0);
    }

    g_fixture = "group_d_badge_only_control";
    if (hns_request_rolls(GROUP_D_OVERGROW_REQUEST(51, "true"), engine)) {
        hns_ordinary_rolls(50, 90, 281, 90, 1, 1.0, 0, 0, expected);
        check_condition("inactive Overgrow plus badge applies only the badge modifier",
                        rolls_equal(engine, expected));
    } else {
        check_condition("badge-only request produced a response", 0);
    }
}

static long hns_uq12_compose_half_up(long modifier, long factor) {
    return (modifier * factor + 2048) / 4096;
}

static void check_group_d_base_power_stage(void) {
    printf("-- Group D: base-power abilities, threshold, and UQ4.12 composition --\n");
    double engine[ROLL_COUNT];
    long expected[ROLL_COUNT];
    long wrong_rounding[ROLL_COUNT];

    /* The source move Swift is exactly 60 BP. Technician checks <= 60 before composing x1.5. */
    const char* technician_60 =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Porygon\",\"level\":10,\"ability\":\"Technician\","
        "\"rawStats\":{\"attack\":15,\"defense\":17,\"speed\":12,\"spAttack\":22,\"spDefense\":19},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"defender\":{\"species\":\"Croconaw\",\"level\":10,\"ability\":\"(other)\","
        "\"overrides\":{\"types\":[\"Water\"]},"
        "\"rawStats\":{\"attack\":21,\"defense\":20,\"speed\":16,\"spAttack\":17,\"spDefense\":18},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"move\":{\"name\":\"Swift\",\"overrides\":{\"basePower\":60,\"type\":\"Normal\",\"category\":\"Special\"}},"
        "\"field\":{\"gameType\":\"Singles\"}}";
    g_fixture = "group_d_technician_exact_60_boosts_to_90";
    if (hns_request_rolls(technician_60, engine)) {
        hns_ordinary_rolls(10, 90, 22, 18, 1, 1.0, 0, 0, expected);
        hns_ordinary_rolls(10, 60, 22, 18, 1, 1.0, 0, 0, wrong_rounding);
        check_condition("Technician at exactly 60 BP matches the independent x1.5 vector",
                        rolls_equal(engine, expected));
        check_condition("Technician at 60 BP differs from the no-boost control",
                        !rolls_equal(engine, wrong_rounding));
    } else {
        check_condition("Technician 60 BP request produced a response", 0);
    }

    /* There is no pinned ordinary move at 61 BP. This low-level engine vector isolates the strict
     * threshold boundary; production rebuilds power from the pinned move ID and does not trust this
     * caller override. At 61, Technician is inactive. */
    const char* technician_61 =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Porygon\",\"level\":10,\"ability\":\"Technician\","
        "\"rawStats\":{\"attack\":15,\"defense\":17,\"speed\":12,\"spAttack\":22,\"spDefense\":19},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"defender\":{\"species\":\"Croconaw\",\"level\":10,\"ability\":\"(other)\","
        "\"overrides\":{\"types\":[\"Water\"]},"
        "\"rawStats\":{\"attack\":21,\"defense\":20,\"speed\":16,\"spAttack\":17,\"spDefense\":18},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"move\":{\"name\":\"Swift\",\"overrides\":{\"basePower\":61,\"type\":\"Normal\",\"category\":\"Special\"}},"
        "\"field\":{\"gameType\":\"Singles\"}}";
    g_fixture = "group_d_technician_one_above_cutoff_61_is_unmodified";
    if (hns_request_rolls(technician_61, engine)) {
        hns_ordinary_rolls(10, 61, 22, 18, 1, 1.0, 0, 0, expected);
        hns_ordinary_rolls(10, 92, 22, 18, 1, 1.0, 0, 0, wrong_rounding);
        check_condition("Technician at 61 BP matches the unmodified vector",
                        rolls_equal(engine, expected));
        check_condition("Technician at 61 BP differs from an erroneous x1.5 vector",
                        !rolls_equal(engine, wrong_rounding));
    } else {
        check_condition("Technician 61 BP boundary request produced a response", 0);
    }

    /* Discriminating UQ4.12 cross-product: Flare Boost x1.5 then Wise Glasses x1.1 gives
     * uq4_12_multiply(6144, 4505) = 6758 (half-up); half-down would give 6757. Applied to this
     * synthetic 147-power engine input, the pinned integer-half-down conversion yields 243 instead
     * of 242. The source oracle separately covers the real Flare Boost + Wise Glasses combination. */
    const char* flare_wise_rounding =
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
        "\"attacker\":{\"species\":\"Porygon\",\"level\":50,\"ability\":\"Flare Boost\","
        "\"item\":\"Wise Glasses\",\"status\":\"brn\",\"status1\":16,"
        "\"rawStats\":{\"attack\":100,\"defense\":100,\"speed\":100,\"spAttack\":200,\"spDefense\":100},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"defender\":{\"species\":\"Croconaw\",\"level\":50,\"ability\":\"(other)\","
        "\"rawStats\":{\"attack\":100,\"defense\":100,\"speed\":100,\"spAttack\":100,\"spDefense\":30},"
        "\"statStages\":[0,0,0,0,0,0,0,0]},"
        "\"move\":{\"name\":\"Psybeam\",\"overrides\":{\"basePower\":147,\"type\":\"Psychic\",\"category\":\"Special\"}},"
        "\"field\":{\"gameType\":\"Singles\"}}";
    long combined = hns_uq12_compose_half_up(4096, 6144);
    combined = hns_uq12_compose_half_up(combined, 4505);
    long bp_half_up = hns_int_half_down(combined, 147);
    long bp_if_composed_half_down = hns_int_half_down(hns_int_half_down(4505, 6144), 147);
    hns_ordinary_rolls(50, bp_half_up, 200, 30, 0, 1.0, 0, 0, expected);
    hns_ordinary_rolls(50, bp_if_composed_half_down, 200, 30, 0, 1.0, 0, 0, wrong_rounding);
    g_fixture = "group_d_flare_boost_wise_glasses_half_up_composition";
    if (hns_request_rolls(flare_wise_rounding, engine)) {
        check_condition("Flare Boost plus Wise Glasses uses half-up modifier composition",
                        bp_half_up == 243 && bp_if_composed_half_down == 242 &&
                        rolls_equal(engine, expected));
        check_condition("the rounding fixture rejects half-down modifier composition",
                        !rolls_equal(engine, wrong_rounding));
    } else {
        check_condition("Flare Boost and Wise Glasses request produced a response", 0);
    }
}


/* ------------------------------------------------------------------ */
/* PR #78 / C3 follow-up: Tera Shell + Truant and stripped items       */
/* ------------------------------------------------------------------ */

/* The exact request shape the production boundary emits for the live Chikorita/Pidgey Singles
 * control (Tackle, Normal, Physical, neutral stages, observed raw stats and types), with the two
 * abilities and the item fields varied. The independent oracle is the C4a transcription of the
 * pinned H&S damage path. */
#define HNS_TACKLE_REQUEST(ATK_ABILITY, DEF_ABILITY, ATK_ITEM, DEF_ITEM) \
    "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\"," \
    "\"attacker\":{\"species\":\"Chikorita\",\"level\":6,\"ability\":\"" ATK_ABILITY "\"," ATK_ITEM \
    "\"hp\":11,\"maxHP\":23," \
    "\"rawStats\":{\"attack\":13,\"defense\":13,\"speed\":9,\"spAttack\":12,\"spDefense\":12}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"defender\":{\"species\":\"Pidgey\",\"level\":3,\"ability\":\"" DEF_ABILITY "\"," DEF_ITEM \
    "\"overrides\":{\"types\":[\"Normal\",\"Flying\"]}," \
    "\"rawStats\":{\"attack\":8,\"defense\":7,\"speed\":8,\"spAttack\":7,\"spDefense\":7}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"move\":{\"name\":\"Tackle\",\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}}," \
    "\"field\":{\"gameType\":\"Singles\"}}"

static int hns_response_str_equals(const char* req, const char* key, const char* expected) {
    char* out = js_calc_calculate(req);
    int ok = 0;
    if (out) {
        jl_value* doc = jl_parse(out);
        const jl_value* v = doc ? jl_get(doc, key) : NULL;
        if (expected == NULL) {
            ok = v != NULL && v->type == JL_NULL;
        } else {
            ok = jl_str(v) != NULL && strcmp(jl_str(v), expected) == 0;
        }
        jl_free(doc);
    }
    free(out);
    return ok;
}

static void check_pr78_tera_shell_truant_and_item_stripping(void) {
    long oracle[ROLL_COUNT];
    double control[ROLL_COUNT];
    double engine[ROLL_COUNT];

    /* Neutral control: no effective ability on either side ("(other)"), no items. */
    const char* req_control = HNS_TACKLE_REQUEST("(other)", "(other)", "", "");
    hns_ordinary_rolls(6, 40, 13, 7, 0, 1.0, 0, 0, oracle);

    g_fixture = "pr78_neutral_control_matches_oracle";
    if (hns_request_rolls(req_control, control)) {
        check_condition("neutral control Tackle matches the independent H&S oracle", rolls_equal(control, oracle));
    } else {
        check_condition("neutral control request produced a response", 0);
    }

    /* Exact authorized pair: attacker Tera Shell, defender Truant (both globally unsupported,
     * both proven irrelevant for this request by HnsAbilityContextPolicy). */
    const char* req_pair = HNS_TACKLE_REQUEST("Tera Shell", "Truant", "", "");
    g_fixture = "pr78_tera_shell_truant_accepted_by_shipped_calculator";
    check_condition("the shipped calculator accepts Tera Shell and Truant",
        hns_request_rolls(req_pair, engine));
    g_fixture = "pr78_tera_shell_truant_no_default_ability_substitution";
    check_condition("attacker ability reaches the H&S path unmodified as Tera Shell",
        hns_response_str_equals(req_pair, "attackerAbility", "Tera Shell"));
    check_condition("defender ability reaches the H&S path unmodified as Truant",
        hns_response_str_equals(req_pair, "defenderAbility", "Truant"));
    check_condition("the neutral control is (other), not a species default ability",
        hns_response_str_equals(req_control, "attackerAbility", "(other)"));
    g_fixture = "pr78_tera_shell_truant_equals_neutral_control";
    check_condition("Tera Shell + Truant damage vector equals the neutral control",
        rolls_equal(engine, oracle));

    /* Positive control: an ability name that DOES reach the H&S arithmetic changes the vector,
     * so the equality above is not produced by abilities being ignored wholesale. */
    const char* req_huge = HNS_TACKLE_REQUEST("Huge Power", "(other)", "", "");
    g_fixture = "pr78_ability_names_are_live_in_the_hns_path";
    if (hns_request_rolls(req_huge, engine)) {
        check_condition("Huge Power changes the H&S vector (ability names are read)", !rolls_equal(engine, oracle));
    } else {
        check_condition("Huge Power request produced a response", 0);
    }

    /* Stripped items. The production boundary forwards NO item for every H&S item (HnsItemRegistry
     * .engineItemName is null for all 901 IDs), including a globally unsupported item proven
     * irrelevant to the request. The stripped request must equal ITEM_NONE exactly. */
    const char* req_stripped = HNS_TACKLE_REQUEST("(other)", "(other)", "", "");
    const char* req_item_none = HNS_TACKLE_REQUEST("(other)", "(other)", "\"item\":\"None\",", "\"item\":\"None\",");
    g_fixture = "c3_irrelevant_item_stripped_equals_item_none";
    if (hns_request_rolls(req_stripped, engine) && hns_request_rolls(req_item_none, control)) {
        check_condition("stripped request equals the explicit ITEM_NONE request", rolls_equal(engine, oracle) &&
            rolls_equal(control, oracle));
    } else {
        check_condition("stripped/ITEM_NONE requests produced responses", 0);
    }
    check_condition("the stripped request reaches the H&S path with no attacker item",
        hns_response_str_equals(req_stripped, "attackerItem", NULL));
    check_condition("the stripped request reaches the H&S path with no defender item",
        hns_response_str_equals(req_stripped, "defenderItem", NULL));

    /* Why stripping (not forwarding) is required: a forwarded name the engine happens to model
     * would silently apply its arithmetic. Silk Scarf is a relevant H&S item for Tackle and is
     * refused by policy; if it were forwarded the vector would change. */
    const char* req_forwarded = HNS_TACKLE_REQUEST("(other)", "(other)", "\"item\":\"Silk Scarf\",", "");
    g_fixture = "c3_forwarded_item_name_would_change_damage";
    if (hns_request_rolls(req_forwarded, engine)) {
        check_condition("a forwarded engine-known item name changes the vector", !rolls_equal(engine, oracle));
    } else {
        check_condition("forwarded-name request produced a response", 0);
    }
}
#undef HNS_TACKLE_REQUEST

/* ------------------------------------------------------------------ */
/* Gap C4f: Wise Glasses arithmetic parity and category filtering     */
/* ------------------------------------------------------------------ */

/* Pinned H&S 2.0.5 (src/battle_util.c:6818 CalcMoveBasePowerAfterModifiers):
 *   HOLD_EFFECT_WISE_GLASSES:
 *     if (IsBattleMoveSpecial(move))
 *       modifier = uq4_12_multiply(modifier, uq4_12_add(UQ_4_12(1.0), PercentToUQ4_12_Floored(holdEffectParamAtk)));
 *
 * holdEffectParamAtk = 10 (src/data/items.h:10103).
 * PercentToUQ4_12_Floored(10) = (4096 * 10) / 100 = 409.
 * UQ_4_12(1.0) = 4096.
 * modifier = 4096 + 409 = 4505 (0x1199).
 * Applied to base power via uq4_12_multiply_by_int_half_down(4505, bp):
 *   (4505 * bp + 2047) / 4096, integer division.
 *
 * Applicable ONLY to Special moves:
 *   - Physical moves: base power unmodified.
 *   - Defender Wise Glasses: holdEffectAtk is not read, damage unmodified.
 */
static void check_gap_c4f_wise_glasses(void) {
    long oracle[ROLL_COUNT];
    long unboosted_oracle[ROLL_COUNT];
    double engine[ROLL_COUNT];
    double control[ROLL_COUNT];

    /* Porygon L10 vs Croconaw L10.
     * Porygon raw SpA: 22. Croconaw raw SpD: 18. */
#define HNS_WISE_GLASSES_REQUEST(MOVE_NAME, BP, TYPE, CAT, ATK_ITEM, DEF_ITEM) \
    "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\"," \
    "\"attacker\":{\"species\":\"Porygon\",\"level\":10,\"ability\":\"(other)\"," ATK_ITEM \
    "\"rawStats\":{\"attack\":15,\"defense\":17,\"speed\":12,\"spAttack\":22,\"spDefense\":19}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"defender\":{\"species\":\"Croconaw\",\"level\":10,\"ability\":\"(other)\"," DEF_ITEM \
    "\"overrides\":{\"types\":[\"Water\"]}," \
    "\"rawStats\":{\"attack\":21,\"defense\":20,\"speed\":16,\"spAttack\":17,\"spDefense\":18}," \
    "\"statStages\":[0,0,0,0,0,0,0,0]}," \
    "\"move\":{\"name\":\"" MOVE_NAME "\",\"overrides\":{\"basePower\":" #BP ",\"type\":\"" TYPE "\",\"category\":\"" CAT "\"}}," \
    "\"field\":{\"gameType\":\"Singles\"}}"

    /* Test 1: Water Gun (BP 40, Water, Special).
     * Boosted BP = (4505 * 40 + 2047) / 4096 = 182247 / 4096 = 44.
     * Attacker: Porygon (Normal), no STAB. Defender: Water, 0.5x resistance.
     */
    g_fixture = "gap_c4f_wise_glasses_special_bp40";
    {
        const char* req_wise = HNS_WISE_GLASSES_REQUEST("Water Gun", 40, "Water", "Special", "\"item\":\"Wise Glasses\",", "");
        const char* req_none = HNS_WISE_GLASSES_REQUEST("Water Gun", 40, "Water", "Special", "", "");

        hns_ordinary_rolls(10, 40, 22, 18, 0, 0.5, 0, 0, unboosted_oracle);
        hns_ordinary_rolls(10, 44, 22, 18, 0, 0.5, 0, 0, oracle);

        if (hns_request_rolls(req_wise, engine) && hns_request_rolls(req_none, control)) {
            check_condition("Wise Glasses Water Gun matches independent boosted oracle (BP 40 -> 44)",
                            rolls_equal(engine, oracle));
            check_condition("Unboosted Water Gun matches independent baseline oracle",
                            rolls_equal(control, unboosted_oracle));
            check_condition("Wise Glasses increases damage over unboosted baseline",
                            oracle[ROLL_COUNT - 1] > unboosted_oracle[ROLL_COUNT - 1]);
        } else {
            check_condition("Wise Glasses Water Gun requests produced responses", 0);
        }
        check_condition("attackerItem is echoed as Wise Glasses",
                        hns_response_str_equals(req_wise, "attackerItem", "Wise Glasses"));
    }

    /* Test 2: Swift (BP 60, Normal, Special).
     * Boosted BP = (4505 * 60 + 2047) / 4096 = 272347 / 4096 = 66.
     * Attacker: Porygon (Normal), STAB 1.5x. Defender: Water, 1.0x.
     */
    g_fixture = "gap_c4f_wise_glasses_special_bp60_rounding";
    {
        const char* req_wise = HNS_WISE_GLASSES_REQUEST("Swift", 60, "Normal", "Special", "\"item\":\"Wise Glasses\",", "");
        hns_ordinary_rolls(10, 66, 22, 18, 1, 1.0, 0, 0, oracle);

        if (hns_request_rolls(req_wise, engine)) {
            check_condition("Wise Glasses Swift matches independent boosted oracle (BP 60 -> 66)",
                            rolls_equal(engine, oracle));
        } else {
            check_condition("Wise Glasses Swift request produced a response", 0);
        }
    }

    /* Test 3: Psybeam (BP 65, Psychic, Special).
     * Boosted BP = (4505 * 65 + 2047) / 4096 = 294872 / 4096 = 71.
     * Rounding check: 65 * 1.1 = 71.5; half-down floors to 71.
     */
    g_fixture = "gap_c4f_wise_glasses_special_bp65_rounding";
    {
        const char* req_wise = HNS_WISE_GLASSES_REQUEST("Psybeam", 65, "Psychic", "Special", "\"item\":\"Wise Glasses\",", "");
        hns_ordinary_rolls(10, 71, 22, 18, 0, 1.0, 0, 0, oracle);

        if (hns_request_rolls(req_wise, engine)) {
            check_condition("Wise Glasses Psybeam matches independent boosted oracle (BP 65 -> 71)",
                            rolls_equal(engine, oracle));
        } else {
            check_condition("Wise Glasses Psybeam request produced a response", 0);
        }
    }

    /* Test 4: Physical move negative control (Tackle, BP 40, Normal, Physical).
     * Porygon raw Atk: 15. Croconaw raw Def: 20. STAB 1.5x.
     * Wise Glasses must NOT modify physical moves.
     */
    g_fixture = "gap_c4f_wise_glasses_physical_no_boost";
    {
        const char* req_wise = HNS_WISE_GLASSES_REQUEST("Tackle", 40, "Normal", "Physical", "\"item\":\"Wise Glasses\",", "");
        const char* req_none = HNS_WISE_GLASSES_REQUEST("Tackle", 40, "Normal", "Physical", "", "");

        hns_ordinary_rolls(10, 40, 15, 20, 1, 1.0, 0, 0, unboosted_oracle);

        if (hns_request_rolls(req_wise, engine) && hns_request_rolls(req_none, control)) {
            check_condition("Wise Glasses Tackle matches unboosted oracle (BP unmodified)",
                            rolls_equal(engine, unboosted_oracle));
            check_condition("Wise Glasses Tackle vector equals no-item control",
                            double_rolls_equal(engine, control));
        } else {
            check_condition("Wise Glasses Tackle requests produced responses", 0);
        }
    }

    /* Test 5: Defender Wise Glasses negative control (Water Gun, BP 40, Water, Special).
     * Defender holding Wise Glasses has NO effect on incoming damage.
     */
    g_fixture = "gap_c4f_defender_wise_glasses_no_effect";
    {
        const char* req_def_wise = HNS_WISE_GLASSES_REQUEST("Water Gun", 40, "Water", "Special", "", "\"item\":\"Wise Glasses\",");
        const char* req_none = HNS_WISE_GLASSES_REQUEST("Water Gun", 40, "Water", "Special", "", "");

        hns_ordinary_rolls(10, 40, 22, 18, 0, 0.5, 0, 0, unboosted_oracle);

        if (hns_request_rolls(req_def_wise, engine) && hns_request_rolls(req_none, control)) {
            check_condition("Defender Wise Glasses matches unboosted oracle",
                            rolls_equal(engine, unboosted_oracle));
            check_condition("Defender Wise Glasses vector equals no-item control",
                            double_rolls_equal(engine, control));
        } else {
            check_condition("Defender Wise Glasses requests produced responses", 0);
        }
    }

    /* Test 6: Category crossover (Dragon Claw, BP 80, Dragon).
     * Under PER_MOVE_SPLIT (optionStyle = 0): Dragon Claw is Physical -> Wise Glasses
     * is irrelevant, moveOverride.category is "Physical", engine rolls unboosted at BP 80.
     * Under TYPE_BASED (optionStyle = 1): pinned H&S gTypesInfo marks Dragon Special ->
     * Wise Glasses applies, and the boundary sends category = "Special" explicitly; the
     * engine applies halfDown(4505, 80) = 88 BP.
     */
    g_fixture = "gap_c4f_wise_glasses_category_crossover_dragon_claw";
    {
        /* PER_MOVE_SPLIT: category "Physical" in move overrides.
         * Porygon raw Atk: 15, Croconaw raw Def: 20. Unboosted BP 80. */
        const char* req_split =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Porygon\",\"level\":10,\"ability\":\"(other)\",\"item\":\"Wise Glasses\","
            "\"rawStats\":{\"attack\":15,\"defense\":17,\"speed\":12,\"spAttack\":22,\"spDefense\":19},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Croconaw\",\"level\":10,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Water\"]},"
            "\"rawStats\":{\"attack\":21,\"defense\":20,\"speed\":16,\"spAttack\":17,\"spDefense\":18},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Dragon Claw\",\"overrides\":{\"basePower\":80,\"type\":\"Dragon\",\"category\":\"Physical\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";

        /* TYPE_BASED: the boundary supplies its pinned H&S category (Special) in move overrides.
         * Porygon raw SpA: 22, Croconaw raw SpD: 18. Boosted BP = halfDown(4505, 80) = 88. */
        const char* req_type_based =
            "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\","
            "\"attacker\":{\"species\":\"Porygon\",\"level\":10,\"ability\":\"(other)\",\"item\":\"Wise Glasses\","
            "\"rawStats\":{\"attack\":15,\"defense\":17,\"speed\":12,\"spAttack\":22,\"spDefense\":19},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"defender\":{\"species\":\"Croconaw\",\"level\":10,\"ability\":\"(other)\","
            "\"overrides\":{\"types\":[\"Water\"]},"
            "\"rawStats\":{\"attack\":21,\"defense\":20,\"speed\":16,\"spAttack\":17,\"spDefense\":18},"
            "\"statStages\":[0,0,0,0,0,0,0,0]},"
            "\"move\":{\"name\":\"Dragon Claw\",\"overrides\":{\"basePower\":80,\"type\":\"Dragon\",\"category\":\"Special\"}},"
            "\"field\":{\"gameType\":\"Singles\"}}";

        /* Split oracle: Physical, BP 80, Atk 15, Def 20, no STAB, 1.0x */
        hns_ordinary_rolls(10, 80, 15, 20, 0, 1.0, 0, 0, unboosted_oracle);
        /* Type-based oracle: Special, BP 88 (halfDown(4505, 80)), SpA 22, SpD 18, no STAB, 1.0x */
        hns_ordinary_rolls(10, 88, 22, 18, 0, 1.0, 0, 0, oracle);

        if (hns_request_rolls(req_split, engine)) {
            check_condition("PER_MOVE_SPLIT Dragon Claw is Physical and ignores Wise Glasses (BP 80)",
                            rolls_equal(engine, unboosted_oracle));
        } else {
            check_condition("PER_MOVE_SPLIT Dragon Claw request produced a response", 0);
        }

        if (hns_request_rolls(req_type_based, engine)) {
            check_condition("TYPE_BASED Dragon Claw is Special and applies Wise Glasses (BP 80 -> 88)",
                            rolls_equal(engine, oracle));
        } else {
            check_condition("TYPE_BASED Dragon Claw request produced a response", 0);
        }

        check_condition("PER_MOVE_SPLIT Dragon Claw reports Physical category",
                        hns_response_str_equals(req_split, "moveCategory", "Physical"));
        check_condition("TYPE_BASED Dragon Claw reports Special category",
                        hns_response_str_equals(req_type_based, "moveCategory", "Special"));
    }

#undef HNS_WISE_GLASSES_REQUEST
}

/* Requests are emitted by the trusted Kotlin boundary, with vectors/endpoints from
 * the additive original-engine trace. No hand-built JSON or copied arithmetic. */
static void check_hns_fixed_two_production_vectors(void) {
    char* text = read_file_to_string("tools/hns-damage-oracle/repeated-strike-production-vectors.json");
    jl_value* vectors = text ? jl_parse(text) : NULL;
    g_fixture = "fixed_two_production_vectors";
    check_condition("74 trusted requests", vectors && jl_is_arr(vectors) && jl_len(vectors) == 74);
    if (!vectors || !jl_is_arr(vectors)) { jl_free(vectors); free(text); return; }
    for (int i = 0; i < jl_len(vectors); i++) {
        const jl_value* v = jl_at(vectors, i);
        g_fixture = jl_str(jl_get(v, "id"));
        const char* request = jl_str(jl_get(v, "requestJson"));
        check_condition("trusted request string", request != NULL);
        if (!request) continue;
        char* raw = js_calc_calculate(request);
        jl_value* response = raw ? jl_parse(raw) : NULL;
        check_condition("native QuickJS success", response && jl_bool(jl_get(response, "success")));
        if (response) {
            const jl_value* seq = jl_get(response, "repeatedStrike");
            const jl_value* rolls = jl_get(seq, "firstStrikeRolls");
            const jl_value* totals = jl_get(seq, "totals");
            const jl_value* expected = jl_get(v, "firstStrikeRolls");
            check_condition("sixteen first-strike rolls", jl_is_arr(rolls) && jl_len(rolls) == 16);
            check_condition("one total", jl_is_arr(totals) && jl_len(totals) == 1);
            const jl_value* total = jl_at(totals, 0);
            check_number("nominal count", 2, jl_at(jl_get(seq, "nominalCounts"), 0));
            check_number("total count", 2, jl_get(total, "nominalCount"));
            for (int r = 0; r < 16; r++) check_number("source first-strike roll", (long)jl_num(jl_at(expected, r)), jl_at(rolls, r));
            const char* fields[] = {"minHpLoss", "maxHpLoss", "minExecutedHits", "maxExecutedHits"};
            for (int f = 0; f < 4; f++) check_number(fields[f], (long)jl_num(jl_get(v, fields[f])), jl_get(total, fields[f]));
            check_number("top-level minimum total", (long)jl_num(jl_get(v, "minHpLoss")), jl_get(response, "minDamage"));
            check_number("top-level maximum total", (long)jl_num(jl_get(v, "maxHpLoss")), jl_get(response, "maxDamage"));
            jl_value* input = jl_parse(request);
            check_number("authoritative maximum HP", (long)jl_num(jl_get(jl_get(input, "defender"), "maxHpAtHit")), jl_get(response, "defenderMaxHP"));
            jl_free(input);
            check_condition("legacy arrays empty", jl_is_arr(jl_get(response, "damage")) && jl_len(jl_get(response, "damage")) == 0 &&
                jl_is_arr(jl_get(response, "range")) && jl_len(jl_get(response, "range")) == 0);
            check_condition("no KO probability", jl_str(jl_get(response, "koChanceText")) && !*jl_str(jl_get(response, "koChanceText")));
        }
        jl_free(response); free(raw);
        char* changed = strdup(request);
        char* count = changed ? strstr(changed, "\"hnsSourceStrikeCount\":2") : NULL;
        check_condition("source strike-count authority present", count != NULL);
        if (count) {
            count[strlen("\"hnsSourceStrikeCount\":")] = '3';
            raw = js_calc_calculate(changed); response = raw ? jl_parse(raw) : NULL;
            check_condition("forged source count refused by native QuickJS", response && !jl_bool(jl_get(response, "success")));
            jl_free(response); free(raw);
        }
        free(changed);
    }
    g_fixture = "fixed_two_production_vectors";
    jl_free(vectors); free(text);
}

/* ------------------------------------------------------------------ */
/* H&S Wave 4 moves (pinned pokehns-expansion 1f42b74d).               */
/*                                                                      */
/* Expected rolls come from hns_calc_rolls(), the independent pinned    */
/* transcription above, with base power, crit, type and effectiveness   */
/* hand-derived from src/battle_util.c CalcMoveBasePower /              */
/* CalcMoveBasePowerAfterModifiers and src/battle_main.c                */
/* GetDynamicMoveType. A NULL-roll case must be refused.                */
/* ------------------------------------------------------------------ */

typedef struct {
    const char* id;
    const char* move;       /* complete "move" members after isCrit */
    int crit;
    const char* attacker;   /* extra attacker members, each with a trailing comma */
    const char* defender;   /* extra defender members, each with a trailing comma */
    const char* field;      /* extra field members, each with a leading comma */
    int bp;                 /* final base power; 0 = zero damage; -1 = must refuse; W4_FIXED(n) */
    int stab;
    double effectiveness;
    long weather;           /* UQ4.12 weather modifier, 0 = none */
    long screen;            /* UQ4.12 final modifier, 0 = none */
    const char* omit;       /* a neutral member removed from both battlers; JSON null is not an omission */
} hns_wave4_case;

#define W4_FIXED(DAMAGE) (-1000 - (DAMAGE)) /* sixteen equal rolls of DAMAGE */
#define W4_MOVE(ID, NAME, EFFECT, FAMILY, CONTACT, SF, FLAGS, AFLAGS, BP, TYPE, CAT) \
    "\"name\":\"" NAME "\",\"hnsMoveId\":" ID ",\"hnsMoveEffect\":\"" EFFECT "\"," FAMILY \
    "\"hnsIsOrdinary\":false,\"hnsMakesContact\":" CONTACT ",\"hnsUnknownContact\":false," \
    "\"hnsUnknownPunching\":false,\"hnsUnknownSheerForce\":false,\"hnsSheerForceAffected\":" SF "," \
    "\"hnsMoveFlags\":[" FLAGS "],\"hnsMoveAbilityFlags\":[" AFLAGS "],\"effectivePriority\":0," \
    "\"overrides\":{\"basePower\":" BP ",\"type\":\"" TYPE "\",\"category\":\"" CAT "\"}"
#define W4_FAM(NAME) "\"hnsFixedSingleHit\":true,\"hnsMoveFamily\":\"" NAME "\","
#define W4_ITEM_FAM "\"hnsFixedSingleHit\":false,"
#define W4_CRIT(ID, NAME, CONTACT, AFLAGS, BP, TYPE) \
    W4_MOVE(ID, NAME, "EFFECT_HIT", W4_FAM("FIXED_SINGLE_HIT_ALWAYS_CRIT"), CONTACT, "false", "", AFLAGS, BP, TYPE, "Physical")
#define W4_LIVE(ID, NAME, EFFECT, CONTACT, SF, FLAGS, BP, TYPE, CAT) \
    W4_MOVE(ID, NAME, EFFECT, W4_FAM("FIXED_SINGLE_HIT_LIVE_CONDITION"), CONTACT, SF, FLAGS, "", BP, TYPE, CAT)
#define W4_KNOCK_OFF W4_MOVE("282", "Knock Off", "EFFECT_KNOCK_OFF", W4_ITEM_FAM, "true", "false", "", "", "65", "Dark", "Physical")
#define W4_ACROBATICS W4_MOVE("512", "Acrobatics", "EFFECT_ACROBATICS", W4_ITEM_FAM, "true", "false", "", "", "55", "Flying", "Physical")
#define W4_GIFT(TYPE) W4_MOVE("363", "Natural Gift", "EFFECT_NATURAL_GIFT", W4_ITEM_FAM, "false", "false", "", "", "1", TYPE, "Physical")
#define W4_FLING W4_MOVE("374", "Fling", "EFFECT_FLING", W4_ITEM_FAM, "false", "false", "", "", "1", "Dark", "Physical")
#define W4_WEATHER_BALL(TYPE) W4_LIVE("311", "Weather Ball", "EFFECT_WEATHER_BALL", "false", "false", "\"ballisticMove\"", "50", TYPE, "Special")
#define W4_DREAM_EATER W4_LIVE("138", "Dream Eater", "EFFECT_DREAM_EATER", "false", "false", "", "100", "Psychic", "Special")
#define W4_SNORE W4_LIVE("173", "Snore", "EFFECT_SNORE", "false", "true", "\"soundMove\"", "50", "Normal", "Special")
#define W4_HELD(ID, EFFECT) "\"hnsRawItemId\":" ID ",\"hnsHoldEffectState\":\"ACTIVE_EXACT\",\"hnsEffectiveHoldEffect\":\"" EFFECT "\","
#define W4_SUPPRESSED(ID) "\"hnsRawItemId\":" ID ",\"hnsHoldEffectState\":\"SUPPRESSED_NONE\",\"hnsEffectiveHoldEffect\":\"HOLD_EFFECT_NONE\","
#define W4_GEM(ID, TYPE, PARAM) W4_HELD(ID, "HOLD_EFFECT_GEMS") "\"hnsItemType\":" TYPE ",\"hnsHoldEffectParam\":" PARAM ","
#define W4_KLUTZ "\"ability\":\"Klutz\",\"hnsEffectiveAbilityId\":103,"
#define W4_MAGIC_ROOM ",\"hnsFieldStatuses\":1"
#define W4_ABILITY(ID, NAME) "\"ability\":\"" NAME "\",\"hnsEffectiveAbilityId\":" ID ","
#define W4_SHIELD W4_HELD("758", "HOLD_EFFECT_ABILITY_SHIELD") "\"hnsAbilityShield\":true,"
#define W4_IVS(HP, ATK, DEF, SPE, SPA, SPD) "\"ivs\":{\"hp\":" HP ",\"atk\":" ATK ",\"def\":" DEF ",\"spe\":" SPE ",\"spa\":" SPA ",\"spd\":" SPD "},"
#define W4_ARMOR W4_ABILITY("75", "Shell Armor")
#define W4_STORM_THROW W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting")
#define W4_FUTURE(ID, NAME, BP, TYPE) \
    W4_MOVE(ID, NAME, "EFFECT_FUTURE_SIGHT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "false", "false", "", "", BP, TYPE, "Special")
#define W4_ANALYTIC_LAST W4_ABILITY("148", "Analytic") "\"hnsAnalyticTurnOrder\":\"LAST_TO_MOVE\","

static const hns_wave4_case HNS_WAVE4[] = {
    /* Knock Off: 65 * 1.5 = 97.5 rounds half-down to 97 for a removable item only. */
    {"w4_knock_off_no_item", W4_KNOCK_OFF, 0, "", "", "", 65, 0, 1.0, 0, 0},
    {"w4_knock_off_item", W4_KNOCK_OFF, 0, "", W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "", 97, 0, 1.0, 0, 0},
    {"w4_knock_off_z_crystal", W4_KNOCK_OFF, 0, "", W4_HELD("357", "HOLD_EFFECT_Z_CRYSTAL"), "", 65, 0, 1.0, 0, 0},
    {"w4_knock_off_mail", W4_KNOCK_OFF, 0, "", W4_HELD("199", "HOLD_EFFECT_NONE"), "", 65, 0, 1.0, 0, 0},
    {"w4_knock_off_unread_item", W4_KNOCK_OFF, 0, "", "\"hnsRawItemId\":null,", "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_unread_species", W4_KNOCK_OFF, 0, "", W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH") "\"hnsSpeciesId\":null,", "", -1, 0, 1.0, 0, 0},
    /* Acrobatics: doubled with an empty hand, or by a matching gem, whose own x1.3 then applies. */
    {"w4_acrobatics_empty", W4_ACROBATICS, 0, "", "", "", 110, 0, 1.0, 0, 0},
    {"w4_acrobatics_held", W4_ACROBATICS, 0, W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "", "", 55, 0, 1.0, 0, 0},
    {"w4_acrobatics_unread_hold", W4_ACROBATICS, 0, "\"hnsRawItemId\":442,\"hnsHoldEffectState\":\"UNKNOWN\",", "", "", -1, 0, 1.0, 0, 0},
    /* Cheri Berry (514): Fire 80, resisted by Water. */
    {"w4_natural_gift_cheri", W4_GIFT("Fire"), 0, W4_HELD("514", "HOLD_EFFECT_CURE_PAR"), "", "", 80, 0, 0.5, 0, 0},
    {"w4_natural_gift_forged_type", W4_GIFT("Normal"), 0, W4_HELD("514", "HOLD_EFFECT_CURE_PAR"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_natural_gift_not_a_berry", W4_GIFT("Normal"), 0, W4_HELD("442", "HOLD_EFFECT_CHOICE_BAND"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_natural_gift_suppressed", W4_GIFT("Fire"), 0, W4_SUPPRESSED("514") "\"hnsEmbargo\":true,", "", "", 0, 0, 0.5, 0, 0}, /* fails: see Wave 6 */
    {"w4_fling_berry", W4_FLING, 0, W4_HELD("514", "HOLD_EFFECT_CURE_PAR"), "", "", 10, 0, 1.0, 0, 0},
    {"w4_fling_130", W4_FLING, 0, W4_HELD("484", "HOLD_EFFECT_IRON_BALL"), "", "", 130, 0, 1.0, 0, 0},
    {"w4_fling_empty", W4_FLING, 0, "", "", "", 0, 0, 1.0, 0, 0}, /* fails: see Wave 6 */
    {"w4_fling_z_crystal", W4_FLING, 0, W4_HELD("357", "HOLD_EFFECT_Z_CRYSTAL"), "", "", -1, 0, 1.0, 0, 0},
    /* The raw item, its suppressors and the declared hold state must agree. */
    {"w4_knock_off_exp_share", W4_KNOCK_OFF, 0, "", W4_HELD("877", "HOLD_EFFECT_EXP_SHARE"), "", 97, 0, 1.0, 0, 0},
    {"w4_knock_off_last_item", W4_KNOCK_OFF, 0, "", W4_HELD("900", "HOLD_EFFECT_NONE"), "", 97, 0, 1.0, 0, 0},
    {"w4_knock_off_item_domain", W4_KNOCK_OFF, 0, "", W4_HELD("901", "HOLD_EFFECT_NONE"), "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_negative_item", W4_KNOCK_OFF, 0, "", W4_HELD("-1", "HOLD_EFFECT_NONE"), "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_forged_effect", W4_KNOCK_OFF, 0, "", W4_HELD("481", "HOLD_EFFECT_NONE"), "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_forged_suppression", W4_KNOCK_OFF, 0, "", W4_SUPPRESSED("481"), "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_unknown_hold_state", W4_KNOCK_OFF, 0, "", "\"hnsRawItemId\":481,\"hnsHoldEffectState\":\"UNKNOWN\",\"hnsEffectiveHoldEffect\":null,\"hnsEmbargo\":null,", "", 97, 0, 1.0, 0, 0},
    {"w4_knock_off_magic_room", W4_KNOCK_OFF, 0, "", W4_SUPPRESSED("481"), W4_MAGIC_ROOM, 97, 0, 1.0, 0, 0},
    {"w4_acrobatics_exp_share", W4_ACROBATICS, 0, W4_HELD("877", "HOLD_EFFECT_EXP_SHARE"), "", "", 55, 0, 1.0, 0, 0},
    {"w4_acrobatics_forged_empty", W4_ACROBATICS, 0, W4_HELD("0", "HOLD_EFFECT_CHOICE_BAND"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_klutz", W4_ACROBATICS, 0, W4_KLUTZ W4_SUPPRESSED("442"), "", "", 55, 0, 1.0, 0, 0},
    {"w4_acrobatics_klutz_forged_active", W4_ACROBATICS, 0, W4_KLUTZ W4_HELD("442", "HOLD_EFFECT_CHOICE_BAND"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_klutz_under_gas_is_active", W4_ACROBATICS, 0, W4_KLUTZ W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "\"hnsNeutralizingGas\":true,", "", 55, 0, 1.0, 0, 0},
    {"w4_acrobatics_magic_room_forged_active", W4_ACROBATICS, 0, W4_GEM("348", "\"FLYING\"", "30"), "", W4_MAGIC_ROOM, -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_embargo_forged_active", W4_ACROBATICS, 0, W4_GEM("348", "\"FLYING\"", "30") "\"hnsEmbargo\":true,", "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_embargo_unread", W4_ACROBATICS, 0, W4_HELD("442", "HOLD_EFFECT_CHOICE_BAND") "\"hnsEmbargo\":null,", "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_embargo_gem", W4_ACROBATICS, 0, W4_SUPPRESSED("348") "\"hnsEmbargo\":true,", "", "", 55, 0, 1.0, 0, 0},
    /* 110 * 5325 / 4096 = 143. */
    {"w4_acrobatics_flying_gem", W4_ACROBATICS, 0, W4_GEM("348", "\"FLYING\"", "30"), "", "", 143, 0, 1.0, 0, 0},
    {"w4_acrobatics_fire_gem", W4_ACROBATICS, 0, W4_GEM("340", "\"FIRE\"", "30"), "", "", 55, 0, 1.0, 0, 0},
    {"w4_acrobatics_gem_no_param", W4_ACROBATICS, 0, W4_GEM("348", "\"FLYING\"", "null"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_gem_no_type", W4_ACROBATICS, 0, W4_GEM("348", "null", "30"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_gem_forged_type", W4_ACROBATICS, 0, W4_GEM("340", "\"FLYING\"", "30"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_gem_forged_param", W4_ACROBATICS, 0, W4_GEM("348", "\"FLYING\"", "50"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_fling_klutz_forged_active", W4_FLING, 0, W4_KLUTZ W4_HELD("484", "HOLD_EFFECT_IRON_BALL"), "", "", -1, 0, 1.0, 0, 0},
    /* Always-critical moves. */
    {"w4_storm_throw", W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting"), 1, "", "", "", 60, 1, 1.0, 0, 0},
    {"w4_wicked_blow", W4_CRIT("745", "Wicked Blow", "true", "\"punchingMove\"", "75", "Dark"), 1, "", "", "", 75, 0, 1.0, 0, 0},
    {"w4_flower_trick", W4_CRIT("798", "Flower Trick", "false", "", "70", "Grass"), 1, "", "", "", 70, 0, 2.0, 0, 0},
    {"w4_storm_throw_shell_armor", W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting"), 0, "", W4_ARMOR, "", 60, 1, 1.0, 0, 0},
    {"w4_storm_throw_forged_noncrit", W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting"), 0, "", "", "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_forged_crit", W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting"), 1, "", W4_ARMOR, "", -1, 1, 1.0, 0, 0},
#define W4_BREAKERS(SUFFIX, DEFENDER, NONCRIT, CRIT) \
    {"w4_storm_throw_mold_breaker_" SUFFIX, W4_STORM_THROW, 1, W4_ABILITY("104", "Mold Breaker"), DEFENDER, "", CRIT, 1, 1.0, 0, 0}, \
    {"w4_storm_throw_teravolt_" SUFFIX, W4_STORM_THROW, 1, W4_ABILITY("164", "Teravolt"), DEFENDER, "", CRIT, 1, 1.0, 0, 0}, \
    {"w4_storm_throw_turboblaze_" SUFFIX, W4_STORM_THROW, 1, W4_ABILITY("163", "Turboblaze"), DEFENDER, "", CRIT, 1, 1.0, 0, 0}, \
    {"w4_storm_throw_mold_breaker_noncrit_" SUFFIX, W4_STORM_THROW, 0, W4_ABILITY("104", "Mold Breaker"), DEFENDER, "", NONCRIT, 1, 1.0, 0, 0}, \
    {"w4_storm_throw_teravolt_noncrit_" SUFFIX, W4_STORM_THROW, 0, W4_ABILITY("164", "Teravolt"), DEFENDER, "", NONCRIT, 1, 1.0, 0, 0}, \
    {"w4_storm_throw_turboblaze_noncrit_" SUFFIX, W4_STORM_THROW, 0, W4_ABILITY("163", "Turboblaze"), DEFENDER, "", NONCRIT, 1, 1.0, 0, 0}
    /* Both armors are breakable; Ability Shield keeps them, so then only the noncrit is true. */
    W4_BREAKERS("battle_armor", W4_ABILITY("4", "Battle Armor"), -1, 60),
    W4_BREAKERS("shell_armor", W4_ARMOR, -1, 60),
    W4_BREAKERS("battle_armor_shield", W4_ABILITY("4", "Battle Armor") W4_SHIELD, 60, -1),
    W4_BREAKERS("shell_armor_shield", W4_ARMOR W4_SHIELD, 60, -1),
    /* The numeric and textual ability identities must agree and stay in the pinned domain. */
    {"w4_storm_throw_sturdy", W4_STORM_THROW, 1, "", W4_ABILITY("5", "Sturdy"), "", 60, 1, 1.0, 0, 0},
    {"w4_storm_throw_ability_negative", W4_STORM_THROW, 1, "", W4_ABILITY("-1", "Insomnia"), "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_ability_domain", W4_STORM_THROW, 1, "", W4_ABILITY("311", "Insomnia"), "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_armor_without_name", W4_STORM_THROW, 1, "", "\"ability\":null,\"hnsEffectiveAbilityId\":75,", "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_armor_name_only", W4_STORM_THROW, 0, "", "\"ability\":\"Shell Armor\",", "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_forged_mold_breaker", W4_STORM_THROW, 1, "\"ability\":\"Mold Breaker\",", W4_ARMOR, "", -1, 1, 1.0, 0, 0},
    /* Sleep-conditional moves. */
    {"w4_dream_eater_comatose", W4_DREAM_EATER, 0, "", W4_ABILITY("213", "Comatose"), "", 100, 0, 1.0, 0, 0},
    {"w4_dream_eater_comatose_id_only", W4_DREAM_EATER, 0, "", "\"hnsEffectiveAbilityId\":213,", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_status_negative", W4_DREAM_EATER, 0, "", "\"status1\":-1,", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_sleep_and_burn", W4_DREAM_EATER, 0, "", "\"status1\":18,", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_stray_toxic_counter", W4_DREAM_EATER, 0, "", "\"status1\":256,", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_ability_negative", W4_DREAM_EATER, 0, "", "\"status1\":2," W4_ABILITY("-1", "Insomnia"), "", -1, 0, 1.0, 0, 0},
    {"w4_snore_comatose", W4_SNORE, 0, W4_ABILITY("213", "Comatose"), "", "", 50, 0, 1.0, 0, 0},
    {"w4_snore_comatose_id_only", W4_SNORE, 0, "\"hnsEffectiveAbilityId\":213,", "", "", -1, 0, 1.0, 0, 0},
    {"w4_snore_status_negative", W4_SNORE, 0, "\"status1\":-1,", "", "", -1, 0, 1.0, 0, 0},
    {"w4_snore_sleep_and_burn", W4_SNORE, 0, "\"status1\":18,", "", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_asleep", W4_DREAM_EATER, 0, "", "\"status1\":2,", "", 100, 0, 1.0, 0, 0},
    {"w4_dream_eater_awake", W4_DREAM_EATER, 0, "", "", "", 0, 0, 1.0, 0, 0},
    {"w4_dream_eater_unread", W4_DREAM_EATER, 0, "", "\"status1\":null,", "", -1, 0, 1.0, 0, 0},
    {"w4_snore_asleep", W4_SNORE, 0, "\"status1\":3,", "", "", 50, 0, 1.0, 0, 0},
    {"w4_snore_awake", W4_SNORE, 0, "", "", "", 0, 0, 1.0, 0, 0},
    /* Friendship and PP powers arrive already resolved; anything outside the range refuses. */
    {"w4_return_102", W4_LIVE("216", "Return", "EFFECT_RETURN", "true", "false", "", "102", "Normal", "Physical"), 0, "", "", "", 102, 0, 1.0, 0, 0},
    {"w4_return_103", W4_LIVE("216", "Return", "EFFECT_RETURN", "true", "false", "", "103", "Normal", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_frustration_1", W4_LIVE("218", "Frustration", "EFFECT_FRUSTRATION", "true", "false", "", "1", "Normal", "Physical"), 0, "", "", "", 1, 0, 1.0, 0, 0},
    {"w4_trump_card_200", W4_LIVE("376", "Trump Card", "EFFECT_TRUMP_CARD", "true", "false", "", "200", "Normal", "Special"), 0, "", "", "", 200, 0, 1.0, 0, 0},
    {"w4_trump_card_70", W4_LIVE("376", "Trump Card", "EFFECT_TRUMP_CARD", "true", "false", "", "70", "Normal", "Special"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_return_transformed", W4_LIVE("216", "Return", "EFFECT_RETURN", "true", "false", "", "102", "Normal", "Physical"), 0, "\"hnsTransformed\":true,", "", "", -1, 0, 1.0, 0, 0},
    /* Hidden Power: 15 * 63 / 63 = 15 -> Dark; HP+Speed bits 9 -> 15 * 9 / 63 = 2 -> Poison. */
    {"w4_hidden_power_dark", W4_LIVE("237", "Hidden Power", "EFFECT_HIDDEN_POWER", "false", "false", "", "60", "Dark", "Special"), 0, W4_IVS("31","31","31","31","31","31"), "", "", 60, 0, 1.0, 0, 0},
    {"w4_hidden_power_poison", W4_LIVE("237", "Hidden Power", "EFFECT_HIDDEN_POWER", "false", "false", "", "60", "Poison", "Special"), 0, W4_IVS("31","30","30","31","30","30"), "", "", 60, 0, 1.0, 0, 0},
    {"w4_hidden_power_forged_type", W4_LIVE("237", "Hidden Power", "EFFECT_HIDDEN_POWER", "false", "false", "", "60", "Ice", "Special"), 0, W4_IVS("31","31","31","31","31","31"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_hidden_power_unread_ivs", W4_LIVE("237", "Hidden Power", "EFFECT_HIDDEN_POWER", "false", "false", "", "60", "Dark", "Special"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    /* Weather Ball: 50 clear, 100 in weather; rain and sun also apply their own x1.5. */
    {"w4_weather_ball_clear", W4_WEATHER_BALL("Normal"), 0, "", "", ",\"hnsWeatherWord\":0", 50, 0, 1.0, 0, 0},
    {"w4_weather_ball_rain", W4_WEATHER_BALL("Water"), 0, "", "", ",\"hnsWeatherWord\":1,\"weather\":\"Rain\"", 100, 0, 0.5, 6144, 0},
    {"w4_weather_ball_sun", W4_WEATHER_BALL("Fire"), 0, "", "", ",\"hnsWeatherWord\":8,\"weather\":\"Sun\"", 100, 0, 0.5, 6144, 0},
    {"w4_weather_ball_sand", W4_WEATHER_BALL("Rock"), 0, "", "", ",\"hnsWeatherWord\":32,\"weather\":\"Sand\"", 100, 0, 1.0, 0, 0},
    {"w4_weather_ball_wrong_type", W4_WEATHER_BALL("Normal"), 0, "", "", ",\"hnsWeatherWord\":1,\"weather\":\"Rain\"", -1, 0, 1.0, 0, 0},
    {"w4_weather_ball_unread", W4_WEATHER_BALL("Normal"), 0, "", "", ",\"hnsWeatherWord\":null", -1, 0, 1.0, 0, 0},
    /* Punishment: +2 Atk and +1 Speed = 120; Accuracy/Evasion never count; capped at 200. */
    {"w4_punishment_3", W4_LIVE("386", "Punishment", "EFFECT_PUNISHMENT", "true", "false", "", "60", "Dark", "Physical"), 0, "", "\"statStages\":[0,2,0,1,0,-1,6,6],", "", 120, 0, 1.0, 0, 0},
    {"w4_punishment_cap", W4_LIVE("386", "Punishment", "EFFECT_PUNISHMENT", "true", "false", "", "60", "Dark", "Physical"), 0, "", "\"statStages\":[0,6,0,6,0,0,0,0],", "", 200, 0, 1.0, 0, 0},
    {"w4_punishment_unread", W4_LIVE("386", "Punishment", "EFFECT_PUNISHMENT", "true", "false", "", "60", "Dark", "Physical"), 0, "", "\"statStages\":null,", "", -1, 0, 1.0, 0, 0},
    /* Type- and form-gated moves. */
    {"w4_burn_up_fire", W4_LIVE("645", "Burn Up", "EFFECT_FAIL_IF_NOT_ARG_TYPE", "false", "false", "", "130", "Fire", "Special"), 0, "\"overrides\":{\"types\":[\"Fire\"]},", "", "", 130, 1, 0.5, 0, 0},
    {"w4_burn_up_forged_contact", W4_LIVE("645", "Burn Up", "EFFECT_FAIL_IF_NOT_ARG_TYPE", "true", "false", "", "130", "Fire", "Special"), 0, "\"overrides\":{\"types\":[\"Fire\"]},", "", "", -1, 1, 0.5, 0, 0},
    {"w4_burn_up_not_fire", W4_LIVE("645", "Burn Up", "EFFECT_FAIL_IF_NOT_ARG_TYPE", "false", "false", "", "130", "Fire", "Special"), 0, "", "", "", -1, 0, 0.5, 0, 0},
    {"w4_double_shock", W4_LIVE("818", "Double Shock", "EFFECT_FAIL_IF_NOT_ARG_TYPE", "true", "false", "", "120", "Electric", "Physical"), 0, "\"overrides\":{\"types\":[\"Electric\"]},", "", "", 120, 1, 2.0, 0, 0},
    {"w4_raging_bull_reflect", W4_LIVE("801", "Raging Bull", "EFFECT_RAGING_BULL", "true", "false", "", "90", "Normal", "Physical"), 0, "", "", ",\"defenderSide\":{\"isReflect\":true}", 90, 0, 1.0, 0, 0},
    {"w4_raging_bull_blaze_type", W4_LIVE("801", "Raging Bull", "EFFECT_RAGING_BULL", "true", "false", "", "90", "Fire", "Physical"), 0, "\"hnsSpeciesId\":1403,", "", "", 90, 0, 0.5, 0, 0},
    {"w4_raging_bull_blaze_forged", W4_LIVE("801", "Raging Bull", "EFFECT_RAGING_BULL", "true", "false", "", "90", "Normal", "Physical"), 0, "\"hnsSpeciesId\":1403,", "", "", -1, 0, 1.0, 0, 0},
    /* Sky Drop: Blastoise is 85.5 kg; Snorlax (143, 460 kg) and Flying types are untouched. */
    {"w4_sky_drop", W4_LIVE("507", "Sky Drop", "EFFECT_SKY_DROP", "true", "false", "", "60", "Flying", "Physical"), 0, "", "", "", 60, 0, 1.0, 0, 0},
    {"w4_sky_drop_heavy", W4_LIVE("507", "Sky Drop", "EFFECT_SKY_DROP", "true", "false", "", "60", "Flying", "Physical"), 0, "", "\"hnsSpeciesId\":143,", "", 0, 0, 1.0, 0, 0},
    {"w4_sky_drop_flying", W4_LIVE("507", "Sky Drop", "EFFECT_SKY_DROP", "true", "false", "", "60", "Flying", "Physical"), 0, "", "\"overrides\":{\"types\":[\"Flying\"]},", "", 0, 0, 1.0, 0, 0},
    {"w4_sky_drop_gravity", W4_LIVE("507", "Sky Drop", "EFFECT_SKY_DROP", "true", "false", "", "60", "Flying", "Physical"), 0, "", "", ",\"hnsFieldStatuses\":32", -1, 0, 1.0, 0, 0},
    /* Scope-caveated ordinary strikes. */
    {"w4_future_sight", W4_MOVE("248", "Future Sight", "EFFECT_FUTURE_SIGHT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "false", "false", "", "", "120", "Psychic", "Special"), 0, "", "", "", 120, 0, 1.0, 0, 0},
    {"w4_future_sight_dark_immune", W4_MOVE("248", "Future Sight", "EFFECT_FUTURE_SIGHT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "false", "false", "", "", "120", "Psychic", "Special"), 0, "", "\"overrides\":{\"types\":[\"Dark\"]},", "", 0, 0, 1.0, 0, 0},
    {"w4_future_sight_stab", W4_MOVE("248", "Future Sight", "EFFECT_FUTURE_SIGHT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "false", "false", "", "", "120", "Psychic", "Special"), 0, "\"overrides\":{\"types\":[\"Psychic\"]},", "", "", 120, 1, 1.0, 0, 0},
    {"w4_doom_desire", W4_MOVE("353", "Doom Desire", "EFFECT_FUTURE_SIGHT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "false", "false", "", "", "140", "Steel", "Special"), 0, "", "", "", 140, 0, 0.5, 0, 0},
    /* Analytic never applies to EFFECT_FUTURE_SIGHT, but still boosts another late mover. */
    {"w4_future_sight_analytic_last", W4_FUTURE("248", "Future Sight", "120", "Psychic"), 0, W4_ANALYTIC_LAST, "", "", 120, 0, 1.0, 0, 0},
    {"w4_doom_desire_analytic_last", W4_FUTURE("353", "Doom Desire", "140", "Steel"), 0, W4_ANALYTIC_LAST, "", "", 140, 0, 0.5, 0, 0},
    {"w4_knock_off_analytic_last", W4_KNOCK_OFF, 0, W4_ANALYTIC_LAST, "", "", 85, 0, 1.0, 0, 0},
    {"w4_focus_punch", W4_MOVE("264", "Focus Punch", "EFFECT_FOCUS_PUNCH", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "true", "false", "", "\"punchingMove\"", "150", "Fighting", "Physical"), 0, "", "", "", 150, 1, 1.0, 0, 0},
    {"w4_focus_punch_no_punch_flag", W4_MOVE("264", "Focus Punch", "EFFECT_FOCUS_PUNCH", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "true", "false", "", "", "150", "Fighting", "Physical"), 0, "", "", "", -1, 1, 1.0, 0, 0},
    /* Dragon Tail in Doubles needs the bound partner operands; Helping Hand makes 60 into 90. */
#define W4_DRAGON_TAIL W4_MOVE("525", "Dragon Tail", "EFFECT_HIT_SWITCH_TARGET", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "false", "", "", "60", "Dragon", "Physical")
    {"w4_dragon_tail_doubles_helped", W4_DRAGON_TAIL, 0, "", "", ",\"gameType\":\"Doubles\",\"targetCount\":1,\"hnsDoubles\":{\"helpingHand\":1,\"fieldAbilities\":[15],\"ruinFlags\":0,\"attackerPartnerAbility\":15,\"defenderPartnerAbility\":15,\"attackerPartnerSpecies\":68,\"defenderPartnerSpecies\":143}", 90, 0, 1.0, 0, 0},
    {"w4_dragon_tail_doubles_unbound", W4_DRAGON_TAIL, 0, "", "", ",\"gameType\":\"Doubles\",\"targetCount\":1", -1, 0, 1.0, 0, 0},
    /* The packet is validated whole before the Fairy immunity and before Dragon Rage's fixed 40. */
#define W4_DRAGON_RAGE W4_MOVE("82", "Dragon Rage", "EFFECT_FIXED_HP_DAMAGE", W4_FAM("FIXED_SINGLE_HIT_FIXED_DAMAGE"), "false", "false", "", "", "1", "Dragon", "Special")
#define W4_FAIRY "\"overrides\":{\"types\":[\"Fairy\"]},"
#define W4_DOUBLES(COUNT, PACKET) ",\"gameType\":\"Doubles\",\"targetCount\":" COUNT ",\"hnsDoubles\":" PACKET
#define W4_PACKET(HELP, FIELD, RUIN, AP, DP, ASPEC, DSPEC) \
    "{\"helpingHand\":" HELP ",\"fieldAbilities\":" FIELD ",\"ruinFlags\":" RUIN ",\"attackerPartnerAbility\":" AP \
    ",\"defenderPartnerAbility\":" DP ",\"attackerPartnerSpecies\":" ASPEC ",\"defenderPartnerSpecies\":" DSPEC "}"
#define W4_GOOD_PACKET W4_PACKET("0", "[15]", "0", "15", "15", "68", "143")
#define W4_BAD_DOUBLES(SUFFIX, COUNT, PACKET) \
    {"w4_dragon_rage_doubles_" SUFFIX, W4_DRAGON_RAGE, 0, "", "", W4_DOUBLES(COUNT, PACKET), -1, 0, 1.0, 0, 0}, \
    {"w4_dragon_tail_doubles_" SUFFIX, W4_DRAGON_TAIL, 0, "", "", W4_DOUBLES(COUNT, PACKET), -1, 0, 1.0, 0, 0}, \
    {"w4_dragon_tail_doubles_immune_" SUFFIX, W4_DRAGON_TAIL, 0, "", W4_FAIRY, W4_DOUBLES(COUNT, PACKET), -1, 0, 0.0, 0, 0}
    {"w4_dragon_rage_doubles", W4_DRAGON_RAGE, 0, "", "", W4_DOUBLES("1", W4_GOOD_PACKET), W4_FIXED(40), 0, 1.0, 0, 0},
    {"w4_dragon_tail_doubles_immune", W4_DRAGON_TAIL, 0, "", W4_FAIRY, W4_DOUBLES("1", W4_GOOD_PACKET), 0, 0, 0.0, 0, 0},
    {"w4_dragon_rage_doubles_no_partners", W4_DRAGON_RAGE, 0, "", "", W4_DOUBLES("1", W4_PACKET("0", "[15]", "0", "0", "0", "0", "0")), W4_FIXED(40), 0, 1.0, 0, 0},
    W4_BAD_DOUBLES("two_targets", "2", W4_GOOD_PACKET),
    W4_BAD_DOUBLES("no_target_count", "null", W4_GOOD_PACKET),
    W4_BAD_DOUBLES("zero_targets", "0", W4_GOOD_PACKET),
    W4_BAD_DOUBLES("array_packet", "1", "[]"),
    W4_BAD_DOUBLES("empty_packet", "1", "{}"),
    W4_BAD_DOUBLES("null_packet", "1", "null"),
    W4_BAD_DOUBLES("helping_hand", "1", W4_PACKET("8", "[15]", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("ruin_flags", "1", W4_PACKET("0", "[15]", "16", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("field_abilities_object", "1", W4_PACKET("0", "{}", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("five_field_abilities", "1", W4_PACKET("0", "[15,15,15,15,15]", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("field_ability_domain", "1", W4_PACKET("0", "[15,311]", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("partner_ability", "1", W4_PACKET("0", "[15]", "0", "-1", "15", "68", "143")),
    W4_BAD_DOUBLES("partner_air_lock_unlisted", "1", W4_PACKET("0", "[15]", "0", "15", "76", "68", "143")),
    W4_BAD_DOUBLES("absent_partner_ability", "1", W4_PACKET("0", "[15]", "0", "15", "15", "0", "143")),
    {"w4_dragon_rage_singles_with_packet", W4_DRAGON_RAGE, 0, "", "", ",\"hnsDoubles\":" W4_GOOD_PACKET, -1, 0, 1.0, 0, 0},
    W4_BAD_DOUBLES("partner_species_65535", "1", W4_PACKET("0", "[15,249]", "0", "249", "15", "65535", "143")),
    W4_BAD_DOUBLES("partner_species_1573", "1", W4_PACKET("0", "[15]", "0", "15", "15", "68", "1573")),
    W4_BAD_DOUBLES("partner_ability_unlisted", "1", W4_PACKET("0", "[15]", "0", "249", "15", "68", "143")),
    W4_BAD_DOUBLES("defender_partner_ability_unlisted", "1", W4_PACKET("0", "[15]", "0", "15", "249", "68", "143")),
    W4_BAD_DOUBLES("empty_field_abilities", "1", W4_PACKET("0", "[]", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("selected_ability_unlisted", "1", W4_PACKET("0", "[249]", "0", "249", "249", "68", "143")),
    W4_BAD_DOUBLES("listed_ability_without_holder", "1", W4_PACKET("0", "[15,76]", "0", "15", "15", "68", "143")),
    W4_BAD_DOUBLES("suppressed_partner_unlisted", "1", W4_PACKET("0", "[15]", "0", "0", "15", "68", "143")),
    /* Species 1572 is the last pinned one, and Power Spot (249) x1.3 needs its holder listed: 60 -> 78. */
    {"w4_dragon_tail_doubles_power_spot", W4_DRAGON_TAIL, 0, "", "", W4_DOUBLES("1", W4_PACKET("0", "[15,249]", "0", "249", "15", "1572", "143")), 78, 0, 1.0, 0, 0},
    {"w4_dragon_tail_doubles_suppressed_partner", W4_DRAGON_TAIL, 0, "", "", W4_DOUBLES("1", W4_PACKET("0", "[0,15]", "0", "0", "15", "68", "143")), 60, 0, 1.0, 0, 0},
    /* An ordinary hit lists every living battler too. */
#define W4_TACKLE_DOUBLES(PACKET) \
    W4_ORDINARY_TACKLE, 0, "", "", W4_DOUBLES("1", PACKET)
#define W4_ORDINARY_TACKLE "\"name\":\"Tackle\",\"hnsMoveId\":33,\"hnsMoveEffect\":\"EFFECT_HIT\",\"hnsFixedSingleHit\":true," \
    "\"hnsIsOrdinary\":true,\"hnsMakesContact\":true,\"hnsUnknownContact\":false,\"hnsUnknownPunching\":false," \
    "\"hnsUnknownSheerForce\":false,\"hnsSheerForceAffected\":false,\"hnsMoveFlags\":[],\"hnsMoveAbilityFlags\":[]," \
    "\"effectivePriority\":0,\"overrides\":{\"basePower\":40,\"type\":\"Normal\",\"category\":\"Physical\"}"
    {"w4_tackle_doubles", W4_TACKLE_DOUBLES(W4_GOOD_PACKET), 40, 0, 1.0, 0, 0},
    {"w4_tackle_doubles_unlisted_partner", W4_TACKLE_DOUBLES(W4_PACKET("0", "[15]", "0", "249", "15", "68", "143")), -1, 0, 1.0, 0, 0},
    {"w4_tackle_doubles_species", W4_TACKLE_DOUBLES(W4_PACKET("0", "[15]", "0", "15", "15", "65535", "143")), -1, 0, 1.0, 0, 0},
    /* A move ID must be an integer that names the selected move, before any family is chosen. */
    {"w4_dream_eater_string_id", W4_LIVE("\"138\"", "Dream Eater", "EFFECT_DREAM_EATER", "false", "false", "", "100", "Psychic", "Special"), 0, "", "\"status1\":-1,", "", -1, 0, 1.0, 0, 0},
    {"w4_dream_eater_string_id_asleep", W4_LIVE("\"138\"", "Dream Eater", "EFFECT_DREAM_EATER", "false", "false", "", "100", "Psychic", "Special"), 0, "", "\"status1\":2,", "", -1, 0, 1.0, 0, 0},
    {"w4_snore_string_id", W4_LIVE("\"173\"", "Snore", "EFFECT_SNORE", "false", "true", "\"soundMove\"", "50", "Normal", "Special"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_twister_doubles_string_id", W4_MOVE("\"239\"", "Twister", "EFFECT_HIT", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "false", "true", "\"windMove\"", "", "40", "Dragon", "Special"), 0, "", "", W4_DOUBLES("1", W4_GOOD_PACKET), -1, 0, 1.0, 0, 0},
    {"w4_uproar_doubles_string_id", W4_MOVE("\"253\"", "Uproar", "EFFECT_UPROAR", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "false", "false", "\"soundMove\"", "", "90", "Normal", "Special"), 0, "", "", W4_DOUBLES("1", W4_GOOD_PACKET), -1, 0, 1.0, 0, 0},
    {"w4_natural_gift_string_id", W4_MOVE("\"363\"", "Natural Gift", "EFFECT_NATURAL_GIFT", W4_ITEM_FAM, "false", "false", "", "", "1", "Fire", "Physical"), 0, W4_HELD("514", "HOLD_EFFECT_CURE_PAR"), "", "", -1, 0, 0.5, 0, 0},
    {"w4_fractional_id", W4_LIVE("138.5", "Dream Eater", "EFFECT_DREAM_EATER", "false", "false", "", "100", "Psychic", "Special"), 0, "", "\"status1\":2,", "", -1, 0, 1.0, 0, 0},
    {"w4_null_id", W4_LIVE("null", "Dream Eater", "EFFECT_DREAM_EATER", "false", "false", "", "100", "Psychic", "Special"), 0, "", "\"status1\":2,", "", -1, 0, 1.0, 0, 0},
#define W4_NO_ID(NAME, EFFECT) "\"name\":\"" NAME "\",\"hnsMoveEffect\":\"" EFFECT "\"," W4_ITEM_FAM \
    "\"hnsIsOrdinary\":false,\"hnsMoveFlags\":[],\"hnsMoveAbilityFlags\":[],\"overrides\":{\"basePower\":1,\"type\":\"Dark\",\"category\":\"Physical\"}"
    {"w4_fling_no_id", W4_NO_ID("Fling", "EFFECT_FLING"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_no_id", W4_NO_ID("Knock Off", "EFFECT_KNOCK_OFF"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_no_id", W4_NO_ID("Acrobatics", "EFFECT_ACROBATICS"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_natural_gift_no_id", W4_NO_ID("Natural Gift", "EFFECT_NATURAL_GIFT"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_fling_effect_other_name", W4_NO_ID("Tackle", "EFFECT_FLING"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w4_fling_id_of_another_move", W4_MOVE("33", "Fling", "EFFECT_HIT", W4_ITEM_FAM, "false", "false", "", "", "1", "Dark", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    /* An Ability Shield flag needs the held item, and Magic Room and Embargo turn it off. */
#define W4_FORGED_SHIELD "\"hnsAbilityShield\":true,"
#define W4_BREAKER W4_ABILITY("104", "Mold Breaker")
    {"w4_storm_throw_shield_no_item", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR W4_FORGED_SHIELD, "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_shield_other_item", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH") W4_FORGED_SHIELD, "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_shield_magic_room", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR W4_SUPPRESSED("758") W4_FORGED_SHIELD, W4_MAGIC_ROOM, -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_shield_embargo", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR W4_SUPPRESSED("758") "\"hnsEmbargo\":true," W4_FORGED_SHIELD, "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_shield_denied", W4_STORM_THROW, 1, W4_BREAKER, W4_ARMOR W4_HELD("758", "HOLD_EFFECT_ABILITY_SHIELD"), "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_shield_suppressed", W4_STORM_THROW, 1, W4_BREAKER, W4_ARMOR W4_SUPPRESSED("758") "\"hnsEmbargo\":true,", "", 60, 1, 1.0, 0, 0},
    {"w4_tackle_shield_no_item", W4_ORDINARY_TACKLE, 0, W4_BREAKER, W4_ARMOR W4_FORGED_SHIELD, "", -1, 0, 1.0, 0, 0},
    /* Magic Room or Embargo denies the flag even when an ordinary hit omits the raw item. Fur Coat
     * (169) doubles Defense, so Mold Breaker's 40 BP hit and a shielded one differ. */
#define W4_FUR_COAT W4_ABILITY("169", "Fur Coat")
#define W4_NO_RAW_ITEM "\"hnsRawItemId\":0,"
    {"w4_tackle_fur_coat_no_raw_item", W4_ORDINARY_TACKLE, 0, W4_BREAKER, W4_FUR_COAT, "", 40, 0, 1.0, 0, 0, W4_NO_RAW_ITEM},
    {"w4_tackle_fur_coat_shield_magic_room", W4_ORDINARY_TACKLE, 0, W4_BREAKER, W4_FUR_COAT W4_FORGED_SHIELD, W4_MAGIC_ROOM, -1, 0, 1.0, 0, 0, W4_NO_RAW_ITEM},
    {"w4_tackle_fur_coat_shield_embargo", W4_ORDINARY_TACKLE, 0, W4_BREAKER, W4_FUR_COAT W4_FORGED_SHIELD "\"hnsEmbargo\":true,", "", -1, 0, 1.0, 0, 0, W4_NO_RAW_ITEM},
    /* The Klutz name and its numeric ID must agree in both directions. */
    {"w4_fling_klutz_name_other_id", W4_FLING, 0, W4_ABILITY("15", "Klutz") W4_HELD("484", "HOLD_EFFECT_IRON_BALL"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_fling_klutz_id_other_name", W4_FLING, 0, W4_ABILITY("103", "Insomnia") W4_HELD("484", "HOLD_EFFECT_IRON_BALL"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_acrobatics_klutz_name_other_id", W4_ACROBATICS, 0, W4_ABILITY("15", "Klutz") W4_GEM("348", "\"FLYING\"", "30"), "", "", -1, 0, 1.0, 0, 0},
    {"w4_knock_off_defender_klutz_name_other_id", W4_KNOCK_OFF, 0, "", W4_ABILITY("15", "Klutz") W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "", -1, 0, 1.0, 0, 0},
    /* ID-specific modifiers need the ID and the name to agree: Stomp (23) doubles against Minimize, and
     * neither its ID on Tackle nor its name on another ID may gain or lose that x2. */
#define W4_ORDINARY(ID, NAME, BP) "\"name\":\"" NAME "\"," ID "\"hnsMoveEffect\":\"EFFECT_HIT\",\"hnsFixedSingleHit\":true," \
    "\"hnsIsOrdinary\":true,\"hnsMakesContact\":true,\"hnsUnknownContact\":false,\"hnsUnknownPunching\":false," \
    "\"hnsUnknownSheerForce\":false,\"hnsSheerForceAffected\":false,\"hnsMoveFlags\":[],\"hnsMoveAbilityFlags\":[]," \
    "\"effectivePriority\":0,\"overrides\":{\"basePower\":" BP ",\"type\":\"Normal\",\"category\":\"Physical\"}"
#define W4_ID(ID) "\"hnsMoveId\":" ID ","
#define W4_MINIMIZED "\"hnsMinimize\":true,"
    {"w4_tackle_minimized", W4_ORDINARY(W4_ID("33"), "Tackle", "40"), 0, "", W4_MINIMIZED, "", 40, 0, 1.0, 0, 0},
    {"w4_stomp_minimized", W4_ORDINARY(W4_ID("23"), "Stomp", "65"), 0, "", W4_MINIMIZED, "", 65, 0, 1.0, 0, 8192},
    {"w4_stomp_unminimized", W4_ORDINARY(W4_ID("23"), "Stomp", "65"), 0, "", "", "", 65, 0, 1.0, 0, 0},
#define W4_BAD_TACKLE_ID(SUFFIX, ID) \
    {"w4_tackle_" SUFFIX, W4_ORDINARY(ID, "Tackle", "40"), 0, "", W4_MINIMIZED, "", -1, 0, 1.0, 0, 0}
    /* The whole catalogue is checked, not only the IDs the engine reads: Pound (1) and Water Gun (55) are
     * ordinary moves. w4_tackle_minimized is the same request with Tackle's own ID (33). */
    W4_BAD_TACKLE_ID("pound_id", W4_ID("1")), W4_BAD_TACKLE_ID("water_gun_id", W4_ID("55")),
    {"w4_pound_id", W4_ORDINARY(W4_ID("1"), "Pound", "40"), 0, "", "", "", 40, 0, 1.0, 0, 0},
    {"w4_unknown_name_tackle_id", W4_ORDINARY(W4_ID("33"), "NotAMove", "40"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    W4_BAD_TACKLE_ID("stomp_id", W4_ID("23")), W4_BAD_TACKLE_ID("body_slam_id", W4_ID("34")),
    W4_BAD_TACKLE_ID("dragon_rush_id", W4_ID("407")), W4_BAD_TACKLE_ID("heavy_slam_id", W4_ID("484")),
    W4_BAD_TACKLE_ID("heat_crash_id", W4_ID("535")), W4_BAD_TACKLE_ID("steamroller_id", W4_ID("537")),
    W4_BAD_TACKLE_ID("supercell_slam_id", W4_ID("844")), W4_BAD_TACKLE_ID("earthquake_id", W4_ID("89")),
    W4_BAD_TACKLE_ID("missing_id", ""), W4_BAD_TACKLE_ID("null_id", W4_ID("null")),
    W4_BAD_TACKLE_ID("zero_id", W4_ID("0")), W4_BAD_TACKLE_ID("negative_id", W4_ID("-23")),
    W4_BAD_TACKLE_ID("id_935", W4_ID("935")), W4_BAD_TACKLE_ID("id_65535", W4_ID("65535")),
    {"w4_stomp_tackle_id", W4_ORDINARY(W4_ID("33"), "Stomp", "65"), 0, "", W4_MINIMIZED, "", -1, 0, 1.0, 0, 0},
    {"w4_stomp_missing_id", W4_ORDINARY("", "Stomp", "65"), 0, "", W4_MINIMIZED, "", -1, 0, 1.0, 0, 0},
    /* An active Ability Shield hold effect cannot override the flag, the raw item or its suppressors.
     * Mold Breaker ignores Shell Armor, so the genuine unshielded crit stands. */
#define W4_SHIELD_EFFECT "\"hnsHoldEffectState\":\"ACTIVE_EXACT\",\"hnsEffectiveHoldEffect\":\"HOLD_EFFECT_ABILITY_SHIELD\","
#define W4_TACKLE_ARMOR(SUFFIX, CRIT, DEFENDER, FIELD, BP) \
    {"w4_tackle_armor_" SUFFIX, W4_ORDINARY_TACKLE, CRIT, W4_BREAKER, W4_ARMOR DEFENDER, FIELD, BP, 0, 1.0, 0, 0}
    W4_TACKLE_ARMOR("unshielded", 1, "", "", 40),
    W4_TACKLE_ARMOR("effect_no_item", 1, W4_SHIELD_EFFECT, "", -1),
    W4_TACKLE_ARMOR("effect_no_item_true_flag", 1, W4_SHIELD_EFFECT W4_FORGED_SHIELD, "", -1),
    W4_TACKLE_ARMOR("effect_other_item", 1, "\"hnsRawItemId\":481," W4_SHIELD_EFFECT, "", -1),
    W4_TACKLE_ARMOR("effect_false_flag", 1, "\"hnsRawItemId\":758," W4_SHIELD_EFFECT, "", -1),
    W4_TACKLE_ARMOR("effect_magic_room", 1, "\"hnsRawItemId\":758," W4_SHIELD_EFFECT, W4_MAGIC_ROOM, -1),
    W4_TACKLE_ARMOR("effect_embargo", 1, "\"hnsRawItemId\":758,\"hnsEmbargo\":true," W4_SHIELD_EFFECT, "", -1),
    W4_TACKLE_ARMOR("effect_no_flag", 1, "\"hnsAbilityShield\":null," W4_SHIELD_EFFECT, "", -1),
    {"w4_storm_throw_effect_no_item", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR W4_SHIELD_EFFECT, "", -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_effect_magic_room", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR "\"hnsRawItemId\":758," W4_SHIELD_EFFECT, W4_MAGIC_ROOM, -1, 1, 1.0, 0, 0},
    {"w4_storm_throw_effect_embargo", W4_STORM_THROW, 0, W4_BREAKER, W4_ARMOR "\"hnsRawItemId\":758,\"hnsEmbargo\":true," W4_SHIELD_EFFECT, "", -1, 1, 1.0, 0, 0},
    /* The Wave 4 situational moves need matching ability names and IDs too, on both sides. */
#define W4_FOCUS_PUNCH W4_MOVE("264", "Focus Punch", "EFFECT_FOCUS_PUNCH", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "true", "false", "", "\"punchingMove\"", "150", "Fighting", "Physical")
#define W4_FORGED_ABILITY(SUFFIX, MOVE, STAB, EFF, NAME) \
    {"w4_" SUFFIX "_attacker_ability", MOVE, 0, W4_ABILITY("15", NAME), "", "", -1, STAB, EFF, 0, 0}, \
    {"w4_" SUFFIX "_attacker_ability_no_id", MOVE, 0, "\"ability\":\"" NAME "\",\"hnsEffectiveAbilityId\":null,", "", "", -1, STAB, EFF, 0, 0}, \
    {"w4_" SUFFIX "_defender_ability", MOVE, 0, "", W4_ABILITY("15", "Fur Coat"), "", -1, STAB, EFF, 0, 0}
    W4_FORGED_ABILITY("focus_punch", W4_FOCUS_PUNCH, 1, 1.0, "Huge Power"),
    W4_FORGED_ABILITY("future_sight", W4_FUTURE("248", "Future Sight", "120", "Psychic"), 0, 1.0, "Adaptability"),
    W4_FORGED_ABILITY("doom_desire", W4_FUTURE("353", "Doom Desire", "140", "Steel"), 0, 0.5, "Steelworker"),
    /* A neutralized selected ability still leaves every listed ability needing a living holder. */
#define W4_CEASELESS W4_MOVE("773", "Ceaseless Edge", "EFFECT_CEASELESS_EDGE", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "true", "", "\"slicingMove\"", "65", "Dark", "Physical")
#define W4_GASTRO "\"hnsGastroAcid\":true,"
#define W4_NEUTRAL "\"ability\":\"(other)\",\"hnsEffectiveAbilityId\":0,"
#define W4_CEASELESS_FIELD(SUFFIX, ATTACKER, DEFENDER, FIELD, AP, BP) \
    {"w4_ceaseless_doubles_" SUFFIX, W4_CEASELESS, 0, ATTACKER, DEFENDER, W4_DOUBLES("1", W4_PACKET("1", FIELD, "0", AP, "15", "68", "143")), BP, 0, 1.0, 0, 0}
    /* Helping Hand: 65 * 1.5 = 97.5 rounds half-down to 97. */
    W4_CEASELESS_FIELD("gastro", "", W4_GASTRO, "[0,15]", "15", 97),
    W4_CEASELESS_FIELD("gastro_zero_id", "", W4_NEUTRAL W4_GASTRO, "[0,15]", "15", 97),
    W4_CEASELESS_FIELD("neutralized", "", W4_NEUTRAL, "[0,15]", "15", 97),
    W4_CEASELESS_FIELD("gastro_dark_aura", "", W4_GASTRO, "[0,15,186]", "15", -1),
    W4_CEASELESS_FIELD("gastro_zero_id_dark_aura", "", W4_NEUTRAL W4_GASTRO, "[0,15,186]", "15", -1),
    W4_CEASELESS_FIELD("neutralized_dark_aura", "", W4_NEUTRAL, "[0,15,186]", "15", -1),
    W4_CEASELESS_FIELD("attacker_gastro_dark_aura", W4_GASTRO, "", "[0,15,186]", "15", -1),
    W4_CEASELESS_FIELD("both_gastro_dark_aura", W4_GASTRO, W4_GASTRO, "[0,15,186]", "15", -1),
    W4_CEASELESS_FIELD("gastro_unlisted_zero", "", W4_GASTRO, "[15]", "15", -1),
    /* An ability the boundary ignored has no ID: it may account for one entry, never an engine-read one. */
#define W4_IGNORED "\"ability\":\"(other)\",\"hnsEffectiveAbilityId\":null,"
    W4_CEASELESS_FIELD("ignored", W4_IGNORED, "", "[15,22]", "15", 97),
    W4_CEASELESS_FIELD("ignored_two_unheld", W4_IGNORED, "", "[15,22,30]", "15", -1),
    W4_CEASELESS_FIELD("ignored_dark_aura", W4_IGNORED, "", "[15,186]", "15", -1),
    /* A selected battler without an ID must be one the boundary ignored, not a named ability it hides. */
    W4_CEASELESS_FIELD("named_without_id", "\"ability\":\"Dark Aura\",\"hnsEffectiveAbilityId\":null,", "", "[15]", "15", -1),
    /* An ordinary hit may not abridge the list, whichever abilities it leaves out. */
    {"w4_tackle_doubles_empty_neutral_partners", W4_TACKLE_DOUBLES(W4_PACKET("0", "[]", "0", "15", "15", "68", "143")), -1, 0, 1.0, 0, 0},
#define W4_HIDDEN_PARTNER(SUFFIX, FIELD, AP, DP) \
    {"w4_tackle_doubles_hidden_" SUFFIX, W4_TACKLE_DOUBLES(W4_PACKET("0", FIELD, "0", AP, DP, "68", "143")), -1, 0, 1.0, 0, 0}
    W4_HIDDEN_PARTNER("power_spot", "[]", "249", "15"), W4_HIDDEN_PARTNER("battery", "[]", "217", "15"),
    W4_HIDDEN_PARTNER("steely_spirit", "[]", "252", "15"), W4_HIDDEN_PARTNER("plus", "[]", "57", "15"),
    W4_HIDDEN_PARTNER("minus", "[]", "58", "15"), W4_HIDDEN_PARTNER("flower_gift", "[]", "122", "15"),
    W4_HIDDEN_PARTNER("friend_guard", "[]", "15", "132"), W4_HIDDEN_PARTNER("dark_aura", "[]", "186", "15"),
    W4_HIDDEN_PARTNER("power_spot_beside_aura", "[186]", "249", "186"),
    W4_HIDDEN_PARTNER("aura_without_holder", "[186]", "15", "15"),
    /* Omitting both Embargo operands does not excuse an abridged list. */
#define W4_NO_EMBARGO "\"hnsEmbargo\":false,"
    {"w4_tackle_doubles_no_embargo_hidden_power_spot", W4_TACKLE_DOUBLES(W4_PACKET("0", "[]", "0", "249", "15", "68", "143")), -1, 0, 1.0, 0, 0, W4_NO_EMBARGO},
    {"w4_tackle_doubles_no_embargo_selected_unlisted", W4_TACKLE_DOUBLES(W4_PACKET("0", "[249]", "0", "249", "249", "68", "143")), -1, 0, 1.0, 0, 0, W4_NO_EMBARGO},
    {"w4_tackle_doubles_no_embargo_power_spot", W4_TACKLE_DOUBLES(W4_PACKET("0", "[15,249]", "0", "249", "15", "68", "143")), 52, 0, 1.0, 0, 0, W4_NO_EMBARGO},
    {"w4_tackle_doubles_power_spot", W4_TACKLE_DOUBLES(W4_PACKET("0", "[15,249]", "0", "249", "15", "68", "143")), 52, 0, 1.0, 0, 0},
    /* Every item-dependent, always-crit and live-condition family refuses Doubles. */
    {"w4_knock_off_doubles", W4_KNOCK_OFF, 0, "", "", ",\"gameType\":\"Doubles\"", -1, 0, 1.0, 0, 0},
    {"w4_weather_ball_doubles", W4_WEATHER_BALL("Normal"), 0, "", "", ",\"gameType\":\"Doubles\"", -1, 0, 1.0, 0, 0},
    {"w4_storm_throw_substitute", W4_CRIT("480", "Storm Throw", "true", "", "60", "Fighting"), 1, "", "\"hnsSubstitute\":true,", "", -1, 1, 1.0, 0, 0},

    /* Wave 5 one-hit KO moves: the target's current HP (200), or an exact zero that no accuracy roll can
     * change (DoesOHKOMoveMissTarget, src/battle_util.c:10583). fixed_damage_evidence.py runs the pinned C. */
#define W5_OHKO(ID, NAME, CONTACT, TYPE, CAT) \
    W4_MOVE(ID, NAME, "EFFECT_OHKO", W4_FAM("FIXED_SINGLE_HIT_FIXED_DAMAGE"), CONTACT, "false", "", "", "1", TYPE, CAT)
#define W5_GUILLOTINE W5_OHKO("12", "Guillotine", "true", "Normal", "Physical")
#define W5_FISSURE W5_OHKO("90", "Fissure", "false", "Ground", "Physical")
#define W5_SHEER_COLD W5_OHKO("329", "Sheer Cold", "false", "Ice", "Special")
#define W5_TYPES(TYPE) "\"overrides\":{\"types\":[\"" TYPE "\"]},"
#define W5_STURDY W4_ABILITY("5", "Sturdy")
    {"w5_guillotine", W5_GUILLOTINE, 0, "", "", "", W4_FIXED(200), 0, 1.0, 0, 0},
    {"w5_horn_drill_wounded", W5_OHKO("32", "Horn Drill", "true", "Normal", "Physical"), 0, "", "\"hpAtHit\":137,", "", W4_FIXED(137), 0, 1.0, 0, 0},
    {"w5_fissure", W5_FISSURE, 0, "", "", "", W4_FIXED(200), 0, 1.0, 0, 0},
    {"w5_sheer_cold", W5_SHEER_COLD, 0, "", "", "", W4_FIXED(200), 0, 1.0, 0, 0},
    {"w5_fissure_higher_level_target", W5_FISSURE, 0, "", "\"level\":51,", "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_sturdy", W5_FISSURE, 0, "", W5_STURDY, "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_sturdy_mold_breaker", W5_FISSURE, 0, W4_ABILITY("104", "Mold Breaker"), W5_STURDY, "", W4_FIXED(200), 0, 1.0, 0, 0},
    {"w5_fissure_sturdy_mold_breaker_shield", W5_FISSURE, 0, W4_ABILITY("104", "Mold Breaker"), W5_STURDY W4_SHIELD, "", 0, 0, 1.0, 0, 0},
    {"w5_guillotine_ghost", W5_GUILLOTINE, 0, "", W5_TYPES("Ghost"), "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_flying", W5_FISSURE, 0, "", W5_TYPES("Flying"), "", 0, 0, 1.0, 0, 0},
    {"w5_sheer_cold_ice", W5_SHEER_COLD, 0, "", W5_TYPES("Ice"), "", 0, 0, 1.0, 0, 0},
    /* Iron Ball removes only the Flying immunity (src/battle_util.c:8410), never the level or Sturdy check. */
#define W5_GROUNDED W5_TYPES("Flying") W4_HELD("484", "HOLD_EFFECT_IRON_BALL")
    {"w5_fissure_iron_ball_higher_level", W5_FISSURE, 0, "", W5_GROUNDED "\"level\":51,", "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_iron_ball_sturdy", W5_FISSURE, 0, "", W5_GROUNDED W5_STURDY, "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_iron_ball_higher_level_sturdy", W5_FISSURE, 0, "", W5_GROUNDED W5_STURDY "\"level\":51,", "", 0, 0, 1.0, 0, 0},
    {"w5_fissure_iron_ball", W5_FISSURE, 0, "", W5_GROUNDED, "", W4_FIXED(200), 0, 1.0, 0, 0},
    {"w5_fissure_forged_id", W5_OHKO("89", "Fissure", "false", "Ground", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w5_fissure_level_out_of_domain", W5_FISSURE, 0, "", "\"level\":101,", "", -1, 0, 1.0, 0, 0},
    {"w5_fissure_hp_unread", W5_FISSURE, 0, "", "\"hpAtHit\":null,", "", -1, 0, 1.0, 0, 0},
    /* An unread level is never level 50. */
    {"w5_fissure_target_level_null", W5_FISSURE, 0, "", "\"level\":null,", "", -1, 0, 1.0, 0, 0},
    {"w5_fissure_target_level_zero", W5_FISSURE, 0, "", "\"level\":0,", "", -1, 0, 1.0, 0, 0},
    {"w5_fissure_level_absent", W5_FISSURE, 0, "", "", "", -1, 0, 1.0, 0, 0, "\"level\":50,"},
#define W5_PSYWAVE \
    W4_MOVE("149", "Psywave", "EFFECT_PSYWAVE", W4_FAM("FIXED_SINGLE_HIT_FIXED_DAMAGE"), "false", "false", "", "", "1", "Psychic", "Special")
    {"w5_psywave_level_null", W5_PSYWAVE, 0, "\"level\":null,", "", "", -1, 0, 1.0, 0, 0},
    {"w5_psywave_level_zero", W5_PSYWAVE, 0, "\"level\":0,", "", "", -1, 0, 1.0, 0, 0},
    {"w5_psywave_level_absent", W5_PSYWAVE, 0, "", "", "", -1, 0, 1.0, 0, 0, "\"level\":50,"},
    {"w5_guillotine_live_max_invalid", W5_GUILLOTINE, 0, "", "\"maxHpAtHit\":199,", "", -1, 0, 1.0, 0, 0},
    {"w5_guillotine_no_guard", W5_GUILLOTINE, 0, "", W4_ABILITY("99", "No Guard"), "", W4_FIXED(200), 0, 1.0, 0, 0},
    /* ---- Wave 6 ---- */
    /* Counter powers (src/battle_util.c CalcMoveBasePower): resolved by the boundary, domain-checked here. */
#define W6_LIVE(ID, NAME, EFFECT, CONTACT, FLAGS, AFLAGS, BP, TYPE, CAT) \
    W4_MOVE(ID, NAME, EFFECT, W4_FAM("FIXED_SINGLE_HIT_LIVE_CONDITION"), CONTACT, "false", FLAGS, AFLAGS, BP, TYPE, CAT)
#define W6_FURY_CUTTER(BP) W6_LIVE("210", "Fury Cutter", "EFFECT_FURY_CUTTER", "true", "", "\"slicingMove\"", BP, "Bug", "Physical")
#define W6_SPIT_UP(BP) W6_LIVE("255", "Spit Up", "EFFECT_SPIT_UP", "false", "", "", BP, "Normal", "Special")
#define W6_ECHOED_VOICE(BP) W6_LIVE("497", "Echoed Voice", "EFFECT_ECHOED_VOICE", "false", "\"soundMove\"", "", BP, "Normal", "Special")
#define W6_RAGE_FIST(BP) W6_LIVE("815", "Rage Fist", "EFFECT_RAGE_FIST", "true", "", "\"punchingMove\"", BP, "Ghost", "Physical")
#define W6_RETALIATE W6_LIVE("514", "Retaliate", "EFFECT_RETALIATE", "true", "", "", "70", "Normal", "Physical")
#define W6_TANTRUM W6_LIVE("661", "Stomping Tantrum", "EFFECT_STOMPING_TANTRUM", "true", "", "", "75", "Ground", "Physical")
#define W6_TEMPER_FLARE W6_LIVE("843", "Temper Flare", "EFFECT_STOMPING_TANTRUM", "true", "", "", "75", "Fire", "Physical")
#define W6_TECHNICIAN W4_ABILITY("101", "Technician")
    {"w6_fury_cutter_40", W6_FURY_CUTTER("40"), 0, "", "", "", 40, 0, 1.0, 0, 0},
    {"w6_fury_cutter_160", W6_FURY_CUTTER("160"), 0, "", "", "", 160, 0, 1.0, 0, 0},
    {"w6_fury_cutter_technician", W6_FURY_CUTTER("40"), 0, W6_TECHNICIAN, "", "", 60, 0, 1.0, 0, 0},
    {"w6_fury_cutter_technician_80", W6_FURY_CUTTER("80"), 0, W6_TECHNICIAN, "", "", 80, 0, 1.0, 0, 0},
    {"w6_fury_cutter_120", W6_FURY_CUTTER("120"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_fury_cutter_transformed", W6_FURY_CUTTER("40"), 0, "\"hnsTransformed\":true,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_spit_up_empty", W6_SPIT_UP("0"), 0, "", "", "", 0, 0, 1.0, 0, 0},
    {"w6_spit_up_300", W6_SPIT_UP("300"), 0, "", "", "", 300, 0, 1.0, 0, 0},
    {"w6_spit_up_placeholder", W6_SPIT_UP("1"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_spit_up_400", W6_SPIT_UP("400"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_echoed_voice_200", W6_ECHOED_VOICE("200"), 0, "", "", "", 200, 0, 1.0, 0, 0},
    {"w6_echoed_voice_soundproof", W6_ECHOED_VOICE("40"), 0, "", W4_ABILITY("43", "Soundproof"), "", 0, 0, 1.0, 0, 0},
    {"w6_echoed_voice_240", W6_ECHOED_VOICE("240"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_rage_fist_50", W6_RAGE_FIST("50"), 0, "", "", "", 50, 0, 1.0, 0, 0},
    {"w6_rage_fist_200", W6_RAGE_FIST("200"), 0, "", "", "", 200, 0, 1.0, 0, 0},
    {"w6_rage_fist_350", W6_RAGE_FIST("350"), 0, "", "", "", 350, 0, 1.0, 0, 0},
    {"w6_rage_fist_normal_immune", W6_RAGE_FIST("50"), 0, "", W5_TYPES("Normal"), "", 0, 0, 0.0, 0, 0},
    {"w6_rage_fist_400", W6_RAGE_FIST("400"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_rage_fist_75", W6_RAGE_FIST("75"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    /* Doubled while the observed timer is 1; an unread or impossible timer refuses. */
    {"w6_retaliate_0", W6_RETALIATE, 0, "\"hnsRetaliateTimer\":0,", "", "", 70, 0, 1.0, 0, 0},
    {"w6_retaliate_1", W6_RETALIATE, 0, "\"hnsRetaliateTimer\":1,", "", "", 140, 0, 1.0, 0, 0},
    {"w6_retaliate_unread", W6_RETALIATE, 0, "", "", "", -1, 0, 1.0, 0, 0},
    {"w6_retaliate_2", W6_RETALIATE, 0, "\"hnsRetaliateTimer\":2,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_retaliate_other_timer", W6_RETALIATE, 0, "\"hnsStompingTantrumTimer\":1,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_stomping_tantrum_0", W6_TANTRUM, 0, "\"hnsStompingTantrumTimer\":0,", "", "", 75, 0, 1.0, 0, 0},
    {"w6_stomping_tantrum_1", W6_TANTRUM, 0, "\"hnsStompingTantrumTimer\":1,", "", "", 150, 0, 1.0, 0, 0},
    {"w6_stomping_tantrum_unread", W6_TANTRUM, 0, "\"hnsStompingTantrumTimer\":null,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_temper_flare_1", W6_TEMPER_FLARE, 0, "\"hnsStompingTantrumTimer\":1,", "", "", 150, 0, 0.5, 0, 0},
    /* Lash Out's flag is cleared every turn, so the menu always shows the undoubled hit. */
    {"w6_lash_out", W4_MOVE("736", "Lash Out", "EFFECT_LASH_OUT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "true", "false", "", "", "75", "Dark", "Physical"), 0, "", "", "", 75, 0, 1.0, 0, 0},
    {"w6_lash_out_doubled_claim", W4_MOVE("736", "Lash Out", "EFFECT_LASH_OUT", W4_FAM("FIXED_SINGLE_HIT_SITUATIONAL"), "true", "false", "", "", "150", "Dark", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0},
    /* Ordinary hits followed by a post-damage effect. */
    {"w6_thief", W4_MOVE("168", "Thief", "EFFECT_STEAL_ITEM", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "false", "", "", "60", "Dark", "Physical"), 0, "", "", "", 60, 0, 1.0, 0, 0},
    {"w6_chloroblast", W4_MOVE("763", "Chloroblast", "EFFECT_CHLOROBLAST", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "false", "false", "", "", "150", "Grass", "Special"), 0, "", "", "", 150, 0, 2.0, 0, 0},
    /* Reckless covers EFFECT_RECOIL and EFFECT_RECOIL_IF_MISS only. */
    {"w6_chloroblast_reckless", W4_MOVE("763", "Chloroblast", "EFFECT_CHLOROBLAST", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "false", "false", "", "", "150", "Grass", "Special"), 0, W4_ABILITY("120", "Reckless"), "", "", 150, 0, 2.0, 0, 0},
    /* Both are Singles-only, even with the complete partner packet that admits Dragon Tail (w4_dragon_tail_doubles_helped). */
    {"w6_thief_doubles", W4_MOVE("168", "Thief", "EFFECT_STEAL_ITEM", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "false", "", "", "60", "Dark", "Physical"), 0, "", "", W4_DOUBLES("1", W4_GOOD_PACKET), -1, 0, 1.0, 0, 0},
    {"w6_chloroblast_doubles", W4_MOVE("763", "Chloroblast", "EFFECT_CHLOROBLAST", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "false", "false", "", "", "150", "Grass", "Special"), 0, "", "", W4_DOUBLES("1", W4_GOOD_PACKET), -1, 0, 2.0, 0, 0},
    /* Poltergeist hits only a target whose raw item slot is filled. */
#define W6_POLTERGEIST W4_MOVE("737", "Poltergeist", "EFFECT_POLTERGEIST", W4_ITEM_FAM, "false", "false", "", "", "110", "Ghost", "Physical")
    {"w6_poltergeist_item", W6_POLTERGEIST, 0, "", W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "", 110, 0, 1.0, 0, 0},
    {"w6_poltergeist_suppressed_item", W6_POLTERGEIST, 0, "", W4_SUPPRESSED("481") "\"hnsEmbargo\":true,", "", 110, 0, 1.0, 0, 0},
    {"w6_poltergeist_empty", W6_POLTERGEIST, 0, "", "", "", 0, 0, 1.0, 0, 0},
    {"w6_poltergeist_unread", W6_POLTERGEIST, 0, "", "\"hnsRawItemId\":null,", "", -1, 0, 1.0, 0, 0},
    /* Item-typed moves: Flame Plate (250) makes Judgment Fire and boosts it by 20%. */
#define W6_JUDGMENT(TYPE) W4_MOVE("449", "Judgment", "EFFECT_CHANGE_TYPE_ON_ITEM", W4_ITEM_FAM, "false", "false", "", "", "100", TYPE, "Special")
#define W6_FLAME_PLATE W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Fire\",\"hnsHoldEffectParam\":20,"
    {"w6_judgment_empty", W6_JUDGMENT("Normal"), 0, "", "", "", 100, 0, 1.0, 0, 0},
    {"w6_judgment_flame_plate", W6_JUDGMENT("Fire"), 0, W6_FLAME_PLATE, "", "", 120, 0, 0.5, 0, 0},
    /* The boost operands must be the pinned Plate's own. */
    {"w6_judgment_plate_no_item_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsHoldEffectParam\":20,", "", "", -1, 0, 0.5, 0, 0},
    {"w6_judgment_plate_no_boost", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Fire\",", "", "", -1, 0, 0.5, 0, 0},
    {"w6_judgment_plate_boost_100", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Fire\",\"hnsHoldEffectParam\":100,", "", "", -1, 0, 0.5, 0, 0},
    {"w6_judgment_plate_other_item_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Water\",\"hnsHoldEffectParam\":20,", "", "", -1, 0, 0.5, 0, 0},
    {"w6_judgment_plate_forged_type", W6_JUDGMENT("Normal"), 0, W6_FLAME_PLATE, "", "", -1, 0, 1.0, 0, 0},
    /* Neutral and immune targets: the operands are checked before any immunity, and never coerced. */
#define W6_FLASH_FIRE W4_ABILITY("18", "Flash Fire")
    {"w6_judgment_plate_neutral", W6_JUDGMENT("Fire"), 0, W6_FLAME_PLATE, W5_TYPES("Normal"), "", 120, 0, 1.0, 0, 0},
    {"w6_judgment_plate_app_casing", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"FIRE\",\"hnsHoldEffectParam\":20,", W5_TYPES("Normal"), "", 120, 0, 1.0, 0, 0},
    {"w6_judgment_plate_flash_fire", W6_JUDGMENT("Fire"), 0, W6_FLAME_PLATE, W6_FLASH_FIRE, "", 0, 0, 0.0, 0, 0},
    {"w6_judgment_plate_array_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":[\"Fire\"],\"hnsHoldEffectParam\":20,", W5_TYPES("Normal"), "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_object_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":{},\"hnsHoldEffectParam\":20,", W5_TYPES("Normal"), "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_number_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":10,\"hnsHoldEffectParam\":20,", W5_TYPES("Normal"), "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_null_type", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":null,\"hnsHoldEffectParam\":20,", W5_TYPES("Normal"), "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_array_type_flash_fire", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":[\"Fire\"],\"hnsHoldEffectParam\":20,", W6_FLASH_FIRE, "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_no_type_flash_fire", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsHoldEffectParam\":20,", W6_FLASH_FIRE, "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_boost_100_flash_fire", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Fire\",\"hnsHoldEffectParam\":100,", W6_FLASH_FIRE, "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_string_boost", W6_JUDGMENT("Fire"), 0, W4_HELD("250", "HOLD_EFFECT_PLATE") "\"hnsItemType\":\"Fire\",\"hnsHoldEffectParam\":\"20\",", W5_TYPES("Normal"), "", -1, 0, 1.0, 0, 0},
    /* The pinned field word has twelve bits and at most one terrain, whatever the move reads from it. */
    {"w6_judgment_negative_field", W6_JUDGMENT("Normal"), 0, "", "", ",\"hnsFieldStatuses\":-1", -1, 0, 1.0, 0, 0},
    {"w6_judgment_unknown_bit_field", W6_JUDGMENT("Normal"), 0, "", "", ",\"hnsFieldStatuses\":4096", -1, 0, 1.0, 0, 0},
    {"w6_judgment_two_terrains_field", W6_JUDGMENT("Normal"), 0, "", "", ",\"hnsFieldStatuses\":320", -1, 0, 1.0, 0, 0},
    {"w6_judgment_past_u32_field", W6_JUDGMENT("Normal"), 0, "", "", ",\"hnsFieldStatuses\":4294967296", -1, 0, 1.0, 0, 0},
    {"w6_judgment_unread_field", W6_JUDGMENT("Normal"), 0, "", "", ",\"hnsFieldStatuses\":null", -1, 0, 1.0, 0, 0},
    {"w6_poltergeist_unread_field", W6_POLTERGEIST, 0, "", W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), ",\"hnsFieldStatuses\":null", -1, 0, 1.0, 0, 0},
    {"w6_thief_two_terrains", W4_MOVE("168", "Thief", "EFFECT_STEAL_ITEM", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "false", "", "", "60", "Dark", "Physical"), 0, "", "", ",\"hnsFieldStatuses\":320", -1, 0, 1.0, 0, 0},
    /* Glaive Rush on the target doubles any move and is not modelled. */
    {"w6_thief_glaive_rush", W4_MOVE("168", "Thief", "EFFECT_STEAL_ITEM", W4_FAM("FIXED_SINGLE_HIT_POST_DAMAGE_EFFECT"), "true", "false", "", "", "60", "Dark", "Physical"), 0, "", "\"hnsGlaiveRush\":true,", "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_glaive_rush", W6_JUDGMENT("Normal"), 0, "", "\"hnsGlaiveRush\":true,", "", -1, 0, 1.0, 0, 0},
    {"w6_judgment_plate_embargo", W6_JUDGMENT("Normal"), 0, W4_SUPPRESSED("250") "\"hnsEmbargo\":true,", "", "", 100, 0, 1.0, 0, 0},
    {"w6_judgment_ordinary_item", W6_JUDGMENT("Normal"), 0, W4_HELD("481", "HOLD_EFFECT_FOCUS_SASH"), "", "", 100, 0, 1.0, 0, 0},
    {"w6_judgment_unread_item", W6_JUDGMENT("Normal"), 0, "\"hnsRawItemId\":null,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_techno_blast_empty", W4_MOVE("546", "Techno Blast", "EFFECT_CHANGE_TYPE_ON_ITEM", W4_ITEM_FAM, "false", "false", "", "", "120", "Normal", "Special"), 0, "", "", "", 120, 0, 1.0, 0, 0},
    {"w6_multi_attack_empty", W4_MOVE("672", "Multi-Attack", "EFFECT_CHANGE_TYPE_ON_ITEM", W4_ITEM_FAM, "true", "false", "", "", "120", "Normal", "Physical"), 0, "", "", "", 120, 0, 1.0, 0, 0},
    /* No usable item: BattleScript_ButItFailed, so exactly no damage. An unread item still refuses. */
    {"w6_natural_gift_empty", W4_GIFT("Normal"), 0, "", "", "", 0, 0, 1.0, 0, 0},
    {"w6_natural_gift_magic_room", W4_GIFT("Fire"), 0, W4_SUPPRESSED("514"), W4_SUPPRESSED("0"), W4_MAGIC_ROOM, 0, 0, 0.5, 0, 0},
    /* The raw berry sets the type (src/battle_main.c:6327), usable or not. */
    {"w6_natural_gift_embargo", W4_GIFT("Fire"), 0, W4_SUPPRESSED("514") "\"hnsEmbargo\":true,", "", "", 0, 0, 0.5, 0, 0},
    {"w6_natural_gift_embargo_normal", W4_GIFT("Normal"), 0, W4_SUPPRESSED("514") "\"hnsEmbargo\":true,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_natural_gift_unread", W4_GIFT("Normal"), 0, "\"hnsRawItemId\":null,", "", "", -1, 0, 1.0, 0, 0},
    {"w6_fling_klutz", W4_FLING, 0, W4_KLUTZ W4_SUPPRESSED("484"), "", "", 0, 0, 1.0, 0, 0},
    {"w6_fling_forged_suppression", W4_FLING, 0, W4_SUPPRESSED("484"), "", "", -1, 0, 1.0, 0, 0},
};

/* CalcMoveBasePower as the response reports it: never the placeholder, and before every modifier. */
static const struct { const char* id; long power; } HNS_WAVE4_POWER[] = {
    {"w4_fling_130", 130}, {"w4_fling_berry", 10}, {"w4_natural_gift_cheri", 80},
    {"w4_acrobatics_empty", 110}, {"w4_acrobatics_held", 55}, {"w4_acrobatics_flying_gem", 110},
    {"w4_weather_ball_clear", 50}, {"w4_weather_ball_rain", 100}, {"w4_punishment_3", 120},
    {"w4_return_102", 102}, {"w4_knock_off_item", 65}, {"w4_dragon_tail_doubles_helped", 60},
    {"w6_fury_cutter_160", 160}, {"w6_spit_up_300", 300}, {"w6_echoed_voice_200", 200}, {"w6_rage_fist_350", 350},
    {"w6_retaliate_1", 70}, {"w6_stomping_tantrum_1", 75}, {"w6_judgment_flame_plate", 100},
};

/* What each Wave 6 result must say about itself. */
static const struct { const char* id; const char* text; } HNS_WAVE6_SCOPE[] = {
    {"w6_spit_up_empty", "Fails: the user has no Stockpile."},
    {"w6_poltergeist_empty", "Fails: the target holds no item."},
    {"w6_natural_gift_empty", "Fails: the user holds no item."},
    {"w6_fling_klutz", "Fails: the user cannot use its held item."},
    {"w4_fling_empty", "Fails: the user holds no item."},
    {"w6_lash_out", "Base hit (75 BP)."},
    {"w6_rage_fist_50", "Counts the hits the user has taken so far; gains 50 BP, up to its 350 BP cap, if it is hit again before it moves."},
    {"w6_rage_fist_200", "Counts the hits the user has taken so far; gains 50 BP, up to its 350 BP cap, if it is hit again before it moves."},
    {"w6_rage_fist_350", "Counts the hits the user has taken so far; already at its 350 BP cap."},
    {"w6_natural_gift_embargo", "Fails: the user cannot use its held item."},
};

/* What a one-hit KO result says about itself: the observed 200 HP maximum and a conditional scope. */
static const struct { const char* id; const char* percent; int accuracy; } HNS_WAVE5_REPORT[] = {
    {"w5_guillotine", "200-200 (100.0 - 100.0%)", 1},
    {"w5_horn_drill_wounded", "137-137 (68.5 - 68.5%)", 1},
    {"w5_guillotine_no_guard", "200-200 (100.0 - 100.0%)", 0},
};

/* json_lite and QuickJS both keep the LAST duplicate member, so each case's extra members are
 * appended after the neutral ones they override. `top` holds extra top-level members. */
static int hns_wave4_request(const hns_wave4_case* c, const char* top, char* request, size_t size) {
    return snprintf(request, size,
        "{\"gen\":3,\"typeSystem\":\"hns_2_0_5\",\"attacker\":{\"species\":\"Machamp\",\"level\":50,"
        "\"ability\":\"Insomnia\",\"hnsEffectiveAbilityId\":15,\"hp\":200,\"maxHP\":200,"
        "\"overrides\":{\"types\":[\"Fighting\"]},\"hnsSpeciesId\":68,\"hnsBaseSpeciesId\":68,\"status1\":0,"
        "\"hnsRawItemId\":0,\"hnsHoldEffectState\":\"ACTIVE_EXACT\",\"hnsEffectiveHoldEffect\":\"HOLD_EFFECT_NONE\",\"hnsEmbargo\":false,"
        "\"hnsTransformed\":false,\"hnsMultipleTurns\":false,\"hnsAttackerSemiInvulnerableState\":0,"
        "\"hnsGastroAcid\":false,\"hnsNeutralizingGas\":false,\"hnsAutotomizeCount\":0,\"hnsActiveGimmick\":0,%s"
        "\"rawStats\":{\"attack\":140,\"defense\":100,\"speed\":100,\"spAttack\":140,\"spDefense\":100}},"
        "\"defender\":{\"species\":\"Blastoise\",\"level\":50,\"ability\":\"Insomnia\",\"hnsEffectiveAbilityId\":15,"
        "\"hpAtHit\":200,\"maxHpAtHit\":200,\"overrides\":{\"types\":[\"Water\"]},\"hnsSpeciesId\":9,"
        "\"hnsBaseSpeciesId\":9,\"status1\":0,\"statStages\":[0,0,0,0,0,0,0,0],\"hnsRawItemId\":0,"
        "\"hnsHoldEffectState\":\"ACTIVE_EXACT\",\"hnsEffectiveHoldEffect\":\"HOLD_EFFECT_NONE\",\"hnsEmbargo\":false,"
        "\"hnsSemiInvulnerableState\":0,\"hnsSubstitute\":false,\"hnsMinimize\":false,\"hnsAutotomizeCount\":0,"
        "\"hnsGastroAcid\":false,\"hnsNeutralizingGas\":false,\"hnsAbilityShield\":false,%s"
        "\"rawStats\":{\"attack\":100,\"defense\":100,\"speed\":90,\"spAttack\":100,\"spDefense\":100}},"
        "\"move\":{\"isCrit\":%s,%s},"
        "\"field\":{\"gameType\":\"Singles\",\"hnsFieldStatuses\":0,\"hnsWeatherWord\":0%s}%s}",
        c->attacker, c->defender, c->crit ? "true" : "false", c->move, c->field, top);
}

static void check_hns_wave4_moves(void) {
    static char request[8192];
    size_t powers_checked = 0, reports_checked = 0, scopes_checked = 0;
    for (size_t i = 0; i < sizeof(HNS_WAVE4) / sizeof(HNS_WAVE4[0]); i++) {
        const hns_wave4_case* c = &HNS_WAVE4[i];
        g_fixture = c->id;
        int written = hns_wave4_request(c, "", request, sizeof(request));
        check_condition("request fits its buffer", written > 0 && (size_t)written < sizeof(request));
        if (c->omit) {
            int omitted = 0;
            for (char* at; (at = strstr(request, c->omit)) != NULL; omitted++) memset(at, ' ', strlen(c->omit));
            check_condition("both neutral members were omitted", omitted == 2);
        }
        char* raw = js_calc_calculate(request);
        jl_value* doc = raw ? jl_parse(raw) : NULL;
        check_condition("response parses", doc != NULL);
        int success = doc && jl_bool(jl_get(doc, "success"));
        if (c->bp == -1) {
            check_condition("must be refused", doc && !success);
        } else {
            double engine[ROLL_COUNT] = {0};
            long expected[ROLL_COUNT] = {0};
            if (c->bp <= W4_FIXED(0)) for (int r = 0; r < ROLL_COUNT; r++) expected[r] = W4_FIXED(0) - c->bp;
            if (c->bp > 0) hns_calc_rolls(50, c->bp, 140, 100, c->stab, c->effectiveness, c->crit, 0, c->weather, c->screen, expected);
            check_condition("must be computed", success);
            check_condition("sixteen rolls", success && response_rolls(doc, engine) == ROLL_COUNT);
            check_condition("rolls match the independent oracle", rolls_equal(engine, expected));
            if (success && !rolls_equal(engine, expected))
                printf("    got %g..%g, expected %ld..%ld\n", engine[0], engine[15], expected[0], expected[15]);
        }
        for (size_t p = 0; success && p < sizeof(HNS_WAVE5_REPORT) / sizeof(HNS_WAVE5_REPORT[0]); p++) {
            if (strcmp(HNS_WAVE5_REPORT[p].id, c->id) != 0) continue;
            const char* desc = jl_str(jl_get(doc, "desc"));
            const char* scope = jl_str(jl_get(doc, "damageScope"));
            check_number("observed maximum HP", 200, jl_get(doc, "defenderMaxHP"));
            check_condition("percentage of the observed maximum HP", desc && strstr(desc, HNS_WAVE5_REPORT[p].percent));
            check_condition("scope is conditional on the hit", scope && strncmp(scope, "If the hit succeeds", 19) == 0);
            check_condition("scope states accuracy only when it is rolled",
                            scope && (strstr(scope, "Accuracy is") != NULL) == HNS_WAVE5_REPORT[p].accuracy);
            reports_checked++;
        }
        for (size_t p = 0; p < sizeof(HNS_WAVE6_SCOPE) / sizeof(HNS_WAVE6_SCOPE[0]); p++) {
            if (strcmp(HNS_WAVE6_SCOPE[p].id, c->id) != 0) continue;
            const char* scope = jl_str(jl_get(doc, "damageScope"));
            check_condition("scope text", scope && strncmp(scope, HNS_WAVE6_SCOPE[p].text, strlen(HNS_WAVE6_SCOPE[p].text)) == 0);
            scopes_checked++;
        }
        for (size_t p = 0; p < sizeof(HNS_WAVE4_POWER) / sizeof(HNS_WAVE4_POWER[0]); p++) {
            if (strcmp(HNS_WAVE4_POWER[p].id, c->id) != 0) continue;
            check_number("movePower", HNS_WAVE4_POWER[p].power, jl_get(doc, "movePower"));
            powers_checked++;
        }
        jl_free(doc);
        free(raw);
    }
    g_fixture = "w4_reported_power";
    check_condition("every reported-power case ran",
                    powers_checked == sizeof(HNS_WAVE4_POWER) / sizeof(HNS_WAVE4_POWER[0]));
    g_fixture = "w5_reported_scope";
    check_condition("every one-hit KO report case ran",
                    reports_checked == sizeof(HNS_WAVE5_REPORT) / sizeof(HNS_WAVE5_REPORT[0]));
    g_fixture = "w6_reported_scope";
    check_condition("every scope case ran",
                    scopes_checked == sizeof(HNS_WAVE6_SCOPE) / sizeof(HNS_WAVE6_SCOPE[0]));
}

static jl_value* hns_wave6_response(const hns_wave4_case* c, const char* top) {
    static char request[8192];
    g_fixture = c->id;
    int written = hns_wave4_request(c, top, request, sizeof(request));
    check_condition("request fits its buffer", written > 0 && (size_t)written < sizeof(request));
    if (c->omit) {
        char* at = strstr(request, c->omit);
        check_condition("the member was omitted", at != NULL);
        if (at) memset(at, ' ', strlen(c->omit));
    }
    char* raw = js_calc_calculate(request);
    jl_value* doc = raw ? jl_parse(raw) : NULL;
    free(raw);
    check_condition("response parses", doc != NULL);
    return doc;
}

static int compare_longs(const void* a, const void* b) {
    long x = *(const long*)a, y = *(const long*)b;
    return (x > y) - (x < y);
}

/* Magnitude (src/battle_move_resolution.c:4281) and Present (:1239) roll their power. The response is the
 * sorted union of every tier's 16 rolls, each repeated by its weight. */
static void check_hns_wave6_random_power(void) {
#define W6_RANDOM(ID, NAME, EFFECT, TYPE) \
    W4_MOVE(ID, NAME, EFFECT, W4_FAM("FIXED_SINGLE_HIT_RANDOM_POWER"), "false", "false", "", "", "1", TYPE, "Physical")
#define W6_MAGNITUDE W6_RANDOM("222", "Magnitude", "EFFECT_MAGNITUDE", "Ground")
#define W6_PRESENT W6_RANDOM("217", "Present", "EFFECT_PRESENT", "Normal")
    typedef struct { int power, weight; } tier;
    static const tier magnitude[] = {{10,1},{30,2},{50,4},{70,6},{90,4},{110,2},{150,1},{0,0}};
    static const tier grassy[] = {{5,1},{15,2},{25,4},{35,6},{45,4},{55,2},{75,1},{0,0}};
    static const tier technician[] = {{15,1},{45,2},{75,4},{70,6},{90,4},{110,2},{150,1},{0,0}};
    static const tier present[] = {{40,51},{80,38},{120,13},{0,0}};
    static const struct { hns_wave4_case c; const tier* tiers; int count; long power; const char* scope; } cases[] = {
        {{"w6_magnitude", W6_MAGNITUDE, 0, "", "", "", 1, 0, 1.0, 0, 0, NULL}, magnitude, 320, 70, "Random power: 10 (5%)"},
        {{"w6_magnitude_crit", W6_MAGNITUDE, 1, "", "", "", 1, 0, 1.0, 0, 0, NULL}, magnitude, 320, 70, "Random power: 10 (5%)"},
        {{"w6_magnitude_grassy_terrain", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":64", 1, 0, 1.0, 0, 0, NULL}, grassy, 320, 70, "Random power: 10 (5%)"},
        {{"w6_magnitude_technician", W6_MAGNITUDE, 0, W6_TECHNICIAN, "", "", 1, 0, 1.0, 0, 0, NULL}, technician, 320, 70, "Random power: 10 (5%)"},
        {{"w6_present", W6_PRESENT, 0, "", "", "", 1, 0, 1.0, 0, 0, NULL}, present, 1632, 40, "Random power: 40 (40%)"},
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        static long expected[1632];
        int n = 0;
        for (const tier* t = cases[i].tiers; t->weight; t++) {
            long rolls[ROLL_COUNT];
            hns_calc_rolls(50, t->power, 140, 100, 0, 1.0, cases[i].c.crit, 0, 0, 0, rolls);
            for (int w = 0; w < t->weight; w++) for (int r = 0; r < ROLL_COUNT; r++) expected[n++] = rolls[r];
        }
        qsort(expected, n, sizeof(expected[0]), compare_longs);
        jl_value* doc = hns_wave6_response(&cases[i].c, "");
        const jl_value* damage = jl_get(doc, "damage");
        const char* scope = jl_str(jl_get(doc, "damageScope"));
        check_condition("must be computed", doc && jl_bool(jl_get(doc, "success")));
        int equal = n == cases[i].count && jl_is_arr(damage) && jl_len(damage) == n;
        for (int r = 0; equal && r < n; r++) equal = (long)jl_num(jl_at(damage, r)) == expected[r];
        check_condition("weighted rolls match the independent oracle", equal);
        check_number("minimum", expected[0], jl_get(doc, "minDamage"));
        check_number("maximum", expected[n - 1], jl_get(doc, "maxDamage"));
        check_number("likeliest power", cases[i].power, jl_get(doc, "movePower"));
        check_condition("scope lists the tiers", scope && strncmp(scope, cases[i].scope, strlen(cases[i].scope)) == 0);
        jl_free(doc);
    }
    static const hns_wave4_case zero = {"w6_magnitude_flying", W6_MAGNITUDE, 0, "", W5_TYPES("Flying"), "", 0, 0, 0.0, 0, 0, NULL};
    jl_value* doc = hns_wave6_response(&zero, "");
    check_condition("immune target is computed", doc && jl_bool(jl_get(doc, "success")));
    check_number("immune target takes nothing", 0, jl_get(doc, "maxDamage"));
    jl_free(doc);
    static const hns_wave4_case refused[] = {
        {"w6_magnitude_unread_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":null", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_fractional_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":64.5", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_negative_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":-1", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_unknown_bit_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":4096", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_two_terrains_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":320", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_past_u32_field", W6_MAGNITUDE, 0, "", "", ",\"hnsFieldStatuses\":4294967296", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_absent_field", W6_MAGNITUDE, 0, "", "", "", -1, 0, 1.0, 0, 0, "\"hnsFieldStatuses\":0,"},
        {"w6_magnitude_claimed_power", W4_MOVE("222", "Magnitude", "EFFECT_MAGNITUDE", W4_FAM("FIXED_SINGLE_HIT_RANDOM_POWER"), "false", "false", "", "", "70", "Ground", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_forged_family", W4_MOVE("222", "Magnitude", "EFFECT_MAGNITUDE", W4_FAM("FIXED_SINGLE_HIT_LIVE_CONDITION"), "false", "false", "", "", "1", "Ground", "Physical"), 0, "", "", "", -1, 0, 1.0, 0, 0, NULL},
        {"w6_random_family_other_move", W6_RANDOM("33", "Tackle", "EFFECT_HIT", "Normal"), 0, "", "", "", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_doubles", W6_MAGNITUDE, 0, "", "", ",\"gameType\":\"Doubles\",\"targetCount\":1", -1, 0, 1.0, 0, 0, NULL},
        {"w6_magnitude_underground", W6_MAGNITUDE, 0, "", "\"hnsSemiInvulnerableState\":1,", "", -1, 0, 1.0, 0, 0, NULL},
    };
    for (size_t i = 0; i < sizeof(refused) / sizeof(refused[0]); i++) {
        doc = hns_wave6_response(&refused[i], "");
        check_condition("must be refused", doc && !jl_bool(jl_get(doc, "success")));
        jl_free(doc);
    }
}

/* EFFECT_TRIPLE_KICK (src/battle_util.c:6377): strike n has n times the source power, and every strike
 * rolls accuracy again (src/battle_script_commands.c:1094), so a miss can end the move early. */
static void check_hns_wave6_growing_strikes(void) {
#define W6_GROWING(ID, NAME, BP, TYPE) \
    W4_MOVE(ID, NAME, "EFFECT_TRIPLE_KICK", "\"hnsFixedSingleHit\":false,\"hnsMoveFamily\":\"ESCALATING_THREE_HIT\",", "true", "false", "", "", BP, TYPE, "Physical") \
    ",\"hnsMoveEffect\":\"EFFECT_TRIPLE_KICK\",\"overrides\":{\"basePower\":" BP ",\"type\":\"" TYPE "\",\"category\":\"Physical\",\"ateBoost\":false}"
#define W6_TRIPLE_KICK W6_GROWING("167", "Triple Kick", "10", "Fighting")
#define W6_TRIPLE_AXEL W6_GROWING("741", "Triple Axel", "20", "Ice")
#define W6_SIDE "\"hnsSubstitute\":false,\"hnsEndured\":false,\"hnsAbilityShield\":false,"
#define W6_STAGES(ACC, EVA) "\"statStages\":[0,0,0,0,0,0," ACC "," EVA "],"
#define W6_ATK W6_SIDE W6_STAGES("0", "0") "\"hnsSureHitOnDefender\":false,\"hnsUsedMicleBerry\":false,"
#define W6_DEF W6_SIDE "\"hnsGlaiveRush\":false,\"hnsTelekinesis\":false,\"hnsForesight\":false,\"hnsMiracleEye\":false,\"hp\":200,\"maxHP\":200,\"hnsActiveGimmick\":0,\"hnsProtectedMethod\":0,\"hnsChosenMove\":33,"
#define W6_TOP(MODE, COUNTS) ",\"hnsObservedBattlersCount\":2,\"hnsRepeatedStrikePhaseSettled\":true,\"hnsRepeatedStrikeElectrified\":false," \
    "\"hnsRepeatedStrikeOptionStyle\":\"PER_MOVE_SPLIT\",\"hnsRepeatedStrikeCountMode\":\"" MODE "\",\"hnsRepeatedStrikeNominalCounts\":" COUNTS
#define W6_PER_STRIKE W6_TOP("ACCURACY_PER_STRIKE", "[1,2,3]")
#define W6_SKILL_LINK W4_ABILITY("92", "Skill Link")
#define W6_SURE W6_TOP("SURE_HIT", "[3]")
#define W6_NO_GUARD W4_ABILITY("99", "No Guard")
#define W6_GRAVITY ",\"hnsFieldStatuses\":32"
#define W6_LENS(ID, EFFECT) W4_HELD(ID, EFFECT)
    /* One accuracy context each: attacker, defender and field extras, then the only counts it allows.
     * Both moves have 90% accuracy; from 100 up no strike can miss. */
#define W6_COUNT_KICK(ID, A, D, F, TOP, N) {{ID, W6_TRIPLE_KICK, 0, W6_ATK A, W6_DEF D, F, 1, 1, 1.0, 0, 0, NULL}, TOP, {10, 20, 30}, N, 200}
#define W6_COUNT_AXEL(ID, A, D, F, TOP, N) {{ID, W6_TRIPLE_AXEL, 0, W6_ATK A, W6_DEF D, F, 1, 0, 0.5, 0, 0, NULL}, TOP, {20, 40, 60}, N, 200}
    static const struct { hns_wave4_case c; const char* top; int powers[3]; int counts; int hp; } cases[] = {
        {{"w6_triple_kick", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, "", 1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE, {10, 20, 30}, 3, 200},
        {{"w6_triple_kick_crit", W6_TRIPLE_KICK, 1, W6_ATK, W6_DEF, "", 1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE, {10, 20, 30}, 3, 200},
        {{"w6_triple_kick_faints_early", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hp\":25,\"hpAtHit\":25,", "", 1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE, {10, 20, 30}, 3, 25},
        {{"w6_triple_axel", W6_TRIPLE_AXEL, 0, W6_ATK, W6_DEF, "", 1, 0, 0.5, 0, 0, NULL}, W6_PER_STRIKE, {20, 40, 60}, 3, 200},
        {{"w6_triple_axel_technician", W6_TRIPLE_AXEL, 0, W6_ATK W6_TECHNICIAN, W6_DEF, "", 1, 0, 0.5, 0, 0, NULL}, W6_PER_STRIKE, {30, 60, 90}, 3, 200},
        {{"w6_triple_kick_skill_link", W6_TRIPLE_KICK, 0, W6_ATK W6_SKILL_LINK, W6_DEF, "", 1, 1, 1.0, 0, 0, NULL}, W6_TOP("SKILL_LINK", "[3]"), {10, 20, 30}, 1, 200},
        W6_COUNT_KICK("w6_triple_kick_no_guard", W6_NO_GUARD, "", "", W6_SURE, 1),
        W6_COUNT_AXEL("w6_triple_axel_no_guard", W6_NO_GUARD, "", "", W6_SURE, 1),
        {{"w6_triple_axel_loaded_dice", W6_TRIPLE_AXEL, 0, W6_ATK W6_LENS("762", "HOLD_EFFECT_LOADED_DICE"), W6_DEF, "", 1, 0, 0.5, 0, 0, NULL}, W6_TOP("LOADED_DICE", "[3]"), {20, 40, 60}, 1, 200},
        W6_COUNT_KICK("w6_triple_kick_gravity", "", "", W6_GRAVITY, W6_SURE, 1),
        W6_COUNT_AXEL("w6_triple_axel_gravity", "", "", W6_GRAVITY, W6_SURE, 1),
        /* Gravity: stage -1 is 67 x 5/3 = 111, stage -2 is 54 x 5/3 = 90. */
        W6_COUNT_KICK("w6_triple_kick_gravity_accuracy_down_1", W6_STAGES("-1", "0"), "", W6_GRAVITY, W6_SURE, 1),
        W6_COUNT_KICK("w6_triple_kick_gravity_accuracy_down_2", W6_STAGES("-2", "0"), "", W6_GRAVITY, W6_PER_STRIKE, 3),
        W6_COUNT_AXEL("w6_triple_axel_gravity_evasion_up_2", "", W6_STAGES("0", "2"), W6_GRAVITY, W6_PER_STRIKE, 3),
        /* Without Gravity: stage +1 is 119; Wide Lens 99; Micle Berry 108; Sweet Scent lowers evasion by two. */
        W6_COUNT_KICK("w6_triple_kick_accuracy_up_1", W6_STAGES("1", "0"), "", "", W6_SURE, 1),
        W6_COUNT_KICK("w6_triple_kick_sweet_scent", "", W6_STAGES("0", "-2"), "", W6_SURE, 1),
        W6_COUNT_KICK("w6_triple_kick_wide_lens", W6_LENS("474", "HOLD_EFFECT_WIDE_LENS"), "", "", W6_PER_STRIKE, 3),
        W6_COUNT_KICK("w6_triple_kick_micle_berry", "\"hnsUsedMicleBerry\":true,", "", "", W6_SURE, 1),
        W6_COUNT_KICK("w6_triple_kick_zoom_lens_gravity", W6_LENS("482", "HOLD_EFFECT_ZOOM_LENS"), "", W6_GRAVITY, W6_SURE, 1),
        /* Keen Eye and Foresight ignore the target's evasion stage. */
        W6_COUNT_KICK("w6_triple_kick_keen_eye", W4_ABILITY("51", "Keen Eye") W6_STAGES("1", "0"), W6_STAGES("0", "3"), "", W6_SURE, 1),
        W6_COUNT_KICK("w6_triple_kick_foresight", W6_STAGES("1", "0"), "\"hnsForesight\":true," W6_STAGES("0", "3"), "", W6_SURE, 1),
        /* CanMoveSkipAccuracyCalc: Lock-On or Mind Reader, Telekinesis, whatever the stages. */
        W6_COUNT_KICK("w6_triple_kick_lock_on", "\"hnsSureHitOnDefender\":true," W6_STAGES("-6", "0"), "", "", W6_SURE, 1),
        W6_COUNT_AXEL("w6_triple_axel_telekinesis", "", "\"hnsTelekinesis\":true,", "", W6_SURE, 1),
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        long strikes[3][ROLL_COUNT];
        for (int s = 0; s < 3; s++)
            hns_calc_rolls(50, cases[i].powers[s], 140, 100, cases[i].c.stab, cases[i].c.effectiveness, cases[i].c.crit, 0, 0, 0, strikes[s]);
        jl_value* doc = hns_wave6_response(&cases[i].c, cases[i].top);
        check_condition("must be computed", doc && jl_bool(jl_get(doc, "success")));
        const jl_value* sequence = jl_get(doc, "repeatedStrike");
        const jl_value* later = jl_get(sequence, "laterStrikeRolls");
        const jl_value* totals = jl_get(sequence, "totals");
        check_condition("two later strikes", jl_is_arr(later) && jl_len(later) == 2);
        check_condition("one total per count", jl_is_arr(totals) && jl_len(totals) == cases[i].counts);
        for (int s = 0; s < 3; s++) {
            const jl_value* rolls = s == 0 ? jl_get(sequence, "firstStrikeRolls") : jl_at(later, s - 1);
            for (int r = 0; r < ROLL_COUNT; r++) check_number("strike roll", strikes[s][r], jl_at(rolls, r));
        }
        for (int t = 0; t < cases[i].counts; t++) {
            int nominal = cases[i].counts == 1 ? 3 : t + 1, least = nominal, most = nominal;
            long low = 0, high = 0;
            for (int s = 0; s < nominal; s++) {
                if (high < cases[i].hp && high + strikes[s][ROLL_COUNT - 1] >= cases[i].hp) least = s + 1;
                if (low < cases[i].hp && low + strikes[s][0] >= cases[i].hp) most = s + 1;
                high += strikes[s][ROLL_COUNT - 1];
                low += strikes[s][0];
            }
            const jl_value* total = jl_at(totals, t);
            check_number("nominal count", nominal, jl_get(total, "nominalCount"));
            check_number("minimum HP loss", low < cases[i].hp ? low : cases[i].hp, jl_get(total, "minHpLoss"));
            check_number("maximum HP loss", high < cases[i].hp ? high : cases[i].hp, jl_get(total, "maxHpLoss"));
            check_number("fewest strikes", least, jl_get(total, "minExecutedHits"));
            check_number("most strikes", most, jl_get(total, "maxExecutedHits"));
        }
        jl_free(doc);
    }
    static const struct { hns_wave4_case c; const char* top; } refused[] = {
        {{"w6_triple_kick_fixed_count_claim", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_TOP("SKILL_LINK", "[3]")},
        {{"w6_triple_kick_wrong_counts", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_TOP("ACCURACY_PER_STRIKE", "[3]")},
        {{"w6_triple_kick_no_guard_per_strike", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_axel_no_guard_per_strike", W6_TRIPLE_AXEL, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 0, 0.5, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_gravity_per_strike", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, W6_GRAVITY, -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_axel_gravity_per_strike", W6_TRIPLE_AXEL, 0, W6_ATK, W6_DEF, W6_GRAVITY, -1, 0, 0.5, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_neutral_sure_claim", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        /* Zoom Lens is 90 or 108 depending on turn order, so neither claim is proven. */
        {{"w6_triple_kick_zoom_lens", W6_TRIPLE_KICK, 0, W6_ATK W6_LENS("482", "HOLD_EFFECT_ZOOM_LENS"), W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_zoom_lens_sure", W6_TRIPLE_KICK, 0, W6_ATK W6_LENS("482", "HOLD_EFFECT_ZOOM_LENS"), W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_compound_eyes", W6_TRIPLE_KICK, 0, W6_ATK W4_ABILITY("14", "Compound Eyes"), W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_victory_star", W6_TRIPLE_KICK, 0, W6_ATK W4_ABILITY("162", "Victory Star"), W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        /* The reviewed stable list does not admit the ability on the target's side. */
        {{"w6_triple_kick_into_no_guard", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF W6_NO_GUARD, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        /* Hustle at stage +1 is 119 x 80% = 95, so it can still miss. */
        {{"w6_triple_kick_hustle_sure_claim", W6_TRIPLE_KICK, 0, W6_ATK W4_ABILITY("55", "Hustle") W6_STAGES("1", "0"), W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_fog", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, ",\"hnsWeatherWord\":256", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        /* An unread accuracy operand never becomes a one-hit minimum. */
        {{"w6_triple_kick_unread_lock_on", W6_TRIPLE_KICK, 0, W6_ATK "\"hnsSureHitOnDefender\":null,", W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_unread_micle", W6_TRIPLE_KICK, 0, W6_ATK "\"hnsUsedMicleBerry\":null,", W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_unread_glaive_rush", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hnsGlaiveRush\":null,", "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_unread_telekinesis", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hnsTelekinesis\":null,", "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_unread_stages", W6_TRIPLE_KICK, 0, W6_ATK "\"statStages\":null,", W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_unread_weather", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF, ",\"hnsWeatherWord\":null", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        /* GetGlaiveRushModifier (src/battle_util.c:7481) doubles every strike and is not modelled, however the count is decided. */
        {{"w6_triple_kick_glaive_rush", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_axel_glaive_rush", W6_TRIPLE_AXEL, 0, W6_ATK, W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_axel_glaive_rush_per_strike", W6_TRIPLE_AXEL, 0, W6_ATK, W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_axel_glaive_rush_no_guard", W6_TRIPLE_AXEL, 0, W6_ATK W6_NO_GUARD, W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_axel_glaive_rush_skill_link", W6_TRIPLE_AXEL, 0, W6_ATK W6_SKILL_LINK, W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_TOP("SKILL_LINK", "[3]")},
        {{"w6_triple_axel_glaive_rush_loaded_dice", W6_TRIPLE_AXEL, 0, W6_ATK W6_LENS("762", "HOLD_EFFECT_LOADED_DICE"), W6_DEF "\"hnsGlaiveRush\":true,", "", -1, 1, 1.0, 0, 0, NULL}, W6_TOP("LOADED_DICE", "[3]")},
        /* A sure hit never excuses a missing or unmodelled operand: each differs from an accepted No Guard, Lock-On or Skill Link case by that operand alone. */
        {{"w6_triple_kick_no_guard_missing_micle", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 1, 1.0, 0, 0, "\"hnsUsedMicleBerry\":false,"}, W6_SURE},
        {{"w6_triple_kick_no_guard_missing_stages", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 1, 1.0, 0, 0, "\"statStages\":[0,0,0,0,0,0,0,0],"}, W6_SURE},
        {{"w6_triple_kick_no_guard_fog", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, ",\"hnsWeatherWord\":256", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_axel_no_guard_missing_micle", W6_TRIPLE_AXEL, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 1, 1.0, 0, 0, "\"hnsUsedMicleBerry\":false,"}, W6_SURE},
        {{"w6_triple_axel_no_guard_missing_stages", W6_TRIPLE_AXEL, 0, W6_ATK W6_NO_GUARD, W6_DEF, "", -1, 1, 1.0, 0, 0, "\"statStages\":[0,0,0,0,0,0,0,0],"}, W6_SURE},
        {{"w6_triple_axel_no_guard_fog", W6_TRIPLE_AXEL, 0, W6_ATK W6_NO_GUARD, W6_DEF, ",\"hnsWeatherWord\":256", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_short_stages", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD "\"statStages\":[0,2,0,0,0,0],", W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_unread_target_stages", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF "\"statStages\":null,", "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_unread_weather", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, ",\"hnsWeatherWord\":null", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_unread_field", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, ",\"hnsFieldStatuses\":null", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_two_terrains", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD, W6_DEF, ",\"hnsFieldStatuses\":320", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_no_guard_unread_lock_on", W6_TRIPLE_KICK, 0, W6_ATK W6_NO_GUARD "\"hnsSureHitOnDefender\":null,", W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_lock_on_missing_micle", W6_TRIPLE_KICK, 0, W6_ATK "\"hnsSureHitOnDefender\":true,", W6_DEF, "", -1, 1, 1.0, 0, 0, "\"hnsUsedMicleBerry\":false,"}, W6_SURE},
        {{"w6_triple_kick_telekinesis_fog", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hnsTelekinesis\":true,", ",\"hnsWeatherWord\":256", -1, 1, 1.0, 0, 0, NULL}, W6_SURE},
        {{"w6_triple_kick_skill_link_missing_stages", W6_TRIPLE_KICK, 0, W6_ATK W6_SKILL_LINK, W6_DEF, "", -1, 1, 1.0, 0, 0, "\"statStages\":[0,0,0,0,0,0,0,0],"}, W6_TOP("SKILL_LINK", "[3]")},
        {{"w6_triple_kick_no_authority", W6_TRIPLE_KICK, 0, "", "", "", -1, 1, 1.0, 0, 0, NULL}, ""},
        {{"w6_triple_kick_wrong_power", W6_GROWING("167", "Triple Kick", "20", "Fighting"), 0, W6_ATK, W6_DEF, "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_triple_kick_beak_blast", W6_TRIPLE_KICK, 0, W6_ATK, W6_DEF "\"hnsChosenMove\":653,", "", -1, 1, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
        {{"w6_growing_family_other_move", W6_GROWING("33", "Tackle", "40", "Normal"), 0, W6_ATK, W6_DEF, "", -1, 0, 1.0, 0, 0, NULL}, W6_PER_STRIKE},
    };
    for (size_t i = 0; i < sizeof(refused) / sizeof(refused[0]); i++) {
        jl_value* doc = hns_wave6_response(&refused[i].c, refused[i].top);
        check_condition("must be refused", doc && !jl_bool(jl_get(doc, "success")));
        jl_free(doc);
    }
}

static void check_unbound_cfru(void) {
    /* SOURCE_APPROXIMATE: case 1 of tools/unbound-damage-oracle/corpus.json. */
    static const int rolls[ROLL_COUNT] =
        {56, 56, 57, 58, 58, 59, 60, 60, 61, 62, 62, 63, 64, 64, 65, 66};
    /* corpus.json case 1 without STAB: floor(floor(22*80*123/101)/50)+2 = 44, x0.75 spread = 33.
     * Mold Breaker removes the partner's Friend Guard, so 44 stays 44. */
    static const int spread_rolls[ROLL_COUNT] =
        {28, 28, 28, 29, 29, 29, 30, 30, 30, 31, 31, 31, 32, 32, 32, 33};
    static const int single_rolls[ROLL_COUNT] =
        {37, 37, 38, 38, 39, 39, 40, 40, 40, 41, 41, 42, 42, 43, 43, 44};
#define UNBOUND_REQUEST(FORMAT, CATEGORY, POWER) UNBOUND_REQUEST_WITH(FORMAT, CATEGORY, POWER, "0", "0", "")
#define UNBOUND_DOUBLES(SPREAD, TARGETS) \
    ",\"is_spread\":" SPREAD ",\"target_count\":" TARGETS ",\"defender_side_count\":2,\"helping_hand\":0," \
    "\"battery\":0,\"power_spot\":0,\"steely_spirit\":0"
#define UNBOUND_REQUEST_WITH(FORMAT, CATEGORY, POWER, ABILITY, TYPE, EXTRA) \
    "{\"typeSystem\":\"unbound_cfru\",\"field\":{\"gameType\":\"" FORMAT "\"}," \
    "\"display\":{\"attackerName\":\"Snorlax\",\"defenderName\":\"Chansey\",\"moveName\":\"Mega Punch\",\"defenderMaxHP\":220}," \
    "\"unbound\":{\"attack\":123,\"attack_stage\":6,\"attacker_ability\":" ABILITY ",\"attacker_hold_effect\":0," \
    "\"attacker_status\":0,\"attacker_type_1\":" TYPE ",\"attacker_type_2\":" TYPE ",\"category\":" CATEGORY "," \
    "\"critical\":0,\"defender_ability\":0,\"defender_hold_effect\":0,\"defender_type_1\":0,\"defender_type_2\":0," \
    "\"defense\":101,\"defense_stage\":6,\"level\":50,\"move_type\":0,\"power\":" POWER "," \
    "\"screens\":0,\"sp_attack\":137,\"sp_attack_stage\":6,\"sp_defense\":119,\"sp_defense_stage\":6,\"weather\":0" EXTRA "}}"
    const calc_fixture fixtures[] = {
        {
            .name = "unbound_cfru_oracle_case_1",
            .request = UNBOUND_REQUEST("Singles", "0", "80"),
            .expect_success = 1, .expect_rolls = rolls, .expect_move_type = "Normal",
            .expect_move_category = "Physical", .expect_move_power = 80, .expect_defender_hp = 220
        },
        {
            .name = "unbound_cfru_doubles_refused",
            .request = UNBOUND_REQUEST("Doubles", "0", "80"),
            .expect_error_contains = "gameType Doubles is missing required operands: "
                                     "is_spread, target_count, defender_side_count, helping_hand, friend_guard"
        },
        {
            .name = "unbound_cfru_doubles_missing_friend_guard_refused",
            .request = UNBOUND_REQUEST_WITH("Doubles", "0", "80", "0", "2", UNBOUND_DOUBLES("1", "2")),
            .expect_error_contains = "gameType Doubles is missing required operands: friend_guard"
        },
        {
            .name = "unbound_cfru_doubles_target_mismatch_refused",
            .request = UNBOUND_REQUEST_WITH("Doubles", "0", "80", "0", "2",
                                            UNBOUND_DOUBLES("0", "3") ",\"friend_guard\":0"),
            .expect_error_contains = "target_count"
        },
        {
            .name = "unbound_cfru_doubles_spread",
            .request = UNBOUND_REQUEST_WITH("Doubles", "0", "80", "0", "2",
                                            UNBOUND_DOUBLES("1", "2") ",\"friend_guard\":0"),
            .expect_success = 1, .expect_rolls = spread_rolls, .expect_move_type = "Normal",
            .expect_move_category = "Physical", .expect_move_power = 80, .expect_defender_hp = 220
        },
        {
            .name = "unbound_cfru_doubles_mold_breaker_friend_guard",
            .request = UNBOUND_REQUEST_WITH("Doubles", "0", "80", "152", "2",
                                            UNBOUND_DOUBLES("0", "1") ",\"friend_guard\":1"),
            .expect_success = 1, .expect_rolls = single_rolls, .expect_move_type = "Normal",
            .expect_move_category = "Physical", .expect_move_power = 80, .expect_defender_hp = 220
        },
        {
            .name = "unbound_cfru_status_refused",
            .request = UNBOUND_REQUEST("Singles", "2", "80"),
            .expect_error_contains = "category"
        },
        {
            .name = "unbound_cfru_out_of_range_power_refused",
            .request = UNBOUND_REQUEST("Singles", "0", "151"),
            .expect_error_contains = "power"
        },
        {
            .name = "unbound_cfru_no_generic_fallback",
            .request = "{\"typeSystem\":\"unbound_cfru\",\"gen\":3,\"attacker\":{\"species\":\"Machamp\"},"
                       "\"defender\":{\"species\":\"Snorlax\"},\"move\":{\"name\":\"Rock Slide\"}}",
            .expect_error_contains = "Unbound CFRU"
        }
    };
#undef UNBOUND_REQUEST_WITH
#undef UNBOUND_DOUBLES
#undef UNBOUND_REQUEST
    for (size_t i = 0; i < sizeof(fixtures) / sizeof(fixtures[0]); ++i) run_fixture(&fixtures[i]);
}

static void check_expansion_tierb(void) {
    /* Independent UQ4.12 half-down vectors for upstream pokeemerald-expansion Gen 8/9 Singles. */
    static const int rolls_neutral[ROLL_COUNT] =
        {37, 37, 38, 38, 39, 39, 40, 40, 40, 41, 41, 42, 42, 43, 43, 44};
    static const int rolls_fairy_stab_2x[ROLL_COUNT] =
        {146, 146, 150, 152, 152, 156, 156, 158, 158, 162, 164, 164, 168, 168, 170, 174};
    static const int rolls_immune[ROLL_COUNT] =
        {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0};
    /* Fire Punch BP 75, Atk 140 vs Def 100, STAB, Sun (1.5x), Burn (0.5x), Reflect (0.5x), no crit:
     * base = 48 -> Sun 72 -> roll 85..100 -> STAB 6144 -> Burn 2048 -> Reflect 2048 (all half-down) */
    static const int rolls_sun_burn_reflect[ROLL_COUNT] =
        {22, 22, 23, 23, 24, 24, 24, 24, 24, 25, 25, 25, 25, 26, 26, 27};
    /* Same matchup with Crit=true, attackStage=-2, defenseStage=+2:
     * Crit ignores -2 Atk / +2 Def, bypasses Reflect, applies modern 1.5x crit (72 -> 108), keeps STAB + Burn. */
    static const int rolls_sun_burn_crit_ignores_drops[ROLL_COUNT] =
        {68, 69, 69, 71, 72, 72, 73, 74, 75, 75, 76, 77, 78, 78, 79, 81};
    /* Flamethrower BP 90 Special, SpA 140 vs SpD 100, no STAB, Rain (0.5x), Light Screen (0.5x), Burn ignored:
     * base = 57 -> Rain 28 -> roll 85..100 -> Light Screen 2048 */
    static const int rolls_rain_light_screen[ROLL_COUNT] =
        {11, 12, 12, 12, 12, 12, 12, 12, 13, 13, 13, 13, 13, 13, 13, 14};

    const calc_fixture fixtures[] = {
        {
            .name = "expansion_tierb_neutral_hit",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Machamp\",\"defenderName\":\"Blastoise\",\"moveName\":\"Strength\",\"defenderMaxHP\":154},"
                "\"expansion\":{\"level\":50,\"power\":80,\"category\":\"Physical\",\"moveType\":\"Normal\","
                "\"attack\":123,\"spAttack\":85,\"defense\":101,\"spDefense\":110,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fighting\"],\"defenderTypes\":[\"Water\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_neutral, .expect_move_type = "Normal",
            .expect_move_category = "Physical", .expect_move_power = 80, .expect_defender_hp = 154
        },
        {
            .name = "expansion_tierb_stab_fairy_super_effective",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Sylveon\",\"defenderName\":\"Dragonite\",\"moveName\":\"Moonblast\",\"defenderMaxHP\":166},"
                "\"expansion\":{\"level\":50,\"power\":95,\"category\":\"Special\",\"moveType\":\"Fairy\","
                "\"attack\":85,\"spAttack\":162,\"defense\":115,\"spDefense\":120,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fairy\"],\"defenderTypes\":[\"Dragon\",\"Flying\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_fairy_stab_2x, .expect_move_type = "Fairy",
            .expect_move_category = "Special", .expect_move_power = 95, .expect_defender_hp = 166
        },
        {
            .name = "expansion_tierb_steel_neutral_to_ghost",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Porygon\",\"defenderName\":\"Registeel\",\"moveName\":\"Shadow Ball\",\"defenderMaxHP\":187},"
                "\"expansion\":{\"level\":50,\"power\":80,\"category\":\"Special\",\"moveType\":\"Ghost\","
                "\"attack\":80,\"spAttack\":120,\"defense\":100,\"spDefense\":100,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Normal\"],\"defenderTypes\":[\"Steel\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_neutral, .expect_move_type = "Ghost",
            .expect_move_category = "Special", .expect_move_power = 80, .expect_defender_hp = 187
        },
        {
            .name = "expansion_tierb_dragon_vs_fairy_immunity",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Garchomp\",\"defenderName\":\"Sylveon\",\"moveName\":\"Dragon Claw\",\"defenderMaxHP\":170},"
                "\"expansion\":{\"level\":50,\"power\":80,\"category\":\"Physical\",\"moveType\":\"Dragon\","
                "\"attack\":150,\"spAttack\":100,\"defense\":85,\"spDefense\":150,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Dragon\",\"Ground\"],\"defenderTypes\":[\"Fairy\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_immune, .expect_move_type = "Dragon",
            .expect_move_category = "Physical", .expect_move_power = 80, .expect_defender_hp = 170
        },
        {
            .name = "expansion_tierb_sun_burn_reflect_physical",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Arcanine\",\"defenderName\":\"Snorlax\",\"moveName\":\"Fire Punch\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":75,\"category\":\"Physical\",\"moveType\":\"Fire\","
                "\"attack\":140,\"spAttack\":120,\"defense\":100,\"spDefense\":130,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fire\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":true,\"weather\":\"Sun\",\"isReflect\":true,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_sun_burn_reflect, .expect_move_type = "Fire",
            .expect_move_category = "Physical", .expect_move_power = 75, .expect_defender_hp = 235
        },
        {
            .name = "expansion_tierb_crit_bypasses_reflect_and_ignores_drops",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Arcanine\",\"defenderName\":\"Snorlax\",\"moveName\":\"Fire Punch\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":75,\"category\":\"Physical\",\"moveType\":\"Fire\","
                "\"attack\":140,\"spAttack\":120,\"defense\":100,\"spDefense\":130,"
                "\"attackStage\":-2,\"spAttackStage\":0,\"defenseStage\":2,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fire\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":true,\"weather\":\"Sun\",\"isReflect\":true,\"isLightScreen\":false,\"isCrit\":true}}",
            .expect_success = 1, .expect_rolls = rolls_sun_burn_crit_ignores_drops, .expect_move_type = "Fire",
            .expect_move_category = "Physical", .expect_move_power = 75, .expect_defender_hp = 235
        },
        {
            .name = "expansion_tierb_rain_light_screen_special_ignores_burn",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Porygon\",\"defenderName\":\"Snorlax\",\"moveName\":\"Flamethrower\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":90,\"category\":\"Special\",\"moveType\":\"Fire\","
                "\"attack\":80,\"spAttack\":140,\"defense\":100,\"spDefense\":100,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Normal\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":true,\"weather\":\"Rain\",\"isReflect\":false,\"isLightScreen\":true,\"isCrit\":false}}",
            .expect_success = 1, .expect_rolls = rolls_rain_light_screen, .expect_move_type = "Fire",
            .expect_move_category = "Special", .expect_move_power = 90, .expect_defender_hp = 235
        },
        {
            .name = "expansion_tierb_doubles_refused",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Doubles\"},"
                "\"display\":{\"attackerName\":\"Machamp\",\"defenderName\":\"Snorlax\",\"moveName\":\"Strength\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":80,\"category\":\"Physical\",\"moveType\":\"Normal\","
                "\"attack\":123,\"spAttack\":85,\"defense\":101,\"spDefense\":110,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fighting\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_error_contains = "Singles"
        },
        {
            .name = "expansion_tierb_status_refused",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Machamp\",\"defenderName\":\"Snorlax\",\"moveName\":\"Swords Dance\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":80,\"category\":\"Status\",\"moveType\":\"Normal\","
                "\"attack\":123,\"spAttack\":85,\"defense\":101,\"spDefense\":110,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fighting\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_error_contains = "category"
        },
        {
            .name = "expansion_tierb_zero_power_refused",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"field\":{\"gameType\":\"Singles\"},"
                "\"display\":{\"attackerName\":\"Machamp\",\"defenderName\":\"Snorlax\",\"moveName\":\"Guillotine\",\"defenderMaxHP\":235},"
                "\"expansion\":{\"level\":50,\"power\":0,\"category\":\"Physical\",\"moveType\":\"Normal\","
                "\"attack\":123,\"spAttack\":85,\"defense\":101,\"spDefense\":110,"
                "\"attackStage\":0,\"spAttackStage\":0,\"defenseStage\":0,\"spDefenseStage\":0,"
                "\"attackerTypes\":[\"Fighting\"],\"defenderTypes\":[\"Normal\"],"
                "\"attackerBurned\":false,\"weather\":\"None\",\"isReflect\":false,\"isLightScreen\":false,\"isCrit\":false}}",
            .expect_error_contains = "power"
        },
        {
            .name = "expansion_tierb_no_smogon_fallback",
            .request =
                "{\"typeSystem\":\"expansion_tierb\",\"gen\":8,\"attacker\":{\"species\":\"Machamp\"},"
                "\"defender\":{\"species\":\"Snorlax\"},\"move\":{\"name\":\"Rock Slide\"}}",
            .expect_error_contains = "Expansion Tier-B"
        }
    };
    for (size_t i = 0; i < sizeof(fixtures) / sizeof(fixtures[0]); ++i) run_fixture(&fixtures[i]);
}

int main(void) {
    printf("===================================================\n");
    printf("  DualDex QuickJS damage calculator suite (host)\n");
    printf("===================================================\n");

    check_api_error_paths();

    if (load_bundle() != 0) {
        printf(ANSI_RED "calculator suite cannot run without a working engine\n" ANSI_RESET);
        return 1;
    }

    printf("-- calls from other threads (JNI coroutine pools) --\n");
    for (int i = 0; i < FIXTURE_COUNT; i++) {
        if (FIXTURES[i].expect_success) { check_calls_from_other_threads(FIXTURES[i].request); break; }
    }

    printf("-- battle-format (field.gameType) contract, Gen III mechanics, error paths --\n");
    for (int i = 0; i < FIXTURE_COUNT; i++) run_fixture(&FIXTURES[i]);

    printf("-- Unbound CFRU ordinary-hit Singles and refusal paths --\n");
    check_unbound_cfru();

    printf("-- Expansion Tier-B ordinary-hit Singles and refusal paths --\n");
    check_expansion_tierb();

    printf("-- equivalent singles inputs --\n");
    check_singles_equivalence();

    printf("-- vanilla Gen III golden matrix (FireRed + Emerald, independent oracle) --\n");
    run_vanilla_golden_matrix();

    printf("-- Doubles format branches: cartridge arithmetic vs the shipped engine --\n");
    check_vanilla_doubles_cartridge_divergence();

    printf("-- Gen III spread-move table vs the shipped engine (vanilla Doubles gate) --\n");
    check_gen3_spread_move_table_matches_engine();

    printf("-- Gap B: authoritative species/move overrides, category, isolation, malformed --\n");
    check_gap_b_data_overrides();

    printf("-- Gap C1: exact type system + Fairy toggle behavior --\n");
    check_gap_c1_type_system();

    check_group_c_immunity_causes();
    check_hns_fixed_two_production_vectors();

    printf("-- H&S Wave 4: item-dependent, always-critical, live-condition and Doubles moves --\n");
    check_hns_wave4_moves();
    check_hns_wave6_random_power();
    check_hns_wave6_growing_strikes();

    printf("-- Gap C2: authoritative effective ability input + conditional ability support --\n");
    check_gap_c2_abilities();

    printf("-- Gap C3: held-item no-op / name-safety contract --\n");
    check_gap_c3_items();

    printf("-- Gap C4a: ordinary-damage arithmetic parity vs an independent H&S oracle --\n");
    check_gap_c4a_arithmetic_parity();
    check_hns_field_ability_authority();

    printf("-- Group A: H&S single-hit output shape and fixed crit operand --\n");
    check_hns_single_hit_output_contract();

    printf("-- multi-hit response shapes and H&S operand bounds --\n");
    check_multi_hit_response_shapes();
    check_hns_operand_bounds();

    printf("-- Gap C4b: arithmetic coverage (stat stages, crit ignores, badges, weather, screens, rawStats, target count) --\n");
    check_gap_c4b_arithmetic_coverage();

    printf("-- Gap C4d: official H&S 2.0.5 ROM damage goldens --\n");
    check_gap_c4d_rom_damage_goldens();

    printf("-- Gap C4e: pinch ability (Overgrow) condition uses live HP --\n");
    check_gap_c4e_pinch_abilities();

    check_group_d_attack_modifier_accumulation();
    check_group_d_base_power_stage();

    printf("-- PR #78 follow-up: Tera Shell + Truant defense in depth; stripped H&S items --\n");
    check_pr78_tera_shell_truant_and_item_stripping();

    printf("-- Gap C4f: Wise Glasses arithmetic parity, rounding, and category filtering --\n");
    check_gap_c4f_wise_glasses();

    printf("-- checker and parser self-tests (the oracle must reject bad responses) --\n");
    check_oracle_self_tests();
    check_smoke_path_self_tests();
    check_parser_self_tests();

    g_fixture = "api_cleanup";
    js_calc_cleanup();
    char* after = js_calc_calculate("{\"gen\":3}");
    check_condition("js_calc_cleanup leaves the engine uninitialised", after == NULL);
    free(after);

    printf("===================================================\n");
    printf("QuickJS calculator results: %d passed, %d failed\n", g_checks_passed, g_checks_failed);
    printf("===================================================\n");

    if (g_checks_failed != 0) {
        printf(ANSI_RED "QuickJS calculator suite FAILED\n" ANSI_RESET);
        return 1;
    }
    printf(ANSI_GREEN "QuickJS calculator suite passed\n" ANSI_RESET);
    return 0;
}
