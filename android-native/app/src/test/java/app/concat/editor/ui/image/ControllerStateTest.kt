package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ControllerStateTest {

    @Test fun curveEditingLevelsClampingAndChannelStateFlow() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Unconfined + Job())
        val c = ImageEditorController(app, scope)

        assertEquals(PhotoAdjustmentKind.Curves, c.photoAdjust.kind)

        // Channel panel → curves editor opens on the selected channel.
        c.openCurveEditor(ColorChannel.Red)
        assertEquals(PhotoAdjustmentKind.Curves, c.photoAdjust.kind)
        assertEquals(ColorChannel.Red, c.photoAdjust.curveChannel)

        // Add a point in the middle; it is inserted sorted and selected.
        c.addCurvePoint(0.5f, 0.7f)
        val pts = c.photoAdjust.curveSet.red
        assertEquals(3, pts.size)
        assertEquals(128 / 255f, pts[1].x, 1e-5f)
        assertEquals(179 / 255f, pts[1].y, 1e-5f)
        assertEquals(1, c.selectedCurvePoint)

        // Drag the middle point; x stays between its neighbours with a margin.
        c.moveCurvePoint(1, 0.99f, 0.85f)
        assertTrue(c.photoAdjust.curveSet.red[1].x <= 254 / 255f && c.photoAdjust.curveSet.red[1].x >= 0.98f)
        assertEquals(217 / 255f, c.photoAdjust.curveSet.red[1].y, 1e-5f) // snaps to whole level 217

        // Endpoints move on BOTH axes (PhotoCraft): dragging the left endpoint right clips input black.
        c.moveCurvePoint(0, 0.4f, 0.2f)
        assertEquals(0.4f, c.photoAdjust.curveSet.red[0].x, 1e-4f)
        assertEquals(0.2f, c.photoAdjust.curveSet.red[0].y, 1e-4f)

        // Endpoints cannot be deleted; interior ones can.
        c.selectCurvePoint(0)
        c.removeSelectedCurvePoint()
        assertEquals(3, c.photoAdjust.curveSet.red.size)
        c.selectCurvePoint(1)
        c.removeSelectedCurvePoint()
        assertEquals(2, c.photoAdjust.curveSet.red.size)

        // Added too close to an existing point is rejected.
        c.addCurvePoint(0.001f, 0.1f)
        assertEquals(2, c.photoAdjust.curveSet.red.size)

        // Reset returns curves to identity and clears selection.
        c.addCurvePoint(0.4f, 0.6f)
        assertFalse(isPhotoAdjustNeutral(c.photoAdjust))
        c.resetPhotoAdjust()
        assertTrue(c.photoAdjust.curveSet.isIdentity)
        assertEquals(-1, c.selectedCurvePoint)

        // Levels clamp to valid ranges and keep black < white.
        c.setPhotoKind(PhotoAdjustmentKind.Levels)
        c.updateLevels(ColorChannel.Rgb) { it.copy(inBlack = 300f) }
        assertEquals(254f, c.photoAdjust.levels.master.inBlack, 0.01f)
        c.updateLevels(ColorChannel.Rgb) { it.copy(inBlack = 0f, inWhite = 100f) }
        assertEquals(100f, c.photoAdjust.levels.master.inWhite, 0.01f)
        c.updateLevels(ColorChannel.Rgb) { it.copy(inBlack = 150f) }
        assertEquals(99f, c.photoAdjust.levels.master.inBlack, 0.01f)
        c.updateLevels(ColorChannel.Rgb) { it.copy(outBlack = 200f, outWhite = 100f) }
        assertTrue(c.photoAdjust.levels.master.outWhite > c.photoAdjust.levels.master.outBlack)

        // Channel switching and visibility toggles.
        c.selectChannel(ColorChannel.Red)
        assertEquals(ColorChannel.Red, c.activeChannel)
        c.toggleChannelVisibility(ColorChannel.Green)
        assertTrue(ColorChannel.Green in c.hiddenChannels)
        c.toggleAllChannels()
        assertEquals(setOf(ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue), c.hiddenChannels)
        c.toggleAllChannels()
        assertTrue(c.hiddenChannels.isEmpty())

        // Active adjustment kinds that are inherently non-neutral stay active through reset.
        c.setPhotoKind(PhotoAdjustmentKind.Invert)
        assertEquals(PhotoAdjustmentKind.Invert, c.photoAdjust.kind)
        assertFalse(isPhotoAdjustNeutral(c.photoAdjust))
        c.resetPhotoAdjust()
        assertEquals(PhotoAdjustmentKind.Invert, c.photoAdjust.kind)
        assertFalse(isPhotoAdjustNeutral(c.photoAdjust))
    }

    @Test fun compareShowsOriginalSnapshotAndTurnsOffOnEdits() {
        val app = RuntimeEnvironment.getApplication()
        val job = Job()
        val scope = CoroutineScope(Dispatchers.Unconfined + job)
        val c = ImageEditorController(app, scope)

        // No document yet: compare stays unavailable.
        c.toggleCompare()
        assertFalse(c.comparing)

        val original = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        original.eraseColor(Color.argb(255, 200, 100, 50))
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, original)

        assertTrue(c.hasImage)
        assertNotNull("original snapshot should exist after loading", c.originalBitmap)
        assertEquals(Color.rgb(200, 100, 50), c.originalBitmap!!.getPixel(1, 1))
        assertFalse(c.comparing)

        // Toggling on/off works; edits to the document must not mutate the snapshot.
        c.toggleCompare()
        assertTrue(c.comparing)
        c.layers[0].bitmap.setPixel(1, 1, Color.RED)
        assertEquals("original snapshot must stay untouched", Color.rgb(200, 100, 50), c.originalBitmap!!.getPixel(1, 1))
        c.toggleCompare()
        assertFalse(c.comparing)

        // Any edit preview / channel toggle exits compare mode automatically.
        c.toggleCompare()
        assertTrue(c.comparing)
        c.updatePhotoAdjust { it.copy(kind = PhotoAdjustmentKind.Invert) }
        assertFalse(c.comparing)

        c.toggleCompare()
        c.toggleChannelVisibility(ColorChannel.Red)
        assertFalse(c.comparing)

        // Loading a new document resets compare and replaces the snapshot.
        c.toggleCompare()
        val next = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        next.eraseColor(Color.rgb(10, 20, 30))
        setDocument.invoke(c, next)
        assertFalse(c.comparing)
        assertEquals(Color.rgb(10, 20, 30), c.originalBitmap!!.getPixel(0, 0))

        // Dispose cleans up and compare is refused afterwards.
        c.toggleCompare()
        c.dispose()
        assertFalse(c.comparing)
        job.cancel()
    }
}