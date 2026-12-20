// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.annotation.StringRes
import app.concat.editor.R
import kotlin.math.abs

/*
 * Creative entrances built out of keyframes rather than a named move.
 *
 * The engine's `motion` names fourteen moves and can only play those; its
 * keyframes, on the other hand, carry every number a picture has - scale,
 * offsets, rotation, stretch and opacity - with a cubic-bezier timing
 * function per segment. A preset here is just a short score of those
 * numbers, so anything it writes previews and exports through the same
 * engine path as a hand-keyed clip, with no rebuild of the native library.
 *
 * An exit is the same score run backwards, which is what "the exit is the
 * entrance in reverse" means in practice.
 */

/** One key of a preset: where in the score, on which number, at what value. */
data class KeyPoint(
    val property: String,
    /** 0 at the start of the score, 1 at its end. */
    val at: Double,
    val value: Double,
    /** The timing leaving this key, a cubic bezier's control points; linear if null. */
    val ease: List<Double>? = null,
)

/** A score of keys, one tap in the panel. */
data class KeyPreset(
    @StringRes val label: Int,
    val keys: List<KeyPoint>,
) {
    /** The numbers this preset writes, so a new one starts from a clean slate. */
    val properties: Set<String> get() = keys.mapTo(LinkedHashSet()) { it.property }

    /**
     * The keys as they land on a clip: [share] of the clip long, at its start
     * when [atEnd] is false and at its end when it is true; [reverse] runs the
     * score backwards, turning an entrance into its matching exit.
     */
    fun placed(share: Double, reverse: Boolean, atEnd: Boolean): List<KeyPoint> = keys.map { key ->
        val t = if (reverse) 1.0 - key.at else key.at
        val at = if (atEnd) 1.0 - share + t * share else t * share
        KeyPoint(key.property, at.coerceIn(0.0, 1.0), key.value, if (reverse) mirrored(key.ease) else key.ease)
    }

    /** The pose the score draws at [t] (0..1), interpolated the way the engine will. */
    fun poseAt(t: Double): Pose {
        fun value(property: String, rest: Double): Double {
            val points = keys.filter { it.property == property }.sortedBy { it.at }
            if (points.isEmpty()) return rest
            if (t <= points.first().at) return points.first().value
            if (t >= points.last().at) return points.last().value
            val next = points.first { it.at >= t }
            val prev = points.last { it.at <= t }
            if (next.at - prev.at < 1e-6) return next.value
            val f = (t - prev.at) / (next.at - prev.at)
            return prev.value + (next.value - prev.value) * f
        }
        return Pose(
            dx = value("offsetX", 0.0).toFloat(),
            dy = value("offsetY", 0.0).toFloat(),
            scale = value("scale", 1.0).toFloat(),
            scaleX = value("stretchX", 1.0).toFloat(),
            scaleY = value("stretchY", 1.0).toFloat(),
            rotation = value("rotation", 0.0).toFloat(),
            opacity = value("opacity", 1.0).toFloat(),
        )
    }
}

/** The timing function reversed in time, for a score run backwards. */
private fun mirrored(ease: List<Double>?): List<Double>? =
    ease?.takeIf { it.size == 4 }?.let { listOf(1 - it[2], 1 - it[3], 1 - it[0], 1 - it[1]) }

// Cubic-bezier control points, named the way motion designers say them.
private val OUT = listOf(0.16, 1.0, 0.3, 1.0) // fast away, settling
private val IN = listOf(0.7, 0.0, 0.84, 0.0) // slow away, accelerating
private val SNAP = listOf(0.2, 0.9, 0.1, 1.0) // the decisive part of a move
private val BACK = listOf(0.34, 1.56, 0.64, 1.0) // overshoots and comes back
private val HOLD = listOf(0.0, 0.0, 1.0, 1.0)

/**
 * The creative entrances, after the families motion designers reach for most:
 * shattered type reassembling, card wipes, tracking squeezes, damped swings,
 * bounce landings, electric glitch and a stamp coming down.
 */
val KEY_PRESETS: List<KeyPreset> = listOf(
    // Fragments snap together, then shiver once and settle.
    KeyPreset(
        R.string.phoneClipLook_keyGlass,
        listOf(
            KeyPoint("scale", 0.0, 0.38, BACK), KeyPoint("scale", 0.22, 1.06, OUT),
            KeyPoint("scale", 0.45, 0.97, OUT), KeyPoint("scale", 0.7, 1.0, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("rotation", 0.0, -18.0, BACK), KeyPoint("rotation", 0.3, 4.0, OUT),
            KeyPoint("rotation", 0.55, -1.6, OUT), KeyPoint("rotation", 0.8, 0.0, OUT), KeyPoint("rotation", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.18, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
            KeyPoint("offsetX", 0.0, -0.055, BACK), KeyPoint("offsetX", 0.28, 0.012, OUT),
            KeyPoint("offsetX", 0.45, -0.008, OUT), KeyPoint("offsetX", 0.62, 0.004, OUT), KeyPoint("offsetX", 1.0, 0.0),
            KeyPoint("offsetY", 0.0, 0.045, BACK), KeyPoint("offsetY", 0.3, -0.01, OUT),
            KeyPoint("offsetY", 0.55, 0.005, OUT), KeyPoint("offsetY", 1.0, 0.0),
        ),
    ),
    // The same idea louder: type flies in from further off, spinning.
    KeyPreset(
        R.string.phoneClipLook_keyShatter,
        listOf(
            KeyPoint("scale", 0.0, 0.12, BACK), KeyPoint("scale", 0.18, 1.14, OUT),
            KeyPoint("scale", 0.4, 0.94, OUT), KeyPoint("scale", 0.65, 1.0, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("rotation", 0.0, 62.0, BACK), KeyPoint("rotation", 0.35, -8.0, OUT),
            KeyPoint("rotation", 0.6, 3.0, OUT), KeyPoint("rotation", 0.85, 0.0, OUT), KeyPoint("rotation", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.3, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
            KeyPoint("offsetX", 0.0, -0.12, BACK), KeyPoint("offsetX", 0.3, 0.02, OUT),
            KeyPoint("offsetX", 0.6, -0.006, OUT), KeyPoint("offsetX", 1.0, 0.0),
            KeyPoint("offsetY", 0.0, 0.1, BACK), KeyPoint("offsetY", 0.34, -0.014, OUT), KeyPoint("offsetY", 1.0, 0.0),
        ),
    ),
    // Two halves sewn together: flattened, opened, a seam pop, then even.
    KeyPreset(
        R.string.phoneClipLook_keyStitch,
        listOf(
            KeyPoint("stretchY", 0.0, 0.08, SNAP), KeyPoint("stretchY", 0.55, 1.07, OUT),
            KeyPoint("stretchY", 0.78, 0.98, OUT), KeyPoint("stretchY", 1.0, 1.0),
            KeyPoint("stretchX", 0.0, 0.62, SNAP), KeyPoint("stretchX", 0.55, 1.03, OUT), KeyPoint("stretchX", 1.0, 1.0),
            KeyPoint("opacity", 0.0, 0.18, HOLD), KeyPoint("opacity", 0.42, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
            KeyPoint("offsetY", 0.0, -0.06, OUT), KeyPoint("offsetY", 0.55, 0.012, OUT), KeyPoint("offsetY", 1.0, 0.0),
        ),
    ),
    // A hairline opens sideways into the title - the bar sweeping across.
    KeyPreset(
        R.string.phoneClipLook_keyCurtain,
        listOf(
            KeyPoint("stretchX", 0.0, 0.02, OUT), KeyPoint("stretchX", 0.5, 1.05, OUT),
            KeyPoint("stretchX", 0.75, 0.99, OUT), KeyPoint("stretchX", 1.0, 1.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.1, 1.0, HOLD), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Edge-on to face-on, like a card turned over, with a hair of overshoot.
    KeyPreset(
        R.string.phoneClipLook_keyCard,
        listOf(
            KeyPoint("stretchX", 0.0, 0.03, SNAP), KeyPoint("stretchX", 0.5, 1.09, OUT),
            KeyPoint("stretchX", 0.75, 0.97, OUT), KeyPoint("stretchX", 1.0, 1.0),
            KeyPoint("scale", 0.0, 1.06, OUT), KeyPoint("scale", 0.5, 1.0, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("opacity", 0.0, 0.15, HOLD), KeyPoint("opacity", 0.2, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Opening up out of a compressed line: the tracking squeeze, without type surgery.
    KeyPreset(
        R.string.phoneClipLook_keySqueeze,
        listOf(
            KeyPoint("stretchX", 0.0, 1.45, OUT), KeyPoint("stretchX", 0.45, 0.96, OUT), KeyPoint("stretchX", 1.0, 1.0),
            KeyPoint("scale", 0.0, 0.92, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.25, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // A soft landing from above, squashing on the first touch.
    KeyPreset(
        R.string.phoneClipLook_keyBounce,
        listOf(
            KeyPoint("offsetY", 0.0, -0.55, IN), KeyPoint("offsetY", 0.32, 0.0, OUT),
            KeyPoint("offsetY", 0.46, -0.16, IN), KeyPoint("offsetY", 0.6, 0.0, OUT),
            KeyPoint("offsetY", 0.72, -0.055, IN), KeyPoint("offsetY", 0.84, 0.0, OUT), KeyPoint("offsetY", 1.0, 0.0),
            KeyPoint("scale", 0.0, 1.06, OUT), KeyPoint("scale", 0.32, 0.87, BACK),
            KeyPoint("scale", 0.46, 1.05, OUT), KeyPoint("scale", 0.6, 0.98, OUT),
            KeyPoint("scale", 0.84, 1.0, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.18, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Hung from a point and left to settle: a damped swing.
    KeyPreset(
        R.string.phoneClipLook_keyPendulum,
        listOf(
            KeyPoint("rotation", 0.0, -20.0, OUT), KeyPoint("rotation", 0.28, 13.0, OUT),
            KeyPoint("rotation", 0.48, -8.0, OUT), KeyPoint("rotation", 0.68, 4.6, OUT),
            KeyPoint("rotation", 0.84, -2.0, OUT), KeyPoint("rotation", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.16, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Snapped into place by a magnet: overshoot, a small counter-turn.
    KeyPreset(
        R.string.phoneClipLook_keyMagnet,
        listOf(
            KeyPoint("scale", 0.0, 0.5, BACK), KeyPoint("scale", 0.55, 1.16, OUT),
            KeyPoint("scale", 0.8, 0.97, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("rotation", 0.0, 9.0, OUT), KeyPoint("rotation", 0.55, -3.0, OUT), KeyPoint("rotation", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.28, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Current in the signal: stuttered opacity, jittered position, a twist.
    KeyPreset(
        R.string.phoneClipLook_keyGlitch,
        listOf(
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.06, 1.0, HOLD),
            KeyPoint("opacity", 0.1, 0.15, HOLD), KeyPoint("opacity", 0.14, 1.0, HOLD),
            KeyPoint("opacity", 0.19, 0.35, HOLD), KeyPoint("opacity", 0.24, 1.0, HOLD), KeyPoint("opacity", 1.0, 1.0),
            KeyPoint("offsetX", 0.0, -0.04, HOLD), KeyPoint("offsetX", 0.09, 0.035, HOLD),
            KeyPoint("offsetX", 0.15, -0.02, HOLD), KeyPoint("offsetX", 0.22, 0.012, OUT),
            KeyPoint("offsetX", 0.34, 0.0, OUT), KeyPoint("offsetX", 1.0, 0.0),
            KeyPoint("rotation", 0.0, 3.0, HOLD), KeyPoint("rotation", 0.11, -3.0, HOLD),
            KeyPoint("rotation", 0.2, 1.5, OUT), KeyPoint("rotation", 0.34, 0.0, OUT), KeyPoint("rotation", 1.0, 0.0),
        ),
    ),
    // A stamp coming down: too big, pressed flat, settling.
    KeyPreset(
        R.string.phoneClipLook_keyStamp,
        listOf(
            KeyPoint("scale", 0.0, 1.9, IN), KeyPoint("scale", 0.3, 0.92, BACK),
            KeyPoint("scale", 0.46, 1.03, OUT), KeyPoint("scale", 0.64, 1.0, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("offsetY", 0.0, -0.09, IN), KeyPoint("offsetY", 0.3, 0.0, OUT), KeyPoint("offsetY", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.35, HOLD), KeyPoint("opacity", 0.12, 1.0, HOLD), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
    // Wound up and released: comes in spiralling, unwinds into place.
    KeyPreset(
        R.string.phoneClipLook_keySpiral,
        listOf(
            KeyPoint("rotation", 0.0, -150.0, OUT), KeyPoint("rotation", 0.55, 12.0, OUT),
            KeyPoint("rotation", 0.78, -3.0, OUT), KeyPoint("rotation", 1.0, 0.0),
            KeyPoint("scale", 0.0, 0.3, OUT), KeyPoint("scale", 0.7, 1.04, OUT), KeyPoint("scale", 1.0, 1.0),
            KeyPoint("offsetY", 0.0, -0.18, OUT), KeyPoint("offsetY", 0.7, 0.01, OUT), KeyPoint("offsetY", 1.0, 0.0),
            KeyPoint("opacity", 0.0, 0.0, HOLD), KeyPoint("opacity", 0.3, 1.0, OUT), KeyPoint("opacity", 1.0, 1.0),
        ),
    ),
)

/** Where a preset leaves the frame: how long its half of the clip is, in shares. */
fun keyShare(seconds: Double, duration: Double): Double =
    (seconds / duration.coerceAtLeast(0.1)).coerceIn(0.04, 0.45).let { if (abs(it) < 1e-6) 0.2 else it }
