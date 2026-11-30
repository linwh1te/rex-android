package com.tinycraft.rexandroid.ui.theme

import android.content.Context
import com.tinycraft.rexandroid.protocol.RexJson
import com.tinycraft.rexandroid.protocol.arr
import com.tinycraft.rexandroid.protocol.obj
import com.tinycraft.rexandroid.protocol.objAt
import com.tinycraft.rexandroid.protocol.str
import kotlinx.serialization.json.JsonPrimitive

/** Interface colors, after Rex's semantic design tokens. ARGB ints. */
data class UiColors(
    val canvas: Int,
    val sidebar: Int,
    val raised: Int,
    val pane: Int,
    val border: Int,
    val borderStrong: Int,
    val hover: Int,
    val control: Int,
    val controlOnOverlay: Int,
    val selected: Int,
    val text: Int,
    val textSecondary: Int,
    val textTertiary: Int,
    val accent: Int,
    val accentOnSolid: Int,
    val accentDim: Int,
    val accentDimSubtle: Int,
    val danger: Int,
    val success: Int,
    val warning: Int,
    val info: Int,
)

class TerminalTheme(
    val id: String,
    val name: String,
    val dark: Boolean,
    val background: Int,
    val foreground: Int,
    val cursor: Int,
    val cursorText: Int,
    val selectionBackground: Int,
    val selectionForeground: Int,
    /** 256 colors, 0xFFRRGGBB. */
    val palette: IntArray,
    val ui: UiColors,
) {
    /** "#rrggbb" for set_theme. */
    fun hex(c: Int) = "#%06x".format(c and 0xFFFFFF)
}

object ThemeRepository {
    @Volatile private var cache: List<TerminalTheme>? = null

    /**
     * The themes converted from the Rex app (assets/themes.json) are not part of the repository; a
     * local build includes them when the file is present. The two built-in themes always exist.
     */
    fun all(context: Context): List<TerminalTheme> {
        cache?.let { return it }
        fun asset(name: String) = runCatching { context.assets.open(name).bufferedReader().use { it.readText() } }.getOrNull()
        val list = asset("themes.json")?.let(::parseAll).orEmpty() + parseAll(asset("themes-builtin.json")!!)
        cache = list
        return list
    }

    fun parseAll(json: String): List<TerminalTheme> =
        RexJson.parseToJsonElement(json).arr()!!.mapNotNull { e -> parse(e.obj() ?: return@mapNotNull null) }

    fun find(context: Context, id: String, dark: Boolean): TerminalTheme {
        val all = all(context)
        return all.firstOrNull { it.id == id } ?: all.firstOrNull { it.dark == dark } ?: all.first()
    }

    fun parseColor(s: String?): Int? {
        if (s == null || !s.startsWith("#")) return null
        val h = s.substring(1)
        return when (h.length) {
            6 -> (0xFF000000.toInt() or h.toLong(16).toInt())
            8 -> h.toLong(16).toInt()
            3 -> {
                val r = h[0].digitToInt(16) * 17; val g = h[1].digitToInt(16) * 17; val b = h[2].digitToInt(16) * 17
                0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
            }
            else -> null
        }
    }

    private fun parse(o: kotlinx.serialization.json.JsonObject): TerminalTheme? {
        fun c(key: String, def: Int = 0xFF000000.toInt()): Int = parseColor(o.str(key)) ?: def
        val ui = o.objAt("ui")
        fun u(key: String, def: Int): Int = parseColor(ui.str(key)) ?: def
        val bg = c("background")
        val fg = c("foreground", 0xFFFFFFFF.toInt())
        val palette = IntArray(256) { i -> xtermColor(i) }
        (o["palette"].arr())?.forEachIndexed { i, e -> if (i < 256) parseColor((e as? JsonPrimitive)?.content)?.let { palette[i] = it } }
        (o["ansi"].arr())?.forEachIndexed { i, e -> if (i < 16) parseColor((e as? JsonPrimitive)?.content)?.let { palette[i] = it } }
        val dark = o.str("appearance") != "light"
        val accent = u("accent-solid", c("cursor"))
        return TerminalTheme(
            id = o.str("id") ?: return null,
            name = o.str("name") ?: "",
            dark = dark,
            background = bg,
            foreground = fg,
            cursor = c("cursor", fg),
            cursorText = c("cursorText", bg),
            selectionBackground = c("selectionBackground", 0xFF444444.toInt()),
            selectionForeground = c("selectionForeground", fg),
            palette = palette,
            ui = UiColors(
                canvas = u("bg", bg),
                sidebar = u("sidebar", bg),
                raised = u("raised", bg),
                pane = u("pane", bg),
                border = u("border", 0x33808080),
                borderStrong = u("border-strong", 0x66808080),
                hover = u("hover", 0x14808080),
                control = u("control", 0x0A808080),
                controlOnOverlay = u("control-on-overlay", bg),
                selected = u("selected", 0x22808080),
                text = u("text", fg),
                textSecondary = u("text-secondary", fg),
                textTertiary = u("text-tertiary", fg),
                accent = accent,
                accentOnSolid = u("accent-on-solid", bg),
                accentDim = u("accent-dim", accent and 0x30FFFFFF),
                accentDimSubtle = u("accent-dim-subtle", accent and 0x18FFFFFF),
                danger = u("danger", 0xFFE5484D.toInt()),
                success = u("success", 0xFF30A46C.toInt()),
                warning = u("warning", 0xFFFFB224.toInt()),
                info = u("info", 0xFF3E63DD.toInt()),
            ),
        )
    }

    /** The standard xterm 256-color palette. */
    fun xtermColor(i: Int): Int {
        val base = intArrayOf(
            0x000000, 0xcd0000, 0x00cd00, 0xcdcd00, 0x0000ee, 0xcd00cd, 0x00cdcd, 0xe5e5e5,
            0x7f7f7f, 0xff0000, 0x00ff00, 0xffff00, 0x5c5cff, 0xff00ff, 0x00ffff, 0xffffff,
        )
        val rgb = when {
            i < 16 -> base[i]
            i < 232 -> {
                val n = i - 16
                val steps = intArrayOf(0, 95, 135, 175, 215, 255)
                (steps[n / 36] shl 16) or (steps[(n / 6) % 6] shl 8) or steps[n % 6]
            }
            else -> { val v = 8 + (i - 232) * 10; (v shl 16) or (v shl 8) or v }
        }
        return 0xFF000000.toInt() or rgb
    }
}
