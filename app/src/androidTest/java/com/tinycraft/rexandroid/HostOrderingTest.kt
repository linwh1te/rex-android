package com.tinycraft.rexandroid

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tinycraft.rexandroid.model.HostConfig
import com.tinycraft.rexandroid.model.SettingsStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HostOrderingTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefsName = "host_ordering_test"
    private val context = object : ContextWrapper(base) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences =
            base.getSharedPreferences(prefsName, mode)
    }
    private val hosts = listOf(
        HostConfig(id = "a", label = "A", address = "a"),
        HostConfig(id = "b", label = "B", address = "b", enabled = false),
        HostConfig(id = "c", label = "C", address = "c", secret = "sealed"),
    )

    @Before
    fun setUp() { base.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit() }

    @After
    fun tearDown() { base.getSharedPreferences(prefsName, Context.MODE_PRIVATE).edit().clear().commit() }

    @Test
    fun orderSurvivesReloadAndSubsequentEdits() {
        val store = SettingsStore(context)
        store.saveHosts(hosts)
        assertTrue(store.moveHost("a", "c"))
        assertFalse(store.moveHost("a", "missing"))
        val reloaded = SettingsStore(context)
        assertEquals(listOf(hosts[1], hosts[2], hosts[0]), reloaded.hosts.value)

        reloaded.upsertHost(hosts[2].copy(label = "Edited"))
        reloaded.removeHost("b")
        reloaded.upsertHost(HostConfig(id = "d", label = "D", address = "d"))
        assertEquals(listOf("c", "a", "d"), SettingsStore(context).hosts.value.map { it.id })
        assertEquals("Edited", SettingsStore(context).hosts.value.first().label)
    }
}
