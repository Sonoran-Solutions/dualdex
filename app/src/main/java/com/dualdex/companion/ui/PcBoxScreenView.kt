package com.dualdex.companion.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PcBoxAvailability
import com.dualdex.pokemon.PcBoxSlot
import com.dualdex.pokemon.PcBoxSnapshot
import com.dualdex.pokemon.resolveMove

internal class PcBoxScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context), CompanionBackHandler {
    private val gap = context.dp(4)
    private val cellIconPx = context.dp(24)
    private val detailIconPx = context.dp(40)
    private var snapshot = viewModel.pcBoxSnapshot.value
    private var selectedSlot: Int? = null
    private var requestedBox = PcBoxSnapshot.CURRENT_BOX
    private var lastIconRomSha: String? = null
    private var lastIconBindingGen: Long = -1L
    private var lastRenderedState: CompanionViewModel.PcBoxRenderSnapshot? = null
    private val iconBitmaps = HashMap<Int, Bitmap>()

    private val previous = DualDexComponents.secondaryButton(context, "‹") { load(snapshot.boxIndex - 1) }
    private val next = DualDexComponents.secondaryButton(context, "›") { load(snapshot.boxIndex + 1) }
    private val refresh = DualDexComponents.secondaryButton(context, "Refresh") { load(requestedBox) }
    private val boxLabel = label("").apply { gravity = Gravity.CENTER }
    private val status = label("").apply { setPadding(0, gap, 0, gap) }
    private val boxLabelText = LiveText(boxLabel)
    private val statusText = LiveText(status)
    private val grid = LinearLayout(context).apply { orientation = VERTICAL }
    // Always the full 6×5 box: narrow rails scroll it sideways instead of crushing the cells.
    private val gridScroll = HorizontalScrollView(context).apply {
        isFillViewport = true
        isHorizontalScrollBarEnabled = true
    }
    private var gridMetrics: PcBoxGridMetrics? = null
    private val cells: List<TextView>
    private val detail = DualDexComponents.surfaceCard(context).apply { visibility = View.GONE }

    init {
        orientation = VERTICAL
        val pad = context.dp(DualDexTheme.Spacing.compact)
        setPadding(pad, 0, pad, pad)

        val controls = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
        previous.contentDescription = "Previous box"
        next.contentDescription = "Next box"
        controls.addView(previous)
        controls.addView(boxLabel, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        controls.addView(next)
        controls.addView(refresh, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = gap
        })
        addView(controls)

        cells = buildList {
            repeat(PcBoxResponsivePolicy.ROWS) { row ->
                val line = LinearLayout(context)
                repeat(PcBoxResponsivePolicy.COLUMNS) { column ->
                    val index = row * PcBoxResponsivePolicy.COLUMNS + column
                    val cell = label("").apply {
                        gravity = Gravity.CENTER
                        textSize = DualDexTheme.Type.micro
                        minimumHeight = context.dp(PcBoxResponsivePolicy.MIN_CELL_HEIGHT_DP)
                        maxLines = 3
                        ellipsize = TextUtils.TruncateAt.END
                        background = DualDexComponents.controlBackground(
                            context, DualDexButtonStyle.SECONDARY, selected = false
                        )
                        setOnClickListener {
                            selectedSlot = index
                            updateSelection()
                            detail.post {
                                detail.requestRectangleOnScreen(Rect(0, 0, detail.width, context.dp(48)), false)
                            }
                        }
                    }
                    add(cell)
                    // onMeasure assigns the width; the weight only shares out rounding slack.
                    line.addView(cell, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                        if (column > 0) marginStart = context.dp(PcBoxResponsivePolicy.GAP_DP)
                    })
                }
                grid.addView(line, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = gap
                })
            }
        }
        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(status)
            gridScroll.addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(gridScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(detail)
        }
        addView(ScrollView(context).apply { addView(content) }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        render(snapshot)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.UNSPECIFIED) {
            val available = (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(0)
            val metrics = PcBoxResponsivePolicy.resolveGridMetrics(
                available,
                resources.displayMetrics.density,
                gapPx = context.dp(PcBoxResponsivePolicy.GAP_DP)
            )
            if (metrics != gridMetrics) {
                gridMetrics = metrics
                cells.forEach { cell ->
                    val params = cell.layoutParams
                    if (params.width != metrics.cellWidthPx) {
                        params.width = metrics.cellWidthPx
                        cell.layoutParams = params
                    }
                }
                gridScroll.isHorizontalScrollBarEnabled = metrics.needsHorizontalScroll
            }
        }
        // Before the children are measured, so this pass already uses the resolved cell width.
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun open() {
        val current = viewModel.pcBoxSnapshot.value
        load(if (current.availability == PcBoxAvailability.AVAILABLE) current.boxIndex else PcBoxSnapshot.CURRENT_BOX)
    }

    fun render(@Suppress("UNUSED_PARAMETER") ignoredSnapshot: PcBoxSnapshot? = null) {
        val renderState = viewModel.pcBoxRenderSnapshot()
        val newSnapshot = renderState.pcBox
        if (snapshot.boxIndex != newSnapshot.boxIndex) selectedSlot = null
        snapshot = newSnapshot
        val available = snapshot.availability == PcBoxAvailability.AVAILABLE
        val loading = snapshot.availability == PcBoxAvailability.LOADING
        if (available) requestedBox = snapshot.boxIndex
        if (snapshot.availability == PcBoxAvailability.IDLE || snapshot.availability == PcBoxAvailability.UNSUPPORTED) {
            requestedBox = PcBoxSnapshot.CURRENT_BOX
        }
        val gameBox = if (snapshot.currentBoxIndex == snapshot.boxIndex) " · Current" else ""
        boxLabelText.set(if (available) "Box ${snapshot.boxIndex + 1} / ${snapshot.boxCount}$gameBox" else "PC Boxes")
        previous.isEnabled = available && snapshot.boxIndex > 0
        next.isEnabled = available && snapshot.boxIndex < snapshot.boxCount - 1
        val trusted = renderState.mayReadLiveMemory
        refresh.isEnabled = !loading && trusted
        gridScroll.visibility = if (available) View.VISIBLE else View.GONE
        val statusMessage = when (snapshot.availability) {
            PcBoxAvailability.IDLE ->
                if (trusted) "Press Refresh to read PC Boxes." else "PC Boxes unavailable for this ROM build"
            PcBoxAvailability.UNSUPPORTED -> "PC Boxes unavailable for this ROM build"
            PcBoxAvailability.UNREADABLE -> "Couldn’t read PC Boxes. Press Refresh to try again."
            PcBoxAvailability.LOADING -> "Reading PC Boxes…"
            PcBoxAvailability.AVAILABLE -> if (snapshot.occupiedSlots().isEmpty()) "This box is empty." else ""
        }
        status.visibility = if (statusMessage.isEmpty()) View.GONE else View.VISIBLE
        if (statusMessage.isEmpty()) statusText.clear()
        else statusText.set(statusMessage, important = snapshot.availability == PcBoxAvailability.UNREADABLE)

        val visual = renderState.visual
        lastRenderedState = renderState
        val pack = visual.pack
        val activeSha = visual.romSha256.orEmpty()
        val currentIconGen = visual.iconBindingGeneration
        if (activeSha != lastIconRomSha || currentIconGen != lastIconBindingGen) {
            cells.forEach { it.setCompoundDrawables(null, null, null, null) }
            detail.removeAllViews()
            recycleIconBitmaps()
            lastIconRomSha = activeSha
            lastIconBindingGen = currentIconGen
        }
        if (available) cells.forEachIndexed { index, cell ->
            val slot = snapshot.slots.getOrNull(index)
            val mon = slot?.pokemon
            val name = slot?.takeIf { it.isOccupied }?.speciesName(pack)
            val occupied = name != null
            cell.isEnabled = occupied
            cell.isFocusable = occupied
            val iconDrawable = if (occupied && mon != null && !mon.isEgg) {
                resolveIconDrawable(activeSha, currentIconGen, slot, mon, pack, cellIconPx)
            } else {
                null
            }
            cell.compoundDrawablePadding = context.dp(2)
            cell.setCompoundDrawables(null, iconDrawable, null, null)
            cell.text = if (name == null || mon == null) "—" else buildString {
                append(name)
                if (mon.isEgg || mon.isShiny) {
                    append('\n')
                    if (mon.isEgg) append("Egg")
                    if (mon.isShiny) append(if (mon.isEgg) " ★" else "★")
                }
            }
            cell.contentDescription = buildString {
                append("Slot ${index + 1}, ")
                append(name ?: "empty")
                if (mon?.isEgg == true) append(", egg")
                if (mon?.isShiny == true) append(", shiny")
            }
        }
        updateSelection(renderState)
    }

    override val hasBackStep: Boolean get() = detail.visibility == View.VISIBLE

    override fun stepBack() {
        val origin = selectedSlot?.let(cells::getOrNull)
        selectedSlot = null
        updateSelection()
        origin?.requestFocus()
    }

    private fun load(boxIndex: Int) {
        requestedBox = boxIndex
        viewModel.refreshPcBox(boxIndex)
    }

    private fun updateSelection(incomingState: CompanionViewModel.PcBoxRenderSnapshot? = null) {
        val state = if (incomingState != null) {
            incomingState
        } else {
            val currentState = viewModel.pcBoxRenderSnapshot()
            val rendered = lastRenderedState
            if (currentState.pcBox !== snapshot ||
                rendered == null ||
                currentState.activeGameId != rendered.activeGameId ||
                currentState.visual.romSha256 != rendered.visual.romSha256 ||
                currentState.visual.iconBindingGeneration != rendered.visual.iconBindingGeneration
            ) {
                // Observation, gameId, or session binding changed since the grid was rendered:
                // re-render atomically instead of mixing old grid bitmaps/slots with a newer binding.
                render()
                return
            }
            rendered
        }
        val visual = state.visual
        val slot = selectedSlot?.let(snapshot.slots::getOrNull)?.takeIf { it.isOccupied }
        cells.forEachIndexed { index, cell -> cell.isSelected = index == slot?.index }
        detail.removeAllViews()
        detail.visibility = View.GONE
        val mon = slot?.pokemon ?: return
        val pack = visual.pack
        val activeSha = visual.romSha256.orEmpty()
        val currentIconGen = visual.iconBindingGeneration
        val name = slot.speciesName(pack)
        val title = mon.nickname.takeIf { it.isNotBlank() && !it.equals(name, ignoreCase = true) }
            ?.let { "$it · $name" } ?: name
        val level = when {
            mon.isEgg -> "Egg"
            else -> slot.estimatedLevel?.let { "Lv. $it" } ?: "Level unavailable"
        }
        val headerRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (!mon.isEgg) {
            resolveIconDrawable(activeSha, currentIconGen, slot, mon, pack, detailIconPx)?.let { drawable ->
                headerRow.addView(
                    ImageView(context).apply {
                        setImageDrawable(drawable)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        contentDescription = null
                    },
                    LayoutParams(detailIconPx, detailIconPx).apply { marginEnd = context.dp(DualDexTheme.Spacing.compact) }
                )
            }
        }
        headerRow.addView(
            DualDexComponents.sectionTitle(context, "$title · $level"),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )
        detail.addView(headerRow)
        if (!mon.isEgg) detail.addView(label(PcBoxSnapshot.LEVEL_NOTE))
        detail.addView(label("Nature  ${mon.natureName}"))
        detail.addView(label("Ability  ${slot.abilityName ?: "Unavailable"}"))
        val item = resolveHeldItem(mon.heldItem, state.activeGameId, pack)
        detail.addView(label("Held item  ${item.name}"))
        val moves = mon.moves.filter { it > 0 }.joinToString(" · ") { pack.resolveMove(it).name }
        detail.addView(label("Moves  ${moves.ifEmpty { "None" }}"))
        detail.addView(label("IVs and EVs").apply { setPadding(0, gap, 0, 0) })
        val stats = listOf(
            Triple("HP", mon.hpIv, mon.hpEv), Triple("Attack", mon.attackIv, mon.attackEv),
            Triple("Defense", mon.defenseIv, mon.defenseEv), Triple("Sp. Atk", mon.spAttackIv, mon.spAttackEv),
            Triple("Sp. Def", mon.spDefenseIv, mon.spDefenseEv), Triple("Speed", mon.speedIv, mon.speedEv)
        )
        stats.chunked(2).forEach { pair ->
            detail.addView(LinearLayout(context).apply {
                pair.forEach { (stat, iv, ev) ->
                    addView(label("$stat  $iv IV · $ev EV"), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                }
            })
        }
        val displayed = snapshot
        detail.addView(DualDexComponents.primaryButton(context, "Send to Calc") {
            viewModel.sendPcBoxToCalc(displayed, slot)
        }.apply { isEnabled = slot.canSendToCalc })
        detail.visibility = View.VISIBLE
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        render(viewModel.pcBoxSnapshot.value)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cells.forEach { it.setCompoundDrawables(null, null, null, null) }
        detail.removeAllViews()
        detail.visibility = View.GONE
        recycleIconBitmaps()
    }

    private fun resolveIconDrawable(
        romSha: String,
        iconBindingGen: Long,
        slot: PcBoxSlot,
        mon: ParsedPokemon,
        pack: GameDataPack,
        sizePx: Int
    ): BitmapDrawable? {
        // Index the ROM icon table by the raw ROM species row (`mon.species`, e.g., 277 for
        // Treecko in vanilla Gen III) rather than National Dex number (`#252`), and resolve
        // fallback typing via National Dex first so vanilla Gen III packs (keyed by National Dex)
        // never misidentify row 277 as Swellow instead of Treecko (#252).
        val romSpeciesId = mon.species
        if (romSpeciesId <= 0) return null
        val bmp = iconBitmaps[romSpeciesId]?.takeUnless { it.isRecycled } ?: run {
            val species = slot.nationalDex?.let { pack.getSpeciesByNationalDex(it) }
                ?: pack.getSpeciesByRomSpeciesId(romSpeciesId)
            val decoded = viewModel.romIconCache.getIcon(
                romSha256 = romSha.ifEmpty { null },
                speciesId = romSpeciesId,
                primaryType = species?.type1,
                secondaryType = species?.type2,
                expectedBindingGeneration = iconBindingGen
            )
            decoded.toBitmap(0).also { iconBitmaps[romSpeciesId] = it }
        }
        return BitmapDrawable(resources, bmp).apply {
            setFilterBitmap(false)
            paint.isFilterBitmap = false
            paint.isAntiAlias = false
            paint.isDither = false
            setBounds(0, 0, sizePx, sizePx)
        }
    }

    private fun recycleIconBitmaps() {
        iconBitmaps.values.forEach { if (!it.isRecycled) it.recycle() }
        iconBitmaps.clear()
    }

    private fun label(value: String) = TextView(context).apply {
        text = value
        textSize = DualDexTheme.Type.compact
        setTextColor(DualDexTheme.Color.textPrimary)
    }
}
