package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PhotoCraft-style Refine Hair ("发丝精修"): refines a hard selection mask around its boundary
 * using colour-line matting. Sure foreground / background colours are averaged locally with
 * integral images, then every boundary-band pixel gets a soft alpha from its projection onto
 * the line between the local background and foreground colours. Wispy hair strands that carry
 * the subject colour survive outside the old hard edge, and background-coloured pixels just
 * inside the edge become semi-transparent.
 */
fun refineHairMask(src: Bitmap, baseMask: Bitmap, radius: Int = 10): Bitmap? {
    val w = src.width; val h = src.height
    if (w < 2 || h < 2 || baseMask.width != w || baseMask.height != h) return null
    val maxSide = 900
    val scale = min(1f, maxSide.toFloat() / max(w, h))
    val aw = max(16, (w * scale).roundToInt())
    val ah = max(16, (h * scale).roundToInt())
    val workSrc = if (aw == w && ah == h) src.copy(Bitmap.Config.ARGB_8888, true)
        else Bitmap.createScaledBitmap(src, aw, ah, true).copy(Bitmap.Config.ARGB_8888, true)
    val workMaskRaw = if (aw == w && ah == h) baseMask else Bitmap.createScaledBitmap(baseMask, aw, ah, true)
    val workSrcPx = IntArray(aw * ah); workSrc.getPixels(workSrcPx, 0, aw, 0, 0, aw, ah)
    val maskPx = IntArray(aw * ah); workMaskRaw.getPixels(maskPx, 0, aw, 0, 0, aw, ah)
    if (workMaskRaw !== baseMask) workMaskRaw.recycle()
    workSrc.recycle()

    val alpha = IntArray(aw * ah) { i -> Color.red(maskPx[i]) }
    val fg = BooleanArray(aw * ah) { alpha[it] >= 128 }
    val r = radius.coerceIn(2, 28).coerceAtMost(max(2, min(aw, ah) / 6))
    val sureFg = erodeBinary(fg, aw, ah, r)
    val inv = BooleanArray(aw * ah) { !fg[it] }
    val sureBg = erodeBinary(inv, aw, ah, r)

    // Integral images for foreground-only and background-only colour means.
    val stride = aw + 1
    val size = stride * (ah + 1)
    val fgCnt = IntArray(size); val fgR = IntArray(size); val fgG = IntArray(size); val fgB = IntArray(size)
    val bgCnt = IntArray(size); val bgR = IntArray(size); val bgG = IntArray(size); val bgB = IntArray(size)
    for (y in 0 until ah) {
        var rowFgCnt = 0; var rowFgR = 0; var rowFgG = 0; var rowFgB = 0
        var rowBgCnt = 0; var rowBgR = 0; var rowBgG = 0; var rowBgB = 0
        for (x in 0 until aw) {
            val i = y * aw + x
            val c = workSrcPx[i]
            if (sureFg[i]) {
                rowFgCnt++; rowFgR += Color.red(c); rowFgG += Color.green(c); rowFgB += Color.blue(c)
            } else if (sureBg[i]) {
                rowBgCnt++; rowBgR += Color.red(c); rowBgG += Color.green(c); rowBgB += Color.blue(c)
            }
            val above = (y) * stride + (x + 1)
            val cur = (y + 1) * stride + (x + 1)
            fgCnt[cur] = fgCnt[above] + rowFgCnt
            fgR[cur] = fgR[above] + rowFgR; fgG[cur] = fgG[above] + rowFgG; fgB[cur] = fgB[above] + rowFgB
            bgCnt[cur] = bgCnt[above] + rowBgCnt
            bgR[cur] = bgR[above] + rowBgR; bgG[cur] = bgG[above] + rowBgG; bgB[cur] = bgB[above] + rowBgB
        }
    }
    fun rectSum(arr: IntArray, x0: Int, y0: Int, x1: Int, y1: Int): Int {
        val a = y0 * stride + x0
        val b = y0 * stride + x1
        val c = y1 * stride + x0
        val d = y1 * stride + x1
        return arr[d] - arr[b] - arr[c] + arr[a]
    }

    val outAlpha = IntArray(aw * ah)
    val win = max(3, r * 2)
    for (y in 0 until ah) for (x in 0 until aw) {
        val i = y * aw + x
        when {
            sureFg[i] -> outAlpha[i] = 255
            sureBg[i] -> outAlpha[i] = 0
            else -> {
                val x0 = (x - win).coerceAtLeast(0); val y0 = (y - win).coerceAtLeast(0)
                val x1 = (x + win + 1).coerceAtMost(aw); val y1 = (y + win + 1).coerceAtMost(ah)
                val fc = rectSum(fgCnt, x0, y0, x1, y1)
                val bc = rectSum(bgCnt, x0, y0, x1, y1)
                if (fc <= 0 || bc <= 0) {
                    outAlpha[i] = alpha[i]
                } else {
                    val fr = rectSum(fgR, x0, y0, x1, y1).toDouble() / fc
                    val fgC = rectSum(fgG, x0, y0, x1, y1).toDouble() / fc
                    val fb = rectSum(fgB, x0, y0, x1, y1).toDouble() / fc
                    val br = rectSum(bgR, x0, y0, x1, y1).toDouble() / bc
                    val bgC = rectSum(bgG, x0, y0, x1, y1).toDouble() / bc
                    val bb = rectSum(bgB, x0, y0, x1, y1).toDouble() / bc
                    val dr = fr - br; val dg = fgC - bgC; val db = fb - bb
                    val den = dr * dr + dg * dg + db * db
                    if (den < 80.0) {
                        outAlpha[i] = alpha[i]
                    } else {
                        val c = workSrcPx[i]
                        val t = ((Color.red(c) - br) * dr + (Color.green(c) - bgC) * dg + (Color.blue(c) - bb) * db) / den
                        val a = (t * 255.0).roundToInt().coerceIn(0, 255)
                        outAlpha[i] = if (a < 10) 0 else a
                    }
                }
            }
        }
    }
    val refined = IntArray(aw * ah)
    for (i in refined.indices) {
        val a = outAlpha[i]
        refined[i] = if (a <= 0) 0 else (a shl 24) or 0x00FFFFFF
    }
    val workOut = Bitmap.createBitmap(aw, ah, Bitmap.Config.ARGB_8888)
    workOut.setPixels(refined, 0, aw, 0, 0, aw, ah)
    if (aw == w && ah == h) return workOut
    val scaled = Bitmap.createScaledBitmap(workOut, w, h, true).copy(Bitmap.Config.ARGB_8888, true)
    workOut.recycle()
    return scaled
}

private fun erodeBinary(src: BooleanArray, w: Int, h: Int, radius: Int): BooleanArray {
    // Separable square erosion via prefix sums: a pixel survives when the whole (2r+1) window is true.
    val stride = w + 1
    val prefix = IntArray(stride * (h + 1))
    for (y in 0 until h) {
        var rowSum = 0
        for (x in 0 until w) {
            if (src[y * w + x]) rowSum++
            prefix[(y + 1) * stride + (x + 1)] = prefix[y * stride + (x + 1)] + rowSum
        }
    }
    val out = BooleanArray(w * h)
    val rr = radius.coerceAtLeast(1)
    for (y in 0 until h) for (x in 0 until w) {
        val x0 = (x - rr).coerceAtLeast(0); val y0 = (y - rr).coerceAtLeast(0)
        val x1 = (x + rr + 1).coerceAtMost(w); val y1 = (y + rr + 1).coerceAtMost(h)
        val sum = prefix[y1 * stride + x1] - prefix[y0 * stride + x1] - prefix[y1 * stride + x0] + prefix[y0 * stride + x0]
        val area = (x1 - x0) * (y1 - y0)
        out[y * w + x] = sum == area
    }
    return out
}

/**
 * Recolours hair inside [mask] towards [targetColor] using Photoshop's Color blend mode:
 * hue and saturation come from the target while the source's luminosity (all strand shading)
 * is preserved. [strength] 0..1 blends the result with the original pixel.
 */
fun recolorHairBitmap(src: Bitmap, mask: Bitmap?, targetColor: Int, strength: Float = 0.75f): Bitmap? {
    val w = src.width; val h = src.height
    if (w < 1 || h < 1) return null
    if (mask != null && (mask.width != w || mask.height != h)) return null
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    val px = IntArray(w * h); out.getPixels(px, 0, w, 0, 0, w, h)
    val mp = if (mask != null) IntArray(w * h).also { mask.getPixels(it, 0, w, 0, 0, w, h) } else null
    val st = strength.coerceIn(0f, 1f)
    val tR = Color.red(targetColor).toFloat(); val tG = Color.green(targetColor).toFloat(); val tB = Color.blue(targetColor).toFloat()
    val targetLum = 0.30f * tR + 0.59f * tG + 0.11f * tB
    val targetChroma = max(tR, max(tG, tB)) - min(tR, min(tG, tB))
    for (i in px.indices) {
        val m = if (mp != null) Color.alpha(mp[i]) / 255f else 1f
        val wt = m * st
        if (wt <= 0.001f) continue
        val c = px[i]
        val a = Color.alpha(c)
        if (a == 0) continue
        val r = Color.red(c).toFloat(); val g = Color.green(c).toFloat(); val b = Color.blue(c).toFloat()
        val lum = 0.30f * r + 0.59f * g + 0.11f * b
        val nr: Float; val ng: Float; val nb: Float
        if (targetChroma < 4f) {
            nr = lum; ng = lum; nb = lum
        } else {
            val d = lum - targetLum
            var rr = tR + d; var gg = tG + d; var bb = tB + d
            val mn = min(rr, min(gg, bb)); val mx = max(rr, max(gg, bb))
            if (mn < 0f) {
                val k = lum / (lum - mn).coerceAtLeast(1e-4f)
                rr = lum + (rr - lum) * k; gg = lum + (gg - lum) * k; bb = lum + (bb - lum) * k
            } else if (mx > 255f) {
                val k = (255f - lum) / (mx - lum).coerceAtLeast(1e-4f)
                rr = lum + (rr - lum) * k; gg = lum + (gg - lum) * k; bb = lum + (bb - lum) * k
            }
            nr = rr.coerceIn(0f, 255f); ng = gg.coerceIn(0f, 255f); nb = bb.coerceIn(0f, 255f)
        }
        val or = (r + (nr - r) * wt).roundToInt().coerceIn(0, 255)
        val og = (g + (ng - g) * wt).roundToInt().coerceIn(0, 255)
        val ob = (b + (nb - b) * wt).roundToInt().coerceIn(0, 255)
        px[i] = (a shl 24) or (or shl 16) or (og shl 8) or ob
    }
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}