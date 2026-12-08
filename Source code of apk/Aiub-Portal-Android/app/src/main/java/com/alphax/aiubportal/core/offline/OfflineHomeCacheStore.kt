package com.alphax.aiubportal.core.offline

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileNotFoundException
import java.io.FilterOutputStream
import java.io.OutputStream
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.CipherOutputStream
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypted, app-private cache for the last authenticated Home snapshot and full rendered page. */
class OfflineHomeCacheStore(context: Context) : OfflineHomeSnapshotStorage {

    private val appContext = context.applicationContext
    private val cacheFile = File(appContext.noBackupFilesDir, CACHE_FILE_NAME)
    private val atomicCacheFile = AtomicFile(cacheFile)
    private val archiveFile = File(appContext.noBackupFilesDir, ARCHIVE_FILE_NAME)
    private val atomicArchiveFile = AtomicFile(archiveFile)

    @Synchronized
    override fun load(): OfflineHomeSnapshot? {
        if (!hasAtomicFile(cacheFile)) return null
        return try {
            val plaintext = readEncryptedFile(atomicCacheFile, cacheFile, MAX_CACHE_BYTES)
            decodeSnapshot(plaintext.toString(Charsets.UTF_8))
        } catch (_: KeyPermanentlyInvalidatedException) {
            discardAllCacheFiles()
            deleteKey()
            null
        } catch (_: InvalidKeyException) {
            discardAllCacheFiles()
            deleteKey()
            null
        } catch (_: AEADBadTagException) {
            discardAllCacheFiles()
            null
        } catch (_: IllegalArgumentException) {
            discardAllCacheFiles()
            null
        } catch (_: JSONException) {
            discardAllCacheFiles()
            null
        } catch (_: EOFException) {
            discardAllCacheFiles()
            null
        } catch (_: Exception) {
            // Transient disk or Keystore failures must not destroy the last good snapshot/archive.
            null
        }
    }

    @Synchronized
    override fun save(snapshot: OfflineHomeSnapshot) {
        require(snapshot.studentId.isNotBlank()) { "Cannot cache a snapshot without an account ID" }
        require(snapshot.weeklySchedule.size <= MAX_WEEKLY_DAYS) { "Too many weekly schedule rows" }
        require(snapshot.datedSchedule.size <= MAX_DATED_DAYS) { "Too many dated schedule rows" }
        require(snapshot.avatarJpegBase64.orEmpty().length <= MAX_AVATAR_BASE64_CHARS) { "Avatar cache is too large" }

        val plaintext = encodeSnapshot(snapshot).toByteArray(Charsets.UTF_8)
        val envelope = encryptEnvelope(plaintext)
        require(envelope.size <= MAX_CACHE_BYTES) { "Offline snapshot is too large" }
        writeAtomically(atomicCacheFile, cacheFile, envelope)
    }

    /** Stores the exact rendered Home document from WebView as an encrypted MHTML archive. */
    @Synchronized
    fun savePageArchive(
        studentId: String,
        archiveBytes: ByteArray,
        savedAtMillis: Long = System.currentTimeMillis()
    ) {
        val plaintext = OfflineHomePageArchiveCodec.encode(
            CachedHomePageArchive(studentId, savedAtMillis, archiveBytes)
        )
        val envelope = encryptEnvelope(plaintext)
        require(envelope.size <= MAX_HOME_ARCHIVE_ENVELOPE_BYTES) { "Encrypted Home archive is too large" }
        writeAtomically(atomicArchiveFile, archiveFile, envelope)
    }

    /** Streams a WebView archive into the encrypted cache to avoid holding several 24 MB copies. */
    @Synchronized
    fun savePageArchive(studentId: String, sourceFile: File, savedAtMillis: Long = System.currentTimeMillis()) {
        val accountId = studentId.trim()
        val archiveSize = sourceFile.length()
        require(sourceFile.isFile && archiveSize in 1L..OfflineHomePageArchiveCodec.MAX_ARCHIVE_BYTES.toLong()) {
            "Home archive is missing, empty, or too large"
        }
        require(accountId.isNotEmpty()) { "Cannot cache a Home archive without an account ID" }
        require(accountId.length <= OfflineHomePageArchiveCodec.MAX_ACCOUNT_ID_CHARS) {
            "Home archive account ID is too long"
        }

        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        }
        val iv = cipher.iv
        require(iv.size in MIN_IV_BYTES..MAX_IV_BYTES) { "Invalid encryption nonce" }
        archiveFile.parentFile?.mkdirs()
        val stream = atomicArchiveFile.startWrite()
        try {
            DataOutputStream(stream).apply {
                writeInt(ENVELOPE_MAGIC)
                writeByte(iv.size)
                write(iv)
                flush()
            }
            DataOutputStream(CipherOutputStream(NonClosingOutputStream(stream), cipher)).use { output ->
                OfflineHomePageArchiveCodec.writePayloadHeader(output, accountId, savedAtMillis, archiveSize.toInt())
                val copied = sourceFile.inputStream().use { input -> input.copyTo(output) }
                require(copied == archiveSize) { "Home archive changed while it was being cached" }
            }
            stream.fd.sync()
            atomicArchiveFile.finishWrite(stream)
        } catch (error: Throwable) {
            atomicArchiveFile.failWrite(stream)
            throw error
        }
    }

    /** Returns an archive only when it belongs to the account whose snapshot was validated. */
    @Synchronized
    fun loadPageArchiveForAccount(studentId: String): CachedHomePageArchive? {
        val accountId = studentId.trim()
        if (accountId.isEmpty()) return null
        return loadPageArchiveInternal(accountId)
    }

    /** Used only when there is no remembered ID or snapshot to compare against. */
    @Synchronized
    fun loadPageArchive(): CachedHomePageArchive? = loadPageArchiveInternal(expectedStudentId = null)

    private fun loadPageArchiveInternal(expectedStudentId: String?): CachedHomePageArchive? {
        if (!hasAtomicFile(archiveFile)) return null
        return try {
            val plaintext = readEncryptedFile(
                atomicArchiveFile,
                archiveFile,
                MAX_HOME_ARCHIVE_ENVELOPE_BYTES
            )
            OfflineHomePageArchiveCodec.decode(plaintext, expectedStudentId)
        } catch (_: KeyPermanentlyInvalidatedException) {
            discardAllCacheFiles()
            deleteKey()
            null
        } catch (_: InvalidKeyException) {
            discardAllCacheFiles()
            deleteKey()
            null
        } catch (_: AEADBadTagException) {
            discardArchiveFile()
            null
        } catch (_: IllegalArgumentException) {
            discardArchiveFile()
            null
        } catch (_: EOFException) {
            discardArchiveFile()
            null
        } catch (_: Exception) {
            // Preserve the encrypted file if the filesystem or Keystore is temporarily unavailable.
            null
        }
    }

    @Synchronized
    override fun clear() {
        discardAllCacheFiles()
        deleteKey()
    }

    private fun readEncryptedFile(atomicFile: AtomicFile, baseFile: File, maxSize: Int): ByteArray {
        val backupFile = File(baseFile.path + ".bak")
        if (!baseFile.exists() && !backupFile.exists()) throw FileNotFoundException(baseFile.path)
        val recoverableFile = if (backupFile.isFile) backupFile else baseFile
        require(recoverableFile.length() in MIN_ENVELOPE_BYTES.toLong()..maxSize.toLong()) {
            "Invalid encrypted cache size"
        }

        val envelope = atomicFile.openRead().use { it.readBytes() }
        require(envelope.size in MIN_ENVELOPE_BYTES..maxSize) { "Invalid encrypted cache size" }
        val input = DataInputStream(ByteArrayInputStream(envelope))
        require(input.readInt() == ENVELOPE_MAGIC) { "Unsupported encrypted cache format" }
        val ivLength = input.readUnsignedByte()
        require(ivLength in MIN_IV_BYTES..MAX_IV_BYTES) { "Invalid encryption nonce" }
        val iv = ByteArray(ivLength)
        input.readFully(iv)
        val encrypted = input.readBytes()
        require(encrypted.isNotEmpty()) { "Empty encrypted cache" }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
        return cipher.doFinal(encrypted)
    }

    private fun encryptEnvelope(plaintext: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plaintext)
        val iv = cipher.iv
        require(iv.size in MIN_IV_BYTES..MAX_IV_BYTES) { "Invalid encryption nonce" }
        return ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(ENVELOPE_MAGIC)
                output.writeByte(iv.size)
                output.write(iv)
                output.write(encrypted)
            }
            bytes.toByteArray()
        }
    }

    private fun writeAtomically(atomicFile: AtomicFile, baseFile: File, contents: ByteArray) {
        baseFile.parentFile?.mkdirs()
        val stream = atomicFile.startWrite()
        try {
            stream.write(contents)
            stream.fd.sync()
            atomicFile.finishWrite(stream)
        } catch (error: Throwable) {
            atomicFile.failWrite(stream)
            throw error
        }
    }

    private class NonClosingOutputStream(output: OutputStream) : FilterOutputStream(output) {
        override fun close() {
            flush()
        }
    }

    private fun hasAtomicFile(baseFile: File): Boolean =
        baseFile.isFile || File(baseFile.path + ".bak").isFile

    private fun discardAllCacheFiles() {
        runCatching { atomicCacheFile.delete() }
        runCatching { atomicArchiveFile.delete() }
        runCatching { File(cacheFile.path + ".tmp").delete() }
        runCatching { File(archiveFile.path + ".tmp").delete() }
    }

    private fun discardArchiveFile() {
        runCatching { atomicArchiveFile.delete() }
        runCatching { File(archiveFile.path + ".tmp").delete() }
    }

    private fun deleteKey() {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
            if (keyStore.containsAlias(KEY_ALIAS)) keyStore.deleteEntry(KEY_ALIAS)
        }
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEY_STORE).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEY_STORE)
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setKeySize(256)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build()
        )
        return generator.generateKey()
    }

    private fun encodeSnapshot(snapshot: OfflineHomeSnapshot): String = JSONObject().apply {
        put("schemaVersion", SCHEMA_VERSION)
        put("studentId", snapshot.studentId)
        put("studentName", snapshot.studentName)
        put("avatarJpegBase64", snapshot.avatarJpegBase64 ?: JSONObject.NULL)
        put("lastSyncedAtMillis", snapshot.lastSyncedAtMillis)
        put("weeklySchedule", JSONArray().apply {
            snapshot.weeklySchedule.forEach { day ->
                put(JSONObject().apply {
                    put("isoDayOfWeek", day.isoDayOfWeek)
                    put("classes", encodeClasses(day.classes))
                })
            }
        })
        put("datedSchedule", JSONArray().apply {
            snapshot.datedSchedule.forEach { day ->
                put(JSONObject().apply {
                    put("epochDay", day.epochDay)
                    put("classes", encodeClasses(day.classes))
                })
            }
        })
    }.toString()

    private fun encodeClasses(classes: List<CourseScheduleItem>) = JSONArray().apply {
        classes.forEach { item ->
            put(JSONObject().apply {
                put("courseName", item.courseName)
                put("startMinute", item.startMinute)
                put("endMinute", item.endMinute)
                put("room", item.room)
                put("href", item.href)
                put("timeLabel", item.timeLabel)
            })
        }
    }

    private fun decodeSnapshot(raw: String): OfflineHomeSnapshot {
        val json = JSONObject(raw)
        require(json.optInt("schemaVersion") == SCHEMA_VERSION) { "Unsupported offline snapshot version" }
        val studentId = json.optString("studentId").trim()
        require(studentId.isNotEmpty()) { "Missing cached account ID" }
        val avatar = json.opt("avatarJpegBase64")
            ?.takeUnless { it == JSONObject.NULL }
            ?.toString()
            ?.takeIf { it.isNotBlank() }

        val weekly = mutableListOf<WeeklyClassSchedule>()
        val weeklyJson = json.optJSONArray("weeklySchedule") ?: JSONArray()
        for (index in 0 until weeklyJson.length()) {
            val day = weeklyJson.optJSONObject(index) ?: continue
            val isoDay = day.optInt("isoDayOfWeek", 0)
            if (isoDay in 1..7) weekly += WeeklyClassSchedule(isoDay, decodeClasses(day.optJSONArray("classes")))
        }

        val dated = mutableListOf<DatedClassSchedule>()
        val datedJson = json.optJSONArray("datedSchedule") ?: JSONArray()
        for (index in 0 until datedJson.length()) {
            val day = datedJson.optJSONObject(index) ?: continue
            if (!day.has("epochDay")) continue
            dated += DatedClassSchedule(day.optLong("epochDay"), decodeClasses(day.optJSONArray("classes")))
        }

        return OfflineHomeSnapshot(
            studentId = studentId,
            studentName = json.optString("studentName", "Student").ifBlank { "Student" },
            avatarJpegBase64 = avatar,
            lastSyncedAtMillis = json.optLong("lastSyncedAtMillis", 0L),
            weeklySchedule = weekly,
            datedSchedule = dated
        )
    }

    private fun decodeClasses(array: JSONArray?): List<CourseScheduleItem> {
        if (array == null) return emptyList()
        val result = mutableListOf<CourseScheduleItem>()
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index) ?: continue
            val name = item.optString("courseName").trim()
            val start = item.optInt("startMinute", -1)
            val end = item.optInt("endMinute", -1)
            if (name.isEmpty() || start !in 0..1439 || end !in 1..1440 || end <= start) continue
            result += CourseScheduleItem(
                courseName = name,
                startMinute = start,
                endMinute = end,
                room = item.optString("room").trim(),
                href = item.optString("href").trim(),
                timeLabel = item.optString("timeLabel").trim()
            )
        }
        return result
    }

    private companion object {
        const val CACHE_FILE_NAME = "offline_home_v1.enc"
        const val ARCHIVE_FILE_NAME = "offline_home_page_v1.enc"
        const val KEY_ALIAS = "aiub_offline_home_cache_v1"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ENVELOPE_MAGIC = 0x41504331 // APC1
        const val GCM_TAG_BITS = 128
        const val MIN_IV_BYTES = 12
        const val MAX_IV_BYTES = 16
        const val MIN_ENVELOPE_BYTES = 4 + 1 + MIN_IV_BYTES + 16
        const val MAX_CACHE_BYTES = 2 * 1024 * 1024
        const val MAX_HOME_ARCHIVE_ENVELOPE_BYTES = OfflineHomePageArchiveCodec.MAX_ARCHIVE_BYTES + 1_024
        const val MAX_AVATAR_BASE64_CHARS = 512 * 1024
        const val MAX_WEEKLY_DAYS = 7
        const val MAX_DATED_DAYS = 32
        const val SCHEMA_VERSION = 1
    }
}
