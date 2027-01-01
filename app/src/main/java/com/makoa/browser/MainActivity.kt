package com.makoa.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.makoa.browser.bookmarks.BookmarkRepository
import com.makoa.browser.search.SearchEngine
import com.makoa.browser.ui.BookmarksScreen
import com.makoa.browser.ui.MakoaShell
import com.makoa.browser.ui.SettingsScreen
import com.makoa.browser.ui.TabTrayScreen
import com.makoa.browser.ui.theme.MakoaTheme
import kotlinx.coroutines.launch

private enum class Screen { BROWSER, TABS, BOOKMARKS, SETTINGS }

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MakoaApp
        val settings = app.settingsRepository.settings.value
        // Tor and Gecko start with the app; Gecko loads nothing
        // until Tor circuits are established (fail closed).
        app.torController.start(settings)
        app.geckoEngine.start(settings.securityLevel)

        setContent {
            MakoaTheme {
                val torState by app.torController.state.collectAsState()
                val browserState by app.geckoEngine.state.collectAsState()
                val appSettings by app.settingsRepository.settings.collectAsState()
                val bookmarks by app.bookmarkRepository.observeAll()
                    .collectAsState(initial = emptyList())
                var screen by remember { mutableStateOf(Screen.BROWSER) }
                val activeTab = browserState.activeTab
                // Address draft is per-tab: reset when tab/URL changes
                // unless the user is mid-edit on the same page.
                var addressText by remember(activeTab.id, activeTab.url) {
                    mutableStateOf(
                        if (activeTab.url == "about:blank") "" else activeTab.url,
                    )
                }
                val isBookmarked = bookmarks.any { it.url == activeTab.url }

                fun newIdentity() {
                    // Clear state first, then NEWNYM, so nothing old
                    // rides the new circuits.
                    app.geckoEngine.clearSiteDataAndResetTabs {
                        lifecycleScope.launch { app.torController.newIdentity() }
                    }
                    screen = Screen.BROWSER
                }

                BackHandler(enabled = screen != Screen.BROWSER) {
                    screen = Screen.BROWSER
                }
                BackHandler(
                    enabled = screen == Screen.BROWSER && activeTab.canGoBack,
                ) {
                    app.geckoEngine.goBack()
                }

                when (screen) {
                    Screen.BROWSER -> MakoaShell(
                        torState = torState,
                        browserState = browserState,
                        addressText = addressText,
                        isBookmarked = isBookmarked,
                        onAddressChange = { addressText = it },
                        onSubmitAddress = {
                            app.geckoEngine.load(
                                SearchEngine.resolve(addressText),
                            )
                        },
                        onBack = { app.geckoEngine.goBack() },
                        onForward = { app.geckoEngine.goForward() },
                        onReload = { app.geckoEngine.reload() },
                        onStop = { app.geckoEngine.stop() },
                        onNewTab = { app.geckoEngine.newTab() },
                        onOpenTabs = { screen = Screen.TABS },
                        onToggleBookmark = {
                            lifecycleScope.launch {
                                val existing = bookmarks.firstOrNull {
                                    it.url == activeTab.url
                                }
                                if (existing != null) {
                                    app.bookmarkRepository.delete(existing)
                                } else {
                                    app.bookmarkRepository.add(
                                        activeTab.title,
                                        activeTab.url,
                                    )
                                }
                            }
                        },
                        onOpenBookmarks = { screen = Screen.BOOKMARKS },
                        onOpenSettings = { screen = Screen.SETTINGS },
                        onDesktopMode = { app.geckoEngine.setDesktopMode(it) },
                        onShare = { shareUrl(activeTab.url) },
                        onCopyUrl = { copyUrl(activeTab.url) },
                        onFind = { query, forward ->
                            app.geckoEngine.findInPage(query, forward)
                        },
                        onClearFind = { app.geckoEngine.clearFind() },
                        onNewIdentity = { newIdentity() },
                        onRetryTor = {
                            app.torController.restart(
                                app.settingsRepository.settings.value,
                            )
                        },
                        geckoSession = app.geckoEngine.activeSession,
                    )

                    Screen.TABS -> TabTrayScreen(
                        tabsState = browserState.tabsState,
                        onBack = { screen = Screen.BROWSER },
                        onSelectTab = {
                            app.geckoEngine.selectTab(it)
                            screen = Screen.BROWSER
                        },
                        onCloseTab = { app.geckoEngine.closeTab(it) },
                        onNewTab = {
                            app.geckoEngine.newTab()
                            screen = Screen.BROWSER
                        },
                    )

                    Screen.BOOKMARKS -> BookmarksScreen(
                        bookmarks = bookmarks,
                        currentTitle = activeTab.title,
                        currentUrl = activeTab.url,
                        canBookmarkCurrent =
                            BookmarkRepository.isBookmarkable(activeTab.url) &&
                                !isBookmarked,
                        onBack = { screen = Screen.BROWSER },
                        onOpen = { bookmark ->
                            app.geckoEngine.load(bookmark.url)
                            screen = Screen.BROWSER
                        },
                        onDelete = { bookmark ->
                            lifecycleScope.launch {
                                app.bookmarkRepository.delete(bookmark)
                            }
                        },
                        onAddCurrent = {
                            lifecycleScope.launch {
                                app.bookmarkRepository.add(
                                    activeTab.title,
                                    activeTab.url,
                                )
                            }
                        },
                    )

                    Screen.SETTINGS -> SettingsScreen(
                        settings = appSettings,
                        torState = torState,
                        browserState = browserState,
                        onBack = { screen = Screen.BROWSER },
                        onSecurityLevel = { level ->
                            app.settingsRepository.setSecurityLevel(level)
                            app.geckoEngine.setSecurityLevel(level)
                        },
                        onSaveBridges = { enabled, transport, lines ->
                            app.settingsRepository.setBridges(
                                enabled,
                                transport,
                                lines,
                            )
                            app.torController.restart(
                                app.settingsRepository.settings.value,
                            )
                        },
                        onRestartTor = {
                            app.torController.restart(
                                app.settingsRepository.settings.value,
                            )
                        },
                        onNewIdentity = { newIdentity() },
                        onUserscriptProof = {
                            app.geckoEngine.requestUserscriptProof()
                        },
                    )
                }
            }
        }
    }

    private fun shareUrl(url: String) {
        if (!BookmarkRepository.isBookmarkable(url)) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(intent, "Share link"))
    }

    private fun copyUrl(url: String) {
        if (!BookmarkRepository.isBookmarkable(url)) return
        val clipboard =
            getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("URL", url))
    }
}
