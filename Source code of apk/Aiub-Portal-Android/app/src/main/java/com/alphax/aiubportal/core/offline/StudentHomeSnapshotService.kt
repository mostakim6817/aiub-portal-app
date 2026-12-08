package com.alphax.aiubportal.core.offline

import com.alphax.aiubportal.core.network.PortalSessionClient
import java.time.LocalDate
import java.time.ZoneId

/** Fetches the current Home schedule for the encrypted local cache. */
object StudentHomeSnapshotService {

    private val parser = PortalHomeScheduleParser()

    fun load(studentId: String): OfflineHomeSnapshot {
        require(studentId.isNotBlank()) { "A signed-in student ID is required to update the Home cache" }
        val (homeDocument, finalUrl) = PortalSessionClient.fetchHtml("/Student/Home/Index/5")
        require(finalUrl.contains("/Student", ignoreCase = true)) {
            "The portal session was not authenticated while reading the Home page"
        }

        return parser.parseDocument(
            document = homeDocument,
            studentId = studentId,
            today = LocalDate.now(ZoneId.systemDefault()),
            syncedAtMillis = System.currentTimeMillis()
        )
    }
}
