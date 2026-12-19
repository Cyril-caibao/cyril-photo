package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

// ---------------------------------------------------------------------------
// Baseline TIFF (uncompressed / PackBits decode, RGB / RGBA / CMYK / grayscale)
// ---------------------------------------------------------------------------

object TiffCodec {
    fun encode(bitmap: Bitmap, cmyk: Boolean = false): ByteArray {
        val w = bitmap.width; val h = bitmap.height
        val pixels = IntArray(w * h); bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val spp = if (cmyk) 4 else 4
        val data = ByteArray(w * h * spp)
        var o = 0
        for (p in pixels) {
            val a = Color.alpha(p); val r = Color.red(p); val g = Color.green(p); val b = Color.blue(p)
            if (cmyk) {
                val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
                val k = 1f - max(rf, max(gf, bf))
                if (k >= 0.9999f) {
                    data[o++] = 0.toByte(); data[o++] = 0.toByte(); data[o++] = 0.toByte(); data[o++] = 255.toByte()
                } else {
                    data[o++] = ((1f - rf - k) / (1f - k) * 255f).roundToInt().coerceIn(0, 255).toByte()
                    data[o++] = ((1f - gf - k) / (1f - k) * 255f).roundToInt().coerceIn(0, 255).toByte()
                    data[o++] = ((1f - bf - k) / (1f - k) * 255f).roundToInt().coerceIn(0, 255).toByte()
                    data[o++] = (k * 255f).roundToInt().coerceIn(0, 255).toByte()
                }
            } else {
                // CMYK field is also used for plain RGB TIFF with alpha via `cmyk=false`.
                data[o++] = r.toByte(); data[o++] = g.toByte(); data[o++] = b.toByte(); data[o++] = a.toByte()
            }
        }
        val entriesBase = if (cmyk) 10 else 11
        val ifdOffset = 8
        val ifdSize = 2 + entriesBase * 12 + 4
        val bitsOffset = ifdOffset + ifdSize
        val dataOffset = bitsOffset + 8
        val out = ByteArray(dataOffset + data.size)
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        bb.put('I'.code.toByte()); bb.put('I'.code.toByte()); bb.putShort(42); bb.putInt(ifdOffset)
        bb.position(ifdOffset); bb.putShort(entriesBase.toShort())
        fun entry(tag: Int, type: Int, count: Int, valueOrOffset: Int) {
            bb.putShort(tag.toShort()); bb.putShort(type.toShort()); bb.putInt(count); bb.putInt(valueOrOffset)
        }
        fun shortEntry(tag: Int, v: Int) { bb.putShort(tag.toShort()); bb.putShort(3); bb.putInt(1); bb.putShort(v.toShort()); bb.putShort(0) }
        entry(256, 4, 1, w); entry(257, 4, 1, h)
        entry(258, 3, 4, bitsOffset) // BitsPerSample offset filled below
        shortEntry(259, 1) // no compression
        shortEntry(262, if (cmyk) 5 else 2)
        entry(273, 4, 1, dataOffset)
        shortEntry(277, spp)
        entry(278, 4, 1, h)
        entry(279, 4, 1, data.size)
        shortEntry(284, 1)
        if (!cmyk) { // ExtraSamples: unassociated alpha
            bb.putShort(338.toShort()); bb.putShort(3); bb.putInt(1); bb.putShort(2); bb.putShort(0)
        }
        bb.putInt(0) // next IFD
        bb.position(bitsOffset)
        repeat(4) { bb.putShort(8) }
        bb.position(dataOffset); bb.put(data)
        return out
    }

    fun decode(bytes: ByteArray): Bitmap? {
        try {
            if (bytes.size < 8) return null
            val order = if (bytes[0] == 'I'.code.toByte() && bytes[1] == 'I'.code.toByte()) ByteOrder.LITTLE_ENDIAN
            else if (bytes[0] == 'M'.code.toByte() && bytes[1] == 'M'.code.toByte()) ByteOrder.BIG_ENDIAN else return null
            val bb = ByteBuffer.wrap(bytes).order(order)
            if ((bb.getShort(2).toInt() and 0xFFFF) != 42) return null
            val ifd = bb.getInt(4)
            if (ifd <= 0 || ifd + 2 > bytes.size) return null
            val count = bb.getShort(ifd).toInt() and 0xFFFF
            var w = 0; var h = 0; var bits = 8; var compression = 1; var photo = 2; var spp = 4
            var offsets = intArrayOf(); var counts = intArrayOf()
            fun readArray(entryPos: Int, type: Int, n: Int): IntArray {
                val size = when (type) { 3 -> 2; 4 -> 4; 1 -> 1; else -> 4 }
                val base = if (n * size <= 4) entryPos + 8 else bb.getInt(entryPos + 8)
                return IntArray(n) { i ->
                    when (type) {
                        3 -> bb.getShort(base + i * 2).toInt() and 0xFFFF
                        1 -> bytes[base + i].toInt() and 0xFF
                        else -> bb.getInt(base + i * 4)
                    }
                }
            }
            for (i in 0 until count) {
                val e = ifd + 2 + i * 12
                val tag = bb.getShort(e).toInt() and 0xFFFF
                val type = bb.getShort(e + 2).toInt() and 0xFFFF
                val n = bb.getInt(e + 4)
                when (tag) {
                    256 -> w = bb.getInt(e + 8)
                    257 -> h = bb.getInt(e + 8)
                    258 -> bits = readArray(e, type, min(n, 4))[0]
                    259 -> compression = bb.getShort(e + 8).toInt() and 0xFFFF
                    262 -> photo = bb.getShort(e + 8).toInt() and 0xFFFF
                    273 -> offsets = readArray(e, type, n)
                    277 -> spp = bb.getShort(e + 8).toInt() and 0xFFFF
                    279 -> counts = readArray(e, type, n)
                }
            }
            if (w <= 0 || h <= 0 || w > 12000 || h > 12000 || bits != 8 || (compression != 1 && compression != 32773)) return null
            if (photo == 5) { if (spp < 4) return null } else if (photo == 1 || photo == 0) { if (spp < 1) return null } else if (spp < 3) return null
            val raw = ByteArray(w * h * spp)
            var dst = 0
            for (s in offsets.indices) {
                val off = offsets[s]
                val cnt = counts.getOrElse(s) { 0 }
                if (off < 0 || cnt < 0 || off + cnt > bytes.size) continue
                if (compression == 1) {
                    val take = min(cnt, raw.size - dst)
                    System.arraycopy(bytes, off, raw, dst, take); dst += take
                } else {
                    var p = off; val end = off + cnt
                    while (p < end && dst < raw.size) {
                        val n = bytes[p++].toInt()
                        when {
                            n >= 0 -> { val take = min(n + 1, min(end - p, raw.size - dst)); System.arraycopy(bytes, p, raw, dst, take); p += n + 1; dst += take }
                            n != -128 -> { if (p >= end || dst >= raw.size) break; val v = bytes[p++]; repeat((1 - n).coerceAtMost(raw.size - dst)) { raw[dst++] = v } }
                        }
                    }
                }
                if (dst >= raw.size) break
            }
            val out = IntArray(w * h)
            fun u(i: Int): Int = raw.getOrElse(i) { 0 }.toInt() and 0xFF
            for (i in 0 until w * h) {
                val b = i * spp
                out[i] = when (photo) {
                    5 -> {
                        val c = u(b) / 255f; val m = u(b + 1) / 255f; val y = u(b + 2) / 255f; val k = u(b + 3) / 255f
                        val r = ((1f - c) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        val g = ((1f - m) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        val bl = ((1f - y) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
                        Color.rgb(r, g, bl)
                    }
                    0, 1 -> {
                        val g0 = u(b); val g = if (photo == 0) 255 - g0 else g0
                        val a = if (spp >= 2) u(b + 1) else 255
                        Color.argb(a, g, g, g)
                    }
                    else -> {
                        val a = if (spp >= 4) u(b + 3) else 255
                        Color.argb(a, u(b), u(b + 1), u(b + 2))
                    }
                }
            }
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(out, 0, w, 0, 0, w, h)
            return bmp
        } catch (_: Throwable) { return null }
    }
}

// ---------------------------------------------------------------------------
// APNG encoder + decoder (our frames are full-canvas source-blend frames)
// ---------------------------------------------------------------------------

object ApngCodec {
    private val SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private fun int32(v: Int): ByteArray = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())
    private fun chunk(type: String, data: ByteArray): ByteArray {
        val t = type.toByteArray(Charsets.US_ASCII)
        val crc = CRC32().apply { update(t); update(data) }.value.toInt()
        return ByteArrayOutputStream().apply { write(int32(data.size)); write(t); write(data); write(int32(crc)) }.toByteArray()
    }
    private fun readInt(bb: ByteArray, p: Int): Int = ((bb[p].toInt() and 0xFF) shl 24) or ((bb[p + 1].toInt() and 0xFF) shl 16) or ((bb[p + 2].toInt() and 0xFF) shl 8) or (bb[p + 3].toInt() and 0xFF)

    private data class PngParts(val ihdr: ByteArray, val idats: List<ByteArray>, val width: Int, val height: Int)
    private fun parsePng(png: ByteArray): PngParts? {
        if (png.size < 33) return null
        for (i in 0..7) if (png[i] != SIG[i]) return null
        var p = 8; var ihdr: ByteArray? = null; val ids = ArrayList<ByteArray>(); var w = 0; var h = 0
        while (p + 12 <= png.size) {
            val len = readInt(png, p); if (len < 0 || p + 12 + len > png.size) break
            val type = String(png, p + 4, 4, Charsets.US_ASCII)
            val data = png.copyOfRange(p + 8, p + 8 + len)
            if (type == "IHDR") { ihdr = data; w = readInt(data, 0); h = readInt(data, 4) }
            else if (type == "IDAT") ids += data
            else if (type == "IEND") break
            p += 12 + len
        }
        if (ihdr == null || ids.isEmpty()) return null
        return PngParts(ihdr, ids, w, h)
    }

    fun encode(frames: List<Bitmap>, delayMs: Int = 200): ByteArray {
        require(frames.isNotEmpty())
        val baseW = frames[0].width; val baseH = frames[0].height
        val delay = delayMs.coerceIn(10, 65535)
        val out = ByteArrayOutputStream()
        out.write(SIG)
        var seq = 0
        frames.forEachIndexed { index, frame ->
            val bmp = if (frame.width == baseW && frame.height == baseH) frame else resizeBitmapTo(frame, baseW, baseH)
            val png = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            val parts = parsePng(png) ?: error("PNG encode failed")
            if (index == 0) {
                out.write(chunk("IHDR", parts.ihdr))
                val actl = ByteArrayOutputStream().apply { write(int32(frames.size)); write(int32(0)) }.toByteArray()
                out.write(chunk("acTL", actl))
            }
            val fctl = ByteBuffer.allocate(26).order(ByteOrder.BIG_ENDIAN).apply {
                putInt(seq++); putInt(baseW); putInt(baseH); putInt(0); putInt(0)
                putShort(delay.toShort()); putShort(1000.toShort()); put(1); put(0)
            }.array()
            out.write(chunk("fcTL", fctl))
            if (index == 0) {
                parts.idats.forEach { out.write(chunk("IDAT", it)) }
            } else {
                parts.idats.forEach { idat ->
                    val fdat = ByteArrayOutputStream().apply { write(int32(seq++)); write(idat) }.toByteArray()
                    out.write(chunk("fdAT", fdat))
                }
            }
        }
        out.write(chunk("IEND", ByteArray(0)))
        return out.toByteArray()
    }

    fun decodeFrames(bytes: ByteArray): List<Bitmap> {
        try {
            if (bytes.size < 33 || bytes[0] != SIG[0]) return emptyList()
            var p = 8; var ihdr: ByteArray? = null
            var sawActl = false
            val frames = ArrayList<Bitmap>()
            var currentFctl: ByteArray? = null
            val currentIdat = ArrayList<ByteArray>()
            fun flush() {
                val h = ihdr ?: return
                if (currentIdat.isEmpty()) return
                val png = ByteArrayOutputStream().apply {
                    write(SIG); write(chunk("IHDR", h)); currentIdat.forEach { write(chunk("IDAT", it)) }; write(chunk("IEND", ByteArray(0)))
                }.toByteArray()
                BitmapFactory.decodeByteArray(png, 0, png.size)?.let { frames += it }
                currentIdat.clear()
            }
            while (p + 12 <= bytes.size) {
                val len = readInt(bytes, p); if (len < 0 || p + 12 + len > bytes.size) break
                val type = String(bytes, p + 4, 4, Charsets.US_ASCII)
                val data = bytes.copyOfRange(p + 8, p + 8 + len)
                when (type) {
                    "IHDR" -> ihdr = data
                    "acTL" -> sawActl = true
                    "fcTL" -> { flush(); currentFctl = data }
                    "IDAT" -> if (!sawActl || currentFctl != null || frames.isEmpty()) currentIdat += data
                    "fdAT" -> if (len > 4) currentIdat += data.copyOfRange(4, data.size)
                    "IEND" -> { flush(); break }
                }
                p += 12 + len
            }
            flush()
            return frames
        } catch (_: Throwable) { return emptyList() }
    }
}

// ---------------------------------------------------------------------------
// SVG vector trace (palette posterize + exact grid boundary loops)
// ---------------------------------------------------------------------------

object SvgTracer {
    private fun hex(c: Int): String = String.format("#%02X%02X%02X", Color.red(c), Color.green(c), Color.blue(c))

    fun trace(src: Bitmap, colors: Int = 10, maxSide: Int = 96): String {
        val scale = min(1f, maxSide.toFloat() / max(src.width, src.height))
        val cols = max(1, (src.width * scale).roundToInt())
        val rows = max(1, (src.height * scale).roundToInt())
        val small = resizeBitmapTo(src, cols, rows)
        val px = IntArray(cols * rows); small.getPixels(px, 0, cols, 0, 0, cols, rows)
        val palette = extractPalette(small, colors.coerceIn(2, 32))
        val pal = palette.map { intArrayOf(Color.red(it), Color.green(it), Color.blue(it)) }
        fun nearest(c: Int): Int {
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            var best = 0; var bd = Int.MAX_VALUE
            for (i in pal.indices) {
                val dr = r - pal[i][0]; val dg = g - pal[i][1]; val db = b - pal[i][2]
                val d = dr * dr + dg * dg + db * db
                if (d < bd) { bd = d; best = i }
            }
            return best
        }
        val grid = IntArray(cols * rows) { nearest(px[it]) }
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 $cols $rows\" width=\"${src.width}\" height=\"${src.height}\" shape-rendering=\"crispEdges\">\n")
        for (ci in pal.indices) {
            // Directed cell boundary edges (clockwise around this colour's cells).
            val edges = HashMap<Long, ArrayList<Long>>()
            fun point(x: Int, y: Int): Long = (x.toLong() shl 32) or (y.toLong() and 0xFFFFFFFFL)
            fun add(x1: Int, y1: Int, x2: Int, y2: Int) {
                edges.getOrPut(point(x1, y1)) { ArrayList() }.add(point(x2, y2))
            }
            fun at(x: Int, y: Int): Int = if (x < 0 || y < 0 || x >= cols || y >= rows) -1 else grid[y * cols + x]
            for (y in 0 until rows) for (x in 0 until cols) {
                if (grid[y * cols + x] != ci) continue
                if (at(x, y - 1) != ci) add(x, y, x + 1, y)
                if (at(x + 1, y) != ci) add(x + 1, y, x + 1, y + 1)
                if (at(x, y + 1) != ci) add(x + 1, y + 1, x, y + 1)
                if (at(x - 1, y) != ci) add(x, y + 1, x, y)
            }
            if (edges.isEmpty()) continue
            val paths = ArrayList<String>()
            while (edges.isNotEmpty()) {
                val startEntry = edges.entries.firstOrNull() ?: break
                val start = startEntry.key
                var cur = startEntry.value.removeAt(startEntry.value.size - 1)
                if (startEntry.value.isEmpty()) edges.remove(start)
                val pts = ArrayList<Pair<Int, Int>>()
                fun push(p: Long) { pts += (p ushr 32).toInt() to (p and 0xFFFFFFFFL).toInt() }
                push(start)
                var guard = 0
                while (cur != start && guard++ < cols * rows * 4 + 16) {
                    push(cur)
                    val list = edges[cur] ?: break
                    val nxt = list.removeAt(list.size - 1)
                    if (list.isEmpty()) edges.remove(cur)
                    cur = nxt
                }
                if (pts.size >= 3) {
                    // Drop collinear grid vertices.
                    val simp = ArrayList<Pair<Int, Int>>()
                    for (i in pts.indices) {
                        val a = pts[(i - 1 + pts.size) % pts.size]; val b = pts[i]; val c = pts[(i + 1) % pts.size]
                        if ((b.first - a.first).toLong() * (c.second - b.second) != (b.second - a.second).toLong() * (c.first - b.first)) simp += b
                    }
                    if (simp.size >= 3) {
                        paths += "M" + simp.joinToString(" ") { "${it.first} ${it.second}" } + "Z"
                    }
                }
            }
            if (paths.isNotEmpty()) sb.append("  <path fill=\"${hex(palette[ci])}\" d=\"${paths.joinToString(" ")}\"/>\n")
        }
        sb.append("</svg>\n")
        return sb.toString()
    }
}

// ---------------------------------------------------------------------------
// Multi-page PDF writer (JPEG DCTDecode pages, same lightweight writer style)
// ---------------------------------------------------------------------------

object PdfWriter {
    fun encode(bitmaps: List<Bitmap>, jpegQuality: Int = 90): ByteArray {
        require(bitmaps.isNotEmpty())
        val out = ByteArrayOutputStream()
        fun w(s: String) = out.write(s.toByteArray(Charsets.ISO_8859_1))
        w("%PDF-1.4\n%\u00E2\u00E3\u00CF\u00D3\n")
        val n = bitmaps.size
        val offsets = HashMap<Int, Int>()
        fun startObj(id: Int) { offsets[id] = out.size(); w("$id 0 obj\n") }
        fun endObj() = w("endobj\n")
        startObj(1); w("<< /Type /Catalog /Pages 2 0 R >>\n"); endObj()
        startObj(2)
        val kids = (0 until n).joinToString(" ") { "${3 + it * 3} 0 R" }
        w("<< /Type /Pages /Kids [$kids] /Count $n >>\n"); endObj()
        for (i in 0 until n) {
            val bmp = bitmaps[i]
            val jpg = ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, jpegQuality.coerceIn(30, 100), it) }.toByteArray()
            val pageId = 3 + i * 3; val imgId = pageId + 1; val contentId = pageId + 2
            val pageW = 595f
            val pageH = (pageW * bmp.height / bmp.width).coerceAtLeast(1f)
            startObj(pageId)
            w("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${fmt(pageW)} ${fmt(pageH)}] /Resources << /XObject << /Im0 $imgId 0 R >> >> /Contents $contentId 0 R >>\n"); endObj()
            startObj(imgId)
            w("<< /Type /XObject /Subtype /Image /Width ${bmp.width} /Height ${bmp.height} /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpg.size} >>\nstream\n")
            out.write(jpg); w("\nendstream\n"); endObj()
            val content = "q ${fmt(pageW)} 0 0 ${fmt(pageH)} 0 0 cm /Im0 Do Q\n"
            startObj(contentId)
            w("<< /Length ${content.length} >>\nstream\n$content" + "endstream\n"); endObj()
        }
        val xref = out.size()
        val maxId = 2 + n * 3
        w("xref\n0 ${maxId + 1}\n0000000000 65535 f \n")
        for (id in 1..maxId) w(String.format("%010d 00000 n \n", offsets[id] ?: 0))
        w("trailer\n<< /Size ${maxId + 1} /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
        return out.toByteArray()
    }

    private fun fmt(v: Float): String = if (abs(v - v.roundToInt()) < 0.001f) v.roundToInt().toString() else String.format("%.2f", v)
}

// ---------------------------------------------------------------------------
// Colour-space conversion helpers: Lab / CMYK / RGB and CMYK TIFF export
// ---------------------------------------------------------------------------

object ColorSpaces {
    fun rgbToLab(r: Int, g: Int, b: Int): FloatArray {
        fun lin(v: Int): Float { val x = v / 255f; return if (x <= 0.04045f) x / 12.92f else Math.pow(((x + 0.055) / 1.055), 2.4).toFloat() }
        val R = lin(r); val G = lin(g); val B = lin(b)
        val x = (0.4124564f * R + 0.3575761f * G + 0.1804375f * B) / 0.95047f
        val y = 0.2126729f * R + 0.7151522f * G + 0.0721750f * B
        val z = (0.0193339f * R + 0.1191920f * G + 0.9503041f * B) / 1.08883f
        fun f(t: Float): Float = if (t > 0.008856f) Math.cbrt(t.toDouble()).toFloat() else 7.787f * t + 16f / 116f
        val fx = f(x); val fy = f(y); val fz = f(z)
        return floatArrayOf(116f * fy - 16f, 500f * (fx - fy), 200f * (fy - fz))
    }

    fun rgbToCmyk(r: Int, g: Int, b: Int): FloatArray {
        val rf = r / 255f; val gf = g / 255f; val bf = b / 255f
        val k = 1f - max(rf, max(gf, bf))
        if (k >= 0.9999f) return floatArrayOf(0f, 0f, 0f, 1f)
        return floatArrayOf((1f - rf - k) / (1f - k), (1f - gf - k) / (1f - k), (1f - bf - k) / (1f - k), k)
    }

    fun cmykToRgb(c: Float, m: Float, y: Float, k: Float): Int {
        val r = ((1f - c) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
        val g = ((1f - m) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
        val b = ((1f - y) * (1f - k) * 255f).roundToInt().coerceIn(0, 255)
        return Color.rgb(r, g, b)
    }

    /** Average Lab / CMYK read-outs plus a soft-proof CMYK preview (display approximation). */
    fun report(bitmap: Bitmap): String {
        val stepX = max(1, bitmap.width / 64); val stepY = max(1, bitmap.height / 64)
        var n = 0; var l = 0f; var a = 0f; var b = 0f
        var c = 0f; var m = 0f; var y = 0f; var k = 0f
        var yy = 0
        while (yy < bitmap.height) {
            var xx = 0
            while (xx < bitmap.width) {
                val p = bitmap.getPixel(xx, yy)
                val lab = rgbToLab(Color.red(p), Color.green(p), Color.blue(p))
                val cmyk = rgbToCmyk(Color.red(p), Color.green(p), Color.blue(p))
                l += lab[0]; a += lab[1]; b += lab[2]
                c += cmyk[0]; m += cmyk[1]; y += cmyk[2]; k += cmyk[3]; n++
                xx += stepX
            }
            yy += stepY
        }
        if (n == 0) return ""
        val labAvg = String.format("Lab  L* %.1f  a* %.1f  b* %.1f", l / n, a / n, b / n)
        val cmykAvg = String.format("CMYK  C %.0f%%  M %.0f%%  Y %.0f%%  K %.0f%%", c / n * 100, m / n * 100, y / n * 100, k / n * 100)
        return "$labAvg\n$cmykAvg\n\n" + String.format("Lab uses D65 white point, sRGB → XYZ → Lab.\nCMYK uses GCR max-black generation; export writes a real CMYK TIFF.")
    }

    fun cmykProof(bitmap: Bitmap): Bitmap {
        val w = bitmap.width; val h = bitmap.height
        val px = IntArray(w * h); bitmap.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val p = px[i]
            val cmyk = rgbToCmyk(Color.red(p), Color.green(p), Color.blue(p))
            val r = cmykToRgb(cmyk[0], cmyk[1], cmyk[2], cmyk[3])
            px[i] = Color.argb(Color.alpha(p), Color.red(r), Color.green(r), Color.blue(r))
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }
}
