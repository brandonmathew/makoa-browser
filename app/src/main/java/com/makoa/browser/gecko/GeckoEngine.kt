@file:OptIn(org.mozilla.geckoview.ExperimentalGeckoViewApi::class)

package com.makoa.browser.gecko

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.crash.Redactor
import com.makoa.browser.media.DetectedMedia
import com.makoa.browser.media.MediaClassifier
import com.makoa.browser.media.MediaAttribution
import com.makoa.browser.media.MediaKind
import com.makoa.browser.scraper.PageLink
import com.makoa.browser.scraper.PageSnapshot
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tabs.TabState
import com.makoa.browser.tabs.TabsState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.ContentBlocking
import org.mozilla.geckoview.ExperimentalGeckoViewApi
import org.mozilla.geckoview.GeckoPreferenceController
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.StorageController
import org.mozilla.geckoview.WebExtension
import java.io.File

data class BrowserState(
    val tabsState: TabsState = TabsState(),
    /** The user's global security level setting. */
    val securityLevel: SecurityLevel = SecurityLevel.STANDARD,
    /**
     * Scraper runs force Standard for their site, visibly: the
     * global setting is untouched, this flag makes the effective
     * level Standard while a crawl/dry-run/auto-detect is active.
     */
    val scraperStandardOverride: Boolean = false,
    /**
     * An enabled userscript matches the active tab: Standard is
     * required for that site, visibly (shell pill), while the
     * global level setting stays untouched.
     */
    val userscriptStandardOverride: Boolean = false,
    val extensionReady: Boolean = false,
    /** Bridge background connectNative port is connected. */
    val nativePortConnected: Boolean = false,
    val contentScriptProofCount: Int = 0,
    /** Wall-clock ms of last content-ready, null if never. */
    val lastContentReadyAtMs: Long? = null,
    /** Last page-collection path: executeScript/content-script. */
    val lastCollectPath: String? = null,
    /** Last native message type from bridge (heartbeat etc). */
    val lastNativeMessageType: String? = null,
    /** Accepted media detections since app start (diagnostics). */
    val mediaDetectionsTotal: Int = 0,
    /** Last page-collection failure, redacted (diagnostics). */
    val lastSnapshotError: String? = null,
    /** Last bridge-extension failure, redacted (diagnostics). */
    val lastExtensionError: String? = null,
    val userscriptProofReceived: Boolean = false,
    /** null = not checked yet; true/false = critical prefs read-back. */
    val proxyPrefsVerified: Boolean? = null,
    val lastError: String? = null,
) {
    val activeTab: TabState get() = tabsState.activeTab
    val effectiveSecurityLevel: SecurityLevel
        get() = if (scraperStandardOverride ||
            userscriptStandardOverride
        ) {
            SecurityLevel.STANDARD
        } else {
            securityLevel
        }
    // Convenience mirrors of the active tab (shell/diagnostics).
    val currentUrl: String get() = activeTab.url
    val title: String get() = activeTab.title
    val progress: Int get() = activeTab.progress
    val canGoBack: Boolean get() = activeTab.canGoBack
    val canGoForward: Boolean get() = activeTab.canGoForward
    val detectedMedia: List<DetectedMedia> get() = activeTab.detectedMedia
}

/**
 * Result of a bridge-extension page collection. Failures carry
 * the actual (redacted) error — v1.0.0 discarded it and the UI
 * guessed a cause, which hid the proven no-active-tab failure
 * on Brandon's S25 (2027-01-01).
 */
sealed interface SnapshotOutcome {
    data class Success(val snapshot: PageSnapshot) : SnapshotOutcome
    data class Failure(val error: String) : SnapshotOutcome
}

/**
 * Snapshot failures a single reload-and-retry can plausibly fix:
 * the page predates the extension/private-browsing allowance,
 * was loaded with JS off, or the extension tab registry had not
 * caught up. Pure, unit-tested.
 */
internal fun isRetryableSnapshotError(error: String): Boolean {
    val lower = error.lowercase()
    return lower.contains("no-active-tab") ||
        lower.contains("receiving end does not exist") ||
        lower.contains("could not establish connection") ||
        lower.contains("no matching message handler") ||
        lower.contains("timeout") ||
        lower.contains("native-port-not-connected") ||
        lower.contains("missing host permission") ||
        lower.contains("tab-not-loaded-yet")
}

/**
 * Owns the GeckoRuntime and all tab sessions.
 *
 * Fail-closed: [isTorReady] gates every top-level load. Until Tor
 * circuits are established and proxy prefs verified, navigation is
 * denied (about: exempt), so a page can never load direct.
 * All sessions are private-mode: no history, isolated storage.
 */
class GeckoEngine(
    context: Context,
    private val isTorReady: () -> Boolean,
    /** Page-initiated download (external response) -> download manager. */
    private val onExternalDownload: (
        url: String,
        fileName: String?,
        mimeType: String?,
        contentLength: Long,
    ) -> Unit = { _, _, _, _ -> },
) {
    /**
     * Userscript engine hooks, set by MakoaApp after construction
     * (avoids a constructor cycle). GM calls arrive ONLY here, on
     * the bridge background script's native port — content-script
     * native messages can never reach the GM handler, which is
     * the native half of the authentication boundary.
     */
    var onExtensionPortMessage: ((JSONObject) -> Unit)? = null
    var onExtensionPortConnected: (() -> Unit)? = null

    /** True when an enabled userscript matches [url]. */
    var userscriptMatcher: ((String) -> Boolean)? = null

    /** Active-tab URL changed (userscript override recompute). */
    var onActiveUrlChanged: ((String) -> Unit)? = null

    /** Injection failure reported by the bridge background. */
    var onUserscriptError: ((Long, String) -> Unit)? = null

    /** Sends a command to the bridge background script. */
    fun sendToExtension(message: JSONObject): Boolean {
        val port = nativePort ?: return false
        return runCatching { port.postMessage(message) }.isSuccess
    }

    val extensionPortConnected: Boolean get() = nativePort != null
    private val appContext = context.applicationContext

    private val _state = MutableStateFlow(BrowserState())
    val state: StateFlow<BrowserState> = _state.asStateFlow()

    lateinit var runtime: GeckoRuntime
        private set

    private val sessions = mutableMapOf<Long, GeckoSession>()
    private val snapshotRequests =
        mutableMapOf<String, CompletableDeferred<SnapshotOutcome>>()
    private var nativePort: WebExtension.Port? = null
    private var bridgeExtension: WebExtension? = null
    private var started = false

    /**
     * Loads requested before the bridge extension finished
     * installing + private-browsing allowance. A page loaded in
     * that window gets no content script (proven on device:
     * content-script pages stayed 0), so http loads queue here
     * and flush when the extension is ready — or when install
     * definitively fails, so browsing never deadlocks on it.
     */
    private val pendingLoads = mutableMapOf<Long, String>()

    /**
     * Storage context generation. Every session in one identity
     * shares contextId "makoa-identity-<gen>"; New Identity
     * bumps the generation so the fresh tab gets a brand-new
     * storage partition even if a clear misses something or an
     * old private session tears down asynchronously. Quota
     * state keyed on cookies/storage cannot ride across.
     */
    @Volatile private var identityGeneration = 0
    private var extensionInstallFailed = false

    fun sessionFor(tabId: Long): GeckoSession? = sessions[tabId]
    val activeSession: GeckoSession?
        get() = sessions[_state.value.tabsState.activeTabId]

    fun start(level: SecurityLevel = SecurityLevel.STANDARD) {
        if (started) return
        started = true
        _state.update { it.copy(securityLevel = level) }

        // Prefs before runtime creation, so they apply before loads.
        val configFile = File(appContext.filesDir, "geckoview-config.yaml")
        configFile.writeText(
            GeckoPrefs.renderConfigYaml(GeckoPrefs.prefs(level = level)),
        )

        val contentBlocking = ContentBlocking.Settings.Builder()
            .antiTracking(ContentBlocking.AntiTracking.STRICT)
            .cookieBehavior(
                ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            )
            .cookieBehaviorPrivateMode(
                ContentBlocking.CookieBehavior.ACCEPT_FIRST_PARTY_AND_ISOLATE_OTHERS,
            )
            .enhancedTrackingProtectionLevel(ContentBlocking.EtpLevel.STRICT)
            // Safe Browsing lookups leak browsing activity: off.
            .safeBrowsing(ContentBlocking.SafeBrowsing.NONE)
            .queryParameterStrippingEnabled(true)
            .queryParameterStrippingPrivateBrowsingEnabled(true)
            .cookiePurging(true)
            .build()

        val settings = GeckoRuntimeSettings.Builder()
            .configFilePath(configFile.absolutePath)
            .aboutConfigEnabled(false)
            .remoteDebuggingEnabled(false)
            .javaScriptEnabled(true) // per-session/level policy gates JS
            .webFontsEnabled(level.downloadableFonts)
            .loginAutofillEnabled(false)
            .globalPrivacyControlEnabled(true)
            .fissionEnabled(true)
            .locales(arrayOf("en-US"))
            .contentBlocking(contentBlocking)
            .build()
        runtime = GeckoRuntime.create(appContext, settings)

        assertAndVerifyPrefs(GeckoPrefs.criticalProxyPrefs, level) { ok ->
            _state.update { it.copy(proxyPrefsVerified = ok) }
        }

        // Extension first: its install + private-browsing
        // allowance must land before any page can load without
        // a content script. loadInTab also gates on readiness.
        installBridgeExtension()
        openSessionFor(_state.value.tabsState.activeTabId)
        setActiveSession(_state.value.tabsState.activeTabId)
    }

    // --- Tabs -------------------------------------------------------

    fun newTab(url: String? = null) {
        _state.update { it.copy(tabsState = it.tabsState.newTab(url ?: "about:blank")) }
        val tab = _state.value.activeTab
        openSessionFor(tab.id)
        setActiveSession(tab.id)
        if (url != null) loadInTab(tab.id, url)
    }

    /** GM_openInTab with active=false: tab opens behind current. */
    fun newBackgroundTab(url: String): Long {
        val before = _state.value.tabsState
        _state.update {
            it.copy(tabsState = it.tabsState.newBackgroundTab(url))
        }
        val tab = _state.value.tabsState.tabs.last()
        check(tab.id != before.activeTabId || before.tabs.size == 1)
        openSessionFor(tab.id)
        setActiveSession(_state.value.tabsState.activeTabId)
        loadInTab(tab.id, url)
        return tab.id
    }

    fun selectTab(id: Long) {
        if (sessions[id] == null) openSessionFor(id)
        _state.update { it.copy(tabsState = it.tabsState.selectTab(id)) }
        setActiveSession(id)
    }

    fun closeTab(id: Long) {
        pendingLoads.remove(id)
        sessions.remove(id)?.let { session ->
            notifyTabActive(session, false)
            runCatching { session.stop() }
            runCatching { session.close() }
        }
        _state.update { it.copy(tabsState = it.tabsState.closeTab(id)) }
        val active = _state.value.activeTab
        if (sessions[active.id] == null) openSessionFor(active.id)
        setActiveSession(active.id)
    }

    private fun setActiveSession(activeId: Long) {
        sessions.forEach { (id, session) ->
            runCatching { session.setActive(id == activeId) }
            // GeckoView extension tab registry is separate from
            // session activity: without setTabActive the bridge
            // background sees NO active tab (tabs.query active
            // returns empty) — proven on Brandon's S25
            // 2027-01-01 ("no-active-tab", content pages 0).
            // API verified in GeckoView 162 sources:
            // WebExtensionController.setTabActive(session, active).
            notifyTabActive(session, id == activeId)
        }
    }

    private fun notifyTabActive(session: GeckoSession, active: Boolean) {
        if (!::runtime.isInitialized) return
        runCatching {
            runtime.webExtensionController.setTabActive(session, active)
        }.onFailure { error ->
            recordExtensionError(
                "setTabActive failed: ${error.message}",
            )
        }
    }

    private fun openSessionFor(tabId: Long): GeckoSession {
        sessions[tabId]?.let { return it }
        val level = _state.value.effectiveSecurityLevel
        val session = GeckoSession(
            GeckoSessionSettings.Builder()
                .usePrivateMode(true)
                .contextId("makoa-identity-$identityGeneration")
                .useTrackingProtection(true)
                .allowJavascript(level != SecurityLevel.SAFEST)
                .suspendMediaWhenInactive(true)
                .build(),
        )
        session.navigationDelegate = navigationDelegate(tabId)
        session.progressDelegate = progressDelegate(tabId)
        session.contentDelegate = contentDelegate(tabId)
        session.permissionDelegate = permissionDelegate
        sessions[tabId] = session
        if (::runtime.isInitialized) {
            session.open(runtime)
            registerSessionMessageDelegate(session)
            notifyTabActive(
                session,
                tabId == _state.value.tabsState.activeTabId,
            )
            session.loadUri("about:blank")
        }
        return session
    }

    // --- Navigation -------------------------------------------------

    fun load(url: String) = loadInTab(_state.value.tabsState.activeTabId, url)

    fun loadInTab(tabId: Long, url: String) {
        val session = sessions[tabId] ?: openSessionFor(tabId)
        if (!isLoadableScheme(url)) {
            updateTab(tabId) {
                it.copy(
                    lastError = "Blocked: only http/https pages load " +
                        "in Makoa (no external-app handoff)",
                )
            }
            return
        }
        if (!isTorReady() && url != "about:blank") {
            updateTab(tabId) {
                it.copy(lastError = "Blocked: Tor is not connected yet")
            }
            return
        }
        // Gate on bridge-extension readiness (install + private
        // browsing allowance): a page loaded before that lands
        // gets no content script — no media scan, no scraper
        // collection — for its whole lifetime. Queue the load;
        // it flushes on ready, or on definitive install failure
        // so browsing never deadlocks on the extension.
        if (url != "about:blank" &&
            !_state.value.extensionReady &&
            !extensionInstallFailed
        ) {
            pendingLoads[tabId] = url
            updateTab(tabId) {
                it.copy(
                    lastError = "Waiting for bridge extension " +
                        "before loading…",
                )
            }
            return
        }
        // Per-load JS policy for direct loads (extension blocks
        // script requests for link-click navigations at Safer).
        // A userscript-matched site requires Standard: JS stays on
        // for that load, visibly, global level untouched.
        val scriptSite = userscriptMatcher?.invoke(url) == true
        session.settings.allowJavascript = scriptSite ||
            _state.value.effectiveSecurityLevel.javascriptAllowed(url)
        session.loadUri(url)
    }

    // Reload/history navigation is gated too: whether Gecko
    // fires onLoadRequest for it is device-unproven, so do not
    // rely on the delegate alone (Phase 5 audit).
    fun goBack() {
        if (isTorReady()) activeSession?.goBack()
    }

    fun goForward() {
        if (isTorReady()) activeSession?.goForward()
    }

    fun reload() {
        if (isTorReady()) activeSession?.reload()
    }
    fun stop() = activeSession?.stop() ?: Unit

    fun setDesktopMode(enabled: Boolean) {
        val tab = _state.value.activeTab
        val session = activeSession ?: return
        session.settings.userAgentMode = if (enabled) {
            GeckoSessionSettings.USER_AGENT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.USER_AGENT_MODE_MOBILE
        }
        session.settings.viewportMode = if (enabled) {
            GeckoSessionSettings.VIEWPORT_MODE_DESKTOP
        } else {
            GeckoSessionSettings.VIEWPORT_MODE_MOBILE
        }
        updateTab(tab.id) { it.copy(desktopMode = enabled) }
        if (tab.url != "about:blank" && isTorReady()) session.reload()
    }

    // --- Find in page -----------------------------------------------

    fun findInPage(query: String, forward: Boolean = true) {
        val tab = _state.value.activeTab
        val session = activeSession ?: return
        if (query.isEmpty()) {
            session.finder.clear()
            updateTab(tab.id) {
                it.copy(findCurrent = 0, findTotal = 0, findFound = null)
            }
            return
        }
        // Flag constants verified in the 162 AAR via javap:
        // FINDER_FIND_FORWARD=0, FINDER_FIND_BACKWARDS=1.
        val flags = if (forward) {
            GeckoSession.FINDER_FIND_FORWARD
        } else {
            GeckoSession.FINDER_FIND_BACKWARDS
        }
        session.finder.find(query, flags).accept(
            { result ->
                if (result != null) {
                    updateTab(tab.id) {
                        it.copy(
                            findCurrent = result.current,
                            findTotal = result.total,
                            findFound = result.found,
                        )
                    }
                }
            },
            { /* find failures are non-fatal UI state */ },
        )
    }

    fun clearFind() {
        val tab = _state.value.activeTab
        activeSession?.finder?.clear()
        updateTab(tab.id) {
            it.copy(findCurrent = 0, findTotal = 0, findFound = null)
        }
    }

    // --- Security level ---------------------------------------------

    fun setSecurityLevel(level: SecurityLevel) {
        _state.update { it.copy(securityLevel = level) }
        applyEffectiveSecurityLevel()
    }

    /**
     * Scraper Standard override: while active, the effective level
     * is Standard (JS on) for the crawl, whatever the global
     * setting is. The shell shows this; the global setting itself
     * is never changed silently.
     */
    fun setScraperStandardOverride(enabled: Boolean) {
        _state.update { it.copy(scraperStandardOverride = enabled) }
        applyEffectiveSecurityLevel()
    }

    /**
     * Userscript Standard override for the active tab. Same rule
     * as the scraper override: effective level becomes Standard,
     * shell pill shows it, global setting never changes silently.
     */
    fun setUserscriptStandardOverride(enabled: Boolean) {
        if (_state.value.userscriptStandardOverride == enabled) return
        _state.update { it.copy(userscriptStandardOverride = enabled) }
        applyEffectiveSecurityLevel()
    }

    private fun applyEffectiveSecurityLevel() {
        if (!::runtime.isInitialized) return
        val level = _state.value.effectiveSecurityLevel
        assertAndVerifyPrefs(GeckoPrefs.securityLevelPrefs, level) { /* best effort */ }
        sessions.values.forEach { session ->
            session.settings.allowJavascript = level != SecurityLevel.SAFEST
        }
        sendPolicyToExtension(level)
    }

    /**
     * Asks the bridge extension to collect links/media from the
     * active tab (real querySelectorAll when selectors are given).
     * Failures carry the actual error (never discarded): callers
     * decide retry vs report, and the error is recorded in
     * diagnostics + the redacted log.
     */
    suspend fun collectActivePageResult(
        itemSelector: String = "",
        mediaSelector: String = "",
        timeoutMs: Long = 10_000,
    ): SnapshotOutcome {
        val port = nativePort
            ?: return snapshotFailure("native-port-not-connected")
        val requestId = "snap-${System.nanoTime()}"
        val deferred = CompletableDeferred<SnapshotOutcome>()
        synchronized(snapshotRequests) {
            snapshotRequests[requestId] = deferred
        }
        val sent = runCatching {
            port.postMessage(
                JSONObject()
                    .put("type", "collect-page")
                    .put("requestId", requestId)
                    .put("itemSelector", itemSelector)
                    .put("mediaSelector", mediaSelector)
                    // Belt-and-braces tab lookup: if the
                    // extension registry has no active tab, the
                    // background matches this URL among all tabs.
                    .put("activeUrl", _state.value.activeTab.url),
            )
        }.isSuccess
        if (!sent) {
            synchronized(snapshotRequests) {
                snapshotRequests.remove(requestId)
            }
            return snapshotFailure("native-port-post-failed")
        }
        val result = withTimeoutOrNull(timeoutMs) { deferred.await() }
        synchronized(snapshotRequests) { snapshotRequests.remove(requestId) }
        return result ?: snapshotFailure("timeout")
    }

    suspend fun collectActivePage(
        itemSelector: String = "",
        mediaSelector: String = "",
        timeoutMs: Long = 10_000,
    ): PageSnapshot? =
        (collectActivePageResult(itemSelector, mediaSelector, timeoutMs)
            as? SnapshotOutcome.Success)?.snapshot

    private fun snapshotFailure(error: String): SnapshotOutcome.Failure {
        val safe = Redactor.redact(error)
        _state.update { it.copy(lastSnapshotError = safe) }
        CrashLog.logError(appContext, "extension", "page-snapshot: $safe")
        return SnapshotOutcome.Failure(safe)
    }

    /**
     * Reloads the active tab (JS forced on: callers use this
     * under the visible Standard override) and waits for load
     * to finish. Used by auto-detect when the current page
     * predates the extension or was loaded with JS off.
     */
    suspend fun reloadActiveTabAndWait(timeoutMs: Long = 30_000): Boolean {
        val session = activeSession ?: return false
        if (!isTorReady()) return false
        val url = _state.value.activeTab.url
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            return false
        }
        session.settings.allowJavascript = true
        session.reload()
        delay(500)
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val tab = _state.value.activeTab
            if (!tab.isLoading && tab.progress >= 100) return true
            delay(250)
        }
        return false
    }

    private fun onPageSnapshot(json: JSONObject) {
        val requestId = json.optString("requestId")
        val deferred = synchronized(snapshotRequests) {
            snapshotRequests.remove(requestId)
        } ?: return
        if (json.optString("type") == "page-snapshot-error") {
            // Propagate the background's actual error (v1.0.0
            // discarded it, hiding the no-active-tab cause).
            deferred.complete(
                snapshotFailure(
                    json.optString("error").ifEmpty { "unknown" },
                ),
            )
            return
        }
        val links = mutableListOf<PageLink>()
        val linksJson = json.optJSONArray("links") ?: JSONArray()
        for (i in 0 until linksJson.length()) {
            val entry = linksJson.optJSONObject(i) ?: continue
            val url = entry.optString("url")
            if (url.isEmpty()) continue
            links += PageLink(
                url = url,
                text = entry.optString("text"),
                rel = entry.optString("rel"),
                className = entry.optString("className"),
                elementId = entry.optString("elementId"),
            )
        }
        val media = mutableListOf<String>()
        val mediaJson = json.optJSONArray("mediaUrls") ?: JSONArray()
        for (i in 0 until mediaJson.length()) {
            mediaJson.optString(i).takeIf { it.isNotEmpty() }
                ?.let { media += it }
        }
        val selectorMedia = mutableListOf<String>()
        val selectorJson = json.optJSONArray("selectorMediaUrls")
            ?: JSONArray()
        for (i in 0 until selectorJson.length()) {
            selectorJson.optString(i).takeIf { it.isNotEmpty() }
                ?.let { selectorMedia += it }
        }
        _state.update {
            it.copy(
                lastCollectPath = json.optString("collectPath")
                    .ifEmpty { "content-script" },
                lastSnapshotError = null,
            )
        }
        deferred.complete(
            SnapshotOutcome.Success(
                PageSnapshot(
                    url = json.optString("url"),
                    title = json.optString("title"),
                    links = links,
                    mediaUrls = media,
                    selectorMediaUrls = selectorMedia,
                ),
            ),
        )
    }

    /** Match regexes of enabled userscripts, for the extension's
     *  script-policy exemption on script sites. Set by the
     *  userscript engine; empty means no exemption. */
    var userscriptOverrideRegexes: List<String> = emptyList()

    fun resendSecurityPolicy() =
        sendPolicyToExtension(_state.value.effectiveSecurityLevel)

    private fun sendPolicyToExtension(level: SecurityLevel) {
        nativePort?.postMessage(
            JSONObject()
                .put("type", "security-policy")
                // Global level, not effective: the extension
                // exempts script/scraper sites itself via the
                // override regexes + its script registry, so other
                // sites keep the user's chosen level.
                .put("level", _state.value.securityLevel.id)
                .put(
                    "mediaTapToPlay",
                    _state.value.securityLevel.mediaTapToPlay,
                )
                .put(
                    "standardOverrideRegexes",
                    JSONArray(userscriptOverrideRegexes),
                )
                .put(
                    "scraperOverride",
                    _state.value.scraperStandardOverride,
                ),
        )
    }

    // --- New identity -------------------------------------------------

    /**
     * Tor Browser New Identity equivalent, storage side:
     * close ALL tabs first (a live page rewrites cookies/
     * storage on unload/interval and open sessions
     * re-accumulate cleared data — StorageController docs),
     * bump the storage-context generation, clear EVERYTHING
     * (ClearFlags.ALL: cookies, DOM storage/IndexedDB, caches
     * incl. ETag validators, auth sessions, permissions, site
     * settings, HSTS/EME via SITE_DATA mapping), clear the old
     * session context explicitly, then one fresh tab.
     * SITE_DATA alone excluded AUTH_SESSIONS (proven gap).
     * Caller (TorController) gates loads and does NEWNYM.
     */
    fun clearSiteDataAndResetTabs(onDone: () -> Unit = {}) {
        pendingLoads.clear()
        val oldContext = "makoa-identity-$identityGeneration"
        sessions.values.forEach { session ->
            notifyTabActive(session, false)
            runCatching { session.stop() }
            runCatching { session.purgeHistory() }
            runCatching { session.close() }
        }
        sessions.clear()
        identityGeneration++
        _state.update {
            it.copy(
                tabsState = it.tabsState.resetAll(),
                contentScriptProofCount = 0,
                userscriptProofReceived = false,
                lastError = null,
            )
        }
        CrashLog.logError(
            appContext, "identity",
            "tabs closed; storage context $oldContext -> " +
                "makoa-identity-$identityGeneration; clearing ALL",
        )
        val finish = {
            openSessionFor(_state.value.activeTab.id)
            setActiveSession(_state.value.activeTab.id)
            CrashLog.logError(
                appContext, "identity",
                "storage cleared; fresh tab in new context",
            )
            onDone()
        }
        if (::runtime.isInitialized) {
            // Let closed sessions finish tearing down before
            // clearing, so nothing resurrects into the new
            // context. Loads are gated by TorController meanwhile.
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching {
                    runtime.storageController
                        .clearDataForSessionContext(oldContext)
                }
                runtime.storageController
                    .clearData(StorageController.ClearFlags.ALL)
                    .accept({ finish() }, { error ->
                        CrashLog.logError(
                            appContext, "identity",
                            "clearData ALL failed: " +
                                (error?.javaClass?.simpleName
                                    ?: "unknown"),
                        )
                        finish()
                    })
            }, 500)
        } else {
            finish()
        }
    }

    fun clearDetectedMedia() {
        val tab = _state.value.activeTab
        updateTab(tab.id) { it.copy(detectedMedia = emptyList()) }
    }

    fun requestUserscriptProof() {
        val port = nativePort
        if (port == null) {
            _state.update { it.copy(lastError = "Bridge extension port not connected yet") }
            return
        }
        port.postMessage(
            JSONObject()
                .put("type", "inject-proof")
                .put("activeUrl", _state.value.activeTab.url),
        )
    }

    /** Records an extension failure in state + redacted log. */
    private fun recordExtensionError(message: String) {
        val safe = Redactor.redact(message)
        _state.update {
            it.copy(lastExtensionError = safe, lastError = safe)
        }
        CrashLog.logError(appContext, "extension", safe)
    }

    /** Flushes loads queued behind extension readiness. */
    private fun flushPendingLoads() {
        if (pendingLoads.isEmpty()) return
        val queued = pendingLoads.toMap()
        pendingLoads.clear()
        queued.forEach { (tabId, url) ->
            if (sessions.containsKey(tabId)) loadInTab(tabId, url)
        }
    }

    private fun updateTab(id: Long, transform: (TabState) -> TabState) {
        _state.update { it.copy(tabsState = it.tabsState.updateTab(id, transform)) }
    }

    // --- Prefs assert/verify ------------------------------------------

    @SuppressLint("UnsafeOptInUsageError")
    @OptIn(ExperimentalGeckoViewApi::class)
    private fun assertAndVerifyPrefs(
        keys: List<String>,
        level: SecurityLevel,
        onVerified: (Boolean) -> Unit,
    ) {
        val prefs = GeckoPrefs.prefs(level = level)
        val toSet = keys.mapNotNull { key ->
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
                GeckoPreferenceController.getGeckoPrefs(keys).accept(
                    { readBack ->
                        // Size check: an empty/partial readback
                        // must not vacuously verify (Phase 5 audit).
                        val ok = readBack != null &&
                            readBack.size == keys.size &&
                            readBack.all { pref ->
                            pref.getValue()?.toString() == prefs[pref.pref]?.toString()
                        }
                        onVerified(ok)
                    },
                    { onVerified(false) },
                )
            },
            { onVerified(false) },
        )
    }

    // --- Bridge extension ---------------------------------------------

    private fun installBridgeExtension() {
        // Deadlock guard for the load gate: if install/allowance
        // never resolves, release queued loads and say so.
        android.os.Handler(android.os.Looper.getMainLooper())
            .postDelayed({
                if (!_state.value.extensionReady &&
                    !extensionInstallFailed
                ) {
                    extensionInstallFailed = true
                    recordExtensionError(
                        "Bridge extension not ready after 20s; " +
                            "loads released without it",
                    )
                    flushPendingLoads()
                }
            }, 20_000)
        runtime.webExtensionController
            .ensureBuiltIn(EXTENSION_URI, EXTENSION_ID)
            .accept(
                { extension ->
                    if (extension == null) {
                        extensionInstallFailed = true
                        recordExtensionError(
                            "Bridge extension failed to install",
                        )
                        flushPendingLoads()
                        return@accept
                    }
                    bridgeExtension = extension
                    extension.setMessageDelegate(messageDelegate, NATIVE_APP)
                    // Content-script native messages are dispatched
                    // to the SESSION-level delegate, not the
                    // extension-level one (Mozilla GeckoView docs:
                    // "To receive messages from the background
                    // script, call setMessageDelegate on the
                    // WebExtension object. SessionController.
                    // setMessageDelegate allows the app to receive
                    // messages from content scripts."). v1.0.0/1.0.1
                    // registered only the extension-level delegate,
                    // so content-ready and page-snapshot replies
                    // from content.js were dispatched to a session
                    // messenger with no delegate and lost: device
                    // proof content-script pages 0, collect timeout
                    // with no error, while background native
                    // messaging (media fallback) worked.
                    sessions.values.forEach { session ->
                        registerSessionMessageDelegate(session)
                    }
                    // AWAIT the private-browsing allowance before
                    // declaring ready: all sessions are private,
                    // and v1.0.0 ignored this result — content
                    // scripts never ran (device proof:
                    // content-script pages 0). extensionReady
                    // gates page loads, so readiness must mean
                    // the allowance actually landed.
                    runtime.webExtensionController
                        .setAllowedInPrivateBrowsing(extension, true)
                        .accept(
                            {
                                _state.update {
                                    it.copy(extensionReady = true)
                                }
                                // Re-assert tab activity now the
                                // extension exists.
                                setActiveSession(
                                    _state.value.tabsState.activeTabId,
                                )
                                flushPendingLoads()
                            },
                            { error ->
                                extensionInstallFailed = true
                                recordExtensionError(
                                    "Bridge extension private-" +
                                        "browsing allowance failed: " +
                                        "${error?.message}",
                                )
                                flushPendingLoads()
                            },
                        )
                },
                { error ->
                    extensionInstallFailed = true
                    recordExtensionError(
                        "Bridge extension error: ${error?.message}",
                    )
                    flushPendingLoads()
                },
            )
    }

    private fun registerSessionMessageDelegate(session: GeckoSession) {
        val extension = bridgeExtension ?: return
        runCatching {
            session.webExtensionController.setMessageDelegate(
                extension, messageDelegate, NATIVE_APP,
            )
        }.onFailure { error ->
            recordExtensionError(
                "Session message delegate failed: ${error.message}",
            )
        }
    }

    private val messageDelegate = object : WebExtension.MessageDelegate {
        override fun onMessage(
            nativeApp: String,
            message: Any,
            sender: WebExtension.MessageSender,
        ): GeckoResult<Any>? {
            val json = message as? JSONObject ?: return GeckoResult.fromValue(false)
            _state.update {
                it.copy(lastNativeMessageType = json.optString("type"))
            }
            when (json.optString("type")) {
                "media-detected" -> onMediaDetected(json, sender)
                "media-headers" -> onMediaHeaders(json)
                "content-ready" -> _state.update {
                    it.copy(
                        contentScriptProofCount =
                            it.contentScriptProofCount + 1,
                        lastContentReadyAtMs =
                            System.currentTimeMillis(),
                    )
                }
                "userscript-proof" -> _state.update {
                    it.copy(userscriptProofReceived = true)
                }
                "page-snapshot", "page-snapshot-error" -> onPageSnapshot(json)
                // GM calls from a content script are never honored:
                // only the background port may assert script
                // identity. Dropping them here is the point.
                "gm-call", "gm-abort" -> Unit
                "userscript-error" -> onUserscriptError?.invoke(
                    json.optLong("scriptId", -1L),
                    json.optString("message"),
                )
                "extension-error" -> recordExtensionError(
                    json.optString("message")
                        .ifEmpty { "unknown extension error" },
                )
            }
            return GeckoResult.fromValue(true)
        }

        override fun onConnect(port: WebExtension.Port) {
            nativePort = port
            _state.update { it.copy(nativePortConnected = true) }
            port.setDelegate(object : WebExtension.PortDelegate {
                override fun onPortMessage(message: Any, port: WebExtension.Port) {
                    val json = message as? JSONObject ?: return
                    _state.update {
                        it.copy(
                            lastNativeMessageType =
                                json.optString("type"),
                        )
                    }
                    when (json.optString("type")) {
                        "inject-proof-error" -> recordExtensionError(
                            "Script injection proof failed: " +
                                json.optString("error"),
                        )
                        // GM calls and script console/menu traffic:
                        // only ever accepted on this background port.
                        "gm-call", "gm-abort" ->
                            onExtensionPortMessage?.invoke(json)
                    }
                }

                override fun onDisconnect(port: WebExtension.Port) {
                    if (nativePort === port) {
                        nativePort = null
                        _state.update {
                            it.copy(nativePortConnected = false)
                        }
                        CrashLog.logError(
                            appContext,
                            "extension",
                            "native port disconnected",
                        )
                    }
                }
            })
            port.postMessage(JSONObject().put("type", "ping"))
            sendPolicyToExtension(_state.value.effectiveSecurityLevel)
            onExtensionPortConnected?.invoke()
        }
    }

    /**
     * Cookie/Referer the page's own media request carried,
     * captured by the background script and sent directly to
     * native (never relayed through the content script).
     * In-memory only, keyed by media URL; attached to the
     * detection so a specified download can present the same
     * session. Never logged or persisted.
     */
    private val capturedMediaHeaders = mutableMapOf<String, String>()

    private fun onMediaHeaders(json: JSONObject) {
        val url = json.optString("url").takeIf { it.isNotEmpty() } ?: return
        val cookie = json.optString("cookie").takeIf { it.isNotEmpty() }
            ?: return
        synchronized(capturedMediaHeaders) {
            if (capturedMediaHeaders.size > 200) {
                capturedMediaHeaders.clear()
            }
            capturedMediaHeaders[url] = cookie
        }
        // Attach to an already-listed detection of the same URL.
        _state.value.tabsState.tabs.forEach { tab ->
            if (tab.detectedMedia.any { it.url == url && it.cookieHeader == null }) {
                updateTab(tab.id) { current ->
                    current.copy(
                        detectedMedia = current.detectedMedia.map {
                            if (it.url == url) {
                                it.copy(cookieHeader = cookie)
                            } else {
                                it
                            }
                        },
                    )
                }
            }
        }
    }

    private fun onMediaDetected(
        json: JSONObject,
        sender: WebExtension.MessageSender,
    ) {
        val url = json.optString("url").takeIf { it.isNotEmpty() } ?: return
        val mimeType = json.optString("mimeType").takeIf { it.isNotEmpty() }
        val kindHint = json.optString("kindHint").takeIf { it.isNotEmpty() }
        var kind = MediaClassifier.classify(url, mimeType)
        if (kind == MediaKind.UNKNOWN) {
            kind = when (kindHint) {
                // MSE blob player: listed so the user knows a stream
                // is playing; not itself downloadable.
                "mse-blob", "video" -> MediaKind.VIDEO_FILE
                "audio" -> MediaKind.AUDIO_FILE
                "img" -> MediaKind.IMAGE
                "track" -> MediaKind.SUBTITLE
                else -> return
            }
        }
        val pageUrl = json.optString("pageUrl").takeIf { it.isNotEmpty() }
        // Exact attribution when the message came from (or was
        // relayed through) a tab's content script: sender.session
        // is that tab's GeckoSession. Fallback: page URL, then
        // active tab (JS-off pages with no content script).
        val sessionTabId = sender.session?.let { session ->
            sessions.entries.firstOrNull { it.value === session }?.key
        }
        val tabId = MediaAttribution.resolveTabId(
            sessionTabId = sessionTabId,
            pageUrl = pageUrl,
            tabs = _state.value.tabsState.tabs.map { it.id to it.url },
            activeTabId = _state.value.tabsState.activeTabId,
        ) ?: return // Unattributable: drop, never guess a tab.
        val detected = DetectedMedia(
            url = url,
            kind = kind,
            mimeType = mimeType,
            contentLength = json.optLong("contentLength", -1L).takeIf { it >= 0 },
            pageUrl = pageUrl,
            pageTitle = json.optString("pageTitle").takeIf { it.isNotEmpty() }
                ?: _state.value.tabsState.tabs
                    .firstOrNull { it.id == tabId }?.title
                    ?.takeIf { it.isNotEmpty() },
            source = json.optString("source").takeIf { it.isNotEmpty() }
                ?: "webRequest",
            cookieHeader = synchronized(capturedMediaHeaders) {
                capturedMediaHeaders[url]
            },
        )
        _state.update {
            it.copy(mediaDetectionsTotal = it.mediaDetectionsTotal + 1)
        }
        updateTab(tabId) { tab ->
            tab.copy(
                detectedMedia = MediaAttribution.merge(tab.detectedMedia, detected),
            )
        }
    }

    // --- Delegates ------------------------------------------------------

    /** Deny-by-default: geo, notifications, storage, XR, autoplay,
     *  EME, tracking, local network/device, camera/mic. */
    private val permissionDelegate = object : GeckoSession.PermissionDelegate {
        override fun onContentPermissionRequest(
            session: GeckoSession,
            perm: GeckoSession.PermissionDelegate.ContentPermission,
        ): GeckoResult<Int> =
            GeckoResult.fromValue(
                GeckoSession.PermissionDelegate.ContentPermission.VALUE_DENY,
            )

        override fun onMediaPermissionRequest(
            session: GeckoSession,
            uri: String,
            video: Array<GeckoSession.PermissionDelegate.MediaSource>?,
            audio: Array<GeckoSession.PermissionDelegate.MediaSource>?,
            callback: GeckoSession.PermissionDelegate.MediaCallback,
        ) {
            callback.reject()
        }

        override fun onAndroidPermissionsRequest(
            session: GeckoSession,
            permissions: Array<String>?,
            callback: GeckoSession.PermissionDelegate.Callback,
        ) {
            callback.reject()
        }
    }

    private fun navigationDelegate(tabId: Long) =
        object : GeckoSession.NavigationDelegate {
            override fun onLocationChange(
                session: GeckoSession,
                url: String?,
                perms: List<GeckoSession.PermissionDelegate.ContentPermission>,
                hasUserGesture: Boolean,
            ) {
                if (url != null) {
                    if (tabId == _state.value.tabsState.activeTabId) {
                        onActiveUrlChanged?.invoke(url)
                    }
                    updateTab(tabId) {
                        // New page: stale media/find state does not carry.
                        if (it.url != url) {
                            it.copy(
                                url = url,
                                detectedMedia = emptyList(),
                                findCurrent = 0,
                                findTotal = 0,
                                findFound = null,
                                lastError = null,
                            )
                        } else {
                            it.copy(url = url)
                        }
                    }
                }
            }

            override fun onCanGoBack(session: GeckoSession, canGoBack: Boolean) {
                updateTab(tabId) { it.copy(canGoBack = canGoBack) }
            }

            override fun onCanGoForward(session: GeckoSession, canGoForward: Boolean) {
                updateTab(tabId) { it.copy(canGoForward = canGoForward) }
            }

            override fun onLoadRequest(
                session: GeckoSession,
                request: GeckoSession.NavigationDelegate.LoadRequest,
            ): GeckoResult<AllowOrDeny> {
                val allowed = isLoadableScheme(request.uri) &&
                    (isTorReady() || request.uri == "about:blank")
                if (!allowed) {
                    updateTab(tabId) {
                        it.copy(
                            lastError = if (isLoadableScheme(request.uri)) {
                                "Blocked load until Tor is connected"
                            } else {
                                "Blocked: only http/https pages load " +
                                    "in Makoa"
                            },
                        )
                    }
                }
                return if (allowed) GeckoResult.allow() else GeckoResult.deny()
            }

            override fun onNewSession(
                session: GeckoSession,
                uri: String,
            ): GeckoResult<GeckoSession>? {
                if (!isTorReady() || !isLoadableScheme(uri)) {
                    return null // deny: fail closed
                }
                // Window-open becomes a new Makoa tab.
                _state.update {
                    it.copy(tabsState = it.tabsState.newTab(uri))
                }
                val tab = _state.value.activeTab
                val newSession = openSessionFor(tab.id)
                setActiveSession(tab.id)
                return GeckoResult.fromValue(newSession)
            }

            override fun onLoadError(
                session: GeckoSession,
                uri: String?,
                error: org.mozilla.geckoview.WebRequestError,
            ): GeckoResult<String>? {
                updateTab(tabId) {
                    it.copy(
                        progress = 100,
                        lastError = "Page failed to load (code ${error.code})",
                    )
                }
                return null
            }
        }

    private fun progressDelegate(tabId: Long) =
        object : GeckoSession.ProgressDelegate {
            override fun onProgressChange(session: GeckoSession, progress: Int) {
                updateTab(tabId) { it.copy(progress = progress) }
            }

            override fun onPageStop(session: GeckoSession, success: Boolean) {
                updateTab(tabId) { it.copy(progress = 100) }
            }
        }

    private fun contentDelegate(tabId: Long) =
        object : GeckoSession.ContentDelegate {
            override fun onTitleChange(session: GeckoSession, title: String?) {
                updateTab(tabId) { it.copy(title = title.orEmpty()) }
            }

            override fun onCrash(session: GeckoSession) {
                updateTab(tabId) {
                    it.copy(progress = 100, lastError = "Page process crashed")
                }
            }

            override fun onCloseRequest(session: GeckoSession) {
                closeTab(tabId)
            }

            override fun onExternalResponse(
                session: GeckoSession,
                response: org.mozilla.geckoview.WebResponse,
            ) {
                // Page-initiated download: hand the URL to the
                // download manager, which re-fetches over Tor
                // SOCKS (fail-closed, resumable). The Gecko body
                // stream is closed unused; one-time URLs may
                // therefore fail on re-fetch — documented in
                // docs/PHASE2.md.
                fun header(name: String): String? = response.headers.entries
                    .firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
                runCatching { response.body?.close() }
                if (!isTorReady()) {
                    updateTab(tabId) {
                        it.copy(
                            lastError = "Download blocked: Tor is not connected",
                        )
                    }
                    return
                }
                onExternalDownload(
                    response.uri,
                    com.makoa.browser.downloads.Filenames
                        .fromContentDisposition(header("Content-Disposition")),
                    header("Content-Type"),
                    header("Content-Length")?.toLongOrNull() ?: -1L,
                )
            }
        }

    companion object {
        /**
         * Only web pages load in Makoa. tel:/mailto:/intent:/file:
         * and friends must never reach Gecko's external-handler
         * behavior, which could hand a URL/number to another app
         * directly, bypassing Tor (Phase 5 audit). about:blank is
         * the only about: page allowed; about:config stays off.
         */
        fun isLoadableScheme(url: String): Boolean {
            val lower = url.trim().lowercase()
            return lower.startsWith("http://") ||
                lower.startsWith("https://") ||
                lower == "about:blank"
        }

        const val EXTENSION_URI = "resource://android/assets/extensions/makoa-bridge/"
        const val EXTENSION_ID = "makoa-bridge@makoa.browser"
        const val NATIVE_APP = "makoa"
    }
}
