// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.annotation.StringRes
import app.concat.editor.R
import org.json.JSONArray
import org.json.JSONObject

/*
 * Wipes built out of mask keyframes.
 *
 * The engine throws away stretch keys on a title (its glyphs keep their
 * shape), so a wipe that pulls a title open sideways does nothing on text.
 * A mask is different: the title's picture is cut by the mask stack on both
 * the preview and the export path, and every number of a mask - its place,
 * its turn, its size - rides on keys. A line mask that slides across the
 * frame therefore reveals the text behind it exactly the way a light bar
 * sweeping the screen does, and running the same keys backwards wipes it
 * away again.
 *
 * A directional wipe also lays a thin, bright bar clip over the frame that
 * follows the mask's edge in step - the bar that does the sweeping.
 */

/** Which way a wipe's edge travels, or the shape it opens from. */
enum class WipeEdge { Ltr, Rtl, Ttb, Btt, Iris, Star, Heart, Split }

/** One wipe, a tap in the Animation panel. */
data class WipePreset(@StringRes val label: Int, val edge: WipeEdge) {
    /** Whether a sweeping bar clip goes with it. */
    val bar: Boolean get() = edge == WipeEdge.Ltr || edge == WipeEdge.Rtl || edge == WipeEdge.Ttb || edge == WipeEdge.Btt
}

/** The wipes the panel offers, light bar first. */
val WIPE_PRESETS: List<WipePreset> = listOf(
    WipePreset(R.string.phoneClipLook_wipeLtr, WipeEdge.Ltr),
    WipePreset(R.string.phoneClipLook_wipeRtl, WipeEdge.Rtl),
    WipePreset(R.string.phoneClipLook_wipeTtb, WipeEdge.Ttb),
    WipePreset(R.string.phoneClipLook_wipeBtt, WipeEdge.Btt),
    WipePreset(R.string.phoneClipLook_wipeIris, WipeEdge.Iris),
    WipePreset(R.string.phoneClipLook_wipeStar, WipeEdge.Star),
    WipePreset(R.string.phoneClipLook_wipeHeart, WipeEdge.Heart),
    WipePreset(R.string.phoneClipLook_wipeSplit, WipeEdge.Split),
)

private val WIPE_OUT = listOf(0.2, 0.85, 0.3, 1.0)
private val WIPE_IN = listOf(0.6, 0.0, 0.8, 0.2)

/** How far past the frame's edge a sliding mask sits when it keeps nothing / everything. */
const val WIPE_FAR = 0.55

/** One number of a mask riding on keys: [at] is a share of the clip. */
private fun maskKey(at: Double, value: Double, ease: List<Double>?): JSONObject =
    JSONObject().put("at", at).put("value", value).apply {
        if (ease != null && ease.size == 4) put("ease", JSONArray().apply { ease.forEach { put(it) } })
    }

/**
 * A number's ride through the wipe: [hidden] before the entrance and after
 * the exit, [shown] in the middle. Each end gets its own timing: settling in
 * on the way to shown, gathering speed on the way out.
 */
private fun ride(enter: Boolean, exit: Boolean, share: Double, hidden: Double, shown: Double): JSONArray {
    val list = JSONArray()
    when {
        enter && exit -> {
            list.put(maskKey(0.0, hidden, WIPE_OUT))
            list.put(maskKey(share, shown, null))
            list.put(maskKey(1.0 - share, shown, WIPE_IN))
            list.put(maskKey(1.0, hidden, null))
        }
        enter -> {
            list.put(maskKey(0.0, hidden, WIPE_OUT))
            list.put(maskKey(share, shown, null))
        }
        else -> {
            list.put(maskKey(1.0 - share, shown, WIPE_IN))
            list.put(maskKey(1.0, hidden, null))
        }
    }
    return list
}

/**
 * The mask a wipe puts on its clip, keys and all: one mask that replaces
 * whatever the clip had. [enter] wipes the clip in over the first [share] of
 * it, [exit] wipes it out over the last [share]; both together do the one at
 * each end.
 */
fun wipeMask(edge: WipeEdge, enter: Boolean, exit: Boolean, share: Double, aspect: Double = 1.0): JSONObject {
    val s = share.coerceIn(0.02, 0.49)
    val mask = JSONObject()
        .put("name", "")
        .put("mode", "add")
        .put("invert", false)
        .put("scale", 1.0)
        .put("x", 0.0)
        .put("y", 0.0)
        .put("rotation", 0.0)
        .put("feather", 0.0)
        .put("expand", 0.0)
        .put("opacity", 1.0)
    val keys = JSONObject()

    fun slide(rotation: Double, property: String, hidden: Double, shown: Double) {
        // A line mask keeps the half-plane its turn points at; for a
        // sideways wipe that is everything left (or right) of a line that
        // only has to move across to sweep the frame.
        mask.put("source", JSONObject().put("kind", "shape").put("shape", "linear"))
        mask.put("rotation", rotation)
        mask.put("feather", 0.10)
        mask.put(property, shown)
        keys.put(property, ride(enter, exit, s, hidden, shown))
    }

    fun grow(shape: String, diameter: Double, feather: Double, full: Double) {
        // [full] is where the shape has grown wide enough to keep every
        // corner of the frame whatever its aspect, not merely its own box.
        mask.put("source", JSONObject().put("kind", "shape").put("shape", shape).put("width", diameter).put("height", diameter))
        mask.put("feather", feather)
        mask.put("scale", 1.0)
        keys.put("scale", ride(enter, exit, s, 0.01, full))
    }

    when (edge) {
        WipeEdge.Ltr -> slide(-90.0, "x", -WIPE_FAR, WIPE_FAR)
        WipeEdge.Rtl -> slide(90.0, "x", WIPE_FAR, -WIPE_FAR)
        WipeEdge.Ttb -> slide(0.0, "y", -WIPE_FAR, WIPE_FAR)
        WipeEdge.Btt -> slide(180.0, "y", WIPE_FAR, -WIPE_FAR)
        WipeEdge.Iris -> grow("circle", 2.4, 0.06, 1.5)
        WipeEdge.Star -> grow("star", 2.4, 0.03, 2.6)
        WipeEdge.Heart -> grow("heart", 2.0, 0.03, 1.9)
        WipeEdge.Split -> {
            // A box as big as the frame whose width opens out from the middle.
            // Mask boxes are in short sides, so a tall frame needs a taller box.
            val frameW = (if (aspect >= 1.0) aspect else 1.0) * 1.06
            val frameH = (if (aspect >= 1.0) 1.0 else 1.0 / aspect) * 1.06
            mask.put(
                "source",
                JSONObject().put("kind", "shape").put("shape", "rectangle").put("width", frameW).put("height", frameH).put("roundness", 0.0),
            )
            mask.put("feather", 0.03)
            mask.put("scale", 1.0)
            mask.put("width", frameW)
            keys.put("width", ride(enter, exit, s, 0.012, frameW))
        }
    }
    mask.put("keys", keys)
    return mask
}

/** The mask stack a wipe writes: just its one mask. */
fun wipeMasks(edge: WipeEdge, enter: Boolean, exit: Boolean, share: Double, aspect: Double = 1.0): JSONArray =
    JSONArray().put(wipeMask(edge, enter, exit, share, aspect))

/**
 * The bright bar that does the sweeping, as a shape clip: a thin upright
 * bar for the sideways wipes, a flat one for the up-and-down wipes. Its
 * length runs past both edges of the frame, so as it crosses it is never
 * seen end-on inside it.
 */
fun lightBarStyle(edge: WipeEdge, aspect: Double): JSONObject {
    val vertical = edge == WipeEdge.Ltr || edge == WipeEdge.Rtl
    val thin = 0.022
    return JSONObject()
        .put("kind", "square")
        .put("width", if (vertical) thin else aspect + thin * 2.0)
        .put("height", if (vertical) 1.0 + thin * 2.0 else thin)
        .put("fill", "#ffffffe6")
        .put("stroke", "")
        .put("shadow", JSONObject().put("color", "#ffffffa0").put("angle", 0.0).put("distance", 0.0).put("blur", 0.05))
}

/**
 * The bar's keys, riding the same numbers the mask does so the bar and the
 * revealed edge stay one thing: its place is the mask's, its hidden and
 * shown spots are the mask's far points.
 */
fun lightBarKeys(edge: WipeEdge, enter: Boolean, exit: Boolean, share: Double): List<KeyPoint> {
    val s = share.coerceIn(0.02, 0.49)
    val (property, hidden, shown) = when (edge) {
        WipeEdge.Ltr -> Triple("offsetX", -WIPE_FAR, WIPE_FAR)
        WipeEdge.Rtl -> Triple("offsetX", WIPE_FAR, -WIPE_FAR)
        WipeEdge.Ttb -> Triple("offsetY", -WIPE_FAR, WIPE_FAR)
        WipeEdge.Btt -> Triple("offsetY", WIPE_FAR, -WIPE_FAR)
        else -> return emptyList()
    }
    fun points(list: JSONArray): List<KeyPoint> = (0 until list.length()).map { i ->
        val key = list.getJSONObject(i)
        val ease = key.optJSONArray("ease")?.let { a -> (0 until a.length()).map { a.getDouble(it) } }
        KeyPoint(property, key.getDouble("at"), key.getDouble("value"), ease)
    }
    return points(ride(enter, exit, s, hidden, shown))
}