// CyrilPhoto: stickers as editable objects.
//
// Until 0.9.8 a sticker was stamped into the selected layer the moment it was
// tapped, so it could never be moved, resized or turned afterwards. A sticker
// is now a [StickerSpec] held by its own layer: the layer's bitmap is only a
// rendering of it, and every gesture edits the spec and re-renders once, so a
// sticker stays a sticker - draggable, scalable and rotatable - until it is
// merged down.
package app.concat.editor.ui.image

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * One sticker on the canvas: an emoji when [emoji] is set, a figure otherwise.
 * [cx]/[cy] are the centre in document pixels, [size] its width, [rotation]
 * clockwise degrees about that centre.
 */
data class StickerSpec(
    val emoji: String?,
    val shape: StickerShape?,
    val cx: Float,
    val cy: Float,
    val size: Float,
    val rotation: Float,
    val color: Int,
    /** Mirrored about its own vertical / horizontal axis, like a flipped stamp. */
    val flipH: Boolean = false,
    val flipV: Boolean = false,
) {
    val half: Float get() = size.coerceAtLeast(8f) / 2f

    /** A finger more than this far outside the sticker misses it. */
    fun contains(x: Float, y: Float, slack: Float = 0f): Boolean {
        val local = toLocal(x, y)
        val w = half + slack
        val h = half * (if (emoji != null) 0.72f else 0.86f) + slack
        return abs(local.first) <= w && abs(local.second) <= h
    }

    /** [x],[y] in the sticker's own frame, its centre the origin and turned back. */
    fun toLocal(x: Float, y: Float): Pair<Float, Float> {
        val r = -rotation * Math.PI.toFloat() / 180f
        val dx = x - cx
        val dy = y - cy
        return Pair(dx * cos(r) - dy * sin(r), dx * sin(r) + dy * cos(r))
    }

    /** The four corners of the box the sticker occupies, clockwise from its top left. */
    fun corners(): List<Pair<Float, Float>> {
        val w = half
        val h = half * (if (emoji != null) 0.72f else 0.86f)
        return listOf(-w to -h, w to -h, w to h, -w to h).map { (x, y) -> rotate(x, y) }
    }

    /** Where the turn handle sits: above the box, one and a half boxes up. */
    fun rotateHandle(): Pair<Float, Float> {
        val h = half * (if (emoji != null) 0.72f else 0.86f)
        return rotate(0f, -h - half * 0.55f)
    }

    private fun rotate(x: Float, y: Float): Pair<Float, Float> {
        val r = rotation * Math.PI.toFloat() / 180f
        return Pair(cx + x * cos(r) - y * sin(r), cy + x * sin(r) + y * cos(r))
    }

    /** Moved by [dx],[dy] document pixels. */
    fun moved(dx: Float, dy: Float) = copy(cx = cx + dx, cy = cy + dy)

    /** Scaled by [factor] about its own centre. */
    fun scaled(factor: Float) = copy(size = (size * factor).coerceIn(8f, 8000f))

    /** Turned by [degrees] about its own centre. */
    fun turned(degrees: Float) = copy(rotation = normalizeDegrees(rotation + degrees))

    companion object {
        fun normalizeDegrees(value: Float): Float {
            var v = value % 360f
            if (v > 180f) v -= 360f
            if (v < -180f) v += 360f
            return v
        }
    }
}

/** Paints [spec] into [canvas] in document pixels, turned about its centre. */
fun drawSticker(canvas: Canvas, spec: StickerSpec) {
    val saved = canvas.save()
    canvas.rotate(spec.rotation, spec.cx, spec.cy)
    if (spec.flipH || spec.flipV) {
        canvas.scale(
            if (spec.flipH) -1f else 1f,
            if (spec.flipV) -1f else 1f,
            spec.cx,
            spec.cy,
        )
    }
    val emoji = spec.emoji
    if (emoji != null) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = spec.size
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(emoji, spec.cx, spec.cy + spec.size * 0.35f, paint)
    } else {
        drawStickerShape(canvas, spec.cx, spec.cy, spec.size, spec.shape ?: StickerShape.Circle, spec.color)
    }
    canvas.restoreToCount(saved)
}

/** The figure's geometry, shared by the live preview and the baked bitmap. */
fun drawStickerShape(canvas: Canvas, cx: Float, cy: Float, size: Float, shape: StickerShape, color: Int) {
    val s = size.coerceAtLeast(8f)
    val half = s / 2f
    val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        style = Paint.Style.FILL
    }
    when (shape) {
        StickerShape.Rect -> canvas.drawRect(cx - half, cy - half * 0.72f, cx + half, cy + half * 0.72f, fill)
        StickerShape.RoundRect ->
            canvas.drawRoundRect(RectF(cx - half, cy - half * 0.72f, cx + half, cy + half * 0.72f), s * 0.18f, s * 0.18f, fill)
        StickerShape.Circle -> canvas.drawCircle(cx, cy, half, fill)
        StickerShape.Triangle -> {
            val p = Path().apply {
                moveTo(cx, cy - half)
                lineTo(cx + half, cy + half * 0.85f)
                lineTo(cx - half, cy + half * 0.85f)
                close()
            }
            canvas.drawPath(p, fill)
        }
        StickerShape.Heart -> {
            val p = Path().apply {
                moveTo(cx, cy + half * 0.72f)
                cubicTo(cx - half * 1.5f, cy - half * 0.2f, cx - half * 0.7f, cy - half * 1.3f, cx, cy - half * 0.42f)
                cubicTo(cx + half * 0.7f, cy - half * 1.3f, cx + half * 1.5f, cy - half * 0.2f, cx, cy + half * 0.72f)
                close()
            }
            canvas.drawPath(p, fill)
        }
        StickerShape.Star -> {
            val p = Path()
            val outer = half
            val inner = half * 0.45f
            for (i in 0 until 10) {
                val angle = Math.toRadians((-90 + i * 36).toDouble())
                val r = if (i % 2 == 0) outer else inner
                val px = cx + (r * Math.cos(angle)).toFloat()
                val py = cy + (r * Math.sin(angle)).toFloat()
                if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
            }
            p.close()
            canvas.drawPath(p, fill)
        }
        StickerShape.Arrow -> {
            val stroke = Paint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = (s * 0.14f).coerceAtLeast(4f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            }
            val fromX = cx - half
            val toX = cx + half
            canvas.drawLine(fromX, cy, toX, cy, stroke)
            canvas.drawLine(toX, cy, toX - half * 0.55f, cy - half * 0.5f, stroke)
            canvas.drawLine(toX, cy, toX - half * 0.55f, cy + half * 0.5f, stroke)
        }
        StickerShape.Line -> {
            val stroke = Paint(fill).apply {
                style = Paint.Style.STROKE
                strokeWidth = (s * 0.12f).coerceAtLeast(4f)
                strokeCap = Paint.Cap.ROUND
            }
            canvas.drawLine(cx - half, cy + half * 0.4f, cx + half, cy - half * 0.4f, stroke)
        }
    }
}
