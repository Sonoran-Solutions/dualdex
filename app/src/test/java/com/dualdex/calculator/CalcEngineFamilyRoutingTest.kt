package com.dualdex.calculator

import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Verifies engine-family calculator routing in [CalcCapabilityPolicy] for verified exact-SHA-256
 * Wave 2 profiles without requiring per-hack hardcoded branches:
 * - `Vanilla` / `pokeemerald` (`!hasPhysSpecSplit`) -> [CalcRuleset.VANILLA_GEN3] (`ESTIMATED`)
 * - `CFRU` (`hasPhysSpecSplit`)                     -> [CalcRuleset.CFRU_TIER_B] (`ESTIMATED`)
 * - `pokeemerald-expansion` (`hasPhysSpecSplit`)    -> [CalcRuleset.EXPANSION_TIER_B] (`ESTIMATED`)
 */
class CalcEngineFamilyRoutingTest {

    private fun exactTrust(profile: RomHackProfile): RuntimeRomTrust {
        val hash = profile.sha256Hashes.first()
        return RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)
    }

    @Test
    fun `verified non-retail Vanilla and pokeemerald profiles route cleanly to VANILLA_GEN3 as ESTIMATED`() {
        val gen3Req = DamageCalculationRequest(
            gen = 3,
            attacker = CalcPokemonInput("Machamp"),
            defender = CalcPokemonInput("Snorlax"),
            move = CalcMoveInput("Rock Slide")
        )
        val modernReq = DamageCalculationRequest(
            attacker = CalcPokemonInput("Sylveon"),
            defender = CalcPokemonInput("Dragonite"),
            move = CalcMoveInput("Moonblast")
        )
        val profiles = listOf(
            RomHackProfile(
                id = "emerald_legacy",
                name = "Pokemon Emerald Legacy",
                baseGame = "Emerald",
                gameId = 11,
                engine = "pokeemerald",
                hasPhysSpecSplit = false,
                steelResistsGhostDark = true,
                sha256Hashes = listOf("c".repeat(64)),
                isVerified = true,
                memoryLayoutVerified = true,
                gameDataPackId = "modern"
            ),
            RomHackProfile(
                id = "emerald_kaizo",
                name = "Pokemon Emerald Kaizo",
                baseGame = "Emerald",
                gameId = 12,
                engine = "Vanilla",
                hasPhysSpecSplit = false,
                steelResistsGhostDark = true,
                sha256Hashes = listOf("d".repeat(64)),
                isVerified = true,
                memoryLayoutVerified = true,
                gameDataPackId = "modern"
            )
        )

        for (profile in profiles) {
            val cap = CalcCapabilityPolicy.capabilityFor(profile)
            assertNotNull("${profile.id} must resolve via engine-family routing", cap)
            assertEquals(CalcRuleset.VANILLA_GEN3, cap!!.ruleset)
            assertEquals(3, cap.mechanicsGeneration)
            assertEquals(CalcSupport.ESTIMATED, cap.ceiling)
            assertEquals(listOf(CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED), cap.alwaysLimitations)

            val outcome = CalcRequestBoundary.build(profile, exactTrust(profile), gen3Req)
            assertTrue("Expected Ready for ${profile.id}, got $outcome", outcome is CalcRequestOutcome.Ready)
            val ready = outcome as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.VANILLA_GEN3, ready.verdict.ruleset)
            assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
            assertFalse(ready.verdict.isVerified)
            assertEquals(listOf(CalcLimitation.VANILLA_GEN3_HACK_ESTIMATED), ready.verdict.limitations)
            assertTrue(ready.verdict.supportDetail.isNotBlank())
            assertNull(ready.request.typeSystem)
            assertNull(ready.request.expansionTierBOperands)
            assertNull(ready.request.unboundOperands)

            // Non-Gen-3 species/moves fail closed even when profile.gameDataPackId == "modern".
            val modernOutcome = CalcRequestBoundary.build(profile, exactTrust(profile), modernReq)
            assertTrue("Non-Gen-3 species must fail closed for ${profile.id}", modernOutcome is CalcRequestOutcome.Refused)
            val refused = modernOutcome as CalcRequestOutcome.Refused
            assertTrue(CalcLimitation.SPECIES_NOT_IN_PINNED_DATA in refused.verdict.blockingLimitations)
            assertTrue(CalcLimitation.MOVE_NOT_IN_PINNED_DATA in refused.verdict.blockingLimitations)

            // Split-mechanics or unverified variants fail closed.
            assertNull(CalcCapabilityPolicy.capabilityFor(profile.copy(hasPhysSpecSplit = true)))
            assertNull(CalcCapabilityPolicy.capabilityFor(profile.copy(isVerified = false)))
            assertNull(CalcCapabilityPolicy.capabilityFor(profile.copy(memoryLayoutVerified = false)))
            assertNull(CalcCapabilityPolicy.capabilityFor(profile.copy(sha256Hashes = emptyList())))
        }
    }

    @Test
    fun `verified CFRU and pokeemerald-expansion Wave 2 profiles route by engine family without per-hack branches`() {
        val cfruProfile = RomHackProfile(
            id = "gs_chronicles",
            name = "Pokemon GS Chronicles",
            baseGame = "FireRed",
            gameId = 16,
            engine = "CFRU",
            hasPhysSpecSplit = true,
            steelResistsGhostDark = false,
            cfruOffsets = true,
            sha256Hashes = listOf("e".repeat(64)),
            isVerified = true,
            memoryLayoutVerified = true,
            gameDataPackId = "modern"
        )
        val expansionProfile = RomHackProfile(
            id = "emerald_seaglass",
            name = "Pokemon Emerald Seaglass",
            baseGame = "Emerald",
            gameId = 14,
            engine = "pokeemerald-expansion",
            hasPhysSpecSplit = true,
            steelResistsGhostDark = false,
            sha256Hashes = listOf("f".repeat(64)),
            isVerified = true,
            memoryLayoutVerified = true,
            gameDataPackId = "emerald_seaglass_v3"
        )

        val cfruCap = CalcCapabilityPolicy.capabilityFor(cfruProfile)
        assertNotNull(cfruCap)
        assertEquals(CalcRuleset.CFRU_TIER_B, cfruCap!!.ruleset)
        assertEquals(CalcSupport.ESTIMATED, cfruCap.ceiling)
        assertEquals("modern_tier_b", cfruCap.contentSource)

        val expCap = CalcCapabilityPolicy.capabilityFor(expansionProfile)
        assertNotNull(expCap)
        assertEquals(CalcRuleset.EXPANSION_TIER_B, expCap!!.ruleset)
        assertEquals(CalcSupport.ESTIMATED, expCap.ceiling)
        assertEquals("emerald_seaglass_v3", expCap.contentSource)
    }
}
