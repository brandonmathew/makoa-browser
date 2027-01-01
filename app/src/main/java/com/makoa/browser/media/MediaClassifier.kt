package com.makoa.browser.media

/** Media kinds the sniffer/scraper care about. */
enum class MediaKind {
    HLS,
    DASH,
    VIDEO_FILE,
    AUDIO_FILE,
    IMAGE,
    SUBTITLE,
    UNKNOWN,
}

data class DetectedMedia(
    val url: String,
    val kind: MediaKind,
    val mimeType: String? = null,
    val contentLength: Long? = null,
    /** Page the media was detected on. In-memory only, never logged. */
    val pageUrl: String? = null,
    val detectedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Classifies a request URL / MIME type as media. Pure and
 * unit-tested; the WebExtension does the observing, this decides
 * what counts. Query strings and fragments are ignored for
 * extension matching (signed URLs still classify).
 */
object MediaClassifier {

    private val videoExt = setOf("mp4", "m4v", "webm", "mov", "mkv", "avi", "3gp")
    private val audioExt = setOf("mp3", "m4a", "aac", "ogg", "opus", "wav", "flac")
    private val imageExt = setOf("jpg", "jpeg", "png", "gif", "webp", "avif", "bmp", "svg")
    private val subtitleExt = setOf("vtt", "srt")

    fun classify(url: String, mimeType: String? = null): MediaKind {
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()
        when (mime) {
            "application/vnd.apple.mpegurl", "application/x-mpegurl",
            "audio/mpegurl", "audio/x-mpegurl",
            -> return MediaKind.HLS
            "application/dash+xml" -> return MediaKind.DASH
        }
        if (mime != null) {
            when {
                mime.startsWith("video/") -> return MediaKind.VIDEO_FILE
                mime.startsWith("audio/") -> return MediaKind.AUDIO_FILE
                mime.startsWith("image/") -> return MediaKind.IMAGE
                mime == "text/vtt" -> return MediaKind.SUBTITLE
            }
        }

        val path = url.substringBefore('?').substringBefore('#').lowercase()
        val ext = path.substringAfterLast('.', "")
        return when (ext) {
            "m3u8" -> MediaKind.HLS
            "mpd" -> MediaKind.DASH
            in videoExt -> MediaKind.VIDEO_FILE
            in audioExt -> MediaKind.AUDIO_FILE
            in imageExt -> MediaKind.IMAGE
            in subtitleExt -> MediaKind.SUBTITLE
            // MPEG-TS segments are stream parts, not standalone media;
            // the HLS playlist that references them is the detection.
            else -> MediaKind.UNKNOWN
        }
    }

    fun isMedia(url: String, mimeType: String? = null): Boolean =
        classify(url, mimeType) != MediaKind.UNKNOWN
}
