package com.makoa.browser.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.makoa.browser.ui.theme.MakoaSpacing
import com.makoa.browser.userscripts.UserscriptMetadataParser

/**
 * In-app userscript editor: JS syntax highlighting, line numbers,
 * find/replace, metadata validation with line numbers, and an
 * unsaved-changes guard. Long lines scroll horizontally (no
 * wrapping) so code layout stays truthful at S25 width.
 */
@Composable
fun ScriptEditorScreen(
    initialSource: String,
    isNew: Boolean,
    saving: Boolean = false,
    saveError: String? = null,
    onBack: () -> Unit,
    onSave: (String) -> Unit,
    initialFindVisible: Boolean = false,
    initialDiscardVisible: Boolean = false,
) {
    var field by remember(initialSource) {
        mutableStateOf(TextFieldValue(initialSource))
    }
    var findVisible by remember(initialFindVisible) {
        mutableStateOf(initialFindVisible)
    }
    var findText by remember { mutableStateOf("") }
    var replaceText by remember { mutableStateOf("") }
    var discardVisible by remember(initialDiscardVisible) {
        mutableStateOf(initialDiscardVisible)
    }

    val source = field.text
    val dirty = source != initialSource
    val parsed = remember(source) {
        UserscriptMetadataParser.parse(source)
    }
    val metadata = parsed.metadata
    val matchCount = remember(source, findText) {
        if (findText.isEmpty()) {
            0
        } else {
            source.split(findText).size - 1
        }
    }

    fun requestBack() {
        if (dirty) discardVisible = true else onBack()
    }

    fun findNext() {
        if (findText.isEmpty()) return
        val from = field.selection.end.coerceAtMost(source.length)
        var index = source.indexOf(findText, from)
        if (index < 0) index = source.indexOf(findText)
        if (index >= 0) {
            field = field.copy(
                selection = TextRange(index, index + findText.length),
            )
        }
    }

    fun replaceCurrent() {
        if (findText.isEmpty()) return
        val selection = field.selection
        val selected = source.substring(
            selection.start.coerceIn(0, source.length),
            selection.end.coerceIn(0, source.length),
        )
        if (selected == findText) {
            val newText = source.replaceRange(
                selection.start, selection.end, replaceText,
            )
            field = TextFieldValue(
                newText,
                TextRange(
                    selection.start,
                    selection.start + replaceText.length,
                ),
            )
        } else {
            findNext()
        }
    }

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
                    .padding(
                        horizontal = MakoaSpacing.sm,
                        vertical = MakoaSpacing.xs,
                    ),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = { requestBack() }) {
                    Icon(
                        Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = "Back",
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isNew) {
                            "New userscript"
                        } else {
                            metadata?.name?.ifBlank { "Edit userscript" }
                                ?: "Edit userscript"
                        },
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            metadata == null -> "No metadata block"
                            parsed.isValid ->
                                "v${metadata.version} · " +
                                    metadata.runAt.label +
                                    if (dirty) " · unsaved" else ""
                            else -> "${parsed.errors.size} metadata " +
                                "error(s)" +
                                if (dirty) " · unsaved" else ""
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (parsed.isValid) {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                IconButton(onClick = { findVisible = !findVisible }) {
                    Icon(
                        Icons.Filled.Search,
                        contentDescription = "Find and replace",
                    )
                }
                Button(
                    onClick = { onSave(source) },
                    enabled = parsed.isValid && !saving,
                ) {
                    Text(if (saving) "Saving…" else "Save")
                }
            }

            if (findVisible) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surface)
                        .padding(horizontal = MakoaSpacing.md),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = findText,
                            onValueChange = { findText = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Find") },
                            supportingText = {
                                Text(
                                    if (findText.isEmpty()) {
                                        ""
                                    } else {
                                        "$matchCount match(es)"
                                    },
                                )
                            },
                        )
                        Spacer(Modifier.size(MakoaSpacing.sm))
                        TextButton(
                            onClick = { findNext() },
                            enabled = matchCount > 0,
                        ) { Text("Next") }
                        IconButton(onClick = { findVisible = false }) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = "Close find",
                            )
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = replaceText,
                            onValueChange = { replaceText = it },
                            modifier = Modifier.weight(1f),
                            singleLine = true,
                            label = { Text("Replace with") },
                        )
                        Spacer(Modifier.size(MakoaSpacing.sm))
                        TextButton(
                            onClick = { replaceCurrent() },
                            enabled = matchCount > 0,
                        ) { Text("Replace") }
                        TextButton(
                            onClick = {
                                if (findText.isNotEmpty()) {
                                    field = TextFieldValue(
                                        source.replace(
                                            findText, replaceText,
                                        ),
                                    )
                                }
                            },
                            enabled = matchCount > 0,
                        ) { Text("All") }
                    }
                    Spacer(Modifier.height(MakoaSpacing.sm))
                }
            }

            if (!parsed.isValid) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            MaterialTheme.colorScheme.errorContainer,
                        )
                        .padding(
                            horizontal = MakoaSpacing.md,
                            vertical = MakoaSpacing.sm,
                        ),
                ) {
                    parsed.errors.take(3).forEach { error ->
                        Text(
                            text = "Line ${error.line}: ${error.message}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onErrorContainer,
                        )
                    }
                    if (parsed.errors.size > 3) {
                        Text(
                            text = "…and ${parsed.errors.size - 3} more",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme
                                .onErrorContainer,
                        )
                    }
                }
            }
            if (saveError != null) {
                Text(
                    text = saveError,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(
                        horizontal = MakoaSpacing.md,
                        vertical = MakoaSpacing.sm,
                    ),
                )
            }

            HorizontalDivider()
            CodeEditor(
                field = field,
                onFieldChange = { field = it },
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .navigationBarsPadding(),
            )
        }
    }

    if (discardVisible) {
        AlertDialog(
            onDismissRequest = { discardVisible = false },
            title = { Text("Discard changes?") },
            text = {
                Text(
                    "This script has unsaved changes. " +
                        "Discard them and go back?",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        discardVisible = false
                        onBack()
                    },
                ) { Text("Discard") }
            },
            dismissButton = {
                TextButton(onClick = { discardVisible = false }) {
                    Text("Keep editing")
                }
            },
        )
    }
}

@Composable
private fun CodeEditor(
    field: TextFieldValue,
    onFieldChange: (TextFieldValue) -> Unit,
    modifier: Modifier = Modifier,
) {
    val lines = remember(field.text) { field.text.lines() }
    val longestLine = remember(lines) {
        lines.maxOfOrNull { it.length } ?: 0
    }
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val transformation = remember(dark) {
        JsHighlightTransformation(dark)
    }
    val codeStyle = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = MaterialTheme.colorScheme.onBackground,
    )
    BoxWithConstraints(modifier = modifier) {
        val viewportWidth = maxWidth
        // ~0.6em advance for monospace at 14sp.
        val codeWidth = maxOf(
            viewportWidth - 52.dp,
            (longestLine * 8.4f + 24f).dp,
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(vertical = MakoaSpacing.sm),
        ) {
            Column(
                modifier = Modifier
                    .width(44.dp)
                    .padding(end = MakoaSpacing.sm)
                    // Line numbers are visual only; TalkBack must
                    // not traverse "1, 2, 3..." (Phase 5 audit).
                    .clearAndSetSemantics {},
                horizontalAlignment = Alignment.End,
            ) {
                lines.forEachIndexed { index, _ ->
                    Text(
                        text = (index + 1).toString(),
                        style = codeStyle.copy(
                            color = MaterialTheme.colorScheme
                                .onSurfaceVariant,
                            fontSize = 12.sp,
                        ),
                        maxLines = 1,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
            ) {
                BasicTextField(
                    value = field,
                    onValueChange = onFieldChange,
                    modifier = Modifier
                        .width(codeWidth)
                        .padding(end = MakoaSpacing.md)
                        .semantics {
                            contentDescription = "Script source code"
                        },
                    textStyle = codeStyle,
                    visualTransformation = transformation,
                    cursorBrush = SolidColor(
                        MaterialTheme.colorScheme.primary,
                    ),
                    decorationBox = { inner ->
                        Box { inner() }
                    },
                )
            }
        }
    }
}

private fun Color.luminance(): Float =
    0.2126f * red + 0.7152f * green + 0.0722f * blue

/** Regex-based JS highlighting; identity offset mapping. */
class JsHighlightTransformation(
    private val dark: Boolean,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val highlighted = JsHighlighter.highlight(text.text, dark)
        return TransformedText(highlighted, OffsetMapping.Identity)
    }
}

object JsHighlighter {
    private const val MAX_HIGHLIGHT_CHARS = 200_000

    private val tokenRegex = Regex(
        """(?s)(//[^\n]*|/\*.*?\*/)|('(?:\\.|[^'\\\n])*'|"(?:\\.|[^"\\\n])*"|`(?:\\.|[^`\\])*`)|(@[\w:.-]+)|\b(const|let|var|function|return|if|else|for|while|do|switch|case|break|continue|new|class|extends|try|catch|finally|throw|async|await|yield|typeof|instanceof|in|of|delete|void|this|null|undefined|true|false)\b|\b(GM_\w+|Makoa_\w+|unsafeWindow)\b|\b(\d+(?:\.\d+)?)\b""",
    )

    fun highlight(source: String, dark: Boolean): AnnotatedString {
        if (source.length > MAX_HIGHLIGHT_CHARS) {
            return AnnotatedString(source)
        }
        val comment = if (dark) Color(0xFF8A9199) else Color(0xFF5F6B73)
        val string = if (dark) Color(0xFFA5D6A7) else Color(0xFF1B7A43)
        val keyword = if (dark) Color(0xFFCE93D8) else Color(0xFF7B1FA2)
        val gm = if (dark) Color(0xFF82B1FF) else Color(0xFF1565C0)
        val number = if (dark) Color(0xFFFFCC80) else Color(0xFF8F5600)
        val meta = if (dark) Color(0xFF80CBC4) else Color(0xFF00695C)
        return buildAnnotatedString {
            append(source)
            for (match in tokenRegex.findAll(source)) {
                val style = when {
                    match.groups[1] != null -> SpanStyle(
                        color = comment, fontStyle = FontStyle.Italic,
                    )
                    match.groups[2] != null -> SpanStyle(color = string)
                    match.groups[3] != null -> SpanStyle(
                        color = meta, fontWeight = FontWeight.Bold,
                    )
                    match.groups[4] != null -> SpanStyle(
                        color = keyword, fontWeight = FontWeight.Bold,
                    )
                    match.groups[5] != null -> SpanStyle(
                        color = gm, fontWeight = FontWeight.Bold,
                    )
                    else -> SpanStyle(color = number)
                }
                addStyle(style, match.range.first, match.range.last + 1)
            }
        }
    }
}
