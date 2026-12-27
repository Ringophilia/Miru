// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0

package app.miru.tabs

import androidx.core.net.toUri
import android.graphics.Bitmap
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.selectableGroup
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
import androidx.compose.ui.input.pointer.PointerEventPass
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
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.text.rememberTextMeasurer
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
    val drag = remember(incognito) { TabGridDrag() }
    var gridOrigin by remember { mutableStateOf(Offset.Zero) }
    val view = LocalView.current
    val visibleTabs = remember(tabs, incognito) { tabs.filter { it.incognito == incognito } }
    val activeIds = remember(visibleTabs) { visibleTabs.mapTo(mutableSetOf()) { it.id } }
    val currentVisibleTabs by rememberUpdatedState(visibleTabs)
    val currentMoveTab by rememberUpdatedState(onMoveTab)

    LaunchedEffect(incognito) {
        selecting = false
        selectedIds = emptySet()
    }
    LaunchedEffect(activeIds) {
        selectedIds = selectedIds.intersect(activeIds)
        drag.slots.keys.retainAll(activeIds)
        if (visibleTabs.isEmpty()) selecting = false
        if (drag.id !in activeIds) drag.end()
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
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 4.dp)
                        .testTag("tabs-selection-bar"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { selecting = false; selectedIds = emptySet() }) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, stringResource(R.string.tabs_exit_selection))
                    }
                    SelectionSummary(selectedIds.size, allSelected, Modifier.weight(1f)) {
                        selectedIds = if (allSelected) emptySet() else activeIds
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
                Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(
                        onClick = { onNewTab(addBounds) },
                        modifier = Modifier.testTag("tabs-add-button").onGloballyPositioned { coordinates ->
                            addBounds = coordinates.boundsInRoot().takeUnless { it.isEmpty }
                        },
                    ) { Icon(Icons.Outlined.Add, stringResource(R.string.tabs_new)) }
                    TabGroups(incognito, onIncognitoChanged, reducedMotion, Modifier.weight(1f))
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
                val grid = rememberLazyGridState(initialFirstVisibleItemIndex = selectedIndex / 2 * 2)
                val move: (String, String) -> Unit = { from, to ->
                    currentMoveTab(from, to)
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                ScrollWhileDragging(drag, grid, move)
                val gridModifier = Modifier
                    .fillMaxSize()
                    .onGloballyPositioned { gridOrigin = it.positionInRoot() }
                    .pointerInput(selecting, drag, grid) {
                        if (selecting) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (currentVisibleTabs.size < 2) return@awaitEachGesture
                            val held = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
                            if (!drag.begin(held.position)) return@awaitEachGesture
                            view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                            try {
                                // Before a long press the grid and horizontal dismiss
                                // gesture have priority. Once lifted, claim movement
                                // before the grid's scrollable modifier consumes it.
                                while (drag.id != null) {
                                    val event = awaitPointerEvent(PointerEventPass.Initial)
                                    val change = event.changes.singleOrNull { it.id == held.id } ?: break
                                    if (change.isConsumed) break
                                    change.consume()
                                    if (!change.pressed) break
                                    drag.move(change.position)
                                    drag.moveIfNeeded(size.height, move)
                                }
                            } finally {
                                drag.end()
                            }
                        }
                    }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    state = grid,
                    userScrollEnabled = drag.id == null,
                    modifier = gridModifier,
                    contentPadding = PaddingValues(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    itemsIndexed(visibleTabs, key = { _, tab -> tab.id }) { index, tab ->
                        val isDragging = drag.id == tab.id
                        val isChecked = tab.id in selectedIds
                        TabCard(
                            tab = tab,
                            selected = tab.id == selectedTabId,
                            selecting = selecting,
                            checked = isChecked,
                            dragging = isDragging,
                            reorderActive = drag.id != null,
                            dragOffset = drag::translation,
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
                                    drag.slots.remove(tab.id)
                                } else {
                                    drag.slots[tab.id] = TabSlotBounds(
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
                                    placementSpec = if (reducedMotion || isDragging) null else spring(MiruMotion.springDamping, MiruMotion.springStiffness),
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
private fun SelectionSummary(count: Int, allSelected: Boolean, modifier: Modifier, onToggle: () -> Unit) {
    val title = pluralStringResource(R.plurals.tabs_selected_count, count, count)
    val select = stringResource(R.string.tabs_select_all)
    val clear = stringResource(R.string.tabs_deselect_all)
    val action = if (allSelected) clear else select
    val titleStyle = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
    val actionStyle = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val textWidth = remember(measurer, title, select, clear, titleStyle, actionStyle) {
        measurer.measure(title, titleStyle, maxLines = 1).size.width + maxOf(
            measurer.measure(select, actionStyle, maxLines = 1).size.width,
            measurer.measure(clear, actionStyle, maxLines = 1).size.width,
        )
    }
    BoxWithConstraints(modifier) {
        val compact = with(LocalDensity.current) { textWidth.toDp() + 48.dp > maxWidth }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                title, Modifier.weight(1f).padding(horizontal = 8.dp), style = titleStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            if (compact) {
                IconButton(onClick = onToggle, modifier = Modifier.testTag("tabs-select-all")) {
                    Icon(if (allSelected) Icons.Outlined.Deselect else Icons.Outlined.SelectAll, action)
                }
            } else {
                TextButton(onClick = onToggle, modifier = Modifier.testTag("tabs-select-all")) {
                    Text(action, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun TabGroups(incognito: Boolean, onChange: (Boolean) -> Unit, reduced: Boolean, modifier: Modifier) {
    val regular = stringResource(R.string.tabs_regular)
    val privateLabel = stringResource(R.string.tabs_incognito)
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val textWidth = remember(measurer, regular, privateLabel, style) {
        measurer.measure(regular, style, maxLines = 1).size.width +
            measurer.measure(privateLabel, style, maxLines = 1).size.width
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        // Reserve both chip paddings, the eye, the animated check and their gaps.
        // Use the same layout in both groups so the tap targets don't jump.
        val compact = with(LocalDensity.current) { textWidth.toDp() + 120.dp > maxWidth }
        FlowRow(
            Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(if (compact) 4.dp else 8.dp, Alignment.CenterHorizontally),
        ) {
            repeat(2) { index ->
                val isPrivate = index == 1
                val selected = incognito == isPrivate
                val label = if (isPrivate) privateLabel else regular
                if (compact) {
                    Surface(
                        selected = selected,
                        onClick = { onChange(isPrivate) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainer,
                        contentColor = if (selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        border = if (selected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary) else null,
                    ) {
                        Box(Modifier.padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
                            Text(label, style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                } else {
                    MiruFilterChip(
                        selected = selected,
                        onClick = { onChange(isPrivate) },
                        label = { Text(label, maxLines = 1) },
                        reducedMotion = reduced,
                        unselectedLeadingIcon = if (isPrivate) {
                            { Icon(Icons.Outlined.VisibilityOff, null, Modifier.size(18.dp)) }
                        } else null,
                    )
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
    dragOffset: () -> Offset,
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
            .onGloballyPositioned {
                // Keep the actual top edge when a card is partly scrolled offscreen.
                onBounds(if (it.boundsInRoot().isEmpty) null else Rect(it.positionInRoot(), it.size.toSize()))
            }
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
                .semantics {
                    this.selected = if (selecting) checked else selected
                    if (a11yActions.isNotEmpty()) customActions = a11yActions
                }
                .graphicsLayer {
                    if (dragging) {
                        val delta = dragOffset()
                        translationX = delta.x
                        translationY = delta.y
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
            val largeText = LocalDensity.current.fontScale >= 1.5f
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = if (largeText) 8.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
                if (!largeText || tab.url != "about:newtab") {
                    if (tab.url == "about:newtab") {
                        Icon(
                            if (tab.incognito) Icons.Outlined.VisibilityOff else Icons.Outlined.Tab,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        SiteIcon(tab.url, tab.title, size = 16.dp, bitmap = tab.icon, isPrivate = tab.incognito)
                    }
                    Spacer(Modifier.width(8.dp))
                }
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
                remember(tab.thumbnail) { tab.thumbnail.asImageBitmap() }, null,
                // A portrait viewport is taller than the card. Preserve the
                // top of the visible page, just like toolbar swipe previews.
                Modifier.fillMaxSize(), alignment = Alignment.TopCenter, contentScale = ContentScale.Crop,
            )
            tab.url == "about:newtab" -> Text(stringResource(R.string.tabs_miru), style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.primary)
            else -> Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Outlined.Public, null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(12.dp))
                Text(runCatching { tab.url.toUri().host }.getOrNull() ?: tab.url, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
