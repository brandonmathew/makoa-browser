package com.makoa.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import com.makoa.browser.gecko.BrowserState
import com.makoa.browser.search.SearchEngine
import com.makoa.browser.settings.SecurityLevel
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaSpacing
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoView

/**
 * Browser shell: stateless, all state from TorController /
 * GeckoEngine / settings, for screenshot QA of every state.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MakoaShell(
    torState: TorState,
    browserState: BrowserState,
    addressText: String,
    isBookmarked: Boolean,
    onAddressChange: (String) -> Unit,
    onSubmitAddress: () -> Unit,
    onBack: () -> Unit,
    onForward: () -> Unit,
    onReload: () -> Unit,
    onStop: () -> Unit,
    onNewTab: () -> Unit,
    onOpenTabs: () -> Unit,
    onToggleBookmark: () -> Unit,
    onOpenBookmarks: () -> Unit,
    onOpenSettings: () -> Unit,
    onDesktopMode: (Boolean) -> Unit,
    onShare: () -> Unit,
    onCopyUrl: () -> Unit,
    onFind: (String, Boolean) -> Unit,
    onClearFind: () -> Unit,
    onNewIdentity: () -> Unit,
    onRetryTor: () -> Unit,
    onDownloadMedia: (com.makoa.browser.media.DetectedMedia) -> Unit = {},
    onCopyMediaUrl: (com.makoa.browser.media.DetectedMedia) -> Unit = {},
    onOpenMediaUrl: (com.makoa.browser.media.DetectedMedia) -> Unit = {},
    onOpenDownloads: () -> Unit = {},
    onOpenScraper: () -> Unit = {},
    onOpenScripts: () -> Unit = {},
    scriptMenuCommands: List<com.makoa.browser.userscripts
        .ScriptMenuCommand> = emptyList(),
    onScriptMenuCommand: (com.makoa.browser.userscripts
        .ScriptMenuCommand) -> Unit = {},
    geckoSession: GeckoSession? = null,
    initialFindVisible: Boolean = false,
    initialFindText: String = "",
    initialMenuOpen: Boolean = false,
    initialMediaVisible: Boolean = false,
    initialNewIdentityVisible: Boolean = false,
) {
    val tab = browserState.activeTab
    var menuOpen by remember(initialMenuOpen) { mutableStateOf(initialMenuOpen) }
    var findVisible by remember(initialFindVisible) {
        mutableStateOf(initialFindVisible)
    }
    var findText by remember(initialFindText) { mutableStateOf(initialFindText) }
    var mediaVisible by remember(initialMediaVisible) {
        mutableStateOf(initialMediaVisible)
    }
    var newIdentityVisible by remember(initialNewIdentityVisible) {
        mutableStateOf(initialNewIdentityVisible)
    }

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
                // FlowRow: at large font the pills + media badge
                // wrap instead of clipping (Phase 5 QA).
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.Center,
                ) {
                  Row(verticalAlignment = Alignment.CenterVertically) {
                    TorStatusPill(torState)
                    if ((browserState.scraperStandardOverride ||
                            browserState.userscriptStandardOverride) &&
                        browserState.securityLevel != SecurityLevel.STANDARD
                    ) {
                        Spacer(Modifier.size(MakoaSpacing.sm))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            modifier = Modifier.semantics {
                                contentDescription =
                                    "Standard security level forced " +
                                        "for scraper and userscript"
                            },
                        ) {
                            Text(
                                text = when {
                                    browserState.scraperStandardOverride &&
                                        browserState
                                            .userscriptStandardOverride ->
                                        "Standard (both)"
                                    browserState
                                        .userscriptStandardOverride ->
                                        "Standard (script)"
                                    else -> "Standard (scraper)"
                                },
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(
                                    horizontal = MakoaSpacing.sm + MakoaSpacing.xs,
                                    vertical = MakoaSpacing.xs + 2.dp,
                                ),
                                maxLines = 1,
                            )
                        }
                    } else if (
                        browserState.securityLevel != SecurityLevel.STANDARD
                    ) {
                        Spacer(Modifier.size(MakoaSpacing.sm))
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                        ) {
                            Text(
                                text = browserState.securityLevel.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(
                                    horizontal = MakoaSpacing.sm + MakoaSpacing.xs,
                                    vertical = MakoaSpacing.xs + 2.dp,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                  }
                    MediaBadge(
                        count = tab.detectedMedia.size,
                        onClick = { mediaVisible = true },
                    )
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = addressText,
                        onValueChange = onAddressChange,
                        modifier = Modifier
                            .weight(1f)
                            .semantics {
                                contentDescription =
                                    "Address or search"
                            },
                        singleLine = true,
                        shape = RoundedCornerShape(28.dp),
                        placeholder = {
                            Text("Search or enter address", maxLines = 1)
                        },
                        leadingIcon = {
                            // HTTP clearnet must not show a
                            // padlock (Phase 5 audit).
                            val secure = SearchEngine.isOnion(tab.url) ||
                                tab.url.startsWith("https://")
                            val insecure =
                                tab.url.startsWith("http://") && !secure
                            Icon(
                                imageVector = when {
                                    secure -> Icons.Filled.Lock
                                    insecure -> Icons.Filled.Warning
                                    else -> Icons.Filled.Search
                                },
                                contentDescription = when {
                                    SearchEngine.isOnion(tab.url) ->
                                        "Onion service"
                                    tab.url.startsWith("https://") ->
                                        "Secure connection"
                                    insecure -> "Not secure"
                                    else -> "Search"
                                },
                                tint = if (insecure) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme
                                        .onSurfaceVariant
                                },
                            )
                        },
                        trailingIcon = {
                            IconButton(onClick = onToggleBookmark) {
                                Icon(
                                    imageVector = Icons.Filled.Star,
                                    tint = if (isBookmarked) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    contentDescription = if (isBookmarked) {
                                        "Remove bookmark"
                                    } else {
                                        "Bookmark this page"
                                    },
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Uri,
                            imeAction = ImeAction.Go,
                            autoCorrectEnabled = false,
                        ),
                        keyboardActions = KeyboardActions(
                            onGo = { onSubmitAddress() },
                        ),
                    )
                    Box {
                        IconButton(onClick = { menuOpen = true }) {
                            Icon(
                                Icons.Filled.MoreVert,
                                contentDescription = "Browser menu",
                            )
                        }
                        DropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text("New tab") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Add, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    onNewTab()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Bookmarks") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Star, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenBookmarks()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Downloads") },
                                leadingIcon = {
                                    Icon(Icons.Filled.PlayArrow, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenDownloads()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Scraper") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Refresh, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenScraper()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Userscripts") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Edit, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    onOpenScripts()
                                },
                            )
                            if (scriptMenuCommands.isNotEmpty()) {
                                HorizontalDivider()
                                scriptMenuCommands.forEach { command ->
                                    DropdownMenuItem(
                                        text = {
                                            Text(
                                                command.label,
                                                maxLines = 1,
                                                overflow =
                                                    TextOverflow.Ellipsis,
                                            )
                                        },
                                        leadingIcon = {
                                            Icon(
                                                Icons.Filled.PlayArrow,
                                                contentDescription = null,
                                            )
                                        },
                                        onClick = {
                                            menuOpen = false
                                            onScriptMenuCommand(command)
                                        },
                                    )
                                }
                            }
                            DropdownMenuItem(
                                text = { Text("Find in page") },
                                leadingIcon = {
                                    Icon(Icons.Filled.Search, contentDescription = null)
                                },
                                onClick = {
                                    menuOpen = false
                                    findVisible = true
                                },
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (tab.desktopMode) {
                                            "Desktop site: on"
                                        } else {
                                            "Desktop site: off"
                                        },
                                    )
                                },
                                leadingIcon = {
                                    if (tab.desktopMode) {
                                        Icon(Icons.Filled.Check, contentDescription = null)
                                    }
                                },
                                onClick = {
                                    menuOpen = false
                                    onDesktopMode(!tab.desktopMode)
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Share link") },
                                onClick = {
                                    menuOpen = false
                                    onShare()
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Copy link") },
                                onClick = {
                                    menuOpen = false
                                    onCopyUrl()
                                },
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("New identity") },
                                enabled = torState is TorState.On,
                                onClick = {
                                    menuOpen = false
                                    newIdentityVisible = true
                                },
                            )
                            DropdownMenuItem(
                                text = { Text("Settings") },
                                onClick = {
                                    menuOpen = false
                                    onOpenSettings()
                                },
                            )
                        }
                    }
                }
                if (tab.isLoading) {
                    Spacer(Modifier.height(MakoaSpacing.xs))
                    LinearProgressIndicator(
                        progress = { tab.progress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (tab.lastError != null && torState is TorState.On) {
                    Spacer(Modifier.height(MakoaSpacing.xs))
                    Text(
                        text = tab.lastError,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (findVisible) {
                FindBar(
                    findText = findText,
                    onFindTextChange = {
                        findText = it
                        onFind(it, true)
                    },
                    resultLabel = when (tab.findFound) {
                        null -> ""
                        true -> "${tab.findCurrent} of ${tab.findTotal}"
                        false -> "No matches"
                    },
                    onPrevious = { onFind(findText, false) },
                    onNext = { onFind(findText, true) },
                    onClose = {
                        findVisible = false
                        findText = ""
                        onClearFind()
                    },
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) {
                if (geckoSession != null) {
                    AndroidView(
                        factory = { context -> GeckoView(context) },
                        update = { view ->
                            if (view.session !== geckoSession) {
                                view.setSession(geckoSession)
                            }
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
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(MakoaSpacing.md),
                        ) {
                            Text(
                                text = tab.displayTitle,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onBackground,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = tab.url,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                if (torState !is TorState.On) {
                    TorGateCard(
                        torState = torState,
                        onRetry = onRetryTor,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(MakoaSpacing.md),
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surface)
                    .navigationBarsPadding()
                    .padding(horizontal = MakoaSpacing.sm, vertical = MakoaSpacing.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onBack, enabled = tab.canGoBack) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                    )
                }
                IconButton(onClick = onForward, enabled = tab.canGoForward) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowForward,
                        contentDescription = "Forward",
                    )
                }
                if (tab.isLoading) {
                    IconButton(onClick = onStop) {
                        Icon(Icons.Filled.Close, contentDescription = "Stop loading")
                    }
                } else {
                    IconButton(onClick = onReload) {
                        Icon(Icons.Filled.Refresh, contentDescription = "Reload")
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onNewTab) {
                    Icon(Icons.Filled.Add, contentDescription = "New tab")
                }
                TabCountButton(
                    count = browserState.tabsState.tabs.size,
                    onClick = onOpenTabs,
                )
            }
        }
    }

    if (mediaVisible) {
        MediaListDialog(
            media = browserState.activeTab.detectedMedia,
            onDismiss = { mediaVisible = false },
            onDownload = { media ->
                mediaVisible = false
                onDownloadMedia(media)
            },
            onCopyUrl = onCopyMediaUrl,
            onOpenUrl = { media ->
                mediaVisible = false
                onOpenMediaUrl(media)
            },
            onOpenDownloads = {
                mediaVisible = false
                onOpenDownloads()
            },
        )
    }

    if (newIdentityVisible) {
        AlertDialog(
            onDismissRequest = { newIdentityVisible = false },
            title = { Text("New identity?") },
            text = {
                Text(
                    "This gets fresh Tor circuits and clears cookies, " +
                        "site storage, cache, and all open tabs. " +
                        "Bookmarks, scripts, and site configs are kept.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        newIdentityVisible = false
                        onNewIdentity()
                    },
                ) { Text("New identity") }
            },
            dismissButton = {
                TextButton(onClick = { newIdentityVisible = false }) {
                    Text("Cancel")
                }
            },
        )
    }
}

@Composable
private fun FindBar(
    findText: String,
    onFindTextChange: (String) -> Unit,
    resultLabel: String,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = MakoaSpacing.md, vertical = MakoaSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = findText,
            onValueChange = onFindTextChange,
            modifier = Modifier
                .weight(1f)
                .semantics { contentDescription = "Find in page" },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            placeholder = { Text("Find in page", maxLines = 1) },
            keyboardOptions = KeyboardOptions(
                imeAction = ImeAction.Search,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(onSearch = { onNext() }),
        )
        if (resultLabel.isNotEmpty()) {
            Spacer(Modifier.size(MakoaSpacing.sm))
            Text(
                text = resultLabel,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.semantics {
                    liveRegion = LiveRegionMode.Polite
                },
            )
        }
        IconButton(onClick = onPrevious) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Previous match",
            )
        }
        IconButton(onClick = onNext) {
            Icon(
                Icons.AutoMirrored.Filled.ArrowForward,
                contentDescription = "Next match",
            )
        }
        IconButton(onClick = onClose) {
            Icon(Icons.Filled.Close, contentDescription = "Close find")
        }
    }
}

@Composable
private fun TabCountButton(count: Int, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(48.dp)
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                contentDescription = "Open tabs, $count open"
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .border(
                    width = 2.dp,
                    color = MaterialTheme.colorScheme.onSurface,
                    shape = RoundedCornerShape(8.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = count.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun MediaBadge(count: Int, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        BadgedBox(
            modifier = Modifier.padding(top = 6.dp, end = 6.dp),
            badge = {
                if (count > 0) {
                    Badge(
                        containerColor = MaterialTheme
                            .colorScheme.primary,
                        contentColor = MaterialTheme
                            .colorScheme.onPrimary,
                        modifier = Modifier.clearAndSetSemantics {},
                    ) { Text(count.toString()) }
                }
            },
        ) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = "Detected media ($count)",
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
