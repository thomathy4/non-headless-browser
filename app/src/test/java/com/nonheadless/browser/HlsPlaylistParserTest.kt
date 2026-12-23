package com.nonheadless.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistParserTest {
    @Test
    fun selectsHighestResolutionVariant() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=700000,RESOLUTION=640x360
            low/index.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=1280x720
            high/index.m3u8
        """.trimIndent()
        val best = HlsPlaylistParser.highestVariant(master, "https://video.twimg.com/path/master.m3u8")
        assertNotNull(best)
        assertEquals("https://video.twimg.com/path/high/index.m3u8", best!!.url)
        assertEquals(1280 * 720, best.qualityRank)
        assertFalse(best.encrypted)
    }

    @Test
    fun parsesFiniteUnencryptedMediaPlaylistAndInitSegment() {
        val media = """
            #EXTM3U
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:4.0,
            seg-1.m4s
            #EXTINF:4.0,
            seg-2.m4s
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = HlsPlaylistParser.parseMedia(media, "https://video.twimg.com/stream/playlist.m3u8")
        assertEquals("https://video.twimg.com/stream/init.mp4", parsed.initializationUrl)
        assertEquals(2, parsed.segmentUrls.size)
        assertTrue(parsed.complete)
        assertFalse(parsed.encrypted)
        assertFalse(parsed.usesByteRanges)
    }

    @Test
    fun marksEncryptedMasterSessionKeys() {
        val master = """
            #EXTM3U
            #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="key.bin"
            #EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=640x360
            media.m3u8
        """.trimIndent()
        val variant = HlsPlaylistParser.highestVariant(master, "https://video.twimg.com/master.m3u8")
        assertNotNull(variant)
        assertTrue(variant!!.encrypted)
    }

    @Test
    fun detectsByteRangePlaylistsAsUnsupported() {
        val media = """
            #EXTM3U
            #EXT-X-BYTERANGE:1000@0
            segment.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = HlsPlaylistParser.parseMedia(media, "https://video.twimg.com/stream/playlist.m3u8")
        assertTrue(parsed.usesByteRanges)
    }

    @Test
    fun marksEncryptedAndLivePlaylistsAsIneligible() {
        val media = """
            #EXTM3U
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin"
            seg.ts
        """.trimIndent()
        val parsed = HlsPlaylistParser.parseMedia(media, "https://video.twimg.com/stream/playlist.m3u8")
        assertTrue(parsed.encrypted)
        assertFalse(parsed.complete)
        assertFalse(parsed.usesByteRanges)
    }
}
