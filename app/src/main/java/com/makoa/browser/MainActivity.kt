package com.makoa.browser

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.makoa.browser.search.SearchEngine
import com.makoa.browser.ui.MakoaShell
import com.makoa.browser.ui.theme.MakoaTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as MakoaApp
        // Phase 0: Tor and Gecko start with the app. Gecko loads
        // nothing until Tor circuits are established (fail closed).
        app.torController.start()
        app.geckoEngine.start()

        setContent {
            MakoaTheme {
                val torState by app.torController.state.collectAsState()
                val browserState by app.geckoEngine.state.collectAsState()
                var addressText by remember { mutableStateOf("") }

                MakoaShell(
                    torState = torState,
                    browserState = browserState,
                    addressText = addressText,
                    onAddressChange = { addressText = it },
                    onSubmitAddress = {
                        app.geckoEngine.load(SearchEngine.resolve(addressText))
                    },
                    onBack = { app.geckoEngine.goBack() },
                    onForward = { app.geckoEngine.goForward() },
                    onReload = { app.geckoEngine.reload() },
                    onStop = { app.geckoEngine.stop() },
                    onNewIdentity = {
                        lifecycleScope.launch { app.torController.newIdentity() }
                    },
                    onUserscriptProof = { app.geckoEngine.requestUserscriptProof() },
                    geckoSession = app.geckoEngine.session,
                )
            }
        }
    }
}
