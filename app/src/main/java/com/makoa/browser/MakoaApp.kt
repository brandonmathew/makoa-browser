package com.makoa.browser

import android.app.Application
import com.makoa.browser.crash.CrashHandler
import com.makoa.browser.gecko.GeckoEngine
import com.makoa.browser.tor.TorController

class MakoaApp : Application() {

    lateinit var torController: TorController
        private set
    lateinit var geckoEngine: GeckoEngine
        private set

    override fun onCreate() {
        super.onCreate()
        // Crash handling first, before anything that can fail.
        CrashHandler.install(this)

        torController = TorController(this)
        geckoEngine = GeckoEngine(this) {
            // Fail closed: Tor circuits up AND proxy prefs not known-bad.
            torController.state.value.isReady &&
                geckoEngine.state.value.proxyPrefsVerified != false
        }
    }
}
