package com.alphax.aiubportal.core.offline

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.util.Arrays
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** An encrypted cache archive bound to the account that produced it. */
data class CachedHomeArchive(
    val studentId: String,
    val savedAtMillis: Long,
    val archiveBytes: ByteArray
)

/**
 * Stores active and staged Home snapshots encrypted with an Android Keystore AES-GCM key.
 * A background refresh writes only to the staged slot. Offline Home changes to that copy
 * only after the user presses Load, even if the process is restarted in the meantime.
 */
class OfflineHomeCacheStore(context: Context) {
    private val cacheDirectory = context.filesDir
    private val activeCacheFile = File(cacheDirectory, ACTIVE_CACHE_FILE_NAME)
    private val pendingCacheFile = File(cacheDirectory, PENDING_CACHE_FILE_NAME)
    private val activePortalPageFile = File(cacheDirectory, ACTIVE_PORTAL_PAGE_FILE_NAME)
    private val pendingPortalPageFile = File(cacheDirectory, PENDING_PORTAL_PAGE_FILE_NAME)

    @Synchronized
    fun loadPortalPageForAccount(studentId: String): CachedHomeArchive? =
        loadFromFile(activePortalPageFile, studentId)

    @Synchronized
    fun loadPendingPortalPageForAccount(studentId: String): CachedHomeArchive? =
        loadFromFile(pendingPortalPageFile, studentId)

    @Synchronized
    fun savePendingPortalPageForAccount(
        studentId: String,
        archiveBytes: ByteArray,
        savedAtMillis: Long = System.currentTimeMillis()
    ) {
        saveToFile(pendingPortalPageFile, studentId, archiveBytes, savedAtMillis)
    }

    /** Promotes a captured copy of the actual portal page when the user explicitly chooses Load. */
    @Synchronized
    fun applyPendingPortalPageForAccount(studentId: String): CachedHomeArchive? {
        val pending = loadFromFile(pendingPortalPageFile, studentId) ?: return null
        saveToFile(activePortalPageFile, pending.studentId, pending.archiveBytes, pending.savedAtMillis)
        pendingPortalPageFile.delete()
        File(cacheDirectory, "$PENDING_PORTAL_PAGE_FILE_NAME.tmp").delete()
        return pending
    }

    @Synchronized
    fun loadForAccount(studentId: String): CachedHomeArchive? = loadFromFile(activeCacheFile, studentId)

    @Synchronized
    fun loadPendingForAccount(studentId: String): CachedHomeArchive? = loadFromFile(pendingCacheFile, studentId)

    @Synchronized
    fun saveForAccount(studentId: String, archiveBytes: ByteArray, savedAtMillis: Long = System.currentTimeMillis()) {
        saveToFile(activeCacheFile, studentId, archiveBytes, savedAtMillis)
    }

    @Synchronized
    fun savePendingForAccount(studentId: String, archiveBytes: ByteArray, savedAtMillis: Long = System.currentTimeMillis()) {
        saveToFile(pendingCacheFile, studentId, archiveBytes, savedAtMillis)
    }

    /** Promotes the staged refresh to the active offline copy and returns the promoted archive. */
    @Synchronized
    fun applyPendingForAccount(studentId: String): CachedHomeArchive? {
        val pending = loadFromFile(pendingCacheFile, studentId) ?: return null
        saveToFile(activeCacheFile, pending.studentId, pending.archiveBytes, pending.savedAtMillis)
        pendingCacheFile.delete()
        File(cacheDirectory, "$PENDING_CACHE_FILE_NAME.tmp").delete()
        return pending
    }

    @Synchronized
    fun clearPending() {
        pendingCacheFile.delete()
        pendingPortalPageFile.delete()
        File(cacheDirectory, "$PENDING_CACHE_FILE_NAME.tmp").delete()
        File(cacheDirectory, "$PENDING_PORTAL_PAGE_FILE_NAME.tmp").delete()
    }

    @Synchronized
    fun clear() {
        activeCacheFile.delete()
        activePortalPageFile.delete()
        clearPending()
        File(cacheDirectory, "$ACTIVE_CACHE_FILE_NAME.tmp").delete()
        File(cacheDirectory, "$ACTIVE_PORTAL_PAGE_FILE_NAME.tmp").delete()
    }

    private fun loadFromFile(file: File, studentId: String): CachedHomeArchive? {
        val requestedId = studentId.trim()
        if (requestedId.isEmpty() || !file.isFile) return null

        return runCatching {
            FileInputStream(file).use { fileInput ->
                DataInputStream(fileInput).use { input ->
                    val magic = ByteArray(FILE_MAGIC.size)
                    input.readFully(magic)
                    if (!magic.contentEquals(FILE_MAGIC)) throw IOException("Unknown offline Home cache format")
                    val ivSize = input.readInt()
                    if (ivSize !in 12..16) throw IOException("Invalid offline Home cache IV")
                    val iv = ByteArray(ivSize)
                    input.readFully(iv)
                    val encrypted = input.readBytes()
                    if (encrypted.size !in (16..MAX_ARCHIVE_BYTES + MAX_METADATA_BYTES)) {
                        throw IOException("Invalid offline Home cache size")
                    }

                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
                    cipher.updateAAD(FILE_MAGIC)
                    val clearText = cipher.doFinal(encrypted)
                    DataInputStream(ByteArrayInputStream(clearText)).use { payload ->
                        val cachedId = payload.readUTF().trim()
                        val savedAt = payload.readLong()
                        val archiveSize = payload.readInt()
                        if (archiveSize !in 1..MAX_ARCHIVE_BYTES || archiveSize > payload.available()) {
                            throw IOException("Invalid cached Home archive payload")
                        }
                        val bytes = ByteArray(archiveSize)
                        payload.readFully(bytes)
                        if (!cachedId.equals(requestedId, ignoreCase = true)) return null
                        CachedHomeArchive(cachedId, savedAt, bytes)
                    }
                }
            }
        }.getOrNull()
    }

    private fun saveToFile(file: File, studentId: String, archiveBytes: ByteArray, savedAtMillis: Long) {
        val normalizedId = studentId.trim()
        require(normalizedId.isNotEmpty()) { "A student ID is required to save Home cache" }
        require(archiveBytes.isNotEmpty() && archiveBytes.size <= MAX_ARCHIVE_BYTES) {
            "The Home archive is empty or too large"
        }

        val clearText = ByteArrayOutputStream(archiveBytes.size + MAX_METADATA_BYTES).use { buffer ->
            DataOutputStream(buffer).use { output ->
                output.writeUTF(normalizedId)
                output.writeLong(savedAtMillis)
                output.writeInt(archiveBytes.size)
                output.write(archiveBytes)
            }
            buffer.toByteArray()
        }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        cipher.updateAAD(FILE_MAGIC)
        val encrypted = cipher.doFinal(clearText)
        val temporary = File(file.parentFile, "${file.name}.tmp")
        try {
            FileOutputStream(temporary).use { fileOutput ->
                DataOutputStream(fileOutput).use { output ->
                    output.write(FILE_MAGIC)
                    output.writeInt(cipher.iv.size)
                    output.write(cipher.iv)
                    output.write(encrypted)
                    output.flush()
                    fileOutput.fd.sync()
                }
            }
            try {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                java.nio.file.Files.move(
                    temporary.toPath(),
                    file.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING
                )
            }
        } finally {
            temporary.delete()
            Arrays.fill(clearText, 0)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE).run {
            init(
                KeyGenParameterSpec.Builder(
                    KEY_ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
                )
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setRandomizedEncryptionRequired(true)
                    .build()
            )
            generateKey()
        }
    }

    private companion object {
        const val ACTIVE_CACHE_FILE_NAME = "offline_home_active.enc"
        const val PENDING_CACHE_FILE_NAME = "offline_home_pending.enc"
        const val ACTIVE_PORTAL_PAGE_FILE_NAME = "offline_portal_home_active.enc"
        const val PENDING_PORTAL_PAGE_FILE_NAME = "offline_portal_home_pending.enc"
        const val KEY_ALIAS = "aiub_offline_home_archive_v1"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val MAX_ARCHIVE_BYTES = 24 * 1024 * 1024
        const val MAX_METADATA_BYTES = 64 * 1024
        val FILE_MAGIC = "AIUBHOME1".toByteArray(Charsets.US_ASCII)
    }
}
