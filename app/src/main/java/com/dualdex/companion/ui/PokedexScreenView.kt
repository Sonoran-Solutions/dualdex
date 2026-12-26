package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.PokedexEntry
import com.dualdex.pokemon.PokedexFilter
import com.dualdex.pokemon.PokedexLogic
import com.dualdex.pokemon.PokedexRegionMode
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.RomIconDecoder
import com.dualdex.search.CompanionSearchEngine
import com.dualdex.search.SpeciesSearchFilter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal object PokedexScreenFilter {
    /**
     * Type pills for this list, in type-chart order, so no pill is a dead end. Spoiler-masked species
     * contribute nothing: a pill for a type only they have would reveal it.
     */
    fun typeChoices(
        dexNumbers: List<Int>,
        pack: GameDataPack,
        snapshot: PokedexSnapshot?,
        spoilerSafe: Boolean
    ): List<PokemonType> =
        PokedexLogic.buildEntries(dexNumbers, pack, snapshot, spoilerSafe = spoilerSafe)
            .filterNot { it.spoilerMasked }
            .flatMap { listOfNotNull(it.species.type1, it.species.type2) }
            .toSortedSet().toList()

    fun emptyDetail(
        filter: SpeciesSearchFilter,
        liveActive: Boolean,
        spoilerSafe: Boolean
    ): String = when {
        !liveActive && filter.status != PokedexFilter.ALL ->
            "Live Pokédex data is not active for this ROM. Switch to All to browse reference species."
        liveActive && spoilerSafe && filter.types.isNotEmpty() ->
            "No seen species match. Types of unseen species stay hidden while Spoilers is set to Hide."
        filter.hasStatFilter ->
            "No species match. Species without verified base stats never match a base stat total filter."
        else -> "No species match the current filters or search."
    }
}

/**
 * Live Pokédex companion screen (issue #154 §3).
 *
 * Strictly 100% inline (issue #178 compliant): filters, search, status notices, and species detail
 * panes render inline inside this view hierarchy without modal overlays or floating popups.
 */
class PokedexScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context), CompanionBackHandler {

    /** Crisp nearest-neighbor 32x32 pixel-art mini-icon renderer (`isFilterBitmap = false`). */
    private class PixelIconView(context: Context) : View(context) {
        private val blitPaint = Paint().apply {
            isFilterBitmap = false
            isAntiAlias = false
            isDither = false
        }
        private val dstRect = Rect()
        private var bitmap: Bitmap? = null

        fun setIconBitmap(bmp: Bitmap?) {
            if (bitmap === bmp) return
            bitmap = bmp
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val bmp = bitmap ?: return
            if (bmp.isRecycled || width <= 0 || height <= 0) return
            val size = minOf(width, height)
            val left = (width - size) / 2
            val top = (height - size) / 2
            dstRect.set(left, top, left + size, top + size)
            canvas.drawBitmap(bmp, null, dstRect, blitPaint)
        }
    }

    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val standard = context.dp(DualDexTheme.Spacing.standard)
    private val touchTarget = context.dp(SecondaryScreensPassBResponsivePolicy.TOUCH_TARGET_DP)

    private var regionMode: PokedexRegionMode = PokedexRegionMode.REGIONAL
    private var regionUserSelected = false
    private var activeFilter = PokedexFilter.ALL
    /** What the type pills were built from; they are rebuilt only when the game or list changes. */
    private var typePillSource: List<Any?>? = null
    private var searchQuery: String = ""
    /** At most two; both must match (dual-type AND). */
    private val selectedTypes = LinkedHashSet<PokemonType>()
    private var minBst = 0
    private var facetsExpanded = false
    private var spoilerSafe: Boolean = true
    private var selectedDexNum: Int? = null
    private val detailFocus = DetailFocus()
    private var visibleLimit: Int = PAGE_SIZE
    private var lastRomShaForBitmaps: String? = null
    private var lastIconBindingGen: Long = -1L
    private val bitmapCache = HashMap<Int, Bitmap>()
    private var silhouetteBitmap: Bitmap? = null
    private var viewScope: CoroutineScope? = null

    /** Responsive state applied in [onMeasure]; each flag only rebuilds what it controls on a flip. */
    private var controlsInScroll = false
    private var stackedHeaderActions = false
    private var wrappedFilters = false
    /**
     * The search field took focus while the controls were pinned and the IME then made the pane
     * short: the block cannot move into the scroll body without dropping the IME, so the chrome
     * above the search row is hidden until focus leaves or the pane grows back.
     */
    private var compactSearchChromeForIme = false
    private val fontScale: Float get() = resources.configuration.fontScale

    private val controlsBlock: LinearLayout
    /** Everything in [controlsBlock] above the search row; hidden while [compactSearchChromeForIme]. */
    private val imeCollapsibleChrome: List<View>
    private val scrollBody: LinearLayout
    private val titleRow: LinearLayout
    private val titleView: TextView
    private val headerActions: ChipFlowLayout
    private val filterRow: ChipFlowLayout
    private val counterSummary: TextView
    private val counterText: LiveText
    private val progressMeter: SegmentedMeterView
    private val noticeBanner: TextView
    private val regionToggle: DualDexSegmentedControl
    private val spoilerBtn: TextView
    private val filterButtons = LinkedHashMap<PokedexFilter, TextView>()
    private val typeButtons = LinkedHashMap<PokemonType?, TextView>()
    private val typePills = LinearLayout(context).apply { orientation = HORIZONTAL }
    private val typeStrip = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(typePills)
    }
    private val searchInput: EditText
    private val clearSearchBtn: TextView
    private val facetToggle: TextView
    private val facetPanel: LinearLayout
    private val bstChips = LinkedHashMap<Int, TextView>()
    private val detailCard: LinearLayout
    private val listContainer: LinearLayout
    private val listScroll: ScrollView

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)
        setPadding(compact, compact, compact, compact)

        // Header card: title, Refresh, Spoilers toggle, Seen/Caught counters, progress bar, notice.
        val headerCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.elevatedSurface)
            setPadding(standard, compact, standard, compact)
        }
        // Pinned above the list on tall panes; moved into the scroll body on short ones.
        controlsBlock = LinearLayout(context).apply { orientation = VERTICAL }
        titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleView = DualDexComponents.sectionTitle(context, "Pokédex").apply {
            isAccessibilityHeading = true
        }
        titleRow.addView(titleView, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        spoilerBtn = DualDexComponents.smallButton(context, "Spoilers: Hide") {
            spoilerSafe = !spoilerSafe
            refreshUI()
        }
        val refreshBtn = DualDexComponents.smallButton(context, "Refresh") {
            viewModel.refreshPokedex()
            refreshUI()
        }
        // The two actions wrap as a group, and stack under the title on narrow rails.
        headerActions = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
            addView(spoilerBtn)
            addView(refreshBtn)
        }
        titleRow.addView(headerActions, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        headerCard.addView(titleRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        counterSummary = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            setPadding(0, tight, 0, tight)
        }
        counterText = LiveText(counterSummary)
        headerCard.addView(counterSummary, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        progressMeter = SegmentedMeterView(context, segments = 24)
        headerCard.addView(progressMeter, LayoutParams(LayoutParams.MATCH_PARENT, context.dp(8)))

        noticeBanner = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(0, tight, 0, 0)
            visibility = View.GONE
        }
        headerCard.addView(noticeBanner, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        controlsBlock.addView(headerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Controls: Regional/National toggle + Filter pills + Inline search box.
        regionToggle = DualDexComponents.segmentedControl(
            context,
            listOf(PokedexRegionMode.REGIONAL.label, PokedexRegionMode.NATIONAL.label),
            initialIndex = 0
        ) { idx ->
            regionUserSelected = true
            regionMode = if (idx == 1) PokedexRegionMode.NATIONAL else PokedexRegionMode.REGIONAL
            visibleLimit = PAGE_SIZE
            refreshUI()
        }
        controlsBlock.addView(regionToggle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Equal-width cells while they fit; wraps at natural widths on narrow rails and large fonts.
        filterRow = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
            equalWidthSingleRow = true
        }
        listOf(PokedexFilter.ALL, PokedexFilter.CAUGHT, PokedexFilter.SEEN, PokedexFilter.UNSEEN).forEach { filter ->
            val pill = DualDexComponents.smallButton(context, filter.label) {
                activeFilter = filter
                visibleLimit = PAGE_SIZE
                refreshUI()
            }.apply {
                isSingleLine = true
                ellipsize = TextUtils.TruncateAt.END
                minHeight = touchTarget
                minimumHeight = touchTarget
                contentDescription = "Filter: ${filter.label}"
            }
            filterButtons[filter] = pill
            filterRow.addView(pill)
        }
        controlsBlock.addView(filterRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })
        controlsBlock.addView(typeStrip, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = DualDexComponents.styledInput(context, "Search #, species, or type…").apply {
            isSingleLine = true
            // After setSingleLine: it switches TextView's own minimum back to line units.
            minHeight = touchTarget
            minimumHeight = touchTarget
            // A pane-layout flip (and the IME-compacted chrome) waits for blur; apply it once focus leaves.
            setOnFocusChangeListener { _, focused -> if (!focused) this@PokedexScreenView.requestLayout() }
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
                    visibleLimit = PAGE_SIZE
                    clearSearchBtn.visibility = if (next.isNotEmpty()) View.VISIBLE else View.GONE
                    refreshUI()
                }
            }
        })
        searchRow.addView(searchInput, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        searchRow.addView(clearSearchBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        facetToggle = DualDexComponents.smallButton(context, "Base stats") { toggleFacets() }
        searchRow.addView(facetToggle, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        controlsBlock.addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })
        addView(controlsBlock, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        // refreshUI only toggles noticeBanner inside headerCard, never these, so typing keeps them hidden.
        imeCollapsibleChrome = listOf(headerCard, regionToggle, filterRow, typeStrip)

        // Scrollable content hosting the inline detail card + species rows.
        scrollBody = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        facetPanel = buildFacetPanel()
        scrollBody.addView(facetPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = compact
        })
        detailCard = LinearLayout(context).apply {
            orientation = VERTICAL
            background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.elevatedSurface)
            setPadding(standard, compact, standard, compact)
            visibility = View.GONE
        }
        scrollBody.addView(detailCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = compact
        })
        listContainer = LinearLayout(context).apply {
            orientation = VERTICAL
        }
        scrollBody.addView(listContainer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        listScroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            addView(scrollBody, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        addView(listScroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        // The IME shrinks the whole pane; keep the focused search field on screen when it does.
        DualDexComponents.keepFocusedFieldVisibleOnShrink(this)

        refreshUI()
    }

    private fun toggleFacets() {
        facetsExpanded = !facetsExpanded
        refreshUI()
        // The panel opens at the top of the scroll body, which may be scrolled away.
        if (facetsExpanded) listScroll.post { scrollToSection(facetPanel.top) }
    }

    /** Built once so controller focus survives list rebuilds. */
    private fun buildFacetPanel(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        visibility = View.GONE
        addView(DualDexComponents.microLabel(context, "BASE STAT TOTAL"))
        val bstFlow = ChipFlowLayout(context, hGap = tight, vGap = tight)
        BST_STEPS.forEach { step ->
            val chip = DualDexComponents.smallButton(context, if (step == 0) "Any" else "$step+") {
                minBst = step
                visibleLimit = PAGE_SIZE
                refreshUI()
            }.apply {
                contentDescription = if (step == 0) "Any base stat total" else "Base stat total $step or higher"
            }
            bstChips[step] = chip
            bstFlow.addView(chip)
        }
        addView(bstFlow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = tight })
    }

    private fun updateFacetControls() {
        bstChips.forEach { (step, chip) -> styleFacetChip(chip, step == minBst) }
        facetToggle.text = if (minBst > 0) "Stats $minBst+" else "Base stats"
        val selection = if (minBst > 0) "$minBst or higher" else "any total"
        facetToggle.contentDescription =
            "Base stat total, $selection, ${if (facetsExpanded) "expanded" else "collapsed"}"
        styleFacetChip(facetToggle, facetsExpanded || minBst > 0)
        facetPanel.visibility = if (facetsExpanded) View.VISIBLE else View.GONE
    }

    private fun styleFacetChip(chip: TextView, selected: Boolean) {
        chip.isSelected = selected
        chip.setTextColor(if (selected) DualDexTheme.Color.accent else DualDexTheme.Color.textPrimary)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val density = resources.displayMetrics.density
        val widthDp = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else SecondaryScreensPassBResponsivePolicy.paneDp(MeasureSpec.getSize(widthMeasureSpec), density)
        val heightDp = if (MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED) 0f
        else SecondaryScreensPassBResponsivePolicy.paneDp(MeasureSpec.getSize(heightMeasureSpec), density)

        // An UNSPECIFIED (0 dp) probe keeps the adapted state instead of flipping it back and forth.
        if (widthDp > 0f) {
            val stack = SecondaryScreensPassBResponsivePolicy.shouldStackHeaderActions(widthDp, fontScale)
            if (stack != stackedHeaderActions) {
                stackedHeaderActions = stack
                titleRow.orientation = if (stack) VERTICAL else HORIZONTAL
                titleView.layoutParams = if (stack) {
                    LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = tight }
                } else {
                    LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
                }
                headerActions.layoutParams = LayoutParams(
                    if (stack) LayoutParams.MATCH_PARENT else LayoutParams.WRAP_CONTENT,
                    LayoutParams.WRAP_CONTENT
                )
            }
            val wrap = SecondaryScreensPassBResponsivePolicy.shouldWrapTabs(
                widthDp,
                fontScale,
                filterButtons.size,
                SecondaryScreensPassBResponsivePolicy.POKEDEX_FILTER_MIN_TAB_WIDTH_DP
            )
            if (wrap != wrappedFilters) {
                wrappedFilters = wrap
                filterRow.equalWidthSingleRow = !wrap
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

    /** Hides or restores [imeCollapsibleChrome]; a no-op unless the state changes. */
    private fun setCompactSearchChromeForIme(compactChrome: Boolean) {
        if (compactChrome == compactSearchChromeForIme) return
        compactSearchChromeForIme = compactChrome
        val chromeVisibility = if (compactChrome) View.GONE else View.VISIBLE
        imeCollapsibleChrome.forEach { it.visibility = chromeVisibility }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewScope?.cancel()
        viewScope = CoroutineScope(Dispatchers.Main + SupervisorJob()).also { scope ->
            scope.launch { viewModel.pokedexSnapshot.collectLatest { refreshUI() } }
            scope.launch { viewModel.activeProfile.collectLatest { refreshUI() } }
            scope.launch { viewModel.activeRomIdentity.collectLatest { refreshUI() } }
            scope.launch { viewModel.runtimeRomTrust.collectLatest { refreshUI() } }
        }
        viewModel.refreshPokedex()
        refreshUI()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        viewScope?.cancel()
        viewScope = null
        listContainer.removeAllViews()
        detailCard.removeAllViews()
        detailCard.visibility = View.GONE
        recycleBitmaps()
    }

    fun refreshUI() {
        val render = viewModel.pokedexRenderSnapshot()
        val visual = render.visual
        val currentSha = visual.romSha256.orEmpty()
        val currentIconGen = visual.iconBindingGeneration
        if (currentSha != lastRomShaForBitmaps) {
            recycleBitmaps()
            lastRomShaForBitmaps = currentSha
            lastIconBindingGen = currentIconGen
            regionUserSelected = false
            selectedDexNum = null
            selectedTypes.clear()
            minBst = 0
            visibleLimit = PAGE_SIZE
        } else if (currentIconGen != lastIconBindingGen) {
            recycleBitmaps()
            lastIconBindingGen = currentIconGen
        }

        val snapshot = render.pokedexSnapshot
        val gameId = render.activeGameId
        val pack = visual.pack
        val trust = render.runtimeRomTrust

        if (!regionUserSelected && snapshot != null) {
            regionMode = if (snapshot.nationalUnlocked) {
                PokedexRegionMode.NATIONAL
            } else {
                PokedexRegionMode.REGIONAL
            }
        }
        regionToggle.setSelectedIndex(if (regionMode == PokedexRegionMode.NATIONAL) 1 else 0)

        filterButtons.forEach { (filter, btn) ->
            val selected = filter == activeFilter
            btn.isSelected = selected
            btn.setTextColor(if (selected) DualDexTheme.Color.accent else DualDexTheme.Color.textPrimary)
        }
        updateFacetControls()
        spoilerBtn.isEnabled = snapshot != null
        spoilerBtn.text = if (spoilerSafe) "Spoilers: Hide" else "Spoilers: Show"

        val maxEntries = PokedexLogic.defaultMaxEntries(gameId, snapshot, pack)
        val dexNumbers = PokedexLogic.dexNumbers(regionMode, gameId, maxEntries)
        val dexTotal = dexNumbers.size.coerceAtLeast(1)
        syncTypePills(pack, dexNumbers, snapshot)

        if (snapshot != null) {
            val seenInView = snapshot.seenInList(dexNumbers)
            val caughtInView = snapshot.caughtInList(dexNumbers)
            val pct = PokedexLogic.completionPercent(caughtInView, dexTotal)
            val dexScope = if (regionMode == PokedexRegionMode.NATIONAL) {
                if (snapshot.nationalUnlocked) "National" else "National (Locked)"
            } else {
                "Regional"
            }
            counterText.set("$dexScope · Seen $seenInView/$dexTotal · Caught $caughtInView/$dexTotal ($pct%)")
            progressMeter.setValue(caughtInView, dexTotal, DualDexTheme.Color.success)
            noticeBanner.visibility = View.GONE
        } else {
            counterText.set("Reference Pokédex · ${dexTotal} entries (${regionMode.label})")
            progressMeter.setValue(0, dexTotal, DualDexTheme.Color.accent)
            noticeBanner.text = when {
                !render.hasActiveRom ->
                    "No ROM loaded. Browsing static species reference; load a verified vanilla FireRed or Emerald ROM for live Seen/Caught tracking."
                !trust.mayReadLiveMemory ->
                    "Live Pokédex disabled for unverified ROM build. Reference data remains browsable."
                render.pokedexLayoutVerified ->
                    "Live Pokédex data is currently unavailable for ${render.activeProfileName} (waiting for a readable in-game save state). Reference data remains browsable."
                else ->
                    "Live Pokédex memory offsets are not yet verified for ${render.activeProfileName}. Reference data remains browsable."
            }
            noticeBanner.visibility = View.VISIBLE
        }

        val filter = SpeciesSearchFilter(
            query = searchQuery,
            types = selectedTypes,
            minBst = minBst,
            status = activeFilter
        )
        val entries = CompanionSearchEngine.searchSpecies(
            pack = pack,
            filter = filter,
            snapshot = snapshot,
            dexNumbers = dexNumbers,
            spoilerSafe = spoilerSafe
        )

        val selectedEntry = selectedDexNum?.let { target ->
            entries.firstOrNull { it.dexNum == target }
                ?: PokedexLogic.buildEntries(
                    dexRange = target..target,
                    pack = pack,
                    snapshot = snapshot,
                    spoilerSafe = spoilerSafe
                ).firstOrNull()
        }
        renderDetailCard(selectedEntry, snapshot, pack, currentSha, currentIconGen)
        renderEntriesList(entries, filter, snapshot != null, pack, currentSha, currentIconGen)
    }

    private fun syncTypePills(pack: GameDataPack, dexNumbers: List<Int>, snapshot: PokedexSnapshot?) {
        val source = listOf(pack, dexNumbers, snapshot, spoilerSafe)
        if (typePillSource != source) {
            typePillSource = source
            val types = PokedexScreenFilter.typeChoices(dexNumbers, pack, snapshot, spoilerSafe)
            selectedTypes.retainAll(types.toSet())
            if (typeButtons.keys.toList() != listOf(null) + types) {
                typeButtons.clear()
                typePills.removeAllViews()
                (listOf<PokemonType?>(null) + types).forEach { type ->
                    val name = type?.displayName ?: "All types"
                    val pill = DualDexComponents.smallButton(context, name) {
                        if (type == null) {
                            selectedTypes.clear()
                        } else if (!selectedTypes.remove(type)) {
                            if (selectedTypes.size == 2) selectedTypes.remove(selectedTypes.first())
                            selectedTypes.add(type)
                        }
                        visibleLimit = PAGE_SIZE
                        refreshUI()
                    }.apply { contentDescription = "Type filter: $name" }
                    typeButtons[type] = pill
                    typePills.addView(pill, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = tight
                    })
                }
            }
        }
        typeButtons.forEach { (type, pill) ->
            styleFacetChip(pill, if (type == null) selectedTypes.isEmpty() else type in selectedTypes)
        }
    }

    private fun clearFilters() {
        activeFilter = PokedexFilter.ALL
        selectedTypes.clear()
        minBst = 0
        visibleLimit = PAGE_SIZE
        // The text watcher refreshes only when the query actually changes.
        if (searchInput.text.isNotEmpty()) searchInput.setText("") else refreshUI()
    }

    private fun renderDetailCard(
        entry: PokedexEntry?,
        snapshot: PokedexSnapshot?,
        pack: com.dualdex.pokemon.GameDataPack,
        romSha: String,
        iconBindingGen: Long
    ) {
        detailCard.removeAllViews()
        if (entry == null) {
            detailCard.visibility = View.GONE
            return
        }
        detailCard.visibility = View.VISIBLE

        val topRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val iconView = PixelIconView(context).apply {
            setIconBitmap(
                if (entry.spoilerMasked) getSilhouetteBitmap()
                else getSpeciesBitmap(romSha, iconBindingGen, pack, entry)
            )
        }
        topRow.addView(iconView, LayoutParams(context.dp(48), context.dp(48)).apply {
            marginEnd = compact
        })

        val identityCol = LinearLayout(context).apply { orientation = VERTICAL }
        val numFormatted = "#%03d".format(entry.dexNum)
        identityCol.addView(TextView(context).apply {
            text = "$numFormatted  ${entry.displayName}"
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.sectionTitle
            typeface = Typeface.DEFAULT_BOLD
            // Two lines keep long names whole beside the Close button on narrow rails.
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        })

        val badgeRow = ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
            setPadding(0, tight, 0, 0)
        }
        if (snapshot != null) {
            val statusText = when {
                entry.caught -> "Caught"
                entry.seen -> "Seen"
                else -> "Unseen"
            }
            val statusColor = when {
                entry.caught -> DualDexTheme.Color.success
                entry.seen -> DualDexTheme.Color.accent
                else -> DualDexTheme.Color.textSecondary
            }
            badgeRow.addView(statusPill(statusText, statusColor))
        }
        if (!entry.spoilerMasked) {
            badgeRow.addView(DualDexComponents.typeBadge(context, entry.species.type1))
            entry.species.type2?.let { second ->
                badgeRow.addView(DualDexComponents.typeBadge(context, second))
            }
        }
        identityCol.addView(badgeRow)
        topRow.addView(identityCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val closeBtn = DualDexComponents.smallButton(context, "Close") {
            stepBack()
        }.apply {
            contentDescription = "Close ${entry.displayName} details"
        }
        topRow.addView(closeBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        detailCard.addView(topRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        if (entry.spoilerMasked) {
            detailCard.addView(TextView(context).apply {
                text = "Not yet encountered in this save. Toggle \"Spoilers: Show\" above to inspect base stats."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, compact, 0, 0)
            })
            return
        }

        // Base stats breakdown + BST — displayed only when verified for the active data pack
        // (avoids presenting Gen VI+ base stats like Pikachu 40/50/320 on Gen III FireRed/Emerald).
        val sp = entry.species
        if (PokedexLogic.hasVerifiedBaseStats(entry.dexNum, pack)) {
            detailCard.addView(
                DualDexComponents.microLabel(context, "BASE STATS · BST ${entry.baseStatTotal}"),
                LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    topMargin = compact
                    bottomMargin = tight
                }
            )
            val stats = listOf(
                "HP" to sp.baseHP,
                "ATK" to sp.baseAtk,
                "DEF" to sp.baseDef,
                "SPA" to sp.baseSpA,
                "SPD" to sp.baseSpD,
                "SPE" to sp.baseSpe
            )
            val statLabelWidth = context.dp(SecondaryScreensPassBResponsivePolicy.fontScaledDp(
                SecondaryScreensPassBResponsivePolicy.POKEDEX_STAT_LABEL_WIDTH_DP, fontScale
            ))
            val statValueWidth = context.dp(SecondaryScreensPassBResponsivePolicy.fontScaledDp(
                SecondaryScreensPassBResponsivePolicy.POKEDEX_STAT_VALUE_WIDTH_DP, fontScale
            ))
            for ((statLabel, statValue) in stats) {
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                row.addView(TextView(context).apply {
                    text = statLabel
                    setTextColor(DualDexTheme.Color.textSecondary)
                    textSize = DualDexTheme.Type.compact
                    typeface = DualDexTheme.Type.device
                    isSingleLine = true
                }, LayoutParams(statLabelWidth, LayoutParams.WRAP_CONTENT))
                row.addView(TextView(context).apply {
                    text = statValue.toString().padStart(3, ' ')
                    setTextColor(DualDexTheme.Color.textPrimary)
                    textSize = DualDexTheme.Type.compact
                    typeface = DualDexTheme.Type.device
                    gravity = Gravity.END
                    isSingleLine = true
                }, LayoutParams(statValueWidth, LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = compact
                })
                val barColor = when {
                    statValue >= 110 -> DualDexTheme.Color.success
                    statValue >= 70 -> DualDexTheme.Color.accent
                    statValue >= 50 -> DualDexTheme.Color.warning
                    else -> DualDexTheme.Color.danger
                }
                val bar = SegmentedMeterView(context, segments = 20).apply {
                    setValue(statValue, 255, barColor)
                }
                row.addView(bar, LayoutParams(0, context.dp(8), 1f))
                detailCard.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.dp(2)
                })
            }
        } else {
            detailCard.addView(TextView(context).apply {
                text = "Base stats unavailable (not verified for active data pack: ${pack.id})."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, compact, 0, 0)
            })
        }

        // Abilities (honest about pack availability).
        val abilities = PokedexLogic.declaredAbilitiesFor(sp.id, pack)
        if (abilities.isNotEmpty()) {
            // One chip per ability slot, so a narrow rail wraps between abilities, not inside one.
            detailCard.addView(ChipFlowLayout(context, hGap = tight, vGap = tight).apply {
                setPadding(0, compact, 0, 0)
                abilities.forEach { (slotLabel, name) ->
                    addView(statusPill("$slotLabel: $name", DualDexTheme.Color.textSecondary, singleLine = false))
                }
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        } else {
            detailCard.addView(TextView(context).apply {
                text = "Declared abilities unavailable for active data pack (${pack.id})."
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(0, compact, 0, 0)
            })
        }
    }

    private fun renderEntriesList(
        entries: List<PokedexEntry>,
        filter: SpeciesSearchFilter,
        liveActive: Boolean,
        pack: com.dualdex.pokemon.GameDataPack,
        romSha: String,
        iconBindingGen: Long
    ) {
        listContainer.removeAllViews()
        if (entries.isEmpty()) {
            val detail = PokedexScreenFilter.emptyDetail(filter, liveActive, spoilerSafe)
            listContainer.addView(DualDexComponents.emptyState(context, "No matching entries", detail))
            listContainer.addView(DualDexComponents.secondaryButton(context, "Clear filters", ::clearFilters))
            return
        }

        if (filter.status != PokedexFilter.ALL || filter.types.isNotEmpty() || filter.hasStatFilter || filter.query.isNotBlank()) {
            listContainer.addView(TextView(context).apply {
                text = if (entries.size == 1) "1 match" else "${entries.size} matches"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                setPadding(compact, 0, compact, tight)
            })
        }
        val shown = entries.take(visibleLimit)
        for (entry in shown) {
            listContainer.addView(buildEntryRow(entry, liveActive, pack, romSha, iconBindingGen), LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = tight
            })
        }

        if (entries.size > visibleLimit) {
            val remaining = entries.size - visibleLimit
            val loadMoreBtn = DualDexComponents.secondaryButton(
                context,
                "Show more ($remaining remaining)"
            ) {
                visibleLimit += PAGE_SIZE
                refreshUI()
            }
            listContainer.addView(loadMoreBtn, LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = tight
                bottomMargin = compact
            })
        }
    }

    override val hasBackStep: Boolean get() = selectedDexNum != null

    override fun stepBack() {
        if (selectedDexNum == null) return
        selectedDexNum = null
        refreshUI()
        val rows = listContainer.focusables()
        detailFocus.closed(rows.focusKeys())?.let { rows[it].requestFocus() }
    }

    /** By touch the focus requests here and in [stepBack] are no-ops: these controls refuse touch focus. */
    private fun openEntry(row: View, dexNum: Int) {
        val origin = focusKeyOf(row, listContainer.focusables().indexOf(row))
        selectedDexNum = dexNum
        refreshUI()
        val controls = detailCard.focusables()
        detailFocus.opened(origin, controls.focusKeys())?.let { controls[it].requestFocus() }
        // After the rebuilt detail card is laid out: it sits below the controls on short panes.
        listScroll.post {
            val target = if (controlsInScroll || facetsExpanded) detailCard.top else 0
            scrollToSection(target)
        }
    }

    private fun scrollToSection(target: Int) {
        if (MotionPolicy.shouldAnimate(context)) listScroll.smoothScrollTo(0, target)
        else listScroll.scrollTo(0, target)
    }

    private fun buildEntryRow(
        entry: PokedexEntry,
        liveActive: Boolean,
        pack: com.dualdex.pokemon.GameDataPack,
        romSha: String,
        iconBindingGen: Long
    ): View {
        val selected = entry.dexNum == selectedDexNum
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(DualDexTheme.Spacing.touchTarget)
            setPadding(compact, tight, compact, tight)
            background = DualDexComponents.controlBackground(
                context,
                DualDexButtonStyle.SECONDARY,
                selected = selected
            )
            isSelected = selected
            tag = entry.dexNum
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            contentDescription = buildString {
                append("Number ${entry.dexNum}, ${entry.displayName}")
                if (liveActive) {
                    when {
                        entry.caught -> append(", caught")
                        entry.seen -> append(", seen")
                        else -> append(", unseen")
                    }
                }
            }
            setOnClickListener { openEntry(this, entry.dexNum) }
        }

        val iconView = PixelIconView(context).apply {
            setIconBitmap(
                if (entry.spoilerMasked) getSilhouetteBitmap()
                else getSpeciesBitmap(romSha, iconBindingGen, pack, entry)
            )
        }
        row.addView(iconView, LayoutParams(context.dp(32), context.dp(32)).apply {
            marginEnd = compact
        })

        row.addView(TextView(context).apply {
            text = "#%03d".format(entry.dexNum)
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            isSingleLine = true
        }, LayoutParams(
            context.dp(SecondaryScreensPassBResponsivePolicy.fontScaledDp(
                SecondaryScreensPassBResponsivePolicy.POKEDEX_DEX_NUMBER_WIDTH_DP, fontScale
            )),
            LayoutParams.WRAP_CONTENT
        ))

        row.addView(TextView(context).apply {
            text = entry.displayName
            setTextColor(
                if (entry.spoilerMasked) DualDexTheme.Color.textSecondary else DualDexTheme.Color.textPrimary
            )
            textSize = DualDexTheme.Type.body
            typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = tight
        })

        if (liveActive) {
            when {
                entry.caught -> row.addView(statusPill("● Caught", DualDexTheme.Color.success))
                entry.seen -> row.addView(statusPill("Seen", DualDexTheme.Color.accent))
                else -> row.addView(statusPill("—", DualDexTheme.Color.textDisabled))
            }
        } else if (PokedexLogic.hasVerifiedBaseStats(entry.dexNum, pack)) {
            row.addView(TextView(context).apply {
                text = "BST ${entry.baseStatTotal}"
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                typeface = DualDexTheme.Type.device
                isSingleLine = true
            })
        } else {
            row.addView(TextView(context).apply {
                text = "BST —"
                setTextColor(DualDexTheme.Color.textDisabled)
                textSize = DualDexTheme.Type.compact
                typeface = DualDexTheme.Type.device
                isSingleLine = true
            })
        }
        return row
    }

    /** Trailing pills stay on one line so the flexible name beside them is what gives way. */
    private fun statusPill(label: String, color: Int, singleLine: Boolean = true): TextView = TextView(context).apply {
        text = label
        setTextColor(color)
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
        isSingleLine = singleLine
        setPadding(compact, context.dp(2), compact, context.dp(2))
        background = DualDexComponents.roundedDrawable(
            context,
            DualDexTheme.Color.surface,
            DualDexTheme.Radius.pill,
            DualDexTheme.Color.border
        )
    }

    private fun getSpeciesBitmap(
        romSha: String,
        iconBindingGen: Long,
        pack: com.dualdex.pokemon.GameDataPack,
        entry: PokedexEntry
    ): Bitmap {
        bitmapCache[entry.dexNum]?.takeUnless { it.isRecycled }?.let { return it }
        // Translate National Dex -> ROM internal species row (e.g., Gen III Treecko #252 -> 277,
        // Swellow #277 -> 305) so Pokédex and PC Box share a single collision-free icon cache key.
        val iconSpeciesId = pack.romSpeciesIdForNationalDex(entry.dexNum) ?: entry.species.id
        val decoded: DecodedIcon = viewModel.romIconCache.getIcon(
            romSha256 = romSha.ifEmpty { null },
            speciesId = iconSpeciesId,
            primaryType = entry.species.type1,
            secondaryType = entry.species.type2,
            expectedBindingGeneration = iconBindingGen
        )
        return decoded.toBitmap(0).also { bitmapCache[entry.dexNum] = it }
    }

    private fun getSilhouetteBitmap(): Bitmap {
        silhouetteBitmap?.takeUnless { it.isRecycled }?.let { return it }
        return RomIconDecoder.renderSilhouetteIcon().toBitmap(0).also { silhouetteBitmap = it }
    }

    private fun recycleBitmaps() {
        bitmapCache.values.forEach { if (!it.isRecycled) it.recycle() }
        bitmapCache.clear()
        silhouetteBitmap?.let { if (!it.isRecycled) it.recycle() }
        silhouetteBitmap = null
    }

    private companion object {
        const val PAGE_SIZE = 60
        val BST_STEPS = listOf(0, 300, 400, 500, 600)
    }
}
