package com.dualdex.companion.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.pokemon.BagPocketType
import com.dualdex.pokemon.BagSnapshot
import com.dualdex.pokemon.BagTrainerLogic
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.TrainerCardSnapshot

class BagTrainerScreenView(context: Context) : LinearLayout(context) {
    private val tight = context.dp(DualDexTheme.Spacing.tight)
    private val compact = context.dp(DualDexTheme.Spacing.compact)
    private val standard = context.dp(DualDexTheme.Spacing.standard)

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
    }
    private val stats = label("", DualDexTheme.Type.meta)
    private val dex = label("", DualDexTheme.Type.meta)
    private val badges = LinearLayout(context)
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
        }
    }
    private val search = DualDexComponents.styledInput(context, "Search items by name or #ID").apply {
        isSingleLine = true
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
        trainerDetails.addView(stats)
        trainerDetails.addView(dex)
        trainerDetails.addView(HorizontalScrollView(context).apply {
            isFillViewport = true
            addView(badges, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = compact
        })
        trainerSection.addView(trainerDetails)
        trainerSection.visibility = View.GONE

        bagSection.addView(DualDexComponents.sectionTitle(context, "Bag").apply {
            isAccessibilityHeading = true
        }, sectionTitleParams())
        bagSection.addView(bagNotice)
        bagDetails.addView(LinearLayout(context).apply {
            pocketButtons.values.forEachIndexed { index, button ->
                addView(button, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f).apply {
                    if (index > 0) marginStart = tight
                })
            }
        }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = compact
        })
        bagDetails.addView(search, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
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
        }, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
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
        stats.text = "ID No. ${card.formattedTrainerId}  ·  ${card.formattedMoney}  ·  Play time ${card.formattedPlayTime}"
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
        BagTrainerLogic.badgeNamesForGame(gameId).forEachIndexed { index, badge ->
            val earned = card.hasBadge(index)
            badges.addView(label(if (earned) "●\n$badge" else "○\n$badge").apply {
                gravity = Gravity.CENTER
                minWidth = context.dp(58)
                if (earned) setTextColor(DualDexTheme.Color.success)
                contentDescription = "$badge badge, ${if (earned) "earned" else "unearned"}"
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun renderBagItems() {
        itemRows.removeAllViews()
        val bag = bagSnapshot ?: return
        val activePack = pack ?: return
        pocketButtons.forEach { (pocket, button) ->
            val count = bag.itemsIn(pocket).size
            button.text = "${pocket.label}\n$count"
            button.isSelected = pocket == selectedPocket
        }
        val slots = bag.itemsIn(selectedPocket)
        val items = BagTrainerLogic.filterPocketItems(slots, search.text.toString(), gameId, activePack)
        itemStatus.text = when {
            slots.isEmpty() -> "This pocket is empty."
            items.isEmpty() -> "No items match your search."
            else -> ""
        }
        itemStatus.visibility = if (items.isEmpty()) View.VISIBLE else View.GONE
        items.forEach { (slot, itemName) ->
            itemRows.addView(LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = DualDexComponents.pixelFrameBackground(context, fillColor = DualDexTheme.Color.surface)
                setPadding(standard, compact, standard, compact)
                addView(label(itemName, DualDexTheme.Type.body), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                addView(label("×${slot.quantity}", DualDexTheme.Type.meta).apply {
                    typeface = DualDexTheme.Type.device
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
