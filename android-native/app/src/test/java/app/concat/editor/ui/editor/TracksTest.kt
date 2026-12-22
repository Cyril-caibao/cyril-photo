// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import app.concat.editor.api.Clip
import app.concat.editor.api.ClipKind
import app.concat.editor.api.ParamInfo
import app.concat.editor.api.PackageInfo
import app.concat.editor.api.ProjectView
import app.concat.editor.api.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The lane gutter's names and the effect layer's knobs are data decisions,
 * so what needs pinning is which name a lane gets from what is on it, which
 * knob counts as an effect's frequency and strength, and how long a fresh
 * effect layer runs.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TracksTest {

    private fun clip(id: String, track: String, kind: ClipKind, start: Double = 0.0, length: Double = 2.0) =
        Clip(id = id, trackId = track, mediaId = "", name = id, kind = kind, start = start, duration = length, sourceStart = 0.0, volume = 1.0, speed = 1.0, text = null)

    private fun view(vararg clips: Clip) = ProjectView(
        name = "t", width = 1080, height = 1920, rateNum = 30, rateDen = 1, canUndo = false, canRedo = false,
        media = emptyList(), tracks = emptyList(), clips = clips.toList(), createdId = null,
    )

    private fun param(key: String, type: String = "float", min: Double = 0.0, max: Double = 10.0, default: Double = 1.0) =
        ParamInfo(key, key, type, min, max, default, 0.0, "", emptyList(), emptyList())

    private fun pkg(intensity: String? = "amount", vararg params: ParamInfo) =
        PackageInfo("concat.test", "Test", "effect", "Other", "", intensity, params.toList())

    @Test fun aLaneIsNamedByWhatItHolds() {
        val v = view(
            clip("v", "main", ClipKind.Video),
            clip("t1", "text", ClipKind.Text), clip("t2", "text", ClipKind.Text, 2.0),
            clip("a1", "audio", ClipKind.Audio), clip("a2", "audio", ClipKind.SoundLayer, 2.0),
            clip("s", "shape", ClipKind.Shape),
            clip("e", "effect", ClipKind.Layer),
            clip("tr", "trans", ClipKind.Transition),
            clip("m1", "mixed", ClipKind.Text), clip("m2", "mixed", ClipKind.Shape, 2.0),
            clip("l1", "layerText", ClipKind.Layer), clip("l2", "layerText", ClipKind.Text, 2.0),
            clip("v2", "overlay", ClipKind.Video),
        )
        // The main lane is the main lane even when its pictures have not landed yet.
        assertEquals(TrackRole.Main, trackRole(v, "main", main = true))
        assertEquals(TrackRole.Main, trackRole(v, "missing", main = true))
        assertEquals(TrackRole.Text, trackRole(v, "text", main = false))
        assertEquals(TrackRole.Audio, trackRole(v, "audio", main = false))
        assertEquals(TrackRole.Shape, trackRole(v, "shape", main = false))
        assertEquals(TrackRole.Effect, trackRole(v, "effect", main = false))
        assertEquals(TrackRole.Transition, trackRole(v, "trans", main = false))
        assertEquals(TrackRole.Empty, trackRole(v, "empty", main = false))
        assertEquals(TrackRole.Overlay, trackRole(v, "mixed", main = false))
        assertEquals(TrackRole.Overlay, trackRole(v, "layerText", main = false))
        assertEquals(TrackRole.Overlay, trackRole(v, "overlay", main = false))
        // A transition anywhere on the lane makes it the transition lane.
        val withCut = view(clip("x", "cut", ClipKind.Transition), clip("y", "cut", ClipKind.Text, 2.0))
        assertEquals(TrackRole.Transition, trackRole(withCut, "cut", main = false))
    }

    @Test fun frequencyIsTheSpeedOrBpmKnobMostExplicitFirst() {
        assertNull(frequencyParam(listOf(param("amount"), param("tint"))))
        assertNull(frequencyParam(emptyList()))
        assertEquals("speed", frequencyParam(listOf(param("amount"), param("speed"), param("bpm")))?.key)
        assertEquals("bpm", frequencyParam(listOf(param("amount"), param("bpm"), param("rate")))?.key)
        assertEquals("tempo", frequencyParam(listOf(param("tempo")))?.key)
        assertEquals("rate", frequencyParam(listOf(param("rate")))?.key)
        assertEquals("flicker", frequencyParam(listOf(param("flicker")))?.key)
        assertEquals("fps", frequencyParam(listOf(param("fps")))?.key)
        // A flag or a choice called speed is not a number to drag.
        assertNull(frequencyParam(listOf(param("speed", type = "bool"))))
        assertNull(frequencyParam(listOf(param("speed", type = "enum"))))
    }

    @Test fun strengthIsTheDeclaredIntensityElseAmount() {
        assertEquals("amount", strengthParam(pkg("amount", param("speed"), param("amount")))?.key)
        assertEquals("power", strengthParam(pkg("power", param("amount"), param("power")))?.key)
        assertEquals("amount", strengthParam(pkg(null, param("speed"), param("amount")))?.key)
        assertNull(strengthParam(pkg(null, param("speed"))))
        // A strength that is only a flag or a choice cannot be dragged; nothing is invented.
        assertNull(strengthParam(pkg("amount", param("amount", type = "bool"))))
    }

    @Test fun aFreshEffectLayerRunsThreeSecondsOrWhatIsLeft() {
        assertEquals(3.0, effectLayerLength(10.0), 1e-9)
        assertEquals(3.0, effectLayerLength(3.0), 1e-9)
        assertEquals(2.0, effectLayerLength(2.0), 1e-9)
        assertEquals(0.5, effectLayerLength(0.5), 1e-9)
        // The playhead is at (or past) the end of the edit: the layer still gets a full run.
        assertEquals(3.0, effectLayerLength(0.3), 1e-9)
        assertEquals(3.0, effectLayerLength(0.0), 1e-9)
        assertEquals(3.0, effectLayerLength(-1.0), 1e-9)
    }
}