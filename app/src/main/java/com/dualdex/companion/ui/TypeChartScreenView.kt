package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.TypeChart

class TypeChartScreenView(
    context: Context,
    private val viewModel: CompanionViewModel? = null
) : LinearLayout(context) {

    private var selectedType1: PokemonType = PokemonType.FIRE
    private var selectedType2: PokemonType? = PokemonType.FLYING
    private var steelResistsGhostDark = false

    private val resultContainer: LinearLayout
    private val targetSummaryView: TextView
    private val type1Buttons = mutableMapOf<PokemonType, View>()
    private val type2Buttons = mutableMapOf<PokemonType, View>()
    private val noneType2Button: TextView
    private val matchupLabels = mutableListOf<TextView>()

    private var shortPanePadding = false
    private var typeCellWidthPx = 0
    private var matchupLabelWidthPx =
        context.dp(SecondaryScreensPassAResponsivePolicy.matchupLabelWidthDp(resources.configuration.fontScale))

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.standard),
            context.dp(DualDexTheme.Spacing.section),
            context.dp(DualDexTheme.Spacing.major)
        )

        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        scroll.addView(content)
        addView(scroll)

        // Title
        content.addView(DualDexComponents.screenTitle(context, "Type Matchups"), LayoutParams(
            LayoutParams.MATCH_PARENT,
            LayoutParams.WRAP_CONTENT
        ).apply {
            bottomMargin = context.dp(DualDexTheme.Spacing.standard)
        })

        // Defensive Profile Results Card
        val resCard = createSurfaceLayout().apply {
            addView(DualDexComponents.sectionTitle(context, "Defensive Profile"))

            targetSummaryView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.body
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(targetSummaryView)

            resultContainer = LinearLayout(context).apply {
                orientation = VERTICAL
            }
            addView(resultContainer)
        }
        content.addView(resCard)

        // Primary Type Selector Card
        val type1Card = createSurfaceLayout().apply {
            addView(DualDexComponents.sectionTitle(context, "Primary Type").apply {
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
            })

            val grid = createTypePickerGrid(isSecondary = false) { chosen ->
                selectedType1 = chosen
                updateButtonStates()
                updateMatchupDisplay()
            }
            addView(grid)
        }
        content.addView(type1Card)

        // Secondary Type Selector Card
        val type2Card = createSurfaceLayout().apply {
            val topRow = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
            }
            topRow.addView(DualDexComponents.sectionTitle(context, "Secondary Type"), LayoutParams(
                0, LayoutParams.WRAP_CONTENT, 1f
            ))

            noneType2Button = TextView(context).apply {
                text = "None (Mono)"
                textSize = DualDexTheme.Type.compact
                typeface = Typeface.DEFAULT_BOLD
                gravity = Gravity.CENTER
                minHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
                setPadding(
                    context.dp(DualDexTheme.Spacing.standard),
                    context.dp(DualDexTheme.Spacing.tight),
                    context.dp(DualDexTheme.Spacing.standard),
                    context.dp(DualDexTheme.Spacing.tight)
                )
                isFocusable = true
                isFocusableInTouchMode = false
                isClickable = true
                setOnClickListener {
                    selectedType2 = null
                    updateButtonStates()
                    updateMatchupDisplay()
                }
            }
            topRow.addView(noneType2Button, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.dp(DualDexTheme.Spacing.compact)
            })
            addView(topRow)

            val grid = createTypePickerGrid(isSecondary = true) { chosen ->
                selectedType2 = chosen
                updateButtonStates()
                updateMatchupDisplay()
            }
            addView(grid)
        }
        content.addView(type2Card)

        updateButtonStates()
        updateMatchupDisplay()
    }

    fun setTypes(type1: PokemonType, type2: PokemonType?) {
        selectedType1 = type1
        selectedType2 = if (type2 != type1) type2 else null
        updateButtonStates()
        updateMatchupDisplay()
    }

    private fun updateButtonStates() {
        for ((type, view) in type1Buttons) {
            val isSel = type == selectedType1
            view.isSelected = isSel
            view.background = typeBadgeBackground(type, isSel)
        }
        val isMono = selectedType2 == null
        noneType2Button.isSelected = isMono
        noneType2Button.setTextColor(if (isMono) DualDexTheme.Color.textPrimary else DualDexTheme.Color.textSecondary)
        noneType2Button.background = if (isMono) {
            DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = true)
        } else {
            DualDexComponents.controlBackground(context, DualDexButtonStyle.GHOST, selected = false)
        }

        for ((type, view) in type2Buttons) {
            val isSel = type == selectedType2
            view.isSelected = isSel
            view.background = typeBadgeBackground(type, isSel)
        }
    }

    fun updateMatchupDisplay() {
        resultContainer.removeAllViews()
        matchupLabels.clear()

        val steelResists = viewModel?.activeProfile?.value?.steelResistsGhostDark ?: steelResistsGhostDark
        val profile = TypeChart.getDefenseProfile(selectedType1, selectedType2, steelResists)

        val t2Str = selectedType2?.let { " · ${it.displayName}" } ?: " · Mono"
        targetSummaryView.text = "${selectedType1.displayName}$t2Str"

        // 4x Weaknesses
        if (profile.weaknesses4x.isNotEmpty()) {
            addMatchupRow(4.0, profile.weaknesses4x)
        }

        // 2x Weaknesses
        if (profile.weaknesses2x.isNotEmpty()) {
            addMatchupRow(2.0, profile.weaknesses2x)
        }

        // 0.5x Resistances
        if (profile.resistancesHalf.isNotEmpty()) {
            addMatchupRow(0.5, profile.resistancesHalf)
        }

        // 0.25x Resistances
        if (profile.resistancesQuarter.isNotEmpty()) {
            addMatchupRow(0.25, profile.resistancesQuarter)
        }

        // Immunities
        if (profile.immunities.isNotEmpty()) {
            addMatchupRow(0.0, profile.immunities)
        }

        if (resultContainer.childCount == 0) {
            resultContainer.addView(TextView(context).apply {
                text = "Neutral to all attack types."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.meta
                setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, 0)
            })
        }
    }

    private fun addMatchupRow(multiplier: Double, types: List<PokemonType>) {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(DualDexTheme.Spacing.tight), 0, context.dp(DualDexTheme.Spacing.tight))
        }
        val labelView = TextView(context).apply {
            text = SemanticBadges.effectiveness(multiplier).text
            contentDescription = AccessibilityHelpers.effectivenessDescription(multiplier)
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }
        matchupLabels += labelView
        row.addView(labelView, LayoutParams(matchupLabelWidthPx, LayoutParams.WRAP_CONTENT))

        // Badges wrap onto further lines instead of clipping when a row holds many types.
        val badgesContainer = ChipFlowLayout(
            context,
            context.dp(DualDexTheme.Spacing.compact),
            context.dp(DualDexTheme.Spacing.tight)
        )
        types.forEach { type ->
            badgesContainer.addView(DualDexComponents.typeBadge(context, type))
        }
        row.addView(badgesContainer, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        resultContainer.addView(row)
    }

    /**
     * Wrapping grid of touch-sized type chips. The cell width comes from [onMeasure], so the
     * column count follows the pane width and font scale instead of a fixed six per row.
     */
    private fun createTypePickerGrid(isSecondary: Boolean, onSelected: (PokemonType) -> Unit): ChipFlowLayout {
        val gap = context.dp(SecondaryScreensPassAResponsivePolicy.TYPE_PICKER_GAP_DP)
        val container = ChipFlowLayout(context, gap, gap)
        val targetMap = if (isSecondary) type2Buttons else type1Buttons
        val chipPadding = context.dp(DualDexTheme.Spacing.tight)

        PokemonType.values().take(SecondaryScreensPassAResponsivePolicy.TYPE_PICKER_TYPE_COUNT).forEach { t ->
            val btn = TextView(context).apply {
                text = t.displayName
                textSize = DualDexTheme.Type.compact
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(DualDexTheme.Color.textPrimary)
                gravity = Gravity.CENTER
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
                minHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
                minWidth = context.dp(DualDexTheme.Spacing.touchTarget)
                setPadding(chipPadding, 0, chipPadding, 0)
                isClickable = true
                setOnClickListener { onSelected(t) }
                AccessibilityHelpers.makeControl(this, "${if (isSecondary) "Secondary" else "Primary"} type ${t.displayName}")
            }
            targetMap[t] = btn
            container.addView(btn)
        }
        return container
    }

    /** Sizes the picker cells, label column and padding before the children are measured. */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density.takeIf { it > 0f } ?: 1f
        val fontScale = resources.configuration.fontScale
        val widthPx = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0
        else MeasureSpec.getSize(widthMeasureSpec)
        val heightDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else MeasureSpec.getSize(heightMeasureSpec) / density

        val shortPane = SecondaryScreensPassAResponsivePolicy.isShortPane(heightDp)
        if (shortPane != shortPanePadding) {
            shortPanePadding = shortPane
            setPadding(
                paddingLeft,
                context.dp(if (shortPane) DualDexTheme.Spacing.compact else DualDexTheme.Spacing.standard),
                paddingRight,
                context.dp(if (shortPane) DualDexTheme.Spacing.compact else DualDexTheme.Spacing.major)
            )
        }

        // The picker sits inside the screen padding and one surface card's padding.
        val cardPaddingPx = 2 * context.dp(DualDexTheme.Spacing.section)
        val gridWidthPx = if (widthPx > 0) widthPx - paddingLeft - paddingRight - cardPaddingPx else 0
        val columns = SecondaryScreensPassAResponsivePolicy.typePickerColumns(gridWidthPx / density, fontScale)
        val cellPx = SecondaryScreensPassAResponsivePolicy.typePickerCellWidthPx(
            gridWidthPx,
            context.dp(SecondaryScreensPassAResponsivePolicy.TYPE_PICKER_GAP_DP),
            columns
        )
        if (cellPx > 0 && cellPx != typeCellWidthPx) {
            typeCellWidthPx = cellPx
            (type1Buttons.values + type2Buttons.values).forEach { chip ->
                if (chip is TextView) {
                    chip.minWidth = cellPx
                    chip.maxWidth = cellPx
                }
            }
        }

        val labelPx = context.dp(SecondaryScreensPassAResponsivePolicy.matchupLabelWidthDp(fontScale))
        if (labelPx != matchupLabelWidthPx) {
            matchupLabelWidthPx = labelPx
            matchupLabels.forEach { label ->
                label.layoutParams = label.layoutParams.apply { width = labelPx }
            }
        }

        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun typeBadgeBackground(type: PokemonType, selected: Boolean): GradientDrawable {
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = context.dp(DualDexTheme.Radius.control).toFloat()
            setColor(type.colorHex.toInt())
            if (selected) {
                setStroke(context.dp(DualDexTheme.Control.focusStroke), DualDexTheme.Color.textPrimary)
            } else {
                setStroke(context.dp(DualDexTheme.Control.defaultStroke), DualDexTheme.Color.transparent)
            }
        }
    }

    private fun createSurfaceLayout(): LinearLayout {
        return LinearLayout(context).apply {
            orientation = VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.standard),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.standard)
            )
            background = DualDexComponents.surface(context)
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.dp(DualDexTheme.Spacing.section)
            }
        }
    }
}
