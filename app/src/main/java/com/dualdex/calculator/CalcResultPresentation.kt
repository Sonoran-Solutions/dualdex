package com.dualdex.calculator

/**
 * The exact wording the Calc screen shows for a calculation's trust state.
 *
 * Kept out of the Android view so the production labels are unit-testable and cannot drift between
 * the trust policy and the screen: the screen renders [CalcResultPresentation.headline], and the
 * policy decides whether [CalcResultPresentation.isVerified] is true.
 *
 * [CalcResultPresentation.resultText] is the whole text of a successful result.
 *
 * [CalcResultPresentation.headline] is never empty, so a result can not be presented on the screen
 * without stating what it is worth.
 */
data class CalcResultPresentation(
    val headline: String,
    val isVerified: Boolean,
    val support: CalcSupport
) {
    /**
     * Everything the Calc screen shows for a successful [response].
     *
     * The engine's description and KO estimate both rest on its assumed multi-hit total, so a per-hit-only
     * response shows neither, nor a range or rolls: only that the total is not modelled.
     */
    fun resultText(response: DamageCalculationResponse, isCrit: Boolean = false, fieldSuffix: String = ""): String {
        val perHitOnly = response.isPerHitOnly
        val repeated = response.repeatedStrike
        return buildString {
            append("$headline\n\n")
            response.damageScope?.let { append("$it\n") }
            append(if (perHitOnly) "Multi-hit total damage is not modelled for ${response.moveName}" else response.desc)
            if (isCrit) append(" [Critical Hit!]")
            append("$fieldSuffix\n\n")
            if (repeated != null) {
                append("${repeated.presentation}\n${repeated.assumptions.joinToString("; ")}\n")
            } else {
                val hasRange = response.range.isNotEmpty() && !perHitOnly
                append("Damage Range: ${if (hasRange) "${response.minDamage} - ${response.maxDamage} HP" else "N/A"}\n")
            }
            append("Move: ${response.moveName} (${response.moveType} ${response.moveCategory}, ${response.movePower} Power)\n")
            append(defenderMaxHpLine(response))
            if (!perHitOnly) {
                if (response.koChanceText.isNotBlank()) append("\nKO Chance: ${response.koChanceText}")
                append("\n\n${rollsLine(response)}")
            }
        }
    }

    companion object {
        const val DAMAGING_TURN_PREVIEW_SCOPE: String =
            "Damaging-turn preview. Assumes current conditions when the strike occurs."

        /**
         * The critical-hit label for the strike that was calculated. [request] must be the authorised
         * one: the boundary forces or blocks some crits, so the user's checkbox can disagree with it.
         */
        fun criticalHitSuffix(request: DamageCalculationRequest): String =
            if (request.move.isCrit) " [Critical Hit!]" else ""

        private const val LISTED_ROLLS = 16

        /**
         * The roll list with its real count. Up to 16 rolls are listed in full; a longer list
         * (Psywave's 101) shows its interval and evenly spaced samples. It says nothing about how likely
         * a value is: several rolls can give the same damage. A list of zeroes is shown as one zero.
         */
        fun rollSummary(response: DamageCalculationResponse): String {
            val rolls = response.repeatedStrike?.firstStrikeRolls ?: response.exactRolls.ifEmpty { response.range }
            val label = "${if (response.repeatedStrike != null) "First-strike rolls" else "Damage Rolls"} (${rolls.size})"
            if (rolls.isNotEmpty() && rolls.all { it == 0 })
                return "$label: 0" + if (response.effectiveness == 0.0) " (immune)" else ""
            if (rolls.size <= LISTED_ROLLS) return "$label: [${rolls.joinToString(", ")}]"
            val step = (rolls.size - 1) / 10
            val samples = (rolls.indices step step).joinToString(", ") { rolls[it].toString() }
            return "$label: ${rolls.first()}–${rolls.last()} (every ${step}th: $samples)"
        }

        /** The target's maximum HP, or that it is unknown; the engine reports none it would have to invent. */
        fun defenderMaxHpLine(response: DamageCalculationResponse): String =
            "Defender Max HP: " + if (response.defenderMaxHP > 0) "${response.defenderMaxHP} HP" else "not read"

        /** Prefix used for a calculation whose inputs and rules are both fully covered. */
        const val VERIFIED_PREFIX = "✅ Verified"

        /** Prefix used for a calculation that must be read as an approximation. */
        const val ESTIMATED_PREFIX = "⚠️ Approximate"

        /** Prefix used when no number may be shown at all. */
        const val UNSUPPORTED_PREFIX = "⛔ Unsupported"

        /**
         * The scope a verified result is limited to, shown with every verified headline.
         *
         * The request shape cannot express the generation III badge boost, so a badged player's real
         * damage is about 10% higher than a verified number shows. Documenting that only in a design
         * note did not enforce it, and the code cannot establish the running game's badge state, so
         * the limit travels with the claim itself.
         */
        const val BADGE_BOOST_NOTE: String = "unbadged; badge boost is not applied"

        /**
         * Appended when a participant's values were asserted rather than observed - a hypothetical
         * setup, or a benchmark the screen filled in.
         *
         * `MANUAL` means the user is asserting the values; it is not proof that every omitted field
         * was explicitly supplied. A verified hypothetical must not read as a verified observation
         * of the battle in front of the player, so the two say different things.
         */
        const val ASSUMED_INPUTS_NOTE: String = "assumed inputs, not read from the game"

        /** The Calc screen's roll list, labelled with the number of rolls it really holds. */
        fun rollsLine(response: DamageCalculationResponse): String {
            return when {
                response.repeatedStrike != null || response.exactRolls.isNotEmpty() -> rollSummary(response)
                response.range.isNotEmpty() -> "Damage Rolls: only the total is known, ${response.range.first()} to ${response.range.last()}"
                else -> "Damage Rolls: N/A"
            }
        }

        /**
         * The headline for a verdict, including the build's identity and scope when verified and the
         * full reason list when it is not.
         *
         * [request] is optional so the verdict alone can still be rendered; supply it to disclose
         * that the values were asserted rather than read.
         */
        fun forVerdict(
            verdict: CalcCapabilityVerdict,
            request: DamageCalculationRequest? = null
        ): CalcResultPresentation {
            val assumed = request?.hasAssumedInputs() == true
            return when (verdict.support) {
                CalcSupport.VERIFIED -> CalcResultPresentation(
                    headline = buildString {
                        append("$VERIFIED_PREFIX (${verdict.capability.label}; $BADGE_BOOST_NOTE")
                        if (assumed) append("; $ASSUMED_INPUTS_NOTE")
                        append(")")
                    },
                    isVerified = !assumed,
                    support = verdict.support
                )
                CalcSupport.ESTIMATED -> CalcResultPresentation(
                    headline = if (verdict.isCaveatedEstimate) {
                        "$ESTIMATED_PREFIX — estimate ignores:\n" +
                            verdict.ignoredMechanics.joinToString("\n") { it.presentationLine }
                    } else {
                        "$ESTIMATED_PREFIX — ${verdict.supportDetail}"
                    },
                    isVerified = false,
                    support = verdict.support
                )
                CalcSupport.UNSUPPORTED -> CalcResultPresentation(
                    headline = "$UNSUPPORTED_PREFIX: no result — ${verdict.supportDetail}",
                    isVerified = false,
                    support = verdict.support
                )
            }
        }
    }
}

/**
 * True when any participant's values were asserted rather than read from the running game.
 *
 * This is the "hypothetical" signal. It is deliberately separate from whether the calculation is
 * *supported*: a manual matchup may be fully supported and still not be an observation of the battle
 * in front of the player.
 */
fun DamageCalculationRequest.hasAssumedInputs(): Boolean =
    attacker.origin == CalcInputOrigin.MANUAL || defender.origin == CalcInputOrigin.MANUAL
