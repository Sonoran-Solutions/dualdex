/*
 * DualDex native QuickJS Champions + Gen 6-9 calculator suite.
 *
 * Runs the REAL engine (native/src/js_calc_engine.c) against the pinned QuickJS
 * submodule and the shipped bundles:
 *   - app/src/main/assets/champions_calc_bundle.js in JS_CALC_RULESET_CHAMPIONS
 *   - app/src/main/assets/gen69_calc_bundle.js     in JS_CALC_RULESET_GEN69
 * Driven by `./ci.sh test` (calc_test()), which fails closed when this binary
 * exits non-zero. ROM-free.
 *
 * Expected-value provenance
 * -------------------------
 * Hand-derived from the published formulas, independently of the engine; all 16
 * rolls of every strike are asserted. The broader matrix runs under
 * Node in tools/calc-bundler/test_champions_and_gen69.js; this suite proves the
 * same artifacts give the same answers inside the production QuickJS engine.
 *
 *   Champions: HP = B + SP + 75, other = floor((B + SP + 20) * nature)
 *   Gen 6-9 at level 50, 31 IVs, 0 EVs: HP = B + 75, other = B + 20 (neutral)
 *   base  = floor(floor(floor(2*50/5 + 2) * BP * A / D) / 50) + 2       (factor 22)
 *        -> spread x0.75 -> child strike -> weather -> crit
 *   roll  = floor(base * r / 100), r = 85..100 -> STAB -> type -> screens / Life Orb
 *   (fractional modifiers round half down)
 */

#include "js_calc_engine.h"
#include "json_lite.h"

#include <math.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define ANSI_GREEN "\033[0;32m"
#define ANSI_RED   "\033[0;31m"
#define ANSI_RESET "\033[0m"

#define CHAMPIONS_BUNDLE_PATH "app/src/main/assets/champions_calc_bundle.js"
#define GEN69_BUNDLE_PATH "app/src/main/assets/gen69_calc_bundle.js"
#define ROLLS 16

static int g_passed = 0;
static int g_failed = 0;
static const char* g_fixture = "(suite)";

static void check(const char* field, int condition) {
    if (condition) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s" ANSI_RESET "\n", g_fixture, field);
}

/* Exact integer comparison: a missing, non-numeric or fractional value fails. */
static void check_json_int(const char* field, long expected, const jl_value* value) {
    double actual = jl_is_num(value) ? jl_num(value) : NAN;
    if (actual == (double)expected) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s: expected %ld, got %g" ANSI_RESET "\n", g_fixture, field, expected, actual);
}

static void check_json_str(const char* field, const char* expected, const jl_value* value) {
    const char* actual = jl_str(value);
    if (actual && strcmp(expected, actual) == 0) {
        g_passed++;
        return;
    }
    g_failed++;
    printf(ANSI_RED "  [FAIL] %s / %s: expected \"%s\", got \"%s\"" ANSI_RESET "\n",
           g_fixture, field, expected, actual ? actual : "(missing)");
}

static char* read_file_to_string(const char* path) {
    FILE* f = fopen(path, "rb");
    if (!f) return NULL;
    char* buf = NULL;
    if (fseek(f, 0, SEEK_END) == 0) {
        long size = ftell(f);
        if (size > 0 && fseek(f, 0, SEEK_SET) == 0) {
            buf = (char*)malloc((size_t)size + 1);
            if (buf && fread(buf, 1, (size_t)size, f) == (size_t)size) {
                buf[size] = '\0';
            } else {
                free(buf);
                buf = NULL;
            }
        }
    }
    fclose(f);
    return buf;
}

/* Runs one request; the caller frees the returned document. NULL counts as a failure. */
static jl_value* run(JsCalcRuleset ruleset, const char* request) {
    char* out = js_calc_calculate_ruleset(ruleset, request);
    check("engine returned a response", out != NULL);
    jl_value* doc = out ? jl_parse(out) : NULL;
    check("response is JSON", doc != NULL);
    free(out);
    return doc;
}

/* ------------------------------------------------------------------ */
/* Damage fixtures                                                     */
/* ------------------------------------------------------------------ */

#define SP(atk, def, move, field) \
    "{\"mode\":\"champions_sp\",\"attacker\":{" atk "},\"defender\":{" def "},\"move\":{" move "},\"field\":{" field "}}"
#define GEN(n, atk, def, move, field) \
    "{\"gen\":" #n ",\"attacker\":{" atk "},\"defender\":{" def "},\"move\":{" move "},\"field\":{" field "}}"

/* Jolly 2/32/32: HP 108+2+75 = 185, Atk 130+32+20 = 182, Spe floor((102+32+20)*1.1) = 169 */
#define GARCHOMP_SP "\"species\":\"Garchomp\",\"ability\":\"Rough Skin\",\"nature\":\"Jolly\",\"sps\":{\"hp\":2,\"atk\":32,\"spe\":32}"
/* 32 HP: HP 95+32+75 = 202, Def 90+20 = 110, Spe 80 */
#define INCINEROAR_SP "\"species\":\"Incineroar\",\"ability\":\"Blaze\",\"nature\":\"Serious\",\"sps\":{\"hp\":32}"
#define NEUTRAL(species, ability) "\"species\":\"" species "\",\"ability\":\"" ability "\",\"nature\":\"Serious\""
#define EARTHQUAKE "\"name\":\"Earthquake\""

typedef struct {
    const char* name;
    JsCalcRuleset ruleset;
    const char* request;
    const char* ruleset_name;
    const char* move_type;
    int strikes;
    int rolls[5][ROLLS];
} Fixture;

static const Fixture FIXTURES[] = {
    /* floor(22*100*182/110) = 3640 -> 72 + 2 = 74 -> spread 55; r=85: 46 -> STAB 69 -> x2 138; r=100: 55 -> 82 -> 164 */
    {"champions_doubles_spread", JS_CALC_RULESET_CHAMPIONS, SP(GARCHOMP_SP, INCINEROAR_SP, EARTHQUAKE, ""), "champions_sp", "Ground", 1,
     {{138, 140, 140, 144, 144, 146, 150, 150, 152, 152, 156, 156, 158, 158, 162, 164}}},
    /* the same through a Doubles Reflect, x2732/4096: 138 -> 92, 164 -> 109 */
    {"champions_doubles_reflect", JS_CALC_RULESET_CHAMPIONS,
     SP(GARCHOMP_SP, INCINEROAR_SP, EARTHQUAKE, "\"defenderSide\":{\"isReflect\":true}"), "champions_sp", "Ground", 1,
     {{92, 93, 93, 96, 96, 97, 100, 100, 101, 101, 104, 104, 105, 105, 108, 109}}},
    /* Tera Ground on a Ground type: STAB x2: 46 -> 92 -> 184, 55 -> 110 -> 220 */
    {"champions_tera_stab", JS_CALC_RULESET_CHAMPIONS, SP(GARCHOMP_SP ",\"teraType\":\"Ground\"", INCINEROAR_SP, EARTHQUAKE, ""), "champions_sp", "Ground", 1,
     {{184, 188, 188, 192, 192, 196, 200, 200, 204, 204, 208, 208, 212, 212, 216, 220}}},
    /* Stellar first use off-type x4915/4096. Rock Slide 75: 2730 -> 54 + 2 -> 42; r=85: 35 -> 42 -> 84; r=100: 42 -> 50 -> 100 */
    {"champions_stellar_off_type", JS_CALC_RULESET_CHAMPIONS,
     SP(GARCHOMP_SP ",\"teraType\":\"Stellar\"", INCINEROAR_SP, "\"name\":\"Rock Slide\",\"isStellarFirstUse\":true", ""), "champions_sp", "Rock", 1,
     {{84, 86, 86, 86, 88, 88, 92, 92, 94, 94, 94, 96, 96, 98, 98, 100}}},
    /* Mega Charizard X (Fire/Dragon, 130 Atk -> 182), Flare Blitz 120 x5325/4096 Tough Claws = 156 BP, resisted.
     * 22*156*182/110 = 5678 -> 113 + 2 = 115; r=85: 97 -> 145 -> 72; r=100: 115 -> 172 -> 86 */
    {"champions_mega_charizard_x", JS_CALC_RULESET_CHAMPIONS,
     SP("\"species\":\"Charizard\",\"megaForm\":\"Charizard-Mega-X\",\"nature\":\"Serious\",\"sps\":{\"atk\":32}", INCINEROAR_SP, "\"name\":\"Flare Blitz\"", ""),
     "champions_sp", "Fire", 1,
     {{72, 73, 75, 75, 76, 77, 78, 78, 79, 81, 81, 82, 83, 84, 84, 86}}},
    /* Dragonize: Mega Feraligatr 160+20 = 180, Body Slam 85 x4915/4096 = 102 BP, Normal -> Dragon with STAB.
     * 22*102*180/110 = 3672 -> 73 + 2 = 75; r=85: 63 -> 94; r=100: 75 -> 112 */
    {"champions_dragonize", JS_CALC_RULESET_CHAMPIONS,
     SP("\"species\":\"Feraligatr\",\"megaForm\":\"Feraligatr-Mega\",\"nature\":\"Serious\"", INCINEROAR_SP, "\"name\":\"Body Slam\"", ""),
     "champions_sp", "Dragon", 1,
     {{94, 96, 97, 99, 99, 100, 102, 103, 103, 105, 106, 108, 108, 109, 111, 112}}},
    /* Gen 6 Mega Kangaskhan 125+20 = 145 vs Garchomp Def 115, Body Slam 85: 2357 -> 47 + 2 = 49; r=85: 41 -> 61.
     * Parental Bond child x0.5 in Gen 6: 49 -> 24; r=85: 20 -> 30; r=100: 24 -> 36 */
    {"gen6_parental_bond", JS_CALC_RULESET_GEN69,
     GEN(6, "\"species\":\"Kangaskhan\",\"megaForm\":\"Kangaskhan-Mega\",\"nature\":\"Serious\"", NEUTRAL("Garchomp", "Rough Skin"), "\"name\":\"Body Slam\"", ""),
     "gen6_xy_oras", "Normal", 2,
     {{61, 63, 63, 64, 64, 66, 66, 67, 67, 69, 69, 70, 70, 72, 72, 73},
      {30, 30, 30, 31, 31, 31, 31, 33, 33, 33, 33, 34, 34, 34, 34, 36}}},
    /* Gen 7 Gigavolt Havoc 175 BP: Alolan Raichu SpA 115 vs Sylveon SpD 150: 2951 -> 59 + 2 = 61; r=85: 51 -> 76; r=100: 61 -> 91 */
    {"gen7_z_move", JS_CALC_RULESET_GEN69,
     GEN(7, NEUTRAL("Raichu-Alola", "Surge Surfer") ",\"item\":\"Electrium Z\"", NEUTRAL("Sylveon", "Pixilate"), "\"name\":\"Thunderbolt\",\"useZ\":true", ""),
     "gen7_sm_usum", "Electric", 1,
     {{76, 78, 79, 79, 81, 81, 82, 84, 84, 85, 85, 87, 88, 88, 90, 91}}},
    /* Gen 8 Max Quake 130 BP: Atk 150 vs Def 85: 5047 -> 100 + 2 = 102; r=85: 86 -> 129; r=100: 102 -> 153 */
    {"gen8_max_move", JS_CALC_RULESET_GEN69,
     GEN(8, NEUTRAL("Garchomp", "Rough Skin") ",\"isDynamaxed\":true", NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, ""),
     "gen8_swsh_bdsp", "Ground", 1,
     {{129, 130, 132, 133, 135, 136, 138, 139, 141, 142, 144, 145, 147, 148, 150, 153}}},
    /* Gen 9 Sword of Ruin: Chien-Pao 140 vs Garchomp Def 115 x0.75 = 86, Icicle Crash 85, Ice x4.
     * 22*85*140/86 = 3044 -> 60 + 2 = 62; r=85: 52 -> 78 -> 312; r=100: 62 -> 93 -> 372 */
    {"gen9_sword_of_ruin", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Chien-Pao", "Sword of Ruin"), NEUTRAL("Garchomp", "Rough Skin"), "\"name\":\"Icicle Crash\"", ""),
     "gen9_sv", "Ice", 1,
     {{312, 316, 316, 324, 328, 328, 336, 340, 340, 348, 348, 352, 360, 360, 364, 372}}},
    /* Trick Room lets Snorlax (Spe 50) act before Dracovish (Spe 95), so Fishious Rend keeps its Champions 80 BP.
     * x1.5 Strong Jaw = 120; Atk 110 vs Def 85: 22*120*110/85 = 3416 -> 68 + 2 = 70 */
    {"champions_trick_room_fishious_rend", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Dracovish", "Strong Jaw"), NEUTRAL("Snorlax", "Thick Fat"), "\"name\":\"Fishious Rend\"", "\"isTrickRoom\":true"), "champions_sp", "Water", 1,
     {{88, 90, 90, 91, 93, 94, 94, 96, 97, 97, 99, 100, 100, 102, 103, 105}}},
    /* One dart for each opponent: 50 BP, Atk 140 vs Def 85: 1811 -> 36 + 2 = 38 */
    {"champions_dragon_darts_split", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Dragapult", "Clear Body"), NEUTRAL("Snorlax", "Thick Fat"), "\"name\":\"Dragon Darts\"", ""), "champions_sp", "Dragon", 1,
     {{48, 48, 49, 49, 49, 51, 51, 51, 52, 52, 54, 54, 54, 55, 55, 57}}},
    {"champions_dragon_darts_one_target", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Dragapult", "Clear Body"), NEUTRAL("Snorlax", "Thick Fat"), "\"name\":\"Dragon Darts\",\"hitsSingleTarget\":true", ""), "champions_sp", "Dragon", 2,
     {{48, 48, 49, 49, 49, 51, 51, 51, 52, 52, 54, 54, 54, 55, 55, 57},
      {48, 48, 49, 49, 49, 51, 51, 51, 52, 52, 54, 54, 54, 55, 55, 57}}},
    /* Super Fang: floor(235 / 2) */
    {"gen9_super_fang", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Raticate", "Guts"), NEUTRAL("Snorlax", "Thick Fat"), "\"name\":\"Super Fang\"", ""), "gen9_sv", "Normal", 1,
     {{117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117, 117}}},
    /* Intact Disguise takes the first strike */
    {"gen9_disguise", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Mimikyu", "Disguise"), EARTHQUAKE, ""), "gen9_sv", "Ground", 1,
     {{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}}},
    /* Dynamax Level 0 keeps Multiscale at full HP (181 -> 271). Dragon Claw 80, Atk 150 vs Def 150: 35 + 2 = 37, x0.5 */
    {"gen8_dynamax_multiscale", JS_CALC_RULESET_GEN69,
     GEN(8, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Lugia", "Multiscale") ",\"isDynamaxed\":true,\"dynamaxLevel\":0", "\"name\":\"Dragon Claw\"", ""),
     "gen8_swsh_bdsp", "Dragon", 1,
     {{23, 23, 24, 24, 24, 24, 24, 25, 25, 25, 26, 26, 26, 27, 27, 27}}},
    /* Rock Blast breaks Ice Face, then meets Noice Face: 25 BP, Atk 115 vs Def 70+20 = 90: 702 -> 14 + 2 = 16;
     * r=85: 13 -> x2 26; r=100: 32 */
    {"champions_ice_face_breaks", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Cinccino", "Skill Link"), NEUTRAL("Eiscue", "Ice Face"), "\"name\":\"Rock Blast\"", ""), "champions_sp", "Rock", 5,
     {{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32}}},
    {"gen8_ice_face_breaks", JS_CALC_RULESET_GEN69,
     GEN(8, NEUTRAL("Cinccino", "Skill Link"), NEUTRAL("Eiscue", "Ice Face"), "\"name\":\"Rock Blast\"", ""), "gen8_swsh_bdsp", "Rock", 5,
     {{0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32}}},
    {"gen9_ice_face_already_broken", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Cinccino", "Skill Link"), NEUTRAL("Eiscue", "Ice Face") ",\"abilityOn\":false", "\"name\":\"Rock Blast\"", ""), "gen9_sv", "Rock", 5,
     {{26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32},
      {26, 26, 26, 28, 28, 28, 28, 28, 28, 30, 30, 30, 30, 30, 30, 32}}},
    /* Tera Dragon STAB x2 on 38, still at 50 BP: r=85: 32 -> 64; r=100: 76 */
    {"gen9_tera_dragon_darts_split", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Dragapult", "Clear Body") ",\"teraType\":\"Dragon\"", NEUTRAL("Snorlax", "Thick Fat"), "\"name\":\"Dragon Darts\"", "\"gameType\":\"Doubles\""),
     "gen9_sv", "Dragon", 1,
     {{64, 64, 66, 66, 66, 68, 68, 68, 70, 70, 72, 72, 72, 74, 74, 76}}},
    /* Neutralizing Gas: no Skill Link, so three strikes. 25 BP, Atk 115 vs Def 140: 451 -> 9 + 2 = 11, STAB */
    {"champions_gas_skill_link", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Cinccino", "Skill Link"), NEUTRAL("Weezing", "Neutralizing Gas"), "\"name\":\"Tail Slap\"", ""), "champions_sp", "Normal", 3,
     {{13, 13, 13, 13, 13, 13, 15, 15, 15, 15, 15, 15, 15, 15, 15, 16},
      {13, 13, 13, 13, 13, 13, 15, 15, 15, 15, 15, 15, 15, 15, 15, 16},
      {13, 13, 13, 13, 13, 13, 15, 15, 15, 15, 15, 15, 15, 15, 15, 16}}},
    /* Thermal Exchange cannot be burned by Spicy Spray. 25 BP, Atk 165 vs Def 105: 864 -> 17 + 2 = 19, STAB, x1 */
    {"champions_thermal_exchange_spicy_spray", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Baxcalibur", "Thermal Exchange"), "\"species\":\"Scovillain\",\"megaForm\":\"Scovillain-Mega\"", "\"name\":\"Icicle Spear\",\"hits\":3", ""),
     "champions_sp", "Ice", 3,
     {{24, 24, 24, 24, 24, 25, 25, 25, 25, 25, 27, 27, 27, 27, 27, 28},
      {24, 24, 24, 24, 24, 25, 25, 25, 25, 25, 27, 27, 27, 27, 27, 28},
      {24, 24, 24, 24, 24, 25, 25, 25, 25, 25, 27, 27, 27, 27, 27, 28}}},
    /* Neutralizing Gas suppresses Rivalry, so no genders are needed. 80 BP, Atk 140 vs Def 140: 1760 -> 35 + 2 = 37 */
    {"gen9_gas_rivalry_without_genders", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Luxray", "Rivalry"), NEUTRAL("Weezing", "Neutralizing Gas"), "\"name\":\"Crunch\"", ""), "gen9_sv", "Dark", 1,
     {{31, 31, 32, 32, 32, 33, 33, 34, 34, 34, 35, 35, 35, 36, 36, 37}}},
    /* The last fixture runs again after CHAMPIONS cleanup, so it must be a GEN69 one.
     * Neutralizing Gas: no Pixilate, so Max Strike without STAB. 130 BP, SpA 130 vs SpD 90: 4131 -> 82 + 2 = 84 */
    {"gen8_gas_max_strike", JS_CALC_RULESET_GEN69,
     GEN(8, NEUTRAL("Sylveon", "Pixilate") ",\"isDynamaxed\":true", NEUTRAL("Weezing", "Neutralizing Gas"), "\"name\":\"Hyper Voice\"", ""),
     "gen8_swsh_bdsp", "Normal", 1,
     {{71, 72, 73, 73, 74, 75, 76, 77, 78, 78, 79, 80, 81, 82, 83, 84}}},
};
#define FIXTURE_COUNT ((int)(sizeof(FIXTURES) / sizeof(FIXTURES[0])))

static void run_fixture(const Fixture* f) {
    g_fixture = f->name;
    jl_value* doc = run(f->ruleset, f->request);
    check("success", jl_bool(jl_get(doc, "success")));
    check_json_str("ruleset", f->ruleset_name, jl_get(doc, "ruleset"));
    check_json_str("moveType", f->move_type, jl_get(doc, "moveType"));
    const jl_value* hits = jl_get(doc, "damageByHit");
    check("strike count", jl_is_arr(hits) && jl_len(hits) == f->strikes);
    long min = 0;
    long max = 0;
    for (int strike = 0; strike < f->strikes; strike++) {
        const jl_value* rolls = jl_at(hits, strike);
        check("16 rolls", jl_len(rolls) == ROLLS);
        for (int i = 0; i < ROLLS; i++) {
            char field[48];
            snprintf(field, sizeof(field), "damageByHit[%d][%d]", strike, i);
            check_json_int(field, f->rolls[strike][i], jl_at(rolls, i));
        }
        min += f->rolls[strike][0];
        max += f->rolls[strike][ROLLS - 1];
    }
    check_json_int("minDamage", min, jl_get(doc, "minDamage"));
    check_json_int("maxDamage", max, jl_get(doc, "maxDamage"));
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Stats and Speed                                                     */
/* ------------------------------------------------------------------ */

static void check_stats(const jl_value* side, const int expected[6]) {
    static const char* const KEYS[6] = {"hp", "atk", "def", "spa", "spd", "spe"};
    const jl_value* stats = jl_get(side, "stats");
    for (int i = 0; i < 6; i++) check_json_int(KEYS[i], expected[i], jl_get(stats, KEYS[i]));
}

static int has_assumption(const jl_value* doc, const char* text) {
    const jl_value* list = jl_get(doc, "assumptions");
    for (int i = 0; i < jl_len(list); i++) {
        const char* entry = jl_str(jl_at(list, i));
        if (entry && strstr(entry, text)) return 1;
    }
    return 0;
}

static void check_champions_stats_and_speed(void) {
    g_fixture = "champions_stats";
    /* 32/32/2 is legal although it maps to 516 EVs */
    jl_value* doc = run(JS_CALC_RULESET_CHAMPIONS, SP(GARCHOMP_SP, INCINEROAR_SP, "\"name\":\"Icy Wind\"", "\"isTrickRoom\":true"));
    const int garchomp[6] = {185, 182, 115, 90, 105, 169};
    const int incineroar[6] = {202, 135, 110, 100, 110, 80};
    check_stats(jl_get(doc, "attacker"), garchomp);
    check_stats(jl_get(doc, "defender"), incineroar);
    const jl_value* speed = jl_get(doc, "speed");
    check_json_int("attacker speed", 169, jl_get(speed, "attacker"));
    check_json_int("defender speed", 80, jl_get(speed, "defender"));
    check_json_int("Icy Wind: floor(80 * 2 / 3)", 53, jl_get(speed, "defenderAfterMove"));
    check_json_str("Trick Room: slower side first", "defender", jl_get(speed, "first"));
    jl_free(doc);

    g_fixture = "gen8_dynamax_hp";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(8, NEUTRAL("Garchomp", "Rough Skin") ",\"isDynamaxed\":true", NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, ""));
    check_json_int("Dynamax Level 10 doubles 183 HP", 366, jl_get(jl_get(doc, "attacker"), "maxHP"));
    jl_free(doc);

    /* Both break Ice Face; Noice Face has 130 + 20 = 150 Speed. */
    g_fixture = "gen8_max_strike_ice_face_speed";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(8, NEUTRAL("Cinccino", "Skill Link") ",\"isDynamaxed\":true", NEUTRAL("Eiscue", "Ice Face"), "\"name\":\"Tail Slap\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Max Strike: floor(150 * 2 / 3)", 100, jl_get(speed, "defenderAfterMove"));
    check_json_str("135 > 100", "attacker", jl_get(speed, "firstAfterMove"));
    jl_free(doc);

    g_fixture = "gen8_max_airstream_ice_face_speed";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(8, NEUTRAL("Charizard", "Blaze") ",\"isDynamaxed\":true", NEUTRAL("Eiscue", "Ice Face"), "\"name\":\"Fly\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Max Airstream: 120 * 3 / 2", 180, jl_get(speed, "attackerAfterMove"));
    check_json_int("Noice Face", 150, jl_get(speed, "defenderAfterMove"));
    check_json_str("180 > 150", "attacker", jl_get(speed, "firstAfterMove"));
    jl_free(doc);

    /* A popped balloon activates Unburden (92 -> 184), which is not predicted. */
    g_fixture = "gen8_max_strike_unburden_air_balloon";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(8, NEUTRAL("Cinccino", "Skill Link") ",\"isDynamaxed\":true",
                  NEUTRAL("Hawlucha", "Unburden") ",\"abilityOn\":false,\"item\":\"Air Balloon\"", "\"name\":\"Tail Slap\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Hawlucha before the move", 138, jl_get(speed, "defender"));
    check("no Speed after the move", jl_get(speed, "defenderAfterMove") == NULL);
    check("no order after the move", jl_get(speed, "firstAfterMove") == NULL);
    jl_free(doc);

    /* Contrary turns the drop into a boost, which Mirror Herb copies. */
    g_fixture = "champions_mirror_herb_contrary";
    doc = run(JS_CALC_RULESET_CHAMPIONS,
              SP("\"species\":\"Rotom-Wash\",\"ability\":\"Levitate\",\"item\":\"Mirror Herb\",\"nature\":\"Timid\",\"sps\":{\"spe\":32}",
                 NEUTRAL("Enamorus", "Contrary"), "\"name\":\"Electroweb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Rotom-Wash: floor(138 * 1.1)", 151, jl_get(speed, "attacker"));
    check_json_int("Contrary: 126 * 3 / 2", 189, jl_get(speed, "defenderAfterMove"));
    check("no order after the copied boost", jl_get(speed, "firstAfterMove") == NULL);
    jl_free(doc);

    /* Contrary flips the drop before Clear Amulet, which then has nothing to stop. */
    g_fixture = "gen9_clear_amulet_contrary";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(9, "\"species\":\"Rotom-Wash\",\"ability\":\"Levitate\",\"item\":\"Mirror Herb\",\"nature\":\"Timid\",\"evs\":{\"spe\":252}",
                  NEUTRAL("Enamorus", "Contrary") ",\"item\":\"Clear Amulet\"", "\"name\":\"Electroweb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Contrary: 126 * 3 / 2", 189, jl_get(speed, "defenderAfterMove"));
    check("no order after the copied boost", jl_get(speed, "firstAfterMove") == NULL);
    jl_free(doc);

    /* PR #296 P3-01: at the stage limit nothing changes, so Mirror Herb and Mirror Armor do not react. */
    g_fixture = "champions_mirror_herb_at_plus_6";
    doc = run(JS_CALC_RULESET_CHAMPIONS,
              SP("\"species\":\"Rotom-Wash\",\"ability\":\"Levitate\",\"item\":\"Mirror Herb\",\"nature\":\"Timid\",\"sps\":{\"spe\":32}",
                 NEUTRAL("Enamorus", "Contrary") ",\"item\":\"Clear Amulet\",\"boosts\":{\"spe\":6}", "\"name\":\"Electroweb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("126 * 4 before the move", 504, jl_get(speed, "defender"));
    check_json_int("126 * 4 after the move", 504, jl_get(speed, "defenderAfterMove"));
    check_json_str("504 > 151", "defender", jl_get(speed, "firstAfterMove"));
    check("no reaction disclosed", !has_assumption(doc, "Mirror Herb"));
    jl_free(doc);

    g_fixture = "gen9_mirror_armor_at_minus_6";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(9, NEUTRAL("Rotom-Wash", "Levitate"), NEUTRAL("Corviknight", "Mirror Armor") ",\"boosts\":{\"spe\":-6}",
                  "\"name\":\"Electroweb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("floor(87 / 4)", 21, jl_get(speed, "defenderAfterMove"));
    check_json_str("106 > 21", "attacker", jl_get(speed, "firstAfterMove"));
    check("no reflection disclosed", !has_assumption(doc, "Mirror Armor"));
    jl_free(doc);

    /* One stage above the limit it does react: the helper is not vacuous. */
    g_fixture = "gen9_mirror_armor_at_minus_5";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(9, NEUTRAL("Rotom-Wash", "Levitate"), NEUTRAL("Corviknight", "Mirror Armor") ",\"boosts\":{\"spe\":-5}",
                  "\"name\":\"Electroweb\"", ""));
    check("no Speed after the reflected drop", jl_get(jl_get(doc, "speed"), "defenderAfterMove") == NULL);
    check("reflection disclosed", has_assumption(doc, "Mirror Armor"));
    jl_free(doc);

    /* Parental Bond applies Rock Tomb's Speed change once per strike. */
    g_fixture = "gen7_parental_bond_rock_tomb_contrary";
    doc = run(JS_CALC_RULESET_GEN69,
              GEN(7, "\"species\":\"Kangaskhan\",\"megaForm\":\"Kangaskhan-Mega\",\"nature\":\"Serious\",\"evs\":{\"spe\":252}",
                  NEUTRAL("Malamar", "Contrary"), "\"name\":\"Rock Tomb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Mega Kangaskhan", 152, jl_get(speed, "attacker"));
    check_json_int("Contrary twice: 93 * 2", 186, jl_get(speed, "defenderAfterMove"));
    check_json_str("186 > 152", "defender", jl_get(speed, "firstAfterMove"));
    jl_free(doc);

    g_fixture = "champions_parental_bond_rock_tomb_scarf";
    doc = run(JS_CALC_RULESET_CHAMPIONS,
              SP("\"species\":\"Kangaskhan\",\"megaForm\":\"Kangaskhan-Mega\",\"nature\":\"Serious\"",
                 NEUTRAL("Garchomp", "Rough Skin") ",\"item\":\"Choice Scarf\"", "\"name\":\"Rock Tomb\"", ""));
    speed = jl_get(doc, "speed");
    check_json_int("Choice Scarf: floor(122 / 2) * 1.5", 91, jl_get(speed, "defenderAfterMove"));
    check_json_str("120 > 91", "attacker", jl_get(speed, "firstAfterMove"));
    jl_free(doc);
}

/* ------------------------------------------------------------------ */
/* Fail closed                                                         */
/* ------------------------------------------------------------------ */

typedef struct {
    const char* name;
    JsCalcRuleset ruleset;
    const char* request;
} Rejected;

static const Rejected REJECTED[] = {
    {"champions_33_sp", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"sps\":{\"atk\":33}", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_67_sp_total", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"sps\":{\"atk\":32,\"spe\":32,\"hp\":3}", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_negative_sp", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"sps\":{\"atk\":-1}", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_evs_in_sp_mode", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"evs\":{\"atk\":252}", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_unlisted_mega", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"megaForm\":\"Garchomp-Mega-X\"", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_mega_and_tera", JS_CALC_RULESET_CHAMPIONS, SP("\"species\":\"Garchomp\",\"megaForm\":\"Garchomp-Mega\",\"teraType\":\"Fire\"", INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_gen69_request", JS_CALC_RULESET_CHAMPIONS, GEN(9, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, "")},
    {"champions_order_on_speed_tie", JS_CALC_RULESET_CHAMPIONS, SP(GARCHOMP_SP, GARCHOMP_SP, "\"name\":\"Payback\"", "")},
    {"champions_multi_strike_into_spicy_spray", JS_CALC_RULESET_CHAMPIONS,
     SP(NEUTRAL("Cinccino", "Skill Link"), "\"species\":\"Scovillain\",\"megaForm\":\"Scovillain-Mega\"", "\"name\":\"Tail Slap\"", "")},
    {"gen9_shielded_rivalry_without_genders", JS_CALC_RULESET_GEN69,
     GEN(9, NEUTRAL("Luxray", "Rivalry") ",\"item\":\"Ability Shield\"", NEUTRAL("Weezing", "Neutralizing Gas"), "\"name\":\"Crunch\"", "")},
    {"champions_gmax", JS_CALC_RULESET_CHAMPIONS, SP(NEUTRAL("Charizard-Gmax", "Blaze"), INCINEROAR_SP, EARTHQUAKE, "")},
    {"champions_malformed", JS_CALC_RULESET_CHAMPIONS, "{not json"},
    {"gen69_gen5", JS_CALC_RULESET_GEN69, GEN(5, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, "")},
    {"gen69_mega_in_gen9", JS_CALC_RULESET_GEN69, GEN(9, "\"species\":\"Garchomp\",\"megaForm\":\"Garchomp-Mega\"", NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, "")},
    {"gen69_tera_in_gen8", JS_CALC_RULESET_GEN69, GEN(8, "\"species\":\"Garchomp\",\"teraType\":\"Fire\"", NEUTRAL("Sylveon", "Pixilate"), EARTHQUAKE, "")},
    {"gen69_z_without_crystal", JS_CALC_RULESET_GEN69, GEN(7, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Sylveon", "Pixilate"), "\"name\":\"Earthquake\",\"useZ\":true", "")},
    {"gen69_champions_request", JS_CALC_RULESET_GEN69, SP(GARCHOMP_SP, INCINEROAR_SP, EARTHQUAKE, "")},
    {"gen69_unmodelled_move", JS_CALC_RULESET_GEN69, GEN(9, NEUTRAL("Garchomp", "Rough Skin"), NEUTRAL("Sylveon", "Pixilate"), "\"name\":\"Counter\"", "")},
    {"gen69_malformed", JS_CALC_RULESET_GEN69, "[]"},
};
#define REJECTED_COUNT ((int)(sizeof(REJECTED) / sizeof(REJECTED[0])))

static void check_rejected(const Rejected* r) {
    g_fixture = r->name;
    jl_value* doc = run(r->ruleset, r->request);
    const jl_value* error = jl_get(doc, "error");
    check("success is false", jl_is_bool(jl_get(doc, "success")) && !jl_bool(jl_get(doc, "success")));
    check("error message", jl_is_str(error) && jl_str(error)[0] != '\0');
    check("no damage", jl_get(doc, "damageByHit") == NULL);
    jl_free(doc);
}

int main(void) {
    printf("===================================================\n");
    printf("  DualDex QuickJS Champions + Gen 6-9 calculator suite (host)\n");
    printf("===================================================\n");

    char* champions = read_file_to_string(CHAMPIONS_BUNDLE_PATH);
    char* gen69 = read_file_to_string(GEN69_BUNDLE_PATH);
    if (!champions || !gen69) {
        printf(ANSI_RED "Failed to read %s / %s - the shipped bundles must be present\n" ANSI_RESET,
               CHAMPIONS_BUNDLE_PATH, GEN69_BUNDLE_PATH);
        free(champions);
        free(gen69);
        return 1;
    }
    check("CHAMPIONS init", js_calc_init_ruleset(JS_CALC_RULESET_CHAMPIONS, champions));
    check("GEN69 init", js_calc_init_ruleset(JS_CALC_RULESET_GEN69, gen69));

    printf("-- damage goldens (all rolls) --\n");
    for (int i = 0; i < FIXTURE_COUNT; i++) run_fixture(&FIXTURES[i]);
    printf("-- stats and Speed --\n");
    check_champions_stats_and_speed();
    printf("-- fail-closed validation --\n");
    for (int i = 0; i < REJECTED_COUNT; i++) check_rejected(&REJECTED[i]);

    /* The two rulesets are separate contexts: freeing one leaves the other working. */
    js_calc_cleanup_ruleset(JS_CALC_RULESET_CHAMPIONS);
    g_fixture = "isolation";
    check("CHAMPIONS is gone after cleanup", js_calc_calculate_ruleset(JS_CALC_RULESET_CHAMPIONS, FIXTURES[0].request) == NULL);
    run_fixture(&FIXTURES[FIXTURE_COUNT - 1]);
    js_calc_cleanup_all();

    free(champions);
    free(gen69);

    printf("---------------------------------------------------\n");
    if (g_failed == 0 && g_passed > 0) {
        printf(ANSI_GREEN "Champions + Gen 6-9 calculator suite: %d checks passed" ANSI_RESET "\n", g_passed);
        return 0;
    }
    printf(ANSI_RED "Champions + Gen 6-9 calculator suite: %d passed, %d FAILED" ANSI_RESET "\n", g_passed, g_failed);
    return 1;
}
