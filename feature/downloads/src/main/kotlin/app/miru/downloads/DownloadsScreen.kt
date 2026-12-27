// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.downloads

import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.core.net.toUri
import app.miru.design.MiruBottomSheet
import app.miru.design.MiruFilterChip
import app.miru.design.MiruSearchField
import app.miru.design.MiruSnackbarHost
import app.miru.design.MiruMotion
import app.miru.design.animationsReduced
import app.miru.design.withReducedMotionFade
import app.miru.offline.OfflineCoordinator
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

/** One list identity for the two download backends; never persists a copied media request. */
internal data class UnifiedDownload(val item: DownloadItem, val offline: Boolean = false, val quality: String? = null, val percent: Float = -1f) {
    val key: String = if(offline) "offline:${item.id}" else "file:${item.id}"
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun DownloadsScreen(
    coordinator: DownloadCoordinator,
    onBack: () -> Unit,
    snackbarHostState: SnackbarHostState? = null,
    offline: OfflineCoordinator? = null,
    onOpenOffline: (String) -> Unit = {},
) {
    val downloads by coordinator.downloads.collectAsStateWithLifecycle()
    val preferences by coordinator.settings.collectAsStateWithLifecycle()
    val reducedMotion = animationsReduced()
    val hidden by coordinator.pendingDeletionIds.collectAsStateWithLifecycle()
    val offlineItems = if(offline != null) {
        val rows by offline.items.collectAsStateWithLifecycle()
        remember(rows) { rows.map { it.downloadRow() } }
    } else emptyList()
    val offlineHidden = if(offline != null) {
        val ids by offline.pendingDeletionIds.collectAsStateWithLifecycle()
        ids
    } else emptySet()
    val rows = remember(downloads, offlineItems, hidden, offlineHidden) {
        buildList {
            downloads.forEach { if (it.id !in hidden) add(UnifiedDownload(it)) }
            offlineItems.forEach { if (it.item.id !in offlineHidden) add(it) }
            sortByDescending { it.item.createdAt }
        }
    }
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val localSnackbar = remember { SnackbarHostState() }
    val snackbar = snackbarHostState ?: localSnackbar
    var query by remember { mutableStateOf("") }
    var category by remember { mutableStateOf(DownloadCategory.ALL) }
    var selected by remember { mutableStateOf(setOf<String>()) }
    var pageMenu by remember { mutableStateOf(false) }
    var settingsVisible by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<List<UnifiedDownload>?>(null) }
    var rename by remember { mutableStateOf<UnifiedDownload?>(null) }
    var confirmClearCompleted by remember { mutableStateOf(false) }
    val deleted = stringResource(R.string.download_deleted)
    val undo = stringResource(R.string.download_undo)
    val linkCopied = stringResource(R.string.download_link_copied)
    val filter = query.trim()
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val locale = LocalConfiguration.current.locales[0]
    val groups = remember(rows, filter, category, zone, today, locale) {
        val dates = DownloadDateBoundaries(zone, today, locale)
        rows.asSequence().filter { row ->
            val item = row.item
            (category == DownloadCategory.ALL || item.category == category) &&
                (filter.isEmpty() || item.fileName.contains(filter, true) || (!row.offline && item.url.contains(filter, true)))
        }.groupBy { dates.group(it.item.createdAt) }
    }
    val allScroll = rememberLazyListState()
    val scroll = if (filter.isEmpty() && category == DownloadCategory.ALL) allScroll
        else key(category, filter) { rememberLazyListState() }
    LaunchedEffect(rows) {
        if (selected.isNotEmpty()) selected = selected.intersect(rows.mapTo(mutableSetOf()) { it.key })
    }
    fun delete(target: List<UnifiedDownload>, files: Boolean) {
        focusManager.clearFocus()
        val startedAt = SystemClock.elapsedRealtime()
        selected -= target.map { it.key }.toSet()
        val ordinary = target.filterNot { it.offline }.map { it.item }
        val offlineIds = target.filter { it.offline }.map { it.item.id }.toSet()
        val ordinaryToken = ordinary.takeIf { it.isNotEmpty() }?.let { coordinator.stageDelete(it, files) }
        val offlineToken = offlineIds.takeIf { it.isNotEmpty() }?.let { offline?.stageDelete(it) }
        // Fixed stages and counts only: never include content, IDs or deletion tokens.
        fun diagnostic(stage: String) {
            val now = SystemClock.elapsedRealtime()
            Log.i("MiruDeleteUndo", "backend=ui stage=$stage monotonicMs=$now elapsedMs=${now - startedAt} ordinaryCount=${ordinary.size} offlineCount=${offlineIds.size} ordinaryTokenPresent=${ordinaryToken != null} offlineTokenPresent=${offlineToken != null} ordinaryPendingCount=${coordinator.pendingDeletionIds.value.size} offlinePendingCount=${offline?.pendingDeletionIds?.value?.size ?: 0} snackbarPresent=${snackbar.currentSnackbarData != null}")
        }
        diagnostic("staged")
        snackbar.currentSnackbarData?.dismiss()
        diagnostic("snackbar_requested")
        scope.launch {
            try {
                diagnostic("snackbar_started")
                val result = withTimeoutOrNull(6_000) { snackbar.showSnackbar(deleted, undo, duration = SnackbarDuration.Indefinite) }
                diagnostic(when(result) {
                    SnackbarResult.ActionPerformed -> "snackbar_result_action"
                    SnackbarResult.Dismissed -> "snackbar_result_dismissed"
                    null -> "snackbar_result_timeout"
                })
                if(result == SnackbarResult.ActionPerformed) {
                    diagnostic("undo_invoked")
                    ordinaryToken?.let(coordinator::undoDelete)
                    offlineToken?.let { offline?.undoDelete(it) }
                    diagnostic("undo_completed")
                }
            } catch(cancelled: CancellationException) {
                diagnostic("snackbar_cancelled")
                throw cancelled
            }
        }
    }
    fun requestDelete(target: List<UnifiedDownload>) {
        // A confirmation dialog must not restore search editing on dismissal:
        // reopening IME moves the global Snackbar during an Undo touch gesture.
        focusManager.clearFocus()
        if(target.any { it.offline } || (preferences.deleteFileWithRecord && target.any { it.item.destUri != null })) confirmDelete = target
        else delete(target, false)
    }
    fun pause(row: UnifiedDownload) { if(row.offline) offline?.pause(row.item.id) else coordinator.pause(row.item.id) }
    fun resume(row: UnifiedDownload) { if(row.offline) offline?.resume(row.item.id) else coordinator.resume(row.item.id) }
    fun cancel(row: UnifiedDownload) { if(row.offline) offline?.cancel(row.item.id) else coordinator.cancel(row.item.id) }
    fun open(row: UnifiedDownload) { if(row.offline) onOpenOffline(row.item.id) else coordinator.open(row.item) }
    BackHandler(enabled = settingsVisible) { settingsVisible = false }
    if(settingsVisible) { DownloadSettingsScreen(coordinator) { settingsVisible = false }; return }
    val goBack = {
        focusManager.clearFocus()
        when {
            selected.isNotEmpty() -> selected = emptySet()
            query.isNotEmpty() -> query = ""
            else -> onBack()
        }
    }
    BackHandler(enabled = selected.isNotEmpty() || query.isNotEmpty(), onBack = goBack)
    Scaffold(topBar = {
        TopAppBar(
            title = { Text(if(selected.isEmpty()) stringResource(R.string.downloads_title) else pluralStringResource(R.plurals.download_selected, selected.size, selected.size)) },
            navigationIcon = { IconButton(onClick = goBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.download_back)) } },
            actions = {
                if(selected.isNotEmpty()) {
                    val selectedRows = rows.filter { it.key in selected }
                    // Cached adaptive streams do not have an exportable file URI.
                    if(selectedRows.none { it.offline }) IconButton(enabled = selectedRows.any { it.item.destUri != null }, onClick = { coordinator.share(selectedRows.map { it.item }.filter { it.destUri != null }) }) { Icon(Icons.Outlined.Share, stringResource(R.string.download_share)) }
                    IconButton(onClick = { requestDelete(selectedRows) }) { Icon(Icons.Outlined.Delete, stringResource(R.string.download_delete)) }
                } else Box {
                    IconButton(onClick = { pageMenu = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.download_more)) }
                    DropdownMenu(expanded = pageMenu, onDismissRequest = { pageMenu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.download_pause_all)) }, onClick = { coordinator.pauseAll(); offline?.pauseAll(); pageMenu = false })
                        DropdownMenuItem(text = { Text(stringResource(R.string.download_resume_all)) }, onClick = { coordinator.resumeAll(); offline?.resumeAll(); pageMenu = false })
                        DropdownMenuItem(text = { Text(stringResource(R.string.download_clear_completed)) }, onClick = {
                            val completed = rows.filter { it.item.status == "completed" }
                            if(completed.any { it.offline }) confirmClearCompleted = true else delete(completed, false)
                            pageMenu = false
                        })
                        DropdownMenuItem(text = { Text(stringResource(R.string.download_settings)) }, onClick = { settingsVisible = true; pageMenu = false })
                    }
                }
            },
        )
    }, snackbarHost = { if(snackbarHostState == null) MiruSnackbarHost(snackbar, Modifier.padding(8.dp)) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            MiruSearchField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.download_search),
                clearLabel = stringResource(R.string.download_clear_search),
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DownloadCategory.entries.forEach { value ->
                    MiruFilterChip(
                        selected = category == value,
                        onClick = { category = value },
                        label = { Text(categoryLabel(value)) },
                        reducedMotion = reducedMotion,
                    )
                }
            }
            DownloadStorageBar(coordinator, offline)
            if(groups.isEmpty()) Column(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Download, null, Modifier.size(56.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(16.dp)); Text(stringResource(if(filter.isEmpty() && category == DownloadCategory.ALL) R.string.download_empty else R.string.download_no_results))
            } else LazyColumn(Modifier.weight(1f), state = scroll) {
                val fadeSpec = tween<Float>(if (reducedMotion) MiruMotion.short2 else MiruMotion.medium1, easing = MiruMotion.standard)
                val placeSpec = if (reducedMotion) null else tween<androidx.compose.ui.unit.IntOffset>(MiruMotion.medium1, easing = MiruMotion.standard)
                groups.forEach { (group, grouped) ->
                    item(key = "date-${group.name}", contentType = "date") {
                        Text(dateGroupLabel(group), Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { heading() }, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    }
                    items(grouped, key = { it.key }, contentType = { "download" }) { row ->
                        val item = row.item
                        val hasProgress = when (item.status) {
                            "running", "paused", "waiting_network", "queued" -> true
                            else -> false
                        }
                        val completed = item.status == "completed"
                        val progress = if (item.totalBytes > 0) item.downloadedBytes.toFloat() / item.totalBytes else row.percent / 100f
                        val completion = remember(row.key) { Animatable(if (completed) 1f else 0f) }
                        LaunchedEffect(completed, reducedMotion) {
                            if (completed) {
                                val duration = if (reducedMotion) MiruMotion.short2 else MiruMotion.short3
                                withReducedMotionFade(reducedMotion) { completion.animateTo(1f, tween(duration)) }
                            } else completion.snapTo(0f)
                        }
                        var menu by remember(row.key) { mutableStateOf(false) }
                        val swipe = rememberSwipeToDismissBoxState()
                        val askToDelete by rememberUpdatedState { requestDelete(listOf(row)) }
                        // Progress updates must not retrigger a dismissal while the row is returning.
                        val onDismiss = remember(swipe) {
                            { direction: SwipeToDismissBoxValue ->
                                if (direction == SwipeToDismissBoxValue.EndToStart) {
                                    scope.launch { swipe.reset() }
                                    askToDelete()
                                }
                            }
                        }
                        SwipeToDismissBox(
                            state = swipe,
                            enableDismissFromStartToEnd = false,
                            gesturesEnabled = selected.isEmpty(),
                            onDismiss = onDismiss,
                            modifier = Modifier.animateItem(fadeInSpec = fadeSpec, placementSpec = placeSpec, fadeOutSpec = fadeSpec),
                            backgroundContent = {
                                if (swipe.dismissDirection == SwipeToDismissBoxValue.EndToStart) {
                                    Box(
                                        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.errorContainer).padding(24.dp),
                                        contentAlignment = Alignment.CenterEnd,
                                    ) {
                                        Icon(Icons.Outlined.Delete, null, tint = MaterialTheme.colorScheme.onErrorContainer)
                                    }
                                }
                            },
                        ) {
                            ListItem(
                                modifier = Modifier.testTag(if(row.offline) "offline_download_${item.id}" else "file_download_${item.id}").combinedClickable(
                                    onClick = { if(selected.isNotEmpty()) selected = if(row.key in selected) selected - row.key else selected + row.key else if(item.status == "completed") open(row) else menu = true },
                                    onLongClick = { focusManager.clearFocus(); selected = selected + row.key },
                                ),
                                content = { Text(item.fileName, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                                supportingContent = {
                                    Column {
                                        if(row.offline) Text(stringResource(R.string.download_offline_quality, row.quality.orEmpty()), style = MaterialTheme.typography.bodySmall)
                                        Text(
                                            if (item.status == "removing") stringResource(R.string.download_removing) else downloadStatusLabel(context, item),
                                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                                            color = lerp(MaterialTheme.colorScheme.onSurfaceVariant, MaterialTheme.colorScheme.onSurface, completion.value),
                                        )
                                        if (hasProgress || completed && completion.value < 1f) {
                                            Spacer(Modifier.height(8.dp))
                                            val bar = Modifier.fillMaxWidth().testTag("download-row-progress")
                                                .graphicsLayer { alpha = if (completed) 1f - completion.value else 1f }
                                            if (completed || progress >= 0f) {
                                                LinearProgressIndicator(progress = { if (completed) 1f else progress.coerceIn(0f, 1f) }, modifier = bar, drawStopIndicator = {})
                                            } else LinearProgressIndicator(modifier = bar)
                                        }
                                    }
                                },
                                leadingContent = {
                                    if(selected.isNotEmpty()) Checkbox(row.key in selected, { checked -> selected = if(checked) selected + row.key else selected - row.key })
                                    else if (hasProgress || completed) DownloadLeadingThumb(row, completed, progress, completion.value, reducedMotion)
                                    else Icon(when(item.category) {
                                        DownloadCategory.VIDEO -> if(row.offline) Icons.Outlined.OfflinePin else Icons.Outlined.Movie
                                        DownloadCategory.AUDIO -> Icons.Outlined.MusicNote
                                        DownloadCategory.IMAGE -> Icons.Outlined.Image
                                        DownloadCategory.ARCHIVE -> Icons.Outlined.FolderZip
                                        else -> Icons.Outlined.Description
                                    }, null)
                                },
                                trailingContent = {
                                    Row {
                                        if(item.status in setOf("running", "queued", "waiting_network")) IconButton(onClick = { pause(row) }) { Icon(Icons.Outlined.Pause, stringResource(R.string.download_pause)) }
                                        else if(item.status in setOf("paused", "failed")) IconButton(onClick = { resume(row) }) { Icon(if(item.status == "failed") Icons.Outlined.Refresh else Icons.Outlined.PlayArrow, stringResource(R.string.download_resume)) }
                                        Box {
                                            IconButton(onClick = { menu = true }, enabled = item.status != "removing") { Icon(Icons.Outlined.MoreVert, stringResource(R.string.download_more)) }
                                            DropdownMenu(menu, { menu = false }) {
                                                if(item.status == "completed") {
                                                    DropdownMenuItem(text = { Text(stringResource(R.string.download_open)) }, onClick = { open(row); menu = false })
                                                    if(!row.offline) DropdownMenuItem(text = { Text(stringResource(R.string.download_share)) }, onClick = { coordinator.share(item); menu = false })
                                                }
                                                if(!row.offline) DropdownMenuItem(text = { Text(stringResource(R.string.download_copy_link)) }, onClick = {
                                                    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(item.fileName, item.url))
                                                    menu = false
                                                    scope.launch { snackbar.showSnackbar(linkCopied, duration = SnackbarDuration.Short) }
                                                })
                                                DropdownMenuItem(text = { Text(stringResource(R.string.download_rename)) }, onClick = { rename = row; menu = false })
                                                if(item.status == "completed" && !row.offline && item.destUri != null) {
                                                    DropdownMenuItem(text = { Text(stringResource(R.string.download_show_in_files)) }, onClick = { menu = false; coordinator.showInFileManager(item) })
                                                }
                                                if(item.status in setOf("running", "queued", "paused", "waiting_network", "failed")) DropdownMenuItem(text = { Text(stringResource(R.string.download_cancel)) }, onClick = { cancel(row); menu = false })
                                                DropdownMenuItem(text = { Text(stringResource(R.string.download_delete)) }, onClick = { menu = false; requestDelete(listOf(row)) })
                                            }
                                        }
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    confirmDelete?.let { target ->
        val includesOffline = target.any { it.offline }
        val includesFiles = target.any { !it.offline && it.item.destUri != null }
        AlertDialog(onDismissRequest = { confirmDelete = null }, title = { Text(stringResource(if(includesOffline) R.string.download_delete_offline else R.string.download_delete_files)) },
            text = { Text(stringResource(if(includesOffline) R.string.download_delete_offline_detail else R.string.download_delete_files_detail)) },
            dismissButton = {
                TextButton(onClick = { confirmDelete = null }) { Text(stringResource(R.string.download_cancel)) }
                if(!includesOffline || includesFiles) TextButton(onClick = { delete(target, false); confirmDelete = null }) { Text(stringResource(if(includesOffline) R.string.download_keep_ordinary_files else R.string.download_record_only)) }
            },
            confirmButton = { TextButton(onClick = { delete(target, true); confirmDelete = null }) { Text(stringResource(R.string.download_delete)) } },
        )
    }
    if(confirmClearCompleted) AlertDialog(onDismissRequest = { confirmClearCompleted = false }, title = { Text(stringResource(R.string.download_clear_completed)) },
        text = { Text(stringResource(R.string.download_clear_completed_offline)) },
        dismissButton = { TextButton(onClick = { confirmClearCompleted = false }) { Text(stringResource(R.string.download_cancel)) } },
        confirmButton = { TextButton(onClick = { delete(rows.filter { it.item.status == "completed" }, false); confirmClearCompleted = false }) { Text(stringResource(R.string.download_delete)) } },
    )
    rename?.let { row ->
        var name by remember(row.key) { mutableStateOf(row.item.fileName) }
        AlertDialog(onDismissRequest = { rename = null }, title = { Text(stringResource(R.string.download_rename)) },
            text = { OutlinedTextField(name, { name = it }, singleLine = true) },
            dismissButton = { TextButton(onClick = { rename = null }) { Text(stringResource(R.string.download_cancel)) } },
            confirmButton = { TextButton(enabled = name.isNotBlank(), onClick = { if(row.offline) offline?.rename(row.item.id, name) else coordinator.rename(row.item.id, name); rename = null }) { Text(stringResource(R.string.download_save)) } },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadConfirmSheet(request:DownloadRequest,onDismiss:()->Unit,onConfirm:(DownloadRequest)->Unit) {
    val context=LocalContext.current
    val defaults by DownloadCoordinator.get(context).settings.collectAsStateWithLifecycle()
    var name by remember(request){mutableStateOf(DownloadLogic.fileName(null,request.fileName?:request.url,request.mimeType))}
    var directory by remember(request){mutableStateOf(request.directoryUri?:defaults.directoryUri)}
    LaunchedEffect(defaults.directoryUri){if(directory==null)directory=defaults.directoryUri}
    MiruBottomSheet(onDismissRequest = onDismiss) { closeWith ->
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp),verticalArrangement=Arrangement.spacedBy(16.dp)) {
            Text(stringResource(R.string.download_confirm_title),style=MaterialTheme.typography.titleLarge)
            OutlinedTextField(name,{name=it},Modifier.fillMaxWidth(),singleLine=true,label={Text(stringResource(R.string.download_filename))})
            Text(if (request.contentLength >= 0) formatDownloadBytes(request.contentLength, LocalConfiguration.current.locales[0])
                else stringResource(R.string.download_unknown_size), style = MaterialTheme.typography.bodyMedium)
            DownloadFolderPicker(directory, onSelected = { directory = it }) { open ->
                TextButton(onClick = open) {
                    Icon(Icons.Outlined.FolderOpen, null)
                    Spacer(Modifier.width(8.dp))
                    Text(directory?.toUri()?.lastPathSegment
                        .orEmpty().ifBlank { stringResource(R.string.download_default_folder) })
                }
            }
            if(Build.VERSION.SDK_INT<29&&directory==null)Text(stringResource(R.string.download_choose_folder_required),color=MaterialTheme.colorScheme.error)
            if(request.isPrivate)Text(stringResource(R.string.download_private_warning),style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { closeWith(onDismiss) }) { Text(stringResource(R.string.download_cancel)) }
                Spacer(Modifier.width(8.dp))
                Button(
                    enabled = name.isNotBlank() && (Build.VERSION.SDK_INT >= 29 || directory != null),
                    onClick = {
                        val confirmed = request.copy(fileName = name, directoryUri = directory)
                        closeWith { onConfirm(confirmed) }
                    },
                ) { Text(stringResource(R.string.download_start)) }
            }
        }
    }
}

@Composable private fun categoryLabel(category:DownloadCategory):String=stringResource(when(category){DownloadCategory.ALL->R.string.download_all;DownloadCategory.VIDEO->R.string.download_video;DownloadCategory.AUDIO->R.string.download_audio;DownloadCategory.IMAGE->R.string.download_image;DownloadCategory.DOCUMENT->R.string.download_document;DownloadCategory.ARCHIVE->R.string.download_archive;DownloadCategory.PACKAGE->R.string.download_package;DownloadCategory.OTHER->R.string.download_other})

@Composable private fun dateGroupLabel(group: DownloadDateGroup): String = stringResource(when (group) {
    DownloadDateGroup.TODAY -> R.string.download_today
    DownloadDateGroup.YESTERDAY -> R.string.download_yesterday
    DownloadDateGroup.THIS_WEEK -> R.string.download_this_week
    DownloadDateGroup.EARLIER -> R.string.download_earlier
})
