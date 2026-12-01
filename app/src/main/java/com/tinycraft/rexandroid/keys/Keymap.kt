package com.tinycraft.rexandroid.keys

import com.tinycraft.rexandroid.protocol.RexJson
import com.tinycraft.rexandroid.protocol.arr
import com.tinycraft.rexandroid.protocol.arrAt
import com.tinycraft.rexandroid.protocol.obj
import com.tinycraft.rexandroid.protocol.objAt
import com.tinycraft.rexandroid.protocol.putIf
import com.tinycraft.rexandroid.protocol.str
import com.tinycraft.rexandroid.protocol.strings
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One key of a binding, as Rex writes it: modifiers plus a character, a key name, or a [PhysicalKey]. */
data class KeySpec(val mods: Int, val char: Int = 0, val name: String? = null, val physical: String? = null) {
    fun matches(k: RexKey): Boolean {
        if (k.bindingMods != mods) return false
        if (physical != null) return k.code == physical
        if (name != null) return k.code in KeyCodes.codesForName(name)
        if (char != 0) {
            val u = if (k.unshifted != 0) Character.toLowerCase(k.unshifted) else KeyCodes.usChar(k.code)
            return u == char
        }
        return false
    }

    /** Builds the key this spec describes, for actions that send a key (pane.send_key). */
    fun toKey(): RexKey? {
        val code: String
        var unshifted = 0
        var text = ""
        when {
            physical != null -> { code = physical; unshifted = KeyCodes.usChar(code) }
            name != null -> code = KeyCodes.codesForName(name).first()
            char != 0 -> {
                code = KeyCodes.codeForUsChar(char.toChar()) ?: "unidentified"
                unshifted = char
            }
            else -> return null
        }
        if (mods and (Mods.CTRL or Mods.SUPER or Mods.ALT) == 0 && unshifted != 0) {
            text = if (mods and Mods.SHIFT != 0) String(Character.toChars(unshifted)).uppercase() else String(Character.toChars(unshifted))
        }
        if (code == "space" && mods and (Mods.CTRL or Mods.SUPER) == 0) text = " "
        return RexKey(code, mods, if (text.isNotEmpty() && mods and Mods.SHIFT != 0) Mods.SHIFT else 0, text, unshifted)
    }

    companion object {
        fun parse(spec: String): KeySpec? {
            var s = spec.trim()
            if (s.isEmpty()) return null
            var mods = 0
            // The key is whatever follows the last '+' (a trailing "++" means the plus key).
            val key: String
            if (s.endsWith("++")) { key = "+"; s = s.dropLast(2) } else {
                val i = s.lastIndexOf('+')
                key = if (i < 0) s else s.substring(i + 1)
                s = if (i < 0) "" else s.substring(0, i)
            }
            if (s.isNotEmpty()) for (m in s.split('+')) {
                mods = mods or when (m.trim().lowercase()) {
                    "cmd", "command", "super", "meta", "win" -> Mods.SUPER
                    "ctrl", "control" -> Mods.CTRL
                    "alt", "opt", "option" -> Mods.ALT
                    "shift" -> Mods.SHIFT
                    else -> return null
                }
            }
            if (key.isEmpty()) return null
            if (key.startsWith("[") && key.endsWith("]") && key.length > 2) {
                return KeySpec(mods, physical = KeyCodes.fromW3c(key.substring(1, key.length - 1)))
            }
            val cpCount = key.codePointCount(0, key.length)
            if (cpCount == 1) return KeySpec(mods, char = Character.toLowerCase(key.codePointAt(0)))
            return KeySpec(mods, name = key.lowercase())
        }
    }
}

data class Binding(
    val keys: List<KeySpec>,
    val rawKeys: List<String>,
    val action: String,
    val args: JsonObject?,
    val mode: String?,
    val source: String?,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("keys", strings(rawKeys))
        put("action", action)
        if (args != null) put("args", args)
        putIf("mode", mode)
        putIf("source", source)
    }

    companion object {
        fun parse(o: JsonObject): Binding? {
            val raw = o.arrAt("keys").mapNotNull { (it as? JsonPrimitive)?.content }
            if (raw.isEmpty()) return null
            val specs = raw.map { KeySpec.parse(it) ?: return null }
            return Binding(specs, raw, o.str("action") ?: return null, o["args"].obj(), o.str("mode"), o.str("source"))
        }
    }
}

/** The outcome of offering one key to the keymap. */
sealed class KeyMatch {
    /** No binding: send the key to the terminal. */
    data object None : KeyMatch()
    /** A binding starts here; wait for the next key. */
    data object Pending : KeyMatch()
    /** A sequence was started but this key doesn't continue it: send only this key. */
    data object Abandoned : KeyMatch()
    data class Run(val binding: Binding, val prefix: List<RexKey>) : KeyMatch()
}

class KeyMatcher(private val bindings: List<Binding>, private val canPerform: (String) -> Boolean) {
    private val prefix = ArrayList<RexKey>()

    val pendingKeys: List<RexKey> get() = prefix

    fun reset() = prefix.clear()

    fun offer(key: RexKey): KeyMatch {
        if (key.isModifierOnly) return if (prefix.isEmpty()) KeyMatch.None else KeyMatch.Pending
        val depth = prefix.size
        for (b in bindings) {
            if (b.mode != null) continue
            if (b.keys.size <= depth) continue
            var ok = true
            for (i in 0 until depth) if (!b.keys[i].matches(prefix[i])) { ok = false; break }
            if (!ok || !b.keys[depth].matches(key)) continue
            if (!canPerform(b.action)) continue
            return if (b.keys.size == depth + 1) {
                val p = ArrayList(prefix)
                prefix.clear()
                KeyMatch.Run(b, p)
            } else {
                prefix.add(key)
                KeyMatch.Pending
            }
        }
        return if (depth > 0) { prefix.clear(); KeyMatch.Abandoned } else KeyMatch.None
    }
}

object DefaultBindings {
    /** The Mac app's defaults, with Cmd as Android's Meta key, plus Ctrl+Shift alternatives. */
    private val mac = listOf(
        "shift+cmd+p" to "client.palette.toggle",
        "cmd+," to "client.settings",
        "cmd+n" to "session.new",
        "cmd+k" to "session.switch",
        "shift+cmd+t" to "session.undo_close",
        "cmd+r" to "session.refresh",
        "cmd+t" to "client.tab.new",
        "alt+cmd+w" to "client.tab.close",
        "ctrl+tab" to "client.tab.next",
        "shift+cmd+]" to "client.tab.next",
        "ctrl+shift+tab" to "client.tab.previous",
        "shift+cmd+[" to "client.tab.previous",
        "shift+cmd+left" to "pane.split.left",
        "cmd+d" to "pane.split.right",
        "shift+cmd+right" to "pane.split.right",
        "shift+cmd+up" to "pane.split.up",
        "shift+cmd+d" to "pane.split.down",
        "shift+cmd+down" to "pane.split.down",
        "cmd+enter" to "pane.split.auto",
        "alt+cmd+left" to "pane.focus.left",
        "alt+cmd+right" to "pane.focus.right",
        "alt+cmd+up" to "pane.focus.up",
        "alt+cmd+down" to "pane.focus.down",
        "cmd+]" to "pane.focus_next",
        "cmd+[" to "pane.focus_previous",
        "alt+shift+cmd+left" to "pane.move.left",
        "alt+shift+cmd+right" to "pane.move.right",
        "alt+shift+cmd+up" to "pane.move.up",
        "alt+shift+cmd+down" to "pane.move.down",
        "alt+cmd+enter" to "pane.float",
        "shift+cmd+enter" to "pane.zoom",
        "cmd+w" to "client.close",
        "cmd+c" to "pane.copy",
        "cmd+v" to "pane.paste",
        "cmd+a" to "pane.select_all",
        "cmd+up" to "client.prompt.previous",
        "cmd+down" to "client.prompt.next",
        "cmd+pageup" to "client.scroll.page_up",
        "cmd+pagedown" to "client.scroll.page_down",
        "cmd+home" to "client.scroll.top",
        "cmd+end" to "client.scroll.bottom",
        "cmd+=" to "client.font.increase",
        "shift+cmd+=" to "client.font.increase",
        "cmd+-" to "client.font.decrease",
        "cmd+[Digit0]" to "client.font.reset",
        "cmd+/" to "client.sidebar.toggle",
        "cmd+." to "client.sidebar.activity.toggle",
    ) + (1..9).map { "cmd+[Digit$it]" to "client.tab.goto" }

    /** Common Linux-terminal style shortcuts, for keyboards whose Meta key the system keeps. */
    private val ctrlShift = listOf(
        "ctrl+shift+p" to "client.palette.toggle",
        "ctrl+shift+t" to "client.tab.new",
        "ctrl+shift+w" to "client.close",
        "ctrl+shift+n" to "session.new",
        "ctrl+shift+s" to "session.switch",
        "ctrl+shift+c" to "pane.copy",
        "ctrl+shift+v" to "pane.paste",
        "ctrl+shift+e" to "pane.split.right",
        "ctrl+shift+o" to "pane.split.down",
        "ctrl+shift+z" to "pane.zoom",
        "ctrl+shift+]" to "pane.focus_next",
        "ctrl+shift+[" to "pane.focus_previous",
        "ctrl+shift+b" to "client.sidebar.toggle",
        "ctrl+shift+=" to "client.font.increase",
        "ctrl+shift+-" to "client.font.decrease",
        "ctrl+shift+[Digit0]" to "client.font.reset",
        "ctrl+shift+pageup" to "client.scroll.page_up",
        "ctrl+shift+pagedown" to "client.scroll.page_down",
        "ctrl+shift+home" to "client.scroll.top",
        "ctrl+shift+end" to "client.scroll.bottom",
    )

    fun layer(includeCtrlShift: Boolean): JsonObject {
        val list = if (includeCtrlShift) mac + ctrlShift else mac
        return buildJsonObject {
            put("name", "default")
            put("bindings", JsonArray(list.map { (k, a) ->
                buildJsonObject {
                    put("keys", JsonArray(listOf(JsonPrimitive(k))))
                    put("action", a)
                    if (a == "client.tab.goto") {
                        val digit = Regex("Digit(\\d)").find(k)?.groupValues?.get(1)?.toInt() ?: 1
                        put("args", buildJsonObject { put("index", digit) })
                    }
                }
            }))
        }
    }

    fun local(includeCtrlShift: Boolean): List<Binding> =
        (layer(includeCtrlShift)["bindings"] as JsonArray).mapNotNull { (it as? JsonObject)?.let(Binding::parse) }
}

/**
 * User keybindings synced from a configured Rex server or bundled locally in `assets/keymap.json`.
 * Applied above `default` bindings on hosts that don't have their own `init.lua`.
 */
object UserKeymap {
    data class Layer(val hash: String, val bindings: List<Binding>)

    fun parseLayer(json: String): Layer? {
        val el = runCatching { RexJson.parseToJsonElement(json) }.getOrNull() ?: return null
        val obj = el.obj()
        val arr = obj?.arrAt("bindings") ?: el.arr() ?: return null
        val bindings = arr.mapNotNull { it.obj()?.let(Binding::parse) }
        return Layer(obj?.str("hash") ?: "", bindings)
    }

    fun encodeLayer(hash: String, bindings: List<Binding>): String = buildJsonObject {
        put("hash", hash)
        put("bindings", JsonArray(bindings.map { it.toJson() }))
    }.toString()

    fun merge(user: List<Binding>, base: List<Binding>): List<Binding> {
        if (user.isEmpty()) return base
        val filtered = user.filter { it.action != "client.key.forward" }
        if (filtered.isEmpty()) return base
        val seen = HashSet<List<Any?>>(filtered.size + base.size)
        val out = ArrayList<Binding>(filtered.size + base.size)
        for (b in filtered + base) {
            val key = listOf(b.rawKeys, b.action, b.args, b.mode)
            if (seen.add(key)) out.add(b)
        }
        return out
    }
}
