package app.concat.editor.ui.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.segmentation.Segmentation
import com.google.mlkit.vision.segmentation.Segmenter
import com.google.mlkit.vision.segmentation.selfie.SelfieSegmenterOptions
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit

/**
 * On-device ML Kit capabilities replacing the old "neural features missing" boundary:
 * OCR (Chinese + Latin bundled model), QR / barcode decoding, and ML Kit subject segmentation
 * for AI background removal. All calls block on a worker dispatcher (call from Dispatchers.IO).
 */
object MlKitTools {
    fun recognizeText(bitmap: Bitmap): String {
        val recognizer = TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
        try {
            val image = InputImage.fromBitmap(bitmap, 0)
            val result = Tasks.await(recognizer.process(image), 45, TimeUnit.SECONDS)
            val text = result.text.trim()
            if (text.isNotEmpty()) return text
            // Fall back to the Latin recognizer for pure-English documents.
            val latin = TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
            try {
                val res2 = Tasks.await(latin.process(image), 45, TimeUnit.SECONDS)
                return res2.text.trim().ifEmpty { "—" }
            } finally { latin.close() }
        } finally { try { recognizer.close() } catch (_: Throwable) {} }
    }

    fun scanQr(bitmap: Bitmap): List<String> {
        val opts = BarcodeScannerOptions.Builder()
            .setBarcodeFormats(
                Barcode.FORMAT_QR_CODE, Barcode.FORMAT_AZTEC, Barcode.FORMAT_DATA_MATRIX,
                Barcode.FORMAT_PDF417, Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8,
                Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E, Barcode.FORMAT_CODE_128,
                Barcode.FORMAT_CODE_39, Barcode.FORMAT_CODE_93, Barcode.FORMAT_ITF, Barcode.FORMAT_CODABAR,
            ).build()
        val scanner = BarcodeScanning.getClient(opts)
        try {
            val found = Tasks.await(scanner.process(InputImage.fromBitmap(bitmap, 0)), 45, TimeUnit.SECONDS)
            return found.map { b ->
                val kind = when (b.format) {
                    Barcode.FORMAT_QR_CODE -> "QR"
                    Barcode.FORMAT_AZTEC -> "Aztec"
                    Barcode.FORMAT_DATA_MATRIX -> "DataMatrix"
                    Barcode.FORMAT_PDF417 -> "PDF417"
                    Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8 -> "EAN"
                    Barcode.FORMAT_UPC_A, Barcode.FORMAT_UPC_E -> "UPC"
                    else -> "Barcode"
                }
                val value = b.rawValue ?: b.displayValue ?: b.url ?: ""
                "$kind: $value"
            }
        } finally { try { scanner.close() } catch (_: Throwable) {} }
    }

    /**
     * ML Kit Selfie Segmentation: returns the subject with transparent background. Confidences are
     * float values in [0,1] per pixel; alpha is feathered slightly around the 0.5 contour.
     */
    fun segmentSubject(bitmap: Bitmap): Bitmap? {
        val opts = SelfieSegmenterOptions.Builder()
            .setDetectorMode(SelfieSegmenterOptions.SINGLE_IMAGE_MODE)
            .build()
        val segmenter: Segmenter = Segmentation.getClient(opts)
        try {
            val mask = Tasks.await(segmenter.process(InputImage.fromBitmap(bitmap, 0)), 60, TimeUnit.SECONDS)
            val mw = mask.width; val mh = mask.height
            val buf: ByteBuffer = mask.buffer
            buf.rewind()
            val conf = FloatArray(mw * mh)
            for (i in conf.indices) conf[i] = if (buf.remaining() >= 4) buf.float else 0f
            val w = bitmap.width; val h = bitmap.height
            val src = IntArray(w * h); bitmap.getPixels(src, 0, w, 0, 0, w, h)
            val out = IntArray(w * h)
            for (y in 0 until h) {
                val my = (y * mh / h).coerceIn(0, mh - 1)
                for (x in 0 until w) {
                    val mx = (x * mw / w).coerceIn(0, mw - 1)
                    var c = conf[my * mw + mx]
                    // Soft alpha ramp: 0 below 0.35, 1 above 0.65.
                    c = ((c - 0.35f) / 0.30f).coerceIn(0f, 1f)
                    val p = src[y * w + x]
                    val a = (Color.alpha(p) * c).toInt().coerceIn(0, 255)
                    out[y * w + x] = (a shl 24) or (p and 0x00FFFFFF)
                }
            }
            val res = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            res.setPixels(out, 0, w, 0, 0, w, h)
            return res
        } finally { try { segmenter.close() } catch (_: Throwable) {} }
    }
}
