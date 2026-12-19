package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * PhotoCraft adjustment engine ported to Android/Kotlin.
 *
 * Formula sources (MIT OR Apache-2.0, https://github.com/storytold/photocraft):
 * - crates/compose/src/adjust/tone.rs (Curves natural spline, Levels gamma/toe, modern & legacy
 *   Brightness/Contrast, Posterize, Threshold)
 * - crates/compose/src/adjust/color.rs (Vibrance, Hue/Saturation, Color Balance, Black & White,
 *   Photo Filter, Channel Mixer, 3D LUT sampling, Gradient Map, Selective Color)
 * All computations are on 8-bit sRGB pixels with alpha preserved.
 */

enum class PhotoAdjustmentKind {
    BrightnessContrast,
    Levels,
    Curves,
    Exposure,
    Vibrance,
    HueSaturation,
    ColorBalance,
    BlackWhite,
    PhotoFilter,
    ChannelMixer,
    ColorLookup,
    Invert,
    Posterize,
    Threshold,
    GradientMap,
    SelectiveColor,
}

/** A tone-curve control point. [corner] breaks the spline here (PhotoCraft's Corner check box). */
data class CurvePoint(val x: Float, val y: Float, val corner: Boolean = false)

val IdentityCurve: List<CurvePoint> = listOf(CurvePoint(0f, 0f), CurvePoint(1f, 1f))
const val MAX_CURVE_POINTS = 16
const val MIN_CURVE_GAP = 1.02f / 255f
const val CURVE_CLIP_INPUT_BLACK = 0
const val CURVE_CLIP_INPUT_WHITE = 1
const val CURVE_CLIP_OUTPUT_BLACK = 2
const val CURVE_CLIP_OUTPUT_WHITE = 3
const val CURVE_PENCIL_SAMPLES = 256

fun isIdentityCurve(points: List<CurvePoint>): Boolean =
    points.size < 2 || (
        abs(points.first().x) < 1e-4f && abs(points.first().y) < 1e-4f &&
            abs(points.last().x - 1f) < 1e-4f && abs(points.last().y - 1f) < 1e-4f &&
            points.drop(1).dropLast(1).all { abs(it.y - it.x) < 1e-4f }
        )

/** True when a pencil map (output per input level, 0..1) leaves every level unchanged. */
fun isIdentityCurveMap(map: List<Float>?): Boolean {
    if (map == null) return true
    if (map.size < 2) return true
    val last = map.size - 1
    for (i in 0..last) {
        val expected = i.toFloat() / last
        if (abs(map[i] - expected) > 1.5e-3f) return false
    }
    return true
}

/**
 * Samples a point curve into a pencil map (PhotoCraft's Points → Pencil conversion).
 *
 * The pencil map is stored in the curve's inner 0..1 domain: the end points' X/Y carry the
 * channel input/output clipping range (dragged on the tone bars), so the curve shape between
 * them is sampled over that inner input span and normalised to the inner output span. Applying
 * [curveChannelSamples] puts the clipping range back around the map, so switching modes never
 * loses the bar clipping or double-applies it.
 */
fun pencilMapFromCurve(points: List<CurvePoint>, size: Int = CURVE_PENCIL_SAMPLES, corners: Boolean = true): List<Float> {
    val n = size.coerceAtLeast(2)
    val pts = points.filter { it.x.isFinite() && it.y.isFinite() }.sortedBy { it.x }
    if (pts.size < 2) return List(n) { i -> i.toFloat() / (n - 1) }
    val full = curveSamples(if (corners) points else points.map { it.copy(corner = false) }, n)
    val inB = pts.first().x.coerceIn(0f, 1f)
    val inW = pts.last().x.coerceIn(0f, 1f)
    val outB = pts.first().y.coerceIn(0f, 1f)
    val outW = pts.last().y.coerceIn(0f, 1f)
    val inSpan = inW - inB
    val outSpan = outW - outB
    if (inSpan < 1e-5f || abs(outSpan) < 1e-5f) return List(n) { i -> i.toFloat() / (n - 1) }
    return List(n) { i ->
        val t = i.toFloat() / (n - 1)
        val input = (inB + t * inSpan).coerceIn(0f, 1f)
        val y = lutLookup(full, input)
        ((y - outB) / outSpan).coerceIn(0f, 1f)
    }
}

/**
 * Maps a normalised pencil-domain point list (0..1 inner axes) back into [rangeSource]'s clipping
 * range, so Pencil → Points keeps the input/output bars where they were.
 */
fun applyCurveClipRange(normalized: List<CurvePoint>, rangeSource: List<CurvePoint>): List<CurvePoint> {
    val src = rangeSource.filter { it.x.isFinite() && it.y.isFinite() }.sortedBy { it.x }
    if (src.size < 2 || normalized.size < 2) return normalized
    val inB = src.first().x
    val inW = src.last().x
    val outB = src.first().y
    val outW = src.last().y
    if (abs(inB) < 1e-6f && abs(inW - 1f) < 1e-6f && abs(outB) < 1e-6f && abs(outW - 1f) < 1e-6f) {
        return normalized
    }
    val last = normalized.lastIndex
    return normalized.mapIndexed { i, p ->
        when (i) {
            0 -> CurvePoint(inB, outB, p.corner)
            last -> CurvePoint(inW, outW, p.corner)
            else -> CurvePoint(
                (inB + p.x.coerceIn(0f, 1f) * (inW - inB)).coerceIn(0f, 1f),
                (outB + p.y.coerceIn(0f, 1f) * (outW - outB)).coerceIn(0f, 1f),
                p.corner,
            )
        }
    }
}

/**
 * Fits at most [maxPoints] control points to a pencil map (Pencil → Points conversion). It starts
 * with the two endpoints and repeatedly splits the span with the largest error from a straight line.
 */
fun fitCurveFromPencilMap(map: List<Float>, maxPoints: Int = MAX_CURVE_POINTS): List<CurvePoint> {
    val n = map.size
    if (n < 2) return IdentityCurve
    val last = (n - 1).toFloat()
    fun px(i: Int) = i / last
    fun py(i: Int) = map[i].coerceIn(0f, 1f)
    val chosen = sortedSetOf(0, n - 1)
    val limit = maxPoints.coerceAtLeast(2)
    while (chosen.size < limit) {
        val sorted = chosen.toList()
        var bestSeg = -1
        var bestIdx = -1
        var bestDev = 0f
        for (s in 0 until sorted.size - 1) {
            val a = sorted[s]
            val b = sorted[s + 1]
            if (b - a < 2) continue
            for (i in a + 1 until b) {
                val t = (i - a).toFloat() / (b - a)
                val line = py(a) + (py(b) - py(a)) * t
                val dev = abs(py(i) - line)
                if (dev > bestDev) {
                    bestDev = dev
                    bestSeg = s
                    bestIdx = i
                }
            }
        }
        if (bestSeg < 0 || bestDev < 0.004f) break
        chosen.add(bestIdx)
    }
    return chosen.sorted().map { i -> CurvePoint(px(i), py(i)) }
}

/** Smooths a pencil map in place-like fashion (endpoints kept). */
fun smoothCurveMap(map: List<Float>, passes: Int = 2): List<Float> {
    if (map.size < 3) return map
    var cur = map.map { it.coerceIn(0f, 1f) }
    repeat(passes.coerceAtLeast(1)) {
        val next = cur.toMutableList()
        for (i in 1 until cur.size - 1) {
            next[i] = (cur[i - 1] * 0.25f + cur[i] * 0.5f + cur[i + 1] * 0.25f).coerceIn(0f, 1f)
        }
        cur = next
    }
    return cur
}

fun sanitizeCurve(points: List<CurvePoint>): List<CurvePoint> {
    if (points.size < 2) return IdentityCurve
    val sorted = points.filter { it.x.isFinite() && it.y.isFinite() }
        .map { CurvePoint(it.x.coerceIn(0f, 1f), it.y.coerceIn(0f, 1f)) }
        .sortedBy { it.x }
    val out = ArrayList<CurvePoint>()
    for (p in sorted) {
        if (out.isEmpty() || p.x - out.last().x > 1e-4f) out.add(p)
    }
    if (out.size < 2) return IdentityCurve
    return out
}

data class CurveSet(
    val master: List<CurvePoint> = IdentityCurve,
    val red: List<CurvePoint> = IdentityCurve,
    val green: List<CurvePoint> = IdentityCurve,
    val blue: List<CurvePoint> = IdentityCurve,
    val masterPencil: List<Float>? = null,
    val redPencil: List<Float>? = null,
    val greenPencil: List<Float>? = null,
    val bluePencil: List<Float>? = null,
) {
    val isIdentity: Boolean
        get() = isIdentityCurve(master) && isIdentityCurve(red) && isIdentityCurve(green) && isIdentityCurve(blue) &&
            isIdentityCurveMap(masterPencil) && isIdentityCurveMap(redPencil) &&
            isIdentityCurveMap(greenPencil) && isIdentityCurveMap(bluePencil)

    fun forChannel(channel: ColorChannel): List<CurvePoint> = when (channel) {
        ColorChannel.Rgb -> master
        ColorChannel.Red -> red
        ColorChannel.Green -> green
        ColorChannel.Blue -> blue
    }

    fun pencilForChannel(channel: ColorChannel): List<Float>? = when (channel) {
        ColorChannel.Rgb -> masterPencil
        ColorChannel.Red -> redPencil
        ColorChannel.Green -> greenPencil
        ColorChannel.Blue -> bluePencil
    }

    fun hasAnyPencil(): Boolean = masterPencil != null || redPencil != null || greenPencil != null || bluePencil != null

    fun withChannel(channel: ColorChannel, points: List<CurvePoint>): CurveSet = when (channel) {
        ColorChannel.Rgb -> copy(master = points)
        ColorChannel.Red -> copy(red = points)
        ColorChannel.Green -> copy(green = points)
        ColorChannel.Blue -> copy(blue = points)
    }

    fun withChannelPencil(channel: ColorChannel, map: List<Float>?): CurveSet = when (channel) {
        ColorChannel.Rgb -> copy(masterPencil = map)
        ColorChannel.Red -> copy(redPencil = map)
        ColorChannel.Green -> copy(greenPencil = map)
        ColorChannel.Blue -> copy(bluePencil = map)
    }
}

/** Built-in tone-curve presets applied to the active channel (local equivalent of curve presets). */
enum class CurvePresetKind(val labelKey: String) {
    Default("imageEditor_photo_curve_preset_default"),
    Lighten("imageEditor_photo_curve_preset_lighten"),
    Darken("imageEditor_photo_curve_preset_darken"),
    Contrast("imageEditor_photo_curve_preset_contrast"),
    Fade("imageEditor_photo_curve_preset_fade"),
    Film("imageEditor_photo_curve_preset_film"),
}

fun curvePresetPoints(kind: CurvePresetKind): List<CurvePoint> = when (kind) {
    CurvePresetKind.Default -> IdentityCurve
    CurvePresetKind.Lighten -> listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.62f), CurvePoint(1f, 1f))
    CurvePresetKind.Darken -> listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.38f), CurvePoint(1f, 1f))
    CurvePresetKind.Contrast -> listOf(
        CurvePoint(0f, 0f), CurvePoint(0.25f, 0.17f), CurvePoint(0.75f, 0.83f), CurvePoint(1f, 1f),
    )
    CurvePresetKind.Fade -> listOf(CurvePoint(0f, 0.08f), CurvePoint(0.5f, 0.52f), CurvePoint(1f, 0.94f))
    CurvePresetKind.Film -> listOf(
        CurvePoint(0f, 0.04f), CurvePoint(0.25f, 0.20f), CurvePoint(0.75f, 0.84f), CurvePoint(1f, 0.98f),
    )
}

data class LevelsChannel(
    val inBlack: Float = 0f,
    val inWhite: Float = 255f,
    val gamma: Float = 1f,
    val outBlack: Float = 0f,
    val outWhite: Float = 255f,
) {
    val isNeutral: Boolean
        get() = abs(inBlack) < 1e-3f && abs(inWhite - 255f) < 1e-3f &&
            abs(gamma - 1f) < 1e-3f && abs(outBlack) < 1e-3f && abs(outWhite - 255f) < 1e-3f
}

data class LevelsSet(
    val master: LevelsChannel = LevelsChannel(),
    val red: LevelsChannel = LevelsChannel(),
    val green: LevelsChannel = LevelsChannel(),
    val blue: LevelsChannel = LevelsChannel(),
) {
    val isNeutral: Boolean
        get() = master.isNeutral && red.isNeutral && green.isNeutral && blue.isNeutral

    fun forChannel(channel: ColorChannel): LevelsChannel = when (channel) {
        ColorChannel.Rgb -> master
        ColorChannel.Red -> red
        ColorChannel.Green -> green
        ColorChannel.Blue -> blue
    }

    fun withChannel(channel: ColorChannel, ch: LevelsChannel): LevelsSet = when (channel) {
        ColorChannel.Rgb -> copy(master = ch)
        ColorChannel.Red -> copy(red = ch)
        ColorChannel.Green -> copy(green = ch)
        ColorChannel.Blue -> copy(blue = ch)
    }
}

data class BrightnessContrastParams(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val legacy: Boolean = false,
)

data class ExposureParams(
    val exposure: Float = 0f,
    val offset: Float = 0f,
    val gamma: Float = 1f,
)

data class VibranceParams(
    val vibrance: Float = 0f,
    val saturation: Float = 0f,
    /** PhotoCraft Vibrance #18836: -100 cool .. +100 warm. */
    val temperature: Float = 0f,
    /** -100 green .. +100 magenta. */
    val tint: Float = 0f,
)

/**
 * One of Hue/Saturation's six colour ranges (PhotoCraft crates/doc/src/adjust.rs HueRange):
 * colours within [bounds] fade in from bounds[0], are fully affected between bounds[1] and
 * bounds[2], and fade out until bounds[3]. Default centres are 0°, 60°, … 300°.
 */
data class HueRangeParams(
    val hue: Float = 0f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
    val bounds: List<Float> = listOf(-45f, -15f, 15f, 45f),
) {
    val isNeutral: Boolean get() = abs(hue) < 0.01f && abs(saturation) < 0.01f && abs(lightness) < 0.01f

    /** How much a pixel of hue [deg] belongs to this range (0..1); handles wrap-around reds. */
    fun weight(deg: Float): Float {
        if (bounds.size < 4) return 0f
        val safe = if (bounds.any { !it.isFinite() }) listOf(-45f, -15f, 15f, 45f) else bounds
        val a = safe[0]
        fun rel(x: Float): Float = if (x.isFinite()) (((x - a) % 360f) + 360f) % 360f else 0f
        val b = rel(safe[1])
        val c = max(rel(safe[2]), b)
        val d = max(rel(safe[3]), c)
        val h = rel(deg)
        return when {
            h <= b -> if (b <= 0f) 1f else h / b
            h <= c -> 1f
            h <= d -> if (d <= c) 1f else (d - h) / (d - c)
            else -> 0f
        }
    }

    companion object {
        fun neutral(index: Int): HueRangeParams {
            val c = 60f * index
            return HueRangeParams(bounds = listOf(c - 45f, c - 15f, c + 15f, c + 45f))
        }

        fun defaults(): List<HueRangeParams> = (0..5).map { neutral(it) }
    }
}

data class HueSaturationParams(
    val hue: Float = 0f,
    val saturation: Float = 0f,
    val lightness: Float = 0f,
    val colorize: Boolean = false,
    /** Six colour ranges: 0 reds, 1 yellows, 2 greens, 3 cyans, 4 blues, 5 magentas. */
    val ranges: List<HueRangeParams> = HueRangeParams.defaults(),
    /** UI selection: 0 master, 1..6 the six ranges. Not part of the pixel calculation. */
    val activeRange: Int = 0,
) {
    val isNeutral: Boolean
        get() = abs(hue) < 0.01f && abs(saturation) < 0.01f && abs(lightness) < 0.01f &&
            ranges.all { it.isNeutral }

    fun withRange(index: Int, transform: (HueRangeParams) -> HueRangeParams): HueSaturationParams {
        if (index !in ranges.indices) return this
        val next = ranges.toMutableList()
        next[index] = transform(next[index])
        return copy(ranges = next)
    }
}

data class ColorBalanceParams(
    val shadows: List<Float> = listOf(0f, 0f, 0f),
    val midtones: List<Float> = listOf(0f, 0f, 0f),
    val highlights: List<Float> = listOf(0f, 0f, 0f),
    val preserveLuminosity: Boolean = true,
    val activeTone: Int = 1,
) {
    fun tone(index: Int): List<Float> = when (index) {
        0 -> shadows
        2 -> highlights
        else -> midtones
    }

    fun withTone(index: Int, values: List<Float>): ColorBalanceParams = when (index) {
        0 -> copy(shadows = values)
        2 -> copy(highlights = values)
        else -> copy(midtones = values)
    }

    val isNeutral: Boolean
        get() = (shadows + midtones + highlights).all { abs(it) < 1e-3f }
}

data class ChannelMixerParams(
    val matrix: List<List<Float>> = listOf(
        listOf(100f, 0f, 0f, 0f),
        listOf(0f, 100f, 0f, 0f),
        listOf(0f, 0f, 100f, 0f),
    ),
    val monochrome: Boolean = false,
    val activeRow: Int = 0,
) {
    val isNeutral: Boolean
        get() = !monochrome && matrix.indices.all { r ->
            val row = matrix[r]
            row[0] == (if (r == 0) 100f else 0f) && row[1] == (if (r == 1) 100f else 0f) &&
                row[2] == (if (r == 2) 100f else 0f) && abs(row[3]) < 1e-3f
        }

    fun withCell(row: Int, col: Int, value: Float): ChannelMixerParams {
        val m = matrix.mapIndexed { ri, r -> if (ri == row) r.toMutableList().also { it[col] = value } else r.toList() }
        return copy(matrix = m)
    }
}

data class Lookup3D(val size: Int, val data: FloatArray) {
    fun sample(r: Float, g: Float, b: Float, tetrahedral: Boolean): FloatArray = lut3dSample(this, r, g, b, tetrahedral)
}

data class LookupParams(
    val lookIndex: Int = 0,
    val custom: Lookup3D? = null,
    val customName: String? = null,
    val tetrahedral: Boolean = false,
    val dither: Boolean = false,
)

data class GradientMapParams(val preset: Int = 0, val reverse: Boolean = false, val dither: Boolean = false)

data class SelectiveColorParams(
    // 9 ranges x 4 inks (C, M, Y, K), percentages.
    val values: List<Float> = List(36) { 0f },
    val relative: Boolean = false,
    val activeRange: Int = 0,
) {
    val isNeutral: Boolean get() = values.all { abs(it) < 1e-4f }

    fun ink(range: Int, ink: Int): Float = values[range * 4 + ink]

    fun withInk(range: Int, ink: Int, value: Float): SelectiveColorParams {
        val v = values.toMutableList()
        v[range * 4 + ink] = value
        return copy(values = v)
    }
}

data class PhotoAdjustParams(
    val kind: PhotoAdjustmentKind = PhotoAdjustmentKind.Curves,
    val curveSet: CurveSet = CurveSet(),
    val curveChannel: ColorChannel = ColorChannel.Rgb,
    /** PhotoCraft's Curves mode toggle: false = control points, true = freehand pencil map. */
    val curvePencil: Boolean = false,
    val bc: BrightnessContrastParams = BrightnessContrastParams(),
    val levels: LevelsSet = LevelsSet(),
    val levelsChannel: ColorChannel = ColorChannel.Rgb,
    val exposure: ExposureParams = ExposureParams(),
    val vibrance: VibranceParams = VibranceParams(),
    val hueSat: HueSaturationParams = HueSaturationParams(),
    val colorBalance: ColorBalanceParams = ColorBalanceParams(),
    val blackWhite: List<Float> = listOf(40f, 60f, 40f, 60f, 20f, 80f),
    val blackWhiteTint: Boolean = false,
    val photoFilterColor: Int = 0,
    val photoFilterDensity: Float = 0f,
    val photoFilterPreserve: Boolean = false,
    val mixer: ChannelMixerParams = ChannelMixerParams(),
    val lookup: LookupParams = LookupParams(),
    val posterizeLevels: Int = 4,
    val thresholdLevel: Float = 128f,
    val gradient: GradientMapParams = GradientMapParams(),
    val selective: SelectiveColorParams = SelectiveColorParams(),
) {
    fun resetCurrent(): PhotoAdjustParams = when (kind) {
        PhotoAdjustmentKind.BrightnessContrast -> copy(bc = BrightnessContrastParams())
        PhotoAdjustmentKind.Levels -> copy(levels = LevelsSet())
        PhotoAdjustmentKind.Curves -> copy(curveSet = CurveSet(), curvePencil = false)
        PhotoAdjustmentKind.Exposure -> copy(exposure = ExposureParams())
        PhotoAdjustmentKind.Vibrance -> copy(vibrance = VibranceParams())
        PhotoAdjustmentKind.HueSaturation -> copy(hueSat = HueSaturationParams())
        PhotoAdjustmentKind.ColorBalance -> copy(colorBalance = ColorBalanceParams())
        PhotoAdjustmentKind.BlackWhite -> copy(blackWhite = listOf(40f, 60f, 40f, 60f, 20f, 80f), blackWhiteTint = false)
        PhotoAdjustmentKind.PhotoFilter -> copy(photoFilterDensity = 0f, photoFilterColor = 0, photoFilterPreserve = false)
        PhotoAdjustmentKind.ChannelMixer -> copy(mixer = ChannelMixerParams())
        PhotoAdjustmentKind.ColorLookup -> copy(lookup = LookupParams())
        PhotoAdjustmentKind.Invert -> this
        PhotoAdjustmentKind.Posterize -> copy(posterizeLevels = 4)
        PhotoAdjustmentKind.Threshold -> copy(thresholdLevel = 128f)
        PhotoAdjustmentKind.GradientMap -> copy(gradient = GradientMapParams())
        PhotoAdjustmentKind.SelectiveColor -> copy(selective = SelectiveColorParams())
    }
}

fun isPhotoAdjustNeutral(p: PhotoAdjustParams): Boolean = when (p.kind) {
    PhotoAdjustmentKind.BrightnessContrast -> abs(p.bc.brightness) < 0.5f && abs(p.bc.contrast) < 0.5f
    PhotoAdjustmentKind.Levels -> p.levels.isNeutral
    PhotoAdjustmentKind.Curves -> p.curveSet.isIdentity
    PhotoAdjustmentKind.Exposure -> abs(p.exposure.exposure) < 1e-3f && abs(p.exposure.offset) < 1e-3f && abs(p.exposure.gamma - 1f) < 1e-3f
    PhotoAdjustmentKind.Vibrance -> abs(p.vibrance.vibrance) < 0.5f && abs(p.vibrance.saturation) < 0.5f && abs(p.vibrance.temperature) < 0.5f && abs(p.vibrance.tint) < 0.5f
    PhotoAdjustmentKind.HueSaturation -> p.hueSat.isNeutral
    PhotoAdjustmentKind.ColorBalance -> p.colorBalance.isNeutral
    PhotoAdjustmentKind.BlackWhite -> false
    PhotoAdjustmentKind.PhotoFilter -> p.photoFilterDensity <= 0.0001f
    PhotoAdjustmentKind.ChannelMixer -> p.mixer.isNeutral
    PhotoAdjustmentKind.ColorLookup -> lookupTableFor(p.lookup) == null
    PhotoAdjustmentKind.Invert -> false
    PhotoAdjustmentKind.Posterize -> p.posterizeLevels >= 256
    PhotoAdjustmentKind.Threshold -> false
    PhotoAdjustmentKind.GradientMap -> false
    PhotoAdjustmentKind.SelectiveColor -> p.selective.isNeutral
}

// ---------------------------------------------------------------------------
// Curves: natural cubic spline sampled at N points (PhotoCraft tone.rs curve_samples).
// ---------------------------------------------------------------------------

fun curveSamples(points: List<CurvePoint>, n: Int): FloatArray {
    if (n <= 0) return FloatArray(0)
    val last = max(1, n - 1).toFloat()
    val pts = points.filter { it.x.isFinite() && it.y.isFinite() }
        .sortedBy { it.x }
        .let { list ->
            val out = ArrayList<CurvePoint>()
            for (p in list) if (out.isEmpty() || abs(p.x - out.last().x) >= 1e-6f) out.add(p)
            out
        }
    // PhotoCraft compose::adjust::curve_samples: fewer than two points is the identity; the
    // adjustment Curves graph is the natural cubic spline through the points (it may overshoot
    // between points, like Photoshop's curve), constant outside the endpoints and clamped 0..1.
    if (pts.size < 2) return FloatArray(n) { i -> i / last }
    if (pts.none { it.corner }) return naturalCurveRun(pts, n)
    // Corner points split the curve into independent natural-spline runs [start..=end]
    // (PhotoCraft contour_curve_lut): each run owns inputs from its start point on.
    val starts = ArrayList<Int>()
    starts.add(0)
    for (i in 1 until pts.size - 1) if (pts[i].corner) starts.add(i)
    val runs = starts.mapIndexed { idx, st ->
        val en = if (idx + 1 < starts.size) starts[idx + 1] else pts.size - 1
        st to pts.subList(st, en + 1).toList()
    }
    var out: FloatArray? = null
    for ((_, run) in runs) {
        val samples = naturalCurveRun(run, n)
        if (out == null) {
            out = samples
        } else {
            val from = run.first().x
            for (k in samples.indices) {
                if (k / last >= from) out[k] = samples[k]
            }
        }
    }
    return out ?: FloatArray(n) { i -> i / last }
}

/**
 * Natural cubic spline (second derivatives solved with the tridiagonal system, natural boundary
 * m2[0] = m2[last] = 0) through [pts], sampled into [n] outputs over 0..1. Mirrors
 * photocraft_compose::adjust::curve_samples exactly (f64 arithmetic, half-open clamp outside
 * the end points, clamp 0..1 on output).
 */
private fun naturalCurveRun(pts: List<CurvePoint>, n: Int): FloatArray {
    val last = max(1, n - 1).toFloat()
    val count = pts.size
    val m2 = DoubleArray(count)
    if (count > 2) {
        val x = DoubleArray(count) { pts[it].x.toDouble() }
        val y = DoubleArray(count) { pts[it].y.toDouble() }
        val c = DoubleArray(count)
        val d = DoubleArray(count)
        for (i in 1 until count - 1) {
            val h0 = x[i] - x[i - 1]
            val h1 = x[i + 1] - x[i]
            val a = h0 / 6.0
            val b = (h0 + h1) / 3.0
            val cc = h1 / 6.0
            val r = (y[i + 1] - y[i]) / h1 - (y[i] - y[i - 1]) / h0
            val denom = b - a * c[i - 1]
            c[i] = cc / denom
            d[i] = (r - a * d[i - 1]) / denom
        }
        for (i in count - 2 downTo 1) {
            m2[i] = d[i] - c[i] * m2[i + 1]
        }
    }
    return FloatArray(n) { k ->
        val xv = k.toFloat() / last
        if (xv <= pts[0].x) {
            pts[0].y.coerceIn(0f, 1f)
        } else if (xv >= pts[count - 1].x) {
            pts[count - 1].y.coerceIn(0f, 1f)
        } else {
            var i = count - 2
            for (j in 0 until count - 1) if (xv <= pts[j + 1].x) { i = j; break }
            val x0 = pts[i].x.toDouble()
            val y0 = pts[i].y.toDouble()
            val x1 = pts[i + 1].x.toDouble()
            val y1 = pts[i + 1].y.toDouble()
            val h = x1 - x0
            val t = xv.toDouble()
            val a = (x1 - t) / h
            val b = (t - x0) / h
            val y = a * y0 + b * y1 + ((a * a * a - a) * m2[i] + (b * b * b - b) * m2[i + 1]) * h * h / 6.0
            y.coerceIn(0.0, 1.0).toFloat()
        }
    }
}

/** Fritsch-Carlson monotone cubic Hermite interpolation; constant outside the end points. */
private fun monotoneCurveAt(points: List<CurvePoint>, x: Float): Float {
    val count = points.size
    if (count == 0) return x
    if (count == 1) return points[0].y
    if (x <= points[0].x) return points[0].y
    if (x >= points[count - 1].x) return points[count - 1].y
    val d = DoubleArray(count - 1)
    for (k in 0 until count - 1) {
        val dx = (points[k + 1].x - points[k].x).toDouble()
        d[k] = if (dx > 0.0) (points[k + 1].y - points[k].y).toDouble() / dx else 0.0
    }
    val m = DoubleArray(count)
    m[0] = d[0]
    m[count - 1] = d[count - 2]
    for (k in 1 until count - 1) {
        m[k] = if (d[k - 1] * d[k] <= 0.0) 0.0 else (d[k - 1] + d[k]) / 2.0
    }
    for (k in 0 until count - 1) {
        if (d[k] == 0.0) {
            m[k] = 0.0
            m[k + 1] = 0.0
            continue
        }
        val a = m[k] / d[k]
        val b = m[k + 1] / d[k]
        val s = a * a + b * b
        if (s > 9.0) {
            val t = 3.0 / kotlin.math.sqrt(s)
            m[k] = t * a * d[k]
            m[k + 1] = t * b * d[k]
        }
    }
    var k = count - 2
    for (i in 0 until count - 1) if (x < points[i + 1].x) { k = i; break }
    val x0 = points[k].x.toDouble()
    val y0 = points[k].y.toDouble()
    val x1 = points[k + 1].x.toDouble()
    val y1 = points[k + 1].y.toDouble()
    val h = x1 - x0
    val t = (x.toDouble() - x0) / h
    val t2 = t * t
    val t3 = t2 * t
    return ((2.0 * t3 - 3.0 * t2 + 1.0) * y0 + (t3 - 2.0 * t2 + t) * h * m[k] +
        (-2.0 * t3 + 3.0 * t2) * y1 + (t3 - t2) * h * m[k + 1]).toFloat()
}

private fun lutLookup(table: FloatArray, x: Float): Float {
    if (table.isEmpty()) return x
    val maxIdx = table.size - 1
    val pos = x.coerceIn(0f, 1f) * maxIdx
    val i = pos.toInt().coerceIn(0, maxIdx - 1)
    val f = pos - i
    return table[i] + (table[i + 1] - table[i]) * f
}

private fun curveChannelSamples(points: List<CurvePoint>, map: List<Float>?, pencil: Boolean): FloatArray {
    if (pencil && map != null && map.size >= 2) {
        // Pencil maps store the inner curve shape; the end points hold the bar clipping range.
        val pts = points.filter { it.x.isFinite() && it.y.isFinite() }.sortedBy { it.x }
        val inB = pts.firstOrNull()?.x?.coerceIn(0f, 1f) ?: 0f
        val inW = pts.lastOrNull()?.x?.coerceIn(0f, 1f) ?: 1f
        val outB = pts.firstOrNull()?.y?.coerceIn(0f, 1f) ?: 0f
        val outW = pts.lastOrNull()?.y?.coerceIn(0f, 1f) ?: 1f
        val inSpan = inW - inB
        val outSpan = outW - outB
        return FloatArray(256) { k ->
            val x = k / 255f
            var v = outB
            if (inSpan > 1e-5f) {
                val t = ((x - inB) / inSpan).coerceIn(0f, 1f)
                val pos = t * (map.size - 1)
                val i = pos.toInt().coerceIn(0, map.size - 2)
                val f = pos - i
                val m = (map[i] * (1f - f) + map[i + 1] * f).coerceIn(0f, 1f)
                v = outB + m * outSpan
            }
            v.coerceIn(0f, 1f)
        }
    }
    return curveSamples(points, 256)
}

private fun curvesLut256(set: CurveSet, pencil: Boolean = false): IntArray {
    val master = curveChannelSamples(set.master, set.masterPencil, pencil)
    val channels = listOf(
        curveChannelSamples(set.red, set.redPencil, pencil),
        curveChannelSamples(set.green, set.greenPencil, pencil),
        curveChannelSamples(set.blue, set.bluePencil, pencil),
    )
    val luts = Array(3) { ch ->
        IntArray(256) { k ->
            val v = channels[ch][k]
            // 8-bit RGB Curves snap the per-channel output to a whole level before master.
            val idx = (v * 255f).roundToInt().coerceIn(0, 255)
            (master[idx] * 255f).roundToInt().coerceIn(0, 255)
        }
    }
    return IntArray(3 * 256).also { arr ->
        for (ch in 0..2) for (k in 0..255) arr[ch * 256 + k] = luts[ch][k]
    }
}

// ---------------------------------------------------------------------------
// Levels (PhotoCraft tone.rs levels_gamma / levels_q).
// ---------------------------------------------------------------------------

private const val LEVELS_TOE_POWER = 2.2f

fun levelsGamma(u: Float, g: Float): Float {
    val c = 1f / g
    if (g <= 1f) return u.pow(c)
    val a = 2f.pow(g)
    val q = LEVELS_TOE_POWER
    val base = (1f - c / q) / (a * (1f - 1f / q))
    if (base <= 0f) return u.pow(c)
    val u1 = base.pow(1f / (1f - c))
    if (u >= u1 || u1 <= 0f) return u.pow(c)
    val b = (a * u1 - u1.pow(c)) / u1.pow(q)
    if (!b.isFinite()) return u.pow(c)
    return a * u - b * u.pow(q)
}

private fun wholeLevel(x: Float): Float = floor(x * 255f + 0.5f) / 255f

private fun levelsQ(ch: LevelsChannel, v: Float): Float {
    val inB = ch.inBlack / 255f
    val inW = ch.inWhite / 255f
    val outB = ch.outBlack / 255f
    val outW = ch.outWhite / 255f
    val range = max(inW - inB, 1e-6f)
    val q = 255f
    val vq = (v.coerceIn(0f, 1f) * q).roundToInt() / q
    val u = floor((((vq - inB) / range).coerceIn(0f, 1f) * q + 0.5f + 1e-3f)) / q
    val t = wholeLevel(levelsGamma(u, max(ch.gamma, 0.01f)))
    return wholeLevel(outB + t * (outW - outB))
}

private fun levelsLut256(set: LevelsSet, channel: Int): IntArray {
    val master = set.master
    val per = when (channel) {
        0 -> set.red
        1 -> set.green
        else -> set.blue
    }
    return IntArray(256) { k ->
        val v = k / 255f
        val afterPer = levelsQ(per, v)
        val afterMaster = levelsQ(master, afterPer)
        (afterMaster * 255f).roundToInt().coerceIn(0, 255)
    }
}

/**
 * PhotoCraft's Levels Auto rule (craft-libs levels_panel.rs): clip the darkest and brightest
 * 0.1 % of pixels using a 256-bin histogram, reset gamma to 1 and keep the output range.
 * Returns [current] unchanged when the histogram has no samples.
 */
fun autoLevelsFor(current: LevelsChannel, counts: IntArray): LevelsChannel {
    val total = counts.sumOf { it.toLong() }
    if (total <= 0L) return current
    val clip = total / 1000L
    var lo = 0
    var sum = 0L
    while (lo < 253 && sum + counts.getOrElse(lo) { 0 } <= clip) {
        sum += counts.getOrElse(lo) { 0 }
        lo += 1
    }
    var hi = 255
    sum = 0L
    while (hi > lo + 2 && sum + counts.getOrElse(hi) { 0 } <= clip) {
        sum += counts.getOrElse(hi) { 0 }
        hi -= 1
    }
    return current.copy(inBlack = lo.toFloat(), inWhite = hi.toFloat(), gamma = 1f)
}

// ---------------------------------------------------------------------------
// Brightness/Contrast (modern & legacy) — PhotoCraft tone.rs / channels.rs.
// ---------------------------------------------------------------------------

private const val BRIGHTNESS_KNEE = 126f / 255f
private const val BRIGHTNESS_EASE_FROM = 109.5f

private fun brightness150(x: Float): Float {
    val S = 2.585f
    val C = 0.131f
    val D = 0.4f / 255f
    val X1 = 52f / 255f
    val X2 = 168f / 255f
    fun tail(v: Float) = 1f - D * (exp(((1f - v) / C)) - 1f)
    val xv = x.coerceIn(0f, 1f)
    if (xv <= X1) return S * xv
    if (xv >= X2) return min(tail(xv), 1f)
    val y1 = S * X1
    val y2 = tail(X2)
    val m2 = D / C * exp((1f - X2) / C)
    val h = X2 - X1
    val t = (xv - X1) / h
    val t2 = t * t
    val t3 = t2 * t
    return (2f * t3 - 3f * t2 + 1f) * y1 + (t3 - 2f * t2 + t) * h * S +
        (-2f * t3 + 3f * t2) * y2 + (t3 - t2) * h * m2
}

private class BrightnessCurve(brightness: Float) {
    private val raise = brightness > 0f
    private val toward150: Float
    private val s: Float
    private val e: Float
    private val x0: Float
    private val alpha: Float
    private val hermite: Boolean

    init {
        val b = abs(brightness)
        toward150 = ((b - BRIGHTNESS_EASE_FROM) / (150f - BRIGHTNESS_EASE_FROM)).coerceIn(0f, 1f)
        s = 1.375f.pow(b / 50f)
        e = 1f / (1f + 0.084f * b)
        x0 = min(BRIGHTNESS_KNEE / s, 1f)
        val secant = (1f - BRIGHTNESS_KNEE) / max(1f - x0, 1e-6f)
        alpha = s / secant
        val beta = e / secant
        hermite = alpha * alpha + beta * beta <= 9f
    }

    private fun rollEval(x: Float): Float {
        val y0 = BRIGHTNESS_KNEE
        if (x <= x0) return min(y0, s * x)
        val h = max(1f - x0, 1e-6f)
        val t = ((x - x0) / h).coerceIn(0f, 1f)
        val y = if (hermite) {
            val t2 = t * t
            val t3 = t2 * t
            (2f * t3 - 3f * t2 + 1f) * y0 + (t3 - 2f * t2 + t) * h * s +
                (-2f * t3 + 3f * t2) + (t3 - t2) * h * e
        } else {
            1f - (1f - y0) * (1f - t).pow(alpha)
        }
        return y.coerceIn(0f, 1f)
    }

    fun raised(x: Float): Float {
        val y = rollEval(x)
        if (toward150 <= 0f) return y
        val target = brightness150(x)
        val held = min(y, target)
        return (held + toward150 * (target - held)).coerceIn(0f, 1f)
    }

    fun eval(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        if (raise) return raised(x)
        if (x <= 0f || x >= 1f) return x
        var lo = 0f
        var hi = 1f
        repeat(32) {
            val mid = 0.5f * (lo + hi)
            if (raised(mid) < x) lo = mid else hi = mid
        }
        return 0.5f * (lo + hi)
    }
}

fun modernBrightness(v: Float, brightness: Float): Float {
    if (brightness == 0f || !brightness.isFinite()) return v
    return BrightnessCurve(brightness).eval(v)
}

fun modernContrast(v: Float, contrast: Float): Float {
    if (contrast == 0f) return v
    val k = contrast / 128f
    val end = 1f - k
    val mid = 1f + k
    fun half(t: Float): Float =
        end * 0.5f * (t * t * t - 2f * t * t + t) + (-2f * t * t * t + 3f * t * t) * 0.5f + mid * 0.5f * (t * t * t - t * t)
    val x = v.coerceIn(0f, 1f)
    return if (x <= 0.5f) half(x / 0.5f) else 1f - half((1f - x) / 0.5f)
}

private fun legacyBrightnessContrast(v: Float, brightness: Float, contrast: Float): Float {
    val b = brightness / 255f
    val c = contrast.coerceIn(-100f, 99f)
    val k = if (c >= 0f) 1f / (1f - c / 100f) else 1f + c / 100f
    val pre = if (c >= 0f) b else 0f
    val post = if (c >= 0f) 0f else b
    return ((v + pre - 128f / 255f) * k + 128f / 255f + post).coerceIn(0f, 1f)
}

private fun brightnessContrastLut(bc: BrightnessContrastParams): IntArray = IntArray(256) { k ->
    val x = k / 255f
    val y = if (bc.legacy) legacyBrightnessContrast(x, bc.brightness, bc.contrast)
    else modernContrast(modernBrightness(x, bc.brightness), bc.contrast).coerceIn(0f, 1f)
    (y * 255f).roundToInt().coerceIn(0, 255)
}

// ---------------------------------------------------------------------------
// Exposure, Invert, Posterize, Threshold.
// ---------------------------------------------------------------------------

private fun srgbToLinear(v: Float): Float {
    val x = v.coerceIn(0f, 1f)
    return if (x <= 0.04045f) x / 12.92f else ((x + 0.055f) / 1.055f).pow(2.4f)
}

private fun linearToSrgb(v: Float): Float {
    val x = v.coerceIn(0f, 1f)
    return if (x <= 0.0031308f) x * 12.92f else 1.055f * x.pow(1f / 2.4f) - 0.055f
}

private fun exposureEncode(lin: Float): Float {
    val x = lin.coerceAtLeast(0f)
    // PhotoCraft uses gamma 2.2 toe encode for Exposure: linear*93.4 below 2.44e-4 else pow(1/2.2).
    return if (x < 2.44e-4f) x * 93.4f else x.pow(1f / 2.2f)
}

private fun exposureDecode(x: Float): Float = x.coerceAtLeast(0f).pow(2.2f)

private fun exposureLut(e: ExposureParams): IntArray = IntArray(256) { k ->
    val v = exposureDecode(k / 255f)
    var lin = v * 2f.pow(e.exposure) + e.offset
    lin = if (e.gamma != 1f) lin.pow(1f / max(e.gamma, 0.01f)) else lin
    (exposureEncode(lin) * 255f).roundToInt().coerceIn(0, 255)
}

fun posterizeValue(v: Float, levels: Int): Float {
    val n = levels.coerceIn(2, 255).toFloat()
    val x = (v.coerceIn(0f, 1f) * 255f).roundToInt().toFloat()
    val bin = min(floor(x * n / 256f), n - 1f)
    return floor(bin * 255f / (n - 1f)) / 255f
}

// ---------------------------------------------------------------------------
// HSV / HSL helpers (PhotoCraft color.rs).
// ---------------------------------------------------------------------------

private fun rgbToHsl(c: FloatArray): FloatArray {
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    val l = (mx + mn) * 0.5f
    var h = 0f
    val s: Float
    if (mx == mn) {
        s = 0f
    } else {
        val d = mx - mn
        s = if (l > 0.5f) d / (2f - mx - mn) else d / (mx + mn)
        h = when (mx) {
            c[0] -> ((c[1] - c[2]) / d).mod(6f)
            c[1] -> (c[2] - c[0]) / d + 2f
            else -> (c[0] - c[1]) / d + 4f
        } / 6f
    }
    return floatArrayOf(h, s, l)
}

private fun hueHelper(p: Float, q: Float, tIn: Float): Float {
    var t = tIn
    if (t < 0f) t += 1f
    if (t > 1f) t -= 1f
    return when {
        t < 1f / 6f -> p + (q - p) * 6f * t
        t < 0.5f -> q
        t < 2f / 3f -> p + (q - p) * (2f / 3f - t) * 6f
        else -> p
    }
}

private fun hslToRgb(hIn: Float, s: Float, l: Float): FloatArray {
    val h = hIn.mod(1f)
    if (s <= 0f) return floatArrayOf(l, l, l)
    val q = if (l < 0.5f) l * (1f + s) else l + s - l * s
    val p = 2f * l - q
    return floatArrayOf(hueHelper(p, q, h + 1f / 3f), hueHelper(p, q, h), hueHelper(p, q, h - 1f / 3f))
}

private fun scaleSat(v: Float, by: Float): Float =
    if (by > 0f) v / max(1f - by, 1f / 512f) else v * (1f + by)

private fun lighten(v: Float, l: Float): Float = if (l > 0f) v + (1f - v) * l else v * (1f + l)

private fun hsvHue(c: FloatArray, mx: Float, mn: Float): Float {
    val d = mx - mn
    val h = if (mx == c[0]) {
        ((c[1] - c[2]) / d).mod(6f)
    } else if (mx == c[1]) {
        (c[2] - c[0]) / d + 2f
    } else {
        (c[0] - c[1]) / d + 4f
    }
    return h * 60f
}

// ---------------------------------------------------------------------------
// Vibrance (PhotoCraft color.rs vibrance_lin / vibrance_px, linear light).
// ---------------------------------------------------------------------------

private val VIBRANCE_BOOST = floatArrayOf(0.5001f, 0.0887f, 0.4374f, 0.7573f, -0.8113f, 0.5154f, 2.8026f)

private fun vibranceSkin(h: Float): Float = if (h <= 30f) 1f else if (h < 45f) (45f - h) / 15f else if (h < 300f) 0f else (h - 300f) / 60f

private fun vibranceLin(c: FloatArray, v: Float): FloatArray {
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    if (mx <= 0f || mx - mn <= 1e-9f) return c
    val t = 1f - mn / max(mx, 1e-6f)
    val shape = t * (1f - t) * (2f - t + t * t) * mx * max(1f - mx, 0f)
    val t2: Float
    val v2: Float
    if (v < 0f) {
        val a = -v
        t2 = t * (1f - a / 4f) * (1f - a + a * t * (1f + t) / 2f)
        v2 = mx - a * shape
    } else {
        val c0 = VIBRANCE_BOOST[0]; val c1 = VIBRANCE_BOOST[1]; val p = VIBRANCE_BOOST[2]
        val q = VIBRANCE_BOOST[3]; val r0 = VIBRANCE_BOOST[4]; val ra = VIBRANCE_BOOST[5]; val rt = VIBRANCE_BOOST[6]
        val w = vibranceSkin(hsvHue(c, mx, mn))
        val a = v * (1f - w) + 0.64f * v.pow(1.6f) * w
        val boost = (c0 * a + c1 * a * a) * t.pow(p) * (1f - t).pow(q) *
            exp((r0 + ra * a + rt * (1f - t)) * max(1f - mx, 0f))
        t2 = min(1f, t * (1f + boost))
        v2 = mx + v / 4f * shape
    }
    val m2 = v2 * (1f - t2)
    val k = (v2 - m2) / (mx - mn)
    return floatArrayOf(m2 + (c[0] - mn) * k, m2 + (c[1] - mn) * k, m2 + (c[2] - mn) * k)
}

/**
 * Temperature then Tint before Vibrance/Saturation (PhotoCraft's Vibrance adjustment order). The
 * original uses a measured 3D table; this closed-form warm/cool + magenta/green shift follows the
 * same direction and leaves every colour unchanged at 0/0.
 */
private fun temperatureTintPixel(c: FloatArray, temperature: Float, tint: Float): FloatArray {
    MeasuredColorTables.temperatureTint(c, temperature, tint)?.let { return it }
    val t = (temperature / 100f).coerceIn(-1f, 1f)
    val ti = (tint / 100f).coerceIn(-1f, 1f)
    if (t == 0f && ti == 0f) return c
    val rGain = (1f + 0.28f * t) * (1f + 0.14f * ti)
    val gGain = (1f - 0.03f * abs(t)) * (1f - 0.18f * ti)
    val bGain = (1f - 0.28f * t) * (1f + 0.14f * ti)
    // Preserve approximate luminance so warming/cooling does not blow out mid-tones.
    val lumBefore = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2]
    var out = floatArrayOf(c[0] * rGain, c[1] * gGain, c[2] * bGain)
    val lumAfter = 0.2126f * out[0] + 0.7152f * out[1] + 0.0722f * out[2]
    if (lumAfter > 1e-4f && lumBefore > 1e-4f) {
        val k = 0.7f + 0.3f * (lumBefore / lumAfter).coerceIn(0.5f, 2f)
        out = FloatArray(3) { (out[it] * k).coerceIn(0f, 1f) }
    } else {
        out = FloatArray(3) { out[it].coerceIn(0f, 1f) }
    }
    return out
}

internal fun vibrancePixel(c: FloatArray, v: Float, s: Float, temperature: Float = 0f, tint: Float = 0f): FloatArray {
    val encoded = temperatureTintPixel(c, temperature, tint)
    // PhotoCraft's current method (Use Legacy off) for exactly one of Vibrance/Saturation uses
    // the measured response grid; two non-zero sliders and the legacy path keep the older maths.
    MeasuredColorTables.modernVibrance(encoded, v, s)?.let { return it }
    var l = FloatArray(3) { srgbToLinear(encoded[it]) }
    if (v != 0f) l = vibranceLin(l, v / 100f)
    if (s != 0f) {
        val g = 0.288f * l[0] + 0.712f * l[1]
        l = FloatArray(3) { (g + (1f + s / 100f) * (l[it] - g)).coerceIn(0f, 1f) }
    }
    return FloatArray(3) { linearToSrgb(l[it].coerceIn(0f, 1f)) }
}

// ---------------------------------------------------------------------------
// Hue/Saturation (master, optional colorize), Color Balance, Black & White.
// ---------------------------------------------------------------------------

/** Hue-indexed tables (361 samples: 0°..360°) of the six ranges' hue shift, saturation and lightness. */
private fun hueRangeTables(ranges: List<HueRangeParams>): Array<FloatArray> {
    val n = 361
    val tables = Array(3) { FloatArray(n) }
    val active = ranges.filter { !it.isNeutral }
    for (k in 0 until n) {
        val deg = k.toFloat()
        var dh = 0f
        var ds = 0f
        var dl = 0f
        for (r in active) {
            val w = r.weight(deg)
            if (w <= 0f) continue
            dh += w * r.hue
            ds += w * r.saturation / 100f
            dl += w * r.lightness / 100f
        }
        tables[0][k] = dh
        tables[1][k] = ds
        tables[2][k] = dl
    }
    return tables
}

/** A colour range's Lightness: moves each channel towards the pixel's brightest/darkest channel. */
private fun rangeLightness(c: FloatArray, l: Float): FloatArray {
    val amount = l.coerceIn(-1f, 1f)
    val target = if (amount > 0f) max(c[0], max(c[1], c[2])) else min(c[0], min(c[1], c[2]))
    val k = abs(amount)
    return FloatArray(3) { c[it] + (target - c[it]) * k }
}

private fun hueSatPixel(cIn: FloatArray, h: HueSaturationParams, rangeTable: Array<FloatArray>? = null): FloatArray {
    val hs = h.hue / 360f
    val s = (h.saturation / 100f).coerceIn(-1f, 1f)
    val l = (h.lightness / 100f).coerceIn(-1f, 1f)
    if (h.colorize) {
        val hsl = rgbToHsl(cIn)
        val ll = lighten(hsl[2], l)
        val hueTurns = (((h.hue % 360f) + 360f) % 360f) / 360f
        return hslToRgb(hueTurns, min(1f, abs(s)), ll).map { it.coerceIn(0f, 1f) }.toFloatArray()
    }
    // Range edits follow the pixel's original hue (PhotoCraft color.rs / adjust.rs).
    var dh = 0f
    var ds = 0f
    var dl = 0f
    if (rangeTable != null) {
        val idx = (rgbToHsl(cIn)[0].coerceIn(0f, 1f) * 360f).roundToInt().coerceIn(0, 360)
        dh = rangeTable[0][idx]
        ds = rangeTable[1][idx].coerceIn(-1f, 1f)
        dl = rangeTable[2][idx]
    }
    val lc = FloatArray(3) { lighten(cIn[it], l).coerceIn(0f, 1f) }
    val hsl = rgbToHsl(lc)
    val hh = (((hsl[0] + (hs + dh / 360f)) % 1f) + 1f) % 1f
    var ss = scaleSat(hsl[1], s)
    if (ds != 0f) ss = scaleSat(ss, ds)
    ss = ss.coerceIn(0f, 1f)
    val out = hslToRgb(hh, ss, hsl[2])
    val final = if (dl != 0f) rangeLightness(out, dl) else out
    return FloatArray(3) { final[it].coerceIn(0f, 1f) }
}

private class BalanceCurve(
    private val shadows: FloatArray,
    private val midtones: FloatArray,
    private val highlights: FloatArray,
    preserveLum: Boolean,
    channel: Int,
) {
    private val black: Float
    private val white: Float
    private val e: Float
    private val hasKnee: Boolean
    private val u0: Float
    private val s0: Float
    private val kneeP: Float
    private val kneeD: Float

    init {
        val sh = FloatArray(3) { shadows[it].coerceIn(-100f, 100f) }
        val mi = FloatArray(3) { midtones[it].coerceIn(-100f, 100f) }
        val hi = FloatArray(3) { highlights[it].coerceIn(-100f, 100f) }
        val ownS = sh[channel]; val ownM = mi[channel]; val ownH = hi[channel]
        val maxS = max(sh[0], max(sh[1], sh[2])); val maxM = max(mi[0], max(mi[1], mi[2]))
        val minH = min(hi[0], min(hi[1], hi[2])); val minM = min(mi[0], min(mi[1], mi[2]))
        val b: Float
        val w: Float
        val m: Float
        if (preserveLum) {
            b = maxS - ownS
            w = ownH - minH
            m = ownM - (maxM + minM) / 2f
        } else {
            b = max(-ownS, 0f)
            w = max(ownH, 0f)
            m = ownM + (ownS + ownH) / 2f
        }
        black = b / 255f
        white = 1f - w / 255f
        val gamma = 2f.pow(m / 100f)
        e = 1f / max(gamma, 0.01f)
        if (gamma > 1f) {
            val startSlope = 2f.pow(gamma)
            val end = min(2f * startSlope.pow(1f / (e - 1f)), 1f)
            hasKnee = !end.isNaN() && end > 0f
            u0 = if (hasKnee) end else 0f
            s0 = startSlope
            kneeP = if (hasKnee) u0.pow(e) else 0f
            kneeD = if (hasKnee) e * u0.pow(e - 1f) else 0f
        } else {
            hasKnee = false
            u0 = 0f; s0 = 0f; kneeP = 0f; kneeD = 0f
        }
    }

    fun eval(v: Float): Float {
        val x = v.coerceIn(0f, 1f)
        if (x >= white) return 1f
        if (x <= black) return 0f
        val u = ((x - black) / (white - black)).coerceIn(0f, 1f)
        if (hasKnee && u < u0) {
            val t = u / u0
            val t2 = t * t
            val t3 = t2 * t
            return ((t3 - 2f * t2 + t) * u0 * s0 + (3f * t2 - 2f * t3) * kneeP + (t3 - t2) * u0 * kneeD).coerceIn(0f, 1f)
        }
        return u.pow(e).coerceIn(0f, 1f)
    }
}

private fun setLum(c: FloatArray, l: Float): FloatArray {
    val d = l - (0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2])
    val out = floatArrayOf(c[0] + d, c[1] + d, c[2] + d)
    val ll = 0.3f * out[0] + 0.59f * out[1] + 0.11f * out[2]
    val n = minOf(out[0], out[1], out[2])
    val x = maxOf(out[0], out[1], out[2])
    if (n < 0f && ll - n > 1e-6f) for (i in 0..2) out[i] = ll + (out[i] - ll) * ll / (ll - n)
    if (x > 1f && x - ll > 1e-6f) for (i in 0..2) out[i] = ll + (out[i] - ll) * (1f - ll) / (x - ll)
    for (i in 0..2) out[i] = out[i].coerceIn(0f, 1f)
    return out
}

private fun blackWhiteGray(c: FloatArray, weights: FloatArray): Float {
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    val mid = c[0] + c[1] + c[2] - mx - mn
    val primary = when {
        mx == c[0] -> 0
        mx == c[1] -> 2
        else -> 4
    }
    val secondary = when {
        mn == c[0] -> 3
        mn == c[1] -> 1
        else -> 5
    }
    return mn + (mid - mn) * weights[secondary] / 100f + (mx - mid) * weights[primary] / 100f
}

// ---------------------------------------------------------------------------
// Photo Filter (D50 adapted matrix, PhotoCraft color.rs photo_filter_matrix).
// ---------------------------------------------------------------------------

private val SRGB_TO_XYZ_D50 = arrayOf(
    floatArrayOf(0.436074f, 0.385064f, 0.143080f),
    floatArrayOf(0.222504f, 0.716878f, 0.060618f),
    floatArrayOf(0.013932f, 0.097104f, 0.714173f),
)
private val XYZ_D50_TO_SRGB = arrayOf(
    floatArrayOf(3.133856f, -1.616867f, -0.490615f),
    floatArrayOf(-0.978768f, 1.916142f, 0.033454f),
    floatArrayOf(0.071945f, -0.228991f, 1.405243f),
)
private val D50_WHITE = floatArrayOf(0.96422f, 1.0f, 0.82521f)

private fun mat3Apply(m: Array<FloatArray>, v: FloatArray): FloatArray = FloatArray(3) { r ->
    m[r][0] * v[0] + m[r][1] * v[1] + m[r][2] * v[2]
}

private fun photoFilterMatrix(color: FloatArray, density: Float, normalizeY: Boolean = false): Array<FloatArray> {
    val d = if (density.isFinite()) density.coerceIn(0f, 1f) else 0f
    val lin = FloatArray(3) { srgbToLinear(color[it].coerceIn(0f, 1f)) }
    val xyz = mat3Apply(SRGB_TO_XYZ_D50, lin)
    var s = FloatArray(3) { i -> 1f - d + d * xyz[i] / D50_WHITE[i] }
    if (normalizeY && s[1] > 1e-6f) {
        val y = s[1]
        s = FloatArray(3) { s[it] / y }
    }
    return Array(3) { r ->
        FloatArray(3) { c ->
            XYZ_D50_TO_SRGB[r][0] * s[0] * SRGB_TO_XYZ_D50[0][c] +
                XYZ_D50_TO_SRGB[r][1] * s[1] * SRGB_TO_XYZ_D50[1][c] +
                XYZ_D50_TO_SRGB[r][2] * s[2] * SRGB_TO_XYZ_D50[2][c]
        }
    }
}

val PhotoFilterColors: List<FloatArray> = listOf(
    floatArrayOf(1.0f, 0.72f, 0.42f),  // warming 85
    floatArrayOf(1.0f, 0.78f, 0.57f),  // warming 81
    floatArrayOf(0.42f, 0.62f, 1.0f),  // cooling 80
    floatArrayOf(0.55f, 0.72f, 1.0f),  // cooling 82
    floatArrayOf(1.0f, 0.20f, 0.15f),
    floatArrayOf(1.0f, 0.55f, 0.15f),
    floatArrayOf(1.0f, 0.90f, 0.20f),
    floatArrayOf(0.25f, 0.85f, 0.30f),
    floatArrayOf(0.20f, 0.85f, 0.90f),
    floatArrayOf(0.20f, 0.45f, 1.0f),
    floatArrayOf(0.60f, 0.30f, 0.90f),
)

// ---------------------------------------------------------------------------
// 3D LUT (Color Lookup): trilinear + tetrahedral sampling, .cube parser, built-in looks.
// ---------------------------------------------------------------------------

private fun lut3dIndex(n: Int, r: Int, g: Int, b: Int): Int = ((b * n + g) * n + r) * 3

private fun lut3dSample(table: Lookup3D, rIn: Float, gIn: Float, bIn: Float, tetrahedral: Boolean): FloatArray {
    val n = table.size
    val d = table.data
    val r = rIn.coerceIn(0f, 1f) * (n - 1)
    val g = gIn.coerceIn(0f, 1f) * (n - 1)
    val b = bIn.coerceIn(0f, 1f) * (n - 1)
    val r0 = min(floor(r).toInt(), n - 2).coerceAtLeast(0)
    val g0 = min(floor(g).toInt(), n - 2).coerceAtLeast(0)
    val b0 = min(floor(b).toInt(), n - 2).coerceAtLeast(0)
    val fr = (r - r0).coerceIn(0f, 1f)
    val fg = (g - g0).coerceIn(0f, 1f)
    val fb = (b - b0).coerceIn(0f, 1f)
    fun c(ri: Int, gi: Int, bi: Int, ch: Int): Float = d[lut3dIndex(n, ri, gi, bi) + ch]
    if (!tetrahedral) {
        return FloatArray(3) { ch ->
            val c000 = c(r0, g0, b0, ch)
            val c100 = c(r0 + 1, g0, b0, ch)
            val c010 = c(r0, g0 + 1, b0, ch)
            val c110 = c(r0 + 1, g0 + 1, b0, ch)
            val c001 = c(r0, g0, b0 + 1, ch)
            val c101 = c(r0 + 1, g0, b0 + 1, ch)
            val c011 = c(r0, g0 + 1, b0 + 1, ch)
            val c111 = c(r0 + 1, g0 + 1, b0 + 1, ch)
            val c00 = c000 + (c100 - c000) * fr
            val c10 = c010 + (c110 - c010) * fr
            val c01 = c001 + (c101 - c001) * fr
            val c11 = c011 + (c111 - c011) * fr
            val c0 = c00 + (c10 - c00) * fg
            val c1 = c01 + (c11 - c01) * fg
            c0 + (c1 - c0) * fb
        }
    }
    val out = FloatArray(3)
    for (ch in 0..2) {
        val c000 = c(r0, g0, b0, ch)
        val c111 = c(r0 + 1, g0 + 1, b0 + 1, ch)
        val res: Float
        if (fr >= fg) {
            if (fg >= fb) {
                // r >= g >= b
                val c100 = c(r0 + 1, g0, b0, ch)
                val c110 = c(r0 + 1, g0 + 1, b0, ch)
                res = (1f - fr) * c000 + (fr - fg) * c100 + (fg - fb) * c110 + fb * c111
            } else if (fr >= fb) {
                // r >= b > g
                val c100 = c(r0 + 1, g0, b0, ch)
                val c101 = c(r0 + 1, g0, b0 + 1, ch)
                res = (1f - fr) * c000 + (fr - fb) * c100 + (fb - fg) * c101 + fg * c111
            } else {
                // b > r >= g
                val c001 = c(r0, g0, b0 + 1, ch)
                val c101 = c(r0 + 1, g0, b0 + 1, ch)
                res = (1f - fb) * c000 + (fb - fr) * c001 + (fr - fg) * c101 + fg * c111
            }
        } else {
            if (fr >= fb) {
                // g > r >= b
                val c010 = c(r0, g0 + 1, b0, ch)
                val c110 = c(r0 + 1, g0 + 1, b0, ch)
                res = (1f - fg) * c000 + (fg - fr) * c010 + (fr - fb) * c110 + fb * c111
            } else if (fg >= fb) {
                // g >= b > r
                val c010 = c(r0, g0 + 1, b0, ch)
                val c011 = c(r0, g0 + 1, b0 + 1, ch)
                res = (1f - fg) * c000 + (fg - fb) * c010 + (fb - fr) * c011 + fr * c111
            } else {
                // b > g > r
                val c001 = c(r0, g0, b0 + 1, ch)
                val c011 = c(r0, g0 + 1, b0 + 1, ch)
                res = (1f - fb) * c000 + (fb - fg) * c001 + (fg - fr) * c011 + fr * c111
            }
        }
        out[ch] = res
    }
    return out
}

fun parseCubeLut(text: String): Lookup3D? {
    var size = 0
    val data = ArrayList<Float>()
    var oneD = false
    for (raw in text.lineSequence()) {
        val line = raw.trim()
        if (line.isEmpty() || line.startsWith("#")) continue
        val tokens = line.split(Regex("\\s+"))
        val head = tokens[0].uppercase()
        when {
            head == "TITLE" -> {}
            head == "LUT_3D_SIZE" -> size = tokens.getOrNull(1)?.toIntOrNull() ?: 0
            head == "LUT_1D_SIZE" -> oneD = true
            head == "DOMAIN_MIN" || head == "DOMAIN_MAX" -> {}
            else -> {
                val a = tokens.getOrNull(0)?.toFloatOrNull() ?: continue
                val b = tokens.getOrNull(1)?.toFloatOrNull() ?: continue
                val c = tokens.getOrNull(2)?.toFloatOrNull() ?: continue
                data.add(a); data.add(b); data.add(c)
            }
        }
    }
    if (oneD || size !in 2..65) return null
    val expected = size * size * size * 3
    if (data.size < expected) return null
    val floats = FloatArray(expected) { data[it].coerceIn(0f, 1f) }
    return Lookup3D(size, floats)
}

private fun buildLookup(size: Int, transform: (Float, Float, Float) -> FloatArray): Lookup3D {
    val data = FloatArray(size * size * size * 3)
    for (b in 0 until size) for (g in 0 until size) for (r in 0 until size) {
        val fr = r.toFloat() / (size - 1)
        val fg = g.toFloat() / (size - 1)
        val fb = b.toFloat() / (size - 1)
        val o = transform(fr, fg, fb)
        val idx = lut3dIndex(size, r, g, b)
        data[idx] = o[0].coerceIn(0f, 1f)
        data[idx + 1] = o[1].coerceIn(0f, 1f)
        data[idx + 2] = o[2].coerceIn(0f, 1f)
    }
    return Lookup3D(size, data)
}

private val BuiltinWarm: Lookup3D by lazy {
    buildLookup(17) { r, g, b -> floatArrayOf(r * 1.07f + 0.02f, g * 1.01f + 0.01f, b * 0.88f) }
}
private val BuiltinCool: Lookup3D by lazy {
    buildLookup(17) { r, g, b -> floatArrayOf(r * 0.90f, g * 1.01f + 0.01f, b * 1.09f + 0.03f) }
}
private val BuiltinFade: Lookup3D by lazy {
    buildLookup(17) { r, g, b ->
        val lum = 0.3f * r + 0.59f * g + 0.11f * b
        floatArrayOf(
            0.08f + (r * 0.88f + lum * 0.12f) * 0.84f,
            0.08f + (g * 0.88f + lum * 0.12f) * 0.84f,
            0.10f + (b * 0.86f + lum * 0.14f) * 0.82f,
        )
    }
}
private val BuiltinTealOrange: Lookup3D by lazy {
    buildLookup(17) { r, g, b ->
        val lum = 0.3f * r + 0.59f * g + 0.11f * b
        val sh = (1f - lum) * (1f - lum)
        val hi = lum * lum
        floatArrayOf(
            r - 0.03f * sh + 0.06f * hi,
            g + 0.02f * sh + 0.02f * hi,
            b + 0.05f * sh - 0.04f * hi,
        )
    }
}

fun lookupTableFor(lookup: LookupParams): Lookup3D? = when (lookup.lookIndex) {
    1 -> BuiltinWarm
    2 -> BuiltinCool
    3 -> BuiltinFade
    4 -> BuiltinTealOrange
    5 -> lookup.custom
    else -> null
}

private val BAYER4 = intArrayOf(0, 8, 2, 10, 12, 4, 14, 6, 3, 11, 1, 9, 15, 7, 13, 5)

// ---------------------------------------------------------------------------
// Gradient Map & Selective Color.
// ---------------------------------------------------------------------------

private val GradientPresets: List<List<Pair<Float, FloatArray>>> = listOf(
    listOf(0f to floatArrayOf(0f, 0f, 0f), 1f to floatArrayOf(1f, 1f, 1f)),
    listOf(0f to floatArrayOf(0.16f, 0.04f, 0.36f), 0.5f to floatArrayOf(0.85f, 0.25f, 0.55f), 1f to floatArrayOf(1f, 0.82f, 0.35f)),
    listOf(0f to floatArrayOf(0.02f, 0.08f, 0.35f), 0.5f to floatArrayOf(0.1f, 0.55f, 0.85f), 1f to floatArrayOf(0.78f, 0.98f, 1f)),
    listOf(0f to floatArrayOf(0.22f, 0.05f, 0.32f), 0.5f to floatArrayOf(0.95f, 0.35f, 0.22f), 1f to floatArrayOf(1f, 0.90f, 0.45f)),
    listOf(0f to floatArrayOf(0.02f, 0.12f, 0.08f), 0.55f to floatArrayOf(0.25f, 0.62f, 0.32f), 1f to floatArrayOf(0.88f, 0.96f, 0.62f)),
    listOf(0f to floatArrayOf(0.18f, 0.10f, 0.06f), 0.5f to floatArrayOf(0.72f, 0.52f, 0.32f), 1f to floatArrayOf(1f, 0.94f, 0.78f)),
)

private fun gradient(stops: List<Pair<Float, FloatArray>>, tIn: Float): FloatArray {
    val t = tIn.coerceIn(0f, 1f)
    if (stops.isEmpty()) return floatArrayOf(t, t, t)
    if (t <= stops.first().first) return stops.first().second.copyOf()
    for (i in 0 until stops.size - 1) {
        val a = stops[i]
        val b = stops[i + 1]
        if (t <= b.first) {
            val k = if (b.first > a.first) (t - a.first) / (b.first - a.first) else 0f
            return FloatArray(3) { a.second[it] + (b.second[it] - a.second[it]) * k }
        }
    }
    return stops.last().second.copyOf()
}



private fun selectiveColorWeights(c: FloatArray): FloatArray {
    val mx = max(c[0], max(c[1], c[2]))
    val mn = min(c[0], min(c[1], c[2]))
    val mid = c[0] + c[1] + c[2] - mx - mn
    fun top(i: Int) = if (c[i] >= mx) mx - mid else 0f
    fun bottom(i: Int) = if (c[i] <= mn) mid - mn else 0f
    return floatArrayOf(
        top(0), bottom(2), top(1), bottom(0), top(2), bottom(1),
        max((mn - 0.5f) * 2f, 0f),
        (1f - abs(mx - 0.5f) - abs(mn - 0.5f)).coerceIn(0f, 1f),
        max((0.5f - mx) * 2f, 0f),
    )
}

private fun selectiveColorPixel(c: FloatArray, p: SelectiveColorParams): FloatArray {
    val w = selectiveColorWeights(c)
    val delta = FloatArray(3)
    for (r in 0..8) {
        val wr = w[r]
        if (wr <= 0f) continue
        for (i in 0..2) {
            val ink = 1f - c[i].coerceIn(0f, 1f)
            val a = p.values[r * 4 + i] / 100f
            val k = p.values[r * 4 + 3] / 100f
            var d = a + k + a * k
            if (p.relative) d *= ink
            d = max(d, min(-ink, 0f)).let { min(it, max(1f - ink, 0f)) }
            delta[i] += d * wr
        }
    }
    return FloatArray(3) { (c[it] - delta[it]).coerceIn(0f, 1f) }
}

// ---------------------------------------------------------------------------
// Main adjustment dispatcher.
// ---------------------------------------------------------------------------

/**
 * Applies a PhotoCraft adjustment in the context of a single colour channel view (Photoshop /
 * PhotoCraft Channels panel): the selected channel plane is extracted, transformed and written
 * back while the other channels stay untouched. Curves use the per-channel LUT for the selected
 * plane (channel curve rounded to a whole level, then composite curve), exactly like the RGB
 * renderer, rather than feeding the extracted grayscale through the other channels' curves.
 */
fun applyPhotoAdjustForChannel(src: Bitmap, params: PhotoAdjustParams, channel: ColorChannel): Bitmap {
    if (channel == ColorChannel.Rgb) return applyPhotoAdjust(src, params)
    val ch = extractChannelBitmap(src, channel)
    val eff: Bitmap
    if (params.kind == PhotoAdjustmentKind.Curves) {
        val flat = curvesLut256(params.curveSet, params.curvePencil)
        val idx = when (channel) {
            ColorChannel.Red -> 0
            ColorChannel.Green -> 1
            ColorChannel.Blue -> 2
            ColorChannel.Rgb -> 0
        }
        val lut = flat.copyOfRange(idx * 256, idx * 256 + 256)
        eff = ch.copy(Bitmap.Config.ARGB_8888, true)
        val w = eff.width
        val h = eff.height
        val px = IntArray(w * h)
        eff.getPixels(px, 0, w, 0, 0, w, h)
        for (i in px.indices) {
            val c = px[i]
            val a = c ushr 24
            if (a == 0) continue
            val v = lut[(c ushr 16) and 0xFF].coerceIn(0, 255)
            px[i] = (a shl 24) or (v shl 16) or (v shl 8) or v
        }
        eff.setPixels(px, 0, w, 0, 0, w, h)
    } else {
        eff = applyPhotoAdjust(ch, params)
    }
    val back = writeChannelBack(src, eff, channel)
    ch.recycle()
    eff.recycle()
    return back
}

fun applyPhotoAdjust(src: Bitmap, params: PhotoAdjustParams): Bitmap {
    val w = src.width
    val h = src.height
    val out = src.copy(Bitmap.Config.ARGB_8888, true)
    if (w <= 0 || h <= 0) return out
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    val work = pixels.copyOf()

    fun mapWithLut(lut: IntArray) {
        for (i in work.indices) {
            val c = work[i]
            val a = c ushr 24
            if (a == 0) continue
            val r = lut[(c ushr 16) and 0xFF]
            val g = lut[(c ushr 8) and 0xFF]
            val b = lut[c and 0xFF]
            work[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    fun mapPerChannelLuts(red: IntArray, green: IntArray, blue: IntArray) {
        for (i in work.indices) {
            val c = work[i]
            val a = c ushr 24
            if (a == 0) continue
            val r = red[(c ushr 16) and 0xFF]
            val g = green[(c ushr 8) and 0xFF]
            val b = blue[c and 0xFF]
            work[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    fun mapRgb(transform: (FloatArray) -> FloatArray) {
        val tmp = FloatArray(3)
        for (i in work.indices) {
            val c = work[i]
            val a = c ushr 24
            if (a == 0) continue
            tmp[0] = ((c ushr 16) and 0xFF) / 255f
            tmp[1] = ((c ushr 8) and 0xFF) / 255f
            tmp[2] = (c and 0xFF) / 255f
            val o = transform(tmp)
            val r = (o[0].coerceIn(0f, 1f) * 255f).roundToInt()
            val g = (o[1].coerceIn(0f, 1f) * 255f).roundToInt()
            val b = (o[2].coerceIn(0f, 1f) * 255f).roundToInt()
            work[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
    }

    when (params.kind) {
        PhotoAdjustmentKind.BrightnessContrast -> mapWithLut(brightnessContrastLut(params.bc))
        PhotoAdjustmentKind.Levels -> mapPerChannelLuts(
            levelsLut256(params.levels, 0),
            levelsLut256(params.levels, 1),
            levelsLut256(params.levels, 2),
        )
        PhotoAdjustmentKind.Curves -> {
            val flat = curvesLut256(params.curveSet, params.curvePencil)
            mapPerChannelLuts(
                flat.copyOfRange(0, 256),
                flat.copyOfRange(256, 512),
                flat.copyOfRange(512, 768),
            )
        }
        PhotoAdjustmentKind.Exposure -> mapWithLut(exposureLut(params.exposure))
        PhotoAdjustmentKind.Vibrance -> {
            val p = params.vibrance
            mapRgb { vibrancePixel(it.copyOf(), p.vibrance, p.saturation, p.temperature, p.tint) }
        }
        PhotoAdjustmentKind.HueSaturation -> {
            val p = params.hueSat
            val table = if (!p.colorize && p.ranges.any { !it.isNeutral }) hueRangeTables(p.ranges) else null
            mapRgb { hueSatPixel(it.copyOf(), p, table) }
        }
        PhotoAdjustmentKind.ColorBalance -> {
            val p = params.colorBalance
            val curves = Array(3) { ch ->
                BalanceCurve(p.shadows.toFloatArray(), p.midtones.toFloatArray(), p.highlights.toFloatArray(), p.preserveLuminosity, ch)
            }
            mapRgb { c ->
                FloatArray(3) { ch -> curves[ch].eval(c[ch]) }
            }
        }
        PhotoAdjustmentKind.BlackWhite -> {
            val weights = params.blackWhite.toFloatArray()
            val tint = floatArrayOf(0.94f, 0.84f, 0.70f)
            val tintOn = params.blackWhiteTint
            mapRgb { c ->
                val gray = blackWhiteGray(c, weights).coerceIn(0f, 1f)
                if (!tintOn) floatArrayOf(gray, gray, gray)
                else setLum(tint.copyOf(), 0.3f * tint[0] + 0.59f * tint[1] + 0.11f * tint[2]).let { _ ->
                    val lumTint = 0.3f * tint[0] + 0.59f * tint[1] + 0.11f * tint[2]
                    val d = gray - lumTint
                    val o = floatArrayOf(tint[0] + d, tint[1] + d, tint[2] + d)
                    val lumO = 0.3f * o[0] + 0.59f * o[1] + 0.11f * o[2]
                    val n = minOf(o[0], o[1], o[2])
                    val x = maxOf(o[0], o[1], o[2])
                    if (n < 0f && lumO - n > 1e-6f) for (i in 0..2) o[i] = lumO + (o[i] - lumO) * lumO / (lumO - n)
                    if (x > 1f && x - lumO > 1e-6f) for (i in 0..2) o[i] = lumO + (o[i] - lumO) * (1f - lumO) / (x - lumO)
                    FloatArray(3) { o[it].coerceIn(0f, 1f) }
                }
            }
        }
        PhotoAdjustmentKind.PhotoFilter -> {
            val color = PhotoFilterColors.getOrElse(params.photoFilterColor) { PhotoFilterColors[0] }
            val matrix = photoFilterMatrix(color, params.photoFilterDensity)
            val preserve = params.photoFilterPreserve
            mapRgb { c ->
                val lin = FloatArray(3) { srgbToLinear(c[it]) }
                val mixed = mat3Apply(matrix, lin)
                val encoded = FloatArray(3) { linearToSrgb(mixed[it].coerceIn(0f, 1f)) }
                if (preserve) setLum(encoded, 0.3f * c[0] + 0.59f * c[1] + 0.11f * c[2])
                else encoded.map { it.coerceIn(0f, 1f) }.toFloatArray()
            }
        }
        PhotoAdjustmentKind.ChannelMixer -> {
            val p = params.mixer
            val m = Array(3) { r -> FloatArray(4) { c -> p.matrix[r][c] / 100f } }
            mapRgb { c ->
                fun mix(row: FloatArray): Float = row[0] * c[0] + row[1] * c[1] + row[2] * c[2] + row[3]
                if (p.monochrome) {
                    val g = mix(m[0]).coerceIn(0f, 1f)
                    floatArrayOf(g, g, g)
                } else {
                    floatArrayOf(mix(m[0]).coerceIn(0f, 1f), mix(m[1]).coerceIn(0f, 1f), mix(m[2]).coerceIn(0f, 1f))
                }
            }
        }
        PhotoAdjustmentKind.ColorLookup -> {
            val table = lookupTableFor(params.lookup)
            if (table != null) {
                val tetra = params.lookup.tetrahedral
                val dither = params.lookup.dither
                for (i in work.indices) {
                    val c = work[i]
                    val a = c ushr 24
                    if (a == 0) continue
                    val x = i % w
                    val y = i / w
                    val offs = if (dither) (((BAYER4[(y and 3) * 4 + (x and 3)] + 0.5f) / 16f) - 0.5f) / 255f else 0f
                    val r = ((c ushr 16) and 0xFF) / 255f + offs
                    val g = ((c ushr 8) and 0xFF) / 255f + offs
                    val b = (c and 0xFF) / 255f + offs
                    val o = lut3dSample(table, r, g, b, tetra)
                    val rr = (o[0].coerceIn(0f, 1f) * 255f).roundToInt()
                    val gg = (o[1].coerceIn(0f, 1f) * 255f).roundToInt()
                    val bb = (o[2].coerceIn(0f, 1f) * 255f).roundToInt()
                    work[i] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
                }
            }
        }
        PhotoAdjustmentKind.Invert -> {
            for (i in work.indices) {
                val c = work[i]
                val a = c ushr 24
                if (a == 0) continue
                val r = 255 - ((c ushr 16) and 0xFF)
                val g = 255 - ((c ushr 8) and 0xFF)
                val b = 255 - (c and 0xFF)
                work[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        PhotoAdjustmentKind.Posterize -> {
            val n = params.posterizeLevels
            val lut = IntArray(256) { k ->
                (posterizeValue(k / 255f, n) * 255f).roundToInt().coerceIn(0, 255)
            }
            mapWithLut(lut)
        }
        PhotoAdjustmentKind.Threshold -> {
            val t = params.thresholdLevel.roundToInt()
            val limit = 100f * t - 50f
            for (i in work.indices) {
                val c = work[i]
                val a = c ushr 24
                if (a == 0) continue
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                val sum = 30f * r + 59f * g + 11f * b
                val v = if (sum > limit) 255 else 0
                work[i] = (a shl 24) or (v shl 16) or (v shl 8) or v
            }
        }
        PhotoAdjustmentKind.GradientMap -> {
            val p = params.gradient
            val stops = GradientPresets.getOrElse(p.preset) { GradientPresets[0] }
            val rev = p.reverse
            val dither = p.dither
            for (i in work.indices) {
                val c = work[i]
                val a = c ushr 24
                if (a == 0) continue
                val r = ((c ushr 16) and 0xFF) / 255f
                val g = ((c ushr 8) and 0xFF) / 255f
                val b = (c and 0xFF) / 255f
                var t = 0.3f * r + 0.59f * g + 0.11f * b
                if (rev) t = 1f - t
                if (dither) {
                    val x = i % w
                    val y = i / w
                    t += (((BAYER4[(y and 3) * 4 + (x and 3)] + 0.5f) / 16f) - 0.5f) / 255f
                }
                val o = gradient(stops, t)
                val rr = (o[0].coerceIn(0f, 1f) * 255f).roundToInt()
                val gg = (o[1].coerceIn(0f, 1f) * 255f).roundToInt()
                val bb = (o[2].coerceIn(0f, 1f) * 255f).roundToInt()
                work[i] = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
            }
        }
        PhotoAdjustmentKind.SelectiveColor -> {
            val p = params.selective
            mapRgb { selectiveColorPixel(it.copyOf(), p) }
        }
    }
    out.setPixels(work, 0, w, 0, 0, w, h)
    return out
}

fun computeHistogram(src: Bitmap, channel: ColorChannel, bins: Int = 64): IntArray {
    val n = bins.coerceAtLeast(2)
    val hist = IntArray(n)
    val w = src.width
    val h = src.height
    if (w <= 0 || h <= 0) return hist
    val pixels = IntArray(w * h)
    src.getPixels(pixels, 0, w, 0, 0, w, h)
    for (c in pixels) {
        val a = c ushr 24
        if (a == 0) continue
        val r = (c ushr 16) and 0xFF
        val g = (c ushr 8) and 0xFF
        val b = c and 0xFF
        val v = when (channel) {
            ColorChannel.Rgb -> (0.30f * r + 0.59f * g + 0.11f * b).roundToInt()
            ColorChannel.Red -> r
            ColorChannel.Green -> g
            ColorChannel.Blue -> b
        }.coerceIn(0, 255)
        val bin = (v * n / 256).coerceIn(0, n - 1)
        hist[bin]++
    }
    return hist
}

// ---------------------------------------------------------------------------
// PhotoCraft / Photoshop tone pickers (Set Black / Neutral Gray / White Point)
// Ported from photocraft engine-core adjust_params.rs (levels_eyedropper,
// curves_eyedropper, set_levels_input, set_levels_gamma, move_curve_endpoint,
// anchor_curve, inverse_master_target). Samples are linear display RGB 0..1.
// ---------------------------------------------------------------------------

enum class TonePicker { Black, Gray, White }

private const val LEVELS_MIN_RANGE = 2f / 255f
private const val CURVE_DUPLICATE_DISTANCE = 0.5f / 255f
private const val PICKER_MAX_CURVE_POINTS = 19

private fun rgbLuma709(r: Float, g: Float, b: Float): Float = r * 0.2126f + g * 0.7152f + b * 0.0722f

/** Output of a single Levels channel for an input sample in 0..1 (compositor's Levels curve). */
fun levelsChannelOutputAt(ch: LevelsChannel, sample: Float): Float = levelsQ(ch, sample)

private fun setLevelsInput(ch: LevelsChannel, sample: Float, black: Boolean): LevelsChannel {
    val inB = ch.inBlack / 255f
    val inW = ch.inWhite / 255f
    return if (black) {
        val nb = sample.coerceIn(0f, 1f - LEVELS_MIN_RANGE)
        val nw = max(inW, nb + LEVELS_MIN_RANGE).coerceAtMost(1f)
        ch.copy(inBlack = nb * 255f, inWhite = nw * 255f)
    } else {
        val nw = sample.coerceIn(LEVELS_MIN_RANGE, 1f)
        val nb = min(inB, nw - LEVELS_MIN_RANGE).coerceAtLeast(0f)
        ch.copy(inBlack = nb * 255f, inWhite = nw * 255f)
    }
}

private fun setLevelsGamma(ch: LevelsChannel, sample: Float, target: Float): LevelsChannel {
    val u = (sample - ch.inBlack / 255f) / max(ch.inWhite / 255f - ch.inBlack / 255f, 1e-6f)
    val span = (ch.outWhite - ch.outBlack) / 255f
    val t = (target - ch.outBlack / 255f) / span
    if (!(u > 0f && u < 1f) || abs(span) < 1e-6f || !(t > 0f && t < 1f)) return ch
    val ob = ch.outBlack / 255f
    fun reached(gamma: Float): Float = (levelsQ(ch.copy(gamma = gamma), sample) - ob) / span
    var lo = ln(0.01f)
    var hi = ln(9.99f)
    repeat(40) {
        val mid = (lo + hi) / 2f
        if (reached(exp(mid)) < t) lo = mid else hi = mid
    }
    return ch.copy(gamma = exp((lo + hi) / 2f).coerceIn(0.01f, 9.99f))
}

/** Photoshop/PhotoCraft Levels eyedroppers on all three per-channel records (master kept). */
fun applyLevelsTonePicker(set: LevelsSet, picker: TonePicker, r: Float, g: Float, b: Float): LevelsSet {
    val samples = floatArrayOf(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    val target = rgbLuma709(samples[0], samples[1], samples[2])
    fun apply(ch: LevelsChannel, s: Float): LevelsChannel = when (picker) {
        TonePicker.Black -> setLevelsInput(ch, s, black = true)
        TonePicker.White -> setLevelsInput(ch, s, black = false)
        TonePicker.Gray -> setLevelsGamma(ch, s, target)
    }
    return set.copy(
        red = apply(set.red, samples[0]),
        green = apply(set.green, samples[1]),
        blue = apply(set.blue, samples[2]),
    )
}

private fun serializedCurveCoord(v: Float): Float {
    val hundredths = (v.coerceIn(0f, 1f) * 255f * 100f).roundToInt() / 100f
    return hundredths / 255f
}

private fun curveSurvivesRoundTrip(points: List<CurvePoint>, input: Float, output: Float): Boolean {
    if (points.size > PICKER_MAX_CURVE_POINTS) return false
    val sorted = points.sortedBy { it.x }
    var prev = -10f
    for (p in sorted) {
        val x = serializedCurveCoord(p.x)
        if (x - prev < CURVE_DUPLICATE_DISTANCE - 1e-7f) return false
        prev = x
    }
    val qx = serializedCurveCoord(input)
    val qy = serializedCurveCoord(output)
    return sorted.any {
        abs(serializedCurveCoord(it.x) - qx) < 1e-6f && abs(serializedCurveCoord(it.y) - qy) < 1e-6f
    }
}

/** PhotoCraft move_curve_endpoint: shifts every input toward the sampled black/white point. */
private fun moveCurveEndpoint(points: List<CurvePoint>, sample: Float, black: Boolean): List<CurvePoint> {
    val s = sample.coerceIn(0f, 1f)
    val base = points.sortedBy { it.x }.toMutableList()
    if (base.isEmpty()) return base
    val cand = base.map { it.copy(corner = false) }.toMutableList()
    if (black) {
        for (i in cand.indices) cand[i] = cand[i].copy(x = s + cand[i].x * (1f - s))
        cand[0] = cand[0].copy(x = s, y = 0f)
    } else {
        for (i in cand.indices) cand[i] = cand[i].copy(x = cand[i].x * s)
        cand[cand.lastIndex] = cand[cand.lastIndex].copy(x = s, y = 1f)
    }
    if (curveSurvivesRoundTrip(cand, s, if (black) 0f else 1f)) return cand
    // Scaling collapsed points: keep positions and make the two points nearest the endpoint
    // a target plateau (PhotoCraft fallback).
    if (black) {
        for (i in (base.size - 2).coerceAtLeast(0) until base.size) base[i] = base[i].copy(y = 0f)
    } else {
        for (i in 0 until minOf(2, base.size)) base[i] = base[i].copy(y = 1f)
    }
    return base
}

/** PhotoCraft anchor_curve: places or moves a point at [input] with [output]. */
private fun anchorCurve(points: List<CurvePoint>, input: Float, output: Float): List<CurvePoint> {
    val x = input.coerceIn(0f, 1f)
    val y = output.coerceIn(0f, 1f)
    val cand = points.sortedBy { it.x }.map { it.copy(corner = false) }.toMutableList()
    val existing = cand.indexOfFirst { abs(it.x - x) < CURVE_DUPLICATE_DISTANCE }
    if (existing >= 0) {
        cand[existing] = CurvePoint(x, y)
    } else if (cand.size < PICKER_MAX_CURVE_POINTS) {
        cand.add(CurvePoint(x, y))
    } else {
        var best = -1
        var bestD = Float.MAX_VALUE
        for (i in 1 until cand.size - 1) {
            val d = abs(cand[i].x - x)
            if (d < bestD) { bestD = d; best = i }
        }
        if (best >= 0) cand[best] = CurvePoint(x, y)
    }
    val sorted = cand.sortedBy { it.x }
    if (curveSurvivesRoundTrip(sorted, x, y)) return sorted
    // Bracketing pair becomes a neutral plateau (PhotoCraft keeps positions if the anchor
    // cannot be represented next to a sub-half-level neighbour).
    val out = points.sortedBy { it.x }.map { it.copy(corner = false) }.toMutableList()
    if (out.size < 2) return out
    val last = out.lastIndex
    var split = out.indexOfFirst { it.x >= x }
    if (split < 0) split = out.size
    var lower = (split - 1).coerceIn(0, last)
    var upper = split.coerceIn(0, last)
    if (lower == upper) {
        if (upper < last) upper++ else lower = (lower - 1).coerceAtLeast(0)
    }
    out[lower] = out[lower].copy(y = y)
    out[upper] = out[upper].copy(y = y)
    return out
}

private fun inverseMasterTarget(master: List<CurvePoint>, target: Float): Float {
    if (isIdentityCurve(master)) return target
    val lut = curveSamples(master, 256)
    var bestInput = target
    var bestError = Float.MAX_VALUE
    for (i in lut.indices) {
        val err = abs(lut[i] - target)
        if (err < bestError) { bestError = err; bestInput = i / 255f }
    }
    return bestInput
}

/** Photoshop/PhotoCraft Curves eyedroppers on the RGB channel curves (master kept, endpoints move). */
fun applyCurvesTonePicker(set: CurveSet, picker: TonePicker, r: Float, g: Float, b: Float): CurveSet {
    val sr = r.coerceIn(0f, 1f); val sg = g.coerceIn(0f, 1f); val sb = b.coerceIn(0f, 1f)
    return when (picker) {
        TonePicker.Black, TonePicker.White -> {
            val black = picker == TonePicker.Black
            val master = set.master.sortedBy { it.x }.toMutableList()
            if (master.isNotEmpty()) {
                val idx = if (black) 0 else master.lastIndex
                master[idx] = master[idx].copy(y = if (black) 0f else 1f)
            }
            set.copy(
                master = master,
                red = moveCurveEndpoint(set.red, sr, black),
                green = moveCurveEndpoint(set.green, sg, black),
                blue = moveCurveEndpoint(set.blue, sb, black),
            )
        }
        TonePicker.Gray -> {
            val target = inverseMasterTarget(set.master, rgbLuma709(sr, sg, sb))
            set.copy(
                red = anchorCurve(set.red, sr, target),
                green = anchorCurve(set.green, sg, target),
                blue = anchorCurve(set.blue, sb, target),
            )
        }
    }
}
