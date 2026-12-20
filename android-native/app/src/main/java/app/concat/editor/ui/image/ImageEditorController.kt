// SPDX-License-Identifier: AGPL-3.0-or-later
// State holder for CyrilPhoto's image editor: layers, history, crop, brushes,
// text, stickers, filters and exporting. Feature set adapted from Krita Android
// and Image Toolbox; the Android implementation is original Kotlin/Compose.

package app.concat.editor.ui.image

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.concat.editor.R
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ImageTool { Crop, Adjust, Retouch, Filter, Brush, Erase, Select, Fill, Picker, Move, FreeTransform, Puppet, Gradient, Channels, Layers, Text, Shape, Sticker, Toolbox, More }

enum class LayerBlend {
    Normal, Multiply, Screen, Overlay, Darken, Lighten,
    Add, ColorBurn, ColorDodge, HardLight, SoftLight, Difference, Exclusion,
    Hue, Saturation, Color, Luminosity,
}

enum class BrushMode { Pen, Soft, Marker, Eraser, Clone, Heal, Smudge, Dodge, Burn, Liquify }

enum class CropAspect(val ratio: Float) {
    Free(0f), Original(-1f), Square(1f), R4x3(4f / 3f), R3x4(3f / 4f), R16x9(16f / 9f), R9x16(9f / 16f)
}

enum class StickerShape { Rect, RoundRect, Circle, Heart, Star, Arrow, Line, Triangle }

enum class ExportFormat(val extension: String, val mime: String) {
    Png(".png", "image/png"), Jpg(".jpg", "image/jpeg"), Webp(".webp", "image/webp")
}

data class ImageLayer(
    val id: Long,
    val name: String,
    val bitmap: Bitmap,
    val visible: Boolean = true,
    val opacity: Float = 1f,
    val blend: LayerBlend = LayerBlend.Normal,
    /** Non-destructive Krita layer styles (stroke / drop shadow / outer glow), rendered on flatten. */
    val style: LayerStyle = LayerStyle(),
    /** Non-null when this is a dedicated vector shape layer that supports node editing. */
    val shape: ShapeSpec? = null,
    /** Non-null when this layer is a sticker object: move, scale and turn it, then merge it down. */
    val sticker: StickerSpec? = null,
)

data class NormRect(val left: Float = 0f, val top: Float = 0f, val right: Float = 1f, val bottom: Float = 1f) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val isFull: Boolean get() = left <= 0.0005f && top <= 0.0005f && right >= 0.9995f && bottom >= 0.9995f
}

private const val MAX_DOC_SIDE = 2048
private const val PREVIEW_SIDE = 900
private const val CHANNEL_VIEW_SIDE = 1280
private const val MAX_HISTORY = 10

/** One entry of the in-app image clipboard history. */
data class ClipboardItem(val id: Long, val bitmap: Bitmap, val x: Int, val y: Int)

class ImageEditorController(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private data class Snapshot(val docW: Int, val docH: Int, val layers: List<ImageLayer>, val selectedId: Long)

    // ---- observable document state ---------------------------------------
    var hasImage by mutableStateOf(false); private set
    var documentSerial by mutableIntStateOf(0); private set
    var docW by mutableIntStateOf(0); private set
    var docH by mutableIntStateOf(0); private set
    var layers by mutableStateOf<List<ImageLayer>>(emptyList()); private set
    var selectedId by mutableLongStateOf(-1L); private set
    var revision by mutableIntStateOf(0); private set
    var busy by mutableStateOf(false); private set
    var busyText by mutableStateOf<String?>(null); private set
    var loading by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)

    var undoCount by mutableIntStateOf(0); private set
    var redoCount by mutableIntStateOf(0); private set

    // Preview of the active layer while a filter/adjustment is being chosen.
    var previewBitmap by mutableStateOf<Bitmap?>(null); private set
    var previewLayerId by mutableLongStateOf(-1L); private set

    // Original image snapshot + "Compare" toggle (shows the untouched source).
    var originalBitmap by mutableStateOf<Bitmap?>(null); private set
    var comparing by mutableStateOf(false); private set

    // Adjustment / filter panel state
    var adjust by mutableStateOf(AdjustmentParams()); private set
    var filterPreset by mutableStateOf(FilterPreset.Original); private set
    var filterStrength by mutableFloatStateOf(1f); private set
    /** Portrait beauty / skin retouch state (live preview + apply). */
    var retouch by mutableStateOf(RetouchParams(0f, 0f, 0f, 0f, 0f, 0.35f)); private set

    // PhotoCraft adjustment engine state (PS-style Curves/Levels/Color/etc.)
    var photoAdjust by mutableStateOf(PhotoAdjustParams()); private set
    var selectedCurvePoint by mutableIntStateOf(-1); private set
    /** Opened from the Channels tool on a single channel: the Curves editor lists that channel alone. */
    var curveIsolated by mutableStateOf(false); private set
    /** Armed PhotoCraft/Photoshop Black/Gray/White tone eyedropper; the next canvas tap samples. */
    var tonePickerArmed by mutableStateOf<TonePicker?>(null); private set
    var curveHistogram by mutableStateOf(IntArray(256)); private set
    var levelsHistogram by mutableStateOf(IntArray(256)); private set
    var exportQuality by mutableIntStateOf(90)
    var curvePresets by mutableStateOf<List<Pair<String, CurveSet>>>(emptyList()); private set

    // Crop state
    var cropRect by mutableStateOf(NormRect()); private set
    var cropAspect by mutableStateOf(CropAspect.Free); private set

    // Krita-style 4-corner perspective crop (warp quad back to a rectangle).
    var perspectiveActive by mutableStateOf(false); private set
    var perspectiveCorners by mutableStateOf(defaultPerspectiveCorners()); private set

    // Krita-style interactive free transform of the selected layer, or of the selected pixels
    // only (Photoshop: floating selection cut from the layer and composited back on apply).
    var freeTransformActive by mutableStateOf(false); private set
    var freeTransform by mutableStateOf(FreeTransformState()); private set
    var freeTransformSelectionOnly by mutableStateOf(false); private set
    private var freeTransformBase: Bitmap? = null
    private var freeTransformSource: Bitmap? = null
    val freeTransformRenderBitmap: Bitmap? get() = if (freeTransformSelectionOnly) freeTransformSource else selectedLayer?.bitmap
    val freeTransformPreviewBase: Bitmap? get() = freeTransformBase

    // Brush state
    var brushMode by mutableStateOf(BrushMode.Pen)
    var liquifyMode by mutableStateOf(LiquifyMode.Push)
    /** Clone brush source anchor in document pixels; first tap arms it, following strokes copy from it. */
    var cloneSource by mutableStateOf<Pair<Float, Float>?>(null); private set
    fun resetCloneSource() { cloneSource = null }
    var brushSize by mutableFloatStateOf(28f)
    var brushOpacity by mutableFloatStateOf(1f)
    var brushColor by mutableIntStateOf(0xFFFFFFFF.toInt())
    var fillTolerance by mutableFloatStateOf(24f)
    var fillGlobal by mutableStateOf(false)

    // Krita-style selection (white-on-transparent mask at document size) + eyedropper.
    var selectionShape by mutableStateOf(SelectionShape.Rectangle)
    var selectionMask by mutableStateOf<Bitmap?>(null); private set
    var selectionRect by mutableStateOf<NormRect?>(null); private set
    var selectionBounds by mutableStateOf<NormRect?>(null); private set
    var lassoPoints by mutableStateOf<List<Pair<Float, Float>>>(emptyList()); private set
    var polygonPoints by mutableStateOf<List<Pair<Float, Float>>>(emptyList()); private set
    var selectionCombine by mutableStateOf(SelectionCombine.Replace)
    var selectionBrushSize by mutableFloatStateOf(48f)
    var pickedColor by mutableIntStateOf(0xFFFFFFFF.toInt()); private set
    /** Hair editing (Refine Hair + hair colour) parameters. */
    var hairRefineRadius by mutableFloatStateOf(10f)
    var hairColorStrength by mutableFloatStateOf(0.75f)
    // Internal image clipboard (survives changing image / applying edits, like a desktop editor).
    // Every copy/cut/copy-merged/copy-image pushes an entry into the history shown by the
    // left-hand in-app clipboard shelf, so copied images never depend on the system clipboard.
    private data class SelectionClip(val bitmap: Bitmap, val x: Int, val y: Int)
    private var selectionClip: SelectionClip? = null
    var hasClipboard by mutableStateOf(false); private set
    var clipboardW by mutableIntStateOf(0); private set
    var clipboardH by mutableIntStateOf(0); private set
    var clipboardItems by mutableStateOf<List<ClipboardItem>>(emptyList()); private set
    var clipboardSelectedId by mutableLongStateOf(-1L); private set
    private var nextClipboardId = 1L
    private var clipboardBytes = 0L
    private val maxClipboardItems = 16
    private val maxClipboardBytes = 96L * 1024 * 1024
    private var selectionStartX = 0f
    private var selectionStartY = 0f
    private var quickMinX = 0; private var quickMinY = 0
    private var quickMaxX = 0; private var quickMaxY = 0

    // Krita-style move + gradient tools.
    var movePreviewBitmap by mutableStateOf<Bitmap?>(null); private set
    var moveSelectionOnly by mutableStateOf(true)
    var gradientColorA by mutableIntStateOf(0xFFFFFFFF.toInt())
    var gradientColorB by mutableIntStateOf(0xFF000000.toInt())
    var gradientRadial by mutableStateOf(false)
    private var moveBaseBitmap: Bitmap? = null
    private var moveClipMask: Bitmap? = null
    private var moveLayerId = -1L
    private var moveStartX = 0f
    private var moveStartY = 0f
    private var moveDx = 0
    private var moveDy = 0

    // Text state
    var textValue by mutableStateOf("")
    var textSize by mutableFloatStateOf(56f)
    var textColor by mutableIntStateOf(0xFFFFFFFF.toInt())
    var textBold by mutableStateOf(true)

    // Sticker state
    var stickerShape by mutableStateOf(StickerShape.Circle)
    var stickerEmoji by mutableStateOf<String?>(null)
    var stickerSize by mutableFloatStateOf(120f)
    var stickerRotation by mutableFloatStateOf(0f)
    var stickerColor by mutableIntStateOf(0xFFCBF53F.toInt())
    /** The sticker layer the handles belong to: tap a sticker with the Sticker tool to pick it. */
    var stickerSelectedLayerId by mutableStateOf<Long?>(null); private set
    /** A sticker being moved, scaled or turned: drawn live, baked on release. */
    var stickerLive by mutableStateOf<StickerSpec?>(null); private set
    private var stickerEditBase: StickerSpec? = null
    private var stickerEditLayerId = -1L
    private var stickerDragMode = 0 // 0 none, 1 move, 2 rotate handle, 3 corner scale, 4 pinch
    private var stickerEditStartX = 0f
    private var stickerEditStartY = 0f
    private var stickerLayerNumber = 0

    // Vector shape drawing tool state
    var shapeKind by mutableStateOf(ShapeKind.Rectangle)
    var shapeFilled by mutableStateOf(true)
    var shapeStrokeWidth by mutableFloatStateOf(10f)
    var shapeColor by mutableIntStateOf(0xFFCBF53F.toInt())
    var shapeDrawing by mutableStateOf(false); private set
    var shapeStartX by mutableFloatStateOf(0f); private set
    var shapeStartY by mutableFloatStateOf(0f); private set
    var shapeEndX by mutableFloatStateOf(0f); private set
    var shapeEndY by mutableFloatStateOf(0f); private set
    /** Currently selected editable shape layer (tap a shape while Shape tool is active). */
    var shapeSelectedLayerId by mutableStateOf<Long?>(null); private set
    /** Live edited geometry while dragging a node / moving a selected shape. */
    var shapeLivePreview by mutableStateOf<ShapeSpec?>(null); private set
    private var shapeDragMode = 0 // 0 none, 1 new draft, 2 node drag, 3 move shape
    private var shapeDragHandle = -1
    private var shapeEditBase: ShapeSpec? = null
    private var shapeEditLayerId = -1L
    private var shapeDragStartX = 0f
    private var shapeDragStartY = 0f
    private var shapeLayerNumber = 0

    val selectedShapeLayer: ImageLayer?
        get() = shapeSelectedLayerId?.let { sid ->
            layers.firstOrNull { it.id == sid && it.shape != null && it.visible }
        }

    /** The sticker layer whose box the canvas draws, when the Sticker tool is on. */
    val selectedStickerLayer: ImageLayer?
        get() = stickerSelectedLayerId?.let { sid ->
            layers.firstOrNull { it.id == sid && it.sticker != null && it.visible }
        }

    // PhotoCraft Puppet Warp (editable skeleton pins + ARAP mesh deformation)
    var puppetPins by mutableStateOf<List<PuppetPin>>(emptyList()); private set
    var puppetMode by mutableStateOf(PuppetMode.Normal)
    var puppetDensity by mutableStateOf(PuppetDensity.Normal)
    var puppetPreviewBitmap by mutableStateOf<Bitmap?>(null); private set
    var puppetPreviewLayerId by mutableStateOf(-1L); private set
    var puppetPreviewing by mutableStateOf(false); private set
    private var puppetJob: Job? = null
    private var puppetGeneration = 0
    private var puppetBaseLayerId = -1L

    // Photoshop-style colour channel state
    var activeChannel by mutableStateOf(ColorChannel.Rgb); private set
    var hiddenChannels by mutableStateOf<Set<ColorChannel>>(emptySet()); private set
    var compositeThumb by mutableStateOf<Bitmap?>(null); private set
    var channelThumbs by mutableStateOf<List<Bitmap?>>(listOf(null, null, null)); private set
    private var thumbsJob: Job? = null
    private var thumbsGeneration = 0
    private var curvePencilLastX = -1f

    // Cached colour-isolated view for the selected single channel (composited
    // document at CHANNEL_VIEW_SIDE). Canvas draws this bitmap so every layer,
    // blend mode and pending adjustment preview is reflected without a
    // per-pixel filter on the UI thread.
    var channelViewBitmap by mutableStateOf<Bitmap?>(null); private set
    var channelViewChannel by mutableStateOf(ColorChannel.Rgb); private set
    private var channelViewJob: Job? = null
    private var channelViewGeneration = 0

    // AI erase brush state
    var eraseMode by mutableStateOf(EraseMode.SmartFill)
    var eraseBrushSize by mutableFloatStateOf(40f)
    var hasEraseMask by mutableStateOf(false); private set
    private var eraseMaskBitmap: Bitmap? = null
    private var eraseMaskCanvas: Canvas? = null
    private var eraseMaskPaint: Paint? = null
    private var eraseLastX = 0f
    private var eraseLastY = 0f
    private var eraseActive = false

    // Channel-aware live stroke state (single-channel editing)
    private var strokeChannelMode = false
    private var strokeChannelBase: Bitmap? = null
    private var strokeChannelWorking: Bitmap? = null
    private var strokeChannelMask: Bitmap? = null
    private var strokeChannelCanvas: Canvas? = null
    private var strokeChannelPaint: Paint? = null
    private var strokeChannelValue = 0
    private var strokeChannelOpacity = 1f
    private var strokeChannelWidth = 1f

    private var nextLayerId = 1L
    private var layerNumber = 0
    private val undoStack = ArrayDeque<Snapshot>()
    private val redoStack = ArrayDeque<Snapshot>()
    private var previewJob: Job? = null
    private var previewGeneration = 0

    // Live stroke state
    private var strokeLayerIdx = -1
    private var strokeCanvas: Canvas? = null
    private var strokePaint: Paint? = null
    private var strokeLastX = 0f
    private var strokeLastY = 0f
    private var strokeActive = false

    // Advanced Krita brush stroke (clone/heal/smudge/dodge/burn/liquify) state.
    private var advSrc: Bitmap? = null
    private var advWorking: Bitmap? = null
    private var advStartX = 0f
    private var advStartY = 0f
    private var advLastX = 0f
    private var advLastY = 0f

    // Magnetic selection vertices, normalised to document size.
    var magneticPoints by mutableStateOf<List<Pair<Float, Float>>>(emptyList()); private set

    // Animation timeline: flattened frames captured from the document, selectable and exportable.
    var timelineVisible by mutableStateOf(false)
    var animationFrames by mutableStateOf<List<Bitmap>>(emptyList()); private set
    var animationFrameIndex by mutableIntStateOf(-1); private set
    var animationPlaying by mutableStateOf(false)

    val selectedLayer: ImageLayer?
        get() = layers.firstOrNull { it.id == selectedId }

    val canUndo: Boolean get() = undoStack.isNotEmpty()
    val canRedo: Boolean get() = redoStack.isNotEmpty()

    init {
        MeasuredColorTables.ensureLoadedFromAndroidAssets { name ->
            try { context.assets.open(name) } catch (_: Throwable) { null }
        }
    }

    private fun bump() { revision += 1 }

    fun clearMessage() { message = null }

    // ---- loading ---------------------------------------------------------

    fun loadImage(uri: Uri) {
        if (loading) return
        loading = true
        message = null
        scope.launch {
            val decoded = withContext(Dispatchers.IO) {
                try { decodeBitmap(context, uri, MAX_DOC_SIDE) } catch (_: Throwable) { null }
            }
            loading = false
            if (decoded == null) {
                message = context.getString(R.string.imageEditor_openFailed)
            } else {
                setDocument(decoded)
            }
        }
    }

    private fun setDocument(bitmap: Bitmap) {
        discardPreview()
        undoStack.clear()
        redoStack.clear()
        updateHistoryCounts()
        layerNumber = 0
        shapeLayerNumber = 0
        shapeSelectedLayerId = null
        shapeLivePreview = null
        shapeDrawing = false
        shapeDragMode = 0
        shapeEditBase = null
        cancelPuppet()
        nextLayerId = 1L
        val base = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_background),
            bitmap = bitmap,
        )
        layers = listOf(base)
        selectedId = base.id
        docW = bitmap.width
        docH = bitmap.height
        val previousOriginal = originalBitmap
        originalBitmap = try { bitmap.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null }
        if (previousOriginal != null && previousOriginal !== originalBitmap && !previousOriginal.isRecycled) previousOriginal.recycle()
        comparing = false
        cropRect = NormRect()
        cropAspect = CropAspect.Free
        perspectiveActive = false
        perspectiveCorners = defaultPerspectiveCorners()
        activeChannel = ColorChannel.Rgb
        hiddenChannels = emptySet()
        clearChannelView()
        compositeThumb = null
        channelThumbs = listOf(null, null, null)
        clearEraseMaskInternal()
        clearSelectionInternal()
        hasImage = true
        documentSerial += 1
        bump()
    }

    // ---- history ---------------------------------------------------------

    private fun snapshot() = Snapshot(docW, docH, layers.toList(), selectedId)

    private fun pushUndo() {
        undoStack.addLast(snapshot())
        while (undoStack.size > MAX_HISTORY) undoStack.removeFirst()
        redoStack.clear()
        updateHistoryCounts()
    }

    private fun updateHistoryCounts() {
        undoCount = undoStack.size
        redoCount = redoStack.size
    }

    fun undo() {
        if (busy) return
        val snap = undoStack.removeLastOrNull() ?: return
        discardPreview()
        clearEraseMaskInternal()
        redoStack.addLast(snapshot())
        restore(snap)
    }

    fun redo() {
        if (busy) return
        val snap = redoStack.removeLastOrNull() ?: return
        discardPreview()
        clearEraseMaskInternal()
        undoStack.addLast(snapshot())
        restore(snap)
        updateHistoryCounts()
    }

    private fun restore(s: Snapshot) {
        layers = s.layers
        selectedId = s.selectedId
        docW = s.docW
        docH = s.docH
        cropRect = NormRect()
        cropAspect = CropAspect.Free
        perspectiveActive = false
        perspectiveCorners = defaultPerspectiveCorners()
        cancelFreeTransformInternal(clearState = true)
        clearSelectionInternal()
        shapeLivePreview = null
        shapeDrawing = false
        shapeDragMode = 0
        shapeEditBase = null
        shapeEditLayerId = -1L
        shapeSelectedLayerId = layers.firstOrNull { it.id == selectedId && it.shape != null }?.id
        stickerSelectedLayerId = layers.firstOrNull { it.id == selectedId && it.sticker != null }?.id
        stickerLive = null
        stickerEditBase = null
        stickerEditLayerId = -1L
        stickerDragMode = 0
        resetPuppetState()
        updateHistoryCounts()
        bump()
    }

    // ---- layer helpers ---------------------------------------------------

    private fun replaceLayer(index: Int, layer: ImageLayer) {
        val list = layers.toMutableList()
        if (index !in list.indices) return
        list[index] = layer
        layers = list
        bump()
    }

    private fun replaceLayerBitmapById(id: Long, bitmap: Bitmap) {
        val idx = layers.indexOfFirst { it.id == id }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(bitmap = bitmap))
    }

    private fun selectOrLast() {
        if (layers.none { it.id == selectedId }) selectedId = layers.lastOrNull()?.id ?: -1L
    }

    fun selectLayer(id: Long) {
        if (busy) return
        if (layers.any { it.id == id }) {
            discardPreview()
            cancelShapeInteraction()
            resetPuppetState()
            selectedId = id
            validShapeSelection()
        }
    }

    fun addLayer() {
        if (!hasImage || busy) return
        discardPreview()
        pushUndo()
        layerNumber += 1
        val bmp = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        val layer = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_defaultName, layerNumber),
            bitmap = bmp,
        )
        val list = layers.toMutableList()
        val at = (list.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: (list.size - 1)) + 1
        list.add(at.coerceIn(0, list.size), layer)
        layers = list
        selectedId = layer.id
        shapeSelectedLayerId = null
        bump()
    }

    fun duplicateLayer() {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        discardPreview()
        pushUndo()
        val src = layers[idx]
        val copy = ImageLayer(
            id = nextLayerId++,
            name = src.name + " " + context.getString(R.string.imageEditor_layers_duplicate),
            bitmap = src.bitmap.copy(Bitmap.Config.ARGB_8888, true),
            visible = src.visible,
            opacity = src.opacity,
            blend = src.blend,
            shape = src.shape,
        )
        val list = layers.toMutableList()
        list.add(idx + 1, copy)
        layers = list
        selectedId = copy.id
        validShapeSelection()
        bump()
    }

    fun deleteLayer() {
        if (!hasImage || busy) return
        if (layers.size <= 1) {
            message = context.getString(R.string.imageEditor_layers_onlyOne)
            return
        }
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        discardPreview()
        pushUndo()
        val list = layers.toMutableList()
        val removedId = list[idx].id
        list.removeAt(idx)
        layers = list
        selectedId = list[(idx - 1).coerceIn(0, list.size - 1)].id
        if (shapeSelectedLayerId == removedId) shapeSelectedLayerId = null
        if (stickerSelectedLayerId == removedId) stickerSelectedLayerId = null
        if (stickerEditLayerId == removedId) cancelStickerDrag()
        if (shapeEditLayerId == removedId) cancelShapeInteraction()
        bump()
    }

    fun clearLayer() {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        discardPreview()
        pushUndo()
        val empty = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        replaceLayer(idx, layers[idx].copy(bitmap = empty, shape = null))
        if (shapeSelectedLayerId == layers[idx].id) shapeSelectedLayerId = null
    }

    /** Krita-style layer transform: flips / rotation / scaling of only the selected layer. */
    fun transformSelectedLayer(op: LayerTransformOp) {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        discardPreview()
        clearEraseMaskInternal()
        pushUndo()
        val src = layers[idx].bitmap
        val layerId = layers[idx].id
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val out = withContext(Dispatchers.Default) { transformLayerBitmap(src, op) }
            withContext(Dispatchers.Main) {
                replaceLayerBitmapById(layerId, out)
                bump()
            }
        }
    }

    fun mergeDown() {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx <= 0) return
        discardPreview()
        pushUndo()
        val upper = layers[idx]
        val lower = layers[idx - 1]
        val merged = lower.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(merged)
        if (upper.visible) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (upper.opacity.coerceIn(0f, 1f) * 255f).toInt()
                xfermode = blendXfermode(upper.blend)
            }
            canvas.drawBitmap(upper.bitmap, 0f, 0f, p)
        }
        val mergedLayer = lower.copy(bitmap = merged, opacity = 1f, blend = LayerBlend.Normal)
        val list = layers.toMutableList()
        list[idx - 1] = mergedLayer
        list.removeAt(idx)
        layers = list
        selectedId = mergedLayer.id
        bump()
    }

    fun moveLayer(up: Boolean) {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        val to = if (up) idx + 1 else idx - 1
        if (to !in layers.indices) return
        discardPreview()
        pushUndo()
        val list = layers.toMutableList()
        val item = list.removeAt(idx)
        list.add(to, item)
        layers = list
        bump()
    }

    fun toggleLayerVisibility(id: Long) {
        if (busy) return
        val idx = layers.indexOfFirst { it.id == id }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(visible = !layers[idx].visible))
    }

    fun setLayerOpacity(value: Float) {
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(opacity = value.coerceIn(0f, 1f)))
    }

    fun setLayerBlend(blend: LayerBlend) {
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(blend = blend))
    }

    fun setLayerStyle(style: LayerStyle) {
        if (busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(style = style))
    }

    // ---- Krita magnetic selection ---------------------------------------

    fun addMagneticPoint(x: Float, y: Float) {
        if (!hasImage || busy) return
        val nx = (x / docW).coerceIn(0f, 1f); val ny = (y / docH).coerceIn(0f, 1f)
        val pts = magneticPoints
        if (pts.size >= 3) {
            val first = pts.first()
            val cdx = (nx - first.first) * docW; val cdy = (ny - first.second) * docH
            if (cdx * cdx + cdy * cdy <= 18f * 18f) { finishMagneticSelection(); return }
        }
        if (pts.isEmpty()) { magneticPoints = listOf(nx to ny); bump(); return }
        val src = layers.firstOrNull { it.id == selectedId }?.bitmap ?: flattenDocument(false)
        val last = pts.last()
        val refined = magneticRefineSegment(
            src, last.first * docW, last.second * docH, nx * docW, ny * docH,
            search = 5, steps = 20,
        ).drop(1).map { (px, py) -> (px / docW).coerceIn(0f, 1f) to (py / docH).coerceIn(0f, 1f) }
        magneticPoints = pts + refined
        bump()
    }

    fun finishMagneticSelection() {
        if (!hasImage || busy) return
        val pts = magneticPoints
        magneticPoints = emptyList()
        if (pts.size < 3) { bump(); return }
        val mask = buildLassoSelectionMask(docW, docH, pts)
        val bounds = selectionMaskBounds(mask)
        if (bounds == null) { mask.recycle(); bump(); return }
        setSelectionMask(mask, bounds)
    }

    fun cancelMagnetic() {
        if (magneticPoints.isEmpty()) return
        magneticPoints = emptyList(); bump()
    }

    // ---- Krita animation timeline ---------------------------------------

    fun toggleTimeline() { timelineVisible = !timelineVisible; if (!timelineVisible) animationPlaying = false }

    /** Captures the current flattened canvas as a new animation frame. */
    fun captureAnimationFrame(): Int {
        if (!hasImage) return -1
        val frame = flattenDocument(false)
        val list = animationFrames + frame
        animationFrames = list
        animationFrameIndex = list.lastIndex
        message = context.getString(R.string.imageEditor_anim_frameAdded, list.size)
        bump()
        return animationFrameIndex
    }

    /** Shows a stored frame in the document editor (for touch-ups or playback). */
    fun showAnimationFrame(index: Int) {
        val list = animationFrames
        if (index !in list.indices) return
        val frame = list[index]
        if (frame.isRecycled) return
        animationFrameIndex = index
        val base = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_anim_frameName, index + 1),
            bitmap = frame.copy(Bitmap.Config.ARGB_8888, true),
        )
        layers = listOf(base)
        selectedId = base.id
        docW = frame.width; docH = frame.height
        clearSelectionInternal()
        bump()
    }

    fun deleteAnimationFrame(index: Int) {
        val list = animationFrames.toMutableList()
        if (index !in list.indices) return
        val removed = list.removeAt(index)
        if (removed !== animationFrames.getOrNull(animationFrameIndex) && !removed.isRecycled) removed.recycle()
        animationFrames = list
        animationFrameIndex = (index - 1).coerceAtMost(list.lastIndex)
        bump()
    }

    fun animationApngBytes(delayMs: Int): ByteArray? {
        val frames = animationFrames
        if (frames.isEmpty()) return null
        return try { ApngCodec.encode(frames, delayMs) } catch (_: Throwable) { null }
    }

    /** Encodes the timeline as a looping GIF89a animation. */
    fun animationGifBytes(delayMs: Int): ByteArray? {
        val frames = animationFrames
        if (frames.isEmpty()) return null
        return try { encodeAnimatedGif(frames, delayMs) } catch (_: Throwable) { null }
    }

    /** Creates timeline frames from the visible layers (each layer isolated, top-to-bottom order). */
    fun makeAnimationFramesFromLayers(): Int {
        if (!hasImage || busy) return 0
        val visible = layers.filter { it.visible && it.opacity > 0f }
        if (visible.isEmpty()) return 0
        val frames = visible.map { layer ->
            val bmp = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (layer.opacity.coerceIn(0f, 1f) * 255f).toInt()
            }
            Canvas(bmp).drawBitmap(layer.bitmap, 0f, 0f, paint)
            bmp
        }
        animationFrames = frames
        animationFrameIndex = 0
        animationPlaying = false
        message = context.getString(R.string.imageEditor_anim_framesFromLayersDone, frames.size)
        bump()
        return frames.size
    }

    // ---- Krita-style selection, bucket fill and eyedropper -----------------

    private fun clearSelectionInternal() {
        val old = selectionMask
        selectionMask = null
        selectionRect = null
        selectionBounds = null
        lassoPoints = emptyList()
        polygonPoints = emptyList()
        cancelMove()
        if (old != null && !old.isRecycled) old.recycle()
    }

    private fun setSelectionMask(mask: Bitmap?, bounds: NormRect?) {
        val old = selectionMask
        var result = mask
        var resultBounds = bounds
        if (mask != null && old != null && selectionCombine != SelectionCombine.Replace && !old.isRecycled) {
            result = combineSelectionMasks(old, mask, selectionCombine)
            if (mask !== result && !mask.isRecycled) mask.recycle()
            resultBounds = selectionMaskBounds(result)
        }
        if (result != null && resultBounds == null) {
            result.recycle()
            result = null
        }
        selectionMask = result
        selectionBounds = resultBounds
        if (old != null && old !== result && !old.isRecycled) old.recycle()
        bump()
    }

    // ---- Krita lasso / magic wand ---------------------------------------

    fun beginLasso(x: Float, y: Float) {
        if (!hasImage || busy) return
        lassoPoints = listOf((x / docW).coerceIn(0f, 1f) to (y / docH).coerceIn(0f, 1f))
    }

    fun dragLasso(x: Float, y: Float) {
        if (!hasImage || busy || lassoPoints.isEmpty()) return
        val nx = (x / docW).coerceIn(0f, 1f)
        val ny = (y / docH).coerceIn(0f, 1f)
        val last = lassoPoints.last()
        val minStep = 2.5f / max(docW, docH).coerceAtLeast(1)
        if (abs(nx - last.first) < minStep && abs(ny - last.second) < minStep) return
        lassoPoints = lassoPoints + (nx to ny)
    }

    fun endLasso() {
        if (!hasImage || busy) return
        val pts = lassoPoints
        lassoPoints = emptyList()
        if (pts.size < 3) {
            bump()
            return
        }
        val mask = buildLassoSelectionMask(docW, docH, pts)
        val bounds = selectionMaskBounds(mask)
        if (bounds == null) {
            mask.recycle()
            bump()
            return
        }
        setSelectionMask(mask, bounds)
    }

    fun cancelLasso() {
        if (lassoPoints.isEmpty()) return
        lassoPoints = emptyList()
        bump()
    }

    /** Polygon selection: each tap adds a vertex (document pixels); tapping near the first closes it. */
    fun addPolygonPoint(x: Float, y: Float) {
        if (!hasImage || busy) return
        val nx = (x / docW).coerceIn(0f, 1f)
        val ny = (y / docH).coerceIn(0f, 1f)
        val pts = polygonPoints
        if (pts.size >= 3) {
            val first = pts.first()
            val closeDx = (nx - first.first) * docW
            val closeDy = (ny - first.second) * docH
            if (closeDx * closeDx + closeDy * closeDy <= 18f * 18f) {
                finishPolygonSelection()
                return
            }
        }
        polygonPoints = pts + (nx to ny)
        bump()
    }

    fun finishPolygonSelection() {
        if (!hasImage || busy) return
        val pts = polygonPoints
        polygonPoints = emptyList()
        if (pts.size < 3) { bump(); return }
        val mask = buildLassoSelectionMask(docW, docH, pts)
        val bounds = selectionMaskBounds(mask)
        if (bounds == null) { mask.recycle(); bump(); return }
        setSelectionMask(mask, bounds)
    }

    fun cancelPolygon() {
        if (polygonPoints.isEmpty()) return
        polygonPoints = emptyList()
        bump()
    }

    /** Magic wand: selects pixels similar to the tapped colour on the active layer. */
    fun selectSimilarColorAt(x: Float, y: Float): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val bmp = layers[idx].bitmap
        val px = x.roundToInt().coerceIn(0, bmp.width - 1)
        val py = y.roundToInt().coerceIn(0, bmp.height - 1)
        val mask = selectSimilarColorMask(
            bmp, px, py, fillTolerance.roundToInt(), contiguous = !fillGlobal, existing = null,
        ) ?: return false
        val bounds = selectionMaskBounds(mask) ?: NormRect()
        setSelectionMask(mask, bounds)
        return true
    }

    /** Quick-select brush (Krita selection brush): paint a soft-edged selection mask by dragging. */
    fun beginQuickSelection(x: Float, y: Float) {
        if (!hasImage || busy) return
        val old = selectionMask
        val oldBounds = selectionBounds
        val replace = selectionCombine == SelectionCombine.Replace || selectionCombine == SelectionCombine.Intersect || old == null
        val work = if (replace) {
            Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        } else {
            old!!.copy(Bitmap.Config.ARGB_8888, true)
        }
        if (replace) {
            quickMinX = docW; quickMinY = docH; quickMaxX = -1; quickMaxY = -1
        } else {
            quickMinX = ((oldBounds?.left ?: 0f) * docW).roundToInt().coerceIn(0, docW)
            quickMinY = ((oldBounds?.top ?: 0f) * docH).roundToInt().coerceIn(0, docH)
            quickMaxX = ((oldBounds?.right ?: 0f) * docW).roundToInt().coerceIn(0, docW)
            quickMaxY = ((oldBounds?.bottom ?: 0f) * docH).roundToInt().coerceIn(0, docH)
        }
        selectionMask = work
        selectionRect = null
        selectionBounds = null
        if (old != null && old !== work && !old.isRecycled) old.recycle()
        quickPaintSelectionAt(x, y)
    }

    fun dragQuickSelection(x: Float, y: Float) {
        if (!hasImage || busy) return
        quickPaintSelectionAt(x, y)
    }

    private fun quickPaintSelectionAt(x: Float, y: Float) {
        val mask = selectionMask ?: return
        val cx = x.coerceIn(0f, docW.toFloat())
        val cy = y.coerceIn(0f, docH.toFloat())
        val radius = (selectionBrushSize * 0.5f).coerceIn(2f, 512f)
        val add = selectionCombine != SelectionCombine.Subtract
        paintSelectionBrush(mask, cx, cy, radius, add)
        quickMinX = minOf(quickMinX, (cx - radius).roundToInt()).coerceAtLeast(0)
        quickMinY = minOf(quickMinY, (cy - radius).roundToInt()).coerceAtLeast(0)
        quickMaxX = maxOf(quickMaxX, (cx + radius).roundToInt()).coerceAtMost(docW)
        quickMaxY = maxOf(quickMaxY, (cy + radius).roundToInt()).coerceAtMost(docH)
        if (quickMaxX > quickMinX && quickMaxY > quickMinY) {
            selectionBounds = NormRect(
                quickMinX.toFloat() / docW, quickMinY.toFloat() / docH,
                quickMaxX.toFloat() / docW, quickMaxY.toFloat() / docH,
            )
        }
        bump()
    }

    fun endQuickSelection() {
        if (!hasImage || busy) return
        val mask = selectionMask ?: return
        val bounds = selectionMaskBounds(mask)
        if (bounds == null) {
            clearSelectionInternal()
        } else {
            selectionBounds = bounds
        }
        bump()
    }

    fun selectOpaque(threshold: Float = 0.5f): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val mask = opaqueSelectionMask(layers[idx].bitmap, threshold) ?: return false
        val bounds = selectionMaskBounds(mask) ?: run { mask.recycle(); return false }
        setSelectionMask(mask, bounds)
        return true
    }

    fun clearSelection() {
        if (busy) return
        if (selectionMask == null && selectionRect == null) return
        clearSelectionInternal()
        bump()
    }

    fun beginSelection(x: Float, y: Float) {
        if (!hasImage || busy) return
        selectionStartX = (x / docW).coerceIn(0f, 1f)
        selectionStartY = (y / docH).coerceIn(0f, 1f)
        selectionRect = NormRect(selectionStartX, selectionStartY, selectionStartX, selectionStartY)
    }

    fun dragSelection(x: Float, y: Float) {
        if (!hasImage || busy || selectionRect == null) return
        val nx = (x / docW).coerceIn(0f, 1f)
        val ny = (y / docH).coerceIn(0f, 1f)
        val l = minOf(selectionStartX, nx)
        val r = maxOf(selectionStartX, nx)
        val t = minOf(selectionStartY, ny)
        val b = maxOf(selectionStartY, ny)
        selectionRect = NormRect(l, t, r, b)
    }

    fun endSelection() {
        if (!hasImage || busy) return
        val rect = selectionRect ?: return
        selectionRect = null
        if (rect.width < 1f / docW.coerceAtLeast(1) || rect.height < 1f / docH.coerceAtLeast(1)) {
            bump()
            return
        }
        val shape = if (selectionShape == SelectionShape.Ellipse) SelectionShape.Ellipse else SelectionShape.Rectangle
        val mask = buildSelectionMask(docW, docH, rect.left, rect.top, rect.right, rect.bottom, shape)
        setSelectionMask(mask, rect)
    }

    /** Smart subject selection on the active layer (border-colour matting with feather). */
    fun selectSubject(): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val mask = subjectSelectionMask(layers[idx].bitmap, fillTolerance.roundToInt().coerceAtLeast(24), 2) ?: return false
        val bounds = selectionMaskBounds(mask)
        if (bounds == null) { mask.recycle(); return false }
        val saved = selectionCombine
        selectionCombine = SelectionCombine.Replace
        setSelectionMask(mask, bounds)
        selectionCombine = saved
        return true
    }

    /** Refine Hair: selects the subject if needed, then refines the boundary with colour-line matting. */
    fun refineHairSelection(): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        var base = selectionMask
        if (base == null) {
            if (!selectSubject()) {
                message = context.getString(R.string.imageEditor_hair_noSelection)
                return false
            }
            base = selectionMask
        }
        base ?: return false
        val refined = refineHairMask(layers[idx].bitmap, base, hairRefineRadius.roundToInt()) ?: run {
            message = context.getString(R.string.imageEditor_hair_failed)
            return false
        }
        val bounds = selectionMaskBounds(refined)
        if (bounds == null) {
            refined.recycle()
            message = context.getString(R.string.imageEditor_hair_failed)
            return false
        }
        val saved = selectionCombine
        selectionCombine = SelectionCombine.Replace
        setSelectionMask(refined, bounds)
        selectionCombine = saved
        message = context.getString(R.string.imageEditor_hair_refined)
        return true
    }

    /** Hair colour: Photoshop Color blend (target hue/saturation, original strand luminosity) inside the selection. */
    fun recolorHair(): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        if (selectionMask == null && !refineHairSelection()) return false
        val mask = selectionMask ?: return false
        discardPreview()
        clearEraseMaskInternal()
        val layer = layers[idx]
        val updated = recolorHairBitmap(layer.bitmap, mask, brushColor, hairColorStrength) ?: return false
        pushUndo()
        replaceLayer(idx, layer.copy(bitmap = updated, shape = null))
        message = context.getString(R.string.imageEditor_hair_colored)
        bump()
        return true
    }

    /** Grows, shrinks or feathers the active selection mask by [radius] pixels. */
    /** Neural subject selection: runs ML Kit selfie/subject segmentation on the flattened canvas. */
    fun selectAiSubject() {
        if (!hasImage || busy) return
        busy = true
        busyText = context.getString(R.string.imageEditor_select_aiRunning)
        scope.launch {
            try {
                val flat = flattenDocument(false)
                val segmented = withContext(Dispatchers.IO) { MlKitTools.segmentSubject(flat) }
                if (segmented != null) {
                    val w = segmented.width; val h = segmented.height
                    val pixels = IntArray(w * h)
                    segmented.getPixels(pixels, 0, w, 0, 0, w, h)
                    val mask = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val maskPixels = IntArray(w * h) { i ->
                        val a = (android.graphics.Color.alpha(pixels[i]))
                        (a shl 24) or 0x00FFFFFF
                    }
                    mask.setPixels(maskPixels, 0, w, 0, 0, w, h)
                    val bounds = selectionMaskBounds(mask)
                    if (bounds != null) setSelectionMask(mask, bounds) else { mask.recycle(); message = context.getString(R.string.imageEditor_select_aiEmpty) }
                } else {
                    message = context.getString(R.string.imageEditor_select_aiEmpty)
                }
            } catch (_: Throwable) {
                message = context.getString(R.string.imageEditor_select_aiEmpty)
            } finally {
                busy = false; busyText = null
            }
        }
    }

    fun editSelectionMask(radius: Int, mode: SelectionModeEdit): Boolean {
        if (!hasImage || busy) return false
        val old = selectionMask ?: return false
        val updated = modifySelectionMask(old, radius, mode)
        val bounds = selectionMaskBounds(updated)
        selectionMask = if (bounds == null) null else updated
        selectionBounds = bounds
        if (updated !== old && !old.isRecycled) old.recycle()
        if (bounds == null && !updated.isRecycled) updated.recycle()
        bump()
        return true
    }

    fun selectAll() {
        if (!hasImage || busy) return
        val old = selectionMask
        val mask = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        mask.eraseColor(Color.WHITE)
        selectionMask = mask
        selectionBounds = NormRect()
        if (old != null && old !== mask && !old.isRecycled) old.recycle()
        bump()
    }

    fun invertSelection() {
        if (!hasImage || busy) return
        val old = selectionMask
        if (old == null) {
            selectAll()
            return
        }
        val inverted = invertMask(old)
        selectionMask = inverted
        selectionBounds = selectionMaskBounds(inverted) ?: NormRect()
        if (!old.isRecycled) old.recycle()
        bump()
    }

    private fun selectedLayerIndex(): Int = layers.indexOfFirst { it.id == selectedId }

    fun fillSelection() {
        if (!hasImage || busy) return
        val mask = selectionMask ?: return
        val idx = selectedLayerIndex(); if (idx < 0) return
        discardPreview()
        clearEraseMaskInternal()
        pushUndo()
        val updated = layers[idx].bitmap.copy(Bitmap.Config.ARGB_8888, true)
        fillMasked(updated, brushColor, mask)
        replaceLayer(idx, layers[idx].copy(bitmap = updated))
    }

    fun eraseSelectionPixels() {
        if (!hasImage || busy) return
        val mask = selectionMask ?: return
        val idx = selectedLayerIndex(); if (idx < 0) return
        discardPreview()
        clearEraseMaskInternal()
        pushUndo()
        val updated = layers[idx].bitmap.copy(Bitmap.Config.ARGB_8888, true)
        eraseMasked(updated, mask)
        replaceLayer(idx, layers[idx].copy(bitmap = updated))
    }

    /** Krita's "copy selected area to a new layer". */
    fun copySelectionToLayer() {
        if (!hasImage || busy) return
        val mask = selectionMask ?: return
        val idx = selectedLayerIndex(); if (idx < 0) return
        discardPreview()
        pushUndo()
        val copy = copyMasked(layers[idx].bitmap, mask)
        val layer = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_selectionName),
            bitmap = copy,
        )
        val list = layers.toMutableList()
        list.add(idx + 1, layer)
        layers = list
        selectedId = layer.id
        bump()
    }

    fun cropToSelection() {
        if (!hasImage || busy) return
        val bounds = selectionBounds ?: selectionMaskBounds(selectionMask ?: return) ?: return
        cropAspect = CropAspect.Free
        cropRect = bounds
        applyCrop()
    }

    // ---- selection clipboard: copy / cut / merged copy / paste -----------

    /** Copies the selected pixels of the active layer into the internal clipboard. */
    fun copySelection(): Boolean = copySelectionInternal(merged = false, cut = false)

    /** Cuts the selected pixels from the active layer (kept in the clipboard). */
    fun cutSelection(): Boolean = copySelectionInternal(merged = false, cut = true)

    /** Copies the selected pixels of the flattened visible composite (Copy Merged). */
    fun copyMergedSelection(): Boolean = copySelectionInternal(merged = true, cut = false)

    /** Copies the whole flattened image into the in-app clipboard as a 0,0-anchored entry. */
    fun copyDocumentToClipboard(): Boolean {
        if (!hasImage || busy) return false
        val flat = flattenDocument(false)
        val copy = flat.copy(Bitmap.Config.ARGB_8888, true)
        if (flat !== copy && !flat.isRecycled) flat.recycle()
        addClipboardItem(copy, 0, 0)
        message = context.getString(R.string.imageEditor_clipboard_copiedImage, "${copy.width} × ${copy.height}")
        bump()
        return true
    }

    /** Adds an image to the clipboard history and makes it the active paste target. */
    private fun addClipboardItem(copy: Bitmap, x: Int, y: Int) {
        val item = ClipboardItem(nextClipboardId++, copy, x, y)
        val all = listOf(item) + clipboardItems
        val kept = ArrayList<ClipboardItem>(minOf(all.size, maxClipboardItems))
        var bytes = 0L
        for (it in all) {
            if (kept.size >= maxClipboardItems) break
            val b = it.bitmap.byteCount.toLong()
            // Always keep the newest entry, even if a single full-document image exceeds the cap.
            if (kept.isNotEmpty() && bytes + b > maxClipboardBytes) break
            kept += it
            bytes += b
        }
        clipboardItems = kept
        clipboardBytes = bytes
        selectClipboardItemInternal(item)
    }

    private fun selectClipboardItemInternal(item: ClipboardItem) {
        selectionClip = SelectionClip(item.bitmap, item.x, item.y)
        clipboardSelectedId = item.id
        hasClipboard = !item.bitmap.isRecycled
        clipboardW = item.bitmap.width
        clipboardH = item.bitmap.height
    }

    /** Picks an older clipboard entry as the active paste source. */
    fun selectClipboardItem(id: Long): Boolean {
        val item = clipboardItems.firstOrNull { it.id == id } ?: return false
        if (item.bitmap.isRecycled) return false
        selectClipboardItemInternal(item)
        bump()
        return true
    }

    /** Removes one entry from the history; the newest remaining entry becomes active. */
    fun deleteClipboardItem(id: Long) {
        val remaining = clipboardItems.filter { it.id != id }
        clipboardItems = remaining
        clipboardBytes = remaining.sumOf { it.bitmap.byteCount.toLong() }
        if (clipboardSelectedId == id) {
            val next = remaining.firstOrNull()
            if (next != null && !next.bitmap.isRecycled) selectClipboardItemInternal(next)
            else {
                selectionClip = null; clipboardSelectedId = -1L; hasClipboard = false
                clipboardW = 0; clipboardH = 0
            }
        }
        bump()
    }

    fun clearClipboardHistory() {
        clipboardItems = emptyList()
        clipboardBytes = 0L
        selectionClip = null
        clipboardSelectedId = -1L
        hasClipboard = false
        clipboardW = 0; clipboardH = 0
        bump()
    }

    private fun copySelectionInternal(merged: Boolean, cut: Boolean): Boolean {
        if (!hasImage || busy) return false
        val mask = selectionMask ?: return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val bounds = selectionBounds ?: selectionMaskBounds(mask) ?: return false
        val layerBitmap = layers[idx].bitmap
        val flat = if (merged) flattenDocument(false) else null
        val source = flat ?: layerBitmap
        val copy = copyMaskedCrop(source, mask, bounds)
        if (flat != null && flat !== layerBitmap && !flat.isRecycled) flat.recycle()
        if (copy == null) return false
        val x = (bounds.left * docW).roundToInt().coerceIn(0, docW)
        val y = (bounds.top * docH).roundToInt().coerceIn(0, docH)
        addClipboardItem(copy, x, y)
        if (cut) {
            discardPreview()
            clearEraseMaskInternal()
            pushUndo()
            val updated = layerBitmap.copy(Bitmap.Config.ARGB_8888, true)
            eraseMasked(updated, mask)
            replaceLayer(idx, layers[idx].copy(bitmap = updated))
        }
        message = context.getString(
            when {
                cut -> R.string.imageEditor_select_cutDone
                merged -> R.string.imageEditor_select_copyMergedDone
                else -> R.string.imageEditor_select_copyDone
            },
            "${copy.width} × ${copy.height}",
        )
        bump()
        return true
    }

    /** Pastes a specific history entry (centred unless [inPlace]); returns false if missing. */
    fun pasteClipboardItem(id: Long, inPlace: Boolean = false): Boolean {
        if (!selectClipboardItem(id)) return false
        return pasteClipboard(inPlace)
    }

    /**
     * Pastes the internal clipboard as a new transparent layer above the active layer.
     * [inPlace] restores the copied document position; otherwise the block is centred.
     * Rows/columns outside the document are clipped, like Photoshop's paste into a smaller doc.
     */
    fun pasteClipboard(inPlace: Boolean = true): Boolean {
        if (!hasImage || busy) return false
        val clip = activeClip() ?: return false
        val destX = if (inPlace) clip.x else (docW - clip.bitmap.width) / 2
        val destY = if (inPlace) clip.y else (docH - clip.bitmap.height) / 2
        return pasteClipAt(clip, destX, destY)
    }

    /**
     * Pastes the active clipboard entry centred on document point ([docX], [docY]).
     * Used by the "paste anywhere" canvas placement mode and the clipboard shelf.
     */
    fun pasteClipboardAt(docX: Float, docY: Float): Boolean {
        if (!hasImage || busy) return false
        val clip = activeClip() ?: return false
        val destX = docX.roundToInt() - clip.bitmap.width / 2
        val destY = docY.roundToInt() - clip.bitmap.height / 2
        return pasteClipAt(clip, destX, destY)
    }

    private fun activeClip(): SelectionClip? {
        val clip = selectionClip ?: return null
        if (clip.bitmap.isRecycled) {
            selectionClip = null; hasClipboard = false
            return null
        }
        return clip
    }

    private fun pasteClipAt(clip: SelectionClip, destX: Int, destY: Int): Boolean {
        val idx = selectedLayerIndex()
        discardPreview()
        clearEraseMaskInternal()
        cancelMove()
        clearSelectionInternal()
        cancelFreeTransformInternal(clearState = true)
        val pasted = placeBitmapOnCanvas(clip.bitmap, docW, docH, destX, destY)
        pushUndo()
        val layer = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_pasteName),
            bitmap = pasted,
        )
        val list = layers.toMutableList()
        val at = (if (idx >= 0) idx + 1 else list.size).coerceIn(0, list.size)
        list.add(at, layer)
        layers = list
        selectedId = layer.id
        message = context.getString(R.string.imageEditor_select_pasted, "${clip.bitmap.width} × ${clip.bitmap.height}")
        bump()
        return true
    }

    // ---- Krita move tool / gradient tool --------------------------------

    private fun cancelMove() {
        val preview = movePreviewBitmap
        movePreviewBitmap = null
        if (preview != null && preview !== layers.firstOrNull { it.id == moveLayerId }?.bitmap && !preview.isRecycled) preview.recycle()
        val base = moveBaseBitmap
        if (base != null && base !== preview && !base.isRecycled) base.recycle()
        moveBaseBitmap = null
        moveClipMask = null
        moveLayerId = -1L
        moveDx = 0
        moveDy = 0
    }

    fun beginMove(x: Float, y: Float) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        cancelMove()
        val idx = selectedLayerIndex(); if (idx < 0) return
        val layer = layers[idx]
        moveLayerId = layer.id
        moveBaseBitmap = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        moveClipMask = if (moveSelectionOnly) selectionMask else null
        moveStartX = x
        moveStartY = y
        moveDx = 0
        moveDy = 0
    }

    fun dragMove(x: Float, y: Float) {
        if (!hasImage || busy || moveBaseBitmap == null) return
        val dx = (x - moveStartX).roundToInt()
        val dy = (y - moveStartY).roundToInt()
        if (dx == moveDx && dy == moveDy) return
        moveDx = dx
        moveDy = dy
        val next = moveBitmapContent(moveBaseBitmap!!, moveClipMask, dx, dy)
        val old = movePreviewBitmap
        movePreviewBitmap = next
        if (old != null && old !== next && !old.isRecycled) old.recycle()
    }

    fun endMove() {
        if (!hasImage || busy) return
        val base = moveBaseBitmap
        val preview = movePreviewBitmap
        val layerId = moveLayerId
        val movedSelection = moveClipMask != null
        moveBaseBitmap = null
        movePreviewBitmap = null
        moveClipMask = null
        moveLayerId = -1L
        if (base != null && !base.isRecycled) base.recycle()
        if (preview == null || (moveDx == 0 && moveDy == 0)) {
            if (preview != null && !preview.isRecycled) preview.recycle()
            moveDx = 0; moveDy = 0
            return
        }
        val idx = layers.indexOfFirst { it.id == layerId }
        if (idx < 0) {
            preview.recycle()
            moveDx = 0; moveDy = 0
            return
        }
        val mdx = moveDx
        val mdy = moveDy
        pushUndo()
        replaceLayer(idx, layers[idx].copy(bitmap = preview))
        if (movedSelection && (mdx != 0 || mdy != 0)) shiftSelectionMask(mdx, mdy)
        moveDx = 0; moveDy = 0
    }

    /** Moves the marching-ants mask with the selected pixels moved by the Move tool. */
    private fun shiftSelectionMask(dx: Int, dy: Int) {
        val old = selectionMask ?: return
        val shifted = translateMask(old, dx, dy)
        val bounds = selectionMaskBounds(shifted)
        if (bounds == null) {
            shifted.recycle()
            selectionMask = null
            selectionBounds = null
        } else {
            selectionMask = shifted
            selectionBounds = bounds
        }
        if (!old.isRecycled) old.recycle()
    }

    fun cancelMoveGesture() {
        cancelMove()
        bump()
    }

    /** Applies a linear/radial gradient from ([x0],[y0]) to ([x1],[y1]) on the active layer. */
    fun applyGradient(x0: Float, y0: Float, x1: Float, y1: Float): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        discardPreview()
        clearEraseMaskInternal()
        val updated = layers[idx].bitmap.copy(Bitmap.Config.ARGB_8888, true)
        val changed = drawGradientOnBitmap(
            updated, x0, y0, x1, y1, gradientColorA, gradientColorB, gradientRadial, selectionMask,
        )
        if (!changed) {
            updated.recycle()
            return false
        }
        pushUndo()
        replaceLayer(idx, layers[idx].copy(bitmap = updated))
        return true
    }

    // ---- vector shape tool: dedicated shape layers + node editing --------

    private fun buildShapeBitmap(spec: ShapeSpec): Bitmap {
        val bmp = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        drawShapeOnCanvas(Canvas(bmp), spec, docW, docH)
        return bmp
    }

    private fun cancelShapeInteraction() {
        shapeDrawing = false
        shapeLivePreview = null
        shapeDragMode = 0
        shapeEditBase = null
        shapeDragHandle = -1
        shapeEditLayerId = -1L
    }

    private fun validShapeSelection() {
        cancelShapeInteraction()
        shapeSelectedLayerId = layers.firstOrNull { it.id == selectedId && it.shape != null }?.id
    }

    fun beginShape(x: Float, y: Float) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        cancelShapeInteraction()
        shapeSelectedLayerId = null
        val px = x.coerceIn(0f, docW.toFloat())
        val py = y.coerceIn(0f, docH.toFloat())
        shapeStartX = px
        shapeStartY = py
        shapeEndX = px
        shapeEndY = py
        shapeDrawing = true
        shapeDragMode = 1
        bump()
    }

    fun dragShape(x: Float, y: Float) {
        if (!shapeDrawing) return
        shapeEndX = x.coerceIn(0f, docW.toFloat())
        shapeEndY = y.coerceIn(0f, docH.toFloat())
        bump()
    }

    fun cancelShape() {
        if (!shapeDrawing && shapeLivePreview == null && shapeDragMode == 0) return
        cancelShapeInteraction()
        bump()
    }

    /** Finishes the drag-out draft: creates and selects a dedicated editable shape layer. */
    fun endShape(): Boolean {
        if (!shapeDrawing) return false
        val sx = shapeStartX; val sy = shapeStartY
        val ex = shapeEndX; val ey = shapeEndY
        shapeDrawing = false
        shapeDragMode = 0
        val minExtent = 2f
        val tooSmall = if (shapeKind == ShapeKind.Line || shapeKind == ShapeKind.Arrow) {
            kotlin.math.hypot((ex - sx).toDouble(), (ey - sy).toDouble()) < minExtent
        } else {
            kotlin.math.abs(ex - sx) < minExtent || kotlin.math.abs(ey - sy) < minExtent
        }
        if (tooSmall) { bump(); return false }
        val spec = ShapeSpec(
            kind = shapeKind, startX = sx, startY = sy, endX = ex, endY = ey,
            color = shapeColor, filled = shapeFilled, strokeWidth = shapeStrokeWidth,
        )
        val bmp = buildShapeBitmap(spec)
        pushUndo()
        shapeLayerNumber += 1
        val layer = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_shapeName, shapeLayerNumber),
            bitmap = bmp,
            shape = spec,
        )
        val list = layers.toMutableList()
        val at = (list.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: (list.size - 1)) + 1
        list.add(at.coerceIn(0, list.size), layer)
        layers = list
        selectedId = layer.id
        shapeSelectedLayerId = layer.id
        shapeLivePreview = null
        bump()
        return true
    }

    /** Tap selection while the Shape tool is active: selects the topmost shape layer under the point. */
    fun selectShapeAt(x: Float, y: Float, tolerance: Float = 12f): Boolean {
        if (!hasImage || busy || shapeDrawing || shapeLivePreview != null) return false
        val hit = layers.lastOrNull { it.visible && it.shape != null && shapeHitTest(it.shape, x, y, tolerance) }
        if (hit?.shape != null) {
            discardPreview()
            selectedId = hit.id
            shapeSelectedLayerId = hit.id
            bump()
            return true
        }
        if (shapeSelectedLayerId != null) {
            shapeSelectedLayerId = null
            bump()
        }
        return false
    }

    /**
     * Unified Shape pointer-down decision after touch slop: drag a selected node, move an existing
     * shape, or start drawing a new shape layer.
     */
    fun shapePointerDown(x: Float, y: Float, tolerance: Float = 12f) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        val px = x.coerceIn(0f, docW.toFloat())
        val py = y.coerceIn(0f, docH.toFloat())
        val tol = tolerance.coerceAtLeast(2f)
        val sel = selectedShapeLayer
        if (sel?.shape != null) {
            val spec = sel.shape
            var best = -1
            var bestD = tol
            shapeHandlePoints(spec).forEachIndexed { i, (hx, hy) ->
                val d = kotlin.math.hypot((px - hx).toDouble(), (py - hy).toDouble()).toFloat()
                if (d <= bestD) { bestD = d; best = i }
            }
            if (best >= 0) {
                shapeEditBase = spec
                shapeDragHandle = best
                shapeEditLayerId = sel.id
                shapeDragMode = 2
                shapeLivePreview = spec
                shapeDragStartX = px; shapeDragStartY = py
                bump()
                return
            }
            if (shapeHitTest(spec, px, py, tol * 0.5f)) {
                shapeEditBase = spec
                shapeDragHandle = -1
                shapeEditLayerId = sel.id
                shapeDragMode = 3
                shapeLivePreview = spec
                shapeDragStartX = px; shapeDragStartY = py
                bump()
                return
            }
        }
        val other = layers.lastOrNull { it.id != sel?.id && it.visible && it.shape != null && shapeHitTest(it.shape, px, py, tol * 0.5f) }
        if (other?.shape != null) {
            selectedId = other.id
            shapeSelectedLayerId = other.id
            shapeEditBase = other.shape
            shapeDragHandle = -1
            shapeEditLayerId = other.id
            shapeDragMode = 3
            shapeLivePreview = other.shape
            shapeDragStartX = px; shapeDragStartY = py
            bump()
            return
        }
        beginShape(px, py)
    }

    fun shapePointerMove(x: Float, y: Float) {
        val px = x.coerceIn(0f, docW.toFloat())
        val py = y.coerceIn(0f, docH.toFloat())
        when (shapeDragMode) {
            1 -> dragShape(px, py)
            2 -> {
                val base = shapeEditBase ?: return
                shapeLivePreview = shapeWithHandleMoved(base, shapeDragHandle, px, py, docW, docH)
                bump()
            }
            3 -> {
                val base = shapeEditBase ?: return
                shapeLivePreview = shapeTranslated(base, px - shapeDragStartX, py - shapeDragStartY, docW, docH)
                bump()
            }
        }
    }

    fun shapePointerUp() {
        when (shapeDragMode) {
            1 -> endShape()
            2, 3 -> {
                val preview = shapeLivePreview
                val id = shapeEditLayerId
                shapeDragMode = 0
                shapeEditBase = null
                shapeDragHandle = -1
                shapeEditLayerId = -1L
                val idx = layers.indexOfFirst { it.id == id && it.shape != null }
                if (preview != null && idx >= 0) {
                    val old = layers[idx]
                    shapeLivePreview = null
                    if (old.shape == preview) {
                        bump()
                    } else {
                        val bmp = buildShapeBitmap(preview)
                        pushUndo()
                        replaceLayer(idx, old.copy(bitmap = bmp, shape = preview))
                        bump()
                    }
                } else {
                    shapeLivePreview = null
                    bump()
                }
            }
            else -> {}
        }
    }

    fun shapePointerCancel() {
        cancelShapeInteraction()
        bump()
    }

    // ---- Puppet Warp (PhotoCraft "操控变形 / 骨骼") -----------------------

    private fun resetPuppetState() {
        puppetGeneration += 1
        puppetJob?.cancel()
        puppetJob = null
        puppetPreviewBitmap = null
        puppetPreviewLayerId = -1L
        puppetPreviewing = false
        puppetPins = emptyList()
        puppetBaseLayerId = -1L
    }

    fun startPuppetSession() {
        if (!hasImage) return
        resetPuppetState()
        puppetBaseLayerId = selectedId
        bump()
    }

    fun cancelPuppet() {
        if (puppetPins.isEmpty() && puppetPreviewBitmap == null && !puppetPreviewing && puppetBaseLayerId == -1L) return
        resetPuppetState()
        bump()
    }

    /** Index of the topmost pin whose handle is within [tolerance] document pixels of ([x],[y]). */
    fun puppetHitPin(x: Float, y: Float, tolerance: Float): Int {
        var best = -1
        var bestD = tolerance.coerceAtLeast(1f)
        puppetPins.forEachIndexed { i, p ->
            val d = kotlin.math.hypot((x - p.dstX).toDouble(), (y - p.dstY).toDouble()).toFloat()
            if (d <= bestD) { bestD = d; best = i }
        }
        return best
    }

    fun addPuppetPin(x: Float, y: Float): Int {
        if (!hasImage || busy) return -1
        val selected = selectedLayer ?: return -1
        if (puppetPins.size >= 48) {
            message = context.getString(R.string.imageEditor_puppet_maxPins)
            return -1
        }
        if (puppetBaseLayerId == -1L) {
            puppetBaseLayerId = selected.id
            puppetPreviewBitmap = null
            puppetPreviewLayerId = -1L
        } else if (puppetBaseLayerId != selected.id) {
            resetPuppetState()
            puppetBaseLayerId = selected.id
        }
        val px = x.coerceIn(0f, docW.toFloat())
        val py = y.coerceIn(0f, docH.toFloat())
        puppetPins = puppetPins + PuppetPin(px, py, px, py)
        invalidatePuppetPreview()
        bump()
        return puppetPins.lastIndex
    }

    fun movePuppetPin(index: Int, x: Float, y: Float) {
        val list = puppetPins.toMutableList()
        if (index !in list.indices) return
        val p = list[index]
        list[index] = p.copy(dstX = x.coerceIn(0f, docW.toFloat()), dstY = y.coerceIn(0f, docH.toFloat()))
        puppetPins = list
        invalidatePuppetPreview()
        bump()
    }

    fun removePuppetPin(index: Int) {
        if (index !in puppetPins.indices) return
        puppetPins = puppetPins.filterIndexed { i, _ -> i != index }
        invalidatePuppetPreview()
        bump()
    }

    fun resetPuppetPins() {
        puppetPins = emptyList()
        invalidatePuppetPreview()
        bump()
    }

    private fun invalidatePuppetPreview() {
        puppetGeneration += 1
        puppetJob?.cancel()
        puppetJob = null
        puppetPreviewing = false
        puppetPreviewBitmap = null
        puppetPreviewLayerId = -1L
    }

    /** Recomputes the warped preview in the background after pins move. */
    fun refreshPuppetPreview() {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == (puppetBaseLayerId.takeIf { id -> id != -1L } ?: selectedId) }
        val layer = layers.getOrNull(idx)
        if (layer == null || !layer.visible || puppetPins.isEmpty() || puppetPins.none { it.isMoved }) {
            invalidatePuppetPreview()
            bump()
            return
        }
        val pins = puppetPins
        val mode = puppetMode
        val density = puppetDensity
        val layerId = layer.id
        val src = layer.bitmap
        puppetJob?.cancel()
        val gen = ++puppetGeneration
        puppetPreviewing = true
        bump()
        puppetJob = scope.launch {
            val warped = withContext(Dispatchers.Default) {
                try { warpPuppetBitmap(src, pins, mode, density, iterations = 10) } catch (_: Throwable) { null }
            }
            if (gen != puppetGeneration) {
                warped?.recycle()
                return@launch
            }
            puppetPreviewBitmap = warped
            puppetPreviewLayerId = if (warped != null) layerId else -1L
            puppetPreviewing = false
            bump()
        }
    }

    /** Commits the current pins by warping the selected layer (undoable). */
    fun applyPuppetWarp(): Boolean {
        if (!hasImage || busy) return false
        if (puppetPins.isEmpty() || puppetPins.none { it.isMoved }) {
            message = context.getString(R.string.imageEditor_puppet_moveHint)
            return false
        }
        val idx = layers.indexOfFirst { it.id == (puppetBaseLayerId.takeIf { id -> id != -1L } ?: selectedId) }
        val layer = layers.getOrNull(idx) ?: return false
        if (!layer.visible) return false
        discardPreview()
        clearEraseMaskInternal()
        val warped = try {
            warpPuppetBitmap(layer.bitmap, puppetPins, puppetMode, puppetDensity, iterations = 16)
        } catch (_: Throwable) { null }
        if (warped == null) return false
        pushUndo()
        replaceLayer(idx, layer.copy(bitmap = warped, shape = null))
        resetPuppetState()
        message = context.getString(R.string.imageEditor_puppet_applied)
        bump()
        return true
    }

    /** Bucket fill at document pixel ([x], [y]); respects the active selection mask. */
    fun fillAt(x: Float, y: Float): Boolean {
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val bmp = layers[idx].bitmap
        val px = x.roundToInt().coerceIn(0, bmp.width - 1)
        val py = y.roundToInt().coerceIn(0, bmp.height - 1)
        discardPreview()
        clearEraseMaskInternal()
        pushUndo()
        val updated = bmp.copy(Bitmap.Config.ARGB_8888, true)
        val changed = if (fillGlobal) {
            globalColorFillBitmap(updated, px, py, brushColor, fillTolerance.roundToInt(), selectionMask)
        } else {
            floodFillBitmap(updated, px, py, brushColor, fillTolerance.roundToInt(), selectionMask)
        }
        if (!changed) {
            updated.recycle()
            undoStack.removeLastOrNull()
            updateHistoryCounts()
            return false
        }
        replaceLayer(idx, layers[idx].copy(bitmap = updated))
        return true
    }

    /** Eyedropper: samples the visible composite at document pixel ([x], [y]). */
    fun pickColorAt(x: Float, y: Float): Int {
        if (!hasImage) return pickedColor
        val px = x.roundToInt().coerceIn(0, docW - 1)
        val py = y.roundToInt().coerceIn(0, docH - 1)
        val one = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(one)
        canvas.translate(-px.toFloat(), -py.toFloat())
        var first = true
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                alpha = (layer.opacity.coerceIn(0f, 1f) * 255f).toInt()
            }
            if (!first) applyBlend(paint, layer.blend)
            first = false
            canvas.drawBitmap(layer.bitmap, 0f, 0f, paint)
        }
        val c = one.getPixel(0, 0)
        one.recycle()
        pickedColor = c
        brushColor = Color.rgb(Color.red(c), Color.green(c), Color.blue(c))
        bump()
        return c
    }

    // ---- crop / transform ------------------------------------------------

    fun resetCrop() {
        cropAspect = CropAspect.Free
        cropRect = NormRect()
        perspectiveActive = false
        perspectiveCorners = defaultPerspectiveCorners()
    }

    /** Enter Krita-style perspective crop: four draggable corners start on the current crop rect. */
    fun startPerspective() {
        if (!hasImage || busy) return
        perspectiveCorners = defaultPerspectiveCorners(cropRect)
        perspectiveActive = true
    }

    fun resetPerspective() {
        perspectiveCorners = defaultPerspectiveCorners(cropRect)
    }

    fun cancelPerspective() {
        perspectiveActive = false
        perspectiveCorners = defaultPerspectiveCorners()
    }

    /** Moves one corner (TL, TR, BR, BL). Self-intersecting or concave quads are rejected. */
    fun movePerspectiveCorner(index: Int, x: Float, y: Float) {
        if (!perspectiveActive || index !in 0..3) return
        if (!x.isFinite() || !y.isFinite()) return
        val next = perspectiveCorners.toMutableList()
        next[index] = NormPoint(x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
        if (!perspectiveQuadValid(next)) return
        perspectiveCorners = next
    }

    /** Warps the selected quad of every layer back to a rectangle, with undo. */
    fun applyPerspective() {
        if (!hasImage || busy || !perspectiveActive) return
        val corners = perspectiveCorners
        if (!perspectiveQuadValid(corners)) return
        val oldW = docW
        val oldH = docH
        val old = layers
        discardPreview()
        clearEraseMaskInternal()
        clearSelectionInternal()
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val (outW, outH) = perspectiveOutputSize(corners, oldW, oldH)
            val result = withContext(Dispatchers.Default) {
                old.map { layer ->
                    val warped = perspectiveWarpBitmap(layer.bitmap, corners, outW, outH)
                        ?: layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                    layer.copy(bitmap = warped)
                }
            }
            withContext(Dispatchers.Main) {
                layers = result
                docW = outW
                docH = outH
                perspectiveActive = false
                perspectiveCorners = defaultPerspectiveCorners()
                cropRect = NormRect()
                cropAspect = CropAspect.Free
                selectOrLast()
                bump()
            }
        }
    }

    fun chooseCropAspect(aspect: CropAspect) {
        cropAspect = aspect
        if (!hasImage) return
        if (aspect == CropAspect.Free || aspect == CropAspect.Original) {
            cropRect = NormRect()
            return
        }
        val ratio = aspect.ratio
        val w = docW.toFloat()
        val h = docH.toFloat()
        var cw = 1f
        var ch = 1f
        if (w / h > ratio) cw = (h * ratio) / w else ch = w / ratio / h
        cw = cw.coerceIn(0.05f, 1f)
        ch = ch.coerceIn(0.05f, 1f)
        cropRect = NormRect((1f - cw) / 2f, (1f - ch) / 2f, (1f + cw) / 2f, (1f + ch) / 2f)
    }

    fun updateCropRect(rect: NormRect) {
        val l = rect.left.coerceIn(0f, 0.98f)
        val t = rect.top.coerceIn(0f, 0.98f)
        val r = rect.right.coerceIn(l + 0.02f, 1f)
        val b = rect.bottom.coerceIn(t + 0.02f, 1f)
        cropRect = NormRect(l, t, r, b)
    }

    fun applyCrop() {
        if (!hasImage || busy) return
        val rect = cropRect
        if (rect.isFull) return
        val l = (rect.left * docW).roundToInt().coerceIn(0, docW - 1)
        val t = (rect.top * docH).roundToInt().coerceIn(0, docH - 1)
        val r = (rect.right * docW).roundToInt().coerceIn(l + 1, docW)
        val b = (rect.bottom * docH).roundToInt().coerceIn(t + 1, docH)
        val cw = r - l
        val ch = b - t
        discardPreview()
        clearEraseMaskInternal()
        clearSelectionInternal()
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val old = layers
            val result = withContext(Dispatchers.Default) {
                old.map { layer ->
                    layer.copy(bitmap = Bitmap.createBitmap(layer.bitmap, l, t, cw, ch).copy(Bitmap.Config.ARGB_8888, true))
                }
            }
            withContext(Dispatchers.Main) {
                layers = result
                docW = cw
                docH = ch
                cropRect = NormRect()
                cropAspect = CropAspect.Free
                selectOrLast()
                bump()
            }
        }
    }

    // ---- interactive free transform -------------------------------------

    /**
     * Starts free transform. With an active selection, only the selected pixels float (cut from
     * the layer preview and composited back on apply), like Photoshop's Free Transform.
     * Otherwise the whole selected layer transforms, centred on the document.
     */
    fun startFreeTransform() {
        if (!hasImage || busy) return
        val layer = selectedLayer ?: return
        discardPreview()
        clearEraseMaskInternal()
        cancelFreeTransformInternal(clearState = true)
        val mask = selectionMask
        val bounds = selectionBounds ?: mask?.let { selectionMaskBounds(it) }
        if (mask != null && bounds != null) {
            val x0 = (bounds.left * docW).roundToInt().coerceIn(0, docW)
            val y0 = (bounds.top * docH).roundToInt().coerceIn(0, docH)
            val clip = copyMaskedCrop(layer.bitmap, mask, bounds)
            if (clip != null) {
                val base = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
                eraseMasked(base, mask)
                freeTransformBase = base
                freeTransformSource = clip
                freeTransformSelectionOnly = true
                clearSelectionInternal()
                freeTransform = FreeTransformState(
                    srcW = clip.width,
                    srcH = clip.height,
                    cx = x0 + clip.width / 2f,
                    cy = y0 + clip.height / 2f,
                )
                freeTransformActive = true
                bump()
                return
            }
        }
        clearSelectionInternal()
        freeTransform = FreeTransformState(
            srcW = layer.bitmap.width,
            srcH = layer.bitmap.height,
            cx = docW / 2f,
            cy = docH / 2f,
        )
        freeTransformActive = true
        bump()
    }

    private fun cancelFreeTransformInternal(clearState: Boolean = false) {
        val base = freeTransformBase
        val src = freeTransformSource
        freeTransformBase = null
        freeTransformSource = null
        freeTransformSelectionOnly = false
        if (base != null && !base.isRecycled) base.recycle()
        if (src != null && !src.isRecycled) src.recycle()
        if (clearState) {
            freeTransformActive = false
            freeTransform = FreeTransformState()
        }
    }

    fun resetFreeTransform() {
        if (!freeTransformActive) return
        freeTransform = freeTransform.copy(
            cx = docW / 2f, cy = docH / 2f,
            scaleX = 1f, scaleY = 1f, rotationDeg = 0f, flipH = false, flipV = false,
        )
    }

    fun cancelFreeTransform() {
        cancelFreeTransformInternal(clearState = true)
        bump()
    }

    fun updateFreeTransform(next: FreeTransformState) {
        if (!freeTransformActive) return
        freeTransform = next.copy(
            scaleX = next.scaleX.coerceIn(0.05f, 8f),
            scaleY = next.scaleY.coerceIn(0.05f, 8f),
            rotationDeg = normalizeDegrees(next.rotationDeg),
        )
    }

    fun moveFreeTransform(dx: Float, dy: Float) {
        if (!freeTransformActive) return
        updateFreeTransform(freeTransform.copy(cx = freeTransform.cx + dx, cy = freeTransform.cy + dy))
    }

    fun scaleFreeTransformToCorner(cornerIndex: Int, px: Float, py: Float) {
        if (!freeTransformActive) return
        freeTransform = dragFreeTransformCorner(freeTransform, cornerIndex, px, py)
    }

    fun rotateFreeTransform(deg: Float) {
        if (!freeTransformActive) return
        updateFreeTransform(freeTransform.copy(rotationDeg = deg))
    }

    fun flipFreeTransform(horizontal: Boolean) {
        if (!freeTransformActive) return
        val ft = freeTransform
        updateFreeTransform(if (horizontal) ft.copy(flipH = !ft.flipH) else ft.copy(flipV = !ft.flipV))
    }

    /** Commits the live transform to the selected layer's pixels; undo restores the layer. */
    fun applyFreeTransform() {
        if (!freeTransformActive || busy) return
        val layer = selectedLayer ?: return
        val ft = freeTransform
        discardPreview()
        clearEraseMaskInternal()
        val out: Bitmap
        if (freeTransformSelectionOnly) {
            val base = freeTransformBase ?: return
            val source = freeTransformSource ?: return
            val floating = renderFreeTransformBitmap(source, ft, docW, docH)
            out = base.copy(Bitmap.Config.ARGB_8888, true)
            Canvas(out).drawBitmap(floating, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
            if (!floating.isRecycled) floating.recycle()
        } else {
            out = renderFreeTransformBitmap(layer.bitmap, ft, docW, docH)
        }
        pushUndo()
        layers = layers.map { if (it.id == layer.id) it.copy(bitmap = out) else it }
        cancelFreeTransformInternal(clearState = true)
        clearSelectionInternal()
        bump()
    }

    fun rotate(clockwise: Boolean) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        clearSelectionInternal()
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val old = layers
            val newW = docH
            val newH = docW
            val result = withContext(Dispatchers.Default) {
                old.map { layer ->
                    val src = layer.bitmap
                    val out = Bitmap.createBitmap(newW, newH, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    if (clockwise) {
                        c.translate(newW.toFloat(), 0f)
                        c.rotate(90f)
                    } else {
                        c.translate(0f, newH.toFloat())
                        c.rotate(-90f)
                    }
                    c.drawBitmap(src, 0f, 0f, null)
                    layer.copy(bitmap = out)
                }
            }
            withContext(Dispatchers.Main) {
                layers = result
                docW = newW
                docH = newH
                cropRect = NormRect()
                bump()
            }
        }
    }

    fun flip(horizontal: Boolean) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        clearSelectionInternal()
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val old = layers
            val w = docW
            val h = docH
            val result = withContext(Dispatchers.Default) {
                old.map { layer ->
                    val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    val c = Canvas(out)
                    if (horizontal) {
                        c.translate(w.toFloat(), 0f)
                        c.scale(-1f, 1f)
                    } else {
                        c.translate(0f, h.toFloat())
                        c.scale(1f, -1f)
                    }
                    c.drawBitmap(layer.bitmap, 0f, 0f, null)
                    layer.copy(bitmap = out)
                }
            }
            withContext(Dispatchers.Main) {
                layers = result
                cropRect = NormRect()
                bump()
            }
        }
    }

    fun resizeDocument(newW: Int, newH: Int): Boolean {
        if (!hasImage || busy) return false
        if (newW !in 1..8192 || newH !in 1..8192) {
            message = context.getString(R.string.imageEditor_resize_invalid)
            return false
        }
        if (newW == docW && newH == docH) return true
        discardPreview()
        clearEraseMaskInternal()
        clearSelectionInternal()
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val old = layers
            val result = withContext(Dispatchers.Default) {
                old.map { layer ->
                    val scaled = Bitmap.createScaledBitmap(layer.bitmap, newW, newH, true)
                    val safe = if (scaled.config == Bitmap.Config.ARGB_8888) scaled else scaled.copy(Bitmap.Config.ARGB_8888, true)
                    layer.copy(bitmap = safe)
                }
            }
            withContext(Dispatchers.Main) {
                layers = result
                docW = newW
                docH = newH
                cropRect = NormRect()
                bump()
            }
        }
        return true
    }

    // ---- filters & adjustments ------------------------------------------

    fun discardPreview() {
        previewGeneration += 1
        previewJob?.cancel()
        previewJob = null
        recyclePreview()
        previewLayerId = -1L
        adjust = AdjustmentParams()
        photoAdjust = PhotoAdjustParams()
        selectedCurvePoint = -1
        curveIsolated = false
        tonePickerArmed = null
        filterPreset = FilterPreset.Original
        filterStrength = 1f
        retouch = RetouchParams(0f, 0f, 0f, 0f, 0f, retouch.detail, retouch.skinOnly, retouch.sensitivity)
        comparing = false
    }

    // ---- before / after compare ------------------------------------------

    /** Toggles showing the untouched original image (view-only; never exported). */
    fun toggleCompare() {
        if (!hasImage || busy || originalBitmap == null) return
        comparing = !comparing
        bump()
    }

    private fun recyclePreview() {
        val p = previewBitmap
        previewBitmap = null
        if (p != null && !p.isRecycled) p.recycle()
    }

    // ---- colour channels (Photoshop-style) -------------------------------

    fun selectChannel(channel: ColorChannel) {
        if (busy) return
        if (activeChannel == channel) return
        discardPreview()
        activeChannel = channel
        bump()
    }

    fun toggleChannelVisibility(channel: ColorChannel) {
        if (busy || channel == ColorChannel.Rgb) return
        comparing = false
        hiddenChannels = if (channel in hiddenChannels) hiddenChannels - channel else hiddenChannels + channel
        bump()
    }

    fun toggleAllChannels() {
        if (busy) return
        comparing = false
        hiddenChannels = if (hiddenChannels.size >= 3) emptySet() else setOf(ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue)
        bump()
    }

    fun showAllChannels() {
        if (hiddenChannels.isNotEmpty()) {
            comparing = false
            hiddenChannels = emptySet()
            bump()
        }
    }

    fun refreshChannelThumbnails() {
        if (!hasImage || busy) return
        thumbsGeneration += 1
        val gen = thumbsGeneration
        thumbsJob?.cancel()
        thumbsJob = scope.launch {
            delay(160)
            // Flatten on the main thread: it reads Compose snapshot state (layers,
            // preview state) and must see a consistent document.
            val flat = withContext(Dispatchers.Main.immediate) {
                try {
                    if (hasImage) flattenDocument(false) else null
                } catch (_: Throwable) {
                    null
                }
            }
            val result = withContext(Dispatchers.Default) {
                if (flat == null) null else try {
                    val r = makeChannelThumbs(flat)
                    flat.recycle()
                    r
                } catch (_: Throwable) {
                    if (!flat.isRecycled) flat.recycle()
                    null
                }
            }
            if (gen == thumbsGeneration && result != null) {
                val oldComposite = compositeThumb
                val oldList = channelThumbs
                compositeThumb = result.composite
                channelThumbs = listOf(result.red, result.green, result.blue)
                if (oldComposite != null && oldComposite !== result.composite && !oldComposite.isRecycled) oldComposite.recycle()
                oldList.forEach { old -> if (old != null && old !== result.red && old !== result.green && old !== result.blue && !old.isRecycled) old.recycle() }
            }
        }
    }

    private fun clearChannelView() {
        channelViewGeneration += 1
        channelViewJob?.cancel()
        channelViewJob = null
        val old = channelViewBitmap
        channelViewBitmap = null
        channelViewChannel = ColorChannel.Rgb
        if (old != null && !old.isRecycled) old.recycle()
    }

    /**
 * Renders the same composited document that the canvas shows (layers with
 * opacity/blend plus the active preview bitmap) at most [CHANNEL_VIEW_SIDE] px.
 * Must be called on the main thread because it reads Compose snapshot state.
 */
private fun renderChannelViewSource(): Bitmap? {
        if (!hasImage || docW <= 0 || docH <= 0) return null
        val longest = max(docW, docH)
        val factor = if (longest > CHANNEL_VIEW_SIDE) CHANNEL_VIEW_SIDE.toFloat() / longest else 1f
        val outW = max(1, (docW * factor).roundToInt())
        val outH = max(1, (docH * factor).roundToInt())
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (outW != docW || outH != docH) {
            canvas.scale(outW.toFloat() / docW, outH.toFloat() / docH)
        }
        val dst = Rect(0, 0, docW, docH)
        val preview = previewBitmap
        val previewId = previewLayerId
        var firstVisible = true
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            val bmp = if (layer.id == previewId && preview != null && !preview.isRecycled) preview else layer.bitmap
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (layer.opacity.coerceIn(0f, 1f) * 255f).toInt()
                xfermode = if (firstVisible) null else blendXfermode(layer.blend)
            }
            firstVisible = false
            canvas.drawBitmap(bmp, null, dst, paint)
        }
        return out
    }

    /**
     * Rebuilds the cached colour-isolated canvas view for [activeChannel]. In RGB
     * mode the cache is cleared. Called from the editor's LaunchedEffect whenever
     * the document revision, active channel or busy flag changes. A single
     * coalescing worker keeps one render in flight and immediately re-renders with
     * the latest document if edits arrive meanwhile, so brush strokes and slider
     * previews stay live without piling up jobs. State writes alone invalidate
     * the Canvas draw.
     */
    fun refreshChannelView() {
        if (!hasImage || busy) return
        if (activeChannel == ColorChannel.Rgb) {
            if (channelViewBitmap != null || channelViewJob != null) clearChannelView()
            return
        }
        channelViewGeneration += 1
        if (channelViewJob?.isActive == true) return
        channelViewJob = scope.launch {
            while (true) {
                val gen = channelViewGeneration
                val target = activeChannel
                if (!hasImage || busy || target == ColorChannel.Rgb) break
                val source = withContext(Dispatchers.Main.immediate) {
                    try {
                        if (hasImage && activeChannel == target) renderChannelViewSource() else null
                    } catch (_: Throwable) {
                        null
                    }
                }
                if (source == null) {
                    if (gen == channelViewGeneration) break
                    continue
                }
                val result = withContext(Dispatchers.Default) {
                    try {
                        val isolated = isolateChannelColor(source, target)
                        // If the worker was cancelled while isolating (channel
                        // switched back to RGB), don't leak an unreferenced bitmap.
                        if (isActive) isolated else {
                            isolated.recycle()
                            null
                        }
                    } catch (_: Throwable) {
                        null
                    } finally {
                        if (!source.isRecycled) source.recycle()
                    }
                }
                if (result != null) {
                    if (hasImage && !busy && activeChannel == target) {
                        val old = channelViewBitmap
                        channelViewBitmap = result
                        channelViewChannel = target
                        if (old != null && old !== result && !old.isRecycled) old.recycle()
                    } else if (!result.isRecycled) {
                        result.recycle()
                    }
                }
                if (gen == channelViewGeneration) break
            }
        }
    }

    fun selectFilter(preset: FilterPreset) {
        if (busy) return
        filterPreset = preset
        refreshFilterPreview()
    }

    fun changeFilterStrength(value: Float) {
        filterStrength = value.coerceIn(0f, 1f)
        refreshFilterPreview()
    }

    private fun refreshFilterPreview() {
        comparing = false
        previewGeneration += 1
        val generation = previewGeneration
        previewJob?.cancel()
        val layer = selectedLayer
        if (layer == null || filterPreset == FilterPreset.Original || filterStrength <= 0f) {
            previewBitmap = null
            previewLayerId = -1L
            bump()
            return
        }
        val preset = filterPreset
        val strength = filterStrength
        val channel = activeChannel
        val src = layer.bitmap
        previewLayerId = layer.id
        previewJob = scope.launch {
            delay(45)
            val mixed = withContext(Dispatchers.Default) {
                val scaled = scaleToMaxSide(src, PREVIEW_SIDE)
                if (channel == ColorChannel.Rgb) {
                    val effect = applyFilterWithStrength(scaled, preset, strength)
                    if (scaled !== src) scaled.recycle()
                    effect
                } else {
                    // Mirror the committed path exactly (extract channel → filter →
                    // write back) so tinted filters preview the same as they land.
                    val ch = extractChannelBitmap(scaled, channel)
                    val effect = applyFilterWithStrength(ch, preset, strength)
                    val back = writeChannelBack(scaled, effect, channel)
                    ch.recycle()
                    effect.recycle()
                    if (scaled !== src) scaled.recycle()
                    back
                }
            }
            if (generation == previewGeneration && previewLayerId == layer.id) {
                val old = previewBitmap
                previewBitmap = mixed
                if (old != null && old !== mixed && !old.isRecycled) old.recycle()
                bump()
            } else {
                mixed.recycle()
            }
        }
    }

    // ---- Portrait beauty / retouch ---------------------------------------

    /** Called when the Retouch tool opens: start from a sensible recommended preset. */
    fun prepareRetouch() {
        if (!hasImage || busy) return
        retouch = RetouchParams()
        refreshRetouchPreview()
    }

    fun updateRetouch(params: RetouchParams) {
        if (busy) return
        retouch = params
        refreshRetouchPreview()
    }

    /** Restores the recommended natural preset while keeping the current detection options. */
    fun recommendRetouch() {
        if (busy) return
        retouch = RetouchParams().copy(detail = retouch.detail, skinOnly = retouch.skinOnly, sensitivity = retouch.sensitivity)
        refreshRetouchPreview()
    }

    fun resetRetouch() {
        if (busy) return
        retouch = RetouchParams(0f, 0f, 0f, 0f, 0f, retouch.detail, retouch.skinOnly, retouch.sensitivity)
        refreshRetouchPreview()
    }

    /** Public entry used by the panel when it (re)appears. */
    fun refreshRetouchPreview() {
        comparing = false
        previewGeneration += 1
        val generation = previewGeneration
        previewJob?.cancel()
        val layer = selectedLayer
        val params = retouch
        if (layer == null || params.isNeutral) {
            val old = previewBitmap
            previewBitmap = null
            previewLayerId = -1L
            if (old != null && old !== layer?.bitmap && !old.isRecycled) old.recycle()
            bump()
            return
        }
        val src = layer.bitmap
        val sel = selectionMask
        previewLayerId = layer.id
        previewJob = scope.launch {
            delay(70)
            val out = withContext(Dispatchers.Default) {
                val scaled = scaleToMaxSide(src, PREVIEW_SIDE)
                val scaledSel = if (sel != null && !sel.isRecycled) {
                    if (sel.width == scaled.width && sel.height == scaled.height) sel
                    else Bitmap.createScaledBitmap(sel, scaled.width, scaled.height, true)
                } else null
                val result = applyPortraitRetouch(scaled, params, scaledSel, null)
                if (scaledSel != null && scaledSel !== sel && !scaledSel.isRecycled) scaledSel.recycle()
                if (scaled !== src) scaled.recycle()
                result
            }
            if (generation == previewGeneration && previewLayerId == layer.id) {
                val old = previewBitmap
                previewBitmap = out
                if (old != null && old !== out && old !== layer.bitmap && !old.isRecycled) old.recycle()
                bump()
            } else {
                if (!out.isRecycled) out.recycle()
            }
        }
    }

    fun applyRetouch() {
        if (!hasImage || busy) return
        val params = retouch
        if (params.isNeutral) return
        val layer = selectedLayer ?: return
        val layerId = layer.id
        val src = layer.bitmap
        val sel = selectionMask
        previewGeneration += 1
        previewJob?.cancel()
        pushUndo()
        clearEraseMaskInternal()
        retouch = RetouchParams(0f, 0f, 0f, 0f, 0f, retouch.detail, retouch.skinOnly, retouch.sensitivity)
        val oldPreview = previewBitmap
        previewBitmap = null
        previewLayerId = -1L
        if (oldPreview != null && oldPreview !== src && !oldPreview.isRecycled) oldPreview.recycle()
        runBusy(context.getString(R.string.imageEditor_retouch_applying)) {
            val result = withContext(Dispatchers.Default) {
                applyPortraitRetouch(src, params, sel, null)
            }
            withContext(Dispatchers.Main) {
                replaceLayerBitmapById(layerId, result)
                message = context.getString(R.string.imageEditor_retouch_applied)
                bump()
            }
        }
    }

    fun applyFilter() {
        if (!hasImage || busy) return
        val preset = filterPreset
        val strength = filterStrength
        if (preset == FilterPreset.Original || strength <= 0f) return
        val layer = selectedLayer ?: return
        val layerId = layer.id
        val channel = activeChannel
        val src = layer.bitmap
        previewGeneration += 1
        previewJob?.cancel()
        pushUndo()
        clearEraseMaskInternal()
        filterPreset = FilterPreset.Original
        filterStrength = 1f
        previewBitmap = null
        previewLayerId = -1L
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val result = withContext(Dispatchers.Default) {
                if (channel == ColorChannel.Rgb) {
                    applyFilterWithStrength(src, preset, strength)
                } else {
                    val ch = extractChannelBitmap(src, channel)
                    val effect = applyFilterWithStrength(ch, preset, strength)
                    val back = writeChannelBack(src, effect, channel)
                    ch.recycle()
                    effect.recycle()
                    back
                }
            }
            withContext(Dispatchers.Main) {
                replaceLayerBitmapById(layerId, result)
                bump()
            }
        }
    }

    fun updateAdjust(params: AdjustmentParams) {
        if (busy) return
        adjust = params
        refreshAdjustPreview()
    }

    fun resetAdjust() {
        comparing = false
        previewGeneration += 1
        adjust = AdjustmentParams()
        previewJob?.cancel()
        previewBitmap = null
        previewLayerId = -1L
        bump()
    }

    private fun refreshAdjustPreview() {
        comparing = false
        previewGeneration += 1
        val generation = previewGeneration
        previewJob?.cancel()
        val layer = selectedLayer
        val params = adjust
        if (layer == null || params.isNeutral) {
            previewBitmap = null
            previewLayerId = -1L
            bump()
            return
        }
        val channel = activeChannel
        val src = layer.bitmap
        previewLayerId = layer.id
        previewJob = scope.launch {
            delay(40)
            val out = withContext(Dispatchers.Default) {
                val scaled = scaleToMaxSide(src, PREVIEW_SIDE)
                if (channel == ColorChannel.Rgb) {
                    val out = applyAdjustments(scaled, params)
                    if (scaled !== src) scaled.recycle()
                    out
                } else {
                    val ch = extractChannelBitmap(scaled, channel)
                    val effect = applyAdjustments(ch, params)
                    val back = writeChannelBack(scaled, effect, channel)
                    ch.recycle()
                    effect.recycle()
                    if (scaled !== src) scaled.recycle()
                    back
                }
            }
            if (generation == previewGeneration && previewLayerId == layer.id) {
                previewBitmap = out
                bump()
            } else {
                out.recycle()
            }
        }
    }

    fun applyAdjust() {
        if (!hasImage || busy) return
        val params = adjust
        if (params.isNeutral) return
        val layer = selectedLayer ?: return
        val layerId = layer.id
        val channel = activeChannel
        val src = layer.bitmap
        previewGeneration += 1
        previewJob?.cancel()
        pushUndo()
        clearEraseMaskInternal()
        adjust = AdjustmentParams()
        previewBitmap = null
        previewLayerId = -1L
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val result = withContext(Dispatchers.Default) {
                if (channel == ColorChannel.Rgb) {
                    applyAdjustments(src, params)
                } else {
                    val ch = extractChannelBitmap(src, channel)
                    val effect = applyAdjustments(ch, params)
                    val back = writeChannelBack(src, effect, channel)
                    ch.recycle()
                    effect.recycle()
                    back
                }
            }
            withContext(Dispatchers.Main) {
                replaceLayerBitmapById(layerId, result)
                bump()
            }
        }
    }

    // ---- PhotoCraft adjustment engine ----------------------------------------

private fun renderPhotoAdjust(src: Bitmap, params: PhotoAdjustParams, channel: ColorChannel): Bitmap {
        return applyPhotoAdjustForChannel(src, params, channel)
    }

    fun setPhotoKind(kind: PhotoAdjustmentKind) {
        if (busy || photoAdjust.kind == kind) return
        photoAdjust = photoAdjust.copy(kind = kind)
        if (kind != PhotoAdjustmentKind.Curves) curveIsolated = false
        tonePickerArmed = null
        selectedCurvePoint = -1
        refreshPhotoPreview()
        refreshCurveHistogram()
        refreshLevelsHistogram()
    }

    /** Jumps to the Adjust tool's Curves editor for the channel currently selected in Channels. */
    fun openCurveEditor(channel: ColorChannel) {
        if (busy) return
        photoAdjust = photoAdjust.copy(kind = PhotoAdjustmentKind.Curves, curveChannel = channel)
        curveIsolated = channel != ColorChannel.Rgb
        tonePickerArmed = null
        selectedCurvePoint = -1
        refreshPhotoPreview()
        refreshCurveHistogram()
        bump()
    }

    fun exitCurveIsolated() {
        if (!curveIsolated) return
        curveIsolated = false
        bump()
    }

    // ---- PhotoCraft / Photoshop tone eyedroppers (Levels & Curves) --------

    fun toggleTonePicker(picker: TonePicker) {
        if (busy || !hasImage) return
        if (photoAdjust.kind != PhotoAdjustmentKind.Levels && photoAdjust.kind != PhotoAdjustmentKind.Curves) return
        tonePickerArmed = if (tonePickerArmed == picker) null else picker
        bump()
    }

    fun disarmTonePicker() {
        if (tonePickerArmed == null) return
        tonePickerArmed = null
        bump()
    }

    /**
     * Samples the active layer at document pixel ([x], [y]) and applies the armed eyedropper:
     * Levels set black/white moves each channel's input end to the sample, neutral gray sets each
     * channel's gamma so the sample maps to Rec.709 luma; Curves black/white moves the per-channel
     * curve endpoints to the sample (and pins the master endpoint output), neutral gray anchors
     * each channel curve at the sample to the inverse-master target. Arms off after one tap.
     */
    fun applyTonePickerAt(x: Float, y: Float): Boolean {
        val picker = tonePickerArmed ?: return false
        if (!hasImage || busy) return false
        val idx = selectedLayerIndex(); if (idx < 0) return false
        val bmp = layers[idx].bitmap
        if (bmp.isRecycled) return false
        val px = x.roundToInt().coerceIn(0, docW - 1)
        val py = y.roundToInt().coerceIn(0, docH - 1)
        val c = bmp.getPixel(px, py)
        val r = Color.red(c) / 255f
        val g = Color.green(c) / 255f
        val b = Color.blue(c) / 255f
        when (photoAdjust.kind) {
            PhotoAdjustmentKind.Levels -> {
                photoAdjust = photoAdjust.copy(levels = applyLevelsTonePicker(photoAdjust.levels, picker, r, g, b))
            }
            PhotoAdjustmentKind.Curves -> {
                var cs = photoAdjust.curveSet
                val hadPencil = photoAdjust.curvePencil || cs.hasAnyPencil()
                if (hadPencil) {
                    cs = cs.copy(
                        master = cs.masterPencil?.let { fitCurveFromPencilMap(it) } ?: cs.master,
                        red = cs.redPencil?.let { fitCurveFromPencilMap(it) } ?: cs.red,
                        green = cs.greenPencil?.let { fitCurveFromPencilMap(it) } ?: cs.green,
                        blue = cs.bluePencil?.let { fitCurveFromPencilMap(it) } ?: cs.blue,
                        masterPencil = null, redPencil = null, greenPencil = null, bluePencil = null,
                    )
                }
                cs = applyCurvesTonePicker(cs, picker, r, g, b)
                photoAdjust = photoAdjust.copy(
                    curveSet = cs,
                    curvePencil = if (hadPencil) false else photoAdjust.curvePencil,
                )
                selectedCurvePoint = -1
                curvePencilLastX = -1f
            }
            else -> return false
        }
        tonePickerArmed = null
        refreshPhotoPreview()
        refreshCurveHistogram()
        refreshLevelsHistogram()
        message = context.getString(R.string.imageEditor_photo_pickerApplied)
        bump()
        return true
    }

    fun updatePhotoAdjust(transform: (PhotoAdjustParams) -> PhotoAdjustParams) {
        if (busy) return
        val next = transform(photoAdjust)
        if (next == photoAdjust) return
        photoAdjust = next
        refreshPhotoPreview()
    }

    fun updateLevels(channel: ColorChannel, transform: (LevelsChannel) -> LevelsChannel) {
        if (busy) return
        val cur = photoAdjust.levels.forChannel(channel)
        var next = transform(cur)
        next = next.copy(
            inBlack = next.inBlack.coerceIn(0f, 254f),
            inWhite = next.inWhite.coerceIn(1f, 255f),
            gamma = next.gamma.coerceIn(0.01f, 9.99f),
            outBlack = next.outBlack.coerceIn(0f, 255f),
            outWhite = next.outWhite.coerceIn(0f, 255f),
        )
        if (next.inWhite <= next.inBlack) {
            val movedBlack = abs(next.inBlack - cur.inBlack) > 1e-4f && abs(next.inWhite - cur.inWhite) <= 1e-4f
            next = if (movedBlack) next.copy(inBlack = (next.inWhite - 1f).coerceAtLeast(0f))
            else next.copy(inWhite = (next.inBlack + 1f).coerceAtMost(255f))
        }
        if (next.outWhite <= next.outBlack) {
            val movedBlack = abs(next.outBlack - cur.outBlack) > 1e-4f && abs(next.outWhite - cur.outWhite) <= 1e-4f
            next = if (movedBlack) next.copy(outBlack = (next.outWhite - 1f).coerceAtLeast(0f))
            else next.copy(outWhite = (next.outBlack + 1f).coerceAtMost(255f))
        }
        val levels = photoAdjust.levels.withChannel(channel, next)
        if (levels == photoAdjust.levels) return
        photoAdjust = photoAdjust.copy(levels = levels)
        refreshPhotoPreview()
    }

    fun resetPhotoAdjust() {
        if (busy) return
        comparing = false
        val next = photoAdjust.resetCurrent()
        photoAdjust = next
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        previewGeneration += 1
        previewJob?.cancel()
        previewJob = null
        recyclePreview()
        previewLayerId = -1L
        bump()
        refreshCurveHistogram()
    }

    private fun refreshPhotoPreview() {
        comparing = false
        previewGeneration += 1
        val generation = previewGeneration
        previewJob?.cancel()
        val layer = selectedLayer
        val params = photoAdjust
        if (layer == null || isPhotoAdjustNeutral(params)) {
            recyclePreview()
            previewLayerId = -1L
            bump()
            return
        }
        val channel = activeChannel
        val src = layer.bitmap
        previewLayerId = layer.id
        previewJob = scope.launch {
            delay(55)
            val out = withContext(Dispatchers.Default) {
                val scaled = scaleToMaxSide(src, PREVIEW_SIDE)
                val res = renderPhotoAdjust(scaled, params, channel)
                if (scaled !== src && !scaled.isRecycled) scaled.recycle()
                res
            }
            if (generation == previewGeneration && previewLayerId == layer.id) {
                val old = previewBitmap
                previewBitmap = out
                if (old != null && old !== out && !old.isRecycled) old.recycle()
                bump()
            } else {
                out.recycle()
            }
        }
    }

    fun applyPhotoAdjustment() {
        if (!hasImage || busy) return
        val params = photoAdjust
        if (isPhotoAdjustNeutral(params)) return
        val layer = selectedLayer ?: return
        val layerId = layer.id
        val channel = activeChannel
        val src = layer.bitmap
        previewGeneration += 1
        previewJob?.cancel()
        previewJob = null
        pushUndo()
        clearEraseMaskInternal()
        photoAdjust = PhotoAdjustParams()
        selectedCurvePoint = -1
        recyclePreview()
        previewLayerId = -1L
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val result = withContext(Dispatchers.Default) { renderPhotoAdjust(src, params, channel) }
            withContext(Dispatchers.Main) {
                replaceLayerBitmapById(layerId, result)
                bump()
                refreshCurveHistogram()
            }
        }
    }

    // ---- PS-style channel curve editor -----------------------------------

    fun setCurveChannel(channel: ColorChannel) {
        if (busy || photoAdjust.curveChannel == channel) return
        photoAdjust = photoAdjust.copy(curveChannel = channel)
        if (channel == ColorChannel.Rgb) curveIsolated = false
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        refreshCurveHistogram()
    }

    fun refreshCurveHistogram() {
        val layer = selectedLayer
        val channel = photoAdjust.curveChannel
        if (layer == null) {
            curveHistogram = IntArray(256)
            levelsHistogram = IntArray(256)
            return
        }
        val src = layer.bitmap
        scope.launch {
            val pair = withContext(Dispatchers.Default) {
                try {
                    val scaled = scaleToMaxSide(src, 192)
                    val h64 = computeHistogram(scaled, channel, 64)
                    val h256 = computeHistogram(scaled, channel, 256)
                    if (scaled !== src && !scaled.isRecycled) scaled.recycle()
                    h64 to h256
                } catch (_: Throwable) {
                    IntArray(64) to IntArray(256)
                }
            }
            curveHistogram = pair.second
            levelsHistogram = pair.second
        }
    }

    fun refreshLevelsHistogram() {
        val layer = selectedLayer ?: run { levelsHistogram = IntArray(256); return }
        val channel = photoAdjust.levelsChannel
        val src = layer.bitmap
        scope.launch {
            val hist = withContext(Dispatchers.Default) {
                try {
                    val scaled = scaleToMaxSide(src, 192)
                    val h = computeHistogram(scaled, channel, 256)
                    if (scaled !== src && !scaled.isRecycled) scaled.recycle()
                    h
                } catch (_: Throwable) {
                    IntArray(256)
                }
            }
            levelsHistogram = hist
        }
    }

    /** Levels Auto (PhotoCraft rule): clips the 0.1 % tails of the active channel's histogram. */
    fun autoLevels() {
        if (busy) return
        val layer = selectedLayer
        val channel = photoAdjust.levelsChannel
        val src = layer?.bitmap
        if (src == null) {
            val next = photoAdjust.levels.withChannel(channel, LevelsChannel())
            photoAdjust = photoAdjust.copy(levels = next)
            refreshPhotoPreview()
            return
        }
        scope.launch {
            val counts = withContext(Dispatchers.Default) {
                try {
                    val scaled = scaleToMaxSide(src, 256)
                    val h = computeHistogram(scaled, channel, 256)
                    if (scaled !== src && !scaled.isRecycled) scaled.recycle()
                    h
                } catch (_: Throwable) {
                    IntArray(256)
                }
            }
            if (busy) return@launch
            val current = when (channel) {
                ColorChannel.Rgb -> photoAdjust.levels.master
                ColorChannel.Red -> photoAdjust.levels.red
                ColorChannel.Green -> photoAdjust.levels.green
                ColorChannel.Blue -> photoAdjust.levels.blue
            }
            val updated = autoLevelsFor(current, counts)
            photoAdjust = photoAdjust.copy(levels = photoAdjust.levels.withChannel(channel, updated))
            levelsHistogram = counts
            refreshPhotoPreview()
        }
    }

    fun selectCurvePoint(index: Int) {
        selectedCurvePoint = if (index in 0 until photoAdjust.curveSet.forChannel(photoAdjust.curveChannel).size) index else -1
    }

    fun addCurvePoint(x: Float, y: Float) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val pts = photoAdjust.curveSet.forChannel(channel).toMutableList()
        // PhotoCraft works in whole levels (0..255). A press within two input levels of an
        // existing point selects that point instead of creating a duplicate (CurveRules::insert).
        val vx = (x * 255f).roundToInt().coerceIn(0, 255)
        val vy = (y * 255f).roundToInt().coerceIn(0, 255)
        // End points are edited through the tone-bar clipping handles, never selected on the plot.
        var same = -1
        for (i in 1 until pts.lastIndex) {
            if (abs((pts[i].x * 255f).roundToInt() - vx) < 2) { same = i; break }
        }
        if (same >= 0) {
            selectedCurvePoint = same
            return
        }
        if (pts.size >= MAX_CURVE_POINTS) {
            message = context.getString(R.string.imageEditor_photo_curveLimit)
            return
        }
        val idx = pts.indexOfFirst { it.x > vx / 255f }
        if (idx <= 0 || idx >= pts.size) return
        val px = pts[idx - 1].x
        val qx = pts[idx].x
        val nx = vx / 255f
        val ny = vy / 255f
        if (qx - px < 2f * MIN_CURVE_GAP) return
        val cx = nx.coerceIn(px + MIN_CURVE_GAP, qx - MIN_CURVE_GAP)
        pts.add(idx, CurvePoint(cx, ny))
        selectedCurvePoint = idx
        if (photoAdjust.curvePencil) {
            // Adding a point while in Pencil mode switches the active channel to points.
            val cs = photoAdjust.curveSet.withChannel(channel, pts).withChannelPencil(channel, null)
            photoAdjust = photoAdjust.copy(curveSet = cs)
        } else {
            photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannel(channel, pts))
        }
        refreshPhotoPreview()
    }

    /**
     * Moves a control point exactly like PhotoCraft's CurveRules::move_to: inputs and outputs
     * snap to whole levels, the input stays at least one level from its neighbours, and BOTH
     * end points move on both axes (dragging the left end right clips the input black point,
     * dragging the right end left clips input white).
     */
    fun moveCurvePoint(index: Int, x: Float, y: Float) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val cur = photoAdjust.curveSet.forChannel(channel)
        if (index !in cur.indices) return
        val pts = cur.toMutableList()
        val loLevel = if (index > 0) (pts[index - 1].x * 255f).roundToInt() + 1 else 0
        val hiLevel = if (index < pts.lastIndex) (pts[index + 1].x * 255f).roundToInt() - 1 else 255
        val vx = (x * 255f).roundToInt().coerceIn(loLevel, hiLevel.coerceAtLeast(loLevel)).coerceIn(0, 255)
        val vy = (y * 255f).roundToInt().coerceIn(0, 255)
        val updated = CurvePoint(vx / 255f, vy / 255f, pts[index].corner)
        if (pts[index] == updated) return
        pts[index] = updated
        selectedCurvePoint = index
        photoAdjust = photoAdjust.copy(
            curveSet = photoAdjust.curveSet.withChannel(channel, pts),
        )
        refreshPhotoPreview()
    }

    /**
     * Tone-bar clipping handles (bottom input bar and right output bar):
     * 0 = input black (left end point X), 1 = input white (right end point X),
     * 2 = output black (left end point Y), 3 = output white (right end point Y).
     * Values snap to whole levels; input handles stay ordered between neighbours and output
     * handles stay ordered black < white, so the bars can only crop, never invert.
     */
    fun setCurveClipHandle(handle: Int, value: Float) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val cur = photoAdjust.curveSet.forChannel(channel)
        if (cur.size < 2) return
        val pts = cur.toMutableList()
        when (handle) {
            CURVE_CLIP_INPUT_BLACK, CURVE_CLIP_INPUT_WHITE -> {
                val idx = if (handle == CURVE_CLIP_INPUT_BLACK) 0 else pts.lastIndex
                val lo = if (idx > 0) (pts[idx - 1].x * 255f).roundToInt() + 1 else 0
                val hi = if (idx < pts.lastIndex) (pts[idx + 1].x * 255f).roundToInt() - 1 else 255
                val vx = (value * 255f).roundToInt().coerceIn(lo, hi.coerceAtLeast(lo)).coerceIn(0, 255)
                pts[idx] = CurvePoint(vx / 255f, pts[idx].y, pts[idx].corner)
            }
            CURVE_CLIP_OUTPUT_BLACK, CURVE_CLIP_OUTPUT_WHITE -> {
                val idx = if (handle == CURVE_CLIP_OUTPUT_BLACK) 0 else pts.lastIndex
                val otherY = (pts[if (idx == 0) pts.lastIndex else 0].y * 255f).roundToInt()
                val lo = if (handle == CURVE_CLIP_OUTPUT_WHITE) (otherY + 1).coerceAtMost(255) else 0
                val hi = if (handle == CURVE_CLIP_OUTPUT_BLACK) (otherY - 1).coerceAtLeast(0) else 255
                val vy = (value * 255f).roundToInt().coerceIn(lo, hi.coerceAtLeast(lo)).coerceIn(0, 255)
                pts[idx] = CurvePoint(pts[idx].x, vy / 255f, pts[idx].corner)
            }
            else -> return
        }
        if (pts == cur) return
        photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannel(channel, pts))
        refreshPhotoPreview()
    }

    fun setCurvePointInput(index: Int, x: Float) {
        val pts = photoAdjust.curveSet.forChannel(photoAdjust.curveChannel)
        if (index !in pts.indices) return
        moveCurvePoint(index, x, pts[index].y)
    }

    fun setCurvePointOutput(index: Int, y: Float) {
        val pts = photoAdjust.curveSet.forChannel(photoAdjust.curveChannel)
        if (index !in pts.indices) return
        moveCurvePoint(index, pts[index].x, y)
    }

    /** PhotoCraft's Corner box: breaks the spline at the selected interior point. */
    fun setCurvePointCorner(index: Int, corner: Boolean) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val pts = photoAdjust.curveSet.forChannel(channel).toMutableList()
        if (index !in pts.indices) return
        if (pts[index].corner == corner) return
        pts[index] = pts[index].copy(corner = corner)
        photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannel(channel, pts))
        selectedCurvePoint = index
        refreshPhotoPreview()
    }

    fun removeSelectedCurvePoint() {
        removeCurvePointAt(selectedCurvePoint)
    }

    /** Removes an interior point (endpoints stay; PhotoCraft CurveRules::can_delete_point). */
    fun removeCurvePointAt(index: Int) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val pts = photoAdjust.curveSet.forChannel(channel).toMutableList()
        if (index <= 0 || index >= pts.lastIndex) return
        pts.removeAt(index)
        selectedCurvePoint = -1
        photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannel(channel, pts))
        refreshPhotoPreview()
    }

    // ---- curve mode: control points vs freehand pencil --------------------

    fun setCurvePencilMode(pencil: Boolean) {
        if (busy || photoAdjust.curvePencil == pencil) return
        val channel = photoAdjust.curveChannel
        var set = photoAdjust.curveSet
        if (pencil && set.pencilForChannel(channel) == null) {
            set = set.withChannelPencil(channel, pencilMapFromCurve(set.forChannel(channel)))
        }
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        if (photoAdjust.curvePencil && !pencil && set.pencilForChannel(channel)?.let { !isIdentityCurveMap(it) } == true) {
            // Switching back to Points keeps a faithful approximation of the drawn curve,
            // mapped back into the channel's current input/output clipping range.
            val fitted = fitCurveFromPencilMap(set.pencilForChannel(channel)!!)
            set = set.withChannel(channel, applyCurveClipRange(fitted, set.forChannel(channel)))
        }
        photoAdjust = photoAdjust.copy(curveSet = set, curvePencil = pencil)
        refreshPhotoPreview()
    }

    /** Call when a pencil stroke starts: guarantees a pencil ramp exists for the active channel. */
    fun beginCurvePencilStroke() {
        if (busy) return
        val channel = photoAdjust.curveChannel
        curvePencilLastX = -1f
        if (!photoAdjust.curvePencil) return
        if (photoAdjust.curveSet.pencilForChannel(channel) == null) {
            val map = pencilMapFromCurve(photoAdjust.curveSet.forChannel(channel))
            photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannelPencil(channel, map))
        }
    }

    /** Paints a freehand output value at normalized input [x] (0..1); spans from the last x. */
    fun drawCurvePencil(x: Float, y: Float) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val nx = x.coerceIn(0f, 1f)
        val ny = y.coerceIn(0f, 1f)
        val base = photoAdjust.curveSet.pencilForChannel(channel)
            ?: pencilMapFromCurve(photoAdjust.curveSet.forChannel(channel))
        val map = base.toMutableList()
        val last = map.lastIndex
        val i1 = (nx * last).roundToInt().coerceIn(0, last)
        val i0 = if (curvePencilLastX < 0f) i1 else (curvePencilLastX * last).roundToInt().coerceIn(0, last)
        val lo = minOf(i0, i1)
        val hi = maxOf(i0, i1)
        if (hi == lo) {
            map[lo] = ny
        } else {
            val from = if (i1 >= i0) map[i0] else ny
            val to = if (i1 >= i0) ny else map[i1]
            for (i in lo..hi) {
                val t = (i - lo).toFloat() / (hi - lo)
                map[i] = (from + (to - from) * t).coerceIn(0f, 1f)
            }
        }
        curvePencilLastX = nx
        selectedCurvePoint = -1
        photoAdjust = photoAdjust.copy(
            curvePencil = true,
            curveSet = photoAdjust.curveSet.withChannelPencil(channel, map),
        )
    }

    fun endCurvePencilStroke() {
        if (curvePencilLastX < 0f) return
        curvePencilLastX = -1f
        refreshPhotoPreview()
    }

    fun smoothCurvePencil() {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val map = photoAdjust.curveSet.pencilForChannel(channel) ?: return
        val smoothed = smoothCurveMap(map)
        photoAdjust = photoAdjust.copy(curveSet = photoAdjust.curveSet.withChannelPencil(channel, smoothed))
        refreshPhotoPreview()
    }

    /** Converts the active channel's pencil ramp back into control points (photo "Pencil → Points"). */
    fun fitCurvePointsFromPencil() {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val map = photoAdjust.curveSet.pencilForChannel(channel) ?: return
        val points = applyCurveClipRange(fitCurveFromPencilMap(map), photoAdjust.curveSet.forChannel(channel))
        photoAdjust = photoAdjust.copy(
            curveSet = photoAdjust.curveSet.withChannel(channel, points),
            curvePencil = false,
        )
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        refreshPhotoPreview()
    }

    fun resetCurrentCurve() {
        if (busy) return
        val channel = photoAdjust.curveChannel
        photoAdjust = photoAdjust.copy(
            curveSet = photoAdjust.curveSet
                .withChannel(channel, IdentityCurve)
                .withChannelPencil(channel, null),
        )
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        refreshPhotoPreview()
    }

    fun applyCurvePreset(kind: CurvePresetKind) {
        if (busy) return
        val channel = photoAdjust.curveChannel
        val points = curvePresetPoints(kind)
        photoAdjust = photoAdjust.copy(
            curveSet = photoAdjust.curveSet
                .withChannel(channel, points)
                .withChannelPencil(channel, if (kind == CurvePresetKind.Default) null else pencilMapFromCurve(points)),
        )
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        refreshPhotoPreview()
    }

    /** Saves the whole curve set (all channels) under a user-given name. */
    fun saveCurvePreset(name: String) {
        val clean = name.trim()
        if (clean.isEmpty()) return
        val preset = photoAdjust.curveSet
        curvePresets = curvePresets.filterNot { it.first == clean } + (clean to preset)
        message = context.getString(R.string.imageEditor_photo_curvePresetSaved, clean)
    }

    fun loadCurvePreset(index: Int) {
        if (busy) return
        val entry = curvePresets.getOrNull(index) ?: return
        photoAdjust = photoAdjust.copy(curveSet = entry.second)
        selectedCurvePoint = -1
        curvePencilLastX = -1f
        refreshPhotoPreview()
    }

    fun deleteCurvePreset(index: Int) {
        if (index !in curvePresets.indices) return
        curvePresets = curvePresets.filterIndexed { i, _ -> i != index }
    }

    fun loadCubeLut(uri: Uri) {
        if (busy) return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() } ?: return@withContext null
                    val lut = parseCubeLut(text) ?: return@withContext null
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "Custom.cube"
                    lut to name
                } catch (_: Throwable) {
                    null
                }
            }
            if (loaded == null) {
                message = context.getString(R.string.imageEditor_photo_lookup_invalid)
            } else {
                val (lut, name) = loaded
                val next = photoAdjust.copy(
                    kind = PhotoAdjustmentKind.ColorLookup,
                    lookup = photoAdjust.lookup.copy(lookIndex = 5, custom = lut, customName = name),
                )
                photoAdjust = next
                refreshPhotoPreview()
                message = context.getString(R.string.imageEditor_photo_lookup_loaded, name)
            }
        }
    }

    // ---- brush -----------------------------------------------------------

    private fun actualBrushWidth(): Float = brushSize * max(docW, docH) / 1000f

    private fun buildBrushPaint(): Paint {
        val width = actualBrushWidth().coerceAtLeast(1f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = width
        }
        if (brushMode == BrushMode.Eraser) {
            paint.color = Color.TRANSPARENT
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            paint.alpha = (brushOpacity.coerceIn(0.1f, 1f) * 255f).toInt()
        } else {
            paint.color = brushColor
            paint.alpha = (brushOpacity.coerceIn(0.05f, 1f) * 255f).toInt()
            when (brushMode) {
                BrushMode.Soft -> paint.maskFilter = BlurMaskFilter(width * 0.45f, BlurMaskFilter.Blur.NORMAL)
                BrushMode.Marker -> paint.alpha = (brushOpacity.coerceIn(0.05f, 1f) * 150f).toInt()
                else -> {}
            }
        }
        return paint
    }

    fun beginStroke(x: Float, y: Float) {
        if (!hasImage || busy) return
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        val layer = layers[idx]
        if (!layer.visible) return
        discardPreview()
        if (brushMode == BrushMode.Clone && cloneSource == null) {
            cloneSource = x to y
            message = context.getString(R.string.imageEditor_brush_cloneSourceSet)
            bump()
            return
        }
        if (brushMode in setOf(BrushMode.Clone, BrushMode.Heal, BrushMode.Smudge, BrushMode.Dodge, BrushMode.Burn, BrushMode.Liquify)) {
            beginAdvancedStroke(idx, layer, x, y)
            return
        }
        pushUndo()
        // The eraser clears real alpha on the layer regardless of the selected view
        // channel; only paint strokes are restricted to a single colour channel.
        if (activeChannel != ColorChannel.Rgb && brushMode != BrushMode.Eraser) {
            beginChannelStroke(idx, layer, x, y)
            return
        }
        val copy = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        replaceLayer(idx, layer.copy(bitmap = copy))
        strokeLayerIdx = idx
        strokeCanvas = Canvas(copy)
        strokePaint = buildBrushPaint()
        strokeLastX = x
        strokeLastY = y
        strokeActive = true
        // A tap leaves a dot.
        strokeCanvas?.drawLine(x, y, x + 0.01f, y, strokePaint!!)
        bump()
    }

    private fun beginAdvancedStroke(idx: Int, layer: ImageLayer, x: Float, y: Float) {
        pushUndo()
        val working = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
        replaceLayer(idx, layer.copy(bitmap = working))
        advSrc = if (brushMode == BrushMode.Clone || brushMode == BrushMode.Liquify) layer.bitmap.copy(Bitmap.Config.ARGB_8888, false) else null
        advWorking = working
        advStartX = x; advStartY = y; advLastX = x; advLastY = y
        strokeLastX = x; strokeLastY = y
        strokeActive = true
        strokeLayerIdx = idx
        val radius = actualBrushWidth() * 0.5f
        when (brushMode) {
            BrushMode.Clone -> cloneSource?.let { cloneDab(advSrc!!, working, x, y, it.first, it.second, radius, brushOpacity) }
            BrushMode.Heal -> healDab(working, x, y, radius, brushOpacity)
            BrushMode.Dodge -> dodgeBurnDab(working, x, y, radius, dodge = true, opacity = brushOpacity)
            BrushMode.Burn -> dodgeBurnDab(working, x, y, radius, dodge = false, opacity = brushOpacity)
            else -> {}
        }
        bump()
    }

    private fun beginChannelStroke(idx: Int, layer: ImageLayer, x: Float, y: Float) {
        val base = layer.bitmap
        val working = base.copy(Bitmap.Config.ARGB_8888, true)
        replaceLayer(idx, layer.copy(bitmap = working))
        val mask = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        val maskCanvas = Canvas(mask)
        strokeLastX = x
        strokeLastY = y
        val width = actualBrushWidth().coerceAtLeast(1f)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            strokeWidth = width
            color = Color.WHITE
            if (brushMode == BrushMode.Soft) maskFilter = BlurMaskFilter(width * 0.45f, BlurMaskFilter.Blur.NORMAL)
        }
        val op = brushOpacity.coerceIn(0.05f, 1f) * (if (brushMode == BrushMode.Marker) 0.6f else 1f)
        strokeChannelMode = true
        strokeChannelBase = base
        strokeChannelWorking = working
        strokeChannelMask = mask
        strokeChannelCanvas = maskCanvas
        strokeChannelPaint = paint
        strokeChannelWidth = width
        strokeChannelValue = if (brushMode == BrushMode.Eraser) 0 else channelComponent(brushColor, activeChannel)
        strokeChannelOpacity = op.coerceIn(0f, 1f)
        maskCanvas.drawLine(x, y, x + 0.01f, y, paint)
        applyChannelMaskDirty(x, y, x + 0.01f, y)
        bump()
    }

    private fun applyChannelMaskDirty(x0: Float, y0: Float, x1: Float, y1: Float) {
        val base = strokeChannelBase ?: return
        val working = strokeChannelWorking ?: return
        val mask = strokeChannelMask ?: return
        val pad = (strokeChannelWidth / 2f + 3f).roundToInt()
        val l = (min(x0, x1).toInt() - pad).coerceAtLeast(0)
        val t = (min(y0, y1).toInt() - pad).coerceAtLeast(0)
        val r = (max(x0, x1).toInt() + pad).coerceAtMost(docW - 1)
        val b = (max(y0, y1).toInt() + pad).coerceAtMost(docH - 1)
        if (r < l || b < t) return
        applyChannelMaskRegion(base, working, mask, activeChannel, strokeChannelValue, strokeChannelOpacity, l, t, r, b)
    }

    fun dragStroke(x: Float, y: Float) {
        val working = advWorking
        if (strokeActive && working != null) {
            val radius = actualBrushWidth() * 0.5f
            val dx = x - advLastX; val dy = y - advLastY
            when (brushMode) {
                BrushMode.Clone -> cloneSource?.let { cs ->
                    cloneDab(advSrc!!, working, x, y, cs.first + (x - advStartX), cs.second + (y - advStartY), radius, brushOpacity)
                }
                BrushMode.Heal -> healDab(working, x, y, radius, brushOpacity)
                BrushMode.Smudge -> smudgeDab(working, x, y, dx, dy, radius, brushOpacity)
                BrushMode.Dodge -> dodgeBurnDab(working, x, y, radius, dodge = true, opacity = brushOpacity)
                BrushMode.Burn -> dodgeBurnDab(working, x, y, radius, dodge = false, opacity = brushOpacity)
                BrushMode.Liquify -> advSrc?.let { src ->
                    liquifyDab(src, working, x, y, radius, dx, dy, liquifyMode, brushOpacity.coerceAtLeast(0.2f))
                }
                else -> {}
            }
            advLastX = x; advLastY = y
            bump()
            return
        }
        if (strokeChannelMode) {
            val c = strokeChannelCanvas ?: return
            val p = strokeChannelPaint ?: return
            c.drawLine(strokeLastX, strokeLastY, x, y, p)
            applyChannelMaskDirty(strokeLastX, strokeLastY, x, y)
            strokeLastX = x
            strokeLastY = y
            bump()
            return
        }
        if (!strokeActive) return
        val c = strokeCanvas ?: return
        val p = strokePaint ?: return
        c.drawLine(strokeLastX, strokeLastY, x, y, p)
        strokeLastX = x
        strokeLastY = y
        bump()
    }

    fun endStroke() {
        if (advWorking != null) {
            advWorking = null
            advSrc?.let { if (!it.isRecycled && layers.none { l -> l.bitmap === it }) it.recycle() }
            advSrc = null
            strokeActive = false
            strokeLayerIdx = -1
            bump()
            return
        }
        if (strokeChannelMode) {
            strokeChannelMode = false
            strokeChannelCanvas = null
            strokeChannelPaint = null
            strokeChannelBase = null
            strokeChannelWorking = null
            strokeChannelMask?.recycle()
            strokeChannelMask = null
            bump()
            return
        }
        if (!strokeActive) return
        strokeActive = false
        strokeCanvas = null
        strokePaint = null
        strokeLayerIdx = -1
        bump()
    }

    /**
     * Aborts an in-progress brush stroke without leaving any change on the image.
     * Used when a second finger touches the canvas to start pinch-zoom / two-finger pan:
     * the gesture belongs to the viewport only, so the accidental single-finger stroke is
     * rolled back (undo snapshot for paint strokes, base bitmap for channel strokes).
     */
    fun cancelActiveBrushStroke() {
        if (advWorking != null || strokeActive) {
            advWorking = null
            advSrc?.let { if (!it.isRecycled && layers.none { l -> l.bitmap === it }) it.recycle() }
            advSrc = null
            strokeActive = false
            strokeCanvas = null
            strokePaint = null
            strokeLayerIdx = -1
            val snap = undoStack.removeLastOrNull()
            if (snap != null) {
                layers = snap.layers
                selectedId = snap.selectedId
                docW = snap.docW
                docH = snap.docH
            }
            updateHistoryCounts()
            bump()
            return
        }
        if (strokeChannelMode) {
            val idx = layers.indexOfFirst { it.id == selectedId }
            val base = strokeChannelBase
            if (base != null && idx >= 0) {
                replaceLayer(idx, layers[idx].copy(bitmap = base.copy(Bitmap.Config.ARGB_8888, true), shape = null))
            }
            strokeChannelMode = false
            strokeChannelCanvas = null
            strokeChannelPaint = null
            strokeChannelBase = null
            strokeChannelWorking = null
            strokeChannelMask?.let { if (!it.isRecycled) it.recycle() }
            strokeChannelMask = null
            bump()
        }
    }

    // ---- AI erase brush ---------------------------------------------------

    fun eraseMask(): Bitmap? = eraseMaskBitmap

    private fun eraseBrushWidth(): Float =
        (eraseBrushSize * max(docW, docH) / 1000f).coerceAtLeast(1f)

    private fun buildEraseMaskPaint(): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = eraseBrushWidth()
        color = Color.WHITE
    }

    fun beginErase(x: Float, y: Float) {
        if (!hasImage || busy) return
        if (eraseMaskBitmap == null || docW <= 0 || docH <= 0) {
            eraseMaskBitmap = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
            eraseMaskCanvas = Canvas(eraseMaskBitmap!!)
        }
        val paint = buildEraseMaskPaint()
        eraseMaskCanvas?.drawLine(x, y, x + 0.01f, y, paint)
        eraseLastX = x
        eraseLastY = y
        eraseActive = true
        hasEraseMask = true
        bump()
    }

    fun dragErase(x: Float, y: Float) {
        if (!eraseActive || busy) return
        val c = eraseMaskCanvas ?: return
        c.drawLine(eraseLastX, eraseLastY, x, y, buildEraseMaskPaint())
        eraseLastX = x
        eraseLastY = y
        bump()
    }

    fun endErase() {
        if (!eraseActive) return
        eraseActive = false
        bump()
    }

    fun clearEraseMask() {
        if (busy) return
        clearEraseMaskInternal()
        bump()
    }

    private fun clearEraseMaskInternal() {
        eraseActive = false
        eraseMaskCanvas = null
        val mask = eraseMaskBitmap
        eraseMaskBitmap = null
        if (mask != null && !mask.isRecycled) mask.recycle()
        hasEraseMask = false
    }

    fun applyErase() {
        if (!hasImage || busy) return
        val mask = eraseMaskBitmap
        if (mask == null || !hasEraseMask) {
            message = context.getString(R.string.imageEditor_erase_empty)
            return
        }
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return
        discardPreview()
        val layer = layers[idx]
        val layerId = layer.id
        val src = layer.bitmap
        val mode = eraseMode
        pushUndo()
        runBusy(context.getString(R.string.imageEditor_loading)) {
            val result = withContext(Dispatchers.Default) {
                try {
                    applyEraseMask(src, mask, mode)
                } catch (t: Throwable) {
                    null
                }
            }
            withContext(Dispatchers.Main) {
                if (result != null) {
                    replaceLayerBitmapById(layerId, result)
                    message = context.getString(R.string.imageEditor_erase_done)
                }
                clearEraseMaskInternal()
                bump()
            }
        }
    }

    // ---- text & stickers -------------------------------------------------

    fun addTextAt(x: Float, y: Float): Boolean {
        if (!hasImage || busy) return false
        if (textValue.isBlank()) {
            message = context.getString(R.string.imageEditor_text_empty)
            return false
        }
        val idx = layers.indexOfFirst { it.id == selectedId }
        if (idx < 0) return false
        discardPreview()
        pushUndo()
        val layer = layers[idx]
        val scale = max(docW, docH) / 1000f
        val channel = activeChannel
        if (channel == ColorChannel.Rgb) {
            val copy = layer.bitmap.copy(Bitmap.Config.ARGB_8888, true)
            val canvas = Canvas(copy)
            drawTextLines(canvas, x, y, buildTextPaint(scale, textColor))
            replaceLayer(idx, layer.copy(bitmap = copy))
        } else {
            val mask = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(mask)
            drawTextLines(canvas, x, y, buildTextPaint(scale, Color.WHITE))
            val value = channelComponent(textColor, channel)
            val updated = applyChannelMask(layer.bitmap, mask, channel, value, 1f)
            mask.recycle()
            replaceLayer(idx, layer.copy(bitmap = updated))
        }
        return true
    }

    private fun buildTextPaint(scale: Float, color: Int): Paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color
        textSize = this@ImageEditorController.textSize * scale
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, if (textBold) Typeface.BOLD else Typeface.NORMAL)
        setShadowLayer(4f * scale, 0f, 2f * scale, 0x66000000)
    }

    private fun drawTextLines(canvas: Canvas, x: Float, y: Float, paint: Paint) {
        val lineHeight = paint.textSize * 1.25f
        var baseline = y
        for (line in textValue.split('\n')) {
            canvas.drawText(line, x, baseline, paint)
            baseline += lineHeight
        }
    }

    /**
     * Places a sticker as its own layer - a live object from the first frame,
     * not a stamp - so it can still be moved, scaled and turned afterwards.
     */
    fun addStickerAt(x: Float, y: Float): Boolean {
        if (!hasImage || busy) return false
        discardPreview()
        clearEraseMaskInternal()
        commitStickerLive()
        val scale = max(docW, docH) / 1000f
        val spec = StickerSpec(
            emoji = stickerEmoji,
            shape = if (stickerEmoji == null) stickerShape else null,
            cx = x.coerceIn(0f, docW.toFloat()),
            cy = y.coerceIn(0f, docH.toFloat()),
            size = (stickerSize * scale).coerceAtLeast(12f),
            rotation = StickerSpec.normalizeDegrees(stickerRotation),
            color = stickerColor,
        )
        pushUndo()
        stickerLayerNumber += 1
        val layer = ImageLayer(
            id = nextLayerId++,
            name = context.getString(R.string.imageEditor_layers_stickerName, stickerLayerNumber),
            bitmap = buildStickerBitmap(spec),
            sticker = spec,
        )
        val list = layers.toMutableList()
        val at = (list.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: (list.size - 1)) + 1
        list.add(at.coerceIn(0, list.size), layer)
        layers = list
        selectedId = layer.id
        stickerSelectedLayerId = layer.id
        stickerLive = null
        bump()
        return true
    }

    private fun buildStickerBitmap(spec: StickerSpec): Bitmap {
        val bmp = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        drawSticker(Canvas(bmp), spec)
        return bmp
    }

    /** Writes [spec] into the sticker layer [id] and returns it. */
    private fun writeStickerLayer(id: Long, spec: StickerSpec) {
        val idx = layers.indexOfFirst { it.id == id }
        if (idx < 0) return
        replaceLayer(idx, layers[idx].copy(bitmap = buildStickerBitmap(spec), sticker = spec))
    }

    /** Tap while the Sticker tool is on: pick the topmost sticker under the finger. */
    fun selectStickerAt(x: Float, y: Float, tolerance: Float = 10f): Boolean {
        if (!hasImage || busy) return false
        val hit = layers.lastOrNull { it.visible && it.sticker?.contains(x, y, tolerance) == true }
        if (hit?.sticker != null) {
            commitStickerLive()
            discardPreview()
            selectedId = hit.id
            stickerSelectedLayerId = hit.id
            stickerSize = hit.sticker.size
            stickerRotation = hit.sticker.rotation
            stickerShape = hit.sticker.shape ?: stickerShape
            stickerEmoji = hit.sticker.emoji
            stickerColor = hit.sticker.color
            bump()
            return true
        }
        if (stickerSelectedLayerId != null) {
            commitStickerLive()
            stickerSelectedLayerId = null
            bump()
        }
        return false
    }

    /** What the finger found on the selected sticker: 1 the turn handle, 2 a corner, 0 elsewhere. */
    fun stickerHandleAt(x: Float, y: Float, tolerance: Float = 22f): Int {
        val spec = selectedStickerLayer?.sticker ?: return 0
        val (rx, ry) = spec.rotateHandle()
        if (kotlin.math.hypot((x - rx).toDouble(), (y - ry).toDouble()) <= tolerance) return 1
        for ((cx, cy) in spec.corners()) {
            if (kotlin.math.hypot((x - cx).toDouble(), (y - cy).toDouble()) <= tolerance) return 2
        }
        return 0
    }

    /** Starts dragging the selected sticker: [mode] 1 move, 2 turn, 3 scale, 4 pinch. */
    fun beginStickerDrag(x: Float, y: Float, mode: Int) {
        val layer = selectedStickerLayer ?: return
        val spec = layer.sticker ?: return
        stickerEditBase = spec
        stickerEditLayerId = layer.id
        stickerDragMode = mode
        stickerEditStartX = x
        stickerEditStartY = y
        stickerLive = spec
        bump()
    }

    /** Drags it: [x],[y] the finger in document pixels. */
    fun dragSticker(x: Float, y: Float) {
        val base = stickerEditBase ?: return
        val spec = when (stickerDragMode) {
            1 -> base.moved(x - stickerEditStartX, y - stickerEditStartY)
            2 -> {
                val from = kotlin.math.atan2((stickerEditStartY - base.cy).toDouble(), (stickerEditStartX - base.cx).toDouble())
                val to = kotlin.math.atan2((y - base.cy).toDouble(), (x - base.cx).toDouble())
                base.copy(rotation = StickerSpec.normalizeDegrees(base.rotation + Math.toDegrees(to - from).toFloat()))
            }
            3 -> {
                val start = kotlin.math.hypot((stickerEditStartX - base.cx).toDouble(), (stickerEditStartY - base.cy).toDouble())
                val now = kotlin.math.hypot((x - base.cx).toDouble(), (y - base.cy).toDouble())
                if (start < 1.0) base else base.scaled((now / start).toFloat())
            }
            else -> base
        }
        stickerLive = spec
        bump()
    }

    /** Two fingers: [scale] and [degrees] measured from where the pinch began. */
    fun pinchSticker(scale: Float, degrees: Float) {
        val base = stickerEditBase ?: return
        stickerLive = base.scaled(scale.coerceIn(0.05f, 40f))
            .copy(rotation = StickerSpec.normalizeDegrees(base.rotation + degrees))
        bump()
    }

    /** Ends the gesture and bakes what was drawn into the layer, once, undoably. */
    fun endStickerDrag() {
        val live = stickerLive
        val id = stickerEditLayerId
        val base = stickerEditBase
        stickerDragMode = 0
        stickerEditBase = null
        stickerEditLayerId = -1L
        if (live != null && base != null && id >= 0 && live != base) {
            pushUndo()
            writeStickerLayer(id, live)
            stickerSize = live.size
            stickerRotation = live.rotation
        } else {
            stickerLive = null
            bump()
        }
    }

    fun cancelStickerDrag() {
        stickerDragMode = 0
        stickerEditBase = null
        stickerEditLayerId = -1L
        stickerLive = null
        bump()
    }

    /** Panel sliders: draw the change live, bake it when the slider is let go. */
    fun previewStickerSize(size: Float) {
        val spec = stickerLive ?: selectedStickerLayer?.sticker ?: return
        stickerEditBase = stickerEditBase ?: spec
        stickerEditLayerId = selectedStickerLayer?.id ?: -1L
        stickerLive = spec.copy(size = size.coerceIn(8f, 8000f))
        bump()
    }

    fun previewStickerRotation(degrees: Float) {
        val spec = stickerLive ?: selectedStickerLayer?.sticker ?: return
        stickerEditBase = stickerEditBase ?: spec
        stickerEditLayerId = selectedStickerLayer?.id ?: -1L
        stickerLive = spec.copy(rotation = StickerSpec.normalizeDegrees(degrees))
        bump()
    }

    /** Bakes whatever the panel or a gesture left live; harmless when nothing is pending. */
    fun commitStickerLive() {
        val live = stickerLive ?: return
        val id = stickerEditLayerId
        val base = stickerEditBase
        stickerLive = null
        stickerEditBase = null
        stickerEditLayerId = -1L
        stickerDragMode = 0
        if (id >= 0 && base != null && live != base) {
            writeStickerLayer(id, live)
            stickerSize = live.size
            stickerRotation = live.rotation
        }
        bump()
    }

    /** Puts the selected sticker back in the middle of the canvas. */
    fun centerSelectedSticker() {
        val layer = selectedStickerLayer ?: return
        val spec = layer.sticker ?: return
        pushUndo()
        writeStickerLayer(layer.id, spec.copy(cx = docW / 2f, cy = docH / 2f))
        bump()
    }

    /** Drops the selection box, keeping whatever the handles left in place. */
    fun deselectSticker() {
        commitStickerLive()
        stickerSelectedLayerId = null
        bump()
    }

    /** Mirrors the selected sticker, keeping its centre, size and angle. */
    fun flipSelectedSticker(horizontal: Boolean) {
        commitStickerLive()
        val layer = selectedStickerLayer ?: return
        val spec = layer.sticker ?: return
        pushUndo()
        val next = if (horizontal) spec.copy(flipH = !spec.flipH) else spec.copy(flipV = !spec.flipV)
        writeStickerLayer(layer.id, next)
        bump()
    }

    /** Re-dresses the selected sticker in place: another figure, emoji or colour. */
    fun restyleSelectedSticker(emoji: String?, shape: StickerShape?, color: Int? = null) {
        val layer = selectedStickerLayer ?: return
        val spec = layer.sticker ?: return
        val next = spec.copy(
            emoji = emoji,
            shape = if (emoji == null) (shape ?: spec.shape ?: StickerShape.Circle) else null,
            color = color ?: spec.color,
        )
        pushUndo()
        writeStickerLayer(layer.id, next)
        bump()
    }

    /** Merges the selected sticker into an ordinary bitmap layer. */
    fun mergeSelectedSticker() {
        commitStickerLive()
        val layer = selectedStickerLayer ?: return
        val idx = layers.indexOfFirst { it.id == layer.id }
        if (idx < 0) return
        pushUndo()
        replaceLayer(idx, layer.copy(sticker = null))
        stickerSelectedLayerId = null
        bump()
    }

    // ---- exporting -------------------------------------------------------

    fun export(format: ExportFormat) {
        if (!hasImage || busy) return
        busy = true
        busyText = context.getString(R.string.imageEditor_exporting)
        message = null
        val channel = activeChannel
        val hidden = hiddenChannels
        val quality = exportQuality
        scope.launch {
            val text = withContext(Dispatchers.IO) {
                var flat: Bitmap? = null
                var view: Bitmap? = null
                try {
                    flat = flattenDocument(forJpeg = format == ExportFormat.Jpg)
                    view = applyExportChannelView(flat, channel, hidden)
                    val name = "CyrilPhoto_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + format.extension
                    saveBitmap(context, view, format, name, quality)
                } catch (t: Throwable) {
                    context.getString(R.string.imageEditor_saveFailed, t.message ?: t.javaClass.simpleName)
                } finally {
                    if (view != null && view !== flat) view.recycle()
                    flat?.recycle()
                }
            }
            busy = false
            busyText = null
            message = text
        }
    }

    /** Flattens the current document into a fresh bitmap for the built-in toolbox. */
    fun createToolboxInput(): Bitmap? {
        if (!hasImage || busy) return null
        discardPreview()
        clearEraseMaskInternal()
        return flattenDocument(false)
    }

    /**
     * Sends a toolbox result back into the editor. With [replaceDocument] the result becomes the
     * new document (undoable); otherwise it is added as a new layer above the selected one.
     */
    fun importToolboxResult(source: Bitmap, replaceDocument: Boolean) {
        if (!hasImage || busy) return
        discardPreview()
        clearEraseMaskInternal()
        val result = try { source.copy(Bitmap.Config.ARGB_8888, true) } catch (_: Throwable) { return }
        pushUndo()
        if (replaceDocument) {
            val layer = ImageLayer(nextLayerId++, context.getString(R.string.imageEditor_toolbox), result)
            layers = listOf(layer)
            selectedId = layer.id
            docW = result.width
            docH = result.height
            cropRect = NormRect()
            cropAspect = CropAspect.Free
            perspectiveActive = false
            perspectiveCorners = defaultPerspectiveCorners()
            clearSelectionInternal()
            compositeThumb = null
            channelThumbs = listOf(null, null, null)
            val prev = originalBitmap
            originalBitmap = try { result.copy(Bitmap.Config.ARGB_8888, false) } catch (_: Throwable) { null }
            if (prev != null && prev !== originalBitmap && !prev.isRecycled) prev.recycle()
            documentSerial += 1
        } else {
            val sized = if (result.width == docW && result.height == docH) result else {
                val scaled = resizeBitmapTo(result, docW, docH)
                result.recycle()
                scaled
            }
            layerNumber += 1
            val layer = ImageLayer(
                id = nextLayerId++,
                name = context.getString(R.string.imageEditor_layers_defaultName, layerNumber),
                bitmap = sized,
            )
            val list = layers.toMutableList()
            val at = (list.indexOfFirst { it.id == selectedId }.takeIf { it >= 0 } ?: (list.size - 1)) + 1
            list.add(at.coerceIn(0, list.size), layer)
            layers = list
            selectedId = layer.id
        }
        bump()
    }

    private fun flattenDocument(forJpeg: Boolean): Bitmap {
        val out = Bitmap.createBitmap(docW, docH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        if (forJpeg) canvas.drawColor(Color.WHITE)
        val previewId = previewLayerId
        val hasFilterPreview = previewId >= 0 && filterPreset != FilterPreset.Original && filterStrength > 0f
        val hasPhotoPreview = previewId >= 0 && !isPhotoAdjustNeutral(photoAdjust)
        val temp = ArrayList<Bitmap>(2)
        var firstVisible = true
        for (layer in layers) {
            if (!layer.visible || layer.opacity <= 0f) continue
            var bmp = layer.bitmap
            if ((hasFilterPreview || hasPhotoPreview) && layer.id == previewId) {
                val baked = if (hasPhotoPreview) bakePhotoPreview(bmp, activeChannel, photoAdjust)
                else bakeLayerPreview(bmp, activeChannel, filterPreset, filterStrength, adjust)
                temp += baked
                bmp = baked
            }
            // Non-destructive layer styles render onto a temporary document-sized bitmap.
            val styled = if (layer.style.hasAny) renderStyledLayer(layer.copy(bitmap = bmp), docW, docH) else null
            if (styled != null) { temp += styled; bmp = styled }
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                alpha = (layer.opacity.coerceIn(0f, 1f) * 255f).toInt()
                // Blend modes need something beneath them; the bottom layer
                // sits directly on the fresh canvas (or white paper for JPG).
                xfermode = if (firstVisible) null else blendXfermode(layer.blend)
            }
            firstVisible = false
            canvas.drawBitmap(bmp, 0f, 0f, p)
        }
        for (t in temp) t.recycle()
        return out
    }

    private fun saveBitmap(context: Context, bitmap: Bitmap, format: ExportFormat, name: String, qualitySetting: Int): String {
        val compressFormat = exportCompressFormat(format)
        val quality = exportQualityFor(format, qualitySetting)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, format.mime)
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/CyrilPhoto")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
            val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: error("MediaStore insert failed")
            try {
                resolver.openOutputStream(uri)?.use { stream ->
                    if (!bitmap.compress(compressFormat, quality, stream)) error("Bitmap compression failed")
                } ?: error("Cannot open output stream")
                values.clear()
                values.put(MediaStore.Images.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                try { resolver.delete(uri, null, null) } catch (_: Throwable) {}
                throw t
            }
            return context.getString(R.string.imageEditor_saved, name)
        }
        // Android 8/9: no versioned MediaStore collection. Save to the public
        // Pictures folder when permitted, otherwise fall back to the app folder.
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
        return try {
            if (!dir.exists() && !dir.mkdirs()) error("Cannot create directory")
            val file = File(dir, name)
            FileOutputStream(file).use { stream ->
                if (!bitmap.compress(compressFormat, quality, stream)) error("Bitmap compression failed")
            }
            context.getString(R.string.imageEditor_saved, name)
        } catch (t: Throwable) {
            val fallback = File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "CyrilPhoto")
            fallback.mkdirs()
            val file = File(fallback, name)
            FileOutputStream(file).use { stream ->
                if (!bitmap.compress(compressFormat, quality, stream)) error("Bitmap compression failed")
            }
            context.getString(R.string.imageEditor_savedAppFolder, file.absolutePath)
        }
    }

    // ---- coroutine helpers ----------------------------------------------

    private fun runBusy(label: String, block: suspend () -> Unit) {
        busy = true
        busyText = label
        scope.launch {
            try {
                block()
            } finally {
                busy = false
                busyText = null
            }
        }
    }

    fun dispose() {
        previewJob?.cancel()
        cancelShapeInteraction()
        resetPuppetState()
        thumbsJob?.cancel()
        clearEraseMaskInternal()
        clearSelectionInternal()
        cancelFreeTransformInternal(clearState = true)
        val clips = clipboardItems.map { it.bitmap }.toSet()
        for (b in clips) if (!b.isRecycled) b.recycle()
        selectionClip?.bitmap?.let { if (!it.isRecycled && it !in clips) it.recycle() }
        clipboardItems = emptyList()
        clipboardSelectedId = -1L
        selectionClip = null
        hasClipboard = false
        clipboardW = 0; clipboardH = 0
        undoStack.clear()
        redoStack.clear()
        comparing = false
        clearChannelView()
        val orig = originalBitmap
        originalBitmap = null
        if (orig != null && !orig.isRecycled) orig.recycle()
    }

    companion object {
        fun blendXfermode(blend: LayerBlend): PorterDuffXfermode? = when (blend) {
            LayerBlend.Normal, LayerBlend.Hue, LayerBlend.Saturation, LayerBlend.Color, LayerBlend.Luminosity -> null
            LayerBlend.Multiply -> PorterDuffXfermode(PorterDuff.Mode.MULTIPLY)
            LayerBlend.Screen -> PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            LayerBlend.Overlay -> PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
            LayerBlend.Darken -> PorterDuffXfermode(PorterDuff.Mode.DARKEN)
            LayerBlend.Lighten -> PorterDuffXfermode(PorterDuff.Mode.LIGHTEN)
            LayerBlend.Add -> PorterDuffXfermode(PorterDuff.Mode.ADD)
            LayerBlend.ColorBurn -> PorterDuffXfermode(PorterDuff.Mode.DARKEN)
            LayerBlend.ColorDodge -> PorterDuffXfermode(PorterDuff.Mode.SCREEN)
            LayerBlend.HardLight -> PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
            LayerBlend.SoftLight -> PorterDuffXfermode(PorterDuff.Mode.OVERLAY)
            LayerBlend.Difference -> PorterDuffXfermode(PorterDuff.Mode.XOR)
            LayerBlend.Exclusion -> PorterDuffXfermode(PorterDuff.Mode.SCREEN)
        }

        /** Applies a PhotoCraft/Photoshop-style layer blend mode; API 29+ uses native BlendMode. */
        fun applyBlend(paint: Paint, blend: LayerBlend) {
            if (blend == LayerBlend.Normal) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val mode = when (blend) {
                    LayerBlend.Normal -> null
                    LayerBlend.Multiply -> android.graphics.BlendMode.MULTIPLY
                    LayerBlend.Screen -> android.graphics.BlendMode.SCREEN
                    LayerBlend.Overlay -> android.graphics.BlendMode.OVERLAY
                    LayerBlend.Darken -> android.graphics.BlendMode.DARKEN
                    LayerBlend.Lighten -> android.graphics.BlendMode.LIGHTEN
                    LayerBlend.Add -> android.graphics.BlendMode.PLUS
                    LayerBlend.ColorBurn -> android.graphics.BlendMode.COLOR_BURN
                    LayerBlend.ColorDodge -> android.graphics.BlendMode.COLOR_DODGE
                    LayerBlend.HardLight -> android.graphics.BlendMode.HARD_LIGHT
                    LayerBlend.SoftLight -> android.graphics.BlendMode.SOFT_LIGHT
                    LayerBlend.Difference -> android.graphics.BlendMode.DIFFERENCE
                    LayerBlend.Exclusion -> android.graphics.BlendMode.EXCLUSION
                    LayerBlend.Hue -> android.graphics.BlendMode.HUE
                    LayerBlend.Saturation -> android.graphics.BlendMode.SATURATION
                    LayerBlend.Color -> android.graphics.BlendMode.COLOR
                    LayerBlend.Luminosity -> android.graphics.BlendMode.LUMINOSITY
                }
                if (mode != null) {
                    paint.blendMode = mode
                    return
                }
            }
            paint.xfermode = blendXfermode(blend)
        }

        private fun decodeBitmap(context: Context, uri: Uri, maxSide: Int): Bitmap? {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                val source = ImageDecoder.createSource(context.contentResolver, uri)
                val decoded = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val w = info.size.width
                    val h = info.size.height
                    val longest = max(w, h)
                    if (longest > maxSide) {
                        val r = maxSide.toFloat() / longest
                        decoder.setTargetSize(max(1, (w * r).roundToInt()), max(1, (h * r).roundToInt()))
                    }
                }
                val safe = if (decoded.config == Bitmap.Config.ARGB_8888) decoded.copy(Bitmap.Config.ARGB_8888, true) else decoded.copy(Bitmap.Config.ARGB_8888, true)
                if (safe !== decoded) decoded.recycle()
                return safe
            }
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide * 2) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
            var orientation = ExifInterface.ORIENTATION_NORMAL
            try {
                context.contentResolver.openInputStream(uri)?.use { orientation = ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            } catch (_: Throwable) {}
            val matrix = Matrix()
            when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.postRotate(90f); matrix.postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.postRotate(270f); matrix.postScale(-1f, 1f) }
            }
            var bmp = if (!matrix.isIdentity) Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true) else decoded
            val longest = max(bmp.width, bmp.height)
            if (longest > maxSide) {
                val r = maxSide.toFloat() / longest
                bmp = Bitmap.createScaledBitmap(bmp, max(1, (bmp.width * r).roundToInt()), max(1, (bmp.height * r).roundToInt()), true)
            }
            val safe = bmp.copy(Bitmap.Config.ARGB_8888, true)
            if (safe !== bmp) bmp.recycle()
            return safe
        }
    }
}