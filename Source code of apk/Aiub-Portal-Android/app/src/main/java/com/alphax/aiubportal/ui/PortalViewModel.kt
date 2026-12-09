package com.alphax.aiubportal.ui

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Uri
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
import com.alphax.aiubportal.core.network.PortalSessionClient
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
    private var userSelectedLivePortal = false
    private var manualLoginRequested = false
    private var autoSignInGeneration = 0L
    private var cachedLoginAttempted = false
    private var retriesUsed = 0
    private val cacheLifecycleLock = Any()
    @Volatile
    private var offlineCacheGeneration = 0L
    private var autoLoginJob: Job? = null
    private var loginJob: Job? = null
    private var portalActionLoginJob: Job? = null
    private var pendingPortalActionUrl: String? = null
    private var cacheLoadJob: Job? = null
    private var cacheSyncJob: Job? = null
    private var homeRegistrationRefreshJob: Job? = null
    private var pageArchiveSaveJob: Job? = null
    private var pendingCredentialAction: PendingCredentialAction? = null
    private val connectivityManager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var connectivityCallbackRegistered = false
    private val connectivityStateLock = Any()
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
                        if (pendingPortalActionUrl != null) {
                            showLoginForPendingPortalAction()
                        } else if (_cacheLoaded.value) {
                            resolveStartupState()
                        }
                    }
                    is PortalAuthState.Failed -> {
                        if (pendingPortalActionUrl != null) {
                            showLoginForPendingPortalAction()
                        } else {
                            if (autoLoginJob?.isActive != true) _silentAutoSignIn.value = false
                            if (_cacheLoaded.value) resolveStartupState()
                        }
                    }
                    else -> Unit
                }
            }
        }

        registerConnectivityMonitor()
        if (hasInternetConnection()) PortalWebSession.refreshNoticesIfStale()
        else PortalWebSession.prefetchNoticesIfEmpty()
        loadCachedHomeAsync()
        startAutomaticSignIn()
    }

    private fun registerConnectivityMonitor() {
        synchronized(connectivityStateLock) {
            lastKnownInternetAvailable = hasInternetConnection()
        }
        val manager = connectivityManager ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(connectivityCallback)
            connectivityCallbackRegistered = true
        }
    }

    private fun updateLastKnownInternetAvailable(internetAvailable: Boolean): Boolean =
        synchronized(connectivityStateLock) {
            val connectionRestored = internetAvailable && !lastKnownInternetAvailable
            lastKnownInternetAvailable = internetAvailable
            connectionRestored
        }

    private fun dispatchConnectivityCheck() {
        viewModelScope.launch {
            val internetAvailable = hasInternetConnection()
            val connectionRestored = updateLastKnownInternetAvailable(internetAvailable)

            if (connectionRestored) {
                retryAfterConnectivityRestored()
                PortalWebSession.refreshNoticesIfStale(force = true)
            }
            if (_cacheLoaded.value) resolveStartupState()
        }
    }

    /** Re-checks auth and the public notice feed when the app returns to the foreground. */
    fun onAppForegrounded() {
        val internetAvailable = hasInternetConnection()
        val connectionRestored = updateLastKnownInternetAvailable(internetAvailable)

        if (internetAvailable) PortalWebSession.refreshNoticesIfStale(force = connectionRestored)
        else PortalWebSession.prefetchNoticesIfEmpty()

        if (connectionRestored) {
            retryAfterConnectivityRestored()
        } else if (shouldStartBackgroundSignIn(internetAvailable)) {
            // A previous bounded attempt may have failed while the connection remained up.
            cachedLoginAttempted = false
            retriesUsed = 0
            startAutomaticSignIn()
        }
        if (_cacheLoaded.value) resolveStartupState()
    }

    private fun shouldStartBackgroundSignIn(internetAvailable: Boolean = hasInternetConnection()): Boolean {
        val state = authenticator.authState.value
        return OfflineHomeStartupPolicy.shouldStartBackgroundSignIn(
            internetAvailable = internetAvailable,
            autoSignInAllowed = canAutoSignIn(),
            isAuthenticated = state is PortalAuthState.Authenticated,
            challengeRequired = state is PortalAuthState.ChallengeRequired,
            signInInProgress = autoLoginJob?.isActive == true ||
                portalActionLoginJob?.isActive == true || loginJob?.isActive == true
        )
    }

    private fun retryAfterConnectivityRestored() {
        if (!shouldStartBackgroundSignIn()) return

        if (cachedLoginAttempted && !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
            cachedLoginAttempted = false
            retriesUsed = 0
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
            val pendingRegistrationRefresh = pendingCachedHomeRegistrationRefresh
            pendingCachedHomeRegistrationRefresh = null
            resolveStartupState()
            applyCachedHomeRefreshToVisibleArchive(pendingRegistrationRefresh)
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
            hasCachedHome = _offlineSnapshot.value != null || _cachedHomeArchivePath.value != null,
            userSignedOutManually = userSignedOutManually,
            manualLoginInProgress = manualLoginRequested,
            userSelectedLivePortal = userSelectedLivePortal
        )
        // A silent auth challenge or failure must not evict the cached Home; only manual login does.
        when {
            userSignedOutManually || _loginScreenRequested.value || manualLoginRequested -> showLoginScreen()
            shouldShowCachedHome -> {
                showCachedHome()
                // Rendering the cache must not short-circuit silent sign-in after startup/reconnect.
                if (shouldStartBackgroundSignIn(internetAvailable)) {
                    startAutomaticSignIn(isRetry = cachedLoginAttempted)
                }
            }
            authState is PortalAuthState.ChallengeRequired -> showLoginScreen()
            authState is PortalAuthState.Authenticated -> showLiveHome()
            authState is PortalAuthState.Busy -> {
                _cachedHomeVisible.value = false
                _startupReady.value = manualLoginRequested
            }
            authState is PortalAuthState.Failed -> showLoginScreen()
            canAutoSignIn() && internetAvailable -> {
                if (autoLoginJob?.isActive != true) startAutomaticSignIn(isRetry = cachedLoginAttempted)
            }
            else -> showLoginScreen()
        }
    }

    private fun showCachedHome() {
        if (_offlineSnapshot.value == null && _cachedHomeArchivePath.value == null) {
            showLoginScreen()
            return
        }
        _cachedHomeVisible.value = true
        _startupReady.value = true
    }

    /** Applies synced values to the cached archive in place; it never navigates or reloads the page. */
    private fun applyCachedHomeRefreshToVisibleArchive(registration: HomeRegistrationRefresh? = null) {
        if (!cachedHomeArchiveAvailableAtStartup || _cachedHomeArchivePath.value == null ||
            !_cachedHomeVisible.value || manualLoginRequested || userSelectedLivePortal
        ) return
        PortalWebSession.applyCachedHomeRefresh(_offlineSnapshot.value, registration)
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

        val manualLoginAtSuccess = manualLoginRequested
        val portalActionUrl = pendingPortalActionUrl
        if (manualLoginAtSuccess || portalActionUrl != null) userSelectedLivePortal = true
        userSignedOutManually = false
        manualLoginRequested = false
        _loginScreenRequested.value = false
        _silentAutoSignIn.value = false
        _startupReady.value = _cacheLoaded.value || manualLoginAtSuccess || portalActionUrl != null
        retriesUsed = 0
        cachedLoginAttempted = false
        _offlineLoginUi.value = OfflineLoginUiState()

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

        _cachedHomeVisible.value = OfflineHomeStartupPolicy.shouldKeepCachedHomeAfterAuthentication(
            hasCachedHome = _offlineSnapshot.value != null || _cachedHomeArchivePath.value != null,
            cachedHomeWasVisible = _cachedHomeVisible.value,
            manualLoginInProgress = manualLoginAtSuccess,
            portalActionRequested = portalActionUrl != null,
            userSelectedLivePortal = userSelectedLivePortal
        )
        pendingCredentialAction?.let(::applyCredentialAction)
        pendingCredentialAction = null
        autoLoginJob = null
        loginJob = null
        portalActionLoginJob = null

        if (portalActionUrl != null) {
            pendingPortalActionUrl = null
            PortalWebSession.openPortalAction(portalActionUrl)
        }
        // Keep the public notice feed refreshing independently of the portal session.
        PortalWebSession.refreshNoticesIfStale()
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
                    applyCachedHomeRefreshToVisibleArchive(registration = null)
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
            applyCachedHomeRefreshToVisibleArchive(registration)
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
            _offlineLoginUi.value = OfflineLoginUiState()
            if (_cacheLoaded.value) resolveStartupState()
            return
        }
        if (autoLoginJob?.isActive == true) return

        if (!hasInternetConnection()) {
            _silentAutoSignIn.value = false
            _offlineLoginUi.value = OfflineLoginUiState()
            if (_cacheLoaded.value) resolveStartupState()
            return
        }

        val retryAtStart = isRetry && cachedLoginAttempted
        if (retryAtStart && !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
            completeCachedLoginFailure()
            return
        }
        if (!cachedLoginAttempted && !isRetry) retriesUsed = 0

        val studentId = preferences.savedUserId.trim()
        val password = preferences.savedPassword
        val attemptGeneration = ++autoSignInGeneration
        _silentAutoSignIn.value = true
        _offlineLoginUi.value = OfflineLoginUiState()
        if (!userSelectedLivePortal && (_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null)) {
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
                    if (!hasInternetConnection()) return@launch

                    if (countRetryAtStart) {
                        retriesUsed += 1
                        countRetryAtStart = false
                    }
                    cachedLoginAttempted = true
                    try {
                        authenticator.signIn(
                            studentId = studentId,
                            password = password,
                            maxCaptchaAttempts = preferences.captchaAttemptLimit.coerceIn(5, 50),
                            requestTimeoutMillis = AUTO_AUTH_REQUEST_TIMEOUT_MILLIS
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        // Keep saved-credential login silent; the cached Home remains the visible result.
                    }

                    when (authenticator.authState.value) {
                        PortalAuthState.Authenticated -> return@launch
                        is PortalAuthState.ChallengeRequired -> return@launch
                        else -> Unit
                    }

                    if (attemptGeneration != autoSignInGeneration || userSignedOutManually ||
                        manualLoginRequested || _loginScreenRequested.value
                    ) return@launch
                    if (!hasInternetConnection() || !OfflineLoginRetryPolicy.canRetry(retriesUsed)) {
                        completeCachedLoginFailure()
                        return@launch
                    }

                    val nextRetryNumber = retriesUsed + 1
                    delay(OfflineLoginRetryPolicy.delayBeforeRetryMillis(nextRetryNumber))
                    if (!hasInternetConnection()) {
                        completeCachedLoginFailure()
                        return@launch
                    }
                    retriesUsed = nextRetryNumber
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                if (attemptGeneration == autoSignInGeneration) completeCachedLoginFailure()
            } finally {
                if (attemptGeneration == autoSignInGeneration &&
                    authenticator.authState.value !is PortalAuthState.ChallengeRequired
                ) {
                    autoLoginJob = null
                    _silentAutoSignIn.value = false
                    if (_cacheLoaded.value) resolveStartupState()
                }
            }
        }
    }

    private fun completeCachedLoginFailure() {
        if (userSignedOutManually) return
        if (pendingPortalActionUrl != null) {
            showLoginForPendingPortalAction()
            return
        }
        if (manualLoginRequested || _loginScreenRequested.value) {
            _silentAutoSignIn.value = false
            _offlineLoginUi.value = OfflineLoginUiState()
            _startupReady.value = true
            return
        }

        _offlineLoginUi.value = OfflineLoginUiState()
        _loginScreenRequested.value = false
        _cachedHomeVisible.value = !userSelectedLivePortal &&
            (_offlineSnapshot.value != null || _cachedHomeArchivePath.value != null)
        _startupReady.value = _cacheLoaded.value || _startupReady.value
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

    /** Opens a public AIUB notice without changing the cached/live portal Home mode. */
    fun openAiubNotice(url: String, title: String): Boolean {
        if (!hasInternetConnection()) return false
        PortalWebSession.showNoticeOverlay(url, title)
        return true
    }

    /** Opens the official notice archive; the saved native notice feed remains the offline fallback. */
    fun openAiubNoticesPage(): Boolean {
        if (!hasInternetConnection()) return false
        PortalWebSession.refreshNoticesIfStale()
        return openAiubNotice(PortalWebSession.AIUB_NOTICES_URL, "AIUB Notices")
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

    fun connectToPortalHome() {
        connectToPortalAction("${PortalSessionClient.PORTAL_ORIGIN}/Student/Home/Index/5")
    }

    /** Starts a live portal navigation only after an explicit tap from cached Home. */
    fun connectToPortalAction(rawUrl: String) {
        val targetUrl = normalizePortalActionUrl(rawUrl) ?: return
        pendingPortalActionUrl = targetUrl
        when {
            !hasInternetConnection() -> {
                pendingPortalActionUrl = null
                showMessage("Connect to the internet to open this portal page.")
            }
            authenticator.authState.value is PortalAuthState.Authenticated -> activatePendingPortalAction()
            authenticator.authState.value is PortalAuthState.ChallengeRequired -> showLoginForPendingPortalAction()
            autoLoginJob?.isActive == true || portalActionLoginJob?.isActive == true || loginJob?.isActive == true -> Unit
            !preferences.autoSignIn || !preferences.hasSavedLogin ||
                preferences.savedUserId.isBlank() || preferences.savedPassword.isBlank() -> {
                showLoginForPendingPortalAction()
            }
            else -> startPortalActionLogin()
        }
    }

    private fun normalizePortalActionUrl(rawUrl: String): String? = runCatching {
        val uri = Uri.parse(rawUrl)
        val host = uri.host?.lowercase().orEmpty()
        if (uri.scheme in setOf("http", "https") &&
            (host == "portal.aiub.edu" || host.endsWith(".portal.aiub.edu"))
        ) uri.buildUpon().scheme("https").build().toString() else null
    }.getOrNull()

    private fun startPortalActionLogin() {
        if (portalActionLoginJob?.isActive == true || pendingPortalActionUrl == null) return
        val studentId = preferences.savedUserId.trim()
        val password = preferences.savedPassword
        if (studentId.isBlank() || password.isBlank()) {
            showLoginForPendingPortalAction()
            return
        }
        portalActionLoginJob = viewModelScope.launch {
            try {
                authenticator.signIn(
                    studentId = studentId,
                    password = password,
                    maxCaptchaAttempts = preferences.captchaAttemptLimit.coerceIn(5, 50),
                    requestTimeoutMillis = AUTO_AUTH_REQUEST_TIMEOUT_MILLIS
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                showLoginForPendingPortalAction()
            } finally {
                if (authenticator.authState.value !is PortalAuthState.ChallengeRequired) {
                    portalActionLoginJob = null
                }
            }
        }
    }

    private fun showLoginForPendingPortalAction() {
        if (pendingPortalActionUrl == null) return
        manualLoginRequested = true
        _loginScreenRequested.value = true
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        _offlineLoginUi.value = OfflineLoginUiState()
    }

    private fun activatePendingPortalAction() {
        val targetUrl = pendingPortalActionUrl ?: return
        pendingPortalActionUrl = null
        userSelectedLivePortal = true
        manualLoginRequested = false
        _loginScreenRequested.value = false
        _silentAutoSignIn.value = false
        _cachedHomeVisible.value = false
        _startupReady.value = true
        PortalWebSession.openPortalAction(targetUrl)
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
        portalActionLoginJob?.cancel()
        portalActionLoginJob = null
        pendingPortalActionUrl = null
        pendingCredentialAction = null
        userSelectedLivePortal = false
        manualLoginRequested = false
        _loginScreenRequested.value = false
        _silentAutoSignIn.value = false
        cachedHomeArchiveAvailableAtStartup = _cachedHomeArchivePath.value != null
        _cachedHomeVisible.value = _cachedHomeArchivePath.value != null || _offlineSnapshot.value != null
        _startupReady.value = true
        authenticator.clearSession()
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
        _offlineLoginUi.value = OfflineLoginUiState()
        PortalWebSession.prefetchNoticesIfEmpty()
    }

    fun signOut() {
        userSignedOutManually = true
        _loginScreenRequested.value = true
        manualLoginRequested = false
        autoSignInGeneration += 1L
        cachedLoginAttempted = false
        retriesUsed = 0
        autoLoginJob?.cancel()
        loginJob?.cancel()
        portalActionLoginJob?.cancel()
        portalActionLoginJob = null
        pendingPortalActionUrl = null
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
        portalActionLoginJob?.cancel()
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
        const val AUTO_AUTH_REQUEST_TIMEOUT_MILLIS = 10_000L
        const val MAX_HOME_ARCHIVE_BYTES = 24 * 1024 * 1024
        const val MAX_CACHED_AVATAR_SIDE = 256
        const val MAX_CACHED_AVATAR_BYTES = 384 * 1024
        const val OFFLINE_ARCHIVE_TEMP_PREFIX = "aiub_cached_home_"
    }
}
