package com.makoa.browser

import android.app.Application
import com.makoa.browser.bookmarks.BookmarkRepository
import com.makoa.browser.bookmarks.MakoaDatabase
import com.makoa.browser.crash.CrashHandler
import com.makoa.browser.downloads.DownloadDatabase
import com.makoa.browser.downloads.DownloadEngine
import com.makoa.browser.downloads.DownloadStorage
import com.makoa.browser.downloads.Filenames
import com.makoa.browser.gecko.GeckoEngine
import com.makoa.browser.media.MediaClassifier
import com.makoa.browser.scraper.ScraperController
import com.makoa.browser.scraper.ScraperDatabase
import com.makoa.browser.scraper.ScraperRepository
import com.makoa.browser.settings.SettingsRepository
import com.makoa.browser.userscripts.UserscriptDatabase
import com.makoa.browser.userscripts.UserscriptEngine
import com.makoa.browser.userscripts.UserscriptRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import com.makoa.browser.tor.TorConfig
import com.makoa.browser.tor.TorController

class MakoaApp : Application() {

    lateinit var torController: TorController
        private set
    lateinit var geckoEngine: GeckoEngine
        private set
    lateinit var settingsRepository: SettingsRepository
        private set
    lateinit var bookmarkRepository: BookmarkRepository
        private set
    lateinit var downloadEngine: DownloadEngine
        private set
    lateinit var downloadStorage: DownloadStorage
        private set
    lateinit var scraperRepository: ScraperRepository
        private set
    lateinit var scraperController: ScraperController
        private set
    lateinit var userscriptRepository: UserscriptRepository
        private set
    lateinit var userscriptEngine: UserscriptEngine
        private set

    override fun onCreate() {
        super.onCreate()
        // Crash handling first, before anything that can fail.
        CrashHandler.install(this)

        // The :crash process only shows the crash screen. Building
        // engines/DBs there raced the main process (download
        // worker marking active downloads paused, second pollers).
        if (isCrashProcess()) return

        settingsRepository = SettingsRepository(this)
        bookmarkRepository = BookmarkRepository(
            MakoaDatabase.get(this).bookmarkDao(),
        )
        torController = TorController(this)
        downloadStorage = DownloadStorage(this)
        downloadEngine = DownloadEngine(
            context = this,
            dao = DownloadDatabase.get(this).downloadDao(),
            storage = downloadStorage,
            safFolderUri = {
                settingsRepository.settings.value.downloadFolderUri
            },
            // Downloads fail closed exactly like browsing.
            isTorReady = { torController.state.value.isReady },
            socksPort = { TorConfig.SOCKS_PORT },
        )
        geckoEngine = GeckoEngine(
            context = this,
            isTorReady = {
                // Fail closed: Tor circuits up AND proxy prefs
                // read-back verified. Pending (null) blocks too —
                // Phase 5 audit found the old != false gate let a
                // load race ahead of verification on activity
                // recreate while Tor stayed up.
                torController.state.value.isReady &&
                    geckoEngine.state.value.proxyPrefsVerified == true
            },
            onExternalDownload = { url, fileName, mimeType, contentLength ->
                downloadEngine.enqueue(
                    url = url,
                    kind = MediaClassifier.classify(url, mimeType),
                    fileName = fileName?.let { Filenames.sanitize(it) }
                        ?: Filenames.derive(url, null, mimeType, "download"),
                    mimeType = mimeType,
                    totalBytes = contentLength,
                )
            },
        )
        downloadEngine.start()

        val scraperDb = ScraperDatabase.get(this)
        scraperRepository = ScraperRepository(
            scraperDb.siteConfigDao(),
            scraperDb.crawlResumeDao(),
        )
        scraperController = ScraperController(
            context = this,
            repository = scraperRepository,
            gecko = geckoEngine,
            downloads = downloadEngine,
            storage = downloadStorage,
            globalFolderUri = {
                settingsRepository.settings.value.downloadFolderUri
            },
            isTorReady = { torController.state.value.isReady },
            socksPort = { TorConfig.SOCKS_PORT },
            rotateIdentity = {
                // Clear state first, then NEWNYM, then wait for Tor
                // to be usable again before the crawl continues.
                val cleared = CompletableDeferred<Unit>()
                geckoEngine.clearSiteDataAndResetTabs {
                    cleared.complete(Unit)
                }
                cleared.await()
                torController.newIdentity()
                var waitedMs = 0
                while (!torController.state.value.isReady &&
                    waitedMs < 60_000
                ) {
                    delay(500)
                    waitedMs += 500
                }
            },
        )

        val scriptDb = UserscriptDatabase.get(this)
        userscriptRepository = UserscriptRepository(
            scriptDb.scriptDao(),
            scriptDb.storageDao(),
            scriptDb.permissionDao(),
            scriptDb.requireDao(),
            scriptDb.consoleDao(),
        )
        userscriptEngine = UserscriptEngine(
            context = this,
            repository = userscriptRepository,
            gecko = geckoEngine,
            downloads = downloadEngine,
            isTorReady = { torController.state.value.isReady },
            socksPort = { TorConfig.SOCKS_PORT },
            rotateIdentity = {
                val cleared = CompletableDeferred<Unit>()
                geckoEngine.clearSiteDataAndResetTabs {
                    cleared.complete(Unit)
                }
                cleared.await()
                torController.newIdentity()
                var waitedMs = 0
                while (!torController.state.value.isReady &&
                    waitedMs < 60_000
                ) {
                    delay(500)
                    waitedMs += 500
                }
            },
        )
        geckoEngine.onUserscriptError = { scriptId, message ->
            kotlinx.coroutines.CoroutineScope(
                kotlinx.coroutines.Dispatchers.IO,
            ).launch {
                runCatching {
                    userscriptRepository.appendConsole(
                        scriptId, "error", message,
                    )
                }
            }
        }
        userscriptEngine.start()
    }

    private fun isCrashProcess(): Boolean {
        val name = if (android.os.Build.VERSION.SDK_INT >= 28) {
            getProcessName()
        } else {
            val pid = android.os.Process.myPid()
            val manager = getSystemService(
                android.app.ActivityManager::class.java,
            )
            manager?.runningAppProcesses
                ?.firstOrNull { it.pid == pid }?.processName
        }
        return name?.endsWith(":crash") == true
    }
}
