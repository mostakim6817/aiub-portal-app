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
    private val _offlineSnapshot = MutableStateFlow(loadCurrentAccountCache())
    val offlineSnapshot: StateFlow<OfflineHomeSnapshot?> = _offlineSnapshot

    private val _silentAutoSignIn = MutableStateFlow(false)
    val silentAutoSignIn: StateFlow<Boolean> = _silentAutoSignIn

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
    private var pendingCredentialAction: PendingCredentialAction? = null

    init {
        DownloadRepository.initialize(app)
        PortalWebSession.attachPreferences(preferences)

        viewModelScope.launch {
            authenticator.authState.collect { state ->
                when (state) {
                    PortalAuthState.Authenticated -> handleAuthenticationSuccess()
                    is PortalAuthState.ChallengeRequired -> {
                        // A captcha needs the existing login UI; all other automatic auth stays quiet.
                        _silentAutoSignIn.value = false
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
        _silentAutoSignIn.value = false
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

    private fun startCachedReauthentication() {
        if (_offlineSnapshot.value == null ||
            !preferences.autoSignIn ||
            !preferences.hasSavedLogin ||
            preferences.savedUserId.isBlank()
        ) return
        launchCachedLoginAttempt()
    }

    private fun launchCachedLoginAttempt() {
        if (cachedLoginJob?.isActive == true ||
            authenticator.authState.value is PortalAuthState.Authenticated ||
            !preferences.hasSavedLogin ||
            preferences.savedUserId.isBlank() ||
            !hasInternetConnection()
        ) return

        val studentId = preferences.savedUserId
        val password = preferences.savedPassword
        _silentAutoSignIn.value = true
        cachedLoginJob = viewModelScope.launch {
            try {
                authenticator.signIn(studentId, password)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                // Automatic reconnect failures are intentionally silent; the existing login form remains usable.
            }
        }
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
        _silentAutoSignIn.value = false
        pendingCredentialAction = if (rememberOnDevice) {
            PendingCredentialAction.Save(normalizedId, password)
        } else {
            PendingCredentialAction.Clear
        }
        cachedLoginJob?.cancel()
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
            cachedLoginJob?.isActive == true ||
            loginJob?.isActive == true ||
            authenticator.authState.value !is PortalAuthState.Idle ||
            !preferences.hasSavedLogin ||
            !preferences.autoSignIn ||
            preferences.savedUserId.isBlank()
        ) return

        val studentId = preferences.savedUserId
        val password = preferences.savedPassword
        _silentAutoSignIn.value = true
        loginJob = viewModelScope.launch {
            authenticator.signIn(studentId, password)
        }
    }

    fun signOut() {
        userSignedOutManually = true
        cachedLoginJob?.cancel()
        loginJob?.cancel()
        cacheSyncJob?.cancel()
        _silentAutoSignIn.value = false
        pendingCredentialAction = null
        preferences.wipeSavedCredentials()
        clearOfflineSnapshot()
        resetPortalSession()
    }

    fun handleSessionExpired() {
        cachedLoginJob?.cancel()
        loginJob?.cancel()
        resetPortalSession()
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
        super.onCleared()
    }

    private sealed interface PendingCredentialAction {
        data class Save(val studentId: String, val password: String) : PendingCredentialAction
        data object Clear : PendingCredentialAction
    }

}
