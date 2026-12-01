package com.tinycraft.rexandroid.terminal

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.Inflater

class KittyImage(
    val id: Int,
    val width: Int,
    val height: Int,
    val cols: Int,
    val rows: Int,
    val bitmap: Bitmap?,
)

/**
 * Decodes and caches Kitty graphics images transmitted via APC (`ESC _ G ...`)
 * or Ghostty binary snapshots (`TAG_KITTY_STATE` / `TAG_KITTY_DATA`), and decodes
 * Kitty Unicode placeholder (`U+10EEEE`) cell coordinates.
 */
class KittyGraphics {
    private val images = ConcurrentHashMap<Int, KittyImage>()
    private val order = ArrayDeque<Int>()
    private var totalBytes = 0L

    // Chunked APC transfer buffer.
    private var pendingHeader: Map<String, String>? = null
    private val pendingBase64 = StringBuilder()

    fun get(id: Int): KittyImage? = images[id]

    fun clear() {
        images.clear()
        order.clear()
        totalBytes = 0L
        pendingHeader = null
        pendingBase64.setLength(0)
    }

    fun handleApc(data: ByteArray, len: Int) {
        if (len < 2 || data[0] != 'G'.code.toByte()) return
        val raw = String(data, 1, len - 1, Charsets.ISO_8859_1)
        val semi = raw.indexOf(';')
        val headerStr = if (semi < 0) raw else raw.substring(0, semi)
        val payload = if (semi < 0) "" else raw.substring(semi + 1)
        val params = parseParams(headerStr)

        val action = params["a"] ?: pendingHeader?.get("a") ?: "t"
        if (action == "d") {
            handleDelete(params)
            return
        }

        val more = params["m"] == "1"
        if (pendingHeader == null) {
            if (more) {
                pendingHeader = params
                pendingBase64.setLength(0)
                pendingBase64.append(payload)
                return
            }
            finishApc(params, payload)
        } else {
            pendingBase64.append(payload)
            if (!more) {
                val merged = pendingHeader!!
                val full = pendingBase64.toString()
                pendingHeader = null
                pendingBase64.setLength(0)
                finishApc(merged, full)
            }
        }
    }

    private fun handleDelete(params: Map<String, String>) {
        val what = params["d"] ?: "a"
        when (what.lowercase()) {
            "a" -> {
                images.clear()
                order.clear()
                totalBytes = 0L
            }
            "i" -> params["i"]?.toIntOrNull()?.let { id ->
                images.remove(id)?.bitmap?.let { totalBytes -= it.byteCount.toLong() }
                order.remove(id)
            }
        }
    }

    private fun finishApc(params: Map<String, String>, b64: String) {
        val action = params["a"] ?: "t"
        if (action != "t" && action != "T") return
        val medium = params["t"] ?: "d"
        if (medium != "d") return
        val id = params["i"]?.toIntOrNull() ?: return
        if (id <= 0 || b64.isEmpty()) return

        val format = params["f"]?.toIntOrNull() ?: 32
        val cols = params["c"]?.toIntOrNull() ?: 0
        val rows = params["r"]?.toIntOrNull() ?: 0
        val srcW = params["s"]?.toIntOrNull() ?: 0
        val srcH = params["v"]?.toIntOrNull() ?: 0
        val compressed = params["o"] == "z"

        val decoded = runCatching { Base64.decode(b64, Base64.DEFAULT) }.getOrNull() ?: return
        val bytes = if (compressed) inflate(decoded) ?: return else decoded

        val bmp = when (format) {
            100 -> runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull()
            32 -> bitmapFromPixels(bytes, srcW, srcH, bpp = 4)
            24 -> bitmapFromPixels(bytes, srcW, srcH, bpp = 3)
            else -> null
        }
        val w = bmp?.width ?: srcW
        val h = bmp?.height ?: srcH
        if (w <= 0 || h <= 0) return
        store(KittyImage(id, w, h, cols, rows, bmp))
    }

    fun addSnapshotImage(
        id: Int,
        width: Int,
        height: Int,
        format: Int,
        compression: Int,
        rawData: ByteArray,
        cols: Int,
        rows: Int,
    ) {
        if (id <= 0 || width <= 0 || height <= 0) return
        val bytes = if (compression != 0) inflate(rawData) ?: return else rawData
        val bpp = when {
            bytes.size == width * height * 4 -> 4
            bytes.size == width * height * 3 -> 3
            bytes.size == width * height * 2 -> 2
            bytes.size == width * height -> 1
            format == 1 -> 4
            format == 2 -> 3
            else -> 4
        }
        val bmp = bitmapFromPixels(bytes, width, height, bpp)
        store(KittyImage(id, width, height, cols, rows, bmp))
    }

    private fun store(img: KittyImage) {
        images.remove(img.id)?.bitmap?.let { totalBytes -= it.byteCount.toLong() }
        order.remove(img.id)
        images[img.id] = img
        order.addLast(img.id)
        totalBytes += img.bitmap?.byteCount?.toLong() ?: 0L
        while ((images.size > MAX_IMAGES || totalBytes > MAX_BYTES) && order.isNotEmpty()) {
            val oldest = order.removeFirst()
            images.remove(oldest)?.bitmap?.let { totalBytes -= it.byteCount.toLong() }
        }
    }

    private fun parseParams(s: String): Map<String, String> {
        if (s.isEmpty()) return emptyMap()
        val out = HashMap<String, String>()
        var i = 0
        while (i < s.length) {
            val comma = s.indexOf(',', i).let { if (it < 0) s.length else it }
            val eq = s.indexOf('=', i)
            if (eq in (i + 1) until comma) {
                out[s.substring(i, eq)] = s.substring(eq + 1, comma)
            }
            i = comma + 1
        }
        return out
    }

    private fun inflate(input: ByteArray): ByteArray? = runCatching {
        val inf = Inflater()
        inf.setInput(input)
        val out = ByteArrayOutputStream(input.size * 2)
        val buf = ByteArray(8192)
        while (!inf.finished()) {
            val n = inf.inflate(buf)
            if (n == 0) {
                if (inf.needsInput() || inf.needsDictionary()) break
            } else {
                out.write(buf, 0, n)
            }
            if (out.size() > MAX_DECOMPRESSED) {
                inf.end()
                return null
            }
        }
        inf.end()
        out.toByteArray()
    }.getOrNull()

    private fun bitmapFromPixels(bytes: ByteArray, w: Int, h: Int, bpp: Int): Bitmap? {
        if (w <= 0 || h <= 0 || bytes.size < w * h * bpp) return null
        return runCatching {
            val argb = IntArray(w * h)
            var p = 0
            when (bpp) {
                4 -> for (i in argb.indices) {
                    val r = bytes[p].toInt() and 0xFF
                    val g = bytes[p + 1].toInt() and 0xFF
                    val b = bytes[p + 2].toInt() and 0xFF
                    val a = bytes[p + 3].toInt() and 0xFF
                    argb[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
                    p += 4
                }
                3 -> for (i in argb.indices) {
                    val r = bytes[p].toInt() and 0xFF
                    val g = bytes[p + 1].toInt() and 0xFF
                    val b = bytes[p + 2].toInt() and 0xFF
                    argb[i] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
                    p += 3
                }
                2 -> for (i in argb.indices) {
                    val v = bytes[p].toInt() and 0xFF
                    val a = bytes[p + 1].toInt() and 0xFF
                    argb[i] = (a shl 24) or (v shl 16) or (v shl 8) or v
                    p += 2
                }
                else -> for (i in argb.indices) {
                    val v = bytes[p++].toInt() and 0xFF
                    argb[i] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
                }
            }
            Bitmap.createBitmap(argb, w, h, Bitmap.Config.ARGB_8888)
        }.getOrNull()
    }

    companion object {
        const val PLACEHOLDER = 0x10EEEE
        private const val MAX_IMAGES = 64
        private const val MAX_BYTES = 64L shl 20
        private const val MAX_DECOMPRESSED = 32 shl 20

        private val DIACRITICS = intArrayOf(
            0x305, 0x30d, 0x30e, 0x310, 0x312, 0x33d, 0x33e, 0x33f, 0x346, 0x34a, 0x34b, 0x34c,
            0x350, 0x351, 0x352, 0x357, 0x35b, 0x363, 0x364, 0x365, 0x366, 0x367, 0x368, 0x369,
            0x36a, 0x36b, 0x36c, 0x36d, 0x36e, 0x36f, 0x483, 0x484, 0x485, 0x486, 0x487, 0x592,
            0x593, 0x594, 0x595, 0x597, 0x598, 0x599, 0x59c, 0x59d, 0x59e, 0x59f, 0x5a0, 0x5a1,
            0x5a8, 0x5a9, 0x5ab, 0x5ac, 0x5af, 0x5c4, 0x610, 0x611, 0x612, 0x613, 0x614, 0x615,
            0x616, 0x617, 0x657, 0x658, 0x659, 0x65a, 0x65b, 0x65d, 0x65e, 0x6d6, 0x6d7, 0x6d8,
            0x6d9, 0x6da, 0x6db, 0x6dc, 0x6df, 0x6e0, 0x6e1, 0x6e2, 0x6e4, 0x6e7, 0x6e8, 0x6eb,
            0x6ec, 0x730, 0x732, 0x733, 0x735, 0x736, 0x73a, 0x73d, 0x73f, 0x740, 0x741, 0x743,
            0x745, 0x747, 0x749, 0x74a, 0x7eb, 0x7ec, 0x7ed, 0x7ee, 0x7ef, 0x7f0, 0x7f1, 0x7f3,
            0x816, 0x817, 0x818, 0x819, 0x81b, 0x81c, 0x81d, 0x81e, 0x81f, 0x820, 0x821, 0x822,
            0x823, 0x825, 0x826, 0x827, 0x829, 0x82a, 0x82b, 0x82c, 0x82d, 0x951, 0x953, 0x954,
            0xf82, 0xf83, 0xf86, 0xf87, 0x135d, 0x135e, 0x135f, 0x17dd, 0x193a, 0x1a17, 0x1a75, 0x1a76,
            0x1a77, 0x1a78, 0x1a79, 0x1a7a, 0x1a7b, 0x1a7c, 0x1b6b, 0x1b6d, 0x1b6e, 0x1b6f, 0x1b70, 0x1b71,
            0x1b72, 0x1b73, 0x1cd0, 0x1cd1, 0x1cd2, 0x1cda, 0x1cdb, 0x1ce0, 0x1dc0, 0x1dc1, 0x1dc3, 0x1dc4,
            0x1dc5, 0x1dc6, 0x1dc7, 0x1dc8, 0x1dc9, 0x1dcb, 0x1dcc, 0x1dd1, 0x1dd2, 0x1dd3, 0x1dd4, 0x1dd5,
            0x1dd6, 0x1dd7, 0x1dd8, 0x1dd9, 0x1dda, 0x1ddb, 0x1ddc, 0x1ddd, 0x1dde, 0x1ddf, 0x1de0, 0x1de1,
            0x1de2, 0x1de3, 0x1de4, 0x1de5, 0x1de6, 0x1dfe, 0x20d0, 0x20d1, 0x20d4, 0x20d5, 0x20d6, 0x20d7,
            0x20db, 0x20dc, 0x20e1, 0x20e7, 0x20e9, 0x20f0, 0x2cef, 0x2cf0, 0x2cf1, 0x2de0, 0x2de1, 0x2de2,
            0x2de3, 0x2de4, 0x2de5, 0x2de6, 0x2de7, 0x2de8, 0x2de9, 0x2dea, 0x2deb, 0x2dec, 0x2ded, 0x2dee,
            0x2def, 0x2df0, 0x2df1, 0x2df2, 0x2df3, 0x2df4, 0x2df5, 0x2df6, 0x2df7, 0x2df8, 0x2df9, 0x2dfa,
            0x2dfb, 0x2dfc, 0x2dfd, 0x2dfe, 0x2dff, 0xa66f, 0xa67c, 0xa67d, 0xa6f0, 0xa6f1, 0xa8e0, 0xa8e1,
            0xa8e2, 0xa8e3, 0xa8e4, 0xa8e5, 0xa8e6, 0xa8e7, 0xa8e8, 0xa8e9, 0xa8ea, 0xa8eb, 0xa8ec, 0xa8ed,
            0xa8ee, 0xa8ef, 0xa8f0, 0xa8f1, 0xaab0, 0xaab2, 0xaab3, 0xaab7, 0xaab8, 0xaabe, 0xaabf, 0xaac1,
            0xfe20, 0xfe21, 0xfe22, 0xfe23, 0xfe24, 0xfe25, 0xfe26, 0x10a0f, 0x10a38, 0x1d185, 0x1d186, 0x1d187,
            0x1d188, 0x1d189, 0x1d1aa, 0x1d1ab, 0x1d1ac, 0x1d1ad, 0x1d242, 0x1d243, 0x1d244,
        )

        private val DIACRITIC_MAP = HashMap<Int, Int>(DIACRITICS.size * 2).apply {
            for (i in DIACRITICS.indices) put(DIACRITICS[i], i)
        }

        fun diacriticIndex(cp: Int): Int = DIACRITIC_MAP[cp] ?: -1

        fun imageId(fgColor: Int, extra: IntArray?): Int {
            val low = when {
                Colors.isRgb(fgColor) -> Colors.value(fgColor)
                Colors.isPalette(fgColor) -> Colors.index(fgColor)
                else -> return -1
            }
            val msb = if (extra != null && extra.size >= 3) diacriticIndex(extra[2]) else -1
            return if (msb > 0) low or (msb shl 24) else low
        }
    }
}
