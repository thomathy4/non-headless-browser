package com.nonheadless.browser

import java.net.URI
import java.util.Locale

/**
 * Conservative URL rules for general (non-X) video candidates.
 * Only HTTPS direct media and simple HLS playlists are accepted.
 * This is intentionally narrower than a full media extractor.
 */
object VideoMediaRules {

    private val directExtensions = setOf(".mp4", ".webm", ".m4v", ".mov", ".mkv")

    fun isDirectVideoUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl) } catch (_: Exception) { return false }
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (host == "localhost" || host.endsWith(".local")) return false
        val path = (uri.path ?: "").lowercase(Locale.ROOT)
        if (directExtensions.any { path.endsWith(it) }) return true
        // Common progressive-media path markers (still require a video-like path segment)
        if (path.contains("/video/") && path.contains(".mp4")) return true
        if (path.contains("/media/") && path.endsWith(".mp4")) return true
        return false
    }

    fun isHlsPlaylistUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl) } catch (_: Exception) { return false }
        if (uri.scheme?.lowercase(Locale.ROOT) != "https") return false
        val path = (uri.path ?: "").lowercase(Locale.ROOT)
        return path.endsWith(".m3u8")
    }

    fun isVideoCandidate(rawUrl: String): Boolean =
        isDirectVideoUrl(rawUrl) || isHlsPlaylistUrl(rawUrl)

    /** Stable identity for deduplication across quality variants when possible. */
    fun groupKey(rawUrl: String): String {
        val uri = try { URI(rawUrl) } catch (_: Exception) { return rawUrl }
        val host = uri.host?.lowercase(Locale.ROOT).orEmpty()
        val path = uri.path.orEmpty()
        // Strip common quality / bitrate path segments for grouping
        val stripped = path
            .replace(Regex("/\\d{2,5}x\\d{2,5}/"), "/")
            .replace(Regex("/\\d{3,8}k?/"), "/")
            .substringBeforeLast('?')
        return "$host$stripped"
    }

    fun qualityRank(rawUrl: String): Int {
        val path = try { URI(rawUrl).path.orEmpty() } catch (_: Exception) { return 0 }
        val match = Regex("(?:^|/)(\\d{2,5})x(\\d{2,5})(?:/|$)").find(path) ?: return 0
        val width = match.groupValues[1].toIntOrNull() ?: return 0
        val height = match.groupValues[2].toIntOrNull() ?: return 0
        return width * height
    }

    fun guessExtension(rawUrl: String, isHls: Boolean): String {
        if (isHls) return "mp4"
        val path = try { URI(rawUrl).path?.lowercase(Locale.ROOT).orEmpty() } catch (_: Exception) { "" }
        return when {
            path.endsWith(".webm") -> "webm"
            path.endsWith(".m4v") -> "m4v"
            path.endsWith(".mov") -> "mov"
            path.endsWith(".mkv") -> "mkv"
            else -> "mp4"
        }
    }

    fun mimeForExtension(ext: String): String = when (ext) {
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mov" -> "video/quicktime"
        "m4v" -> "video/x-m4v"
        "ts" -> "video/mp2t"
        else -> "video/mp4"
    }
}
