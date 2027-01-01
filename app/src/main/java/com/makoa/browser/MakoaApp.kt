package com.makoa.browser

import android.app.Application
import com.makoa.browser.bookmarks.BookmarkRepository
import com.makoa.browser.bookmarks.MakoaDatabase
import com.makoa.browser.crash.CrashHandler
import com.makoa.browser.gecko.GeckoEngine
import com.makoa.browser.settings.SettingsRepository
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

    override fun onCreate() {
        super.onCreate()
        // Crash handling first, before anything that can fail.
        CrashHandler.install(this)

        settingsRepository = SettingsRepository(this)
        bookmarkRepository = BookmarkRepository(
            MakoaDatabase.get(this).bookmarkDao(),
        )
        torController = TorController(this)
        geckoEngine = GeckoEngine(this) {
            // Fail closed: Tor circuits up AND proxy prefs not known-bad.
            torController.state.value.isReady &&
                geckoEngine.state.value.proxyPrefsVerified != false
        }
    }
}
