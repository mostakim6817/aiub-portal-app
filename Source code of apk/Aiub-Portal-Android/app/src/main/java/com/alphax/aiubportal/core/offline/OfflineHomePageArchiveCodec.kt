package com.alphax.aiubportal.core.offline

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream

/** Plain payload codec used inside the encrypted Home-page archive envelope. */
internal object OfflineHomePageArchiveCodec {
    const val MAX_ARCHIVE_BYTES = 24 * 1024 * 1024
    const val MAX_ACCOUNT_ID_CHARS = 256

    private const val PAYLOAD_MAGIC = 0x41504D31 // APM1

    fun encode(archive: CachedHomePageArchive): ByteArray {
        val accountId = archive.studentId.trim()
        require(accountId.isNotEmpty()) { "Cannot cache a Home archive without an account ID" }
        require(accountId.length <= MAX_ACCOUNT_ID_CHARS) { "Home archive account ID is too long" }
        require(archive.archiveBytes.size in 1..MAX_ARCHIVE_BYTES) { "Home archive is empty or too large" }

        return ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                writePayloadHeader(output, accountId, archive.savedAtMillis, archive.archiveBytes.size)
                output.write(archive.archiveBytes)
            }
            bytes.toByteArray()
        }
    }

    fun writePayloadHeader(output: DataOutputStream, studentId: String, savedAtMillis: Long, archiveSize: Int) {
        val accountId = studentId.trim()
        require(accountId.isNotEmpty()) { "Cannot cache a Home archive without an account ID" }
        require(accountId.length <= MAX_ACCOUNT_ID_CHARS) { "Home archive account ID is too long" }
        require(archiveSize in 1..MAX_ARCHIVE_BYTES) { "Home archive is empty or too large" }
        output.writeInt(PAYLOAD_MAGIC)
        output.writeUTF(accountId)
        output.writeLong(savedAtMillis)
        output.writeInt(archiveSize)
    }

    /** If expectedStudentId is supplied, archives from a different account are rejected. */
    fun decode(payload: ByteArray, expectedStudentId: String? = null): CachedHomePageArchive {
        val expectedAccountId = expectedStudentId?.trim()?.takeIf { it.isNotEmpty() }
        val input = DataInputStream(ByteArrayInputStream(payload))
        require(input.readInt() == PAYLOAD_MAGIC) { "Unsupported Home archive format" }
        val accountId = input.readUTF().trim()
        val savedAtMillis = input.readLong()
        val payloadSize = input.readInt()
        require(accountId.isNotEmpty()) { "Missing Home archive account ID" }
        require(accountId.length <= MAX_ACCOUNT_ID_CHARS) { "Home archive account ID is too long" }
        if (expectedAccountId != null) {
            require(accountId.equals(expectedAccountId, ignoreCase = true)) { "Home archive account mismatch" }
        }
        require(payloadSize in 1..MAX_ARCHIVE_BYTES) { "Invalid Home archive size" }
        val archiveBytes = ByteArray(payloadSize)
        input.readFully(archiveBytes)
        require(input.available() == 0) { "Unexpected trailing Home archive data" }
        return CachedHomePageArchive(accountId, savedAtMillis, archiveBytes)
    }
}
