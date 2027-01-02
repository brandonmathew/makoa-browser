package com.makoa.browser.ui

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.makoa.browser.media.MediaKind
import com.makoa.browser.scraper.AutoDetectProposal
import com.makoa.browser.scraper.CrawlMode
import com.makoa.browser.scraper.CrawlPhase
import com.makoa.browser.scraper.CrawlProgress
import com.makoa.browser.scraper.CrawlResumeState
import com.makoa.browser.scraper.DryRunResult
import com.makoa.browser.scraper.HlsQualityRule
import com.makoa.browser.scraper.ListingMode
import com.makoa.browser.scraper.MediaRule
import com.makoa.browser.scraper.SiteConfig
import com.makoa.browser.scraper.SiteConfigValidator
import com.makoa.browser.tor.TorState
import com.makoa.browser.ui.theme.MakoaSpacing

// --- Shared bits -----------------------------------------------------

@Composable
private fun NoteCard(text: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.secondaryContainer,
        ),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(MakoaSpacing.md),
        )
    }
    Spacer(Modifier.height(MakoaSpacing.md))
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier.fillMaxWidth(),
    singleLine: Boolean = true,
    keyboardType: KeyboardType = KeyboardType.Text,
    supporting: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier,
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        shape = RoundedCornerShape(12.dp),
        label = { Text(label, maxLines = 1) },
        supportingText = supporting?.let {
            { Text(it) }
        },
        keyboardOptions = KeyboardOptions(
            keyboardType = keyboardType,
            autoCorrectEnabled = false,
        ),
    )
    Spacer(Modifier.height(MakoaSpacing.sm))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceRow(
    label: String,
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(MakoaSpacing.xs))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MakoaSpacing.xs),
    ) {
        options.forEach { (value, text) ->
            FilterChip(
                selected = value == selected,
                onClick = { onSelect(value) },
                label = { Text(text, maxLines = 1) },
            )
        }
    }
    Spacer(Modifier.height(MakoaSpacing.sm))
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun KindChoiceRow(
    selected: Set<MediaKind>,
    onToggle: (MediaKind) -> Unit,
) {
    Text(
        text = "Allowed media",
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    Spacer(Modifier.height(MakoaSpacing.xs))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        verticalArrangement = Arrangement.spacedBy(MakoaSpacing.xs),
    ) {
        listOf(
            MediaKind.HLS to "HLS",
            MediaKind.VIDEO_FILE to "Video",
            MediaKind.AUDIO_FILE to "Audio",
            MediaKind.IMAGE to "Images",
            MediaKind.SUBTITLE to "Subtitles",
        ).forEach { (kind, text) ->
            FilterChip(
                selected = kind in selected,
                onClick = { onToggle(kind) },
                label = { Text(text, maxLines = 1) },
            )
        }
    }
    Spacer(Modifier.height(MakoaSpacing.sm))
}

@Composable
private fun SwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.semantics {
                contentDescription = label
            },
        )
    }
    Spacer(Modifier.height(MakoaSpacing.sm))
}

// --- Config list -------------------------------------------------------

@Composable
fun ScraperHomeScreen(
    configs: List<SiteConfig>,
    resumeStates: Map<Long, CrawlResumeState>,
    progress: CrawlProgress,
    torState: TorState,
    autoDetectLoading: Boolean,
    onBack: () -> Unit,
    onNew: () -> Unit,
    onAutoDetect: () -> Unit,
    onImport: () -> Unit,
    onEdit: (SiteConfig) -> Unit,
    onDuplicate: (SiteConfig) -> Unit,
    onDelete: (SiteConfig) -> Unit,
    onExport: (SiteConfig) -> Unit,
    onDryRun: (SiteConfig) -> Unit,
    onRun: (SiteConfig, Boolean) -> Unit,
    onDiscardResume: (SiteConfig) -> Unit,
    onOpenProgress: () -> Unit,
    initialDeleteTarget: SiteConfig? = null,
) {
    var deleteTarget by remember(initialDeleteTarget) {
        mutableStateOf(initialDeleteTarget)
    }
    MakoaScreen(title = "Scraper", onBack = onBack) {
        if (torState !is TorState.On) {
            NoteCard(
                "Tor is not connected. Crawls and dry runs wait for " +
                    "Tor — nothing ever goes direct.",
            )
        }
        if (progress.isActive) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor =
                        MaterialTheme.colorScheme.primaryContainer,
                ),
            ) {
                Column(Modifier.padding(MakoaSpacing.md)) {
                    Text(
                        text = "Crawl running: ${progress.configName}",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = progress.message,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                    Button(onClick = onOpenProgress) {
                        Text("View crawl progress")
                    }
                }
            }
            Spacer(Modifier.height(MakoaSpacing.md))
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm),
        ) {
            Button(onClick = onNew, modifier = Modifier.weight(1f)) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(MakoaSpacing.xs))
                Text("New config", maxLines = 1)
            }
            OutlinedButton(onClick = onImport, modifier = Modifier.weight(1f)) {
                Text("Import JSON", maxLines = 1)
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        OutlinedButton(
            onClick = onAutoDetect,
            enabled = !autoDetectLoading,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.Refresh, contentDescription = null)
            Spacer(Modifier.size(MakoaSpacing.xs))
            Text(
                if (autoDetectLoading) {
                    "Analyzing current page…"
                } else {
                    "Auto-detect from current page"
                },
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(MakoaSpacing.md))

        if (configs.isEmpty()) {
            EmptyState(
                title = "No site configs yet",
                body = "Create one manually, import a JSON config, " +
                    "or load a listing page and auto-detect its " +
                    "item links and pagination.",
            )
        } else {
            SectionTitle("Site configs")
            configs.forEach { config ->
                val resume = resumeStates[config.id]
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surface,
                    ),
                ) {
                    Column(Modifier.padding(MakoaSpacing.md)) {
                        Text(
                            text = config.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = configSummary(config),
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (resume != null) {
                            Spacer(Modifier.height(MakoaSpacing.xs))
                            Text(
                                text = "Resume available: " +
                                    "${resume.saved} saved, " +
                                    "${resume.inaccessible} inaccessible, " +
                                    "next page ${resume.nextPage}",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                        Spacer(Modifier.height(MakoaSpacing.sm))
                        FlowRow(
                            horizontalArrangement =
                                Arrangement.spacedBy(MakoaSpacing.sm),
                            verticalArrangement =
                                Arrangement.spacedBy(MakoaSpacing.xs),
                        ) {
                            Button(
                                onClick = {
                                    onRun(config, resume != null)
                                },
                                enabled = !progress.isActive,
                            ) {
                                Icon(
                                    Icons.Filled.PlayArrow,
                                    contentDescription = null,
                                )
                                Spacer(Modifier.size(MakoaSpacing.xs))
                                Text(
                                    if (resume != null) "Resume" else "Run",
                                    maxLines = 1,
                                )
                            }
                            OutlinedButton(
                                onClick = { onDryRun(config) },
                                enabled = !progress.isActive,
                            ) {
                                Text("Dry run", maxLines = 1)
                            }
                            if (resume != null) {
                                TextButton(
                                    onClick = { onDiscardResume(config) },
                                ) {
                                    Text("Discard resume", maxLines = 1)
                                }
                            }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(onClick = { onEdit(config) }) {
                                Icon(
                                    Icons.Filled.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.size(MakoaSpacing.xs))
                                Text("Edit")
                            }
                            TextButton(onClick = { onDuplicate(config) }) {
                                Text("Duplicate")
                            }
                            TextButton(onClick = { onExport(config) }) {
                                Icon(
                                    Icons.Filled.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.size(MakoaSpacing.xs))
                                Text("Export")
                            }
                            Spacer(Modifier.weight(1f))
                            IconButton(
                                onClick = { deleteTarget = config },
                            ) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription =
                                        "Delete ${config.name}",
                                )
                            }
                        }
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.sm))
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Text(
            text = "Configs stay on this device. Export shares a " +
                "JSON file only when you tap Export; the save-folder " +
                "grant is never exported.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }

    deleteTarget?.let { config ->
        AlertDialog(
            onDismissRequest = { deleteTarget = null },
            title = { Text("Delete config?") },
            text = {
                Text(
                    "\"${config.name}\" and its resume state will be " +
                        "deleted. Downloaded files are kept.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleteTarget = null
                        onDelete(config)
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

private fun configSummary(config: SiteConfig): String {
    val listing = when (config.listingMode) {
        ListingMode.PAGE_TEMPLATE -> config.listingTemplate
        ListingMode.NEXT_LINK -> config.startUrl
        ListingMode.ID_RANGE -> config.startUrl
        ListingMode.URL_LIST -> "${config.urlList().size} URLs"
    }
    val item = config.itemPattern.ifBlank {
        config.itemSelector.ifBlank { "any link" }
    }
    return "$listing  ·  items $item  ·  " +
        "${config.crawlMode.label.lowercase()}"
}

// --- Config editor -----------------------------------------------------

@Composable
fun SiteConfigEditorScreen(
    initial: SiteConfig,
    isNew: Boolean,
    proposalNotes: List<String> = emptyList(),
    onBack: () -> Unit,
    onSave: (SiteConfig) -> Unit,
    onChooseFolder: (SiteConfig, (SiteConfig) -> Unit) -> Unit,
) {
    var draft by remember(initial.id, initial.name) { mutableStateOf(initial) }
    var errors by remember { mutableStateOf<List<String>>(emptyList()) }

    MakoaScreen(
        title = if (isNew) "New site config" else "Edit site config",
        onBack = onBack,
    ) {
        if (proposalNotes.isNotEmpty()) {
            NoteCard(proposalNotes.joinToString("\n"))
        }
        NoteCard(
            "Crawls force the Standard security level for this " +
                "site (JavaScript on), shown in the browser while " +
                "running. Your global level is not changed.",
        )

        SectionTitle("Site")
        Field("Name", draft.name, { draft = draft.copy(name = it) })
        ChoiceRow(
            label = "Listing mode",
            options = ListingMode.entries.map { it to it.label },
            selected = draft.listingMode,
            onSelect = { draft = draft.copy(listingMode = it) },
        )
        when (draft.listingMode) {
            ListingMode.PAGE_TEMPLATE -> {
                Field(
                    "Listing template with {page}",
                    draft.listingTemplate,
                    { draft = draft.copy(listingTemplate = it) },
                    supporting = "e.g. http://example.onion/page/{page}",
                )
                Field(
                    "Start page",
                    draft.startPage.toString(),
                    {
                        draft = draft.copy(
                            startPage = it.toIntOrNull() ?: 0,
                        )
                    },
                    keyboardType = KeyboardType.Number,
                )
            }
            ListingMode.NEXT_LINK -> {
                Field(
                    "First listing URL",
                    draft.startUrl,
                    { draft = draft.copy(startUrl = it) },
                )
                Field(
                    "Next-link selector (optional)",
                    draft.nextLinkSelector,
                    { draft = draft.copy(nextLinkSelector = it) },
                    supporting = "Blank = detect rel=next / \"Next\"",
                )
            }
            ListingMode.ID_RANGE -> {
                Field(
                    "Item template with {id}",
                    draft.startUrl,
                    { draft = draft.copy(startUrl = it) },
                    supporting = "e.g. http://example.onion/video/{id}",
                )
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(MakoaSpacing.sm),
                ) {
                    Field(
                        "First ID",
                        draft.idRangeStart.toString(),
                        {
                            draft = draft.copy(
                                idRangeStart = it.toLongOrNull() ?: 0,
                            )
                        },
                        modifier = Modifier.weight(1f),
                        keyboardType = KeyboardType.Number,
                    )
                    Field(
                        "Last ID (0 = until stopped)",
                        draft.idRangeEnd.toString(),
                        {
                            draft = draft.copy(
                                idRangeEnd = it.toLongOrNull() ?: 0,
                            )
                        },
                        modifier = Modifier.weight(1f),
                        keyboardType = KeyboardType.Number,
                    )
                }
            }
            ListingMode.URL_LIST -> {
                Field(
                    "URLs, one per line",
                    draft.urlListText,
                    { draft = draft.copy(urlListText = it) },
                    singleLine = false,
                    supporting = "Listing pages or direct item URLs",
                )
            }
        }

        Spacer(Modifier.height(MakoaSpacing.sm))
        SectionTitle("Item links")
        Field(
            "Item pattern with {id}",
            draft.itemPattern,
            { draft = draft.copy(itemPattern = it) },
            supporting = "e.g. /video/{id}",
        )
        Field(
            "Item regex (optional, one capture group)",
            draft.itemRegex,
            { draft = draft.copy(itemRegex = it) },
        )
        Field(
            "Item link selector (optional)",
            draft.itemSelector,
            { draft = draft.copy(itemSelector = it) },
            supporting = "e.g. div.list a.item",
        )

        Spacer(Modifier.height(MakoaSpacing.sm))
        SectionTitle("Media")
        ChoiceRow(
            label = "Media rule",
            options = MediaRule.entries.map { it to it.label },
            selected = draft.mediaRule,
            onSelect = { draft = draft.copy(mediaRule = it) },
        )
        when (draft.mediaRule) {
            MediaRule.SELECTOR -> Field(
                "Media selector",
                draft.mediaSelector,
                { draft = draft.copy(mediaSelector = it) },
                supporting = "Element whose src/href is the media",
            )
            MediaRule.URL_PATTERN -> Field(
                "Media URL pattern (regex)",
                draft.mediaUrlPattern,
                { draft = draft.copy(mediaUrlPattern = it) },
            )
            MediaRule.SNIFF -> Text(
                text = "The sniffer finds direct files and HLS " +
                    "streams on each item page automatically.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        KindChoiceRow(
            selected = draft.allowedKinds,
            onToggle = { kind ->
                draft = draft.copy(
                    allowedKinds = if (kind in draft.allowedKinds) {
                        draft.allowedKinds - kind
                    } else {
                        draft.allowedKinds + kind
                    },
                )
            },
        )
        ChoiceRow(
            label = "HLS quality",
            options = HlsQualityRule.entries.map { it to it.label },
            selected = draft.hlsQuality,
            onSelect = { draft = draft.copy(hlsQuality = it) },
        )

        Spacer(Modifier.height(MakoaSpacing.sm))
        SectionTitle("Saving")
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Save folder",
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = draft.saveFolderName
                        ?: "Global download folder",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = {
                    onChooseFolder(draft) { updated -> draft = updated }
                },
            ) { Text("Choose") }
            if (draft.saveFolderUri != null) {
                IconButton(
                    onClick = {
                        draft = draft.copy(
                            saveFolderUri = null,
                            saveFolderName = null,
                        )
                    },
                ) {
                    Icon(
                        Icons.Filled.Close,
                        contentDescription = "Use global folder",
                    )
                }
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Field(
            "Filename template",
            draft.filenameTemplate,
            { draft = draft.copy(filenameTemplate = it) },
            supporting = "{id}.mp4 — extension adjusts to actual media. " +
                "Dedupe is by filename in the folder.",
        )
        SwitchRow(
            label = "Skip already-saved files",
            checked = draft.skipExisting,
            onCheckedChange = { draft = draft.copy(skipExisting = it) },
        )

        Spacer(Modifier.height(MakoaSpacing.sm))
        SectionTitle("Crawl behavior")
        ChoiceRow(
            label = "Crawl mode",
            options = CrawlMode.entries.map { it to it.label },
            selected = draft.crawlMode,
            onSelect = { draft = draft.copy(crawlMode = it) },
        )
        if (draft.crawlMode == CrawlMode.BACKGROUND_FETCH) {
            NoteCard(
                "Background fetch reads server HTML only. " +
                    "JS-rendered listings and players that build " +
                    "stream URLs in script will not work — use " +
                    "visible tab for those.",
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm)) {
            Field(
                "Inaccessible timeout (s)",
                draft.inaccessibleTimeoutSec.toString(),
                {
                    draft = draft.copy(
                        inaccessibleTimeoutSec = it.toIntOrNull() ?: 0,
                    )
                },
                modifier = Modifier.weight(1f),
                keyboardType = KeyboardType.Number,
            )
            Field(
                "New identity every N saves",
                draft.rotateEverySuccesses.toString(),
                {
                    draft = draft.copy(
                        rotateEverySuccesses = it.toIntOrNull() ?: 0,
                    )
                },
                modifier = Modifier.weight(1f),
                keyboardType = KeyboardType.Number,
            )
        }
        SwitchRow(
            label = "New identity on failure (quota reset)",
            checked = draft.rotateOnFailure,
            onCheckedChange = {
                draft = draft.copy(rotateOnFailure = it)
            },
        )
        Field(
            "Delay between items (s)",
            draft.delayBetweenItemsSec.toString(),
            {
                draft = draft.copy(
                    delayBetweenItemsSec = it.toIntOrNull() ?: 0,
                )
            },
            keyboardType = KeyboardType.Number,
        )

        if (errors.isNotEmpty()) {
            Spacer(Modifier.height(MakoaSpacing.sm))
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ),
            ) {
                Column(Modifier.padding(MakoaSpacing.md)) {
                    errors.forEach { error ->
                        Text(
                            text = "• $error",
                            style = MaterialTheme.typography.bodyMedium,
                            color =
                                MaterialTheme.colorScheme.onErrorContainer,
                        )
                    }
                }
            }
        }

        Spacer(Modifier.height(MakoaSpacing.md))
        Button(
            onClick = {
                val found = SiteConfigValidator.validate(draft)
                errors = found
                if (found.isEmpty()) onSave(draft)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(if (isNew) "Save config" else "Save changes")
        }
        Spacer(Modifier.height(MakoaSpacing.lg))
    }
}

// --- Auto-detect review --------------------------------------------------

@Composable
fun AutoDetectReviewScreen(
    proposal: AutoDetectProposal,
    onBack: () -> Unit,
    onEditProposal: (SiteConfig) -> Unit,
    onDiscard: () -> Unit,
) {
    val config = proposal.config
    MakoaScreen(title = "Auto-detect", onBack = onBack) {
        NoteCard(
            "Proposed from the current page. Nothing is saved " +
                "until you review and save it in the editor.",
        )
        SectionTitle("What was found")
        Text(
            text = "Item links: ${proposal.itemClusterSize} matching " +
                (config.itemPattern.ifBlank { "(no pattern found)" }),
            style = MaterialTheme.typography.bodyLarge,
        )
        if (proposal.sampleItemIds.isNotEmpty()) {
            Text(
                text = "Sample IDs: " +
                    proposal.sampleItemIds.joinToString(", "),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Text(
            text = "Pagination: ${proposal.paginationDescription}",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = when (config.listingMode) {
                ListingMode.PAGE_TEMPLATE -> config.listingTemplate
                else -> config.startUrl
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (proposal.notes.isNotEmpty()) {
            Spacer(Modifier.height(MakoaSpacing.md))
            proposal.notes.forEach { note ->
                Text(
                    text = "• $note",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(MakoaSpacing.xs))
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Button(
            onClick = { onEditProposal(config) },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Review & edit config")
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        OutlinedButton(
            onClick = onDiscard,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Discard proposal")
        }
    }
}

// --- Dry run ---------------------------------------------------------------

@Composable
fun DryRunScreen(
    config: SiteConfig,
    result: DryRunResult,
    onBack: () -> Unit,
    onRunCrawl: () -> Unit,
) {
    MakoaScreen(title = "Dry run", onBack = onBack) {
        NoteCard(
            "Preview only — nothing was downloaded. Sample item " +
                "was opened to check detected media.",
        )
        SectionTitle(config.name)
        Text(
            text = result.listingDescription +
                " · ${result.items.size} item(s) matched" +
                " · ${result.alreadySavedIds.size} already saved",
            style = MaterialTheme.typography.bodyLarge,
        )
        Spacer(Modifier.height(MakoaSpacing.md))
        if (result.items.isEmpty()) {
            EmptyState(
                title = "No items matched",
                body = "Check the item pattern or selector " +
                    "against this listing page.",
            )
        } else {
            SectionTitle("Matched items")
            result.items.take(50).forEach { item ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = item.id,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (item.id in result.alreadySavedIds) {
                        Text(
                            text = "already saved",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                Spacer(Modifier.height(MakoaSpacing.xs))
            }
            if (result.items.size > 50) {
                Text(
                    text = "…and ${result.items.size - 50} more",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        SectionTitle("Sample item")
        Text(
            text = when {
                result.sampleItemId == null -> "No sample item"
                result.sampleAccessible == true ->
                    "Item ${result.sampleItemId}: accessible"
                result.sampleAccessible == false ->
                    "Item ${result.sampleItemId}: inaccessible " +
                        "(did not route to the item pattern)"
                else -> "Item ${result.sampleItemId}"
            },
            style = MaterialTheme.typography.bodyLarge,
        )
        if (result.sampleMedia.isEmpty() &&
            result.sampleItemId != null
        ) {
            Text(
                text = "No allowed media detected on the sample.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        } else {
            result.sampleMedia.forEach { media ->
                Text(
                    text = "• ${media.kindLabel}",
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (result.notes.isNotEmpty()) {
            Spacer(Modifier.height(MakoaSpacing.md))
            result.notes.forEach { note ->
                Text(
                    text = "• $note",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(MakoaSpacing.xs))
            }
        }
        Spacer(Modifier.height(MakoaSpacing.md))
        Button(
            onClick = onRunCrawl,
            enabled = result.items.isNotEmpty(),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Icon(Icons.Filled.PlayArrow, contentDescription = null)
            Spacer(Modifier.size(MakoaSpacing.xs))
            Text("Run crawl")
        }
    }
}

@Composable
fun DryRunLoadingScreen(onBack: () -> Unit) {
    MakoaScreen(title = "Dry run", onBack = onBack) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(MakoaSpacing.md))
        Text(
            text = "Loading listing and checking a sample item " +
                "over Tor…",
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}

@Composable
fun ScraperErrorScreen(
    title: String,
    message: String,
    onBack: () -> Unit,
) {
    MakoaScreen(title = title, onBack = onBack) {
        EmptyState(title = "Something went wrong", body = message)
    }
}

// --- Crawl progress ---------------------------------------------------------

@Composable
fun CrawlProgressScreen(
    progress: CrawlProgress,
    torState: TorState,
    onBack: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStop: () -> Unit,
    onOpenBrowser: () -> Unit,
    onOpenDownloads: () -> Unit,
) {
    MakoaScreen(title = "Crawl", onBack = onBack) {
        Text(
            text = progress.configName.ifBlank { "Scraper" },
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.height(MakoaSpacing.xs))
        Text(
            // Message may already start with the phase label
            // ("Stopped — resume state saved"); never duplicate.
            text = when {
                progress.message.isBlank() ->
                    phaseLabel(progress.phase)
                progress.message.startsWith(
                    phaseLabel(progress.phase),
                    ignoreCase = true,
                ) -> progress.message
                else -> phaseLabel(progress.phase) +
                    " — ${progress.message}"
            },
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(MakoaSpacing.md))
        if (progress.phase == CrawlPhase.RUNNING) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(MakoaSpacing.md))
        }
        if (torState !is TorState.On && progress.isActive) {
            NoteCard(
                "Tor reconnecting — crawl paused, will resume " +
                    "automatically. Nothing goes direct.",
            )
        }
        NoteCard(
            "Standard security level is forced for this site " +
                "while the crawl runs. Your global level is " +
                "unchanged.",
        )

        SectionTitle("Progress")
        StatRow("Listing page", progress.page.toString())
        StatRow(
            "Item",
            if (progress.itemTotal > 0) {
                "${progress.itemIndex} of ${progress.itemTotal}"
            } else {
                progress.itemIndex.toString()
            },
        )
        StatRow("Current ID", progress.currentId ?: "—")
        if (progress.awaiting.isNotBlank()) {
            StatRow("Waiting on", progress.awaiting)
        }
        StatRow("Saved", progress.saved.toString())
        StatRow("Skipped (already saved)", progress.skippedExisting.toString())
        StatRow("Inaccessible", progress.inaccessible.toString())
        StatRow("Failed", progress.failed.toString())
        StatRow("Identity rotations", progress.rotations.toString())
        StatRow(
            "Saves since rotation",
            progress.successesSinceRotation.toString(),
        )

        Spacer(Modifier.height(MakoaSpacing.md))
        when (progress.phase) {
            CrawlPhase.RUNNING, CrawlPhase.TOR_OFF -> {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(MakoaSpacing.sm),
                ) {
                    Button(onClick = onPause, modifier = Modifier.weight(1f)) {
                        Text("Pause", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Stop", maxLines = 1)
                    }
                }
            }
            CrawlPhase.PAUSED -> {
                Row(
                    horizontalArrangement =
                        Arrangement.spacedBy(MakoaSpacing.sm),
                ) {
                    Button(
                        onClick = onResume,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null)
                        Spacer(Modifier.size(MakoaSpacing.xs))
                        Text("Resume", maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = onStop,
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Stop", maxLines = 1)
                    }
                }
            }
            else -> {
                if (progress.hasResumeState) {
                    Text(
                        text = "Resume state is saved. Resume from " +
                            "the scraper home screen.",
                        style = MaterialTheme.typography.bodyMedium,
                        color =
                            MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(MakoaSpacing.sm))
                }
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(MakoaSpacing.sm)) {
            OutlinedButton(
                onClick = onOpenBrowser,
                modifier = Modifier.weight(1f),
            ) {
                Text("View tab", maxLines = 1)
            }
            OutlinedButton(
                onClick = onOpenDownloads,
                modifier = Modifier.weight(1f),
            ) {
                Text("Downloads", maxLines = 1)
            }
        }
        Spacer(Modifier.height(MakoaSpacing.sm))
        Text(
            text = "Keep the app open and the screen on while " +
                "crawling; background running is not supported.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
        )
    }
    Spacer(Modifier.height(MakoaSpacing.xs))
}

private fun phaseLabel(phase: CrawlPhase): String = when (phase) {
    CrawlPhase.IDLE -> "Idle"
    CrawlPhase.RUNNING -> "Running"
    CrawlPhase.PAUSED -> "Paused"
    CrawlPhase.TOR_OFF -> "Waiting for Tor"
    CrawlPhase.STOPPED -> "Stopped"
    CrawlPhase.COMPLETE -> "Complete"
    CrawlPhase.ERROR -> "Error"
}
