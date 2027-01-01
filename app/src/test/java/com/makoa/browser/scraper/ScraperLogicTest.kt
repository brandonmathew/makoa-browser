package com.makoa.browser.scraper

import com.makoa.browser.downloads.HlsQualitySelection
import com.makoa.browser.downloads.HlsVariant
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScraperLogicTest {

    private val example = SiteConfig.example()

    // --- Templates / ID extraction ---

    @Test
    fun listingTemplateExpandsPage() {
        assertEquals(
            "http://example.onion/page/2",
            example.listingUrlForPage(2),
        )
        val query = example.copy(
            listingTemplate = "https://example.com/list?page={page}",
            startPage = 3,
        )
        assertEquals(
            "https://example.com/list?page=3",
            query.firstListingUrl(),
        )
    }

    @Test
    fun itemPatternExtractsId() {
        assertEquals(
            "382985",
            ItemMatcher.extractId(
                example,
                "http://example.onion/video/382985",
            ),
        )
        assertNull(
            ItemMatcher.extractId(
                example,
                "http://example.onion/about",
            ),
        )
        assertNull(
            ItemMatcher.extractId(
                example,
                "http://example.onion/video/382985/extra",
            ),
        )
    }

    @Test
    fun itemRegexExtractsCaptureGroup() {
        val config = example.copy(
            itemPattern = "",
            itemRegex = """/watch\?v=([A-Za-z0-9_-]+)""",
        )
        assertEquals(
            "abc-123",
            ItemMatcher.extractId(
                config,
                "https://example.com/watch?v=abc-123&t=4",
            ),
        )
    }

    @Test
    fun matchItemsDedupesByIdPreservingOrder() {
        val links = listOf(
            PageLink("http://example.onion/video/3"),
            PageLink("http://example.onion/"),
            PageLink("http://example.onion/video/1"),
            PageLink("http://example.onion/video/3"),
            PageLink("javascript:void(0)"),
        )
        assertEquals(
            listOf("3", "1"),
            ItemMatcher.matchItems(example, links).map { it.id },
        )
    }

    @Test
    fun filenameTemplateAdjustsExtension() {
        assertEquals(
            "382985.mp4",
            ScraperFilenames.render(example, "382985", 2, "mp4"),
        )
        assertEquals(
            "382985.jpg",
            ScraperFilenames.render(example, "382985", 2, "jpg"),
        )
        assertEquals(
            "jpg",
            ScraperFilenames.extensionFor(
                MediaKind.IMAGE,
                "image/jpeg",
                "http://example.onion/pic",
            ),
        )
    }

    // --- Validation / regex safety ---

    @Test
    fun validatorRejectsBrokenConfigs() {
        assertTrue(SiteConfigValidator.validate(example).isEmpty())
        val broken = example.copy(
            name = "",
            listingTemplate = "http://example.onion/list",
            filenameTemplate = "video.mp4",
            inaccessibleTimeoutSec = 1,
        )
        val errors = SiteConfigValidator.validate(broken)
        assertTrue(errors.any { it.contains("Name") })
        assertTrue(errors.any { it.contains("{page}") })
        assertTrue(errors.any { it.contains("{id}") })
        assertTrue(errors.any { it.contains("timeout") })
    }

    @Test
    fun safeRegexRejectsPathologicalPatterns() {
        assertTrue(SafeRegex.validate("(a+)+$") != null)
        assertTrue(SafeRegex.validate("(a)\\1") != null)
        assertTrue(SafeRegex.validate("x".repeat(600)) != null)
        assertNull(SafeRegex.validate("""/video/(\d+)"""))
        assertFalse(SafeRegex.matches("(a+)+$", "aaaaaaaaaaaaaaaaaaaaab"))
    }

    // --- Auto-detect ---

    private fun listingSnapshot(): PageSnapshot {
        val links = mutableListOf(
            PageLink("http://example.onion/", "Home"),
            PageLink("http://example.onion/login", "Login"),
            PageLink("http://example.onion/page/1", "1"),
            PageLink("http://example.onion/page/3", "Next", rel = "next"),
        )
        for (id in listOf(382985, 382986, 382987, 382988)) {
            links += PageLink(
                "http://example.onion/video/$id",
                "Video $id",
                className = "item",
            )
        }
        return PageSnapshot(
            url = "http://example.onion/page/2",
            title = "Listing",
            links = links,
        )
    }

    @Test
    fun autoDetectClustersItemsAndPagination() {
        val proposal = AutoDetect.propose(listingSnapshot())
        assertEquals("/video/{id}", proposal.config.itemPattern)
        assertEquals(
            "http://example.onion/page/{page}",
            proposal.config.listingTemplate,
        )
        assertEquals(2, proposal.config.startPage)
        assertEquals(4, proposal.itemClusterSize)
        assertEquals("382985", proposal.sampleItemIds.first())
        assertTrue(
            SiteConfigValidator.validate(proposal.config).isEmpty(),
        )
    }

    @Test
    fun autoDetectQueryPagination() {
        val snapshot = PageSnapshot(
            url = "https://example.com/list?page=4",
            links = listOf(
                PageLink("https://example.com/watch/11"),
                PageLink("https://example.com/watch/12"),
                PageLink("https://example.com/list?page=5", "Next"),
            ),
        )
        val proposal = AutoDetect.propose(snapshot)
        assertEquals(
            "https://example.com/list?page={page}",
            proposal.config.listingTemplate,
        )
        assertEquals(4, proposal.config.startPage)
        assertEquals("/watch/{id}", proposal.config.itemPattern)
    }

    @Test
    fun autoDetectNextLinkFallback() {
        val snapshot = PageSnapshot(
            url = "https://example.com/gallery",
            links = listOf(
                PageLink("https://example.com/photo/7"),
                PageLink("https://example.com/photo/8"),
                PageLink(
                    "https://example.com/gallery?cursor=abc",
                    "Next page",
                ),
            ),
        )
        val proposal = AutoDetect.propose(snapshot)
        assertEquals(ListingMode.NEXT_LINK, proposal.config.listingMode)
        assertEquals("/photo/{id}", proposal.config.itemPattern)
    }

    @Test
    fun shapeGeneralizesVariableSegments() {
        assertEquals(
            "example.onion/video/{id}",
            AutoDetect.shapeOf("http://example.onion/video/382985"),
        )
        assertEquals(
            "example.com/list?page={id}",
            AutoDetect.shapeOf("https://example.com/list?page=2"),
        )
    }

    // --- HTML parsing / selectors ---

    @Test
    fun htmlLinksParseAndResolve() {
        val html = """
            <html><head><title>Listing &amp; more</title></head>
            <body>
              <a href="/video/1" class="item">One</a>
              <a href="https://example.onion/video/2">Two</a>
              <a href="javascript:void(0)">Nope</a>
              <a href="#top">Top</a>
              <video src="/media/a.m3u8"></video>
              <img src="pic.jpg">
            </body></html>
        """.trimIndent()
        val snapshot = HtmlLinks.parse(html, "http://example.onion/page/2")
        assertEquals("Listing & more", snapshot.title)
        assertEquals(
            listOf(
                "http://example.onion/video/1",
                "https://example.onion/video/2",
            ),
            snapshot.links.map { it.url },
        )
        assertTrue(
            snapshot.mediaUrls.contains("http://example.onion/media/a.m3u8"),
        )
        assertTrue(
            snapshot.mediaUrls.contains("http://example.onion/page/pic.jpg"),
        )
    }

    @Test
    fun selectorSubsetMatchesDescendants() {
        val html = """
            <div class="list">
              <a class="item" href="/video/1">One</a>
              <span><a class="item" href="/video/2">Two</a></span>
            </div>
            <a class="item" href="/video/3">Outside</a>
        """.trimIndent()
        val filtered = SelectorSubset.filterAnchors(
            html,
            "http://example.onion/page/1",
            "div.list a.item",
        )
        assertEquals(
            listOf(
                "http://example.onion/video/1",
                "http://example.onion/video/2",
            ),
            filtered.map { it.url },
        )
        assertFalse(SelectorSubset.isSupported("a:hover"))
        assertTrue(SelectorSubset.isSupported("a[href*=/video/]"))
    }

    // --- Media selection / HLS quality ---

    @Test
    fun mediaSelectionHonorsKindsAndPattern() {
        val media = listOf(
            DetectedMedia("http://example.onion/a.jpg", MediaKind.IMAGE),
            DetectedMedia("http://example.onion/a.m3u8", MediaKind.HLS),
            DetectedMedia("blob:http://example.onion/x", MediaKind.VIDEO_FILE),
        )
        assertEquals(
            MediaKind.HLS,
            MediaSelection.choose(example, media)?.kind,
        )
        val imagesOnly = example.copy(
            allowedKinds = setOf(MediaKind.IMAGE),
        )
        assertEquals(
            MediaKind.IMAGE,
            MediaSelection.choose(imagesOnly, media)?.kind,
        )
        val pattern = example.copy(
            mediaRule = MediaRule.URL_PATTERN,
            mediaUrlPattern = """\.jpg$""",
        )
        assertEquals(
            MediaKind.IMAGE,
            MediaSelection.choose(pattern, media)?.kind,
        )
    }

    @Test
    fun hlsQualitySelectionCapsAndLowest() {
        val variants = listOf(
            HlsVariant("http://example.onion/1080.m3u8", 5_000_000, height = 1080),
            HlsVariant("http://example.onion/720.m3u8", 2_000_000, height = 720),
            HlsVariant("http://example.onion/360.m3u8", 800_000, height = 360),
        )
        assertEquals(
            1080,
            HlsQualitySelection.choose(variants, "highest")?.height,
        )
        assertEquals(
            720,
            HlsQualitySelection.choose(variants, "max_720")?.height,
        )
        assertEquals(
            360,
            HlsQualitySelection.choose(variants, "lowest")?.height,
        )
        assertEquals(
            1080,
            HlsQualitySelection.choose(variants, null)?.height,
        )
    }

    // --- JSON import/export ---

    @Test
    fun configJsonRoundTrip() {
        val config = example.copy(
            name = "Round trip \"quoted\"",
            rotateEverySuccesses = 5,
            saveFolderUri = "content://secret-folder",
            saveFolderName = "SecretFolder",
        )
        val exported = ConfigJson.export(config)
        assertFalse(exported.contains("secret-folder"))
        assertFalse(exported.contains("SecretFolder"))
        val imported = ConfigJson.import(exported).getOrThrow()
        assertEquals(config.name, imported.name)
        assertEquals(config.listingTemplate, imported.listingTemplate)
        assertEquals(config.itemPattern, imported.itemPattern)
        assertEquals(5, imported.rotateEverySuccesses)
        assertNull(imported.saveFolderUri)
        assertEquals(0L, imported.id)
    }

    @Test
    fun configJsonRejectsHostileInput() {
        assertTrue(ConfigJson.import("not json").isFailure)
        assertTrue(
            ConfigJson.import(
                """{"name":"x","listingTemplate":"javascript:alert(1)"}""",
            ).isFailure,
        )
        assertTrue(
            ConfigJson.import(
                """{"name":"x","itemRegex":"(a+)+$",""" +
                    """"listingTemplate":"http://example.onion/page/{page}"}""",
            ).isFailure,
        )
        val deep = "[".repeat(200) + "]".repeat(200)
        assertTrue(ConfigJson.import(deep).isFailure)
        val huge = "{\"name\":\"" + "x".repeat(300_000) + "\"}"
        assertTrue(ConfigJson.import(huge).isFailure)
    }

    @Test
    fun configJsonBundleImport() {
        val bundle = """{"configs":[${ConfigJson.export(example)}]}"""
        val configs = ConfigJson.importAll(bundle).getOrThrow()
        assertEquals(1, configs.size)
        assertEquals(example.name, configs[0].name)
    }
}
