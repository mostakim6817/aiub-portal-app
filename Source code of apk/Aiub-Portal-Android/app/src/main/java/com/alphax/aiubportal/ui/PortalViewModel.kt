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
import com.alphax.aiubportal.core.offline.OfflineHomeAction
import com.alphax.aiubportal.core.offline.OfflineHomeCacheStore
import com.alphax.aiubportal.core.offline.OfflineHomeFlowPolicy
import com.alphax.aiubportal.core.offline.OfflineHomePhase
import com.alphax.aiubportal.core.offline.OfflineHomeService
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshot
import com.alphax.aiubportal.core.offline.OfflineHomeSnapshotCodec
import com.alphax.aiubportal.core.offline.OfflineHomeUiState
import com.alphax.aiubportal.core.offline.isSafeStudentPortalPath
import com.alphax.aiubportal.core.profile.StudentProfileService
import com.alphax.aiubportal.core.registration.RegistrationHelperConfigParser
import com.alphax.aiubportal.core.registration.RegistrationHelperValidation
import com.alphax.aiubportal.core.security.AppPreferences
import com.alphax.aiubportal.downloads.DownloadRepository
import com.alphax.aiubportal.ui.portal.PortalWebSession
import com.alphax.aiubportal.ui.portal.isHomeDashboardUrl
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream

class PortalViewModel(app: Application) : AndroidViewModel(app) {

    val preferences = AppPreferences(app)
    val authenticator = PortalAuthenticator(app, preferences)

    private val cacheStore = OfflineHomeCacheStore(app)
    private val connectivityManager = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _settings = MutableStateFlow(loadSettingsFromPrefs())
    val settings: StateFlow<PortalSettings> = _settings

    private val _snackbarEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val snackbarEvents = _snackbarEvents.asSharedFlow()

    private val _profile = MutableStateFlow<StudentProfile?>(null)
    val profile: StateFlow<StudentProfile?> = _profile

    private val _offlineHomeSnapshot = MutableStateFlow<OfflineHomeSnapshot?>(null)
    val offlineHomeSnapshot: StateFlow<OfflineHomeSnapshot?> = _offlineHomeSnapshot

    private val _offlineHomeState = MutableStateFlow(OfflineHomeUiState())
    val offlineHomeState: StateFlow<OfflineHomeUiState> = _offlineHomeState

    private val _pendingActionTitle = MutableStateFlow<String?>(null)
    val pendingActionTitle: StateFlow<String?> = _pendingActionTitle

    private val _showOnlinePortal = MutableStateFlow(false)
    val showOnlinePortal: StateFlow<Boolean> = _showOnlinePortal

    private val _internetAvailable = MutableStateFlow(isInternetAvailableNow())

    private var userSignedOutManually = false
    private var autoSignInRequested = false
    private var selectedOfflineHomeStudentId = preferences.savedUserId
        .takeIf { preferences.autoSignIn && preferences.hasSavedLogin && it.isNotBlank() }
        .orEmpty()
        .ifBlank {
            preferences.lastPortalStudentId.ifBlank {
                preferences.cachedProfileStudentId.ifBlank {
                    preferences.pendingCachedHomeStudentId.ifBlank { preferences.savedUserId }
                }
            }
        }
    private var cacheLoadGeneration = 0
    private var signInJob: Job? = null
    private var homeRefreshJob: Job? = null
    private var pendingCacheClearJob: Job? = null
    private var pendingHomeRefresh = false
    private var hasPendingCachedUpdate = false
    private var pendingUpdateTimestamp: Long? = null
    private var pendingSignIn: SignInRequest? = null
    private var activeSignInRequest: SignInRequest? = null
    private var pendingPortalAction: OfflineHomeAction? = null
    private var liveHomeReady = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = updateInternetAvailability()
        override fun onLost(network: Network) = updateInternetAvailability()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            updateInternetAvailability()
    }

    init {
        DownloadRepository.initialize(app)
        PortalWebSession.attachPreferences(preferences)
        runCatching { connectivityManager.registerDefaultNetworkCallback(networkCallback) }

        loadInitialOfflineHome()
        viewModelScope.launch {
            authenticator.authState.collect(::handleAuthState)
        }
        viewModelScope.launch {
            _internetAvailable.collect(::handleConnectivityChanged)
        }
    }

    private data class SignInRequest(val studentId: String, val password: String)

    private fun handleAuthState(state: PortalAuthState) {
        when (state) {
            is PortalAuthState.Busy -> {
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    phase = OfflineHomePhase.SIGNING_IN,
                    message = state.statusText,
                    requiresManualSignIn = false
                )
            }
            is PortalAuthState.ChallengeRequired -> {
                if (pendingPortalAction != null) {
                    _pendingActionTitle.value = "Sign in to open ${pendingPortalAction?.title.orEmpty()}"
                }
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = if (hasPendingCachedUpdate) OfflineHomePhase.READY_TO_LOAD else OfflineHomePhase.FAILED,
                    message = if (hasPendingCachedUpdate) {
                        "Sign-in needs a captcha. Your saved Home update can still be loaded."
                    } else {
                        "Sign-in needs a captcha. Tap Sign in to finish it."
                    },
                    updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    requiresManualSignIn = true,
                    hasStagedUpdate = hasPendingCachedUpdate
                )
            }
            is PortalAuthState.Failed -> {
                signInJob = null
                val failedSignInRequest = activeSignInRequest
                activeSignInRequest = null
                val action = pendingPortalAction
                if (action != null) {
                    _pendingActionTitle.value = if (!_internetAvailable.value) {
                        "Waiting for internet to open ${action.title}"
                    } else {
                        "Sign-in failed. Retry to open ${action.title}"
                    }
                }
                val waitingForAction = !_internetAvailable.value && action != null
                val message = when {
                    waitingForAction -> "Waiting for internet to open ${action?.title.orEmpty()}"
                    hasPendingCachedUpdate -> "${state.reason} A saved Home update is still available to load."
                    else -> state.reason
                }
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = if (waitingForAction) OfflineHomePhase.WAITING_FOR_CONNECTION else OfflineHomePhase.FAILED,
                    message = message,
                    updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    requiresManualSignIn = false,
                    hasStagedUpdate = hasPendingCachedUpdate
                )
                if (!_internetAvailable.value && !userSignedOutManually && pendingSignIn == null) {
                    val reconnectRequest = failedSignInRequest ?: if (
                        preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() &&
                        preferences.savedPassword.isNotBlank() && (action != null || preferences.autoSignIn)
                    ) {
                        SignInRequest(preferences.savedUserId, preferences.savedPassword)
                    } else null
                    if (reconnectRequest != null) pendingSignIn = reconnectRequest
                }
            }
            PortalAuthState.Authenticated -> {
                signInJob = null
                activeSignInRequest = null
                pendingSignIn = null
                userSignedOutManually = false
                val authenticatedStudentId = authenticator.signedInUser.trim()
                if (authenticatedStudentId.isNotBlank()) {
                    clearVisibleHomeIfAccountChanges(authenticatedStudentId)
                    preferences.lastPortalStudentId = authenticatedStudentId
                }
                _pendingActionTitle.value = pendingPortalAction?.let { "Connecting to open ${it.title}…" }
                refreshOfflineHome()
                dispatchPendingPortalActionIfReady()
            }
            PortalAuthState.Idle -> Unit
        }
    }

    private fun loadInitialOfflineHome() {
        viewModelScope.launch {
            pendingCacheClearJob?.join()
            val loadGeneration = cacheLoadGeneration
            val activeAccountId = selectedOfflineHomeStudentId.trim()
            val loaded = withContext(Dispatchers.IO) {
                val activeArchive = cacheStore.loadForAccount(activeAccountId)
                val pendingArchive = cacheStore.loadPendingForAccount(activeAccountId)
                val activeSnapshot = activeArchive?.let { OfflineHomeSnapshotCodec.decode(it.archiveBytes) }
                    ?.takeIf { it.studentId.equals(activeAccountId, ignoreCase = true) }
                val pendingSnapshot = pendingArchive?.let { OfflineHomeSnapshotCodec.decode(it.archiveBytes) }
                    ?.takeIf { it.studentId.equals(activeAccountId, ignoreCase = true) }
                val activeProfile = activeSnapshot?.let(::profileForSnapshot)
                    ?: cachedProfileForAccount(activeAccountId)
                Triple(activeSnapshot, pendingSnapshot, activeProfile)
            }

            if (loadGeneration != cacheLoadGeneration ||
                !selectedOfflineHomeStudentId.equals(activeAccountId, ignoreCase = true)
            ) return@launch

            val activeSnapshot = loaded.first
            val pendingSnapshot = loaded.second
            if (pendingSnapshot != null && activeAccountId.isNotBlank()) {
                // Repair the metadata if a process stopped between writing the archive and its owner ID.
                preferences.pendingCachedHomeStudentId = activeAccountId
            }
            hasPendingCachedUpdate = pendingSnapshot != null
            pendingUpdateTimestamp = pendingSnapshot?.fetchedAtMillis
            _offlineHomeSnapshot.value = activeSnapshot
            _profile.value = loaded.third

            // Cache restoration must not overwrite a newer sign-in, refresh, or queued-action status.
            if (authenticator.authState.value !is PortalAuthState.Idle ||
                pendingSignIn != null || pendingPortalAction != null ||
                _offlineHomeState.value.phase != OfflineHomePhase.IDLE
            ) {
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    updatedAtMillis = pendingSnapshot?.fetchedAtMillis
                        ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    hasStagedUpdate = pendingSnapshot != null
                )
                return@launch
            }
            if (pendingSnapshot != null) {
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.READY_TO_LOAD,
                    message = "A saved Home update is ready to load.",
                    updatedAtMillis = pendingSnapshot.fetchedAtMillis,
                    hasStagedUpdate = true
                )
            } else if (_offlineHomeSnapshot.value != null) {
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.IDLE,
                    message = "Saved Home copy",
                    updatedAtMillis = _offlineHomeSnapshot.value?.fetchedAtMillis
                )
            } else {
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.IDLE,
                    message = "Sign in to save an Offline Home copy."
                )
            }
        }
    }

    private fun refreshOfflineHome() {
        if (authenticator.authState.value !is PortalAuthState.Authenticated) return
        if (!_internetAvailable.value) {
            pendingHomeRefresh = true
            if (_offlineHomeState.value.phase != OfflineHomePhase.READY_TO_LOAD) {
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                    message = "Waiting for internet to refresh Home…",
                    updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    hasStagedUpdate = hasPendingCachedUpdate
                )
            }
            return
        }
        if (homeRefreshJob?.isActive == true) return

        pendingHomeRefresh = false
        val studentId = authenticator.signedInUser.ifBlank { preferences.savedUserId }.trim()
        if (studentId.isBlank()) {
            _offlineHomeState.value = OfflineHomeUiState(
                phase = OfflineHomePhase.FAILED,
                message = "Could not identify the signed-in student. Sign in again.",
                requiresManualSignIn = true,
                hasStagedUpdate = hasPendingCachedUpdate
            )
            return
        }

        _offlineHomeState.value = OfflineHomeUiState(
            phase = OfflineHomePhase.LOADING_HOME,
            message = "Refreshing portal Home…",
            updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
            hasStagedUpdate = hasPendingCachedUpdate
        )
        val previouslyVisible = _offlineHomeSnapshot.value
        homeRefreshJob = viewModelScope.launch {
            try {
                val freshSnapshot = withContext(Dispatchers.IO) {
                    val fetched = OfflineHomeService.fetchSnapshot(studentId)
                    val freshProfile = runCatching { StudentProfileService.loadCurrentProfile() }.getOrNull()
                    val sameAccountSnapshot = previouslyVisible?.takeIf { it.studentId.equals(studentId, true) }
                    val cachedProfileMatches = preferences.cachedProfileStudentId.equals(studentId, true)
                    val cachedAvatar = freshProfile?.avatar?.let(::encodeProfileAvatar)
                        ?: sameAccountSnapshot?.profileAvatarJpegBase64
                        ?: preferences.cachedProfileAvatarJpegBase64.takeIf { cachedProfileMatches && it.isNotBlank() }
                    val cachedName = preferences.cachedProfileFullName.takeIf {
                        cachedProfileMatches && it.isNotBlank()
                    }
                    fetched.copy(
                        studentName = freshProfile?.fullName?.takeIf { it.isNotBlank() }
                            ?: fetched.studentName.takeIf { it.isNotBlank() }
                            ?: sameAccountSnapshot?.studentName?.takeIf { it.isNotBlank() }
                            ?: cachedName.orEmpty(),
                        profileAvatarJpegBase64 = cachedAvatar,
                        profileAttributes = freshProfile?.attributes
                            ?.takeIf { it.isNotEmpty() }
                            ?: sameAccountSnapshot?.profileAttributes.orEmpty()
                    )
                }
                val encoded = withContext(Dispatchers.Default) { OfflineHomeSnapshotCodec.encode(freshSnapshot) }
                pendingCacheClearJob?.join()
                if (authenticator.authState.value !is PortalAuthState.Authenticated ||
                    !selectedOfflineHomeStudentId.equals(studentId, ignoreCase = true)
                ) return@launch
                withContext(Dispatchers.IO) {
                    cacheStore.savePendingForAccount(studentId, encoded, freshSnapshot.fetchedAtMillis)
                }
                preferences.pendingCachedHomeStudentId = studentId
                hasPendingCachedUpdate = true
                pendingUpdateTimestamp = freshSnapshot.fetchedAtMillis
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.READY_TO_LOAD,
                    message = "A Home update is ready. Tap Load to apply it.",
                    updatedAtMillis = freshSnapshot.fetchedAtMillis,
                    hasStagedUpdate = true
                )
                dispatchPendingPortalActionIfReady()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val detail = error.message?.takeIf { it.isNotBlank() }
                val offline = !_internetAvailable.value
                val refreshError = detail?.let { "Couldn't refresh Home: $it." } ?: "Couldn't refresh Home."
                val message = when {
                    offline && pendingPortalAction != null -> "Waiting for internet to open ${pendingPortalAction?.title}."
                    offline -> "Waiting for internet to retry the Home refresh."
                    hasPendingCachedUpdate -> "$refreshError A saved Home update is still available to load."
                    else -> "$refreshError Tap Retry."
                }
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = if (offline) OfflineHomePhase.WAITING_FOR_CONNECTION else OfflineHomePhase.FAILED,
                    message = message,
                    updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    hasStagedUpdate = hasPendingCachedUpdate
                )
                if (offline) {
                    pendingHomeRefresh = true
                    if (pendingPortalAction != null) {
                        _pendingActionTitle.value = "Waiting for internet to open ${pendingPortalAction?.title}"
                    }
                }
            } finally {
                homeRefreshJob = null
            }
        }
    }

    fun loadPendingOfflineHome() {
        val studentId = preferences.pendingCachedHomeStudentId.ifBlank {
            authenticator.signedInUser.ifBlank { _offlineHomeSnapshot.value?.studentId.orEmpty() }
        }.trim()
        if (studentId.isBlank()) {
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.FAILED,
                message = "There isn't a saved Home update to load.",
                hasStagedUpdate = false
            )
            return
        }
        if (selectedOfflineHomeStudentId.isNotBlank() &&
            !selectedOfflineHomeStudentId.equals(studentId, ignoreCase = true)
        ) {
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.FAILED,
                message = "That saved Home update belongs to a different account.",
                hasStagedUpdate = false
            )
            return
        }

        viewModelScope.launch {
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.LOADING_HOME,
                message = "Loading the saved Home update…",
                hasStagedUpdate = hasPendingCachedUpdate
            )
            val snapshot = try {
                withContext(Dispatchers.IO) {
                    val pending = cacheStore.loadPendingForAccount(studentId)
                        ?: throw IllegalStateException("There isn't a saved Home update to load.")
                    val validated = OfflineHomeSnapshotCodec.decode(pending.archiveBytes)
                        ?.takeIf { it.studentId.equals(studentId, ignoreCase = true) }
                        ?: run {
                            cacheStore.clearPending()
                            throw IllegalStateException("The saved Home update couldn't be opened.")
                        }
                    val promoted = cacheStore.applyPendingForAccount(studentId)
                        ?: throw IllegalStateException("The saved Home update is no longer available.")
                    val promotedSnapshot = OfflineHomeSnapshotCodec.decode(promoted.archiveBytes)
                        ?.takeIf { it.studentId.equals(studentId, ignoreCase = true) }
                        ?: throw IllegalStateException("The promoted Home update couldn't be opened.")
                    if (promotedSnapshot.studentId != validated.studentId) {
                        throw IllegalStateException("The promoted Home update belongs to a different account.")
                    }
                    promotedSnapshot
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                val stillStaged = withContext(Dispatchers.IO) {
                    cacheStore.loadPendingForAccount(studentId) != null
                }
                hasPendingCachedUpdate = stillStaged
                if (!stillStaged) {
                    preferences.pendingCachedHomeStudentId = ""
                    pendingUpdateTimestamp = null
                }
                _offlineHomeState.value = OfflineHomeUiState(
                    phase = OfflineHomePhase.FAILED,
                    message = error.message?.takeIf { it.isNotBlank() }
                        ?.let { "Couldn't load the saved Home update: $it" }
                        ?: "Couldn't load the saved Home update. Tap Retry to refresh it.",
                    updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
                    hasStagedUpdate = stillStaged
                )
                return@launch
            }

            val cachedProfileMatches = preferences.cachedProfileStudentId.equals(snapshot.studentId, true)
            val appliedSnapshot = snapshot.copy(
                studentName = snapshot.studentName.takeIf { it.isNotBlank() }
                    ?: preferences.cachedProfileFullName.takeIf { cachedProfileMatches }.orEmpty(),
                profileAvatarJpegBase64 = snapshot.profileAvatarJpegBase64
                    ?: preferences.cachedProfileAvatarJpegBase64.takeIf { cachedProfileMatches && it.isNotBlank() }
            )
            preferences.pendingCachedHomeStudentId = ""
            hasPendingCachedUpdate = false
            pendingUpdateTimestamp = null
            selectedOfflineHomeStudentId = appliedSnapshot.studentId
            preferences.saveCachedProfile(
                studentId = appliedSnapshot.studentId,
                fullName = appliedSnapshot.studentName,
                avatarJpegBase64 = appliedSnapshot.profileAvatarJpegBase64
            )
            _offlineHomeSnapshot.value = appliedSnapshot
            _profile.value = withContext(Dispatchers.Default) { profileForSnapshot(appliedSnapshot) }
            val currentAuthState = authenticator.authState.value
            val queuedAction = pendingPortalAction
            val canRetrySavedLogin = preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() &&
                preferences.savedPassword.isNotBlank() && !userSignedOutManually
            _offlineHomeState.value = when {
                currentAuthState is PortalAuthState.ChallengeRequired -> OfflineHomeUiState(
                    phase = OfflineHomePhase.FAILED,
                    message = "Offline Home updated. Sign-in needs a captcha to continue.",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis,
                    requiresManualSignIn = true
                )
                currentAuthState is PortalAuthState.Busy -> OfflineHomeUiState(
                    phase = OfflineHomePhase.SIGNING_IN,
                    message = queuedAction?.let { "Offline Home updated. Signing in to open ${it.title}…" }
                        ?: "Offline Home updated. ${currentAuthState.statusText}",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis
                )
                pendingSignIn != null -> OfflineHomeUiState(
                    phase = if (_internetAvailable.value) OfflineHomePhase.SIGNING_IN else OfflineHomePhase.WAITING_FOR_CONNECTION,
                    message = if (_internetAvailable.value) "Offline Home updated. Signing in…"
                        else "Offline Home updated. Waiting for internet to sign in…",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis
                )
                queuedAction != null && currentAuthState is PortalAuthState.Failed -> OfflineHomeUiState(
                    phase = OfflineHomePhase.FAILED,
                    message = "${currentAuthState.reason} Retry sign-in to open ${queuedAction.title}.",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis,
                    requiresManualSignIn = !canRetrySavedLogin
                )
                queuedAction != null && currentAuthState !is PortalAuthState.Authenticated -> OfflineHomeUiState(
                    phase = OfflineHomePhase.FAILED,
                    message = "Offline Home updated. Sign in to open ${queuedAction.title}.",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis,
                    requiresManualSignIn = !canRetrySavedLogin
                )
                else -> OfflineHomeUiState(
                    phase = OfflineHomePhase.IDLE,
                    message = "Offline Home updated",
                    updatedAtMillis = appliedSnapshot.fetchedAtMillis
                )
            }
            // Deliberately remain on Offline Home; Load only applies the cached update.
        }
    }

    private fun profileForSnapshot(snapshot: OfflineHomeSnapshot): StudentProfile {
        val cachedProfile = cachedProfileForAccount(snapshot.studentId)
        val bitmap = snapshot.profileAvatarJpegBase64?.let { encoded ->
            runCatching {
                val bytes = Base64.decode(encoded, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        } ?: cachedProfile?.avatar
        return StudentProfile(
            fullName = snapshot.studentName.takeIf { it.isNotBlank() } ?: cachedProfile?.fullName.orEmpty(),
            avatar = bitmap,
            attributes = snapshot.profileAttributes.ifEmpty { cachedProfile?.attributes.orEmpty() }
        )
    }

    private fun cachedProfileForAccount(studentId: String): StudentProfile? {
        if (studentId.isBlank() || !preferences.cachedProfileStudentId.equals(studentId, true)) return null
        val name = preferences.cachedProfileFullName
        val encoded = preferences.cachedProfileAvatarJpegBase64
        if (name.isBlank() && encoded.isBlank()) return null
        val bitmap = encoded.takeIf { it.isNotBlank() }?.let {
            runCatching {
                val bytes = Base64.decode(it, Base64.DEFAULT)
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        }
        return StudentProfile(name, bitmap, emptyList())
    }

    private fun encodeProfileAvatar(source: Bitmap): String? = runCatching {
        val maxDimension = 256
        val scale = minOf(1f, maxDimension.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else source
        val output = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, output)
        if (scaled !== source) scaled.recycle()
        val bytes = output.toByteArray()
        if (bytes.size > MAX_AVATAR_BYTES) return null
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    }.getOrNull()

    /** Called once by the app shell: auto sign-in never changes the visible Offline Home screen. */
    fun attemptAutoSignIn() {
        if (autoSignInRequested) return
        autoSignInRequested = true
        val authState = authenticator.authState.value
        if (authState is PortalAuthState.Authenticated || authState is PortalAuthState.Busy) return
        if (!preferences.autoSignIn || !preferences.hasSavedLogin ||
            preferences.savedUserId.isBlank() || preferences.savedPassword.isBlank()
        ) return

        clearVisibleHomeIfAccountChanges(preferences.savedUserId)
        pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
        if (!_internetAvailable.value) {
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                message = "Waiting for internet to sign in…"
            )
            return
        }
        if (!OfflineHomeFlowPolicy.shouldStartBackgroundSignIn(
                internetAvailable = _internetAvailable.value,
                autoSignInEnabled = preferences.autoSignIn,
                hasSavedCredentials = preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() &&
                    preferences.savedPassword.isNotBlank(),
                userSignedOut = userSignedOutManually,
                authenticationBusy = authState is PortalAuthState.Busy
            )
        ) return
        beginPendingSignIn()
    }

    fun signIn(studentId: String, password: String, rememberOnDevice: Boolean) {
        val normalizedId = studentId.trim()
        if (normalizedId.isBlank() || password.isBlank()) return
        userSignedOutManually = false
        autoSignInRequested = true
        if (rememberOnDevice) {
            preferences.savedUserId = normalizedId
            preferences.savedPassword = password
            preferences.hasSavedLogin = true
        }
        clearVisibleHomeIfAccountChanges(normalizedId)
        pendingSignIn = SignInRequest(normalizedId, password)
        if (!_internetAvailable.value) {
            _offlineHomeState.value = OfflineHomeUiState(
                phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                message = "Waiting for internet to sign in…",
                requiresManualSignIn = false,
                hasStagedUpdate = hasPendingCachedUpdate
            )
            return
        }
        beginPendingSignIn()
    }

    private fun clearVisibleHomeIfAccountChanges(studentId: String) {
        val normalizedId = studentId.trim()
        if (normalizedId.isBlank()) return
        val selectedAccountChanged = selectedOfflineHomeStudentId.isNotBlank() &&
            !selectedOfflineHomeStudentId.equals(normalizedId, ignoreCase = true)
        if (selectedAccountChanged) cacheLoadGeneration++
        selectedOfflineHomeStudentId = normalizedId

        val snapshotOwner = _offlineHomeSnapshot.value?.studentId.orEmpty()
        val cachedProfileOwner = preferences.cachedProfileStudentId
        val visibleAccountChanged = when {
            snapshotOwner.isNotBlank() -> !snapshotOwner.equals(normalizedId, true)
            _profile.value != null && cachedProfileOwner.isNotBlank() -> !cachedProfileOwner.equals(normalizedId, true)
            else -> false
        }
        if (visibleAccountChanged) {
            _offlineHomeSnapshot.value = null
            _profile.value = null
        }
        val pendingOwner = preferences.pendingCachedHomeStudentId
        val pendingOwnerMismatch = pendingOwner.isNotBlank() && !pendingOwner.equals(normalizedId, true)
        val shouldClearPending = pendingOwnerMismatch || (selectedAccountChanged && pendingOwner.isBlank())
        if (selectedAccountChanged) {
            hasPendingCachedUpdate = false
            pendingUpdateTimestamp = null
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = _offlineHomeState.value.phase.takeUnless { it == OfflineHomePhase.READY_TO_LOAD }
                    ?: OfflineHomePhase.IDLE,
                hasStagedUpdate = false
            )
        }
        if (shouldClearPending) {
            preferences.pendingCachedHomeStudentId = ""
            hasPendingCachedUpdate = false
            pendingUpdateTimestamp = null
            _offlineHomeState.value = _offlineHomeState.value.copy(hasStagedUpdate = false)
            clearPendingCacheAsync()
        }
        if (selectedAccountChanged) loadInitialOfflineHome()
    }

    private fun clearPendingCacheAsync() {
        val previousClear = pendingCacheClearJob
        pendingCacheClearJob = viewModelScope.launch(Dispatchers.IO) {
            previousClear?.join()
            cacheStore.clearPending()
        }
    }

    private fun beginPendingSignIn() {
        if (!_internetAvailable.value) return
        if (authenticator.authState.value is PortalAuthState.Authenticated) {
            pendingSignIn = null
            activeSignInRequest = null
            refreshOfflineHome()
            return
        }
        if (signInJob?.isActive == true) return
        val request = pendingSignIn ?: return
        pendingSignIn = null
        activeSignInRequest = request
        signInJob = viewModelScope.launch {
            authenticator.signIn(request.studentId, request.password)
        }
    }

    fun retryOfflineSync() {
        if (_offlineHomeState.value.phase == OfflineHomePhase.READY_TO_LOAD) return
        if (!_internetAvailable.value) {
            if (authenticator.authState.value is PortalAuthState.Authenticated) {
                pendingHomeRefresh = true
            } else if (preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() && preferences.savedPassword.isNotBlank()) {
                userSignedOutManually = false
                clearVisibleHomeIfAccountChanges(preferences.savedUserId)
                pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
            }
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                message = "Waiting for internet to retry…"
            )
            return
        }
        if (authenticator.authState.value is PortalAuthState.Authenticated) {
            refreshOfflineHome()
            return
        }
        if (preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() && preferences.savedPassword.isNotBlank()) {
            userSignedOutManually = false
            clearVisibleHomeIfAccountChanges(preferences.savedUserId)
            pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
            beginPendingSignIn()
        } else {
            val pendingAction = pendingPortalAction
            if (pendingAction != null) {
                _pendingActionTitle.value = "Sign in to open ${pendingAction.title}"
            }
            _offlineHomeState.value = _offlineHomeState.value.copy(
                phase = OfflineHomePhase.FAILED,
                message = pendingAction?.let { "Sign in to open ${it.title}." }
                    ?: "Sign in to create or refresh your Offline Home.",
                requiresManualSignIn = true,
                hasStagedUpdate = hasPendingCachedUpdate
            )
        }
    }

    /** Offline navigation is latest-intent-wins: a newer tap replaces the pending destination. */
    fun requestPortalAction(action: OfflineHomeAction) {
        if (!isSafeStudentPortalPath(action.portalPath)) {
            showMessage("That portal destination isn't available")
            return
        }
        pendingPortalAction = action
        _pendingActionTitle.value = if (!_internetAvailable.value) {
            "Waiting for internet to open ${action.title}"
        } else {
            "Preparing ${action.title}…"
        }
        dispatchPendingPortalActionIfReady()

        if (!_internetAvailable.value) {
            if (authenticator.authState.value !is PortalAuthState.Authenticated &&
                preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() &&
                preferences.savedPassword.isNotBlank() && !userSignedOutManually
            ) {
                clearVisibleHomeIfAccountChanges(preferences.savedUserId)
                pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
                autoSignInRequested = true
            }
            if (_offlineHomeState.value.phase != OfflineHomePhase.READY_TO_LOAD) {
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                    message = "Waiting for internet to open ${action.title}"
                )
            }
            return
        }
        if (authenticator.authState.value !is PortalAuthState.Authenticated) {
            val canAutoSignIn = preferences.hasSavedLogin && preferences.autoSignIn && !userSignedOutManually
            if (canAutoSignIn) {
                autoSignInRequested = true
                clearVisibleHomeIfAccountChanges(preferences.savedUserId)
                pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
                beginPendingSignIn()
            } else {
                _pendingActionTitle.value = "Sign in to open ${action.title}"
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    phase = OfflineHomePhase.FAILED,
                    message = "Sign in to open ${action.title}.",
                    requiresManualSignIn = true
                )
            }
        }
    }

    fun openOnlinePortalHome() {
        if (authenticator.authState.value is PortalAuthState.Authenticated && PortalWebSession.activeWebView != null) {
            pendingPortalAction = null
            _pendingActionTitle.value = null
            _showOnlinePortal.value = true
            PortalWebSession.returnToPortalHome()
            return
        }
        requestPortalAction(OfflineHomeAction("live-home", "Live Home", "/Student/Home/Index/5"))
    }

    fun returnToLivePortalHome() {
        if (authenticator.authState.value is PortalAuthState.Authenticated && PortalWebSession.activeWebView != null) {
            pendingPortalAction = null
            _pendingActionTitle.value = null
            _showOnlinePortal.value = true
            PortalWebSession.returnToPortalHome()
        } else {
            openOnlinePortalHome()
        }
    }

    fun showOfflineHome() {
        _showOnlinePortal.value = false
    }

    /** PortalTabScreen reports page readiness so queued offline taps run only after the live Home is warm. */
    fun onPortalPageStatusChanged(url: String, pageReady: Boolean, hasError: Boolean) {
        liveHomeReady = pageReady && !hasError && isHomeDashboardUrl(url)
        if (liveHomeReady) dispatchPendingPortalActionIfReady()
        if (hasError && pendingPortalAction != null && !_internetAvailable.value) {
            _pendingActionTitle.value = "Waiting for internet to open ${pendingPortalAction?.title}"
        }
    }

    private fun dispatchPendingPortalActionIfReady() {
        val action = pendingPortalAction ?: return
        val authenticated = authenticator.authState.value is PortalAuthState.Authenticated
        if (!OfflineHomeFlowPolicy.shouldRunPendingPortalAction(
                internetAvailable = _internetAvailable.value,
                authenticated = authenticated,
                liveHomeReady = liveHomeReady && PortalWebSession.activeWebView != null,
                hasPendingAction = true
            )
        ) return

        val webView = PortalWebSession.activeWebView ?: return
        _showOnlinePortal.value = true
        val opened = PortalWebSession.openPortalAction(action.portalPath)
        if (opened) {
            pendingPortalAction = null
            _pendingActionTitle.value = null
        } else {
            _showOnlinePortal.value = false
            _pendingActionTitle.value = "Couldn't open ${action.title}. Tap it again when online."
        }
    }

    private fun handleConnectivityChanged(isOnline: Boolean) {
        if (!isOnline) {
            if (pendingPortalAction != null) {
                _pendingActionTitle.value = "Waiting for internet to open ${pendingPortalAction?.title}"
                if (_offlineHomeState.value.phase != OfflineHomePhase.READY_TO_LOAD) {
                    _offlineHomeState.value = _offlineHomeState.value.copy(
                        phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                        message = _pendingActionTitle.value
                    )
                }
            } else if (pendingSignIn != null && _offlineHomeState.value.phase != OfflineHomePhase.READY_TO_LOAD) {
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    phase = OfflineHomePhase.WAITING_FOR_CONNECTION,
                    message = "Waiting for internet to sign in…"
                )
            }
            return
        }

        if (pendingSignIn != null) {
            beginPendingSignIn()
        } else if (autoSignInRequested && !userSignedOutManually &&
            authenticator.authState.value !is PortalAuthState.Authenticated &&
            authenticator.authState.value !is PortalAuthState.Busy &&
            preferences.autoSignIn && preferences.hasSavedLogin
        ) {
            pendingSignIn = SignInRequest(preferences.savedUserId, preferences.savedPassword)
            beginPendingSignIn()
        }
        val authNow = authenticator.authState.value
        if (pendingPortalAction != null &&
            authNow !is PortalAuthState.Authenticated && authNow !is PortalAuthState.Busy &&
            signInJob?.isActive != true && pendingSignIn == null
        ) {
            val action = pendingPortalAction
            val canUseSavedLogin = preferences.hasSavedLogin && preferences.savedUserId.isNotBlank() &&
                preferences.savedPassword.isNotBlank() && !userSignedOutManually
            val failed = authNow as? PortalAuthState.Failed
            val message = when {
                !canUseSavedLogin -> "Sign in to open ${action?.title.orEmpty()}."
                failed != null -> "${failed.reason} Tap Retry to open ${action?.title.orEmpty()}."
                else -> "Sign in to open ${action?.title.orEmpty()}."
            }
            if (!canUseSavedLogin || failed != null) {
                _pendingActionTitle.value = if (canUseSavedLogin && failed != null) {
                    "Sign-in failed. Retry to open ${action?.title.orEmpty()}"
                } else {
                    "Sign in to open ${action?.title.orEmpty()}"
                }
                _offlineHomeState.value = _offlineHomeState.value.copy(
                    phase = OfflineHomePhase.FAILED,
                    message = message,
                    requiresManualSignIn = !canUseSavedLogin,
                    hasStagedUpdate = hasPendingCachedUpdate
                )
            }
        }
        if (pendingHomeRefresh && authenticator.authState.value is PortalAuthState.Authenticated) {
            refreshOfflineHome()
        }
        if (pendingPortalAction != null &&
            authenticator.authState.value is PortalAuthState.Authenticated && !liveHomeReady
        ) {
            PortalWebSession.reloadPortalHomeForPendingAction()
        }
        dispatchPendingPortalActionIfReady()
    }

    private fun updateInternetAvailability() {
        _internetAvailable.value = isInternetAvailableNow()
    }

    private fun isInternetAvailableNow(): Boolean {
        val network = runCatching { connectivityManager.activeNetwork }.getOrNull() ?: return false
        val capabilities = runCatching { connectivityManager.getNetworkCapabilities(network) }.getOrNull()
            ?: return false
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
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

    fun signOut() {
        userSignedOutManually = true
        pendingPortalAction = null
        pendingSignIn = null
        _pendingActionTitle.value = null
        _showOnlinePortal.value = false
        resetPortalSession()
        _offlineHomeState.value = OfflineHomeUiState(
            phase = if (hasPendingCachedUpdate) OfflineHomePhase.READY_TO_LOAD else OfflineHomePhase.IDLE,
            message = if (hasPendingCachedUpdate) "A saved Home update is ready to load."
                else if (_offlineHomeSnapshot.value != null) "Saved Home copy"
                else "Sign in to save an Offline Home copy.",
            updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
            hasStagedUpdate = hasPendingCachedUpdate
        )
    }

    fun handleSessionExpired() {
        resetPortalSession()
        _showOnlinePortal.value = false
        _offlineHomeState.value = OfflineHomeUiState(
            phase = OfflineHomePhase.FAILED,
            message = "Portal session expired. Retry sign-in to open live pages.",
            updatedAtMillis = pendingUpdateTimestamp ?: _offlineHomeSnapshot.value?.fetchedAtMillis,
            requiresManualSignIn = !preferences.hasSavedLogin,
            hasStagedUpdate = hasPendingCachedUpdate
        )
        showMessage("Portal session expired")
    }

    private fun resetPortalSession() {
        signInJob?.cancel()
        signInJob = null
        activeSignInRequest = null
        pendingSignIn = null
        homeRefreshJob?.cancel()
        homeRefreshJob = null
        pendingHomeRefresh = false
        authenticator.clearSession()
        PortalWebSession.dispose()
        PortalWebSession.wipeWebCookies()
        liveHomeReady = false
    }

    override fun onCleared() {
        runCatching { connectivityManager.unregisterNetworkCallback(networkCallback) }
        super.onCleared()
    }

    private companion object {
        const val MAX_AVATAR_BYTES = 140 * 1024
    }
}
