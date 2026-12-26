package com.dualdex.pokemon.rowe

import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.HydrationResult
import com.dualdex.pokemon.ItemTableSpec
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveCategoryRule
import com.dualdex.pokemon.MoveDatabase
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.MoveTableSpec
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.RuntimeRomPackHydrator
import com.dualdex.pokemon.RuntimeRomTableConfig
import com.dualdex.pokemon.RuntimeRomTableReader
import com.dualdex.pokemon.RuntimeRomTableSpec
import com.dualdex.pokemon.RuntimeTypeChartEncoding
import com.dualdex.pokemon.RuntimeTypeChartSpec
import com.dualdex.pokemon.SanityProbeSpec
import com.dualdex.pokemon.SpeciesDatabase
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.SpeciesTableSpec
import com.dualdex.pokemon.TableLayoutVersion
import com.dualdex.pokemon.TypeChart
import java.io.File

/**
 * Exact-release GameDataPack for Pokémon R.O.W.E. v2.1.9.1 Experimental.
 *
 * Pinned ROM table addresses come from `tools/rom-evidence/rowe_data_contract.json`.
 * - [allowGlobalFallback] is strictly `false` so out-of-domain species/move IDs are never
 *   silently substituted from generic tables.
 * - When the user's exact R.O.W.E. ROM is hydrated via [hydrateFromRom], lookups delegate
 *   exclusively to the hydrated [RuntimeRomDataPack].
 * - When no ROM is loaded (manual calculator / ROM-free tests), a bounded static fallback
 *   serves canonical Gen 1-3 and verified observed species/moves without ever mapping
 *   out-of-domain IDs or unhydrated alternate-form slots.
 */
object RoweDataPack : GameDataPack {
    override val id: String = "rowe_2_1_9_1"
    override val generation: Int = 9
    override val hasFairyType: Boolean = true
    override val hasStellarType: Boolean = false
    override val hasPhysicalSpecialSplit: Boolean = true
    override val allowGlobalFallback: Boolean = false

    const val ROM_SHA256: String = "fdf6a69e9556efd4b7ff96829c0fba85072e6d91c3ec96faed744765c4a772d3"
    const val ROM_CRC32: String = "ad252fd3"
    const val ROM_SIZE_BYTES: Int = 33_554_432

    // Pinned static data symbols from tools/rom-evidence/rowe_data_contract.json
    const val G_BASE_STATS_ADDRESS: Long = 0x08502C54L
    const val G_SPECIES_NAMES_ADDRESS: Long = 0x084180A4L
    const val G_BATTLE_MOVES_ADDRESS: Long = 0x08435298L
    const val G_MOVE_NAMES_ADDRESS: Long = 0x0841E42CL
    const val G_ITEMS_ADDRESS: Long = 0x08F76D78L
    const val FORM_POINTER_TABLE_ADDRESS: Long = RoweFormResolver.DEFAULT_FORM_POINTER_TABLE
    const val TYPE_EFFECTIVENESS_ADDRESS: Long = 0x0842C182L

    const val SPECIES_RECORD_COUNT: Int = 1960
    const val SPECIES_BASE_STATS_STRIDE: Int = 64
    const val SPECIES_NAME_STRIDE: Int = 13

    const val SAFE_MOVE_MAX_ID: Int = 942
    /**
     * Gen 1-6 move IDs (`1..621`) align 1-to-1 with `MoveDatabase` names in R.O.W.E. v2.1.9.1;
     * IDs `622..942` omit Z-Moves and diverge from National move IDs, so they are served only
     * when the exact ROM is hydrated via [hydrateFromRom].
     */
    const val STATIC_MOVE_MAX_ID: Int = 621
    const val MOVE_RECORD_COUNT: Int = SAFE_MOVE_MAX_ID + 1
    const val BATTLE_MOVE_STRIDE: Int = 56
    const val MOVE_NAME_STRIDE: Int = 17

    const val ITEM_RECORD_COUNT: Int = 1000
    const val ITEM_RECORD_STRIDE: Int = 56
    const val TYPE_CHART_DIMENSION: Int = 19

    /**
     * R.O.W.E. v2.1.9.1 19-type ID table (`0..18`): Gen III `0..17` (with slot 9 = Mystery)
     * plus `18 = Fairy`, matching `rowe_data_contract.json` (`type_id_values`).
     */
    val ROWE_TYPE_MAP: Map<Int, PokemonType> = RuntimeRomTableReader.GEN3_TYPE_MAP + mapOf(
        18 to PokemonType.FAIRY
    )

    /**
     * Canonical Gen 1-3 species plus runtime-observed / verified R.O.W.E. species IDs
     * (`538` Throh, `661` Fletchling, `700` Sylveon) available for ROM-free manual lookups.
     */
    private val STATIC_EXTRA_SPECIES_IDS: Set<Int> = setOf(538, 661, 700)

    private val staticSpeciesById: Map<Int, SpeciesInfo> by lazy {
        buildMap {
            for (speciesId in 1..386) {
                SpeciesDatabase.getRaw(speciesId)?.let { put(speciesId, overlaySpecies(it)) }
            }
            for (speciesId in STATIC_EXTRA_SPECIES_IDS) {
                SpeciesDatabase.getRaw(speciesId)?.let { put(speciesId, overlaySpecies(it)) }
            }
        }
    }

    private val staticSpeciesByName: Map<String, SpeciesInfo> by lazy {
        staticSpeciesById.values.associateBy { normalizeName(it.name) }
    }

    private val staticMovesById: Map<Int, MoveInfo> by lazy {
        buildMap {
            for (moveId in 1..STATIC_MOVE_MAX_ID) {
                // Overlay exact ROM-verified R.O.W.E. v2.1.9.1 gBattleMoves numeric fields
                // (power, type, accuracy, pp, and +0x10 split); adaptive split==3 moves
                // (344 Volt Tackle, 729 Shell Side Arm, 825 Seasonal Beam) stay categoryVerified=false
                // because no single category is theirs; see isAdaptiveCategoryMove.
                MoveDatabase.getRaw(moveId)?.let { put(moveId, overlayMove(it)) }
            }
        }
    }

    private val staticMovesByName: Map<String, MoveInfo> by lazy {
        staticMovesById.values.associateBy { normalizeName(it.name) }
    }

    private fun overlaySpecies(info: SpeciesInfo): SpeciesInfo {
        if (!RoweBaseStatsTable.hasNonZeroStats(info.id)) return info
        val type1 = ROWE_TYPE_MAP[RoweBaseStatsTable.type1Id(info.id)] ?: info.type1
        val type2Raw = ROWE_TYPE_MAP[RoweBaseStatsTable.type2Id(info.id)]
        val type2 = type2Raw?.takeIf { it != type1 }
        return info.copy(
            type1 = type1,
            type2 = type2,
            baseHP = RoweBaseStatsTable.baseHp(info.id),
            baseAtk = RoweBaseStatsTable.baseAtk(info.id),
            baseDef = RoweBaseStatsTable.baseDef(info.id),
            baseSpA = RoweBaseStatsTable.baseSpA(info.id),
            baseSpD = RoweBaseStatsTable.baseSpD(info.id),
            baseSpe = RoweBaseStatsTable.baseSpe(info.id)
        )
    }

    private fun overlayMove(info: MoveInfo): MoveInfo {
        if (info.id !in 1 until RoweMoveMetaTable.MOVE_COUNT) {
            return info.copy(categoryVerified = false)
        }
        val split = RoweMoveMetaTable.split(info.id)
        val (category, verified) = when (split) {
            RoweMoveMetaTable.SPLIT_PHYSICAL -> MoveCategory.PHYSICAL to true
            RoweMoveMetaTable.SPLIT_SPECIAL -> MoveCategory.SPECIAL to true
            RoweMoveMetaTable.SPLIT_STATUS -> MoveCategory.STATUS to true
            // Adaptive (split == 3) has no fixed category; callers must opt in via isAdaptiveCategoryMove.
            else -> info.category to false
        }
        val type = ROWE_TYPE_MAP[RoweMoveMetaTable.typeId(info.id)] ?: info.type
        return info.copy(
            type = type,
            category = category,
            power = RoweMoveMetaTable.power(info.id),
            accuracy = RoweMoveMetaTable.accuracy(info.id),
            pp = RoweMoveMetaTable.pp(info.id),
            categoryVerified = verified
        )
    }

    private fun isPinnedRomHydrated(pack: RuntimeRomDataPack): Boolean =
        pack.romSha256.equals(ROM_SHA256, ignoreCase = true)

    /** True for this pack and for a runtime pack hydrated from the exact R.O.W.E. v2.1.9.1 ROM. */
    fun isRowePack(pack: GameDataPack): Boolean =
        pack === this || (pack is RuntimeRomDataPack && isPinnedRomHydrated(pack))

    /**
     * True when [moveId] in a R.O.W.E. [pack] has gBattleMoves split == 3 (344 Volt Tackle, 729 Shell
     * Side Arm, 825 Seasonal Beam): the attacker's higher staged attacking stat picks the category, so
     * these moves keep `categoryVerified = false` and must be calculated as `Adaptive`.
     */
    fun isAdaptiveCategoryMove(pack: GameDataPack, moveId: Int): Boolean =
        isRowePack(pack) && RoweMoveMetaTable.isAdaptiveSplit(moveId)

    private val hydrator = RuntimeRomPackHydrator()

    @Volatile
    private var hydratedPack: RuntimeRomDataPack? = null

    /**
     * Builds the pinned [RuntimeRomTableConfig] for R.O.W.E. v2.1.9.1 Experimental using the
     * exact ROM addresses from `tools/rom-evidence/rowe_data_contract.json`.
     */
    fun runtimeTableConfig(): RuntimeRomTableConfig = RuntimeRomTableConfig(
        tables = RuntimeRomTableSpec(
            id = id,
            species = SpeciesTableSpec(
                baseStatsAddress = G_BASE_STATS_ADDRESS,
                baseStatsStride = SPECIES_BASE_STATS_STRIDE,
                count = SPECIES_RECORD_COUNT,
                hpOffset = 0,
                atkOffset = 2,
                defOffset = 4,
                speOffset = 6,
                spaOffset = 8,
                spdOffset = 10,
                type1Offset = 12,
                type2Offset = 13,
                namesAddress = G_SPECIES_NAMES_ADDRESS,
                namesStride = SPECIES_NAME_STRIDE,
                baseStatsVerified = true,
                baseStatsAreU16 = true
            ),
            moves = MoveTableSpec(
                movesAddress = G_BATTLE_MOVES_ADDRESS,
                movesStride = BATTLE_MOVE_STRIDE,
                count = MOVE_RECORD_COUNT,
                powerOffset = 2,
                typeOffset = 3,
                accuracyOffset = 4,
                ppOffset = 5,
                categoryRule = MoveCategoryRule.BYTE_FIELD,
                splitOffset = 16,
                namesAddress = G_MOVE_NAMES_ADDRESS,
                namesStride = MOVE_NAME_STRIDE,
                accuracyPpVerified = true,
                adaptiveSplitByte = 3
            ),
            typeMapping = ROWE_TYPE_MAP,
            sanity = SanityProbeSpec(
                minSpeciesCount = 16,
                maxSpeciesCount = SPECIES_RECORD_COUNT,
                minMoveCount = 16,
                maxMoveCount = MOVE_RECORD_COUNT,
                minNonZeroStatSpeciesRatio = 0.5,
                minValidDecodedNameRatio = 0.7
            ),
            layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE,
            items = ItemTableSpec(
                itemsAddress = G_ITEMS_ADDRESS,
                itemsStride = ITEM_RECORD_STRIDE,
                count = ITEM_RECORD_COUNT,
                nameOffset = 0,
                nameMaxLength = 18,
                nameIsPointer = false,
                descPtrOffset = 28,
                descPtrTargetAligned = false
            )
        ),
        generation = generation,
        hasFairyType = hasFairyType,
        hasPhysicalSpecialSplit = hasPhysicalSpecialSplit,
        steelResistsGhostDark = false,
        typeChart = RuntimeTypeChartSpec(
            address = TYPE_EFFECTIVENESS_ADDRESS,
            count = TYPE_CHART_DIMENSION,
            encoding = RuntimeTypeChartEncoding.EXPANSION_UQ4_12_MATRIX
        ),
        hasStellarType = hasStellarType,
        formPointerTableAddress = FORM_POINTER_TABLE_ADDRESS
    )

    @Synchronized
    fun hydrateFromRom(
        romBytes: ByteArray,
        expectedSha256: String? = ROM_SHA256,
        config: RuntimeRomTableConfig = runtimeTableConfig()
    ): HydrationResult {
        val result = hydrator.hydrate(romBytes, config, expectedSha256)
        hydratedPack = (result as? HydrationResult.Success)?.pack
        return result
    }

    @Synchronized
    fun hydrateFromRom(
        romFile: File,
        expectedSha256: String? = ROM_SHA256,
        config: RuntimeRomTableConfig = runtimeTableConfig()
    ): HydrationResult {
        val result = hydrator.hydrate(romFile, config, expectedSha256)
        hydratedPack = (result as? HydrationResult.Success)?.pack
        return result
    }

    @Synchronized
    fun clearHydratedRom() {
        hydratedPack = null
        hydrator.clearActive()
    }

    fun isHydrated(): Boolean = hydratedPack != null

    fun resolveFormSpecies(
        romBytes: ByteArray,
        rawSpeciesId: Int,
        rawFormId: Int
    ): RoweFormResolution = RoweFormResolver.resolve(
        romBytes = romBytes,
        speciesId = rawSpeciesId,
        formId = rawFormId,
        formPointerTableAddress = FORM_POINTER_TABLE_ADDRESS,
        speciesCount = SPECIES_RECORD_COUNT
    )

    override fun getSpecies(id: Int): SpeciesInfo? {
        hydratedPack?.let { pack ->
            val sp = pack.getSpecies(id) ?: return null
            return if (isPinnedRomHydrated(pack)) overlaySpecies(sp) else sp
        }
        return staticSpeciesById[id]
    }

    override fun getSpeciesByNationalDex(nationalDex: Int): SpeciesInfo? {
        hydratedPack?.let { pack ->
            val sp = pack.getSpeciesByNationalDex(nationalDex) ?: return null
            return if (isPinnedRomHydrated(pack)) overlaySpecies(sp) else sp
        }
        return staticSpeciesById[nationalDex]
    }

    override fun romSpeciesIdForNationalDex(nationalDex: Int): Int? =
        hydratedPack?.romSpeciesIdForNationalDex(nationalDex) ?: nationalDex.takeIf { it > 0 }

    override fun resolveFormSpecies(rawSpeciesId: Int, rawFormId: Int): Int? =
        hydratedPack?.resolveFormSpecies(rawSpeciesId, rawFormId)

    override fun getMove(id: Int): MoveInfo? {
        hydratedPack?.let { pack ->
            val mv = pack.getMove(id) ?: return null
            return if (isPinnedRomHydrated(pack)) overlayMove(mv) else mv
        }
        return staticMovesById[id]
    }

    override fun getSpeciesByName(name: String): SpeciesInfo? {
        hydratedPack?.let { pack ->
            val sp = pack.getSpeciesByName(name) ?: return null
            return if (isPinnedRomHydrated(pack)) overlaySpecies(sp) else sp
        }
        return staticSpeciesByName[normalizeName(name)]
    }

    override fun getMoveByName(name: String): MoveInfo? {
        hydratedPack?.let { pack ->
            val mv = pack.getMoveByName(name) ?: return null
            return if (isPinnedRomHydrated(pack)) overlayMove(mv) else mv
        }
        return staticMovesByName[normalizeName(name)]
    }

    override fun getEffectiveness(attackType: PokemonType, defType: PokemonType): Double {
        hydratedPack?.let { return it.getEffectiveness(attackType, defType) }
        return TypeChart.getEffectiveness(attackType, defType, steelResistsGhostDark = false).toDouble()
    }

    override fun isSpeciesAuthoritative(id: Int): Boolean {
        hydratedPack?.let { pack ->
            return pack.isSpeciesAuthoritative(id) ||
                (isPinnedRomHydrated(pack) && pack.getSpecies(id) != null && RoweBaseStatsTable.hasNonZeroStats(id))
        }
        return staticSpeciesById[id] != null && RoweBaseStatsTable.hasNonZeroStats(id)
    }

    override fun isMoveAuthoritative(id: Int): Boolean {
        hydratedPack?.let { pack ->
            return pack.isMoveAuthoritative(id) ||
                (isPinnedRomHydrated(pack) && pack.getMove(id) != null && RoweMoveMetaTable.isSplitVerified(id))
        }
        return staticMovesById[id] != null && RoweMoveMetaTable.isSplitVerified(id)
    }

    fun getItemName(id: Int): String? = hydratedPack?.getItemName(id)

    private fun normalizeName(name: String): String = name.trim().lowercase()
}
