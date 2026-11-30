package com.tinycraft.rexandroid.terminal

/**
 * Packed colors. 0 is "default"; palette colors keep their index so the
 * renderer can apply the current theme; RGB colors are absolute.
 */
object Colors {
    const val DEFAULT = 0
    private const val KIND_PALETTE = 0x1000000
    private const val KIND_RGB = 0x2000000

    fun palette(index: Int): Int = KIND_PALETTE or (index and 0xFF)
    fun rgb(r: Int, g: Int, b: Int): Int = KIND_RGB or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)
    fun rgb24(v: Int): Int = KIND_RGB or (v and 0xFFFFFF)
    fun isPalette(c: Int): Boolean = (c and 0x3000000) == KIND_PALETTE
    fun isRgb(c: Int): Boolean = (c and 0x3000000) == KIND_RGB
    fun index(c: Int): Int = c and 0xFF
    fun value(c: Int): Int = c and 0xFFFFFF
}

/** Style flag bits. Bits 0-7 and the underline field match Ghostty's style flags. */
object StyleFlags {
    const val BOLD = 1
    const val ITALIC = 2
    const val FAINT = 4
    const val BLINK = 8
    const val INVERSE = 16
    const val INVISIBLE = 32
    const val STRIKE = 64
    const val OVERLINE = 128
    const val UNDERLINE_SHIFT = 8
    const val UNDERLINE_MASK = 0x7 shl UNDERLINE_SHIFT

    const val UL_NONE = 0
    const val UL_SINGLE = 1
    const val UL_DOUBLE = 2
    const val UL_CURLY = 3
    const val UL_DOTTED = 4
    const val UL_DASHED = 5
}

data class Style(
    val fg: Int = Colors.DEFAULT,
    val bg: Int = Colors.DEFAULT,
    val underlineColor: Int = Colors.DEFAULT,
    val flags: Int = 0,
) {
    val underline: Int get() = (flags and StyleFlags.UNDERLINE_MASK) shr StyleFlags.UNDERLINE_SHIFT
    fun has(flag: Int) = (flags and flag) != 0
    fun withUnderline(kind: Int) = copy(flags = (flags and StyleFlags.UNDERLINE_MASK.inv()) or ((kind and 7) shl StyleFlags.UNDERLINE_SHIFT))

    companion object {
        val DEFAULT = Style()
    }
}

/** Interns styles so cells store a small integer. ID 0 is always the default style. */
class StyleTable {
    private val list = ArrayList<Style>().apply { add(Style.DEFAULT) }
    private val map = HashMap<Style, Int>().apply { put(Style.DEFAULT, 0) }

    operator fun get(id: Int): Style = if (id in 0 until list.size) list[id] else Style.DEFAULT

    fun intern(s: Style): Int {
        map[s]?.let { return it }
        val id = list.size
        list.add(s)
        map[s] = id
        return id
    }

    val size: Int get() = list.size

    /** Style used for erased cells: only the pen's background survives (BCE). */
    fun eraseStyle(penId: Int): Int {
        if (penId == 0) return 0
        val bg = get(penId).bg
        return if (bg == Colors.DEFAULT) 0 else intern(Style(bg = bg))
    }
}

class Hyperlink(val id: String?, val uri: String)

class HyperlinkTable {
    private val list = ArrayList<Hyperlink?>().apply { add(null) }
    private val explicit = HashMap<String, Int>()

    operator fun get(id: Int): Hyperlink? = if (id in 1 until list.size) list[id] else null

    fun add(link: Hyperlink): Int {
        if (link.id != null) {
            val key = link.id + "\u0000" + link.uri
            explicit[key]?.let { return it }
            list.add(link)
            explicit[key] = list.size - 1
            return list.size - 1
        }
        list.add(link)
        return list.size - 1
    }
}

object CellAttr {
    const val WIDE: Byte = 1
    const val SPACER_TAIL: Byte = 2
    const val SPACER_HEAD: Byte = 4
    const val PROTECTED: Byte = 8
}

/** One row of cells. Codepoint 0 means an empty cell. */
class Row(cols: Int) {
    var cols: Int = cols
        private set
    var cp = IntArray(cols)
    var style = IntArray(cols)
    var attr = ByteArray(cols)
    var link: IntArray? = null
    var graphemes: HashMap<Int, IntArray>? = null
    var wrap = false
    var wrapContinuation = false
    /** 0 none, 1 prompt, 2 prompt continuation. */
    var semanticPrompt = 0

    fun clear(styleId: Int = 0) {
        cp.fill(0); style.fill(styleId); attr.fill(0)
        link = null; graphemes = null
        wrap = false; wrapContinuation = false; semanticPrompt = 0
    }

    fun clearCells(from: Int, to: Int, styleId: Int) {
        val a = from.coerceAtLeast(0)
        val b = to.coerceAtMost(cols)
        if (a >= b) return
        cp.fill(0, a, b); style.fill(styleId, a, b); attr.fill(0, a, b)
        link?.fill(0, a, b)
        graphemes?.let { g -> for (i in a until b) g.remove(i); if (g.isEmpty()) graphemes = null }
    }

    fun setLink(col: Int, id: Int) {
        if (id == 0 && link == null) return
        val l = link ?: IntArray(cols).also { link = it }
        l[col] = id
    }

    fun linkAt(col: Int): Int = link?.get(col) ?: 0

    fun setGrapheme(col: Int, extra: IntArray?) {
        if (extra == null || extra.isEmpty()) {
            graphemes?.remove(col)
            if (graphemes?.isEmpty() == true) graphemes = null
        } else {
            (graphemes ?: HashMap<Int, IntArray>().also { graphemes = it })[col] = extra
        }
    }

    fun grapheme(col: Int): IntArray? = graphemes?.get(col)

    fun isBlank(): Boolean {
        for (i in 0 until cols) if (cp[i] != 0 || style[i] != 0) return false
        return true
    }

    /** Index just past the last cell that holds text. */
    fun contentLength(): Int {
        var n = cols
        while (n > 0 && cp[n - 1] == 0 && attr[n - 1].toInt() == 0) n--
        return n
    }

    fun copyCell(fromCol: Int, to: Row, toCol: Int) {
        to.cp[toCol] = cp[fromCol]
        to.style[toCol] = style[fromCol]
        to.attr[toCol] = attr[fromCol]
        to.setLink(toCol, linkAt(fromCol))
        to.setGrapheme(toCol, grapheme(fromCol))
    }

    /** Moves cells inside this row; handles overlap. */
    fun moveCells(from: Int, to: Int, count: Int) {
        if (count <= 0 || from == to) return
        System.arraycopy(cp, from, cp, to, count)
        System.arraycopy(style, from, style, to, count)
        System.arraycopy(attr, from, attr, to, count)
        link?.let { System.arraycopy(it, from, it, to, count) }
        graphemes?.let { g ->
            val moved = HashMap<Int, IntArray>()
            for ((k, v) in g) {
                if (k in from until from + count) moved[k - from + to] = v
                else if (k !in to until to + count) moved[k] = v
            }
            graphemes = if (moved.isEmpty()) null else moved
        }
    }

    fun resize(newCols: Int) {
        if (newCols == cols) return
        cp = cp.copyOf(newCols)
        style = style.copyOf(newCols)
        attr = attr.copyOf(newCols)
        link = link?.copyOf(newCols)
        graphemes?.keys?.removeAll { it >= newCols }
        if (newCols < cols && newCols > 0) {
            // Don't leave half of a wide character behind.
            val last = newCols - 1
            if (attr[last] == CellAttr.WIDE) { cp[last] = 0; attr[last] = 0 }
        }
        cols = newCols
    }

    fun copy(): Row {
        val r = Row(cols)
        System.arraycopy(cp, 0, r.cp, 0, cols)
        System.arraycopy(style, 0, r.style, 0, cols)
        System.arraycopy(attr, 0, r.attr, 0, cols)
        r.link = link?.copyOf()
        r.graphemes = graphemes?.let { HashMap(it) }
        r.wrap = wrap; r.wrapContinuation = wrapContinuation; r.semanticPrompt = semanticPrompt
        return r
    }

    /** Text of a cell, including grapheme extras. Empty for blank/spacer cells. */
    fun cellText(col: Int, sb: StringBuilder) {
        val c = cp[col]
        if (c == 0 || attr[col] == CellAttr.SPACER_TAIL || attr[col] == CellAttr.SPACER_HEAD) return
        sb.appendCodePoint(c)
        grapheme(col)?.forEach { sb.appendCodePoint(it) }
    }
}
