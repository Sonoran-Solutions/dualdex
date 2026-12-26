#ifndef DUALDEX_JS_CALC_ENGINE_H
#define DUALDEX_JS_CALC_ENGINE_H

#include <stdbool.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * Independent calculator rulesets. Each one owns a separate QuickJS runtime and
 * context, so bundles never share globals and cleaning one never frees another.
 * All rulesets are serialized behind one engine-wide lock.
 */
typedef enum {
    JS_CALC_RULESET_DEFAULT = 0, /* calc_bundle.js (+ addons): Gen III, H&S, Unbound, Expansion */
    JS_CALC_RULESET_GEN12   = 1, /* gen12_calc_bundle.js: Gen 1-2 cartridge Stat Exp math */
    JS_CALC_RULESET_GEN45   = 2, /* gen45_calc_bundle.js: Gen 4-5 (DPPt/HGSS/BW/B2W2) */
    JS_CALC_RULESET_CHAMPIONS = 3, /* champions_calc_bundle.js: Pokemon Champions Stat Points */
    JS_CALC_RULESET_GEN69   = 4, /* gen69_calc_bundle.js: Gen 6-9 (3DS / Switch) */
    JS_CALC_RULESET_COUNT = 5
} JsCalcRuleset;

/**
 * Initialize QuickJS runtime and evaluate the bundled @smogon/calc engine.
 *
 * @param bundle_js_code Full JavaScript source of calc_bundle.js
 * @return True on successful initialization and bundle evaluation
 */
bool js_calc_init(const char* bundle_js_code);

/**
 * Run a damage calculation.
 *
 * @param input_json_str JSON string containing attacker, defender, move, field, gen
 * @return Newly allocated JSON response string (caller must free with free()), or NULL on error
 */
char* js_calc_calculate(const char* input_json_str);

/**
 * Clean up the default ruleset's QuickJS runtime and context.
 */
void js_calc_cleanup(void);

/**
 * Initialize one ruleset's runtime and evaluate its bundle. Idempotent per
 * ruleset. Returns false for an out-of-range ruleset or a NULL bundle.
 * js_calc_init(code) is js_calc_init_ruleset(JS_CALC_RULESET_DEFAULT, code).
 */
bool js_calc_init_ruleset(JsCalcRuleset ruleset, const char* bundle_js_code);

/**
 * Run DualDexCalc.calculateDamage in one ruleset's context. Returns a newly
 * allocated JSON string (free() it), or NULL for an out-of-range or
 * uninitialized ruleset, a NULL input, or a script exception.
 * js_calc_calculate(json) is js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, json).
 */
char* js_calc_calculate_ruleset(JsCalcRuleset ruleset, const char* input_json_str);

/**
 * Free one ruleset's runtime only; other rulesets are untouched. No-op for an
 * out-of-range or uninitialized ruleset. js_calc_cleanup() cleans DEFAULT only.
 */
void js_calc_cleanup_ruleset(JsCalcRuleset ruleset);

/** Free every initialized ruleset. */
void js_calc_cleanup_all(void);

#ifdef __cplusplus
}
#endif

#endif // DUALDEX_JS_CALC_ENGINE_H
