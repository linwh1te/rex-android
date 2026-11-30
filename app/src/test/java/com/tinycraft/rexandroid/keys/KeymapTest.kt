package com.tinycraft.rexandroid.keys

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeymapTest {
    private fun key(code: String, mods: Int = 0, unshifted: Int = 0) = RexKey(code, mods, unshifted = unshifted)

    @Test
    fun parsesSpecs() {
        assertEquals(KeySpec(Mods.SUPER or Mods.SHIFT, char = 'd'.code), KeySpec.parse("shift+cmd+d"))
        assertEquals(KeySpec(Mods.SUPER, physical = "digit_1"), KeySpec.parse("cmd+[Digit1]"))
        assertEquals(KeySpec(Mods.SHIFT, physical = "semicolon"), KeySpec.parse("shift+[Semicolon]"))
        assertEquals(KeySpec(Mods.SUPER, char = '['.code), KeySpec.parse("cmd+["))
        assertEquals(KeySpec(Mods.CTRL, name = "tab"), KeySpec.parse("ctrl+tab"))
        assertEquals(KeySpec(Mods.SHIFT, char = '\\'.code), KeySpec.parse("shift+\\"))
        assertEquals(KeySpec(Mods.SUPER, char = '+'.code), KeySpec.parse("cmd++"))
    }

    @Test
    fun defaultLayerBuilds() {
        val list = DefaultBindings.local(includeCtrlShift = true)
        assertTrue(list.size > 50)
        val goto3 = list.first { it.action == "client.tab.goto" && it.rawKeys[0] == "cmd+[Digit3]" }
        assertEquals("3", goto3.args!!["index"].toString())
    }

    @Test
    fun matchesKeysAndSequences() {
        fun b(keys: List<String>, action: String) = Binding(keys.map { KeySpec.parse(it)!! }, keys, action, null, null, null)
        val bindings = listOf(
            b(listOf("ctrl+a", "c"), "client.tab.new"),
            b(listOf("ctrl+a", "shift+5"), "pane.split"),
            b(listOf("ctrl+a", "[BracketLeft]"), "copy_mode"),
            b(listOf("cmd+t"), "client.tab.new"),
        )
        val m = KeyMatcher(bindings) { true }
        assertEquals(KeyMatch.None, m.offer(key("key_x", unshifted = 'x'.code)))
        assertEquals(KeyMatch.Pending, m.offer(key("key_a", Mods.CTRL, 'a'.code)))
        val run = m.offer(key("key_c", unshifted = 'c'.code))
        assertTrue(run is KeyMatch.Run && run.binding.action == "client.tab.new")
        // shift+5 (%) matches on the unshifted key.
        m.offer(key("key_a", Mods.CTRL, 'a'.code))
        val split = m.offer(key("digit_5", Mods.SHIFT, '5'.code))
        assertTrue(split is KeyMatch.Run && split.binding.action == "pane.split")
        // Physical key binding.
        m.offer(key("key_a", Mods.CTRL, 'a'.code))
        val copy = m.offer(key("bracket_left", 0, '['.code))
        assertTrue(copy is KeyMatch.Run && copy.binding.action == "copy_mode")
        // An unknown continuation abandons the sequence.
        m.offer(key("key_a", Mods.CTRL, 'a'.code))
        assertEquals(KeyMatch.Abandoned, m.offer(key("key_q", 0, 'q'.code)))
        // Single-key binding with Meta as Command.
        val t = m.offer(key("key_t", Mods.SUPER, 't'.code))
        assertTrue(t is KeyMatch.Run)
    }

    @Test
    fun specToKey() {
        val k = KeySpec.parse("ctrl+a")!!.toKey()
        assertNotNull(k)
        assertEquals("key_a", k!!.code)
        assertEquals(Mods.CTRL, k.mods)
        assertEquals("", k.text)
        assertEquals("ctrl", Mods.toWire(k.mods))
    }

    @Test
    fun typedCharsMapToUsKeys() {
        val pct = KeyCodes.keyForTypedChar('%'.code)
        assertEquals("digit_5", pct.code); assertEquals(Mods.SHIFT, pct.mods); assertEquals('5'.code, pct.unshifted); assertEquals("%", pct.text)
        assertTrue(KeySpec.parse("shift+5")!!.matches(pct))
        val a = KeyCodes.keyForTypedChar('A'.code)
        assertEquals("key_a", a.code); assertEquals(Mods.SHIFT, a.mods)
        val ctrlC = KeyCodes.keyForTypedChar('c'.code, Mods.CTRL)
        assertEquals("", ctrlC.text); assertTrue(KeySpec.parse("ctrl+c")!!.matches(ctrlC))
        val han = KeyCodes.keyForTypedChar('中'.code)
        assertEquals("unidentified", han.code); assertEquals("中", han.text)
    }
}
