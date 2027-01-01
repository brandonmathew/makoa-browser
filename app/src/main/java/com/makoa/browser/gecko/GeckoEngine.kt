@file:OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)

package com.makoa.browser.gecko

import android.annotation.SuppressLint
import android.content.Context
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaClassifier
import com.makoa.browser.media.MediaKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.WebExtension
import java.io.File

data class BrowserState(
    val currentUrl: String = "about:blank",
    val title: String = "",
    val progress: Int = 0,
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val detectedMedia: List<DetectedMedia> = emptyList(),
    val extensionReady: Boolean = false,
    val contentScriptProofCount: Int = 0,
    val userscriptProofReceived: Boolean = false,
    /** null = not checked yet; true/false = critical prefs read-back. */
    val proxyPrefsVerified: Boolean? = null,
    val lastError: String? = null,
)

/**
 * Owns the GeckoRuntime + single Phase 0 session.
 *
 * Fail-closed: [isTorReady] gates every top-level load. Until Tor
 * circuits are established, navigation requests are denied (except
 * about:blank), so a page can never load direct if Tor is down.
 */
class GeckoEngine(
    context: Context,
    private val isTorReady: () -> Boolean,
) {
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    lateinit var runtime: GeckoRuntime
        private set
    lateinit var session: GeckoSession
        private set

    private var nativePort: WebExtension.Port? = null
    private var started = false

    fun start() {
        if (started) return
        started = true

        // 1. Write proxy/hardening prefs before the runtime exists,
        //    so they apply before any possible load.
        val configFile = File(appContext.filesDir, "geckoview-config.yaml")
        configFile.writeText(GeckoPrefs.renderConfigYaml())

        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(configFile.absolutePath)
            .aboutConfigEnabled(false)
            .remoteDebuggingEnabled(false)
            .javaScriptEnabled(true)
            .loginAutofillEnabled(false)
            .build()
        runtime = GeckoRuntime.create(appContext, settings)

        // 2. Re-assert + verify critical proxy prefs (experimental
        //    API in GeckoView 162; see GeckoPrefs).
        assertAndVerifyProxyPrefs()

        // 3. Private-mode session: no history, isolated storage.
        session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(true)
                .useTrackingProtection(true)
                .allowJavascript(true)
                .build(),
        )
        session.navigationDelegate = navigationDelegate
        session.progressDelegate = progressDelegate
        session.contentDelegate = contentDelegate
        session.open(runtime)
        session.loadUri("about:blank")

        // 4. Built-in bridge extension (media sniffing, script proof).
        installBridgeExtension()
    }

    fun load(url: String) {
        if (!::session.isInitialized) return
        if (!isTorReady() && url != "about:blank") {
            _state.update { it.copy(lastError = "Blocked: Tor is not connected yet") }
            return
        }
        session.loadUri(url)
    }

    fun goBack() = if (::session.isInitialized) session.goBack() else Unit
    fun goForward() = if (::session.isInitialized) session.goForward() else Unit
    fun reload() = if (::session.isInitialized) session.reload() else Unit
    fun stop() = if (::session.isInitialized) session.stop() else Unit

    fun clearDetectedMedia() = _state.update { it.copy(detectedMedia = emptyList()) }

    /** Asks the bridge extension to prove dynamic script injection. */
    fun requestUserscriptProof() {
        val port = nativePort
        if (port == null) {
            _state.update { it.copy(lastError = "Bridge extension port not connected yet") }
            return
        }
        port.postMessage(JSONObject().put("type", "inject-proof"))
    }

    // Kotlin @OptIn below is the real opt-in; the AndroidX lint
    // detector does not recognize it for this Java marker annotation
    // and reports UnsafeOptInUsageError anyway (CI 2027-01-01).
    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalGeckoViewApi::class)
    private fun assertAndVerifyProxyPrefs() {
        val prefs = GeckoPrefs.prefs()
        val toSet = GeckoPrefs.criticalProxyPrefs.mapNotNull { key ->
            when (val value = prefs[key]) {
                is String -> GeckoPreferenceController.SetGeckoPreference.setStringPref(
                    key, value, GeckoPreferenceController.PREF_BRANCH_USER,
                )
                is Int -> GeckoPreferenceController.SetGeckoPreference.setIntPref(
                    key, value, GeckoPreferenceController.PREF_BRANCH_USER,
                )
                is Boolean -> GeckoPreferenceController.SetGeckoPreference.setBoolPref(
                    key, value, GeckoPreferenceController.PREF_BRANCH_USER,
                )
                else -> null
            }
        }
        GeckoPreferenceController.setGeckoPrefs(toSet).accept(
            {
                GeckoPreferenceController
                    .getGeckoPrefs(GeckoPrefs.criticalProxyPrefs)
                    .accept(
                        { readBack ->
                            val ok = readBack != null && readBack.all { pref ->
                                pref.getValue()?.toString() ==
                                    prefs[pref.pref]?.toString()
                            }
                            _state.update { it.copy(proxyPrefsVerified = ok) }
                        },
                        { _state.update { s -> s.copy(proxyPrefsVerified = false) } },
                    )
            },
            { _state.update { s -> s.copy(proxyPrefsVerified = false) } },
        )
    }

    private fun installBridgeExtension() {
        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) {
                        _state.update { it.copy(lastError = "Bridge extension failed to install") }
                        return@accept
                    }
                    extension.setMessageDelegate(messageDelegate, NATIVE_APP)
                    runtime.webExtensionController
                        .setAllowedInPrivateBrowsing(extension, true)
                    _state.update { it.copy(extensionReady = true) }
                },
                { error ->
                    _state.update {
                        it.copy(lastError = "Bridge extension error: ${error?.message}")
                    }
                },
            )
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender,
        ): GeckoResult<Any>? {
            val json = message as? JSONObject ?: return GeckoResult.fromValue(false)
            when (json.optString("type")) {
                "media-detected" -> onMediaDetected(json)
                "content-ready" -> _state.update {
                    it.copy(contentScriptProofCount = it.contentScriptProofCount + 1)
                }
                "userscript-proof" -> _state.update {
                    it.copy(userscriptProofReceived = true)
                }
            }
            return GeckoResult.fromValue(true)
        }

        override fun onConnect(port: WebExtension.Port) {
            nativePort = port
            port.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    val json = message as? JSONObject ?: return
                    when (json.optString("type")) {
                        "inject-proof-error" -> _state.update {
                            it.copy(
                                lastError = "Script injection proof failed: " +
                                    json.optString("error"),
                            )
                        }
                    }
                }

                override fun onDisconnect(port: WebExtension.Port) {
                    if (nativePort === port) nativePort = null
                }
            })
            port.postMessage(JSONObject().put("type", "ping"))
        }
    }

    private fun onMediaDetected(json: JSONObject) {
        val url = json.optString("url").takeIf { it.isNotEmpty() } ?: return
        val mimeType = json.optString("mimeType").takeIf { it.isNotEmpty() }
        val kind = MediaClassifier.classify(url, mimeType)
        if (kind == MediaKind.UNKNOWN) return
        val detected = DetectedMedia(
            url = url,
            kind = kind,
            mimeType = mimeType,
            contentLength = json.optLong("contentLength", -1L).takeIf { it >= 0 },
            pageUrl = json.optString("pageUrl").takeIf { it.isNotEmpty() },
        )
        _state.update { state ->
            if (state.detectedMedia.any { it.url == url }) {
                state
            } else {
                state.copy(detectedMedia = state.detectedMedia + detected)
            }
        }
    }

    private val navigationDelegate = object : GeckoSession.NavigationDelegate {
        override fun onLocationChange(
            session: GeckoSession,
            url: String?,
            perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
            hasUserGesture: Boolean,
        ) {
            if (url != null) {
                _state.update { it.copy(currentUrl = url) }
            }
        }

        override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
            _state.update { it.copy(canGoBack = canGoBack) }
        }

        override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
            _state.update { it.copy(canGoForward = canGoForward) }
        }

        override fun onLoadRequest(
            session: GeckoSession,
            request: GeckoSession.NavigationDelegate.LoadRequest,
        ): GeckoResult<AllowOrDeny> {
            // Fail closed: nothing loads until Tor circuits are up.
            val allowed = isTorReady() ||
                request.uri == "about:blank" ||
                request.uri.startsWith("about:")
            if (!allowed) {
                _state.update {
                    it.copy(lastError = "Blocked load until Tor is connected")
                }
            }
            return if (allowed) GeckoResult.allow() else GeckoResult.deny()
        }

        override fun onLoadError(
            session: GeckoSession,
            uri: String?,
            error: org.mozilla.geckoview.WebRequestError,
        ): GeckoResult<String>? {
            // Never surface the failing URL in UI/logs (redaction rule
            // applies to diagnostics; the address bar already shows
            // what the user typed).
            _state.update { it.copy(lastError = "Page failed to load (code ${error.code})") }
            return null
        }
    }

    private val progressDelegate = object : GeckoSession.ProgressDelegate {
        override fun onProgressChange(session: GeckoSession, progress: Int) {
            _state.update { it.copy(progress = progress) }
        }

        override fun onPageStop(session: GeckoSession, success: Boolean) {
            _state.update { it.copy(progress = 100) }
        }
    }

    private val contentDelegate = object : GeckoSession.ContentDelegate {
        override fun onTitleChange(session: GeckoSession, title: String?) {
            _state.update { it.copy(title = title.orEmpty()) }
        }

        override fun onCrash(session: GeckoSession) {
            _state.update { it.copy(lastError = "Page process crashed") }
        }
    }

    companion object {
        const val EXTENSION_URI = "resource://android/assets/extensions/makoa-bridge/"
        const val EXTENSION_ID = "makoa-bridge@makoa.browser"
        const val NATIVE_APP = "makoa"
    }
}
