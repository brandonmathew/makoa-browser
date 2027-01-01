package com.makoa.browser.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureRoboImage
import com.makoa.browser.crash.CrashScreen
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaKind
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Screenshot QA at Brandon's Galaxy S25 profile.
 *
 * Measured profile (see docs/PHASE0.md): 1080x2340 px panel,
 * Android density 480 dpi (xxhdpi, 3x), logical size 360x780 dp,
 * default font scale 1.0. Every screen/state is captured light +
 * dark at fontScale 1.0, plus fontScale 1.3 clipping variants.
 *
 * Goldens are generated on CI (`recordRoborazziDebug`) because the
 * local VM cannot run the Gradle daemon; they must be visually
 * reviewed before being committed as verify goldens.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w360dp-h780dp-xxhdpi")
class ScreenshotTest {

    @get:Rule
    val composeRule = createComposeRule()

    private fun capture(name: String, dark: Boolean, fontScale: Float, content: @Composable () -> Unit) {
        composeRule.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(density = 3.0f, fontScale = fontScale),
            ) {
                MakoaTheme(darkTheme = dark) { content() }
            }
        }
        composeRule.onRoot().captureRoboImage("screenshots/$name.png")
    }

    @Composable
    private fun shell(torState: TorState, browserState: BrowserState) {
        MakoaShell(
            torState = torState,
            browserState = browserState,
            addressText = "",
            onAddressChange = {},
            onSubmitAddress = {},
            onBack = {},
            onForward = {},
            onReload = {},
            onStop = {},
            onNewIdentity = {},
            onUserscriptProof = {},
            geckoSession = null,
        )
    }

    @Test
    fun shellTorStartingLight() = capture("shell_tor_starting_light", dark = false, fontScale = 1.0f) {
        shell(
            TorState.Starting(bootstrapPercent = 45, summary = "Loading relay descriptors"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorStartingDark() = capture("shell_tor_starting_dark", dark = true, fontScale = 1.0f) {
        shell(
            TorState.Starting(bootstrapPercent = 45, summary = "Loading relay descriptors"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorOnLight() = capture("shell_tor_on_light", dark = false, fontScale = 1.0f) {
        shell(
            TorState.On(socksPort = 9150),
            BrowserState(
                currentUrl = "https://duckduckgo.com/",
                canGoBack = true,
                extensionReady = true,
                contentScriptProofCount = 1,
                proxyPrefsVerified = true,
                detectedMedia = listOf(
                    DetectedMedia(
                        url = "https://cdn.example.com/master.m3u8",
                        kind = MediaKind.HLS,
                        mimeType = "application/vnd.apple.mpegurl",
                    ),
                ),
            ),
        )
    }

    @Test
    fun shellTorOnDark() = capture("shell_tor_on_dark", dark = true, fontScale = 1.0f) {
        shell(
            TorState.On(socksPort = 9150),
            BrowserState(
                currentUrl = "https://duckduckgo.com/",
                canGoBack = true,
                extensionReady = true,
                contentScriptProofCount = 1,
                proxyPrefsVerified = true,
            ),
        )
    }

    @Test
    fun shellTorErrorLight() = capture("shell_tor_error_light", dark = false, fontScale = 1.0f) {
        shell(
            TorState.Error("Bootstrap timed out after 120 seconds"),
            BrowserState(proxyPrefsVerified = true),
        )
    }

    @Test
    fun shellTorOnFontScale13Light() =
        capture("shell_tor_on_font13_light", dark = false, fontScale = 1.3f) {
            shell(
                TorState.On(socksPort = 9150),
                BrowserState(
                    currentUrl = "https://duckduckgo.com/",
                    extensionReady = true,
                    proxyPrefsVerified = true,
                ),
            )
        }

    @Test
    fun shellTorStartingFontScale13Dark() =
        capture("shell_tor_starting_font13_dark", dark = true, fontScale = 1.3f) {
            shell(
                TorState.Starting(bootstrapPercent = 45, summary = "Loading relay descriptors"),
                BrowserState(proxyPrefsVerified = true),
            )
        }

    @Test
    fun crashScreenLight() = capture("crash_light", dark = false, fontScale = 1.0f) {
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
        capture("crash_dark_font13", dark = true, fontScale = 1.3f) {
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
