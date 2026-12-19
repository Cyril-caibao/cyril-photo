package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PhotoCraftAdjustmentsTest {

    private fun bitmap(w: Int = 2, h: Int = 2, vararg colors: Int): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h) { colors[it % colors.size] }
        b.setPixels(px, 0, w, 0, 0, w, h)
        return b
    }

    private fun apply(src: Bitmap, p: PhotoAdjustParams): Bitmap = applyPhotoAdjust(src, p)

    private fun close(a: Int, b: Int, tol: Int = 2) = assertTrue("expected $b±$tol but was $a", abs(a - b) <= tol)

    private fun ch(color: Int): IntArray = intArrayOf(Color.red(color), Color.green(color), Color.blue(color), Color.alpha(color))

    // ---- Curves spline & histogram -----------------------------------------

    @Test fun curvesIdentitySplineIsLinear() {
        val s = curveSamples(IdentityCurve, 11)
        for (i in 0..10) assertTrue(abs(s[i] - i / 10f) < 1e-4f)
        assertTrue(isIdentityCurve(IdentityCurve))
        assertTrue(isIdentityCurve(listOf(CurvePoint(0f, 0f), CurvePoint(0.4f, 0.4f), CurvePoint(1f, 1f))))
        assertFalse(isIdentityCurve(listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.7f), CurvePoint(1f, 1f))))
    }

    @Test fun curvesNaturalSplinePassesThroughControlPoints() {
        val pts = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.75f), CurvePoint(1f, 1f))
        val s = curveSamples(pts, 11)
        assertTrue(abs(s[0] - 0f) < 1e-4f)
        assertTrue(abs(s[5] - 0.75f) < 1e-3f)
        assertTrue(abs(s[10] - 1f) < 1e-4f)
        // Natural spline is monotone for these points.
        for (i in 1..10) assertTrue("sample $i fell", s[i] >= s[i - 1] - 1e-4f)
        // Points are sorted and clamped when sanitised; duplicate x is dropped.
        val clean = sanitizeCurve(listOf(CurvePoint(1.5f, 2f), CurvePoint(0.5f, -1f), CurvePoint(0.5f, 0.2f), CurvePoint(-1f, 0f)))
        assertEquals(3, clean.size)
        assertTrue(clean.all { it.x in 0f..1f && it.y in 0f..1f })
    }

    @Test fun curvesNaturalSplineMatchesPhotoCraftOracle() {
        // photocraft compose::adjust::curve_samples oracle (curve_samples_preserve_spline_and_endpoint_behavior):
        // natural cubic spline through (0,0) (0.5,1) (1,0), x=1/4 and 3/4 output 11/16.
        val peak = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 1f), CurvePoint(1f, 0f))
        val s5 = curveSamples(peak, 5)
        val want5 = floatArrayOf(0f, 0.6875f, 1f, 0.6875f, 0f)
        for (i in want5.indices) assertEquals("sample $i", want5[i], s5[i], 1e-5f)
        // Constant outside the end points after sorting.
        val unsorted = listOf(CurvePoint(0.75f, 0.8f), CurvePoint(0.25f, 0.2f))
        val u5 = curveSamples(unsorted, 5)
        val wantU = floatArrayOf(0.2f, 0.2f, 0.5f, 0.8f, 0.8f)
        for (i in wantU.indices) assertEquals("unsorted $i", wantU[i], u5[i], 1e-5f)
        // Empty/one point -> identity; one sample -> first output; zero samples -> empty.
        val ident = curveSamples(emptyList(), 3)
        for (i in 0..2) assertEquals(i / 2f, ident[i], 1e-5f)
        assertEquals(0f, curveSamples(peak, 1)[0], 1e-5f)
        assertEquals(0, curveSamples(peak, 0).size)
        // 256-level curve differs from the old Fritsch-Carlson monotone chain: natural cubic overshoots.
        val bumpy = listOf(CurvePoint(0f, 0f), CurvePoint(0.15f, 0.2f), CurvePoint(0.35f, 0.9f), CurvePoint(0.65f, 0.9f), CurvePoint(1f, 1f))
        val s256 = curveSamples(bumpy, 256)
        var dips = 0
        for (i in 1 until s256.size) if (s256[i] < s256[i - 1] - 1e-3f) dips++
        assertTrue("natural cubic should oscillate on the bumpy points", dips > 0)
        // Adding a corner splits into natural runs but is continuous at the corner.
        val cornerPts = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.8f, corner = true), CurvePoint(1f, 1f))
        val sc = curveSamples(cornerPts, 101)
        assertEquals(0f, sc[0], 1e-4f); assertEquals(0.8f, sc[50], 1e-3f); assertEquals(1f, sc[100], 1e-4f)
    }

    @Test fun curvesAdjustmentAppliesChannelThenMasterAndPreservesAlpha() {
        val src = bitmap(1, 1, Color.argb(128, 100, 100, 100))
        val redCurve = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.8f), CurvePoint(1f, 1f))
        val master = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.3f), CurvePoint(1f, 1f))
        val p = PhotoAdjustParams(
            kind = PhotoAdjustmentKind.Curves,
            curveSet = CurveSet(master = master, red = redCurve),
        )
        val out = apply(src, p)
        val c = ch(out.getPixel(0, 0))
        val redAfter = curveSamples(redCurve, 256)[100] // at input 100/255 sample index 100
        val expectedRed = curveSamples(master, 256)[(redAfter * 255f).roundToInt().coerceIn(0, 255)] * 255f
        val expectedGreen = curveSamples(master, 256)[100] * 255f
        close(c[0], expectedRed.roundToInt(), 4)
        close(c[1], expectedGreen.roundToInt(), 4)
        // Master curve applies to blue as well, after the per-channel (identity) curve.
        close(Color.blue(out.getPixel(0, 0)), expectedGreen.roundToInt(), 4)
        assertEquals(128, c[3])
        // Original untouched.
        assertEquals(100, Color.red(src.getPixel(0, 0)))
    }

    @Test fun channelCurveAppliesSelectedPlaneLutOnlyAndKeepsOtherChannels() {
        // Viewing the Blue channel and editing Curves: only the blue plane goes through the
        // blue curve (rounded to a whole level) then the master curve; red/green curves and the
        // other colour channels stay untouched. Previously the extracted gray plane was fed
        // through all three channel curves and luminance-weighted, so Blue edits barely showed.
        val src = bitmap(1, 1, Color.argb(128, 10, 20, 100))
        val blueCurve = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.8f), CurvePoint(1f, 1f))
        val master = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.3f), CurvePoint(1f, 1f))
        val redInvert = listOf(CurvePoint(0f, 1f), CurvePoint(1f, 0f))
        val greenInvert = listOf(CurvePoint(0f, 1f), CurvePoint(1f, 0f))
        val p = PhotoAdjustParams(
            kind = PhotoAdjustmentKind.Curves,
            curveSet = CurveSet(master = master, red = redInvert, green = greenInvert, blue = blueCurve),
        )
        val out = applyPhotoAdjustForChannel(src, p, ColorChannel.Blue)
        val c = ch(out.getPixel(0, 0))
        val blueAfter = curveSamples(blueCurve, 256)[100]
        val expectedBlue = (curveSamples(master, 256)[(blueAfter * 255f).roundToInt().coerceIn(0, 255)] * 255f).roundToInt()
        close(c[2], expectedBlue, 4)
        assertEquals(10, c[0])
        assertEquals(20, c[1])
        assertEquals(128, c[3])
        // The un-isolated RGB renderer applies every channel, proving the channel path is selective.
        val rgbOut = apply(src, p)
        val rgb = ch(rgbOut.getPixel(0, 0))
        val expR = (curveSamples(master, 256)[(curveSamples(redInvert, 256)[10] * 255f).roundToInt().coerceIn(0, 255)] * 255f).roundToInt()
        close(rgb[0], expR, 5)
    }

    @Test fun histogramCountsOpaquePixels() {
        val src = bitmap(2, 2, Color.argb(255, 255, 0, 0), Color.argb(255, 0, 255, 0), Color.argb(0, 10, 10, 10), Color.argb(255, 0, 0, 255))
        val red = computeHistogram(src, ColorChannel.Red, 64)
        assertEquals(3, red.sum())
        assertEquals(1, red[63]) // 255 -> last bin
        val blue = computeHistogram(src, ColorChannel.Blue, 64)
        assertEquals(3, blue.sum())
        assertEquals(2, blue[0]) // red and green pixels have blue = 0
        assertEquals(1, blue[63])
        val rgb = computeHistogram(src, ColorChannel.Rgb, 64)
        assertEquals(3, rgb.sum())
    }

    // ---- Levels -------------------------------------------------------------

    @Test fun levelsGammaMatchesToeFormulaAtEndpoints() {
        assertTrue(abs(levelsGamma(0f, 2f)) < 1e-5f)
        assertTrue(abs(levelsGamma(1f, 2f) - 1f) < 1e-4f)
        // g <= 1 is a plain power curve.
        assertTrue(abs(levelsGamma(0.25f, 0.5f) - 0.25f.pow(2f)) < 1e-5f)
    }

    @Test fun levelsAdjustmentClipsToInputRangeAndMapsToOutputRange() {
        val src = bitmap(3, 1, Color.argb(255, 20, 20, 20), Color.argb(255, 128, 128, 128), Color.argb(255, 240, 240, 240))
        val levels = LevelsSet(master = LevelsChannel(inBlack = 50f, inWhite = 200f, gamma = 1f, outBlack = 30f, outWhite = 220f))
        val out = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Levels, levels = levels))
        val dark = Color.red(out.getPixel(0, 0))
        val mid = Color.red(out.getPixel(1, 0))
        val bright = Color.red(out.getPixel(2, 0))
        assertTrue("dark=$dark", dark <= 35)
        assertEquals(255, Color.alpha(out.getPixel(1, 0)))
        assertTrue("bright=$bright", bright >= 215)
        assertTrue(mid in 100..160)
        // Per-channel levels only touch the chosen component.
        val per = LevelsSet(red = LevelsChannel(inBlack = 0f, inWhite = 255f, gamma = 1f, outBlack = 0f, outWhite = 128f))
        val o2 = apply(bitmap(1, 1, Color.argb(255, 200, 200, 200)), PhotoAdjustParams(kind = PhotoAdjustmentKind.Levels, levels = per))
        val c = ch(o2.getPixel(0, 0))
        close(c[0], 100, 3)
        close(c[1], 200, 1)
        close(c[2], 200, 1)
    }

    // ---- Brightness/Contrast, Exposure & tone ops ---------------------------

    @Test fun brightnessContrastModernAndLegacyDifferAndMatchLegacyFormula() {
        val src = bitmap(1, 1, Color.argb(255, 128, 64, 200))
        val legacy = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.BrightnessContrast, bc = BrightnessContrastParams(50f, 30f, legacy = true)))
        val modern = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.BrightnessContrast, bc = BrightnessContrastParams(50f, 30f, legacy = false)))
        // Legacy: ((v + 50/255 - 128/255) * 1/0.7 + 128/255) clamped.
        val v = 128f / 255f
        val expected = (((v + 50f / 255f - 128f / 255f) * (1f / 0.7f) + 128f / 255f) * 255f).roundToInt()
        close(Color.red(legacy.getPixel(0, 0)), expected, 2)
        assertTrue(Color.red(modern.getPixel(0, 0)) != Color.red(legacy.getPixel(0, 0)))
        // Neutral BC is identity.
        val id = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.BrightnessContrast, bc = BrightnessContrastParams()))
        assertEquals(src.getPixel(0, 0), id.getPixel(0, 0))
    }

    @Test fun modernBrightnessPinsBlackAndWhiteAndIsMonotone() {
        assertTrue(abs(modernBrightness(0f, 80f)) < 1e-4f)
        assertTrue(abs(modernBrightness(1f, 80f) - 1f) < 1e-4f)
        assertTrue(modernBrightness(0.5f, 50f) > 0.5f)
        assertTrue(modernBrightness(0.5f, -50f) < 0.5f)
        var prev = -1f
        for (i in 0..100) {
            val y = modernBrightness(i / 100f, 120f)
            assertTrue(y >= prev - 1e-4f)
            prev = y
        }
        assertEquals(0.5f, modernContrast(0.5f, 80f), 1e-3f)
        assertTrue(modernContrast(0.25f, 60f) < 0.25f)
        assertTrue(modernContrast(0.75f, 60f) > 0.75f)
    }

    @Test fun exposureInvertPosterizeThreshold() {
        val src = bitmap(4, 1,
            Color.argb(255, 0, 0, 0),
            Color.argb(255, 128, 128, 128),
            Color.argb(255, 255, 255, 255),
            Color.argb(64, 30, 40, 50),
        )
        val inv = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Invert))
        val c0 = ch(inv.getPixel(0, 0)); assertEquals(255, c0[0]); assertEquals(255, c0[3])
        val c1 = ch(inv.getPixel(1, 0)); close(c1[0], 127, 1)
        assertEquals(64, Color.alpha(inv.getPixel(3, 0)))
        close(Color.red(inv.getPixel(3, 0)), 225, 4)

        val expUp = apply(bitmap(1, 1, Color.argb(255, 128, 128, 128)), PhotoAdjustParams(kind = PhotoAdjustmentKind.Exposure, exposure = ExposureParams(exposure = 1f)))
        assertTrue(Color.red(expUp.getPixel(0, 0)) > 128)
        val expDown = apply(bitmap(1, 1, Color.argb(255, 128, 128, 128)), PhotoAdjustParams(kind = PhotoAdjustmentKind.Exposure, exposure = ExposureParams(exposure = -1f)))
        assertTrue(Color.red(expDown.getPixel(0, 0)) < 128)
        val expNeutral = apply(bitmap(1, 1, Color.argb(255, 128, 128, 128)), PhotoAdjustParams(kind = PhotoAdjustmentKind.Exposure, exposure = ExposureParams()))
        close(Color.red(expNeutral.getPixel(0, 0)), 128, 1)

        assertTrue(abs(posterizeValue(0f, 2) - 0f) < 1e-4f)
        assertTrue(abs(posterizeValue(0.49f, 2) - 0f) < 1e-4f)
        assertTrue(abs(posterizeValue(0.55f, 2) - 1f) < 1e-4f)
        val post = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Posterize, posterizeLevels = 2))
        assertEquals(0, Color.red(post.getPixel(0, 0)))
        assertEquals(255, Color.red(post.getPixel(1, 0)))
        assertEquals(255, Color.red(post.getPixel(2, 0)))

        val thr = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Threshold, thresholdLevel = 128f))
        assertEquals(0, Color.red(thr.getPixel(0, 0)))
        assertEquals(255, Color.red(thr.getPixel(2, 0)))
        assertTrue(Color.red(thr.getPixel(1, 0)) == 0 || Color.red(thr.getPixel(1, 0)) == 255)
    }

    // ---- Colour adjustments --------------------------------------------------

    @Test fun vibranceSaturationHueColorizeAndColorBalance() {
        val src = bitmap(1, 1, Color.argb(255, 200, 100, 50))
        val vib = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Vibrance, vibrance = VibranceParams(60f, 0f)))
        assertTrue("vibrance should broaden channel spread", ch(vib.getPixel(0, 0))[0] - ch(vib.getPixel(0, 0))[2] >= 150)
        val desat = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Vibrance, vibrance = VibranceParams(0f, -100f)))
        val dc = ch(desat.getPixel(0, 0))
        assertTrue(dc[0] - dc[2] < 150)
        val neutralVib = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.Vibrance, vibrance = VibranceParams()))
        assertEquals(src.getPixel(0, 0), neutralVib.getPixel(0, 0))

        val hue = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.HueSaturation, hueSat = HueSaturationParams(hue = 120f, saturation = 0f, lightness = 0f)))
        val hc = ch(hue.getPixel(0, 0))
        assertTrue("hue rotate should move max toward green: ${hc.toList()}", hc[1] > hc[0] || hc[1] > hc[2])
        val colorized = apply(bitmap(1, 1, Color.argb(255, 128, 128, 128)), PhotoAdjustParams(kind = PhotoAdjustmentKind.HueSaturation, hueSat = HueSaturationParams(hue = 120f, saturation = 40f, lightness = 0f, colorize = true)))
        val cc = ch(colorized.getPixel(0, 0))
        assertTrue("colorize 120 should be greenish: ${cc.toList()}", cc[1] > cc[0] && cc[1] > cc[2])

        val cb = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorBalance, colorBalance = ColorBalanceParams(midtones = listOf(50f, 0f, 0f))))
        val cbc = ch(cb.getPixel(0, 0))
        assertTrue("color balance red midtone should shift: ${cbc.toList()}", cb.getPixel(0, 0) != src.getPixel(0, 0))
        val cbNeutral = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorBalance, colorBalance = ColorBalanceParams()))
        assertEquals(src.getPixel(0, 0), cbNeutral.getPixel(0, 0))
    }

    @Test fun blackWhitePhotoFilterChannelMixerGradientMapSelectiveColor() {
        val red = bitmap(1, 1, Color.argb(255, 255, 0, 0))
        val bw = apply(red, PhotoAdjustParams(kind = PhotoAdjustmentKind.BlackWhite))
        val bc = ch(bw.getPixel(0, 0))
        close(bc[0], 102, 2)
        assertTrue(bc[0] == bc[1] && bc[1] == bc[2])
        val bwTint = apply(red, PhotoAdjustParams(kind = PhotoAdjustmentKind.BlackWhite, blackWhiteTint = true))
        val tc = ch(bwTint.getPixel(0, 0))
        assertTrue(tc[0] > tc[2])

        val gray = bitmap(1, 1, Color.argb(255, 128, 128, 128))
        val pf = apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.PhotoFilter, photoFilterColor = 0, photoFilterDensity = 0.6f))
        val pc = ch(pf.getPixel(0, 0))
        assertTrue("warm filter R>B: ${pc.toList()}", pc[0] > pc[2])
        val pfNeutral = apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.PhotoFilter, photoFilterDensity = 0f))
        assertEquals(gray.getPixel(0, 0), pfNeutral.getPixel(0, 0))
        val pfPreserve = apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.PhotoFilter, photoFilterDensity = 0.6f, photoFilterPreserve = true))
        assertNotNull(pfPreserve)

        val colored = bitmap(1, 1, Color.argb(255, 100, 150, 50))
        val mixer = apply(colored, PhotoAdjustParams(kind = PhotoAdjustmentKind.ChannelMixer, mixer = ChannelMixerParams(matrix = listOf(listOf(40f, 40f, 20f, 0f), listOf(0f, 100f, 0f, 0f), listOf(0f, 0f, 100f, 0f)), monochrome = true)))
        val mc = ch(mixer.getPixel(0, 0))
        val expectedGray = 0.4f * 100f + 0.4f * 150f + 0.2f * 50f
        close(mc[0], expectedGray.roundToInt(), 2)
        assertTrue(mc[0] == mc[1] && mc[1] == mc[2])
        val mixerNeutral = apply(colored, PhotoAdjustParams(kind = PhotoAdjustmentKind.ChannelMixer))
        assertEquals(colored.getPixel(0, 0), mixerNeutral.getPixel(0, 0))

        val grad = apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.GradientMap, gradient = GradientMapParams(preset = 1)))
        val gc = ch(grad.getPixel(0, 0))
        assertTrue("purple-orange midtone should be chromatic: ${gc.toList()}", maxOf(gc[0], gc[1], gc[2]) - minOf(gc[0], gc[1], gc[2]) > 20)
        val gradRev = apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.GradientMap, gradient = GradientMapParams(preset = 0, reverse = true)))
        close(Color.red(gradRev.getPixel(0, 0)), 128, 3)
        assertNotNull(apply(gray, PhotoAdjustParams(kind = PhotoAdjustmentKind.GradientMap, gradient = GradientMapParams(preset = 2, dither = true))))

        val sel = apply(red, PhotoAdjustParams(kind = PhotoAdjustmentKind.SelectiveColor, selective = SelectiveColorParams().withInk(0, 0, 50f)))
        val sc = ch(sel.getPixel(0, 0))
        assertTrue("reds cyan +50 should reduce red: ${sc.toList()}", sc[0] in 120..136)
        val selRel = apply(red, PhotoAdjustParams(kind = PhotoAdjustmentKind.SelectiveColor, selective = SelectiveColorParams(relative = true).withInk(0, 0, 100f)))
        close(Color.red(selRel.getPixel(0, 0)), 255, 1)
        val selNeutral = apply(colored, PhotoAdjustParams(kind = PhotoAdjustmentKind.SelectiveColor))
        assertEquals(colored.getPixel(0, 0), selNeutral.getPixel(0, 0))
    }

    @Test fun colorLookupCubeParsingAndSampling() {
        val identityCube = buildString {
            appendLine("TITLE \"identity\"")
            appendLine("LUT_3D_SIZE 2")
            appendLine("DOMAIN_MIN 0 0 0")
            appendLine("DOMAIN_MAX 1 1 1")
            for (b in listOf(0f, 1f)) for (g in listOf(0f, 1f)) for (r in listOf(0f, 1f)) appendLine("$r $g $b")
        }
        val lut = parseCubeLut(identityCube)
        assertNotNull(lut)
        assertEquals(2, lut!!.size)
        val tri = lut.sample(0.25f, 0.5f, 0.75f, false)
        val tet = lut.sample(0.25f, 0.5f, 0.75f, true)
        close((tri[0] * 255).roundToInt(), 64, 1)
        close((tri[1] * 255).roundToInt(), 128, 1)
        close((tri[2] * 255).roundToInt(), 191, 1)
        for (i in 0..2) assertTrue(abs(tri[i] - tet[i]) < 1e-3f)
        assertNull(parseCubeLut("LUT_3D_SIZE 2\n0 0 0\n"))
        assertNull(parseCubeLut("LUT_1D_SIZE 16\n0 0 0\n1 1 1\n"))
        assertNull(parseCubeLut("LUT_3D_SIZE 70\n"))
        // Builtin warm look increases red / decreases blue; tetrahedral & dither run.
        val src = bitmap(1, 1, Color.argb(255, 120, 120, 120))
        val warm = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorLookup, lookup = LookupParams(lookIndex = 1)))
        val wc = ch(warm.getPixel(0, 0))
        assertTrue(wc[0] > wc[2])
        val tetOut = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorLookup, lookup = LookupParams(lookIndex = 2, tetrahedral = true, dither = true)))
        assertNotNull(tetOut)
        val none = apply(src, PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorLookup, lookup = LookupParams(lookIndex = 0)))
        assertEquals(src.getPixel(0, 0), none.getPixel(0, 0))
    }

    @Test fun allSixteenKindsApplyAndPreserveTransparencyAndOriginal() {
        val src = bitmap(2, 2,
            Color.argb(255, 100, 150, 200),
            Color.argb(255, 220, 80, 40),
            Color.argb(0, 30, 30, 30),
            Color.argb(128, 60, 200, 120),
        )
        val active: List<PhotoAdjustParams> = listOf(
            PhotoAdjustParams(kind = PhotoAdjustmentKind.BrightnessContrast, bc = BrightnessContrastParams(30f, 10f)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Levels, levels = LevelsSet(master = LevelsChannel(inWhite = 200f, gamma = 1.4f))),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves, curveSet = CurveSet(master = listOf(CurvePoint(0f, 0f), CurvePoint(0.5f, 0.78f), CurvePoint(1f, 1f)))),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Exposure, exposure = ExposureParams(exposure = 0.8f, offset = 0.02f, gamma = 1.1f)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Vibrance, vibrance = VibranceParams(60f, 20f)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.HueSaturation, hueSat = HueSaturationParams(40f, 25f, 10f)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorBalance, colorBalance = ColorBalanceParams(shadows = listOf(20f, 0f, -20f), midtones = listOf(10f, 0f, -10f), highlights = listOf(20f, 10f, 0f))),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.BlackWhite),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.PhotoFilter, photoFilterColor = 1, photoFilterDensity = 0.5f),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.ChannelMixer, mixer = ChannelMixerParams(matrix = listOf(listOf(50f, 50f, 0f, 0f), listOf(0f, 100f, 0f, 0f), listOf(0f, 0f, 100f, 0f)))),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.ColorLookup, lookup = LookupParams(lookIndex = 4)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Invert),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Posterize, posterizeLevels = 4),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.Threshold, thresholdLevel = 110f),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.GradientMap, gradient = GradientMapParams(preset = 3)),
            PhotoAdjustParams(kind = PhotoAdjustmentKind.SelectiveColor, selective = SelectiveColorParams().withInk(0, 0, 60f)),
        )
        assertEquals(16, PhotoAdjustmentKind.entries.size)
        assertEquals(16, active.size)
        for (p in active) {
            assertEquals(p.kind, p.kind)
            assertFalse("${p.kind} should be active", isPhotoAdjustNeutral(p))
            val out = apply(src, p)
            assertEquals(2, out.width)
            assertEquals(0, Color.alpha(out.getPixel(0, 1)))
            assertEquals(0, Color.alpha(out.getPixel(0, 1)))
            assertEquals(128, Color.alpha(out.getPixel(1, 1)))
            assertTrue("${p.kind} changed nothing", out.getPixel(0, 0) != src.getPixel(0, 0) || out.getPixel(1, 0) != src.getPixel(1, 0))
            out.recycle()
        }
        // Original untouched.
        assertEquals(Color.argb(255, 100, 150, 200), src.getPixel(0, 0))
        // Neutral params report neutral and apply as identity.
        val neutral = PhotoAdjustParams(kind = PhotoAdjustmentKind.Curves)
        assertTrue(isPhotoAdjustNeutral(neutral))
        val id = apply(src, neutral)
        assertEquals(src.getPixel(0, 0), id.getPixel(0, 0))
        // Reset returns each kind to neutral where meaningful.
        assertEquals(PhotoAdjustmentKind.Invert, active[11].resetCurrent().kind)
        assertTrue(isPhotoAdjustNeutral(PhotoAdjustParams(kind = PhotoAdjustmentKind.BrightnessContrast, bc = BrightnessContrastParams()).resetCurrent()))
    }

    @Test fun vibranceTemperatureAndTintShiftWarmCoolAndMagenta() {
        val p0 = PhotoAdjustParams(kind = PhotoAdjustmentKind.Vibrance, vibrance = VibranceParams())
        assertTrue(isPhotoAdjustNeutral(p0))
        val gray = bitmap(1, 1, Color.rgb(128, 128, 128))
        val warm = applyPhotoAdjust(gray, p0.copy(vibrance = VibranceParams(temperature = 60f)))
        assertTrue("warming raises red: ${Color.red(warm.getPixel(0, 0))}", Color.red(warm.getPixel(0, 0)) > 128)
        assertTrue("warming lowers blue: ${Color.blue(warm.getPixel(0, 0))}", Color.blue(warm.getPixel(0, 0)) < 128)
        val cool = applyPhotoAdjust(gray, p0.copy(vibrance = VibranceParams(temperature = -60f)))
        assertTrue(Color.red(cool.getPixel(0, 0)) < 128 && Color.blue(cool.getPixel(0, 0)) > 128)
        val magenta = applyPhotoAdjust(gray, p0.copy(vibrance = VibranceParams(tint = 60f)))
        assertTrue("tint + raises red", Color.red(magenta.getPixel(0, 0)) > 128)
        assertTrue("tint + lowers green", Color.green(magenta.getPixel(0, 0)) < 128)
        val unchanged = applyPhotoAdjust(gray, p0)
        assertEquals(128, Color.red(unchanged.getPixel(0, 0)))
        assertFalse(isPhotoAdjustNeutral(p0.copy(vibrance = VibranceParams(tint = 5f))))
        assertFalse(isPhotoAdjustNeutral(p0.copy(vibrance = VibranceParams(temperature = -5f))))
    }

    @Test fun levelsTonePickersSetBlackWhiteAndGrayLikePhotoCraft() {
        val base = LevelsSet()
        val black = applyLevelsTonePicker(base, TonePicker.Black, 0.6f, 0.4f, 0.2f)
        assertEquals(153f, black.red.inBlack, 0.6f); assertEquals(255f, black.red.inWhite, 0.1f)
        assertEquals(102f, black.green.inBlack, 0.6f); assertEquals(255f, black.green.inWhite, 0.1f)
        assertEquals(51f, black.blue.inBlack, 0.6f); assertEquals(255f, black.blue.inWhite, 0.1f)
        val white = applyLevelsTonePicker(base, TonePicker.White, 0.6f, 0.4f, 0.2f)
        assertEquals(153f, white.red.inWhite, 0.6f); assertEquals(0f, white.red.inBlack, 0.1f)
        assertEquals(102f, white.green.inWhite, 0.6f); assertEquals(51f, white.blue.inWhite, 0.6f)
        assertTrue(white.red.inWhite > white.red.inBlack && white.blue.inWhite >= 2f)
        // Neutral gray sets each gamma so that the sampled component maps to Rec.709 luma.
        val gray = applyLevelsTonePicker(base, TonePicker.Gray, 0.6f, 0.5f, 0.4f)
        val luma = 0.6f * 0.2126f + 0.5f * 0.7152f + 0.4f * 0.0722f
        close((levelsChannelOutputAt(gray.red, 0.6f) * 255f).roundToInt(), (luma * 255f).roundToInt(), 3)
        close((levelsChannelOutputAt(gray.green, 0.5f) * 255f).roundToInt(), (luma * 255f).roundToInt(), 3)
        close((levelsChannelOutputAt(gray.blue, 0.4f) * 255f).roundToInt(), (luma * 255f).roundToInt(), 3)
        // A sample equal to the target needs no gamma move.
        val neutral = applyLevelsTonePicker(base, TonePicker.Gray, 0.5f, 0.5f, 0.5f)
        assertEquals(1f, neutral.red.gamma, 0.02f)
    }

    @Test fun curvesTonePickersMoveEndpointsAndAnchorNeutralGray() {
        val base = CurveSet()
        val black = applyCurvesTonePicker(base, TonePicker.Black, 0.6f, 0.4f, 0.2f)
        assertEquals(0.6f, black.red.first().x, 0.01f); assertEquals(0f, black.red.first().y, 0.001f)
        assertEquals(1f, black.red.last().x, 0.01f); assertEquals(1f, black.red.last().y, 0.001f)
        assertEquals(0.4f, black.green.first().x, 0.01f); assertEquals(0.2f, black.blue.first().x, 0.01f)
        val white = applyCurvesTonePicker(base, TonePicker.White, 0.6f, 0.4f, 0.2f)
        assertEquals(0.6f, white.red.last().x, 0.01f); assertEquals(1f, white.red.last().y, 0.001f)
        assertEquals(0f, white.red.first().x, 0.01f)
        assertEquals(0.4f, white.green.last().x, 0.01f); assertEquals(0.2f, white.blue.last().x, 0.01f)
        // Neutral gray anchors each channel at its sample mapped to Rec.709 luma (master identity).
        val gray = applyCurvesTonePicker(base, TonePicker.Gray, 0.6f, 0.5f, 0.4f)
        val luma = 0.6f * 0.2126f + 0.5f * 0.7152f + 0.4f * 0.0722f
        val redAnchor = gray.red.firstOrNull { abs(it.x - 0.6f) < 0.02f }
        val greenAnchor = gray.green.firstOrNull { abs(it.x - 0.5f) < 0.02f }
        val blueAnchor = gray.blue.firstOrNull { abs(it.x - 0.4f) < 0.02f }
        assertNotNull(redAnchor); assertNotNull(greenAnchor); assertNotNull(blueAnchor)
        assertEquals(luma, redAnchor!!.y, 0.02f); assertEquals(luma, greenAnchor!!.y, 0.02f); assertEquals(luma, blueAnchor!!.y, 0.02f)
        // Master curve stays untouched by the gray picker.
        assertEquals(base.master, gray.master)
    }

}
