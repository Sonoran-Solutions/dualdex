package com.dualdex.companion.ui

import com.dualdex.pokemon.DecodedIcon
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PartySlotModelTest {

    private fun slotState(
        name: String = "Pikachu",
        level: Int = 25,
        currentHp: Int = 55,
        maxHp: Int = 55,
        status: String? = null,
        gender: Char? = '♂',
        shiny: Boolean = false,
        isEgg: Boolean = false,
        selected: Boolean = false,
        isFallenNuzlocke: Boolean = false,
        isActiveLead: Boolean = false
    ) = PartySlotState(
        name = name,
        level = level,
        currentHp = currentHp,
        maxHp = maxHp,
        status = status,
        gender = gender,
        shiny = shiny,
        isEgg = isEgg,
        selected = selected,
        isFallenNuzlocke = isFallenNuzlocke,
        isActiveLead = isActiveLead
    )

    @Test
    fun fallenNuzlockeDefaultsToFalseForBackwardCompatibility() {
        val legacyState = PartySlotState(
            name = "Mudkip",
            level = 5,
            currentHp = 20,
            maxHp = 20,
            status = null,
            gender = '♂',
            shiny = false,
            isEgg = false,
            selected = false
        )
        assertFalse(legacyState.isFallenNuzlocke)
        assertEquals(
            "Party slot 1, Mudkip, level 5, HP 20 of 20, 100 percent",
            PartySlotModel.accessibilityLabel(0, legacyState)
        )
    }

    @Test
    fun fallenNuzlockeParticipatesInStateEquality() {
        val alive = slotState(isFallenNuzlocke = false)
        val fallen = slotState(isFallenNuzlocke = true)
        assertNotEquals(alive, fallen)
        assertEquals(fallen, alive.copy(isFallenNuzlocke = true))
        assertTrue(fallen.isFallenNuzlocke)
    }

    @Test
    fun accessibilityLabelIncludesFallenNuzlockeWhenFlagged() {
        val fallenHealed = slotState(
            name = "Sparky",
            level = 18,
            currentHp = 45,
            maxHp = 45,
            status = null,
            selected = false,
            isFallenNuzlocke = true
        )
        assertEquals(
            "Party slot 2, Sparky, level 18, HP 45 of 45, 100 percent, fallen (Nuzlocke)",
            PartySlotModel.accessibilityLabel(1, fallenHealed)
        )

        val fallenFaintedSelected = slotState(
            name = "Sparky",
            level = 18,
            currentHp = 0,
            maxHp = 45,
            status = "FNT",
            selected = true,
            isFallenNuzlocke = true
        )
        assertEquals(
            "Party slot 1, Sparky, level 18, HP 0 of 45, 0 percent, fainted, fallen (Nuzlocke), selected",
            PartySlotModel.accessibilityLabel(0, fallenFaintedSelected)
        )

        val egg = slotState(isEgg = true, isFallenNuzlocke = true, selected = true)
        assertEquals(
            "Party slot 3, Egg, selected",
            PartySlotModel.accessibilityLabel(2, egg)
        )
    }

    @Test
    fun activeLeadDefaultsFalseParticipatesInEqualityAndLabelsCorrectly() {
        val nonLead = slotState(name = "Swampert", level = 36, currentHp = 120, maxHp = 120)
        assertFalse(nonLead.isActiveLead)
        val lead = nonLead.copy(isActiveLead = true)
        assertTrue(lead.isActiveLead)
        assertNotEquals(nonLead, lead)
        assertEquals(
            "Party slot 1, Swampert, level 36, HP 120 of 120, 100 percent, active lead",
            PartySlotModel.accessibilityLabel(0, lead)
        )
        val leadEgg = slotState(isEgg = true, selected = true, isActiveLead = true)
        assertEquals(
            "Party slot 2, Egg, active lead, selected",
            PartySlotModel.accessibilityLabel(1, leadEgg)
        )
    }

    @Test
    fun resolveActiveLeadIndexHandlesBattleTransitionsAndOutOfBattle() {
        // In battle with a valid battler index highlights that exact party slot.
        assertEquals(0, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 0, partySize = 6))
        assertEquals(2, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 2, partySize = 6))
        assertEquals(5, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 5, partySize = 6))

        // In battle with -1 (doubles or faint-and-replace transition) must NOT fall back to slot 0.
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = -1, partySize = 6))

        // In battle with any out-of-range battler index returns -1.
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = -2, partySize = 6))
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 6, partySize = 6))
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 99, partySize = 2))

        // Out of battle always highlights party slot 0 when non-empty.
        assertEquals(0, PartySlotModel.resolveActiveLeadIndex(isInBattle = false, activePlayerBattlerIndex = -1, partySize = 6))
        assertEquals(0, PartySlotModel.resolveActiveLeadIndex(isInBattle = false, activePlayerBattlerIndex = 3, partySize = 6))
        assertEquals(0, PartySlotModel.resolveActiveLeadIndex(isInBattle = false, activePlayerBattlerIndex = 99, partySize = 1))

        // Empty party always resolves to -1.
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = true, activePlayerBattlerIndex = 0, partySize = 0))
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = false, activePlayerBattlerIndex = 0, partySize = 0))
        assertEquals(-1, PartySlotModel.resolveActiveLeadIndex(isInBattle = false, activePlayerBattlerIndex = 0, partySize = -1))
    }

    @Test
    fun resolveHeightBudgetUsesHostViewportWhenOfferIsUnbounded() {
        // Narrow rail / short bottom sheet: an UNSPECIFIED offer follows the host budget.
        assertEquals(165, PartySlotModel.resolveHeightBudget(0, true, 0.55f, 300, 2400))
        assertEquals(165, PartySlotModel.resolveHeightBudget(900, true, 0.55f, 300, 2400))
        // A tiny budget never collapses to zero.
        assertEquals(1, PartySlotModel.resolveHeightBudget(0, true, 0.55f, 1, 2400))
    }

    @Test
    fun resolveHeightBudgetUsesConstrainedOfferOverViewport() {
        // AT_MOST / EXACTLY offers keep the previous fraction-of-offer behavior.
        assertEquals(275, PartySlotModel.resolveHeightBudget(500, false, 0.55f, 300, 2400))
        assertEquals(500, PartySlotModel.resolveHeightBudget(500, false, 1f, 0, 2400))
    }

    @Test
    fun resolveHeightBudgetHonorsConstrainedZeroOffer() {
        // AT_MOST(0) / EXACTLY(0) is a real constraint: never jump to the viewport or display.
        assertEquals(0, PartySlotModel.resolveHeightBudget(0, false, 0.55f, 200, 2400))
        assertEquals(0, PartySlotModel.resolveHeightBudget(0, false, 0.55f, 0, 1080))
        assertEquals(0, PartySlotModel.resolveHeightBudget(-5, false, 0.55f, -1, 1080))
    }

    @Test
    fun resolveHeightBudgetFallsBackToHalfDisplayWithoutViewport() {
        assertEquals(1200, PartySlotModel.resolveHeightBudget(0, true, 0.55f, 0, 2400))
        assertEquals(540, PartySlotModel.resolveHeightBudget(0, true, 0.55f, -1, 1080))
    }

    // ---- ROM mini-icons (#151 phase 2) ----

    @Test
    fun eggsFaintedFallenAndEmptySlotsKeepProceduralArt() {
        assertTrue(PartySlotModel.mayShowIcon(slotState()))
        assertTrue(PartySlotModel.mayShowIcon(slotState(currentHp = 1)))
        assertFalse(PartySlotModel.mayShowIcon(slotState(currentHp = 0)))
        assertFalse(PartySlotModel.mayShowIcon(slotState(currentHp = 0, selected = true)))
        assertFalse(PartySlotModel.mayShowIcon(slotState(isEgg = true)))
        assertFalse(PartySlotModel.mayShowIcon(slotState(isFallenNuzlocke = true)))
        assertFalse(PartySlotModel.mayShowIcon(null))
    }

    private class FakeBitmap { var recycled = 0 }

    @Test
    fun slotHoldsRomArtworkOnlyWhileAttached() {
        val created = mutableListOf<FakeBitmap>()
        fun bitmap() = FakeBitmap().also { created += it }
        val artwork = PartySlotArtwork({ _, _ -> bitmap() }, { b: FakeBitmap -> b.recycled++ })
        val icon = DecodedIcon(frames = List(2) { IntArray(32 * 32) })

        // A refresh of the cached, detached view must not hand it artwork.
        assertFalse(artwork.setIcon(icon))
        assertNull(artwork.newRendered(::bitmap))
        assertNull(artwork.icon)
        assertEquals(0, created.size)

        artwork.attach()
        assertTrue(artwork.setIcon(icon))
        assertFalse("unchanged", artwork.setIcon(icon))
        val rendered = artwork.newRendered(::bitmap)
        assertSame(artwork.frame(1), artwork.frame(1))
        assertEquals("slot and two frames", 3, created.size)

        // Session invalidated while visible: the icon and its frames go, the slot is redrawn.
        assertTrue(artwork.setIcon(null))
        assertNull(artwork.frame(0))
        assertSame(rendered, artwork.rendered)
        assertEquals(2, created.sumOf { it.recycled })

        assertTrue(artwork.setIcon(icon))
        artwork.frame(0)
        artwork.detach()
        assertNull(artwork.icon)
        assertNull(artwork.frame(0))
        assertNull(artwork.rendered)
        artwork.detach()
        assertTrue("each bitmap recycled exactly once", created.size == 5 && created.all { it.recycled == 1 })
    }

    @Test
    fun onlyTheHealthySelectedSlotAnimatesAndOnlyWithAnimationsOn() {
        assertTrue(PartySlotModel.shouldAnimate(slotState(selected = true), animatorsEnabled = true))
        assertFalse(PartySlotModel.shouldAnimate(slotState(selected = true), animatorsEnabled = false))
        assertFalse(PartySlotModel.shouldAnimate(slotState(selected = false), animatorsEnabled = true))
        assertFalse(PartySlotModel.shouldAnimate(slotState(selected = true, currentHp = 0), animatorsEnabled = true))
        assertFalse(PartySlotModel.shouldAnimate(slotState(selected = true, isFallenNuzlocke = true), animatorsEnabled = true))
        assertFalse(PartySlotModel.shouldAnimate(null, animatorsEnabled = true))
    }

    @Test
    fun iconStaysOnFrameZeroUnlessAnimating() {
        assertEquals(1, PartySlotModel.iconFrame(animating = true, secondBeat = true, frameCount = 2))
        assertEquals(0, PartySlotModel.iconFrame(animating = true, secondBeat = false, frameCount = 2))
        assertEquals(0, PartySlotModel.iconFrame(animating = false, secondBeat = true, frameCount = 2))
        assertEquals(0, PartySlotModel.iconFrame(animating = true, secondBeat = true, frameCount = 1))
    }

    @Test
    fun iconLayoutFitsTheSmallestSlotWithoutOverlap() {
        val layout = PartySlotModel.ICON_LAYOUT
        val iconRight = PartySlotModel.ICON_X + PartySlotModel.ICON_SIZE
        val iconBottom = PartySlotModel.ICON_Y + PartySlotModel.ICON_SIZE
        val right = PartySlotModel.MIN_WINDOW_WIDTH - 4
        assertTrue(layout.textX >= iconRight && layout.statusX >= iconRight)
        assertTrue(layout.nameY >= iconBottom)
        // Rows beside the icon are ordered and do not touch: level, badges (9 px), HP bar, HP number.
        assertTrue(layout.levelY + PixelFont.CAP_HEIGHT <= layout.statusY)
        assertEquals(layout.statusY, layout.badgeY - 1)
        assertTrue(layout.statusY + 9 <= layout.hpBarY)
        assertTrue(layout.hpBarY + PixelFont.CAP_HEIGHT <= layout.hpTextY)
        assertTrue(layout.hpTextY + PixelFont.CAP_HEIGHT < layout.nameY)
        assertTrue(layout.nameY + PixelFont.HEIGHT < PartySlotModel.WINDOW_HEIGHT)
        // The widest values fit in full at the minimum width.
        assertTrue(layout.textX + PixelFont.measure("888/888") <= right)
        assertTrue(layout.textX + PixelFont.measure("Lv100") + 2 + PixelFont.measure("♂") <= right)
        assertTrue(PixelFont.measure("TYPHLOSION") <= PartySlotModel.MIN_WINDOW_WIDTH - 16)
    }

    @Test
    fun ballLayoutKeepsItsOriginalGeometry() {
        assertEquals(PartySlotLayout(4, 5, 5, 16, 28, 37, 4, 36, compactBall = false), PartySlotModel.BALL_LAYOUT)
    }
}
