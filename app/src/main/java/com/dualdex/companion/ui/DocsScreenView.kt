package com.dualdex.companion.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.net.http.SslError
import android.view.Gravity
import android.view.View
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.companion.CompanionViewModel
import com.dualdex.romhack.RomHackProfile
import java.net.URI
import java.util.Locale

/**
 * Pure JVM WebView URL normalization and navigation policy for [DocsScreenView].
 *
 * Enforces HTTPS preference, blocks dangerous schemes (`javascript:`, `file:`, `content:`, `data:`),
 * and routes links outside the active documentation host to the external system browser.
 */
object DocsWebViewPolicy {

    sealed class NavDecision {
        data class AllowInWebView(val url: String) : NavDecision()
        data class UpgradeToHttpsInWebView(val httpsUrl: String) : NavDecision()
        data class OpenInExternalBrowser(val url: String) : NavDecision()
        data class Block(val reason: String) : NavDecision()
    }

    private val ALLOWED_WEB_SCHEMES = setOf("https", "http")

    /**
     * Validates a documentation URL and normalizes `http://` to `https://`.
     * Returns `null` for blank, malformed, hostless, or non-HTTP(S) URLs.
     */
    fun normalizeDocsUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = parseValidWebUri(trimmed) ?: return null
        return if (uri.scheme.equals("http", ignoreCase = true)) {
            upgradeUriToHttps(uri)
        } else {
            uri.toString()
        }
    }

    fun decideNavigation(targetUrl: String?, activeDocsUrl: String?): NavDecision {
        val trimmed = targetUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return NavDecision.Block("Blocked empty URL")
        }
        val targetUri = parseValidWebUri(trimmed)
            ?: return NavDecision.Block("Blocked unsafe or malformed URL")

        val normalizedActive = normalizeDocsUrl(activeDocsUrl)
        val activeUri = normalizedActive?.let { parseValidWebUri(it) }
        val targetHost = targetUri.host.lowercase(Locale.ROOT)
        val activeHost = activeUri?.host?.lowercase(Locale.ROOT)

        if (activeHost != null && targetHost == activeHost && portsCompatible(targetUri, activeUri)) {
            return if (targetUri.scheme.equals("http", ignoreCase = true)) {
                val upgraded = upgradeUriToHttps(targetUri)
                    ?: return NavDecision.Block("Could not upgrade documentation link to HTTPS")
                NavDecision.UpgradeToHttpsInWebView(upgraded)
            } else {
                NavDecision.AllowInWebView(targetUri.toString())
            }
        }

        val externalPreferred = if (targetUri.scheme.equals("http", ignoreCase = true)) {
            upgradeUriToHttps(targetUri) ?: targetUri.toString()
        } else {
            targetUri.toString()
        }
        return NavDecision.OpenInExternalBrowser(externalPreferred)
    }

    private fun parseValidWebUri(raw: String): URI? {
        val uri = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in ALLOWED_WEB_SCHEMES) return null
        if (uri.userInfo != null) return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return null
        if (uri.port !in -1..65535 || uri.port == 0) return null
        return uri
    }

    private fun portsCompatible(targetUri: URI, activeUri: URI): Boolean {
        val targetPort = effectivePort(targetUri)
        val activePort = effectivePort(activeUri)
        if (targetUri.scheme.equals("http", ignoreCase = true) && targetUri.port == -1 && activePort == 443) {
            return true
        }
        return targetPort == activePort
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    private fun upgradeUriToHttps(uri: URI): String? = runCatching {
        val newPort = if (uri.port == 80) -1 else uri.port
        URI(
            "https",
            null,
            uri.host,
            newPort,
            uri.rawPath,
            uri.rawQuery,
            uri.rawFragment
        ).toString()
    }.getOrNull()
}

/**
 * Pure JVM builder for profile-scoped offline documentation shown when no online `docsUrl`
 * is active. Ensures hack-specific content (e.g. Ghost Grey variants) never leaks into
 * unrelated profiles or the no-ROM state.
 */
object OfflineGuideContent {

    data class GuideDocument(
        val subtitle: String,
        val title: String,
        val body: String
    )

    fun isGhostGreyProfile(profile: RomHackProfile): Boolean =
        profile.id.equals("ghost_grey", ignoreCase = true) ||
            profile.name.contains("Ghost Grey", ignoreCase = true)

    fun build(
        profile: RomHackProfile,
        hasActiveRom: Boolean = !RomHackProfile.isUnsupportedPlaceholder(profile)
    ): GuideDocument {
        if (!hasActiveRom || RomHackProfile.isUnsupportedPlaceholder(profile)) {
            val subtitle = if (!hasActiveRom) "DualDex Reference · Offline" else "Active ROM · Offline Guide"
            val title = if (!hasActiveRom) "DualDex Offline Reference" else "Active ROM — Offline Reference"
            val body = buildString {
                appendLine("Quick Companion Overview:")
                appendLine("• Open a Game Boy Advance ROM (.gba) from the Library tab to begin playing.")
                appendLine("• Verified ROMs enable live Party, Map, and Battle companion tools automatically.")
                appendLine("• Unrecognized or unverified ROMs remain playable as standard GBA games with live memory reading disabled.")
                appendLine()
                appendLine("Saves & Backups:")
                appendLine("• Battery Saves (.sav): Portable in-game saves compatible across emulator updates.")
                appendLine("• Save Slots (1–10) & Quick Save: Full emulator snapshots; save states may not stay compatible across core updates.")
                append("• Use Saves -> Export / Backup All Saves to archive all saves and states into a ZIP with checksums.")
            }
            return GuideDocument(subtitle = subtitle, title = title, body = body)
        }

        val profileTitle = profile.name.ifBlank { "Active ROM" }
        val baseGameText = profile.baseGame.ifBlank { "GBA" }
        val devText = profile.developer.ifBlank { "Community" }
        val engineText = profile.engine.ifBlank { "Standard" }

        val sb = StringBuilder()
        sb.appendLine("• Base Game: $baseGameText")
        sb.appendLine("• Engine: $engineText")
        sb.appendLine("• Developer: $devText")
        sb.appendLine()
        sb.appendLine("Key Mechanics:")
        sb.appendLine("• Effort Values (EVs): ${if (profile.hasEvs) "Enabled" else "REMOVED (Flat stat system)"}")
        sb.appendLine("• Individual Values (IVs): ${if (profile.hasIvs) "Enabled" else "REMOVED (All Pokemon equal IVs)"}")
        sb.appendLine("• Physical / Special Split: ${if (profile.hasPhysSpecSplit) "Enabled (Move-specific categories)" else "Type-based (Vanilla Gen 3)"}")
        sb.appendLine("• Type Chart: ${if (profile.steelResistsGhostDark) "Pre-Gen 6 (Steel resists Ghost and Dark)" else "Modern Gen 6+"}")

        when {
            isGhostGreyProfile(profile) -> {
                sb.appendLine()
                sb.appendLine("Ghost Grey Notes & Notable Regional Variants:")
                sb.appendLine("• Profile Status: Recognized / unverified (emulation and saves work normally).")
                sb.appendLine("• Lichtoise (#500): Water / Ghost (Base: 79/63/100/85/105/78)")
                sb.appendLine("• Spectrasaur (#501): Grass / Ghost (Base: 80/82/83/100/100/80)")
                sb.append("• Phantomander (#502): Fire / Ghost (Base: 78/84/78/109/85/100)")
            }
            profile.id == "vanilla_firered" || profile.id == "vanilla_emerald" -> {
                sb.appendLine()
                sb.appendLine("Companion Notes:")
                sb.append("• Verified vanilla Gen 3 profile: live Party, Map, Pokédex, Bag & Trainer Card, and Gen 3 damage calculator are supported. Live battle-state reads remain disabled on the shipped vanilla profile.")
            }
            profile.id == "heart_and_soul" -> {
                sb.appendLine()
                sb.appendLine("Companion Notes:")
                sb.append("• Verified Heart & Soul 2.0.5 profile: live Party, Battle Console, Map, and bounded ESTIMATED damage calculator are active.")
            }
            profile.id == "unbound" -> {
                sb.appendLine()
                sb.appendLine("Companion Notes:")
                sb.append("• Pokémon Unbound 2.1.1.1 (CFRU): live Party and Map/Location reads plus ESTIMATED Singles calculator are enabled; live battle-state reads remain disabled.")
            }
            profile.id == "rowe" -> {
                sb.appendLine()
                sb.appendLine("Companion Notes:")
                sb.append("• R.O.W.E. experimental profile: live player party reads are enabled; calculator and battle-state requests remain fail-closed until verified.")
            }
        }

        return GuideDocument(
            subtitle = "$profileTitle · Offline Guide",
            title = "$profileTitle — Reference",
            body = sb.toString().trimEnd()
        )
    }
}

/**
 * Redesigned Docs companion screen adhering to the Quiet Handheld Companion design system.
 * Delivers maximum viewing area for web documentation, a compact navigation toolbar (Back,
 * Forward, Reload, Browser), profile-accurate offline fallback notes, hardened HTTPS-first
 * WebView settings, and a safe cached WebView lifecycle that survives tab switches without destruction.
 */
@SuppressLint("SetJavaScriptEnabled")
class DocsScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

    private val webView: WebView = WebView(context).apply {
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.loadWithOverviewMode = true
        settings.useWideViewPort = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        @Suppress("DEPRECATION")
        settings.allowFileAccessFromFileURLs = false
        @Suppress("DEPRECATION")
        settings.allowUniversalAccessFromFileURLs = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.safeBrowsingEnabled = true
        webChromeClient = WebChromeClient()
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.0f)
    }
    private val offlineGuideContainer: ScrollView
    private val statusBannerView: TextView
    private val titleView: TextView
    private val subtitleView: TextView
    private val backBtn: TextView
    private val forwardBtn: TextView
    private val reloadBtn: TextView
    private val browserBtn: TextView
    private var activeNormalizedDocsUrl: String? = null
    private var isReleased = false

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)

        // 1. Top Bar: Screen Title, Subtitle & Navigation Toolbar
        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact)
            )
            setBackgroundColor(DualDexTheme.Color.surface)
        }

        val headerTextLayout = LinearLayout(context).apply {
            orientation = VERTICAL
            titleView = DualDexComponents.screenTitle(context, "Docs").apply {
                textSize = DualDexTheme.Type.sectionTitle
            }
            subtitleView = TextView(context).apply {
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.compact
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            addView(titleView)
            addView(subtitleView)
        }
        topBar.addView(headerTextLayout, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1.0f))

        // Toolbar Buttons
        val toolbar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        backBtn = DualDexComponents.smallButton(context, "Back", DualDexButtonStyle.SECONDARY) {
            if (webView.canGoBack()) webView.goBack()
        }.apply {
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.tight)
            }
            layoutParams = lp
        }
        toolbar.addView(backBtn)

        forwardBtn = DualDexComponents.smallButton(context, "Forward", DualDexButtonStyle.SECONDARY) {
            if (webView.canGoForward()) webView.goForward()
        }.apply {
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.tight)
            }
            layoutParams = lp
        }
        toolbar.addView(forwardBtn)

        reloadBtn = DualDexComponents.smallButton(context, "Reload", DualDexButtonStyle.SECONDARY) {
            hideStatusBanner()
            if (!webView.url.isNullOrBlank()) webView.reload() else refreshUI()
        }.apply {
            val lp = LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget)).apply {
                marginEnd = context.dp(DualDexTheme.Spacing.tight)
            }
            layoutParams = lp
        }
        toolbar.addView(reloadBtn)

        browserBtn = DualDexComponents.smallButton(context, "Browser", DualDexButtonStyle.GHOST) {
            val docsUrl = DocsWebViewPolicy.normalizeDocsUrl(viewModel.activeProfile.value.docsUrl)
            if (docsUrl != null) {
                openInExternalBrowser(docsUrl)
            } else {
                showStatusBanner("Documentation link is unavailable or uses an unsupported scheme.", isError = true)
            }
        }.apply {
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(DualDexTheme.Spacing.touchTarget))
        }
        toolbar.addView(browserBtn)

        topBar.addView(toolbar)
        addView(topBar)

        // Divider
        addView(DualDexComponents.divider(context), LayoutParams(LayoutParams.MATCH_PARENT, context.dp(1)))

        // Inline status banner (#178-safe: never uses raw Dialog/PopupWindow)
        statusBannerView = TextView(context).apply {
            textSize = DualDexTheme.Type.compact
            setTextColor(DualDexTheme.Color.textPrimary)
            setBackgroundColor(DualDexTheme.Color.elevatedSurface)
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.compact)
            )
            visibility = View.GONE
        }
        addView(statusBannerView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

        // 2. Full-height WebView
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val targetUrl = request?.url?.toString()
                return when (val decision = DocsWebViewPolicy.decideNavigation(targetUrl, activeNormalizedDocsUrl)) {
                    is DocsWebViewPolicy.NavDecision.AllowInWebView -> false
                    is DocsWebViewPolicy.NavDecision.UpgradeToHttpsInWebView -> {
                        view?.loadUrl(decision.httpsUrl)
                        true
                    }
                    is DocsWebViewPolicy.NavDecision.OpenInExternalBrowser -> {
                        openInExternalBrowser(decision.url)
                        true
                    }
                    is DocsWebViewPolicy.NavDecision.Block -> {
                        showStatusBanner("Blocked unsafe or unsupported navigation link.", isError = true)
                        true
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                updateNavButtons()
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                super.onReceivedError(view, request, error)
                if (request?.isForMainFrame == true) {
                    showStatusBanner(
                        "Could not load online documentation. Check your connection or tap Browser.",
                        isError = true
                    )
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                handler?.cancel()
                showStatusBanner("Blocked insecure HTTPS certificate for documentation.", isError = true)
            }
        }
        addView(webView)

        // 3. Offline Guide Fallback
        offlineGuideContainer = ScrollView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, 0, 1.0f)
            setPadding(
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.section),
                context.dp(DualDexTheme.Spacing.major)
            )
            visibility = View.GONE
        }
        addView(offlineGuideContainer)

        refreshUI()
    }

    private fun showStatusBanner(message: String, isError: Boolean) {
        statusBannerView.text = message
        statusBannerView.setTextColor(
            if (isError) DualDexTheme.Color.danger else DualDexTheme.Color.accent
        )
        statusBannerView.visibility = View.VISIBLE
    }

    private fun hideStatusBanner() {
        statusBannerView.visibility = View.GONE
    }

    private fun openInExternalBrowser(url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            context.startActivity(intent)
        } catch (_: Exception) {
            showStatusBanner("No web browser app is available to open external links.", isError = true)
        }
    }

    private fun updateNavButtons() {
        backBtn.isEnabled = webView.canGoBack()
        forwardBtn.isEnabled = webView.canGoForward()
    }

    fun refreshUI() {
        val profile = viewModel.activeProfile.value
        val hasActiveRom = viewModel.activeRomIdentity.value != null ||
            !RomHackProfile.isUnsupportedPlaceholder(profile)
        val docsUrl = DocsWebViewPolicy.normalizeDocsUrl(profile.docsUrl)
        activeNormalizedDocsUrl = docsUrl
        hideStatusBanner()

        if (docsUrl != null) {
            subtitleView.text = "${profile.name} · Web Documentation"
            browserBtn.visibility = View.VISIBLE
            backBtn.visibility = View.VISIBLE
            forwardBtn.visibility = View.VISIBLE
            webView.visibility = View.VISIBLE
            offlineGuideContainer.visibility = View.GONE

            if (webView.url != docsUrl) {
                webView.loadUrl(docsUrl)
            }
            updateNavButtons()
        } else {
            val guide = OfflineGuideContent.build(profile, hasActiveRom)
            subtitleView.text = guide.subtitle
            browserBtn.visibility = View.GONE
            backBtn.visibility = View.GONE
            forwardBtn.visibility = View.GONE
            webView.visibility = View.GONE
            offlineGuideContainer.visibility = View.VISIBLE
            buildOfflineGuide(guide)
        }
    }

    private fun buildOfflineGuide(guide: OfflineGuideContent.GuideDocument) {
        offlineGuideContainer.removeAllViews()

        val card = DualDexComponents.surfaceCard(context, elevated = false).apply {
            val title = TextView(context).apply {
                text = guide.title
                setTextColor(DualDexTheme.Color.textPrimary)
                textSize = DualDexTheme.Type.sectionTitle
                typeface = Typeface.DEFAULT_BOLD
                setPadding(0, 0, 0, context.dp(DualDexTheme.Spacing.compact))
            }
            addView(title)

            val body = TextView(context).apply {
                text = guide.body
                setTextColor(DualDexTheme.Color.textSecondary)
                textSize = DualDexTheme.Type.body
                setLineSpacing(4f, 1f)
            }
            addView(body)
        }

        offlineGuideContainer.addView(card)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        webView.onResume()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        // Do NOT call webView.destroy() here! Calling destroy on a cached view that stays
        // in memory permanently invalidates the native WebView instance, causing crashes
        // on subsequent tab switches. Only pause and stop loading.
        try {
            webView.stopLoading()
            webView.onPause()
        } catch (e: Exception) {
            // ignore
        }
    }

    /** Permanently release the native WebView when its containing shell is discarded. */
    fun release() {
        if (isReleased) return
        isReleased = true
        try {
            webView.stopLoading()
            webView.webViewClient = WebViewClient()
            webView.webChromeClient = null
            webView.removeAllViews()
            webView.destroy()
        } catch (e: Exception) {
            // WebView teardown is best-effort during host destruction.
        }
    }
}
