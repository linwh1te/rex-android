package com.tinycraft.rexandroid.terminal

/** Character set selection state (G0..G3, GL/GR and single shift). */
class CharsetState {
    /** 0 = ASCII, 1 = DEC special graphics, 2 = UK, 3 = ASCII (unused) */
    val g = IntArray(4)
    var gl = 0
    var gr = 2
    /** -1 none, otherwise the slot to use for the next character only. */
    var singleShift = -1

    fun copyFrom(o: CharsetState) {
        o.g.copyInto(g); gl = o.gl; gr = o.gr; singleShift = o.singleShift
    }

    fun reset() { g.fill(0); gl = 0; gr = 2; singleShift = -1 }

    companion object {
        const val ASCII = 0
        const val DEC_SPECIAL = 1
        const val BRITISH = 2

        private val decSpecial: IntArray = IntArray(128) { it }.also { t ->
            val map = "◆▒␉␌␍␊°±␤␋┘┐┌└┼⎺⎻─⎼⎽├┤┴┬│≤≥π≠£·"
            var i = 0
            for (c in 0x60..0x7E) t[c] = map[i++].code
            t[0x5F] = 0x20 // blank
        }

        fun map(set: Int, cp: Int): Int = when (set) {
            DEC_SPECIAL -> if (cp in 0x5F..0x7E) decSpecial[cp] else cp
            BRITISH -> if (cp == '#'.code) '£'.code else cp
            else -> cp
        }
    }
}

class Cursor {
    var x = 0
    var y = 0
    var pendingWrap = false
    var pen = 0            // style id
    var protected = false
    var hyperlink = 0      // hyperlink id
    /** 0 output, 1 input, 2 prompt */
    var semanticContent = 0
    val charset = CharsetState()
}

class SavedCursor(
    val x: Int,
    val y: Int,
    val pen: Int,
    val protected: Boolean,
    val pendingWrap: Boolean,
    val origin: Boolean,
    val charset: CharsetState,
)

/**
 * A screen: scrollback history plus the active area, kept in one ring of rows.
 * Row index 0 is the oldest history row; the last [rows] rows are the active area.
 */
class Screen(cols: Int, rows: Int, var maxHistory: Int) {
    var cols = cols
        private set
    var rows = rows
        private set

    private var ring: Array<Row?> = arrayOfNulls(maxOf(rows * 2, 64))
    private var head = 0
    var size = 0
        private set

    val cursor = Cursor()
    var saved: SavedCursor? = null
    val kittyFlags = IntArray(8)
    var kittyIndex = 0

    /** Bumped every time history rows are dropped or added at the top, so views can keep their place. */
    var historyShift = 0L
        private set

    init {
        for (i in 0 until rows) pushBottom(Row(cols))
    }

    val historySize: Int get() = size - rows

    fun line(i: Int): Row = ring[(head + i) % ring.size]!!

    /** Row of the active area, 0 = top of the screen. */
    fun active(y: Int): Row = line(size - rows + y)

    private fun ensureCapacity(n: Int) {
        if (n <= ring.size) return
        var cap = ring.size
        while (cap < n) cap *= 2
        val nr = arrayOfNulls<Row>(cap)
        for (i in 0 until size) nr[i] = line(i)
        ring = nr
        head = 0
    }

    fun pushBottom(row: Row) {
        ensureCapacity(size + 1)
        ring[(head + size) % ring.size] = row
        size++
    }

    private fun popTop(): Row {
        val r = ring[head]!!
        ring[head] = null
        head = (head + 1) % ring.size
        size--
        historyShift++
        return r
    }

    fun popBottom(): Row {
        val idx = (head + size - 1) % ring.size
        val r = ring[idx]!!
        ring[idx] = null
        size--
        return r
    }

    /** Inserts a row before all others (oldest history). Drops it if history is full. */
    fun pushTop(row: Row): Boolean {
        if (historySize >= maxHistory) return false
        ensureCapacity(size + 1)
        head = (head - 1 + ring.size) % ring.size
        ring[head] = row
        size++
        return true
    }

    private fun trimHistory() {
        while (historySize > maxHistory) popTop()
    }

    /**
     * Scrolls the whole active area up by one row. The top row moves into history
     * when [keepHistory] is set; the new bottom row is filled with [blankStyle].
     */
    fun scrollUpFull(keepHistory: Boolean, blankStyle: Int) {
        if (keepHistory && maxHistory > 0) {
            // The old top row of the active area becomes the newest history row.
            val row = Row(cols)
            if (blankStyle != 0) row.style.fill(blankStyle)
            pushBottom(row)
            trimHistory()
        } else {
            scrollRegionUp(0, rows - 1, 0, cols - 1, 1, blankStyle)
        }
    }

    private fun setLine(i: Int, row: Row) {
        ring[(head + i) % ring.size] = row
    }

    /** Inserts [row] at line index [at], shifting later lines down. */
    private fun insertLine(at: Int, row: Row) {
        ensureCapacity(size + 1)
        size++
        var i = size - 1
        while (i > at) { setLine(i, line(i - 1)); i-- }
        setLine(at, row)
    }

    /**
     * Scrolls active rows [0, bottom] up by one with the top row going into history,
     * leaving the rows below [bottom] in place (Ghostty keeps scrollback this way
     * even when a bottom margin is set).
     */
    fun scrollTopIntoHistory(bottom: Int, blankStyle: Int) {
        if (bottom >= rows - 1) { scrollUpFull(true, blankStyle); return }
        if (maxHistory == 0) { scrollRegionUp(0, bottom, 0, cols - 1, 1, blankStyle); return }
        val row = Row(cols)
        if (blankStyle != 0) row.style.fill(blankStyle)
        insertLine(size - rows + bottom + 1, row)
        trimHistory()
    }

    /** Scrolls rows [top, bottom] (inclusive, active coordinates) up by [n], within columns [left, right]. */
    fun scrollRegionUp(top: Int, bottom: Int, left: Int, right: Int, n: Int, blankStyle: Int) {
        if (n <= 0 || top > bottom) return
        val count = minOf(n, bottom - top + 1)
        if (left == 0 && right == cols - 1) {
            val base = size - rows
            val tmp = ArrayList<Row>(count)
            for (i in 0 until count) tmp.add(active(top + i))
            for (y in top..bottom - count) setLine(base + y, active(y + count))
            for (i in 0 until count) {
                val r = tmp[i]; r.clear(blankStyle)
                setLine(base + bottom - count + 1 + i, r)
            }
        } else {
            for (y in top..bottom) {
                val dst = active(y)
                val srcY = y + count
                if (srcY <= bottom) {
                    val src = active(srcY)
                    for (x in left..right) src.copyCell(x, dst, x)
                } else {
                    dst.clearCells(left, right + 1, blankStyle)
                }
            }
        }
    }

    fun scrollRegionDown(top: Int, bottom: Int, left: Int, right: Int, n: Int, blankStyle: Int) {
        if (n <= 0 || top > bottom) return
        val count = minOf(n, bottom - top + 1)
        if (left == 0 && right == cols - 1) {
            val base = size - rows
            val tmp = ArrayList<Row>(count)
            for (i in 0 until count) tmp.add(active(bottom - i))
            for (y in bottom downTo top + count) setLine(base + y, active(y - count))
            for (i in 0 until count) {
                val r = tmp[i]; r.clear(blankStyle)
                setLine(base + top + i, r)
            }
        } else {
            for (y in bottom downTo top) {
                val dst = active(y)
                val srcY = y - count
                if (srcY >= top) {
                    val src = active(srcY)
                    for (x in left..right) src.copyCell(x, dst, x)
                } else {
                    dst.clearCells(left, right + 1, blankStyle)
                }
            }
        }
    }

    fun clearHistory() {
        while (historySize > 0) popTop()
    }

    fun clearAll() {
        while (size > 0) popBottom()
        head = 0
        for (i in 0 until rows) pushBottom(Row(cols))
    }

    /** Replaces the whole content of the screen. Used when restoring a snapshot. */
    fun replaceContent(lines: List<Row>) {
        while (size > 0) popBottom()
        head = 0
        ring = arrayOfNulls(maxOf(lines.size + rows, 64))
        for (r in lines) pushBottom(r)
        while (size < rows) pushBottom(Row(cols))
        trimHistory()
    }

    fun setDimensions(newCols: Int, newRows: Int) {
        cols = newCols
        rows = newRows
    }

    /**
     * Resize without reflow: truncate or extend columns, and adjust rows the way
     * Ghostty does (trim blank rows below the cursor first, pull scrollback when
     * the cursor sits on the bottom row).
     */
    fun resizeNoReflow(newCols: Int, newRows: Int) {
        if (newCols != cols) {
            for (i in 0 until size) line(i).resize(newCols)
            cols = newCols
            if (cursor.x >= cols) cursor.x = cols - 1
        }
        if (newRows != rows) resizeRows(newRows)
    }

    fun resizeRows(newRows: Int) {
        if (newRows < rows) {
            var excess = rows - newRows
            // Trim trailing blank rows below the cursor.
            while (excess > 0 && rows - 1 > cursor.y && active(rows - 1).isBlank()) {
                popBottom(); rows--; excess--
            }
            if (excess > 0) {
                rows -= excess
                cursor.y = (cursor.y - excess).coerceAtLeast(0)
                trimHistory()
            }
        } else if (newRows > rows) {
            val grow = newRows - rows
            if (cursor.y == rows - 1) {
                val pull = minOf(grow, historySize)
                rows += pull
                cursor.y += pull
                for (i in 0 until grow - pull) pushBottom(Row(cols))
                rows += grow - pull
            } else {
                for (i in 0 until grow) pushBottom(Row(cols))
                rows += grow
            }
        }
        if (cursor.y >= rows) cursor.y = rows - 1
    }

    /** Resize with reflow of soft-wrapped lines (primary screen). */
    fun resizeReflow(newCols: Int, newRows: Int) {
        if (newCols == cols) { resizeRows(newRows); return }
        // Gather logical lines, remembering where the cursor sits inside them.
        val cursorLine = size - rows + cursor.y
        val logical = ArrayList<ArrayList<Row>>()
        var cur = ArrayList<Row>()
        var cursorLogical = -1
        var cursorOffset = 0
        var offsetInLogical = 0
        // Trim trailing blank rows of the active area below the cursor; they are re-added.
        var last = size - 1
        while (last > cursorLine && line(last).isBlank()) last--
        for (i in 0..last) {
            val r = line(i)
            if (i == cursorLine) {
                cursorLogical = logical.size
                cursorOffset = offsetInLogical + minOf(cursor.x, r.cols - 1).coerceAtLeast(0)
            }
            cur.add(r)
            offsetInLogical += r.cols
            if (!r.wrap) {
                logical.add(cur); cur = ArrayList(); offsetInLogical = 0
            }
        }
        if (cur.isNotEmpty()) logical.add(cur)

        val out = ArrayList<Row>()
        var newCursorRow = -1
        var newCursorCol = 0
        for ((li, parts) in logical.withIndex()) {
            // Flatten cells of the logical line.
            var total = 0
            for (p in parts) total += p.cols
            var len = 0
            run {
                var off = 0
                for (p in parts) {
                    val cl = p.contentLength()
                    if (cl > 0) len = off + cl
                    off += p.cols
                }
            }
            if (li == cursorLogical) len = maxOf(len, cursorOffset + 1)
            val prompt = parts[0].semanticPrompt
            var row = Row(newCols)
            row.semanticPrompt = prompt
            var col = 0
            var src = 0
            fun newRow() {
                row.wrap = true
                out.add(row)
                row = Row(newCols); row.wrapContinuation = true
                if (prompt != 0) row.semanticPrompt = 2
                col = 0
            }
            var pi = 0
            var pc = 0
            while (src < len) {
                val p = parts[pi]
                val a = p.attr[pc]
                if (a == CellAttr.SPACER_HEAD) {
                    // Old wrap padding for a wide char; drop it.
                } else if (a == CellAttr.SPACER_TAIL) {
                    // Written together with its wide head.
                } else {
                    val wide = a == CellAttr.WIDE
                    val need = if (wide) 2 else 1
                    if (col + need > newCols) {
                        if (wide && col < newCols) row.attr[col] = CellAttr.SPACER_HEAD
                        newRow()
                    }
                    if (li == cursorLogical && src == cursorOffset) {
                        newCursorRow = out.size; newCursorCol = col
                    }
                    if (need <= newCols) {
                        p.copyCell(pc, row, col)
                        if (wide) {
                            row.cp[col + 1] = 0; row.attr[col + 1] = CellAttr.SPACER_TAIL; row.style[col + 1] = p.style[pc]
                        }
                        col += need
                    }
                }
                if (li == cursorLogical && src == cursorOffset && newCursorRow < 0) {
                    newCursorRow = out.size; newCursorCol = (col - 1).coerceAtLeast(0)
                }
                src++; pc++
                if (pc >= p.cols) { pi++; pc = 0 }
                if (pi >= parts.size) break
            }
            if (li == cursorLogical && newCursorRow < 0) {
                newCursorRow = out.size; newCursorCol = col.coerceAtMost(newCols - 1)
            }
            out.add(row)
        }
        // Rebuild screen.
        cols = newCols
        rows = newRows
        while (size > 0) popBottom()
        head = 0
        ring = arrayOfNulls(maxOf(out.size + newRows, 64))
        for (r in out) pushBottom(r)
        while (size < newRows) pushBottom(Row(newCols))
        // Keep the cursor row in view: if it ends above the active area, pad below.
        var cy = if (newCursorRow < 0) cursor.y.coerceAtMost(newRows - 1) else newCursorRow - (size - newRows)
        if (cy < 0) {
            // Content got shorter than the screen above the cursor: keep the cursor's
            // row at the top of the active area by padding blank rows below.
            val pad = -cy
            for (i in 0 until pad) pushBottom(Row(newCols))
            cy = 0
        }
        trimHistory()
        cursor.y = cy.coerceIn(0, newRows - 1)
        cursor.x = newCursorCol.coerceIn(0, newCols - 1)
        cursor.pendingWrap = false
    }
}
