package com.tinycraft.rexandroid.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class SgrTest {
    private fun styleAfter(seq: String): Style {
        val t = Terminal(20, 2)
        t.feed("${seq}X".toByteArray())
        return t.styles[t.line(t.totalLines - t.rows).style[0]]
    }

    @Test
    fun colonTruecolorDoesNotLeakSubParameters() {
        // Neovim sends this form when the terminfo's setrgbf uses colons. Its "2" must not become SGR 2 (faint).
        val st = styleAfter("\u001b[38:2:255:198:109m")
        assertEquals(Colors.rgb(255, 198, 109), st.fg)
        assertEquals(0, st.flags)
    }

    @Test
    fun colonTruecolorWithColorSpace() {
        val st = styleAfter("\u001b[48:2::50:50:50;1m")
        assertEquals(Colors.rgb(50, 50, 50), st.bg)
        assertEquals(StyleFlags.BOLD, st.flags)
    }

    @Test
    fun colonIndexedColor() {
        val st = styleAfter("\u001b[38:5:3;4m")
        assertEquals(Colors.palette(3), st.fg)
        assertEquals(StyleFlags.UL_SINGLE shl StyleFlags.UNDERLINE_SHIFT, st.flags)
    }

    @Test
    fun semicolonTruecolorThenMoreAttributes() {
        val st = styleAfter("\u001b[38;2;1;2;3;48;5;4;3m")
        assertEquals(Colors.rgb(1, 2, 3), st.fg)
        assertEquals(Colors.palette(4), st.bg)
        assertEquals(StyleFlags.ITALIC, st.flags)
    }
}
