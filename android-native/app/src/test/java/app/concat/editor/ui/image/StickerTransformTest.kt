package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A sticker is an object, not a stamp: these pin the geometry the handles use,
 * the rendering, and the controller's move/scale/turn/merge/undo path.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StickerTransformTest {

    private fun bitmap(w: Int, h: Int, color: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    private fun controller(): Pair<ImageEditorController, CoroutineScope> {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(80, 80, Color.WHITE))
        return c to scope
    }

    @Test fun anglesNormaliseAndTheBoxTurnsWithTheSticker() {
        assertEquals(0f, StickerSpec.normalizeDegrees(360f), 0.001f)
        assertEquals(-90f, StickerSpec.normalizeDegrees(270f), 0.001f)
        assertEquals(45f, StickerSpec.normalizeDegrees(405f), 0.001f)

        val upright = StickerSpec(null, StickerShape.Rect, 40f, 40f, 40f, 0f, Color.RED)
        // Wider than tall: a point to the side is inside, further above is not.
        assertTrue(upright.contains(58f, 40f))
        assertFalse(upright.contains(40f, 62f))

        // Turned a quarter turn the box is taller than wide, the other way round.
        val turned = upright.copy(rotation = 90f)
        assertFalse(turned.contains(58f, 40f))
        assertTrue(turned.contains(40f, 58f))

        // The turn handle sits above the box and follows it.
        val (hx, hy) = upright.rotateHandle()
        assertEquals(40f, hx, 0.5f)
        assertTrue(hy < 40f - upright.half)
        val (tx, ty) = turned.rotateHandle()
        assertTrue(tx > 40f + upright.half)
        assertEquals(40f, ty, 0.5f)
    }

    @Test fun renderPaintsInsideTheBoxAndLeavesTheCornersAlone() {
        val canvasBmp = bitmap(64, 64, Color.TRANSPARENT)
        val spec = StickerSpec(null, StickerShape.Rect, 32f, 32f, 40f, 0f, Color.RED)
        drawSticker(Canvas(canvasBmp), spec)
        assertEquals(Color.RED, canvasBmp.getPixel(32, 32))
        assertEquals(0, Color.alpha(canvasBmp.getPixel(2, 2)))

        // Turned upright, the rectangle's wide edge becomes its tall edge.
        val turnedBmp = bitmap(64, 64, Color.TRANSPARENT)
        drawSticker(Canvas(turnedBmp), spec.copy(rotation = 90f))
        assertEquals(Color.RED, turnedBmp.getPixel(32, 48))
        assertEquals(0, Color.alpha(turnedBmp.getPixel(12, 32)))

        // Emoji stickers paint their glyph.
        val emojiBmp = bitmap(64, 64, Color.TRANSPARENT)
        drawSticker(Canvas(emojiBmp), StickerSpec("😀", null, 32f, 32f, 40f, 0f, Color.BLACK))
        var ink = false
        for (x in 12 until 52) for (y in 12 until 52) if (Color.alpha(emojiBmp.getPixel(x, y)) > 0) ink = true
        assertTrue("an emoji sticker should paint something", ink)
    }

    @Test fun placingAStickerMakesAnEditableLayerAndUndoTakesItBack() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Circle
        c.stickerColor = Color.RED
        c.stickerSize = 120f
        assertTrue(c.addStickerAt(40f, 40f))
        assertEquals(2, c.layers.size)
        val layer = c.layers.last()
        assertTrue(layer.sticker != null)
        assertEquals(layer.id, c.selectedId)
        assertEquals(layer.id, c.stickerSelectedLayerId)
        assertEquals(Color.RED, layer.bitmap.getPixel(40, 40))
        assertTrue(c.canUndo)
        c.undo()
        assertEquals(1, c.layers.size)
        assertNull(c.stickerSelectedLayerId)
        c.dispose(); scope.cancel()
    }

    @Test fun draggingTheStickerMovesItAndOneUndoPutsItBack() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Circle
        c.stickerColor = Color.RED
        c.stickerSize = 120f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        val before = c.layers.first { it.id == id }.sticker!!

        c.beginStickerDrag(40f, 40f, 1)
        c.dragSticker(56f, 48f)
        assertEquals(before.cx + 16f, c.stickerLive!!.cx, 0.5f)
        c.endStickerDrag()

        val after = c.layers.first { it.id == id }.sticker!!
        assertEquals(before.cx + 16f, after.cx, 0.5f)
        assertEquals(before.cy + 8f, after.cy, 0.5f)
        // The bitmap followed the object: the old centre is clear, the new one inked.
        assertEquals(0, Color.alpha(c.layers.first { it.id == id }.bitmap.getPixel(40, 40)))
        assertEquals(Color.RED, c.layers.first { it.id == id }.bitmap.getPixel(56, 48))

        c.undo()
        assertEquals(before.cx, c.layers.first { it.id == id }.sticker!!.cx, 0.5f)
        c.dispose(); scope.cancel()
    }

    @Test fun cornerScalesAndHandleTurnsTheStickerAboutItsCentre() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Rect
        c.stickerColor = Color.BLUE
        c.stickerSize = 100f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        val before = c.layers.first { it.id == id }.sticker!!

        // Corner: from the box edge to twice as far out doubles the size.
        c.beginStickerDrag(90f, 40f, 3)
        c.dragSticker(140f, 40f)
        c.endStickerDrag()
        val scaled = c.layers.first { it.id == id }.sticker!!
        assertEquals(before.size * 2f, scaled.size, 1f)

        // Turn handle: a quarter turn clockwise reads 90 degrees.
        c.beginStickerDrag(40f, -10f, 2)
        c.dragSticker(90f, 40f)
        c.endStickerDrag()
        val turned = c.layers.first { it.id == id }.sticker!!
        assertEquals(90f, turned.rotation, 1f)
        c.dispose(); scope.cancel()
    }

    @Test fun pinchScalesAndTurnsInOneGestureAndSlidersStayLiveUntilCommitted() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Star
        c.stickerColor = Color.GREEN
        c.stickerSize = 80f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        val before = c.layers.first { it.id == id }.sticker!!

        c.beginStickerDrag(40f, 40f, 4)
        c.pinchSticker(1.5f, 30f)
        assertEquals(before.size * 1.5f, c.stickerLive!!.size, 0.5f)
        c.endStickerDrag()
        val pinched = c.layers.first { it.id == id }.sticker!!
        assertEquals(1.5f * before.size, pinched.size, 0.5f)
        assertEquals(30f, pinched.rotation, 0.5f)

        // A slider draws live; the layer only takes it on release, or on commit.
        c.previewStickerSize(120f)
        assertEquals(120f, c.stickerLive!!.size, 0.5f)
        assertEquals(pinched.size, c.layers.first { it.id == id }.sticker!!.size, 0.5f)
        c.commitStickerLive()
        assertEquals(120f, c.layers.first { it.id == id }.sticker!!.size, 0.5f)

        c.previewStickerRotation(-45f)
        c.commitStickerLive()
        assertEquals(-45f, c.layers.first { it.id == id }.sticker!!.rotation, 0.5f)
        c.dispose(); scope.cancel()
    }

    @Test fun tappingPicksTheStickerUnderTheFingerAndEmptyCanvasDeselects() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Circle
        c.stickerColor = Color.RED
        c.stickerSize = 90f
        c.addStickerAt(30f, 30f)
        val id = c.selectedId
        assertTrue(c.selectStickerAt(30f, 30f, 4f))
        assertEquals(id, c.stickerSelectedLayerId)
        // A tap well outside the sticker clears the selection instead of replacing it.
        assertFalse(c.selectStickerAt(75f, 75f, 4f))
        assertNull(c.stickerSelectedLayerId)
        assertEquals(2, c.layers.size)
        c.dispose(); scope.cancel()
    }

    @Test fun mergingDropsTheObjectAndKeepsthePixels() {
        val (c, scope) = controller()
        c.stickerEmoji = "🔥"
        c.stickerSize = 100f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        c.mergeSelectedSticker()
        val merged = c.layers.first { it.id == id }
        assertNull(merged.sticker)
        assertNull(c.stickerSelectedLayerId)
        // The emoji stays painted after the object is gone.
        var ink = false
        for (x in 10 until 70) for (y in 10 until 70) if (merged.bitmap.getPixel(x, y) != Color.WHITE) ink = true
        assertTrue(ink)
        c.dispose(); scope.cancel()
    }

    @Test fun restylingReplacesTheSelectedStickerInPlace() {
        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Circle
        c.stickerColor = Color.RED
        c.stickerSize = 90f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        c.restyleSelectedSticker("❤️", null)
        val next = c.layers.first { it.id == id }.sticker!!
        assertEquals("❤️", next.emoji)
        assertNull(next.shape)
        assertEquals(Color.RED, next.color)
        assertNotEquals(0, next.size)
        c.dispose(); scope.cancel()
    }

    @Test fun flippingMirrorsTheInkAndKeepsTheBox() {
        val plain = bitmap(80, 80, Color.TRANSPARENT)
        val spec = StickerSpec(null, StickerShape.Arrow, 40f, 40f, 60f, 0f, Color.RED)
        drawSticker(Canvas(plain), spec)
        val mirrored = bitmap(80, 80, Color.TRANSPARENT)
        drawSticker(Canvas(mirrored), spec.copy(flipH = true))
        // A mirrored stamp is the original reflected about its centre column.
        var compared = 0
        for (x in 12 until 68) for (y in 20 until 60) {
            val a = plain.getPixel(x, y)
            val b = mirrored.getPixel(80 - 1 - x, y)
            assertEquals(Color.alpha(a) > 0, Color.alpha(b) > 0)
            compared++
        }
        assertTrue(compared > 1000)

        val (c, scope) = controller()
        c.stickerEmoji = null
        c.stickerShape = StickerShape.Arrow
        c.stickerColor = Color.RED
        c.stickerSize = 60f
        c.addStickerAt(40f, 40f)
        val id = c.selectedId
        val before = c.layers.first { it.id == id }.sticker!!
        c.flipSelectedSticker(true)
        val flipped = c.layers.first { it.id == id }.sticker!!
        assertTrue(flipped.flipH)
        assertFalse(flipped.flipV)
        // Mirroring is not a move: centre, size and angle stay put.
        assertEquals(before.cx, flipped.cx, 0.01f)
        assertEquals(before.cy, flipped.cy, 0.01f)
        assertEquals(before.size, flipped.size, 0.01f)
        // It is undoable like any other sticker edit.
        c.undo()
        assertFalse(c.layers.first { it.id == id }.sticker!!.flipH)
        c.dispose(); scope.cancel()
    }
}
