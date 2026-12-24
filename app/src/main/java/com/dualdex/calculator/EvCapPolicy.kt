package com.dualdex.calculator

import com.dualdex.pokemon.nextwave.NextWaveHackCatalog
import com.dualdex.romhack.RomHackProfile

/**
 * Enforces a hack's EV rule on every calculation, whatever the caller supplied.
 *
 * Callers fill in conventional 252-EV benchmark spreads, which would overstate every number in a
 * hack that removed EVs. [CalcCapabilityPolicy.evaluate] applies this before anything else reads the
 * request, so no path can reach the engine with EVs the hack does not have.
 */
internal object EvCapPolicy {

    fun enforce(profile: RomHackProfile, request: DamageCalculationRequest): DamageCalculationRequest {
        val cap = NextWaveHackCatalog.forProfile(profile)?.evCap ?: return request
        val attacker = clamp(request.attacker, cap)
        val defender = clamp(request.defender, cap)
        val changed = listOf(request.attacker to attacker, request.defender to defender)
            .any { (before, after) -> before.evs != null && before.evs != after.evs }
        return request.copy(
            attacker = attacker,
            defender = defender,
            preparationLimitations = if (changed) {
                request.preparationLimitations + CalcLimitation.EV_CAP_ENFORCED
            } else {
                request.preparationLimitations
            }
        )
    }

    /** Absent EVs become an explicit zero spread, so an engine default can never stand in for them. */
    private fun clamp(input: CalcPokemonInput, cap: Int): CalcPokemonInput {
        val evs = input.evs ?: StatBlock()
        return input.copy(
            evs = StatBlock(
                hp = evs.hp.coerceIn(0, cap),
                atk = evs.atk.coerceIn(0, cap),
                def = evs.def.coerceIn(0, cap),
                spa = evs.spa.coerceIn(0, cap),
                spd = evs.spd.coerceIn(0, cap),
                spe = evs.spe.coerceIn(0, cap)
            )
        )
    }
}
