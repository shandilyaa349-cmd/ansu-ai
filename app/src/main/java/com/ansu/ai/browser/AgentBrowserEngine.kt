package com.ansu.ai.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import android.webkit.ConsoleMessage
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.ansu.ai.core.model.BrowserController
import com.ansu.ai.core.model.BrowserElement
import com.ansu.ai.core.model.BrowserState
import com.ansu.ai.core.model.ResearchResult
import com.ansu.ai.core.model.ToolExecutionResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.lang.ref.WeakReference
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/**
 * Shared live WebView engine implementing [BrowserController].
 * Both the interactive Browser tab and the autonomous AI agent drive the exact same
 * attached [WebView]. When no [WebView] is attached yet, navigation queues cleanly and
 * performs a read-only OkHttp fetch so headless agent browsing still works.
 */
class AgentBrowserEngine(
    private val context: Context,
    private val httpClient: OkHttpClient = defaultHttpClient()
) : BrowserController {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    private val _state = MutableStateFlow(BrowserState())
    override val state: StateFlow<BrowserState> = _state.asStateFlow()

    private val _loadProgress = MutableStateFlow(0)
    val loadProgress: StateFlow<Int> = _loadProgress.asStateFlow()

    @Volatile
    private var webViewRef: WeakReference<WebView>? = null

    @Volatile
    private var pendingUrl: String? = null

    @Volatile
    private var activeLoadDeferred: CompletableDeferred<Boolean>? = null

    val isWebViewAttached: Boolean
        get() = webViewRef?.get() != null

    /**
     * Attaches the live Android [WebView] shared by the Browser UI and the AI agent.
     */
    @SuppressLint("SetJavaScriptEnabled")
    fun attachWebView(webView: WebView) {
        val current = webViewRef?.get()
        if (current === webView) return

        webViewRef = WeakReference(webView)
        configureWebView(webView)

        val queued = pendingUrl
        if (!queued.isNullOrBlank()) {
            pendingUrl = null
            webView.post { webView.loadUrl(queued) }
        } else {
            val existingUrl = _state.value.url
            if (existingUrl.isNotBlank() && webView.url.isNullOrBlank()) {
                webView.post { webView.loadUrl(existingUrl) }
            }
        }
    }

    /**
     * Detaches the [WebView] cleanly when the Browser tab leaves composition.
     */
    fun detachWebView() {
        completePendingLoad(false)
        webViewRef = null
    }

    fun clearConsoleLogs() {
        _state.update { it.copy(consoleLogs = emptyList()) }
    }

    @SuppressLint("SetJavaScriptEnabled")
    @Suppress("DEPRECATION")
    private fun configureWebView(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            loadWithOverviewMode = true
            useWideViewPort = true
            builtInZoomControls = true
            displayZoomControls = false
            allowFileAccess = false
            allowContentAccess = true
            allowFileAccessFromFileURLs = false
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val scheme = request?.url?.scheme?.lowercase().orEmpty()
                return scheme !in ALLOWED_SCHEMES
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                _loadProgress.value = 10
                _state.update {
                    it.copy(
                        url = url.orEmpty(),
                        isLoading = true,
                        canGoBack = view?.canGoBack() ?: false,
                        canGoForward = view?.canGoForward() ?: false,
                        error = null
                    )
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                _loadProgress.value = 100
                _state.update {
                    it.copy(
                        url = url ?: view?.url.orEmpty(),
                        title = view?.title?.takeIf { t -> t.isNotBlank() } ?: it.title,
                        isLoading = false,
                        canGoBack = view?.canGoBack() ?: false,
                        canGoForward = view?.canGoForward() ?: false
                    )
                }
                completePendingLoad(true)
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (request?.isForMainFrame == true) {
                    val description = error?.description?.toString().orEmpty().ifBlank { "Page load failed" }
                    _loadProgress.value = 100
                    _state.update {
                        it.copy(
                            isLoading = false,
                            error = description,
                            canGoBack = view?.canGoBack() ?: false,
                            canGoForward = view?.canGoForward() ?: false
                        )
                    }
                    completePendingLoad(false)
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (request?.isForMainFrame == true) {
                    val code = errorResponse?.statusCode ?: return
                    if (code >= 400) {
                        _state.update {
                            it.copy(error = "HTTP $code: ${errorResponse.reasonPhrase.orEmpty()}".trim())
                        }
                    }
                }
            }
        }

        webView.webChromeClient = object : WebChromeClient() {
            override fun onReceivedTitle(view: WebView?, title: String?) {
                if (!title.isNullOrBlank()) {
                    _state.update { it.copy(title = title) }
                }
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                _loadProgress.value = newProgress.coerceIn(0, 100)
                _state.update {
                    it.copy(
                        isLoading = newProgress < 100,
                        canGoBack = view?.canGoBack() ?: it.canGoBack,
                        canGoForward = view?.canGoForward() ?: it.canGoForward
                    )
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                consoleMessage ?: return false
                val level = consoleMessage.messageLevel()?.name ?: "LOG"
                val line = consoleMessage.lineNumber()
                val entry = "[$level] ${consoleMessage.message()} (line $line)"
                _state.update { current ->
                    val updated = (current.consoleLogs + entry).takeLast(MAX_CONSOLE_LOGS)
                    current.copy(consoleLogs = updated)
                }
                return true
            }
        }
    }

    override suspend fun navigate(url: String): BrowserState {
        val target = normalizeUrl(url)
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }

        if (webView == null) {
            pendingUrl = target
            _state.update { it.copy(url = target, isLoading = true, error = null) }
            if (target.startsWith("http://") || target.startsWith("https://")) {
                val headless = fetchHeadlessPage(target, maxChars = 8000)
                _state.update {
                    it.copy(
                        url = target,
                        title = headless.title.ifBlank { it.title },
                        pageText = headless.text,
                        isLoading = false,
                        error = headless.error
                    )
                }
            } else {
                _state.update { it.copy(isLoading = false) }
            }
            return _state.value
        }

        val deferred = beginLoadWait()
        withContext(Dispatchers.Main.immediate) {
            _state.update { it.copy(url = target, isLoading = true, error = null) }
            webView.loadUrl(target)
        }
        withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS) { deferred.await() }
        return extractPage(maxChars = 8000)
    }

    override suspend fun searchWeb(query: String): BrowserState {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return _state.value
        val encoded = URLEncoder.encode(trimmed, "UTF-8")
        return navigate("https://duckduckgo.com/?q=$encoded")
    }

    override suspend fun goBack(): BrowserState {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return _state.value.copy(error = "Browser WebView is not attached yet.")
        val deferred = beginLoadWait()
        val navigated = withContext(Dispatchers.Main.immediate) {
            if (webView.canGoBack()) {
                webView.goBack()
                true
            } else {
                false
            }
        }
        if (navigated) {
            withTimeoutOrNull(NAVIGATION_TIMEOUT_MS) { deferred.await() }
            return extractPage()
        }
        completePendingLoad(false)
        return syncMetaFromWebView()
    }

    override suspend fun goForward(): BrowserState {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return _state.value.copy(error = "Browser WebView is not attached yet.")
        val deferred = beginLoadWait()
        val navigated = withContext(Dispatchers.Main.immediate) {
            if (webView.canGoForward()) {
                webView.goForward()
                true
            } else {
                false
            }
        }
        if (navigated) {
            withTimeoutOrNull(NAVIGATION_TIMEOUT_MS) { deferred.await() }
            return extractPage()
        }
        completePendingLoad(false)
        return syncMetaFromWebView()
    }

    override suspend fun reload(): BrowserState {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return _state.value.url.takeIf { it.isNotBlank() }?.let { navigate(it) }
                ?: _state.value.copy(error = "Browser WebView is not attached yet.")
        val deferred = beginLoadWait()
        withContext(Dispatchers.Main.immediate) {
            webView.reload()
        }
        withTimeoutOrNull(PAGE_LOAD_TIMEOUT_MS) { deferred.await() }
        return extractPage()
    }

    override suspend fun extractPage(maxChars: Int): BrowserState {
        val cappedChars = maxChars.coerceIn(256, 30_000)
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }

        if (webView == null) {
            val currentUrl = _state.value.url
            if (currentUrl.startsWith("http://") || currentUrl.startsWith("https://")) {
                val headless = fetchHeadlessPage(currentUrl, cappedChars)
                _state.update {
                    it.copy(
                        title = headless.title.ifBlank { it.title },
                        pageText = headless.text,
                        error = headless.error
                    )
                }
            }
            return _state.value
        }

        val script = buildExtractPageScript(cappedChars)
        val raw = evalJsRaw(webView, script)
        val decoded = decodeJsResult(raw)

        if (decoded.isNotBlank()) {
            runCatching {
                val root = json.parseToJsonElement(decoded).jsonObject
                val pageUrl = root["url"]?.jsonPrimitive?.content.orEmpty()
                val pageTitle = root["title"]?.jsonPrimitive?.content.orEmpty()
                val pageText = root["text"]?.jsonPrimitive?.content.orEmpty()
                val elements = root["elements"]?.jsonArray?.mapNotNull { elem ->
                    runCatching {
                        val obj = elem.jsonObject
                        BrowserElement(
                            index = obj["index"]?.jsonPrimitive?.intOrNull ?: return@runCatching null,
                            tag = obj["tag"]?.jsonPrimitive?.content.orEmpty(),
                            type = obj["type"]?.jsonPrimitive?.content.orEmpty(),
                            text = obj["text"]?.jsonPrimitive?.content.orEmpty(),
                            href = obj["href"]?.jsonPrimitive?.content.orEmpty(),
                            placeholder = obj["placeholder"]?.jsonPrimitive?.content.orEmpty(),
                            selector = obj["selector"]?.jsonPrimitive?.content.orEmpty()
                        )
                    }.getOrNull()
                }.orEmpty()

                val navMeta = withContext(Dispatchers.Main.immediate) {
                    Triple(webView.canGoBack(), webView.canGoForward(), webView.url.orEmpty())
                }
                _state.update {
                    it.copy(
                        url = pageUrl.ifBlank { navMeta.third.ifBlank { it.url } },
                        title = pageTitle.ifBlank { it.title },
                        canGoBack = navMeta.first,
                        canGoForward = navMeta.second,
                        elements = elements,
                        pageText = pageText,
                        error = null
                    )
                }
            }.onFailure { err ->
                _state.update { it.copy(error = "Failed to parse page DOM: ${err.message}") }
            }
        } else {
            syncMetaFromWebView()
        }
        return _state.value
    }

    override suspend fun clickElement(index: Int): ToolExecutionResult {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return ToolExecutionResult(
                callId = "browser_click_$index",
                toolName = "browser_click",
                success = false,
                error = "Browser tab is not open yet. Navigate or open the Browser tab first."
            )

        val script = """
            (function() {
              var el = document.querySelector('[data-ansu-idx="$index"]');
              if (!el) return JSON.stringify({ ok: false, error: 'Element #$index not found. Call browser_read_page first.' });
              el.scrollIntoView({ behavior: 'auto', block: 'center' });
              if (typeof el.focus === 'function') el.focus();
              el.click();
              var label = (el.innerText || el.value || el.getAttribute('aria-label') || el.tagName || '').trim().slice(0, 80);
              return JSON.stringify({ ok: true, tag: el.tagName.toLowerCase(), label: label });
            })();
        """.trimIndent()

        val decoded = decodeJsResult(evalJsRaw(webView, script))
        return runCatching {
            val obj = json.parseToJsonElement(decoded).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
            if (ok) {
                delay(300)
                syncMetaFromWebView()
                val label = obj["label"]?.jsonPrimitive?.content.orEmpty()
                val tag = obj["tag"]?.jsonPrimitive?.content.orEmpty()
                ToolExecutionResult(
                    callId = "browser_click_$index",
                    toolName = "browser_click",
                    success = true,
                    output = "Clicked <$tag> #$index${if (label.isNotBlank()) " ($label)" else ""}"
                )
            } else {
                ToolExecutionResult(
                    callId = "browser_click_$index",
                    toolName = "browser_click",
                    success = false,
                    error = obj["error"]?.jsonPrimitive?.content ?: "Could not click element #$index"
                )
            }
        }.getOrElse {
            ToolExecutionResult(
                callId = "browser_click_$index",
                toolName = "browser_click",
                success = false,
                error = "Click failed: ${decoded.ifBlank { it.message ?: "unknown error" }}"
            )
        }
    }

    override suspend fun fillElement(index: Int, text: String, submit: Boolean): ToolExecutionResult {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return ToolExecutionResult(
                callId = "browser_type_$index",
                toolName = "browser_type",
                success = false,
                error = "Browser tab is not open yet. Navigate or open the Browser tab first."
            )

        val quotedText = JsonPrimitive(text).toString()
        val script = """
            (function() {
              var el = document.querySelector('[data-ansu-idx="$index"]');
              if (!el) return JSON.stringify({ ok: false, error: 'Element #$index not found. Call browser_read_page first.' });
              el.scrollIntoView({ behavior: 'auto', block: 'center' });
              if (typeof el.focus === 'function') el.focus();
              var val = $quotedText;
              var proto = el.tagName === 'TEXTAREA'
                ? window.HTMLTextAreaElement.prototype
                : window.HTMLInputElement.prototype;
              var setter = proto && Object.getOwnPropertyDescriptor(proto, 'value');
              if (setter && setter.set && (el.tagName === 'INPUT' || el.tagName === 'TEXTAREA')) {
                setter.set.call(el, val);
              } else if (el.isContentEditable) {
                el.innerText = val;
              } else {
                el.value = val;
              }
              el.dispatchEvent(new Event('input', { bubbles: true }));
              el.dispatchEvent(new Event('change', { bubbles: true }));
              if ($submit) {
                if (el.form && typeof el.form.requestSubmit === 'function') {
                  el.form.requestSubmit();
                } else if (el.form) {
                  el.form.submit();
                } else {
                  el.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                  el.dispatchEvent(new KeyboardEvent('keyup', { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
                }
              }
              return JSON.stringify({ ok: true, submitted: $submit });
            })();
        """.trimIndent()

        val decoded = decodeJsResult(evalJsRaw(webView, script))
        return runCatching {
            val obj = json.parseToJsonElement(decoded).jsonObject
            val ok = obj["ok"]?.jsonPrimitive?.booleanOrNull == true
            if (ok) {
                if (submit) {
                    delay(450)
                    syncMetaFromWebView()
                }
                ToolExecutionResult(
                    callId = "browser_type_$index",
                    toolName = "browser_type",
                    success = true,
                    output = "Filled element #$index${if (submit) " and submitted" else ""}."
                )
            } else {
                ToolExecutionResult(
                    callId = "browser_type_$index",
                    toolName = "browser_type",
                    success = false,
                    error = obj["error"]?.jsonPrimitive?.content ?: "Could not fill element #$index"
                )
            }
        }.getOrElse {
            ToolExecutionResult(
                callId = "browser_type_$index",
                toolName = "browser_type",
                success = false,
                error = "Fill failed: ${decoded.ifBlank { it.message ?: "unknown error" }}"
            )
        }
    }

    override suspend fun scrollPage(direction: String, amount: Int): ToolExecutionResult {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return ToolExecutionResult(
                callId = "browser_scroll",
                toolName = "browser_scroll",
                success = false,
                error = "Browser tab is not open yet."
            )

        val delta = amount.coerceIn(100, 4000)
        val dir = direction.trim().lowercase()
        val script = when (dir) {
            "up" -> "(function(){ window.scrollBy({top: -$delta, behavior: 'auto'}); return Math.round(window.scrollY); })();"
            "top" -> "(function(){ window.scrollTo(0, 0); return 0; })();"
            "bottom" -> "(function(){ window.scrollTo(0, document.documentElement.scrollHeight || document.body.scrollHeight); return Math.round(window.scrollY); })();"
            else -> "(function(){ window.scrollBy({top: $delta, behavior: 'auto'}); return Math.round(window.scrollY); })();"
        }

        val y = decodeJsResult(evalJsRaw(webView, script))
        return ToolExecutionResult(
            callId = "browser_scroll",
            toolName = "browser_scroll",
            success = true,
            output = "Scrolled $dir (scrollY=$y)."
        )
    }

    override suspend fun evaluateJs(script: String): ToolExecutionResult {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return ToolExecutionResult(
                callId = "browser_eval",
                toolName = "browser_eval",
                success = false,
                error = "Browser tab is not open yet."
            )

        val raw = evalJsRaw(webView, script)
        val decoded = decodeJsResult(raw)
        return ToolExecutionResult(
            callId = "browser_eval",
            toolName = "browser_eval",
            success = true,
            output = decoded.take(MAX_JS_OUTPUT_CHARS)
        )
    }

    /**
     * Captures the currently attached WebView as a scaled JPEG (<= 720px wide, quality 65)
     * encoded as Base64 NO_WRAP for vision-capable AI agents.
     */
    suspend fun captureScreenshotBase64(): String? = withContext(Dispatchers.Main.immediate) {
        val webView = webViewRef?.get() ?: return@withContext null
        val w = webView.width
        val h = webView.height
        if (w <= 0 || h <= 0) return@withContext null

        var bitmap: Bitmap? = null
        try {
            val scale = if (w > MAX_SCREENSHOT_WIDTH) MAX_SCREENSHOT_WIDTH.toFloat() / w else 1f
            val targetW = (w * scale).roundToInt().coerceAtLeast(1)
            val targetH = (h * scale).roundToInt().coerceAtLeast(1)

            bitmap = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bitmap)
            canvas.scale(scale, scale)
            webView.draw(canvas)

            val output = ByteArrayOutputStream()
            bitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, output)
            Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
        } catch (_: Throwable) {
            null
        } finally {
            bitmap?.recycle()
        }
    }

    /**
     * Read-only headless OkHttp fetch fallback when the live Browser WebView is not attached.
     */
    suspend fun fetchPageText(url: String, maxChars: Int = 8000): String {
        val normalized = normalizeUrl(url)
        if (!normalized.startsWith("http://") && !normalized.startsWith("https://")) {
            return ""
        }
        return fetchHeadlessPage(normalized, maxChars).text
    }

    /**
     * Zero-API-key web research using DuckDuckGo HTML search endpoint.
     * Parses result titles, decoded destination URLs, and snippets cleanly over Wi-Fi/mobile data.
     */
    suspend fun researchWeb(query: String, maxResults: Int = 5): List<ResearchResult> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@withContext emptyList()
            val limit = maxResults.coerceIn(1, 15)
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            val searchUrl = "https://html.duckduckgo.com/html/?q=$encoded"
            val request = Request.Builder()
                .url(searchUrl)
                .header("User-Agent", HEADLESS_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml")
                .header("Accept-Language", "en-IN,hi-IN;q=0.9,en-US;q=0.8,en;q=0.7")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw java.io.IOException("Web research request failed (HTTP ${response.code}).")
                }
                val html = response.body?.string().orEmpty()
                if (html.contains("anomaly-modal", ignoreCase = true) ||
                    html.contains("bots use DuckDuckGo", ignoreCase = true)
                ) {
                    throw java.io.IOException("Search provider temporarily requested human verification.")
                }
                parseDuckDuckGoResults(html, limit)
            }
        }

    private suspend fun fetchHeadlessPage(url: String, maxChars: Int): HeadlessFetchResult =
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", HEADLESS_USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,text/plain;q=0.9,*/*;q=0.5")
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext HeadlessFetchResult(
                            title = "",
                            text = "",
                            error = "HTTP ${response.code}: ${response.message}"
                        )
                    }
                    val body = response.body?.string().orEmpty()
                    val title = TITLE_REGEX.find(body)?.groupValues?.getOrNull(1)
                        ?.let(::decodeBasicEntities)?.trim().orEmpty()
                    val stripped = stripHtmlToText(body).take(maxChars)
                    HeadlessFetchResult(title = title, text = stripped, error = null)
                }
            } catch (e: Exception) {
                HeadlessFetchResult(title = "", text = "", error = e.message ?: "Network fetch failed")
            }
        }

    private suspend fun evalJsRaw(webView: WebView, script: String): String? =
        withTimeoutOrNull(JS_EVAL_TIMEOUT_MS) {
            withContext(Dispatchers.Main.immediate) {
                suspendCancellableCoroutine { cont ->
                    try {
                        webView.evaluateJavascript(script) { value ->
                            if (cont.isActive) cont.resume(value)
                        }
                    } catch (_: Throwable) {
                        if (cont.isActive) cont.resume(null)
                    }
                }
            }
        }

    private suspend fun syncMetaFromWebView(): BrowserState {
        val webView = withContext(Dispatchers.Main.immediate) { webViewRef?.get() }
            ?: return _state.value
        val (url, title, canBack, canForward) = withContext(Dispatchers.Main.immediate) {
            Quad(
                webView.url.orEmpty(),
                webView.title.orEmpty(),
                webView.canGoBack(),
                webView.canGoForward()
            )
        }
        _state.update {
            it.copy(
                url = url.ifBlank { it.url },
                title = title.ifBlank { it.title },
                canGoBack = canBack,
                canGoForward = canForward
            )
        }
        return _state.value
    }

    private fun beginLoadWait(): CompletableDeferred<Boolean> {
        activeLoadDeferred?.takeUnless { it.isCompleted }?.complete(false)
        return CompletableDeferred<Boolean>().also { activeLoadDeferred = it }
    }

    private fun completePendingLoad(success: Boolean) {
        activeLoadDeferred?.takeUnless { it.isCompleted }?.complete(success)
    }

    private fun decodeJsResult(raw: String?): String {
        if (raw == null || raw == "null") return ""
        return runCatching {
            val elem = json.parseToJsonElement(raw)
            if (elem is JsonPrimitive) elem.content else elem.toString()
        }.getOrElse {
            raw.trim('"')
        }
    }

    private fun buildExtractPageScript(maxChars: Int): String = """
        (function() {
          var prev = document.querySelectorAll('[data-ansu-idx]');
          for (var p = 0; p < prev.length; p++) prev[p].removeAttribute('data-ansu-idx');

          function isVisible(el) {
            var style = window.getComputedStyle(el);
            if (!style || style.display === 'none' || style.visibility === 'hidden' || parseFloat(style.opacity || '1') === 0) {
              return false;
            }
            var r = el.getBoundingClientRect();
            return r.width > 1 && r.height > 1;
          }

          function makeSelector(el) {
            if (el.id) return '#' + el.id;
            var tag = el.tagName.toLowerCase();
            var name = el.getAttribute('name');
            if (name) return tag + '[name="' + name + '"]';
            var cls = (typeof el.className === 'string' && el.className.trim())
              ? '.' + el.className.trim().split(/\s+/).slice(0, 2).join('.')
              : '';
            return tag + cls;
          }

          var candidates = document.querySelectorAll('a[href], button, input:not([type="hidden"]), textarea, select, [role="button"], [role="link"]');
          var elements = [];
          for (var i = 0; i < candidates.length && elements.length < $MAX_ELEMENTS; i++) {
            var el = candidates[i];
            if (!isVisible(el)) continue;
            var idx = elements.length;
            el.setAttribute('data-ansu-idx', String(idx));
            var text = (el.innerText || el.value || el.getAttribute('aria-label') || el.getAttribute('title') || '').replace(/\s+/g, ' ').trim().slice(0, 100);
            elements.push({
              index: idx,
              tag: el.tagName.toLowerCase(),
              type: (el.getAttribute('type') || '').toLowerCase(),
              text: text,
              href: (el.getAttribute('href') || '').slice(0, 200),
              placeholder: (el.getAttribute('placeholder') || '').slice(0, 80),
              selector: makeSelector(el)
            });
          }

          var rawText = (document.body && document.body.innerText) ? document.body.innerText : '';
          var cleanText = rawText.replace(/\n{3,}/g, '\n\n').replace(/[ \t]{2,}/g, ' ').trim().slice(0, $maxChars);

          return JSON.stringify({
            url: location.href || '',
            title: document.title || '',
            text: cleanText,
            elements: elements
          });
        })();
    """.trimIndent()

    private fun stripHtmlToText(html: String): String {
        val noScripts = html
            .replace(SCRIPT_STRIP_REGEX, " ")
            .replace(STYLE_STRIP_REGEX, " ")
            .replace(COMMENT_STRIP_REGEX, " ")
        val noTags = TAG_STRIP_REGEX.replace(noScripts, "\n")
        return decodeBasicEntities(noTags)
            .lines()
            .map { it.trim().replace(Regex("[ \t]+"), " ") }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
    }

    private fun decodeBasicEntities(text: String): String = text
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&#x27;", "'")

    private data class HeadlessFetchResult(
        val title: String,
        val text: String,
        val error: String?
    )

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    companion object {
        private const val MAX_ELEMENTS = 60
        private const val MAX_CONSOLE_LOGS = 100
        private const val MAX_SCREENSHOT_WIDTH = 720
        private const val SCREENSHOT_JPEG_QUALITY = 65
        private const val MAX_JS_OUTPUT_CHARS = 8_000
        private const val PAGE_LOAD_TIMEOUT_MS = 15_000L
        private const val NAVIGATION_TIMEOUT_MS = 10_000L
        private const val JS_EVAL_TIMEOUT_MS = 10_000L
        private const val HEADLESS_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36 AnsuAI/1.0"

        private val ALLOWED_SCHEMES = setOf("http", "https", "about", "data")
        private val HOST_REGEX = Regex("""^(localhost|\d{1,3}(\.\d{1,3}){3}|[a-zA-Z0-9-]+(\.[a-zA-Z0-9-]+)+)(:\d+)?(/.*)?$""")
        private val TITLE_REGEX = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val SCRIPT_STRIP_REGEX = Regex("""<(script|noscript)\b[^>]*>.*?</\1>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val STYLE_STRIP_REGEX = Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        private val COMMENT_STRIP_REGEX = Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL)
        private val TAG_STRIP_REGEX = Regex("""<[^>]+>""")
        private val DDG_ANCHOR_REGEX = Regex(
            """<a\b([^>]*\bclass="[^"]*\bresult__a\b[^"]*"[^>]*)>(.*?)</a>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val DDG_SNIPPET_REGEX = Regex(
            """<(?:a|div|span)\b[^>]*\bclass="[^"]*\bresult__snippet\b[^"]*"[^>]*>(.*?)</(?:a|div|span)>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        )
        private val HREF_ATTR_REGEX = Regex("""\bhref\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
        private val UDDG_PARAM_REGEX = Regex("""[?&]uddg=([^&]+)""")
        private val NUMERIC_ENTITY_REGEX = Regex("""&#(\d+);""")

        /**
         * Parses DuckDuckGo HTML search results into clean [ResearchResult] items,
         * decoding `uddg=` redirect URLs and basic HTML entities.
         */
        fun parseDuckDuckGoResults(html: String, maxResults: Int = 5): List<ResearchResult> {
            val limit = maxResults.coerceIn(1, 20)
            val anchorMatches = DDG_ANCHOR_REGEX.findAll(html).toList()
            if (anchorMatches.isEmpty()) return emptyList()

            val results = mutableListOf<ResearchResult>()
            for (i in anchorMatches.indices) {
                if (results.size >= limit) break
                val match = anchorMatches[i]
                val attrs = match.groupValues[1]
                val rawTitle = match.groupValues[2]

                val hrefMatch = HREF_ATTR_REGEX.find(attrs) ?: continue
                val rawHref = (hrefMatch.groupValues[1].ifEmpty { hrefMatch.groupValues[2] })
                    .replace("&amp;", "&")
                    .trim()
                val resolvedUrl = resolveDuckDuckGoUrl(rawHref) ?: continue

                val title = cleanSnippetText(rawTitle)
                if (title.isBlank()) continue

                val sliceStart = match.range.last + 1
                val sliceEnd = if (i + 1 < anchorMatches.size) anchorMatches[i + 1].range.first else html.length
                val snippetHtml = if (sliceStart < sliceEnd) {
                    DDG_SNIPPET_REGEX.find(html.substring(sliceStart, sliceEnd))?.groupValues?.getOrNull(1).orEmpty()
                } else {
                    ""
                }
                val snippet = cleanSnippetText(snippetHtml).take(320)

                results.add(ResearchResult(title = title, url = resolvedUrl, snippet = snippet))
            }
            return results
        }

        private fun resolveDuckDuckGoUrl(rawHref: String): String? {
            if (rawHref.isBlank() || rawHref.startsWith("javascript:", ignoreCase = true)) return null
            if (rawHref.contains("duckduckgo.com/y.js", ignoreCase = true)) return null

            val uddgEncoded = UDDG_PARAM_REGEX.find(rawHref)?.groupValues?.getOrNull(1)
            val decoded = if (uddgEncoded != null) {
                runCatching { URLDecoder.decode(uddgEncoded, "UTF-8") }.getOrDefault(uddgEncoded)
            } else if (rawHref.startsWith("//")) {
                "https:$rawHref"
            } else {
                rawHref
            }

            return decoded.takeIf { it.startsWith("http://") || it.startsWith("https://") }
        }

        private fun cleanSnippetText(rawHtml: String): String {
            val noTags = TAG_STRIP_REGEX.replace(rawHtml, "")
            val decodedBasic = noTags
                .replace("&nbsp;", " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&#x27;", "'")
            val decodedNum = NUMERIC_ENTITY_REGEX.replace(decodedBasic) { m ->
                m.groupValues[1].toIntOrNull()?.toChar()?.toString() ?: m.value
            }
            return decodedNum.replace(Regex("\\s+"), " ").trim()
        }

        fun normalizeUrl(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return "about:blank"
            val lower = trimmed.lowercase()
            if (lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower.startsWith("about:") ||
                lower.startsWith("data:")
            ) {
                return trimmed
            }
            if (!trimmed.contains(' ') && HOST_REGEX.matches(trimmed)) {
                val scheme = if (lower.startsWith("localhost") || lower.startsWith("127.0.0.1")) {
                    "http://"
                } else {
                    "https://"
                }
                return scheme + trimmed
            }
            val encoded = URLEncoder.encode(trimmed, "UTF-8")
            return "https://duckduckgo.com/?q=$encoded"
        }

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .followRedirects(true)
            .build()
    }
}
