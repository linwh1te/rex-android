package com.tinycraft.rexandroid.ui.terminal

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.SystemClock
import android.text.InputType
import android.view.ActionMode
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.inputmethod.BaseInputConnection
import android.view.inputmethod.CursorAnchorInfo
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.widget.OverScroller
import com.tinycraft.rexandroid.terminal.CellAttr
import com.tinycraft.rexandroid.terminal.CursorShape
import com.tinycraft.rexandroid.terminal.MouseTracking
import com.tinycraft.rexandroid.terminal.Terminal
import com.tinycraft.rexandroid.terminal.TerminalSession
import com.tinycraft.rexandroid.ui.theme.TerminalTheme
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What a [TerminalView] reports to whoever hosts it. */
interface TerminalViewClient {
    /** A hardware key. Return true if it was handled. */
    fun onKey(view: TerminalView, event: KeyEvent, action: String): Boolean
    /** Text committed by the on-screen keyboard or an input method. */
    fun onText(view: TerminalView, text: String)
    /** Special keys the on-screen keyboard sent as an editing command. */
    fun onSoftKey(view: TerminalView, keyCode: Int)
    fun onGridSize(view: TerminalView, cols: Int, rows: Int, cellW: Int, cellH: Int)
    fun onTapped(view: TerminalView)
    fun onMouse(view: TerminalView, action: String, button: String?, buttons: Set<String>, col: Int, row: Int, px: Int, py: Int, mods: Int)
    fun onWheel(view: TerminalView, dx: Double, dy: Double, mode: String, col: Int, row: Int, mods: Int)
    fun onCopy(view: TerminalView, text: String)
    fun onPasteRequest(view: TerminalView)
    fun onFocusChanged(view: TerminalView, focused: Boolean)
    fun onFontScale(view: TerminalView, factor: Float)
}

@SuppressLint("ViewConstructor")
class TerminalView(context: Context) : View(context) {
    val renderer = TerminalRenderer(context)
    var client: TerminalViewClient? = null

    var session: TerminalSession? = null
        private set
    private val sessionListener: () -> Unit = { postInvalidateOnAnimation() }

    var theme: TerminalTheme? = null
        set(v) { field = v; invalidate() }
    var cursorOverride: CursorShape? = null
    var cursorBlink = true
    var openKeyboardOnTap = true
    /** When this device doesn't own the block, shrink the remote-sized screen to fit. */
    var fitRemoteSize = true
    var owned = false
        set(v) {
            val became = v && !field
            field = v
            invalidate()
            // Now that this device sets the size, send it.
            if (became) post { reportGrid() }
        }

    /** Lines scrolled back into history; 0 shows the live screen. */
    private var scrollOffset = 0
    private var scrollAccum = 0f
    private var lastTotal = -1
    private var lastShift = 0L

    var selection: Selection? = null
        private set
    private var selecting = false
    private var actionMode: ActionMode? = null

    private var preedit: String? = null
    private var blinkOn = true
    private var lastInput = 0L

    var gridCols = 0; private set
    var gridRows = 0; private set
    private var scale = 1f

    private val scroller = OverScroller(context)
    private val dimPaint = Paint()

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        // No grey system highlight when a hardware keyboard moves focus here.
        defaultFocusHighlightEnabled = false
    }

    fun bind(s: TerminalSession?) {
        if (s === session) return
        session?.removeListener(sessionListener)
        session = s
        s?.addListener(sessionListener)
        scrollOffset = 0
        selection = null
        lastTotal = -1
        invalidate()
    }

    fun setFont(family: String, sizePx: Float) {
        if (renderer.fontSizePx == sizePx && renderer.fonts === TerminalFonts.load(context, family)) return
        renderer.configure(family, sizePx)
        recomputeGrid()
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        session?.addListener(sessionListener)
        post(blinker)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        session?.removeListener(sessionListener)
        removeCallbacks(blinker)
        actionMode?.finish()
    }

    private val blinker = object : Runnable {
        override fun run() {
            val now = SystemClock.uptimeMillis()
            val t = session?.terminal
            val wants = cursorBlink && (t?.cursorBlink ?: true) && isFocused
            if (wants && now - lastInput > 600) { blinkOn = !blinkOn; invalidate() } else if (!blinkOn) { blinkOn = true; invalidate() }
            postDelayed(this, 530)
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeGrid()
    }

    private fun recomputeGrid() {
        if (width == 0 || height == 0) return
        val cols = max(2, floor(width / renderer.cellWidth).toInt())
        val rows = max(1, floor(height / renderer.cellHeight).toInt())
        if (cols != gridCols || rows != gridRows) {
            gridCols = cols
            gridRows = rows
        }
        client?.onGridSize(this, cols, rows, renderer.cellWidth.roundToInt(), renderer.cellHeight.roundToInt())
    }

    /** Re-sends the grid size, for example after taking ownership. */
    fun reportGrid() {
        if (gridCols > 0) client?.onGridSize(this, gridCols, gridRows, renderer.cellWidth.roundToInt(), renderer.cellHeight.roundToInt())
    }

    // ------------------------------------------------------------ drawing

    override fun onDraw(canvas: Canvas) {
        val th = theme ?: return
        val s = session
        if (s == null) { canvas.clipRect(0, 0, width, height); canvas.drawColor(th.background); return }
        val t = s.terminal
        // Compose's view host doesn't clip children, so never paint outside our bounds.
        canvas.clipRect(0, 0, width, height)
        synchronized(t.lock) {
            val bg = renderer.defaultBg(t, th)
            canvas.drawColor(bg)
            // Keep the scrolled-back view on the same content as new lines arrive.
            val total = t.totalLines
            val shift = t.screen.historyShift
            if (lastTotal >= 0 && scrollOffset > 0) {
                val grew = (total - lastTotal) + (shift - lastShift).toInt()
                if (grew > 0) scrollOffset += grew
            }
            lastTotal = total
            lastShift = shift
            val maxOffset = max(0, total - t.rows)
            scrollOffset = scrollOffset.coerceIn(0, maxOffset)

            val cols = t.cols
            val rows = t.rows
            scale = 1f
            if (fitRemoteSize && !owned && width > 0 && height > 0) {
                val needW = cols * renderer.cellWidth
                val needH = rows * renderer.cellHeight
                scale = min(1f, min(width / needW, height / needH))
            }
            canvas.save()
            if (scale < 1f) canvas.scale(scale, scale)
            val vp = TerminalRenderer.Viewport(total - rows - scrollOffset, rows, cols)
            renderer.draw(
                canvas, t, th, vp, selection,
                showCursor = scrollOffset == 0 && s.ready,
                cursorBlinkOn = blinkOn,
                focused = isFocused,
                cursorOverride = cursorOverride,
                preedit = preedit,
            )
            canvas.restore()
            // Dim the area outside a smaller remote screen.
            val usedW = cols * renderer.cellWidth * scale
            val usedH = rows * renderer.cellHeight * scale
            dimPaint.color = (th.ui.canvas and 0x00FFFFFF) or (0xB0 shl 24)
            if (usedW < width - 1) canvas.drawRect(usedW, 0f, width.toFloat(), height.toFloat(), dimPaint)
            if (usedH < height - 1) canvas.drawRect(0f, usedH, min(usedW, width.toFloat()), height.toFloat(), dimPaint)
            if (scrollOffset > 0) drawScrollIndicator(canvas, th, total, rows)
        }
        if (scroller.computeScrollOffset()) {
            val target = scroller.currY
            setScrollFromPixels(target)
            postInvalidateOnAnimation()
        }
        if (cursorMonitor) scheduleCursorReport()
    }

    private fun drawScrollIndicator(canvas: Canvas, th: TerminalTheme, total: Int, rows: Int) {
        val h = height.toFloat()
        val frac = rows.toFloat() / total
        val barH = max(24f, h * frac)
        val pos = 1f - (scrollOffset + rows).toFloat() / total
        val top = (h - barH) * (pos / max(0.0001f, 1f - frac)).coerceIn(0f, 1f)
        dimPaint.color = (th.ui.textSecondary and 0x00FFFFFF) or (0x80 shl 24)
        canvas.drawRoundRect(width - 6f * resources.displayMetrics.density, top, width - 2f * resources.displayMetrics.density, top + barH, 4f, 4f, dimPaint)
    }

    // ------------------------------------------------------------ coordinates

    private fun cellAt(x: Float, y: Float): Pair<Int, Int> {
        val t = session?.terminal
        val cw = renderer.cellWidth * scale
        val ch = renderer.cellHeight * scale
        val col = floor(x / cw).toInt().coerceIn(0, (t?.cols ?: gridCols) - 1)
        val row = floor(y / ch).toInt().coerceIn(0, (t?.rows ?: gridRows) - 1)
        return col to row
    }

    /** Absolute line index of a screen row in the current viewport. */
    private fun lineOf(row: Int): Int {
        val t = session?.terminal ?: return row
        return t.totalLines - t.rows - scrollOffset + row
    }

    // ------------------------------------------------------------ scrolling

    fun scrollLines(delta: Int) {
        val t = session?.terminal ?: return
        val maxOffset = max(0, t.totalLines - t.rows)
        scrollOffset = (scrollOffset + delta).coerceIn(0, maxOffset)
        invalidate()
    }

    fun scrollToBottom() { scrollOffset = 0; invalidate() }
    fun scrollToTop() { scrollOffset = Int.MAX_VALUE / 2; invalidate() }
    fun scrollPage(up: Boolean, pages: Float = 1f) {
        val rows = session?.terminal?.rows ?: gridRows
        scrollLines(((if (up) 1 else -1) * rows * pages).roundToInt())
    }

    /** Scrolls to the previous or next shell prompt (OSC 133). */
    fun jumpToPrompt(previous: Boolean) {
        val t = session?.terminal ?: return
        synchronized(t.lock) {
            val top = t.totalLines - t.rows - scrollOffset
            if (previous) {
                var i = top - 1
                while (i >= 0) { if (t.line(i).semanticPrompt == 1) break; i-- }
                if (i >= 0) scrollOffset = (t.totalLines - t.rows - i).coerceAtLeast(0)
            } else {
                var i = top + 1
                val maxTop = t.totalLines - t.rows
                while (i <= maxTop) { if (t.line(i).semanticPrompt == 1) break; i++ }
                scrollOffset = if (i > maxTop) 0 else (t.totalLines - t.rows - i).coerceAtLeast(0)
            }
        }
        invalidate()
    }

    private fun setScrollFromPixels(py: Int) {
        val lines = (py / renderer.cellHeight).roundToInt()
        val t = session?.terminal ?: return
        scrollOffset = lines.coerceIn(0, max(0, t.totalLines - t.rows))
    }

    /** True when scrolling should go to the program rather than the local history. */
    private fun programWantsWheel(): Boolean {
        val t = session?.terminal ?: return false
        return t.mouseTracking != MouseTracking.NONE || t.isAlternate
    }

    // ------------------------------------------------------------ selection

    fun clearSelection() {
        selection = null
        actionMode?.finish()
        invalidate()
    }

    fun selectAll() {
        val t = session?.terminal ?: return
        selection = Selection(0, 0, t.totalLines - 1, t.cols - 1)
        showSelectionMenu()
        invalidate()
    }

    fun selectedText(): String? {
        val sel = selection?.normalized() ?: return null
        val t = session?.terminal ?: return null
        return t.textOfRange(sel.startLine, sel.startCol, sel.endLine, sel.endCol).takeIf { it.isNotEmpty() }
    }

    private fun wordBounds(t: Terminal, line: Int, col: Int): Pair<Int, Int> {
        val row = t.line(line)
        fun isWord(x: Int): Boolean {
            val c = row.cp[x]
            if (c == 0 || c == ' '.code) return false
            if (row.attr[x] == CellAttr.SPACER_TAIL) return true
            return Character.isLetterOrDigit(c) || c > 0x2E80 || "_-./~:@%+#?=&".indexOf(c.toChar()) >= 0
        }
        if (!isWord(col)) return col to col
        var a = col
        var b = col
        while (a > 0 && isWord(a - 1)) a--
        while (b < row.cols - 1 && isWord(b + 1)) b++
        return a to b
    }

    private fun showSelectionMenu() {
        if (actionMode != null) { actionMode?.invalidateContentRect(); return }
        actionMode = startActionMode(object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: Menu): Boolean {
                menu.add(0, 1, 0, android.R.string.copy)
                menu.add(0, 2, 1, android.R.string.paste)
                menu.add(0, 3, 2, android.R.string.selectAll)
                return true
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: Menu) = false

            override fun onActionItemClicked(mode: ActionMode, item: MenuItem): Boolean {
                when (item.itemId) {
                    1 -> { selectedText()?.let { client?.onCopy(this@TerminalView, it) }; clearSelection() }
                    2 -> { clearSelection(); client?.onPasteRequest(this@TerminalView) }
                    3 -> { selectAll(); return true }
                }
                mode.finish()
                return true
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                actionMode = null
            }

            override fun onGetContentRect(mode: ActionMode, view: View, outRect: android.graphics.Rect) {
                val sel = selection?.normalized()
                val t = session?.terminal
                if (sel == null || t == null) { outRect.set(0, 0, width, 1); return }
                val firstLine = t.totalLines - t.rows - scrollOffset
                val ch = renderer.cellHeight * scale
                val top = ((sel.startLine - firstLine) * ch).toInt().coerceIn(0, height)
                val bottom = ((sel.endLine - firstLine + 1) * ch).toInt().coerceIn(0, height)
                outRect.set(0, top, width, max(top + 1, bottom))
            }
        }, ActionMode.TYPE_FLOATING)
    }

    // ------------------------------------------------------------ touch

    private var mouseButtons = 0
    private var lastClickTime = 0L
    private var clickCount = 0
    private var dragAnchor: Pair<Int, Int>? = null

    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            scrollAccum = 0f
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            if (selection != null) { clearSelection(); return true }
            requestFocus()
            client?.onTapped(this@TerminalView)
            if (openKeyboardOnTap) showKeyboard()
            val t = session?.terminal
            if (t != null && t.mouseTracking != MouseTracking.NONE) {
                val (c, r) = cellAt(e.x, e.y)
                client?.onMouse(this@TerminalView, "press", "left", setOf("left"), c, r, e.x.toInt(), e.y.toInt(), 0)
                client?.onMouse(this@TerminalView, "release", "left", emptySet(), c, r, e.x.toInt(), e.y.toInt(), 0)
            }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (selecting) return true
            val ch = renderer.cellHeight * scale
            scrollAccum += dy
            val lines = (scrollAccum / ch).toInt()
            if (lines != 0) {
                scrollAccum -= lines * ch
                if (programWantsWheel() && scrollOffset == 0) {
                    val (c, r) = cellAt(e2.x, e2.y)
                    client?.onWheel(this@TerminalView, 0.0, lines.toDouble(), "line", c, r, 0)
                } else {
                    scrollLines(-lines)
                }
            }
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (selecting || programWantsWheel()) return true
            val t = session?.terminal ?: return true
            val ch = renderer.cellHeight
            val maxPx = (max(0, t.totalLines - t.rows) * ch).toInt()
            scroller.fling(0, (scrollOffset * ch).toInt(), 0, vy.toInt(), 0, 0, 0, maxPx)
            postInvalidateOnAnimation()
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            val t = session?.terminal ?: return
            val (c, r) = cellAt(e.x, e.y)
            val line = lineOf(r)
            synchronized(t.lock) {
                if (line !in 0 until t.totalLines) return
                val (a, b) = wordBounds(t, line, c)
                selection = Selection(line, a, line, b)
                dragAnchor = line to a
            }
            selecting = true
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            invalidate()
        }
    })

    private val scaleDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var acc = 1f
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { acc = 1f; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            acc *= detector.scaleFactor
            if (acc > 1.12f || acc < 0.89f) {
                client?.onFontScale(this@TerminalView, acc)
                acc = 1f
            }
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) return mouseEvent(event)
        scaleDetector.onTouchEvent(event)
        if (scaleDetector.isInProgress) return true
        if (selecting) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    extendSelection(event.x, event.y)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    selecting = false
                    if (selection != null) showSelectionMenu()
                    return true
                }
            }
        }
        gestures.onTouchEvent(event)
        return true
    }

    private fun extendSelection(x: Float, y: Float) {
        val t = session?.terminal ?: return
        val anchor = dragAnchor ?: return
        // Auto-scroll when dragging past the edges.
        if (y < 0) scrollLines(1) else if (y > height) scrollLines(-1)
        val (c, r) = cellAt(x, y.coerceIn(0f, height - 1f))
        val line = lineOf(r).coerceIn(0, t.totalLines - 1)
        selection = Selection(anchor.first, anchor.second, line, c)
        invalidate()
    }

    private fun mouseMods(e: MotionEvent): Int {
        var m = 0
        if (e.metaState and KeyEvent.META_SHIFT_ON != 0) m = m or 1
        if (e.metaState and KeyEvent.META_CTRL_ON != 0) m = m or 2
        if (e.metaState and KeyEvent.META_ALT_ON != 0) m = m or 4
        if (e.metaState and KeyEvent.META_META_ON != 0) m = m or 8
        return m
    }

    private fun buttonName(b: Int) = when (b) {
        MotionEvent.BUTTON_PRIMARY -> "left"
        MotionEvent.BUTTON_SECONDARY -> "right"
        MotionEvent.BUTTON_TERTIARY -> "middle"
        MotionEvent.BUTTON_BACK -> "four"
        MotionEvent.BUTTON_FORWARD -> "five"
        else -> null
    }

    private fun buttonSet(state: Int): Set<String> {
        val s = HashSet<String>()
        for (b in listOf(MotionEvent.BUTTON_PRIMARY, MotionEvent.BUTTON_SECONDARY, MotionEvent.BUTTON_TERTIARY)) {
            if (state and b != 0) buttonName(b)?.let { s.add(it) }
        }
        return s
    }

    private fun mouseEvent(e: MotionEvent): Boolean {
        val t = session?.terminal ?: return true
        val (c, r) = cellAt(e.x, e.y)
        val mods = mouseMods(e)
        val forward = t.mouseTracking != MouseTracking.NONE && mods and 1 == 0
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                requestFocus()
                client?.onTapped(this)
                val pressed = e.buttonState and mouseButtons.inv()
                mouseButtons = e.buttonState
                if (forward) {
                    client?.onMouse(this, "press", buttonName(pressed.takeLowestOneBit()) ?: "left", buttonSet(e.buttonState), c, r, e.x.toInt(), e.y.toInt(), mods)
                    return true
                }
                if (e.buttonState and MotionEvent.BUTTON_SECONDARY != 0) {
                    if (selection != null) showSelectionMenu() else client?.onPasteRequest(this)
                    return true
                }
                val now = SystemClock.uptimeMillis()
                clickCount = if (now - lastClickTime < 350) clickCount + 1 else 1
                lastClickTime = now
                val line = lineOf(r)
                actionMode?.finish()
                synchronized(t.lock) {
                    when (clickCount) {
                        1 -> { selection = null; dragAnchor = line to c }
                        2 -> { val (a, b) = wordBounds(t, line, c); selection = Selection(line, a, line, b); dragAnchor = line to a }
                        else -> { selection = Selection(line, 0, line, t.cols - 1); dragAnchor = line to 0 }
                    }
                }
                selecting = true
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (forward) {
                    if (t.mouseTracking == MouseTracking.BUTTON || t.mouseTracking == MouseTracking.ANY) {
                        client?.onMouse(this, "motion", null, buttonSet(e.buttonState), c, r, e.x.toInt(), e.y.toInt(), mods)
                    }
                    return true
                }
                if (selecting && dragAnchor != null) {
                    val anchor = dragAnchor!!
                    val line = lineOf(r)
                    if (selection != null || line != anchor.first || c != anchor.second) extendSelection(e.x, e.y)
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val released = mouseButtons and e.buttonState.inv()
                mouseButtons = e.buttonState
                if (forward) {
                    client?.onMouse(this, "release", buttonName(released.takeLowestOneBit()) ?: "left", buttonSet(e.buttonState), c, r, e.x.toInt(), e.y.toInt(), mods)
                    return true
                }
                if (selecting) {
                    selecting = false
                    if (selection != null) showSelectionMenu()
                }
            }
        }
        return true
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        val t = session?.terminal
        when (event.actionMasked) {
            MotionEvent.ACTION_SCROLL -> {
                val v = event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                val hz = event.getAxisValue(MotionEvent.AXIS_HSCROLL)
                if (t != null && programWantsWheel() && scrollOffset == 0) {
                    val (c, r) = cellAt(event.x, event.y)
                    client?.onWheel(this, hz.toDouble(), -v.toDouble() * 3, "line", c, r, mouseMods(event))
                } else {
                    scrollLines((v * 3).roundToInt())
                }
                return true
            }
            MotionEvent.ACTION_HOVER_MOVE -> {
                if (t != null && t.mouseTracking == MouseTracking.ANY) {
                    val (c, r) = cellAt(event.x, event.y)
                    client?.onMouse(this, "motion", null, emptySet(), c, r, event.x.toInt(), event.y.toInt(), mouseMods(event))
                }
                return true
            }
        }
        return super.onGenericMotionEvent(event)
    }

    // ------------------------------------------------------------ keyboard

    fun showKeyboard() {
        requestFocus()
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.showSoftInput(this, InputMethodManager.SHOW_IMPLICIT)
    }

    fun hideKeyboard() {
        val imm = context.getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(windowToken, 0)
    }

    private fun noteInput() {
        lastInput = SystemClock.uptimeMillis()
        blinkOn = true
        if (scrollOffset != 0) scrollOffset = 0
        if (selection != null && actionMode == null) selection = null
        invalidate()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_HOME || code == KeyEvent.KEYCODE_APP_SWITCH ||
            code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN || code == KeyEvent.KEYCODE_POWER
        ) return super.dispatchKeyEvent(event)
        val c = client ?: return super.dispatchKeyEvent(event)
        when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                noteInput()
                return c.onKey(this, event, if (event.repeatCount > 0) "repeat" else "press")
            }
            KeyEvent.ACTION_UP -> return c.onKey(this, event, "release")
            KeyEvent.ACTION_MULTIPLE -> {
                val chars = event.characters
                if (!chars.isNullOrEmpty()) { c.onText(this, chars); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onCheckIsTextEditor(): Boolean = true

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection {
        outAttrs.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        outAttrs.imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN or EditorInfo.IME_ACTION_NONE
        outAttrs.initialSelStart = 0
        outAttrs.initialSelEnd = 0
        cursorMonitor = false
        lastAnchor = null
        return TermInputConnection()
    }

    private inner class TermInputConnection : BaseInputConnection(this, true) {
        override fun commitText(text: CharSequence, newCursorPosition: Int): Boolean {
            setPreedit(null)
            send(text.toString())
            editable?.clear()
            return true
        }

        override fun setComposingText(text: CharSequence, newCursorPosition: Int): Boolean {
            super.setComposingText(text, newCursorPosition)
            setPreedit(text.toString())
            return true
        }

        override fun finishComposingText(): Boolean {
            val e = editable
            val text = e?.toString().orEmpty()
            super.finishComposingText()
            if (text.isNotEmpty()) send(text)
            e?.clear()
            setPreedit(null)
            return true
        }

        override fun deleteSurroundingText(beforeLength: Int, afterLength: Int): Boolean {
            val e = editable
            if (e != null && e.isNotEmpty()) return super.deleteSurroundingText(beforeLength, afterLength)
            repeat(max(1, beforeLength)) { client?.onSoftKey(this@TerminalView, KeyEvent.KEYCODE_DEL) }
            repeat(afterLength) { client?.onSoftKey(this@TerminalView, KeyEvent.KEYCODE_FORWARD_DEL) }
            return true
        }

        override fun deleteSurroundingTextInCodePoints(beforeLength: Int, afterLength: Int): Boolean =
            deleteSurroundingText(beforeLength, afterLength)

        override fun sendKeyEvent(event: KeyEvent): Boolean {
            // Soft keyboards send Enter, Delete and arrows as key events.
            return this@TerminalView.dispatchKeyEvent(event)
        }

        override fun performEditorAction(actionCode: Int): Boolean {
            client?.onSoftKey(this@TerminalView, KeyEvent.KEYCODE_ENTER)
            return true
        }

        // Input methods ask where the cursor is to place their candidate window next to it.
        override fun requestCursorUpdates(cursorUpdateMode: Int): Boolean {
            cursorMonitor = cursorUpdateMode and InputConnection.CURSOR_UPDATE_MONITOR != 0
            if (cursorUpdateMode and InputConnection.CURSOR_UPDATE_IMMEDIATE != 0) post { reportCursor(force = true) }
            return true
        }

        override fun requestCursorUpdates(cursorUpdateMode: Int, cursorUpdateFilter: Int): Boolean =
            requestCursorUpdates(cursorUpdateMode)

        private fun send(text: String) {
            if (text.isEmpty()) return
            noteInput()
            // Newlines from soft keyboards are the Return key.
            var start = 0
            for (i in text.indices) {
                if (text[i] == '\n') {
                    if (i > start) client?.onText(this@TerminalView, text.substring(start, i))
                    client?.onSoftKey(this@TerminalView, KeyEvent.KEYCODE_ENTER)
                    start = i + 1
                }
            }
            if (start < text.length) client?.onText(this@TerminalView, text.substring(start))
        }
    }

    private fun setPreedit(text: String?) {
        preedit = text?.takeIf { it.isNotEmpty() }
        invalidate()
    }

    // ------------------------------------------------------------ cursor position for input methods

    private var cursorMonitor = false
    private var reportPending = false
    private var lastAnchor: List<Any?>? = null
    private val screenLoc = IntArray(2)
    private val anchorMatrix = Matrix()

    /** After a frame, report the cursor if it moved (output, scrolling, preedit, layout). */
    private fun scheduleCursorReport() {
        if (reportPending) return
        reportPending = true
        post {
            reportPending = false
            reportCursor(force = false)
        }
    }

    /**
     * Sends the input method the terminal cursor and the preedit drawn over it, as a
     * [CursorAnchorInfo] in this view's coordinates plus a matrix to screen coordinates.
     */
    private fun reportCursor(force: Boolean) {
        if (!isFocused) return
        val imm = context.getSystemService(InputMethodManager::class.java) ?: return
        val cw = renderer.cellWidth * scale
        val ch = renderer.cellHeight * scale
        var col = -1
        var row = -1
        val t = session?.terminal
        if (t != null) synchronized(t.lock) {
            val cur = t.cursor
            val cy = cur.y + scrollOffset
            if (cy in 0 until t.rows && cur.x in 0 until t.cols) {
                col = cur.x
                row = cy
            }
        }
        getLocationOnScreen(screenLoc)
        val pre = preedit
        val key = listOf(col, row, cw, ch, screenLoc[0], screenLoc[1], pre)
        if (!force && key == lastAnchor) return
        lastAnchor = key

        anchorMatrix.setTranslate(screenLoc[0].toFloat(), screenLoc[1].toFloat())
        val b = CursorAnchorInfo.Builder().setMatrix(anchorMatrix)
        // The connection's editable only ever holds the composition, so it starts at 0.
        val len = pre?.length ?: 0
        b.setSelectionRange(len, len)
        if (pre != null) b.setComposingText(0, pre)
        if (row >= 0) {
            val top = row * ch
            val bottom = top + ch
            var x = col * cw
            if (pre != null) {
                val adv = renderer.preeditAdvances(pre)
                for (i in pre.indices) {
                    val w = adv[i] * scale
                    b.addCharacterBounds(i, x, top, x + w, bottom, CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
                    x += w
                }
            }
            b.setInsertionMarkerLocation(x, top, top + renderer.baseline * scale, bottom, CursorAnchorInfo.FLAG_HAS_VISIBLE_REGION)
        }
        imm.updateCursorAnchorInfo(this, b.build())
    }

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: android.graphics.Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        client?.onFocusChanged(this, gainFocus)
        invalidate()
    }
}
