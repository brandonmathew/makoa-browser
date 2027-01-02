package com.makoa.browser.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
import com.makoa.browser.crash.CrashLog
import com.makoa.browser.settings.AppSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.torproject.jni.TorService
import java.io.File

/**
 * Owns the embedded Tor daemon (tor-android [TorService]) plus
 * IPtProxy pluggable transports for bridges.
 *
 * IPtProxy 5.11.0 API verified from the AAR with javap
 * (2027-01-01): `IPtProxy.Controller(stateDir, enableLogging,
 * unsafeLogging, logLevel, OnTransportEvents)`,
 * `start(transportName, proxy)`, `port(name)`, `localAddress(name)`,
 * `stop(name)`; transport name constants obfs4 / snowflake /
 * webtunnel / meek_lite / dnstt. One Controller instance is kept
 * for the process lifetime (upstream caveat: do not instantiate
 * multiple). Logging is disabled and unsafeLogging=false so bridge
 * addresses are not written to disk logs.
 *
 * Fail-closed: [TorState.isReady] only when circuits established.
 * Bridge misconfiguration is an Error state, never a silent
 * fallback to direct Tor or clearnet.
 */
class TorController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _state = MutableStateFlow<TorState>(TorState.Off)
    val state: StateFlow<TorState> = _state.asStateFlow()

    private var service: TorService? = null
    private var bound = false
    private var bootstrapJob: Job? = null
    // Generation guard (Phase 5 audit): stop() during async
    // bridge prep or the restart settle delay must not be
    // followed by a start() firing anyway.
    private var generation = 0
    private var restartJob: Job? = null
    private var receiverRegistered = false
    // v1.0.4 lifecycle: Tor is desired on from start() until an
    // explicit stop(). Unexpected drops auto-restart with
    // backoff (TorRecoveryPolicy); config errors never retry.
    @Volatile private var desiredOn = false
    private var lastSettings: AppSettings = AppSettings()
    private var recoveryJob: Job? = null
    private var recoveryAttempt = 0
    private var healthJob: Job? = null
    private var networkCallbackRegistered = false

    private val _reconnectCount = MutableStateFlow(0)
    val reconnectCount: StateFlow<Int> = _reconnectCount.asStateFlow()
    private val _lastEvent = MutableStateFlow("none yet")
    val lastEvent: StateFlow<String> = _lastEvent.asStateFlow()
    private val _lastIdentity = MutableStateFlow<IdentityResult?>(null)
    val lastIdentity: StateFlow<IdentityResult?> =
        _lastIdentity.asStateFlow()
    // Identity rotations are serialized: manual, scraper, and
    // userscript requests must never interleave NEWNYM/clear.
    private val identityMutex = Mutex()
    @Volatile private var lastNewnymAtMs = 0L

    private fun logEvent(message: String) {
        _lastEvent.value = message
        CrashLog.logError(appContext, "tor", message)
    }
    private var ptController: IPtProxy.Controller? = null
    private val startedTransports = mutableSetOf<String>()

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == ACTION_ERROR) {
                val detail = intent.getStringExtra(Intent.EXTRA_TEXT)
                    ?.take(160).orEmpty()
                logEvent("tor error broadcast: $detail")
                scheduleRecovery("tor error broadcast")
                return
            }
            when (intent.getStringExtra(TorService.EXTRA_STATUS)) {
                TorService.STATUS_STARTING -> {
                    if (_state.value !is TorState.On) {
                        _state.value = TorState.Starting()
                    }
                    startBootstrapPolling()
                }
                TorService.STATUS_ON -> onTorOn()
                TorService.STATUS_OFF -> {
                    bootstrapJob?.cancel()
                    healthJob?.cancel()
                    if (desiredOn) {
                        // Unexpected: daemon/service died under us
                        // (Doze/OEM kill, crash). Never sit Off.
                        logEvent("tor status OFF while desired on; recovering")
                        _state.value = TorState.Starting(
                            summary = "Tor reconnecting…",
                        )
                        scheduleRecovery("status OFF")
                    } else if (_state.value !is TorState.Error) {
                        _state.value = TorState.Off
                    }
                }
            }
        }
    }

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                logEvent("network available")
                if (desiredOn && _state.value !is TorState.On &&
                    recoveryJob?.isActive != true
                ) {
                    scheduleRecovery("network available", immediate = true)
                }
            }

            override fun onLost(network: Network) {
                // Tor rebuilds circuits itself; log only. Health
                // monitor decides if a restart is needed.
                logEvent("network lost")
            }
        }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            service = (binder as? TorService.LocalBinder)?.service
            startBootstrapPolling()
        }

        override fun onServiceDisconnected(name: ComponentName) {
            service = null
            bound = false
            logEvent("tor service disconnected (binder died)")
            if (desiredOn) {
                _state.value = TorState.Starting(
                    summary = "Tor reconnecting…",
                )
                scheduleRecovery("service disconnected")
            }
        }
    }

    fun start(settings: AppSettings = AppSettings()) {
        desiredOn = true
        lastSettings = settings
        registerNetworkCallback()
        TorForegroundService.start(appContext)
        if (_state.value is TorState.Starting || _state.value is TorState.On) return
        logEvent("tor start requested")
        _state.value = TorState.Starting()
        val gen = ++generation
        scope.launch {
            val bridges = withContext(Dispatchers.IO) {
                runCatching { prepareBridges(settings) }
            }.getOrElse { error ->
                if (gen == generation) {
                    val message = error.message ?: "Bridge setup failed"
                    logEvent("tor start failed: $message")
                    _state.value = TorState.Error(message)
                    if (!TorRecoveryPolicy.isConfigError(message)) {
                        scheduleRecovery("bridge setup failure")
                    }
                }
                return@launch
            }
            if (gen != generation) return@launch // stopped meanwhile
            startTorService(bridges)
        }
    }

    /** Stop then start with new settings (bridge changes need this). */
    fun restart(settings: AppSettings) {
        stop()
        // TorService shutdown is async; brief settle before restart
        // so the new torrc is the one read at startup. Cancellable:
        // a stop() during the settle wins (Phase 5 audit).
        val gen = generation
        restartJob?.cancel()
        restartJob = scope.launch {
            delay(750)
            if (gen == generation) start(settings)
        }
    }

    /**
     * Validates bridge settings and starts IPtProxy transports.
     * Throws IllegalStateException with a user-facing, address-free
     * message on any problem (fail closed).
     */
    private fun prepareBridges(settings: AppSettings): TorConfig.BridgeSettings {
        if (!settings.bridgesEnabled) {
            stopTransports()
            return TorConfig.BridgeSettings()
        }
        val parsed = BridgeParser.parse(settings.bridgeLinesText)
        if (!parsed.isValid) {
            throw IllegalStateException(
                "Bridge lines invalid: ${parsed.errors.firstOrNull().orEmpty()}",
            )
        }
        if (parsed.lines.isEmpty()) {
            throw IllegalStateException(
                "Bridges are on but no bridge lines are saved",
            )
        }
        val selectionErrors =
            BridgeParser.validateSelection(settings.bridgeTransport, parsed)
        if (selectionErrors.isNotEmpty()) {
            throw IllegalStateException(selectionErrors.first())
        }
        val unsupported = parsed.transportsNeeded - SUPPORTED_TRANSPORTS
        if (unsupported.isNotEmpty()) {
            throw IllegalStateException(
                "Transport not supported by IPtProxy: ${unsupported.joinToString()}",
            )
        }
        val ports = startTransports(parsed.transportsNeeded)
        return TorConfig.BridgeSettings.fromParsed(
            enabled = true,
            parsed = parsed,
            transportPorts = ports,
        )
    }

    private fun startTransports(names: Set<String>): Map<String, Int> {
        if (names.isEmpty()) {
            stopTransports()
            return emptyMap()
        }
        val controller = ptController ?: run {
            val stateDir = File(appContext.noBackupFilesDir, "pt_state")
            stateDir.mkdirs()
            IPtProxy.Controller(
                stateDir.absolutePath,
                false, // enableLogging: no bridge addresses on disk
                false, // unsafeLogging
                "WARN",
                object : IPtProxy.OnTransportEvents {
                    override fun connected(name: String?) = Unit
                    override fun error(name: String?, error: Exception?) {
                        if (_state.value is TorState.Starting) {
                            _state.value = TorState.Error(
                                "Pluggable transport failed: ${name.orEmpty()}",
                            )
                        }
                    }
                    override fun stopped(name: String?, error: Exception?) = Unit
                },
            ).also { ptController = it }
        }
        // Stop transports no longer needed, start the needed ones.
        (startedTransports - names).forEach { name ->
            runCatching { controller.stop(name) }
            startedTransports.remove(name)
        }
        val ports = mutableMapOf<String, Int>()
        for (name in names) {
            if (name !in startedTransports) {
                controller.start(name, "")
                startedTransports.add(name)
            }
            val port = controller.port(name).toInt()
            if (port <= 0) {
                throw IllegalStateException(
                    "Pluggable transport $name did not allocate a port",
                )
            }
            ports[name] = port
        }
        return ports
    }

    private fun stopTransports() {
        val controller = ptController ?: return
        startedTransports.forEach { name -> runCatching { controller.stop(name) } }
        startedTransports.clear()
    }

    private fun startTorService(bridges: TorConfig.BridgeSettings) {
        try {
            val torrc = TorService.getTorrc(appContext)
            torrc.parentFile?.mkdirs()
            torrc.writeText(TorConfig.buildTorrc(bridges))

            registerReceiver()
            TorForegroundService.start(appContext)
            val intent = Intent(appContext, TorService::class.java)
                .setAction(TorService.ACTION_START)
            // startService can throw from background (Android 12+
            // restrictions) during auto-recovery; binding with
            // BIND_AUTO_CREATE also creates TorService, whose
            // onCreate starts the daemon, so bind is the robust
            // path and start is best-effort.
            runCatching { appContext.startService(intent) }
                .onFailure {
                    logEvent(
                        "tor startService failed " +
                            "(${it.javaClass.simpleName}); binding instead",
                    )
                }
            if (!bound) {
                bound = appContext.bindService(
                    intent, connection, Context.BIND_AUTO_CREATE,
                )
            }
            if (!bound) {
                logEvent("tor bind failed; recovering")
                _state.value = TorState.Starting(
                    summary = "Tor reconnecting…",
                )
                scheduleRecovery("bind failed")
            }
        } catch (t: Throwable) {
            val message = t.message ?: "Tor failed to start"
            logEvent("tor start exception: $message")
            _state.value = TorState.Starting(
                summary = "Tor reconnecting…",
            )
            scheduleRecovery("start exception")
        }
    }

    fun stop() {
        desiredOn = false
        generation++
        restartJob?.cancel()
        recoveryJob?.cancel()
        healthJob?.cancel()
        recoveryAttempt = 0
        logEvent("tor stop requested")
        _state.value = TorState.Stopping
        bootstrapJob?.cancel()
        unregisterNetworkCallback()
        TorForegroundService.stop(appContext)
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        service = null
        appContext.stopService(Intent(appContext, TorService::class.java))
        unregisterReceiver()
        scope.launch(Dispatchers.IO) { stopTransports() }
        _state.value = TorState.Off
    }

    /**
     * New Tor identity, done provably (v1.0.5 audit).
     *
     * Proven defects in the old path: state stayed On, so the
     * crawl/manual caller continued instantly on the old
     * circuits; NEWNYM rate limiting (one honoured signal per
     * 10s, extras deferred despite 250 OK) was ignored, so a
     * second rotation inside the window silently did nothing
     * yet; no circuit-established confirmation; clear/tab
     * reset happened before NEWNYM with loads ungated in
     * between. NEWNYM guarantees only that NEW streams use
     * clean circuits (existing streams keep theirs; guard is
     * deliberately unchanged — no DROPGUARDS).
     *
     * Order now: gate loads (Starting) -> wait out the NEWNYM
     * rate-limit window visibly -> clear site data/tabs ->
     * SIGNAL NEWNYM -> poll circuit-established -> On only
     * then. Failure restarts Tor and waits for ready; result
     * is returned and recorded for diagnostics, never silent.
     */
    suspend fun newIdentity(
        clearState: suspend () -> Unit = {},
    ): IdentityResult = identityMutex.withLock {
        val wasOn = _state.value.isReady
        _state.value = TorState.Starting(
            summary = "New Tor identity…",
        )
        TorForegroundService.updateText(
            appContext, "New Tor identity…",
        )
        val waitMs = TorRecoveryPolicy.newnymWaitMs(
            lastNewnymAtMs, System.currentTimeMillis(),
        )
        if (waitMs > 0) {
            logEvent(
                "tor NEWNYM rate-limit wait ${waitMs}ms " +
                    "(Tor honours one per 10s)",
            )
            _state.value = TorState.Starting(
                summary = "New Tor identity — waiting " +
                    "${(waitMs + 999) / 1000}s for Tor rate limit…",
            )
            delay(waitMs)
        }
        runCatching { clearState() }
            .onFailure {
                logEvent(
                    "tor identity clear-state failed: " +
                        it.javaClass.simpleName,
                )
            }
        val control = service?.torControlConnection
        val signalled = control != null && withContext(Dispatchers.IO) {
            runCatching { control.signal("NEWNYM") }.isSuccess
        }
        if (signalled) {
            lastNewnymAtMs = System.currentTimeMillis()
            logEvent("tor NEWNYM sent; waiting for clean circuits")
            val confirmed = waitCircuitEstablished(60_000)
            if (confirmed) {
                _state.value = TorState.On(TorConfig.SOCKS_PORT)
                TorForegroundService.updateText(
                    appContext, "Tor connected",
                )
                startHealthMonitor()
                val result = IdentityResult(
                    success = true,
                    message = "new identity confirmed " +
                        "(clean circuits established)",
                )
                _lastIdentity.value = result
                logEvent("tor identity: ${result.message}")
                return@withLock result
            }
            logEvent(
                "tor NEWNYM sent but circuits not established " +
                    "in 60s; restarting Tor",
            )
        } else {
            logEvent(
                "tor NEWNYM failed (control=" +
                    (if (control == null) "absent" else "error") +
                    ", wasOn=$wasOn); restarting Tor",
            )
        }
        // Fail closed: restart Tor entirely and wait for ready
        // before declaring anything. Fresh daemon = fresh
        // circuits, so success-via-restart is honest.
        if (!desiredOn) {
            desiredOn = true
            _state.value = TorState.Off
            start(lastSettings)
        } else {
            scheduleRecovery("NEWNYM failed", immediate = true)
        }
        val deadline = System.currentTimeMillis() + 90_000
        while (System.currentTimeMillis() < deadline) {
            if (_state.value.isReady) {
                lastNewnymAtMs = System.currentTimeMillis()
                val result = IdentityResult(
                    success = true,
                    message = "new identity via Tor restart",
                    viaRestart = true,
                )
                _lastIdentity.value = result
                logEvent("tor identity: ${result.message}")
                return@withLock result
            }
            delay(500)
        }
        val result = IdentityResult(
            success = false,
            message = "new identity FAILED — Tor did not " +
                "recover in 90s; browsing stays blocked",
        )
        _lastIdentity.value = result
        logEvent("tor identity: ${result.message}")
        result
    }

    /** Poll control port until circuits are established again. */
    private suspend fun waitCircuitEstablished(
        timeoutMs: Long,
    ): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        // Give Tor a beat to tear down dirty circuits first;
        // an instant "1" could be the pre-NEWNYM state.
        delay(1_500)
        while (System.currentTimeMillis() < deadline) {
            val info = withContext(Dispatchers.IO) {
                runCatching {
                    service?.getInfo("status/circuit-established")
                }.getOrNull()
            }
            val portOk = runCatching { service?.socksPort }
                .getOrNull() == TorConfig.SOCKS_PORT
            if (info?.trim() == "1" && portOk) return true
            delay(500)
        }
        return false
    }

    private fun onTorOn() {
        val port = runCatching { service?.socksPort ?: -1 }.getOrDefault(-1)
        when {
            port == TorConfig.SOCKS_PORT -> {
                bootstrapJob?.cancel()
                if (_state.value !is TorState.On) {
                    logEvent("tor ON bootstrap=100 socks=$port")
                }
                _state.value = TorState.On(port)
                TorForegroundService.updateText(
                    appContext, "Tor connected",
                )
                startHealthMonitor()
                scope.launch {
                    delay(TorRecoveryPolicy.STABLE_RESET_MS)
                    if (_state.value is TorState.On) recoveryAttempt = 0
                }
            }
            port > 0 -> {
                // Foreign/old instance on another port: restart
                // rather than sit in permanent Error.
                logEvent(
                    "tor ON but socks port $port != pinned " +
                        "${TorConfig.SOCKS_PORT}; restarting",
                )
                _state.value = TorState.Starting(
                    summary = "Tor reconnecting…",
                )
                scheduleRecovery("socks port mismatch")
            }
            else -> {
                // Broadcast can beat the binder: port unknown yet
                // is not an error. Bootstrap polling re-checks.
                logEvent("tor ON broadcast before binder; waiting for port")
                if (_state.value !is TorState.On) {
                    _state.value = TorState.Starting(
                        100, "Circuits established",
                    )
                }
                startBootstrapPolling()
            }
        }
    }

    /**
     * While On, probe control connection + circuit-established.
     * Tor can die silently (process kill, control socket drop)
     * without a STATUS_OFF broadcast; without this the UI would
     * claim connected while every load fails.
     */
    private fun startHealthMonitor() {
        if (healthJob?.isActive == true) return
        healthJob = scope.launch {
            var failures = 0
            while (isActive && desiredOn) {
                delay(TorRecoveryPolicy.HEALTH_INTERVAL_MS)
                if (_state.value !is TorState.On) break
                val info = withContext(Dispatchers.IO) {
                    runCatching {
                        service?.getInfo("status/circuit-established")
                    }.getOrNull()
                }
                val healthy = info?.trim() == "1" &&
                    runCatching { service?.socksPort }.getOrNull() ==
                    TorConfig.SOCKS_PORT
                if (healthy) {
                    failures = 0
                } else {
                    failures++
                    logEvent(
                        "tor health probe failed " +
                            "($failures/${TorRecoveryPolicy.HEALTH_FAILURES_BEFORE_RESTART})",
                    )
                    if (failures >=
                        TorRecoveryPolicy.HEALTH_FAILURES_BEFORE_RESTART
                    ) {
                        _state.value = TorState.Starting(
                            summary = "Tor reconnecting…",
                        )
                        scheduleRecovery("health probe failed")
                        break
                    }
                }
            }
        }
    }

    /**
     * Auto-restart Tor with capped backoff while desired on.
     * Downloads/crawl pause on !isReady and resume when On;
     * nothing ever falls back to direct.
     */
    private fun scheduleRecovery(
        reason: String,
        immediate: Boolean = false,
    ) {
        if (!desiredOn) return
        if (recoveryJob?.isActive == true) return
        recoveryAttempt++
        val attempt = recoveryAttempt
        val waitMs = if (immediate) 500L
            else TorRecoveryPolicy.backoffMs(attempt)
        _reconnectCount.value = _reconnectCount.value + 1
        logEvent(
            "tor recovery #$attempt in ${waitMs}ms reason=$reason",
        )
        TorForegroundService.updateText(
            appContext, "Tor reconnecting…",
        )
        val gen = generation
        recoveryJob = scope.launch {
            delay(waitMs)
            if (!desiredOn || gen != generation) return@launch
            if (_state.value is TorState.On) return@launch
            // Tear down the old instance, then start fresh.
            bootstrapJob?.cancel()
            healthJob?.cancel()
            if (bound) {
                runCatching { appContext.unbindService(connection) }
                bound = false
            }
            service = null
            runCatching {
                appContext.stopService(
                    Intent(appContext, TorService::class.java),
                )
            }
            delay(750)
            if (!desiredOn || gen != generation) return@launch
            _state.value = TorState.Starting(
                summary = "Tor reconnecting…",
            )
            // Force start() past its Starting/On guard by
            // resetting through Off first.
            _state.value = TorState.Off
            recoveryJob = null
            start(lastSettings)
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val manager = appContext.getSystemService(
            ConnectivityManager::class.java,
        ) ?: return
        runCatching {
            manager.registerDefaultNetworkCallback(networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        val manager = appContext.getSystemService(
            ConnectivityManager::class.java,
        )
        runCatching { manager?.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    private fun startBootstrapPolling() {
        if (bootstrapJob?.isActive == true) return
        bootstrapJob = scope.launch {
            var lastPercent = -1
            var lastProgressAt = System.currentTimeMillis()
            while (isActive) {
                val current = _state.value
                if (current is TorState.On || current is TorState.Off ||
                    current is TorState.Error
                ) {
                    break
                }
                val info = withContext(Dispatchers.IO) {
                    runCatching { service?.getInfo("status/bootstrap-phase") }
                        .getOrNull()
                }
                val bootstrap = BootstrapParser.parse(info)
                if (bootstrap != null && _state.value is TorState.Starting) {
                    if (bootstrap.percent != lastPercent) {
                        lastPercent = bootstrap.percent
                        lastProgressAt = System.currentTimeMillis()
                        logEvent(
                            "tor bootstrap ${bootstrap.percent}% " +
                                bootstrap.summary,
                        )
                    }
                    _state.value = TorState.Starting(
                        bootstrap.percent, bootstrap.summary,
                    )
                    if (bootstrap.percent >= 100) {
                        // Port may now be readable even if the ON
                        // broadcast raced the binder.
                        onTorOn()
                        if (_state.value is TorState.On) break
                    }
                }
                if (desiredOn &&
                    System.currentTimeMillis() - lastProgressAt >
                    TorRecoveryPolicy.BOOTSTRAP_STALL_MS
                ) {
                    logEvent(
                        "tor bootstrap stalled at $lastPercent%; " +
                            "restarting",
                    )
                    _state.value = TorState.Starting(
                        summary = "Tor reconnecting…",
                    )
                    scheduleRecovery("bootstrap stalled")
                    break
                }
                delay(500)
            }
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(TorService.ACTION_STATUS).apply {
            addAction(ACTION_ERROR)
        }
        LocalBroadcastManager.getInstance(appContext)
            .registerReceiver(statusReceiver, filter)
        receiverRegistered = true
    }

    private fun unregisterReceiver() {
        if (!receiverRegistered) return
        runCatching {
            LocalBroadcastManager.getInstance(appContext)
                .unregisterReceiver(statusReceiver)
        }
        receiverRegistered = false
    }

    companion object {
        /** tor-android error broadcast (verified in AAR). */
        private const val ACTION_ERROR =
            "org.torproject.android.intent.action.ERROR"

        /** Transports IPtProxy 5.11.0 can start (AAR constants). */
        val SUPPORTED_TRANSPORTS: Set<String> = setOf(
            IPtProxy.IPtProxy.Obfs4,
            IPtProxy.IPtProxy.Snowflake,
            IPtProxy.IPtProxy.Webtunnel,
            IPtProxy.IPtProxy.MeekLite,
            IPtProxy.IPtProxy.Dnstt,
        )
    }
}
