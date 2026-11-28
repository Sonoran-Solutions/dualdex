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
    private var bindingGeneration: Long = 0L

    @Volatile
    internal var iconDecoder: (ByteArray, Int, RomIconTableSpec) -> DecodedIcon? = RomIconDecoder::decode

    /**
     * Binds the active ROM image and optional [RomIconTableSpec] for lazy on-demand decoding.
     * Changing the active ROM SHA-256 (or binding a new spec) immediately clears all cached entries
     * and advances [bindingGeneration] so in-flight decodes from any prior binding never publish.
     */
    fun bindRom(romSha256: String?, romBytes: ByteArray?, spec: RomIconTableSpec?) {
        val canonical = canonicalSha(romSha256)
        synchronized(lock) {
            bindingGeneration++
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
            bindingGeneration++
            cache.clear()
            boundRomSha256 = null
            boundRomBytes = null
            boundSpec = null
        }
    }

    fun size(): Int = synchronized(lock) { cache.size }

    fun activeRomSha256(): String? = synchronized(lock) { boundRomSha256 }

    /** Monotonically increases on every [bindRom] and [clear] call for downstream bitmap-cache invalidation. */
    fun bindingGeneration(): Long = synchronized(lock) { bindingGeneration }

    /**
     * Returns a cached or lazily decoded mini-icon for `(romSha256, speciesId)`.
     *
     * Attempts runtime 4bpp ROM decoding when [romSha256] matches the currently bound ROM and both
     * ROM bytes and a [RomIconTableSpec] are present; otherwise falls back cleanly to
     * [RomIconDecoder.renderFallbackIcon]. If [bindRom] or [clear] changes [bindingGeneration]
     * while a decode is in flight, the stale decode is discarded without caching.
     */
    fun getIcon(
        romSha256: String?,
        speciesId: Int,
        primaryType: PokemonType? = null,
        secondaryType: PokemonType? = null,
        expectedBindingGeneration: Long? = null
    ): DecodedIcon {
        val canonical = canonicalSha(romSha256)
        val key = Key(canonical, speciesId)
        val capturedGen: Long
        val capturedBoundSha: String?
        val romBytesSnapshot: ByteArray?
        val specSnapshot: RomIconTableSpec?
        synchronized(lock) {
            if (expectedBindingGeneration != null && bindingGeneration != expectedBindingGeneration) {
                return RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)
            }
            cache[key]?.let { return it }
            capturedGen = bindingGeneration
            capturedBoundSha = boundRomSha256
            if (canonical.isNotEmpty() && canonical == boundRomSha256) {
                romBytesSnapshot = boundRomBytes
                specSnapshot = boundSpec
            } else {
                romBytesSnapshot = null
                specSnapshot = null
            }
        }

        val decoded = if (romBytesSnapshot != null && specSnapshot != null) {
            iconDecoder(romBytesSnapshot, speciesId, specSnapshot)
        } else {
            null
        } ?: RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)

        synchronized(lock) {
            // Discard stale decodes if bindRom/clear advanced bindingGeneration mid-flight.
            if (bindingGeneration == capturedGen &&
                boundRomSha256 == capturedBoundSha &&
                (expectedBindingGeneration == null || bindingGeneration == expectedBindingGeneration)
            ) {
                cache[key] = decoded
                return decoded
            }
        }
        return RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)
    }

    /**
     * Explicitly decodes (or fetches from cache) using caller-supplied [romBytes] and [spec],
     * keyed by `(romSha256, speciesId)`, falling back to [RomIconDecoder.renderFallbackIcon] on failure.
     *
     * Captures the active [bindingGeneration] before decoding and verifies it has not changed
     * before caching or returning the decoded icon, so an in-flight decode never repopulates a
     * cleared or rebound cache.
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
        val capturedGen: Long
        val capturedBoundSha: String?
        synchronized(lock) {
            cache[key]?.let { return it }
            capturedGen = bindingGeneration
            capturedBoundSha = boundRomSha256
        }
        val decoded = if (romBytes != null && spec != null) {
            iconDecoder(romBytes, speciesId, spec)
        } else {
            null
        } ?: RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)

        synchronized(lock) {
            if (bindingGeneration == capturedGen && boundRomSha256 == capturedBoundSha) {
                cache[key] = decoded
                return decoded
            }
        }
        return RomIconDecoder.renderFallbackIcon(speciesId, primaryType, secondaryType)
    }

    companion object {
        const val DEFAULT_MAX_ENTRIES: Int = 192

        private fun canonicalSha(raw: String?): String = raw?.trim()?.lowercase().orEmpty()
    }
}
