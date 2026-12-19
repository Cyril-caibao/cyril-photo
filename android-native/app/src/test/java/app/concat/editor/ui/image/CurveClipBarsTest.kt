package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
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
class CurveClipBarsTest {

    private fun level(v: Float): Float = (v * 255f).roundToInt().coerceIn(0, 255) / 255f

    private fun controller(): ImageEditorController =
        ImageEditorController(RuntimeEnvironment.getApplication(), CoroutineScope(Dispatchers.Unconfined + Job()))

    private fun apply(src: Bitmap, p: PhotoAdjustParams): Bitmap = applyPhotoAdjust(src, p)

    private fun pixel(p: PhotoAdjustParams, v: Int): Int {
        val bmp = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).also { it.eraseColor(Color.rgb(v, v, v)) }
        val out = apply(bmp, p)
        val c = out.getPixel(0, 0)
        bmp.recycle(); out.recycle()
        return Color.red(c)
    }

    @Test fun fourBarHandlesCropInputAndOutputOneAxisAtATime() {
        val c = controller()
        c.openCurveEditor(ColorChannel.Red)
        c.addCurvePoint(0.5f, 0.7f)
        val mid = c.selectedCurvePoint
        val midX = c.photoAdjust.curveSet.red[mid].x

        // Bottom input bar: left handle changes only the left end point's X (input black).
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, 0.2f)
        assertEquals(level(0.2f), c.photoAdjust.curveSet.red.first().x, 1e-5f)
        assertEquals(0f, c.photoAdjust.curveSet.red.first().y, 1e-5f)
        assertEquals("bar drags keep the selected interior point", mid, c.selectedCurvePoint)

        // Right output bar: bottom handle changes only the left end point's Y (output black).
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_BLACK, 0.1f)
        assertEquals(level(0.2f), c.photoAdjust.curveSet.red.first().x, 1e-5f)
        assertEquals(level(0.1f), c.photoAdjust.curveSet.red.first().y, 1e-5f)

        // Bottom bar right handle: input white. Right bar top handle: output white.
        c.setCurveClipHandle(CURVE_CLIP_INPUT_WHITE, 0.8f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_WHITE, 0.9f)
        assertEquals(level(0.8f), c.photoAdjust.curveSet.red.last().x, 1e-5f)
        assertEquals(level(0.9f), c.photoAdjust.curveSet.red.last().y, 1e-5f)

        // Handles crop only: input black stays left of input white (and interior points),
        // output black stays below output white.
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, 0.99f)
        assertTrue(c.photoAdjust.curveSet.red.first().x <= midX - 1f / 255f + 1e-5f)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_WHITE, 0.01f)
        assertTrue(c.photoAdjust.curveSet.red.last().x >= midX + 1f / 255f - 1e-5f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_BLACK, 0.99f)
        assertTrue(c.photoAdjust.curveSet.red.first().y <= level(0.9f) - 1f / 255f + 1e-5f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_WHITE, 0f)
        assertTrue(c.photoAdjust.curveSet.red.last().y >= c.photoAdjust.curveSet.red.first().y + 1f / 255f - 1e-5f)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, -1f)
        assertEquals(0f, c.photoAdjust.curveSet.red.first().x, 1e-5f)

        // Reset clears the bar clipping with the curve.
        c.resetCurrentCurve()
        assertTrue(c.photoAdjust.curveSet.red.first() == CurvePoint(0f, 0f) && c.photoAdjust.curveSet.red.last() == CurvePoint(1f, 1f))
    }

    @Test fun barCroppingAppliesToPixelsInPointsAndPencilModes() {
        val c = controller()
        c.openCurveEditor(ColorChannel.Rgb)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, 0.25f)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_WHITE, 0.75f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_BLACK, 0.10f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_WHITE, 0.90f)
        val points = c.photoAdjust.curveSet
        val bp = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = points)
        val outBlack = (0.10f * 255f).roundToInt()
        val outWhite = (0.90f * 255f).roundToInt()
        assertTrue(abs(pixel(bp, 0) - outBlack) <= 1)       // below input black → output black
        assertTrue(abs(pixel(bp, 255) - outWhite) <= 1)     // above input white → output white
        assertTrue(abs(pixel(bp, 128) - 128) <= 3)          // centre still maps near identity

        // Switching to Pencil keeps the exact same clipping range on the bars.
        c.setCurvePencilMode(true)
        val pp = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet, curvePencil = true)
        assertTrue(abs(pixel(pp, 0) - outBlack) <= 1)
        assertTrue(abs(pixel(pp, 255) - outWhite) <= 1)
        assertTrue(abs(pixel(pp, 128) - 128) <= 3)
        // Dragging the bars while in Pencil mode also crops the pen curve.
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, 0.40f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_WHITE, 0.70f)
        val pp2 = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet, curvePencil = true)
        assertTrue(abs(pixel(pp2, 80) - outBlack) <= 1)     // 80 < 0.40*255 → input black crop
        val high = (0.80f * 255f).roundToInt()
        assertTrue(abs(pixel(pp2, high) - (0.70f * 255f).roundToInt()) <= 1)

        // Pencil → Points carries the bar range onto the fitted end points.
        c.fitCurvePointsFromPencil()
        val pts = c.photoAdjust.curveSet.master
        assertEquals(level(0.40f), pts.first().x, 1e-4f)
        assertEquals(level(0.10f), pts.first().y, 1e-4f)
        assertEquals(level(0.70f), pts.last().y, 1e-4f)
    }

    @Test fun pointsToPencilRoundTripKeepsClippedShape() {
        val c = controller()
        c.openCurveEditor(ColorChannel.Rgb)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_BLACK, 0.15f)
        c.setCurveClipHandle(CURVE_CLIP_INPUT_WHITE, 0.85f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_BLACK, 0.05f)
        c.setCurveClipHandle(CURVE_CLIP_OUTPUT_WHITE, 0.95f)
        c.addCurvePoint(0.5f, 0.72f)
        val before = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet)
        val probes = listOf(0, 40, 90, 128, 170, 220, 255)
        val beforeVals = probes.map { pixel(before, it) }

        c.setCurvePencilMode(true)
        val pencil = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet, curvePencil = true)
        val pencilVals = probes.map { pixel(pencil, it) }
        for (i in probes.indices) {
            assertTrue("probe ${probes[i]} before=${beforeVals[i]} pencil=${pencilVals[i]}", abs(beforeVals[i] - pencilVals[i]) <= 3)
        }
        c.setCurvePencilMode(false)
        val after = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet)
        val afterVals = probes.map { pixel(after, it) }
        for (i in probes.indices) {
            assertTrue("probe ${probes[i]} before=${beforeVals[i]} after=${afterVals[i]}", abs(beforeVals[i] - afterVals[i]) <= 5)
        }
        val pts = c.photoAdjust.curveSet.master
        assertEquals(level(0.15f), pts.first().x, 1e-4f)
        assertEquals(level(0.05f), pts.first().y, 1e-4f)
        assertEquals(level(0.85f), pts.last().x, 1e-4f)
        assertEquals(level(0.95f), pts.last().y, 1e-4f)
    }

    @Test fun curvePresetWithClippedEndsSurvivesPencilConversion() {
        val c = controller()
        c.openCurveEditor(ColorChannel.Rgb)
        c.applyCurvePreset(CurvePresetKind.Fade)
        val before = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet)
        val b0 = pixel(before, 0); val b128 = pixel(before, 128); val b255 = pixel(before, 255)
        c.setCurvePencilMode(true)
        val pen = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet, curvePencil = true)
        assertTrue(abs(pixel(pen, 0) - b0) <= 3)
        assertTrue(abs(pixel(pen, 128) - b128) <= 4)
        assertTrue(abs(pixel(pen, 255) - b255) <= 3)
        c.fitCurvePointsFromPencil()
        val after = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = c.photoAdjust.curveSet)
        assertTrue(abs(pixel(after, 0) - b0) <= 4)
        assertTrue(abs(pixel(after, 128) - b128) <= 5)
        assertTrue(abs(pixel(after, 255) - b255) <= 4)
    }
}
