package com.tinycraft.rexandroid.terminal

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/**
 * Compares this emulator with the server's own terminal. Set REX_ACC_DIR to a directory
 * holding stream.bin (a recorded data stream) and expected.txt (the server's
 * com.superlogical.terminal.format text output, trimmed, taken right after recording).
 */
class AccuracyTest {
    @Test
    fun matchesServerRendering() {
        val dir = System.getenv("REX_ACC_DIR") ?: return
        val bytes = File(dir, "stream.bin").readBytes()
        val expected = File(dir, "expected.txt").readText().lines().map { it.trimEnd() }.dropLastWhile { it.isEmpty() }

        val t = Terminal(80, 24, 100_000)
        var nonce = ""
        t.listener = object : TerminalListener {
            override fun onApc(data: String) {
                val parts = data.split(';', limit = 3)
                if (parts.size == 3 && parts[2].contains("\"resize\"")) {
                    val cols = Regex("\"cols\":(\\d+)").find(parts[2])!!.groupValues[1].toInt()
                    val rows = Regex("\"rows\":(\\d+)").find(parts[2])!!.groupValues[1].toInt()
                    t.resize(cols, rows)
                }
                nonce = parts.getOrElse(1) { "" }
            }
        }
        val rest = SnapshotDecoder(t).feed(bytes)!!
        t.feed(rest)

        val actual = ArrayList<String>()
        val s = t.screen
        for (i in 0 until s.size) {
            val r = s.line(i)
            val sb = StringBuilder()
            for (x in 0 until r.cols) {
                val a = r.attr[x]
                if (a == CellAttr.SPACER_TAIL || a == CellAttr.SPACER_HEAD) continue
                if (r.cp[x] == 0) sb.append(' ') else r.cellText(x, sb)
            }
            actual.add(sb.toString().trimEnd())
        }
        while (actual.isNotEmpty() && actual.last().isEmpty()) actual.removeAt(actual.size - 1)
        while (actual.isNotEmpty() && actual.first().isEmpty() && expected.firstOrNull()?.isEmpty() != true) actual.removeAt(0)

        var diffs = 0
        val n = maxOf(actual.size, expected.size)
        for (i in 0 until n) {
            val a = actual.getOrNull(i)
            val e = expected.getOrNull(i)
            if (a != e) {
                if (diffs < 40) println("line $i\n  expected: ${e?.let { "\"$it\"" }}\n  actual:   ${a?.let { "\"$it\"" }}")
                diffs++
            }
        }
        println("compared $n lines, $diffs differ; cursor ${t.cursor.x},${t.cursor.y} size ${t.cols}x${t.rows} nonce=$nonce")
        assertEquals("lines that differ", 0, diffs)
    }
}
