// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.tabs

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TabReorderLogicTest {
    private val slots = listOf(
        TabSlotBounds("a", 0f, 0f, 100f, 160f),
        TabSlotBounds("b", 120f, 0f, 220f, 160f),
        TabSlotBounds("c", 0f, 180f, 100f, 340f),
        TabSlotBounds("d", 120f, 180f, 220f, 340f),
    )

    @Test
    fun findsTabAtAndDropTargetWithoutMatchingSelf() {
        assertEquals("a", TabReorderLogic.findTabAt(50f, 80f, slots))
        assertNull(TabReorderLogic.findTabAt(110f, 80f, slots))
        assertNull(TabReorderLogic.findDropTarget("a", 50f, 80f, slots))
        assertEquals("b", TabReorderLogic.findDropTarget("a", 150f, 40f, slots))
        assertEquals("d", TabReorderLogic.findDropTarget("a", 200f, 250f, slots))
    }

    @Test
    fun scrollsOnlyAtEdgesAndClampsWhenTheFingerLeavesTheGrid() {
        assertEquals(0f, TabReorderLogic.edgeSpeed(250f, 500f, 80f), 0f)
        assertEquals(-0.5f, TabReorderLogic.edgeSpeed(40f, 500f, 80f), 0f)
        assertEquals(0.5f, TabReorderLogic.edgeSpeed(460f, 500f, 80f), 0f)
        assertEquals(1f, TabReorderLogic.edgeSpeed(610f, 500f, 80f), 0f)
        assertEquals(-1f, TabReorderLogic.edgeSpeed(-10f, 500f, 80f), 0f)
        assertEquals(0f, TabReorderLogic.edgeSpeed(20f, 40f, 80f), 0f)
    }

    @Test
    fun gridTranslationTracksTheOriginalGrabPointAcrossAReorderAndScroll() {
        val drag = TabGridDrag()
        slots.forEach { drag.slots[it.id] = it }
        drag.begin(Offset(20f, 30f))
        drag.move(Offset(155f, 50f))
        assertEquals(Offset(135f, 20f), drag.translation())
        val moves = mutableListOf<Pair<String, String>>()
        repeat(3) { drag.moveIfNeeded(400) { from, to -> moves.add(from to to) } }
        assertEquals(listOf("a" to "b"), moves)
        drag.slots["a"] = slots[1].copy(id = "a", top = -10f)
        assertEquals(Offset(15f, 30f), drag.translation())
        drag.end()
        assertEquals(Offset.Zero, drag.translation())
    }

    @Test
    fun overlappingSpringAnimationDoesNotSwapBackOverTheDraggedItem() {
        val overlap = slots + TabSlotBounds("active", 0f, 0f, 100f, 160f)
        assertNull(TabReorderLogic.findDropTarget("active", 50f, 80f, overlap))
    }

    @Test
    fun moveItemPreservesRemainingOrder() {
        assertEquals(listOf("b", "c", "a", "d"), TabReorderLogic.moveItem(listOf("a", "b", "c", "d"), 0, 2))
        assertEquals(listOf("d", "a", "b", "c"), TabReorderLogic.moveItem(listOf("a", "b", "c", "d"), 3, 0))
        assertEquals(listOf("a", "b"), TabReorderLogic.moveItem(listOf("a", "b"), 0, 0))
    }
}
