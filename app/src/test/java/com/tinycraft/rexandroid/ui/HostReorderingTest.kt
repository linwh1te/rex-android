package com.tinycraft.rexandroid.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HostReorderingTest {
    private val ids = listOf("a", "b", "c", "d")
    private val bounds = ids.mapIndexed { i, id -> id to HostRowBounds(i * 50f, 50f) }.toMap()

    @Test
    fun movesOnlyWhenCrossingRowCenters() {
        assertNull(hostReorderTarget(ids, "b", 100f, bounds))
        assertEquals("c", hostReorderTarget(ids, "b", 126f, bounds))
        assertEquals("d", hostReorderTarget(ids, "b", 250f, bounds))
        assertEquals("a", hostReorderTarget(ids, "b", 24f, bounds))
        assertNull(hostReorderTarget(ids, "a", -100f, bounds))
        assertNull(hostReorderTarget(ids, "d", 300f, bounds))
    }

    @Test
    fun waitsForBoundsAfterLayoutChanges() {
        assertNull(hostReorderTarget(listOf("b", "a", "c", "d"), "b", 200f, bounds))
        assertNull(hostReorderTarget(ids, "b", 200f, bounds - "c"))
        assertNull(hostReorderTarget(ids, "missing", 200f, bounds))
    }

    @Test
    fun draggedRowStaysUnderPointerAfterLayoutMoves() {
        val state = HostReorderState()
        state.bounds.putAll(bounds)
        state.start("b", 70f)
        state.dragBy(60f)
        assertEquals(135f, state.draggedCenter, 0f)
        assertEquals(60f, state.translation("b"), 0f)
        state.bounds["b"] = HostRowBounds(100f, 50f)
        assertEquals(10f, state.translation("b"), 0f)
        assertEquals(0f, state.translation("a"), 0f)
        state.finish()
        assertEquals("b", state.draggedId)
        assertTrue(state.finishing)
        state.end()
        assertEquals(0f, state.translation("b"), 0f)
    }
}
