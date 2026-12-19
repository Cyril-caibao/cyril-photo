package app.concat.editor.ui.image

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Vector shape kinds that can be dragged out on the canvas with the Shapes tool. */
enum class ShapeKind { Rectangle, RoundRect, Ellipse, Line, Arrow, Triangle, Diamond, Pentagon, Star, Heart }

/** Editable vector description of one shape; stored on dedicated shape layers. */
data class ShapeSpec(
    val kind: ShapeKind,
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val color: Int,
    val filled: Boolean,
    val strokeWidth: Float,
) {
    val left: Float get() = min(startX, endX)
    val top: Float get() = min(startY, endY)
    val right: Float get() = max(startX, endX)
    val bottom: Float get() = max(startY, endY)
    val isLineLike: Boolean get() = kind == ShapeKind.Line || kind == ShapeKind.Arrow
}

fun drawShapeOnCanvas(canvas: Canvas, spec: ShapeSpec, docW: Int, docH: Int) {
    drawShapeOnCanvas(
        canvas, spec.startX, spec.startY, spec.endX, spec.endY,
        spec.kind, spec.color, spec.filled, spec.strokeWidth, docW, docH,
    )
}

/** Control points shown while a shape layer is selected: 4 bounding corners or 2 line endpoints. */
fun shapeHandlePoints(spec: ShapeSpec): List<Pair<Float, Float>> {
    if (spec.isLineLike) return listOf(spec.startX to spec.startY, spec.endX to spec.endY)
    return listOf(
        spec.left to spec.top,
        spec.right to spec.top,
        spec.right to spec.bottom,
        spec.left to spec.bottom,
    )
}

fun shapeHitTest(spec: ShapeSpec, x: Float, y: Float, tolerance: Float): Boolean {
    val tol = tolerance.coerceAtLeast(0f)
    if (spec.isLineLike) {
        val dx = spec.endX - spec.startX
        val dy = spec.endY - spec.startY
        val len2 = dx * dx + dy * dy
        if (len2 < 1e-4f) return hypot((x - spec.startX).toDouble(), (y - spec.startY).toDouble()) <= tol + spec.strokeWidth / 2f
        val t = (((x - spec.startX) * dx + (y - spec.startY) * dy) / len2).coerceIn(0f, 1f)
        val px = spec.startX + t * dx
        val py = spec.startY + t * dy
        return hypot((x - px).toDouble(), (y - py).toDouble()) <= tol + spec.strokeWidth / 2f
    }
    return x >= spec.left - tol && x <= spec.right + tol && y >= spec.top - tol && y <= spec.bottom + tol
}

/** Moves one control point of [spec] to ([x],[y]); opposite bounds stay fixed. */
fun shapeWithHandleMoved(spec: ShapeSpec, handleIndex: Int, x: Float, y: Float, docW: Int, docH: Int): ShapeSpec {
    val cx = x.coerceIn(0f, docW.toFloat())
    val cy = y.coerceIn(0f, docH.toFloat())
    if (spec.isLineLike) {
        return if (handleIndex == 0) spec.copy(startX = cx, startY = cy) else spec.copy(endX = cx, endY = cy)
    }
    val minSize = 2f
    var l = spec.left; var t = spec.top; var r = spec.right; var b = spec.bottom
    when (handleIndex) {
        0 -> { l = cx.coerceAtMost(r - minSize); t = cy.coerceAtMost(b - minSize) }
        1 -> { r = cx.coerceAtLeast(l + minSize); t = cy.coerceAtMost(b - minSize) }
        2 -> { r = cx.coerceAtLeast(l + minSize); b = cy.coerceAtLeast(t + minSize) }
        3 -> { l = cx.coerceAtMost(r - minSize); b = cy.coerceAtLeast(t + minSize) }
    }
    l = l.coerceIn(0f, docW.toFloat()); r = r.coerceIn(0f, docW.toFloat())
    t = t.coerceIn(0f, docH.toFloat()); b = b.coerceIn(0f, docH.toFloat())
    return spec.copy(startX = l, startY = t, endX = r, endY = b)
}

/** Translates the whole shape while keeping it inside the document. */
fun shapeTranslated(spec: ShapeSpec, dx: Float, dy: Float, docW: Int, docH: Int): ShapeSpec {
    val boundsW = spec.right - spec.left
    val boundsH = spec.bottom - spec.top
    val minDx = -spec.left
    val maxDx = docW - spec.right
    val minDy = -spec.top
    val maxDy = docH - spec.bottom
    val adx = if (maxDx >= minDx) dx.coerceIn(minDx, maxDx) else 0f
    val ady = if (maxDy >= minDy) dy.coerceIn(minDy, maxDy) else 0f
    if (boundsW <= 0f && boundsH <= 0f) return spec
    return spec.copy(
        startX = spec.startX + adx, startY = spec.startY + ady,
        endX = spec.endX + adx, endY = spec.endY + ady,
    )
}

/**
 * Draws a vector shape in document pixel coordinates. The gesture is defined by
 * ([startX],[startY]) → ([endX],[endY]); area shapes use that segment as their bounding box,
 * while Line and Arrow connect the two points directly.
 */
fun drawShapeOnCanvas(
    canvas: Canvas,
    startX: Float,
    startY: Float,
    endX: Float,
    endY: Float,
    kind: ShapeKind,
    color: Int,
    filled: Boolean,
    strokeWidth: Float,
    docW: Int,
    docH: Int,
) {
    if (docW <= 0 || docH <= 0) return
    val sx = startX.coerceIn(0f, docW.toFloat())
    val sy = startY.coerceIn(0f, docH.toFloat())
    val ex = endX.coerceIn(0f, docW.toFloat())
    val ey = endY.coerceIn(0f, docH.toFloat())
    val left = min(sx, ex)
    val top = min(sy, ey)
    val right = max(sx, ex)
    val bottom = max(sy, ey)
    val w = right - left
    val h = bottom - top
    val stroke = strokeWidth.coerceAtLeast(1f)
    val outlineOnly = kind == ShapeKind.Line || kind == ShapeKind.Arrow || !filled

    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG).apply {
        this.color = color
        style = if (outlineOnly) Paint.Style.STROKE else Paint.Style.FILL
        this.strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }

    when (kind) {
        ShapeKind.Rectangle -> {
            if (w <= 0f || h <= 0f) return
            canvas.drawRect(left, top, right, bottom, paint)
        }
        ShapeKind.RoundRect -> {
            if (w <= 0f || h <= 0f) return
            val radius = min(w, h) * 0.18f
            canvas.drawRoundRect(RectF(left, top, right, bottom), radius, radius, paint)
        }
        ShapeKind.Ellipse -> {
            if (w <= 0f || h <= 0f) return
            canvas.drawOval(RectF(left, top, right, bottom), paint)
        }
        ShapeKind.Line -> {
            if (hypot((ex - sx).toDouble(), (ey - sy).toDouble()) < 0.5) return
            canvas.drawLine(sx, sy, ex, ey, paint)
        }
        ShapeKind.Arrow -> {
            val length = hypot((ex - sx).toDouble(), (ey - sy).toDouble()).toFloat()
            if (length < 0.5f) return
            canvas.drawLine(sx, sy, ex, ey, paint)
            val angle = kotlin.math.atan2((ey - sy).toDouble(), (ex - sx).toDouble()).toFloat()
            val spread = 0.52f
            val head = min(length * 0.45f, max(stroke * 3.5f, length * 0.18f))
            val a1x = ex - head * cos(angle - spread)
            val a1y = ey - head * sin(angle - spread)
            val a2x = ex - head * cos(angle + spread)
            val a2y = ey - head * sin(angle + spread)
            canvas.drawLine(ex, ey, a1x, a1y, paint)
            canvas.drawLine(ex, ey, a2x, a2y, paint)
        }
        ShapeKind.Triangle -> {
            if (w <= 0f || h <= 0f) return
            val path = Path().apply {
                moveTo((left + right) / 2f, top)
                lineTo(right, bottom)
                lineTo(left, bottom)
                close()
            }
            canvas.drawPath(path, paint)
        }
        ShapeKind.Diamond -> {
            if (w <= 0f || h <= 0f) return
            val path = Path().apply {
                moveTo((left + right) / 2f, top)
                lineTo(right, (top + bottom) / 2f)
                lineTo((left + right) / 2f, bottom)
                lineTo(left, (top + bottom) / 2f)
                close()
            }
            canvas.drawPath(path, paint)
        }
        ShapeKind.Pentagon -> {
            if (w <= 0f || h <= 0f) return
            drawRegularPolygon(canvas, (left + right) / 2f, (top + bottom) / 2f, w / 2f, h / 2f, 5, -90f, paint)
        }
        ShapeKind.Star -> {
            if (w <= 0f || h <= 0f) return
            val cx = (left + right) / 2f
            val cy = (top + bottom) / 2f
            val rx = w / 2f
            val ry = h / 2f
            val path = Path()
            for (i in 0 until 10) {
                val angle = Math.toRadians((-90f + i * 36f).toDouble())
                val factor = if (i % 2 == 0) 1f else 0.42f
                val x = cx + rx * factor * cos(angle).toFloat()
                val y = cy + ry * factor * sin(angle).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, paint)
        }
        ShapeKind.Heart -> {
            if (w <= 0f || h <= 0f) return
            fun px(nx: Float) = left + nx * w
            fun py(ny: Float) = top + ny * h
            val path = Path().apply {
                moveTo(px(0.5f), py(1f))
                cubicTo(px(0.08f), py(0.72f), px(0f), py(0.46f), px(0f), py(0.28f))
                cubicTo(px(0f), py(0.1f), px(0.14f), py(0f), px(0.3f), py(0f))
                cubicTo(px(0.42f), py(0f), px(0.5f), py(0.1f), px(0.5f), py(0.22f))
                cubicTo(px(0.5f), py(0.1f), px(0.58f), py(0f), px(0.7f), py(0f))
                cubicTo(px(0.86f), py(0f), px(1f), py(0.1f), px(1f), py(0.28f))
                cubicTo(px(1f), py(0.46f), px(0.92f), py(0.72f), px(0.5f), py(1f))
                close()
            }
            canvas.drawPath(path, paint)
        }
    }
}

private fun drawRegularPolygon(
    canvas: Canvas,
    cx: Float,
    cy: Float,
    rx: Float,
    ry: Float,
    sides: Int,
    startDeg: Float,
    paint: Paint,
) {
    val path = Path()
    for (i in 0 until sides) {
        val angle = Math.toRadians((startDeg + i * (360f / sides)).toDouble())
        val x = cx + rx * cos(angle).toFloat()
        val y = cy + ry * sin(angle).toFloat()
        if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    canvas.drawPath(path, paint)
}