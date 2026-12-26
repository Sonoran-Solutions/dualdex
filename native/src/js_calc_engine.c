#include "js_calc_engine.h"
#include "quickjs.h"
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

// Logging boundary. Android builds keep real logcat output; host builds (the
// canonical `./ci.sh test` calculator suite) have no liblog, so the same
// message goes to stderr instead of the engine being untestable off-device.
// Same convention as native/src/pokemon_reader.c.
#ifdef __ANDROID__
#include <android/log.h>
#define LOG_CALC(...) __android_log_print(ANDROID_LOG_ERROR, "DualDex_JNI", __VA_ARGS__)
#else
#define LOG_CALC(...) do { fprintf(stderr, "DualDex_JNI: " __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

// One isolated QuickJS runtime/context per ruleset, so the Gen III / H&S bundle and the Gen 1-2
// bundle never share globals (both define DualDexCalc) and cleaning one never frees the other.
typedef struct {
    JSRuntime* rt;
    JSContext* ctx;
} JsCalcSlot;

static JsCalcSlot g_slots[JS_CALC_RULESET_COUNT];

// JNI calls arrive on several threads (coroutine pools, the UI). A QuickJS runtime is not
// thread-safe, and its stack-overflow check is relative to the stack top it last recorded, so
// another thread's stack reads as "Maximum call stack size exceeded" (#177) or is unchecked.
// Every entry point holds this lock (shared by all slots), and each call re-anchors the limit on
// the calling thread.
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
// Stay well inside a 1 MiB Android Java-thread stack after the JNI/ART frames above us, so a
// runaway script throws instead of hitting the guard page.
#define JS_CALC_STACK_SIZE (512 * 1024)
// Reasonable memory limit for mobile/handheld, per runtime.
#define JS_CALC_MEMORY_LIMIT (32 * 1024 * 1024)

static JsCalcSlot* slot_for(JsCalcRuleset ruleset) {
    // Compare as int: the enum may be unsigned, and callers can pass any integer value.
    int index = (int)ruleset;
    if (index < 0 || index >= (int)JS_CALC_RULESET_COUNT) return NULL;
    return &g_slots[index];
}

static void cleanup_locked(JsCalcSlot* slot) {
    if (slot->ctx) {
        JS_FreeContext(slot->ctx);
        slot->ctx = NULL;
    }
    if (slot->rt) {
        JS_FreeRuntime(slot->rt);
        slot->rt = NULL;
    }
}

static bool init_locked(JsCalcSlot* slot, const char* bundle_js_code) {
    if (!bundle_js_code) return false;

    if (slot->ctx != NULL) {
        // Already initialized
        return true;
    }

    slot->rt = JS_NewRuntime();
    if (!slot->rt) return false;

    JS_SetMemoryLimit(slot->rt, JS_CALC_MEMORY_LIMIT);
    JS_SetMaxStackSize(slot->rt, JS_CALC_STACK_SIZE);

    slot->ctx = JS_NewContext(slot->rt);
    if (!slot->ctx) {
        JS_FreeRuntime(slot->rt);
        slot->rt = NULL;
        return false;
    }

    // Evaluate calc bundle
    JSValue val = JS_Eval(slot->ctx, bundle_js_code, strlen(bundle_js_code), "<calc_bundle.js>", JS_EVAL_TYPE_GLOBAL);
    if (JS_IsException(val)) {
        JSValue exc = JS_GetException(slot->ctx);
        const char* exc_str = JS_ToCString(slot->ctx, exc);
        fprintf(stderr, "QuickJS calc_bundle error: %s\n", exc_str ? exc_str : "unknown");
        JS_FreeCString(slot->ctx, exc_str);
        JS_FreeValue(slot->ctx, exc);
        JS_FreeValue(slot->ctx, val);
        cleanup_locked(slot);
        return false;
    }

    JS_FreeValue(slot->ctx, val);
    return true;
}

bool js_calc_init_ruleset(JsCalcRuleset ruleset, const char* bundle_js_code) {
    JsCalcSlot* slot = slot_for(ruleset);
    if (!slot) return false;
    pthread_mutex_lock(&g_lock);
    bool ok = init_locked(slot, bundle_js_code);
    pthread_mutex_unlock(&g_lock);
    return ok;
}

bool js_calc_init(const char* bundle_js_code) {
    return js_calc_init_ruleset(JS_CALC_RULESET_DEFAULT, bundle_js_code);
}

// A failed property read or string conversion leaves its exception pending in the context. Drop it
// so it neither outlives this call nor is mistaken for the next one's.
static void discard_exception(JSContext* ctx) {
    JS_FreeValue(ctx, JS_GetException(ctx));
}

static char* calculate_locked(JsCalcSlot* slot, const char* input_json_str) {
    JSContext* ctx = slot->ctx;
    if (!ctx || !input_json_str) return NULL;
    JS_UpdateStackTop(slot->rt);

    JSValue global = JS_GetGlobalObject(ctx);
    JSValue calc_obj = JS_GetPropertyStr(ctx, global, "DualDexCalc");
    if (JS_IsException(calc_obj) || JS_IsUndefined(calc_obj) || JS_IsNull(calc_obj)) {
        discard_exception(ctx);
        JS_FreeValue(ctx, global);
        return NULL;
    }

    JSValue calc_func = JS_GetPropertyStr(ctx, calc_obj, "calculateDamage");
    if (!JS_IsFunction(ctx, calc_func)) {
        discard_exception(ctx);
        JS_FreeValue(ctx, calc_func);
        JS_FreeValue(ctx, calc_obj);
        JS_FreeValue(ctx, global);
        return NULL;
    }

    JSValue arg = JS_NewString(ctx, input_json_str);
    // A request too large for the runtime's memory limit has no string value to pass on.
    JSValue res = JS_IsException(arg) ? JS_EXCEPTION : JS_Call(ctx, calc_func, calc_obj, 1, &arg);

    char* out_str = NULL;
    if (!JS_IsException(res)) {
        const char* c_str = JS_ToCString(ctx, res);
        if (c_str) {
            out_str = strdup(c_str);
            JS_FreeCString(ctx, c_str);
        } else {
            discard_exception(ctx);
        }
    } else {
        JSValue exc = JS_GetException(ctx);
        const char* exc_str = JS_ToCString(ctx, exc);
        if (exc_str) {
            // Log the error but don't return raw string as it's not JSON
            LOG_CALC("QuickJS calc error: %s", exc_str);
            JS_FreeCString(ctx, exc_str);
        } else {
            discard_exception(ctx);
        }
        JS_FreeValue(ctx, exc);
        // Return NULL to signal error to caller
    }

    JS_FreeValue(ctx, res);
    JS_FreeValue(ctx, arg);
    JS_FreeValue(ctx, calc_func);
    JS_FreeValue(ctx, calc_obj);
    JS_FreeValue(ctx, global);

    return out_str;
}

char* js_calc_calculate_ruleset(JsCalcRuleset ruleset, const char* input_json_str) {
    JsCalcSlot* slot = slot_for(ruleset);
    if (!slot) return NULL;
    pthread_mutex_lock(&g_lock);
    char* out = calculate_locked(slot, input_json_str);
    pthread_mutex_unlock(&g_lock);
    return out;
}

char* js_calc_calculate(const char* input_json_str) {
    return js_calc_calculate_ruleset(JS_CALC_RULESET_DEFAULT, input_json_str);
}

void js_calc_cleanup_ruleset(JsCalcRuleset ruleset) {
    JsCalcSlot* slot = slot_for(ruleset);
    if (!slot) return;
    pthread_mutex_lock(&g_lock);
    cleanup_locked(slot);
    pthread_mutex_unlock(&g_lock);
}

void js_calc_cleanup(void) {
    js_calc_cleanup_ruleset(JS_CALC_RULESET_DEFAULT);
}

void js_calc_cleanup_all(void) {
    pthread_mutex_lock(&g_lock);
    for (int i = 0; i < (int)JS_CALC_RULESET_COUNT; i++) cleanup_locked(&g_slots[i]);
    pthread_mutex_unlock(&g_lock);
}
