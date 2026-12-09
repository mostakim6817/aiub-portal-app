package com.alphax.aiubportal.core.offline

/** Storage contract kept small so cache account/clearing behavior can be tested without Android. */
interface OfflineHomeSnapshotStorage {
    fun load(): OfflineHomeSnapshot?
    fun save(snapshot: OfflineHomeSnapshot)
    fun clear()
}

/** Account matching and cache lifecycle rules shared by startup, login, and sign-out. */
object OfflineHomeAccountPolicy {
    /** An unknown current account may use the last locally cached account until another ID is entered. */
    fun belongsToAccount(snapshotStudentId: String, currentStudentId: String): Boolean {
        val currentId = currentStudentId.trim()
        return currentId.isEmpty() || snapshotStudentId.trim().equals(currentId, ignoreCase = true)
    }

    fun mustClearForAccountMismatch(snapshotStudentId: String, currentStudentId: String): Boolean =
        currentStudentId.isNotBlank() && !belongsToAccount(snapshotStudentId, currentStudentId)
}

/** Keeps startup cache visible through silent auth until the user explicitly opens live portal content. */
object OfflineHomeStartupPolicy {
    fun shouldShowCachedHome(
        hasCachedHome: Boolean,
        userSignedOutManually: Boolean,
        manualLoginInProgress: Boolean,
        userSelectedLivePortal: Boolean = false
    ): Boolean = hasCachedHome && !userSignedOutManually && !manualLoginInProgress &&
        !userSelectedLivePortal

    fun shouldKeepCachedHomeAfterAuthentication(
        hasCachedHome: Boolean,
        cachedHomeWasVisible: Boolean,
        manualLoginInProgress: Boolean,
        portalActionRequested: Boolean,
        userSelectedLivePortal: Boolean = false
    ): Boolean = hasCachedHome && cachedHomeWasVisible && !manualLoginInProgress &&
        !portalActionRequested && !userSelectedLivePortal

    /** Cached Home visibility does not suppress preparation of an authenticated live session. */
    fun shouldStartBackgroundSignIn(
        internetAvailable: Boolean,
        autoSignInAllowed: Boolean,
        isAuthenticated: Boolean,
        challengeRequired: Boolean,
        signInInProgress: Boolean
    ): Boolean = internetAvailable && autoSignInAllowed && !isAuthenticated &&
        !challengeRequired && !signInInProgress

    fun isConnectivityFailure(message: String): Boolean {
        val lower = message.lowercase()
        return listOf("internet", "network", "timeout", "timed out", "connection", "unreachable")
            .any { lower.contains(it) }
    }
}

class OfflineHomeCacheRepository(private val storage: OfflineHomeSnapshotStorage) {

    /** Loads only a cache belonging to the remembered account; mismatched data is destroyed. */
    fun loadForAccount(currentStudentId: String): OfflineHomeSnapshot? {
        val snapshot = storage.load() ?: return null
        if (OfflineHomeAccountPolicy.mustClearForAccountMismatch(snapshot.studentId, currentStudentId)) {
            storage.clear()
            return null
        }
        return snapshot
    }

    fun clear() = storage.clear()
}
