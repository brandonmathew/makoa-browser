package com.makoa.browser.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.makoa.browser.downloads.DownloadFormat
import com.makoa.browser.downloads.DownloadItem
import com.makoa.browser.downloads.DownloadStatus
import com.makoa.browser.downloads.HlsMasterPlaylist
import com.makoa.browser.downloads.HlsVariant
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaSpacing

/**
 * Downloads screen: active/paused/completed/failed in one list,
 * sequential queue, all traffic over Tor. Records are
 * user-clearable and are not browsing history.
 */
@Composable
fun DownloadsScreen(
    downloads: List<DownloadItem>,
    torState: TorState,
    saveFolderLabel: String,
    onBack: () -> Unit,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onStartNow: (Long) -> Unit = {},
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onOpen: (DownloadItem) -> Unit,
    onClearFinished: () -> Unit,
    onChooseFolder: () -> Unit,
) {
    MakoaScreen(title = "Downloads", onBack = onBack) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        ) {
            Column(modifier = Modifier.padding(MakoaSpacing.md)) {
                Text(
                    text = "Save folder",
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = saveFolderLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(MakoaSpacing.sm))
                OutlinedButton(onClick = onChooseFolder) {
                    Text("Choose folder", maxLines = 1)
                }
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = "Downloads go through Tor only. If Tor " +
                        "disconnects, downloads pause — they never " +
                        "continue on a direct connection.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))

        if (torState !is TorState.On &&
            downloads.any { it.status.isActive || it.status == DownloadStatus.PAUSED }
        ) {
            Text(
                text = "Tor is not connected. Active downloads are " +
                    "paused until Tor is back.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(MakoaSpacing.md))
        }

        if (downloads.isEmpty()) {
            EmptyState(
                title = "No downloads yet",
                body = "Detected media on a page shows a badge in " +
                    "the toolbar. Tap it to download a stream or file.",
            )
        } else {
            downloads.forEach { item ->
                DownloadRow(
                    item = item,
                    onPause = onPause,
                    onResume = onResume,
                    onStartNow = onStartNow,
                    onRetry = onRetry,
                    onCancel = onCancel,
                    onDelete = onDelete,
                    onOpen = onOpen,
                )
                Spacer(Modifier.height(MakoaSpacing.sm))
            }
            if (downloads.any {
                    it.status == DownloadStatus.COMPLETED ||
                        it.status == DownloadStatus.FAILED ||
                        it.status == DownloadStatus.CANCELED
                }
            ) {
                Spacer(Modifier.height(MakoaSpacing.sm))
                OutlinedButton(
                    onClick = onClearFinished,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Clear finished downloads", maxLines = 1)
                }
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = "Clearing removes the list entries only, " +
                        "not the saved files.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DownloadRow(
    item: DownloadItem,
    onPause: (Long) -> Unit,
    onResume: (Long) -> Unit,
    onStartNow: (Long) -> Unit,
    onRetry: (Long) -> Unit,
    onCancel: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    onOpen: (DownloadItem) -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(modifier = Modifier.padding(MakoaSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.fileName,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = downloadSubtitle(item),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when (item.status) {
                    DownloadStatus.COMPLETED -> Icon(
                        Icons.Filled.Check,
                        contentDescription = "Completed",
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    DownloadStatus.FAILED -> Icon(
                        Icons.Filled.Close,
                        contentDescription = "Failed",
                        tint = MaterialTheme.colorScheme.error,
                    )
                    else -> {}
                }
            }

            if (item.status.isActive || item.status == DownloadStatus.PAUSED) {
                Spacer(Modifier.height(MakoaSpacing.sm))
                val fraction = item.progressFraction
                if (fraction != null) {
                    LinearProgressIndicator(
                        progress = { fraction },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else if (item.status == DownloadStatus.DOWNLOADING) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                val progressLabel = downloadProgressLabel(item)
                if (progressLabel.isNotBlank()) {
                    Spacer(Modifier.height(MakoaSpacing.xs))
                    Text(
                        text = progressLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (item.detail != null &&
                item.status != DownloadStatus.COMPLETED
            ) {
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = item.detail,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.error != null &&
                item.status != DownloadStatus.COMPLETED
            ) {
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = item.error,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (item.note != null) {
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = item.note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(MakoaSpacing.sm))
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (item.status) {
                    DownloadStatus.QUEUED,
                    -> {
                        TextButton(onClick = { onStartNow(item.id) }) {
                            Text("Start now", maxLines = 1)
                        }
                        TextButton(onClick = { onPause(item.id) }) {
                            Text("Pause", maxLines = 1)
                        }
                        TextButton(onClick = { onCancel(item.id) }) {
                            Text("Cancel", maxLines = 1)
                        }
                    }
                    DownloadStatus.DOWNLOADING,
                    -> {
                        TextButton(onClick = { onPause(item.id) }) {
                            Text("Pause", maxLines = 1)
                        }
                        TextButton(onClick = { onCancel(item.id) }) {
                            Text("Cancel", maxLines = 1)
                        }
                    }
                    DownloadStatus.PAUSED -> {
                        TextButton(onClick = { onStartNow(item.id) }) {
                            Text("Start now", maxLines = 1)
                        }
                        TextButton(onClick = { onResume(item.id) }) {
                            Text("Resume", maxLines = 1)
                        }
                        TextButton(onClick = { onCancel(item.id) }) {
                            Text("Cancel", maxLines = 1)
                        }
                    }
                    DownloadStatus.FAILED,
                    DownloadStatus.CANCELED,
                    -> {
                        TextButton(onClick = { onRetry(item.id) }) {
                            Icon(
                                Icons.Filled.Refresh,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(MakoaSpacing.xs))
                            Text("Retry", maxLines = 1)
                        }
                        TextButton(onClick = { onDelete(item.id) }) {
                            Text("Remove", maxLines = 1)
                        }
                    }
                    DownloadStatus.COMPLETED -> {
                        TextButton(onClick = { onOpen(item) }) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.size(MakoaSpacing.xs))
                            Text("Open", maxLines = 1)
                        }
                        TextButton(onClick = { onDelete(item.id) }) {
                            Text("Remove", maxLines = 1)
                        }
                    }
                    DownloadStatus.FINALIZING -> {
                        Text(
                            text = "Finishing…",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

private fun downloadSubtitle(item: DownloadItem): String {
    val parts = mutableListOf(DownloadFormat.statusLabel(item))
    parts += when (item.kind) {
        MediaKind.HLS -> "HLS stream"
        MediaKind.DASH -> "DASH stream"
        MediaKind.VIDEO_FILE -> "Video"
        MediaKind.AUDIO_FILE -> "Audio"
        MediaKind.IMAGE -> "Image"
        MediaKind.SUBTITLE -> "Subtitles"
        MediaKind.UNKNOWN -> "File"
    }
    if (item.status == DownloadStatus.COMPLETED && item.bytesDownloaded > 0) {
        parts += DownloadFormat.bytes(item.bytesDownloaded)
    }
    item.pageTitle?.takeIf { it.isNotBlank() }?.let { parts += it }
    return parts.joinToString(" · ")
}

private fun downloadProgressLabel(item: DownloadItem): String {
    val parts = mutableListOf<String>()
    if (item.segmentsTotal > 0) {
        parts += "Segment ${item.segmentsDone} of ${item.segmentsTotal}"
    } else if (item.totalBytes > 0) {
        parts += "${DownloadFormat.bytes(item.bytesDownloaded)} of " +
            DownloadFormat.bytes(item.totalBytes)
    } else if (item.bytesDownloaded > 0) {
        parts += DownloadFormat.bytes(item.bytesDownloaded)
    }
    item.progressFraction?.let {
        parts += "${(it * 100).toInt()}%"
    }
    val speed = DownloadFormat.speed(item.speedBytesPerSec)
    if (speed.isNotEmpty()) parts += speed
    val eta = DownloadFormat.eta(item.etaSeconds)
    if (eta.isNotEmpty()) parts += eta
    return parts.joinToString(" · ")
}

// --- Detected media list -------------------------------------------

@Composable
fun MediaListDialog(
    media: List<DetectedMedia>,
    onDismiss: () -> Unit,
    onDownload: (DetectedMedia) -> Unit,
    onCopyUrl: (DetectedMedia) -> Unit,
    onOpenUrl: (DetectedMedia) -> Unit,
    onOpenDownloads: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.padding(MakoaSpacing.lg)) {
                Text(
                    text = "Detected media",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(MakoaSpacing.xs))
                if (media.isEmpty()) {
                    Text(
                        text = "No media detected on this page yet. " +
                            "Play a video or audio stream and it " +
                            "will appear here.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    LazyColumn(modifier = Modifier.heightIn(max = 380.dp)) {
                        items(media, key = { it.url }) { item ->
                            MediaRow(
                                item = item,
                                onDownload = onDownload,
                                onCopyUrl = onCopyUrl,
                                onOpenUrl = onOpenUrl,
                            )
                            HorizontalDivider()
                        }
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.md))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onOpenDownloads) {
                        Text("Downloads", maxLines = 1)
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onDismiss) {
                        Text("Close", maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun MediaRow(
    item: DetectedMedia,
    onDownload: (DetectedMedia) -> Unit,
    onCopyUrl: (DetectedMedia) -> Unit,
    onOpenUrl: (DetectedMedia) -> Unit,
) {
    Column(modifier = Modifier.padding(vertical = MakoaSpacing.sm)) {
        Text(
            text = mediaKindLabel(item),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
        )
        Text(
            text = item.url,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = mediaMetaLabel(item)
        if (meta.isNotEmpty()) {
            Text(
                text = meta,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (item.isDownloadable && item.kind != MediaKind.DASH) {
                TextButton(onClick = { onDownload(item) }) {
                    Text(
                        if (item.kind == MediaKind.HLS) {
                            "Download…"
                        } else {
                            "Download"
                        },
                        maxLines = 1,
                    )
                }
            }
            TextButton(onClick = { onCopyUrl(item) }) {
                Text("Copy URL", maxLines = 1)
            }
            if (item.isDownloadable) {
                TextButton(onClick = { onOpenUrl(item) }) {
                    Text("Open", maxLines = 1)
                }
            }
        }
    }
}

private fun mediaKindLabel(item: DetectedMedia): String = when {
    item.source == "mse" -> "In-page stream (MSE)"
    item.kind == MediaKind.DASH -> "DASH stream — download not supported yet"
    else -> item.kindLabel
}

private fun mediaMetaLabel(item: DetectedMedia): String {
    val parts = mutableListOf<String>()
    item.contentLength?.takeIf { it > 0 }?.let {
        parts += DownloadFormat.bytes(it)
    }
    item.mimeType?.let { parts += it.substringBefore(';') }
    if (item.source == "mse") {
        parts += "download the HLS/DASH entry for this player"
    }
    return parts.joinToString(" · ")
}

// --- HLS variant picker ---------------------------------------------

sealed interface VariantPickerState {
    data object Loading : VariantPickerState
    data class Ready(
        val media: DetectedMedia,
        val master: HlsMasterPlaylist,
    ) : VariantPickerState
    data class Failed(val media: DetectedMedia, val message: String) :
        VariantPickerState
}

@Composable
fun VariantPickerDialog(
    state: VariantPickerState,
    onDismiss: () -> Unit,
    onSelect: (DetectedMedia, HlsVariant) -> Unit,
    onRetry: (DetectedMedia) -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(modifier = Modifier.padding(MakoaSpacing.lg)) {
                Text(
                    text = "Choose quality",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(MakoaSpacing.sm))
                when (state) {
                    VariantPickerState.Loading -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                            )
                            Spacer(Modifier.size(MakoaSpacing.sm))
                            Text(
                                text = "Loading stream qualities over Tor…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    is VariantPickerState.Failed -> {
                        Text(
                            text = state.message,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(MakoaSpacing.sm))
                        TextButton(onClick = { onRetry(state.media) }) {
                            Text("Try again", maxLines = 1)
                        }
                    }
                    is VariantPickerState.Ready -> {
                        if (state.master.hasDrm) {
                            Text(
                                text = "This stream is DRM-protected " +
                                    "and cannot be downloaded.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                            )
                        } else {
                            val variants = state.master.variantsByQuality()
                            LazyColumn(modifier = Modifier.heightIn(max = 320.dp)) {
                                items(variants) { variant ->
                                    val audio =
                                        state.master.audioRenditionFor(variant)
                                    Column(
                                        modifier = Modifier.padding(
                                            vertical = MakoaSpacing.xs,
                                        ),
                                    ) {
                                        Row(
                                            verticalAlignment =
                                                Alignment.CenterVertically,
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = variant.label,
                                                    style = MaterialTheme
                                                        .typography.titleMedium,
                                                    maxLines = 1,
                                                    overflow =
                                                        TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = variantDetail(
                                                        variant,
                                                        audio?.name,
                                                        variant == variants.first(),
                                                    ),
                                                    style = MaterialTheme
                                                        .typography.bodyMedium,
                                                    color = MaterialTheme
                                                        .colorScheme
                                                        .onSurfaceVariant,
                                                    maxLines = 2,
                                                    overflow =
                                                        TextOverflow.Ellipsis,
                                                )
                                            }
                                            TextButton(
                                                onClick = {
                                                    onSelect(state.media, variant)
                                                },
                                            ) {
                                                Text("Download", maxLines = 1)
                                            }
                                        }
                                    }
                                    HorizontalDivider()
                                }
                            }
                            Spacer(Modifier.height(MakoaSpacing.xs))
                            Text(
                                text = "Saved as MP4 when the stream " +
                                    "can be remuxed; otherwise kept " +
                                    "as .ts and labeled in Downloads.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.md))
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.align(Alignment.End),
                ) {
                    Text("Cancel", maxLines = 1)
                }
            }
        }
    }
}

private fun variantDetail(
    variant: HlsVariant,
    audioName: String?,
    isBest: Boolean,
): String {
    val parts = mutableListOf<String>()
    if (isBest) parts += "Highest quality"
    if (audioName != null) parts += "separate audio: $audioName"
    return parts.joinToString(" · ")
}
