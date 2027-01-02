package com.makoa.browser.scraper

import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Crawl state machine against a fixture site: listing pages,
 * accessible + inaccessible items, existing files, rotation after
 * 5 successes, resume. No network, no Android.
 */
class CrawlRunnerTest {

    /** Fixture: page N has items; some IDs are inaccessible. */
    private class FixtureNavigator(
        private val pages: Map<Int, List<Long>>,
        private val inaccessible: Set<Long> = emptySet(),
        private val noMedia: Set<Long> = emptySet(),
    ) : CrawlNavigator {
        val visitedListings = mutableListOf<String>()
        val visitedItems = mutableListOf<String>()

        override suspend fun loadListing(
            url: String,
            config: SiteConfig,
        ): PageSnapshot? {
            visitedListings += url
            val page = url.substringAfterLast('/').toIntOrNull()
                ?: return null
            val ids = pages[page] ?: emptyList()
            return PageSnapshot(
                url = url,
                links = ids.map { id ->
                    PageLink("http://example.onion/video/$id")
                } + PageLink("http://example.onion/", "Home"),
            )
        }

        override suspend fun openItem(
            item: ItemLink,
            config: SiteConfig,
        ): ItemVisit {
            visitedItems += item.id
            val numeric = item.id.toLongOrNull()
            if (numeric in inaccessible) {
                // URL stays on the listing: inaccessible.
                return ItemVisit(
                    accessible = false,
                    finalUrl = "http://example.onion/page/1",
                )
            }
            val media = if (numeric in noMedia) {
                emptyList()
            } else {
                listOf(
                    DetectedMedia(
                        url = "http://example.onion/media/${item.id}.m3u8",
                        kind = MediaKind.HLS,
                    ),
                )
            }
            return ItemVisit(
                accessible = true,
                finalUrl = item.url,
                media = media,
            )
        }
    }

    private class FixtureDownloader(
        private val existing: Set<String> = emptySet(),
        private val failing: Set<String> = emptySet(),
    ) : CrawlDownloader {
        val saved = mutableListOf<String>()

        override fun existingState(
            config: SiteConfig,
            item: ItemLink,
            page: Int,
        ): ExistingState =
            if (item.id in existing) {
                ExistingState.COMPLETE
            } else {
                ExistingState.NONE
            }

        override suspend fun save(
            config: SiteConfig,
            item: ItemLink,
            page: Int,
            media: DetectedMedia,
        ): SaveOutcome {
            if (item.id in failing) {
                return SaveOutcome.Failed("Server returned HTTP 500")
            }
            saved += item.id
            return SaveOutcome.Saved("${item.id}.mp4")
        }
    }

    private fun runner(
        navigator: CrawlNavigator,
        downloader: CrawlDownloader,
        rotations: MutableList<Int>,
        persisted: MutableList<CrawlResumeState?>,
        torReady: () -> Boolean = { true },
    ): CrawlRunner = CrawlRunner(
        navigator = navigator,
        downloader = downloader,
        rotateIdentity = { rotations += 1 },
        isTorReady = torReady,
        persistResume = { persisted += it },
        onProgress = {},
        delayMs = { /* no real delays in tests */ },
    )

    @Test
    fun crawlSavesAccessibleSkipsInaccessibleAndExisting() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(
                1 to listOf(1L, 2L, 3L),
                2 to listOf(4L),
            ),
            inaccessible = setOf(2L),
        )
        val downloader = FixtureDownloader(existing = setOf("3"))
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
        ).run(SiteConfig.example())

        assertEquals(CrawlPhase.COMPLETE, progress.phase)
        assertEquals(listOf("1", "4"), downloader.saved)
        assertEquals(2, progress.saved)
        assertEquals(1, progress.inaccessible)
        assertEquals(1, progress.skippedExisting)
        // Existing item is skipped without opening it.
        assertEquals(listOf("1", "2", "4"), navigator.visitedItems)
        // Resume state cleared on completion.
        assertEquals(null, persisted.last())
    }

    @Test
    fun rotationAfterFiveSuccessesOnly() = runBlocking {
        // 12 items: 2 inaccessible interleaved, 10 successes.
        val ids = (1L..12L).toList()
        val navigator = FixtureNavigator(
            pages = mapOf(1 to ids),
            inaccessible = setOf(3L, 8L),
        )
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val config = SiteConfig.example().copy(rotateEverySuccesses = 5)
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
        ).run(config)

        assertEquals(10, progress.saved)
        assertEquals(2, progress.inaccessible)
        // After 5th success (id 6) and after 10th there is no next
        // item on this listing, but page 2 is checked first: the
        // rotation fires before loading it. Either way exactly the
        // successes drive rotation, never the inaccessible items.
        assertTrue(rotations.size in 1..2)
        assertEquals(rotations.size, progress.rotations)
    }

    @Test
    fun rotationDoesNotFireOnInaccessibleOrSkips() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L, 2L, 3L, 4L, 5L, 6L)),
            inaccessible = setOf(1L, 2L, 3L, 4L, 5L),
        )
        val downloader = FixtureDownloader(existing = setOf("6"))
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
        ).run(SiteConfig.example().copy(rotateEverySuccesses = 5))

        assertEquals(0, progress.saved)
        assertEquals(0, rotations.size)
    }

    @Test
    fun resumeContinuesPendingItemsAndCounts() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(2 to listOf(9L)),
        )
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val resume = CrawlResumeState(
            configId = 7,
            nextPage = 2,
            pendingItems = listOf(
                ItemLink("http://example.onion/video/7", "7"),
                ItemLink("http://example.onion/video/8", "8"),
            ),
            itemTotalInListing = 3,
            saved = 4,
            successesSinceRotation = 4,
        )
        val config = SiteConfig.example().copy(
            id = 7,
            rotateEverySuccesses = 5,
        )
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
        ).run(config, resume)

        // 4 prior + 7,8,9 = 7 saved; rotation fires once the 5th
        // cumulative success lands (item 7), before item 8.
        assertEquals(listOf("7", "8", "9"), downloader.saved)
        assertEquals(7, progress.saved)
        assertEquals(1, rotations.size)
        assertEquals(CrawlPhase.COMPLETE, progress.phase)
    }

    @Test
    fun stopPersistsResumeState() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L, 2L, 3L)),
        )
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        lateinit var crawlRunner: CrawlRunner
        val stoppingDownloader = object : CrawlDownloader by downloader {
            override suspend fun save(
                config: SiteConfig,
                item: ItemLink,
                page: Int,
                media: DetectedMedia,
            ): SaveOutcome {
                val outcome = downloader.save(config, item, page, media)
                crawlRunner.stop()
                return outcome
            }
        }
        crawlRunner = runner(
            navigator,
            stoppingDownloader,
            rotations,
            persisted,
        )
        val progress = crawlRunner.run(SiteConfig.example())
        assertEquals(CrawlPhase.STOPPED, progress.phase)
        assertTrue(progress.hasResumeState)
        val last = persisted.last()
        assertTrue(last != null)
        assertEquals(1, last!!.saved)
    }

    @Test
    fun torOffGateBlocksUntilReady() = runBlocking {
        var checks = 0
        val navigator = FixtureNavigator(pages = mapOf(1 to listOf(1L)))
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
            torReady = { ++checks > 3 },
        ).run(SiteConfig.example())
        assertEquals(CrawlPhase.COMPLETE, progress.phase)
        assertEquals(listOf("1"), downloader.saved)
        assertTrue(checks > 3)
    }

    @Test
    fun idRangeModeEnumeratesItems() = runBlocking {
        val navigator = FixtureNavigator(pages = emptyMap())
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val persisted = mutableListOf<CrawlResumeState?>()
        val config = SiteConfig(
            name = "Range",
            listingMode = ListingMode.ID_RANGE,
            startUrl = "http://example.onion/video/{id}",
            idRangeStart = 10,
            idRangeEnd = 12,
            itemPattern = "/video/{id}",
        )
        val progress = runner(
            navigator,
            downloader,
            rotations,
            persisted,
        ).run(config)
        assertEquals(listOf("10", "11", "12"), downloader.saved)
        assertEquals(CrawlPhase.COMPLETE, progress.phase)
    }

    @Test
    fun dryRunPreviewsWithoutSaving() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L, 2L, 3L)),
        )
        val downloader = FixtureDownloader(existing = setOf("2"))
        val result = DryRunner.preview(
            SiteConfig.example(),
            navigator,
            downloader,
        )
        assertEquals(listOf("1", "2", "3"), result.items.map { it.id })
        assertEquals(listOf("2"), result.alreadySavedIds)
        assertEquals("1", result.sampleItemId)
        assertEquals(true, result.sampleAccessible)
        assertEquals(1, result.sampleMedia.size)
        assertTrue(downloader.saved.isEmpty())
    }

    @Test
    fun accessibleUrlRules() {
        val config = SiteConfig.example()
        val item = ItemLink("http://example.onion/video/42", "42")
        assertTrue(
            VisibleTabNavigator.isAccessibleUrl(
                config,
                item,
                "http://example.onion/video/42",
                "http://example.onion/page/1",
            ),
        )
        assertEquals(
            false,
            VisibleTabNavigator.isAccessibleUrl(
                config,
                item,
                "http://example.onion/page/1",
                "http://example.onion/page/1",
            ),
        )
        assertEquals(
            false,
            VisibleTabNavigator.isAccessibleUrl(
                config,
                item,
                "http://example.onion/video/43",
                "http://example.onion/page/1",
            ),
        )
    }

    @Test
    fun torLossMidItemRetriesSameItemWithoutCountingInaccessible() =
        runBlocking {
            var torReady = true
            var visits = 0
            val navigator = object : CrawlNavigator {
                override suspend fun loadListing(
                    url: String,
                    config: SiteConfig,
                ): PageSnapshot {
                    val page = url.substringAfterLast('/').toIntOrNull()
                    val ids = if (page == 1) listOf(1L) else emptyList()
                    return PageSnapshot(
                        url = url,
                        links = ids.map {
                            PageLink("http://example.onion/video/$it")
                        },
                    )
                }

                override suspend fun openItem(
                    item: ItemLink,
                    config: SiteConfig,
                ): ItemVisit {
                    visits++
                    if (visits == 1) {
                        // Tor dies during the visit: page never routes.
                        torReady = false
                        return ItemVisit(
                            accessible = false,
                            finalUrl = "http://example.onion/page/1",
                        )
                    }
                    return ItemVisit(
                        accessible = true,
                        finalUrl = item.url,
                        media = listOf(
                            DetectedMedia(
                                url = "http://example.onion/media/1.m3u8",
                                kind = MediaKind.HLS,
                            ),
                        ),
                    )
                }
            }
            val downloader = FixtureDownloader()
            val runner = CrawlRunner(
                navigator = navigator,
                downloader = downloader,
                rotateIdentity = {},
                isTorReady = { torReady },
                persistResume = {},
                onProgress = {},
                // Gate delay simulates Tor reconnecting.
                delayMs = { torReady = true },
            )
            val progress = runner.run(SiteConfig.example())
            assertEquals(CrawlPhase.COMPLETE, progress.phase)
            assertEquals(1, progress.saved)
            assertEquals(0, progress.inaccessible)
            assertEquals(2, visits)
        }

    @Test
    fun advancesThroughThreeAccessibleItemsInSequence() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L, 2L, 3L)),
        )
        val downloader = FixtureDownloader()
        val progress = runner(
            navigator, downloader, mutableListOf(), mutableListOf(),
        ).run(SiteConfig.example())
        assertEquals(CrawlPhase.COMPLETE, progress.phase)
        assertEquals(listOf("1", "2", "3"), downloader.saved)
        assertEquals(listOf("1", "2", "3"), navigator.visitedItems)
        assertEquals(3, progress.saved)
        assertEquals(3, progress.successesSinceRotation)
    }

    @Test
    fun noMediaRotatesImmediatelyAndRetriesSameItem() = runBlocking {
        // Quota: first visit no-media, after identity rotation
        // the same valid item yields media and saves. It must
        // not be counted failed/no-media permanently.
        var visits = 0
        val navigator = object : CrawlNavigator {
            override suspend fun loadListing(
                url: String,
                config: SiteConfig,
            ): PageSnapshot? {
                val page = url.substringAfterLast('/').toIntOrNull()
                val ids = if (page == 1) listOf(1L) else emptyList()
                return PageSnapshot(
                    url = url,
                    links = ids.map {
                        PageLink("http://example.onion/video/$it")
                    },
                )
            }

            override suspend fun openItem(
                item: ItemLink,
                config: SiteConfig,
            ): ItemVisit {
                visits++
                return ItemVisit(
                    accessible = true,
                    finalUrl = item.url,
                    media = if (visits == 1) {
                        emptyList()
                    } else {
                        listOf(
                            DetectedMedia(
                                url = "http://example.onion/m/1.m3u8",
                                kind = MediaKind.HLS,
                            ),
                        )
                    },
                )
            }
        }
        val downloader = FixtureDownloader()
        val rotations = mutableListOf<Int>()
        val progress = runner(
            navigator, downloader, rotations, mutableListOf(),
        ).run(SiteConfig.example())
        assertEquals(1, progress.saved)
        assertEquals(0, progress.failed)
        assertEquals(1, rotations.size)
        assertEquals(2, visits)
    }

    @Test
    fun failureRotationBoundedPerItem() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L)),
            noMedia = setOf(1L),
        )
        val rotations = mutableListOf<Int>()
        val progress = runner(
            navigator, FixtureDownloader(), rotations, mutableListOf(),
        ).run(SiteConfig.example())
        // 3 rotations + retries, then skip-with-reason (failed=1).
        assertEquals(MAX_FAILURE_ROTATIONS_PER_ITEM, rotations.size)
        assertEquals(1, progress.failed)
        assertEquals(0, progress.saved)
        assertEquals(
            MAX_FAILURE_ROTATIONS_PER_ITEM + 1,
            navigator.visitedItems.size,
        )
    }

    @Test
    fun loginWallFailureRotatesAndRetries() = runBlocking {
        var saves = 0
        val downloader = object : CrawlDownloader {
            override fun existingState(
                config: SiteConfig,
                item: ItemLink,
                page: Int,
            ) = ExistingState.NONE

            override suspend fun save(
                config: SiteConfig,
                item: ItemLink,
                page: Int,
                media: DetectedMedia,
            ): SaveOutcome {
                saves++
                return if (saves == 1) {
                    SaveOutcome.Failed(
                        "Server returned a web page instead of media",
                    )
                } else {
                    SaveOutcome.Saved("1.mp4")
                }
            }
        }
        val navigator = FixtureNavigator(pages = mapOf(1 to listOf(1L)))
        val rotations = mutableListOf<Int>()
        val progress = runner(
            navigator, downloader, rotations, mutableListOf(),
        ).run(SiteConfig.example())
        assertEquals(1, progress.saved)
        assertEquals(0, progress.failed)
        assertEquals(1, rotations.size)
    }

    @Test
    fun rotateOnFailureOffNeverRotates() = runBlocking {
        val navigator = FixtureNavigator(
            pages = mapOf(1 to listOf(1L)),
            noMedia = setOf(1L),
        )
        val rotations = mutableListOf<Int>()
        val progress = runner(
            navigator, FixtureDownloader(), rotations, mutableListOf(),
        ).run(SiteConfig.example().copy(rotateOnFailure = false))
        assertEquals(0, rotations.size)
        assertEquals(1, progress.failed)
    }
}
