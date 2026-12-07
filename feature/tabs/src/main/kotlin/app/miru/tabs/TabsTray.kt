// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.tabs

import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import app.miru.design.AnchoredMenu
import app.miru.design.MiruFilterChip
import app.miru.design.MiruMotion
import app.miru.design.SiteIcon
import app.miru.design.withReducedMotionFade
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

data class TabItem(
    val id: String,
    val title: String,
    val url: String,
    val incognito: Boolean,
    val thumbnail: Bitmap? = null,
    val icon: Bitmap? = null,
)

@Composable
fun TabsTray(
    tabs: List<TabItem>,
    selectedTabId: String?,
    incognito: Boolean,
    onIncognitoChanged: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onClose: (String) -> Unit,
    onNewTab: (Rect?) -> Unit,
    onCloseAll: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    progress: () -> Float = { 1f },
    transformingTabId: String? = null,
    reducedMotion: Boolean = false,
    onCardBounds: (String, Rect?) -> Unit = { _, _ -> },
    onCloseTabs: (Set<String>) -> Unit = { ids -> ids.forEach(onClose) },
    onMoveTab: (fromId: String, toId: String) -> Unit = { _, _ -> },
) {
    var menuOpen by remember { mutableStateOf(false) }
    var addBounds by remember { mutableStateOf<Rect?>(null) }
    var selecting by remember { mutableStateOf(false) }
    var selectedIds by remember { mutableStateOf(emptySet<String>()) }
    var draggingId by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    var gridOrigin by remember { mutableStateOf(Offset.Zero) }
    val slotBounds = remember { mutableStateMapOf<String, TabSlotBounds>() }
    val view = LocalView.current
    val visibleTabs = tabs.filter { it.incognito == incognito }
    val currentVisibleTabs by rememberUpdatedState(visibleTabs)
    val currentMoveTab by rememberUpdatedState(onMoveTab)
    val moveEarlierLabel = stringResource(R.string.tabs_move_earlier)
    val moveLaterLabel = stringResource(R.string.tabs_move_later)

    LaunchedEffect(incognito) {
        selecting = false
        selectedIds = emptySet()
        draggingId = null
        dragOffset = Offset.Zero
        slotBounds.clear()
    }
    LaunchedEffect(visibleTabs.map { it.id }) {
        val activeIds = visibleTabs.map { it.id }.toSet()
        selectedIds = selectedIds.intersect(activeIds)
        slotBounds.keys.retainAll(activeIds)
        if (visibleTabs.isEmpty()) selecting = false
        if (draggingId != null && draggingId !in activeIds) {
            draggingId = null
            dragOffset = Offset.Zero
        }
    }
    BackHandler(enabled = selecting) {
        selecting = false
        selectedIds = emptySet()
    }

    Surface(modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainer) {
        Column {
            if (selecting) {
                val allSelected = visibleTabs.isNotEmpty() && selectedIds.size == visibleTabs.size
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(64.dp)
                        .padding(horizontal = 4.dp)
                        .testTag("tabs-selection-bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { selecting = false; selectedIds = emptySet() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.tabs_exit_selection))
                    }
                    Text(
                        stringResource(R.string.tabs_selected_count, selectedIds.size),
                        Modifier.weight(1f).padding(horizontal = 8.dp),
                        style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                    )
                    TextButton(
                        onClick = {
                            selectedIds = if (allSelected) emptySet() else visibleTabs.map { it.id }.toSet()
                        },
                        modifier = Modifier.testTag("tabs-select-all"),
                    ) {
                        Text(stringResource(if (allSelected) R.string.tabs_deselect_all else R.string.tabs_select_all))
                    }
                    IconButton(
                        enabled = selectedIds.isNotEmpty(),
                        onClick = {
                            val toClose = selectedIds
                            selecting = false
                            selectedIds = emptySet()
                            onCloseTabs(toClose)
                        },
                        modifier = Modifier.testTag("tabs-close-selected"),
                    ) {
                        Icon(Icons.Outlined.Delete, stringResource(R.string.tabs_close_selected))
                    }
                }
            } else {
                Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onNewTab(addBounds) },
                        modifier = Modifier.testTag("tabs-add-button").onGloballyPositioned { coordinates ->
                            addBounds = coordinates.boundsInRoot().takeUnless { it.isEmpty }
                        },
                    ) { Icon(Icons.Outlined.Add, stringResource(R.string.tabs_new)) }
                    Row(Modifier.weight(1f), horizontalArrangement = Arrangement.Center) {
                        MiruFilterChip(
                            selected = !incognito,
                            onClick = { onIncognitoChanged(false) },
                            label = { Text(stringResource(R.string.tabs_regular)) },
                            reducedMotion = reducedMotion,
                        )
                        Spacer(Modifier.width(8.dp))
                        MiruFilterChip(
                            selected = incognito,
                            onClick = { onIncognitoChanged(true) },
                            label = { Text(stringResource(R.string.tabs_incognito)) },
                            reducedMotion = reducedMotion,
                            unselectedLeadingIcon = { Icon(Icons.Outlined.VisibilityOff, null, Modifier.size(18.dp)) },
                        )
                    }
                    Box(Modifier.testTag("tabs-overflow-anchor")) {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Outlined.MoreVert, stringResource(R.string.tabs_menu)) }
                        AnchoredMenu(menuOpen, onDismissRequest = { menuOpen = false }, reducedMotion = reducedMotion, modifier = Modifier.testTag("tabs-overflow-menu")) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tabs_select_multiple)) },
                                enabled = visibleTabs.isNotEmpty(),
                                onClick = {
                                    if (menuOpen) {
                                        menuOpen = false
                                        selecting = true
                                        selectedIds = emptySet()
                                    }
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tabs_close_all)) },
                                enabled = visibleTabs.isNotEmpty(),
                                onClick = {
                                    if (menuOpen) {
                                        menuOpen = false
                                        onCloseAll()
                                    }
                                },
                            )
                        }
                    }
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, stringResource(R.string.tabs_dismiss)) }
                }
            }
            if (visibleTabs.isEmpty()) {
                Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(if (incognito) Icons.Outlined.VisibilityOff else Icons.Outlined.Tab, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(if (incognito) R.string.tabs_empty_incognito else R.string.tabs_empty), style = MaterialTheme.typography.bodyLarge)
                    Spacer(Modifier.height(16.dp))
                    TextButton(onClick = { onNewTab(null) }) { Text(stringResource(R.string.tabs_new)) }
                }
            } else key(incognito) {
                val selectedIndex = visibleTabs.indexOfFirst { it.id == selectedTabId }.coerceAtLeast(0)
                val gridModifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { gridOrigin = it.positionInRoot() }
                    .pointerInput(selecting, incognito) {
                        if (selecting) return@pointerInput
                        var pointerInGrid = Offset.Zero
                        detectDragGesturesAfterLongPress(
                            onDragStart = { startOffset ->
                                if (currentVisibleTabs.size < 2) return@detectDragGesturesAfterLongPress
                                val hitId = TabReorderLogic.findTabAt(startOffset.x, startOffset.y, slotBounds.values)
                                if (hitId != null) {
                                    draggingId = hitId
                                    dragOffset = Offset.Zero
                                    pointerInGrid = startOffset
                                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                }
                            },
                            onDrag = { change, dragAmount ->
                                val activeId = draggingId ?: return@detectDragGesturesAfterLongPress
                                change.consume()
                                dragOffset += dragAmount
                                pointerInGrid += dragAmount
                                val targetId = TabReorderLogic.findDropTarget(
                                    activeId,
                                    pointerInGrid.x,
                                    pointerInGrid.y,
                                    slotBounds.values,
                                )
                                if (targetId != null) {
                                    currentMoveTab(activeId, targetId)
                                    dragOffset = Offset.Zero
                                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            },
                            onDragEnd = {
                                draggingId = null
                                dragOffset = Offset.Zero
                            },
                            onDragCancel = {
                                draggingId = null
                                dragOffset = Offset.Zero
                            },
                        )
                    }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = rememberLazyGridState(initialFirstVisibleItemIndex = selectedIndex / 2 * 2),
                    modifier = gridModifier,
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(visibleTabs, key = { _, tab -> tab.id }) { index, tab ->
                        val isDragging = draggingId == tab.id
                        val isChecked = tab.id in selectedIds
                        TabCard(
                            tab = tab,
                            selected = tab.id == selectedTabId,
                            selecting = selecting,
                            checked = isChecked,
                            dragging = isDragging,
                            reorderActive = draggingId != null,
                            dragOffset = if (isDragging) dragOffset else Offset.Zero,
                            onSelect = {
                                if (selecting) {
                                    selectedIds = if (isChecked) selectedIds - tab.id else selectedIds + tab.id
                                } else {
                                    onSelect(tab.id)
                                }
                            },
                            onClose = { onClose(tab.id) },
                            onBounds = { rect ->
                                onCardBounds(tab.id, rect)
                                if (rect == null) {
                                    slotBounds.remove(tab.id)
                                } else {
                                    slotBounds[tab.id] = TabSlotBounds(
                                        id = tab.id,
                                        left = rect.left - gridOrigin.x,
                                        top = rect.top - gridOrigin.y,
                                        right = rect.right - gridOrigin.x,
                                        bottom = rect.bottom - gridOrigin.y,
                                    )
                                }
                            },
                            onMoveEarlier = if (!selecting && visibleTabs.size > 1 && index > 0) {
                                { onMoveTab(tab.id, visibleTabs[index - 1].id) }
                            } else null,
                            onMoveLater = if (!selecting && visibleTabs.size > 1 && index < visibleTabs.lastIndex) {
                                { onMoveTab(tab.id, visibleTabs[index + 1].id) }
                            } else null,
                            modifier = Modifier
                                .zIndex(if (isDragging) 10f else 0f)
                                .animateItem(
                                    fadeInSpec = if (reducedMotion) null else tween(MiruMotion.short2),
                                    placementSpec = if (reducedMotion) null else spring(MiruMotion.springDamping, MiruMotion.springStiffness),
                                    fadeOutSpec = if (reducedMotion) null else tween(MiruMotion.short2),
                                )
                                .graphicsLayer {
                                    if (!reducedMotion) {
                                        val fraction = progress()
                                        if (tab.id == transformingTabId) {
                                            alpha = ((fraction - 0.8f) / 0.2f).coerceIn(0f, 1f)
                                        } else {
                                            scaleX = 0.92f + 0.08f * fraction
                                            scaleY = scaleX
                                        }
                                    }
                                },
                            reducedMotion = reducedMotion,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TabCard(
    tab: TabItem,
    selected: Boolean,
    selecting: Boolean,
    checked: Boolean,
    dragging: Boolean,
    reorderActive: Boolean,
    dragOffset: Offset,
    onSelect: () -> Unit,
    onClose: () -> Unit,
    onBounds: (Rect?) -> Unit,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    onMoveEarlier: (() -> Unit)? = null,
    onMoveLater: (() -> Unit)? = null,
) {
    val scope = rememberCoroutineScope()
    var offset by remember(tab.id) { mutableFloatStateOf(0f) }
    var cardWidth by remember { mutableIntStateOf(1) }
    var settle by remember { mutableStateOf<Job?>(null) }
    var closed by remember { mutableStateOf(false) }
    val closeTab by rememberUpdatedState(onClose)
    val view = LocalView.current
    val velocityThreshold = with(LocalDensity.current) { 1000.dp.toPx() }
    val newTab = stringResource(R.string.tabs_new)
    val closeLabel = stringResource(R.string.tabs_close_named, tab.title.ifBlank { newTab })
    val shape = RoundedCornerShape(12.dp)
    val latestBounds by rememberUpdatedState(onBounds)
    var crossedThreshold by remember(tab.id) { mutableStateOf(false) }
    DisposableEffect(tab.id) { onDispose { latestBounds(null) } }

    fun closeOnce() {
        if (!closed) {
            closed = true
            closeTab()
        }
    }

    fun finishSwipe(velocity: Float, cancelled: Boolean) {
        crossedThreshold = false
        if (closed) return
        val direction = if (cancelled) 0 else tabDismissDirection(offset, cardWidth.toFloat(), velocity, velocityThreshold)
        settle?.cancel()
        settle = scope.launch {
            val animation = Animatable(offset)
            val target = cardWidth.toFloat() * direction
            if (reducedMotion) withReducedMotionFade(true) {
                animation.animateTo(target, tween(MiruMotion.short2)) { offset = value }
            } else animation.animateTo(target, spring(MiruMotion.springDamping, MiruMotion.springStiffness), initialVelocity = velocity) {
                offset = value
            }
            if (direction != 0) closeOnce()
        }
    }

    val swipeModifier = if (selecting || reorderActive) Modifier else Modifier.pointerInput(tab.id, cardWidth, reducedMotion) {
        val tracker = VelocityTracker()
        val hapticType = if (Build.VERSION.SDK_INT >= 34) {
            HapticFeedbackConstants.GESTURE_THRESHOLD_ACTIVATE
        } else {
            HapticFeedbackConstants.CONTEXT_CLICK
        }
        detectHorizontalDragGestures(
            onDragStart = {
                tracker.resetTracking()
                settle?.cancel()
                crossedThreshold = false
            },
            onHorizontalDrag = { change, drag ->
                tracker.addPosition(change.uptimeMillis, change.position)
                if (!closed) {
                    offset = (offset + drag).coerceIn(-cardWidth.toFloat(), cardWidth.toFloat())
                    val pastThreshold = abs(offset) > cardWidth * 0.4f
                    if (pastThreshold && !crossedThreshold) view.performHapticFeedback(hapticType)
                    crossedThreshold = pastThreshold
                }
            },
            onDragCancel = { finishSwipe(0f, cancelled = true) },
            onDragEnd = { finishSwipe(tracker.calculateVelocity().x, cancelled = false) },
        )
    }

    // Track the pointer in the stationary grid slot, even as its visible card translates.
    Box(
        modifier
            .onGloballyPositioned { onBounds(it.boundsInRoot().takeUnless { bounds -> bounds.isEmpty }) }
            .onSizeChanged { cardWidth = it.width }
            .then(swipeModifier),
    ) {
        val borderColor = when {
            dragging -> MaterialTheme.colorScheme.primary
            selecting -> if (checked) MaterialTheme.colorScheme.primary else null
            selected -> MaterialTheme.colorScheme.primary
            else -> null
        }
        val moveEarlierLabel = stringResource(R.string.tabs_move_earlier)
        val moveLaterLabel = stringResource(R.string.tabs_move_later)
        val a11yActions = buildList {
            if (onMoveEarlier != null) add(CustomAccessibilityAction(moveEarlierLabel) { onMoveEarlier(); true })
            if (onMoveLater != null) add(CustomAccessibilityAction(moveLaterLabel) { onMoveLater(); true })
        }
        Column(
            Modifier
                .testTag("tabs-card-${tab.id}")
                .semantics { if (a11yActions.isNotEmpty()) customActions = a11yActions }
                .graphicsLayer {
                    if (dragging) {
                        translationX = if (reducedMotion) 0f else dragOffset.x
                        translationY = if (reducedMotion) 0f else dragOffset.y
                        val lift = if (reducedMotion) 1f else 1.04f
                        scaleX = lift
                        scaleY = lift
                        shadowElevation = if (reducedMotion) 0f else 12f
                    } else {
                        translationX = if (reducedMotion) 0f else offset
                        alpha = (1f - abs(offset) / cardWidth.coerceAtLeast(1)).coerceIn(0f, 1f)
                    }
                }
                .clip(shape)
                .background(if (checked) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.22f) else MaterialTheme.colorScheme.surface)
                .then(if (borderColor != null) Modifier.border(2.dp, borderColor, shape) else Modifier)
                .clickable(enabled = !closed && !dragging, onClick = onSelect),
        ) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                SiteIcon(tab.url, tab.title, size = 16.dp, bitmap = tab.icon, isPrivate = tab.incognito)
                Spacer(Modifier.width(8.dp))
                Text(tab.title.ifBlank { newTab }, Modifier.weight(1f), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (selecting) {
                    Checkbox(
                        checked = checked,
                        onCheckedChange = { onSelect() },
                        modifier = Modifier.testTag("tabs-checkbox-${tab.id}"),
                    )
                } else {
                    IconButton(onClick = { settle?.cancel(); closeOnce() }, enabled = !closed, modifier = Modifier.size(48.dp)) {
                        Icon(Icons.Outlined.Close, closeLabel, Modifier.size(18.dp))
                    }
                }
            }
            TabPagePreview(
                tab,
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(0.65f)
                    .padding(2.dp)
                    .clip(RoundedCornerShape(bottomStart = 10.dp, bottomEnd = 10.dp)),
            )
        }
    }
}

@Composable
fun TabPagePreview(tab: TabItem, modifier: Modifier = Modifier) {
    Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh), contentAlignment = Alignment.Center) {
        when {
            tab.incognito -> Icon(Icons.Outlined.VisibilityOff, stringResource(R.string.tabs_private_preview), Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            tab.thumbnail != null && !tab.thumbnail.isRecycled -> Image(
                remember(tab.thumbnail) { tab.thumbnail.asImageBitmap() }, tab.title,
                Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            )
            tab.url == "about:newtab" -> Text(stringResource(R.string.tabs_miru), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            else -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Public, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Text(runCatching { Uri.parse(tab.url).host }.getOrNull() ?: tab.url, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
