package app.concat.editor.ui.image

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.R
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.roundToInt

enum class ToolboxTool(val icon: ImageVector, val multi: Boolean = false, val needsInput: Boolean = false) {
    ResizePercent(ConcatIcons.Fit),
    ResizeLimits(ConcatIcons.Maximize),
    CropRatio(ConcatIcons.Maximize),
    FormatConvert(ConcatIcons.Export),
    CompressionLab(ConcatIcons.Meter),
    WeightResize(ConcatIcons.Meter),
    Filters(ConcatIcons.Wand),
    Watermark(ConcatIcons.TextMark),
    Palette(ConcatIcons.Sparkle),
    Ascii(ConcatIcons.TextMark),
    Base64Encode(ConcatIcons.Copy),
    Base64Decode(ConcatIcons.Import, needsInput = true),
    Stitch(ConcatIcons.Rows, multi = true),
    Panorama(ConcatIcons.Image, multi = true),
    Collage(ConcatIcons.Slot, multi = true),
    Blend(ConcatIcons.Rows, multi = true),
    Split(ConcatIcons.Split),
    ImageCutter(ConcatIcons.Split),
    Tile(ConcatIcons.Rows),
    DocumentScan(ConcatIcons.Search),
    Pixelate(ConcatIcons.Shapes),
    Noise(ConcatIcons.Sparkle),
    Gradient(ConcatIcons.Image),
    Fractal(ConcatIcons.Sparkle),
    MeshGradient(ConcatIcons.Shapes),
    Texture(ConcatIcons.Filter),
    Pdf(ConcatIcons.Book),
    Checksums(ConcatIcons.Check),
    Metadata(ConcatIcons.Info),
    Frame(ConcatIcons.Maximize),
    Batch(ConcatIcons.Rows, multi = true),
    Duplicates(ConcatIcons.Search, multi = true),
    Gif(ConcatIcons.Film, multi = true),
    PdfImport(ConcatIcons.Book),
    Compare(ConcatIcons.Search, multi = true),
    Cipher(ConcatIcons.Check),
    Photomosaic(ConcatIcons.Shapes, multi = true),
    Geometry(ConcatIcons.Maximize),
    ColorInfo(ConcatIcons.Info),
    IconPack(ConcatIcons.Fit),
    Cutout(ConcatIcons.Wand),
    Ocr(ConcatIcons.TextMark),
    QrScan(ConcatIcons.Search),
    AiSegment(ConcatIcons.Sparkle),
    Tiff(ConcatIcons.Export),
    Jxl(ConcatIcons.Export),
    Apng(ConcatIcons.Film, multi = true),
    SvgTrace(ConcatIcons.Wand),
    PdfMulti(ConcatIcons.Book, multi = true),
    ColorSpace(ConcatIcons.Shapes),
    BatchRename(ConcatIcons.Rows, multi = true),
    PdfSplit(ConcatIcons.Book),
    PdfCompress(ConcatIcons.Book),
}

private fun toolboxTitleKey(t: ToolboxTool): Int = when (t) {
    ToolboxTool.ResizePercent -> R.string.toolbox_tool_resizePercent
    ToolboxTool.ResizeLimits -> R.string.toolbox_tool_resizeLimits
    ToolboxTool.CropRatio -> R.string.toolbox_tool_cropRatio
    ToolboxTool.FormatConvert -> R.string.toolbox_tool_formatConvert
    ToolboxTool.CompressionLab -> R.string.toolbox_tool_compressionLab
    ToolboxTool.WeightResize -> R.string.toolbox_tool_weightResize
    ToolboxTool.Filters -> R.string.toolbox_tool_filters
    ToolboxTool.Watermark -> R.string.toolbox_tool_watermark
    ToolboxTool.Palette -> R.string.toolbox_tool_palette
    ToolboxTool.Ascii -> R.string.toolbox_tool_ascii
    ToolboxTool.Base64Encode -> R.string.toolbox_tool_base64Encode
    ToolboxTool.Base64Decode -> R.string.toolbox_tool_base64Decode
    ToolboxTool.Stitch -> R.string.toolbox_tool_stitch
    ToolboxTool.Panorama -> R.string.toolbox_tool_panorama
    ToolboxTool.Collage -> R.string.toolbox_tool_collage
    ToolboxTool.Blend -> R.string.toolbox_tool_blend
    ToolboxTool.Split -> R.string.toolbox_tool_split
    ToolboxTool.ImageCutter -> R.string.toolbox_tool_imageCutter
    ToolboxTool.Tile -> R.string.toolbox_tool_tile
    ToolboxTool.DocumentScan -> R.string.toolbox_tool_documentScan
    ToolboxTool.Pixelate -> R.string.toolbox_tool_pixelate
    ToolboxTool.Noise -> R.string.toolbox_tool_noise
    ToolboxTool.Gradient -> R.string.toolbox_tool_gradient
    ToolboxTool.Fractal -> R.string.toolbox_tool_fractal
    ToolboxTool.MeshGradient -> R.string.toolbox_tool_meshGradient
    ToolboxTool.Texture -> R.string.toolbox_tool_texture
    ToolboxTool.Pdf -> R.string.toolbox_tool_pdf
    ToolboxTool.Checksums -> R.string.toolbox_tool_checksums
    ToolboxTool.Metadata -> R.string.toolbox_tool_metadata
    ToolboxTool.Frame -> R.string.toolbox_tool_frame
    ToolboxTool.Batch -> R.string.toolbox_tool_batch
    ToolboxTool.Duplicates -> R.string.toolbox_tool_duplicates
    ToolboxTool.Gif -> R.string.toolbox_tool_gif
    ToolboxTool.PdfImport -> R.string.toolbox_tool_pdfImport
    ToolboxTool.Compare -> R.string.toolbox_tool_compare
    ToolboxTool.Cipher -> R.string.toolbox_tool_cipher
    ToolboxTool.Photomosaic -> R.string.toolbox_tool_photomosaic
    ToolboxTool.Geometry -> R.string.toolbox_tool_geometry
    ToolboxTool.ColorInfo -> R.string.toolbox_tool_colorInfo
    ToolboxTool.IconPack -> R.string.toolbox_tool_iconPack
    ToolboxTool.Cutout -> R.string.toolbox_tool_cutout
    ToolboxTool.Ocr -> R.string.toolbox_tool_ocr
    ToolboxTool.QrScan -> R.string.toolbox_tool_qrScan
    ToolboxTool.AiSegment -> R.string.toolbox_tool_aiSegment
    ToolboxTool.Tiff -> R.string.toolbox_tool_tiff
    ToolboxTool.Jxl -> R.string.toolbox_tool_jxl
    ToolboxTool.Apng -> R.string.toolbox_tool_apng
    ToolboxTool.SvgTrace -> R.string.toolbox_tool_svgTrace
    ToolboxTool.PdfMulti -> R.string.toolbox_tool_pdfMulti
    ToolboxTool.ColorSpace -> R.string.toolbox_tool_colorSpace
    ToolboxTool.BatchRename -> R.string.toolbox_tool_batchRename
    ToolboxTool.PdfSplit -> R.string.toolbox_tool_pdfSplit
    ToolboxTool.PdfCompress -> R.string.toolbox_tool_pdfCompress
}

private fun toolboxDescKey(t: ToolboxTool): Int = when (t) {
    ToolboxTool.ResizePercent -> R.string.toolbox_toolDesc_resizePercent
    ToolboxTool.ResizeLimits -> R.string.toolbox_toolDesc_resizeLimits
    ToolboxTool.CropRatio -> R.string.toolbox_toolDesc_cropRatio
    ToolboxTool.FormatConvert -> R.string.toolbox_toolDesc_formatConvert
    ToolboxTool.CompressionLab -> R.string.toolbox_toolDesc_compressionLab
    ToolboxTool.WeightResize -> R.string.toolbox_toolDesc_weightResize
    ToolboxTool.Filters -> R.string.toolbox_toolDesc_filters
    ToolboxTool.Watermark -> R.string.toolbox_toolDesc_watermark
    ToolboxTool.Palette -> R.string.toolbox_toolDesc_palette
    ToolboxTool.Ascii -> R.string.toolbox_toolDesc_ascii
    ToolboxTool.Base64Encode -> R.string.toolbox_toolDesc_base64Encode
    ToolboxTool.Base64Decode -> R.string.toolbox_toolDesc_base64Decode
    ToolboxTool.Stitch -> R.string.toolbox_toolDesc_stitch
    ToolboxTool.Panorama -> R.string.toolbox_toolDesc_panorama
    ToolboxTool.Collage -> R.string.toolbox_toolDesc_collage
    ToolboxTool.Blend -> R.string.toolbox_toolDesc_blend
    ToolboxTool.Split -> R.string.toolbox_toolDesc_split
    ToolboxTool.ImageCutter -> R.string.toolbox_toolDesc_imageCutter
    ToolboxTool.Tile -> R.string.toolbox_toolDesc_tile
    ToolboxTool.DocumentScan -> R.string.toolbox_toolDesc_documentScan
    ToolboxTool.Pixelate -> R.string.toolbox_toolDesc_pixelate
    ToolboxTool.Noise -> R.string.toolbox_toolDesc_noise
    ToolboxTool.Gradient -> R.string.toolbox_toolDesc_gradient
    ToolboxTool.Fractal -> R.string.toolbox_toolDesc_fractal
    ToolboxTool.MeshGradient -> R.string.toolbox_toolDesc_meshGradient
    ToolboxTool.Texture -> R.string.toolbox_toolDesc_texture
    ToolboxTool.Pdf -> R.string.toolbox_toolDesc_pdf
    ToolboxTool.Checksums -> R.string.toolbox_toolDesc_checksums
    ToolboxTool.Metadata -> R.string.toolbox_toolDesc_metadata
    ToolboxTool.Frame -> R.string.toolbox_toolDesc_frame
    ToolboxTool.Batch -> R.string.toolbox_toolDesc_batch
    ToolboxTool.Duplicates -> R.string.toolbox_toolDesc_duplicates
    ToolboxTool.Gif -> R.string.toolbox_toolDesc_gif
    ToolboxTool.PdfImport -> R.string.toolbox_toolDesc_pdfImport
    ToolboxTool.Compare -> R.string.toolbox_toolDesc_compare
    ToolboxTool.Cipher -> R.string.toolbox_toolDesc_cipher
    ToolboxTool.Photomosaic -> R.string.toolbox_toolDesc_photomosaic
    ToolboxTool.Geometry -> R.string.toolbox_toolDesc_geometry
    ToolboxTool.ColorInfo -> R.string.toolbox_toolDesc_colorInfo
    ToolboxTool.IconPack -> R.string.toolbox_toolDesc_iconPack
    ToolboxTool.Cutout -> R.string.toolbox_toolDesc_cutout
    ToolboxTool.Ocr -> R.string.toolbox_toolDesc_ocr
    ToolboxTool.QrScan -> R.string.toolbox_toolDesc_qrScan
    ToolboxTool.AiSegment -> R.string.toolbox_toolDesc_aiSegment
    ToolboxTool.Tiff -> R.string.toolbox_toolDesc_tiff
    ToolboxTool.Jxl -> R.string.toolbox_toolDesc_jxl
    ToolboxTool.Apng -> R.string.toolbox_toolDesc_apng
    ToolboxTool.SvgTrace -> R.string.toolbox_toolDesc_svgTrace
    ToolboxTool.PdfMulti -> R.string.toolbox_toolDesc_pdfMulti
    ToolboxTool.ColorSpace -> R.string.toolbox_toolDesc_colorSpace
    ToolboxTool.BatchRename -> R.string.toolbox_toolDesc_batchRename
    ToolboxTool.PdfSplit -> R.string.toolbox_toolDesc_pdfSplit
    ToolboxTool.PdfCompress -> R.string.toolbox_toolDesc_pdfCompress
}

private fun lookLabelKey(l: ToolboxLook): Int = when (l) {
    ToolboxLook.Original -> R.string.toolbox_look_original
    ToolboxLook.Grayscale -> R.string.toolbox_look_grayscale
    ToolboxLook.Sepia -> R.string.toolbox_look_sepia
    ToolboxLook.Invert -> R.string.toolbox_look_invert
    ToolboxLook.HighContrast -> R.string.toolbox_look_highContrast
    ToolboxLook.Warm -> R.string.toolbox_look_warm
    ToolboxLook.Cool -> R.string.toolbox_look_cool
    ToolboxLook.Vivid -> R.string.toolbox_look_vivid
    ToolboxLook.Vignette -> R.string.toolbox_look_vignette
    ToolboxLook.Posterize -> R.string.toolbox_look_posterize
    ToolboxLook.Threshold -> R.string.toolbox_look_threshold
    ToolboxLook.Solarize -> R.string.toolbox_look_solarize
    ToolboxLook.Vintage -> R.string.toolbox_look_vintage
}

private fun positionLabelKey(p: WatermarkPosition): Int = when (p) {
    WatermarkPosition.TopLeft -> R.string.toolbox_pos_topLeft
    WatermarkPosition.TopCenter -> R.string.toolbox_pos_topCenter
    WatermarkPosition.TopRight -> R.string.toolbox_pos_topRight
    WatermarkPosition.Center -> R.string.toolbox_pos_center
    WatermarkPosition.BottomLeft -> R.string.toolbox_pos_bottomLeft
    WatermarkPosition.BottomCenter -> R.string.toolbox_pos_bottomCenter
    WatermarkPosition.BottomRight -> R.string.toolbox_pos_bottomRight
    WatermarkPosition.Tiled -> R.string.toolbox_pos_tiled
}

private fun blendLabelKey(b: ToolboxBlend): Int = when (b) {
    ToolboxBlend.Average -> R.string.toolbox_blend_average
    ToolboxBlend.Lighten -> R.string.toolbox_blend_lighten
    ToolboxBlend.Darken -> R.string.toolbox_blend_darken
    ToolboxBlend.Screen -> R.string.toolbox_blend_screen
    ToolboxBlend.Difference -> R.string.toolbox_blend_difference
}

private fun scanLabelKey(s: ScanMode): Int = when (s) {
    ScanMode.ColorEnhance -> R.string.toolbox_scan_color
    ScanMode.Grayscale -> R.string.toolbox_scan_grayscale
    ScanMode.BlackWhite -> R.string.toolbox_scan_bw
}

private fun textureLabelKey(t: TextureKind): Int = when (t) {
    TextureKind.Marble -> R.string.toolbox_texture_marble
    TextureKind.Wood -> R.string.toolbox_texture_wood
    TextureKind.Clouds -> R.string.toolbox_texture_clouds
}

private val SWATCHES = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFFCBF53F.toInt(), 0xFFFF453A.toInt(),
    0xFFFF9F0A.toInt(), 0xFFFFD60A.toInt(), 0xFF30D158.toInt(), 0xFF64D2FF.toInt(),
    0xFF0A84FF.toInt(), 0xFFBF5AF2.toInt(),
)

private data class Rendered(
    val result: Bitmap? = null,
    val slices: List<Bitmap> = emptyList(),
    val palette: List<Int> = emptyList(),
    val text: String = "",
    val info: String = "",
    val bytes: ByteArray? = null,
    val caption: String = "",
)

private fun decodeUriBitmap(context: Context, uri: Uri): Bitmap? {
    return try {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val bmp = decodeAnyImageBytes(bytes, 2400) ?: return null
        copyBitmap(bmp)
    } catch (_: Throwable) {
        null
    }
}

internal fun frameBitmap(src: Bitmap, borderPx: Int, bg: Int): Bitmap {
    val pad = max(12, (max(src.width, src.height) * 0.07f).roundToInt())
    val out = Bitmap.createBitmap(src.width + pad * 2, src.height + pad * 2, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(out)
    canvas.drawColor(bg)
    val dst = android.graphics.RectF(pad.toFloat(), pad.toFloat(), (pad + src.width).toFloat(), (pad + src.height).toFloat())
    val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG or android.graphics.Paint.ANTI_ALIAS_FLAG)
    val clip = android.graphics.Path()
    clip.addRoundRect(dst, pad * 0.10f, pad * 0.10f, android.graphics.Path.Direction.CW)
    canvas.save()
    canvas.clipPath(clip)
    canvas.drawBitmap(src, null, dst, paint)
    canvas.restore()
    if (borderPx > 0) {
        val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            color = 0x33111111
            strokeWidth = borderPx.toFloat()
        }
        canvas.drawRoundRect(dst, pad * 0.10f, pad * 0.10f, stroke)
    }
    return out
}

@Composable
private fun ToolboxSwatches(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SWATCHES.forEach { c ->
            Box(
                Modifier.size(28.dp).clip(CircleShape)
                    .background(Color(c))
                    .border(if (selected == c) 2.dp else 1.dp, if (selected == c) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

@Composable
private fun ToolboxField(value: String, onChange: (String) -> Unit, placeholder: String, singleLine: Boolean = true) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.launchField)
            .padding(horizontal = Spacing.md, vertical = 10.dp),
    ) {
        if (value.isEmpty()) Text(placeholder, style = ConcatType.body, color = ConcatColors.fgDim)
        BasicTextField(
            value = value,
            onValueChange = onChange,
            singleLine = singleLine,
            textStyle = ConcatType.body.copy(color = ConcatColors.fg),
            cursorBrush = SolidColor(ConcatColors.accent),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ParamLabel(text: String) {
    Text(text, style = ConcatType.label, color = ConcatColors.fgMuted, modifier = Modifier.padding(top = 4.dp))
}

@Composable
private fun ChipStrip(options: List<Pair<String, () -> Unit>>, selectedIndex: Int) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEachIndexed { i, (label, action) ->
            ChoiceChip(text = label, selected = i == selectedIndex, onClick = action)
        }
    }
}

/**
 * Standalone Image Toolbox hub: a single input image (or several for stitch/collage/blend)
 * and a live native preview with parameters for every utility.
 */
@Composable
fun ImageToolboxScreen(
    onBack: () -> Unit,
    initialBitmap: Bitmap? = null,
    onApply: ((Bitmap) -> Unit)? = null,
    onReplace: ((Bitmap) -> Unit)? = null,
    initialTool: ToolboxTool? = null,
) {
    val context = LocalContextCompat()
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onBack)

    var tool by remember { mutableStateOf(initialTool ?: ToolboxTool.ResizePercent) }
    var images by remember { mutableStateOf<List<Bitmap>>(if (initialBitmap != null) listOf(initialBitmap) else emptyList()) }
    var originName by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }

    var percent by remember { mutableStateOf(75f) }
    var maxSide by remember { mutableStateOf(1280f) }
    var cropRatio by remember { mutableStateOf(CropRatio.Square) }
    var format by remember { mutableStateOf(ExportFormat.Png) }
    var quality by remember { mutableStateOf(85f) }
    var look by remember { mutableStateOf(ToolboxLook.Grayscale) }
    var watermarkText by remember { mutableStateOf("CyrilPhoto") }
    var watermarkSize by remember { mutableStateOf(42f) }
    var watermarkOpacity by remember { mutableStateOf(0.72f) }
    var watermarkPos by remember { mutableStateOf(WatermarkPosition.BottomRight) }
    var watermarkColor by remember { mutableStateOf(0xFFFFFFFF.toInt()) }
    var paletteCount by remember { mutableStateOf(8f) }
    var asciiCols by remember { mutableStateOf(72f) }
    var asciiInvert by remember { mutableStateOf(false) }
    var vertical by remember { mutableStateOf(true) }
    var stitchAlign by remember { mutableStateOf(0) }
    var collageTemplate by remember { mutableStateOf(CollageTemplate.Grid) }
    var spacing by remember { mutableStateOf(12f) }
    var cropCell by remember { mutableStateOf(360f) }
    var cols by remember { mutableStateOf(2f) }
    var blend by remember { mutableStateOf(ToolboxBlend.Average) }
    var splitRows by remember { mutableStateOf(2f) }
    var splitCols by remember { mutableStateOf(2f) }
    var tileCols by remember { mutableStateOf(2f) }
    var tileRows by remember { mutableStateOf(2f) }
    var scanMode by remember { mutableStateOf(ScanMode.ColorEnhance) }
    var threshold by remember { mutableStateOf(150f) }
    var blockSize by remember { mutableStateOf(16f) }
    var noiseIntensity by remember { mutableStateOf(0.55f) }
    var noiseMono by remember { mutableStateOf(false) }
    var gradAngle by remember { mutableStateOf(45f) }
    var gradRadial by remember { mutableStateOf(false) }
    var gradA by remember { mutableStateOf(0xFF0A84FF.toInt()) }
    var gradB by remember { mutableStateOf(0xFFFF453A.toInt()) }
    var iterations by remember { mutableStateOf(90f) }
    var paletteShift by remember { mutableStateOf(20f) }
    var julia by remember { mutableStateOf(false) }
    var textureKind by remember { mutableStateOf(TextureKind.Marble) }
    var frameBorder by remember { mutableStateOf(0f) }
    var frameBg by remember { mutableStateOf(0xFFFFFFFF.toInt()) }
    var base64Input by remember { mutableStateOf("") }
    var gifDelay by remember { mutableStateOf(180f) }
    var pdfUri by remember { mutableStateOf<Uri?>(null) }
    var pdfPages by remember { mutableStateOf(0) }
    var pdfPageIndex by remember { mutableStateOf(0) }
    var cipherKey by remember { mutableStateOf("") }
    var mosaicCols by remember { mutableStateOf(28f) }
    var geoRotate by remember { mutableStateOf(0) }
    var geoFlipH by remember { mutableStateOf(false) }
    var geoFlipV by remember { mutableStateOf(false) }
    var cutoutTol by remember { mutableStateOf(56f) }
    var cutoutFeather by remember { mutableStateOf(2f) }
    var weightKb by remember { mutableStateOf(300f) }
    var cutVStart by remember { mutableStateOf(0f) }
    var cutVEnd by remember { mutableStateOf(0f) }
    var cutHStart by remember { mutableStateOf(0f) }
    var cutHEnd by remember { mutableStateOf(0f) }
    var cutInverseV by remember { mutableStateOf(false) }
    var cutInverseH by remember { mutableStateOf(false) }
    var svgColors by remember { mutableStateOf(12f) }
    var batchPrefix by remember { mutableStateOf("CyrilPhoto") }
    var batchStart by remember { mutableStateOf(1f) }
    val isPdfTool = tool == ToolboxTool.PdfImport || tool == ToolboxTool.PdfSplit || tool == ToolboxTool.PdfCompress

    var rendered by remember { mutableStateOf(Rendered()) }
    var busy by remember { mutableStateOf(false) }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            loading = true
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeUriBitmap(context, uri) }
                loading = false
                if (bmp != null) {
                    if (tool.multi && images.isNotEmpty()) images = images + bmp else images = listOf(bmp)
                    originName = uri.lastPathSegment ?: ""
                } else {
                    Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    fun pickNew() = picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            pdfUri = uri
            pdfPageIndex = 0
            pdfPages = 0
            loading = true
            scope.launch {
                val count = withContext(Dispatchers.IO) { pdfPageCount(context, uri) }
                loading = false
                pdfPages = count
                if (count <= 0) Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }
    fun pickPdf() = pdfPicker.launch(arrayOf("application/pdf"))

    val paramKey = listOf<Any?>(
        tool, originName, percent, maxSide, cropRatio, format, quality, look, watermarkText, watermarkSize,
        watermarkOpacity, watermarkPos, watermarkColor, paletteCount, asciiCols, asciiInvert, vertical,
        spacing, cropCell, cols, blend, splitRows, splitCols, tileCols, tileRows, scanMode, threshold,
        blockSize, noiseIntensity, noiseMono, gradAngle, gradRadial, gradA, gradB, iterations,
        paletteShift, julia, textureKind, frameBorder, frameBg, base64Input,
        gifDelay, pdfUri, pdfPages, pdfPageIndex, cipherKey, mosaicCols,
        geoRotate, geoFlipH, geoFlipV, cutoutTol, cutoutFeather,
        weightKb, cutVStart, cutVEnd, cutHStart, cutHEnd, cutInverseV, cutInverseH,
        svgColors, batchPrefix, batchStart,
    )

    LaunchedEffect(tool, images, paramKey) {
        if (isPdfTool) {
            val uri = pdfUri
            if (uri == null) {
                rendered = Rendered()
                busy = false
                return@LaunchedEffect
            }
            busy = true
            delay(60)
            rendered = if (tool == ToolboxTool.PdfImport) {
                Rendered(result = withContext(Dispatchers.IO) { renderPdfPage(context, uri, pdfPageIndex) })
            } else {
                val pages = withContext(Dispatchers.IO) { renderAllPdfPages(context, uri, 1600) }
                if (tool == ToolboxTool.PdfSplit) {
                    Rendered(result = pages.firstOrNull(), slices = pages, caption = context.getString(R.string.toolbox_pdfSplitReady, pages.size))
                } else {
                    val bytes = if (pages.isEmpty()) null else withContext(Dispatchers.Default) { PdfWriter.encode(pages, quality.toInt().coerceIn(30, 95)) }
                    Rendered(result = pages.firstOrNull(), bytes = bytes, slices = pages, caption = if (bytes != null) context.getString(R.string.toolbox_pdfCompressResult, pages.size, bytes.size / 1024) else "")
                }
            }
            busy = false
            return@LaunchedEffect
        }
        val src = images.firstOrNull()
        val minNeeded = if (tool in setOf(ToolboxTool.Stitch, ToolboxTool.Panorama, ToolboxTool.Collage, ToolboxTool.Blend, ToolboxTool.Duplicates, ToolboxTool.Compare, ToolboxTool.Photomosaic, ToolboxTool.Apng, ToolboxTool.PdfMulti)) 2 else 1
        if ((src == null && tool != ToolboxTool.Base64Decode) || (tool.multi && images.size < minNeeded)) {
            rendered = Rendered()
            busy = false
            return@LaunchedEffect
        }
        busy = true
        delay(110)
        val snapshot = images
        val out = withContext(Dispatchers.Default) {
          try {
            when (tool) {
                ToolboxTool.ResizePercent -> Rendered(result = resizeBitmapByPercent(src!!, percent))
                ToolboxTool.ResizeLimits -> Rendered(result = fitBitmapWithin(src!!, maxSide.toInt()))
                ToolboxTool.CropRatio -> Rendered(result = cropCenterBitmap(src!!, cropRatio.ratio))
                ToolboxTool.FormatConvert, ToolboxTool.CompressionLab, ToolboxTool.Metadata, ToolboxTool.Pdf ->
                    Rendered(result = copyBitmap(src!!))
                ToolboxTool.WeightResize -> {
                    val targetBytes = (weightKb * 1024f).roundToInt().coerceAtLeast(1024)
                    val bytes = compressBitmapToTargetBytes(src!!, targetBytes)
                    val bmp = bytes?.let { decodeImageBytes(it) }
                    val caption = if (bytes != null && bmp != null) {
                        context.getString(R.string.toolbox_weightResult, weightKb.roundToInt(), bytes.size / 1024, bmp.width, bmp.height)
                    } else ""
                    Rendered(result = bmp, bytes = bytes, caption = caption)
                }
                ToolboxTool.ImageCutter -> Rendered(
                    result = cutAndMergeBitmap(src!!, cutVStart, cutVEnd, cutHStart, cutHEnd, cutInverseV, cutInverseH),
                )
                ToolboxTool.Filters -> Rendered(result = applyToolboxLook(src!!, look))
                ToolboxTool.Watermark -> Rendered(
                    result = watermarkBitmap(
                        src!!, watermarkText,
                        watermarkSize / 100f * max(src.width, src.height),
                        watermarkOpacity, watermarkColor, watermarkPos,
                    ),
                )
                ToolboxTool.Palette -> {
                    val p = extractPalette(src!!, paletteCount.toInt())
                    Rendered(result = paletteStripBitmap(p), palette = p)
                }
                ToolboxTool.Ascii -> Rendered(text = asciiArtString(src!!, asciiCols.toInt(), asciiInvert))
                ToolboxTool.Base64Encode -> Rendered(text = imageToBase64(src!!, format, quality.toInt()))
                ToolboxTool.Base64Decode -> {
                    val bmp = base64ToBitmap(base64Input)
                    Rendered(result = bmp, text = if (bmp == null && base64Input.isNotBlank()) "INVALID" else "")
                }
                ToolboxTool.Stitch -> Rendered(
                    result = stitchBitmaps(
                        snapshot, vertical, spacing.toInt(), 0xFF161619.toInt(), stitchAlign,
                    ),
                )
                ToolboxTool.Panorama -> Rendered(
                    result = panoramaStitchBitmaps(snapshot, vertical, spacing.toInt(), 0xFF161619.toInt()),
                )
                ToolboxTool.Collage -> Rendered(
                    result = collageTemplateBitmap(snapshot, collageTemplate, cols.toInt(), cropCell.toInt(), spacing.toInt(), 0xFF161619.toInt()),
                )
                ToolboxTool.Blend -> Rendered(result = blendBitmaps(snapshot, blend))
                ToolboxTool.Split -> {
                    val parts = splitBitmap(src!!, splitRows.toInt(), splitCols.toInt())
                    Rendered(result = parts.firstOrNull(), slices = parts)
                }
                ToolboxTool.Tile -> Rendered(result = tilePatternBitmap(src!!, tileCols.toInt(), tileRows.toInt()))
                ToolboxTool.DocumentScan -> Rendered(result = documentScanBitmap(src!!, scanMode, threshold.toInt()))
                ToolboxTool.Pixelate -> Rendered(result = pixelateBitmap(src!!, blockSize.toInt()))
                ToolboxTool.Noise -> Rendered(
                    result = noiseBitmap(
                        minOf(src!!.width, 720).coerceAtLeast(64),
                        (minOf(src.width, 720) * src.height / src.width).coerceIn(64, 720),
                        noiseIntensity, noiseMono, seed = 7,
                    ),
                )
                ToolboxTool.Gradient -> Rendered(
                    result = gradientBitmap(
                        minOf(src!!.width, 720).coerceAtLeast(64),
                        (minOf(src.width, 720) * src.height / src.width).coerceIn(64, 720),
                        gradA, gradB, gradAngle, gradRadial,
                    ),
                )
                ToolboxTool.Fractal -> Rendered(
                    result = fractalBitmap(
                        minOf(src!!.width.coerceAtLeast(256), 512),
                        (minOf(src.width.coerceAtLeast(256), 512) * src.height / src.width).coerceIn(256, 720),
                        iterations.toInt(), paletteShift, julia,
                    ),
                )
                ToolboxTool.MeshGradient -> Rendered(
                    result = meshGradientBitmap(512, (512 * src!!.height / src.width).coerceIn(256, 720), 11, extractPalette(src, 6)),
                )
                ToolboxTool.Texture -> Rendered(result = textureBitmap(512, 512, textureKind, seed = 3))
                ToolboxTool.Checksums -> {
                    val c = bitmapChecksums(src!!)
                    Rendered(info = "PNG ${c.pngBytes} bytes\nMD5   ${c.md5}\nSHA1  ${c.sha1}\nSHA256\n${c.sha256}")
                }
                ToolboxTool.Frame -> Rendered(result = frameBitmap(src!!, frameBorder.toInt(), frameBg))
                ToolboxTool.Batch -> Rendered(
                    result = applyToolboxLook(fitBitmapWithin(src!!, maxSide.toInt()), look),
                )
                ToolboxTool.Duplicates -> {
                    val hashes = snapshot.map { bitmapChecksums(it).sha256 }
                    val groups = hashes.withIndex().groupBy({ it.value }, { it.index })
                    val lines = snapshot.mapIndexed { i, b ->
                        val sha = hashes[i]
                        val same = groups[sha]?.filter { it != i }?.map { "#${it + 1}" } ?: emptyList()
                        val tag = if (same.isEmpty()) "UNIQUE" else "DUP " + same.joinToString(",")
                        "#${i + 1}  ${b.width}x${b.height}  ${sha.take(12)}…  $tag"
                    }
                    Rendered(info = lines.joinToString("\n"))
                }
                ToolboxTool.Gif -> Rendered(result = copyBitmap(src!!), text = "GIF")
                ToolboxTool.PdfImport -> Rendered()
                ToolboxTool.Compare -> Rendered(result = compareBitmaps(snapshot[0], snapshot[1]))
                ToolboxTool.Cipher -> Rendered(result = xorCipherBitmap(src!!, cipherKey))
                ToolboxTool.Photomosaic -> Rendered(result = photomosaicBitmap(snapshot, mosaicCols.toInt()))
                ToolboxTool.Geometry -> Rendered(result = transformGeometryBitmap(src!!, geoRotate, geoFlipH, geoFlipV))
                ToolboxTool.ColorInfo -> {
                    val ci = imageColorInfo(src!!)
                    Rendered(info = listOf(
                        context.getString(R.string.toolbox_colorAvg, ci.avgHex),
                        context.getString(R.string.toolbox_colorDominant, ci.dominantHex),
                        context.getString(R.string.toolbox_colorBrightness, ci.brightness),
                        context.getString(R.string.toolbox_colorContrast, ci.contrast),
                    ).joinToString("\n"))
                }
                ToolboxTool.IconPack -> Rendered(result = fitBitmapWithin(src!!, 128))
                ToolboxTool.Cutout -> Rendered(result = cutoutBitmap(src!!, cutoutTol.toInt(), cutoutFeather.toInt()))
                ToolboxTool.Ocr -> Rendered(text = MlKitTools.recognizeText(src!!))
                ToolboxTool.QrScan -> {
                    val lines = MlKitTools.scanQr(src!!)
                    Rendered(text = lines.joinToString("\n").ifEmpty { context.getString(R.string.toolbox_qrNone) })
                }
                ToolboxTool.AiSegment -> {
                    val cut = try { MlKitTools.segmentSubject(src!!) } catch (_: Throwable) { null }
                    Rendered(result = cut ?: cutoutBitmap(src!!, cutoutTol.toInt(), cutoutFeather.toInt()))
                }
                ToolboxTool.Tiff -> {
                    val bytes = TiffCodec.encode(src!!, cmyk = false)
                    Rendered(result = copyBitmap(src), bytes = bytes, caption = context.getString(R.string.toolbox_tiffResult, bytes.size / 1024))
                }
                ToolboxTool.Jxl -> {
                    val bytes = JxlSupport.encode(src!!, quality.toInt().coerceIn(30, 100))
                    if (bytes != null) Rendered(result = copyBitmap(src!!), bytes = bytes, caption = context.getString(R.string.toolbox_jxlResult, bytes.size / 1024))
                    else Rendered(caption = context.getString(R.string.toolbox_jxlUnavailable))
                }
                ToolboxTool.Apng -> {
                    val bytes = ApngCodec.encode(snapshot, gifDelay.toInt())
                    Rendered(result = copyBitmap(snapshot[0]), bytes = bytes, caption = context.getString(R.string.toolbox_apngResult, snapshot.size, bytes.size / 1024))
                }
                ToolboxTool.SvgTrace -> Rendered(text = SvgTracer.trace(src!!, svgColors.toInt(), 96))
                ToolboxTool.PdfMulti -> {
                    val bytes = PdfWriter.encode(snapshot, if (quality.toInt() == 100) 94 else quality.toInt())
                    Rendered(result = copyBitmap(snapshot[0]), bytes = bytes, caption = context.getString(R.string.toolbox_pdfMultiResult, snapshot.size, bytes.size / 1024))
                }
                ToolboxTool.ColorSpace -> {
                    val report = ColorSpaces.report(src!!)
                    Rendered(result = ColorSpaces.cmykProof(src), info = report)
                }
                ToolboxTool.BatchRename -> Rendered(result = copyBitmap(src!!), caption = context.getString(R.string.toolbox_batchRenamePreview, batchPrefix, batchStart.toInt()))
                ToolboxTool.PdfSplit, ToolboxTool.PdfCompress -> Rendered()
            }
          } catch (_: Throwable) {
            Rendered()
          }
        }
        rendered = out
        busy = false
    }

    fun copyText(text: String) {
        // Large Base64 / text can exceed Android's Binder clipboard transaction limit
        // (TransactionTooLargeException) or OOM the clipboard service; never crash on Copy.
        try {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("CyrilPhoto", text))
            Toast.makeText(context, context.getString(R.string.toolbox_copied), Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
            try {
                val saved = saveTextToDownloads("CyrilPhoto_Copied", "txt", text)
                Toast.makeText(context, context.getString(R.string.toolbox_copiedSaved, saved), Toast.LENGTH_LONG).show()
            } catch (_: Throwable) {
                Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun saveCurrent() {
        val bmp = rendered.result ?: return
        if (rendered.bytes != null) {
            val (ext, mime, prefix) = when (tool) {
                ToolboxTool.WeightResize -> Triple(".jpg", "image/jpeg", "CyrilPhoto_Weight")
                ToolboxTool.Tiff -> Triple(".tif", "image/tiff", "CyrilPhoto_TIFF")
                ToolboxTool.Jxl -> Triple(".jxl", "image/jxl", "CyrilPhoto_JXL")
                ToolboxTool.Apng -> Triple(".apng", "image/apng", "CyrilPhoto_APNG")
                ToolboxTool.PdfMulti -> Triple(".pdf", "application/pdf", "CyrilPhoto_MultiPDF")
                ToolboxTool.PdfCompress -> Triple(".pdf", "application/pdf", "CyrilPhoto_CompressedPDF")
                else -> Triple(".bin", "application/octet-stream", "CyrilPhoto")
            }
            try {
                val saved = if (ext == ".pdf") savePdfToDownloads(context, rendered.bytes!!, prefix)
                else saveImageBytesToGallery(context, rendered.bytes!!, ext, mime, prefix)
                Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
                Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
            }
            return
        }
        val q = if (format == ExportFormat.Png) 100 else quality.toInt()
        val prefix = if (tool == ToolboxTool.FormatConvert) "CyrilPhoto_Converted" else "CyrilPhoto_${tool.name}"
        try {
            val saved = saveToolboxBitmap(context, bmp, format, q, prefix)
            Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
        } catch (t: Throwable) {
            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
        }
    }

    Column(Modifier.fillMaxSize().background(ConcatColors.page).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(ConcatIcons.ChevronLeft, contentDescription = stringResource(R.string.phoneCommon_back), tint = ConcatColors.fg)
            }
            Column(Modifier.weight(1f)) {
                Text(stringResource(R.string.toolbox_title), style = ConcatType.title, color = ConcatColors.fg)
                Text("${images.size} · Krita · Image Toolbox", style = ConcatType.caption, color = ConcatColors.fgDim)
            }
            if (isPdfTool) {
                if (pdfUri != null) GhostButton(stringResource(R.string.toolbox_replaceImage), { pickPdf() }, height = 34.dp)
            } else if (images.isNotEmpty()) {
                GhostButton(
                    text = stringResource(if (tool.multi) R.string.toolbox_addImages else R.string.toolbox_replaceImage),
                    onClick = { pickNew() },
                    height = 34.dp,
                )
            }
        }

        LazyRow(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(ToolboxTool.entries) { t ->
                val label = stringResource(toolboxTitleKey(t))
                ChoiceChip(text = label, selected = tool == t, onClick = {
                    tool = t
                    if (!t.multi) images = images.take(1)
                })
            }
        }

        Box(
            Modifier.fillMaxWidth().weight(1f).padding(horizontal = Spacing.lg, vertical = 6.dp)
                .clip(RoundedCornerShape(Radii.lg)).background(ConcatColors.well)
                .clickable(enabled = !loading && (images.isEmpty() || isPdfTool) && (!isPdfTool || pdfUri == null)) {
                    if (isPdfTool) pickPdf() else pickNew()
                },
            contentAlignment = Alignment.Center,
        ) {
            val preview = rendered.result
            when {
                loading || (busy && rendered.result == null && rendered.text.isEmpty() && rendered.info.isEmpty() && (images.isNotEmpty() || pdfUri != null)) ->
                    Text(stringResource(R.string.toolbox_busy), style = ConcatType.label, color = ConcatColors.fgMuted)
                tool == ToolboxTool.Ascii && rendered.text.isNotEmpty() -> {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
                        Text(rendered.text, fontFamily = FontFamily.Monospace, fontSize = 7.sp, lineHeight = 7.sp, color = Color(0xFFEFEFEF), softWrap = false)
                    }
                }
                (tool == ToolboxTool.Base64Encode || tool == ToolboxTool.Base64Decode) && rendered.text.isNotEmpty() -> {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)) {
                        if (rendered.text == "INVALID") {
                            Text(
                                stringResource(R.string.toolbox_invalidBase64),
                                fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFFEFEFEF),
                            )
                        } else {
                            // Never hand a whole multi-megabyte Base64 string to Compose's text
                            // layout engine: measuring millions of glyphs freezes/OOMs the app.
                            val previewText = remember(rendered.text) { base64PreviewText(rendered.text, 3000) }
                            if (previewText != rendered.text) {
                                Text(
                                    stringResource(R.string.toolbox_base64PreviewNote, rendered.text.length),
                                    fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = ConcatColors.accent,
                                    modifier = Modifier.padding(bottom = 6.dp),
                                )
                            }
                            Text(
                                previewText,
                                fontFamily = FontFamily.Monospace, fontSize = 10.sp, color = Color(0xFFEFEFEF),
                            )
                        }
                    }
                }
                (tool == ToolboxTool.Ocr || tool == ToolboxTool.QrScan || tool == ToolboxTool.SvgTrace) && rendered.text.isNotEmpty() -> {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        Text(
                            rendered.text,
                            fontFamily = if (tool == ToolboxTool.SvgTrace) FontFamily.Monospace else FontFamily.Default,
                            fontSize = if (tool == ToolboxTool.SvgTrace) 9.sp else 12.sp,
                            lineHeight = if (tool == ToolboxTool.SvgTrace) 12.sp else 18.sp,
                            color = Color(0xFFEFEFEF),
                        )
                    }
                }
                rendered.info.isNotEmpty() -> {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp)) {
                        Text(rendered.info, fontFamily = FontFamily.Monospace, fontSize = 11.sp, lineHeight = 16.sp, color = Color(0xFFEFEFEF))
                    }
                }
                preview != null -> {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize().padding(6.dp),
                    )
                    if (rendered.caption.isNotEmpty()) {
                        Text(
                            rendered.caption,
                            style = ConcatType.caption,
                            color = Color.White,
                            modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)
                                .background(Color(0xAA000000), RoundedCornerShape(Radii.sm)).padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    if (busy) {
                        Box(Modifier.matchParentSize().background(Color(0x55000000)), contentAlignment = Alignment.Center) {
                            Text(stringResource(R.string.toolbox_busy), style = ConcatType.label, color = Color.White)
                        }
                    }
                }
                isPdfTool -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(ConcatIcons.Book, contentDescription = null, tint = ConcatColors.fgDim, modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.toolbox_pickPdf), style = ConcatType.label, color = ConcatColors.fgMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(toolboxDescKey(tool)), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(horizontal = 24.dp))
                }
                tool.multi && images.size < (if (tool in setOf(ToolboxTool.Stitch, ToolboxTool.Panorama, ToolboxTool.Collage, ToolboxTool.Blend, ToolboxTool.Duplicates, ToolboxTool.Compare, ToolboxTool.Photomosaic, ToolboxTool.Apng, ToolboxTool.PdfMulti)) 2 else 1) -> Text(stringResource(R.string.toolbox_needTwo), style = ConcatType.body, color = ConcatColors.fgMuted, modifier = Modifier.padding(24.dp))
                tool == ToolboxTool.Base64Decode && base64Input.isBlank() -> Text(stringResource(R.string.toolbox_base64DecodeHint), style = ConcatType.body, color = ConcatColors.fgMuted, modifier = Modifier.padding(24.dp))
                else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(ConcatIcons.Import, contentDescription = null, tint = ConcatColors.fgDim, modifier = Modifier.size(34.dp))
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.toolbox_pickFirst), style = ConcatType.label, color = ConcatColors.fgMuted)
                    Spacer(Modifier.height(4.dp))
                    Text(stringResource(toolboxDescKey(tool)), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(horizontal = 24.dp))
                }
            }
        }

        Column(
            Modifier.fillMaxWidth().heightIn(max = 268.dp).verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
        ) {
            Text(stringResource(toolboxDescKey(tool)), style = ConcatType.caption, color = ConcatColors.fgMuted, modifier = Modifier.padding(bottom = 2.dp))
            when (tool) {
                ToolboxTool.ResizePercent -> ValueSlider(stringResource(R.string.toolbox_percent), percent, 10f..400f, { "${it.roundToInt()}%" }, { percent = it })
                ToolboxTool.ResizeLimits -> ValueSlider(stringResource(R.string.toolbox_maxSide), maxSide, 128f..4096f, { "${it.roundToInt()} px" }, { maxSide = it })
                ToolboxTool.CropRatio -> {
                    ParamLabel(stringResource(R.string.toolbox_ratio))
                    val rs = CropRatio.entries
                    ChipStrip(rs.map { r -> when (r) {
                        CropRatio.Square -> "1:1"; CropRatio.R4x3 -> "4:3"; CropRatio.R3x4 -> "3:4"
                        CropRatio.R16x9 -> "16:9"; CropRatio.R9x16 -> "9:16"
                    } to { cropRatio = r } }, rs.indexOf(cropRatio))
                }
                ToolboxTool.FormatConvert, ToolboxTool.CompressionLab -> {
                    ParamLabel(stringResource(R.string.toolbox_format))
                    val fs = listOf(ExportFormat.Png, ExportFormat.Jpg, ExportFormat.Webp)
                    ChipStrip(fs.map { f -> f.extension.trimStart('.').uppercase() to { format = f } }, fs.indexOf(format))
                    if (format != ExportFormat.Png) {
                        ValueSlider(stringResource(R.string.toolbox_quality), quality, 10f..100f, { "${it.roundToInt()}%" }, { quality = it })
                    }
                }
                ToolboxTool.Filters -> {
                    ParamLabel(stringResource(R.string.toolbox_look))
                    val ls = ToolboxLook.entries
                    ChipStrip(ls.map { l -> stringResource(lookLabelKey(l)) to { look = l } }, ls.indexOf(look))
                }
                ToolboxTool.Watermark -> {
                    ToolboxField(watermarkText, { watermarkText = it }, stringResource(R.string.toolbox_watermarkText))
                    Spacer(Modifier.height(6.dp))
                    ValueSlider(stringResource(R.string.toolbox_watermarkSize), watermarkSize, 8f..120f, { "${it.roundToInt()}%" }, { watermarkSize = it })
                    ValueSlider(stringResource(R.string.toolbox_watermarkOpacity), watermarkOpacity, 0.1f..1f, { "${(it * 100).roundToInt()}%" }, { watermarkOpacity = it })
                    ParamLabel(stringResource(R.string.toolbox_position))
                    val ps = WatermarkPosition.entries
                    ChipStrip(ps.map { p -> stringResource(positionLabelKey(p)) to { watermarkPos = p } }, ps.indexOf(watermarkPos))
                    ToolboxSwatches(watermarkColor) { watermarkColor = it }
                }
                ToolboxTool.Palette -> ValueSlider(stringResource(R.string.toolbox_paletteCount), paletteCount, 2f..16f, { "${it.roundToInt()}" }, { paletteCount = it })
                ToolboxTool.Ascii -> {
                    ValueSlider(stringResource(R.string.toolbox_asciiCols), asciiCols, 24f..140f, { "${it.roundToInt()}" }, { asciiCols = it })
                    ChipStrip(listOf(stringResource(R.string.toolbox_asciiNormal) to { asciiInvert = false }, stringResource(R.string.toolbox_asciiInvert) to { asciiInvert = true }), if (asciiInvert) 1 else 0)
                }
                ToolboxTool.Base64Encode -> {
                    ParamLabel(stringResource(R.string.toolbox_format))
                    val fs = listOf(ExportFormat.Png, ExportFormat.Jpg, ExportFormat.Webp)
                    ChipStrip(fs.map { f -> f.extension.trimStart('.').uppercase() to { format = f } }, fs.indexOf(format))
                }
                ToolboxTool.Base64Decode -> {
                    ParamLabel(stringResource(R.string.toolbox_base64Input))
                    ToolboxField(base64Input, { base64Input = it }, "iVBORw0KGgo...", singleLine = false)
                    Spacer(Modifier.height(6.dp))
                    GhostButton(stringResource(R.string.toolbox_paste), {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                        if (!clip.isNullOrBlank()) base64Input = clip
                    }, height = 34.dp)
                }
                ToolboxTool.Stitch -> {
                    ChipStrip(listOf(stringResource(R.string.toolbox_vertical) to { vertical = true }, stringResource(R.string.toolbox_horizontal) to { vertical = false }), if (vertical) 0 else 1)
                    ParamLabel(stringResource(R.string.toolbox_stitchAlign))
                    ChipStrip(listOf(
                        stringResource(R.string.toolbox_alignCenter) to { stitchAlign = 0 },
                        stringResource(R.string.toolbox_alignStart) to { stitchAlign = 1 },
                        stringResource(R.string.toolbox_alignEnd) to { stitchAlign = 2 },
                    ), stitchAlign)
                    ValueSlider(stringResource(R.string.toolbox_spacing), spacing, 0f..96f, { "${it.roundToInt()} px" }, { spacing = it })
                }
                ToolboxTool.Panorama -> {
                    ChipStrip(listOf(stringResource(R.string.toolbox_vertical) to { vertical = true }, stringResource(R.string.toolbox_horizontal) to { vertical = false }), if (vertical) 0 else 1)
                    ValueSlider(stringResource(R.string.toolbox_gapFallback), spacing, 0f..64f, { "${it.roundToInt()} px" }, { spacing = it })
                    Text(stringResource(R.string.toolbox_panoramaHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Collage -> {
                    val ts = CollageTemplate.entries
                    ParamLabel(stringResource(R.string.toolbox_collageTemplate))
                    ChipStrip(ts.map { t -> stringResource(when (t) {
                        CollageTemplate.Grid -> R.string.toolbox_collageGrid
                        CollageTemplate.Row -> R.string.toolbox_collageRow
                        CollageTemplate.Column -> R.string.toolbox_collageColumn
                        CollageTemplate.OneLeft -> R.string.toolbox_collageOneLeft
                        CollageTemplate.OneTop -> R.string.toolbox_collageOneTop
                    }) to { collageTemplate = t } }, ts.indexOf(collageTemplate))
                    if (collageTemplate == CollageTemplate.Grid) ValueSlider(stringResource(R.string.toolbox_columns), cols, 1f..6f, { "${it.roundToInt()}" }, { cols = it })
                    ValueSlider(stringResource(R.string.toolbox_cellSize), cropCell, 120f..800f, { "${it.roundToInt()} px" }, { cropCell = it })
                    ValueSlider(stringResource(R.string.toolbox_spacing), spacing, 0f..48f, { "${it.roundToInt()} px" }, { spacing = it })
                }
                ToolboxTool.Blend -> {
                    ParamLabel(stringResource(R.string.toolbox_blendMode))
                    val bs = ToolboxBlend.entries
                    ChipStrip(bs.map { b -> stringResource(blendLabelKey(b)) to { blend = b } }, bs.indexOf(blend))
                }
                ToolboxTool.Split -> {
                    ValueSlider(stringResource(R.string.toolbox_rows), splitRows, 1f..8f, { "${it.roundToInt()}" }, { splitRows = it })
                    ValueSlider(stringResource(R.string.toolbox_columns), splitCols, 1f..8f, { "${it.roundToInt()}" }, { splitCols = it })
                }
                ToolboxTool.Tile -> {
                    ValueSlider(stringResource(R.string.toolbox_columns), tileCols, 1f..6f, { "${it.roundToInt()}" }, { tileCols = it })
                    ValueSlider(stringResource(R.string.toolbox_rows), tileRows, 1f..6f, { "${it.roundToInt()}" }, { tileRows = it })
                }
                ToolboxTool.DocumentScan -> {
                    val ss = ScanMode.entries
                    ChipStrip(ss.map { s -> stringResource(scanLabelKey(s)) to { scanMode = s } }, ss.indexOf(scanMode))
                    if (scanMode == ScanMode.BlackWhite) {
                        ValueSlider(stringResource(R.string.toolbox_threshold), threshold, 0f..255f, { "${it.roundToInt()}" }, { threshold = it })
                    }
                }
                ToolboxTool.Pixelate -> ValueSlider(stringResource(R.string.toolbox_blockSize), blockSize, 2f..96f, { "${it.roundToInt()}" }, { blockSize = it })
                ToolboxTool.Noise -> {
                    ValueSlider(stringResource(R.string.toolbox_intensity), noiseIntensity, 0.05f..1f, { "${(it * 100).roundToInt()}%" }, { noiseIntensity = it })
                    ChipStrip(listOf(stringResource(R.string.toolbox_colorful) to { noiseMono = false }, stringResource(R.string.toolbox_monochrome) to { noiseMono = true }), if (noiseMono) 1 else 0)
                }
                ToolboxTool.Gradient -> {
                    ParamLabel(stringResource(R.string.toolbox_colorA))
                    ToolboxSwatches(gradA) { gradA = it }
                    ParamLabel(stringResource(R.string.toolbox_colorB))
                    ToolboxSwatches(gradB) { gradB = it }
                    ValueSlider(stringResource(R.string.toolbox_angle), gradAngle, 0f..360f, { "${it.roundToInt()}°" }, { gradAngle = it })
                    ChipStrip(listOf(stringResource(R.string.toolbox_linear) to { gradRadial = false }, stringResource(R.string.toolbox_radial) to { gradRadial = true }), if (gradRadial) 1 else 0)
                }
                ToolboxTool.Fractal -> {
                    ValueSlider(stringResource(R.string.toolbox_iterations), iterations, 16f..200f, { "${it.roundToInt()}" }, { iterations = it })
                    ValueSlider(stringResource(R.string.toolbox_paletteShift), paletteShift, 0f..360f, { "${it.roundToInt()}°" }, { paletteShift = it })
                    ChipStrip(listOf("Mandelbrot" to { julia = false }, "Julia" to { julia = true }), if (julia) 1 else 0)
                }
                ToolboxTool.MeshGradient -> Text(stringResource(R.string.toolbox_meshHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Texture -> {
                    val ts = TextureKind.entries
                    ChipStrip(ts.map { t -> stringResource(textureLabelKey(t)) to { textureKind = t } }, ts.indexOf(textureKind))
                }
                ToolboxTool.Pdf -> Text(stringResource(R.string.toolbox_pdfHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Frame -> {
                    ValueSlider(stringResource(R.string.toolbox_border), frameBorder, 0f..48f, { "${it.roundToInt()} px" }, { frameBorder = it })
                    ParamLabel(stringResource(R.string.toolbox_bgColor))
                    ToolboxSwatches(frameBg) { frameBg = it }
                }
                ToolboxTool.Checksums -> Text(stringResource(R.string.toolbox_checksumHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Metadata -> Text(stringResource(R.string.toolbox_noExif), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Batch -> {
                    ParamLabel(stringResource(R.string.toolbox_look))
                    val ls = ToolboxLook.entries
                    ChipStrip(ls.map { l -> stringResource(lookLabelKey(l)) to { look = l } }, ls.indexOf(look))
                    ValueSlider(stringResource(R.string.toolbox_maxSide), maxSide, 128f..4096f, { "${it.roundToInt()} px" }, { maxSide = it })
                    ParamLabel(stringResource(R.string.toolbox_format))
                    val fs = listOf(ExportFormat.Png, ExportFormat.Jpg, ExportFormat.Webp)
                    ChipStrip(fs.map { f -> f.extension.trimStart('.').uppercase() to { format = f } }, fs.indexOf(format))
                    if (format != ExportFormat.Png) {
                        ValueSlider(stringResource(R.string.toolbox_quality), quality, 10f..100f, { "${it.roundToInt()}%" }, { quality = it })
                    }
                    Text(stringResource(R.string.toolbox_batchHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Duplicates -> Text(stringResource(R.string.toolbox_duplicatesHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Gif -> {
                    ValueSlider(stringResource(R.string.toolbox_gifDelay), gifDelay, 40f..1000f, { "${it.roundToInt()} ms" }, { gifDelay = it })
                    Text(stringResource(R.string.toolbox_gifHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Compare -> Text(stringResource(R.string.toolbox_compareHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Photomosaic -> {
                    ValueSlider(stringResource(R.string.toolbox_mosaicCols), mosaicCols, 8f..80f, { "${it.roundToInt()}" }, { mosaicCols = it })
                    Text(stringResource(R.string.toolbox_photomosaicHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Geometry -> {
                    ParamLabel(stringResource(R.string.toolbox_rotate))
                    val degs = listOf(0, 90, 180, 270)
                    ChipStrip(degs.map { d -> "$d°" to { geoRotate = d } }, degs.indexOf(geoRotate))
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceChip(stringResource(R.string.toolbox_flipH), geoFlipH, onClick = { geoFlipH = !geoFlipH })
                        ChoiceChip(stringResource(R.string.toolbox_flipV), geoFlipV, onClick = { geoFlipV = !geoFlipV })
                    }
                    Text(stringResource(R.string.toolbox_geometryHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.ColorInfo -> Text(stringResource(R.string.toolbox_colorInfoHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.IconPack -> {
                    ParamLabel(stringResource(R.string.toolbox_iconPackSizes))
                    Text(stringResource(R.string.toolbox_iconPackHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.WeightResize -> {
                    ValueSlider(stringResource(R.string.toolbox_targetSize), weightKb, 20f..5000f, { "${it.roundToInt()} KB" }, { weightKb = it })
                    Text(stringResource(R.string.toolbox_weightHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.ImageCutter -> {
                    ValueSlider(stringResource(R.string.toolbox_cutVStart), cutVStart, 0f..1f, { "${(it * 100).roundToInt()}%" }, { cutVStart = it.coerceAtMost(cutVEnd) })
                    ValueSlider(stringResource(R.string.toolbox_cutVEnd), cutVEnd, 0f..1f, { "${(it * 100).roundToInt()}%" }, { cutVEnd = it.coerceAtLeast(cutVStart) })
                    ValueSlider(stringResource(R.string.toolbox_cutHStart), cutHStart, 0f..1f, { "${(it * 100).roundToInt()}%" }, { cutHStart = it.coerceAtMost(cutHEnd) })
                    ValueSlider(stringResource(R.string.toolbox_cutHEnd), cutHEnd, 0f..1f, { "${(it * 100).roundToInt()}%" }, { cutHEnd = it.coerceAtLeast(cutHStart) })
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChoiceChip(stringResource(R.string.toolbox_cutInverseV), cutInverseV, onClick = { cutInverseV = !cutInverseV })
                        ChoiceChip(stringResource(R.string.toolbox_cutInverseH), cutInverseH, onClick = { cutInverseH = !cutInverseH })
                    }
                    Text(stringResource(R.string.toolbox_cutHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Cutout -> {
                    ValueSlider(stringResource(R.string.toolbox_cutoutTolerance), cutoutTol, 8f..180f, { "${it.roundToInt()}" }, { cutoutTol = it })
                    ValueSlider(stringResource(R.string.toolbox_cutoutFeather), cutoutFeather, 0f..12f, { "${it.roundToInt()} px" }, { cutoutFeather = it })
                    Text(stringResource(R.string.toolbox_cutoutHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Cipher -> {
                    ToolboxField(cipherKey, { cipherKey = it }, stringResource(R.string.toolbox_cipherKey))
                    Spacer(Modifier.height(6.dp))
                    Text(stringResource(R.string.toolbox_cipherHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.SvgTrace -> {
                    ValueSlider(stringResource(R.string.toolbox_svgColors), svgColors, 2f..24f, { "${it.roundToInt()}" }, { svgColors = it })
                    Text(stringResource(R.string.toolbox_svgHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Apng -> {
                    ValueSlider(stringResource(R.string.toolbox_gifDelay), gifDelay, 40f..1000f, { "${it.roundToInt()} ms" }, { gifDelay = it })
                    Text(stringResource(R.string.toolbox_apngHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Ocr -> Text(stringResource(R.string.toolbox_ocrHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.QrScan -> Text(stringResource(R.string.toolbox_qrHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.AiSegment -> {
                    ValueSlider(stringResource(R.string.toolbox_cutoutFeather), cutoutFeather, 0f..12f, { "${it.roundToInt()} px" }, { cutoutFeather = it })
                    Text(stringResource(R.string.toolbox_aiSegmentHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.Tiff -> Text(stringResource(R.string.toolbox_tiffHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                ToolboxTool.Jxl -> {
                    ValueSlider(stringResource(R.string.toolbox_quality), quality, 30f..100f, { "${it.roundToInt()}%" }, { quality = it })
                    Text(stringResource(R.string.toolbox_jxlHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.PdfMulti -> {
                    ValueSlider(stringResource(R.string.toolbox_quality), quality, 40f..100f, { "${it.roundToInt()}%" }, { quality = it })
                    Text(stringResource(R.string.toolbox_pdfMultiHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.ColorSpace -> {
                    Text(stringResource(R.string.toolbox_colorSpaceHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.BatchRename -> {
                    ToolboxField(batchPrefix, { batchPrefix = it }, stringResource(R.string.toolbox_batchPrefix))
                    ValueSlider(stringResource(R.string.toolbox_batchStart), batchStart, 0f..999f, { "${it.roundToInt()}" }, { batchStart = it })
                    ParamLabel(stringResource(R.string.toolbox_format))
                    val fs = listOf(ExportFormat.Png, ExportFormat.Jpg, ExportFormat.Webp)
                    ChipStrip(fs.map { f -> f.extension.trimStart('.').uppercase() to { format = f } }, fs.indexOf(format))
                    Text(stringResource(R.string.toolbox_batchRenameHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.PdfSplit -> {
                    if (pdfUri != null && pdfPages > 0) Text(stringResource(R.string.toolbox_pdfSplitHint, pdfPages), style = ConcatType.caption, color = ConcatColors.fgDim)
                    else Text(stringResource(R.string.toolbox_pdfImportHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.PdfCompress -> {
                    ValueSlider(stringResource(R.string.toolbox_quality), quality, 30f..95f, { "${it.roundToInt()}%" }, { quality = it })
                    Text(stringResource(R.string.toolbox_pdfCompressHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                }
                ToolboxTool.PdfImport -> {
                    if (pdfUri != null && pdfPages > 0) {
                        ValueSlider(
                            stringResource(R.string.toolbox_pdfPage),
                            pdfPageIndex.toFloat(),
                            range = 0f..(pdfPages - 1).coerceAtLeast(1).toFloat(),
                            describe = { "${it.roundToInt() + 1} / $pdfPages" },
                            onChange = { pdfPageIndex = it.roundToInt().coerceIn(0, maxOf(0, pdfPages - 1)) },
                            steps = (pdfPages - 2).coerceAtLeast(0),
                        )
                    } else {
                        Text(stringResource(R.string.toolbox_pdfImportHint), style = ConcatType.caption, color = ConcatColors.fgDim)
                    }
                }
            }
            if (format != ExportFormat.Png && tool in setOf(ToolboxTool.Watermark, ToolboxTool.Filters, ToolboxTool.Palette, ToolboxTool.Tile, ToolboxTool.DocumentScan, ToolboxTool.Pixelate, ToolboxTool.Noise, ToolboxTool.Gradient, ToolboxTool.Fractal, ToolboxTool.MeshGradient, ToolboxTool.Texture, ToolboxTool.Stitch, ToolboxTool.Collage, ToolboxTool.Blend, ToolboxTool.Split, ToolboxTool.CropRatio, ToolboxTool.ResizePercent, ToolboxTool.ResizeLimits, ToolboxTool.Frame)) {
                ValueSlider(stringResource(R.string.toolbox_quality), quality, 10f..100f, { "${it.roundToInt()}%" }, { quality = it })
            }
        }

        if (rendered.result != null && (onApply != null || onReplace != null)) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onApply != null) {
                    AccentButton(stringResource(R.string.toolbox_applyNewLayer), { onApply(rendered.result!!) }, Modifier.weight(1f), enabled = !busy, height = 38.dp)
                }
                if (onReplace != null) {
                    GhostButton(stringResource(R.string.toolbox_applyReplace), { onReplace(rendered.result!!) }, Modifier.weight(1f), enabled = !busy, height = 38.dp)
                }
            }
        }

        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when {
                tool == ToolboxTool.SvgTrace && rendered.text.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_save), {
                        try {
                            val p = saveTextToDownloads("CyrilPhoto_Trace", "svg", rendered.text)
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, p), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) { Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show() }
                    }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_copy), { copyText(rendered.text) }, height = 40.dp)
                }
                (tool == ToolboxTool.Ocr || tool == ToolboxTool.QrScan) && rendered.text.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_copy), { copyText(rendered.text) }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_saveTxt), {
                        try {
                            val p = saveTextToDownloads("CyrilPhoto_OCR", "txt", rendered.text)
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, p), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) { Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show() }
                    }, height = 40.dp)
                }
                tool == ToolboxTool.ColorSpace && rendered.info.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_exportCmykTiff), {
                        scope.launch {
                            try {
                                val bytes = withContext(Dispatchers.Default) { TiffCodec.encode(images.first(), cmyk = true) }
                                val saved = withContext(Dispatchers.IO) { saveImageBytesToGallery(context, bytes, ".tif", "image/tiff", "CyrilPhoto_CMYK") }
                                Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
                            } catch (_: Throwable) { Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show() }
                        }
                    }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_copy), { copyText(rendered.info) }, height = 40.dp)
                }
                tool == ToolboxTool.BatchRename && images.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_saveAll, images.size), {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    val ext = format.extension
                                    val mime = format.mime
                                    images.forEachIndexed { i, bmp ->
                                        val bytes = compressBitmapToBytes(bmp, format, if (format == ExportFormat.Png) 100 else quality.toInt())
                                        val base = "${batchPrefix.ifBlank { "CyrilPhoto" }}_${(batchStart.toInt() + i).toString().padStart(3, '0')}"
                                        saveNamedImageBytesToGallery(context, bytes, ext, mime, base)
                                    }
                                }
                                Toast.makeText(context, context.getString(R.string.toolbox_saved, "${images.size}"), Toast.LENGTH_SHORT).show()
                            } catch (_: Throwable) { Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show() }
                        }
                    }, Modifier.weight(1f), enabled = !busy, height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_addImages), { pickNew() }, height = 40.dp)
                }
                tool == ToolboxTool.Ascii && rendered.text.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_save), {
                        try {
                            val p = saveTextToDownloads("CyrilPhoto_ASCII", "txt", rendered.text)
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, p), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_copy), { copyText(rendered.text) }, height = 40.dp)
                }
                tool == ToolboxTool.Base64Encode && rendered.text.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_copy), { copyText(rendered.text) }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_saveTxt), {
                        try {
                            val p = saveTextToDownloads("CyrilPhoto_Base64", "txt", rendered.text)
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, p), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }, height = 40.dp)
                }
                tool == ToolboxTool.Base64Decode && rendered.result != null -> {
                    AccentButton(stringResource(R.string.toolbox_save), { saveCurrent() }, Modifier.weight(1f), height = 40.dp)
                }
                tool == ToolboxTool.Checksums && rendered.info.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_copy), { copyText(rendered.info) }, Modifier.weight(1f), height = 40.dp)
                }
                tool == ToolboxTool.Pdf && rendered.result != null -> {
                    AccentButton(stringResource(R.string.toolbox_savePdf), {
                        try {
                            val name = savePdfToDownloads(context, bitmapToPdfBytes(rendered.result!!))
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, name), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }, Modifier.weight(1f), height = 40.dp)
                }
                tool == ToolboxTool.Batch && rendered.result != null -> {
                    AccentButton(stringResource(R.string.toolbox_saveAll, images.size), {
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    images.forEachIndexed { i, bmp ->
                                        val processed = applyToolboxLook(fitBitmapWithin(bmp, maxSide.toInt()), look)
                                        saveToolboxBitmap(context, processed, format, if (format == ExportFormat.Png) 100 else quality.toInt(), "CyrilPhoto_Batch${i + 1}")
                                        processed.recycle()
                                    }
                                }
                                Toast.makeText(context, context.getString(R.string.toolbox_saved, "${images.size}"), Toast.LENGTH_SHORT).show()
                            } catch (_: Throwable) {
                                Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, Modifier.weight(1f), enabled = !busy, height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_addImages), { pickNew() }, height = 40.dp)
                }
                tool == ToolboxTool.Gif && images.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_saveGif), {
                        scope.launch {
                            try {
                                val bytes = withContext(Dispatchers.Default) { encodeAnimatedGif(images, gifDelay.toInt()) }
                                val saved = withContext(Dispatchers.IO) { saveGifToGallery(context, bytes) }
                                Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
                            } catch (_: Throwable) {
                                Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, Modifier.weight(1f), enabled = !busy, height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_addImages), { pickNew() }, height = 40.dp)
                }
                tool == ToolboxTool.ColorInfo && rendered.info.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_copy), { copyText(rendered.info) }, Modifier.weight(1f), height = 40.dp)
                }
                tool == ToolboxTool.IconPack && rendered.result != null -> {
                    AccentButton(stringResource(R.string.toolbox_saveIconPack), {
                        scope.launch {
                            try {
                                val sizes = listOf(16, 32, 48, 64, 128)
                                withContext(Dispatchers.IO) {
                                    for (size in sizes) {
                                        val scaled = resizeBitmapTo(images.first(), size, size)
                                        saveToolboxBitmap(context, scaled, ExportFormat.Png, 100, "CyrilPhoto_Icon_${size}x${size}")
                                        scaled.recycle()
                                    }
                                }
                                Toast.makeText(context, context.getString(R.string.toolbox_iconPackSaved, sizes.size), Toast.LENGTH_SHORT).show()
                            } catch (_: Throwable) {
                                Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                            }
                        }
                    }, Modifier.weight(1f), enabled = !busy && images.isNotEmpty(), height = 40.dp)
                }
                tool == ToolboxTool.Duplicates && rendered.info.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_copy), { copyText(rendered.info) }, Modifier.weight(1f), height = 40.dp)
                    GhostButton(stringResource(R.string.toolbox_addImages), { pickNew() }, height = 40.dp)
                }
                tool == ToolboxTool.PdfSplit && rendered.slices.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_saveAll, rendered.slices.size), {
                        try {
                            rendered.slices.forEachIndexed { i, page ->
                                saveToolboxBitmap(context, page, ExportFormat.Png, 100, "CyrilPhoto_PDFPage${i + 1}")
                            }
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, "${rendered.slices.size}"), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) { Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show() }
                    }, Modifier.weight(1f), height = 40.dp)
                }
                tool == ToolboxTool.Split && rendered.slices.isNotEmpty() -> {
                    AccentButton(stringResource(R.string.toolbox_saveSlices, rendered.slices.size), {
                        try {
                            rendered.slices.forEachIndexed { i, slice ->
                                saveToolboxBitmap(context, slice, format, if (format == ExportFormat.Png) 100 else quality.toInt(), "CyrilPhoto_Slice${i + 1}")
                            }
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, "${rendered.slices.size}"), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }, Modifier.weight(1f), height = 40.dp)
                }
                tool != ToolboxTool.Ascii && rendered.result != null -> {
                    AccentButton(stringResource(R.string.toolbox_save), { saveCurrent() }, Modifier.weight(1f), enabled = !busy, height = 40.dp)
                    if (!tool.multi && tool != ToolboxTool.Metadata) {
                        GhostButton(stringResource(R.string.toolbox_copy), {
                            copyText(imageToBase64(rendered.result!!, ExportFormat.Png, 100))
                        }, enabled = !busy, height = 40.dp)
                    }
                }
                else -> {
                    AccentButton(stringResource(R.string.toolbox_pickImage), { pickNew() }, Modifier.weight(1f), enabled = !loading, height = 40.dp)
                }
            }
        }
    }
}

@Composable
private fun LocalContextCompat(): Context = androidx.compose.ui.platform.LocalContext.current