package com.makoa.browser.scraper

import android.content.Context
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.crash.Redactor
import com.makoa.browser.downloads.DownloadEngine
import com.makoa.browser.downloads.DownloadStatus
import com.makoa.browser.downloads.DownloadStorage
import com.makoa.browser.downloads.HttpStatusException
import com.makoa.browser.downloads.TorHttpClient
import com.makoa.browser.downloads.TorNotReadyException
import com.makoa.browser.gecko.GeckoEngine
import com.makoa.browser.gecko.SnapshotOutcome
import com.makoa.browser.gecko.isRetryableSnapshotError
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaClassifier
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Media candidates from snapshot URLs, classified + deduped. */
internal fun mediaFromUrls(
    urls: List<String>,
    pageUrl: String?,
    pageTitle: String?,
    source: String,
): List<DetectedMedia> = urls.distinct().mapNotNull { url ->
    val kind = MediaClassifier.classify(url)
    if (kind == MediaKind.UNKNOWN) {
        null
    } else {
        DetectedMedia(
            url = url,
            kind = kind,
            pageUrl = pageUrl,
            pageTitle = pageTitle,
            source = source,
        )
    }
}

/**
 * Auto-detect failure dialog text: states what actually failed.
 * Never assumes the user forgot to load a page (v1.0.0 did, and
 * hid the proven no-active-tab extension failure). Pure,
 * unit-tested.
 */
internal fun autoDetectFailureMessage(
    outcome: SnapshotOutcome.Failure,
): String = when (outcome.error) {
    "no-links" ->
        "This page was read, but it has no links to detect " +
            "from. Open a listing page with item links, then " +
            "auto-detect."
    "native-port-not-connected" ->
        "The bridge extension is not connected yet, so the " +
            "page could not be read. Wait for Tor/extension " +
            "startup, then try again. (native-port-not-connected)"
    "timeout" ->
        "The extension did not answer while reading this page " +
            "(timeout). Reload the page and try auto-detect " +
            "again."
    else ->
        "Extension could not read this page: ${outcome.error}"
}

internal fun mergeMedia(
    first: List<DetectedMedia>,
    second: List<DetectedMedia>,
): List<DetectedMedia> {
    val byUrl = linkedMapOf<String, DetectedMedia>()
    (first + second).forEach { media ->
        if (media.url !in byUrl) byUrl[media.url] = media
    }
    return byUrl.values.toList()
}

/**
 * Visible-tab navigator: drives the real Gecko tab and collects
 * page data through the bridge extension. This is the default —
 * JS-rendered listings/players work, and Brandon can watch the
 * crawl. One tab, sequential, screen kept awake by the UI layer.
 */
class VisibleTabNavigator(
    private val gecko: GeckoEngine,
    private val log: (String) -> Unit = {},
) : CrawlNavigator {

    override suspend fun loadListing(
        url: String,
        config: SiteConfig,
    ): PageSnapshot? {
        gecko.load(url)
        if (!waitForUrl(url, timeoutMs = 45_000)) {
            // Still try collecting: redirects may have landed on an
            // equivalent listing URL.
            if (gecko.state.value.activeTab.lastError != null) return null
        }
        waitForLoadComplete(timeoutMs = 30_000)
        repeat(3) {
            val snapshot = gecko.collectActivePage(
                itemSelector = config.itemSelector,
                mediaSelector = config.mediaSelector,
            )
            if (snapshot != null) return snapshot
            delay(750)
        }
        return null
    }

    override suspend fun openItem(
        item: ItemLink,
        config: SiteConfig,
    ): ItemVisit {
        val previousUrl = gecko.state.value.activeTab.url
        gecko.load(item.url)
        val deadline = System.currentTimeMillis() +
            config.inaccessibleTimeoutSec * 1000L
        var accessible = false
        while (System.currentTimeMillis() < deadline) {
            val tab = gecko.state.value.activeTab
            if (isAccessibleUrl(config, item, tab.url, previousUrl)) {
                accessible = true
                break
            }
            if (tab.lastError != null && !tab.isLoading &&
                tab.url == item.url
            ) {
                break
            }
            delay(250)
        }
        val finalUrl = gecko.state.value.activeTab.url
        if (!accessible) {
            return ItemVisit(
                accessible = false,
                finalUrl = finalUrl,
                error = "Item did not route to the expected pattern",
            )
        }
        waitForLoadComplete(timeoutMs = 30_000)
        // Adaptive media sniff: players fetch playlists after
        // load, sometimes slowly over Tor. Wait up to the
        // config timeout (min 15s), exit as soon as media is
        // detected. A valid item with no media after the full
        // window is the quota/login-wall signal upstream.
        val sniffStart = System.currentTimeMillis()
        val sniffWindowMs =
            (config.inaccessibleTimeoutSec * 1000L)
                .coerceIn(15_000L, 45_000L)
        var media: List<DetectedMedia> = emptyList()
        var collectError: String? = null
        while (true) {
            val tab = gecko.state.value.activeTab
            // Sniffed network media alone is enough; only pay
            // the collect round-trip when nothing sniffed yet.
            media = collectMedia(
                config, tab.detectedMedia, null,
                gecko.state.value.activeTab.url,
            )
            if (media.isEmpty()) {
                when (val outcome = gecko.collectActivePageResult(
                    itemSelector = "",
                    mediaSelector = config.mediaSelector,
                    timeoutMs = 3_000,
                )) {
                    is SnapshotOutcome.Success -> {
                        collectError = null
                        media = collectMedia(
                            config, tab.detectedMedia,
                            outcome.snapshot,
                            gecko.state.value.activeTab.url,
                        )
                    }
                    is SnapshotOutcome.Failure ->
                        collectError = outcome.error
                }
            }
            if (MediaSelection.choose(config, media) != null ||
                System.currentTimeMillis() - sniffStart >=
                sniffWindowMs
            ) {
                break
            }
            delay(750)
        }
        log(
            "scraper sniff id=${item.id} " +
                "waitedMs=${System.currentTimeMillis() - sniffStart} " +
                "detected=${media.size}" +
                (collectError?.let { " collectError=$it" } ?: ""),
        )
        return ItemVisit(
            accessible = true,
            finalUrl = gecko.state.value.activeTab.url,
            media = media,
            error = if (media.isEmpty()) collectError else null,
        )
    }

    private fun collectMedia(
        config: SiteConfig,
        sniffed: List<DetectedMedia>,
        snapshot: PageSnapshot?,
        itemPageUrl: String? = null,
    ): List<DetectedMedia> {
        if (config.mediaRule == MediaRule.SELECTOR) {
            // Scope rule: a selector config downloads exactly
            // what the selector matches. No sniffed-HLS
            // substitution when it matches nothing.
            return mediaFromUrls(
                snapshot?.selectorMediaUrls ?: emptyList(),
                snapshot?.url,
                snapshot?.title,
                source = "selector",
            )
        }
        val fromPage = mediaFromUrls(
            snapshot?.mediaUrls ?: emptyList(),
            snapshot?.url,
            snapshot?.title,
            source = "content",
        )
        // Sniffed media must belong to this item page, not a
        // listing or another tab that leaked into attribution.
        val scopedSniffed = sniffed.filter { media ->
            val page = media.pageUrl
            page == null || itemPageUrl == null ||
                samePage(page, itemPageUrl)
        }
        return mergeMedia(scopedSniffed, fromPage)
    }

    private fun samePage(a: String, b: String): Boolean {
        fun norm(url: String) = url.substringBefore('#')
            .substringBefore('?').trimEnd('/').lowercase()
        return norm(a) == norm(b)
    }

    private suspend fun waitForUrl(url: String, timeoutMs: Long): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (gecko.state.value.activeTab.url == url) return true
            delay(250)
        }
        return gecko.state.value.activeTab.url == url
    }

    private suspend fun waitForLoadComplete(timeoutMs: Long) {
        val deadline = System.currentTimeMillis() + timeoutMs
        // Give navigation a moment to start before judging idle.
        delay(400)
        while (System.currentTimeMillis() < deadline) {
            val tab = gecko.state.value.activeTab
            if (!tab.isLoading && tab.progress >= 100) return
            delay(250)
        }
    }

    companion object {
        /**
         * Accessible = final URL routes to the expected item: same
         * extracted ID when a pattern/regex is set; otherwise the
         * URL actually changed from the listing and loaded.
         */
        fun isAccessibleUrl(
            config: SiteConfig,
            item: ItemLink,
            finalUrl: String,
            previousUrl: String,
        ): Boolean {
            if (!ItemMatcher.isHttpUrl(finalUrl)) return false
            if (config.itemPattern.isNotBlank() ||
                config.itemRegex.isNotBlank()
            ) {
                return ItemMatcher.extractId(config, finalUrl) == item.id
            }
            return finalUrl != previousUrl && finalUrl != "about:blank"
        }
    }
}

/**
 * Background-fetch navigator: Tor HTTP + HTML parsing. Honest
 * limitation (labeled in UI/docs): server HTML only — JS-rendered
 * listings, players that build stream URLs in script, and
 * click-to-route items will not work here. Visible tab is default.
 */
class BackgroundFetchNavigator(
    private val isTorReady: () -> Boolean,
    private val socksPort: () -> Int,
) : CrawlNavigator {

    private fun client() = TorHttpClient(
        socksPort = socksPort(),
        isTorReady = isTorReady,
    )

    override suspend fun loadListing(
        url: String,
        config: SiteConfig,
    ): PageSnapshot? = withContext(Dispatchers.IO) {
        val fetched = fetch(url) ?: return@withContext null
        snapshotFromHtml(fetched.second, fetched.first, config)
    }

    override suspend fun openItem(
        item: ItemLink,
        config: SiteConfig,
    ): ItemVisit = withContext(Dispatchers.IO) {
        val fetched = try {
            fetch(item.url)
        } catch (e: HttpStatusException) {
            return@withContext ItemVisit(
                accessible = false,
                finalUrl = item.url,
                error = "Item returned HTTP ${e.status}",
            )
        } catch (e: TorNotReadyException) {
            throw e
        } catch (e: Exception) {
            return@withContext ItemVisit(
                accessible = false,
                finalUrl = item.url,
                error = Redactor.redact(e.message ?: "Fetch failed"),
            )
        }
        if (fetched == null) {
            return@withContext ItemVisit(
                accessible = false,
                finalUrl = item.url,
                error = "Item could not be fetched",
            )
        }
        val (finalUrl, html) = fetched
        val accessible = if (config.itemPattern.isNotBlank() ||
            config.itemRegex.isNotBlank()
        ) {
            ItemMatcher.extractId(config, finalUrl) == item.id
        } else {
            true
        }
        if (!accessible) {
            return@withContext ItemVisit(
                accessible = false,
                finalUrl = finalUrl,
                error = "Item did not route to the expected pattern",
            )
        }
        val snapshot = snapshotFromHtml(html, finalUrl, config)
        val media = when (config.mediaRule) {
            MediaRule.SELECTOR -> mediaFromUrls(
                snapshot.selectorMediaUrls,
                finalUrl,
                snapshot.title,
                source = "selector",
            )
            else -> mergeMedia(
                mediaFromUrls(
                    snapshot.mediaUrls,
                    finalUrl,
                    snapshot.title,
                    source = "content",
                ),
                // Playlist/file links in anchors count too.
                mediaFromUrls(
                    snapshot.links.map { it.url },
                    finalUrl,
                    snapshot.title,
                    source = "content",
                ),
            )
        }
        ItemVisit(accessible = true, finalUrl = finalUrl, media = media)
    }

    /** (finalUrl, html) or null; HTTP errors throw HttpStatus. */
    private fun fetch(url: String): Pair<String, String>? {
        val (response, bytes) = client().getBytes(
            url,
            maxBytes = HtmlLinks.MAX_HTML_CHARS,
        )
        val finalUrl = response.finalUrl
        response.close()
        return finalUrl to bytes.toString(Charsets.UTF_8)
    }

    private fun snapshotFromHtml(
        html: String,
        url: String,
        config: SiteConfig,
    ): PageSnapshot {
        val parsed = HtmlLinks.parse(html, url)
        val links = if (config.itemSelector.isNotBlank() &&
            SelectorSubset.isSupported(config.itemSelector)
        ) {
            SelectorSubset.filterAnchors(html, url, config.itemSelector)
        } else {
            parsed.links
        }
        val selectorMedia = if (config.mediaSelector.isNotBlank() &&
            SelectorSubset.isSupported(config.mediaSelector)
        ) {
            SelectorSubset.filterMedia(html, url, config.mediaSelector)
        } else {
            emptyList()
        }
        return parsed.copy(
            links = links,
            selectorMediaUrls = selectorMedia,
        )
    }
}

/**
 * Scraper downloader over the Phase 2 manager: exact config
 * filename, per-config folder, HLS quality rule, origin-keyed
 * dedupe/partial-retry. All bytes through Tor (engine invariant).
 */
class ScraperDownloader(
    private val downloads: DownloadEngine,
    private val storage: DownloadStorage,
    private val globalFolderUri: () -> String?,
) : CrawlDownloader {

    @Volatile private var activeDownloadId: Long? = null
    @Volatile private var stopRequested = false

    override fun existingState(
        config: SiteConfig,
        item: ItemLink,
        page: Int,
    ): ExistingState {
        val folder = config.saveFolderUri ?: globalFolderUri()
        val saved = storage.listSavedFiles(folder)
        if (saved.isEmpty()) return ExistingState.NONE
        val rendered = ScraperFilenames.render(config, item.id, page, null)
        val stem = rendered.substringBeforeLast('.', rendered)
        val complete = saved.any { (name, size) ->
            size > 0 && (
                name.equals(rendered, ignoreCase = true) ||
                    name.substringBeforeLast('.', name)
                        .equals(stem, ignoreCase = true)
                )
        }
        return if (complete) ExistingState.COMPLETE else ExistingState.NONE
    }

    override suspend fun save(
        config: SiteConfig,
        item: ItemLink,
        page: Int,
        media: DetectedMedia,
    ): SaveOutcome {
        stopRequested = false
        if (config.skipExisting &&
            existingState(config, item, page) == ExistingState.COMPLETE
        ) {
            return SaveOutcome.SkippedExisting
        }
        val originKey = "${config.id}:${item.id}"
        val extension = ScraperFilenames.extensionFor(
            media.kind,
            media.mimeType,
            media.url,
        )
        val fileName = ScraperFilenames.render(
            config,
            item.id,
            page,
            extension,
        )

        // Partial retry: same origin + same media URL resumes the
        // existing record; a changed URL starts fresh (resuming a
        // different file's bytes would corrupt it).
        val prior = downloads.latestByOrigin(originKey)
        val downloadId = when {
            prior != null &&
                prior.status != DownloadStatus.COMPLETED &&
                prior.url == media.url -> {
                downloads.resume(prior.id)
                prior.id
            }
            prior != null && prior.status == DownloadStatus.COMPLETED &&
                config.skipExisting -> {
                return SaveOutcome.SkippedExisting
            }
            else -> downloads.enqueueRecord(
                url = media.url,
                kind = media.kind,
                fileName = fileName,
                pageTitle = media.pageTitle,
                mimeType = media.mimeType,
                totalBytes = media.contentLength ?: -1,
                exactFileName = true,
                safFolderUri = config.saveFolderUri,
                hlsQuality = config.hlsQuality.id,
                originKey = originKey,
            )
        }
        activeDownloadId = downloadId
        try {
            val finished = downloads.awaitCompletion(downloadId) {
                !stopRequested
            } ?: return SaveOutcome.Failed("Download record missing")
            return when (finished.status) {
                DownloadStatus.COMPLETED ->
                    SaveOutcome.Saved(finished.fileName)
                DownloadStatus.PAUSED ->
                    SaveOutcome.Failed("Stopped")
                else -> SaveOutcome.Failed(
                    finished.error ?: "Download ${finished.status.name.lowercase()}",
                )
            }
        } finally {
            activeDownloadId = null
        }
    }

    override fun pauseCurrent() {
        activeDownloadId?.let { downloads.pause(it) }
    }

    override fun resumeCurrent() {
        activeDownloadId?.let { downloads.resume(it) }
    }

    override fun stopCurrent() {
        stopRequested = true
        // Pause (not cancel): partial bytes stay for retry.
        activeDownloadId?.let { downloads.pause(it) }
    }
}

sealed interface DryRunUiState {
    data object Idle : DryRunUiState
    data object Loading : DryRunUiState
    data class Ready(val config: SiteConfig, val result: DryRunResult) :
        DryRunUiState
    data class Failed(val message: String) : DryRunUiState
}

sealed interface AutoDetectUiState {
    data object Idle : AutoDetectUiState
    data object Loading : AutoDetectUiState
    data class Ready(val proposal: AutoDetectProposal) : AutoDetectUiState
    data class Failed(val message: String) : AutoDetectUiState
}

/**
 * Owns crawl lifecycle for the UI: one crawl at a time, Standard
 * override while active, identity rotation coordination, resume
 * persistence, dry run, and auto-detect.
 */
class ScraperController(
    context: Context,
    private val repository: ScraperRepository,
    private val gecko: GeckoEngine,
    private val downloads: DownloadEngine,
    private val storage: DownloadStorage,
    private val globalFolderUri: () -> String?,
    private val isTorReady: () -> Boolean,
    private val socksPort: () -> Int,
    private val rotateIdentity: suspend () -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _progress = MutableStateFlow(CrawlProgress())
    val progress: StateFlow<CrawlProgress> = _progress.asStateFlow()

    private val _dryRun = MutableStateFlow<DryRunUiState>(DryRunUiState.Idle)
    val dryRun: StateFlow<DryRunUiState> = _dryRun.asStateFlow()

    private val _autoDetect =
        MutableStateFlow<AutoDetectUiState>(AutoDetectUiState.Idle)
    val autoDetect: StateFlow<AutoDetectUiState> = _autoDetect.asStateFlow()

    private var runner: CrawlRunner? = null
    private var crawlJob: Job? = null

    val isCrawling: Boolean get() = crawlJob?.isActive == true

    private fun navigatorFor(config: SiteConfig): CrawlNavigator =
        when (config.crawlMode) {
            CrawlMode.VISIBLE_TAB -> VisibleTabNavigator(gecko) { message ->
                CrashLog.logError(appContext, "scraper", message)
            }
            CrawlMode.BACKGROUND_FETCH -> BackgroundFetchNavigator(
                isTorReady = isTorReady,
                socksPort = socksPort,
            )
        }

    private fun downloader() = ScraperDownloader(
        downloads = downloads,
        storage = storage,
        globalFolderUri = globalFolderUri,
    )

    fun startCrawl(config: SiteConfig, resume: Boolean) {
        if (isCrawling) return
        // Scraper forces Standard for its site, visibly (shell pill
        // + crawl screen); global setting untouched.
        gecko.setScraperStandardOverride(true)
        crawlJob = scope.launch {
            try {
                val resumeState = if (resume) {
                    repository.resumeState(config.id)
                } else {
                    repository.clearResume(config.id)
                    null
                }
                val crawlRunner = CrawlRunner(
                    navigator = navigatorFor(config),
                    downloader = downloader(),
                    rotateIdentity = rotateIdentity,
                    isTorReady = isTorReady,
                    persistResume = { state ->
                        if (state == null) {
                            repository.clearResume(config.id)
                        } else {
                            repository.persistResume(state)
                        }
                    },
                    onProgress = { _progress.value = it },
                    log = { message ->
                        CrashLog.logError(appContext, "scraper", message)
                    },
                )
                runner = crawlRunner
                val watchdog = scope.launch {
                    var lastSignature = ""
                    var lastChangeAt = System.currentTimeMillis()
                    var loggedStall = false
                    while (isActive) {
                        delay(15_000)
                        val prog = _progress.value
                        if (!prog.isActive ||
                            prog.phase == CrawlPhase.PAUSED
                        ) {
                            lastChangeAt = System.currentTimeMillis()
                            loggedStall = false
                            continue
                        }
                        val bytes = downloads.items.value
                            .sumOf { it.bytesDownloaded }
                        val signature = "${prog.phase}:${prog.page}:" +
                            "${prog.itemIndex}:${prog.currentId}:" +
                            "${prog.saved}:${prog.awaiting}:$bytes"
                        if (signature != lastSignature) {
                            lastSignature = signature
                            lastChangeAt = System.currentTimeMillis()
                            loggedStall = false
                        } else if (
                            System.currentTimeMillis() - lastChangeAt >
                            120_000 && !loggedStall
                        ) {
                            loggedStall = true
                            CrashLog.logError(
                                appContext, "scraper",
                                "crawl watchdog stalled 120s " +
                                    "phase=${prog.phase} " +
                                    "page=${prog.page} " +
                                    "item=${prog.itemIndex}/" +
                                    "${prog.itemTotal} " +
                                    "id=${prog.currentId} " +
                                    "awaiting=${prog.awaiting}",
                            )
                            _progress.value = prog.copy(
                                message = "No progress for 2 min — " +
                                    "waiting on: " +
                                    prog.awaiting.ifBlank { "unknown" } +
                                    ". Recovery attempted; stop/resume " +
                                    "keeps your place.",
                            )
                            // Recovery step: nudge resume paths.
                            crawlRunner.resume()
                        }
                    }
                }
                try {
                    crawlRunner.run(config, resumeState)
                } finally {
                    watchdog.cancel()
                }
            } catch (e: Exception) {
                _progress.value = _progress.value.copy(
                    phase = CrawlPhase.ERROR,
                    message = "Crawl error: ${e.javaClass.simpleName}",
                )
                CrashLog.logError(
                    appContext,
                    "scraper",
                    "crawl error type=${e.javaClass.simpleName}",
                )
            } finally {
                runner = null
                gecko.setScraperStandardOverride(false)
            }
        }
    }

    fun pauseCrawl() {
        runner?.pause()
        _progress.value = _progress.value.copy(
            phase = CrawlPhase.PAUSED,
            message = "Paused",
        )
    }

    fun resumeCrawl() {
        runner?.resume()
        _progress.value = _progress.value.copy(
            phase = CrawlPhase.RUNNING,
            message = "Running",
        )
    }

    fun stopCrawl() {
        runner?.stop()
    }

    fun dismissProgress() {
        if (!isCrawling) _progress.value = CrawlProgress()
    }

    fun discardResume(configId: Long) {
        scope.launch { repository.clearResume(configId) }
    }

    fun dryRun(config: SiteConfig) {
        if (_dryRun.value is DryRunUiState.Loading) return
        _dryRun.value = DryRunUiState.Loading
        if (config.crawlMode == CrawlMode.VISIBLE_TAB) {
            gecko.setScraperStandardOverride(true)
        }
        scope.launch {
            try {
                if (!isTorReady()) {
                    _dryRun.value = DryRunUiState.Failed(
                        "Tor is not connected — dry run needs Tor " +
                            "and never goes direct.",
                    )
                    return@launch
                }
                val result = DryRunner.preview(
                    config = config,
                    navigator = navigatorFor(config),
                    downloader = downloader(),
                )
                _dryRun.value = DryRunUiState.Ready(config, result)
            } catch (e: Exception) {
                _dryRun.value = DryRunUiState.Failed(
                    Redactor.redact(
                        e.message ?: "Dry run failed (${e.javaClass.simpleName})",
                    ),
                )
            } finally {
                if (!isCrawling) gecko.setScraperStandardOverride(false)
            }
        }
    }

    fun clearDryRun() {
        _dryRun.value = DryRunUiState.Idle
    }

    /** Auto-detect from the page currently in the active tab. */
    fun autoDetectCurrentPage() {
        if (_autoDetect.value is AutoDetectUiState.Loading) return
        _autoDetect.value = AutoDetectUiState.Loading
        // If the page was loaded under Safer/Safest, JS may be
        // off in it and no content script exists to answer.
        // The Standard override only helps after a reload.
        val jsMayBeOff = gecko.state.value.effectiveSecurityLevel !=
            SecurityLevel.STANDARD
        gecko.setScraperStandardOverride(true)
        scope.launch {
            try {
                if (jsMayBeOff) gecko.reloadActiveTabAndWait()
                var outcome = gecko.collectActivePageResult()
                if (outcome is SnapshotOutcome.Failure &&
                    isRetryableSnapshotError(outcome.error)
                ) {
                    // Bounded single retry: reload once (page may
                    // predate the extension) and collect again.
                    if (gecko.reloadActiveTabAndWait()) {
                        outcome = gecko.collectActivePageResult()
                    }
                }
                _autoDetect.value = when (outcome) {
                    is SnapshotOutcome.Success ->
                        if (outcome.snapshot.links.isEmpty()) {
                            AutoDetectUiState.Failed(
                                autoDetectFailureMessage(
                                    SnapshotOutcome.Failure("no-links"),
                                ),
                            )
                        } else {
                            AutoDetectUiState.Ready(
                                AutoDetect.propose(outcome.snapshot),
                            )
                        }
                    is SnapshotOutcome.Failure ->
                        AutoDetectUiState.Failed(
                            autoDetectFailureMessage(outcome),
                        )
                }
            } catch (e: Exception) {
                _autoDetect.value = AutoDetectUiState.Failed(
                    Redactor.redact(
                        e.message ?: "Auto-detect failed",
                    ),
                )
            } finally {
                if (!isCrawling) gecko.setScraperStandardOverride(false)
            }
        }
    }

    fun clearAutoDetect() {
        _autoDetect.value = AutoDetectUiState.Idle
    }
}
