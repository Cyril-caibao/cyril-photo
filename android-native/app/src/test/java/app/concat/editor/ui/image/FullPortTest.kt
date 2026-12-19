package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FullPortTest {
    private fun bitmap(w: Int, h: Int, color: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    @Before fun loadTables() {
        val cl = javaClass.classLoader!!
        MeasuredColorTables.load(cl.getResourceAsStream("temperature_tint.bin"), cl.getResourceAsStream("vibrance_modern.bin"))
    }

    @Test fun measuredTemperatureTintMatchesPhotoCraftOracle() {
        assertTrue(MeasuredColorTables.hasTemperatureTint)
        val a = MeasuredColorTables.temperatureTint(floatArrayOf(0.5f, 0.5f, 0.5f), 50f, 0f)!!
        assertEquals(0.790196f, a[0], 2e-5f); assertEquals(0.664706f, a[1], 2e-5f); assertEquals(0.468627f, a[2], 2e-5f)
        val b = MeasuredColorTables.temperatureTint(floatArrayOf(0.4f, 0.6f, 0.8f), 0f, 60f)!!
        assertEquals(0.526716f, b[0], 2e-5f); assertEquals(0.596814f, b[1], 2e-5f); assertEquals(0.909069f, b[2], 2e-5f)
        val c = MeasuredColorTables.temperatureTint(floatArrayOf(0.72f, 0.31f, 0.15f), -25f, 40f)!!
        assertEquals(0.743529f, c[0], 2e-5f); assertEquals(0.317377f, c[1], 2e-5f); assertEquals(0.344779f, c[2], 2e-5f)
        val same = MeasuredColorTables.temperatureTint(floatArrayOf(0.2f, 0.4f, 0.6f), 0f, 0f)!!
        assertEquals(0.2f, same[0], 1e-6f); assertEquals(0.6f, same[2], 1e-6f)
    }

    @Test fun measuredModernVibranceAppliesToSingleSlider() {
        assertTrue(MeasuredColorTables.hasModernVibrance)
        val c = floatArrayOf(0.55f, 0.35f, 0.25f)
        val v = MeasuredColorTables.modernVibrance(c, 50f, 0f)!!
        assertTrue(abs(v[0] - c[0]) + abs(v[1] - c[1]) + abs(v[2] - c[2]) > 0.02f)
        // Both sliders non-zero keep the older maths, exactly like PhotoCraft's applies().
        assertEquals(null, MeasuredColorTables.modernVibrance(c, 30f, 30f))
        val rebuilt = vibrancePixel(c.copyOf(), 50f, 0f)
        assertEquals(v[0], rebuilt[0], 1e-5f); assertEquals(v[2], rebuilt[2], 1e-5f)
    }

    @Test fun tiffRoundTripRgbAndCmyk() {
        val src = bitmap(4, 3, Color.rgb(30, 120, 220))
        src.setPixel(1, 1, Color.argb(128, 255, 0, 0))
        val rgb = TiffCodec.decode(TiffCodec.encode(src))!!
        assertEquals(4, rgb.width); assertEquals(3, rgb.height)
        assertEquals(Color.rgb(30, 120, 220), rgb.getPixel(0, 0))
        assertEquals(128, Color.alpha(rgb.getPixel(1, 1)))
        assertEquals(255, Color.red(rgb.getPixel(1, 1)))
        val red = bitmap(2, 2, Color.rgb(255, 0, 0))
        val cmykBytes = TiffCodec.encode(red, cmyk = true)
        val cmyk = TiffCodec.decode(cmykBytes)!!
        assertEquals(Color.rgb(255, 0, 0), cmyk.getPixel(0, 0))
        // PhotometricInterpretation tag (262) = 5 for CMYK, stored at IFD + 2 + 4*12 + 8.
        val order = java.nio.ByteBuffer.wrap(cmykBytes).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        val ifd = order.getInt(4)
        assertEquals(5, order.getShort(ifd + 2 + 4 * 12 + 8).toInt() and 0xFFFF)
    }

    @Test fun apngEncodesAndDecodesAllFrames() {
        val f1 = bitmap(8, 6, Color.RED); val f2 = bitmap(8, 6, Color.BLUE); val f3 = bitmap(8, 6, Color.GREEN)
        val bytes = ApngCodec.encode(listOf(f1, f2, f3), 120)
        assertTrue(bytes.size > 100)
        val frames = ApngCodec.decodeFrames(bytes)
        assertEquals(3, frames.size)
        assertEquals(Color.RED, frames[0].getPixel(2, 2))
        assertEquals(Color.BLUE, frames[1].getPixel(2, 2))
        assertEquals(Color.GREEN, frames[2].getPixel(2, 2))
        assertNotNull(decodeImageBytes(bytes))
    }

    @Test fun svgTraceProducesVectorPaths() {
        val src = bitmap(20, 20, Color.WHITE)
        val c = Canvas(src); c.drawColor(Color.rgb(250, 250, 250))
        c.drawRect(4f, 4f, 16f, 16f, Paint().apply { color = Color.rgb(20, 60, 200) })
        val svg = SvgTracer.trace(src, 4, 64)
        assertTrue(svg.startsWith("<?xml")); assertTrue(svg.contains("<svg")); assertTrue(svg.contains("<path"))
        assertTrue(svg.contains("fill=\"#")); assertTrue(svg.contains("viewBox=\"0 0 20 20\""))
        assertTrue(svg.trimEnd().endsWith("</svg>"))
    }

    @Test fun multiPagePdfHasAllPages() {
        val p = PdfWriter.encode(listOf(bitmap(40, 30, Color.RED), bitmap(20, 50, Color.BLUE), bitmap(10, 10, Color.GREEN)), 85)
        val s = String(p, Charsets.ISO_8859_1)
        assertTrue(s.startsWith("%PDF-1.4")); assertTrue(s.contains("/Count 3")); assertTrue(s.contains("/Filter /DCTDecode"))
        assertTrue(s.contains("startxref")); assertTrue(s.trimEnd().endsWith("%%EOF"))
        assertEquals(3, Regex("/Type /Page ").findAll(s).count())
    }

    @Test fun labAndCmykConversionsAreCorrect() {
        val white = ColorSpaces.rgbToLab(255, 255, 255)
        assertEquals(100f, white[0], 0.05f); assertEquals(0f, white[1], 0.05f); assertEquals(0f, white[2], 0.05f)
        val lab = ColorSpaces.rgbToLab(200, 50, 60); assertTrue(lab[1] > 40f && lab[2] > 20f)
        val red = ColorSpaces.rgbToCmyk(255, 0, 0)
        assertEquals(0f, red[0], 1e-4f); assertEquals(1f, red[1], 1e-4f); assertEquals(1f, red[2], 1e-4f); assertEquals(0f, red[3], 1e-4f)
        assertEquals(Color.rgb(255, 0, 0), ColorSpaces.cmykToRgb(red[0], red[1], red[2], red[3]))
        val report = ColorSpaces.report(bitmap(8, 8, Color.rgb(255, 0, 0)))
        assertTrue(report.contains("Lab")); assertTrue(report.contains("CMYK"))
    }

    @Test fun cloneHealSmudgeDodgeBurnAlterPixels() {
        val src = bitmap(48, 48, Color.rgb(240, 240, 240))
        for (y in 0 until 48) for (x in 0 until 24) src.setPixel(x, y, Color.RED)
        val dst = bitmap(48, 48, Color.BLUE)
        cloneDab(src, dst, 36f, 24f, 12f, 24f, 6f, 1f)
        assertTrue(Color.red(dst.getPixel(36, 24)) > 180)

        val heal = bitmap(48, 48, Color.WHITE)
        for (y in 21..26) for (x in 21..26) heal.setPixel(x, y, Color.BLACK)
        val before = Color.red(heal.getPixel(23, 23))
        healDab(heal, 23.5f, 23.5f, 6f, 1f)
        assertTrue(Color.red(heal.getPixel(23, 23)) > before + 20)

        val smudge = bitmap(32, 32, Color.WHITE)
        for (y in 0 until 32) for (x in 0 until 16) smudge.setPixel(x, y, Color.BLACK)
        smudgeDab(smudge, 17f, 16f, 5f, 0f, 5f, 1f)
        assertTrue(Color.red(smudge.getPixel(19, 16)) < 200)

        val tone = bitmap(16, 16, Color.rgb(120, 120, 120))
        dodgeBurnDab(tone, 8f, 8f, 5f, dodge = true, opacity = 1f)
        assertTrue(Color.red(tone.getPixel(8, 8)) > 150)
        dodgeBurnDab(tone, 8f, 8f, 5f, dodge = false, opacity = 1f)
        assertTrue(Color.red(tone.getPixel(8, 8)) < 150)
    }

    @Test fun liquifyWarpMovesBoundaryPixels() {
        val src = bitmap(48, 48, Color.WHITE)
        for (y in 0 until 48) for (x in 0 until 24) src.setPixel(x, y, Color.RED)
        val dst = src.copy(Bitmap.Config.ARGB_8888, true)
        liquifyDab(src, dst, 24f, 24f, 10f, 6f, 0f, LiquifyMode.Push, 1f)
        var changed = 0
        for (y in 0 until 48) for (x in 0 until 48) if (src.getPixel(x, y) != dst.getPixel(x, y)) changed++
        assertTrue(changed > 20)
        // Twirl produces a different warp than push.
        val dst2 = src.copy(Bitmap.Config.ARGB_8888, true)
        liquifyDab(src, dst2, 24f, 24f, 10f, 6f, 4f, LiquifyMode.Twirl, 1f)
        assertTrue((0 until 48).any { y -> (0 until 48).any { x -> dst2.getPixel(x, y) != src.getPixel(x, y) } })
    }

    @Test fun magneticSegmentSnapsToStrongEdge() {
        val src = bitmap(48, 48, Color.WHITE)
        for (y in 0 until 48) { src.setPixel(24, y, Color.BLACK); src.setPixel(25, y, Color.BLACK) }
        val pts = magneticRefineSegment(src, 18f, 5f, 18f, 42f, search = 8, steps = 16)
        assertTrue(pts.size >= 15)
        val maxX = pts.maxOf { it.first }
        assertTrue("should bend towards edge x≈24, got $maxX", maxX >= 22f)
        assertTrue(pts.all { it.second in 4f..43f })
    }

    @Test fun layerStylesRenderNonDestructively() {
        val layerBmp = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
        for (y in 12 until 20) for (x in 12 until 20) layerBmp.setPixel(x, y, Color.RED)
        val layer = ImageLayer(1L, "L", layerBmp, style = LayerStyle(
            strokeEnabled = true, strokeColor = Color.GREEN, strokeWidth = 1,
            shadowEnabled = true, shadowColor = Color.BLUE, shadowRadius = 4, shadowOpacity = 1f, shadowDx = 4, shadowDy = 4,
            glowEnabled = true, glowColor = Color.YELLOW, glowRadius = 6, glowOpacity = 0.8f,
        ))
        val styled = renderStyledLayer(layer, 32, 32)!!
        assertTrue(styled != layerBmp)
        assertEquals(Color.RED, styled.getPixel(15, 15))
        // Stroke around the red square.
        assertEquals(Color.GREEN, styled.getPixel(11, 15))
        // Non-destructive: the source bitmap is untouched and has no stroke/shadow.
        assertEquals(0, Color.alpha(layerBmp.getPixel(11, 15)))
        assertEquals(0, Color.alpha(layerBmp.getPixel(23, 23)))
        // Shadow shifted by (4,4) is present outside the stroke.
        val shadow = styled.getPixel(23, 23)
        assertTrue("shadow pixel alpha expected > 0, got ${Color.alpha(shadow)}", Color.alpha(shadow) > 0)
        // Disabled style returns the original bitmap.
        assertTrue(renderStyledLayer(ImageLayer(1L, "L", layerBmp), 32, 32) === layerBmp)
    }

    @Test fun jxlDecoderDecodesCodestream() {
        val cl = javaClass.classLoader!!
        val bytes = cl.getResourceAsStream("white.jxl")!!.use { it.readBytes() }
        assertTrue(JxlSupport.looksLikeJxl(bytes))
        val bmp = JxlSupport.decode(bytes)
        assertNotNull("JXLatte should decode the conformance white.jxl sample: ${JxlSupport.lastError}", bmp)
        assertEquals(true, bmp!!.width > 0 && bmp.height > 0)
    }
}
