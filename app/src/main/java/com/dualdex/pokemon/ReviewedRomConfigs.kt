package com.dualdex.pokemon

import com.dualdex.pokemon.rowe.RoweDataPack

/**
 * Modular registry of reviewed exact-SHA-256 runtime table configurations shipped by DualDex.
 *
 * Each reviewed ROM integration registers its own [Entry] here (pointing to its dedicated
 * config/pack provider) so parallel Wave 2 hack PRs can add reviewed runtime table configs
 * without colliding inside [RuntimeRomPackHydrator].
 *
 * Fail-closed invariants enforced by [assemble]:
 * - Every SHA-256 key must be a valid 64-hex digest (normalized to lowercase).
 * - Duplicate SHA-256 registrations fail loudly instead of silently overwriting.
 */
object ReviewedRomConfigs {
    private val sha256Pattern = Regex("^[0-9a-f]{64}$")

    data class Entry(
        val id: String,
        val sha256: String,
        val configProvider: () -> RuntimeRomTableConfig
    )

    /**
     * Ordered list of reviewed ROM integrations.
     * Wave 2 integrations append their own [Entry] pointing to their hack-specific config.
     */
    private val entries: List<Entry> = listOf(
        Entry(
            id = RoweDataPack.id,
            sha256 = RoweDataPack.ROM_SHA256,
            configProvider = RoweDataPack::runtimeTableConfig
        )
        )
    ) + ReviewedVanillaInPlaceConfigs.entries + ReviewedExpansionConfigs.entries + ReviewedCfruConfigs.entries

    /** Assemble the immutable lowercase SHA-256 -> [RuntimeRomTableConfig] map for shipping builds. */
    fun all(): Map<String, RuntimeRomTableConfig> = assemble(entries)

    /**
     * Assemble and validate a map of reviewed configs from [contributions].
     * Enforces 64-hex SHA-256 format and rejects duplicate SHA-256 keys fail-closed.
     */
    internal fun assemble(contributions: Iterable<Entry>): Map<String, RuntimeRomTableConfig> {
        val result = LinkedHashMap<String, RuntimeRomTableConfig>()
        val ownerByHash = HashMap<String, String>()
        for (entry in contributions) {
            val normalizedHash = entry.sha256.trim().lowercase()
            require(sha256Pattern.matches(normalizedHash)) {
                "ReviewedRomConfigs entry '${entry.id}' has invalid SHA-256 '$normalizedHash'"
            }
            val existingOwner = ownerByHash.putIfAbsent(normalizedHash, entry.id)
            require(existingOwner == null) {
                "Duplicate ReviewedRomConfigs SHA-256 '$normalizedHash' claimed by '$existingOwner' and '${entry.id}'"
            }
            result[normalizedHash] = entry.configProvider()
        }
        return result.toMap()
    }
}
