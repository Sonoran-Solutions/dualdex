package com.dualdex.companion.ui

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
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.dualdex.community.CommunityManifestV1
import com.dualdex.companion.CompanionViewModel
import com.dualdex.romhack.RomHackProfile
import java.io.ByteArrayInputStream
import java.io.FilterInputStream
import java.io.InputStream
import java.net.URI
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/**
 * Pure JVM WebView URL normalization, navigation policy, and subresource/POST request gate
 * for [DocsScreenView].
 *
 * Enforces HTTPS preference without double-escaping percent-encoded paths/queries, normalizes
 * default ports (`:80` / `:443`), blocks dangerous schemes (`javascript:`, `file:`, `content:`,
 * `data:`), restricts external browser launches to main-frame navigation only, and blocks
 * cross-host form POSTs and non-HTTPS requests at interception time.
 */
object DocsWebViewPolicy {

    sealed class NavDecision {
        data class AllowInWebView(val url: String) : NavDecision()
        data class UpgradeToHttpsInWebView(val httpsUrl: String) : NavDecision()
        data class OpenInExternalBrowser(val url: String) : NavDecision()
        data class Block(val reason: String) : NavDecision()
    }

    sealed class RequestDecision {
        data object Allow : RequestDecision()
        data class Block(val reason: String) : RequestDecision()
    }

    sealed class RedirectDecision {
        data class Follow(val nextUrl: String) : RedirectDecision()
        data class Block(val reason: String) : RedirectDecision()
    }

    sealed class DocsFetchResult {
        data class Response(
            val mimeType: String,
            val charset: String,
            val statusCode: Int,
            val reasonPhrase: String,
            val headers: Map<String, String>,
            val bodyStream: InputStream
        ) : DocsFetchResult()

        data class RedirectTo(val finalUrl: String) : DocsFetchResult()

        data class Blocked(
            val statusCode: Int = 403,
            val reasonPhrase: String = "Blocked"
        ) : DocsFetchResult()

        data class Error(
            val statusCode: Int = 502,
            val reasonPhrase: String = "Bad Gateway"
        ) : DocsFetchResult()
    }

    interface DocsHttpConnection {
        fun configure(
            method: String,
            headers: Map<String, String>,
            followRedirects: Boolean,
            useCaches: Boolean
        )
        fun connect()
        val responseCode: Int
        val responseMessage: String?
        val contentType: String?
        val contentEncoding: String?
        val headerFields: Map<String?, List<String>?>
        fun getHeaderField(name: String): String?
        val inputStream: InputStream
        val errorStream: InputStream?
        fun disconnect()
    }

    private val ALLOWED_WEB_SCHEMES = setOf("https", "http")
    private val ALLOWED_READ_ONLY_METHODS = setOf("GET", "HEAD")
    const val MAX_REDIRECT_HOPS = 5

    /**
     * Validates a documentation URL, normalizes `http://` to `https://`, strips default ports
     * (`:80` / `:443`), and preserves raw percent-encoded path/query/fragment segments.
     * Returns `null` for blank, malformed, hostless, userinfo-bearing, or non-HTTP(S) URLs.
     */
    fun normalizeDocsUrl(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val uri = parseValidWebUri(trimmed) ?: return null
        return buildNormalizedHttpsString(uri)
    }

    fun decideNavigation(
        targetUrl: String?,
        activeDocsUrl: String?,
        isForMainFrame: Boolean = true
    ): NavDecision {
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
                if (!isForMainFrame) {
                    return NavDecision.Block("Blocked non-HTTPS subframe navigation")
                }
                val upgraded = buildNormalizedHttpsString(targetUri)
                    ?: return NavDecision.Block("Could not upgrade documentation link to HTTPS")
                NavDecision.UpgradeToHttpsInWebView(upgraded)
            } else {
                val normalized = buildNormalizedHttpsString(targetUri) ?: targetUri.toString()
                NavDecision.AllowInWebView(normalized)
            }
        }

        if (!isForMainFrame) {
            return NavDecision.Block("Blocked cross-host subframe navigation")
        }

        val externalPreferred = buildNormalizedHttpsString(targetUri) ?: targetUri.toString()
        return NavDecision.OpenInExternalBrowser(externalPreferred)
    }

    /**
     * Evaluates network requests intercepted via `WebViewClient.shouldInterceptRequest`.
     * Fails closed for all non-HTTPS / disallowed schemes, all non-GET/HEAD methods (including POST),
     * and all cross-origin requests regardless of `Sec-Fetch-Dest` or frame type.
     */
    fun decideRequest(
        requestUrl: String?,
        method: String?,
        isForMainFrame: Boolean,
        activeDocsUrl: String?,
        @Suppress("UNUSED_PARAMETER") requestHeaders: Map<String, String> = emptyMap()
    ): RequestDecision {
        val trimmed = requestUrl?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return RequestDecision.Block("Blocked empty request URL")
        }
        val targetUri = parseValidWebUri(trimmed)
            ?: return RequestDecision.Block("Blocked unsafe or malformed request URL")
        if (!targetUri.scheme.equals("https", ignoreCase = true)) {
            return RequestDecision.Block("Blocked non-HTTPS request")
        }

        val normalizedMethod = method?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (normalizedMethod !in ALLOWED_READ_ONLY_METHODS) {
            return RequestDecision.Block("Blocked $normalizedMethod request in read-only docs viewer")
        }

        val normalizedActive = normalizeDocsUrl(activeDocsUrl)
            ?: return RequestDecision.Block("Blocked request without active docs origin")
        val activeUri = parseValidWebUri(normalizedActive)
            ?: return RequestDecision.Block("Blocked request without valid docs origin")

        val sameOrigin = targetUri.host.equals(activeUri.host, ignoreCase = true) &&
            portsCompatible(targetUri, activeUri)
        if (!sameOrigin) {
            return RequestDecision.Block(
                if (isForMainFrame) "Blocked cross-host main-frame request" else "Blocked cross-origin request"
            )
        }

        return RequestDecision.Allow
    }

    fun shouldAllowRequest(
        requestUrl: String?,
        method: String?,
        isForMainFrame: Boolean,
        activeDocsUrl: String?,
        requestHeaders: Map<String, String> = emptyMap()
    ): Boolean = decideRequest(
        requestUrl = requestUrl,
        method = method,
        isForMainFrame = isForMainFrame,
        activeDocsUrl = activeDocsUrl,
        requestHeaders = requestHeaders
    ) is RequestDecision.Allow

    /**
     * Validates a single HTTP redirect hop (`Location` header) against the active docs HTTPS
     * origin before following it. Fails closed on cross-origin, non-HTTPS, dangerous scheme,
     * missing `Location`, or excessive redirect chain depth.
     */
    fun validateRedirectHop(
        currentUrl: String?,
        locationHeader: String?,
        activeDocsUrl: String?,
        hopCount: Int
    ): RedirectDecision {
        if (hopCount < 0 || hopCount >= MAX_REDIRECT_HOPS) {
            return RedirectDecision.Block("Blocked excessive redirect chain")
        }
        val baseRaw = currentUrl?.trim().orEmpty()
        val baseUri = parseValidWebUri(baseRaw)
            ?: return RedirectDecision.Block("Blocked redirect from invalid base URL")
        val rawLocation = locationHeader?.trim().orEmpty()
        if (rawLocation.isEmpty()) {
            return RedirectDecision.Block("Blocked redirect without Location")
        }
        val resolvedUri = runCatching { baseUri.resolve(rawLocation) }.getOrNull()
            ?: return RedirectDecision.Block("Blocked malformed redirect Location")
        val resolvedString = resolvedUri.toString()
        return when (
            val decision = decideRequest(
                requestUrl = resolvedString,
                method = "GET",
                isForMainFrame = true,
                activeDocsUrl = activeDocsUrl
            )
        ) {
            RequestDecision.Allow -> {
                val normalized = buildNormalizedHttpsString(resolvedUri) ?: resolvedString
                RedirectDecision.Follow(normalized)
            }
            is RequestDecision.Block -> RedirectDecision.Block(decision.reason)
        }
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

    private fun isDefaultWebPort(uri: URI): Boolean =
        uri.port == -1 ||
            (uri.scheme.equals("http", ignoreCase = true) && uri.port == 80) ||
            (uri.scheme.equals("https", ignoreCase = true) && uri.port == 443)

    private fun portsCompatible(targetUri: URI, activeUri: URI): Boolean {
        if (isDefaultWebPort(targetUri) && isDefaultWebPort(activeUri)) {
            return true
        }
        return effectivePort(targetUri) == effectivePort(activeUri)
    }

    private fun effectivePort(uri: URI): Int = when {
        uri.port > 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        uri.scheme.equals("http", ignoreCase = true) -> 80
        else -> -1
    }

    /**
     * Reconstructs an HTTPS URI string from raw components rather than `URI(scheme, ...)`'s
     * unencoded 7-argument constructor so `%20` and `%2F` are never double-escaped to `%2520`.
     */
    private fun buildNormalizedHttpsString(uri: URI): String? = runCatching {
        val host = uri.host?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (host.isEmpty()) return null
        val keepPort = if (isDefaultWebPort(uri)) -1 else uri.port
        val portPart = if (keepPort > 0) ":$keepPort" else ""
        val rawPath = uri.rawPath.orEmpty()
        val rawQuery = uri.rawQuery?.let { "?$it" }.orEmpty()
        val rawFragment = uri.rawFragment?.let { "#$it" }.orEmpty()
        val rebuilt = "https://$host$portPart$rawPath$rawQuery$rawFragment"
        URI(rebuilt)
        rebuilt
    }.getOrNull()

    internal fun sanitizeReasonPhrase(raw: String?, fallback: String = "OK"): String {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return fallback
        val asciiPrintable = cleaned.all { ch -> ch.code in 0x20..0x7E }
        return if (asciiPrintable) cleaned else fallback
    }

    internal fun sanitizeResponseStatus(statusCode: Int): Int =
        if (statusCode in 100..599 && statusCode !in 300..399) statusCode else 502

    fun fetchWithPolicy(
        initialUrl: String?,
        method: String?,
        isForMainFrame: Boolean,
        activeDocsUrl: String?,
        requestHeaders: Map<String, String> = emptyMap(),
        connectionFactory: (String) -> DocsHttpConnection?
    ): DocsFetchResult {
        if (!shouldAllowRequest(
                requestUrl = initialUrl,
                method = method,
                isForMainFrame = isForMainFrame,
                activeDocsUrl = activeDocsUrl,
                requestHeaders = requestHeaders
            )
        ) {
            return DocsFetchResult.Blocked()
        }

        val safeMethod = method!!.trim().uppercase(Locale.ROOT)
        var currentUrl = initialUrl!!
        var hopCount = 0
        var retried304 = false

        while (true) {
            val conn = try {
                connectionFactory(currentUrl) ?: return DocsFetchResult.Blocked()
            } catch (_: Exception) {
                return DocsFetchResult.Blocked()
            }

            var handOffStreamToCaller = false
            try {
                // Send strictly unconditional requests so upstream never depends on conditional cache validators.
                val outboundHeaders = LinkedHashMap<String, String>()
                for ((k, v) in requestHeaders) {
                    if (k.equals("Accept", ignoreCase = true) ||
                        k.equals("Accept-Language", ignoreCase = true) ||
                        k.equals("User-Agent", ignoreCase = true)
                    ) {
                        outboundHeaders[k] = v
                    }
                }
                if (retried304) {
                    outboundHeaders["Cache-Control"] = "no-cache"
                    outboundHeaders["Pragma"] = "no-cache"
                }

                conn.configure(
                    method = safeMethod,
                    headers = outboundHeaders,
                    followRedirects = false,
                    useCaches = false
                )
                conn.connect()
                val statusCode = conn.responseCode

                if (statusCode == 304) {
                    if (!retried304) {
                        retried304 = true
                        continue
                    }
                    return DocsFetchResult.Error(502, "Bad Gateway")
                }

                if (statusCode in 300..399) {
                    val location = conn.getHeaderField("Location")
                    when (
                        val redirectDecision = validateRedirectHop(
                            currentUrl = currentUrl,
                            locationHeader = location,
                            activeDocsUrl = activeDocsUrl,
                            hopCount = hopCount
                        )
                    ) {
                        is RedirectDecision.Follow -> {
                            currentUrl = redirectDecision.nextUrl
                            hopCount++
                            retried304 = false
                            continue
                        }
                        is RedirectDecision.Block -> return DocsFetchResult.Blocked()
                    }
                }

                if (isForMainFrame && hopCount > 0) {
                    return DocsFetchResult.RedirectTo(currentUrl)
                }

                val safeStatus = sanitizeResponseStatus(statusCode)
                val defaultReason = if (safeStatus >= 400) "Error" else "OK"
                val reason = sanitizeReasonPhrase(conn.responseMessage, fallback = defaultReason)
                val contentType = conn.contentType
                val mimeType = contentType?.substringBefore(';')?.trim()?.ifEmpty { null } ?: "text/html"
                val charset = contentType?.let { ct ->
                    Regex("(?i)charset=([^;\\s]+)").find(ct)?.groupValues?.getOrNull(1)?.trim('"', '\'')
                } ?: conn.contentEncoding ?: "utf-8"

                val headers = LinkedHashMap<String, String>()
                for ((key, values) in conn.headerFields) {
                    if (key != null && !values.isNullOrEmpty() && !key.equals("Set-Cookie", ignoreCase = true)) {
                        headers[key] = values.joinToString(", ")
                    }
                }

                val rawStream: InputStream = when {
                    safeMethod == "HEAD" || safeStatus == 204 || safeStatus == 205 -> {
                        ByteArrayInputStream(ByteArray(0))
                    }
                    safeStatus >= 400 -> conn.errorStream ?: ByteArrayInputStream(ByteArray(0))
                    else -> conn.inputStream
                }
                val wrappedStream = object : FilterInputStream(rawStream) {
                    override fun close() {
                        try {
                            super.close()
                        } finally {
                            conn.disconnect()
                        }
                    }
                }
                handOffStreamToCaller = true
                return DocsFetchResult.Response(
                    mimeType = mimeType,
                    charset = charset,
                    statusCode = safeStatus,
                    reasonPhrase = reason,
                    headers = headers,
                    bodyStream = wrappedStream
                )
            } catch (_: Exception) {
                return DocsFetchResult.Error(502, "Bad Gateway")
            } finally {
                if (!handOffStreamToCaller) {
                    runCatching { conn.disconnect() }
                }
            }
        }
    }

    data class DocsHttpResponse(
        val mimeType: String,
        val encoding: String,
        val statusCode: Int,
        val reasonPhrase: String,
        val headers: Map<String, String>,
        val data: InputStream
    )

    internal fun toHttpResponse(
        result: DocsFetchResult,
        onMainFrameRedirect: ((String) -> Unit)? = null
    ): DocsHttpResponse = when (result) {
        is DocsFetchResult.Response -> {
            val safeStatus = sanitizeResponseStatus(result.statusCode)
            val safeReason = sanitizeReasonPhrase(result.reasonPhrase, fallback = if (safeStatus >= 400) "Error" else "OK")
            DocsHttpResponse(
                mimeType = result.mimeType,
                encoding = result.charset,
                statusCode = safeStatus,
                reasonPhrase = safeReason,
                headers = result.headers,
                data = result.bodyStream
            )
        }
        is DocsFetchResult.RedirectTo -> {
            onMainFrameRedirect?.invoke(result.finalUrl)
            DocsHttpResponse(
                mimeType = "text/html",
                encoding = "utf-8",
                statusCode = 204,
                reasonPhrase = "No Content",
                headers = emptyMap(),
                data = ByteArrayInputStream(ByteArray(0))
            )
        }
        is DocsFetchResult.Blocked -> DocsHttpResponse(
            mimeType = "text/plain",
            encoding = "utf-8",
            statusCode = sanitizeResponseStatus(result.statusCode),
            reasonPhrase = sanitizeReasonPhrase(result.reasonPhrase, "Blocked"),
            headers = emptyMap(),
            data = ByteArrayInputStream(ByteArray(0))
        )
        is DocsFetchResult.Error -> DocsHttpResponse(
            mimeType = "text/plain",
            encoding = "utf-8",
            statusCode = sanitizeResponseStatus(result.statusCode),
            reasonPhrase = sanitizeReasonPhrase(result.reasonPhrase, "Bad Gateway"),
            headers = emptyMap(),
            data = ByteArrayInputStream(ByteArray(0))
        )
    }

    internal fun toWebResourceResponse(
        result: DocsFetchResult,
        onMainFrameRedirect: ((String) -> Unit)? = null
    ): WebResourceResponse {
        val http = toHttpResponse(result, onMainFrameRedirect)
        return WebResourceResponse(
            http.mimeType,
            http.encoding,
            http.statusCode,
            http.reasonPhrase,
            http.headers,
            http.data
        )
    }
}

/**
 * Pure JVM builder for profile-scoped offline documentation shown when no online `docsUrl`
 * is active. Ensures hack-specific content (e.g. Ghost Grey variants) never leaks into
 * unrelated profiles or the no-ROM state, and never claims live companion features are active
 * when [exactRuntimeVerified] is false.
 */
object OfflineGuideContent {

    private val GHOST_GREY_CANONICAL_IDS = setOf("ghost_grey")

    data class GuideDocument(
        val subtitle: String,
        val title: String,
        val body: String
    )

    fun isGhostGreyProfile(profile: RomHackProfile): Boolean =
        profile.id.trim().lowercase(Locale.ROOT) in GHOST_GREY_CANONICAL_IDS

    /** Everything below the notice is the manifest author's text and is labelled as such. */
    private fun buildCommunity(manifest: CommunityManifestV1): GuideDocument = GuideDocument(
        subtitle = "${manifest.displayName} · Community Profile",
        title = "${manifest.displayName} — Community Reference",
        body = buildString {
            appendLine("Community profile `${manifest.manifestId}` ${manifest.version} by ${manifest.author}.")
            appendLine("Unverified: written by its author, not checked by DualDex. Live memory reads stay disabled.")
            appendLine()
            appendLine(manifest.description)
            appendLine()
            appendLine("• Declared mechanics family: ${manifest.calcFamily.id}")
            manifest.evPolicy?.let { appendLine("• Declared EV policy: ${it.id}") }
            if (manifest.levelCaps.isNotEmpty()) {
                appendLine()
                appendLine("Level Caps:")
                manifest.levelCaps.forEach { appendLine("• ${it.milestone}: Lv ${it.level}") }
            }
            manifest.notes?.let {
                appendLine()
                appendLine("Notes:")
                appendLine(it)
            }
            val links = manifest.guideLinks.map { "${it.label}: ${it.url}" } + listOfNotNull(manifest.sourceUrl?.let { "Source: $it" })
            if (links.isNotEmpty()) {
                appendLine()
                appendLine("Links (open from Settings → Community Profiles):")
                links.forEach { appendLine("• $it") }
            }
        }.trimEnd()
    )

    fun build(
        profile: RomHackProfile,
        hasActiveRom: Boolean = !RomHackProfile.isUnsupportedPlaceholder(profile),
        exactRuntimeVerified: Boolean = profile.isVerified && profile.memoryLayoutVerified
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

        profile.communityManifest?.let { return buildCommunity(it) }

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
                sb.appendLine("• Profile Status: Recognized / unverified (emulation and saves work normally; live companion features stay disabled).")
                sb.appendLine("• Lichtoise (#500): Water / Ghost (Base: 79/63/100/85/105/78)")
                sb.appendLine("• Spectrasaur (#501): Grass / Ghost (Base: 80/82/83/100/100/80)")
                sb.append("• Phantomander (#502): Fire / Ghost (Base: 78/84/78/109/85/100)")
            }
            !exactRuntimeVerified -> {
                sb.appendLine()
                sb.appendLine("Companion Status:")
                sb.append(
                    "• Recognized / unverified build for $profileTitle: emulation and saves work normally, " +
                        "but live memory reads, Battle Console, Map, and live companion calculator features stay disabled until an exact verified ROM is loaded."
                )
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
 * WebView settings (JavaScript disabled), and a safe cached WebView lifecycle that survives
 * tab switches without destruction.
 */
class DocsScreenView(
    context: Context,
    private val viewModel: CompanionViewModel
) : LinearLayout(context) {

    private val webView: WebView = WebView(context).apply {
        settings.javaScriptEnabled = false
        settings.domStorageEnabled = false
        settings.javaScriptCanOpenWindowsAutomatically = false
        settings.setSupportMultipleWindows(false)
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
    @Volatile
    private var activeNormalizedDocsUrl: String? = null
    private var loadedBaseDocsUrl: String? = null
    private var isReleased = false

    init {
        orientation = VERTICAL
        setBackgroundColor(DualDexTheme.Color.background)

        // 1. Top Bar: Screen Title, Subtitle & Navigation Toolbar
        val topBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact),
                context.dp(DualDexTheme.Spacing.compact)
            )
            setBackgroundColor(DualDexTheme.Color.surface)
        }

        val headerTextLayout = LinearLayout(context).apply {
            orientation = VERTICAL
            titleView = DualDexComponents.screenTitle(context, "Docs").apply {
                textSize = DualDexTheme.Type.sectionTitle
                isSingleLine = true
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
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

        fun iconButton(
            glyph: String,
            label: String,
            style: DualDexButtonStyle = DualDexButtonStyle.SECONDARY,
            onClick: () -> Unit
        ): TextView {
            val size = context.dp(DualDexTheme.Spacing.touchTarget)
            val button = DualDexComponents.smallButton(context, glyph, style, onClick).apply {
                contentDescription = label
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, 0)
                textSize = 18f
            }
            toolbar.addView(button, LayoutParams(size, size).apply {
                if (toolbar.childCount > 0) marginStart = context.dp(DualDexTheme.Spacing.tight)
            })
            return button
        }

        backBtn = iconButton("←", "Back") {
            if (webView.canGoBack()) webView.goBack()
        }
        forwardBtn = iconButton("→", "Forward") {
            if (webView.canGoForward()) webView.goForward()
        }
        reloadBtn = iconButton("↻", "Reload documentation") {
            hideStatusBanner()
            if (!webView.url.isNullOrBlank()) webView.reload() else refreshUI()
        }
        browserBtn = iconButton("↗", "Open in external browser", DualDexButtonStyle.GHOST) {
            val docsUrl = DocsWebViewPolicy.normalizeDocsUrl(viewModel.activeProfile.value.docsUrl)
            if (docsUrl != null) {
                openInExternalBrowser(docsUrl)
            } else {
                showStatusBanner("Documentation link is unavailable or uses an unsupported scheme.", isError = true)
            }
        }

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
                val isForMainFrame = request?.isForMainFrame ?: true
                val targetUrl = request?.url?.toString()
                return when (
                    val decision = DocsWebViewPolicy.decideNavigation(
                        targetUrl = targetUrl,
                        activeDocsUrl = activeNormalizedDocsUrl,
                        isForMainFrame = isForMainFrame
                    )
                ) {
                    is DocsWebViewPolicy.NavDecision.AllowInWebView -> false
                    is DocsWebViewPolicy.NavDecision.UpgradeToHttpsInWebView -> {
                        if (isForMainFrame) {
                            view?.loadUrl(decision.httpsUrl)
                        }
                        true
                    }
                    is DocsWebViewPolicy.NavDecision.OpenInExternalBrowser -> {
                        if (isForMainFrame) {
                            openInExternalBrowser(decision.url)
                        }
                        true
                    }
                    is DocsWebViewPolicy.NavDecision.Block -> {
                        if (isForMainFrame) {
                            showStatusBanner("Blocked unsafe or unsupported navigation link.", isError = true)
                        }
                        true
                    }
                }
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse {
                val requestUrl = request?.url?.toString()
                val method = request?.method
                val isForMainFrame = request?.isForMainFrame ?: false
                val requestHeaders = request?.requestHeaders ?: emptyMap()
                val activeDocs = activeNormalizedDocsUrl
                val fetchResult = DocsWebViewPolicy.fetchWithPolicy(
                    initialUrl = requestUrl,
                    method = method,
                    isForMainFrame = isForMainFrame,
                    activeDocsUrl = activeDocs,
                    requestHeaders = requestHeaders,
                    connectionFactory = ::openHttpsConnection
                )
                return DocsWebViewPolicy.toWebResourceResponse(fetchResult) { finalUrl ->
                    webView.post {
                        if (!isReleased) {
                            webView.loadUrl(finalUrl)
                        }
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
                        "Could not load online documentation. Check your connection or tap Open in external browser (↗).",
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
        val trust = viewModel.runtimeRomTrust.value
        val hasActiveRom = viewModel.activeRomIdentity.value != null ||
            trust.hasActiveRom ||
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

            if (loadedBaseDocsUrl != docsUrl || webView.url.isNullOrBlank()) {
                loadedBaseDocsUrl = docsUrl
                webView.loadUrl(docsUrl)
            }
            updateNavButtons()
        } else {
            loadedBaseDocsUrl = null
            webView.stopLoading()
            val guide = OfflineGuideContent.build(
                profile = profile,
                hasActiveRom = hasActiveRom,
                exactRuntimeVerified = trust.exactRuntimeVerified
            )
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

    private fun openHttpsConnection(url: String): DocsWebViewPolicy.DocsHttpConnection? {
        val conn = (URL(url).openConnection() as? HttpsURLConnection) ?: return null
        return object : DocsWebViewPolicy.DocsHttpConnection {
            override fun configure(
                method: String,
                headers: Map<String, String>,
                followRedirects: Boolean,
                useCaches: Boolean
            ) {
                conn.instanceFollowRedirects = followRedirects
                conn.requestMethod = method
                conn.connectTimeout = 15_000
                conn.readTimeout = 15_000
                conn.useCaches = useCaches
                for ((k, v) in headers) {
                    conn.setRequestProperty(k, v)
                }
            }

            override fun connect() = conn.connect()
            override val responseCode: Int get() = conn.responseCode
            override val responseMessage: String? get() = conn.responseMessage
            override val contentType: String? get() = conn.contentType
            override val contentEncoding: String? get() = conn.contentEncoding
            override val headerFields: Map<String?, List<String>?> get() = conn.headerFields
            override fun getHeaderField(name: String): String? = conn.getHeaderField(name)
            override val inputStream: InputStream get() = conn.inputStream
            override val errorStream: InputStream? get() = conn.errorStream
            override fun disconnect() = conn.disconnect()
        }
    }

    fun canHandleBackPress() = !isReleased && webView.isShown && webView.canGoBack()

    fun handleBackPress(): Boolean {
        if (!canHandleBackPress()) return false
        webView.goBack()
        return true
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
