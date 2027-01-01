package com.makoa.browser

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.lifecycleScope
import androidx.core.content.FileProvider
import com.makoa.browser.bookmarks.BookmarkRepository
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.crash.Redactor
import com.makoa.browser.downloads.DownloadItem
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.scraper.AutoDetectUiState
import com.makoa.browser.scraper.ConfigJson
import com.makoa.browser.scraper.DryRunUiState
import com.makoa.browser.scraper.SiteConfig
import com.makoa.browser.search.SearchEngine
import com.makoa.browser.ui.BookmarksScreen
import com.makoa.browser.ui.DownloadsScreen
import com.makoa.browser.ui.VariantPickerDialog
import com.makoa.browser.ui.VariantPickerState
import com.makoa.browser.ui.MakoaShell
import com.makoa.browser.ui.AutoDetectReviewScreen
import com.makoa.browser.ui.CrawlProgressScreen
import com.makoa.browser.ui.DryRunLoadingScreen
import com.makoa.browser.ui.DryRunScreen
import com.makoa.browser.ui.ScraperErrorScreen
import com.makoa.browser.ui.ScraperHomeScreen
import com.makoa.browser.ui.DiagnosticsInfo
import com.makoa.browser.ui.SettingsScreen
import com.makoa.browser.ui.SiteConfigEditorScreen
import com.makoa.browser.ui.TabTrayScreen
import com.makoa.browser.ui.ScriptDetailScreen
import com.makoa.browser.ui.ScriptEditorScreen
import com.makoa.browser.ui.ScriptInstallFailedScreen
import com.makoa.browser.ui.ScriptInstallLoadingScreen
import com.makoa.browser.ui.ScriptInstallReviewScreen
import com.makoa.browser.ui.ScriptManagerScreen
import com.makoa.browser.ui.ScriptPermissionDialog
import com.makoa.browser.userscripts.InstallUiState
import com.makoa.browser.userscripts.InstalledScript
import com.makoa.browser.ui.theme.MakoaTheme
import kotlinx.coroutines.launch

private enum class Screen {
    BROWSER, TABS, BOOKMARKS, SETTINGS, DOWNLOADS,
    SCRAPER, CONFIG_EDITOR, AUTODETECT, DRYRUN, CRAWL,
    SCRIPTS, SCRIPT_EDITOR, SCRIPT_DETAIL, SCRIPT_INSTALL,
}

private const val NEW_SCRIPT_TEMPLATE = """// ==UserScript==
// @name         My script
// @namespace    makoa.local
// @version      1.0
// @description  Describe what this script does
// @match        https://example.com/*
// @run-at       document-idle
// @grant        GM_log
// ==/UserScript==

(function () {
  'use strict';
  GM_log('Hello from My script');
})();
"""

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
                var screen by remember { mutableStateOf(Screen.BROWSER) }
                val torState by app.torController.state.collectAsState()
                val browserState by app.geckoEngine.state.collectAsState()
                val appSettings by app.settingsRepository.settings.collectAsState()
                val bookmarks by app.bookmarkRepository.observeAll()
                    .collectAsState(initial = emptyList())
                val downloads by app.downloadEngine.items.collectAsState()
                var variantPicker by remember {
                    mutableStateOf<VariantPickerState?>(null)
                }
                val scraperConfigs by app.scraperRepository
                    .observeConfigs()
                    .collectAsState(initial = emptyList())
                val resumeStates by app.scraperRepository
                    .observeResumeStates()
                    .collectAsState(initial = emptyList())
                val crawlProgress by app.scraperController.progress
                    .collectAsState()
                val dryRunState by app.scraperController.dryRun
                    .collectAsState()
                val autoDetectState by app.scraperController.autoDetect
                    .collectAsState()
                var editingConfig by remember {
                    mutableStateOf<SiteConfig?>(null)
                }
                var editorIsNew by remember { mutableStateOf(false) }
                var editorNotes by remember {
                    mutableStateOf<List<String>>(emptyList())
                }
                var scraperMessage by remember {
                    mutableStateOf<String?>(null)
                }
                val userScripts by app.userscriptEngine.scripts
                    .collectAsState()
                val installState by app.userscriptEngine.installState
                    .collectAsState()
                val scriptMessage by app.userscriptEngine.message
                    .collectAsState()
                val permissionRequest by app.userscriptEngine
                    .permissionRequest.collectAsState()
                val scriptMenuCommands by app.userscriptEngine
                    .menuCommands.collectAsState()
                var editingScript by remember {
                    mutableStateOf<InstalledScript?>(null)
                }
                var editorSource by remember { mutableStateOf("") }
                var editorSaving by remember { mutableStateOf(false) }
                var editorSaveError by remember {
                    mutableStateOf<String?>(null)
                }
                var detailScriptId by remember { mutableStateOf(0L) }
                LaunchedEffect(installState) {
                    if (installState !is InstallUiState.Idle &&
                        screen == Screen.SCRIPTS
                    ) {
                        screen = Screen.SCRIPT_INSTALL
                    }
                }
                val scriptImportPicker =
                    rememberLauncherForActivityResult(
                        ActivityResultContracts.OpenDocument(),
                    ) { uri ->
                        if (uri != null) {
                            lifecycleScope.launch {
                                val text = runCatching {
                                    contentResolver
                                        .openInputStream(uri)
                                        ?.bufferedReader()
                                        ?.use { it.readText() }
                                }.getOrNull()
                                if (text == null) {
                                    app.userscriptEngine.showMessage(
                                        "Could not read that file.",
                                    )
                                } else {
                                    screen = Screen.SCRIPT_INSTALL
                                    app.userscriptEngine
                                        .beginInstallFromSource(
                                            text, "import",
                                        )
                                }
                            }
                        }
                    }
                val notificationPermissionLauncher =
                    rememberLauncherForActivityResult(
                        ActivityResultContracts.RequestPermission(),
                    ) { granted ->
                        if (!granted) {
                            app.userscriptEngine.showMessage(
                                "Notification permission denied; " +
                                    "GM_notification will fail.",
                            )
                        }
                    }
                // Screen stays awake while a crawl runs (visible-tab
                // mode; no background running by design).
                DisposableEffect(crawlProgress.isActive) {
                    if (crawlProgress.isActive) {
                        window.addFlags(
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        )
                    } else {
                        window.clearFlags(
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        )
                    }
                    onDispose {
                        window.clearFlags(
                            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                        )
                    }
                }
                LaunchedEffect(autoDetectState) {
                    if (autoDetectState is AutoDetectUiState.Ready &&
                        screen == Screen.SCRAPER
                    ) {
                        screen = Screen.AUTODETECT
                    }
                }
                LaunchedEffect(dryRunState) {
                    if (dryRunState !is DryRunUiState.Idle &&
                        screen == Screen.SCRAPER
                    ) {
                        screen = Screen.DRYRUN
                    }
                }
                val folderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree(),
                ) { uri ->
                    if (uri != null) {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        runCatching {
                            contentResolver.takePersistableUriPermission(uri, flags)
                        }
                        app.settingsRepository.setDownloadFolder(
                            uri.toString(),
                            app.downloadStorage.safFolderName(uri.toString()),
                        )
                    }
                }
                fun chooseDownloadFolder() {
                    folderPicker.launch(null)
                }
                var configFolderCallback by remember {
                    mutableStateOf<((SiteConfig) -> Unit)?>(null)
                }
                var configFolderDraft by remember {
                    mutableStateOf<SiteConfig?>(null)
                }
                val configFolderPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocumentTree(),
                ) { uri ->
                    val draft = configFolderDraft
                    val callback = configFolderCallback
                    if (uri != null && draft != null && callback != null) {
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                flags,
                            )
                        }
                        callback(
                            draft.copy(
                                saveFolderUri = uri.toString(),
                                saveFolderName = app.downloadStorage
                                    .safFolderName(uri.toString()),
                            ),
                        )
                    }
                    configFolderCallback = null
                    configFolderDraft = null
                }
                val importPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.OpenDocument(),
                ) { uri ->
                    if (uri != null) {
                        lifecycleScope.launch {
                            val text = runCatching {
                                contentResolver.openInputStream(uri)
                                    ?.bufferedReader()
                                    ?.use { it.readText() }
                            }.getOrNull()
                            if (text == null) {
                                scraperMessage =
                                    "Could not read that file."
                                return@launch
                            }
                            ConfigJson.importAll(text).fold(
                                onSuccess = { configs ->
                                    var saved = 0
                                    configs.forEach { config ->
                                        if (app.scraperRepository
                                                .save(config).isSuccess
                                        ) {
                                            saved++
                                        }
                                    }
                                    scraperMessage =
                                        "Imported $saved config(s). " +
                                            "Save folders are not " +
                                            "imported — set them in " +
                                            "each config if needed."
                                },
                                onFailure = { error ->
                                    scraperMessage =
                                        "Import failed: " +
                                            (error.message
                                                ?: "invalid file")
                                },
                            )
                        }
                    }
                }
                var exportText by remember { mutableStateOf<String?>(null) }
                val exportPicker = rememberLauncherForActivityResult(
                    ActivityResultContracts.CreateDocument(
                        "application/json",
                    ),
                ) { uri ->
                    val text = exportText
                    if (uri != null && text != null) {
                        runCatching {
                            contentResolver.openOutputStream(uri, "w")
                                ?.use { it.write(text.toByteArray()) }
                        }.onFailure {
                            scraperMessage = "Export failed."
                        }
                    }
                    exportText = null
                }
                fun downloadMedia(media: DetectedMedia) {
                    if (media.kind == MediaKind.HLS) {
                        variantPicker = VariantPickerState.Loading
                        lifecycleScope.launch {
                            variantPicker = try {
                                VariantPickerState.Ready(
                                    media,
                                    app.downloadEngine.fetchHlsMaster(media.url),
                                )
                            } catch (e: Exception) {
                                VariantPickerState.Failed(
                                    media,
                                    Redactor.redact(
                                        e.message
                                            ?: "Could not load stream qualities",
                                    ),
                                )
                            }
                        }
                    } else {
                        app.downloadEngine.enqueueDetected(media)
                        screen = Screen.DOWNLOADS
                    }
                }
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
                    screen = when (screen) {
                        Screen.CONFIG_EDITOR, Screen.AUTODETECT,
                        Screen.DRYRUN, Screen.CRAWL,
                        -> Screen.SCRAPER
                        Screen.SCRIPT_EDITOR, Screen.SCRIPT_DETAIL,
                        Screen.SCRIPT_INSTALL,
                        -> Screen.SCRIPTS
                        else -> Screen.BROWSER
                    }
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
                        onDownloadMedia = { downloadMedia(it) },
                        onCopyMediaUrl = { copyUrl(it.url) },
                        onOpenMediaUrl = {
                            app.geckoEngine.load(it.url)
                        },
                        onOpenDownloads = { screen = Screen.DOWNLOADS },
                        onOpenScraper = { screen = Screen.SCRAPER },
                        onOpenScripts = { screen = Screen.SCRIPTS },
                        scriptMenuCommands = scriptMenuCommands
                            .filter { it.tabId == activeTab.id },
                        onScriptMenuCommand = {
                            app.userscriptEngine.invokeMenuCommand(it)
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
                        downloadFolderLabel = appSettings.downloadFolderName
                            ?: app.downloadStorage.defaultDirLabel(),
                        onChooseDownloadFolder = { chooseDownloadFolder() },
                        onOpenDownloads = { screen = Screen.DOWNLOADS },
                        diagnostics = DiagnosticsInfo(
                            appVersion = "${BuildConfig.VERSION_NAME} " +
                                "(${BuildConfig.VERSION_CODE})",
                            torBootstrap = when (val state = torState) {
                                is com.makoa.browser.tor.TorState.On ->
                                    "100% · SOCKS ${state.socksPort}"
                                is com.makoa.browser.tor.TorState
                                    .Starting ->
                                    "${state.bootstrapPercent}% " +
                                        state.summary
                                is com.makoa.browser.tor.TorState.Error ->
                                    "error"
                                com.makoa.browser.tor.TorState.Stopping ->
                                    "stopping"
                                com.makoa.browser.tor.TorState.Off -> "off"
                            },
                            bridgesState = if (appSettings.bridgesEnabled) {
                                "on · " +
                                    appSettings.bridgeTransport.label
                            } else {
                                "off"
                            },
                            lastCrash = CrashLog
                                .lastCrashSummary(this@MainActivity)
                                ?: "none recorded",
                            logLocation = "Android/data/" +
                                "com.makoa.browser/files/",
                            logSize = formatLogBytes(
                                CrashLog.logBytes(this@MainActivity),
                            ),
                            bookmarkCount = bookmarks.size,
                            scriptCount = userScripts.size,
                            configCount = scraperConfigs.size,
                            downloadCount = downloads.size,
                        ),
                        onCopyLog = { copyLog() },
                        onShareLog = { shareLog() },
                        onClearLogs = {
                            CrashLog.clearLogs(this@MainActivity)
                        },
                    )
                    Screen.DOWNLOADS -> DownloadsScreen(
                        downloads = downloads,
                        torState = torState,
                        saveFolderLabel = appSettings.downloadFolderName
                            ?: app.downloadStorage.defaultDirLabel(),
                        onBack = { screen = Screen.BROWSER },
                        onPause = { app.downloadEngine.pause(it) },
                        onResume = { app.downloadEngine.resume(it) },
                        onRetry = { app.downloadEngine.retry(it) },
                        onCancel = { app.downloadEngine.cancel(it) },
                        onDelete = { app.downloadEngine.delete(it) },
                        onOpen = { openDownload(it) },
                        onClearFinished = {
                            app.downloadEngine.clearFinished()
                        },
                        onChooseFolder = { chooseDownloadFolder() },
                    )
                    Screen.SCRAPER -> ScraperHomeScreen(
                        configs = scraperConfigs,
                        resumeStates = resumeStates
                            .associateBy { it.configId },
                        progress = crawlProgress,
                        torState = torState,
                        autoDetectLoading =
                            autoDetectState is AutoDetectUiState.Loading,
                        onBack = { screen = Screen.BROWSER },
                        onNew = {
                            editingConfig = SiteConfig()
                            editorIsNew = true
                            editorNotes = emptyList()
                            screen = Screen.CONFIG_EDITOR
                        },
                        onAutoDetect = {
                            app.scraperController.autoDetectCurrentPage()
                        },
                        onImport = {
                            importPicker.launch(
                                arrayOf("application/json", "text/plain"),
                            )
                        },
                        onEdit = { config ->
                            editingConfig = config
                            editorIsNew = false
                            editorNotes = emptyList()
                            screen = Screen.CONFIG_EDITOR
                        },
                        onDuplicate = { config ->
                            lifecycleScope.launch {
                                app.scraperRepository.duplicate(config)
                            }
                        },
                        onDelete = { config ->
                            lifecycleScope.launch {
                                app.scraperRepository.delete(config)
                            }
                        },
                        onExport = { config ->
                            exportText = ConfigJson.export(config)
                            val safeName = config.name
                                .replace(
                                    Regex("[^A-Za-z0-9._-]"),
                                    "_",
                                )
                                .ifBlank { "site-config" }
                            exportPicker.launch("$safeName.json")
                        },
                        onDryRun = { config ->
                            app.scraperController.dryRun(config)
                        },
                        onRun = { config, resume ->
                            app.scraperController.startCrawl(config, resume)
                            screen = Screen.CRAWL
                        },
                        onDiscardResume = { config ->
                            app.scraperController.discardResume(config.id)
                        },
                        onOpenProgress = { screen = Screen.CRAWL },
                    )
                    Screen.CONFIG_EDITOR -> {
                        val draft = editingConfig
                        if (draft == null) {
                            screen = Screen.SCRAPER
                        } else {
                            SiteConfigEditorScreen(
                                initial = draft,
                                isNew = editorIsNew,
                                proposalNotes = editorNotes,
                                onBack = { screen = Screen.SCRAPER },
                                onSave = { config ->
                                    lifecycleScope.launch {
                                        app.scraperRepository.save(config)
                                            .fold(
                                                onSuccess = {
                                                    screen = Screen.SCRAPER
                                                },
                                                onFailure = { error ->
                                                    scraperMessage =
                                                        error.message
                                                            ?: "Save failed"
                                                },
                                            )
                                    }
                                },
                                onChooseFolder = { config, callback ->
                                    configFolderDraft = config
                                    configFolderCallback = callback
                                    configFolderPicker.launch(null)
                                },
                            )
                        }
                    }
                    Screen.AUTODETECT -> when (val state = autoDetectState) {
                        is AutoDetectUiState.Ready ->
                            AutoDetectReviewScreen(
                                proposal = state.proposal,
                                onBack = { screen = Screen.SCRAPER },
                                onEditProposal = { config ->
                                    editingConfig = config
                                    editorIsNew = true
                                    editorNotes = state.proposal.notes
                                    app.scraperController.clearAutoDetect()
                                    screen = Screen.CONFIG_EDITOR
                                },
                                onDiscard = {
                                    app.scraperController.clearAutoDetect()
                                    screen = Screen.SCRAPER
                                },
                            )
                        is AutoDetectUiState.Failed -> ScraperErrorScreen(
                            title = "Auto-detect",
                            message = state.message,
                            onBack = {
                                app.scraperController.clearAutoDetect()
                                screen = Screen.SCRAPER
                            },
                        )
                        else -> DryRunLoadingScreen(
                            onBack = { screen = Screen.SCRAPER },
                        )
                    }
                    Screen.DRYRUN -> when (val state = dryRunState) {
                        is DryRunUiState.Loading -> DryRunLoadingScreen(
                            onBack = { screen = Screen.SCRAPER },
                        )
                        is DryRunUiState.Ready -> DryRunScreen(
                            config = state.config,
                            result = state.result,
                            onBack = {
                                app.scraperController.clearDryRun()
                                screen = Screen.SCRAPER
                            },
                            onRunCrawl = {
                                app.scraperController.clearDryRun()
                                app.scraperController.startCrawl(
                                    state.config,
                                    resume = false,
                                )
                                screen = Screen.CRAWL
                            },
                        )
                        is DryRunUiState.Failed -> ScraperErrorScreen(
                            title = "Dry run",
                            message = state.message,
                            onBack = {
                                app.scraperController.clearDryRun()
                                screen = Screen.SCRAPER
                            },
                        )
                        DryRunUiState.Idle -> DryRunLoadingScreen(
                            onBack = { screen = Screen.SCRAPER },
                        )
                    }
                    Screen.CRAWL -> CrawlProgressScreen(
                        progress = crawlProgress,
                        torState = torState,
                        onBack = { screen = Screen.SCRAPER },
                        onPause = { app.scraperController.pauseCrawl() },
                        onResume = { app.scraperController.resumeCrawl() },
                        onStop = { app.scraperController.stopCrawl() },
                        onOpenBrowser = { screen = Screen.BROWSER },
                        onOpenDownloads = { screen = Screen.DOWNLOADS },
                        diagnostics = DiagnosticsInfo(
                            appVersion = "${BuildConfig.VERSION_NAME} " +
                                "(${BuildConfig.VERSION_CODE})",
                            torBootstrap = when (val state = torState) {
                                is com.makoa.browser.tor.TorState.On ->
                                    "100% · SOCKS ${state.socksPort}"
                                is com.makoa.browser.tor.TorState
                                    .Starting ->
                                    "${state.bootstrapPercent}% " +
                                        state.summary
                                is com.makoa.browser.tor.TorState.Error ->
                                    "error"
                                com.makoa.browser.tor.TorState.Stopping ->
                                    "stopping"
                                com.makoa.browser.tor.TorState.Off -> "off"
                            },
                            bridgesState = if (appSettings.bridgesEnabled) {
                                "on · " +
                                    appSettings.bridgeTransport.label
                            } else {
                                "off"
                            },
                            lastCrash = CrashLog
                                .lastCrashSummary(this@MainActivity)
                                ?: "none recorded",
                            logLocation = "Android/data/" +
                                "com.makoa.browser/files/",
                            logSize = formatLogBytes(
                                CrashLog.logBytes(this@MainActivity),
                            ),
                            bookmarkCount = bookmarks.size,
                            scriptCount = userScripts.size,
                            configCount = scraperConfigs.size,
                            downloadCount = downloads.size,
                        ),
                        onCopyLog = { copyLog() },
                        onShareLog = { shareLog() },
                        onClearLogs = {
                            CrashLog.clearLogs(this@MainActivity)
                        },
                    )
                    Screen.SCRIPTS -> ScriptManagerScreen(
                        scripts = userScripts,
                        torReady = torState is
                            com.makoa.browser.tor.TorState.On,
                        onBack = { screen = Screen.BROWSER },
                        onNew = {
                            editingScript = null
                            editorSource = NEW_SCRIPT_TEMPLATE
                            editorSaveError = null
                            screen = Screen.SCRIPT_EDITOR
                        },
                        onImport = {
                            scriptImportPicker.launch(
                                arrayOf(
                                    "text/javascript",
                                    "application/javascript",
                                    "text/plain",
                                    "*/*",
                                ),
                            )
                        },
                        onInstallUrl = { url ->
                            screen = Screen.SCRIPT_INSTALL
                            app.userscriptEngine
                                .beginInstallFromUrl(url)
                        },
                        onEdit = { script ->
                            editingScript = script
                            editorSource = script.source
                            editorSaveError = null
                            screen = Screen.SCRIPT_EDITOR
                        },
                        onDetail = { script ->
                            detailScriptId = script.id
                            screen = Screen.SCRIPT_DETAIL
                        },
                        onToggle = { script, enabled ->
                            lifecycleScope.launch {
                                app.userscriptEngine.setEnabled(
                                    script.id, enabled,
                                )
                            }
                        },
                        onDelete = { script ->
                            lifecycleScope.launch {
                                app.userscriptEngine.delete(script.id)
                            }
                        },
                        onCheckUpdate = { script ->
                            screen = Screen.SCRIPT_INSTALL
                            app.userscriptEngine.checkForUpdate(script)
                        },
                    )
                    Screen.SCRIPT_EDITOR -> ScriptEditorScreen(
                        initialSource = editorSource,
                        isNew = editingScript == null,
                        saving = editorSaving,
                        saveError = editorSaveError,
                        onBack = { screen = Screen.SCRIPTS },
                        onSave = { source ->
                            editorSaving = true
                            editorSaveError = null
                            lifecycleScope.launch {
                                val error = app.userscriptEngine
                                    .saveFromEditor(
                                        source,
                                        editingScript?.id ?: 0L,
                                    )
                                editorSaving = false
                                if (error == null) {
                                    screen = Screen.SCRIPTS
                                } else {
                                    editorSaveError = error
                                }
                            }
                        },
                    )
                    Screen.SCRIPT_DETAIL -> {
                        val script = userScripts.firstOrNull {
                            it.id == detailScriptId
                        }
                        if (script == null) {
                            screen = Screen.SCRIPTS
                        } else {
                            val storage by app.userscriptRepository
                                .observeStorage(script.id)
                                .collectAsState(initial = emptyList())
                            val permissions by app
                                .userscriptRepository
                                .observePermissionRecords(script.id)
                                .collectAsState(initial = emptyList())
                            val console by app.userscriptRepository
                                .observeConsole(script.id)
                                .collectAsState(initial = emptyList())
                            ScriptDetailScreen(
                                script = script,
                                storage = storage,
                                permissionRecords = permissions,
                                console = console,
                                notificationsGranted = app
                                    .userscriptEngine
                                    .notificationsGranted,
                                onBack = { screen = Screen.SCRIPTS },
                                onEdit = {
                                    editingScript = script
                                    editorSource = script.source
                                    editorSaveError = null
                                    screen = Screen.SCRIPT_EDITOR
                                },
                                onToggle = { enabled ->
                                    lifecycleScope.launch {
                                        app.userscriptEngine.setEnabled(
                                            script.id, enabled,
                                        )
                                    }
                                },
                                onCheckUpdate = {
                                    screen = Screen.SCRIPT_INSTALL
                                    app.userscriptEngine
                                        .checkForUpdate(script)
                                },
                                onClearStorage = {
                                    lifecycleScope.launch {
                                        app.userscriptRepository
                                            .clearStorage(script.id)
                                    }
                                },
                                onDeleteStorageKey = { key ->
                                    lifecycleScope.launch {
                                        app.userscriptRepository
                                            .deleteValue(script.id, key)
                                    }
                                },
                                onRevokePermission = { permission ->
                                    lifecycleScope.launch {
                                        app.userscriptRepository
                                            .revokePermission(
                                                script.id, permission,
                                            )
                                    }
                                },
                                onClearConsole = {
                                    lifecycleScope.launch {
                                        app.userscriptRepository
                                            .clearConsole(script.id)
                                    }
                                },
                                onRequestNotifications = {
                                    if (android.os.Build.VERSION
                                            .SDK_INT >= 33
                                    ) {
                                        notificationPermissionLauncher
                                            .launch(
                                                android.Manifest
                                                    .permission
                                                    .POST_NOTIFICATIONS,
                                            )
                                    }
                                },
                            )
                        }
                    }
                    Screen.SCRIPT_INSTALL -> when (
                        val state = installState
                    ) {
                        is InstallUiState.Loading ->
                            ScriptInstallLoadingScreen(
                                message = state.message,
                                onBack = {
                                    app.userscriptEngine
                                        .dismissInstall()
                                    screen = Screen.SCRIPTS
                                },
                            )
                        is InstallUiState.Review ->
                            ScriptInstallReviewScreen(
                                review = state.review,
                                onBack = {
                                    app.userscriptEngine
                                        .dismissInstall()
                                    screen = Screen.SCRIPTS
                                },
                                onConfirm = {
                                    app.userscriptEngine
                                        .confirmInstall(state.review)
                                    screen = Screen.SCRIPTS
                                },
                            )
                        is InstallUiState.Failed ->
                            ScriptInstallFailedScreen(
                                message = state.message,
                                onBack = {
                                    app.userscriptEngine
                                        .dismissInstall()
                                    screen = Screen.SCRIPTS
                                },
                            )
                        InstallUiState.Idle ->
                            ScriptInstallLoadingScreen(
                                message = "Preparing…",
                                onBack = { screen = Screen.SCRIPTS },
                            )
                    }
                }

                scriptMessage?.let { message ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            app.userscriptEngine.clearMessage()
                        },
                        title = {
                            androidx.compose.material3.Text("Userscripts")
                        },
                        text = {
                            androidx.compose.material3.Text(message)
                        },
                        confirmButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    app.userscriptEngine.clearMessage()
                                },
                            ) {
                                androidx.compose.material3.Text("OK")
                            }
                        },
                    )
                }
                permissionRequest?.let { request ->
                    ScriptPermissionDialog(
                        request = request,
                        onChoice = { choice ->
                            app.userscriptEngine.resolvePermission(
                                request.id, choice,
                            )
                        },
                    )
                }

                scraperMessage?.let { message ->
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = { scraperMessage = null },
                        title = { androidx.compose.material3.Text("Scraper") },
                        text = { androidx.compose.material3.Text(message) },
                        confirmButton = {
                            androidx.compose.material3.TextButton(
                                onClick = { scraperMessage = null },
                            ) { androidx.compose.material3.Text("OK") }
                        },
                    )
                }
                if (autoDetectState is AutoDetectUiState.Failed &&
                    screen == Screen.SCRAPER
                ) {
                    val message =
                        (autoDetectState as AutoDetectUiState.Failed).message
                    androidx.compose.material3.AlertDialog(
                        onDismissRequest = {
                            app.scraperController.clearAutoDetect()
                        },
                        title = {
                            androidx.compose.material3.Text("Auto-detect")
                        },
                        text = { androidx.compose.material3.Text(message) },
                        confirmButton = {
                            androidx.compose.material3.TextButton(
                                onClick = {
                                    app.scraperController.clearAutoDetect()
                                },
                            ) { androidx.compose.material3.Text("OK") }
                        },
                    )
                }

                variantPicker?.let { pickerState ->
                    VariantPickerDialog(
                        state = pickerState,
                        onDismiss = { variantPicker = null },
                        onSelect = { media, variant ->
                            variantPicker = null
                            app.downloadEngine.enqueueDetected(
                                media,
                                variantUri = variant.uri,
                            )
                            screen = Screen.DOWNLOADS
                        },
                        onRetry = { downloadMedia(it) },
                    )
                }
            }
        }
    }

    private fun openDownload(item: DownloadItem) {
        val saved = item.savedUri ?: return
        val uri = Uri.parse(saved)
        val viewUri = if (uri.scheme == "file") {
            val file = java.io.File(uri.path ?: return)
            runCatching {
                FileProvider.getUriForFile(
                    this,
                    "com.makoa.browser.fileprovider",
                    file,
                )
            }.getOrNull() ?: return
        } else {
            uri
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(viewUri, item.mimeType ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching { startActivity(intent) }
    }

    private fun shareUrl(url: String) {
        if (!BookmarkRepository.isBookmarkable(url)) return
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, url)
        }
        startActivity(Intent.createChooser(intent, "Share link"))
    }

    private fun formatLogBytes(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "${bytes / 1024} KB"
        else -> "%.1f MB".format(bytes / 1024.0 / 1024.0)
    }

    private fun copyLog() {
        val text = CrashLog.readMainLog(this)
            .ifBlank { "Makoa log is empty." }
        val clipboard =
            getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(
            ClipData.newPlainText("Makoa redacted log", text),
        )
    }

    private fun shareLog() {
        val text = CrashLog.readMainLog(this)
            .ifBlank { "Makoa log is empty." }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "Makoa Browser redacted log")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        startActivity(Intent.createChooser(intent, "Share redacted log"))
    }

    override fun onDestroy() {
        // Clear-on-exit (Phase 5 audit): finishing the activity
        // clears site data/tabs and stops Tor instead of leaving
        // the daemon + profile behind. Swipe-away from recents
        // may not call onDestroy; that residual is documented in
        // docs/LEAK_AUDIT.md. Rotation/config change is not
        // finishing and clears nothing.
        if (isFinishing) {
            runCatching {
                val app = application as MakoaApp
                app.geckoEngine.clearSiteDataAndResetTabs {}
                app.torController.stop()
            }
        }
        super.onDestroy()
    }

    private fun copyUrl(url: String) {
        if (!BookmarkRepository.isBookmarkable(url)) return
        val clipboard =
            getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText("URL", url))
    }
}