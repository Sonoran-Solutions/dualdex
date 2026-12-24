package com.dualdex.chronicle

/** Hard bound on retained battles; the oldest is evicted first. */
const val MAX_BATTLES = 50

/** Hard bound on retained events per battle, including the pinned [BattleChronicleEvent.BattleStarted]. */
const val MAX_EVENTS_PER_BATTLE = 200

/** Foe HP is only ever public as a bar, so it is stored on this fixed scale instead of in HP points. */
const val FOE_HP_SCALE = 100

/** Display value of a field condition or status that is observed to be absent. */
const val CONDITION_NONE = "None"

enum class ChronicleSide(val label: String) { PLAYER("Player"), FOE("Foe") }

enum class ChronicleBattleKind(val label: String) {
    WILD("Wild"),
    TRAINER("Trainer"),
    DOUBLES("Doubles"),

    /** The running game exposes no verified way to tell a wild battle from a trainer battle. */
    UNKNOWN("Unclassified")
}

enum class ChronicleBattleOutcome(val label: String) {
    VICTORY("Victory"),
    DEFEAT("Defeat"),
    FLED("Fled"),
    CAUGHT("Caught"),

    /** Observation stopped, or the battle ended in a way that could not be observed. */
    INTERRUPTED("Interrupted or not observed")
}

enum class ChronicleStat(val label: String) {
    ATTACK("Attack"),
    DEFENSE("Defense"),
    SP_ATTACK("Sp. Atk"),
    SP_DEFENSE("Sp. Def"),
    SPEED("Speed"),
    ACCURACY("Accuracy"),
    EVASION("Evasion")
}

enum class ChronicleFieldCondition(val label: String) {
    WEATHER("Weather"),
    TERRAIN("Terrain"),
    TRICK_ROOM("Trick Room")
}

/** The only identity a battler has in the chronicle: what its health box shows. */
data class ChronicleBattler(val species: String, val level: Int) {
    init {
        requireText("species", species)
        require(level >= 0) { "level must be >= 0" }
    }
}

/**
 * One publicly visible battle event. There is deliberately no field for moves, held items,
 * abilities, IVs/EVs/natures, trainer IDs or personality values, so none can be exported.
 *
 * [turn] is `null` when the turn number could not be observed (before the first command menu, on
 * games without a verified battle-menu reader, or when recording began mid-battle).
 */
sealed interface BattleChronicleEvent {
    val turn: Int?

    data class BattleStarted(
        override val turn: Int?,
        val kind: ChronicleBattleKind,
        val areaName: String?,
        val playerLeads: List<ChronicleBattler>,
        val foeLeads: List<ChronicleBattler>,
        val weather: String?,
        val terrain: String?
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            areaName?.let { requireText("areaName", it) }
            weather?.let { requireText("weather", it) }
            terrain?.let { requireText("terrain", it) }
            require(playerLeads.size in 1..2 && foeLeads.size in 1..2) { "each side needs 1..2 leads" }
        }
    }

    /**
     * An HP change; positive [percentDelta] is healing. Player HP is in points. Foe HP is always on
     * the [FOE_HP_SCALE] scale: exact foe HP is hidden in-game and would expose its HP IV/EVs.
     */
    data class DamageDelta(
        override val turn: Int?,
        val side: ChronicleSide,
        val species: String,
        val hpBefore: Int,
        val hpAfter: Int,
        val maxHp: Int,
        val percentDelta: Int,
        val knockedOut: Boolean
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            requireText("species", species)
            require(maxHp > 0 && hpBefore in 0..maxHp && hpAfter in 0..maxHp) { "HP out of range" }
            require(side != ChronicleSide.FOE || maxHp == FOE_HP_SCALE) { "foe HP must be a percentage" }
            require(percentDelta == percentOf(hpAfter - hpBefore, maxHp)) { "percentDelta mismatch" }
            require(knockedOut == (hpAfter == 0)) { "knockedOut mismatch" }
        }
    }

    data class SwitchEvent(
        override val turn: Int?,
        val side: ChronicleSide,
        val outgoing: ChronicleBattler,
        val incoming: ChronicleBattler
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
        }
    }

    data class StatusChanged(
        override val turn: Int?,
        val side: ChronicleSide,
        val species: String,
        val previous: String,
        val current: String
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            requireText("species", species)
            requireText("previous", previous)
            requireText("current", current)
        }
    }

    /** [previous] is `null` when the condition had not been observable yet. */
    data class FieldConditionChanged(
        override val turn: Int?,
        val condition: ChronicleFieldCondition,
        val previous: String?,
        val current: String
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            previous?.let { requireText("previous", it) }
            requireText("current", current)
        }
    }

    data class StatStageChanged(
        override val turn: Int?,
        val side: ChronicleSide,
        val species: String,
        val stat: ChronicleStat,
        val oldStage: Int,
        val newStage: Int
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            requireText("species", species)
            require(oldStage in -6..6 && newStage in -6..6) { "stat stage must be in -6..6" }
        }
    }

    data class FaintEvent(
        override val turn: Int?,
        val side: ChronicleSide,
        val species: String,
        val level: Int
    ) : BattleChronicleEvent {
        init {
            requireTurn(turn)
            requireText("species", species)
            require(level >= 0) { "level must be >= 0" }
        }
    }

    data class BattleEnded(
        val outcome: ChronicleBattleOutcome,
        val totalTurns: Int?
    ) : BattleChronicleEvent {
        override val turn: Int? get() = totalTurns

        init {
            requireTurn(totalTurns)
        }
    }

    companion object {
        /** Signed share of [maxHp], rounded to the nearest whole percent. */
        fun percentOf(delta: Int, maxHp: Int): Int = Math.round(delta * 100.0 / maxHp).toInt()
    }
}

/**
 * One recorded battle. [events] always begins with its [BattleChronicleEvent.BattleStarted];
 * [truncatedEventsCount] counts the oldest later events evicted by the per-battle bound.
 */
data class BattleChronicleSession(
    val battleNumber: Int,
    val startedAtMs: Long,
    val endedAtMs: Long?,
    val events: List<BattleChronicleEvent>,
    val truncatedEventsCount: Int = 0
) {
    init {
        require(battleNumber >= 1) { "battleNumber must be >= 1" }
        require(startedAtMs >= 0L && (endedAtMs == null || endedAtMs >= 0L)) { "timestamps must be >= 0" }
        require(truncatedEventsCount >= 0) { "truncatedEventsCount must be >= 0" }
        require(events.size in 1..MAX_EVENTS_PER_BATTLE) { "a battle holds 1..$MAX_EVENTS_PER_BATTLE events" }
        require(events.withIndex().all { (i, e) -> (e is BattleChronicleEvent.BattleStarted) == (i == 0) }) {
            "BattleStarted must be the first event and only the first"
        }
        require(events.dropLast(1).none { it is BattleChronicleEvent.BattleEnded }) { "BattleEnded must be last" }
        require((endedAtMs != null) == (events.last() is BattleChronicleEvent.BattleEnded)) {
            "endedAtMs must be present exactly when the battle ended"
        }
    }

    val start: BattleChronicleEvent.BattleStarted get() = events.first() as BattleChronicleEvent.BattleStarted
    private val end: BattleChronicleEvent.BattleEnded? get() = events.last() as? BattleChronicleEvent.BattleEnded

    /** `null` while the battle is still running. */
    val outcome: ChronicleBattleOutcome? get() = end?.outcome
    val totalTurns: Int? get() = end?.totalTurns ?: events.mapNotNull { it.turn }.maxOrNull()
}

/** Immutable copy of the recorder contents, oldest battle first; a running battle is last. */
data class BattleChronicleLog(
    val battles: List<BattleChronicleSession> = emptyList(),
    val truncatedBattlesCount: Int = 0
)

private fun requireTurn(turn: Int?) = require(turn == null || turn >= 0) { "turn must be >= 0" }

/** Exported text must already be in sanitized, non-empty form. */
internal fun requireText(name: String, value: String) =
    require(value.isNotEmpty() && ChronicleTextSanitizer.singleLine(value) == value) { "$name is not sanitized text" }
