// SPDX-License-Identifier: AGPL-3.0-or-later
// Image filters and colour adjustments for the image editor.
// Ported and adapted from the filter catalogues and colour pipelines of
// Image Toolbox (T8RIN/ImageToolbox, Apache-2.0) and Krita (KDE/krita, GPL-3.0-or-later).

package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** The colour adjustments Krita applies to a layer (HSV-style controls). */
data class AdjustmentParams(
    val brightness: Int = 0,
    val contrast: Int = 0,
    val saturation: Int = 0,
    val hue: Int = 0,
    val temperature: Int = 0,
    val exposure: Int = 0,
) {
    val isNeutral: Boolean
        get() = brightness == 0 && contrast == 0 && saturation == 0 && hue == 0 && temperature == 0 && exposure == 0

    fun reset() = AdjustmentParams()
}

/** Filter catalogue modelled after Image Toolbox's filter list (colour, tone, film and pixel effects). */
enum class FilterPreset(val id: String) {
    Original("original"),
    Bw("bw"),
    Invert("invert"),
    Sepia("sepia"),
    Vintage("vintage"),
    Film("film"),
    Vivid("vivid"),
    Soft("soft"),
    Cool("cool"),
    Warm("warm"),
    TealOrange("tealOrange"),
    Pink("pink"),
    Dreamy("dreamy"),
    Dark("dark"),
    HighContrast("highContrast"),
    Faded("faded"),
    Japanese("japanese"),
    Cream("cream"),
    Cyber("cyber"),
    Neon("neon"),
    Red("red"),
    Green("green"),
    Blue("blue"),
    Purple("purple"),
    Orange("orange"),
    OldPhoto("oldPhoto"),
    LightLeak("lightLeak"),
    Vignette("vignette"),
    Grain("grain"),
    Blur("blur"),
    Gaussian("gaussian"),
    Mosaic("mosaic"),
    Pixel("pixel"),
    Sharpen("sharpen"),
    Emboss("emboss"),
    Sketch("sketch"),
    Comic("comic"),
    Posterize("posterize"),
    Threshold("threshold"),
    Scanline("scanline"),
    Glitch("glitch"),
    Bloom("bloom"),
    OilPaint("oilPaint"),
    Twirl("twirl"),
    Bulge("bulge"),
    Relight("relight");

    val isPixelEffect: Boolean
        get() = this in setOf(
            OldPhoto, LightLeak, Vignette, Grain, Blur, Gaussian, Mosaic, Pixel,
            Sharpen, Emboss, Sketch, Comic, Posterize, Threshold, Scanline, Glitch, Bloom,
            OilPaint, Twirl, Bulge, Relight,
        )
}

private fun cm(vararg values: Float) = ColorMatrix(values)

private fun ColorMatrix.add(m: ColorMatrix): ColorMatrix = apply { postConcat(m) }

private fun scaleMatrix(r: Float, g: Float, b: Float): ColorMatrix =
    cm(r, 0f, 0f, 0f, 0f, 0f, g, 0f, 0f, 0f, 0f, 0f, b, 0f, 0f, 0f, 0f, 0f, 1f, 0f)

private fun offsetMatrix(r: Float, g: Float, b: Float): ColorMatrix =
    cm(1f, 0f, 0f, 0f, r, 0f, 1f, 0f, 0f, g, 0f, 0f, 1f, 0f, b, 0f, 0f, 0f, 1f, 0f)

/** Builds the combined colour matrix for the "Adjust" panel. */
fun buildAdjustmentMatrix(p: AdjustmentParams): ColorMatrix {
    val out = ColorMatrix()
    if (p.exposure != 0) {
        val f = 2f.pow(p.exposure / 100f).coerceIn(0.25f, 4f)
        out.add(scaleMatrix(f, f, f))
    }
    if (p.temperature != 0) {
        val t = p.temperature / 100f
        out.add(scaleMatrix(1f + t * 0.28f, 1f + t * 0.05f, 1f - t * 0.28f))
    }
    if (p.brightness != 0) {
        val b = p.brightness * 1.15f
        out.add(offsetMatrix(b, b, b))
    }
    if (p.contrast != 0) {
        val f = 1f + p.contrast / 100f
        val o = 128f * (1f - f)
        out.add(cm(f, 0f, 0f, 0f, o, 0f, f, 0f, 0f, o, 0f, 0f, f, 0f, o, 0f, 0f, 0f, 1f, 0f))
    }
    if (p.saturation != 0) {
        val sat = (1f + p.saturation / 100f).coerceIn(0f, 2.5f)
        out.add(ColorMatrix().apply { setSaturation(sat) })
    }
    if (p.hue != 0) {
        out.add(ColorMatrix().apply { setRotate(0, p.hue.toFloat()) })
    }
    return out
}

private fun baseAdjust(p: AdjustmentParams): ColorMatrix = buildAdjustmentMatrix(p)

/** The colour-matrix part of each filter preset; null for pixel effects. */
private fun presetMatrix(preset: FilterPreset): ColorMatrix? {
    fun adj(b: Int = 0, c: Int = 0, s: Int = 0, h: Int = 0, t: Int = 0, e: Int = 0) =
        baseAdjust(AdjustmentParams(b, c, s, h, t, e))
    return when (preset) {
        FilterPreset.Bw -> ColorMatrix().apply { setSaturation(0f) }
        FilterPreset.Invert -> cm(
            -1f, 0f, 0f, 0f, 255f,
            0f, -1f, 0f, 0f, 255f,
            0f, 0f, -1f, 0f, 255f,
            0f, 0f, 0f, 1f, 0f,
        )
        FilterPreset.Sepia -> cm(
            0.393f, 0.769f, 0.189f, 0f, 0f,
            0.349f, 0.686f, 0.168f, 0f, 0f,
            0.272f, 0.534f, 0.131f, 0f, 0f,
            0f, 0f, 0f, 1f, 0f,
        )
        FilterPreset.Vintage -> baseAdjust(AdjustmentParams(brightness = 8, contrast = -12, saturation = -28, temperature = 28)).apply {
            add(offsetMatrix(8f, 2f, -8f))
        }
        FilterPreset.Film -> adj(b = -4, c = 14, s = -15, t = 8).apply { add(offsetMatrix(0f, 4f, 12f)) }
        FilterPreset.Vivid -> adj(c = 14, s = 45)
        FilterPreset.Soft -> adj(b = 16, c = -14, s = -10, t = 8)
        FilterPreset.Cool -> adj(b = 2, s = 6, t = -45)
        FilterPreset.Warm -> adj(b = 4, s = 8, t = 45)
        FilterPreset.TealOrange -> adj(c = 12, s = 24, t = 16).apply {
            add(cm(
                1.06f, 0.02f, -0.02f, 0f, 0f,
                0f, 1.02f, 0.04f, 0f, 4f,
                -0.03f, 0.04f, 1.04f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            ))
        }
        FilterPreset.Pink -> adj(b = 12, c = -4, s = 8, t = 20).apply { add(scaleMatrix(1.06f, 0.97f, 1.04f)) }
        FilterPreset.Dreamy -> adj(b = 20, c = -18, s = 14, t = 18).apply { add(offsetMatrix(6f, 0f, 8f)) }
        FilterPreset.Dark -> adj(b = -42, c = 24, s = -16)
        FilterPreset.HighContrast -> adj(c = 55)
        FilterPreset.Faded -> adj(b = 20, c = -20, s = -35)
        FilterPreset.Japanese -> adj(b = 16, c = -8, s = -12, t = -14).apply { add(offsetMatrix(0f, 3f, 5f)) }
        FilterPreset.Cream -> adj(b = 12, c = -6, s = -6, t = 20)
        FilterPreset.Cyber -> adj(c = 22, s = 34, h = -24, t = -16).apply { add(scaleMatrix(1.08f, 0.9f, 1.28f)) }
        FilterPreset.Neon -> adj(c = 34, s = 85, h = 22)
        FilterPreset.Red -> adj(s = 12, c = 8).apply { add(scaleMatrix(1.18f, 0.9f, 0.9f)) }
        FilterPreset.Green -> adj(s = 10).apply { add(scaleMatrix(0.92f, 1.16f, 0.92f)) }
        FilterPreset.Blue -> adj(s = 10, t = -10).apply { add(scaleMatrix(0.9f, 0.98f, 1.22f)) }
        FilterPreset.Purple -> adj(s = 12, h = -18).apply { add(scaleMatrix(1.08f, 0.88f, 1.22f)) }
        FilterPreset.Orange -> adj(s = 14, t = 24).apply { add(scaleMatrix(1.12f, 1.02f, 0.84f)) }
        else -> null
    }
}

fun applyColorMatrix(src: Bitmap, matrix: ColorMatrix): Bitmap {
    val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        colorFilter = ColorMatrixColorFilter(matrix)
    }
    Canvas(out).drawBitmap(src, 0f, 0f, paint)
    return out
}

fun applyAdjustments(src: Bitmap, p: AdjustmentParams): Bitmap {
    if (p.isNeutral) return src.copy(Bitmap.Config.ARGB_8888, true)
    return applyColorMatrix(src, buildAdjustmentMatrix(p))
}

/** Scales an image so its longest side is at most [maxSide]; returns the same bitmap when already small. */
fun scaleToMaxSide(src: Bitmap, maxSide: Int): Bitmap {
    val longest = max(src.width, src.height)
    if (longest <= maxSide) return src
    val ratio = maxSide.toFloat() / longest
    val w = max(1, (src.width * ratio).toInt())
    val h = max(1, (src.height * ratio).toInt())
    return Bitmap.createScaledBitmap(src, w, h, true)
}

/** Blends [effect] over [original] with the given opacity (0..1). */
fun blendBitmaps(original: Bitmap, effect: Bitmap, alpha: Float): Bitmap {
    if (alpha <= 0f) return original.copy(Bitmap.Config.ARGB_8888, true)
    if (alpha >= 1f) return effect.copy(Bitmap.Config.ARGB_8888, true)
    val out = original.copy(Bitmap.Config.ARGB_8888, true)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        this.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
    }
    Canvas(out).drawBitmap(effect, 0f, 0f, paint)
    return out
}

/** Applies a filter preset to [src], returning a fresh bitmap (original is untouched). */
fun applyFilter(src: Bitmap, preset: FilterPreset): Bitmap {
    if (preset == FilterPreset.Original) return src.copy(Bitmap.Config.ARGB_8888, true)
    val matrix = presetMatrix(preset)
    if (matrix != null) return applyColorMatrix(src, matrix)

    val w = src.width
    val h = src.height
    val inPx = IntArray(w * h)
    src.getPixels(inPx, 0, w, 0, 0, w, h)
    val outPx: IntArray = when (preset) {
        FilterPreset.Vignette -> vignette(inPx, w, h, 0.78f)
        FilterPreset.Grain -> grain(inPx, w, h, 34)
        FilterPreset.OldPhoto -> oldPhoto(inPx, w, h)
        FilterPreset.LightLeak -> lightLeak(inPx, w, h)
        FilterPreset.Blur -> boxBlur(inPx, w, h, max(2, min(w, h) / 140))
        FilterPreset.Gaussian -> gaussianBlur(inPx, w, h)
        FilterPreset.Mosaic -> pixelate(inPx, w, h, max(8, min(w, h) / 42))
        FilterPreset.Pixel -> pixelate(inPx, w, h, max(4, min(w, h) / 110))
        FilterPreset.Sharpen -> convolve(inPx, w, h, floatArrayOf(0f, -1f, 0f, -1f, 5f, -1f, 0f, -1f, 0f), 0f)
        FilterPreset.Emboss -> convolve(inPx, w, h, floatArrayOf(-2f, -1f, 0f, -1f, 1f, 1f, 0f, 1f, 2f), 128f)
        FilterPreset.Sketch -> sketch(inPx, w, h)
        FilterPreset.Comic -> comic(inPx, w, h)
        FilterPreset.Posterize -> posterize(inPx, 6)
        FilterPreset.Threshold -> threshold(inPx, 132)
        FilterPreset.Scanline -> scanline(inPx, w)
        FilterPreset.Glitch -> glitch(inPx, w, h)
        FilterPreset.Bloom -> bloom(inPx, w, h)
        FilterPreset.OilPaint -> oilPaint(inPx, w, h)
        FilterPreset.Twirl -> twirl(inPx, w, h)
        FilterPreset.Bulge -> bulge(inPx, w, h)
        FilterPreset.Relight -> relight(inPx, w, h)
        else -> inPx
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(outPx, 0, w, 0, 0, w, h)
    return out
}

/** Applies a filter and mixes it back over the original according to [strength] (0..1). */
fun applyFilterWithStrength(src: Bitmap, preset: FilterPreset, strength: Float): Bitmap {
    if (preset == FilterPreset.Original || strength <= 0f) return src.copy(Bitmap.Config.ARGB_8888, true)
    val effect = applyFilter(src, preset)
    if (strength >= 1f) return effect
    val out = blendBitmaps(src, effect, strength)
    effect.recycle()
    return out
}

// ---- pixel effects -------------------------------------------------------

private fun clamp(v: Int): Int = if (v < 0) 0 else if (v > 255) 255 else v

private fun vignette(px: IntArray, w: Int, h: Int, strength: Float): IntArray {
    val out = IntArray(px.size)
    val cx = (w - 1) / 2f
    val cy = (h - 1) / 2f
    val maxD = sqrt(cx * cx + cy * cy)
    for (y in 0 until h) {
        val dy = (y - cy) / maxD
        for (x in 0 until w) {
            val dx = (x - cx) / maxD
            val d = sqrt(dx * dx + dy * dy)
            val f = (1f - strength * d * d).coerceIn(0.15f, 1f)
            val c = px[y * w + x]
            out[y * w + x] = Color.argb(
                Color.alpha(c),
                (Color.red(c) * f).toInt(), (Color.green(c) * f).toInt(), (Color.blue(c) * f).toInt(),
            )
        }
    }
    return out
}

private fun grain(px: IntArray, w: Int, h: Int, amount: Int): IntArray {
    val out = IntArray(px.size)
    var seed = 0x9E3779B9.toInt()
    for (i in px.indices) {
        seed = seed * 1664525 + 1013904223
        val n = ((seed ushr 16) and 0xFF) - 128
        val d = n * amount / 128
        val c = px[i]
        out[i] = Color.argb(
            Color.alpha(c),
            clamp(Color.red(c) + d), clamp(Color.green(c) + d), clamp(Color.blue(c) + d),
        )
    }
    return out
}

private fun oldPhoto(px: IntArray, w: Int, h: Int): IntArray {
    val out = IntArray(px.size)
    val cx = (w - 1) / 2f
    val cy = (h - 1) / 2f
    val maxD = sqrt(cx * cx + cy * cy)
    var seed = 0x1234567
    for (y in 0 until h) {
        for (x in 0 until w) {
            val i = y * w + x
            seed = seed * 1103515245 + 12345
            val n = (((seed ushr 16) and 0xFF) - 128) / 10
            val c = px[i]
            val r = Color.red(c)
            val g = Color.green(c)
            val b = Color.blue(c)
            val sr = (0.393f * r + 0.769f * g + 0.189f * b).toInt() + n
            val sg = (0.349f * r + 0.686f * g + 0.168f * b).toInt() + n
            val sb = (0.272f * r + 0.534f * g + 0.131f * b).toInt() + n
            val dx = (x - cx) / maxD
            val dy = (y - cy) / maxD
            val f = (1f - 0.55f * (dx * dx + dy * dy)).coerceIn(0.35f, 1f)
            out[i] = Color.argb(
                Color.alpha(c),
                clamp((sr * f + 10).toInt()), clamp((sg * f + 6).toInt()), clamp((sb * f).toInt()),
            )
        }
    }
    return out
}

private fun lightLeak(px: IntArray, w: Int, h: Int): IntArray {
    val out = IntArray(px.size)
    for (y in 0 until h) {
        for (x in 0 until w) {
            val i = y * w + x
            val c = px[i]
            val dx = (x - w * 0.86f) / (w * 0.55f)
            val dy = (y - h * 0.12f) / (h * 0.55f)
            val d = sqrt(dx * dx + dy * dy)
            val a = (1f - d).coerceIn(0f, 1f).let { it * it }
            val r = clamp((Color.red(c) + a * 190f).toInt())
            val g = clamp((Color.green(c) + a * 96f).toInt())
            val b = clamp((Color.blue(c) + a * 20f).toInt())
            out[i] = Color.argb(Color.alpha(c), r, g, b)
        }
    }
    return out
}

private fun boxBlur(px: IntArray, w: Int, h: Int, radius: Int): IntArray {
    if (radius < 1) return px.copyOf()
    val r = min(radius, max(1, min(w, h) / 3))
    val tmp = IntArray(px.size)
    val out = IntArray(px.size)
    blurPass(px, tmp, w, h, r, horizontal = true)
    blurPass(tmp, out, w, h, r, horizontal = false)
    return out
}

private fun gaussianBlur(px: IntArray, w: Int, h: Int): IntArray {
    val base = max(1, min(w, h) / 180)
    var cur = px
    repeat(3) { cur = boxBlur(cur, w, h, base * (it + 1)) }
    return cur
}

private fun blurPass(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horizontal: Boolean): IntArray {
    val len = if (horizontal) w else h
    val lines = if (horizontal) h else w
    val window = 2 * r + 1
    for (line in 0 until lines) {
        var sa = 0; var sr = 0; var sg = 0; var sb = 0
        for (k in -r..r) {
            val idx = if (horizontal) line * w + k.coerceIn(0, w - 1) else k.coerceIn(0, h - 1) * w + line
            val c = src[idx]
            sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c)
        }
        for (p in 0 until len) {
            val dIdx = if (horizontal) line * w + p else p * w + line
            dst[dIdx] = Color.argb(sa / window, sr / window, sg / window, sb / window)
            val outIdx = if (horizontal) line * w + (p - r).coerceIn(0, w - 1) else (p - r).coerceIn(0, h - 1) * w + line
            val inIdx = if (horizontal) line * w + (p + r + 1).coerceIn(0, w - 1) else (p + r + 1).coerceIn(0, h - 1) * w + line
            val co = src[outIdx]
            val ci = src[inIdx]
            sa += Color.alpha(ci) - Color.alpha(co)
            sr += Color.red(ci) - Color.red(co)
            sg += Color.green(ci) - Color.green(co)
            sb += Color.blue(ci) - Color.blue(co)
        }
    }
    return dst
}

private fun pixelate(px: IntArray, w: Int, h: Int, block: Int): IntArray {
    val out = IntArray(px.size)
    val b = max(2, block)
    var by = 0
    while (by < h) {
        val bh = min(b, h - by)
        var bx = 0
        while (bx < w) {
            val bw = min(b, w - bx)
            var sa = 0; var sr = 0; var sg = 0; var sb = 0
            for (y in by until by + bh) for (x in bx until bx + bw) {
                val c = px[y * w + x]
                sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c)
            }
            val n = bw * bh
            val c = Color.argb(sa / n, sr / n, sg / n, sb / n)
            for (y in by until by + bh) for (x in bx until bx + bw) out[y * w + x] = c
            bx += bw
        }
        by += bh
    }
    return out
}

private fun convolve(px: IntArray, w: Int, h: Int, kernel: FloatArray, bias: Float): IntArray {
    val out = IntArray(px.size)
    for (y in 0 until h) {
        for (x in 0 until w) {
            var sr = 0f; var sg = 0f; var sb = 0f
            var k = 0
            for (ky in -1..1) {
                val yy = (y + ky).coerceIn(0, h - 1)
                for (kx in -1..1) {
                    val xx = (x + kx).coerceIn(0, w - 1)
                    val c = px[yy * w + xx]
                    val wgt = kernel[k++]
                    sr += Color.red(c) * wgt
                    sg += Color.green(c) * wgt
                    sb += Color.blue(c) * wgt
                }
            }
            val c0 = px[y * w + x]
            out[y * w + x] = Color.argb(Color.alpha(c0), clamp((sr + bias).toInt()), clamp((sg + bias).toInt()), clamp((sb + bias).toInt()))
        }
    }
    return out
}

private fun edge(px: IntArray, w: Int, h: Int, x: Int, y: Int): Float {
    fun lum(xx: Int, yy: Int): Float {
        val c = px[yy.coerceIn(0, h - 1) * w + xx.coerceIn(0, w - 1)]
        return 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
    }
    val gx = -lum(x - 1, y - 1) - 2f * lum(x - 1, y) - lum(x - 1, y + 1) + lum(x + 1, y - 1) + 2f * lum(x + 1, y) + lum(x + 1, y + 1)
    val gy = -lum(x - 1, y - 1) - 2f * lum(x, y - 1) - lum(x + 1, y - 1) + lum(x - 1, y + 1) + 2f * lum(x, y + 1) + lum(x + 1, y + 1)
    return sqrt(gx * gx + gy * gy)
}

private fun sketch(px: IntArray, w: Int, h: Int): IntArray {
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        val e = edge(px, w, h, x, y)
        val g = clamp((235f - e * 2.4f).toInt())
        val c = px[y * w + x]
        out[y * w + x] = Color.argb(Color.alpha(c), g, g, g)
    }
    return out
}

private fun comic(px: IntArray, w: Int, h: Int): IntArray {
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        val c = px[i]
        val e = edge(px, w, h, x, y)
        val dark = e > 85f
        fun q(v: Int): Int = ((v / 64) * 64 + 32).coerceIn(0, 255)
        out[i] = if (dark) Color.argb(Color.alpha(c), 24, 24, 24)
        else Color.argb(Color.alpha(c), q(Color.red(c)), q(Color.green(c)), q(Color.blue(c)))
    }
    return out
}

private fun posterize(px: IntArray, levels: Int): IntArray {
    val out = IntArray(px.size)
    val step = 256 / levels
    fun q(v: Int): Int = clamp((v / step) * step + step / 2)
    for (i in px.indices) {
        val c = px[i]
        out[i] = Color.argb(Color.alpha(c), q(Color.red(c)), q(Color.green(c)), q(Color.blue(c)))
    }
    return out
}

private fun threshold(px: IntArray, limit: Int): IntArray {
    val out = IntArray(px.size)
    for (i in px.indices) {
        val c = px[i]
        val l = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).toInt()
        val v = if (l >= limit) 255 else 0
        out[i] = Color.argb(Color.alpha(c), v, v, v)
    }
    return out
}

private fun scanline(px: IntArray, w: Int): IntArray {
    val out = px.copyOf()
    for (i in out.indices) {
        if ((i / w) % 3 == 0) {
            val c = out[i]
            out[i] = Color.argb(Color.alpha(c), Color.red(c) * 72 / 100, Color.green(c) * 72 / 100, Color.blue(c) * 72 / 100)
        }
    }
    return out
}

private fun glitch(px: IntArray, w: Int, h: Int): IntArray {
    val out = px.copyOf()
    for (y in 0 until h) {
        if (y % 17 < 4) {
            val shift = ((y * 37) % 41) - 20
            for (x in 0 until w) {
                val sx1 = ((x + shift) % w + w) % w
                val c = px[y * w + sx1]
                val split = if (y % 34 < 2) 26 else 0
                val sx2 = ((x + shift + split) % w + w) % w
                val c2 = px[y * w + sx2]
                out[y * w + x] = Color.argb(Color.alpha(c), clamp(Color.red(c2) + 18), Color.green(c), clamp(Color.blue(c) - 6))
            }
        }
    }
    return out
}

private fun bloom(px: IntArray, w: Int, h: Int): IntArray {
    val blurred = gaussianBlur(px, w, h)
    val out = IntArray(px.size)
    for (i in px.indices) {
        val a = px[i]
        val b = blurred[i]
        fun screen(x: Int, y: Int): Int = clamp(255 - (255 - x) * (255 - y) / 255)
        out[i] = Color.argb(
            Color.alpha(a),
            screen(Color.red(a), (Color.red(b) * 0.55f).toInt()),
            screen(Color.green(a), (Color.green(b) * 0.55f).toInt()),
            screen(Color.blue(a), (Color.blue(b) * 0.55f).toInt()),
        )
    }
    return out
}

// ---- PhotoCraft-inspired stylise filters (oil / liquify / relight) -------

private fun oilPaint(px: IntArray, w: Int, h: Int): IntArray {
    val radius = max(2, min(w, h) / 180).coerceAtMost(4)
    val step = if (radius >= 3) 2 else 1
    val bins = 24
    val count = IntArray(bins)
    val sumR = IntArray(bins); val sumG = IntArray(bins); val sumB = IntArray(bins)
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        java.util.Arrays.fill(count, 0); java.util.Arrays.fill(sumR, 0); java.util.Arrays.fill(sumG, 0); java.util.Arrays.fill(sumB, 0)
        var yy = -radius
        while (yy <= radius) {
            val ny = (y + yy).coerceIn(0, h - 1)
            var xx = -radius
            while (xx <= radius) {
                if (xx * xx + yy * yy <= radius * radius) {
                    val nx = (x + xx).coerceIn(0, w - 1)
                    val c = px[ny * w + nx]
                    val lum = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).toInt().coerceIn(0, 255)
                    val bin = lum * bins / 256
                    count[bin]++
                    sumR[bin] += Color.red(c); sumG[bin] += Color.green(c); sumB[bin] += Color.blue(c)
                }
                xx += step
            }
            yy += step
        }
        var best = 0
        for (b in 1 until bins) if (count[b] > count[best]) best = b
        val n = count[best].coerceAtLeast(1)
        val src = px[y * w + x]
        out[y * w + x] = Color.argb(Color.alpha(src), sumR[best] / n, sumG[best] / n, sumB[best] / n)
    }
    return out
}

private fun sampleBilinear(px: IntArray, w: Int, h: Int, fx: Float, fy: Float): Int {
    val x = fx.coerceIn(0f, (w - 1).toFloat())
    val y = fy.coerceIn(0f, (h - 1).toFloat())
    val x0 = x.toInt(); val y0 = y.toInt()
    val x1 = min(w - 1, x0 + 1); val y1 = min(h - 1, y0 + 1)
    val tx = x - x0; val ty = y - y0
    val c00 = px[y0 * w + x0]; val c10 = px[y0 * w + x1]
    val c01 = px[y1 * w + x0]; val c11 = px[y1 * w + x1]
    fun lerp(a: Int, b: Int, t: Float): Int = (a + (b - a) * t).toInt().coerceIn(0, 255)
    return Color.argb(
        lerp(lerp(Color.alpha(c00), Color.alpha(c10), tx), lerp(Color.alpha(c01), Color.alpha(c11), tx), ty),
        lerp(lerp(Color.red(c00), Color.red(c10), tx), lerp(Color.red(c01), Color.red(c11), tx), ty),
        lerp(lerp(Color.green(c00), Color.green(c10), tx), lerp(Color.green(c01), Color.green(c11), tx), ty),
        lerp(lerp(Color.blue(c00), Color.blue(c10), tx), lerp(Color.blue(c01), Color.blue(c11), tx), ty),
    )
}

private fun twirl(px: IntArray, w: Int, h: Int): IntArray {
    val cx = (w - 1) / 2f
    val cy = (h - 1) / 2f
    val radius = min(w, h) * 0.48f
    val strength = 2.2f
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        val dx = x - cx; val dy = y - cy
        val dist = sqrt(dx * dx + dy * dy)
        if (dist >= radius) {
            out[y * w + x] = px[y * w + x]
        } else {
            val f = 1f - dist / radius
            val angle = -strength * f * f
            val ca = cos(angle); val sa = sin(angle)
            val sx = dx * ca - dy * sa + cx
            val sy = dx * sa + dy * ca + cy
            out[y * w + x] = sampleBilinear(px, w, h, sx, sy)
        }
    }
    return out
}

private fun bulge(px: IntArray, w: Int, h: Int): IntArray {
    val cx = (w - 1) / 2f
    val cy = (h - 1) / 2f
    val radius = min(w, h) * 0.5f
    val strength = 0.55f
    val out = IntArray(px.size)
    for (y in 0 until h) for (x in 0 until w) {
        val dx = x - cx; val dy = y - cy
        val dist = sqrt(dx * dx + dy * dy)
        if (dist >= radius) {
            out[y * w + x] = px[y * w + x]
        } else {
            val d = dist / radius
            val scale = 1f - strength * (1f - d) * (1f - d)
            val sx = cx + dx * scale
            val sy = cy + dy * scale
            out[y * w + x] = sampleBilinear(px, w, h, sx, sy)
        }
    }
    return out
}

private fun relight(px: IntArray, w: Int, h: Int): IntArray {
    val out = IntArray(px.size)
    val lx = -0.48f; val ly = -0.58f; val lz = 0.66f
    val ll = sqrt(lx * lx + ly * ly + lz * lz)
    val nxL = lx / ll; val nyL = ly / ll; val nzL = lz / ll
    val lum = FloatArray(px.size)
    for (i in px.indices) {
        val c = px[i]
        lum[i] = (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
    }
    for (y in 0 until h) for (x in 0 until w) {
        val i = y * w + x
        val c = px[i]
        val gx = (lum[y * w + min(w - 1, x + 1)] - lum[y * w + max(0, x - 1)]) * 4f
        val gy = (lum[min(h - 1, y + 1) * w + x] - lum[max(0, y - 1) * w + x]) * 4f
        val nz = 1f
        val nl = sqrt(gx * gx + gy * gy + 1f)
        val diffuse = (( -gx * nxL - gy * nyL + nzL) / nl).coerceIn(0f, 1f)
        val shade = 0.72f + diffuse * 0.62f
        // warm highlights, cool shadow tint
        val hi = (diffuse - 0.55f).coerceAtLeast(0f) * 0.45f
        val lo = (0.55f - diffuse).coerceAtLeast(0f) * 0.22f
        val r = clamp((Color.red(c) * shade + 255f * hi - 12f * lo).toInt())
        val g = clamp((Color.green(c) * shade + 235f * hi - 2f * lo).toInt())
        val b = clamp((Color.blue(c) * shade + 170f * hi + 24f * lo).toInt())
        out[i] = Color.argb(Color.alpha(c), r, g, b)
    }
    return out
}
