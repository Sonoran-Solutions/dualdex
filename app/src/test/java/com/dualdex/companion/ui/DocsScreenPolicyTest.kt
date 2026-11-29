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
    fun normalizeDocsUrl_andUpgrade_preservePercentEncodingAndNormalizeDefaultPorts() {
        assertEquals(
            "https://example.com/guide%20v1/a%2Fb?query=one%20two#sec%201",
            DocsWebViewPolicy.normalizeDocsUrl("http://example.com:80/guide%20v1/a%2Fb?query=one%20two#sec%201")
        )
        assertEquals(
            "https://example.com/guide%20v1",
            DocsWebViewPolicy.normalizeDocsUrl("https://example.com:443/guide%20v1")
        )
        assertEquals(
            "https://example.com:8443/guide%20v1",
            DocsWebViewPolicy.normalizeDocsUrl("http://example.com:8443/guide%20v1")
        )

        val activeDocs = "https://example.com/docs"
        val upgradedSameHost = DocsWebViewPolicy.decideNavigation(
            targetUrl = "http://example.com:80/guide%20v1?x=a%20b#top",
            activeDocsUrl = activeDocs,
            isForMainFrame = true
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.UpgradeToHttpsInWebView(
                "https://example.com/guide%20v1?x=a%20b#top"
            ),
            upgradedSameHost
        )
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
    fun decideNavigation_restrictsExternalBrowserLaunchToMainFrameOnly() {
        val activeDocs = "https://dex.radicalred.net"

        val externalMain = DocsWebViewPolicy.decideNavigation(
            targetUrl = "https://github.com/example/repo",
            activeDocsUrl = activeDocs,
            isForMainFrame = true
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.OpenInExternalBrowser("https://github.com/example/repo"),
            externalMain
        )

        val externalHttpMain = DocsWebViewPolicy.decideNavigation(
            targetUrl = "http://example.org:80/guide%20v2",
            activeDocsUrl = activeDocs,
            isForMainFrame = true
        )
        assertEquals(
            DocsWebViewPolicy.NavDecision.OpenInExternalBrowser("https://example.org/guide%20v2"),
            externalHttpMain
        )

        // Subframes must NEVER trigger external browser launches or non-HTTPS loads.
        val externalSubframe = DocsWebViewPolicy.decideNavigation(
            targetUrl = "https://github.com/example/repo",
            activeDocsUrl = activeDocs,
            isForMainFrame = false
        )
        assertTrue(externalSubframe is DocsWebViewPolicy.NavDecision.Block)

        val httpSubframe = DocsWebViewPolicy.decideNavigation(
            targetUrl = "http://dex.radicalred.net/frame",
            activeDocsUrl = activeDocs,
            isForMainFrame = false
        )
        assertTrue(httpSubframe is DocsWebViewPolicy.NavDecision.Block)

        val sameHostHttpsSubframe = DocsWebViewPolicy.decideNavigation(
            targetUrl = "https://dex.radicalred.net/embed",
            activeDocsUrl = activeDocs,
            isForMainFrame = false
        )
        assertTrue(sameHostHttpsSubframe is DocsWebViewPolicy.NavDecision.AllowInWebView)
    }

    @Test
    fun decideRequest_blocksCrossHostPostsNonHttpsAndDangerousSchemes() {
        val activeDocs = "https://dex.radicalred.net/docs"

        assertEquals(
            DocsWebViewPolicy.RequestDecision.Allow,
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://dex.radicalred.net/assets/app.css",
                method = "GET",
                isForMainFrame = false,
                activeDocsUrl = activeDocs
            )
        )
        assertTrue(
            DocsWebViewPolicy.shouldAllowRequest(
                requestUrl = "https://dex.radicalred.net/assets/app.css",
                method = "HEAD",
                isForMainFrame = false,
                activeDocsUrl = activeDocs
            )
        )

        // All non-GET/HEAD methods (including same-origin POST) must be blocked in read-only docs viewer.
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://dex.radicalred.net/submit",
                method = "POST",
                isForMainFrame = true,
                activeDocsUrl = activeDocs
            ) is DocsWebViewPolicy.RequestDecision.Block
        )
        assertFalse(
            DocsWebViewPolicy.shouldAllowRequest(
                requestUrl = "https://dex.radicalred.net/submit",
                method = "POST",
                isForMainFrame = false,
                activeDocsUrl = activeDocs
            )
        )
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://evil.example/collect",
                method = "POST",
                isForMainFrame = true,
                activeDocsUrl = activeDocs
            ) is DocsWebViewPolicy.RequestDecision.Block
        )
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://evil.example/collect",
                method = "POST",
                isForMainFrame = false,
                activeDocsUrl = activeDocs
            ) is DocsWebViewPolicy.RequestDecision.Block
        )
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://evil.example/page",
                method = "GET",
                isForMainFrame = true,
                activeDocsUrl = activeDocs
            ) is DocsWebViewPolicy.RequestDecision.Block
        )
        // Cross-origin subresource requests must fail closed even when Sec-Fetch-Dest is absent or benign.
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://evil.example/beacon.png",
                method = "GET",
                isForMainFrame = false,
                activeDocsUrl = activeDocs,
                requestHeaders = emptyMap()
            ) is DocsWebViewPolicy.RequestDecision.Block
        )
        assertFalse(
            DocsWebViewPolicy.shouldAllowRequest(
                requestUrl = "https://evil.example/script.js",
                method = "GET",
                isForMainFrame = false,
                activeDocsUrl = activeDocs,
                requestHeaders = mapOf("Sec-Fetch-Dest" to "script")
            )
        )
        assertTrue(
            DocsWebViewPolicy.decideRequest(
                requestUrl = "https://evil.example/frame.html",
                method = "GET",
                isForMainFrame = false,
                activeDocsUrl = activeDocs,
                requestHeaders = mapOf("Sec-Fetch-Dest" to "iframe")
            ) is DocsWebViewPolicy.RequestDecision.Block
        )

        val disallowedRequests = listOf(
            "http://dex.radicalred.net/style.css",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "content://com.android.externalstorage.documents/doc/1",
            "data:text/html,<script>alert(1)</script>"
        )
        for (url in disallowedRequests) {
            val res = DocsWebViewPolicy.decideRequest(url, "GET", isForMainFrame = false, activeDocsUrl = activeDocs)
            assertTrue("Expected Block for $url", res is DocsWebViewPolicy.RequestDecision.Block)
        }
    }

    @Test
    fun validateRedirectHop_allowsOnlyBoundedSameOriginHttpsRedirects() {
        val activeDocs = "https://dex.radicalred.net/docs/"

        val sameOriginAbs = DocsWebViewPolicy.validateRedirectHop(
            currentUrl = "https://dex.radicalred.net/docs/start",
            locationHeader = "https://dex.radicalred.net/docs/faq?section=1",
            activeDocsUrl = activeDocs,
            hopCount = 0
        )
        assertEquals(
            DocsWebViewPolicy.RedirectDecision.Follow("https://dex.radicalred.net/docs/faq?section=1"),
            sameOriginAbs
        )

        val sameOriginRelative = DocsWebViewPolicy.validateRedirectHop(
            currentUrl = "https://dex.radicalred.net/docs/start",
            locationHeader = "../guide/intro",
            activeDocsUrl = activeDocs,
            hopCount = 1
        )
        assertEquals(
            DocsWebViewPolicy.RedirectDecision.Follow("https://dex.radicalred.net/guide/intro"),
            sameOriginRelative
        )

        val disallowedRedirects = listOf(
            "https://evil.example/phish",
            "//evil.example/protocol-relative",
            "http://dex.radicalred.net/docs/downgrade",
            "javascript:alert(1)",
            "file:///etc/passwd",
            "content://com.android.providers/doc/1",
            "data:text/html,<h1>x</h1>",
            "https://user:pass@dex.radicalred.net/docs",
            ""
        )
        for (loc in disallowedRedirects) {
            val res = DocsWebViewPolicy.validateRedirectHop(
                currentUrl = "https://dex.radicalred.net/docs/start",
                locationHeader = loc,
                activeDocsUrl = activeDocs,
                hopCount = 0
            )
            assertTrue("Expected Block for redirect '$loc', got $res", res is DocsWebViewPolicy.RedirectDecision.Block)
        }

        val maxHopsExceeded = DocsWebViewPolicy.validateRedirectHop(
            currentUrl = "https://dex.radicalred.net/docs/start",
            locationHeader = "https://dex.radicalred.net/docs/next",
            activeDocsUrl = activeDocs,
            hopCount = DocsWebViewPolicy.MAX_REDIRECT_HOPS
        )
        assertTrue(maxHopsExceeded is DocsWebViewPolicy.RedirectDecision.Block)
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
    fun offlineGuide_scopesGhostGreyVariantsStrictlyToCanonicalProfileId() {
        val ghostGrey = RomHackProfile(
            id = "ghost_grey",
            name = "Pokemon Ghost Grey",
            baseGame = "FireRed",
            gameId = 6,
            developer = "Community",
            engine = "CFRU"
        )
        val ghostDoc = OfflineGuideContent.build(ghostGrey, hasActiveRom = true, exactRuntimeVerified = false)
        assertTrue(OfflineGuideContent.isGhostGreyProfile(ghostGrey))
        assertTrue(ghostDoc.body.contains("Lichtoise"))
        assertTrue(ghostDoc.body.contains("Spectrasaur"))
        assertTrue(ghostDoc.body.contains("Phantomander"))

        // Display-name substring alone must NEVER trigger Ghost Grey content.
        val spoofedByName = RomHackProfile(
            id = "custom_hack",
            name = "Pokemon Ghost Grey Tribute",
            baseGame = "FireRed",
            gameId = 99
        )
        assertFalse(OfflineGuideContent.isGhostGreyProfile(spoofedByName))
        val spoofedDoc = OfflineGuideContent.build(spoofedByName, hasActiveRom = true, exactRuntimeVerified = false)
        assertFalse(spoofedDoc.body.contains("Lichtoise"))
        assertFalse(spoofedDoc.body.contains("Spectrasaur"))
        assertFalse(spoofedDoc.body.contains("Phantomander"))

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
    fun offlineGuide_unverifiedRuntimeNeverClaimsLiveMemoryOrBattleFeaturesEnabled() {
        val profiles = listOf(
            RomHackProfile.DEFAULT_FIRERED,
            RomHackProfile(id = "heart_and_soul", name = "Pokemon Heart & Soul 2.0.5", baseGame = "Emerald", gameId = 4, engine = "pokeemerald-expansion", isVerified = true, memoryLayoutVerified = true),
            RomHackProfile(id = "unbound", name = "Pokemon Unbound", baseGame = "FireRed", gameId = 5, engine = "CFRU", isVerified = true, memoryLayoutVerified = true),
            RomHackProfile(id = "rowe", name = "Pokemon R.O.W.E. v2.1.9.1", baseGame = "Emerald", gameId = 10, engine = "pokeemerald-expansion", isVerified = true, memoryLayoutVerified = true)
        )

        for (profile in profiles) {
            val unverifiedDoc = OfflineGuideContent.build(
                profile = profile,
                hasActiveRom = true,
                exactRuntimeVerified = false
            )
            assertTrue("${profile.id} should report unverified status", unverifiedDoc.body.contains("unverified", ignoreCase = true))
            assertTrue("${profile.id} should state features stay disabled", unverifiedDoc.body.contains("disabled", ignoreCase = true))
            assertFalse("${profile.id} must not claim live features are supported", unverifiedDoc.body.contains("are supported"))
            assertFalse("${profile.id} must not claim live features are active", unverifiedDoc.body.contains("are active"))
            assertFalse("${profile.id} must not claim live features are enabled", unverifiedDoc.body.contains("are enabled"))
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
