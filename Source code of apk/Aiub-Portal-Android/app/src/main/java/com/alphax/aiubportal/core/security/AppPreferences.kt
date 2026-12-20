package com.alphax.aiubportal.core.security

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local-only AES256 encrypted storage for student credentials, app preferences,
 * Portal+ enhancement module toggles, and persistent notice read/cleared state.
 */
class AppPreferences(context: Context) {

    companion object {
        val PORTAL_PLUS_MODULES = listOf(
            "generalUI",
            "offeredFilters",
            "registration",
            "dropApplication",
            "courseAndResults",
            "gradeReport",
            "examRoutine",
            "curriculum",
            "financials",
            "paymentHistory",
            "profile"
        )
    }

    private val storage: SharedPreferences = try {
        val masterKey = MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC)
        EncryptedSharedPreferences.create(
            "aiub_secure",
            masterKey,
            context,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
    } catch (_: Throwable) {
        context.getSharedPreferences("aiub_secure_fallback", Context.MODE_PRIVATE)
    }

    init {
        if (!storage.getBoolean("v153ThemeMigrated", false)) {
            val savedTheme = storage.getString("themeMode", null)
            val legacyWebDark = storage.getBoolean("webDark", false)
            val editor = storage.edit().putBoolean("v153ThemeMigrated", true)
            if (savedTheme == null || (savedTheme == "auto" && !legacyWebDark)) {
                editor.putString("themeMode", "dark")
            }
            editor.apply()
        }
    }

    var savedUserId: String
        get() = storage.getString("username", "").orEmpty()
        set(value) = storage.edit().putString("username", value).apply()

    var savedPassword: String
        get() = storage.getString("password", "").orEmpty()
        set(value) = storage.edit().putString("password", value).apply()

    var hasSavedLogin: Boolean
        get() = storage.getBoolean("credentialsSaved", false)
        set(value) = storage.edit().putBoolean("credentialsSaved", value).apply()

    var themeMode: String
        get() = storage.getString("themeMode", "dark") ?: "dark"
        set(value) = storage.edit().putString("themeMode", value).apply()

    var autoSolveCaptcha: Boolean
        get() = storage.getBoolean("captchaSolver", true)
        set(value) = storage.edit().putBoolean("captchaSolver", value).apply()

    var hapticsEnabled: Boolean
        get() = storage.getBoolean("haptics", true)
        set(value) = storage.edit().putBoolean("haptics", value).apply()

    var animationsEnabled: Boolean
        get() = storage.getBoolean("animations", true)
        set(value) = storage.edit().putBoolean("animations", value).apply()

    var autoSignIn: Boolean
        get() = storage.getBoolean("autoLogin", true)
        set(value) = storage.edit().putBoolean("autoLogin", value).apply()

    var downloadAlerts: Boolean
        get() = storage.getBoolean("notifDownloads", true)
        set(value) = storage.edit().putBoolean("notifDownloads", value).apply()

    var captchaAttemptLimit: Int
        get() = storage.getInt("maxCaptchaRetries", 30)
        set(value) = storage.edit().putInt("maxCaptchaRetries", value).apply()

    var portalPlusActive: Boolean
        get() = storage.getBoolean("aiubPlusEnabled", true)
        set(value) = storage.edit().putBoolean("aiubPlusEnabled", value).apply()

    var registrationHelperEnabled: Boolean
        get() = storage.getBoolean("registrationHelperEnabled", false)
        set(value) = storage.edit().putBoolean("registrationHelperEnabled", value).apply()

    var registrationHelperConfigJson: String
        get() = storage.getString("registrationHelperConfigJson", "").orEmpty()
        set(value) = storage.edit().putString("registrationHelperConfigJson", value).apply()

    var cachedProfileStudentId: String
        get() = storage.getString("cachedProfileStudentId", "").orEmpty()
        private set(value) = storage.edit().putString("cachedProfileStudentId", value).apply()

    var cachedProfileFullName: String
        get() = storage.getString("cachedProfileFullName", "").orEmpty()
        private set(value) = storage.edit().putString("cachedProfileFullName", value).apply()

    var cachedProfileAvatarJpegBase64: String
        get() = storage.getString("cachedProfileAvatarJpegBase64", "").orEmpty()
        private set(value) = storage.edit().putString("cachedProfileAvatarJpegBase64", value).apply()

    var lastPortalStudentId: String
        get() = storage.getString("lastPortalStudentId", "").orEmpty()
        set(value) = storage.edit().putString("lastPortalStudentId", value.trim()).apply()

    var pendingCachedHomeStudentId: String
        get() = storage.getString("pendingCachedHomeStudentId", "").orEmpty()
        set(value) = storage.edit().putString("pendingCachedHomeStudentId", value.trim()).apply()

    fun saveCachedProfile(studentId: String, fullName: String, avatarJpegBase64: String?) {
        storage.edit()
            .putString("cachedProfileStudentId", studentId.trim())
            .putString("cachedProfileFullName", fullName.trim())
            .putString("cachedProfileAvatarJpegBase64", avatarJpegBase64.orEmpty())
            .putString("lastPortalStudentId", studentId.trim())
            .apply()
    }

    fun clearCachedProfile() {
        storage.edit()
            .remove("cachedProfileStudentId")
            .remove("cachedProfileFullName")
            .remove("cachedProfileAvatarJpegBase64")
            .remove("lastPortalStudentId")
            .remove("pendingCachedHomeStudentId")
            .apply()
    }

    fun readModuleToggles(): Map<String, Boolean> {
        val raw = storage.getString("aiubPlusFeaturesJson", "{}") ?: "{}"
        val parsed = runCatching { JSONObject(raw) }.getOrElse { JSONObject() }
        val result = LinkedHashMap<String, Boolean>(PORTAL_PLUS_MODULES.size)
        for (id in PORTAL_PLUS_MODULES) {
            result[id] = if (parsed.has(id)) parsed.optBoolean(id, true) else true
        }
        return result
    }

    fun writeModuleToggles(toggles: Map<String, Boolean>) {
        val obj = JSONObject()
        for (id in PORTAL_PLUS_MODULES) {
            obj.put(id, toggles[id] ?: true)
        }
        storage.edit().putString("aiubPlusFeaturesJson", obj.toString()).apply()
    }

    fun exportExtensionConfigJson(): String {
        val featureObj = JSONObject()
        val current = readModuleToggles()
        for (id in PORTAL_PLUS_MODULES) {
            featureObj.put(id, current[id] ?: true)
        }
        return JSONObject().apply {
            put("extensionEnabled", portalPlusActive)
            put("featureToggles", featureObj)
        }.toString()
    }

    fun importExtensionConfigJson(rawJson: String) {
        try {
            val obj = JSONObject(rawJson)
            if (obj.has("extensionEnabled")) {
                portalPlusActive = obj.optBoolean("extensionEnabled", true)
            }
            val featureObj = obj.optJSONObject("featureToggles") ?: return
            val merged = readModuleToggles().toMutableMap()
            for (id in PORTAL_PLUS_MODULES) {
                if (featureObj.has(id)) merged[id] = featureObj.optBoolean(id, true)
            }
            writeModuleToggles(merged)
        } catch (_: Throwable) { }
    }

    var noticeStateRawJson: String
        get() = storage.getString("aiubNoticeStateJson", "{\"readIds\":[],\"clearedIds\":[]}")
            ?: "{\"readIds\":[],\"clearedIds\":[]}"
        set(value) = storage.edit().putString("aiubNoticeStateJson", value).apply()

    fun normalizeNoticeUrl(rawUrl: String): String {
        return try {
            val uri = Uri.parse(rawUrl)
            val host = (uri.host ?: "").lowercase().removePrefix("www.")
            val path = (uri.path ?: "").trimEnd('/').lowercase()
            if (host.isNotEmpty()) "https://$host$path" else rawUrl.trim()
        } catch (_: Throwable) {
            rawUrl.trim()
        }
    }

    fun loadNoticeStateSets(): Pair<MutableSet<String>, MutableSet<String>> {
        val read = LinkedHashSet<String>()
        val cleared = LinkedHashSet<String>()
        try {
            val obj = JSONObject(noticeStateRawJson)
            obj.optJSONArray("readIds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotEmpty()) read.add(if (v.startsWith("http")) normalizeNoticeUrl(v) else v)
                }
            }
            obj.optJSONArray("clearedIds")?.let { arr ->
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i)
                    if (v.isNotEmpty()) cleared.add(if (v.startsWith("http")) normalizeNoticeUrl(v) else v)
                }
            }
        } catch (_: Throwable) { }
        return read to cleared
    }

    fun persistNoticeStateSets(readIds: Set<String>, clearedIds: Set<String>) {
        val json = JSONObject().apply {
            put("readIds", JSONArray(readIds.toList().takeLast(350)))
            put("clearedIds", JSONArray(clearedIds.toList().takeLast(350)))
        }
        noticeStateRawJson = json.toString()
    }

    fun recordNoticeAsRead(rawUrl: String) {
        val canonical = normalizeNoticeUrl(rawUrl)
        if (canonical.isBlank() || canonical == "https://aiub.edu/category/notices") return
        val (read, cleared) = loadNoticeStateSets()
        if (read.add(canonical)) {
            persistNoticeStateSets(read, cleared)
        }
    }

    fun wipeSavedCredentials() {
        storage.edit()
            .remove("username")
            .remove("password")
            .putBoolean("credentialsSaved", false)
            .apply()
    }
}
