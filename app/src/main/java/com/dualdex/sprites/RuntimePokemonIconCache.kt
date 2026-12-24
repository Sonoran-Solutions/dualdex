package com.dualdex.sprites

import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.RomIconTableSpec
import java.io.File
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
 * loads in the background, and bumps [revision] once the icon is ready. Only the few hundred bytes
 * an icon needs are read from the ROM file, and nothing is ever written. Binding another ROM,
 * [purge], and [clear] drop every icon and discard decodes still in flight.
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

    private class Binding(val romSha256: String, val romFile: File, val spec: RomIconTableSpec) {
        val length = romFile.length()
        val lastModified = romFile.lastModified()

        /** The ROM was hashed before binding; refuse the file if it changed since. */
        fun isUnchanged() = romFile.length() == length && romFile.lastModified() == lastModified
    }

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

    /** Starts a ROM session. A null [spec] or [romFile] binds nothing, so every icon is procedural. */
    fun bind(romSha256: String, romFile: File?, spec: RomIconTableSpec?) {
        val next = if (romFile != null && spec != null) Binding(romSha256.lowercase(), romFile, spec) else null
        synchronized(lock) {
            binding = next
            purge()
        }
    }

    /** Ends the ROM session. */
    fun clear() {
        synchronized(lock) {
            binding = null
            purge()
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
            if (!source.romSha256.equals(romSha256, ignoreCase = true)) return null
            key = Key(source.romSha256, speciesId, formId, 0)
            val cached = (0 until source.spec.frameCount).map { frames[key.copy(frame = it)] }
            if (cached.any { it != null && it.isEmpty() }) return null
            val complete = cached.filterNotNull()
            if (complete.size == cached.size) return DecodedIcon(frames = complete)
            if (!loading.add(key)) return null
            startedGeneration = generation
        }
        scope.launch(dispatcher) {
            val icon = if (source.isUnchanged()) {
                GbaRomPointerTable.withFile(source.romFile) {
                    GbaRomIconExtractor.extract(it, speciesId, source.spec, formId)
                }
            } else {
                null
            }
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
