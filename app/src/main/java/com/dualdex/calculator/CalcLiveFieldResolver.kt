package com.dualdex.calculator

import com.dualdex.pokemon.LiveBattlerSnapshot
import com.dualdex.pokemon.LiveBattlerStatus
import com.dualdex.pokemon.LiveBattlerTypeEncoding
import com.dualdex.pokemon.hns.BattlerRuntimeObservation
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStateIds
import com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus
import com.dualdex.romhack.RomHackProfile

/** Classification of an observed live battle weather word. */
enum class LiveWeatherStatus {
    /** Authoritatively observed clear weather (`0`). */
    CLEAR,

    /** Authoritatively observed modelled ordinary weather (`Rain`, `Sun`, or `Sand`). */
    MODELLED,

    /** Observed non-zero weather bitmask not modelled for this family/profile (must fail closed). */
    UNMODELLED,

    /** Weather word was not observed or player/enemy snapshots disagreed. */
    UNOBSERVED
}

/** Classification of an observed live defender-side status word (`gSideStatuses`). */
enum class LiveSideStatus {
    /** Authoritatively observed no active side status (`0`). */
    NONE,

    /** Authoritatively observed Reflect and/or Light Screen only. */
    MODELLED,

    /** Observed non-screen side status bit (e.g., Aurora Veil, Safeguard, Mist; must fail closed). */
    UNMODELLED,

    /** Defender side status word was not observed. */
    UNOBSERVED
}

/**
 * Shared boundary-and-UI resolution of live battle field, defender side-status, volatile, and
 * gimmick state. Used by both [CalcRequestBoundary] and `CalcTabScreenView` so the calculator
 * boundary and the visible UI controls can never diverge.
 */
data class ResolvedLiveBattleField(
    val fieldStateObserved: Boolean,
    val weatherStatus: LiveWeatherStatus,
    val weatherName: String?,
    val defenderSideStatus: LiveSideStatus,
    val defenderSide: SideConditions?,
    val hasUnmodelledFieldOrVolatile: Boolean,
    val refusalReasonSummary: String?
) {
    val hasBlocker: Boolean
        get() = !fieldStateObserved ||
            weatherStatus == LiveWeatherStatus.UNMODELLED ||
            weatherStatus == LiveWeatherStatus.UNOBSERVED ||
            defenderSideStatus == LiveSideStatus.UNMODELLED ||
            defenderSideStatus == LiveSideStatus.UNOBSERVED ||
            hasUnmodelledFieldOrVolatile
}

/**
 * Pure UI presentation state for the Calc tab's Field Conditions card, derived from
 * [CalcLiveFieldResolver] and the user's preserved manual selections.
 */
data class CalcLiveFieldUiState(
    /** True when live battle observations control Weather & Defender Screens (manual toggles locked). */
    val isLiveControlled: Boolean,
    /** Display weather selection (`null` = `"None"`, or `"Sun"` / `"Rain"` / `"Sand"` / `"Hail"`). */
    val displayWeather: String?,
    /** Whether Reflect is displayed as active. */
    val displayReflect: Boolean,
    /** Whether Light Screen is displayed as active. */
    val displayLightScreen: Boolean,
    /** Status note / live badge text shown in the Field Conditions card. */
    val statusNote: String,
    /** Checkbox label for Reflect / Light Screen. */
    val screensCheckboxLabel: String,
    /** True when [statusNote] describes an unmodelled or unavailable live condition that fails closed. */
    val isWarning: Boolean
) {
    val displayAnyScreen: Boolean
        get() = displayReflect || displayLightScreen
}

/**
 * Single source of truth for decoding live battle weather, defender screens, and unmodelled
 * field/volatile/gimmick conditions across non-H&S (`LiveBattlerSnapshot`) and H&S
 * (`BattlerRuntimeObservation`) battles.
 */
object CalcLiveFieldResolver {

    const val MANUAL_FIELD_NOTE: String =
        "Weather and screens below are manual assumptions. In a live battle the " +
            "calculator uses the game's observed weather and screens instead."

    const val MANUAL_SCREENS_LABEL: String = "Reflect / Light Screen"

    /**
     * Decodes authoritative live field, defender side-status, volatile, and CFRU gimmick/circus
     * state from a pair of non-H&S [LiveBattlerSnapshot]s.
     *
     * Weather decoding is keyed strictly off [LiveBattlerSnapshot.typeEncoding]:
     * - [LiveBattlerTypeEncoding.CFRU]: `SOURCE_APPROXIMATE` exact single-bit ordinary Rain
     *   (`0x0001`), Sand (`0x0008`, refused on Pokémon Odyssey where Sand is unmodelled), and
     *   Sun (`0x0020`); all other non-zero masks fail closed.
     * - [LiveBattlerTypeEncoding.VANILLA_GEN3]: pret `include/constants/battle.h` `B_WEATHER_*`
     *   exact single-bit ordinary Rain (`0x0001`), Sand (`0x0008`), and Sun (`0x0020`); Hail
     *   (`0x0080`), downpour/permanent (`0x0002`/`0x0004`/`0x0010`/`0x0040`), and multi-bit masks
     *   fail closed.
     * - [LiveBattlerTypeEncoding.EXPANSION_1BASED]: ROM-disassembly-proven `TryChangeWeather` /
     *   `sWeatherTable` exact single-bit ordinary Rain (`0x0001`), Sand (`0x0010`), and Sun
     *   (`0x0040`); Downpour (`0x0002`), Permanent (`0x0004`/`0x0020`/`0x0080`), Primal
     *   (`0x0008`/`0x0100`), Hail (`0x0200`/`0x0400`), Strong Winds (`0x0800`), Snow
     *   (`0x1000`/`0x2000`), Fog (`0x4000`/`0x8000`), and multi-bit masks fail closed.
     * - [LiveBattlerTypeEncoding.ROWE_0BASED]: ROM-disassembly-proven `TryChangeWeather` /
     *   `sWeatherTable` exact single-bit ordinary Rain (`0x0001`), Sand (`0x0008`), and Sun
     *   (`0x0020`); Downpour (`0x0002`), Permanent (`0x0004`/`0x0010`/`0x0040`), Hail
     *   (`0x0080`/`0x0100`), Primal (`0x0200`/`0x0400`), Strong Winds (`0x0800`), and multi-bit
     *   masks fail closed.
     * - [LiveBattlerTypeEncoding.UNKNOWN] / other: fails closed on any non-zero `battleWeather`.
     */
    fun resolveNonHns(
        profile: RomHackProfile,
        livePlayerBattler: LiveBattlerSnapshot,
        liveEnemyBattler: LiveBattlerSnapshot
    ): ResolvedLiveBattleField {
        if (!livePlayerBattler.fieldStateObserved ||
            !liveEnemyBattler.fieldStateObserved ||
            livePlayerBattler.battleWeather != liveEnemyBattler.battleWeather ||
            livePlayerBattler.fieldStatuses != liveEnemyBattler.fieldStatuses ||
            livePlayerBattler.typeEncoding != liveEnemyBattler.typeEncoding
        ) {
            return ResolvedLiveBattleField(
                fieldStateObserved = false,
                weatherStatus = LiveWeatherStatus.UNOBSERVED,
                weatherName = null,
                defenderSideStatus = LiveSideStatus.UNOBSERVED,
                defenderSide = null,
                hasUnmodelledFieldOrVolatile = false,
                refusalReasonSummary = "Live field state unavailable"
            )
        }

        val isOdyssey = profile.id.equals("pokemon_odyssey", ignoreCase = true)
        val isCfruSwitchInMask =
            livePlayerBattler.typeEncoding == LiveBattlerTypeEncoding.CFRU && !isOdyssey
        val allowedStatuses3Mask = if (isCfruSwitchInMask) 0x00080000 else 0
        val hasTerrainOrField =
            livePlayerBattler.fieldStatuses != 0 || liveEnemyBattler.fieldStatuses != 0
        val hasVolatile =
            (livePlayerBattler.statuses3 and allowedStatuses3Mask.inv()) != 0 ||
                (liveEnemyBattler.statuses3 and allowedStatuses3Mask.inv()) != 0 ||
                livePlayerBattler.statuses4 != 0 ||
                liveEnemyBattler.statuses4 != 0
        val hasExtraFlags =
            livePlayerBattler.extraBattleFlags != 0 || liveEnemyBattler.extraBattleFlags != 0
        val hasUnmodelledFieldOrVolatile = hasTerrainOrField || hasVolatile || hasExtraFlags

        val weatherBits = livePlayerBattler.battleWeather
        val (weatherStatus, weatherName) = when (livePlayerBattler.typeEncoding) {
            // CFRU (Unbound, Radical Red, Odyssey): SOURCE_APPROXIMATE single-bit ordinary weather
            // mapping (unobserved non-zero in 2-boot clear-weather baseline). Only exact ordinary
            // single-bit Rain (0x0001), Sand (0x0008, except Odyssey), and Sun (0x0020) are
            // accepted; downpour/permanent/primal/harsh/multi-bit masks fail closed.
            LiveBattlerTypeEncoding.CFRU -> when (weatherBits) {
                0 -> LiveWeatherStatus.CLEAR to null
                0x0001 -> LiveWeatherStatus.MODELLED to "Rain"
                0x0008 -> if (isOdyssey) {
                    LiveWeatherStatus.UNMODELLED to null
                } else {
                    LiveWeatherStatus.MODELLED to "Sand"
                }
                0x0020 -> LiveWeatherStatus.MODELLED to "Sun"
                else -> LiveWeatherStatus.UNMODELLED to null
            }
            // Expansion Trio (Imperium 1.3.1, Seaglass 3.0, Lazarus 2.0): ROM-disassembly-proven
            // TryChangeWeather / sWeatherTable exact single-bit ordinary Rain (0x0001), Sand
            // (0x0010), and Sun (0x0040). Downpour (0x0002), Permanent (0x0004/0x0020/0x0080),
            // Primal Rain/Sun (0x0008/0x0100), Hail (0x0200/0x0400), Strong Winds (0x0800),
            // Snow (0x1000/0x2000), Fog (0x4000/0x8000), and multi-bit masks fail closed.
            LiveBattlerTypeEncoding.EXPANSION_1BASED -> when (weatherBits) {
                0 -> LiveWeatherStatus.CLEAR to null
                0x0001 -> LiveWeatherStatus.MODELLED to "Rain"
                0x0010 -> LiveWeatherStatus.MODELLED to "Sand"
                0x0040 -> LiveWeatherStatus.MODELLED to "Sun"
                else -> LiveWeatherStatus.UNMODELLED to null
            }
            // R.O.W.E. v2.1.9.1: ROM-disassembly-proven TryChangeWeather (0x0804B318) /
            // sWeatherTable (0x0842C726) exact single-bit ordinary Rain (0x0001), Sand (0x0008),
            // and Sun (0x0020). Downpour (0x0002), Permanent (0x0004/0x0010/0x0040), Hail
            // (0x0080/0x0100), Primal Sun/Rain (0x0200/0x0400), Strong Winds (0x0800), and
            // multi-bit masks fail closed.
            LiveBattlerTypeEncoding.ROWE_0BASED -> when (weatherBits) {
                0 -> LiveWeatherStatus.CLEAR to null
                0x0001 -> LiveWeatherStatus.MODELLED to "Rain"
                0x0008 -> LiveWeatherStatus.MODELLED to "Sand"
                0x0020 -> LiveWeatherStatus.MODELLED to "Sun"
                else -> LiveWeatherStatus.UNMODELLED to null
            }
            // Vanilla Gen III (+ Emerald Kaizo / Emerald Legacy): pret B_WEATHER_* single-bit
            // ordinary Rain (0x0001), Sand (0x0008), and Sun (0x0020); Hail (0x0080), downpour/
            // permanent (0x0002/0x0004/0x0010/0x0040), and multi-bit masks fail closed.
            LiveBattlerTypeEncoding.VANILLA_GEN3 -> when (weatherBits) {
                0 -> LiveWeatherStatus.CLEAR to null
                0x0001 -> LiveWeatherStatus.MODELLED to "Rain"
                0x0008 -> LiveWeatherStatus.MODELLED to "Sand"
                0x0020 -> LiveWeatherStatus.MODELLED to "Sun"
                else -> LiveWeatherStatus.UNMODELLED to null
            }
            else -> if (weatherBits == 0) {
                LiveWeatherStatus.CLEAR to null
            } else {
                LiveWeatherStatus.UNMODELLED to null
            }
        }

        val defSideBits = liveEnemyBattler.sideStatus
        val (defenderSideStatus, defenderSide) = when {
            (defSideBits and 0x3.inv()) != 0 -> LiveSideStatus.UNMODELLED to null
            (defSideBits and 0x3) != 0 -> LiveSideStatus.MODELLED to SideConditions(
                isReflect = (defSideBits and 0x1) != 0,
                isLightScreen = (defSideBits and 0x2) != 0
            )
            else -> LiveSideStatus.NONE to null
        }

        val reasons = buildList {
            if (weatherStatus == LiveWeatherStatus.UNMODELLED) add("Unmodelled weather")
            if (defenderSideStatus == LiveSideStatus.UNMODELLED) add("Unmodelled defender side status")
            if (hasTerrainOrField) add("Terrain/field active")
            if (hasVolatile) add("Active volatile")
            if (hasExtraFlags) add("Active gimmick/battle rule")
        }

        return ResolvedLiveBattleField(
            fieldStateObserved = true,
            weatherStatus = weatherStatus,
            weatherName = weatherName,
            defenderSideStatus = defenderSideStatus,
            defenderSide = defenderSide,
            hasUnmodelledFieldOrVolatile = hasUnmodelledFieldOrVolatile,
            refusalReasonSummary = reasons.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        )
    }

    /**
     * Decodes observed H&S 2.0.5 weather and defender side statuses from runtime observations
     * for UI display parity with `CalcRequestBoundary.reconcileLiveFieldConditions`.
     */
    fun resolveHns(
        playerBattlerState: BattlerRuntimeObservation?,
        enemyBattlerState: BattlerRuntimeObservation?
    ): ResolvedLiveBattleField {
        val player = playerBattlerState?.state
        val enemy = enemyBattlerState?.state
        if (player == null || enemy == null ||
            player.status != HnsBattlerRuntimeStatus.OBSERVED ||
            enemy.status != HnsBattlerRuntimeStatus.OBSERVED ||
            !player.weatherReadable ||
            !enemy.weatherReadable ||
            player.battleWeather != enemy.battleWeather ||
            !enemy.sideStatusesReadable
        ) {
            return ResolvedLiveBattleField(
                fieldStateObserved = false,
                weatherStatus = LiveWeatherStatus.UNOBSERVED,
                weatherName = null,
                defenderSideStatus = LiveSideStatus.UNOBSERVED,
                defenderSide = null,
                hasUnmodelledFieldOrVolatile = false,
                refusalReasonSummary = "Live field state unavailable"
            )
        }

        val ids = HnsBattlerRuntimeStateIds
        val weatherBits = player.battleWeather
        val (weatherStatus, weatherName) = when (weatherBits) {
            0 -> LiveWeatherStatus.CLEAR to null
            ids.B_WEATHER_RAIN_NORMAL -> LiveWeatherStatus.MODELLED to "Rain"
            ids.B_WEATHER_SUN_NORMAL -> LiveWeatherStatus.MODELLED to "Sun"
            else -> LiveWeatherStatus.UNMODELLED to null
        }

        val defSideBits = enemy.sideStatuses
        val (defenderSideStatus, defenderSide) = when {
            (defSideBits and ids.SIDE_STATUS_MODELLED.inv()) != 0 -> LiveSideStatus.UNMODELLED to null
            (defSideBits and ids.SIDE_STATUS_MODELLED) != 0 -> LiveSideStatus.MODELLED to SideConditions(
                isReflect = (defSideBits and ids.SIDE_STATUS_REFLECT) != 0,
                isLightScreen = (defSideBits and ids.SIDE_STATUS_LIGHTSCREEN) != 0
            )
            else -> LiveSideStatus.NONE to null
        }

        val reasons = buildList {
            if (weatherStatus == LiveWeatherStatus.UNMODELLED) add("Unmodelled weather")
            if (defenderSideStatus == LiveSideStatus.UNMODELLED) add("Unmodelled defender side status")
        }

        return ResolvedLiveBattleField(
            fieldStateObserved = true,
            weatherStatus = weatherStatus,
            weatherName = weatherName,
            defenderSideStatus = defenderSideStatus,
            defenderSide = defenderSide,
            hasUnmodelledFieldOrVolatile = false,
            refusalReasonSummary = reasons.takeIf { it.isNotEmpty() }?.joinToString(" · ")
        )
    }

    /**
     * Resolves the Calc tab Field Conditions UI state.
     *
     * Locks and auto-syncs Weather & Defender Screens only when [inBattle] is active, no PC Box
     * hypothetical is selected, the user's selected party slot matches the active observed player
     * battler (so bench Pokémon immediately restore manual toggles), and both battlers have
     * observed field state.
     */
    fun resolveUiState(
        profile: RomHackProfile,
        inBattle: Boolean,
        isExactHns: Boolean,
        isPcBoxHypothetical: Boolean,
        selectedPartySlot: Int,
        manualWeather: String?,
        manualHasScreens: Boolean,
        playerBattlerState: BattlerRuntimeObservation? = null,
        enemyBattlerState: BattlerRuntimeObservation? = null,
        livePlayerBattler: LiveBattlerSnapshot? = null,
        liveEnemyBattler: LiveBattlerSnapshot? = null
    ): CalcLiveFieldUiState {
        fun manualState(): CalcLiveFieldUiState = CalcLiveFieldUiState(
            isLiveControlled = false,
            displayWeather = manualWeather,
            displayReflect = manualHasScreens,
            displayLightScreen = manualHasScreens,
            statusNote = MANUAL_FIELD_NOTE,
            screensCheckboxLabel = MANUAL_SCREENS_LABEL,
            isWarning = false
        )

        if (!inBattle || isPcBoxHypothetical) {
            return manualState()
        }

        val resolved: ResolvedLiveBattleField = if (isExactHns) {
            val pState = playerBattlerState?.state
            val eState = enemyBattlerState?.state
            val activeHnsMatch = pState != null && eState != null &&
                pState.status == HnsBattlerRuntimeStatus.OBSERVED &&
                eState.status == HnsBattlerRuntimeStatus.OBSERVED &&
                pState.partySlot == selectedPartySlot &&
                pState.weatherReadable && eState.weatherReadable &&
                eState.sideStatusesReadable
            if (!activeHnsMatch) return manualState()
            resolveHns(playerBattlerState, enemyBattlerState)
        } else {
            val activeNonHnsMatch = profile.battleStateReadVerified &&
                livePlayerBattler != null && liveEnemyBattler != null &&
                livePlayerBattler.status == LiveBattlerStatus.OBSERVED &&
                liveEnemyBattler.status == LiveBattlerStatus.OBSERVED &&
                livePlayerBattler.battlersCount == 2 &&
                liveEnemyBattler.battlersCount == 2 &&
                livePlayerBattler.fieldStateObserved &&
                liveEnemyBattler.fieldStateObserved &&
                livePlayerBattler.partySlot == selectedPartySlot
            if (!activeNonHnsMatch) return manualState()
            resolveNonHns(profile, livePlayerBattler!!, liveEnemyBattler!!)
        }

        if (!resolved.fieldStateObserved) {
            return CalcLiveFieldUiState(
                isLiveControlled = true,
                displayWeather = null,
                displayReflect = false,
                displayLightScreen = false,
                statusNote = "Live (auto): ${resolved.refusalReasonSummary ?: "Field state unavailable"}",
                screensCheckboxLabel = "Live (auto): Unavailable",
                isWarning = true
            )
        }

        val weatherLabel = when (resolved.weatherStatus) {
            LiveWeatherStatus.CLEAR -> "Clear"
            LiveWeatherStatus.MODELLED -> resolved.weatherName ?: "Clear"
            LiveWeatherStatus.UNMODELLED -> "Unmodelled weather"
            LiveWeatherStatus.UNOBSERVED -> "Unavailable"
        }

        val isReflect = resolved.defenderSide?.isReflect == true
        val isLightScreen = resolved.defenderSide?.isLightScreen == true
        val screensLabel = when (resolved.defenderSideStatus) {
            LiveSideStatus.NONE -> "No Screens"
            LiveSideStatus.MODELLED -> when {
                isReflect && isLightScreen -> "Reflect + Light Screen"
                isReflect -> "Reflect"
                isLightScreen -> "Light Screen"
                else -> "No Screens"
            }
            LiveSideStatus.UNMODELLED -> "Unmodelled side status"
            LiveSideStatus.UNOBSERVED -> "Unavailable"
        }

        val extraReasons = buildList {
            if (resolved.hasUnmodelledFieldOrVolatile) {
                resolved.refusalReasonSummary?.split(" · ")
                    ?.filterNot { it == "Unmodelled weather" || it == "Unmodelled defender side status" }
                    ?.let(::addAll)
            }
        }
        val statusNote = if (extraReasons.isNotEmpty()) {
            "Live (auto): $weatherLabel · $screensLabel · ${extraReasons.joinToString(" · ")}"
        } else {
            "Live (auto): $weatherLabel · $screensLabel"
        }

        return CalcLiveFieldUiState(
            isLiveControlled = true,
            displayWeather = resolved.weatherName,
            displayReflect = isReflect,
            displayLightScreen = isLightScreen,
            statusNote = statusNote,
            screensCheckboxLabel = "Live (auto): $screensLabel",
            isWarning = resolved.hasBlocker
        )
    }

    /**
     * Formats a concise suffix of the actually authorized weather & defender screens for the
     * damage result card so the displayed text always matches the calculated request.
     */
    fun formatAuthorizedFieldSuffix(field: CalcFieldInput): String {
        val parts = buildList {
            if (field.weather != null) add(" [Weather: ${field.weather}]")
            val side = field.defenderSide
            when {
                side?.isReflect == true && side.isLightScreen -> add(" [Reflect + Light Screen]")
                side?.isReflect == true -> add(" [Reflect]")
                side?.isLightScreen == true -> add(" [Light Screen]")
            }
        }
        return parts.joinToString("")
    }
}
