// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random
import org.json.JSONArray
import org.json.JSONObject

/*
 * Glass, really broken.
 *
 * The engine will not pull a title apart glyph by glyph, but a title or a
 * shape is painted onto a frame-sized canvas before its masks cut it, and a
 * convex polygon is just the meeting of its half-planes. So the frame is cut
 * into a cracked pane - a ring of shards round the point of impact, a ring
 * of larger ones beyond it - and every shard is a copy of the clip masked to
 * its own polygon by plain line masks (each keeps the side its inward
 * normal points at). The copies then fly apart on offset/rotation/scale
 * keys, or start scattered and are pulled back together.
 *
 * All the geometry here is in frame-height units: x runs across the frame
 * ([0, aspect]), y down it ([0, 1]); it is turned into the shares the
 * document speaks in at the edges of this file.
 */

/** A point in frame-height units. */
data class FxPoint(val x: Double, val y: Double)

/** One piece of the broken pane, and how it flies. */
data class Shard(
    /** Its corners, clockwise on screen. */
    val corners: List<FxPoint>,
    val centroid: FxPoint,
    /** Outward from the point of impact, a unit vector. */
    val dir: FxPoint,
    /** How far it travels, in frame-height units. */
    val fly: Double,
    /** Degrees it turns while flying. */
    val spin: Double,
    /** Its scale when scattered, against its scale at rest. */
    val shrink: Double,
    /** Its share of the window's delay, 0..1. */
    val lag: Double,
)

/** A clip's resting placement, which its shards are laid around. */
data class FxRest(
    val offsetX: Double = 0.0,
    val offsetY: Double = 0.0,
    val rotation: Double = 0.0,
    val scale: Double = 1.0,
    val opacity: Double = 1.0,
)

/** Spokes of the crack: each one yields a small inner shard and a large outer one. */
const val SHATTER_SPOKES = 8

private val SHATTER_OUT = listOf(0.16, 0.84, 0.3, 1.0)
private val SHATTER_IN = listOf(0.55, 0.0, 0.75, 0.25)

/** The frame cut into shards round its middle, [SHATTER_SPOKES] * 2 of them. */
fun shatterShards(aspect: Double, seed: Long): List<Shard> {
    val rnd = Random(seed)
    val k = SHATTER_SPOKES
    val cx = aspect / 2.0
    val cy = 0.5
    val centre = FxPoint(cx, cy)
    val step = 2.0 * PI / k
    val base = rnd.nextDouble(0.0, step)
    val theta = DoubleArray(k) { base + it * step + rnd.nextDouble(-0.14, 0.14) * step }
    // Far enough that every corner of the frame is inside the outer ring.
    val reach = hypot(aspect / 2.0, 0.5) + 0.18
    val inner = (0 until k).map {
        val r = 0.16 + rnd.nextDouble(0.0, 0.09)
        FxPoint(cx + r * cos(theta[it]), cy + r * sin(theta[it]))
    }
    val outer = (0 until k).map {
        val r = reach + rnd.nextDouble(0.0, 0.22)
        FxPoint(cx + r * cos(theta[it]), cy + r * sin(theta[it]))
    }
    val shards = mutableListOf<Shard>()
    for (i in 0 until k) {
        val j = (i + 1) % k
        shards += piece(listOf(centre, inner[i], inner[j]), centre, rnd)
    }
    for (i in 0 until k) {
        val j = (i + 1) % k
        shards += piece(listOf(inner[i], outer[i], outer[j], inner[j]), centre, rnd)
    }
    return shards
}

private fun piece(corners: List<FxPoint>, centre: FxPoint, rnd: Random): Shard {
    val n = corners.size
    val c = FxPoint(corners.sumOf { it.x } / n, corners.sumOf { it.y } / n)
    var dx = c.x - centre.x
    var dy = c.y - centre.y
    val len = hypot(dx, dy)
    if (len < 1e-6) {
        val a = rnd.nextDouble(0.0, 2.0 * PI)
        dx = cos(a)
        dy = sin(a)
    } else {
        dx /= len
        dy /= len
    }
    val turn = if (rnd.nextBoolean()) 1.0 else -1.0
    return Shard(
        corners = corners,
        centroid = c,
        dir = FxPoint(dx, dy),
        fly = (0.26 + rnd.nextDouble(0.0, 0.34)) * (0.85 + 0.35 * min(1.0, len)),
        spin = turn * (9.0 + rnd.nextDouble(0.0, 26.0)),
        shrink = 0.72 + rnd.nextDouble(0.0, 0.2),
        lag = rnd.nextDouble(),
    )
}

/**
 * The masks that cut [shard] out of the frame: one line mask per edge, each
 * keeping the half-plane its inward normal points at, all intersected.
 *
 * The engine's line mask keeps `dx * sin(rotation) - dy * cos(rotation) > 0`
 * (offset from the mask's centre in short-side units), so for an inward
 * normal (nx, ny) the turn is atan2(nx, -ny) and its centre can sit on any
 * point of the edge. A clockwise polygon's inward normal is its edge turned
 * a quarter turn: (-dy, dx).
 */
fun shardMasks(shard: Shard, aspect: Double): JSONArray {
    val masks = JSONArray()
    val n = shard.corners.size
    for (i in 0 until n) {
        val p = shard.corners[i]
        val q = shard.corners[(i + 1) % n]
        val dx = q.x - p.x
        val dy = q.y - p.y
        val len = hypot(dx, dy).coerceAtLeast(1e-9)
        val nx = -dy / len
        val ny = dx / len
        val turn = Math.toDegrees(atan2(nx, -ny))
        masks.put(
            JSONObject()
                .put("name", "")
                .put("mode", "intersect")
                .put("invert", false)
                .put("source", JSONObject().put("kind", "shape").put("shape", "linear"))
                .put("x", p.x / aspect - 0.5)
                .put("y", p.y - 0.5)
                .put("scale", 1.0)
                .put("rotation", turn)
                .put("feather", 0.0)
                .put("expand", 0.0)
                .put("opacity", 1.0),
        )
    }
    return masks
}

/** Whether the half-plane of [mask] (a line mask as [shardMasks] writes it) keeps the frame point (u, v). */
private fun keeps(mask: JSONObject, u: Double, v: Double, aspect: Double): Boolean {
    val x = mask.getDouble("x")
    val y = mask.getDouble("y")
    val turn = Math.toRadians(mask.getDouble("rotation"))
    val dx = (u - 0.5 - x) * aspect
    val dy = v - 0.5 - y
    return dx * sin(turn) - dy * cos(turn) > 0.0
}

/** Whether the masks of one shard keep the frame point (u, v), as the engine's stack of intersections would. */
fun shardKeeps(masks: JSONArray, u: Double, v: Double, aspect: Double): Boolean {
    for (i in 0 until masks.length()) if (!keeps(masks.getJSONObject(i), u, v, aspect)) return false
    return true
}

/**
 * The keys that break a shard off (exit, at the clip's end) and/or gather it
 * back in (enter, at its start): its place, turn and size swing away from
 * rest by the shard's own amount, and it fades as it leaves or arrives.
 */
fun shardKeys(shard: Shard, rest: FxRest, aspect: Double, enter: Boolean, exit: Boolean, share: Double): List<KeyPoint> {
    val s = share.coerceIn(0.03, 0.49)
    val a0 = shard.lag * 0.3 * s
    val a1 = s
    val b0 = 1.0 - s + shard.lag * 0.3 * s
    val out = mutableListOf<KeyPoint>()
    val scattered = mapOf(
        "offsetX" to rest.offsetX + shard.dir.x * shard.fly / aspect,
        "offsetY" to rest.offsetY + shard.dir.y * shard.fly,
        "rotation" to rest.rotation + shard.spin,
        "scale" to rest.scale * shard.shrink,
    )
    val atRest = mapOf(
        "offsetX" to rest.offsetX,
        "offsetY" to rest.offsetY,
        "rotation" to rest.rotation,
        "scale" to rest.scale,
    )
    for (property in listOf("offsetX", "offsetY", "rotation", "scale")) {
        val away = scattered.getValue(property)
        val home = atRest.getValue(property)
        when {
            enter && exit -> {
                out += KeyPoint(property, a0, away, SHATTER_OUT)
                out += KeyPoint(property, a1, home)
                out += KeyPoint(property, b0, home, SHATTER_IN)
                out += KeyPoint(property, 1.0, away)
            }
            enter -> {
                out += KeyPoint(property, a0, away, SHATTER_OUT)
                out += KeyPoint(property, a1, home)
            }
            exit -> {
                out += KeyPoint(property, b0, home, SHATTER_IN)
                out += KeyPoint(property, 1.0, away)
            }
        }
    }
    val peak = rest.opacity.coerceIn(0.05, 1.0)
    if (enter) {
        out += KeyPoint("opacity", a0, 0.0, SHATTER_OUT)
        out += KeyPoint("opacity", a0 + 0.45 * (a1 - a0), peak)
        if (!exit) out += KeyPoint("opacity", a1, peak)
    }
    if (exit) {
        out += KeyPoint("opacity", b0, peak, SHATTER_IN)
        out += KeyPoint("opacity", 1.0, 0.0)
    }
    return out
}

/**
 * The keys of the clip the shards were copied from: it stands for the whole
 * sheet of glass, then hands over to the shards - hidden while they gather,
 * gone while they scatter.
 */
fun anchorOpacityKeys(rest: FxRest, enter: Boolean, exit: Boolean, share: Double): List<KeyPoint> {
    val s = share.coerceIn(0.03, 0.49)
    val peak = rest.opacity.coerceIn(0.05, 1.0)
    return buildList {
        if (enter) {
            add(KeyPoint("opacity", 0.0, 0.0, SHATTER_OUT))
            add(KeyPoint("opacity", s, peak))
        }
        if (exit) {
            add(KeyPoint("opacity", 1.0 - s, peak, SHATTER_IN))
            add(KeyPoint("opacity", 1.0, 0.0))
        }
    }
}

/** A stable seed for a clip: the same clip breaks the same way every time. */
fun shardSeed(clipId: String): Long = clipId.fold(1125899906842597L) { acc, ch -> 31 * acc + ch.code }