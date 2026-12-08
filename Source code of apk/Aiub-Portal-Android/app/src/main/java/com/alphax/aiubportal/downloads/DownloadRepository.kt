package com.alphax.aiubportal.downloads

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import android.webkit.CookieManager
import androidx.core.content.FileProvider
import com.alphax.aiubportal.core.model.DownloadEntry
import com.alphax.aiubportal.core.model.DownloadPhase
import com.alphax.aiubportal.core.network.PortalSessionClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Coordinates portal file downloads and exported routine PNG images into the
 * device's public Downloads folder, persisting history locally across launches.
 */
object DownloadRepository {

    private lateinit var appContext: Context
    private val initializationLock = Any()
    @Volatile
    private var historyRestoreJob: Job? = null
    private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val idGenerator = AtomicLong(System.currentTimeMillis())
    private val activeTasks = ConcurrentHashMap<Long, Job>()

    private val _entries = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val entries: StateFlow<List<DownloadEntry>> = _entries

    private val legacyDownloadsDir: File
        get() = appContext.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS)!!

    private val publicDownloadsDir: File
        get() = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)

    fun initialize(context: Context) {
        synchronized(initializationLock) {
            if (::appContext.isInitialized) return
            appContext = context.applicationContext
            historyRestoreJob = workerScope.launch {
                runCatching {
                    legacyDownloadsDir.mkdirs()
                    restoreHistory()
                }
            }
        }
    }

    private fun historyPrefs() = appContext.getSharedPreferences("downloads", Context.MODE_PRIVATE)

    private fun fileStillPresent(path: String): Boolean = runCatching {
        if (path.startsWith("content://")) {
            appContext.contentResolver.query(Uri.parse(path), null, null, null, null)?.use { it.count > 0 } ?: false
        } else {
            File(path).exists()
        }
    }.getOrDefault(false)

    private fun restoreHistory() {
        runCatching {
            val raw = historyPrefs().getString("history", "[]") ?: "[]"
            val arr = JSONArray(raw)
            val restored = ArrayList<DownloadEntry>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val savedPath = obj.optString("filePath")
                val valid = savedPath.isNotEmpty() && fileStillPresent(savedPath)
                restored.add(
                    DownloadEntry(
                        id = obj.optLong("id"),
                        title = obj.optString("fileName"),
                        sourceUrl = obj.optString("url"),
                        localPath = if (valid) savedPath else null,
                        totalSize = obj.optLong("totalBytes"),
                        receivedBytes = if (valid) obj.optLong("totalBytes") else 0L,
                        phase = when {
                            valid -> DownloadPhase.COMPLETED
                            obj.optString("status") == "Failed" -> DownloadPhase.FAILED
                            else -> DownloadPhase.CANCELLED
                        },
                        contentType = obj.optString("mime").ifEmpty { null },
                        createdAtMillis = obj.optLong("startedAt")
                    )
                )
            }
            _entries.value = (_entries.value + restored)
                .distinctBy { it.id }
                .sortedByDescending { it.createdAtMillis }
        }
    }

    private fun persistHistory() {
        runCatching {
            val arr = JSONArray()
            _entries.value.take(100).forEach { entry ->
                arr.put(
                    JSONObject().apply {
                        put("id", entry.id)
                        put("fileName", entry.title)
                        put("url", entry.sourceUrl)
                        put("filePath", entry.localPath.orEmpty())
                        put("totalBytes", entry.totalSize)
                        put("status", if (entry.phase == DownloadPhase.FAILED) "Failed" else entry.phase.name)
                        put("mime", entry.contentType.orEmpty())
                        put("startedAt", entry.createdAtMillis)
                    }
                )
            }
            historyPrefs().edit().putString("history", arr.toString()).apply()
        }
    }

    private fun mutateEntry(id: Long, transform: (DownloadEntry) -> DownloadEntry) {
        _entries.value = _entries.value.map { if (it.id == id) transform(it) else it }
    }

    fun startDownload(url: String, suggestedName: String, referer: String? = null): Long {
        if (url.startsWith("data:", ignoreCase = true)) {
            return saveDataUriImage(url, suggestedName)
        }
        val id = idGenerator.incrementAndGet()
        val cleanName = cleanFilename(suggestedName)
        val item = DownloadEntry(id = id, title = cleanName, sourceUrl = url, phase = DownloadPhase.QUEUED)
        _entries.value = listOf(item) + _entries.value
        DownloadForegroundService.beginMonitoring(appContext)
        activeTasks[id] = workerScope.launch {
            historyRestoreJob?.join()
            executeHttpDownload(id, url, cleanName, referer)
        }
        return id
    }

    fun saveDataUriImage(dataUrl: String, suggestedName: String): Long {
        val id = idGenerator.incrementAndGet()
        val cleanName = cleanFilename(suggestedName.ifBlank { "aiub-routine.png" })
        val item = DownloadEntry(
            id = id,
            title = cleanName,
            sourceUrl = "data:image/png;[saved]",
            phase = DownloadPhase.QUEUED
        )
        _entries.value = listOf(item) + _entries.value
        DownloadForegroundService.beginMonitoring(appContext)
        activeTasks[id] = workerScope.launch {
            historyRestoreJob?.join()
            writeDataUrlToDisk(id, dataUrl, cleanName)
        }
        return id
    }

    private suspend fun writeDataUrlToDisk(id: Long, dataUrl: String, name: String) {
        var partialFile: File? = null
        var pendingUri: Uri? = null
        try {
            mutateEntry(id) { it.copy(phase = DownloadPhase.ACTIVE) }
            val comma = dataUrl.indexOf(',')
            require(comma > 5) { "Invalid data URL" }
            val meta = dataUrl.substring(5, comma)
            val body = dataUrl.substring(comma + 1)
            val mime = meta.substringBefore(';').trim().ifEmpty {
                inferMimeType(name).takeIf { it != "*/*" } ?: "image/png"
            }
            val bytes = if (meta.contains(";base64", ignoreCase = true)) {
                Base64.decode(body, Base64.DEFAULT)
            } else {
                URLDecoder.decode(body, "UTF-8").toByteArray(Charsets.UTF_8)
            }
            val total = bytes.size.toLong()
            mutateEntry(id) { it.copy(totalSize = total, contentType = mime) }

            val (savedPath, savedName) = writeBytesToDownloads(name, mime) { out ->
                out.write(bytes)
                out.flush()
            }

            mutateEntry(id) {
                it.copy(
                    title = savedName,
                    phase = DownloadPhase.COMPLETED,
                    localPath = savedPath,
                    receivedBytes = total,
                    totalSize = total
                )
            }
            DownloadForegroundService.showCompletionAlert(appContext, _entries.value.first { it.id == id })
        } catch (_: CancellationException) {
            partialFile?.delete()
            pendingUri?.let { runCatching { appContext.contentResolver.delete(it, null, null) } }
            mutateEntry(id) { it.copy(phase = DownloadPhase.CANCELLED) }
        } catch (err: Throwable) {
            partialFile?.delete()
            pendingUri?.let { runCatching { appContext.contentResolver.delete(it, null, null) } }
            mutateEntry(id) { it.copy(phase = DownloadPhase.FAILED, failureReason = err.message ?: "Save failed") }
        } finally {
            activeTasks.remove(id)
            persistHistory()
            DownloadForegroundService.syncIdleState(appContext)
        }
    }

    private suspend fun executeHttpDownload(id: Long, url: String, fallbackName: String, referer: String?) {
        var partialFile: File? = null
        var pendingUri: Uri? = null
        try {
            mutateEntry(id) { it.copy(phase = DownloadPhase.ACTIVE) }
            PortalSessionClient.mergeWebViewCookies(
                CookieManager.getInstance().getCookie(PortalSessionClient.PORTAL_ORIGIN)
            )
            val req = Request.Builder()
                .url(PortalSessionClient.resolvePortalUrl(url))
                .header("User-Agent", PortalSessionClient.USER_AGENT)
                .header("Referer", referer?.takeIf { it.isNotBlank() } ?: "${PortalSessionClient.PORTAL_ORIGIN}/")
                .build()

            PortalSessionClient.httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                val body = resp.body ?: error("Empty response")

                val cd = resp.header("Content-Disposition").orEmpty()
                val rawHeaderName = Regex("filename\\*?=(?:UTF-8''|\")?([^\";]+)", RegexOption.IGNORE_CASE)
                    .find(cd)?.groupValues?.get(1)?.trim()
                val resolvedName = if (!rawHeaderName.isNullOrBlank()) {
                    cleanFilename(URLDecoder.decode(rawHeaderName, "UTF-8"))
                } else fallbackName

                val mime = resp.header("Content-Type")?.substringBefore(";")?.trim()
                    ?: inferMimeType(resolvedName).takeIf { it != "*/*" }
                    ?: "application/octet-stream"
                val contentLength = body.contentLength()
                mutateEntry(id) { it.copy(title = resolvedName, totalSize = contentLength, contentType = mime) }

                val savedPath: String
                val savedName: String
                if (Build.VERSION.SDK_INT >= 29) {
                    val resolver = appContext.contentResolver
                    val values = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, resolvedName)
                        put(MediaStore.Downloads.MIME_TYPE, mime)
                        put(MediaStore.Downloads.IS_PENDING, 1)
                    }
                    val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: error("Could not create file in Downloads")
                    pendingUri = uri
                    resolver.openOutputStream(uri)?.use { out ->
                        streamWithProgress(id, body.byteStream(), out)
                    } ?: error("Could not write Downloads file")
                    values.clear()
                    values.put(MediaStore.Downloads.IS_PENDING, 0)
                    resolver.update(uri, values, null, null)
                    pendingUri = null
                    savedPath = uri.toString()
                    savedName = lookupDisplayName(uri) ?: resolvedName
                } else {
                    publicDownloadsDir.mkdirs()
                    val dest = File(publicDownloadsDir, deduplicateFilename(resolvedName))
                    partialFile = File(publicDownloadsDir, "${dest.name}.part")
                    FileOutputStream(partialFile).use { out -> streamWithProgress(id, body.byteStream(), out) }
                    partialFile.renameTo(dest)
                    partialFile = null
                    savedPath = dest.absolutePath
                    savedName = dest.name
                }

                val finalBytes = if (contentLength > 0L) contentLength else body.contentLength().coerceAtLeast(0L)
                mutateEntry(id) {
                    it.copy(
                        title = savedName,
                        phase = DownloadPhase.COMPLETED,
                        localPath = savedPath,
                        receivedBytes = if (finalBytes > 0L) finalBytes else it.receivedBytes,
                        totalSize = if (finalBytes > 0L) finalBytes else it.receivedBytes
                    )
                }
                DownloadForegroundService.showCompletionAlert(appContext, _entries.value.first { it.id == id })
            }
        } catch (_: CancellationException) {
            partialFile?.delete()
            pendingUri?.let { runCatching { appContext.contentResolver.delete(it, null, null) } }
            mutateEntry(id) { it.copy(phase = DownloadPhase.CANCELLED) }
        } catch (err: Throwable) {
            partialFile?.delete()
            pendingUri?.let { runCatching { appContext.contentResolver.delete(it, null, null) } }
            mutateEntry(id) { it.copy(phase = DownloadPhase.FAILED, failureReason = err.message ?: "Download failed") }
        } finally {
            activeTasks.remove(id)
            persistHistory()
            DownloadForegroundService.syncIdleState(appContext)
        }
    }

    private fun writeBytesToDownloads(name: String, mime: String, writer: (OutputStream) -> Unit): Pair<String, String> {
        return if (Build.VERSION.SDK_INT >= 29) {
            val resolver = appContext.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: error("Could not create file in Downloads")
            try {
                resolver.openOutputStream(uri)?.use(writer) ?: error("Could not open Downloads stream")
                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
                uri.toString() to (lookupDisplayName(uri) ?: name)
            } catch (err: Throwable) {
                runCatching { resolver.delete(uri, null, null) }
                throw err
            }
        } else {
            publicDownloadsDir.mkdirs()
            val dest = File(publicDownloadsDir, deduplicateFilename(name))
            val tmp = File(publicDownloadsDir, "${dest.name}.part")
            try {
                FileOutputStream(tmp).use(writer)
                tmp.renameTo(dest)
                dest.absolutePath to dest.name
            } catch (err: Throwable) {
                tmp.delete()
                throw err
            }
        }
    }

    private fun streamWithProgress(id: Long, input: InputStream, output: OutputStream) {
        val buf = ByteArray(64 * 1024)
        var totalRead = 0L
        var lastReportMs = 0L
        while (true) {
            val count = input.read(buf)
            if (count == -1) break
            output.write(buf, 0, count)
            totalRead += count
            val now = System.currentTimeMillis()
            if (now - lastReportMs > 250L) {
                lastReportMs = now
                mutateEntry(id) { it.copy(receivedBytes = totalRead) }
            }
            if (activeTasks[id]?.isCancelled == true) throw CancellationException()
        }
        output.flush()
    }

    private fun lookupDisplayName(uri: Uri): String? = runCatching {
        appContext.contentResolver.query(uri, arrayOf(MediaStore.Downloads.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun cancelTask(id: Long) {
        activeTasks[id]?.cancel()
        mutateEntry(id) { it.copy(phase = DownloadPhase.CANCELLED) }
    }

    fun retryTask(id: Long) {
        val entry = _entries.value.firstOrNull { it.id == id } ?: return
        if (entry.sourceUrl.startsWith("data:", ignoreCase = true)) return
        mutateEntry(id) { it.copy(phase = DownloadPhase.QUEUED, receivedBytes = 0L, failureReason = null) }
        DownloadForegroundService.beginMonitoring(appContext)
        activeTasks[id] = workerScope.launch { executeHttpDownload(id, entry.sourceUrl, entry.title, null) }
    }

    fun removeEntry(id: Long) {
        val entry = _entries.value.firstOrNull { it.id == id } ?: return
        activeTasks[id]?.cancel()
        entry.localPath?.let { path ->
            runCatching {
                if (path.startsWith("content://")) {
                    appContext.contentResolver.delete(Uri.parse(path), null, null)
                } else {
                    val file = File(path)
                    if (file.exists() && (file.parentFile == legacyDownloadsDir || file.parentFile == publicDownloadsDir)) {
                        file.delete()
                    }
                }
            }
        }
        _entries.value = _entries.value.filterNot { it.id == id }
        persistHistory()
    }

    fun clearInactive() {
        _entries.value
            .filter {
                it.phase == DownloadPhase.COMPLETED ||
                    it.phase == DownloadPhase.FAILED ||
                    it.phase == DownloadPhase.CANCELLED
            }
            .forEach { removeEntry(it.id) }
    }

    fun buildOpenIntent(entry: DownloadEntry): Intent? {
        val path = entry.localPath ?: return null
        val mime = entry.contentType ?: inferMimeType(entry.title)
        val uri = if (path.startsWith("content://")) {
            Uri.parse(path)
        } else {
            val f = File(path)
            if (!f.exists()) return null
            FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", f)
        }
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildShareIntent(entry: DownloadEntry): Intent? {
        val open = buildOpenIntent(entry) ?: return null
        return Intent.createChooser(
            Intent(Intent.ACTION_SEND).apply {
                type = open.type
                putExtra(Intent.EXTRA_STREAM, open.data)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            },
            "Share file"
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun inferMimeType(filename: String): String = when (filename.substringAfterLast('.').lowercase()) {
        "pdf" -> "application/pdf"
        "zip" -> "application/zip"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "doc" -> "application/msword"
        "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        "xls" -> "application/vnd.ms-excel"
        "xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        "ppt" -> "application/vnd.ms-powerpoint"
        "pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation"
        "txt" -> "text/plain"
        "mp4" -> "video/mp4"
        "mp3" -> "audio/mpeg"
        else -> "*/*"
    }

    private fun cleanFilename(name: String): String =
        name.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "download" }.take(120)

    private fun deduplicateFilename(name: String): String {
        var candidate = name
        var suffix = 1
        while (File(publicDownloadsDir, candidate).exists()) {
            val base = name.substringBeforeLast('.')
            val ext = name.substringAfterLast('.', "")
            candidate = if (ext.isNotEmpty() && ext.length <= 5) "$base ($suffix).$ext" else "$name ($suffix)"
            suffix++
        }
        return candidate
    }
}
