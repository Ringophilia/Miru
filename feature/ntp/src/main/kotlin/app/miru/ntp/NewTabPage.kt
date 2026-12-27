// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.ntp

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import java.util.UUID
import app.miru.design.SiteIcon
import app.miru.design.showMessage
import app.miru.design.showUndo
import kotlinx.coroutines.launch

@Composable
fun NewTabPage(
    incognito: Boolean,
    onSearch: () -> Unit,
    onOpenUrl: (String) -> Unit,
    snackbar: SnackbarHostState,
    modifier: Modifier = Modifier,
    editing: Boolean = false,
    showShortcuts: Boolean = true,
    continueWatching: List<ContinueWatchingItem> = emptyList(),
    onContinueWatchingClick: (ContinueWatchingItem) -> Unit = {},
    onContinueWatchingRemove: (ContinueWatchingItem) -> Unit = {},
    onVoiceSearch: (() -> Unit)? = null,
    onOpenInNewTab: (String) -> Unit = {},
    onOpenInIncognito: (String) -> Unit = {},
    reducedMotion: Boolean = false,
    motionProgress: () -> Float = { 0f },
    onSearchBounds: (Rect) -> Unit = {},
) {
    val context = LocalContext.current
    val repository = remember(context.applicationContext) { ShortcutsRepository(context.applicationContext) }
    // Don't start favicon requests for the default grid while saved shortcuts
    // are still loading, or subscribe to regular shortcuts in private mode.
    val shortcuts = if (!incognito && showShortcuts) {
        repository.shortcuts.collectAsState(initial = null).value
    } else null
    val scope = rememberCoroutineScope()
    var editorVisible by remember(incognito) { mutableStateOf(false) }
    var editedShortcut by remember(incognito) { mutableStateOf<Shortcut?>(null) }
    val removedMessage = stringResource(R.string.ntp_shortcut_removed)
    val undoLabel = stringResource(R.string.ntp_undo)
    val saveFailedMessage = stringResource(R.string.ntp_shortcut_save_failed)
    if (editorVisible) {
        ShortcutEditor(
            shortcut = editedShortcut,
            onDismiss = { editorVisible = false },
            onSave = { title, url ->
                val item = Shortcut(editedShortcut?.id ?: UUID.randomUUID().toString(), title, url)
                scope.launch {
                    try {
                        repository.update { items ->
                            if (items.any { it.id == item.id }) items.map { if (it.id == item.id) item else it }
                            else items + item
                        }
                    } catch (_: java.io.IOException) { snackbar.showMessage(saveFailedMessage) }
                }
                editorVisible = false
            },
        )
    }
    val lift = with(LocalDensity.current) { 16.dp.toPx() }
    val outgoing = Modifier.graphicsLayer {
        val progress = motionProgress()
        alpha = 1f - progress
        translationY = if (reducedMotion) 0f else -lift * progress
    }
    Surface(modifier.fillMaxSize().then(if (editing) Modifier.clearAndSetSemantics {} else Modifier), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val shortScreen = maxHeight < 420.dp
            val topSpace = if (shortScreen) 12.dp else (maxHeight * 0.16f).coerceAtLeast(32.dp)
            val sidePadding = if (maxWidth < 336.dp) 16.dp else 24.dp
            val available = (maxWidth - sidePadding * 2).coerceAtLeast(48.dp)
            val wideGrid = shortScreen && available >= 568.dp
            val columns = if (wideGrid) 8 else ((available + 8.dp) / 56.dp).toInt().coerceIn(1, 4)
            val gridWidth = minOf(available, if (wideGrid) 760.dp else 400.dp)
            val desired = if (wideGrid || LocalDensity.current.fontScale > 1.1f) 88.dp else 64.dp
            val tileWidth = ((gridWidth - 8.dp * (columns - 1)) / columns).coerceIn(48.dp, desired)
            val spacing = if (columns > 1 && gridWidth - tileWidth * columns < 8.dp * (columns + 1)) {
                Arrangement.SpaceBetween
            } else Arrangement.SpaceEvenly
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = sidePadding),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(Modifier.height(topSpace))
                Column(outgoing, horizontalAlignment = Alignment.CenterHorizontally) {
                    if (incognito) {
                        Icon(Icons.Outlined.VisibilityOff, null, Modifier.size(if (shortScreen) 40.dp else 64.dp))
                        Spacer(Modifier.height(if (shortScreen) 8.dp else 16.dp))
                        Text(stringResource(R.string.ntp_incognito_title), style = MaterialTheme.typography.titleLarge)
                        Spacer(Modifier.height(if (shortScreen) 8.dp else 16.dp))
                        Text(
                            stringResource(R.string.ntp_incognito_description),
                            modifier = Modifier.widthIn(max = if (shortScreen) 480.dp else 360.dp),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    } else {
                        Image(
                            painterResource(app.miru.design.R.drawable.miru_wordmark),
                            stringResource(R.string.ntp_miru_logo),
                            Modifier.height(40.dp).width(132.dp),
                            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary),
                        )
                    }
                }
                Spacer(Modifier.height(if (shortScreen) 12.dp else 24.dp))
                Surface(
                    modifier = Modifier.widthIn(max = 560.dp).fillMaxWidth().height(52.dp)
                        .onGloballyPositioned { coordinates ->
                            val size = coordinates.size
                            onSearchBounds(Rect(coordinates.positionInRoot(), Size(size.width.toFloat(), size.height.toFloat())))
                        }
                        .graphicsLayer { alpha = if (!editing || reducedMotion) 1f - motionProgress() else 0f }
                        .testTag("new-tab-search")
                        .clickable(enabled = !editing, onClick = onSearch),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(50),
                ) {
                    Row(
                        Modifier.fillMaxSize().padding(start = 16.dp, end = if (!incognito && onVoiceSearch != null) 4.dp else 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Outlined.Search, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.ntp_search_hint),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (!incognito && onVoiceSearch != null) {
                            IconButton(
                                onClick = onVoiceSearch,
                                enabled = !editing,
                                modifier = Modifier.testTag("new-tab-voice-search"),
                            ) {
                                Icon(
                                    Icons.Outlined.Mic,
                                    stringResource(R.string.ntp_voice_search),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
                if (shortcuts != null) {
                    Spacer(Modifier.height(if (shortScreen) 16.dp else 28.dp))
                    Column(outgoing.width(gridWidth), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        val rows = remember(shortcuts, columns) {
                            buildList<Shortcut?> {
                                addAll(shortcuts)
                                if (shortcuts.size < 8) add(null)
                            }.chunked(columns)
                        }
                        rows.forEach { row ->
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = spacing) {
                                row.forEach { shortcut ->
                                    if (shortcut == null) {
                                        ShortcutTile(null, tileWidth, onClick = { snackbar.currentSnackbarData?.dismiss(); editedShortcut = null; editorVisible = true })
                                    } else {
                                        ShortcutTile(
                                            shortcut,
                                            tileWidth,
                                            onClick = { onOpenUrl(shortcut.url) },
                                            onOpenNewTab = { onOpenInNewTab(shortcut.url) },
                                            onOpenIncognito = { onOpenInIncognito(shortcut.url) },
                                            onEdit = { editedShortcut = shortcut; editorVisible = true },
                                            onRemove = {
                                                val previousIndex = shortcuts.indexOfFirst { it.id == shortcut.id }
                                                scope.launch {
                                                    try {
                                                        repository.update { it.filterNot { entry -> entry.id == shortcut.id } }
                                                    } catch (_: java.io.IOException) {
                                                        snackbar.showMessage(saveFailedMessage)
                                                        return@launch
                                                    }
                                                    if (snackbar.showUndo(removedMessage, undoLabel)) {
                                                        try {
                                                            repository.update { entries ->
                                                                if (entries.none { it.id == shortcut.id }) entries.toMutableList().apply { add(previousIndex.coerceIn(0, size), shortcut) }
                                                                else entries
                                                            }
                                                        } catch (_: java.io.IOException) { snackbar.showMessage(saveFailedMessage) }
                                                    }
                                                }
                                            },
                                        )
                                    }
                                }
                                repeat(columns - row.size) { Spacer(Modifier.width(tileWidth)) }
                            }
                        }
                    }
                }
                if (!incognito && (!showShortcuts || shortcuts != null) && continueWatching.isNotEmpty()) {
                    Spacer(Modifier.height(24.dp))
                    ContinueWatchingSection(
                        items = continueWatching,
                        onClick = onContinueWatchingClick,
                        onRemove = onContinueWatchingRemove,
                        modifier = outgoing.widthIn(max = 560.dp),
                    )
                }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
}

@Composable
private fun ShortcutTile(
    shortcut: Shortcut?,
    width: Dp,
    onClick: () -> Unit,
    onOpenNewTab: () -> Unit = {},
    onOpenIncognito: () -> Unit = {},
    onEdit: () -> Unit = {},
    onRemove: () -> Unit = {},
) {
    var menuOpen by remember(shortcut?.id) { mutableStateOf(false) }
    val editLabel = stringResource(R.string.ntp_shortcut_edit)
    Box {
        Column(
            Modifier.width(width).heightIn(min = 80.dp)
                .combinedClickable(onClick = onClick, role = Role.Button, onLongClickLabel = editLabel,
                    onLongClick = if (shortcut == null) null else { { menuOpen = true } })
                .padding(vertical = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (shortcut == null) {
                Box(Modifier.size(48.dp).background(MaterialTheme.colorScheme.surfaceContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Outlined.Add, null, tint = MaterialTheme.colorScheme.primary)
                }
            } else {
                SiteIcon(shortcut.url, shortcut.title, size = 48.dp)
            }
            Spacer(Modifier.height(8.dp))
            Text(shortcut?.title ?: stringResource(R.string.ntp_shortcut_add), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        DropdownMenu(menuOpen, onDismissRequest = { menuOpen = false }) {
            DropdownMenuItem(text = { Text(stringResource(R.string.ntp_shortcut_open_new_tab)) }, onClick = { menuOpen = false; onOpenNewTab() })
            DropdownMenuItem(text = { Text(stringResource(R.string.ntp_shortcut_open_incognito)) }, onClick = { menuOpen = false; onOpenIncognito() })
            DropdownMenuItem(text = { Text(stringResource(R.string.ntp_shortcut_edit)) }, onClick = { menuOpen = false; onEdit() })
            DropdownMenuItem(text = { Text(stringResource(R.string.ntp_shortcut_remove)) }, onClick = { menuOpen = false; onRemove() })
        }
    }
}

@Composable
private fun ShortcutEditor(shortcut: Shortcut?, onDismiss: () -> Unit, onSave: (String, String) -> Unit) {
    var title by remember(shortcut?.id) { mutableStateOf(shortcut?.title.orEmpty()) }
    var url by remember(shortcut?.id) { mutableStateOf(shortcut?.url.orEmpty()) }
    var invalidUrl by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (shortcut == null) R.string.ntp_shortcut_add_title else R.string.ntp_shortcut_edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(title, { title = it }, label = { Text(stringResource(R.string.ntp_shortcut_name)) }, singleLine = true)
                OutlinedTextField(
                    value = url,
                    onValueChange = { url = it; invalidUrl = false },
                    label = { Text(stringResource(R.string.ntp_shortcut_url)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    isError = invalidUrl,
                    supportingText = if (invalidUrl) { { Text(stringResource(R.string.ntp_shortcut_invalid_url)) } } else null,
                )
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.ntp_cancel)) } },
        confirmButton = {
            TextButton(
                enabled = title.isNotBlank() && url.isNotBlank(),
                onClick = {
                    val normalized = normalizeShortcutUrl(url)
                    if (normalized == null) invalidUrl = true else onSave(title.trim(), normalized)
                },
            ) { Text(stringResource(R.string.ntp_save)) }
        },
    )
}
