// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.tabs

import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.sign

/** The pointer stays in grid coordinates even while rows move underneath it. */
internal class TabGridDrag {
    val slots = mutableStateMapOf<String, TabSlotBounds>()
    var id by mutableStateOf<String?>(null)
        private set
    private var pointer by mutableStateOf(Offset.Zero)
    private var grab = Offset.Zero
    private var lastTarget: String? = null

    fun begin(position: Offset): Boolean {
        val hit = TabReorderLogic.findTabAt(position.x, position.y, slots.values) ?: return false
        val slot = slots[hit] ?: return false
        grab = position - Offset(slot.left, slot.top)
        pointer = position
        lastTarget = null
        id = hit
        return true
    }

    fun move(position: Offset) { pointer = position }

    fun end() {
        id = null
        lastTarget = null
    }

    /** Read in the graphics layer. Dragging should not recompose the card on every frame. */
    fun translation(): Offset {
        val slot = id?.let(slots::get) ?: return Offset.Zero
        return pointer - grab - Offset(slot.left, slot.top)
    }

    fun moveIfNeeded(height: Int, onMove: (String, String) -> Unit) {
        val active = id ?: return
        val y = pointer.y.coerceIn(0f, (height - 1).coerceAtLeast(0).toFloat())
        val target = TabReorderLogic.findDropTarget(active, pointer.x, y, slots.values)
        if (target != null && target != lastTarget) onMove(active, target)
        lastTarget = target
    }

    fun speed(height: Int, band: Float): Float = TabReorderLogic.edgeSpeed(pointer.y, height.toFloat(), band)
}

@Composable
internal fun ScrollWhileDragging(drag: TabGridDrag, grid: LazyGridState, onMove: (String, String) -> Unit) {
    val move by rememberUpdatedState(onMove)
    val density = LocalDensity.current
    LaunchedEffect(drag.id, grid, density) {
        if (drag.id == null) return@LaunchedEffect
        val band = with(density) { 64.dp.toPx() }
        val maxSpeed = with(density) { 760.dp.toPx() }
        fun speed() = drag.speed(grid.layoutInfo.viewportSize.height, band)
        // Only request frames while a finger is in an edge band and scrolling is possible.
        snapshotFlow {
            val direction = speed().sign
            when {
                direction < 0f && grid.canScrollBackward -> -1
                direction > 0f && grid.canScrollForward -> 1
                else -> 0
            }
        }.collectLatest { direction ->
            if (direction == 0) return@collectLatest
            var previous = withFrameNanos { it }
            while (drag.id != null) {
                val now = withFrameNanos { it }
                val seconds = (now - previous).coerceIn(0L, 50_000_000L) / 1_000_000_000f
                previous = now
                val delta = speed() * maxSpeed * seconds
                if (delta == 0f || grid.scrollBy(delta) == 0f) break
                drag.moveIfNeeded(grid.layoutInfo.viewportSize.height, move)
            }
        }
    }
}
