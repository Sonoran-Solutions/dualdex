package com.dualdex.companion.ui

import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocsScreenPolicyTest {

    @Test
    fun normalizeDocsUrl_upgradesHttpToHttpsAndRejectsUnsafeSchemes() {
        assertEquals(
            "https://dex.radicalred.net/pokemon/pikachu?gen=9#stats",
            DocsWebViewPolicy.normalizeDocsUrl("http://dex.radicalred.net/pokemon/pikachu?gen=9#stats")
        )
        assertEquals(
            "https://pokemonhns-development.github.io/pokehns-expansion-documentation/",
            DocsWebViewPolicy.normalizeDocsUrl("https://pokemonhns-development.github.io/pokehns-expansion-documentation/")
        )

        assertNull(DocsWebViewPolicy.normalizeDocsUrl(null))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("   "))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("javascript:alert(1)"))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("file:///etc/passwd"))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("content://com.android.providers/doc/1"))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("data:text/html,<script>alert(1)</script>"))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("intent://scan/#Intent;end"))
        assertNull(DocsWebViewPolicy.normalizeDocsUrl("https://user:pass@dex.radicalred.net"))
    }

    @Test
    fun decideNavigation_allowsSameHostHttpsAndUpgradesSameHostHttp() {
        val activeDocs = "https://pokemonhns-development.github.io/pokehns-expansion-documentation/"

        val sameHostHttps = DocsWebViewPolicy.decideNavigation(
            targetUrl = "https://pokemonhns-development.github.io/pokehns-expansion-documentation/faq",
            activeDocsUrl = activeDocs
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.AllowInWebView(
                "https://pokemonhns-development.github.io/pokehns-expansion-documentation/faq"
            ),
            sameHostHttps
        )

        val sameHostHttp = DocsWebViewPolicy.decideNavigation(
            targetUrl = "http://pokemonhns-development.github.io/pokehns-expansion-documentation/faq",
            activeDocsUrl = activeDocs
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.UpgradeToHttpsInWebView(
                "https://pokemonhns-development.github.io/pokehns-expansion-documentation/faq"
            ),
            sameHostHttp
        )
    }

    @Test
    fun decideNavigation_routesExternalHostsToSystemBrowserWithHttpsPreference() {
        val activeDocs = "https://dex.radicalred.net"

        val externalHttps = DocsWebViewPolicy.decideNavigation(
            targetUrl = "https://github.com/example/repo",
            activeDocsUrl = activeDocs
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.OpenInExternalBrowser("https://github.com/example/repo"),
            externalHttps
        )

        val externalHttp = DocsWebViewPolicy.decideNavigation(
            targetUrl = "http://example.org/guide",
            activeDocsUrl = activeDocs
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.OpenInExternalBrowser("https://example.org/guide"),
            externalHttp
        )
    }

    @Test
    fun decideNavigation_blocksDangerousSchemes() {
        val activeDocs = "https://dex.radicalred.net"
        val dangerous = listOf(
            "",
            "   ",
            "javascript:alert(document.cookie)",
            "JAVASCRIPT:void(0)",
            "file:///sdcard/secret.html",
            "content://com.android.externalstorage.documents/document/1",
            "data:text/html,<h1>hi</h1>",
            "intent://example.com#Intent;scheme=https;end"
        )
        for (url in dangerous) {
            val decision = DocsWebViewPolicy.decideNavigation(url, activeDocs)
            assertTrue("Expected Block for $url, got $decision", decision is DocsWebViewPolicy.NavDecision.Block)
        }
    }

    @Test
    fun offlineGuide_scopesGhostGreyVariantsStrictlyToGhostGreyProfile() {
        val ghostGrey = RomHackProfile(
            id = "ghost_grey",
            name = "Pokemon Ghost Grey",
            baseGame = "FireRed",
            gameId = 6,
            developer = "Community",
            engine = "CFRU"
        )
        val ghostDoc = OfflineGuideContent.build(ghostGrey, hasActiveRom = true)
        assertTrue(ghostDoc.body.contains("Lichtoise"))
        assertTrue(ghostDoc.body.contains("Spectrasaur"))
        assertTrue(ghostDoc.body.contains("Phantomander"))

        val unrelatedProfiles = listOf(
            RomHackProfile.UNSUPPORTED to false,
            RomHackProfile.UNSUPPORTED to true,
            RomHackProfile.DEFAULT_FIRERED to true,
            RomHackProfile(id = "vanilla_emerald", name = "Pokemon Emerald", baseGame = "Emerald", gameId = 1, isVerified = true, memoryLayoutVerified = true) to true,
            RomHackProfile(id = "heart_and_soul", name = "Pokemon Heart & Soul 2.0.5", baseGame = "Emerald", gameId = 4, engine = "pokeemerald-expansion", isVerified = true, memoryLayoutVerified = true) to true,
            RomHackProfile(id = "unbound", name = "Pokemon Unbound", baseGame = "FireRed", gameId = 5, engine = "CFRU", isVerified = true, memoryLayoutVerified = true) to true
        )

        for ((profile, hasRom) in unrelatedProfiles) {
            val doc = OfflineGuideContent.build(profile, hasActiveRom = hasRom)
            assertFalse("${profile.id} leaked Ghost Grey", doc.body.contains("Ghost Grey", ignoreCase = true))
            assertFalse("${profile.id} leaked Lichtoise", doc.body.contains("Lichtoise"))
            assertFalse("${profile.id} leaked Spectrasaur", doc.body.contains("Spectrasaur"))
            assertFalse("${profile.id} leaked Phantomander", doc.body.contains("Phantomander"))
            assertFalse("${profile.id} leaked Assistant dev note", doc.body.contains("Assistant: removed"))
        }
    }

    @Test
    fun offlineGuide_noRomStateShowsGenericCompanionGuidance() {
        val noRomDoc = OfflineGuideContent.build(RomHackProfile.UNSUPPORTED, hasActiveRom = false)
        assertEquals("DualDex Offline Reference", noRomDoc.title)
        assertTrue(noRomDoc.body.contains("Battery Saves (.sav)"))
        assertTrue(noRomDoc.body.contains("Backup All Saves"))
        assertFalse(noRomDoc.body.contains("Effort Values (EVs)"))
    }
}
