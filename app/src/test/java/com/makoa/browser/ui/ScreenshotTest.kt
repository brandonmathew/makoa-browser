package com.makoa.browser.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.makoa.browser.bookmarks.Bookmark
import com.makoa.browser.crash.CrashScreen
import com.makoa.browser.downloads.DownloadItem
import com.makoa.browser.downloads.DownloadStatus
import com.makoa.browser.downloads.HlsMasterPlaylist
import com.makoa.browser.downloads.HlsRendition
import com.makoa.browser.downloads.HlsVariant
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.settings.AppSettings
import com.makoa.browser.scraper.AutoDetect
import com.makoa.browser.scraper.CrawlPhase
import com.makoa.browser.scraper.CrawlProgress
import com.makoa.browser.scraper.CrawlResumeState
import com.makoa.browser.scraper.DryRunResult
import com.makoa.browser.scraper.ItemLink
import com.makoa.browser.scraper.PageLink
import com.makoa.browser.scraper.PageSnapshot
import com.makoa.browser.scraper.SiteConfig
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tabs.TabState
import com.makoa.browser.tabs.TabsState
import com.makoa.browser.tor.BridgeTransport
import com.makoa.browser.tor.TorState
import com.makoa.browser.userscripts.CachedRequire
import com.makoa.browser.userscripts.InstallReviewBuilder
import com.makoa.browser.userscripts.InstalledScript
import com.makoa.browser.userscripts.ScriptConsoleEntry
import com.makoa.browser.userscripts.ScriptHash
import com.makoa.browser.userscripts.ScriptPermission
import com.makoa.browser.userscripts.ScriptPermissionRecord
import com.makoa.browser.userscripts.ScriptPermissionRequest
import com.makoa.browser.userscripts.ScriptStorageRecord
import com.makoa.browser.userscripts.UserscriptMetadataParser
import com.makoa.browser.ui.theme.MakoaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot QA at Brandon's Galaxy S25 profile: 1080x2340 px,
 * density 480 dpi (xxhdpi, 3x), 360x780 dp, fontScale 1.0 primary
 * plus 1.3 clipping variants, light + dark. Every screen/state.
 * Goldens are recorded on CI and must be visually reviewed before
 * being committed; CI verifies before recording (see ci.yml).
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h780dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun capture(
        name: String,
        dark: Boolean,
        fontScale: Float,
        scrollToText: String? = null,
        content: @Composable () -> Unit,
    ) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 3.0f, fontScale = fontScale),
            ) {
                MakoaTheme(darkTheme = dark) { content() }
            }
        }
        if (scrollToText != null) {
            composeRule.onNodeWithText(scrollToText, substring = true)
                .performScrollTo()
        }
        composeRule.onRoot().captureRoboImage("screenshots/$name.png")
    }

    private fun tabsState(vararg tabs: TabState, active: Long = tabs.first().id) =
        TabsState(
            tabs = tabs.toList(),
            activeTabId = active,
            nextTabId = (tabs.maxOf { it.id } + 1),
        )

    private val mediaTab = TabState(
        id = 1,
        url = "https://duckduckgo.com/",
        title = "DuckDuckGo",
        progress = 100,
        canGoBack = true,
        detectedMedia = listOf(
            DetectedMedia(
                url = "https://cdn.example.com/master.m3u8",
                kind = MediaKind.HLS,
                mimeType = "application/vnd.apple.mpegurl",
            ),
            DetectedMedia(
                url = "https://cdn.example.com/video.mp4",
                kind = MediaKind.VIDEO_FILE,
                mimeType = "video/mp4",
                contentLength = 52_000_000,
            ),
            DetectedMedia(
                url = "https://cdn.example.com/manifest.mpd",
                kind = MediaKind.DASH,
                mimeType = "application/dash+xml",
            ),
            DetectedMedia(
                url = "blob:https://example.com/9f2c",
                kind = MediaKind.VIDEO_FILE,
                source = "mse",
            ),
        ),
    )

    @Composable
    private fun shell(
        torState: TorState,
        browserState: BrowserState,
        addressText: String = "",
        isBookmarked: Boolean = false,
        initialFindVisible: Boolean = false,
        initialMediaVisible: Boolean = false,
        initialNewIdentityVisible: Boolean = false,
        initialMenuOpen: Boolean = false,
        initialFindText: String = "",
        scriptMenuCommands: List<com.makoa.browser.userscripts
            .ScriptMenuCommand> = emptyList(),
    ) {
        MakoaShell(
            torState = torState,
            browserState = browserState,
            addressText = addressText,
            isBookmarked = isBookmarked,
            onAddressChange = {},
            onSubmitAddress = {},
            onBack = {},
            onForward = {},
            onReload = {},
            onStop = {},
            onNewTab = {},
            onOpenTabs = {},
            onToggleBookmark = {},
            onOpenBookmarks = {},
            onOpenSettings = {},
            onDesktopMode = {},
            onShare = {},
            onCopyUrl = {},
            onFind = { _, _ -> },
            onClearFind = {},
            onNewIdentity = {},
            onRetryTor = {},
            geckoSession = null,
            initialFindVisible = initialFindVisible,
            initialMediaVisible = initialMediaVisible,
            initialNewIdentityVisible = initialNewIdentityVisible,
            initialMenuOpen = initialMenuOpen,
            initialFindText = initialFindText,
            scriptMenuCommands = scriptMenuCommands,
        )
    }

    private fun browserState(
        tab: TabState = mediaTab,
        level: SecurityLevel = SecurityLevel.STANDARD,
    ) = BrowserState(
        tabsState = tabsState(tab),
        securityLevel = level,
        extensionReady = true,
        nativePortConnected = true,
        contentScriptProofCount = 1,
        mediaDetectionsTotal = 3,
        proxyPrefsVerified = true,
    )

    // --- Browser shell ---

    @Test
    fun shellTorStartingLight() = capture("shell_tor_starting_light", false, 1.0f) {
        shell(
            TorState.Starting(45, "Loading relay descriptors"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorStartingDark() = capture("shell_tor_starting_dark", true, 1.0f) {
        shell(
            TorState.Starting(45, "Loading relay descriptors"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorOnLight() = capture("shell_tor_on_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(),
            addressText = "duckduckgo.com",
            isBookmarked = true,
        )
    }

    @Test
    fun shellTorOnDark() = capture("shell_tor_on_dark", true, 1.0f) {
        shell(TorState.On(9150), browserState(), addressText = "duckduckgo.com")
    }

    @Test
    fun shellTorErrorLight() = capture("shell_tor_error_light", false, 1.0f) {
        shell(
            TorState.Error("Bootstrap timed out after 120 seconds"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorErrorDark() = capture("shell_tor_error_dark", true, 1.0f) {
        shell(
            TorState.Error("Bridges are on but no bridge lines are saved"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellSaferLevelLight() = capture("shell_safer_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(level = SecurityLevel.SAFER),
            addressText = "duckduckgo.com",
        )
    }

    @Test
    fun shellFindBarLight() = capture("shell_find_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(
                mediaTab.copy(findCurrent = 2, findTotal = 7, findFound = true),
            ),
            addressText = "duckduckgo.com",
            initialFindVisible = true,
        )
    }

    @Test
    fun shellMediaDialogDark() = capture("shell_media_dark", true, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(),
            addressText = "duckduckgo.com",
            initialMediaVisible = true,
        )
    }

    @Test
    fun shellNewIdentityDialogLight() =
        capture("shell_new_identity_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(),
                addressText = "duckduckgo.com",
                initialNewIdentityVisible = true,
            )
        }

    @Test
    fun shellTorOnFontScale13Light() =
        capture("shell_tor_on_font13_light", false, 1.3f) {
            shell(
                TorState.On(9150),
                browserState(),
                addressText = "duckduckgo.com",
            )
        }

    @Test
    fun shellTorStartingFontScale13Dark() =
        capture("shell_tor_starting_font13_dark", true, 1.3f) {
            shell(
                TorState.Starting(45, "Loading relay descriptors"),
                BrowserState(proxyPrefsVerified = true),
            )
        }

    // --- Tab tray ---

    private val threeTabs = tabsState(
        mediaTab,
        TabState(
            id = 2,
            url = "http://exampleexampleexampleexampleexampleexampleexampleexample.onion/page/2",
            title = "Listing page with a very long title that must ellipsize cleanly",
            progress = 100,
        ),
        TabState(id = 3),
        active = 1,
    )

    @Test
    fun tabTrayLight() = capture("tabs_light", false, 1.0f) {
        TabTrayScreen(threeTabs, {}, {}, {}, {})
    }

    @Test
    fun tabTrayDarkFont13() = capture("tabs_dark_font13", true, 1.3f) {
        TabTrayScreen(threeTabs, {}, {}, {}, {})
    }

    // --- Bookmarks ---

    private val sampleBookmarks = listOf(
        Bookmark(1, "DuckDuckGo", "https://duckduckgo.com/", 3),
        Bookmark(
            2,
            "Onion listing",
            "http://exampleexampleexampleexampleexampleexampleexampleexample.onion/page/2",
            2,
        ),
        Bookmark(3, "Tor Project", "https://www.torproject.org/", 1),
    )

    @Test
    fun bookmarksLight() = capture("bookmarks_light", false, 1.0f) {
        BookmarksScreen(
            bookmarks = sampleBookmarks,
            currentTitle = "DuckDuckGo",
            currentUrl = "https://duckduckgo.com/",
            canBookmarkCurrent = false,
            onBack = {},
            onOpen = {},
            onDelete = {},
            onAddCurrent = {},
        )
    }

    @Test
    fun bookmarksEmptyDark() = capture("bookmarks_empty_dark", true, 1.0f) {
        BookmarksScreen(
            bookmarks = emptyList(),
            currentTitle = "",
            currentUrl = "about:blank",
            canBookmarkCurrent = false,
            onBack = {},
            onOpen = {},
            onDelete = {},
            onAddCurrent = {},
        )
    }

    @Test
    fun bookmarksFont13Light() = capture("bookmarks_font13_light", false, 1.3f) {
        BookmarksScreen(
            bookmarks = sampleBookmarks,
            currentTitle = "A page with a long title",
            currentUrl = "https://example.com/",
            canBookmarkCurrent = true,
            onBack = {},
            onOpen = {},
            onDelete = {},
            onAddCurrent = {},
        )
    }

    // --- Settings ---

    @Composable
    private fun settings(
        appSettings: AppSettings = AppSettings(),
        level: SecurityLevel = SecurityLevel.STANDARD,
    ) {
        SettingsScreen(
            settings = appSettings,
            torState = TorState.On(9150),
            browserState = browserState(level = level),
            onBack = {},
            onSecurityLevel = {},
            onSaveBridges = { _, _, _ -> },
            onRestartTor = {},
            onNewIdentity = {},
            onUserscriptProof = {},
        )
    }

    @Test
    fun settingsLight() = capture("settings_light", false, 1.0f) {
        settings()
    }

    @Test
    fun settingsDark() = capture(
        "settings_dark", true, 1.0f, scrollToText = "Bridge lines",
    ) {
        settings(
            AppSettings(
                securityLevel = SecurityLevel.SAFER,
                bridgesEnabled = true,
                bridgeTransport = BridgeTransport.OBFS4,
                bridgeLinesText =
                    "obfs4 192.0.2.1:443 AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA cert=abc iat-mode=0",
            ),
            level = SecurityLevel.SAFER,
        )
    }

    @Test
    fun settingsFont13Light() = capture("settings_font13_light", false, 1.3f) {
        settings()
    }

    @Test
    fun settingsBridgeErrorDark() =
        capture(
            "settings_bridge_error_dark", true, 1.0f,
            scrollToText = "Line 1",
        ) {
            settings(
                AppSettings(
                    bridgesEnabled = true,
                    bridgeTransport = BridgeTransport.AUTO,
                    bridgeLinesText = "obfs4 not-an-address",
                ),
            )
        }

    @Test
    fun settingsDiagnosticsLight() = capture(
        "settings_diagnostics_light", false, 1.0f,
        scrollToText = "Run script injection proof",
    ) {
        settings()
    }

    // --- Crash screen (Phase 0 goldens kept) ---

    @Test
    fun crashScreenLight() = capture("crash_light", false, 1.0f) {
        CrashScreen(
            report = "Makoa Browser crash report\n" +
                "Thread: main\n" +
                "java.lang.IllegalStateException: example\n" +
                "\tat com.makoa.browser.MainActivity.onCreate(MainActivity.kt:42)",
            onCopy = {},
            onShare = {},
            onRestart = {},
        )
    }

    @Test
    fun crashScreenDarkFontScale13() =
        capture("crash_dark_font13", true, 1.3f) {
            CrashScreen(
                report = "Makoa Browser crash report\n" +
                    "Thread: main\n" +
                    "java.lang.IllegalStateException: example",
                onCopy = {},
                onShare = {},
                onRestart = {},
            )
        }

    // --- Downloads (Phase 2) ---

    private val sampleDownloads = listOf(
        DownloadItem(
            id = 1,
            url = "http://example.onion/master.m3u8",
            kind = MediaKind.HLS,
            fileName = "382985.mp4",
            status = DownloadStatus.DOWNLOADING,
            bytesDownloaded = 24_000_000,
            segmentsDone = 37,
            segmentsTotal = 120,
            speedBytesPerSec = 850_000,
            pageTitle = "Video page",
        ),
        DownloadItem(
            id = 2,
            url = "https://cdn.example.com/movie.mp4",
            kind = MediaKind.VIDEO_FILE,
            fileName = "movie.mp4",
            status = DownloadStatus.PAUSED,
            bytesDownloaded = 10_000_000,
            totalBytes = 52_000_000,
        ),
        DownloadItem(
            id = 3,
            url = "https://cdn.example.com/song.mp3",
            kind = MediaKind.AUDIO_FILE,
            fileName = "song.mp3",
            status = DownloadStatus.QUEUED,
        ),
    )

    private val finishedDownloads = listOf(
        DownloadItem(
            id = 4,
            url = "http://example.onion/master.m3u8",
            kind = MediaKind.HLS,
            fileName = "382985.ts",
            status = DownloadStatus.COMPLETED,
            bytesDownloaded = 84_000_000,
            totalBytes = 84_000_000,
            savedUri = "content://example/382985",
            note = "Saved as .ts — MP4 remux unavailable for this stream",
        ),
        DownloadItem(
            id = 5,
            url = "https://cdn.example.com/broken.mp4",
            kind = MediaKind.VIDEO_FILE,
            fileName = "a-very-long-download-file-name-that-must-ellipsize.mp4",
            status = DownloadStatus.FAILED,
            error = "Server returned HTTP 404",
        ),
        DownloadItem(
            id = 6,
            url = "https://cdn.example.com/canceled.mp4",
            kind = MediaKind.VIDEO_FILE,
            fileName = "canceled.mp4",
            status = DownloadStatus.CANCELED,
        ),
    )

    @Composable
    private fun downloads(
        items: List<DownloadItem>,
        torState: TorState = TorState.On(9150),
    ) {
        DownloadsScreen(
            downloads = items,
            torState = torState,
            saveFolderLabel = "Downloads",
            onBack = {},
            onPause = {},
            onResume = {},
            onRetry = {},
            onCancel = {},
            onDelete = {},
            onOpen = {},
            onClearFinished = {},
            onChooseFolder = {},
        )
    }

    @Test
    fun downloadsEmptyLight() = capture("downloads_empty_light", false, 1.0f) {
        downloads(emptyList())
    }

    @Test
    fun downloadsActiveDark() = capture("downloads_active_dark", true, 1.0f) {
        downloads(sampleDownloads)
    }

    @Test
    fun downloadsFinishedLight() =
        capture("downloads_finished_light", false, 1.0f) {
            downloads(finishedDownloads)
        }

    @Test
    fun downloadsFont13Dark() = capture("downloads_font13_dark", true, 1.3f) {
        downloads(sampleDownloads)
    }

    @Test
    fun downloadsTorOffLight() = capture("downloads_tor_off_light", false, 1.0f) {
        downloads(
            sampleDownloads.map {
                if (it.status == DownloadStatus.DOWNLOADING) {
                    it.copy(
                        status = DownloadStatus.PAUSED,
                        speedBytesPerSec = 0,
                        error = "Tor disconnected — download paused",
                    )
                } else {
                    it
                }
            },
            torState = TorState.Starting(45, "Loading relay descriptors"),
        )
    }

    // --- Variant picker (Phase 2) ---

    private val sampleMaster = HlsMasterPlaylist(
        variants = listOf(
            HlsVariant(
                uri = "https://cdn.example.com/1080.m3u8",
                bandwidth = 5_000_000,
                width = 1920,
                height = 1080,
                codecs = "avc1.640028,mp4a.40.2",
                audioGroupId = "audio",
            ),
            HlsVariant(
                uri = "https://cdn.example.com/720.m3u8",
                bandwidth = 2_000_000,
                width = 1280,
                height = 720,
                codecs = "avc1.4d401f,mp4a.40.2",
                audioGroupId = "audio",
            ),
            HlsVariant(
                uri = "https://cdn.example.com/360.m3u8",
                bandwidth = 800_000,
                width = 640,
                height = 360,
            ),
        ),
        renditions = listOf(
            HlsRendition(
                type = "AUDIO",
                groupId = "audio",
                name = "English",
                uri = "https://cdn.example.com/audio.m3u8",
                isDefault = true,
            ),
        ),
        hasDrm = false,
    )

    @Test
    fun variantPickerLight() = capture("variant_picker_light", false, 1.0f) {
        VariantPickerDialog(
            state = VariantPickerState.Ready(mediaTab.detectedMedia[0], sampleMaster),
            onDismiss = {},
            onSelect = { _, _ -> },
            onRetry = {},
        )
    }

    @Test
    fun variantPickerDarkFont13() =
        capture("variant_picker_dark_font13", true, 1.3f) {
            VariantPickerDialog(
                state = VariantPickerState.Ready(
                    mediaTab.detectedMedia[0],
                    sampleMaster,
                ),
                onDismiss = {},
                onSelect = { _, _ -> },
                onRetry = {},
            )
        }

    @Test
    fun variantPickerLoadingDark() =
        capture("variant_picker_loading_dark", true, 1.0f) {
            VariantPickerDialog(
                state = VariantPickerState.Loading,
                onDismiss = {},
                onSelect = { _, _ -> },
                onRetry = {},
            )
        }

    @Test
    fun variantPickerFailedLight() =
        capture("variant_picker_failed_light", false, 1.0f) {
            VariantPickerDialog(
                state = VariantPickerState.Failed(
                    mediaTab.detectedMedia[0],
                    "Tor could not connect (SOCKS error 4)",
                ),
                onDismiss = {},
                onSelect = { _, _ -> },
                onRetry = {},
            )
        }

    @Test
    fun mediaDialogLightFont13() =
        capture("shell_media_light_font13", false, 1.3f) {
            shell(
                TorState.On(9150),
                browserState(),
                addressText = "duckduckgo.com",
                initialMediaVisible = true,
            )
        }

    @Test
    fun settingsDownloadsLight() = capture(
        "settings_downloads_light", false, 1.0f,
        scrollToText = "Media downloads go through",
    ) {
        settings(
            AppSettings(downloadFolderName = "Downloads"),
        )
    }

    // --- Scraper (Phase 3) ---

    private val sampleConfig = SiteConfig.example().copy(
        id = 1,
        name = "Example onion listing",
        saveFolderName = "Downloads",
    )
    private val sampleConfig2 = sampleConfig.copy(
        id = 2,
        name = "Photo archive with a long name that must ellipsize",
        listingTemplate = "https://example.com/gallery?page={page}",
        itemPattern = "/photo/{id}",
    )

    @Composable
    private fun scraperHome(
        configs: List<SiteConfig>,
        progress: CrawlProgress = CrawlProgress(),
        torState: TorState = TorState.On(9150),
        deleteTarget: SiteConfig? = null,
    ) {
        ScraperHomeScreen(
            configs = configs,
            resumeStates = mapOf(
                1L to CrawlResumeState(
                    configId = 1,
                    nextPage = 3,
                    saved = 12,
                    inaccessible = 4,
                ),
            ),
            progress = progress,
            torState = torState,
            autoDetectLoading = false,
            onBack = {},
            onNew = {},
            onAutoDetect = {},
            onImport = {},
            onEdit = {},
            onDuplicate = {},
            onDelete = {},
            onExport = {},
            onDryRun = {},
            onRun = { _, _ -> },
            onDiscardResume = {},
            onOpenProgress = {},
            initialDeleteTarget = deleteTarget,
        )
    }

    @Test
    fun scraperHomeLight() = capture("scraper_home_light", false, 1.0f) {
        scraperHome(listOf(sampleConfig, sampleConfig2))
    }

    @Test
    fun scraperHomeEmptyDark() =
        capture("scraper_home_empty_dark", true, 1.0f) {
            scraperHome(emptyList())
        }

    @Test
    fun scraperHomeFont13Dark() =
        capture("scraper_home_dark_font13", true, 1.3f) {
            scraperHome(listOf(sampleConfig))
        }

    @Test
    fun scraperHomeTorOffLight() =
        capture("scraper_home_tor_off_light", false, 1.0f) {
            scraperHome(
                listOf(sampleConfig),
                torState = TorState.Starting(45, "Loading relay descriptors"),
            )
        }

    @Test
    fun scraperEditorLight() = capture("scraper_editor_light", false, 1.0f) {
        SiteConfigEditorScreen(
            initial = sampleConfig,
            isNew = false,
            onBack = {},
            onSave = {},
            onChooseFolder = { _, _ -> },
        )
    }

    @Test
    fun scraperEditorDarkFont13() =
        capture("scraper_editor_dark_font13", true, 1.3f) {
            SiteConfigEditorScreen(
                initial = SiteConfig(),
                isNew = true,
                onBack = {},
                onSave = {},
                onChooseFolder = { _, _ -> },
            )
        }

    @Test
    fun scraperEditorSavingSectionLight() = capture(
        "scraper_editor_saving_light", false, 1.0f,
        scrollToText = "Filename template",
    ) {
        SiteConfigEditorScreen(
            initial = sampleConfig,
            isNew = false,
            onBack = {},
            onSave = {},
            onChooseFolder = { _, _ -> },
        )
    }

    @Test
    fun autoDetectReviewLight() =
        capture("scraper_autodetect_light", false, 1.0f) {
            val snapshot = PageSnapshot(
                url = "http://example.onion/page/2",
                title = "Listing",
                links = listOf(
                    PageLink("http://example.onion/", "Home"),
                    PageLink("http://example.onion/video/382985"),
                    PageLink("http://example.onion/video/382986"),
                    PageLink("http://example.onion/video/382987"),
                    PageLink(
                        "http://example.onion/page/3",
                        "Next",
                        rel = "next",
                    ),
                ),
            )
            AutoDetectReviewScreen(
                proposal = AutoDetect.propose(snapshot),
                onBack = {},
                onEditProposal = {},
                onDiscard = {},
            )
        }

    @Test
    fun dryRunLight() = capture("scraper_dryrun_light", false, 1.0f) {
        DryRunScreen(
            config = sampleConfig,
            result = DryRunResult(
                listingDescription = "Listing page 1",
                items = listOf(
                    ItemLink("http://example.onion/video/382985", "382985"),
                    ItemLink("http://example.onion/video/382986", "382986"),
                    ItemLink("http://example.onion/video/382987", "382987"),
                ),
                alreadySavedIds = listOf("382986"),
                sampleItemId = "382985",
                sampleMedia = listOf(mediaTab.detectedMedia[0]),
                sampleAccessible = true,
                notes = emptyList(),
            ),
            onBack = {},
            onRunCrawl = {},
        )
    }

    @Test
    fun dryRunEmptyDarkFont13() =
        capture("scraper_dryrun_empty_dark_font13", true, 1.3f) {
            DryRunScreen(
                config = sampleConfig,
                result = DryRunResult(
                    listingDescription = "Listing page 1",
                    items = emptyList(),
                    alreadySavedIds = emptyList(),
                    sampleItemId = null,
                    sampleMedia = emptyList(),
                    sampleAccessible = null,
                    notes = listOf(
                        "No item links matched. Check the item " +
                            "pattern or selector.",
                    ),
                ),
                onBack = {},
                onRunCrawl = {},
            )
        }

    private fun crawlProgress(phase: CrawlPhase) = CrawlProgress(
        configId = 1,
        configName = "Example onion listing",
        phase = phase,
        page = 3,
        itemIndex = 7,
        itemTotal = 24,
        currentId = "382985",
        saved = 12,
        skippedExisting = 3,
        inaccessible = 4,
        failed = 1,
        rotations = 2,
        successesSinceRotation = 2,
        message = when (phase) {
            CrawlPhase.RUNNING -> "Saving 382985"
            CrawlPhase.PAUSED -> "Paused"
            CrawlPhase.TOR_OFF -> "Tor is not connected — crawl paused"
            CrawlPhase.STOPPED -> "Stopped — resume state saved"
            CrawlPhase.COMPLETE -> "No items on page 9 — done"
            CrawlPhase.ERROR -> "Listing page could not be loaded"
            CrawlPhase.IDLE -> ""
        },
        hasResumeState = phase == CrawlPhase.STOPPED,
    )

    @Composable
    private fun crawlScreen(
        phase: CrawlPhase,
        torState: TorState = TorState.On(9150),
    ) {
        CrawlProgressScreen(
            progress = crawlProgress(phase),
            torState = torState,
            onBack = {},
            onPause = {},
            onResume = {},
            onStop = {},
            onOpenBrowser = {},
            onOpenDownloads = {},
        )
    }

    @Test
    fun crawlRunningLight() = capture("scraper_crawl_running_light", false, 1.0f) {
        crawlScreen(CrawlPhase.RUNNING)
    }

    @Test
    fun crawlPausedDark() = capture("scraper_crawl_paused_dark", true, 1.0f) {
        crawlScreen(CrawlPhase.PAUSED)
    }

    @Test
    fun crawlTorOffLight() = capture("scraper_crawl_tor_off_light", false, 1.0f) {
        crawlScreen(
            CrawlPhase.TOR_OFF,
            torState = TorState.Starting(45, "Loading relay descriptors"),
        )
    }

    @Test
    fun crawlCompleteDarkFont13() =
        capture("scraper_crawl_complete_dark_font13", true, 1.3f) {
            crawlScreen(CrawlPhase.COMPLETE)
        }

    @Test
    fun crawlErrorLight() = capture("scraper_crawl_error_light", false, 1.0f) {
        crawlScreen(CrawlPhase.ERROR)
    }

    @Test
    fun shellScraperOverrideLight() =
        capture("shell_scraper_override_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(level = SecurityLevel.SAFER).copy(
                    scraperStandardOverride = true,
                ),
                addressText = "example.onion/page/2",
            )
        }

    // --- Userscripts (Phase 4) ---

    private val sampleScriptSource = """
        // ==UserScript==
        // @name         Example Enhancer
        // @namespace    example.local
        // @version      1.2.3
        // @description  Adds a download button and remembers progress
        // @match        https://*.example.com/video/*
        // @run-at       document-end
        // @grant        GM_setValue
        // @grant        GM_getValue
        // @grant        GM_xmlhttpRequest
        // @grant        GM_download
        // @grant        GM_registerMenuCommand
        // @connect      api.example.com
        // @updateURL    https://example.com/enhancer.meta.js
        // ==/UserScript==

        (function () {
          'use strict';
          const saved = GM_getValue('progress', {});
          const longSelector = 'div.player > div.controls > button.download-action[data-role="primary-download"]';
          document.querySelectorAll(longSelector).forEach((button) => {
            button.addEventListener('click', () => {
              GM_setValue('progress', { last: location.href, at: Date.now() });
              GM_log('saved progress for ' + location.href);
            });
          });
          GM_registerMenuCommand('Show saved progress', () => {
            alert(JSON.stringify(saved));
          });
        })();
    """.trimIndent()

    private fun sampleScript(
        id: Long = 1,
        enabled: Boolean = true,
    ): InstalledScript {
        val meta = UserscriptMetadataParser
            .parse(sampleScriptSource).metadata!!
        return InstalledScript(
            id = id,
            metadata = meta,
            source = sampleScriptSource,
            sourceSha256 = ScriptHash.sha256Hex(sampleScriptSource),
            enabled = enabled,
            origin = "https://example.com/enhancer.user.js",
        )
    }

    @Composable
    private fun scriptManager(
        scripts: List<InstalledScript>,
        torReady: Boolean = true,
        urlDialog: Boolean = false,
        deleteTarget: InstalledScript? = null,
    ) {
        ScriptManagerScreen(
            scripts = scripts,
            torReady = torReady,
            onBack = {},
            onNew = {},
            onImport = {},
            onInstallUrl = {},
            onEdit = {},
            onDetail = {},
            onToggle = { _, _ -> },
            onDelete = {},
            onCheckUpdate = {},
            initialUrlDialogVisible = urlDialog,
            initialDeleteTarget = deleteTarget,
        )
    }

    @Test
    fun scriptsManagerLight() = capture("scripts_manager_light", false, 1.0f) {
        scriptManager(
            listOf(sampleScript(), sampleScript(id = 2, enabled = false)),
        )
    }

    @Test
    fun scriptsManagerEmptyDark() =
        capture("scripts_manager_empty_dark", true, 1.0f) {
            scriptManager(emptyList())
        }

    @Test
    fun scriptsManagerDarkFont13() =
        capture("scripts_manager_dark_font13", true, 1.3f) {
            scriptManager(listOf(sampleScript()))
        }

    // Dialog window + focused text field never idles under
    // Roborazzi (cursor blink), so the dialog body is captured
    // directly; the AlertDialog shell matches the permission
    // dialog golden.
    @Test
    fun scriptInstallUrlDialogDark() =
        capture("script_install_url_dialog_dark", true, 1.0f) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background,
            ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
            ) {
                Text(
                    text = "Install from URL",
                    style = MaterialTheme.typography.titleLarge,
                )
                Spacer(Modifier.height(16.dp))
                InstallUrlDialogBody(
                    url = "https://example.com/enhancer.user.js",
                    onUrlChange = {},
                )
            }
            }
        }

    @Test
    fun scriptsManagerTorOffLight() =
        capture("scripts_manager_tor_off_light", false, 1.0f) {
            scriptManager(listOf(sampleScript()), torReady = false)
        }

    @Test
    fun scriptEditorLight() = capture("script_editor_light", false, 1.0f) {
        ScriptEditorScreen(
            initialSource = sampleScriptSource,
            isNew = false,
            onBack = {},
            onSave = {},
        )
    }

    @Test
    fun scriptEditorDarkFont13Find() =
        capture("script_editor_dark_font13", true, 1.3f) {
            ScriptEditorScreen(
                initialSource = sampleScriptSource,
                isNew = false,
                onBack = {},
                onSave = {},
                initialFindVisible = true,
            )
        }

    @Test
    fun scriptEditorErrorsLight() =
        capture("script_editor_errors_light", false, 1.0f) {
            ScriptEditorScreen(
                initialSource = "// ==UserScript==\n" +
                    "// @version 1.0\n" +
                    "// @match notaurl\n" +
                    "// @run-at whenever\n" +
                    "// ==/UserScript==\n\nconsole.log('hi');",
                isNew = true,
                onBack = {},
                onSave = {},
            )
        }

    @Composable
    private fun scriptDetail() {
        ScriptDetailScreen(
            script = sampleScript(),
            storage = listOf(
                ScriptStorageRecord(
                    1, "progress",
                    "{\"last\":\"https://example.com/video/1\"}", 0,
                ),
                ScriptStorageRecord(1, "quality", "\"720p\"", 0),
            ),
            permissionRecords = listOf(
                ScriptPermissionRecord(
                    1, ScriptPermission.SAVE_TO_FOLDER.id, 0,
                ),
                ScriptPermissionRecord(
                    1, "connect:api.example.com", 0,
                ),
            ),
            console = listOf(
                ScriptConsoleEntry(
                    2, 1, "error", "GM_download: Permission denied", 0,
                ),
                ScriptConsoleEntry(
                    1, 1, "log", "saved progress", 0,
                ),
            ),
            notificationsGranted = false,
            onBack = {},
            onEdit = {},
            onToggle = {},
            onCheckUpdate = {},
            onClearStorage = {},
            onDeleteStorageKey = {},
            onRevokePermission = {},
            onClearConsole = {},
            onRequestNotifications = {},
        )
    }

    @Test
    fun scriptDetailLight() = capture("script_detail_light", false, 1.0f) {
        scriptDetail()
    }

    @Test
    fun scriptDetailDarkFont13() =
        capture("script_detail_dark_font13", true, 1.3f) {
            scriptDetail()
        }

    private fun sampleReview() = InstallReviewBuilder.build(
        source = sampleScriptSource,
        metadata = UserscriptMetadataParser
            .parse(sampleScriptSource).metadata!!,
        requires = listOf(
            CachedRequire(
                url = "https://cdn.example.com/lib.js",
                sha256 = ScriptHash.sha256Hex("window.lib = {};"),
                sizeBytes = 16,
                body = "window.lib = {};",
            ),
        ),
        origin = "https://example.com/enhancer.user.js",
        existingId = 1,
        existingVersion = "1.2.2",
        existingGrants = listOf("GM_log"),
        existingHash = "0".repeat(64),
    )

    @Test
    fun scriptInstallReviewLight() =
        capture("script_install_review_light", false, 1.0f) {
            ScriptInstallReviewScreen(
                review = sampleReview(),
                onBack = {},
                onConfirm = {},
            )
        }

    @Test
    fun scriptInstallReviewDarkFont13() =
        capture("script_install_review_dark_font13", true, 1.3f) {
            ScriptInstallReviewScreen(
                review = sampleReview(),
                onBack = {},
                onConfirm = {},
            )
        }

    @Test
    fun scriptInstallLoadingLight() =
        capture("script_install_loading_light", false, 1.0f) {
            ScriptInstallLoadingScreen(
                message = "Fetching script over Tor…",
                onBack = {},
            )
        }

    @Test
    fun scriptInstallFailedDark() =
        capture("script_install_failed_dark", true, 1.0f) {
            ScriptInstallFailedScreen(
                message = "A @require URL returned a web page, " +
                    "not JavaScript",
                onBack = {},
            )
        }

    @Test
    fun scriptPermissionDialogLight() =
        capture("script_permission_dialog_light", false, 1.0f) {
            ScriptManagerScreen(
                scripts = listOf(sampleScript()),
                torReady = true,
                onBack = {},
                onNew = {},
                onImport = {},
                onInstallUrl = {},
                onEdit = {},
                onDetail = {},
                onToggle = { _, _ -> },
                onDelete = {},
                onCheckUpdate = {},
            )
            ScriptPermissionDialog(
                request = ScriptPermissionRequest(
                    id = "perm-1",
                    scriptId = 1,
                    scriptName = "Example Enhancer",
                    permissionId = ScriptPermission.NEW_IDENTITY.id,
                    label = ScriptPermission.NEW_IDENTITY.label,
                    detail = ScriptPermission.NEW_IDENTITY.detail,
                ),
                onChoice = {},
            )
        }

    @Test
    fun shellScriptOverrideLight() =
        capture("shell_script_override_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(level = SecurityLevel.SAFEST).copy(
                    userscriptStandardOverride = true,
                ),
                addressText = "example.com/video/382985",
            )
        }

    // --- Phase 5 matrix sweep additions ---

    @Test
    fun shellMenuLight() = capture("shell_menu_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(),
            addressText = "duckduckgo.com",
            initialMenuOpen = true,
            scriptMenuCommands = listOf(
                com.makoa.browser.userscripts.ScriptMenuCommand(
                    scriptId = 1,
                    scriptName = "Example Enhancer",
                    commandId = "cmd-1",
                    label = "Show saved progress",
                    tabId = 1,
                    pageUrl = "https://example.com/video/382985",
                ),
            ),
        )
    }

    @Test
    fun shellMenuDarkFont13() =
        capture("shell_menu_dark_font13", true, 1.3f) {
            shell(
                TorState.On(9150),
                browserState(),
                addressText = "duckduckgo.com",
                initialMenuOpen = true,
            )
        }

    @Test
    fun shellLoadingLight() = capture("shell_loading_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(
                tab = mediaTab.copy(progress = 45, detectedMedia = emptyList()),
            ),
            addressText = "example.com/video/382985",
        )
    }

    @Test
    fun shellPageErrorLight() =
        capture("shell_page_error_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(
                    tab = mediaTab.copy(
                        progress = 100,
                        detectedMedia = emptyList(),
                        lastError = "Page failed to load (code 2152398868)",
                    ),
                ),
                addressText = "example.com/video/382985",
            )
        }

    @Test
    fun shellFindNoMatchesDark() =
        capture("shell_find_no_matches_dark", true, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(
                    tab = mediaTab.copy(
                        findFound = false,
                        findCurrent = 0,
                        findTotal = 0,
                    ),
                ),
                addressText = "duckduckgo.com",
                initialFindVisible = true,
                initialFindText = "zebra",
            )
        }

    @Test
    fun shellMediaEmptyLight() =
        capture("shell_media_empty_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(
                    tab = mediaTab.copy(detectedMedia = emptyList()),
                ),
                addressText = "duckduckgo.com",
                initialMediaVisible = true,
            )
        }

    @Test
    fun settingsSafestDark() = capture("settings_safest_dark", true, 1.0f) {
        settings(
            AppSettings(securityLevel = SecurityLevel.SAFEST),
            level = SecurityLevel.SAFEST,
        )
    }

    @Test
    fun settingsDiagnosticsDarkFont13() = capture(
        "settings_diagnostics_dark_font13", true, 1.3f,
        scrollToText = "Copy log",
    ) {
        settings()
    }

    @Test
    fun settingsAboutLight() = capture(
        "settings_about_light", false, 1.0f,
        scrollToText = "cannot blend",
    ) {
        settings()
    }

    @Test
    fun crawlStoppedLight() =
        capture("scraper_crawl_stopped_light", false, 1.0f) {
            crawlScreen(CrawlPhase.STOPPED)
        }

    @Test
    fun dryRunLoadingDark() =
        capture("scraper_dryrun_loading_dark", true, 1.0f) {
            DryRunLoadingScreen(onBack = {})
        }

    @Test
    fun scraperErrorDark() =
        capture("scraper_error_dark", true, 1.0f) {
            ScraperErrorScreen(
                title = "Dry run",
                message = "Listing page could not be loaded over Tor. " +
                    "Check the listing template and try again.",
                onBack = {},
            )
        }

    @Test
    fun scraperDeleteDialogLight() =
        capture("scraper_delete_dialog_light", false, 1.0f) {
            scraperHome(
                listOf(sampleConfig),
                deleteTarget = sampleConfig,
            )
        }

    @Test
    fun scriptDeleteDialogDark() =
        capture("script_delete_dialog_dark", true, 1.0f) {
            scriptManager(
                listOf(sampleScript()),
                deleteTarget = sampleScript(),
            )
        }

    @Test
    fun scriptEditorDiscardDialogLight() =
        capture("script_editor_discard_light", false, 1.0f) {
            ScriptEditorScreen(
                initialSource = sampleScriptSource,
                isNew = false,
                onBack = {},
                onSave = {},
                initialDiscardVisible = true,
            )
        }

    @Test
    fun bookmarksEmptyLightFont13() =
        capture("bookmarks_empty_light_font13", false, 1.3f) {
            BookmarksScreen(
                bookmarks = emptyList(),
                currentTitle = "",
                currentUrl = "about:blank",
                canBookmarkCurrent = false,
                onBack = {},
                onOpen = {},
                onDelete = {},
                onAddCurrent = {},
            )
        }

    // --- Phase 5 audit additions (batch 2) ---

    @Test
    fun shellTorOffLight() = capture("shell_tor_off_light", false, 1.0f) {
        shell(TorState.Off, BrowserState(proxyPrefsVerified = true))
    }

    @Test
    fun shellTorStoppingDark() =
        capture("shell_tor_stopping_dark", true, 1.0f) {
            shell(TorState.Stopping, BrowserState(proxyPrefsVerified = true))
        }

    @Test
    fun shellSafestLight() = capture("shell_safest_light", false, 1.0f) {
        shell(
            TorState.On(9150),
            browserState(level = SecurityLevel.SAFEST),
            addressText = "example.com/video/382985",
        )
    }

    @Test
    fun shellBothOverridesDarkFont13() =
        capture("shell_both_overrides_dark_font13", true, 1.3f) {
            shell(
                TorState.On(9150),
                browserState(level = SecurityLevel.SAFEST).copy(
                    scraperStandardOverride = true,
                    userscriptStandardOverride = true,
                ),
                addressText = "example.onion/video/382985",
            )
        }

    @Test
    fun messageDialogLight() = capture("message_dialog_light", false, 1.0f) {
        shell(TorState.On(9150), browserState(), addressText = "duckduckgo.com")
        MessageDialog(
            title = "Auto-detect",
            message = "No item links were found on this page. " +
                "Open a listing page and try again, or create " +
                "a config manually.",
            onDismiss = {},
        )
    }

    @Test
    fun scriptDetailConsoleDark() = capture(
        "script_detail_console_dark", true, 1.0f,
        scrollToText = "Console",
    ) {
        scriptDetail()
    }

    @Test
    fun scriptInstallReviewBottomLight() = capture(
        "script_install_review_bottom_light", false, 1.0f,
        scrollToText = "Source preview",
    ) {
        ScriptInstallReviewScreen(
            review = sampleReview(),
            onBack = {},
            onConfirm = {},
        )
    }

    @Test
    fun variantPickerDrmLight() =
        capture("variant_picker_drm_light", false, 1.0f) {
            shell(
                TorState.On(9150),
                browserState(),
                addressText = "example.com/video/382985",
            )
            VariantPickerDialog(
                state = VariantPickerState.Ready(
                    media = mediaTab.detectedMedia.first(),
                    master = sampleMaster.copy(hasDrm = true),
                ),
                onDismiss = {},
                onSelect = { _, _ -> },
                onRetry = {},
            )
        }

    @Test
    fun downloadsFinalizingLight() =
        capture("downloads_finalizing_light", false, 1.0f) {
            downloads(
                listOf(
                    DownloadItem(
                        id = 9,
                        url = "https://cdn.example.com/master.m3u8",
                        kind = MediaKind.HLS,
                        fileName = "382985.mp4",
                        status = DownloadStatus.FINALIZING,
                        bytesDownloaded = 52_000_000,
                        totalBytes = 52_000_000,
                    ),
                ),
            )
        }
}
