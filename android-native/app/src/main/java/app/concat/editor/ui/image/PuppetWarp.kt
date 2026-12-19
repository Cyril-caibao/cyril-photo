package app.concat.editor.ui.image

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * PhotoCraft-style Puppet Warp ("操控变形"): a regular triangular mesh over the layer is
 * deformed as-rigidly-as-possible (ARAP, Liu et al. 2008) against movable pins, then rasterized
 * with inverse-affine triangle mapping and bilinear sampling. Ported from
 * photocraft crates/algo/src/puppet.rs (pins, Rigid/Normal/Distort modes, density presets).
 */
enum class PuppetMode { Rigid, Normal, Distort }
enum class PuppetDensity(val cells: Int) { Fewer(10), Normal(16), More(24) }

/** One pin: [srcX]/[srcY] is where it was placed, [dstX]/[dstY] where it has been dragged. */
data class PuppetPin(
    val srcX: Float,
    val srcY: Float,
    val dstX: Float,
    val dstY: Float,
) {
    val isMoved: Boolean get() = abs(dstX - srcX) > 0.001f || abs(dstY - srcY) > 0.001f
}

private data class Tri(val a: Int, val b: Int, val c: Int, val w0: Double, val w1: Double, val w2: Double)

private data class PinBind(
    val v0: Int, val v1: Int, val v2: Int,
    val b0: Double, val b1: Double, val b2: Double,
)

private data class GridMesh(
    val cols: Int,
    val rows: Int,
    val x: DoubleArray,
    val y: DoubleArray,
    val tris: List<Tri>,
) {
    val n: Int get() = x.size
}

private fun cotAt(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double {
    val ux = bx - ax; val uy = by - ay
    val vx = cx - ax; val vy = cy - ay
    val cross = abs(ux * vy - uy * vx)
    if (cross < 1e-12) return 0.0
    return (ux * vx + uy * vy) / cross
}

private fun buildGridMesh(w: Int, h: Int, density: PuppetDensity): GridMesh {
    val cells = density.cells
    val aspect = w.toDouble() / max(1, h)
    val cols = if (aspect >= 1.0) cells else max(2, (cells * aspect).roundToInt())
    val rows = if (aspect >= 1.0) max(2, (cells / aspect).roundToInt()) else cells
    val n = (cols + 1) * (rows + 1)
    val xs = DoubleArray(n); val ys = DoubleArray(n)
    for (r in 0..rows) for (c in 0..cols) {
        val i = r * (cols + 1) + c
        xs[i] = c.toDouble() * w / cols
        ys[i] = r.toDouble() * h / rows
    }
    val tris = ArrayList<Tri>(cols * rows * 2)
    fun tri(a: Int, b: Int, c: Int): Tri {
        val w0 = max(0.01, 0.5 * cotAt(xs[a], ys[a], xs[b], ys[b], xs[c], ys[c]))
        val w1 = max(0.01, 0.5 * cotAt(xs[b], ys[b], xs[c], ys[c], xs[a], ys[a]))
        val w2 = max(0.01, 0.5 * cotAt(xs[c], ys[c], xs[a], ys[a], xs[b], ys[b]))
        return Tri(a, b, c, w0, w1, w2)
    }
    for (r in 0 until rows) for (c in 0 until cols) {
        val i00 = r * (cols + 1) + c
        val i10 = i00 + 1
        val i01 = i00 + (cols + 1)
        val i11 = i01 + 1
        tris.add(tri(i00, i10, i11))
        tris.add(tri(i00, i11, i01))
    }
    return GridMesh(cols, rows, xs, ys, tris)
}

private fun bindPin(mesh: GridMesh, px: Double, py: Double): PinBind {
    for (t in mesh.tris) {
        val ax = mesh.x[t.a]; val ay = mesh.y[t.a]
        val v0x = mesh.x[t.b] - ax; val v0y = mesh.y[t.b] - ay
        val v1x = mesh.x[t.c] - ax; val v1y = mesh.y[t.c] - ay
        val den = v0x * v1y - v1x * v0y
        if (abs(den) < 1e-12) continue
        val v2x = px - ax; val v2y = py - ay
        val u = (v2x * v1y - v1x * v2y) / den
        val v = (v0x * v2y - v2x * v0y) / den
        val wA = 1.0 - u - v
        if (wA >= -1e-6 && u >= -1e-6 && v >= -1e-6) {
            return PinBind(t.a, t.b, t.c, wA.coerceAtLeast(0.0), u.coerceAtLeast(0.0), v.coerceAtLeast(0.0))
        }
    }
    var best = 0; var bestD = Double.MAX_VALUE
    for (i in 0 until mesh.n) {
        val d = (mesh.x[i] - px) * (mesh.x[i] - px) + (mesh.y[i] - py) * (mesh.y[i] - py)
        if (d < bestD) { bestD = d; best = i }
    }
    return PinBind(best, best, best, 1.0, 0.0, 0.0)
}

private fun solveSparse(
    rowPtr: IntArray,
    colIdx: IntArray,
    values: DoubleArray,
    diag: DoubleArray,
    n: Int,
    b: DoubleArray,
    x: DoubleArray,
    maxIter: Int = 120,
) {
    fun mul(v: DoubleArray, out: DoubleArray) {
        for (r in 0 until n) {
            var s = 0.0
            for (p in rowPtr[r] until rowPtr[r + 1]) s += values[p] * v[colIdx[p]]
            out[r] = s
        }
    }
    val ax = DoubleArray(n); val r = DoubleArray(n); val z = DoubleArray(n); val p = DoubleArray(n)
    mul(x, ax)
    var bNorm = 0.0
    for (i in 0 until n) { r[i] = b[i] - ax[i]; bNorm += b[i] * b[i] }
    val tol = 1e-10 * max(1.0, sqrt(bNorm))
    var rz = 0.0
    for (i in 0 until n) { z[i] = r[i] / diag[i]; p[i] = z[i]; rz += r[i] * z[i] }
    for (iter in 0 until maxIter) {
        if (sqrt(r.fold(0.0) { a, v -> a + v * v }) < tol) break
        mul(p, ax)
        var denom = 0.0
        for (i in 0 until n) denom += p[i] * ax[i]
        if (abs(denom) < 1e-18) break
        val alpha = rz / denom
        for (i in 0 until n) { x[i] += alpha * p[i]; r[i] -= alpha * ax[i] }
        var newRz = 0.0
        for (i in 0 until n) { z[i] = r[i] / diag[i]; newRz += r[i] * z[i] }
        if (abs(newRz) < 1e-20) break
        val beta = newRz / rz
        for (i in 0 until n) p[i] = z[i] + beta * p[i]
        rz = newRz
    }
}

/** Solves the deformed vertex positions for a document of [w]×[h] with [pins]. */
private fun solvePuppetMesh(
    w: Int, h: Int, pins: List<PuppetPin>, mode: PuppetMode, density: PuppetDensity, iterations: Int = 14,
): Pair<GridMesh, DoubleArray>? {
    if (pins.isEmpty() || w < 2 || h < 2) return null
    val mesh = buildGridMesh(w, h, density)
    val n = mesh.n
    val dense = DoubleArray(n * n)
    var diagSum = 0.0
    fun add(a: Int, b: Int, v: Double) { dense[a * n + b] += v }
    for (t in mesh.tris) {
        val tIdx = intArrayOf(t.a, t.b, t.c)
        val wts = doubleArrayOf(t.w0, t.w1, t.w2)
        for (k in 0 until 3) {
            val i = tIdx[(k + 1) % 3]; val j = tIdx[(k + 2) % 3]; val wk = wts[k]
            add(i, i, wk); add(j, j, wk); add(i, j, -wk); add(j, i, -wk)
            diagSum += 2.0 * wk
        }
    }
    val pinWeight = 1e4 * max(1.0, diagSum / max(1, n))
    val binds = pins.map { p ->
        bindPin(mesh, p.srcX.toDouble().coerceIn(0.0, w.toDouble()), p.srcY.toDouble().coerceIn(0.0, h.toDouble()))
    }
    for (b in binds) {
        val idx = intArrayOf(b.v0, b.v1, b.v2)
        val bary = doubleArrayOf(b.b0, b.b1, b.b2)
        for (a in 0 until 3) for (c in 0 until 3) add(idx[a], idx[c], pinWeight * bary[a] * bary[c])
    }
    // Compact CSR.
    val rp = IntArray(n + 1)
    var nnz = 0
    for (r in 0 until n) {
        for (c in 0 until n) if (abs(dense[r * n + c]) > 1e-14) nnz++
        rp[r + 1] = nnz
    }
    val ci = IntArray(nnz); val va = DoubleArray(nnz)
    var ptr = 0
    for (r in 0 until n) for (c in 0 until n) {
        val v = dense[r * n + c]
        if (abs(v) > 1e-14) { ci[ptr] = c; va[ptr] = v; ptr++ }
    }
    val diag = DoubleArray(n) { i -> dense[i * n + i].coerceAtLeast(1e-9) }

    val vx = mesh.x.copyOf(); val vy = mesh.y.copyOf()
    val bx = DoubleArray(n); val by = DoubleArray(n)
    val r00 = DoubleArray(mesh.tris.size) { 1.0 }
    val r01 = DoubleArray(mesh.tris.size) { 0.0 }
    val r10 = DoubleArray(mesh.tris.size) { 0.0 }
    val r11 = DoubleArray(mesh.tris.size) { 1.0 }
    val tmpX = DoubleArray(n); val tmpY = DoubleArray(n)

    fun globalStep() {
        java.util.Arrays.fill(bx, 0.0); java.util.Arrays.fill(by, 0.0)
        for ((ti, t) in mesh.tris.withIndex()) {
            val indices = intArrayOf(t.a, t.b, t.c)
            val wts = doubleArrayOf(t.w0, t.w1, t.w2)
            for (k in 0 until 3) {
                val i = indices[(k + 1) % 3]; val j = indices[(k + 2) % 3]; val wk = wts[k]
                val ex = mesh.x[i] - mesh.x[j]; val ey = mesh.y[i] - mesh.y[j]
                val rex = r00[ti] * ex + r01[ti] * ey
                val rey = r10[ti] * ex + r11[ti] * ey
                bx[i] += wk * rex; by[i] += wk * rey
                bx[j] -= wk * rex; by[j] -= wk * rey
            }
        }
        for ((pi, b) in binds.withIndex()) {
            val idx = intArrayOf(b.v0, b.v1, b.v2)
            val bary = doubleArrayOf(b.b0, b.b1, b.b2)
            val dx = pins[pi].dstX.toDouble(); val dy = pins[pi].dstY.toDouble()
            for (k in 0 until 3) {
                bx[idx[k]] += pinWeight * bary[k] * dx
                by[idx[k]] += pinWeight * bary[k] * dy
            }
        }
        vx.copyInto(tmpX); vy.copyInto(tmpY)
        solveSparse(rp, ci, va, diag, n, bx, tmpX, maxIter = 160)
        solveSparse(rp, ci, va, diag, n, by, tmpY, maxIter = 160)
        tmpX.copyInto(vx); tmpY.copyInto(vy)
    }

    fun localStep() {
        for ((ti, t) in mesh.tris.withIndex()) {
            val indices = intArrayOf(t.a, t.b, t.c)
            val wts = doubleArrayOf(t.w0, t.w1, t.w2)
            var s0 = 0.0; var s1 = 0.0; var s2 = 0.0; var s3 = 0.0; var norm = 0.0
            for (k in 0 until 3) {
                val i = indices[(k + 1) % 3]; val j = indices[(k + 2) % 3]; val wk = wts[k]
                val dx = vx[i] - vx[j]; val dy = vy[i] - vy[j]
                val ex = mesh.x[i] - mesh.x[j]; val ey = mesh.y[i] - mesh.y[j]
                s0 += wk * dx * ex; s1 += wk * dx * ey
                s2 += wk * dy * ex; s3 += wk * dy * ey
                norm += wk * (ex * ex + ey * ey)
            }
            val c = s0 + s3; val sn = s2 - s1
            val theta = atan2(sn, c)
            val magnitude = hypot(c, sn)
            val scale = when (mode) {
                PuppetMode.Rigid -> 1.0
                PuppetMode.Normal -> sqrt(magnitude / max(1e-12, norm))
                PuppetMode.Distort -> magnitude / max(1e-12, norm)
            }.let { if (it.isFinite() && it > 0.0) it else 1.0 }
            val sth = sin(theta); val cth = cos(theta)
            r00[ti] = scale * cth; r01[ti] = -scale * sth
            r10[ti] = scale * sth; r11[ti] = scale * cth
        }
    }

    // Harmonic initialisation (R = I), then alternating local / global ARAP rounds.
    globalStep()
    val rounds = iterations.coerceIn(2, 30)
    repeat(rounds) {
        localStep()
        globalStep()
    }
    val out = DoubleArray(n * 2)
    for (i in 0 until n) { out[i * 2] = vx[i]; out[i * 2 + 1] = vy[i] }
    return mesh to out
}

private fun bilinearSample(px: IntArray, w: Int, h: Int, sx: Double, sy: Double): Int {
    val fx = sx - 0.5; val fy = sy - 0.5
    val x0 = floor(fx).toInt(); val y0 = floor(fy).toInt()
    val tx = fx - x0; val ty = fy - y0
    fun sampleAt(x: Int, y: Int): Int = if (x in 0 until w && y in 0 until h) px[y * w + x] else 0
    val c00 = sampleAt(x0, y0); val c10 = sampleAt(x0 + 1, y0)
    val c01 = sampleAt(x0, y0 + 1); val c11 = sampleAt(x0 + 1, y0 + 1)
    val w00 = (1 - tx) * (1 - ty); val w10 = tx * (1 - ty); val w01 = (1 - tx) * ty; val w11 = tx * ty
    fun premul(c: Int, ch: Int): Double = when (ch) {
        0 -> (c shr 16 and 0xFF) * (c ushr 24) / 255.0
        1 -> (c shr 8 and 0xFF) * (c ushr 24) / 255.0
        2 -> (c and 0xFF) * (c ushr 24) / 255.0
        else -> (c ushr 24).toDouble()
    }
    val a = premul(c00, 3) * w00 + premul(c10, 3) * w10 + premul(c01, 3) * w01 + premul(c11, 3) * w11
    if (a <= 0.5) return 0
    val r = premul(c00, 0) * w00 + premul(c10, 0) * w10 + premul(c01, 0) * w01 + premul(c11, 0) * w11
    val g = premul(c00, 1) * w00 + premul(c10, 1) * w10 + premul(c01, 1) * w01 + premul(c11, 1) * w11
    val b = premul(c00, 2) * w00 + premul(c10, 2) * w10 + premul(c01, 2) * w01 + premul(c11, 2) * w11
    val oa = a.roundToInt().coerceIn(0, 255)
    val or = (r * 255.0 / a).roundToInt().coerceIn(0, 255)
    val og = (g * 255.0 / a).roundToInt().coerceIn(0, 255)
    val ob = (b * 255.0 / a).roundToInt().coerceIn(0, 255)
    return (oa shl 24) or (or shl 16) or (og shl 8) or ob
}

/**
 * Warps [src] with the given pins. Returns a new ARGB_8888 bitmap with the same dimensions,
 * or a copy of [src] when no pin actually moved (identity).
 */
fun warpPuppetBitmap(
    src: Bitmap,
    pins: List<PuppetPin>,
    mode: PuppetMode = PuppetMode.Normal,
    density: PuppetDensity = PuppetDensity.Normal,
    iterations: Int = 14,
): Bitmap {
    val w = src.width; val h = src.height
    if (pins.isEmpty() || pins.none { it.isMoved } || w < 2 || h < 2) return src.copy(Bitmap.Config.ARGB_8888, true)
    val solved = solvePuppetMesh(w, h, pins, mode, density, iterations) ?: return src.copy(Bitmap.Config.ARGB_8888, true)
    val mesh = solved.first
    val dst = solved.second
    val srcPixels = IntArray(w * h)
    src.getPixels(srcPixels, 0, w, 0, 0, w, h)
    val out = IntArray(w * h)
    for (t in mesh.tris) {
        val sv = intArrayOf(t.a, t.b, t.c)
        val sxA = mesh.x[sv[0]]; val syA = mesh.y[sv[0]]
        val sxB = mesh.x[sv[1]]; val syB = mesh.y[sv[1]]
        val sxC = mesh.x[sv[2]]; val syC = mesh.y[sv[2]]
        val ax = dst[sv[0] * 2]; val ay = dst[sv[0] * 2 + 1]
        val bx = dst[sv[1] * 2]; val by = dst[sv[1] * 2 + 1]
        val cx = dst[sv[2] * 2]; val cy = dst[sv[2] * 2 + 1]
        val den = (bx - ax) * (cy - ay) - (cx - ax) * (by - ay)
        if (abs(den) < 1e-9) continue
        val minX = max(0, floor(min(ax, min(bx, cx))).toInt())
        val maxX = min(w - 1, ceil(max(ax, max(bx, cx))).toInt())
        val minY = max(0, floor(min(ay, min(by, cy))).toInt())
        val maxY = min(h - 1, ceil(max(ay, max(by, cy))).toInt())
        if (maxX < minX || maxY < minY) continue
        for (py in minY..maxY) {
            val pyc = py + 0.5
            for (px in minX..maxX) {
                val pxc = px + 0.5
                val v2x = pxc - ax; val v2y = pyc - ay
                val u = ((v2x * (cy - ay) - (cx - ax) * v2y) / den)
                val v = (((bx - ax) * v2y - v2x * (by - ay)) / den)
                val wA = 1.0 - u - v
                if (wA < -1e-5 || u < -1e-5 || v < -1e-5) continue
                val ssx = wA * sxA + u * sxB + v * sxC
                val ssy = wA * syA + u * syB + v * syC
                out[py * w + px] = bilinearSample(srcPixels, w, h, ssx, ssy)
            }
        }
    }
    val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    result.setPixels(out, 0, w, 0, 0, w, h)
    return result
}