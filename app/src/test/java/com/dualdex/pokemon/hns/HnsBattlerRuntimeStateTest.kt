package com.dualdex.pokemon.hns

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.Gen3VanillaDataPack
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.ProfileOverlayDataPack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Live H&S 2.0.5 battler runtime state at the Kotlin/production boundary (issue #9).
 *
 * The native reader owns the memory observation; these tests pin the tuple decode,
 * the ability-catalogue naming boundary, and the sentinel/domain honesty of the
 * type observations. Ability IDs below are pinned from the upstream
 * include/constants/abilities.h (Release-v2.0.5); type IDs from
 * include/constants/pokemon.h.
 *
 * Scope: this is observability only. A resolved ability identity is a NAME for an
 * observed ID — never evidence that the damage calculator models the ability.
 */
class HnsBattlerRuntimeStateTest {

    @Test fun `contact reaction tail never defaults an unread chosen move`() {
        val raw=observedTuple().copyOf(178)
        raw[174]=1;raw[175]=1;raw[176]=653;raw[177]=0
        val observed=HnsBattlerRuntimeState.fromNativeArray(raw)
        assertTrue(observed.contactReactionStateObserved);assertEquals(653,observed.chosenMove);assertEquals(0,observed.protectedMethod)
        for(changed in listOf(raw.copyOf(174),raw.copyOf().also {it[175]=0},raw.copyOf().also {it[174]=2},
            raw.copyOf().also {it[176]=935},raw.copyOf().also {it[177]=128})) {
            val unknown=HnsBattlerRuntimeState.fromNativeArray(changed)
            assertFalse(unknown.contactReactionStateObserved);assertNull(unknown.chosenMove);assertNull(unknown.protectedMethod)
        }
    }

    @Test fun `battler position decodes without the Doubles packet and is never inferred from the index`() {
        val raw = observedTuple(battler = 1).copyOf(210).apply {
            this[182] = 1
            this[183] = 3 // friendship is also a valid position value
            this[206] = 1
            this[207] = 1 // last accuracy operand
            this[208] = 1
        }
        for ((position, playerSide) in listOf(0 to true, 1 to false, 2 to true, 3 to false)) {
            val state = HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[209] = position })
            assertNull(state.doubles)
            assertEquals(3, state.friendship)
            assertEquals(true, state.usedMicleBerry)
            assertEquals(position, state.battlerPosition)
            assertEquals(playerSide, state.isPlayerSide)
        }
        for (unread in listOf(raw.copyOf(208), raw.copyOf(209),
            raw.copyOf().also { it[208] = 0 }, raw.copyOf().also { it[208] = 2 },
            raw.copyOf().also { it[209] = 4 }, raw.copyOf().also { it[209] = -1 })) {
            val state = HnsBattlerRuntimeState.fromNativeArray(unread)
            assertNull(state.battlerPosition)
            assertNull(state.isPlayerSide)
        }
    }

    @Test fun `an invalid Group D sibling keeps the observed Transform bit but authorizes no operand`() {
        // Battler 1 of positions [1, 0, 3, 2], without the shared Doubles packet.
        val raw = c4eObservedTuple().copyOf(210)
        raw[0] = 3 // OBSERVED_INVALID
        raw[1] = 1
        raw[40] = 4
        raw[47] = 1 // volatile window read
        raw[80] = 1 // transformed
        raw[208] = 1
        for ((slot, invalid) in listOf(82 to 6, 78 to 8, 79 to 2, 81 to 2, 83 to 2, 84 to 2, 85 to 2, 86 to 2, 95 to 2)) {
            val state = HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[slot] = invalid })
            val case = "raw[$slot] = $invalid"
            assertEquals(case, HnsBattlerRuntimeStatus.OBSERVED_INVALID, state.status)
            assertNull(case, state.doubles)
            assertEquals(case, true, state.isPlayerSide)
            assertTrue(case, state.volatileTransformed)
            assertFalse(case, state.groupDVolatilesObserved)
            assertEquals(case, 0, state.volatileParadoxBoostedStat)
            assertFalse(case, state.volatileNeutralizingGas)
        }
        // The bit still needs its own evidence: a read window, a full tuple and an in-domain set value.
        for (unread in listOf(raw.copyOf().also { it[47] = 0 }, raw.copyOf(96),
            raw.copyOf().also { it[80] = 0 }, raw.copyOf().also { it[80] = 2 })) {
            assertFalse(HnsBattlerRuntimeState.fromNativeArray(unread).volatileTransformed)
        }
    }

    /** A full tuple whose volatile window is read, with Transform set and every Group D sibling in domain. */
    private fun observedTransformTuple(): IntArray = c4eObservedTuple().copyOf(210).also {
        it[47] = 1
        it[80] = 1
        val state = HnsBattlerRuntimeState.fromNativeArray(it)
        assertTrue(state.volatileTransformed)
        assertTrue(state.groupDVolatilesObserved)
    }

    @Test fun `a malformed volatile read flag observes neither Transform nor Group D`() {
        for (flag in listOf(2, -1)) {
            val state = HnsBattlerRuntimeState.fromNativeArray(observedTransformTuple().also { it[47] = flag })
            assertFalse("raw[47] = $flag", state.volatileTransformed)
            assertFalse("raw[47] = $flag", state.groupDVolatilesObserved)
        }
    }

    @Test fun `a malformed Transform bit observes neither Transform nor Group D`() {
        for (bit in listOf(2, -1)) {
            val state = HnsBattlerRuntimeState.fromNativeArray(observedTransformTuple().also { it[80] = bit })
            assertFalse("raw[80] = $bit", state.volatileTransformed)
            assertFalse("raw[80] = $bit", state.groupDVolatilesObserved)
        }
    }

    // ------------------------------------------------------------------
    // Tuple decode
    // ------------------------------------------------------------------

    private fun observedTuple(
        battler: Int = 0,
        slot: Int = 0,
        ability: Int = 66,
        abilityInvalid: Int = 0,
        types: List<Int> = listOf(11, 0, 0),
        typesInvalid: Int = 0,
        item: Int = 426,
        itemInvalid: Int = 0
    ): IntArray = intArrayOf(
        /* status */ 2, /* battler */ battler, /* slot */ slot, /* slotKnown */ 1,
        /* abilityObserved */ 1, /* abilityInvalid */ abilityInvalid, /* abilityId */ ability,
        /* typesObserved */ 1, /* typesInvalid */ typesInvalid, /* count */ types.size,
        /* types */ *(types + List(3 - types.size) { 0 }).toIntArray(),
        /* itemObserved */ 1, /* itemInvalid */ itemInvalid, /* itemId */ item
    )

    @Test
    fun `observed tuple decodes with authoritative provenance`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple())
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertEquals(0, st.battlerIndex)
        assertEquals(0, st.partySlot)
        assertEquals(66, st.abilityId)
        assertFalse(st.abilityOutOfDomain)
        assertEquals(3, st.types.size)
        assertEquals(11, st.types[0].raw)
        assertTrue(st.types[0].observed)
        assertFalse(st.typesOutOfDomain)
        assertEquals(426, st.itemId)
        assertFalse(st.itemOutOfDomain)
    }

    @Test
    fun `unavailable and malformed tuples decode to a clean default`() {
        for (raw in listOf<IntArray?>(null, intArrayOf(), intArrayOf(0), IntArray(12))) {
            val st = HnsBattlerRuntimeState.fromNativeArray(raw)
            assertEquals(HnsBattlerRuntimeStatus.UNAVAILABLE, st.status)
            assertNull(st.battlerIndex)
            assertNull(st.partySlot)
            assertNull(st.abilityId)
            assertNull(st.itemId)
            assertTrue(st.types.isEmpty())
        }
        // An explicit unavailable status with trailing zeros must not invent fields.
        val st = HnsBattlerRuntimeState.fromNativeArray(
            intArrayOf(0, 3, 2, 1, 1, 0, 66, 1, 0, 3, 11, 0, 0, 1, 0, 426)
        )
        assertEquals(HnsBattlerRuntimeStatus.UNAVAILABLE, st.status)
        assertNull(st.abilityId)
        assertNull(st.itemId)
    }

    @Test
    fun `ambiguous status carries no observation at all`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            intArrayOf(1, 3, 2, 1, 1, 0, 66, 1, 0, 3, 1, 2, 3, 1, 0, 426)
        )
        assertEquals(HnsBattlerRuntimeStatus.AMBIGUOUS, st.status)
        assertNull(st.battlerIndex)
        assertNull(st.abilityId)
        assertNull(st.itemId)
        assertTrue(st.types.isEmpty())
    }

    @Test
    fun `unknown party slot is never coerced to slot 0`() {
        val raw = observedTuple(slot = -1)
        raw[3] = 0 // partySlotKnown = false
        val st = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertNull(st.partySlot)
    }

    // ------------------------------------------------------------------
    // Gap C4e live-operand tuple decode (slots 42-59)
    // ------------------------------------------------------------------

    /**
     * A full 60-int native tuple with every Gap C4e operand independently settable. The
     * production JNI emits this layout; constructing it here (rather than building the Kotlin
     * object directly) is what exercises the exact decoder production depends on.
     */
    private fun c4eObservedTuple(
        hpObserved: Int = 1,
        hp: Int = 14,
        maxHp: Int = 20,
        statusObserved: Int = 1,
        status1: Int = 0,
        volatilesObserved: Int = 1,
        electrified: Int = 0,
        glaiveRush: Int = 0,
        minimize: Int = 0,
        semiInvulnerable: Int = 0,
        gimmickObserved: Int = 1,
        activeGimmick: Int = 0,
        fieldStatusesReadable: Int = 1,
        fieldStatuses: Int = 0,
        weatherReadable: Int = 1,
        battleWeather: Int = 0,
        sideStatusesReadable: Int = 1,
        sideStatuses: Int = 0
    ): IntArray {
        val t = IntArray(60)
        /* [0..15] identity / ability / types / item */
        t[0] = 2 // OBSERVED
        t[1] = 0
        t[2] = 0
        t[3] = 1
        t[4] = 1
        t[5] = 0
        t[6] = 66
        t[7] = 1
        t[8] = 0
        t[9] = 3
        t[10] = 11
        t[11] = 0
        t[12] = 0
        t[13] = 1
        t[14] = 0
        t[15] = 426
        /* [16..21] raw battle stats */
        t[16] = 1
        t[17] = 100
        t[18] = 80
        t[19] = 70
        t[20] = 90
        t[21] = 85
        /* [22..30] stat stages (hp..eva) */
        t[22] = 1
        for (s in 0 until 8) t[23 + s] = s - 4
        /* [31..37] badge state */
        t[31] = 1
        t[32] = 1
        t[33] = 0
        t[34] = 1
        t[35] = 0
        t[36] = 1
        t[37] = 0x91
        /* [38..41] battle-level topology */
        t[38] = 0b0010
        t[39] = 1
        t[40] = 2
        t[41] = 1
        /* [42..55] Gap C4e live operands */
        t[42] = hpObserved
        t[43] = hp
        t[44] = maxHp
        t[45] = statusObserved
        t[46] = status1
        t[47] = volatilesObserved
        t[48] = electrified
        t[49] = glaiveRush
        t[50] = minimize
        t[51] = semiInvulnerable
        t[52] = gimmickObserved
        t[53] = activeGimmick
        t[54] = fieldStatusesReadable
        t[55] = fieldStatuses
        /* [56..59] live field conditions */
        t[56] = weatherReadable
        t[57] = battleWeather
        t[58] = sideStatusesReadable
        t[59] = sideStatuses
        return t
    }

    /**
     * The correction-pass 62-int tuple: the accepted 60-int C4e layout extended with
     * `[60] chargeTimer` and `[61] tarShot`. Kept separate from [c4eObservedTuple] so the
     * accepted 60-slot decoder tests stay byte-for-byte unchanged.
     */
    private fun c4eTransientTuple(
        chargeTimer: Int = 0,
        tarShot: Int = 0,
        volatilesObserved: Int = 1
    ): IntArray = c4eObservedTuple(volatilesObserved = volatilesObserved) +
        intArrayOf(chargeTimer, tarShot)

    @Test
    fun `62-element tuple decodes the charge timer and tar shot`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(c4eTransientTuple(chargeTimer = 2, tarShot = 1))
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertTrue(st.transientVolatilesObserved)
        assertEquals(2, st.volatileChargeTimer)
        assertTrue(st.volatileTarShot)
    }

    @Test
    fun `60-element tuple leaves charge timer and tar shot explicitly unobserved`() {
        // The accepted 60-int contract still decodes, but the correction-pass operands are
        // absent rather than defaulted to a neutral charge/tar-shot observation.
        val st = HnsBattlerRuntimeState.fromNativeArray(c4eObservedTuple())
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertFalse(st.transientVolatilesObserved)
        assertEquals(0, st.volatileChargeTimer)
        assertFalse(st.volatileTarShot)
    }

    @Test
    fun `battle topology slots decode an observed count and keep an unread count unobserved`() {
        // Review round 5: the boundary consumes the battle format from these slots, so the
        // readability bit must distinguish an observed count from a payload that was never read.
        val observed = HnsBattlerRuntimeState.fromNativeArray(c4eObservedTuple())
        assertTrue(observed.battlersCountReadable)
        assertEquals(2, observed.battlersCount)

        val unreadable = HnsBattlerRuntimeState.fromNativeArray(
            c4eObservedTuple().also { it[41] = 0 }
        )
        assertFalse(unreadable.battlersCountReadable)
        assertEquals(
            "a payload without the readability bit must never mean 'zero battlers'",
            0, unreadable.battlersCount
        )
    }

    @Test
    fun `unread volatile window keeps charge timer and tar shot unobserved`() {
        // Payload slots hold tempting values, but the shared volatile window was not read, so
        // neither operand may be promoted to an observation.
        val st = HnsBattlerRuntimeState.fromNativeArray(
            c4eTransientTuple(chargeTimer = 3, tarShot = 1, volatilesObserved = 0)
        )
        assertFalse(st.transientVolatilesObserved)
        assertEquals(0, st.volatileChargeTimer)
        assertFalse(st.volatileTarShot)
    }

    @Test
    fun `out of semantic domain charge timer remains visible for boundary refusal`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(c4eTransientTuple(chargeTimer = 3))
        assertTrue(st.transientVolatilesObserved)
        assertEquals(3, st.volatileChargeTimer)
    }

    /**
     * The review-round-4 72-int tuple: the 62-int correction-pass layout extended with the
     * persistent volatile operands [62..71] (type-immunity bypass, grounding, ability suppression,
     * Roost, and the GetAdjustedDamage substitute/endured states).
     */
    private fun c4ePersistentTuple(
        volatilesObserved: Int = 1,
        foresight: Int = 0,
        miracleEye: Int = 0,
        root: Int = 0,
        smackDown: Int = 0,
        telekinesis: Int = 0,
        magnetRise: Int = 0,
        gastroAcid: Int = 0,
        roostActive: Int = 0,
        substitute: Int = 0,
        endured: Int = 0
    ): IntArray = c4eTransientTuple(volatilesObserved = volatilesObserved) +
        intArrayOf(
            foresight, miracleEye, root, smackDown, telekinesis,
            magnetRise, gastroAcid, roostActive, substitute, endured
        )

    @Test
    fun `72-element tuple decodes every persistent volatile`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            c4ePersistentTuple(
                foresight = 1, miracleEye = 1, root = 1, smackDown = 1, telekinesis = 1,
                magnetRise = 1, gastroAcid = 1, roostActive = 1, substitute = 1, endured = 1
            )
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertTrue(st.persistentVolatilesObserved)
        assertTrue(st.volatileForesight)
        assertTrue(st.volatileMiracleEye)
        assertTrue(st.volatileRoot)
        assertTrue(st.volatileSmackDown)
        assertTrue(st.volatileTelekinesis)
        assertTrue(st.volatileMagnetRise)
        assertTrue(st.volatileGastroAcid)
        assertTrue(st.volatileRoostActive)
        assertTrue(st.volatileSubstitute)
        assertTrue(st.volatileEndured)
    }

    @Test
    fun `observed-false volatile window keeps every persistent bit non-authoritative`() {
        // The window was not read, but every persistent payload slot holds a tempting 1: no bit
        // may be promoted to an observation.
        val st = HnsBattlerRuntimeState.fromNativeArray(
            c4ePersistentTuple(
                volatilesObserved = 0,
                foresight = 1, miracleEye = 1, root = 1, smackDown = 1, telekinesis = 1,
                magnetRise = 1, gastroAcid = 1, roostActive = 1, substitute = 1, endured = 1
            )
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertFalse(st.volatilesObserved)
        assertFalse(st.persistentVolatilesObserved)
        assertFalse(st.volatileForesight)
        assertFalse(st.volatileMiracleEye)
        assertFalse(st.volatileRoot)
        assertFalse(st.volatileSmackDown)
        assertFalse(st.volatileTelekinesis)
        assertFalse(st.volatileMagnetRise)
        assertFalse(st.volatileGastroAcid)
        assertFalse(st.volatileRoostActive)
        assertFalse(st.volatileSubstitute)
        assertFalse(st.volatileEndured)
    }

    @Test
    fun `legacy 62-element tuple leaves every persistent volatile unobserved`() {
        // The accepted transient tuple still decodes; the review-round-4 operands are absent
        // rather than defaulted to a neutral-looking observation.
        val st = HnsBattlerRuntimeState.fromNativeArray(c4eTransientTuple(chargeTimer = 2, tarShot = 1))
        assertTrue(st.transientVolatilesObserved)
        assertFalse(st.persistentVolatilesObserved)
        assertFalse(st.volatileForesight)
        assertFalse(st.volatileMiracleEye)
        assertFalse(st.volatileRoot)
        assertFalse(st.volatileSmackDown)
        assertFalse(st.volatileTelekinesis)
        assertFalse(st.volatileMagnetRise)
        assertFalse(st.volatileGastroAcid)
        assertFalse(st.volatileRoostActive)
        assertFalse(st.volatileSubstitute)
        assertFalse(st.volatileEndured)
        // A 70-int tuple (the previous correction length) also stops short of the new slots.
        val preRound4 = c4ePersistentTuple(foresight = 1, endured = 1).copyOfRange(0, 70)
        val st2 = HnsBattlerRuntimeState.fromNativeArray(preRound4)
        assertFalse(st2.persistentVolatilesObserved)
        assertFalse(st2.volatileForesight)
        assertFalse(st2.volatileEndured)
    }

    @Test
    fun `gastroAcid observed suppresses the effective ability while the raw id is preserved`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(c4ePersistentTuple(gastroAcid = 1))
        assertEquals(66, st.abilityId)
        assertTrue(st.persistentVolatilesObserved)
        assertEquals(0, st.effectiveAbilityId)
    }

    @Test
    fun `unobserved persistent window leaves the effective ability at the raw id`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(c4eTransientTuple())
        assertFalse(st.persistentVolatilesObserved)
        assertEquals(66, st.abilityId)
        assertEquals(66, st.effectiveAbilityId)
    }

    @Test
    fun `full observed tuple decodes every C4e live operand`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            c4eObservedTuple(
                hp = 14,
                maxHp = 20,
                status1 = 0x10,
                electrified = 1,
                glaiveRush = 1,
                minimize = 1,
                semiInvulnerable = 3,
                activeGimmick = 5,
                fieldStatuses = 0x400,
                battleWeather = 0x7,
                sideStatuses = 0x3
            )
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        // Older fields decode unchanged alongside the new ones.
        assertEquals(66, st.abilityId)
        assertEquals(426, st.itemId)
        assertEquals(100, st.rawAttack)
        assertEquals(listOf(-4, -3, -2, -1, 0, 1, 2, 3), st.statStages)
        // [42..46]
        assertTrue(st.hpObserved)
        assertEquals(14, st.hp)
        assertEquals(20, st.maxHp)
        assertTrue(st.statusObserved)
        assertEquals(0x10, st.status1)
        // [47..51]
        assertTrue(st.volatilesObserved)
        assertTrue(st.volatileElectrified)
        assertTrue(st.volatileGlaiveRush)
        assertTrue(st.volatileMinimize)
        assertEquals(3, st.volatileSemiInvulnerable)
        // [52..55]
        assertTrue(st.gimmickObserved)
        assertEquals(5, st.activeGimmick)
        assertTrue(st.fieldStatusesReadable)
        assertEquals(0x400, st.fieldStatuses)
        // [56..59]
        assertTrue(st.weatherReadable)
        assertEquals(0x7, st.battleWeather)
        assertTrue(st.sideStatusesReadable)
        assertEquals(0x3, st.sideStatuses)
    }

    @Test
    fun `97 element tuple decodes state backed Group D fields and shorter tuples leave them unknown`() {
        val raw = IntArray(97).also { tuple ->
            c4eObservedTuple().copyInto(tuple)
            tuple[47] = 1 // the shared volatile window is readable
            tuple[76] = 1
            tuple[77] = 0x12345678
            tuple[78] = 3
            tuple[79] = 1
            tuple[80] = 1
            tuple[81] = 1
            tuple[82] = 4
            tuple[83] = 1
            tuple[84] = 1
            tuple[85] = 1
            tuple[86] = 1
            tuple[87] = 1
            tuple[88] = 2
            tuple[89] = 1
            tuple[90] = 5
            tuple[91] = 1
            tuple[92] = 5 // observed TERA enum is preserved, not collapsed to a Dynamax Boolean
            tuple[93] = 1
            tuple[94] = 2
            tuple[96] = 33
        }
        val state = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertTrue(state.groupDVolatilesObserved)
        assertTrue(state.personalityObserved)
        assertEquals(0x12345678, state.personality)
        assertEquals(3, state.volatileSlowStartTimer)
        assertTrue(state.volatileFlashFireBoosted)
        assertTrue(state.volatileTransformed)
        assertTrue(state.volatileBoosterEnergyActivated)
        assertEquals(4, state.volatileParadoxBoostedStat)
        assertTrue(state.volatileVesselOfRuin)
        assertTrue(state.volatileSwordOfRuin)
        assertTrue(state.volatileTabletsOfRuin)
        assertTrue(state.volatileBeadsOfRuin)
        assertTrue(state.firstTurnObserved)
        assertEquals(2, state.isFirstTurn)
        assertTrue(state.supremeOverlordCounterObserved)
        assertEquals(5, state.supremeOverlordCounter)
        assertTrue(state.selectedGimmickObserved)
        assertEquals(5, state.selectedGimmick)
        assertTrue(state.analyticTurnOrderObserved)
        assertEquals(2, state.analyticTurnOrder)

        val previous = HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(76))
        assertFalse(previous.groupDVolatilesObserved)
        assertFalse(previous.personalityObserved)
        assertFalse(previous.firstTurnObserved)
        assertFalse(previous.supremeOverlordCounterObserved)
        assertFalse(previous.selectedGimmickObserved)
        assertFalse(previous.analyticTurnOrderObserved)
        for (length in 76 until raw.size) {
            val short = HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(length))
            assertFalse("short tuple $length is not an observation", short.groupDVolatilesObserved)
            assertFalse(short.selectedGimmickObserved)
            assertFalse(short.analyticTurnOrderObserved)
        }
        for ((slot, invalid) in listOf(78 to 8, 79 to 2, 82 to 6, 95 to -1)) {
            assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[slot] = invalid }).groupDVolatilesObserved)
        }
        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[90] = 6 }).supremeOverlordCounterObserved)
        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[88] = 4 }).firstTurnObserved)
        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[92] = 6 }).selectedGimmickObserved)
        for (selected in 0 until HnsGroupDLayout.GIMMICKS_COUNT) {
            val decoded = HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[92] = selected })
            assertTrue(decoded.selectedGimmickObserved)
            assertEquals(selected, decoded.selectedGimmick)
        }
        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[96] = 0 }).analyticTurnOrderObserved)
        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf().also { it[76] = -1 }).personalityObserved)
    }

    @Test
    fun `74-element tuple decodes the current live battle species and older tuple stays unknown`() {
        val raw = c4ePersistentTuple().copyOf(74)
        raw[72] = 1
        raw[73] = 1432 // SPECIES_TERAPAGOS_TERASTAL
        assertEquals(1432, HnsBattlerRuntimeState.fromNativeArray(raw).speciesId)
        assertNull(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(72)).speciesId)
    }

    @Test
    fun `observed bit false keeps a nonzero payload non-authoritative`() {
        // Every readability bit clear while the payload slots hold tempting nonzero values: the
        // decoder must report the field unobserved and must NOT promote the payload.
        val st = HnsBattlerRuntimeState.fromNativeArray(
            c4eObservedTuple(
                hpObserved = 0,
                hp = 999,
                maxHp = 999,
                statusObserved = 0,
                status1 = 0x10,
                volatilesObserved = 0,
                electrified = 1,
                glaiveRush = 1,
                minimize = 1,
                semiInvulnerable = 3,
                gimmickObserved = 0,
                activeGimmick = 5,
                fieldStatusesReadable = 0,
                fieldStatuses = 0x400,
                weatherReadable = 0,
                battleWeather = 0x7,
                sideStatusesReadable = 0,
                sideStatuses = 0x3
            )
        )
        assertFalse(st.hpObserved)
        assertEquals(0, st.hp)
        assertEquals(0, st.maxHp)
        assertFalse(st.statusObserved)
        assertEquals(0, st.status1)
        assertFalse(st.volatilesObserved)
        assertFalse(st.volatileElectrified)
        assertFalse(st.volatileGlaiveRush)
        assertFalse(st.volatileMinimize)
        assertEquals(0, st.volatileSemiInvulnerable)
        assertFalse(st.gimmickObserved)
        assertEquals(0, st.activeGimmick)
        assertFalse(st.fieldStatusesReadable)
        assertEquals(0, st.fieldStatuses)
        assertFalse(st.weatherReadable)
        assertEquals(0, st.battleWeather)
        assertFalse(st.sideStatusesReadable)
        assertEquals(0, st.sideStatuses)
    }

    @Test
    fun `legacy 42-element tuple leaves every C4e operand explicitly unobserved`() {
        val legacy = c4eObservedTuple().copyOfRange(0, 42)
        val st = HnsBattlerRuntimeState.fromNativeArray(legacy)
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        // The pre-C4e contract still decodes.
        assertEquals(66, st.abilityId)
        assertEquals(426, st.itemId)
        assertEquals(100, st.rawAttack)
        // Every C4e field is unobserved, not defaulted to a neutral-looking observation.
        assertFalse(st.hpObserved)
        assertEquals(0, st.hp)
        assertEquals(0, st.maxHp)
        assertFalse(st.statusObserved)
        assertEquals(0, st.status1)
        assertFalse(st.volatilesObserved)
        assertFalse(st.volatileElectrified)
        assertFalse(st.volatileGlaiveRush)
        assertFalse(st.gimmickObserved)
        assertEquals(0, st.activeGimmick)
        assertFalse(st.fieldStatusesReadable)
        assertEquals(0, st.fieldStatuses)
        assertFalse(st.weatherReadable)
        assertEquals(0, st.battleWeather)
        assertFalse(st.sideStatusesReadable)
        assertEquals(0, st.sideStatuses)
    }

    @Test
    fun `56-element tuple decodes the C4e operands but leaves weather and screens unobserved`() {
        val shorter = c4eObservedTuple(hp = 14, maxHp = 20, battleWeather = 0x7, sideStatuses = 0x3)
            .copyOfRange(0, 56)
        val st = HnsBattlerRuntimeState.fromNativeArray(shorter)
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED, st.status)
        assertTrue(st.hpObserved)
        assertEquals(14, st.hp)
        assertEquals(20, st.maxHp)
        assertTrue(st.fieldStatusesReadable)
        // The live field-condition operands are only decoded from the 60-int tuple.
        assertFalse(st.weatherReadable)
        assertEquals(0, st.battleWeather)
        assertFalse(st.sideStatusesReadable)
        assertEquals(0, st.sideStatuses)
    }

    // ------------------------------------------------------------------
    // Ability identity resolution (naming only)
    // ------------------------------------------------------------------

    @Test
    fun `observed ability id resolves through the pinned catalogue`() {
        val pack = HeartAndSoul205DataPack
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(ability = 66))
        val identity = st.resolveAbilityIdentity(pack)
        assertEquals(DeclaredAbility.Declared(66, "BLAZE"), identity)
        // A second, independently pinned ID: 51 = KEEN_EYE.
        assertEquals(
            DeclaredAbility.Declared(51, "KEEN EYE"),
            HnsBattlerRuntimeState.fromNativeArray(observedTuple(ability = 51))
                .resolveAbilityIdentity(pack)
        )
    }

    @Test
    fun `runtime-observed ids resolve through the pinned catalogue`() {
        // Pinned from the upstream enum; these exact IDs were also observed live on the
        // official 2.0.5 release ROM (see the compatibility evidence document).
        val pack = HeartAndSoul205DataPack
        val cases = mapOf(
            65 to "OVERGROW",   // Chikorita declared slot 0, wild battle
            62 to "GUTS",       // trainer Rattata, effective slot 1
            51 to "KEEN EYE",   // wild Hoothoot, effective slot 1 (differs from naive slot 0)
            15 to "INSOMNIA"    // trainer Hoothoot, declared slot 0
        )
        for ((id, name) in cases) {
            val identity = HnsBattlerRuntimeState.fromNativeArray(observedTuple(ability = id))
                .resolveAbilityIdentity(pack)
            assertEquals(DeclaredAbility.Declared(id, name), identity)
        }
    }

    @Test
    fun `103 element tuple observes item volatiles and preserves zero values`() {
        val raw = IntArray(103).also { tuple ->
            IntArray(97).also { base ->
                c4eObservedTuple().copyInto(base)
                base[47] = 1
                base[78] = 0
                base[82] = 0
                base[91] = 1
                base[93] = 1
                base[94] = 2
            }.copyInto(tuple)
            tuple[100] = HnsGroupDLayout.SPECIES_COUNT
            tuple[101] = HnsGroupDLayout.METRONOME_ITEM_COUNTER_WIDTH
            tuple[102] = HnsGroupDLayout.TRANSFORMED_MON_SPECIES_WIDTH
        }
        val clear = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertTrue(clear.itemVolatilesObserved)
        assertFalse(clear.volatileEmbargo)
        assertEquals(0, clear.volatileMetronomeItemCounter)
        assertEquals(0, clear.volatileTransformedMonSpecies)

        raw[97] = 1
        raw[98] = 5
        raw[99] = 25
        val active = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertTrue(active.itemVolatilesObserved)
        assertTrue(active.volatileEmbargo)
        assertEquals(5, active.volatileMetronomeItemCounter)
        assertEquals(25, active.volatileTransformedMonSpecies)

        assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(102)).itemVolatilesObserved)
        raw[99] = HnsGroupDLayout.SPECIES_COUNT
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID,
            HnsBattlerRuntimeState.fromNativeArray(raw).status)
    }

    @Test
    fun `unresolved in-domain id stays explicitly absent, never substituted`() {
        // ABILITY_NONE (0) is part of the pinned enum: a legitimate observed state
        // whose catalogue identity is an explicit absence.
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(ability = 0))
        assertEquals(DeclaredAbility.Absent, st.resolveAbilityIdentity(HeartAndSoul205DataPack))
    }

    @Test
    fun `out-of-domain ability is never named and never substituted`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            observedTuple(ability = HnsBattlerRuntimeStateIds.ABILITY_ID_MAX + 5, abilityInvalid = 1)
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID, st.status)
        assertEquals(HnsBattlerRuntimeStateIds.ABILITY_ID_MAX + 5, st.abilityId)
        assertNull(st.resolveAbilityIdentity(HeartAndSoul205DataPack))
    }

    @Test
    fun `identity requires the exact hns catalogue`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(ability = 66))
        assertNull(st.resolveAbilityIdentity(Gen3VanillaDataPack))
        assertNull(st.resolveAbilityIdentity(null))
        // A profile overlay wrapping the H&S pack still exposes the pinned catalogue.
        val overlay = ProfileOverlayDataPack(HeartAndSoul205DataPack, emptyMap())
        assertEquals(DeclaredAbility.Declared(66, "BLAZE"), st.resolveAbilityIdentity(overlay))
    }

    @Test
    fun `unavailable state resolves no identity`() {
        assertNull(HnsBattlerRuntimeState.fromNativeArray(null).resolveAbilityIdentity(HeartAndSoul205DataPack))
    }

    // ------------------------------------------------------------------
    // Type observations
    // ------------------------------------------------------------------

    @Test
    fun `type names follow the pinned hns type ids, not the vanilla gba ordering`() {
        // In the pinned enum, 1 = NORMAL (the vanilla GBA ordering maps 0x01 to FIGHTING).
        assertEquals("Normal", hnsRuntimeTypeName(1))
        assertEquals("Fighting", hnsRuntimeTypeName(2))
        assertEquals("Flying", hnsRuntimeTypeName(3))
        assertEquals("Fairy", hnsRuntimeTypeName(19))
        assertEquals("Stellar", hnsRuntimeTypeName(20))
    }

    @Test
    fun `empty-slot sentinel is explicitly null, never Normal`() {
        assertNull(hnsRuntimeTypeName(0))
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(types = listOf(13, 4, 0)))
        assertEquals("Grass", st.types[0].name)
        assertEquals("Poison", st.types[1].name)
        assertNull(st.types[2].name)
        assertTrue(st.types[2].isTypeNoneSentinel)
        assertFalse(st.types[0].isTypeNoneSentinel)
    }

    @Test
    fun `battle-only typeless value keeps its own name`() {
        assertEquals("Mystery", hnsRuntimeTypeName(10))
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(types = listOf(10, 10, 10)))
        assertTrue(st.types.all { it.name == "Mystery" && !it.outOfDomain })
    }

    @Test
    fun `only third-slot Mystery is normalized as H and S unused typing`() {
        fun slots(vararg ids: Int) = ids.map {
            HnsBattlerTypeObservation(observed = true, raw = it, outOfDomain = false)
        }

        assertEquals(listOf("Grass", "Grass"), normalizeHnsBattlerTypes(slots(13, 13, 10)))
        assertEquals(listOf("Normal", "Flying"), normalizeHnsBattlerTypes(slots(1, 3, 10)))
        assertEquals(listOf("Mystery", "Grass"), normalizeHnsBattlerTypes(slots(10, 13, 10)))
        assertEquals(listOf("Normal", "Flying", "Water"), normalizeHnsBattlerTypes(slots(1, 3, 12)))
    }

    @Test
    fun `out-of-domain type stays raw and unnamed`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            observedTuple(types = listOf(13, HnsBattlerRuntimeStateIds.TYPE_ID_MAX + 1, 0), typesInvalid = 1)
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID, st.status)
        assertTrue(st.typesOutOfDomain)
        assertEquals(HnsBattlerRuntimeStateIds.TYPE_ID_MAX + 1, st.types[1].raw)
        assertNull(st.types[1].name)
        // In-domain slots are still observed normally.
        assertEquals("Grass", st.types[0].name)
    }

    // ------------------------------------------------------------------
    // Current held-item identity resolution (naming only)
    // ------------------------------------------------------------------

    @Test
    fun `observed item id resolves through the pinned catalogue`() {
        // 426 = ITEM_CHARCOAL, 442 = ITEM_CHOICE_BAND (pinned from the upstream enum Item).
        assertEquals(
            "CHARCOAL",
            HnsBattlerRuntimeState.fromNativeArray(observedTuple(item = 426)).resolveItemIdentity()?.sourceName
        )
        assertEquals(
            "CHOICE BAND",
            HnsBattlerRuntimeState.fromNativeArray(observedTuple(item = 442)).resolveItemIdentity()?.sourceName
        )
    }

    @Test
    fun `item none is an identity, not an absence of observation`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(observedTuple(item = 0))
        assertEquals(0, st.itemId)
        assertFalse(st.itemOutOfDomain)
        assertEquals("ITEM_NONE", st.resolveItemIdentity()?.canonicalSymbol)
    }

    @Test
    fun `switch-in phase tuple is decoded and older tuples fail closed`() {
        val settled = IntArray(76).also { tuple ->
            observedTuple().copyInto(tuple)
            tuple[74] = 1
            tuple[75] = 1
        }
        val decoded = HnsBattlerRuntimeState.fromNativeArray(settled)
        assertTrue(decoded.switchInPhaseObserved)
        assertTrue(decoded.switchInEventsSettled)

        val pending = settled.copyOf().also { it[75] = 0 }
        val pendingDecoded = HnsBattlerRuntimeState.fromNativeArray(pending)
        assertTrue(pendingDecoded.switchInPhaseObserved)
        assertFalse(pendingDecoded.switchInEventsSettled)

        val prePhaseTuple = HnsBattlerRuntimeState.fromNativeArray(settled.copyOf(74))
        assertFalse(prePhaseTuple.switchInPhaseObserved)
        assertFalse(prePhaseTuple.switchInEventsSettled)
    }

    @Test
    fun `out-of-domain item is never named and never substituted`() {
        val st = HnsBattlerRuntimeState.fromNativeArray(
            observedTuple(item = HnsBattlerRuntimeStateIds.ITEM_ID_MAX + 1, itemInvalid = 1)
        )
        assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID, st.status)
        assertEquals(HnsBattlerRuntimeStateIds.ITEM_ID_MAX + 1, st.itemId)
        assertNull(st.resolveItemIdentity())
    }

    @Test
    fun `unavailable state resolves no item identity`() {
        assertNull(HnsBattlerRuntimeState.fromNativeArray(null).resolveItemIdentity())
    }
    @Test fun `Rollout packet preserves raw domain false and zero without neutralizing old tuples`() {
        val raw = c4eObservedTuple().copyOf(174)
        raw[100] = HnsGroupDLayout.SPECIES_COUNT
        raw[101] = HnsGroupDLayout.METRONOME_ITEM_COUNTER_WIDTH
        raw[102] = HnsGroupDLayout.TRANSFORMED_MON_SPECIES_WIDTH
        raw[173] = HnsGroupDLayout.RECHARGE_TIMER_WIDTH
        raw[165] = 1; raw[166] = 1; raw[171] = HnsGroupDLayout.ROLLOUT_TIMER_WIDTH
        for(timer in listOf(0,1,4,5,255)) {
            raw[167] = timer
            val state = HnsBattlerRuntimeState.fromNativeArray(raw)
            assertEquals(timer,state.rolloutTimer)
            assertEquals(false,state.defenseCurl)
        }
        for (recharge in 0..HnsGroupDLayout.RECHARGE_TIMER_MAX) {
            raw[172] = recharge
            assertEquals(recharge, HnsBattlerRuntimeState.fromNativeArray(raw).rechargeTimer)
        }
        raw[172] = 0
        raw[168] = 1; raw[169] = 1; raw[170] = 301
        val positive = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertEquals(true,positive.defenseCurl); assertEquals(true,positive.multipleTurns); assertEquals(301,positive.lockedMove)
        assertNull(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(165)).rolloutTimer)
        assertNull(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(171)).defenseCurl)
        assertNull(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(173)).rechargeTimer)
        for((index,value) in listOf(165 to 2,166 to 0,166 to 2,167 to -1,167 to 256,168 to 2,169 to -1,170 to 65536,171 to 7,172 to 4,173 to 1)) {
            val changed = raw.copyOf(); changed[index] = value
            val state = HnsBattlerRuntimeState.fromNativeArray(changed)
            assertNull(state.rolloutTimer); assertNull(state.defenseCurl); assertNull(state.multipleTurns); assertNull(state.lockedMove)
        }
    }
    @Test fun `Heal Block additive tuple observes false true and rejects old malformed payloads`() {
        val raw = c4eObservedTuple().copyOf(165)
        raw[100] = HnsGroupDLayout.SPECIES_COUNT
        raw[101] = HnsGroupDLayout.METRONOME_ITEM_COUNTER_WIDTH
        raw[102] = HnsGroupDLayout.TRANSFORMED_MON_SPECIES_WIDTH
        raw[162] = 1
        raw[163] = 1
        val clear = HnsBattlerRuntimeState.fromNativeArray(raw)
        assertTrue(clear.healBlockObserved)
        assertFalse(clear.volatileHealBlock)
        raw[164] = 1
        assertTrue(HnsBattlerRuntimeState.fromNativeArray(raw).volatileHealBlock)
        for (length in listOf(103, 162, 163, 164)) {
            assertFalse(HnsBattlerRuntimeState.fromNativeArray(raw.copyOf(length)).healBlockObserved)
        }
        for ((index, value) in listOf(162 to 2, 163 to 0, 163 to 2, 164 to 2, 47 to 0)) {
            val bad = raw.copyOf().also { it[index] = value }
            assertFalse(HnsBattlerRuntimeState.fromNativeArray(bad).healBlockObserved)
        }
    }

    @Test fun `semi state preserves exact source domain and never clamps seven to Commander`() {
        for (semi in 0..7) {
            val decoded = HnsBattlerRuntimeState.fromNativeArray(c4eObservedTuple(semiInvulnerable=semi))
            assertEquals(semi, decoded.volatileSemiInvulnerable)
            if(semi==7) assertEquals(HnsBattlerRuntimeStatus.OBSERVED_INVALID,decoded.status)
            else assertEquals(HnsBattlerRuntimeStatus.OBSERVED,decoded.status)
        }
    }

}
