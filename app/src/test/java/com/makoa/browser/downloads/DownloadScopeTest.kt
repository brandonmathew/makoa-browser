package com.makoa.browser.downloads

import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.scraper.MediaSelection
import com.makoa.browser.scraper.SiteConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v1.0.3 scope rule: only download what was specified.
 * Selection identity, queue ordering/start-now priority,
 * header propagation limits, stall naming, scraper tiers.
 */
class DownloadScopeTest {

    private fun item(
        id: Long,
        status: DownloadStatus,
        createdAtMs: Long,
        queuePriority: Long = 0,
        fileName: String = "file$id.mp4",
    ) = DownloadItem(
        id = id,
        url = "http://example.onion/v$id.mp4",
        kind = MediaKind.VIDEO_FILE,
        fileName = fileName,
        status = status,
        createdAtMs = createdAtMs,
        queuePriority = queuePriority,
    )

    @Test
    fun specifiedItemRunsNextAheadOfEarlierQueue() {
        val earlier = item(1, DownloadStatus.QUEUED, createdAtMs = 100)
        val specified = item(
            2, DownloadStatus.QUEUED, createdAtMs = 200,
            queuePriority = 1_000,
        )
        val items = listOf(earlier, specified)
        assertEquals(2L, QueueOrdering.next(items)?.id)
        assertEquals(1, QueueOrdering.positionOf(items, 2))
        assertEquals(2, QueueOrdering.positionOf(items, 1))
    }

    @Test
    fun fifoWithoutPriorityAndPausedNeverAutoRuns() {
        val first = item(1, DownloadStatus.QUEUED, createdAtMs = 100)
        val second = item(2, DownloadStatus.QUEUED, createdAtMs = 200)
        val paused = item(3, DownloadStatus.PAUSED, createdAtMs = 50)
        assertEquals(
            1L,
            QueueOrdering.next(listOf(second, paused, first))?.id,
        )
        assertNull(QueueOrdering.next(listOf(paused)))
    }

    @Test
    fun queuedDetailNamesWaitingBehind() {
        val active = item(
            1, DownloadStatus.DOWNLOADING, createdAtMs = 100,
            fileName = "other.mp4",
        )
        val queued = item(2, DownloadStatus.QUEUED, createdAtMs = 200)
        val detail = QueueOrdering.queuedDetail(
            listOf(active, queued), queued,
        )
        assertTrue(detail!!.contains("other.mp4"))
    }

    @Test
    fun stallDetailOnlyAfterThreshold() {
        assertNull(
            QueueOrdering.stallDetail(
                DownloadStatus.DOWNLOADING,
                lastProgressAtMs = 0,
                nowMs = 10_000,
            ),
        )
        val stalled = QueueOrdering.stallDetail(
            DownloadStatus.DOWNLOADING,
            lastProgressAtMs = 0,
            nowMs = 90_000,
        )
        assertTrue(stalled!!.contains("Stalled"))
        assertNull(
            QueueOrdering.stallDetail(
                DownloadStatus.PAUSED,
                lastProgressAtMs = 0,
                nowMs = 90_000,
            ),
        )
    }

    @Test
    fun headersRefererOriginAndCookieHostRestriction() {
        val headers = DownloadHeaders(
            referer = "http://example.onion/video/382985",
            cookie = "session=abc",
            cookieHost = "cdn.example.onion",
        )
        val sameHost = headers.forUrl(
            "http://cdn.example.onion/master.m3u8",
        )
        assertEquals(
            "http://example.onion/video/382985", sameHost["Referer"],
        )
        assertEquals("http://example.onion", sameHost["Origin"])
        assertEquals("session=abc", sameHost["Cookie"])

        val otherHost = headers.forUrl(
            "http://other.example.onion/segment.ts",
        )
        assertEquals(
            "http://example.onion/video/382985", otherHost["Referer"],
        )
        assertNull(otherHost["Cookie"])
    }

    @Test
    fun scraperNeverSubstitutesImageForSpecifiedVideo() {
        val config = SiteConfig()
        val imageOnly = listOf(
            DetectedMedia(
                url = "http://example.onion/thumb.jpg",
                kind = MediaKind.IMAGE,
            ),
            DetectedMedia(
                url = "http://example.onion/audio.mp3",
                kind = MediaKind.AUDIO_FILE,
            ),
        )
        assertNull(MediaSelection.choose(config, imageOnly))

        val withVideo = imageOnly + DetectedMedia(
            url = "http://example.onion/movie.mp4",
            kind = MediaKind.VIDEO_FILE,
        )
        assertEquals(
            "http://example.onion/movie.mp4",
            MediaSelection.choose(config, withVideo)?.url,
        )
    }

    @Test
    fun http403ExplainsItself() {
        val message = HttpStatusException(403).message!!
        assertTrue(message.contains("403"))
        assertTrue(message.contains("refused"))
    }
}
