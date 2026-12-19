package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmokeRobolectricTest {
    @Test
    fun bitmapCanvasAndChannelMatrixWork() {
        val src = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.argb(255, 200, 100, 50))
        val redView = isolateChannelColor(src, ColorChannel.Red).getPixel(1, 1)
        // Red is the dominant component for (200,100,50), so red view keeps it colour.
        assertEquals(200, Color.red(redView))
        assertEquals(100, Color.green(redView))
        assertEquals(50, Color.blue(redView))
        assertEquals(255, Color.alpha(redView))
        // Blue view desaturates that non-blue pixel to luminance (~124).
        val blueView = isolateChannelColor(src, ColorChannel.Blue).getPixel(1, 1)
        assertEquals(Color.red(blueView), Color.green(blueView))
        assertEquals(Color.red(blueView), Color.blue(blueView))
        assertTrue(Color.red(blueView) in 120..128)
        assertTrue(Color.alpha(blueView) == 255)
        // RGB channel-hiding matrix still zeroes the hidden component.
        val matrixOut = Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(channelColorMatrix(ColorChannel.Rgb, setOf(ColorChannel.Red))) }
        Canvas(matrixOut).drawBitmap(src, 0f, 0f, paint)
        val p = matrixOut.getPixel(1, 1)
        assertEquals(0, Color.red(p))
        assertEquals(100, Color.green(p))
        assertEquals(50, Color.blue(p))
    }
}
