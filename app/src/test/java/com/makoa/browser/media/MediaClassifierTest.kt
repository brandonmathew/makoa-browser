package com.makoa.browser.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaClassifierTest {

    @Test
    fun `classifies hls by extension and mime`() {
        assertEquals(
            MediaKind.HLS,
            MediaClassifier.classify("https://cdn.example.com/master.m3u8?token=abc"),
        )
        assertEquals(
            MediaKind.HLS,
            MediaClassifier.classify("https://cdn.example.com/stream", "application/vnd.apple.mpegurl"),
        )
    }

    @Test
    fun `classifies dash manifest`() {
        assertEquals(
            MediaKind.DASH,
            MediaClassifier.classify("https://cdn.example.com/manifest.mpd"),
        )
        assertEquals(
            MediaKind.DASH,
            MediaClassifier.classify("https://cdn.example.com/x", "application/dash+xml"),
        )
    }

    @Test
    fun `classifies direct video audio image subtitle`() {
        assertEquals(MediaKind.VIDEO_FILE, MediaClassifier.classify("http://x.onion/video/382985.mp4"))
        assertEquals(MediaKind.VIDEO_FILE, MediaClassifier.classify("https://x/v.webm"))
        assertEquals(MediaKind.AUDIO_FILE, MediaClassifier.classify("https://x/a.mp3"))
        assertEquals(MediaKind.IMAGE, MediaClassifier.classify("https://x/i.jpg?width=800"))
        assertEquals(MediaKind.SUBTITLE, MediaClassifier.classify("https://x/subs.en.vtt"))
    }

    @Test
    fun `mime wins over misleading extension`() {
        assertEquals(
            MediaKind.HLS,
            MediaClassifier.classify("https://x/file.mp4", "application/x-mpegurl"),
        )
    }

    @Test
    fun `segments and pages are not standalone media`() {
        assertEquals(MediaKind.UNKNOWN, MediaClassifier.classify("https://x/seg001.ts"))
        assertEquals(MediaKind.UNKNOWN, MediaClassifier.classify("https://x/page/2"))
        assertEquals(MediaKind.UNKNOWN, MediaClassifier.classify("https://x/app.js"))
    }
}
