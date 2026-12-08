package com.alphax.aiubportal.ui

import android.app.Application
import android.content.Context
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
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
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.core.offline.OfflineLoginPhase
import com.alphax.aiubportal.core.offline.OfflineLoginRetryPolicy
import com.alphax.aiubportal.core.offline.OfflineLoginUiState
import com.alphax.aiubportal.core.offline.StudentHomeSnapshotService
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperValidation
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.portal.PortalWebSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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
    private val _offlineSnapshot = MutableStateFlow(loadCurrentAccountCache())
    val offlineSnapshot: StateFlow<OfflineHomeSnapshot?> = _offlineSnapshot

    private val _offlineLoginUi = MutableStateFlow(OfflineLoginUiState())
    val offlineLoginUi: StateFlow<OfflineLoginUiState> = _offlineLoginUi

    private val _loginScreenRequested = MutableStateFlow(false)
    val loginScreenRequested: StateFlow<Boolean> = _loginScreenRequested

    private val _settings = MutableStateFlow(loadSettingsFromPrefs())
    val settings: StateFlow<PortalSettings> = _settings

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _profile = MutableStateFlow<StudentProfile?>(cachedProfile(_offlineSnapshot.value))
    val profile: StateFlow<StudentProfile?> = _profile

    @Volatile
    private var userSignedOutManually = false
    private val cacheLifecycleLock = Any()
    @Volatile
    private var offlineCacheGeneration = 0L
    private var cachedLoginJob: Job? = null
    private var loginJob: Job? = null
    private var cacheSyncJob: Job? = null
    private var successIconJob: Job? = null
    private var manualRetriesUsed = 0
    private var pendingCredentialAction: PendingCredentialAction? = null

    init {
        DownloadRepository.initialize(app)
        PortalWebSession.attachPreferences(preferences)

        viewModelScope.launch {
            authenticator.authState.collect { state ->
                when (state) {
                    PortalAuthState.Authenticated -> handleAuthenticationSuccess()
                    is PortalAuthState.ChallengeRequired -> {
                        if (_offlineSnapshot.value != null && _offlineLoginUi.value.phase == OfflineLoginPhase.SIGNING_IN) {
                            // A captcha cannot be solved invisibly. Bring the existing login UI forward.
                            _loginScreenRequested.value = true
                        }
                    }
                    else -> Unit
                }
            }
        }

        if (_offlineSnapshot.value != null) {
            startCachedReauthentication()
        }
    }

    private fun loadCurrentAccountCache(): OfflineHomeSnapshot? =
        runCatching { cacheRepository.loadForAccount(preferences.savedUserId) }.getOrNull()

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
        _loginScreenRequested.value = false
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
        cachedLoginJob = null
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

    private fun showSuccessIndicator() {
        successIconJob?.cancel()
        _offlineLoginUi.value = OfflineLoginUiState(phase = OfflineLoginPhase.SUCCESS)
        successIconJob = viewModelScope.launch {
            delay(SUCCESS_ICON_DURATION_MILLIS)
            if (_offlineLoginUi.value.phase == OfflineLoginPhase.SUCCESS) {
                _offlineLoginUi.value = OfflineLoginUiState()
            }
        }
    }

    private fun refreshProfileAndOfflineCache() {
        val signedInUser = authenticator.signedInUser.trim()
        if (signedInUser.isEmpty()) return

        cacheSyncJob?.cancel()
        val generationAtStart = offlineCacheGeneration
        cacheSyncJob = viewModelScope.launch {
            val updatedSnapshot = try {
                withContext(Dispatchers.IO) { StudentHomeSnapshotService.load(signedInUser) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }

            if (updatedSnapshot != null) {
                val saved = try {
                    withContext(Dispatchers.IO) {
                        synchronized(cacheLifecycleLock) {
                            if (generationAtStart != offlineCacheGeneration || userSignedOutManually ||
                                authenticator.signedInUser.trim() != signedInUser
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
                val accountStillCurrent = authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
                if (generationAtStart == offlineCacheGeneration && !userSignedOutManually && accountStillCurrent) {
                    _profile.value = cachedProfile(updatedSnapshot)
                    if (saved) {
                        _offlineSnapshot.value = updatedSnapshot
                        showSuccessIndicator()
                    }
                }
            } else if (generationAtStart == offlineCacheGeneration && !userSignedOutManually) {
                val liveProfile = try {
                    withContext(Dispatchers.IO) {
                        com.alphax.aiubportal.core.profile.StudentProfileService.loadCurrentProfile()
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    null
                }
                if (generationAtStart == offlineCacheGeneration && !userSignedOutManually &&
                    authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
                ) {
                    _profile.value = liveProfile
                }
            }
        }
    }

    private fun startCachedReauthentication() {
        if (_offlineSnapshot.value == null) return
        manualRetriesUsed = 0

        if (!preferences.autoSignIn || !preferences.hasSavedLogin || preferences.savedUserId.isBlank()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                message = "Offline home is available. Sign in to connect to the portal."
            )
            return
        }

        if (!hasInternetConnection()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.RETRY_AVAILABLE,
                message = "No internet connection. Your saved home data is still available."
            )
            return
        }
        launchCachedLoginAttempt()
    }

    private fun launchCachedLoginAttempt() {
        if (cachedLoginJob?.isActive == true || authenticator.authState.value is PortalAuthState.Authenticated) return
        if (!preferences.hasSavedLogin || preferences.savedUserId.isBlank()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                manualRetriesUsed = manualRetriesUsed,
                message = "Sign in to connect to the portal."
            )
            return
        }
        if (!hasInternetConnection()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.RETRY_AVAILABLE,
                manualRetriesUsed = manualRetriesUsed,
                message = "No internet connection. Tap retry when you are online."
            )
            return
        }

        val studentId = preferences.savedUserId
        val password = preferences.savedPassword
        _loginScreenRequested.value = false
        _offlineLoginUi.value = OfflineLoginUiState(
            phase = OfflineLoginPhase.SIGNING_IN,
            manualRetriesUsed = manualRetriesUsed,
            message = "Connecting to the portal…"
        )
        cachedLoginJob = viewModelScope.launch {
            try {
                authenticator.signIn(studentId, password)
                when (val result = authenticator.authState.value) {
                    PortalAuthState.Authenticated -> Unit // handled by the auth-state collector
                    is PortalAuthState.ChallengeRequired -> _loginScreenRequested.value = true
                    is PortalAuthState.Failed -> recordCachedLoginFailure(result.reason)
                    else -> recordCachedLoginFailure("Could not sign in. Tap to retry.")
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                recordCachedLoginFailure(error.message ?: "Could not sign in. Tap to retry.")
            }
        }
    }

    private fun recordCachedLoginFailure(reason: String) {
        if (_offlineSnapshot.value == null || _loginScreenRequested.value) return
        val nextPhase = OfflineLoginRetryPolicy.phaseAfterFailure(manualRetriesUsed)
        _offlineLoginUi.value = OfflineLoginUiState(
            phase = nextPhase,
            manualRetriesUsed = manualRetriesUsed,
            message = reason.ifBlank { "Portal login failed. Tap to retry." }
        )
    }

    fun retryCachedLogin() {
        if (_offlineLoginUi.value.phase != OfflineLoginPhase.RETRY_AVAILABLE) return
        if (!preferences.hasSavedLogin || preferences.savedUserId.isBlank()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                manualRetriesUsed = manualRetriesUsed,
                message = "Sign in to continue."
            )
            return
        }
        if (!OfflineLoginRetryPolicy.canRetry(manualRetriesUsed)) {
            _offlineLoginUi.value = _offlineLoginUi.value.copy(phase = OfflineLoginPhase.LOGIN_AVAILABLE)
            return
        }
        if (!hasInternetConnection()) {
            _offlineLoginUi.value = _offlineLoginUi.value.copy(
                message = "No internet connection. Your saved home data is still available."
            )
            return
        }
        manualRetriesUsed += 1
        launchCachedLoginAttempt()
    }

    private fun hasInternetConnection(): Boolean = runCatching {
        val manager = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return@runCatching false
        val network = manager.activeNetwork ?: return@runCatching false
        val capabilities = manager.getNetworkCapabilities(network) ?: return@runCatching false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }.getOrDefault(false)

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
        _loginScreenRequested.value = true
        pendingCredentialAction = if (rememberOnDevice) {
            PendingCredentialAction.Save(normalizedId, password)
        } else {
            PendingCredentialAction.Clear
        }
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

    fun attemptAutoSignIn() {
        if (userSignedOutManually ||
            _offlineSnapshot.value != null ||
            _loginScreenRequested.value ||
            cachedLoginJob?.isActive == true ||
            loginJob?.isActive == true ||
            authenticator.authState.value !is PortalAuthState.Idle ||
            !preferences.hasSavedLogin ||
            !preferences.autoSignIn ||
            preferences.savedUserId.isBlank()
        ) return

        val studentId = preferences.savedUserId
        val password = preferences.savedPassword
        loginJob = viewModelScope.launch {
            authenticator.signIn(studentId, password)
        }
    }

    fun openLoginScreen() {
        if (cachedLoginJob?.isActive == true) return
        _loginScreenRequested.value = true
    }

    fun returnToOfflineHome() {
        if (_offlineSnapshot.value == null) return
        cachedLoginJob?.cancel()
        loginJob?.cancel()
        pendingCredentialAction = null
        authenticator.clearSession()
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
        _loginScreenRequested.value = false
        _offlineLoginUi.value = OfflineLoginUiState(
            phase = OfflineLoginPhase.LOGIN_AVAILABLE,
            manualRetriesUsed = manualRetriesUsed,
            message = "Offline home is available. Sign in when you have a connection."
        )
    }

    fun signOut() {
        userSignedOutManually = true
        cachedLoginJob?.cancel()
        loginJob?.cancel()
        cacheSyncJob?.cancel()
        successIconJob?.cancel()
        pendingCredentialAction = null
        preferences.wipeSavedCredentials()
        clearOfflineSnapshot()
        _offlineLoginUi.value = OfflineLoginUiState()
        _loginScreenRequested.value = false
        resetPortalSession()
    }

    fun handleSessionExpired() {
        cachedLoginJob?.cancel()
        resetPortalSession()
        showMessage("Portal session expired. Trying to reconnect…")
        if (_offlineSnapshot.value != null) {
            startCachedReauthentication()
        }
    }

    private fun resetPortalSession() {
        authenticator.clearSession()
        _profile.value = null
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
    }

    override fun onCleared() {
        cachedLoginJob?.cancel()
        loginJob?.cancel()
        cacheSyncJob?.cancel()
        successIconJob?.cancel()
        super.onCleared()
    }

    private sealed interface PendingCredentialAction {
        data class Save(val studentId: String, val password: String) : PendingCredentialAction
        data object Clear : PendingCredentialAction
    }

    private companion object {
        const val SUCCESS_ICON_DURATION_MILLIS = 2_200L
    }
}
