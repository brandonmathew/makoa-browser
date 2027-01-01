package com.makoa.browser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makoa.browser.bookmarks.Bookmark
import com.makoa.browser.tabs.TabsState
import com.makoa.browser.ui.theme.MakoaSpacing

@Composable
fun TabTrayScreen(
    tabsState: TabsState,
    onBack: () -> Unit,
    onSelectTab: (Long) -> Unit,
    onCloseTab: (Long) -> Unit,
    onNewTab: () -> Unit,
) {
    MakoaScreen(title = "Tabs (${tabsState.tabs.size})", onBack = onBack) {
        tabsState.tabs.forEach { tab ->
            val active = tab.id == tabsState.activeTabId
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = active,
                        role = Role.Tab,
                    ) { onSelectTab(tab.id) },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (active) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                ),
            ) {
                Row(
                    modifier = Modifier.padding(
                        start = MakoaSpacing.md,
                        top = MakoaSpacing.sm,
                        bottom = MakoaSpacing.sm,
                        end = MakoaSpacing.xs,
                    ),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = tab.displayTitle,
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (tab.url == "about:blank") {
                                "Blank page"
                            } else {
                                tab.url
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (active) {
                            Text(
                                text = "Current tab",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    IconButton(onClick = { onCloseTab(tab.id) }) {
                        Icon(
                            Icons.Filled.Close,
                            contentDescription = "Close tab ${tab.displayTitle}",
                        )
                    }
                }
            }
            Spacer(Modifier.height(MakoaSpacing.sm))
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Button(onClick = onNewTab, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Filled.Add, contentDescription = null)
            Spacer(Modifier.size(MakoaSpacing.sm))
            Text("New tab")
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Text(
            text = "Tabs are private and are not saved. Closing Makoa " +
                "discards them; bookmarks are the only pages kept.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
fun BookmarksScreen(
    bookmarks: List<Bookmark>,
    currentTitle: String,
    currentUrl: String,
    canBookmarkCurrent: Boolean,
    onBack: () -> Unit,
    onOpen: (Bookmark) -> Unit,
    onDelete: (Bookmark) -> Unit,
    onAddCurrent: () -> Unit,
) {
    MakoaScreen(title = "Bookmarks", onBack = onBack) {
        if (canBookmarkCurrent) {
            Button(onClick = onAddCurrent, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(MakoaSpacing.sm))
                Text(
                    text = "Bookmark this page",
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(MakoaSpacing.xs))
            Text(
                text = currentTitle.ifEmpty { currentUrl },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(MakoaSpacing.md))
        }
        if (bookmarks.isEmpty()) {
            EmptyState(
                title = "No bookmarks yet",
                body = "Bookmarks you save appear here. Browsing " +
                    "history is never stored.",
            )
        } else {
            bookmarks.forEach { bookmark ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { onOpen(bookmark) },
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                ) {
                    Row(
                        modifier = Modifier.padding(
                            start = MakoaSpacing.md,
                            top = MakoaSpacing.sm,
                            bottom = MakoaSpacing.sm,
                            end = MakoaSpacing.xs,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = bookmark.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = bookmark.url,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { onDelete(bookmark) }) {
                            Icon(
                                Icons.Filled.Delete,
                                contentDescription = "Delete bookmark ${bookmark.title}",
                            )
                        }
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
            }
        }
    }
}
