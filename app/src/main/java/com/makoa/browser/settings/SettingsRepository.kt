package com.makoa.browser.settings

import android.content.Context
import com.makoa.browser.tor.BridgeTransport
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Persisted user settings (security level, bridges). Stored in
 * app-private SharedPreferences; backup is disabled app-wide, and
 * bridge lines never leave the device or enter logs/repo.
 */
data class AppSettings(
    val securityLevel: SecurityLevel = SecurityLevel.STANDARD,
    val bridgesEnabled: Boolean = false,
    val bridgeTransport: BridgeTransport = BridgeTransport.AUTO,
    val bridgeLinesText: String = "",
    /** SAF tree URI for completed downloads; null = app folder. */
    val downloadFolderUri: String? = null,
    val downloadFolderName: String? = null,
)

class SettingsRepository(context: Context) {

    private val prefs = context.applicationContext
        .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun load(): AppSettings = AppSettings(
        securityLevel = SecurityLevel.fromId(prefs.getString(KEY_LEVEL, null)),
        bridgesEnabled = prefs.getBoolean(KEY_BRIDGES_ENABLED, false),
        bridgeTransport = BridgeTransport.fromId(prefs.getString(KEY_TRANSPORT, null)),
        bridgeLinesText = prefs.getString(KEY_BRIDGE_LINES, "").orEmpty(),
        downloadFolderUri = prefs.getString(KEY_DOWNLOAD_FOLDER_URI, null),
        downloadFolderName = prefs.getString(KEY_DOWNLOAD_FOLDER_NAME, null),
    )

    fun setSecurityLevel(level: SecurityLevel) {
        prefs.edit().putString(KEY_LEVEL, level.id).apply()
        _settings.update { it.copy(securityLevel = level) }
    }

    fun setBridges(enabled: Boolean, transport: BridgeTransport, linesText: String) {
        prefs.edit()
            .putBoolean(KEY_BRIDGES_ENABLED, enabled)
            .putString(KEY_TRANSPORT, transport.id)
            .putString(KEY_BRIDGE_LINES, linesText)
            .apply()
        _settings.update {
            it.copy(
                bridgesEnabled = enabled,
                bridgeTransport = transport,
                bridgeLinesText = linesText,
            )
        }
    }

    fun setDownloadFolder(uri: String?, name: String?) {
        prefs.edit()
            .putString(KEY_DOWNLOAD_FOLDER_URI, uri)
            .putString(KEY_DOWNLOAD_FOLDER_NAME, name)
            .apply()
        _settings.update {
            it.copy(downloadFolderUri = uri, downloadFolderName = name)
        }
    }

    companion object {
        private const val PREFS_NAME = "makoa-settings"
        private const val KEY_LEVEL = "security_level"
        private const val KEY_BRIDGES_ENABLED = "bridges_enabled"
        private const val KEY_TRANSPORT = "bridge_transport"
        private const val KEY_BRIDGE_LINES = "bridge_lines"
        private const val KEY_DOWNLOAD_FOLDER_URI = "download_folder_uri"
        private const val KEY_DOWNLOAD_FOLDER_NAME = "download_folder_name"
    }
}
