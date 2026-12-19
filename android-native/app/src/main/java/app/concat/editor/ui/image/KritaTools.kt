package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.sqrt
import kotlin.math.roundToInt
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.max

enum class SelectionShape { Rectangle, Ellipse, Lasso, Similar, Polygon, Brush, Magnetic }

enum class SelectionCombine { Replace, Add, Subtract, Intersect }

enum class SelectionModeEdit { Grow, Shrink, Feather, Border, Smooth }

/** Krita-style selection helpers: flood fill, mask building and masked layer edits. */

private fun colorDistance(a: Int, b: Int): Int {
    val dr = abs(Color.red(a) - Color.red(b))
    val dg = abs(Color.green(a) - Color.green(b))
    val db = abs(Color.blue(a) - Color.blue(b))
    val da = abs(Color.alpha(a) - Color.alpha(b))
    return max(max(dr, dg), max(db, da))
}

/**
 * Bucket fill starting at ([sx], [sy]). When [mask] is non-null only selected pixels (mask alpha
 * > 127) may be changed, matching Krita's "fill inside selection". Returns true when at least one
 * pixel changed. [src] must be a mutable bitmap with the same dimensions as [mask].
 */
fun floodFillBitmap(
    src: Bitmap,
    sx: Int,
    sy: Int,
    newColor: Int,
    tolerance: Int = 24,
    mask: Bitmap? = null,
): Boolean {
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0 || sx !in 0 until w || sy !in 0 until h) return false
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val maskPixels = if (mask != null && mask.width == w && mask.height == h) {
        IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) }
    } else null
    val start = sy * w + sx
    if (maskPixels != null && Color.alpha(maskPixels[start]) <= 127) return false
    val target = pixels[start]
    val tol = tolerance.coerceIn(0, 255)
    if (colorDistance(target, newColor) == 0) return false
    val queue = IntArray(w * h)
    var head = 0
    var tail = 0
    queue[tail++] = start
    var changed = false
    fun allowed(i: Int): Boolean = maskPixels == null || Color.alpha(maskPixels[i]) > 127
    fun matches(c: Int): Boolean = colorDistance(c, target) <= tol
    // Mark visited by replacing filled pixels; seed is only changed at pop time after match test.
    val visited = BooleanArray(w * h)
    visited[start] = true
    while (head < tail) {
        val i = queue[head++]
        if (!allowed(i) || !matches(pixels[i])) continue
        pixels[i] = newColor
        changed = true
        val x = i % w
        val y = i / w
        if (x > 0) { val n = i - 1; if (!visited[n]) { visited[n] = true; queue[tail++] = n } }
        if (x < w - 1) { val n = i + 1; if (!visited[n]) { visited[n] = true; queue[tail++] = n } }
        if (y > 0) { val n = i - w; if (!visited[n]) { visited[n] = true; queue[tail++] = n } }
        if (y < h - 1) { val n = i + w; if (!visited[n]) { visited[n] = true; queue[tail++] = n } }
    }
    if (changed) src.setPixels(pixels, 0, w, 0, 0, w, h)
    return changed
}

/** Replaces every pixel within [tolerance] of the seed colour (non-contiguous bucket fill). */
fun globalColorFillBitmap(
    src: Bitmap,
    sx: Int,
    sy: Int,
    newColor: Int,
    tolerance: Int = 24,
    mask: Bitmap? = null,
): Boolean {
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0 || sx !in 0 until w || sy !in 0 until h) return false
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val maskPixels = if (mask != null && mask.width == w && mask.height == h) {
        IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) }
    } else null
    val target = pixels[sy * w + sx]
    val tol = tolerance.coerceIn(0, 255)
    var changed = false
    for (i in pixels.indices) {
        if (maskPixels != null && Color.alpha(maskPixels[i]) <= 127) continue
        if (colorDistance(pixels[i], target) <= tol) {
            pixels[i] = newColor
            changed = true
        }
    }
    if (changed) src.setPixels(pixels, 0, w, 0, 0, w, h)
    return changed
}

/** Builds a white-on-transparent selection mask for normalized [rect]. */
fun buildSelectionMask(w: Int, h: Int, left: Float, top: Float, right: Float, bottom: Float, shape: SelectionShape): Bitmap {
    val mask = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val l = minOf(left, right).coerceIn(0f, 1f) * w
    val r = maxOf(left, right).coerceIn(0f, 1f) * w
    val t = minOf(top, bottom).coerceIn(0f, 1f) * h
    val b = maxOf(top, bottom).coerceIn(0f, 1f) * h
    if (r - l < 1f || b - t < 1f) return mask
    val canvas = Canvas(mask)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    val rect = RectF(l, t, r, b)
    if (shape == SelectionShape.Ellipse) canvas.drawOval(rect, paint) else canvas.drawRect(rect, paint)
    return mask
}

/** Returns the normalized bounding box of the mask's non-transparent pixels, or null if empty. */
fun selectionMaskBounds(mask: Bitmap): NormRect? {
    var minX = mask.width
    var minY = mask.height
    var maxX = -1
    var maxY = -1
    val row = IntArray(mask.width)
    for (y in 0 until mask.height) {
        mask.getPixels(row, 0, mask.width, 0, y, mask.width, 1)
        for (x in 0 until mask.width) {
            if (Color.alpha(row[x]) > 24) {
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
            }
        }
    }
    if (maxX < minX || maxY < minY) return null
    return NormRect(
        left = minX.toFloat() / mask.width,
        top = minY.toFloat() / mask.height,
        right = (maxX + 1).toFloat() / mask.width,
        bottom = (maxY + 1).toFloat() / mask.height,
    )
}

fun invertMask(mask: Bitmap): Bitmap {
    val w = mask.width
    val h = mask.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.eraseColor(Color.WHITE)
    val canvas = Canvas(out)
    canvas.drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
    return out
}

fun fillMasked(src: Bitmap, color: Int, mask: Bitmap) {
    val temp = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    temp.eraseColor(color)
    Canvas(temp).drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    Canvas(src).drawBitmap(temp, 0f, 0f, null)
    temp.recycle()
}

fun eraseMasked(src: Bitmap, mask: Bitmap) {
    Canvas(src).drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_OUT) })
}

/** Copies pixels inside the mask into a new transparent bitmap. */
fun copyMasked(src: Bitmap, mask: Bitmap): Bitmap {
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    Canvas(out).drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    return out
}

/** Builds a closed freehand lasso mask from normalized points. */
fun buildLassoSelectionMask(w: Int, h: Int, points: List<Pair<Float, Float>>): Bitmap {
    val mask = Bitmap.createBitmap(w.coerceAtLeast(1), h.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    if (points.size < 3) return mask
    val path = Path()
    val first = points.first()
    path.moveTo(first.first * w, first.second * h)
    for (i in 1 until points.size) {
        val p = points[i]
        path.lineTo(p.first * w, p.second * h)
    }
    path.close()
    Canvas(mask).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
    return mask
}

/** Magic-wand selection mask of the contiguous (or global) pixels similar to the seed colour. */
fun selectSimilarColorMask(
    src: Bitmap,
    sx: Int,
    sy: Int,
    tolerance: Int,
    contiguous: Boolean = true,
    existing: Bitmap? = null,
): Bitmap? {
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0 || sx !in 0 until w || sy !in 0 until h) return null
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val start = sy * w + sx
    val target = pixels[start]
    val tol = tolerance.coerceIn(0, 255)
    val selected = BooleanArray(w * h)
    if (contiguous) {
        val queue = IntArray(w * h)
        val visited = BooleanArray(w * h)
        var head = 0
        var tail = 0
        queue[tail++] = start
        visited[start] = true
        selected[start] = true
        while (head < tail) {
            val i = queue[head++]
            val x = i % w
            val y = i / w
            fun tryAdd(n: Int) {
                if (!visited[n] && colorDistance(pixels[n], target) <= tol) {
                    visited[n] = true
                    selected[n] = true
                    queue[tail++] = n
                }
            }
            if (x > 0) tryAdd(i - 1)
            if (x < w - 1) tryAdd(i + 1)
            if (y > 0) tryAdd(i - w)
            if (y < h - 1) tryAdd(i + w)
        }
    } else {
        for (i in pixels.indices) if (colorDistance(pixels[i], target) <= tol) selected[i] = true
    }
    // A pixel only stays selected when both the wand and the previous mask allow it.
    val existingPixels = if (existing != null && existing.width == w && existing.height == h) {
        IntArray(w * h).also { existing.getPixels(it, 0, w, 0, 0, w, h) }
    } else null
    val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val out = IntArray(w * h)
    var any = false
    for (i in out.indices) {
        val ok = selected[i] && (existingPixels == null || Color.alpha(existingPixels[i]) > 127)
        out[i] = if (ok) Color.WHITE else 0
        if (ok) any = true
    }
    if (!any) {
        mask.recycle()
        return null
    }
    mask.setPixels(out, 0, w, 0, 0, w, h)
    return mask
}

/** Moves the masked content (or the whole layer when [mask] is null) by ([dx], [dy]) document pixels. */
fun moveBitmapContent(src: Bitmap, mask: Bitmap?, dx: Int, dy: Int): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    if (mask == null || mask.width != src.width || mask.height != src.height) {
        canvas.drawBitmap(src, dx.toFloat(), dy.toFloat(), null)
        return out
    }
    val remaining = src.copy(Bitmap.Config.ARGB_8888, true)
    eraseMasked(remaining, mask)
    canvas.drawBitmap(remaining, 0f, 0f, null)
    remaining.recycle()
    val moved = src.copy(Bitmap.Config.ARGB_8888, true)
    val clip = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    Canvas(moved).drawBitmap(mask, 0f, 0f, clip)
    canvas.drawBitmap(moved, dx.toFloat(), dy.toFloat(), null)
    moved.recycle()
    return out
}

/**
 * Draws a linear or radial two-colour gradient from ([x0],[y0]) to ([x1],[y1]) directly onto
 * [src], respecting the optional selection [mask]. Returns true if pixels changed.
 */
fun drawGradientOnBitmap(
    src: Bitmap,
    x0: Float,
    y0: Float,
    x1: Float,
    y1: Float,
    colorA: Int,
    colorB: Int,
    radial: Boolean = false,
    mask: Bitmap? = null,
): Boolean {
    val dx = x1 - x0
    val dy = y1 - y0
    val len2 = dx * dx + dy * dy
    val len = sqrt(len2)
    if (len < 1f) return false
    val w = src.width
    val h = src.height
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val maskPixels = if (mask != null && mask.width == w && mask.height == h) {
        IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) }
    } else null
    val ar = Color.red(colorA).toFloat(); val ag = Color.green(colorA).toFloat(); val ab = Color.blue(colorA).toFloat(); val aa = Color.alpha(colorA).toFloat()
    val br = Color.red(colorB).toFloat(); val bg = Color.green(colorB).toFloat(); val bb = Color.blue(colorB).toFloat(); val ba = Color.alpha(colorB).toFloat()
    for (py in 0 until h) for (px in 0 until w) {
        val i = py * w + px
        val maskA = maskPixels?.let { Color.alpha(it[i]) / 255f } ?: 1f
        if (maskA <= 0f) continue
        val t = if (radial) {
            val rx = px - x0; val ry = py - y0
            (sqrt(rx * rx + ry * ry) / len).coerceIn(0f, 1f)
        } else {
            (((px - x0) * dx + (py - y0) * dy) / len2).coerceIn(0f, 1f)
        }
        val gr = (ar + (br - ar) * t) / 255f
        val gg = (ag + (bg - ag) * t) / 255f
        val gb = (ab + (bb - ab) * t) / 255f
        val ga = ((aa + (ba - aa) * t) / 255f) * maskA
        val c = pixels[i]
        val sr = Color.red(c) / 255f; val sg = Color.green(c) / 255f; val sb = Color.blue(c) / 255f
        val sa = Color.alpha(c) / 255f
        val outA = ga + sa * (1f - ga)
        val outR = if (outA > 0f) (gr * ga + sr * sa * (1f - ga)) / outA else 0f
        val outG = if (outA > 0f) (gg * ga + sg * sa * (1f - ga)) / outA else 0f
        val outB = if (outA > 0f) (gb * ga + sb * sa * (1f - ga)) / outA else 0f
        pixels[i] = Color.argb(
            (outA * 255f).roundToInt().coerceIn(0, 255),
            (outR * 255f).roundToInt().coerceIn(0, 255),
            (outG * 255f).roundToInt().coerceIn(0, 255),
            (outB * 255f).roundToInt().coerceIn(0, 255),
        )
    }
    src.setPixels(pixels, 0, w, 0, 0, w, h)
    return true
}

/** Combines two white-on-transparent selection masks with a boolean operation (mask alpha is the coverage). */
fun combineSelectionMasks(base: Bitmap, incoming: Bitmap, mode: SelectionCombine): Bitmap {
    val w = base.width.coerceAtMost(incoming.width)
    val h = base.height.coerceAtMost(incoming.height)
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val a = IntArray(w * h); val b = IntArray(w * h)
    base.getPixels(a, 0, w, 0, 0, w, h)
    incoming.getPixels(b, 0, w, 0, 0, w, h)
    val o = IntArray(w * h)
    for (i in o.indices) {
        val aa = Color.alpha(a[i])
        val ba = Color.alpha(b[i])
        val alpha = when (mode) {
            SelectionCombine.Replace -> ba
            SelectionCombine.Add -> maxOf(aa, ba)
            SelectionCombine.Subtract -> (aa * (255 - ba) / 255f).roundToInt().coerceIn(0, 255)
            SelectionCombine.Intersect -> minOf(aa, ba)
        }
        o[i] = if (alpha > 0) Color.argb(alpha, 255, 255, 255) else 0
    }
    out.setPixels(o, 0, w, 0, 0, w, h)
    return out
}

/**
 * Grows, shrinks, feathers, adds a border ring or smooths a selection mask by [radius] pixels.
 * Grow/shrink/border use separable max/min filters (fast); feather box-blurs alpha; smooth
 * box-blurs the alpha then thresholds at half coverage so a jagged edge follows a soft outline.
 * Border selects the ring around the current edge (dilate minus the original mask).
 */
fun modifySelectionMask(mask: Bitmap, radius: Int, mode: SelectionModeEdit): Bitmap {
    val w = mask.width; val h = mask.height
    val r = radius.coerceIn(0, 32)
    if (r == 0) return mask.copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(w * h); mask.getPixels(px, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    if (mode == SelectionModeEdit.Feather || mode == SelectionModeEdit.Smooth) {
        var a = FloatArray(w * h) { Color.alpha(px[it]).toFloat() }
        repeat(2) {
            val tmp = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var sum = 0f; var n = 0
                for (k in -r..r) { val xx = x + k; if (xx in 0 until w) { sum += a[y * w + xx]; n++ } }
                tmp[y * w + x] = sum / n
            }
            val b = FloatArray(w * h)
            for (y in 0 until h) for (x in 0 until w) {
                var sum = 0f; var n = 0
                for (k in -r..r) { val yy = y + k; if (yy in 0 until h) { sum += tmp[yy * w + x]; n++ } }
                b[y * w + x] = sum / n
            }
            a = b
        }
        for (i in out.indices) {
            if (mode == SelectionModeEdit.Feather) {
                out[i] = Color.argb(a[i].roundToInt().coerceIn(0, 255), 255, 255, 255)
            } else {
                out[i] = if (a[i] >= 127.5f) Color.WHITE else 0
            }
        }
    } else {
        val grow = mode != SelectionModeEdit.Shrink
        val orig = BooleanArray(w * h) { Color.alpha(px[it]) > 127 }
        var a = orig.copyOf()
        val tmp = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = !grow
            for (k in -r..r) {
                val xx = x + k
                if (xx in 0 until w) {
                    val q = a[y * w + xx]
                    if (grow) { if (q) { v = true; break } } else { if (!q) { v = false; break } }
                } else if (!grow) { v = false; break }
            }
            tmp[y * w + x] = v
        }
        val grown = BooleanArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            var v = !grow
            for (k in -r..r) {
                val yy = y + k
                if (yy in 0 until h) {
                    val q = tmp[yy * w + x]
                    if (grow) { if (q) { v = true; break } } else { if (!q) { v = false; break } }
                } else if (!grow) { v = false; break }
            }
            grown[y * w + x] = v
        }
        for (i in out.indices) {
            out[i] = when (mode) {
                SelectionModeEdit.Border -> if (grown[i] && !orig[i]) Color.WHITE else 0
                else -> if (grown[i]) Color.WHITE else 0
            }
        }
    }
    val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    res.setPixels(out, 0, w, 0, 0, w, h)
    return res
}

/**
 * Smart subject selection / AI-style segmentation without a neural model:
 * samples colours along the image border, flood-fills the connected background region
 * from the border through pixels close to those colours, then treats the remainder as
 * the subject. A small feather softens the matte edge. Returns null when nothing separates.
 */
fun subjectSelectionMask(src: Bitmap, tolerance: Int = 48, featherRadius: Int = 2): Bitmap? {
    val w = src.width; val h = src.height
    if (w < 2 || h < 2) return null
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    // Build a compact border colour palette (5-bit quantised buckets with running averages).
    val buckets = HashMap<Int, IntArray>()
    fun addBorder(x: Int, y: Int) {
        val c = pixels[y * w + x]
        if (Color.alpha(c) < 8) return
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        val key = ((r shr 4) shl 8) or ((g shr 4) shl 4) or (b shr 4)
        val arr = buckets.getOrPut(key) { IntArray(4) }
        arr[0]++; arr[1] += r; arr[2] += g; arr[3] += b
    }
    for (x in 0 until w) { addBorder(x, 0); addBorder(x, h - 1) }
    for (y in 0 until h) { addBorder(0, y); addBorder(w - 1, y) }
    if (buckets.isEmpty()) return null
    val palette = buckets.values.map { intArrayOf(it[1] / it[0], it[2] / it[0], it[3] / it[0]) }
    val tol = tolerance.coerceIn(4, 200)
    fun matchesBorder(c: Int): Boolean {
        val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
        for (p in palette) {
            if (maxOf(abs(r - p[0]), abs(g - p[1]), abs(b - p[2])) <= tol) return true
        }
        return false
    }
    val bg = BooleanArray(w * h)
    val queue = IntArray(w * h)
    var head = 0; var tail = 0
    fun seed(i: Int) {
        if (!bg[i] && matchesBorder(pixels[i])) { bg[i] = true; queue[tail++] = i }
    }
    for (x in 0 until w) { seed(x); seed((h - 1) * w + x) }
    for (y in 0 until h) { seed(y * w); seed(y * w + w - 1) }
    while (head < tail) {
        val i = queue[head++]
        val x = i % w; val y = i / w
        fun tryPush(n: Int) { if (!bg[n] && matchesBorder(pixels[n])) { bg[n] = true; queue[tail++] = n } }
        if (x > 0) tryPush(i - 1)
        if (x < w - 1) tryPush(i + 1)
        if (y > 0) tryPush(i - w)
        if (y < h - 1) tryPush(i + w)
    }
    var fgCount = 0
    val maskPx = IntArray(w * h)
    for (i in maskPx.indices) {
        if (!bg[i] && Color.alpha(pixels[i]) > 8) { maskPx[i] = Color.WHITE; fgCount++ }
    }
    if (fgCount == 0 || fgCount == w * h) return null
    val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    mask.setPixels(maskPx, 0, w, 0, 0, w, h)
    if (featherRadius <= 0) return mask
    val soft = modifySelectionMask(mask, featherRadius.coerceIn(1, 12), SelectionModeEdit.Feather)
    mask.recycle()
    return soft
}

/** Cuts the detected subject out of [src] onto transparency using [subjectSelectionMask]. */
fun cutoutBitmap(src: Bitmap, tolerance: Int = 48, featherRadius: Int = 2): Bitmap {
    val mask = subjectSelectionMask(src, tolerance, featherRadius) ?: return src.copy(Bitmap.Config.ARGB_8888, true)
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    Canvas(out).drawBitmap(mask, 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
    mask.recycle()
    return out
}

// ---- Krita-style perspective crop / quad warp --------------------------------

/** A corner in normalized document coordinates (0..1). */
data class NormPoint(val x: Float, val y: Float)

/** Default quad: the four corners of [rect] in TL, TR, BR, BL order. */
fun defaultPerspectiveCorners(rect: NormRect = NormRect()): List<NormPoint> = listOf(
    NormPoint(rect.left, rect.top),
    NormPoint(rect.right, rect.top),
    NormPoint(rect.right, rect.bottom),
    NormPoint(rect.left, rect.bottom),
)

/** True for a simple, strictly convex quad in TL, TR, BR, BL order (no bow-ties / collinear corners). */
fun perspectiveQuadValid(corners: List<NormPoint>): Boolean {
    if (corners.size != 4) return false
    if (corners.any { !it.x.isFinite() || !it.y.isFinite() || it.x < 0f || it.x > 1f || it.y < 0f || it.y > 1f }) return false
    var sign = 0.0
    for (i in 0 until 4) {
        val a = corners[i]
        val b = corners[(i + 1) % 4]
        val c = corners[(i + 2) % 4]
        val cross = (b.x - a.x).toDouble() * (c.y - b.y) - (b.y - a.y).toDouble() * (c.x - b.x)
        if (abs(cross) < 1e-7) return false
        val s = if (cross > 0) 1.0 else -1.0
        if (sign == 0.0) sign = s else if (sign != s) return false
    }
    var area = 0.0
    for (i in 0 until 4) {
        val a = corners[i]
        val b = corners[(i + 1) % 4]
        area += a.x.toDouble() * b.y - b.x.toDouble() * a.y
    }
    return abs(area) * 0.5 > 1e-4
}

/** Output rectangle size for a perspective warp: longest opposite edges, capped for memory safety. */
fun perspectiveOutputSize(corners: List<NormPoint>, docW: Int, docH: Int): Pair<Int, Int> {
    fun len(a: NormPoint, b: NormPoint): Float {
        val dx = (a.x - b.x) * docW
        val dy = (a.y - b.y) * docH
        return sqrt(dx * dx + dy * dy)
    }
    val w = max(len(corners[0], corners[1]), len(corners[3], corners[2])).roundToInt().coerceIn(2, 4096)
    val h = max(len(corners[0], corners[3]), len(corners[1], corners[2])).roundToInt().coerceIn(2, 4096)
    return w to h
}

/**
 * Maps the quad [corners] (normalized TL, TR, BR, BL) onto a full [outW]x[outH] rectangle using a
 * homography plus premultiplied bilinear sampling. Pixels whose source falls outside the bitmap
 * stay transparent, so rotated/perspective-cropped corners come out clean.
 */
fun perspectiveWarpBitmap(src: Bitmap, corners: List<NormPoint>, outW: Int, outH: Int): Bitmap? {
    if (outW <= 0 || outH <= 0 || !perspectiveQuadValid(corners)) return null
    val sw = src.width
    val sh = src.height
    val qx = DoubleArray(4) { corners[it].x.toDouble() * sw }
    val qy = DoubleArray(4) { corners[it].y.toDouble() * sh }
    val x0 = qx[0]; val y0 = qy[0]
    val x1 = qx[1]; val y1 = qy[1]
    val x2 = qx[2]; val y2 = qy[2]
    val x3 = qx[3]; val y3 = qy[3]
    val dx1 = x1 - x2; val dx2 = x3 - x2; val dx3 = x0 - x1 + x2 - x3
    val dy1 = y1 - y2; val dy2 = y3 - y2; val dy3 = y0 - y1 + y2 - y3
    val a: Double; val b: Double; val c: Double
    val d: Double; val e: Double; val f: Double
    val g: Double; val h: Double
    if (abs(dx3) < 1e-12 && abs(dy3) < 1e-12) {
        a = x1 - x0; b = x3 - x0; c = x0
        d = y1 - y0; e = y3 - y0; f = y0
        g = 0.0; h = 0.0
    } else {
        val denom = dx1 * dy2 - dx2 * dy1
        if (abs(denom) < 1e-12) return null
        g = (dx3 * dy2 - dx2 * dy3) / denom
        h = (dx1 * dy3 - dx3 * dy1) / denom
        a = x1 - x0 + g * x1; b = x3 - x0 + h * x3; c = x0
        d = y1 - y0 + g * y1; e = y3 - y0 + h * y3; f = y0
    }
    val pixels = IntArray(sw * sh)
    src.getPixels(pixels, 0, sw, 0, 0, sw, sh)
    val out = IntArray(outW * outH)
    for (py in 0 until outH) {
        val v = (py + 0.5) / outH
        for (px in 0 until outW) {
            val u = (px + 0.5) / outW
            val w = g * u + h * v + 1.0
            if (abs(w) < 1e-12) continue
            val sx = (a * u + b * v + c) / w - 0.5
            val sy = (d * u + e * v + f) / w - 0.5
            if (sx < -0.5 || sy < -0.5 || sx > sw - 0.5 || sy > sh - 0.5) continue
            val ix = kotlin.math.floor(sx).toInt()
            val iy = kotlin.math.floor(sy).toInt()
            val fx = sx - ix
            val fy = sy - iy
            var rAcc = 0.0; var gAcc = 0.0; var bAcc = 0.0; var aAcc = 0.0
            for (j in 0..1) {
                val yy = (iy + j).coerceIn(0, sh - 1)
                val wy = if (j == 0) 1.0 - fy else fy
                for (i in 0..1) {
                    val xx = (ix + i).coerceIn(0, sw - 1)
                    val wt = wy * (if (i == 0) 1.0 - fx else fx)
                    val p = pixels[yy * sw + xx]
                    val pa = (p ushr 24 and 0xFF) / 255.0
                    rAcc += (p ushr 16 and 0xFF) * pa * wt
                    gAcc += (p ushr 8 and 0xFF) * pa * wt
                    bAcc += (p and 0xFF) * pa * wt
                    aAcc += pa * wt
                }
            }
            if (aAcc <= 1e-9) continue
            val oa = (aAcc * 255.0).roundToInt().coerceIn(0, 255)
            val or = (rAcc / aAcc).roundToInt().coerceIn(0, 255)
            val og = (gAcc / aAcc).roundToInt().coerceIn(0, 255)
            val ob = (bAcc / aAcc).roundToInt().coerceIn(0, 255)
            out[py * outW + px] = (oa shl 24) or (or shl 16) or (og shl 8) or ob
        }
    }
    return Bitmap.createBitmap(out, outW, outH, Bitmap.Config.ARGB_8888)
}

/** Selects every pixel of [src] whose alpha is at least [threshold] (0..1). */
fun opaqueSelectionMask(src: Bitmap, threshold: Float = 0.5f): Bitmap? {
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0) return null
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    val minAlpha = (threshold.coerceIn(0f, 1f) * 255f).roundToInt()
    var any = false
    for (i in pixels.indices) {
        if ((pixels[i] ushr 24 and 0xFF) >= minAlpha) {
            out[i] = Color.WHITE
            any = true
        }
    }
    if (!any) return null
    return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888)
}

/** Paints one round dab into a selection mask: white add, or transparent clear for subtract. */
fun paintSelectionBrush(mask: Bitmap, cx: Float, cy: Float, radius: Float, add: Boolean) {
    if (radius <= 0f || mask.isRecycled) return
    val canvas = Canvas(mask)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
        if (!add) xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    canvas.drawCircle(cx, cy, radius, paint)
    paint.xfermode = null
}

/**
 * Copies the pixels of [src] inside [mask] (soft mask alpha honoured) cropped to the tight
 * normalized [bounds] rectangle into a new transparent ARGB_8888 bitmap, e.g. for a clipboard.
 */
fun copyMaskedCrop(src: Bitmap, mask: Bitmap, bounds: NormRect): Bitmap? {
    if (src.isRecycled || mask.isRecycled) return null
    val x0 = (bounds.left * src.width).roundToInt().coerceIn(0, src.width)
    val y0 = (bounds.top * src.height).roundToInt().coerceIn(0, src.height)
    val x1 = (bounds.right * src.width).roundToInt().coerceIn(0, src.width)
    val y1 = (bounds.bottom * src.height).roundToInt().coerceIn(0, src.height)
    val w = x1 - x0
    val h = y1 - y0
    if (w <= 0 || h <= 0) return null
    val full = copyMasked(src, mask)
    val out = Bitmap.createBitmap(full, x0, y0, w, h)
    if (out !== full && !full.isRecycled) full.recycle()
    return out.copy(Bitmap.Config.ARGB_8888, true).also { safe ->
        if (out !== safe && !out.isRecycled) out.recycle()
    }
}

/** Draws [src] at integer document position ([x], [y]) on a new docW×docH transparent bitmap. */
fun placeBitmapOnCanvas(src: Bitmap, docW: Int, docH: Int, x: Int, y: Int): Bitmap {
    val out = Bitmap.createBitmap(docW.coerceAtLeast(1), docH.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    if (src.isRecycled) return out
    Canvas(out).drawBitmap(src, x.toFloat(), y.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
    return out
}

/** Shifts a full-document selection mask by integer pixels; pixels outside the document drop. */
fun translateMask(mask: Bitmap, dx: Int, dy: Int): Bitmap {
    val out = Bitmap.createBitmap(mask.width.coerceAtLeast(1), mask.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    if (!mask.isRecycled) Canvas(out).drawBitmap(mask, dx.toFloat(), dy.toFloat(), Paint(Paint.ANTI_ALIAS_FLAG))
    return out
}
