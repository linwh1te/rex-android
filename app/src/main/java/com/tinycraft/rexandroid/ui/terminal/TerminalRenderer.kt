package com.tinycraft.rexandroid.ui.terminal

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.fonts.FontFamily
import com.tinycraft.rexandroid.terminal.CellAttr
import com.tinycraft.rexandroid.terminal.Colors
import com.tinycraft.rexandroid.terminal.CursorShape
import com.tinycraft.rexandroid.terminal.KittyGraphics
import com.tinycraft.rexandroid.terminal.Mode
import com.tinycraft.rexandroid.terminal.Style
import com.tinycraft.rexandroid.terminal.StyleFlags
import com.tinycraft.rexandroid.terminal.Terminal
import com.tinycraft.rexandroid.ui.theme.TerminalTheme
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** The four faces of the terminal font, each falling back to Nerd Font / Noto symbols and then the system. */
class TerminalFonts private constructor(val regular: Typeface, val bold: Typeface, val italic: Typeface, val boldItalic: Typeface) {
    fun face(bold: Boolean, italic: Boolean) = when {
        bold && italic -> boldItalic
        bold -> this.bold
        italic -> this.italic
        else -> regular
    }

    companion object {
        @Volatile private var cache: Pair<String, TerminalFonts>? = null

        fun load(context: Context, family: String): TerminalFonts {
            cache?.let { if (it.first == family) return it.second }
            val fonts = try {
                when (family) {
                    "system" -> system()
                    "jetbrains" -> bundled(context, "JetBrainsMonoNL")
                    else -> bundled(context, "RecMonoSmCasualNerdFontMono")
                }
            } catch (_: Exception) {
                runCatching { bundled(context, "JetBrainsMonoNL") }.getOrElse { system() }
            }
            cache = family to fonts
            return fonts
        }

        private fun system() = TerminalFonts(
            Typeface.MONOSPACE,
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD),
            Typeface.create(Typeface.MONOSPACE, Typeface.ITALIC),
            Typeface.create(Typeface.MONOSPACE, Typeface.BOLD_ITALIC),
        )

        private fun bundled(context: Context, prefix: String): TerminalFonts {
            val am = context.assets
            fun optionalFamily(file: String): FontFamily? = runCatching {
                FontFamily.Builder(Font.Builder(am, "fonts/$file").build()).build()
            }.getOrNull()
            val fallbacks = listOfNotNull(
                optionalFamily("SymbolsNerdFontMono-Regular.ttf"),
                optionalFamily("NotoSansSymbols.ttf"),
                optionalFamily("NotoSansSymbols2-Regular.otf"),
                optionalFamily("NotoSansMath-Regular.otf"),
            )
            fun face(suffix: String): Typeface {
                val main = FontFamily.Builder(Font.Builder(am, "fonts/$prefix-$suffix.ttf").build()).build()
                val builder = Typeface.CustomFallbackBuilder(main)
                for (fb in fallbacks) builder.addCustomFallback(fb)
                return builder.setSystemFallback("monospace").build()
            }
            return TerminalFonts(
                face("Regular"),
                face("Bold"),
                face("Italic"),
                face("BoldItalic"),
            )
        }
    }
}

/** A selection in absolute line coordinates (0 = oldest history line). */
data class Selection(val startLine: Int, val startCol: Int, val endLine: Int, val endCol: Int) {
    fun normalized(): Selection =
        if (startLine < endLine || (startLine == endLine && startCol <= endCol)) this
        else Selection(endLine, endCol, startLine, startCol)

    fun contains(line: Int, col: Int): Boolean {
        val n = normalized()
        if (line < n.startLine || line > n.endLine) return false
        if (line == n.startLine && col < n.startCol) return false
        if (line == n.endLine && col > n.endCol) return false
        return true
    }
}

/**
 * Draws a [Terminal] onto a canvas as a grid of cells.
 */
class TerminalRenderer(context: Context) {
    private val ctx = context.applicationContext
    var fonts: TerminalFonts = TerminalFonts.load(ctx, "recmono"); private set

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply { isLinearText = false }
    private val fillPaint = Paint()
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val bitmapPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val path = Path()
    private val rect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()
    private val sb = StringBuilder()
    private val chars = CharArray(4096)

    var cellWidth = 10f; private set
    var cellHeight = 20f; private set
    var baseline = 15f; private set
    private var underlineY = 17f
    private var strokeWidth = 1f
    var fontSizePx = 28f; private set

    fun configure(fontFamily: String, sizePx: Float) {
        fonts = TerminalFonts.load(ctx, fontFamily)
        fontSizePx = sizePx
        textPaint.typeface = fonts.regular
        textPaint.textSize = sizePx
        val fm = textPaint.fontMetrics
        cellWidth = textPaint.measureText("M")
        cellHeight = ceil(fm.descent - fm.ascent + fm.leading * 0f)
        baseline = -fm.ascent + (cellHeight - (fm.descent - fm.ascent)) / 2f
        strokeWidth = max(1f, sizePx / 14f)
        underlineY = min(cellHeight - strokeWidth, baseline + max(strokeWidth * 1.5f, fm.descent * 0.45f))
    }

    /** The advance of each char of [text] as [draw] paints the preedit, in unscaled pixels. */
    fun preeditAdvances(text: String): FloatArray {
        textPaint.typeface = fonts.regular
        textPaint.isFakeBoldText = false
        textPaint.textSkewX = 0f
        val out = FloatArray(text.length)
        textPaint.getTextWidths(text, out)
        return out
    }

    // ------------------------------------------------------------ colors

    private fun rgb(v: Int) = 0xFF000000.toInt() or (v and 0xFFFFFF)

    fun defaultFg(t: Terminal, theme: TerminalTheme): Int =
        if (t.fgOverride >= 0) rgb(t.fgOverride) else theme.foreground

    fun defaultBg(t: Terminal, theme: TerminalTheme): Int =
        if (t.bgOverride >= 0) rgb(t.bgOverride) else theme.background

    private fun paletteColor(t: Terminal, theme: TerminalTheme, i: Int): Int =
        if (t.palette[i] >= 0) rgb(t.palette[i]) else theme.palette[i]

    private fun resolve(t: Terminal, theme: TerminalTheme, c: Int, def: Int): Int = when {
        c == Colors.DEFAULT -> def
        Colors.isPalette(c) -> paletteColor(t, theme, Colors.index(c))
        else -> rgb(Colors.value(c))
    }

    // ------------------------------------------------------------ drawing

    class Viewport(
        /** Absolute index of the first line drawn. */
        val firstLine: Int,
        val rows: Int,
        val cols: Int,
    )

    fun draw(
        canvas: Canvas,
        t: Terminal,
        theme: TerminalTheme,
        vp: Viewport,
        selection: Selection?,
        showCursor: Boolean,
        cursorBlinkOn: Boolean,
        focused: Boolean,
        cursorOverride: CursorShape?,
        preedit: String?,
    ) {
        val reverse = t.isMode(Mode.REVERSE_COLORS)
        var dfg = defaultFg(t, theme)
        var dbg = defaultBg(t, theme)
        if (reverse) { val x = dfg; dfg = dbg; dbg = x }
        val styles = t.styles
        val total = t.totalLines
        val activeTop = total - t.rows
        val selBg = theme.selectionBackground
        val selFg = theme.selectionForeground

        for (y in 0 until vp.rows) {
            val lineIdx = vp.firstLine + y
            if (lineIdx < 0 || lineIdx >= total) continue
            val row = t.line(lineIdx)
            val top = y * cellHeight
            val n = min(row.cols, vp.cols)

            // Backgrounds, merged into runs of one color.
            var runStart = 0
            var runColor = 0
            var runHas = false
            for (x in 0..n) {
                var bg = 0
                var has = false
                if (x < n) {
                    val st = styles[row.style[x]]
                    val selected = selection != null && selection.contains(lineIdx, x)
                    if (selected) { bg = selBg; has = true }
                    else {
                        val inverse = st.has(StyleFlags.INVERSE)
                        if (inverse) { bg = resolve(t, theme, st.fg, dfg); has = true }
                        else if (st.bg != Colors.DEFAULT) { bg = resolve(t, theme, st.bg, dbg); has = true }
                    }
                }
                if (x == n || has != runHas || (has && bg != runColor)) {
                    if (runHas && x > runStart) {
                        fillPaint.color = runColor
                        canvas.drawRect(runStart * cellWidth, top, x * cellWidth, top + cellHeight, fillPaint)
                    }
                    runStart = x; runColor = bg; runHas = has
                }
            }

            // Text, in runs of one style and color.
            var x = 0
            while (x < n) {
                val cp = row.cp[x]
                val attr = row.attr[x]
                if (cp == 0 || cp == ' '.code || attr == CellAttr.SPACER_TAIL || attr == CellAttr.SPACER_HEAD) {
                    // Blank cells can still carry underline/strike decorations.
                    val st = styles[row.style[x]]
                    if (cp == ' '.code && st.flags and (StyleFlags.UNDERLINE_MASK or StyleFlags.STRIKE or StyleFlags.OVERLINE) != 0) {
                        decorate(canvas, t, theme, st, x, 1, top, fgFor(t, theme, st, dfg, dbg, selection, lineIdx, x, selFg))
                    }
                    x++
                    continue
                }
                if (cp == KittyGraphics.PLACEHOLDER) {
                    x = drawKittyRun(canvas, t, vp, y, row, x, n, top)
                    continue
                }
                val sid = row.style[x]
                val st = styles[sid]
                val selected = selection != null && selection.contains(lineIdx, x)
                val fg = fgFor(t, theme, st, dfg, dbg, selection, lineIdx, x, selFg)
                val wide = attr == CellAttr.WIDE
                val simple = !wide && cp in 0x20..0x7E && row.grapheme(x) == null
                if (simple) {
                    // Extend the run while cells are plain ASCII and share the style.
                    var end = x
                    var len = 0
                    while (end < n && len < chars.size - 2) {
                        val c = row.cp[end]
                        val a = row.attr[end]
                        if (row.style[end] != sid || (a != 0.toByte() && a != CellAttr.PROTECTED) || (c != 0 && c !in 0x20..0x7E) || row.grapheme(end) != null) break
                        if ((selection != null && selection.contains(lineIdx, end)) != selected) break
                        chars[len++] = if (c == 0) ' ' else c.toChar()
                        end++
                    }
                    if (!st.has(StyleFlags.INVISIBLE)) {
                        setTextPaint(st, fg)
                        canvas.drawText(chars, 0, len, x * cellWidth, top + baseline, textPaint)
                    }
                    decorate(canvas, t, theme, st, x, end - x, top, fg)
                    x = end
                } else {
                    val span = if (wide) 2 else 1
                    if (!st.has(StyleFlags.INVISIBLE)) {
                        if (!drawSpecial(canvas, cp, x, top, span, fg)) {
                            sb.setLength(0)
                            row.cellText(x, sb)
                            setTextPaint(st, fg)
                            val isNerdIcon = cp in 0xE000..0xF8FF || cp in 0xF0000..0x10FFFD
                            val nextBlank = !wide && x + 1 < n && (row.cp[x + 1] == 0 || row.cp[x + 1] == ' '.code) && row.attr[x + 1] == 0.toByte()
                            val avail = if (isNerdIcon && nextBlank) cellWidth * 2f else span * cellWidth
                            val w = textPaint.measureText(sb, 0, sb.length)
                            if (w > avail * 1.05f && w > 0) {
                                textPaint.textScaleX = avail / w
                                canvas.drawText(sb, 0, sb.length, x * cellWidth, top + baseline, textPaint)
                                textPaint.textScaleX = 1f
                            } else {
                                val off = if (w < span * cellWidth) (span * cellWidth - w) / 2f else 0f
                                canvas.drawText(sb, 0, sb.length, x * cellWidth + off, top + baseline, textPaint)
                            }
                        }
                    }
                    decorate(canvas, t, theme, st, x, span, top, fg)
                    x += span
                }
            }
        }

        // Cursor.
        val cur = t.cursor
        val cursorLine = activeTop + cur.y
        val cy = cursorLine - vp.firstLine
        if (showCursor && t.isMode(Mode.CURSOR_VISIBLE) && cy in 0 until vp.rows && cur.x < vp.cols) {
            val shape = cursorOverride ?: t.cursorShape
            val color = if (t.cursorColorOverride >= 0) rgb(t.cursorColorOverride) else theme.cursor
            val row = t.line(cursorLine)
            val wide = cur.x < row.cols && row.attr[cur.x] == CellAttr.WIDE
            val left = cur.x * cellWidth
            val top = cy * cellHeight
            val w = if (wide) cellWidth * 2 else cellWidth
            fillPaint.color = color
            linePaint.color = color
            linePaint.strokeWidth = strokeWidth
            when {
                !focused || shape == CursorShape.BLOCK_HOLLOW -> {
                    rect.set(left + strokeWidth / 2, top + strokeWidth / 2, left + w - strokeWidth / 2, top + cellHeight - strokeWidth / 2)
                    canvas.drawRect(rect, linePaint)
                }
                !cursorBlinkOn -> {}
                shape == CursorShape.BLOCK -> {
                    canvas.drawRect(left, top, left + w, top + cellHeight, fillPaint)
                    if (cur.x < row.cols && row.cp[cur.x] != 0 && preedit.isNullOrEmpty()) {
                        sb.setLength(0)
                        row.cellText(cur.x, sb)
                        val st = styles[row.style[cur.x]]
                        setTextPaint(st, theme.cursorText)
                        canvas.drawText(sb, 0, sb.length, left, top + baseline, textPaint)
                    }
                }
                shape == CursorShape.BAR -> canvas.drawRect(left, top, left + max(2f, strokeWidth * 2), top + cellHeight, fillPaint)
                shape == CursorShape.UNDERLINE -> canvas.drawRect(left, top + cellHeight - max(2f, strokeWidth * 2), left + w, top + cellHeight, fillPaint)
            }
            // Text being composed by an input method, drawn over the cursor.
            if (!preedit.isNullOrEmpty()) {
                textPaint.typeface = fonts.regular
                textPaint.isFakeBoldText = false
                textPaint.textSkewX = 0f
                val pw = textPaint.measureText(preedit)
                fillPaint.color = dbg
                canvas.drawRect(left, top, left + pw, top + cellHeight, fillPaint)
                textPaint.color = dfg
                canvas.drawText(preedit, left, top + baseline, textPaint)
                linePaint.color = theme.cursor
                canvas.drawLine(left, top + cellHeight - strokeWidth, left + pw, top + cellHeight - strokeWidth, linePaint)
            }
        }
    }

    private fun fgFor(t: Terminal, theme: TerminalTheme, st: Style, dfg: Int, dbg: Int, sel: Selection?, line: Int, col: Int, selFg: Int): Int {
        if (sel != null && sel.contains(line, col)) return selFg
        var fg = if (st.has(StyleFlags.INVERSE)) resolve(t, theme, st.bg, dbg) else resolve(t, theme, st.fg, dfg)
        if (st.has(StyleFlags.FAINT)) fg = (fg and 0x00FFFFFF) or (0x88 shl 24)
        return fg
    }

    private fun setTextPaint(st: Style, fg: Int) {
        val bold = st.has(StyleFlags.BOLD)
        val italic = st.has(StyleFlags.ITALIC)
        textPaint.typeface = fonts.face(bold, italic)
        textPaint.color = fg
    }

    private fun decorate(canvas: Canvas, t: Terminal, theme: TerminalTheme, st: Style, x: Int, span: Int, top: Float, fg: Int) {
        val ul = st.underline
        val strike = st.has(StyleFlags.STRIKE)
        val over = st.has(StyleFlags.OVERLINE)
        if (ul == 0 && !strike && !over) return
        val left = x * cellWidth
        val right = (x + span) * cellWidth
        linePaint.strokeWidth = strokeWidth
        linePaint.pathEffect = null
        if (ul != 0) {
            linePaint.color = if (st.underlineColor != Colors.DEFAULT) resolve(t, theme, st.underlineColor, fg) else fg
            val y = top + underlineY
            when (ul) {
                StyleFlags.UL_DOUBLE -> {
                    canvas.drawLine(left, y - strokeWidth, right, y - strokeWidth, linePaint)
                    canvas.drawLine(left, y + strokeWidth, right, y + strokeWidth, linePaint)
                }
                StyleFlags.UL_CURLY -> {
                    path.reset()
                    val amp = strokeWidth * 1.2f
                    val wl = cellWidth / 2f
                    var px = left
                    path.moveTo(px, y)
                    var up = true
                    while (px < right) {
                        val nx = min(px + wl, right)
                        path.quadTo((px + nx) / 2f, if (up) y - amp * 2 else y + amp * 2, nx, y)
                        px = nx; up = !up
                    }
                    canvas.drawPath(path, linePaint)
                }
                StyleFlags.UL_DOTTED -> {
                    linePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(strokeWidth, strokeWidth * 2), 0f)
                    canvas.drawLine(left, y, right, y, linePaint)
                    linePaint.pathEffect = null
                }
                StyleFlags.UL_DASHED -> {
                    linePaint.pathEffect = android.graphics.DashPathEffect(floatArrayOf(cellWidth / 2f, cellWidth / 4f), 0f)
                    canvas.drawLine(left, y, right, y, linePaint)
                    linePaint.pathEffect = null
                }
                else -> canvas.drawLine(left, y, right, y, linePaint)
            }
        }
        if (strike) {
            linePaint.color = fg
            val y = top + baseline - cellHeight * 0.28f
            canvas.drawLine(left, y, right, y, linePaint)
        }
        if (over) {
            linePaint.color = fg
            canvas.drawLine(left, top + strokeWidth / 2, right, top + strokeWidth / 2, linePaint)
        }
    }

    private fun drawKittyRun(
        canvas: Canvas,
        t: Terminal,
        vp: Viewport,
        y: Int,
        row: com.tinycraft.rexandroid.terminal.Row,
        startX: Int,
        n: Int,
        top: Float,
    ): Int {
        val extra0 = row.grapheme(startX)
        val imageId = KittyGraphics.imageId(t.styles[row.style[startX]].fg, extra0)
        val rowIdx = extra0?.getOrNull(0)?.let(KittyGraphics::diacriticIndex) ?: -1
        val colIdx0 = when {
            extra0 == null || extra0.isEmpty() -> -1
            extra0.size >= 2 -> KittyGraphics.diacriticIndex(extra0[1])
            else -> 0
        }
        var end = startX + 1
        while (end < n && row.cp[end] == KittyGraphics.PLACEHOLDER) {
            val ex = row.grapheme(end)
            val id = KittyGraphics.imageId(t.styles[row.style[end]].fg, ex)
            val r = ex?.getOrNull(0)?.let(KittyGraphics::diacriticIndex) ?: -1
            val c = when {
                ex == null || ex.isEmpty() -> -1
                ex.size >= 2 -> KittyGraphics.diacriticIndex(ex[1])
                else -> 0
            }
            if (id != imageId || r != rowIdx || (colIdx0 >= 0 && c != colIdx0 + (end - startX))) break
            end++
        }
        val img = if (imageId > 0) t.kitty.get(imageId) else null
        val bmp = img?.bitmap
        if (bmp != null && rowIdx >= 0 && colIdx0 >= 0) {
            val stripCols = end - startX
            val totalCols = if (img.cols > 0) img.cols else maxOf(colIdx0 + stripCols, 1)
            val totalRows = if (img.rows > 0) img.rows else maxOf(rowIdx + 1, countPlaceholderRows(t, vp, y, startX, imageId, rowIdx))
            val boxW = totalCols * cellWidth
            val boxH = totalRows * cellHeight
            val s = min(boxW / img.width.toFloat(), boxH / img.height.toFloat())
            val drawW = img.width * s
            val drawH = img.height * s
            val ox = (boxW - drawW) / 2f
            val oy = (boxH - drawH) / 2f
            val originX = (startX - colIdx0) * cellWidth
            val originY = top - rowIdx * cellHeight
            val imgLeft = originX + ox
            val imgTop = originY + oy
            val clipLeft = max(startX * cellWidth, imgLeft)
            val clipTop = max(top, imgTop)
            val clipRight = min(end * cellWidth, imgLeft + drawW)
            val clipBottom = min(top + cellHeight, imgTop + drawH)
            if (clipRight > clipLeft && clipBottom > clipTop && drawW > 0f && drawH > 0f) {
                val sx0 = ((clipLeft - imgLeft) / drawW * bmp.width).toInt().coerceIn(0, bmp.width)
                val sy0 = ((clipTop - imgTop) / drawH * bmp.height).toInt().coerceIn(0, bmp.height)
                val sx1 = ((clipRight - imgLeft) / drawW * bmp.width + 0.5f).toInt().coerceIn(sx0 + 1, bmp.width)
                val sy1 = ((clipBottom - imgTop) / drawH * bmp.height + 0.5f).toInt().coerceIn(sy0 + 1, bmp.height)
                srcRect.set(sx0, sy0, sx1, sy1)
                dstRect.set(clipLeft, clipTop, clipRight, clipBottom)
                canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
            }
        }
        return end
    }

    private fun countPlaceholderRows(t: Terminal, vp: Viewport, y: Int, x: Int, imageId: Int, rowIdx: Int): Int {
        var maxR = rowIdx
        val total = t.totalLines
        for (yy in y + 1 until vp.rows) {
            val li = vp.firstLine + yy
            if (li < 0 || li >= total) break
            val r = t.line(li)
            if (x >= r.cols || r.cp[x] != KittyGraphics.PLACEHOLDER) break
            val ex = r.grapheme(x)
            if (KittyGraphics.imageId(t.styles[r.style[x]].fg, ex) != imageId) break
            val ri = ex?.getOrNull(0)?.let(KittyGraphics::diacriticIndex) ?: break
            if (ri <= maxR) break
            maxR = ri
        }
        return maxR + 1
    }

    /**
     * Draws block elements, box-drawing lines, Braille spinners, and common terminal
     * UI symbols geometrically, so they stay crisp and half-width across fonts.
     */
    private fun drawSpecial(canvas: Canvas, cp: Int, x: Int, top: Float, span: Int, fg: Int): Boolean {
        val l = x * cellWidth
        val r = l + cellWidth * span
        val b = top + cellHeight
        val cx = (l + r) / 2f
        val cyy = top + cellHeight / 2f
        val light = max(1f, strokeWidth)

        when (cp) {
            0x23BF -> { // ⎿ Claude Code tool connector
                fillPaint.color = fg
                canvas.drawRect(cx - light / 2f, top, cx + light / 2f, cyy + light / 2f, fillPaint)
                canvas.drawRect(cx - light / 2f, cyy - light / 2f, r, cyy + light / 2f, fillPaint)
                return true
            }
            0x23FA -> { // ⏺ record / status dot
                fillPaint.color = fg
                val rad = min(cellWidth * 0.34f, cellHeight * 0.22f)
                canvas.drawCircle(cx, cyy, rad, fillPaint)
                return true
            }
            0x25CF -> { // ● filled circle
                fillPaint.color = fg
                val rad = min(cellWidth * 0.38f, cellHeight * 0.25f)
                canvas.drawCircle(cx, cyy, rad, fillPaint)
                return true
            }
            0x25CB -> { // ○ hollow circle
                linePaint.color = fg
                linePaint.strokeWidth = light
                linePaint.pathEffect = null
                val rad = min(cellWidth * 0.36f, cellHeight * 0.24f)
                canvas.drawCircle(cx, cyy, rad, linePaint)
                return true
            }
            0x25CE -> { // ◎ bullseye
                linePaint.color = fg
                linePaint.strokeWidth = light
                linePaint.pathEffect = null
                val outer = min(cellWidth * 0.38f, cellHeight * 0.25f)
                canvas.drawCircle(cx, cyy, outer, linePaint)
                fillPaint.color = fg
                canvas.drawCircle(cx, cyy, outer * 0.42f, fillPaint)
                return true
            }
            0x25D0 -> { // ◐ left-half circle
                linePaint.color = fg
                linePaint.strokeWidth = light
                linePaint.pathEffect = null
                val rad = min(cellWidth * 0.36f, cellHeight * 0.24f)
                canvas.drawCircle(cx, cyy, rad, linePaint)
                fillPaint.color = fg
                rect.set(cx - rad, cyy - rad, cx + rad, cyy + rad)
                canvas.drawArc(rect, 90f, 180f, true, fillPaint)
                return true
            }
        }

        if (cp in 0x2800..0x28FF) {
            val bits = cp - 0x2800
            fillPaint.color = fg
            val rad = max(1f, min(cellWidth * 0.11f, cellHeight * 0.055f))
            val dx = cellWidth * 0.22f
            val dy = cellHeight * 0.17f
            val y0 = top + cellHeight * 0.245f
            val x0 = cx - dx
            val x1 = cx + dx
            val rowsY = floatArrayOf(y0, y0 + dy, y0 + dy * 2f, y0 + dy * 3f)
            if (bits and 0x01 != 0) canvas.drawCircle(x0, rowsY[0], rad, fillPaint)
            if (bits and 0x02 != 0) canvas.drawCircle(x0, rowsY[1], rad, fillPaint)
            if (bits and 0x04 != 0) canvas.drawCircle(x0, rowsY[2], rad, fillPaint)
            if (bits and 0x40 != 0) canvas.drawCircle(x0, rowsY[3], rad, fillPaint)
            if (bits and 0x08 != 0) canvas.drawCircle(x1, rowsY[0], rad, fillPaint)
            if (bits and 0x10 != 0) canvas.drawCircle(x1, rowsY[1], rad, fillPaint)
            if (bits and 0x20 != 0) canvas.drawCircle(x1, rowsY[2], rad, fillPaint)
            if (bits and 0x80 != 0) canvas.drawCircle(x1, rowsY[3], rad, fillPaint)
            return true
        }

        if (cp !in 0x2500..0x259F) return false
        fillPaint.color = fg
        when (cp) {
            0x2588 -> { canvas.drawRect(l, top, r, b, fillPaint); return true }
            0x2580 -> { canvas.drawRect(l, top, r, cyy, fillPaint); return true }
            0x2584 -> { canvas.drawRect(l, cyy, r, b, fillPaint); return true }
            0x258C -> { canvas.drawRect(l, top, cx, b, fillPaint); return true }
            0x2590 -> { canvas.drawRect(cx, top, r, b, fillPaint); return true }
            in 0x2581..0x2587 -> { val h = cellHeight * (cp - 0x2580) / 8f; canvas.drawRect(l, b - h, r, b, fillPaint); return true }
            in 0x2589..0x258F -> { val w = (r - l) * (0x2590 - cp) / 8f; canvas.drawRect(l, top, l + w, b, fillPaint); return true }
            0x2591, 0x2592, 0x2593 -> {
                val a = when (cp) { 0x2591 -> 0x40; 0x2592 -> 0x80; else -> 0xC0 }
                fillPaint.color = (fg and 0x00FFFFFF) or (a shl 24)
                canvas.drawRect(l, top, r, b, fillPaint)
                return true
            }
            0x2594 -> { canvas.drawRect(l, top, r, top + cellHeight / 8f, fillPaint); return true }
            0x2595 -> { canvas.drawRect(r - cellWidth / 8f, top, r, b, fillPaint); return true }
            0x2571 -> {
                linePaint.color = fg; linePaint.strokeWidth = light; linePaint.pathEffect = null
                canvas.drawLine(r, top, l, b, linePaint)
                return true
            }
            0x2572 -> {
                linePaint.color = fg; linePaint.strokeWidth = light; linePaint.pathEffect = null
                canvas.drawLine(l, top, r, b, linePaint)
                return true
            }
            0x2573 -> {
                linePaint.color = fg; linePaint.strokeWidth = light; linePaint.pathEffect = null
                canvas.drawLine(l, top, r, b, linePaint)
                canvas.drawLine(r, top, l, b, linePaint)
                return true
            }
        }
        // Box drawing: 0=none, 1=light, 2=heavy, 3=double.
        val spec = BOX[cp] ?: return false
        val up = spec shr 6 and 3
        val right = spec shr 4 and 3
        val down = spec shr 2 and 3
        val left = spec and 3
        val heavy = light * 2f
        val gap = max(light * 1.4f, 1.5f)
        fun w(k: Int) = if (k == 2) heavy else light
        val hw = max(max(if (up == 3) light else w(up), if (down == 3) light else w(down)), 0f) / 2f
        val vw = max(max(if (left == 3) light else w(left), if (right == 3) light else w(right)), 0f) / 2f
        val hOff = if (up == 3 || down == 3) gap else hw
        val vOff = if (left == 3 || right == 3) gap else vw

        if (up == 3) {
            canvas.drawRect(cx - gap - light / 2f, top, cx - gap + light / 2f, cyy + if (left == 3) gap + light / 2f else vw, fillPaint)
            canvas.drawRect(cx + gap - light / 2f, top, cx + gap + light / 2f, cyy + if (right == 3) gap + light / 2f else vw, fillPaint)
        } else if (up != 0) {
            canvas.drawRect(cx - w(up) / 2f, top, cx + w(up) / 2f, cyy + vOff, fillPaint)
        }
        if (down == 3) {
            canvas.drawRect(cx - gap - light / 2f, cyy - if (left == 3) gap + light / 2f else vw, cx - gap + light / 2f, b, fillPaint)
            canvas.drawRect(cx + gap - light / 2f, cyy - if (right == 3) gap + light / 2f else vw, cx + gap + light / 2f, b, fillPaint)
        } else if (down != 0) {
            canvas.drawRect(cx - w(down) / 2f, cyy - vOff, cx + w(down) / 2f, b, fillPaint)
        }
        if (left == 3) {
            canvas.drawRect(l, cyy - gap - light / 2f, cx + if (up == 3) gap + light / 2f else hw, cyy - gap + light / 2f, fillPaint)
            canvas.drawRect(l, cyy + gap - light / 2f, cx + if (down == 3) gap + light / 2f else hw, cyy + gap + light / 2f, fillPaint)
        } else if (left != 0) {
            canvas.drawRect(l, cyy - w(left) / 2f, cx + hOff, cyy + w(left) / 2f, fillPaint)
        }
        if (right == 3) {
            canvas.drawRect(cx - if (up == 3) gap + light / 2f else hw, cyy - gap - light / 2f, r, cyy - gap + light / 2f, fillPaint)
            canvas.drawRect(cx - if (down == 3) gap + light / 2f else hw, cyy + gap - light / 2f, r, cyy + gap + light / 2f, fillPaint)
        } else if (right != 0) {
            canvas.drawRect(cx - hOff, cyy - w(right) / 2f, r, cyy + w(right) / 2f, fillPaint)
        }
        return true
    }

    companion object {
        /** up<<6 | right<<4 | down<<2 | left, each 0 none, 1 light, 2 heavy, 3 double. */
        private val BOX: Map<Int, Int> = run {
            fun s(u: Int, r: Int, d: Int, l: Int) = (u shl 6) or (r shl 4) or (d shl 2) or l
            mapOf(
                0x2500 to s(0, 1, 0, 1), 0x2501 to s(0, 2, 0, 2), 0x2502 to s(1, 0, 1, 0), 0x2503 to s(2, 0, 2, 0),
                0x2504 to s(0, 1, 0, 1), 0x2505 to s(0, 2, 0, 2), 0x2506 to s(1, 0, 1, 0), 0x2507 to s(2, 0, 2, 0),
                0x2508 to s(0, 1, 0, 1), 0x2509 to s(0, 2, 0, 2), 0x250A to s(1, 0, 1, 0), 0x250B to s(2, 0, 2, 0),
                0x250C to s(0, 1, 1, 0), 0x250D to s(0, 2, 1, 0), 0x250E to s(0, 1, 2, 0), 0x250F to s(0, 2, 2, 0),
                0x2510 to s(0, 0, 1, 1), 0x2511 to s(0, 0, 1, 2), 0x2512 to s(0, 0, 2, 1), 0x2513 to s(0, 0, 2, 2),
                0x2514 to s(1, 1, 0, 0), 0x2515 to s(1, 2, 0, 0), 0x2516 to s(2, 1, 0, 0), 0x2517 to s(2, 2, 0, 0),
                0x2518 to s(1, 0, 0, 1), 0x2519 to s(1, 0, 0, 2), 0x251A to s(2, 0, 0, 1), 0x251B to s(2, 0, 0, 2),
                0x251C to s(1, 1, 1, 0), 0x251D to s(1, 2, 1, 0), 0x2520 to s(2, 1, 2, 0), 0x2523 to s(2, 2, 2, 0),
                0x2524 to s(1, 0, 1, 1), 0x2525 to s(1, 0, 1, 2), 0x2528 to s(2, 0, 2, 1), 0x252B to s(2, 0, 2, 2),
                0x252C to s(0, 1, 1, 1), 0x252F to s(0, 2, 1, 2), 0x2530 to s(0, 1, 2, 1), 0x2533 to s(0, 2, 2, 2),
                0x2534 to s(1, 1, 0, 1), 0x2537 to s(1, 2, 0, 2), 0x2538 to s(2, 1, 0, 1), 0x253B to s(2, 2, 0, 2),
                0x253C to s(1, 1, 1, 1), 0x253F to s(1, 2, 1, 2), 0x2542 to s(2, 1, 2, 1), 0x254B to s(2, 2, 2, 2),
                0x254C to s(0, 1, 0, 1), 0x254D to s(0, 2, 0, 2), 0x254E to s(1, 0, 1, 0), 0x254F to s(2, 0, 2, 0),
                0x2550 to s(0, 3, 0, 3), 0x2551 to s(3, 0, 3, 0),
                0x2552 to s(0, 3, 1, 0), 0x2553 to s(0, 1, 3, 0), 0x2554 to s(0, 3, 3, 0),
                0x2555 to s(0, 0, 1, 3), 0x2556 to s(0, 0, 3, 1), 0x2557 to s(0, 0, 3, 3),
                0x2558 to s(1, 3, 0, 0), 0x2559 to s(3, 1, 0, 0), 0x255A to s(3, 3, 0, 0),
                0x255B to s(1, 0, 0, 3), 0x255C to s(3, 0, 0, 1), 0x255D to s(3, 0, 0, 3),
                0x255E to s(1, 3, 1, 0), 0x255F to s(3, 1, 3, 0), 0x2560 to s(3, 3, 3, 0),
                0x2561 to s(1, 0, 1, 3), 0x2562 to s(3, 0, 3, 1), 0x2563 to s(3, 0, 3, 3),
                0x2564 to s(0, 3, 1, 3), 0x2565 to s(0, 1, 3, 1), 0x2566 to s(0, 3, 3, 3),
                0x2567 to s(1, 3, 0, 3), 0x2568 to s(3, 1, 0, 1), 0x2569 to s(3, 3, 0, 3),
                0x256A to s(1, 3, 1, 3), 0x256B to s(3, 1, 3, 1), 0x256C to s(3, 3, 3, 3),
                0x2574 to s(0, 0, 0, 1), 0x2575 to s(1, 0, 0, 0), 0x2576 to s(0, 1, 0, 0), 0x2577 to s(0, 0, 1, 0),
                0x2578 to s(0, 0, 0, 2), 0x2579 to s(2, 0, 0, 0), 0x257A to s(0, 2, 0, 0), 0x257B to s(0, 0, 2, 0),
                0x257C to s(0, 2, 0, 1), 0x257D to s(1, 0, 2, 0), 0x257E to s(0, 1, 0, 2), 0x257F to s(2, 0, 1, 0),
                // Rounded corners are drawn as square ones.
                0x256D to s(0, 1, 1, 0), 0x256E to s(0, 0, 1, 1), 0x256F to s(1, 0, 0, 1), 0x2570 to s(1, 1, 0, 0),
            )
        }
    }
}
