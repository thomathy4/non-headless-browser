package com.nonheadless.browser

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.inputmethod.EditorInfo
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceResponse
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors
import com.google.android.material.switchmaterial.SwitchMaterial

class MainActivity : AppCompatActivity() {
    private lateinit var webView: WebView
    private lateinit var etUrl: EditText
    private lateinit var btnBack: Button
    private lateinit var btnForward: Button
    private lateinit var btnGo: Button
    private lateinit var btnLocalWeb: Button
    private lateinit var switchDomainLock: SwitchMaterial
    private lateinit var switchDesktopUa: SwitchMaterial
    private lateinit var progressBar: ProgressBar
    private lateinit var tvStatus: TextView

    private var lockedRootHost: String? = null
    private val localWebStore by lazy { LocalWebStore(java.io.File(filesDir, "local-web")) }
    private var lastHttpUrl = "https://example.com"
    private val browserIo = Executors.newSingleThreadExecutor()
    private var searchResultsActive = false
    private var lastSearchResultCount = 0
    private var mobileUserAgent = ""
    private val desktopUserAgent =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        webView = findViewById(R.id.webView)
        etUrl = findViewById(R.id.etUrl)
        btnBack = findViewById(R.id.btnBack)
        btnForward = findViewById(R.id.btnForward)
        btnGo = findViewById(R.id.btnGo)
        btnLocalWeb = findViewById(R.id.btnLocalWeb)
        switchDomainLock = findViewById(R.id.switchDomainLock)
        switchDesktopUa = findViewById(R.id.switchDesktopUa)
        progressBar = findViewById(R.id.progressBar)
        tvStatus = findViewById(R.id.tvStatus)
        configureWebView()
        bindControls()
        registerBackNavigation()
        etUrl.setText(lastHttpUrl)
        navigateTo(lastHttpUrl)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureWebView() {
        webView.settings.apply {
            mobileUserAgent = userAgentString
            javaScriptEnabled = false
            domStorageEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            safeBrowsingEnabled = true
            builtInZoomControls = true
            displayZoomControls = false
            loadWithOverviewMode = true
            useWideViewPort = true
        }
        webView.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                progressBar.progress = newProgress
                progressBar.visibility = if (newProgress in 1..99) View.VISIBLE else View.GONE
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?): WebResourceResponse? {
                val uri = request?.url ?: return null
                if (uri.scheme.equals("https", true) && uri.host.equals("local.browser.invalid", true)) {
                    return localWebStore.interceptLocalRequest(uri.path ?: "/index.html")
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                val target = request?.url ?: return true
                if (isLocalWebUrl(target)) return false
                if (!request.isForMainFrame) return false
                if (isGoogleSearchUrl(target)) {
                    val query = target.getQueryParameter("q")
                    if (!query.isNullOrBlank()) performGoogleSearch(query)
                    else tvStatus.text = "Google Search URL has no query"
                    return true
                }
                if (searchResultsActive) {
                    // A deliberate result selection is the user's authorization to
                    // leave the Google results page; lock the newly selected site.
                    searchResultsActive = false
                    if (switchDomainLock.isChecked) lockedRootHost = extractNormalizedHost(target)
                    return false
                }
                val scheme = target.scheme?.lowercase()
                val host = extractNormalizedHost(target)
                if ((scheme != "http" && scheme != "https") || host == null) {
                    tvStatus.text = "Blocked unsupported navigation scheme or invalid host"
                    return true
                }
                val root = lockedRootHost
                if (switchDomainLock.isChecked && root != null && !isHostAllowed(host, root)) {
                    tvStatus.text = "Blocked off-domain navigation: " + host
                    Toast.makeText(this@MainActivity, "Domain lock blocked: " + host, Toast.LENGTH_SHORT).show()
                    return true
                }
                return false
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null && isLocalWebUrl(Uri.parse(url))) {
                    tvStatus.text = if (searchResultsActive) "Google Search results | JavaScript not used" else "Opening Local Web..."
                    updateNavButtons()
                    return
                }
                if (url != null && (url.startsWith("https://") || url.startsWith("http://"))) {
                    lastHttpUrl = url
                    etUrl.setText(url)
                    tvStatus.text = "Loading: " + url
                }
                updateNavButtons()
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null && isLocalWebUrl(Uri.parse(url))) {
                    tvStatus.text = if (searchResultsActive) "Google Search | $lastSearchResultCount results | JavaScript not used" else "Local Web | Browser-owned HTML records"
                    updateNavButtons()
                    return
                }
                if (url != null && url != "about:blank") {
                    lastHttpUrl = url
                    etUrl.setText(url)
                    val mode = if (switchDesktopUa.isChecked) "Desktop" else "Mobile"
                    tvStatus.text = "Active (" + mode + " | JavaScript disabled | " +
                        (lockedRootHost ?: "unlocked") + "): " + url
                }
                updateNavButtons()
            }

            override fun onReceivedError(view: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (request?.isForMainFrame == true) {
                    tvStatus.text = "Page load error: " + (error?.description ?: "unknown error")
                }
            }
        }
    }

    private fun bindControls() {
        btnGo.setOnClickListener { navigateTo(etUrl.text.toString()) }
        etUrl.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO || actionId == EditorInfo.IME_ACTION_DONE) {
                navigateTo(etUrl.text.toString())
                true
            } else false
        }
        btnBack.setOnClickListener {
            if (webView.canGoBack()) {
                webView.goBack()
            }
        }
        btnForward.setOnClickListener {
            if (webView.canGoForward()) {
                webView.goForward()
            }
        }
        switchDomainLock.setOnCheckedChangeListener { _, enabled ->
            lockedRootHost = if (enabled) extractNormalizedHost(Uri.parse(lastHttpUrl)) else null
            tvStatus.text = if (enabled) "Domain lock active: " + (lockedRootHost ?: "no valid host")
            else "Domain lock disabled (main-frame navigation)"
        }
        switchDesktopUa.setOnCheckedChangeListener { _, enabled ->
            webView.settings.userAgentString = if (enabled) desktopUserAgent else mobileUserAgent
            tvStatus.text = if (enabled) "Desktop User-Agent" else "Mobile User-Agent"
            reloadCurrentPage()
        }
        btnLocalWeb.setOnClickListener { openLocalWeb() }
    }

    private fun reloadCurrentPage() {
        val current = webView.url
        if (current != null) webView.reload()
    }

    private fun normalizeUrl(raw: String): String? {
        val input = raw.trim()
        if (input.isEmpty()) return null
        val localHost = isLocalDevelopmentAddress(input)
        val url = when {
            input.startsWith("https://", true) || input.startsWith("http://", true) -> input
            localHost -> "http://" + input
            else -> "https://" + input
        }
        val uri = Uri.parse(url)
        val scheme = uri.scheme?.lowercase()
        if ((scheme != "http" && scheme != "https") || extractNormalizedHost(uri) == null) return null
        return url
    }

    private fun isLocalDevelopmentAddress(input: String): Boolean {
        val rawHost = Uri.parse("http://" + input).host?.lowercase() ?: return false
        val host = rawHost.removePrefix("[").removeSuffix("]")
        if (host == "::1" || host == "localhost" || host.endsWith(".localhost")) return true
        val octets = host.split(".")
        if (octets.size != 4) return false
        val values = octets.map { it.toIntOrNull() ?: return false }
        if (values.any { it !in 0..255 }) return false
        val first = values[0]
        val second = values[1]
        return first == 10 || first == 127 ||
            (first == 192 && second == 168) ||
            (first == 172 && second in 16..31)
    }

    private fun navigateTo(raw: String) {
        val input = raw.trim()
        if (input.isEmpty()) {
            Toast.makeText(this, "Enter a search query or HTTP(S) URL", Toast.LENGTH_SHORT).show()
            return
        }
        if (isSearchQuery(input)) {
            performGoogleSearch(input)
            return
        }
        val url = normalizeUrl(input)
        if (url == null) {
            Toast.makeText(this, "Enter a valid HTTP or HTTPS URL", Toast.LENGTH_SHORT).show()
            return
        }
        val parsed = Uri.parse(url)
        if (isGoogleSearchUrl(parsed)) {
            val query = parsed.getQueryParameter("q")
            if (!query.isNullOrBlank()) performGoogleSearch(query)
            else tvStatus.text = "Google Search URL has no query"
            return
        }
        val host = extractNormalizedHost(parsed) ?: return
        if (switchDomainLock.isChecked) lockedRootHost = host
        lastHttpUrl = url
        etUrl.setText(url)
        webView.loadUrl(url)
    }


    private fun isSearchQuery(input: String): Boolean {
        if (input.contains("://") || input.startsWith("www.", ignoreCase = true)) return false
        if (input.any { it.isWhitespace() }) return true
        if (input.startsWith("localhost", ignoreCase = true) || input.startsWith("[")) return false
        if (input.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}(:\\d+)?"))) return false
        return !input.contains('.')
    }

    private fun isGoogleSearchUrl(uri: Uri): Boolean {
        val host = uri.host?.lowercase() ?: return false
        return (host == "google.com" || host == "www.google.com") &&
            uri.path.equals("/search", ignoreCase = true)
    }

    private fun performGoogleSearch(query: String) {
        val normalized = query.trim()
        if (normalized.isEmpty()) return
        val searchUrl = GoogleSearchAdapter().searchUri(normalized).toASCIIString()
        val requestUserAgent = webView.settings.userAgentString.ifBlank { mobileUserAgent }
        lastHttpUrl = searchUrl
        etUrl.setText(searchUrl)
        progressBar.isIndeterminate = true
        progressBar.visibility = View.VISIBLE
        tvStatus.text = "Searching Google using browser-owned HTTP; JavaScript remains disabled"

        browserIo.execute {
            try {
                val workflow = GoogleSearchWorkflow(
                    fetch = { url -> BrowserHttpClient(userAgent = requestUserAgent).get(url) },
                    localWebStore = localWebStore
                )
                val outcome = workflow.search(normalized)
                val root = File(filesDir, "local-web").canonicalFile
                val target = outcome.savedRepresentation.file.canonicalFile
                require(target.path.startsWith(root.path + File.separator)) {
                    "Generated search page is outside Local Web storage"
                }
                val relative = target.relativeTo(root).invariantSeparatorsPath
                val localUrl = Uri.Builder()
                    .scheme("https")
                    .authority("local.browser.invalid")
                    .encodedPath("/$relative")
                    .build()
                    .toString()

                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    searchResultsActive = true
                    lastSearchResultCount = outcome.results.size
                    webView.loadUrl(localUrl)
                    tvStatus.text = "Google Search | ${outcome.results.size} results | original response preserved | JavaScript not used"
                }
            } catch (error: Exception) {
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    progressBar.isIndeterminate = false
                    progressBar.visibility = View.GONE
                    searchResultsActive = false
                    tvStatus.text = "Google Search failed: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }
    }

    private fun extractNormalizedHost(uri: Uri?): String? {
        val host = uri?.host?.lowercase() ?: return null
        return if (host.startsWith("www.")) host.removePrefix("www.") else host
    }

    private fun isHostAllowed(host: String, root: String): Boolean =
        host == root || host.endsWith("." + root)

    private fun updateNavButtons() {
        btnBack.isEnabled = webView.canGoBack()
        btnForward.isEnabled = webView.canGoForward()
    }

    private fun openLocalWeb() {
        tvStatus.text = "Opening Local Web..."
        webView.loadUrl("https://local.browser.invalid/index.html")
    }

    private fun isLocalWebUrl(uri: Uri): Boolean =
        uri.scheme.equals("https", true) && uri.host.equals("local.browser.invalid", true)

    private fun registerBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (webView.canGoBack()) {
                        webView.goBack()
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })
    }

    override fun onDestroy() {
        webView.stopLoading()
        webView.destroy()
        browserIo.shutdownNow()
        super.onDestroy()
    }
}
