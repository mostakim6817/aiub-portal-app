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
