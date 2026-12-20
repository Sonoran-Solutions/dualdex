package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.guide.GuideLiveContext
import com.dualdex.guide.GuidePage
import com.dualdex.guide.GuideRevealStage
import com.dualdex.guide.GuideRevealState
import com.dualdex.guide.RenderedGuideCard
import com.dualdex.guide.buildCards
import com.dualdex.guide.guideAreaNote
import com.dualdex.guide.supportedCatalogFor

/**
 * Hint-first, spoiler-safe companion guide (Wave 4 `w4-guide-tab`).
 *
 * Strictly inline (issue #178): page selection, progressive reveals, the first-open notice, and
 * empty states all render inside this hierarchy with DualDex components; no dialogs or popups.
 * The host pushes live state through [render]; taps only mutate this view's own reveal state.
 */
class GuideScreenView(context: Context) : LinearLayout(context) {

    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val standard = context.dp(DualDexTheme.Spacing.standard)
    private val touchTarget = context.dp(SecondaryScreensPassBResponsivePolicy.TOUCH_TARGET_DP)
    private val fontScale: Float get() = resources.configuration.fontScale

    /** Responsive state applied in [onMeasure]; each flag only rebuilds what it controls on a flip. */
    private var controlsInScroll = false
    private var wrappedPages = false
    private var stackedCardPills = false
    /**
     * The search field took focus while the controls were pinned and the IME then made the pane
     * short: the block cannot move into the scroll body without dropping the IME, so the chrome
     * above the search row is hidden until focus leaves or the pane grows back.
     */
    private var compactSearchChromeForIme = false
    /** Whether [refresh] wants the first-open notice shown; applied unless the IME compacted the chrome. */
    private var noticeWanted = false

    private val revealState = GuideRevealState()
    private val dismissedNoticeRoms = HashSet<String>()
    private var liveContext: GuideLiveContext? = null
    private var romKey: String? = null
    private var activePage = GuidePage.HERE
    private var searchQuery = ""
    private var spoilerSafe = true

    private val subtitle: TextView
    private val spoilerPill: TextView
    private val noticeBanner: LinearLayout
    private val pageButtons = LinkedHashMap<GuidePage, TextView>()
    private val searchInput: EditText
    private val clearSearchBtn: TextView
    private val areaNote: TextView
    private val listContainer: LinearLayout
    private val listScroll: ScrollView
    private val controlsBlock: LinearLayout
    /** Header and page tabs above the search row; hidden while [compactSearchChromeForIme]. */
    private val imeCollapsibleChrome: List<View>
    private val scrollBody: LinearLayout
    private val pageRow: ChipFlowLayout

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(compact, compact, compact, compact)

        // Header: title, active profile, spoiler toggle.
        val headerCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.surface(context, elevated = true)
            setPadding(standard, compact, standard, compact)
        }
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Pinned above the cards on tall panes; moved into the scroll body on short ones.
        controlsBlock = LinearLayout(context).apply { orientation = VERTICAL }
        titleRow.addView(DualDexComponents.sectionTitle(context, "Guide").apply {
            isAccessibilityHeading = true
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        spoilerPill = DualDexComponents.smallButton(context, spoilerLabel()) {
            spoilerSafe = !spoilerSafe
            refresh()
        }
        titleRow.addView(spoilerPill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        headerCard.addView(titleRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        subtitle = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            setPadding(0, tight, 0, 0)
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        headerCard.addView(subtitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        controlsBlock.addView(headerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Dismissible first-open notice (once per ROM, inline).
        noticeBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = DualDexComponents.surface(context)
            setPadding(standard, tight, tight, tight)
            visibility = View.GONE
        }
        noticeBanner.addView(TextView(context).apply {
            text = NOTICE_TEXT
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.compact
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = tight })
        noticeBanner.addView(DualDexComponents.smallButton(context, "Got it", DualDexButtonStyle.GHOST) {
            romKey?.let(dismissedNoticeRoms::add)
            refresh()
        }.apply { contentDescription = "Dismiss guide notice" })
        controlsBlock.addView(noticeBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Page selector pills.
        // Equal-width cells while they fit; wraps at natural widths on narrow rails and large fonts.
        pageRow = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
            equalWidthSingleRow = true
        }
        GuidePage.values().forEach { page ->
            val pill = DualDexComponents.smallButton(context, page.label) { selectPage(page) }.apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                // After setSingleLine: it switches TextView's own minimum back to line units.
                minHeight = touchTarget
                minimumHeight = touchTarget
                contentDescription = "${page.label.lowercase()} guide page"
            }
            pageButtons[page] = pill
            pageRow.addView(pill)
        }
        controlsBlock.addView(pageRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Inline search.
        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = DualDexComponents.styledInput(context, "Search this page…").apply {
            isSingleLine = true
            minHeight = touchTarget
            minimumHeight = touchTarget
            // A pane-layout flip (and the IME-compacted chrome) waits for blur; apply it once focus leaves.
            setOnFocusChangeListener { _, focused -> if (!focused) this@GuideScreenView.requestLayout() }
        }
        clearSearchBtn = DualDexComponents.smallButton(context, "×") {
            searchInput.setText("")
        }.apply {
            contentDescription = "Clear search"
            visibility = View.GONE
        }
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                val next = s?.toString().orEmpty()
                if (next != searchQuery) {
                    searchQuery = next
                    refresh()
                }
            }
        })
        searchRow.addView(searchInput, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(clearSearchBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        controlsBlock.addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        areaNote = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(tight, 0, tight, tight)
            visibility = View.GONE
        }
        controlsBlock.addView(areaNote, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(controlsBlock, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // noticeBanner is also above the search row, but refresh() owns it; see [applyNoticeVisibility].
        imeCollapsibleChrome = listOf(headerCard, pageRow)

        listContainer = LinearLayout(context).apply { orientation = VERTICAL }
        scrollBody = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(scrollBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(listScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // The IME shrinks the whole pane; keep the focused search field on screen when it does.
        DualDexComponents.keepFocusedFieldVisibleOnShrink(this)

        refresh()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val widthDp = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else SecondaryScreensPassBResponsivePolicy.paneDp(MeasureSpec.getSize(widthMeasureSpec), density)
        val heightDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else SecondaryScreensPassBResponsivePolicy.paneDp(MeasureSpec.getSize(heightMeasureSpec), density)

        // An UNSPECIFIED (0 dp) probe keeps the adapted state instead of flipping it back and forth.
        if (widthDp > 0f) {
            val wrap = SecondaryScreensPassBResponsivePolicy.shouldWrapTabs(
                widthDp,
                fontScale,
                pageButtons.size,
                SecondaryScreensPassBResponsivePolicy.GUIDE_PAGE_MIN_TAB_WIDTH_DP
            )
            if (wrap != wrappedPages) {
                wrappedPages = wrap
                pageRow.equalWidthSingleRow = !wrap
            }
            val stackPills = SecondaryScreensPassBResponsivePolicy.shouldStackGuideCardPills(widthDp, fontScale)
            if (stackPills != stackedCardPills) {
                stackedCardPills = stackPills
                refresh()
            }
        }
        if (heightDp > 0f) {
            val scrollControls = SecondaryScreensPassBResponsivePolicy.shouldScrollHeaderControls(heightDp, fontScale)
            // Moving the block would drop focus (and the IME) from the search field, so wait for blur.
            val searchFocused = searchInput.hasFocus()
            if (scrollControls != controlsInScroll && !searchFocused) setControlsInScroll(scrollControls)
            setCompactSearchChromeForIme(scrollControls && !controlsInScroll && searchFocused)
        }
        // Before the children are measured, so this pass already uses the adapted layout.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    private fun setControlsInScroll(inScroll: Boolean) {
        controlsInScroll = inScroll
        // Removing the block clears focus inside it; restore a controller-focused header control.
        val focusedControl = controlsBlock.findFocus()?.takeIf { it !== searchInput }
        (controlsBlock.parent as? ViewGroup)?.removeView(controlsBlock)
        val params = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        if (inScroll) scrollBody.addView(controlsBlock, 0, params) else addView(controlsBlock, 0, params)
        focusedControl?.requestFocus()
    }

    /** Hides or restores the chrome above the search row; a no-op unless the state changes. */
    private fun setCompactSearchChromeForIme(compactChrome: Boolean) {
        if (compactChrome == compactSearchChromeForIme) return
        compactSearchChromeForIme = compactChrome
        val chromeVisibility = if (compactChrome) View.GONE else View.VISIBLE
        imeCollapsibleChrome.forEach { it.visibility = chromeVisibility }
        applyNoticeVisibility()
    }

    private fun applyNoticeVisibility() {
        noticeBanner.visibility = if (noticeWanted && !compactSearchChromeForIme) View.VISIBLE else View.GONE
    }

    /**
     * Pushes live state into the guide. A different [romSha256] collapses every card, clears the
     * search, returns to HERE, and restores the host's spoiler preference.
     *
     * Note: the parameter is named `context` per the guide contract, so it shadows [getContext]
     * inside this function; only guide state is touched here.
     */
    fun render(context: GuideLiveContext, romSha256: String?, profileName: String) {
        val nextRomKey = romSha256?.trim()?.lowercase()?.ifEmpty { null } ?: "profile:${context.profileId}"
        val romSwitched = revealState.resetForRom(romSha256)
        val shouldResetScroll = romSwitched || nextRomKey != romKey
        if (shouldResetScroll) {
            revealState.collapseAll()
            romKey = nextRomKey
            activePage = GuidePage.HERE
            spoilerSafe = context.spoilerSafe
            searchQuery = ""
            if (searchInput.text.isNotEmpty()) searchInput.setText("")
        }
        liveContext = context
        subtitle.text = profileName.ifBlank { context.profileId }
        refresh()
        if (shouldResetScroll) {
            listScroll.scrollTo(0, 0)
        }
    }

    private fun selectPage(page: GuidePage) {
        if (activePage == page) return
        activePage = page
        refresh()
        listScroll.scrollTo(0, 0)
    }

    private fun refresh() {
        val live = liveContext
        val effective = live?.copy(spoilerSafe = spoilerSafe)
        val supported = effective != null &&
            supportedCatalogFor(effective.profileId, effective.gameId, effective.isSupportedProfile).isNotEmpty()

        if (live == null) subtitle.text = "No game loaded"
        spoilerPill.text = spoilerLabel()
        spoilerPill.isEnabled = supported
        spoilerPill.contentDescription = if (spoilerSafe) {
            "Spoiler-safe mode on. Unseen species are hidden until you reveal an answer."
        } else {
            "Spoiler-safe mode off."
        }
        noticeWanted = supported && romKey != null && romKey !in dismissedNoticeRoms
        applyNoticeVisibility()
        pageButtons.forEach { (page, button) ->
            val selected = page == activePage
            button.isSelected = selected
            button.isEnabled = supported
            button.setTextColor(
                when {
                    !supported -> DualDexTheme.Color.textDisabled
                    selected -> DualDexTheme.Color.accent
                    else -> DualDexTheme.Color.textPrimary
                }
            )
        }
        searchInput.isEnabled = supported
        clearSearchBtn.visibility = if (searchQuery.isNotEmpty()) View.VISIBLE else View.GONE

        listContainer.removeAllViews()
        if (effective == null || !supported) {
            areaNote.visibility = View.GONE
            listContainer.addView(
                if (effective == null) {
                    DualDexComponents.emptyState(context, "Guide", "Load a game to browse hint-first progression notes.")
                } else {
                    DualDexComponents.emptyState(
                        context,
                        "Guide unavailable for this ROM",
                        "Hint-first guides are only shown for verified FireRed, Emerald, and Heart & Soul 2.0.5 profiles."
                    )
                },
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            return
        }

        val note = when (activePage) {
            GuidePage.HERE -> guideAreaNote(effective)
            GuidePage.NEXT_BOSS -> if (effective.badgeBits == null && effective.badgeCount == null) {
                com.dualdex.guide.GUIDE_BADGE_UNAVAILABLE_NOTE
            } else null
            else -> null
        }
        areaNote.text = note.orEmpty()
        areaNote.visibility = if (note != null) View.VISIBLE else View.GONE

        val cards = buildCards(activePage, effective, revealState, searchQuery)
        if (cards.isEmpty()) {
            listContainer.addView(
                DualDexComponents.emptyState(context, "No matching entries", "Try a different search on this page."),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            )
            return
        }
        cards.forEach { card ->
            listContainer.addView(buildCardView(card), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = tight
            })
        }
    }

    private fun buildCardView(card: RenderedGuideCard): View {
        val open = card.stage != GuideRevealStage.COLLAPSED
        val page = activePage
        val cardView = LinearLayout(context).apply {
            orientation = VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(standard, compact, compact, compact)
            background = DualDexComponents.controlBackground(context, DualDexButtonStyle.SECONDARY, selected = open)
            isSelected = open
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            contentDescription = buildString {
                append(card.displayTitle)
                if (card.isDone) append(", done")
                if (card.isNextBoss) append(", next boss")
                if (card.isInParty) append(", in your party")
                if (card.isCurrentArea) append(", current area")
                card.visibleHint?.let { append(". Hint: ").append(it) }
                card.visibleAnswer?.let { append(". Answer: ").append(it) }
                append(". ").append(card.nextTapLabel)
            }
            setOnClickListener {
                revealState.tap(page, card.entry.id)
                refresh()
            }
        }

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }
        val pills = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            if (card.isDone) addView(pill("✓", DualDexTheme.Color.success, filled = false))
            if (card.isNextBoss) addView(pill("NEXT", DualDexTheme.Color.onAccent, filled = true))
            if (card.isInParty) addView(pill("IN PARTY", DualDexTheme.Color.accent, filled = false))
            if (card.isCurrentArea) addView(pill("HERE", DualDexTheme.Color.accent, filled = false))
        }
        if (pills.childCount > 0) {
            if (stackedCardPills) {
                // Narrow rails: pills get their own line so the title keeps the full card width.
                cardView.addView(pills, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = tight
                })
            } else {
                topRow.addView(pills, pillParams())
            }
        }
        topRow.addView(TextView(context).apply {
            text = card.displayTitle
            setTextColor(
                when {
                    card.isTitleMasked -> DualDexTheme.Color.textSecondary
                    card.isDone && !open -> DualDexTheme.Color.textSecondary
                    else -> DualDexTheme.Color.textPrimary
                }
            )
            textSize = DualDexTheme.Type.body
            typeface = Typeface.DEFAULT_BOLD
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = tight })
        topRow.addView(TextView(context).apply {
            text = tagLabel(card.stage)
            setTextColor(if (open) DualDexTheme.Color.accent else DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            typeface = DualDexTheme.Type.device
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            isSingleLine = true
        }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        cardView.addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        card.visibleHint?.let { cardView.addView(revealPanel("HINT", it), panelParams()) }
        card.visibleAnswer?.let { cardView.addView(revealPanel("ANSWER", it), panelParams()) }
        return cardView
    }

    private fun revealPanel(label: String, body: String): View = LinearLayout(context).apply {
        orientation = VERTICAL
        background = DualDexComponents.surface(context)
        setPadding(compact, tight, compact, compact)
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        addView(DualDexComponents.microLabel(context, label), LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })
        addView(TextView(context).apply {
            text = body
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun pill(label: String, textColor: Int, filled: Boolean): TextView = TextView(context).apply {
        text = label
        setTextColor(textColor)
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = true
        setPadding(compact, context.dp(2), compact, context.dp(2))
        background = DualDexComponents.roundedDrawable(
            context,
            if (filled) DualDexTheme.Color.accent else DualDexTheme.Color.surface,
            DualDexTheme.Radius.pill,
            if (filled) DualDexTheme.Color.accent else DualDexTheme.Color.border
        )
    }

    private fun pillParams() = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { marginEnd = tight }

    private fun panelParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = tight }

    private fun spoilerLabel(): String = if (spoilerSafe) "Spoilers: Safe" else "Spoilers: Off"

    private fun tagLabel(stage: GuideRevealStage): String = when (stage) {
        GuideRevealStage.COLLAPSED -> "HINT ▸"
        GuideRevealStage.HINT -> "ANSWER ▸"
        GuideRevealStage.ANSWER -> "HIDE ▴"
    }

    private companion object {
        const val NOTICE_TEXT = "Hint-first companion guide — tap any card once for a hint, twice for the full answer."
    }
}
