package com.dualdex.companion.ui

import android.app.AlertDialog
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Editable
import android.text.InputFilter
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.dualdex.calculator.CalcGen45Field
import com.dualdex.calculator.CalcGen45Side
import com.dualdex.calculator.CalcRuleset
import com.dualdex.calculator.Gen45CalcInputs
import com.dualdex.calculator.Gen45LiveAttacker
import com.dualdex.calculator.Gen45ManualCalc
import com.dualdex.calculator.Gen45ManualInput
import com.dualdex.calculator.Gen45ManualSide
import com.dualdex.calculator.Gen45Stat
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.nds.NdsDrayanoOverrides
import com.dualdex.pokemon.nds.NdsHackRules

/**
 * Manual Gen 4/5 entry for Singles and Doubles. The hack toggle adds the Fairy type and the fields for a
 * hack's own types and move values. Every rule lives in [Gen45ManualCalc].
 */
internal class Gen45CalcForm(
    context: Context,
    val ruleset: CalcRuleset,
    /** The running game when it is a hack. If it has the Fairy type, that toggle starts on. */
    val hack: NdsHackRules?,
    card: () -> LinearLayout,
    styleCheckBox: (CheckBox) -> Unit,
    private val chipBackground: (Boolean) -> Drawable,
    private val onChange: () -> Unit
) : LinearLayout(context) {

    private class SideFields(
        val species: CalcNameInput,
        val level: EditText,
        val ability: CalcNameInput,
        val item: CalcNameInput,
        val currentHp: EditText,
        val friendship: EditText,
        val numbers: Map<String, Map<Gen45Stat, EditText>>,
        val abilityActive: CheckBox
    ) {
        var nature: String? = null
        var status: String? = null
        var gender: String? = null
        var type1: String? = null
        var type2: String? = null
    }

    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val touchTarget = context.dp(DualDexTheme.Spacing.touchTarget)
    private val pack = Gen45CalcInputs.packFor(ruleset)

    /** Views that only make sense with the hack toggle on, or in Doubles. */
    private val hackViews = mutableListOf<View>()
    private val doublesViews = mutableListOf<View>()

    private val partyRow = ChipFlowLayout(context, hGap = compact, vGap = tight)
    private var partyAttackers: List<Gen45LiveAttacker> = emptyList()

    /** The party member picked instead of the typed attacker, or null. */
    var liveAttacker: Gen45LiveAttacker? = null
        private set

    private val attacker: SideFields
    private val defender: SideFields
    private val move: CalcNameInput
    private val hits: EditText
    private val movePower: EditText
    private val spikes: EditText
    private var moveType: String? = null
    private var moveCategory: MoveCategory? = null
    private var weather: String? = null
    private var dialog: AlertDialog? = null

    /** What the move list currently offers; null until it is first filled. */
    private var movesIncludeFairy: Boolean? = null

    private val hackToggle: CheckBox
    private val doubles: CheckBox
    private val crit: CheckBox
    private val reflect: CheckBox
    private val lightScreen: CheckBox
    private val stealthRock: CheckBox
    private val gravity: CheckBox
    private val trickRoom: CheckBox
    private val attackerTailwind: CheckBox
    private val defenderTailwind: CheckBox
    private val helpingHand: CheckBox
    private val friendGuard: CheckBox

    init {
        orientation = VERTICAL
        fun toggle(parent: ChipFlowLayout, label: String, isOn: Boolean = false) = CheckBox(context).apply {
            text = label
            styleCheckBox(this)
            isChecked = isOn
            setOnCheckedChangeListener { _, _ ->
                syncVisibility()
                onChange()
            }
            parent.addView(this)
        }

        val rulesCard = card()
        val rules = ChipFlowLayout(context, hGap = compact, vGap = 0)
        doubles = toggle(rules, "Double Battle")
        val hackName = if (NdsDrayanoOverrides.fairyHack(pack.generation) == NdsDrayanoOverrides.RENEGADE_PLATINUM) {
            "Renegade Platinum"
        } else {
            "Blaze Black 2 / Volt White 2 Redux"
        }
        hackToggle = toggle(rules, "$hackName (Fairy type)", hack?.hasFairyType == true)
        rulesCard.addView(rules)
        addView(rulesCard)

        val species = Gen45ManualCalc.speciesNames(ruleset)
        val attackerCard = card()
        attackerCard.addView(partyRow)
        attacker = sideFields(attackerCard, "Attacker", DualDexTheme.Color.accent, species, "Garchomp", ::toggle)
        addView(attackerCard)
        val defenderCard = card()
        defender = sideFields(defenderCard, "Defender", DualDexTheme.Color.danger, species, "Metagross", ::toggle)
        addView(defenderCard)

        val fieldCard = card()
        fieldCard.addView(heading("Move & Field", DualDexTheme.Color.success))
        move = autoComplete("Move", emptyList(), "Earthquake")
        fieldCard.addView(move, wide())
        hits = numberField("Number of hits", "Hits (multi-hit moves)", 1)
        fieldCard.addView(hits, wide())
        val overrides = ChipFlowLayout(context, hGap = compact, vGap = tight)
        overrides.addView(picker("Move type", "Normal rules", Gen45ManualCalc.typeNames(true)) { moveType = it })
        overrides.addView(picker("Category", "Normal rules", listOf("Physical", "Special")) { picked ->
            moveCategory = when (picked) {
                "Physical" -> MoveCategory.PHYSICAL
                "Special" -> MoveCategory.SPECIAL
                else -> null
            }
        })
        fieldCard.addView(overrides, wide())
        hackViews += overrides
        movePower = numberField("Move power", "Move power (blank = normal)", 3)
        fieldCard.addView(movePower, wide())
        fieldCard.addView(picker("Weather", "Clear", Gen45CalcInputs.WEATHERS) { weather = it })
        val toggles = ChipFlowLayout(context, hGap = compact, vGap = 0)
        crit = toggle(toggles, "Critical Hit")
        reflect = toggle(toggles, "Defender Reflect")
        lightScreen = toggle(toggles, "Defender Light Screen")
        stealthRock = toggle(toggles, "Stealth Rock (KO chance)")
        gravity = toggle(toggles, "Gravity")
        trickRoom = toggle(toggles, "Trick Room")
        attackerTailwind = toggle(toggles, "Attacker Tailwind")
        defenderTailwind = toggle(toggles, "Defender Tailwind")
        helpingHand = toggle(toggles, "Helping Hand").also { doublesViews += it }
        friendGuard = toggle(toggles, "Friend Guard").also { if (pack.generation == 5) doublesViews += it else it.visibility = View.GONE }
        fieldCard.addView(toggles)
        spikes = numberField("Spikes layers", "Spikes layers 0–3 (KO chance)", 1)
        fieldCard.addView(spikes, wide())
        addView(fieldCard)
        syncVisibility()
    }

    /** Offers [attackers] as chips; a pick that is no longer offered falls back to the typed attacker. */
    fun setPartyAttackers(attackers: List<Gen45LiveAttacker>) {
        val slot = liveAttacker?.state?.partySlot
        liveAttacker = attackers.firstOrNull { slot != null && it.state.partySlot == slot }
        partyRow.visibility = if (attackers.isEmpty()) View.GONE else View.VISIBLE
        if (attackers == partyAttackers) return
        partyAttackers = attackers
        partyRow.removeAllViews()
        if (attackers.isEmpty()) return
        (listOf(null) + attackers).forEach { choice ->
            val label = choice?.let { "${it.state.species} Lv. ${it.state.level}" } ?: "Typed attacker"
            partyRow.addView(DualDexComponents.secondaryButton(context, label) {
                liveAttacker = choice
                markPartyChoice()
                onChange()
            })
        }
        markPartyChoice()
    }

    private fun markPartyChoice() {
        (listOf(null) + partyAttackers).forEachIndexed { index, choice ->
            partyRow.getChildAt(index)?.apply {
                val selected = choice?.state?.partySlot == liveAttacker?.state?.partySlot
                background = chipBackground(selected)
                isSelected = selected
            }
        }
    }

    fun input(): Gen45ManualInput {
        val isHack = hackToggle.isChecked
        val isDoubles = doubles.isChecked
        return Gen45ManualInput(
            ruleset = ruleset,
            attacker = attacker.read(isHack),
            defender = defender.read(isHack),
            move = move.text.toString(),
            isCrit = crit.isChecked,
            hits = hits.text.toString(),
            movePower = movePower.text.toString(),
            moveType = moveType.takeIf { isHack },
            moveCategory = moveCategory.takeIf { isHack },
            isDoubles = isDoubles,
            weather = weather,
            reflect = reflect.isChecked,
            lightScreen = lightScreen.isChecked,
            field = CalcGen45Field(
                isGravity = gravity.isChecked,
                isTrickRoom = trickRoom.isChecked,
                attackerSide = CalcGen45Side(
                    isTailwind = attackerTailwind.isChecked, isHelpingHand = isDoubles && helpingHand.isChecked
                ),
                defenderSide = CalcGen45Side(
                    isTailwind = defenderTailwind.isChecked,
                    isFriendGuard = isDoubles && friendGuard.isChecked,
                    isStealthRock = stealthRock.isChecked,
                    // An impossible count reaches the boundary, which refuses it.
                    spikes = spikes.text.toString().toIntOrNull() ?: 0
                ),
                hasFairyType = isHack
            ),
            hack = hack
        )
    }

    private fun SideFields.read(isHack: Boolean): Gen45ManualSide {
        fun values(kind: String) = numbers.getValue(kind).mapValues { it.value.text.toString() }
        return Gen45ManualSide(
            species = species.text.toString(),
            level = level.text.toString(),
            nature = nature,
            ability = ability.text.toString(),
            isAbilityActive = abilityActive.isChecked,
            item = item.text.toString(),
            status = status?.let(Gen45ManualCalc.STATUSES::get),
            gender = gender?.take(1)?.replace('G', 'N'),
            friendship = friendship.text.toString(),
            currentHp = currentHp.text.toString(),
            ivs = values(IVS),
            evs = values(EVS),
            stages = values(STAGES),
            directStats = values(STATS),
            types = if (isHack && type1 != null) listOfNotNull(type1, type2) else emptyList()
        )
    }

    private fun syncVisibility() {
        if (hackToggle.isChecked != movesIncludeFairy) {
            movesIncludeFairy = hackToggle.isChecked
            move.offer(Gen45ManualCalc.moveNames(ruleset, hackToggle.isChecked))
        }
        hackViews.forEach { it.visibility = if (hackToggle.isChecked) View.VISIBLE else View.GONE }
        doublesViews.forEach { it.visibility = if (doubles.isChecked) View.VISIBLE else View.GONE }
    }

    private fun sideFields(
        card: LinearLayout,
        name: String,
        color: Int,
        speciesNames: List<String>,
        initialSpecies: String,
        toggle: (ChipFlowLayout, String, Boolean) -> CheckBox
    ): SideFields {
        card.addView(heading(name, color))
        val species = autoComplete("$name Pokemon", speciesNames, initialSpecies)
        card.addView(species, wide())
        val level = numberField("$name level", "Level ${Gen45ManualCalc.DEFAULT_LEVEL}", 3)
        card.addView(level, wide())
        val ability = autoComplete("$name ability", pack.abilityNames, "")
        card.addView(ability, wide())
        val item = autoComplete("$name item", pack.heldItems.values.sorted(), "")
        card.addView(item, wide())

        val pickers = ChipFlowLayout(context, hGap = compact, vGap = tight)
        val typePickers = ChipFlowLayout(context, hGap = compact, vGap = tight)
        lateinit var fields: SideFields
        pickers.addView(picker("$name nature", "Neutral", Gen45ManualCalc.NATURES) { fields.nature = it })
        pickers.addView(picker("$name status", "None", Gen45ManualCalc.STATUSES.keys.toList()) { fields.status = it })
        pickers.addView(picker("$name gender", "Not set", listOf("Male", "Female", "Genderless")) { fields.gender = it })
        card.addView(pickers, wide())
        typePickers.addView(picker("$name type 1", "Own types", Gen45ManualCalc.typeNames(true)) { fields.type1 = it })
        typePickers.addView(picker("$name type 2", "None", Gen45ManualCalc.typeNames(true)) { fields.type2 = it })
        card.addView(typePickers, wide())
        hackViews += typePickers

        val all = Gen45Stat.entries
        val numbers = mapOf(
            IVS to numberRow(card, name, "IV", "IVs (0–31; blank = 31)", all, 2),
            EVS to numberRow(card, name, "EV", "EVs (0–255; blank = 0)", all, 3),
            STAGES to numberRow(card, name, "stage", "Stat stages (-6 to 6)", all - Gen45Stat.HP, 2, isSigned = true),
            STATS to numberRow(card, name, "stat", "Or summary-screen stats (blank = calculated)", all, 3)
        )
        val currentHp = numberField("$name current HP", "Current HP (blank = full)", 3)
        card.addView(currentHp, wide())
        val friendship = numberField("$name happiness", "Happiness 0–255 (Return, Frustration)", 3)
        card.addView(friendship, wide())
        val abilityRow = ChipFlowLayout(context, hGap = compact, vGap = 0)
        val abilityActive = toggle(abilityRow, "$name ability triggered (such as Flash Fire)", false)
        card.addView(abilityRow)
        fields = SideFields(species, level, ability, item, currentHp, friendship, numbers, abilityActive)
        return fields
    }

    private fun numberRow(
        card: LinearLayout,
        side: String,
        kind: String,
        title: String,
        stats: List<Gen45Stat>,
        maxDigits: Int,
        isSigned: Boolean = false
    ): Map<Gen45Stat, EditText> {
        card.addView(TextView(context).apply {
            text = title
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = 12f
            setPadding(0, tight, 0, tight)
        })
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        val fields = stats.associateWith { stat ->
            numberField("$side ${stat.label} $kind", stat.label, maxDigits, isSigned).apply {
                setPadding(tight, 0, tight, 0)
                gravity = Gravity.CENTER
            }
        }
        fields.values.forEachIndexed { index, field ->
            row.addView(field, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (index > 0) marginStart = tight
            })
        }
        card.addView(row, wide())
        return fields
    }

    private fun wide() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

    private fun numberField(description: String, hint: String, maxDigits: Int, isSigned: Boolean = false): EditText =
        DualDexComponents.styledInput(context, hint).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or if (isSigned) InputType.TYPE_NUMBER_FLAG_SIGNED else 0
            filters = arrayOf(InputFilter.LengthFilter(maxDigits))
            isSingleLine = true
            textSize = 13f
            contentDescription = description
            addTextChangedListener(changeWatcher)
        }

    private fun autoComplete(description: String, names: List<String>, initial: String) =
        CalcNameInput(context, description, initial).apply {
            offer(names)
            addTextChangedListener(changeWatcher)
        }

    /** A dialog rather than a Spinner, for the reason given at the GBA weather control. */
    private fun picker(label: String, none: String, options: List<String>, onPick: (String?) -> Unit): View {
        val labels = listOf(none) + options
        var chosen = 0
        lateinit var button: TextView
        button = DualDexComponents.secondaryButton(context, "$label: $none ▾") {
            if (dialog == null) {
                dialog = DualDexComponents.showDialog(
                    AlertDialog.Builder(context)
                        .setTitle(label)
                        .setSingleChoiceItems(labels.toTypedArray(), chosen) { shown, position ->
                            shown.dismiss()
                            chosen = position
                            button.text = "$label: ${labels[position]} ▾"
                            onPick(options.getOrNull(position - 1))
                            onChange()
                        }
                        .setNegativeButton("Cancel", null),
                    owner = this,
                    onDismiss = { dialog = null }
                )
            }
        }
        button.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        return button
    }

    private fun heading(label: String, color: Int) = TextView(context).apply {
        text = label
        setTextColor(color)
        textSize = 15f
        typeface = Typeface.DEFAULT_BOLD
        setPadding(0, 0, 0, tight)
    }

    // A getter: the init block above builds fields before a stored property here would exist.
    private val changeWatcher: TextWatcher
        get() = object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = onChange()
        }

    private companion object {
        const val IVS = "ivs"
        const val EVS = "evs"
        const val STAGES = "stages"
        const val STATS = "stats"
    }
}
