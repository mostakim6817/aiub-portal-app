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
    private const val REGISTRATION_SELECT2_URL = "https://portal.aiub.edu/Student/Registration/Select2"
    private const val REGISTRATION_SELECT2_RETRY_INTERVAL_MS = 5_000L
    private const val REGISTRATION_HELPER_LOAD_CONFIRMATION_WINDOW_MS = 3_000L
    private const val REGISTRATION_HELPER_LOAD_RETRY_DELAY_MS = 1_000L
    private const val OFFLINE_HOME_PAGE_URL = "https://portal.aiub.edu/Student/Home/Index/5"
    private const val HOME_ARCHIVE_CAPTURE_DELAY_MS = 2_000L
    private const val HOME_ARCHIVE_CAPTURE_RETRY_MS = 1_000L
    private const val HOME_ARCHIVE_CAPTURE_TIMEOUT_MS = 30_000L
    private const val HOME_ARCHIVE_CAPTURE_PREFIX = "aiub_home_capture_"
    private const val JS_HOME_ARCHIVE_READY =
        "(function(){try{var d=document,b=d.body,t=(b&&b.innerText||'').toLowerCase();" +
            "return d.readyState==='complete'&&!!b&&t.indexOf('registered courses')>=0&&t.indexOf('schedule')>=0&&" +
            "!(d.querySelector('input[name=UserName]')&&d.querySelector('input[name=CaptchaInputText]'));" +
            "}catch(e){return false}})()"

    private lateinit var appContext: Context
    @Volatile
    private var offlineHomeMode = false
    private var offlineArchiveLoadedPath: String? = null
    private var homeArchiveCaptureGeneration = 0L
    private var homeArchiveCaptureStartedAtMillis = 0L
    private var homeArchiveSaveInFlight = false
    private var pendingHomeArchiveCapture: Runnable? = null
    private val homeArchiveHandler = Handler(Looper.getMainLooper())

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
    private val registrationHelperHandler = Handler(Looper.getMainLooper())
    private var registrationHelperGeneration = 0L
    private var registrationHelperTickInFlight = false
    private var registrationHelperScrollPauseUntil = 0L
    private var registrationHelperDirectRetryEnabled = false
    private var registrationHelperDirectAttemptAt = 0L
    private var registrationHelperPreviousRefreshLock = false
    private var registrationHelperConfigJson = ""
    private var registrationHelperPlan: List<RegistrationHelperCourse> = emptyList()
    private var registrationHelperTransientErrors = 0
    private var registrationHelperPendingRunnable: Runnable? = null
    private val registrationHelperFinished = LinkedHashMap<String, String>()
    private val registrationHelperFinishReasons = LinkedHashMap<String, String>()
    private val registrationHelperLoadTimes = LinkedHashMap<String, Long>()
    private val registrationHelperLoadAttemptTimes = LinkedHashMap<String, Long>()
    private val registrationHelperLoadTimerObservations = LinkedHashMap<String, Pair<Int, Long>>()
    private val registrationHelperSelectionAttempts = LinkedHashMap<String, Pair<String, Long>>()
    private val registrationHelperCooldownObservedAt = LinkedHashMap<String, Long>()

    val registrationHelperState = MutableStateFlow(RegistrationHelperExecutionState())

    var onShowToast: ((String) -> Unit)? = null
    var onSessionTimedOut: (() -> Unit)? = null
    var onOpenFilePicker: ((WebChromeClient.FileChooserParams, ValueCallback<Array<Uri>>) -> Boolean)? = null
    var onRequestSettingsTab: (() -> Unit)? = null
    var onSettingsSyncedFromWeb: (() -> Unit)? = null
    var onOpenInAppNotice: ((String, String) -> Unit)? = null
    var onHomeArchiveSaved: ((File) -> Unit)? = null

    fun attachPreferences(prefs: AppPreferences) {
        preferences = prefs
        setRegistrationHelperEnabled(prefs.registrationHelperEnabled)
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
        if (webView == null || !isAiubPortalUrl(pageUrl) || !isSupportedRegistrationUrl(pageUrl)) {
            val message = "Open the AIUB dashboard or Registration page, then tap Start."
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
        registrationHelperScrollPauseUntil = 0L
        registrationHelperDirectRetryEnabled = true
        registrationHelperDirectAttemptAt = System.currentTimeMillis()
        val startOnCourseList = isCourseListUrl(pageUrl)
        registrationHelperPreviousRefreshLock = swipeRefreshLocked
        registrationHelperConfigJson = config.canonicalJson
        registrationHelperPlan = config.courses
        registrationHelperTransientErrors = 0
        registrationHelperFinished.clear()
        registrationHelperFinishReasons.clear()
        registrationHelperLoadTimes.clear()
        registrationHelperLoadAttemptTimes.clear()
        registrationHelperLoadTimerObservations.clear()
        registrationHelperSelectionAttempts.clear()
        registrationHelperCooldownObservedAt.clear()
        swipeRefreshLocked = true
        topBarVisible.value = true
        registrationHelperState.value = RegistrationHelperExecutionState(
            enabled = true,
            running = true,
            status = if (startOnCourseList) "Checking the Registration waiting panel…" else "Opening the Registration course page directly…",
            progress = "0 / ${config.courseCount} courses"
        )
        if (!startOnCourseList) {
            webView.loadUrl(REGISTRATION_SELECT2_URL)
        }
        scheduleRegistrationHelperTick(250L)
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
        registrationHelperScrollPauseUntil = 0L
        registrationHelperDirectRetryEnabled = false
        registrationHelperDirectAttemptAt = 0L
        registrationHelperLoadAttemptTimes.clear()
        registrationHelperLoadTimerObservations.clear()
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
        val scrollPauseRemaining = registrationHelperScrollPauseUntil - System.currentTimeMillis()
        if (scrollPauseRemaining > 0L) {
            scheduleRegistrationHelperTick(scrollPauseRemaining.coerceAtMost(250L).coerceAtLeast(16L))
            return
        }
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
                if (registrationHelperDirectRetryEnabled) {
                    retryRegistrationSelect2IfNeeded("Could not read the Registration page yet.", generation)
                } else if (registrationHelperTransientErrors >= 5) {
                    stopRegistrationHelperInternal("Could not read the portal page safely. Check the page and tap Start again.")
                } else {
                    scheduleRegistrationHelperTick(1_000L)
                }
                return@evaluateJavascript
            }
            registrationHelperTransientErrors = 0

            val timer = if (survey.has("timer") && !survey.isNull("timer")) {
                survey.optDouble("timer", Double.NaN).takeIf { it.isFinite() }
            } else null
            val refreshProtected = survey.optBoolean("refreshProtected")
            when (survey.optString("page")) {
                "dashboard" -> {
                    if (registrationHelperDirectRetryEnabled) {
                        retryRegistrationSelect2IfNeeded("The portal is still showing its home page.", generation)
                    } else {
                        stopRegistrationHelperInternal("The portal left the Registration page. No further action was taken.")
                    }
                }
                "list" -> handleRegistrationTimerObservation(timer, refreshProtected, true, generation)
                "loading" -> handleRegistrationTimerObservation(timer, refreshProtected, false, generation)
                "first" -> {
                    if (registrationHelperDirectRetryEnabled) {
                        val message = if (survey.optBoolean("notSlot")) {
                            "The portal has not opened your Registration slot yet."
                        } else {
                            "The Select2 course page has not opened yet."
                        }
                        retryRegistrationSelect2IfNeeded(message, generation)
                    } else {
                        stopRegistrationHelperInternal("The portal returned to Registration Start. No action was repeated.")
                    }
                }
                "other-registration" -> {
                    if (registrationHelperDirectRetryEnabled) {
                        retryRegistrationSelect2IfNeeded("The portal redirected away from the course page.", generation)
                    } else {
                        stopRegistrationHelperInternal("The Registration page changed unexpectedly. No further action was taken.")
                    }
                }
                "login" -> stopRegistrationHelperInternal(
                    "The portal sign-in page is open. Sign in manually, then tap Start again; no registration action was taken."
                )
                else -> {
                    val currentUrl = activeWebView?.url.orEmpty().ifBlank { requestedUrl }
                    if (registrationHelperDirectRetryEnabled && isAiubPortalUrl(currentUrl)) {
                        retryRegistrationSelect2IfNeeded("Waiting for the Registration course page.", generation)
                    } else {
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
    }

    private fun handleRegistrationTimerObservation(
        timer: Double?,
        refreshProtected: Boolean,
        courseListReady: Boolean,
        generation: Long
    ) {
        if (timer != null && timer.isFinite()) {
            // The portal countdown is now visible; never reload this page and reset its server timer.
            registrationHelperDirectRetryEnabled = false
            if (timer > 0.0) {
                updateRegistrationHelperStatus("Portal countdown: ${timer.toInt()}s. Keep this page open; do not refresh.")
                scheduleRegistrationHelperTick(if (timer <= 1.0) 150L else 1_000L)
            } else if (courseListReady) {
                runRegistrationHelperCourseTick(generation)
            } else {
                updateRegistrationHelperStatus("Countdown finished. Waiting for the course list to finish loading…")
                scheduleRegistrationHelperTick(350L)
            }
            return
        }

        if (refreshProtected) {
            // Even when the number cannot yet be parsed, honor the portal's explicit do-not-refresh warning.
            registrationHelperDirectRetryEnabled = false
            updateRegistrationHelperStatus("Portal countdown notice detected. Keeping this page open while checking again…")
            scheduleRegistrationHelperTick(500L)
            return
        }

        retryRegistrationSelect2IfNeeded(
            if (courseListReady) "The waiting countdown is not visible yet." else "Waiting for the Select2 page and its countdown…",
            generation
        )
    }

    private fun retryRegistrationSelect2IfNeeded(message: String, generation: Long) {
        if (generation != registrationHelperGeneration || !registrationHelperState.value.running) return
        if (!registrationHelperDirectRetryEnabled) {
            updateRegistrationHelperStatus(message)
            scheduleRegistrationHelperTick(500L)
            return
        }

        val webView = activeWebView ?: run {
            stopRegistrationHelperInternal("Portal page closed. Start again after opening Registration.")
            return
        }
        val currentUrl = webView.url.orEmpty()
        if (currentUrl.isNotBlank() && !isAiubPortalUrl(currentUrl)) {
            stopRegistrationHelperInternal("The portal redirected outside AIUB Portal. Automatic retries stopped safely.")
            return
        }

        val now = System.currentTimeMillis()
        val elapsed = (now - registrationHelperDirectAttemptAt).coerceAtLeast(0L)
        val remaining = REGISTRATION_SELECT2_RETRY_INTERVAL_MS - elapsed
        if (remaining > 0L) {
            val seconds = (remaining + 999L) / 1_000L
            updateRegistrationHelperStatus("$message Retrying the Select2 link in ${seconds}s…")
            scheduleRegistrationHelperTick(remaining)
            return
        }

        registrationHelperDirectAttemptAt = now
        updateRegistrationHelperStatus("Retrying the official Select2 course link…")
        webView.loadUrl(REGISTRATION_SELECT2_URL)
        scheduleRegistrationHelperTick(500L)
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
        when (result.optString("kind")) {
            "waiting-timer" -> {
                val seconds = result.optInt("timer", 0)
                updateRegistrationHelperStatus("Portal countdown: ${seconds}s. Keep this page open; do not refresh.")
                scheduleRegistrationHelperTick(if (seconds <= 1) 150L else 1_000L)
            }
            "page-loading", "timer-unknown", "course-data-loading" -> {
                updateRegistrationHelperStatus("Waiting for the course list to finish loading…")
                scheduleRegistrationHelperTick(350L)
            }
            "known-dialog-dismissed" -> {
                val dialog = result.optString("dialog")
                if (dialog == "cooldown") {
                    val rejectedAt = System.currentTimeMillis()
                    val retryAt = rejectedAt - (REGISTRATION_HELPER_LOAD_CONFIRMATION_WINDOW_MS - REGISTRATION_HELPER_LOAD_RETRY_DELAY_MS)
                    registrationHelperLoadAttemptTimes.keys.toList().forEach { course ->
                        registrationHelperLoadAttemptTimes[course] = retryAt
                    }
                    registrationHelperLoadTimerObservations.clear()
                    registrationHelperLoadAttemptTimes.keys.forEach { course -> registrationHelperCooldownObservedAt.remove(course) }
                    updateRegistrationHelperStatus(
                        "Closed the portal’s Load Section cooldown notice. Checking again before retrying…"
                    )
                } else {
                    updateRegistrationHelperStatus("Information note closed. Checking every required course…")
                }
                scheduleRegistrationHelperTick(120L)
            }
            "batch-progress" -> handleRegistrationHelperBatchProgress(result)
            "popup-blocked", "unexpected-dialog" -> {
                stopRegistrationHelperInternal(
                    result.optString("message").ifBlank { "A portal dialog needs your attention. Automation stopped safely." }
                )
                onShowToast?.invoke("Registration Helper paused for a portal dialog")
            }
            "invalid-plan" -> stopRegistrationHelperInternal("The saved course plan is invalid. Update it in Settings.")
            "script-error" -> handleRegistrationHelperTransientFailure(
                "The portal layout could not be read safely: ${result.optString("message").take(120)}"
            )
            else -> handleRegistrationHelperTransientFailure("Waiting for the Registration page to become ready…")
        }
    }

    private fun handleRegistrationHelperBatchProgress(result: JSONObject) {
        val now = System.currentTimeMillis()
        val completed = result.optJSONArray("completed") ?: JSONArray()
        for (index in 0 until completed.length()) {
            val item = completed.optJSONObject(index) ?: continue
            val course = item.optString("course").trim().uppercase(Locale.ROOT)
            val outcome = item.optString("outcome").ifBlank { "skipped" }
            val reason = item.optString("reason").trim()
            if (course.isNotBlank()) {
                registrationHelperFinished[course] = outcome
                if (reason.isNotBlank()) registrationHelperFinishReasons[course] = reason
            }
        }

        val selections = result.optJSONArray("selections") ?: JSONArray()
        for (index in 0 until selections.length()) {
            val item = selections.optJSONObject(index) ?: continue
            val course = item.optString("course").trim().uppercase(Locale.ROOT)
            val section = item.optString("section").trim().uppercase(Locale.ROOT)
            if (course.isNotBlank() && section.isNotBlank()) {
                registrationHelperSelectionAttempts[course] = section to now
            }
        }

        val clearedLoadObservations = result.optJSONArray("clearLoadTimerObservations") ?: JSONArray()
        for (index in 0 until clearedLoadObservations.length()) {
            val course = clearedLoadObservations.optString(index).trim().uppercase(Locale.ROOT)
            if (course.isNotBlank()) registrationHelperLoadTimerObservations.remove(course)
        }

        val loadObservations = result.optJSONArray("loadTimerObservations") ?: JSONArray()
        for (index in 0 until loadObservations.length()) {
            val item = loadObservations.optJSONObject(index) ?: continue
            val course = item.optString("course").trim().uppercase(Locale.ROOT)
            val seconds = item.optInt("seconds", -1)
            val observedAt = item.optLong("at", now)
            if (course.isNotBlank() && seconds in 1..60) {
                registrationHelperLoadTimerObservations[course] = seconds to observedAt
            }
        }

        val confirmedLoads = result.optJSONArray("confirmedLoads") ?: JSONArray()
        for (index in 0 until confirmedLoads.length()) {
            val item = confirmedLoads.optJSONObject(index) ?: continue
            val course = item.optString("course").trim().uppercase(Locale.ROOT)
            if (course.isBlank()) continue
            val remainingMs = item.optLong("remainingMs", 0L).coerceIn(0L, 60_000L)
            val elapsedSinceReset = (60_000L - remainingMs).coerceAtLeast(0L)
            registrationHelperLoadTimes[course] = now - elapsedSinceReset
            registrationHelperLoadAttemptTimes.remove(course)
            registrationHelperLoadTimerObservations.remove(course)
            registrationHelperCooldownObservedAt.remove(course)
        }

        val loads = result.optJSONArray("loads") ?: JSONArray()
        for (index in 0 until loads.length()) {
            val course = loads.optJSONObject(index)?.optString("course")?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (course.isNotBlank()) {
                // A click is only an attempt. Start the cooldown clock after the portal visibly resets its timer.
                registrationHelperLoadAttemptTimes[course] = now
                registrationHelperLoadTimerObservations.remove(course)
                registrationHelperCooldownObservedAt.remove(course)
            }
        }

        val observations = result.optJSONArray("cooldownObservations") ?: JSONArray()
        for (index in 0 until observations.length()) {
            val course = observations.optJSONObject(index)?.optString("course")?.trim()?.uppercase(Locale.ROOT).orEmpty()
            if (course.isNotBlank()) registrationHelperCooldownObservedAt.putIfAbsent(course, now)
        }

        val errors = result.optJSONArray("errors") ?: JSONArray()
        if (errors.length() > 0) registrationHelperTransientErrors++ else registrationHelperTransientErrors = 0
        if (registrationHelperTransientErrors >= 8) {
            val detail = errors.optJSONObject(0)?.optString("message").orEmpty()
            stopRegistrationHelperInternal(
                (detail.ifBlank { "The course list is not ready." }) +
                    " Automation stopped without changing any additional selections."
            )
            return
        }

        val waiting = result.optJSONArray("waiting") ?: JSONArray()
        if (result.optBoolean("allComplete") && waiting.length() == 0 && errors.length() == 0) {
            finishRegistrationHelperRun()
            return
        }

        val selectedNow = selections.length()
        val loadedNow = loads.length()
        val waitingItems = (0 until waiting.length()).mapNotNull { waiting.optJSONObject(it) }
        val cooldownWaits = waitingItems.filter { it.optString("type") == "cooldown" }
        val confirmationWaits = waitingItems.filter { it.optString("type") == "confirmation" }
        val loadConfirmationWaits = waitingItems.filter { it.optString("type") == "load-confirmation" }
        val loadRetryWaits = waitingItems.filter { it.optString("type") == "load-retry" }
        val sectionWaits = waitingItems.size - cooldownWaits.size - confirmationWaits.size -
            loadConfirmationWaits.size - loadRetryWaits.size
        val firstCooldown = cooldownWaits.minOfOrNull { it.optLong("remainingMs", 0L).coerceAtLeast(0L) } ?: 0L
        val firstLoadConfirmation = loadConfirmationWaits.minOfOrNull { it.optLong("remainingMs", 0L).coerceAtLeast(0L) } ?: 0L
        val firstLoadRetry = loadRetryWaits.minOfOrNull { it.optLong("remainingMs", 0L).coerceAtLeast(0L) } ?: 0L
        val retriedLoads = (0 until loads.length()).count { loads.optJSONObject(it)?.optBoolean("retry") == true }

        val status = when {
            retriedLoads > 0 -> "The portal timer did not restart; retrying Load Section for $retriedLoads course(s)…"
            loadedNow > 0 && selectedNow > 0 ->
                "Requested sections for $loadedNow course(s), selected $selectedNow preference(s), and checking server timers…"
            loadedNow > 0 -> "Waiting for the portal to confirm the Load Section timer for $loadedNow course(s)…"
            selectedNow > 0 -> "Selected $selectedNow preferred section(s). Checking portal responses…"
            loadRetryWaits.isNotEmpty() -> {
                val seconds = if (firstLoadRetry > 0L) " (${(firstLoadRetry + 999L) / 1_000L}s)" else ""
                "The Load Section timer has not restarted yet; retrying after the portal check$seconds…"
            }
            loadConfirmationWaits.isNotEmpty() -> "Checking that the portal’s per-course Load Section countdown restarted near 60 seconds and is decreasing…"
            confirmationWaits.isNotEmpty() -> "Waiting for the portal to confirm ${confirmationWaits.size} section selection(s)…"
            cooldownWaits.isNotEmpty() -> {
                val seconds = if (firstCooldown > 0L) " (${(firstCooldown + 999L) / 1_000L}s)" else ""
                "Waiting for ${cooldownWaits.size} course cooldown(s); other courses continue in parallel$seconds…"
            }
            sectionWaits > 0 -> "Waiting for section data for $sectionWaits course(s)…"
            errors.length() > 0 -> errors.optJSONObject(0)?.optString("message")
                ?.takeIf { it.isNotBlank() } ?: "Waiting for the course controls to finish loading…"
            else -> "Checking all required courses together…"
        }
        updateRegistrationHelperStatus(status)

        val delayMillis = when {
            loadedNow > 0 || selectedNow > 0 -> 240L
            loadRetryWaits.isNotEmpty() -> firstLoadRetry.coerceIn(200L, 1_000L)
            loadConfirmationWaits.isNotEmpty() -> firstLoadConfirmation.coerceIn(250L, 1_000L)
            sectionWaits > 0 || confirmationWaits.isNotEmpty() -> 500L
            cooldownWaits.isNotEmpty() -> (firstCooldown - 300L).coerceAtLeast(200L)
            errors.length() > 0 -> 600L
            else -> 500L
        }
        scheduleRegistrationHelperTick(delayMillis)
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
        val selectedCourses = registrationHelperFinished.filterValues { it == "selected" }.keys.toList()
        val skippedCourses = registrationHelperFinished.filterValues { it == "skipped" }.keys.toList()
        val selected = selectedCourses.size
        val skipped = skippedCourses.size
        val selectedDetail = selectedCourses.take(1).joinToString { course ->
            "$course: ${registrationHelperFinishReasons[course].orEmpty().take(180)}"
        }
        val skippedDetail = skippedCourses.take(1).joinToString { course ->
            "$course: ${registrationHelperFinishReasons[course].orEmpty().ifBlank { "No safe match was found." }.take(180)}"
        }
        val details = listOf(selectedDetail, skippedDetail).filter { it.isNotBlank() }.joinToString(" | ")
        val additional = if (skippedCourses.size > 1) " (+${skippedCourses.size - 1} more skipped)" else ""
        val summary = buildString {
            append("Finished. $selected selected; $skipped skipped.")
            if (details.isNotBlank()) append(" $details$additional.")
            append(" Review the portal; final confirmation and payment stay manual.")
        }
        stopRegistrationHelperInternal(summary)
        if (skipped > 0 && skippedDetail.isNotBlank()) onShowToast?.invoke("Skipped course(s): $skippedDetail$additional")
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
        val loadAttempts = JSONObject()
        registrationHelperLoadAttemptTimes.forEach { (name, time) -> loadAttempts.put(name, time) }
        val loadTimerObservations = JSONObject()
        registrationHelperLoadTimerObservations.forEach { (name, observation) ->
            loadTimerObservations.put(name, JSONObject().put("seconds", observation.first).put("at", observation.second))
        }
        val attempts = JSONObject()
        registrationHelperSelectionAttempts.forEach { (name, attempt) ->
            attempts.put(name, JSONObject().put("section", attempt.first).put("at", attempt.second))
        }
        val observed = JSONObject()
        registrationHelperCooldownObservedAt.forEach { (name, time) -> observed.put(name, time) }
        return JSONObject()
            .put("finished", finished)
            .put("loadTimes", loads)
            .put("loadAttempts", loadAttempts)
            .put("loadTimerObservations", loadTimerObservations)
            .put("selectionAttempts", attempts)
            .put("cooldownObservedAt", observed)
            .toString()
    }

    private fun decodeHelperResult(raw: String?): JSONObject? {
        if (raw.isNullOrBlank() || raw == "null") return null
        val decoded = runCatching { JSONArray("[$raw]").optString(0) }.getOrNull() ?: raw
        return runCatching { JSONObject(decoded) }.getOrNull()
    }

    private fun isAiubPortalUrl(url: String): Boolean {
        val uri = runCatching { Uri.parse(url) }.getOrNull() ?: return false
        return uri.scheme?.equals("https", ignoreCase = true) == true &&
            uri.host?.equals("portal.aiub.edu", ignoreCase = true) == true
    }

    private fun isSupportedRegistrationUrl(url: String): Boolean {
        val path = runCatching { Uri.parse(url).path.orEmpty().trimEnd('/').lowercase(Locale.ROOT) }.getOrDefault("")
        val dashboard = path == "/student" || path == "/student/home" || path.startsWith("/student/home/index")
        return dashboard ||
            path == "/student/registration" ||
            path == "/student/registration/start" ||
            path == "/student/registration/select2" ||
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
        if (offlineHomeMode || noticeFeed.value.isNotEmpty()) return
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
        if (!offlineHomeMode) {
            if (needsReloadAfterConfig && !registrationHelperState.value.running) {
                needsReloadAfterConfig = false
                activeWebView?.reload()
            } else {
                verifySessionStillActive()
            }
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
        if (registrationHelperState.value.running) {
            stopRegistrationHelperInternal("Stopped because you returned to the portal home page. Existing selections were left in place.")
        }
        topBarVisible.value = true
        lastBarAnimMillis = System.currentTimeMillis()
        drawerExpanded.value = false
        val wv = activeWebView ?: return
        wv.post {
            wv.evaluateJavascript("window.__aiubToggleMenuDrawer && window.__aiubToggleMenuDrawer(false);", null)
            if (offlineHomeMode) {
                wv.evaluateJavascript("window.scrollTo({top: 0, behavior: 'smooth'});", null)
                return@post
            }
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

    /** Loads the saved WebView archive in the existing portal WebView without a separate offline layout. */
    fun showOfflineHomeArchive(archivePath: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            homeArchiveHandler.post { showOfflineHomeArchive(archivePath) }
            return
        }
        offlineHomeMode = true
        cancelHomeArchiveCapture()
        errorText.value = null
        loadFraction.value = 0.05f
        initialLoadComplete.value = false
        activeUrl.value = OFFLINE_HOME_PAGE_URL
        backAvailable.value = false
        forwardAvailable.value = false
        swipeRefreshLocked = true

        val file = File(archivePath)
        if (!file.isFile || file.length() <= 0L) {
            offlineArchiveLoadedPath = null
            errorText.value = "The saved Home page is unavailable. Reconnect to load the portal again."
            initialLoadComplete.value = true
            loadFraction.value = 1f
            return
        }
        val webView = activeWebView ?: run {
            offlineArchiveLoadedPath = null
            return
        }
        val archiveUrl = Uri.fromFile(file).toString()
        if (offlineArchiveLoadedPath == file.absolutePath) return
        offlineArchiveLoadedPath = file.absolutePath
        webView.settings.allowFileAccess = true
        webView.loadUrl(archiveUrl)
    }

    /** Leaves archive mode only when the authenticated app shell returns to its normal live page. */
    fun returnToOnlinePortal(initialUrl: String) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            homeArchiveHandler.post { returnToOnlinePortal(initialUrl) }
            return
        }
        if (!offlineHomeMode) return
        offlineHomeMode = false
        offlineArchiveLoadedPath = null
        cancelHomeArchiveCapture()
        swipeRefreshLocked = false
        errorText.value = null
        loadFraction.value = 0.05f
        initialLoadComplete.value = false
        activeUrl.value = initialUrl
        backAvailable.value = false
        forwardAvailable.value = false
        activeWebView?.loadUrl(initialUrl)
    }

    private fun cancelHomeArchiveCapture() {
        homeArchiveCaptureGeneration += 1L
        pendingHomeArchiveCapture?.let(homeArchiveHandler::removeCallbacks)
        pendingHomeArchiveCapture = null
        homeArchiveCaptureStartedAtMillis = 0L
    }

    private fun scheduleHomeArchiveCapture(view: WebView, url: String?) {
        cancelHomeArchiveCapture()
        if (offlineHomeMode || !isPortalHomeArchiveUrl(url)) return
        homeArchiveCaptureStartedAtMillis = System.currentTimeMillis()
        scheduleHomeArchiveCaptureAttempt(
            view = view,
            expectedUrl = url.orEmpty(),
            generation = homeArchiveCaptureGeneration,
            delayMillis = HOME_ARCHIVE_CAPTURE_DELAY_MS
        )
    }

    private fun scheduleHomeArchiveCaptureAttempt(
        view: WebView,
        expectedUrl: String,
        generation: Long,
        delayMillis: Long
    ) {
        if (generation != homeArchiveCaptureGeneration || offlineHomeMode) return
        pendingHomeArchiveCapture?.let(homeArchiveHandler::removeCallbacks)
        val runnable = Runnable {
            pendingHomeArchiveCapture = null
            attemptHomeArchiveCapture(view, expectedUrl, generation)
        }
        pendingHomeArchiveCapture = runnable
        homeArchiveHandler.postDelayed(runnable, delayMillis.coerceAtLeast(0L))
    }

    private fun attemptHomeArchiveCapture(view: WebView, expectedUrl: String, generation: Long) {
        if (!isHomeArchiveCaptureCurrent(view, expectedUrl, generation)) return
        if (System.currentTimeMillis() - homeArchiveCaptureStartedAtMillis > HOME_ARCHIVE_CAPTURE_TIMEOUT_MS) return
        if (homeArchiveSaveInFlight) {
            scheduleHomeArchiveCaptureAttempt(view, expectedUrl, generation, HOME_ARCHIVE_CAPTURE_RETRY_MS)
            return
        }

        view.evaluateJavascript(JS_HOME_ARCHIVE_READY) { ready ->
            if (!isHomeArchiveCaptureCurrent(view, expectedUrl, generation)) return@evaluateJavascript
            if (ready == "true") {
                saveHomePageArchive(view, expectedUrl, generation)
            } else {
                scheduleHomeArchiveCaptureAttempt(view, expectedUrl, generation, HOME_ARCHIVE_CAPTURE_RETRY_MS)
            }
        }
    }

    private fun isHomeArchiveCaptureCurrent(view: WebView, expectedUrl: String, generation: Long): Boolean =
        generation == homeArchiveCaptureGeneration &&
            !offlineHomeMode &&
            activeWebView === view &&
            isPortalHomeArchiveUrl(expectedUrl) &&
            isPortalHomeArchiveUrl(view.url)

    private fun saveHomePageArchive(view: WebView, expectedUrl: String, generation: Long) {
        if (!isHomeArchiveCaptureCurrent(view, expectedUrl, generation) || homeArchiveSaveInFlight) return
        val target = runCatching {
            File.createTempFile(HOME_ARCHIVE_CAPTURE_PREFIX, ".mht", appContext.cacheDir)
        }.getOrNull() ?: return
        homeArchiveSaveInFlight = true
        try {
            view.saveWebArchive(target.absolutePath, false) { savedPath ->
                homeArchiveHandler.post {
                    homeArchiveSaveInFlight = false
                    val archive = savedPath?.takeIf { it.isNotBlank() }?.let { File(it) } ?: target
                    if (isHomeArchiveCaptureCurrent(view, expectedUrl, generation) && archive.isFile && archive.length() > 0L) {
                        if (archive.absolutePath != target.absolutePath) target.delete()
                        val callback = onHomeArchiveSaved
                        if (callback != null) callback(archive) else archive.delete()
                    } else {
                        archive.delete()
                        if (target.absolutePath != archive.absolutePath) target.delete()
                    }
                }
            }
        } catch (_: Throwable) {
            homeArchiveSaveInFlight = false
            target.delete()
        }
    }

    private fun isPortalHomeArchiveUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank()) return false
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return false
        if (uri.scheme?.equals("https", ignoreCase = true) != true ||
            uri.host?.equals("portal.aiub.edu", ignoreCase = true) != true
        ) return false
        val path = uri.path.orEmpty().trimEnd('/').lowercase(Locale.ROOT)
        return path == "/student" || path == "/student/home" || path.startsWith("/student/home/index")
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
    fun obtainWebView(
        context: Context,
        initialUrl: String,
        dark: Boolean,
        offlineHomeArchivePath: String? = null
    ): WebView {
        activeWebView?.let { existing ->
            if (offlineHomeArchivePath != null) showOfflineHomeArchive(offlineHomeArchivePath)
            else returnToOnlinePortal(initialUrl)
            return existing
        }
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
            allowFileAccess = true
            userAgentString = PortalSessionClient.USER_AGENT
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
        wv.addJavascriptInterface(AiubAndroidBridge, "AiubAndroidBridge")

        wv.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val uri = request.url
                val urlStr = uri.toString()
                if (offlineHomeMode) {
                    if (request.isForMainFrame) onShowToast?.invoke("This saved Home page is read-only while offline.")
                    return true
                }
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
                if (offlineHomeMode && request.isForMainFrame && uri.scheme != "file") {
                    return WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        403,
                        "Offline",
                        emptyMap(),
                        ByteArrayInputStream(ByteArray(0))
                    )
                }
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
                activeUrl.value = if (offlineHomeMode) OFFLINE_HOME_PAGE_URL else url
                backAvailable.value = !offlineHomeMode && view.canGoBack()
                forwardAvailable.value = !offlineHomeMode && view.canGoForward()
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
            }

            override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                cancelHomeArchiveCapture()
                errorText.value = null
                loadFraction.value = 0.05f
                if (registrationHelperState.value.running) {
                    swipeRefreshLocked = true
                    if (!url.isNullOrBlank() && !isSupportedRegistrationUrl(url)) {
                        stopRegistrationHelperInternal("Stopped because the portal left Registration. No final confirmation was submitted.")
                    }
                } else {
                    swipeRefreshLocked = offlineHomeMode
                }
                drawerExpanded.value = false
                topBarVisible.value = true
                lastBarAnimMillis = System.currentTimeMillis()
                if (offlineHomeMode) activeUrl.value = OFFLINE_HOME_PAGE_URL
                else if (!url.isNullOrBlank()) activeUrl.value = url
                registrationHelperTickInFlight = false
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
                backAvailable.value = !offlineHomeMode && view.canGoBack()
                forwardAvailable.value = !offlineHomeMode && view.canGoForward()
                if (offlineHomeMode) activeUrl.value = OFFLINE_HOME_PAGE_URL
                if (darkThemeActive) view.evaluateJavascript(jsEnableDarkTheme(), null)
                if (!offlineHomeMode) {
                    view.evaluateJavascript(jsFallbackInjector(url), null)
                    verifySessionStillActive()
                    if (isPortalHomeArchiveUrl(url)) scheduleHomeArchiveCapture(view, url)
                }
                registrationHelperTickInFlight = false
                if (registrationHelperState.value.running) scheduleRegistrationHelperTick(350L)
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
            if (registrationHelperState.value.running) {
                // Keep DOM work off the UI thread while the user is actively scrolling.
                registrationHelperScrollPauseUntil = now + 280L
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
        if (offlineHomeArchivePath != null) {
            showOfflineHomeArchive(offlineHomeArchivePath)
        } else {
            wv.loadUrl(initialUrl)
        }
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
        if (offlineHomeMode) return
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
        if (registrationHelperState.value.running) {
            stopRegistrationHelperInternal("Stopped because the portal session ended. Completed selections were left in place.")
        }
        cancelHomeArchiveCapture()
        offlineHomeMode = false
        offlineArchiveLoadedPath = null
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
