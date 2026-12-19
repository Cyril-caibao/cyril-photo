package app.concat.editor.ui.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.graphics.pdf.PdfDocument
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Image Toolbox (T8RIN/ImageToolbox) capability set, implemented natively over Android Bitmap. */

enum class ToolboxLook { Original, Grayscale, Sepia, Invert, HighContrast, Warm, Cool, Vivid, Vignette, Posterize, Threshold, Solarize, Vintage }

enum class WatermarkPosition { TopLeft, TopCenter, TopRight, Center, BottomLeft, BottomCenter, BottomRight, Tiled }

enum class ToolboxBlend { Average, Lighten, Darken, Screen, Difference }

enum class ScanMode { ColorEnhance, Grayscale, BlackWhite }

enum class TextureKind { Marble, Wood, Clouds }

enum class CropRatio(val ratio: Float) {
    Square(1f), R4x3(4f / 3f), R3x4(3f / 4f), R16x9(16f / 9f), R9x16(9f / 16f)
}

fun copyBitmap(src: Bitmap): Bitmap = src.copy(Bitmap.Config.ARGB_8888, true)

fun resizeBitmapTo(src: Bitmap, width: Int, height: Int): Bitmap {
    val w = width.coerceIn(1, 8192)
    val h = height.coerceIn(1, 8192)
    if (w == src.width && h == src.height) return copyBitmap(src)
    val scaled = Bitmap.createScaledBitmap(src, w, h, true)
    val safe = if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true)
    if (scaled !== src && scaled !== safe && !scaled.isRecycled) scaled.recycle()
    return safe
}

fun resizeBitmapByPercent(src: Bitmap, percent: Float): Bitmap {
    val scale = percent.coerceIn(5f, 400f) / 100f
    return resizeBitmapTo(src, (src.width * scale).roundToInt().coerceAtLeast(1), (src.height * scale).roundToInt().coerceAtLeast(1))
}

fun fitBitmapWithin(src: Bitmap, maxSide: Int): Bitmap {
    val longSide = max(src.width, src.height)
    if (longSide <= maxSide || maxSide <= 0) return copyBitmap(src)
    val scale = maxSide.toFloat() / longSide
    return resizeBitmapTo(src, (src.width * scale).roundToInt().coerceAtLeast(1), (src.height * scale).roundToInt().coerceAtLeast(1))
}

fun cropCenterBitmap(src: Bitmap, ratio: Float): Bitmap {
    if (ratio <= 0f) return copyBitmap(src)
    val w = src.width.toFloat()
    val h = src.height.toFloat()
    var cw = w
    var ch = h
    if (w / h > ratio) cw = h * ratio else ch = w / ratio
    val left = ((w - cw) / 2f).roundToInt().coerceIn(0, src.width - 1)
    val top = ((h - ch) / 2f).roundToInt().coerceIn(0, src.height - 1)
    val cwI = cw.roundToInt().coerceIn(1, src.width - left)
    val chI = ch.roundToInt().coerceIn(1, src.height - top)
    return Bitmap.createBitmap(src, left, top, cwI, chI).copy(Bitmap.Config.ARGB_8888, true)
}

private fun clamp8(v: Float): Int = v.roundToInt().coerceIn(0, 255)

fun applyToolboxLook(src: Bitmap, look: ToolboxLook): Bitmap {
    if (look == ToolboxLook.Original) return copyBitmap(src)
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val cx = (w - 1) / 2f
    val cy = (h - 1) / 2f
    val maxR = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
    for (i in pixels.indices) {
        val c = pixels[i]
        val a = Color.alpha(c)
        val r = Color.red(c).toFloat()
        val g = Color.green(c).toFloat()
        val b = Color.blue(c).toFloat()
        var nr = r; var ng = g; var nb = b
        when (look) {
            ToolboxLook.Grayscale -> { val y = 0.299f * r + 0.587f * g + 0.114f * b; nr = y; ng = y; nb = y }
            ToolboxLook.Sepia -> {
                nr = 0.393f * r + 0.769f * g + 0.189f * b
                ng = 0.349f * r + 0.686f * g + 0.168f * b
                nb = 0.272f * r + 0.534f * g + 0.131f * b
            }
            ToolboxLook.Invert -> { nr = 255f - r; ng = 255f - g; nb = 255f - b }
            ToolboxLook.HighContrast -> {
                nr = (r - 128f) * 1.45f + 128f
                ng = (g - 128f) * 1.45f + 128f
                nb = (b - 128f) * 1.45f + 128f
            }
            ToolboxLook.Warm -> { nr = r * 1.08f + 8f; ng = g * 1.02f; nb = b * 0.88f }
            ToolboxLook.Cool -> { nr = r * 0.88f; ng = g * 1.02f + 4f; nb = b * 1.10f + 10f }
            ToolboxLook.Vivid -> {
                val y = 0.299f * r + 0.587f * g + 0.114f * b
                nr = (y + (r - y) * 1.45f - 128f) * 1.08f + 128f
                ng = (y + (g - y) * 1.45f - 128f) * 1.08f + 128f
                nb = (y + (b - y) * 1.45f - 128f) * 1.08f + 128f
            }
            ToolboxLook.Vignette -> {
                val x = (i % w) - cx
                val y = (i / w) - cy
                val dist = sqrt(x * x + y * y) / maxR
                val f = (1f - 0.28f * dist * dist).coerceIn(0.25f, 1f)
                nr = r * f; ng = g * f; nb = b * f
            }
            ToolboxLook.Posterize -> {
                val levels = 3f
                nr = (r / 255f * levels).roundToInt() / levels * 255f
                ng = (g / 255f * levels).roundToInt() / levels * 255f
                nb = (b / 255f * levels).roundToInt() / levels * 255f
            }
            ToolboxLook.Threshold -> {
                val y = 0.299f * r + 0.587f * g + 0.114f * b
                val v = if (y > 127f) 255f else 0f
                nr = v; ng = v; nb = v
            }
            ToolboxLook.Solarize -> {
                nr = if (r > 128f) 255f - r else r
                ng = if (g > 128f) 255f - g else g
                nb = if (b > 128f) 255f - b else b
            }
            ToolboxLook.Vintage -> {
                val sr = 0.393f * r + 0.769f * g + 0.189f * b
                val sg = 0.349f * r + 0.686f * g + 0.168f * b
                val sb = 0.272f * r + 0.534f * g + 0.131f * b
                nr = sr * 0.86f + 18f
                ng = sg * 0.84f + 14f
                nb = sb * 0.78f + 10f
            }
            ToolboxLook.Original -> {}
        }
        pixels[i] = Color.argb(a, clamp8(nr), clamp8(ng), clamp8(nb))
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}

fun pixelateBitmap(src: Bitmap, blockSize: Int): Bitmap {
    val block = blockSize.coerceIn(2, 256)
    if (block >= max(src.width, src.height)) return copyBitmap(src)
    val w = src.width
    val h = src.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    var by = 0
    while (by < h) {
        var bx = 0
        while (bx < w) {
            val ex = min(bx + block, w)
            val ey = min(by + block, h)
            var sr = 0L; var sg = 0L; var sb = 0L; var sa = 0L; var n = 0
            for (y in by until ey) {
                val row = y * w
                for (x in bx until ex) {
                    val c = pixels[row + x]
                    sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); n++
                }
            }
            val c = Color.argb((sa / n).toInt(), (sr / n).toInt(), (sg / n).toInt(), (sb / n).toInt())
            for (y in by until ey) {
                val row = y * w
                for (x in bx until ex) pixels[row + x] = c
            }
            bx += block
        }
        by += block
    }
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}

fun watermarkBitmap(
    src: Bitmap,
    text: String,
    sizePx: Float,
    opacity: Float,
    color: Int,
    position: WatermarkPosition,
): Bitmap {
    val out = copyBitmap(src)
    if (text.isBlank()) return out
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        alpha = (opacity.coerceIn(0.05f, 1f) * 255f).roundToInt()
        textSize = sizePx.coerceIn(8f, 400f)
        typeface = Typeface.DEFAULT_BOLD
    }
    val metrics = paint.fontMetrics
    val textW = paint.measureText(text)
    val pad = max(12f, src.width * 0.025f)
    val baselineH = metrics.descent - metrics.ascent
    if (position == WatermarkPosition.Tiled) {
        val stepX = max(textW * 1.35f, 64f)
        val stepY = max(baselineH * 3.2f, 48f)
        canvas.save()
        canvas.rotate(-28f, src.width / 2f, src.height / 2f)
        var y = -src.height * 0.35f
        while (y < src.height * 1.35f) {
            var x = -src.width * 0.35f
            while (x < src.width * 1.35f) {
                canvas.drawText(text, x, y, paint)
                x += stepX
            }
            y += stepY
        }
        canvas.restore()
        return out
    }
    val left = when (position) {
        WatermarkPosition.TopLeft, WatermarkPosition.BottomLeft -> pad
        WatermarkPosition.TopCenter, WatermarkPosition.Center, WatermarkPosition.BottomCenter -> (src.width - textW) / 2f
        else -> src.width - textW - pad
    }.coerceIn(0f, max(0f, src.width - textW))
    val top = when (position) {
        WatermarkPosition.TopLeft, WatermarkPosition.TopCenter, WatermarkPosition.TopRight -> pad - metrics.ascent
        WatermarkPosition.Center -> (src.height - baselineH) / 2f - metrics.ascent
        else -> src.height - pad - metrics.descent
    }.coerceIn(-metrics.ascent, src.height - metrics.descent)
    canvas.drawText(text, left, top, paint)
    return out
}

/** Extracts up to [count] visually distinct dominant colours from the bitmap. */
fun extractPalette(src: Bitmap, count: Int = 8): List<Int> {
    val want = count.coerceIn(2, 16)
    val w = src.width
    val h = src.height
    val step = max(1, max(w, h) / 160)
    val buckets = IntArray(4096)
    val sumR = LongArray(4096); val sumG = LongArray(4096); val sumB = LongArray(4096)
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val c = src.getPixel(x, y)
            if (Color.alpha(c) > 24) {
                val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
                val idx = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
                buckets[idx]++
                sumR[idx] += r; sumG[idx] += g; sumB[idx] += b
            }
            x += step
        }
        y += step
    }
    val order = buckets.indices.filter { buckets[it] > 0 }.sortedByDescending { buckets[it] }
    val picked = ArrayList<Int>(want)
    for (idx in order) {
        val n = buckets[idx].toLong().coerceAtLeast(1L)
        val c = Color.rgb((sumR[idx] / n).toInt(), (sumG[idx] / n).toInt(), (sumB[idx] / n).toInt())
        var distinct = true
        for (p in picked) {
            val dr = Color.red(p) - Color.red(c); val dg = Color.green(p) - Color.green(c); val db = Color.blue(p) - Color.blue(c)
            if (dr * dr + dg * dg + db * db < 1400) { distinct = false; break }
        }
        if (distinct) picked.add(c)
        if (picked.size >= want) break
    }
    // If the image is nearly flat, fill remaining slots with nearby shades.
    var fallback = 0
    while (picked.size < want && picked.isNotEmpty()) {
        val base = picked[fallback % picked.size]
        val delta = (fallback + 1) * 9
        picked.add(Color.rgb(
            (Color.red(base) + delta).coerceAtMost(255),
            (Color.green(base) - delta / 2).coerceIn(0, 255),
            (Color.blue(base) + delta / 3).coerceAtMost(255),
        ))
        fallback++
    }
    if (picked.isEmpty()) picked.add(Color.BLACK)
    return picked
}

fun paletteStripBitmap(colors: List<Int>, tile: Int = 96): Bitmap {
    val cols = min(colors.size.coerceAtLeast(1), 4)
    val rows = ceil(colors.size / cols.toFloat()).toInt().coerceAtLeast(1)
    val size = tile.coerceIn(24, 256)
    val out = Bitmap.createBitmap(cols * size, rows * size, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint()
    colors.forEachIndexed { i, c ->
        paint.color = c
        val x = (i % cols) * size
        val y = (i / cols) * size
        canvas.drawRect(x.toFloat(), y.toFloat(), (x + size).toFloat(), (y + size).toFloat(), paint)
    }
    return out
}

fun asciiArtString(src: Bitmap, cols: Int = 72, invert: Boolean = false): String {
    val c = cols.coerceIn(12, 200)
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0) return ""
    val cellW = w.toFloat() / c
    val rows = max(1, (h / (cellW * 1.9f)).roundToInt())
    val cellH = h.toFloat() / rows
    val chars = if (invert) "@%#*+=-:. " else " .:-=+*#%@"
    val scaled = if (max(w, h) > 500) fitBitmapWithin(src, 500) else null
    val bmp = scaled ?: src
    val sw = bmp.width.toFloat()
    val sh = bmp.height.toFloat()
    val sb = StringBuilder()
    for (r in 0 until rows) {
        for (col in 0 until c) {
            val x0 = (col * sw / c).toInt().coerceIn(0, bmp.width - 1)
            val x1 = (((col + 1) * sw / c).toInt()).coerceIn(x0 + 1, bmp.width)
            val y0 = (r * sh / rows).toInt().coerceIn(0, bmp.height - 1)
            val y1 = (((r + 1) * sh / rows).toInt()).coerceIn(y0 + 1, bmp.height)
            var sum = 0.0; var n = 0
            var y = y0
            val sy = max(1, (y1 - y0) / 4)
            while (y < y1) {
                var x = x0
                val sx = max(1, (x1 - x0) / 4)
                while (x < x1) {
                    val px = bmp.getPixel(x, y)
                    sum += (0.299 * Color.red(px) + 0.587 * Color.green(px) + 0.114 * Color.blue(px)) * (Color.alpha(px) / 255.0)
                    n++
                    x += sx
                }
                y += sy
            }
            val lum = if (n > 0) (sum / n).toFloat() else 0f
            val idx = ((lum / 255f) * (chars.length - 1)).roundToInt().coerceIn(0, chars.length - 1)
            sb.append(chars[idx])
        }
        sb.append('\n')
    }
    if (scaled != null) scaled.recycle()
    return sb.toString()
}

/** Text preview limit: Compose text layout chokes on multi-megabyte single-line Base64. */
fun base64PreviewText(text: String, maxChars: Int = 3000): String =
    if (text.length <= maxChars) text else text.take(maxChars.coerceAtLeast(64)) + "\n…"

fun imageToBase64(bitmap: Bitmap, format: ExportFormat = ExportFormat.Png, quality: Int = 90): String {
    val bytes = compressBitmapToBytes(bitmap, format, quality)
    return Base64.encodeToString(bytes, Base64.NO_WRAP)
}

fun base64ToBitmap(text: String): Bitmap? {
    val clean = text.trim().substringAfterLast(',', text.trim())
    if (clean.isEmpty()) return null
    return try {
        val bytes = Base64.decode(clean, Base64.DEFAULT)
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    } catch (_: Throwable) {
        null
    }
}

fun stitchBitmaps(bitmaps: List<Bitmap>, vertical: Boolean, spacing: Int, background: Int, align: Int = 0): Bitmap? {
    if (bitmaps.isEmpty()) return null
    val pad = spacing.coerceIn(0, 128)
    val w: Int
    val h: Int
    if (vertical) {
        w = bitmaps.maxOf { it.width }.coerceAtMost(8192)
        h = (bitmaps.sumOf { it.height } + pad * (bitmaps.size - 1)).coerceAtMost(8192)
    } else {
        w = (bitmaps.sumOf { it.width } + pad * (bitmaps.size - 1)).coerceAtMost(8192)
        h = bitmaps.maxOf { it.height }.coerceAtMost(8192)
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(background)
    var cursor = 0
    for (b in bitmaps) {
        val scale = if (vertical) min(1f, w.toFloat() / b.width) else min(1f, h.toFloat() / b.height)
        val dw = (b.width * scale).roundToInt().coerceAtLeast(1)
        val dh = (b.height * scale).roundToInt().coerceAtLeast(1)
        if (vertical) {
            val left = when (align) {
                1 -> 0f
                2 -> (w - dw).toFloat()
                else -> (w - dw) / 2f
            }
            canvas.drawBitmap(b, null, RectF(left, cursor.toFloat(), left + dw, cursor + dh.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            cursor += dh + pad
        } else {
            val top = when (align) {
                1 -> 0f
                2 -> (h - dh).toFloat()
                else -> (h - dh) / 2f
            }
            canvas.drawBitmap(b, null, RectF(cursor.toFloat(), top, cursor + dw.toFloat(), top + dh), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
            cursor += dw + pad
        }
    }
    return out
}

fun collageGridBitmap(bitmaps: List<Bitmap>, cols: Int, cellSize: Int, spacing: Int, background: Int): Bitmap? {
    if (bitmaps.isEmpty()) return null
    val c = cols.coerceIn(1, 6)
    val rows = ceil(bitmaps.size / c.toFloat()).toInt().coerceAtLeast(1)
    val cell = cellSize.coerceIn(64, 1024)
    val gap = spacing.coerceIn(0, 128)
    val w = c * cell + (c - 1) * gap
    val h = rows * cell + (rows - 1) * gap
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(background)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val clip = Path()
    bitmaps.forEachIndexed { i, b ->
        val left = (i % c) * (cell + gap)
        val top = (i / c) * (cell + gap)
        val dst = RectF(left.toFloat(), top.toFloat(), left + cell.toFloat(), top + cell.toFloat())
        val bw = b.width.toFloat(); val bh = b.height.toFloat()
        val scale = max(cell / bw, cell / bh)
        val sw = cell / scale; val sh = cell / scale
        val src = Rect(
            ((bw - sw) / 2f).roundToInt(), ((bh - sh) / 2f).roundToInt(),
            ((bw + sw) / 2f).roundToInt(), ((bh + sh) / 2f).roundToInt(),
        )
        canvas.save()
        clip.reset()
        clip.addRoundRect(dst, cell * 0.08f, cell * 0.08f, Path.Direction.CW)
        canvas.clipPath(clip)
        canvas.drawBitmap(b, src, dst, paint)
        canvas.restore()
    }
    return out
}

fun splitBitmap(src: Bitmap, rows: Int, cols: Int): List<Bitmap> {
    val r = rows.coerceIn(1, 10)
    val c = cols.coerceIn(1, 10)
    val out = ArrayList<Bitmap>(r * c)
    for (row in 0 until r) {
        val y0 = row * src.height / r
        val y1 = (row + 1) * src.height / r
        for (col in 0 until c) {
            val x0 = col * src.width / c
            val x1 = (col + 1) * src.width / c
            if (x1 > x0 && y1 > y0) {
                out.add(Bitmap.createBitmap(src, x0, y0, x1 - x0, y1 - y0).copy(Bitmap.Config.ARGB_8888, true))
            }
        }
    }
    return out
}

fun tilePatternBitmap(src: Bitmap, cols: Int, rows: Int): Bitmap {
    val c = cols.coerceIn(1, 8)
    val r = rows.coerceIn(1, 8)
    val tileW = (src.width.coerceAtLeast(1)).coerceAtMost(1600 / c)
    val tileH = (src.height.coerceAtLeast(1)).coerceAtMost(1600 / r)
    val out = Bitmap.createBitmap(tileW * c, tileH * r, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val tile = if (src.width == tileW && src.height == tileH) src else resizeBitmapTo(src, tileW, tileH)
    for (row in 0 until r) for (col in 0 until c) {
        canvas.drawBitmap(tile, (col * tileW).toFloat(), (row * tileH).toFloat(), null)
    }
    if (tile !== src) tile.recycle()
    return out
}

fun blendBitmaps(bitmaps: List<Bitmap>, blend: ToolboxBlend): Bitmap? {
    if (bitmaps.isEmpty()) return null
    val first = bitmaps.first()
    val w = first.width
    val h = first.height
    val frames = bitmaps.map { if (it.width == w && it.height == h) it else resizeBitmapTo(it, w, h) }
    val outPixels = IntArray(w * h)
    for (y in 0 until h) for (x in 0 until w) {
        var ra = 0L; var ga = 0L; var ba = 0L; var aa = 0L
        var maxR = 0; var maxG = 0; var maxB = 0
        var minR = 255; var minG = 255; var minB = 255
        var scrR = 0; var scrG = 0; var scrB = 0
        var difR = 0; var difG = 0; var difB = 0
        for (f in frames) {
            val c = f.getPixel(x, y)
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c); val a = Color.alpha(c)
            ra += r; ga += g; ba += b; aa += a
            if (r > maxR) maxR = r; if (g > maxG) maxG = g; if (b > maxB) maxB = b
            if (r < minR) minR = r; if (g < minG) minG = g; if (b < minB) minB = b
            scrR += r; scrG += g; scrB += b
            if (f === frames.first()) { difR = r; difG = g; difB = b }
        }
        val n = frames.size
        val c = when (blend) {
            ToolboxBlend.Average -> Color.argb((aa / n).toInt(), (ra / n).toInt(), (ga / n).toInt(), (ba / n).toInt())
            ToolboxBlend.Lighten -> Color.argb((aa / n).toInt(), maxR, maxG, maxB)
            ToolboxBlend.Darken -> Color.argb((aa / n).toInt(), minR, minG, minB)
            ToolboxBlend.Screen -> {
                val sr = (scrR / n.toFloat()).roundToInt().coerceIn(0, 255)
                val sg = (scrG / n.toFloat()).roundToInt().coerceIn(0, 255)
                val sb = (scrB / n.toFloat()).roundToInt().coerceIn(0, 255)
                Color.argb((aa / n).toInt(), sr, sg, sb)
            }
            ToolboxBlend.Difference -> {
                val last = frames.last().getPixel(x, y)
                Color.argb((aa / n).toInt(), abs(difR - Color.red(last)), abs(difG - Color.green(last)), abs(difB - Color.blue(last)))
            }
        }
        outPixels[y * w + x] = c
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(outPixels, 0, w, 0, 0, w, h)
    for (f in frames) if (f !== first && f !in bitmaps) f.recycle()
    return out
}

fun documentScanBitmap(src: Bitmap, mode: ScanMode, threshold: Int = 150): Bitmap {
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val t = threshold.coerceIn(0, 255)
    for (i in pixels.indices) {
        val c = pixels[i]
        val a = Color.alpha(c)
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        val lum = (0.299f * r + 0.587f * g + 0.114f * b).roundToInt().coerceIn(0, 255)
        pixels[i] = when (mode) {
            ScanMode.ColorEnhance -> {
                val boost = ((lum - 128) * 1.35f + 128f)
                val f = if (lum == 0) 1f else boost / lum
                Color.argb(a, clamp8(r * f), clamp8(g * f), clamp8(b * f))
            }
            ScanMode.Grayscale -> {
                val v = ((lum - 128) * 1.3f + 132f).roundToInt().coerceIn(0, 255)
                Color.argb(a, v, v, v)
            }
            ScanMode.BlackWhite -> {
                val v = if (lum >= t) 255 else 0
                Color.argb(a, v, v, v)
            }
        }
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}

fun noiseBitmap(w: Int, h: Int, intensity: Float, monochrome: Boolean, seed: Int = 1): Bitmap {
    val width = w.coerceIn(16, 2048)
    val height = h.coerceIn(16, 2048)
    val k = intensity.coerceIn(0f, 1f)
    val rnd = Random(seed)
    val pixels = IntArray(width * height)
    for (i in pixels.indices) {
        val base = 128f
        val spread = 127f * k
        if (monochrome) {
            val v = (base + (rnd.nextFloat() * 2f - 1f) * spread).roundToInt().coerceIn(0, 255)
            pixels[i] = Color.rgb(v, v, v)
        } else {
            val r = (base + (rnd.nextFloat() * 2f - 1f) * spread).roundToInt().coerceIn(0, 255)
            val g = (base + (rnd.nextFloat() * 2f - 1f) * spread).roundToInt().coerceIn(0, 255)
            val b = (base + (rnd.nextFloat() * 2f - 1f) * spread).roundToInt().coerceIn(0, 255)
            pixels[i] = Color.rgb(r, g, b)
        }
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

fun gradientBitmap(w: Int, h: Int, colorA: Int, colorB: Int, angleDeg: Float, radial: Boolean): Bitmap {
    val width = w.coerceIn(16, 2048)
    val height = h.coerceIn(16, 2048)
    val pixels = IntArray(width * height)
    val a = Color.red(colorA); val ag = Color.green(colorA); val ab = Color.blue(colorA)
    val br = Color.red(colorB); val bg = Color.green(colorB); val bb = Color.blue(colorB)
    val rad = Math.toRadians(angleDeg.toDouble())
    val dx = cos(rad).toFloat(); val dy = sin(rad).toFloat()
    val cx = width / 2f; val cy = height / 2f
    val maxR = sqrt(cx * cx + cy * cy).coerceAtLeast(1f)
    for (y in 0 until height) for (x in 0 until width) {
        val t = if (radial) {
            val rx = x - cx; val ry = y - cy
            (sqrt(rx * rx + ry * ry) / maxR).coerceIn(0f, 1f)
        } else {
            val px = (x - cx) / width; val py = (y - cy) / height
            (0.5f + (px * dx + py * dy)).coerceIn(0f, 1f)
        }
        pixels[y * width + x] = Color.rgb(
            (a + (br - a) * t).roundToInt(),
            (ag + (bg - ag) * t).roundToInt(),
            (ab + (bb - ab) * t).roundToInt(),
        )
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

private fun hsvColor(h: Float, s: Float, v: Float): Int {
    val hh = (((h % 360f) + 360f) % 360f) / 60f
    val c = v * s
    val x = c * (1f - abs(hh % 2f - 1f))
    val m = v - c
    var r = 0f; var g = 0f; var b = 0f
    when (hh.toInt().coerceIn(0, 5)) {
        0 -> { r = c; g = x }
        1 -> { r = x; g = c }
        2 -> { g = c; b = x }
        3 -> { g = x; b = c }
        4 -> { r = x; b = c }
        else -> { r = c; b = x }
    }
    return Color.rgb(clamp8((r + m) * 255f), clamp8((g + m) * 255f), clamp8((b + m) * 255f))
}

fun fractalBitmap(w: Int, h: Int, iterations: Int, paletteShift: Float, julia: Boolean): Bitmap {
    val width = w.coerceIn(32, 1024)
    val height = h.coerceIn(32, 1024)
    val maxIter = iterations.coerceIn(16, 300)
    val pixels = IntArray(width * height)
    val minDim = min(width, height).toFloat()
    for (py in 0 until height) for (px in 0 until width) {
        var zx = (px - width / 2f) * 3.2f / minDim - (if (julia) 0f else 0.5f)
        var zy = (py - height / 2f) * 3.2f / minDim
        val cx = if (julia) -0.7269f else zx
        val cy = if (julia) 0.1889f else zy
        var i = 0
        var z2 = zx * zx + zy * zy
        while (i < maxIter && z2 <= 4f) {
            val nx = zx * zx - zy * zy + cx
            zy = 2f * zx * zy + cy
            zx = nx
            z2 = zx * zx + zy * zy
            i++
        }
        val idx = py * width + px
        if (i >= maxIter) {
            pixels[idx] = Color.BLACK
        } else {
            val smooth = (i + 1f - Math.log(Math.log(sqrt(z2.toDouble()).coerceAtLeast(1.0001))) / Math.log(2.0)).toFloat() / maxIter
            val t = smooth.coerceIn(0f, 1f)
            pixels[idx] = hsvColor(paletteShift + t * 340f, 0.78f, 0.35f + 0.65f * t)
        }
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

fun meshGradientBitmap(w: Int, h: Int, seed: Int, palette: List<Int>): Bitmap {
    val width = w.coerceIn(32, 1024)
    val height = h.coerceIn(32, 1024)
    val colors = if (palette.size >= 2) palette else listOf(Color.rgb(255, 82, 82), Color.rgb(63, 81, 181), Color.rgb(0, 188, 212), Color.rgb(255, 193, 7))
    val rnd = Random(seed)
    val n = 6
    val pts = ArrayList<FloatArray>(n)
    for (i in 0 until n) {
        val base = colors[i % colors.size]
        pts.add(floatArrayOf(
            rnd.nextFloat() * width,
            rnd.nextFloat() * height,
            Color.red(base).toFloat(), Color.green(base).toFloat(), Color.blue(base).toFloat(),
        ))
    }
    val pixels = IntArray(width * height)
    val eps = (width * width + height * height) * 0.002f + 1f
    for (y in 0 until height) for (x in 0 until width) {
        var sw = 0f; var sr = 0f; var sg = 0f; var sb = 0f
        for (p in pts) {
            val dx = x - p[0]; val dy = y - p[1]
            val weight = 1f / Math.pow(((dx * dx + dy * dy) / eps + 1f).toDouble(), 1.6).toFloat()
            sw += weight; sr += weight * p[2]; sg += weight * p[3]; sb += weight * p[4]
        }
        pixels[y * width + x] = Color.rgb(clamp8(sr / sw), clamp8(sg / sw), clamp8(sb / sw))
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

private fun hash2(x: Int, y: Int, seed: Int): Float {
    var h = x * 374761393 + y * 668265263 + seed * 1442695041
    h = (h xor (h ushr 13)) * 1274126177
    h = h xor (h ushr 16)
    return (h and 0x7FFFFFFF).toFloat() / 0x7FFFFFFF.toFloat()
}

private fun smooth(t: Float): Float = t * t * (3f - 2f * t)

private fun valueNoise(x: Float, y: Float, seed: Int): Float {
    val xi = floor(x).toInt(); val yi = floor(y).toInt()
    val tx = smooth(x - xi); val ty = smooth(y - yi)
    val a = hash2(xi, yi, seed); val b = hash2(xi + 1, yi, seed)
    val c = hash2(xi, yi + 1, seed); val d = hash2(xi + 1, yi + 1, seed)
    val top = a + (b - a) * tx
    val bot = c + (d - c) * tx
    return top + (bot - top) * ty
}

private fun fbm(x: Float, y: Float, seed: Int, octaves: Int = 4): Float {
    var amp = 0.5f; var freq = 1f; var sum = 0f; var norm = 0f
    for (o in 0 until octaves) {
        sum += amp * valueNoise(x * freq, y * freq, seed + o * 17)
        norm += amp
        amp *= 0.5f; freq *= 2f
    }
    return sum / norm
}

fun textureBitmap(w: Int, h: Int, kind: TextureKind, seed: Int = 1): Bitmap {
    val width = w.coerceIn(32, 1024)
    val height = h.coerceIn(32, 1024)
    val pixels = IntArray(width * height)
    val cx = width / 2f; val cy = height / 2f
    for (y in 0 until height) for (x in 0 until width) {
        val nx = x * 0.018f; val ny = y * 0.018f
        val n1 = fbm(nx, ny, seed)
        val c = when (kind) {
            TextureKind.Marble -> {
                val v = (sin((nx * 2.2f + n1 * 6f)) * 0.5f + 0.5f)
                Color.rgb(clamp8(235 - v * 150), clamp8(240 - v * 130), clamp8(245 - v * 110))
            }
            TextureKind.Wood -> {
                val dx = x - cx; val dy = (y - cy) * 2.6f
                val r = sqrt(dx * dx + dy * dy) * 0.055f
                val ring = (sin(r + n1 * 4.5f) * 0.5f + 0.5f)
                Color.rgb(clamp8(150 + ring * 80), clamp8(95 + ring * 55), clamp8(48 + ring * 30))
            }
            TextureKind.Clouds -> {
                val c2 = fbm(nx * 0.8f + 3f, ny * 0.8f, seed + 7, 5)
                Color.rgb(clamp8(80 + c2 * 160), clamp8(130 + c2 * 110), clamp8(200 + c2 * 55))
            }
        }
        pixels[y * width + x] = c
    }
    return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { it.setPixels(pixels, 0, width, 0, 0, width, height) }
}

fun bitmapToPdfBytes(src: Bitmap): ByteArray {
    val jpg = compressBitmapToBytes(src, ExportFormat.Jpg, 92)
    val pageW = 595f
    val pageH = 842f
    val margin = 24f
    val availW = pageW - margin * 2
    val availH = pageH - margin * 2
    val scale = min(availW / src.width, availH / src.height)
    val dw = src.width * scale
    val dh = src.height * scale
    val left = (pageW - dw) / 2f
    val bottom = (pageH - dh) / 2f
    val content = String.format(Locale.US, "q %.2f 0 0 %.2f %.2f %.2f cm /Im0 Do Q", dw, dh, left, bottom)
    val contentBytes = content.toByteArray(Charsets.ISO_8859_1)
    val out = ByteArrayOutputStream()
    val offsets = IntArray(6)
    fun writeText(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
    writeText("%PDF-1.4\n")
    out.write(byteArrayOf(0x25, 0xE2.toByte(), 0xE3.toByte(), 0xCF.toByte(), 0xD3.toByte(), 0x0A))
    fun begin(index: Int) {
        offsets[index] = out.size()
        writeText("$index 0 obj\n")
    }
    begin(1)
    writeText("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
    begin(2)
    writeText("<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n")
    begin(3)
    writeText(
        "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $pageW $pageH] " +
            "/Resources << /XObject << /Im0 5 0 R >> >> /Contents 4 0 R >>\nendobj\n",
    )
    begin(4)
    writeText("<< /Length ${contentBytes.size} >>\nstream\n")
    out.write(contentBytes)
    writeText("\nendstream\nendobj\n")
    begin(5)
    writeText(
        "<< /Type /XObject /Subtype /Image /Width ${src.width} /Height ${src.height} " +
            "/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpg.size} >>\nstream\n",
    )
    out.write(jpg)
    writeText("\nendstream\nendobj\n")
    val xref = out.size()
    writeText("xref\n0 6\n0000000000 65535 f \n")
    for (i in 1..5) writeText(String.format(Locale.US, "%010d 00000 n \n", offsets[i]))
    writeText("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n$xref\n%%EOF\n")
    return out.toByteArray()
}

data class BitmapChecksums(val md5: String, val sha1: String, val sha256: String, val pngBytes: Int)

private fun digestHex(algorithm: String, bytes: ByteArray): String {
    val md = MessageDigest.getInstance(algorithm)
    return md.digest(bytes).joinToString("") { "%02x".format(it) }
}

fun bitmapChecksums(src: Bitmap): BitmapChecksums {
    val bytes = compressBitmapToBytes(src, ExportFormat.Png)
    return BitmapChecksums(digestHex("MD5", bytes), digestHex("SHA-1", bytes), digestHex("SHA-256", bytes), bytes.size)
}

/** Saves a bitmap through MediaStore (API 29+) or the public Pictures folder (API 26–28). */
fun saveToolboxBitmap(
    context: Context,
    bitmap: Bitmap,
    format: ExportFormat,
    quality: Int,
    namePrefix: String = "CyrilPhoto_Toolbox",
): String {
    val name = namePrefix + "_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + format.extension
    val bytes = compressBitmapToBytes(bitmap, format, quality)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, format.mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CyrilPhoto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw t
        }
        return name
    }
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, name)
    FileOutputStream(file).use { it.write(bytes) }
    return file.absolutePath
}

fun savePdfToDownloads(context: Context, bytes: ByteArray, namePrefix: String = "CyrilPhoto"): String {
    val name = namePrefix + "_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + ".pdf"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "application/pdf")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/CyrilPhoto")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output stream")
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw t
        }
        return name
    }
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, name)
    FileOutputStream(file).use { it.write(bytes) }
    return file.absolutePath
}

fun saveTextToDownloads(namePrefix: String, extension: String, text: String): String {
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val name = namePrefix + "_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + "." + extension
    val file = File(dir, name)
    file.writeText(text)
    return file.absolutePath
}

// ---- Animated GIF encoder (Image Toolbox gif-tools) ----------------------

private class GifLzwWriter(private val out: ByteArrayOutputStream) {
    private val block = ByteArrayOutputStream()
    private var bits = 0
    private var bitCount = 0

    private fun flushBlock() {
        if (block.size() == 0) return
        val bytes = block.toByteArray()
        out.write(bytes.size)
        out.write(bytes)
        block.reset()
    }

    fun writeCode(code: Int, size: Int) {
        bits = bits or (code shl bitCount)
        bitCount += size
        while (bitCount >= 8) {
            block.write(bits and 0xFF)
            bits = bits ushr 8
            bitCount -= 8
            if (block.size() >= 255) flushBlock()
        }
    }

    fun finish() {
        if (bitCount > 0) {
            block.write(bits and 0xFF)
            bits = 0
            bitCount = 0
        }
        flushBlock()
        out.write(0)
    }
}

private fun gifLzwEncode(indices: ByteArray, out: ByteArrayOutputStream) {
    val clear = 256
    val end = 257
    var codeSize = 9
    var nextCode = 258
    var dict = HashMap<Int, Int>(4096)
    out.write(8) // LZW minimum code size
    val writer = GifLzwWriter(out)
    writer.writeCode(clear, codeSize)
    if (indices.isEmpty()) {
        writer.writeCode(end, codeSize)
        writer.finish()
        return
    }
    var prefix = indices[0].toInt() and 0xFF
    for (i in 1 until indices.size) {
        val k = indices[i].toInt() and 0xFF
        val key = (prefix shl 8) or k
        val hit = dict[key]
        if (hit != null) {
            prefix = hit
        } else {
            writer.writeCode(prefix, codeSize)
            if (nextCode < 4096) {
                dict[key] = nextCode++
                if (nextCode > (1 shl codeSize) && codeSize < 12) codeSize++
            } else {
                writer.writeCode(clear, codeSize)
                dict = HashMap(4096)
                nextCode = 258
                codeSize = 9
            }
            prefix = k
        }
    }
    writer.writeCode(prefix, codeSize)
    writer.writeCode(end, codeSize)
    writer.finish()
}

private fun writeShortLe(out: ByteArrayOutputStream, v: Int) {
    out.write(v and 0xFF)
    out.write((v shr 8) and 0xFF)
}

/** Encodes frames as a looping animated GIF89a using a 216-colour web-safe global palette. */
fun encodeAnimatedGif(frames: List<Bitmap>, delayMs: Int = 180): ByteArray {
    require(frames.isNotEmpty()) { "no frames" }
    val first = frames.first()
    val w = first.width.coerceIn(1, 1024)
    val h = first.height.coerceIn(1, 1024)
    val delay = (delayMs.coerceIn(20, 5000) / 10).coerceIn(2, 500)
    val out = ByteArrayOutputStream()
    out.write("GIF89a".toByteArray(Charsets.US_ASCII))
    writeShortLe(out, w)
    writeShortLe(out, h)
    out.write(0xF7) // global colour table, 256 entries
    out.write(0) // background colour index
    out.write(0) // pixel aspect ratio
    // 216 web-safe colours + 40 dark grayscale entries.
    for (r in 0..5) for (g in 0..5) for (b in 0..5) {
        out.write(r * 51); out.write(g * 51); out.write(b * 51)
    }
    for (i in 0 until 40) {
        val v = (i * 255 / 39)
        out.write(v); out.write(v); out.write(v)
    }
    // NETSCAPE2.0 looping extension (loop forever).
    out.write(0x21); out.write(0xFF); out.write(0x0B)
    out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
    out.write(0x03); out.write(0x01); writeShortLe(out, 0); out.write(0)
    for (frame in frames) {
        val scaled = if (frame.width == w && frame.height == h) frame else resizeBitmapTo(frame, w, h)
        val pixels = IntArray(w * h)
        scaled.getPixels(pixels, 0, w, 0, 0, w, h)
        val indices = ByteArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val idx = if (Color.alpha(c) < 128) {
                216 + 39 // near black for transparent pixels
            } else {
                val r = (Color.red(c) * 5 + 127) / 255
                val g = (Color.green(c) * 5 + 127) / 255
                val b = (Color.blue(c) * 5 + 127) / 255
                r * 36 + g * 6 + b
            }
            indices[i] = idx.toByte()
        }
        if (scaled !== frame) scaled.recycle()
        // Graphic Control Extension: delay, no transparency, unspecified disposal.
        out.write(0x21); out.write(0xF9); out.write(0x04); out.write(0x00)
        writeShortLe(out, delay)
        out.write(0x00); out.write(0x00)
        // Image descriptor: full-frame, no local palette, not interlaced.
        out.write(0x2C)
        writeShortLe(out, 0); writeShortLe(out, 0)
        writeShortLe(out, w); writeShortLe(out, h)
        out.write(0x00)
        gifLzwEncode(indices, out)
    }
    out.write(0x3B)
    return out.toByteArray()
}

/** Saves arbitrary bytes as an animated GIF in Pictures/CyrilPhoto (MediaStore on API 29+). */
fun saveGifToGallery(context: Context, bytes: ByteArray): String {
    val name = "CyrilPhoto_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + ".gif"
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CyrilPhoto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output stream")
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw t
        }
        return name
    }
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, name)
    FileOutputStream(file).use { it.write(bytes) }
    return file.absolutePath
}

// ---- PDF to image (Image Toolbox pdf-tools) ------------------------------

private fun pdfCacheFile(context: Context, uri: android.net.Uri): File {
    val file = File(context.cacheDir, "toolbox_pdf_" + uri.toString().hashCode() + ".pdf")
    val input = context.contentResolver.openInputStream(uri) ?: error("Cannot open PDF")
    input.use { ins -> FileOutputStream(file).use { outs -> ins.copyTo(outs) } }
    return file
}

fun pdfPageCount(context: Context, uri: android.net.Uri): Int {
    return try {
        val file = pdfCacheFile(context, uri)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer -> renderer.pageCount }
        }
    } catch (_: Throwable) {
        0
    }
}

/** Renders one PDF page to a white-backed RGB bitmap. */
fun renderPdfPage(context: Context, uri: android.net.Uri, pageIndex: Int, maxSide: Int = 2000): Bitmap? {
    return try {
        val file = pdfCacheFile(context, uri)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                if (pageIndex !in 0 until renderer.pageCount) return null
                renderer.openPage(pageIndex).use { page ->
                    val scale = min(maxSide.toFloat() / max(page.width, page.height).coerceAtLeast(1), 3f).coerceAtLeast(0.5f)
                    val tw = (page.width * scale).roundToInt().coerceAtLeast(1)
                    val th = (page.height * scale).roundToInt().coerceAtLeast(1)
                    val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    bmp
                }
            }
        }
    } catch (_: Throwable) {
        null
    }
}

/** Renders every PDF page (used by PDF split and raster PDF compression). */
fun renderAllPdfPages(context: Context, uri: android.net.Uri, maxSide: Int = 1600): List<Bitmap> {
    val out = ArrayList<Bitmap>()
    try {
        val file = pdfCacheFile(context, uri)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                for (index in 0 until renderer.pageCount) {
                    renderer.openPage(index).use { page ->
                        val scale = min(maxSide.toFloat() / max(page.width, page.height).coerceAtLeast(1), 3f).coerceAtLeast(0.5f)
                        val tw = (page.width * scale).roundToInt().coerceAtLeast(1)
                        val th = (page.height * scale).roundToInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.WHITE)
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        out += bmp
                    }
                }
            }
        }
    } catch (_: Throwable) {}
    return out
}

/** Side-by-side comparison: scales both images to the same height and places them next to each other. */
fun compareBitmaps(left: Bitmap, right: Bitmap): Bitmap {
    val targetH = max(left.height, right.height).coerceIn(1, 720)
    val lw = (left.width.toFloat() * targetH / left.height).roundToInt().coerceAtLeast(1).coerceAtMost(2400)
    val rw = (right.width.toFloat() * targetH / right.height).roundToInt().coerceAtLeast(1).coerceAtMost(2400)
    val gap = 8
    val out = Bitmap.createBitmap(lw + gap + rw, targetH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(Color.rgb(22, 22, 25))
    val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(Bitmap.createScaledBitmap(left, lw, targetH, true), 0f, 0f, paint)
    canvas.drawBitmap(Bitmap.createScaledBitmap(right, rw, targetH, true), (lw + gap).toFloat(), 0f, paint)
    return out
}

/** Reversible XOR cipher over RGB channels using a UTF-8 passphrase. Alpha is preserved. */
fun xorCipherBitmap(src: Bitmap, key: String): Bitmap {
    val out = copyBitmap(src)
    if (key.isEmpty()) return out
    val kb = key.toByteArray(Charsets.UTF_8)
    val w = out.width
    val h = out.height
    val pixels = IntArray(w * h)
    out.getPixels(pixels, 0, w, 0, 0, w, h)
    for (i in pixels.indices) {
        val c = pixels[i]
        val k = kb[i % kb.size].toInt() and 0xFF
        val r = Color.red(c) xor k
        val g = Color.green(c) xor ((k * 3 + 17) and 0xFF)
        val b = Color.blue(c) xor ((k * 7 + 41) and 0xFF)
        pixels[i] = Color.argb(Color.alpha(c), r, g, b)
    }
    out.setPixels(pixels, 0, w, 0, 0, w, h)
    return out
}

/**
 * Photo mosaic: uses [images].first() as the target and all remaining images as tile pool.
 * Each target cell is replaced with the tile whose average colour is closest to the cell colour.
 */
fun photomosaicBitmap(images: List<Bitmap>, cols: Int = 28): Bitmap? {
    if (images.size < 2) return null
    val target = images[0]
    val pool = images.drop(1)
    val outW = target.width.coerceIn(1, 1024)
    val outH = (target.height.toFloat() * outW / target.width).roundToInt().coerceAtLeast(1).coerceAtMost(1024)
    val cell = (outW / cols.coerceIn(4, 96)).coerceAtLeast(1)
    val gridCols = (outW / cell).coerceAtLeast(1)
    val gridRows = (outH / cell).coerceAtLeast(1)
    val finalW = gridCols * cell
    val finalH = gridRows * cell
    val scaled = pool.map { Bitmap.createScaledBitmap(it, cell, cell, true) }
    val avg = scaled.map { b ->
        var r = 0L; var g = 0L; var bl = 0L
        val px = IntArray(b.width * b.height)
        b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        for (c in px) { r += Color.red(c); g += Color.green(c); bl += Color.blue(c) }
        val n = px.size.coerceAtLeast(1)
        Triple(r / n, g / n, bl / n)
    }
    val out = Bitmap.createBitmap(finalW, finalH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val targetScaled = Bitmap.createScaledBitmap(target, finalW, finalH, true)
    val cellPx = IntArray(cell * cell)
    for (gy in 0 until gridRows) for (gx in 0 until gridCols) {
        targetScaled.getPixels(cellPx, 0, cell, gx * cell, gy * cell, cell, cell)
        var r = 0L; var g = 0L; var b = 0L
        for (c in cellPx) { r += Color.red(c); g += Color.green(c); b += Color.blue(c) }
        val n = cellPx.size.coerceAtLeast(1)
        val tr = r / n; val tg = g / n; val tb = b / n
        var best = 0
        var bestD = Long.MAX_VALUE
        for (i in avg.indices) {
            val a = avg[i]
            val d = (a.first - tr) * (a.first - tr) + (a.second - tg) * (a.second - tg) + (a.third - tb) * (a.third - tb)
            if (d < bestD) { bestD = d; best = i }
        }
        canvas.drawBitmap(scaled[best], (gx * cell).toFloat(), (gy * cell).toFloat(), null)
    }
    targetScaled.recycle()
    return out
}

/** Rotates by multiples of 90 degrees and/or flips horizontally/vertically. */
fun transformGeometryBitmap(src: Bitmap, rotateDeg: Int, flipH: Boolean, flipV: Boolean): Bitmap {
    val deg = ((rotateDeg % 360) + 360) % 360
    val m = android.graphics.Matrix()
    if (flipH) m.postScale(-1f, 1f)
    if (flipV) m.postScale(1f, -1f)
    if (deg != 0) m.postRotate(deg.toFloat())
    val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
    return if (out.config == Bitmap.Config.ARGB_8888) out else out.copy(Bitmap.Config.ARGB_8888, true)
}

data class ImageColorInfo(
    val avgHex: String,
    val dominantHex: String,
    val brightness: Int,
    val contrast: Int,
)

fun imageColorInfo(src: Bitmap): ImageColorInfo {
    val small = if (src.width > 256 || src.height > 256) Bitmap.createScaledBitmap(src, 256, (256 * src.height / src.width).coerceAtLeast(1), true) else src
    val w = small.width; val h = small.height
    val px = IntArray(w * h); small.getPixels(px, 0, w, 0, 0, w, h)
    var sr = 0.0; var sg = 0.0; var sb = 0.0
    var sumL = 0.0; var sumL2 = 0.0
    val buckets = HashMap<Int, IntArray>() // key -> [count, rSum, gSum, bSum]
    for (c in px) {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        sr += r; sg += g; sb += b
        val l = 0.299 * r + 0.587 * g + 0.114 * b
        sumL += l; sumL2 += l * l
        val key = ((r shr 5) shl 6) or ((g shr 5) shl 3) or (b shr 5)
        val arr = buckets.getOrPut(key) { IntArray(4) }
        arr[0]++; arr[1] += r; arr[2] += g; arr[3] += b
    }
    val n = px.size.coerceAtLeast(1)
    val avgHex = String.format("#%02X%02X%02X", (sr / n).roundToInt().coerceIn(0, 255), (sg / n).roundToInt().coerceIn(0, 255), (sb / n).roundToInt().coerceIn(0, 255))
    val best = buckets.values.maxByOrNull { it[0] } ?: intArrayOf(1, 0, 0, 0)
    val cnt = best[0].coerceAtLeast(1)
    val dominantHex = String.format("#%02X%02X%02X", (best[1] / cnt).coerceIn(0, 255), (best[2] / cnt).coerceIn(0, 255), (best[3] / cnt).coerceIn(0, 255))
    val meanL = sumL / n
    val variance = (sumL2 / n - meanL * meanL).coerceAtLeast(0.0)
    if (small !== src) small.recycle()
    return ImageColorInfo(avgHex, dominantHex, meanL.roundToInt().coerceIn(0, 255), kotlin.math.sqrt(variance).roundToInt().coerceIn(0, 128))
}

// ---------------------------------------------------------------------------
// Image Toolbox: Resize by Bytes (WeightResize) & Image Cutting (cut-and-merge)
// ---------------------------------------------------------------------------

/**
 * Compresses [src] as JPEG and binary-searches quality 5..100 to stay within [maxBytes].
 * When quality 5 is still too large, progressively downscales (aspect preserved) and searches
 * again, mirroring Image Toolbox's WeightResize scaler. Returns null only if no JPEG is produced.
 */
fun compressBitmapToTargetBytes(src: Bitmap, maxBytes: Int): ByteArray? {
    val target = maxBytes.coerceAtLeast(1024)
    fun encode(bmp: Bitmap, quality: Int): ByteArray? = try {
        val out = ByteArrayOutputStream()
        if (bmp.compress(Bitmap.CompressFormat.JPEG, quality, out)) out.toByteArray() else null
    } catch (_: Throwable) { null }
    fun search(bmp: Bitmap): ByteArray? {
        var lo = 5; var hi = 100
        var best: ByteArray? = null
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val bytes = encode(bmp, mid) ?: break
            if (bytes.size <= target) { best = bytes; lo = mid + 1 } else hi = mid - 1
        }
        return best
    }
    var current = copyBitmap(src)
    try {
        var best = search(current)
        if (best != null) return best
        repeat(8) {
            val smallest = encode(current, 5) ?: return null
            if (smallest.size <= target) return smallest
            val ratio = sqrt(target.toFloat() / smallest.size.toFloat()).coerceIn(0.25f, 0.9f) * 0.95f
            val nw = (current.width * ratio).roundToInt().coerceAtLeast(16)
            val nh = (current.height * ratio).roundToInt().coerceAtLeast(16)
            if (nw >= current.width && nh >= current.height) return@repeat
            val next = resizeBitmapTo(current, nw, nh)
            if (current !== src && !current.isRecycled) current.recycle()
            current = next
            best = search(current)
            if (best != null) return best
        }
        return encode(current, 5)
    } finally {
        if (current !== src && !current.isRecycled) current.recycle()
    }
}

fun decodeImageBytes(bytes: ByteArray): Bitmap? {
    try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.let { return it } } catch (_: Throwable) {}
    TiffCodec.decode(bytes)?.let { return it }
    JxlSupport.decode(bytes)?.let { return it }
    ApngCodec.decodeFrames(bytes).firstOrNull()?.let { return it }
    return null
}

/** Decodes common formats plus TIFF/APNG, downscaling huge images to [maxSide]. */
fun decodeAnyImageBytes(bytes: ByteArray, maxSide: Int = 2400): Bitmap? {
    try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth > 0 && bounds.outHeight > 0) {
            var sample = 1
            val longSide = max(bounds.outWidth, bounds.outHeight)
            while (longSide / sample > maxSide) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let { return it }
        }
    } catch (_: Throwable) {}
    val bmp = TiffCodec.decode(bytes) ?: JxlSupport.decode(bytes) ?: ApngCodec.decodeFrames(bytes).firstOrNull() ?: return null
    val longSide = max(bmp.width, bmp.height)
    return if (longSide > maxSide) resizeBitmapTo(bmp, (bmp.width * maxSide.toFloat() / longSide).roundToInt().coerceAtLeast(1), (bmp.height * maxSide.toFloat() / longSide).roundToInt().coerceAtLeast(1)) else bmp
}

/** Saves raw encoded bytes under an explicit display name (used by Batch Rename). */
fun saveNamedImageBytesToGallery(context: Context, bytes: ByteArray, extension: String, mime: String, baseName: String): String {
    val safe = baseName.ifBlank { "CyrilPhoto" }.replace(Regex("[\\/:*?\"<>|]"), "_")
    val name = if (safe.endsWith(extension, ignoreCase = true)) safe else safe + extension
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CyrilPhoto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output stream")
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0); resolver.update(uri, values, null, null)
        } catch (t: Throwable) { try { resolver.delete(uri, null, null) } catch (_: Throwable) {}; throw t }
        return name
    }
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, name); FileOutputStream(file).use { it.write(bytes) }; return file.absolutePath
}

/** Saves raw encoded image [bytes] into Pictures/CyrilPhoto (MediaStore on API 29+). */
fun saveImageBytesToGallery(context: Context, bytes: ByteArray, extension: String, mime: String, namePrefix: String): String {
    val name = namePrefix + "_" + java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date()) + extension
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, mime)
            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CyrilPhoto")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("MediaStore insert failed")
        try {
            resolver.openOutputStream(uri)?.use { it.write(bytes) } ?: error("Cannot open output stream")
            values.clear(); values.put(MediaStore.Images.Media.IS_PENDING, 0)
            resolver.update(uri, values, null, null)
        } catch (t: Throwable) {
            try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
            throw t
        }
        return name
    }
    val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
    if (!dir.exists()) dir.mkdirs()
    val file = File(dir, name)
    FileOutputStream(file).use { it.write(bytes) }
    return file.absolutePath
}

/**
 * Image Toolbox Image Cutting (cutAndMerge): removes the horizontal band [hStart]..[hEnd] and
 * vertical band [vStart]..[vEnd] (fractions 0..1) and stitches the remaining parts together.
 * With [inverseV]/[inverseH] true only that band is kept instead. Identity ranges keep all rows/cols.
 */
fun cutAndMergeBitmap(
    src: Bitmap,
    vStart: Float, vEnd: Float,
    hStart: Float, hEnd: Float,
    inverseV: Boolean = false, inverseH: Boolean = false,
): Bitmap {
    fun ranges(size: Int, startF: Float, endF: Float, inverse: Boolean): List<Pair<Int, Int>> {
        val s = (startF.coerceIn(0f, 1f) * size).roundToInt().coerceIn(0, size)
        val e = (endF.coerceIn(0f, 1f) * size).roundToInt().coerceIn(0, size)
        if (s >= e) return listOf(0 to size)
        return if (inverse) listOf(s to e)
        else buildList { if (s > 0) add(0 to s); if (e < size) add(e to size) }
    }
    val cols = ranges(src.width, vStart, vEnd, inverseV)
    val rows = ranges(src.height, hStart, hEnd, inverseH)
    val outW = cols.sumOf { it.second - it.first }
    val outH = rows.sumOf { it.second - it.first }
    if (outW == src.width && outH == src.height) return copyBitmap(src)
    val out = Bitmap.createBitmap(outW.coerceAtLeast(1), outH.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    var dy = 0
    for ((top, bottom) in rows) {
        var dx = 0
        for ((left, right) in cols) {
            val srcRect = Rect(left, top, right, bottom)
            val dstRect = Rect(dx, dy, dx + (right - left), dy + (bottom - top))
            canvas.drawBitmap(src, srcRect, dstRect, paint)
            dx += right - left
        }
        dy += bottom - top
    }
    return out
}

// ---- Panorama / overlap stitching and collage templates ---------------------

/**
 * Photo-stitcher style panorama: detects the best-matching overlap between consecutive
 * frames (lowest mean colour error on down-sampled rows/columns), then feathers the seam.
 * Falls back to a plain butt joint with [spacing] when no convincing overlap is found.
 * [vertical] stacks frames top-to-bottom; otherwise left-to-right.
 */
fun panoramaStitchBitmaps(bitmaps: List<Bitmap>, vertical: Boolean, spacing: Int, background: Int): Bitmap? {
    if (bitmaps.isEmpty()) return null
    if (bitmaps.size == 1) return bitmaps[0].copy(Bitmap.Config.ARGB_8888, true)
    val gap = spacing.coerceIn(0, 128)
    val limit = 2048
    // Scale all frames to a common cross-axis dimension so rows/columns line up for matching.
    val scaled: List<Bitmap>
    val cross: Int
    if (vertical) {
        cross = bitmaps.minOf { it.width }.coerceAtMost(limit).coerceAtLeast(1)
        scaled = bitmaps.map { b ->
            val h = (b.height.toLong() * cross / b.width).toInt().coerceIn(1, 8192)
            Bitmap.createScaledBitmap(b, cross, h, true).copy(Bitmap.Config.ARGB_8888, true)
        }
    } else {
        cross = bitmaps.minOf { it.height }.coerceAtMost(limit).coerceAtLeast(1)
        scaled = bitmaps.map { b ->
            val w = (b.width.toLong() * cross / b.height).toInt().coerceIn(1, 8192)
            Bitmap.createScaledBitmap(b, w, cross, true).copy(Bitmap.Config.ARGB_8888, true)
        }
    }
    val n = scaled.size
    val overlaps = IntArray(n)     // overlap between i-1 and i
    val positions = IntArray(n)    // start offset along main axis
    for (i in 1 until n) {
        val a = scaled[i - 1]; val b = scaled[i]
        val la = if (vertical) a.height else a.width
        val lb = if (vertical) b.height else b.width
        val maxOv = (min(la, lb) * 0.42f).toInt().coerceAtMost(1200)
        val minOv = max(12, (min(la, lb) * 0.06f).toInt())
        var best = 0; var bestErr = Double.MAX_VALUE
        // Sample strips at coarse columns/rows for matching.
        val stepK = 2
        val aPx = IntArray(la * cross).also { a.getPixels(it, 0, if (vertical) cross else la, 0, 0, if (vertical) cross else la, if (vertical) la else cross) }
        val bPx = IntArray(lb * cross).also { b.getPixels(it, 0, if (vertical) cross else lb, 0, 0, if (vertical) cross else lb, if (vertical) lb else cross) }
        fun pixel(arr: IntArray, mainIdx: Int, crossIdx: Int, mainLen: Int): Int {
            val idx = if (vertical) mainIdx * cross + crossIdx else crossIdx * mainLen + mainIdx
            return arr[idx]
        }
        val samples = if (cross <= 64) cross else 64
        val sampleStride = max(1, cross / samples)
        val sampleCount = (cross + sampleStride - 1) / sampleStride
        val strideA = if (vertical) cross else la
        val strideB = if (vertical) cross else lb
        var k = minOv
        while (k <= maxOv) {
            var sum = 0.0
            val kStep = if (k > 240) 2 else 1
            var row = 0
            while (row < k) {
                for (s in 0 until sampleCount) {
                    val c = (s * sampleStride).coerceAtMost(cross - 1)
                    val pa = pixel(aPx, la - k + row, c, strideA)
                    val pb = pixel(bPx, row, c, strideB)
                    sum += abs(Color.red(pa) - Color.red(pb)) + abs(Color.green(pa) - Color.green(pb)) + abs(Color.blue(pa) - Color.blue(pb))
                }
                row += kStep
            }
            val err = sum / (sampleCount * ((k + kStep - 1) / kStep).coerceAtLeast(1) * 3.0)
            if (err < bestErr) { bestErr = err; best = k }
            k += if (k < 80) 2 else 4
        }
        if (bestErr > 30.0) best = 0
        overlaps[i] = best
        positions[i] = positions[i - 1] + la - best + (if (best == 0) gap else 0)
    }
    val mainLen = positions[n - 1] + (if (vertical) scaled[n - 1].height else scaled[n - 1].width)
    val outW = if (vertical) cross else mainLen
    val outH = if (vertical) mainLen else cross
    if (outW > 8192 || outH > 8192 || outW <= 0 || outH <= 0) {
        scaled.drop(1).forEach { if (it !== bitmaps[0]) it.recycle() }
        return null
    }
    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(background)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    for (i in 0 until n) {
        val b = scaled[i]
        if (vertical) {
            canvas.drawBitmap(b, 0f, positions[i].toFloat(), paint)
            val ov = overlaps[i]
            if (ov > 0 && i > 0) featherOverlapRows(out, b, positions[i], ov)
        } else {
            canvas.drawBitmap(b, positions[i].toFloat(), 0f, paint)
            val ov = overlaps[i]
            if (ov > 0 && i > 0) featherOverlapCols(out, b, positions[i], ov)
        }
    }
    if (outH > 8192 || outW > 8192) return out
    return out
}

private fun featherOverlapRows(dst: Bitmap, next: Bitmap, top: Int, overlap: Int) {
    val w = dst.width
    val ov = overlap.coerceAtMost(min(dst.height - top, next.height))
    if (ov <= 0) return
    val dstPx = IntArray(w * ov)
    val srcPx = IntArray(w * ov)
    dst.getPixels(dstPx, 0, w, 0, top.coerceAtLeast(0), w, ov)
    next.getPixels(srcPx, 0, w, 0, 0, w, ov)
    for (row in 0 until ov) {
        val t = (row + 0.5f) / ov   // 0 -> previous frame, 1 -> next frame
        val inv = 1f - t
        val base = row * w
        for (x in 0 until w) {
            val d = dstPx[base + x]; val s = srcPx[base + x]
            val r = (Color.red(d) * inv + Color.red(s) * t).roundToInt().coerceIn(0, 255)
            val g = (Color.green(d) * inv + Color.green(s) * t).roundToInt().coerceIn(0, 255)
            val bl = (Color.blue(d) * inv + Color.blue(s) * t).roundToInt().coerceIn(0, 255)
            val a = 255
            dstPx[base + x] = (a shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }
    dst.setPixels(dstPx, 0, w, 0, top.coerceAtLeast(0), w, ov)
}

private fun featherOverlapCols(dst: Bitmap, next: Bitmap, left: Int, overlap: Int) {
    val h = dst.height
    val ov = overlap.coerceAtMost(min(dst.width - left, next.width))
    if (ov <= 0) return
    val dstPx = IntArray(ov * h)
    val srcPx = IntArray(ov * h)
    dst.getPixels(dstPx, 0, ov, left.coerceAtLeast(0), 0, ov, h)
    next.getPixels(srcPx, 0, ov, 0, 0, ov, h)
    for (col in 0 until ov) {
        val t = (col + 0.5f) / ov
        val inv = 1f - t
        for (y in 0 until h) {
            val idx = y * ov + col
            val d = dstPx[idx]; val s = srcPx[idx]
            val r = (Color.red(d) * inv + Color.red(s) * t).roundToInt().coerceIn(0, 255)
            val g = (Color.green(d) * inv + Color.green(s) * t).roundToInt().coerceIn(0, 255)
            val bl = (Color.blue(d) * inv + Color.blue(s) * t).roundToInt().coerceIn(0, 255)
            dstPx[idx] = (255 shl 24) or (r shl 16) or (g shl 8) or bl
        }
    }
    dst.setPixels(dstPx, 0, ov, left.coerceAtLeast(0), 0, ov, h)
}

enum class CollageTemplate { Grid, Row, Column, OneLeft, OneTop }

/**
 * Collage templates: uniform grid, horizontal strip, vertical strip, one large hero on the
 * left/top with the rest stacked beside it. All cells are centre-cropped, rounded and gapped.
 */
fun collageTemplateBitmap(
    bitmaps: List<Bitmap>, template: CollageTemplate, cols: Int, cellSize: Int, spacing: Int, background: Int,
): Bitmap? {
    if (bitmaps.isEmpty()) return null
    val cell = cellSize.coerceIn(96, 1024)
    val gap = spacing.coerceIn(0, 128)
    if (template == CollageTemplate.Grid) return collageGridBitmap(bitmaps, cols, cell, gap, background)
    val n = bitmaps.size
    val regions = ArrayList<RectF>(n)
    val outW: Int; val outH: Int
    when (template) {
        CollageTemplate.Row -> {
            outW = (n * cell + (n - 1) * gap).coerceAtMost(8192)
            outH = cell
            val cw = (outW - (n - 1) * gap) / n
            for (i in 0 until n) regions.add(RectF((i * (cw + gap)).toFloat(), 0f, (i * (cw + gap) + cw).toFloat(), cell.toFloat()))
        }
        CollageTemplate.Column -> {
            outW = cell
            outH = (n * cell + (n - 1) * gap).coerceAtMost(8192)
            val ch = (outH - (n - 1) * gap) / n
            for (i in 0 until n) regions.add(RectF(0f, (i * (ch + gap)).toFloat(), cell.toFloat(), (i * (ch + gap) + ch).toFloat()))
        }
        CollageTemplate.OneLeft -> {
            outW = cell * 2 + gap; outH = cell
            val restW = outW - gap - (outW * 0.60f).roundToInt()
            val bigW = outW - gap - restW
            regions.add(RectF(0f, 0f, bigW.toFloat(), outH.toFloat()))
            val rest = n - 1
            if (rest > 0) {
                val rh = ((outH - (rest - 1) * gap) / rest).coerceAtLeast(1)
                for (i in 0 until rest) {
                    val top = i * (rh + gap)
                    regions.add(RectF((bigW + gap).toFloat(), top.toFloat(), (bigW + gap + restW).toFloat(), (top + rh).toFloat()))
                }
            }
        }
        else -> { // OneTop
            outW = cell; outH = cell * 2 + gap
            val restH = outH - gap - (outH * 0.60f).roundToInt()
            val bigH = outH - gap - restH
            regions.add(RectF(0f, 0f, outW.toFloat(), bigH.toFloat()))
            val rest = n - 1
            if (rest > 0) {
                val rw = ((outW - (rest - 1) * gap) / rest).coerceAtLeast(1)
                for (i in 0 until rest) {
                    val left = i * (rw + gap)
                    regions.add(RectF(left.toFloat(), (bigH + gap).toFloat(), (left + rw).toFloat(), outH.toFloat()))
                }
            }
        }
    }
    if (regions.size < n) return collageGridBitmap(bitmaps, cols, cell, gap, background)
    val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    canvas.drawColor(background)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    val clip = Path()
    bitmaps.forEachIndexed { i, b ->
        if (i >= regions.size) return@forEachIndexed
        drawCollageCell(canvas, b, regions[i], min(regions[i].width(), regions[i].height()) * 0.08f, clip, paint)
    }
    return out
}

private fun drawCollageCell(canvas: Canvas, b: Bitmap, dst: RectF, radius: Float, clip: Path, paint: Paint) {
    val dw = dst.width(); val dh = dst.height()
    if (dw <= 0f || dh <= 0f) return
    val bw = b.width.toFloat(); val bh = b.height.toFloat()
    val scale = max(dw / bw, dh / bh)
    val sw = (dw / scale).coerceAtMost(bw); val sh = (dh / scale).coerceAtMost(bh)
    val src = Rect(
        ((bw - sw) / 2f).roundToInt().coerceAtLeast(0), ((bh - sh) / 2f).roundToInt().coerceAtLeast(0),
        ((bw + sw) / 2f).roundToInt().coerceAtMost(b.width), ((bh + sh) / 2f).roundToInt().coerceAtMost(b.height),
    )
    canvas.save()
    clip.reset()
    if (radius > 0.5f) clip.addRoundRect(dst, radius, radius, Path.Direction.CW) else clip.addRect(dst, Path.Direction.CW)
    canvas.clipPath(clip)
    canvas.drawBitmap(b, src, dst, paint)
    canvas.restore()
}
