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
    val pageTitle: String? = null,
    /** "webRequest", "content", or "mse" (blob/MediaSource element). */
    val source: String = "webRequest",
    /**
     * Cookie header the page's own request carried, captured by
     * the bridge extension. In-memory only: never persisted,
     * never logged. Lets a specified download present the same
     * session the player used.
     */
    val cookieHeader: String? = null,
    val detectedAtMs: Long = System.currentTimeMillis(),
) {
    /**
     * blob: URLs only exist inside the page that created them; the
     * downloadable entry for an MSE player is the HLS/DASH playlist
     * its network requests reveal, listed separately.
     */
    val isDownloadable: Boolean
        get() = !url.startsWith("blob:", ignoreCase = true) &&
            kind != MediaKind.UNKNOWN

    val kindLabel: String
        get() = when (kind) {
            MediaKind.HLS -> "HLS stream"
            MediaKind.DASH -> "DASH stream"
            MediaKind.VIDEO_FILE -> "Video"
            MediaKind.AUDIO_FILE -> "Audio"
            MediaKind.IMAGE -> "Image"
            MediaKind.SUBTITLE -> "Subtitles"
            MediaKind.UNKNOWN -> "Media"
        }
}

/**
 * Per-tab attribution + dedupe for sniffer events. Pure and
 * unit-tested. Primary attribution is exact: content-script
 * messages carry the GeckoSession, which the engine maps to a
 * Makoa tab id. The background script relays webRequest detections
 * through the tab's content script for the same reason. Only when
 * no session is available (e.g. JS off at Safest, no content
 * script) do we fall back to page-URL matching, then active tab.
 */
object MediaAttribution {

    /**
     * Exact session first, then exact page URL, then a unique
     * same-origin tab. Returns null when nothing matches: media
     * is dropped rather than attributed to whatever tab happens
     * to be active — the list must only contain media from the
     * page it claims (v1.0.3 scope fix; the old active-tab
     * fallback could surface another page's media as this
     * page's, and a tap would download the wrong thing).
     * [activeTabId] is retained for call-site compatibility and
     * is deliberately not a fallback.
     */
    fun resolveTabId(
        sessionTabId: Long?,
        pageUrl: String?,
        tabs: List<Pair<Long, String>>,
        activeTabId: Long,
    ): Long? {
        if (sessionTabId != null && tabs.any { it.first == sessionTabId }) {
            return sessionTabId
        }
        if (pageUrl != null) {
            tabs.firstOrNull { it.second == pageUrl }?.let { return it.first }
            val origin = originOf(pageUrl)
            if (origin != null) {
                val sameOrigin = tabs.filter { originOf(it.second) == origin }
                if (sameOrigin.size == 1) return sameOrigin[0].first
            }
        }
        return null
    }

    private fun originOf(url: String): String? {
        val match = Regex("^(https?://[^/?#]+)", RegexOption.IGNORE_CASE)
            .find(url.trim()) ?: return null
        return match.groupValues[1].lowercase()
    }

    /**
     * Adds [incoming] unless the same URL is already listed; a
     * repeat detection enriches missing metadata (size/MIME/title)
     * instead of duplicating the entry. Segment URLs never reach
     * here (classifier rejects .ts), so playlist polling cannot
     * flood the list.
     */
    fun merge(
        existing: List<DetectedMedia>,
        incoming: DetectedMedia,
    ): List<DetectedMedia> {
        val index = existing.indexOfFirst { it.url == incoming.url }
        if (index < 0) return existing + incoming
        val current = existing[index]
        val merged = current.copy(
            mimeType = current.mimeType ?: incoming.mimeType,
            contentLength = current.contentLength ?: incoming.contentLength,
            pageUrl = current.pageUrl ?: incoming.pageUrl,
            pageTitle = current.pageTitle ?: incoming.pageTitle,
            kind = if (current.kind == MediaKind.UNKNOWN) {
                incoming.kind
            } else {
                current.kind
            },
            cookieHeader = current.cookieHeader ?: incoming.cookieHeader,
        )
        if (merged == current) return existing
        return existing.toMutableList().also { it[index] = merged }
    }
}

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
