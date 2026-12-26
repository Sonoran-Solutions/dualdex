package com.dualdex.pokemon

import com.dualdex.emulator.LibretroHost
import com.dualdex.pokemon.nds.NdsBattleSnapshot
import com.dualdex.pokemon.nds.NdsBoxSnapshot
import com.dualdex.pokemon.nds.NdsGen4Progress
import com.dualdex.pokemon.nds.NdsGen4Variant
import com.dualdex.pokemon.nds.NdsGen5Progress
import com.dualdex.pokemon.nds.NdsGen5Variant
import com.dualdex.pokemon.nds.NdsPartySnapshot
import com.dualdex.pokemon.nds.NdsWireReader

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

/** Gen 1 WRAM layout. Pick it from the verified ROM identity; the memory itself does not say. */
enum class Gen1GameVariant(val nativeId: Int) { RED_BLUE(0), YELLOW(1) }

/** Gen 2 WRAM layout. Pick it from the verified ROM identity; the memory itself does not say. */
enum class Gen2GameVariant(val nativeId: Int) { GOLD_SILVER(0), CRYSTAL(1) }

/** Determinant values, 0..15. [hp] is derived from the other four. */
data class GbDvs(val attack: Int, val defense: Int, val speed: Int, val special: Int, val hp: Int)

/** 16-bit cartridge Stat Experience. */
data class GbStatExp(val hp: Int, val attack: Int, val defense: Int, val speed: Int, val special: Int)

/** One of the four move slots; [moveId] 0 is an empty slot. */
data class GbMoveSlot(val moveId: Int, val pp: Int, val ppUps: Int)

data class Gen1Stats(val attack: Int, val defense: Int, val speed: Int, val special: Int)

data class Gen2Stats(val attack: Int, val defense: Int, val speed: Int, val spAttack: Int, val spDefense: Int)

/** Stat stages, -6..+6. */
data class Gen1StatStages(
    val attack: Int, val defense: Int, val speed: Int, val special: Int, val accuracy: Int, val evasion: Int
)

/** Stat stages, -6..+6. */
data class Gen2StatStages(
    val attack: Int, val defense: Int, val speed: Int, val spAttack: Int, val spDefense: Int,
    val accuracy: Int, val evasion: Int
)

data class Gen1PartyMon(
    val internalSpecies: Int,
    val nationalSpecies: Int,
    val level: Int,
    val status: Int,
    val type1: Int,
    val type2: Int,
    val catchRateOrHeldItem: Int,
    val moves: List<GbMoveSlot>,
    val dvs: GbDvs,
    val hp: Int,
    val maxHp: Int,
    val stats: Gen1Stats,
    val otId: Int,
    val experience: Long,
    val statExp: GbStatExp,
    val nickname: String,
    val otName: String
)

/** [badgesMask] bit 0 = Boulder .. bit 7 = Earth. */
data class Gen1PartySnapshot(val badgesMask: Int, val members: List<Gen1PartyMon>)

/** [stats] are the live, battle-modified values. */
data class Gen1BattleMon(
    val internalSpecies: Int,
    val nationalSpecies: Int,
    val level: Int,
    val status: Int,
    val type1: Int,
    val type2: Int,
    val catchRate: Int,
    val moves: List<GbMoveSlot>,
    val dvs: GbDvs,
    val hp: Int,
    val maxHp: Int,
    val stats: Gen1Stats
)

data class Gen1ActiveBattle(
    val partyCount: Int,
    val activePartySlot: Int,
    val badgesMask: Int,
    val player: Gen1BattleMon,
    val playerStages: Gen1StatStages,
    val enemy: Gen1BattleMon,
    val enemyStages: Gen1StatStages
)

/** [battle] is null outside battle. [rawBattleState] is `wIsInBattle` (1 wild, 2 trainer, 0xFF lost). */
data class Gen1BattleSnapshot(val rawBattleState: Int, val battle: Gen1ActiveBattle?)

/** For an egg, [species] is the species inside and [happiness] the remaining hatch cycles. */
data class Gen2PartyMon(
    val species: Int,
    val isEgg: Boolean,
    val isShiny: Boolean,
    val heldItem: Int,
    val level: Int,
    val status: Int,
    val happiness: Int,
    val pokerus: Int,
    val caughtData: Int,
    val moves: List<GbMoveSlot>,
    val dvs: GbDvs,
    val hp: Int,
    val maxHp: Int,
    val stats: Gen2Stats,
    val otId: Int,
    val experience: Long,
    val statExp: GbStatExp,
    val nickname: String,
    val otName: String
)

data class Gen2PartySnapshot(val members: List<Gen2PartyMon>)

/** [stats] are the live, battle-modified values. */
data class Gen2BattleMon(
    val species: Int,
    val isShiny: Boolean,
    val heldItem: Int,
    val level: Int,
    val status: Int,
    val happiness: Int,
    val type1: Int,
    val type2: Int,
    val moves: List<GbMoveSlot>,
    val dvs: GbDvs,
    val hp: Int,
    val maxHp: Int,
    val stats: Gen2Stats
)

data class Gen2ActiveBattle(
    val partyCount: Int,
    val activePartySlot: Int,
    val player: Gen2BattleMon,
    val playerStages: Gen2StatStages,
    val enemy: Gen2BattleMon,
    val enemyStages: Gen2StatStages
)

/** [battle] is null outside battle. [rawBattleState] is `wBattleMode` (1 wild, 2 trainer). */
data class Gen2BattleSnapshot(val rawBattleState: Int, val battle: Gen2ActiveBattle?)

/**
 * Decodes the little-endian wire built by the Gen 1/2 readers in `dualdex_jni.c`. A missing, short,
 * oversized or mislabelled wire decodes to null, never to a partial snapshot.
 */
internal class GbWireReader private constructor(bytes: ByteArray) {
    private val buffer = java.nio.ByteBuffer.wrap(bytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)

    private fun u8() = buffer.get().toInt() and 0xFF
    private fun s8() = buffer.get().toInt()
    private fun u16() = buffer.short.toInt() and 0xFFFF
    private fun u32() = buffer.int.toLong() and 0xFFFFFFFFL
    private fun flag() = u8() != 0

    private fun name(): String {
        val raw = ByteArray(NAME_BYTES).also { buffer.get(it) }
        val end = raw.indexOf(0.toByte()).let { if (it < 0) raw.size else it }
        return String(raw, 0, end, Charsets.UTF_8)
    }

    private fun moves(): List<GbMoveSlot> {
        val raw = IntArray(12) { u8() }
        return List(4) { GbMoveSlot(raw[it], raw[4 + it], raw[8 + it]) }
    }

    private fun dvs() = GbDvs(u8(), u8(), u8(), u8(), u8())
    private fun statExp() = GbStatExp(u16(), u16(), u16(), u16(), u16())
    private fun gen1Stats() = Gen1Stats(u16(), u16(), u16(), u16())
    private fun gen2Stats() = Gen2Stats(u16(), u16(), u16(), u16(), u16())
    private fun gen1Stages() = Gen1StatStages(s8(), s8(), s8(), s8(), s8(), s8())
    private fun gen2Stages() = Gen2StatStages(s8(), s8(), s8(), s8(), s8(), s8(), s8())

    // Named arguments are evaluated in the order written, which is the wire order.
    private fun gen1PartyMon() = Gen1PartyMon(
        internalSpecies = u8(), nationalSpecies = u16(), level = u8(), status = u8(),
        type1 = u8(), type2 = u8(), catchRateOrHeldItem = u8(), moves = moves(), dvs = dvs(),
        hp = u16(), maxHp = u16(), stats = gen1Stats(), otId = u16(), experience = u32(),
        statExp = statExp(), nickname = name(), otName = name()
    )

    private fun gen1BattleMon() = Gen1BattleMon(
        internalSpecies = u8(), nationalSpecies = u16(), level = u8(), status = u8(),
        type1 = u8(), type2 = u8(), catchRate = u8(), moves = moves(), dvs = dvs(),
        hp = u16(), maxHp = u16(), stats = gen1Stats()
    )

    private fun gen2PartyMon() = Gen2PartyMon(
        species = u8(), isEgg = flag(), isShiny = flag(), heldItem = u8(), level = u8(), status = u8(),
        happiness = u8(), pokerus = u8(), caughtData = u16(), moves = moves(), dvs = dvs(),
        hp = u16(), maxHp = u16(), stats = gen2Stats(), otId = u16(), experience = u32(),
        statExp = statExp(), nickname = name(), otName = name()
    )

    private fun gen2BattleMon() = Gen2BattleMon(
        species = u8(), isShiny = flag(), heldItem = u8(), level = u8(), status = u8(),
        happiness = u8(), type1 = u8(), type2 = u8(), moves = moves(), dvs = dvs(),
        hp = u16(), maxHp = u16(), stats = gen2Stats()
    )

    private fun <T> party(mon: () -> T): List<T>? {
        val count = u8()
        return if (count <= PARTY_CAPACITY) List(count) { mon() } else null
    }

    companion object {
        private const val NAME_BYTES = 34
        private const val PARTY_CAPACITY = 6
        private const val KIND_PARTY = 1
        private const val KIND_BATTLE = 2

        private fun <T : Any> decode(wire: ByteArray?, generation: Int, kind: Int, body: GbWireReader.() -> T?): T? {
            if (wire == null) return null
            val reader = GbWireReader(wire)
            return try {
                if (reader.u8() != generation || reader.u8() != kind) return null
                reader.body()?.takeIf { !reader.buffer.hasRemaining() }
            } catch (_: java.nio.BufferUnderflowException) {
                null
            }
        }

        fun gen1Party(wire: ByteArray?): Gen1PartySnapshot? = decode(wire, 1, KIND_PARTY) {
            val badges = u8()
            party { gen1PartyMon() }?.let { Gen1PartySnapshot(badges, it) }
        }

        fun gen1Battle(wire: ByteArray?): Gen1BattleSnapshot? = decode(wire, 1, KIND_BATTLE) {
            val inBattle = flag()
            Gen1BattleSnapshot(
                rawBattleState = u8(),
                battle = if (!inBattle) null else Gen1ActiveBattle(
                    partyCount = u8(), activePartySlot = u8(), badgesMask = u8(),
                    player = gen1BattleMon(), playerStages = gen1Stages(),
                    enemy = gen1BattleMon(), enemyStages = gen1Stages()
                )
            )
        }

        fun gen2Party(wire: ByteArray?): Gen2PartySnapshot? = decode(wire, 2, KIND_PARTY) {
            party { gen2PartyMon() }?.let { Gen2PartySnapshot(it) }
        }

        fun gen2Battle(wire: ByteArray?): Gen2BattleSnapshot? = decode(wire, 2, KIND_BATTLE) {
            val inBattle = flag()
            Gen2BattleSnapshot(
                rawBattleState = u8(),
                battle = if (!inBattle) null else Gen2ActiveBattle(
                    partyCount = u8(), activePartySlot = u8(),
                    player = gen2BattleMon(), playerStages = gen2Stages(),
                    enemy = gen2BattleMon(), enemyStages = gen2Stages()
                )
            )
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

    private external fun nativeReadGen1Party(variant: Int): ByteArray?
    private external fun nativeReadGen1Battle(variant: Int): ByteArray?
    private external fun nativeReadGen2Party(variant: Int): ByteArray?
    private external fun nativeReadGen2Battle(variant: Int): ByteArray?

    /**
     * Live Game Boy party/battle reads from the running core. The caller holds the core lock (use
     * the [com.dualdex.emulator.LibretroCoreCoordinator] methods of the same names). Null when the
     * session is not GB/GBC, or when WRAM does not currently hold a valid party or battle.
     */
    internal fun readGen1Party(variant: Gen1GameVariant): Gen1PartySnapshot? =
        GbWireReader.gen1Party(nativeReadGen1Party(variant.nativeId))

    internal fun readGen1Battle(variant: Gen1GameVariant): Gen1BattleSnapshot? =
        GbWireReader.gen1Battle(nativeReadGen1Battle(variant.nativeId))

    internal fun readGen2Party(variant: Gen2GameVariant): Gen2PartySnapshot? =
        GbWireReader.gen2Party(nativeReadGen2Party(variant.nativeId))

    internal fun readGen2Battle(variant: Gen2GameVariant): Gen2BattleSnapshot? =
        GbWireReader.gen2Battle(nativeReadGen2Battle(variant.nativeId))

    private external fun nativeReadNdsGen4Party(variant: Int): ByteArray?
    private external fun nativeReadNdsGen4Box(variant: Int, boxIndex: Int): ByteArray?
    private external fun nativeReadNdsGen4Progress(variant: Int): ByteArray?
    private external fun nativeReadNdsGen4Battle(variant: Int): ByteArray?
    private external fun nativeReadNdsGen5Party(variant: Int): ByteArray?
    private external fun nativeReadNdsGen5Box(variant: Int, boxIndex: Int): ByteArray?
    private external fun nativeReadNdsGen5Progress(variant: Int): ByteArray?
    private external fun nativeReadNdsGen5Battle(variant: Int): ByteArray?

    /**
     * Nintendo DS main-RAM reads from the running core. The caller holds the core lock (use the
     * [com.dualdex.emulator.LibretroCoreCoordinator] methods of the same names). Null when the loaded
     * core is not running an NDS game with 4 MiB of main RAM, or when the state does not validate.
     */
    internal fun readNdsGen4Party(variant: NdsGen4Variant): NdsPartySnapshot? =
        NdsWireReader.party(nativeReadNdsGen4Party(variant.nativeId), 4)

    internal fun readNdsGen4Box(variant: NdsGen4Variant, boxIndex: Int): NdsBoxSnapshot? =
        NdsWireReader.box(nativeReadNdsGen4Box(variant.nativeId, boxIndex), 4)

    internal fun readNdsGen4Progress(variant: NdsGen4Variant): NdsGen4Progress? =
        NdsWireReader.gen4Progress(nativeReadNdsGen4Progress(variant.nativeId))

    internal fun readNdsGen4Battle(variant: NdsGen4Variant): NdsBattleSnapshot? =
        NdsWireReader.battle(nativeReadNdsGen4Battle(variant.nativeId), 4)

    internal fun readNdsGen5Party(variant: NdsGen5Variant): NdsPartySnapshot? =
        NdsWireReader.party(nativeReadNdsGen5Party(variant.nativeId), 5)

    internal fun readNdsGen5Box(variant: NdsGen5Variant, boxIndex: Int): NdsBoxSnapshot? =
        NdsWireReader.box(nativeReadNdsGen5Box(variant.nativeId, boxIndex), 5)

    internal fun readNdsGen5Progress(variant: NdsGen5Variant): NdsGen5Progress? =
        NdsWireReader.gen5Progress(nativeReadNdsGen5Progress(variant.nativeId))

    /** Always null today: no layout describes the Gen 5 battle state, so none is reported. */
    internal fun readNdsGen5Battle(variant: NdsGen5Variant): NdsBattleSnapshot? =
        NdsWireReader.battle(nativeReadNdsGen5Battle(variant.nativeId), 5)

    /**
     * Read the player's live map coordinates and location from EWRAM.
     */
    external fun readPlayerLocation(ewramBytes: ByteArray, gameId: Int): PlayerLocation?
}
