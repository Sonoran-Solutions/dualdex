package com.dualdex.companion.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.view.View
import android.view.Gravity
import android.widget.*
import com.dualdex.battle.BattleCalcHandoff
import com.dualdex.battle.BattleWhatIf
import com.dualdex.battle.StatStages
import com.dualdex.calculator.*
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

class CalcTabScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

    private val liveBadgeView: TextView
    private val resultTextView: TextView
    private val movesContainer: LinearLayout
    private val partySelectorContainer: LinearLayout
    private val attackerHeaderView: TextView
    private val attackerStatView: TextView
    private val defenderHeaderView: TextView
    private val defenderStatView: TextView
    private val defenderAutoInput: AutoCompleteTextView
    private val fieldStatusNoteView: TextView
    private val weatherButton: TextView
    private var weatherDialog: android.app.AlertDialog? = null
    private val critCheckBox: CheckBox
    private val screensCheckBox: CheckBox

    private val weatherOptions = listOf("None", "Sun", "Rain", "Sand", "Hail")
    private var selectedDefenderSpecies = "Skarmory"
    private var selectedMoveName = "Rock Slide"
    private var manualWeather: String? = null
    private var isCrit: Boolean = false
    private var manualHasScreens: Boolean = false
    private var suppressFieldControlListeners: Boolean = false

    private var viewScope: CoroutineScope? = null

    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val standard = context.dp(DualDexTheme.Spacing.standard)
    private val touchTarget = context.dp(DualDexTheme.Spacing.touchTarget)
    private val lineSpacing = context.dp(2).toFloat()

    /** Set while the tab works on a battle handed over by "What-If → Calc"; null in normal use. */
    private var whatIf: BattleWhatIf? = null
    private var renderedWhatIf: List<Any?>? = null
    private val whatIfCard: LinearLayout
    private val whatIfText: TextView
    private val whatIfStages: ChipFlowLayout
    private lateinit var defenderSearchLabel: TextView

    private var doublesTargetsKey = emptyList<Int>()
    private val doublesTargetSelector = ChipFlowLayout(context, hGap = compact, vGap = tight)

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(compact, compact, compact, compact)

        val scroll = ScrollView(context).apply { isVerticalScrollBarEnabled = true }
        val content = LinearLayout(context).apply { orientation = VERTICAL }
        scroll.addView(content)
        content.addView(doublesTargetSelector)
        addView(scroll)

        // Title Header with Live Battle Badge
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, compact)
        }
        val titleView = TextView(context).apply {
            text = "⚔️ Damage Calculator"
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = 20f
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f)
        }
        titleRow.addView(titleView)

        liveBadgeView = TextView(context).apply {
            text = "Ready"
            setTextColor(DualDexTheme.Color.success)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(compact, tight, compact, tight)
            background = badgeBackground(DualDexTheme.Color.success)
        }
        titleRow.addView(liveBadgeView)
        content.addView(titleRow)

        whatIfText = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = 12f
        }
        whatIfStages = ChipFlowLayout(context, hGap = compact, vGap = tight)
        whatIfCard = createCardLayout().apply {
            visibility = View.GONE
            addView(DualDexComponents.sectionTitle(context, "What-If from battle"))
            addView(whatIfText)
            addView(whatIfStages, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = tight })
            addView(DualDexComponents.secondaryButton(context, "Exit What-If") {
                viewModel.clearBattleCalcHandoff()
                refreshUI()
            }, LayoutParams(LayoutParams.WRAP_CONTENT, touchTarget).apply { topMargin = compact })
        }
        content.addView(whatIfCard)

        // Attacker & Defender Header Card
        val matchupCard = createCardLayout().apply {
            val partySwitchLabel = TextView(context).apply {
                text = "Switch Attacker from Party:"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = 12f
                setPadding(0, 0, 0, tight)
            }
            addView(partySwitchLabel)

            val partyScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                setPadding(0, 0, 0, compact)
            }
            partySelectorContainer = LinearLayout(context).apply {
                orientation = HORIZONTAL
            }
            partyScroll.addView(partySelectorContainer)
            addView(partyScroll)

            attackerHeaderView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.accent)
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
            }
            attackerStatView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = 11.5f
                setLineSpacing(lineSpacing, 1f)
                setPadding(0, tight / 2, 0, compact)
            }
            defenderHeaderView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.danger)
                textSize = 15.5f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, tight, 0, tight / 2)
            }
            defenderStatView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = 11.5f
                setLineSpacing(lineSpacing, 1f)
                setPadding(0, tight / 2, 0, compact)
            }
            addView(attackerHeaderView)
            addView(attackerStatView)
            addView(defenderHeaderView)
            addView(defenderStatView)

            // Defender Autocomplete Search Input
            defenderSearchLabel = TextView(context).apply {
                text = "Target Pokemon Search / Autocomplete:"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = 12f
                setPadding(0, tight, 0, tight)
            }
            addView(defenderSearchLabel)

            val speciesSuggestions = listOf(
                "Bulbasaur", "Ivysaur", "Venusaur", "Charmander", "Charmeleon", "Charizard",
                "Squirtle", "Wartortle", "Blastoise", "Pikachu", "Raichu", "Gengar", "Gyarados",
                "Lapras", "Snorlax", "Dragonite", "Mewtwo", "Treecko", "Grovyle", "Sceptile",
                "Torchic", "Combusken", "Blaziken", "Mudkip", "Marshtomp", "Swampert",
                "Gardevoir", "Sableye", "Aggron", "Flygon", "Salamence", "Metagross", "Rayquaza",
                "Skarmory", "Lichtoise", "Spectrasaur", "Phantomander"
            )

            val adapter = ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, speciesSuggestions)
            defenderAutoInput = AutoCompleteTextView(context).apply {
                hint = "Type defender species (e.g. Blaziken)"
                setHintTextColor(DualDexTheme.Color.textSecondary)
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 14f
                setAdapter(adapter)
                threshold = 1
                minHeight = touchTarget
                minimumHeight = touchTarget
                gravity = Gravity.CENTER_VERTICAL
                background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = false)
                setPadding(standard, 0, standard, 0)
                setOnItemClickListener { _, _, position, _ ->
                    val chosen = adapter.getItem(position) ?: return@setOnItemClickListener
                    selectedDefenderSpecies = chosen
                    recalculate()
                }
                // The IME shrinks the companion pane after focus lands; keep the field on screen.
                setOnFocusChangeListener { _, hasFocus -> if (hasFocus) revealDefenderInput() }
            }
            addView(defenderAutoInput, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        content.addView(matchupCard)
        scroll.addOnLayoutChangeListener { _, _, top, _, bottom, _, oldTop, _, oldBottom ->
            if (bottom - top < oldBottom - oldTop && defenderAutoInput.hasFocus()) revealDefenderInput()
        }

        // Field Conditions Card (Weather, Screens, Crits)
        val fieldCard = createCardLayout().apply {
            val fieldLabel = TextView(context).apply {
                text = "Field Conditions & Modifiers"
                setTextColor(DualDexTheme.Color.success)
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, tight)
            }
            addView(fieldLabel)

            // In an active observed battle the live weather and defender-side screens are read
            // from the running game via CalcLiveFieldResolver and lock these controls to "Live
            // (auto)". Out of battle or when inspecting a bench/PC Box mon, manual selections
            // are restored cleanly.
            fieldStatusNoteView = TextView(context).apply {
                text = CalcLiveFieldResolver.MANUAL_FIELD_NOTE
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = 11f
                setLineSpacing(lineSpacing, 1f)
                setPadding(0, 0, 0, tight)
            }
            addView(fieldStatusNoteView)

            val row1 = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            val weatherLabel = TextView(context).apply {
                text = "Weather: "
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 13f
            }
            row1.addView(weatherLabel)

            // A dialog, not a Spinner: a Spinner popup can lose its anchor or focus inside the
            // modal side sheet and the Display 1 presentation, and never enters the DIALOG
            // input-ownership state.
            weatherButton = DualDexComponents.secondaryButton(context, "") { showWeatherPicker() }
            row1.addView(weatherButton, LayoutParams(LayoutParams.WRAP_CONTENT, touchTarget))
            addView(row1)
            updateWeatherButton(null, liveControlled = false)

            // Wraps the second checkbox under the first when a 320 dp rail cannot hold both.
            val row2 = ChipFlowLayout(context, hGap = standard, vGap = 0)

            critCheckBox = CheckBox(context).apply {
                text = "Critical Hit"
                styleCheckBox(this)
                setOnCheckedChangeListener { _, checked ->
                    isCrit = checked
                    recalculate()
                }
            }
            row2.addView(critCheckBox)

            screensCheckBox = CheckBox(context).apply {
                text = CalcLiveFieldResolver.MANUAL_SCREENS_LABEL
                styleCheckBox(this)
                setOnCheckedChangeListener { buttonView, checked ->
                    if (suppressFieldControlListeners || !buttonView.isEnabled) return@setOnCheckedChangeListener
                    if (whatIf != null) {
                        editWhatIf { it.copy(isReflect = checked, isLightScreen = checked) }
                        return@setOnCheckedChangeListener
                    }
                    if (manualHasScreens != checked) {
                        manualHasScreens = checked
                        recalculate()
                    }
                }
            }
            row2.addView(screensCheckBox)
            addView(row2)
        }
        content.addView(fieldCard)

        // Moves Selection Card
        val movesCard = createCardLayout().apply {
            val movesTitle = TextView(context).apply {
                text = "Attacker Moves"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 15f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, compact)
            }
            addView(movesTitle)

            movesContainer = LinearLayout(context).apply {
                orientation = VERTICAL
            }
            addView(movesContainer)
        }
        content.addView(movesCard)

        // Result Card
        val resultCard = createCardLayout().apply {
            val resTitle = TextView(context).apply {
                text = "Damage Calculation Result"
                setTextColor(DualDexTheme.Color.warning)
                textSize = 16f
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, compact)
            }
            addView(resTitle)

            resultTextView = TextView(context).apply {
                text = "Select a move above to run calculation."
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 14f
                setLineSpacing(lineSpacing, 1f)
            }
            addView(resultTextView)
        }
        content.addView(resultCard)

        refreshUI()
    }

    private fun badgeBackground(color: Int): Drawable = DualDexComponents.roundedDrawable(
        context, DualDexTheme.Color.elevatedSurface, DualDexTheme.Radius.pill, color
    )

    /** Party/PC attacker chip: selected plate with an accent outline, otherwise a quiet control. */
    private fun chipBackground(selected: Boolean): Drawable = DualDexComponents.roundedDrawable(
        context,
        if (selected) DualDexTheme.Color.surfaceSelected else DualDexTheme.Color.elevatedSurface,
        DualDexTheme.Radius.control,
        if (selected) DualDexTheme.Color.accent else DualDexTheme.Color.border
    )

    private fun styleCheckBox(box: CheckBox) {
        box.setTextColor(DualDexTheme.Color.textPrimary)
        box.textSize = 13f
        box.minHeight = touchTarget
        box.minimumHeight = touchTarget
        box.buttonTintList = ColorStateList.valueOf(DualDexTheme.Color.accent)
    }

    private fun revealDefenderInput() {
        val input = defenderAutoInput
        input.post {
            if (input.isAttachedToWindow && input.hasFocus()) {
                input.requestRectangleOnScreen(Rect(0, 0, input.width, input.height), false)
            }
        }
    }

    private fun updateWeatherButton(displayedWeather: String?, liveControlled: Boolean) {
        val label = displayedWeather ?: "Clear"
        val text = "$label ▾"
        if (weatherButton.text.toString() != text) weatherButton.text = text
        weatherButton.isEnabled = !liveControlled
        weatherButton.contentDescription =
            if (liveControlled) "Weather: $label, set by the live battle" else "Weather: $label. Tap to change"
    }

    private fun showWeatherPicker() {
        if (!weatherButton.isEnabled || weatherDialog != null) return
        val labels = weatherOptions.map { if (it == "None") "Clear" else it }.toTypedArray()
        val current = whatIf.let { if (it != null) it.weather else manualWeather }
        val checked = weatherOptions.indexOf(current ?: "None").coerceAtLeast(0)
        weatherDialog = DualDexComponents.showDialog(
            android.app.AlertDialog.Builder(context)
                .setTitle("Weather")
                .setSingleChoiceItems(labels, checked) { dialog, position ->
                    dialog.dismiss()
                    // A live battle may have locked the control while the picker was open.
                    if (!weatherButton.isEnabled) return@setSingleChoiceItems
                    val chosen = if (position == 0) null else weatherOptions[position]
                    if (whatIf != null) {
                        editWhatIf { it.copy(weather = chosen) }
                    } else if (manualWeather != chosen) {
                        manualWeather = chosen
                        recalculate()
                    }
                }
                .setNegativeButton("Cancel", null),
            owner = this,
            onDismiss = { weatherDialog = null }
        )
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
        viewScope = scope

        scope.launch {
            viewModel.enemyParty.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.isInBattle.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.battlePresence.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.activeProfile.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.activeRomIdentity.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.runtimeRomTrust.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.playerParty.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.selectedMemberIndex.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.activeEnemyMemberIndex.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.challengeSettings.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.playerBattlerState.collectLatest {
                refreshUI()
            }
        }
        scope.launch { viewModel.hnsBattlers.collectLatest { refreshUI() } }
        scope.launch { viewModel.selectedHnsEnemyBattler.collectLatest { refreshUI() } }
        scope.launch {
            viewModel.enemyBattlerState.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.livePlayerBattler.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.liveEnemyBattler.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.playerStatStages.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.enemyStatStages.collectLatest {
                refreshUI()
            }
        }
        scope.launch {
            viewModel.pcBoxCalcAttacker.collectLatest {
                refreshUI()
            }
        }
        scope.launch { viewModel.battleCalcHandoff.collectLatest { refreshUI() } }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
    }

    fun refreshUI() {
        val payload = viewModel.battleCalcHandoff.value
        if (payload !== whatIf?.payload) {
            whatIf = payload?.let { BattleWhatIf(it) }
            renderedWhatIf = null
        }
        val inWhatIf = whatIf != null
        whatIfCard.visibility = if (inWhatIf) View.VISIBLE else View.GONE
        defenderSearchLabel.visibility = if (inWhatIf) View.GONE else View.VISIBLE
        defenderAutoInput.visibility = defenderSearchLabel.visibility
        whatIf?.let {
            renderWhatIf(it)
            return
        }

        val dataPack = viewModel.activeGameDataPack
        val party = viewModel.playerParty.value
        val opponents = viewModel.hnsBattlers.value.filter { o ->
            o.state.doubles?.battlers?.getOrNull(o.state.battlerIndex ?: -1)?.let {
                it.position and 1 == 1 && o.state.doubles.alive(it.index)
            } == true
        }
        doublesTargetSelector.visibility = if (opponents.isEmpty()) View.GONE else View.VISIBLE
        val targetsKey = opponents.flatMap { listOf(it.state.battlerIndex!!, it.state.speciesId!!) } +
            listOf(viewModel.selectedHnsEnemyBattler.value ?: -1)
        if (targetsKey != doublesTargetsKey) {
            doublesTargetsKey = targetsKey
            doublesTargetSelector.removeAllViews()
            opponents.forEach { o ->
                val index = o.state.battlerIndex!!
                doublesTargetSelector.addView(DualDexComponents.secondaryButton(
                    context, "Target: ${dataPack.resolveSpeciesByRomSpeciesId(o.state.speciesId!!).name}"
                ) { viewModel.selectHnsEnemyBattler(index) }.apply {
                    isSelected = viewModel.selectedHnsEnemyBattler.value == index
                })
            }
        }
        val selectedIdx = viewModel.selectedMemberIndex.value
        val boxedSlot = viewModel.pcBoxCalcAttacker.value?.takeIf { it.canSendToCalc }
        val attacker = if (boxedSlot != null) boxedSlot.pokemon else if (party.isNotEmpty() && selectedIdx in party.indices) party[selectedIdx] else null

        val enemyParty = viewModel.enemyParty.value
        val inBattle = viewModel.isInBattle.value

        if (inBattle) {
            liveBadgeView.text = "⚔️ LIVE BATTLE"
            liveBadgeView.setTextColor(DualDexTheme.Color.danger)
            liveBadgeView.background = badgeBackground(DualDexTheme.Color.danger)
        } else {
            liveBadgeView.text = "Ready"
            liveBadgeView.setTextColor(DualDexTheme.Color.success)
            liveBadgeView.background = badgeBackground(DualDexTheme.Color.success)
        }

        // 1. Populate party member chips for instant attacker switching directly in Calc
        partySelectorContainer.removeAllViews()
        if (boxedSlot != null && boxedSlot.pokemon != null) {
            val boxChip = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = touchTarget
                setPadding(compact, tight, compact, tight)
                background = chipBackground(selected = true)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    viewModel.clearPcBoxCalcAttacker()
                    refreshUI()
                }
            }
            val boxSpecies = boxedSlot.nationalDex?.let { SpeciesDatabase.get(it).name } ?: "Species #${boxedSlot.pokemon.species}"
            val boxLabel = if (boxedSlot.pokemon.nickname.isNotBlank()) boxedSlot.pokemon.nickname else boxSpecies
            boxChip.addView(TextView(context).apply {
                text = "PC: $boxLabel (Est. Lv.${boxedSlot.estimatedLevel ?: "?"})"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
            })
            boxChip.addView(TextView(context).apply {
                text = "Tap to clear"
                setTextColor(DualDexTheme.Color.accent)
                textSize = 10.5f
            })
            partySelectorContainer.addView(boxChip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = compact
            })
        }
        if (party.isNotEmpty()) {
            party.forEachIndexed { idx, mon ->
                val isSelected = (boxedSlot == null && idx == selectedIdx)
                val monName = if (mon.nickname.isNotBlank()) mon.nickname else dataPack.resolveSpeciesByRomSpeciesId(mon.species).name
                addAttackerChip(
                    title = "$monName (Lv.${mon.level})",
                    detail = "${mon.currentHp}/${mon.maxHp} HP",
                    detailColor = if (mon.maxHp <= 0) DualDexTheme.Color.textDisabled
                    else DualDexComponents.hpColor(mon.currentHp, mon.maxHp),
                    selected = isSelected
                ) {
                    viewModel.clearPcBoxCalcAttacker()
                    viewModel.selectMember(idx)
                    refreshUI()
                }
            }
        }

        // 2. Auto-populate defender from opponent memory read if in battle.
        // The slot is only honoured when the native resolution names one, so a doubles battle, an
        // unresolved transition or an unreadable battle never auto-fills a guessed defender.
        val chosenDoublesEnemy = viewModel.selectedHnsEnemyObservation()
        val observedEnemy = if (inBattle && (viewModel.activeEnemyResolution.value.hasResolvedSlot || chosenDoublesEnemy != null)) {
            enemyParty.getOrNull(chosenDoublesEnemy?.state?.partySlot ?: viewModel.activeEnemyMemberIndex.value)
        } else null
        if (observedEnemy != null) {
            val enemyMon = observedEnemy
            val speciesName = dataPack.resolveSpeciesByRomSpeciesId(enemyMon.species).name
            selectedDefenderSpecies = speciesName
            if (defenderAutoInput.text.toString() != selectedDefenderSpecies) {
                defenderAutoInput.setText(selectedDefenderSpecies, false)
            }
            defenderHeaderView.text = "🔴 Defender (Opponent In-Battle): $selectedDefenderSpecies (Lv. ${enemyMon.level})"
            defenderStatView.text = "📊 Live Opponent Stats:\n" +
                    "   IVs: HP ${enemyMon.hpIv} | Atk ${enemyMon.attackIv} | Def ${enemyMon.defenseIv} | SpA ${enemyMon.spAttackIv} | SpD ${enemyMon.spDefenseIv} | Spe ${enemyMon.speedIv}\n" +
                    "   EVs: HP ${enemyMon.hpEv} | Atk ${enemyMon.attackEv} | Def ${enemyMon.defenseEv} | SpA ${enemyMon.spAttackEv} | SpD ${enemyMon.spDefenseEv} | Spe ${enemyMon.speedEv}\n" +
                    "   HP: ${enemyMon.currentHp}/${enemyMon.maxHp} | Nature: ${enemyMon.natureName}"
        } else {
            defenderHeaderView.text = "🔴 Defender: $selectedDefenderSpecies (Lv. 50)"
            defenderStatView.text = "Target standard benchmark (Type above to search)"
        }

        val atkSpeciesName = boxedSlot?.nationalDex?.let { SpeciesDatabase.get(it).name }
            ?: attacker?.let { dataPack.resolveSpeciesByRomSpeciesId(it.species).name }
        val atkName = attacker?.let {
            val sp = atkSpeciesName ?: dataPack.resolveSpeciesByRomSpeciesId(it.species).name
            if (it.nickname.isNotBlank()) "${it.nickname} ($sp)" else sp
        } ?: "Salamence"
        val atkLevel = boxedSlot?.estimatedLevel ?: attacker?.level ?: 50

        attackerHeaderView.text = if (boxedSlot != null) {
            "🔵 Attacker (PC Box): $atkName (Est. Lv. $atkLevel)"
        } else {
            "🔵 Attacker: $atkName (Lv. $atkLevel)"
        }
        if (attacker != null && boxedSlot != null) {
            attackerStatView.text = "📦 PC Box Attacker (Hypothetical):\n" +
                    "   IVs: HP ${attacker.hpIv} | Atk ${attacker.attackIv} | Def ${attacker.defenseIv} | SpA ${attacker.spAttackIv} | SpD ${attacker.spDefenseIv} | Spe ${attacker.speedIv}\n" +
                    "   EVs: HP ${attacker.hpEv} | Atk ${attacker.attackEv} | Def ${attacker.defenseEv} | SpA ${attacker.spAttackEv} | SpD ${attacker.spDefenseEv} | Spe ${attacker.speedEv}\n" +
                    "   Ability: ${boxedSlot.abilityName ?: "Unknown"} | Nature: ${attacker.natureName}"
        } else if (attacker != null) {
            attackerStatView.text = if (attacker.ivsEvsKnown) {
                "📊 Party Attacker Stats:\n" +
                        "   IVs: HP ${attacker.hpIv} | Atk ${attacker.attackIv} | Def ${attacker.defenseIv} | SpA ${attacker.spAttackIv} | SpD ${attacker.spDefenseIv} | Spe ${attacker.speedIv}\n" +
                        "   EVs: HP ${attacker.hpEv} | Atk ${attacker.attackEv} | Def ${attacker.defenseEv} | SpA ${attacker.spAttackEv} | SpD ${attacker.spDefenseEv} | Spe ${attacker.speedEv}\n" +
                        "   HP: ${attacker.currentHp}/${attacker.maxHp} | Nature: ${attacker.natureName}"
            } else {
                "📊 Party Attacker Stats:\n" +
                        "   IVs / EVs: Unavailable for this profile\n" +
                        "   HP: ${attacker.currentHp}/${attacker.maxHp} | Nature: ${attacker.natureName}"
            }
        } else {
            attackerStatView.text = "Standard benchmark attacker"
        }

        // 3. Attacker Moves (scrollable with power/type indicators; prefers live gBattleMons.moves[4]
        // when inspecting the active non-H&S battler so Transform/Mimic moves stay in sync with
        // CalcRequestBoundary's liveMoveIds check).
        val activeProfileForMoves = viewModel.activeProfile.value
        val isExactHnsForMoves =
            CalcCapabilityPolicy.capabilityFor(activeProfileForMoves)?.ruleset == CalcRuleset.HNS_2_0_5
        val moveIds = resolveDisplayedMoveIds(
            inBattle = inBattle,
            isExactHns = isExactHnsForMoves,
            isPcBoxHypothetical = boxedSlot != null,
            selectedPartySlot = selectedIdx,
            attackerMoves = attacker?.moves,
            livePlayerBattler = viewModel.livePlayerBattler.value
        )
        val availableMoves = mutableListOf<MoveInfo>()
        val hasLiveMoves = moveIds.isNotEmpty()
        moveIds.forEach { mId ->
            availableMoves.add(dataPack.resolveMove(mId))
        }
        if (availableMoves.isEmpty()) {
            listOf("Rock Slide", "Earthquake", "Flamethrower", "Hydro Pump").forEach {
                (dataPack.getMoveByName(it) ?: MoveDatabase.getByName(it))?.let { m -> availableMoves.add(m) }
            }
        }
        renderMoves(availableMoves, hasLiveMoves, dataPack)
        recalculate()
    }

    private fun addAttackerChip(
        title: String, detail: String, detailColor: Int, selected: Boolean, onSelect: () -> Unit
    ) {
        val chip = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            minimumHeight = touchTarget
            setPadding(compact, tight, compact, tight)
            background = chipBackground(selected)
            isClickable = true
            isFocusable = true
            setOnClickListener { onSelect() }
        }
        chip.addView(TextView(context).apply {
            text = title
            setTextColor(if (selected) DualDexTheme.Color.textPrimary else DualDexTheme.Color.textSecondary)
            textSize = 12f
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        })
        chip.addView(TextView(context).apply {
            text = detail
            setTextColor(detailColor)
            textSize = 10.5f
        })
        partySelectorContainer.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = compact
        })
    }

    private fun renderMoves(availableMoves: List<MoveInfo>, hasLiveMoves: Boolean, dataPack: GameDataPack) {
        movesContainer.removeAllViews()
        if ((selectedMoveName.isEmpty() || availableMoves.none { it.name == selectedMoveName }) && availableMoves.isNotEmpty()) {
            selectedMoveName = availableMoves[0].name
        }
        val movesScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val btnRow = LinearLayout(context).apply { orientation = HORIZONTAL }
        availableMoves.forEach { moveInfo ->
            val isSelected = (moveInfo.name == selectedMoveName)
            val isUnmappedLiveMove = hasLiveMoves && !dataPack.allowGlobalFallback && dataPack.getMove(moveInfo.id) == null
            val moveBtn = LinearLayout(context).apply {
                orientation = VERTICAL
                gravity = Gravity.CENTER
                minimumHeight = touchTarget
                setPadding(standard, tight, standard, tight)
                background = DualDexComponents.roundedDrawable(
                    context,
                    if (isSelected) DualDexTheme.Color.accent else DualDexTheme.Color.elevatedSurface,
                    DualDexTheme.Radius.control,
                    if (isSelected) DualDexTheme.Color.textPrimary else DualDexTheme.Color.border
                )
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectedMoveName = moveInfo.name
                    refreshUI()
                }
            }
            val titleView = TextView(context).apply {
                text = moveInfo.name
                textSize = 13f
                setTextColor(if (isSelected) DualDexTheme.Color.onAccent else DualDexTheme.Color.textPrimary)
                typeface = Typeface.DEFAULT_BOLD
            }
            val subtitleView = TextView(context).apply {
                text = if (isUnmappedLiveMove) {
                    "Unmapped move"
                } else {
                    "${moveInfo.type.displayName} • ${if (moveInfo.power > 0) "${moveInfo.powerDisplay} Pwr" else "Status"}"
                }
                textSize = 10.5f
                setTextColor(if (isSelected) DualDexTheme.Color.onAccent else DualDexTheme.Color.textSecondary)
            }
            moveBtn.addView(titleView)
            moveBtn.addView(subtitleView)

            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = compact
                bottomMargin = tight
            }
            btnRow.addView(moveBtn, lp)
        }
        movesScroll.addView(btnRow)
        movesContainer.addView(movesScroll)
    }

    private fun editWhatIf(edit: (BattleWhatIf) -> BattleWhatIf) {
        whatIf = whatIf?.let(edit)
        refreshUI()
    }

    /**
     * Shows the handed-over battle. The snapshot is immutable, so live polling only gets past the
     * key check when something the result depends on really changed.
     */
    private fun renderWhatIf(scenario: BattleWhatIf) {
        val key = listOf(
            scenario, selectedMoveName, isCrit, viewModel.runtimeRomTrust.value, viewModel.challengeSettings.value
        )
        if (key == renderedWhatIf) return

        val payload = scenario.payload
        val foe = payload.foe
        val pack = payload.dataPack
        doublesTargetSelector.visibility = View.GONE
        liveBadgeView.text = "What-If"
        liveBadgeView.setTextColor(DualDexTheme.Color.warning)
        liveBadgeView.background = badgeBackground(DualDexTheme.Color.warning)
        whatIfText.text = "Snapshot of the battle. Changes here don't affect the game.\n" +
            scenario.assumptions().joinToString("\n") { "• $it" }

        whatIfStages.removeAllViews()
        val mine = scenario.attackerStages
        val theirs = scenario.defenderStages
        addStageStepper("Your Atk", mine.atk) { v -> editWhatIf { it.copy(attackerStages = it.attackerStages.copy(atk = v)) } }
        addStageStepper("Your SpA", mine.spa) { v -> editWhatIf { it.copy(attackerStages = it.attackerStages.copy(spa = v)) } }
        addStageStepper("Foe Def", theirs.def) { v -> editWhatIf { it.copy(defenderStages = it.defenderStages.copy(def = v)) } }
        addStageStepper("Foe SpD", theirs.spd) { v -> editWhatIf { it.copy(defenderStages = it.defenderStages.copy(spd = v)) } }

        partySelectorContainer.removeAllViews()
        payload.attackers.forEach { member ->
            addAttackerChip(
                title = "${member.displayName} (Lv.${member.participant.level})",
                detail = if (member.partySlot == payload.activeSlot) "In battle" else "Bench",
                detailColor = DualDexTheme.Color.textSecondary,
                selected = member.partySlot == scenario.attackerSlot
            ) { editWhatIf { it.withAttacker(member.partySlot) } }
        }

        val attacker = scenario.attacker.participant
        attackerHeaderView.text = "🔵 Attacker: ${scenario.attacker.displayName} (Lv. ${attacker.level})"
        attackerStatView.text = "${attacker.species} · ${attacker.nature ?: "Nature unknown"} · " +
            "${attacker.item ?: "No item applied"} · " +
            (attacker.ability?.takeUnless { it == BattleCalcHandoff.NEUTRAL_ABILITY } ?: "No ability applied")
        defenderHeaderView.text = "🔴 Defender: ${foe.speciesName} (Lv. ${foe.level})"
        val seenMoves = foe.revealedMoveIds.map { pack.resolveMove(it).name }
        defenderStatView.text = listOf(
            foe.typeNames.joinToString("/").ifEmpty { "Types unknown" },
            "HP: ${foe.hpPercent?.let { "$it%" } ?: "?"}",
            "Item: ${foe.item ?: "?"}",
            "Ability: ${foe.ability ?: "?"}",
            "IVs, EVs, nature: ?"
        ).joinToString(" · ") + "\nSeen moves: ${seenMoves.joinToString(" · ").ifEmpty { "none yet" }}"

        renderMoves(scenario.attacker.moveIds.map { pack.resolveMove(it) }, hasLiveMoves = true, dataPack = pack)
        syncFieldControls(
            CalcLiveFieldUiState(
                isLiveControlled = false,
                displayWeather = scenario.weather,
                displayReflect = scenario.isReflect,
                displayLightScreen = scenario.isLightScreen,
                statusNote = "Copied from the battle. Change anything to see what happens.",
                screensCheckboxLabel = CalcLiveFieldResolver.MANUAL_SCREENS_LABEL,
                isWarning = false
            )
        )
        calculateWhatIf(scenario)
        // renderMoves may have replaced a move this attacker doesn't know.
        renderedWhatIf = key.toMutableList().also { it[1] = selectedMoveName }
    }

    private fun addStageStepper(label: String, stage: Int, onChange: (Int) -> Unit) {
        whatIfStages.addView(LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(DualDexComponents.smallButton(context, "−") { onChange(stage - 1) }.apply {
                contentDescription = "Lower $label stage"
                isEnabled = stage > -6
            })
            addView(TextView(context).apply {
                text = "$label ${StatStages.formatStage(stage)}"
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = 12f
                setPadding(tight, 0, tight, 0)
            })
            addView(DualDexComponents.smallButton(context, "+") { onChange(stage + 1) }.apply {
                contentDescription = "Raise $label stage"
                isEnabled = stage < 6
            })
        })
    }

    /**
     * Runs the hypothetical at both ends of the foe's possible spreads. Participants are MANUAL and
     * no live snapshot is supplied, so the boundary judges an assertion, never a reading.
     */
    private fun calculateWhatIf(scenario: BattleWhatIf) {
        val payload = scenario.payload
        val move = payload.dataPack.getMoveByName(selectedMoveName)
        if (move == null) {
            resultTextView.text = "Move data unavailable for this game"
            return
        }
        var headline = ""
        val lines = scenario.foeBounds(move.category).map { bound ->
            val outcome = CalcRequestBoundary.build(
                profile = payload.profile,
                trust = viewModel.runtimeRomTrust.value,
                attacker = scenario.attackerState(),
                defender = bound.defender,
                move = CalcMoveInput(name = selectedMoveName, isCrit = isCrit),
                field = scenario.fieldInput(),
                challengeSettings = viewModel.challengeSettings.value
            )
            if (outcome !is CalcRequestOutcome.Ready) {
                resultTextView.text =
                    CalcResultPresentation.forVerdict((outcome as CalcRequestOutcome.Refused).verdict).headline
                return
            }
            // Verified rules are still not a verified answer when the foe's stats are unknown. An
            // ability left out of the request is already listed in the assumptions.
            val onlyAbilityLeftOut = outcome.verdict.ruleset == CalcRuleset.VANILLA_GEN3 &&
                outcome.verdict.limitations.all { it == CalcLimitation.ABILITY_NOT_MODELLED }
            headline = if (outcome.verdict.isVerified || onlyAbilityLeftOut) {
                "${CalcResultPresentation.ESTIMATED_PREFIX} — ${CalcResultPresentation.ASSUMED_INPUTS_NOTE}"
            } else {
                CalcResultPresentation.forVerdict(outcome.verdict, outcome.request).headline
            }
            val verdict = scenario.withEffectiveStats(outcome.verdict, bound.defender)
            val result = CalcAuthorizedExecution.calculate(verdict) { DamageCalculator.calculate(it) }
            if (!result.success) {
                resultTextView.text = "Damage unavailable · ${result.error ?: "calculation failed"}"
                return
            }
            whatIfRangeLine(bound.label, result.minDamage, result.maxDamage, result.defenderMaxHP)
        }
        resultTextView.text = "$headline\n\n$selectedMoveName vs ${payload.foe.speciesName}" +
            (if (isCrit) " [Critical Hit!]" else "") + "\n" + lines.joinToString("\n") +
            (payload.foe.hpPercent?.let { "\nFoe HP when snapshotted: about $it%" } ?: "")
    }

    private fun recalculate() {
        if (whatIf != null) {
            refreshUI()
            return
        }
        val party = viewModel.playerParty.value
        val selectedIdx = viewModel.selectedMemberIndex.value

        val enemyParty = viewModel.enemyParty.value
        val inBattle = viewModel.isInBattle.value
        val chosenDoublesEnemy = viewModel.selectedHnsEnemyObservation()
        val enemySlot = chosenDoublesEnemy?.state?.partySlot ?: viewModel.activeEnemyMemberIndex.value
        val enemyMon = if (inBattle && (viewModel.activeEnemyResolution.value.hasResolvedSlot || chosenDoublesEnemy != null)) {
            enemyParty.getOrNull(enemySlot)
        } else null

        // Snapshot immutable observations once per calculation cycle to prevent race conditions
        val dataPack = viewModel.activeGameDataPack
        val activeProfile = viewModel.activeProfile.value
        val runtimeRomTrust = viewModel.runtimeRomTrust.value
        val battlePresenceSnapshot = viewModel.battlePresence.value
        val challengeSettingsSnapshot = viewModel.challengeSettings.value
        val playerBattlerSnapshot = viewModel.selectedHnsPlayerObservation(selectedIdx) ?: viewModel.playerBattlerState.value
        val enemyBattlerSnapshot = chosenDoublesEnemy ?: viewModel.enemyBattlerState.value
        val livePlayerBattlerSnapshot = viewModel.livePlayerBattler.value
        val liveEnemyBattlerSnapshot = viewModel.liveEnemyBattler.value
        // Outside a battle no stat stages exist, so neutral is a fact only when battle presence is
        // positively observed as NOT_OBSERVED (overworld), never when presence is UNKNOWN.
        val playerStagesSnapshot = if (!inBattle && battlePresenceSnapshot == com.dualdex.battle.BattlePresence.NOT_OBSERVED) {
            com.dualdex.battle.StatStages()
        } else {
            viewModel.playerStatStages.value
        }
        val enemyStagesSnapshot = viewModel.enemyStatStages.value

        // Participants whose values came from the running game go through the shared production
        // presenter and preparation, which record every damage-relevant field the reader did not
        // carry. A live read is never shortened to "neutral": an unobserved status or stat stage is
        // reported and the boundary refuses to label the result verified. The benchmark fallbacks
        // stay MANUAL, because there the user is asserting a hypothetical rather than reading one.
        //
        // The weather/screen controls above are likewise manual assumptions. In an active battle
        // the boundary rebinds field.weather and field.defenderSide from the observed
        // gBattleWeather and defender-side gSideStatuses words, so a user "None" can never stand in
        // for a live Rain or Reflect; when those words were not observed the request fails closed.
        val isExpansionItems = activeProfile.hasPhysSpecSplit
        val isExactHns = CalcCapabilityPolicy.capabilityFor(activeProfile)?.ruleset == CalcRuleset.HNS_2_0_5
        val boxedSlot = viewModel.pcBoxCalcAttacker.value?.takeIf { it.canSendToCalc }
        val attackerState = boxedSlot?.let { slot ->
            val boxedSpecies = slot.nationalDex?.let { SpeciesDatabase.get(it).name } ?: return@let null
            CalcParticipantPresenter.pcBoxAttacker(
                slot = slot,
                speciesName = boxedSpecies,
                isExpansionItems = isExpansionItems
            )
        } ?: CalcParticipantPresenter.attacker(
            party = party,
            selectedIndex = selectedIdx,
            speciesNameOf = { dataPack.resolveSpeciesByRomSpeciesId(it.species).name },
            playerStages = playerStagesSnapshot,
            isExpansionItems = isExpansionItems,
            playerBattlerState = playerBattlerSnapshot,
            isExactHns = isExactHns,
            activeBattle = inBattle,
            livePlayerBattler = livePlayerBattlerSnapshot,
            liveSpeciesNameOf = { dataPack.resolveSpeciesByRomSpeciesId(it).name }
        )
        val defenderState = CalcParticipantPresenter.defender(
            observedOpponent = enemyMon,
            chosenSpecies = if (enemyMon != null) dataPack.resolveSpeciesByRomSpeciesId(enemyMon.species).name else selectedDefenderSpecies,
            enemyStages = enemyStagesSnapshot,
            isExpansionItems = isExpansionItems,
            enemyBattlerState = enemyBattlerSnapshot,
            isExactHns = isExactHns,
            activeEnemySlot = if (inBattle && (viewModel.activeEnemyResolution.value.hasResolvedSlot || chosenDoublesEnemy != null)) enemySlot else null,
            activeBattle = inBattle,
            liveEnemyBattler = liveEnemyBattlerSnapshot,
            liveSpeciesNameOf = { dataPack.resolveSpeciesByRomSpeciesId(it).name }
        )

        val liveFieldUi = CalcLiveFieldResolver.resolveUiState(
            profile = activeProfile,
            inBattle = inBattle,
            isExactHns = isExactHns,
            isPcBoxHypothetical = boxedSlot != null,
            selectedPartySlot = selectedIdx,
            manualWeather = manualWeather,
            manualHasScreens = manualHasScreens,
            playerBattlerState = playerBattlerSnapshot,
            enemyBattlerState = enemyBattlerSnapshot,
            livePlayerBattler = livePlayerBattlerSnapshot,
            liveEnemyBattler = liveEnemyBattlerSnapshot
        )
        syncFieldControls(liveFieldUi)

        val field = CalcFieldInput(
            weather = liveFieldUi.displayWeather,
            gameType = resolveFieldGameType(
                playerBattlerSnapshot,
                enemyBattlerSnapshot,
                livePlayerBattlerSnapshot,
                liveEnemyBattlerSnapshot
            ),
            defenderSide = if (liveFieldUi.displayAnyScreen) {
                SideConditions(
                    isReflect = liveFieldUi.displayReflect,
                    isLightScreen = liveFieldUi.displayLightScreen
                )
            } else {
                null
            }
        )

        // The production boundary decides whether this request may run at all, and what the number
        // it produces is worth. It is the same decision the engine gate uses, so this screen cannot
        // present a confident result that the policy refused.
        val outcome = CalcRequestBoundary.build(
            profile = activeProfile,
            trust = runtimeRomTrust,
            attacker = attackerState,
            defender = defenderState,
            move = CalcMoveInput(name = selectedMoveName, isCrit = isCrit),
            field = field,
            challengeSettings = challengeSettingsSnapshot,
            playerBattlerState = playerBattlerSnapshot,
            enemyBattlerState = enemyBattlerSnapshot,
            activeBattle = inBattle,
            battlePresence = battlePresenceSnapshot,
            livePlayerBattler = livePlayerBattlerSnapshot,
            liveEnemyBattler = liveEnemyBattlerSnapshot
        )

        val authorised = outcome as? CalcRequestOutcome.Ready ?: run {
            val verdict = (outcome as CalcRequestOutcome.Refused).verdict
            resultTextView.text = CalcResultPresentation.forVerdict(verdict).headline
            return
        }

        val res = CalcAuthorizedExecution.calculate(authorised.verdict) { request ->
            DamageCalculator.calculate(request)
        }
        val presentation = CalcResultPresentation.forVerdict(
            verdict = authorised.verdict,
            request = authorised.request
        )

        if (res.success) {
            val rangeStr = if (res.range.isNotEmpty()) "${res.minDamage} - ${res.maxDamage} HP" else "N/A"
            val rollsStr = (res.repeatedStrike?.firstStrikeRolls ?: res.range).joinToString(", ")
            val koText = if (res.koChanceText.isNotBlank()) "\nKO Chance: ${res.koChanceText}" else ""
            val critText = if (isCrit) " [Critical Hit!]" else ""
            val fieldText = CalcLiveFieldResolver.formatAuthorizedFieldSuffix(authorised.request.field)

            resultTextView.text = "${presentation.headline}\n\n" +
                    "${res.damageScope?.let { "$it\n" } ?: ""}${res.desc}$critText$fieldText\n\n" +
                    (res.repeatedStrike?.let { "${it.presentation}\n${it.assumptions.joinToString("; ")}\n" } ?: "Damage Range: $rangeStr\n") +
                    "Move: ${res.moveName} (${res.moveType} ${res.moveCategory}, ${res.movePower} Power)\n" +
                    "Defender Max HP: ${res.defenderMaxHP} HP$koText\n\n" +
                    "${if (res.repeatedStrike != null) "First-strike rolls" else "Damage Rolls"} (16): [$rollsStr]"
        } else {
            resultTextView.text = if (res.error == CalcAuthorizedExecution.ECHO_FAILURE) {
                "Damage unavailable · ${res.error}"
            } else {
                "Calculation: ${res.error ?: "Select move to calculate"}"
            }
        }
    }

    private fun syncFieldControls(uiState: CalcLiveFieldUiState) {
        suppressFieldControlListeners = true
        try {
            fieldStatusNoteView.text = uiState.statusNote
            fieldStatusNoteView.setTextColor(
                when {
                    uiState.isWarning -> DualDexTheme.Color.warning
                    uiState.isLiveControlled -> DualDexTheme.Color.success
                    else -> DualDexTheme.Color.textSecondary
                }
            )
            // Anything outside the known options reads as clear, as the former Spinner did.
            val shownWeather = uiState.displayWeather?.takeIf { it != "None" && it in weatherOptions }
            updateWeatherButton(shownWeather, uiState.isLiveControlled)
            if (uiState.isLiveControlled) weatherDialog?.dismiss()

            if (screensCheckBox.text.toString() != uiState.screensCheckboxLabel) {
                screensCheckBox.text = uiState.screensCheckboxLabel
            }
            if (screensCheckBox.isChecked != uiState.displayAnyScreen) {
                screensCheckBox.isChecked = uiState.displayAnyScreen
            }
            screensCheckBox.isEnabled = !uiState.isLiveControlled
            screensCheckBox.alpha = if (uiState.isLiveControlled) 0.55f else 1.0f
        } finally {
            suppressFieldControlListeners = false
        }
    }

    private fun createCardLayout(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(standard, standard, standard, standard)
            background = DualDexComponents.roundedDrawable(
                context, DualDexTheme.Color.surface, DualDexTheme.Radius.surface, DualDexTheme.Color.border
            )
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = compact
            }
        }
    }

    companion object {
        /** "Frailest spread: 80-95 HP (61-73%)"; percentages round down so a KO is never overstated. */
        internal fun whatIfRangeLine(label: String, min: Int, max: Int, maxHp: Int): String =
            "$label: $min-$max HP" + if (maxHp > 0) " (${min * 100 / maxHp}-${max * 100 / maxHp}%)" else ""

        /**
         * Selects the attacker move IDs to render in the Calc tab. When in a live non-H&S battle
         * and the selected party slot matches the observed active player battler, prefers live
         * `gBattleMons.moves[4]` so Transform/Mimic moves stay aligned with `CalcRequestBoundary`.
         */
        internal fun resolveDisplayedMoveIds(
            inBattle: Boolean,
            isExactHns: Boolean,
            isPcBoxHypothetical: Boolean,
            selectedPartySlot: Int,
            attackerMoves: IntArray?,
            livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot?
        ): List<Int> {
            if (inBattle && !isExactHns && !isPcBoxHypothetical &&
                livePlayerBattler != null &&
                livePlayerBattler.status == com.dualdex.pokemon.LiveBattlerStatus.OBSERVED &&
                livePlayerBattler.battlersCount == 2 &&
                livePlayerBattler.partySlot == selectedPartySlot
            ) {
                val liveMoves = livePlayerBattler.moves.filter { it > 0 }
                if (liveMoves.isNotEmpty()) return liveMoves
            }
            return attackerMoves?.filter { it > 0 }.orEmpty()
        }

        /**
         * Derives the UI field gameType without blindly defaulting to Singles from a single
         * player observation. When no battler observations exist (overworld / non-observation
         * layouts), returns [CalcGameTypes.SINGLES] and lets [CalcRequestBoundary] enforce
         * `battlePresence`. When any battler observation exists, requires both sides to agree on
         * `2` for Singles or `4` for Doubles; a single-sided Doubles report stays Doubles and
         * incomplete or contradictory observations return `""` so the boundary fails closed.
         */
        internal fun resolveFieldGameType(
            playerBattlerSnapshot: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
            enemyBattlerSnapshot: com.dualdex.pokemon.hns.BattlerRuntimeObservation?,
            livePlayerBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null,
            liveEnemyBattler: com.dualdex.pokemon.LiveBattlerSnapshot? = null
        ): String {
            if (playerBattlerSnapshot == null && enemyBattlerSnapshot == null) {
                if (livePlayerBattler == null && liveEnemyBattler == null) {
                    return CalcGameTypes.SINGLES
                }
                return when {
                    livePlayerBattler?.status == com.dualdex.pokemon.LiveBattlerStatus.AMBIGUOUS ||
                        liveEnemyBattler?.status == com.dualdex.pokemon.LiveBattlerStatus.AMBIGUOUS ||
                        (livePlayerBattler?.battlersCount ?: 0) > 2 ||
                        (liveEnemyBattler?.battlersCount ?: 0) > 2 -> CalcGameTypes.DOUBLES
                    livePlayerBattler?.status == com.dualdex.pokemon.LiveBattlerStatus.OBSERVED &&
                        liveEnemyBattler?.status == com.dualdex.pokemon.LiveBattlerStatus.OBSERVED &&
                        livePlayerBattler.battlersCount == 2 &&
                        liveEnemyBattler.battlersCount == 2 -> CalcGameTypes.SINGLES
                    else -> ""
                }
            }
            val playerState = playerBattlerSnapshot?.state
            val enemyState = enemyBattlerSnapshot?.state
            val playerCount = playerState?.takeIf {
                it.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED && it.battlersCountReadable
            }?.battlersCount
            val enemyCount = enemyState?.takeIf {
                it.status == com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED && it.battlersCountReadable
            }?.battlersCount
            return when {
                playerCount == 4 && enemyCount == 4 -> CalcGameTypes.DOUBLES
                playerCount == 2 && enemyCount == 2 -> CalcGameTypes.SINGLES
                (playerState?.battlersCount == 4 && enemyCount != 2) ||
                    (enemyState?.battlersCount == 4 && playerCount != 2) -> CalcGameTypes.DOUBLES
                else -> ""
            }
        }
    }
}
