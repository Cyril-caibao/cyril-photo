package app.concat.editor.ui.image

import android.graphics.Bitmap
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoCraft093Test {

    private fun bitmap(w: Int, h: Int, color: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun controller(bmp: Bitmap): Pair<ImageEditorController, CoroutineScope> {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bmp)
        return c to scope
    }

    @Test fun refineHairProducesSoftEdgeAndKeepsCoreOpaque() {
        val src = bitmap(64, 64, Color.rgb(20, 40, 200))
        val c = android.graphics.Canvas(src)
        c.drawRect(18f, 18f, 46f, 46f, Paint().apply { color = Color.rgb(220, 40, 30) })
        // Simulate an anti-aliased strand pixel (half foreground, half background) just outside the edge.
        src.setPixel(17, 32, Color.rgb(120, 40, 115))
        val mask = bitmap(64, 64, Color.TRANSPARENT)
        android.graphics.Canvas(mask).drawRect(16f, 16f, 48f, 48f, Paint().apply { color = Color.WHITE })
        val refined = refineHairMask(src, mask, 6)
        assertNotNull(refined)
        assertEquals(64, refined!!.width)
        assertEquals(255, Color.alpha(refined.getPixel(32, 32)))
        assertEquals(0, Color.alpha(refined.getPixel(2, 2)))
        // Boundary pixel just outside the old hard edge picks up a soft in-between alpha.
        val edge = Color.alpha(refined.getPixel(17, 32))
        assertTrue("edge alpha=$edge", edge in 20..235)
        // Background-coloured pixels deep inside the old edge are cut away (alpha 0).
        assertEquals(0, Color.alpha(refined.getPixel(16, 32)))
        assertTrue(Color.alpha(refined.getPixel(18, 18)) >= 128)
        assertEquals(mask.width, refined.width)
    }

    @Test fun hairRecolourUsesTargetHueAndPreservesLuminance() {
        val src = bitmap(8, 4, Color.BLACK)
        for (x in 0 until 8) {
            val lum = if (x < 4) 60 else 200
            for (y in 0 until 4) src.setPixel(x, y, Color.rgb(lum, lum, lum))
        }
        val mask = bitmap(8, 4, Color.TRANSPARENT)
        val cm = android.graphics.Canvas(mask)
        cm.drawRect(0f, 0f, 4f, 4f, Paint().apply { color = Color.WHITE })
        val out = recolorHairBitmap(src, mask, Color.rgb(220, 30, 30), 1f)!!
        val dark = out.getPixel(2, 2)
        assertTrue(Color.red(dark) > Color.green(dark) && Color.red(dark) > Color.blue(dark))
        // Pixels outside the mask stay untouched greyscale.
        val untouched = out.getPixel(6, 2)
        assertEquals(Color.red(untouched), Color.green(untouched))
        assertEquals(Color.red(untouched), Color.blue(untouched))
        // Higher source luminosity still yields a brighter recoloured pixel.
        val full = recolorHairBitmap(src, null, Color.rgb(220, 30, 30), 1f)!!
        val lumDark = Color.red(full.getPixel(1, 1)) + Color.green(full.getPixel(1, 1)) + Color.blue(full.getPixel(1, 1))
        val lumBright = Color.red(full.getPixel(5, 1)) + Color.green(full.getPixel(5, 1)) + Color.blue(full.getPixel(5, 1))
        assertTrue("lumBright=$lumBright > lumDark=$lumDark", lumBright > lumDark)
    }

    @Test fun puppetWarpDeformsImageWithoutChangingDimensions() {
        val src = bitmap(48, 48, Color.WHITE)
        val canvas = android.graphics.Canvas(src)
        for (y in 0 until 48) for (x in 0 until 48) {
            src.setPixel(x, y, if ((x / 6 + y / 6) % 2 == 0) Color.rgb(30, 80, 200) else Color.rgb(230, 190, 40))
        }
        canvas.drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.MULTIPLY)
        assertNotNull(canvas)
        // Rebuild pattern after MULTIPLY clear, just in case.
        for (y in 0 until 48) for (x in 0 until 48) {
            src.setPixel(x, y, if ((x / 6 + y / 6) % 2 == 0) Color.rgb(30, 80, 200) else Color.rgb(230, 190, 40))
        }
        val pins = listOf(PuppetPin(24f, 24f, 32f, 20f), PuppetPin(4f, 4f, 4f, 4f))
        val out = warpPuppetBitmap(src, pins, PuppetMode.Normal, PuppetDensity.Fewer, iterations = 8)
        assertNotNull(out)
        assertEquals(48, out!!.width)
        assertEquals(48, out.height)
        var changed = 0
        for (y in 0 until 48) for (x in 0 until 48) if (out.getPixel(x, y) != src.getPixel(x, y)) changed++
        assertTrue("changed=$changed", changed > 20)
        // Rigid mode and Distort mode also run.
        assertNotNull(warpPuppetBitmap(src, pins, PuppetMode.Rigid, PuppetDensity.Normal, iterations = 4))
        assertNotNull(warpPuppetBitmap(src, pins, PuppetMode.Distort, PuppetDensity.More, iterations = 4))
    }

    @Test fun animationCanBeBuiltFromLayersAndEncodedAsGif() {
        val (c, scope) = controller(bitmap(24, 24, Color.RED))
        c.addLayer()
        // Paint the second layer's contents via a layer bitmap replacement helper is private;
        // the visible-layer count is what drives frames from layers.
        assertEquals(2, c.layers.size)
        val frames = c.makeAnimationFramesFromLayers()
        assertEquals(2, frames)
        assertEquals(2, c.animationFrames.size)
        assertEquals(24, c.animationFrames[0].width)
        val gif = c.animationGifBytes(120)
        assertNotNull(gif)
        val head = String(gif!!.copyOfRange(0, 6), Charsets.ISO_8859_1)
        assertEquals("GIF89a", head)
        assertTrue(gif.size > 20)
        assertNotNull(c.animationApngBytes(120))
        c.captureAnimationFrame()
        assertEquals(3, c.animationFrames.size)
        c.dispose(); scope.cancel()
    }

    @Test fun panoramaFindsOverlapAndFeathersSeam() {
        val w = 40
        val rowColors = IntArray(80) { i -> Color.rgb((i * 3) % 250, (i * 7) % 250, (i * 11) % 250) }
        val a = Bitmap.createBitmap(w, 64, Bitmap.Config.ARGB_8888)
        for (y in 0 until 64) for (x in 0 until w) a.setPixel(x, y, rowColors[y])
        val b = Bitmap.createBitmap(w, 64, Bitmap.Config.ARGB_8888)
        // Top 24 rows repeat the bottom 24 rows of a; remaining 40 rows are new content.
        for (y in 0 until 24) for (x in 0 until w) b.setPixel(x, y, rowColors[40 + y])
        for (y in 24 until 64) for (x in 0 until w) b.setPixel(x, y, Color.rgb(200, (y * 2) % 200, 100))
        val out = panoramaStitchBitmaps(listOf(a, b), vertical = true, spacing = 4, background = Color.BLACK)
        assertNotNull(out)
        assertEquals(w, out!!.width)
        // 64 + 64 - 24 overlap = 104.
        assertEquals(104, out.height)
        // Seam region blends both frames rather than leaving a black gap.
        val seamPx = out.getPixel(10, 52)
        assertTrue(Color.alpha(seamPx) == 255)
        assertFalse(seamPx == Color.BLACK)

        // Non-overlapping frames fall back to the configured gap.
        val solid1 = bitmap(20, 20, Color.RED); val solid2 = bitmap(20, 30, Color.BLUE)
        val plain = panoramaStitchBitmaps(listOf(solid1, solid2), vertical = true, spacing = 6, background = Color.BLACK)
        assertNotNull(plain)
        assertEquals(56, plain!!.height)
        assertEquals(Color.BLACK, plain.getPixel(5, 23))
    }

    @Test fun collageTemplatesProduceExpectedLayoutsAndDimensions() {
        val bmps = listOf(bitmap(64, 48, Color.RED), bitmap(48, 64, Color.GREEN), bitmap(50, 50, Color.BLUE))
        val cell = 128
        val row = collageTemplateBitmap(bmps, CollageTemplate.Row, 2, cell, 4, Color.BLACK)
        assertNotNull(row)
        assertEquals(3 * cell + 2 * 4, row!!.width)
        assertEquals(cell, row.height)
        assertEquals(Color.BLACK, row.getPixel(cell + 2, cell / 2))

        val col = collageTemplateBitmap(bmps, CollageTemplate.Column, 2, cell, 4, Color.BLACK)
        assertNotNull(col)
        assertEquals(cell, col!!.width)
        assertEquals(3 * cell + 2 * 4, col.height)

        val left = collageTemplateBitmap(bmps, CollageTemplate.OneLeft, 2, cell, 4, Color.BLACK)
        assertNotNull(left)
        assertEquals(cell * 2 + 4, left!!.width)
        assertEquals(cell, left.height)
        // Hero cell is on the left; right column has two stacked cells separated by a gap.
        assertTrue(Color.red(left.getPixel(cell / 3, cell / 2)) > 200)
        assertTrue(Color.red(left.getPixel(cell + 72, cell / 3)) < 100)

        val top = collageTemplateBitmap(bmps, CollageTemplate.OneTop, 2, cell, 4, Color.BLACK)
        assertNotNull(top)
        assertEquals(cell, top!!.width)
        assertEquals(cell * 2 + 4, top.height)
        assertTrue(Color.red(top.getPixel(cell / 2, cell / 3)) > 200)

        val grid = collageTemplateBitmap(bmps, CollageTemplate.Grid, 2, cell, 4, Color.BLACK)
        assertNotNull(grid)
        assertEquals(2 * cell + 4, grid!!.width)
        assertEquals(2 * cell + 4, grid.height)

        val aligned = stitchBitmaps(listOf(bitmap(20, 10, Color.RED), bitmap(10, 10, Color.BLUE)), false, 0, Color.BLACK, align = 2)
        assertNotNull(aligned) // alignment params accepted; width is 30, both heights 10
        assertEquals(30, aligned!!.width)
    }

    @Test fun twoFingerGestureCancelsAccidentalStrokeWithoutTouchingImage() {
        val (c, scope) = controller(bitmap(64, 64, Color.WHITE))
        c.brushColor = Color.RED
        c.brushSize = 20f
        c.beginStroke(20f, 20f)
        c.dragStroke(40f, 40f)
        assertTrue(c.canUndo)
        assertTrue(c.layers[0].bitmap.getPixel(30, 30) == Color.RED || c.layers[0].bitmap.getPixel(30, 30) != Color.WHITE)
        c.cancelActiveBrushStroke()
        assertEquals(Color.WHITE, c.layers[0].bitmap.getPixel(30, 30))
        assertEquals(Color.WHITE, c.layers[0].bitmap.getPixel(20, 20))
        assertFalse(c.canUndo)
        c.dispose(); scope.cancel()
    }
}