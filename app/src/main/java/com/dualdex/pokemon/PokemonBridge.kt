package com.dualdex.pokemon

import com.dualdex.emulator.LibretroHost

/** Status of a live Singles `gBattleMons` snapshot read from native memory. */
enum class LiveBattlerStatus(val code: Int) {
    UNAVAILABLE(0),
    OBSERVED(1),
    AMBIGUOUS(2);

    companion object {
        fun fromCode(code: Int): LiveBattlerStatus =
            values().firstOrNull { it.code == code } ?: UNAVAILABLE
    }
}

/** Family type-ID table used to decode [LiveBattlerSnapshot.type1]/[type2]/[type3]. */
enum class LiveBattlerTypeEncoding(val code: Int) {
    UNKNOWN(0),
    CFRU(1),
    EXPANSION_1BASED(2),
    ROWE_0BASED(3),
    VANILLA_GEN3(4);

    companion object {
        fun fromCode(code: Int): LiveBattlerTypeEncoding =
            values().firstOrNull { it.code == code } ?: UNKNOWN
    }
}

/**
 * Live in-battle `struct BattlePokemon` snapshot for verified non-H&S Singles battles
 * (CFRU, pokeemerald-expansion Trio, R.O.W.E. 2.1.9.1, and Vanilla Gen III / Kaizo / Legacy).
 */
data class LiveBattlerSnapshot(
    val status: LiveBattlerStatus = LiveBattlerStatus.UNAVAILABLE,
    val battlerIndex: Int = -1,
    val partySlot: Int = -1,
    val battlersCount: Int = 0,
    val absentBattlerFlags: Int = 0,
    val typeEncoding: LiveBattlerTypeEncoding = LiveBattlerTypeEncoding.UNKNOWN,
    val species: Int = 0,
    val attack: Int = 0,
    val defense: Int = 0,
    val speed: Int = 0,
    val spAttack: Int = 0,
    val spDefense: Int = 0,
    val hp: Int = 0,
    val maxHp: Int = 0,
    val level: Int = 0,
    val item: Int = 0,
    val ability: Int = 0,
    val type1: Int = 0,
    val type2: Int = 0,
    val type3: Int = 0,
    val status1: Int = 0,
    val statStages: List<Int> = List(8) { 0 },
    val personality: Int = 0,
    val otId: Int = 0,
    val moves: List<Int> = List(4) { 0 },
    val fieldStateObserved: Boolean = false,
    val battleWeather: Int = 0,
    val fieldStatuses: Int = 0,
    val sideStatus: Int = 0,
    val statuses3: Int = 0,
    val statuses4: Int = 0,
    val extraBattleFlags: Int = 0
) {
    /**
     * Decodes [type1]/[type2] into 1-2 standard modern [PokemonType]s, failing closed (`null`)
     * on any active 3rd type (Trick-or-Treat / Forest's Curse), Mystery/Aether, Stellar,
     * Blank/typeless, or unknown type ID.
     */
    fun resolveTypes(): List<PokemonType>? {
        if (status != LiveBattlerStatus.OBSERVED) return null
        val noThirdSentinel = when (typeEncoding) {
            LiveBattlerTypeEncoding.CFRU -> CFRU_TYPE_BLANK
            LiveBattlerTypeEncoding.EXPANSION_1BASED -> EXPANSION_TYPE_MYSTERY
            LiveBattlerTypeEncoding.ROWE_0BASED -> ROWE_TYPE_MYSTERY
            LiveBattlerTypeEncoding.VANILLA_GEN3 -> VANILLA_GEN3_NO_THIRD_TYPE
            LiveBattlerTypeEncoding.UNKNOWN -> return null
        }
        if (type3 != noThirdSentinel) return null
        val t1 = decodeSingleType(type1, typeEncoding) ?: return null
        val t2 = decodeSingleType(type2, typeEncoding) ?: return null
        return if (t1 == t2) listOf(t1) else listOf(t1, t2)
    }

    companion object {
        const val NATIVE_TUPLE_LEN: Int = 42
        const val ROLE_PLAYER: Int = 0
        const val ROLE_OPPONENT: Int = 1

        private const val CFRU_TYPE_BLANK = 20
        private const val EXPANSION_TYPE_MYSTERY = 10
        private const val ROWE_TYPE_MYSTERY = 9
        private const val VANILLA_GEN3_NO_THIRD_TYPE = 0xFF

        fun fromNativeArray(raw: IntArray?): LiveBattlerSnapshot {
            if (raw == null || raw.size < NATIVE_TUPLE_LEN) {
                return LiveBattlerSnapshot()
            }
            val parsedStatus = LiveBattlerStatus.fromCode(raw[0])
            if (parsedStatus != LiveBattlerStatus.OBSERVED) {
                return LiveBattlerSnapshot(
                    status = parsedStatus,
                    battlersCount = if (parsedStatus == LiveBattlerStatus.AMBIGUOUS) raw[3] else 0,
                    absentBattlerFlags = if (parsedStatus == LiveBattlerStatus.AMBIGUOUS) raw[4] else 0
                )
            }
            return LiveBattlerSnapshot(
                status = parsedStatus,
                battlerIndex = raw[1],
                partySlot = raw[2],
                battlersCount = raw[3],
                absentBattlerFlags = raw[4],
                typeEncoding = LiveBattlerTypeEncoding.fromCode(raw[5]),
                species = raw[6],
                attack = raw[7],
                defense = raw[8],
                speed = raw[9],
                spAttack = raw[10],
                spDefense = raw[11],
                hp = raw[12],
                maxHp = raw[13],
                level = raw[14],
                item = raw[15],
                ability = raw[16],
                type1 = raw[17],
                type2 = raw[18],
                type3 = raw[19],
                status1 = raw[20],
                statStages = (0 until 8).map { raw[21 + it] },
                personality = raw[29],
                otId = raw[30],
                moves = (0 until 4).map { raw[31 + it] },
                fieldStateObserved = raw[35] != 0,
                battleWeather = raw[36],
                fieldStatuses = raw[37],
                sideStatus = raw[38],
                statuses3 = raw[39],
                statuses4 = raw[40],
                extraBattleFlags = raw[41]
            )
        }

        private fun decodeSingleType(id: Int, encoding: LiveBattlerTypeEncoding): PokemonType? =
            when (encoding) {
                LiveBattlerTypeEncoding.CFRU -> when (id) {
                    0 -> PokemonType.NORMAL
                    1 -> PokemonType.FIGHTING
                    2 -> PokemonType.FLYING
                    3 -> PokemonType.POISON
                    4 -> PokemonType.GROUND
                    5 -> PokemonType.ROCK
                    6 -> PokemonType.BUG
                    7 -> PokemonType.GHOST
                    8 -> PokemonType.STEEL
                    10 -> PokemonType.FIRE
                    11 -> PokemonType.WATER
                    12 -> PokemonType.GRASS
                    13 -> PokemonType.ELECTRIC
                    14 -> PokemonType.PSYCHIC
                    15 -> PokemonType.ICE
                    16 -> PokemonType.DRAGON
                    17 -> PokemonType.DARK
                    23 -> PokemonType.FAIRY
                    else -> null
                }
                LiveBattlerTypeEncoding.EXPANSION_1BASED -> when (id) {
                    1 -> PokemonType.NORMAL
                    2 -> PokemonType.FIGHTING
                    3 -> PokemonType.FLYING
                    4 -> PokemonType.POISON
                    5 -> PokemonType.GROUND
                    6 -> PokemonType.ROCK
                    7 -> PokemonType.BUG
                    8 -> PokemonType.GHOST
                    9 -> PokemonType.STEEL
                    11 -> PokemonType.FIRE
                    12 -> PokemonType.WATER
                    13 -> PokemonType.GRASS
                    14 -> PokemonType.ELECTRIC
                    15 -> PokemonType.PSYCHIC
                    16 -> PokemonType.ICE
                    17 -> PokemonType.DRAGON
                    18 -> PokemonType.DARK
                    19 -> PokemonType.FAIRY
                    else -> null
                }
                LiveBattlerTypeEncoding.ROWE_0BASED -> when (id) {
                    0 -> PokemonType.NORMAL
                    1 -> PokemonType.FIGHTING
                    2 -> PokemonType.FLYING
                    3 -> PokemonType.POISON
                    4 -> PokemonType.GROUND
                    5 -> PokemonType.ROCK
                    6 -> PokemonType.BUG
                    7 -> PokemonType.GHOST
                    8 -> PokemonType.STEEL
                    10 -> PokemonType.FIRE
                    11 -> PokemonType.WATER
                    12 -> PokemonType.GRASS
                    13 -> PokemonType.ELECTRIC
                    14 -> PokemonType.PSYCHIC
                    15 -> PokemonType.ICE
                    16 -> PokemonType.DRAGON
                    17 -> PokemonType.DARK
                    18 -> PokemonType.FAIRY
                    else -> null
                }
                LiveBattlerTypeEncoding.VANILLA_GEN3 -> when (id) {
                    0 -> PokemonType.NORMAL
                    1 -> PokemonType.FIGHTING
                    2 -> PokemonType.FLYING
                    3 -> PokemonType.POISON
                    4 -> PokemonType.GROUND
                    5 -> PokemonType.ROCK
                    6 -> PokemonType.BUG
                    7 -> PokemonType.GHOST
                    8 -> PokemonType.STEEL
                    10 -> PokemonType.FIRE
                    11 -> PokemonType.WATER
                    12 -> PokemonType.GRASS
                    13 -> PokemonType.ELECTRIC
                    14 -> PokemonType.PSYCHIC
                    15 -> PokemonType.ICE
                    16 -> PokemonType.DRAGON
                    17 -> PokemonType.DARK
                    else -> null
                }
                LiveBattlerTypeEncoding.UNKNOWN -> null
            }
    }
}

object PokemonBridge {
    init {
        try {
            System.loadLibrary("dualdex_native")
        } catch (_: UnsatisfiedLinkError) {
            // Expected in host JVM unit tests where dualdex_native is built for Android targets.
        }
    }

    /**
     * Detect game from a 16-character ROM header title.
     */
    external fun detectGame(romTitle: String): Int

    /**
     * Parse a single raw 100-byte Pokemon memory block into ParsedPokemon.
     */
    external fun parsePokemon(rawBytes: ByteArray, isPartyMon: Boolean): ParsedPokemon?

    /**
     * Read the entire player party (up to 6 Pokemon) from a 256KB EWRAM buffer.
     *
     * Returns `null` on read, validation, or JNI conversion failure (fail-closed) and an empty
     * array (`size == 0`) for a valid 0-member party.
     */
    external fun readPlayerParty(ewramBytes: ByteArray, gameId: Int): Array<ParsedPokemon>?

    /**
     * Read the active enemy/opponent party from EWRAM during battle.
     *
     * Returns `null` on read, unsupported-layout, validation, or JNI conversion failure
     * (fail-closed) and an empty array (`size == 0`) for a valid 0-member party.
     */
    external fun readEnemyParty(ewramBytes: ByteArray, gameId: Int): Array<ParsedPokemon>?

    internal fun readPcBoxFromCore(gameId: Int, boxIndex: Int): PcBoxSnapshot {
        val metadata = IntArray(PcBoxSnapshot.NATIVE_METADATA_WORDS).apply { this[0] = 1 }
        val mons = LibretroHost.nativeReadPcBoxFromCore(gameId, boxIndex, metadata)
        return PcBoxSnapshot.fromNative(metadata, mons)
    }

    /**
     * Read the verified live Pokédex seen/caught bitfields from the running Libretro core.
     * Callers must hold the core lock and verify runtime ROM trust. Returns null when unavailable.
     */
    external fun nativeReadPokedex(gameId: Int): ByteArray?

    internal fun readPokedexFromCore(gameId: Int): PokedexSnapshot? =
        PokedexSnapshot.fromNativeBytes(nativeReadPokedex(gameId))

    /** Read the verified live Trainer Card from the running Libretro core (caller holds core lock). */
    external fun nativeReadTrainerCard(gameId: Int): ByteArray?

    internal fun readTrainerCardFromCore(gameId: Int): TrainerCardSnapshot? =
        TrainerCardSnapshot.fromNativeBytes(nativeReadTrainerCard(gameId))

    /** Read the verified live 5-pocket Bag from the running Libretro core (caller holds core lock). */
    external fun nativeReadBag(gameId: Int): ByteArray?

    internal fun readBagFromCore(gameId: Int): BagSnapshot? =
        BagSnapshot.fromNativeBytes(nativeReadBag(gameId))

    /**
     * Read the live Singles `gBattleMons` snapshot for verified non-H&S battle-capable
     * ROM hacks from the running Libretro core (caller holds core lock).
     */
    external fun nativeReadLiveBattlerState(gameId: Int, role: Int): IntArray?

    internal fun readLiveBattlerFromCore(gameId: Int, role: Int): LiveBattlerSnapshot =
        LiveBattlerSnapshot.fromNativeArray(nativeReadLiveBattlerState(gameId, role))

    /**
     * Read the player's live map coordinates and location from EWRAM.
     */
    external fun readPlayerLocation(ewramBytes: ByteArray, gameId: Int): PlayerLocation?
}
