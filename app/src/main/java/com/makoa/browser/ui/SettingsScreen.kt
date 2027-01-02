package com.makoa.browser.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.settings.AppSettings
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tor.BridgeParser
import com.makoa.browser.tor.BridgeTransport
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaSpacing

/**
 * Pinned component versions shown in Diagnostics. Keep in sync with
 * gradle/libs.versions.toml and the bridge extension manifest;
 * docs/RELEASE.md has the update procedure. No silent engine
 * updates: versions change only with a new APK.
 */
object ComponentVersions {
    const val GECKOVIEW = "162.0.20261218144139"
    const val TOR_ANDROID = "0.4.9.18.1"
    const val IPTPROXY = "5.11.0"
    const val BRIDGE_EXTENSION = "0.5.4"
}

/** Diagnostics snapshot assembled by MainActivity (no URLs/secrets). */
data class DiagnosticsInfo(
    val appVersion: String = "1.0.5 (11)",
    val torBootstrap: String = "—",
    val bridgesState: String = "off",
    val lastCrash: String = "none recorded",
    val logLocation: String = "Android/data/com.makoa.browser/files/",
    val logSize: String = "0 KB",
    val bookmarkCount: Int = 0,
    val scriptCount: Int = 0,
    val configCount: Int = 0,
    val downloadCount: Int = 0,
    val torReconnects: Int = 0,
    val torLastEvent: String = "none yet",
    val lastIdentity: String = "none yet",
    val batteryUnrestricted: Boolean = false,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    settings: AppSettings,
    torState: TorState,
    browserState: BrowserState,
    onBack: () -> Unit,
    onSecurityLevel: (SecurityLevel) -> Unit,
    onSaveBridges: (enabled: Boolean, transport: BridgeTransport, lines: String) -> Unit,
    onRestartTor: () -> Unit,
    onNewIdentity: () -> Unit,
    onUserscriptProof: () -> Unit,
    downloadFolderLabel: String = "App downloads folder",
    onChooseDownloadFolder: () -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    diagnostics: DiagnosticsInfo = DiagnosticsInfo(),
    onCopyLog: () -> Unit = {},
    onShareLog: () -> Unit = {},
    onClearLogs: () -> Unit = {},
    onRequestBatteryExemption: () -> Unit = {},
) {
    var clearLogsVisible by remember { mutableStateOf(false) }
    var bridgesEnabled by remember(settings.bridgesEnabled) {
        mutableStateOf(settings.bridgesEnabled)
    }
    var transport by remember(settings.bridgeTransport) {
        mutableStateOf(settings.bridgeTransport)
    }
    var bridgeLines by remember(settings.bridgeLinesText) {
        mutableStateOf(settings.bridgeLinesText)
    }
    val parsed = remember(bridgeLines) { BridgeParser.parse(bridgeLines) }
    val selectionErrors = remember(transport, parsed) {
        BridgeParser.validateSelection(transport, parsed)
    }
    val bridgesValid = !bridgesEnabled ||
        (parsed.isValid && parsed.lines.isNotEmpty() && selectionErrors.isEmpty())

    MakoaScreen(title = "Settings", onBack = onBack) {
        SectionTitle("Security level")
        SecurityLevel.entries.forEach { level ->
            val selected = settings.securityLevel == level
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                    ) { onSecurityLevel(level) },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (selected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ),
            ) {
                Row(
                    modifier = Modifier.padding(
                        horizontal = MakoaSpacing.sm,
                        vertical = MakoaSpacing.sm,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = selected,
                        onClick = null,
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = level.label,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = level.summary,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            Spacer(Modifier.height(MakoaSpacing.sm))
        }
        Text(
            text = "Level changes apply to new page loads. Reload a " +
                "page to apply them there. Userscripts and the scraper " +
                "require Standard on their sites.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(MakoaSpacing.lg))
        SectionTitle("Tor bridges")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Use bridges",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = "For networks that block Tor. Off by default. " +
                        "Saving restarts the Tor connection.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = bridgesEnabled,
                onCheckedChange = { bridgesEnabled = it },
                modifier = Modifier.semantics {
                    contentDescription = "Use bridges"
                },
            )
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Text(
            text = "Transport",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.xs))
        FlowRow {
            BridgeTransport.entries.forEach { option ->
                FilterChip(
                    selected = transport == option,
                    onClick = { transport = option },
                    label = { Text(option.label, maxLines = 1) },
                    modifier = Modifier.padding(end = MakoaSpacing.sm),
                )
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        OutlinedTextField(
            value = bridgeLines,
            onValueChange = { bridgeLines = it },
            modifier = Modifier.fillMaxWidth(),
            label = { Text("Bridge lines, one per line") },
            placeholder = {
                Text(
                    "obfs4 192.0.2.1:443 FINGERPRINT cert=… iat-mode=0",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            minLines = 3,
            maxLines = 6,
            textStyle = MaterialTheme.typography.bodyMedium.copy(
                fontFamily = FontFamily.Monospace,
            ),
            isError = bridgesEnabled && !bridgesValid,
            supportingText = {
                val message = when {
                    !bridgesEnabled -> "Bridge lines stay on this device only."
                    parsed.errors.isNotEmpty() -> parsed.errors.first()
                    parsed.lines.isEmpty() -> "Paste at least one bridge line."
                    selectionErrors.isNotEmpty() -> selectionErrors.first()
                    else -> "${parsed.lines.size} bridge line(s) ready."
                }
                Text(message)
            },
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        Button(
            onClick = { onSaveBridges(bridgesEnabled, transport, bridgeLines) },
            enabled = bridgesValid,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Save bridges and restart Tor")
        }

        Spacer(Modifier.height(MakoaSpacing.lg))
        SectionTitle("Tor connection")
        TorStatusPill(torState)
        Spacer(Modifier.height(MakoaSpacing.sm))
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onRestartTor,
                modifier = Modifier.weight(1f),
            ) {
                Text("Restart Tor", maxLines = 1)
            }
            Spacer(Modifier.size(MakoaSpacing.sm))
            Button(
                onClick = onNewIdentity,
                enabled = torState is TorState.On,
                modifier = Modifier.weight(1f),
            ) {
                Text("New identity", maxLines = 1)
            }
        }
        Spacer(Modifier.height(MakoaSpacing.xs))
        Text(
            text = "New identity gets fresh Tor circuits and clears " +
                "cookies, site storage, cache, and all tabs.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(MakoaSpacing.lg))
        SectionTitle("Downloads")
        Text(
            text = "Save folder: $downloadFolderLabel",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        Row(modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = onChooseDownloadFolder,
                modifier = Modifier.weight(1f),
            ) {
                Text("Choose folder", maxLines = 1)
            }
            Spacer(Modifier.size(MakoaSpacing.sm))
            Button(
                onClick = onOpenDownloads,
                modifier = Modifier.weight(1f),
            ) {
                Text("Downloads", maxLines = 1)
            }
        }
        Spacer(Modifier.height(MakoaSpacing.xs))
        Text(
            text = "Media downloads go through Tor only and pause " +
                "if Tor disconnects. Partial files stay in app " +
                "storage until verified complete.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(MakoaSpacing.lg))
        SectionTitle("Diagnostics")
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surface,
            ),
        ) {
            Column(modifier = Modifier.padding(MakoaSpacing.md)) {
                DiagnosticRow("App version", diagnostics.appVersion)
                DiagnosticRow("GeckoView", ComponentVersions.GECKOVIEW)
                DiagnosticRow("tor-android", ComponentVersions.TOR_ANDROID)
                DiagnosticRow("IPtProxy", ComponentVersions.IPTPROXY)
                DiagnosticRow(
                    "Bridge extension",
                    if (browserState.extensionReady) {
                        "installed ${ComponentVersions.BRIDGE_EXTENSION}"
                    } else {
                        "not ready"
                    },
                )
                DiagnosticRow("Tor bootstrap", diagnostics.torBootstrap)
                DiagnosticRow("Bridges", diagnostics.bridgesState)
                DiagnosticRow(
                    "Tor reconnects",
                    diagnostics.torReconnects.toString(),
                )
                DiagnosticRow("Last Tor event", diagnostics.torLastEvent)
                DiagnosticRow(
                    "Last new identity",
                    diagnostics.lastIdentity,
                )
                DiagnosticRow(
                    "Battery",
                    if (diagnostics.batteryUnrestricted) {
                        "unrestricted"
                    } else {
                        "restricted — may kill Tor"
                    },
                )
                if (!diagnostics.batteryUnrestricted) {
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    OutlinedButton(
                        onClick = onRequestBatteryExemption,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            "Allow unrestricted battery for Tor",
                            maxLines = 1,
                        )
                    }
                    Text(
                        text = "Recommended for long crawls: stops " +
                            "Android/OEM battery managers killing " +
                            "Tor mid-crawl. You can revoke it in " +
                            "system settings anytime.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                DiagnosticRow(
                    "Proxy prefs verified",
                    when (browserState.proxyPrefsVerified) {
                        true -> "yes"
                        false -> "NO — browsing blocked"
                        null -> "checking…"
                    },
                )
                DiagnosticRow(
                    "Native port connected",
                    if (browserState.nativePortConnected) {
                        "yes"
                    } else {
                        "no"
                    },
                )
                DiagnosticRow(
                    "Content-script pages",
                    browserState.contentScriptProofCount.toString(),
                )
                DiagnosticRow(
                    "Media detections",
                    browserState.mediaDetectionsTotal.toString(),
                )
                DiagnosticRow(
                    "Last collect path",
                    browserState.lastCollectPath ?: "none yet",
                )
                DiagnosticRow(
                    "Last bridge message",
                    browserState.lastNativeMessageType ?: "none yet",
                )
                if (browserState.lastSnapshotError != null) {
                    DiagnosticRow(
                        "Last snapshot error",
                        browserState.lastSnapshotError,
                    )
                }
                if (browserState.lastExtensionError != null) {
                    DiagnosticRow(
                        "Last extension error",
                        browserState.lastExtensionError,
                    )
                }
                DiagnosticRow(
                    "Security level",
                    browserState.securityLevel.label,
                )
                DiagnosticRow(
                    "Open tabs",
                    browserState.tabsState.tabs.size.toString(),
                )
                DiagnosticRow(
                    "Bookmarks / scripts",
                    "${diagnostics.bookmarkCount} / " +
                        diagnostics.scriptCount,
                )
                DiagnosticRow(
                    "Site configs / downloads",
                    "${diagnostics.configCount} / " +
                        diagnostics.downloadCount,
                )
                DiagnosticRow("Last crash", diagnostics.lastCrash)
                DiagnosticRow("Log location", diagnostics.logLocation)
                DiagnosticRow("Log size", diagnostics.logSize)
                if (browserState.lastError != null) {
                    DiagnosticRow("Last error", browserState.lastError)
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
                Row(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = onCopyLog,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Copy log", maxLines = 1)
                    }
                    Spacer(Modifier.size(MakoaSpacing.sm))
                    OutlinedButton(
                        onClick = onShareLog,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Share log", maxLines = 1)
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
                OutlinedButton(
                    onClick = { clearLogsVisible = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Clear logs", maxLines = 1)
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
                OutlinedButton(
                    onClick = onUserscriptProof,
                    enabled = torState is TorState.On &&
                        browserState.extensionReady,
                ) {
                    Text("Run script injection proof", maxLines = 1)
                }
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Text(
            text = "Crash and error logs are redacted (no URLs, " +
                "onion addresses, script contents, or site " +
                "configs) and stored in the app's external files " +
                "directory. Copy/share sends only that redacted " +
                "text, and only when you tap it.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )

        Spacer(Modifier.height(MakoaSpacing.lg))
        SectionTitle("About and updates")
        Text(
            text = "Makoa Browser ${diagnostics.appVersion}. " +
                "Engine and Tor versions are pinned in this APK " +
                "and never update silently: updating means " +
                "installing a newer APK, which keeps bookmarks, " +
                "scripts, and site configs when it is signed with " +
                "the same key. There is no in-app update check — " +
                "nothing phones home.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        Text(
            text = "Makoa cannot blend into the Tor Browser " +
                "crowd: a custom browser, userscripts, and " +
                "scraper automation are more fingerprintable " +
                "than stock Tor Browser. That trade is deliberate.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    if (clearLogsVisible) {
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { clearLogsVisible = false },
            title = { Text("Clear logs?") },
            text = {
                Text(
                    "The redacted crash/error logs in the app's " +
                        "external files directory will be deleted. " +
                        "Bookmarks, scripts, and configs are kept.",
                )
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        clearLogsVisible = false
                        onClearLogs()
                    },
                ) { Text("Clear logs") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = { clearLogsVisible = false },
                ) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1.4f),
        )
    }
    Spacer(Modifier.height(MakoaSpacing.xs))
}
