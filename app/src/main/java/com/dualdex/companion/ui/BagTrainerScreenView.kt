package com.dualdex.companion.ui

import android.content.Context
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.pokemon.BagPocketType
import com.dualdex.pokemon.BagSnapshot
import com.dualdex.pokemon.BagTrainerLogic
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.TrainerCardSnapshot

/** Pure wording and pocket matching for [BagTrainerScreenView]. */
internal object BagTrainerScreenModel {
    fun badgeSummary(earned: Int, total: Int): String = when {
        total == 0 -> "Badges: not available for this game"
        earned == total -> "Badges  $earned / $total · All earned"
        else -> "Badges  $earned / $total"
    }

    /** Matches per pocket for [query], so a search can point at pockets other than the open one. */
    fun matchCounts(bag: BagSnapshot, query: String, gameId: Int, pack: GameDataPack): Map<BagPocketType, Int> =
        BagPocketType.values().associateWith {
            BagTrainerLogic.filterPocketItems(bag.itemsIn(it), query, gameId, pack).size
        }

    /** Text under the search box, or empty when the open pocket's rows need no explanation. */
    fun itemStatus(pocket: BagPocketType, pocketSize: Int, query: String, matches: Map<BagPocketType, Int>): String {
        val here = matches[pocket] ?: 0
        if (query.isBlank()) return if (pocketSize == 0) "This pocket is empty." else ""
        val elsewhere = matches.filter { (other, count) -> other != pocket && count > 0 }
            .entries.joinToString(", ") { (other, count) -> "${other.label} ($count)" }
        val local = if (here == 0) "No matches in ${pocket.label}." else "$here of $pocketSize in ${pocket.label}."
        return if (elsewhere.isEmpty()) local else "$local Also in: $elsewhere."
    }
}

class BagTrainerScreenView(context: Context) : LinearLayout(context) {
    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val standard = context.dp(DualDexTheme.Spacing.standard)
    private val touchTarget = context.dp(SecondaryScreensPassBResponsivePolicy.TOUCH_TARGET_DP)
    private val fontScale: Float get() = resources.configuration.fontScale
    /** Applied in [onMeasure]; the pocket strip is only rebuilt when the flag flips. */
    private var wrappedPocketTabs = false

    private val status = label("Load a ROM to view the Trainer Card and Bag.").apply {
        background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.elevatedSurface)
        setPadding(standard, compact, standard, compact)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val trainerNotice = label("Trainer Card data is unavailable.")
    private val trainerDetails = LinearLayout(context).apply { orientation = VERTICAL }
    private val name = DualDexComponents.sectionTitle(context, "")
    private val gender = label("", DualDexTheme.Type.meta).apply {
        background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
        setPadding(compact, tight, compact, tight)
        isSingleLine = true
    }
    // One label per fact in a wrapping strip: a narrow rail breaks between facts, never inside one.
    private val trainerId = label("", DualDexTheme.Type.meta)
    private val money = label("", DualDexTheme.Type.meta)
    private val playTime = label("", DualDexTheme.Type.meta)
    private val stats = ChipFlowLayout(context, hGap = standard, vGap = tight).apply {
        addView(trainerId)
        addView(money)
        addView(playTime)
    }
    private val dex = label("", DualDexTheme.Type.meta)
    private val badgeSummary = label("", DualDexTheme.Type.meta)
    private val badgeMeter = SegmentedMeterView(context, segments = 8)
    private val badges = ChipFlowLayout(context, hGap = tight, vGap = compact)
    private var shownBadges: Pair<Int, Int>? = null
    private val trainerSection = DualDexComponents.surfaceCard(context, elevated = true).apply {
        background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.elevatedSurface)
        context.dp(DualDexTheme.Spacing.section).let { setPadding(it, it, it, it) }
    }

    private var selectedPocket = BagPocketType.ITEMS
    private var bagSnapshot: BagSnapshot? = null
    private var gameId = 0
    private var pack: GameDataPack? = null
    private val bagNotice = label("Bag data is unavailable.")
    private val bagDetails = LinearLayout(context).apply { orientation = VERTICAL }
    private val pocketButtons = BagPocketType.values().associateWith { pocket ->
        DualDexComponents.smallButton(context, pocket.label) {
            selectedPocket = pocket
            renderBagItems()
        }.apply {
            setPadding(tight, tight, tight, tight)
            minHeight = touchTarget
            minimumHeight = touchTarget
        }
    }
    /** Equal-width cells while they fit; wraps at natural widths on narrow rails and large fonts. */
    private val pocketTabs = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
        equalWidthSingleRow = true
    }
    private val search = DualDexComponents.styledInput(context, "Search items by name or #ID").apply {
        isSingleLine = true
        // After setSingleLine: it switches TextView's own minimum back to line units.
        minHeight = touchTarget
        minimumHeight = touchTarget
    }
    private val clearSearch = DualDexComponents.smallButton(context, "×") { search.setText("") }.apply {
        contentDescription = "Clear item search"
        visibility = View.GONE
    }
    private val itemStatus = label("").apply {
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
    }
    private val itemRows = LinearLayout(context).apply { orientation = VERTICAL }
    private val bagSection = DualDexComponents.surfaceCard(context, elevated = true).apply {
        background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.elevatedSurface)
        context.dp(DualDexTheme.Spacing.section).let { setPadding(it, it, it, it) }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(compact, compact, compact, compact)

        trainerSection.addView(DualDexComponents.sectionTitle(context, "Trainer Card").apply {
            isAccessibilityHeading = true
        }, sectionTitleParams())
        trainerSection.addView(trainerNotice)
        trainerDetails.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(name, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(gender)
        })
        trainerDetails.addView(stats, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = tight
        })
        trainerDetails.addView(dex)
        trainerDetails.addView(badgeSummary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = compact
        })
        trainerDetails.addView(badgeMeter, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(8)).apply {
            topMargin = tight
        })
        trainerDetails.addView(badges, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = compact
        })
        trainerSection.addView(trainerDetails)
        trainerSection.visibility = View.GONE

        bagSection.addView(DualDexComponents.sectionTitle(context, "Bag").apply {
            isAccessibilityHeading = true
        }, sectionTitleParams())
        bagSection.addView(bagNotice)
        pocketButtons.values.forEach { pocketTabs.addView(it) }
        bagDetails.addView(pocketTabs, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = compact
        })
        bagDetails.addView(LinearLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(search, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(clearSearch, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = tight
            })
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = compact
        })
        bagDetails.addView(itemStatus)
        bagDetails.addView(itemRows)
        bagSection.addView(bagDetails)
        bagSection.visibility = View.GONE

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) = renderBagItems()
        })
        addView(ScrollView(context).apply {
            addView(LinearLayout(context).apply {
                orientation = VERTICAL
                addView(status)
                addView(trainerSection, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = compact
                })
                addView(bagSection)
            })
            // The IME shrinks the pane; keep the focused item search on screen when it does.
            DualDexComponents.keepFocusedFieldVisibleOnShrink(this)
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val widthDp = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else SecondaryScreensPassBResponsivePolicy.paneDp(
            MeasureSpec.getSize(widthMeasureSpec), resources.displayMetrics.density
        )
        // An UNSPECIFIED (0 dp) probe keeps the adapted strip instead of flipping it back and forth.
        if (widthDp > 0f) {
            val wrap = SecondaryScreensPassBResponsivePolicy.shouldWrapTabs(
                widthDp,
                fontScale,
                pocketButtons.size,
                SecondaryScreensPassBResponsivePolicy.BAG_POCKET_MIN_TAB_WIDTH_DP
            )
            if (wrap != wrappedPocketTabs) {
                wrappedPocketTabs = wrap
                pocketTabs.equalWidthSingleRow = !wrap
                val horizontal = context.dp(SecondaryScreensPassBResponsivePolicy.tabHorizontalPaddingDp(wrap))
                pocketButtons.values.forEach { it.setPadding(horizontal, tight, horizontal, tight) }
            }
        }
        // Before the children are measured, so this pass already uses the adapted strip.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun render(
        trainerCard: TrainerCardSnapshot?,
        bag: BagSnapshot?,
        pokedexCaught: Int?,
        pokedexSeen: Int?,
        gameId: Int,
        pack: GameDataPack,
        romLoaded: Boolean,
        layoutSupported: Boolean,
        profileName: String
    ) {
        val notice = when {
            !romLoaded -> "Load a ROM to view the Trainer Card and Bag."
            !layoutSupported -> {
                val profile = profileName.ifBlank { "this ROM" }
                "Trainer Card and Bag are unavailable. The save layout for $profile is unverified."
            }
            trainerCard == null && bag == null -> "Save data is unavailable. Enter the game to read it."
            else -> null
        }
        val showSections = notice == null
        status.text = notice.orEmpty()
        status.visibility = if (showSections) View.GONE else View.VISIBLE
        trainerSection.visibility = if (showSections) View.VISIBLE else View.GONE
        bagSection.visibility = if (showSections) View.VISIBLE else View.GONE
        renderTrainer(trainerCard.takeIf { showSections }, pokedexCaught, pokedexSeen, gameId)

        val visibleBag = bag.takeIf { showSections }
        bagNotice.visibility = if (visibleBag == null) View.VISIBLE else View.GONE
        bagDetails.visibility = if (visibleBag == null) View.GONE else View.VISIBLE
        if (bagSnapshot != visibleBag || this.gameId != gameId || this.pack !== pack) {
            bagSnapshot = visibleBag
            this.gameId = gameId
            this.pack = pack
            renderBagItems()
        }
    }

    private fun renderTrainer(card: TrainerCardSnapshot?, caught: Int?, seen: Int?, gameId: Int) {
        trainerNotice.visibility = if (card == null) View.VISIBLE else View.GONE
        trainerDetails.visibility = if (card == null) View.GONE else View.VISIBLE
        if (card == null) return

        name.text = card.playerName
        gender.text = if (card.isFemale) "Female" else "Male"
        trainerId.text = "ID No. ${card.formattedTrainerId}"
        money.text = card.formattedMoney
        playTime.text = "Play time ${card.formattedPlayTime}"
        dex.text = when {
            caught != null && seen != null -> "Pokédex  $caught caught · $seen seen"
            caught != null -> "Pokédex  $caught caught"
            seen != null -> "Pokédex  $seen seen"
            else -> ""
        }
        dex.visibility = if (dex.text.isEmpty()) View.GONE else View.VISIBLE

        val badgeState = gameId to card.badgeBits
        if (shownBadges == badgeState) return
        shownBadges = badgeState
        badges.removeAllViews()
        val badgeNames = BagTrainerLogic.badgeNamesForGame(gameId)
        val earnedCount = badgeNames.indices.count(card::hasBadge)
        badgeSummary.text = BagTrainerScreenModel.badgeSummary(earnedCount, badgeNames.size)
        badgeMeter.visibility = if (badgeNames.isEmpty()) View.GONE else View.VISIBLE
        badgeMeter.setValue(earnedCount, badgeNames.size, DualDexTheme.Color.success)
        badgeNames.forEachIndexed { index, badge ->
            val earned = card.hasBadge(index)
            badges.addView(label(if (earned) "●\n$badge" else "○\n$badge").apply {
                gravity = Gravity.CENTER
                minWidth = context.dp(SecondaryScreensPassBResponsivePolicy.fontScaledDp(
                    SecondaryScreensPassBResponsivePolicy.TRAINER_BADGE_CHIP_MIN_WIDTH_DP, fontScale
                ))
                if (earned) setTextColor(DualDexTheme.Color.success)
                contentDescription = "$badge badge, ${if (earned) "earned" else "unearned"}"
            })
        }
    }

    private fun renderBagItems() {
        itemRows.removeAllViews()
        val bag = bagSnapshot ?: return
        val activePack = pack ?: return
        val query = search.text.toString()
        val searching = query.isNotBlank()
        clearSearch.visibility = if (query.isEmpty()) View.GONE else View.VISIBLE
        val matches = BagTrainerScreenModel.matchCounts(bag, query, gameId, activePack)
        pocketButtons.forEach { (pocket, button) ->
            val total = bag.itemsIn(pocket).size
            val found = matches[pocket] ?: 0
            button.text = if (searching) "${pocket.label}\n$found/$total" else "${pocket.label}\n$total"
            button.isSelected = pocket == selectedPocket
            button.contentDescription = if (searching) {
                "${pocket.label} pocket, $found of $total items match"
            } else {
                "${pocket.label} pocket, $total ${if (total == 1) "item" else "items"}"
            }
        }
        val slots = bag.itemsIn(selectedPocket)
        val items = BagTrainerLogic.filterPocketItems(slots, query, gameId, activePack)
        itemStatus.text = BagTrainerScreenModel.itemStatus(selectedPocket, slots.size, query, matches)
        itemStatus.visibility = if (itemStatus.text.isEmpty()) View.GONE else View.VISIBLE
        items.forEach { (slot, itemName) ->
            itemRows.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
                setPadding(standard, compact, standard, compact)
                // The name takes the flexible width and wraps; the quantity keeps its full width.
                addView(label(itemName, DualDexTheme.Type.body).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(label("×${slot.quantity}", DualDexTheme.Type.meta).apply {
                    typeface = DualDexTheme.Type.device
                    isSingleLine = true
                    setPadding(compact, 0, 0, 0)
                    contentDescription = "Quantity ${slot.quantity}"
                })
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = tight
            })
        }
    }

    private fun sectionTitleParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
        bottomMargin = compact
    }

    private fun label(value: String, size: Float = DualDexTheme.Type.compact) = TextView(context).apply {
        text = value
        textSize = size
        setTextColor(DualDexTheme.Color.textPrimary)
    }
}
