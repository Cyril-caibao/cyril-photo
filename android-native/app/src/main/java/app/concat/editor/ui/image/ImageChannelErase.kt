// SPDX-License-Identifier: AGPL-3.0-or-later
// Colour channels (Photoshop-style RGB / Red / Green / Blue views) and the
// on-device AI erase brush (smart content-aware fill + transparent erase)
// for CyrilPhoto's image editor.

package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrix
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** A channel like Photoshop's Channels panel: the composite plus the three colour channels. */
enum class ColorChannel { Rgb, Red, Green, Blue }

enum class EraseMode { SmartFill, Transparent }

data class ChannelThumbs(
    val composite: Bitmap,
    val red: Bitmap,
    val green: Bitmap,
    val blue: Bitmap,
)

/**
 * Linear colour matrix used for the RGB composite view: zero the RGB
 * components whose channel eye is hidden. Alpha is always preserved, so
 * transparent images stay transparent.
 *
 * Single-channel views are non-linear (they keep colours dominated by the
 * selected channel and desaturate the rest), so they use [isolateChannelColor]
 * instead of this matrix; calling this function for a single channel is a
 * no-op passthrough.
 */
fun channelColorMatrix(channel: ColorChannel, hidden: Set<ColorChannel>): ColorMatrix {
    val a = floatArrayOf(
        1f, 0f, 0f, 0f, 0f,
        0f, 1f, 0f, 0f, 0f,
        0f, 0f, 1f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    )
    if (channel == ColorChannel.Rgb) {
        val hideR = ColorChannel.Red in hidden
        val hideG = ColorChannel.Green in hidden
        val hideB = ColorChannel.Blue in hidden
        if (hideR) { a[0] = 0f; a[1] = 0f; a[2] = 0f }
        if (hideG) { a[5] = 0f; a[6] = 0f; a[7] = 0f }
        if (hideB) { a[10] = 0f; a[11] = 0f; a[12] = 0f }
        // Hiding all three colour channels leaves nothing visible: clear alpha
        // as well so the canvas shows the transparent checker instead of a
        // solid black rectangle (and exported PNGs stay transparent).
        if (hideR && hideG && hideB) {
            a[15] = 0f; a[16] = 0f; a[17] = 0f; a[18] = 0f; a[19] = 0f
        }
    }
    return ColorMatrix(a)
}

/**
 * Colour-isolated channel view: pixels whose colour belongs to [channel]
 * (selected component is the largest of R/G/B) keep their original colour
 * untouched; every other pixel turns grayscale (Rec.601 luma) with its alpha
 * preserved. This is the coloured view shown on the canvas, in the channel
 * thumbnails and when exporting a single channel.
 */
fun isolateChannelColor(src: Bitmap, channel: ColorChannel): Bitmap {
    if (channel == ColorChannel.Rgb) return src.copy(Bitmap.Config.ARGB_8888, true)
    val w = src.width
    val h = src.height
    val px = IntArray(w * h)
    src.getPixels(px, 0, w, 0, 0, w, h)
    for (i in px.indices) {
        val c = px[i]
        val r = Color.red(c)
        val g = Color.green(c)
        val b = Color.blue(c)
        val keepColour = when (channel) {
            ColorChannel.Red -> r >= g && r >= b
            ColorChannel.Green -> g >= r && g >= b
            ColorChannel.Blue -> b >= r && b >= g
            ColorChannel.Rgb -> true
        }
        if (!keepColour) {
            val y = luminance(c)
            px[i] = Color.argb(Color.alpha(c), y, y, y)
        }
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}

fun channelComponent(color: Int, channel: ColorChannel): Int = when (channel) {
    ColorChannel.Red -> Color.red(color)
    ColorChannel.Green -> Color.green(color)
    ColorChannel.Blue -> Color.blue(color)
    ColorChannel.Rgb -> luminance(color)
}

private fun luminance(c: Int): Int =
    (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)).roundToInt().coerceIn(0, 255)

private fun replaceChannelKeepOther(pixel: Int, channel: ColorChannel, value: Int, alpha: Int): Int {
    val v = value.coerceIn(0, 255)
    return Color.argb(
        alpha.coerceIn(0, 255),
        if (channel == ColorChannel.Red || channel == ColorChannel.Rgb) v else Color.red(pixel),
        if (channel == ColorChannel.Green || channel == ColorChannel.Rgb) v else Color.green(pixel),
        if (channel == ColorChannel.Blue || channel == ColorChannel.Rgb) v else Color.blue(pixel),
    )
}

/** One colour channel as a grayscale ARGB bitmap (alpha kept). */
fun extractChannelBitmap(src: Bitmap, channel: ColorChannel): Bitmap {
    val w = src.width
    val h = src.height
    val px = IntArray(w * h)
    src.getPixels(px, 0, w, 0, 0, w, h)
    for (i in px.indices) {
        val c = px[i]
        val v = channelComponent(c, channel).coerceIn(0, 255)
        px[i] = Color.argb(Color.alpha(c), v, v, v)
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}

/**
 * Writes the luminance of [effect] back into one colour channel of [original],
 * keeping the other two colour channels and the original alpha untouched.
 */
fun writeChannelBack(original: Bitmap, effect: Bitmap, channel: ColorChannel): Bitmap {
    val w = original.width
    val h = original.height
    val srcPx = IntArray(w * h)
    val effPx = IntArray(w * h)
    original.getPixels(srcPx, 0, w, 0, 0, w, h)
    effect.getPixels(effPx, 0, w, 0, 0, w, h)
    for (i in srcPx.indices) {
        val v = luminance(effPx[i])
        srcPx[i] = replaceChannelKeepOther(srcPx[i], channel, v, Color.alpha(srcPx[i]))
    }
    val out = original.copy(Bitmap.Config.ARGB_8888, true)
    out.setPixels(srcPx, 0, w, 0, 0, w, h)
    return out
}

/**
 * Applies the pending filter/adjustment preview to a layer, restricted to a
 * single colour channel when one is selected. Always returns a fresh bitmap.
 */
fun bakeLayerPreview(
    base: Bitmap,
    channel: ColorChannel,
    preset: FilterPreset,
    strength: Float,
    params: AdjustmentParams,
): Bitmap {
    var cur: Bitmap = if (channel == ColorChannel.Rgb) base.copy(Bitmap.Config.ARGB_8888, true) else extractChannelBitmap(base, channel)
    if (preset != FilterPreset.Original && strength > 0f) {
        val next = applyFilterWithStrength(cur, preset, strength)
        cur.recycle()
        cur = next
    }
    if (!params.isNeutral) {
        val next = applyAdjustments(cur, params)
        cur.recycle()
        cur = next
    }
    if (channel == ColorChannel.Rgb) return cur
    val back = writeChannelBack(base, cur, channel)
    cur.recycle()
    return back
}

/** Applies the channel view (colour-isolated single channel or hidden RGB channels) to an exported bitmap. */
fun applyExportChannelView(bitmap: Bitmap, channel: ColorChannel, hidden: Set<ColorChannel>): Bitmap {
    if (channel != ColorChannel.Rgb) return isolateChannelColor(bitmap, channel)
    if (hidden.isEmpty()) return bitmap
    return applyColorMatrix(bitmap, channelColorMatrix(channel, hidden))
}

/**
 * Small real thumbnails for the Channels panel: colour composite plus colour
 * channel previews. Each channel thumbnail keeps colours that belong to that
 * channel and turns everything else grayscale, matching the canvas.
 */
fun makeChannelThumbs(composite: Bitmap, maxSide: Int = 160): ChannelThumbs {
    val scaled = scaleToMaxSide(composite, maxSide).copy(Bitmap.Config.ARGB_8888, true)
    return ChannelThumbs(
        composite = scaled,
        red = isolateChannelColor(scaled, ColorChannel.Red),
        green = isolateChannelColor(scaled, ColorChannel.Green),
        blue = isolateChannelColor(scaled, ColorChannel.Blue),
    )
}

// ---- channel-aware brush / text / sticker masks --------------------------

/**
 * Merges a white alpha mask into one colour channel of [working], sampling the
 * original values from [base] so overlapping strokes stay consistent.
 */
fun applyChannelMaskRegion(
    base: Bitmap,
    working: Bitmap,
    mask: Bitmap,
    channel: ColorChannel,
    value: Int,
    opacity: Float,
    left: Int,
    top: Int,
    right: Int,
    bottom: Int,
) {
    val w = base.width
    val h = base.height
    val l = left.coerceIn(0, w - 1)
    val t = top.coerceIn(0, h - 1)
    val r = right.coerceIn(l, w - 1)
    val b = bottom.coerceIn(t, h - 1)
    val rw = r - l + 1
    val rh = b - t + 1
    val n = rw * rh
    val basePx = IntArray(n)
    val workPx = IntArray(n)
    val maskPx = IntArray(n)
    base.getPixels(basePx, 0, rw, l, t, rw, rh)
    working.getPixels(workPx, 0, rw, l, t, rw, rh)
    mask.getPixels(maskPx, 0, rw, l, t, rw, rh)
    val op = opacity.coerceIn(0f, 1f)
    var changed = false
    for (i in 0 until n) {
        val ma = Color.alpha(maskPx[i])
        if (ma == 0) continue
        val f = (ma / 255f) * op
        if (f <= 0f) continue
        val p = basePx[i]
        val old = channelComponent(p, channel)
        val nv = (old + (value - old) * f).roundToInt().coerceIn(0, 255)
        val oldA = Color.alpha(p)
        val newA = max(oldA, (f * 255f).roundToInt().coerceIn(0, 255))
        workPx[i] = replaceChannelKeepOther(p, channel, nv, newA)
        changed = true
    }
    if (changed) working.setPixels(workPx, 0, rw, l, t, rw, rh)
}

/** Applies a full-document mask to one channel, returning a fresh bitmap. */
fun applyChannelMask(base: Bitmap, mask: Bitmap, channel: ColorChannel, value: Int, opacity: Float): Bitmap {
    val out = base.copy(Bitmap.Config.ARGB_8888, true)
    applyChannelMaskRegion(base, out, mask, channel, value, opacity, 0, 0, base.width - 1, base.height - 1)
    return out
}

/**
 * Composites a solid ARGB colour through an alpha mask into the whole RGB composite
 * (used for Text and Sticker while the RGB channel is active). Source-over blending,
 * so transparent layers stay transparent outside the mask.
 */
fun applyRgbMask(base: Bitmap, mask: Bitmap, color: Int, opacity: Float): Bitmap {
    val w = base.width
    val h = base.height
    val px = IntArray(w * h)
    val mpx = IntArray(w * h)
    base.getPixels(px, 0, w, 0, 0, w, h)
    mask.getPixels(mpx, 0, w, 0, 0, w, h)
    val op = opacity.coerceIn(0f, 1f)
    val sr = Color.red(color); val sg = Color.green(color); val sb = Color.blue(color)
    val sa = (Color.alpha(color) / 255f) * op
    for (i in px.indices) {
        val ma = Color.alpha(mpx[i]) / 255f
        if (ma <= 0f || sa <= 0f) continue
        val a = ma * sa
        val d = px[i]
        val da = Color.alpha(d) / 255f
        val outA = a + da * (1f - a)
        if (outA <= 1e-5f) continue
        val r = ((sr * a + Color.red(d) * da * (1f - a)) / outA).roundToInt().coerceIn(0, 255)
        val g = ((sg * a + Color.green(d) * da * (1f - a)) / outA).roundToInt().coerceIn(0, 255)
        val b = ((sb * a + Color.blue(d) * da * (1f - a)) / outA).roundToInt().coerceIn(0, 255)
        px[i] = Color.argb((outA * 255f).roundToInt().coerceIn(0, 255), r, g, b)
    }
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    out.setPixels(px, 0, w, 0, 0, w, h)
    return out
}

/** Bakes a pending PhotoCraft adjustment preview into a layer, channel-aware. */
fun bakePhotoPreview(base: Bitmap, channel: ColorChannel, params: PhotoAdjustParams): Bitmap {
    if (channel == ColorChannel.Rgb) return applyPhotoAdjust(base, params)
    val ch = extractChannelBitmap(base, channel)
    val eff = applyPhotoAdjust(ch, params)
    val back = writeChannelBack(base, eff, channel)
    ch.recycle()
    eff.recycle()
    return back
}

// ---- AI erase brush -------------------------------------------------------

/**
 * Applies the painted erase mask to a layer.
 *
 * Transparent mode clears the alpha of the masked pixels (feathered by the
 * anti-aliased mask). Smart-fill mode performs an on-device content-aware fill:
 * colours (including alpha) are propagated inward from the boundary by BFS and
 * then relaxed with several smoothing sweeps, so opaque backgrounds get filled
 * from their surroundings while transparent backgrounds stay transparent.
 */
fun applyEraseMask(src: Bitmap, mask: Bitmap, mode: EraseMode): Bitmap {
    val w = src.width
    val h = src.height
    val maskPx = IntArray(w * h)
    mask.getPixels(maskPx, 0, w, 0, 0, w, h)

    if (mode == EraseMode.Transparent) {
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val ma = Color.alpha(maskPx[i])
            if (ma == 0) continue
            val c = px[i]
            val a = (Color.alpha(c) * (255 - ma) / 255f).roundToInt().coerceIn(0, 255)
            px[i] = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        return out
    }

    // Find the bounding box of the painted area (alpha >= 8).
    var l = w
    var t = h
    var r = -1
    var b = -1
    for (y in 0 until h) {
        val row = y * w
        for (x in 0 until w) {
            if (Color.alpha(maskPx[row + x]) >= 8) {
                if (x < l) l = x
                if (x > r) r = x
                if (y < t) t = y
                if (y > b) b = y
            }
        }
    }
    if (r < l) return src.copy(Bitmap.Config.ARGB_8888, true)
    l = (l - 1).coerceAtLeast(0)
    t = (t - 1).coerceAtLeast(0)
    r = (r + 1).coerceAtMost(w - 1)
    b = (b + 1).coerceAtMost(h - 1)
    val bw = r - l + 1
    val bh = b - t + 1
    val n = bw * bh

    val localPx = IntArray(n)
    src.getPixels(localPx, 0, bw, l, t, bw, bh)
    val localMask = IntArray(n)
    mask.getPixels(localMask, 0, bw, l, t, bw, bh)

    val inMask = BooleanArray(n)
    val maskedList = IntArray(n)
    var maskedCount = 0
    for (i in 0 until n) {
        if (Color.alpha(localMask[i]) >= 16) {
            inMask[i] = true
            maskedList[maskedCount++] = i
        }
    }
    if (maskedCount == 0) return src.copy(Bitmap.Config.ARGB_8888, true)

    val filled = localPx.copyOf()
    val known = BooleanArray(n)
    for (i in 0 until n) if (!inMask[i]) known[i] = true
    val queue = IntArray(n)
    var head = 0
    var tail = 0

    // Seed: masked pixels touching the untouched boundary.
    for (k in 0 until maskedCount) {
        val i = maskedList[k]
        val x = i % bw
        val y = i / bw
        var sa = 0; var sr = 0; var sg = 0; var sb = 0; var cnt = 0
        if (x > 0 && known[i - 1]) { val c = filled[i - 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
        if (x < bw - 1 && known[i + 1]) { val c = filled[i + 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
        if (y > 0 && known[i - bw]) { val c = filled[i - bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
        if (y < bh - 1 && known[i + bw]) { val c = filled[i + bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
        if (cnt > 0) {
            filled[i] = Color.argb(sa / cnt, sr / cnt, sg / cnt, sb / cnt)
            known[i] = true
            queue[tail++] = i
        }
    }

    // Breadth-first propagation from the boundary inward.
    while (head < tail) {
        val p = queue[head++]
        val x = p % bw
        val y = p / bw
        fun tryFill(q: Int) {
            if (q < 0 || q >= n || !inMask[q] || known[q]) return
            val qx = q % bw
            val qy = q / bw
            var sa = 0; var sr = 0; var sg = 0; var sb = 0; var cnt = 0
            if (qx > 0 && known[q - 1]) { val c = filled[q - 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (qx < bw - 1 && known[q + 1]) { val c = filled[q + 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (qy > 0 && known[q - bw]) { val c = filled[q - bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (qy < bh - 1 && known[q + bw]) { val c = filled[q + bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (cnt > 0) {
                filled[q] = Color.argb(sa / cnt, sr / cnt, sg / cnt, sb / cnt)
                known[q] = true
                queue[tail++] = q
            } else {
                // No known neighbour yet: take the parent's colour and let the
                // relaxation sweeps smooth it out.
                filled[q] = filled[p]
                known[q] = true
                queue[tail++] = q
            }
        }
        if (x > 0) tryFill(p - 1)
        if (x < bw - 1) tryFill(p + 1)
        if (y > 0) tryFill(p - bw)
        if (y < bh - 1) tryFill(p + bw)
    }

    // Harmonic relaxation inside the mask for a smoother, less streaky fill.
    val sweeps = when {
        n > 800_000 -> 3
        n > 200_000 -> 5
        else -> 8
    }
    repeat(sweeps) {
        for (k in 0 until maskedCount) {
            val i = maskedList[k]
            val x = i % bw
            val y = i / bw
            var sa = 0; var sr = 0; var sg = 0; var sb = 0; var cnt = 0
            if (x > 0) { val c = filled[i - 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (x < bw - 1) { val c = filled[i + 1]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (y > 0) { val c = filled[i - bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (y < bh - 1) { val c = filled[i + bw]; sa += Color.alpha(c); sr += Color.red(c); sg += Color.green(c); sb += Color.blue(c); cnt++ }
            if (cnt == 0) continue
            val cur = filled[i]
            val na = (Color.alpha(cur) * 2 + (sa / cnt) * 3) / 5
            val nr = (Color.red(cur) * 2 + (sr / cnt) * 3) / 5
            val ng = (Color.green(cur) * 2 + (sg / cnt) * 3) / 5
            val nb = (Color.blue(cur) * 2 + (sb / cnt) * 3) / 5
            filled[i] = Color.argb(na, nr, ng, nb)
        }
    }

    // Feather the fill in using the anti-aliased mask alpha.
    val outPx = localPx.copyOf()
    for (k in 0 until maskedCount) {
        val i = maskedList[k]
        val ma = Color.alpha(localMask[i])
        if (ma == 0) continue
        val f = ma / 255f
        val o = localPx[i]
        val p = filled[i]
        // Also pick up pixels with low mask alpha (16..255); pixels below 16
        // stay untouched for a soft edge.
        fun mix(x: Int, y: Int) = (x + (y - x) * f).roundToInt().coerceIn(0, 255)
        outPx[i] = Color.argb(
            mix(Color.alpha(o), Color.alpha(p)),
            mix(Color.red(o), Color.red(p)),
            mix(Color.green(o), Color.green(p)),
            mix(Color.blue(o), Color.blue(p)),
        )
    }
    // Blend the very faint mask fringe (alpha 1..15) as well.
    for (i in 0 until n) {
        if (inMask[i]) continue
        val ma = Color.alpha(localMask[i])
        if (ma == 0) continue
        val f = ma / 255f
        val o = localPx[i]
        val p = filled[i]
        fun mix(x: Int, y: Int) = (x + (y - x) * f).roundToInt().coerceIn(0, 255)
        outPx[i] = Color.argb(
            mix(Color.alpha(o), Color.alpha(p)),
            mix(Color.red(o), Color.red(p)),
            mix(Color.green(o), Color.green(p)),
            mix(Color.blue(o), Color.blue(p)),
        )
    }
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    out.setPixels(outPx, 0, bw, l, t, bw, bh)
    return out
}