package com.dualdex.calculator

/** The independently bundled calculator engines. */
internal enum class CalcEngine { DEFAULT, GEN12 }

/**
 * Owns the one QuickJS context the JNI bridge exposes and swaps the bundle inside it on demand.
 *
 * The Gen 1/2 bundle defines the same global as the Gen III one and needs about 13 MB of a 32 MB
 * heap whose GBA bundles already take about 14 MB, so the two are never resident together: each engine
 * runs with the full heap, and a GBA session never pays for Gen 1/2. Swapping costs one bundle
 * evaluation and happens only when the requested engine changes.
 */
internal class CalcEngineHost(
    private val loadBundle: (CalcEngine) -> String,
    private val init: (String) -> Boolean,
    private val evaluate: (String) -> String?,
    private val cleanup: () -> Unit
) {
    private var resident: CalcEngine? = null

    /** Makes [engine] resident. On failure nothing is resident and the next call tries again. */
    @Synchronized
    fun ensure(engine: CalcEngine): Boolean {
        if (resident == engine) return true
        // Read the new bundle before tearing the current one down.
        val bundle = loadBundle(engine)
        if (resident != null) {
            cleanup()
            resident = null
        }
        if (init(bundle)) resident = engine
        return resident == engine
    }

    /** The engine's JSON answer, or null when it could not be loaded or returned nothing. */
    @Synchronized
    fun calculate(engine: CalcEngine, requestJson: String): String? =
        if (ensure(engine)) evaluate(requestJson) else null
}

/**
 * Publishes at most one [CalcEngineHost], ever. Two hosts would each track the bundle of the same native
 * context on their own, and one of them would send requests to an engine that is no longer there.
 */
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
