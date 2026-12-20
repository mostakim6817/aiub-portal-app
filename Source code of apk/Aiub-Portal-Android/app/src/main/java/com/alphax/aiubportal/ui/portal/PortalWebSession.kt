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
import com.alphax.aiubportal.core.offline.CachedHomeArchive
import com.alphax.aiubportal.core.offline.isSafeStudentPortalPath
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperCourse
import com.alphax.aiubportal.core.registration.RegistrationHelperExecutionState
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.components.emitHapticPulse
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale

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
    private const val HOME_DASHBOARD_URL = "https://portal.aiub.edu/Student/Home/Index/5"
    private const val OFFLINE_HOME_ARCHIVE_FILE_NAME = "offline-portal-home.mht"
    private const val MAX_CACHED_WEB_ARCHIVE_BYTES = 24 * 1024 * 1024

    private lateinit var appContext: Context

    var preferences: AppPreferences? = null
        private set

    var activeWebView: WebView? = null
        private set

    @Volatile
    private var cachedHomeArchiveBytes: ByteArray? = null

    @Volatile
    private var cachedHomeArchiveStudentId: String? = null

    @Volatile
    private var cachedHomeArchiveSavedAtMillis: Long = 0L

    @Volatile
    private var offlineArchiveFileUrl: String? = null

    @Volatile
    private var offlineArchiveOriginalUrl: String? = null

    @Volatile
    private var offlineArchiveLoaded = false

    @Volatile
    private var offlineArchiveLoadGeneration = 0L

    @Volatile
    private var archiveCaptureInProgress = false

    @Volatile
    private var internetAvailable = true

    @Volatile
    var onCapturePortalHomeArchive: ((ByteArray) -> Unit)? = null

    @Volatile
    var onOfflinePortalNavigation: ((String, String) -> Unit)? = null

    var pullToRefresh: SwipeRefreshLayout? = null

    var darkThemeActive = false
        private set

    private var needsReloadAfterConfig = false

    @Volatile
    var swipeRefreshLocked = false

    @Volatile
    private var lastBarAnimMillis = 0L

    val webViewGeneration = MutableStateFlow(0L)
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
    val offlineActionOpen = MutableStateFlow(false)

    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val registrationHelperHandler = Handler(Looper.getMainLooper())
    private var registrationHelperGeneration = 0L
    private var registrationHelperTickInFlight = false
    private var registrationHelperNextClicked = false
    private var registrationHelperStartedOnCourseList = false
    private var registrationHelperNextPollAt = 0L
    private var registrationHelperPreviousRefreshLock = false
    private var registrationHelperConfigJson = ""
    private var registrationHelperPlan: List<RegistrationHelperCourse> = emptyList()
    private var registrationHelperTransientErrors = 0
    private var registrationHelperPendingRunnable: Runnable? = null
    private val registrationHelperFinished = LinkedHashMap<String, String>()
    private val registrationHelperLoadTimes = LinkedHashMap<String, Long>()
    private val registrationHelperSelectionAttempts = LinkedHashMap<String, Pair<String, Long>>()
    private val registrationHelperCooldownObservedAt = LinkedHashMap<String, Long>()

    val registrationHelperState = MutableStateFlow(RegistrationHelperExecutionState())

    var onShowToast: ((String) -> Unit)? = null
    var onSessionTimedOut: (() -> Unit)? = null
    var onOpenFilePicker: ((WebChromeClient.FileChooserParams, ValueCallback<Array<Uri>>) -> Boolean)? = null
    var onRequestSettingsTab: (() -> Unit)? = null
    var onSettingsSyncedFromWeb: (() -> Unit)? = null
    var onOpenInAppNotice: ((String, String) -> Unit)? = null

    fun attachPreferences(prefs: AppPreferences) {
        preferences = prefs
        setRegistrationHelperEnabled(prefs.registrationHelperEnabled)
    }

    fun setInternetAvailable(available: Boolean) {
        val wasAvailable = internetAvailable
        internetAvailable = available
        if (!wasAvailable && available && (offlineArchiveLoaded || errorText.value != null)) {
            activeWebView?.post {
                val webView = activeWebView ?: return@post
                if (internetAvailable && (offlineArchiveLoaded || errorText.value != null)) {
                    offlineArchiveLoaded = false
                    errorText.value = null
                    pushCookiesToWebView()
                    webView.loadUrl(HOME_DASHBOARD_URL)
                }
            }
        }
    }

    fun setCachedHomeArchive(archive: CachedHomeArchive?) {
        if (archive == null) {
            clearCachedHomeArchive()
            return
        }
        val alreadyShowingThisArchive = offlineArchiveLoaded &&
            cachedHomeArchiveSavedAtMillis == archive.savedAtMillis &&
            cachedHomeArchiveStudentId.equals(archive.studentId, ignoreCase = true)
        cachedHomeArchiveBytes = archive.archiveBytes.copyOf()
        cachedHomeArchiveStudentId = archive.studentId
        cachedHomeArchiveSavedAtMillis = archive.savedAtMillis
        val webView = activeWebView ?: return
        if (!internetAvailable && !alreadyShowingThisArchive) {
            loadCachedHomeArchiveInto(webView, archive.archiveBytes, archive.studentId, archive.savedAtMillis)
        }
    }

    fun loadCachedHomeArchive(archiveBytes: ByteArray, studentId: String, savedAtMillis: Long): Boolean {
        if (archiveBytes.isEmpty()) return false
        cachedHomeArchiveBytes = archiveBytes.copyOf()
        cachedHomeArchiveStudentId = studentId
        cachedHomeArchiveSavedAtMillis = savedAtMillis
        val webView = activeWebView ?: return true
        return loadCachedHomeArchiveInto(webView, archiveBytes, studentId, savedAtMillis)
    }

    fun clearCachedHomeArchive() {
        synchronized(this) { offlineArchiveLoadGeneration += 1L }
        cachedHomeArchiveBytes = null
        cachedHomeArchiveStudentId = null
        cachedHomeArchiveSavedAtMillis = 0L
        offlineArchiveLoaded = false
        offlineArchiveFileUrl = null
        offlineArchiveOriginalUrl = null
        deleteOfflineArchiveFiles()
        activeWebView?.let { webView ->
            if (webView.url?.startsWith("file:", ignoreCase = true) == true) {
                webView.post { webView.loadUrl("about:blank") }
            }
        }
    }

    fun isDisplayingCachedHomeArchive(): Boolean = offlineArchiveLoaded

    private fun deleteOfflineArchiveFiles() {
        runCatching {
            val archiveFileName = OFFLINE_HOME_ARCHIVE_FILE_NAME
            appContext.cacheDir.listFiles()
                ?.filter { it.name == archiveFileName || it.name.startsWith("$archiveFileName.") }
                ?.forEach { it.delete() }
        }
    }

    private fun loadCachedHomeArchiveInto(
        webView: WebView,
        archiveBytes: ByteArray,
        studentId: String,
        savedAtMillis: Long
    ): Boolean {
        if (archiveBytes.isEmpty()) return false
        val archiveFile = runCatching { File(appContext.cacheDir, OFFLINE_HOME_ARCHIVE_FILE_NAME) }.getOrNull()
            ?: return false
        val archiveUrl = Uri.fromFile(archiveFile).toString()
        val loadGeneration = synchronized(this) {
            offlineArchiveLoadGeneration += 1L
            offlineArchiveLoadGeneration
        }
        val temporaryFile = File(archiveFile.parentFile, "${archiveFile.name}.$loadGeneration.tmp")
        offlineArchiveFileUrl = archiveUrl
        offlineArchiveOriginalUrl = HOME_DASHBOARD_URL
        offlineArchiveLoaded = true
        cachedHomeArchiveStudentId = studentId
        cachedHomeArchiveSavedAtMillis = savedAtMillis
        activeUrl.value = HOME_DASHBOARD_URL
        errorText.value = null
        initialLoadComplete.value = false

        backgroundScope.launch(Dispatchers.IO) {
            var writeSucceeded = false
            try {
                temporaryFile.writeBytes(archiveBytes)
                synchronized(this@PortalWebSession) {
                    if (loadGeneration == offlineArchiveLoadGeneration) {
                        try {
                            java.nio.file.Files.move(
                                temporaryFile.toPath(),
                                archiveFile.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                                java.nio.file.StandardCopyOption.ATOMIC_MOVE
                            )
                        } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                            java.nio.file.Files.move(
                                temporaryFile.toPath(),
                                archiveFile.toPath(),
                                java.nio.file.StandardCopyOption.REPLACE_EXISTING
                            )
                        }
                        writeSucceeded = true
                    }
                }
            } catch (_: Throwable) {
                writeSucceeded = false
            } finally {
                temporaryFile.delete()
            }
            Handler(Looper.getMainLooper()).post {
                if (loadGeneration != offlineArchiveLoadGeneration || activeWebView !== webView) return@post
                if (writeSucceeded && offlineArchiveLoaded) {
                    webView.loadUrl(archiveUrl)
                } else if (!writeSucceeded) {
                    offlineArchiveLoaded = false
                    errorText.value = "Couldn't open the saved portal Home page."
                    initialLoadComplete.value = true
                    loadFraction.value = 1f
                }
            }
        }
        return true
    }

    fun setRegistrationHelperEnabled(enabled: Boolean) {
        if (!enabled) {
            stopRegistrationHelperInternal("Registration Helper is off.")
            registrationHelperState.value = RegistrationHelperExecutionState(
                enabled = false,
                running = false,
                status = "Registration Helper is off. Saved course data is kept on this device."
            )
            return
        }

        val current = registrationHelperState.value
        registrationHelperState.value = current.copy(
            enabled = true,
            status = if (current.running) current.status else "Ready. Open Registration, then tap Start."
        )
    }

    fun saveRegistrationHelperConfig(canonicalJson: String) {
        preferences?.registrationHelperConfigJson = canonicalJson
        if (registrationHelperState.value.running) {
            stopRegistrationHelperInternal("Course plan updated. Tap Start to use the new plan.")
        }
        if (registrationHelperState.value.enabled) {
            registrationHelperState.value = registrationHelperState.value.copy(
                status = "Course plan saved and validated. Ready to start.",
                progress = ""
            )
        }
    }

    fun startRegistrationHelper() {
        if (preferences?.registrationHelperEnabled != true) {
            registrationHelperState.value = registrationHelperState.value.copy(
                enabled = false,
                running = false,
                status = "Turn on Registration Helper in Settings first."
            )
            onShowToast?.invoke("Turn on Registration Helper in Settings first")
            return
        }

        val validation = RegistrationHelperConfigParser.validateAndNormalize(
            preferences?.registrationHelperConfigJson.orEmpty()
        )
        val config = validation.config
        if (config == null) {
            val message = validation.errorMessage ?: "Save a valid course plan in Settings first."
            registrationHelperState.value = registrationHelperState.value.copy(
                enabled = true,
                running = false,
                status = message,
                progress = ""
            )
            onShowToast?.invoke(message)
            return
        }

        val webView = activeWebView
        val pageUrl = webView?.url?.takeIf { it.isNotBlank() } ?: activeUrl.value
        if (webView == null || !isSupportedRegistrationUrl(pageUrl)) {
            val message = "Open the Registration start or course-list page, then tap Start."
            registrationHelperState.value = registrationHelperState.value.copy(
                enabled = true,
                running = false,
                status = message,
                progress = ""
            )
            onShowToast?.invoke(message)
            return
        }

        registrationHelperHandler.removeCallbacksAndMessages(null)
        registrationHelperGeneration++
        registrationHelperTickInFlight = false
        registrationHelperNextClicked = false
        registrationHelperStartedOnCourseList = isCourseListUrl(pageUrl)
        registrationHelperNextPollAt = 0L
        registrationHelperPreviousRefreshLock = swipeRefreshLocked
        registrationHelperConfigJson = config.canonicalJson
        registrationHelperPlan = config.courses
        registrationHelperTransientErrors = 0
        registrationHelperFinished.clear()
        registrationHelperLoadTimes.clear()
        registrationHelperSelectionAttempts.clear()
        registrationHelperCooldownObservedAt.clear()
        swipeRefreshLocked = true
        topBarVisible.value = true
        registrationHelperState.value = RegistrationHelperExecutionState(
            enabled = true,
            running = true,
            status = "Checking the Registration page…",
            progress = "0 / ${config.courseCount} courses"
        )
        scheduleRegistrationHelperTick(0L)
    }

    fun stopRegistrationHelper() {
        stopRegistrationHelperInternal("Stopped. Completed section selections were left in place.")
    }

    fun isRegistrationHelperRunning(): Boolean = registrationHelperState.value.running

    fun reloadIfRegistrationHelperStopped(): Boolean {
        if (registrationHelperState.value.running) {
            onShowToast?.invoke("Stop Registration Helper before refreshing this page.")
            return false
        }
        activeWebView?.reload()
        return true
    }

    private fun stopRegistrationHelperInternal(status: String) {
        val wasRunning = registrationHelperState.value.running
        registrationHelperGeneration++
        registrationHelperHandler.removeCallbacksAndMessages(null)
        registrationHelperPendingRunnable = null
        registrationHelperTickInFlight = false
        if (wasRunning) {
            swipeRefreshLocked = registrationHelperPreviousRefreshLock
            pullToRefresh?.isRefreshing = false
        }
        topBarVisible.value = true
        val enabled = preferences?.registrationHelperEnabled ?: registrationHelperState.value.enabled
        registrationHelperState.value = registrationHelperState.value.copy(
            enabled = enabled,
            running = false,
            status = status,
            progress = helperProgress()
        )
    }

    private fun scheduleRegistrationHelperTick(delayMillis: Long) {
        if (!registrationHelperState.value.running) return
        registrationHelperPendingRunnable?.let { registrationHelperHandler.removeCallbacks(it) }
        val generation = registrationHelperGeneration
        val runnable = Runnable {
            registrationHelperPendingRunnable = null
            if (generation == registrationHelperGeneration && registrationHelperState.value.running) {
                tickRegistrationHelper(generation)
            }
        }
        registrationHelperPendingRunnable = runnable
        registrationHelperHandler.postDelayed(runnable, delayMillis.coerceAtLeast(0L))
    }

    private fun tickRegistrationHelper(generation: Long) {
        if (!registrationHelperState.value.running || registrationHelperTickInFlight) return
        val webView = activeWebView
        if (webView == null) {
            stopRegistrationHelperInternal("Portal page closed. Start again after opening Registration.")
            return
        }

        registrationHelperTickInFlight = true
        val requestedUrl = webView.url.orEmpty()
        webView.evaluateJavascript(RegistrationHelperScripts.SURVEY_PAGE) { raw ->
            if (generation != registrationHelperGeneration || !registrationHelperState.value.running) return@evaluateJavascript
            registrationHelperTickInFlight = false
            val currentUrl = activeWebView?.url.orEmpty()
            if (requestedUrl.isNotBlank() && currentUrl.isNotBlank() && requestedUrl != currentUrl) {
                scheduleRegistrationHelperTick(250L)
                return@evaluateJavascript
            }
            val survey = decodeHelperResult(raw)
            if (survey == null) {
                registrationHelperTransientErrors++
                if (registrationHelperTransientErrors >= 5) {
                    stopRegistrationHelperInternal("Could not read the portal page safely. Check the page and tap Start again.")
                } else {
                    scheduleRegistrationHelperTick(1_000L)
                }
                return@evaluateJavascript
            }
            registrationHelperTransientErrors = 0

            when (survey.optString("page")) {
                "list" -> {
                    val timer = if (survey.isNull("timer")) null else survey.optDouble("timer", Double.NaN)
                    if (timer == null || !timer.isFinite()) {
                        updateRegistrationHelperStatus("Waiting for the portal countdown…")
                        scheduleRegistrationHelperTick(1_000L)
                    } else if (timer > 0.0) {
                        updateRegistrationHelperStatus("Portal countdown: ${timer.toInt()}s. Keep this page open; do not refresh.")
                        scheduleRegistrationHelperTick(1_000L)
                    } else {
                        runRegistrationHelperCourseTick(generation)
                    }
                }
                "first" -> handleRegistrationFirstPage(survey.optBoolean("next"), generation)
                "loading" -> {
                    updateRegistrationHelperStatus("Waiting for the Registration course list…")
                    scheduleRegistrationHelperTick(1_000L)
                }
                "other-registration" -> {
                    stopRegistrationHelperInternal("This Registration page is not supported. No further action was taken.")
                }
                else -> {
                    val currentUrl = activeWebView?.url.orEmpty().ifBlank { requestedUrl }
                    stopRegistrationHelperInternal(
                        if (currentUrl.isNotBlank() && !isSupportedRegistrationUrl(currentUrl)) {
                            "Stopped because the portal left Registration. No final confirmation was submitted."
                        } else {
                            "Registration page not detected. Open the Registration page and tap Start again."
                        }
                    )
                }
            }
        }
    }

    private fun handleRegistrationFirstPage(nextVisible: Boolean, generation: Long) {
        if (registrationHelperStartedOnCourseList) {
            stopRegistrationHelperInternal("Stopped because the page returned to Registration start. No action was repeated.")
            return
        }
        if (registrationHelperNextClicked) {
            updateRegistrationHelperStatus("Next was activated once. Waiting for the portal course list; do not refresh.")
            scheduleRegistrationHelperTick(1_000L)
            return
        }
        val now = System.currentTimeMillis()
        if (now < registrationHelperNextPollAt) {
            scheduleRegistrationHelperTick(registrationHelperNextPollAt - now)
            return
        }
        if (!nextVisible) {
            updateRegistrationHelperStatus("Waiting for the portal Next button…")
            registrationHelperNextPollAt = now + 5_000L
            scheduleRegistrationHelperTick(5_000L)
            return
        }

        registrationHelperNextClicked = true
        updateRegistrationHelperStatus("Next is available. Opening the course list once…")
        val webView = activeWebView ?: run {
            stopRegistrationHelperInternal("Portal page closed before Next could be activated.")
            return
        }
        webView.evaluateJavascript(RegistrationHelperScripts.CLICK_NEXT_ONCE) { raw ->
            if (generation != registrationHelperGeneration || !registrationHelperState.value.running) return@evaluateJavascript
            val clicked = decodeHelperResult(raw)?.optBoolean("clicked", false) == true
            if (clicked) {
                registrationHelperNextPollAt = Long.MAX_VALUE
                updateRegistrationHelperStatus("Next activated once. Waiting for the portal’s 60-second timer; do not refresh.")
                scheduleRegistrationHelperTick(1_000L)
            } else {
                registrationHelperNextClicked = false
                registrationHelperNextPollAt = System.currentTimeMillis() + 5_000L
                updateRegistrationHelperStatus("Next changed before it could be activated. Checking again in 5 seconds…")
                scheduleRegistrationHelperTick(5_000L)
            }
        }
    }

    private fun runRegistrationHelperCourseTick(generation: Long) {
        val webView = activeWebView ?: run {
            stopRegistrationHelperInternal("Portal page closed. Completed selections were left in place.")
            return
        }
        registrationHelperTickInFlight = true
        val requestedUrl = webView.url.orEmpty()
        val script = RegistrationHelperScripts.processCourseList(
            registrationHelperConfigJson,
            registrationHelperRuntimeJson()
        )
        webView.evaluateJavascript(script) { raw ->
            if (generation != registrationHelperGeneration || !registrationHelperState.value.running) return@evaluateJavascript
            registrationHelperTickInFlight = false
            val currentUrl = activeWebView?.url.orEmpty()
            if (requestedUrl.isNotBlank() && currentUrl.isNotBlank() && requestedUrl != currentUrl) {
                scheduleRegistrationHelperTick(250L)
                return@evaluateJavascript
            }
            val result = decodeHelperResult(raw)
            if (result == null) {
                handleRegistrationHelperTransientFailure("Could not read the course list safely.")
                return@evaluateJavascript
            }
            handleRegistrationHelperCourseResult(result)
        }
    }

    private fun handleRegistrationHelperCourseResult(result: JSONObject) {
        val kind = result.optString("kind")
        val course = result.optString("course").trim().uppercase(Locale.ROOT)
        val reason = result.optString("reason").ifBlank { "" }
        when (kind) {
            "waiting-timer" -> {
                val seconds = result.optInt("timer", 0)
                updateRegistrationHelperStatus("Portal countdown: ${seconds}s. Keep this page open; do not refresh.")
                scheduleRegistrationHelperTick(1_000L)
            }
            "page-loading", "timer-unknown", "course-data-loading" -> {
                updateRegistrationHelperStatus("Waiting for the course list to finish loading…")
                scheduleRegistrationHelperTick(1_000L)
            }
            "info-dismissed" -> {
                updateRegistrationHelperStatus("Information note closed. Checking configured courses…")
                scheduleRegistrationHelperTick(600L)
            }
            "cooldown-dismissed" -> {
                updateRegistrationHelperStatus("Cooldown notice closed. Waiting for this course’s own timer.")
                scheduleRegistrationHelperTick(1_000L)
            }
            "popup-blocked", "unexpected-dialog" -> {
                stopRegistrationHelperInternal(result.optString("message").ifBlank { "A portal dialog needs your attention. Automation stopped safely." })
                onShowToast?.invoke("Registration Helper paused for a portal dialog")
            }
            "course-not-found" -> {
                finishRegistrationHelperCourse(course, "skipped", "Skipped $course — it was not found in the course list.")
            }
            "course-done" -> {
                finishRegistrationHelperCourse(course, "selected", "$course is complete. Continuing with the next course.")
            }
            "course-skipped" -> {
                finishRegistrationHelperCourse(course, "skipped", "Skipped $course — $reason")
            }
            "cooldown-observed" -> {
                registrationHelperCooldownObservedAt.putIfAbsent(course, System.currentTimeMillis())
                updateRegistrationHelperStatus("Checking $course’s Load Section cooldown…")
                scheduleRegistrationHelperTick(1_000L)
            }
            "load-clicked" -> {
                registrationHelperLoadTimes[course] = System.currentTimeMillis()
                registrationHelperCooldownObservedAt.remove(course)
                updateRegistrationHelperStatus("Loading sections for $course. Its cooldown is tracked separately.")
                scheduleRegistrationHelperTick(1_000L)
            }
            "section-clicked" -> {
                val section = result.optString("section").trim().uppercase(Locale.ROOT)
                registrationHelperSelectionAttempts[course] = section to System.currentTimeMillis()
                updateRegistrationHelperStatus("Requesting $course — section $section. Waiting for portal confirmation…")
                scheduleRegistrationHelperTick(1_000L)
            }
            "waiting-courses" -> {
                val message = result.optString("message").ifBlank { "Waiting for a course cooldown." }
                val remaining = result.optLong("remainingMs", 0L)
                val suffix = if (remaining > 0L) " (${((remaining + 999L) / 1_000L)}s)" else ""
                updateRegistrationHelperStatus("${result.optString("course").ifBlank { "Course" }}: $message$suffix")
                scheduleRegistrationHelperTick(1_000L)
            }
            "load-control-missing", "page-not-ready" -> {
                handleRegistrationHelperTransientFailure(
                    result.optString("course").ifBlank { "Course list" } + ": waiting for the correct Load Section control."
                )
            }
            "invalid-plan" -> stopRegistrationHelperInternal("The saved course plan is invalid. Update it in Settings.")
            "script-error" -> handleRegistrationHelperTransientFailure(
                "The portal layout could not be read safely: ${result.optString("message").take(120)}"
            )
            "all-complete" -> finishRegistrationHelperRun()
            else -> {
                handleRegistrationHelperTransientFailure("Waiting for the Registration page to become ready…")
            }
        }
    }

    private fun finishRegistrationHelperCourse(course: String, outcome: String, status: String) {
        if (course.isNotBlank()) registrationHelperFinished[course] = outcome
        registrationHelperTransientErrors = 0
        updateRegistrationHelperStatus(status)
        scheduleRegistrationHelperTick(250L)
    }

    private fun handleRegistrationHelperTransientFailure(message: String) {
        registrationHelperTransientErrors++
        if (registrationHelperTransientErrors >= 8) {
            stopRegistrationHelperInternal("$message Automation stopped without changing any additional selections.")
        } else {
            updateRegistrationHelperStatus(message)
            scheduleRegistrationHelperTick(1_000L)
        }
    }

    private fun finishRegistrationHelperRun() {
        val selected = registrationHelperFinished.values.count { it == "selected" }
        val skipped = registrationHelperFinished.values.count { it == "skipped" }
        val summary = "Finished. $selected complete; $skipped skipped. Review the portal before submitting registration."
        stopRegistrationHelperInternal(summary)
    }

    private fun updateRegistrationHelperStatus(status: String) {
        val current = registrationHelperState.value
        registrationHelperState.value = current.copy(
            enabled = preferences?.registrationHelperEnabled ?: current.enabled,
            running = true,
            status = status,
            progress = helperProgress()
        )
    }

    private fun helperProgress(): String = if (registrationHelperPlan.isEmpty()) "" else
        "${registrationHelperFinished.size} / ${registrationHelperPlan.size} courses"

    private fun registrationHelperRuntimeJson(): String {
        val finished = JSONObject()
        registrationHelperFinished.forEach { (name, outcome) -> finished.put(name, outcome) }
        val loads = JSONObject()
        registrationHelperLoadTimes.forEach { (name, time) -> loads.put(name, time) }
        val attempts = JSONObject()
        registrationHelperSelectionAttempts.forEach { (name, attempt) ->
            attempts.put(name, JSONObject().put("section", attempt.first).put("at", attempt.second))
        }
        val observed = JSONObject()
        registrationHelperCooldownObservedAt.forEach { (name, time) -> observed.put(name, time) }
        return JSONObject()
            .put("finished", finished)
            .put("loadTimes", loads)
            .put("selectionAttempts", attempts)
            .put("cooldownObservedAt", observed)
            .toString()
    }

    private fun decodeHelperResult(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val decoded = runCatching { JSONArray("[$raw]").optString(0) }.getOrNull() ?: raw
        return runCatching { JSONObject(decoded) }.getOrNull()
    }

    private fun isSupportedRegistrationUrl(url: String): Boolean {
        val path = runCatching { Uri.parse(url).path.orEmpty().trimEnd('/').lowercase(Locale.ROOT) }.getOrDefault("")
        return path == "/student/registration" || path == "/student/registration/select2" ||
            path.startsWith("/student/registration/select2/")
    }

    private fun isCourseListUrl(url: String): Boolean {
        val path = runCatching { Uri.parse(url).path.orEmpty().trimEnd('/').lowercase(Locale.ROOT) }.getOrDefault("")
        return path == "/student/registration/select2" || path.startsWith("/student/registration/select2/")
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
        if (needsReloadAfterConfig && !registrationHelperState.value.running) {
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

    /** Opens a same-origin Student route in the already-authenticated WebView session. */
    fun openPortalAction(portalPath: String): Boolean {
        val rawPath = portalPath.trim()
        if (!isSafeStudentPortalPath(rawPath)) return false
        val target = Uri.parse(PortalSessionClient.resolvePortalUrl(rawPath))
        val targetPath = target.encodedPath.orEmpty()
        if (!target.host.equals("portal.aiub.edu", ignoreCase = true) ||
            !isSafeStudentPortalPath(targetPath)
        ) return false
        val webView = activeWebView ?: return false
        offlineActionOpen.value = true
        topBarVisible.value = true
        lastBarAnimMillis = System.currentTimeMillis()
        webView.post { webView.loadUrl(target.toString()) }
        return true
    }

    fun handlePortalBack() {
        val webView = activeWebView ?: return
        if (offlineActionOpen.value) {
            returnToPortalHome()
        } else if (!(offlineArchiveLoaded && isCachedArchiveUrl(webView.url)) && webView.canGoBack()) {
            webView.goBack()
        }
    }

    fun reloadPortalHomeForPendingAction() {
        val webView = activeWebView ?: return
        webView.post {
            val urlNow = webView.url ?: activeUrl.value
            if (isHomeDashboardUrl(urlNow)) webView.reload() else returnToPortalHome()
        }
    }

    fun returnToPortalHome(preferLive: Boolean = internetAvailable) {
        if (preferLive) pushCookiesToWebView()
        offlineActionOpen.value = false
        if (registrationHelperState.value.running) {
            stopRegistrationHelperInternal("Stopped because you returned to the portal home page. Existing selections were left in place.")
        }
        topBarVisible.value = true
        lastBarAnimMillis = System.currentTimeMillis()
        drawerExpanded.value = false
        val wv = activeWebView ?: return
        wv.post {
            wv.evaluateJavascript("window.__aiubToggleMenuDrawer && window.__aiubToggleMenuDrawer(false);", null)
            val urlNow = wv.url ?: activeUrl.value
            val archiveBytes = cachedHomeArchiveBytes
            if (isCachedArchiveUrl(urlNow)) {
                activeUrl.value = offlineArchiveOriginalUrl ?: HOME_DASHBOARD_URL
                if (preferLive) {
                    offlineArchiveLoaded = false
                    wv.loadUrl(HOME_DASHBOARD_URL)
                } else {
                    wv.evaluateJavascript("window.scrollTo({top: 0, behavior: 'smooth'});", null)
                }
                return@post
            }
            if (!preferLive && archiveBytes != null) {
                loadCachedHomeArchiveInto(
                    wv,
                    archiveBytes,
                    cachedHomeArchiveStudentId.orEmpty(),
                    cachedHomeArchiveSavedAtMillis
                )
                return@post
            }
            if (isHomeDashboardUrl(urlNow)) {
                wv.evaluateJavascript("window.scrollTo({top: 0, behavior: 'smooth'});", null)
                return@post
            }
            if (preferLive) {
                runCatching {
                    val history = wv.copyBackForwardList()
                    val idx = history.currentIndex
                    for (i in (idx - 1) downTo 0) {
                        val prev = history.getItemAtIndex(i)?.url ?: continue
                        if (!isCachedArchiveUrl(prev) && isHomeDashboardUrl(prev)) {
                            val delta = i - idx
                            if (wv.canGoBackOrForward(delta)) {
                                wv.goBackOrForward(delta)
                                return@post
                            }
                            break
                        }
                    }
                }
                wv.loadUrl(HOME_DASHBOARD_URL)
            } else if (archiveBytes != null) {
                loadCachedHomeArchiveInto(
                    wv,
                    archiveBytes,
                    cachedHomeArchiveStudentId.orEmpty(),
                    cachedHomeArchiveSavedAtMillis
                )
            }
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

    private fun isCachedArchiveUrl(url: String?): Boolean {
        val expectedUrl = offlineArchiveFileUrl ?: return false
        if (url.isNullOrBlank()) return false
        if (url == expectedUrl) return true
        return runCatching {
            val requestedUri = Uri.parse(url)
            requestedUri.scheme.equals("file", ignoreCase = true) &&
                requestedUri.path == Uri.parse(expectedUrl).path
        }.getOrDefault(false)
    }

    private fun displayPortalUrl(url: String?): String? =
        if (isCachedArchiveUrl(url)) offlineArchiveOriginalUrl ?: HOME_DASHBOARD_URL else url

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
                if (scheme == "file" && isCachedArchiveUrl(urlStr)) return false
                if (scheme == "http" || scheme == "https") {
                    val host = uri.host ?: return true
                    if (offlineArchiveLoaded && !internetAvailable &&
                        host.equals("portal.aiub.edu", ignoreCase = true)
                    ) {
                        if (isHomeDashboardUrl(urlStr)) {
                            returnToPortalHome(preferLive = false)
                            return true
                        }
                        val studentPath = uri.encodedPath.orEmpty() +
                            uri.encodedQuery?.let { "?$it" }.orEmpty()
                        if (isSafeStudentPortalPath(studentPath)) {
                            onOfflinePortalNavigation?.invoke(
                                studentPath,
                                resolveSectionTitle(urlStr, "Portal page")
                            )
                            return true
                        }
                    }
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
                val showingArchive = isCachedArchiveUrl(url)
                activeUrl.value = displayPortalUrl(url).orEmpty()
                backAvailable.value = !showingArchive && view.canGoBack()
                forwardAvailable.value = !showingArchive && view.canGoForward()
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                if (!isCachedArchiveUrl(url)) offlineArchiveLoaded = false
                errorText.value = null
                initialLoadComplete.value = false
                loadFraction.value = 0.05f
                if (registrationHelperState.value.running) {
                    swipeRefreshLocked = true
                    if (!url.isNullOrBlank() && !isSupportedRegistrationUrl(url)) {
                        stopRegistrationHelperInternal("Stopped because the portal left Registration. No final confirmation was submitted.")
                    }
                } else {
                    swipeRefreshLocked = false
                }
                drawerExpanded.value = false
                topBarVisible.value = true
                lastBarAnimMillis = System.currentTimeMillis()
                if (!url.isNullOrBlank()) activeUrl.value = displayPortalUrl(url).orEmpty()
                registrationHelperTickInFlight = false
                val printView = displayPortalUrl(url)?.lowercase()?.contains("/print") == true
                view.settings.useWideViewPort = printView
                view.settings.loadWithOverviewMode = printView
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
            }

            override fun onPageCommitVisible(view: WebView, url: String?) {
                val displayUrl = displayPortalUrl(url)
                val printView = displayUrl?.lowercase()?.contains("/print") == true
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
                view.evaluateJavascript(if (printView) JS_PRINT_ADAPTER else JS_FIX_VIEWPORT, null)
            }

            override fun onPageFinished(view: WebView, url: String?) {
                loadFraction.value = 1f
                initialLoadComplete.value = true
                pullToRefresh?.isRefreshing = false
                val showingArchive = isCachedArchiveUrl(url)
                backAvailable.value = !showingArchive && view.canGoBack()
                forwardAvailable.value = !showingArchive && view.canGoForward()
                val displayUrl = displayPortalUrl(url).orEmpty()
                activeUrl.value = displayUrl
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
                view.evaluateJavascript(jsFallbackInjector(displayUrl), null)
                if (!isCachedArchiveUrl(url)) {
                    verifySessionStillActive()
                    if (internetAvailable && isHomeDashboardUrl(displayUrl)) {
                        capturePortalHomeArchive(view, displayUrl)
                    }
                }
                registrationHelperTickInFlight = false
                if (registrationHelperState.value.running) scheduleRegistrationHelperTick(350L)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, err: WebResourceError) {
                val requestUrl = request.url.toString()
                val isArchiveRequest = isCachedArchiveUrl(requestUrl)
                val isUnrelatedFileRequest = request.url.scheme.equals("file", ignoreCase = true) && !isArchiveRequest
                if (request.isForMainFrame && !isUnrelatedFileRequest &&
                    (!offlineArchiveLoaded || isArchiveRequest)
                ) {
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
            if (registrationHelperState.value.running) {
                if (!topBarVisible.value) {
                    topBarVisible.value = true
                    lastBarAnimMillis = now
                }
                return@setOnScrollChangeListener
            }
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

        activeWebView = wv
        val savedHomeArchive = cachedHomeArchiveBytes
        if (savedHomeArchive != null && !internetAvailable) {
            loadCachedHomeArchiveInto(
                wv,
                savedHomeArchive,
                cachedHomeArchiveStudentId.orEmpty(),
                cachedHomeArchiveSavedAtMillis
            )
        } else {
            offlineArchiveLoaded = false
            wv.loadUrl(initialUrl)
        }
        return wv
    }

    private fun capturePortalHomeArchive(view: WebView, homeUrl: String) {
        if (!internetAvailable || offlineArchiveLoaded || errorText.value != null || !isHomeDashboardUrl(homeUrl)) return
        synchronized(this) {
            if (archiveCaptureInProgress) return
            archiveCaptureInProgress = true
        }
        val captureFile = File(appContext.cacheDir, "portal-home-capture-${System.currentTimeMillis()}.mht")
        try {
            view.saveWebArchive(captureFile.absolutePath, false) { savedPath ->
                if (savedPath.isNullOrBlank()) {
                    archiveCaptureInProgress = false
                    captureFile.delete()
                } else {
                    backgroundScope.launch(Dispatchers.IO) {
                        val savedFile = File(savedPath)
                        val tooLarge = savedFile.length() > MAX_CACHED_WEB_ARCHIVE_BYTES
                        val archive = if (!tooLarge) runCatching { savedFile.readBytes() }.getOrNull() else null
                        savedFile.delete()
                        Handler(Looper.getMainLooper()).post {
                            archiveCaptureInProgress = false
                            if (archive != null && archive.isNotEmpty() &&
                                internetAvailable && !offlineArchiveLoaded && errorText.value == null &&
                                isHomeDashboardUrl(activeUrl.value)
                            ) {
                                onCapturePortalHomeArchive?.invoke(archive)
                            } else if (tooLarge) {
                                onShowToast?.invoke("Portal Home is too large to save offline")
                            }
                        }
                    }
                }
            }
        } catch (_: Throwable) {
            archiveCaptureInProgress = false
            captureFile.delete()
        }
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
        synchronized(this) { offlineArchiveLoadGeneration += 1L }
        if (registrationHelperState.value.running) {
            stopRegistrationHelperInternal("Stopped because the portal session ended. Completed selections were left in place.")
        }
        activeWebView?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        activeWebView = null
        pullToRefresh = null
        webViewGeneration.value += 1L
        offlineArchiveLoaded = false
        offlineArchiveFileUrl = null
        offlineArchiveOriginalUrl = null
        archiveCaptureInProgress = false
        deleteOfflineArchiveFiles()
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
        offlineActionOpen.value = false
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
        path == "/student/home/index" ||
        path.startsWith("/student/home/index/")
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
