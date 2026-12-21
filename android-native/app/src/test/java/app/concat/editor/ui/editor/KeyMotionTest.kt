package app.concat.editor.ui.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The creative presets are data, so what needs pinning is the arithmetic that
 * turns a score into a clip's keys: where a key lands, what an exit does to a
 * score (runs it backwards, easing included), and that every preset really
 * starts away from rest and ends on it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class KeyMotionTest {

    @Test fun everyPresetSpansItsWindowAndMovesSomething() {
        assertTrue(KEY_PRESETS.size >= 10)
        for (preset in KEY_PRESETS) {
            val properties = preset.properties
            assertTrue("${preset.label} writes nothing", properties.isNotEmpty())
            for (property in properties) {
                val at = preset.keys.filter { it.property == property }.map { it.at }
                assertEquals("$property should start at 0", 0.0, at.min(), 1e-9)
                assertEquals("$property should end at 1", 1.0, at.max(), 1e-9)
                assertTrue("$property keys should be inside 0..1", at.all { it in 0.0..1.0 })
            }
            // A score that starts at rest would show no entrance at all.
            val start = preset.poseAt(0.0)
            assertNotEquals("${preset.label} starts at rest", Pose(), start)
            // And every one of them lands cleanly, so the title holds still.
            val end = preset.poseAt(1.0)
            assertEquals(1f, end.scale, 1e-3f)
            assertEquals(1f, end.scaleX, 1e-3f)
            assertEquals(1f, end.scaleY, 1e-3f)
            assertEquals(1f, end.opacity, 1e-3f)
            assertEquals(0f, end.rotation, 1e-3f)
            assertEquals(0f, end.dx, 1e-3f)
            assertEquals(0f, end.dy, 1e-3f)
        }
    }

    @Test fun anEntranceFillsTheStartOfTheClipAndAnExitItsEnd() {
        val preset = KEY_PRESETS.first()
        val entrance = preset.placed(share = 0.2, reverse = false, atEnd = false)
        assertEquals(0.0, entrance.map { it.at }.min(), 1e-9)
        assertEquals(0.2, entrance.map { it.at }.max(), 1e-9)
        assertEquals(preset.keys.size, entrance.size)

        val exit = preset.placed(share = 0.25, reverse = true, atEnd = true)
        assertEquals(0.75, exit.map { it.at }.min(), 1e-9)
        assertEquals(1.0, exit.map { it.at }.max(), 1e-9)

        // The exit starts at rest and ends where the entrance began: the reverse.
        val restAt = exit.filter { it.at == 1.0 }.map { it.value }
        val start = preset.keys.filter { it.at == 0.0 }.map { it.value }
        assertEquals(start.sorted(), restAt.sorted())
    }

    @Test fun reversingATimingFunctionMirrorsIt() {
        val preset = KEY_PRESETS.first()
        val entrance = preset.placed(0.2, reverse = false, atEnd = false)
        val exit = preset.placed(0.2, reverse = true, atEnd = true)
        val eased = preset.keys.first { it.ease != null && it.at == 0.0 }.ease!!
        val back = exit.first { it.at == 1.0 && it.ease != null }.ease!!
        assertEquals(1 - eased[2], back[0], 1e-9)
        assertEquals(1 - eased[3], back[1], 1e-9)
        assertEquals(1 - eased[0], back[2], 1e-9)
        assertEquals(1 - eased[1], back[3], 1e-9)
        assertTrue(entrance.all { it.ease == null || it.ease!!.size == 4 })
    }

    @Test fun thePoseFollowsTheScore() {
        // A preset that comes in spiralling: small, turned, invisible - then it settles.
        val glass = KEY_PRESETS.first { it.poseAt(0.0).scale < 0.5f && "rotation" in it.properties }
        val start = glass.poseAt(0.0)
        assertTrue(start.scale < 0.5f)
        assertTrue(start.rotation < -10f)
        assertTrue(start.opacity < 0.05f)
        val settled = glass.poseAt(0.85)
        assertTrue(settled.scale in 0.9f..1.1f)
        assertTrue(kotlin.math.abs(settled.rotation) < 5f)
        assertEquals(1f, settled.opacity, 1e-3f)
    }

    @Test fun theWindowIsAShareOfTheClipWithinBounds() {
        assertEquals(0.1, keyShare(0.5, 5.0), 1e-6)
        // A very short clip still gets a visible window, and a long one a short share.
        assertTrue(keyShare(2.0, 1.0) <= 0.45)
        assertTrue(keyShare(0.01, 100.0) >= 0.04)
        assertTrue(keyShare(0.0, 0.0) > 0.0)
    }

    @Test fun onlyTheNumbersThePresetWritesAreOursToClear() {
        val bounce = KEY_PRESETS.first { preset -> preset.keys.any { it.property == "offsetY" && it.value < -0.3 } }
        assertTrue("offsetY" in bounce.properties)
        assertTrue("opacity" in bounce.properties)
        assertTrue("volume" !in bounce.properties)
    }
}
