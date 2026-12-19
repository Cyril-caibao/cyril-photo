package app.concat.editor.ui.image

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.InflaterInputStream
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PhotoCraft's measured 3D colour response tables (crates/compose/src/adjust/temperature_tint.rs and
 * vibrance_modern.rs). The reference implementation embeds zlib-compressed delta-coded grids measured
 * from the desktop app, because no closed-form white balance / vibrance reproduces them within a few
 * levels. We load the exact same .bin resources (assets/temperature_tint.bin, vibrance_modern.bin) so
 * Temperature/Tint and the current Vibrance/Saturation method match PhotoCraft bit-for-bit on the
 * measured grid, interpolating between anchors exactly like the Rust code.
 */
object MeasuredColorTables {
    private val TT_ANCHORS = intArrayOf(1, 5, 10, 25, 40, 50, 60, 75, 90, 100)
    private val VIB_POS = intArrayOf(1, 2, 3, 5, 7, 10, 15, 20, 25, 30, 40, 50, 60, 70, 80, 90, 100)
    private val VIB_NEG = intArrayOf(1, 3, 10, 25, 50, 75, 90, 100)
    private const val TABLE_SIZE = 33
    private const val TABLE_LEN = TABLE_SIZE * TABLE_SIZE * TABLE_SIZE * 3

    private fun grid(anchor: Int): Int = if (anchor == 25 || anchor == 50 || anchor == 100) 33 else 17

    private var temperatureTintTables: Array<FloatArray>? = null
    private var vibranceTables: Array<FloatArray>? = null
    @Volatile private var assetsAttempted = false

    val hasTemperatureTint: Boolean get() = temperatureTintTables != null
    val hasModernVibrance: Boolean get() = vibranceTables != null

    private fun inflate(input: InputStream): ByteArray {
        val out = ByteArrayOutputStream()
        InflaterInputStream(input).use { zin ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = zin.read(buf)
                if (n <= 0) break
                out.write(buf, 0, n)
            }
        }
        return out.toByteArray()
    }

    /** Loads both tables from streams (Android assets or test classpath resources). */
    @Synchronized
    fun load(temperatureTint: InputStream?, vibranceModern: InputStream?) {
        if (temperatureTint != null && temperatureTintTables == null) {
            try { temperatureTintTables = decodeTemperatureTint(inflate(temperatureTint)) } catch (_: Throwable) {}
        }
        if (vibranceModern != null && vibranceTables == null) {
            try { vibranceTables = decodeVibrance(inflate(vibranceModern)) } catch (_: Throwable) {}
        }
    }

    /** Called once from the editor controller; a missing asset keeps the closed-form fallback. */
    fun ensureLoadedFromAndroidAssets(loader: (String) -> InputStream?) {
        if (assetsAttempted || (temperatureTintTables != null && vibranceTables != null)) return
        assetsAttempted = true
        load(
            try { loader("temperature_tint.bin") } catch (_: Throwable) { null },
            try { loader("vibrance_modern.bin") } catch (_: Throwable) { null },
        )
    }

    private fun decodeTemperatureTint(raw: ByteArray): Array<FloatArray>? {
        var expected = 0
        for (a in TT_ANCHORS) for (axis in 0..1) for (sign in 0..1) { val g = grid(a); expected += g * g * g * 3 }
        if (raw.size != expected) return null
        val out = ArrayList<FloatArray>(4 * TT_ANCHORS.size)
        var p = 0
        repeat(4) {
            for (a in TT_ANCHORS) {
                val n = grid(a)
                val table = FloatArray(n * n * n * 3)
                var o = 0
                val lineLen = n * 3
                repeat(n * n) {
                    var pr = 0; var pg = 0; var pb = 0
                    repeat(n) {
                        pr = (pr + (raw[p++].toInt() and 0xFF)) and 0xFF
                        pg = (pg + (raw[p++].toInt() and 0xFF)) and 0xFF
                        pb = (pb + (raw[p++].toInt() and 0xFF)) and 0xFF
                        table[o++] = pr / 255f; table[o++] = pg / 255f; table[o++] = pb / 255f
                    }
                }
                out += table
            }
        }
        return out.toTypedArray()
    }

    private fun identityGrid(): ByteArray {
        val out = ByteArray(TABLE_LEN)
        var o = 0
        for (b in 0 until TABLE_SIZE) for (g in 0 until TABLE_SIZE) for (r in 0 until TABLE_SIZE) {
            out[o++] = min(255, r * (256 / (TABLE_SIZE - 1))).toByte()
            out[o++] = min(255, g * (256 / (TABLE_SIZE - 1))).toByte()
            out[o++] = min(255, b * (256 / (TABLE_SIZE - 1))).toByte()
        }
        return out
    }

    private fun decodeVibrance(raw: ByteArray): Array<FloatArray>? {
        val runs = intArrayOf(VIB_POS.size, VIB_NEG.size, VIB_POS.size, VIB_NEG.size)
        val count = runs.sum()
        if (raw.size != count * TABLE_LEN) return null
        val out = ArrayList<FloatArray>(count)
        var p = 0
        for (run in 0 until 4) {
            var bytes = identityGrid()
            repeat(runs[run]) {
                // Each table is stored as its per-row, along-red delta from the previous table.
                var lineStart = 0
                while (lineStart < TABLE_LEN) {
                    var pr = 0; var pg = 0; var pb = 0
                    var i = lineStart
                    val lineEnd = lineStart + TABLE_SIZE * 3
                    while (i < lineEnd) {
                        pr = (pr + (raw[p++].toInt() and 0xFF)) and 0xFF
                        pg = (pg + (raw[p++].toInt() and 0xFF)) and 0xFF
                        pb = (pb + (raw[p++].toInt() and 0xFF)) and 0xFF
                        bytes[i] = ((bytes[i].toInt() and 0xFF) + pr).toByte()
                        bytes[i + 1] = ((bytes[i + 1].toInt() and 0xFF) + pg).toByte()
                        bytes[i + 2] = ((bytes[i + 2].toInt() and 0xFF) + pb).toByte()
                        i += 3
                    }
                    lineStart = lineEnd
                }
                val table = FloatArray(TABLE_LEN) { (bytes[it].toInt() and 0xFF) / 255f }
                out += table
            }
        }
        return out.toTypedArray()
    }

    /** Rust on_grid: the measured grids step 256/(n-1) levels with a shorter final step to 255. */
    private fun onGrid(v: Float, n: Int): Float {
        val step = (256 / (n - 1)).toFloat()
        val last = (n - 2) * step
        val x = v.coerceIn(0f, 1f) * 255f
        val pos = if (x <= last) x / step else (n - 2) + (x - last) / (255f - last)
        return pos / (n - 1)
    }

    /** Tetrahedral interpolation over .cube-ordered data (same as PhotoCraft lut3d_sample tetra=true). */
    private fun sample(table: FloatArray, n: Int, c: FloatArray): FloatArray {
        val r = c[0].coerceIn(0f, 1f) * (n - 1)
        val g = c[1].coerceIn(0f, 1f) * (n - 1)
        val b = c[2].coerceIn(0f, 1f) * (n - 1)
        val r0 = min(floor(r).toInt(), n - 2).coerceAtLeast(0)
        val g0 = min(floor(g).toInt(), n - 2).coerceAtLeast(0)
        val b0 = min(floor(b).toInt(), n - 2).coerceAtLeast(0)
        val fr = (r - r0).coerceIn(0f, 1f)
        val fg = (g - g0).coerceIn(0f, 1f)
        val fb = (b - b0).coerceIn(0f, 1f)
        fun c(ri: Int, gi: Int, bi: Int, ch: Int): Float = table[((bi * n + gi) * n + ri) * 3 + ch]
        val out = FloatArray(3)
        for (ch in 0..2) {
            val c000 = c(r0, g0, b0, ch)
            val c111 = c(r0 + 1, g0 + 1, b0 + 1, ch)
            out[ch] = if (fr >= fg) {
                if (fg >= fb) {
                    val c100 = c(r0 + 1, g0, b0, ch); val c110 = c(r0 + 1, g0 + 1, b0, ch)
                    (1f - fr) * c000 + (fr - fg) * c100 + (fg - fb) * c110 + fb * c111
                } else if (fr >= fb) {
                    val c100 = c(r0 + 1, g0, b0, ch); val c101 = c(r0 + 1, g0, b0 + 1, ch)
                    (1f - fr) * c000 + (fr - fb) * c100 + (fb - fg) * c101 + fg * c111
                } else {
                    val c001 = c(r0, g0, b0 + 1, ch); val c101 = c(r0 + 1, g0, b0 + 1, ch)
                    (1f - fb) * c000 + (fb - fr) * c001 + (fr - fg) * c101 + fg * c111
                }
            } else {
                if (fr >= fb) {
                    val c010 = c(r0, g0 + 1, b0, ch); val c110 = c(r0 + 1, g0 + 1, b0, ch)
                    (1f - fg) * c000 + (fg - fr) * c010 + (fr - fb) * c110 + fb * c111
                } else if (fg >= fb) {
                    val c010 = c(r0, g0 + 1, b0, ch); val c011 = c(r0, g0 + 1, b0 + 1, ch)
                    (1f - fg) * c000 + (fg - fb) * c010 + (fb - fr) * c011 + fr * c111
                } else {
                    val c001 = c(r0, g0, b0 + 1, ch); val c011 = c(r0, g0 + 1, b0 + 1, ch)
                    (1f - fb) * c000 + (fb - fg) * c001 + (fg - fr) * c011 + fr * c111
                }
            }
        }
        return out
    }

    private fun stage(tables: Array<FloatArray>, anchors: IntArray, grids: IntArray, axis: Int, value: Float, c: FloatArray): FloatArray {
        val m = kotlin.math.abs(value).coerceAtMost(100f)
        if (m.isNaN() || m == 0f) return c
        val first = (axis * 2 + if (value < 0f) 1 else 0) * anchors.size
        fun response(i: Int): FloatArray {
            val g = grids[i]
            val table = tables.getOrNull(first + i) ?: return c
            return sample(table, g, floatArrayOf(onGrid(c[0], g), onGrid(c[1], g), onGrid(c[2], g)))
        }
        var hi = anchors.indexOfFirst { it.toFloat() >= m }
        if (hi < 0) hi = anchors.size - 1
        val loValue: Float
        val lower: FloatArray
        if (hi > 0) { loValue = anchors[hi - 1].toFloat(); lower = response(hi - 1) } else { loValue = 0f; lower = c }
        val upper = response(hi)
        val w = (m - loValue) / (anchors[hi].toFloat() - loValue)
        return FloatArray(3) { lower[it] + (upper[it] - lower[it]) * w }
    }

    /** Temperature then Tint, each -100..100, or null if the measured table is unavailable/zero. */
    fun temperatureTint(c: FloatArray, temperature: Float, tint: Float): FloatArray? {
        val tables = temperatureTintTables ?: return null
        if (temperature == 0f && tint == 0f) return c
        val grids = IntArray(TT_ANCHORS.size) { grid(TT_ANCHORS[it]) }
        val warmed = stage(tables, TT_ANCHORS, grids, 0, temperature, c)
        return stage(tables, TT_ANCHORS, grids, 1, tint, warmed)
    }

    private fun measuredStage(tables: Array<FloatArray>, offset: Int, anchors: IntArray, value: Float, c: FloatArray): FloatArray {
        val m = kotlin.math.abs(value).coerceAtMost(100f)
        if (m.isNaN() || m == 0f) return c
        fun response(i: Int): FloatArray {
            val table = tables.getOrNull(offset + i) ?: return c
            val g = TABLE_SIZE
            return sample(table, g, floatArrayOf(onGrid(c[0], g), onGrid(c[1], g), onGrid(c[2], g)))
        }
        var hi = anchors.indexOfFirst { it.toFloat() >= m }
        if (hi < 0) hi = anchors.size - 1
        val loValue: Float
        val lower: FloatArray
        if (hi > 0) { loValue = anchors[hi - 1].toFloat(); lower = response(hi - 1) } else { loValue = 0f; lower = c }
        val upper = response(hi)
        val w = (m - loValue) / (anchors[hi].toFloat() - loValue)
        return FloatArray(3) { lower[it] + (upper[it] - lower[it]) * w }
    }

    /** Modern single-slider Vibrance or Saturation (exactly one non-zero), or null if unavailable. */
    fun modernVibrance(c: FloatArray, vibrance: Float, saturation: Float): FloatArray? {
        val tables = vibranceTables ?: return null
        if ((vibrance != 0f) == (saturation != 0f)) return null
        var out = c
        if (vibrance != 0f) {
            val neg = vibrance < 0f
            out = measuredStage(tables, if (neg) 17 else 0, if (neg) VIB_NEG else VIB_POS, vibrance, out)
        }
        if (saturation != 0f) {
            val neg = saturation < 0f
            // File order: Vibrance + (17), Vibrance − (8), Saturation + (17), Saturation − (8).
            out = measuredStage(tables, if (neg) 42 else 25, if (neg) VIB_NEG else VIB_POS, saturation, out)
        }
        return out
    }
}
