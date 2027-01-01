package com.makoa.browser.downloads

import com.makoa.browser.media.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class DashManifestTest {

    @Test
    fun parsesRepresentationsAndDrm() {
        val mpd = """
            <?xml version="1.0"?>
            <MPD type="static" mediaPresentationDuration="PT10M">
              <Period>
                <AdaptationSet mimeType="video/mp4">
                  <ContentProtection schemeIdUri="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"/>
                  <Representation id="v1" bandwidth="4000000" width="1920" height="1080" codecs="avc1.640028"/>
                  <Representation id="v2" bandwidth="1000000" width="640" height="360" codecs="avc1.4d401f"/>
                </AdaptationSet>
                <AdaptationSet mimeType="audio/mp4">
                  <Representation id="a1" bandwidth="128000" codecs="mp4a.40.2"/>
                </AdaptationSet>
              </Period>
            </MPD>
        """.trimIndent()
        val info = DashManifest.parse(mpd)
        assertFalse(info.isDynamic)
        assertTrue(info.hasDrm)
        assertEquals(2, info.adaptationSetCount)
        assertEquals(3, info.representations.size)
        assertEquals(1080, info.representations[0].height)
        assertTrue(info.representations[0].label.contains("1080p"))
    }

    @Test
    fun dynamicManifestDetected() {
        val info = DashManifest.parse(
            """<MPD type="dynamic"><Period></Period></MPD>""",
        )
        assertTrue(info.isDynamic)
        assertFalse(info.hasDrm)
    }
}

class FilenamesTest {

    @Test
    fun contentDispositionVariants() {
        assertEquals(
            "movie.mp4",
            Filenames.fromContentDisposition(
                """attachment; filename="movie.mp4"""",
            ),
        )
        assertEquals(
            "my movie.mp4",
            Filenames.fromContentDisposition(
                "attachment; filename*=UTF-8''my%20movie.mp4",
            ),
        )
        assertEquals(
            "plain.mp4",
            Filenames.fromContentDisposition("attachment; filename=plain.mp4"),
        )
        assertEquals(null, Filenames.fromContentDisposition(null))
    }

    @Test
    fun sanitizeBlocksTraversalAndIllegalChars() {
        assertEquals("passwd", Filenames.sanitize("../../etc/passwd"))
        assertEquals("a_b_c.mp4", Filenames.sanitize("a:b*c.mp4"))
        assertEquals("hidden", Filenames.sanitize(".hidden"))
        assertEquals("download", Filenames.sanitize("///"))
        assertTrue(Filenames.sanitize("x".repeat(300) + ".mp4").length <= 180)
        assertTrue(Filenames.sanitize("x".repeat(300) + ".mp4").endsWith(".mp4"))
    }

    @Test
    fun uniqueNamesAvoidCollisions() {
        val existing = setOf("video.mp4", "video (1).mp4")
        assertEquals(
            "video (2).mp4",
            Filenames.unique("video.mp4") { it in existing },
        )
        assertEquals(
            "other.mp4",
            Filenames.unique("other.mp4") { it in existing },
        )
        assertEquals(
            "file (1)",
            Filenames.unique("file") { it == "file" },
        )
    }

    @Test
    fun derivePrefersDispositionThenUrlThenFallback() {
        assertEquals(
            "named.mp4",
            Filenames.derive(
                "http://example.onion/v/123",
                """attachment; filename="named.mp4"""",
                "video/mp4",
                "video",
            ),
        )
        assertEquals(
            "382985.mp4",
            Filenames.derive(
                "http://example.onion/files/382985.mp4?token=x",
                null,
                "video/mp4",
                "video",
            ),
        )
        // Extensionless URL segment becomes the stem.
        assertEquals(
            "watch.mp4",
            Filenames.derive(
                "http://example.onion/watch",
                null,
                "video/mp4",
                "video",
            ),
        )
        // No usable segment at all: fallback stem + MIME extension.
        assertEquals(
            "video.mp4",
            Filenames.derive(
                "http://example.onion/",
                null,
                "video/mp4",
                "video",
            ),
        )
    }

    @Test
    fun withExtensionRules() {
        assertEquals("a.mp4", Filenames.withExtension("a", "mp4"))
        assertEquals("a.mp4", Filenames.withExtension("a.mp4", "mp4"))
        assertEquals("a.ts", Filenames.withExtension("a.ts", "mp4"))
        assertEquals(
            "a.mp4",
            Filenames.withExtension("a.ts", "mp4", replace = true),
        )
    }
}

class DownloadStateMachineTest {

    @Test
    fun legalTransitions() {
        assertTrue(
            DownloadStateMachine.canTransition(
                DownloadStatus.QUEUED, DownloadStatus.DOWNLOADING,
            ),
        )
        assertTrue(
            DownloadStateMachine.canTransition(
                DownloadStatus.DOWNLOADING, DownloadStatus.PAUSED,
            ),
        )
        assertTrue(
            DownloadStateMachine.canTransition(
                DownloadStatus.PAUSED, DownloadStatus.QUEUED,
            ),
        )
        assertTrue(
            DownloadStateMachine.canTransition(
                DownloadStatus.FAILED, DownloadStatus.QUEUED,
            ),
        )
        assertTrue(
            DownloadStateMachine.canTransition(
                DownloadStatus.FINALIZING, DownloadStatus.COMPLETED,
            ),
        )
    }

    @Test
    fun completedIsTerminal() {
        for (to in DownloadStatus.entries) {
            if (to == DownloadStatus.COMPLETED) continue
            assertFalse(
                "COMPLETED -> $to must be illegal",
                DownloadStateMachine.canTransition(
                    DownloadStatus.COMPLETED, to,
                ),
            )
        }
        // A partial can never jump straight to completed.
        assertFalse(
            DownloadStateMachine.canTransition(
                DownloadStatus.DOWNLOADING, DownloadStatus.COMPLETED,
            ),
        )
        assertFalse(
            DownloadStateMachine.canTransition(
                DownloadStatus.QUEUED, DownloadStatus.COMPLETED,
            ),
        )
    }

    @Test
    fun progressAndEta() {
        val item = DownloadItem(
            id = 1,
            url = "http://example.onion/v.mp4",
            kind = MediaKind.VIDEO_FILE,
            fileName = "v.mp4",
            status = DownloadStatus.DOWNLOADING,
            bytesDownloaded = 500,
            totalBytes = 1000,
            speedBytesPerSec = 100,
        )
        assertEquals(0.5f, item.progressFraction!!, 0.001f)
        assertEquals(5L, item.etaSeconds)
        val hls = item.copy(
            bytesDownloaded = 0,
            totalBytes = -1,
            segmentsDone = 3,
            segmentsTotal = 12,
        )
        assertEquals(0.25f, hls.progressFraction!!, 0.001f)
    }

    @Test
    fun contentTypeVerificationRejectsHtmlForMedia() {
        try {
            MediaContentVerification.verify(
                MediaKind.VIDEO_FILE, "text/html; charset=utf-8",
            )
            fail("HTML for a video download must fail verification")
        } catch (expected: IOException) {
            // expected
        }
        // Real media types and unknown types pass.
        MediaContentVerification.verify(MediaKind.VIDEO_FILE, "video/mp4")
        MediaContentVerification.verify(MediaKind.IMAGE, null)
        MediaContentVerification.verify(
            MediaKind.UNKNOWN, "text/html",
        )
    }
}
