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

    /** Re-encode the golden snapshot with the chosen current/saved charset bits. */
    private fun withCharset(raw: Int, savedRaw: Int? = null): ByteArray {
        val original = fixture("complete-v1.hex")
        val out = java.io.ByteArrayOutputStream()
        out.write(original, 0, 10)
        val input = java.nio.ByteBuffer.wrap(original).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var pos = 10
        while (pos < original.size) {
            val tag = input.getShort(pos).toInt() and 0xFFFF
            val len = input.getInt(pos + 2)
            var payload = original.copyOfRange(pos + 10, pos + 10 + len)
            if (tag == SnapshotDecoder.TAG_SCREEN) {
                payload[38] = raw.toByte()
                payload[39] = (raw ushr 8).toByte()
                if (savedRaw != null) {
                    // Fixed SCREEN header ends at 53; the optional saved cursor
                    // precedes the hyperlink. Saved charset is at offset 21.
                    val saved = ByteArray(23)
                    saved[21] = savedRaw.toByte()
                    saved[22] = (savedRaw ushr 8).toByte()
                    payload[52] = 1
                    payload = payload.copyOfRange(0, 53) + saved + payload.copyOfRange(53, payload.size)
                }
            }
            val header = java.nio.ByteBuffer.allocate(6).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .putShort(tag.toShort()).putInt(payload.size).array()
            val crc = Crc32c.update(Crc32c.update(0, header, 0, header.size), payload, 0, payload.size)
            out.write(header)
            out.write(java.nio.ByteBuffer.allocate(4).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(crc).array())
            out.write(payload)
            pos += 10 + len
        }
        return out.toByteArray()
    }

    private fun restoredWithCharset(raw: Int, savedRaw: Int? = null): Terminal {
        val t = Terminal(80, 24)
        assertNotNull(SnapshotDecoder(t).feed(withCharset(raw, savedRaw)))
        t.resize(120, 4)
        t.feed("\u001b[H\u001b[2J".toByteArray())
        return t
    }

    @Test
    fun asciiAfterReconnectIsNotDecLineDrawing() {
        // Real pi / Claude snapshot: G0=ASCII (wire value 1), GL=G0,
        // GR=G2. The old decoder interpreted value 1 as DEC special.
        val t = restoredWithCharset(0x0801)
        val text = "retry /home/linwhite pi claude code qrstuvwxyz {} ~ 中文"
        // Split UTF-8 across feeds, just as a resumed stream can do.
        for (b in text.toByteArray()) t.feed(byteArrayOf(b))
        assertEquals(text, t.textOfRange(0, 0, 0, t.cols - 1))
    }

    @Test
    fun snapshotCharsetWireEnumsAndSlots() {
        val cases = listOf(
            Triple(0x0800, "qx#", "qx#"), // UTF-8 = 0
            Triple(0x0801, "qx#", "qx#"), // ASCII = 1
            Triple(0x0802, "qx#", "qx£"), // British = 2
            Triple(0x0803, "qx#", "─│#"), // DEC special = 3
            Triple(0x090C, "qx#", "─│#"), // GL=G1, G1=DEC special
            Triple(0x3800 or (3 shl 4), "qq", "─q"), // single shift G2, only once
            Triple(0x7801, "qq", "qq"), // invalid single shift is ignored
        )
        for ((raw, input, expected) in cases) {
            val t = restoredWithCharset(raw)
            t.feed(input.toByteArray())
            assertEquals("charset wire bits 0x${raw.toString(16)}", expected, t.textOfRange(0, 0, 0, t.cols - 1))
        }
    }

    @Test
    fun savedAsciiCharsetSurvivesSnapshotAndCursorRestore() {
        val t = restoredWithCharset(0x0803, savedRaw = 0x0801)
        t.feed("\u001b8retry qwerty /tmp {text}".toByteArray())
        assertEquals("retry qwerty /tmp {text}", t.textOfRange(0, 0, 0, t.cols - 1))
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

    @Test
    fun decodesKittyPlaceholderMetadataAndSnapshot() {
        // Test Kitty diacritic index and imageId decoding
        assertEquals(0, KittyGraphics.diacriticIndex(0x0305))
        assertEquals(1, KittyGraphics.diacriticIndex(0x030D))
        assertEquals(-1, KittyGraphics.diacriticIndex('a'.code))

        assertEquals(42, KittyGraphics.imageId(Colors.palette(42), intArrayOf(0x0305, 0x0305)))
        assertEquals(0x010203, KittyGraphics.imageId(Colors.rgb(1, 2, 3), intArrayOf(0x0305, 0x030D)))
        assertEquals((1 shl 24) or 42, KittyGraphics.imageId(Colors.palette(42), intArrayOf(0x0305, 0x0305, 0x030D)))

        // Test APC chunked handling does not throw even under unit-test Android stubs
        val t = Terminal(80, 24)
        val placeholder = String(Character.toChars(KittyGraphics.PLACEHOLDER))
        t.feed("\u001b_Ga=T,f=100,U=1,i=42,c=3,r=2,m=1;AAAA\u001b\\".toByteArray())
        t.feed(("\u001b_Gm=0;BBBB\u001b\\\u001b[38;5;42m" + placeholder + "\u0305\u0305\u001b[0m").toByteArray())
        assertEquals(KittyGraphics.PLACEHOLDER, t.screen.active(0).cp[0])
        assertEquals(listOf(0x0305, 0x0305), t.screen.active(0).grapheme(0)?.toList())
    }
}
