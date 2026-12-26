package com.dualdex.community

import com.dualdex.community.CommunityManifestFixtures.builtIns
import com.dualdex.community.CommunityManifestFixtures.manifest
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibilityStatus
import com.dualdex.romhack.RomHackDetector
import com.dualdex.romhack.RuntimeRomTrust
import com.dualdex.system.SystemId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class CommunityManifestIntegrationTest {
    private val communityHash = "ab".repeat(32)

    // Deliberately first so list order cannot mask a precedence bug.
    private fun profiles(system: SystemId) = listOf(
        manifest(
            listOf("console", system.id),
            listOf("detection", mapOf("sha256" to listOf(communityHash), "headerKeywords" to listOf("Starlight Saga")))
        ).toProfile()
    ) + builtIns

    @Test
    fun bundledGameBoyAndDsProfilesWinEvenWhenTheManifestKeywordMatches() {
        for ((system, count) in mapOf(SystemId.GB to 3, SystemId.GBC to 6, SystemId.NDS to 13)) {
            val catalog = profiles(system)
            val bundled = builtIns.filter { it.system == system }
            assertEquals(system.id, count, bundled.size)
            for (profile in bundled) {
                val header = ByteArray(192)
                if (system == SystemId.NDS) {
                    profile.gameCodes.first().toByteArray(Charsets.US_ASCII).copyInto(header, 0x0C)
                }
                val hash = profile.sha256Hashes.firstOrNull()
                val title = if (hash != null) "Renamed" else profile.headerTitles.firstOrNull() ?: profile.name
                val match = RomHackDetector.detectCompatibilityFromBytes(
                    header, hash ?: "12".repeat(32), catalog, "$title Starlight Saga.${system.id}"
                )
                assertEquals(profile.id, match.detectedProfile?.id)
                assertEquals(profile.id, RomCompatibilityStatus.RECOGNIZED_UNVERIFIED, match.status)
            }
        }
    }

    @Test
    fun unmatchedRomsUseOnlyManualCommunityDataEvenOnAnExactHash() {
        for (system in SystemId.entries) {
            val catalog = profiles(system)
            for ((name, hash, method) in listOf(
                Triple("Unknown", communityHash, ProfileMatchMethod.EXACT_SHA256),
                Triple("Starlight Saga", "12".repeat(32), ProfileMatchMethod.FILENAME_KEYWORD)
            )) {
                val match = RomHackDetector.detectCompatibilityFromBytes(
                    ByteArray(192), hash, catalog, "$name.${system.id}"
                )
                assertEquals(system.id, "community:starlight-saga", match.profile.id)
                assertEquals(system, match.profile.system)
                assertEquals(method, match.matchMethod)
                assertEquals(RomCompatibilityStatus.COMMUNITY_UNVERIFIED, match.status)
                assertFalse(match.mayReadLiveMemory)
                val trust = RuntimeRomTrust.from(match, hash)
                assertEquals(RomCompatibilityStatus.COMMUNITY_UNVERIFIED, trust.status)
                assertFalse(trust.exactRuntimeVerified)
                assertFalse(trust.mayReadLiveMemory)
                assertFalse(trust.mayReadBattleState)
            }
        }
    }
}
