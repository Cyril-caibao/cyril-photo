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
class ShapeDrawingTest {

    private fun bitmap(w: Int, h: Int, color: Int = Color.WHITE): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.eraseColor(color) }

    @Test fun filledEllipseStarAndHeartStayInsideTheirGeometry() {
        val ellipse = bitmap(64, 64, Color.TRANSPARENT)
        drawShapeOnCanvas(Canvas(ellipse), 8f, 8f, 56f, 56f, ShapeKind.Ellipse, Color.RED, true, 1f, 64, 64)
        assertEquals(Color.RED, ellipse.getPixel(32, 32))
        assertEquals(0, Color.alpha(ellipse.getPixel(9, 9)))

        val star = bitmap(64, 64, Color.TRANSPARENT)
        drawShapeOnCanvas(Canvas(star), 4f, 4f, 60f, 60f, ShapeKind.Star, Color.BLUE, true, 1f, 64, 64)
        assertEquals(Color.BLUE, star.getPixel(32, 34))
        assertEquals(0, Color.alpha(star.getPixel(6, 6)))

        val heart = bitmap(64, 64, Color.TRANSPARENT)
        drawShapeOnCanvas(Canvas(heart), 6f, 6f, 58f, 58f, ShapeKind.Heart, Color.GREEN, true, 1f, 64, 64)
        assertEquals(Color.GREEN, heart.getPixel(24, 28))
        assertEquals(Color.GREEN, heart.getPixel(40, 28))
        assertEquals(Color.GREEN, heart.getPixel(32, 48))
        assertEquals(0, Color.alpha(heart.getPixel(8, 8)))

        val triangle = bitmap(64, 64, Color.TRANSPARENT)
        drawShapeOnCanvas(Canvas(triangle), 4f, 4f, 60f, 60f, ShapeKind.Triangle, Color.MAGENTA, true, 1f, 64, 64)
        assertEquals(Color.MAGENTA, triangle.getPixel(32, 48))
        assertEquals(0, Color.alpha(triangle.getPixel(8, 10)))

        val pentagon = bitmap(64, 64, Color.TRANSPARENT)
        drawShapeOnCanvas(Canvas(pentagon), 4f, 4f, 60f, 60f, ShapeKind.Pentagon, Color.CYAN, true, 1f, 64, 64)
        assertEquals(Color.CYAN, pentagon.getPixel(32, 32))
        assertEquals(0, Color.alpha(pentagon.getPixel(6, 6)))
    }

    @Test fun outlineAndLineKindsOnlyPaintTheStroke() {
        val outlined = bitmap(64, 64, Color.WHITE)
        drawShapeOnCanvas(Canvas(outlined), 10f, 10f, 54f, 54f, ShapeKind.Rectangle, Color.RED, false, 6f, 64, 64)
        assertEquals(Color.RED, outlined.getPixel(32, 11))
        assertEquals(Color.WHITE, outlined.getPixel(32, 32))
        assertEquals(Color.WHITE, outlined.getPixel(5, 5))

        val line = bitmap(64, 64, Color.WHITE)
        drawShapeOnCanvas(Canvas(line), 6f, 20f, 58f, 20f, ShapeKind.Line, Color.BLUE, true, 6f, 64, 64)
        assertEquals(Color.BLUE, line.getPixel(32, 20))
        assertEquals(Color.WHITE, line.getPixel(32, 45))

        val arrow = bitmap(64, 64, Color.WHITE)
        drawShapeOnCanvas(Canvas(arrow), 6f, 32f, 58f, 32f, ShapeKind.Arrow, Color.BLACK, true, 4f, 64, 64)
        assertEquals(Color.BLACK, arrow.getPixel(20, 32))
        assertEquals(Color.WHITE, arrow.getPixel(20, 50))
        // Arrow head adds diagonal wings behind the tip.
        var wingInk = false
        for (x in 40..52) for (y in 24..30) if (arrow.getPixel(x, y) == Color.BLACK) wingInk = true
        assertTrue(wingInk)
    }

    @Test fun controllerShapeToolCreatesDedicatedLayerAndSupportsUndo() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(64, 64, Color.WHITE))

        c.shapeKind = ShapeKind.Rectangle
        c.shapeFilled = true
        c.shapeColor = Color.RED
        c.beginShape(10f, 10f)
        c.dragShape(40f, 34f)
        assertTrue(c.shapeDrawing)
        assertTrue(c.endShape())
        assertFalse(c.shapeDrawing)
        assertEquals(2, c.layers.size)
        val base = c.layers[0]
        val shapeLayer = c.layers[1]
        assertEquals(Color.WHITE, base.bitmap.getPixel(24, 20))
        assertTrue(base.shape == null)
        assertEquals(Color.RED, shapeLayer.bitmap.getPixel(24, 20))
        assertEquals(Color.WHITE, base.bitmap.getPixel(2, 2))
        assertEquals(0, Color.alpha(shapeLayer.bitmap.getPixel(2, 2)))
        assertEquals(shapeLayer.id, c.selectedId)
        assertEquals(shapeLayer.id, c.shapeSelectedLayerId)
        assertEquals(ShapeKind.Rectangle, shapeLayer.shape?.kind)
        assertTrue(c.canUndo)
        c.undo()
        assertEquals(1, c.layers.size)
        assertEquals(Color.WHITE, c.layers[0].bitmap.getPixel(24, 20))
        assertTrue(c.shapeSelectedLayerId == null)
        c.dispose(); scope.cancel()
    }

    @Test fun selectedShapeNodesCanBeDraggedMovedAndUndone() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(64, 64, Color.WHITE))
        c.shapeColor = Color.RED
        c.beginShape(10f, 10f); c.dragShape(40f, 34f); assertTrue(c.endShape())
        val shapeId = c.selectedId
        val layerIdx = c.layers.indexOfFirst { it.id == shapeId }

        // Drag the bottom-right node inwards: the shape shrinks and old pixels disappear.
        c.shapePointerDown(40f, 34f, 4f)
        c.shapePointerMove(30f, 24f)
        assertEquals(30f, c.shapeLivePreview!!.right)
        c.shapePointerUp()
        assertEquals(30f, c.layers[layerIdx].shape!!.right)
        assertEquals(Color.RED, c.layers[layerIdx].bitmap.getPixel(20, 20))
        assertEquals(0, Color.alpha(c.layers[layerIdx].bitmap.getPixel(35, 30)))

        // Drag from inside the shape moves the whole geometry.
        c.shapePointerDown(16f, 16f, 4f)
        c.shapePointerMove(26f, 26f)
        c.shapePointerUp()
        val moved = c.layers[layerIdx].shape!!
        assertEquals(20f, moved.left, 0.01f)
        assertEquals(20f, moved.top, 0.01f)
        assertEquals(40f, moved.right, 0.01f)
        assertEquals(0, Color.alpha(c.layers[layerIdx].bitmap.getPixel(12, 12)))
        assertEquals(Color.RED, c.layers[layerIdx].bitmap.getPixel(30, 30))

        // Tapping the shape selects its layer again; undo restores the previous node geometry.
        c.selectLayer(c.layers[0].id)
        assertTrue(c.selectShapeAt(30f, 30f, 4f))
        assertEquals(shapeId, c.selectedId)
        assertEquals(shapeId, c.shapeSelectedLayerId)
        c.undo()
        assertEquals(30f, c.layers[layerIdx].shape!!.right, 0.01f)
        c.dispose(); scope.cancel()
    }

    @Test fun tinyDragsAndCancelledShapesDoNotModifyLayer() {
        val app = RuntimeEnvironment.getApplication()
        val scope = CoroutineScope(Dispatchers.Main + Job())
        val c = ImageEditorController(app, scope)
        val setDocument = ImageEditorController::class.java.getDeclaredMethod("setDocument", Bitmap::class.java)
        setDocument.isAccessible = true
        setDocument.invoke(c, bitmap(32, 32, Color.WHITE))

        c.beginShape(5f, 5f)
        c.dragShape(5.5f, 5.5f)
        assertFalse(c.endShape())
        assertEquals(1, c.layers.size)
        assertEquals(Color.WHITE, c.layers[0].bitmap.getPixel(5, 5))
        assertFalse(c.canUndo)

        c.beginShape(2f, 2f)
        c.dragShape(30f, 30f)
        c.cancelShape()
        assertFalse(c.shapeDrawing)
        assertEquals(1, c.layers.size)
        assertEquals(Color.WHITE, c.layers[0].bitmap.getPixel(16, 16))
        assertFalse(c.canUndo)
        c.dispose(); scope.cancel()
    }
}