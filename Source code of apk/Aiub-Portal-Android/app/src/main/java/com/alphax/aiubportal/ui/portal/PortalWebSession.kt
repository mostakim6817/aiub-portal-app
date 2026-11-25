package com.alphax.aiubportal.ui.portal

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.alphax.aiubportal.core.model.NoticeEntry
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.components.emitHapticPulse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream

/**
 * Exposed to portal pages as `window.AiubAndroidBridge`.
 * Bridges extension toggles, live aiub.edu notices, PNG downloads, print jobs,
 * native drawer/pull-refresh locking, and device haptic feedback.
 */
object AiubAndroidBridge {

    private val networkScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mainLooper = Handler(Looper.getMainLooper())

    @Volatile
    private var lastWebHapticTime = 0L

    @JavascriptInterface
    fun getExtensionStateJson(): String = PortalWebSession.exportExtensionStateJson()

    @JavascriptInterface
    fun setExtensionStateJson(jsonStr: String) {
        PortalWebSession.preferences?.importExtensionConfigJson(jsonStr)
        mainLooper.post { PortalWebSession.onSettingsSyncedFromWeb?.invoke() }
    }

    @JavascriptInterface
    fun getNoticeStateJson(): String =
        PortalWebSession.preferences?.noticeStateRawJson ?: "{\"readIds\":[],\"clearedIds\":[]}"

    @JavascriptInterface
    fun setNoticeStateJson(jsonStr: String) {
        PortalWebSession.preferences?.noticeStateRawJson = jsonStr
        mainLooper.post { PortalWebSession.refreshNoticeCounters() }
    }

    @JavascriptInterface
    fun syncNoticesCache(payloadJson: String) {
        PortalWebSession.ingestNoticesJson(payloadJson)
    }

    @JavascriptInterface
    fun openInAppUrl(url: String, title: String) {
        if (url.isBlank()) return
        mainLooper.post {
            PortalWebSession.onOpenInAppNotice?.invoke(url, title.ifBlank { "AIUB Notice" })
        }
    }

    @JavascriptInterface
    fun fetchNotices(reqId: String) {
        networkScope.launch {
            val resultJson = try {
                val request = Request.Builder()
                    .url("https://aiub.edu/category/notices")
                    .header("User-Agent", PortalSessionClient.USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .build()
                PortalSessionClient.httpClient.newCall(request).execute().use { resp ->
                    val html = resp.body?.string().orEmpty()
                    JSONObject().apply {
                        put("success", resp.isSuccessful && html.isNotEmpty())
                        if (resp.isSuccessful) put("html", html) else put("error", "HTTP ${resp.code}")
                    }.toString()
                }
            } catch (err: Throwable) {
                JSONObject().apply {
                    put("success", false)
                    put("error", err.message ?: "Network error")
                }.toString()
            }
            mainLooper.post {
                PortalWebSession.activeWebView?.evaluateJavascript(
                    "window.__aiubResolveMessage && window.__aiubResolveMessage(${JSONObject.quote(reqId)}, ${JSONObject.quote(resultJson)});",
                    null
                )
            }
        }
    }

    @JavascriptInterface
    fun saveDataUrl(dataUrl: String, fileName: String) {
        if (!dataUrl.startsWith("data:", ignoreCase = true)) return
        val resolvedName = fileName.ifBlank { "aiub-routine.png" }
        DownloadRepository.saveDataUriImage(dataUrl, resolvedName)
        mainLooper.post { PortalWebSession.onShowToast?.invoke("Saving $resolvedName") }
    }

    @JavascriptInterface
    fun printPage() {
        val wv = PortalWebSession.activeWebView ?: return
        wv.post {
            runCatching {
                val pm = wv.context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return@post
                val jobTitle = "${PortalWebSession.pageTitle.value.ifBlank { "AIUB Portal" }} Document"
                pm.print(jobTitle, wv.createPrintDocumentAdapter(jobTitle), PrintAttributes.Builder().build())
            }.onFailure {
                PortalWebSession.onShowToast?.invoke("Could not open print dialog")
            }
        }
    }

    @JavascriptInterface
    fun openSettings() {
        mainLooper.post { PortalWebSession.onRequestSettingsTab?.invoke() }
    }

    @JavascriptInterface
    fun setPullRefreshLocked(locked: Boolean) {
        PortalWebSession.swipeRefreshLocked = locked
    }

    @JavascriptInterface
    fun setDrawerOpen(open: Boolean) {
        PortalWebSession.drawerExpanded.value = open
    }

    @JavascriptInterface
    fun triggerHaptic(kind: String?) {
        if (PortalWebSession.preferences?.hapticsEnabled != true) return
        val now = System.currentTimeMillis()
        if (now - lastWebHapticTime < 50L) return
        lastWebHapticTime = now
        val wv = PortalWebSession.activeWebView ?: return
        mainLooper.post { emitHapticPulse(wv.context, wv, kind ?: "tick") }
    }
}

/**
 * Manages the single long-lived WebView session hosting portal.aiub.edu,
 * injecting dark theme CSS, Portal+ asset bundles, print adapters, and notice feeds.
 */
object PortalWebSession {

    const val DARK_SURFACE_HEX = 0xFF0E131B.toInt()
    private const val PLUS_ASSET_ROUTE = "/__aiub_plus_assets__/"

    private lateinit var appContext: Context

    var preferences: AppPreferences? = null
        private set

    var activeWebView: WebView? = null
        private set

    var pullToRefresh: SwipeRefreshLayout? = null

    var darkThemeActive = false
        private set

    private var needsReloadAfterConfig = false

    @Volatile
    var swipeRefreshLocked = false

    @Volatile
    private var lastBarAnimMillis = 0L

    val loadFraction = MutableStateFlow(1f)
    val pageTitle = MutableStateFlow("Aiub Portal")
    val activeUrl = MutableStateFlow("")
    val backAvailable = MutableStateFlow(false)
    val forwardAvailable = MutableStateFlow(false)
    val errorText = MutableStateFlow<String?>(null)
    val initialLoadComplete = MutableStateFlow(false)
    val unreadNoticeCount = MutableStateFlow(0)
    val noticeFeed = MutableStateFlow<List<NoticeEntry>>(emptyList())
    val noticeSyncCounter = MutableStateFlow(0)
    val drawerExpanded = MutableStateFlow(false)
    val topBarVisible = MutableStateFlow(true)
    val bottomBarVisible = MutableStateFlow(true)
    val openNoticeOverlay = MutableStateFlow<Pair<String, String>?>(null)

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    var onShowToast: ((String) -> Unit)? = null
    var onSessionTimedOut: (() -> Unit)? = null
    var onOpenFilePicker: ((WebChromeClient.FileChooserParams, ValueCallback<Array<Uri>>) -> Boolean)? = null
    var onRequestSettingsTab: (() -> Unit)? = null
    var onSettingsSyncedFromWeb: (() -> Unit)? = null
    var onOpenInAppNotice: ((String, String) -> Unit)? = null

    fun attachPreferences(prefs: AppPreferences) {
        preferences = prefs
    }

    fun showNoticeOverlay(url: String, title: String) {
        bottomBarVisible.value = true
        openNoticeOverlay.value = url to title.ifBlank { "AIUB Notice" }
    }

    fun dismissNoticeOverlay() {
        val wasOpen = openNoticeOverlay.value != null
        openNoticeOverlay.value = null
        bottomBarVisible.value = true
        if (wasOpen) syncWebNoticeIndicators()
    }

    fun isMainAiubHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "aiub.edu" ||
            h == "www.aiub.edu" ||
            (h.endsWith(".aiub.edu") && h != "portal.aiub.edu" && !h.endsWith(".portal.aiub.edu"))
    }

    fun ingestNoticesJson(rawJson: String) {
        try {
            val root = JSONObject(rawJson)
            val arr = root.optJSONArray("notices")
            if (arr != null) {
                val parsed = ArrayList<NoticeEntry>(arr.length())
                for (i in 0 until arr.length()) {
                    val item = arr.optJSONObject(i) ?: continue
                    val id = item.optString("id")
                    val title = item.optString("title")
                    val date = item.optString("date")
                    val link = item.optString("url")
                    if (title.isNotEmpty() && link.isNotEmpty()) {
                        parsed.add(NoticeEntry(id, title, date, link))
                    }
                }
                if (parsed.isNotEmpty()) noticeFeed.value = parsed
            }
            refreshNoticeCounters()
        } catch (_: Throwable) { }
    }

    fun refreshNoticeCounters() {
        val p = preferences
        val list = noticeFeed.value
        if (p != null && list.isNotEmpty()) {
            val (readSet, clearedSet) = p.loadNoticeStateSets()
            unreadNoticeCount.value = list.take(15).count { !clearedSet.contains(it.canonicalId) && !readSet.contains(it.canonicalId) }
        }
        noticeSyncCounter.value = noticeSyncCounter.value + 1
    }

    fun markNoticeRead(idOrUrl: String) {
        val p = preferences ?: return
        val canonical = if (idOrUrl.startsWith("http")) p.normalizeNoticeUrl(idOrUrl) else idOrUrl
        if (canonical.isBlank() || canonical == "https://aiub.edu/category/notices") return
        val (read, cleared) = p.loadNoticeStateSets()
        if (read.add(canonical)) {
            p.persistNoticeStateSets(read, cleared)
        }
        refreshNoticeCounters()
        syncWebNoticeIndicators()
    }

    fun markAllNoticesRead() {
        val p = preferences ?: return
        val top = noticeFeed.value.take(15)
        val (read, cleared) = p.loadNoticeStateSets()
        top.forEach { read.add(it.canonicalId) }
        p.persistNoticeStateSets(read, cleared)
        refreshNoticeCounters()
        syncWebNoticeIndicators()
    }

    fun clearNoticeTray() {
        val p = preferences ?: return
        val top = noticeFeed.value.take(15)
        val (read, cleared) = p.loadNoticeStateSets()
        top.forEach {
            read.add(it.canonicalId)
            cleared.add(it.canonicalId)
        }
        p.persistNoticeStateSets(read, cleared)
        refreshNoticeCounters()
        syncWebNoticeIndicators()
    }

    private fun syncWebNoticeIndicators() {
        activeWebView?.post {
            activeWebView?.evaluateJavascript(
                "window.__aiubRefreshNoticeState && window.__aiubRefreshNoticeState();",
                null
            )
        }
    }

    fun prefetchNoticesIfEmpty() {
        if (noticeFeed.value.isNotEmpty()) return
        backgroundScope.launch {
            runCatching {
                val request = Request.Builder()
                    .url("https://www.aiub.edu/category/notices")
                    .header("User-Agent", PortalSessionClient.USER_AGENT)
                    .build()
                val html = PortalSessionClient.httpClient.newCall(request).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string().orEmpty() else ""
                }
                if (html.isEmpty()) return@launch
                val doc = Jsoup.parse(html, "https://www.aiub.edu")
                val items = ArrayList<NoticeEntry>()
                val p = preferences
                for (el in doc.select(".notification")) {
                    val title = el.selectFirst("h2")?.text()?.trim()
                        ?: el.selectFirst(".notification-text")?.text()?.trim()
                        ?: continue
                    val href = el.closest("a")?.absUrl("href")
                        ?.ifBlank { el.selectFirst("a")?.absUrl("href").orEmpty() }
                        ?: el.selectFirst("a")?.absUrl("href").orEmpty()
                    if (title.isEmpty() || href.isEmpty()) continue
                    val date = el.selectFirst(".date-custom")?.text()?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                    val canonical = p?.normalizeNoticeUrl(href) ?: href
                    items.add(NoticeEntry(canonical, title, date, href))
                }
                if (items.isNotEmpty()) {
                    noticeFeed.value = items.take(20)
                    Handler(Looper.getMainLooper()).post { refreshNoticeCounters() }
                }
            }
        }
    }

    fun exportExtensionStateJson(): String =
        preferences?.exportExtensionConfigJson() ?: "{\"extensionEnabled\":true,\"featureToggles\":{}}"

    private val isPlusEnabled: Boolean
        get() = preferences?.portalPlusActive ?: true

    fun notifyExtensionConfigChanged() {
        needsReloadAfterConfig = true
        val payload = exportExtensionStateJson()
        activeWebView?.post {
            activeWebView?.evaluateJavascript(
                "window.__aiubNotifyStorageChanged && window.__aiubNotifyStorageChanged(${JSONObject.quote(payload)});",
                null
            )
        }
    }

    fun handlePortalTabResumed() {
        topBarVisible.value = true
        lastBarAnimMillis = System.currentTimeMillis()
        if (needsReloadAfterConfig) {
            needsReloadAfterConfig = false
            activeWebView?.reload()
        } else {
            verifySessionStillActive()
        }
        pullToRefresh?.let { swipe ->
            swipe.post {
                swipe.requestLayout()
                activeWebView?.let { wv ->
                    wv.requestLayout()
                    val path = runCatching { Uri.parse(wv.url.orEmpty()).path?.lowercase().orEmpty() }.getOrDefault("")
                    if (!path.contains("/print")) {
                        wv.evaluateJavascript(JS_FIX_VIEWPORT, null)
                    }
                }
            }
        }
    }

    fun returnToPortalHome() {
        topBarVisible.value = true
        lastBarAnimMillis = System.currentTimeMillis()
        drawerExpanded.value = false
        val wv = activeWebView ?: return
        wv.post {
            wv.evaluateJavascript("window.__aiubToggleMenuDrawer && window.__aiubToggleMenuDrawer(false);", null)
            val urlNow = wv.url ?: activeUrl.value
            if (isHomeDashboardUrl(urlNow)) {
                wv.evaluateJavascript("window.scrollTo({top: 0, behavior: 'smooth'});", null)
                return@post
            }
            runCatching {
                val history = wv.copyBackForwardList()
                val idx = history.currentIndex
                for (i in (idx - 1) downTo 0) {
                    val prev = history.getItemAtIndex(i)?.url ?: continue
                    if (isHomeDashboardUrl(prev)) {
                        val delta = i - idx
                        if (wv.canGoBackOrForward(delta)) {
                            wv.goBackOrForward(delta)
                            return@post
                        }
                        break
                    }
                }
            }
            wv.loadUrl("${PortalSessionClient.PORTAL_ORIGIN}/Student/Home/Index/5")
        }
    }

    private val darkStylesheetText: String by lazy {
        val baseCss = appContext.assets.open("apdm/dark.css").bufferedReader().use { it.readText() }
        val mobileAddons = """
            html.apdm-dark { -webkit-text-size-adjust: 100%; }
            html.apdm-dark ::selection { background: #1e6bb8; color: #fff; }
        """.trimIndent()
        "$baseCss\n$mobileAddons"
    }

    private fun jsEnableDarkTheme(): String =
        "(function(){try{var d=document.documentElement;window.__aiubDarkGuardEnabled=true;d.classList.add('apdm-dark');" +
            "var s=document.getElementById('apdm-dark-style');" +
            "if(!s){s=document.createElement('style');s.id='apdm-dark-style';s.textContent=" +
            JSONObject.quote(darkStylesheetText) + ";(document.head||d).appendChild(s);}" +
            "if(!window.__aiubDarkObserver){window.__aiubDarkObserver=new MutationObserver(function(){try{if(!window.__aiubDarkGuardEnabled)return;if(!d.classList.contains('apdm-dark'))d.classList.add('apdm-dark');var st=document.getElementById('apdm-dark-style');if(st&&!st.isConnected)(document.head||d).appendChild(st);}catch(e){}});window.__aiubDarkObserver.observe(d,{childList:true,attributes:true,attributeFilter:['class']});}" +
            "window.__aiubRefreshDarkColors && window.__aiubRefreshDarkColors();" +
            "}catch(e){}})();"

    private fun jsDisableDarkTheme(): String =
        "(function(){try{window.__aiubDarkGuardEnabled=false;" +
            "if(window.__aiubDarkObserver){window.__aiubDarkObserver.disconnect();window.__aiubDarkObserver=null;}" +
            "document.documentElement.classList.remove('apdm-dark');" +
            "var s=document.getElementById('apdm-dark-style');if(s)s.remove();" +
            "window.__aiubRefreshDarkColors && window.__aiubRefreshDarkColors();" +
            "}catch(e){}})();"

    private const val JS_DARK_MUTATION_GUARD =
        "(function(){try{var d=document.documentElement;window.__aiubDarkGuardEnabled=true;" +
            "function g(){try{if(!window.__aiubDarkGuardEnabled)return;if(!d.classList.contains('apdm-dark'))d.classList.add('apdm-dark');" +
            "var s=document.getElementById('apdm-dark-style');if(s&&!s.isConnected)(document.head||d).appendChild(s);}catch(e){}}" +
            "if(!window.__aiubDarkObserver){var o=new MutationObserver(g);o.observe(d,{childList:true,attributes:true,attributeFilter:['class']});window.__aiubDarkObserver=o;}" +
            "if(document.readyState==='loading'){document.addEventListener('DOMContentLoaded',g);window.addEventListener('load',g);}}catch(e){}})();"

    private const val JS_PRINT_ADAPTER =
        "(function(){try{if(window.AiubAndroidBridge&&typeof window.AiubAndroidBridge.printPage==='function'){" +
            "window.print=function(){window.AiubAndroidBridge.printPage();};}}catch(e){}})();"

    private const val HTML_VIEWPORT_TAG =
        "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0, maximum-scale=5.0\">"

    private const val JS_FIX_VIEWPORT =
        "(function(){try{" +
            "var h=document.head||document.documentElement;if(!h)return;" +
            "var m=document.querySelector('meta[name=\"viewport\" i]');" +
            "if(!m){m=document.createElement('meta');m.name='viewport';h.insertBefore(m,h.firstChild);}" +
            "m.setAttribute('content','width=device-width, initial-scale=1.0, maximum-scale=5.0');" +
            "if(document.documentElement)document.documentElement.scrollLeft=0;" +
            "}catch(e){}})();"

    private fun jsFallbackInjector(url: String?): String {
        val path = runCatching { if (url != null) Uri.parse(url).path?.lowercase().orEmpty() else "" }.getOrDefault("")
        if (path.contains("/print")) return JS_PRINT_ADAPTER
        val extCode = if (isPlusEnabled && path.startsWith("/student")) {
            "if(!window.__aiubPlusEntryLoaded&&!document.getElementById('aiub-plus-js')){" +
                "var h=document.head||document.documentElement;" +
                "if(!document.getElementById('aiub-plus-css')){" +
                "var l=document.createElement('link');l.id='aiub-plus-css';l.rel='stylesheet';" +
                "l.href='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.css';h.appendChild(l);}" +
                "var s=document.createElement('script');s.id='aiub-plus-js';" +
                "s.src='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.js';h.appendChild(s);}"
        } else ""
        return "(function(){try{$JS_FIX_VIEWPORT$extCode}catch(e){}})();"
    }

    private fun rewritePortalHtml(rawHtml: String, path: String): String {
        val lower = path.lowercase()
        val printMode = lower.contains("/print")
        val studentPage = lower.startsWith("/student")

        var html = rawHtml
        val topHead = StringBuilder()
        if (!printMode) {
            html = html.replace(Regex("(?i)<meta\\b[^>]*\\bname\\s*=\\s*[\"']?viewport[\"']?[^>]*>"), "")
            topHead.append(HTML_VIEWPORT_TAG)
        }
        if (darkThemeActive) {
            topHead.append("<script>document.documentElement.classList.add('apdm-dark');</script>")
        }
        if (studentPage && !printMode && !isHomeDashboardUrl(lower)) {
            topHead.append("<script>document.documentElement.classList.add('aiub-subpage-mode');</script>")
        }

        val endHead = StringBuilder()
        if (darkThemeActive) {
            endHead.append("<style id=\"apdm-dark-style\">").append(darkStylesheetText).append("</style>")
            endHead.append("<script>").append(JS_DARK_MUTATION_GUARD).append("</script>")
        }
        if (printMode) {
            endHead.append("<script>").append(JS_PRINT_ADAPTER).append("</script>")
        } else if (isPlusEnabled && studentPage) {
            endHead.append("<link id=\"aiub-plus-css\" rel=\"stylesheet\" href=\"https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.css\">")
            endHead.append("<script id=\"aiub-plus-js\" defer src=\"https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.js\"></script>")
        }

        val topStr = topHead.toString()
        if (topStr.isNotEmpty()) {
            val openHead = Regex("(?i)<head[^>]*>").find(html)
            html = if (openHead != null) {
                html.substring(0, openHead.range.last + 1) + topStr + html.substring(openHead.range.last + 1)
            } else {
                topStr + html
            }
        }

        val endStr = endHead.toString()
        if (endStr.isNotEmpty()) {
            val closeHead = Regex("(?i)</head>").find(html)
            html = if (closeHead != null) {
                html.substring(0, closeHead.range.first) + endStr + html.substring(closeHead.range.first)
            } else {
                val openHead = Regex("(?i)<head[^>]*>").find(html)
                if (openHead != null) {
                    html.substring(0, openHead.range.last + 1) + endStr + html.substring(openHead.range.last + 1)
                } else {
                    endStr + html
                }
            }
        }
        return html
    }

    private fun openAssetResponse(assetSubPath: String): WebResourceResponse? {
        val clean = assetSubPath.trimStart('/')
        if (clean.isEmpty() || clean.contains("..")) return null
        val mime = when {
            clean.endsWith(".js", ignoreCase = true) -> "application/javascript"
            clean.endsWith(".css", ignoreCase = true) -> "text/css"
            clean.endsWith(".json", ignoreCase = true) -> "application/json"
            clean.endsWith(".png", ignoreCase = true) -> "image/png"
            else -> return null
        }
        return runCatching {
            val stream = appContext.assets.open("aiub_plus/$clean")
            val headers = mapOf(
                "Access-Control-Allow-Origin" to "*",
                "Cache-Control" to "public, max-age=3600"
            )
            WebResourceResponse(mime, "utf-8", 200, "OK", headers, stream)
        }.getOrNull()
    }

    fun pushCookiesToWebView() {
        val cm = CookieManager.getInstance()
        cm.setAcceptCookie(true)
        for (c in PortalSessionClient.activeCookies()) {
            val line = "${c.name}=${c.value}; Domain=${c.domain}; Path=${c.path}"
            cm.setCookie("https://portal.aiub.edu", line)
            cm.setCookie("https://aiub.edu", line)
        }
        cm.flush()
    }

    @SuppressLint("SetJavaScriptEnabled")
    fun obtainWebView(context: Context, initialUrl: String, dark: Boolean): WebView {
        activeWebView?.let { return it }
        appContext = context.applicationContext
        darkThemeActive = dark
        pushCookiesToWebView()

        val wv = WebView(context)
        val startPrint = initialUrl.lowercase().contains("/print")
        wv.setBackgroundColor(if (dark) DARK_SURFACE_HEX else 0xFFFFFFFF.toInt())
        wv.setInitialScale(0)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = startPrint
            loadWithOverviewMode = startPrint
            textZoom = 100
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            userAgentString = PortalSessionClient.USER_AGENT
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.addJavascriptInterface(AiubAndroidBridge, "AiubAndroidBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val urlStr = uri.toString()
                val scheme = uri.scheme ?: return true
                if (scheme == "http" || scheme == "https") {
                    val host = uri.host ?: return true
                    val isPortalPdfNotice = (host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu")) &&
                        hasPdfExtension(urlStr) &&
                        (urlStr.lowercase().contains("notice") || activeUrl.value.lowercase().contains("/student/home"))
                    return when {
                        isPortalPdfNotice || isMainAiubHost(host) -> {
                            Handler(Looper.getMainLooper()).post {
                                onOpenInAppNotice?.invoke(urlStr, if (hasPdfExtension(urlStr)) "AIUB Notice PDF" else "AIUB Notice")
                            }
                            true
                        }
                        host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu") -> false
                        else -> {
                            launchExternalBrowser(view.context, uri)
                            true
                        }
                    }
                }
                if (scheme == "intent") {
                    runCatching {
                        val intent = Intent.parseUri(urlStr, Intent.URI_INTENT_SCHEME).apply {
                            addCategory(Intent.CATEGORY_BROWSABLE)
                            component = null
                        }
                        view.context.startActivity(intent)
                    }
                    return true
                }
                launchExternalBrowser(view.context, uri)
                return true
            }

            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val uri = request.url
                val path = uri.path.orEmpty()
                if (uri.scheme == "https" && uri.host == "portal.aiub.edu" && path.startsWith(PLUS_ASSET_ROUTE)) {
                    return openAssetResponse(path.removePrefix(PLUS_ASSET_ROUTE))
                }
                if (!request.isForMainFrame || request.method != "GET") return null
                if (uri.scheme != "https" || uri.host != "portal.aiub.edu") return null
                return try {
                    CookieManager.getInstance().getCookie(uri.toString())?.let { PortalSessionClient.mergeWebViewCookies(it) }
                    val referer = activeUrl.value.ifBlank { "https://portal.aiub.edu/" }
                    val resp = PortalSessionClient.httpClient.newCall(
                        Request.Builder()
                            .url(uri.toString())
                            .header("User-Agent", PortalSessionClient.USER_AGENT)
                            .header("Referer", referer)
                            .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                            .header("Accept-Language", "en-US,en;q=0.9")
                            .build()
                    ).execute()
                    resp.headers("Set-Cookie").forEach { CookieManager.getInstance().setCookie(uri.toString(), it) }
                    val rawBytes = resp.body?.bytes() ?: ByteArray(0)
                    val contentType = resp.header("Content-Type").orEmpty()
                    val headerMap = HashMap<String, String>()
                    for (headerName in resp.headers.names()) {
                        val ln = headerName.lowercase()
                        if (ln == "content-encoding" || ln == "content-length" || ln == "transfer-encoding") continue
                        headerMap[headerName] = resp.header(headerName).orEmpty()
                    }
                    val reason = resp.message.ifEmpty { "OK" }
                    if (!contentType.contains("text/html", ignoreCase = true)) {
                        val mime = contentType.substringBefore(";").trim().ifEmpty { "application/octet-stream" }
                        return WebResourceResponse(mime, "utf-8", resp.code, reason, headerMap, ByteArrayInputStream(rawBytes))
                    }
                    val resolvedPath = resp.request.url.encodedPath ?: path
                    val rewritten = rewritePortalHtml(String(rawBytes, Charsets.UTF_8), resolvedPath)
                    WebResourceResponse(
                        "text/html",
                        "utf-8",
                        resp.code,
                        reason,
                        headerMap,
                        ByteArrayInputStream(rewritten.toByteArray(Charsets.UTF_8))
                    )
                } catch (_: Throwable) {
                    null
                }
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
                url ?: return
                activeUrl.value = url
                backAvailable.value = view.canGoBack()
                forwardAvailable.value = view.canGoForward()
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                errorText.value = null
                loadFraction.value = 0.05f
                swipeRefreshLocked = false
                drawerExpanded.value = false
                topBarVisible.value = true
                lastBarAnimMillis = System.currentTimeMillis()
                if (!url.isNullOrBlank()) activeUrl.value = url
                val printView = url?.lowercase()?.contains("/print") == true
                view.settings.useWideViewPort = printView
                view.settings.loadWithOverviewMode = printView
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                val printView = url?.lowercase()?.contains("/print") == true
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
                view.evaluateJavascript(if (printView) JS_PRINT_ADAPTER else JS_FIX_VIEWPORT, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                loadFraction.value = 1f
                initialLoadComplete.value = true
                pullToRefresh?.isRefreshing = false
                backAvailable.value = view.canGoBack()
                forwardAvailable.value = view.canGoForward()
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
                view.evaluateJavascript(jsFallbackInjector(url), null)
                verifySessionStillActive()
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                if (request.isForMainFrame) {
                    errorText.value = "Could not load the portal. Check your connection and try again."
                    initialLoadComplete.value = true
                    pullToRefresh?.isRefreshing = false
                }
            }
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                loadFraction.value = newProgress / 100f
            }

            override fun onReceivedTitle(view: WebView, title: String?) {
                pageTitle.value = title?.takeIf { it.isNotBlank() && !it.startsWith("http") } ?: "Aiub Portal"
            }

            override fun onShowFileChooser(
                view: WebView,
                callback: ValueCallback<Array<Uri>>,
                params: FileChooserParams
            ): Boolean = onOpenFilePicker?.invoke(params, callback) ?: false

            override fun onCreateWindow(
                view: WebView,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                val popupBridge = WebView(view.context)
                popupBridge.webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                        val uri = req.url
                        val urlStr = uri.toString()
                        val host = uri.host.orEmpty()
                        val isPortalNoticePdf = (host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu")) &&
                            hasPdfExtension(urlStr) &&
                            (urlStr.lowercase().contains("notice") || activeUrl.value.lowercase().contains("/student/home"))
                        when {
                            isPortalNoticePdf || isMainAiubHost(host) -> {
                                Handler(Looper.getMainLooper()).post {
                                    onOpenInAppNotice?.invoke(urlStr, if (hasPdfExtension(urlStr)) "AIUB Notice PDF" else "AIUB Notice")
                                }
                            }
                            host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu") -> view.loadUrl(urlStr)
                            else -> launchExternalBrowser(view.context, uri)
                        }
                        v.post { v.destroy() }
                        return true
                    }
                }
                (resultMsg?.obj as? WebView.WebViewTransport)?.webView = popupBridge
                resultMsg?.sendToTarget()
                return true
            }
        }

        wv.setDownloadListener { url, _, contentDisposition, mime, _ ->
            val host = runCatching { Uri.parse(url).host.orEmpty() }.getOrDefault("")
            val filename = URLUtil.guessFileName(url, contentDisposition, mime)
            val isPdf = mime.contains("pdf", ignoreCase = true) ||
                hasPdfExtension(url) ||
                filename.endsWith(".pdf", ignoreCase = true)
            val isNoticePdf = isPdf && (
                isMainAiubHost(host) ||
                    url.lowercase().contains("notice") ||
                    url.lowercase().contains("/files/uploads/") ||
                    activeUrl.value.lowercase().contains("/student/home")
                )
            if (isNoticePdf) {
                Handler(Looper.getMainLooper()).post {
                    onOpenInAppNotice?.invoke(url, "AIUB Notice PDF")
                }
                return@setDownloadListener
            }
            DownloadRepository.startDownload(url, filename, activeUrl.value)
            onShowToast?.invoke("Downloading $filename")
        }

        wv.setOnScrollChangeListener { view, _, scrollY, _, oldScrollY ->
            val now = System.currentTimeMillis()
            val delta = scrollY - oldScrollY
            if (scrollY <= 16) {
                if (!topBarVisible.value) {
                    topBarVisible.value = true
                    lastBarAnimMillis = now
                }
                return@setOnScrollChangeListener
            }
            if (drawerExpanded.value) return@setOnScrollChangeListener
            if (!view.canScrollVertically(1) && !view.canScrollVertically(-1)) {
                if (!topBarVisible.value) {
                    topBarVisible.value = true
                    lastBarAnimMillis = now
                }
                return@setOnScrollChangeListener
            }
            if (now - lastBarAnimMillis < 320L) return@setOnScrollChangeListener
            if (delta > 16 && scrollY > 72 && topBarVisible.value && view.canScrollVertically(1)) {
                topBarVisible.value = false
                lastBarAnimMillis = now
            } else if (delta < -14 && !topBarVisible.value) {
                topBarVisible.value = true
                lastBarAnimMillis = now
            }
        }

        wv.loadUrl(initialUrl)
        activeWebView = wv
        return wv
    }

    fun updateDarkTheme(enabled: Boolean) {
        darkThemeActive = enabled
        val wv = activeWebView ?: return
        wv.setBackgroundColor(if (enabled) DARK_SURFACE_HEX else 0xFFFFFFFF.toInt())
        wv.evaluateJavascript(if (enabled) jsEnableDarkTheme() else jsDisableDarkTheme(), null)
    }

    private const val JS_CHECK_LOGIN_FORM =
        "(function(){return !!(document.querySelector('input[name=UserName]')&&document.querySelector('input[name=CaptchaInputText]'))})()"

    fun verifySessionStillActive() {
        val wv = activeWebView ?: return
        wv.evaluateJavascript(JS_CHECK_LOGIN_FORM) { raw ->
            if (raw == "true") onSessionTimedOut?.invoke()
        }
    }

    fun wipeWebCookies() {
        CookieManager.getInstance().apply {
            removeAllCookies(null)
            flush()
        }
    }

    fun dispose() {
        activeWebView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        activeWebView = null
        pullToRefresh = null
        darkThemeActive = false
        needsReloadAfterConfig = false
        swipeRefreshLocked = false
        loadFraction.value = 1f
        pageTitle.value = "Aiub Portal"
        activeUrl.value = ""
        backAvailable.value = false
        forwardAvailable.value = false
        errorText.value = null
        initialLoadComplete.value = false
        unreadNoticeCount.value = 0
        noticeFeed.value = emptyList()
        noticeSyncCounter.value = 0
        drawerExpanded.value = false
        topBarVisible.value = true
        bottomBarVisible.value = true
        openNoticeOverlay.value = null
        lastBarAnimMillis = 0L
    }

    private fun launchExternalBrowser(context: Context, uri: Uri) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

fun hasPdfExtension(url: String?): Boolean {
    if (url.isNullOrBlank()) return false
    val clean = url.lowercase().substringBefore('#').substringBefore('?')
    return clean.endsWith(".pdf")
}

fun isHomeDashboardUrl(url: String): Boolean {
    val path = runCatching { Uri.parse(url).path?.lowercase()?.trimEnd('/').orEmpty() }.getOrDefault("")
    return path.isEmpty() ||
        path == "/student" ||
        path == "/student/home" ||
        path.startsWith("/student/home/index")
}

fun resolveSectionTitle(url: String, fallbackTitle: String): String {
    val path = runCatching { Uri.parse(url).path?.lowercase()?.trimEnd('/').orEmpty() }.getOrDefault("")
    return when {
        path.startsWith("/student/course") -> "Courses & Results"
        path.startsWith("/student/gradereport/bycurriculum") -> "Grades by Curriculum"
        path.startsWith("/student/gradereport") -> "Grade Report"
        path.startsWith("/student/accounts") -> "Financials"
        path.startsWith("/student/payment") -> "Payment History"
        path.startsWith("/student/adrop") -> "Drop Application"
        path.startsWith("/student/curriculum") -> "Curriculum"
        path.startsWith("/student/examroutineschedule") -> "Exam Routine"
        path.startsWith("/student/section/offered") -> "Offered Courses"
        path.startsWith("/student/registration") || path.startsWith("/student/home/registration") -> "Registration"
        path.startsWith("/student/home/profile") -> "My Profile"
        path.startsWith("/student/home/classschedule") -> "Class Schedule"
        path.startsWith("/student/credential/changepassword") -> "Change Password"
        else -> fallbackTitle
            .removeSuffix(" - AIUB Portal")
            .removeSuffix(" | AIUB Portal")
            .trim()
            .ifBlank { "Aiub Portal" }
    }
}
