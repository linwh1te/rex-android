package com.tinycraft.rexandroid.terminal

/**
 * Character width and grapheme helpers, approximating the tables Ghostty
 * (the server-side emulator) uses so the client mirror lays text out the same way.
 */
object Unicode {
    private fun parse(s: String): IntArray {
        val parts = s.split(',')
        val out = IntArray(parts.size * 2)
        var i = 0
        for (p in parts) {
            val dash = p.indexOf('-')
            if (dash < 0) {
                val v = p.toInt(16)
                out[i++] = v; out[i++] = v
            } else {
                out[i++] = p.substring(0, dash).toInt(16)
                out[i++] = p.substring(dash + 1).toInt(16)
            }
        }
        return out
    }

    private val wide by lazy { parse(UnicodeData.WIDE) }
    private val zero by lazy { parse(UnicodeData.ZERO) }
    private val extend by lazy { parse(UnicodeData.EXTEND) }
    private val prepend by lazy { parse(UnicodeData.PREPEND) }
    private val extPict by lazy { parse(UnicodeData.EXT_PICT) }
    private val vsBase by lazy { parse(UnicodeData.EMOJI_VS_BASE) }

    private fun inRanges(r: IntArray, cp: Int): Boolean {
        var lo = 0
        var hi = r.size / 2 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val a = r[mid * 2]
            val b = r[mid * 2 + 1]
            if (cp < a) hi = mid - 1 else if (cp > b) lo = mid + 1 else return true
        }
        return false
    }

    /** Cell width of a single codepoint: 0, 1 or 2. Controls are 0. */
    fun width(cp: Int): Int {
        if (cp < 0x300) return if (cp < 0x20 || (cp in 0x7F..0x9F)) 0 else if (cp == 0xAD) 1 else 1
        if (cp in 0x4E00..0x9FFF || cp in 0xAC00..0xD7A3) return 2
        if (inRanges(zero, cp)) return 0
        if (inRanges(wide, cp)) return 2
        return 1
    }

    fun isZeroWidth(cp: Int): Boolean = cp >= 0x300 && inRanges(zero, cp)

    fun isExtend(cp: Int): Boolean = cp >= 0x300 && (cp == 0x200D || inRanges(extend, cp))

    fun isPrepend(cp: Int): Boolean = cp >= 0x600 && inRanges(prepend, cp)

    fun isExtPict(cp: Int): Boolean = cp >= 0xA9 && inRanges(extPict, cp)

    fun isEmojiVsBase(cp: Int): Boolean = inRanges(vsBase, cp)

    fun isRegionalIndicator(cp: Int): Boolean = cp in 0x1F1E6..0x1F1FF

    fun isEmojiModifier(cp: Int): Boolean = cp in 0x1F3FB..0x1F3FF

    const val VS15 = 0xFE0E
    const val VS16 = 0xFE0F
    const val ZWJ = 0x200D
}
