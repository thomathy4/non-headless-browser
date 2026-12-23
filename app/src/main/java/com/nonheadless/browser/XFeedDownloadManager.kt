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

/** Native queue and downloader for direct MP4 and eligible HLS resources exposed by the X feed. */
class XFeedDownloadManager(
    context: Context,
    private val onStatus: (String) -> Unit
) {
    data class Candidate(
        val url: String,
        val pageUrl: String,
        val author: String,
        val capturedAt: Long,
        val key: String,
        val quality: Int,
        val isHls: Boolean = false
    )

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("x_feed_capture", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val pending = LinkedHashMap<String, Candidate>()
    private val completedKeys = mutableSetOf<String>()
    private val failed = LinkedHashMap<String, Candidate>()
    private val activeKeys = mutableSetOf<String>()
    private val paused = AtomicBoolean(false)
    private var flushScheduled = false
    private var directoryUri: Uri? = prefs.getString(KEY_DIRECTORY, null)?.let(Uri::parse)

    init {
        val history = try { JSONArray(prefs.getString(KEY_HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until history.length()) {
            val item = history.optJSONObject(i) ?: continue
            val key = item.optString("key")
            when (item.optString("status")) {
                "complete" -> {
                    completedKeys.add(key)
                    failed.remove(key)
                }
                "failed" -> {
                    if (key !in completedKeys) item.toCandidateOrNull()?.let { failed[it.key] = it }
                }
            }
        }
        restorePending()
    }

    fun hasDirectory(): Boolean = directoryUri != null

    fun directoryUri(): Uri? = directoryUri

    fun historySummary(): String {
        val history = try { JSONArray(prefs.getString(KEY_HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
        if (history.length() == 0) return "No X videos have been downloaded yet."
        return buildString {
            for (index in history.length() - 1 downTo 0) {
                val item = history.optJSONObject(index) ?: continue
                val status = item.optString("status", "unknown").uppercase(Locale.US)
                val page = item.optString("page_url", "X post")
                val author = item.optString("author").takeIf { it.isNotBlank() }
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
                    .format(Date(item.optLong("captured_at", 0L)))
                append(status).append(" · ").append(time).append('\n')
                if (author != null) append(author).append(" · ")
                append(page).append('\n')
                val error = item.optString("error").takeIf { it.isNotBlank() }
                if (error != null) append("  ").append(error).append('\n')
                append('\n')
            }
        }.trim()
    }

    fun resumePending() = flushPending()

    fun setDirectory(uri: Uri) {
        directoryUri = uri
        prefs.edit().putString(KEY_DIRECTORY, uri.toString()).apply()
        emitStatus("X video destination selected. Automatic capture is ready.")
        flushPending()
    }

    fun enqueue(url: String, pageUrl: String, author: String = "") {
        val directMp4 = XFeedMediaRules.isDirectVideoUrl(url)
        val hls = XFeedMediaRules.isHlsPlaylistUrl(url)
        if (!directMp4 && !hls) return
        val key = XFeedMediaRules.groupKey(url)
        if (key in completedKeys) return
        val candidate = Candidate(url, pageUrl, author, System.currentTimeMillis(), key, XFeedMediaRules.qualityRank(url), hls)
        val existing = pending[key]
        if (existing == null || candidate.quality > existing.quality) pending[key] = candidate
        persistPending()
        if (!flushScheduled) {
            flushScheduled = true
            scope.launch {
                delay(4000)
                flushScheduled = false
                flushPending()
            }
        }
        emitStatus("X capture: ${pending.size} unique video(s) queued.")
    }

    fun enqueuePlaylist(url: String, pageUrl: String = "https://x.com/", author: String = "") {
        if (XFeedMediaRules.isHlsPlaylistUrl(url)) enqueue(url, pageUrl, author)
    }

    fun pause() {
        paused.set(true)
        emitStatus("X video downloads paused.")
    }

    fun resume() {
        paused.set(false)
        emitStatus("X video downloads resumed.")
        flushPending()
    }

    fun retryFailed() {
        val retryItems = failed.values.toList()
        failed.clear()
        retryItems.forEach { pending[it.key] = it }
        persistPending()
        flushPending()
    }

    private fun flushPending() {
        if (paused.get() || directoryUri == null || pending.isEmpty()) return
        val items = pending.values.filter { it.key !in activeKeys }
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
                    emitStatus("Saved X video: ${candidate.key.substringAfterLast('/')}")
                } else {
                    failed[candidate.key] = candidate
                    saveHistory(candidate, "failed", "Download failed after retries")
                    emitStatus("X video download failed; use Retry failed to try again.")
                }
                persistPending()
            }
        }
    }

    private suspend fun downloadWithRetries(candidate: Candidate): Boolean {
        repeat(3) { attempt ->
            while (paused.get()) delay(500)
            try {
                download(candidate)
                return true
            } catch (error: Exception) {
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

        val connection = (URL(candidate.url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 20000
            readTimeout = 30000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
            setRequestProperty("Referer", candidate.pageUrl)
            CookieManager.getInstance().getCookie(candidate.url)?.let { setRequestProperty("Cookie", it) }
        }
        try {
            connection.connect()
            require(connection.responseCode in 200..299) { "HTTP ${connection.responseCode}" }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(candidate.capturedAt))
            val fileName = "x-video-${candidate.key.hashCode().toUInt().toString(16)}-$stamp.mp4"
            root.findFile(fileName)?.delete()
            val file = root.createFile("video/mp4", fileName) ?: error("Could not create destination file")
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
                                emitStatus("Downloading X video: ${total / (1024 * 1024)} MiB received")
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
        val mime = if (extension == "mp4") "video/mp4" else "video/mp2t"
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(candidate.capturedAt))
        val fileName = "x-video-${candidate.key.hashCode().toUInt().toString(16)}-$stamp.$extension"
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
                    emitStatus("Downloading X HLS video: segment ${index + 1}/${urls.size}")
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
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130.0.0.0 Mobile Safari/537.36")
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
            put("source", "X feed")
            put("media_url", candidate.url)
            put("selected_media_url", selectedMediaUrl)
            put("post_url", candidate.pageUrl)
            put("author", candidate.author)
            put("captured_at_epoch_ms", candidate.capturedAt)
            put("quality_rank", selectedQuality)
            put("format", if (candidate.isHls) "HLS" else "MP4")
        }
        root.createFile("application/json", "$fileName.json")?.let { sidecar ->
            appContext.contentResolver.openOutputStream(sidecar.uri, "w")?.bufferedWriter()?.use { it.write(metadata.toString(2)) }
        }
    }

    private fun emitStatus(message: String) {
        scope.launch { onStatus(message) }
    }

    private fun saveHistory(candidate: Candidate, status: String, error: String) {
        val array = try { JSONArray(prefs.getString(KEY_HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
        array.put(candidate.toJson().apply { put("status", status); put("error", error) })
        val trimmed = JSONArray()
        for (i in (array.length() - 200).coerceAtLeast(0) until array.length()) trimmed.put(array.getJSONObject(i))
        prefs.edit().putString(KEY_HISTORY, trimmed.toString()).apply()
    }

    private fun persistPending() {
        val array = JSONArray()
        pending.values.forEach { array.put(it.toJson()) }
        prefs.edit().putString(KEY_PENDING, array.toString()).apply()
    }

    private fun restorePending() {
        val array = try { JSONArray(prefs.getString(KEY_PENDING, "[]")) } catch (_: Exception) { JSONArray() }
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.toCandidateOrNull()?.let { pending[it.key] = it }
        }
    }

    private fun Candidate.toJson() = JSONObject().apply {
        put("url", url); put("page_url", pageUrl); put("author", author)
        put("captured_at", capturedAt); put("key", key); put("quality", quality); put("is_hls", isHls)
    }

    private fun JSONObject.toCandidateOrNull(): Candidate? = try {
        Candidate(getString("url"), optString("page_url"), optString("author"),
            optLong("captured_at", System.currentTimeMillis()), getString("key"), optInt("quality"), optBoolean("is_hls", false))
    } catch (_: Exception) { null }

    companion object {
        private const val KEY_DIRECTORY = "destination_tree_uri"
        private const val KEY_HISTORY = "download_history"
        private const val KEY_PENDING = "pending_queue"
    }
}
