package com.tinycraft.rexandroid.keys

import android.view.KeyEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

object Mods {
    const val SHIFT = 1
    const val CTRL = 2
    const val ALT = 4
    const val SUPER = 8
    const val CAPS = 16
    const val NUM = 32
    const val SHIFT_RIGHT = 64
    const val CTRL_RIGHT = 128
    const val ALT_RIGHT = 256
    const val SUPER_RIGHT = 512

    /** The four modifiers that bindings compare. */
    const val BINDING_MASK = SHIFT or CTRL or ALT or SUPER

    private val names = listOf(
        SHIFT to "shift", CTRL to "ctrl", ALT to "alt", SUPER to "super", CAPS to "caps_lock", NUM to "num_lock",
        SHIFT_RIGHT to "shift_side", CTRL_RIGHT to "ctrl_side", ALT_RIGHT to "alt_side", SUPER_RIGHT to "super_side",
    )

    fun toWire(m: Int): String = names.filter { (bit, _) -> m and bit != 0 }.joinToString("+") { it.second }

    fun fromMetaState(meta: Int): Int {
        var m = 0
        if (meta and KeyEvent.META_SHIFT_ON != 0) m = m or SHIFT
        if (meta and KeyEvent.META_CTRL_ON != 0) m = m or CTRL
        if (meta and KeyEvent.META_ALT_ON != 0) m = m or ALT
        if (meta and KeyEvent.META_META_ON != 0) m = m or SUPER
        if (meta and KeyEvent.META_CAPS_LOCK_ON != 0) m = m or CAPS
        if (meta and KeyEvent.META_NUM_LOCK_ON != 0) m = m or NUM
        if (meta and KeyEvent.META_SHIFT_RIGHT_ON != 0 && meta and KeyEvent.META_SHIFT_LEFT_ON == 0) m = m or SHIFT_RIGHT
        if (meta and KeyEvent.META_CTRL_RIGHT_ON != 0 && meta and KeyEvent.META_CTRL_LEFT_ON == 0) m = m or CTRL_RIGHT
        if (meta and KeyEvent.META_ALT_RIGHT_ON != 0 && meta and KeyEvent.META_ALT_LEFT_ON == 0) m = m or ALT_RIGHT
        if (meta and KeyEvent.META_META_RIGHT_ON != 0 && meta and KeyEvent.META_META_LEFT_ON == 0) m = m or SUPER_RIGHT
        return m
    }
}

/**
 * A key event in the shape `client.key` takes: the physical key by its W3C code
 * in snake_case, the modifiers, and the text the key typed.
 */
data class RexKey(
    val code: String,
    val mods: Int,
    val consumedMods: Int = 0,
    val text: String = "",
    val unshifted: Int = 0,
    val composing: Boolean = false,
    val action: String = "press",
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("key", code)
        put("mods", Mods.toWire(mods))
        put("consumed_mods", Mods.toWire(consumedMods))
        put("text", text)
        put("unshifted_codepoint", unshifted)
        put("composing", composing)
        put("action", action)
    }

    val bindingMods: Int get() = mods and Mods.BINDING_MASK

    /** Spelled the way bindings write keys, such as "ctrl+b", for a key sequence prefix. */
    fun toSpec(): String {
        val parts = ArrayList<String>()
        if (mods and Mods.SHIFT != 0) parts.add("shift")
        if (mods and Mods.CTRL != 0) parts.add("ctrl")
        if (mods and Mods.ALT != 0) parts.add("alt")
        if (mods and Mods.SUPER != 0) parts.add("cmd")
        val named = KeyCodes.nameForCode(code)
        parts.add(
            when {
                named != null -> named
                unshifted > 0x20 -> String(Character.toChars(unshifted))
                else -> "[" + KeyCodes.w3cName(code) + "]"
            },
        )
        return parts.joinToString("+")
    }

    val isModifierOnly: Boolean get() = code in KeyCodes.MODIFIER_CODES
}

object KeyCodes {
    val MODIFIER_CODES = setOf(
        "shift_left", "shift_right", "control_left", "control_right", "alt_left", "alt_right",
        "meta_left", "meta_right", "caps_lock", "num_lock", "fn", "fn_lock",
    )

    private val map: Map<Int, String> = HashMap<Int, String>().apply {
        for (i in 0..25) put(KeyEvent.KEYCODE_A + i, "key_" + ('a' + i))
        for (i in 0..9) put(KeyEvent.KEYCODE_0 + i, "digit_$i")
        for (i in 0..9) put(KeyEvent.KEYCODE_NUMPAD_0 + i, "numpad_$i")
        for (i in 1..12) put(KeyEvent.KEYCODE_F1 + i - 1, "f$i")
        put(KeyEvent.KEYCODE_GRAVE, "backquote")
        put(KeyEvent.KEYCODE_BACKSLASH, "backslash")
        put(KeyEvent.KEYCODE_LEFT_BRACKET, "bracket_left")
        put(KeyEvent.KEYCODE_RIGHT_BRACKET, "bracket_right")
        put(KeyEvent.KEYCODE_COMMA, "comma")
        put(KeyEvent.KEYCODE_EQUALS, "equal")
        put(KeyEvent.KEYCODE_MINUS, "minus")
        put(KeyEvent.KEYCODE_PERIOD, "period")
        put(KeyEvent.KEYCODE_APOSTROPHE, "quote")
        put(KeyEvent.KEYCODE_SEMICOLON, "semicolon")
        put(KeyEvent.KEYCODE_SLASH, "slash")
        put(KeyEvent.KEYCODE_RO, "intl_ro")
        put(KeyEvent.KEYCODE_YEN, "intl_yen")
        put(KeyEvent.KEYCODE_ALT_LEFT, "alt_left")
        put(KeyEvent.KEYCODE_ALT_RIGHT, "alt_right")
        put(KeyEvent.KEYCODE_DEL, "backspace")
        put(KeyEvent.KEYCODE_CAPS_LOCK, "caps_lock")
        put(KeyEvent.KEYCODE_MENU, "context_menu")
        put(KeyEvent.KEYCODE_CTRL_LEFT, "control_left")
        put(KeyEvent.KEYCODE_CTRL_RIGHT, "control_right")
        put(KeyEvent.KEYCODE_ENTER, "enter")
        put(KeyEvent.KEYCODE_META_LEFT, "meta_left")
        put(KeyEvent.KEYCODE_META_RIGHT, "meta_right")
        put(KeyEvent.KEYCODE_SHIFT_LEFT, "shift_left")
        put(KeyEvent.KEYCODE_SHIFT_RIGHT, "shift_right")
        put(KeyEvent.KEYCODE_SPACE, "space")
        put(KeyEvent.KEYCODE_TAB, "tab")
        put(KeyEvent.KEYCODE_HENKAN, "convert")
        put(KeyEvent.KEYCODE_KATAKANA_HIRAGANA, "kana_mode")
        put(KeyEvent.KEYCODE_MUHENKAN, "non_convert")
        put(KeyEvent.KEYCODE_FORWARD_DEL, "delete")
        put(KeyEvent.KEYCODE_MOVE_END, "end")
        put(KeyEvent.KEYCODE_HELP, "help")
        put(KeyEvent.KEYCODE_MOVE_HOME, "home")
        put(KeyEvent.KEYCODE_INSERT, "insert")
        put(KeyEvent.KEYCODE_PAGE_DOWN, "page_down")
        put(KeyEvent.KEYCODE_PAGE_UP, "page_up")
        put(KeyEvent.KEYCODE_DPAD_DOWN, "arrow_down")
        put(KeyEvent.KEYCODE_DPAD_LEFT, "arrow_left")
        put(KeyEvent.KEYCODE_DPAD_RIGHT, "arrow_right")
        put(KeyEvent.KEYCODE_DPAD_UP, "arrow_up")
        put(KeyEvent.KEYCODE_NUM_LOCK, "num_lock")
        put(KeyEvent.KEYCODE_NUMPAD_ADD, "numpad_add")
        put(KeyEvent.KEYCODE_NUMPAD_COMMA, "numpad_comma")
        put(KeyEvent.KEYCODE_NUMPAD_DOT, "numpad_decimal")
        put(KeyEvent.KEYCODE_NUMPAD_DIVIDE, "numpad_divide")
        put(KeyEvent.KEYCODE_NUMPAD_ENTER, "numpad_enter")
        put(KeyEvent.KEYCODE_NUMPAD_EQUALS, "numpad_equal")
        put(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, "numpad_multiply")
        put(KeyEvent.KEYCODE_NUMPAD_LEFT_PAREN, "numpad_paren_left")
        put(KeyEvent.KEYCODE_NUMPAD_RIGHT_PAREN, "numpad_paren_right")
        put(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, "numpad_subtract")
        put(KeyEvent.KEYCODE_ESCAPE, "escape")
        put(KeyEvent.KEYCODE_FUNCTION, "fn")
        put(KeyEvent.KEYCODE_SYSRQ, "print_screen")
        put(KeyEvent.KEYCODE_SCROLL_LOCK, "scroll_lock")
        put(KeyEvent.KEYCODE_BREAK, "pause")
        put(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, "media_play_pause")
        put(KeyEvent.KEYCODE_MEDIA_STOP, "media_stop")
        put(KeyEvent.KEYCODE_MEDIA_NEXT, "media_track_next")
        put(KeyEvent.KEYCODE_MEDIA_PREVIOUS, "media_track_previous")
        put(KeyEvent.KEYCODE_VOLUME_DOWN, "audio_volume_down")
        put(KeyEvent.KEYCODE_VOLUME_UP, "audio_volume_up")
        put(KeyEvent.KEYCODE_VOLUME_MUTE, "audio_volume_mute")
        put(KeyEvent.KEYCODE_COPY, "copy")
        put(KeyEvent.KEYCODE_CUT, "cut")
        put(KeyEvent.KEYCODE_PASTE, "paste")
    }

    fun code(keyCode: Int): String = map[keyCode] ?: "unidentified"

    /** Key names that bindings use for non-character keys, by wire code. */
    private val namedByCode = mapOf(
        "enter" to "enter", "numpad_enter" to "enter", "escape" to "escape", "tab" to "tab", "space" to "space",
        "backspace" to "backspace", "delete" to "delete", "arrow_left" to "left", "arrow_right" to "right",
        "arrow_up" to "up", "arrow_down" to "down", "home" to "home", "end" to "end", "page_up" to "pageup",
        "page_down" to "pagedown", "insert" to "insert",
    ) + (1..25).associate { "f$it" to "f$it" }

    fun nameForCode(code: String): String? = namedByCode[code]

    /** Codes that a named binding key matches. */
    fun codesForName(name: String): Set<String> = when (name) {
        "enter", "return" -> setOf("enter", "numpad_enter")
        "escape", "esc" -> setOf("escape")
        "left" -> setOf("arrow_left")
        "right" -> setOf("arrow_right")
        "up" -> setOf("arrow_up")
        "down" -> setOf("arrow_down")
        "pageup", "page_up" -> setOf("page_up")
        "pagedown", "page_down" -> setOf("page_down")
        "backspace" -> setOf("backspace")
        "delete", "del" -> setOf("delete")
        else -> setOf(name)
    }

    /** W3C KeyboardEvent.code names (such as KeyA, Digit1, Semicolon) to wire codes. */
    fun fromW3c(name: String): String? {
        val n = name.trim()
        if (n.length == 4 && n.startsWith("Key")) return "key_" + n[3].lowercaseChar()
        if (n.length == 6 && n.startsWith("Digit")) return "digit_" + n[5]
        val snake = StringBuilder()
        for ((i, ch) in n.withIndex()) {
            if (ch.isUpperCase() && i > 0) snake.append('_')
            snake.append(ch.lowercaseChar())
        }
        return snake.toString()
    }

    /** "key_a" -> "KeyA", "bracket_left" -> "BracketLeft". */
    fun w3cName(code: String): String = code.split('_').joinToString("") { p -> p.replaceFirstChar { it.uppercase() } }

    /** The character an unmodified US-layout key types, for keys sent by name (pane.send_key). */
    fun usChar(code: String): Int = when {
        code.startsWith("key_") && code.length == 5 -> code[4].code
        code.startsWith("digit_") -> code[6].code
        else -> when (code) {
            "backquote" -> '`'.code; "backslash" -> '\\'.code; "bracket_left" -> '['.code; "bracket_right" -> ']'.code
            "comma" -> ','.code; "equal" -> '='.code; "minus" -> '-'.code; "period" -> '.'.code; "quote" -> '\''.code
            "semicolon" -> ';'.code; "slash" -> '/'.code; "space" -> ' '.code
            else -> 0
        }
    }

    private const val SHIFTED_US = "~!@#$%^&*()_+{}|:\"<>?"
    private const val UNSHIFTED_US = "`1234567890-=[]\\;',./"

    /**
     * The US-layout key that types [cp], and whether it needs Shift, for text that
     * arrives without a key event (on-screen keyboards, input methods).
     */
    fun keyForTypedChar(cp: Int, extraMods: Int = 0): RexKey {
        val ch = if (cp < 0x10000) cp.toChar() else '\u0000'
        val text = String(Character.toChars(cp))
        val i = SHIFTED_US.indexOf(ch)
        val (base, shift) = when {
            i >= 0 -> UNSHIFTED_US[i] to true
            ch in 'A'..'Z' -> ch.lowercaseChar() to true
            else -> ch to false
        }
        val code = codeForUsChar(base) ?: "unidentified"
        val mods = extraMods or (if (shift) Mods.SHIFT else 0)
        val keepText = extraMods and (Mods.CTRL or Mods.ALT or Mods.SUPER) == 0
        return RexKey(
            code = code,
            mods = mods,
            consumedMods = if (shift && keepText) Mods.SHIFT else 0,
            text = if (keepText) text else "",
            unshifted = if (code == "unidentified") cp else base.code,
        )
    }

    /** Wire code of the US-layout key that types [c] without shift, if any. */
    fun codeForUsChar(c: Char): String? = when (c.lowercaseChar()) {
        in 'a'..'z' -> "key_" + c.lowercaseChar()
        in '0'..'9' -> "digit_$c"
        '`' -> "backquote"; '\\' -> "backslash"; '[' -> "bracket_left"; ']' -> "bracket_right"; ',' -> "comma"
        '=' -> "equal"; '-' -> "minus"; '.' -> "period"; '\'' -> "quote"; ';' -> "semicolon"; '/' -> "slash"; ' ' -> "space"
        else -> null
    }
}

object AndroidKeys {
    /** Converts an Android hardware key event. */
    fun convert(event: KeyEvent, action: String): RexKey {
        val meta = event.metaState
        val mods = Mods.fromMetaState(meta)
        val code = KeyCodes.code(event.keyCode)
        // The character without modifiers follows the keyboard layout.
        val unshifted = event.getUnicodeChar(0).let { if (it and KeyCharacterMap_COMBINING != 0) 0 else it }
        var text = ""
        var consumed = 0
        val ctrlOrSuper = mods and (Mods.CTRL or Mods.SUPER) != 0
        if (!ctrlOrSuper) {
            // Text as the layout produces it with shift/caps (and AltGr), but not Alt-as-Meta.
            val textMeta = meta and (KeyEvent.META_CTRL_MASK or KeyEvent.META_META_MASK).inv()
            var cp = event.getUnicodeChar(textMeta)
            if (cp == 0 && mods and Mods.ALT != 0) cp = event.getUnicodeChar(textMeta and KeyEvent.META_ALT_MASK.inv())
            else if (mods and Mods.ALT != 0 && cp != event.getUnicodeChar(textMeta and KeyEvent.META_ALT_MASK.inv())) {
                consumed = consumed or Mods.ALT
            }
            if (cp != 0 && cp and KeyCharacterMap_COMBINING == 0 && cp >= 0x20 && cp != 0x7F) {
                text = String(Character.toChars(cp))
                if (mods and Mods.SHIFT != 0 && cp != unshifted) consumed = consumed or Mods.SHIFT
            }
        }
        if (code == "enter" || code == "numpad_enter" || code == "tab" || code == "backspace" || code == "escape") text = ""
        if (code == "space" && text.isEmpty() && !ctrlOrSuper) text = " "
        return RexKey(
            code = code,
            mods = mods,
            consumedMods = consumed,
            text = text,
            unshifted = if (unshifted in 0x20..0x10FFFF) unshifted else 0,
            action = action,
        )
    }

    private const val KeyCharacterMap_COMBINING = 0x80000000.toInt()
}
