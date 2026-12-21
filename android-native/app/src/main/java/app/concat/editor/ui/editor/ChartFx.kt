// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import org.json.JSONArray
import org.json.JSONObject

/*
 * Charts drawn with shape and text clips.
 *
 * There is no chart clip in the engine, but there is everything a chart is
 * made of: boxes, circles, lines and titles, each one keyable on its place,
 * its stretch and its opacity, and masks whose turn can be keyed too. So a
 * chart is a small plan of clips - bars that pull themselves up out of the
 * baseline, a pie whose slices sweep round to their share, a line drawn
 * point to point - laid at the playhead in one go and animated from the
 * first frame of the clip.
 *
 * Everything is measured in frame-height units (the frame is [0, aspect]
 * across and [0, 1] down) and turned into the shares the document speaks
 * at the edges, the same way the chart panel's numbers describe them.
 */

enum class ChartKind { Bar, Pie, Line }

/** One line of the data the person types: a name and a number. */
data class ChartPoint(val name: String, val value: Double)

/** The colours the slices, bars, dots and the line are drawn from, in order. */
val CHART_COLOURS = listOf("#ff5c8a", "#ffb547", "#4dd0e1", "#7c8cff", "#57d68c", "#c77dff", "#ff7a59", "#5eb8ff")

fun chartCapacity(kind: ChartKind): Int = when (kind) {
    ChartKind.Bar -> 8
    ChartKind.Line -> 7
    ChartKind.Pie -> 7
}

private val CHART_LINE = Regex("""^(.+?)[\s,，;；:：=＝\t|]+([-+]?\d+(?:\.\d+)?)\s*%?$""")
private val CHART_BARE = Regex("""^([-+]?\d+(?:\.\d+)?)\s*%?$""")

/**
 * The data as typed: one item a line, `名称,数值` in any of the usual
 * separators (comma, Chinese comma, colon, space, tab); a line holding
 * just a number is named after its place. Lines that hold no number are
 * left out.
 */
fun parseChartData(text: String): List<ChartPoint> {
    val out = mutableListOf<ChartPoint>()
    for (raw in text.lines()) {
        val line = raw.trim().trimEnd(';', '；', ',', '，')
        if (line.isEmpty()) continue
        val bare = CHART_BARE.matchEntire(line)
        if (bare != null) {
            val value = bare.groupValues[1].toDoubleOrNull() ?: continue
            if (value.isFinite()) out += ChartPoint("${out.size + 1}", value)
            continue
        }
        val match = CHART_LINE.matchEntire(line) ?: continue
        val value = match.groupValues[2].toDoubleOrNull() ?: continue
        if (!value.isFinite()) continue
        val name = match.groupValues[1].trim().trim('"', '\'', '“', '”').trim().ifEmpty { "${out.size + 1}" }
        out += ChartPoint(name, value)
    }
    return out
}

/** One clip the chart is made of: what to add, where to put it, what to key. */
data class PlannedClip(
    /** The clip's name: shapes keep it, titles are named after their first line. */
    val name: String,
    /** A shape ([style] is a `ShapeStyle`) or a title ([style] is a `TextStyle`). */
    val shape: Boolean,
    val style: JSONObject,
    val offsetX: Double,
    val offsetY: Double,
    val rotation: Double = 0.0,
    val keys: List<KeyPoint> = emptyList(),
    val masks: JSONArray? = null,
    /** A title's font size, to tell two titles of the same words apart when matching them back. */
    val textSize: Double? = null,
)

/** Everything one chart lays down, in the order it is added (bottom to top is the lanes' business). */
data class ChartPlan(val kind: ChartKind, val items: List<PlannedClip>, val baseline: Double)

private val CHART_OUT = listOf(0.2, 0.85, 0.3, 1.0)
private val CHART_BACK = listOf(0.34, 1.56, 0.64, 1.0)
private val CHART_LINEAR = listOf(0.0, 0.0, 1.0, 1.0)
private val CHART_SWEEP = listOf(0.3, 0.7, 0.4, 1.0)

/** A frame's plotting box, in frame-height units. */
private class Plot(val aspect: Double) {
    val left = aspect * 0.095
    val right = aspect * 0.955
    val top = 0.09
    val bottom = 0.865
    val width = right - left
    val height = bottom - top

    /** A point across the frame, as the share of its width a clip's offset speaks. */
    fun ox(x: Double) = x / aspect - 0.5

    /** A point down the frame, as the share of its height a clip's offset speaks. */
    fun oy(y: Double) = y - 0.5
}

private fun shapeStyle(kind: String, width: Double, height: Double, fill: String, stroke: String = ""): JSONObject =
    JSONObject().put("kind", kind).put("width", width).put("height", height).put("fill", fill).put("stroke", stroke)

private fun textStyle(content: String, size: Double, colour: String, weight: Double): JSONObject =
    JSONObject().put("content", content).put("fontSize", size).put("color", colour).put("fontWeight", weight)

private fun fmtValue(value: Double): String =
    if (abs(value - value.roundToLong()) < 1e-6) value.roundToLong().toString() else "%.1f".format(value)

private fun axisX(plot: Plot, label: String) = PlannedClip(
    label, shape = true, style = shapeStyle("square", plot.width, 0.005, "#ffffff70"),
    offsetX = plot.ox((plot.left + plot.right) / 2), offsetY = plot.oy(plot.bottom),
)

private fun axisY(plot: Plot, label: String) = PlannedClip(
    label, shape = true, style = shapeStyle("square", 0.005, plot.height, "#ffffff70"),
    offsetX = plot.ox(plot.left), offsetY = plot.oy((plot.top + plot.bottom) / 2),
)

/**
 * The plan for a chart: [data] already capped to the kind's capacity,
 * [aspect] the frame's width over its height, [share] how much of the clip
 * the chart takes to draw itself.
 */
fun planChart(kind: ChartKind, data: List<ChartPoint>, aspect: Double, share: Double): ChartPlan {
    val capped = data.take(chartCapacity(kind))
    val plot = Plot(aspect.coerceIn(0.2, 5.0))
    val s = share.coerceIn(0.05, 0.8)
    return when (kind) {
        ChartKind.Bar -> planBar(capped, plot, s)
        ChartKind.Pie -> planPie(capped, plot, s)
        ChartKind.Line -> planLine(capped, plot, s)
    }
}

/** Bars that pull up out of the baseline, tallest at full data height, values over them. */
private fun planBar(data: List<ChartPoint>, plot: Plot, share: Double): ChartPlan {
    val n = data.size
    val maxV = data.maxOfOrNull { it.value }?.takeIf { it > 0.0 } ?: 1.0
    val size = if (plot.aspect >= 1.0) 0.038 else 0.034
    val items = mutableListOf<PlannedClip>()
    items += axisX(plot, "坐标轴X")
    items += axisY(plot, "坐标轴Y")
    if (n == 0) return ChartPlan(ChartKind.Bar, items, plot.bottom)
    val room = plot.height - 0.06
    val slot = plot.width / n
    val barW = (slot * 0.58).coerceAtLeast(0.012)
    val window = share * 0.62
    val stagger = if (n > 1) (share - window) / (n - 1) else 0.0
    val bottomOff = plot.oy(plot.bottom)
    for (i in data.indices) {
        val p = data[i]
        val v = p.value.coerceAtLeast(0.0)
        val h = ((v / maxV) * room).coerceAtLeast(0.006)
        val x = plot.left + slot * (i + 0.5)
        val a0 = i * stagger
        val a1 = min(1.0, a0 + window)
        val colour = CHART_COLOURS[i % CHART_COLOURS.size]
        val restOff = plot.oy(plot.bottom - h / 2)
        items += PlannedClip(
            name = "柱${i + 1}",
            shape = true,
            style = shapeStyle("square", barW, h, colour),
            offsetX = plot.ox(x),
            offsetY = restOff,
            keys = listOf(
                // Stretch and place ride the same curve, so the foot of the
                // bar stays on the baseline the whole way up.
                KeyPoint("stretchY", a0, 0.02, CHART_OUT),
                KeyPoint("stretchY", a1, 1.0),
                KeyPoint("offsetY", a0, bottomOff, CHART_OUT),
                KeyPoint("offsetY", a1, restOff),
            ),
        )
        val value = fmtValue(v)
        items += PlannedClip(
            name = value,
            shape = false,
            style = textStyle(value, size * 0.86, "#ffffff", 700.0),
            offsetX = plot.ox(x),
            offsetY = plot.oy(plot.bottom - h - 0.038),
            keys = listOf(KeyPoint("opacity", a1, 0.0), KeyPoint("opacity", min(1.0, a1 + 0.06), 1.0)),
            textSize = size * 0.86,
        )
        items += PlannedClip(
            name = p.name.lineSequence().first(),
            shape = false,
            style = textStyle(p.name, size * 0.8, "#e6e6e6", 500.0),
            offsetX = plot.ox(x),
            offsetY = plot.oy(plot.bottom + 0.048),
            keys = listOf(KeyPoint("opacity", 0.0, 0.0), KeyPoint("opacity", 0.1, 1.0)),
            textSize = size * 0.8,
        )
    }
    return ChartPlan(ChartKind.Bar, items, plot.bottom)
}

/** A line drawn from point to point, dots popping up as the pen reaches them. */
private fun planLine(data: List<ChartPoint>, plot: Plot, share: Double): ChartPlan {
    val n = data.size
    val maxV = data.maxOfOrNull { it.value }?.takeIf { it > 0.0 } ?: 1.0
    val size = if (plot.aspect >= 1.0) 0.036 else 0.032
    val items = mutableListOf<PlannedClip>()
    items += axisX(plot, "坐标轴X")
    items += axisY(plot, "坐标轴Y")
    if (n == 0) return ChartPlan(ChartKind.Line, items, plot.bottom)
    val room = plot.height - 0.075
    val pts = data.mapIndexed { i, p ->
        val x = if (n > 1) plot.left + plot.width * i / (n - 1) else (plot.left + plot.right) / 2
        val y = plot.bottom - (p.value.coerceAtLeast(0.0) / maxV) * room
        FxPoint(x, y)
    }
    val steps = (n - 1).coerceAtLeast(1)
    // The pen: each segment takes its own share of the window, one after another.
    for (i in 0 until n - 1) {
        val p = pts[i]
        val q = pts[i + 1]
        val dx = q.x - p.x
        val dy = q.y - p.y
        val length = hypot(dx, dy).coerceAtLeast(0.02)
        val turn = Math.toDegrees(atan2(dy, dx))
        val mid = FxPoint((p.x + q.x) / 2, (p.y + q.y) / 2)
        val t0 = share * i / steps
        val t1 = min(1.0, share * (i + 1) / steps)
        val lineStyle = shapeStyle("line", length, 0.0, "", stroke = "#ffffff").put("strokeWidth", 0.009)
        items += PlannedClip(
            name = "线${i + 1}",
            shape = true,
            style = lineStyle,
            offsetX = plot.ox(mid.x),
            offsetY = plot.oy(mid.y),
            rotation = turn,
            // Stretching about its middle while its middle slides from the
            // start point to the half-way point keeps the drawn end on the
            // pen: the stroke is always p -> p + s * (q - p).
            keys = listOf(
                KeyPoint("stretchX", t0, 0.01, CHART_LINEAR),
                KeyPoint("stretchX", t1, 1.0),
                KeyPoint("offsetX", t0, plot.ox(p.x), CHART_LINEAR),
                KeyPoint("offsetX", t1, plot.ox(mid.x)),
                KeyPoint("offsetY", t0, plot.oy(p.y), CHART_LINEAR),
                KeyPoint("offsetY", t1, plot.oy(mid.y)),
            ),
        )
    }
    for (i in data.indices) {
        val p = pts[i]
        val at = min(1.0, share * i / steps)
        val colour = CHART_COLOURS[i % CHART_COLOURS.size]
        items += PlannedClip(
            name = "点${i + 1}",
            shape = true,
            style = shapeStyle("circle", 0.04, 0.04, colour),
            offsetX = plot.ox(p.x),
            offsetY = plot.oy(p.y),
            keys = listOf(KeyPoint("scale", at, 0.01, CHART_BACK), KeyPoint("scale", min(1.0, at + 0.06), 1.0)),
        )
        val value = fmtValue(data[i].value.coerceAtLeast(0.0))
        items += PlannedClip(
            name = value,
            shape = false,
            style = textStyle(value, size * 0.86, "#ffffff", 700.0),
            offsetX = plot.ox(p.x),
            offsetY = plot.oy(p.y - 0.045),
            keys = listOf(KeyPoint("opacity", at, 0.0), KeyPoint("opacity", min(1.0, at + 0.06), 1.0)),
            textSize = size * 0.86,
        )
        items += PlannedClip(
            name = data[i].name.lineSequence().first(),
            shape = false,
            style = textStyle(data[i].name, size * 0.8, "#e6e6e6", 500.0),
            offsetX = plot.ox(p.x),
            offsetY = plot.oy(plot.bottom + 0.048),
            keys = listOf(KeyPoint("opacity", 0.0, 0.0), KeyPoint("opacity", 0.1, 1.0)),
            textSize = size * 0.8,
        )
    }
    return ChartPlan(ChartKind.Line, items, plot.bottom)
}

/**
 * A pie whose slices sweep clockwise out of zero, each one growing to its
 * share of the circle. A slice is a disc cut by two line masks through its
 * centre: one keeps the half-plane before the slice's start ray (inverted),
 * the other, keyed from that start ray to its end ray, keeps what lies
 * before the growing edge - so at any moment the wedge between them is
 * exactly the arc the slice has claimed so far, pinned to its start. Two
 * half-planes meet in at most half a circle, so a slice over half the pie
 * is laid as two halves that grow side by side, one after the other.
 */
private fun planPie(data: List<ChartPoint>, plot: Plot, share: Double): ChartPlan {
    val items = mutableListOf<PlannedClip>()
    val total = data.sumOf { it.value.coerceAtLeast(0.0) }
    if (data.isEmpty() || total <= 1e-9) return ChartPlan(ChartKind.Pie, items, plot.bottom)
    val cx = (plot.left + plot.right) / 2
    val cy = (plot.top + plot.bottom) / 2
    val radius = min(plot.width * 0.31, plot.height * 0.335)
    val diameter = 2 * radius
    // Masks measure in the frame's shorter side; shapes in its height.
    val maskDiameter = diameter * maxOf(1.0, 1.0 / plot.aspect)
    val mx = plot.ox(cx)
    val my = plot.oy(cy)
    val size = if (plot.aspect >= 1.0) 0.034 else 0.025
    val disc = JSONObject().put("name", "").put("mode", "add").put("invert", false)
        .put("source", JSONObject().put("kind", "shape").put("shape", "circle").put("width", maskDiameter).put("height", maskDiameter))
        .put("x", mx).put("y", my).put("scale", 1.0).put("rotation", 0.0)
        .put("feather", 0.0).put("expand", 0.0).put("opacity", 1.0)
    var start = 0.0
    for (i in data.indices) {
        val v = data[i].value.coerceAtLeast(0.0)
        val sweep = 360.0 * v / total
        val colour = CHART_COLOURS[i % CHART_COLOURS.size]
        if (sweep > 1e-6) {
            // At most half a circle to a piece: [a, b] in screen degrees from the 3 o'clock ray.
            val pieces = if (sweep <= 180.0) listOf(start to (start + sweep)) else listOf(start to (start + 180.0), (start + 180.0) to (start + sweep))
            pieces.forEachIndexed { j, (a, b) ->
                val masks = JSONArray()
                    .put(JSONObject(disc.toString()))
                    .put(turningLine(mx, my, a, b, share, invert = false))
                    .put(turningLine(mx, my, a, a, share, invert = true))
                items += PlannedClip(
                    name = if (j == 0) "扇${i + 1}" else "扇${i + 1}续",
                    shape = true,
                    style = shapeStyle("circle", diameter, diameter, colour),
                    offsetX = mx,
                    offsetY = my,
                    masks = masks,
                )
            }
        }
        val mid = Math.toRadians(start + sweep / 2)
        val pct = (100.0 * v / total).roundToLong()
        val text = "${data[i].name}\n${pct}%"
        items += PlannedClip(
            name = data[i].name.lineSequence().first(),
            shape = false,
            style = textStyle(text, size, "#ffffff", 700.0),
            offsetX = plot.ox(cx + cos(mid) * radius * 1.17),
            offsetY = plot.oy(cy + sin(mid) * radius * 1.17),
            keys = listOf(KeyPoint("opacity", share, 0.0), KeyPoint("opacity", min(1.0, share + 0.08), 1.0)),
            textSize = size,
        )
        start += sweep
    }
    return ChartPlan(ChartKind.Pie, items, plot.bottom)
}

/**
 * A line mask through ([mx], [my]), laid along the 3 o'clock ray at turn
 * [from] and swept to [to] degrees over the first [share] of the clip.
 * Laid along the ray at turn T it keeps the half-plane just before that ray
 * (when not inverted), so a pair of them pins a wedge to its start ray.
 */
private fun turningLine(mx: Double, my: Double, from: Double, to: Double, share: Double, invert: Boolean): JSONObject {
    val line = JSONObject()
        .put("name", "")
        .put("mode", "intersect")
        .put("invert", invert)
        .put("source", JSONObject().put("kind", "shape").put("shape", "linear"))
        .put("x", mx)
        .put("y", my)
        .put("scale", 1.0)
        .put("rotation", to)
        .put("feather", 0.0)
        .put("expand", 0.0)
        .put("opacity", 1.0)
    if (kotlin.math.abs(to - from) > 1e-9) {
        line.put(
            "keys",
            JSONObject().put(
                "rotation",
                JSONArray()
                    .put(JSONObject().put("at", 0.0).put("value", from).put("ease", JSONArray().apply { CHART_SWEEP.forEach { put(it) } }))
                    .put(JSONObject().put("at", share).put("value", to)),
            ),
        )
    }
    return line
}

/** The curtain: a frame-filling sheet of one colour, laid as a shape clip. */
fun curtainStyle(aspect: Double, hex: String): JSONObject =
    JSONObject()
        .put("kind", "square")
        .put("width", aspect.coerceIn(0.05, 5.0))
        .put("height", 1.0)
        .put("fill", hex)
        .put("stroke", "")