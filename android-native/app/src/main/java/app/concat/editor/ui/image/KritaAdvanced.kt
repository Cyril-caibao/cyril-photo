package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// ---------------------------------------------------------------------------
// Krita Liquify + advanced brush engines (Clone, Heal, Smudge, Dodge, Burn)
// ---------------------------------------------------------------------------

enum class LiquifyMode { Push, Twirl, Pinch, Bloat }

private fun argbColor(a: Int, r: Int, g: Int, b: Int): Int =
    (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

private fun mixColor(base: Int, target: Int, w: Float): Int {
    if (w <= 0f) return base
    val t = w.coerceIn(0f, 1f)
    return argbColor(
        (Color.alpha(base) + (Color.alpha(target) - Color.alpha(base)) * t).roundToInt(),
        (Color.red(base) + (Color.red(target) - Color.red(base)) * t).roundToInt(),
        (Color.green(base) + (Color.green(target) - Color.green(base)) * t).roundToInt(),
        (Color.blue(base) + (Color.blue(target) - Color.blue(base)) * t).roundToInt(),
    )
}

/**
 * One liquify dab. Reads from [src] (the pre-stroke snapshot) and writes into [dst], so repeated
 * strokes don't smear indefinitely. Coordinates and radius are in document pixels. [dx]/[dy] is the
 * pointer delta since the previous dab; Push moves pixels along it, Twirl rotates around the centre
 * proportional to dx+dy, Pinch/Bloat shrink/grow radially.
 */
fun liquifyDab(
    src: Bitmap, dst: Bitmap, cx: Float, cy: Float, radius: Float,
    dx: Float, dy: Float, mode: LiquifyMode, strength: Float = 1f,
) {
    val w = dst.width; val h = dst.height
    val r = radius.coerceAtLeast(1f)
    val x0 = floor(cx - r).toInt().coerceAtLeast(0); val x1 = (cx + r).toInt().coerceAtMost(w - 1)
    val y0 = floor(cy - r).toInt().coerceAtLeast(0); val y1 = (cy + r).toInt().coerceAtMost(h - 1)
    if (x1 < x0 || y1 < y0) return
    val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
    val sp = IntArray(bw * bh); src.getPixels(sp, 0, bw, x0, y0, bw, bh)
    val dp = IntArray(bw * bh); dst.getPixels(dp, 0, bw, x0, y0, bw, bh)
    fun sample(fx: Float, fy: Float): Int {
        val sx = fx.coerceIn(0f, w - 1f); val sy = fy.coerceIn(0f, h - 1f)
        val ix = sx.toInt(); val iy = sy.toInt(); val tx = sx - ix; val ty = sy - iy
        val ix1 = min(ix + 1, w - 1); val iy1 = min(iy + 1, h - 1)
        val c00 = src.getPixel(ix, iy); val c10 = src.getPixel(ix1, iy)
        val c01 = src.getPixel(ix, iy1); val c11 = src.getPixel(ix1, iy1)
        fun ch(shift: Int): Int {
            val a = (c00 ushr shift) and 255; val b = (c10 ushr shift) and 255
            val c = (c01 ushr shift) and 255; val d = (c11 ushr shift) and 255
            return ((a + (b - a) * tx) + ((c + (d - c) * tx) - (a + (b - a) * tx)) * ty).roundToInt().coerceIn(0, 255)
        }
        return argbColor(ch(24), ch(16), ch(8), ch(0))
    }
    val amount = strength.coerceIn(0.05f, 2f)
    val moveScale = 0.85f * amount
    for (yj in 0 until bh) {
        val py = (y0 + yj).toFloat()
        for (xi in 0 until bw) {
            val px = (x0 + xi).toFloat()
            val rx = px - cx; val ry = py - cy
            val d = hypot(rx.toDouble(), ry.toDouble()).toFloat()
            if (d >= r) continue
            val t = 1f - d / r
            val falloff = t * t * (3f - 2f * t) // smoothstep
            val sx: Float; val sy: Float
            when (mode) {
                LiquifyMode.Push -> { sx = px - dx * moveScale * falloff; sy = py - dy * moveScale * falloff }
                LiquifyMode.Twirl -> {
                    val angle = (dx + dy) * 0.012f * amount * falloff
                    val ca = cos(angle.toDouble()).toFloat(); val sa = sin(angle.toDouble()).toFloat()
                    sx = cx + rx * ca + ry * sa; sy = cy - rx * sa + ry * ca
                }
                LiquifyMode.Pinch, LiquifyMode.Bloat -> {
                    val dir = if (mode == LiquifyMode.Pinch) 1f else -1f
                    val k = 1f + dir * (dx + dy) * 0.01f * amount * falloff
                    val kk = (1f / k).coerceIn(0.2f, 5f)
                    sx = cx + rx * kk; sy = cy + ry * kk
                }
            }
            val out = sample(sx, sy)
            dp[yj * bw + xi] = mixColor(dp[yj * bw + xi], out, min(1f, 0.95f * falloff + 0.05f))
        }
    }
    dst.setPixels(dp, 0, bw, x0, y0, bw, bh)
}

fun cloneDab(src: Bitmap, dst: Bitmap, cx: Float, cy: Float, sx: Float, sy: Float, radius: Float, opacity: Float) {
    val w = dst.width; val h = dst.height
    val r = radius.coerceAtLeast(1f)
    val x0 = floor(cx - r).toInt().coerceAtLeast(0); val x1 = (cx + r).toInt().coerceAtMost(w - 1)
    val y0 = floor(cy - r).toInt().coerceAtLeast(0); val y1 = (cy + r).toInt().coerceAtMost(h - 1)
    if (x1 < x0 || y1 < y0) return
    for (y in y0..y1) for (x in x0..x1) {
        val d = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
        if (d > r) continue
        val fall = ((1f - d / r) * 2f).coerceAtMost(1f)
        val srcX = (sx + (x - cx)).roundToInt().coerceIn(0, src.width - 1)
        val srcY = (sy + (y - cy)).roundToInt().coerceIn(0, src.height - 1)
        val sc = src.getPixel(srcX, srcY)
        if (Color.alpha(sc) == 0) continue
        dst.setPixel(x, y, mixColor(dst.getPixel(x, y), sc, fall * opacity.coerceIn(0.05f, 1f)))
    }
}

/** Healing brush: pulls the low-frequency colour under the dab towards the surrounding ring. */
fun healDab(dst: Bitmap, cx: Float, cy: Float, radius: Float, opacity: Float) {
    val w = dst.width; val h = dst.height
    val r = radius.coerceAtLeast(1.5f)
    var sr = 0L; var sg = 0L; var sb = 0L; var n = 0
    val ringR = r * 1.15f
    val samples = 32
    for (i in 0 until samples) {
        val a = i * 2.0 * PI / samples
        for (k in 0 until 2) {
            val rr = if (k == 0) ringR else ringR * 1.25f
            val px = (cx + cos(a) * rr).roundToInt().coerceIn(0, w - 1)
            val py = (cy + sin(a) * rr).roundToInt().coerceIn(0, h - 1)
            val c = dst.getPixel(px, py)
            sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); n++
        }
    }
    if (n == 0) return
    val avg = Color.rgb((sr / n).toInt(), (sg / n).toInt(), (sb / n).toInt())
    val x0 = floor(cx - r).toInt().coerceAtLeast(0); val x1 = (cx + r).toInt().coerceAtMost(w - 1)
    val y0 = floor(cy - r).toInt().coerceAtLeast(0); val y1 = (cy + r).toInt().coerceAtMost(h - 1)
    for (y in y0..y1) for (x in x0..x1) {
        val d = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
        if (d > r) continue
        val fall = (1f - d / r).coerceIn(0f, 1f)
        val orig = dst.getPixel(x, y)
        // Keep luminance texture (orig - local grey) while replacing low-frequency colour with ring avg.
        val lum = (0.299f * Color.red(orig) + 0.587f * Color.green(orig) + 0.114f * Color.blue(orig))
        val avgLum = 0.299f * Color.red(avg) + 0.587f * Color.green(avg) + 0.114f * Color.blue(avg)
        val detail = (lum - avgLum) * 0.55f
        val healed = argbColor(
            Color.alpha(orig),
            (Color.red(avg) + detail).roundToInt(),
            (Color.green(avg) + detail).roundToInt(),
            (Color.blue(avg) + detail).roundToInt(),
        )
        dst.setPixel(x, y, mixColor(orig, healed, fall * opacity.coerceIn(0.05f, 1f)))
    }
}

/** Smudge brush: drags the image along the pointer with a soft circular falloff. */
fun smudgeDab(dst: Bitmap, cx: Float, cy: Float, dx: Float, dy: Float, radius: Float, opacity: Float) {
    if (dx == 0f && dy == 0f) return
    val w = dst.width; val h = dst.height
    val r = radius.coerceAtLeast(1f)
    val x0 = floor(cx - r).toInt().coerceAtLeast(0); val x1 = (cx + r).toInt().coerceAtMost(w - 1)
    val y0 = floor(cy - r).toInt().coerceAtLeast(0); val y1 = (cy + r).toInt().coerceAtMost(h - 1)
    if (x1 < x0 || y1 < y0) return
    val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
    val snap = IntArray(bw * bh); dst.getPixels(snap, 0, bw, x0, y0, bw, bh)
    val out = snap.copyOf()
    for (yj in 0 until bh) for (xi in 0 until bw) {
        val px = x0 + xi; val py = y0 + yj
        val d = hypot((px - cx).toDouble(), (py - cy).toDouble()).toFloat()
        if (d > r) continue
        val fall = (1f - d / r).coerceIn(0f, 1f)
        val sx = (px - dx * 0.9f).roundToInt().coerceIn(x0, x1) - x0
        val sy = (py - dy * 0.9f).roundToInt().coerceIn(y0, y1) - y0
        val pulled = snap[sy * bw + sx]
        out[yj * bw + xi] = mixColor(snap[yj * bw + xi], pulled, fall * opacity.coerceIn(0.05f, 1f))
    }
    dst.setPixels(out, 0, bw, x0, y0, bw, bh)
}

/** Dodge (lighten) / Burn (darken) with a soft brush, preserving hue by scaling RGB channels. */
fun dodgeBurnDab(dst: Bitmap, cx: Float, cy: Float, radius: Float, dodge: Boolean, opacity: Float) {
    val w = dst.width; val h = dst.height
    val r = radius.coerceAtLeast(1f)
    val x0 = floor(cx - r).toInt().coerceAtLeast(0); val x1 = (cx + r).toInt().coerceAtMost(w - 1)
    val y0 = floor(cy - r).toInt().coerceAtLeast(0); val y1 = (cy + r).toInt().coerceAtMost(h - 1)
    for (y in y0..y1) for (x in x0..x1) {
        val d = hypot((x - cx).toDouble(), (y - cy).toDouble()).toFloat()
        if (d > r) continue
        val fall = (1f - d / r).coerceIn(0f, 1f)
        val p = dst.getPixel(x, y)
        val k = if (dodge) 1f + 0.35f * fall * opacity else 1f - 0.35f * fall * opacity
        val r0 = Color.red(p); val g0 = Color.green(p); val b0 = Color.blue(p)
        val nr = if (dodge) r0 + (255 - r0) * (k - 1f) else r0 * k
        val ng = if (dodge) g0 + (255 - g0) * (k - 1f) else g0 * k
        val nb = if (dodge) b0 + (255 - b0) * (k - 1f) else b0 * k
        dst.setPixel(x, y, argbColor(Color.alpha(p), nr.roundToInt(), ng.roundToInt(), nb.roundToInt()))
    }
}

// ---------------------------------------------------------------------------
// Magnetic selection: snap a polyline onto the strongest image edges
// ---------------------------------------------------------------------------

/**
 * Refines the segment (x0,y0)-(x1,y1) onto local edges using dynamic programming over
 * perpendicular offsets: each of [steps] sample points picks an offset in [-search,+search]
 * maximising gradient magnitude with a smoothness penalty between neighbouring offsets.
 */
fun magneticRefineSegment(
    src: Bitmap, x0: Float, y0: Float, x1: Float, y1: Float,
    search: Int = 5, steps: Int = 24,
): List<Pair<Float, Float>> {
    val w = src.width; val h = src.height
    val dx = x1 - x0; val dy = y1 - y0
    val len = hypot(dx.toDouble(), dy.toDouble()).toFloat()
    if (len < 1f) return listOf(x0 to y0, x1 to y1)
    val nx = -dy / len; val ny = dx / len
    fun luma(x: Int, y: Int): Int {
        val p = src.getPixel(x.coerceIn(0, w - 1), y.coerceIn(0, h - 1))
        return (299 * Color.red(p) + 587 * Color.green(p) + 114 * Color.blue(p)) / 1000
    }
    fun edge(cx: Int, cy: Int): Float {
        val gx = luma(cx + 1, cy) - luma(cx - 1, cy)
        val gy = luma(cx, cy + 1) - luma(cx, cy - 1)
        return sqrt((gx * gx + gy * gy).toFloat())
    }
    val n = steps.coerceIn(6, 64)
    val offsets = search.coerceIn(0, 12)
    val width = offsets * 2 + 1
    val cost = Array(n + 1) { FloatArray(width) { 1e9f } }
    val back = Array(n + 1) { IntArray(width) { 0 } }
    for (k in 0..offsets) cost[0][k + offsets] = 0f
    val penalty = 34f
    for (i in 1..n) {
        val t = i.toFloat() / n
        val bx = x0 + dx * t; val by = y0 + dy * t
        for (o in -offsets..offsets) {
            val cx = (bx + nx * o).roundToInt(); val cy = (by + ny * o).roundToInt()
            val e = edge(cx, cy)
            var best = Float.MAX_VALUE; var bestJ = o + offsets
            for (pj in 0 until width) {
                val prevO = pj - offsets
                val c = cost[i - 1][pj] + penalty * abs(o - prevO)
                if (c < best) { best = c; bestJ = pj }
            }
            cost[i][o + offsets] = best - e
            back[i][o + offsets] = bestJ
        }
    }
    var idx = 0; var bestC = Float.MAX_VALUE
    for (j in 0 until width) if (cost[n][j] < bestC) { bestC = cost[n][j]; idx = j }
    val chosen = IntArray(n + 1)
    for (i in n downTo 1) { chosen[i] = idx - offsets; idx = back[i][idx] }
    chosen[0] = idx - offsets
    val out = ArrayList<Pair<Float, Float>>(n + 1)
    for (i in 0..n) {
        val t = i.toFloat() / n
        out += (x0 + dx * t + nx * chosen[i]) to (y0 + dy * t + ny * chosen[i])
    }
    return out
}

// ---------------------------------------------------------------------------
// Non-destructive layer styles: stroke, drop shadow, outer glow
// ---------------------------------------------------------------------------

data class LayerStyle(
    val strokeEnabled: Boolean = false,
    val strokeColor: Int = 0xFF000000.toInt(),
    val strokeWidth: Int = 3,
    val shadowEnabled: Boolean = false,
    val shadowColor: Int = 0xFF000000.toInt(),
    val shadowRadius: Int = 8,
    val shadowOpacity: Float = 0.65f,
    val shadowDx: Int = 5,
    val shadowDy: Int = 5,
    val glowEnabled: Boolean = false,
    val glowColor: Int = 0xFFCBF53F.toInt(),
    val glowRadius: Int = 10,
    val glowOpacity: Float = 0.75f,
) {
    val hasAny: Boolean get() = strokeEnabled || shadowEnabled || glowEnabled
}

private fun boxBlurAlpha(alpha: IntArray, w: Int, h: Int, radius: Int): IntArray {
    if (radius <= 0) return alpha.copyOf()
    var src = alpha.copyOf()
    val tmp = IntArray(alpha.size)
    repeat(3) {
        // horizontal
        for (y in 0 until h) {
            val row = y * w
            var sum = 0; var count = 0
            for (x in -radius..radius) { if (x in 0 until w) { sum += src[row + x]; count++ } }
            for (x in 0 until w) {
                tmp[row + x] = sum / count.coerceAtLeast(1)
                val out = x - radius; val inn = x + radius + 1
                if (out >= 0) { sum -= src[row + out]; count-- }
                if (inn < w) { sum += src[row + inn]; count++ }
            }
        }
        // vertical
        for (x in 0 until w) {
            var sum = 0; var count = 0
            for (y in -radius..radius) { if (y in 0 until h) { sum += tmp[y * w + x]; count++ } }
            for (y in 0 until h) {
                src[y * w + x] = sum / count.coerceAtLeast(1)
                val out = y - radius; val inn = y + radius + 1
                if (out >= 0) { sum -= tmp[out * w + x]; count-- }
                if (inn < h) { sum += tmp[inn * w + x]; count++ }
            }
        }
    }
    return src
}

private fun boxDilateAlpha(alpha: IntArray, w: Int, h: Int, radius: Int): IntArray {
    if (radius <= 0) return alpha.copyOf()
    val tmp = IntArray(alpha.size); val out = IntArray(alpha.size)
    for (y in 0 until h) {
        val row = y * w; var mx = 0
        for (i in 0..min(radius, w - 1)) mx = max(mx, alpha[row + i])
        for (x in 0 until w) {
            tmp[row + x] = mx
            val outX = x - radius; val inX = x + radius + 1
            val cur = alpha[row + x]
            if (inX < w) mx = max(mx, alpha[row + inX])
            if (outX >= 0 && alpha[row + outX] >= mx) {
                mx = 0
                for (k in max(0, x - radius + 1)..min(w - 1, x + radius + 1)) mx = max(mx, alpha[row + k])
            }
            // `cur` only used implicitly; recompute keeps box max correct.
        }
    }
    for (x in 0 until w) {
        var mx = 0
        for (i in 0..min(radius, h - 1)) mx = max(mx, tmp[i * w + x])
        for (y in 0 until h) {
            out[y * w + x] = mx
            val inY = y + radius + 1; val outY = y - radius
            if (inY < h) mx = max(mx, tmp[inY * w + x])
            if (outY >= 0 && tmp[outY * w + x] >= mx) {
                mx = 0
                for (k in max(0, y - radius + 1)..min(h - 1, y + radius + 1)) mx = max(mx, tmp[k * w + x])
            }
        }
    }
    return out
}

private fun styleLayerBitmap(alpha: IntArray, color: Int, w: Int, h: Int, opacity: Float): Bitmap {
    val out = IntArray(w * h)
    val r = Color.red(color); val g = Color.green(color); val b = Color.blue(color)
    for (i in alpha.indices) {
        val a = (alpha[i] * opacity.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    bmp.setPixels(out, 0, w, 0, 0, w, h)
    return bmp
}

/**
 * Renders the selected layer with its non-destructive effects (drop shadow, outer glow, stroke)
 * into a document-sized bitmap. The source layer bitmap is never modified, so effects can be
 * adjusted or disabled at any time; flattenDocument and export consume this rendered result.
 */
fun renderStyledLayer(layer: ImageLayer, docW: Int, docH: Int): Bitmap? {
    val style = layer.style
    if (!style.hasAny) return layer.bitmap
    val bmp = layer.bitmap
    val w = docW; val h = docH
    val px = IntArray(bmp.width * bmp.height)
    bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
    val alpha = IntArray(w * h)
    for (y in 0 until min(bmp.height, h)) {
        val srcRow = y * bmp.width
        val dstRow = y * w
        for (x in 0 until min(bmp.width, w)) alpha[dstRow + x] = Color.alpha(px[srcRow + x])
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    if (style.glowEnabled && style.glowRadius > 0) {
        val blurred = boxBlurAlpha(alpha, w, h, max(1, style.glowRadius / 2))
        val glow = styleLayerBitmap(blurred, style.glowColor, w, h, style.glowOpacity)
        canvas.drawBitmap(glow, 0f, 0f, paint); glow.recycle()
    }
    if (style.shadowEnabled) {
        val blurred = boxBlurAlpha(alpha, w, h, max(0, style.shadowRadius / 2))
        val shadow = styleLayerBitmap(blurred, style.shadowColor, w, h, style.shadowOpacity)
        canvas.drawBitmap(shadow, style.shadowDx.toFloat(), style.shadowDy.toFloat(), paint); shadow.recycle()
    }
    if (style.strokeEnabled && style.strokeWidth > 0) {
        val dilated = boxDilateAlpha(alpha, w, h, style.strokeWidth)
        // Ring = dilated silhouette minus original interior alpha.
        for (i in dilated.indices) dilated[i] = (dilated[i] - alpha[i]).coerceAtLeast(0)
        val stroke = styleLayerBitmap(dilated, style.strokeColor, w, h, 1f)
        canvas.drawBitmap(stroke, 0f, 0f, paint); stroke.recycle()
    }
    canvas.drawBitmap(bmp, 0f, 0f, paint)
    return out
}
