package com.nonheadless.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class XFeedMediaRulesTest {
    @Test
    fun recognizesXAndTwitterFeedOrigins() {
        assertTrue(XFeedMediaRules.isXHost("https://x.com/home"))
        assertTrue(XFeedMediaRules.isXHost("https://mobile.twitter.com/home"))
        assertFalse(XFeedMediaRules.isXHost("https://notx.com/home"))
    }

    @Test
    fun acceptsDirectMp4FromXVideoCdn() {
        assertTrue(XFeedMediaRules.isDirectVideoUrl("https://video.twimg.com/ext_tw_video/123/pu/vid/avc1/720x1280/clip.mp4?tag=12"))
    }

    @Test
    fun rejectsNonXHostsAndNonVideoResources() {
        assertFalse(XFeedMediaRules.isDirectVideoUrl("https://example.com/video.mp4"))
        assertFalse(XFeedMediaRules.isDirectVideoUrl("https://video.twimg.com/image.jpg"))
        assertFalse(XFeedMediaRules.isDirectVideoUrl("http://video.twimg.com/clip.mp4"))
    }

    @Test
    fun groupsQualityVariantsByTweetVideoIdentity() {
        val low = "https://video.twimg.com/ext_tw_video/123/pu/vid/avc1/480x854/clip.mp4?tag=12"
        val high = "https://video.twimg.com/ext_tw_video/123/pu/vid/avc1/720x1280/clip.mp4?tag=12"
        assertEquals(XFeedMediaRules.groupKey(low), XFeedMediaRules.groupKey(high))
        assertTrue(XFeedMediaRules.qualityRank(high) > XFeedMediaRules.qualityRank(low))
    }

    @Test
    fun rejectsPlaylistAndBlobUrlsAsDirectFiles() {
        assertFalse(XFeedMediaRules.isDirectVideoUrl("https://video.twimg.com/ext_tw_video/123/playlist.m3u8"))
        assertFalse(XFeedMediaRules.isDirectVideoUrl("blob:https://x.com/123"))
    }
}
