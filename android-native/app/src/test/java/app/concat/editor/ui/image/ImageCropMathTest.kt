package app.concat.editor.ui.image

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ImageCropMathTest {

    private fun hit(
        rect: NormRect,
        x: Float,
        y: Float,
        radius: Float = 108f,
        band: Float = 90f,
    ) = cropHit(rect, Offset(x, y), 0f, 0f, 1f, 1000, 1000, radius, band)

    // With identity pan/scale and a 1000x1000 document the crop rectangle
    // 0.1..0.9 x 0.2..0.8 maps to pixels left=100, top=200, right=900, bottom=800.
    private val rect = NormRect(0.1f, 0.2f, 0.9f, 0.8f)

    @Test fun cornersUseGenerousRadiusAndWinOverEdges() {
        // Exact corners.
        assertEquals(CropHandle.TopLeft, hit(rect, 100f, 200f))
        assertEquals(CropHandle.TopRight, hit(rect, 900f, 200f))
        assertEquals(CropHandle.BottomLeft, hit(rect, 100f, 800f))
        assertEquals(CropHandle.BottomRight, hit(rect, 900f, 800f))
        // Touches 70px inside/around the corner (well beyond the old 26dp/52px dot).
        assertEquals(CropHandle.TopLeft, hit(rect, 160f, 250f))
        assertEquals(CropHandle.TopRight, hit(rect, 830f, 210f))
        assertEquals(CropHandle.BottomLeft, hit(rect, 130f, 870f))
        assertEquals(CropHandle.BottomRight, hit(rect, 970f, 860f))
        // Even diagonally 70px from the corner center the circular zone catches it.
        assertEquals(CropHandle.TopLeft, hit(rect, 50f, 150f))
        // Just outside the corner radius falls through to edge or nothing.
        assertNull(hit(rect, 400f, 100f, radius = 60f, band = 10f))
    }

    @Test fun wholeEdgeLengthResizesEdgeNotOnlyMidpoint() {
        // Far from the midpoint circles: x=300 is 200px right of the top-left corner.
        assertEquals(CropHandle.Top, hit(rect, 300f, 210f))
        assertEquals(CropHandle.Bottom, hit(rect, 700f, 790f))
        assertEquals(CropHandle.Left, hit(rect, 120f, 350f))
        assertEquals(CropHandle.Right, hit(rect, 880f, 650f))
        // Edges also respond in a band just outside and inside the line.
        assertEquals(CropHandle.Top, hit(rect, 500f, 130f))
        assertEquals(CropHandle.Bottom, hit(rect, 500f, 880f))
        assertEquals(CropHandle.Left, hit(rect, 30f, 500f))
        assertEquals(CropHandle.Right, hit(rect, 970f, 500f))
        assertEquals(CropHandle.Top, hit(rect, 500f, 260f))
        // Well inside the box moves the crop rectangle; far outside hits nothing.
        assertEquals(CropHandle.Move, hit(rect, 500f, 500f))
        assertNull(hit(rect, 500f, 40f))
    }

    @Test fun cornerAndEdgeDragsResizeInFreeMode() {
        val base = NormRect(0.2f, 0.2f, 0.8f, 0.8f)
        val tl = moveCropRect(base, CropHandle.TopLeft, 0.05f, 0.07f, null, 1000f, 1000f)
        assertEquals(0.25f, tl.left, 1e-4f)
        assertEquals(0.27f, tl.top, 1e-4f)
        assertEquals(0.8f, tl.right, 1e-4f)
        assertEquals(0.8f, tl.bottom, 1e-4f)

        val br = moveCropRect(base, CropHandle.BottomRight, -0.1f, -0.15f, null, 1000f, 1000f)
        assertEquals(0.2f, br.left, 1e-4f)
        assertEquals(0.2f, br.top, 1e-4f)
        assertEquals(0.7f, br.right, 1e-4f)
        assertEquals(0.65f, br.bottom, 1e-4f)

        val tr = moveCropRect(base, CropHandle.TopRight, 0.1f, -0.05f, null, 1000f, 1000f)
        assertEquals(0.2f, tr.left, 1e-4f)
        assertEquals(0.15f, tr.top, 1e-4f)
        assertEquals(0.9f, tr.right, 1e-4f)
        assertEquals(0.8f, tr.bottom, 1e-4f)

        val bl = moveCropRect(base, CropHandle.BottomLeft, -0.05f, 0.1f, null, 1000f, 1000f)
        assertEquals(0.15f, bl.left, 1e-4f)
        assertEquals(0.2f, bl.top, 1e-4f)
        assertEquals(0.8f, bl.right, 1e-4f)
        assertEquals(0.9f, bl.bottom, 1e-4f)

        val top = moveCropRect(base, CropHandle.Top, 0f, -0.1f, null, 1000f, 1000f)
        assertEquals(0.1f, top.top, 1e-4f)
        assertEquals(0.2f, top.left, 1e-4f)
        assertEquals(0.8f, top.right, 1e-4f)
        assertEquals(0.8f, top.bottom, 1e-4f)

        val right = moveCropRect(base, CropHandle.Right, -0.1f, 0f, null, 1000f, 1000f)
        assertEquals(0.7f, right.right, 1e-4f)
        assertEquals(0.2f, right.top, 1e-4f)

        val moved = moveCropRect(base, CropHandle.Move, 0.5f, -0.5f, null, 1000f, 1000f)
        assertEquals(0.4f, moved.left, 1e-4f)
        assertEquals(0.0f, moved.top, 1e-4f)
        assertEquals(1.0f, moved.right, 1e-4f)
        assertEquals(0.6f, moved.bottom, 1e-4f)
    }

    @Test fun ratioLockedCornerAndEdgeDragKeepRequestedAspect() {
        val base = NormRect(0.1f, 0.1f, 0.9f, 0.9f) // pixel 0.8*1200=960 x 0.8*1000=800
        val ratio = 4f / 3f
        val br = moveCropRect(base, CropHandle.BottomRight, 0.05f, 0f, ratio, 1200f, 1000f)
        val brAspect = (br.width * 1200f) / (br.height * 1000f)
        assertTrue("expected 4:3, got $brAspect", abs(brAspect - ratio) < 1e-3f)
        assertEquals(0.1f, br.left, 1e-4f)
        assertEquals(0.1f, br.top, 1e-4f)

        val right = moveCropRect(base, CropHandle.Right, 0.05f, 0f, ratio, 1200f, 1000f)
        val rightAspect = (right.width * 1200f) / (right.height * 1000f)
        assertTrue("expected 4:3, got $rightAspect", abs(rightAspect - ratio) < 1e-3f)
        assertEquals(0.1f, right.left, 1e-4f)

        val bottom = moveCropRect(base, CropHandle.Bottom, 0f, 0.05f, ratio, 1200f, 1000f)
        val bottomAspect = (bottom.width * 1200f) / (bottom.height * 1000f)
        assertTrue("expected 4:3, got $bottomAspect", abs(bottomAspect - ratio) < 1e-3f)

        // Minimum size is still enforced when dragging a corner past the opposite one.
        val tiny = moveCropRect(base, CropHandle.TopLeft, 2f, 2f, null, 1000f, 1000f)
        assertTrue(tiny.left <= tiny.right - 0.039f)
        assertTrue(tiny.top <= tiny.bottom - 0.039f)
    }
}