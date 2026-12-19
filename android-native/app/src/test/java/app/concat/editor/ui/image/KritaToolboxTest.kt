package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Color
import android.os.Looper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class KritaToolboxTest {

    private fun bitmap(w: Int, h: Int, color: Int = Color.BLACK): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun filled(src: Bitmap): Int = src.getPixel(0, 0)

    // ---- Krita: selection / fill / picker ---------------------------------

    @Test fun floodFillRespectsContiguousBoundaryAndTolerance() {
        val repaint = bitmap(3, 1, Color.BLUE)
        repaint.setPixel(1, 0, Color.WHITE)
        val changed = floodFillBitmap(repaint, 0, 0, Color.RED, tolerance = 10)
        assertTrue(changed)
        assertEquals(Color.RED, repaint.getPixel(0, 0))
        assertEquals(Color.WHITE, repaint.getPixel(1, 0))
        assertEquals(Color.BLUE, repaint.getPixel(2, 0)) // separated by the white pixel
    }

    @Test fun floodFillMaskLimitsAreaAndGlobalReplacesEverywhere() {
        val bmp = bitmap(4, 1)
        val mask = bitmap(4, 1)
        // mask only columns 0..1 (white), rest transparent
        for (x in 2..3) mask.setPixel(x, 0, Color.TRANSPARENT)
        val painted = copyBitmap(bmp)
        assertTrue(floodFillBitmap(painted, 0, 0, Color.RED, 0, mask))
        assertEquals(Color.RED, painted.getPixel(0, 0))
        assertEquals(Color.RED, painted.getPixel(1, 0))
        assertEquals(Color.BLACK, painted.getPixel(2, 0))

        val g = bitmap(4, 1)
        assertTrue(globalColorFillBitmap(g, 0, 0, Color.GREEN, 4, null))
        assertEquals(Color.GREEN, g.getPixel(0, 0))
        assertEquals(Color.GREEN, g.getPixel(3, 0))
    }

    @Test fun selectionMaskBoundsInvertFillEraseAndCopy() {
        val mask = buildSelectionMask(10, 10, 0.2f, 0.2f, 0.6f, 0.8f, SelectionShape.Rectangle)
        assertEquals(Color.WHITE, mask.getPixel(4, 5))
        val bounds = selectionMaskBounds(mask)
        assertNotNull(bounds)
        assertEquals(2, kotlin.math.round(bounds!!.left * 10f).toInt())
        assertEquals(6, kotlin.math.round(bounds.right * 10f).toInt())

        val inv = invertMask(mask)
        assertEquals(0, Color.alpha(inv.getPixel(4, 5)))
        assertEquals(255, Color.alpha(inv.getPixel(0, 0)))

        val src = bitmap(10, 10, Color.BLUE)
        val copy = copyBitmap(src)
        fillMasked(copy, Color.RED, mask)
        assertEquals(Color.RED, copy.getPixel(4, 5))
        assertEquals(Color.BLUE, copy.getPixel(0, 0))
        eraseMasked(copy, mask)
        assertEquals(0, Color.alpha(copy.getPixel(4, 5)))
        assertEquals(255, Color.alpha(copy.getPixel(0, 0)))

        val extracted = copyMasked(src, mask)
        assertEquals(Color.BLUE, extracted.getPixel(4, 5))
        assertEquals(0, Color.alpha(extracted.getPixel(0, 0)))

        val ellipse = buildSelectionMask(10, 10, 0f, 0f, 1f, 1f, SelectionShape.Ellipse)
        assertEquals(0, Color.alpha(ellipse.getPixel(0, 0)))
        assertEquals(255, Color.alpha(ellipse.getPixel(5, 5)))
    }

    // ---- Image Toolbox ----------------------------------------------------

    @Test fun resizeCropRatioAndFilters() {
        val src = bitmap(100, 50, Color.rgb(100, 100, 100))
        assertEquals(50, resizeBitmapByPercent(src, 50f).width)
        assertEquals(25, resizeBitmapByPercent(src, 50f).height)
        assertEquals(50, fitBitmapWithin(src, 50).width)
        assertEquals(25, fitBitmapWithin(src, 50).height)
        val square = cropCenterBitmap(src, 1f)
        assertEquals(50, square.width)
        assertEquals(50, square.height)

        val red = bitmap(2, 2, Color.rgb(200, 100, 50))
        val gray = applyToolboxLook(red, ToolboxLook.Grayscale)
        val r = Color.red(gray.getPixel(0, 0)); val g = Color.green(gray.getPixel(0, 0)); val b = Color.blue(gray.getPixel(0, 0))
        assertTrue(r == g && g == b)
        val inv = applyToolboxLook(red, ToolboxLook.Invert)
        assertEquals(55, Color.red(inv.getPixel(0, 0)))
        assertEquals(155, Color.green(inv.getPixel(0, 0)))
        assertEquals(205, Color.blue(inv.getPixel(0, 0)))
        val sepia = applyToolboxLook(red, ToolboxLook.Sepia)
        assertTrue(Color.red(sepia.getPixel(0, 0)) > Color.blue(sepia.getPixel(0, 0)))
    }

    @Test fun pixelateAvgBlockAndWatermarkPlacement() {
        val src = bitmap(8, 8, Color.BLACK)
        for (x in 0..7) for (y in 0..7) if (y % 4 < 2) src.setPixel(x, y, Color.WHITE)
        val px = pixelateBitmap(src, 4)
        val c = px.getPixel(0, 0)
        assertTrue(Color.red(c) in 120..136)

        val plain = bitmap(200, 100, Color.BLACK)
        val marked = watermarkBitmap(plain, "TEST", 24f, 1f, Color.WHITE, WatermarkPosition.BottomRight)
        // Bottom-right corner region has changed; top-left remains untouched.
        var topLeftSame = true
        for (x in 0..20) for (y in 0..20) if (marked.getPixel(x, y) != Color.BLACK) topLeftSame = false
        assertTrue(topLeftSame)
        var painted = false
        for (x in 100..199) for (y in 50..99) if (marked.getPixel(x, y) != Color.BLACK) painted = true
        assertTrue(painted)
        val tiled = watermarkBitmap(plain, "T", 12f, 0.8f, Color.WHITE, WatermarkPosition.Tiled)
        var count = 0
        for (x in 0..199 step 2) for (y in 0..99 step 2) if (tiled.getPixel(x, y) != Color.BLACK) count++
        assertTrue("tiled watermark pixels=$count", count > 20)
    }

    @Test fun paletteExtractionAndAsciiOutput() {
        val bmp = bitmap(20, 20, Color.RED)
        for (x in 0..9) for (y in 0..19) bmp.setPixel(x, y, Color.BLUE)
        val palette = extractPalette(bmp, 6)
        assertEquals(6, palette.size)
        assertTrue(palette.any { Color.red(it) > 180 && Color.blue(it) < 80 })
        assertTrue(palette.any { Color.blue(it) > 180 && Color.red(it) < 80 })
        val strip = paletteStripBitmap(palette, 32)
        assertEquals(128, strip.width)

        val art = asciiArtString(bitmap(40, 20, Color.WHITE), cols = 20, invert = false)
        val lines = art.trim().lines()
        assertTrue(lines.size >= 3)
        assertTrue(lines.all { it.length == 20 })
        assertTrue(art.contains("@"))
        val darkInv = asciiArtString(bitmap(20, 20, Color.BLACK), cols = 10, invert = true)
        assertTrue(darkInv.trim().startsWith("@"))
    }

    @Test fun base64RoundTripAndSizes() {
        val src = bitmap(12, 10, Color.rgb(12, 34, 56))
        src.setPixel(3, 4, Color.RED)
        val text = imageToBase64(src, ExportFormat.Png)
        assertTrue(text.isNotEmpty())
        assertFalse(text.contains('\n'))
        val back = base64ToBitmap("data:image/png;base64,$text")
        assertNotNull(back)
        assertEquals(12, back!!.width)
        assertEquals(Color.RED, back.getPixel(3, 4))
        assertEquals(null, base64ToBitmap("not-an-image"))
        // Huge Base64 must be truncated for the Compose preview (prevents text-layout OOM/freeze).
        val huge = "A".repeat(50_000)
        val preview = base64PreviewText(huge, 3000)
        assertTrue(preview.length < 3100)
        assertTrue(preview.contains('\n'))
        assertEquals("short", base64PreviewText("short", 3000))
    }

    @Test fun stitchCollageSplitTileAndBlend() {
        val a = bitmap(20, 10, Color.RED)
        val b = bitmap(10, 30, Color.BLUE)
        val st = stitchBitmaps(listOf(a, b), vertical = true, spacing = 4, background = Color.BLACK)!!
        assertEquals(20, st.width)
        assertEquals(44, st.height)
        val hs = stitchBitmaps(listOf(a, b), vertical = false, spacing = 0, background = Color.BLACK)!!
        assertEquals(30, hs.width)
        assertEquals(30, hs.height)

        val col = collageGridBitmap(listOf(a, b, a), cols = 2, cellSize = 64, spacing = 4, background = Color.BLACK)!!
        assertEquals(132, col.width)
        assertEquals(132, col.height)

        val grid = bitmap(20, 10, Color.RED)
        val slices = splitBitmap(grid, 2, 4)
        assertEquals(8, slices.size)
        assertEquals(5, slices[0].width)
        assertEquals(5, slices[0].height)

        val tiled = tilePatternBitmap(bitmap(10, 10, Color.GREEN), 2, 3)
        assertEquals(20, tiled.width)
        assertEquals(30, tiled.height)

        val d1 = bitmap(4, 4, Color.rgb(100, 100, 100))
        val d2 = bitmap(4, 4, Color.rgb(200, 200, 200))
        val avg = blendBitmaps(listOf(d1, d2), ToolboxBlend.Average)!!
        assertEquals(150, Color.red(avg.getPixel(0, 0)))
        val light = blendBitmaps(listOf(d1, d2), ToolboxBlend.Lighten)!!
        assertEquals(200, Color.red(light.getPixel(0, 0)))
        val dark = blendBitmaps(listOf(d1, d2), ToolboxBlend.Darken)!!
        assertEquals(100, Color.red(dark.getPixel(0, 0)))
        val diff = blendBitmaps(listOf(d1, d2), ToolboxBlend.Difference)!!
        assertEquals(100, Color.red(diff.getPixel(0, 0)))
    }

    @Test fun documentScanThresholdAndCheckerboard() {
        val bmp = bitmap(2, 1, Color.rgb(200, 200, 200))
        bmp.setPixel(1, 0, Color.rgb(50, 50, 50))
        val bw = documentScanBitmap(bmp, ScanMode.BlackWhite, threshold = 128)
        assertEquals(Color.WHITE, bw.getPixel(0, 0))
        assertEquals(Color.BLACK, bw.getPixel(1, 0))
        val gray = documentScanBitmap(bitmap(1, 1, Color.RED), ScanMode.Grayscale)
        assertTrue(Color.red(gray.getPixel(0, 0)) == Color.green(gray.getPixel(0, 0)))
        val enh = documentScanBitmap(bitmap(1, 1, Color.rgb(200, 100, 50)), ScanMode.ColorEnhance)
        assertTrue(Color.red(enh.getPixel(0, 0)) > 190)
    }

    @Test fun generatorsProduceExpectedPixelsAndDimensions() {
        val noise = noiseBitmap(32, 32, 0.8f, true, 1)
        assertEquals(32, noise.width)
        var differed = false
        for (i in 0 until 32) if (noise.getPixel(i, 0) != noise.getPixel(i, 1)) differed = true
        assertTrue(differed)

        val grad = gradientBitmap(32, 32, Color.BLACK, Color.WHITE, 0f, false)
        assertTrue(Color.red(grad.getPixel(0, 16)) < 20)
        assertTrue(Color.red(grad.getPixel(31, 16)) > 235)
        val radial = gradientBitmap(32, 32, Color.WHITE, Color.BLACK, 0f, true)
        assertTrue(Color.red(radial.getPixel(16, 16)) > 230)
        assertTrue(Color.red(radial.getPixel(0, 0)) < 40)

        val fractal = fractalBitmap(48, 48, 40, 10f, false)
        var colored = 0
        for (x in 0 until 48 step 2) for (y in 0 until 48 step 2) if (fractal.getPixel(x, y) != Color.BLACK) colored++
        assertTrue(colored > 10)

        val mesh = meshGradientBitmap(32, 32, 3, listOf(Color.RED, Color.BLUE, Color.GREEN))
        assertTrue(mesh.getPixel(0, 0) != mesh.getPixel(31, 31))
        val tex = textureBitmap(32, 32, TextureKind.Marble, 2)
        assertTrue(tex.getPixel(0, 0) != tex.getPixel(16, 16))
        assertEquals(32, tex.width)
    }

    @Test fun pdfHeaderChecksumsAndFrame() {
        val src = bitmap(40, 30, Color.rgb(10, 20, 30))
        val pdf = bitmapToPdfBytes(src)
        assertTrue(pdf.size > 100)
        assertEquals("%PDF", String(pdf, 0, 4, Charsets.US_ASCII))
        val checks = bitmapChecksums(src)
        assertEquals(32, checks.md5.length)
        assertEquals(40, checks.sha1.length)
        assertEquals(64, checks.sha256.length)
        assertTrue(checks.pngBytes > 0)
        assertTrue(checks.md5 != checks.sha1)

        val framed = frameBitmap(src, 0, Color.WHITE)
        assertTrue(framed.width > src.width)
        assertTrue(framed.height > src.height)
        assertEquals(Color.WHITE, framed.getPixel(1, 1))
    }

    @Test fun controllerSelectionFillPickerAndUndoIsolation() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val c = ImageEditorController(app, scope)
        val src = bitmap(10, 10, Color.BLUE)
        for (x in 0..4) for (y in 0..9) src.setPixel(x, y, Color.RED)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, src)
        assertTrue(c.hasImage)

        // Select the left half by dragging, fill it and verify undo restores the original pixels.
        c.beginSelection(0f, 0f)
        c.dragSelection(5f, 10f)
        c.endSelection()
        assertNotNull(c.selectionMask)
        c.brushColor = Color.GREEN
        c.fillSelection()
        val leftFilled = c.layers.first { it.id == c.selectedId }.bitmap.getPixel(2, 2)
        assertEquals(Color.GREEN, leftFilled)
        assertEquals(Color.BLUE, c.layers.first { it.id == c.selectedId }.bitmap.getPixel(8, 2))
        c.undo()
        assertEquals(Color.RED, c.layers.first { it.id == c.selectedId }.bitmap.getPixel(2, 2))
        c.redo()
        assertEquals(Color.GREEN, c.layers.first { it.id == c.selectedId }.bitmap.getPixel(2, 2))

        // Copy selected pixels to a new layer; outside the selection stays transparent.
        c.beginSelection(5f, 0f)
        c.dragSelection(10f, 10f)
        c.endSelection()
        c.copySelectionToLayer()
        assertEquals(2, c.layers.size)
        val top = c.layers.first { it.id == c.selectedId }
        assertEquals(Color.BLUE, top.bitmap.getPixel(8, 2))
        assertEquals(0, Color.alpha(top.bitmap.getPixel(2, 2)))

        // Erase the selection on the new layer.
        c.eraseSelectionPixels()
        assertEquals(0, Color.alpha(c.layers.first { it.id == c.selectedId }.bitmap.getPixel(8, 2)))

        // Select the right half and crop the document to it.
        c.clearSelection()
        c.beginSelection(5f, 0f)
        c.dragSelection(10f, 10f)
        c.endSelection()
        c.cropToSelection()
        for (i in 0 until 60) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (!c.busy && c.docW == 5) break
            Thread.sleep(50)
        }
        assertEquals(5, c.docW)
        assertEquals(10, c.docH)
        assertEquals(null, c.selectionMask)

        // Eyedropper samples the visible composite and sets the brush colour.
        val picked = c.pickColorAt(2f, 2f)
        assertTrue(Color.blue(picked) > 200)
        assertEquals(Color.rgb(Color.red(picked), Color.green(picked), Color.blue(picked)), c.brushColor)

        // Bucket fill on a fresh document: contiguous only, then global replace when toggled.
        val doc = bitmap(6, 6, Color.WHITE)
        for (x in 0..2) for (y in 0..2) doc.setPixel(x, y, Color.BLACK)
        setDocument.invoke(c, doc)
        c.brushColor = Color.RED
        c.fillTolerance = 0f
        c.fillGlobal = false
        assertTrue(c.fillAt(0f, 0f))
        assertEquals(Color.RED, c.layers.first().bitmap.getPixel(0, 0))
        assertEquals(Color.RED, c.layers.first().bitmap.getPixel(2, 2))
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(4, 4))
        c.brushColor = Color.GREEN
        c.fillGlobal = true
        assertTrue(c.fillAt(4f, 4f))
        assertEquals(Color.GREEN, c.layers.first().bitmap.getPixel(5, 5))
        assertEquals(Color.RED, c.layers.first().bitmap.getPixel(0, 0))
        c.undo()
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(5, 5))
        c.dispose()
        scope.cancel()
    }

    // ---- 0.8.0: Krita lasso / wand / move / gradient ----------------------

    @Test fun lassoMaskCoversPolygonInterior() {
        val mask = buildLassoSelectionMask(20, 20, listOf(0.2f to 0.2f, 0.8f to 0.2f, 0.8f to 0.8f, 0.2f to 0.8f))
        assertEquals(255, Color.alpha(mask.getPixel(10, 10)))
        assertEquals(0, Color.alpha(mask.getPixel(1, 1)))
    }

    @Test fun magicWandContiguousVsGlobalAndTolerance() {
        val bmp = bitmap(8, 8, Color.WHITE)
        for (x in 4..5) for (y in 4..5) bmp.setPixel(x, y, Color.BLACK)
        val contig = selectSimilarColorMask(bmp, 0, 0, 10, contiguous = true)
        assertNotNull(contig)
        assertEquals(255, Color.alpha(contig!!.getPixel(0, 0)))
        assertEquals(0, Color.alpha(contig.getPixel(4, 4)))

        val two = bitmap(8, 1, Color.BLUE)
        two.setPixel(0, 0, Color.RED); two.setPixel(7, 0, Color.RED); two.setPixel(3, 0, Color.RED)
        val c = selectSimilarColorMask(two, 0, 0, 10, contiguous = true)!!
        assertEquals(255, Color.alpha(c.getPixel(0, 0)))
        assertEquals(0, Color.alpha(c.getPixel(7, 0)))
        val g = selectSimilarColorMask(two, 0, 0, 10, contiguous = false)!!
        assertEquals(255, Color.alpha(g.getPixel(7, 0)))
        assertEquals(0, Color.alpha(g.getPixel(1, 0)))
        // tolerance: a near-red pixel joins with a wide tolerance
        two.setPixel(1, 0, Color.rgb(240, 10, 10))
        assertNotNull(selectSimilarColorMask(two, 0, 0, 60, contiguous = true))
        assertEquals(255, Color.alpha(selectSimilarColorMask(two, 0, 0, 60, contiguous = true)!!.getPixel(1, 0)))
        assertEquals(0, Color.alpha(selectSimilarColorMask(two, 0, 0, 5, contiguous = true)!!.getPixel(1, 0)))
    }

    @Test fun moveContentWholeLayerAndMaskedSelection() {
        val src = bitmap(8, 4, Color.BLACK)
        src.setPixel(1, 1, Color.WHITE)
        val moved = moveBitmapContent(src, null, 2, 0)
        assertEquals(Color.WHITE, moved.getPixel(3, 1))
        assertEquals(0, Color.alpha(moved.getPixel(1, 1)))
        assertEquals(0, Color.alpha(moved.getPixel(0, 0)))

        val col = bitmap(8, 4, Color.BLUE)
        col.setPixel(1, 1, Color.RED); col.setPixel(5, 1, Color.RED)
        val mask = bitmap(8, 4, Color.TRANSPARENT)
        mask.setPixel(1, 1, Color.WHITE)
        val sel = moveBitmapContent(col, mask, 2, 0)
        assertEquals(0, Color.alpha(sel.getPixel(1, 1))) // hole left behind
        assertEquals(Color.RED, sel.getPixel(3, 1))  // moved selection
        assertEquals(Color.RED, sel.getPixel(5, 1))  // untouched pixel stays
    }

    @Test fun gradientLinearRadialAndMasked() {
        val lin = bitmap(11, 1, Color.WHITE)
        assertTrue(drawGradientOnBitmap(lin, 0f, 0f, 10f, 0f, Color.RED, Color.BLUE, radial = false))
        val left = lin.getPixel(0, 0); val right = lin.getPixel(10, 0); val mid = lin.getPixel(5, 0)
        assertTrue(Color.red(left) > 220 && Color.blue(left) < 30)
        assertTrue(Color.blue(right) > 220 && Color.red(right) < 30)
        assertTrue(Color.red(mid) > 60 && Color.blue(mid) > 60)

        val rad = bitmap(11, 11, Color.WHITE)
        assertTrue(drawGradientOnBitmap(rad, 5f, 5f, 10f, 5f, Color.RED, Color.BLUE, radial = true))
        assertTrue(Color.red(rad.getPixel(5, 5)) > Color.red(rad.getPixel(5, 0)))

        val masked = bitmap(10, 10, Color.WHITE)
        val m = bitmap(10, 10, Color.TRANSPARENT)
        for (y in 0..4) for (x in 0..4) m.setPixel(x, y, Color.WHITE)
        assertTrue(drawGradientOnBitmap(masked, 0f, 0f, 9f, 0f, Color.RED, Color.RED, radial = false, mask = m))
        assertEquals(Color.RED, masked.getPixel(2, 2))
        assertEquals(Color.WHITE, masked.getPixel(7, 7))
    }

    @Test fun controllerLassoWandMoveAndGradientUndo() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        val doc = bitmap(10, 10, Color.WHITE)
        doc.setPixel(1, 1, Color.RED)
        setDocument.invoke(c, doc)

        // freehand lasso
        c.beginLasso(0f, 0f); c.dragLasso(10f, 0f); c.dragLasso(10f, 10f); c.dragLasso(0f, 10f); c.endLasso()
        assertNotNull(c.selectionMask)
        c.clearSelection()

        // magic wand selects contiguous white, excludes red pixel
        c.fillTolerance = 0f
        c.fillGlobal = false
        assertTrue(c.selectSimilarColorAt(0f, 0f))
        val wand = c.selectionMask!!
        assertEquals(255, Color.alpha(wand.getPixel(0, 0)))
        assertEquals(0, Color.alpha(wand.getPixel(1, 1)))
        c.clearSelection()

        // whole-layer move + undo
        c.moveSelectionOnly = false
        c.beginMove(0f, 0f); c.dragMove(2f, 0f); c.endMove()
        assertEquals(0, Color.alpha(c.layers.first().bitmap.getPixel(1, 1)))
        assertEquals(Color.RED, c.layers.first().bitmap.getPixel(3, 1))
        c.undo()
        assertEquals(Color.RED, c.layers.first().bitmap.getPixel(1, 1))

        // gradient + undo
        c.gradientColorA = Color.RED; c.gradientColorB = Color.BLUE; c.gradientRadial = false
        assertTrue(c.applyGradient(0f, 0f, 9f, 0f))
        assertTrue(Color.red(c.layers.first().bitmap.getPixel(0, 0)) > 200)
        assertTrue(Color.blue(c.layers.first().bitmap.getPixel(9, 9)) > 200)
        c.undo()
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(0, 0))
        assertEquals(17, LayerBlend.entries.size)
        c.dispose(); scope.cancel()
    }

    // ---- 0.8.0: PhotoCraft filters / GIF --------------------------------

    @Test fun oilPaintTwirlBulgeRelightProduceChangedBitmaps() {
        val src = bitmap(32, 32, Color.rgb(120, 80, 40))
        for (x in 0..31) for (y in 0..31) if ((x + y) % 5 == 0) src.setPixel(x, y, Color.rgb(220, 180, 60))
        for (preset in listOf(FilterPreset.OilPaint, FilterPreset.Twirl, FilterPreset.Bulge, FilterPreset.Relight)) {
            val out = applyFilter(src, preset)
            assertEquals(32, out.width); assertEquals(32, out.height)
            var diff = 0
            for (x in 0..31) for (y in 0..31) if (out.getPixel(x, y) != src.getPixel(x, y)) diff++
            assertTrue("$preset should alter pixels", diff > 0)
        }
    }

    @Test fun animatedGifHasValidHeaderTrailerAndDimensions() {
        val frames = listOf(bitmap(8, 8, Color.RED), bitmap(8, 8, Color.BLUE), bitmap(8, 8, Color.GREEN))
        val bytes = encodeAnimatedGif(frames, delayMs = 120)
        assertTrue(bytes.size > 40)
        assertEquals("GIF89a", String(bytes, 0, 6, Charsets.US_ASCII))
        assertEquals(0x3B.toByte(), bytes.last())
        // logical screen width/height little-endian = 8,8
        assertEquals(8, (bytes[6].toInt() and 0xFF) or ((bytes[7].toInt() and 0xFF) shl 8))
        assertEquals(8, (bytes[8].toInt() and 0xFF) or ((bytes[9].toInt() and 0xFF) shl 8))
        val body = String(bytes, Charsets.ISO_8859_1)
        assertTrue(body.contains("NETSCAPE2.0"))
        // three graphic control extensions (0x21 0xF9)
        var count = 0
        for (i in 0 until bytes.size - 1) if (bytes[i] == 0x21.toByte() && bytes[i + 1] == 0xF9.toByte()) count++
        assertEquals(3, count)
    }

    // ---- extra wave: polygon, looks, compare, cipher -----------------------

    @Test fun polygonSelectionControllerPathAndCancel() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(40, 40, Color.WHITE))
        c.addPolygonPoint(4f, 4f); c.addPolygonPoint(36f, 4f); c.addPolygonPoint(36f, 36f); c.addPolygonPoint(4f, 36f)
        assertEquals(4, c.polygonPoints.size)
        c.addPolygonPoint(5f, 5f) // within closing distance of the first vertex
        assertNotNull(c.selectionMask)
        assertTrue(c.polygonPoints.isEmpty())
        val mask = c.selectionMask!!
        assertEquals(255, Color.alpha(mask.getPixel(20, 20)))
        c.clearSelection()
        c.addPolygonPoint(1f, 1f); c.addPolygonPoint(5f, 1f)
        c.cancelPolygon()
        assertTrue(c.polygonPoints.isEmpty())
        c.dispose(); scope.cancel()
    }

    @Test fun newToolboxLooksAndCompareAndCipher() {
        val src = bitmap(4, 4, Color.rgb(200, 40, 90))
        val poster = applyToolboxLook(src, ToolboxLook.Posterize).getPixel(0, 0)
        assertTrue(Color.red(poster) == 170 || Color.red(poster) == 255)
        val thr = applyToolboxLook(src, ToolboxLook.Threshold).getPixel(0, 0)
        assertEquals(Color.red(thr), Color.green(thr))
        val solar = applyToolboxLook(src, ToolboxLook.Solarize).getPixel(0, 0)
        assertEquals(255 - 200, Color.red(solar))
        val vintage = applyToolboxLook(src, ToolboxLook.Vintage).getPixel(0, 0)
        assertTrue(Color.red(vintage) > Color.blue(vintage))

        val a = bitmap(10, 20, Color.RED)
        val b = bitmap(20, 10, Color.BLUE)
        val cmp = compareBitmaps(a, b)
        assertEquals(20, cmp.height)
        assertEquals(10 + 8 + 40, cmp.width)
        assertTrue(Color.red(cmp.getPixel(5, 10)) > 200)
        assertTrue(Color.blue(cmp.getPixel(55, 10)) > 200)

        val keyed = xorCipherBitmap(src, "cyril-key")
        assertTrue(keyed.getPixel(0, 0) != src.getPixel(0, 0))
        val back = xorCipherBitmap(keyed, "cyril-key")
        assertEquals(src.getPixel(0, 0), back.getPixel(0, 0))
        assertEquals(Color.alpha(src.getPixel(0, 0)), Color.alpha(keyed.getPixel(0, 0)))
        assertEquals(src.getPixel(3, 3), back.getPixel(3, 3))
    }

    @Test fun selectionCombineModesAndPhotomosaic() {
        val a = bitmap(4, 1, Color.TRANSPARENT)
        val b = bitmap(4, 1, Color.TRANSPARENT)
        a.setPixel(0, 0, Color.WHITE); a.setPixel(1, 0, Color.WHITE)
        b.setPixel(1, 0, Color.WHITE); b.setPixel(2, 0, Color.WHITE)
        val add = combineSelectionMasks(a, b, SelectionCombine.Add)
        assertEquals(255, Color.alpha(add.getPixel(0, 0))); assertEquals(255, Color.alpha(add.getPixel(2, 0)))
        val sub = combineSelectionMasks(a, b, SelectionCombine.Subtract)
        assertEquals(255, Color.alpha(sub.getPixel(0, 0))); assertEquals(0, Color.alpha(sub.getPixel(1, 0)))
        val inter = combineSelectionMasks(a, b, SelectionCombine.Intersect)
        assertEquals(0, Color.alpha(inter.getPixel(0, 0))); assertEquals(255, Color.alpha(inter.getPixel(1, 0)))

        val target = bitmap(20, 20, Color.RED)
        for (x in 10..19) for (y in 0..19) target.setPixel(x, y, Color.BLUE)
        val tileRed = bitmap(8, 8, Color.RED)
        val tileBlue = bitmap(8, 8, Color.BLUE)
        val mosaic = photomosaicBitmap(listOf(target, tileRed, tileBlue), cols = 4)!!
        assertEquals(20, mosaic.width); assertEquals(20, mosaic.height)
        assertTrue(Color.red(mosaic.getPixel(2, 2)) > Color.blue(mosaic.getPixel(2, 2)))
        assertTrue(Color.blue(mosaic.getPixel(17, 17)) > Color.red(mosaic.getPixel(17, 17)))
    }

    @Test fun blendModePaintProducesBlendedOutput() {
        val dst = bitmap(4, 4, Color.rgb(120, 120, 120))
        val canvas = android.graphics.Canvas(dst)
        val paint = android.graphics.Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(255, 0, 0)
            ImageEditorController.applyBlend(this, LayerBlend.Multiply)
        }
        canvas.drawRect(0f, 0f, 4f, 4f, paint)
        val c = dst.getPixel(1, 1)
        assertTrue(Color.red(c) in 80..140)
        assertEquals(0, Color.green(c))
        // every mode applies cleanly (including API 29+ BlendMode path under Robolectric)
        for (mode in LayerBlend.entries) {
            val b = bitmap(2, 2, Color.rgb(80, 160, 200))
            val p = android.graphics.Paint().apply { color = Color.rgb(200, 100, 50); ImageEditorController.applyBlend(this, mode) }
            android.graphics.Canvas(b).drawRect(0f, 0f, 2f, 2f, p)
            assertTrue(Color.alpha(b.getPixel(0, 0)) > 0)
        }
    }

    @Test fun selectionMaskGrowShrinkFeatherAndController() {
        val m = bitmap(11, 11, Color.TRANSPARENT)
        for (y in 4..6) for (x in 4..6) m.setPixel(x, y, Color.WHITE)
        val grown = modifySelectionMask(m, 2, SelectionModeEdit.Grow)
        assertEquals(255, Color.alpha(grown.getPixel(2, 5)))
        assertEquals(0, Color.alpha(grown.getPixel(0, 0)))
        val shrunk = modifySelectionMask(m, 1, SelectionModeEdit.Shrink)
        assertEquals(0, Color.alpha(shrunk.getPixel(4, 4)))
        assertEquals(255, Color.alpha(shrunk.getPixel(5, 5)))
        val feath = modifySelectionMask(m, 2, SelectionModeEdit.Feather)
        val edge = Color.alpha(feath.getPixel(3, 5))
        assertTrue(edge in 1..254)
        // feather keeps the centre strongly selected
        assertTrue(Color.alpha(feath.getPixel(5, 5)) > edge)

        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(20, 20, Color.WHITE))
        c.beginSelection(8f, 8f); c.dragSelection(12f, 12f); c.endSelection()
        assertNotNull(c.selectionMask)
        assertTrue(c.editSelectionMask(2, SelectionModeEdit.Grow))
        assertEquals(255, Color.alpha(c.selectionMask!!.getPixel(7, 10)))
        assertTrue(c.editSelectionMask(1, SelectionModeEdit.Feather))
        assertNotNull(c.selectionMask)
        c.dispose(); scope.cancel()
    }

    @Test fun geometryTransformAndColorInfo() {
        val src = bitmap(4, 2, Color.RED)
        src.setPixel(0, 0, Color.BLUE)
        val rot = transformGeometryBitmap(src, 90, false, false)
        assertEquals(2, rot.width); assertEquals(4, rot.height)
        assertEquals(Color.RED, rot.getPixel(0, 0))
        val rot180 = transformGeometryBitmap(src, 180, false, false)
        assertEquals(4, rot180.width); assertEquals(2, rot180.height)
        val flipH = transformGeometryBitmap(src, 0, true, false)
        assertEquals(Color.BLUE, flipH.getPixel(3, 0))
        val flipV = transformGeometryBitmap(src, 0, false, true)
        assertEquals(Color.BLUE, flipV.getPixel(0, 1))

        val solid = bitmap(8, 8, Color.rgb(255, 0, 0))
        val info = imageColorInfo(solid)
        assertEquals("#FF0000", info.avgHex)
        assertEquals("#FF0000", info.dominantHex)
        assertTrue(info.brightness in 70..80)
        assertEquals(0, info.contrast)
        val half = bitmap(4, 4, Color.BLACK)
        for (x in 2..3) for (y in 0..3) half.setPixel(x, y, Color.WHITE)
        assertTrue(imageColorInfo(half).contrast > 100)
    }

    @Test fun subjectSelectionCutoutAndController() {
        val src = bitmap(20, 20, Color.WHITE)
        for (y in 6..13) for (x in 6..13) src.setPixel(x, y, Color.BLACK)
        val mask = subjectSelectionMask(src, tolerance = 32, featherRadius = 1)!!
        assertEquals(0, Color.alpha(mask.getPixel(0, 0)))
        assertEquals(255, Color.alpha(mask.getPixel(10, 10)))
        assertTrue(Color.alpha(mask.getPixel(5, 10)) in 1..254) // feathered edge

        val cut = cutoutBitmap(src, tolerance = 32, featherRadius = 0)
        assertEquals(0, Color.alpha(cut.getPixel(0, 0)))
        assertEquals(Color.BLACK, cut.getPixel(10, 10))

        // no contrast -> no separation; returns original copy, never crashes
        val flat = bitmap(8, 8, Color.rgb(100, 120, 140))
        assertEquals(null, subjectSelectionMask(flat, 40, 1))
        assertEquals(Color.rgb(100, 120, 140), cutoutBitmap(flat, 40, 0).getPixel(2, 2))

        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, src.copy(Bitmap.Config.ARGB_8888, true))
        c.fillTolerance = 40f
        c.selectionCombine = SelectionCombine.Add
        assertTrue(c.selectSubject())
        val sel = c.selectionMask!!
        assertEquals(0, Color.alpha(sel.getPixel(0, 0)))
        assertTrue(Color.alpha(sel.getPixel(10, 10)) > 200)
        assertEquals(SelectionCombine.Add, c.selectionCombine) // mode restored after replace
        // fillSelection applies brush colour only inside the detected subject
        c.brushColor = Color.RED
        c.fillSelection()
        val filled = c.layers.first().bitmap.getPixel(10, 10)
        assertTrue(Color.red(filled) > 200 && Color.green(filled) < 10)
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(0, 0))
        c.dispose(); scope.cancel()
    }

    @Test fun perspectiveQuadValidationAndIdentityWarp() {
        val unit = defaultPerspectiveCorners()
        assertTrue(perspectiveQuadValid(unit))
        // Bow-tie / swapped corners and concave quads are rejected.
        assertFalse(perspectiveQuadValid(listOf(NormPoint(0f, 0f), NormPoint(1f, 1f), NormPoint(1f, 0f), NormPoint(0f, 1f))))
        assertFalse(perspectiveQuadValid(listOf(NormPoint(0f, 0f), NormPoint(1f, 0f), NormPoint(0.2f, 0.2f), NormPoint(0f, 1f))))
        assertFalse(perspectiveQuadValid(listOf(NormPoint(0f, 0f), NormPoint(1f, 0f))))

        // Identity quad reproduces every pixel exactly.
        val src = bitmap(20, 16, Color.TRANSPARENT)
        for (y in 0 until 16) for (x in 0 until 20) src.setPixel(x, y, Color.argb(200, x * 10, y * 12, 80))
        val same = perspectiveWarpBitmap(src, unit, 20, 16)!!
        assertEquals(20, same.width); assertEquals(16, same.height)
        for (y in 0 until 16) for (x in 0 until 20) assertEquals(src.getPixel(x, y), same.getPixel(x, y))

        // Narrow the top edge to the right half: the output keeps top-edge columns.
        val narrow = listOf(NormPoint(0.5f, 0f), NormPoint(1f, 0f), NormPoint(1f, 1f), NormPoint(0f, 1f))
        assertTrue(perspectiveQuadValid(narrow))
        assertEquals(20 to 22, perspectiveOutputSize(narrow, 20, 20))
        val warped = perspectiveWarpBitmap(src, narrow, 20, 20)!!
        val topLeft = warped.getPixel(0, 0)
        assertEquals(200, Color.alpha(topLeft))
        assertTrue(kotlin.math.abs(100 - Color.red(topLeft)) <= 18) // source x≈10 at the narrowed top-left corner
        // Out-of-quad corners stay transparent on a non-full quad.
        val inset = listOf(NormPoint(0.25f, 0.25f), NormPoint(0.75f, 0.25f), NormPoint(0.75f, 0.75f), NormPoint(0.25f, 0.75f))
        val cropped = perspectiveWarpBitmap(src, inset, 10, 10)!!
        assertEquals(200, Color.alpha(cropped.getPixel(5, 5)))
    }

    @Test fun controllerPerspectiveCropAppliesAndUndoes() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(20, 20, Color.WHITE))

        c.startPerspective()
        assertTrue(c.perspectiveActive)
        assertEquals(defaultPerspectiveCorners(), c.perspectiveCorners)
        c.movePerspectiveCorner(0, 0.2f, 0.2f)
        assertEquals(0.2f, c.perspectiveCorners[0].x, 1e-5f)
        // Bad quad is rejected, leaving the last valid corners untouched.
        c.movePerspectiveCorner(1, 0.1f, 0.9f)
        assertEquals(1f, c.perspectiveCorners[1].x, 1e-5f)
        c.applyPerspective()
        for (i in 0 until 60) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            if (!c.busy && !c.perspectiveActive) break
            Thread.sleep(50)
        }
        assertFalse(c.busy); assertFalse(c.perspectiveActive)
        assertEquals(20, c.docW); assertEquals(20, c.docH) // longest opposite edges: bottom/right 20
        c.undo()
        assertEquals(20, c.docW); assertEquals(20, c.docH)
        c.dispose(); scope.cancel()
    }

    @Test fun freeTransformMathHandlesCornersRotationFlipAndRender() {
        val base = FreeTransformState(srcW = 100, srcH = 100, cx = 50f, cy = 50f)
        val c0 = freeTransformCorners(base)
        assertEquals(0f, c0[0].first, 1e-4f); assertEquals(0f, c0[0].second, 1e-4f)
        assertEquals(100f, c0[2].first, 1e-4f); assertEquals(100f, c0[2].second, 1e-4f)
        // Handle sits 30 document pixels above the top edge at zero rotation.
        val rotHandle = freeTransformRotationHandle(base, 30f)
        assertEquals(50f, rotHandle.first, 1e-4f); assertEquals(-30f, rotHandle.second, 1e-4f)
        assertTrue(freeTransformContains(base, 10f, 10f))
        assertFalse(freeTransformContains(base, 150f, 10f))

        // Drag BR to (150,120) with TL fixed: x scale 1.5, y scale 1.2, centre (75,60).
        val scaled = dragFreeTransformCorner(base, 2, 150f, 120f)
        assertEquals(1.5f, scaled.scaleX, 1e-4f); assertEquals(1.2f, scaled.scaleY, 1e-4f)
        assertEquals(75f, scaled.cx, 1e-4f); assertEquals(60f, scaled.cy, 1e-4f)
        val cs = freeTransformCorners(scaled)
        assertEquals(0f, cs[0].first, 1e-3f); assertEquals(0f, cs[0].second, 1e-3f)
        assertEquals(150f, cs[2].first, 1e-3f); assertEquals(120f, cs[2].second, 1e-3f)

        // Dragging past the opposite corner flips that axis instead of collapsing.
        val flipped = dragFreeTransformCorner(base, 2, -20f, -30f)
        assertTrue(flipped.flipH); assertTrue(flipped.flipV)
        assertTrue(flipped.effectiveScaleX < 0f && flipped.effectiveScaleY < 0f)

        // 90 degree rotation moves TL to the top-right.
        val rotated = base.copy(rotationDeg = 90f)
        val rc = freeTransformCorners(rotated)
        assertEquals(100f, rc[0].first, 1e-3f); assertEquals(0f, rc[0].second, 1e-3f)

        // Render centred 10x10 red block into a 20x20 document and with 2x scale.
        val src = bitmap(10, 10, Color.RED)
        val ft = FreeTransformState(srcW = 10, srcH = 10, cx = 10f, cy = 10f)
        val out = renderFreeTransformBitmap(src, ft, 20, 20)
        assertEquals(Color.RED, out.getPixel(7, 7))
        assertEquals(0, Color.alpha(out.getPixel(0, 0)))
        val out2 = renderFreeTransformBitmap(src, ft.copy(scaleX = 2f, scaleY = 2f), 20, 20)
        assertEquals(Color.RED, out2.getPixel(0, 0))
        assertEquals(Color.RED, out2.getPixel(19, 19))
    }

    @Test fun controllerFreeTransformMovesScalesAppliesAndUndoes() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(20, 20, Color.WHITE))
        val before = c.layers.first().bitmap

        c.startFreeTransform()
        assertTrue(c.freeTransformActive)
        assertEquals(10f, c.freeTransform.cx, 1e-4f)
        c.moveFreeTransform(4f, -2f)
        assertEquals(14f, c.freeTransform.cx, 1e-4f)
        c.scaleFreeTransformToCorner(2, 30f, 30f)
        assertTrue(c.freeTransform.scaleX > 1f)
        c.rotateFreeTransform(450f)
        assertEquals(90f, c.freeTransform.rotationDeg, 1e-4f)
        c.rotateFreeTransform(190f)
        assertEquals(-170f, c.freeTransform.rotationDeg, 1e-4f)
        c.flipFreeTransform(true)
        assertTrue(c.freeTransform.flipH)
        c.applyFreeTransform()
        assertFalse(c.freeTransformActive)
        assertTrue(before !== c.layers.first().bitmap)
        c.undo()
        assertEquals(20, c.docW)
        assertEquals(20, c.docH)
        assertFalse(c.freeTransformActive)
        c.dispose(); scope.cancel()
    }

    @Test fun quickSelectionBrushOpaqueSelectionAndCombine() {
        // Opaque selection mask picks alpha above the threshold only.
        val src = bitmap(10, 10, Color.TRANSPARENT)
        for (y in 2..7) for (x in 3..8) src.setPixel(x, y, Color.argb(255, 200, 50, 20))
        src.setPixel(0, 0, Color.argb(100, 255, 255, 255))
        val opaque = opaqueSelectionMask(src, 0.5f)!!
        assertTrue(Color.alpha(opaque.getPixel(5, 5)) > 200)
        assertEquals(0, Color.alpha(opaque.getPixel(0, 0)))
        assertEquals(0, Color.alpha(opaque.getPixel(9, 9)))
        val bounds = selectionMaskBounds(opaque)!!
        assertEquals(3f / 10f, bounds.left, 1e-4f); assertEquals(2f / 10f, bounds.top, 1e-4f)

        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(20, 20, Color.WHITE))

        // Quick selection brush paints a circular mask.
        c.selectionCombine = SelectionCombine.Replace
        c.selectionBrushSize = 10f
        c.beginQuickSelection(10f, 10f)
        c.dragQuickSelection(14f, 10f)
        c.endQuickSelection()
        val first = c.selectionMask
        assertNotNull(first)
        assertTrue(Color.alpha(first!!.getPixel(10, 10)) > 200)
        assertTrue(Color.alpha(first.getPixel(14, 10)) > 200)
        assertEquals(0, Color.alpha(first.getPixel(0, 0)))

        // Subtract erases part of the existing mask, leaving the rest.
        c.selectionCombine = SelectionCombine.Subtract
        c.selectionBrushSize = 2f
        c.beginQuickSelection(10f, 10f)
        c.endQuickSelection()
        val second = c.selectionMask!!
        assertEquals(0, Color.alpha(second.getPixel(10, 10)))
        assertTrue(Color.alpha(second.getPixel(14, 10)) > 200)

        // Opaque selection on a layer with transparency.
        val layer = c.layers.first().bitmap
        layer.eraseColor(Color.TRANSPARENT)
        for (y in 5..14) for (x in 6..15) layer.setPixel(x, y, Color.RED)
        c.clearSelection()
        c.selectionCombine = SelectionCombine.Replace
        assertTrue(c.selectOpaque())
        assertTrue(Color.alpha(c.selectionMask!!.getPixel(10, 10)) > 200)
        assertEquals(0, Color.alpha(c.selectionMask!!.getPixel(1, 1)))
        c.dispose(); scope.cancel()
    }

    @Test fun inAppClipboardHistoryPasteAnywhereAndClear() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(24, 24, Color.WHITE))
        c.layers.first().bitmap.setPixel(4, 4, Color.RED)

        // Two different copies become two separate history entries; the newest is active.
        c.beginSelection(1f, 1f); c.dragSelection(8f, 8f); c.endSelection()
        assertTrue(c.copySelection())
        c.clearSelection()
        c.beginSelection(12f, 12f); c.dragSelection(20f, 20f); c.endSelection()
        assertTrue(c.copySelection())
        assertEquals(2, c.clipboardItems.size)
        val second = c.clipboardItems[0]
        val first = c.clipboardItems[1]
        assertEquals(second.id, c.clipboardSelectedId)
        assertTrue(first.bitmap.width > 0 && second.bitmap.width > 0)

        // Selecting an older entry changes the active paste source, and paste-anywhere places it.
        assertTrue(c.selectClipboardItem(first.id))
        assertEquals(first.id, c.clipboardSelectedId)
        val before = c.layers.size
        assertTrue(c.pasteClipboardAt(16f, 5f))
        assertEquals(before + 1, c.layers.size)
        val pasted = c.layers.first { it.id == c.selectedId }.bitmap
        // Pasted block is centred at (16,5): its own pixels are opaque while the far corner is empty.
        assertTrue((0 until 24).any { y -> (0 until 24).any { x -> Color.alpha(pasted.getPixel(x, y)) > 0 } })
        assertEquals(0, Color.alpha(pasted.getPixel(23, 23)))

        // Copying the whole image adds another entry at the front.
        assertTrue(c.copyDocumentToClipboard())
        assertEquals(3, c.clipboardItems.size)
        assertEquals("${24} × ${24}", "${c.clipboardW} × ${c.clipboardH}")

        // Removing the active entry falls back to the next one; clearing empties everything.
        val active = c.clipboardSelectedId
        c.deleteClipboardItem(active)
        assertEquals(2, c.clipboardItems.size)
        assertTrue(c.hasClipboard)
        assertTrue(c.clipboardSelectedId != active)
        c.clearClipboardHistory()
        assertTrue(c.clipboardItems.isEmpty())
        assertFalse(c.hasClipboard)
        c.dispose(); scope.cancel()
    }

    @Test fun selectionClipboardCutCopyMergedPasteAndFloatingTransform() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(20, 20, Color.WHITE))
        c.layers.first().bitmap.setPixel(3, 3, Color.RED)

        // Rectangular selection covering doc pixels x=2..7, y=2..6.
        c.beginSelection(2f, 2f); c.dragSelection(8f, 7f); c.endSelection()
        assertNotNull(c.selectionMask)
        assertTrue(c.copySelection())
        assertTrue(c.hasClipboard)
        assertTrue(c.clipboardW in 5..6 && c.clipboardH in 4..5)

        // Paste centred as a new layer above the active layer, clipboard reusable.
        val layersBefore = c.layers.size
        assertTrue(c.pasteClipboard(inPlace = false))
        assertEquals(layersBefore + 1, c.layers.size)
        assertEquals(c.layers[1].id, c.selectedId)
        assertTrue(c.hasClipboard)

        // Cut erases the selected pixels from the active layer and updates the clipboard.
        c.selectLayer(c.layers.first().id)
        val target = c.layers.first().bitmap
        c.beginSelection(2f, 2f); c.dragSelection(8f, 7f); c.endSelection()
        assertTrue(c.cutSelection())
        assertEquals(0, Color.alpha(c.layers.first().bitmap.getPixel(3, 3)))
        assertEquals(255, Color.alpha(c.layers.first().bitmap.getPixel(15, 15)))
        assertTrue(c.copyMergedSelection())

        // Selection-aware free transform floats only the selected pixels: moving 10 px right
        // leaves a transparent hole at the old spot and paints the pixels at the new spot.
        val c2 = ImageEditorController(app, scope)
        setDocument.invoke(c2, bitmap(20, 20, Color.WHITE))
        c2.beginSelection(2f, 2f); c2.dragSelection(8f, 7f); c2.endSelection()
        c2.startFreeTransform()
        assertTrue(c2.freeTransformActive)
        assertTrue(c2.freeTransformSelectionOnly)
        assertTrue(c2.freeTransform.srcW in 5..6 && c2.freeTransform.srcH in 4..5)
        c2.moveFreeTransform(10f, 0f)
        c2.applyFreeTransform()
        assertFalse(c2.freeTransformActive)
        assertFalse(c2.freeTransformSelectionOnly)
        assertEquals(0, Color.alpha(c2.layers.first().bitmap.getPixel(3, 3)))
        assertEquals(255, Color.alpha(c2.layers.first().bitmap.getPixel(13, 3)))
        c2.undo()
        assertEquals(255, Color.alpha(c2.layers.first().bitmap.getPixel(3, 3)))

        // Move tool moves the marching-ants mask with the selected pixels.
        val c3 = ImageEditorController(app, scope)
        setDocument.invoke(c3, bitmap(20, 20, Color.WHITE))
        c3.moveSelectionOnly = true
        c3.beginSelection(2f, 2f); c3.dragSelection(7f, 7f); c3.endSelection()
        assertNotNull(c3.selectionBounds)
        val beforeLeft = c3.selectionBounds!!.left
        c3.beginMove(4f, 4f); c3.dragMove(9f, 4f); c3.endMove()
        assertNotNull(c3.selectionBounds)
        assertTrue(c3.selectionBounds!!.left > beforeLeft + 0.1f)
        c.dispose(); c2.dispose(); c3.dispose(); scope.cancel()
    }

    @Test fun toolboxInputApplyLayerReplaceAndUndo() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(10, 10, Color.WHITE))

        val input = c.createToolboxInput()
        assertNotNull(input)
        assertEquals(10, input!!.width)
        assertEquals(Color.WHITE, input.getPixel(2, 2))

        // Apply as a new layer; undo removes it.
        val red = bitmap(10, 10, Color.RED)
        c.importToolboxResult(red, replaceDocument = false)
        assertEquals(2, c.layers.size)
        assertEquals(Color.RED, c.layers.first { it.id == c.selectedId }.bitmap.getPixel(0, 5))
        c.undo()
        assertEquals(1, c.layers.size)
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(0, 5))

        // Different-size result replaces the document and can be undone.
        val blue = bitmap(6, 4, Color.BLUE)
        c.importToolboxResult(blue, replaceDocument = true)
        assertEquals(6, c.docW); assertEquals(4, c.docH)
        assertEquals(1, c.layers.size)
        assertEquals(Color.BLUE, c.layers.first().bitmap.getPixel(1, 1))
        c.undo()
        assertEquals(10, c.docW); assertEquals(10, c.docH)
        assertEquals(Color.WHITE, c.layers.first().bitmap.getPixel(1, 1))
        c.dispose(); scope.cancel()
    }
}
