// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import app.concat.editor.api.ClipKind
import app.concat.editor.api.ParamInfo
import app.concat.editor.api.PackageInfo
import app.concat.editor.api.ProjectView

/** What a lane is for, as the gutter before it names it. */
enum class TrackRole { Main, Text, Audio, Shape, Transition, Effect, Overlay, Empty }

/**
 * The role of the lane holding [trackId]: the main track when it is, and
 * otherwise what its clips are — a lane of only effect layers is the effect
 * track, a lane of only text the text track, and a lane with nothing on it
 * an empty slot.
 */
fun trackRole(view: ProjectView, trackId: String, main: Boolean): TrackRole {
    if (main) return TrackRole.Main
    val clips = view.clips.filter { it.trackId == trackId }
    if (clips.isEmpty()) return TrackRole.Empty
    val kinds = clips.map { it.kind }.toSet()
    return when {
        ClipKind.Transition in kinds -> TrackRole.Transition
        kinds.all { it == ClipKind.Layer } -> TrackRole.Effect
        kinds.all { it == ClipKind.Text } -> TrackRole.Text
        kinds.all { it == ClipKind.Shape } -> TrackRole.Shape
        kinds.all { it == ClipKind.Audio || it == ClipKind.SoundLayer } -> TrackRole.Audio
        else -> TrackRole.Overlay
    }
}

/**
 * Knob keys that mean how often an effect fires, most explicit first: a
 * glitch's `speed` per second, a beat effect's `bpm`, a flicker's rate.
 */
val FREQUENCY_KEYS = listOf("speed", "bpm", "tempo", "rate", "flicker", "fps")

/** An effect package's frequency knob, when it has a numeric one. */
fun frequencyParam(params: List<ParamInfo>): ParamInfo? =
    FREQUENCY_KEYS.firstNotNullOfOrNull { key ->
        params.firstOrNull { it.key.equals(key, ignoreCase = true) && it.sliderable && it.type != "bool" && it.type != "enum" }
    }

/** An effect package's strength knob: its declared intensity, else `amount`, when it is a number to drag. */
fun strengthParam(pkg: PackageInfo): ParamInfo? {
    val numeric = pkg.params.filter { it.type == "float" || it.type == "int" }
    return numeric.firstOrNull { it.key == pkg.intensity || (pkg.intensity == null && it.key == "amount") }
}

/** How long a fresh effect layer laid at [remaining] seconds before the end of the edit runs. */
fun effectLayerLength(remaining: Double): Double = when {
    remaining >= DEFAULT_EFFECT_LAYER -> DEFAULT_EFFECT_LAYER
    remaining >= 0.5 -> remaining
    else -> DEFAULT_EFFECT_LAYER
}

const val DEFAULT_EFFECT_LAYER = 3.0