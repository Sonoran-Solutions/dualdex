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

    /**
     * False when the native library is missing for this device, or turned out to lack a JNI export
     * when it was first called. Every call then fails closed.
     */
    @Volatile
    var isAvailable: Boolean = try {
        System.loadLibrary("dualdex_calc")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }
        private set

    @Volatile
    private var initialized = false

    /** Evaluates [bundleJs]. Idempotent: later calls keep the first bundle until [cleanup]. */
    @Synchronized
    fun initialize(bundleJs: String): Boolean {
        if (!isAvailable || bundleJs.isBlank()) return false
        if (!initialized) initialized = linked { nativeInit(bundleJs) } ?: false
        return initialized
    }

    fun calculate(requestJson: String): CalcBridgeResult {
        CalcContract.requestError(requestJson)?.let { return CalcBridgeResult.Failure(it) }
        if (!isAvailable) return CalcBridgeResult.Failure(UNAVAILABLE)
        if (!initialized) return CalcBridgeResult.Failure("Calculator is not initialized")
        val response = linked { nativeCalculate(requestJson) }
        if (!isAvailable) return CalcBridgeResult.Failure(UNAVAILABLE)
        return CalcContract.parseResponse(response)
    }

    @Synchronized
    fun cleanup() {
        if (initialized) linked { nativeCleanup() }
        initialized = false
    }

    /** Runs one native call. JNI binds methods on first use, so a missing export only shows up here. */
    private inline fun <T> linked(call: () -> T): T? =
        try {
            call()
        } catch (_: UnsatisfiedLinkError) {
            isAvailable = false
            initialized = false
            null
        }

    private const val UNAVAILABLE = "Calculator library is not available"

    private external fun nativeInit(bundleJs: String): Boolean
    private external fun nativeCalculate(requestJson: String): String?
    private external fun nativeCleanup()
}
