package com.dualdex.champions.ui

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.dualdex.calculator.DamageCalculator
import com.dualdex.calculator.ModernCalcEngine
import com.dualdex.champions.BattleStat
import com.dualdex.champions.ChampionsBundleResponse
import com.dualdex.champions.ChampionsSpSpread
import com.dualdex.champions.PreviewBringFour
import com.dualdex.champions.SpeedTier
import com.dualdex.companion.ui.DualDexComponents
import com.dualdex.companion.ui.DualDexTheme
import com.dualdex.companion.ui.dp
import com.dualdex.pokemon.NatureTable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Standalone Pokémon Champions companion: team builder, Speed tiers, Team Preview and calculator.
 * It needs no loaded ROM and reads nothing from another app; everything shown comes from what the
 * user entered. All state lives in [session], so rebuilding this view loses nothing.
 */
class ChampionsCompanionScreenView(context: Context, private val session: ChampionsCompanionSession) : LinearLayout(context) {
    private val content = LinearLayout(context).apply {
        orientation = VERTICAL
        val inset = context.dp(DualDexTheme.Spacing.section)
        setPadding(inset, context.dp(DualDexTheme.Spacing.standard), inset, context.dp(DualDexTheme.Spacing.major))
    }
    private val scroll = ScrollView(context).apply { addView(content) }
    private val tabs = DualDexComponents.segmentedControl(context, ChampionsTab.values().map { it.title }, session.state.value.tab.ordinal) { index ->
        session.state.update { it.copy(tab = ChampionsTab.values()[index]) }
    }
    private val dex: ChampionsDex
    private var viewScope: CoroutineScope? = null

    /** The teams [board] was resolved for. */
    private var boardKey: Pair<ChampionsTeam, ChampionsTeam>? = null
    private var board = ChampionsBoard(emptyList(), emptyList())
    private var shownTab: ChampionsTab? = null

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        val appContext = context.applicationContext
        dex = session.dex ?: ChampionsDex { request ->
            // A missing native library must leave the companion usable, not crash it.
            runCatching { DamageCalculator.evaluateModern(appContext, ModernCalcEngine.CHAMPIONS, request) }.getOrNull()
        }.also { session.dex = it }

        val inset = context.dp(DualDexTheme.Spacing.section)
        addView(LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(inset, context.dp(DualDexTheme.Spacing.standard), inset, 0)
            addView(DualDexComponents.screenTitle(context, "Champions Companion"))
            addView(text("Manual entry only. Regulation legality is not checked.", secondary = true))
            addView(tabs, block())
        })
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        content.addView(text("Loading the Champions calculator…", secondary = true))
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        viewScope = scope
        // Try again when an earlier attempt found no calculator.
        boardKey = null
        scope.launch {
            session.state.collectLatest { state ->
                val key = state.mine to state.theirs
                if (boardKey != key) {
                    board = withContext(Dispatchers.Default) { ChampionsBoard.resolve(state, dex) }
                    boardKey = key
                }
                render(state)
                if (state.tab == ChampionsTab.CALC) calculate(state)
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }

    // ---- Rendering ----------------------------------------------------------------------------

    private var calcResult: TextView? = null

    private fun render(state: ChampionsCompanionState) {
        // Rebuilding drops focus; give it back so controller and TalkBack users keep their place.
        val focusedTag = content.findFocus()?.tag
        val scrollY = if (shownTab == state.tab) scroll.scrollY else 0
        shownTab = state.tab
        tabs.setSelectedIndex(state.tab.ordinal)
        content.removeAllViews()
        calcResult = null
        when (state.tab) {
            ChampionsTab.TEAM -> renderTeam(state)
            ChampionsTab.SPEED -> renderSpeed(state)
            ChampionsTab.PREVIEW -> renderPreview(state)
            ChampionsTab.CALC -> renderCalc(state)
        }
        if (focusedTag != null) content.findViewWithTag<View>(focusedTag)?.requestFocus()
        scroll.post { scroll.scrollTo(0, scrollY) }
    }

    private fun renderTeam(state: ChampionsCompanionState) {
        renderNotices(state)
        renderRoster(state, ChampionsSideId.MINE)

        val members = board.mine.mapNotNull { it.synergy() }
        card("Defensive synergy") {
            if (members.isEmpty()) {
                addView(text("Add Pokémon to see weaknesses and resistances.", secondary = true))
            } else {
                ChampionsTypeCoverageAnalyzer.defense(members).forEach { tally ->
                    val quad = if (tally.quadWeak > 0) " (${tally.quadWeak} at 4×)" else ""
                    addView(typeRow(
                        tally.attackingType.displayName,
                        "${tally.weak} weak$quad · ${tally.resist} resist · ${tally.immune} immune",
                        if (tally.isExposed) DualDexTheme.Color.warning else DualDexTheme.Color.textPrimary,
                        if (tally.isExposed) "Exposed" else null
                    ))
                }
                addView(text("Counts abilities such as Levitate, Flash Fire and Thick Fat. Items are not counted.", secondary = true))
            }
        }
        card("Offensive coverage") {
            if (members.all { member -> member.moves.none { it.scalesWithType } }) {
                addView(text("Add damaging moves to see what the team hits super effectively.", secondary = true))
            } else {
                ChampionsTypeCoverageAnalyzer.offense(members).forEach { tally ->
                    val isGap = tally.coverageMembers == 0
                    addView(typeRow(
                        "vs ${tally.defendingType.displayName}",
                        "${tally.coverageMembers} Pokémon (${tally.stabMembers} STAB) · ${tally.superEffectiveMoves} moves",
                        if (isGap) DualDexTheme.Color.warning else DualDexTheme.Color.textPrimary,
                        if (isGap) "Gap" else null
                    ))
                }
            }
        }
        renderPkInspector(state)
    }

    private fun renderNotices(state: ChampionsCompanionState) {
        if (state.notices.isEmpty()) return
        card("Import") {
            state.notices.forEach { addView(text(it, color = DualDexTheme.Color.warning)) }
            addView(button("Dismiss", "Dismiss import messages") { session.state.update { it.copy(notices = emptyList()) } }, block())
        }
    }

    private fun renderRoster(state: ChampionsCompanionState, side: ChampionsSideId) {
        val team = state.team(side)
        card(side.label) {
            addView(row(
                button("Pokepaste import", "Import a Pokepaste into ${side.label}") { showImport(side) },
                button("Copy paste", "Copy ${side.label} as a Pokepaste") { copyPaste(side) },
            ), block())
            team.slots.forEachIndexed { index, slot ->
                addView(if (slot == null) {
                    button("Slot ${index + 1}: add a Pokémon", "Add a Pokémon to slot ${index + 1} of ${side.label}") { showEditor(side, index) }
                } else {
                    slotView(side, index, slot, board.side(side).firstOrNull { it.index == index && it.slot == slot })
                }, block())
            }
        }
    }

    private fun slotView(side: ChampionsSideId, index: Int, slot: ChampionsTeamSlot, member: ResolvedMember?): View {
        val name = member?.name ?: slot.set.species
        return LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context, elevated = true)
            val inset = context.dp(DualDexTheme.Spacing.standard)
            setPadding(inset, inset, inset, inset)
            addView(text(name, bold = true))
            val types = member?.species?.types?.joinToString("/") { it.displayName }
            addView(text(listOfNotNull(types, member?.species?.ability ?: slot.set.ability, slot.set.item, slot.natureName).joinToString(" · "), secondary = true))
            addView(text(slot.set.moves.ifEmpty { listOf("No moves") }.joinToString(" / "), secondary = true))
            val spread = slot.spread
            val split = BattleStat.values().filter { it.of(spread.points) > 0 }.joinToString(" / ") { "${it.of(spread.points)} ${it.label}" }
            addView(text("SP ${spread.total}/${ChampionsSpSpread.MAX_TOTAL_SP}" + if (split.isEmpty()) "" else " · $split").apply {
                contentDescription = "${spread.total} of ${ChampionsSpSpread.MAX_TOTAL_SP} Stat Points used. $split"
            })
            member?.stats()?.let { stats -> addView(text(BattleStat.values().joinToString("  ") { "${it.label} ${it.of(stats)}" }, secondary = true)) }
            member?.problems?.forEach { addView(text(it, color = DualDexTheme.Color.warning)) }

            val actions = mutableListOf(
                button("Edit", "Edit $name") { showEditor(side, index) },
                button("Remove", "Remove $name from ${side.label}") { confirmRemove(side, index, slot, name) }
            )
            val forms = member?.megaForms.orEmpty()
            if (slot.megaForm != null || forms.isNotEmpty()) {
                actions += toggle("Mega", "Mega Evolution of ${slot.set.species}", slot.megaForm != null) { chooseMega(side, index, slot, forms) }
            }
            addView(row(*actions.toTypedArray()), block())
        }
    }

    private fun renderPkInspector(state: ChampionsCompanionState) {
        card("PK file inspector (read-only)") {
            addView(text("Shows what a .pk6, .pk7, .pk8 or .pk9 file contains. It never changes the file or your team.", secondary = true))
            addView(button("Choose a file", "Choose a PK file to inspect") {
                session.requestPkFile?.invoke() ?: toast("The file picker is not available on this screen")
            }, block())
            state.pkInspection?.let { inspection ->
                addView(text(inspection.fileName, bold = true))
                inspection.lines.forEach { addView(text(it, color = if (inspection.isError) DualDexTheme.Color.warning else DualDexTheme.Color.textPrimary)) }
                addView(text(inspection.disclaimer, color = DualDexTheme.Color.warning))
            }
        }
    }

    private fun renderSpeed(state: ChampionsCompanionState) {
        val speed = state.speed
        card("Conditions") {
            for (side in ChampionsSideId.values()) {
                val current = speed.side(side)
                fun change(label: String, isOn: Boolean, edit: (SideSpeedConditions) -> SideSpeedConditions) =
                    toggle(label, "$label, ${side.label}", isOn) {
                        updateSpeed { if (side == ChampionsSideId.MINE) it.copy(mine = edit(it.mine)) else it.copy(theirs = edit(it.theirs)) }
                    }
                addView(text(side.label, bold = true))
                addView(row(
                    change("Tailwind", current.tailwind) { it.copy(tailwind = !it.tailwind) },
                    change("Paralysis", current.paralyzed) { it.copy(paralyzed = !it.paralyzed) },
                    change("Scarf", current.choiceScarf) { it.copy(choiceScarf = !it.choiceScarf) },
                    change("Booster", current.boosterEnergy) { it.copy(boosterEnergy = !it.boosterEnergy) }
                ), block())
            }
            addView(fieldControls(speed))
        }
        card(if (speed.trickRoom) "Speed ladder: Trick Room, slowest first" else "Speed ladder: fastest first") {
            val tiers = ChampionsSpeedBoard.ladder(board, speed)
            if (tiers.isEmpty()) addView(text("Add Pokémon in the Team or Preview tab.", secondary = true))
            tiers.forEachIndexed { index, tier -> addView(tierView(index + 1, tier), block()) }
        }
    }

    private fun fieldControls(speed: SpeedConditions): View = row(
        toggle("Trick Room", "Trick Room", speed.trickRoom) { updateSpeed { it.copy(trickRoom = !it.trickRoom) } },
        button("Weather: ${speed.weather ?: "None"}", "Weather: ${speed.weather ?: "none"}. Change", tag = "weather") {
            choose("Weather", listOf(null) + ChampionsSpeedBoard.WEATHERS, speed.weather, { it ?: "None" }) { choice -> updateSpeed { it.copy(weather = choice) } }
        },
        button("Terrain: ${speed.terrain ?: "None"}", "Terrain: ${speed.terrain ?: "none"}. Change", tag = "terrain") {
            choose("Terrain", listOf(null) + ChampionsSpeedBoard.TERRAINS, speed.terrain, { it ?: "None" }) { choice -> updateSpeed { it.copy(terrain = choice) } }
        }
    )

    private fun tierView(rank: Int, tier: SpeedTier): View {
        val speed = tier.entries.first().effectiveSpeed
        val names = tier.entries.joinToString("\n") { it.name }
        return text("$rank.  $speed${if (tier.isTie) "  Speed tie" else ""}\n$names").apply {
            contentDescription = "Rank $rank, Speed $speed${if (tier.isTie) ", Speed tie" else ""}: ${tier.entries.joinToString { it.name }}"
        }
    }

    private fun renderPreview(state: ChampionsCompanionState) {
        renderNotices(state)
        renderRoster(state, ChampionsSideId.THEIRS)
        val preview = ChampionsPreviewBoard.build(board, state.speed)
        card("Bring 4, lead 2") {
            addView(text("A quick ranking, not a damage calculation. Uses the conditions of the Speed tab.", secondary = true))
            val matrix = preview.matrix
            if (matrix == null) {
                addView(text(preview.problem.orEmpty(), color = DualDexTheme.Color.warning))
                return@card
            }
            matrix.bringFours.take(SHOWN_PLANS).forEachIndexed { index, plan ->
                addView(planView(index + 1, plan, matrix.mine.map { it.name }, matrix.theirs.map { it.name }), block())
            }
        }
        preview.matrix?.let { matrix ->
            card("Matchup scores") {
                addView(text("Rows: your team. Columns: opponent. Above 0 favours you.", secondary = true))
                addView(HorizontalScrollView(context).apply {
                    addView(LinearLayout(context).apply {
                        orientation = VERTICAL
                        addView(matrixRow("", matrix.theirs.map { it.name }, null))
                        matrix.mine.forEachIndexed { index, mine ->
                            val scores = matrix.matchups[index].map { "%+.2f".format(it.score) }
                            addView(matrixRow(mine.name, scores, "${mine.name}: " + matrix.theirs.indices.joinToString { "${scores[it]} against ${matrix.theirs[it].name}" }))
                        }
                    })
                })
            }
        }
        if (preview.notes.isNotEmpty()) card("Assumed values") { preview.notes.distinct().forEach { addView(text(it, secondary = true)) } }
    }

    private fun planView(rank: Int, plan: PreviewBringFour, mine: List<String>, theirs: List<String>): View {
        val lead = "${mine[plan.lead.first]} + ${mine[plan.lead.second]}"
        val back = plan.back.joinToString(" + ") { mine[it] }
        val uncovered = if (plan.uncoveredOpponents.isEmpty()) "" else "\nNothing super effective into ${plan.uncoveredOpponents.joinToString { theirs[it] }}"
        val control = if (plan.lead.speedControl.isEmpty()) "" else "\nSpeed control: " + plan.lead.speedControl.joinToString { it.name.lowercase().replace('_', ' ') }
        return text("$rank.  Lead $lead\nBack $back · score ${"%+.2f".format(plan.score)}$control$uncovered")
    }

    private fun matrixRow(name: String, cells: List<String>, description: String?): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        (listOf(name) + cells).forEach { cell ->
            addView(text(cell, bold = description == null).apply { maxLines = 2 }, LayoutParams(context.dp(MATRIX_CELL_DP), LayoutParams.WRAP_CONTENT))
        }
        if (description != null) {
            // One announcement per row instead of seven bare numbers.
            contentDescription = description
            isFocusable = true
            for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
    }

    private fun renderCalc(state: ChampionsCompanionState) {
        val calc = state.calc
        val attackers = board.side(calc.attackerSide)
        val attacker = attackers.firstOrNull { it.index == calc.attacker } ?: attackers.firstOrNull()
        val defenders = board.side(calc.defenderSide)
        val defender = defenders.firstOrNull { it.index == calc.defender } ?: defenders.firstOrNull()
        card("Matchup") {
            addView(button("Rules: ${calc.rules.label}", "Rules: ${calc.rules.label}. Change", tag = "rules") {
                choose("Rules", CalcRules.values().toList(), calc.rules, { it.label }) { choice -> updateCalc { it.copy(rules = choice) } }
            }, block())
            addView(button("Attacker: ${attacker?.name ?: "none"} (${calc.attackerSide.label})", "Attacker: ${attacker?.name ?: "none"}. Change", tag = "attacker") {
                pickMember("Attacker", attackers, attacker) { picked -> updateCalc { it.copy(attacker = picked.index, move = null) } }
            }, block())
            val moves = attacker?.slot?.set?.moves.orEmpty()
            val move = calc.move?.takeIf { it in moves } ?: moves.firstOrNull()
            addView(button("Move: ${move ?: "none"}", "Move: ${move ?: "none"}. Change", tag = "move") {
                if (moves.isEmpty()) toast("Add moves to the attacker first") else choose("Move", moves, move, { it.orEmpty() }) { choice -> updateCalc { it.copy(move = choice) } }
            }, block())
            addView(button("Defender: ${defender?.name ?: "none"} (${calc.defenderSide.label})", "Defender: ${defender?.name ?: "none"}. Change", tag = "defender") {
                pickMember("Defender", defenders, defender) { picked -> updateCalc { it.copy(defender = picked.index) } }
            }, block())
            addView(button("Swap sides", "Swap attacker and defender") {
                updateCalc { it.copy(attackerSide = it.defenderSide, attacker = defender?.index ?: 0, defender = attacker?.index ?: 0, move = null) }
            }, block())
        }
        card("Conditions") {
            addView(row(
                toggle("Doubles", "Double battle", calc.isDoubles) { updateCalc { it.copy(isDoubles = !it.isDoubles) } },
                toggle("Crit", "Critical hit", calc.isCrit) { updateCalc { it.copy(isCrit = !it.isCrit) } },
                toggle("Helping Hand", "Helping Hand", calc.helpingHand) { updateCalc { it.copy(helpingHand = !it.helpingHand) } }
            ), block())
            addView(row(
                toggle("Reflect", "Reflect on the defending side", calc.reflect) { updateCalc { it.copy(reflect = !it.reflect) } },
                toggle("Light Screen", "Light Screen on the defending side", calc.lightScreen) { updateCalc { it.copy(lightScreen = !it.lightScreen) } }
            ), block())
            if (calc.rules == CalcRules.GEN9) {
                addView(row(
                    toggle("Attacker Tera", "Attacker Terastallized", calc.attackerTera) { updateCalc { it.copy(attackerTera = !it.attackerTera) } },
                    toggle("Defender Tera", "Defender Terastallized", calc.defenderTera) { updateCalc { it.copy(defenderTera = !it.defenderTera) } }
                ), block())
            }
            addView(fieldControls(state.speed), block())
            addView(text("Tailwind and paralysis are taken from the Speed tab.", secondary = true))
        }
        card("Result") {
            calcResult = text("Calculating…").apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }.also { addView(it) }
        }
    }

    /** Runs after [renderCalc]; a newer state cancels it before it can show an old result. */
    private suspend fun calculate(state: ChampionsCompanionState) {
        val calc = state.calc
        // The picker buttons fall back to the first member; so must the request.
        fun indexOn(side: ChampionsSideId, wanted: Int) = board.side(side).let { members -> (members.firstOrNull { it.index == wanted } ?: members.firstOrNull())?.index ?: wanted }
        val selection = calc.copy(attacker = indexOn(calc.attackerSide, calc.attacker), defender = indexOn(calc.defenderSide, calc.defender))
        val output = when (val request = ChampionsQuickCalc.build(selection, board, state.speed)) {
            is QuickCalcRequest.Blocked -> request.reason
            is QuickCalcRequest.Ready -> {
                val appContext = context.applicationContext
                val response = withContext(Dispatchers.Default) {
                    runCatching { DamageCalculator.calculateModern(appContext, request.request, request.generation) }
                        .getOrElse { ChampionsBundleResponse.Failure("The calculator is not available") }
                }
                describe(response, request.notes)
            }
        }
        calcResult?.text = output
    }

    private fun describe(response: ChampionsBundleResponse, notes: List<String>): String = when (response) {
        is ChampionsBundleResponse.Failure -> "Not calculated: ${response.message}"
        is ChampionsBundleResponse.Success -> buildString {
            val hp = response.defenderMaxHp
            appendLine("${response.minDamage}–${response.maxDamage} of $hp HP (${"%.1f".format(response.minDamage * 100.0 / hp)}–${"%.1f".format(response.maxDamage * 100.0 / hp)}%)")
            if (response.koChance.isNotBlank()) appendLine(response.koChance)
            if (response.description.isNotBlank()) appendLine(response.description)
            appendLine("Speed ${response.attackerSpeed} vs ${response.defenderSpeed}")
            val assumed = (notes + response.assumptions).distinct()
            if (assumed.isNotEmpty()) append("\nAssumed:\n" + assumed.joinToString("\n") { "• $it" })
        }.trim()
    }

    // ---- Edits --------------------------------------------------------------------------------

    private fun updateSpeed(edit: (SpeedConditions) -> SpeedConditions) = session.state.update { it.copy(speed = edit(it.speed)) }
    private fun updateCalc(edit: (CalcSelection) -> CalcSelection) = session.state.update { it.copy(calc = edit(it.calc)) }

    /** Changes a slot only if it still holds [expected]; a dialog can outlive the slot it was opened for. */
    private fun replaceSlot(side: ChampionsSideId, index: Int, expected: ChampionsTeamSlot?, slot: ChampionsTeamSlot?) {
        session.state.update { state ->
            val team = state.team(side)
            if (team.slots[index] == expected) state.withTeam(side, team.with(index, slot), state.notices) else state
        }
    }

    private fun confirmRemove(side: ChampionsSideId, index: Int, slot: ChampionsTeamSlot, name: String) {
        DualDexComponents.confirm(context, "Remove $name?", "Its moves and Stat Points are discarded.", "Remove", owner = this) {
            replaceSlot(side, index, slot, null)
        }
    }

    private fun chooseMega(side: ChampionsSideId, index: Int, slot: ChampionsTeamSlot, forms: List<DexSpecies>) {
        when {
            slot.megaForm != null -> replaceSlot(side, index, slot, slot.withMega(null))
            forms.size == 1 -> replaceSlot(side, index, slot, slot.withMega(forms.first()))
            else -> choose("Mega Evolution", forms, null, { it?.name.orEmpty() }) { form -> replaceSlot(side, index, slot, slot.withMega(form)) }
        }
    }

    private fun copyPaste(side: ChampionsSideId) {
        val paste = ChampionsTeamTransfer.export(session.state.value.team(side))
            ?: return toast(if (session.state.value.team(side).members.isEmpty()) "${side.label} is empty" else "A name in this team cannot be written as a Pokepaste")
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Pokepaste", paste))
        toast("Pokepaste copied")
    }

    private fun showImport(side: ChampionsSideId) {
        val input = DualDexComponents.styledInput(context, "Paste a Showdown / Pokepaste team").apply {
            contentDescription = "Pokepaste text"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 6
            maxLines = 12
            gravity = Gravity.TOP
        }
        val message = text("Replaces all of ${side.label}.", secondary = true)
        val form = dialogForm(message, input)
        showForm("Import into ${side.label}", form, "Import") {
            when (val result = ChampionsTeamTransfer.import(input.text.toString())) {
                is TeamImportResult.Rejected -> {
                    showProblems(message, result.problems)
                    false
                }
                is TeamImportResult.Imported -> {
                    session.state.update { it.withTeam(side, result.team, result.notices) }
                    true
                }
            }
        }
    }

    private fun showEditor(side: ChampionsSideId, index: Int) {
        val existing = session.state.value.team(side).slots[index]
        val initial = ChampionsSlotForm.of(existing)
        fun field(label: String, value: String, number: Boolean = false) = DualDexComponents.styledInput(context, label).apply {
            contentDescription = label
            inputType = if (number) InputType.TYPE_CLASS_NUMBER else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
            setText(value)
        }
        val species = field("Species", initial.species)
        val item = field("Item", initial.item)
        val ability = field("Ability", initial.ability)
        val moves = initial.moves.mapIndexed { i, move -> field("Move ${i + 1}", move) }
        val points = BattleStat.values().associateWith { field("${it.label} SP (0-${ChampionsSpSpread.MAX_PER_STAT})", initial.sps.getValue(it), number = true) }
        var nature = initial.nature
        val budget = text("")
        val message = text("", color = DualDexTheme.Color.warning).apply { accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
        fun read() = ChampionsSlotForm(
            species.text.toString(), item.text.toString(), ability.text.toString(), nature, moves.map { it.text.toString() }, points.mapValues { it.value.text.toString() }
        )
        fun showBudget() {
            val used = read().usedPoints
            budget.text = "SP $used/${ChampionsSpSpread.MAX_TOTAL_SP}"
            budget.setTextColor(if (used > ChampionsSpSpread.MAX_TOTAL_SP) DualDexTheme.Color.danger else DualDexTheme.Color.textPrimary)
            budget.contentDescription = "$used of ${ChampionsSpSpread.MAX_TOTAL_SP} Stat Points used"
        }
        points.values.forEach { it.onTextChanged(::showBudget) }
        showBudget()
        lateinit var natureButton: TextView
        natureButton = button("Nature: $nature", "Nature: $nature. Change") {
            choose("Nature", NatureTable.getAll(), NatureTable.getAll().firstOrNull { it.name == nature }, { it?.formattedDescription.orEmpty() }) { choice ->
                nature = checkNotNull(choice).name
                natureButton.text = "Nature: $nature"
                natureButton.contentDescription = "Nature: $nature. Change"
            }
        }
        val form = dialogForm(message, species, item, ability, natureButton, *moves.toTypedArray(), budget, *points.values.toTypedArray())
        showForm("${side.label}, slot ${index + 1}", form, "Save") {
            val edited = read()
            val slot = edited.applyTo(existing)
            if (slot == null) showProblems(message, edited.problems()) else replaceSlot(side, index, existing, slot)
            slot != null
        }
    }

    // ---- Dialogs ------------------------------------------------------------------------------

    /** Keeps the dialog, and what was typed, open until [onSubmit] returns true. */
    private fun showForm(title: String, form: View, action: String, onSubmit: () -> Boolean) {
        val dialog = DualDexComponents.showDialog(
            AlertDialog.Builder(context).setTitle(title).setView(form).setNegativeButton("Cancel", null).setPositiveButton(action, null),
            owner = this
        )
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener { if (onSubmit()) dialog.dismiss() }
    }

    private fun dialogForm(vararg views: View): View {
        val list = LinearLayout(context).apply {
            orientation = VERTICAL
            val inset = context.dp(DualDexTheme.Spacing.section)
            setPadding(inset, inset, inset, inset)
            views.forEach { addView(it, block()) }
        }
        return ScrollView(context).apply {
            setBackgroundColor(DualDexTheme.Color.surface)
            addView(list)
            DualDexComponents.keepFocusedFieldVisibleOnShrink(this)
        }
    }

    private fun showProblems(message: TextView, problems: List<String>) {
        message.setTextColor(DualDexTheme.Color.warning)
        message.text = problems.joinToString("\n")
        message.requestRectangleOnScreen(android.graphics.Rect(0, 0, message.width, message.height), false)
    }

    private fun <T> choose(title: String, choices: List<T>, current: T, label: (T) -> String, onSelected: (T) -> Unit) =
        DualDexComponents.showChoicePicker(this, title, choices, current, label, onSelected)

    private fun pickMember(title: String, members: List<ResolvedMember>, current: ResolvedMember?, onSelected: (ResolvedMember) -> Unit) {
        if (members.isEmpty()) return toast("That side is empty; add Pokémon in the Team or Preview tab")
        choose(title, members, current, { it?.name.orEmpty() }) { onSelected(checkNotNull(it)) }
    }

    // ---- Small views --------------------------------------------------------------------------

    private fun card(title: String, fill: LinearLayout.() -> Unit) {
        content.addView(DualDexComponents.surfaceCard(context).apply {
            addView(DualDexComponents.sectionTitle(context, title))
            fill()
        }, block())
    }

    private fun block() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = context.dp(DualDexTheme.Spacing.compact) }

    private fun text(value: String, secondary: Boolean = false, bold: Boolean = false, color: Int? = null) = TextView(context).apply {
        text = value
        textSize = if (secondary) DualDexTheme.Type.meta else DualDexTheme.Type.body
        setTextColor(color ?: if (secondary) DualDexTheme.Color.textSecondary else DualDexTheme.Color.textPrimary)
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
    }

    /** [mark] repeats in words what the colour says. */
    private fun typeRow(type: String, detail: String, color: Int, mark: String?): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        addView(text(type, bold = true, color = color), LayoutParams(context.dp(TYPE_COLUMN_DP), LayoutParams.WRAP_CONTENT))
        addView(text(if (mark == null) detail else "$detail · $mark", color = color), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        contentDescription = "$type: $detail${mark?.let { ", $it" }.orEmpty()}"
        // Read as one line; the two texts are only its layout.
        isFocusable = true
        for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Smallest shared button that still has a 48 dp target. [tag] identifies it across rebuilds. */
    private fun button(label: String, description: String, tag: String = description, onClick: () -> Unit): TextView =
        DualDexComponents.smallButton(context, label, onClick = onClick).apply {
            contentDescription = description
            this.tag = tag
        }

    private fun toggle(label: String, description: String, isOn: Boolean, onClick: () -> Unit): TextView =
        button(if (isOn) "✓ $label" else label, "$description, ${if (isOn) "on" else "off"}", tag = description, onClick = onClick).apply {
            isSelected = isOn
        }

    private fun row(vararg views: View): View = LinearLayout(context).apply {
        orientation = HORIZONTAL
        views.forEachIndexed { index, view ->
            addView(view, LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { if (index > 0) marginStart = context.dp(DualDexTheme.Spacing.tight) })
        }
    }

    private fun EditText.onTextChanged(action: () -> Unit) = addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(text: Editable?) = action()
    })

    private fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()

    private companion object {
        const val SHOWN_PLANS = 5
        const val MATRIX_CELL_DP = 96
        const val TYPE_COLUMN_DP = 96
    }
}
