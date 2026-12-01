package com.alphax.aiubportal.core.model

import android.graphics.Bitmap
import com.alphax.aiubportal.core.security.AppPreferences

sealed interface PortalAuthState {
    data object Idle : PortalAuthState
    data class Busy(val statusText: String) : PortalAuthState
    data class ChallengeRequired(val captchaBitmap: Bitmap, val attemptCount: Int) : PortalAuthState
    data class Failed(val reason: String) : PortalAuthState
    data object Authenticated : PortalAuthState
}

enum class DownloadPhase {
    QUEUED,
    ACTIVE,
    PAUSED,
    COMPLETED,
    FAILED,
    CANCELLED
}

data class DownloadEntry(
    val id: Long,
    val title: String,
    val sourceUrl: String,
    val localPath: String? = null,
    val totalSize: Long = 0L,
    val receivedBytes: Long = 0L,
    val phase: DownloadPhase = DownloadPhase.QUEUED,
    val failureReason: String? = null,
    val contentType: String? = null,
    val createdAtMillis: Long = System.currentTimeMillis()
) {
    val fraction: Float
        get() = if (totalSize > 0L) (receivedBytes.toFloat() / totalSize.toFloat()).coerceIn(0f, 1f) else 0f
}

data class StudentProfile(
    val fullName: String = "",
    val avatar: Bitmap? = null,
    val attributes: List<Pair<String, String>> = emptyList()
)

data class NoticeEntry(
    val canonicalId: String,
    val headline: String,
    val publishedDate: String,
    val linkUrl: String
)

data class PortalSettings(
    val themeMode: String = "dark",
    val autoSolveCaptcha: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val animationsEnabled: Boolean = true,
    val autoSignIn: Boolean = true,
    val downloadAlerts: Boolean = true,
    val captchaAttemptLimit: Int = 30,
    val portalPlusActive: Boolean = true,
    val moduleToggles: Map<String, Boolean> = AppPreferences.PORTAL_PLUS_MODULES.associateWith { true },
    val registrationHelperEnabled: Boolean = false
)
