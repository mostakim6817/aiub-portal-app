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
import java.security.InvalidKeyException
import java.security.KeyStore
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Small, encrypted, app-private cache for the last successfully authenticated home snapshot. */
class OfflineHomeCacheStore(context: Context) : OfflineHomeSnapshotStorage {

    private val appContext = context.applicationContext
    private val cacheFile = File(appContext.noBackupFilesDir, CACHE_FILE_NAME)
    private val atomicCacheFile = AtomicFile(cacheFile)

    @Synchronized
    override fun load(): OfflineHomeSnapshot? {
        val backupFile = File(cacheFile.path + ".bak")
        if (!cacheFile.exists() && !backupFile.exists()) return null
        return try {
            val recoverableFile = if (backupFile.isFile) backupFile else cacheFile
            require(recoverableFile.length() in MIN_ENVELOPE_BYTES.toLong()..MAX_CACHE_BYTES.toLong()) {
                "Invalid offline cache size"
            }
            val bytes = atomicCacheFile.openRead().use { it.readBytes() }
            require(bytes.size in MIN_ENVELOPE_BYTES..MAX_CACHE_BYTES) { "Invalid offline cache size" }
            val input = DataInputStream(ByteArrayInputStream(bytes))
            require(input.readInt() == ENVELOPE_MAGIC) { "Unsupported offline cache format" }
            val ivLength = input.readUnsignedByte()
            require(ivLength in MIN_IV_BYTES..MAX_IV_BYTES) { "Invalid encryption nonce" }
            val iv = ByteArray(ivLength)
            input.readFully(iv)
            val encrypted = input.readBytes()
            require(encrypted.isNotEmpty()) { "Empty encrypted cache" }

            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            decodeSnapshot(cipher.doFinal(encrypted).toString(Charsets.UTF_8))
        } catch (_: KeyPermanentlyInvalidatedException) {
            discardCache()
            deleteKey()
            null
        } catch (_: InvalidKeyException) {
            discardCache()
            deleteKey()
            null
        } catch (_: AEADBadTagException) {
            discardCache()
            null
        } catch (_: IllegalArgumentException) {
            discardCache()
            null
        } catch (_: JSONException) {
            discardCache()
            null
        } catch (_: EOFException) {
            discardCache()
            null
        } catch (_: Exception) {
            // A transient file or keystore failure must not destroy the last good cached Home.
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
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val encrypted = cipher.doFinal(plaintext)
        val iv = cipher.iv
        val envelope = ByteArrayOutputStream().use { bytes ->
            DataOutputStream(bytes).use { output ->
                output.writeInt(ENVELOPE_MAGIC)
                output.writeByte(iv.size)
                output.write(iv)
                output.write(encrypted)
                output.flush()
            }
            bytes.toByteArray()
        }
        require(envelope.size <= MAX_CACHE_BYTES) { "Offline snapshot is too large" }

        cacheFile.parentFile?.mkdirs()
        val stream = atomicCacheFile.startWrite()
        try {
            stream.write(envelope)
            stream.fd.sync()
            atomicCacheFile.finishWrite(stream)
        } catch (error: Throwable) {
            atomicCacheFile.failWrite(stream)
            throw error
        }
    }

    @Synchronized
    override fun clear() {
        atomicCacheFile.delete()
        File(cacheFile.parentFile, "$CACHE_FILE_NAME.tmp").delete()
        deleteKey()
    }

    private fun discardCache() {
        runCatching { atomicCacheFile.delete() }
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
            result += CourseScheduleItem(name, start, end, item.optString("room").trim())
        }
        return result
    }

    private companion object {
        const val CACHE_FILE_NAME = "offline_home_v1.enc"
        const val KEY_ALIAS = "aiub_offline_home_cache_v1"
        const val ANDROID_KEY_STORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val ENVELOPE_MAGIC = 0x41504331 // APC1
        const val GCM_TAG_BITS = 128
        const val MIN_IV_BYTES = 12
        const val MAX_IV_BYTES = 16
        const val MIN_ENVELOPE_BYTES = 4 + 1 + MIN_IV_BYTES + 16
        const val MAX_CACHE_BYTES = 2 * 1024 * 1024
        const val MAX_AVATAR_BASE64_CHARS = 512 * 1024
        const val MAX_WEEKLY_DAYS = 7
        const val MAX_DATED_DAYS = 32
        const val SCHEMA_VERSION = 1
    }
}
