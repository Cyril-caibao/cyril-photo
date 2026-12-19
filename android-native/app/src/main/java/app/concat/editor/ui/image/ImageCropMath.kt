// SPDX-License-Identifier: AGPL-3.0-or-later
// Pure crop hit-testing and rectangle-resize math shared by the image editor
// canvas and its unit tests.

package app.concat.editor.ui.image

import androidx.compose.ui.geometry.Offset
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

internal enum class CropHandle { TopLeft, TopRight, BottomLeft, BottomRight, Left, Right, Top, Bottom, Move }

/**
 * Resolves which crop control is under [pos] (viewport pixels).
 *
 * Hit zones are intentionally generous:
 *  - corners: a circle of [cornerRadius] around each corner (checked first);
 *  - edges: the full edge segment, with an inside/outside band of [edgeBand];
 *  - otherwise anywhere inside the crop rectangle moves it.
 */
internal fun cropHit(
    rect: NormRect,
    pos: Offset,
    panX: Float,
    panY: Float,
    scale: Float,
    docW: Int,
    docH: Int,
    cornerRadius: Float,
    edgeBand: Float,
): CropHandle? {
    val l = panX + rect.left * docW * scale
    val t = panY + rect.top * docH * scale
    val r = panX + rect.right * docW * scale
    val b = panY + rect.bottom * docH * scale

    val corners = listOf(
        Triple(CropHandle.TopLeft, l, t),
        Triple(CropHandle.TopRight, r, t),
        Triple(CropHandle.BottomLeft, l, b),
        Triple(CropHandle.BottomRight, r, b),
    )
    var bestCorner: CropHandle? = null
    var bestCornerDist = Float.MAX_VALUE
    val cornerRadius2 = cornerRadius * cornerRadius
    for ((mode, cx, cy) in corners) {
        val dx = cx - pos.x
        val dy = cy - pos.y
        val d2 = dx * dx + dy * dy
        if (d2 <= cornerRadius2 && d2 < bestCornerDist) {
            bestCorner = mode
            bestCornerDist = d2
        }
    }
    if (bestCorner != null) return bestCorner

    var bestEdge: CropHandle? = null
    var bestEdgeDist = Float.MAX_VALUE
    fun consider(mode: CropHandle, dist: Float, withinSegment: Boolean) {
        if (withinSegment && dist <= edgeBand && dist < bestEdgeDist) {
            bestEdge = mode
            bestEdgeDist = dist
        }
    }
    consider(CropHandle.Top, abs(pos.y - t), pos.x in l..r)
    consider(CropHandle.Bottom, abs(pos.y - b), pos.x in l..r)
    consider(CropHandle.Left, abs(pos.x - l), pos.y in t..b)
    consider(CropHandle.Right, abs(pos.x - r), pos.y in t..b)
    if (bestEdge != null) return bestEdge

    return if (pos.x in l..r && pos.y in t..b) CropHandle.Move else null
}

internal fun moveCropRect(rect: NormRect, handle: CropHandle, dx: Float, dy: Float, ratio: Float?, w: Float, h: Float): NormRect {
    val minSize = 0.04f
    var l = rect.left; var t = rect.top; var r = rect.right; var b = rect.bottom
    if (handle == CropHandle.Move) {
        val cw = rect.width
        val ch = rect.height
        l = (rect.left + dx).coerceIn(0f, 1f - cw)
        t = (rect.top + dy).coerceIn(0f, 1f - ch)
        return NormRect(l, t, l + cw, t + ch)
    }
    if (ratio == null) {
        when (handle) {
            CropHandle.TopLeft -> { l = (l + dx).coerceIn(0f, r - minSize); t = (t + dy).coerceIn(0f, b - minSize) }
            CropHandle.TopRight -> { r = (r + dx).coerceIn(l + minSize, 1f); t = (t + dy).coerceIn(0f, b - minSize) }
            CropHandle.BottomLeft -> { l = (l + dx).coerceIn(0f, r - minSize); b = (b + dy).coerceIn(t + minSize, 1f) }
            CropHandle.BottomRight -> { r = (r + dx).coerceIn(l + minSize, 1f); b = (b + dy).coerceIn(t + minSize, 1f) }
            CropHandle.Left -> l = (l + dx).coerceIn(0f, r - minSize)
            CropHandle.Right -> r = (r + dx).coerceIn(l + minSize, 1f)
            CropHandle.Top -> t = (t + dy).coerceIn(0f, b - minSize)
            CropHandle.Bottom -> b = (b + dy).coerceIn(t + minSize, 1f)
            CropHandle.Move -> {}
        }
        return NormRect(l, t, r, b)
    }
    // Ratio-locked resize: (cw * w) / (ch * h) = ratio  =>  ch = cw * aspect
    val aspect = w / (h * ratio)
    val maxW = min(1f, 1f / aspect)
    val maxH = maxW * aspect
    val minW = max(minSize, minSize / aspect).coerceAtMost(maxW)
    val minH = minW * aspect
    when (handle) {
        CropHandle.TopLeft, CropHandle.TopRight, CropHandle.BottomLeft, CropHandle.BottomRight -> {
            val anchorRight = handle == CropHandle.TopLeft || handle == CropHandle.BottomLeft
            val anchorBottom = handle == CropHandle.TopLeft || handle == CropHandle.TopRight
            var newW: Float
            var newH: Float
            if (abs(dx) >= abs(dy)) {
                val rawW = if (anchorRight) (r - l) - dx else (r - l) + dx
                newW = rawW.coerceIn(minW, maxW)
                newH = newW * aspect
            } else {
                val rawH = if (anchorBottom) (b - t) - dy else (b - t) + dy
                newH = rawH.coerceIn(minH, maxH)
                newW = newH / aspect
            }
            if (anchorRight) l = r - newW else r = l + newW
            if (anchorBottom) t = b - newH else b = t + newH
        }
        CropHandle.Left, CropHandle.Right -> {
            val rawW = if (handle == CropHandle.Right) (r - l) + dx else (r - l) - dx
            val newW = rawW.coerceIn(minW, maxW)
            val newH = newW * aspect
            val cy = (t + b) / 2f
            if (handle == CropHandle.Right) r = l + newW else l = r - newW
            t = (cy - newH / 2f).coerceIn(0f, 1f - newH)
            b = t + newH
        }
        CropHandle.Top, CropHandle.Bottom -> {
            val rawH = if (handle == CropHandle.Bottom) (b - t) + dy else (b - t) - dy
            val newH = rawH.coerceIn(minH, maxH)
            val newW = newH / aspect
            val cx = (l + r) / 2f
            if (handle == CropHandle.Bottom) b = t + newH else t = b - newH
            l = (cx - newW / 2f).coerceIn(0f, 1f - newW)
            r = l + newW
        }
        CropHandle.Move -> {}
    }
    return NormRect(l.coerceIn(0f, 1f), t.coerceIn(0f, 1f), r.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
}