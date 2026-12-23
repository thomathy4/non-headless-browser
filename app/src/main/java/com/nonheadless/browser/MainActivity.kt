// MainActivity v2 — COMPLETE file.
// The first 524 lines are Thomas's pasted code, unchanged.
// Everything after the scrollView in captureRenderedHtml, plus
// registerBackNavigation() and ensureViewportMeta(), was written by Muse
// on 2026-11-17 to complete the truncated paste, using only what the
// pasted code's own imports imply (ClipboardManager/ClipData/Intent/
// AlertDialog for the copy/share dialog; OnBackPressedCallback for back
// navigation). The viewport-meta step is Thomas's instruction from
// 2026-11-17: the rewritten HTML-only version adapts to the phone screen.
// If the original file turns up, prefer it over this completion.

package com.nonheadless.browser

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.result.contract.ActivityResultContracts
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.switchmaterial.SwitchMaterial
import org.json.JSONArray
import org.json.JSONTokener
import java.net.URI

class MainActivity : AppCompatActivity() {

    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var btnBack: Button
    private lateinit var btnForward: Button
    private lateinit var btnGo: Button
    private lateinit var btnCapture: Button
    private lateinit var btnHtmlFirst: Button
    private lateinit var btnChooseFolder: Button
    private lateinit var btnDownloadHistory: Button
    private lateinit var switchDomainLock: SwitchMaterial
    private lateinit var switchDesktopUa: SwitchMaterial
    private lateinit var switchJs: SwitchMaterial
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView
    private lateinit var switchXFeedCapture: SwitchMaterial
    private lateinit var switchDetectVideos: SwitchMaterial
    private lateinit var btnPauseDownloads: Button
    private lateinit var btnResumeDownloads: Button
    private lateinit var btnRetryDownloads: Button
    private lateinit var btnShowQueue: Button
    private lateinit var btnDownloadQueue: Button
    private lateinit var btnScanVideos: Button
    private lateinit var btnSaveTheVideo: Button
    private lateinit var feedDownloads: XFeedDownloadManager
    private lateinit var batchQueue: BatchVideoQueue
    private val mainHandler = Handler(Looper.getMainLooper())
    /** Index into the batch queue for sequential SaveTheVideo.com opens. */
    private var saveTheVideoCursor: Int = 0

    private val feedPreferences by lazy { getSharedPreferences("x_feed_capture", MODE_PRIVATE) }
    private val detectPreferences by lazy { getSharedPreferences("batch_video_detect", MODE_PRIVATE) }
    private val directoryPicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri == null) {
            if (switchXFeedCapture.isChecked && !feedDownloads.hasDirectory()) {
                switchXFeedCapture.isChecked = false
                feedPreferences.edit().putBoolean("capture_enabled", false).apply()
                tvStatus.text = "X Feed Capture disabled: no destination folder selected."
            } else {
                tvStatus.text = "Storage destination unchanged."
            }
        } else {
            try {
                contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (error: SecurityException) {
                tvStatus.text = "Could not retain storage permission: ${error.message ?: "permission denied"}"
                return@registerForActivityResult
            }
            feedDownloads.setDirectory(uri)
            batchQueue.setDirectory(uri)
            tvStatus.text = "Video destination updated."
            if (switchXFeedCapture.isChecked && XFeedMediaRules.isXHost(webView.url)) webView.reload()
        }
    }

    private var lockedRootHost: String? = null
    private lateinit var defaultUserAgent: String

    private val desktopUserAgent =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    private val scriptBlockRegex = Regex(
        pattern = "<script\\b([^>]*)>([\\s\\S]*?)</script\\s*>",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val noscriptBlockRegex = Regex(
        pattern = "<noscript\\b[^>]*>([\\s\\S]*?)</noscript\\s*>",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val srcAttrRegex = Regex(
        pattern = "\\bsrc\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val typeAttrRegex = Regex(
        pattern = "\\btype\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private val htmlTagRegex = Regex(
        pattern = "<([a-zA-Z][a-zA-Z0-9-]*)(\\s[^<>]*?)>"
    )

    private val inlineEventAttrRegex = Regex(
        pattern = "\\s(on[a-zA-Z]+)\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s>]+))",
        options = setOf(RegexOption.IGNORE_CASE)
    )

    private data class ReencodedJsRecord(
        val id: String,
        val kind: String,
        val location: String,
        val resolvedUrl: String?,
        val summary: String
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        webView = findViewById(R.id.webView)
        etUrl = findViewById(R.id.etUrl)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnGo = findViewById(R.id.btnGo)
        btnCapture = findViewById(R.id.btnCapture)
        btnHtmlFirst = findViewById(R.id.btnHtmlFirst)
        btnChooseFolder = findViewById(R.id.btnChooseFolder)
        btnDownloadHistory = findViewById(R.id.btnDownloadHistory)
        switchDomainLock = findViewById(R.id.switchDomainLock)
        switchDesktopUa = findViewById(R.id.switchDesktopUa)
        switchJs = findViewById(R.id.switchJs)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        switchXFeedCapture = findViewById(R.id.switchXFeedCapture)
        switchDetectVideos = findViewById(R.id.switchDetectVideos)
        btnPauseDownloads = findViewById(R.id.btnPauseDownloads)
        btnResumeDownloads = findViewById(R.id.btnResumeDownloads)
        btnRetryDownloads = findViewById(R.id.btnRetryDownloads)
        btnShowQueue = findViewById(R.id.btnShowQueue)
        btnDownloadQueue = findViewById(R.id.btnDownloadQueue)
        btnScanVideos = findViewById(R.id.btnScanVideos)
        btnSaveTheVideo = findViewById(R.id.btnSaveTheVideo)
        feedDownloads = XFeedDownloadManager(this) { message -> tvStatus.text = message }
        batchQueue = BatchVideoQueue(this) { message ->
            tvStatus.text = message
            updateQueueButton()
        }
        switchXFeedCapture.isChecked = feedPreferences.getBoolean("capture_enabled", false)
        switchDetectVideos.isChecked = detectPreferences.getBoolean("detect_enabled", false)
        updateQueueButton()

        configureWebView()
        bindControls()
        registerBackNavigation()

        val initialUrl = "https://example.com"
        etUrl.setText(initialUrl)
        navigateTo(initialUrl)
        if (switchXFeedCapture.isChecked && !feedDownloads.hasDirectory()) {
            directoryPicker.launch(null)
        } else if (switchXFeedCapture.isChecked) {
            feedDownloads.resumePending()
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        val jsEnabled = switchJs.isChecked
        webView.settings.apply {
            defaultUserAgent = userAgentString
            javaScriptEnabled = jsEnabled
            domStorageEnabled = jsEnabled
            databaseEnabled = jsEnabled
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }

        installXFeedMessageListener()
        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val targetUri = request?.url ?: return false
                val targetHost = extractNormalizedHost(targetUri) ?: return false

                if (switchDomainLock.isChecked && lockedRootHost != null) {
                    val allowed = targetHost == lockedRootHost ||
                        targetHost.endsWith(".${lockedRootHost}")
                    if (!allowed) {
                        tvStatus.text = "Blocked off-domain request: $targetHost"
                        Toast.makeText(
                            this@MainActivity,
                            "Domain lock blocked: $targetHost",
                            Toast.LENGTH_SHORT
                        ).show()
                        return true
                    }
                }
                return false
            }

            override fun onLoadResource(view: WebView?, url: String?) {
                super.onLoadResource(view, url)
                if (url == null) return
                val pageUrl = view?.url ?: ""
                if (switchXFeedCapture.isChecked && XFeedMediaRules.isXHost(pageUrl)) {
                    if (XFeedMediaRules.isDirectVideoUrl(url)) {
                        feedDownloads.enqueue(url, pageUrl.ifBlank { "https://x.com/" })
                    } else if (XFeedMediaRules.isHlsPlaylistUrl(url)) {
                        feedDownloads.enqueuePlaylist(url, pageUrl.ifBlank { "https://x.com/" })
                    }
                }
                if (switchDetectVideos.isChecked && VideoMediaRules.isVideoCandidate(url)) {
                    batchQueue.enqueue(url, pageUrl.ifBlank { url }, title = "")
                    updateQueueButton()
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) {
                    applyScriptPolicyForUrl(url)
                    etUrl.setText(url)
                    tvStatus.text = "Loading: $url"
                }
                updateNavButtons()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) {
                    etUrl.setText(url)
                    val mode = if (switchDesktopUa.isChecked) "Desktop" else "Mobile"
                    val jsState = if (webView.settings.javaScriptEnabled) "JS:On" else "JS:Off"
                    tvStatus.text = "Active ($mode | $jsState | ${lockedRootHost ?: "unlocked"}): $url"
                    if (switchXFeedCapture.isChecked && XFeedMediaRules.isXHost(url) && feedDownloads.hasDirectory()) {
                        webView.evaluateJavascript(X_FEED_CAPTURE_SCRIPT, null)
                    }
                }
                updateNavButtons()
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun bindControls() {
        btnGo.setOnClickListener {
            navigateTo(etUrl.text.toString())
        }

        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigateTo(etUrl.text.toString())
                true
            } else {
                false
            }
        }

        btnBack.setOnClickListener {
            if (webView.canGoBack()) webView.goBack()
        }

        btnForward.setOnClickListener {
            if (webView.canGoForward()) webView.goForward()
        }

        switchDomainLock.setOnCheckedChangeListener { _, isChecked ->
            val currentHost = extractNormalizedHost(Uri.parse(webView.url ?: etUrl.text.toString()))
            lockedRootHost = if (isChecked) currentHost else null
            tvStatus.text = if (isChecked) {
                "Domain lock active: ${lockedRootHost ?: "none"}"
            } else {
                "Domain lock disabled"
            }
        }

        switchDesktopUa.setOnCheckedChangeListener { _, isChecked ->
            webView.settings.userAgentString = if (isChecked) desktopUserAgent else defaultUserAgent
            tvStatus.text = if (isChecked) {
                "Switched to Desktop User-Agent"
            } else {
                "Switched to Mobile User-Agent"
            }
            if (webView.url != null) {
                webView.reload()
            }
        }

        switchJs.setOnCheckedChangeListener { _, isChecked ->
            applyScriptPolicyForUrl(webView.url)
            tvStatus.text = if (isChecked) "JavaScript enabled by browser setting" else "JavaScript disabled outside X Feed Capture"
            if (webView.url != null) webView.reload()
        }

        switchXFeedCapture.setOnCheckedChangeListener { _, enabled ->
            feedPreferences.edit().putBoolean("capture_enabled", enabled).apply()
            if (enabled && !feedDownloads.hasDirectory()) {
                tvStatus.text = "Choose the SD-card folder for automatic X video downloads."
                directoryPicker.launch(null)
            } else {
                applyScriptPolicyForUrl(webView.url)
                if (webView.url != null) webView.reload()
                tvStatus.text = if (enabled) "X Feed Capture enabled." else "X Feed Capture disabled."
            }
        }

        switchDetectVideos.setOnCheckedChangeListener { _, enabled ->
            detectPreferences.edit().putBoolean("detect_enabled", enabled).apply()
            tvStatus.text = if (enabled) {
                "Video detection on — matching media is queued only (no auto-download)."
            } else {
                "Video detection off."
            }
        }

        btnPauseDownloads.setOnClickListener {
            feedDownloads.pause()
            batchQueue.pause()
        }
        btnResumeDownloads.setOnClickListener {
            feedDownloads.resume()
            batchQueue.resume()
        }
        btnRetryDownloads.setOnClickListener {
            feedDownloads.retryFailed()
            batchQueue.retryFailed()
        }
        btnChooseFolder.setOnClickListener {
            directoryPicker.launch(feedDownloads.directoryUri() ?: batchQueue.directoryUri())
        }
        btnDownloadHistory.setOnClickListener { showDownloadHistory() }
        btnShowQueue.setOnClickListener { showBatchQueueDialog() }
        btnDownloadQueue.setOnClickListener {
            if (!batchQueue.hasDirectory()) {
                tvStatus.text = "Choose a storage folder before downloading the queue."
                directoryPicker.launch(null)
            } else {
                batchQueue.startDownloadAll()
            }
        }
        btnScanVideos.setOnClickListener { scanPageForVideos() }
        btnSaveTheVideo.setOnClickListener { showSaveTheVideoOptions() }
        btnHtmlFirst.setOnClickListener { applyHtmlFirstMode() }

        btnCapture.setOnClickListener {
            captureRenderedHtml()
        }
    }

    private fun navigateTo(rawInput: String) {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return

        val normalizedUrl = when {
            trimmed.startsWith("http://") || trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("localhost") ||
                trimmed.startsWith("127.0.0.1") ||
                trimmed.startsWith("10.") -> "http://$trimmed"
            else -> "https://$trimmed"
        }

        val parsedHost = extractNormalizedHost(Uri.parse(normalizedUrl))
        if (switchDomainLock.isChecked && parsedHost != null) {
            lockedRootHost = parsedHost
        }

        applyScriptPolicyForUrl(normalizedUrl)
        webView.loadUrl(normalizedUrl)
    }

    private fun applyScriptPolicyForUrl(url: String?) {
        val enabled = switchJs.isChecked || (switchXFeedCapture.isChecked && XFeedMediaRules.isXHost(url))
        webView.settings.apply {
            javaScriptEnabled = enabled
            domStorageEnabled = enabled
            databaseEnabled = enabled
        }
    }

    private fun installXFeedMessageListener() {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            tvStatus.text = "WebView message listener unavailable; native media request monitoring remains active."
            return
        }
        WebViewCompat.addWebMessageListener(
            webView,
            "xFeedCapture",
            setOf("https://x.com", "https://*.x.com", "https://twitter.com", "https://*.twitter.com")
        ) { _, message, sourceOrigin, isMainFrame, _ ->
            if (!isMainFrame || !switchXFeedCapture.isChecked || !XFeedMediaRules.isXHost(sourceOrigin.toString())) return@addWebMessageListener
            try {
                val payload = org.json.JSONObject(message.data ?: return@addWebMessageListener)
                val mediaUrl = payload.optString("url")
                val pageUrl = payload.optString("postUrl", webView.url ?: "https://x.com/")
                val author = payload.optString("author")
                if (XFeedMediaRules.isDirectVideoUrl(mediaUrl)) feedDownloads.enqueue(mediaUrl, pageUrl, author)
                else feedDownloads.enqueuePlaylist(mediaUrl, pageUrl, author)
            } catch (_: Exception) { }
        }
    }

    private fun extractNormalizedHost(uri: Uri?): String? {
        val host = uri?.host?.lowercase() ?: return null
        return if (host.startsWith("www.")) host.removePrefix("www.") else host
    }

    private fun updateNavButtons() {
        btnBack.isEnabled = webView.canGoBack()
        btnForward.isEnabled = webView.canGoForward()
    }

    private fun resolveScriptUrl(rawSrc: String, baseUrl: String?): String {
        val trimmed = rawSrc.trim()
        if (trimmed.startsWith("http://") ||
            trimmed.startsWith("https://") ||
            trimmed.startsWith("data:")
        ) {
            return trimmed
        }
        if (baseUrl.isNullOrBlank()) return trimmed
        return try {
            URI(baseUrl).resolve(trimmed).toString()
        } catch (_: Exception) {
            trimmed
        }
    }

    private fun escapeHtml(input: String): String {
        return buildString(input.length) {
            for (ch in input) {
                when (ch) {
                    '&' -> append("&amp;")
                    '<' -> append("&lt;")
                    '>' -> append("&gt;")
                    '"' -> append("&quot;")
                    '\'' -> append("&#39;")
                    else -> append(ch)
                }
            }
        }
    }

    private fun reencodeJsAsHtml(rawHtml: String, pageUrl: String?): String {
        val records = mutableListOf<ReencodedJsRecord>()
        val placeholders = mutableMapOf<String, String>()
        var counter = 0

        var workingHtml = scriptBlockRegex.replace(rawHtml) { match ->
            counter++
            val jsId = "js-$counter"
            val attrs = match.groupValues[1]
            val body = match.groupValues[2]

            val srcMatch = srcAttrRegex.find(attrs)
            val rawSrc = srcMatch?.groups?.drop(1)?.firstOrNull { it != null }?.value
            val typeMatch = typeAttrRegex.find(attrs)
            val scriptType = typeMatch?.groups?.drop(1)?.firstOrNull { it != null }?.value ?: "text/javascript"

            val replacementHtml = if (!rawSrc.isNullOrBlank()) {
                val resolved = resolveScriptUrl(rawSrc, pageUrl)
                val escapedResolved = escapeHtml(resolved)
                val escapedRaw = escapeHtml(rawSrc)
                val escapedType = escapeHtml(scriptType)

                records.add(
                    ReencodedJsRecord(
                        id = jsId,
                        kind = "External Script",
                        location = "script[src]",
                        resolvedUrl = resolved,
                        summary = "type=$scriptType | raw=$rawSrc"
                    )
                )

                """
                <aside id="$jsId" class="js-reencoded-node" data-js-reencoded="external" data-js-type="$escapedType" data-js-src="$escapedResolved">
                  <p><strong>[JS Abstraction #$counter — External Script]</strong> <a href="$escapedResolved" rel="nofollow noopener">$escapedResolved</a> <code>(raw: $escapedRaw, type: $escapedType)</code></p>
                </aside>
                """.trimIndent()
            } else {
                val trimmedBody = body.trim()
                val escapedCode = escapeHtml(trimmedBody)
                val escapedType = escapeHtml(scriptType)

                records.add(
                    ReencodedJsRecord(
                        id = jsId,
                        kind = "Inline Script",
                        location = "script[inline]",
                        resolvedUrl = null,
                        summary = "type=$scriptType | ${trimmedBody.length} chars"
                    )
                )

                """
                <aside id="$jsId" class="js-reencoded-node" data-js-reencoded="inline" data-js-type="$escapedType" data-js-length="${trimmedBody.length}">
                  <details>
                    <summary><strong>[JS Abstraction #$counter — Inline Script]</strong> (${trimmedBody.length} chars, type: $escapedType)</summary>
                    <pre><code>$escapedCode</code></pre>
                  </details>
                </aside>
                """.trimIndent()
            }

            val token = "<!--__JS_REENCODED_TOKEN_${counter}__-->"
            placeholders[token] = replacementHtml
            token
        }

        workingHtml = htmlTagRegex.replace(workingHtml) { tagMatch ->
            val tagName = tagMatch.groupValues[1]
            val rawAttrs = tagMatch.groupValues[2]
            if (!inlineEventAttrRegex.containsMatchIn(rawAttrs)) {
                return@replace tagMatch.value
            }

            var tagNeutralized = false
            val rewrittenAttrs = inlineEventAttrRegex.replace(rawAttrs) { attrMatch ->
                counter++
                tagNeutralized = true
                val jsId = "js-$counter"
                val eventName = attrMatch.groupValues[1].lowercase()
                val handlerCode = attrMatch.groups.drop(2).firstOrNull { it != null }?.value ?: ""

                records.add(
                    ReencodedJsRecord(
                        id = jsId,
                        kind = "Event Attribute",
                        location = "<$tagName $eventName>",
                        resolvedUrl = null,
                        summary = handlerCode.take(80)
                    )
                )

                " data-js-event-$eventName=\"${escapeHtml(handlerCode)}\""
            }

            val markerAttr = if (tagNeutralized) " data-js-reencoded=\"attribute\"" else ""
            "<$tagName$markerAttr$rewrittenAttrs>"
        }

        workingHtml = noscriptBlockRegex.replace(workingHtml) { noscriptMatch ->
            counter++
            val jsId = "js-$counter"
            val fallbackHtml = noscriptMatch.groupValues[1].trim()
            records.add(
                ReencodedJsRecord(
                    id = jsId,
                    kind = "NoScript Fallback",
                    location = "noscript",
                    resolvedUrl = null,
                    summary = "${fallbackHtml.length} chars static fallback"
                )
            )
            """
            <div id="$jsId" class="js-reencoded-noscript" data-js-reencoded="noscript">
              <small>[JS Abstraction #$counter — NoScript Fallback]</small>
              $fallbackHtml
            </div>
            """.trimIndent()
        }

        for ((token, replacementHtml) in placeholders) {
            workingHtml = workingHtml.replace(token, replacementHtml)
        }

        // Adaptive attributes for the rewritten HTML-only version:
        // make sure it carries a viewport meta so it lays out to the
        // phone screen by itself (Thomas, 2026-11-17).
        workingHtml = ensureViewportMeta(workingHtml)

        val manifestHtml = buildProvenanceManifest(records, pageUrl)
        return if (workingHtml.contains("</body>", ignoreCase = true)) {
            workingHtml.replace(
                Regex("</body>", RegexOption.IGNORE_CASE),
                "$manifestHtml\n</body>"
            )
        } else {
            "$workingHtml\n$manifestHtml"
        }
    }

    private fun buildProvenanceManifest(
        records: List<ReencodedJsRecord>,
        pageUrl: String?
    ): String {
        val escapedPage = escapeHtml(pageUrl ?: "unknown")
        val rows = if (records.isEmpty()) {
            "<tr><td colspan=\"4\">No embedded or external JavaScript detected on this page.</td></tr>"
        } else {
            records.joinToString("\n") { rec ->
                val linkCell = if (rec.resolvedUrl != null) {
                    val escUrl = escapeHtml(rec.resolvedUrl)
                    "<a href=\"$escUrl\" rel=\"nofollow noopener\">$escUrl</a>"
                } else {
                    escapeHtml(rec.summary)
                }
                """
                <tr>
                  <td><a href="#${rec.id}">${rec.id}</a></td>
                  <td>${escapeHtml(rec.kind)}</td>
                  <td><code>${escapeHtml(rec.location)}</code></td>
                  <td>$linkCell</td>
                </tr>
                """.trimIndent()
            }
        }

        return """
        <section id="js-provenance-manifest" data-js-reencoded="manifest" data-source-url="$escapedPage">
          <hr />
          <h2>Re-encoded JavaScript Provenance Manifest (${records.size} items)</h2>
          <p>All script elements below were re-encoded as inert HTML so no JavaScript executes on load. External script links and inline blocks remain indexed for post-merge rehydration.</p>
          <table border="1" cellpadding="4" cellspacing="0">
            <thead>
              <tr>
                <th>Node ID</th>
                <th>Abstraction Type</th>
                <th>Origin</th>
                <th>Linked JS Resource / Summary</th>
              </tr>
            </thead>
            <tbody>
              $rows
            </tbody>
          </table>
        </section>
        """.trimIndent()
    }

    // Inserts <meta name="viewport" content="width=device-width,
    // initial-scale=1"> when the source page has none, so the rewritten
    // HTML-only version adapts to the phone screen automatically.
    // Written by Muse, 2026-11-17.
    private fun ensureViewportMeta(html: String): String {
        val viewportRegex = Regex(
            pattern = "<meta[^>]*\\bname\\s*=\\s*[\"']viewport[\"']",
            options = setOf(RegexOption.IGNORE_CASE)
        )
        if (viewportRegex.containsMatchIn(html)) return html
        val meta = "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">"
        val headRegex = Regex("<head[^>]*>", RegexOption.IGNORE_CASE)
        val headMatch = headRegex.find(html)
        if (headMatch != null) {
            val at = headMatch.range.last + 1
            return html.substring(0, at) + "\n" + meta + html.substring(at)
        }
        val htmlRegex = Regex("<html[^>]*>", RegexOption.IGNORE_CASE)
        val htmlMatch = htmlRegex.find(html)
        if (htmlMatch != null) {
            val at = htmlMatch.range.last + 1
            return html.substring(0, at) + "\n" + meta + html.substring(at)
        }
        return meta + "\n" + html
    }

    private fun applyHtmlFirstMode() {
        val currentUrl = webView.url ?: return
        if (switchXFeedCapture.isChecked && XFeedMediaRules.isXHost(currentUrl)) {
            tvStatus.text = "Turn off X Feed Capture before rewriting the live X feed."
            return
        }

        val script = try {
            assets.open("html-first-browser/content-android.js").bufferedReader().use { it.readText() }
        } catch (error: Exception) {
            tvStatus.text = "HTML First extension asset unavailable: ${error.message}"
            return
        }

        // The original extension runs as a one-shot page action. If general
        // JavaScript is disabled, enable it only long enough to complete the
        // rewrite, then restore the browser's selected policy.
        webView.settings.javaScriptEnabled = true
        webView.evaluateJavascript(script, null)
        tvStatus.text = "HTML First is rewriting this page…"
        checkHtmlFirstCompletion(currentUrl, attemptsRemaining = 200)
    }

    private fun checkHtmlFirstCompletion(expectedUrl: String, attemptsRemaining: Int) {
        if (attemptsRemaining <= 0) {
            applyScriptPolicyForUrl(webView.url)
            tvStatus.text = "HTML First did not report completion. The original page remains available."
            return
        }
        mainHandler.postDelayed({
            if (!::webView.isInitialized || webView.url.isNullOrBlank()) return@postDelayed
            webView.evaluateJavascript(
                "Boolean(window.__htmlFirstBrowserComplete)",
            ) { result ->
                if (result == "true") {
                    webView.evaluateJavascript(
                        "String(window.__htmlFirstBrowserError || '')"
                    ) { errorResult ->
                        applyScriptPolicyForUrl(webView.url)
                        val errorText = errorResult?.trim('"')?.takeIf { it.isNotBlank() && it != "null" }
                        tvStatus.text = if (errorText == null) {
                            "HTML First view applied: $expectedUrl"
                        } else {
                            "HTML First completed with a warning: $errorText"
                        }
                    }
                } else {
                    checkHtmlFirstCompletion(expectedUrl, attemptsRemaining - 1)
                }
            }
        }, 150)
    }

    private fun showDownloadHistory() {
        val combined = buildString {
            append("— X feed —\n")
            append(feedDownloads.historySummary())
            append("\n\n— Batch queue —\n")
            append(batchQueue.historySummary())
        }
        AlertDialog.Builder(this)
            .setTitle("Video Download History")
            .setMessage(combined)
            .setPositiveButton("Close", null)
            .setNeutralButton("Choose storage folder") { _, _ ->
                directoryPicker.launch(feedDownloads.directoryUri() ?: batchQueue.directoryUri())
            }
            .show()
    }

    private fun updateQueueButton() {
        if (!::btnShowQueue.isInitialized) return
        btnShowQueue.text = "Queue (${batchQueue.size()})"
    }

    private fun showBatchQueueDialog() {
        val items = batchQueue.snapshot()
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("Batch video queue")
                .setMessage("Queue is empty.\n\nTurn on “Detect videos”, browse pages with media, or tap Scan page.")
                .setPositiveButton("Close", null)
                .show()
            return
        }
        val labels = items.mapIndexed { index, c ->
            val label = c.title.ifBlank { c.key.substringAfterLast('/').ifBlank { c.key } }
            val kind = if (c.isHls) "HLS" else "file"
            "${index + 1}. [$kind] ${label.take(60)}\n    ${c.pageUrl.take(70)}"
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Batch queue (${items.size})")
            .setItems(labels) { _, which ->
                val chosen = items.getOrNull(which) ?: return@setItems
                AlertDialog.Builder(this)
                    .setTitle("Queued video")
                    .setMessage("URL:\n${chosen.url}\n\nPage:\n${chosen.pageUrl}")
                    .setPositiveButton("Remove from queue") { _, _ ->
                        batchQueue.remove(chosen.key)
                        updateQueueButton()
                    }
                    .setNeutralButton("SaveTheVideo") { _, _ ->
                        openInSaveTheVideo(chosen)
                    }
                    .setNegativeButton("Close", null)
                    .show()
            }
            .setPositiveButton("Download all") { _, _ ->
                if (!batchQueue.hasDirectory()) {
                    tvStatus.text = "Choose a storage folder first."
                    directoryPicker.launch(null)
                } else {
                    batchQueue.startDownloadAll()
                }
            }
            .setNeutralButton("SaveTheVideo…") { _, _ ->
                showSaveTheVideoOptions()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    /**
     * SaveTheVideo.com accepts one page/media URL at a time via ?url=.
     * There is no official batch API; we prefill each link and let the user
     * pick MP4 on the site. Prefer the page URL (what the service expects).
     */
    private fun showSaveTheVideoOptions() {
        val items = batchQueue.snapshot()
        if (items.isEmpty()) {
            AlertDialog.Builder(this)
                .setTitle("SaveTheVideo.com")
                .setMessage(
                    "Queue is empty.\n\nDetect or scan videos first, then send page links to SaveTheVideo.com.\n\n" +
                        "Note: the site processes one link at a time and has no public batch API. " +
                        "Choose MP4 on their download/convert page after Start."
                )
                .setPositiveButton("Close", null)
                .show()
            return
        }
        val message =
            "${items.size} link(s) in queue.\n\n" +
                "SaveTheVideo.com does not support true batch convert. " +
                "This app prefills each URL (MP4 is selected on their site after Start).\n\n" +
                "Prefer page URLs when available."
        AlertDialog.Builder(this)
            .setTitle("Send queue to SaveTheVideo.com")
            .setMessage(message)
            .setPositiveButton("Open next (MP4 flow)") { _, _ ->
                openNextSaveTheVideo()
            }
            .setNeutralButton("Copy all links") { _, _ ->
                copyQueueLinksForSaveTheVideo()
            }
            .setNegativeButton("Share all…") { _, _ ->
                shareQueueLinksForSaveTheVideo()
            }
            .show()
    }

    private fun preferredSaveTheVideoUrl(candidate: BatchVideoQueue.Candidate): String {
        val page = candidate.pageUrl.trim()
        if (page.startsWith("http://") || page.startsWith("https://")) {
            // Prefer a real page URL over a raw CDN media URL when possible
            if (!page.contains("video.twimg.com") && !page.endsWith(".mp4") && !page.endsWith(".m3u8")) {
                return page
            }
        }
        return candidate.url
    }

    private fun buildSaveTheVideoLaunchUrl(sourceUrl: String): String {
        val encoded = Uri.encode(sourceUrl)
        // Documented/observed prefill: /home?url=<encoded>
        return "https://www.savethevideo.com/home?url=$encoded"
    }

    private fun openInSaveTheVideo(candidate: BatchVideoQueue.Candidate) {
        val source = preferredSaveTheVideoUrl(candidate)
        val launch = buildSaveTheVideoLaunchUrl(source)
        try {
            // Load inside our WebView so domain lock can be relaxed only for this host if needed
            val previousLock = lockedRootHost
            lockedRootHost = null
            switchDomainLock.isChecked = false
            etUrl.setText(launch)
            navigateTo(launch)
            lockedRootHost = previousLock
            tvStatus.text =
                "Opened SaveTheVideo.com with prefilled link. Tap Start, then choose MP4 on their page."
        } catch (error: Exception) {
            // Fallback: external browser
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(launch)))
                tvStatus.text = "Opened SaveTheVideo.com externally. Choose MP4 after Start."
            } catch (e2: Exception) {
                tvStatus.text = "Could not open SaveTheVideo.com: ${e2.message}"
            }
        }
    }

    private fun openNextSaveTheVideo() {
        val items = batchQueue.snapshot()
        if (items.isEmpty()) {
            tvStatus.text = "Queue is empty."
            return
        }
        if (saveTheVideoCursor >= items.size) saveTheVideoCursor = 0
        val candidate = items[saveTheVideoCursor]
        saveTheVideoCursor = (saveTheVideoCursor + 1) % items.size
        openInSaveTheVideo(candidate)
        val remaining = if (saveTheVideoCursor == 0) 0 else items.size - saveTheVideoCursor
        tvStatus.text =
            "SaveTheVideo ${saveTheVideoCursor}/${items.size} ready next. " +
                "Choose MP4 on the site, then tap SaveTheVideo again for the next link."
        if (remaining == 0 && items.size > 1) {
            // Cursor wrapped; still fine
        }
    }

    private fun queueLinksText(): String {
        val items = batchQueue.snapshot()
        return buildString {
            appendLine("# Queue links for SaveTheVideo.com (one at a time; pick MP4 on their site)")
            appendLine("# Prefers page URL when available")
            items.forEachIndexed { index, c ->
                val preferred = preferredSaveTheVideoUrl(c)
                appendLine("${index + 1}. $preferred")
                if (c.url != preferred) appendLine("   media: ${c.url}")
            }
        }.trim()
    }

    private fun copyQueueLinksForSaveTheVideo() {
        val text = queueLinksText()
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("SaveTheVideo queue links", text))
        Toast.makeText(this, "Copied ${batchQueue.size()} link(s) to clipboard", Toast.LENGTH_SHORT).show()
        tvStatus.text = "Copied queue links. Paste each into SaveTheVideo.com and choose MP4."
    }

    private fun shareQueueLinksForSaveTheVideo() {
        val text = queueLinksText()
        val share = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Video links for SaveTheVideo.com (MP4)")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(share, "Share queue links"))
        tvStatus.text =
            "Share sheet opened. If SaveTheVideo is installed as a home-screen app, you can share a single link to it."
    }

    private fun scanPageForVideos() {
        if (!webView.settings.javaScriptEnabled) {
            tvStatus.text = "Enable JavaScript (or X capture on X.com) so Scan page can read <video> elements."
            return
        }
        val pageUrl = webView.url ?: etUrl.text.toString()
        webView.evaluateJavascript(PAGE_VIDEO_SCAN_SCRIPT) { raw ->
            try {
                val text = try {
                    JSONTokener(raw).nextValue() as? String ?: raw
                } catch (_: Exception) {
                    raw
                } ?: return@evaluateJavascript
                val arr = JSONArray(text)
                var added = 0
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val mediaUrl = obj.optString("url")
                    val title = obj.optString("title")
                    if (mediaUrl.isNotBlank() && VideoMediaRules.isVideoCandidate(mediaUrl)) {
                        val before = batchQueue.size()
                        batchQueue.enqueue(mediaUrl, pageUrl, title)
                        if (batchQueue.size() > before) added++
                    }
                }
                updateQueueButton()
                tvStatus.text = if (added > 0) {
                    "Scan added $added video(s). Queue now ${batchQueue.size()}."
                } else {
                    "Scan found no new direct video URLs on this page."
                }
            } catch (error: Exception) {
                tvStatus.text = "Scan failed: ${error.message}"
            }
        }
    }

    private fun captureRenderedHtml() {
        tvStatus.text = "Extracting and re-encoding HTML..."
        val currentUrl = webView.url ?: etUrl.text.toString()

        webView.evaluateJavascript("document.documentElement.outerHTML") { rawResult ->
            val rawHtml = try {
                JSONTokener(rawResult).nextValue() as? String ?: rawResult
            } catch (_: Exception) {
                rawResult
            }
            val reencodedHtml = reencodeJsAsHtml(rawHtml, currentUrl)

            val paddingPx = (16 * resources.displayMetrics.density).toInt()
            val container = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(paddingPx, paddingPx / 2, paddingPx, 0)
            }

            val cbReencodeJs = CheckBox(this).apply {
                text = "Re-encode JS into inert HTML + provenance links"
                isChecked = true
            }

            val tvPreview = TextView(this).apply {
                typeface = Typeface.MONOSPACE
                textSize = 12f
                setPadding(0, paddingPx / 2, 0, 0)
            }

            val scrollView = ScrollView(this).apply {
                addView(tvPreview)
            }

            fun showHtml(html: String) {
                tvPreview.text = html
            }
            showHtml(reencodedHtml)

            cbReencodeJs.setOnCheckedChangeListener { _, isChecked ->
                showHtml(if (isChecked) reencodedHtml else rawHtml)
            }

            container.addView(cbReencodeJs)
            container.addView(scrollView)

            val dialog = AlertDialog.Builder(this)
                .setTitle("Captured HTML — $currentUrl")
                .setView(container)
                .setPositiveButton("Copy") { _, _ ->
                    val shown = if (cbReencodeJs.isChecked) reencodedHtml else rawHtml
                    val clipboard =
                        getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Captured HTML", shown))
                    Toast.makeText(this, "Copied captured HTML", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("Share") { _, _ ->
                    val shown = if (cbReencodeJs.isChecked) reencodedHtml else rawHtml
                    val share = Intent(Intent.ACTION_SEND).apply {
                        type = "text/html"
                        putExtra(Intent.EXTRA_SUBJECT, "Captured HTML: $currentUrl")
                        putExtra(Intent.EXTRA_TEXT, shown)
                    }
                    startActivity(Intent.createChooser(share, "Share captured HTML"))
                }
                .setNegativeButton("Close", null)
                .create()
            dialog.show()
        }
    }

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (::webView.isInitialized && webView.canGoBack()) {
                    webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }
}

private val X_FEED_CAPTURE_SCRIPT = """(function(){
      if (window.__nativeXFeedCaptureInstalled) return;
      window.__nativeXFeedCaptureInstalled = true;
      const reported = new WeakSet();
      let scanQueued = false;
      const report = function(video) {
        try {
          const sources = [video.currentSrc, video.src]
            .concat(Array.from(video.querySelectorAll('source')).map(s => s.src));
          const url = sources.find(u => u &&
            /^https:\/\/video\.twimg\.com\//i.test(u) &&
            /\.(?:mp4|m3u8)(?:[?#]|$)/i.test(u));
          if (!url || !window.xFeedCapture || reported.has(video)) return;
          reported.add(video);
          const article = video.closest('article');
          const postLink = article && article.querySelector('a[href*="/status/"]');
          const authorNode = article && article.querySelector('[data-testid="User-Name"]');
          window.xFeedCapture.postMessage(JSON.stringify({
            url:url,
            postUrl:postLink ? postLink.href : location.href,
            author:authorNode ? authorNode.innerText : ''
          }));
        } catch (_) {}
      };
      const scan = function() {
        scanQueued = false;
        document.querySelectorAll('video').forEach(report);
      };
      const scheduleScan = function() {
        if (scanQueued) return;
        scanQueued = true;
        requestAnimationFrame(scan);
      };
      const observer = new MutationObserver(scheduleScan);
      observer.observe(document.documentElement, {
        childList:true, subtree:true, attributes:true,
        attributeFilter:['src']
      });
      window.addEventListener('scroll', scheduleScan, {passive:true});
      document.addEventListener('loadedmetadata', function(event) {
        if (event.target && event.target.tagName === 'VIDEO') report(event.target);
      }, true);
      scheduleScan();
    })();""".trimIndent()

/** One-shot page scan for <video> / <source> HTTPS media URLs. Returns a JSON array string. */
private val PAGE_VIDEO_SCAN_SCRIPT = """
(function() {
  const out = [];
  const seen = new Set();
  const push = function(url, title) {
    if (!url || seen.has(url)) return;
    if (!/^https:\/\//i.test(url)) return;
    if (!/\.(mp4|webm|m4v|mov|mkv|m3u8)(?:[?#]|$)/i.test(url) &&
        !/\/video\//i.test(url)) return;
    seen.add(url);
    out.push({url: url, title: title || ''});
  };
  document.querySelectorAll('video').forEach(function(v) {
    const title = (v.getAttribute('title') || v.getAttribute('aria-label') ||
      (document.querySelector('h1') && document.querySelector('h1').innerText) || '').trim();
    push(v.currentSrc || v.src, title);
    v.querySelectorAll('source').forEach(function(s) { push(s.src, title); });
  });
  document.querySelectorAll('source[src], a[href]').forEach(function(el) {
    const u = el.src || el.href;
    if (u && /\.(mp4|webm|m3u8)(?:[?#]|$)/i.test(u)) push(u, '');
  });
  return JSON.stringify(out);
})();
""".trimIndent()

