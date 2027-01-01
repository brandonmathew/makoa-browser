package com.makoa.browser.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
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
    private var ptController: IPtProxy.Controller? = null
    private val startedTransports = mutableSetOf<String>()

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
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
                    if (_state.value !is TorState.Error) {
                        _state.value = TorState.Off
                    }
                }
            }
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
            if (_state.value is TorState.On || _state.value is TorState.Starting) {
                _state.value = TorState.Error("Tor service disconnected")
            }
        }
    }

    fun start(settings: AppSettings = AppSettings()) {
        if (_state.value is TorState.Starting || _state.value is TorState.On) return
        _state.value = TorState.Starting()
        val gen = ++generation
        scope.launch {
            val bridges = withContext(Dispatchers.IO) {
                runCatching { prepareBridges(settings) }
            }.getOrElse { error ->
                if (gen == generation) {
                    _state.value = TorState.Error(
                        error.message ?: "Bridge setup failed",
                    )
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
            val intent = Intent(appContext, TorService::class.java)
                .setAction(TorService.ACTION_START)
            appContext.startService(intent)
            bound = appContext.bindService(intent, connection, Context.BIND_AUTO_CREATE)
            if (!bound) {
                _state.value = TorState.Error("Could not bind Tor service")
            }
        } catch (t: Throwable) {
            _state.value = TorState.Error(t.message ?: "Tor failed to start")
        }
    }

    fun stop() {
        generation++
        restartJob?.cancel()
        _state.value = TorState.Stopping
        bootstrapJob?.cancel()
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
     * New Tor identity (fresh circuits). Caller also clears
     * cookies/storage/tabs; NEWNYM alone does not unlink a session.
     */
    suspend fun newIdentity(): Boolean {
        val control = service?.torControlConnection
        val ok = control != null && withContext(Dispatchers.IO) {
            runCatching { control.signal("NEWNYM") }.isSuccess
        }
        if (!ok) {
            // Fail closed and loud (Phase 5 audit): silently
            // continuing on old circuits after a clear implies
            // unlinking that did not happen.
            _state.value = TorState.Error(
                "New identity failed; circuits were not rotated. " +
                    "Restart Tor before browsing.",
            )
        }
        return ok
    }

    private fun onTorOn() {
        bootstrapJob?.cancel()
        val port = runCatching { service?.socksPort ?: -1 }.getOrDefault(-1)
        _state.value = when {
            port == TorConfig.SOCKS_PORT -> TorState.On(port)
            port > 0 -> TorState.Error(
                "Tor SOCKS port $port does not match the pinned " +
                    "port ${TorConfig.SOCKS_PORT}; browsing stays " +
                    "blocked",
            )
            else -> TorState.Error("Tor is on but SOCKS port is unknown")
        }
    }

    private fun startBootstrapPolling() {
        if (bootstrapJob?.isActive == true) return
        bootstrapJob = scope.launch {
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
                    _state.value = TorState.Starting(bootstrap.percent, bootstrap.summary)
                }
                delay(500)
            }
        }
    }

    private fun registerReceiver() {
        if (receiverRegistered) return
        val filter = IntentFilter(TorService.ACTION_STATUS)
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
