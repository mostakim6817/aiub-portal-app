package com.alphax.aiubportal.core.offline

import android.graphics.Bitmap
import android.util.Base64
import com.alphax.aiubportal.core.profile.StudentProfileService
import com.alphax.aiubportal.core.network.PortalSessionClient
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.ZoneId

/** Fetches only the data needed for a read-only offline Home screen. */
object StudentHomeSnapshotService {

    private val parser = PortalHomeScheduleParser()

    fun load(studentId: String): OfflineHomeSnapshot {
        require(studentId.isNotBlank()) { "A signed-in student ID is required to sync the offline home" }
        val (homeDocument, finalUrl) = PortalSessionClient.fetchHtml("/Student/Home/Index/5")
        require(finalUrl.contains("/Student", ignoreCase = true)) {
            "The portal session was not authenticated while reading the Home page"
        }

        val profile = runCatching { StudentProfileService.loadCurrentProfile() }.getOrNull()
        val avatar = profile?.avatar?.let(::encodeSmallAvatar)
        val now = System.currentTimeMillis()
        return parser.parseDocument(
            document = homeDocument,
            studentId = studentId,
            fallbackName = profile?.fullName.orEmpty(),
            avatarJpegBase64 = avatar,
            today = LocalDate.now(ZoneId.systemDefault()),
            syncedAtMillis = now
        )
    }

    private fun encodeSmallAvatar(source: Bitmap): String? = runCatching {
        val maxDimension = 192
        val scale = minOf(1f, maxDimension.toFloat() / maxOf(source.width, source.height).coerceAtLeast(1))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                source,
                (source.width * scale).toInt().coerceAtLeast(1),
                (source.height * scale).toInt().coerceAtLeast(1),
                true
            )
        } else source
        val output = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 78, output)
        if (scaled !== source) scaled.recycle()
        Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()
}
