package com.makoa.browser.downloads

import android.content.Context
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.crash.Redactor
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import javax.crypto.Cipher
import javax.crypto.CipherInputStream
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

private class PauseRequested : Exception()
private class CancelRequested : Exception()

/**
 * Sequential download queue. Every byte is fetched through
 * [TorHttpClient] (loopback Tor SOCKS, domain-name CONNECT), so
 * there is no direct-connection path to fall back to; if Tor is
 * not On the download pauses with an honest error instead.
 *
 * Partials live in app-private storage and are only moved to the
 * save folder after size/content verification — a partial file is
 * never presented as complete. Pause/resume/cancel/retry are
 * supported for direct (Range) and HLS (segment index) downloads.
 */
class DownloadEngine(
    context: Context,
    private val dao: DownloadDao,
    private val storage: DownloadStorage,
    private val safFolderUri: () -> String?,
    private val isTorReady: () -> Boolean,
    private val socksPort: () -> Int,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _items = MutableStateFlow<List<DownloadItem>>(emptyList())
    val items: StateFlow<List<DownloadItem>> = _items.asStateFlow()

    private val speeds = mutableMapOf<Long, Long>()
    /** Captured Referer/Cookie per download; memory only. */
    private val transientHeaders = mutableMapOf<Long, DownloadHeaders>()

    /**
     * New Identity: captured page-session Cookie headers must
     * not replay after rotation (quota state could ride them).
     */
    fun clearTransientHeaders() {
        synchronized(transientHeaders) { transientHeaders.clear() }
    }
    /** Live phase label per active download (connecting etc.). */
    private val phaseDetail = mutableMapOf<Long, String>()
    private val lastProgressAtMs = mutableMapOf<Long, Long>()
    private val pauseRequested = mutableSetOf<Long>()
    private val cancelRequested = mutableSetOf<Long>()
    @Volatile private var activeId: Long? = null

    private fun httpClient() = TorHttpClient(
        socksPort = socksPort(),
        isTorReady = isTorReady,
    )

    fun start() {
        scope.launch {
            // Downloads interrupted by process death resume as
            // Paused, never as silently-complete or lost.
            // Scope rule (v1.0.3): nothing downloads without a
            // fresh explicit action. Interrupted AND merely-queued
            // records from a previous session wait as Paused;
            // only Resume / Start now / a new tap starts them.
            dao.all()
                .filter {
                    it.status == DownloadStatus.DOWNLOADING.name ||
                        it.status == DownloadStatus.FINALIZING.name ||
                        it.status == DownloadStatus.QUEUED.name
                }
                .forEach {
                    dao.update(
                        it.copy(
                            status = DownloadStatus.PAUSED.name,
                            error = if (
                                it.status == DownloadStatus.QUEUED.name
                            ) {
                                "Waiting — tap Resume or Start now"
                            } else {
                                "Interrupted — resume to continue"
                            },
                        ),
                    )
                }
            launch { observeItems() }
            workerLoop()
        }
    }

    private suspend fun observeItems() {
        dao.observeAll().collect { records ->
            _items.value = withDetails(
                records.map { it.toItem(speeds[it.id] ?: 0) },
            )
        }
    }

    private fun withDetails(items: List<DownloadItem>): List<DownloadItem> {
        val now = System.currentTimeMillis()
        return items.map { item ->
            val detail = QueueOrdering.queuedDetail(items, item)
                ?: QueueOrdering.stallDetail(
                    item.status,
                    lastProgressAtMs[item.id] ?: now,
                    now,
                )
                ?: phaseDetail[item.id]
            item.copy(detail = detail)
        }
    }

    private fun refreshDetails() {
        _items.value = withDetails(_items.value)
    }

    // --- Public controls -------------------------------------------

    fun enqueueDetected(media: DetectedMedia, variantUri: String? = null) {
        val fileName = when (media.kind) {
            MediaKind.HLS -> Filenames.withExtension(
                Filenames.sanitize(
                    media.pageTitle?.takeIf { it.isNotBlank() } ?: "stream",
                    "stream",
                ),
                "mp4",
                replace = true,
            )
            else -> Filenames.derive(
                url = media.url,
                contentDisposition = null,
                mimeType = media.mimeType,
                fallbackStem = fallbackStem(media.kind),
            )
        }
        // A tap specifies exactly this item: it runs next
        // (queue priority), and re-tapping an already-queued /
        // paused / active identical URL starts that record now
        // instead of creating a duplicate download.
        val headers = DownloadHeaders(
            referer = media.pageUrl,
            cookie = media.cookieHeader,
            cookieHost = DownloadHeaders.hostOf(media.url),
        )
        scope.launch {
            runCatching {
                val existing = dao.all().firstOrNull {
                    it.url == media.url &&
                        (it.variantUri ?: "") == (variantUri ?: "") &&
                        it.status in setOf(
                            DownloadStatus.QUEUED.name,
                            DownloadStatus.PAUSED.name,
                            DownloadStatus.DOWNLOADING.name,
                            DownloadStatus.FINALIZING.name,
                        )
                }
                if (existing != null) {
                    synchronized(transientHeaders) {
                        transientHeaders[existing.id] = headers
                    }
                    startNow(existing.id)
                } else {
                    val id = enqueueRecord(
                        url = media.url,
                        kind = media.kind,
                        fileName = fileName,
                        pageTitle = media.pageTitle,
                        mimeType = media.mimeType,
                        variantUri = variantUri,
                        totalBytes = media.contentLength ?: -1,
                        queuePriority = System.currentTimeMillis(),
                    )
                    synchronized(transientHeaders) {
                        transientHeaders[id] = headers
                    }
                }
            }.onFailure { e ->
                CrashLog.logError(
                    appContext, "download",
                    "enqueue failed: " +
                        Redactor.redact(e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    /** Headers captured for [media], for the variant picker fetch. */
    fun headersFor(media: DetectedMedia): Map<String, String> =
        DownloadHeaders(
            referer = media.pageUrl,
            cookie = media.cookieHeader,
            cookieHost = DownloadHeaders.hostOf(media.url),
        ).forUrl(media.url)

    private fun headersForRecord(
        record: DownloadRecord,
        url: String,
    ): Map<String, String> =
        synchronized(transientHeaders) { transientHeaders[record.id] }
            ?.forUrl(url) ?: emptyMap()

    fun enqueue(
        url: String,
        kind: MediaKind,
        fileName: String,
        pageTitle: String? = null,
        mimeType: String? = null,
        variantUri: String? = null,
        totalBytes: Long = -1,
    ) {
        scope.launch {
            runCatching {
                enqueueRecord(url, kind, fileName, pageTitle, mimeType,
                    variantUri, totalBytes)
            }.onFailure { e ->
                CrashLog.logError(
                    appContext, "download",
                    "enqueue failed: " +
                        Redactor.redact(e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    /**
     * Inserts a download and returns its id. Scraper options:
     * [exactFileName] keeps the config-rendered name (extension may
     * still adjust to actual media), [safFolderUri] overrides the
     * global save folder, [hlsQuality] is a quality-rule id, and
     * [originKey] ties the record to a scraper config+item for
     * dedupe/partial-retry.
     */
    suspend fun enqueueRecord(
        url: String,
        kind: MediaKind,
        fileName: String,
        pageTitle: String? = null,
        mimeType: String? = null,
        variantUri: String? = null,
        totalBytes: Long = -1,
        exactFileName: Boolean = false,
        safFolderUri: String? = null,
        hlsQuality: String? = null,
        originKey: String? = null,
        queuePriority: Long = 0,
    ): Long = dao.insert(
        DownloadRecord(
            url = url,
            kind = kind.name,
            fileName = Filenames.sanitize(fileName),
            totalBytes = totalBytes,
            mimeType = mimeType,
            pageTitle = pageTitle,
            variantUri = variantUri,
            exactFileName = exactFileName,
            safFolderUri = safFolderUri,
            hlsQuality = hlsQuality,
            originKey = originKey,
            queuePriority = queuePriority,
        ),
    )

    /** Latest record for a scraper origin key, if any. */
    suspend fun latestByOrigin(originKey: String): DownloadItem? =
        dao.latestByOrigin(originKey)?.toItem()

    /**
     * Waits until [id] reaches a terminal state (or Paused, so a
     * stopped crawl can unwind; a paused-for-pause download keeps
     * the caller waiting only while [waitWhilePaused] is true).
     */
    suspend fun awaitCompletion(
        id: Long,
        waitWhilePaused: () -> Boolean = { true },
    ): DownloadItem? {
        var lastChangeAt = System.currentTimeMillis()
        var lastSignature = ""
        while (true) {
            val record = dao.byId(id) ?: return null
            val status = DownloadStatus.fromName(record.status)
            val signature = "${record.status}:${record.bytesDownloaded}"
            if (signature != lastSignature) {
                lastSignature = signature
                lastChangeAt = System.currentTimeMillis()
            }
            when {
                status.isTerminal || status == DownloadStatus.FAILED ->
                    return record.toItem()
                status == DownloadStatus.PAUSED && !waitWhilePaused() ->
                    return record.toItem()
                status == DownloadStatus.PAUSED && isTorReady() &&
                    waitWhilePaused() -> {
                    // Legacy Tor-pause (pre-1.0.4 records) or a
                    // pause nobody owns: Tor is back, resume the
                    // exact item instead of waiting forever. This
                    // was the crawl-stuck-after-first-video hang.
                    CrashLog.logError(
                        appContext, "download",
                        "awaitCompletion auto-resuming paused id=$id " +
                            "(Tor ready)",
                    )
                    resume(id)
                    delay(1_000)
                }
                System.currentTimeMillis() - lastChangeAt > 180_000 &&
                    status != DownloadStatus.DOWNLOADING -> {
                    CrashLog.logError(
                        appContext, "download",
                        "awaitCompletion stalled id=$id " +
                            "status=${record.status} for 180s",
                    )
                    lastChangeAt = System.currentTimeMillis()
                    if (status == DownloadStatus.QUEUED) resume(id)
                    delay(1_000)
                }
                else -> delay(500)
            }
        }
    }

    fun pause(id: Long) {
        scope.launch {
            if (activeId == id) {
                synchronized(pauseRequested) { pauseRequested += id }
            } else {
                dao.byId(id)?.let { record ->
                    if (record.status == DownloadStatus.QUEUED.name) {
                        dao.update(
                            record.copy(status = DownloadStatus.PAUSED.name),
                        )
                    }
                }
            }
        }
    }

    fun resume(id: Long) = requeue(id)

    fun retry(id: Long) = requeue(id)

    /**
     * Run exactly this item next: highest queue priority, and
     * the currently-downloading item (if a different one) pauses
     * so the specified download starts properly instead of
     * waiting behind unspecified work.
     */
    fun startNow(id: Long) {
        scope.launch {
            runCatching {
                val active = activeId
                if (active != null && active != id) {
                    synchronized(pauseRequested) { pauseRequested += active }
                }
                synchronized(pauseRequested) { pauseRequested -= id }
                synchronized(cancelRequested) { cancelRequested -= id }
                dao.byId(id)?.let { record ->
                    val from = DownloadStatus.fromName(record.status)
                    if (from != DownloadStatus.DOWNLOADING &&
                        from != DownloadStatus.FINALIZING &&
                        from != DownloadStatus.COMPLETED
                    ) {
                        dao.update(
                            record.copy(
                                status = DownloadStatus.QUEUED.name,
                                error = null,
                                queuePriority = System.currentTimeMillis(),
                            ),
                        )
                    }
                }
            }.onFailure { e ->
                CrashLog.logError(
                    appContext, "download",
                    "start-now failed: " +
                        Redactor.redact(e.message ?: e.javaClass.simpleName),
                )
            }
        }
    }

    private fun requeue(id: Long) {
        scope.launch {
            synchronized(pauseRequested) { pauseRequested -= id }
            synchronized(cancelRequested) { cancelRequested -= id }
            dao.byId(id)?.let { record ->
                val from = DownloadStatus.fromName(record.status)
                if (DownloadStateMachine.canTransition(from, DownloadStatus.QUEUED)) {
                    dao.update(
                        record.copy(
                            status = DownloadStatus.QUEUED.name,
                            error = null,
                        ),
                    )
                }
            }
        }
    }

    fun cancel(id: Long) {
        scope.launch {
            if (activeId == id) {
                synchronized(cancelRequested) { cancelRequested += id }
            } else {
                dao.byId(id)?.let { record ->
                    dao.update(
                        record.copy(
                            status = DownloadStatus.CANCELED.name,
                            error = null,
                        ),
                    )
                    storage.deletePartial(id)
                }
            }
        }
    }

    /** Deletes the record and any partial; saved files are kept. */
    fun delete(id: Long) {
        scope.launch {
            if (activeId == id) {
                synchronized(cancelRequested) { cancelRequested += id }
                delay(300)
            }
            storage.deletePartial(id)
            dao.delete(id)
        }
    }

    fun clearFinished() {
        scope.launch { dao.clearFinished() }
    }

    // --- HLS/DASH inspection for the picker -------------------------

    suspend fun fetchHlsMaster(
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): HlsMasterPlaylist =
        withContext(Dispatchers.IO) {
            val (response, bytes) = httpClient().getBytes(url, headers = headers)
            response.close()
            val text = bytes.toString(Charsets.UTF_8)
            if (HlsPlaylist.isMasterPlaylist(text)) {
                HlsPlaylist.parseMaster(text, url)
            } else {
                // A media playlist directly: one implicit variant.
                HlsMasterPlaylist(
                    variants = listOf(HlsVariant(uri = url)),
                    renditions = emptyList(),
                    hasDrm = HlsPlaylist.parseMedia(text, url).hasDrm,
                )
            }
        }

    suspend fun fetchDashInfo(url: String): DashManifestInfo =
        withContext(Dispatchers.IO) {
            val (response, bytes) = httpClient().getBytes(url)
            response.close()
            DashManifest.parse(bytes.toString(Charsets.UTF_8))
        }

    // --- Worker ------------------------------------------------------

    private suspend fun workerLoop() {
        while (true) {
            // The loop itself must never die silently: a throw
            // here previously left everything Queued forever.
            val next = try {
                dao.all()
                    .filter { it.status == DownloadStatus.QUEUED.name }
                    .sortedWith(
                        compareByDescending<DownloadRecord> { it.queuePriority }
                            .thenBy { it.createdAtMs },
                    )
                    .firstOrNull()
            } catch (e: Exception) {
                CrashLog.logError(
                    appContext, "download",
                    "worker queue read failed, retrying: " +
                        Redactor.redact(e.message ?: e.javaClass.simpleName),
                )
                delay(2_000)
                continue
            }
            if (next == null) {
                delay(500)
                continue
            }
            if (!isTorReady()) {
                // Tor reconnecting: keep the specified item QUEUED
                // (never PAUSED-by-Tor, which nothing auto-resumed
                // and deadlocked crawl awaitCompletion forever).
                // It runs automatically when Tor is back.
                phaseDetail[next.id] =
                    "Tor reconnecting — will resume automatically"
                refreshDetails()
                delay(2_000)
                continue
            }
            activeId = next.id
            try {
                runDownload(next)
            } catch (e: PauseRequested) {
                updateRecord(next.id) {
                    it.copy(status = DownloadStatus.PAUSED.name, error = null)
                }
            } catch (e: CancelRequested) {
                storage.deletePartial(next.id)
                updateRecord(next.id) {
                    it.copy(status = DownloadStatus.CANCELED.name, error = null)
                }
            } catch (e: TorNotReadyException) {
                // Requeue, never PAUSED: Tor auto-reconnects and
                // the worker resumes this exact item by itself.
                // PAUSED here deadlocked scraper awaitCompletion.
                CrashLog.logError(
                    appContext, "download",
                    "tor lost mid-download; requeued for auto-resume",
                )
                updateRecord(next.id) {
                    it.copy(
                        status = DownloadStatus.QUEUED.name,
                        error = "Tor reconnecting — will resume " +
                            "automatically. Downloads never go direct.",
                    )
                }
            } catch (e: Exception) {
                if (!isTorReady() && e is java.io.IOException) {
                    // Socket died because Tor died: requeue for
                    // auto-resume instead of terminal FAILED.
                    CrashLog.logError(
                        appContext, "download",
                        "network error while Tor down; requeued",
                    )
                    updateRecord(next.id) {
                        it.copy(
                            status = DownloadStatus.QUEUED.name,
                            error = "Tor reconnecting — will resume " +
                                "automatically. Downloads never go direct.",
                        )
                    }
                } else {
                val message = Redactor.redact(
                    e.message ?: "Download failed (${e.javaClass.simpleName})",
                )
                CrashLog.logError(appContext, "download", message)
                updateRecord(next.id) {
                    it.copy(status = DownloadStatus.FAILED.name, error = message)
                }
                }
            } finally {
                speeds.remove(next.id)
                phaseDetail.remove(next.id)
                lastProgressAtMs.remove(next.id)
                refreshDetails()
                synchronized(pauseRequested) { pauseRequested -= next.id }
                synchronized(cancelRequested) { cancelRequested -= next.id }
                activeId = null
                refreshSpeeds()
            }
        }
    }

    private suspend fun runDownload(record: DownloadRecord) {
        if (!isTorReady()) throw TorNotReadyException()
        val kind = runCatching { MediaKind.valueOf(record.kind) }
            .getOrDefault(MediaKind.UNKNOWN)
        phaseDetail[record.id] = "Connecting over Tor\u2026"
        lastProgressAtMs[record.id] = System.currentTimeMillis()
        refreshDetails()
        updateRecord(record.id) {
            it.copy(status = DownloadStatus.DOWNLOADING.name, error = null)
        }
        when (kind) {
            MediaKind.HLS -> runHls(record)
            MediaKind.DASH -> throw IOException(
                "DASH downloads are not supported yet — the manifest " +
                    "was detected, but Makoa cannot save DASH streams " +
                    "in this phase.",
            )
            else -> runDirect(record, kind)
        }
    }

    // --- Direct downloads ---------------------------------------------

    private suspend fun runDirect(record: DownloadRecord, kind: MediaKind) {
        val partial = storage.partialFile(record.id)
        var offset = if (partial.exists()) partial.length() else 0L
        val client = httpClient()
        var response = client.get(
            record.url,
            headers = headersForRecord(record, record.url),
            rangeStart = offset.takeIf { it > 0 },
        )
        phaseDetail[record.id] = "Waiting for first byte\u2026"
        refreshDetails()
        try {
            if (offset > 0 && response.status == 200) {
                // Server ignored Range: restart from zero honestly.
                offset = 0
            }
            if (response.status == 416 && offset > 0) {
                // Already have the whole file.
                finalize(record, partial, record.fileName, record.mimeType)
                return
            }
            if (response.status !in 200..299) {
                throw HttpStatusException(response.status)
            }
            MediaContentVerification.verify(kind, response.contentType)
            val total = totalFromResponse(response, offset)
            val fileName = if (record.exactFileName) {
                // Scraper name wins; only the extension adjusts to
                // the actual media type.
                val mimeExt = Filenames.extensionForMime(
                    response.contentType ?: record.mimeType,
                )
                if (mimeExt != null) {
                    Filenames.withExtension(
                        record.fileName, mimeExt, replace = true,
                    )
                } else {
                    record.fileName
                }
            } else {
                Filenames.derive(
                    url = response.finalUrl,
                    contentDisposition = response.contentDisposition,
                    mimeType = response.contentType ?: record.mimeType,
                    fallbackStem = fallbackStem(kind),
                )
            }
            updateRecord(record.id) {
                it.copy(
                    fileName = fileName,
                    totalBytes = total,
                    bytesDownloaded = offset,
                    mimeType = response.contentType ?: it.mimeType,
                    partialPath = partial.absolutePath,
                )
            }
            val written = copyStream(
                input = response.body,
                outputFile = partial,
                append = offset > 0,
                downloadId = record.id,
                alreadyHave = offset,
                totalBytes = total,
            )
            val finalBytes = offset + written
            if (total > 0 && finalBytes < total) {
                throw IOException(
                    "Connection ended early ($finalBytes of $total bytes) — retry to resume",
                )
            }
            finalize(
                record.copy(fileName = fileName),
                partial,
                fileName,
                response.contentType ?: record.mimeType,
            )
        } finally {
            response.close()
        }
    }

    private fun totalFromResponse(
        response: TorHttpClient.Response,
        offset: Long,
    ): Long {
        // Content-Range: bytes start-end/total
        val range = response.header("content-range")
        val total = range?.substringAfterLast('/')?.toLongOrNull()
        if (total != null && total > 0) return total
        val length = response.contentLength
        return if (length >= 0) offset + length else -1
    }

    // --- HLS downloads --------------------------------------------------

    private data class HlsProgress(
        var videoSegmentsDone: Int = 0,
        var audioSegmentsDone: Int = 0,
        var videoBytes: Long = 0,
        var audioBytes: Long = 0,
    )

    private suspend fun runHls(record: DownloadRecord) {
        val client = httpClient()
        // Resolve variant + optional separate audio rendition.
        // Always resolve through the master playlist so a
        // user-picked variant still gets its separate audio
        // rendition; a direct media-playlist URL yields one
        // implicit variant with no renditions.
        val master = fetchHlsMaster(
            record.url,
            headersForRecord(record, record.url),
        )
        if (master.hasDrm) {
            throw IOException("This stream is DRM-protected and cannot be downloaded")
        }
        // Scope rule: a user-picked variant is exact. If the
        // re-fetched master no longer lists it (rotated signed
        // URLs), fail honestly instead of silently downloading
        // a different quality than specified. Only scraper
        // quality rules (no picked variant) choose by rule.
        val variant = if (record.variantUri != null) {
            master.variants.firstOrNull { it.uri == record.variantUri }
                ?: throw IOException(
                    "The quality you picked is no longer listed by " +
                        "the stream (links rotated). Reload the page " +
                        "and pick again — nothing else was downloaded " +
                        "in its place.",
                )
        } else {
            HlsQualitySelection.choose(master.variants, record.hlsQuality)
                ?: throw IOException("No playable variant in HLS playlist")
        }
        val variantUri = variant.uri
        val audioUri = master.audioRenditionFor(variant)?.uri
        val videoPlaylist = fetchMediaPlaylist(
            client, variantUri, headersForRecord(record, variantUri),
        )
        val audioPlaylist = audioUri?.let {
            fetchMediaPlaylist(client, it, headersForRecord(record, it))
        }
        if (videoPlaylist.isLive || audioPlaylist?.isLive == true) {
            throw IOException(
                "This is a live stream — it has no finished file to download",
            )
        }
        if (videoPlaylist.hasDrm || audioPlaylist?.hasDrm == true) {
            throw IOException("This stream is DRM-protected and cannot be downloaded")
        }
        if (videoPlaylist.segments.isEmpty()) {
            throw IOException("HLS playlist contains no segments")
        }

        val videoPartial = storage.partialFile(record.id)
        val audioPartial = storage.partialFile(record.id, "audio.part")
        val progress = loadHlsProgress(record.id)
        truncateTo(videoPartial, progress.videoBytes)
        truncateTo(audioPartial, progress.audioBytes)

        val totalSegments = videoPlaylist.segments.size +
            (audioPlaylist?.segments?.size ?: 0) +
            (if (videoPlaylist.initSegmentUri != null) 1 else 0) +
            (if (audioPlaylist?.initSegmentUri != null) 1 else 0)
        updateRecord(record.id) {
            it.copy(
                segmentsTotal = totalSegments,
                segmentsDone = progress.videoSegmentsDone + progress.audioSegmentsDone,
                bytesDownloaded = progress.videoBytes + progress.audioBytes,
                partialPath = videoPartial.absolutePath,
            )
        }

        downloadPlaylistSegments(
            client = client,
            record = record,
            playlist = videoPlaylist,
            outputFile = videoPartial,
            alreadyDone = progress.videoSegmentsDone,
            downloadId = record.id,
            onSegmentDone = { done, bytes ->
                progress.videoSegmentsDone = done
                progress.videoBytes = bytes
                saveHlsProgress(record.id, progress)
                persistHlsProgress(record.id, progress, totalSegments)
            },
        )
        if (audioPlaylist != null) {
            downloadPlaylistSegments(
                client = client,
                record = record,
                playlist = audioPlaylist,
                outputFile = audioPartial,
                alreadyDone = progress.audioSegmentsDone,
                downloadId = record.id,
                onSegmentDone = { done, bytes ->
                    progress.audioSegmentsDone = done
                    progress.audioBytes = bytes
                    saveHlsProgress(record.id, progress)
                    persistHlsProgress(record.id, progress, totalSegments)
                },
            )
        }

        // Finalize: remux to MP4, honest .ts fallback for TS input.
        updateRecord(record.id) {
            it.copy(status = DownloadStatus.FINALIZING.name)
        }
        val inputs = mutableListOf(videoPartial)
        if (audioPlaylist != null) inputs += audioPartial
        val remuxOutput = storage.partialFile(record.id, "remux.mp4")
        val mp4Name = Filenames.withExtension(record.fileName, "mp4", replace = true)
        try {
            Remuxer.remuxToMp4(inputs, remuxOutput)
            val saved = storage.finalizeDownload(
                remuxOutput,
                mp4Name,
                "video/mp4",
                record.safFolderUri ?: safFolderUri(),
            )
            storage.deletePartial(record.id)
            completeRecord(record.id, saved.fileName, saved.uri, note = null)
        } catch (e: IOException) {
            if (audioPlaylist != null) {
                // Saving video without its separate audio would be a
                // silently broken file: fail, keep partials for retry.
                throw IOException(
                    "Could not combine separate audio/video streams into MP4 " +
                        "(${Redactor.redact(e.message ?: "remux failed")})",
                )
            }
            val isFmp4 = videoPlaylist.initSegmentUri != null
            val fallbackName = Filenames.withExtension(
                record.fileName,
                if (isFmp4) "mp4" else "ts",
                replace = true,
            )
            val saved = storage.finalizeDownload(
                videoPartial,
                fallbackName,
                if (isFmp4) "video/mp4" else "video/mp2t",
                record.safFolderUri ?: safFolderUri(),
            )
            storage.deletePartial(record.id)
            completeRecord(
                record.id,
                saved.fileName,
                saved.uri,
                note = if (isFmp4) {
                    null
                } else {
                    "Saved as .ts — MP4 remux unavailable for this stream"
                },
            )
        }
    }

    private fun fetchMediaPlaylist(
        client: TorHttpClient,
        url: String,
        headers: Map<String, String> = emptyMap(),
    ): HlsMediaPlaylist {
        val (response, bytes) = client.getBytes(url, headers = headers)
        response.close()
        return HlsPlaylist.parseMedia(bytes.toString(Charsets.UTF_8), url)
    }

    private suspend fun downloadPlaylistSegments(
        client: TorHttpClient,
        record: DownloadRecord,
        playlist: HlsMediaPlaylist,
        outputFile: File,
        alreadyDone: Int,
        downloadId: Long,
        onSegmentDone: suspend (done: Int, totalBytes: Long) -> Unit,
    ) {
        var done = alreadyDone
        // Init segment counts as segment zero when present and not
        // yet fetched (tracked inside alreadyDone by the caller
        // convention: done includes it once written).
        val initUri = playlist.initSegmentUri
        val segmentOffset = if (initUri != null) 1 else 0
        if (initUri != null && done == 0) {
            checkControl(downloadId)
            fetchSegmentToFile(
                client = client,
                headers = headersForRecord(record, initUri),
                url = initUri,
                rangeStart = playlist.initByteRangeOffset,
                rangeLength = playlist.initByteRangeLength,
                key = null,
                mediaSequence = 0,
                outputFile = outputFile,
                append = false,
                downloadId = downloadId,
            )
            done = 1
            onSegmentDone(done, outputFile.length())
        }
        val keyCache = mutableMapOf<String, ByteArray>()
        for ((index, segment) in playlist.segments.withIndex()) {
            val segmentNumber = index + segmentOffset
            if (segmentNumber < done) continue
            checkControl(downloadId)
            val segmentStartLength = outputFile.length()
            var attempt = 0
            while (true) {
                try {
                    val keyBytes = segment.key
                        ?.takeIf { it.isAes128 }
                        ?.let { key ->
                            val keyUri = key.uri
                                ?: throw IOException("Encrypted segment has no key URI")
                            keyCache.getOrPut(keyUri) {
                                val (resp, bytes) = client.getBytes(
                                    keyUri,
                                    maxBytes = 1024,
                                    headers = headersForRecord(record, keyUri),
                                )
                                resp.close()
                                if (bytes.size != 16) {
                                    throw IOException("HLS decryption key is not 16 bytes")
                                }
                                bytes
                            }
                        }
                    // Discard any partial attempt of this segment.
                    truncateTo(outputFile, segmentStartLength)
                    fetchSegmentToFile(
                        client = client,
                        headers = headersForRecord(record, segment.uri),
                        url = segment.uri,
                        rangeStart = segment.byteRangeOffset,
                        rangeLength = segment.byteRangeLength,
                        key = if (keyBytes != null && segment.key != null) {
                            keyBytes to HlsPlaylist.ivForSegment(
                                segment.key,
                                segment.mediaSequence,
                            )
                        } else {
                            null
                        },
                        mediaSequence = segment.mediaSequence,
                        outputFile = outputFile,
                        append = true,
                        downloadId = downloadId,
                    )
                    break
                } catch (e: PauseRequested) {
                    throw e
                } catch (e: CancelRequested) {
                    throw e
                } catch (e: TorNotReadyException) {
                    throw e
                } catch (e: Exception) {
                    attempt++
                    if (attempt >= 3) throw e
                    delay(1_000L * attempt)
                    checkControl(downloadId)
                }
            }
            done = segmentNumber + 1
            lastProgressAtMs[downloadId] = System.currentTimeMillis()
            phaseDetail.remove(downloadId)
            onSegmentDone(done, outputFile.length())
        }
    }

    private fun fetchSegmentToFile(
        client: TorHttpClient,
        headers: Map<String, String> = emptyMap(),
        url: String,
        rangeStart: Long?,
        rangeLength: Long?,
        key: Pair<ByteArray, ByteArray>?,
        mediaSequence: Long,
        outputFile: File,
        append: Boolean,
        downloadId: Long,
    ) {
        val rangeEnd = if (rangeStart != null && rangeLength != null) {
            rangeStart + rangeLength - 1
        } else {
            null
        }
        val response = client.get(
            url,
            headers = headers,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd,
        )
        try {
            if (response.status !in 200..299) {
                throw HttpStatusException(response.status)
            }
            if (rangeStart != null && response.status == 200 && rangeLength != null) {
                // Server ignored the byte range; the body is the
                // whole file, not this segment. Refuse rather than
                // corrupt the stream.
                throw IOException("Server ignored byte-range request for segment")
            }
            var input: InputStream = response.body
            if (key != null) {
                val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                cipher.init(
                    Cipher.DECRYPT_MODE,
                    SecretKeySpec(key.first, "AES"),
                    IvParameterSpec(key.second),
                )
                input = CipherInputStream(input, cipher)
            }
            FileOutputStream(outputFile, append).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    checkControl(downloadId)
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        } finally {
            response.close()
        }
    }

    // --- Shared helpers -------------------------------------------------

    private suspend fun copyStream(
        input: InputStream,
        outputFile: File,
        append: Boolean,
        downloadId: Long,
        alreadyHave: Long,
        totalBytes: Long,
    ): Long {
        var written = 0L
        var lastPersistMs = 0L
        var lastBytes = alreadyHave
        var lastTimeMs = System.currentTimeMillis()
        FileOutputStream(outputFile, append).use { output ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                checkControl(downloadId)
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                written += read
                lastProgressAtMs[downloadId] = System.currentTimeMillis()
                phaseDetail.remove(downloadId)
                val now = System.currentTimeMillis()
                if (now - lastTimeMs >= 1_000) {
                    val speed = (alreadyHave + written - lastBytes) * 1000 /
                        (now - lastTimeMs).coerceAtLeast(1)
                    speeds[downloadId] = speed
                    lastBytes = alreadyHave + written
                    lastTimeMs = now
                    refreshSpeeds()
                }
                if (now - lastPersistMs >= 2_000) {
                    lastPersistMs = now
                    updateRecord(downloadId) {
                        it.copy(bytesDownloaded = alreadyHave + written)
                    }
                }
            }
            output.flush()
        }
        updateRecord(downloadId) {
            it.copy(bytesDownloaded = alreadyHave + written)
        }
        return written
    }

    private suspend fun finalize(
        record: DownloadRecord,
        partial: File,
        fileName: String,
        mimeType: String?,
    ) {
        updateRecord(record.id) {
            it.copy(status = DownloadStatus.FINALIZING.name)
        }
        val saved = storage.finalizeDownload(
            partial,
            fileName,
            mimeType,
            record.safFolderUri ?: safFolderUri(),
        )
        storage.deletePartial(record.id)
        completeRecord(record.id, saved.fileName, saved.uri, note = null)
    }

    private suspend fun completeRecord(
        id: Long,
        fileName: String,
        savedUri: String,
        note: String?,
    ) {
        updateRecord(id) {
            it.copy(
                status = DownloadStatus.COMPLETED.name,
                fileName = fileName,
                savedUri = savedUri,
                note = note,
                error = null,
                completedAtMs = System.currentTimeMillis(),
                segmentsDone = it.segmentsTotal,
            )
        }
    }

    private fun checkControl(downloadId: Long) {
        synchronized(cancelRequested) {
            if (downloadId in cancelRequested) throw CancelRequested()
        }
        synchronized(pauseRequested) {
            if (downloadId in pauseRequested) throw PauseRequested()
        }
        if (!isTorReady()) throw TorNotReadyException()
    }

    private suspend fun updateRecord(
        id: Long,
        transform: (DownloadRecord) -> DownloadRecord,
    ) {
        dao.byId(id)?.let { dao.update(transform(it)) }
    }

    private fun refreshSpeeds() {
        _items.update { items ->
            items.map { it.copy(speedBytesPerSec = speeds[it.id] ?: 0) }
        }
    }

    private fun persistHlsProgress(
        id: Long,
        progress: HlsProgress,
        totalSegments: Int,
    ) {
        scope.launch {
            updateRecord(id) {
                it.copy(
                    segmentsDone =
                        progress.videoSegmentsDone + progress.audioSegmentsDone,
                    segmentsTotal = totalSegments,
                    bytesDownloaded = progress.videoBytes + progress.audioBytes,
                )
            }
        }
    }

    private fun hlsStateFile(id: Long): File =
        storage.partialFile(id, "state")

    private fun loadHlsProgress(id: Long): HlsProgress {
        val file = hlsStateFile(id)
        if (!file.exists()) return HlsProgress()
        val parts = runCatching { file.readText().trim().split(',') }
            .getOrDefault(emptyList())
        if (parts.size != 4) return HlsProgress()
        return HlsProgress(
            videoSegmentsDone = parts[0].toIntOrNull() ?: 0,
            audioSegmentsDone = parts[1].toIntOrNull() ?: 0,
            videoBytes = parts[2].toLongOrNull() ?: 0,
            audioBytes = parts[3].toLongOrNull() ?: 0,
        )
    }

    private fun saveHlsProgress(id: Long, progress: HlsProgress) {
        runCatching {
            hlsStateFile(id).writeText(
                "${progress.videoSegmentsDone},${progress.audioSegmentsDone}," +
                    "${progress.videoBytes},${progress.audioBytes}",
            )
        }
    }

    private fun truncateTo(file: File, length: Long) {
        if (!file.exists()) return
        if (file.length() > length) {
            java.io.RandomAccessFile(file, "rw").use { it.setLength(length) }
        }
    }

    private fun fallbackStem(kind: MediaKind): String = when (kind) {
        MediaKind.VIDEO_FILE, MediaKind.HLS, MediaKind.DASH -> "video"
        MediaKind.AUDIO_FILE -> "audio"
        MediaKind.IMAGE -> "image"
        MediaKind.SUBTITLE -> "subtitles"
        MediaKind.UNKNOWN -> "download"
    }

}


/**
 * HLS variant choice by scraper quality rule. Pure and tested.
 * Rule ids mirror scraper.HlsQualityRule; unknown/null = highest.
 */
object HlsQualitySelection {

    fun choose(variants: List<HlsVariant>, ruleId: String?): HlsVariant? {
        if (variants.isEmpty()) return null
        val byQuality = variants.sortedWith(
            compareByDescending<HlsVariant> {
                maxOf(it.bandwidth, it.averageBandwidth)
            }.thenByDescending { it.height },
        )
        return when (ruleId) {
            "lowest" -> byQuality.last()
            "max_1080" -> capped(byQuality, 1080)
            "max_720" -> capped(byQuality, 720)
            "max_480" -> capped(byQuality, 480)
            else -> byQuality.first()
        }
    }

    private fun capped(
        byQuality: List<HlsVariant>,
        maxHeight: Int,
    ): HlsVariant =
        byQuality.firstOrNull { it.height in 1..maxHeight }
            ?: byQuality.last()
}
