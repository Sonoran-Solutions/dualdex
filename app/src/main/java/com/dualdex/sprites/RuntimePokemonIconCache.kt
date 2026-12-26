package com.dualdex.sprites

import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.RomIconTableSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Party icons extracted from the player's own ROM, held in memory only.
 *
 * [get] never blocks on I/O: a miss returns null (the caller draws its procedural Poké Ball),
 * loads in the background, and bumps [revision] once the icon is ready. Icons are read only through
 * the bound [VerifiedRomFile], a few chunks at a time, and nothing is ever written. Binding another
 * ROM, [purge], and [clear] drop every icon and discard decodes still in flight.
 */
class RuntimePokemonIconCache(
    private val scope: CoroutineScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    init {
        require(maxEntries >= 2) { "maxEntries must hold one two-frame icon: $maxEntries" }
    }

    private data class Key(val romSha256: String, val speciesId: Int, val formId: Int, val frame: Int)

    private class Binding(val rom: VerifiedRomFile, val spec: RomIconTableSpec)

    private val lock = Any()
    private var binding: Binding? = null
    private var generation = 0L
    private val loading = HashSet<Key>()

    /** Decoded ARGB frames; an empty array records a failed icon so it is not retried every poll. */
    private val frames = object : LinkedHashMap<Key, IntArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, IntArray>): Boolean = size > maxEntries
    }

    private val _revision = MutableStateFlow(0L)

    /** Changes whenever a repaint could show something different. */
    val revision: StateFlow<Long> = _revision.asStateFlow()

    /** Starts a ROM session. The cache owns [rom] from here on and closes it when the session ends. */
    fun bind(rom: VerifiedRomFile, spec: RomIconTableSpec) = replaceBinding(Binding(rom, spec))

    /** Ends the ROM session and closes its file. Until the next [bind] every icon is procedural. */
    fun clear() = replaceBinding(null)

    private fun replaceBinding(next: Binding?) {
        synchronized(lock) {
            val previous = binding
            binding = next
            purge()
            if (previous?.rom !== next?.rom) previous?.rom?.close()
        }
    }

    /** Drops every icon but keeps the binding, for a core unload the session may recover from. */
    fun purge() {
        synchronized(lock) {
            generation++
            loading.clear()
            // Purging an empty cache is a no-op, so a repeated unload signal never repaints.
            if (frames.isNotEmpty()) {
                frames.clear()
                _revision.value++
            }
        }
    }

    fun size(): Int = synchronized(lock) { frames.size }

    /** The icon if it is already decoded, else null after scheduling a background load. */
    fun get(romSha256: String?, speciesId: Int, formId: Int = 0): DecodedIcon? {
        val source: Binding
        val key: Key
        val startedGeneration: Long
        synchronized(lock) {
            source = binding ?: return null
            if (!source.rom.sha256.equals(romSha256, ignoreCase = true)) return null
            key = Key(source.rom.sha256, speciesId, formId, 0)
            val cached = (0 until source.spec.frameCount).map { frames[key.copy(frame = it)] }
            if (cached.any { it != null && it.isEmpty() }) return null
            val complete = cached.filterNotNull()
            if (complete.size == cached.size) return DecodedIcon(frames = complete)
            if (!loading.add(key)) return null
            startedGeneration = generation
        }
        scope.launch(dispatcher) {
            val icon = GbaRomIconExtractor.extract(source.rom.table, speciesId, source.spec, formId)
            synchronized(lock) {
                if (generation != startedGeneration) return@launch
                loading.remove(key)
                if (icon == null) {
                    frames[key] = UNAVAILABLE
                } else {
                    icon.frames.forEachIndexed { i, pixels -> frames[key.copy(frame = i)] = pixels }
                    _revision.value++
                }
            }
        }
        return null
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES = 48
        private val UNAVAILABLE = IntArray(0)
    }
}
