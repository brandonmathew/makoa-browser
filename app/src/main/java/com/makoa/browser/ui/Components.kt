package com.makoa.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaColors
import com.makoa.browser.ui.theme.MakoaSpacing

/** Shared screen scaffold: header with back + title, scrollable body. */
@Composable
fun MakoaScreen(
    title: String,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .statusBarsPadding()
                    .padding(horizontal = MakoaSpacing.sm, vertical = MakoaSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                    )
                }
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = androidx.compose.ui.text.style
                        .TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(MakoaSpacing.md),
            ) {
                content()
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onBackground,
        modifier = Modifier.semantics { heading() },
    )
    Spacer(Modifier.height(MakoaSpacing.sm))
}

@Composable
fun TorStatusPill(torState: TorState) {
    // Dot colors are theme-aware (Phase 5 contrast pass): light
    // variants fall below 3:1 on dark surfaceVariant. Luminance of
    // the active scheme decides, so screenshot tests that force
    // light/dark render the matching variant.
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val (label, color) = when (torState) {
        is TorState.On -> "Tor connected" to
            if (dark) MakoaColors.SuccessDark else MakoaColors.Success
        is TorState.Starting ->
            "Tor connecting ${torState.bootstrapPercent}%" to
                if (dark) MakoaColors.WarningDark else MakoaColors.Warning
        is TorState.Error -> "Tor error" to
            if (dark) MakoaColors.DangerDark else MakoaColors.Danger
        TorState.Stopping -> "Tor stopping" to
            if (dark) MakoaColors.WarningDark else MakoaColors.Warning
        TorState.Off -> "Tor off" to
            if (dark) MakoaColors.SlateDark else MakoaColors.Slate
    }
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.semantics {
            liveRegion = if (torState is TorState.Error) {
                LiveRegionMode.Assertive
            } else {
                LiveRegionMode.Polite
            }
        },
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
                maxLines = 1,
            )
        }
    }
}

/** Fail-closed gate shown over the page area until Tor is On. */
@Composable
fun TorGateCard(
    torState: TorState,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
                        textAlign = TextAlign.Center,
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
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Nothing loads until Tor circuits are established.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
                is TorState.Error -> {
                    Text(
                        text = "Tor could not connect",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = torState.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Browsing stays blocked. Makoa never falls " +
                            "back to a direct connection.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.md))
                    androidx.compose.material3.Button(onClick = onRetry) {
                        Text("Retry Tor connection")
                    }
                }
                else -> {
                    Text(
                        text = "Tor is off",
                        style = MaterialTheme.typography.titleLarge,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Text(
                        text = "Browsing stays blocked until Tor is connected.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(MakoaSpacing.md))
                    androidx.compose.material3.Button(onClick = onRetry) {
                        Text("Connect to Tor")
                    }
                }
            }
        }
    }
}

@Composable
fun EmptyState(title: String, body: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(
            modifier = Modifier.padding(MakoaSpacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(MakoaSpacing.xs))
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Simple OK dialog (script/scraper/auto-detect messages). */
@Composable
fun MessageDialog(title: String, message: String, onDismiss: () -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            androidx.compose.material3.TextButton(onClick = onDismiss) {
                Text("OK")
            }
        },
    )
}
