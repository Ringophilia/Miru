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
    fun findTabAt(x: Float, y: Float, slots: Collection<TabSlotBounds>): String? =
        slots.firstOrNull { it.contains(x, y) }?.id

    fun findDropTarget(
        draggedId: String,
        pointerX: Float,
        pointerY: Float,
        slots: Collection<TabSlotBounds>,
    ): String? = slots.firstOrNull { it.id != draggedId && it.contains(pointerX, pointerY) }?.id

    fun <T> moveItem(items: List<T>, fromIndex: Int, toIndex: Int): List<T> {
        if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return items
        return items.toMutableList().apply {
            val moved = removeAt(fromIndex)
            add(toIndex, moved)
        }
    }
}
