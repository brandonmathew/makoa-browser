package com.makoa.browser.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsPlaylistTest {

    private val master = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio",NAME="English",DEFAULT=YES,LANGUAGE="en",URI="audio/en.m3u8"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English subs",URI="subs/en.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=640x360,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="audio"
        360p/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=5000000,AVERAGE-BANDWIDTH=4500000,RESOLUTION=1920x1080,FRAME-RATE=30.000,CODECS="avc1.640028,mp4a.40.2",AUDIO="audio",SUBTITLES="subs"
        https://cdn.example.com/1080p/index.m3u8?token=abc
        #EXT-X-STREAM-INF:BANDWIDTH=2000000,RESOLUTION=1280x720
        720p/index.m3u8
    """.trimIndent()

    @Test
    fun masterParsesVariantsAndRenditions() {
        val parsed = HlsPlaylist.parseMaster(
            master,
            "http://example.onion/video/382985/master.m3u8",
        )
        assertEquals(3, parsed.variants.size)
        assertEquals(2, parsed.renditions.size)
        assertFalse(parsed.hasDrm)
        val best = parsed.bestVariant()!!
        assertEquals(1080, best.height)
        assertEquals("https://cdn.example.com/1080p/index.m3u8?token=abc", best.uri)
        assertTrue(best.label.contains("1080p"))
        // Relative variant resolves against the onion base.
        assertEquals(
            "http://example.onion/video/382985/360p/index.m3u8",
            parsed.variants[0].uri,
        )
        val audio = parsed.audioRenditionFor(best)
        assertEquals("English", audio?.name)
        assertEquals(
            "http://example.onion/video/382985/audio/en.m3u8",
            audio?.uri,
        )
        assertEquals(
            listOf(1080, 720, 360),
            parsed.variantsByQuality().map { it.height },
        )
    }

    @Test
    fun masterDetectsDrmSessionKey() {
        val drm = """
            #EXTM3U
            #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="skd://key",KEYFORMAT="com.apple.streamingkeydelivery"
            #EXT-X-STREAM-INF:BANDWIDTH=1000000
            index.m3u8
        """.trimIndent()
        assertTrue(
            HlsPlaylist.parseMaster(drm, "https://example.com/m.m3u8").hasDrm,
        )
    }

    private val media = """
        #EXTM3U
        #EXT-X-VERSION:6
        #EXT-X-TARGETDURATION:6
        #EXT-X-MEDIA-SEQUENCE:42
        #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x0000000000000000000000000000002a
        #EXTINF:6.006,
        seg42.ts
        #EXTINF:6.006,
        seg43.ts
        #EXT-X-DISCONTINUITY
        #EXT-X-KEY:METHOD=NONE
        #EXTINF:4.5,
        seg44.ts
        #EXT-X-ENDLIST
    """.trimIndent()

    @Test
    fun mediaParsesSegmentsKeysAndSequence() {
        val parsed = HlsPlaylist.parseMedia(
            media,
            "http://example.onion/v/1/index.m3u8",
        )
        assertEquals(3, parsed.segments.size)
        assertFalse(parsed.isLive)
        assertFalse(parsed.hasDrm)
        assertEquals(42L, parsed.mediaSequenceStart)
        assertEquals(42L, parsed.segments[0].mediaSequence)
        assertEquals(
            "http://example.onion/v/1/seg42.ts",
            parsed.segments[0].uri,
        )
        val key = parsed.segments[0].key!!
        assertTrue(key.isAes128)
        assertFalse(key.isDrm)
        assertEquals("http://example.onion/v/1/key.bin", key.uri)
        // Explicit IV wins.
        val iv = HlsPlaylist.ivForSegment(key, 42)
        assertEquals(0x2a, iv[15].toInt())
        // Third segment: discontinuity + key cleared.
        assertTrue(parsed.segments[2].discontinuityBefore)
        assertEquals(null, parsed.segments[2].key)
    }

    @Test
    fun ivFallsBackToMediaSequence() {
        val key = HlsKey(method = "AES-128", uri = "k", ivHex = null)
        val iv = HlsPlaylist.ivForSegment(key, 0x0102030405L)
        assertEquals(1, iv[11].toInt())
        assertEquals(2, iv[12].toInt())
        assertEquals(5, iv[15].toInt())
        assertEquals(0, iv[0].toInt())
    }

    @Test
    fun mediaParsesByteRangesAndInitSegment() {
        val fmp4 = """
            #EXTM3U
            #EXT-X-TARGETDURATION:4
            #EXT-X-MAP:URI="init.mp4",BYTERANGE="720@0"
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:100000@720
            media.mp4
            #EXTINF:4.0,
            #EXT-X-BYTERANGE:90000
            media.mp4
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = HlsPlaylist.parseMedia(fmp4, "https://example.com/v/i.m3u8")
        assertEquals("https://example.com/v/init.mp4", parsed.initSegmentUri)
        assertEquals(720L, parsed.initByteRangeLength)
        assertEquals(100000L, parsed.segments[0].byteRangeLength)
        assertEquals(720L, parsed.segments[0].byteRangeOffset)
        // Omitted offset continues from previous range end.
        assertEquals(90000L, parsed.segments[1].byteRangeLength)
        assertEquals(100720L, parsed.segments[1].byteRangeOffset)
    }

    @Test
    fun livePlaylistWithoutEndlistIsLive() {
        val live = """
            #EXTM3U
            #EXT-X-TARGETDURATION:6
            #EXTINF:6.0,
            seg1.ts
        """.trimIndent()
        assertTrue(
            HlsPlaylist.parseMedia(live, "https://example.com/i.m3u8").isLive,
        )
    }

    @Test
    fun sampleAesIsDrm() {
        val drm = """
            #EXTM3U
            #EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://x",KEYFORMAT="com.apple.streamingkeydelivery"
            #EXTINF:6.0,
            seg.ts
            #EXT-X-ENDLIST
        """.trimIndent()
        val parsed = HlsPlaylist.parseMedia(drm, "https://example.com/i.m3u8")
        assertTrue(parsed.hasDrm)
        assertTrue(parsed.segments[0].key!!.isDrm)
    }

    @Test
    fun attributesHandleQuotedCommas() {
        val attrs = HlsPlaylist.parseAttributes(
            """BANDWIDTH=100,CODECS="avc1.640028,mp4a.40.2",AUDIO="a"""",
        )
        assertEquals("100", attrs["BANDWIDTH"])
        assertEquals("avc1.640028,mp4a.40.2", attrs["CODECS"])
        assertEquals("a", attrs["AUDIO"])
    }
}
