package com.makoa.browser.ui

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
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.settings.AppSettings
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tabs.TabState
import com.makoa.browser.tabs.TabsState
import com.makoa.browser.tor.BridgeTransport
import com.makoa.browser.tor.TorState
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
        )
    }

    private fun browserState(
        tab: TabState = mediaTab,
        level: SecurityLevel = SecurityLevel.STANDARD,
    ) = BrowserState(
        tabsState = tabsState(tab),
        securityLevel = level,
        extensionReady = true,
        contentScriptProofCount = 1,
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
}
