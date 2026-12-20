package com.alphax.aiubportal.core.offline

import com.alphax.aiubportal.core.network.PortalSessionClient
import com.alphax.aiubportal.core.network.PortalNetworkException

/** Fetches fresh authenticated Home data without retaining the raw HTML page. */
object OfflineHomeService {
    fun fetchSnapshot(studentId: String): OfflineHomeSnapshot {
        require(studentId.isNotBlank()) { "A student ID is required to refresh Offline Home" }
        val (document, finalUrl) = PortalSessionClient.fetchHtml("/Student/Home/Index/5")
        val finalUri = runCatching { java.net.URI(finalUrl) }.getOrNull()
        val host = finalUri?.host?.lowercase()
        val path = finalUri?.rawPath.orEmpty()
        if (finalUri?.scheme?.equals("https", ignoreCase = true) != true ||
            host != "portal.aiub.edu" ||
            !isSafeStudentPortalPath(path)
        ) {
            throw PortalNetworkException("The portal session expired while refreshing Home")
        }
        return OfflineHomeSnapshotParser.parse(
            html = document.outerHtml(),
            studentId = studentId,
            documentUrl = finalUrl
        )
    }
}
