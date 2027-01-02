package com.makoa.browser.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaAttributionTest {

    private val tabs = listOf(
        1L to "http://example.onion/page/2",
        2L to "http://example.onion/page/2",
        3L to "https://example.com/",
    )

    @Test
    fun sessionAttributionWinsOverSameUrlTabs() {
        // Two tabs on the same listing URL: only the session
        // mapping can attribute correctly.
        assertEquals(
            2L,
            MediaAttribution.resolveTabId(
                sessionTabId = 2L,
                pageUrl = "http://example.onion/page/2",
                tabs = tabs,
                activeTabId = 1L,
            ),
        )
    }

    @Test
    fun fallbackToPageUrlThenActive() {
        assertEquals(
            3L,
            MediaAttribution.resolveTabId(
                sessionTabId = null,
                pageUrl = "https://example.com/",
                tabs = tabs,
                activeTabId = 1L,
            ),
        )
        // Scope rule: unattributable media is dropped, never
        // assigned to the active tab.
        assertEquals(
            null,
            MediaAttribution.resolveTabId(
                sessionTabId = 99L,
                pageUrl = "http://unknown.onion/",
                tabs = tabs,
                activeTabId = 1L,
            ),
        )
    }

    @Test
    fun mergeDedupesAndEnriches() {
        val first = DetectedMedia(
            url = "http://example.onion/master.m3u8",
            kind = MediaKind.HLS,
            source = "content",
        )
        val second = DetectedMedia(
            url = "http://example.onion/master.m3u8",
            kind = MediaKind.HLS,
            mimeType = "application/vnd.apple.mpegurl",
            contentLength = 1234,
            pageTitle = "Video page",
            source = "webRequest",
        )
        val merged = MediaAttribution.merge(listOf(first), second)
        assertEquals(1, merged.size)
        assertEquals("application/vnd.apple.mpegurl", merged[0].mimeType)
        assertEquals(1234L, merged[0].contentLength)
        assertEquals("Video page", merged[0].pageTitle)

        val other = DetectedMedia(
            url = "http://example.onion/other.mp4",
            kind = MediaKind.VIDEO_FILE,
        )
        assertEquals(2, MediaAttribution.merge(merged, other).size)
    }

    @Test
    fun blobMediaIsNotDownloadable() {
        val blob = DetectedMedia(
            url = "blob:http://example.onion/1234",
            kind = MediaKind.VIDEO_FILE,
            source = "mse",
        )
        assertFalse(blob.isDownloadable)
        val hls = DetectedMedia(
            url = "http://example.onion/master.m3u8",
            kind = MediaKind.HLS,
        )
        assertTrue(hls.isDownloadable)
    }
}
