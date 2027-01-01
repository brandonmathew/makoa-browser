package com.makoa.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaColors
import com.makoa.browser.ui.theme.MakoaSpacing
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Browser shell. Stateless: all state comes from TorController /
 * GeckoEngine, which is what makes screenshot QA of every state
 * possible without a live engine.
 *
 * Phase 0 honesty: this shell proves Tor status, the address bar,
 * the media badge, and the spike diagnostics. Tabs, bookmarks,
 * downloads, scripts, and the scraper are later phases and are not
 * faked here.
 */
@Composable
fun MakoaShell(
    torState: TorState,
    browserState: BrowserState,
    addressText: String,
    onAddressChange: (String) -> Unit,
    onSubmitAddress: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    onNewIdentity: () -> Unit,
    onUserscriptProof: () -> Unit,
    geckoSession: GeckoSession? = null,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
                    .padding(horizontal = MakoaSpacing.md, vertical = MakoaSpacing.sm),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TorStatusPill(torState)
                    Spacer(Modifier.weight(1f))
                    MediaBadge(count = browserState.detectedMedia.size)
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
                OutlinedTextField(
                    value = addressText,
                    onValueChange = onAddressChange,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    shape = RoundedCornerShape(28.dp),
                    placeholder = { Text("Search or enter address", maxLines = 1) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = "Connection security",
                        )
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                        autoCorrectEnabled = false,
                    ),
                    keyboardActions = KeyboardActions(onGo = { onSubmitAddress() }),
                )
                if (browserState.progress in 1..99) {
                    Spacer(Modifier.height(MakoaSpacing.xs))
                    LinearProgressIndicator(
                        progress = { browserState.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (geckoSession != null) {
                    AndroidView(
                        factory = { context ->
                            GeckoView(context).apply { setSession(geckoSession) }
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    // Screenshot-QA / preview placeholder surface.
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = browserState.currentUrl,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(MakoaSpacing.md),
                        )
                    }
                }

                if (torState !is TorState.On) {
                    TorGateCard(
                        torState = torState,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(MakoaSpacing.md),
                    )
                }
            }

            Phase0Diagnostics(
                torState = torState,
                browserState = browserState,
                onUserscriptProof = onUserscriptProof,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .navigationBarsPadding()
                    .padding(horizontal = MakoaSpacing.sm, vertical = MakoaSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = browserState.canGoBack) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                }
                IconButton(onClick = onForward, enabled = browserState.canGoForward) {
                    Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = "Forward")
                }
                if (browserState.progress in 1..99) {
                    IconButton(onClick = onStop) {
                        Icon(Icons.Filled.Close, contentDescription = "Stop loading")
                    }
                } else {
                    IconButton(onClick = onReload) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Reload")
                    }
                }
                Spacer(Modifier.weight(1f))
                TextButton(
                    onClick = onNewIdentity,
                    enabled = torState is TorState.On,
                ) {
                    Text("New identity")
                }
            }
        }
    }
}

@Composable
private fun TorStatusPill(torState: TorState) {
    val (label, color) = when (torState) {
        is TorState.On -> "Tor connected" to MakoaColors.Success
        is TorState.Starting -> "Tor connecting ${torState.bootstrapPercent}%" to
            MakoaColors.Warning
        is TorState.Error -> "Tor error" to MakoaColors.Danger
        TorState.Stopping -> "Tor stopping" to MakoaColors.Warning
        TorState.Off -> "Tor off" to MakoaColors.Slate
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Row(
            modifier = Modifier.padding(
                horizontal = MakoaSpacing.sm + MakoaSpacing.xs,
                vertical = MakoaSpacing.xs + 2.dp,
            ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(color),
            )
            Spacer(Modifier.size(MakoaSpacing.sm))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}

@Composable
private fun MediaBadge(count: Int) {
    BadgedBox(
        badge = {
            if (count > 0) {
                Badge { Text(count.toString()) }
            }
        },
    ) {
        Icon(
            imageVector = Icons.Filled.PlayArrow,
            contentDescription = "Detected media",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(28.dp),
        )
    }
}

@Composable
private fun TorGateCard(torState: TorState, modifier: Modifier = Modifier) {
    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(MakoaSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            when (torState) {
                is TorState.Starting -> {
                    CircularProgressIndicator()
                    Spacer(Modifier.height(MakoaSpacing.md))
                    Text(
                        text = "Connecting to Tor",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Spacer(Modifier.height(MakoaSpacing.xs))
                    Text(
                        text = "Bootstrap ${torState.bootstrapPercent}%" +
                            if (torState.summary.isNotEmpty()) {
                                " — ${torState.summary}"
                            } else {
                                ""
                            },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Nothing loads until Tor circuits are established.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                is TorState.Error -> {
                    Text(
                        text = "Tor could not connect",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.error,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = torState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Browsing stays blocked. Makoa never falls back to a direct connection.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> {
                    Text(
                        text = "Tor is off",
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Browsing stays blocked until Tor is connected.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

/**
 * Phase 0 spike diagnostics. This card is temporary scaffolding for
 * verifying the risky APIs on device; it is replaced by real
 * browser UI (tabs/media/downloads) in later phases.
 */
@Composable
private fun Phase0Diagnostics(
    torState: TorState,
    browserState: BrowserState,
    onUserscriptProof: () -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MakoaSpacing.md, vertical = MakoaSpacing.sm),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
    ) {
        Column(modifier = Modifier.padding(MakoaSpacing.md)) {
            Text(
                text = "Phase 0 spike — not a usable browser yet",
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(Modifier.height(MakoaSpacing.xs))
            DiagnosticRow(
                label = "Proxy prefs verified",
                value = when (browserState.proxyPrefsVerified) {
                    true -> "yes"
                    false -> "NO — browsing blocked"
                    null -> "checking…"
                },
            )
            DiagnosticRow(
                label = "Bridge extension",
                value = if (browserState.extensionReady) "installed" else "not ready",
            )
            DiagnosticRow(
                label = "Content-script proof",
                value = "${browserState.contentScriptProofCount} page(s)",
            )
            DiagnosticRow(
                label = "Detected media",
                value = browserState.detectedMedia.size.toString(),
            )
            DiagnosticRow(
                label = "Userscript injection proof",
                value = if (browserState.userscriptProofReceived) "received" else "not run",
            )
            if (browserState.lastError != null) {
                DiagnosticRow(label = "Last error", value = browserState.lastError)
            }
            Spacer(Modifier.height(MakoaSpacing.sm))
            Button(
                onClick = onUserscriptProof,
                enabled = torState is TorState.On && browserState.extensionReady,
            ) {
                Text("Run script injection proof")
            }
        }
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
