package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Portrait beauty / retouch suite (磨皮、美白、红润、去油光、祛斑祛痘、细节保留).
 *
 * All effects are computed conservatively and only blend inside an automatically detected
 * skin mask (or a user selection intersected with it), so eyes, hair, clothes and background
 * stay untouched. Skin detection uses soft YCbCr + HSV membership with feathered morphology;
 * smoothing is an edge-preserving guided filter with a detail add-back control; blemishes are
 * found as small local luminance/redness outliers and healed with the average of their
 * surrounding non-blemish skin pixels.
 */
data class RetouchParams(
    val smooth: Float = 0.55f,
    val whiten: Float = 0.22f,
    val rosy: Float = 0.12f,
    val oilControl: Float = 0f,
    val blemish: Float = 0f,
    val detail: Float = 0.35f,
    val skinOnly: Boolean = true,
    val sensitivity: Float = 0.5f,
) {
    val isNeutral: Boolean
        get() = smooth <= 0.001f && whiten <= 0.001f && rosy <= 0.001f &&
            oilControl <= 0.001f && blemish <= 0.001f
}

private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
    if (edge0 == edge1) return if (x < edge0) 0f else 1f
    val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Separable box blur (clamped edges) over a float plane. O(N) independent of radius. */
private fun boxBlur(src: FloatArray, w: Int, h: Int, radius: Int): FloatArray {
    if (radius <= 0 || w <= 1 || h <= 1) return src.copyOf()
    val r = radius
    val tmp = FloatArray(w * h)
    val prefix = FloatArray(max(w, h) + 1)
    for (y in 0 until h) {
        val base = y * w
        prefix[0] = 0f
        for (x in 0 until w) prefix[x + 1] = prefix[x] + src[base + x]
        for (x in 0 until w) {
            val x0 = (x - r).coerceAtLeast(0)
            val x1 = (x + r).coerceAtMost(w - 1)
            tmp[base + x] = (prefix[x1 + 1] - prefix[x0]) / (x1 - x0 + 1)
        }
    }
    val out = FloatArray(w * h)
    for (x in 0 until w) {
        prefix[0] = 0f
        for (y in 0 until h) prefix[y + 1] = prefix[y] + tmp[y * w + x]
        for (y in 0 until h) {
            val y0 = (y - r).coerceAtLeast(0)
            val y1 = (y + r).coerceAtMost(h - 1)
            out[y * w + x] = (prefix[y1 + 1] - prefix[y0]) / (y1 - y0 + 1)
        }
    }
    return out
}

/**
 * Builds a feathered skin confidence mask (white with alpha = confidence, 0..255) from soft
 * skin-colour membership. Output size always equals [src]; internal analysis caps the long side
 * at 1024 px for speed.
 */
fun buildSkinMask(src: Bitmap, sensitivity: Float = 0.5f): Bitmap {
    val w = src.width; val h = src.height
    if (w < 1 || h < 1) return Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
    val sens = sensitivity.coerceIn(0f, 1f)
    val maxSide = 1024
    val scale = min(1f, maxSide.toFloat() / max(w, h))
    val mw = max(1, (w * scale).roundToInt())
    val mh = max(1, (h * scale).roundToInt())
    val work = if (mw == w && mh == h) src.copy(Bitmap.Config.ARGB_8888, true)
        else Bitmap.createScaledBitmap(src, mw, mh, true).copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(mw * mh)
    work.getPixels(px, 0, mw, 0, 0, mw, mh)
    work.recycle()

    val hueCenter = 22f
    val hueHalf = 32f + 14f * sens
    val hueSoft = 14f
    val satLo = 0.08f - 0.05f * sens
    val satHi = 0.62f + 0.20f * sens
    val cbLo = 82f - 6f * sens
    val cbHi = 128f + 8f * sens
    val crLo = 132f - 4f * sens
    val crHi = 174f + 6f * sens

    val conf = FloatArray(mw * mh)
    for (i in px.indices) {
        val c = px[i]
        if (Color.alpha(c) < 16) continue
        val r = Color.red(c).toFloat(); val g = Color.green(c).toFloat(); val b = Color.blue(c).toFloat()
        val maxC = max(r, max(g, b)); val minC = min(r, min(g, b))
        val delta = maxC - minC
        val v = maxC / 255f
        if (v < 0.06f || maxC < 18f) continue
        val s = if (maxC > 1e-3f) delta / maxC else 0f
        var hue = 0f
        if (delta > 1e-3f) {
            hue = when (maxC) {
                r -> 60f * (((g - b) / delta) % 6f)
                g -> 60f * (((b - r) / delta) + 2f)
                else -> 60f * (((r - g) / delta) + 4f)
            }
            if (hue < 0f) hue += 360f
        }
        var hd = abs(hue - hueCenter); if (hd > 180f) hd = 360f - hd
        val hueS = 1f - smoothStep(hueHalf, hueHalf + hueSoft, hd)
        if (hueS <= 0f) continue
        val satS = smoothStep(satLo, satLo + 0.05f, s) * (1f - smoothStep(satHi - 0.06f, satHi, s))
        if (satS <= 0f) continue
        val lumS = smoothStep(0.06f, 0.14f, v) * (1f - smoothStep(0.985f, 1.0f, v))
        if (lumS <= 0f) continue
        val cb = 128f - 0.168736f * r - 0.331264f * g + 0.5f * b
        val cr = 128f + 0.5f * r - 0.418688f * g - 0.081312f * b
        val cbS = smoothStep(cbLo - 10f, cbLo, cb) * (1f - smoothStep(cbHi, cbHi + 10f, cb))
        val crS = smoothStep(crLo - 8f, crLo, cr) * (1f - smoothStep(crHi, crHi + 8f, cr))
        if (cbS <= 0f || crS <= 0f) continue
        // Reject colours where blue/green dominate red (cool backgrounds, foliage, sky).
        val redLead = (r - b) / 255f
        val greenLead = (r - g) / 255f
        val rS = smoothStep(-0.03f, 0.06f, redLead)
        val gS = smoothStep(-0.04f, 0.05f, greenLead)
        val score = hueS * satS * lumS * cbS * crS * rS * gS
        conf[i] = score.coerceIn(0f, 1f)
    }

    // Denoise specks, solidify confident regions, then feather the boundary.
    val smallR = max(1, min(mw, mh) / 180)
    var alpha = boxBlur(conf, mw, mh, smallR)
    for (i in alpha.indices) alpha[i] = smoothStep(0.12f, 0.65f, alpha[i])
    val featherR = max(2, min(mw, mh) / 120)
    alpha = boxBlur(alpha, mw, mh, featherR)

    val outPx = IntArray(mw * mh)
    for (i in outPx.indices) {
        val a = (alpha[i] * 255f).roundToInt().coerceIn(0, 255)
        outPx[i] = if (a <= 2) 0 else (a shl 24) or 0x00FFFFFF
    }
    val small = Bitmap.createBitmap(mw, mh, Bitmap.Config.ARGB_8888)
    small.setPixels(outPx, 0, mw, 0, 0, mw, mh)
    if (mw == w && mh == h) return small
    val scaled = Bitmap.createScaledBitmap(small, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
    small.recycle()
    return scaled
}

/** Extracts an 8-bit alpha mask plane, scaling it if its size differs. Low-memory row-wise read. */
private fun maskAlphaBytes(mask: Bitmap?, w: Int, h: Int): ByteArray {
    val out = ByteArray(w * h)
    if (mask == null) {
        out.fill(255.toByte())
        return out
    }
    val m = if (mask.width == w && mask.height == h) mask
        else Bitmap.createScaledBitmap(mask, w, h, true)
    val row = IntArray(w)
    for (y in 0 until h) {
        m.getPixels(row, 0, w, 0, y, w, 1)
        val base = y * w
        for (x in 0 until w) out[base + x] = Color.alpha(row[x]).toByte()
    }
    if (m !== mask) m.recycle()
    return out
}

/** Multiplies [fullMask] in place by the alpha channel of [sel] (scaled to the same size). */
private fun multiplySelectionMask(fullMask: ByteArray, sel: Bitmap, w: Int, h: Int) {
    val m = if (sel.width == w && sel.height == h) sel
        else Bitmap.createScaledBitmap(sel, w, h, true)
    val row = IntArray(w)
    for (y in 0 until h) {
        m.getPixels(row, 0, w, 0, y, w, 1)
        val base = y * w
        for (x in 0 until w) {
            val a = Color.alpha(row[x]).toInt() and 0xFF
            val v = (fullMask[base + x].toInt() and 0xFF) * a / 255
            fullMask[base + x] = v.toByte()
        }
    }
    if (m !== sel) m.recycle()
}

/** Bilinear sampling of a byte mask plane from (sw,sh) to (dw,dh), returned as 0..1 floats. */
private fun resampleMaskBytes(src: ByteArray, sw: Int, sh: Int, dw: Int, dh: Int): FloatArray {
    val out = FloatArray(dw * dh)
    if (sw == dw && sh == dh) {
        for (i in out.indices) out[i] = (src[i].toInt() and 0xFF) / 255f
        return out
    }
    for (y in 0 until dh) {
        val fy = ((y + 0.5f) * sh / dh - 0.5f).coerceIn(0f, (sh - 1).toFloat())
        val y0 = fy.toInt(); val y1 = min(sh - 1, y0 + 1); val ty = fy - y0
        val row0 = y0 * sw; val row1 = y1 * sw
        for (x in 0 until dw) {
            val fx = ((x + 0.5f) * sw / dw - 0.5f).coerceIn(0f, (sw - 1).toFloat())
            val x0 = fx.toInt(); val x1 = min(sw - 1, x0 + 1); val tx = fx - x0
            val a = (src[row0 + x0].toInt() and 0xFF) * (1 - tx) + (src[row0 + x1].toInt() and 0xFF) * tx
            val b = (src[row1 + x0].toInt() and 0xFF) * (1 - tx) + (src[row1 + x1].toInt() and 0xFF) * tx
            out[y * dw + x] = (a * (1 - ty) + b * ty) / 255f
        }
    }
    return out
}

/** Single-channel self-guided filter (He, Sun, Tang). [eps] is in the channel's squared units. */
private fun guidedFilterChannel(channel: FloatArray, w: Int, h: Int, r: Int, eps: Float): FloatArray {
    val n = w * h
    val mean = boxBlur(channel, w, h, r)
    val sq = FloatArray(n) { channel[it] * channel[it] }
    val meanSq = boxBlur(sq, w, h, r)
    val a = FloatArray(n); val b = FloatArray(n)
    for (i in 0 until n) {
        val varI = (meanSq[i] - mean[i] * mean[i]).coerceAtLeast(0f)
        val ai = varI / (varI + eps)
        a[i] = ai
        b[i] = mean[i] * (1f - ai)
    }
    val meanA = boxBlur(a, w, h, r)
    val meanB = boxBlur(b, w, h, r)
    val out = FloatArray(n)
    for (i in 0 until n) out[i] = meanA[i] * channel[i] + meanB[i]
    return out
}

/**
 * In-place auto blemish removal on ARGB pixels: small dark spots and red acne marks inside
 * [maskAlpha] are detected against local luminance / redness means and replaced with the
 * average colour of the surrounding non-blemish pixels.
 */
private fun removeBlemishesInPlace(
    px: IntArray, w: Int, h: Int, maskAlpha: FloatArray, strength: Float, sensitivity: Float,
) {
    val n = w * h
    val st = strength.coerceIn(0f, 1f)
    if (st <= 0.001f) return
    val lum = FloatArray(n); val red = FloatArray(n)
    for (i in 0 until n) {
        val c = px[i]
        val r = Color.red(c).toFloat(); val g = Color.green(c).toFloat(); val b = Color.blue(c).toFloat()
        lum[i] = 0.299f * r + 0.587f * g + 0.114f * b
        red[i] = r - 0.5f * (g + b)
    }
    val radius = (min(w, h) / 110).coerceIn(3, 14)
    val meanLum = boxBlur(lum, w, h, radius)
    val meanRed = boxBlur(red, w, h, radius)
    val th = 17f - 8f * sensitivity.coerceIn(0f, 1f)
    val det = FloatArray(n)
    var any = false
    for (i in 0 until n) {
        val m = maskAlpha[i]
        if (m <= 0.04f) continue
        val drop = meanLum[i] - lum[i]
        val redLift = red[i] - meanRed[i]
        val darkScore = (drop - th) / 22f
        val redScore = (redLift - th * 0.85f) / 20f
        val d = max(darkScore, redScore).coerceIn(0f, 1f)
        if (d > 0.06f) { det[i] = d; any = true }
    }
    if (!any) return
    // Average only the surrounding pixels that are not themselves candidates.
    val good = FloatArray(n) { 1f - det[it] }
    val wR = FloatArray(n); val wG = FloatArray(n); val wB = FloatArray(n)
    for (i in 0 until n) {
        val g = good[i]; val c = px[i]
        wR[i] = Color.red(c) * g; wG[i] = Color.green(c) * g; wB[i] = Color.blue(c) * g
    }
    val sumW = boxBlur(good, w, h, radius)
    val sumR = boxBlur(wR, w, h, radius)
    val sumG = boxBlur(wG, w, h, radius)
    val sumB = boxBlur(wB, w, h, radius)
    for (i in 0 until n) {
        val d = det[i]
        if (d <= 0.02f) continue
        val sw = sumW[i]
        if (sw < 0.05f) continue
        val blend = (d * st * maskAlpha[i]).coerceIn(0f, 1f)
        if (blend <= 0.001f) continue
        val c = px[i]
        val r = Color.red(c) + (sumR[i] / sw - Color.red(c)) * blend
        val g = Color.green(c) + (sumG[i] / sw - Color.green(c)) * blend
        val b = Color.blue(c) + (sumB[i] / sw - Color.blue(c)) * blend
        px[i] = (Color.alpha(c) shl 24) or
            (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)
    }
}

/** Standalone 祛斑祛痘 pass; [mask] limits where spots are healed (null = whole image). */
fun removeBlemishesBitmap(src: Bitmap, mask: Bitmap?, strength: Float = 0.85f, sensitivity: Float = 0.5f): Bitmap? {
    val w = src.width; val h = src.height
    if (w < 1 || h < 1) return null
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(w * h); out.getPixels(px, 0, w, 0, 0, w, h)
    val alpha = FloatArray(w * h)
    val bytes = maskAlphaBytes(mask, w, h)
    for (i in alpha.indices) alpha[i] = (bytes[i].toInt() and 0xFF) / 255f
    removeBlemishesInPlace(px, w, h, alpha, strength, sensitivity)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}

/**
 * Applies the chosen portrait retouch pipeline to [src] and returns a new bitmap with the same
 * dimensions. [selectionMask] (if present) restricts the effect to the selection intersected
 * with the detected skin mask; [skinMask] can supply a precomputed mask for previews.
 *
 * Large photos are retouched at up to 1280 px on the long side, then fused back row-by-row:
 * the result keeps the original resolution and adds the original full-resolution high-frequency
 * detail back so skin texture stays sharp at 100% zoom, without holding several full-size
 * pixel arrays in memory at once.
 */
fun applyPortraitRetouch(
    src: Bitmap,
    params: RetouchParams,
    selectionMask: Bitmap? = null,
    skinMask: Bitmap? = null,
): Bitmap {
    val fullW = src.width; val fullH = src.height
    if (fullW < 1 || fullH < 1 || params.isNeutral) return src.copy(Bitmap.Config.ARGB_8888, true)
    val fullMask: ByteArray
    if (params.skinOnly) {
        var owned: Bitmap? = null
        val skin = skinMask ?: buildSkinMask(src, params.sensitivity).also { owned = it }
        fullMask = maskAlphaBytes(skin, fullW, fullH)
        owned?.let { if (!it.isRecycled) it.recycle() }
    } else {
        fullMask = ByteArray(fullW * fullH)
        fullMask.fill(255.toByte())
    }
    if (selectionMask != null) multiplySelectionMask(fullMask, selectionMask, fullW, fullH)

    val maxSide = 1280
    val scale = min(1f, maxSide.toFloat() / max(fullW, fullH))
    val ww = max(1, (fullW * scale).roundToInt())
    val wh = max(1, (fullH * scale).roundToInt())
    val scaled = ww != fullW || wh != fullH
    val workSrc = if (scaled) Bitmap.createScaledBitmap(src, ww, wh, true).copy(Bitmap.Config.ARGB_8888, true)
        else src.copy(Bitmap.Config.ARGB_8888, true)
    val n = ww * wh
    val px = IntArray(n); workSrc.getPixels(px, 0, ww, 0, 0, ww, wh)
    // Unmodified downscaled pixels used later for full-resolution high-frequency restoration.
    val workBasePx = if (scaled) IntArray(n).also { workSrc.getPixels(it, 0, ww, 0, 0, ww, wh) } else null
    if (workSrc !== src) workSrc.recycle()
    val mask = resampleMaskBytes(fullMask, fullW, fullH, ww, wh)

    if (params.blemish > 0.005f) {
        removeBlemishesInPlace(px, ww, wh, mask, params.blemish, params.sensitivity)
    }

    val smooth = params.smooth.coerceIn(0f, 1f)
    val rG = FloatArray(n); val gG = FloatArray(n); val bG = FloatArray(n)
    for (i in 0 until n) {
        val c = px[i]
        rG[i] = Color.red(c).toFloat(); gG[i] = Color.green(c).toFloat(); bG[i] = Color.blue(c).toFloat()
    }
    var sR: FloatArray? = null; var sG: FloatArray? = null; var sB: FloatArray? = null
    if (smooth > 0.005f) {
        val rad = (2 + 6f * smooth).roundToInt().coerceAtMost(max(2, min(ww, wh) / 8))
        val epsSide = 6f + 54f * smooth
        val eps = epsSide * epsSide
        sR = guidedFilterChannel(rG, ww, wh, rad, eps)
        sG = guidedFilterChannel(gG, ww, wh, rad, eps)
        sB = guidedFilterChannel(bG, ww, wh, rad, eps)
    }
    val detailKeep = params.detail.coerceIn(0f, 1f) * 0.65f
    val whiten = params.whiten.coerceIn(0f, 1f)
    val rosy = params.rosy.coerceIn(0f, 1f)
    val oil = params.oilControl.coerceIn(0f, 1f)
    val outPx = IntArray(n)
    for (i in 0 until n) {
        val c = px[i]
        val aOrig = Color.alpha(c)
        if (aOrig == 0) { outPx[i] = c; continue }
        val m = mask[i]
        var r = rG[i]; var g = gG[i]; var b = bG[i]
        if (sR != null && m > 0.001f) {
            val f = smooth * m * (1f - detailKeep)
            r += (sR[i] - r) * f
            g += (sG!![i] - g) * f
            b += (sB!![i] - b) * f
        }
        if (m > 0.001f) {
            if (whiten > 0.001f) {
                val f = whiten * m
                // Fairness: lift all channels toward white, blue slightly more to remove yellow cast.
                r += (255f - r) * 0.16f * f
                g += (255f - g) * 0.19f * f
                b += (255f - b) * 0.27f * f
            }
            if (rosy > 0.001f) {
                val f = rosy * m
                r += (255f - r) * 0.11f * f
                g -= g * 0.035f * f
                b += (255f - b) * 0.03f * f
            }
            if (oil > 0.001f) {
                val f = oil * m
                val lum = 0.299f * r + 0.587f * g + 0.114f * b
                if (lum > 165f) {
                    val hi = smoothStep(165f, 250f, lum) * f
                    val reduce = (lum - 165f) * 0.45f * hi
                    val k = ((lum - reduce) / lum).coerceIn(0f, 1f)
                    r *= k; g *= k; b *= k
                }
            }
        }
        outPx[i] = (aOrig shl 24) or
            (r.roundToInt().coerceIn(0, 255) shl 16) or
            (g.roundToInt().coerceIn(0, 255) shl 8) or
            b.roundToInt().coerceIn(0, 255)
    }
    val workOut = Bitmap.createBitmap(ww, wh, Bitmap.Config.ARGB_8888)
    workOut.setPixels(outPx, 0, ww, 0, 0, ww, wh)
    if (!scaled) return workOut

    // Upscale the retouched layer and fuse it row-by-row with the full-resolution original:
    // blend by mask, then add back the original high-frequency detail (orig - downscaled base).
    val layerFull = Bitmap.createScaledBitmap(workOut, fullW, fullH, true).copy(Bitmap.Config.ARGB_8888, true)
    workOut.recycle()
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    val rowO = IntArray(fullW); val rowL = IntArray(fullW); val rowOut = IntArray(fullW)
    val retain = if (smooth > 0.005f) detailKeep else 1f
    val basePx = workBasePx!!
    for (y in 0 until fullH) {
        src.getPixels(rowO, 0, fullW, 0, y, fullW, 1)
        layerFull.getPixels(rowL, 0, fullW, 0, y, fullW, 1)
        val fy = ((y + 0.5f) * wh / fullH - 0.5f).coerceIn(0f, (wh - 1).toFloat())
        val y0 = fy.toInt(); val y1 = min(wh - 1, y0 + 1); val ty = fy - y0
        val baseRow0 = y0 * ww; val baseRow1 = y1 * ww
        val maskBase = y * fullW
        for (x in 0 until fullW) {
            val o = rowO[x]
            val a = Color.alpha(o)
            val m = (fullMask[maskBase + x].toInt() and 0xFF) / 255f
            if (a == 0 || m <= 0.001f) { rowOut[x] = o; continue }
            val fx = ((x + 0.5f) * ww / fullW - 0.5f).coerceIn(0f, (ww - 1).toFloat())
            val x0 = fx.toInt(); val x1 = min(ww - 1, x0 + 1); val tx = fx - x0
            val c00 = basePx[baseRow0 + x0]; val c01 = basePx[baseRow0 + x1]
            val c10 = basePx[baseRow1 + x0]; val c11 = basePx[baseRow1 + x1]
            val tx1 = 1f - tx; val ty1 = 1f - ty
            val w00 = tx1 * ty1; val w01 = tx * ty1; val w10 = tx1 * ty; val w11 = tx * ty
            val bR = Color.red(c00) * w00 + Color.red(c01) * w01 + Color.red(c10) * w10 + Color.red(c11) * w11
            val bG = Color.green(c00) * w00 + Color.green(c01) * w01 + Color.green(c10) * w10 + Color.green(c11) * w11
            val bB = Color.blue(c00) * w00 + Color.blue(c01) * w01 + Color.blue(c10) * w10 + Color.blue(c11) * w11
            val l = rowL[x]
            val r0 = Color.red(o) + (Color.red(l) - Color.red(o)) * m + (Color.red(o) - bR) * m * retain
            val g0 = Color.green(o) + (Color.green(l) - Color.green(o)) * m + (Color.green(o) - bG) * m * retain
            val b0 = Color.blue(o) + (Color.blue(l) - Color.blue(o)) * m + (Color.blue(o) - bB) * m * retain
            rowOut[x] = (a shl 24) or
                (r0.roundToInt().coerceIn(0, 255) shl 16) or
                (g0.roundToInt().coerceIn(0, 255) shl 8) or
                b0.roundToInt().coerceIn(0, 255)
        }
        out.setPixels(rowOut, 0, fullW, 0, y, fullW, 1)
    }
    layerFull.recycle()
    return out
}
