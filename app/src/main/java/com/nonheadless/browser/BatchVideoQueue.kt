package com.nonheadless.browser

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * General batch video queue.
 *
 * Detected videos are only queued. Nothing is downloaded until the user
 * explicitly starts the queue. Uses the same Storage Access Framework
 * destination folder as X feed capture when configured.
 */
class BatchVideoQueue(
    context: Context,
    private val onStatus: (String) -> Unit
) {
    data class Candidate(
        val url: String,
        val pageUrl: String,
        val title: String,
        val capturedAt: Long,
        val key: String,
        val quality: Int,
        val isHls: Boolean
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("batch_video_queue", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = LinkedHashMap<String, Candidate>()
    private val completedKeys = mutableSetOf<String>()
    private val failed = LinkedHashMap<String, Candidate>()
    private val activeKeys = mutableSetOf<String>()
    private val paused = AtomicBoolean(false)
    private val downloading = AtomicBoolean(false)
    private var directoryUri: Uri? = prefs.getString(KEY_DIRECTORY, null)?.let(Uri::parse)

    init {
        restoreCompleted()
        restorePending()
    }

    fun size(): Int = pending.size

    fun hasDirectory(): Boolean = directoryUri != null

    fun directoryUri(): Uri? = directoryUri

    fun setDirectory(uri: Uri) {
        directoryUri = uri
        prefs.edit().putString(KEY_DIRECTORY, uri.toString()).apply()
        emitStatus("Batch video destination selected.")
    }

    fun snapshot(): List<Candidate> = pending.values.toList()

    fun enqueue(url: String, pageUrl: String, title: String = "") {
        val direct = VideoMediaRules.isDirectVideoUrl(url)
        val hls = VideoMediaRules.isHlsPlaylistUrl(url)
        if (!direct && !hls) return
        // Prefer X-specific rules when the media is clearly from X, so keys align with X mode
        val key = if (XFeedMediaRules.isDirectVideoUrl(url) || XFeedMediaRules.isHlsPlaylistUrl(url)) {
            XFeedMediaRules.groupKey(url)
        } else {
            VideoMediaRules.groupKey(url)
        }
        if (key in completedKeys) return
        val quality = if (XFeedMediaRules.isDirectVideoUrl(url) || XFeedMediaRules.isHlsPlaylistUrl(url)) {
            XFeedMediaRules.qualityRank(url)
        } else {
            VideoMediaRules.qualityRank(url)
        }
        val candidate = Candidate(
            url = url,
            pageUrl = pageUrl,
            title = title,
            capturedAt = System.currentTimeMillis(),
            key = key,
            quality = quality,
            isHls = hls
        )
        val existing = pending[key]
        if (existing == null || candidate.quality > existing.quality) {
            pending[key] = candidate
            persistPending()
            emitStatus("Queue: ${pending.size} video(s) ready. Download when you choose.")
        }
    }

    fun remove(key: String) {
        pending.remove(key)
        persistPending()
        emitStatus("Queue: ${pending.size} video(s) remaining.")
    }

    fun clear() {
        pending.clear()
        persistPending()
        emitStatus("Batch queue cleared.")
    }

    fun pause() {
        paused.set(true)
        emitStatus("Batch downloads paused.")
    }

    fun resume() {
        paused.set(false)
        emitStatus("Batch downloads resumed.")
        if (downloading.get()) startDownloadAll()
    }

    fun retryFailed() {
        failed.values.forEach { pending[it.key] = it }
        failed.clear()
        persistPending()
        emitStatus("Moved ${pending.size} failed item(s) back into the queue.")
    }

    fun historySummary(): String {
        val history = try {
            JSONArray(prefs.getString(KEY_HISTORY, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        if (history.length() == 0) return "No batch videos have been downloaded yet."
        return buildString {
            for (index in history.length() - 1 downTo 0) {
                val item = history.optJSONObject(index) ?: continue
                val status = item.optString("status", "unknown").uppercase(Locale.US)
                val page = item.optString("page_url", "page")
                val title = item.optString("title").takeIf { it.isNotBlank() }
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(Date(item.optLong("captured_at", 0L)))
                append(status).append(" · ").append(time).append('\n')
                if (title != null) append(title).append(" · ")
                append(page).append('\n')
                val error = item.optString("error").takeIf { it.isNotBlank() }
                if (error != null) append("  ").append(error).append('\n')
                append('\n')
            }
        }.trim()
    }

    /** Start downloading everything currently in the queue. Safe to call repeatedly. */
    fun startDownloadAll() {
        if (directoryUri == null) {
            emitStatus("Choose a storage folder before downloading the queue.")
            return
        }
        if (pending.isEmpty()) {
            emitStatus("Queue is empty.")
            return
        }
        if (paused.get()) {
            emitStatus("Downloads are paused. Resume to continue.")
            return
        }
        downloading.set(true)
        flushPending()
    }

    private fun flushPending() {
        if (paused.get() || directoryUri == null || pending.isEmpty()) {
            if (pending.isEmpty()) downloading.set(false)
            return
        }
        val items = pending.values.filter { it.key !in activeKeys }
        if (items.isEmpty()) return
        items.forEach { candidate ->
            activeKeys.add(candidate.key)
            scope.launch {
                val success = withContext(Dispatchers.IO) { downloadWithRetries(candidate) }
                activeKeys.remove(candidate.key)
                pending.remove(candidate.key)
                if (success) {
                    completedKeys.add(candidate.key)
                    failed.remove(candidate.key)
                    saveHistory(candidate, "complete", "")
                    emitStatus("Saved: ${shortName(candidate)}  ·  Queue left: ${pending.size}")
                } else {
                    failed[candidate.key] = candidate
                    saveHistory(candidate, "failed", "Download failed after retries")
                    emitStatus("Failed: ${shortName(candidate)}  ·  use Retry failed")
                }
                persistPending()
                if (pending.isEmpty() && activeKeys.isEmpty()) {
                    downloading.set(false)
                    emitStatus("Batch queue finished.")
                } else if (!paused.get()) {
                    flushPending()
                }
            }
        }
    }

    private suspend fun downloadWithRetries(candidate: Candidate): Boolean {
        repeat(3) { attempt ->
            while (paused.get()) delay(500)
            try {
                download(candidate)
                return true
            } catch (_: Exception) {
                if (attempt == 2) return false
                delay(1000L * (attempt + 1))
            }
        }
        return false
    }

    private fun download(candidate: Candidate) {
        val treeUri = directoryUri ?: error("No destination folder selected")
        val root = DocumentFile.fromTreeUri(appContext, treeUri) ?: error("Destination folder unavailable")
        require(root.canWrite()) { "Destination folder is not writable" }

        if (candidate.isHls) {
            downloadHls(candidate, root)
            return
        }

        val connection = openConnection(candidate.url, candidate.pageUrl)
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val ext = VideoMediaRules.guessExtension(candidate.url, false)
            val mime = VideoMediaRules.mimeForExtension(ext)
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(candidate.capturedAt))
            val fileName = "video-${candidate.key.hashCode().toUInt().toString(16)}-$stamp.$ext"
            root.findFile(fileName)?.delete()
            val file = root.createFile(mime, fileName) ?: error("Could not create destination file")
            try {
                appContext.contentResolver.openOutputStream(file.uri, "w").use { output ->
                    requireNotNull(output) { "Could not open destination file" }
                    connection.inputStream.use { input ->
                        val buffer = ByteArray(64 * 1024)
                        var total = 0L
                        while (true) {
                            while (paused.get()) Thread.sleep(500)
                            val count = input.read(buffer)
                            if (count < 0) break
                            output.write(buffer, 0, count)
                            total += count
                            if (total % (2L * 1024 * 1024) < buffer.size) {
                                emitStatus("Downloading: ${total / (1024 * 1024)} MiB · ${shortName(candidate)}")
                            }
                        }
                    }
                }
            } catch (error: Exception) {
                file.delete()
                throw error
            }
            saveMetadata(root, fileName, candidate, candidate.url, candidate.quality)
        } finally {
            connection.disconnect()
        }
    }

    private fun downloadHls(candidate: Candidate, root: DocumentFile) {
        var playlistUrl = candidate.url
        var playlistText = fetchText(playlistUrl, candidate.pageUrl)
        val variant = HlsPlaylistParser.highestVariant(playlistText, playlistUrl)
        var selectedQuality = candidate.quality
        if (variant != null) {
            require(!variant.encrypted) { "Encrypted HLS session keys are not downloaded" }
            playlistUrl = variant.url
            selectedQuality = variant.qualityRank
            playlistText = fetchText(playlistUrl, candidate.pageUrl)
        }
        val playlist = HlsPlaylistParser.parseMedia(playlistText, playlistUrl)
        require(!playlist.encrypted) { "Encrypted HLS streams are not downloaded" }
        require(!playlist.usesByteRanges) { "HLS byte-range playlists are not supported" }
        require(playlist.complete) { "Live or incomplete HLS streams are not downloaded" }
        require(playlist.segmentUrls.isNotEmpty()) { "HLS playlist contains no media segments" }

        val extension = if (playlist.initializationUrl != null) "mp4" else "ts"
        val mime = VideoMediaRules.mimeForExtension(extension)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(candidate.capturedAt))
        val fileName = "video-${candidate.key.hashCode().toUInt().toString(16)}-$stamp.$extension"
        root.findFile(fileName)?.delete()
        val file = root.createFile(mime, fileName) ?: error("Could not create destination file")
        try {
            appContext.contentResolver.openOutputStream(file.uri, "w").use { output ->
                requireNotNull(output) { "Could not open destination file" }
                val urls = buildList {
                    playlist.initializationUrl?.let { add(it) }
                    addAll(playlist.segmentUrls)
                }
                urls.forEachIndexed { index, mediaUrl ->
                    while (paused.get()) Thread.sleep(500)
                    val connection = openConnection(mediaUrl, candidate.pageUrl)
                    try {
                        connection.connect()
                        require(connection.responseCode in 200..299) { "HLS segment HTTP ${connection.responseCode}" }
                        connection.inputStream.use { it.copyTo(output, 64 * 1024) }
                    } finally {
                        connection.disconnect()
                    }
                    emitStatus("HLS segment ${index + 1}/${urls.size} · ${shortName(candidate)}")
                }
            }
        } catch (error: Exception) {
            file.delete()
            throw error
        }
        saveMetadata(root, fileName, candidate, playlistUrl, selectedQuality)
    }

    private fun fetchText(url: String, referer: String): String {
        val connection = openConnection(url, referer)
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HLS playlist HTTP ${connection.responseCode}" }
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }

    private fun openConnection(url: String, referer: String): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty(
                "User-Agent",
                "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36"
            )
            setRequestProperty("Referer", referer)
            CookieManager.getInstance().getCookie(url)?.let { setRequestProperty("Cookie", it) }
        }

    private fun saveMetadata(
        root: DocumentFile,
        fileName: String,
        candidate: Candidate,
        selectedMediaUrl: String,
        selectedQuality: Int
    ) {
        val metadata = JSONObject().apply {
            put("source", "batch_queue")
            put("media_url", candidate.url)
            put("selected_media_url", selectedMediaUrl)
            put("page_url", candidate.pageUrl)
            put("title", candidate.title)
            put("captured_at_epoch_ms", candidate.capturedAt)
            put("quality_rank", selectedQuality)
            put("format", if (candidate.isHls) "HLS" else "direct")
        }
        root.createFile("application/json", "$fileName.json")?.let { sidecar ->
            appContext.contentResolver.openOutputStream(sidecar.uri, "w")?.bufferedWriter()?.use {
                it.write(metadata.toString(2))
            }
        }
    }

    private fun shortName(candidate: Candidate): String {
        val fromTitle = candidate.title.trim().takeIf { it.isNotEmpty() }
        if (fromTitle != null) return fromTitle.take(48)
        return candidate.key.substringAfterLast('/').ifBlank { candidate.key }.take(48)
    }

    private fun emitStatus(message: String) {
        scope.launch { onStatus(message) }
    }

    private fun saveHistory(candidate: Candidate, status: String, error: String) {
        val array = try {
            JSONArray(prefs.getString(KEY_HISTORY, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        array.put(
            JSONObject().apply {
                put("key", candidate.key)
                put("url", candidate.url)
                put("page_url", candidate.pageUrl)
                put("title", candidate.title)
                put("captured_at", candidate.capturedAt)
                put("quality", candidate.quality)
                put("is_hls", candidate.isHls)
                put("status", status)
                put("error", error)
            }
        )
        val trimmed = JSONArray()
        for (i in (array.length() - 200).coerceAtLeast(0) until array.length()) {
            trimmed.put(array.getJSONObject(i))
        }
        prefs.edit().putString(KEY_HISTORY, trimmed.toString()).apply()
    }

    private fun persistPending() {
        val array = JSONArray()
        pending.values.forEach { c ->
            array.put(
                JSONObject().apply {
                    put("url", c.url)
                    put("page_url", c.pageUrl)
                    put("title", c.title)
                    put("captured_at", c.capturedAt)
                    put("key", c.key)
                    put("quality", c.quality)
                    put("is_hls", c.isHls)
                }
            )
        }
        prefs.edit().putString(KEY_PENDING, array.toString()).apply()
    }

    private fun restorePending() {
        val array = try {
            JSONArray(prefs.getString(KEY_PENDING, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val key = item.optString("key")
            if (key.isBlank() || key in completedKeys) continue
            pending[key] = Candidate(
                url = item.optString("url"),
                pageUrl = item.optString("page_url"),
                title = item.optString("title"),
                capturedAt = item.optLong("captured_at", System.currentTimeMillis()),
                key = key,
                quality = item.optInt("quality", 0),
                isHls = item.optBoolean("is_hls", false)
            )
        }
    }

    private fun restoreCompleted() {
        val history = try {
            JSONArray(prefs.getString(KEY_HISTORY, "[]"))
        } catch (_: Exception) {
            JSONArray()
        }
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            val key = item.optString("key")
            if (key.isNotBlank() && item.optString("status") == "complete") {
                completedKeys.add(key)
            }
        }
    }

    companion object {
        private const val KEY_DIRECTORY = "directory_uri"
        private const val KEY_PENDING = "pending"
        private const val KEY_HISTORY = "history"
    }
}
