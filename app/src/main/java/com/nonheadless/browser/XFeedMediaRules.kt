package com.nonheadless.browser

import java.net.URI
import java.util.Locale

/** URL and variant rules for media explicitly exposed by the X feed. */
object XFeedMediaRules {
    fun isXHost(rawUrl: String?): Boolean {
        val host = host(rawUrl) ?: return false
        return host == "x.com" || host.endsWith(".x.com") ||
            host == "twitter.com" || host.endsWith(".twitter.com")
    }

    fun isDirectVideoUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl) } catch (_: Exception) { return false }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        if (uri.scheme != "https" || host != "video.twimg.com") return false
        val path = uri.path?.lowercase(Locale.ROOT) ?: return false
        return path.endsWith(".mp4") &&
            (path.contains("/ext_tw_video/") || path.contains("/amplify_video/") ||
                path.contains("/tweet_video/") || path.contains("/video/"))
    }

    fun isHlsPlaylistUrl(rawUrl: String): Boolean {
        val uri = try { URI(rawUrl) } catch (_: Exception) { return false }
        return uri.scheme == "https" && uri.host.equals("video.twimg.com", ignoreCase = true) &&
            uri.path?.endsWith(".m3u8", ignoreCase = true) == true
    }

    fun groupKey(rawUrl: String): String {
        val uri = URI(rawUrl)
        val path = uri.path.orEmpty()
        val markerIndex = listOf("/pu/vid/", "/vid/")
            .map { path.indexOf(it) }
            .filter { it >= 0 }
            .minOrNull()
        val identityPath = markerIndex?.let { path.substring(0, it) } ?: path.substringBeforeLast('/')
        return "${uri.host?.lowercase(Locale.ROOT)}$identityPath"
    }

    fun qualityRank(rawUrl: String): Int {
        val path = try { URI(rawUrl).path.orEmpty() } catch (_: Exception) { return 0 }
        val match = Regex("(?:^|/)(\\d{2,5})x(\\d{2,5})(?:/|$)").find(path) ?: return 0
        val width = match.groupValues[1].toIntOrNull() ?: return 0
        val height = match.groupValues[2].toIntOrNull() ?: return 0
        return width * height
    }

    private fun host(rawUrl: String?): String? = try {
        URI(rawUrl).host?.lowercase(Locale.ROOT)
    } catch (_: Exception) {
        null
    }
}
