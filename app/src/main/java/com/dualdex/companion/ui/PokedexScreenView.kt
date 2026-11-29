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
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.DecodedIcon
import com.dualdex.pokemon.PokedexEntry
import com.dualdex.pokemon.PokedexFilter
import com.dualdex.pokemon.PokedexLogic
import com.dualdex.pokemon.PokedexRegionMode
import com.dualdex.pokemon.PokedexSnapshot
import com.dualdex.pokemon.RomIconDecoder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Live Pokédex companion screen (issue #154 §3).
 *
 * Strictly 100% inline (issue #178 compliant): filters, search, status notices, and species detail
 * panes render inline inside this view hierarchy without modal overlays or floating popups.
 */
class PokedexScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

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

    private var regionMode: PokedexRegionMode = PokedexRegionMode.REGIONAL
    private var regionUserSelected = false
    private var activeFilter: PokedexFilter = PokedexFilter.ALL
    private var searchQuery: String = ""
    private var spoilerSafe: Boolean = true
    private var selectedDexNum: Int? = null
    private var visibleLimit: Int = PAGE_SIZE
    private var lastRomShaForBitmaps: String? = null
    private var lastIconBindingGen: Long = -1L
    private val bitmapCache = HashMap<Int, Bitmap>()
    private var silhouetteBitmap: Bitmap? = null
    private var viewScope: CoroutineScope? = null

    private val counterSummary: TextView
    private val progressMeter: SegmentedMeterView
    private val noticeBanner: TextView
    private val regionToggle: DualDexSegmentedControl
    private val spoilerBtn: TextView
    private val filterButtons = LinkedHashMap<PokedexFilter, TextView>()
    private val searchInput: EditText
    private val clearSearchBtn: TextView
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
        val titleRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        titleRow.addView(
            DualDexComponents.sectionTitle(context, "Pokédex"),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        spoilerBtn = DualDexComponents.smallButton(context, "Spoilers: Hide") {
            spoilerSafe = !spoilerSafe
            refreshUI()
        }
        val refreshBtn = DualDexComponents.smallButton(context, "Refresh") {
            viewModel.refreshPokedex()
            refreshUI()
        }
        titleRow.addView(spoilerBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        titleRow.addView(refreshBtn, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = tight
        })
        headerCard.addView(titleRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        counterSummary = TextView(context).apply {
            setTextColor(DualDexTheme.Color.textPrimary)
            textSize = DualDexTheme.Type.meta
            typeface = DualDexTheme.Type.device
            setPadding(0, tight, 0, tight)
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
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
        addView(headerCard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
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
        addView(regionToggle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        val filterRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        PokedexFilter.values().forEachIndexed { idx, filter ->
            val pill = DualDexComponents.smallButton(context, filter.label) {
                activeFilter = filter
                visibleLimit = PAGE_SIZE
                refreshUI()
            }
            filterButtons[filter] = pill
            filterRow.addView(pill, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = tight
            })
        }
        addView(filterRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        val searchRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        searchInput = DualDexComponents.styledInput(context, "Search # or species…").apply {
            isSingleLine = true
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
        addView(searchRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = tight
        })

        // Scrollable content hosting the inline detail card + species rows.
        val scrollBody = LinearLayout(context).apply {
            orientation = VERTICAL
        }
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

        refreshUI()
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
        spoilerBtn.isEnabled = snapshot != null
        spoilerBtn.text = if (spoilerSafe) "Spoilers: Hide" else "Spoilers: Show"

        val maxEntries = PokedexLogic.defaultMaxEntries(gameId, snapshot, pack)
        val dexNumbers = PokedexLogic.dexNumbers(regionMode, gameId, maxEntries)
        val dexTotal = dexNumbers.size.coerceAtLeast(1)

        if (snapshot != null) {
            val seenInView = snapshot.seenInList(dexNumbers)
            val caughtInView = snapshot.caughtInList(dexNumbers)
            val pct = PokedexLogic.completionPercent(caughtInView, dexTotal)
            val dexScope = if (regionMode == PokedexRegionMode.NATIONAL) {
                if (snapshot.nationalUnlocked) "National" else "National (Locked)"
            } else {
                "Regional"
            }
            counterSummary.text = "$dexScope · Seen $seenInView/$dexTotal · Caught $caughtInView/$dexTotal ($pct%)"
            progressMeter.setValue(caughtInView, dexTotal, DualDexTheme.Color.success)
            noticeBanner.visibility = View.GONE
        } else {
            counterSummary.text = "Reference Pokédex · ${dexTotal} entries (${regionMode.label})"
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

        val entries = PokedexLogic.buildEntries(
            dexNumbers = dexNumbers,
            pack = pack,
            snapshot = snapshot,
            filter = activeFilter,
            query = searchQuery,
            spoilerSafe = spoilerSafe
        )

        val selectedEntry = selectedDexNum?.let { target ->
            entries.firstOrNull { it.dexNum == target }
                ?: PokedexLogic.buildEntries(
                    dexRange = target..target,
                    pack = pack,
                    snapshot = snapshot,
                    filter = PokedexFilter.ALL,
                    query = "",
                    spoilerSafe = spoilerSafe
                ).firstOrNull()
        }
        renderDetailCard(selectedEntry, snapshot, pack, currentSha, currentIconGen)
        renderEntriesList(entries, snapshot != null, pack, currentSha, currentIconGen)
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
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        })

        val badgeRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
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
            badgeRow.addView(DualDexComponents.typeBadge(context, entry.species.type1).apply {
                layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                    if (badgeRow.childCount > 0) marginStart = tight
                }
            })
            entry.species.type2?.let { second ->
                badgeRow.addView(DualDexComponents.typeBadge(context, second).apply {
                    layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                        marginStart = tight
                    }
                })
            }
        }
        identityCol.addView(badgeRow)
        topRow.addView(identityCol, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))

        val closeBtn = DualDexComponents.smallButton(context, "Close") {
            selectedDexNum = null
            refreshUI()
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
                }, LayoutParams(context.dp(34), LayoutParams.WRAP_CONTENT))
                row.addView(TextView(context).apply {
                    text = statValue.toString().padStart(3, ' ')
                    setTextColor(DualDexTheme.Color.textPrimary)
                    textSize = DualDexTheme.Type.compact
                    typeface = DualDexTheme.Type.device
                    gravity = Gravity.END
                }, LayoutParams(context.dp(32), LayoutParams.WRAP_CONTENT).apply {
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
        val abilityText = if (abilities.isNotEmpty()) {
            abilities.joinToString(" · ") { (slotLabel, name) -> "$slotLabel: $name" }
        } else {
            "Declared abilities unavailable for active data pack (${pack.id})."
        }
        detailCard.addView(TextView(context).apply {
            text = abilityText
            setTextColor(DualDexTheme.Color.textSecondary)
            textSize = DualDexTheme.Type.compact
            setPadding(0, compact, 0, 0)
        })
    }

    private fun renderEntriesList(
        entries: List<PokedexEntry>,
        liveActive: Boolean,
        pack: com.dualdex.pokemon.GameDataPack,
        romSha: String,
        iconBindingGen: Long
    ) {
        listContainer.removeAllViews()
        if (entries.isEmpty()) {
            val detail = if (!liveActive && (activeFilter == PokedexFilter.SEEN || activeFilter == PokedexFilter.CAUGHT)) {
                "Live Pokédex data is not active for this ROM. Switch to All to browse reference species."
            } else {
                "No species match the current filter or search query."
            }
            listContainer.addView(DualDexComponents.emptyState(context, "No matching entries", detail))
            return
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
            setOnClickListener {
                selectedDexNum = entry.dexNum
                refreshUI()
                listScroll.smoothScrollTo(0, 0)
            }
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
        }, LayoutParams(context.dp(46), LayoutParams.WRAP_CONTENT))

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
            })
        } else {
            row.addView(TextView(context).apply {
                text = "BST —"
                setTextColor(DualDexTheme.Color.textDisabled)
                textSize = DualDexTheme.Type.compact
                typeface = DualDexTheme.Type.device
            })
        }
        return row
    }

    private fun statusPill(label: String, color: Int): TextView = TextView(context).apply {
        text = label
        setTextColor(color)
        textSize = DualDexTheme.Type.compact
        typeface = Typeface.DEFAULT_BOLD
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
    }
}
