/* Keep all five production bundles live in one process. Expected damage ranges
 * are the endpoints of the independently derived rolls in test_js_calc_gen12.c
 * (Rock Slide and Body Slam), test_js_calc_gen45.c (Earthquake) and
 * test_js_calc_modern.c (Dragon Darts split and Sword of Ruin). */
#include "calc_test_bundle.h"
#include "js_calc_engine.h"
#include "json_lite.h"

typedef struct {
    JsCalcRuleset slot;
    const char* path;
    const char* request;
    const char* ruleset;
    int min, max;
} Fixture;

static const Fixture fixtures[] = {
    {JS_CALC_RULESET_DEFAULT, "app/src/main/assets/calc_bundle.js",
     "{\"gen\":3,\"attacker\":{\"species\":\"Machamp\",\"level\":50,\"nature\":\"Hardy\"},"
     "\"defender\":{\"species\":\"Snorlax\",\"level\":50,\"nature\":\"Hardy\"},\"move\":{\"name\":\"Rock Slide\"}}",
     NULL, 51, 60},
    {JS_CALC_RULESET_GEN12, "app/src/main/assets/gen12_calc_bundle.js",
     "{\"gen\":1,\"attacker\":{\"species\":\"Tauros\",\"level\":50},"
     "\"defender\":{\"species\":\"Snorlax\",\"level\":50},\"move\":{\"name\":\"Body Slam\"}}",
     "gen1_rby", 68, 81},
    {JS_CALC_RULESET_GEN45, "app/src/main/assets/gen45_calc_bundle.js",
     "{\"gen\":4,\"attacker\":{\"species\":\"Garchomp\",\"level\":100,\"nature\":\"Jolly\",\"evs\":{\"atk\":252}},"
     "\"defender\":{\"species\":\"Heatran\",\"level\":100},\"move\":{\"name\":\"Earthquake\"},\"field\":{}}",
     "gen4_dppt_hgss", 624, 736},
    {JS_CALC_RULESET_CHAMPIONS, "app/src/main/assets/champions_calc_bundle.js",
     "{\"mode\":\"champions_sp\",\"attacker\":{\"species\":\"Dragapult\",\"ability\":\"Clear Body\",\"nature\":\"Serious\"},"
     "\"defender\":{\"species\":\"Snorlax\",\"ability\":\"Thick Fat\",\"nature\":\"Serious\"},"
     "\"move\":{\"name\":\"Dragon Darts\"},\"field\":{}}",
     "champions_sp", 48, 57},
    {JS_CALC_RULESET_GEN69, "app/src/main/assets/gen69_calc_bundle.js",
     "{\"gen\":9,\"attacker\":{\"species\":\"Chien-Pao\",\"ability\":\"Sword of Ruin\",\"nature\":\"Serious\"},"
     "\"defender\":{\"species\":\"Garchomp\",\"ability\":\"Rough Skin\",\"nature\":\"Serious\"},"
     "\"move\":{\"name\":\"Icicle Crash\"},\"field\":{}}",
     "gen9_sv", 312, 372}
};

_Static_assert(sizeof(fixtures) / sizeof(fixtures[0]) == JS_CALC_RULESET_COUNT, "missing ruleset fixture");

static bool matches(const jl_value* value, int expected) {
    return jl_is_num(value) && jl_num(value) == expected;
}

static bool check_damage(const Fixture* f) {
    char* out = js_calc_calculate_ruleset(f->slot, f->request);
    jl_value* doc = out ? jl_parse(out) : NULL;
    const jl_value* success = jl_get(doc, "success");
    const jl_value* name = jl_get(doc, "ruleset");
    const jl_value* damage = jl_get(doc, "damage");
    int rolls = f->slot == JS_CALC_RULESET_GEN12 ? 39 : 16;
    bool ok = jl_is_bool(success) && jl_bool(success) &&
              (!f->ruleset || (jl_is_str(name) && strcmp(jl_str(name), f->ruleset) == 0)) &&
              jl_is_arr(damage) && jl_len(damage) == rolls &&
              matches(jl_at(damage, 0), f->min) && matches(jl_at(damage, rolls - 1), f->max) &&
              matches(jl_get(doc, "minDamage"), f->min) && matches(jl_get(doc, "maxDamage"), f->max);
    if (!ok) fprintf(stderr, "%s: expected %d..%d, got %.512s\n", f->path, f->min, f->max, out ? out : "NULL");
    jl_free(doc);
    free(out);
    return ok;
}

int main(void) {
    int status = EXIT_FAILURE;
    for (int i = 0; i < JS_CALC_RULESET_COUNT; ++i) {
        const Fixture* f = &fixtures[i];
        char* bundle = read_file_to_string(f->path);
        bool ok = (int)f->slot == i && bundle && js_calc_init_ruleset(f->slot, bundle);
        free(bundle);
        if (!ok) {
            fprintf(stderr, "Failed to initialize slot %d with %s\n", i, f->path);
            goto done;
        }
    }

    /* Check every resident slot, then release one and replay all survivors.
     * In particular Champions must still work after Gen 4/5 is released. */
    for (int i = 0; i < JS_CALC_RULESET_COUNT; ++i) {
        for (int j = i; j < JS_CALC_RULESET_COUNT; ++j) {
            if (!check_damage(&fixtures[j])) goto done;
        }
        js_calc_cleanup_ruleset(fixtures[i].slot);
        char* stale = js_calc_calculate_ruleset(fixtures[i].slot, fixtures[i].request);
        if (stale) {
            fprintf(stderr, "Released slot %d still answered\n", i);
            free(stale);
            goto done;
        }
    }
    puts("QuickJS all rulesets: 5 isolated slots, 15 damage ranges and 5 cleanups passed");
    status = EXIT_SUCCESS;
done:
    js_calc_cleanup_all();
    return status;
}
