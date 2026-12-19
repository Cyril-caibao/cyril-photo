package app.concat.editor.ui.image

import android.graphics.Bitmap
import com.traneptora.jxlatte.JXLDecoder
import com.traneptora.jxlatte.JXLOptions
import com.traneptora.jxlatte.color.ColorFlags
import com.traneptora.jxlatte.color.ColorManagement
import com.traneptora.jxlatte.util.ImageBuffer
import java.io.ByteArrayInputStream

/**
 * Pure-Java JPEG XL decoding via the vendored JXLatte decoder (MIT, see
 * com/traneptora/jxlatte/LICENSE.txt). JXL codestreams and ISO BMFF containers are both handled by
 * JXLatte; colour transforms are resolved to sRGB D65 and the decoded buffers are written straight
 * into an ARGB_8888 Bitmap.
 */
object JxlSupport {
    fun looksLikeJxl(bytes: ByteArray): Boolean {
        if (bytes.size < 2) return false
        // Bare codestream: FF 0A
        if ((bytes[0].toInt() and 0xFF) == 0xFF && (bytes[1].toInt() and 0xFF) == 0x0A) return true
        // ISO BMFF signature box: 00 00 00 0C 'JXL ' 0D 0A 87 0A
        return bytes.size >= 12 && bytes[0].toInt() == 0 && bytes[1].toInt() == 0 &&
            bytes[2].toInt() == 0 && bytes[3].toInt() == 0x0C &&
            bytes[4] == 'J'.code.toByte() && bytes[5] == 'X'.code.toByte() && bytes[6] == 'L'.code.toByte()
    }

    /** Native libjxl decoder/encoder (jxl-coder), available on Android devices. */
    private fun decodeNative(bytes: ByteArray): Bitmap? = try {
        com.awxkee.jxlcoder.JxlCoder.decode(bytes)
    } catch (_: Throwable) { null }

    fun encode(bitmap: Bitmap, quality: Int = 90, lossless: Boolean = false): ByteArray? = try {
        val opt = if (lossless) com.awxkee.jxlcoder.JxlCompressionOption.LOSSLESS
        else com.awxkee.jxlcoder.JxlCompressionOption.LOSSY
        com.awxkee.jxlcoder.JxlCoder.encode(bitmap, com.awxkee.jxlcoder.JxlChannelsConfiguration.RGBA, opt, com.awxkee.jxlcoder.JxlEffort.THUNDER, quality.coerceIn(1, 100), com.awxkee.jxlcoder.JxlDecodingSpeed.FAST)
    } catch (_: Throwable) { null }

    /**
     * Pure-Java decode via JXLatte, converting the decoded float/int buffers straight into an
     * ARGB_8888 Bitmap. Colour is transformed to sRGB D65 the same way JXLatte's PNGWriter does,
     * but no PNG round-trip is involved, so it is both faster and independent of BitmapFactory.
     */
    private fun decodeJxLatte(bytes: ByteArray): Bitmap? {
        try {
            ByteArrayInputStream(bytes).use { input ->
                JXLDecoder(input, JXLOptions()).use { decoder ->
                    var image = decoder.decode() ?: return null
                    if (!image.hasICCProfile()) {
                        image = image.transform(
                            ColorManagement.PRI_SRGB,
                            ColorManagement.WP_D65,
                            ColorFlags.TF_SRGB,
                            JXLOptions.PEAK_DETECT_AUTO,
                        )
                    }
                    val w = image.width
                    val h = image.height
                    if (w <= 0 || h <= 0) return null
                    val gray = image.colorEncoding == ColorFlags.CE_GRAY
                    val alphaIndex = image.alphaIndex
                    val colourChannels = if (gray) 1 else 3
                    val total = colourChannels + if (alphaIndex >= 0) 1 else 0
                    val buffers = image.getBuffer(false)
                    val out = arrayOfNulls<ImageBuffer>(total)
                    for (c in 0 until colourChannels) out[c] = ImageBuffer(buffers[c])
                    if (alphaIndex >= 0) out[colourChannels] = ImageBuffer(buffers[colourChannels + alphaIndex])
                    if (image.isAlphaPremultiplied) {
                        val a = out[colourChannels]!!
                        if (!a.isInt) a.castToFloat(image.getTaggedBitDepth(colourChannels + alphaIndex))
                        val ab = a.getFloatBuffer()
                        for (c in 0 until colourChannels) {
                            val b = out[c]!!
                            if (!b.isInt) b.castToFloat(image.getTaggedBitDepth(c))
                            val cb = b.getFloatBuffer()
                            for (y in 0 until h) for (x in 0 until w) {
                                val av = ab[y][x]
                                if (av > 1e-4f) cb[y][x] = (cb[y][x] / av).coerceIn(0f, 1f)
                            }
                        }
                    }
                    for (c in 0 until total) {
                        val b = out[c]!!
                        // Int buffers at a deeper bit depth (10/12/16-bit) must be rescaled to 8-bit.
                        val tagged = image.getTaggedBitDepth(if (c < colourChannels) c else c + alphaIndex)
                        if (b.isInt && tagged != 8) b.castToFloat(tagged)
                        if (!b.isInt) b.castToIntWithMax(255)
                        b.clamp(255)
                    }
                    val rBuf = out[0]!!.getIntBuffer()
                    val gBuf = if (gray) rBuf else out[1]!!.getIntBuffer()
                    val bBuf = if (gray) rBuf else out[2]!!.getIntBuffer()
                    val aBuf = if (alphaIndex >= 0) out[colourChannels]!!.getIntBuffer() else null
                    val pixels = IntArray(w * h)
                    for (y in 0 until h) {
                        val row = y * w
                        for (x in 0 until w) {
                            val a = aBuf?.get(y)?.get(x) ?: 255
                            pixels[row + x] = (a shl 24) or (rBuf[y][x] shl 16) or (gBuf[y][x] shl 8) or bBuf[y][x]
                        }
                    }
                    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
                }
            }
        } catch (t: Throwable) {
            lastError = t.toString()
            return null
        }
    }

    /** Last pure-Java decode failure, for diagnostics and unit tests. */
    @Volatile var lastError: String? = null

    fun decode(bytes: ByteArray): Bitmap? {
        if (!looksLikeJxl(bytes)) return null
        decodeNative(bytes)?.let { return it }
        return decodeJxLatte(bytes)
    }
}
