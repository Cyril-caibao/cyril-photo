package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.os.Build
import java.io.ByteArrayOutputStream

/** Layer transform operations available in the Layers panel (Krita-style transform layer subset). */
enum class LayerTransformOp(val labelKey: String) {
    FlipHorizontal("imageEditor_layer_op_flipH"),
    FlipVertical("imageEditor_layer_op_flipV"),
    Rotate90CW("imageEditor_layer_op_rotateCW"),
    Rotate90CCW("imageEditor_layer_op_rotateCCW"),
    ScaleHalf("imageEditor_layer_op_half"),
    Scale2x("imageEditor_layer_op_scale2x"),
}

/**
 * Transforms one layer in place on the same canvas dimensions. Rotations scale to fit the widest
 * content so nothing is cropped unintentionally when the layer is not square.
 */
fun transformLayerBitmap(src: Bitmap, op: LayerTransformOp): Bitmap {
    val w = src.width
    val h = src.height
    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val cx = w / 2f
    val cy = h / 2f
    val matrix = Matrix()
    when (op) {
        LayerTransformOp.FlipHorizontal -> matrix.setScale(-1f, 1f, cx, cy)
        LayerTransformOp.FlipVertical -> matrix.setScale(1f, -1f, cx, cy)
        LayerTransformOp.Rotate90CW -> {
            matrix.setRotate(90f, cx, cy)
            val fit = minOf(w.toFloat() / h, h.toFloat() / w).coerceAtMost(1f)
            if (fit < 1f) matrix.postScale(fit, fit, cx, cy)
        }
        LayerTransformOp.Rotate90CCW -> {
            matrix.setRotate(-90f, cx, cy)
            val fit = minOf(w.toFloat() / h, h.toFloat() / w).coerceAtMost(1f)
            if (fit < 1f) matrix.postScale(fit, fit, cx, cy)
        }
        LayerTransformOp.ScaleHalf -> matrix.setScale(0.5f, 0.5f, cx, cy)
        LayerTransformOp.Scale2x -> matrix.setScale(2f, 2f, cx, cy)
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(src, matrix, paint)
    return out
}

/** Compression format used for [ExportFormat] (WebP lossy on API 30+, legacy WebP otherwise). */
@Suppress("DEPRECATION")
fun exportCompressFormat(format: ExportFormat): Bitmap.CompressFormat = when (format) {
    ExportFormat.Png -> Bitmap.CompressFormat.PNG
    ExportFormat.Jpg -> Bitmap.CompressFormat.JPEG
    ExportFormat.Webp -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
        Bitmap.CompressFormat.WEBP_LOSSY
    } else {
        Bitmap.CompressFormat.WEBP
    }
}

fun exportQualityFor(format: ExportFormat, quality: Int): Int = when (format) {
    ExportFormat.Png -> 100
    ExportFormat.Jpg, ExportFormat.Webp -> quality.coerceIn(10, 100)
}

/** Shared encoder used by export and by tests. */
fun compressBitmapToBytes(bitmap: Bitmap, format: ExportFormat, quality: Int = 90): ByteArray {
    val out = ByteArrayOutputStream()
    val ok = bitmap.compress(exportCompressFormat(format), exportQualityFor(format, quality), out)
    if (!ok) error("Bitmap compression failed")
    return out.toByteArray()
}
// ---- Krita-style interactive free transform ---------------------------------

/**
 * State of the free-transform tool. The layer bitmap ([srcW]x[srcH]) is mapped into document
 * space by: rotate around the bitmap centre, scale (with optional flips), then move the centre to
 * ([cx], [cy]). Rotation is clockwise degrees in screen coordinates.
 */
data class FreeTransformState(
    val srcW: Int = 0,
    val srcH: Int = 0,
    val cx: Float = 0f,
    val cy: Float = 0f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotationDeg: Float = 0f,
    val flipH: Boolean = false,
    val flipV: Boolean = false,
) {
    val effectiveScaleX: Float get() = scaleX * (if (flipH) -1f else 1f)
    val effectiveScaleY: Float get() = scaleY * (if (flipV) -1f else 1f)
}

private const val FT_MIN_SCALE = 0.05f
private const val FT_MAX_SCALE = 8f

fun normalizeDegrees(deg: Float): Float {
    var d = deg % 360f
    if (d > 180f) d -= 360f
    if (d < -180f) d += 360f
    return d
}

/** Maps a source-local point (origin at bitmap centre) into document coordinates. */
fun freeTransformPoint(ft: FreeTransformState, lx: Float, ly: Float): Pair<Float, Float> {
    val sx = lx * ft.effectiveScaleX
    val sy = ly * ft.effectiveScaleY
    val r = Math.toRadians(ft.rotationDeg.toDouble())
    val c = kotlin.math.cos(r).toFloat()
    val s = kotlin.math.sin(r).toFloat()
    return (sx * c - sy * s + ft.cx) to (sx * s + sy * c + ft.cy)
}

/** Transformed corners in document coordinates: TL, TR, BR, BL. */
fun freeTransformCorners(ft: FreeTransformState): List<Pair<Float, Float>> {
    val hw = ft.srcW / 2f
    val hh = ft.srcH / 2f
    return listOf(
        freeTransformPoint(ft, -hw, -hh),
        freeTransformPoint(ft, hw, -hh),
        freeTransformPoint(ft, hw, hh),
        freeTransformPoint(ft, -hw, hh),
    )
}

/** Rotation handle above the top edge's midpoint, [offsetDoc] document pixels away. */
fun freeTransformRotationHandle(ft: FreeTransformState, offsetDoc: Float): Pair<Float, Float> {
    val top = freeTransformPoint(ft, 0f, -ft.srcH / 2f)
    val r = Math.toRadians(ft.rotationDeg.toDouble())
    val c = kotlin.math.cos(r).toFloat()
    val s = kotlin.math.sin(r).toFloat()
    return (top.first + s * offsetDoc) to (top.second - c * offsetDoc)
}

/** True when a document point lies inside the transformed bitmap rectangle. */
fun freeTransformContains(ft: FreeTransformState, x: Float, y: Float): Boolean {
    if (ft.srcW <= 0 || ft.srcH <= 0) return false
    val r = Math.toRadians(-ft.rotationDeg.toDouble())
    val c = kotlin.math.cos(r).toFloat()
    val s = kotlin.math.sin(r).toFloat()
    val dx = x - ft.cx
    val dy = y - ft.cy
    val rx = dx * c - dy * s
    val ry = dx * s + dy * c
    val ex = ft.effectiveScaleX
    val ey = ft.effectiveScaleY
    if (kotlin.math.abs(ex) < 1e-5f || kotlin.math.abs(ey) < 1e-5f) return false
    return kotlin.math.abs(rx / ex) <= ft.srcW / 2f && kotlin.math.abs(ry / ey) <= ft.srcH / 2f
}

/**
 * Drags corner [cornerIndex] (0 TL, 1 TR, 2 BR, 3 BL) to document point ([px], [py]); the
 * opposite corner stays fixed. Dragging past the opposite corner flips that axis.
 */
fun dragFreeTransformCorner(ft: FreeTransformState, cornerIndex: Int, px: Float, py: Float): FreeTransformState {
    if (cornerIndex !in 0..3 || ft.srcW <= 0 || ft.srcH <= 0) return ft
    val sx = floatArrayOf(-1f, 1f, 1f, -1f)[cornerIndex]
    val sy = floatArrayOf(-1f, -1f, 1f, 1f)[cornerIndex]
    val corners = freeTransformCorners(ft)
    val fixed = corners[(cornerIndex + 2) % 4]
    val dx = px - fixed.first
    val dy = py - fixed.second
    val r = Math.toRadians(-ft.rotationDeg.toDouble())
    val c = kotlin.math.cos(r).toFloat()
    val s = kotlin.math.sin(r).toFloat()
    val rx = dx * c - dy * s
    val ry = dx * s + dy * c
    // Local vector between opposite corners is (sx*w*effX, sy*h*effY).
    var newEx = sx * rx / ft.srcW
    var newEy = sy * ry / ft.srcH
    if (kotlin.math.abs(newEx) < 1e-4f) newEx = if (ft.effectiveScaleX >= 0f) 1e-4f else -1e-4f
    if (kotlin.math.abs(newEy) < 1e-4f) newEy = if (ft.effectiveScaleY >= 0f) 1e-4f else -1e-4f
    newEx = newEx.coerceIn(-FT_MAX_SCALE, FT_MAX_SCALE)
    newEy = newEy.coerceIn(-FT_MAX_SCALE, FT_MAX_SCALE)
    if (kotlin.math.abs(newEx) < FT_MIN_SCALE) newEx = if (newEx >= 0f) FT_MIN_SCALE else -FT_MIN_SCALE
    if (kotlin.math.abs(newEy) < FT_MIN_SCALE) newEy = if (newEy >= 0f) FT_MIN_SCALE else -FT_MIN_SCALE
    val rr = Math.toRadians(ft.rotationDeg.toDouble())
    val rc = kotlin.math.cos(rr).toFloat()
    val rs = kotlin.math.sin(rr).toFloat()
    val vx = sx * ft.srcW / 2f * newEx
    val vy = sy * ft.srcH / 2f * newEy
    val cx = fixed.first + vx * rc - vy * rs
    val cy = fixed.second + vx * rs + vy * rc
    return ft.copy(
        cx = cx, cy = cy,
        scaleX = kotlin.math.abs(newEx), scaleY = kotlin.math.abs(newEy),
        flipH = newEx < 0f, flipV = newEy < 0f,
    )
}

/** Renders the transformed layer into a [outW]x[outH] document-sized bitmap (content clipped). */
fun renderFreeTransformBitmap(src: Bitmap, ft: FreeTransformState, outW: Int, outH: Int): Bitmap {
    val out = Bitmap.createBitmap(outW.coerceAtLeast(1), outH.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
    val canvas = Canvas(out)
    val matrix = Matrix()
    matrix.postTranslate(-src.width / 2f, -src.height / 2f)
    matrix.postScale(ft.effectiveScaleX, ft.effectiveScaleY)
    matrix.postRotate(ft.rotationDeg)
    matrix.postTranslate(ft.cx, ft.cy)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(src, matrix, paint)
    return out
}
