package com.dualdex.core.calc

/**
 * JNI entry point to `libdualdex_calc.so` (QuickJS-NG + `js_calc_engine.c`).
 *
 * Calls are serialized by a lock inside the engine, so any thread may use this object. Evaluating
 * the bundle and calculating both block: keep them off the main thread.
 */
object QuickJsCalcBridge {
    /** Asset that `:core-calc` packages for [initialize]. */
    const val BUNDLE_ASSET = "calc_bundle.js"

    /** False when the native library is missing for this device; every call then fails closed. */
    val isAvailable: Boolean = try {
        System.loadLibrary("dualdex_calc")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    @Volatile
    private var initialized = false

    /** Evaluates [bundleJs]. Idempotent: later calls keep the first bundle until [cleanup]. */
    @Synchronized
    fun initialize(bundleJs: String): Boolean {
        if (!isAvailable || bundleJs.isBlank()) return false
        if (!initialized) initialized = nativeInit(bundleJs)
        return initialized
    }

    fun calculate(requestJson: String): CalcBridgeResult {
        CalcContract.requestError(requestJson)?.let { return CalcBridgeResult.Failure(it) }
        if (!isAvailable) return CalcBridgeResult.Failure("Calculator library is not available")
        if (!initialized) return CalcBridgeResult.Failure("Calculator is not initialized")
        return CalcContract.parseResponse(nativeCalculate(requestJson))
    }

    @Synchronized
    fun cleanup() {
        if (initialized) nativeCleanup()
        initialized = false
    }

    private external fun nativeInit(bundleJs: String): Boolean
    private external fun nativeCalculate(requestJson: String): String?
    private external fun nativeCleanup()
}
