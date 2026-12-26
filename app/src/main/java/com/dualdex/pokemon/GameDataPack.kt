package com.dualdex.pokemon

import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.nds.Gen4DataPack
import com.dualdex.pokemon.nds.Gen5DataPack
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.SpeciesOverride

/**
 * Encapsulates generation- and profile-specific game data (typings, move power, physical/special split).
 * Guarantees that vanilla Gen 3 games never consume later-generation mechanics or typings (e.g. Fairy).
 */
interface GameDataPack {
    val id: String
    val generation: Int
    val hasFairyType: Boolean
    /** True only when this pack's static data and mechanics support Stellar as a type. */
    val hasStellarType: Boolean get() = false
    val hasPhysicalSpecialSplit: Boolean

    /**
     * True if callers and resolvers may fall back to global/generic databases (SpeciesDatabase,
     * MoveDatabase) on a lookup miss. Exact, version-pinned ROM hack data packs (such as Heart & Soul 2.0.5)
     * set this to false to guarantee that ROM-specific IDs are never polluted or substituted with
     * generic entries.
     */
    val allowGlobalFallback: Boolean get() = true

    fun getSpecies(id: Int): SpeciesInfo?
    fun getMove(id: Int): MoveInfo?
    fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double

    /**
     * Looks up a species by its 1-based National Pokédex number.
     *
     * Packs keyed directly by National Dex number inherit the default delegation to [getSpecies].
     * Packs keyed by ROM internal species row IDs (such as vanilla Gen 3 runtime-hydrated tables
     * where Treecko is ROM row 277 and National Dex #252) override this method to translate
     * between the two ID domains without misidentifying Hoenn species.
     */
    fun getSpeciesByNationalDex(nationalDex: Int): SpeciesInfo? = getSpecies(nationalDex)

    /**
     * Looks up species metadata by raw ROM internal species ID (as stored in GBA party and PC Box
     * structs). Packs keyed by ROM row inherit [getSpecies]; [Gen3VanillaDataPack] (keyed by
     * National Dex) translates Gen III internal rows `277..411` to `#252..#386` (e.g., row `277`
     * -> Treecko `#252`) and returns `null` for the empty `252..276` slots.
     */
    fun getSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo? = getSpecies(romSpeciesId)

    /**
     * Maps a 1-based National Pokédex number to the ROM internal species table row ID used to
     * index `gMonIconTable` / `gSpeciesInfo`.
     *
     * Vanilla Gen 3 (`Gen3VanillaDataPack` and vanilla `RuntimeRomDataPack`) maps Hoenn National
     * Dex `#252..#386` to ROM rows `277..411` (e.g., Treecko `#252 -> 277`, Swellow `#277 -> 305`,
     * Chimecho `#358 -> 411`) so Pokédex and PC Box views share a single collision-free icon key.
     */
    fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        if (nationalDex > 0) nationalDex else null

    /**
     * Highest National Dex number this pack can list. Packs without a dex of their own use the
     * range of the shared database, capped at `#386` for Gen III.
     */
    val nationalDexMax: Int
        get() = if (generation <= 3) PokedexSnapshot.GEN3_NATIONAL_MAX else SpeciesDatabase.nationalDexMax

    /**
     * True when [nationalDex] is in this game's National Dex. A pack backed by the shared database
     * also answers [getSpeciesByNationalDex] for later species, so it is bounded by [nationalDexMax];
     * a pack with its own table contains exactly the entries it resolves.
     */
    fun supportsNationalDex(nationalDex: Int): Boolean = nationalDex > 0 &&
        if (allowGlobalFallback) nationalDex <= nationalDexMax else getSpeciesByNationalDex(nationalDex) != null

    /**
     * Resolves a verified alternate-form species ID for a `(rawSpeciesId, rawFormId)` pair when
     * backed by a verified form table in this pack; returns `null` when form resolution is not
     * verified so callers keep non-zero forms explicitly unresolved rather than guessing form 0.
     */
    fun resolveFormSpecies(rawSpeciesId: Int, rawFormId: Int): Int? = null

    /**
     * Authoritative name -> entry lookups.
     *
     * The damage-calculator bridge selects content by name, so a caller must be able to prove that
     * a name belongs to *this* build before sending a request. Resolving against a shared
     * later-generation dex instead silently computes a number from another game's base stats,
     * typing, or base power. Packs that do not override these fall back to the shared databases,
     * which is only sound for packs whose data those databases already describe.
     */
    fun getSpeciesByName(name: String): SpeciesInfo? = SpeciesDatabase.getByName(name, this)
    fun getMoveByName(name: String): MoveInfo? = MoveDatabase.getByName(name, this)

    /** True only when this pack has an explicitly verified value for the entry. */
    fun isSpeciesAuthoritative(id: Int): Boolean = false

    /**
     * True only when this pack supplies verified base stats for [romSpeciesId] (e.g., source-pinned
     * ROM tables or runtime-hydrated ROM tables with verified base-stat offsets). Packs that only
     * override typings on top of shared later-generation base stats return `false`.
     */
    fun hasVerifiedBaseStats(romSpeciesId: Int): Boolean = isSpeciesAuthoritative(romSpeciesId)

    /** True only when this pack has an explicitly verified value for the entry. */
    fun isMoveAuthoritative(id: Int): Boolean = false

    /**
     * The ability the build's static data declares for [slot] (0-2) of species/form [id].
     *
     * This is a static identity lookup, not a runtime battle read: it answers "which ability
     * is this slot declared to hold in this exact build?" and nothing more. Runtime state
     * (challenge settings, ability randomizers, in-battle ability changes) can still make a
     * live Pokemon's effective ability differ from its declared slot, so this value is never
     * a substitute for observed current-battle data.
     *
     * Packs without a source-backed ability declaration for this species (vanilla packs,
     * overlays without custom ability data) return [DeclaredAbility.Absent]. This default is
     * intentionally conservative: no pack pretends to know an ability it has not pinned.
     */
    fun getDeclaredAbilityForSlot(id: Int, slot: Int): DeclaredAbility = DeclaredAbility.Absent

    /**
     * The ability that replaces slot 0 of [id] while H&S's Legendary Abilities setting is on, or
     * [DeclaredAbility.Absent] when the setting does not affect [id].
     */
    fun getLegendaryModeAbility(id: Int): DeclaredAbility = DeclaredAbility.Absent

    /**
     * Evolutions this build's source tables declare for a raw ROM species ID.
     *
     * `null` means the pack has no evolution data for the species, an empty list means the table
     * says it does not evolve. Callers must not substitute another game's evolutions for `null`.
     */
    fun getEvolutions(romSpeciesId: Int): List<EvolutionRule>? = null
}

private const val GEN3_MOVE_MAX_ID = 354

/**
 * [GameDataPack.getMove] limited to moves the game itself has. The Gen III pack is backed by a
 * shared later-generation list, so its [GameDataPack.getMove] also answers for IDs above 354.
 */
fun GameDataPack.getSupportedMove(id: Int): MoveInfo? =
    if (allowGlobalFallback && generation <= 3 && id > GEN3_MOVE_MAX_ID) null else getMove(id)

/**
 * Generation 3 (FireRed / Emerald) compatibility data pack:
 * - Fairy type does NOT exist (Clefairy/Jigglypuff/Togepi/Marill/Snubbull/Ralts/Mawile retain pure Gen 3 typings).
 * - Physical / Special split is determined strictly by move type, not individual move.
 * - Move powers/accuracies match Gen 3 (Hydro Pump: 120, Surf: 95, Flamethrower: 95, Ice Beam: 95, Blizzard: 120).
 * - Steel resists Ghost and Dark.
 *
 * The shared databases are still used as a presentation fallback. Only entries with explicit
 * Gen 3 overrides are authoritative; callers must use the authority methods before reporting
 * VERIFIED confidence for a fallback value.
 */
object Gen3VanillaDataPack : GameDataPack {
    override val id: String = "gen3_vanilla"
    override val generation: Int = 3
    override val hasFairyType: Boolean = false
    override val hasStellarType: Boolean = false
    override val hasPhysicalSpecialSplit: Boolean = false

    private val nationalDexToRomSpeciesId: Map<Int, Int> by lazy {
        buildMap {
            for ((romId, dex) in RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX.toSortedMap()) {
                if (dex > 0) putIfAbsent(dex, romId)
            }
        }
    }

    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        nationalDexToRomSpeciesId[nationalDex]

    override fun getSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo? {
        val nationalDex = RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX[romSpeciesId] ?: return null
        return getSpecies(nationalDex)
    }

    private val speciesOverrides = mapOf(
        35 to Pair(PokemonType.NORMAL, null),                     // Clefairy
        36 to Pair(PokemonType.NORMAL, null),                     // Clefable
        39 to Pair(PokemonType.NORMAL, null),                     // Jigglypuff
        40 to Pair(PokemonType.NORMAL, null),                     // Wigglytuff
        122 to Pair(PokemonType.PSYCHIC, null),                   // Mr. Mime
        173 to Pair(PokemonType.NORMAL, null),                    // Cleffa
        174 to Pair(PokemonType.NORMAL, null),                    // Igglybuff
        175 to Pair(PokemonType.NORMAL, null),                    // Togepi
        176 to Pair(PokemonType.NORMAL, PokemonType.FLYING),      // Togetic
        183 to Pair(PokemonType.WATER, null),                     // Marill
        184 to Pair(PokemonType.WATER, null),                     // Azumarill
        209 to Pair(PokemonType.NORMAL, null),                    // Snubbull
        210 to Pair(PokemonType.NORMAL, null),                    // Granbull
        280 to Pair(PokemonType.PSYCHIC, null),                   // Ralts
        281 to Pair(PokemonType.PSYCHIC, null),                   // Kirlia
        282 to Pair(PokemonType.PSYCHIC, null),                   // Gardevoir
        298 to Pair(PokemonType.NORMAL, null),                    // Azurill
        303 to Pair(PokemonType.STEEL, null)                      // Mawile
    )

    private val moveOverrides = mapOf(
        33 to MoveInfo(33, "Tackle", PokemonType.NORMAL, MoveCategory.PHYSICAL, 35, 95, 35),
        53 to MoveInfo(53, "Flamethrower", PokemonType.FIRE, MoveCategory.SPECIAL, 95, 100, 15),
        56 to MoveInfo(56, "Hydro Pump", PokemonType.WATER, MoveCategory.SPECIAL, 120, 80, 5),
        57 to MoveInfo(57, "Surf", PokemonType.WATER, MoveCategory.SPECIAL, 95, 100, 15),
        58 to MoveInfo(58, "Ice Beam", PokemonType.ICE, MoveCategory.SPECIAL, 95, 100, 10),
        59 to MoveInfo(59, "Blizzard", PokemonType.ICE, MoveCategory.SPECIAL, 120, 70, 5),
        85 to MoveInfo(85, "Thunderbolt", PokemonType.ELECTRIC, MoveCategory.SPECIAL, 95, 100, 15),
        87 to MoveInfo(87, "Thunder", PokemonType.ELECTRIC, MoveCategory.SPECIAL, 120, 70, 10),
        126 to MoveInfo(126, "Fire Blast", PokemonType.FIRE, MoveCategory.SPECIAL, 120, 85, 5)
    )

    // The backing databases contain later-generation values for entries not listed here. Keep
    // those useful for presentation, but never describe them as authoritative Gen 3 data.
    private val authoritativeSpeciesIds = speciesOverrides.keys
    private val authoritativeMoveIds = moveOverrides.keys

    override fun getSpecies(id: Int): SpeciesInfo? {
        val base = SpeciesDatabase.getRaw(id) ?: return null
        val override = speciesOverrides[id] ?: return base
        return base.copy(type1 = override.first, type2 = override.second)
    }

    override fun getMove(id: Int): MoveInfo? {
        val raw = moveOverrides[id] ?: MoveDatabase.getRaw(id) ?: return null
        if (raw.category == MoveCategory.STATUS) return raw

        // In Gen 3 without Phys/Spec split, category is strictly governed by move Type:
        val category = when (raw.type) {
            PokemonType.NORMAL, PokemonType.FIGHTING, PokemonType.FLYING,
            PokemonType.POISON, PokemonType.GROUND, PokemonType.ROCK,
            PokemonType.BUG, PokemonType.GHOST, PokemonType.STEEL -> MoveCategory.PHYSICAL
            else -> MoveCategory.SPECIAL
        }
        return raw.copy(category = category)
    }

    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        if (attackType == PokemonType.FAIRY || defType == PokemonType.FAIRY) return 1.0

        // Gen 3 Steel resistances: Steel resisted Ghost and Dark in Gen 2-5
        if (defType == PokemonType.STEEL && (attackType == PokemonType.GHOST || attackType == PokemonType.DARK)) {
            return 0.5
        }
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark = true).toDouble()
    }

    override fun isSpeciesAuthoritative(id: Int): Boolean = id in authoritativeSpeciesIds

    // speciesOverrides only pins Gen 3 typings (e.g. Clefable/Wigglytuff Normal); base stats still
    // come from the shared later-generation SpeciesDatabase and are not Gen 3-verified.
    override fun hasVerifiedBaseStats(romSpeciesId: Int): Boolean = false

    override fun isMoveAuthoritative(id: Int): Boolean = id in authoritativeMoveIds

    override fun getEvolutions(romSpeciesId: Int): List<EvolutionRule>? =
        if (getSpeciesByRomSpeciesId(romSpeciesId) != null) Gen3Evolutions.get(romSpeciesId) else null
}

/**
 * Modern data pack for ROM hacks using CFRU, pokeemerald-expansion, etc.:
 * - Includes Fairy type.
 * - Includes Physical/Special move split.
 * - Steel no longer resists Ghost/Dark.
 */
object ModernDataPack : GameDataPack {
    override val id: String = "modern"
    override val generation: Int = 8
    override val hasFairyType: Boolean = true
    // This generic Gen-8 fallback is not a Gen-9/Tera-aware data pack.
    override val hasStellarType: Boolean = false
    override val hasPhysicalSpecialSplit: Boolean = true

    override fun getSpecies(id: Int): SpeciesInfo? = SpeciesDatabase.getRaw(id)
    override fun getMove(id: Int): MoveInfo? = MoveDatabase.getRaw(id)
    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark = false).toDouble()
    }

    // ModernDataPack is a mechanics fallback, not a ROM-specific verified data source.
    override fun isSpeciesAuthoritative(id: Int): Boolean = false

    override fun isMoveAuthoritative(id: Int): Boolean = false
}

/**
 * Decorates a [basePack] with profile-specific custom species definitions (e.g. Ghost Grey variants).
 * Custom species definitions strictly override base entries for this profile without polluting
 * or mutating global or other profile data packs.
 */
class ProfileOverlayDataPack(
    val basePack: GameDataPack,
    val customSpecies: Map<Int, SpeciesOverride>
) : GameDataPack {
    override val id: String = "${basePack.id}_overlay"
    override val generation: Int get() = basePack.generation
    override val hasFairyType: Boolean get() = basePack.hasFairyType
    override val hasStellarType: Boolean get() = basePack.hasStellarType
    override val hasPhysicalSpecialSplit: Boolean get() = basePack.hasPhysicalSpecialSplit
    override val allowGlobalFallback: Boolean get() = basePack.allowGlobalFallback
    override val nationalDexMax: Int get() = basePack.nationalDexMax

    override fun supportsNationalDex(nationalDex: Int): Boolean =
        nationalDex in convertedSpecies || basePack.supportsNationalDex(nationalDex)

    private val convertedSpecies: Map<Int, SpeciesInfo> = customSpecies.mapValues { (id, override) ->
        SpeciesInfo(
            id = id,
            name = override.name,
            type1 = PokemonType.fromString(override.type1) ?: PokemonType.NORMAL,
            type2 = override.type2?.let { PokemonType.fromString(it) },
            baseHP = override.hp,
            baseAtk = override.atk,
            baseDef = override.def,
            baseSpA = override.spa,
            baseSpD = override.spd,
            baseSpe = override.spe
        )
    }

    override fun getSpecies(id: Int): SpeciesInfo? {
        return convertedSpecies[id] ?: basePack.getSpecies(id)
    }

    override fun getSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo? {
        return convertedSpecies[romSpeciesId] ?: basePack.getSpeciesByRomSpeciesId(romSpeciesId)
    }

    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? {
        return if (nationalDex in convertedSpecies) nationalDex else basePack.romSpeciesIdForNationalDex(nationalDex)
    }

    override fun getSpeciesByNationalDex(nationalDex: Int): SpeciesInfo? {
        return convertedSpecies[nationalDex] ?: basePack.getSpeciesByNationalDex(nationalDex)
    }

    override fun hasVerifiedBaseStats(romSpeciesId: Int): Boolean =
        romSpeciesId in convertedSpecies || basePack.hasVerifiedBaseStats(romSpeciesId)

    override fun resolveFormSpecies(rawSpeciesId: Int, rawFormId: Int): Int? =
        basePack.resolveFormSpecies(rawSpeciesId, rawFormId)

    override fun getMove(id: Int): MoveInfo? = basePack.getMove(id)

    override fun getSpeciesByName(name: String): SpeciesInfo? {
        // A custom species name must resolve to the overlay entry, not to whatever the base pack
        // holds under the same name.
        val trimmed = name.trim().lowercase()
        convertedSpecies.entries.firstOrNull { it.value.name.lowercase() == trimmed }
            ?.let { return it.value }
        return basePack.getSpeciesByName(name)
    }

    override fun getMoveByName(name: String): MoveInfo? = basePack.getMoveByName(name)

    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double =
        basePack.getEffectiveness(attackType, defType)

    override fun isSpeciesAuthoritative(id: Int): Boolean =
        id in convertedSpecies || basePack.isSpeciesAuthoritative(id)

    override fun isMoveAuthoritative(id: Int): Boolean =
        basePack.isMoveAuthoritative(id)

    /**
     * Overlaid species have no source-backed ability declarations in DualDex, so their
     * slots are explicitly absent rather than inherited from the base pack. A matching ID
     * does not prove the base pack's declarations still apply: an overlay may rebrand a
     * species without reproducing its ability slots.
     */
    override fun getDeclaredAbilityForSlot(id: Int, slot: Int): DeclaredAbility {
        if (id in convertedSpecies) return DeclaredAbility.Absent
        return basePack.getDeclaredAbilityForSlot(id, slot)
    }

    override fun getLegendaryModeAbility(id: Int): DeclaredAbility =
        if (id in convertedSpecies) DeclaredAbility.Absent else basePack.getLegendaryModeAbility(id)

    /** As with abilities, a replaced species does not inherit the base pack's evolutions. */
    override fun getEvolutions(romSpeciesId: Int): List<EvolutionRule>? =
        if (romSpeciesId in convertedSpecies) null else basePack.getEvolutions(romSpeciesId)
}

/** No ROM-specific identities may escape when an exact pack's hash is unproven or no pack describes the game. */
internal object UnverifiedDataPack : GameDataPack {
    override val id = "unverified"
    override val generation = 3
    override val hasFairyType = false
    override val hasPhysicalSpecialSplit = false
    override val allowGlobalFallback = false
    override fun getSpecies(id: Int): SpeciesInfo? = null
    override fun getMove(id: Int): MoveInfo? = null
    override fun getSpeciesByName(name: String): SpeciesInfo? = null
    override fun getMoveByName(name: String): MoveInfo? = null
    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double =
        TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark = false).toDouble()
}

object GameDataPackRegistry {
    private val exactPackIds = setOf(
        "hns_2_0_5", "heart_and_soul", "hns", "unbound_exact", "gen1_rby", "gen2_gsc",
        Gen4DataPack.id, Gen5DataPack.id
    )
    /** Game Boy engines: no GBA-era pack describes them, so only an explicit pack id may supply data. */
    private val gameBoyEngines = setOf("gen 1", "gen 2", "polished crystal", "prism")
    private val sha256Format = Regex("[0-9a-f]{64}")

    private data class RuntimeBinding(
        val pack: RuntimeRomDataPack,
        val optedInProfileId: String?,
        val isSessionActive: () -> Boolean
    )

    @Volatile private var runtimeBinding: RuntimeBinding? = null

    fun registerRuntimePack(romSha256: String, pack: RuntimeRomDataPack) {
        registerRuntimePack(romSha256, pack, optedInProfileId = null) { true }
    }

    @Synchronized
    internal fun registerRuntimePack(
        romSha256: String,
        pack: RuntimeRomDataPack,
        optedInProfileId: String?,
        isSessionActive: () -> Boolean
    ) {
        val hash = romSha256.lowercase()
        require(sha256Format.matches(hash) && hash == pack.romSha256)
        runtimeBinding = RuntimeBinding(pack, optedInProfileId, isSessionActive)
    }

    @Synchronized
    fun clearRuntimePack(romSha256: String) {
        if (runtimeBinding?.pack?.romSha256 == romSha256.lowercase()) runtimeBinding = null
    }

    @Synchronized
    internal fun clearRuntimePack(pack: RuntimeRomDataPack) {
        if (runtimeBinding?.pack === pack) runtimeBinding = null
    }

    internal fun permitsRuntimeTables(profile: RomHackProfile): Boolean =
        profile.gameDataPackId?.lowercase() !in exactPackIds

    fun getForProfile(profile: RomHackProfile, romSha256: String? = null): GameDataPack {
        return if (romSha256 == null) staticPack(profile, null) else resolveForSession(profile, romSha256)
    }

    fun resolveForSession(profile: RomHackProfile, romSha256: String): GameDataPack {
        val static = staticPack(profile, romSha256)
        if (static === UnverifiedDataPack) return static
        if (!permitsRuntimeTables(profile)) return static
        val binding = runtimeBinding ?: return static
        if (binding.pack.romSha256 != romSha256.lowercase()) return static
        if (!binding.isSessionActive()) {
            synchronized(this) {
                if (runtimeBinding === binding) runtimeBinding = null
            }
            return static
        }
        val base = (static as? ProfileOverlayDataPack)?.basePack ?: static
        val optedInProfile = binding.optedInProfileId
        if (optedInProfile != null && optedInProfile != profile.id) return static
        if (base === Gen3VanillaDataPack && optedInProfile == null) return static
        return if (runtimeBinding === binding) binding.pack else static
    }

    private fun staticPack(profile: RomHackProfile, romSha256: String?): GameDataPack =
        getForProfile(
            engine = profile.engine,
            hasPhysSpecSplit = profile.hasPhysSpecSplit,
            customPackId = profile.gameDataPackId,
            customSpecies = profile.customSpecies,
            romSha256 = romSha256
        )

    fun getForProfile(
        engine: String,
        hasPhysSpecSplit: Boolean,
        customPackId: String? = null,
        customSpecies: Map<Int, SpeciesOverride> = emptyMap(),
        romSha256: String? = null
    ): GameDataPack {
        if (customPackId.equals("unbound_exact", ignoreCase = true) &&
            !UnboundSpeciesTable.ROM_SHA256.equals(romSha256, ignoreCase = true)) {
            return UnverifiedDataPack
        }
        if (customPackId.equals("rowe_2_1_9_1", ignoreCase = true) &&
            romSha256 != null &&
            !RoweDataPack.ROM_SHA256.equals(romSha256, ignoreCase = true)) {
            return UnverifiedDataPack
        }
        if (customPackId.isNullOrBlank() && engine.trim().lowercase() in gameBoyEngines) {
            return UnverifiedDataPack
        }
        val basePack: GameDataPack = if (!customPackId.isNullOrBlank()) {
            when (customPackId.lowercase()) {
                "hns_2_0_5", "heart_and_soul", "hns" -> HeartAndSoul205DataPack
                "unbound_exact" -> UnboundDataPack
                "rowe_2_1_9_1" -> RoweDataPack
                Gen4DataPack.id -> Gen4DataPack
                Gen5DataPack.id -> Gen5DataPack
                "modern", "modern_cfru", "cfru" -> ModernDataPack
                "gen3_vanilla", "vanilla" -> Gen3VanillaDataPack
                else -> gen12DataPackOrNull(customPackId) ?: Gen3VanillaDataPack
            }
        } else if (engine.equals("Vanilla", ignoreCase = true) && !hasPhysSpecSplit) {
            Gen3VanillaDataPack
        } else {
            ModernDataPack
        }

        return if (customSpecies.isNotEmpty()) {
            ProfileOverlayDataPack(basePack, customSpecies)
        } else {
            basePack
        }
    }
}

/**
 * Safely resolves a [SpeciesInfo] from this data pack.
 * If the species is absent:
 * - Falls back to [SpeciesDatabase.get] only if [GameDataPack.allowGlobalFallback] is true.
 * - Otherwise returns a safe placeholder "Unknown Species #<id>" without substituting
 *   a same-numbered generic modern species.
 */
fun GameDataPack.resolveSpecies(id: Int): SpeciesInfo {
    val found = getSpecies(id)
    if (found != null) return found
    if (allowGlobalFallback) {
        return SpeciesDatabase.get(id, this)
    }
    return SpeciesInfo(
        id = id,
        name = "Unknown Species #$id",
        type1 = PokemonType.NORMAL,
        type2 = null,
        baseHP = 0,
        baseAtk = 0,
        baseDef = 0,
        baseSpA = 0,
        baseSpD = 0,
        baseSpe = 0
    )
}

/**
 * Resolves a raw ROM internal species ID (as stored in GBA party/PC Box structs) in this pack's
 * species domain. For [Gen3VanillaDataPack], row `277` resolves to Treecko (`#252`) instead of
 * Swellow (`#277`), and empty Gen III slots (`252..276`) return `"Unknown Species #<id>"`.
 */
fun GameDataPack.resolveSpeciesByRomSpeciesId(romSpeciesId: Int): SpeciesInfo {
    val found = getSpeciesByRomSpeciesId(romSpeciesId)
    if (found != null) return found
    if (allowGlobalFallback) {
        val fallbackDex = if (generation == 3) {
            RuntimeRomTableReader.GEN3_INTERNAL_TO_NATIONAL_DEX[romSpeciesId]
        } else {
            romSpeciesId
        }
        if (fallbackDex != null) {
            return SpeciesDatabase.get(fallbackDex, this)
        }
    }
    return SpeciesInfo(
        id = romSpeciesId,
        name = "Unknown Species #$romSpeciesId",
        type1 = PokemonType.NORMAL,
        type2 = null,
        baseHP = 0,
        baseAtk = 0,
        baseDef = 0,
        baseSpA = 0,
        baseSpD = 0,
        baseSpe = 0
    )
}

/**
 * Safely resolves a [MoveInfo] from this data pack.
 * If the move is absent:
 * - Falls back to [MoveDatabase.get] only if [GameDataPack.allowGlobalFallback] is true.
 * - Otherwise returns a safe placeholder "Unknown Move #<id>" without substituting
 *   a same-numbered generic modern move.
 */
fun GameDataPack.resolveMove(id: Int): MoveInfo {
    val found = getMove(id)
    if (found != null) return found
    if (allowGlobalFallback) {
        return MoveDatabase.get(id, this)
    }
    return MoveInfo(
        id = id,
        name = "Unknown Move #$id",
        type = PokemonType.NORMAL,
        category = MoveCategory.PHYSICAL,
        power = 0,
        accuracy = 0,
        pp = 0
    )
}

/**
 * True only when [name] resolves to real content for this pack.
 *
 * Mirrors [resolveSpecies]: the pack's own index is authoritative, and the shared databases are
 * consulted only while [GameDataPack.allowGlobalFallback] allows it. A build that blocks global
 * fallback (an exact version-pinned pack) therefore answers this from its own pinned data alone,
 * which is what lets a caller refuse a name the engine would otherwise resolve against records
 * from another game.
 */
fun GameDataPack.hasSpeciesByName(name: String): Boolean =
    getSpeciesByName(name) != null || (allowGlobalFallback && SpeciesDatabase.getByName(name) != null)

/** True only when [name] resolves to real content for this pack. See [hasSpeciesByName]. */
fun GameDataPack.hasMoveByName(name: String): Boolean =
    getMoveByName(name) != null || (allowGlobalFallback && MoveDatabase.getByName(name) != null)
