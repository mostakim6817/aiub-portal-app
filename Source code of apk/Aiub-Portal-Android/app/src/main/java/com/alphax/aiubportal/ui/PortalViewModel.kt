package com.alphax.aiubportal.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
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
import com.alphax.aiubportal.core.offline.CachedHomePageArchive
import com.alphax.aiubportal.core.offline.OfflineHomeAccountPolicy
import com.alphax.aiubportal.core.offline.OfflineHomeCacheRepository
import com.alphax.aiubportal.core.offline.OfflineHomeCacheStore
import com.alphax.aiubportal.core.offline.OfflineHomeStartupPolicy
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.core.offline.OfflineLoginPhase
import com.alphax.aiubportal.core.offline.OfflineLoginRetryPolicy
import com.alphax.aiubportal.core.offline.OfflineLoginUiState
import com.alphax.aiubportal.core.offline.HomeRegistrationRefresh
import com.alphax.aiubportal.core.offline.StudentHomeRegistrationService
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

class PortalViewModel(app: Application) : AndroidViewModel(app) {

    val preferences = AppPreferences(app)
    val authenticator = PortalAuthenticator(app, preferences)

    private val cacheStore = OfflineHomeCacheStore(app)
    private val cacheRepository = OfflineHomeCacheRepository(cacheStore)
    private val _offlineSnapshot = MutableStateFlow<OfflineHomeSnapshot?>(null)
    val offlineSnapshot: StateFlow<OfflineHomeSnapshot?> = _offlineSnapshot

    private val _offlineLoginUi = MutableStateFlow(OfflineLoginUiState())
    val offlineLoginUi: StateFlow<OfflineLoginUiState> = _offlineLoginUi

    private val _loginScreenRequested = MutableStateFlow(false)
    val loginScreenRequested: StateFlow<Boolean> = _loginScreenRequested

    private val _cacheLoaded = MutableStateFlow(false)
    private val _cachedHomeVisible = MutableStateFlow(false)
    val cachedHomeVisible: StateFlow<Boolean> = _cachedHomeVisible

    private val _cachedHomeArchivePath = MutableStateFlow<String?>(null)
    val cachedHomeArchivePath: StateFlow<String?> = _cachedHomeArchivePath
    private var cachedHomeArchiveStudentId: String? = null
    private var cachedHomeArchiveSavedAtMillis = 0L
    private var cachedHomeArchiveAvailableAtStartup = false
    private var pendingCachedHomeRegistrationRefresh: HomeRegistrationRefresh? = null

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
    private var cachedLoginAttempted = false
    private var retriesUsed = 0
    private var successIconJob: Job? = null
    private val cacheLifecycleLock = Any()
    @Volatile
    private var offlineCacheGeneration = 0L
    private var autoLoginJob: Job? = null
    private var loginJob: Job? = null
    private var cacheLoadJob: Job? = null
    private var cacheSyncJob: Job? = null
    private var homeRegistrationRefreshJob: Job? = null
    private var pageArchiveSaveJob: Job? = null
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
                        _loginScreenRequested.value = true
                        _offlineLoginUi.value = OfflineLoginUiState(
                            phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                            retriesUsed = retriesUsed,
                            message = "Please solve the captcha to finish connecting."
                        )
                        if (_cacheLoaded.value) resolveStartupState()
                    }
                    is PortalAuthState.Failed -> {
                        if (autoLoginJob?.isActive != true) _silentAutoSignIn.value = false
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

            if (connectionRestored) retryAfterConnectivityRestored()
            if (_cacheLoaded.value) resolveStartupState()
        }
    }

    private fun retryAfterConnectivityRestored() {
        if (userSignedOutManually || manualLoginRequested || _loginScreenRequested.value ||
            !canAutoSignIn() || authenticator.authState.value is PortalAuthState.Authenticated ||
            autoLoginJob?.isActive == true
        ) return

        if (cachedLoginAttempted && !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
            completeCachedLoginFailure("Automatic login retries are finished. Sign in again.")
            return
        }
        startAutomaticSignIn(isRetry = cachedLoginAttempted)
    }

    private fun loadCachedHomeAsync() {
        val generationAtStart = offlineCacheGeneration
        cacheLoadJob = viewModelScope.launch {
            val result = try {
                withContext(Dispatchers.IO) {
                    val currentAccountId = if (authenticator.authState.value is PortalAuthState.Authenticated) {
                        authenticator.signedInUser.trim()
                    } else {
                        preferences.savedUserId.trim()
                    }
                    val (snapshot, archive) = synchronized(cacheLifecycleLock) {
                        val loaded = cacheRepository.loadForAccount(currentAccountId)
                        val archiveAccountId = loaded?.studentId ?: currentAccountId
                        val cachedArchive = if (archiveAccountId.isBlank()) {
                            cacheStore.loadPageArchive()
                        } else {
                            cacheStore.loadPageArchiveForAccount(archiveAccountId)
                        }
                        val matchingArchive = cachedArchive?.takeIf { archive ->
                            loaded == null || OfflineHomeAccountPolicy.belongsToAccount(
                                archive.studentId,
                                loaded.studentId
                            )
                        }
                        loaded to matchingArchive
                    }
                    LoadedHomeCache(
                        snapshot = snapshot,
                        profile = cachedProfile(snapshot),
                        archiveFile = archive?.let(::materializeCachedArchive),
                        archiveStudentId = archive?.studentId,
                        archiveSavedAtMillis = archive?.savedAtMillis ?: 0L
                    )
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                LoadedHomeCache(null, null, null, null, 0L)
            }

            var unclaimedArchiveFile = result.archiveFile
            val currentAuthenticatedId = if (authenticator.authState.value is PortalAuthState.Authenticated) {
                authenticator.signedInUser.trim()
            } else {
                ""
            }
            val resultAccountMismatch = currentAuthenticatedId.isNotBlank() && (
                result.snapshot?.let { snapshot ->
                    OfflineHomeAccountPolicy.mustClearForAccountMismatch(snapshot.studentId, currentAuthenticatedId)
                } == true || result.archiveStudentId?.let { archiveId ->
                    OfflineHomeAccountPolicy.mustClearForAccountMismatch(archiveId, currentAuthenticatedId)
                } == true
            )
            if (generationAtStart == offlineCacheGeneration && !userSignedOutManually && resultAccountMismatch) {
                unclaimedArchiveFile?.delete()
                unclaimedArchiveFile = null
                clearOfflineSnapshot()
            } else if (generationAtStart == offlineCacheGeneration && !userSignedOutManually) {
                result.snapshot?.let { snapshot ->
                    val currentSnapshot = _offlineSnapshot.value
                    val loadedSnapshotIsNewer = currentSnapshot == null ||
                        snapshot.lastSyncedAtMillis >= currentSnapshot.lastSyncedAtMillis
                    if (loadedSnapshotIsNewer) {
                        _offlineSnapshot.value = snapshot
                        result.profile?.let { _profile.value = it }
                    }
                }
                result.archiveFile?.let { archiveFile ->
                    if (result.archiveSavedAtMillis >= cachedHomeArchiveSavedAtMillis) {
                        val previousPath = _cachedHomeArchivePath.value
                        _cachedHomeArchivePath.value = archiveFile.absolutePath
                        cachedHomeArchiveStudentId = result.archiveStudentId
                        cachedHomeArchiveSavedAtMillis = result.archiveSavedAtMillis
                        if (previousPath != null && previousPath != archiveFile.absolutePath) File(previousPath).delete()
                        unclaimedArchiveFile = null
                    }
                }
            }
            unclaimedArchiveFile?.delete()
            if (!_cacheLoaded.value) {
                cachedHomeArchiveAvailableAtStartup = _cachedHomeArchivePath.value != null
            }
            _cacheLoaded.value = true
            if (cachedHomeArchiveAvailableAtStartup &&
                authenticator.authState.value is PortalAuthState.Authenticated
            ) {
                val registrationRefresh = pendingCachedHomeRegistrationRefresh
                if (_offlineSnapshot.value != null || registrationRefresh != null) {
                    PortalWebSession.applyCachedHomeRefresh(_offlineSnapshot.value, registrationRefresh)
                    pendingCachedHomeRegistrationRefresh = null
                }
            }
            resolveStartupState()
        }
    }

    private fun materializeCachedArchive(archive: CachedHomePageArchive): File? = runCatching {
        val directory = getApplication<Application>().cacheDir
        directory.listFiles()
            ?.filter { it.name.startsWith(OFFLINE_ARCHIVE_TEMP_PREFIX) }
            ?.forEach { it.delete() }
        File.createTempFile(OFFLINE_ARCHIVE_TEMP_PREFIX, ".mht", directory).apply {
            writeBytes(archive.archiveBytes)
            setReadable(true, true)
        }
    }.getOrNull()

    private fun resolveStartupState() {
        if (!_cacheLoaded.value) return

        val authState = authenticator.authState.value
        val internetAvailable = hasInternetConnection()
        val shouldShowCachedHome = OfflineHomeStartupPolicy.shouldShowCachedHome(
            hasCachedHome = cachedHomeArchiveAvailableAtStartup && _cachedHomeArchivePath.value != null,
            userSignedOutManually = userSignedOutManually,
            manualLoginInProgress = manualLoginRequested
        )
        when {
            userSignedOutManually || _loginScreenRequested.value || manualLoginRequested -> showLoginScreen()
            authState is PortalAuthState.Authenticated -> showLiveHome()
            shouldShowCachedHome -> showCachedHome()
            authState is PortalAuthState.ChallengeRequired -> showLoginScreen()
            authState is PortalAuthState.Busy -> {
                _cachedHomeVisible.value = false
                _startupReady.value = manualLoginRequested
            }
            authState is PortalAuthState.Failed -> showLoginScreen()
            canAutoSignIn() && internetAvailable -> {
                if (autoLoginJob?.isActive != true) startAutomaticSignIn(isRetry = cachedLoginAttempted)
            }
            canAutoSignIn() -> {
                if ((_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null) &&
                    _offlineLoginUi.value.phase == OfflineLoginPhase.IDLE
                ) {
                    _offlineLoginUi.value = OfflineLoginUiState(
                        phase = OfflineLoginPhase.RETRY_AVAILABLE,
                        retriesUsed = retriesUsed,
                        message = "No internet connection. Your saved Home data is still available."
                    )
                }
                showLoginScreen()
            }
            else -> showLoginScreen()
        }
    }

    private fun showCachedHome() {
        if (_cachedHomeArchivePath.value == null) {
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
        if ((_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null) &&
            _offlineLoginUi.value.phase == OfflineLoginPhase.IDLE
        ) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                message = "Offline Home is available. Sign in when you have a connection."
            )
        }
    }

    private fun canAutoSignIn(): Boolean =
        !userSignedOutManually && !manualLoginRequested && !_loginScreenRequested.value &&
            preferences.autoSignIn && preferences.hasSavedLogin &&
            preferences.savedUserId.isNotBlank() && preferences.savedPassword.isNotBlank()

    private fun hasInternetConnection(): Boolean = runCatching {
        val manager = connectivityManager ?: return@runCatching false
        val network = manager.activeNetwork ?: return@runCatching false
        val capabilities = manager.getNetworkCapabilities(network) ?: return@runCatching false
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }.getOrDefault(false)

    private fun clearOfflineSnapshot() {
        pageArchiveSaveJob?.cancel()
        homeRegistrationRefreshJob?.cancel()
        synchronized(cacheLifecycleLock) {
            offlineCacheGeneration += 1L
            cacheRepository.clear()
            _cachedHomeArchivePath.value?.let { File(it).delete() }
            _cachedHomeArchivePath.value = null
            cachedHomeArchiveStudentId = null
            cachedHomeArchiveAvailableAtStartup = false
            _cachedHomeVisible.value = false
            cachedHomeArchiveSavedAtMillis = 0L
            _offlineSnapshot.value = null
            _profile.value = null
            pendingCachedHomeRegistrationRefresh = null
        }
    }

    private fun handleAuthenticationSuccess() {
        if (userSignedOutManually) {
            authenticator.clearSession()
            return
        }

        userSignedOutManually = false
        manualLoginRequested = false
        _loginScreenRequested.value = false
        _silentAutoSignIn.value = false
        _startupReady.value = true
        retriesUsed = 0
        cachedLoginAttempted = false
        successIconJob?.cancel()
        _offlineLoginUi.value = OfflineLoginUiState(phase = OfflineLoginPhase.SUCCESS)
        successIconJob = viewModelScope.launch {
            delay(SUCCESS_ICON_DURATION_MILLIS)
            if (_offlineLoginUi.value.phase == OfflineLoginPhase.SUCCESS) {
                _offlineLoginUi.value = OfflineLoginUiState()
            }
        }
        val authenticatedId = authenticator.signedInUser.trim()
        val previousSnapshot = _offlineSnapshot.value
        val archiveAccountMismatch = cachedHomeArchiveStudentId?.let { cachedId ->
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(cachedId, authenticatedId)
        } == true
        val snapshotAccountMismatch = previousSnapshot?.let { snapshot ->
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(snapshot.studentId, authenticatedId)
        } == true
        if (snapshotAccountMismatch || archiveAccountMismatch) {
            cacheSyncJob?.cancel()
            clearOfflineSnapshot()
        }
        // Authentication success exits the cached/offline shell so the live portal, notices,
        // and other signed-in tools become available immediately.
        _cachedHomeVisible.value = false
        pendingCredentialAction?.let(::applyCredentialAction)
        pendingCredentialAction = null
        autoLoginJob = null
        loginJob = null
        PortalWebSession.prefetchNoticesIfEmpty()
        refreshProfileAndOfflineCache()
        refreshRegisteredCoursesInBackground()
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
                        val liveProfile = profileRequest.await()
                        val fetchedSnapshot = homeRequest.await()
                        val cachedSnapshot = fetchedSnapshot?.copy(
                            studentName = liveProfile?.fullName?.takeIf { it.isNotBlank() }
                                ?: fetchedSnapshot.studentName,
                            avatarJpegBase64 = encodeCachedAvatar(liveProfile?.avatar)
                                ?: fetchedSnapshot.avatarJpegBase64
                        )
                        liveProfile to cachedSnapshot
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
                    if (cachedHomeArchiveAvailableAtStartup && _cachedHomeArchivePath.value != null &&
                        !manualLoginRequested
                    ) {
                        PortalWebSession.applyCachedHomeRefresh(updatedSnapshot, registration = null)
                    }
                }
            }
        }
    }

    private fun refreshRegisteredCoursesInBackground() {
        val signedInUser = authenticator.signedInUser.trim()
        if (signedInUser.isEmpty()) return

        homeRegistrationRefreshJob?.cancel()
        val generationAtStart = offlineCacheGeneration
        homeRegistrationRefreshJob = viewModelScope.launch {
            val registration = try {
                withContext(Dispatchers.IO) {
                    StudentHomeRegistrationService.load()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                null
            }

            if (registration == null || generationAtStart != offlineCacheGeneration || userSignedOutManually ||
                !authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
            ) return@launch

            if (!_cacheLoaded.value) {
                pendingCachedHomeRegistrationRefresh = registration
                return@launch
            }
            if (cachedHomeArchiveAvailableAtStartup && _cachedHomeArchivePath.value != null &&
                !manualLoginRequested
            ) {
                PortalWebSession.applyCachedHomeRefresh(_offlineSnapshot.value, registration)
            }
        }
    }

    /** Called after the live Home WebView has finished saving its self-contained MHTML page. */
    fun cacheHomeArchive(archiveFile: File) {
        val signedInUser = authenticator.signedInUser.trim()
        if (signedInUser.isEmpty() || authenticator.authState.value !is PortalAuthState.Authenticated) {
            archiveFile.delete()
            return
        }

        pageArchiveSaveJob?.cancel()
        val generationAtStart = offlineCacheGeneration
        val savedAtMillis = System.currentTimeMillis()
        pageArchiveSaveJob = viewModelScope.launch {
            val saved = try {
                withContext(Dispatchers.IO) {
                    val archiveSize = archiveFile.length()
                    if (archiveSize !in 1L..MAX_HOME_ARCHIVE_BYTES.toLong()) {
                        false
                    } else {
                        synchronized(cacheLifecycleLock) {
                            if (generationAtStart != offlineCacheGeneration || userSignedOutManually ||
                                !authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true) ||
                                authenticator.authState.value !is PortalAuthState.Authenticated
                            ) {
                                false
                            } else {
                                cacheStore.savePageArchive(signedInUser, archiveFile, savedAtMillis)
                                true
                            }
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                archiveFile.delete()
                throw cancelled
            } catch (_: Throwable) {
                false
            }

            if (saved && generationAtStart == offlineCacheGeneration && !userSignedOutManually &&
                authenticator.signedInUser.trim().equals(signedInUser, ignoreCase = true)
            ) {
                val previousPath = _cachedHomeArchivePath.value
                _cachedHomeArchivePath.value = archiveFile.absolutePath
                cachedHomeArchiveStudentId = signedInUser
                cachedHomeArchiveSavedAtMillis = savedAtMillis
                if (previousPath != null && previousPath != archiveFile.absolutePath) File(previousPath).delete()
                if (_cacheLoaded.value) resolveStartupState()
            } else {
                archiveFile.delete()
            }
        }
    }

    private fun encodeCachedAvatar(bitmap: Bitmap?): String? {
        bitmap ?: return null
        return runCatching {
            val longestSide = maxOf(bitmap.width, bitmap.height).coerceAtLeast(1)
            val scale = minOf(1f, MAX_CACHED_AVATAR_SIDE.toFloat() / longestSide)
            val image = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
            } else {
                bitmap
            }
            val output = ByteArrayOutputStream()
            try {
                check(image.compress(Bitmap.CompressFormat.JPEG, 82, output))
                val encoded = output.toByteArray()
                if (encoded.isEmpty() || encoded.size > MAX_CACHED_AVATAR_BYTES) null
                else Base64.encodeToString(encoded, Base64.NO_WRAP)
            } finally {
                if (image !== bitmap) image.recycle()
            }
        }.getOrNull()
    }

    private fun startAutomaticSignIn(isRetry: Boolean = false) {
        val hasCredentials = preferences.hasSavedLogin &&
            preferences.savedUserId.isNotBlank() && preferences.savedPassword.isNotBlank()
        if (userSignedOutManually || manualLoginRequested || _loginScreenRequested.value ||
            !preferences.autoSignIn || !hasCredentials ||
            authenticator.authState.value is PortalAuthState.Authenticated
        ) {
            _silentAutoSignIn.value = false
            if ((_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null) &&
                _offlineLoginUi.value.phase == OfflineLoginPhase.IDLE
            ) {
                _offlineLoginUi.value = OfflineLoginUiState(
                    phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                    retriesUsed = retriesUsed,
                    message = "Offline Home is available. Sign in when you have a connection."
                )
            }
            if (_cacheLoaded.value) resolveStartupState()
            return
        }
        if (autoLoginJob?.isActive == true) return

        if (!hasInternetConnection()) {
            _silentAutoSignIn.value = false
            if (_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null) {
                _offlineLoginUi.value = OfflineLoginUiState(
                    phase = OfflineLoginPhase.RETRY_AVAILABLE,
                    retriesUsed = retriesUsed,
                    message = "No internet connection. Your saved Home data is still available."
                )
            }
            if (_cacheLoaded.value) resolveStartupState()
            return
        }

        val retryAtStart = isRetry && cachedLoginAttempted
        if (retryAtStart && !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
            completeCachedLoginFailure("Automatic login retries are finished. Sign in again.")
            return
        }
        if (!cachedLoginAttempted && !isRetry) retriesUsed = 0

        val studentId = preferences.savedUserId.trim()
        val password = preferences.savedPassword
        val attemptGeneration = ++autoSignInGeneration
        _silentAutoSignIn.value = true
        if (_cachedHomeArchivePath.value != null) {
            _cachedHomeVisible.value = true
            _startupReady.value = true
        } else {
            _cachedHomeVisible.value = false
            _startupReady.value = _cacheLoaded.value
        }
        autoLoginJob = viewModelScope.launch {
            var countRetryAtStart = retryAtStart
            try {
                while (true) {
                    if (attemptGeneration != autoSignInGeneration || userSignedOutManually ||
                        manualLoginRequested || _loginScreenRequested.value
                    ) return@launch
                    if (authenticator.authState.value is PortalAuthState.Authenticated) return@launch
                    if (!hasInternetConnection()) {
                        _offlineLoginUi.value = OfflineLoginUiState(
                            phase = OfflineLoginPhase.RETRY_AVAILABLE,
                            retriesUsed = retriesUsed,
                            message = "Connection lost. Your cached Home stays available; login will resume when online."
                        )
                        return@launch
                    }

                    if (countRetryAtStart) {
                        retriesUsed += 1
                        countRetryAtStart = false
                    }
                    cachedLoginAttempted = true
                    val attemptNumber = retriesUsed + 1
                    _offlineLoginUi.value = OfflineLoginUiState(
                        phase = OfflineLoginPhase.SIGNING_IN,
                        retriesUsed = retriesUsed,
                        message = if (attemptNumber == 1) {
                            "Connecting to the portal…"
                        } else {
                            "Retrying saved login (attempt $attemptNumber/${OfflineLoginRetryPolicy.MAX_AUTOMATIC_ATTEMPTS})…"
                        }
                    )

                    var failureReason: String? = null
                    try {
                        authenticator.signIn(
                            studentId = studentId,
                            password = password,
                            maxCaptchaAttempts = MAX_AUTO_CAPTCHA_ATTEMPTS,
                            requestTimeoutMillis = AUTO_AUTH_REQUEST_TIMEOUT_MILLIS
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Throwable) {
                        failureReason = error.message
                    }

                    when (val result = authenticator.authState.value) {
                        PortalAuthState.Authenticated -> return@launch
                        is PortalAuthState.ChallengeRequired -> {
                            _loginScreenRequested.value = true
                            _offlineLoginUi.value = OfflineLoginUiState(
                                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                                retriesUsed = retriesUsed,
                                message = "Please solve the captcha to finish connecting."
                            )
                            return@launch
                        }
                        is PortalAuthState.Failed -> failureReason = result.reason
                        else -> failureReason = failureReason ?: "Could not sign in to the portal."
                    }

                    if (attemptGeneration != autoSignInGeneration || userSignedOutManually ||
                        manualLoginRequested || _loginScreenRequested.value
                    ) return@launch
                    if (!hasInternetConnection()) {
                        _offlineLoginUi.value = OfflineLoginUiState(
                            phase = OfflineLoginPhase.RETRY_AVAILABLE,
                            retriesUsed = retriesUsed,
                            message = "The connection dropped during sign-in. Login will resume when internet returns."
                        )
                        return@launch
                    }
                    if (!OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
                        completeCachedLoginFailure(failureReason.orEmpty())
                        return@launch
                    }

                    val nextRetryNumber = retriesUsed + 1
                    val waitMillis = OfflineLoginRetryPolicy.delayBeforeRetryMillis(nextRetryNumber)
                    _offlineLoginUi.value = OfflineLoginUiState(
                        phase = OfflineLoginPhase.SIGNING_IN,
                        retriesUsed = retriesUsed,
                        message = "Login did not complete. Retrying automatically " +
                            "(${nextRetryNumber + 1}/${OfflineLoginRetryPolicy.MAX_AUTOMATIC_ATTEMPTS}) in ${waitMillis / 1_000} sec…"
                    )
                    delay(waitMillis)
                    if (!hasInternetConnection()) {
                        _offlineLoginUi.value = OfflineLoginUiState(
                            phase = OfflineLoginPhase.RETRY_AVAILABLE,
                            retriesUsed = retriesUsed,
                            message = "Connection lost before retry. Login will resume automatically when online."
                        )
                        return@launch
                    }
                    retriesUsed = nextRetryNumber
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (attemptGeneration == autoSignInGeneration) {
                    completeCachedLoginFailure(error.message.orEmpty())
                }
            } finally {
                if (attemptGeneration == autoSignInGeneration &&
                    authenticator.authState.value !is PortalAuthState.ChallengeRequired
                ) {
                    autoLoginJob = null
                    _silentAutoSignIn.value = false
                    val canResumeNow = _offlineLoginUi.value.phase == OfflineLoginPhase.RETRY_AVAILABLE &&
                        hasInternetConnection() && canAutoSignIn()
                    if (canResumeNow) {
                        startAutomaticSignIn(isRetry = cachedLoginAttempted)
                    } else if (_cacheLoaded.value) {
                        resolveStartupState()
                    }
                }
            }
        }
    }

    private fun completeCachedLoginFailure(reason: String) {
        _offlineLoginUi.value = OfflineLoginUiState(
            phase = OfflineLoginPhase.LOGIN_AVAILABLE,
            retriesUsed = retriesUsed,
            message = (reason.ifBlank { "Portal login failed." }) +
                " Automatic sign-in is finished; please log in again."
        )
        _loginScreenRequested.value = true
        _cachedHomeVisible.value = false
        _startupReady.value = true
    }

    fun retryCachedLogin() {
        if (autoLoginJob?.isActive == true ||
            _offlineLoginUi.value.phase != OfflineLoginPhase.RETRY_AVAILABLE
        ) return
        if (!preferences.hasSavedLogin || preferences.savedUserId.isBlank() || preferences.savedPassword.isBlank()) {
            _offlineLoginUi.value = OfflineLoginUiState(
                phase = OfflineLoginPhase.LOGIN_AVAILABLE,
                retriesUsed = retriesUsed,
                message = "Sign in to continue."
            )
            _loginScreenRequested.value = true
            return
        }
        if (cachedLoginAttempted && !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
            completeCachedLoginFailure("Automatic login retries are finished. Sign in again.")
            return
        }
        if (!hasInternetConnection()) {
            _offlineLoginUi.value = _offlineLoginUi.value.copy(
                message = "No internet connection. Your saved Home data is still available."
            )
            return
        }
        startAutomaticSignIn(isRetry = cachedLoginAttempted)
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
        val snapshotAccountMismatch = existingSnapshot?.let { snapshot ->
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(snapshot.studentId, normalizedId)
        } == true
        val archiveAccountMismatch = cachedHomeArchiveStudentId?.let { cachedId ->
            OfflineHomeAccountPolicy.mustClearForAccountMismatch(cachedId, normalizedId)
        } == true
        if (snapshotAccountMismatch || archiveAccountMismatch) {
            cacheSyncJob?.cancel()
            clearOfflineSnapshot()
        }
        homeRegistrationRefreshJob?.cancel()
        cachedHomeArchiveAvailableAtStartup = false
        pendingCachedHomeRegistrationRefresh = null
        userSignedOutManually = false
        manualLoginRequested = true
        _loginScreenRequested.value = true
        autoSignInGeneration += 1L
        retriesUsed = 0
        cachedLoginAttempted = false
        successIconJob?.cancel()
        _offlineLoginUi.value = OfflineLoginUiState()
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

    fun openLoginScreen() {
        if (_loginScreenRequested.value) return
        _loginScreenRequested.value = true
        manualLoginRequested = true
        autoSignInGeneration += 1L
        autoLoginJob?.cancel()
        autoLoginJob = null
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        _offlineLoginUi.value = _offlineLoginUi.value.copy(
            phase = OfflineLoginPhase.LOGIN_AVAILABLE
        )
    }

    fun returnToOfflineHome() {
        if (_offlineSnapshot.value == null && _cachedHomeArchivePath.value == null) return
        autoSignInGeneration += 1L
        autoLoginJob?.cancel()
        autoLoginJob = null
        loginJob?.cancel()
        loginJob = null
        pendingCredentialAction = null
        manualLoginRequested = false
        _loginScreenRequested.value = false
        _silentAutoSignIn.value = false
        cachedHomeArchiveAvailableAtStartup = _cachedHomeArchivePath.value != null
        _cachedHomeVisible.value = cachedHomeArchiveAvailableAtStartup
        _startupReady.value = true
        authenticator.clearSession()
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
        _offlineLoginUi.value = OfflineLoginUiState(
            phase = OfflineLoginPhase.LOGIN_AVAILABLE,
            retriesUsed = retriesUsed,
            message = "Offline Home is available. Sign in when you have a connection."
        )
    }

    fun signOut() {
        userSignedOutManually = true
        _loginScreenRequested.value = true
        manualLoginRequested = false
        autoSignInGeneration += 1L
        cachedLoginAttempted = false
        retriesUsed = 0
        successIconJob?.cancel()
        autoLoginJob?.cancel()
        loginJob?.cancel()
        cacheSyncJob?.cancel()
        _offlineLoginUi.value = OfflineLoginUiState()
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
        cachedLoginAttempted = false
        retriesUsed = 0
        _loginScreenRequested.value = false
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
        successIconJob?.cancel()
        cacheLoadJob?.cancel()
        cacheSyncJob?.cancel()
        pageArchiveSaveJob?.cancel()
        _cachedHomeArchivePath.value?.let { File(it).delete() }
        _cachedHomeArchivePath.value = null
        cachedHomeArchiveStudentId = null
        if (connectivityCallbackRegistered) {
            runCatching { connectivityManager?.unregisterNetworkCallback(connectivityCallback) }
            connectivityCallbackRegistered = false
        }
        super.onCleared()
    }

    private data class LoadedHomeCache(
        val snapshot: OfflineHomeSnapshot?,
        val profile: StudentProfile?,
        val archiveFile: File?,
        val archiveStudentId: String?,
        val archiveSavedAtMillis: Long
    )

    private sealed interface PendingCredentialAction {
        data class Save(val studentId: String, val password: String) : PendingCredentialAction
        data object Clear : PendingCredentialAction
    }

    private companion object {
        const val SUCCESS_ICON_DURATION_MILLIS = 2_200L
        const val MAX_AUTO_CAPTCHA_ATTEMPTS = 3
        const val AUTO_AUTH_REQUEST_TIMEOUT_MILLIS = 10_000L
        const val MAX_HOME_ARCHIVE_BYTES = 24 * 1024 * 1024
        const val MAX_CACHED_AVATAR_SIDE = 256
        const val MAX_CACHED_AVATAR_BYTES = 384 * 1024
        const val OFFLINE_ARCHIVE_TEMP_PREFIX = "aiub_cached_home_"
    }
}
