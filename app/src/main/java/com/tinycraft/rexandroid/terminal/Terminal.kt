package com.tinycraft.rexandroid.terminal

/** Bit positions in [Terminal.modes]; the same registry order Ghostty's snapshot uses. */
object Mode {
    const val DISABLE_KEYBOARD = 0
    const val INSERT = 1
    const val SEND_RECEIVE = 2
    const val LINEFEED = 3
    const val CURSOR_KEYS = 4
    const val COLUMN_132 = 5
    const val SLOW_SCROLL = 6
    const val REVERSE_COLORS = 7
    const val ORIGIN = 8
    const val WRAPAROUND = 9
    const val AUTOREPEAT = 10
    const val MOUSE_X10 = 11
    const val CURSOR_BLINKING = 12
    const val CURSOR_VISIBLE = 13
    const val ENABLE_MODE_3 = 14
    const val REVERSE_WRAP = 15
    const val ALT_SCREEN_LEGACY = 16
    const val KEYPAD_KEYS = 17
    const val BACKARROW = 18
    const val LEFT_RIGHT_MARGIN = 19
    const val MOUSE_NORMAL = 20
    const val MOUSE_BUTTON = 21
    const val MOUSE_ANY = 22
    const val FOCUS_EVENT = 23
    const val MOUSE_UTF8 = 24
    const val MOUSE_SGR = 25
    const val MOUSE_ALT_SCROLL = 26
    const val MOUSE_URXVT = 27
    const val MOUSE_SGR_PIXELS = 28
    const val IGNORE_KEYPAD_NUMLOCK = 29
    const val ALT_ESC_PREFIX = 30
    const val ALT_SENDS_ESCAPE = 31
    const val REVERSE_WRAP_EXT = 32
    const val ALT_SCREEN = 33
    const val SAVE_CURSOR = 34
    const val ALT_SCREEN_1049 = 35
    const val BRACKETED_PASTE = 36
    const val SYNC_OUTPUT = 37
    const val GRAPHEME_CLUSTER = 38
    const val REPORT_COLOR_SCHEME = 39
    const val REPORT_VISIBILITY = 40
    const val IN_BAND_RESIZE = 41
    const val KITTY_PASTE = 42

    private val ansiModes = mapOf(2 to DISABLE_KEYBOARD, 4 to INSERT, 12 to SEND_RECEIVE, 20 to LINEFEED)
    private val decModes = mapOf(
        1 to CURSOR_KEYS, 3 to COLUMN_132, 4 to SLOW_SCROLL, 5 to REVERSE_COLORS, 6 to ORIGIN,
        7 to WRAPAROUND, 8 to AUTOREPEAT, 9 to MOUSE_X10, 12 to CURSOR_BLINKING, 25 to CURSOR_VISIBLE,
        40 to ENABLE_MODE_3, 45 to REVERSE_WRAP, 47 to ALT_SCREEN_LEGACY, 66 to KEYPAD_KEYS, 67 to BACKARROW,
        69 to LEFT_RIGHT_MARGIN, 1000 to MOUSE_NORMAL, 1002 to MOUSE_BUTTON, 1003 to MOUSE_ANY,
        1004 to FOCUS_EVENT, 1005 to MOUSE_UTF8, 1006 to MOUSE_SGR, 1007 to MOUSE_ALT_SCROLL,
        1015 to MOUSE_URXVT, 1016 to MOUSE_SGR_PIXELS, 1035 to IGNORE_KEYPAD_NUMLOCK, 1036 to ALT_ESC_PREFIX,
        1039 to ALT_SENDS_ESCAPE, 1045 to REVERSE_WRAP_EXT, 1047 to ALT_SCREEN, 1048 to SAVE_CURSOR,
        1049 to ALT_SCREEN_1049, 2004 to BRACKETED_PASTE, 2026 to SYNC_OUTPUT, 2027 to GRAPHEME_CLUSTER,
        2031 to REPORT_COLOR_SCHEME, 2033 to REPORT_VISIBILITY, 2048 to IN_BAND_RESIZE, 5522 to KITTY_PASTE,
    )

    fun ansi(n: Int): Int = ansiModes[n] ?: -1
    fun dec(n: Int): Int = decModes[n] ?: -1

    /** Ghostty's default mode set. */
    val DEFAULTS: Long = (1L shl SEND_RECEIVE) or (1L shl WRAPAROUND) or (1L shl CURSOR_VISIBLE) or
        (1L shl MOUSE_ALT_SCROLL) or (1L shl IGNORE_KEYPAD_NUMLOCK) or (1L shl ALT_ESC_PREFIX)
}

enum class CursorShape { BAR, BLOCK, UNDERLINE, BLOCK_HOLLOW }

enum class MouseTracking { NONE, X10, NORMAL, BUTTON, ANY }

/** Something the terminal reports to its owner, outside the cell grid. */
interface TerminalListener {
    fun onTitleChanged(title: String) {}
    fun onPwdChanged(pwd: String) {}
    fun onApc(data: String) {}
}

/**
 * A terminal emulator that mirrors the server's terminal from its output stream.
 * All methods must be called from one thread; the renderer reads under [lock].
 */
class Terminal(cols: Int, rows: Int, scrollbackRows: Int = 10_000) : VtParser.Handler {
    val lock = Any()

    var cols = cols; private set
    var rows = rows; private set

    var maxScrollback = scrollbackRows
        set(v) { field = v; primary.maxHistory = v }

    val styles = StyleTable()
    val links = HyperlinkTable()

    val primary = Screen(cols, rows, scrollbackRows)
    var alternate: Screen? = null
        private set
    var screen: Screen = primary
        private set
    val isAlternate: Boolean get() = screen !== primary

    var modes: Long = Mode.DEFAULTS
    var savedModes: Long = 0L

    var scrollTop = 0; private set
    var scrollBottom = rows - 1; private set
    var scrollLeft = 0; private set
    var scrollRight = cols - 1; private set

    private var tabs = BooleanArray(cols) { it % 8 == 0 && it != 0 }

    /** Current 256-color palette (after OSC 4 changes) as 0xRRGGBB, or -1 to use the theme. */
    val palette = IntArray(256) { -1 }
    var fgOverride = -1
    var bgOverride = -1
    var cursorColorOverride = -1

    var title = ""; private set
    var pwd = ""; private set
    private val titleStack = ArrayDeque<String>()

    var cursorShape = CursorShape.BLOCK
    var cursorBlink = false
    var cursorIsDefault = true

    var mouseTracking = MouseTracking.NONE; private set

    var previousCodepoint = -1
    var passwordInput = false

    val kitty = KittyGraphics()

    /** Incremented on every change that could affect what's drawn. */
    @Volatile var version = 0L; private set

    var listener: TerminalListener? = null

    private val parser = VtParser(this)

    fun isMode(bit: Int): Boolean = (modes and (1L shl bit)) != 0L
    fun setMode(bit: Int, on: Boolean) {
        modes = if (on) modes or (1L shl bit) else modes and (1L shl bit).inv()
    }

    val cursor: Cursor get() = screen.cursor

    val kittyKeyboardFlags: Int get() = screen.kittyFlags[screen.kittyIndex]

    fun touch() { version++ }

    // ---------------------------------------------------------------- input

    fun feed(data: ByteArray, off: Int = 0, len: Int = data.size) {
        synchronized(lock) {
            parser.feed(data, off, len)
            version++
        }
    }

    // ---------------------------------------------------------------- printing

    private fun rightEdge(): Int =
        if (isMode(Mode.LEFT_RIGHT_MARGIN) && cursor.x in scrollLeft..scrollRight) scrollRight else cols - 1

    private fun leftEdge(): Int =
        if (isMode(Mode.LEFT_RIGHT_MARGIN) && cursor.x >= scrollLeft) scrollLeft else 0

    override fun print(cp: Int) {
        var c = cp
        val cs = cursor.charset
        if (c < 0x80) {
            val slot = if (cs.singleShift >= 0) cs.singleShift else cs.gl
            val set = cs.g[slot]
            if (set != CharsetState.ASCII) c = CharsetState.map(set, c)
        }
        cs.singleShift = -1

        val w = Unicode.width(c)
        if (w == 0 || (isMode(Mode.GRAPHEME_CLUSTER) && joinsPrevious(c))) {
            if (appendToPrevious(c)) return
            if (w == 0) return
        }
        printCell(c, w)
        previousCodepoint = c
    }

    /** Decides whether [c] continues the grapheme cluster in the previous cell. */
    private fun joinsPrevious(c: Int): Boolean {
        val prev = previousCell() ?: return false
        val row = screen.active(prev.first)
        val base = row.cp[prev.second]
        if (base == 0) return false
        val extra = row.grapheme(prev.second)
        val last = if (extra != null && extra.isNotEmpty()) extra[extra.size - 1] else base
        if (Unicode.isExtend(c) || c == Unicode.VS16 || c == Unicode.VS15) return true
        if (Unicode.isEmojiModifier(c) && Unicode.isExtPict(base)) return true
        if (last == Unicode.ZWJ && Unicode.isExtPict(c)) return true
        if (Unicode.isPrepend(last) && extra == null) return true
        if (Unicode.isRegionalIndicator(c) && Unicode.isRegionalIndicator(base) && extra == null) return true
        return false
    }

    /** (y, x) of the cell the last character went into, or null. */
    private fun previousCell(): Pair<Int, Int>? {
        val y = cursor.y
        var x = if (cursor.pendingWrap) cursor.x else cursor.x - 1
        if (x < 0) return null
        val row = screen.active(y)
        if (row.attr[x] == CellAttr.SPACER_TAIL && x > 0) x--
        return y to x
    }

    private fun appendToPrevious(c: Int): Boolean {
        val prev = previousCell() ?: return false
        val (y, x) = prev
        val row = screen.active(y)
        if (row.cp[x] == 0) return false
        val old = row.grapheme(x)
        val next = if (old == null) intArrayOf(c) else old + c
        row.setGrapheme(x, next)
        val wasWide = row.attr[x] == CellAttr.WIDE
        if (isMode(Mode.GRAPHEME_CLUSTER)) {
            val base = row.cp[x]
            val makeWide = !wasWide && (
                (c == Unicode.VS16 && Unicode.isEmojiVsBase(base)) ||
                    (Unicode.isEmojiModifier(c) && Unicode.isExtPict(base)) ||
                    (Unicode.isRegionalIndicator(c) && Unicode.isRegionalIndicator(base)))
            if (makeWide) widenCell(y, x)
            else if (wasWide && c == Unicode.VS15 && Unicode.isEmojiVsBase(base)) narrowCell(y, x)
        }
        return true
    }

    private fun widenCell(y: Int, x: Int) {
        val row = screen.active(y)
        val right = cols - 1
        if (x >= right) return // no room, keep narrow
        row.attr[x] = CellAttr.WIDE
        clearWideAt(row, x + 1)
        row.cp[x + 1] = 0
        row.attr[x + 1] = CellAttr.SPACER_TAIL
        row.style[x + 1] = row.style[x]
        if (x + 2 > right) {
            cursor.x = right
            cursor.pendingWrap = isMode(Mode.WRAPAROUND)
        } else {
            cursor.x = x + 2
            cursor.pendingWrap = false
        }
    }

    private fun narrowCell(y: Int, x: Int) {
        val row = screen.active(y)
        row.attr[x] = 0
        if (x + 1 < cols && row.attr[x + 1] == CellAttr.SPACER_TAIL) {
            row.attr[x + 1] = 0; row.cp[x + 1] = 0
        }
        cursor.x = x + 1
        cursor.pendingWrap = false
    }

    /** Clears a wide character that overlaps column [x] of [row]. */
    private fun clearWideAt(row: Row, x: Int) {
        if (x < 0 || x >= row.cols) return
        when (row.attr[x]) {
            CellAttr.WIDE -> if (x + 1 < row.cols) { row.cp[x + 1] = 0; row.attr[x + 1] = 0 }
            CellAttr.SPACER_TAIL -> if (x > 0) { row.cp[x - 1] = 0; row.attr[x - 1] = 0; row.setGrapheme(x - 1, null) }
        }
    }

    private fun printCell(c: Int, w: Int) {
        val wrapOn = isMode(Mode.WRAPAROUND)
        if (cursor.pendingWrap && wrapOn) wrapLine()
        var right = rightEdge()

        if (w == 2 && cursor.x >= right) {
            // A wide character doesn't fit in the last column: pad it with a spacer
            // head and wrap, or drop it when wrapping is off or there is no room.
            if (!wrapOn || right == leftEdge()) return
            val row = screen.active(cursor.y)
            clearWideAt(row, cursor.x)
            row.cp[cursor.x] = 0
            row.attr[cursor.x] = CellAttr.SPACER_HEAD
            row.style[cursor.x] = cursor.pen
            wrapLine()
            right = rightEdge()
        }

        if (isMode(Mode.INSERT)) insertBlanks(w)

        val row = screen.active(cursor.y)
        val x = cursor.x
        clearWideAt(row, x)
        row.cp[x] = c
        row.style[x] = cursor.pen
        row.attr[x] = if (w == 2) CellAttr.WIDE else if (cursor.protected) CellAttr.PROTECTED else 0
        row.setGrapheme(x, null)
        row.setLink(x, cursor.hyperlink)
        if (w == 2 && x + 1 < cols) {
            clearWideAt(row, x + 1)
            row.cp[x + 1] = 0
            row.style[x + 1] = cursor.pen
            row.attr[x + 1] = CellAttr.SPACER_TAIL
            row.setGrapheme(x + 1, null)
            row.setLink(x + 1, cursor.hyperlink)
        }
        val next = x + w
        if (next > right) {
            cursor.x = if (w == 2) minOf(x + 1, cols - 1) else x
            cursor.pendingWrap = true
        } else {
            cursor.x = next
        }
    }

    private fun wrapLine() {
        val markWrap = cursor.x == cols - 1
        if (markWrap) screen.active(cursor.y).wrap = true
        val oldSemantic = cursor.semanticContent
        val oldClear = clearEolSemantic
        index()
        cursor.x = scrollLeft
        cursor.semanticContent = oldSemantic
        clearEolSemantic = oldClear
        if (oldSemantic == 2) screen.active(cursor.y).semanticPrompt = 2
        if (markWrap) screen.active(cursor.y).wrapContinuation = true
    }

    // ---------------------------------------------------------------- controls

    override fun execute(c: Int) {
        when (c) {
            0x07 -> {} // BEL: the server sends a bell event
            0x08 -> backspace()
            0x09 -> horizontalTab(1)
            0x0A, 0x0B, 0x0C -> { index(); if (isMode(Mode.LINEFEED)) carriageReturn() }
            0x0D -> carriageReturn()
            0x0E -> cursor.charset.gl = 1 // SO
            0x0F -> cursor.charset.gl = 0 // SI
        }
    }

    fun carriageReturn() {
        cursor.x = if (isMode(Mode.ORIGIN)) scrollLeft else if (cursor.x >= scrollLeft) scrollLeft else 0
        cursor.pendingWrap = false
    }

    private fun backspace() {
        cursor.pendingWrap = false
        val left = leftEdge()
        if (cursor.x > left) cursor.x--
    }

    private fun horizontalTab(n: Int) {
        val right = rightEdge()
        repeat(n) {
            var x = cursor.x
            while (x < right) {
                x++
                if (x < tabs.size && tabs[x]) break
            }
            cursor.x = x
        }
    }

    private fun backTab(n: Int) {
        val left = leftEdge()
        repeat(n) {
            var x = cursor.x
            while (x > left) {
                x--
                if (x < tabs.size && tabs[x]) break
            }
            cursor.x = x
        }
    }

    private fun blank(): Int = styles.eraseStyle(cursor.pen)

    private fun fullRegion(): Boolean =
        scrollTop == 0 && scrollBottom == rows - 1 && scrollLeft == 0 && scrollRight == cols - 1

    /** Moves the cursor down one row, scrolling the region when at its bottom. */
    fun index() {
        cursor.pendingWrap = false
        if (cursor.y < scrollTop || cursor.y > scrollBottom) {
            if (cursor.y < rows - 1) cursor.y++
        } else if (cursor.y == scrollBottom && cursor.x in scrollLeft..scrollRight) {
            scrollUp(1)
        } else if (cursor.y < rows - 1) {
            cursor.y++
        }
        // Rows following a prompt or input line stay part of the prompt.
        if (cursor.semanticContent != 0) {
            if (clearEolSemantic) {
                cursor.semanticContent = 0; clearEolSemantic = false
            } else {
                screen.active(cursor.y).semanticPrompt = 2
            }
        }
    }

    private var clearEolSemantic = false

    private fun reverseIndex() {
        cursor.pendingWrap = false
        if (cursor.y == scrollTop && cursor.x in scrollLeft..scrollRight) {
            scrollDown(1)
        } else if (cursor.y > 0) {
            cursor.y--
        }
    }

    fun scrollUp(n: Int) {
        val toHistory = scrollTop == 0 && scrollLeft == 0 && scrollRight == cols - 1 && !isAlternate
        if (toHistory) {
            val st = blank()
            repeat(minOf(n, scrollBottom + 1 + maxScrollback)) { screen.scrollTopIntoHistory(scrollBottom, st) }
        } else {
            screen.scrollRegionUp(scrollTop, scrollBottom, scrollLeft, scrollRight, n, blank())
        }
    }

    fun scrollDown(n: Int) {
        screen.scrollRegionDown(scrollTop, scrollBottom, scrollLeft, scrollRight, n, blank())
    }

    // ---------------------------------------------------------------- cursor movement

    private fun setCursor(row: Int, col: Int) {
        val origin = isMode(Mode.ORIGIN)
        val top = if (origin) scrollTop else 0
        val bottom = if (origin) scrollBottom else rows - 1
        val left = if (origin) scrollLeft else 0
        val right = if (origin) scrollRight else cols - 1
        cursor.y = (top + row).coerceIn(top, bottom)
        cursor.x = (left + col).coerceIn(left, right)
        cursor.pendingWrap = false
    }

    private fun cursorUp(n: Int) {
        val top = if (cursor.y >= scrollTop) scrollTop else 0
        cursor.y = (cursor.y - n).coerceAtLeast(top)
        cursor.pendingWrap = false
    }

    private fun cursorDown(n: Int) {
        val bottom = if (cursor.y <= scrollBottom) scrollBottom else rows - 1
        cursor.y = (cursor.y + n).coerceAtMost(bottom)
        cursor.pendingWrap = false
    }

    private fun cursorRight(n: Int) {
        val right = if (cursor.x <= scrollRight) scrollRight else cols - 1
        cursor.x = (cursor.x + n).coerceAtMost(right)
        cursor.pendingWrap = false
    }

    private fun cursorLeft(n: Int) {
        val left = if (cursor.x >= scrollLeft) scrollLeft else 0
        cursor.x = (cursor.x - n).coerceAtLeast(left)
        cursor.pendingWrap = false
    }

    // ---------------------------------------------------------------- erase / edit

    private fun eraseLine(mode: Int, selective: Boolean) {
        val row = screen.active(cursor.y)
        val (a, b) = when (mode) {
            0 -> cursor.x to cols
            1 -> 0 to cursor.x + 1
            2 -> 0 to cols
            else -> return
        }
        cursor.pendingWrap = false
        eraseCells(row, a, b, selective)
        if (mode == 0 || mode == 2) row.wrap = false
    }

    private fun eraseCells(row: Row, from: Int, to: Int, selective: Boolean) {
        val a = from.coerceIn(0, cols)
        val b = to.coerceIn(0, cols)
        if (a >= b) return
        // Don't split wide characters at the edges.
        clearWideAt(row, a)
        if (b - 1 >= 0) clearWideAt(row, b - 1)
        val st = blank()
        if (!selective) {
            row.clearCells(a, b, st)
        } else {
            for (x in a until b) if (row.attr[x] != CellAttr.PROTECTED) row.clearCells(x, x + 1, st)
        }
    }

    private fun eraseDisplay(mode: Int, selective: Boolean) {
        cursor.pendingWrap = false
        when (mode) {
            0 -> {
                eraseLine(0, selective)
                for (y in cursor.y + 1 until rows) {
                    val r = screen.active(y)
                    eraseCells(r, 0, cols, selective)
                    r.wrap = false
                }
            }
            1 -> {
                for (y in 0 until cursor.y) eraseCells(screen.active(y), 0, cols, selective)
                eraseLine(1, selective)
            }
            2 -> {
                if (!isAlternate && semanticSeen && atPrompt()) scrollClear()
                for (y in 0 until rows) {
                    val r = screen.active(y)
                    eraseCells(r, 0, cols, selective)
                    r.wrap = false; r.wrapContinuation = false; r.semanticPrompt = 0
                }
            }
            3 -> screen.clearHistory()
            22 -> { scrollClear() }
        }
    }

    private val semanticSeen: Boolean
        get() = cursor.semanticContent != 0 || run {
            for (y in 0 until rows) if (screen.active(y).semanticPrompt != 0) return@run true
            false
        }

    private fun atPrompt(): Boolean {
        for (y in rows - 1 downTo 0) {
            val r = screen.active(y)
            if (r.semanticPrompt != 0) return true
            if (r.contentLength() > 0) return false
        }
        return false
    }

    /** Moves the active area's content into history (Ghostty's scroll-clear). */
    private fun scrollClear() {
        var last = -1
        for (y in rows - 1 downTo 0) if (!screen.active(y).isBlank()) { last = y; break }
        if (last < 0) return
        val st = blank()
        if (isAlternate) {
            for (y in 0 until rows) screen.active(y).clear(st)
            return
        }
        repeat(last + 1) { screen.scrollUpFull(true, 0) }
        cursor.pendingWrap = false
    }

    private fun insertBlanks(n: Int) {
        val row = screen.active(cursor.y)
        val right = rightEdge()
        if (cursor.x > right) return
        val count = minOf(n, right - cursor.x + 1)
        clearWideAt(row, cursor.x)
        val move = right - cursor.x + 1 - count
        if (move > 0) row.moveCells(cursor.x, cursor.x + count, move)
        row.clearCells(cursor.x, cursor.x + count, blank())
        // A wide char cut at the right edge loses its tail.
        if (row.attr[right] == CellAttr.WIDE) { row.cp[right] = 0; row.attr[right] = 0 }
        cursor.pendingWrap = false
    }

    private fun deleteChars(n: Int) {
        val row = screen.active(cursor.y)
        val right = rightEdge()
        if (cursor.x > right) return
        val count = minOf(n, right - cursor.x + 1)
        clearWideAt(row, cursor.x)
        if (cursor.x + count <= right) clearWideAt(row, cursor.x + count)
        val move = right - cursor.x + 1 - count
        if (move > 0) row.moveCells(cursor.x + count, cursor.x, move)
        row.clearCells(right - count + 1, right + 1, blank())
        cursor.pendingWrap = false
    }

    private fun eraseChars(n: Int) {
        val row = screen.active(cursor.y)
        val end = minOf(cursor.x + maxOf(n, 1), cols)
        eraseCells(row, cursor.x, end, false)
        cursor.pendingWrap = false
    }

    private fun insertLines(n: Int) {
        if (cursor.y < scrollTop || cursor.y > scrollBottom || cursor.x < scrollLeft || cursor.x > scrollRight) return
        screen.scrollRegionDown(cursor.y, scrollBottom, scrollLeft, scrollRight, n, blank())
        cursor.x = scrollLeft
        cursor.pendingWrap = false
    }

    private fun deleteLines(n: Int) {
        if (cursor.y < scrollTop || cursor.y > scrollBottom || cursor.x < scrollLeft || cursor.x > scrollRight) return
        screen.scrollRegionUp(cursor.y, scrollBottom, scrollLeft, scrollRight, n, blank())
        cursor.x = scrollLeft
        cursor.pendingWrap = false
    }

    // ---------------------------------------------------------------- CSI

    override fun csi(p: VtParser.CsiParams, final: Int) {
        val priv = p.private
        val inter = p.intermediates
        if (priv == 0 && inter == 0) {
            when (final.toChar()) {
                '@' -> insertBlanks(p.get(0, 1).coerceAtLeast(1))
                'A' -> cursorUp(p.get(0, 1).coerceAtLeast(1))
                'B', 'e' -> cursorDown(p.get(0, 1).coerceAtLeast(1))
                'C', 'a' -> cursorRight(p.get(0, 1).coerceAtLeast(1))
                'D' -> cursorLeft(p.get(0, 1).coerceAtLeast(1))
                'E' -> { cursorDown(p.get(0, 1).coerceAtLeast(1)); carriageReturn() }
                'F' -> { cursorUp(p.get(0, 1).coerceAtLeast(1)); carriageReturn() }
                'G', '`' -> setCursorX(p.get(0, 1).coerceAtLeast(1) - 1)
                'H', 'f' -> setCursor(p.get(0, 1).coerceAtLeast(1) - 1, p.get(1, 1).coerceAtLeast(1) - 1)
                'I' -> horizontalTab(p.get(0, 1).coerceAtLeast(1))
                'J' -> eraseDisplay(p.get(0, 0), false)
                'K' -> eraseLine(p.get(0, 0), false)
                'L' -> insertLines(p.get(0, 1).coerceAtLeast(1))
                'M' -> deleteLines(p.get(0, 1).coerceAtLeast(1))
                'P' -> deleteChars(p.get(0, 1).coerceAtLeast(1))
                'S' -> scrollUp(p.get(0, 1).coerceAtLeast(1))
                'T' -> if (p.count <= 1) scrollDown(p.get(0, 1).coerceAtLeast(1))
                'X' -> eraseChars(p.get(0, 1))
                'Z' -> backTab(p.get(0, 1).coerceAtLeast(1))
                'b' -> repeatPrevious(p.get(0, 1).coerceAtLeast(1))
                'd' -> setCursorY(p.get(0, 1).coerceAtLeast(1) - 1)
                'g' -> when (p.get(0, 0)) {
                    0 -> if (cursor.x < tabs.size) tabs[cursor.x] = false
                    3 -> tabs.fill(false)
                }
                'h' -> for (i in 0 until p.count) setAnsiMode(p.raw(i), true)
                'l' -> for (i in 0 until p.count) setAnsiMode(p.raw(i), false)
                'm' -> sgr(p)
                'r' -> setTopBottom(p.get(0, 1), p.get(1, rows))
                's' -> if (isMode(Mode.LEFT_RIGHT_MARGIN)) setLeftRight(p.get(0, 1), p.get(1, cols)) else saveCursor()
                't' -> windowOp(p)
                'u' -> restoreCursor()
            }
            return
        }
        if (priv == '?'.code && inter == 0) {
            when (final.toChar()) {
                'h' -> for (i in 0 until p.count) setDecMode(p.raw(i), true)
                'l' -> for (i in 0 until p.count) setDecMode(p.raw(i), false)
                'J' -> eraseDisplay(p.get(0, 0), true)
                'K' -> eraseLine(p.get(0, 0), true)
                's' -> for (i in 0 until p.count) saveDecMode(p.raw(i))
                'r' -> for (i in 0 until p.count) restoreDecMode(p.raw(i))
                'W' -> if (p.get(0, 0) == 5) resetTabs()
            }
            return
        }
        when {
            priv == '>'.code && final == 'u'.code -> { // kitty keyboard push
                val s = screen
                s.kittyIndex = (s.kittyIndex + 1) % 8
                s.kittyFlags[s.kittyIndex] = p.get(0, 0) and 0x1F
            }
            priv == '<'.code && final == 'u'.code -> {
                val s = screen
                val n = p.get(0, 1).coerceAtLeast(1)
                repeat(minOf(n, 8)) {
                    s.kittyFlags[s.kittyIndex] = 0
                    s.kittyIndex = (s.kittyIndex + 7) % 8
                }
            }
            priv == '='.code && final == 'u'.code -> {
                val s = screen
                val f = p.get(0, 0) and 0x1F
                s.kittyFlags[s.kittyIndex] = when (p.get(1, 1)) {
                    2 -> s.kittyFlags[s.kittyIndex] or f
                    3 -> s.kittyFlags[s.kittyIndex] and f.inv()
                    else -> f
                }
            }
            inter == ' '.code && final == 'q'.code -> setCursorStyle(p.get(0, 0))
            inter == '!'.code && final == 'p'.code -> softReset()
            inter == '"'.code && final == 'q'.code -> cursor.protected = p.get(0, 0) == 1
        }
    }

    private fun setCursorX(x: Int) {
        val origin = isMode(Mode.ORIGIN)
        val left = if (origin) scrollLeft else 0
        val right = if (origin) scrollRight else cols - 1
        cursor.x = (left + x).coerceIn(left, right)
        cursor.pendingWrap = false
    }

    private fun setCursorY(y: Int) {
        val origin = isMode(Mode.ORIGIN)
        val top = if (origin) scrollTop else 0
        val bottom = if (origin) scrollBottom else rows - 1
        cursor.y = (top + y).coerceIn(top, bottom)
        cursor.pendingWrap = false
    }

    private fun repeatPrevious(n: Int) {
        val c = previousCodepoint
        if (c < 0x20) return
        val w = Unicode.width(c)
        if (w == 0) return
        repeat(minOf(n, 65535)) { printCell(c, w) }
    }

    private fun setTopBottom(top: Int, bottom: Int) {
        val t = top.coerceAtLeast(1) - 1
        val b = (if (bottom <= 0) rows else bottom).coerceAtMost(rows) - 1
        if (t >= b) return
        scrollTop = t; scrollBottom = b
        setCursor(0, 0)
    }

    private fun setLeftRight(left: Int, right: Int) {
        val l = left.coerceAtLeast(1) - 1
        val r = (if (right <= 0) cols else right).coerceAtMost(cols) - 1
        if (l >= r) return
        scrollLeft = l; scrollRight = r
        setCursor(0, 0)
    }

    private fun resetTabs() {
        tabs = BooleanArray(cols) { it % 8 == 0 && it != 0 }
    }

    private fun windowOp(p: VtParser.CsiParams) {
        when (p.get(0, 0)) {
            22 -> { if (titleStack.size < 16) titleStack.addLast(title) }
            23 -> titleStack.removeLastOrNull()?.let { setTitle(it) }
        }
    }

    private fun setCursorStyle(v: Int) {
        cursorIsDefault = v == 0
        when (v) {
            0, 1 -> { cursorShape = CursorShape.BLOCK; cursorBlink = true }
            2 -> { cursorShape = CursorShape.BLOCK; cursorBlink = false }
            3 -> { cursorShape = CursorShape.UNDERLINE; cursorBlink = true }
            4 -> { cursorShape = CursorShape.UNDERLINE; cursorBlink = false }
            5 -> { cursorShape = CursorShape.BAR; cursorBlink = true }
            6 -> { cursorShape = CursorShape.BAR; cursorBlink = false }
        }
    }

    private fun setAnsiMode(n: Int, on: Boolean) {
        val bit = Mode.ansi(n)
        if (bit >= 0) setMode(bit, on)
    }

    private fun saveDecMode(n: Int) {
        val bit = Mode.dec(n)
        if (bit < 0) return
        savedModes = if (isMode(bit)) savedModes or (1L shl bit) else savedModes and (1L shl bit).inv()
    }

    private fun restoreDecMode(n: Int) {
        val bit = Mode.dec(n)
        if (bit < 0) return
        setDecMode(n, (savedModes and (1L shl bit)) != 0L)
    }

    private fun setDecMode(n: Int, on: Boolean) {
        val bit = Mode.dec(n)
        if (bit < 0) return
        when (bit) {
            Mode.ORIGIN -> { setMode(bit, on); setCursor(0, 0) }
            Mode.LEFT_RIGHT_MARGIN -> {
                setMode(bit, on)
                if (!on) { scrollLeft = 0; scrollRight = cols - 1 }
            }
            Mode.ALT_SCREEN_LEGACY -> { setMode(bit, on); switchScreen(on, clearOnEnter = false, clearOnExit = false, saveCursor = false) }
            Mode.ALT_SCREEN -> { setMode(bit, on); switchScreen(on, clearOnEnter = false, clearOnExit = true, saveCursor = false) }
            Mode.ALT_SCREEN_1049 -> { setMode(bit, on); switchScreen(on, clearOnEnter = true, clearOnExit = false, saveCursor = true) }
            Mode.SAVE_CURSOR -> if (on) saveCursor() else restoreCursor()
            Mode.MOUSE_X10, Mode.MOUSE_NORMAL, Mode.MOUSE_BUTTON, Mode.MOUSE_ANY -> {
                setMode(bit, on)
                mouseTracking = if (!on) MouseTracking.NONE else when (bit) {
                    Mode.MOUSE_X10 -> MouseTracking.X10
                    Mode.MOUSE_NORMAL -> MouseTracking.NORMAL
                    Mode.MOUSE_BUTTON -> MouseTracking.BUTTON
                    else -> MouseTracking.ANY
                }
            }
            else -> setMode(bit, on)
        }
    }

    private fun switchScreen(toAlt: Boolean, clearOnEnter: Boolean, clearOnExit: Boolean, saveCursor: Boolean) {
        if (toAlt) {
            if (isAlternate) return
            if (saveCursor) saveCursor()
            val alt = alternate ?: Screen(cols, rows, 0).also { alternate = it }
            // The alternate screen inherits the cursor position and pen.
            alt.cursor.x = primary.cursor.x
            alt.cursor.y = primary.cursor.y
            alt.cursor.pen = primary.cursor.pen
            alt.cursor.charset.copyFrom(primary.cursor.charset)
            screen = alt
            if (clearOnEnter) for (y in 0 until rows) alt.active(y).clear(0)
        } else {
            if (!isAlternate) return
            val alt = screen
            if (clearOnExit) for (y in 0 until rows) alt.active(y).clear(0)
            screen = primary
            if (saveCursor) restoreCursor()
        }
        version++
    }

    private fun saveCursor() {
        val c = cursor
        val cs = CharsetState().also { it.copyFrom(c.charset) }
        screen.saved = SavedCursor(c.x, c.y, c.pen, c.protected, c.pendingWrap, isMode(Mode.ORIGIN), cs)
    }

    private fun restoreCursor() {
        val s = screen.saved
        val c = cursor
        if (s == null) {
            c.x = 0; c.y = 0; c.pen = 0; c.protected = false; c.pendingWrap = false
            setMode(Mode.ORIGIN, false)
            c.charset.reset()
            return
        }
        c.x = s.x.coerceIn(0, cols - 1)
        c.y = s.y.coerceIn(0, rows - 1)
        c.pen = s.pen
        c.protected = s.protected
        c.pendingWrap = s.pendingWrap
        setMode(Mode.ORIGIN, s.origin)
        c.charset.copyFrom(s.charset)
    }

    private fun softReset() {
        setMode(Mode.INSERT, false)
        setMode(Mode.ORIGIN, false)
        setMode(Mode.WRAPAROUND, true)
        setMode(Mode.CURSOR_VISIBLE, true)
        setMode(Mode.LEFT_RIGHT_MARGIN, false)
        scrollTop = 0; scrollBottom = rows - 1; scrollLeft = 0; scrollRight = cols - 1
        cursor.pen = 0
        cursor.protected = false
        cursor.pendingWrap = false
        cursor.charset.reset()
        screen.saved = null
    }

    fun fullReset() {
        if (isAlternate) screen = primary
        alternate = null
        modes = Mode.DEFAULTS
        savedModes = 0
        primary.clearAll()
        primary.saved = null
        primary.kittyFlags.fill(0); primary.kittyIndex = 0
        val c = primary.cursor
        c.x = 0; c.y = 0; c.pen = 0; c.pendingWrap = false; c.protected = false; c.hyperlink = 0
        c.semanticContent = 0
        c.charset.reset()
        scrollTop = 0; scrollBottom = rows - 1; scrollLeft = 0; scrollRight = cols - 1
        resetTabs()
        palette.fill(-1)
        fgOverride = -1; bgOverride = -1; cursorColorOverride = -1
        mouseTracking = MouseTracking.NONE
        cursorShape = CursorShape.BLOCK; cursorBlink = false; cursorIsDefault = true
        previousCodepoint = -1
        kitty.clear()
        version++
    }

    // ---------------------------------------------------------------- SGR

    private fun sgr(p: VtParser.CsiParams) {
        if (p.count == 0) { cursor.pen = 0; return }
        var st = styles[cursor.pen]
        var i = 0
        while (i < p.count) {
            val v = p.raw(i).let { if (it < 0) 0 else it }
            // Count the sub-parameters that follow this parameter.
            var subs = 0
            while (i + 1 + subs < p.count && p.isSub(i + 1 + subs)) subs++
            when (v) {
                0 -> st = Style.DEFAULT
                1 -> st = st.copy(flags = st.flags or StyleFlags.BOLD)
                2 -> st = st.copy(flags = st.flags or StyleFlags.FAINT)
                3 -> st = st.copy(flags = st.flags or StyleFlags.ITALIC)
                4 -> {
                    val kind = if (subs > 0) p.get(i + 1, 1) else StyleFlags.UL_SINGLE
                    st = st.withUnderline(if (kind in 0..5) kind else StyleFlags.UL_SINGLE)
                }
                5, 6 -> st = st.copy(flags = st.flags or StyleFlags.BLINK)
                7 -> st = st.copy(flags = st.flags or StyleFlags.INVERSE)
                8 -> st = st.copy(flags = st.flags or StyleFlags.INVISIBLE)
                9 -> st = st.copy(flags = st.flags or StyleFlags.STRIKE)
                21 -> st = st.withUnderline(StyleFlags.UL_DOUBLE)
                22 -> st = st.copy(flags = st.flags and (StyleFlags.BOLD or StyleFlags.FAINT).inv())
                23 -> st = st.copy(flags = st.flags and StyleFlags.ITALIC.inv())
                24 -> st = st.withUnderline(0)
                25 -> st = st.copy(flags = st.flags and StyleFlags.BLINK.inv())
                27 -> st = st.copy(flags = st.flags and StyleFlags.INVERSE.inv())
                28 -> st = st.copy(flags = st.flags and StyleFlags.INVISIBLE.inv())
                29 -> st = st.copy(flags = st.flags and StyleFlags.STRIKE.inv())
                in 30..37 -> st = st.copy(fg = Colors.palette(v - 30))
                38, 48, 58 -> {
                    val (color, used) = extendedColor(p, i, subs)
                    if (color != null) {
                        st = when (v) {
                            38 -> st.copy(fg = color)
                            48 -> st.copy(bg = color)
                            else -> st.copy(underlineColor = color)
                        }
                    }
                    // The semicolon form consumes the following parameters; the colon
                    // form's sub-parameters are skipped below, never read as SGR codes.
                    i += used
                }
                39 -> st = st.copy(fg = Colors.DEFAULT)
                in 40..47 -> st = st.copy(bg = Colors.palette(v - 40))
                49 -> st = st.copy(bg = Colors.DEFAULT)
                53 -> st = st.copy(flags = st.flags or StyleFlags.OVERLINE)
                55 -> st = st.copy(flags = st.flags and StyleFlags.OVERLINE.inv())
                59 -> st = st.copy(underlineColor = Colors.DEFAULT)
                in 90..97 -> st = st.copy(fg = Colors.palette(v - 90 + 8))
                in 100..107 -> st = st.copy(bg = Colors.palette(v - 100 + 8))
            }
            i += 1 + subs
        }
        cursor.pen = styles.intern(st)
    }

    /** Parses 38/48/58 color arguments. Returns the color and how many extra params were used. */
    private fun extendedColor(p: VtParser.CsiParams, i: Int, subs: Int): Pair<Int?, Int> {
        if (subs > 0) {
            // Colon form: 38:5:n or 38:2:[cs]:r:g:b
            return when (p.get(i + 1, -1)) {
                5 -> Pair(if (subs >= 2) Colors.palette(p.get(i + 2, 0)) else null, 0)
                2 -> {
                    if (subs >= 5) Pair(Colors.rgb(p.get(i + 3, 0), p.get(i + 4, 0), p.get(i + 5, 0)), 0)
                    else if (subs == 4) Pair(Colors.rgb(p.get(i + 2, 0), p.get(i + 3, 0), p.get(i + 4, 0)), 0)
                    else Pair(null, 0)
                }
                else -> Pair(null, 0)
            }
        }
        return when (p.get(i + 1, -1)) {
            5 -> if (i + 2 < p.count) Pair(Colors.palette(p.get(i + 2, 0)), 2) else Pair(null, p.count - i - 1)
            2 -> if (i + 4 < p.count) Pair(Colors.rgb(p.get(i + 2, 0), p.get(i + 3, 0), p.get(i + 4, 0)), 4) else Pair(null, p.count - i - 1)
            else -> Pair(null, if (i + 1 < p.count) 1 else 0)
        }
    }

    // ---------------------------------------------------------------- ESC

    override fun esc(intermediates: Int, final: Int) {
        if (intermediates == 0) {
            when (final.toChar()) {
                '7' -> saveCursor()
                '8' -> restoreCursor()
                'D' -> index()
                'E' -> { index(); carriageReturn() }
                'H' -> if (cursor.x < tabs.size) tabs[cursor.x] = true
                'M' -> reverseIndex()
                'N' -> cursor.charset.singleShift = 2
                'O' -> cursor.charset.singleShift = 3
                'c' -> fullReset()
                'n' -> cursor.charset.gl = 2
                'o' -> cursor.charset.gl = 3
                '~' -> cursor.charset.gr = 1
                '}' -> cursor.charset.gr = 2
                '|' -> cursor.charset.gr = 3
                'V' -> cursor.protected = true
                'W' -> cursor.protected = false
                '=' -> setMode(Mode.KEYPAD_KEYS, true)
                '>' -> setMode(Mode.KEYPAD_KEYS, false)
            }
            return
        }
        val i = intermediates and 0xFF
        when (i.toChar()) {
            '#' -> if (final == '8'.code) decaln()
            '(', ')', '*', '+' -> {
                val slot = i - '('.code
                cursor.charset.g[slot] = when (final.toChar()) {
                    '0' -> CharsetState.DEC_SPECIAL
                    'A' -> CharsetState.BRITISH
                    else -> CharsetState.ASCII
                }
            }
            '-', '.', '/' -> {
                val slot = i - ','.code
                cursor.charset.g[slot.coerceIn(1, 3)] = if (final == 'A'.code) CharsetState.BRITISH else CharsetState.ASCII
            }
        }
    }

    private fun decaln() {
        scrollTop = 0; scrollBottom = rows - 1; scrollLeft = 0; scrollRight = cols - 1
        setMode(Mode.ORIGIN, false)
        for (y in 0 until rows) {
            val r = screen.active(y)
            r.clear(0)
            r.cp.fill('E'.code)
        }
        cursor.x = 0; cursor.y = 0; cursor.pendingWrap = false
    }

    // ---------------------------------------------------------------- OSC

    override fun osc(data: ByteArray, len: Int) {
        val s = String(data, 0, len, Charsets.UTF_8)
        val semi = s.indexOf(';')
        val cmd = (if (semi < 0) s else s.substring(0, semi)).toIntOrNull() ?: return
        val arg = if (semi < 0) "" else s.substring(semi + 1)
        when (cmd) {
            0, 2 -> setTitle(arg)
            4 -> {
                val parts = arg.split(';')
                var k = 0
                while (k + 1 < parts.size) {
                    val idx = parts[k].toIntOrNull()
                    val col = parseColorSpec(parts[k + 1])
                    if (idx != null && idx in 0..255 && col >= 0) palette[idx] = col
                    k += 2
                }
            }
            104 -> {
                if (arg.isEmpty()) palette.fill(-1)
                else arg.split(';').forEach { it.toIntOrNull()?.let { i -> if (i in 0..255) palette[i] = -1 } }
            }
            7 -> { pwd = arg; listener?.onPwdChanged(arg) }
            8 -> {
                val semi2 = arg.indexOf(';')
                if (semi2 < 0) return
                val params = arg.substring(0, semi2)
                val uri = arg.substring(semi2 + 1)
                if (uri.isEmpty()) {
                    cursor.hyperlink = 0
                } else {
                    val id = params.split(':').firstOrNull { it.startsWith("id=") }?.substring(3)
                    cursor.hyperlink = links.add(Hyperlink(id, uri))
                }
            }
            10, 11, 12 -> {
                var which = cmd
                for (spec in arg.split(';')) {
                    val c = parseColorSpec(spec)
                    if (c >= 0) when (which) {
                        10 -> fgOverride = c
                        11 -> bgOverride = c
                        12 -> cursorColorOverride = c
                    }
                    which++
                    if (which > 12) break
                }
            }
            110 -> fgOverride = -1
            111 -> bgOverride = -1
            112 -> cursorColorOverride = -1
            133 -> semanticPrompt(arg)
        }
    }

    private fun setTitle(t: String) {
        title = t
        listener?.onTitleChanged(t)
    }

    private fun semanticPrompt(arg: String) {
        val parts = arg.split(';')
        val action = parts.firstOrNull() ?: return
        val opts = parts.drop(1)
        fun opt(key: String): String? = opts.firstOrNull { it.startsWith("$key=") }?.substring(key.length + 1)
        val kind = opt("k")
        when (action) {
            "A", "N" -> {
                freshLine()
                setPromptContent(kind)
            }
            "L" -> freshLine()
            "P" -> setPromptContent(kind)
            "B" -> { cursor.semanticContent = 1; clearEolSemantic = false }
            "I" -> { cursor.semanticContent = 1; clearEolSemantic = true }
            "C" -> {
                cursor.semanticContent = 0; clearEolSemantic = false
                val row = screen.active(cursor.y)
                if (row.semanticPrompt != 0 && cursor.x == 0) row.semanticPrompt = 0
            }
        }
    }

    private fun setPromptContent(kind: String?) {
        cursor.semanticContent = 2
        clearEolSemantic = false
        screen.active(cursor.y).semanticPrompt = if (kind == "c" || kind == "s") 2 else 1
    }

    private fun freshLine() {
        val left = if (cursor.x < scrollLeft) 0 else scrollLeft
        if (cursor.x == left && !cursor.pendingWrap) return
        carriageReturn()
        index()
    }

    override fun apc(data: ByteArray, len: Int, truncated: Boolean) {
        if (truncated || len < 2) return
        if (data[0] == 'G'.code.toByte()) {
            kitty.handleApc(data, len)
            version++
            return
        }
        // Only Rex's own messages are interesting; others are ignored.
        if (len >= 5 && data[0] == 'r'.code.toByte() && data[1] == 'e'.code.toByte() && data[2] == 'x'.code.toByte()) {
            listener?.onApc(String(data, 0, len, Charsets.UTF_8))
        }
    }

    // ---------------------------------------------------------------- resize

    fun resize(newCols: Int, newRows: Int) {
        if (newCols < 1 || newRows < 1) return
        synchronized(lock) {
            if (newCols == cols && newRows == rows) return
            setMode(Mode.SYNC_OUTPUT, false)
            if (newCols != cols) tabs = BooleanArray(newCols) { it % 8 == 0 && it != 0 }
            if (isMode(Mode.WRAPAROUND)) primary.resizeReflow(newCols, newRows) else primary.resizeNoReflow(newCols, newRows)
            alternate?.resizeNoReflow(newCols, newRows)
            cols = newCols
            rows = newRows
            scrollTop = 0; scrollBottom = rows - 1; scrollLeft = 0; scrollRight = cols - 1
            version++
        }
    }

    // ---------------------------------------------------------------- snapshot restore support

    /** Applies terminal-wide state decoded from a snapshot's TERMINAL record. */
    internal fun restoreBegin(
        newCols: Int, newRows: Int, region: IntArray, newModes: Long, newSaved: Long,
        tabStops: BooleanArray, newTitle: String, newPwd: String,
    ) {
        cols = newCols; rows = newRows
        primary.setDimensions(newCols, newRows)
        primary.clearAll()
        alternate = null
        screen = primary
        modes = newModes
        savedModes = newSaved
        scrollTop = region[0]; scrollBottom = region[1]; scrollLeft = region[2]; scrollRight = region[3]
        tabs = tabStops
        title = newTitle
        pwd = newPwd
        mouseTracking = when {
            isMode(Mode.MOUSE_ANY) -> MouseTracking.ANY
            isMode(Mode.MOUSE_BUTTON) -> MouseTracking.BUTTON
            isMode(Mode.MOUSE_NORMAL) -> MouseTracking.NORMAL
            isMode(Mode.MOUSE_X10) -> MouseTracking.X10
            else -> MouseTracking.NONE
        }
        parser.reset()
        kitty.clear()
        if (newTitle.isNotEmpty()) listener?.onTitleChanged(newTitle)
        if (newPwd.isNotEmpty()) listener?.onPwdChanged(newPwd)
    }

    internal fun setMouseTrackingFromSnapshot(m: MouseTracking) { mouseTracking = m }

    internal fun restoreScreen(alt: Boolean): Screen {
        if (!alt) return primary
        return alternate ?: Screen(cols, rows, 0).also { alternate = it }
    }

    internal fun restoreActivate(alt: Boolean) {
        screen = if (alt) restoreScreen(true) else primary
        version++
    }

    /** Feeds bytes from a snapshot's CONTINUATION record (an unfinished escape sequence). */
    internal fun restoreContinuation(bytes: ByteArray) {
        parser.feed(bytes)
    }

    // ---------------------------------------------------------------- text extraction

    /** Total lines: history plus the active area. */
    val totalLines: Int get() = screen.size

    fun line(i: Int): Row = screen.line(i)

    fun textOfRange(startLine: Int, startCol: Int, endLine: Int, endCol: Int): String {
        val sb = StringBuilder()
        synchronized(lock) {
            for (l in startLine..endLine) {
                if (l < 0 || l >= screen.size) continue
                val row = screen.line(l)
                val a = if (l == startLine) startCol else 0
                val b = if (l == endLine) endCol else row.cols - 1
                val lineStart = sb.length
                for (x in a..minOf(b, row.cols - 1)) {
                    if (row.cp[x] == 0 && row.attr[x] != CellAttr.SPACER_TAIL) sb.append(' ') else row.cellText(x, sb)
                }
                // Trim trailing blanks of each line.
                var e = sb.length
                while (e > lineStart && sb[e - 1] == ' ') e--
                sb.setLength(e)
                if (l != endLine && !row.wrap) sb.append('\n')
            }
        }
        return sb.toString()
    }

    companion object {
        /** Parses "rgb:r/g/b", "#rgb", "#rrggbb" etc. Returns 0xRRGGBB or -1. */
        fun parseColorSpec(spec: String): Int {
            val s = spec.trim()
            if (s.startsWith("rgb:", ignoreCase = true)) {
                val parts = s.substring(4).split('/')
                if (parts.size != 3) return -1
                var out = 0
                for (p in parts) {
                    if (p.isEmpty() || p.length > 4) return -1
                    val v = p.toIntOrNull(16) ?: return -1
                    val max = (1 shl (4 * p.length)) - 1
                    out = (out shl 8) or (v * 255 / max)
                }
                return out
            }
            if (s.startsWith("#")) {
                val h = s.substring(1)
                val n = h.length / 3
                if (h.length % 3 != 0 || n !in 1..4) return -1
                var out = 0
                for (k in 0 until 3) {
                    val v = h.substring(k * n, k * n + n).toIntOrNull(16) ?: return -1
                    val max = (1 shl (4 * n)) - 1
                    out = (out shl 8) or (v * 255 / max)
                }
                return out
            }
            return -1
        }
    }
}
