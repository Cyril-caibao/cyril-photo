package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Canvas
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ChannelAndEraseTest {

    private fun solid(w: Int, h: Int, color: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h) { color }
        b.setPixels(px, 0, w, 0, 0, w, h)
        return b
    }

    private fun maskWithRect(w: Int, h: Int, left: Int, top: Int, right: Int, bottom: Int): Bitmap {
        val m = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(m)
        val p = Paint().apply { color = Color.WHITE }
        c.drawRect(left.toFloat(), top.toFloat(), right.toFloat(), bottom.toFloat(), p)
        return m
    }

    private fun renderWithMatrix(src: Bitmap, channel: ColorChannel, hidden: Set<ColorChannel>): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(channelColorMatrix(channel, hidden)) }
        Canvas(out).drawBitmap(src, 0f, 0f, paint)
        return out
    }

    private fun luma(r: Int, g: Int, b: Int): Int =
        Math.round(0.299f * r + 0.587f * g + 0.114f * b)

    @Test fun singleChannelViewKeepsThatChannelColourAndGraysOthers() {
        // Pixel 0 is red-dominant, pixel 1 green-dominant, pixel 2 blue-dominant,
        // pixel 3 is already neutral.
        val colors = intArrayOf(
            Color.argb(255, 220, 80, 60),
            Color.argb(255, 60, 200, 90),
            Color.argb(255, 70, 100, 220),
            Color.argb(255, 100, 100, 100),
        )
        // Red channel: red pixel stays colourful, green/blue pixels turn grayscale.
        val redView = isolateChannelColor(bitmapRow(colors), ColorChannel.Red)
        val r0 = redView.getPixel(0, 0)
        assertEquals(220, Color.red(r0)); assertEquals(80, Color.green(r0)); assertEquals(60, Color.blue(r0)); assertEquals(255, Color.alpha(r0))
        val r1 = redView.getPixel(1, 0)
        val g1 = luma(60, 200, 90)
        assertTrue("expected gray $g1 got ${Color.red(r1)}", abs(Color.red(r1) - g1) <= 1)
        assertEquals(Color.red(r1), Color.green(r1)); assertEquals(Color.red(r1), Color.blue(r1)); assertEquals(255, Color.alpha(r1))
        val r2 = redView.getPixel(2, 0)
        val b2 = luma(70, 100, 220)
        assertTrue("expected gray $b2 got ${Color.red(r2)}", abs(Color.red(r2) - b2) <= 1)
        assertEquals(Color.red(r2), Color.green(r2)); assertEquals(Color.red(r2), Color.blue(r2)); assertEquals(255, Color.alpha(r2))
        assertEquals(100, Color.red(redView.getPixel(3, 0)))

        // Green channel: green pixel stays colourful, red/blue turn grayscale.
        val greenView = isolateChannelColor(bitmapRow(colors), ColorChannel.Green)
        val g0 = greenView.getPixel(0, 0)
        val r0Gray = luma(220, 80, 60)
        assertTrue(abs(Color.red(g0) - r0Gray) <= 1)
        assertEquals(Color.red(g0), Color.green(g0)); assertEquals(Color.red(g0), Color.blue(g0))
        val g1c = greenView.getPixel(1, 0)
        assertEquals(60, Color.red(g1c)); assertEquals(200, Color.green(g1c)); assertEquals(90, Color.blue(g1c))
        val g2 = greenView.getPixel(2, 0)
        assertTrue(abs(Color.red(g2) - b2) <= 1)
        assertTrue(abs(Color.green(g2) - b2) <= 1); assertTrue(abs(Color.blue(g2) - b2) <= 1)

        // Blue channel: blue pixel stays colourful, red/green turn grayscale.
        val blueView = isolateChannelColor(bitmapRow(colors), ColorChannel.Blue)
        val b0 = blueView.getPixel(0, 0)
        assertTrue(abs(Color.red(b0) - r0Gray) <= 1)
        assertEquals(Color.red(b0), Color.green(b0)); assertEquals(Color.red(b0), Color.blue(b0))
        val b1 = blueView.getPixel(1, 0)
        assertTrue(abs(Color.red(b1) - g1) <= 1)
        assertEquals(Color.red(b1), Color.green(b1)); assertEquals(Color.red(b1), Color.blue(b1))
        val b2c = blueView.getPixel(2, 0)
        assertEquals(70, Color.red(b2c)); assertEquals(100, Color.green(b2c)); assertEquals(220, Color.blue(b2c))

        // Exported single-channel files use the same colour-isolated view.
        val exportedGreen = applyExportChannelView(bitmapRow(colors), ColorChannel.Green, emptySet())
        val eg0 = exportedGreen.getPixel(0, 0)
        assertTrue(abs(Color.red(eg0) - r0Gray) <= 1)
        assertEquals(Color.red(eg0), Color.blue(eg0))
        val eg1 = exportedGreen.getPixel(1, 0)
        assertEquals(200, Color.green(eg1))
    }

    @Test fun isolationPreservesAlphaOnKeptAndGrayscalePixels() {
        val src = bitmapRow(intArrayOf(
            Color.argb(128, 220, 80, 60), // kept by red view
            Color.argb(77, 60, 200, 90),  // grayed by red view
        ))
        val out = isolateChannelColor(src, ColorChannel.Red)
        val kept = out.getPixel(0, 0)
        assertEquals(128, Color.alpha(kept))
        assertTrue(abs(Color.red(kept) - 220) <= 2)
        assertTrue(abs(Color.green(kept) - 80) <= 2)
        assertTrue(abs(Color.blue(kept) - 60) <= 2)
        val grayed = out.getPixel(1, 0)
        assertEquals(77, Color.alpha(grayed))
        assertEquals(Color.red(grayed), Color.green(grayed))
        assertEquals(Color.red(grayed), Color.blue(grayed))
        val expected = luma(60, 200, 90)
        assertTrue("expected gray $expected got ${Color.red(grayed)}", abs(Color.red(grayed) - expected) <= 2)
    }

    private fun bitmapRow(colors: IntArray): Bitmap {
        val b = Bitmap.createBitmap(colors.size, 1, Bitmap.Config.ARGB_8888)
        b.setPixels(colors, 0, colors.size, 0, 0, colors.size, 1)
        return b
    }

    @Test fun hidingChannelsInRgbModeZeroesChannelsAndClearsAlphaWhenAllHidden() {
        val src = solid(2, 2, Color.argb(255, 200, 100, 50))
        val hideRed = renderWithMatrix(src, ColorChannel.Rgb, setOf(ColorChannel.Red))
        val c = hideRed.getPixel(0, 0)
        assertEquals(0, Color.red(c))
        assertEquals(100, Color.green(c))
        assertEquals(50, Color.blue(c))
        assertEquals(255, Color.alpha(c))

        val allHidden = renderWithMatrix(src, ColorChannel.Rgb, setOf(ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue))
        assertEquals("all channels hidden should be transparent, not black", 0, Color.alpha(allHidden.getPixel(0, 0)))
        val exported = applyExportChannelView(src, ColorChannel.Rgb, setOf(ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue))
        assertEquals(0, Color.alpha(exported.getPixel(0, 0)))
        // Single-channel view ignores RGB visibility toggles and stays colour-isolated.
        val single = applyExportChannelView(src, ColorChannel.Blue, setOf(ColorChannel.Blue))
        val sc = single.getPixel(0, 0)
        val gray = luma(200, 100, 50)
        assertEquals(gray, Color.red(sc)); assertEquals(gray, Color.green(sc)); assertEquals(gray, Color.blue(sc))
        assertEquals(255, Color.alpha(sc))
        // Matrix is a passthrough for single channels (only RGB uses it).
        val passthrough = renderWithMatrix(src, ColorChannel.Blue, setOf(ColorChannel.Blue)).getPixel(0, 0)
        assertEquals(200, Color.red(passthrough)); assertEquals(50, Color.blue(passthrough))
    }

    @Test fun extractAndWriteChannelBackRoundTrip() {
        val src = solid(2, 2, Color.argb(200, 200, 100, 50))
        val red = extractChannelBitmap(src, ColorChannel.Red)
        val rp = red.getPixel(0, 0)
        assertEquals(200, Color.red(rp)); assertEquals(200, Color.green(rp)); assertEquals(200, Color.blue(rp)); assertEquals(200, Color.alpha(rp))

        val effect = solid(2, 2, Color.argb(255, 60, 60, 60))
        val backRed = writeChannelBack(src, effect, ColorChannel.Red).getPixel(0, 0)
        assertEquals(60, Color.red(backRed)); assertTrue(abs(Color.green(backRed) - 100) <= 2); assertTrue(abs(Color.blue(backRed) - 50) <= 2); assertEquals(200, Color.alpha(backRed))
        val backGreen = writeChannelBack(src, effect, ColorChannel.Green).getPixel(0, 0)
        assertTrue(abs(Color.red(backGreen) - 200) <= 2); assertEquals(60, Color.green(backGreen)); assertTrue(abs(Color.blue(backGreen) - 50) <= 2)
        val backBlue = writeChannelBack(src, effect, ColorChannel.Blue).getPixel(0, 0)
        assertEquals(60, Color.blue(backBlue)); assertTrue(abs(Color.red(backBlue) - 200) <= 2)
    }

    @Test fun channelMaskEditsOnlySelectedChannelAndRgbMaskWritesAllChannels() {
        val base = solid(4, 4, Color.argb(255, 200, 100, 50))
        val mask = maskWithRect(4, 4, 0, 0, 4, 4)
        val green = applyChannelMask(base, mask, ColorChannel.Green, 250, 0.5f)
        val gc = green.getPixel(1, 1)
        assertEquals(200, Color.red(gc))
        assertTrue("green blended ~175, got ${Color.green(gc)}", abs(Color.green(gc) - 175) <= 1)
        assertEquals(50, Color.blue(gc))
        assertEquals(255, Color.alpha(gc))

        val rgb = applyChannelMask(base, mask, ColorChannel.Rgb, 80, 1f)
        val rc = rgb.getPixel(1, 1)
        assertEquals(80, Color.red(rc)); assertEquals(80, Color.green(rc)); assertEquals(80, Color.blue(rc)); assertEquals(255, Color.alpha(rc))
        val outside = applyChannelMask(base, maskWithRect(4, 4, 0, 0, 2, 2), ColorChannel.Red, 10, 1f).getPixel(3, 3)
        assertEquals(200, Color.red(outside))

        // Region variant with smaller rect only touches the rect.
        val working = base.copy(Bitmap.Config.ARGB_8888, true)
        applyChannelMaskRegion(base, working, mask, ColorChannel.Red, 10, 1f, 1, 1, 2, 2)
        assertEquals(10, Color.red(working.getPixel(1, 1)))
        assertEquals(200, Color.red(working.getPixel(0, 0)))
    }

    @Test fun rgbMaskCompositesColorAndAlpha() {
        val base = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888) // transparent
        val mask = maskWithRect(4, 4, 1, 1, 3, 3)
        val out = applyRgbMask(base, mask, Color.argb(255, 10, 20, 30), 1f)
        val inside = out.getPixel(1, 1)
        assertEquals(10, Color.red(inside)); assertEquals(20, Color.green(inside)); assertEquals(30, Color.blue(inside)); assertEquals(255, Color.alpha(inside))
        assertEquals(0, Color.alpha(out.getPixel(0, 0)))
        // Half-opacity mask blends alpha.
        val halfMask = maskWithRect(4, 4, 0, 0, 4, 4).also { m ->
            val px = IntArray(16) { Color.argb(128, 255, 255, 255) }
            m.setPixels(px, 0, 4, 0, 0, 4, 4)
        }
        val half = applyRgbMask(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888), halfMask, Color.argb(255, 200, 100, 50), 1f)
        val hp = half.getPixel(0, 0)
        assertTrue("alpha half ~128 got ${Color.alpha(hp)}", abs(Color.alpha(hp) - 128) <= 2)
        assertTrue(abs(Color.red(hp) - 200) <= 2)
    }

    @Test fun bakePhotoPreviewOnSingleChannelOnlyChangesThatChannel() {
        val base = solid(2, 2, Color.argb(255, 200, 100, 50))
        val inv = PhotoAdjustParams(kind = PhotoAdjustmentKind.Invert)
        val redOut = bakePhotoPreview(base, ColorChannel.Red, inv).getPixel(0, 0)
        assertEquals(55, Color.red(redOut)); assertEquals(100, Color.green(redOut)); assertEquals(50, Color.blue(redOut)); assertEquals(255, Color.alpha(redOut))
        val rgbOut = bakePhotoPreview(base, ColorChannel.Rgb, inv).getPixel(0, 0)
        assertEquals(55, Color.red(rgbOut)); assertEquals(155, Color.green(rgbOut)); assertEquals(205, Color.blue(rgbOut))
    }

    @Test fun channelThumbsContainCompositeAndColourChannelPreviews() {
        val colors = intArrayOf(
            Color.argb(255, 200, 100, 50),  // red-dominant
            Color.argb(255, 50, 200, 60),   // green-dominant
            Color.argb(255, 50, 60, 200),   // blue-dominant
        )
        val src = bitmapRow(colors)
        val t = makeChannelThumbs(src, 64)
        assertEquals(3, t.composite.width)
        val comp = t.composite.getPixel(1, 0)
        assertEquals(50, Color.red(comp)); assertEquals(200, Color.green(comp)); assertEquals(60, Color.blue(comp))

        // Red thumbnail: red-dominant pixel stays colour, others grayscale.
        val r0 = t.red.getPixel(0, 0)
        assertEquals(200, Color.red(r0)); assertEquals(100, Color.green(r0)); assertEquals(50, Color.blue(r0))
        val r1 = t.red.getPixel(1, 0)
        val g1 = luma(50, 200, 60)
        assertEquals(g1, Color.red(r1)); assertEquals(g1, Color.green(r1)); assertEquals(g1, Color.blue(r1))
        val grayForBlue = luma(50, 60, 200)
        val r2 = t.red.getPixel(2, 0)
        assertEquals(grayForBlue, Color.red(r2))

        // Green thumbnail: green pixel stays colour, others grayscale.
        val g1c = t.green.getPixel(1, 0)
        assertEquals(50, Color.red(g1c)); assertEquals(200, Color.green(g1c)); assertEquals(60, Color.blue(g1c))
        val grayForRed = luma(200, 100, 50)
        val g0 = t.green.getPixel(0, 0)
        assertEquals(grayForRed, Color.red(g0)); assertEquals(grayForRed, Color.green(g0)); assertEquals(grayForRed, Color.blue(g0))

        // Blue thumbnail: blue pixel stays colour, others grayscale.
        val b2 = t.blue.getPixel(2, 0)
        assertEquals(50, Color.red(b2)); assertEquals(60, Color.green(b2)); assertEquals(200, Color.blue(b2))
        val b0 = t.blue.getPixel(0, 0)
        assertEquals(grayForRed, Color.red(b0)); assertEquals(grayForRed, Color.blue(b0))
        val b1 = t.blue.getPixel(1, 0)
        assertEquals(g1, Color.red(b1)); assertEquals(g1, Color.blue(b1))
    }

    @Test fun eraseTransparentClearsAlphaOnlyWhereMasked() {
        val src = solid(6, 6, Color.argb(255, 180, 40, 40))
        val mask = maskWithRect(6, 6, 2, 2, 4, 4)
        val out = applyEraseMask(src, mask, EraseMode.Transparent)
        assertTrue(Color.alpha(out.getPixel(2, 2)) < 40)
        assertTrue(Color.alpha(out.getPixel(3, 3)) < 40)
        assertEquals(255, Color.alpha(out.getPixel(0, 0)))
        assertEquals(180, Color.red(out.getPixel(0, 0)))
        // Original untouched.
        assertEquals(255, Color.alpha(src.getPixel(2, 2)))
    }

    @Test fun eraseSmartFillFillsFromSurroundingColours() {
        val src = solid(10, 10, Color.argb(255, 200, 20, 20))
        val mask = maskWithRect(10, 10, 4, 4, 6, 6)
        val out = applyEraseMask(src, mask, EraseMode.SmartFill)
        val c = out.getPixel(4, 4)
        assertEquals("smart fill should stay opaque", 255, Color.alpha(c))
        assertTrue("smart fill should take red from neighbours, got ${Color.red(c)}", abs(Color.red(c) - 200) <= 4)
        assertTrue(abs(Color.green(c) - 20) <= 4)
        assertEquals(200, Color.red(out.getPixel(0, 0)))
    }

    @Test fun eraseSmartFillPreservesTransparentBoundary() {
        // Opaque red block surrounded by transparency; erasing the whole block must
        // propagate the transparent boundary instead of spreading red.
        val src = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val c = Canvas(src)
        c.drawRect(2f, 2f, 6f, 6f, Paint().apply { color = Color.argb(255, 200, 30, 30) })
        val mask = maskWithRect(8, 8, 2, 2, 6, 6)
        val out = applyEraseMask(src, mask, EraseMode.SmartFill)
        assertEquals(0, Color.alpha(out.getPixel(3, 3)))
        assertEquals(0, Color.alpha(out.getPixel(4, 4)))
        assertEquals(0, Color.alpha(out.getPixel(0, 0)))
    }
}