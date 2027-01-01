package com.makoa.browser.tor

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.os.IBinder
import androidx.localbroadcastmanager.content.LocalBroadcastManager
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

/**
 * Owns the embedded Tor daemon lifecycle via tor-android's
 * [TorService].
 *
 * Verified against tor-android 0.4.9.18.1 (AAR bytecode):
 * - Starting/binding the service starts Tor in `onCreate`.
 * - Status is broadcast (LocalBroadcastManager + package-scoped
 *   broadcast) as ACTION_STATUS with EXTRA_STATUS in
 *   {STARTING, ON, OFF}; ON means CIRCUIT_ESTABLISHED.
 * - The user torrc (`TorService.getTorrc`) is read at startup;
 *   the library's defaults-torrc sets auto ports, which our torrc
 *   overrides with a fixed loopback SOCKS port.
 * - Bootstrap percent is not broadcast; it is polled over the
 *   control connection via `getInfo("status/bootstrap-phase")`.
 * - NEWNYM goes through `torControlConnection.signal("NEWNYM")`.
 *
 * Fail-closed: [TorState.isReady] is true only when circuits are
 * established. Callers must not load pages or start downloads
 * in any other state.
 */
class TorController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _state = MutableStateFlow<TorState>(TorState.Off)
    val state: StateFlow<TorState> = _state.asStateFlow()

    private var service: TorService? = null
    private var bound = false
    private var bootstrapJob: Job? = null
    private var receiverRegistered = false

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

    fun start(bridges: TorConfig.BridgeSettings = TorConfig.BridgeSettings()) {
        if (_state.value is TorState.Starting || _state.value is TorState.On) return
        _state.value = TorState.Starting()
        try {
            // Write our torrc before the service reads it.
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
        _state.value = TorState.Stopping
        bootstrapJob?.cancel()
        if (bound) {
            runCatching { appContext.unbindService(connection) }
            bound = false
        }
        service = null
        // stopService triggers TorService.onDestroy, which shuts Tor
        // down over the control connection.
        appContext.stopService(Intent(appContext, TorService::class.java))
        unregisterReceiver()
        _state.value = TorState.Off
    }

    /**
     * Requests a new Tor identity (fresh circuits). Callers are
     * responsible for also clearing cookies/site storage and tab
     * state; NEWNYM alone does not unlink a browsing session.
     */
    suspend fun newIdentity(): Boolean {
        val control = service?.torControlConnection ?: return false
        return withContext(Dispatchers.IO) {
            runCatching { control.signal("NEWNYM") }.isSuccess
        }
    }

    private fun onTorOn() {
        bootstrapJob?.cancel()
        val port = runCatching { service?.socksPort ?: -1 }.getOrDefault(-1)
        _state.value = if (port > 0) {
            TorState.On(port)
        } else {
            // Circuits are up but we cannot confirm the SOCKS port:
            // stay fail-closed rather than guess.
            TorState.Error("Tor is on but SOCKS port is unknown")
        }
    }

    private fun startBootstrapPolling() {
        if (bootstrapJob?.isActive == true) return
        bootstrapJob = scope.launch {
            while (isActive) {
                val current = _state.value
                if (current is TorState.On || current is TorState.Off) break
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
}
