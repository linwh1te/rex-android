package com.tinycraft.rexandroid.terminal

/**
 * DEC/ANSI escape sequence parser (after Paul Williams' state machine), with UTF-8
 * decoding in the ground state. It only reports sequences: the terminal on the
 * server answers queries, so this client never writes anything back.
 */
class VtParser(private val h: Handler) {
    interface Handler {
        fun print(cp: Int)
        fun execute(c: Int)
        fun csi(p: CsiParams, final: Int)
        fun esc(intermediates: Int, final: Int)
        fun osc(data: ByteArray, len: Int)
        fun apc(data: ByteArray, len: Int, truncated: Boolean)
    }

    class CsiParams {
        val values = IntArray(MAX)
        /** Bit i set when parameter i was introduced by ':' (a sub-parameter). */
        var colonMask = 0L
        var count = 0
        var private = 0       // '?', '>', '<', '=' or 0
        var intermediates = 0 // up to two intermediate bytes packed

        fun get(i: Int, def: Int): Int = if (i < count && values[i] >= 0) values[i] else def
        fun raw(i: Int): Int = if (i < count) values[i] else -1
        fun isSub(i: Int): Boolean = i < 64 && (colonMask and (1L shl i)) != 0L

        companion object { const val MAX = 32 }
    }

    private enum class State {
        GROUND, ESCAPE, ESCAPE_INTERMEDIATE, CSI_ENTRY, CSI_PARAM, CSI_INTERMEDIATE, CSI_IGNORE,
        OSC_STRING, DCS_ENTRY, DCS_PARAM, DCS_INTERMEDIATE, DCS_PASSTHROUGH, DCS_IGNORE, SOS_PM_APC,
    }

    private var state = State.GROUND
    private val csi = CsiParams()
    private var curParam = -1
    private var escIntermediates = 0
    private var stringIsApc = false

    private var strBuf = ByteArray(1024)
    private var strLen = 0
    private var strTruncated = false

    // UTF-8 decoder state.
    private var utfNeed = 0
    private var utfCp = 0
    private var utfMin = 0

    val inGround: Boolean get() = state == State.GROUND && utfNeed == 0

    fun reset() {
        state = State.GROUND
        utfNeed = 0
        strLen = 0
    }

    fun feed(data: ByteArray, off: Int = 0, len: Int = data.size) {
        var i = off
        val end = off + len
        while (i < end) {
            val b = data[i].toInt() and 0xFF
            if (state == State.GROUND && utfNeed == 0) {
                // Fast path for printable ASCII.
                if (b in 0x20..0x7E) {
                    h.print(b); i++
                    continue
                }
            }
            byte(b)
            i++
        }
    }

    private fun byte(b: Int) {
        if (state == State.GROUND) {
            ground(b)
            return
        }
        // Bytes that act the same in every non-ground state.
        when (b) {
            0x18, 0x1A -> { // CAN, SUB
                if (state == State.OSC_STRING || state == State.SOS_PM_APC || state == State.DCS_PASSTHROUGH) {
                    strLen = 0
                }
                state = State.GROUND
                if (b == 0x1A) h.print(0xFFFD)
                return
            }
            0x1B -> {
                when (state) {
                    State.OSC_STRING -> dispatchOsc()
                    State.SOS_PM_APC -> dispatchApc()
                    else -> {}
                }
                enterEscape()
                return
            }
        }
        when (state) {
            State.ESCAPE -> escape(b)
            State.ESCAPE_INTERMEDIATE -> escapeIntermediate(b)
            State.CSI_ENTRY, State.CSI_PARAM, State.CSI_INTERMEDIATE, State.CSI_IGNORE -> csiByte(b)
            State.OSC_STRING -> {
                if (b == 0x07) dispatchOsc()
                else if (b >= 0x20 || b == 0x09) collect(b)
            }
            State.SOS_PM_APC -> {
                if (b == 0x07 && stringIsApc) { dispatchApc() } else if (b >= 0x08) collect(b)
            }
            State.DCS_ENTRY, State.DCS_PARAM, State.DCS_INTERMEDIATE -> {
                when {
                    b < 0x20 -> {}
                    b in 0x20..0x2F -> state = State.DCS_INTERMEDIATE
                    b in 0x30..0x3F -> state = State.DCS_PARAM
                    b in 0x40..0x7E -> state = State.DCS_PASSTHROUGH
                    else -> {}
                }
            }
            State.DCS_PASSTHROUGH, State.DCS_IGNORE -> {
                if (b == 0x9C) state = State.GROUND
            }
            State.GROUND -> {}
        }
    }

    private fun ground(b: Int) {
        if (utfNeed > 0) {
            if (b and 0xC0 == 0x80) {
                utfCp = (utfCp shl 6) or (b and 0x3F)
                utfNeed--
                if (utfNeed == 0) {
                    val cp = utfCp
                    if (cp < utfMin || cp > 0x10FFFF || cp in 0xD800..0xDFFF) h.print(0xFFFD) else h.print(cp)
                }
                return
            }
            // Invalid continuation: emit replacement and reprocess this byte.
            utfNeed = 0
            h.print(0xFFFD)
        }
        when {
            b < 0x20 -> if (b == 0x1B) enterEscape() else h.execute(b)
            b == 0x7F -> {}
            b < 0x80 -> h.print(b)
            b and 0xE0 == 0xC0 -> { utfNeed = 1; utfCp = b and 0x1F; utfMin = 0x80 }
            b and 0xF0 == 0xE0 -> { utfNeed = 2; utfCp = b and 0x0F; utfMin = 0x800 }
            b and 0xF8 == 0xF0 -> { utfNeed = 3; utfCp = b and 0x07; utfMin = 0x10000 }
            else -> h.print(0xFFFD)
        }
    }

    private fun enterEscape() {
        state = State.ESCAPE
        escIntermediates = 0
    }

    private fun escape(b: Int) {
        when {
            b < 0x20 -> h.execute(b)
            b == 0x5B -> { // [
                state = State.CSI_ENTRY
                csi.count = 0; csi.colonMask = 0; csi.private = 0; csi.intermediates = 0; curParam = -1
            }
            b == 0x5D -> { state = State.OSC_STRING; startString() } // ]
            b == 0x50 -> state = State.DCS_ENTRY // P
            b == 0x5F -> { state = State.SOS_PM_APC; stringIsApc = true; startString() } // _
            b == 0x58 || b == 0x5E -> { state = State.SOS_PM_APC; stringIsApc = false; startString() } // X ^
            b in 0x20..0x2F -> { escIntermediates = b; state = State.ESCAPE_INTERMEDIATE }
            b in 0x30..0x7E -> { state = State.GROUND; h.esc(0, b) }
            else -> state = State.GROUND
        }
    }

    private fun escapeIntermediate(b: Int) {
        when {
            b < 0x20 -> h.execute(b)
            b in 0x20..0x2F -> escIntermediates = (escIntermediates shl 8) or b
            b in 0x30..0x7E -> { state = State.GROUND; h.esc(escIntermediates, b) }
            else -> state = State.GROUND
        }
    }

    private fun pushParam() {
        if (csi.count < CsiParams.MAX) {
            csi.values[csi.count] = curParam
            csi.count++
        }
        curParam = -1
    }

    private fun csiByte(b: Int) {
        if (b < 0x20) { h.execute(b); return }
        if (state == State.CSI_IGNORE) {
            if (b in 0x40..0x7E) state = State.GROUND
            return
        }
        when {
            b in 0x30..0x39 -> {
                if (state == State.CSI_INTERMEDIATE) { state = State.CSI_IGNORE; return }
                state = State.CSI_PARAM
                curParam = if (curParam < 0) b - 0x30 else minOf(curParam * 10 + (b - 0x30), 65535)
            }
            b == 0x3B || b == 0x3A -> {
                if (state == State.CSI_INTERMEDIATE) { state = State.CSI_IGNORE; return }
                state = State.CSI_PARAM
                pushParam()
                if (b == 0x3A && csi.count < 64) csi.colonMask = csi.colonMask or (1L shl csi.count)
            }
            b in 0x3C..0x3F -> {
                if (state == State.CSI_ENTRY) { csi.private = b } else state = State.CSI_IGNORE
            }
            b in 0x20..0x2F -> {
                if (state == State.CSI_PARAM || state == State.CSI_ENTRY) {
                    if (curParam >= 0 || csi.count > 0) pushParam()
                }
                state = State.CSI_INTERMEDIATE
                csi.intermediates = (csi.intermediates shl 8) or b
            }
            b in 0x40..0x7E -> {
                if (state != State.CSI_INTERMEDIATE && (curParam >= 0 || csi.count > 0 || csi.colonMask != 0L)) pushParam()
                state = State.GROUND
                h.csi(csi, b)
            }
            else -> state = State.CSI_IGNORE
        }
    }

    private fun startString() {
        strLen = 0
        strTruncated = false
    }

    private fun collect(b: Int) {
        if (strLen >= MAX_STRING) { strTruncated = true; return }
        if (strLen == strBuf.size) strBuf = strBuf.copyOf(minOf(strBuf.size * 2, MAX_STRING))
        strBuf[strLen++] = b.toByte()
    }

    private fun dispatchOsc() {
        state = State.GROUND
        if (!strTruncated) h.osc(strBuf, strLen)
        strLen = 0
        if (strBuf.size > 64 * 1024) strBuf = ByteArray(1024)
    }

    private fun dispatchApc() {
        state = State.GROUND
        if (stringIsApc) h.apc(strBuf, strLen, strTruncated)
        strLen = 0
        if (strBuf.size > 64 * 1024) strBuf = ByteArray(1024)
    }

    companion object {
        /** Strings longer than this (such as inline images) are skipped. */
        const val MAX_STRING = 1 shl 20
    }
}
