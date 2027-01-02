package com.makoa.browser.userscripts

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.downloads.DownloadEngine
import com.makoa.browser.downloads.DownloadStatus
import com.makoa.browser.downloads.Filenames
import com.makoa.browser.downloads.TorHttpClient
import com.makoa.browser.gecko.GeckoEngine
import com.makoa.browser.media.MediaClassifier
import com.makoa.browser.settings.SecurityLevel
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** A GM_registerMenuCommand entry for one tab/page. */
data class ScriptMenuCommand(
    val scriptId: Long,
    val scriptName: String,
    val commandId: String,
    val label: String,
    val tabId: Long,
    val pageUrl: String,
)

enum class PermissionChoice { ALLOW_ONCE, ALLOW_ALWAYS, DENY }

/** A native-power permission prompt waiting on the user. */
data class ScriptPermissionRequest(
    val id: String,
    val scriptId: Long,
    val scriptName: String,
    /** ScriptPermission id or "connect:<host>". */
    val permissionId: String,
    val label: String,
    val detail: String,
)

sealed interface InstallUiState {
    data object Idle : InstallUiState
    data class Loading(val message: String) : InstallUiState
    data class Review(val review: InstallReview) : InstallUiState
    data class Failed(val message: String) : InstallUiState
}

/**
 * Userscript controller: syncs enabled scripts to the bridge
 * extension, authenticates and executes GM calls, owns install /
 * import / update flows (all fetching over Tor, fail-closed),
 * permission prompts, menu commands and per-script console.
 *
 * Authentication boundary: GM calls are accepted ONLY from the
 * bridge background script's native port (GeckoEngine routes
 * nothing else here), the background asserts script identity from
 * its per-injection token registry, and [GmCallAuthenticator]
 * re-checks grants/permissions/connect rules natively. Page JS
 * has no path to this code.
 */
class UserscriptEngine(
    context: Context,
    private val repository: UserscriptRepository,
    private val gecko: GeckoEngine,
    private val downloads: DownloadEngine,
    private val isTorReady: () -> Boolean,
    private val socksPort: () -> Int,
    private val rotateIdentity: suspend () -> Unit,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _scripts = MutableStateFlow<List<InstalledScript>>(emptyList())
    val scripts: StateFlow<List<InstalledScript>> = _scripts.asStateFlow()

    private val _menuCommands =
        MutableStateFlow<List<ScriptMenuCommand>>(emptyList())
    val menuCommands: StateFlow<List<ScriptMenuCommand>> =
        _menuCommands.asStateFlow()

    private val _permissionRequest =
        MutableStateFlow<ScriptPermissionRequest?>(null)
    val permissionRequest: StateFlow<ScriptPermissionRequest?> =
        _permissionRequest.asStateFlow()

    private val _installState =
        MutableStateFlow<InstallUiState>(InstallUiState.Idle)
    val installState: StateFlow<InstallUiState> =
        _installState.asStateFlow()

    private val _message = MutableStateFlow<String?>(null)
    val message: StateFlow<String?> = _message.asStateFlow()

    private val permissionMutex = Mutex()
    private val permissionWaiters =
        ConcurrentHashMap<String, CompletableDeferred<PermissionChoice>>()
    private val callJobs = ConcurrentHashMap<String, Job>()
    private val openedTabs = ConcurrentHashMap<String, Long>()
    private var lastAutoReloadKey: String? = null
    private var notificationId = 4_000

    fun start() {
        gecko.userscriptMatcher = { url ->
            _scripts.value.any { script ->
                script.enabled && !script.hashMismatch &&
                    ScriptMatcher.matches(script.metadata, url)
            }
        }
        gecko.onExtensionPortMessage = { json -> onPortMessage(json) }
        gecko.onExtensionPortConnected = { syncToExtension() }
        gecko.onActiveUrlChanged = { recomputeOverride() }
        scope.launch {
            repository.observeScripts().collect { scripts ->
                _scripts.value = scripts
                syncToExtension()
                recomputeOverride()
            }
        }
        scope.launch {
            gecko.state.collect { recomputeOverride() }
        }
    }

    fun clearMessage() {
        _message.value = null
    }

    fun showMessage(text: String) {
        _message.value = text
    }

    // --- Sync to extension -------------------------------------------

    /**
     * Pushes enabled, hash-valid scripts (source + cached requires
     * + storage snapshot) to the bridge background. The background
     * injects per navigation; storage snapshot is what makes
     * synchronous GM_getValue possible.
     */
    fun syncToExtension() {
        if (!gecko.extensionPortConnected) return
        scope.launch {
            val bundles = JSONArray()
            val regexes = mutableListOf<String>()
            for (script in _scripts.value) {
                if (!script.enabled || script.hashMismatch) continue
                regexes += ScriptMatcher.overrideRegexes(script.metadata)
                val requires = repository.requiresFor(script.id)
                val storage = repository.storageSnapshot(script.id)
                bundles.put(bundleJson(script, requires, storage))
            }
            gecko.userscriptOverrideRegexes = regexes.distinct()
            gecko.sendToExtension(
                JSONObject()
                    .put("type", "userscripts-sync")
                    .put("scripts", bundles),
            )
            gecko.resendSecurityPolicy()
        }
    }

    private fun bundleJson(
        script: InstalledScript,
        requires: List<CachedRequire>,
        storage: Map<String, String>,
    ): JSONObject {
        val meta = script.metadata
        val storageJson = JSONObject()
        for ((key, valueJson) in storage) {
            storageJson.put(key, parseJsonValue(valueJson))
        }
        return JSONObject()
            .put("id", script.id)
            .put("name", meta.name)
            .put("namespace", meta.namespace)
            .put("version", meta.version)
            .put("description", meta.description)
            .put("runAt", meta.runAt.id)
            .put("noFrames", meta.noFrames)
            .put("grantNone", meta.grantNone)
            .put("grants", JSONArray(meta.grants))
            .put("matches", JSONArray(meta.matches))
            .put("includes", JSONArray(meta.includes))
            .put("excludes", JSONArray(meta.excludes))
            .put("excludeMatches", JSONArray(meta.excludeMatches))
            .put("connects", JSONArray(meta.connects))
            .put("source", script.source)
            .put(
                "requires",
                JSONArray().apply {
                    requires.filter { !it.isResource }.forEach {
                        put(
                            JSONObject()
                                .put("url", it.url)
                                .put("body", it.body),
                        )
                    }
                },
            )
            .put(
                "resources",
                JSONArray().apply {
                    requires.filter { it.isResource }.forEach {
                        put(
                            JSONObject()
                                .put("name", it.name)
                                .put("url", it.url)
                                .put("body", it.body),
                        )
                    }
                },
            )
            .put("storage", storageJson)
            .put(
                "info",
                JSONObject()
                    .put("scriptHandler", "Makoa Browser")
                    .put("version", "1.0.3")
                    .put(
                        "script",
                        JSONObject()
                            .put("name", meta.name)
                            .put("namespace", meta.namespace)
                            .put("version", meta.version)
                            .put("description", meta.description)
                            .put("matches", JSONArray(meta.matches))
                            .put("includes", JSONArray(meta.includes))
                            .put("excludes", JSONArray(meta.excludes))
                            .put("runAt", meta.runAt.id)
                            .put("grants", JSONArray(meta.grants)),
                    ),
            )
    }

    private fun parseJsonValue(valueJson: String): Any? =
        runCatching { JSONTokener(valueJson).nextValue() }
            .getOrNull()
            .let { if (it == JSONObject.NULL) null else it }

    private fun encodeJsonValue(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject, is JSONArray -> value.toString()
        is String -> JSONObject.quote(value)
        is Number, is Boolean -> value.toString()
        else -> JSONObject.quote(value.toString())
    }

    // --- Security-level override --------------------------------------

    private fun recomputeOverride() {
        val state = gecko.state.value
        val url = state.activeTab.url
        val matched = _scripts.value.any { script ->
            script.enabled && !script.hashMismatch &&
                ScriptMatcher.matches(script.metadata, url)
        }
        gecko.setUserscriptStandardOverride(matched)
        // Entering a script site at Safest (or Safer over http):
        // the page may have loaded with JS disabled. Reload once
        // so the script actually runs; the pill explains why.
        if (matched && state.securityLevel != SecurityLevel.STANDARD &&
            !state.securityLevel.javascriptAllowed(url)
        ) {
            val key = "${state.activeTab.id}:$url"
            if (lastAutoReloadKey != key) {
                lastAutoReloadKey = key
                gecko.reload()
            }
        }
        // Menu commands belong to a page; prune stale ones.
        _menuCommands.update { commands ->
            commands.filter { command ->
                val tab = state.tabsState.tabs
                    .firstOrNull { it.id == command.tabId }
                tab != null && tab.url == command.pageUrl
            }
        }
    }

    fun matchingScripts(url: String): List<InstalledScript> =
        _scripts.value.filter { script ->
            script.enabled && !script.hashMismatch &&
                ScriptMatcher.matches(script.metadata, url)
        }

    // --- GM call dispatch ----------------------------------------------

    private fun onPortMessage(json: JSONObject) {
        when (json.optString("type")) {
            "gm-abort" -> {
                val callId = json.optString("callId")
                callJobs.remove(callId)?.cancel()
            }
            "gm-call" -> {
                val callId = json.optString("callId")
                val job = scope.launch { handleGmCall(json) }
                if (callId.isNotEmpty()) {
                    callJobs[callId] = job
                    job.invokeOnCompletion { callJobs.remove(callId) }
                }
            }
        }
    }

    private suspend fun handleGmCall(json: JSONObject) {
        val callId = json.optString("callId")
        val scriptId = json.optLong("scriptId", -1L)
        val tabId = json.optLong("tabId", -1L)
        val method = json.optString("method")
        val args = json.optJSONObject("args") ?: JSONObject()
        val pageUrl = json.optString("pageUrl")
        fun reply(ok: Boolean, value: Any?, error: String? = null) {
            gecko.sendToExtension(
                JSONObject()
                    .put("type", "gm-result")
                    .put("callId", callId)
                    .put("scriptId", scriptId)
                    .put("tabId", tabId)
                    .put("ok", ok)
                    .put("value", value ?: JSONObject.NULL)
                    .put("error", error ?: JSONObject.NULL),
            )
        }
        try {
            val script = repository.scriptById(scriptId)
                ?: return reply(false, null, "Unknown script")
            if (script.hashMismatch) {
                return reply(
                    false, null,
                    "Script source does not match its pinned hash; " +
                        "reinstall it",
                )
            }
            val targetUrl = args.optString("url")
            var decision = authorize(script, method, pageUrl, targetUrl)
            if (!decision.allowed &&
                (decision.reason.startsWith("permission:") ||
                    decision.reason.startsWith("connect:"))
            ) {
                val choice = requestPermission(script, decision.reason)
                if (choice == PermissionChoice.DENY) {
                    return reply(false, null, "Permission denied")
                }
                if (choice == PermissionChoice.ALLOW_ALWAYS) {
                    repository.approvePermission(
                        script.id, decision.reason
                            .removePrefix("permission:"),
                    )
                }
                decision = if (choice == PermissionChoice.ALLOW_ONCE) {
                    GmCallAuthenticator.Decision(true)
                } else {
                    authorize(script, method, pageUrl, targetUrl)
                }
            }
            if (!decision.allowed) {
                return reply(false, null, decision.reason)
            }
            val value = executeGm(
                script, method, args, pageUrl, tabId, callId,
            )
            reply(true, value)
        } catch (e: Exception) {
            // Script errors surface to the script + console, never
            // crash the browser. File log gets no content.
            val message = e.message ?: "GM call failed"
            runCatching {
                repository.appendConsole(
                    scriptId, "error", "$method: $message",
                )
            }
            reply(false, null, message)
        }
    }

    private suspend fun authorize(
        script: InstalledScript,
        method: String,
        pageUrl: String,
        targetUrl: String,
    ): GmCallAuthenticator.Decision = GmCallAuthenticator.authorize(
        channel = GmCallAuthenticator.Channel.BACKGROUND_PORT,
        scriptEnabled = script.enabled,
        metadata = script.metadata,
        method = method,
        approvedPermissions = repository.approvedPermissions(script.id),
        pageUrl = pageUrl,
        targetUrl = targetUrl,
        approvedConnectHosts =
            repository.approvedConnectHosts(script.id),
    )

    private suspend fun requestPermission(
        script: InstalledScript,
        reason: String,
    ): PermissionChoice = permissionMutex.withLock {
        val isConnect = reason.startsWith("connect:")
        val permission = ScriptPermission.fromId(
            reason.removePrefix("permission:"),
        )
        val request = ScriptPermissionRequest(
            id = "perm-${System.nanoTime()}",
            scriptId = script.id,
            scriptName = script.metadata.name,
            permissionId = reason.removePrefix("permission:"),
            label = when {
                isConnect -> "Connect to ${reason.removePrefix("connect:")}"
                permission != null -> permission.label
                else -> "Native permission"
            },
            detail = when {
                isConnect ->
                    "GM_xmlhttpRequest to a host not listed in " +
                        "@connect. The request still goes through Tor."
                permission != null -> permission.detail
                else -> ""
            },
        )
        val deferred = CompletableDeferred<PermissionChoice>()
        permissionWaiters[request.id] = deferred
        _permissionRequest.value = request
        val choice = withTimeoutOrNull(120_000) { deferred.await() }
            ?: PermissionChoice.DENY
        permissionWaiters.remove(request.id)
        _permissionRequest.value = null
        choice
    }

    fun resolvePermission(id: String, choice: PermissionChoice) {
        permissionWaiters[id]?.complete(choice)
    }

    private suspend fun executeGm(
        script: InstalledScript,
        method: String,
        args: JSONObject,
        pageUrl: String,
        tabId: Long,
        callId: String,
    ): Any? = when (method) {
        "setValue" -> {
            val key = args.optString("key")
            repository.setValue(
                script.id, key, encodeJsonValue(args.opt("value")),
            )
            true
        }
        "getValue" -> {
            val snapshot = repository.storageSnapshot(script.id)
            val raw = snapshot[args.optString("key")]
            if (raw == null) JSONObject.NULL else parseJsonValue(raw)
                ?: JSONObject.NULL
        }
        "deleteValue" -> {
            repository.deleteValue(script.id, args.optString("key"))
            true
        }
        "listValues" ->
            JSONArray(repository.storageSnapshot(script.id).keys.toList())
        "log", "console" -> {
            val level = args.optString("level", "log")
            val message = args.optString("message")
            repository.appendConsole(script.id, level, message)
            if (level == "error") {
                CrashLog.logError(
                    appContext, "userscript",
                    "script ${script.id} reported an error " +
                        "(details in the in-app console)",
                )
            }
            true
        }
        "xmlhttpRequest" -> gmXmlHttpRequest(script, args, callId)
        "download" -> gmDownload(script, args, callId)
        "openInTab" -> {
            val url = args.optString("url")
            require(UserscriptMetadataParser.isHttpUrl(url)) {
                "GM_openInTab needs an http(s) URL"
            }
            val active = args.optBoolean("active", true)
            val requestId = args.optString("requestId")
            val newTabId = withContext(Dispatchers.Main) {
                if (active) {
                    gecko.newTab(url)
                    gecko.state.value.activeTab.id
                } else {
                    gecko.newBackgroundTab(url)
                }
            }
            if (requestId.isNotEmpty()) openedTabs[requestId] = newTabId
            JSONObject().put("tabId", newTabId)
        }
        "closeTab" -> {
            val target = args.optLong("tabId", -1L).takeIf { it > 0 }
                ?: openedTabs.remove(args.optString("requestId"))
            if (target != null) {
                withContext(Dispatchers.Main) { gecko.closeTab(target) }
            }
            true
        }
        "notification" -> gmNotification(script, args)
        "setClipboard" -> {
            withContext(Dispatchers.Main) {
                val clipboard = appContext.getSystemService(
                    Context.CLIPBOARD_SERVICE,
                ) as ClipboardManager
                clipboard.setPrimaryClip(
                    ClipData.newPlainText(
                        "userscript", args.optString("text"),
                    ),
                )
            }
            true
        }
        "registerMenuCommand" -> {
            val command = ScriptMenuCommand(
                scriptId = script.id,
                scriptName = script.metadata.name,
                commandId = args.optString("commandId"),
                label = args.optString("label").take(80),
                tabId = tabId,
                pageUrl = pageUrl,
            )
            _menuCommands.update { commands ->
                commands.filterNot {
                    it.scriptId == command.scriptId &&
                        it.commandId == command.commandId &&
                        it.tabId == command.tabId
                } + command
            }
            true
        }
        "unregisterMenuCommand" -> {
            val commandId = args.optString("commandId")
            _menuCommands.update { commands ->
                commands.filterNot {
                    it.scriptId == script.id &&
                        it.commandId == commandId
                }
            }
            true
        }
        "newIdentity" -> {
            rotateIdentity()
            true
        }
        "getDetectedMedia" -> {
            val tab = gecko.state.value.tabsState.tabs
                .firstOrNull { it.id == tabId }
                ?: gecko.state.value.activeTab
            JSONArray().apply {
                tab.detectedMedia.forEach { media ->
                    put(
                        JSONObject()
                            .put("url", media.url)
                            .put("kind", media.kind.name)
                            .put("kindLabel", media.kindLabel)
                            .put("mimeType", media.mimeType ?: JSONObject.NULL)
                            .put(
                                "contentLength",
                                media.contentLength ?: JSONObject.NULL,
                            )
                            .put("downloadable", media.isDownloadable),
                    )
                }
            }
        }
        else -> throw IllegalArgumentException("Unknown GM method")
    }

    fun invokeMenuCommand(command: ScriptMenuCommand) {
        gecko.sendToExtension(
            JSONObject()
                .put("type", "menu-invoke")
                .put("scriptId", command.scriptId)
                .put("commandId", command.commandId)
                .put("tabId", command.tabId),
        )
    }

    // --- GM_xmlhttpRequest ----------------------------------------------

    private fun httpClient(readTimeoutMs: Int = 60_000) = TorHttpClient(
        socksPort = socksPort(),
        isTorReady = isTorReady,
        readTimeoutMs = readTimeoutMs,
    )

    private suspend fun gmXmlHttpRequest(
        script: InstalledScript,
        args: JSONObject,
        callId: String,
    ): JSONObject = withContext(Dispatchers.IO) {
        val method = args.optString("method", "GET").uppercase()
        val url = args.optString("url")
        val timeoutMs = args.optInt("timeout", 0)
        val headers = mutableMapOf<String, String>()
        args.optJSONObject("headers")?.let { obj ->
            obj.keys().forEach { key ->
                // Content-Length/Host are owned by the client.
                if (!key.equals("content-length", true) &&
                    !key.equals("host", true)
                ) {
                    headers[key] = obj.optString(key)
                }
            }
        }
        val body: ByteArray? = when {
            args.has("dataBase64") && !args.isNull("dataBase64") ->
                Base64.getDecoder().decode(args.optString("dataBase64"))
            args.has("data") && !args.isNull("data") ->
                args.optString("data").toByteArray(Charsets.UTF_8)
            else -> null
        }
        if (body != null && headers.keys.none {
                it.equals("content-type", true)
            }
        ) {
            headers["Content-Type"] =
                "application/x-www-form-urlencoded; charset=UTF-8"
        }
        val client = httpClient(
            readTimeoutMs = if (timeoutMs > 0) {
                timeoutMs.coerceIn(1_000, 300_000)
            } else {
                60_000
            },
        )
        val response = try {
            client.request(method, url, headers, body)
        } catch (e: java.net.SocketTimeoutException) {
            throw IllegalStateException("timeout")
        }
        response.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var loaded = 0L
            while (true) {
                val read = it.body.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                loaded += read
                if (loaded > MAX_XHR_BYTES) {
                    throw IllegalStateException(
                        "Response larger than ${MAX_XHR_BYTES / 1024} KB",
                    )
                }
                gecko.sendToExtension(
                    JSONObject()
                        .put("type", "gm-progress")
                        .put("callId", callId)
                        .put("scriptId", script.id)
                        .put("loaded", loaded)
                        .put("total", it.contentLength),
                )
            }
            val bytes = out.toByteArray()
            val responseType = args.optString("responseType")
            val headerText = it.headers.entries.joinToString("\r\n") {
                (name, values) -> values.joinToString("\r\n") { value ->
                    "$name: $value"
                }
            }
            JSONObject()
                .put("status", it.status)
                .put("statusText", it.statusText)
                .put("responseHeaders", headerText)
                .put("finalUrl", it.finalUrl)
                .put("readyState", 4)
                .put(
                    "responseText",
                    if (responseType in setOf("blob", "arraybuffer")) {
                        ""
                    } else {
                        bytes.toString(Charsets.UTF_8)
                    },
                )
                .put(
                    "responseBase64",
                    if (responseType in setOf("blob", "arraybuffer")) {
                        Base64.getEncoder().encodeToString(bytes)
                    } else {
                        JSONObject.NULL
                    },
                )
                .put(
                    "contentType",
                    args.optString("overrideMimeType")
                        .ifBlank { it.contentType ?: "" },
                )
        }
    }

    // --- GM_download ------------------------------------------------------

    private suspend fun gmDownload(
        script: InstalledScript,
        args: JSONObject,
        callId: String,
    ): JSONObject {
        val url = args.optString("url")
        val name = args.optString("name").takeIf { it.isNotBlank() }
        val kind = MediaClassifier.classify(url, null)
        val fileName = name?.let { Filenames.sanitize(it) }
            ?: Filenames.derive(url, null, null, "download")
        val downloadId = downloads.enqueueRecord(
            url = url,
            kind = kind,
            fileName = fileName,
            exactFileName = name != null,
            originKey = "script:${script.id}:" +
                ScriptHash.sha256Hex(url).take(16),
        )
        // Poll for progress + completion; abort cancels the job and
        // the download record is canceled by the abort path caller
        // through Downloads UI. Partial files are kept for retry.
        while (true) {
            val item = downloads.items.value
                .firstOrNull { it.id == downloadId }
            if (item != null) {
                gecko.sendToExtension(
                    JSONObject()
                        .put("type", "gm-progress")
                        .put("callId", callId)
                        .put("scriptId", script.id)
                        .put("loaded", item.bytesDownloaded)
                        .put("total", item.totalBytes),
                )
                when (item.status) {
                    DownloadStatus.COMPLETED -> return JSONObject()
                        .put("downloadId", downloadId)
                        .put("fileName", item.fileName)
                    DownloadStatus.FAILED,
                    DownloadStatus.CANCELED,
                    -> throw IllegalStateException(
                        item.error ?: "Download failed",
                    )
                    else -> Unit
                }
            }
            delay(500)
        }
    }

    // --- GM_notification ----------------------------------------------------

    private fun gmNotification(
        script: InstalledScript,
        args: JSONObject,
    ): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.POST_NOTIFICATIONS,
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            throw IllegalStateException(
                "Notification permission not granted; enable it " +
                    "in the script manager",
            )
        }
        val manager = appContext.getSystemService(
            Context.NOTIFICATION_SERVICE,
        ) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    "makoa-scripts",
                    "Userscripts",
                    NotificationManager.IMPORTANCE_DEFAULT,
                ),
            )
        }
        val title = args.optString("title")
            .ifBlank { script.metadata.name }
        val text = args.optString("text")
        val notification = NotificationCompat.Builder(
            appContext, "makoa-scripts",
        )
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title.take(120))
            .setContentText(text.take(500))
            .setStyle(
                NotificationCompat.BigTextStyle().bigText(text.take(2_000)),
            )
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId++, notification)
        return true
    }

    val notificationsGranted: Boolean
        get() = Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(
                appContext, Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED

    // --- Install / import / update -------------------------------------------

    /**
     * Fetches @require/@resource bodies over Tor and builds the
     * install review. Nothing is saved until [confirmInstall].
     * Requires are fetched ONLY here (install/update/editor save),
     * hash-pinned, and never re-fetched at runtime.
     */
    suspend fun prepareInstall(
        source: String,
        origin: String,
        existing: InstalledScript? = null,
    ): Result<InstallReview> = withContext(Dispatchers.IO) {
        runCatching {
            val parsed = UserscriptMetadataParser.parse(source)
            val metadata = parsed.metadata
            require(parsed.isValid && metadata != null) {
                parsed.errors.joinToString("; ") {
                    "Line ${it.line}: ${it.message}"
                }.ifBlank { "Invalid userscript" }
            }
            val requires = fetchRequires(metadata)
            val existingScript = existing
                ?: repository.scriptByIdentity(metadata.identityKey)
            InstallReviewBuilder.build(
                source = source,
                metadata = metadata,
                requires = requires,
                origin = origin,
                existingId = existingScript?.id ?: 0,
                existingVersion = existingScript?.metadata?.version,
                existingGrants = existingScript?.metadata?.grants
                    ?: emptyList(),
                existingHash = existingScript?.sourceSha256,
            )
        }
    }

    private fun fetchRequires(
        metadata: UserscriptMetadata,
    ): List<CachedRequire> {
        val fetched = mutableListOf<CachedRequire>()
        var total = 0
        fun fetch(url: String, name: String, isResource: Boolean) {
            val (response, bytes) = httpClient().getBytes(
                url,
                maxBytes = UserscriptMetadataParser.MAX_REQUIRE_BYTES,
            )
            response.close()
            total += bytes.size
            require(
                total <=
                    UserscriptMetadataParser.MAX_REQUIRES_TOTAL_BYTES,
            ) { "@require/@resource total size exceeds the cap" }
            val body = bytes.toString(Charsets.UTF_8)
            if (!isResource &&
                body.trimStart().startsWith("<", ignoreCase = false)
            ) {
                throw IllegalStateException(
                    "A @require URL returned a web page, not JavaScript",
                )
            }
            fetched += CachedRequire(
                url = url,
                name = name,
                sha256 = ScriptHash.sha256Hex(bytes),
                sizeBytes = bytes.size,
                body = body,
                isResource = isResource,
            )
        }
        metadata.requires.forEach { fetch(it, "", false) }
        metadata.resources.forEach { fetch(it.url, it.name, true) }
        return fetched
    }

    fun beginInstallFromSource(source: String, origin: String) {
        _installState.value = InstallUiState.Loading(
            "Checking script and fetching @require files over Tor…",
        )
        scope.launch {
            prepareInstall(source, origin).fold(
                onSuccess = { _installState.value = InstallUiState.Review(it) },
                onFailure = {
                    _installState.value = InstallUiState.Failed(
                        it.message ?: "Install failed",
                    )
                },
            )
        }
    }

    fun beginInstallFromUrl(url: String) {
        if (!UserscriptMetadataParser.isHttpUrl(url)) {
            _installState.value = InstallUiState.Failed(
                "Install URL must be http(s)",
            )
            return
        }
        _installState.value = InstallUiState.Loading(
            "Fetching script over Tor…",
        )
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val (response, bytes) = httpClient().getBytes(
                        url,
                        maxBytes =
                            UserscriptMetadataParser.MAX_SOURCE_BYTES,
                    )
                    response.close()
                    bytes.toString(Charsets.UTF_8)
                }
            }
            result.fold(
                onSuccess = { source ->
                    prepareInstall(source, url).fold(
                        onSuccess = {
                            _installState.value =
                                InstallUiState.Review(it)
                        },
                        onFailure = {
                            _installState.value = InstallUiState.Failed(
                                it.message ?: "Install failed",
                            )
                        },
                    )
                },
                onFailure = {
                    _installState.value = InstallUiState.Failed(
                        it.message ?: "Could not fetch the script",
                    )
                },
            )
        }
    }

    /** Manual update check: fetch, compare, review before applying. */
    fun checkForUpdate(script: InstalledScript) {
        val url = script.metadata.updateUrl
            .ifBlank { script.metadata.downloadUrl }
        if (url.isBlank()) {
            showMessage("This script has no @updateURL/@downloadURL")
            return
        }
        _installState.value = InstallUiState.Loading(
            "Checking for an update over Tor…",
        )
        scope.launch {
            val fetched = withContext(Dispatchers.IO) {
                runCatching {
                    val (response, bytes) = httpClient().getBytes(
                        url,
                        maxBytes =
                            UserscriptMetadataParser.MAX_SOURCE_BYTES,
                    )
                    response.close()
                    bytes.toString(Charsets.UTF_8)
                }
            }
            fetched.fold(
                onSuccess = { source ->
                    val parsed = UserscriptMetadataParser.parse(source)
                    val candidate = parsed.metadata
                    when {
                        !parsed.isValid || candidate == null ->
                            _installState.value = InstallUiState.Failed(
                                "Update is not a valid userscript",
                            )
                        !VersionCompare.isNewer(
                            candidate.version, script.metadata.version,
                        ) && ScriptHash.sha256Hex(source) ==
                            script.sourceSha256 -> {
                            _installState.value = InstallUiState.Idle
                            showMessage(
                                "${script.metadata.name} is up to date " +
                                    "(${script.metadata.version})",
                            )
                        }
                        else -> prepareInstall(
                            source, url, existing = script,
                        ).fold(
                            onSuccess = {
                                _installState.value =
                                    InstallUiState.Review(it)
                            },
                            onFailure = {
                                _installState.value =
                                    InstallUiState.Failed(
                                        it.message ?: "Update failed",
                                    )
                            },
                        )
                    }
                },
                onFailure = {
                    _installState.value = InstallUiState.Failed(
                        it.message ?: "Update check failed",
                    )
                },
            )
        }
    }

    fun confirmInstall(review: InstallReview) {
        scope.launch {
            val existing = if (review.existingId != 0L) {
                repository.scriptById(review.existingId)
            } else {
                null
            }
            val script = InstalledScript(
                id = review.existingId,
                metadata = review.metadata,
                source = review.source,
                sourceSha256 = review.sourceSha256,
                enabled = existing?.enabled ?: true,
                origin = review.origin,
                createdAtMs = existing?.createdAtMs
                    ?: System.currentTimeMillis(),
            )
            repository.save(script, review.requires).fold(
                onSuccess = {
                    _installState.value = InstallUiState.Idle
                    showMessage(
                        if (review.isUpdate) {
                            "Updated ${review.metadata.name} to " +
                                review.metadata.version
                        } else {
                            "Installed ${review.metadata.name}"
                        },
                    )
                },
                onFailure = {
                    _installState.value = InstallUiState.Failed(
                        it.message ?: "Save failed",
                    )
                },
            )
        }
    }

    fun dismissInstall() {
        _installState.value = InstallUiState.Idle
    }

    /**
     * Editor save: validate, fetch changed @requires over Tor,
     * then save. Returns an error message or null on success.
     */
    suspend fun saveFromEditor(
        source: String,
        existingId: Long,
    ): String? {
        val existing = if (existingId != 0L) {
            repository.scriptById(existingId)
        } else {
            null
        }
        val review = prepareInstall(
            source, existing?.origin ?: "editor", existing,
        ).getOrElse { return it.message ?: "Save failed" }
        val script = InstalledScript(
            id = existingId,
            metadata = review.metadata,
            source = source,
            sourceSha256 = review.sourceSha256,
            enabled = existing?.enabled ?: true,
            origin = existing?.origin ?: "editor",
            createdAtMs = existing?.createdAtMs
                ?: System.currentTimeMillis(),
        )
        return repository.save(script, review.requires).fold(
            onSuccess = { null },
            onFailure = { it.message ?: "Save failed" },
        )
    }

    suspend fun setEnabled(id: Long, enabled: Boolean) =
        repository.setEnabled(id, enabled)

    suspend fun delete(id: Long) {
        _menuCommands.update { commands ->
            commands.filterNot { it.scriptId == id }
        }
        repository.delete(id)
    }

    companion object {
        private const val MAX_XHR_BYTES = 16 * 1024 * 1024
    }
}
