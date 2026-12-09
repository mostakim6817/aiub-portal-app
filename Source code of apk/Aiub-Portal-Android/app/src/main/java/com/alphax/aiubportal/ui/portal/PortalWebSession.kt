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
import com.alphax.aiubportal.core.offline.HomeRegistrationRefresh
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperCourse
import com.alphax.aiubportal.core.registration.RegistrationHelperExecutionState
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.components.emitHapticPulse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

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
    fun getCachedNoticesJson(): String = PortalWebSession.exportCachedNoticesJson()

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
    const val AIUB_NOTICES_URL = "https://www.aiub.edu/category/notices"
    private const val PLUS_ASSET_ROUTE = "/__aiub_plus_assets__/"
    private const val NOTICE_PREFETCH_ATTEMPTS = 3
    private const val NOTICE_PREFETCH_TIMEOUT_MILLIS = 12_000L
    private const val NOTICE_REFRESH_MIN_INTERVAL_MILLIS = 5 * 60_000L
    private const val NOTICE_PREFETCH_RETRY_DELAY_MILLIS = 900L
    private const val WEBVIEW_COOKIE_SYNC_TIMEOUT_MILLIS = 2_000L
    private const val REGISTRATION_SELECT2_URL = "https://portal.aiub.edu/Student/Registration/Select2"
    private const val REGISTRATION_SELECT2_RETRY_INTERVAL_MS = 5_000L
    private const val REGISTRATION_HELPER_LOAD_CONFIRMATION_WINDOW_MS = 3_000L
    private const val REGISTRATION_HELPER_LOAD_RETRY_DELAY_MS = 1_000L
    private const val OFFLINE_HOME_PAGE_URL = "https://portal.aiub.edu/Student/Home/Index/5"
    private const val HOME_ARCHIVE_CAPTURE_DELAY_MS = 2_000L
    private const val HOME_ARCHIVE_CAPTURE_RETRY_MS = 1_000L
    private const val HOME_ARCHIVE_CAPTURE_TIMEOUT_MS = 150_000L
    private const val HOME_ARCHIVE_CAPTURE_PREFIX = "aiub_home_capture_"
    private const val CACHED_HOME_REFRESH_RETRY_MS = 350L
    private const val CACHED_HOME_REFRESH_TIMEOUT_MS = 20_000L
    private const val CACHED_HOME_ARCHIVE_SAVE_DELAY_MS = 900L
    private const val CACHED_HOME_ARCHIVE_SAVE_RETRY_MS = 600L
    private const val CACHED_HOME_ARCHIVE_PREFIX = "aiub_home_refresh_"
    private val JS_HOME_ARCHIVE_READY = """
        (function(){try{
          var d=document,b=d.body,main=d.getElementById('main-content');
          if(d.readyState!=='complete'||!b||!main)return false;
          if(d.querySelector('input[name=UserName]')&&d.querySelector('input[name=CaptchaInputText]'))return false;
          var state={};
          try{state=JSON.parse(window.AiubAndroidBridge&&window.AiubAndroidBridge.getExtensionStateJson?window.AiubAndroidBridge.getExtensionStateJson():'{}')}catch(e){}
          var enabled=state.extensionEnabled!==false,toggles=state.featureToggles||{};
          var schedulePanel=null,registrationPanel=null;
          Array.from(main.querySelectorAll('.panel-heading .panel-title')).forEach(function(title){
            var text=(title.textContent||'').trim();
            if(text==='Class Schedule')schedulePanel=title.closest('.panel');
            if(text==='Registration')registrationPanel=title.closest('.panel');
          });
          if(!schedulePanel||!registrationPanel)return false;
          var scheduleRoot=main.querySelector('#aiub-home-schedule-root');
          var sourceSchedule= schedulePanel.querySelector('.scheduleTable');
          var scheduleReady=!(enabled&&toggles.generalUI!==false)||
            (window.__aiubScheduleMounted===true&&!!scheduleRoot&&!!scheduleRoot.querySelector('.aiub-schedule-header-row'))||
            (!!sourceSchedule&&sourceSchedule.children.length>0);
          var list=registrationPanel.querySelector('#divCourseList');
          if(!list)return false;
          var listText=String(list.innerText||list.textContent||'').trim().toLowerCase();
          listText=listText.replace(new RegExp(String.fromCharCode(92)+'s+','g'),' ');
          var hasCourseCards=!!list.querySelector('.StudentCourseList .panel.panel-primary');
          var hasEmptyState=/no registered course|no course|no record|not registered/.test(listText);
          var regEnabled=enabled&&toggles.registration!==false;
          var registrationRoot=registrationPanel.querySelector('#aiub-home-registration-root');
          var visibleRegistrationReady=!!registrationRoot&&(
            !!registrationRoot.querySelector('.aiub-homereg-card')||
            (registrationRoot.textContent||'').toLowerCase().indexOf('no registered courses found')>=0);
          var hasRegistrationContent=hasCourseCards||hasEmptyState;
          var registrationReady=regEnabled
            ? window.__aiubHomeRegMounted===true&&visibleRegistrationReady&&hasRegistrationContent
            : hasRegistrationContent;
          if(regEnabled&&!visibleRegistrationReady&&hasRegistrationContent){
            var waitStarted=Number(list.getAttribute('data-aiub-home-enhance-wait-start')||0);
            if(!waitStarted){waitStarted=Date.now();list.setAttribute('data-aiub-home-enhance-wait-start',String(waitStarted));}
            registrationReady=Date.now()-waitStarted>=7000;
          }
          return scheduleReady&&registrationReady;
        }catch(e){return false}})()
    """.trimIndent()

    private lateinit var appContext: Context
    @Volatile
    private var offlineHomeMode = false
    private var offlineArchiveLoadedPath: String? = null
    private var pendingOnlinePortalUrl: String? = null
    private var homeArchiveCaptureGeneration = 0L
    private var homeArchiveCaptureStartedAtMillis = 0L
    private var homeArchiveSaveInFlight = false
    private var pendingHomeArchiveCapture: Runnable? = null
    private data class CachedHomeRefresh(
        val snapshot: OfflineHomeSnapshot?,
        val registration: HomeRegistrationRefresh?
    )

    private var pendingCachedHomeRefresh: CachedHomeRefresh? = null
    private var cachedHomeRefreshGeneration = 0L
    private var cachedHomeRefreshStartedAtMillis = 0L
    private var pendingCachedHomeRefreshAttempt: Runnable? = null
    private var pendingCachedHomeArchiveSave: Runnable? = null
    private var cachedHomeArchiveSaveInFlight = false
    private var cachedHomeRefreshNeedsArchiveSave = false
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
    private val noticePrefetchLock = Any()
    private var noticePrefetchJob: Job? = null
    private var noticePrefetchGeneration = 0L
    @Volatile
    private var lastNoticeRefreshStartedAtMillis = 0L
    private val mainHandler = Handler(Looper.getMainLooper())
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
    var onRequestLivePortalAction: ((String) -> Unit)? = null
    var onHomeArchiveSaved: ((File) -> Unit)? = null

    fun attachPreferences(prefs: AppPreferences) {
        preferences = prefs
        if (noticeFeed.value.isEmpty()) {
            parseNoticeEntries(prefs.cachedNoticeFeedJson).takeIf { it.isNotEmpty() }?.let {
                noticeFeed.value = it
            }
        }
        lastNoticeRefreshStartedAtMillis = if (noticeFeed.value.isEmpty()) 0L else maxOf(
            lastNoticeRefreshStartedAtMillis,
            prefs.cachedNoticeFeedUpdatedAtMillis
        )
        refreshNoticeCounters()
        setRegistrationHelperEnabled(prefs.registrationHelperEnabled)
    }

    private fun parseNoticeEntries(rawJson: String): List<NoticeEntry> = runCatching {
        val notices = JSONObject(rawJson).optJSONArray("notices") ?: JSONArray()
        buildList {
            for (index in 0 until notices.length()) {
                val item = notices.optJSONObject(index) ?: continue
                val title = item.optString("title").trim()
                val link = item.optString("url").trim()
                if (title.isBlank() || link.isBlank()) continue
                val id = item.optString("id").trim().ifBlank {
                    preferences?.normalizeNoticeUrl(link) ?: link
                }
                add(
                    NoticeEntry(
                        canonicalId = id,
                        headline = title,
                        publishedDate = item.optString("date").trim(),
                        linkUrl = link
                    )
                )
            }
        }.distinctBy { it.canonicalId }.take(20)
    }.getOrDefault(emptyList())

    private fun saveNoticeFeed(notices: List<NoticeEntry>, fetchedAtMillis: Long? = null) {
        val cleaned = notices.distinctBy { it.canonicalId }.take(20)
        if (cleaned.isEmpty()) return
        noticeFeed.value = cleaned
        preferences?.cachedNoticeFeedJson = serializeNoticeEntries(cleaned)
        if (fetchedAtMillis != null) {
            lastNoticeRefreshStartedAtMillis = fetchedAtMillis
            preferences?.cachedNoticeFeedUpdatedAtMillis = fetchedAtMillis
        }
        refreshNoticeCounters()
    }

    private fun serializeNoticeEntries(notices: List<NoticeEntry>): String {
        val array = JSONArray()
        notices.take(20).forEach { notice ->
            array.put(
                JSONObject().apply {
                    put("id", notice.canonicalId)
                    put("title", notice.headline)
                    put("date", notice.publishedDate)
                    put("url", notice.linkUrl)
                }
            )
        }
        return JSONObject().put("notices", array).toString()
    }

    fun exportCachedNoticesJson(): String = serializeNoticeEntries(
        noticeFeed.value.ifEmpty {
            parseNoticeEntries(preferences?.cachedNoticeFeedJson.orEmpty())
        }
    )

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

    /**
     * Refreshes the current live page. In cached Home mode a refresh is an explicit request
     * for live portal content, so it hands off to the authenticated portal-action flow instead
     * of reloading the local MHTML archive.
     */
    fun reloadIfRegistrationHelperStopped(): Boolean {
        if (registrationHelperState.value.running) {
            onShowToast?.invoke("Stop Registration Helper before refreshing this page.")
            return false
        }
        if (offlineHomeMode) {
            pullToRefresh?.isRefreshing = false
            val requestLivePortal = onRequestLivePortalAction
            if (requestLivePortal == null) {
                onShowToast?.invoke("The live portal is not ready yet. Try again.")
                return false
            }
            requestLivePortal(OFFLINE_HOME_PAGE_URL)
            return true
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
        val parsed = parseNoticeEntries(rawJson)
        if (parsed.isNotEmpty()) saveNoticeFeed(parsed)
        refreshNoticeCounters()
    }

    fun refreshNoticeCounters() {
        val p = preferences
        val list = noticeFeed.value
        if (p != null && list.isNotEmpty()) {
            val (readSet, clearedSet) = p.loadNoticeStateSets()
            unreadNoticeCount.value = list.take(15).count { !clearedSet.contains(it.canonicalId) && !readSet.contains(it.canonicalId) }
        } else {
            unreadNoticeCount.value = 0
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

    fun refreshNoticesIfStale(force: Boolean = false) {
        val now = System.currentTimeMillis()
        synchronized(noticePrefetchLock) {
            if (!force && noticePrefetchJob?.isActive == true) return
            val lastUpdate = maxOf(
                lastNoticeRefreshStartedAtMillis,
                preferences?.cachedNoticeFeedUpdatedAtMillis ?: 0L
            )
            if (!force && now >= lastUpdate && now - lastUpdate < NOTICE_REFRESH_MIN_INTERVAL_MILLIS) return
            lastNoticeRefreshStartedAtMillis = now
        }
        prefetchNoticesIfEmpty(forceRefresh = true)
    }

    fun prefetchNoticesIfEmpty(forceRefresh: Boolean = false) {
        if (!forceRefresh && noticeFeed.value.isNotEmpty()) return
        synchronized(noticePrefetchLock) {
            if (!forceRefresh && noticeFeed.value.isNotEmpty()) return
            if (noticePrefetchJob?.isActive == true) {
                if (!forceRefresh) return
                noticePrefetchGeneration += 1L
                noticePrefetchJob?.cancel()
                noticePrefetchJob = null
            }
            val generation = ++noticePrefetchGeneration
            val job = backgroundScope.launch(start = CoroutineStart.LAZY) {
                try {
                    repeat(NOTICE_PREFETCH_ATTEMPTS) { attemptIndex ->
                        if (noticePrefetchGeneration != generation || (!forceRefresh && noticeFeed.value.isNotEmpty())) {
                            return@launch
                        }
                        val items: List<NoticeEntry> = try {
                            val request = Request.Builder()
                                .url("https://www.aiub.edu/category/notices")
                                .header("User-Agent", PortalSessionClient.USER_AGENT)
                                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                                .build()
                            val call = PortalSessionClient.httpClient.newCall(request).apply {
                                timeout().timeout(NOTICE_PREFETCH_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
                            }
                            val html = call.execute().use { response ->
                                if (response.isSuccessful) response.body?.string().orEmpty() else ""
                            }
                            if (html.isBlank()) emptyList() else {
                                val doc = Jsoup.parse(html, "https://www.aiub.edu")
                                val prefs = preferences
                                buildList {
                                    for (element in doc.select(".notification")) {
                                        val title = element.selectFirst(".notification-text .title, .notification-text h2, h2")
                                            ?.text()?.trim()
                                            ?.ifBlank { element.selectFirst(".notification-text")?.text()?.trim().orEmpty() }
                                            .orEmpty()
                                        val anchor = element.closest("a") ?: element.selectFirst("a[href]")
                                        val href = anchor?.absUrl("href").orEmpty()
                                        if (title.isBlank() || href.isBlank()) continue
                                        val date = element.selectFirst(".date-custom")?.text()
                                            ?.replace(Regex("\\s+"), " ")?.trim().orEmpty()
                                        val canonical = prefs?.normalizeNoticeUrl(href) ?: href
                                        add(NoticeEntry(canonical, title, date, href))
                                    }
                                }
                            }
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Throwable) {
                            emptyList()
                        }

                        if (items.isNotEmpty()) {
                            val accepted = synchronized(noticePrefetchLock) {
                                if (noticePrefetchGeneration != generation ||
                                    (!forceRefresh && noticeFeed.value.isNotEmpty())
                                ) {
                                    false
                                } else {
                                    saveNoticeFeed(items.take(20), fetchedAtMillis = System.currentTimeMillis())
                                    true
                                }
                            }
                            if (accepted) {
                                mainHandler.post { refreshNoticeCounters() }
                                return@launch
                            }
                        }
                        if (attemptIndex + 1 < NOTICE_PREFETCH_ATTEMPTS) {
                            delay(NOTICE_PREFETCH_RETRY_DELAY_MILLIS * (attemptIndex + 1))
                        }
                    }
                } finally {
                    synchronized(noticePrefetchLock) {
                        if (noticePrefetchGeneration == generation) noticePrefetchJob = null
                    }
                }
            }
            noticePrefetchJob = job
            job.start()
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
        if (offlineHomeMode && offlineArchiveLoadedPath != null) return
        pendingOnlinePortalUrl = null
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
        cancelCachedHomeRefresh(clearPayload = true)
        swipeRefreshLocked = false
        errorText.value = null
        loadFraction.value = 0.05f
        initialLoadComplete.value = false
        activeUrl.value = initialUrl
        backAvailable.value = false
        forwardAvailable.value = false
        val webView = activeWebView ?: return
        pushCookiesToWebView {
            if (activeWebView === webView && !offlineHomeMode) {
                webView.loadUrl(initialUrl)
                refreshNoticesIfStale()
            }
        }
    }

    /** Navigates to a portal URL only after the user explicitly selects an action from cached Home. */
    fun openPortalAction(rawUrl: String) {
        val uri = runCatching { Uri.parse(rawUrl) }.getOrNull() ?: return
        val host = uri.host?.lowercase().orEmpty()
        if (uri.scheme !in setOf("http", "https") ||
            (host != "portal.aiub.edu" && !host.endsWith(".portal.aiub.edu"))
        ) return
        val targetUrl = uri.buildUpon().scheme("https").build().toString()
        if (Looper.myLooper() != Looper.getMainLooper()) {
            homeArchiveHandler.post { openPortalAction(targetUrl) }
            return
        }

        cancelHomeArchiveCapture()
        cancelCachedHomeRefresh(clearPayload = true)
        offlineHomeMode = false
        offlineArchiveLoadedPath = null
        swipeRefreshLocked = false
        errorText.value = null
        loadFraction.value = 0.05f
        initialLoadComplete.value = false
        activeUrl.value = targetUrl
        backAvailable.value = false
        forwardAvailable.value = false

        val webView = activeWebView
        if (webView == null) {
            pendingOnlinePortalUrl = targetUrl
            return
        }
        pendingOnlinePortalUrl = null
        pushCookiesToWebView {
            if (activeWebView === webView && !offlineHomeMode) webView.loadUrl(targetUrl)
        }
    }

    /** Applies authenticated refresh data to the currently displayed archive without navigating the WebView. */
    fun applyCachedHomeRefresh(snapshot: OfflineHomeSnapshot?, registration: HomeRegistrationRefresh?) {
        if (snapshot == null && registration == null) return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            homeArchiveHandler.post { applyCachedHomeRefresh(snapshot, registration) }
            return
        }
        val previousRefresh = pendingCachedHomeRefresh
        val previousSnapshot = previousRefresh?.snapshot
        val mergedSnapshot = when {
            snapshot == null -> previousSnapshot
            previousSnapshot == null -> snapshot
            snapshot.lastSyncedAtMillis >= previousSnapshot.lastSyncedAtMillis -> snapshot
            else -> previousSnapshot
        }
        pendingCachedHomeRefresh = CachedHomeRefresh(
            snapshot = mergedSnapshot,
            registration = registration ?: previousRefresh?.registration
        )
        cachedHomeRefreshGeneration += 1L
        cachedHomeRefreshStartedAtMillis = System.currentTimeMillis()
        if (offlineHomeMode && offlineArchiveLoadedPath != null) {
            activeWebView?.let { view ->
                scheduleCachedHomeRefreshAttempt(view, cachedHomeRefreshGeneration, 0L)
            }
        }
    }

    private fun scheduleCachedHomeRefreshAttempt(view: WebView, generation: Long, delayMillis: Long) {
        if (generation != cachedHomeRefreshGeneration || !offlineHomeMode || offlineArchiveLoadedPath == null) return
        pendingCachedHomeRefreshAttempt?.let(homeArchiveHandler::removeCallbacks)
        val runnable = Runnable {
            pendingCachedHomeRefreshAttempt = null
            if (generation != cachedHomeRefreshGeneration || !offlineHomeMode ||
                activeWebView !== view || offlineArchiveLoadedPath == null
            ) return@Runnable
            if (System.currentTimeMillis() - cachedHomeRefreshStartedAtMillis > CACHED_HOME_REFRESH_TIMEOUT_MS) {
                pendingCachedHomeRefresh = null
                return@Runnable
            }
            val refresh = pendingCachedHomeRefresh ?: return@Runnable
            view.evaluateJavascript(buildCachedHomeRefreshJavascript(refresh)) { result ->
                if (generation != cachedHomeRefreshGeneration || !offlineHomeMode || activeWebView !== view) {
                    return@evaluateJavascript
                }
                when (result) {
                    "true" -> {
                        pendingCachedHomeRefresh = null
                        cachedHomeRefreshNeedsArchiveSave = true
                        scheduleCachedHomeArchiveSave(view, generation, CACHED_HOME_ARCHIVE_SAVE_DELAY_MS)
                    }
                    "false" -> {
                        pendingCachedHomeRefresh = null
                        if (cachedHomeRefreshNeedsArchiveSave) {
                            scheduleCachedHomeArchiveSave(view, generation, CACHED_HOME_ARCHIVE_SAVE_DELAY_MS)
                        }
                    }
                    else -> scheduleCachedHomeRefreshAttempt(view, generation, CACHED_HOME_REFRESH_RETRY_MS)
                }
            }
        }
        pendingCachedHomeRefreshAttempt = runnable
        homeArchiveHandler.postDelayed(runnable, delayMillis.coerceAtLeast(0L))
    }

    private fun buildCachedHomeRefreshJavascript(refresh: CachedHomeRefresh): String {
        val payload = JSONObject()
        refresh.snapshot?.let { snapshot ->
            payload.put("schedule", JSONObject().put("days", JSONArray().apply {
                snapshot.datedSchedule.sortedBy { it.epochDay }.forEach { day ->
                    put(JSONObject().apply {
                        put("epochDay", day.epochDay)
                        put("classes", JSONArray().apply {
                            day.classes.forEach { course ->
                                put(JSONObject().apply {
                                    put("name", course.courseName)
                                    put("href", course.href)
                                    put("time", course.timeLabel)
                                    put("startMinute", course.startMinute)
                                    put("endMinute", course.endMinute)
                                    put("room", course.room)
                                })
                            }
                        })
                    })
                }
            }))
        }
        refresh.registration?.let { registration ->
            payload.put("registration", JSONObject().apply {
                put("selectedValue", registration.selectedSemesterValue)
                put("courseListHtml", registration.courseListHtml)
                put("options", JSONArray().apply {
                    registration.semesterOptions.forEach { option ->
                        put(JSONObject().put("value", option.value).put("label", option.label))
                    }
                })
            })
        }

        return """
            (function(p){try{
              var changed=false;
              if(p.schedule){
                if(typeof window.__aiubApplyHomeScheduleRefresh==='function'){
                  var scheduleChanged=window.__aiubApplyHomeScheduleRefresh(p.schedule);
                  if(scheduleChanged===null)return null;
                  changed=!!scheduleChanged||changed;
                }else{
                  var scheduleRoot=document.querySelector('#aiub-home-schedule-root');
                  if(!scheduleRoot){
                    var existingDay=document.querySelector('.aiub-schedule-day');
                    if(existingDay){var scheduleBody=existingDay.closest('.panel-body');scheduleRoot=scheduleBody&&scheduleBody.firstElementChild;}
                  }
                  var signature=JSON.stringify(p.schedule.days||[]);
                  if(scheduleRoot){
                    if(scheduleRoot.getAttribute('data-aiub-home-refresh-signature')!==signature){
                      var scheduleHeader=scheduleRoot.querySelector('.aiub-schedule-header-row');
                      if(!scheduleHeader)return null;
                      var child=scheduleHeader.nextElementSibling;
                      while(child){var oldChild=child;child=child.nextElementSibling;oldChild.remove();}
                      var totalClasses=0;
                      (p.schedule.days||[]).forEach(function(day){totalClasses+=(day.classes||[]).length;});
                      var countLabel=scheduleHeader.querySelector(':scope > span');
                      if(countLabel)countLabel.textContent=totalClasses+(totalClasses===1?' class':' classes');
                      (p.schedule.days||[]).forEach(function(day){
                        var date=new Date(1970,0,1+Number(day.epochDay));date.setHours(0,0,0,0);
                        var today=new Date();today.setHours(0,0,0,0);
                        var tomorrow=new Date(today);tomorrow.setDate(tomorrow.getDate()+1);
                        var isToday=date.getTime()===today.getTime(),isTomorrow=date.getTime()===tomorrow.getTime();
                        var label=isToday?'Today':isTomorrow?'Tomorrow':String(date.getDate()).padStart(2,'0')+'-'+
                          ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'][date.getMonth()]+'-'+date.getFullYear();
                        var section=document.createElement('div');section.className='aiub-schedule-day';
                        section.style.cssText='margin-bottom:22px;border-radius:16px;overflow:hidden;border:1.5px solid var(--aiub-border,#e2e8f0);box-shadow:0 2px 8px rgba(0,0,0,.04)';
                        var dayHead=document.createElement('div');dayHead.className='aiub-schedule-day-head';
                        dayHead.style.cssText='padding:14px 18px 12px;background:transparent;border-bottom:1.5px solid var(--aiub-border,#e2e8f0);display:flex;align-items:center;gap:10px';
                        var dayLabel=document.createElement('span');dayLabel.className='aiub-schedule-day-label';dayLabel.textContent=label;
                        dayLabel.style.cssText='font-size:17px;font-weight:700;color:var(--aiub-heading-alt,#374151);flex:1;text-transform:capitalize';dayHead.appendChild(dayLabel);
                        if(isToday||isTomorrow){var dayBadge=document.createElement('span');dayBadge.textContent=isToday?'Today':'Tomorrow';
                          dayBadge.style.cssText='font-size:11px;font-weight:700;padding:3px 10px;border-radius:20px;background:'+(isToday?'#eef2ff':'#f5f3ff')+';color:'+(isToday?'#4f46e5':'#7c3aed')+';border:1px solid '+(isToday?'#c7d2fe':'#ddd6fe');dayHead.appendChild(dayBadge);}
                        section.appendChild(dayHead);
                        var dayBody=document.createElement('div');dayBody.className='aiub-schedule-day-body';
                        dayBody.style.cssText='padding:14px 16px 16px;display:flex;flex-wrap:wrap;gap:12px;background:'+(isToday?'linear-gradient(160deg,#f8faff 0%,#f0f4ff 100%)':'linear-gradient(160deg,#fafafa 0%,#f8fafc 100%)');
                        (day.classes||[]).forEach(function(course){
                          var card=document.createElement('div');card.style.cssText='flex:1 1 230px;min-width:min(100%,230px);padding:14px;border-radius:12px;background:#fff;border:1px solid #dbeafe;box-shadow:0 2px 8px rgba(0,0,0,.05)';
                          var name=document.createElement('div');name.style.cssText='font-weight:700;font-size:14px;line-height:1.45;margin-bottom:10px;color:var(--aiub-text,#0f172a)';
                          var safeHref='#';try{var parsedHref=new URL(String(course.href||'#'),'https://portal.aiub.edu');if(parsedHref.protocol==='https:'&&parsedHref.hostname==='portal.aiub.edu')safeHref=parsedHref.href;}catch(e){}
                          var link=document.createElement('a');link.href=safeHref;link.textContent=String(course.name||'');link.style.cssText='color:var(--aiub-heading,#1e3a8a);text-decoration:none';name.appendChild(link);card.appendChild(name);
                          var time=document.createElement('div');time.textContent='Time: '+String(course.time||'');time.style.cssText='font-size:13px;margin-bottom:5px;color:var(--aiub-text-body,#374151)';card.appendChild(time);
                          var room=document.createElement('div');room.textContent='Room: '+String(course.room||'');room.style.cssText='font-size:13px;color:var(--aiub-text-body,#374151)';card.appendChild(room);
                          dayBody.appendChild(card);
                        });
                        section.appendChild(dayBody);scheduleRoot.appendChild(section);
                      });
                      scheduleRoot.setAttribute('data-aiub-home-refresh-signature',signature);
                      changed=true;
                    }
                  }else{
                    var table=document.querySelector('.scheduleTable');
                    if(!table)return null;
                    if(table.getAttribute('data-aiub-home-refresh-signature')!==signature){
                      var fragment=document.createDocumentFragment();
                      (p.schedule.days||[]).forEach(function(day){
                        var date=new Date(1970,0,1+Number(day.epochDay));
                        var today=new Date();today.setHours(0,0,0,0);
                        var tomorrow=new Date(today);tomorrow.setDate(tomorrow.getDate()+1);
                        var dateOnly=new Date(date);dateOnly.setHours(0,0,0,0);
                        var dayLabel=dateOnly.getTime()===today.getTime()?'Today':dateOnly.getTime()===tomorrow.getTime()?'Tomorrow':
                          String(date.getDate()).padStart(2,'0')+'-'+['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'][date.getMonth()]+'-'+date.getFullYear();
                        var row=document.createElement('div');row.className='row';
                        var dateCol=document.createElement('div');dateCol.className='col-md-2 col-xs-12';
                        var label=document.createElement('label');label.textContent=dayLabel;dateCol.appendChild(label);
                        var classCol=document.createElement('div');classCol.className='col-md-10 col-xs-12';
                        (day.classes||[]).forEach(function(course){
                          var item=document.createElement('div');item.className='col-md-6';
                          var link=document.createElement('a');link.href=course.href||'#';link.textContent=course.name||'';item.appendChild(link);
                          var details=document.createElement('div');details.appendChild(document.createTextNode('Time: '));
                          var time=document.createElement('label');time.textContent=course.time||'';details.appendChild(time);
                          details.appendChild(document.createTextNode(' Room: '));
                          var room=document.createElement('label');room.textContent=course.room||'';details.appendChild(room);
                          item.appendChild(details);classCol.appendChild(item);
                        });
                        row.appendChild(dateCol);row.appendChild(classCol);fragment.appendChild(row);
                      });
                      table.replaceChildren(fragment);
                      table.setAttribute('data-aiub-home-refresh-signature',signature);
                      changed=true;
                    }
                  }
                }
              }
              if(p.registration){
                if(typeof window.__aiubApplyHomeRegistrationRefresh==='function'){
                  var registrationChanged=window.__aiubApplyHomeRegistrationRefresh(p.registration);
                  if(registrationChanged===null)return null;
                  changed=!!registrationChanged||changed;
                }else{
                  var select=document.querySelector('#SemesterDropDown');
                  var list=document.querySelector('#divCourseList');
                  if(!list)return null;
                  var incoming=document.createElement('div');incoming.innerHTML=p.registration.courseListHtml||'';
                  var incomingCourses=Array.from(incoming.querySelectorAll('.StudentCourseList .panel.panel-primary'));
                  var emptyText=(incoming.innerText||incoming.textContent||'').toLowerCase();
                  if(!incomingCourses.length&&!/no registered course|no course|no record|not registered/.test(emptyText))return null;
                  var nextOptions=(p.registration.options||[]).map(function(item){return [String(item.value||''),String(item.label||'')]});
                  var previous=JSON.stringify({
                    html:list.innerHTML,
                    options:select?Array.from(select.options).map(function(o){return [o.value,o.textContent.trim()]}):[],
                    selected:select?select.value:''
                  });
                  var next=JSON.stringify({html:incoming.innerHTML,options:nextOptions,selected:String(p.registration.selectedValue||'')});
                  if(previous!==next){
                    var registrationBody=list.closest('.panel-body');
                    if(registrationBody){
                      registrationBody.style.setProperty('overflow','visible','important');
                      registrationBody.style.setProperty('height','auto','important');
                      registrationBody.style.setProperty('max-height','none','important');
                    }
                    list.style.setProperty('height','auto','important');
                    list.style.setProperty('max-height','none','important');
                    list.style.setProperty('overflow','visible','important');
                    list.innerHTML=incoming.innerHTML;
                    if(select){
                      select.replaceChildren();
                      (p.registration.options||[]).forEach(function(item){
                        var option=document.createElement('option');option.value=String(item.value||'');option.textContent=String(item.label||'');
                        option.selected=option.value===String(p.registration.selectedValue||'');select.appendChild(option);
                      });
                      if(p.registration.selectedValue)select.value=String(p.registration.selectedValue);
                    }

                    var root=document.querySelector('#aiub-home-registration-root');
                    if(!root){
                      var visibleCard=document.querySelector('.aiub-homereg-card');
                      var visiblePanelBody=visibleCard&&visibleCard.closest('.panel-body');
                      if(visiblePanelBody)root=Array.from(visiblePanelBody.children).find(function(child){return child.querySelector('.aiub-homereg-header-row')})||null;
                    }
                    if(root){
                      var header=root.querySelector('.aiub-homereg-header-row');
                      var nextNode=header?header.nextElementSibling:root.firstElementChild;
                      while(nextNode){var removeNode=nextNode;nextNode=nextNode.nextElementSibling;removeNode.remove();}
                      var courses=incomingCourses.map(function(course){
                        var body=course.querySelector('.panel-body'),footer=course.querySelector('.panel-footer');
                        var nameNode=body&&Array.from(body.childNodes).find(function(node){return node.nodeType===3&&node.textContent.trim()});
                        var labels=body?Array.from(body.querySelectorAll('.label')).map(function(label){
                          return {text:label.textContent.trim(),type:label.classList.contains('label-success')?'success':label.classList.contains('label-danger')?'danger':'info'};
                        }):[];
                        var result=body?Array.from(body.querySelectorAll(':scope > div')).find(function(div){return div.textContent.includes('Result')}):null;
                        var links=footer?Array.from(footer.querySelectorAll('a')).map(function(link){return {text:link.textContent.trim(),href:link.getAttribute('href')||'#'}}):[];
                        return {name:nameNode?nameNode.textContent.trim():'',labels:labels,result:result?result.textContent.trim():'',links:links,
                          dropped:labels.some(function(label){return label.text.toLowerCase().indexOf('drop')>=0})};
                      });
                      var activeCount=courses.filter(function(course){return !course.dropped}).length;
                      var droppedCount=courses.length-activeCount;
                      var totalPill=root.querySelector('.aiub-homereg-stat-pill.is-total');
                      var activePill=root.querySelector('.aiub-homereg-stat-pill.is-active');
                      var droppedPill=root.querySelector('.aiub-homereg-stat-pill.is-drop');
                      if(totalPill)totalPill.textContent=courses.length+' total';
                      if(activePill){activePill.textContent=activeCount+' active';activePill.style.display=activeCount?'':'none';}
                      if(droppedPill){droppedPill.textContent=droppedCount+' dropped';droppedPill.style.display=droppedCount?'':'none';}
                      var grid=document.createElement('div');
                      grid.style.cssText='display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,230px),1fr));gap:12px';
                      if(!courses.length){
                        var empty=document.createElement('div');empty.textContent='No registered courses found.';
                        empty.style.cssText='text-align:center;padding:32px 0;color:#94a3b8;font-size:13px';grid.appendChild(empty);
                      }
                      courses.forEach(function(course,index){
                        var dropped=course.dropped;
                        var border=dropped?'#d1d5db':'#dbeafe';
                        var card=document.createElement('div');card.className='aiub-homereg-card';
                        card.style.cssText='background:'+(dropped?'linear-gradient(145deg,#f5f5f5,#eeeeee,#e8e8e8)':'linear-gradient(180deg,#f8fafc 0%,#eef2ff 100%)')+
                          ';border:1.5px solid '+border+';border-radius:14px;overflow:hidden;display:flex;flex-direction:column;box-shadow:0 2px 8px rgba(0,0,0,.05);opacity:'+(dropped?'.72':'1');
                        var stripe=document.createElement('div');stripe.style.cssText='height:3px;background:'+(dropped?'linear-gradient(90deg,#9ca3af,#6b7280)':'linear-gradient(90deg,#2563eb,#60a5fa)')+';flex-shrink:0';card.appendChild(stripe);
                        var content=document.createElement('div');content.style.cssText='padding:13px 15px;flex:1';
                        if(course.name){var title=document.createElement('div');title.className='aiub-course-title';title.textContent=course.name;
                          title.style.cssText='font-weight:700;font-size:13px;line-height:1.45;margin-bottom:8px;color:var(--aiub-text,#0f172a)';content.appendChild(title);}
                        if(course.result){var result=document.createElement('div');result.textContent=course.result;
                          result.style.cssText='font-size:11px;color:#64748b;margin-bottom:8px';content.appendChild(result);}
                        if(course.labels.length){var badgeRow=document.createElement('div');badgeRow.style.cssText='display:flex;flex-wrap:wrap;gap:5px';
                          course.labels.forEach(function(label){var badge=document.createElement('span');badge.className='aiub-homereg-badge is-'+label.type;badge.textContent=label.text;
                            badge.style.cssText='display:inline-block;font-size:10px;font-weight:700;padding:2px 8px;border-radius:20px;background:'+(label.type==='success'?'#f0fdf4':label.type==='danger'?'#fff1f2':'#eff6ff')+
                              ';color:'+(label.type==='success'?'#166534':label.type==='danger'?'#be123c':'#1d4ed8')+';border:1px solid '+(label.type==='success'?'#bbf7d0':label.type==='danger'?'#fecdd3':'#bfdbfe');badgeRow.appendChild(badge);});
                          content.appendChild(badgeRow);}
                        card.appendChild(content);
                        if(course.links.length){var footer=document.createElement('div');footer.className='aiub-homereg-card-footer';footer.style.cssText='display:flex;flex-wrap:wrap;gap:3px 10px;padding:9px 15px;background:rgba(255,255,255,.55);border-top:1px solid '+border;
                          course.links.forEach(function(link){var anchor=document.createElement('a');anchor.textContent=link.text;anchor.href=link.href;anchor.style.cssText='font-size:11px;font-weight:600;color:var(--aiub-heading-alt,#1e3a5f);text-decoration:none';footer.appendChild(anchor);});card.appendChild(footer);}
                        grid.appendChild(card);
                      });
                      root.appendChild(grid);
                      var visibleSelect=root.querySelector('.aiub-homereg-select');
                      if(visibleSelect){
                        visibleSelect.replaceChildren();
                        (p.registration.options||[]).forEach(function(item){var option=document.createElement('option');option.value=String(item.value||'');option.textContent=String(item.label||'');visibleSelect.appendChild(option);});
                        if(p.registration.selectedValue)visibleSelect.value=String(p.registration.selectedValue);
                      }
                    }
                    changed=true;
                  }
                }
              }
              return changed;
            }catch(e){return null}})($payload)
        """.trimIndent()
    }

    private fun scheduleCachedHomeArchiveSave(view: WebView, generation: Long, delayMillis: Long) {
        if (generation != cachedHomeRefreshGeneration || !offlineHomeMode || activeWebView !== view) return
        pendingCachedHomeArchiveSave?.let(homeArchiveHandler::removeCallbacks)
        val runnable = Runnable {
            pendingCachedHomeArchiveSave = null
            saveRefreshedCachedHomeArchive(view, generation)
        }
        pendingCachedHomeArchiveSave = runnable
        homeArchiveHandler.postDelayed(runnable, delayMillis.coerceAtLeast(0L))
    }

    private fun saveRefreshedCachedHomeArchive(view: WebView, generation: Long) {
        if (generation != cachedHomeRefreshGeneration || !offlineHomeMode || activeWebView !== view) return
        if (cachedHomeArchiveSaveInFlight) {
            scheduleCachedHomeArchiveSave(view, generation, CACHED_HOME_ARCHIVE_SAVE_RETRY_MS)
            return
        }
        val target = runCatching {
            File.createTempFile(CACHED_HOME_ARCHIVE_PREFIX, ".mht", appContext.cacheDir)
        }.getOrNull() ?: return
        cachedHomeArchiveSaveInFlight = true
        try {
            view.saveWebArchive(target.absolutePath, false) { savedPath ->
                homeArchiveHandler.post {
                    cachedHomeArchiveSaveInFlight = false
                    val archive = savedPath?.takeIf { it.isNotBlank() }?.let(::File) ?: target
                    if (generation == cachedHomeRefreshGeneration && offlineHomeMode &&
                        activeWebView === view && archive.isFile && archive.length() > 0L
                    ) {
                        if (archive.absolutePath != target.absolutePath) target.delete()
                        cachedHomeRefreshNeedsArchiveSave = false
                        val callback = onHomeArchiveSaved
                        if (callback != null) callback(archive) else archive.delete()
                    } else {
                        archive.delete()
                        if (target.absolutePath != archive.absolutePath) target.delete()
                    }
                }
            }
        } catch (_: Throwable) {
            cachedHomeArchiveSaveInFlight = false
            target.delete()
        }
    }

    private fun cancelCachedHomeRefresh(clearPayload: Boolean) {
        cachedHomeRefreshGeneration += 1L
        pendingCachedHomeRefreshAttempt?.let(homeArchiveHandler::removeCallbacks)
        pendingCachedHomeRefreshAttempt = null
        pendingCachedHomeArchiveSave?.let(homeArchiveHandler::removeCallbacks)
        pendingCachedHomeArchiveSave = null
        cachedHomeRefreshStartedAtMillis = 0L
        if (clearPayload) {
            pendingCachedHomeRefresh = null
            cachedHomeRefreshNeedsArchiveSave = false
        }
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

    private fun jsFallbackInjector(url: String?, forcePlusEntry: Boolean = false): String {
        val path = runCatching { if (url != null) Uri.parse(url).path?.lowercase().orEmpty() else "" }.getOrDefault("")
        if (path.contains("/print")) return JS_PRINT_ADAPTER
        val extCode = if (isPlusEnabled && path.startsWith("/student")) {
            if (forcePlusEntry) {
                "var h=document.head||document.documentElement;" +
                    "if(!document.getElementById('aiub-plus-css')){" +
                    "var l=document.createElement('link');l.id='aiub-plus-css';l.rel='stylesheet';" +
                    "l.href='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.css';h.appendChild(l);}" +
                    "if(!window.__aiubPlusEntryLoaded){var old=document.getElementById('aiub-plus-js');if(old)old.remove();" +
                    "var s=document.createElement('script');s.id='aiub-plus-js';" +
                    "s.src='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.js';h.appendChild(s);}"
            } else {
                "if(!window.__aiubPlusEntryLoaded&&!document.getElementById('aiub-plus-js')){" +
                    "var h=document.head||document.documentElement;" +
                    "if(!document.getElementById('aiub-plus-css')){" +
                    "var l=document.createElement('link');l.id='aiub-plus-css';l.rel='stylesheet';" +
                    "l.href='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.css';h.appendChild(l);}" +
                    "var s=document.createElement('script');s.id='aiub-plus-js';" +
                    "s.src='https://portal.aiub.edu/__aiub_plus_assets__/aiub_plus.js';h.appendChild(s);}"
            }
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

    fun pushCookiesToWebView(onComplete: () -> Unit = {}) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { pushCookiesToWebView(onComplete) }
            return
        }
        val cookieManager = CookieManager.getInstance()
        cookieManager.setAcceptCookie(true)
        val cookieWrites = PortalSessionClient.activeCookies().flatMap { cookie ->
            val line = "${cookie.name}=${cookie.value}; Domain=${cookie.domain}; Path=${cookie.path}"
            listOf("https://portal.aiub.edu" to line, "https://aiub.edu" to line)
        }
        if (cookieWrites.isEmpty()) {
            cookieManager.flush()
            onComplete()
            return
        }

        val writesRemaining = AtomicInteger(cookieWrites.size)
        val completionSent = AtomicBoolean(false)
        var timeoutRunnable: Runnable? = null
        fun finishSync() {
            if (!completionSent.compareAndSet(false, true)) return
            timeoutRunnable?.let(mainHandler::removeCallbacks)
            cookieManager.flush()
            onComplete()
        }
        fun finishWrite() {
            if (writesRemaining.decrementAndGet() == 0) {
                mainHandler.post { finishSync() }
            }
        }
        timeoutRunnable = Runnable { finishSync() }
        mainHandler.postDelayed(timeoutRunnable!!, WEBVIEW_COOKIE_SYNC_TIMEOUT_MILLIS)
        cookieWrites.forEach { (url, cookie) ->
            try {
                cookieManager.setCookie(url, cookie) { finishWrite() }
            } catch (_: Throwable) {
                finishWrite()
            }
        }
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
                val scheme = uri.scheme ?: return true
                if (offlineHomeMode) {
                    if (!request.isForMainFrame) return true
                    val host = uri.host.orEmpty()
                    val portalHost = host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu")
                    val isPortalPdfNotice = portalHost && hasPdfExtension(urlStr) &&
                        (urlStr.lowercase().contains("notice") || activeUrl.value.lowercase().contains("/student/home"))
                    when {
                        isPortalPdfNotice || isMainAiubHost(host) -> {
                            Handler(Looper.getMainLooper()).post {
                                onOpenInAppNotice?.invoke(
                                    urlStr,
                                    if (hasPdfExtension(urlStr)) "AIUB Notice PDF" else "AIUB Notice"
                                )
                            }
                        }
                        portalHost && scheme in setOf("http", "https") -> {
                            val targetUrl = uri.buildUpon().scheme("https").build().toString()
                            Handler(Looper.getMainLooper()).post {
                                val action = onRequestLivePortalAction
                                if (action != null) action(targetUrl)
                                else onShowToast?.invoke("The live portal is not ready yet. Try again.")
                            }
                        }
                        scheme == "file" -> return false
                        scheme == "intent" -> runCatching {
                            val intent = Intent.parseUri(urlStr, Intent.URI_INTENT_SCHEME).apply {
                                addCategory(Intent.CATEGORY_BROWSABLE)
                                component = null
                            }
                            view.context.startActivity(intent)
                        }
                        else -> launchExternalBrowser(view.context, uri)
                    }
                    return true
                }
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
                if (offlineHomeMode) {
                    view.evaluateJavascript(jsFallbackInjector(OFFLINE_HOME_PAGE_URL, forcePlusEntry = true), null)
                    if (pendingCachedHomeRefresh != null) {
                        scheduleCachedHomeRefreshAttempt(view, cachedHomeRefreshGeneration, CACHED_HOME_REFRESH_RETRY_MS)
                    }
                } else {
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
                        val portalHost = host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu")
                        val isPortalNoticePdf = portalHost && hasPdfExtension(urlStr) &&
                            (urlStr.lowercase().contains("notice") || activeUrl.value.lowercase().contains("/student/home"))
                        when {
                            offlineHomeMode && portalHost && !isPortalNoticePdf -> {
                                val targetUrl = uri.buildUpon().scheme("https").build().toString()
                                Handler(Looper.getMainLooper()).post {
                                    val action = onRequestLivePortalAction
                                    if (action != null) action(targetUrl)
                                    else onShowToast?.invoke("The live portal is not ready yet. Try again.")
                                }
                            }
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
            val requestedUrl = pendingOnlinePortalUrl ?: initialUrl
            pendingOnlinePortalUrl = null
            pushCookiesToWebView {
                // CookieManager.setCookie is asynchronous; wait until OkHttp-authenticated
                // cookies reach WebView before requesting the signed-in portal.
                if (activeWebView === wv && !offlineHomeMode) wv.loadUrl(requestedUrl)
            }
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
        cancelCachedHomeRefresh(clearPayload = true)
        offlineHomeMode = false
        offlineArchiveLoadedPath = null
        pendingOnlinePortalUrl = null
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
        if (noticeFeed.value.isEmpty()) unreadNoticeCount.value = 0
        refreshNoticeCounters()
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
