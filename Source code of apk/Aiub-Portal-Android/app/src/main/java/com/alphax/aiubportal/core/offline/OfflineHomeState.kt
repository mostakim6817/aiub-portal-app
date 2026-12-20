package com.alphax.aiubportal.core.offline

enum class OfflineHomePhase {
    IDLE,
    WAITING_FOR_CONNECTION,
    SIGNING_IN,
    LOADING_HOME,
    READY_TO_LOAD,
    FAILED
}

data class OfflineHomeUiState(
    val phase: OfflineHomePhase = OfflineHomePhase.IDLE,
    val message: String? = null,
    val updatedAtMillis: Long? = null,
    val requiresManualSignIn: Boolean = false,
    val hasStagedUpdate: Boolean = false
) {
    val isBusy: Boolean
        get() = phase == OfflineHomePhase.SIGNING_IN || phase == OfflineHomePhase.LOADING_HOME

    val hasUpdateToLoad: Boolean
        get() = phase == OfflineHomePhase.READY_TO_LOAD || hasStagedUpdate
}

/** Pure state decisions shared with the startup/retry policy tests. */
object OfflineHomeFlowPolicy {
    /** Offline Home shows the freshest saved webpage; online Home keeps the live portal page active. */
    fun portalHomePageToDisplay(
        internetAvailable: Boolean,
        activePage: CachedHomeArchive?,
        pendingPage: CachedHomeArchive?
    ): CachedHomeArchive? = if (internetAvailable) activePage else pendingPage ?: activePage

    fun shouldStartBackgroundSignIn(
        internetAvailable: Boolean,
        autoSignInEnabled: Boolean,
        hasSavedCredentials: Boolean,
        userSignedOut: Boolean,
        authenticationBusy: Boolean
    ): Boolean = internetAvailable && autoSignInEnabled && hasSavedCredentials &&
        !userSignedOut && !authenticationBusy

    fun shouldRunPendingPortalAction(
        internetAvailable: Boolean,
        authenticated: Boolean,
        liveHomeReady: Boolean,
        hasPendingAction: Boolean
    ): Boolean = internetAvailable && authenticated && liveHomeReady && hasPendingAction
}
