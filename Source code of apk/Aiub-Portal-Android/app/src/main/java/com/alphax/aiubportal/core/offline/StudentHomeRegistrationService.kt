package com.alphax.aiubportal.core.offline

import android.webkit.CookieManager
import com.alphax.aiubportal.core.network.PortalSessionClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Fetches the selected semester's current course fragment without navigating the visible WebView. */
object StudentHomeRegistrationService {

    private val parser = PortalHomeRegistrationParser()

    fun load(): HomeRegistrationRefresh {
        CookieManager.getInstance().getCookie(PortalSessionClient.PORTAL_ORIGIN)
            ?.let(PortalSessionClient::mergeWebViewCookies)

        val (homeDocument, homeUrl) = PortalSessionClient.fetchHtml("/Student/Home/Index/5")
        requireAuthenticatedStudentUrl(homeUrl, "/Student/Home/")
        val request = parser.parseHome(homeDocument)
        val courseListUrl = PortalSessionClient.resolvePortalUrl(request.selectedSemesterValue)
        val parsedCourseListUrl = courseListUrl.toHttpUrlOrNull()
        require(
            parsedCourseListUrl != null && parsedCourseListUrl.isHttps &&
                parsedCourseListUrl.host.equals("portal.aiub.edu", ignoreCase = true) &&
                parsedCourseListUrl.encodedPath.startsWith("/Student/Home/CourseList", ignoreCase = true)
        ) {
            "The selected semester did not point to the portal's Home course list"
        }

        val (courseListDocument, finalCourseListUrl) = PortalSessionClient.fetchHtml(courseListUrl)
        requireAuthenticatedStudentUrl(finalCourseListUrl, "/Student/Home/CourseList")
        return parser.parseCourseList(courseListDocument.body().html(), request)
    }

    private fun requireAuthenticatedStudentUrl(rawUrl: String, expectedPath: String) {
        val url = rawUrl.toHttpUrlOrNull()
        require(
            url != null && url.isHttps && url.host.equals("portal.aiub.edu", ignoreCase = true) &&
                url.encodedPath.startsWith(expectedPath, ignoreCase = true)
        ) {
            "The portal session was not authenticated while refreshing Home registration data"
        }
    }
}
