package com.tinycraft.rexandroid.model

import com.tinycraft.rexandroid.protocol.RexJson
import kotlinx.serialization.builtins.ListSerializer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class HostOrderingTest {
    private val hosts = listOf(
        HostConfig(id = "a", label = "A", address = "a"),
        HostConfig(id = "b", label = "B", address = "b", enabled = false),
        HostConfig(id = "c", label = "C", address = "c", secret = "sealed"),
        HostConfig(id = "d", label = "D", address = "d"),
    )

    @Test
    fun movesToTargetPositionInBothDirections() {
        assertEquals(listOf("b", "c", "d", "a"), moveHost(hosts, "a", "d").map { it.id })
        assertEquals(listOf("d", "a", "b", "c"), moveHost(hosts, "d", "a").map { it.id })
        assertEquals(listOf("a", "c", "b", "d"), moveHost(hosts, "b", "c").map { it.id })
        assertEquals(listOf("a", "b", "c", "d"), hosts.map { it.id })
    }

    @Test
    fun ignoresMissingOrUnchangedHosts() {
        assertSame(hosts, moveHost(hosts, "missing", "a"))
        assertSame(hosts, moveHost(hosts, "a", "missing"))
        assertSame(hosts, moveHost(hosts, "b", "b"))
        val empty = emptyList<HostConfig>()
        assertSame(empty, moveHost(empty, "a", "b"))
    }

    @Test
    fun reorderedConfigurationsSurviveSerialization() {
        val reordered = moveHost(hosts, "c", "a")
        val serializer = ListSerializer(HostConfig.serializer())
        val restored = RexJson.decodeFromString(serializer, RexJson.encodeToString(serializer, reordered))
        assertEquals(reordered, restored)
        assertEquals(hosts[2], restored.first())
    }
}
