package com.makoa.browser.downloads

import com.makoa.browser.media.MediaKind
import java.io.IOException
import java.util.Locale

enum class DownloadStatus {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    /** All bytes fetched; remuxing/copying to the save folder. */
    FINALIZING,
    COMPLETED,
    FAILED,
    CANCELED,
    ;

    val isActive: Boolean
        get() = this == QUEUED || this == DOWNLOADING || this == FINALIZING
    val isTerminal: Boolean
        get() = this == COMPLETED || this == CANCELED

    companion object {
        fun fromName(name: String?): DownloadStatus =
            entries.firstOrNull { it.name == name } ?: FAILED
    }
}

/**
 * Legal download state transitions. Pure and unit-tested; the
 * engine must go through [canTransition] so e.g. a completed
 * download can never silently flip back to downloading, and a
 * partial file is never presented as complete.
 */
object DownloadStateMachine {
    private val allowed: Map<DownloadStatus, Set<DownloadStatus>> = mapOf(
        DownloadStatus.QUEUED to setOf(
            DownloadStatus.DOWNLOADING,
            DownloadStatus.PAUSED,
            DownloadStatus.CANCELED,
            DownloadStatus.FAILED,
        ),
        DownloadStatus.DOWNLOADING to setOf(
            DownloadStatus.PAUSED,
            DownloadStatus.FINALIZING,
            DownloadStatus.FAILED,
            DownloadStatus.CANCELED,
            DownloadStatus.QUEUED, // re-queue after Tor loss
        ),
        DownloadStatus.PAUSED to setOf(
            DownloadStatus.QUEUED,
            DownloadStatus.CANCELED,
            DownloadStatus.FAILED,
        ),
        DownloadStatus.FINALIZING to setOf(
            DownloadStatus.COMPLETED,
            DownloadStatus.FAILED,
            DownloadStatus.CANCELED,
        ),
        DownloadStatus.FAILED to setOf(
            DownloadStatus.QUEUED, // retry
            DownloadStatus.CANCELED,
        ),
        DownloadStatus.COMPLETED to emptySet(),
        DownloadStatus.CANCELED to setOf(DownloadStatus.QUEUED), // restart
    )

    fun canTransition(from: DownloadStatus, to: DownloadStatus): Boolean =
        from == to || allowed[from]?.contains(to) == true
}

/** One download as the UI and persistence see it. */
data class DownloadItem(
    val id: Long,
    val url: String,
    val kind: MediaKind,
    val fileName: String,
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val bytesDownloaded: Long = 0,
    /** Total bytes when known (direct) or estimated (HLS segments). */
    val totalBytes: Long = -1,
    val segmentsDone: Int = 0,
    val segmentsTotal: Int = 0,
    val speedBytesPerSec: Long = 0,
    /** User-facing error; never contains the URL (redaction rule). */
    val error: String? = null,
    /** Note e.g. "Saved as .ts — MP4 remux unavailable for this stream". */
    val note: String? = null,
    /** Final file URI (SAF document or file://), when completed. */
    val savedUri: String? = null,
    val mimeType: String? = null,
    val pageTitle: String? = null,
    /** Chosen HLS variant URI; null = best variant at run time. */
    val variantUri: String? = null,
    val createdAtMs: Long = System.currentTimeMillis(),
    val completedAtMs: Long = 0,
    /** Higher runs sooner; a fresh manual tap / Start now sets it. */
    val queuePriority: Long = 0,
    /**
     * Live queue/phase detail computed by the engine (position,
     * waiting-behind, connecting, stalled). Display only.
     */
    val detail: String? = null,
) {
    /** 0..1 progress, or null when indeterminate. */
    val progressFraction: Float?
        get() = when {
            status == DownloadStatus.COMPLETED -> 1f
            segmentsTotal > 0 -> segmentsDone.toFloat() / segmentsTotal
            totalBytes > 0 -> (bytesDownloaded.toFloat() / totalBytes).coerceIn(0f, 1f)
            else -> null
        }

    val etaSeconds: Long?
        get() {
            if (speedBytesPerSec <= 0) return null
            val remaining = when {
                totalBytes > bytesDownloaded -> totalBytes - bytesDownloaded
                else -> return null
            }
            return remaining / speedBytesPerSec
        }
}

object DownloadFormat {
    fun bytes(count: Long): String = when {
        count < 0 -> "unknown size"
        count < 1_000 -> "$count B"
        count < 100_000 -> String.format(Locale.US, "%.1f KB", count / 1_000.0)
        count < 1_000_000 -> String.format(Locale.US, "%.0f KB", count / 1_000.0)
        count < 1_000_000_000 ->
            String.format(Locale.US, "%.1f MB", count / 1_000_000.0)
        else -> String.format(Locale.US, "%.2f GB", count / 1_000_000_000.0)
    }

    fun speed(bytesPerSec: Long): String =
        // Non-breaking space so "850 KB/s" never wraps mid-unit.
        if (bytesPerSec <= 0) "" else "${bytes(bytesPerSec).replace(' ', '\u00A0')}/s"

    fun eta(seconds: Long?): String {
        if (seconds == null || seconds < 0) return ""
        return when {
            seconds < 60 -> "${seconds}s left"
            seconds < 3600 -> "${seconds / 60}m ${seconds % 60}s left"
            else -> "${seconds / 3600}h ${(seconds % 3600) / 60}m left"
        }
    }

    fun statusLabel(item: DownloadItem): String = when (item.status) {
        DownloadStatus.QUEUED -> "Queued"
        DownloadStatus.DOWNLOADING -> "Downloading"
        DownloadStatus.PAUSED -> "Paused"
        DownloadStatus.FINALIZING -> "Finishing"
        DownloadStatus.COMPLETED -> "Completed"
        DownloadStatus.FAILED -> "Failed"
        DownloadStatus.CANCELED -> "Canceled"
    }
}

/**
 * 200/content-type verification: a media download that returns an
 * HTML page (login wall, error page, captive portal) is a
 * failure, not a saved "video". Pure and unit-tested.
 */
object MediaContentVerification {
    fun verify(kind: MediaKind, contentType: String?) {
        val mime = contentType?.substringBefore(';')?.trim()?.lowercase()
            ?: return
        val looksLikeWebPage = mime == "text/html" ||
            mime == "application/xhtml+xml"
        if (looksLikeWebPage && kind != MediaKind.UNKNOWN) {
            throw IOException(
                "Server returned a web page instead of media " +
                    "(login wall or error page)",
            )
        }
    }
}

/**
 * Queue ordering (v1.0.3 scope rule): the item the user just
 * specified runs next — manual enqueue and Start now carry a
 * fresh [DownloadItem.queuePriority]; everything else is FIFO.
 * Pure and unit-tested.
 */
object QueueOrdering {
    fun next(items: List<DownloadItem>): DownloadItem? =
        items.filter { it.status == DownloadStatus.QUEUED }
            .sortedWith(
                compareByDescending<DownloadItem> { it.queuePriority }
                    .thenBy { it.createdAtMs },
            )
            .firstOrNull()

    /** 1-based position among queued items, or null if not queued. */
    fun positionOf(items: List<DownloadItem>, id: Long): Int? {
        val queued = items.filter { it.status == DownloadStatus.QUEUED }
            .sortedWith(
                compareByDescending<DownloadItem> { it.queuePriority }
                    .thenBy { it.createdAtMs },
            )
        val index = queued.indexOfFirst { it.id == id }
        return if (index < 0) null else index + 1
    }

    fun queuedDetail(items: List<DownloadItem>, item: DownloadItem): String? {
        if (item.status != DownloadStatus.QUEUED) return null
        val position = positionOf(items, item.id) ?: return null
        val active = items.firstOrNull {
            it.status == DownloadStatus.DOWNLOADING ||
                it.status == DownloadStatus.FINALIZING
        }
        return when {
            position == 1 && active == null -> "Next in queue"
            position == 1 && active != null ->
                "Next — waiting for \u201C${active.fileName}\u201D"
            else -> "Queue position $position"
        }
    }

    /** Named stall state; null while data is flowing. */
    fun stallDetail(
        status: DownloadStatus,
        lastProgressAtMs: Long,
        nowMs: Long,
        stallAfterMs: Long = 45_000,
    ): String? {
        if (status != DownloadStatus.DOWNLOADING) return null
        val idleMs = nowMs - lastProgressAtMs
        if (idleMs < stallAfterMs) return null
        return "Stalled — no data for ${idleMs / 1000}s " +
            "(slow Tor circuit or server); Pause/Cancel to stop it"
    }
}

/**
 * Headers for a specified download, captured at detection time.
 * Referer/Origin identify the page the user was on; Cookie is
 * sent ONLY to the host the captured request went to. Held in
 * memory only — never persisted (page URLs and cookies do not
 * belong in the downloads database) and never logged.
 */
data class DownloadHeaders(
    val referer: String? = null,
    val cookie: String? = null,
    /** Host the cookie was captured for. */
    val cookieHost: String? = null,
) {
    fun forUrl(url: String): Map<String, String> {
        val headers = mutableMapOf<String, String>()
        referer?.takeIf { it.isNotBlank() }?.let { ref ->
            headers["Referer"] = ref
            originOf(ref)?.let { headers["Origin"] = it }
        }
        val host = hostOf(url)
        if (!cookie.isNullOrBlank() && host != null &&
            cookieHost != null && host.equals(cookieHost, ignoreCase = true)
        ) {
            headers["Cookie"] = cookie
        }
        return headers
    }

    companion object {
        fun hostOf(url: String): String? =
            Regex("^https?://([^/?#:]+)", RegexOption.IGNORE_CASE)
                .find(url.trim())?.groupValues?.get(1)

        fun originOf(url: String): String? =
            Regex("^(https?://[^/?#]+)", RegexOption.IGNORE_CASE)
                .find(url.trim())?.groupValues?.get(1)
    }
}
