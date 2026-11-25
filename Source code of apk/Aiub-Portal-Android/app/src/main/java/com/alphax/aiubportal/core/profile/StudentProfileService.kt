package com.alphax.aiubportal.core.profile

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.webkit.CookieManager
import com.alphax.aiubportal.core.model.StudentProfile
import com.alphax.aiubportal.core.network.PortalSessionClient
import org.jsoup.nodes.Document

object StudentProfileService {

    fun loadCurrentProfile(): StudentProfile {
        val webCookie = CookieManager.getInstance().getCookie(PortalSessionClient.PORTAL_ORIGIN)
        PortalSessionClient.mergeWebViewCookies(webCookie)
        val (doc, _) = PortalSessionClient.fetchHtml("/Student/Home/Profile")
        return extractProfile(doc)
    }

    private fun extractProfile(doc: Document): StudentProfile {
        val studentName = doc.selectFirst("legend")?.text()?.trim().orEmpty()
        val avatarSrc = doc.selectFirst("form img[src]")?.attr("src")
        val rows = mutableListOf<Pair<String, String>>()
        doc.select("form table tr").forEach { tr ->
            val cells = tr.select("td")
            if (cells.size >= 2) {
                val label = cells[0].text().trim().trimEnd(':').trim()
                val value = cells[1].text().trim()
                if (label.isNotEmpty() && value.isNotEmpty()) {
                    rows.add(label to value)
                }
            }
        }
        val avatarBitmap: Bitmap? = if (!avatarSrc.isNullOrEmpty()) {
            runCatching {
                val bytes = PortalSessionClient.fetchBytes(avatarSrc, refererPath = "/Student/Home/Profile")
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
            }.getOrNull()
        } else null
        return StudentProfile(studentName, avatarBitmap, rows)
    }
}
