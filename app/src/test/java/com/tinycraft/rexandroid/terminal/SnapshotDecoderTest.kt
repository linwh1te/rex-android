package com.tinycraft.rexandroid.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SnapshotDecoderTest {
    /** Parses Ghostty's annotated hex fixture format (comments start with '#'). */
    private fun fixture(name: String): ByteArray {
        val text = javaClass.getResource("/snapshot/$name")!!.readText()
        val out = java.io.ByteArrayOutputStream()
        for (line in text.lines()) {
            val data = line.substringBefore('#').trim()
            if (data.isEmpty()) continue
            for (tok in data.split(Regex("\\s+"))) out.write(tok.toInt(16))
        }
        return out.toByteArray()
    }

    private fun screenText(t: Terminal, s: Screen): List<String> =
        (0 until s.size).map { i ->
            val r = s.line(i)
            val sb = StringBuilder()
            for (x in 0 until r.cols) if (r.cp[x] == 0) sb.append(' ') else r.cellText(x, sb)
            sb.toString().trimEnd()
        }

    @Test
    fun decodesGhosttyCompleteFixture() {
        val bytes = fixture("complete-v1.hex")
        val t = Terminal(80, 24)
        val d = SnapshotDecoder(t)
        // Feed in small pieces to exercise incremental parsing.
        var rest: ByteArray? = null
        var i = 0
        while (i < bytes.size) {
            val n = minOf(7, bytes.size - i)
            rest = d.feed(bytes, i, n)
            i += n
            if (rest != null) break
        }
        assertNotNull(rest)
        assertEquals(0, rest!!.size)
        assertEquals(2, t.cols)
        assertEquals(3, t.rows)
        assertTrue("alternate screen should be active", t.isAlternate)

        val primary = screenText(t, t.primary)
        // History A, B (two rows each) then the active page C, D, E.
        assertEquals(listOf("A", "", "B", "", "C", "D", "E"), primary)

        // The alternate screen should match printing "alternate" on a fresh 2x3 screen.
        val expect = Terminal(2, 3)
        expect.feed("\u001b[?1049h".toByteArray())
        expect.feed("alternate".toByteArray())
        assertEquals(screenText(expect, expect.screen), screenText(t, t.screen))
        assertEquals(expect.cursor.x, t.cursor.x)
        assertEquals(expect.cursor.y, t.cursor.y)
    }

    /**
     * Optional: decodes a real stream captured from a Rex server. Set REX_STREAM_FILE
     * to a file holding the bytes of a terminal data stream (after the WELCOME).
     */
    @Test
    fun decodesCapturedStream() {
        val path = System.getenv("REX_STREAM_FILE") ?: return
        val bytes = File(path).readBytes()
        val t = Terminal(80, 24)
        val apcs = ArrayList<String>()
        t.listener = object : TerminalListener {
            override fun onApc(data: String) { apcs.add(data) }
        }
        val d = SnapshotDecoder(t)
        val rest = d.feed(bytes)
        assertNotNull("snapshot did not finish", rest)
        t.feed(rest!!)
        println("size ${t.cols}x${t.rows}, history ${t.primary.historySize}, alt=${t.isAlternate}, cursor=${t.cursor.x},${t.cursor.y}")
        println("title='${t.title}' pwd='${t.pwd}' styles=${t.styles.size}")
        val lines = screenText(t, t.screen)
        lines.takeLast(t.rows).forEachIndexed { y, l -> println("%3d|%s".format(y, l)) }
        apcs.forEach { println("APC: ${it.take(200)}") }
    }
}
