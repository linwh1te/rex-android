package com.tinycraft.rexandroid.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlockMetaTest {
    @Test
    fun doneIsMarkedUntilSeen() {
        val done = BlockMeta(activity = ActivityState.DONE, activityAt = 200)
        assertTrue(done.unseen)
        assertEquals(ActivityState.DONE, done.badge)
        val seen = done.copy(seenAt = 200)
        assertFalse(seen.unseen)
        assertEquals(ActivityState.NONE, seen.badge)
        // A later report asks for attention again.
        assertEquals(ActivityState.DONE, seen.copy(activityAt = 300).badge)
    }

    @Test
    fun errorClearsOnceSeen() {
        assertEquals(ActivityState.ERROR, BlockMeta(activity = ActivityState.ERROR, activityAt = 5).badge)
        assertEquals(ActivityState.NONE, BlockMeta(activity = ActivityState.ERROR, activityAt = 5, seenAt = 5).badge)
    }

    @Test
    fun workingAndBlockedStayWhenSeen() {
        assertEquals(ActivityState.WORKING, BlockMeta(activity = ActivityState.WORKING, activityAt = 5, seenAt = 9).badge)
        assertEquals(ActivityState.BLOCKED, BlockMeta(activity = ActivityState.BLOCKED, activityAt = 5, seenAt = 9).badge)
        assertFalse(BlockMeta(activity = ActivityState.WORKING, activityAt = 9).unseen)
    }
}
