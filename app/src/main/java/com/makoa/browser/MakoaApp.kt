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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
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

    override fun onCreate() {
        super.onCreate()
        // Crash handling first, before anything that can fail.
        CrashHandler.install(this)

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
                // Fail closed: Tor circuits up AND proxy prefs not known-bad.
                torController.state.value.isReady &&
                    geckoEngine.state.value.proxyPrefsVerified != false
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
    }
}
