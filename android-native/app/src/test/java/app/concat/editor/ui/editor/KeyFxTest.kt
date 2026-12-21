package app.concat.editor.ui.editor

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The wipe masks, the cracked-glass geometry and the chart plans are all
 * numbers before they are pictures, so they can be pinned here: the engine's
 * own mask arithmetic is written out again and fed the plans, and what comes
 * back has to be the picture each one promises.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyFxTest {

    // ----- the engine's mask arithmetic, as concat-core/src/mask.rs has it -----

    /** Whether a line mask keeps the picture point ([u], [v]) on a frame [aspect] wide over tall. */
    private fun lineKeeps(mask: JSONObject, u: Double, v: Double, aspect: Double): Boolean {
        val x = mask.getDouble("x")
        val y = mask.getDouble("y")
        val turn = Math.toRadians(mask.getDouble("rotation"))
        val dx = (u - 0.5 - x) * aspect
        val dy = v - 0.5 - y
        val d = -dx * sin(turn) + dy * cos(turn)
        return if (mask.optBoolean("invert", false)) d > 0 else d < 0
    }

    // ----- wipes -----

    @Test fun everyWipeWritesOneKeyedMask() {
        for (preset in WIPE_PRESETS) {
            for (enter in listOf(true, false)) for (exit in listOf(true, false)) {
                if (!enter && !exit) continue
                val masks = wipeMasks(preset.edge, enter, exit, 0.25, 1.78)
                assertEquals(1, masks.length())
                val mask = masks.getJSONObject(0)
                assertEquals("add", mask.getString("mode"))
                assertFalse(mask.getBoolean("invert"))
                assertEquals("shape", mask.getJSONObject("source").getString("kind"))
                val keys = mask.getJSONObject("keys")
                assertTrue("${preset.edge} keys nothing", keys.length() > 0)
                for (name in keys.keys()) {
                    val track = keys.getJSONArray(name)
                    assertTrue(track.length() >= 2)
                    val first = track.getJSONObject(0)
                    val last = track.getJSONObject(track.length() - 1)
                    if (enter) assertEquals(0.0, first.getDouble("at"), 1e-9)
                    if (exit) assertEquals(1.0, last.getDouble("at"), 1e-9)
                }
            }
        }
    }

    @Test fun aSlidingWipeCrossesTheWholeFrameAndReversesOnExit() {
        val s = 0.25
        // Left to right: keeps the left, so the line's kept side grows as x goes -FAR -> +FAR.
        val ltr = wipeMask(WipeEdge.Ltr, enter = true, exit = false, share = s)
        assertEquals(-90.0, ltr.getDouble("rotation"), 1e-9)
        val ltrKeys = ltr.getJSONObject("keys").getJSONArray("x")
        assertEquals(2, ltrKeys.length())
        assertEquals(-WIPE_FAR, ltrKeys.getJSONObject(0).getDouble("value"), 1e-9)
        assertEquals(WIPE_FAR, ltrKeys.getJSONObject(1).getDouble("value"), 1e-9)
        assertEquals(s, ltrKeys.getJSONObject(1).getDouble("at"), 1e-9)
        // At the hidden end nothing of the frame is kept; at the shown end all of it is.
        assertFalse(lineKeeps(lineAt(ltr, -90.0, -WIPE_FAR), 0.05, 0.5, 1.78))
        assertTrue(lineKeeps(lineAt(ltr, -90.0, WIPE_FAR), 0.95, 0.5, 1.78))
        assertTrue(lineKeeps(lineAt(ltr, -90.0, 0.0), 0.2, 0.5, 1.78))
        assertFalse(lineKeeps(lineAt(ltr, -90.0, 0.0), 0.8, 0.5, 1.78))

        val rtl = wipeMask(WipeEdge.Rtl, enter = true, exit = false, share = s)
        assertEquals(90.0, rtl.getDouble("rotation"), 1e-9)
        assertEquals(WIPE_FAR, rtl.getJSONObject("keys").getJSONArray("x").getJSONObject(0).getDouble("value"), 1e-9)
        assertEquals(-WIPE_FAR, rtl.getJSONObject("keys").getJSONArray("x").getJSONObject(1).getDouble("value"), 1e-9)

        val ttb = wipeMask(WipeEdge.Ttb, enter = true, exit = false, share = s)
        assertEquals(0.0, ttb.getDouble("rotation"), 1e-9)
        assertEquals("y", ttb.getJSONObject("keys").keys().next())
        val btt = wipeMask(WipeEdge.Btt, enter = true, exit = false, share = s)
        assertEquals(180.0, btt.getDouble("rotation"), 1e-9)

        // Exit only runs the other way round in time: shown until 1 - s, hidden at the end.
        val out = wipeMask(WipeEdge.Ltr, enter = false, exit = true, share = s).getJSONObject("keys").getJSONArray("x")
        assertEquals(2, out.length())
        assertEquals(1.0 - s, out.getJSONObject(0).getDouble("at"), 1e-9)
        assertEquals(WIPE_FAR, out.getJSONObject(0).getDouble("value"), 1e-9)
        assertEquals(1.0, out.getJSONObject(1).getDouble("at"), 1e-9)
        assertEquals(-WIPE_FAR, out.getJSONObject(1).getDouble("value"), 1e-9)

        // Both: hidden -> shown over the first s, held, then hidden over the last s.
        val both = wipeMask(WipeEdge.Ltr, enter = true, exit = true, share = s).getJSONObject("keys").getJSONArray("x")
        assertEquals(4, both.length())
        assertEquals(0.0, both.getJSONObject(0).getDouble("at"), 1e-9)
        assertEquals(-WIPE_FAR, both.getJSONObject(0).getDouble("value"), 1e-9)
        assertEquals(s, both.getJSONObject(1).getDouble("at"), 1e-9)
        assertEquals(WIPE_FAR, both.getJSONObject(1).getDouble("value"), 1e-9)
        assertEquals(1.0 - s, both.getJSONObject(2).getDouble("at"), 1e-9)
        assertEquals(WIPE_FAR, both.getJSONObject(2).getDouble("value"), 1e-9)
        assertEquals(1.0, both.getJSONObject(3).getDouble("at"), 1e-9)
        assertEquals(-WIPE_FAR, both.getJSONObject(3).getDouble("value"), 1e-9)
    }

    @Test fun aGrowingWipeEndsWideEnoughToShowEveryCorner() {
        // The corner is the furthest point of the frame from its middle; the
        // opening shape has to keep it at full scale on every aspect.
        val aspects = listOf(0.42, 0.5625, 0.75, 1.0, 1.3333, 1.7778, 2.35)
        for (edge in listOf(WipeEdge.Iris, WipeEdge.Star, WipeEdge.Heart)) {
            for (aspect in aspects) {
                val mask = wipeMask(edge, enter = true, exit = false, share = 0.3, aspect = aspect)
                val source = mask.getJSONObject("source")
                val diameter = source.getDouble("width")
                val keys = mask.getJSONObject("keys").getJSONArray("scale")
                val full = keys.getJSONObject(keys.length() - 1).getDouble("value")
                assertTrue("$edge grows backwards", full > 1.2)
                val half = diameter / 2.0 * full // in short sides
                val short = minOf(aspect, 1.0)
                val corner = hypot(aspect / 2.0, 0.5) / short
                val reach = when (edge) {
                    WipeEdge.Iris -> half
                    WipeEdge.Star -> half * 0.45 // the star's inscribed circle
                    else -> half * 0.86 // a heart fills its box but for the tip's corners
                }
                assertTrue("$edge at aspect $aspect reaches $reach < corner $corner", reach >= corner)
            }
        }
    }

    @Test fun theSplitWipeOpensToTheFullFrame() {
        for (aspect in listOf(0.42, 0.5625, 1.0, 1.7778, 2.35)) {
            val mask = wipeMask(WipeEdge.Split, enter = true, exit = false, share = 0.3, aspect = aspect)
            val source = mask.getJSONObject("source")
            val keys = mask.getJSONObject("keys").getJSONArray("width")
            val full = keys.getJSONObject(keys.length() - 1).getDouble("value")
            val short = minOf(aspect, 1.0)
            val frameW = aspect / short
            val frameH = 1.0 / short
            assertTrue("split width $full < frame $frameW", full >= frameW)
            assertTrue("split box height ${source.getDouble("height")} < frame $frameH", source.getDouble("height") >= frameH)
            assertEquals(0.012, keys.getJSONObject(0).getDouble("value"), 1e-9)
        }
    }

    @Test fun theLightBarRidesTheSameEdgeAsItsMask() {
        // Sideways wipes get an upright bar keyed on x; up-and-down ones a flat bar keyed on y.
        for (edge in listOf(WipeEdge.Ltr, WipeEdge.Rtl)) {
            val style = lightBarStyle(edge, 1.78)
            assertTrue(style.getDouble("width") < style.getDouble("height"))
            val maskKeys = wipeMask(edge, true, true, 0.2).getJSONObject("keys").getJSONArray("x")
            val bar = lightBarKeys(edge, true, true, 0.2)
            assertEquals(maskKeys.length(), bar.size)
            for (i in bar.indices) {
                assertEquals("offsetX", bar[i].property)
                assertEquals(maskKeys.getJSONObject(i).getDouble("at"), bar[i].at, 1e-9)
                assertEquals(maskKeys.getJSONObject(i).getDouble("value"), bar[i].value, 1e-9)
            }
        }
        for (edge in listOf(WipeEdge.Ttb, WipeEdge.Btt)) {
            val style = lightBarStyle(edge, 1.78)
            assertTrue(style.getDouble("width") > style.getDouble("height"))
            assertTrue(style.getDouble("width") > 1.78)
            assertTrue(lightBarKeys(edge, true, false, 0.2).all { it.property == "offsetY" })
        }
        for (edge in listOf(WipeEdge.Iris, WipeEdge.Star, WipeEdge.Heart, WipeEdge.Split)) {
            assertTrue(lightBarKeys(edge, true, true, 0.2).isEmpty())
            assertFalse(WIPE_PRESETS.first { it.edge == edge }.bar)
        }
        // The first presets are the light-bar wipes the uploaded animation asked for.
        assertTrue(WIPE_PRESETS.take(4).all { it.bar })
    }

    // ----- glass shatter -----

    @Test fun thePaneBreaksIntoShardsThatTileTheFrame() {
        val seeds = listOf(1L, 42L, -7L, 987654321L)
        for (aspect in listOf(0.5625, 1.0, 1.7778)) {
            for (seed in seeds) {
                val shards = shatterShards(aspect, seed)
                assertEquals(SHATTER_SPOKES * 2, shards.size)
                val all = shards.map { shardMasks(it, aspect) }
                // Every shard keeps its own middle...
                for (i in shards.indices) {
                    val c = shards[i].centroid
                    assertTrue("shard $i lost its own middle", shardKeeps(all[i], c.x / aspect, c.y, aspect))
                }
                // ...and the interior of the frame is covered once over: no
                // gaps, no double cuts (sample points off the crack lines).
                for (gy in 0 until 9) for (gx in 0 until 9) {
                    val u = (gx + 0.3721) / 9.0
                    val v = (gy + 0.4187) / 9.0
                    val hit = shards.indices.count { shardKeeps(all[it], u, v, aspect) }
                    assertEquals("aspect $aspect seed $seed at ($u,$v)", 1, hit)
                }
            }
        }
    }

    @Test fun aShardIsCutByOneLinePerEdgeAtMost() {
        for (shard in shatterShards(1.78, 5L)) {
            val masks = shardMasks(shard, 1.78)
            assertEquals(shard.corners.size, masks.length())
            for (i in 0 until masks.length()) {
                val m = masks.getJSONObject(i)
                assertEquals("intersect", m.getString("mode"))
                assertFalse(m.getBoolean("invert"))
                assertEquals("linear", m.getJSONObject("source").getString("shape"))
            }
        }
    }

    @Test fun shardsSwingAwayFromRestAndComeBackHome() {
        val shard = shatterShards(1.78, 11L)[4]
        val rest = FxRest(offsetX = 0.1, offsetY = -0.05, rotation = 12.0, scale = 0.8, opacity = 1.0)
        val s = 0.25
        val inOnly = shardKeys(shard, rest, 1.78, enter = true, exit = false, share = s)
        val a0 = shard.lag * 0.3 * s
        for (property in listOf("offsetX", "offsetY", "rotation", "scale")) {
            val keys = inOnly.filter { it.property == property }.sortedBy { it.at }
            assertEquals(2, keys.size)
            assertEquals(a0, keys[0].at, 1e-9)
            assertEquals(s, keys[1].at, 1e-9)
            val home = when (property) {
                "offsetX" -> rest.offsetX; "offsetY" -> rest.offsetY
                "rotation" -> rest.rotation; else -> rest.scale
            }
            assertEquals(home, keys[1].value, 1e-9)
        }
        // Scattered: pushed away from the middle of the impact, turned and shrunk.
        val awayX = inOnly.first { it.property == "offsetX" }.value
        val awayY = inOnly.first { it.property == "offsetY" }.value
        assertEquals(rest.offsetX + shard.dir.x * shard.fly / 1.78, awayX, 1e-9)
        assertEquals(rest.offsetY + shard.dir.y * shard.fly, awayY, 1e-9)
        assertTrue(shard.fly > 0.15)
        assertTrue(abs(shard.spin) >= 9.0)
        assertTrue(shard.shrink < 1.0)
        // It fades in as it gathers, and is solid on the last frame.
        val fadeIn = inOnly.filter { it.property == "opacity" }.sortedBy { it.at }
        assertEquals(0.0, fadeIn.first().value, 1e-9)
        assertEquals(rest.opacity, fadeIn.last().value, 1e-9)
        assertEquals(s, fadeIn.last().at, 1e-9)

        val outOnly = shardKeys(shard, rest, 1.78, enter = false, exit = true, share = s)
        val b0 = 1.0 - s + shard.lag * 0.3 * s
        val outX = outOnly.filter { it.property == "offsetX" }.sortedBy { it.at }
        assertEquals(b0, outX[0].at, 1e-9)
        assertEquals(rest.offsetX, outX[0].value, 1e-9)
        assertEquals(1.0, outX[1].at, 1e-9)
        assertEquals(awayX, outX[1].value, 1e-9)
        val fadeOut = outOnly.filter { it.property == "opacity" }.sortedBy { it.at }
        assertEquals(rest.opacity, fadeOut.first().value, 1e-9)
        assertEquals(0.0, fadeOut.last().value, 1e-9)

        val both = shardKeys(shard, rest, 1.78, enter = true, exit = true, share = s)
        for (property in listOf("offsetX", "offsetY", "rotation", "scale")) {
            val keys = both.filter { it.property == property }.sortedBy { it.at }
            assertEquals(4, keys.size)
            // Rests at full strength between the gather and the scatter.
            assertEquals(keys[1].value, keys[2].value, 1e-9)
            assertEquals(s, keys[1].at, 1e-9)
            assertEquals(b0, keys[2].at, 1e-9)
        }
    }

    @Test fun everyShardIsKeyedAndAnchored() {
        val rest = FxRest(opacity = 0.8)
        val anchor = anchorOpacityKeys(rest, enter = true, exit = false, share = 0.2)
        assertEquals(2, anchor.size)
        assertEquals(0.0, anchor[0].value, 1e-9)
        assertEquals(0.8, anchor[1].value, 1e-9)
        assertEquals(0.2, anchor[1].at, 1e-9)
        val later = anchorOpacityKeys(rest, enter = false, exit = true, share = 0.2)
        assertEquals(0.8, later[0].value, 1e-9)
        assertEquals(0.8, later[0].at, 1e-9)
        assertEquals(0.0, later[1].value, 1e-9)
        assertEquals(1.0, later[1].at, 1e-9)
        // The same clip breaks the same way every time.
        assertEquals(shardSeed("clip-abc"), shardSeed("clip-abc"))
        assertTrue(shardSeed("clip-abc") != shardSeed("clip-abd"))
    }

    // ----- charts -----

    @Test fun dataIsReadLineByLineWithAnySeparator() {
        val text = "一月,12\n二月 20\n三月：15\n4\n   \n五月|-3%\n六月=9.5\n七月;33\nnot a number\n八月，7"
        val points = parseChartData(text)
        assertEquals(listOf("一月", "二月", "三月", "4", "五月", "六月", "七月", "八月"), points.map { it.name })
        assertEquals(listOf(12.0, 20.0, 15.0, 4.0, -3.0, 9.5, 33.0, 7.0), points.map { it.value })
        assertTrue(parseChartData("").isEmpty())
        assertTrue(parseChartData("只有文字").isEmpty())
        assertEquals("1", parseChartData("4\n5")[0].name)
        assertEquals("2", parseChartData("4\n5")[1].name)
        assertTrue(parseChartData("甲乙,10\n丙丁,20")[0].name == "甲乙")
    }

    @Test fun barsPullUpFromTheBaselineToTheirValue() {
        val data = listOf(ChartPoint("一月", 10.0), ChartPoint("二月", 40.0), ChartPoint("三月", 20.0))
        val plan = planChart(ChartKind.Bar, data, 1.78, 0.5)
        // Two axes, then a bar, a value and a name per item.
        assertEquals(2 + 3 * 3, plan.items.size)
        val bars = plan.items.filter { it.name.startsWith("柱") }
        assertEquals(listOf("柱1", "柱2", "柱3"), bars.map { it.name })
        val heights = bars.map { it.style.getDouble("height") }
        assertEquals("bars scale with their value", 4.0, heights[1] / heights[0], 0.02)
        assertEquals(2.0, heights[1] / heights[2], 0.02)
        val axis = plan.items[0]
        assertEquals(plan.baseline - 0.5, axis.offsetY, 1e-9)
        for (bar in bars) {
            assertTrue("bar inside the frame", bar.offsetX in -0.5..0.5)
            val keys = bar.keys
            val stretch = keys.filter { it.property == "stretchY" }.sortedBy { it.at }
            assertEquals(2, stretch.size)
            assertTrue("bar starts nearly flat", stretch[0].value < 0.05)
            assertEquals(1.0, stretch[1].value, 1e-9)
            // Its foot stays on the baseline: at the start its middle is on
            // the baseline, at the end half its height above it.
            val flat = keys.filter { it.property == "offsetY" }.sortedBy { it.at }
            assertEquals(2, flat.size)
            assertEquals(plan.baseline - 0.5, flat[0].value, 1e-9)
            assertEquals(flat[1].value, bar.offsetY, 1e-9)
            // And it lands inside the draw-in window.
            assertTrue(stretch[1].at <= 0.5 + 1e-9)
        }
        // The value text shows the value as typed, and names sit under the axis.
        val valueText = plan.items.filter { !it.shape }
        assertTrue(valueText.any { it.name == "40" })
        assertTrue(valueText.any { it.name == "一月" })
        // Zero values are drawn as a sliver rather than nothing at all.
        val zero = planChart(ChartKind.Bar, listOf(ChartPoint("空", 0.0), ChartPoint("满", 10.0)), 1.78, 0.5)
        assertTrue(zero.items.filter { it.name.startsWith("柱") }.first().style.getDouble("height") > 0.0)
    }

    @Test fun lineSegmentsJoinPointToPointAndDrawOut() {
        val data = listOf(ChartPoint("一", 0.0), ChartPoint("二", 10.0), ChartPoint("三", 5.0))
        val plan = planChart(ChartKind.Line, data, 1.78, 0.4)
        val lines = plan.items.filter { it.name.startsWith("线") }
        val dots = plan.items.filter { it.name.startsWith("点") }
        assertEquals(2, lines.size)
        assertEquals(3, dots.size)
        assertEquals(2 + 2 + 3 * 3, plan.items.size)
        // First segment climbs from the first value to the second: positive screen rotation.
        val first = lines[0]
        assertEquals("line", first.style.getString("kind"))
        assertTrue("a line climbing to the right turns up off the x-axis", first.rotation < 0)
        val dx = first.style.getDouble("width") * cos(Math.toRadians(first.rotation))
        val dy = first.style.getDouble("width") * sin(Math.toRadians(first.rotation))
        assertTrue(dx > 0)
        assertTrue(dy < 0) // up the frame is negative y
        val stretch = first.keys.filter { it.property == "stretchX" }.sortedBy { it.at }
        assertEquals(0.01, stretch[0].value, 1e-9)
        assertEquals(1.0, stretch[1].value, 1e-9)
        assertEquals(0.0, stretch[0].at, 1e-9)
        // Every dot pops in on the pen's schedule and the last dot is fully there.
        for (dot in dots) {
            assertTrue(dot.keys.any { it.property == "scale" && it.value > 0.9 })
        }
    }

    @Test fun pieSlicesSweepFromZeroToTheirShareAnchoredAtTheirStart() {
        val data = listOf(ChartPoint("甲", 20.0), ChartPoint("乙", 50.0), ChartPoint("丙", 30.0)) // 72, 180, 108
        val share = 0.5
        val aspect = 1.78
        val plan = planChart(ChartKind.Pie, data, aspect, share)
        val slices = plan.items.filter { it.shape }
        assertEquals(3, slices.size) // 72, 180, 108: none needs a second half
        for (slice in slices) {
            assertEquals("circle", slice.style.getString("kind"))
            assertNotNull(slice.masks)
            val masks = slice.masks!!
            assertEquals(3, masks.length())
            assertEquals("add", masks.getJSONObject(0).getString("mode"))
            assertEquals("circle", masks.getJSONObject(0).getJSONObject("source").getString("shape"))
            assertEquals("intersect", masks.getJSONObject(1).getString("mode"))
            assertFalse(masks.getJSONObject(1).getBoolean("invert"))
            assertTrue(masks.getJSONObject(2).getBoolean("invert"))
        }
        val disc = slices[0].masks!!.getJSONObject(0)
        val px = disc.getDouble("x")
        val py = disc.getDouble("y")
        val start = listOf(0.0, 72.0, 252.0)
        val sweep = listOf(72.0, 180.0, 108.0)
        for (k in listOf(0.05, 0.25, 0.5, 0.75, 1.0)) {
            for (i in slices.indices) {
                val masks = slices[i].masks!!
                // Rotation at time k: the keyed line is linear over the share window, the other still.
                val kept = (0 until 360).map { deg ->
                    val phi = deg + 0.5
                    val u = 0.5 + px + cos(Math.toRadians(phi)) * 0.05 / aspect
                    val v = 0.5 + py + sin(Math.toRadians(phi)) * 0.05
                    val l1 = lineKeeps(masks.getJSONObject(1).withTurn(start[i] + sweep[i] * (k / share).coerceAtMost(1.0)), u, v, aspect)
                    val l2 = lineKeeps(masks.getJSONObject(2), u, v, aspect)
                    l1 && l2
                }
                val want = (0 until 360).count { deg ->
                    val rel = ((deg + 0.5 - start[i]) % 360 + 360) % 360
                    rel < sweep[i] * (k / share).coerceAtMost(1.0) - 0.01
                }
                val got = kept.count { it }
                assertTrue("slice $i at k=$k: kept $got want $want", abs(got - want) <= 2)
            }
        }
    }

    @Test fun aSliceOverHalfThePieIsLaidAsTwoGrownHalves() {
        val data = listOf(ChartPoint("大", 75.0), ChartPoint("小", 25.0)) // 270, 90
        val plan = planChart(ChartKind.Pie, data, 1.0, 0.5)
        val slices = plan.items.filter { it.shape }
        assertEquals(3, slices.size)
        assertEquals(listOf("扇1", "扇1续", "扇2"), slices.map { it.name })
        // The second half is the same colour, so the two read as one slice.
        assertEquals(slices[0].style.getString("fill"), slices[1].style.getString("fill"))
        assertEquals(slices[0].offsetX, slices[1].offsetX, 1e-12)
        // Each half sweeps at most half a turn on its own.
        for (half in slices.take(2)) {
            val line = half.masks!!.getJSONObject(1)
            val keys = line.getJSONObject("keys").getJSONArray("rotation")
            assertEquals(if (half.name == "扇1续") 180.0 else 0.0, keys.getJSONObject(0).getDouble("value"), 1e-9)
            assertTrue(abs(keys.getJSONObject(1).getDouble("value") - keys.getJSONObject(0).getDouble("value")) <= 180.0 + 1e-9)
        }
        // Labels carry the rounded share.
        val texts = plan.items.filter { !it.shape }.map { it.style.getString("content") }
        assertEquals(listOf("大\n75%", "小\n25%"), texts)
    }

    @Test fun anEmptyChartPlansNothingButALine() {
        assertTrue(planChart(ChartKind.Pie, emptyList(), 1.78, 0.5).items.isEmpty())
        assertEquals(2, planChart(ChartKind.Bar, emptyList(), 1.78, 0.5).items.size)
        assertEquals(2, planChart(ChartKind.Line, emptyList(), 1.78, 0.5).items.size)
        // Over the capacity, what comes after it is left out.
        val many = (1..12).map { ChartPoint("$it", it.toDouble()) }
        assertEquals(8 + 2 + 8 * 2, planChart(ChartKind.Bar, many, 1.78, 0.5).items.size)
        assertEquals(2 + 6 + 7 * 3, planChart(ChartKind.Line, many, 1.78, 0.5).items.size)
    }

    @Test fun aCurtainFillsTheFrameInItsColour() {
        val style = curtainStyle(1.7778, "#000000")
        assertEquals("square", style.getString("kind"))
        assertEquals(1.7778, style.getDouble("width"), 1e-4)
        assertEquals(1.0, style.getDouble("height"), 1e-9)
        assertEquals("#000000", style.getString("fill"))
        assertEquals("", style.getString("stroke"))
        assertTrue(CURTAIN_COLOURS.first() == "#000000")
        assertTrue(CURTAIN_COLOURS.size >= 8)
    }

    @Test fun theStretchPresetsAreKeptOffTitles() {
        val stretchy = KEY_PRESETS.filter { it.needsStretch }
        assertTrue("some preset should still show off stretch where it works", stretchy.isNotEmpty())
        val plain = KEY_PRESETS.filterNot { it.needsStretch }
        assertTrue(plain.size >= 6)
        assertTrue(stretchy.size >= 3)
        for (preset in KEY_PRESETS) {
            assertTrue("${preset.label} repeats a property oddly", preset.properties.size == preset.properties.distinct().size)
        }
    }

    /** A copy of [mask] turned to [deg] degrees, as its keyed rotation would be at some moment. */
    private fun JSONObject.withTurn(deg: Double): JSONObject = JSONObject(toString()).put("rotation", deg)

    /** A copy of a line [mask] at a given turn and across-from-centre share. */
    private fun lineAt(mask: JSONObject, deg: Double, x: Double): JSONObject =
        JSONObject(mask.toString()).put("rotation", deg).put("x", x)
}