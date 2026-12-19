package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs
import kotlin.math.roundToInt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewFeaturesTest {

    private fun bitmap(w: Int, h: Int, color: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun apply(src: Bitmap, p: PhotoAdjustParams): Bitmap = applyPhotoAdjust(src, p)

    private fun assertNear(message: String = "", expected: Int, actual: Int, tol: Int) {
        assertTrue("$message expected $expected±$tol but was $actual", abs(expected - actual) <= tol)
    }

    // ---- Curves: endpoint clipping, corner, pencil, presets -----------------

    @Test fun curveEndpointsClipInputRangeBothWays() {
        val clipped = listOf(CurvePoint(0.25f, 0.10f), CurvePoint(0.75f, 0.90f))
        val samples = curveSamples(clipped, 101)
        assertEquals(0.10f, samples[0], 1e-3f)   // input 0 → below black clip → flat at left Y
        assertEquals(0.10f, samples[25], 1e-3f)  // input 0.25 → still flat
        assertEquals(0.90f, samples[75], 1e-3f)  // input 0.75
        assertEquals(0.90f, samples[100], 1e-3f) // input 1 → above white clip → flat at right Y

        val p = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = CurveSet(master = clipped))
        val black = apply(bitmap(1, 1, Color.rgb(0, 0, 0)), p)
        val white = apply(bitmap(1, 1, Color.rgb(255, 255, 255)), p)
        val mid = apply(bitmap(1, 1, Color.rgb(128, 128, 128)), p)
        assertNear("black below clipped input maps to 0.10", 26, Color.red(black.getPixel(0, 0)), 1)
        assertNear("white above clipped input maps to 0.90", 230, Color.red(white.getPixel(0, 0)), 1)
        assertNear("mid stays near identity", 128, Color.red(mid.getPixel(0, 0)), 3)
        black.recycle(); white.recycle(); mid.recycle()
    }

    @Test fun curveSamplerIsPhotoCraftNaturalCubicSpline() {
        // PhotoCraft compose::adjust::curve_samples is a natural cubic spline clamped to 0..1: unlike
        // a monotone cubic it may swing between close points (here level 203 hits 1.0 then falls
        // back to the point at level 204 = 250/255).
        val pts = listOf(
            CurvePoint(0f, 0f), CurvePoint(153 / 255f, 5 / 255f), CurvePoint(173 / 255f, 245 / 255f),
            CurvePoint(204 / 255f, 250 / 255f), CurvePoint(1f, 1f),
        )
        val s = curveSamples(pts, 256)
        assertEquals(256, s.size)
        for (v in s) assertTrue("samples stay clamped in 0..1 but got $v", v in 0f..1f)
        // Interpolates every control point at its whole input level.
        assertTrue(abs(s[0] - 0f) < 1e-4f)
        assertTrue(abs(s[153] - 5 / 255f) < 1e-3f)
        assertTrue(abs(s[173] - 245 / 255f) < 1e-3f)
        assertTrue(abs(s[202] - 1f) < 1e-3f)
        assertTrue(abs(s[204] - 250 / 255f) < 1e-3f)
        assertTrue("natural spline dips after its overshoot", s[202] > s[204] + 0.01f)
        assertTrue(abs(s[255] - 1f) < 1e-4f)
    }

    @Test fun cornerPointBreaksSplineIntoIndependentRuns() {
        val smooth = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.9f), CurvePoint(1f, 1f))
        val corner = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.9f, corner = true), CurvePoint(1f, 1f))
        val a = curveSamples(smooth, 101)
        val b = curveSamples(corner, 101)
        var maxDiff = 0f
        for (i in a.indices) maxDiff = maxOf(maxDiff, abs(a[i] - b[i]))
        assertTrue("corner must change the interpolation around the point", maxDiff > 0.005f)
        assertEquals("the control point itself is unchanged", a[50], b[50], 1e-4f)
        assertEquals(0f, b[0], 1e-4f)
        assertEquals(1f, b[100], 1e-4f)
    }

    @Test fun controllerCurveEndpointsMoveHorizontallyWithStableGrid() {
        val c = ImageEditorController(RuntimeEnvironment.getApplication(), CoroutineScope(Dispatchers.Unconfined + Job()))
        c.openCurveEditor(ColorChannel.Rgb)
        c.moveCurvePoint(0, 0.4f, 0.1f)
        assertEquals(0.4f, c.photoAdjust.curveSet.master.first().x, 1e-4f)
        c.moveCurvePoint(c.photoAdjust.curveSet.master.lastIndex, 0.8f, 0.9f)
        assertEquals(0.8f, c.photoAdjust.curveSet.master.last().x, 1e-4f)
        // Endpoints respect the minimum gap and stay in 0..1.
        c.moveCurvePoint(0, 0.95f, 0.1f)
        assertTrue(c.photoAdjust.curveSet.master.first().x <= 0.8f - MIN_CURVE_GAP + 1e-4f)
        c.moveCurvePoint(0, -1f, 0.2f)
        assertEquals(0f, c.photoAdjust.curveSet.master.first().x, 1e-4f)
        c.moveCurvePoint(c.photoAdjust.curveSet.master.lastIndex, 2f, 0.8f)
        assertEquals(1f, c.photoAdjust.curveSet.master.last().x, 1e-4f)

        // Numeric Input/Output setters move the selected point.
        c.setCurvePointInput(0, 0.2f)
        c.setCurvePointOutput(0, 0.3f)
        assertEquals(0.2f, c.photoAdjust.curveSet.master[0].x, 1e-4f)
        assertEquals(77 / 255f, c.photoAdjust.curveSet.master[0].y, 1e-5f)

        // Interior points can carry a Corner flag.
        c.addCurvePoint(0.5f, 0.7f)
        val mid = c.selectedCurvePoint
        c.setCurvePointCorner(mid, true)
        assertTrue(c.photoAdjust.curveSet.master[mid].corner)
        c.setCurvePointCorner(mid, false)
        assertFalse(c.photoAdjust.curveSet.master[mid].corner)

        // PhotoCraft CurveRules: points snap to whole levels; a press within 2 levels of an
        // existing point selects it instead of adding a duplicate; moving out removes interior.
        c.resetCurrentCurve()
        c.addCurvePoint(0.5f, 0.7f)
        val midIdx = c.selectedCurvePoint
        assertEquals(128 / 255f, c.photoAdjust.curveSet.master[midIdx].x, 1e-5f)
        assertEquals(179 / 255f, c.photoAdjust.curveSet.master[midIdx].y, 1e-5f)
        val countBefore = c.photoAdjust.curveSet.master.size
        c.addCurvePoint(129 / 255f, 0.2f)
        assertEquals(countBefore, c.photoAdjust.curveSet.master.size)
        assertEquals(midIdx, c.selectedCurvePoint)
        c.removeCurvePointAt(midIdx)
        assertEquals(2, c.photoAdjust.curveSet.master.size)
        assertEquals(-1, c.selectedCurvePoint)
        c.resetCurrentCurve()

        // Up to 16 control points; extra additions are rejected and report a hint.
        c.resetCurrentCurve()
        var x = 0.04f
        while (c.photoAdjust.curveSet.master.size < MAX_CURVE_POINTS && x < 0.99f) {
            c.addCurvePoint(x, 0.5f)
            x += 0.06f
        }
        assertEquals(MAX_CURVE_POINTS, c.photoAdjust.curveSet.master.size)
        val before = c.photoAdjust.curveSet.master.size
        c.addCurvePoint(0.5f, 0.9f)
        assertEquals(before, c.photoAdjust.curveSet.master.size)
        assertNotNull(c.message)
    }

    @Test fun pencilModeDrawsSmoothsConvertsAndPresetsPersist() {
        val c = ImageEditorController(RuntimeEnvironment.getApplication(), CoroutineScope(Dispatchers.Unconfined + Job()))
        c.openCurveEditor(ColorChannel.Rgb)
        c.setCurvePencilMode(true)
        assertTrue(c.photoAdjust.curvePencil)
        assertNotNull("entering pencil mode seeds an identity ramp", c.photoAdjust.curveSet.masterPencil)
        c.beginCurvePencilStroke()
        c.drawCurvePencil(0.25f, 0.8f)
        c.drawCurvePencil(0.75f, 0.8f)
        c.endCurvePencilStroke()
        val map = c.photoAdjust.curveSet.masterPencil!!
        assertTrue(map[map.size / 2] > 0.75f)
        assertFalse(c.photoAdjust.curveSet.isIdentity)

        // Pencil ramp is actually used for pixel output while in pencil mode.
        val out = apply(
            bitmap(1, 1, Color.rgb(128, 128, 128)),
            PhotoAdjustParams(curvePencil = true, curveSet = c.photoAdjust.curveSet),
        )
        assertTrue(Color.red(out.getPixel(0, 0)) > 185)
        out.recycle()

        val beforeSmooth = map.toList()
        c.smoothCurvePencil()
        assertTrue(c.photoAdjust.curveSet.masterPencil != beforeSmooth)

        c.fitCurvePointsFromPencil()
        assertFalse(c.photoAdjust.curvePencil)
        assertTrue("fitted points include the plateau", c.photoAdjust.curveSet.master.size >= 4)

        // Built-in preset + user preset save/load/delete.
        c.applyCurvePreset(CurvePresetKind.Contrast)
        assertTrue(c.photoAdjust.curveSet.master.any { abs(it.x - 0.25f) < 1e-3f && abs(it.y - 0.17f) < 1e-3f })
        c.saveCurvePreset("mine")
        assertEquals(1, c.curvePresets.size)
        c.resetCurrentCurve()
        assertTrue(c.photoAdjust.curveSet.isIdentity)
        c.loadCurvePreset(0)
        assertFalse(c.photoAdjust.curveSet.isIdentity)
        c.deleteCurvePreset(0)
        assertTrue(c.curvePresets.isEmpty())
    }

    // ---- Levels Auto + histogram ------------------------------------------

    @Test fun levelsAutoMatchesPhotoCraftClipRule() {
        val counts = IntArray(256)
        for (i in 0..4) counts[i] = 1
        counts[100] = 1000
        for (i in 250..254) counts[i] = 1
        val before = LevelsChannel(inBlack = 12f, inWhite = 240f, gamma = 1.8f, outBlack = 20f, outWhite = 230f)
        val auto = autoLevelsFor(before, counts)
        assertEquals(1f, auto.inBlack, 1e-4f)
        assertEquals(253f, auto.inWhite, 1e-4f)
        assertEquals(1f, auto.gamma, 1e-4f)
        assertEquals("output range preserved", 20f, auto.outBlack, 1e-4f)
        assertEquals("output range preserved", 230f, auto.outWhite, 1e-4f)
        // Empty histogram leaves the channel untouched.
        assertEquals(before, autoLevelsFor(before, IntArray(256)))
        // 256-bin histogram helper works for every channel.
        val h = computeHistogram(bitmap(4, 4, Color.rgb(10, 20, 30)), ColorChannel.Blue, 256)
        assertEquals(16, h.sum())
        assertEquals(16, h[30])
    }

    // ---- Hue/Saturation six colour ranges ----------------------------------

    @Test fun hueRangeWeightsWrapAndDefaultSectors() {
        val red = HueRangeParams.neutral(0)
        assertEquals(listOf(-45f, -15f, 15f, 45f), red.bounds)
        assertEquals(1f, red.weight(0f), 1e-4f)
        assertEquals(0.5f, red.weight(-30f), 1e-3f)   // wrapped left fade-in
        assertEquals(25f / 30f, red.weight(20f), 1e-3f) // right fade-out
        assertEquals(0f, red.weight(90f), 1e-4f)
        val yellow = HueRangeParams.neutral(1)
        assertEquals(1f, yellow.weight(60f), 1e-4f)
        assertTrue(yellow.weight(15f) <= 1e-4f)
    }

    @Test fun hueRangeSaturationAndLightnessMatchReferenceExamples() {
        // Master -50 saturation + Reds -50 saturation leaves a quarter of red's saturation.
        val redRanges = HueRangeParams.defaults().toMutableList()
        redRanges[0] = redRanges[0].copy(saturation = -50f)
        val red = apply(
            bitmap(1, 1, Color.rgb(255, 0, 0)),
            PhotoAdjustParams(
                kind = PhotoAdjustmentKind.HueSaturation,
                hueSat = HueSaturationParams(saturation = -50f, ranges = redRanges),
            ),
        ).getPixel(0, 0)
        assertNear("red", 159, Color.red(red), 2)
        assertNear("green", 95, Color.green(red), 2)
        assertNear("blue", 95, Color.blue(red), 2)

        // Blues +50 Lightness moves channels towards the brightest channel.
        val blueRanges = HueRangeParams.defaults().toMutableList()
        blueRanges[4] = blueRanges[4].copy(lightness = 50f)
        val blue = apply(
            bitmap(1, 1, Color.rgb(0, 29, 115)),
            PhotoAdjustParams(
                kind = PhotoAdjustmentKind.HueSaturation,
                hueSat = HueSaturationParams(ranges = blueRanges),
            ),
        ).getPixel(0, 0)
        assertNear("red", 57, Color.red(blue), 2)
        assertNear("green", 71, Color.green(blue), 2)
        assertNear("blue", 115, Color.blue(blue), 1)

        // Colorize ignores the six colour ranges.
        val tintedRanges = HueRangeParams.defaults().toMutableList()
        tintedRanges[0] = tintedRanges[0].copy(lightness = 80f, hue = 90f)
        val a = apply(
            bitmap(1, 1, Color.rgb(200, 120, 80)),
            PhotoAdjustParams(
                kind = PhotoAdjustmentKind.HueSaturation,
                hueSat = HueSaturationParams(hue = 120f, saturation = 40f, colorize = true),
            ),
        )
        val b = apply(
            bitmap(1, 1, Color.rgb(200, 120, 80)),
            PhotoAdjustParams(
                kind = PhotoAdjustmentKind.HueSaturation,
                hueSat = HueSaturationParams(hue = 120f, saturation = 40f, colorize = true, ranges = tintedRanges),
            ),
        )
        assertEquals(a.getPixel(0, 0), b.getPixel(0, 0))
    }

    // ---- Layer transforms ---------------------------------------------------

    @Test fun layerTransformFlipsRotatesAndScalesInCanvas() {
        val src = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        src.setPixel(0, 0, Color.RED)
        src.setPixel(1, 0, Color.GREEN)
        src.setPixel(0, 1, Color.BLUE)
        src.setPixel(1, 1, Color.YELLOW)

        val flipped = transformLayerBitmap(src, LayerTransformOp.FlipHorizontal)
        assertEquals(2, flipped.width); assertEquals(2, flipped.height)
        assertEquals(Color.GREEN, flipped.getPixel(0, 0))
        assertEquals(Color.RED, flipped.getPixel(1, 0))
        assertEquals(Color.YELLOW, flipped.getPixel(0, 1))
        assertEquals(Color.BLUE, flipped.getPixel(1, 1))

        val rotated = transformLayerBitmap(src, LayerTransformOp.Rotate90CW)
        assertEquals(Color.BLUE, rotated.getPixel(0, 0))
        assertEquals(Color.RED, rotated.getPixel(1, 0))
        assertEquals(Color.YELLOW, rotated.getPixel(0, 1))
        assertEquals(Color.GREEN, rotated.getPixel(1, 1))
        val back = transformLayerBitmap(rotated, LayerTransformOp.Rotate90CCW)
        assertEquals(Color.RED, back.getPixel(0, 0))
        assertEquals(Color.GREEN, back.getPixel(1, 0))
        assertEquals(Color.BLUE, back.getPixel(0, 1))
        assertEquals(Color.YELLOW, back.getPixel(1, 1))

        val solid = bitmap(4, 4, Color.RED)
        val half = transformLayerBitmap(solid, LayerTransformOp.ScaleHalf)
        assertEquals(4, half.width); assertEquals(4, half.height)
        assertEquals("corner outside the 50% content is transparent", 0, Color.alpha(half.getPixel(0, 0)))
        assertEquals(255, Color.alpha(half.getPixel(2, 2)))
        assertEquals(255, Color.red(half.getPixel(2, 2)))
        flipped.recycle(); rotated.recycle(); solid.recycle(); half.recycle(); src.recycle()
    }

    // ---- Export formats / quality ------------------------------------------

    @Test fun exportEncodersProduceValidPngJpgAndWebp() {
        assertEquals(".webp", ExportFormat.Webp.extension)
        assertEquals("image/webp", ExportFormat.Webp.mime)
        assertEquals(100, exportQualityFor(ExportFormat.Png, 35))
        assertEquals(35, exportQualityFor(ExportFormat.Jpg, 35))
        assertEquals(10, exportQualityFor(ExportFormat.Webp, 5))
        assertEquals(100, exportQualityFor(ExportFormat.Webp, 200))

        val bmp = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        for (y in 0 until 16) for (x in 0 until 16) {
            bmp.setPixel(x, y, Color.rgb(x * 16, y * 16, (x + y) * 8))
        }
        val png = compressBitmapToBytes(bmp, ExportFormat.Png)
        assertTrue(png.size > 8)
        assertEquals(0x89.toByte(), png[0]); assertEquals('P'.code.toByte(), png[1])
        assertNotNull(BitmapFactory.decodeByteArray(png, 0, png.size))

        val jpg = compressBitmapToBytes(bmp, ExportFormat.Jpg, 80)
        assertEquals(0xFF.toByte(), jpg[0]); assertEquals(0xD8.toByte(), jpg[1])
        assertNotNull(BitmapFactory.decodeByteArray(jpg, 0, jpg.size))

        val webp = compressBitmapToBytes(bmp, ExportFormat.Webp, 80)
        assertTrue("webp output must not be empty", webp.size > 12)
        assertEquals('R'.code.toByte(), webp[0])
        assertEquals('I'.code.toByte(), webp[1])
        assertEquals('F'.code.toByte(), webp[2])
        assertEquals('F'.code.toByte(), webp[3])
        assertEquals('W'.code.toByte(), webp[8])
        assertEquals('E'.code.toByte(), webp[9])
        assertEquals('B'.code.toByte(), webp[10])
        assertEquals('P'.code.toByte(), webp[11])
        val decoded = BitmapFactory.decodeByteArray(webp, 0, webp.size)
        assertNotNull("decoder must accept the encoded WebP", decoded)
        assertEquals(16, decoded!!.width)
        assertEquals(16, decoded.height)
        bmp.recycle()
    }

    // ---- 0.8.9: Krita selection Border/Smooth + Image Toolbox WeightResize/ImageCutter ----

    @Test fun selelectionBorderAndSmoothModes() {
        val mask = buildSelectionMask(40, 40, 0.25f, 0.25f, 0.6f, 0.6f, SelectionShape.Rectangle)
        val border = modifySelectionMask(mask, 2, SelectionModeEdit.Border)
        assertTrue("just outside the original rect is in the border ring", Color.alpha(border.getPixel(9, 15)) > 200)
        assertEquals("inside the original rect is not in the border", 0, Color.alpha(border.getPixel(15, 15)))
        assertEquals("far outside is not in the border", 0, Color.alpha(border.getPixel(2, 15)))
        val smooth = modifySelectionMask(mask, 3, SelectionModeEdit.Smooth)
        assertTrue(Color.alpha(smooth.getPixel(15, 15)) > 200)
        assertEquals(0, Color.alpha(smooth.getPixel(2, 2)))
        assertTrue("smooth keeps a crisp binary alpha", Color.alpha(smooth.getPixel(9, 9)) in setOf(0, 255))
    }

    @Test fun weightResizeHitsTargetAndImageCutterMergesRemainingParts() {
        // Colourful noisy 96x96 so JPEG compression has real work to do.
        val src = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val px = IntArray(96 * 96) { i ->
            val x = i % 96; val y = i / 96
            Color.rgb((x * 37 + y * 11) % 256, (x * 17 + y * 53) % 256, (x * 91 + y * 7) % 256)
        }
        src.setPixels(px, 0, 96, 0, 0, 96, 96)
        val target = 6 * 1024
        val bytes = compressBitmapToTargetBytes(src, target)
        assertNotNull(bytes)
        assertTrue("compressed ${bytes!!.size} should be <= $target", bytes.size <= target)
        val decoded = decodeImageBytes(bytes)
        assertNotNull(decoded)
        assertTrue(decoded!!.width in 16..96 && decoded.height in 16..96)
        val loose = compressBitmapToTargetBytes(src, 10 * 1024 * 1024)
        assertNotNull(loose)
        val looseDec = decodeImageBytes(loose!!)
        assertEquals(96, looseDec!!.width); assertEquals(96, looseDec.height)

        // ImageCutter: rows are painted with distinct colours to verify the removed band and seam.
        val grid = Bitmap.createBitmap(10, 10, Bitmap.Config.ARGB_8888)
        for (y in 0 until 10) for (x in 0 until 10) grid.setPixel(x, y, Color.rgb(y * 20, x * 20, 0))
        val cut = cutAndMergeBitmap(grid, 0f, 0f, 0.3f, 0.5f)
        assertEquals(10, cut.width); assertEquals(8, cut.height)
        assertEquals(0, Color.red(cut.getPixel(0, 0)))
        assertEquals(5 * 20, Color.red(cut.getPixel(0, 3))) // seam: row 5 follows row 2
        val cutCols = cutAndMergeBitmap(grid, 0.4f, 0.6f, 0f, 0f)
        assertEquals(8, cutCols.width); assertEquals(10, cutCols.height)
        assertEquals(6 * 20, Color.green(cutCols.getPixel(4, 0))) // col 6 follows col 3
        val keep = cutAndMergeBitmap(grid, 0.4f, 0.6f, 0f, 0f, inverseV = true)
        assertEquals(2, keep.width); assertEquals(10, keep.height)
        assertEquals(4 * 20, Color.green(keep.getPixel(0, 0)))
        val unchanged = cutAndMergeBitmap(grid, 0f, 0f, 0f, 0f)
        assertEquals(10, unchanged.width); assertEquals(10, unchanged.height)
    }

}