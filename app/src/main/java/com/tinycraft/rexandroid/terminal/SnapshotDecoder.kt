package com.tinycraft.rexandroid.terminal

/** CRC-32C (Castagnoli), as used by snapshot records. */
object Crc32c {
    private val table = IntArray(256).also { t ->
        for (i in 0 until 256) {
            var c = i
            repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0x82F63B78.toInt() else c ushr 1 }
            t[i] = c
        }
    }

    fun update(crc: Int, data: ByteArray, off: Int, len: Int): Int {
        var c = crc.inv()
        for (i in off until off + len) c = table[(c xor data[i].toInt()) and 0xFF] xor (c ushr 8)
        return c.inv()
    }
}

class SnapshotException(msg: String) : Exception(msg)

/**
 * Incremental decoder for Ghostty's binary terminal snapshot (format version 1,
 * magic "GHOSTSNP"), restoring straight into a [Terminal].
 *
 * Feed it the start of a terminal data stream. Once the FINISH record has been
 * read, [feed] returns the bytes that followed it, which are ordinary terminal
 * output for the VT parser.
 */
class SnapshotDecoder(private val term: Terminal) {
    private var buf = ByteArray(64 * 1024)
    private var len = 0
    private var pos = 0
    private var envelopeRead = false

    var finished = false; private set
    var ready = false; private set

    // Decoding state.
    private var screenCount = 0
    private var activeAlt = false
    private var pageTarget: Screen? = null
    private var pagesLeft = 0
    private var pageIsHistory = false
    private val screenRows = ArrayList<Row>()
    private var pendingScreen: PendingScreen? = null

    private class PendingKitty(
        val id: Int,
        val width: Int,
        val height: Int,
        val format: Int,
        val compression: Int,
        val dataLen: Int,
        var cols: Int = 0,
        var rows: Int = 0,
        var data: ByteArray? = null,
        var written: Int = 0,
    )
    private val pendingKitty = HashMap<Long, PendingKitty>()

    private class PendingScreen(val screen: Screen, val alt: Boolean, val cursorY: Int)

    /**
     * Adds bytes. Returns null while the snapshot continues, or the bytes after
     * the snapshot (possibly empty) once it is complete.
     */
    fun feed(data: ByteArray, off: Int = 0, n: Int = data.size): ByteArray? {
        if (finished) return data.copyOfRange(off, off + n)
        append(data, off, n)
        synchronized(term.lock) {
            while (!finished) {
                if (!envelopeRead) {
                    if (len - pos < 10) break
                    val magic = String(buf, pos, 8, Charsets.ISO_8859_1)
                    if (magic != "GHOSTSNP") throw SnapshotException("not a snapshot (magic $magic)")
                    val version = u16(pos + 8)
                    if (version != 1) throw SnapshotException("unsupported snapshot version $version")
                    pos += 10
                    envelopeRead = true
                    continue
                }
                if (len - pos < 10) break
                val tag = u16(pos)
                val plen = u32(pos + 2)
                if (plen < 0 || plen > MAX_RECORD) throw SnapshotException("record too large: $plen")
                if (len - pos < 10 + plen) break
                val crc = u32(pos + 6)
                var calc = Crc32c.update(0, buf, pos, 6)
                calc = crcContinue(calc, pos + 10, plen)
                if (calc != crc) throw SnapshotException("record $tag failed its CRC check")
                val start = pos + 10
                pos += 10 + plen
                record(tag, start, plen)
            }
            term.touch()
        }
        compact()
        if (finished) {
            val rest = buf.copyOfRange(pos, len)
            buf = ByteArray(0); len = 0; pos = 0
            return rest
        }
        return null
    }

    private fun crcContinue(crcSoFar: Int, off: Int, n: Int): Int {
        // Ghostty's CRC covers tag+length then the payload, skipping the CRC field.
        return Crc32c.update(crcSoFar, buf, off, n)
    }

    private fun append(data: ByteArray, off: Int, n: Int) {
        if (len + n > buf.size) {
            var cap = buf.size
            while (cap < len + n) cap *= 2
            buf = buf.copyOf(cap)
        }
        System.arraycopy(data, off, buf, len, n)
        len += n
    }

    private fun compact() {
        if (pos == 0) return
        if (pos == len) { len = 0; pos = 0; if (buf.size > 1 shl 20) buf = ByteArray(64 * 1024); return }
        if (pos > buf.size / 2) {
            System.arraycopy(buf, pos, buf, 0, len - pos)
            len -= pos; pos = 0
        }
    }

    private fun u8(at: Int) = buf[at].toInt() and 0xFF
    private fun u16(at: Int) = u8(at) or (u8(at + 1) shl 8)
    private fun u32(at: Int) = u16(at) or (u16(at + 2) shl 16)
    private fun u64(at: Int): Long = (u32(at).toLong() and 0xFFFFFFFFL) or (u32(at + 4).toLong() shl 32)

    private fun record(tag: Int, start: Int, n: Int) {
        when (tag) {
            TAG_TERMINAL -> terminalRecord(Reader(start, n))
            TAG_SCREEN -> screenRecord(Reader(start, n))
            TAG_PAGE -> pageRecord(Reader(start, n))
            TAG_HISTORY -> historyRecord(Reader(start, n))
            TAG_READY -> { finishPendingScreen(); term.restoreActivate(activeAlt); ready = true }
            TAG_FINISH -> { finishPendingScreen(); term.restoreActivate(activeAlt); finished = true }
            TAG_CONTINUATION -> {
                finishPendingScreen()
                term.restoreActivate(activeAlt)
                if (n > 0) term.restoreContinuation(buf.copyOfRange(start, start + n))
            }
            TAG_KITTY_STATE -> runCatching { kittyStateRecord(Reader(start, n)) }
            TAG_KITTY_DATA -> runCatching { kittyDataRecord(Reader(start, n)) }
            else -> {} // Unknown records are skipped.
        }
    }

    private inner class Reader(var at: Int, n: Int) {
        val end = at + n
        fun need(k: Int) { if (at + k > end) throw SnapshotException("truncated record") }
        fun u8(): Int { need(1); return this@SnapshotDecoder.u8(at).also { at += 1 } }
        fun u16(): Int { need(2); return this@SnapshotDecoder.u16(at).also { at += 2 } }
        fun u32(): Int { need(4); return this@SnapshotDecoder.u32(at).also { at += 4 } }
        fun u64(): Long { need(8); return this@SnapshotDecoder.u64(at).also { at += 8 } }
        fun bytes(k: Int): ByteArray { need(k); return buf.copyOfRange(at, at + k).also { at += k } }
        fun string(k: Int): String { need(k); return String(buf, at, k, Charsets.UTF_8).also { at += k } }
        fun skip(k: Int) { need(k); at += k }
    }

    private fun color(r: Reader): Int {
        val kind = r.u8(); val a = r.u8(); val b = r.u8(); val c = r.u8()
        return when (kind) {
            1 -> Colors.palette(a)
            2 -> Colors.rgb(a, b, c)
            else -> Colors.DEFAULT
        }
    }

    private fun style(r: Reader): Style {
        val fg = color(r); val bg = color(r); val ul = color(r)
        val flags = r.u16() and 0x07FF
        r.u16()
        val underline = (flags shr 8) and 7
        return Style(fg, bg, ul, if (underline > 5) flags and StyleFlags.UNDERLINE_MASK.inv() else flags)
    }

    /** Reads a dynamic color; returns the override (0xRRGGBB) or -1. */
    private fun dynamicRgb(r: Reader): Int {
        r.u8(); r.u8(); r.u8(); r.u8()
        val present = r.u8(); val red = r.u8(); val g = r.u8(); val b = r.u8()
        return if (present == 1) (red shl 16) or (g shl 8) or b else -1
    }

    private fun charset(r: Reader, into: CharsetState) {
        val raw = r.u16()
        // Ghostty wire enum: 0=UTF-8, 1=ASCII, 2=British, 3=DEC special.
        // These are NOT our internal CharsetState constants. Mapping ASCII to
        // DEC turns live text after an attach (e.g. retry) into box drawing.
        for (i in 0 until 4) into.g[i] = when ((raw shr (i * 2)) and 3) {
            2 -> CharsetState.BRITISH
            3 -> CharsetState.DEC_SPECIAL
            else -> CharsetState.ASCII
        }
        into.gl = (raw shr 8) and 3
        into.gr = (raw shr 10) and 3
        val ss = (raw shr 12) and 7
        into.singleShift = if (ss in 1..4) ss - 1 else -1
    }

    private fun hyperlink(r: Reader): Hyperlink? {
        return when (r.u8()) {
            1 -> { r.u32(); val l = r.u32(); val uri = r.string(l); if (uri.isEmpty()) null else Hyperlink(null, uri) }
            2 -> {
                val li = r.u32(); val id = r.string(li)
                val lu = r.u32(); val uri = r.string(lu)
                if (uri.isEmpty()) null else Hyperlink(id, uri)
            }
            else -> null
        }
    }

    private fun terminalRecord(r: Reader) {
        val cols = r.u16().coerceAtLeast(1)
        val rows = r.u16().coerceAtLeast(1)
        r.u32(); r.u32() // pixel size
        val region = intArrayOf(r.u16(), r.u16(), r.u16(), r.u16())
        r.u8() // status display
        activeAlt = r.u16() == 1
        screenCount = r.u16()
        val prevCp = r.u32()
        val cursorIsDefault = r.u8() == 1
        val defStyle = r.u8()
        r.u8() // default blink
        r.u8() // shell redraw
        r.u8() // modify other keys 2
        val mouseEvent = r.u8()
        r.u8() // mouse format
        r.u8() // mouse shift capture
        r.u8() // mouse shape
        val password = r.u8() == 1
        val modes = r.u64()
        val saved = r.u64()
        r.u64() // defaults
        val bg = dynamicRgb(r)
        val fg = dynamicRgb(r)
        val cur = dynamicRgb(r)
        r.u64(); r.u64() // scrollback limits

        val tabBytes = (cols + 7) / 8
        val tabRaw = r.bytes(tabBytes)
        val tabs = BooleanArray(cols) { i -> (tabRaw[i / 8].toInt() and (1 shl (i % 8))) != 0 }

        r.skip(256 * 3) // original palette: the owner's theme; this client uses its own
        val mask = r.bytes(32)
        val overrides = IntArray(256) { -1 }
        for (i in 0 until 256) {
            if ((mask[i / 8].toInt() and (1 shl (i % 8))) != 0) {
                overrides[i] = (r.u8() shl 16) or (r.u8() shl 8) or r.u8()
            }
        }
        val pwd = r.string(r.u32())
        val title = r.string(r.u32())

        region[1] = region[1].coerceIn(region[0], rows - 1)
        region[3] = region[3].coerceIn(region[2], cols - 1)
        term.restoreBegin(cols, rows, region, modes, saved, tabs, title, pwd)
        overrides.copyInto(term.palette)
        term.fgOverride = fg; term.bgOverride = bg; term.cursorColorOverride = cur
        term.previousCodepoint = if (prevCp == -1) -1 else prevCp
        term.cursorIsDefault = cursorIsDefault
        term.passwordInput = password
        term.setMouseTrackingFromSnapshot(
            when (mouseEvent) {
                1 -> MouseTracking.X10; 2 -> MouseTracking.NORMAL; 3 -> MouseTracking.BUTTON; 4 -> MouseTracking.ANY
                else -> MouseTracking.NONE
            },
        )
        term.cursorShape = shape(defStyle)
        term.cursorBlink = term.isMode(Mode.CURSOR_BLINKING)
    }

    private fun shape(v: Int) = when (v) {
        0 -> CursorShape.BAR; 2 -> CursorShape.UNDERLINE; 3 -> CursorShape.BLOCK_HOLLOW; else -> CursorShape.BLOCK
    }

    private fun screenRecord(r: Reader) {
        finishPendingScreen()
        val alt = r.u16() == 1
        val pageCount = r.u16()
        r.u64() // history rows (advisory)
        val cx = r.u16()
        val cy = r.u16()
        val cstyle = r.u8()
        val cflags = r.u8()
        val pen = style(r)
        r.u32() // implicit hyperlink id counter
        val screen = term.restoreScreen(alt)
        val c = screen.cursor
        charset(r, c.charset)
        r.u8() // protected mode
        screen.kittyIndex = r.u8() and 7
        for (i in 0 until 8) screen.kittyFlags[i] = r.u8() and 0x1F
        r.u8(); r.u8() // semantic click
        val savedPresent = r.u8() == 1
        if (savedPresent) {
            val sx = r.u16(); val sy = r.u16()
            val spen = style(r)
            val sflags = r.u8()
            val cs = CharsetState()
            charset(r, cs)
            screen.saved = SavedCursor(
                sx, sy, term.styles.intern(spen),
                protected = sflags and 1 != 0, pendingWrap = sflags and 2 != 0, origin = sflags and 4 != 0, charset = cs,
            )
        } else {
            screen.saved = null
        }
        val link = hyperlink(r)

        c.x = cx.coerceIn(0, term.cols - 1)
        c.y = cy.coerceIn(0, term.rows - 1)
        c.pendingWrap = cflags and 1 != 0
        c.protected = cflags and 2 != 0
        c.semanticContent = when ((cflags shr 2) and 3) { 1 -> 1; 2 -> 2; else -> 0 }
        c.pen = term.styles.intern(pen)
        c.hyperlink = if (link != null) term.links.add(link) else 0
        if (alt == activeAlt) term.cursorShape = shape(cstyle)

        pageTarget = screen
        pagesLeft = pageCount
        pageIsHistory = false
        screenRows.clear()
        pendingScreen = PendingScreen(screen, alt, c.y)
        if (pageCount == 0) finishPendingScreen()
    }

    private fun finishPendingScreen() {
        val p = pendingScreen ?: return
        pendingScreen = null
        p.screen.setDimensions(term.cols, term.rows)
        p.screen.replaceContent(ArrayList(screenRows))
        screenRows.clear()
    }

    private fun historyRecord(r: Reader) {
        finishPendingScreen()
        val alt = r.u16() == 1
        pagesLeft = r.u32()
        pageTarget = term.restoreScreen(alt)
        pageIsHistory = true
    }

    private fun pageRecord(r: Reader) {
        val target = pageTarget
        val pageCols = r.u16()
        val pageRows = r.u16()
        val styleCount = r.u16()
        val linkCount = r.u16()
        r.u16(); r.u16(); r.u32(); r.u32() // capacity hints

        val styleMap = HashMap<Int, Int>()
        repeat(styleCount) {
            val id = r.u16()
            styleMap[id] = term.styles.intern(style(r))
        }
        val linkMap = HashMap<Int, Int>()
        repeat(linkCount) {
            val id = r.u16()
            val l = hyperlink(r)
            if (l != null) linkMap[id] = term.links.add(l)
        }
        val cols = term.cols
        val rows = ArrayList<Row>(pageRows)
        val kind1 = ArrayList<Long>() // (row << 16 | col) of cells that expect a grapheme suffix
        for (y in 0 until pageRows) {
            val flags = r.u8()
            val count = r.u16()
            val width = (flags shr 4) and 3
            val row = Row(cols)
            row.wrap = flags and 1 != 0
            row.wrapContinuation = flags and 2 != 0
            row.semanticPrompt = when ((flags shr 2) and 3) { 1 -> 1; 2 -> 2; else -> 0 }
            if (count > pageCols) throw SnapshotException("row has more cells than columns")
            for (x in 0 until count) {
                var lo: Int
                var hi = 0
                when (width) {
                    0 -> lo = r.u8() shl 2
                    1 -> lo = r.u16() shl 2
                    2 -> lo = r.u32()
                    else -> { lo = r.u32(); hi = r.u32() }
                }
                if (x >= cols) continue
                val kind = lo and 3
                val content = (lo ushr 2) and 0xFFFFFF
                val sid = (lo ushr 26) or ((hi and 0x3FF) shl 6)
                val wk = (hi ushr 10) and 3
                val prot = (hi ushr 12) and 1
                val lid = hi ushr 16
                when (kind) {
                    0, 1 -> {
                        row.cp[x] = if (content > 0x10FFFF || content in 0xD800..0xDFFF) 0xFFFD else content
                        row.style[x] = if (sid == 0) 0 else styleMap[sid] ?: 0
                        if (kind == 1 && content != 0) kind1.add((y.toLong() shl 16) or x.toLong())
                    }
                    2 -> row.style[x] = term.styles.intern(Style(bg = Colors.palette(content and 0xFF)))
                    3 -> row.style[x] = term.styles.intern(
                        Style(bg = Colors.rgb(content and 0xFF, (content shr 8) and 0xFF, (content shr 16) and 0xFF)),
                    )
                }
                row.attr[x] = when (wk) {
                    1 -> CellAttr.WIDE
                    2 -> CellAttr.SPACER_TAIL
                    3 -> CellAttr.SPACER_HEAD
                    else -> if (prot == 1) CellAttr.PROTECTED else 0
                }
                if (lid != 0) linkMap[lid]?.let { row.setLink(x, it) }
            }
            // A wide character in the last encoded cell may have an implicit spacer tail.
            if (count in 1 until cols && row.attr[count - 1] == CellAttr.WIDE) {
                row.attr[count] = CellAttr.SPACER_TAIL
                row.style[count] = row.style[count - 1]
            }
            rows.add(row)
        }
        val entries = r.u32()
        repeat(entries) {
            val gy = r.u16(); val gx = r.u16(); val n = r.u16()
            val cps = IntArray(n) { r.u32() }
            if (gy < rows.size && gx < cols) {
                val row = rows[gy]
                if (row.cp[gx] != 0 && row.grapheme(gx) == null) {
                    val valid = cps.filter { it in 1..0x10FFFF && it !in 0xD800..0xDFFF }.toIntArray()
                    if (valid.isNotEmpty()) row.setGrapheme(gx, valid)
                }
            }
        }

        if (target == null) return
        if (pageIsHistory) {
            // History pages come newest first; each page's rows are oldest first.
            for (i in rows.indices.reversed()) if (!target.pushTop(rows[i])) break
        } else {
            screenRows.addAll(rows)
        }
        pagesLeft--
        if (!pageIsHistory && pagesLeft <= 0) finishPendingScreen()
    }

    private fun kittyStateRecord(r: Reader) {
        val alt = r.u16()
        r.u32() // total limit
        r.u32() // next image id
        val imageCount = r.u32()
        val placementCount = r.u32()
        r.u8() // flags
        repeat(imageCount) {
            val id = r.u32()
            r.u32() // number
            val width = r.u32()
            val height = r.u32()
            val format = r.u8()
            val compression = r.u8()
            val dataLen = r.u32()
            r.u32() // transmit time
            r.u8() // implicit
            val key = (alt.toLong() shl 32) or (id.toLong() and 0xFFFFFFFFL)
            pendingKitty[key] = PendingKitty(id, width, height, format, compression, dataLen)
        }
        repeat(placementCount) {
            val imageId = r.u32()
            val hasPid = r.u8()
            if (hasPid != 0) r.u32()
            val locTag = r.u8()
            if (locTag == 0) r.skip(6)
            r.u32(); r.u32(); r.u32(); r.u32(); r.u32(); r.u32()
            val cols = r.u32()
            val rows = r.u32()
            r.u32() // z
            if (locTag == 1 && cols > 0 && rows > 0) {
                val key = (alt.toLong() shl 32) or (imageId.toLong() and 0xFFFFFFFFL)
                pendingKitty[key]?.let { if (it.cols == 0) { it.cols = cols; it.rows = rows } }
            }
        }
    }

    private fun kittyDataRecord(r: Reader) {
        val alt = r.u16()
        val imageId = r.u32()
        r.u32() // chunk
        val chunkLen = r.u32()
        val offset = r.u32()
        val chunk = r.bytes(chunkLen)
        val key = (alt.toLong() shl 32) or (imageId.toLong() and 0xFFFFFFFFL)
        val pk = pendingKitty[key] ?: return
        if (pk.dataLen <= 0 || pk.dataLen > (32 shl 20)) return
        val buf = pk.data ?: ByteArray(pk.dataLen).also { pk.data = it }
        val copyLen = minOf(chunk.size, buf.size - offset)
        if (offset < 0 || copyLen <= 0) return
        System.arraycopy(chunk, 0, buf, offset, copyLen)
        pk.written = maxOf(pk.written, offset + copyLen)
        if (pk.written >= pk.dataLen && alt == (if (activeAlt) 1 else 0)) {
            term.kitty.addSnapshotImage(pk.id, pk.width, pk.height, pk.format, pk.compression, buf, pk.cols, pk.rows)
            pendingKitty.remove(key)
        }
    }

    companion object {
        const val TAG_TERMINAL = 1
        const val TAG_SCREEN = 2
        const val TAG_PAGE = 3
        const val TAG_HISTORY = 4
        const val TAG_READY = 5
        const val TAG_FINISH = 6
        const val TAG_CONTINUATION = 7
        const val TAG_KITTY_STATE = 8
        const val TAG_KITTY_DATA = 9
        const val MAX_RECORD = 256 shl 20
    }
}
