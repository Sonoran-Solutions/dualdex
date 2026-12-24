/*
 * DualDex native QuickJS Gen 4-5 (DPPt / HGSS / BW / B2W2) calculator suite.
 *
 * Runs the REAL engine (native/src/js_calc_engine.c) against the pinned QuickJS
 * submodule and the shipped app/src/main/assets/gen45_calc_bundle.js in
 * JS_CALC_RULESET_GEN45. Driven by `./ci.sh test` (calc_test()), which fails
 * closed when this binary exits non-zero. ROM-free.
 *
 * Expected-value provenance
 * -------------------------
 * The 16-roll literals are not engine output. They were evaluated from the
 * formulas below by the reference chains in tools/calc-bundler/test_gen45_calc.js
 * (`--dump`), which take hand-written operands per case and share no code or data
 * with the bundle. Operands are next to each case there.
 *
 *   HP    = floor((2*base + IV + floor(EV/4)) * L / 100) + L + 10
 *   other = floor((floor((2*base + IV + floor(EV/4)) * L / 100) + 5) * nature)
 *
 *   Gen 4: base = floor(floor(floor(2*L/5 + 2) * BP * A / D) / 50)
 *     -> burn /2 -> screen (1/2, Doubles 2/3) -> spread *3/4 -> weather -> +2
 *     -> crit x2 (Sniper x3) -> Life Orb *1.3 -> *r/100, r = 85..100 -> STAB *1.5
 *     -> each defending type; floor() after every step; D is halved by Explosion.
 *   Gen 5: base = the same quotient + 2 -> spread 0xC00 -> weather -> crit x2
 *     -> floor(*r/100) -> STAB 0x1800 -> type (floor) -> burn /2 -> final modifier;
 *     0x-values are /4096 and round to nearest, halves down; D is never halved.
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

#define DEFAULT_BUNDLE_PATH "app/src/main/assets/calc_bundle.js"
#define GEN12_BUNDLE_PATH "app/src/main/assets/gen12_calc_bundle.js"
#define GEN45_BUNDLE_PATH "app/src/main/assets/gen45_calc_bundle.js"

#define ROLL_COUNT 16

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

typedef struct {
    const char* name;
    const char* request;
    int gen;
    int doubles;
    int rolls[ROLL_COUNT];
} gen45_fixture;

static const gen45_fixture FIXTURES[] = {
    {"g4 Garchomp Outrage vs Metagross (Steel resists)",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {78, 79, 80, 81, 82, 83, 84, 85, 86, 87, 87, 89, 90, 90, 91, 93}},
    {"g4 Garchomp Earthquake vs Heatran (4x)",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Heatran\",\"level\":100},"
     "\"move\":{\"name\":\"Earthquake\"},\"field\":{}}", 4, 0,
     {624, 628, 640, 648, 652, 660, 664, 676, 684, 688, 696, 708, 712, 720, 724, 736}},
    {"g4 Choice Band Outrage vs Latios",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"item\":\"Choice Band\"},"
     "\"defender\":{\"species\":\"Latios\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {708, 716, 722, 732, 740, 750, 756, 764, 774, 782, 792, 798, 806, 816, 824, 834}},
    {"g4 Life Orb Close Combat vs Blissey",
     "{\"gen\":4,\"attacker\":{\"species\":\"Infernape\",\"level\":100,\"evs\":{\"atk\":252},\"item\":\"Life Orb\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":100,\"nature\":\"Bold\",\"evs\":{\"def\":252}},"
     "\"move\":{\"name\":\"Close Combat\"},\"field\":{}}", 4, 0,
     {794, 804, 812, 822, 830, 840, 848, 860, 870, 878, 888, 896, 906, 914, 924, 936}},
    {"g4 Explosion halves Defense",
     "{\"gen\":4,\"attacker\":{\"species\":\"Metagross\",\"level\":100,\"nature\":\"Adamant\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Explosion\"},\"field\":{}}", 4, 0,
     {670, 678, 686, 694, 702, 710, 717, 725, 733, 741, 749, 757, 765, 773, 781, 789}},
    {"g4 Self-Destruct halves Defense",
     "{\"gen\":4,\"attacker\":{\"species\":\"Snorlax\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Self-Destruct\"},\"field\":{}}", 4, 0,
     {510, 516, 522, 528, 534, 540, 546, 552, 558, 564, 570, 576, 582, 588, 594, 600}},
    {"g4 Sandstorm Rock SpD 1.5x (Surf vs Tyranitar)",
     "{\"gen\":4,\"attacker\":{\"species\":\"Starmie\",\"level\":100,\"evs\":{\"spa\":252}},"
     "\"defender\":{\"species\":\"Tyranitar\",\"level\":100},"
     "\"move\":{\"name\":\"Surf\"},\"field\":{\"weather\":\"Sand\"}}", 4, 0,
     {174, 176, 180, 180, 182, 186, 186, 188, 192, 192, 194, 198, 198, 200, 204, 206}},
    {"g4 Rain Surf vs Tyranitar",
     "{\"gen\":4,\"attacker\":{\"species\":\"Starmie\",\"level\":100,\"evs\":{\"spa\":252}},"
     "\"defender\":{\"species\":\"Tyranitar\",\"level\":100},"
     "\"move\":{\"name\":\"Surf\"},\"field\":{\"weather\":\"Rain\"}}", 4, 0,
     {390, 392, 398, 402, 408, 410, 416, 420, 426, 428, 434, 438, 444, 446, 452, 458}},
    {"g4 Sniper crit 3x",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100,\"ability\":\"Sniper\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\",\"isCrit\":true},\"field\":{}}", 4, 0,
     {229, 231, 234, 237, 240, 243, 244, 247, 250, 253, 256, 258, 261, 264, 267, 270}},
    {"g4 ordinary crit 2x",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100,\"ability\":\"Battle Armor\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\",\"isCrit\":true},\"field\":{}}", 4, 0,
     {153, 154, 156, 157, 159, 162, 163, 165, 166, 168, 171, 172, 174, 175, 177, 180}},
    {"g4 crit ignores Reflect and a positive Def stage",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100,\"boosts\":{\"def\":2}},"
     "\"move\":{\"name\":\"Night Slash\",\"isCrit\":true},\"field\":{\"defenderSide\":{\"isReflect\":true}}}", 4, 0,
     {153, 154, 156, 157, 159, 162, 163, 165, 166, 168, 171, 172, 174, 175, 177, 180}},
    {"g4 Reflect in Singles",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\"},\"field\":{\"defenderSide\":{\"isReflect\":true}}}", 4, 0,
     {39, 39, 39, 40, 40, 40, 42, 42, 42, 43, 43, 43, 45, 45, 45, 46}},
    {"g4 Light Screen does not cover a physical move",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\"},\"field\":{\"defenderSide\":{\"isLightScreen\":true}}}", 4, 0,
     {76, 76, 78, 78, 79, 81, 81, 82, 82, 84, 85, 85, 87, 87, 88, 90}},
    {"g4 burn halves physical damage",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"status\":\"brn\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {108, 109, 109, 111, 112, 114, 115, 117, 118, 118, 120, 121, 123, 124, 126, 127}},
    {"g4 +2 Atk vs +1 Def",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"boosts\":{\"atk\":2}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100,\"boosts\":{\"def\":1}},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {286, 289, 292, 297, 300, 303, 306, 310, 313, 316, 319, 324, 327, 330, 333, 337}},
    {"g4 Platinum: Cynthia Lv62 Garchomp Dragon Rush vs Lv60 Infernape",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":62},"
     "\"defender\":{\"species\":\"Infernape\",\"level\":60},"
     "\"move\":{\"name\":\"Dragon Rush\"},\"field\":{}}", 4, 0,
     {115, 117, 118, 120, 120, 121, 123, 124, 126, 127, 129, 130, 132, 133, 135, 136}},
    {"g4 HGSS: Lance Lv50 Dragonite Outrage vs Lv48 Typhlosion",
     "{\"gen\":4,\"attacker\":{\"species\":\"Dragonite\",\"level\":50},"
     "\"defender\":{\"species\":\"Typhlosion\",\"level\":48},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {111, 112, 114, 115, 117, 118, 120, 120, 121, 123, 124, 126, 127, 129, 130, 132}},
    {"g4 Hidden Power with perfect IVs is Dark 70",
     "{\"gen\":4,\"attacker\":{\"species\":\"Starmie\",\"level\":100,\"ivs\":{\"hp\":31,\"atk\":31,\"def\":31,\"spa\":31,\"spd\":31,\"spe\":31}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Hidden Power\"},\"field\":{}}", 4, 0,
     {56, 56, 57, 58, 58, 59, 60, 60, 61, 62, 62, 63, 64, 64, 65, 66}},
    {"g4 Doubles Earthquake spread 0.75x",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Earthquake\"},\"field\":{\"gameType\":\"Doubles\"}}", 4, 1,
     {194, 198, 198, 200, 204, 206, 210, 210, 212, 216, 218, 218, 222, 224, 228, 230}},
    {"g4 Doubles Reflect 2/3",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\"},\"field\":{\"gameType\":\"Doubles\",\"defenderSide\":{\"isReflect\":true}}}", 4, 1,
     {51, 51, 51, 52, 52, 54, 54, 54, 55, 55, 57, 57, 57, 58, 58, 60}},
    {"g4 Doubles Helping Hand + Earthquake",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Earthquake\"},\"field\":{\"gameType\":\"Doubles\",\"attackerSide\":{\"isHelpingHand\":true}}}", 4, 1,
     {294, 296, 300, 306, 308, 312, 314, 318, 320, 326, 330, 332, 336, 338, 342, 348}},
    {"g4 Doubles Explosion spread and halved Defense",
     "{\"gen\":4,\"attacker\":{\"species\":\"Metagross\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Explosion\"},\"field\":{\"gameType\":\"Doubles\"}}", 4, 1,
     {380, 385, 389, 394, 398, 403, 407, 412, 416, 421, 425, 430, 434, 439, 443, 448}},
    {"g5 Garchomp Outrage vs Hydreigon",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Hydreigon\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 5, 0,
     {428, 434, 440, 444, 450, 456, 458, 464, 470, 474, 480, 486, 488, 494, 500, 506}},
    {"g5 Explosion does NOT halve Defense",
     "{\"gen\":5,\"attacker\":{\"species\":\"Metagross\",\"level\":100,\"nature\":\"Adamant\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Explosion\"},\"field\":{}}", 5, 0,
     {335, 339, 343, 347, 351, 355, 359, 363, 367, 371, 375, 379, 383, 387, 391, 395}},
    {"g5 Flying Gem Acrobatics (110 BP, 1.5x)",
     "{\"gen\":5,\"attacker\":{\"species\":\"Gliscor\",\"level\":100,\"item\":\"Flying Gem\"},"
     "\"defender\":{\"species\":\"Conkeldurr\",\"level\":100},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {356, 360, 362, 368, 372, 378, 380, 384, 390, 392, 398, 402, 404, 410, 414, 420}},
    {"g5 Fighting Gem Close Combat",
     "{\"gen\":5,\"attacker\":{\"species\":\"Terrakion\",\"level\":100,\"item\":\"Fighting Gem\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Close Combat\"},\"field\":{}}", 5, 0,
     {262, 267, 270, 273, 276, 279, 282, 285, 288, 291, 294, 297, 300, 303, 306, 310}},
    {"g5 a Gem of another type does nothing",
     "{\"gen\":5,\"attacker\":{\"species\":\"Terrakion\",\"level\":100,\"item\":\"Fire Gem\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Close Combat\"},\"field\":{}}", 5, 0,
     {177, 178, 180, 183, 184, 187, 189, 190, 193, 195, 198, 199, 201, 204, 205, 208}},
    {"g5 Psyshock targets Defense",
     "{\"gen\":5,\"attacker\":{\"species\":\"Reuniclus\",\"level\":100},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":100},"
     "\"move\":{\"name\":\"Psyshock\"},\"field\":{}}", 5, 0,
     {439, 444, 450, 454, 460, 465, 469, 475, 480, 486, 490, 496, 501, 507, 511, 517}},
    {"g5 Psystrike targets Defense",
     "{\"gen\":5,\"attacker\":{\"species\":\"Mewtwo\",\"level\":100},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":100},"
     "\"move\":{\"name\":\"Psystrike\"},\"field\":{}}", 5, 0,
     {660, 667, 675, 682, 691, 699, 706, 714, 721, 729, 738, 745, 753, 760, 768, 777}},
    {"g5 Secret Sword targets Defense",
     "{\"gen\":5,\"attacker\":{\"species\":\"Keldeo\",\"level\":100},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":100},"
     "\"move\":{\"name\":\"Secret Sword\"},\"field\":{}}", 5, 0,
     {956, 968, 980, 990, 1002, 1014, 1026, 1034, 1046, 1058, 1070, 1080, 1092, 1104, 1116, 1128}},
    {"g5 Foul Play uses the defender Attack and its stages",
     "{\"gen\":5,\"attacker\":{\"species\":\"Sableye\",\"level\":100},"
     "\"defender\":{\"species\":\"Haxorus\",\"level\":100,\"boosts\":{\"atk\":2}},"
     "\"move\":{\"name\":\"Foul Play\"},\"field\":{}}", 5, 0,
     {312, 315, 319, 322, 327, 330, 333, 337, 340, 345, 348, 352, 355, 360, 363, 367}},
    {"g5 Gyro Ball power from Speed",
     "{\"gen\":5,\"attacker\":{\"species\":\"Ferrothorn\",\"level\":100},"
     "\"defender\":{\"species\":\"Terrakion\",\"level\":100},"
     "\"move\":{\"name\":\"Gyro Ball\"},\"field\":{}}", 5, 0,
     {186, 188, 192, 194, 194, 198, 200, 204, 204, 206, 210, 212, 212, 216, 218, 222}},
    {"g5 Electro Ball power from Speed (ratio 3.x -> 120)",
     "{\"gen\":5,\"attacker\":{\"species\":\"Jolteon\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100,\"boosts\":{\"spe\":-1}},"
     "\"move\":{\"name\":\"Electro Ball\",\"overrides\":{\"type\":\"Normal\"}},\"field\":{}}", 5, 0,
     {68, 69, 70, 71, 72, 72, 73, 74, 75, 76, 76, 77, 78, 79, 80, 81}},
    {"g5 Heavy Slam power from weight",
     "{\"gen\":5,\"attacker\":{\"species\":\"Aggron\",\"level\":100},"
     "\"defender\":{\"species\":\"Garchomp\",\"level\":100},"
     "\"move\":{\"name\":\"Heavy Slam\"},\"field\":{}}", 5, 0,
     {99, 100, 100, 102, 103, 105, 105, 106, 108, 109, 111, 111, 112, 114, 115, 117}},
    {"g5 Heat Crash power from weight",
     "{\"gen\":5,\"attacker\":{\"species\":\"Emboar\",\"level\":100},"
     "\"defender\":{\"species\":\"Serperior\",\"level\":100},"
     "\"move\":{\"name\":\"Heat Crash\"},\"field\":{}}", 5, 0,
     {162, 164, 164, 168, 168, 170, 174, 174, 176, 180, 180, 182, 186, 186, 188, 192}},
    {"g5 Life Orb final modifier 5324/4096",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"item\":\"Life Orb\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 5, 0,
     {278, 282, 286, 289, 292, 296, 298, 302, 305, 308, 312, 316, 317, 321, 325, 329}},
    {"g5 Sniper crit 3x",
     "{\"gen\":5,\"attacker\":{\"species\":\"Drapion\",\"level\":100,\"ability\":\"Sniper\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\",\"isCrit\":true},\"field\":{}}", 5, 0,
     {229, 231, 234, 235, 238, 243, 244, 247, 249, 252, 256, 258, 261, 262, 265, 270}},
    {"g5 Eviolite 1.5x Def and SpD",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Dusclops\",\"level\":100,\"item\":\"Eviolite\"},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 5, 0,
     {105, 106, 108, 109, 109, 111, 112, 114, 115, 117, 117, 118, 120, 121, 123, 124}},
    {"g5 Sandstorm Rock SpD 1.5x",
     "{\"gen\":5,\"attacker\":{\"species\":\"Starmie\",\"level\":100},"
     "\"defender\":{\"species\":\"Tyranitar\",\"level\":100},"
     "\"move\":{\"name\":\"Surf\"},\"field\":{\"weather\":\"Sand\"}}", 5, 0,
     {138, 140, 140, 144, 144, 146, 150, 150, 152, 152, 156, 156, 158, 158, 162, 164}},
    {"g5 burn",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"status\":\"brn\"},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 5, 0,
     {107, 108, 110, 111, 112, 114, 114, 116, 117, 118, 120, 121, 122, 123, 125, 126}},
    {"g5 Doubles Helping Hand + spread Earthquake",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Earthquake\"},\"field\":{\"gameType\":\"Doubles\",\"attackerSide\":{\"isHelpingHand\":true}}}", 5, 1,
     {290, 294, 300, 302, 306, 308, 312, 314, 318, 324, 326, 330, 332, 336, 338, 344}},
    {"g5 Doubles Friend Guard 0.75x",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{\"gameType\":\"Doubles\",\"defenderSide\":{\"isFriendGuard\":true}}}", 5, 1,
     {58, 59, 60, 61, 61, 62, 63, 64, 64, 65, 65, 67, 67, 67, 68, 70}},
    {"g5 Doubles Reflect 0xA8F",
     "{\"gen\":5,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\"},\"field\":{\"gameType\":\"Doubles\",\"defenderSide\":{\"isReflect\":true}}}", 5, 1,
     {50, 50, 51, 51, 52, 53, 53, 54, 54, 55, 56, 56, 57, 57, 58, 59}},
    {"g5 Payback: slower attacker, 100 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Conkeldurr\",\"level\":100},"
     "\"defender\":{\"species\":\"Jellicent\",\"level\":100},"
     "\"move\":{\"name\":\"Payback\"},\"field\":{}}", 5, 0,
     {258, 260, 264, 266, 270, 272, 276, 278, 282, 284, 288, 290, 294, 296, 300, 304}},
    {"g5 Payback under Trick Room: the slower attacker moves first, 50 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Conkeldurr\",\"level\":100},"
     "\"defender\":{\"species\":\"Jellicent\",\"level\":100},"
     "\"move\":{\"name\":\"Payback\"},\"field\":{\"isTrickRoom\":true}}", 5, 0,
     {130, 132, 132, 134, 136, 138, 140, 140, 142, 144, 146, 146, 148, 150, 152, 154}},
    {"g5 Payback under Trick Room: the faster attacker moves last, 100 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Weavile\",\"level\":100},"
     "\"defender\":{\"species\":\"Jellicent\",\"level\":100},"
     "\"move\":{\"name\":\"Payback\"},\"field\":{\"isTrickRoom\":true}}", 5, 0,
     {338, 342, 344, 350, 354, 356, 362, 366, 368, 374, 378, 380, 386, 390, 392, 398}},
    {"Renegade Platinum Fairy/Flying Togekiss: Dragon does nothing",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Togekiss\",\"level\":100,\"overrides\":{\"types\":[\"Fairy\",\"Flying\"]}},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{},\"allowFairyOverride\":true}", 4, 0,
     {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}},
    {"Renegade Platinum Togekiss Moonblast vs Garchomp",
     "{\"gen\":4,\"attacker\":{\"species\":\"Togekiss\",\"level\":100,\"overrides\":{\"types\":[\"Fairy\",\"Flying\"]}},"
     "\"defender\":{\"species\":\"Garchomp\",\"level\":100},"
     "\"move\":{\"name\":\"Moonblast\",\"isCustom\":true,\"overrides\":{\"type\":\"Fairy\",\"basePower\":95,\"category\":\"Special\",\"target\":\"normal\"}},\"field\":{},\"allowFairyOverride\":true}", 4, 0,
     {272, 276, 278, 284, 288, 290, 294, 296, 300, 302, 306, 308, 312, 314, 318, 324}},
    {"Fairy is hit super effectively by Poison and Steel",
     "{\"gen\":4,\"attacker\":{\"species\":\"Metagross\",\"level\":100},"
     "\"defender\":{\"species\":\"Clefable\",\"level\":100,\"overrides\":{\"types\":[\"Fairy\"]}},"
     "\"move\":{\"name\":\"Meteor Mash\"},\"field\":{},\"allowFairyOverride\":true}", 4, 0,
     {362, 366, 372, 374, 380, 384, 390, 392, 396, 402, 404, 410, 414, 420, 422, 428}},
    {"the Fairy flag alone changes nothing else (Steel still resists Dark)",
     "{\"gen\":4,\"attacker\":{\"species\":\"Drapion\",\"level\":100},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100},"
     "\"move\":{\"name\":\"Night Slash\"},\"field\":{},\"allowFairyOverride\":true}", 4, 0,
     {55, 55, 57, 57, 58, 58, 60, 60, 60, 61, 61, 63, 63, 64, 64, 66}},
    {"baseStats override",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252},\"overrides\":{\"baseStats\":{\"hp\":108,\"atk\":150,\"def\":95,\"spa\":80,\"spd\":85,\"spe\":102}}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {238, 241, 244, 247, 250, 253, 256, 258, 261, 264, 267, 270, 273, 276, 279, 282}},
    {"move basePower, type and category overrides",
     "{\"gen\":4,\"attacker\":{\"species\":\"Luxray\",\"level\":100},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100},"
     "\"move\":{\"name\":\"Cut\",\"overrides\":{\"type\":\"Bug\",\"basePower\":80,\"category\":\"Special\"}},\"field\":{}}", 4, 0,
     {61, 61, 62, 63, 64, 64, 65, 66, 66, 67, 68, 69, 69, 70, 71, 72}},
    {"single-type override drops the second stock type",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100,\"overrides\":{\"types\":[\"Psychic\"]}},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {157, 159, 160, 163, 165, 166, 168, 171, 172, 174, 175, 178, 180, 181, 183, 186}},
    {"ability override (Levitate)",
     "{\"gen\":5,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Metagross\",\"level\":100,\"ability\":\"Clear Body\",\"overrides\":{\"ability\":\"Levitate\"}},"
     "\"move\":{\"name\":\"Earthquake\"},\"field\":{}}", 5, 0,
     {0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}},
    {"BB2 Redux Fairy in Gen 5 maths",
     "{\"gen\":5,\"attacker\":{\"species\":\"Gardevoir\",\"level\":100,\"overrides\":{\"types\":[\"Psychic\",\"Fairy\"]}},"
     "\"defender\":{\"species\":\"Hydreigon\",\"level\":100},"
     "\"move\":{\"name\":\"Moonblast\",\"isCustom\":true,\"overrides\":{\"type\":\"Fairy\",\"basePower\":95,\"category\":\"Special\",\"target\":\"normal\"}},\"field\":{},\"allowFairyOverride\":true}", 5, 0,
     {540, 552, 556, 564, 568, 576, 580, 588, 592, 600, 604, 612, 616, 624, 628, 640}},
    {"liveStats replace derived stats and stages still apply",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"liveStats\":{\"atk\":300},\"boosts\":{\"atk\":1}},"
     "\"defender\":{\"species\":\"Swampert\",\"level\":100,\"liveStats\":{\"hp\":400,\"def\":200},\"curHP\":399},"
     "\"move\":{\"name\":\"Outrage\"},\"field\":{}}", 4, 0,
     {289, 294, 297, 300, 303, 307, 310, 313, 318, 321, 324, 327, 331, 334, 337, 342}},
    {"g5 Acrobatics with nothing held is 110 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Crobat\",\"level\":50},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {228, 229, 232, 235, 238, 241, 243, 246, 249, 252, 255, 256, 259, 262, 265, 268}},
    {"g5 Acrobatics with an inert held item is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Crobat\",\"level\":50,\"hasInertHeldItem\":true},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {114, 115, 117, 118, 120, 121, 121, 123, 124, 126, 127, 129, 130, 132, 133, 135}},
    {"g5 Acrobatics with Klutz and nothing held is 110 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Klutz\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {160, 162, 163, 165, 168, 169, 171, 172, 175, 177, 178, 180, 183, 184, 186, 189}},
    {"g5 Acrobatics with Klutz and an inert held item is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Klutz\",\"hasInertHeldItem\":true},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {81, 82, 82, 84, 84, 85, 87, 87, 88, 90, 90, 91, 93, 93, 94, 96}},
    {"g5 Acrobatics with Klutz and Leftovers is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Klutz\",\"item\":\"Leftovers\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {81, 82, 82, 84, 84, 85, 87, 87, 88, 90, 90, 91, 93, 93, 94, 96}},
    {"g5 Acrobatics with Klutz and Macho Brace is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Klutz\",\"item\":\"Macho Brace\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {81, 82, 82, 84, 84, 85, 87, 87, 88, 90, 90, 91, 93, 93, 94, 96}},
    {"g5 Acrobatics with Klutz and an unused Flying Gem is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Klutz\",\"item\":\"Flying Gem\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {81, 82, 82, 84, 84, 85, 87, 87, 88, 90, 90, 91, 93, 93, 94, 96}},
    {"g5 Acrobatics with Unaware and an inert held item is 55 BP",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Unaware\",\"hasInertHeldItem\":true},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {81, 82, 82, 84, 84, 85, 87, 87, 88, 90, 90, 91, 93, 93, 94, 96}},
    {"g5 Acrobatics with Unaware and a used Flying Gem is 110 BP x1.5",
     "{\"gen\":5,\"attacker\":{\"species\":\"Swoobat\",\"level\":50,\"ability\":\"Unaware\",\"item\":\"Flying Gem\"},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Acrobatics\"},\"field\":{}}", 5, 0,
     {238, 241, 244, 247, 250, 253, 256, 258, 261, 264, 267, 270, 273, 276, 279, 282}},
    {"g5 Frost Breath crits unasked",
     "{\"gen\":5,\"attacker\":{\"species\":\"Cloyster\",\"level\":50},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Frost Breath\",\"isCrit\":false},\"field\":{}}", 5, 0,
     {33, 33, 33, 33, 34, 34, 34, 34, 36, 36, 36, 36, 37, 37, 37, 39}},
    {"g5 Storm Throw crits unasked",
     "{\"gen\":5,\"attacker\":{\"species\":\"Cloyster\",\"level\":50},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50},"
     "\"move\":{\"name\":\"Storm Throw\",\"isCrit\":false},\"field\":{}}", 5, 0,
     {234, 236, 240, 242, 244, 248, 250, 252, 256, 258, 262, 264, 266, 270, 272, 276}},
    {"g5 Battle Armor stops the Storm Throw crit",
     "{\"gen\":5,\"attacker\":{\"species\":\"Cloyster\",\"level\":50},"
     "\"defender\":{\"species\":\"Blissey\",\"level\":50,\"ability\":\"Battle Armor\"},"
     "\"move\":{\"name\":\"Storm Throw\",\"isCrit\":false},\"field\":{}}", 5, 0,
     {116, 118, 120, 120, 122, 124, 124, 126, 128, 128, 130, 132, 132, 134, 136, 138}},
};
#define FIXTURE_COUNT ((int)(sizeof(FIXTURES) / sizeof(FIXTURES[0])))

static void run_fixture(const gen45_fixture* f) {
    g_fixture = f->name;
    char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN45, f->request);
    jl_value* doc = out ? jl_parse(out) : NULL;
    check_condition("engine returned valid JSON", doc != NULL);
    if (doc) {
        const jl_value* success = jl_get(doc, "success");
        check_condition("success is true", jl_is_bool(success) && jl_bool(success));
        if (!jl_bool(success)) {
            const char* error = jl_str(jl_get(doc, "error"));
            printf("    error: %s\n", error ? error : "(none)");
        }
        check_json_int("gen", f->gen, jl_get(doc, "gen"));
        check_str("ruleset", f->gen == 4 ? "gen4_dppt_hgss" : "gen5_bw_b2w2", jl_str(jl_get(doc, "ruleset")));
        check_str("gameType", f->doubles ? "Doubles" : "Singles", jl_str(jl_get(doc, "gameType")));
        const jl_value* damage = jl_get(doc, "damage");
        check_condition("damage is an array", jl_is_arr(damage));
        check_int("damage roll count", ROLL_COUNT, jl_len(damage));
        for (int i = 0; i < ROLL_COUNT && jl_len(damage) == ROLL_COUNT; i++) {
            char field[32];
            snprintf(field, sizeof(field), "damage[%d]", i);
            check_json_int(field, f->rolls[i], jl_at(damage, i));
        }
        check_json_int("minDamage", f->rolls[0], jl_get(doc, "minDamage"));
        check_json_int("maxDamage", f->rolls[ROLL_COUNT - 1], jl_get(doc, "maxDamage"));
        jl_free(doc);
    }
    free(out);
}

/* Fail-closed validation: every request must produce {"success":false,"error":"..."}. */
#define CHOMP(extra) "\"attacker\":{\"species\":\"Garchomp\",\"level\":100" extra "},"
#define GROSS(extra) "\"defender\":{\"species\":\"Metagross\",\"level\":100" extra "},"
#define OUTRAGE "\"move\":{\"name\":\"Outrage\"}"
static const char* const REJECTED_REQUESTS[] = {
    "not json",
    "{\"gen\":3," CHOMP("") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP("") GROSS("") OUTRAGE ",\"field\":{\"gameType\":\"doubles\"}}",
    "{\"gen\":5," CHOMP("") GROSS("") OUTRAGE ",\"field\":{\"gameType\":\"Triples\"}}",
    "{\"gen\":4," CHOMP(",\"level\":NaN") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP(",\"ivs\":{\"atk\":32}") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP(",\"boosts\":{\"atk\":7}") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP(",\"liveStats\":{\"atk\":1000}") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP(",\"ability\":\"Sheer Force\"") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP("") GROSS(",\"overrides\":{\"types\":[\"Fairy\"]}") OUTRAGE "}",
    "{\"gen\":5," CHOMP("") GROSS(",\"overrides\":{\"types\":[\"Fairy\"]}") OUTRAGE ",\"allowFairyOverride\":false}",
    "{\"gen\":4," CHOMP("") GROSS("") "\"move\":{\"name\":\"Psyshock\"}}",
    "{\"gen\":4," CHOMP("") GROSS("") "\"move\":{\"name\":\"Swords Dance\"}}",
    /* Names inherited from Object.prototype are not records. */
    "{\"gen\":4," CHOMP("") GROSS("") "\"move\":{\"name\":\"constructor\"}}",
    "{\"gen\":5," CHOMP("") GROSS("") "\"move\":{\"name\":\"constructor\"}}",
    "{\"gen\":5," CHOMP("") GROSS("") "\"move\":{\"name\":\"__proto__\"}}",
    "{\"gen\":4," CHOMP(",\"ability\":\"constructor\"") GROSS("") OUTRAGE "}",
    "{\"gen\":5," CHOMP(",\"ability\":\"toString\"") GROSS("") OUTRAGE "}",
    "{\"gen\":4," CHOMP(",\"item\":\"constructor\"") GROSS("") OUTRAGE "}",
    "{\"gen\":5," CHOMP(",\"item\":\"valueOf\"") GROSS("") OUTRAGE "}",
    "{\"gen\":5," CHOMP(",\"nature\":\"constructor\"") GROSS("") OUTRAGE "}",
    "{\"gen\":5,\"attacker\":{\"species\":\"constructor\"}," GROSS("") OUTRAGE "}",
    /* Always typeless. */
    "{\"gen\":4," CHOMP("") GROSS("") "\"move\":{\"name\":\"Future Sight\",\"overrides\":{\"type\":\"Normal\"}}}",
    "{\"gen\":4," CHOMP("") GROSS("") "\"move\":{\"name\":\"Doom Desire\",\"overrides\":{\"type\":\"Normal\"}}}",
    "{\"gen\":5," CHOMP("") GROSS("") "\"move\":{\"name\":\"Struggle\",\"overrides\":{\"type\":\"Normal\"}}}",
    /* Would wrap around 16 bits. */
    "{\"gen\":5," CHOMP(",\"ability\":\"Huge Power\",\"boosts\":{\"atk\":6},\"liveStats\":{\"atk\":999}")
        "\"defender\":{\"species\":\"Blissey\",\"liveStats\":{\"def\":1}},"
        "\"move\":{\"name\":\"Earthquake\",\"isCrit\":true,\"overrides\":{\"basePower\":255}}}",
    "{\"gen\":5," CHOMP(",\"item\":\"Leftovers\",\"hasInertHeldItem\":true") GROSS("") OUTRAGE "}",
};
#define REJECTED_COUNT ((int)(sizeof(REJECTED_REQUESTS) / sizeof(REJECTED_REQUESTS[0])))

static void check_fail_closed(void) {
    char field[48];
    g_fixture = "gen45_fail_closed";
    for (int i = 0; i < REJECTED_COUNT; i++) {
        snprintf(field, sizeof(field), "rejected request #%d", i);
        char* out = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN45, REJECTED_REQUESTS[i]);
        jl_value* doc = out ? jl_parse(out) : NULL;
        const jl_value* success = jl_get(doc, "success");
        const jl_value* error = jl_get(doc, "error");
        check_condition(field, doc != NULL && jl_is_bool(success) && !jl_bool(success)
                                   && jl_is_str(error) && jl_str(error)[0] != '\0');
        jl_free(doc);
        free(out);
    }
}

static int succeeds(JsCalcRuleset ruleset, const char* request) {
    char* out = js_calc_calculate_ruleset(ruleset, request);
    jl_value* doc = out ? jl_parse(out) : NULL;
    int ok = doc != NULL && jl_bool(jl_get(doc, "success"));
    jl_free(doc);
    free(out);
    return ok;
}

/* All three contexts live together, and cleaning GEN45 leaves the others alone. */
static void check_isolation(const char* default_bundle, const char* gen12_bundle, const char* gen45_bundle) {
    static const char GEN1[] = "{\"gen\":1,\"attacker\":{\"species\":\"Tauros\"},"
                               "\"defender\":{\"species\":\"Snorlax\"},\"move\":{\"name\":\"Body Slam\"}}";
    static const char GEN3[] = "{\"gen\":3,\"attacker\":{\"species\":\"Machamp\",\"level\":50},"
                               "\"defender\":{\"species\":\"Snorlax\",\"level\":50},\"move\":{\"name\":\"Rock Slide\"}}";
    g_fixture = "gen45_isolation";
    check_condition("DEFAULT init", js_calc_init_ruleset(JS_CALC_RULESET_DEFAULT, default_bundle));
    check_condition("GEN12 init", js_calc_init_ruleset(JS_CALC_RULESET_GEN12, gen12_bundle));
    check_condition("DEFAULT answers Gen 3", succeeds(JS_CALC_RULESET_DEFAULT, GEN3));
    check_condition("GEN12 answers Gen 1", succeeds(JS_CALC_RULESET_GEN12, GEN1));
    check_condition("GEN45 answers Gen 4", succeeds(JS_CALC_RULESET_GEN45, FIXTURES[0].request));
    check_condition("GEN45 refuses Gen 1", !succeeds(JS_CALC_RULESET_GEN45, GEN1));
    check_condition("GEN12 refuses Gen 4", !succeeds(JS_CALC_RULESET_GEN12, FIXTURES[0].request));
    js_calc_cleanup_ruleset(JS_CALC_RULESET_GEN45);
    check_condition("GEN45 is gone after its cleanup",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN45, FIXTURES[0].request) == NULL);
    check_condition("DEFAULT survives", succeeds(JS_CALC_RULESET_DEFAULT, GEN3));
    check_condition("GEN12 survives", succeeds(JS_CALC_RULESET_GEN12, GEN1));
    check_condition("GEN45 re-init", js_calc_init_ruleset(JS_CALC_RULESET_GEN45, gen45_bundle));
    check_condition("GEN45 answers again", succeeds(JS_CALC_RULESET_GEN45, FIXTURES[0].request));
}

int main(void) {
    char* default_bundle = read_file_to_string(DEFAULT_BUNDLE_PATH);
    char* gen12_bundle = read_file_to_string(GEN12_BUNDLE_PATH);
    char* gen45_bundle = read_file_to_string(GEN45_BUNDLE_PATH);
    if (!default_bundle || !gen12_bundle || !gen45_bundle) {
        printf(ANSI_RED "[FAIL] cannot read a calculator bundle (run from the repo root)" ANSI_RESET "\n");
        return 1;
    }
    g_fixture = "gen45_init";
    check_condition("uninitialized GEN45 returns NULL",
                    js_calc_calculate_ruleset(JS_CALC_RULESET_GEN45, FIXTURES[0].request) == NULL);
    check_condition("GEN45 init", js_calc_init_ruleset(JS_CALC_RULESET_GEN45, gen45_bundle));

    for (int i = 0; i < FIXTURE_COUNT; i++) run_fixture(&FIXTURES[i]);
    check_fail_closed();
    check_isolation(default_bundle, gen12_bundle, gen45_bundle);

    js_calc_cleanup_all();
    free(default_bundle);
    free(gen12_bundle);
    free(gen45_bundle);
    printf("%sGen 4-5 QuickJS calculator suite: %d fixtures, %d checks passed, %d failed" ANSI_RESET "\n",
           g_failed ? ANSI_RED : ANSI_GREEN, FIXTURE_COUNT, g_passed, g_failed);
    return g_failed ? 1 : 0;
}
