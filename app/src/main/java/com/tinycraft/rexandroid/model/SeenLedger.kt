package com.tinycraft.rexandroid.model

import android.content.Context
import android.content.SharedPreferences

/**
 * Remembers, per block, the newest program status the user has looked at, so a done or error
 * mark stays cleared after the app restarts. Rex servers don't track this; each client does.
 */
interface SeenLedger {
    fun get(blockId: String): Long
    fun put(blockId: String, at: Long)

    companion object {
        val NONE = object : SeenLedger {
            override fun get(blockId: String) = 0L
            override fun put(blockId: String, at: Long) {}
        }
    }
}

class PrefsSeenLedger(context: Context) : SeenLedger {
    private val prefs: SharedPreferences = context.getSharedPreferences("rex-seen", Context.MODE_PRIVATE)

    override fun get(blockId: String): Long = prefs.getLong(blockId, 0L)

    override fun put(blockId: String, at: Long) {
        if (at <= get(blockId)) return
        val edit = prefs.edit().putLong(blockId, at)
        // Closed blocks never come back; keep only the most recently seen ones.
        val others = prefs.all.filterKeys { it != blockId }
        if (others.size >= MAX) {
            others.entries.sortedBy { it.value as? Long ?: 0L }.take(others.size - MAX + 1).forEach { edit.remove(it.key) }
        }
        edit.apply()
    }

    private companion object { const val MAX = 400 }
}
