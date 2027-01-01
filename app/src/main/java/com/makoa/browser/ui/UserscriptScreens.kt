package com.makoa.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.makoa.browser.ui.theme.MakoaSpacing
import com.makoa.browser.userscripts.InstallReview
import com.makoa.browser.userscripts.InstalledScript
import com.makoa.browser.userscripts.PermissionChoice
import com.makoa.browser.userscripts.ScriptConsoleEntry
import com.makoa.browser.userscripts.ScriptPermission
import com.makoa.browser.userscripts.ScriptPermissionRecord
import com.makoa.browser.userscripts.ScriptPermissionRequest
import com.makoa.browser.userscripts.ScriptStorageRecord

/**
 * Userscript manager, detail/settings, install review and
 * permission prompt. Stateless screens for screenshot QA.
 * Scripts run with full power (Brandon's decision); these screens
 * make grants and native permissions visible, never hidden.
 */

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InstallUrlDialogBody(
    url: String,
    onUrlChange: (String) -> Unit,
) {
    Column {
        Text(
            text = "Fetched over Tor only. You will review " +
                "the script, grants and @require files " +
                "before it installs.",
            style = MaterialTheme.typography.bodyMedium,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        OutlinedTextField(
            value = url,
            onValueChange = onUrlChange,
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            label = { Text("Script URL") },
            placeholder = {
                Text(
                    "https://example.com/script.user.js",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
        )
    }
}

@Composable
fun ScriptManagerScreen(
    scripts: List<InstalledScript>,
    torReady: Boolean,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onImport: () -> Unit,
    onInstallUrl: (String) -> Unit,
    onEdit: (InstalledScript) -> Unit,
    onDetail: (InstalledScript) -> Unit,
    onToggle: (InstalledScript, Boolean) -> Unit,
    onDelete: (InstalledScript) -> Unit,
    onCheckUpdate: (InstalledScript) -> Unit,
    initialUrlDialogVisible: Boolean = false,
    initialDeleteTarget: InstalledScript? = null,
) {
    var urlDialogVisible by remember(initialUrlDialogVisible) {
        mutableStateOf(initialUrlDialogVisible)
    }
    var installUrl by remember { mutableStateOf("") }
    var deleteTarget by remember(initialDeleteTarget) {
        mutableStateOf(initialDeleteTarget)
    }

    MakoaScreen(title = "Userscripts", onBack = onBack) {
        Text(
            text = "Tampermonkey-style scripts. They run with full " +
                "power on matched sites and can make your session " +
                "more fingerprintable — that tradeoff is yours. " +
                "Native powers (downloads, new identity, media " +
                "list, notifications) still ask per script.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.md))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
            verticalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        ) {
            Button(onClick = onNew) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(MakoaSpacing.xs))
                Text("New script")
            }
            OutlinedButton(onClick = onImport) {
                Text("Import .user.js")
            }
            OutlinedButton(onClick = { urlDialogVisible = true }) {
                Text("Install from URL")
            }
        }
        if (!torReady) {
            Spacer(Modifier.height(MakoaSpacing.sm))
            Text(
                text = "Tor is not connected: installing or updating " +
                    "from a URL, and fetching @require files, will " +
                    "wait/fail closed. Nothing is fetched direct.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Spacer(Modifier.height(MakoaSpacing.md))

        if (scripts.isEmpty()) {
            EmptyState(
                title = "No userscripts yet",
                body = "Write one in the editor, import a " +
                    ".user.js file, or install from a URL. " +
                    "Every install shows a review of matches, " +
                    "grants and @require files first.",
            )
        } else {
            scripts.forEach { script ->
                ScriptCard(
                    script = script,
                    onEdit = { onEdit(script) },
                    onDetail = { onDetail(script) },
                    onToggle = { onToggle(script, it) },
                    onDelete = { deleteTarget = script },
                    onCheckUpdate = { onCheckUpdate(script) },
                )
                Spacer(Modifier.height(MakoaSpacing.sm))
            }
        }
    }

    if (urlDialogVisible) {
        AlertDialog(
            onDismissRequest = { urlDialogVisible = false },
            title = { Text("Install from URL") },
            text = {
                InstallUrlDialogBody(
                    url = installUrl,
                    onUrlChange = { installUrl = it },
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        urlDialogVisible = false
                        onInstallUrl(installUrl.trim())
                    },
                    enabled = installUrl.isNotBlank(),
                ) { Text("Fetch and review") }
            },
            dismissButton = {
                TextButton(onClick = { urlDialogVisible = false }) {
                    Text("Cancel")
                }
            },
        )
    }

    deleteTarget?.let { script ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete script?") },
            text = {
                Text(
                    "\"${script.metadata.name}\" and its stored " +
                        "data, permissions and console will be " +
                        "deleted from this device.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTarget = null
                        onDelete(script)
                    },
                ) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleteTarget = null }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ScriptCard(
    script: InstalledScript,
    onEdit: () -> Unit,
    onDetail: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onDelete: () -> Unit,
    onCheckUpdate: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
    ) {
        Column(modifier = Modifier.padding(MakoaSpacing.md)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = script.metadata.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = "v${script.metadata.version} · " +
                            script.metadata.runAt.label,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                        maxLines = 1,
                    )
                }
                Switch(
                    checked = script.enabled,
                    onCheckedChange = onToggle,
                    modifier = Modifier.semantics {
                        contentDescription =
                            "Enable ${script.metadata.name}"
                    },
                )
            }
            if (script.metadata.description.isNotBlank()) {
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = script.metadata.description,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(MakoaSpacing.xs))
            Text(
                text = script.metadata.matchSummary,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (script.hashMismatch) {
                Spacer(Modifier.height(MakoaSpacing.xs))
                Text(
                    text = "Source does not match its pinned hash — " +
                        "this script will not run. Reinstall it.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Spacer(Modifier.height(MakoaSpacing.sm))
            FlowRow(
                horizontalArrangement =
                    Arrangement.spacedBy(MakoaSpacing.xs),
                verticalArrangement =
                    Arrangement.spacedBy(MakoaSpacing.xs),
            ) {
                TextButton(onClick = onEdit) {
                    Icon(Icons.Filled.Edit, contentDescription = null)
                    Spacer(Modifier.size(MakoaSpacing.xs))
                    Text("Edit")
                }
                TextButton(onClick = onDetail) { Text("Details") }
                if (script.metadata.updateUrl.isNotBlank() ||
                    script.metadata.downloadUrl.isNotBlank()
                ) {
                    TextButton(onClick = onCheckUpdate) {
                        Icon(
                            Icons.Filled.Refresh,
                            contentDescription = null,
                        )
                        Spacer(Modifier.size(MakoaSpacing.xs))
                        Text("Check update")
                    }
                }
                TextButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = null)
                    Spacer(Modifier.size(MakoaSpacing.xs))
                    Text("Delete")
                }
            }
        }
    }
}

@Composable
fun ScriptDetailScreen(
    script: InstalledScript,
    storage: List<ScriptStorageRecord>,
    permissionRecords: List<ScriptPermissionRecord>,
    console: List<ScriptConsoleEntry>,
    notificationsGranted: Boolean,
    onBack: () -> Unit,
    onEdit: () -> Unit,
    onToggle: (Boolean) -> Unit,
    onCheckUpdate: () -> Unit,
    onClearStorage: () -> Unit,
    onDeleteStorageKey: (String) -> Unit,
    onRevokePermission: (String) -> Unit,
    onClearConsole: () -> Unit,
    onRequestNotifications: () -> Unit,
) {
    val meta = script.metadata
    val approved = permissionRecords.map { it.permission }.toSet()
    MakoaScreen(title = meta.name, onBack = onBack) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Version ${meta.version} · ${meta.runAt.label}",
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = if (script.enabled) "Enabled" else "Disabled",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(
                checked = script.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics {
                    contentDescription = "Enable ${meta.name}"
                },
            )
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Row(
            horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        ) {
            Button(onClick = onEdit) { Text("Edit script") }
            if (meta.updateUrl.isNotBlank() ||
                meta.downloadUrl.isNotBlank()
            ) {
                OutlinedButton(onClick = onCheckUpdate) {
                    Text("Check update")
                }
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))

        SectionTitle("About")
        DetailRow("Namespace", meta.namespace.ifBlank { "—" })
        if (meta.description.isNotBlank()) {
            DetailRow("Description", meta.description)
        }
        if (meta.author.isNotBlank()) DetailRow("Author", meta.author)
        DetailRow("Origin", script.origin)
        DetailRow(
            "Source hash (SHA-256)",
            script.sourceSha256.take(16) + "…",
        )
        if (script.hashMismatch) {
            Text(
                text = "Hash mismatch: stored source was changed " +
                    "outside the editor. The script will not run.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(MakoaSpacing.sm))
        }
        DetailRow("Runs on", meta.matchSummary)
        if (meta.excludes.isNotEmpty() ||
            meta.excludeMatches.isNotEmpty()
        ) {
            DetailRow(
                "Excluded",
                (meta.excludes + meta.excludeMatches)
                    .joinToString(", "),
            )
        }
        DetailRow(
            "Grants",
            meta.grants.ifEmpty { listOf("none declared") }
                .joinToString(", "),
        )
        if (meta.unknownGrants.isNotEmpty()) {
            Text(
                text = "Unknown grants (ignored): " +
                    meta.unknownGrants.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(MakoaSpacing.sm))
        }
        if (meta.requires.isNotEmpty()) {
            DetailRow("@require", meta.requires.joinToString("\n"))
        }
        if (meta.resources.isNotEmpty()) {
            DetailRow(
                "@resource",
                meta.resources.joinToString("\n") {
                    "${it.name} — ${it.url}"
                },
            )
        }
        if (meta.connects.isNotEmpty()) {
            DetailRow("@connect", meta.connects.joinToString(", "))
        }

        Spacer(Modifier.height(MakoaSpacing.md))
        SectionTitle("Native permissions")
        Text(
            text = "Asked on first use, remembered only if you " +
                "choose Always. Revoke any of them here.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        val requested = meta.requestedPermissions
        if (requested.isEmpty() &&
            approved.none { it.startsWith("connect:") }
        ) {
            Text(
                text = "This script declares no native-power APIs.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        requested.forEach { permission ->
            PermissionRow(
                label = permission.label,
                detail = permission.detail,
                approved = permission.id in approved,
                onRevoke = { onRevokePermission(permission.id) },
            )
        }
        approved.filter { it.startsWith("connect:") }.forEach { entry ->
            PermissionRow(
                label = "Connect to ${entry.removePrefix("connect:")}",
                detail = "Approved GM_xmlhttpRequest host " +
                    "(through Tor).",
                approved = true,
                onRevoke = { onRevokePermission(entry) },
            )
        }
        if (ScriptPermission.NOTIFICATIONS in requested &&
            !notificationsGranted
        ) {
            Spacer(Modifier.height(MakoaSpacing.sm))
            Text(
                text = "Android notification permission is not " +
                    "granted, so GM_notification will fail.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(MakoaSpacing.xs))
            OutlinedButton(onClick = onRequestNotifications) {
                Text("Allow notifications")
            }
        }

        Spacer(Modifier.height(MakoaSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                SectionTitle("Stored data (GM values)")
            }
            if (storage.isNotEmpty()) {
                TextButton(onClick = onClearStorage) {
                    Text("Clear all")
                }
            }
        }
        if (storage.isEmpty()) {
            Text(
                text = "Nothing stored yet.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            storage.forEach { record ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = record.key,
                            style = MaterialTheme.typography.bodyLarge,
                            fontFamily = FontFamily.Monospace,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = record.valueJson,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = { onDeleteStorageKey(record.key) },
                    ) {
                        Icon(
                            Icons.Filled.Delete,
                            contentDescription = "Delete ${record.key}",
                        )
                    }
                }
                HorizontalDivider()
            }
        }

        Spacer(Modifier.height(MakoaSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier.weight(1f)) {
                SectionTitle("Console")
            }
            if (console.isNotEmpty()) {
                TextButton(onClick = onClearConsole) { Text("Clear") }
            }
        }
        Text(
            text = "The script's own output, on-device only. " +
                "File logs never contain console content.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
        if (console.isEmpty()) {
            Text(
                text = "No console output yet.",
                style = MaterialTheme.typography.bodyMedium,
            )
        } else {
            console.take(100).forEach { entry ->
                Text(
                    text = "[${entry.level}] ${entry.message}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    color = if (entry.level == "error") {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.onBackground
                    },
                )
                Spacer(Modifier.height(MakoaSpacing.xs))
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(MakoaSpacing.sm))
    }
}

@Composable
private fun PermissionRow(
    label: String,
    detail: String,
    approved: Boolean,
    onRevoke: () -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = detail,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = if (approved) "Approved" else "Not approved yet",
                style = MaterialTheme.typography.labelLarge,
                color = if (approved) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
        if (approved) {
            TextButton(onClick = onRevoke) { Text("Revoke") }
        }
    }
    Spacer(Modifier.height(MakoaSpacing.sm))
}

@Composable
fun ScriptInstallReviewScreen(
    review: InstallReview,
    onBack: () -> Unit,
    onConfirm: () -> Unit,
) {
    val meta = review.metadata
    MakoaScreen(
        title = if (review.isUpdate) {
            "Review update"
        } else {
            "Review install"
        },
        onBack = onBack,
    ) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
        ) {
            Text(
                text = "Userscripts run with full power on matched " +
                    "sites. Only install scripts you trust and " +
                    "have reviewed. Native powers still ask first.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.padding(MakoaSpacing.md),
            )
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Text(
            text = meta.name,
            style = MaterialTheme.typography.titleLarge,
        )
        Text(
            text = buildString {
                append("Version ${meta.version}")
                review.existingVersion?.let {
                    append(" (installed: $it)")
                }
                append(" · ${meta.runAt.label}")
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (meta.description.isNotBlank()) {
            Spacer(Modifier.height(MakoaSpacing.xs))
            Text(
                text = meta.description,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        DetailRow("Origin", review.origin)
        DetailRow("Runs on", meta.matchSummary)
        if (meta.excludes.isNotEmpty() ||
            meta.excludeMatches.isNotEmpty()
        ) {
            DetailRow(
                "Excluded",
                (meta.excludes + meta.excludeMatches)
                    .joinToString(", "),
            )
        }
        DetailRow(
            "Grants",
            meta.grants.ifEmpty { listOf("none declared") }
                .joinToString(", "),
        )
        if (review.addedGrants.isNotEmpty()) {
            Text(
                text = "New grants in this update: " +
                    review.addedGrants.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
            Spacer(Modifier.height(MakoaSpacing.sm))
        }
        if (review.nativePermissions.isNotEmpty()) {
            DetailRow(
                "Native powers it may ask for",
                review.nativePermissions.joinToString("\n") {
                    "• ${it.label}"
                },
            )
        }
        if (meta.connects.isNotEmpty()) {
            DetailRow(
                "May connect to (@connect)",
                meta.connects.joinToString(", "),
            )
        }
        DetailRow(
            "Source",
            "${review.sourceSizeBytes} bytes · SHA-256 " +
                review.sourceSha256.take(16) + "…" +
                if (review.hashChanged) {
                    " (changed from installed)"
                } else {
                    ""
                },
        )
        if (review.requires.isNotEmpty()) {
            SectionTitle("@require / @resource (fetched over Tor)")
            review.requires.forEach { require ->
                Text(
                    text = (if (require.isResource) {
                        "Resource ${require.name}: "
                    } else {
                        ""
                    }) + require.url,
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                )
                Text(
                    text = "${require.sizeBytes} bytes · SHA-256 " +
                        require.sha256.take(16) +
                        "… · cached and hash-pinned, never " +
                        "re-fetched at runtime",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(MakoaSpacing.sm))
            }
        }
        SectionTitle("Source preview")
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 320.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(MakoaSpacing.sm),
        ) {
            Text(
                text = review.source,
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState()),
            )
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Row(
            horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        ) {
            Button(onClick = onConfirm) {
                Text(if (review.isUpdate) "Apply update" else "Install")
            }
            OutlinedButton(onClick = onBack) { Text("Cancel") }
        }
    }
}

@Composable
fun ScriptInstallLoadingScreen(message: String, onBack: () -> Unit) {
    MakoaScreen(title = "Userscripts", onBack = onBack) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(MakoaSpacing.lg))
            CircularProgressIndicator()
            Spacer(Modifier.height(MakoaSpacing.md))
            Text(
                text = message,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
    }
}

@Composable
fun ScriptInstallFailedScreen(message: String, onBack: () -> Unit) {
    MakoaScreen(title = "Userscripts", onBack = onBack) {
        EmptyState(
            title = "Could not install",
            body = message,
        )
        Spacer(Modifier.height(MakoaSpacing.md))
        Button(onClick = onBack) { Text("Back to scripts") }
    }
}

/** Native-power prompt: Allow once / Always / Deny. */
@Composable
fun ScriptPermissionDialog(
    request: ScriptPermissionRequest,
    onChoice: (PermissionChoice) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onChoice(PermissionChoice.DENY) },
        title = { Text(request.label) },
        text = {
            Column {
                Text(
                    text = "\"${request.scriptName}\" is asking " +
                        "for a native power.",
                    style = MaterialTheme.typography.bodyLarge,
                )
                if (request.detail.isNotBlank()) {
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = request.detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme
                            .onSurfaceVariant,
                    )
                }
            }
        },
        confirmButton = {
            Column {
                TextButton(
                    onClick = { onChoice(PermissionChoice.ALLOW_ONCE) },
                ) { Text("Allow once") }
                TextButton(
                    onClick = {
                        onChoice(PermissionChoice.ALLOW_ALWAYS)
                    },
                ) { Text("Always allow") }
                TextButton(
                    onClick = { onChoice(PermissionChoice.DENY) },
                ) { Text("Deny") }
            }
        },
    )
}
