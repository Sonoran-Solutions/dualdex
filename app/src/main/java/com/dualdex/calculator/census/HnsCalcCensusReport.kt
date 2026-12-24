package com.dualdex.calculator.census

/**
 * Minimal deterministic JSON writer.
 *
 * `org.json.JSONObject` is backed by an unordered map, so it cannot produce the canonical,
 * byte-stable output the census' `--check` mode compares. This writer emits object members in
 * insertion order with a fixed two-space indent, which is the whole requirement.
 */
internal sealed class JsonValue {
    data class Str(val value: String) : JsonValue()
    data class Num(val value: Long) : JsonValue()
    data class Bool(val value: Boolean) : JsonValue()
    data class Arr(val items: List<JsonValue>) : JsonValue()
    data class Obj(val members: List<Pair<String, JsonValue>>) : JsonValue()
    object Null : JsonValue()

    fun render(): String {
        val out = StringBuilder()
        write(out, 0)
        return out.toString()
    }

    private fun write(out: StringBuilder, indent: Int) {
        when (this) {
            is Str -> out.append(quote(value))
            is Num -> out.append(value)
            is Bool -> out.append(if (value) "true" else "false")
            Null -> out.append("null")
            is Arr -> {
                if (items.isEmpty()) {
                    out.append("[]")
                    return
                }
                out.append("[\n")
                items.forEachIndexed { index, item ->
                    pad(out, indent + 1)
                    item.write(out, indent + 1)
                    if (index != items.size - 1) out.append(',')
                    out.append('\n')
                }
                pad(out, indent)
                out.append(']')
            }
            is Obj -> {
                if (members.isEmpty()) {
                    out.append("{}")
                    return
                }
                out.append("{\n")
                members.forEachIndexed { index, (name, value) ->
                    pad(out, indent + 1)
                    out.append(quote(name)).append(": ")
                    value.write(out, indent + 1)
                    if (index != members.size - 1) out.append(',')
                    out.append('\n')
                }
                pad(out, indent)
                out.append('}')
            }
        }
    }

    private fun pad(out: StringBuilder, indent: Int) {
        repeat(indent) { out.append("  ") }
    }

    private fun quote(raw: String): String {
        val out = StringBuilder("\"")
        for (c in raw) {
            when (c) {
                '"' -> out.append("\\\"")
                '\\' -> out.append("\\\\")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\t' -> out.append("\\t")
                else -> if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
            }
        }
        return out.append('"').toString()
    }

    companion object {
        fun str(value: String?): JsonValue = if (value == null) Null else Str(value)
        fun num(value: Int): JsonValue = Num(value.toLong())
        fun num(value: Long): JsonValue = Num(value)
        fun bool(value: Boolean): JsonValue = Bool(value)
        fun arr(items: List<JsonValue>): JsonValue = Arr(items)
        fun strArr(items: List<String>): JsonValue = Arr(items.map { Str(it) })
        fun obj(vararg members: Pair<String, JsonValue>): JsonValue = Obj(members.toList())
        fun obj(members: List<Pair<String, JsonValue>>): JsonValue = Obj(members)
    }
}

/**
 * Turns one census run into the committed artifacts.
 *
 * Two outputs, both canonical:
 *  - `census.json`  - the full machine-readable record, deterministically ordered, including
 *                     every request the census evaluated.
 *  - `docs/HNS_CALC_CENSUS.md` - a readable summary that states the denominators, the
 *                     methodology and the ranked blockers rather than dumping rows.
 *
 * Neither output contains a generation timestamp or an absolute path, so a regeneration on a
 * different machine produces identical bytes or fails `--check`.
 */
object HnsCalcCensusReport {

    const val JSON_FILE_NAME: String = "census.json"
    const val DOC_FILE_NAME: String = "HNS_CALC_CENSUS.md"

    // ------------------------------------------------------------------------------ helpers

    private fun <T> counted(
        items: Iterable<T>,
        requestsOf: (T) -> Int,
        battlesOf: (T) -> Int
    ): List<Pair<T, Pair<Int, Int>>> =
        items.groupBy { it }
            .map { (key, group) ->
                key to (group.sumOf { requestsOf(it) } to group.sumOf { battlesOf(it) })
            }

    private data class BlockerRank(
        val key: String,
        val kind: String,
        val side: String?,
        val identity: String?,
        val requests: Int,
        val battles: Int
    )

    private fun blockerRanks(run: HnsCalcCensusEngine.CensusRun): List<BlockerRank> {
        data class Occurrence(val blocker: HnsCensusBlocker, val requestKey: String, val trainerKey: String)

        val occurrences = mutableListOf<Occurrence>()
        for (record in run.requests) {
            for (blocker in record.outcome.blockers) {
                occurrences += Occurrence(blocker, record.key, record.trainerKey)
            }
        }
        return occurrences
            .groupBy { Triple(it.blocker.kind, it.blocker.side, it.blocker.identity) }
            .map { (key, group) ->
                BlockerRank(
                    key = key.third ?: key.first,
                    kind = key.first,
                    side = key.second,
                    identity = key.third,
                    requests = group.map { it.requestKey }.distinct().size,
                    // A battle counts once per blocker, however many of its requests hit it.
                    battles = group.map { it.trainerKey }.distinct().size
                )
            }
            .sortedWith(
                compareByDescending<BlockerRank> { it.battles }
                    .thenByDescending { it.requests }
                    .thenBy { it.kind }
                    .thenBy { it.side ?: "" }
                    .thenBy { it.identity ?: "" }
            )
    }

    private fun ignoredMechanicRanks(run: HnsCalcCensusEngine.CensusRun): List<BlockerRank> {
        data class Occurrence(val mechanic: HnsCensusBlocker, val requestKey: String, val trainerKey: String)

        val occurrences = run.requests.flatMap { record ->
            if (record.outcome.tier != HnsCensusResultTier.CAVEATED_ESTIMATE) {
                emptyList()
            } else {
                record.outcome.ignoredMechanics.map { Occurrence(it, record.key, record.trainerKey) }
            }
        }
        return occurrences
            .groupBy { Triple(it.mechanic.kind, it.mechanic.side, it.mechanic.identity) }
            .map { (key, group) ->
                BlockerRank(
                    key = key.third ?: key.first,
                    kind = key.first,
                    side = key.second,
                    identity = key.third,
                    requests = group.map { it.requestKey }.distinct().size,
                    battles = group.map { it.trainerKey }.distinct().size
                )
            }
            .sortedWith(
                compareByDescending<BlockerRank> { it.battles }
                    .thenByDescending { it.requests }
                    .thenBy { it.kind }
                    .thenBy { it.side ?: "" }
                    .thenBy { it.identity ?: "" }
            )
    }

    private data class MoveRank(val key: String, val kind: String, val requests: Int, val battles: Int)

    private fun limitationRanks(run: HnsCalcCensusEngine.CensusRun): List<MoveRank> {
        data class Occurrence(val limitation: String, val requestKey: String, val trainerKey: String)

        val occurrences = mutableListOf<Occurrence>()
        for (record in run.requests) {
            // A soft limitation blocks only when this request lacks complete evidence. Keep the
            // census aligned with the production verdict's request-level classification instead
            // of the enum's hard-refusal disposition.
            for (blocker in record.outcome.blockers) {
                occurrences += Occurrence(blocker.limitation.name, record.key, record.trainerKey)
            }
        }
        return occurrences
            .groupBy { it.limitation }
            .map { (name, group) ->
                MoveRank(
                    key = name,
                    kind = name,
                    requests = group.map { it.requestKey }.distinct().size,
                    battles = group.map { it.trainerKey }.distinct().size
                )
            }
            .sortedWith(compareByDescending<MoveRank> { it.battles }.thenByDescending { it.requests }.thenBy { it.key })
    }

    private data class ItemRank(
        val item: String,
        val side: String,
        val requests: Int,
        val battles: Int
    )

    private fun itemRanks(run: HnsCalcCensusEngine.CensusRun): List<ItemRank> {
        data class Occurrence(val item: String, val side: String, val requestKey: String, val trainerKey: String)

        val occurrences = mutableListOf<Occurrence>()
        for (record in run.requests) {
            for (blocker in record.outcome.blockers) {
                if (blocker.limitation != com.dualdex.calculator.CalcLimitation.HNS_ITEM_EFFECT_NOT_MODELLED) {
                    continue
                }
                val item = blocker.identity ?: continue
                val side = blocker.side ?: continue
                occurrences += Occurrence(item, side, record.key, record.trainerKey)
            }
        }
        return occurrences
            .groupBy { it.item to it.side }
            .map { (key, group) ->
                ItemRank(
                    item = key.first,
                    side = key.second,
                    requests = group.map { it.requestKey }.distinct().size,
                    battles = group.map { it.trainerKey }.distinct().size
                )
            }
            .sortedWith(
                compareByDescending<ItemRank> { it.battles }
                    .thenByDescending { it.requests }
                    .thenBy { it.item }
                    .thenBy { it.side }
            )
    }

    private data class AbilityRank(
        val abilityId: Int,
        val abilityName: String,
        val side: String,
        val category: String,
        val refusedRequests: Int,
        val refusedBattles: Int,
        val caveatedRequests: Int,
        val caveatedBattles: Int,
        val clearRequests: Int,
        val clearBattles: Int,
        val relevance: String,
        val rule: String?,
        val clearedRequests: Int
    )

    /** One ability's coverage of the reviewed contextual clearance rules. */
    private data class ClearedAbility(
        val abilityId: Int,
        val abilityName: String,
        val clearedContexts: Int,
        val refusedContexts: Int,
        val caveatedContexts: Int,
        val rule: String?
    )

    /**
     * The Random Abilities ranking.
     *
     * Refusal and caveat counts come from the tested ability's matching production blocker or
     * ignored-mechanic entry. Trials where neither entry names it are clear. Relevance remains a
     * separate policy audit value, not a proxy for the request outcome.
     */
    private fun abilityRanks(run: HnsCalcCensusEngine.CensusRun): List<AbilityRank> =
        run.abilityTrials
            .map { trial ->
                AbilityRank(
                    abilityId = trial.abilityId,
                    abilityName = trial.abilityName,
                    side = trial.side,
                    category = trial.category,
                    refusedRequests = trial.refusedRequests,
                    refusedBattles = trial.refusedBattles,
                    caveatedRequests = trial.caveatedRequests,
                    caveatedBattles = trial.caveatedBattles,
                    clearRequests = trial.clearRequests,
                    clearBattles = trial.clearBattles,
                    relevance = trial.abilityRelevance,
                    rule = trial.abilityRule,
                    clearedRequests = trial.clearedRequests
                )
            }
            .sortedWith(
                compareByDescending<AbilityRank> { it.refusedBattles }
                    .thenByDescending { it.refusedRequests }
                    .thenByDescending { it.caveatedBattles }
                    .thenByDescending { it.caveatedRequests }
                    .thenBy { it.abilityId }
                    .thenBy { it.side }
                    .thenBy { it.category }
            )

    /**
     * The abilities the shipped contextual policy explicitly proves irrelevant in some context.
     */
    private fun clearedAbilityRanks(run: HnsCalcCensusEngine.CensusRun): List<ClearedAbility> =
        run.abilityTrials
            .groupBy { it.abilityId to it.abilityName }
            .filterValues { rows ->
                rows.any { row ->
                    row.clearedRequests > 0 && row.rules.any { rule -> rule != "unreviewed_context" }
                }
            }
            .map { (key, rows) ->
                ClearedAbility(
                    abilityId = key.first,
                    abilityName = key.second,
                    clearedContexts = rows.count { it.clearedRequests > 0 },
                    refusedContexts = rows.count { it.refusedRequests > 0 },
                    caveatedContexts = rows.count { it.caveatedRequests > 0 },
                    rule = rows.mapNotNull { row ->
                        row.rules.firstOrNull { it != "unreviewed_context" }
                    }.distinct().sorted().joinToString(", ").ifEmpty { null }
                )
            }
            .sortedWith(
                compareByDescending<ClearedAbility> { it.clearedContexts }
                    .thenBy { it.refusedContexts }
                    .thenBy { it.abilityId }
            )

    /** Distinct ability identities (not side/category rows) named in at least one refusal. */
    private fun refusingAbilityIdentities(run: HnsCalcCensusEngine.CensusRun): Int =
        run.abilityTrials.filter { it.refusedByAbility }.map { it.abilityId }.distinct().size

    /** Distinct ability identities named in at least one caveated estimate. */
    private fun caveatedAbilityIdentities(run: HnsCalcCensusEngine.CensusRun): Int =
        run.abilityTrials.filter { it.caveatedByAbility }.map { it.abilityId }.distinct().size

    /** Distinct ability identities whose eligible trials were all clear. */
    private fun clearOnlyAbilityIdentities(run: HnsCalcCensusEngine.CensusRun): Int =
        run.abilityTrials.groupBy { it.abilityId }.count { (_, trials) ->
            trials.all { it.refusedRequests == 0 && it.caveatedRequests == 0 }
        }

    // ---------------------------------------------------------------------------- JSON

    fun toJson(run: HnsCalcCensusEngine.CensusRun): String {
        val denominator = HnsCalcCensusMetrics.requestsByDirection(run)
        val lead = HnsCalcCensusMetrics.leadMatchup(run)
        val tierCounts = HnsCalcCensusMetrics.tierCounts(run)

        val members = mutableListOf<Pair<String, JsonValue>>()
        members += "schemaVersion" to JsonValue.num(HnsCalcCensusEngine.SCHEMA_VERSION)
        members += "pinned" to JsonValue.obj(
            "commit" to JsonValue.str(HnsCalcCensusBaseline.PINNED_COMMIT),
            "tag" to JsonValue.str(HnsCalcCensusBaseline.PINNED_TAG),
            "source" to JsonValue.str(HnsCalcCensusEngine.TRAINER_SOURCE),
            "dataPack" to JsonValue.str(HnsCalcCensusBaseline.DATA_PACK_ID),
            "engine" to JsonValue.str(HnsCalcCensusBaseline.UPSTREAM_ENGINE),
            "profileId" to JsonValue.str(HnsCalcCensusBaseline.PROFILE_ID),
            "trustSha256" to JsonValue.str(HnsCalcCensusBaseline.CENSUS_IDENTITY_SHA256)
        )
        members += "methodology" to JsonValue.obj(
            "policyEntryPoint" to JsonValue.str(HnsCalcCensusEngine.POLICY_ENTRY_POINT),
            "damageEngineInvoked" to JsonValue.bool(false),
            "tierSemantics" to JsonValue.obj(
                "FULLY_MODELLED" to JsonValue.str(
                    "a number is displayed and no mechanic that could change it is ignored"
                ),
                "CAVEATED_ESTIMATE" to JsonValue.str(
                    "a number is displayed while named mechanics are intentionally ignored " +
                        "according to the production verdict's ignoredMechanics"
                ),
                "REFUSED" to JsonValue.str(
                    "no number is displayed; ignoredMechanics may still identify complete soft " +
                        "causes alongside an independent blocker"
                )
            )
        )
        members += "eligibility" to JsonValue.obj(
            "eligible" to JsonValue.str(
                "a pinned move with base power > 0: it deals damage, so production has a real " +
                    "verdict for it, including HNS_MOVE_MECHANICS_NOT_MODELLED"
            ),
            "excluded" to JsonValue.str(
                "a pinned move with base power 0 (a status move): there is no damage number to " +
                    "display or refuse for it"
            )
        )
        members += "baseline" to JsonValue.obj(
            "gameType" to JsonValue.str(
                "per trainer 'Double Battle' setting (No -> Singles/gBattlersCount 2, " +
                    "Yes -> Doubles/4)"
            ),
            "challengeSettings" to JsonValue.str("observed; optionStyle=PER_MOVE_SPLIT; Random Types/Type Effectiveness/Abilities/Moves OFF; no base-stat equalizer; no level/IV/EV scaling"),
            "fieldStatuses" to JsonValue.num(0),
            "weather" to JsonValue.str("clear"),
            "defenderSide" to JsonValue.str("no Reflect, no Light Screen"),
            "volatiles" to JsonValue.str("observed neutral on both battlers"),
            "doublesOperands" to JsonValue.str("version 1 complete indexed packet; present neutral Insomnia partners, no items/Helping Hand/Pledge/Ruin/redirection/suppression; host-only stated context"),
            "statStages" to JsonValue.str("all zero"),
            "badges" to JsonValue.str("attacker observed unboosted (badges are player-side only)"),
            "hp" to JsonValue.str("full HP on both battlers, status1 = 0"),
            "gimmick" to JsonValue.str("GIMMICK_NONE"),
            "contactReaction" to JsonValue.str("observed MOVE_NONE selection and PROTECT_NONE, plus the defender's own pinned party-record moves"),
            "ability" to JsonValue.str("the participant's own resolved effective ability"),
            "item" to JsonValue.str("the participant's own pinned held item")
        )
        members += "referenceTeams" to JsonValue.arr(
            run.referenceLeads.map { lead ->
                JsonValue.obj(
                    "id" to JsonValue.str(lead.teamId),
                    "species" to JsonValue.str(lead.species),
                    "level" to JsonValue.num(lead.level),
                    "ability" to JsonValue.str(lead.ability),
                    "abilityId" to JsonValue.num(lead.abilityId),
                    "item" to JsonValue.str(lead.item),
                    "itemId" to JsonValue.num(lead.itemId),
                    "types" to JsonValue.strArr(lead.types),
                    "moves" to JsonValue.strArr(lead.moves),
                    "notes" to JsonValue.strArr(lead.notes)
                )
            }
        )
        members += "counts" to JsonValue.obj(
            "trainerBattles" to JsonValue.num(run.trainers.size),
            "trainerBattlesSingles" to JsonValue.num(run.trainers.count { it.isSingles }),
            "trainerBattlesDoubles" to JsonValue.num(run.trainers.count { !it.isSingles }),
            "leadMatchupBattles" to JsonValue.num(lead.battlesIncluded),
            "trainerPokemon" to JsonValue.num(run.trainers.sumOf { it.party.size }),
            "eligibleRequests" to JsonValue.num(run.requests.size),
            "requestsReferenceToTrainer" to JsonValue.num(denominator.first),
            "requestsTrainerToReference" to JsonValue.num(denominator.second),
            "excludedMoves" to JsonValue.num(run.excludedMoves.size),
            "excludedMovesNonDamaging" to JsonValue.num(
                run.excludedMoves.count { it.reason == "NON_DAMAGING_MOVE" }
            ),
            // Moves whose damage shape is outside the ordinary subset are NOT excluded: they are
            // evaluated and refused by production, so they count in the denominator and in the
            // blocker ranking.
            "eligibleRequestsRefusedByMoveMechanics" to JsonValue.num(
                run.requests.count {
                    it.outcome.limitations.contains(
                        com.dualdex.calculator.CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED
                    )
                }
            ),
            "abilityDomainSize" to JsonValue.num(run.abilityDomain.size),
            "abilityOperandCohorts" to JsonValue.num(run.abilityCohorts.size),
            "abilityTrials" to JsonValue.num(run.abilityTrials.size),
            "abilityTrialExcludedAmbiguousAttackerSide" to
                JsonValue.num(run.abilityTrialExcludedAmbiguous.first),
            "abilityTrialExcludedAmbiguousDefenderSide" to
                JsonValue.num(run.abilityTrialExcludedAmbiguous.second)
        )
        members += "resultTiers" to JsonValue.obj(
            "FULLY_MODELLED" to JsonValue.num(tierCounts.getValue(HnsCensusResultTier.FULLY_MODELLED)),
            "CAVEATED_ESTIMATE" to JsonValue.num(tierCounts.getValue(HnsCensusResultTier.CAVEATED_ESTIMATE)),
            "REFUSED" to JsonValue.num(tierCounts.getValue(HnsCensusResultTier.REFUSED))
        )
        members += "leadMatchup" to JsonValue.obj(
            "definition" to JsonValue.str(
                "for every trainer battle, the trainer's pinned party slot 0 against each " +
                    "reference team lead, evaluated in both directions over that pair's eligible " +
                    "damaging moves; displayable only when every eligible request in the pair " +
                    "displays a number"
            ),
            "battlesTotal" to JsonValue.num(run.trainers.size),
            "battlesIncluded" to JsonValue.num(lead.battlesIncluded),
            "battlesExcludedNoEligibleMove" to JsonValue.num(lead.battlesExcludedNoEligibleMove),
            "pairsTotal" to JsonValue.num(lead.pairsTotal),
            "pairsDisplayable" to JsonValue.num(lead.pairsDisplayable),
            "eligibleRequests" to JsonValue.num(lead.requestsTotal),
            "requestsDisplayable" to JsonValue.num(lead.requestsDisplayable),
            "singlesPairsTotal" to JsonValue.num(lead.singlesPairsTotal),
            "singlesPairsDisplayable" to JsonValue.num(lead.singlesPairsDisplayable),
            "doublesPairsTotal" to JsonValue.num(lead.doublesPairsTotal),
            "doublesPairsDisplayable" to JsonValue.num(lead.doublesPairsDisplayable)
        )
        members += "baselinePositiveControl" to JsonValue.obj(
            "attackerSpecies" to JsonValue.str(run.baselinePositiveControl.attackerSpecies),
            "defenderSpecies" to JsonValue.str(run.baselinePositiveControl.defenderSpecies),
            "move" to JsonValue.str(run.baselinePositiveControl.move),
            "displayTier" to JsonValue.str(run.baselinePositiveControl.displayTier),
            "limitations" to JsonValue.strArr(run.baselinePositiveControl.limitations)
        )
        members += "blockers" to JsonValue.arr(
            blockerRanks(run).map {
                JsonValue.obj(
                    "rankingKey" to JsonValue.str(it.key),
                    "limitation" to JsonValue.str(it.kind),
                    "side" to JsonValue.str(it.side),
                    "mechanic" to JsonValue.str(it.identity),
                    "requests" to JsonValue.num(it.requests),
                    "battles" to JsonValue.num(it.battles)
                )
            }
        )
        members += "limitations" to JsonValue.arr(
            limitationRanks(run).map {
                JsonValue.obj(
                    "limitation" to JsonValue.str(it.kind),
                    "requests" to JsonValue.num(it.requests),
                    "battles" to JsonValue.num(it.battles)
                )
            }
        )
        members += "itemBlockers" to JsonValue.arr(
            itemRanks(run).map {
                JsonValue.obj(
                    "item" to JsonValue.str(it.item),
                    "side" to JsonValue.str(it.side),
                    "requests" to JsonValue.num(it.requests),
                    "battles" to JsonValue.num(it.battles)
                )
            }
        )
        members += "abilityRefusals" to JsonValue.arr(
            abilityRanks(run).filter { it.refusedRequests > 0 }.map {
                JsonValue.obj(
                    "abilityId" to JsonValue.num(it.abilityId),
                    "ability" to JsonValue.str(it.abilityName),
                    "side" to JsonValue.str(it.side),
                    "category" to JsonValue.str(it.category),
                    "refusedRequests" to JsonValue.num(it.refusedRequests),
                    "refusedBattles" to JsonValue.num(it.refusedBattles),
                    "relevance" to JsonValue.str(it.relevance),
                    "rule" to JsonValue.str(it.rule),
                    "clearedRequests" to JsonValue.num(it.clearedRequests)
                )
            }
        )
        members += "abilityCaveats" to JsonValue.arr(
            abilityRanks(run).filter { it.caveatedRequests > 0 }.map {
                JsonValue.obj(
                    "abilityId" to JsonValue.num(it.abilityId),
                    "ability" to JsonValue.str(it.abilityName),
                    "side" to JsonValue.str(it.side),
                    "category" to JsonValue.str(it.category),
                    "caveatedRequests" to JsonValue.num(it.caveatedRequests),
                    "caveatedBattles" to JsonValue.num(it.caveatedBattles),
                    "relevance" to JsonValue.str(it.relevance),
                    "rule" to JsonValue.str(it.rule)
                )
            }
        )
        members += "abilityTrials" to JsonValue.arr(
            run.abilityTrials.map { trial ->
                JsonValue.obj(
                    "abilityId" to JsonValue.num(trial.abilityId),
                    "ability" to JsonValue.str(trial.abilityName),
                    "side" to JsonValue.str(trial.side),
                    "category" to JsonValue.str(trial.category),
                    "relevance" to JsonValue.str(trial.abilityRelevance),
                    "rule" to JsonValue.str(trial.abilityRule),
                    "refusedByAbility" to JsonValue.bool(trial.refusedByAbility),
                    "refusedRequests" to JsonValue.num(trial.refusedRequests),
                    "refusedBattles" to JsonValue.num(trial.refusedBattles),
                    "caveatedByAbility" to JsonValue.bool(trial.caveatedByAbility),
                    "caveatedRequests" to JsonValue.num(trial.caveatedRequests),
                    "caveatedBattles" to JsonValue.num(trial.caveatedBattles),
                    "clearRequests" to JsonValue.num(trial.clearRequests),
                    "clearBattles" to JsonValue.num(trial.clearBattles),
                    "clearedRequests" to JsonValue.num(trial.clearedRequests),
                    "rules" to JsonValue.strArr(trial.rules)
                )
            }
        )
        members += "excludedMoves" to JsonValue.arr(
            run.excludedMoves.map {
                JsonValue.obj(
                    "trainer" to JsonValue.str(it.trainerKey),
                    "partySlot" to JsonValue.num(it.trainerSlot),
                    "direction" to JsonValue.str(it.direction),
                    "move" to JsonValue.str(it.move),
                    "type" to JsonValue.str(it.moveType),
                    "category" to JsonValue.str(it.moveCategory),
                    "power" to JsonValue.num(it.movePower),
                    "reason" to JsonValue.str(it.reason)
                )
            }
        )
        members += "requests" to JsonValue.arr(
            run.requests.map { record ->
                JsonValue.obj(
                    "key" to JsonValue.str(record.key),
                    "direction" to JsonValue.str(record.direction),
                    "trainer" to JsonValue.str(record.trainerKey),
                    "partySlot" to JsonValue.num(record.trainerSlot),
                    "referenceTeam" to JsonValue.str(record.referenceTeam),
                    "attacker" to JsonValue.str(record.attackerSpecies),
                    "attackerAbility" to JsonValue.str(record.attackerAbility),
                    "attackerItem" to JsonValue.str(record.attackerItem),
                    "defender" to JsonValue.str(record.defenderSpecies),
                    "defenderAbility" to JsonValue.str(record.defenderAbility),
                    "defenderItem" to JsonValue.str(record.defenderItem),
                    "move" to JsonValue.str(record.move),
                    "moveType" to JsonValue.str(record.moveType),
                    "moveCategory" to JsonValue.str(record.moveCategory),
                    "gameType" to JsonValue.str(record.gameType),
                    "battlersCount" to JsonValue.num(record.battlersCount),
                    "tier" to JsonValue.str(record.outcome.tier.wireName),
                    "support" to JsonValue.str(record.outcome.support.name),
                    "limitations" to JsonValue.strArr(record.outcome.limitations.map { it.name }),
                    // Request-level blockers only. Ignored mechanics remain in their separate
                    // field, including on a refused request with an unrelated hard blocker.
                    "causes" to JsonValue.strArr(
                        record.outcome.blockers.map { blocker ->
                            buildString {
                                append(blocker.limitation.name)
                                blocker.side?.let { append(":").append(it) }
                                blocker.identity?.let { append(":").append(it) }
                                blocker.relevance?.let { append(":").append(it) }
                            }
                        }
                    ),
                    "ignoredMechanics" to JsonValue.arr(
                        record.outcome.ignoredMechanics.map { mechanic ->
                            JsonValue.obj(
                                "kind" to JsonValue.str(mechanic.kind),
                                "limitation" to JsonValue.str(mechanic.limitation.name),
                                "side" to JsonValue.str(mechanic.side),
                                "mechanic" to JsonValue.str(mechanic.identity),
                                "relevance" to JsonValue.str(mechanic.relevance),
                                "rule" to JsonValue.str(mechanic.rule)
                            )
                        }
                    )
                )
            }
        )
        return JsonValue.Obj(members).render() + "\n"
    }

    /**
     * The optional full detail dump: every request with the policy's own structured decisions.
     *
     * It is not committed - it is large and purely derivative of the same derivation - but it is
     * the artifact a reviewer or a follow-up issue (#86) inspects when a ranked number needs to be
     * traced back to one exact policy decision. Generate it with
     * `DUALDEX_CENSUS_FULL=true DUALDEX_CENSUS_GENERATE=true ./ci.sh test`.
     */
    fun toDetailJson(run: HnsCalcCensusEngine.CensusRun): String {
        val members = mutableListOf<Pair<String, JsonValue>>()
        members += "schemaVersion" to JsonValue.num(HnsCalcCensusEngine.SCHEMA_VERSION)
        members += "note" to JsonValue.str(
            "uncommitted full detail: one row per evaluated request, with the production policy's " +
                "own ability/item/field decisions"
        )
        members += "requests" to JsonValue.arr(
            run.requests.map { record ->
                JsonValue.obj(
                    "key" to JsonValue.str(record.key),
                    "trainer" to JsonValue.str(record.trainerKey),
                    "partySlot" to JsonValue.num(record.trainerSlot),
                    "referenceTeam" to JsonValue.str(record.referenceTeam),
                    "move" to JsonValue.str(record.move),
                    "tier" to JsonValue.str(record.outcome.tier.wireName),
                    "support" to JsonValue.str(record.outcome.support.name),
                    "limitations" to JsonValue.strArr(record.outcome.limitations.map { it.name }),
                    "blockers" to JsonValue.arr(
                        record.outcome.blockers.map { blocker ->
                            JsonValue.obj(
                                "limitation" to JsonValue.str(blocker.limitation.name),
                                "side" to JsonValue.str(blocker.side),
                                "mechanic" to JsonValue.str(blocker.identity),
                                "relevance" to JsonValue.str(blocker.relevance),
                                "rule" to JsonValue.str(blocker.rule)
                            )
                        }
                    ),
                    "ignoredMechanics" to JsonValue.arr(
                        record.outcome.ignoredMechanics.map { mechanic ->
                            JsonValue.obj(
                                "limitation" to JsonValue.str(mechanic.limitation.name),
                                "side" to JsonValue.str(mechanic.side),
                                "mechanic" to JsonValue.str(mechanic.identity),
                                "relevance" to JsonValue.str(mechanic.relevance),
                                "rule" to JsonValue.str(mechanic.rule)
                            )
                        }
                    ),
                    "abilityDecisions" to JsonValue.arr(
                        record.outcome.abilityDecisions.map { decision ->
                            JsonValue.obj(
                                "abilityId" to JsonValue.num(decision.abilityId ?: -1),
                                "ability" to JsonValue.str(decision.abilityName),
                                "side" to JsonValue.str(decision.side.name.lowercase()),
                                "globalCategory" to JsonValue.str(decision.globalCategory.name),
                                "relevance" to JsonValue.str(decision.relevance.name),
                                "rule" to JsonValue.str(decision.rule),
                                "source" to JsonValue.str(decision.source)
                            )
                        }
                    ),
                    "itemDecisions" to JsonValue.arr(
                        record.outcome.itemDecisions.map { decision ->
                            JsonValue.obj(
                                "itemId" to JsonValue.num(decision.itemId ?: -1),
                                "item" to JsonValue.str(decision.itemName),
                                "side" to JsonValue.str(decision.side.name.lowercase()),
                                "globalCategory" to JsonValue.str(decision.globalCategory.name),
                                "relevance" to JsonValue.str(decision.relevance.name),
                                "rule" to JsonValue.str(decision.rule),
                                "source" to JsonValue.str(decision.source)
                            )
                        }
                    ),
                    "fieldDecisions" to JsonValue.arr(
                        record.outcome.fieldDecisions.map { decision ->
                            JsonValue.obj(
                                "label" to JsonValue.str(decision.label),
                                "rawMask" to JsonValue.num(decision.rawMask),
                                "relevance" to JsonValue.str(decision.relevance.name),
                                "rule" to JsonValue.str(decision.rule),
                                "source" to JsonValue.str(decision.source)
                            )
                        }
                    )
                )
            }
        )
        return JsonValue.Obj(members).render() + "\n"
    }

    // ------------------------------------------------------------------------------ Markdown

    fun toMarkdown(run: HnsCalcCensusEngine.CensusRun, jsonFileName: String): String {
        val lead = HnsCalcCensusMetrics.leadMatchup(run)
        val tiers = HnsCalcCensusMetrics.tierCounts(run)
        val blockers = blockerRanks(run)
        val ignoredMechanics = ignoredMechanicRanks(run)
        val limitations = limitationRanks(run)
        val items = itemRanks(run)
        val abilities = abilityRanks(run)
        val cleared = clearedAbilityRanks(run)
        val provenIrrelevantRows = run.abilityTrials.count { it.abilityRelevance == "PROVEN_IRRELEVANT" }
        val relevantRows = run.abilityTrials.count { it.abilityRelevance == "RELEVANT" }
        val unknownRows = run.abilityTrials.count { it.abilityRelevance == "UNKNOWN" }
        val out = StringBuilder()

        out.append("# H&S 2.0.5 damage-calculator blocker census\n\n")
        out.append(
            "Generated by the checked-in census tool; regenerate with the command at the end of " +
                "this file. This report is MEASUREMENT INFRASTRUCTURE: it ranks which H&S " +
                "mechanics stop the calculator displaying damage, across every trainer battle the " +
                "pinned source defines. It is not gameplay advice and it changes no production " +
                "capability decision.\n\n"
        )

        out.append("## Pinned inputs\n\n")
        out.append("| | |\n|---|---|\n")
        out.append("| Upstream | `PokemonHnS-Development/pokehns-expansion` |\n")
        out.append("| Commit | `${HnsCalcCensusBaseline.PINNED_COMMIT}` |\n")
        out.append("| Tag | `${HnsCalcCensusBaseline.PINNED_TAG}` |\n")
        out.append(
            "| Trainer source | `${HnsCalcCensusEngine.TRAINER_SOURCE}` (what the pinned build's " +
                "`trainerproc` compiles for `POKEMON_HNS`) |\n"
        )
        out.append("| Data pack | `${HnsCalcCensusBaseline.DATA_PACK_ID}` |\n")
        out.append("| Trainer inventory | `tools/hns-calc-census/trainer_inventory.json` |\n\n")

        out.append("## What the census measures\n\n")
        out.append(
            "Every request below is built with the **same production request shape the app uses** " +
                "and decided by the **same production policy**: `CalcRequestBoundary.build(...)`, " +
                "which delegates to `CalcCapabilityPolicy.evaluate(...)` and, through it, " +
                "`HnsAbilityContextPolicy`, `HnsItemContextPolicy` and `HnsFieldContextPolicy`. " +
                "The census re-implements none of them and calls the JS/native damage engine " +
                "**never**. It only constructs truthful policy *input*, and it adds no " +
                "`censusMode`/`ignoreBlockers` escape hatch anywhere.\n\n"
        )

        out.append("## Baseline runtime assumptions\n\n")
        out.append(
            "A policy call with no live operands is not a useful measurement, because the " +
                "production policy correctly refuses a request whose live evidence is missing. " +
                "The census therefore supplies the fully observed neutral state after the " +
                "authoritative switch-in/event phase has settled, and nothing else:\n\n"
        )
        out.append("- pinned H&S 2.0.5 profile and data pack, asserted through the existing " +
            "`RuntimeRomTrust` mechanism at the real exact-trusted ceiling (no trust was weakened);\n")
        out.append(
            "- battle topology taken from each trainer's own pinned `Double Battle` setting: " +
                "`No` -> Singles / `gBattlersCount = 2`, `Yes` -> Doubles / " +
                "`gBattlersCount = 4`. The topology is stated truthfully rather than chosen to " +
                "please the policy;\n"
        )
        out.append("- challenge settings observed: `optionStyle = PER_MOVE_SPLIT`, Random Types OFF, " +
            "Random Type Effectiveness OFF, Random Abilities OFF, Random Moves OFF, no base-stat " +
            "equalizer, no level/IV/EV scaling;\n")
        out.append("- no field effect (`gFieldStatuses = 0`), clear weather, no defender screens, " +
            "every volatile bit observed false, all stat stages zero, no gimmick;\n")
        out.append("- Group D operands explicitly observed neutral: personality 255, Slow Start timer 0, " +
            "raw first-turn value 0, stored Supreme counter 0, Paradox selector 0, all new flags false, " +
            "pending Dynamax false. Analytic action phase remains UNKNOWN at the menu;\n")
        out.append("- Doubles adds a complete matching version-1 four-index operand packet: present " +
            "neutral Insomnia partners (Machamp/Snorlax), no items, suppression, Ruin, Helping Hand, " +
            "Pledge or redirection. This extends the neutral runtime context to the new required " +
            "observation fields; partner effects are not derived from trainer-party definitions. " +
            "It measures each original request under that stated context, not every possible live " +
            "partner state. Trainer inventory, reference teams and request keys are unchanged;\n")
        out.append("- switch-in events observed settled: `eventState.switchIn = " +
            "SWITCH_IN_EVENTS_COUNT` and every active `BattlerState.switchIn` flag clear;\n")
        out.append("- the defender's selection observed as `MOVE_NONE` and its protection as `PROTECT_NONE`, the real " +
            "words while the player is choosing, with its own pinned party-record moves bound by slot and personality;\n")
        out.append("- both battlers at full HP with `status1 = 0`, so a pinch ability is provably " +
            "inactive rather than accidentally active;\n")
        out.append("- each participant's own item and effective ability from the pinned trainer " +
            "data, supplied as authoritative observations.\n\n")
        out.append(
            "A baseline the real boundary refuses would make every number below meaningless, so " +
                "the census asserts a positive control on every run: " +
                "`${run.baselinePositiveControl.attackerSpecies}` using " +
                "`${run.baselinePositiveControl.move}` against " +
                "`${run.baselinePositiveControl.defenderSpecies}` must land on " +
                "`${run.baselinePositiveControl.displayTier}` with no blocker" +
                if (run.baselinePositiveControl.limitations.isEmpty()) ".\n\n"
                else " (got ${run.baselinePositiveControl.limitations}).\n\n"
        )

        out.append("## Reference player fixture(s)\n\n")
        out.append(
            "These teams are measurement fixtures. They exist so the census has a fixed attacker " +
                "and defender whose properties are stable and explainable; they are deliberately " +
                "not gameplay recommendations. Each lead's ability is a category-neutral pinch " +
                "ability that is provably inactive at full HP, so an ability blocker reported " +
                "below belongs to the trainer Pokemon being measured, not to the fixture. Every " +
                "move is a pinned ordinary fixed-base-power move, so move-mechanics blockers " +
                "belong to the trainer data too.\n\n"
        )
        for (leadTeam in run.referenceLeads) {
            out.append("- **${leadTeam.teamId}** - ${leadTeam.species} Lv${leadTeam.level}, " +
                "ability ${leadTeam.ability}, item ${leadTeam.item ?: "none"}, " +
                "moves ${leadTeam.moves.joinToString(", ")}. ${leadTeam.notes.joinToString(" ")}\n")
        }
        out.append("\n")

        out.append("## Result tiers\n\n")
        out.append(
            "The census reports what the Battle tab would display, which is deliberately NOT the " +
                "existing `CalcSupport` enum (whose H&S ceiling is `ESTIMATED` for every request):\n\n"
        )
        out.append("- `FULLY_MODELLED` - a number is displayed and no mechanic that could change it is ignored.\n")
        out.append("- `CAVEATED_ESTIMATE` - a trustworthy base range is displayed after production " +
            "neutralizes named, identity-known mechanics that it does not model. The ignored " +
            "mechanics come from the production verdict, not a census heuristic.\n")
        out.append("- `REFUSED` - no number is displayed.\n\n")
        out.append("| Tier | Requests |\n|---|---:|\n")
        out.append("| `FULLY_MODELLED` | ${tiers.getValue(HnsCensusResultTier.FULLY_MODELLED)} |\n")
        out.append("| `CAVEATED_ESTIMATE` | ${tiers.getValue(HnsCensusResultTier.CAVEATED_ESTIMATE)} |\n")
        out.append("| `REFUSED` | ${tiers.getValue(HnsCensusResultTier.REFUSED)} |\n\n")

        out.append("## Denominators\n\n")
        out.append("| | |\n|---|---:|\n")
        out.append("| Trainer battles in the pinned source | ${run.trainers.size} |\n")
        out.append("| - singles | ${run.trainers.count { it.isSingles }} |\n")
        out.append("| - doubles | ${run.trainers.count { !it.isSingles }} |\n")
        out.append("| Trainer Pokemon | ${run.trainers.sumOf { it.party.size }} |\n")
        out.append("| Eligible damaging requests | ${run.requests.size} |\n")
        out.append("| - reference lead -> trainer | ${HnsCalcCensusMetrics.requestsByDirection(run).first} |\n")
        out.append("| - trainer -> reference lead | ${HnsCalcCensusMetrics.requestsByDirection(run).second} |\n")
        out.append("| Moves excluded, not damaging | ${run.excludedMoves.count { it.reason == "NON_DAMAGING_MOVE" }} |\n")
        out.append(
            "| Of the eligible requests, refused by `HNS_MOVE_MECHANICS_NOT_MODELLED` | " +
                "${run.requests.count { it.outcome.limitations.contains(com.dualdex.calculator.CalcLimitation.HNS_MOVE_MECHANICS_NOT_MODELLED) }} |\n\n"
        )
        out.append(
            "**Eligibility rule.** A pinned move is eligible when its own record declares a base " +
                "power greater than zero: it deals damage, so the production policy has a real " +
                "verdict for it. A move whose damage shape is outside the admitted fixed single-hit " +
                "subset is therefore **evaluated and refused** with " +
                "`HNS_MOVE_MECHANICS_NOT_MODELLED`, and it counts in the denominator and in the " +
                "blocker ranking. Only a move with no base power at all is excluded, because there " +
                "is no damage number to display or refuse for it; those are recorded in " +
                "`excludedMoves` with their reason and excluded from every damage metric above.\n\n"
        )

        out.append("## Lead-matchup battle coverage\n\n")
        out.append(
            "**Definition.** For every trainer battle, the *trainer lead* is the trainer's pinned " +
                "party slot 0 (the pinned source uses no party pools and no party-index " +
                "shuffling; the inventory extractor fails closed if that ever changes). The " +
                "*matchup* is that lead paired with each reference team lead, in both directions, " +
                "over the eligible damaging moves of that pair. A pair *displays* only when **every** " +
                "eligible request in it displays a number.\n\n"
        )
        val percent = if (lead.pairsTotal == 0) "n/a" else
            "%.1f%%".format(100.0 * lead.pairsDisplayable / lead.pairsTotal)
        out.append(
            "> **$percent of trainer-battle lead matchups display every eligible damaging move** " +
                "(${lead.pairsDisplayable} of ${lead.pairsTotal} reference-pair evaluations over " +
                "${lead.battlesIncluded} of ${run.trainers.size} trainer battles).\n\n"
        )
        out.append("| | |\n|---|---:|\n")
        out.append("| Trainer battles | ${run.trainers.size} |\n")
        out.append("| Battles included in the lead metric | ${lead.battlesIncluded} |\n")
        out.append("| Battles excluded: lead has no eligible damaging move | ${lead.battlesExcludedNoEligibleMove} |\n")
        out.append("| Lead pairs evaluated (battle x reference team) | ${lead.pairsTotal} |\n")
        out.append("| Lead pairs whose every eligible request displays | ${lead.pairsDisplayable} |\n")
        out.append("| Eligible requests in the lead metric | ${lead.requestsTotal} |\n")
        out.append("| Of those, displaying | ${lead.requestsDisplayable} |\n\n")
        out.append(
            "Split by the trainer's own battle format; Doubles requests require the complete " +
                "source-proven live operand packet in addition to target count:\n\n"
        )
        out.append("| Format | Pairs evaluated | Pairs displaying | Coverage |\n|---|---:|---:|---:|\n")
        out.append(
            "| Singles | ${lead.singlesPairsTotal} | ${lead.singlesPairsDisplayable} | " +
                "%.1f%% |\n".format(lead.singlesCoveragePercent)
        )
        out.append(
            "| Doubles | ${lead.doublesPairsTotal} | ${lead.doublesPairsDisplayable} | " +
                "%.1f%% |\n\n".format(lead.doublesCoveragePercent)
        )
        out.append(
            "A battle whose lead has no eligible damaging move is excluded rather than counted as " +
                "covered or as blocked, because there is no damage number in question for it. Its " +
                "party members are still counted in the trainer-level inventory and in the " +
                "blocker counts.\n\n"
        )

        out.append("## Ranked blockers\n\n")
        out.append(
            "Ranked by the number of distinct trainer battles affected, then by requests. A battle " +
                "is counted once per blocker however many of its requests hit that blocker. " +
                "`Mechanic` is the actual pinned identity production reported, not only a generic " +
                "limitation code.\n\n"
        )
        out.append("| # | Blocker | Limitation | Side | Battles | Requests |\n|---:|---|---|---|---:|---:|\n")
        blockers.take(25).forEachIndexed { index, rank ->
            out.append(
                "| ${index + 1} | ${rank.identity ?: rank.kind} | `${rank.kind}` | " +
                    "${rank.side ?: "-"} | ${rank.battles} | ${rank.requests} |\n"
            )
        }
        out.append("\n")

        out.append("## Ignored mechanics in caveated estimates\n\n")
        out.append(
            "These named abilities and items are neutralized by production policy before the " +
                "authorized request reaches the engine. Counts use the same distinct-battle and " +
                "request rules as the hard-blocker table and include only displayed caveated " +
                "estimates. Per-request JSON retains ignored-mechanic evidence on refused requests " +
                "when another independent blocker prevents display.\n\n"
        )
        out.append("| Mechanic | Side | Battles | Requests |\n|---|---|---:|---:|\n")
        ignoredMechanics.take(25).forEach { rank ->
            out.append("| ${rank.identity ?: rank.kind} | ${rank.side ?: "-"} | ${rank.battles} | ${rank.requests} |\n")
        }
        if (ignoredMechanics.isEmpty()) out.append("| _none_ | - | 0 | 0 |\n")
        out.append("\n")

        out.append("### Blocker codes\n\n")
        out.append("| Limitation | Battles | Requests |\n|---|---:|---:|\n")
        limitations.take(25).forEach { rank ->
            out.append("| `${rank.kind}` | ${rank.battles} | ${rank.requests} |\n")
        }
        out.append("\n")

        out.append("### Held-item blockers\n\n")
        out.append("| Item | Side | Battles | Requests |\n|---|---|---:|---:|\n")
        items.take(20).forEach { rank ->
            out.append("| ${rank.item} | ${rank.side} | ${rank.battles} | ${rank.requests} |\n")
        }
        if (items.isEmpty()) out.append("| _none_ | - | 0 | 0 |\n")
        out.append("\n")

        out.append("## Random Abilities view\n\n")
        out.append(
            "Under Random Abilities any of the pinned domain's ${run.abilityDomain.size} abilities " +
                "can be installed on either battler. Each trial is classified from the production " +
                "request outcome as refused, caveated, or clear.\n\n"
        )
        out.append(
            "**Method.** Every eligible request is assigned to an *operand cohort*: the requests " +
                "sharing exactly the operands an ability-relevance decision reads (direction, " +
                "attacker and defender species, the move, the effective move type and category, " +
                "STAB, format). Each ability is then installed on each side of each cohort, " +
                "replacing only that side's ability, and decided by the real production policy. " +
                "Cohorts are disjoint, so summing their weights counts each request exactly once; " +
                "battles are de-duplicated because one battle can span several cohorts. Under a " +
                "uniform ability distribution the ranking is therefore exactly a count, with no " +
                "probability weight invented. " +
                "There are ${run.abilityCohorts.size} cohorts and ${run.abilityTrials.size} ranked " +
                "ability/side/category rows.\n\n"
        )
        out.append(
            "**Attribution rule.** A trial is *refused* only when the tested ability appears in " +
                "`outcome.blockers`; it is *caveated* when it appears in `outcome.ignoredMechanics`; " +
                "otherwise it is *clear*. An unrelated hard blocker can refuse the request while a " +
                "complete ability caveat remains a caveat. The three-valued relevance column is " +
                "retained as policy evidence but does not determine the outcome.\n\n"
        )
        out.append(
            "**The opposite battler is held harmless.** For a trial on one side, a cohort is " +
                "skipped when the opposite battler's own real ability is one the shipped catalogue " +
                "cannot prove harmless, because a block would then be attributable to both " +
                "abilities at once. This is a deliberate, disclosed narrowing: " +
                "${run.abilityTrialExcludedAmbiguous.first} requests are excluded from the " +
                "attacker-side trials and ${run.abilityTrialExcludedAmbiguous.second} from the " +
                "defender-side trials. Counting them under both abilities would inflate every " +
                "ranking, so they are reported rather than guessed.\n\n"
        )
        out.append(
            "Counts are weighted by the cohort's eligible requests; battle counts de-duplicate " +
                "trainer battles within each disposition. Refusals are attributed only to the exact " +
                "ability entry in production's blocker list, while caveats use its ignored-mechanic " +
                "list. Thus an unsupported move can refuse a request without making a caveatable " +
                "ability look like a blocker. *Rules* lists the reviewed contextual rules that " +
                "fired.\n\n"
        )
        out.append(
            "**Weighted request-trial totals.** Across the eligible ability/side/category " +
                "contexts, production classified ${abilities.sumOf { it.refusedRequests }} " +
                "request trials as refused, ${abilities.sumOf { it.caveatedRequests }} as " +
                "caveated, and ${abilities.sumOf { it.clearRequests }} as clear. These totals " +
                "count each ability assignment over each eligible request once and exclude the " +
                "ambiguous opposite-ability contexts described above.\n\n"
        )
        out.append("### Abilities that cause refusals\n\n")
        out.append(
            "**${refusingAbilityIdentities(run)} of ${run.abilityDomain.size} abilities cause a " +
                "request refusal in at least one eligible context. ${caveatedAbilityIdentities(run)} " +
                "have at least one caveated context; ${clearOnlyAbilityIdentities(run)} produce only " +
                "clear outcomes in their eligible trials.** Refusal and caveat counts are per " +
                "ability/side/category and can apply to the same ability in different contexts.\n\n"
        )
        out.append("| # | Ability | Side | Category | Battles refused | Requests refused | Rule |\n")
        out.append("|---:|---|---|---|---:|---:|---|\n")
        abilities.filter { it.refusedRequests > 0 }.take(15).forEachIndexed { index, rank ->
            out.append(
                "| ${index + 1} | ${rank.abilityName} | ${rank.side} | ${rank.category} | " +
                    "${rank.refusedBattles} | ${rank.refusedRequests} | ${rank.rule ?: "-"} |\n"
            )
        }
        out.append(
            "\n(The full ranked table, one row per ability per side per category, is " +
                "`abilityRefusals` in `" + HnsCalcCensusReport.JSON_FILE_NAME + "`.)\n\n"
        )

        out.append("### Abilities that produce caveated estimates\n\n")
        out.append("| # | Ability | Side | Category | Battles caveated | Requests caveated | Rule |\n")
        out.append("|---:|---|---|---|---:|---:|---|\n")
        abilities.filter { it.caveatedRequests > 0 }
            .sortedWith(compareByDescending<AbilityRank> { it.caveatedBattles }
                .thenByDescending { it.caveatedRequests }
                .thenBy { it.abilityId }.thenBy { it.side }.thenBy { it.category })
            .take(15).forEachIndexed { index, rank ->
                out.append(
                    "| ${index + 1} | ${rank.abilityName} | ${rank.side} | ${rank.category} | " +
                        "${rank.caveatedBattles} | ${rank.caveatedRequests} | ${rank.rule ?: "-"} |\n"
                )
            }
        out.append("\n(The complete ranking is in `abilityCaveats` in `" +
            HnsCalcCensusReport.JSON_FILE_NAME + "`.)\n\n")

        out.append("### Abilities with a reviewed context rule\n\n")
        out.append(
            "These rows have a reviewed context rule and at least one explicit proof of " +
                "irrelevance. Context counts are per side/category; refusals and caveats are " +
                "reported separately.\n\n"
        )
        out.append("| Ability | Proven clear contexts | Refused contexts | Caveated contexts | Reviewed rules that fired |\n")
        out.append("|---|---:|---:|---:|---|\n")
        cleared.forEach { rank ->
            out.append(
                "| ${rank.abilityName} | ${rank.clearedContexts} | ${rank.refusedContexts} | " +
                    "${rank.caveatedContexts} | " +
                    "${rank.rule ?: "-"} |\n"
            )
        }
        if (cleared.isEmpty()) out.append("| _none_ | 0 | 0 | 0 | - |\n")
        out.append("\n")

        out.append("### Side and category breakdown\n\n")
        out.append(
            "The same ability can be clear, caveated, or refused on different sides and in " +
                "different move categories. Each maximum is for one ability in that side/category, " +
                "not a sum over abilities.\n\n"
        )
        out.append("| Side | Category | Refusing abilities | Requests refused (max) | Caveated abilities | Requests caveated (max) |\n")
        out.append("|---|---|---:|---:|---:|---:|\n")
        abilities.groupBy { it.side to it.category }
            .toSortedMap(compareBy({ it.first }, { it.second }))
            .forEach { (key, ranks) ->
                out.append(
                    "| ${key.first} | ${key.second} | ${ranks.count { it.refusedRequests > 0 }} | " +
                        "${ranks.maxOfOrNull { it.refusedRequests } ?: 0} | " +
                        "${ranks.count { it.caveatedRequests > 0 }} | " +
                        "${ranks.maxOfOrNull { it.caveatedRequests } ?: 0} |\n"
                )
            }
        out.append("\n")

        out.append(
            "Across all " + run.abilityTrials.size + " ranked rows the strongest three-valued " +
                "ability result was `PROVEN_IRRELEVANT` in $provenIrrelevantRows rows, `RELEVANT` " +
                "in $relevantRows rows and `UNKNOWN` in $unknownRows rows. These policy results " +
                "are distinct from the trial dispositions above: RELEVANT may be caveated, while " +
                "UNKNOWN remains refused. Clear, caveated and refused request/battle counts are " +
                "included in each `abilityTrials` row. The " +
                "per-ability-per-side-per-category detail is in `" +
                HnsCalcCensusReport.JSON_FILE_NAME + "` under `abilityTrials`; the per-cohort " +
                "detail used to derive it is printed by `DUALDEX_CENSUS_FULL=true DUALDEX_CENSUS_GENERATE=true ./ci.sh test`.\n\n"
        )

        out.append("## Historical snapshots\n\n")
        out.append(
            "The fixed comparisons below are historical snapshots tied to their named starting " +
                "commits and issue scopes. Their counts do not describe the current census above.\n\n"
        )
        out.append("## Issue #91 low-state stat ability slice comparison\n\n")
        out.append(
            "This fixed comparison records the Solar Power / Defeatist / Fur Coat stat-stage slice " +
                "against starting `main` at `6f3a50683724bb3fd539bb062e63238d36ed1e6f` (after #110). Both censuses cover " +
                "the same 24,278 eligible damaging requests across 651 trainer battles.\n\n"
        )
        out.append("| Metric | Starting main | This slice | Change |\n|---|---:|---:|---:|\n")
        out.append("| `FULLY_MODELLED` requests | 18,790 | 18,800 | +10 |\n")
        out.append("| `CAVEATED_ESTIMATE` requests | 370 | 372 | +2 |\n")
        out.append("| `REFUSED` requests | 5,118 | 5,106 | -12 |\n")
        out.append("| Fully displaying lead matchups | 372 / 1,302 | 372 / 1,302 | unchanged |\n")
        out.append("| Displayable requests in lead matchups | 6,676 | 6,676 | unchanged |\n")
        out.append("| Trainer requests improving from refused | 0 | 12 | +12 |\n")
        out.append("| Trainer battles with at least one improved request | 0 / 651 | 1 / 651 | +1 |\n")
        out.append("| Battles gaining a fully displayable lead matchup | 0 / 651 | 0 / 651 | none |\n")
        out.append(
            "| `HNS_MOVE_MECHANICS_NOT_MODELLED` | 557 battles / 3,578 requests | 557 / 3,578 | unchanged |\n"
        )
        out.append(
            "| `HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED` | 68 / 152 | 68 / 152 | unchanged |\n"
        )
        out.append(
            "| `HNS_ABILITY_EFFECT_NOT_MODELLED` | 221 battles / 1,786 requests | 221 / 1,772 | -14 requests |\n"
        )
        out.append(
            "| `HNS_ABILITY_CONDITION_UNVERIFIED` | 80 battles / 276 requests | 80 / 276 | unchanged |\n\n"
        )
        out.append(
            "The leading blockers are unchanged: `HNS_MOVE_MECHANICS_NOT_MODELLED` " +
                "(557 battles / 3,578 requests), `HNS_ITEM_DEPENDENT_MOVE_NOT_MODELLED` " +
                "(68 / 152), Chlorophyll (66 / 228), Intimidate (64 / 218), Swift Swim " +
                "(38 / 150), defender Sturdy (29 / 232), attacker Sturdy (29 / 176), Swarm " +
                "(28 / 118), Quick Claw (28 / 78), and Leftovers (25 / 70).\n\n"
        )
        out.append(
            "Random Abilities weighted request trials changed from 1,403,628 refused / " +
                "16,820 caveated / 2,357,212 clear to 1,368,946 / 16,820 / 2,391,894. " +
                "Identities with at least one refusal changed from 182 to 181; caveated " +
                "identities remain 4; clear-only identities changed from 125 to 126. " +
                "Ambiguous opposite-ability contexts remain 16,974 attacker-side and " +
                "19,396 defender-side requests.\n\n"
        )
        out.append("| Ability | Trainer holders | Trainer request change | Random Abilities refused / caveated / clear, before → after |\n|---|---:|---|---|\n")
        out.append("| Solar Power | 0 | No Sun in neutral trainer census | 12,186 / 0 / 0 → 80 / 0 / 12,106 |\n")
        out.append("| Defeatist | 0 | No below-half-HP trainer cases | 12,186 / 0 / 0 → 0 / 0 / 12,186 |\n")
        out.append("| Fur Coat | 1 Persian-A | 12 requests improve in 1 trainer battle | 12,186 / 0 / 0 → 1,796 / 0 / 10,390 |\n\n")
        out.append(
            "Solar Power has no relevant branch in this full-HP, clear-weather census; 80 requests " +
                "remain unknown because the live effective attacker ability is unread, while the " +
                "other inactive cases clear. Defeatist is above its exact integer half threshold in " +
                "every census request. Fur Coat clears attacker-side requests; 1,370 physical " +
                "defender requests are relevant but remain refused while field/Defense selection is " +
                "unknown, and 426 special defender requests remain unknown for the same field-state " +
                "reason. The trainer inventory has no Mold Breaker or literal-bypass suppression " +
                "requests; those refusals are covered by engine-only oracle controls. Fur Coat is held " +
                "by one Persian-A in `TRAINER_KAREN_POSTOBC_HNS`. None of the three abilities adds a " +
                "fully displayable lead matchup.\n\n"
        )

        out.append("## Issue #91 Group D mixed-rounding Attack-stat slice comparison\n\n")
        out.append(
            "This comparison uses the exact starting `main` SHA " +
                "`4448b8df00e9ff4058a6276867a3eb8a9f914545` (PR #111 merged). Both runs cover " +
                "the same 24,278 eligible damaging requests across 651 trainer battles.\n\n"
        )
        out.append("| Metric | Starting main | This slice | Change |\n|---|---:|---:|---:|\n")
        out.append("| `FULLY_MODELLED` requests | 18,800 | 18,800 | unchanged |\n")
        out.append("| `CAVEATED_ESTIMATE` requests | 372 | 372 | unchanged |\n")
        out.append("| `REFUSED` requests | 5,106 | 5,106 | unchanged |\n")
        out.append("| Fully displaying lead matchups | 372 / 1,302 | 372 / 1,302 | unchanged |\n")
        out.append("| Displayable requests in lead matchups | 6,676 | 6,676 | unchanged |\n")
        out.append("| Trainer requests improving from refused | 0 | 0 | unchanged |\n")
        out.append("| Trainer battles with at least one improved request | 0 / 651 | 0 / 651 | unchanged |\n")
        out.append("| Battles gaining a fully displayable lead matchup | 0 / 651 | 0 / 651 | none |\n")
        out.append("| `HNS_ABILITY_EFFECT_NOT_MODELLED` | 221 battles / 1,772 requests | 221 / 1,772 | unchanged |\n")
        out.append("| `HNS_ABILITY_CONDITION_UNVERIFIED` | 80 battles / 276 requests | 80 / 276 | unchanged |\n\n")
        out.append(
            "The top blockers remain move mechanics (557 battles / 3,578 requests), item-dependent " +
                "moves (68 / 152), Chlorophyll (66 / 228), Intimidate (64 / 218), Swift Swim " +
                "(38 / 150), defender Sturdy (29 / 232), attacker Sturdy (29 / 176), Swarm " +
                "(28 / 118), Quick Claw (28 / 78), and Leftovers (25 / 70). None of the four " +
                "abilities has a holder in the pinned trainer inventory, so trainer requests and " +
                "display coverage do not change.\n\n"
        )
        out.append(
            "Random Abilities weighted trials change from 1,368,946 refused / 16,820 caveated / " +
                "2,391,894 clear to 1,320,522 / 16,820 / 2,440,318. Identities with at least one " +
                "refusal remain 181; caveated identities remain 4; clear-only identities remain " +
                "126. Ambiguous opposite-ability exclusions remain 16,974 attacker-side and " +
                "19,396 defender-side requests.\n\n"
        )
        out.append("| Ability | Trainer holders | Trainer request change | Random Abilities refused / caveated / clear, before → after |\n|---|---:|---|---|\n")
        out.append("| Transistor | 0 | No trainer requests | 12,186 / 0 / 0 → 80 / 0 / 12,106 |\n")
        out.append("| Dragon's Maw | 0 | No trainer requests | 12,186 / 0 / 0 → 80 / 0 / 12,106 |\n")
        out.append("| Rocky Payload | 0 | No trainer requests | 12,186 / 0 / 0 → 80 / 0 / 12,106 |\n")
        out.append("| Orichalcum Pulse | 0 | No trainer requests | 12,186 / 0 / 0 → 80 / 0 / 12,106 |\n\n")
        out.append(
            "Each ability still has 80 unknown attacker-side contexts because the census does not " +
                "establish its required live type, category, weather, or item operand; the remaining " +
                "12,106 attacker-side contexts and all defender-side contexts are proven irrelevant " +
                "and clear. Each adds 12,106 clear Random Abilities trials without caveats; 80 " +
                "requests remain refused per ability.\n\n"
        )

        out.append("## Issue #91 field-backed Grass Pelt / Hadron Engine slice comparison\n\n")
        out.append(
            "This comparison uses the exact starting `main` SHA " +
                "`808fe5a578a5c34ab891e298b4e7f60e69650652` (PR #112 merged). Both runs cover " +
                "the same 24,278 eligible damaging requests across 651 trainer battles.\n\n"
        )
        out.append("| Metric | Starting main | This slice | Change |\n|---|---:|---:|---:|\n")
        out.append("| `FULLY_MODELLED` requests | 18,800 | 18,800 | unchanged |\n")
        out.append("| `CAVEATED_ESTIMATE` requests | 372 | 372 | unchanged |\n")
        out.append("| `REFUSED` requests | 5,106 | 5,106 | unchanged |\n")
        out.append("| Fully displaying lead matchups | 372 / 1,302 | 372 / 1,302 | unchanged |\n")
        out.append("| Displayable requests in lead matchups | 6,676 | 6,676 | unchanged |\n")
        out.append("| Trainer requests improved by Grass Pelt / Hadron Engine | 0 | 0 | unchanged |\n")
        out.append("| `HNS_FIELD_STATUS_NOT_MODELLED` | 0 battles / 0 requests | 0 / 0 | unchanged |\n")
        out.append("| `HNS_ABILITY_EFFECT_NOT_MODELLED` | 247 battles / 1,870 requests | 247 / 1,870 | unchanged |\n")
        out.append("| `HNS_ABILITY_CONDITION_UNVERIFIED` | 80 battles / 276 requests | 80 / 276 | unchanged |\n\n")
        out.append(
            "The pinned 651-battle trainer inventory has no Grass Pelt or Hadron Engine holders, " +
                "and its neutral baseline has no active terrain. Therefore these abilities improve " +
                "no trainer matchup or lead request; the Random Abilities census measures their " +
                "policy gain.\n\n"
        )
        out.append(
            "Random Abilities weighted request trials changed from 1,320,522 refused / 16,820 " +
                "caveated / 2,440,318 clear to 1,297,908 / 16,820 / 2,462,932. The number of " +
                "identities with at least one refusal falls from 181 to 180; caveated identities " +
                "remain 4; clear-only identities rise from 126 to 127.\n\n"
        )
        out.append("| Ability | Trainer holders | Trainer request change | Random Abilities refused / caveated / clear, before → after |\n|---|---:|---|---|\n")
        out.append("| Grass Pelt | 0 | No trainer holder | 12,186 / 0 / 0 → 1,758 / 0 / 10,428 |\n")
        out.append("| Hadron Engine | 0 | No trainer holder | 12,186 / 0 / 0 → 0 / 0 / 12,186 |\n\n")
        out.append(
            "The global ability audit moves from 58 `MODELLED_HNS_CONDITIONAL` and 169 " +
                "`UNSUPPORTED_DAMAGE_RELEVANT` abilities to 60 and 167, respectively; the 84 " +
                "`PROVEN_NO_DAMAGE_EFFECT` abilities are unchanged.\n\n"
        )

        out.append("## Provenance and reproduction\n\n")
        out.append(
            "The census is deterministic and offline: no ROM, no emulator, no network at report " +
                "time, no randomness, and no generation timestamp or absolute path in either " +
                "artifact. Regenerate both artifacts with:\n\n"
        )
        out.append("```bash\n")
        out.append("# 1. Re-derive the trainer inventory from the pinned checkout (needs the pinned\n")
        out.append("#    arm-none-eabi-cpp the repository already requires for source-check).\n")
        out.append("python3 tools/hns-calc-census/generate_hns_trainer_census.py \\\n")
        out.append("    --upstream-dir \"\$HNS_UPSTREAM_DIR\"\n\n")
        out.append("# 2. Run the production policy over it and rewrite the census artifacts.\n")
        out.append("DUALDEX_CENSUS_GENERATE=true ./ci.sh test\n")
        out.append("```\n\n")
        out.append(
            "Add `DUALDEX_CENSUS_FULL=true` to step 2 to also write the uncommitted, " +
                "per-request detail dump `tools/hns-calc-census/census-detail.json`: one row per " +
                "evaluated request with the production policy's own ability, item and field " +
                "decisions. It is derivative, ~20 MB, and deliberately not committed; `--check` " +
                "never compares it.\n\n"
        )
        out.append(
            "The machine-readable companion of this report is `$jsonFileName`, gzip-compressed " +
                "with its gzip header pinned so the bytes are machine-independent. Both artifacts " +
                "are compared byte-for-byte by `HnsCalcCensusArtifactTest`, which `./ci.sh test` " +
                "and `./ci.sh source-check` both run, so a stale or hand-edited artifact fails the " +
                "gate.\n\n"
        )
        out.append("### Limitations of this measurement\n\n")
        out.append(
            "- The baseline is a fixed neutral state, not a simulation of turn-by-turn play: it " +
                "measures whether a mechanic blocks the *displayed* number for a matchup, not how " +
                "a battle develops.\n"
        )
        out.append(
            "- The Random Abilities counts are weighted by the census' own operand cohorts, which " +
                "are exactly the operands a relevance decision reads; they are counts over this " +
                "census' requests, not over every possible battle in the game.\n"
        )
        out.append(
            "- Doubles trainers are measured as Doubles because that is what they are. The " +
                "ordinary-hit subset consumes the documented complete neutral partner packet. " +
                "Missing packet authority remains refused in production; supported Doubles " +
                "requests clear the format gate only with live source-proven operands.\n"
        )
        return out.toString()
    }
}
