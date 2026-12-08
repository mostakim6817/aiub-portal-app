package com.alphax.aiubportal.core.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineHomeCacheRepositoryTest {

    @Test
    fun matchingAccountKeepsSnapshotAndAccountIdsAreNormalized() {
        val storage = MemorySnapshotStorage(snapshot(studentId = "24-12345-1"))
        val repository = OfflineHomeCacheRepository(storage)

        val loaded = repository.loadForAccount(" 24-12345-1 ")

        assertEquals("24-12345-1", loaded?.studentId)
        assertFalse(storage.cleared)
    }

    @Test
    fun mismatchedAccountClearsSnapshotInsteadOfReturningAnotherStudentsData() {
        val storage = MemorySnapshotStorage(snapshot(studentId = "24-12345-1"))
        val repository = OfflineHomeCacheRepository(storage)

        val loaded = repository.loadForAccount("24-99999-1")

        assertNull(loaded)
        assertTrue(storage.cleared)
        assertNull(storage.value)
    }

    @Test
    fun manualLogoutClearRemovesCachedSnapshot() {
        val storage = MemorySnapshotStorage(snapshot(studentId = "24-12345-1"))
        val repository = OfflineHomeCacheRepository(storage)

        repository.clear()

        assertTrue(storage.cleared)
        assertNull(storage.value)
    }

    @Test
    fun unknownAccountCanReuseLastSnapshotButAnyEnteredDifferentIdRequiresClearing() {
        assertTrue(OfflineHomeAccountPolicy.belongsToAccount("24-12345-1", ""))
        assertFalse(OfflineHomeAccountPolicy.belongsToAccount("24-12345-1", "24-99999-1"))
        assertTrue(OfflineHomeAccountPolicy.mustClearForAccountMismatch("24-12345-1", "24-99999-1"))
    }

    private fun snapshot(studentId: String) = OfflineHomeSnapshot(
        studentId = studentId,
        studentName = "Student",
        avatarJpegBase64 = null,
        lastSyncedAtMillis = 1L,
        weeklySchedule = emptyList(),
        datedSchedule = emptyList()
    )

    private class MemorySnapshotStorage(initial: OfflineHomeSnapshot?) : OfflineHomeSnapshotStorage {
        var value: OfflineHomeSnapshot? = initial
        var cleared = false
            private set

        override fun load(): OfflineHomeSnapshot? = value
        override fun save(snapshot: OfflineHomeSnapshot) {
            value = snapshot
        }
        override fun clear() {
            value = null
            cleared = true
        }
    }
}
