package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.os.Looper
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RetouchTest {

    private val skin = Color.rgb(220, 172, 142)
    private val green = Color.rgb(30, 170, 70)

    private fun bitmap(w: Int, h: Int, color: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun lum(c: Int) = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)

    @Test fun skinMaskDetectsSkinAndRejectsBackgroundColours() {
        val src = bitmap(64, 64, green)
        Canvas(src).drawRect(10f, 10f, 54f, 54f, Paint().apply { color = skin })
        val mask = buildSkinMask(src, 0.5f)
        assertEquals(64, mask.width)
        assertTrue("skin alpha=${Color.alpha(mask.getPixel(32, 32))}", Color.alpha(mask.getPixel(32, 32)) > 180)
        assertTrue("green alpha=${Color.alpha(mask.getPixel(2, 2))}", Color.alpha(mask.getPixel(2, 2)) < 20)
        // Blue, white and black backgrounds are not skin either.
        for (bg in listOf(Color.rgb(30, 70, 210), Color.WHITE, Color.BLACK)) {
            val m = buildSkinMask(bitmap(16, 16, bg), 0.9f)
            assertTrue(Color.alpha(m.getPixel(8, 8)) < 20)
        }
    }

    @Test fun smoothingReducesSkinNoiseButLeavesBackgroundUntouched() {
        val src = bitmap(96, 96, skin)
        // Add a fine checker of skin-compatible brightness variation.
        for (y in 16 until 80) for (x in 16 until 80) {
            val delta = if (((x / 2) + (y / 2)) % 2 == 0) 16 else -16
            src.setPixel(x, y, Color.rgb(220 + delta, 172 + delta / 2, 142 + delta / 2))
        }
        val pSmooth = RetouchParams(smooth = 1f, whiten = 0f, rosy = 0f, oilControl = 0f, blemish = 0f, detail = 0f)
        val smoothOut = applyPortraitRetouch(src, pSmooth)
        val before = abs(lum(src.getPixel(48, 48)) - lum(skin))
        val after0 = abs(lum(smoothOut.getPixel(48, 48)) - lum(skin))
        assertTrue("before=$before after=$after0", after0 < before * 0.5f)
        assertEquals("background must stay untouched", src.getPixel(2, 2), smoothOut.getPixel(2, 2))
        assertEquals(Color.alpha(src.getPixel(48, 48)), Color.alpha(smoothOut.getPixel(48, 48)))

        // Detail retention adds texture back.
        val pDetail = pSmooth.copy(detail = 1f)
        val detailOut = applyPortraitRetouch(src, pDetail)
        val after1 = abs(lum(detailOut.getPixel(48, 48)) - lum(skin))
        assertTrue("detail retained: $after1 vs $after0", after1 > after0 + 2f)
    }

    @Test fun whiteningRosyAndShineControlFollowSkinMask() {
        val src = bitmap(64, 64, skin)
        Canvas(src).drawRect(0f, 0f, 10f, 64f, Paint().apply { color = green })
        val whiteOut = applyPortraitRetouch(src, RetouchParams(0f, 1f, 0f, 0f, 0f))
        assertTrue(lum(whiteOut.getPixel(32, 32)) > lum(src.getPixel(32, 32)) + 5f)
        assertEquals(src.getPixel(3, 32), whiteOut.getPixel(3, 32))
        val wc = whiteOut.getPixel(32, 32)
        assertTrue(Color.blue(wc) - Color.blue(skin) >= Color.red(wc) - Color.red(skin)) // less yellow cast

        val rosyOut = applyPortraitRetouch(src, RetouchParams(0f, 0f, 1f, 0f, 0f))
        val rc = rosyOut.getPixel(32, 32)
        assertTrue("rosy r-g", Color.red(rc) - Color.green(rc) > Color.red(skin) - Color.green(skin))
        assertEquals(src.getPixel(3, 32), rosyOut.getPixel(3, 32))

        val bright = bitmap(64, 64, Color.rgb(250, 235, 225))
        val oilOut = applyPortraitRetouch(bright, RetouchParams(0f, 0f, 0f, 1f, 0f))
        assertTrue(lum(oilOut.getPixel(32, 32)) < lum(bright.getPixel(32, 32)) - 3f)
    }

    @Test fun blemishHealRemovesSmallDarkAndRedSpots() {
        val src = bitmap(96, 96, skin)
        val canvas = Canvas(src)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        paint.color = Color.rgb(115, 65, 55)
        canvas.drawCircle(48f, 48f, 3f, paint)
        paint.color = Color.rgb(205, 70, 75)
        canvas.drawCircle(24f, 70f, 2.5f, paint)
        val out = removeBlemishesBitmap(src, null, strength = 1f, sensitivity = 0.5f)
        assertNotNull(out)
        val healed = out!!.getPixel(48, 48)
        assertTrue("healed=${Integer.toHexString(healed)}", abs(Color.red(healed) - Color.red(skin)) < 35)
        assertTrue(abs(lum(healed) - lum(skin)) < 25f)
        val redHealed = out.getPixel(24, 70)
        assertTrue("red healed g=${Color.green(redHealed)}", Color.green(redHealed) > 120)

        // A mask with an empty region protects pixels outside it.
        val mask = bitmap(96, 96, Color.TRANSPARENT)
        Canvas(mask).drawRect(0f, 0f, 32f, 64f, Paint().apply { color = Color.WHITE })
        val masked = removeBlemishesBitmap(src, mask, strength = 1f, sensitivity = 0.5f)!!
        // (48,48) lies outside the mask -> unchanged; (24,70) is also outside; test mask-limited dark spot instead.
        assertEquals(src.getPixel(48, 48), masked.getPixel(48, 48))

        // Full skin-only retouch with blemish=1 should heal the spot through the pipeline too.
        val pipeline = applyPortraitRetouch(src, RetouchParams(0f, 0f, 0f, 0f, 1f, 0.35f))
        assertTrue(abs(lum(pipeline.getPixel(48, 48)) - lum(skin)) < 30f)
    }

    @Test fun selectionMaskRestrictsRetouchEvenWhenSkinOnlyIsOff() {
        val src = bitmap(64, 64, skin)
        val sel = bitmap(64, 64, Color.TRANSPARENT)
        Canvas(sel).drawRect(0f, 0f, 32f, 64f, Paint().apply { color = Color.WHITE })
        val out = applyPortraitRetouch(src, RetouchParams(0f, 1f, 0f, 0f, 0f, skinOnly = false), selectionMask = sel)
        assertTrue(lum(out.getPixel(10, 32)) > lum(src.getPixel(10, 32)) + 3f)
        assertEquals(src.getPixel(50, 32), out.getPixel(50, 32))
    }

    @Test fun largeImageScaledPathKeepsResolutionAndFullResDetail() {
        val w = 1300; val h = 64
        val src = bitmap(w, h, skin)
        for (x in 0 until w) {
            val delta = if ((x / 2) % 2 == 0) 18 else -18
            for (y in 0 until h) src.setPixel(x, y, Color.rgb(220 + delta, 172 + delta / 2, 142 + delta / 2))
        }
        val out = applyPortraitRetouch(src, RetouchParams(0f, 1f, 0f, 0f, 0f))
        assertEquals(w, out.width)
        assertEquals(h, out.height)
        val bright = lum(out.getPixel(4, 32))
        val dark = lum(out.getPixel(2, 32))
        assertTrue("detail contrast collapsed: bright=$bright dark=$dark", bright - dark > 18f)
        assertTrue("whitened", lum(out.getPixel(4, 32)) > lum(src.getPixel(4, 32)))

        // Smoothing on the scaled path also completes and preserves dimensions.
        val smoothed = applyPortraitRetouch(src, RetouchParams(smooth = 1f, whiten = 0f, rosy = 0f, oilControl = 0f, blemish = 0.6f, detail = 0.3f))
        assertEquals(w, smoothed.width)
        assertEquals(h, smoothed.height)
    }

    @Test fun controllerRetouchPreviewStateApplyAndUndo() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(64, 64, skin))
        c.prepareRetouch()
        assertFalse(c.retouch.isNeutral)
        assertTrue(c.retouch.smooth > 0f)
        val before = c.layers[0].bitmap.getPixel(32, 32)
        c.applyRetouch()
        var waited = 0
        while (c.busy && waited < 200) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(30)
            waited++
        }
        assertFalse("apply did not finish", c.busy)
        assertTrue(c.canUndo)
        assertTrue(c.retouch.isNeutral)
        assertTrue(c.layers[0].bitmap.getPixel(32, 32) != before)
        c.undo()
        assertEquals(before, c.layers[0].bitmap.getPixel(32, 32))
        c.dispose(); scope.cancel()
    }
}