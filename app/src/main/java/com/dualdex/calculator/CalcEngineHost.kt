package com.dualdex.calculator

/** JNI slot numbers from JsCalcRuleset in native/include/js_calc_engine.h. */
internal object CalcRulesetId {
    const val DEFAULT = 0
    const val GEN12 = 1
    const val GEN45 = 2
    const val CHAMPIONS = 3
    const val GEN69 = 4
}

internal enum class CalcEngine(val nativeId: Int) {
    DEFAULT(CalcRulesetId.DEFAULT),
    GEN12(CalcRulesetId.GEN12)
}

/**
 * Keeps only one of the GBA and Gen 1/2 slots resident to limit memory use.
 * Each bundle takes about 13–14 MB. Switching engines costs one bundle evaluation.
 */
internal class CalcEngineHost(
    private val loadBundle: (CalcEngine) -> String,
    private val init: (Int, String) -> Boolean,
    private val evaluate: (Int, String) -> String?,
    private val cleanup: (Int) -> Unit
) {
    private var resident: CalcEngine? = null

    /** Makes [engine] resident. On failure nothing is resident and the next call tries again. */
    @Synchronized
    fun ensure(engine: CalcEngine): Boolean {
        if (resident == engine) return true
        // Read the new bundle before tearing the current one down.
        val bundle = loadBundle(engine)
        resident?.let {
            cleanup(it.nativeId)
            resident = null
        }
        if (init(engine.nativeId, bundle)) resident = engine
        return resident == engine
    }

    /** The engine's JSON answer, or null when it could not be loaded or returned nothing. */
    @Synchronized
    fun calculate(engine: CalcEngine, requestJson: String): String? =
        if (ensure(engine)) evaluate(engine.nativeId, requestJson) else null
}

/** Publishes one host so concurrent callers cannot unload each other's native slots. */
internal class CalcEngineHostHolder {
    private val hostLock = Any()

    /** Null until [initialize] has succeeded once. */
    @Volatile
    var current: CalcEngineHost? = null
        private set

    /** Creates and loads the host unless there is one; a host that fails to load is not published. */
    fun initialize(create: () -> CalcEngineHost): Boolean = synchronized(hostLock) {
        if (current == null) current = create().takeIf { it.ensure(CalcEngine.DEFAULT) }
        current != null
    }
}
