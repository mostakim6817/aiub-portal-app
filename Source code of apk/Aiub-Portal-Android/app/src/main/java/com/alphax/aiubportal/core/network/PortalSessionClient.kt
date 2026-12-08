package com.alphax.aiubportal.core.network

import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.MediaType.Companion.toMediaType
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

class PortalNetworkException(message: String) : IOException(message)

/**
 * Shared OkHttp networking layer for portal.aiub.edu and aiub.edu.
 * Cookies live purely in RAM so every fresh cold launch starts logged out.
 */
object PortalSessionClient {

    const val PORTAL_ORIGIN = "https://portal.aiub.edu"
    const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    private val hostCookies = ConcurrentHashMap<String, MutableList<Cookie>>()

    private val memoryCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val bucket = hostCookies.getOrPut(url.host) { mutableListOf() }
            synchronized(bucket) {
                for (cookie in cookies) {
                    bucket.removeAll { it.name == cookie.name }
                    bucket.add(cookie)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val bucket = hostCookies[url.host] ?: return emptyList()
            val now = System.currentTimeMillis()
            synchronized(bucket) {
                return bucket.filter { it.expiresAt > now }
            }
        }
    }

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(memoryCookieJar)
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    fun resetSession() {
        hostCookies.clear()
    }

    fun resolvePortalUrl(target: String): String = when {
        target.startsWith("http://", ignoreCase = true) ||
            target.startsWith("https://", ignoreCase = true) -> target
        target.startsWith("/") -> PORTAL_ORIGIN + target
        else -> "$PORTAL_ORIGIN/$target"
    }

    private fun newHtmlRequest(fullUrl: String): Request.Builder = Request.Builder()
        .url(fullUrl)
        .header("User-Agent", USER_AGENT)
        .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
        .header("Accept-Language", "en-US,en;q=0.9")

    private fun newCall(request: Request, timeoutMillis: Long?): Call = httpClient.newCall(request).apply {
        if (timeoutMillis != null) timeout().timeout(timeoutMillis, TimeUnit.MILLISECONDS)
    }

    fun fetchHtml(pathOrUrl: String, timeoutMillis: Long? = null): Pair<Document, String> {
        val req = newHtmlRequest(resolvePortalUrl(pathOrUrl)).build()
        newCall(req, timeoutMillis).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            val resolved = resp.request.url.toString()
            return Jsoup.parse(html, resolved) to resolved
        }
    }

    fun fetchBytes(
        pathOrUrl: String,
        refererPath: String? = null,
        timeoutMillis: Long? = null
    ): ByteArray {
        val builder = newHtmlRequest(resolvePortalUrl(pathOrUrl))
            .header("Accept", "image/avif,image/webp,image/apng,image/svg+xml,image/*,*/*;q=0.8")
        if (!refererPath.isNullOrEmpty()) {
            builder.header("Referer", resolvePortalUrl(refererPath))
        }
        newCall(builder.build(), timeoutMillis).execute().use { resp ->
            if (!resp.isSuccessful) throw PortalNetworkException("HTTP ${resp.code} while requesting $pathOrUrl")
            return resp.body?.bytes() ?: ByteArray(0)
        }
    }

    fun submitForm(
        pathOrUrl: String,
        fields: Map<String, String>,
        refererPath: String? = null,
        timeoutMillis: Long? = null
    ): Pair<Document, String> {
        val form = FormBody.Builder().apply {
            fields.forEach { (k, v) -> add(k, v) }
        }.build()
        val builder = newHtmlRequest(resolvePortalUrl(pathOrUrl)).post(form)
        if (!refererPath.isNullOrEmpty()) {
            builder.header("Referer", resolvePortalUrl(refererPath))
        }
        newCall(builder.build(), timeoutMillis).execute().use { resp ->
            val html = resp.body?.string().orEmpty()
            val resolved = resp.request.url.toString()
            return Jsoup.parse(html, resolved) to resolved
        }
    }

    fun postAjaxText(
        pathOrUrl: String,
        payload: String,
        mimeType: String,
        refererPath: String? = null,
        timeoutMillis: Long? = null
    ): String {
        val builder = newHtmlRequest(resolvePortalUrl(pathOrUrl))
            .post(payload.toRequestBody(mimeType.toMediaType()))
            .header("X-Requested-With", "XMLHttpRequest")
        if (!refererPath.isNullOrEmpty()) {
            builder.header("Referer", resolvePortalUrl(refererPath))
        }
        newCall(builder.build(), timeoutMillis).execute().use { resp ->
            return resp.body?.string().orEmpty()
        }
    }

    fun activeCookies(): List<Cookie> {
        val now = System.currentTimeMillis()
        return hostCookies.values.flatMap { bucket ->
            synchronized(bucket) { bucket.filter { it.expiresAt > now } }
        }
    }

    fun mergeWebViewCookies(cookieHeader: String?) {
        if (cookieHeader.isNullOrBlank()) return
        val baseUrl = PORTAL_ORIGIN.toHttpUrlOrNull() ?: return
        val bucket = hostCookies.getOrPut(baseUrl.host) { mutableListOf() }
        synchronized(bucket) {
            cookieHeader.split(";").forEach { token ->
                val pair = token.trim().split("=", limit = 2)
                if (pair.size == 2 && pair[0].isNotBlank()) {
                    val key = pair[0].trim()
                    val value = pair[1].trim()
                    bucket.removeAll { it.name == key }
                    bucket.add(
                        Cookie.Builder()
                            .domain(baseUrl.host)
                            .path("/")
                            .name(key)
                            .value(value)
                            .build()
                    )
                }
            }
        }
    }
}
