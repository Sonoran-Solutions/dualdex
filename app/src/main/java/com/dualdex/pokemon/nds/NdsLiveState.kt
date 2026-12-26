package com.dualdex.pokemon.nds

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Gen 4 main-RAM layout. [nativeId] is `NdsGen4Variant`; [profileId] is the ROM profile it belongs to. */
enum class NdsGen4Variant(val nativeId: Int, val profileId: String) {
    DIAMOND(0, "nds_diamond"),
    PEARL(1, "nds_pearl"),
    PLATINUM(2, "nds_platinum"),
    HEARTGOLD(3, "nds_heartgold"),
    SOULSILVER(4, "nds_soulsilver"),
    RENEGADE_PLATINUM(5, "nds_renegade_platinum"),
    PLATINUM_KAIZO(6, "nds_platinum_kaizo"),
    SACRED_GOLD_STORM_SILVER(7, "nds_sacred_gold_storm_silver");

    companion object {
        fun forProfile(profileId: String): NdsGen4Variant? = entries.firstOrNull { it.profileId == profileId }
    }
}

/** Gen 5 main-RAM layout. [nativeId] is `NdsGen5Variant`. */
enum class NdsGen5Variant(val nativeId: Int, val profileId: String) {
    BLACK(0, "nds_black"),
    WHITE(1, "nds_white"),
    BLACK2(2, "nds_black2"),
    WHITE2(3, "nds_white2"),
    BLAZE_BLACK2_REDUX(4, "nds_blaze_black2_volt_white2_redux"),
    VOLT_WHITE2_REDUX(5, "nds_blaze_black2_volt_white2_redux");

    companion object {
        /** Null for a profile that covers two cartridges, which the profile alone cannot tell apart. */
        fun forProfile(profileId: String): NdsGen5Variant? = entries.singleOrNull { it.profileId == profileId }
    }
}

enum class NdsGender { MALE, FEMALE, NONE }

enum class NdsWeather { NONE, RAIN, SANDSTORM, SUN, HAIL, FOG }

data class NdsStatBytes(
    val hp: Int, val attack: Int, val defense: Int, val speed: Int, val spAttack: Int, val spDefense: Int
)

data class NdsStats(val attack: Int, val defense: Int, val speed: Int, val spAttack: Int, val spDefense: Int)

/** Stat stages, -6..+6. */
data class NdsStatStages(
    val attack: Int, val defense: Int, val speed: Int, val spAttack: Int, val spDefense: Int,
    val accuracy: Int, val evasion: Int
)

/** The status word of a party record or battler. */
@JvmInline
value class NdsStatus(val raw: Long) {
    val sleepTurns: Int get() = (raw and 7L).toInt()
    val isPoisoned: Boolean get() = raw and 0x08L != 0L
    val isBurned: Boolean get() = raw and 0x10L != 0L
    val isFrozen: Boolean get() = raw and 0x20L != 0L
    val isParalyzed: Boolean get() = raw and 0x40L != 0L
    val isBadlyPoisoned: Boolean get() = raw and 0x80L != 0L
}

data class NdsMoveSlot(val moveId: Int, val pp: Int)

/** What only a party record carries. During a Gen 4 battle these are the values from before it. */
data class NdsPartyStats(
    val status: NdsStatus, val level: Int, val currentHp: Int, val maxHp: Int, val stats: NdsStats
)

/** A stored record. [species] is a National Dex number; for an egg, the species inside. */
data class NdsPokemon(
    val pid: Long,
    val otId: Int,
    val otSecretId: Int,
    val isShiny: Boolean,
    val species: Int,
    val heldItem: Int,
    val experience: Long,
    /** Remaining hatch cycles for an egg. */
    val friendship: Int,
    val ability: Int,
    val hasHiddenAbility: Boolean,
    val nature: Int,
    val moves: List<NdsMoveSlot>,
    val ppUps: List<Int>,
    val ivs: NdsStatBytes,
    val evs: NdsStatBytes,
    val isEgg: Boolean,
    val isNicknamed: Boolean,
    val isFatefulEncounter: Boolean,
    val gender: NdsGender,
    val form: Int,
    val pokerus: Int,
    val nickname: String,
    val otName: String,
    /** Null for a PC box record. */
    val party: NdsPartyStats?
)

data class NdsPartySnapshot(val members: List<NdsPokemon>)

/** [slots] always has 30 entries; null is an empty slot. */
data class NdsBoxSnapshot(val boxIndex: Int, val slots: List<NdsPokemon?>)

/** [stats] exclude [stages]. After Transform, [species] is the copied one. */
data class NdsBattler(
    val side: Int,
    val partySlot: Int,
    val species: Int,
    val form: Int,
    val isShiny: Boolean,
    val gender: NdsGender,
    val heldItem: Int,
    val ability: Int,
    val type1: Int,
    val type2: Int,
    val level: Int,
    val currentHp: Int,
    val maxHp: Int,
    val stats: NdsStats,
    val moves: List<NdsMoveSlot>,
    val stages: NdsStatStages,
    val status: NdsStatus,
    val volatileRaw: Long,
    val isTransformed: Boolean,
    val isIllusion: Boolean,
    val hasSubstitute: Boolean,
    val substituteHp: Int
)

/** Turn counters are meaningful only while their effect is active; 0 means inactive for the plain counts. */
data class NdsSideState(
    val reflect: Boolean, val lightScreen: Boolean, val safeguard: Boolean, val mist: Boolean, val stealthRock: Boolean,
    val reflectTurns: Int, val lightScreenTurns: Int, val safeguardTurns: Int, val mistTurns: Int,
    val tailwindTurns: Int, val luckyChantTurns: Int, val spikesLayers: Int, val toxicSpikesLayers: Int
)

data class NdsActiveBattle(
    val isDoubles: Boolean,
    /** Two or four positions; odd ones are the opponent. Null is an empty position. */
    val battlers: List<NdsBattler?>,
    val weather: NdsWeather,
    val isWeatherPermanent: Boolean,
    val weatherTurns: Long,
    val trickRoomTurns: Int,
    val gravityTurns: Int,
    val playerSide: NdsSideState,
    val opponentSide: NdsSideState
)

/** [battle] is null when the game is running but not in a battle. */
data class NdsBattleSnapshot(val battle: NdsActiveBattle?)

/** One poll of a running DS game. Null means not read, never "empty" or "not in a battle". */
data class NdsLiveState(val party: NdsPartySnapshot?, val battle: NdsBattleSnapshot?)

data class NdsGen4Progress(
    val trainerId: Int, val trainerSecretId: Int,
    /** Sinnoh or Johto. */
    val badgesMask: Int,
    /** HeartGold and SoulSilver only. */
    val kantoBadgesMask: Int,
    val mapId: Int, val x: Int, val z: Int
)

/** [mapId] is null on every stock layout: its address is not known. */
data class NdsGen5Progress(val badgesMask: Int, val mapId: Int?)

/**
 * Decodes the little-endian wire built by `native/src/nds_wire.c`. A missing, short, oversized,
 * mislabelled or out-of-range wire decodes to null, never to a partial snapshot.
 */
internal class NdsWireReader private constructor(bytes: ByteArray) {
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)

    private class Malformed : RuntimeException()

    private fun u8() = buffer.get().toInt() and 0xFF
    private fun s8() = buffer.get().toInt()
    private fun u16() = buffer.short.toInt() and 0xFFFF
    private fun u32() = buffer.int.toLong() and 0xFFFFFFFFL
    private fun s32() = buffer.int
    private fun flag() = when (u8()) {
        0 -> false
        1 -> true
        else -> throw Malformed()
    }

    private inline fun <reified T : Enum<T>> enum(): T = enumValues<T>().getOrNull(u8()) ?: throw Malformed()

    private fun text(size: Int): String {
        val raw = ByteArray(size).also { buffer.get(it) }
        val end = raw.indexOf(0.toByte()).let { if (it < 0) size else it }
        return String(raw, 0, end, Charsets.UTF_8)
    }

    // Named arguments and list elements are evaluated in the order written, which is the wire order.
    private fun moves(): List<NdsMoveSlot> {
        val ids = List(MOVE_SLOTS) { u16() }
        return ids.map { NdsMoveSlot(it, u8()) }
    }

    private fun statBytes() = NdsStatBytes(u8(), u8(), u8(), u8(), u8(), u8())
    private fun stats() = NdsStats(u16(), u16(), u16(), u16(), u16())
    private fun partyStats() = NdsPartyStats(NdsStatus(u32()), u8(), u16(), u16(), stats())

    private fun pokemon(): NdsPokemon? = if (!flag()) null else NdsPokemon(
        pid = u32(), otId = u16(), otSecretId = u16(), isShiny = flag(), species = u16(), heldItem = u16(),
        experience = u32(), friendship = u8(), ability = u8(), hasHiddenAbility = flag(), nature = u8(),
        moves = moves(), ppUps = List(MOVE_SLOTS) { u8() }, ivs = statBytes(), evs = statBytes(),
        isEgg = flag(), isNicknamed = flag(), isFatefulEncounter = flag(), gender = enum<NdsGender>(),
        form = u8(), pokerus = u8(), nickname = text(NICKNAME_BYTES), otName = text(OT_NAME_BYTES),
        party = if (flag()) partyStats() else null
    )

    private fun battler(): NdsBattler? = if (!flag()) null else NdsBattler(
        side = u8(), partySlot = u8(), species = u16(), form = u8(), isShiny = flag(), gender = enum<NdsGender>(),
        heldItem = u16(), ability = u16(), type1 = u8(), type2 = u8(), level = u8(), currentHp = u16(), maxHp = u16(),
        stats = stats(), moves = moves(), stages = NdsStatStages(s8(), s8(), s8(), s8(), s8(), s8(), s8()),
        status = NdsStatus(u32()), volatileRaw = u32(), isTransformed = flag(), isIllusion = flag(),
        hasSubstitute = flag(), substituteHp = u16()
    )

    private fun side() = NdsSideState(
        reflect = flag(), lightScreen = flag(), safeguard = flag(), mist = flag(), stealthRock = flag(),
        reflectTurns = u8(), lightScreenTurns = u8(), safeguardTurns = u8(), mistTurns = u8(),
        tailwindTurns = u8(), luckyChantTurns = u8(), spikesLayers = u8(), toxicSpikesLayers = u8()
    )

    private fun activeBattle(): NdsActiveBattle {
        val isDoubles = flag()
        val count = u8()
        if (count != if (isDoubles) 4 else 2) throw Malformed()
        return NdsActiveBattle(
            isDoubles = isDoubles, battlers = List(count) { battler() }, weather = enum<NdsWeather>(),
            isWeatherPermanent = flag(), weatherTurns = u32(), trickRoomTurns = u8(), gravityTurns = u8(),
            playerSide = side(), opponentSide = side()
        )
    }

    companion object {
        private const val MOVE_SLOTS = 4
        private const val NICKNAME_BYTES = 34
        private const val OT_NAME_BYTES = 25
        private const val PARTY_CAPACITY = 6
        private const val BOX_SLOTS = 30
        private const val KIND_PARTY = 1
        private const val KIND_BOX = 2
        private const val KIND_PROGRESS = 3
        private const val KIND_BATTLE = 4

        private fun <T : Any> decode(wire: ByteArray?, generation: Int, kind: Int, body: NdsWireReader.() -> T): T? {
            if (wire == null) return null
            val reader = NdsWireReader(wire)
            return try {
                if (reader.u8() != generation || reader.u8() != kind) return null
                reader.body().takeIf { !reader.buffer.hasRemaining() }
            } catch (_: BufferUnderflowException) {
                null
            } catch (_: Malformed) {
                null
            }
        }

        fun party(wire: ByteArray?, generation: Int): NdsPartySnapshot? = decode(wire, generation, KIND_PARTY) {
            val count = u8()
            if (count > PARTY_CAPACITY) throw Malformed()
            NdsPartySnapshot(List(count) { pokemon() ?: throw Malformed() })
        }

        fun box(wire: ByteArray?, generation: Int): NdsBoxSnapshot? = decode(wire, generation, KIND_BOX) {
            NdsBoxSnapshot(boxIndex = u8(), slots = List(BOX_SLOTS) { pokemon() })
        }

        fun battle(wire: ByteArray?, generation: Int): NdsBattleSnapshot? = decode(wire, generation, KIND_BATTLE) {
            NdsBattleSnapshot(if (flag()) activeBattle() else null)
        }

        fun gen4Progress(wire: ByteArray?): NdsGen4Progress? = decode(wire, 4, KIND_PROGRESS) {
            NdsGen4Progress(u16(), u16(), u8(), u8(), u16(), s32(), s32())
        }

        fun gen5Progress(wire: ByteArray?): NdsGen5Progress? = decode(wire, 5, KIND_PROGRESS) {
            val badges = u8()
            val isMapKnown = flag()
            val map = u16()
            NdsGen5Progress(badges, map.takeIf { isMapKnown })
        }
    }
}
