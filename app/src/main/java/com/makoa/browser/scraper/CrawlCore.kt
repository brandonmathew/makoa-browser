package com.makoa.browser.scraper

import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.delay

enum class CrawlPhase {
    IDLE,
    RUNNING,
    PAUSED,
    TOR_OFF,
    STOPPED,
    COMPLETE,
    ERROR,
}

/** Live crawl progress for the UI. IDs/counts only, never URLs. */
data class CrawlProgress(
    val configId: Long = 0,
    val configName: String = "",
    val phase: CrawlPhase = CrawlPhase.IDLE,
    val page: Int = 0,
    val itemIndex: Int = 0,
    val itemTotal: Int = 0,
    val currentId: String? = null,
    val saved: Int = 0,
    val skippedExisting: Int = 0,
    val inaccessible: Int = 0,
    val failed: Int = 0,
    val rotations: Int = 0,
    val successesSinceRotation: Int = 0,
    val message: String = "",
    /** What the crawl is waiting on right now (UI + watchdog). */
    val awaiting: String = "",
    val hasResumeState: Boolean = false,
) {
    val isActive: Boolean
        get() = phase == CrawlPhase.RUNNING ||
            phase == CrawlPhase.PAUSED ||
            phase == CrawlPhase.TOR_OFF
}

/**
 * Persisted resume state, stored outside the page so it survives
 * stop, app restart, and identity changes (which wipe tabs/site
 * data). Contains the pending item queue for the current listing;
 * it lives on-device only and is never logged or exported.
 */
data class CrawlResumeState(
    val configId: Long,
    val nextPage: Int = 1,
    val nextListingUrl: String? = null,
    val pendingItems: List<ItemLink> = emptyList(),
    val itemIndexInListing: Int = 0,
    val itemTotalInListing: Int = 0,
    val nextIdValue: Long = 1,
    val urlListIndex: Int = 0,
    val saved: Int = 0,
    val skippedExisting: Int = 0,
    val inaccessible: Int = 0,
    val failed: Int = 0,
    val rotations: Int = 0,
    val successesSinceRotation: Int = 0,
    val updatedAtMs: Long = System.currentTimeMillis(),
)

/** Result of opening one item. */
data class ItemVisit(
    val accessible: Boolean,
    val finalUrl: String,
    val media: List<DetectedMedia> = emptyList(),
    val error: String? = null,
)

enum class ExistingState { NONE, COMPLETE, PARTIAL }

/** One item attempt outcome; drives failure-identity rotation. */
enum class ItemOutcome {
    SAVED, SKIPPED_EXISTING, INACCESSIBLE, NO_MEDIA, FAILED,
    /** Collect/host-permission failure: page could not be read. */
    COLLECT_FAILED,
}

sealed interface SaveOutcome {
    data class Saved(val fileName: String) : SaveOutcome
    data object SkippedExisting : SaveOutcome
    data class Failed(val message: String) : SaveOutcome
}

/**
 * Page navigation/collection, implemented by the visible-tab
 * (Gecko + extension) and background-fetch (Tor HTTP + HTML parse)
 * navigators, and by fakes in tests.
 */
interface CrawlNavigator {
    /** Loads a listing page and returns its snapshot, or null. */
    suspend fun loadListing(url: String, config: SiteConfig): PageSnapshot?

    /**
     * Opens one item. Accessible means the final URL routes to the
     * expected item pattern within the config timeout; media is
     * whatever the sniffer/selector found on the item page.
     */
    suspend fun openItem(item: ItemLink, config: SiteConfig): ItemVisit
}

/** Download/dedupe side, implemented over the Phase 2 manager. */
interface CrawlDownloader {
    fun existingState(
        config: SiteConfig,
        item: ItemLink,
        page: Int,
    ): ExistingState

    suspend fun save(
        config: SiteConfig,
        item: ItemLink,
        page: Int,
        media: DetectedMedia,
    ): SaveOutcome

    /** Pause/resume/stop the in-flight download, partial kept. */
    fun pauseCurrent() {}
    fun resumeCurrent() {}
    fun stopCurrent() {}
}

/** Media choice from a detected list. Pure and unit-tested. */
object MediaSelection {

    private val preference = listOf(
        MediaKind.HLS,
        MediaKind.VIDEO_FILE,
        MediaKind.AUDIO_FILE,
        MediaKind.IMAGE,
        MediaKind.SUBTITLE,
        MediaKind.DASH,
    )

    fun choose(
        config: SiteConfig,
        media: List<DetectedMedia>,
    ): DetectedMedia? {
        val candidates = media.filter { candidate ->
            candidate.isDownloadable &&
                candidate.kind in config.allowedKinds &&
                candidate.kind != MediaKind.DASH &&
                (config.mediaRule != MediaRule.URL_PATTERN ||
                    SafeRegex.matches(
                        config.mediaUrlPattern.trim(),
                        candidate.url,
                    ))
        }
        // Scope rule: when the config allows video, only video
        // is downloaded — an image/audio/subtitle on the item
        // page is never substituted for the specified video.
        // Non-video kinds are chosen only when the config
        // allows no video kind at all.
        // An explicit URL pattern is the specification; the
        // tier rule never overrides it.
        val videoAllowed = config.mediaRule != MediaRule.URL_PATTERN &&
            (MediaKind.HLS in config.allowedKinds ||
                MediaKind.VIDEO_FILE in config.allowedKinds)
        val scoped = if (videoAllowed) {
            candidates.filter {
                it.kind == MediaKind.HLS ||
                    it.kind == MediaKind.VIDEO_FILE
            }
        } else {
            candidates
        }
        return scoped.minByOrNull { preference.indexOf(it.kind) }
    }
}

/** Max failure-triggered identity rotations per item. */
const val MAX_FAILURE_ROTATIONS_PER_ITEM = 3

/**
 * Sequential crawl state machine. One item at a time, in listing
 * order; runs until stopped, listing exhausted, or error.
 *
 * Rules that must never drift (docs/PLAN.md §2):
 *  - inaccessible items are skipped and do NOT count toward
 *    identity rotation;
 *  - identity rotates after every N *successful saves*;
 *  - complete existing files are skipped, partials retried;
 *  - resume state is persisted after every item/page.
 */
class CrawlRunner(
    private val navigator: CrawlNavigator,
    private val downloader: CrawlDownloader,
    private val rotateIdentity: suspend () -> Unit,
    private val isTorReady: () -> Boolean,
    private val persistResume: suspend (CrawlResumeState?) -> Unit,
    private val onProgress: (CrawlProgress) -> Unit,
    private val delayMs: suspend (Long) -> Unit = { delay(it) },
    private val log: (String) -> Unit = {},
) {
    @Volatile private var pauseRequested = false
    @Volatile private var stopRequested = false

    fun pause() {
        pauseRequested = true
        downloader.pauseCurrent()
    }

    fun resume() {
        pauseRequested = false
        downloader.resumeCurrent()
    }

    fun stop() {
        stopRequested = true
        pauseRequested = false
        downloader.stopCurrent()
    }

    private class StopCrawl : Exception()

    suspend fun run(
        config: SiteConfig,
        resumeFrom: CrawlResumeState? = null,
    ): CrawlProgress {
        pauseRequested = false
        stopRequested = false
        var progress = CrawlProgress(
            configId = config.id,
            configName = config.name,
            phase = CrawlPhase.RUNNING,
            page = resumeFrom?.nextPage ?: config.startPage,
            saved = resumeFrom?.saved ?: 0,
            skippedExisting = resumeFrom?.skippedExisting ?: 0,
            inaccessible = resumeFrom?.inaccessible ?: 0,
            failed = resumeFrom?.failed ?: 0,
            rotations = resumeFrom?.rotations ?: 0,
            successesSinceRotation =
                resumeFrom?.successesSinceRotation ?: 0,
            hasResumeState = resumeFrom != null,
            message = if (resumeFrom != null) "Resuming crawl" else "Starting crawl",
        )
        fun emit(transform: (CrawlProgress) -> CrawlProgress) {
            progress = transform(progress)
            onProgress(progress)
        }
        emit { it }

        var pending: List<ItemLink> = resumeFrom?.pendingItems ?: emptyList()
        var pendingIndex = 0
        var listingTotal = resumeFrom?.itemTotalInListing ?: 0
        var nextPage = resumeFrom?.nextPage ?: config.startPage
        var nextListingUrl: String? = resumeFrom?.nextListingUrl
            ?: config.firstListingUrl()
        var nextIdValue = resumeFrom?.nextIdValue ?: config.idRangeStart
        var urlListIndex = resumeFrom?.urlListIndex ?: 0
        var currentPageForItems = nextPage

        suspend fun persist() {
            persistResume(
                CrawlResumeState(
                    configId = config.id,
                    nextPage = nextPage,
                    nextListingUrl = nextListingUrl,
                    pendingItems = pending.drop(pendingIndex),
                    itemIndexInListing = pendingIndex,
                    itemTotalInListing = listingTotal,
                    nextIdValue = nextIdValue,
                    urlListIndex = urlListIndex,
                    saved = progress.saved,
                    skippedExisting = progress.skippedExisting,
                    inaccessible = progress.inaccessible,
                    failed = progress.failed,
                    rotations = progress.rotations,
                    successesSinceRotation = progress.successesSinceRotation,
                ),
            )
        }

        suspend fun gate() {
            while (true) {
                if (stopRequested) throw StopCrawl()
                when {
                    !isTorReady() -> {
                        emit {
                            it.copy(
                                phase = CrawlPhase.TOR_OFF,
                                awaiting = "Waiting for Tor",
                                message = "Tor reconnecting — crawl " +
                                    "paused, will resume automatically. " +
                                    "Nothing goes direct.",
                            )
                        }
                        delayMs(1_000)
                    }
                    pauseRequested -> {
                        emit {
                            it.copy(
                                phase = CrawlPhase.PAUSED,
                                awaiting = "Paused by user",
                                message = "Paused",
                            )
                        }
                        delayMs(500)
                    }
                    else -> {
                        if (progress.phase != CrawlPhase.RUNNING) {
                            emit {
                                it.copy(
                                    phase = CrawlPhase.RUNNING,
                                    message = "Running",
                                )
                            }
                        }
                        return
                    }
                }
            }
        }

        suspend fun rotateNow(reason: String, message: String) {
            gate()
            emit {
                it.copy(
                    awaiting = "Rotating Tor identity",
                    message = message,
                )
            }
            log(
                "scraper rotate reason=$reason config=${config.id} " +
                    "saved=${progress.saved} " +
                    "rotations=${progress.rotations + 1}",
            )
            rotateIdentity()
            emit {
                it.copy(
                    rotations = it.rotations + 1,
                    successesSinceRotation = 0,
                    message = "Running",
                )
            }
            persist()
        }

        suspend fun maybeRotate() {
            val every = config.rotateEverySuccesses
            if (every <= 0) return
            if (progress.successesSinceRotation < every) return
            rotateNow(
                reason = "success-quota",
                message = "New Tor identity after " +
                    "${progress.successesSinceRotation} saves",
            )
        }

        suspend fun processItemOnce(
            item: ItemLink,
            page: Int,
        ): ItemOutcome {
            gate()
            emit {
                it.copy(
                    page = page,
                    currentId = item.id,
                    itemIndex = pendingIndex + 1,
                    itemTotal = listingTotal,
                    awaiting = "Loading next item",
                    message = "Checking item ${item.id}",
                )
            }
            if (config.skipExisting &&
                downloader.existingState(config, item, page) ==
                ExistingState.COMPLETE
            ) {
                emit {
                    it.copy(
                        skippedExisting = it.skippedExisting + 1,
                        message = "Skipped ${item.id} — already saved",
                    )
                }
                log("scraper skip-existing id=${item.id}")
                return ItemOutcome.SKIPPED_EXISTING
            }
            val visit = navigator.openItem(item, config)
            if (stopRequested) throw StopCrawl()
            if (!visit.accessible) {
                emit {
                    it.copy(
                        inaccessible = it.inaccessible + 1,
                        message = "Skipped ${item.id} — inaccessible",
                    )
                }
                log("scraper inaccessible id=${item.id}")
                return ItemOutcome.INACCESSIBLE
            }
            if (visit.error != null && visit.media.isEmpty()) {
                emit {
                    it.copy(
                        failed = it.failed + 1,
                        message = "Could not read ${item.id}: " +
                            visit.error,
                    )
                }
                log(
                    "scraper collect-failed id=${item.id} " +
                        "error=${visit.error}",
                )
                return ItemOutcome.COLLECT_FAILED
            }
            val media = MediaSelection.choose(config, visit.media)
            if (media == null) {
                emit {
                    it.copy(
                        failed = it.failed + 1,
                        message = "No downloadable media on ${item.id}",
                    )
                }
                log("scraper no-media id=${item.id}")
                return ItemOutcome.NO_MEDIA
            }
            emit {
                it.copy(
                    awaiting = "Waiting for download to finish",
                    message = "Saving ${item.id}",
                )
            }
            when (val outcome = downloader.save(config, item, page, media)) {
                is SaveOutcome.Saved -> {
                    emit {
                        it.copy(
                            saved = it.saved + 1,
                            successesSinceRotation =
                                it.successesSinceRotation + 1,
                            message = "Saved ${outcome.fileName}",
                        )
                    }
                    log(
                        "scraper saved id=${item.id} " +
                            "saved=${progress.saved}",
                    )
                    return ItemOutcome.SAVED
                }
                SaveOutcome.SkippedExisting -> {
                    emit {
                        it.copy(
                            skippedExisting = it.skippedExisting + 1,
                            message = "Skipped ${item.id} — already saved",
                        )
                    }
                    return ItemOutcome.SKIPPED_EXISTING
                }
                is SaveOutcome.Failed -> {
                    if (stopRequested) throw StopCrawl()
                    emit {
                        it.copy(
                            failed = it.failed + 1,
                            message = "Failed ${item.id}: ${outcome.message}",
                        )
                    }
                    log(
                        "scraper failed id=${item.id} " +
                            "error=${outcome.message}",
                    )
                    return ItemOutcome.FAILED
                }
            }
        }

        suspend fun processItem(item: ItemLink, page: Int) {
            // Failure = quota signal (site free-view quota per
            // identity): rotate identity immediately and retry
            // the SAME item, bounded, counts rolled back so a
            // quota-blocked valid item is never permanently
            // counted inaccessible/failed/no-media. Tor-loss
            // retries are separate and also bounded.
            var torRetries = 0
            var failureRotations = 0
            while (true) {
                val beforeInaccessible = progress.inaccessible
                val beforeFailed = progress.failed
                val outcome = processItemOnce(item, page)
                if (stopRequested) throw StopCrawl()
                val torLost = !isTorReady()
                val countedBadly =
                    progress.inaccessible > beforeInaccessible ||
                        progress.failed > beforeFailed
                if (torLost && countedBadly && torRetries < 5) {
                    torRetries++
                    emit {
                        it.copy(
                            inaccessible = beforeInaccessible,
                            failed = beforeFailed,
                            message = "Tor reconnecting — crawl " +
                                "paused, will resume at item " +
                                item.id,
                        )
                    }
                    log(
                        "scraper tor-loss retry id=${item.id} " +
                            "attempt=$torRetries",
                    )
                    persist()
                    gate()
                    continue
                }
                val quotaSignal = outcome == ItemOutcome.NO_MEDIA ||
                    outcome == ItemOutcome.FAILED ||
                    outcome == ItemOutcome.COLLECT_FAILED
                if (!quotaSignal || !config.rotateOnFailure ||
                    failureRotations >= MAX_FAILURE_ROTATIONS_PER_ITEM
                ) {
                    return
                }
                failureRotations++
                emit {
                    it.copy(
                        inaccessible = beforeInaccessible,
                        failed = beforeFailed,
                        awaiting = "Rotating Tor identity",
                        message = "Quota reached — rotating " +
                            "identity, retrying item ${item.id} " +
                            "($failureRotations/" +
                            "$MAX_FAILURE_ROTATIONS_PER_ITEM)",
                    )
                }
                log(
                    "scraper quota-rotate id=${item.id} " +
                        "outcome=$outcome " +
                        "attempt=$failureRotations",
                )
                persist()
                rotateNow(
                    reason = "failure-quota",
                    message = "Quota reached — rotating " +
                        "identity, retrying item ${item.id}",
                )
            }
        }

        suspend fun loadListingWithTorRetry(
            url: String,
            config: SiteConfig,
        ): PageSnapshot? {
            var attempt = 0
            var rotatedForListing = false
            while (true) {
                gate()
                val snapshot = navigator.loadListing(url, config)
                if (snapshot != null) return snapshot
                attempt++
                if (attempt > 5) return null
                if (config.rotateOnFailure && !rotatedForListing &&
                    attempt >= 2 && isTorReady()
                ) {
                    rotatedForListing = true
                    log("scraper quota-rotate listing attempt=$attempt")
                    rotateNow(
                        reason = "listing-failure",
                        message = "Listing failed — rotating " +
                            "identity, retrying…",
                    )
                    continue
                }
                // Null while Tor dropped = pause+retry, never
                // terminal ERROR. Null with Tor up may be a slow
                // circuit; bounded retries either way.
                emit {
                    it.copy(
                        phase = if (!isTorReady()) {
                            CrawlPhase.TOR_OFF
                        } else {
                            CrawlPhase.RUNNING
                        },
                        message = "Listing load failed — retrying " +
                            "($attempt/5)" +
                            if (!isTorReady()) {
                                "; Tor reconnecting, crawl paused"
                            } else {
                                ""
                            },
                    )
                }
                log("scraper listing retry attempt=$attempt torReady=${isTorReady()}")
                persist()
                delayMs(3_000L * attempt)
            }
        }

        suspend fun processPending(page: Int) {
            while (pendingIndex < pending.size) {
                maybeRotate()
                val item = pending[pendingIndex]
                processItem(item, page)
                pendingIndex++
                persist()
                if (config.delayBetweenItemsSec > 0 &&
                    pendingIndex < pending.size
                ) {
                    gate()
                    delayMs(config.delayBetweenItemsSec * 1000L)
                }
            }
            pending = emptyList()
            pendingIndex = 0
            listingTotal = 0
        }

        try {
            // Resume inside a listing first.
            if (pending.isNotEmpty()) {
                listingTotal = maxOf(listingTotal, pending.size)
                processPending(currentPageForItems)
            }

            when (config.listingMode) {
                ListingMode.PAGE_TEMPLATE -> {
                    while (true) {
                        gate()
                        val url = config.listingUrlForPage(nextPage)
                            ?: break
                        emit {
                            it.copy(
                                page = nextPage,
                                currentId = null,
                                itemIndex = 0,
                                itemTotal = 0,
                                awaiting = "Loading listing page",
                                message = "Loading listing page $nextPage",
                            )
                        }
                        val snapshot = loadListingWithTorRetry(url, config)
                        if (snapshot == null) {
                            emit {
                                it.copy(
                                    phase = CrawlPhase.ERROR,
                                    message = "Listing page $nextPage " +
                                        "could not be loaded",
                                )
                            }
                            persist()
                            return progress
                        }
                        val items = ItemMatcher.matchItems(
                            config,
                            filterBySelector(config, snapshot),
                        )
                        if (items.isEmpty()) {
                            emit {
                                it.copy(
                                    phase = CrawlPhase.COMPLETE,
                                    message = "No items on page $nextPage — done",
                                    hasResumeState = false,
                                )
                            }
                            persistResume(null)
                            return progress
                        }
                        pending = items
                        pendingIndex = 0
                        listingTotal = items.size
                        currentPageForItems = nextPage
                        nextPage++
                        nextListingUrl = config.listingUrlForPage(nextPage)
                        persist()
                        processPending(currentPageForItems)
                    }
                }

                ListingMode.NEXT_LINK -> {
                    var listingUrl = nextListingUrl ?: config.startUrl.trim()
                    var pageNumber = nextPage
                    while (listingUrl.isNotEmpty()) {
                        gate()
                        emit {
                            it.copy(
                                page = pageNumber,
                                currentId = null,
                                itemIndex = 0,
                                itemTotal = 0,
                                awaiting = "Loading listing page",
                                message = "Loading listing page $pageNumber",
                            )
                        }
                        val snapshot = loadListingWithTorRetry(listingUrl, config)
                        if (snapshot == null) {
                            emit {
                                it.copy(
                                    phase = CrawlPhase.ERROR,
                                    message = "Listing page could not be loaded",
                                )
                            }
                            persist()
                            return progress
                        }
                        val items = ItemMatcher.matchItems(
                            config,
                            filterBySelector(config, snapshot),
                        )
                        if (items.isEmpty()) {
                            emit {
                                it.copy(
                                    phase = CrawlPhase.COMPLETE,
                                    message = "No items on listing — done",
                                    hasResumeState = false,
                                )
                            }
                            persistResume(null)
                            return progress
                        }
                        val next = nextLinkUrl(config, snapshot)
                        pending = items
                        pendingIndex = 0
                        listingTotal = items.size
                        currentPageForItems = pageNumber
                        pageNumber++
                        nextPage = pageNumber
                        nextListingUrl = next
                        persist()
                        processPending(currentPageForItems)
                        if (next == null || next == listingUrl) break
                        listingUrl = next
                    }
                    emit {
                        it.copy(
                            phase = CrawlPhase.COMPLETE,
                            message = "No next listing — done",
                            hasResumeState = false,
                        )
                    }
                    persistResume(null)
                    return progress
                }

                ListingMode.ID_RANGE -> {
                    while (config.idRangeEnd == 0L ||
                        nextIdValue <= config.idRangeEnd
                    ) {
                        gate()
                        val itemId = nextIdValue.toString()
                        val url = config.itemUrlForId(itemId) ?: break
                        listingTotal = if (config.idRangeEnd > 0) {
                            (config.idRangeEnd - config.idRangeStart + 1)
                                .toInt()
                        } else {
                            0
                        }
                        pendingIndex =
                            (nextIdValue - config.idRangeStart).toInt()
                        maybeRotate()
                        processItem(ItemLink(url, itemId), page = 0)
                        nextIdValue++
                        persist()
                        if (config.delayBetweenItemsSec > 0) {
                            delayMs(config.delayBetweenItemsSec * 1000L)
                        }
                    }
                    emit {
                        it.copy(
                            phase = CrawlPhase.COMPLETE,
                            message = "ID range finished — done",
                            hasResumeState = false,
                        )
                    }
                    persistResume(null)
                    return progress
                }

                ListingMode.URL_LIST -> {
                    val urls = config.urlList()
                    while (urlListIndex < urls.size) {
                        gate()
                        val url = urls[urlListIndex]
                        val directId = ItemMatcher.extractId(config, url)
                        emit {
                            it.copy(
                                page = urlListIndex + 1,
                                itemIndex = urlListIndex + 1,
                                itemTotal = urls.size,
                                message = "Loading ${urlListIndex + 1} " +
                                    "of ${urls.size}",
                            )
                        }
                        if (directId != null &&
                            config.itemPattern.isNotBlank()
                        ) {
                            listingTotal = urls.size
                            pendingIndex = urlListIndex
                            maybeRotate()
                            processItem(
                                ItemLink(url, directId),
                                page = urlListIndex + 1,
                            )
                        } else {
                            val snapshot = loadListingWithTorRetry(url, config)
                            if (snapshot == null) {
                                emit {
                                    it.copy(failed = it.failed + 1)
                                }
                            } else {
                                val items = ItemMatcher.matchItems(
                                    config,
                                    filterBySelector(config, snapshot),
                                )
                                pending = items
                                pendingIndex = 0
                                listingTotal = items.size
                                persist()
                                processPending(urlListIndex + 1)
                            }
                        }
                        urlListIndex++
                        persist()
                    }
                    emit {
                        it.copy(
                            phase = CrawlPhase.COMPLETE,
                            message = "URL list finished — done",
                            hasResumeState = false,
                        )
                    }
                    persistResume(null)
                    return progress
                }
            }
        } catch (e: StopCrawl) {
            emit {
                it.copy(
                    phase = CrawlPhase.STOPPED,
                    message = "Stopped — resume state saved",
                    hasResumeState = true,
                )
            }
            persist()
            return progress
        } catch (e: Exception) {
            emit {
                it.copy(
                    phase = CrawlPhase.ERROR,
                    message = "Crawl error: ${e.javaClass.simpleName}",
                    hasResumeState = true,
                )
            }
            log("scraper error type=${e.javaClass.simpleName}")
            persist()
            return progress
        }
        emit {
            it.copy(
                phase = CrawlPhase.COMPLETE,
                message = "Done",
                hasResumeState = false,
            )
        }
        persistResume(null)
        return progress
    }

    private fun filterBySelector(
        config: SiteConfig,
        snapshot: PageSnapshot,
    ): List<PageLink> {
        val selector = config.itemSelector.trim()
        if (selector.isEmpty()) return snapshot.links
        // Visible-tab snapshots arrive pre-filtered by the real
        // querySelectorAll; background snapshots carry class/id.
        // Applying the subset filter to both is harmless when the
        // selector is in the supported subset.
        return if (SelectorSubset.isSupported(selector)) {
            snapshot.links.filter { SelectorSubset.linkMatches(selector, it) }
        } else {
            snapshot.links
        }
    }

    private fun nextLinkUrl(
        config: SiteConfig,
        snapshot: PageSnapshot,
    ): String? {
        val selector = config.nextLinkSelector.trim()
        if (selector.isNotEmpty() && SelectorSubset.isSupported(selector)) {
            snapshot.links.firstOrNull {
                SelectorSubset.linkMatches(selector, it)
            }?.let { return it.url }
        }
        return AutoDetect.findNextLink(snapshot)?.url
    }
}

/** Dry-run preview data. Downloads nothing. */
data class DryRunResult(
    val listingDescription: String,
    val items: List<ItemLink>,
    val alreadySavedIds: List<String>,
    val sampleItemId: String?,
    val sampleMedia: List<DetectedMedia>,
    val sampleAccessible: Boolean?,
    val notes: List<String>,
)

object DryRunner {

    suspend fun preview(
        config: SiteConfig,
        navigator: CrawlNavigator,
        downloader: CrawlDownloader,
    ): DryRunResult {
        val notes = mutableListOf<String>()
        if (config.crawlMode == CrawlMode.BACKGROUND_FETCH) {
            notes += "Background fetch reads server HTML only; " +
                "JS-rendered pages may look empty."
        }
        val (description, items, page) = when (config.listingMode) {
            ListingMode.PAGE_TEMPLATE -> {
                val url = config.listingUrlForPage(config.startPage)
                    ?: return emptyResult("No listing template", notes)
                val snapshot = navigator.loadListing(url, config)
                    ?: return emptyResult(
                        "Listing page ${config.startPage} could not load",
                        notes,
                    )
                Triple(
                    "Listing page ${config.startPage}",
                    ItemMatcher.matchItems(
                        config,
                        selectorFilter(config, snapshot),
                    ),
                    config.startPage,
                )
            }
            ListingMode.NEXT_LINK -> {
                val snapshot = navigator.loadListing(
                    config.startUrl.trim(),
                    config,
                ) ?: return emptyResult("Start listing could not load", notes)
                Triple(
                    "Start listing",
                    ItemMatcher.matchItems(
                        config,
                        selectorFilter(config, snapshot),
                    ),
                    config.startPage,
                )
            }
            ListingMode.ID_RANGE -> {
                val sample = (0 until 10).mapNotNull { offset ->
                    val value = config.idRangeStart + offset
                    if (config.idRangeEnd != 0L && value > config.idRangeEnd) {
                        null
                    } else {
                        config.itemUrlForId(value.toString())
                            ?.let { ItemLink(it, value.toString()) }
                    }
                }
                Triple("First IDs in range", sample, 0)
            }
            ListingMode.URL_LIST -> {
                val urls = config.urlList().take(20)
                val items = urls.mapNotNull { url ->
                    ItemMatcher.extractId(config, url)
                        ?.let { ItemLink(url, it) }
                }
                Triple(
                    "First ${urls.size} URLs (${items.size} item-shaped)",
                    items,
                    1,
                )
            }
        }

        val alreadySaved = items.filter { item ->
            downloader.existingState(config, item, page) ==
                ExistingState.COMPLETE
        }.map { it.id }

        val sample = items.firstOrNull { it.id !in alreadySaved }
            ?: items.firstOrNull()
        var sampleMedia: List<DetectedMedia> = emptyList()
        var sampleAccessible: Boolean? = null
        if (sample != null) {
            val visit = navigator.openItem(sample, config)
            sampleAccessible = visit.accessible
            sampleMedia = visit.media.filter {
                it.isDownloadable && it.kind in config.allowedKinds
            }
            if (!visit.accessible) {
                notes += "Sample item did not route to the item " +
                    "pattern within the timeout (inaccessible)."
            } else if (sampleMedia.isEmpty()) {
                notes += "Sample item loaded but no allowed media " +
                    "was detected."
            }
        } else {
            notes += "No item links matched. Check the item pattern " +
                "or selector."
        }
        return DryRunResult(
            listingDescription = description,
            items = items,
            alreadySavedIds = alreadySaved,
            sampleItemId = sample?.id,
            sampleMedia = sampleMedia,
            sampleAccessible = sampleAccessible,
            notes = notes,
        )
    }

    private fun selectorFilter(
        config: SiteConfig,
        snapshot: PageSnapshot,
    ): List<PageLink> {
        val selector = config.itemSelector.trim()
        if (selector.isEmpty() || !SelectorSubset.isSupported(selector)) {
            return snapshot.links
        }
        return snapshot.links.filter {
            SelectorSubset.linkMatches(selector, it)
        }
    }

    private fun emptyResult(
        description: String,
        notes: List<String>,
    ): DryRunResult = DryRunResult(
        listingDescription = description,
        items = emptyList(),
        alreadySavedIds = emptyList(),
        sampleItemId = null,
        sampleMedia = emptyList(),
        sampleAccessible = null,
        notes = notes,
    )
}
