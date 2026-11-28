package com.dualdex.pokemon

/**
 * Thread-safe bounded LRU cache for decoded species mini-icons, keyed by `(romSha256, speciesId)`.
 *
 * Cleared on ROM switch/unload via [bindRom] or [clear] so art from one ROM never leaks into
 * another session. Pure JVM (no Android `LruCache` / `Bitmap` requirement in the cache core) so
 * host unit tests exercise the exact production cache.
 */
class RomIconCache(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES
) {
    init {
        require(maxEntries > 0) { "maxEntries must be positive: $maxEntries" }
    }

    data class Key(
        val romSha256: String,
        val speciesId: Int
    )

    private val lock = Any()
    private val cache = object : LinkedHashMap<Key, DecodedIcon>(maxEntries + 1, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Key, DecodedIcon>?): Boolean {
            return size > maxEntries
        }
    }

    private var boundRomSha256: String? = null
    private var boundRomBytes: ByteArray? = null
    private var boundSpec: RomIconTableSpec? = null

    /**
     * Binds the active ROM image and optional [RomIconTableSpec] for lazy on-demand decoding.
     * Changing the active ROM SHA-256 (or binding a new spec) immediately clears all cached entries
     * so mini-icons never leak across ROM sessions.
     */
    fun bindRom(romSha256: String?, romBytes: ByteArray?, spec: RomIconTableSpec?) {
        val canonical = canonicalSha(romSha256)
        synchronized(lock) {
            if (boundRomSha256 != canonical || boundSpec != spec || boundRomBytes !== romBytes) {
                cache.clear()
            }
            boundRomSha256 = canonical
            boundRomBytes = romBytes
            boundSpec = spec
        }
    }

    /** Clears all cached icons and releases any bound ROM reference (call on ROM switch/unload). */
    fun clear() {
        synchronized(lock) {
            cache.clear()
            boundRomSha256 = null
            boundRomBytes = null
            boundSpec = null
        }
    }

    fun size(): Int = synchronized(lock) { cache.size }

    fun activeRomSha256(): String? = synchronized(lock) { boundRomSha256 }

    /**
     * Returns a cached or lazily decoded mini-icon for `(romSha256, speciesId)`.
     *
     * Attempts runtime 4bpp ROM decoding when [romSha256] matches the currently bound ROM and both
     * ROM bytes and a [RomIconTableSpec] are present; otherwise falls back cleanly to
     * [RomIconDecoder.renderFallbackIcon].
     */
    fun getIcon(
        romSha256: String?,
        speciesId: Int,
        primaryType: PokemonType? = null,
        secondaryType: PokemonType? = null
    ): DecodedIcon {
        val canonical = canonicalSha(romSha256)
        val key = Key(canonical, speciesId)
        val romBytesSnapshot: ByteArray?
        val specSnapshot: RomIconTableSpec?
        synchronized(lock) {
            cache[key]?.let { return it }
            if (canonical.isNotEmpty() && canonical == boundRomSha256) {
                romBytesSnapshot = boundRomBytes
                specSnapshot = boundSpec
            } else {
                romBytesSnapshot = null
                specSnapshot = null
            }
        }

        val decoded = if (romBytesSnapshot != null && specSnapshot != null) {
            RomIconDecoder.decode(romBytesSnapshot, speciesId, specSnapshot)
        } else {
            null
        } ?: RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)

        synchronized(lock) {
            // Only cache if the ROM binding did not change mid-decode (when decoding from a bound ROM).
            if (romBytesSnapshot == null || boundRomSha256 == canonical) {
                cache[key] = decoded
            }
        }
        return decoded
    }

    /**
     * Explicitly decodes (or fetches from cache) using caller-supplied [romBytes] and [spec],
     * keyed by `(romSha256, speciesId)`, falling back to [RomIconDecoder.renderFallbackIcon] on failure.
     */
    fun getOrDecode(
        romSha256: String,
        speciesId: Int,
        romBytes: ByteArray?,
        spec: RomIconTableSpec?,
        primaryType: PokemonType? = null,
        secondaryType: PokemonType? = null
    ): DecodedIcon {
        val canonical = canonicalSha(romSha256)
        val key = Key(canonical, speciesId)
        synchronized(lock) {
            cache[key]?.let { return it }
        }
        val decoded = if (romBytes != null && spec != null) {
            RomIconDecoder.decode(romBytes, speciesId, spec)
        } else {
            null
        } ?: RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)

        synchronized(lock) {
            cache[key] = decoded
        }
        return decoded
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 192

        private fun canonicalSha(raw: String?): String = raw?.trim()?.lowercase().orEmpty()
    }
}
