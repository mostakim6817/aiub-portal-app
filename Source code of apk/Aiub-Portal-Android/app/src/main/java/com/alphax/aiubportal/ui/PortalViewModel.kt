package com.alphax.aiubportal.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Base64
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.alphax.aiubportal.core.auth.PortalAuthenticator
import com.alphax.aiubportal.core.model.PortalAuthState
import com.alphax.aiubportal.core.model.PortalSettings
import com.alphax.aiubportal.core.model.StudentProfile
import com.alphax.aiubportal.core.profile.StudentProfileService
import com.alphax.aiubportal.core.offline.OfflineHomeAccountPolicy
import com.alphax.aiubportal.core.offline.OfflineHomeCacheRepository
import com.alphax.aiubportal.core.offline.OfflineHomeCacheStore
import com.alphax.aiubportal.core.offline.OfflineHomeStartupPolicy
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.core.offline.StudentHomeSnapshotService
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperValidation
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.portal.PortalWebSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PortalViewModel(app: Application) : AndroidViewModel(app) {

    val preferences = AppPreferences(app)
    val authenticator = PortalAuthenticator(app, preferences)

    private val cacheStore = OfflineHomeCacheStore(app)
    private val cacheRepository = OfflineHomeCacheRepository(cacheStore)
    private val _offlineSnapshot = MutableStateFlow<OfflineHomeSnapshot?>(null)
    val offlineSnapshot: StateFlow<OfflineHomeSnapshot?> = _offlineSnapshot

    private val _cacheLoaded = MutableStateFlow(false)
    private val _cachedHomeVisible = MutableStateFlow(false)
    val cachedHomeVisible: StateFlow<Boolean> = _cachedHomeVisible

    private val _startupReady = MutableStateFlow(false)
    val startupReady: StateFlow<Boolean> = _startupReady

    private val _silentAutoSignIn = MutableStateFlow(false)
    val silentAutoSignIn: StateFlow<Boolean> = _silentAutoSignIn

    private val _settings = MutableStateFlow(loadSettingsFromPrefs())
    val settings: StateFlow<PortalSettings> = _settings

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _profile = MutableStateFlow<StudentProfile?>(null)
    val profile: StateFlow<StudentProfile?> = _profile

    @Volatile
    private var userSignedOutManually = false
    private var manualLoginRequested = false
    private var autoSignInGeneration = 0L
    private val cacheLifecycleLock = Any()
    @Volatile
    private var offlineCacheGeneration = 0L
    private var autoLoginJob: Job? = null
    private var loginJob: Job? = null
    private var cacheLoadJob: Job? = null
    private var cacheSyncJob: Job? = null
    private var pendingCredentialAction: PendingCredentialAction? = null
    private val connectivityManager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var connectivityCallbackRegistered = false
    private var lastKnownInternetAvailable = false
    private val connectivityCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = dispatchConnectivityCheck()
        override fun onLost(network: Network) = dispatchConnectivityCheck()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            dispatchConnectivityCheck()
    }

    init {
        DownloadRepository.initialize(app)
        PortalWebSession.attachPreferences(preferences)

        viewModelScope.launch {
            authenticator.authState.collect { state ->
                when (state) {
                    PortalAuthState.Authenticated -> handleAuthenticationSuccess()
                    is PortalAuthState.ChallengeRequired -> {
                        _silentAutoSignIn.value = false
                        manualLoginRequested = false
                        if (_cacheLoaded.value) resolveStartupState()
                    }
                    is PortalAuthState.Failed -> {
                        _silentAutoSignIn.value = false
                        manualLoginRequested = false
                        if (_cacheLoaded.value) resolveStartupState()
                    }
                    else -> Unit
                }
            }
        }

        registerConnectivityMonitor()
        loadCachedHomeAsync()
        startAutomaticSignIn()
    }

    private fun registerConnectivityMonitor() {
        lastKnownInternetAvailable = hasInternetConnection()
        val manager = connectivityManager ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(connectivityCallback)
            connectivityCallbackRegistered = true
        }
    }

    private fun dispatchConnectivityCheck() {
        viewModelScope.launch {
            val internetAvailable = hasInternetConnection()
            val connectionRestored = internetAvailable && !lastKnownInternetAvailable
            lastKnownInternetAvailable = internetAvailable

            if (connectionRestored && canAutoSignIn() &&
                authenticator.authState.value !is PortalAuthState.Authenticated
            ) {
                startAutomaticSignIn()
            }
            if (_cacheLoaded.value) resolveStartupState()
        }
    }

    private fun loadCachedHomeAsync() {
        val generationAtStart = offlineCacheGeneration
        cacheLoadJob = viewModelScope.launch {
            val (snapshot, cachedProfile) = try {
                withContext(Dispatchers.IO) {
                    val loaded = synchronized(cacheLifecycleLock) {
                        cacheRepository.loadForAccount(preferences.savedUserId)
                    }
                    loaded to cachedProfile(loaded)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null to null
            }

            if (generationAtStart == offlineCacheGeneration && !userSignedOutManually && snapshot != null) {
                val currentSnapshot = _offlineSnapshot.value
                val cachedSnapshotIsNewer = currentSnapshot == null ||
                    snapshot.lastSyncedAtMillis >= currentSnapshot.lastSyncedAtMillis
                if (cachedSnapshotIsNewer) {
                    _offlineSnapshot.value = snapshot
                    if (cachedProfile != null) _profile.value = cachedProfile
                }
            }
            _cacheLoaded.value = true
            resolveStartupState()
        }
    }

    private fun resolveStartupState() {
        if (!_cacheLoaded.value) return

        val authState = authenticator.authState.value
        val internetAvailable = hasInternetConnection()
        val shouldShowCachedHome = OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = _offlineSnapshot.value != null,
            internetAvailable = internetAvailable,
            userSignedOutManually = userSignedOutManually,
            manualLoginInProgress = manualLoginRequested,
            automaticSignInInProgress =
                (authState == PortalAuthState.Idle || authState is PortalAuthState.Busy) &&
                    _silentAutoSignIn.value && autoLoginJob?.isActive == true,
            networkFailure = authState is PortalAuthState.Failed &&
                OfflineHomeStartupPolicy.isConnectivityFailure(authState.reason)
        )
        when {
            userSignedOutManually -> showLoginScreen()
            shouldShowCachedHome -> showCachedHome()
            authState is PortalAuthState.Authenticated -> showLiveHome()
            authState is PortalAuthState.ChallengeRequired -> showLoginScreen()
            authState is PortalAuthState.Busy -> {
                _cachedHomeVisible.value = false
                _startupReady.value = manualLoginRequested
            }
            authState is PortalAuthState.Failed -> showLoginScreen()
            canAutoSignIn() && internetAvailable -> {
                if (autoLoginJob?.isActive != true) startAutomaticSignIn()
            }
            else -> showLoginScreen()
        }
    }

    private fun showCachedHome() {
        if (_offlineSnapshot.value == null) {
            showLoginScreen()
            return
        }
        _cachedHomeVisible.value = true
        _startupReady.value = true
    }

    private fun showLiveHome() {
        _cachedHomeVisible.value = false
        _startupReady.value = true
    }

    private fun showLoginScreen() {
        _cachedHomeVisible.value = false
        _startupReady.value = true
    }

    private fun canAutoSignIn(): Boolean =
        !userSignedOutManually && preferences.autoSignIn && preferences.hasSavedLogin &&
            preferences.savedUserId.isNotBlank() && preferences.savedPassword.isNotBlank()

    private fun hasInternetConnection(): Boolean = runCatching {
        val manager = connectivityManager ?: return@runCatching false
        val network = manager.activeNetwork ?: return@runCatching false
        val capabilities = manager.getNetworkCapabilities(network) ?: return@runCatching false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun clearOfflineSnapshot() {
        synchronized(cacheLifecycleLock) {
            offlineCacheGeneration += 1L
            cacheRepository.clear()
            _offlineSnapshot.value = null
            _profile.value = null
        }
    }

    private fun handleAuthenticationSuccess() {
        if (userSignedOutManually) {
            authenticator.clearSession()
            return
        }

        userSignedOutManually = false
        manualLoginRequested = false
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        val authenticatedId = authenticator.signedInUser.trim()
        val previousSnapshot = _offlineSnapshot.value
        if (previousSnapshot != null &&
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(previousSnapshot.studentId, authenticatedId)
        ) {
            cacheSyncJob?.cancel()
            clearOfflineSnapshot()
        }
        pendingCredentialAction?.let(::applyCredentialAction)
        pendingCredentialAction = null
        autoLoginJob = null
        loginJob = null
        refreshProfileAndOfflineCache()
    }

    private fun applyCredentialAction(action: PendingCredentialAction) {
        when (action) {
            is PendingCredentialAction.Save -> {
                preferences.savedUserId = action.studentId
                preferences.savedPassword = action.password
                preferences.hasSavedLogin = true
            }
            PendingCredentialAction.Clear -> preferences.wipeSavedCredentials()
        }
    }

    private fun refreshProfileAndOfflineCache() {
        val signedInUser = authenticator.signedInUser.trim()
        if (signedInUser.isEmpty()) return

        cacheSyncJob?.cancel()
        val generationAtStart = offlineCacheGeneration
        cacheSyncJob = viewModelScope.launch {
            val (liveProfile, updatedSnapshot) = try {
                withContext(Dispatchers.IO) {
                    coroutineScope {
                        val profileRequest = async {
                            try {
                                StudentProfileService.loadCurrentProfile()
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        val homeRequest = async {
                            try {
                                StudentHomeSnapshotService.load(signedInUser)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Throwable) {
                                null
                            }
                        }
                        profileRequest.await() to homeRequest.await()
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null to null
            }

            val accountStillCurrent = authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
            if (generationAtStart != offlineCacheGeneration || userSignedOutManually || !accountStillCurrent) return@launch
            liveProfile?.let { _profile.value = it }

            if (updatedSnapshot != null) {
                val saved = try {
                    withContext(Dispatchers.IO) {
                        synchronized(cacheLifecycleLock) {
                            if (generationAtStart != offlineCacheGeneration || userSignedOutManually ||
                                !authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
                            ) {
                                false
                            } else {
                                cacheStore.save(updatedSnapshot)
                                true
                            }
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    false
                }
                if (saved && generationAtStart == offlineCacheGeneration && !userSignedOutManually &&
                    authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
                ) {
                    _offlineSnapshot.value = updatedSnapshot
                }
            }
        }
    }

    private fun startAutomaticSignIn() {
        if (userSignedOutManually ||
            !preferences.autoSignIn ||
            !preferences.hasSavedLogin ||
            preferences.savedUserId.isBlank() ||
            preferences.savedPassword.isBlank() ||
            authenticator.authState.value is PortalAuthState.Authenticated
        ) {
            _silentAutoSignIn.value = false
            if (_cacheLoaded.value) resolveStartupState()
            return
        }
        if (!hasInternetConnection()) {
            _silentAutoSignIn.value = false
            if (_cacheLoaded.value) resolveStartupState()
            return
        }
        if (autoLoginJob?.isActive == true) return

        val studentId = preferences.savedUserId
        val password = preferences.savedPassword
        val attemptGeneration = ++autoSignInGeneration
        _silentAutoSignIn.value = true
        if (_offlineSnapshot.value != null) {
            _cachedHomeVisible.value = true
            _startupReady.value = true
        } else {
            _cachedHomeVisible.value = false
            _startupReady.value = false
        }
        autoLoginJob = viewModelScope.launch {
            try {
                authenticator.signIn(
                    studentId = studentId,
                    password = password,
                    maxCaptchaAttempts = MAX_AUTO_CAPTCHA_ATTEMPTS,
                    requestTimeoutMillis = AUTO_AUTH_REQUEST_TIMEOUT_MILLIS
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Recover to a clean auth state before revealing the existing login form.
                authenticator.clearSession()
            } finally {
                if (attemptGeneration == autoSignInGeneration &&
                    authenticator.authState.value !is PortalAuthState.ChallengeRequired
                ) {
                    _silentAutoSignIn.value = false
                    if (_cacheLoaded.value) resolveStartupState()
                }
            }
        }
    }

    private fun cachedProfile(snapshot: OfflineHomeSnapshot?): StudentProfile? {
        snapshot ?: return null
        val avatar = snapshot.avatarJpegBase64?.let { encoded ->
            runCatching {
                val bytes = Base64.decode(encoded, Base64.NO_WRAP)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
        return StudentProfile(fullName = snapshot.studentName, avatar = avatar)
    }

    private fun loadSettingsFromPrefs() = PortalSettings(
        themeMode = preferences.themeMode,
        autoSolveCaptcha = preferences.autoSolveCaptcha,
        hapticsEnabled = preferences.hapticsEnabled,
        animationsEnabled = preferences.animationsEnabled,
        autoSignIn = preferences.autoSignIn,
        downloadAlerts = preferences.downloadAlerts,
        captchaAttemptLimit = preferences.captchaAttemptLimit,
        portalPlusActive = preferences.portalPlusActive,
        moduleToggles = preferences.readModuleToggles(),
        registrationHelperEnabled = preferences.registrationHelperEnabled
    )

    fun mutateSettings(transform: (PortalSettings) -> PortalSettings) {
        val before = _settings.value
        val after = transform(before)
        _settings.value = after
        preferences.themeMode = after.themeMode
        preferences.autoSolveCaptcha = after.autoSolveCaptcha
        preferences.hapticsEnabled = after.hapticsEnabled
        preferences.animationsEnabled = after.animationsEnabled
        preferences.autoSignIn = after.autoSignIn
        preferences.downloadAlerts = after.downloadAlerts
        preferences.captchaAttemptLimit = after.captchaAttemptLimit
        preferences.portalPlusActive = after.portalPlusActive
        preferences.writeModuleToggles(after.moduleToggles)
        preferences.registrationHelperEnabled = after.registrationHelperEnabled
        if (before.registrationHelperEnabled != after.registrationHelperEnabled) {
            PortalWebSession.setRegistrationHelperEnabled(after.registrationHelperEnabled)
        }

        if (before.portalPlusActive != after.portalPlusActive || before.moduleToggles != after.moduleToggles) {
            PortalWebSession.notifyExtensionConfigChanged()
        }
    }

    fun syncExtensionTogglesFromStore() {
        _settings.value = _settings.value.copy(
            portalPlusActive = preferences.portalPlusActive,
            moduleToggles = preferences.readModuleToggles()
        )
    }

    fun showMessage(text: String) {
        _snackbarEvents.tryEmit(text)
    }

    fun saveRegistrationHelperConfig(rawJson: String): RegistrationHelperValidation {
        val validation = RegistrationHelperConfigParser.validateAndNormalize(rawJson)
        val config = validation.config ?: return validation
        PortalWebSession.saveRegistrationHelperConfig(config.canonicalJson)
        showMessage("Registration Helper course plan saved")
        return validation
    }

    fun startRegistrationHelper() = PortalWebSession.startRegistrationHelper()

    fun stopRegistrationHelper() = PortalWebSession.stopRegistrationHelper()

    fun signIn(studentId: String, password: String, rememberOnDevice: Boolean) {
        val normalizedId = studentId.trim()
        if (normalizedId.isEmpty() || password.isEmpty()) return
        val existingSnapshot = _offlineSnapshot.value
        if (existingSnapshot != null &&
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(existingSnapshot.studentId, normalizedId)
        ) {
            cacheSyncJob?.cancel()
            clearOfflineSnapshot()
        }
        userSignedOutManually = false
        manualLoginRequested = true
        autoSignInGeneration += 1L
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        pendingCredentialAction = if (rememberOnDevice) {
            PendingCredentialAction.Save(normalizedId, password)
        } else {
            PendingCredentialAction.Clear
        }
        autoLoginJob?.cancel()
        loginJob?.cancel()
        loginJob = viewModelScope.launch {
            try {
                authenticator.signIn(normalizedId, password)
                if (authenticator.authState.value !is PortalAuthState.Authenticated) {
                    pendingCredentialAction = null
                }
            } catch (cancelled: CancellationException) {
                pendingCredentialAction = null
                throw cancelled
            } catch (_: Throwable) {
                pendingCredentialAction = null
            }
        }
    }

    fun signOut() {
        userSignedOutManually = true
        manualLoginRequested = false
        autoSignInGeneration += 1L
        autoLoginJob?.cancel()
        loginJob?.cancel()
        cacheSyncJob?.cancel()
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        pendingCredentialAction = null
        preferences.wipeSavedCredentials()
        clearOfflineSnapshot()
        resetPortalSession()
    }

    fun handleSessionExpired() {
        autoSignInGeneration += 1L
        autoLoginJob?.cancel()
        autoLoginJob = null
        loginJob?.cancel()
        resetPortalSession()
        startAutomaticSignIn()
    }

    private fun resetPortalSession() {
        authenticator.clearSession()
        _profile.value = null
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
    }

    override fun onCleared() {
        autoLoginJob?.cancel()
        loginJob?.cancel()
        cacheLoadJob?.cancel()
        cacheSyncJob?.cancel()
        if (connectivityCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(connectivityCallback) }
            connectivityCallbackRegistered = false
        }
        super.onCleared()
    }

    private sealed interface PendingCredentialAction {
        data class Save(val studentId: String, val password: String) : PendingCredentialAction
        data object Clear : PendingCredentialAction
    }

    private companion object {
        const val MAX_AUTO_CAPTCHA_ATTEMPTS = 3
        const val AUTO_AUTH_REQUEST_TIMEOUT_MILLIS = 10_000L
    }
}
