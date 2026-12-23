package com.nonheadless.browser

import java.net.URI

/** Minimal parser for unencrypted, finite HLS playlists used by X video resources. */
object HlsPlaylistParser {
    data class Variant(val url: String, val qualityRank: Int, val bandwidth: Long, val encrypted: Boolean)
    data class MediaPlaylist(
        val segmentUrls: List<String>,
        val initializationUrl: String?,
        val encrypted: Boolean,
        val complete: Boolean,
        val usesByteRanges: Boolean
    )

    fun highestVariant(content: String, baseUrl: String): Variant? {
        val lines = content.lineSequence().map { it.trim() }.toList()
        val variants = mutableListOf<Variant>()
        var pendingRank = 0
        var pendingBandwidth = 0L
        var pendingVariant = false
        var encryptedSessionKey = false
        for (line in lines) {
            if (line.startsWith("#EXT-X-SESSION-KEY:", ignoreCase = true)) {
                val method = Regex("METHOD=([^,]+)", RegexOption.IGNORE_CASE)
                    .find(line)?.groupValues?.get(1)?.trim('"') ?: "UNKNOWN"
                if (!method.equals("NONE", ignoreCase = true)) encryptedSessionKey = true
            } else if (line.startsWith("#EXT-X-STREAM-INF:", ignoreCase = true)) {
                val attributes = line.substringAfter(':')
                val resolution = Regex("RESOLUTION=(\\d+)x(\\d+)", RegexOption.IGNORE_CASE).find(attributes)
                val width = resolution?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val height = resolution?.groupValues?.get(2)?.toIntOrNull() ?: 0
                pendingRank = width * height
                pendingBandwidth = Regex("(?:AVERAGE-BANDWIDTH|BANDWIDTH)=(\\d+)", RegexOption.IGNORE_CASE)
                    .find(attributes)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                pendingVariant = true
            } else if (line.isNotEmpty() && !line.startsWith('#') && pendingVariant) {
                variants.add(Variant(resolve(baseUrl, line), pendingRank, pendingBandwidth, encryptedSessionKey))
                pendingRank = 0
                pendingBandwidth = 0L
                pendingVariant = false
            }
        }
        return variants.maxWithOrNull(compareBy<Variant> { it.qualityRank }.thenBy { it.bandwidth })
    }

    fun parseMedia(content: String, baseUrl: String): MediaPlaylist {
        val segments = mutableListOf<String>()
        var initializationUrl: String? = null
        var encrypted = false
        var complete = false
        var usesByteRanges = false
        for (line in content.lineSequence().map { it.trim() }) {
            when {
                line.startsWith("#EXT-X-KEY:", ignoreCase = true) -> {
                    val method = Regex("METHOD=([^,]+)", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)?.trim('"') ?: "UNKNOWN"
                    if (!method.equals("NONE", ignoreCase = true)) encrypted = true
                }
                line.startsWith("#EXT-X-MAP:", ignoreCase = true) -> {
                    if (line.contains("BYTERANGE=", ignoreCase = true)) usesByteRanges = true
                    val raw = Regex("URI=\"([^\"]+)\"", RegexOption.IGNORE_CASE)
                        .find(line)?.groupValues?.get(1)
                    if (raw != null) initializationUrl = resolve(baseUrl, raw)
                }
                line.startsWith("#EXT-X-BYTERANGE:", ignoreCase = true) -> usesByteRanges = true
                line.equals("#EXT-X-ENDLIST", ignoreCase = true) -> complete = true
                line.isNotEmpty() && !line.startsWith('#') -> segments.add(resolve(baseUrl, line))
            }
        }
        return MediaPlaylist(segments, initializationUrl, encrypted, complete, usesByteRanges)
    }

    private fun resolve(baseUrl: String, reference: String): String = URI(baseUrl).resolve(reference).toString()
}
