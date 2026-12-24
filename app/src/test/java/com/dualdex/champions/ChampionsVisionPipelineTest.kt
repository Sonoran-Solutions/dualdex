package com.dualdex.champions

import com.dualdex.champions.vision.*
import com.dualdex.state.FieldProvenance
import com.dualdex.state.ObservationSourceKind
import com.dualdex.state.SnapshotInvalidationReason
import com.dualdex.state.VersionedBattleSnapshot
import java.util.Random
import kotlin.math.floor
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every image here is generated; there are no game assets in this repository. */
class ChampionsVisionPipelineTest {
    private val green = 0xFF30D050.toInt()
    private val yellow = 0xFFF0D020.toInt()
    private val red = 0xFFE03028.toInt()
    private val track = 0xFF404448.toInt()
    private val black = 0xFF000000.toInt()

    private fun image(width: Int, height: Int, color: (Int, Int) -> Int) = ArgbFrame(width, height, IntArray(width * height) { color(it % width, it / width) })
    private fun bar(ratio: Float, fill: Int, width: Int = 200, height: Int = 10) = image(width, height) { x, _ -> if (x < (width * ratio).roundToInt()) fill else track }
    /** A [bar] inside a one pixel white outline. */
    private fun outlined(ratio: Float, fill: Int, width: Int = 200, height: Int = 14) = image(width, height) { x, y ->
        if (x == 0 || y == 0 || x == width - 1 || y == height - 1) -1 else if (x - 1 < ((width - 2) * ratio).roundToInt()) fill else track
    }
    private fun noise(width: Int, height: Int, seed: Long = 7) = Random(seed).let { random -> image(width, height) { _, _ -> random.nextInt() or black } }

    /** [h], [s] and [v] in 0..1. */
    private fun hsvToArgb(h: Float, s: Float, v: Float): Int {
        val sector = (h - floor(h)) * 6f
        val part = sector - floor(sector)
        val low = v * (1f - s)
        val falling = v * (1f - s * part)
        val rising = v * (1f - s * (1f - part))
        val (r, g, b) = when (sector.toInt()) {
            0 -> Triple(v, rising, low)
            1 -> Triple(falling, v, low)
            2 -> Triple(low, v, rising)
            3 -> Triple(low, falling, v)
            4 -> Triple(rising, low, v)
            else -> Triple(v, low, falling)
        }
        fun channel(value: Float) = (value * 255f + 0.5f).toInt()
        return black or (channel(r) shl 16) or (channel(g) shl 8) or channel(b)
    }

    /** A made-up "sprite": coloured blobs whose layout and hue depend on [seed]. */
    private fun sprite(seed: Int, size: Int = 64): ArgbFrame {
        val random = Random(seed * 7919L)
        val cells = IntArray(64) { hsvToArgb(((seed * 0.17f) + random.nextFloat() * 0.12f) % 1f, 0.8f, 0.25f + 0.75f * random.nextFloat()) }
        return image(size, size) { x, y -> cells[y * 8 / size * 8 + x * 8 / size] or black }
    }

    private fun jitter(frame: ArgbFrame, amount: Int): ArgbFrame {
        val random = Random(3)
        fun channel(pixel: Int, shift: Int) = ((pixel shr shift and 0xFF) + random.nextInt(2 * amount + 1) - amount).coerceIn(0, 255) shl shift
        return image(frame.width, frame.height) { x, y -> frame[x, y].let { black or channel(it, 16) or channel(it, 8) or channel(it, 0) } }
    }

    // ---- Frames and layout ----------------------------------------------------------------------

    @Test
    fun `black, secure and blank frames`() {
        fun isUnreadable(frame: ArgbFrame) = ChampionsHpBarEstimator.isBlackOrSecureFrame(frame)
        assertTrue(isUnreadable(image(64, 36) { _, _ -> black }))
        assertTrue("transparent", isUnreadable(image(64, 36) { _, _ -> 0x00FFFFFF }))
        assertTrue("almost black", isUnreadable(image(64, 36) { x, y -> if ((x + y) % 2 == 0) black else 0xFF080808.toInt() }))
        assertTrue("a cursor over a secure window", isUnreadable(image(100, 100) { x, y -> if (x < 5 && y < 5) -1 else black }))
        assertTrue("one flat colour", isUnreadable(image(64, 36) { _, _ -> green }))
        assertFalse(isUnreadable(sprite(1)))
        assertFalse("a dark scene is still a scene", isUnreadable(image(100, 100) { x, _ -> if (x < 10) track else black }))
    }

    @Test
    fun `frames and regions are validated`() {
        for (build in listOf<() -> Any>(
            { ArgbFrame(0, 1, IntArray(0)) }, { ArgbFrame(2, 2, IntArray(3)) }, { ArgbFrame(65536, 65536, IntArray(0)) },
            { NormalizedRect(0.5f, 0f, 0.5f, 1f) }, { NormalizedRect(-0.1f, 0f, 1f, 1f) }, { NormalizedRect(0f, 0f, 1.1f, 1f) }, { NormalizedRect(Float.NaN, 0f, 1f, 1f) },
            { ChampionsFrameLayoutSpec.PROVISIONAL.copy(aspectRatio = 0.5f) }, { ChampionsFrameLayoutSpec.PROVISIONAL.copy(playerSlots = emptyList()) },
            { sprite(1).crop(PixelRect(0, 0, 65, 64)) }
        )) assertThrows(IllegalArgumentException::class.java) { build() }
        assertEquals(NormalizedRect(0f, 0.5f, 1f, 1f), NormalizedRect.clamped(-2f, 0.5f, 3f, 1.5f))
        assertNull(NormalizedRect.clamped(1.2f, 0f, 1.5f, 1f))
        assertNull(NormalizedRect.clamped(Float.NaN, 0f, 1f, 1f))
        // Never empty, never outside, even for a region far smaller than a pixel.
        assertEquals(PixelRect(9, 9, 10, 10), NormalizedRect(0.9999f, 0.9999f, 1f, 1f).toPixels(PixelRect(0, 0, 10, 10)))
    }

    @Test
    fun `game image is found in frames of other shapes`() {
        val layout = ChampionsFrameLayoutSpec.PROVISIONAL
        assertEquals(PixelRect(0, 0, 1920, 1080), layout.gameImage(1920, 1080))
        assertEquals(PixelRect(0, 0, 1366, 768), layout.gameImage(1366, 768))
        assertEquals("pillar box", PixelRect(240, 0, 2160, 1080), layout.gameImage(2400, 1080))
        assertEquals("letter box", PixelRect(0, 60, 1920, 1140), layout.gameImage(1920, 1200))
        for ((width, height) in listOf(1080 to 1920, 160 to 90, 3000 to 1000, 1000 to 1000)) assertNull("${width}x$height", layout.gameImage(width, height))
        for ((width, height) in listOf(1920 to 1080, 2400 to 1080, 1280 to 960, 320 to 180)) {
            val game = layout.gameImage(width, height)!!
            for (region in VisualSide.values().flatMap { layout.slots(it) + layout.hpBars(it) } + layout.playerStatusBadges + layout.opponentStatusBadges + layout.fieldIndicator) {
                val pixels = region.toPixels(game)
                assertTrue("$pixels in $game", pixels.left >= game.left && pixels.top >= game.top && pixels.right <= game.right && pixels.bottom <= game.bottom)
            }
        }
    }

    // ---- HP bars --------------------------------------------------------------------------------

    @Test
    fun `HP bar ratios`() {
        val estimator = ChampionsHpBarEstimator()
        for ((ratio, fill, color) in listOf(Triple(1f, green, HpBarColor.GREEN), Triple(0.5f, yellow, HpBarColor.YELLOW), Triple(0.15f, red, HpBarColor.RED))) {
            assertEquals(HpBarReading(ratio, 1f, color), estimator.estimate(bar(ratio, fill)))
        }
        for (width in listOf(40, 100, 200)) {
            val empty = estimator.estimate(outlined(0f, green, width))!!
            assertEquals(0f, empty.ratio, 0f)
            assertNull(empty.color)
            assertEquals(1f, estimator.estimate(outlined(1f, green, width))!!.ratio, 1.01f / width)
            assertEquals(0.5f, estimator.estimate(outlined(0.5f, yellow, width))!!.ratio, 0.01f)
        }
        // A bright outline and slight noise cost confidence, not accuracy.
        val framed = jitter(image(200, 12) { x, y -> if (y == 0 || y == 11) -1 else if (x < 100) yellow else track }, 6)
        val reading = estimator.estimate(framed)!!
        assertEquals(0.5f, reading.ratio, 0.01f)
        assertEquals(10f / 12f, reading.confidence, 0.02f)
    }

    @Test
    fun `regions that are not an HP bar are refused`() {
        val estimator = ChampionsHpBarEstimator()
        assertNull("black", estimator.estimate(image(200, 10) { _, _ -> black }))
        assertNull("transparent", estimator.estimate(image(200, 10) { _, _ -> 0 }))
        assertNull("white", estimator.estimate(image(200, 10) { _, _ -> -1 }))
        assertNull("blue", estimator.estimate(image(200, 10) { _, _ -> 0xFF2040E0.toInt() }))
        assertNull("noise", estimator.estimate(noise(200, 10)))
        assertNull("too small", estimator.estimate(bar(1f, green, width = 4)))
        assertNull("fill on the wrong side", estimator.estimate(image(200, 10) { x, _ -> if (x < 100) track else green }))
        assertNull("stripes", estimator.estimate(image(200, 10) { x, _ -> if (x / 10 % 2 == 0) green else track }))
    }

    @Test
    fun `an HP bar whose end is hidden is refused`() {
        val estimator = ChampionsHpBarEstimator()
        fun hidden(from: Int, until: Int, fill: Int = 40, cover: (Int, Int) -> Int = { _, _ -> -1 }) =
            image(100, 10) { x, y -> if (x in from until until) cover(x, y) else if (x < fill) green else track }
        assertNull("every end from 40 to 55 fits", estimator.estimate(hidden(40, 55)))
        assertNull("over both sides of the end", estimator.estimate(hidden(33, 48)))
        assertNull("a few pixels show through", estimator.estimate(hidden(40, 55) { x, y -> if (y == 0) (if (x < 50) green else track) else -1 }))
        assertNull("end of a full bar", estimator.estimate(hidden(88, 100, fill = 100)))
        assertNull("start of an empty bar", estimator.estimate(hidden(0, 12, fill = 0)))
        assertNull("two ends fit equally well", estimator.estimate(image(100, 10) { x, _ -> if (x < 40 || x in 50 until 60) green else track }))
        // Something over the middle of the fill hides nothing that matters, nor does a blurred edge.
        assertEquals(0.4f, estimator.estimate(hidden(10, 25))!!.ratio, 0f)
        assertEquals(0.4f, estimator.estimate(hidden(40, 42))!!.ratio, 0.021f)
    }

    @Test
    fun `plain grey is not an empty HP bar`() {
        val estimator = ChampionsHpBarEstimator()
        assertNull(estimator.estimate(bar(0f, green)))
        assertNull("a label on grey", estimator.estimate(image(200, 14) { x, y -> if (x in 90 until 110 && y in 4 until 10) -1 else track }))
        assertNull("one edge only", estimator.estimate(image(200, 14) { _, y -> if (y == 0) -1 else track }))
    }

    // ---- Slot matching --------------------------------------------------------------------------

    private val bank = (1..8).map { SlotTemplate("Species $it", sprite(it)) }

    @Test
    fun `templates are recognised at another size and with noise`() {
        val matcher = ChampionsSlotMatcher(bank)
        for (seed in 1..8) {
            val exact = matcher.match(sprite(seed))
            assertEquals("Species $seed", exact.species)
            assertEquals(1f, exact.confidence, 1e-3f)
            assertEquals(8, exact.candidates.size)
            assertEquals(exact.candidates.sortedByDescending { it.confidence }, exact.candidates)
            assertEquals("Species $seed", matcher.match(jitter(sprite(seed, 96), 8)).species)
        }
    }

    @Test
    fun `doubtful matches abstain`() {
        val matcher = ChampionsSlotMatcher(bank)
        val unknown = matcher.match(sprite(40))
        assertNull(unknown.species)
        assertEquals(SlotAbstention.LOW_CONFIDENCE, unknown.abstention)
        assertTrue("still offers suggestions", unknown.candidates.isNotEmpty())
        assertNull(matcher.match(noise(64, 64)).species)
        assertEquals(SlotAbstention.NO_TEMPLATES, ChampionsSlotMatcher(emptyList()).match(sprite(1)).abstention)
        assertEquals(SlotAbstention.UNREADABLE_IMAGE, matcher.match(image(64, 64) { _, _ -> green }).abstention)

        val lookalike = SlotTemplate("Species 1-Alt", jitter(sprite(1), 2))
        val ambiguous = ChampionsSlotMatcher(bank + lookalike).match(sprite(1))
        assertNull(ambiguous.species)
        assertEquals(SlotAbstention.AMBIGUOUS, ambiguous.abstention)
        // An exact tie is not settled by the alphabet, even without a required margin.
        val twins = listOf(SlotTemplate("Twin A", sprite(1)), SlotTemplate("Twin B", sprite(1)))
        val tie = ChampionsSlotMatcher(twins, minMargin = 0f).match(sprite(1))
        assertNull(tie.species)
        assertEquals(SlotAbstention.AMBIGUOUS, tie.abstention)
        assertEquals("Species 1", ChampionsSlotMatcher(bank, minMargin = 0f).match(sprite(1)).species)
        assertEquals("Twin A", ChampionsSlotMatcher(twins.take(1), minMargin = 0f).match(sprite(1)).species)
        // Several pictures of one species do not compete with each other.
        assertEquals("Species 1", ChampionsSlotMatcher(bank + SlotTemplate("Species 1", jitter(sprite(1), 2))).match(sprite(1)).species)
        assertThrows(IllegalArgumentException::class.java) { SlotTemplate("Blank", image(64, 64) { _, _ -> green }) }
    }

    // ---- Provider -------------------------------------------------------------------------------

    private val layout = ChampionsFrameLayoutSpec.PROVISIONAL
    private fun provider() = ChampionsVisualStateProvider("session", "champions_reg_m_d", "test", ChampionsSlotMatcher(bank))

    private fun screen(parts: Map<NormalizedRect, (Int, Int, PixelRect) -> Int>): ArgbFrame {
        val width = 1280
        val height = 720
        val pixels = IntArray(width * height) { 0xFF203060.toInt() }
        for ((region, paint) in parts) {
            val rect = region.toPixels(PixelRect(0, 0, width, height))
            for (y in rect.top until rect.bottom) for (x in rect.left until rect.right) pixels[y * width + x] = paint(x - rect.left, y - rect.top, rect)
        }
        return ArgbFrame(width, height, pixels)
    }

    /** Sprite numbers per slot; null leaves the slot empty. */
    private fun preview(player: List<Int?>, opponent: List<Int?>) = screen(
        listOf(VisualSide.PLAYER to player, VisualSide.OPPONENT to opponent).flatMap { (side, seeds) ->
            seeds.mapIndexedNotNull { index, seed -> seed?.let { layout.slots(side)[index] to it } }
        }.associate { (region, seed) ->
            region to sprite(seed, 512).let { art -> { x: Int, y: Int, rect: PixelRect -> art[x * 512 / rect.width, y * 512 / rect.height] } }
        }
    )

    private fun battle(player: List<Float>, opponent: List<Float>) = screen(
        (layout.playerHpBars zip player).plus(layout.opponentHpBars zip opponent).associate { (region, ratio) ->
            region to { x: Int, y: Int, rect: PixelRect -> if (y == 0 || y == rect.height - 1) -1 else if (x < rect.width * ratio) green else track }
        }
    )

    private fun accepted(result: FrameResult) = (result as FrameResult.Accepted).state
    private fun rejected(result: FrameResult) = (result as FrameResult.Rejected).reason

    @Test
    fun `team preview becomes an inferred snapshot with hidden values unknown`() {
        val provider = provider()
        val seen = mutableListOf<VersionedBattleSnapshot>()
        provider.addListener { seen += it }
        assertNull(provider.latestSnapshot())
        val state = accepted(provider.onTeamPreviewFrame(preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 40, null, 2)), 1000))
        val snapshot = state.snapshot
        assertEquals(ObservationSourceKind.RESTRICTED_EXTERNAL, snapshot.sourceKind)
        assertEquals((1..6).map { "Species $it" }, snapshot.playerCombatants.map { it.species.value })
        assertEquals(listOf("Species 7", "Species 8", "Species 1", null, null, "Species 2"), snapshot.opponentCombatants.map { it.species.value })
        assertEquals(FieldProvenance.INFERRED, snapshot.opponentCombatants[0].species.provenance)
        assertEquals(1000L, snapshot.opponentCombatants[0].species.observedAtMs)
        assertEquals(FieldProvenance.UNKNOWN, snapshot.opponentCombatants[3].species.provenance)
        assertHiddenValuesUnknown(state)
        assertEquals(listOf(snapshot), seen)
        // A later frame replaces the reading; it is not merged into a stale one.
        val next = accepted(provider.onTeamPreviewFrame(preview(listOf(1, 2, 3, 4, 5, 6), listOf(null, 8, 1, null, null, 2)), 2000))
        assertNull(next.snapshot.opponentCombatants[0].species.value)
        assertTrue(next.snapshot.sequenceOrFrame > snapshot.sequenceOrFrame)
    }

    private fun assertHiddenValuesUnknown(state: ChampionsVisualState) {
        for (combatant in state.snapshot.opponentCombatants) {
            assertEquals(4, combatant.moves.size)
            for (value in combatant.moves + combatant.heldItem + combatant.ability + combatant.status + combatant.currentHp + combatant.maxHp + combatant.statStages) {
                assertEquals(FieldProvenance.UNKNOWN, value.provenance)
                assertNull(value.value)
            }
        }
        for (slot in state.opponentSlots) assertEquals(FieldProvenance.UNKNOWN, slot.statPoints.provenance)
    }

    @Test
    fun `manual correction beats every visual reading until cleared`() {
        val provider = provider()
        val frame = preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 40, null, 2))
        accepted(provider.onTeamPreviewFrame(frame, 1000))
        var state = provider.overrideSlot(VisualSide.OPPONENT, 0, " Garchomp ", 1500)!!
        fun first() = state.snapshot.opponentCombatants[0].species
        assertEquals("Garchomp", first().value)
        assertEquals(FieldProvenance.IMPORTED, first().provenance)
        assertEquals(ChampionsVisualStateProvider.MANUAL, first().sourceDetail)
        assertHiddenValuesUnknown(state)
        assertEquals("the other side is untouched", "Species 1", state.snapshot.playerCombatants[0].species.value)
        // Also against later frames, one of them captured before the correction was made.
        for (time in listOf(1200L, 3000L)) {
            state = accepted(provider.onTeamPreviewFrame(frame, time))
            assertEquals("Garchomp", first().value)
            assertEquals("the reading stays available", "Species 7", state.opponentSlots[0].match!!.species)
        }
        state = provider.clearOverride(VisualSide.OPPONENT, 0, 3500)!!
        assertEquals("Species 7", first().value)
        assertEquals(FieldProvenance.INFERRED, first().provenance)
        // An unreadable slot, and a slot before any frame, can be filled in by hand.
        assertEquals("Incineroar", provider.overrideSlot(VisualSide.OPPONENT, 4, "Incineroar", 3600)!!.snapshot.opponentCombatants[4].species.value)
        assertEquals("Incineroar", provider().overrideSlot(VisualSide.PLAYER, 5, "Incineroar", 0)!!.snapshot.playerCombatants[5].species.value)
        for (index in listOf(-1, 6)) assertThrows(IllegalArgumentException::class.java) { provider.overrideSlot(VisualSide.PLAYER, index, "Garchomp", 4000) }
        assertThrows(IllegalArgumentException::class.java) { provider.overrideSlot(VisualSide.PLAYER, 0, " ", 4000) }
    }

    @Test
    fun `battle frames give HP shares, never HP numbers`() {
        val provider = provider()
        accepted(provider.onTeamPreviewFrame(preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 2, 3, 4)), 1000))
        val state = accepted(provider.onBattleFrame(battle(listOf(1f, 0.5f), listOf(0.25f, 0f)), 2000))
        assertEquals(1f, state.playerHp[0].value!!, 0.01f)
        assertEquals(0.5f, state.playerHp[1].value!!, 0.01f)
        assertEquals(0.25f, state.opponentHp[0].value!!, 0.01f)
        assertEquals(0f, state.opponentHp[1].value!!, 0f)
        assertEquals(FieldProvenance.INFERRED, state.opponentHp[0].provenance)
        assertEquals("Team Preview is kept", "Species 7", state.snapshot.opponentCombatants[0].species.value)
        assertHiddenValuesUnknown(state)
        // Four dark strips are not four fainted Pokémon.
        assertEquals(FrameRejection.NO_HP_BAR_VISIBLE, rejected(provider.onBattleFrame(battle(listOf(0f, 0f), listOf(0f, 0f)), 3000)))
        assertEquals(FrameRejection.NO_HP_BAR_VISIBLE, rejected(provider.onBattleFrame(screen(emptyMap<NormalizedRect, (Int, Int, PixelRect) -> Int>().plus(
            layout.fieldIndicator to { x: Int, _: Int, _: PixelRect -> if (x % 2 == 0) -1 else black })), 3000)))
        assertEquals(1f, provider.latestState()!!.playerHp[0].value!!, 0.01f)
    }

    @Test
    fun `unusable frames change nothing`() {
        val provider = provider()
        val good = preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 2, 3, 4))
        val before = accepted(provider.onTeamPreviewFrame(good, 1000))
        for (read in listOf(provider::onTeamPreviewFrame, provider::onBattleFrame)) {
            assertEquals(FrameRejection.BLACK_OR_SECURE, rejected(read(image(1280, 720) { _, _ -> black }, 2000)))
            assertEquals(FrameRejection.UNSUPPORTED_SIZE, rejected(read(noise(720, 1280), 2000)))
            assertEquals(FrameRejection.OUT_OF_ORDER, rejected(read(good, 999)))
        }
        assertEquals(before, provider.latestState())
        assertEquals(before.snapshot, provider.latestSnapshot())
    }

    @Test
    fun `invalidation forgets readings and corrections, closing is final`() {
        val provider = provider()
        val seen = mutableListOf<VersionedBattleSnapshot>()
        val listener: (VersionedBattleSnapshot) -> Unit = { seen += it }
        val good = preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 2, 3, 4))
        // A fence before the first frame must not block the frames after it.
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 0, 50)
        provider.addListener(listener)
        accepted(provider.onTeamPreviewFrame(good, 1000))
        provider.overrideSlot(VisualSide.OPPONENT, 0, "Garchomp", 1100)
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 1200, null)
        assertNull(provider.latestState())
        assertFalse(provider.latestSnapshot()!!.isValid)
        assertFalse(seen.last().isValid)
        assertEquals("the correction belonged to the last battle", "Species 7", accepted(provider.onTeamPreviewFrame(good, 2000)).snapshot.opponentCombatants[0].species.value)
        provider.close()
        assertEquals(SnapshotInvalidationReason.PROVIDER_DISCONNECT, seen.last().invalidationReason)
        val count = seen.size
        assertEquals(FrameRejection.CLOSED, rejected(provider.onTeamPreviewFrame(good, 3000)))
        assertNull(provider.overrideSlot(VisualSide.PLAYER, 0, "Garchomp", 3000))
        provider.close()
        assertEquals(count, seen.size)
        assertNotNull(provider.latestSnapshot())
    }

    private val good by lazy { preview(listOf(1, 2, 3, 4, 5, 6), listOf(7, 8, 1, 2, 3, 4)) }

    @Test
    fun `a correction made inside a listener reaches everyone in order`() {
        val provider = provider()
        val first = mutableListOf<VersionedBattleSnapshot>()
        val second = mutableListOf<VersionedBattleSnapshot>()
        provider.addListener {
            first += it
            if (first.size == 1) provider.overrideSlot(VisualSide.OPPONENT, 0, "Garchomp", 1100)
        }
        provider.addListener { second += it }
        accepted(provider.onTeamPreviewFrame(good, 1000))
        for (seen in listOf(first, second)) {
            assertEquals(listOf(1L, 2L), seen.map { it.sequenceOrFrame })
            assertEquals(listOf("Species 7", "Garchomp"), seen.map { it.opponentCombatants[0].species.value })
        }
        assertEquals(second.last(), provider.latestSnapshot())
    }

    @Test
    fun `closing inside a listener makes the disconnect the last notification`() {
        val provider = provider()
        val first = mutableListOf<VersionedBattleSnapshot>()
        val second = mutableListOf<VersionedBattleSnapshot>()
        provider.addListener {
            first += it
            if (it.isValid) provider.close()
        }
        provider.addListener { second += it }
        provider.onTeamPreviewFrame(good, 1000)
        assertEquals(listOf(null, SnapshotInvalidationReason.PROVIDER_DISCONNECT), first.map { it.invalidationReason })
        // Nothing valid is delivered once close() has returned.
        assertEquals(listOf(SnapshotInvalidationReason.PROVIDER_DISCONNECT), second.map { it.invalidationReason })
        assertEquals(FrameRejection.CLOSED, rejected(provider.onTeamPreviewFrame(good, 2000)))
    }

    @Test
    fun `listeners can be removed and can fail during a notification`() {
        val provider = provider()
        val seen = mutableListOf<Long>()
        val removed: (VersionedBattleSnapshot) -> Unit = { seen += -1L }
        provider.addListener { provider.removeListener(removed) }
        provider.addListener { if (it.sequenceOrFrame == 1L) error("broken listener") }
        provider.addListener(removed)
        provider.addListener { seen += it.sequenceOrFrame }
        assertThrows(IllegalStateException::class.java) { provider.onTeamPreviewFrame(good, 1000) }
        provider.onTeamPreviewFrame(good, 2000)
        assertEquals(listOf(1L, 2L), seen)
    }

    @Test
    fun `concurrent publications are delivered in order`() {
        val provider = provider()
        val seen = java.util.Collections.synchronizedList(mutableListOf<Long>())
        provider.addListener { Thread.yield() }
        provider.addListener { seen += it.sequenceOrFrame }
        val threads = (0 until 4).map { slot -> Thread { repeat(50) { provider.overrideSlot(VisualSide.PLAYER, slot, "Species $it", 1000) } } }
        threads.forEach(Thread::start)
        threads.forEach { it.join(10_000) }
        assertEquals((1L..200L).toList(), seen.toList())
    }

    @Test
    fun `a delayed frame does not bring back a battle that ended`() {
        val provider = provider()
        accepted(provider.onTeamPreviewFrame(good, 1000))
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2000, null)
        for (time in listOf(1500L, 2000L)) assertEquals(FrameRejection.OUT_OF_ORDER, rejected(provider.onTeamPreviewFrame(good, time)))
        assertNull(provider.latestState())
        assertFalse(provider.latestSnapshot()!!.isValid)
        assertTrue(accepted(provider.onTeamPreviewFrame(good, 2500)).snapshot.isValid)
        // Without a time, everything up to the last snapshot is meant.
        provider.invalidate(SnapshotInvalidationReason.MANUAL_CLEAR, 0, null)
        assertEquals(FrameRejection.OUT_OF_ORDER, rejected(provider.onTeamPreviewFrame(good, 2500)))
        accepted(provider.onTeamPreviewFrame(good, 2501))
        // Also when the battle ended before anything was read from it.
        val fresh = provider()
        fresh.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2000, null)
        assertEquals(FrameRejection.OUT_OF_ORDER, rejected(fresh.onTeamPreviewFrame(good, 1500)))
    }

    @Test
    fun `a delayed correction does not bring back a battle that ended`() {
        val provider = provider()
        accepted(provider.onTeamPreviewFrame(good, 1000))
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2000, null)
        val seen = mutableListOf<VersionedBattleSnapshot>()
        provider.addListener { seen += it }
        for (time in listOf(1500L, 2000L)) assertNull(provider.overrideSlot(VisualSide.OPPONENT, 0, "Garchomp", time))
        assertNull(provider.latestState())
        assertFalse(provider.latestSnapshot()!!.isValid)
        assertEquals(emptyList<VersionedBattleSnapshot>(), seen)
        fun first(state: ChampionsVisualState) = state.snapshot.opponentCombatants[0].species.value
        assertEquals("nothing leaks into the next battle", "Species 7", first(accepted(provider.onTeamPreviewFrame(good, 2500))))
        assertEquals("Garchomp", first(provider.overrideSlot(VisualSide.OPPONENT, 0, "Garchomp", 2600)!!))
    }

    @Test
    fun `a delayed clear does not remove a correction of the next battle`() {
        val provider = provider()
        accepted(provider.onTeamPreviewFrame(good, 1000))
        provider.invalidate(SnapshotInvalidationReason.BATTLE_EXIT, 2000, null)
        assertNull("nor bring back the old battle", provider.clearOverride(VisualSide.OPPONENT, 0, 1500))
        assertNull(provider.latestState())
        val corrected = provider.overrideSlot(VisualSide.OPPONENT, 0, "Garchomp", 2100)!!
        for (time in listOf(1500L, 2000L)) assertNull(provider.clearOverride(VisualSide.OPPONENT, 0, time))
        assertEquals(corrected, provider.latestState())
        val next = accepted(provider.onTeamPreviewFrame(good, 2500))
        assertEquals("Garchomp", next.snapshot.opponentCombatants[0].species.value)
        assertEquals("Species 7", provider.clearOverride(VisualSide.OPPONENT, 0, 2600)!!.snapshot.opponentCombatants[0].species.value)
    }
}
