// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.tabs

internal data class TabSlotBounds(
    val id: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

/**
 * Pure hit-testing & ordering helpers for 2-column tab tray drag-to-reorder.
 */
internal object TabReorderLogic {
    /** Signed fraction of the maximum speed. Only the two edge bands scroll. */
    fun edgeSpeed(y: Float, height: Float, band: Float): Float {
        if (height <= 0f || band <= 0f) return 0f
        val edge = band.coerceAtMost(height / 2)
        return when {
            y < edge -> (y / edge - 1f).coerceAtLeast(-1f)
            y > height - edge -> (1f - (height - y) / edge).coerceAtMost(1f)
            else -> 0f
        }
    }

    fun findTabAt(x: Float, y: Float, slots: Collection<TabSlotBounds>): String? =
        slots.firstOrNull { it.contains(x, y) }?.id

    fun findDropTarget(
        draggedId: String,
        pointerX: Float,
        pointerY: Float,
        slots: Collection<TabSlotBounds>,
    ): String? {
        // During spring placement two slots can temporarily overlap. Do not
        // move back over the neighbour that is still leaving our new position.
        if (slots.any { it.id == draggedId && it.contains(pointerX, pointerY) }) return null
        return findTabAt(pointerX, pointerY, slots)
    }

    fun <T> moveItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return items
        return items.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex, moved)
        }
    }
}
