package com.alphax.aiubportal.ui.portal

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.OpenInBrowser
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.components.AnimatedProgressBar
import com.alphax.aiubportal.ui.components.NetworkErrorPlaceholder
import com.alphax.aiubportal.ui.components.rememberHapticController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileOutputStream

private class PdfViewerBridge(
    private val mainLooper: Handler,
    private val onReadyCallback: (Int) -> Unit,
    private val onErrorCallback: (String) -> Unit,
    private val onSearchUpdate: (Int, Int) -> Unit
) {
    @JavascriptInterface
    fun onReady(pageCount: Int) {
        mainLooper.post { onReadyCallback.invoke(pageCount) }
    }

    @JavascriptInterface
    fun onError(message: String) {
        mainLooper.post { onErrorCallback.invoke(message) }
    }

    @JavascriptInterface
    fun onSearchResult(total: Int, activeOneBased: Int) {
        mainLooper.post { onSearchUpdate.invoke(total, activeOneBased) }
    }
}

private suspend fun cacheNoticePdfLocally(
    context: Context,
    url: String,
    referer: String
): Result<File> = withContext(Dispatchers.IO) {
    runCatching {
        val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", PortalSessionClient.USER_AGENT)
            .apply {
                if (referer.isNotBlank()) header("Referer", referer)
                if (!cookie.isNullOrBlank()) header("Cookie", cookie)
            }
            .build()
        val (bytes, contentType) = PortalSessionClient.httpClient.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) error("HTTP ${resp.code}")
            val bodyBytes = resp.body?.bytes() ?: error("Empty PDF response")
            bodyBytes to (resp.header("Content-Type").orEmpty())
        }
        val validMagic = bytes.size >= 4 &&
            bytes[0] == '%'.code.toByte() &&
            bytes[1] == 'P'.code.toByte() &&
            bytes[2] == 'D'.code.toByte() &&
            bytes[3] == 'F'.code.toByte()
        if (!validMagic && !contentType.contains("pdf", ignoreCase = true)) {
            error("The notice link did not return a PDF document")
        }
        if (bytes.isEmpty()) error("Empty PDF file")
        val target = File(context.cacheDir, "aiub_notice_viewer.pdf")
        FileOutputStream(target).use { it.write(bytes) }
        target
    }
}

private fun openBundledPdfAsset(context: Context, path: String, pdfFile: File?): WebResourceResponse? {
    val relative = path.removePrefix("/__pdfjs__/").trimStart('/')
    val headers = mapOf("Access-Control-Allow-Origin" to "*", "Cache-Control" to "no-cache")
    return when (relative) {
        "doc.pdf" -> {
            val file = pdfFile ?: return null
            if (!file.exists()) return null
            runCatching {
                WebResourceResponse("application/pdf", "binary", 200, "OK", headers, file.inputStream())
            }.getOrNull()
        }
        "viewer.html", "pdf.min.js", "pdf.worker.min.js" -> {
            val mime = if (relative.endsWith(".html")) "text/html" else "application/javascript"
            runCatching {
                WebResourceResponse(mime, "utf-8", 200, "OK", headers, context.assets.open("pdfjs/$relative"))
            }.getOrNull()
        }
        else -> null
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NoticeAndPdfViewer(
    initialUrl: String,
    initialTitle: String,
    darkTheme: Boolean,
    onMarkRead: (String) -> Unit,
    onClose: () -> Unit
) {
    var pageTitle by remember(initialUrl) { mutableStateOf(initialTitle.ifBlank { "AIUB Notice" }) }
    var currentUrl by remember(initialUrl) { mutableStateOf(initialUrl) }
    var loadFraction by remember { mutableStateOf(0.1f) }
    var canGoBack by remember { mutableStateOf(false) }
    var noticeWebView by remember { mutableStateOf<WebView?>(null) }

    var activePdfUrl by remember(initialUrl) { mutableStateOf(if (hasPdfExtension(initialUrl)) initialUrl else null) }
    var cachedPdfFile by remember(activePdfUrl) { mutableStateOf<File?>(null) }
    var fetchingPdf by remember(activePdfUrl) { mutableStateOf(false) }
    var pdfJsReady by remember(activePdfUrl) { mutableStateOf(false) }
    var pdfFailure by remember(activePdfUrl) { mutableStateOf<String?>(null) }
    var pdfWebView by remember { mutableStateOf<WebView?>(null) }

    var findBarOpen by remember(activePdfUrl) { mutableStateOf(false) }
    var searchTerm by remember(activePdfUrl) { mutableStateOf("") }
    var totalMatches by remember(activePdfUrl) { mutableIntStateOf(0) }
    var currentMatch by remember(activePdfUrl) { mutableIntStateOf(0) }
    var chromeBarVisible by remember(initialUrl) { mutableStateOf(true) }

    val haptics = rememberHapticController()
    val context = LocalContext.current
    val mainLooper = remember { Handler(Looper.getMainLooper()) }

    DisposableEffect(Unit) {
        PortalWebSession.bottomBarVisible.value = true
        onDispose { PortalWebSession.bottomBarVisible.value = true }
    }

    LaunchedEffect(activePdfUrl) {
        chromeBarVisible = true
        PortalWebSession.bottomBarVisible.value = true
    }

    fun bindAutoHideScroll(wv: WebView) {
        wv.setOnScrollChangeListener { v, _, scrollY, _, oldScrollY ->
            val dy = scrollY - oldScrollY
            when {
                scrollY <= 16 -> {
                    chromeBarVisible = true
                    PortalWebSession.bottomBarVisible.value = true
                }
                dy > 14 && scrollY > 60 -> {
                    if (!findBarOpen) chromeBarVisible = false
                    PortalWebSession.bottomBarVisible.value = false
                }
                dy < -12 -> {
                    chromeBarVisible = true
                    PortalWebSession.bottomBarVisible.value = true
                }
                !v.canScrollVertically(1) && !v.canScrollVertically(-1) -> {
                    chromeBarVisible = true
                    PortalWebSession.bottomBarVisible.value = true
                }
            }
        }
    }

    LaunchedEffect(activePdfUrl) {
        val target = activePdfUrl ?: return@LaunchedEffect
        fetchingPdf = true
        pdfJsReady = false
        pdfFailure = null
        cachedPdfFile = null
        onMarkRead(target)
        cacheNoticePdfLocally(context, target, currentUrl.ifBlank { initialUrl })
            .onSuccess { file ->
                cachedPdfFile = file
                fetchingPdf = false
            }
            .onFailure { err ->
                pdfFailure = err.message ?: "Could not load PDF"
                fetchingPdf = false
            }
    }

    LaunchedEffect(searchTerm, pdfJsReady) {
        if (!pdfJsReady) return@LaunchedEffect
        pdfWebView?.evaluateJavascript("window.__pdfFind && window.__pdfFind(${JSONObject.quote(searchTerm)});", null)
    }

    val viewingNoticesIndex = activePdfUrl == null && currentUrl.lowercase().contains("/category/notices")
    val showTopToolbar = activePdfUrl != null || viewingNoticesIndex

    BackHandler(enabled = true) {
        if (findBarOpen) {
            findBarOpen = false
            searchTerm = ""
            totalMatches = 0
            currentMatch = 0
            pdfWebView?.evaluateJavascript("window.__pdfClearFind && window.__pdfClearFind();", null)
            return@BackHandler
        }
        if (activePdfUrl != null && !hasPdfExtension(initialUrl)) {
            activePdfUrl = null
            return@BackHandler
        }
        val wv = noticeWebView
        if (wv != null && wv.canGoBack()) wv.goBack() else onClose()
    }

    Surface(
        Modifier
            .fillMaxSize()
            .background(if (darkTheme) Color(PortalWebSession.DARK_SURFACE_HEX) else MaterialTheme.colorScheme.background)
            .imePadding(),
        color = if (darkTheme) Color(PortalWebSession.DARK_SURFACE_HEX) else MaterialTheme.colorScheme.background
    ) {
        Column(Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = showTopToolbar && (chromeBarVisible || findBarOpen),
                enter = expandVertically(tween(220, easing = FastOutSlowInEasing)) +
                    slideInVertically(tween(220, easing = FastOutSlowInEasing)) { -it / 2 } + fadeIn(tween(160)),
                exit = shrinkVertically(tween(200, easing = FastOutSlowInEasing)) +
                    slideOutVertically(tween(200, easing = FastOutSlowInEasing)) { -it / 2 } + fadeOut(tween(120))
            ) {
                Column(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .background(MaterialTheme.colorScheme.surface)
                            .padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val stepBack = (activePdfUrl != null && !hasPdfExtension(initialUrl)) || canGoBack
                        IconButton(
                            onClick = {
                                haptics.tick()
                                if (activePdfUrl != null && !hasPdfExtension(initialUrl)) {
                                    activePdfUrl = null
                                } else {
                                    val wv = noticeWebView
                                    if (wv != null && wv.canGoBack()) wv.goBack() else onClose()
                                }
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                if (stepBack) Icons.AutoMirrored.Filled.ArrowBack else Icons.Default.Close,
                                if (stepBack) "Back" else "Close",
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            if (viewingNoticesIndex && pageTitle.contains("Category", ignoreCase = true)) "Notices" else pageTitle,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
                        )
                        if (activePdfUrl != null && cachedPdfFile != null) {
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    if (findBarOpen) {
                                        findBarOpen = false
                                        searchTerm = ""
                                        totalMatches = 0
                                        currentMatch = 0
                                        pdfWebView?.evaluateJavascript("window.__pdfClearFind && window.__pdfClearFind();", null)
                                    } else {
                                        findBarOpen = true
                                    }
                                },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(
                                    Icons.Default.Search,
                                    "Find in PDF",
                                    tint = if (findBarOpen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(21.dp)
                                )
                            }
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    val target = activePdfUrl ?: currentUrl
                                    val fname = URLUtil.guessFileName(target, null, "application/pdf")
                                    DownloadRepository.startDownload(target, fname, currentUrl)
                                    PortalWebSession.onShowToast?.invoke("Downloading $fname")
                                },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(Icons.Default.Download, "Save PDF", tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                            }
                        } else if (activePdfUrl == null) {
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(currentUrl)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                    }
                                },
                                modifier = Modifier.size(38.dp)
                            ) {
                                Icon(Icons.Default.OpenInBrowser, "Open in browser", tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            }
                        }
                    }

                    AnimatedVisibility(
                        visible = activePdfUrl != null && findBarOpen,
                        enter = expandVertically(tween(180)) + fadeIn(tween(140)),
                        exit = shrinkVertically(tween(160)) + fadeOut(tween(120))
                    ) {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(36.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.surface)
                                    .padding(horizontal = 10.dp),
                                contentAlignment = Alignment.CenterStart
                            ) {
                                if (searchTerm.isEmpty()) {
                                    Text(
                                        "Find ID, course, room…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                BasicTextField(
                                    value = searchTerm,
                                    onValueChange = { searchTerm = it },
                                    singleLine = true,
                                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                    keyboardActions = KeyboardActions(
                                        onSearch = { pdfWebView?.evaluateJavascript("window.__pdfFindStep && window.__pdfFindStep(1);", null) }
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            if (searchTerm.isNotBlank()) {
                                Text(
                                    "$currentMatch/$totalMatches",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (totalMatches > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                                )
                            }
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    pdfWebView?.evaluateJavascript("window.__pdfFindStep && window.__pdfFindStep(-1);", null)
                                },
                                enabled = totalMatches > 0,
                                modifier = Modifier.size(32.dp)
                            ) { Icon(Icons.Default.KeyboardArrowUp, "Previous match", modifier = Modifier.size(20.dp)) }
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    pdfWebView?.evaluateJavascript("window.__pdfFindStep && window.__pdfFindStep(1);", null)
                                },
                                enabled = totalMatches > 0,
                                modifier = Modifier.size(32.dp)
                            ) { Icon(Icons.Default.KeyboardArrowDown, "Next match", modifier = Modifier.size(20.dp)) }
                            IconButton(
                                onClick = {
                                    haptics.tick()
                                    findBarOpen = false
                                    searchTerm = ""
                                    totalMatches = 0
                                    currentMatch = 0
                                    pdfWebView?.evaluateJavascript("window.__pdfClearFind && window.__pdfClearFind();", null)
                                },
                                modifier = Modifier.size(32.dp)
                            ) { Icon(Icons.Default.Close, "Close find", modifier = Modifier.size(18.dp)) }
                        }
                    }

                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                }
            }

            Box(Modifier.fillMaxSize()) {
                if (!hasPdfExtension(initialUrl)) {
                    Column(Modifier.fillMaxSize()) {
                        if (activePdfUrl == null && loadFraction < 1f) {
                            AnimatedProgressBar(loadFraction, heightDp = 3)
                        }
                        AndroidView(
                            modifier = Modifier.fillMaxSize(),
                            factory = { ctx ->
                                WebView(ctx).apply {
                                    setBackgroundColor(if (darkTheme) PortalWebSession.DARK_SURFACE_HEX else 0xFFFFFFFF.toInt())
                                    settings.apply {
                                        javaScriptEnabled = true
                                        domStorageEnabled = true
                                        useWideViewPort = true
                                        loadWithOverviewMode = true
                                        setSupportZoom(true)
                                        builtInZoomControls = true
                                        displayZoomControls = false
                                        setSupportMultipleWindows(true)
                                        javaScriptCanOpenWindowsAutomatically = true
                                        userAgentString = PortalSessionClient.USER_AGENT
                                    }
                                    webViewClient = object : WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            val uri = request.url
                                            val urlStr = uri.toString()
                                            val host = uri.host ?: return true
                                            if (hasPdfExtension(urlStr) && (PortalWebSession.isMainAiubHost(host) || host == "portal.aiub.edu")) {
                                                mainLooper.post { activePdfUrl = urlStr }
                                                return true
                                            }
                                            if (PortalWebSession.isMainAiubHost(host)) return false
                                            runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                            return true
                                        }

                                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                            if (!request.isForMainFrame || request.method != "GET") return null
                                            val urlStr = request.url.toString()
                                            if (hasPdfExtension(urlStr)) {
                                                mainLooper.post { activePdfUrl = urlStr }
                                                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                                            }
                                            return null
                                        }

                                        override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                            loadFraction = 0.1f
                                            chromeBarVisible = true
                                            PortalWebSession.bottomBarVisible.value = true
                                            if (!url.isNullOrBlank()) currentUrl = url
                                            canGoBack = view.canGoBack()
                                        }

                                        override fun onPageCommitVisible(view: WebView, url: String?) {
                                            val css = AIUB_EDU_MOBILE_CSS + (if (darkTheme) "\n$AIUB_EDU_DARK_CSS" else "")
                                            view.evaluateJavascript(
                                                "(function(){try{var s=document.getElementById('aiub-edu-inapp-css');" +
                                                    "if(!s){s=document.createElement('style');s.id='aiub-edu-inapp-css';}" +
                                                    "s.textContent=${JSONObject.quote(css)};(document.head||document.documentElement).appendChild(s);}catch(e){}})();",
                                                null
                                            )
                                        }

                                        override fun onPageFinished(view: WebView, url: String?) {
                                            loadFraction = 1f
                                            canGoBack = view.canGoBack()
                                            if (!url.isNullOrBlank()) {
                                                currentUrl = url
                                                if (!url.lowercase().contains("/category/notices")) onMarkRead(url)
                                            }
                                            val css = AIUB_EDU_MOBILE_CSS + (if (darkTheme) "\n$AIUB_EDU_DARK_CSS" else "")
                                            view.evaluateJavascript(
                                                "(function(){try{var s=document.getElementById('aiub-edu-inapp-css');" +
                                                    "if(!s){s=document.createElement('style');s.id='aiub-edu-inapp-css';}" +
                                                    "s.textContent=${JSONObject.quote(css)};(document.head||document.documentElement).appendChild(s);" +
                                                    "document.querySelectorAll('iframe[src],embed[src],object[data]').forEach(function(el){" +
                                                    "var u=el.src||el.getAttribute('data')||'';if(u.toLowerCase().indexOf('.pdf')!==-1&&!el.dataset.aiubPdfBtn){" +
                                                    "el.dataset.aiubPdfBtn='1';var a=document.createElement('a');a.href=el.src?el.src:u;" +
                                                    "a.textContent='Open PDF Notice in App';" +
                                                    "a.style.cssText='display:inline-block;margin:10px 0;padding:10px 16px;border-radius:10px;background:#2563eb;color:#fff;font-weight:700;text-decoration:none;';" +
                                                    "el.parentNode&&el.parentNode.insertBefore(a,el);}});" +
                                                    "}catch(e){}})();",
                                                null
                                            )
                                        }
                                    }
                                    webChromeClient = object : WebChromeClient() {
                                        override fun onProgressChanged(view: WebView, newProgress: Int) {
                                            loadFraction = newProgress / 100f
                                        }

                                        override fun onReceivedTitle(view: WebView, title: String?) {
                                            if (!title.isNullOrBlank() && !title.startsWith("http")) {
                                                pageTitle = title.trim()
                                            }
                                        }

                                        override fun onCreateWindow(
                                            view: WebView,
                                            isDialog: Boolean,
                                            isUserGesture: Boolean,
                                            resultMsg: Message?
                                        ): Boolean {
                                            val bridge = WebView(view.context)
                                            bridge.webViewClient = object : WebViewClient() {
                                                override fun shouldOverrideUrlLoading(v: WebView, req: WebResourceRequest): Boolean {
                                                    val uri = req.url
                                                    val urlStr = uri.toString()
                                                    val host = uri.host.orEmpty()
                                                    when {
                                                        hasPdfExtension(urlStr) && (PortalWebSession.isMainAiubHost(host) || host == "portal.aiub.edu") -> {
                                                            mainLooper.post { activePdfUrl = urlStr }
                                                        }
                                                        PortalWebSession.isMainAiubHost(host) -> view.loadUrl(urlStr)
                                                        else -> runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                                    }
                                                    v.post { v.destroy() }
                                                    return true
                                                }
                                            }
                                            (resultMsg?.obj as? WebView.WebViewTransport)?.webView = bridge
                                            resultMsg?.sendToTarget()
                                            return true
                                        }
                                    }
                                    setDownloadListener { url, _, contentDisposition, mime, _ ->
                                        val name = URLUtil.guessFileName(url, contentDisposition, mime)
                                        if (mime.contains("pdf", ignoreCase = true) || hasPdfExtension(url) || name.endsWith(".pdf", true)) {
                                            mainLooper.post { activePdfUrl = url }
                                            return@setDownloadListener
                                        }
                                        DownloadRepository.startDownload(url, name, currentUrl)
                                        PortalWebSession.onShowToast?.invoke("Downloading $name")
                                    }
                                    noticeWebView = this
                                    bindAutoHideScroll(this)
                                    loadUrl(initialUrl)
                                }
                            },
                            update = { wv ->
                                wv.visibility = if (activePdfUrl == null) android.view.View.VISIBLE else android.view.View.INVISIBLE
                            },
                            onRelease = { wv ->
                                wv.destroy()
                                if (noticeWebView === wv) noticeWebView = null
                            }
                        )
                    }
                }

                if (activePdfUrl != null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .background(if (darkTheme) Color(0xFF0E131B) else Color(0xFFEEF2F6)),
                        contentAlignment = Alignment.Center
                    ) {
                        when {
                            fetchingPdf -> {
                                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    CircularProgressIndicator(modifier = Modifier.size(36.dp))
                                    Text("Loading PDF…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            pdfFailure != null -> {
                                NetworkErrorPlaceholder(pdfFailure ?: "Could not open PDF") {
                                    val retryUrl = activePdfUrl
                                    activePdfUrl = null
                                    activePdfUrl = retryUrl
                                }
                            }
                            cachedPdfFile != null -> {
                                val fileRef = cachedPdfFile
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        WebView(ctx).apply {
                                            setBackgroundColor(if (darkTheme) 0xFF0E131B.toInt() else 0xFFEEF2F6.toInt())
                                            settings.apply {
                                                javaScriptEnabled = true
                                                domStorageEnabled = true
                                                useWideViewPort = true
                                                loadWithOverviewMode = true
                                                setSupportZoom(true)
                                                builtInZoomControls = true
                                                displayZoomControls = false
                                                allowFileAccess = false
                                            }
                                            addJavascriptInterface(
                                                PdfViewerBridge(
                                                    mainLooper = mainLooper,
                                                    onReadyCallback = { _ -> pdfJsReady = true },
                                                    onErrorCallback = { msg -> pdfFailure = msg },
                                                    onSearchUpdate = { total, active ->
                                                        totalMatches = total
                                                        currentMatch = active
                                                    }
                                                ),
                                                "PdfViewerBridge"
                                            )
                                            webViewClient = object : WebViewClient() {
                                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                                    val u = request.url
                                                    val path = u.path.orEmpty()
                                                    if (u.scheme == "https" && u.host == "portal.aiub.edu" && path.startsWith("/__pdfjs__/")) {
                                                        return openBundledPdfAsset(ctx, path, fileRef)
                                                    }
                                                    return null
                                                }
                                            }
                                            pdfWebView = this
                                            bindAutoHideScroll(this)
                                            loadUrl("https://portal.aiub.edu/__pdfjs__/viewer.html?dark=${if (darkTheme) 1 else 0}")
                                        }
                                    },
                                    onRelease = { wv ->
                                        wv.destroy()
                                        if (pdfWebView === wv) pdfWebView = null
                                    }
                                )
                                if (!pdfJsReady) CircularProgressIndicator(modifier = Modifier.size(34.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val AIUB_EDU_MOBILE_CSS = """
html, body { max-width: 100vw !important; overflow-x: hidden !important; margin-top: 0 !important; padding-top: 0 !important; }
img, table, iframe, video { max-width: 100% !important; height: auto !important; }
.container, .container-fluid { padding-left: 12px !important; padding-right: 12px !important; width: 100% !important; max-width: 100% !important; box-sizing: border-box !important; }
#site-header, .main-header, .hero-section, #top-fix, #site-footer, footer { display: none !important; }
.events-filter-container { margin-top: 8px !important; padding-top: 4px !important; }
.events-filter-card { padding: 14px !important; border-radius: 12px !important; overflow: hidden !important; box-sizing: border-box !important; }
.ef-search-row-with-timeframe { flex-direction: column !important; align-items: stretch !important; gap: 12px !important; }
.ef-search-row-with-timeframe > .ef-search-group,
.ef-search-row-with-timeframe > .ef-group:not(.ef-search-group) { flex: 1 1 auto !important; min-width: 0 !important; width: 100% !important; max-width: 100% !important; }
.ef-timeframe-pills { width: 100% !important; max-width: 100% !important; box-sizing: border-box !important; }
.ef-pill { min-width: 0 !important; padding: 6px 4px !important; font-size: 12px !important; }
.notification { height: auto !important; min-height: 82px !important; align-items: stretch !important; border-radius: 10px !important; margin-top: 12px !important; overflow: hidden !important; }
.notification .date-custom { display: flex !important; flex-direction: column !important; justify-content: center !important; align-items: center !important; min-width: 64px !important; width: 64px !important; padding: 8px 6px !important; flex-shrink: 0 !important; line-height: 1.25 !important; border-bottom: 0 !important; }
.notification-text { padding: 10px 12px !important; min-width: 0 !important; }
.notification-text .title { font-size: 15px !important; line-height: 1.35 !important; margin-bottom: 4px !important; }
.notification-text .desc { font-size: 12.5px !important; line-height: 1.4 !important; margin-bottom: 0 !important; display: -webkit-box !important; -webkit-line-clamp: 2 !important; -webkit-box-orient: vertical !important; overflow: hidden !important; }
.notice-page, .pt-130 { padding-top: 8px !important; }
.notice-page .left-section { position: static !important; padding: 0 !important; width: 100% !important; max-width: 100% !important; }
.notice-page .date-box { padding: 14px 16px !important; margin: 4px 0 10px !important; display: flex !important; align-items: center !important; justify-content: center !important; gap: 14px !important; text-align: left !important; border-radius: 12px !important; }
.notice-page .pixel-text__text { font-size: 46px !important; line-height: 1 !important; padding: 0 !important; }
.notice-page .date-box h3 { padding: 0 !important; margin: 0 !important; font-size: 14.5px !important; line-height: 1.4 !important; text-align: left !important; }
.notice-page .notice-sticky-header { position: static !important; top: auto !important; padding-top: 0 !important; max-height: none !important; border-radius: 12px !important; overflow: hidden !important; margin-bottom: 10px !important; }
.notice-page .qa h1 { font-size: 1.25rem !important; line-height: 1.35 !important; padding: 14px 16px !important; max-height: none !important; margin: 0 !important; }
.notice-page .question-column { padding: 10px 12px !important; border-left: 0 !important; text-align: left !important; }
.notice-page .question-column a.btn, .notice-page .question-column .btn, .question-column .btn { border-radius: 10px !important; padding: 10px 14px !important; font-weight: 600 !important; line-height: 1.4 !important; margin-top: 8px !important; margin-bottom: 4px !important; width: 100% !important; display: flex !important; justify-content: center !important; align-items: center !important; text-decoration: none !important; }
.notice-page .image-column { position: static !important; top: auto !important; padding: 8px 0 18px !important; }
.notice-page .image-column > .container { border-right: 0 !important; }
"""

private const val AIUB_EDU_DARK_CSS = """
html, body, #wrap, #lqd-site-content, #lqd-contents-wrap, .notice-page, .notice-page .image-column {
  background-color: #0e131b !important;
  background-image: none !important;
  color: #e2e8f0 !important;
}
body *:not(a):not(button):not(.btn):not(.badge):not(.date-custom):not(.date-custom *):not(.ef-pill):not(.pixel-pattern):not(.date-box):not(.notice-sticky-header):not(.notification):not(.events-filter-card):not(.page-link):not(input):not(select):not(textarea):not(td):not(th):not(img):not(svg) {
  background-color: transparent !important;
  background-image: none !important;
  color: #e2e8f0 !important;
  border-color: #243044 !important;
}
.events-filter-card, .custom-select-trigger, .custom-select-options, .filter-chip {
  background-color: #141c29 !important;
  color: #e2e8f0 !important;
  border-color: #2a3547 !important;
}
.ef-search-input {
  background-color: #182233 !important;
  border-color: #2f3e56 !important;
}
.ef-search-input input { color: #e2e8f0 !important; }
.ef-search-input input::placeholder { color: #7e8fa6 !important; }
.ef-group label, .ef-results-pill { color: #93c5fd !important; }
.ef-results-pill { background-color: #17253b !important; }
.ef-timeframe-pills {
  background-color: #182233 !important;
  border: 1px solid #2a3547 !important;
}
.ef-pill {
  background-color: transparent !important;
  color: #94a3b8 !important;
}
.ef-pill.is-active, .ef-pill.active {
  background-color: #1d4ed8 !important;
  color: #ffffff !important;
  box-shadow: none !important;
}
.notice-page .left-section {
  background-color: transparent !important;
  background-image: none !important;
  border: 0 !important;
}
.notice-page .pixel-pattern, .pixel-pattern, .pixel-pattern-custom {
  background-image: none !important;
}
.notice-page .date-box, .date-box, .date-box-custom {
  background-color: #151e2c !important;
  background-image: none !important;
  border: 1px solid #2a3547 !important;
}
.notice-page .pixel-text__text, .pixel-text__text, .pixel-text__text-custom {
  background-image: none !important;
  -webkit-background-clip: border-box !important;
  background-clip: border-box !important;
  color: #60a5fa !important;
  -webkit-text-fill-color: #60a5fa !important;
}
.notice-page .date-box h3, .notice-page .date-box h3 * {
  color: #cbd5e1 !important;
}
.notice-page .notice-sticky-header {
  background-color: #131c2b !important;
  background-image: none !important;
  border: 1px solid #2a3547 !important;
  color: #f1f5f9 !important;
}
.notice-page .qa h1, .notice-page .qa h2, .notice-page h1, .notice-page h2, .notice-page h3, .notice-page h4, .notice-page h4 .muted, .notification-text .title {
  color: #f1f5f9 !important;
}
.notice-page .question-column p,
.notice-page .question-column li,
.notice-page .question-column span,
.notice-page .question-column div:not(.notice-sticky-header),
.notice-page .question-column [style*="rgb(33, 37, 41)"],
.notice-page .question-column [style*="rgb(0, 0, 0)"],
.notice-page .question-column [style*="#000"] {
  color: #dbe4f0 !important;
}
.notice-page .question-column [style*="rgb(0, 0, 255)"],
.notice-page .question-column [style*="rgb(0, 0, 255)"] *,
.notice-page .question-column [style*="#0000ff"],
.notice-page .question-column [style*="#0000ff"] * {
  color: #60a5fa !important;
}
.notice-page .question-column table td,
.notice-page .question-column table th {
  background-color: #141c29 !important;
  color: #e2e8f0 !important;
  border-color: #2a3547 !important;
}
a { color: #60a5fa !important; }
a.btn, .btn, .btn-primary, .btn-default, .btn-info, .btn-success, .btn-warning, .btn-danger {
  background-color: #17253b !important;
  background-image: none !important;
  color: #93c5fd !important;
  border: 1px solid #3b82f6 !important;
  box-shadow: none !important;
}
a.btn *, .btn *, .btn-primary * { color: inherit !important; }
a.btn:hover, a.btn:focus, a.btn:active, .btn-primary:hover, .btn-primary:focus, .btn-primary:active {
  background-color: #1d4ed8 !important;
  color: #ffffff !important;
  border-color: #60a5fa !important;
}
.notification, .notice-page .notification {
  background-color: #141c29 !important;
  border: 1px solid #243044 !important;
}
.notification-text, .notice-page .notification-text, .notice-page .notification-text a {
  color: #e2e8f0 !important;
}
.notification-text .desc {
  color: #94a3b8 !important;
}
.notification:hover .notification-text, .notice-page .notification:hover .notification-text {
  background-color: #1b2638 !important;
  color: #93c5fd !important;
}
.notification:hover .info-link div {
  background: rgba(14, 19, 27, 0.85) !important;
  color: #93c5fd !important;
  text-shadow: none !important;
}
.date-custom, .notice-page .date-custom, .date-custom.high, .date-custom.medium, .date-custom.low,
.notification .date-custom, .notification .pixel-pattern {
  background-image: none !important;
  background-color: #172a4a !important;
  color: #ffffff !important;
  border: 0 !important;
  border-right: 1px solid #2b4a7a !important;
  border-bottom: 0 !important;
}
.date-custom.high, .notice-page .date-custom.high {
  background-color: #1d3a6e !important;
}
.date-custom.medium, .notice-page .date-custom.medium {
  background-color: #172f59 !important;
}
.date-custom *, .notice-page .date-custom * {
  color: #ffffff !important;
}
.pagination .page-link, .pager li a {
  background-color: #141c29 !important;
  color: #93c5fd !important;
  border-color: #2a3547 !important;
}
.pagination li.page-item.active > a {
  background-color: #1d4ed8 !important;
  color: #ffffff !important;
  border-color: #3b82f6 !important;
}
input, select, textarea { background: #1a2332 !important; color: #f8fafc !important; border: 1px solid #334155 !important; }
"""
