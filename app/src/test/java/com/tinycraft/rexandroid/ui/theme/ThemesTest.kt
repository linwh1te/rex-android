package com.tinycraft.rexandroid.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ThemesTest {
    @Test
    fun builtInThemesParse() {
        val themes = ThemeRepository.parseAll(File("src/main/assets/themes-builtin.json").readText())
        assertEquals(listOf("plain-dark", "plain-light"), themes.map { it.id })
        assertTrue(themes[0].dark)
        assertTrue(!themes[1].dark)
        // ANSI colors override the start of the xterm palette; the rest stays standard.
        assertEquals(0xFFE5636B.toInt(), themes[0].palette[1])
        assertEquals(ThemeRepository.xtermColor(196), themes[0].palette[196])
        assertEquals(0xFFF2C35B.toInt(), themes[0].ui.accent)
    }
}
