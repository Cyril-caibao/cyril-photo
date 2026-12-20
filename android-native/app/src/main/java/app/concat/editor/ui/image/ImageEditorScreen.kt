// SPDX-License-Identifier: AGPL-3.0-or-later
// CyrilPhoto's image editor: a canvas with layers, crop/transform, colour
// adjustments, filters, brushes, text and stickers. Capability set modelled on
// Krita Android (KDE/krita) and Image Toolbox (T8RIN/ImageToolbox).

package app.concat.editor.ui.image

import android.graphics.Bitmap
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import android.graphics.RectF
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import app.concat.editor.R
import app.concat.editor.ui.components.AccentButton
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.ConcatIcon
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.IconAction
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class EditorView {
    var scale by mutableFloatStateOf(1f)
    var panX by mutableFloatStateOf(0f)
    var panY by mutableFloatStateOf(0f)
    var fitScale by mutableFloatStateOf(1f)
    var userAdjusted = false

    fun fit(docW: Int, docH: Int, vw: Int, vh: Int) {
        if (docW <= 0 || docH <= 0 || vw <= 0 || vh <= 0) return
        val s = min(vw / docW.toFloat(), vh / docH.toFloat()) * 0.92f
        scale = s
        fitScale = s
        panX = (vw - docW * s) / 2f
        panY = (vh - docH * s) / 2f
        userAdjusted = false
    }

    fun zoomBy(factor: Float, vw: Int, vh: Int) {
        val old = scale
        val next = (old * factor).coerceIn(fitScale * 0.4f, max(fitScale * 12f, 12f))
        val cx = vw / 2f
        val cy = vh / 2f
        val dx = (cx - panX) / old
        val dy = (cy - panY) / old
        scale = next
        panX = cx - dx * next
        panY = cy - dy * next
        userAdjusted = true
    }

    fun toDoc(x: Float, y: Float): Pair<Float, Float> = (x - panX) / scale to (y - panY) / scale
}

@Composable
fun ImageEditorScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember { ImageEditorController(context.applicationContext, scope) }
    DisposableEffect(Unit) { onDispose { controller.dispose() } }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) controller.loadImage(uri)
    }
    fun openPicker() {
        try {
            picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        } catch (_: Throwable) {
            Toast.makeText(context, context.getString(R.string.imageEditor_openFailed), Toast.LENGTH_SHORT).show()
        }
    }

    var tool by remember { mutableStateOf<ImageTool?>(null) }
    // A sticker's live edit is baked the moment the tool leaves it, so the layer
    // never keeps a bitmap that disagrees with what the canvas showed.
    LaunchedEffect(tool) { if (tool != ImageTool.Sticker) controller.commitStickerLive() }
    var navMode by remember { mutableStateOf(false) }
    var gradientFrom by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var gradientTo by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
    var showSave by remember { mutableStateOf(false) }
    var showResize by remember { mutableStateOf(false) }
    val view = remember { EditorView() }
    var viewportW by remember { mutableIntStateOf(0) }
    var viewportH by remember { mutableIntStateOf(0) }
    var fittedKey by remember { mutableStateOf("") }
    var toolboxOpen by remember { mutableStateOf(false) }
    var toolboxSeed by remember { mutableStateOf<Bitmap?>(null) }
    var toolboxInitialTool by remember { mutableStateOf<ToolboxTool?>(null) }
    var clipboardOpen by remember { mutableStateOf(false) }
    var clipboardPlacement by remember { mutableStateOf(false) }
    fun startClipboardPlacement() {
        if (!controller.hasClipboard || controller.busy) return
        controller.discardPreview()
        clipboardPlacement = true
        clipboardOpen = false
    }
    fun cancelClipboardPlacement() { clipboardPlacement = false }
    // Opening the shelf automatically when a new image is copied makes the in-app clipboard
    // visible immediately; the chevron on its header collapses it again.
    LaunchedEffect(controller.clipboardItems.size) {
        if (controller.clipboardItems.isNotEmpty()) clipboardOpen = true
    }
    fun openToolbox(initial: ToolboxTool? = null) {
        if (controller.busy) return
        clipboardPlacement = false
        val seed = controller.createToolboxInput() ?: return
        controller.discardPreview()
        toolboxSeed = seed
        toolboxInitialTool = initial
        toolboxOpen = true
    }
    fun closeToolbox() {
        toolboxOpen = false
        toolboxSeed = null
        toolboxInitialTool = null
    }
    if (toolboxOpen && toolboxSeed != null) {
        ImageToolboxScreen(
            onBack = { closeToolbox() },
            initialBitmap = toolboxSeed,
            initialTool = toolboxInitialTool,
            onApply = { bmp -> controller.importToolboxResult(bmp, replaceDocument = false); closeToolbox() },
            onReplace = { bmp -> controller.importToolboxResult(bmp, replaceDocument = true); closeToolbox() },
        )
        return
    }

    LaunchedEffect(controller.message) {
        val text = controller.message
        if (text != null) {
            Toast.makeText(context, text, Toast.LENGTH_LONG).show()
            controller.clearMessage()
        }
    }
    LaunchedEffect(controller.hasImage, controller.documentSerial, controller.docW, controller.docH, viewportW, viewportH, tool) {
        if (controller.hasImage && viewportW > 0 && viewportH > 0) {
            val key = "${controller.documentSerial}:${controller.docW}x${controller.docH}"
            val docChanged = key != fittedKey
            // Re-fit when the document changes, while the view is still untouched
            // (Fit), or whenever the Crop tool opens / the viewport resizes in
            // Crop. This keeps all four crop handles inside the clipped viewport.
            if (docChanged || tool == ImageTool.Crop || !view.userAdjusted) {
                fittedKey = key
                view.fit(controller.docW, controller.docH, viewportW, viewportH)
            }
        }
    }
    LaunchedEffect(controller.hasImage, controller.documentSerial, controller.activeChannel, controller.revision, controller.busy) {
        controller.refreshChannelView()
    }
    BackHandler {
        if (controller.busy) return@BackHandler
        if (clipboardPlacement) {
            clipboardPlacement = false
        } else if (tool != null) {
            tool = null
            controller.discardPreview()
        } else {
            onBack()
        }
    }

    fun chooseTool(next: ImageTool) {
        if (controller.busy) return
        clipboardPlacement = false
        if (next == ImageTool.Toolbox) {
            openToolbox()
            return
        }
        controller.discardPreview()
        if (tool == ImageTool.Shape) controller.cancelShape()
        if (tool == ImageTool.Puppet) controller.cancelPuppet()
        if (tool == ImageTool.FreeTransform || tool == ImageTool.Crop) {
            if (tool == ImageTool.FreeTransform) controller.cancelFreeTransform()
            if (tool == ImageTool.Crop) controller.cancelPerspective()
        }
        if (tool == next) {
            tool = null
            navMode = false
        } else {
            tool = next
            navMode = false
            if (next == ImageTool.Crop) {
                controller.resetCrop()
                view.fit(controller.docW, controller.docH, viewportW, viewportH)
            }
            if (next == ImageTool.FreeTransform) controller.startFreeTransform()
            if (next == ImageTool.Puppet) controller.startPuppetSession()
            if (next == ImageTool.Retouch) controller.prepareRetouch()
            if (next == ImageTool.Adjust) controller.exitCurveIsolated() else controller.disarmTonePicker()
        }
    }

    Box(Modifier.fillMaxSize().background(ConcatColors.page).safeDrawingPadding()) {
        Column(Modifier.fillMaxSize()) {
            // Top bar
            Row(
                Modifier.fillMaxWidth().height(52.dp).background(ConcatColors.page).padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(ConcatIcons.ChevronLeft, stringResource(R.string.imageEditor_back), onBack)
                Text(
                    stringResource(R.string.imageEditor_title),
                    style = ConcatType.title,
                    color = ConcatColors.fg,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 2.dp),
                )
                IconAction(ConcatIcons.Undo, stringResource(R.string.imageEditor_undo), { controller.undo() }, enabled = controller.canUndo && !controller.busy)
                IconAction(ConcatIcons.Redo, stringResource(R.string.imageEditor_redo), { controller.redo() }, enabled = controller.canRedo && !controller.busy)
                if (controller.hasImage) {
                    CompareButton(
                        label = stringResource(R.string.imageEditor_compare),
                        active = controller.comparing,
                        enabled = !controller.busy && controller.originalBitmap != null,
                        onClick = { controller.toggleCompare() },
                    )
                    Spacer(Modifier.width(6.dp))
                    Box(Modifier.padding(end = 8.dp)) {
                        AccentButton(
                            text = stringResource(R.string.imageEditor_save),
                            onClick = { showSave = true },
                            enabled = !controller.busy,
                            height = 34.dp,
                            icon = ConcatIcons.Export,
                        )
                    }
                }
            }

            if (!controller.hasImage) {
                EmptyImageEditor(onPick = ::openPicker, modifier = Modifier.weight(1f))
            } else {
                // Canvas viewport
                Box(
                    Modifier.fillMaxWidth().weight(1f).clipToBounds().background(ConcatColors.well)
                        .onSizeChanged { viewportW = it.width; viewportH = it.height }
                        .pointerInput(tool, navMode, controller.hasImage, controller.comparing, controller.selectionShape, controller.tonePickerArmed, clipboardPlacement) {
                            if (!controller.hasImage) return@pointerInput
                            if (clipboardPlacement) {
                                detectTapGestures { off ->
                                    val (x, y) = view.toDoc(off.x, off.y)
                                    if (controller.pasteClipboardAt(x, y)) clipboardPlacement = false
                                }
                                return@pointerInput
                            }
                            val editing = !controller.comparing && !navMode && (tool == ImageTool.Brush || tool == ImageTool.Crop || tool == ImageTool.Erase || tool == ImageTool.Text || tool == ImageTool.Shape || tool == ImageTool.Puppet || tool == ImageTool.Sticker || tool == ImageTool.Select || tool == ImageTool.Fill || tool == ImageTool.Picker || tool == ImageTool.Move || tool == ImageTool.Gradient || (tool == ImageTool.Adjust && controller.tonePickerArmed != null))
                            if (!editing) {
                                detectTransformGestures { centroid, pan, zoom, _ ->
                                    val old = view.scale
                                    val ns = (old * zoom).coerceIn(view.fitScale * 0.4f, max(view.fitScale * 12f, 12f))
                                    val k = ns / old
                                    view.panX = centroid.x - (centroid.x - view.panX) * k + pan.x
                                    view.panY = centroid.y - (centroid.y - view.panY) * k + pan.y
                                    view.scale = ns
                                    view.userAdjusted = true
                                }
                            } else when (tool) {
                                ImageTool.Brush -> detectDragGestures(
                                    onDragStart = { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                            controller.beginStroke(x.coerceIn(0f, controller.docW - 1f), y.coerceIn(0f, controller.docH - 1f))
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val (x, y) = view.toDoc(change.position.x, change.position.y)
                                        controller.dragStroke(x.coerceIn(0f, controller.docW - 1f), y.coerceIn(0f, controller.docH - 1f))
                                    },
                                    onDragEnd = { controller.endStroke() },
                                    onDragCancel = { controller.endStroke() },
                                )
                                ImageTool.Erase -> detectDragGestures(
                                    onDragStart = { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                            controller.beginErase(x.coerceIn(0f, controller.docW - 1f), y.coerceIn(0f, controller.docH - 1f))
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val (x, y) = view.toDoc(change.position.x, change.position.y)
                                        controller.dragErase(x.coerceIn(0f, controller.docW - 1f), y.coerceIn(0f, controller.docH - 1f))
                                    },
                                    onDragEnd = { controller.endErase() },
                                    onDragCancel = { controller.endErase() },
                                )
                                ImageTool.Select -> when (controller.selectionShape) {
                                    SelectionShape.Lasso -> detectDragGestures(
                                        onDragStart = { off ->
                                            val (x, y) = view.toDoc(off.x, off.y)
                                            if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                                controller.beginLasso(x.coerceIn(0f, controller.docW.toFloat()), y.coerceIn(0f, controller.docH.toFloat()))
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val (x, y) = view.toDoc(change.position.x, change.position.y)
                                            controller.dragLasso(x.coerceIn(0f, controller.docW.toFloat()), y.coerceIn(0f, controller.docH.toFloat()))
                                        },
                                        onDragEnd = { controller.endLasso() },
                                        onDragCancel = { controller.cancelLasso() },
                                    )
                                    SelectionShape.Similar -> detectTapGestures { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.selectSimilarColorAt(x, y)
                                    }
                                    SelectionShape.Polygon -> detectTapGestures { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.addPolygonPoint(x, y)
                                    }
                                    SelectionShape.Magnetic -> detectTapGestures { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.addMagneticPoint(x, y)
                                    }
                                    SelectionShape.Brush -> detectDragGestures(
                                        onDragStart = { off ->
                                            val (x, y) = view.toDoc(off.x, off.y)
                                            if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                                controller.beginQuickSelection(x, y)
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val (x, y) = view.toDoc(change.position.x, change.position.y)
                                            controller.dragQuickSelection(x.coerceIn(0f, controller.docW.toFloat()), y.coerceIn(0f, controller.docH.toFloat()))
                                        },
                                        onDragEnd = { controller.endQuickSelection() },
                                        onDragCancel = { controller.endQuickSelection() },
                                    )
                                    else -> detectDragGestures(
                                        onDragStart = { off ->
                                            val (x, y) = view.toDoc(off.x, off.y)
                                            if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                                controller.beginSelection(x.coerceIn(0f, controller.docW.toFloat()), y.coerceIn(0f, controller.docH.toFloat()))
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            val (x, y) = view.toDoc(change.position.x, change.position.y)
                                            controller.dragSelection(x.coerceIn(0f, controller.docW.toFloat()), y.coerceIn(0f, controller.docH.toFloat()))
                                        },
                                        onDragEnd = { controller.endSelection() },
                                        onDragCancel = { controller.endSelection() },
                                    )
                                }
                                ImageTool.Move -> detectDragGestures(
                                    onDragStart = { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.beginMove(x, y)
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val (x, y) = view.toDoc(change.position.x, change.position.y)
                                        controller.dragMove(x, y)
                                    },
                                    onDragEnd = { controller.endMove() },
                                    onDragCancel = { controller.cancelMoveGesture() },
                                )
                                ImageTool.Gradient -> detectDragGestures(
                                    onDragStart = { off ->
                                        val (x, y) = view.toDoc(off.x, off.y)
                                        if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                            gradientFrom = androidx.compose.ui.geometry.Offset(x, y)
                                            gradientTo = androidx.compose.ui.geometry.Offset(x, y)
                                        }
                                    },
                                    onDrag = { change, _ ->
                                        change.consume()
                                        val (x, y) = view.toDoc(change.position.x, change.position.y)
                                        if (gradientFrom != null) gradientTo = androidx.compose.ui.geometry.Offset(x, y)
                                    },
                                    onDragEnd = {
                                        val a = gradientFrom; val b = gradientTo
                                        gradientFrom = null; gradientTo = null
                                        if (a != null && b != null) controller.applyGradient(a.x, a.y, b.x, b.y)
                                    },
                                    onDragCancel = { gradientFrom = null; gradientTo = null },
                                )
                                ImageTool.Shape -> awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val startPos = down.position
                                    val pointerId = down.id
                                    val slop = viewConfiguration.touchSlop
                                    var dragged = false
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                            if (!change.pressed) break
                                            if (!dragged) {
                                                val dist = kotlin.math.hypot(
                                                    (change.position.x - startPos.x).toDouble(),
                                                    (change.position.y - startPos.y).toDouble(),
                                                ).toFloat()
                                                if (dist > slop) {
                                                    dragged = true
                                                    val (sx, sy) = view.toDoc(startPos.x, startPos.y)
                                                    if (sx in 0f..controller.docW.toFloat() && sy in 0f..controller.docH.toFloat()) {
                                                        controller.shapePointerDown(sx, sy, 18.dp.toPx() / view.scale)
                                                    }
                                                    val (x, y) = view.toDoc(change.position.x, change.position.y)
                                                    controller.shapePointerMove(x, y)
                                                    change.consume()
                                                }
                                            } else {
                                                val (x, y) = view.toDoc(change.position.x, change.position.y)
                                                controller.shapePointerMove(x, y)
                                                change.consume()
                                            }
                                        }
                                        if (dragged) controller.shapePointerUp()
                                        else {
                                            val (x, y) = view.toDoc(startPos.x, startPos.y)
                                            if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) {
                                                controller.selectShapeAt(x, y, 14.dp.toPx() / view.scale)
                                            }
                                        }
                                    } catch (_: Throwable) {
                                        if (dragged) controller.shapePointerCancel()
                                    }
                                }
                                ImageTool.Puppet -> awaitEachGesture {
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val startPos = down.position
                                    val pointerId = down.id
                                    val slop = viewConfiguration.touchSlop
                                    val tol = 26.dp.toPx() / view.scale
                                    val (sx, sy) = view.toDoc(startPos.x, startPos.y)
                                    val startInDoc = sx in 0f..controller.docW.toFloat() && sy in 0f..controller.docH.toFloat()
                                    var dragged = false
                                    var pinIndex = -1
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                            if (!change.pressed) break
                                            if (!dragged) {
                                                val dist = kotlin.math.hypot(
                                                    (change.position.x - startPos.x).toDouble(),
                                                    (change.position.y - startPos.y).toDouble(),
                                                ).toFloat()
                                                if (dist > slop) {
                                                    dragged = true
                                                    if (startInDoc) {
                                                        pinIndex = controller.puppetHitPin(sx, sy, tol)
                                                        if (pinIndex < 0) pinIndex = controller.addPuppetPin(sx, sy)
                                                        val (x, y) = view.toDoc(change.position.x, change.position.y)
                                                        if (pinIndex >= 0) controller.movePuppetPin(pinIndex, x, y)
                                                        change.consume()
                                                    }
                                                }
                                            } else if (pinIndex >= 0) {
                                                val (x, y) = view.toDoc(change.position.x, change.position.y)
                                                controller.movePuppetPin(pinIndex, x, y)
                                                change.consume()
                                            }
                                        }
                                        if (dragged) {
                                            if (pinIndex >= 0) controller.refreshPuppetPreview()
                                        } else if (startInDoc) {
                                            val hit = controller.puppetHitPin(sx, sy, tol)
                                            if (hit >= 0) controller.removePuppetPin(hit) else controller.addPuppetPin(sx, sy)
                                        }
                                    } catch (_: Throwable) {
                                        if (dragged && pinIndex >= 0) controller.refreshPuppetPreview()
                                    }
                                }
                                ImageTool.Adjust -> detectTapGestures { off ->
                                    val (x, y) = view.toDoc(off.x, off.y)
                                    if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.applyTonePickerAt(x, y)
                                }
                                ImageTool.Fill -> detectTapGestures { off ->
                                    val (x, y) = view.toDoc(off.x, off.y)
                                    if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.fillAt(x, y)
                                }
                                ImageTool.Picker -> detectTapGestures { off ->
                                    val (x, y) = view.toDoc(off.x, off.y)
                                    if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.pickColorAt(x, y)
                                }
                                ImageTool.Text -> detectTapGestures { off ->
                                    val (x, y) = view.toDoc(off.x, off.y)
                                    if (x in 0f..controller.docW.toFloat() && y in 0f..controller.docH.toFloat()) controller.addTextAt(x, y)
                                }
                                ImageTool.Sticker -> awaitEachGesture {
                                    // A sticker stays an object: one finger moves it, two scale
                                    // and turn it, its handles do the same, and a tap on empty
                                    // canvas places a new one.
                                    val down = awaitFirstDown(requireUnconsumed = false)
                                    val slop = viewConfiguration.touchSlop
                                    val tol = 18.dp.toPx() / view.scale
                                    val handleTol = 24.dp.toPx() / view.scale
                                    val (startX, startY) = view.toDoc(down.position.x, down.position.y)
                                    var started = false
                                    var pinchSpan = 0f
                                    var pinchAngle = 0f
                                    var zoom = 1f
                                    var turn = 0f
                                    try {
                                        while (true) {
                                            val event = awaitPointerEvent()
                                            val pressed = event.changes.filter { it.pressed }
                                            if (pressed.isEmpty()) break
                                            if (pressed.size >= 2) {
                                                val a = pressed[0].position
                                                val b = pressed[1].position
                                                val span = kotlin.math.hypot((a.x - b.x).toDouble(), (a.y - b.y).toDouble()).toFloat()
                                                val angle = Math.toDegrees(
                                                    kotlin.math.atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble()),
                                                ).toFloat()
                                                if (!started) {
                                                    val cx = (a.x + b.x) / 2f
                                                    val cy = (a.y + b.y) / 2f
                                                    val (dx, dy) = view.toDoc(cx, cy)
                                                    if (controller.selectedStickerLayer?.sticker?.contains(dx, dy, tol) != true) {
                                                        controller.selectStickerAt(dx, dy, tol)
                                                    }
                                                    if (controller.selectedStickerLayer != null) {
                                                        controller.beginStickerDrag(dx, dy, 4)
                                                        started = true
                                                    }
                                                    pinchSpan = span
                                                    pinchAngle = angle
                                                    zoom = 1f
                                                    turn = 0f
                                                } else {
                                                    if (pinchSpan > 1f && span > 1f) zoom *= span / pinchSpan
                                                    var d = angle - pinchAngle
                                                    if (d > 180f) d -= 360f
                                                    if (d < -180f) d += 360f
                                                    turn += d
                                                    pinchSpan = span
                                                    pinchAngle = angle
                                                    controller.pinchSticker(zoom, turn)
                                                }
                                                event.changes.forEach { it.consume() }
                                            } else {
                                                val point = pressed[0].position
                                                if (!started) {
                                                    val moved = kotlin.math.hypot(
                                                        (point.x - down.position.x).toDouble(),
                                                        (point.y - down.position.y).toDouble(),
                                                    ).toFloat() > slop
                                                    if (moved) {
                                                        val (sx, sy) = view.toDoc(down.position.x, down.position.y)
                                                        val handle = controller.stickerHandleAt(sx, sy, handleTol)
                                                        val onSelected = controller.selectedStickerLayer?.sticker?.contains(sx, sy, tol) == true
                                                        when {
                                                            handle == 1 -> { controller.beginStickerDrag(sx, sy, 2); started = true }
                                                            handle == 2 -> { controller.beginStickerDrag(sx, sy, 3); started = true }
                                                            onSelected -> { controller.beginStickerDrag(sx, sy, 1); started = true }
                                                            controller.selectStickerAt(sx, sy, tol) -> {
                                                                controller.beginStickerDrag(sx, sy, 1)
                                                                started = true
                                                            }
                                                        }
                                                    }
                                                }
                                                if (started && controller.stickerLive != null) {
                                                    val (x, y) = view.toDoc(point.x, point.y)
                                                    controller.dragSticker(x, y)
                                                }
                                                event.changes.forEach { if (it.pressed) it.consume() }
                                            }
                                        }
                                        if (started) controller.endStickerDrag()
                                        else if (startX in 0f..controller.docW.toFloat() && startY in 0f..controller.docH.toFloat()) {
                                            if (!controller.selectStickerAt(startX, startY, tol)) controller.addStickerAt(startX, startY)
                                        }
                                    } catch (_: Throwable) {
                                        controller.cancelStickerDrag()
                                    }
                                }
                                ImageTool.Crop -> {
                                    var handle: CropHandle? = null
                                    var perspectiveIndex = -1
                                    // Generous touch zones: 36dp around each corner and
                                    // a 30dp band along the whole length of every edge.
                                    val cornerRadius = 36.dp.toPx()
                                    val edgeBand = 30.dp.toPx()
                                    val perspectiveGrab = 56.dp.toPx()
                                    detectDragGestures(
                                        onDragStart = { off ->
                                            if (controller.perspectiveActive) {
                                                val dw = controller.docW.toFloat()
                                                val dh = controller.docH.toFloat()
                                                var best = -1
                                                var bestD = perspectiveGrab
                                                for (i in controller.perspectiveCorners.indices) {
                                                    val c = controller.perspectiveCorners[i]
                                                    val sx = view.panX + c.x * dw * view.scale
                                                    val sy = view.panY + c.y * dh * view.scale
                                                    val d = kotlin.math.hypot(off.x - sx, off.y - sy)
                                                    if (d <= bestD) { bestD = d; best = i }
                                                }
                                                perspectiveIndex = best
                                                handle = null
                                            } else {
                                                perspectiveIndex = -1
                                                handle = cropHit(
                                                    controller.cropRect, off,
                                                    view.panX, view.panY, view.scale,
                                                    controller.docW, controller.docH,
                                                    cornerRadius, edgeBand,
                                                )
                                            }
                                        },
                                        onDrag = { change, drag ->
                                            change.consume()
                                            if (controller.perspectiveActive) {
                                                val idx = perspectiveIndex
                                                if (idx >= 0 && controller.docW > 0 && controller.docH > 0) {
                                                    val (x, y) = view.toDoc(change.position.x, change.position.y)
                                                    controller.movePerspectiveCorner(
                                                        idx,
                                                        x / controller.docW,
                                                        y / controller.docH,
                                                    )
                                                }
                                                return@detectDragGestures
                                            }
                                            val h = handle ?: return@detectDragGestures
                                            val dxN = drag.x / (controller.docW * view.scale)
                                            val dyN = drag.y / (controller.docH * view.scale)
                                            val ratio = controller.cropAspect.ratio.takeIf { it > 0f }
                                            val updated = moveCropRect(controller.cropRect, h, dxN, dyN, ratio, controller.docW.toFloat(), controller.docH.toFloat())
                                            controller.updateCropRect(updated)
                                        },
                                        onDragEnd = { handle = null; perspectiveIndex = -1 },
                                        onDragCancel = { handle = null; perspectiveIndex = -1 },
                                    )
                                }
                                ImageTool.FreeTransform -> {
                                    var mode = 0 // 1 move, 2 corner scale, 3 rotate
                                    var cornerIdx = -1
                                    var startCx = 0f; var startCy = 0f
                                    var startDocX = 0f; var startDocY = 0f
                                    var startRot = 0f; var startAng = 0f
                                    val grabScreen = 30.dp.toPx()
                                    detectDragGestures(
                                        onDragStart = { off ->
                                            mode = 0; cornerIdx = -1
                                            if (!controller.freeTransformActive) return@detectDragGestures
                                            val (dx, dy) = view.toDoc(off.x, off.y)
                                            val ft = controller.freeTransform
                                            val grabDoc = grabScreen / view.scale
                                            val rotPt = freeTransformRotationHandle(ft, 34.dp.toPx() / view.scale)
                                            val dRot = kotlin.math.hypot(dx - rotPt.first, dy - rotPt.second)
                                            if (dRot <= grabDoc) {
                                                mode = 3
                                                startRot = ft.rotationDeg
                                                startAng = Math.toDegrees(kotlin.math.atan2((dy - ft.cy).toDouble(), (dx - ft.cx).toDouble())).toFloat()
                                                return@detectDragGestures
                                            }
                                            val corners = freeTransformCorners(ft)
                                            var best = -1
                                            var bestD = grabDoc
                                            for (i in corners.indices) {
                                                val d = kotlin.math.hypot(dx - corners[i].first, dy - corners[i].second)
                                                if (d <= bestD) { bestD = d; best = i }
                                            }
                                            if (best >= 0) {
                                                mode = 2; cornerIdx = best
                                            } else if (freeTransformContains(ft, dx, dy)) {
                                                mode = 1
                                                startCx = ft.cx; startCy = ft.cy
                                                startDocX = dx; startDocY = dy
                                            }
                                        },
                                        onDrag = { change, _ ->
                                            change.consume()
                                            if (!controller.freeTransformActive) return@detectDragGestures
                                            val (dx, dy) = view.toDoc(change.position.x, change.position.y)
                                            when (mode) {
                                                1 -> controller.updateFreeTransform(
                                                    controller.freeTransform.copy(
                                                        cx = startCx + (dx - startDocX),
                                                        cy = startCy + (dy - startDocY),
                                                    ),
                                                )
                                                2 -> controller.scaleFreeTransformToCorner(cornerIdx, dx, dy)
                                                3 -> {
                                                    val ft = controller.freeTransform
                                                    val ang = Math.toDegrees(kotlin.math.atan2((dy - ft.cy).toDouble(), (dx - ft.cx).toDouble())).toFloat()
                                                    var rot = normalizeDegrees(startRot + (ang - startAng))
                                                    val snap = (rot / 15f).roundToInt() * 15f
                                                    if (abs(rot - snap) <= 3f) rot = snap
                                                    controller.rotateFreeTransform(rot)
                                                }
                                            }
                                        },
                                        onDragEnd = { mode = 0; cornerIdx = -1 },
                                        onDragCancel = { mode = 0; cornerIdx = -1 },
                                    )
                                }
                                else -> {}
                            }
                        }
                        // Global two-finger navigation while an editing tool is active:
                        // pinch to zoom around the centroid, or slide both fingers in the
                        // same direction to pan. Consuming the changes also cancels any
                        // in-progress one-finger stroke so nothing is drawn accidentally.
                        .pointerInput(tool, navMode, controller.comparing, controller.tonePickerArmed, controller.hasImage) {
                            val editing = !controller.comparing && !navMode && (tool == ImageTool.Brush || tool == ImageTool.Crop || tool == ImageTool.Erase || tool == ImageTool.Text || tool == ImageTool.Shape || tool == ImageTool.Puppet || tool == ImageTool.Sticker || tool == ImageTool.Select || tool == ImageTool.Fill || tool == ImageTool.Picker || tool == ImageTool.Move || tool == ImageTool.Gradient || (tool == ImageTool.Adjust && controller.tonePickerArmed != null))
                            if (!editing || !controller.hasImage) return@pointerInput
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var transforming = false
                                while (true) {
                                    val event = awaitPointerEvent()
                                    val pressed = event.changes.filter { it.pressed }
                                    if (pressed.isEmpty()) break
                                    if (pressed.size >= 2) {
                                        if (!transforming) {
                                            // Two-finger navigation must never leave edits behind:
                                            // roll back a stroke that started with the first finger.
                                            controller.cancelActiveBrushStroke()
                                            controller.cancelShape()
                                            controller.endErase()
                                        }
                                        transforming = true
                                        val z = event.calculateZoom()
                                        val pan = event.calculatePan()
                                        val centroid = event.calculateCentroid(useCurrent = false)
                                        if (centroid.isSpecified) {
                                            val old = view.scale
                                            val ns = (old * z).coerceIn(view.fitScale * 0.4f, max(view.fitScale * 12f, 12f))
                                            val k = ns / old
                                            view.panX = centroid.x - (centroid.x - view.panX) * k + pan.x
                                            view.panY = centroid.y - (centroid.y - view.panY) * k + pan.y
                                            view.scale = ns
                                            view.userAdjusted = true
                                        }
                                        event.changes.forEach { it.consume() }
                                    } else if (transforming) {
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        }
                ) {
                    androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
                        val rev = controller.revision
                        drawRect(ConcatColors.well)
                        if (!controller.hasImage) return@Canvas
                        val s = view.scale
                        val px = view.panX
                        val py = view.panY
                        val docW = controller.docW
                        val docH = controller.docH
                        // Document backdrop (transparent pixels show the dark well).
                        drawRect(
                            color = Color(0xFF2A2A30),
                            topLeft = Offset(px, py),
                            size = Size(docW * s, docH * s),
                        )
                        val comparing = controller.comparing
                        if (comparing) {
                            // Compare view: draw the untouched original fitted inside the
                            // document rectangle (never stretched if the document was rotated
                            // or cropped). No edits, channel filters or overlays are shown.
                            val original = controller.originalBitmap
                            if (original != null && !original.isRecycled) {
                                drawIntoCanvas { canvas ->
                                    val nc = canvas.nativeCanvas
                                    val saved = nc.save()
                                    nc.translate(px, py)
                                    nc.scale(s, s)
                                    val ow = original.width.toFloat()
                                    val oh = original.height.toFloat()
                                    val fit = min(docW.toFloat() / ow, docH.toFloat() / oh)
                                    val dw = ow * fit
                                    val dh = oh * fit
                                    val left = (docW - dw) / 2f
                                    val top = (docH - dh) / 2f
                                    nc.drawBitmap(
                                        original, null, RectF(left, top, left + dw, top + dh),
                                        Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
                                    )
                                    nc.restoreToCount(saved)
                                }
                            }
                        } else {
                            drawIntoCanvas { canvas ->
                                val nc = canvas.nativeCanvas
                                val saved = nc.save()
                                nc.translate(px, py)
                                nc.scale(s, s)
                                val dst = Rect(0, 0, docW, docH)
                                val preview = controller.previewBitmap
                                val previewId = controller.previewLayerId
                                val activeChannel = controller.activeChannel
                                val hiddenChannels = controller.hiddenChannels
                                val cachedChannelView = if (activeChannel != ColorChannel.Rgb && controller.channelViewChannel == activeChannel) {
                                    controller.channelViewBitmap
                                } else null
                                if (cachedChannelView != null && !cachedChannelView.isRecycled) {
                                    // Colour-isolated single-channel view of the composited
                                    // document: selected channel colours stay intact, the rest
                                    // is grayscale.
                                    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                                    nc.drawBitmap(cachedChannelView, null, dst, paint)
                                } else {
                                    // RGB composite (optionally hiding channels) or a brief
                                    // full-colour fallback while the isolated view renders.
                                    val channelFilter = if (activeChannel == ColorChannel.Rgb && hiddenChannels.isNotEmpty()) {
                                        ColorMatrixColorFilter(channelColorMatrix(ColorChannel.Rgb, hiddenChannels))
                                    } else null
                                    var firstVisible = true
                                    for (layer in controller.layers) {
                                        if (!layer.visible || layer.opacity <= 0f) continue
                                        // During free transform the selected layer is drawn below
                                        // with a live matrix instead of its untransformed bitmap.
                                        // With a floating selection, its layer shows the cut base.
                                        val ftSelOnly = controller.freeTransformSelectionOnly
                                        if (tool == ImageTool.FreeTransform && controller.freeTransformActive && layer.id == controller.selectedId && !ftSelOnly) continue
                                        if (tool == ImageTool.Shape && controller.shapeLivePreview != null && layer.id == controller.shapeSelectedLayerId) continue
                                        if (tool == ImageTool.Sticker && controller.stickerLive != null && layer.id == controller.stickerSelectedLayerId) continue
                                        val bmp = when {
                                            layer.id == previewId && preview != null -> preview
                                            layer.id == controller.puppetPreviewLayerId && controller.puppetPreviewBitmap != null -> controller.puppetPreviewBitmap!!
                                            layer.id == controller.selectedId && controller.movePreviewBitmap != null -> controller.movePreviewBitmap!!
                                            tool == ImageTool.FreeTransform && controller.freeTransformActive && layer.id == controller.selectedId && ftSelOnly ->
                                                controller.freeTransformPreviewBase?.takeIf { !it.isRecycled } ?: layer.bitmap
                                            else -> layer.bitmap
                                        }
                                        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                            alpha = (layer.opacity.coerceIn(0f, 1f) * 255f).toInt()
                                            colorFilter = channelFilter
                                        }
                                        if (!firstVisible) ImageEditorController.applyBlend(paint, layer.blend)
                                        firstVisible = false
                                        nc.drawBitmap(bmp, null, dst, paint)
                                    }
                                    if (tool == ImageTool.FreeTransform && controller.freeTransformActive) {
                                        val sel = controller.selectedLayer
                                        val ftSrc = controller.freeTransformRenderBitmap
                                        if (sel != null && sel.visible && sel.opacity > 0f && ftSrc != null && !ftSrc.isRecycled) {
                                            val ft = controller.freeTransform
                                            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                                                alpha = (sel.opacity.coerceIn(0f, 1f) * 255f).toInt()
                                                colorFilter = channelFilter
                                            }
                                            if (!firstVisible) ImageEditorController.applyBlend(paint, sel.blend)
                                            firstVisible = false
                                            val savedLayer = nc.save()
                                            nc.translate(ft.cx, ft.cy)
                                            nc.rotate(ft.rotationDeg)
                                            nc.scale(ft.effectiveScaleX, ft.effectiveScaleY)
                                            nc.translate(-ftSrc.width / 2f, -ftSrc.height / 2f)
                                            nc.drawBitmap(ftSrc, 0f, 0f, paint)
                                            nc.restoreToCount(savedLayer)
                                        }
                                    }
                                }
                                if (tool == ImageTool.Erase) {
                                    val mask = controller.eraseMask()
                                    if (mask != null && !mask.isRecycled) {
                                        val overlay = Paint().apply {
                                            colorFilter = PorterDuffColorFilter(0xCCFF453A.toInt(), PorterDuff.Mode.SRC_IN)
                                        }
                                        nc.drawBitmap(mask, null, dst, overlay)
                                    }
                                }
                                if (tool == ImageTool.Select) {
                                    val selMask = controller.selectionMask
                                    if (selMask != null && !selMask.isRecycled) {
                                        val overlay = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            colorFilter = PorterDuffColorFilter(
                                                ConcatColors.accent.copy(alpha = 0.35f).toArgb(),
                                                PorterDuff.Mode.SRC_IN,
                                            )
                                        }
                                        nc.drawBitmap(selMask, null, dst, overlay)
                                    }
                                    val preview = controller.selectionRect
                                    if (preview != null) {
                                        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            style = Paint.Style.STROKE
                                            color = ConcatColors.accent.toArgb()
                                            strokeWidth = 2f / s
                                        }
                                        val r = RectF(
                                            preview.left * docW, preview.top * docH,
                                            preview.right * docW, preview.bottom * docH,
                                        )
                                        if (controller.selectionShape == SelectionShape.Ellipse) nc.drawOval(r, stroke) else nc.drawRect(r, stroke)
                                    }
                                    val lasso = controller.lassoPoints
                                    if (lasso.size >= 2) {
                                        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            style = Paint.Style.STROKE
                                            color = ConcatColors.accent.toArgb()
                                            strokeWidth = 2f / s
                                        }
                                        val path = android.graphics.Path()
                                        path.moveTo(lasso[0].first * docW, lasso[0].second * docH)
                                        for (i in 1 until lasso.size) path.lineTo(lasso[i].first * docW, lasso[i].second * docH)
                                        path.close()
                                        nc.drawPath(path, stroke)
                                    }
                                    val poly = controller.polygonPoints
                                    if (poly.isNotEmpty()) {
                                        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            style = Paint.Style.STROKE
                                            color = ConcatColors.accent.toArgb()
                                            strokeWidth = 2f / s
                                        }
                                        val dot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            style = Paint.Style.FILL
                                            color = ConcatColors.accent.toArgb()
                                        }
                                        val path = android.graphics.Path()
                                        path.moveTo(poly[0].first * docW, poly[0].second * docH)
                                        for (i in 1 until poly.size) path.lineTo(poly[i].first * docW, poly[i].second * docH)
                                        nc.drawPath(path, stroke)
                                        if (poly.size >= 3) {
                                            val closing = android.graphics.Path()
                                            closing.moveTo(poly.last().first * docW, poly.last().second * docH)
                                            closing.lineTo(poly[0].first * docW, poly[0].second * docH)
                                            nc.drawPath(closing, stroke)
                                        }
                                        for (pt in poly) nc.drawCircle(pt.first * docW, pt.second * docH, 4f / s, dot)
                                    }
                                }
                                nc.restoreToCount(saved)
                            }
                            drawRect(
                                color = Color(0x40FFFFFF),
                                topLeft = Offset(px, py),
                                size = Size(docW * s, docH * s),
                                style = Stroke(width = 1.dp.toPx()),
                            )
                            if (tool == ImageTool.Crop) {
                                if (controller.perspectiveActive) {
                                    drawPerspectiveOverlay(
                                        controller.perspectiveCorners, px, py, docW * s, docH * s,
                                        2.dp.toPx(), 7.dp.toPx(),
                                    )
                                } else {
                                    drawCropOverlay(controller.cropRect, px, py, docW * s, docH * s, 2.dp.toPx(), 6.dp.toPx())
                                }
                            }
                            if (tool == ImageTool.FreeTransform && controller.freeTransformActive) {
                                drawFreeTransformOverlay(
                                    controller.freeTransform, px, py, s,
                                    2.dp.toPx(), 7.dp.toPx(), 34.dp.toPx() / s,
                                )
                            }
                            val gFrom = gradientFrom
                            val gTo = gradientTo
                            if (tool == ImageTool.Gradient && gFrom != null && gTo != null) {
                                drawLine(
                                    color = ConcatColors.accent,
                                    start = Offset(px + gFrom.x * s, py + gFrom.y * s),
                                    end = Offset(px + gTo.x * s, py + gTo.y * s),
                                    strokeWidth = 2.dp.toPx(),
                                )
                                drawCircle(ConcatColors.accent, 5.dp.toPx(), Offset(px + gFrom.x * s, py + gFrom.y * s))
                                drawCircle(ConcatColors.accent, 5.dp.toPx(), Offset(px + gTo.x * s, py + gTo.y * s))
                            }
                            if (tool == ImageTool.Puppet) {
                                for (pin in controller.puppetPins) {
                                    val dst = Offset(px + pin.dstX * s, py + pin.dstY * s)
                                    if (pin.isMoved) {
                                        val src = Offset(px + pin.srcX * s, py + pin.srcY * s)
                                        drawLine(
                                            color = ConcatColors.accent.copy(alpha = 0.7f),
                                            start = src, end = dst,
                                            strokeWidth = 1.5.dp.toPx(),
                                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 6f)),
                                        )
                                        drawCircle(Color.White, 4.dp.toPx(), src)
                                        drawCircle(ConcatColors.accent, 4.dp.toPx(), src, style = Stroke(width = 1.5.dp.toPx()))
                                    }
                                    drawCircle(Color.White, 9.dp.toPx(), dst)
                                    drawCircle(ConcatColors.accent, 9.dp.toPx(), dst, style = Stroke(width = 2.5.dp.toPx()))
                                    drawCircle(if (pin.isMoved) ConcatColors.accent else Color.White, 4.dp.toPx(), dst)
                                    if (pin.isMoved) drawCircle(ConcatColors.accent, 4.dp.toPx(), dst, style = Stroke(width = 1.5.dp.toPx()))
                                }
                            }
                            if (tool == ImageTool.Shape) {
                                val live = controller.shapeLivePreview
                                if (live != null) {
                                    drawIntoCanvas { canvas ->
                                        val nc = canvas.nativeCanvas
                                        val saved = nc.save()
                                        nc.translate(px, py)
                                        nc.scale(s, s)
                                        drawShapeOnCanvas(nc, live, docW, docH)
                                        nc.restoreToCount(saved)
                                    }
                                } else if (controller.shapeDrawing) {
                                    val sx = controller.shapeStartX
                                    val sy = controller.shapeStartY
                                    val ex = controller.shapeEndX
                                    val ey = controller.shapeEndY
                                    drawIntoCanvas { canvas ->
                                        val nc = canvas.nativeCanvas
                                        val saved = nc.save()
                                        nc.translate(px, py)
                                        nc.scale(s, s)
                                        drawShapeOnCanvas(
                                            nc, sx, sy, ex, ey,
                                            controller.shapeKind, controller.shapeColor,
                                            controller.shapeFilled, controller.shapeStrokeWidth, docW, docH,
                                        )
                                        nc.restoreToCount(saved)
                                    }
                                    if (controller.shapeKind != ShapeKind.Line && controller.shapeKind != ShapeKind.Arrow) {
                                        val bx = px + min(sx, ex) * s
                                        val by = py + min(sy, ey) * s
                                        drawRect(
                                            color = ConcatColors.accent.copy(alpha = 0.85f),
                                            topLeft = Offset(bx, by),
                                            size = Size(abs(ex - sx) * s, abs(ey - sy) * s),
                                            style = Stroke(width = 1.dp.toPx()),
                                        )
                                    }
                                } else {
                                    val selectedSpec = controller.selectedShapeLayer?.shape
                                    if (selectedSpec != null) {
                                        if (!selectedSpec.isLineLike) {
                                            drawRect(
                                                color = ConcatColors.accent.copy(alpha = 0.75f),
                                                topLeft = Offset(px + selectedSpec.left * s, py + selectedSpec.top * s),
                                                size = Size((selectedSpec.right - selectedSpec.left) * s, (selectedSpec.bottom - selectedSpec.top) * s),
                                                style = Stroke(width = 1.dp.toPx()),
                                            )
                                        }
                                        for ((hx, hy) in shapeHandlePoints(selectedSpec)) {
                                            val c = Offset(px + hx * s, py + hy * s)
                                            drawCircle(Color.White, 7.dp.toPx(), c)
                                            drawCircle(ConcatColors.accent, 7.dp.toPx(), c, style = Stroke(width = 2.dp.toPx()))
                                            drawCircle(ConcatColors.accent, 2.5.dp.toPx(), c)
                                        }
                                    }
                                }
                            }
                            if (tool == ImageTool.Sticker) {
                                val spec = controller.stickerLive ?: controller.selectedStickerLayer?.sticker
                                if (spec != null) {
                                    drawIntoCanvas { canvas ->
                                        val nc = canvas.nativeCanvas
                                        val saved = nc.save()
                                        nc.translate(px, py)
                                        nc.scale(s, s)
                                        drawSticker(nc, spec)
                                        nc.restoreToCount(saved)
                                    }
                                    val corners = spec.corners().map { (hx, hy) -> Offset(px + hx * s, py + hy * s) }
                                    for (i in corners.indices) {
                                        drawLine(
                                            color = ConcatColors.accent.copy(alpha = 0.85f),
                                            start = corners[i],
                                            end = corners[(i + 1) % corners.size],
                                            strokeWidth = 1.dp.toPx(),
                                        )
                                    }
                                    val topMiddle = Offset(
                                        (corners[0].x + corners[1].x) / 2f,
                                        (corners[0].y + corners[1].y) / 2f,
                                    )
                                    val (rhx, rhy) = spec.rotateHandle()
                                    val handle = Offset(px + rhx * s, py + rhy * s)
                                    drawLine(ConcatColors.accent, topMiddle, handle, 1.dp.toPx())
                                    drawCircle(Color.White, 9.dp.toPx(), handle)
                                    drawCircle(ConcatColors.accent, 9.dp.toPx(), handle, style = Stroke(width = 2.dp.toPx()))
                                    drawCircle(ConcatColors.accent, 3.5.dp.toPx(), handle)
                                    for (c in corners) {
                                        drawCircle(Color.White, 6.dp.toPx(), c)
                                        drawCircle(ConcatColors.accent, 6.dp.toPx(), c, style = Stroke(width = 1.8.dp.toPx()))
                                    }
                                }
                            }
                        }
                    }

                    // Floating view controls
                    Column(
                        Modifier.align(Alignment.CenterEnd).padding(end = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        SmallRoundButton(ConcatIcons.Fit, stringResource(R.string.imageEditor_fit), active = false) {
                            view.fit(controller.docW, controller.docH, viewportW, viewportH)
                        }
                        SmallRoundButton(ConcatIcons.Plus, stringResource(R.string.imageEditor_zoomIn), active = false) {
                            view.zoomBy(1.3f, viewportW, viewportH)
                        }
                        SmallRoundButton(ConcatIcons.Minus, stringResource(R.string.imageEditor_zoomOut), active = false) {
                            view.zoomBy(1f / 1.3f, viewportW, viewportH)
                        }
                        SmallRoundButton(ConcatIcons.Hand, stringResource(R.string.imageEditor_moveCanvas), active = navMode) {
                            navMode = !navMode
                        }
                    }
                    if (controller.comparing) {
                        Text(
                            stringResource(R.string.imageEditor_filter_original),
                            style = ConcatType.caption,
                            color = ConcatColors.onAccent,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                                .clip(RoundedCornerShape(Radii.md)).background(ConcatColors.accent)
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    } else {
                        if (tool == ImageTool.Crop) {
                            Text(
                                stringResource(R.string.imageEditor_crop_hint),
                                style = ConcatType.caption,
                                color = ConcatColors.fg,
                                modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                                    .clip(RoundedCornerShape(Radii.md)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                        val channelChip = channelChipText(controller)
                        if (channelChip != null) {
                            Text(
                                channelChip,
                                style = ConcatType.caption,
                                color = ConcatColors.accent,
                                modifier = Modifier.align(Alignment.TopStart).padding(start = 8.dp, top = 8.dp)
                                    .clip(RoundedCornerShape(Radii.md)).background(Color(0x99000000)).padding(horizontal = 10.dp, vertical = 5.dp),
                            )
                        }
                    }
                    InAppClipboardShelf(
                        controller = controller,
                        expanded = clipboardOpen,
                        onExpand = { clipboardOpen = true },
                        onCollapse = { clipboardOpen = false },
                        onStartPlacement = { startClipboardPlacement() },
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = 3.dp),
                    )
                    if (clipboardPlacement) {
                        Text(
                            stringResource(R.string.imageEditor_clipboard_placeHint),
                            style = ConcatType.caption,
                            color = ConcatColors.onAccent,
                            modifier = Modifier.align(Alignment.TopCenter).padding(top = 8.dp)
                                .clip(RoundedCornerShape(Radii.md)).background(ConcatColors.accent)
                                .clickable { clipboardPlacement = false }
                                .padding(horizontal = 12.dp, vertical = 5.dp),
                        )
                    }
                }
            }

            // Tool panel
            if (controller.hasImage && tool != null) {
                Box(
                    Modifier.fillMaxWidth()
                        .heightIn(max = if (tool == ImageTool.Adjust || tool == ImageTool.Retouch) 392.dp else 316.dp)
                        .clip(RoundedCornerShape(topStart = Radii.xl, topEnd = Radii.xl))
                        .background(ConcatColors.launchPanel).padding(top = 10.dp),
                ) {
                    when (tool) {
                        ImageTool.Crop -> CropPanel(controller)
                        ImageTool.Adjust -> AdjustPanel(controller)
                        ImageTool.Retouch -> RetouchPanel(controller)
                        ImageTool.Filter -> FilterPanel(controller)
                        ImageTool.Brush -> BrushPanel(controller)
                        ImageTool.Layers -> LayersPanel(controller) { startClipboardPlacement() }
                        ImageTool.Channels -> ChannelsPanel(controller) {
                            val ch = controller.activeChannel
                            chooseTool(ImageTool.Adjust)
                            controller.openCurveEditor(ch)
                        }
                        ImageTool.Erase -> ErasePanel(controller)
                        ImageTool.Select -> SelectPanel(controller) { chooseTool(ImageTool.FreeTransform) }
                        ImageTool.Fill -> FillPanel(controller)
                        ImageTool.Picker -> PickerPanel(controller)
                        ImageTool.Move -> MovePanel(controller)
                        ImageTool.FreeTransform -> FreeTransformPanel(controller)
                        ImageTool.Puppet -> PuppetPanel(controller)
                        ImageTool.Gradient -> GradientPanel(controller)
                        ImageTool.Text -> TextPanel(controller)
                        ImageTool.Shape -> ShapePanel(controller)
                        ImageTool.Sticker -> StickerPanel(controller)
                        ImageTool.Toolbox -> {}
                        ImageTool.More -> MorePanel(controller, onPick = ::openPicker, onResize = { showResize = true }, onToolbox = { openToolbox() }, onFreeTransform = { chooseTool(ImageTool.FreeTransform) })
                        null -> {}
                    }
                }
            }

            // Bottom tool rail
            if (controller.hasImage) {
                Row(
                    Modifier.fillMaxWidth().background(ConcatColors.page)
                        .padding(bottom = 4.dp)
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    for (item in editorTools()) {
                        val label = stringResource(toolLabel(item))
                        RailButton(item, label, tool == item, enabled = !controller.busy) { chooseTool(item) }
                    }
                    QuickRailDivider()
                    QuickRailButton(
                        ConcatIcons.Maximize,
                        stringResource(R.string.imageEditor_quick_perspective),
                        enabled = !controller.busy,
                    ) {
                        chooseTool(ImageTool.Crop)
                        if (controller.hasImage) controller.startPerspective()
                    }
                    QuickRailButton(
                        ConcatIcons.Wand,
                        stringResource(R.string.imageEditor_quick_cutout),
                        enabled = !controller.busy,
                    ) { openToolbox(ToolboxTool.Cutout) }
                    QuickRailButton(
                        ConcatIcons.Meter,
                        stringResource(R.string.imageEditor_quick_compress),
                        enabled = !controller.busy,
                    ) { openToolbox(ToolboxTool.CompressionLab) }
                    QuickRailButton(
                        ConcatIcons.Rows,
                        stringResource(R.string.imageEditor_quick_stitch),
                        enabled = !controller.busy,
                    ) { openToolbox(ToolboxTool.Stitch) }
                }
            }
        }
        if (controller.busy || controller.loading) {
            Box(
                Modifier.fillMaxSize().background(Color(0x77000000))
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent().changes.forEach { it.consume() }
                            }
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(color = ConcatColors.accent, strokeWidth = 3.dp, modifier = Modifier.size(36.dp))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        controller.busyText ?: stringResource(if (controller.loading) R.string.imageEditor_loadingImage else R.string.imageEditor_loading),
                        style = ConcatType.body,
                        color = ConcatColors.fg,
                    )
                }
            }
        }
    }

    if (showSave) {
        AlertDialog(
            onDismissRequest = { showSave = false },
            containerColor = ConcatColors.launchRaised,
            title = { Text(stringResource(R.string.imageEditor_saveTitle), style = ConcatType.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                    SaveOption(stringResource(R.string.imageEditor_savePng), ConcatIcons.Image) {
                        showSave = false
                        controller.export(ExportFormat.Png)
                    }
                    SaveOption(stringResource(R.string.imageEditor_saveJpg), ConcatIcons.Export) {
                        showSave = false
                        controller.export(ExportFormat.Jpg)
                    }
                    SaveOption(stringResource(R.string.imageEditor_saveWebp), ConcatIcons.Image) {
                        showSave = false
                        controller.export(ExportFormat.Webp)
                    }
                    ValueSlider(
                        label = stringResource(R.string.imageEditor_exportQuality, controller.exportQuality),
                        value = controller.exportQuality.toFloat(),
                        range = 10f..100f,
                        describe = { "${it.roundToInt()}%" },
                        onChange = { controller.exportQuality = it.roundToInt().coerceIn(10, 100) },
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showSave = false }) { Text(stringResource(R.string.imageEditor_cancel)) }
            },
        )
    }
    if (showResize) {
        ResizeDialog(
            initialW = controller.docW,
            initialH = controller.docH,
            onDismiss = { showResize = false },
            onConfirm = { w, h ->
                if (controller.resizeDocument(w, h)) showResize = false
            },
        )
    }
}

/** Measures the viewport before the canvas area lays out. */
@Composable
private fun EmptyImageEditor(onPick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(horizontal = 24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                Modifier.size(96.dp).clip(CircleShape).background(ConcatColors.launchRaised),
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(ConcatIcons.Image, tint = ConcatColors.accent, size = 44.dp)
            }
            Spacer(Modifier.height(20.dp))
            Text(stringResource(R.string.imageEditor_title), style = ConcatType.display, color = ConcatColors.fg)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.imageEditor_chooseImageHint), style = ConcatType.body, color = ConcatColors.fgMuted)
            Spacer(Modifier.height(24.dp))
            AccentButton(stringResource(R.string.imageEditor_chooseImage), onPick, icon = ConcatIcons.Import, height = 46.dp)
            Spacer(Modifier.height(22.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeatureChip(ConcatIcons.Filter, stringResource(R.string.imageEditor_tool_filter))
                FeatureChip(ConcatIcons.Sliders, stringResource(R.string.imageEditor_tool_adjust))
                FeatureChip(ConcatIcons.Brush, stringResource(R.string.imageEditor_tool_brush))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FeatureChip(ConcatIcons.Rows, stringResource(R.string.imageEditor_tool_layers))
                FeatureChip(ConcatIcons.Maximize, stringResource(R.string.imageEditor_tool_crop))
                FeatureChip(ConcatIcons.TextMark, stringResource(R.string.imageEditor_tool_text))
            }
            Spacer(Modifier.height(24.dp))
            Text(
                stringResource(R.string.imageEditor_engineNote),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
        }
    }
}

@Composable
private fun FeatureChip(icon: ImageVector, text: String) {
    Row(
        Modifier.clip(RoundedCornerShape(16.dp)).background(ConcatColors.launchPanel).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConcatIcon(icon, tint = ConcatColors.accent, size = 14.dp)
        Spacer(Modifier.width(4.dp))
        Text(text, style = ConcatType.caption, color = ConcatColors.fgMuted)
    }
}

@Composable
private fun SmallRoundButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(38.dp).clip(CircleShape)
            .background(if (active) ConcatColors.accent else Color(0xCC1E1E22))
            .border(1.dp, if (active) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
            .clickable(onClickLabel = label, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        ConcatIcon(icon, tint = if (active) ConcatColors.onAccent else ConcatColors.fg, size = 18.dp, label = label)
    }
}

@Composable
private fun InAppClipboardShelf(
    controller: ImageEditorController,
    expanded: Boolean,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onStartPlacement: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (!expanded) {
        Column(
            modifier.width(30.dp).clip(RoundedCornerShape(topEnd = Radii.md, bottomEnd = Radii.md))
                .background(Color(0xE61B1B1E))
                .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(topEnd = Radii.md, bottomEnd = Radii.md))
                .clickable(onClickLabel = stringResource(R.string.imageEditor_clipboard_expand), onClick = onExpand)
                .padding(vertical = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            ConcatIcon(ConcatIcons.Paste, tint = ConcatColors.accent, size = 16.dp)
            if (controller.clipboardItems.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    controller.clipboardItems.size.toString(),
                    style = ConcatType.caption.copy(fontSize = 10.sp),
                    color = ConcatColors.accent,
                    maxLines = 1,
                )
            }
        }
        return
    }
    val shape = RoundedCornerShape(topEnd = Radii.lg, bottomEnd = Radii.lg)
    Column(
        modifier.width(112.dp).fillMaxHeight().clip(shape)
            .background(Color(0xF21B1B1E)).border(1.dp, ConcatColors.lineStrong, shape)
            .padding(6.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.imageEditor_clipboard_title),
                style = ConcatType.label, color = ConcatColors.fg,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            Box(
                Modifier.size(22.dp).clip(CircleShape).clickable(onClickLabel = stringResource(R.string.imageEditor_clipboard_collapse), onClick = onCollapse),
                contentAlignment = Alignment.Center,
            ) {
                ConcatIcon(ConcatIcons.ChevronLeft, tint = ConcatColors.fgMuted, size = 14.dp)
            }
        }
        if (controller.clipboardItems.isEmpty()) {
            Text(
                stringResource(R.string.imageEditor_clipboard_empty),
                style = ConcatType.caption.copy(fontSize = 10.sp),
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(top = 8.dp),
            )
        } else {
            Row(Modifier.fillMaxWidth().padding(top = 2.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.imageEditor_clipboard_count, controller.clipboardItems.size),
                    style = ConcatType.caption.copy(fontSize = 10.sp),
                    color = ConcatColors.fgMuted,
                    modifier = Modifier.weight(1f),
                )
                Box(
                    Modifier.size(22.dp).clip(CircleShape).clickable(onClickLabel = stringResource(R.string.imageEditor_clipboard_clear)) { controller.clearClipboardHistory() },
                    contentAlignment = Alignment.Center,
                ) {
                    ConcatIcon(ConcatIcons.Trash, tint = ConcatColors.fgDim, size = 12.dp)
                }
            }
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (item in controller.clipboardItems) {
                    val selected = item.id == controller.clipboardSelectedId
                    val shapeItem = RoundedCornerShape(Radii.sm)
                    Column(
                        Modifier.fillMaxWidth().clip(shapeItem)
                            .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised.copy(alpha = 0.65f))
                            .border(1.dp, if (selected) ConcatColors.accent else Color.Transparent, shapeItem)
                            .clickable(onClickLabel = stringResource(R.string.imageEditor_clipboard_select)) { controller.selectClipboardItem(item.id) }
                            .padding(3.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(
                            Modifier.fillMaxWidth().height(64.dp).clip(RoundedCornerShape(Radii.sm)).background(ConcatColors.well),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (!item.bitmap.isRecycled) {
                                Image(
                                    bitmap = item.bitmap.asImageBitmap(),
                                    contentDescription = stringResource(R.string.imageEditor_clipboard_title),
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Box(
                                Modifier.align(Alignment.TopEnd).padding(2.dp).size(18.dp).clip(CircleShape)
                                    .background(Color(0xAA000000))
                                    .clickable(onClickLabel = stringResource(R.string.imageEditor_clipboard_delete)) { controller.deleteClipboardItem(item.id) },
                                contentAlignment = Alignment.Center,
                            ) {
                                ConcatIcon(ConcatIcons.Close, tint = ConcatColors.fg, size = 10.dp)
                            }
                        }
                        Text(
                            "${item.bitmap.width}×${item.bitmap.height}",
                            style = ConcatType.caption.copy(fontSize = 9.sp),
                            color = if (selected) ConcatColors.accent else ConcatColors.fgMuted,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                    }
                }
            }
            Spacer(Modifier.height(5.dp))
            ClipboardShelfButton(stringResource(R.string.imageEditor_select_paste), accent = true, enabled = controller.hasClipboard && !controller.busy) {
                controller.pasteClipboard(false)
            }
            Spacer(Modifier.height(4.dp))
            ClipboardShelfButton(stringResource(R.string.imageEditor_clipboard_pasteAnywhere), enabled = controller.hasClipboard && !controller.busy) {
                onStartPlacement()
            }
            Spacer(Modifier.height(4.dp))
            ClipboardShelfButton(stringResource(R.string.imageEditor_select_pasteInPlace), enabled = controller.hasClipboard && !controller.busy) {
                controller.pasteClipboard(true)
            }
        }
    }
}

@Composable
private fun ClipboardShelfButton(label: String, accent: Boolean = false, enabled: Boolean, onClick: () -> Unit) {
    val bg = when {
        !enabled -> ConcatColors.raised.copy(alpha = 0.45f)
        accent -> ConcatColors.accent
        else -> ConcatColors.raised
    }
    val ink = when {
        !enabled -> ConcatColors.fgDim
        accent -> ConcatColors.onAccent
        else -> ConcatColors.fg
    }
    Box(
        Modifier.fillMaxWidth().height(29.dp).clip(RoundedCornerShape(Radii.sm))
            .background(bg).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = ConcatType.caption.copy(fontSize = 10.sp), color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

private fun editorTools(): List<ImageTool> = listOf(
    ImageTool.Crop, ImageTool.Adjust, ImageTool.Retouch, ImageTool.Filter, ImageTool.Brush,
    ImageTool.Erase, ImageTool.Select, ImageTool.Fill, ImageTool.Picker,
    ImageTool.Move, ImageTool.FreeTransform, ImageTool.Puppet, ImageTool.Gradient, ImageTool.Channels, ImageTool.Layers, ImageTool.Text,
    ImageTool.Shape, ImageTool.Sticker, ImageTool.Toolbox, ImageTool.More,
)

private fun toolLabel(tool: ImageTool): Int = when (tool) {
    ImageTool.Crop -> R.string.imageEditor_tool_crop
    ImageTool.Adjust -> R.string.imageEditor_tool_adjust
    ImageTool.Retouch -> R.string.imageEditor_tool_retouch
    ImageTool.Filter -> R.string.imageEditor_tool_filter
    ImageTool.Brush -> R.string.imageEditor_tool_brush
    ImageTool.Layers -> R.string.imageEditor_tool_layers
    ImageTool.Channels -> R.string.imageEditor_tool_channels
    ImageTool.Erase -> R.string.imageEditor_tool_erase
    ImageTool.Select -> R.string.imageEditor_tool_select
    ImageTool.Fill -> R.string.imageEditor_tool_fill
    ImageTool.Picker -> R.string.imageEditor_tool_picker
    ImageTool.Move -> R.string.imageEditor_tool_move
    ImageTool.FreeTransform -> R.string.imageEditor_tool_freeTransform
    ImageTool.Puppet -> R.string.imageEditor_tool_puppet
    ImageTool.Gradient -> R.string.imageEditor_tool_gradient
    ImageTool.Text -> R.string.imageEditor_tool_text
    ImageTool.Shape -> R.string.imageEditor_tool_shape
    ImageTool.Sticker -> R.string.imageEditor_tool_sticker
    ImageTool.Toolbox -> R.string.imageEditor_toolbox
    ImageTool.More -> R.string.imageEditor_tool_more
}

private fun toolIcon(tool: ImageTool): ImageVector = when (tool) {
    ImageTool.Crop -> ConcatIcons.Maximize
    ImageTool.Adjust -> ConcatIcons.Sliders
    ImageTool.Retouch -> ConcatIcons.Sparkle
    ImageTool.Filter -> ConcatIcons.Filter
    ImageTool.Brush -> ConcatIcons.Brush
    ImageTool.Layers -> ConcatIcons.Rows
    ImageTool.Channels -> ConcatIcons.Copy
    ImageTool.Erase -> ConcatIcons.Sparkle
    ImageTool.Select -> ConcatIcons.Fit
    ImageTool.Fill -> ConcatIcons.Shapes
    ImageTool.Picker -> ConcatIcons.Pipette
    ImageTool.Move -> ConcatIcons.Move
    ImageTool.FreeTransform -> ConcatIcons.Maximize
    ImageTool.Puppet -> ConcatIcons.Link
    ImageTool.Gradient -> ConcatIcons.Image
    ImageTool.Text -> ConcatIcons.TextMark
    ImageTool.Shape -> ConcatIcons.ShapeDraw
    ImageTool.Sticker -> ConcatIcons.Sticker
    ImageTool.Toolbox -> ConcatIcons.Wand
    ImageTool.More -> ConcatIcons.More
}

@Composable
private fun QuickRailDivider() {
    Box(Modifier.padding(horizontal = 4.dp).width(1.dp).height(30.dp).background(ConcatColors.lineStrong))
}

@Composable
private fun QuickRailButton(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    val ink = if (enabled) ConcatColors.fg else ConcatColors.fgDim
    Column(
        Modifier.width(58.dp).clip(RoundedCornerShape(12.dp))
            .background(ConcatColors.raised.copy(alpha = 0.55f))
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConcatIcon(icon, tint = ink, size = 22.dp, label = label)
        Spacer(Modifier.height(3.dp))
        Text(label, style = ConcatType.caption.copy(fontSize = 10.sp), color = ink, maxLines = 1)
    }
}

@Composable
private fun RailButton(tool: ImageTool, label: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Column(
        Modifier.width(58.dp).clip(RoundedCornerShape(12.dp))
            .background(if (selected) ConcatColors.accentSoft else Color.Transparent)
            .clickable(enabled = enabled, onClickLabel = label, onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        ConcatIcon(toolIcon(tool), tint = if (selected) ConcatColors.accent else ConcatColors.fgMuted, size = 22.dp, label = label)
        Spacer(Modifier.height(3.dp))
        Text(label, style = ConcatType.caption.copy(fontSize = 10.sp), color = if (selected) ConcatColors.accent else ConcatColors.fgMuted, maxLines = 1)
    }
}

@Composable
private fun SaveOption(text: String, icon: ImageVector, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConcatIcon(icon, tint = ConcatColors.accent, size = 20.dp)
        Spacer(Modifier.width(10.dp))
        Text(text, style = ConcatType.body, color = ConcatColors.fg)
    }
}

// ---- crop overlay & hit testing -----------------------------------------

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCropOverlay(
    crop: NormRect, px: Float, py: Float, w: Float, h: Float, stroke: Float, handle: Float,
) {
    val l = px + crop.left * w
    val t = py + crop.top * h
    val r = px + crop.right * w
    val b = py + crop.bottom * h
    val dim = Color(0xAA000000)
    if (crop.top > 0.001f) drawRect(dim, Offset(px, py), Size(w, crop.top * h))
    if (crop.bottom < 0.999f) drawRect(dim, Offset(px, b), Size(w, h - crop.bottom * h))
    if (crop.left > 0.001f) drawRect(dim, Offset(px, t), Size(crop.left * w, b - t))
    if (crop.right < 0.999f) drawRect(dim, Offset(r, t), Size(w - crop.right * w, b - t))
    drawRect(ConcatColors.accent, Offset(l, t), Size(r - l, b - t), style = Stroke(stroke))
    val centers = listOf(
        Offset(l, t), Offset(r, t), Offset(l, b), Offset(r, b),
        Offset((l + r) / 2f, t), Offset((l + r) / 2f, b), Offset(l, (t + b) / 2f), Offset(r, (t + b) / 2f),
    )
    for (c in centers) {
        drawCircle(Color.White, handle, c)
        drawCircle(ConcatColors.accent, handle * 0.55f, c)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPerspectiveOverlay(
    corners: List<NormPoint>, px: Float, py: Float, w: Float, h: Float, stroke: Float, handle: Float,
) {
    if (corners.size != 4) return
    val pts = corners.map { Offset(px + it.x * w, py + it.y * h) }
    // Dim everything outside the quad (EvenOdd fill of the image rect + the quad).
    val dimPath = Path().apply {
        fillType = androidx.compose.ui.graphics.PathFillType.EvenOdd
        moveTo(px, py); lineTo(px + w, py); lineTo(px + w, py + h); lineTo(px, py + h); close()
        moveTo(pts[0].x, pts[0].y)
        for (i in 1 until 4) lineTo(pts[i].x, pts[i].y)
        close()
    }
    drawPath(dimPath, Color(0xAA000000))
    // Thirds grid inside the quad (bilinear interpolation of the four corners).
    val grid = Color(0x66FFFFFF)
    fun edge(a: Offset, b: Offset, t: Float) = Offset(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t)
    for (t in listOf(1f / 3f, 2f / 3f)) {
        val top = edge(pts[0], pts[1], t)
        val bottom = edge(pts[3], pts[2], t)
        drawLine(grid, top, bottom, 1f)
        val left = edge(pts[0], pts[3], t)
        val right = edge(pts[1], pts[2], t)
        drawLine(grid, left, right, 1f)
    }
    for (i in 0 until 4) {
        drawLine(ConcatColors.accent, pts[i], pts[(i + 1) % 4], stroke)
    }
    for (c in pts) {
        drawCircle(Color.White, handle, c)
        drawCircle(ConcatColors.accent, handle * 0.55f, c)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFreeTransformOverlay(
    ft: FreeTransformState, px: Float, py: Float, s: Float, stroke: Float, handle: Float, rotOffsetDoc: Float,
) {
    val corners = freeTransformCorners(ft).map { Offset(px + it.first * s, py + it.second * s) }
    if (corners.size != 4) return
    val outline = Path().apply {
        moveTo(corners[0].x, corners[0].y)
        for (i in 1 until 4) lineTo(corners[i].x, corners[i].y)
        close()
    }
    drawPath(outline, ConcatColors.accent.copy(alpha = 0.08f))
    drawPath(outline, ConcatColors.accent, style = Stroke(width = stroke))
    // Rotation handle above the top edge.
    val rot = freeTransformRotationHandle(ft, rotOffsetDoc)
    val rotScreen = Offset(px + rot.first * s, py + rot.second * s)
    val topMid = Offset((corners[0].x + corners[1].x) / 2f, (corners[0].y + corners[1].y) / 2f)
    drawLine(ConcatColors.accent, topMid, rotScreen, stroke)
    drawCircle(Color.White, handle, rotScreen)
    drawCircle(ConcatColors.accent, handle * 0.55f, rotScreen)
    for (c in corners) {
        drawCircle(Color.White, handle, c)
        drawCircle(ConcatColors.accent, handle * 0.55f, c)
    }
}

// ---- panels -------------------------------------------------------------

@Composable
private fun PanelTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = ConcatType.label, color = ConcatColors.fgMuted, modifier = modifier.padding(horizontal = Spacing.lg, vertical = 2.dp))
}

/** Compact top-bar toggle that shows the untouched original image while active. */
@Composable
private fun CompareButton(label: String, active: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val bg = if (active) ConcatColors.accent else ConcatColors.raised
    val ink = when {
        active -> ConcatColors.onAccent
        enabled -> ConcatColors.fg
        else -> ConcatColors.fgDim
    }
    Row(
        Modifier.height(34.dp).clip(RoundedCornerShape(17.dp)).background(bg)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ConcatIcon(ConcatIcons.Split, tint = ink, size = 16.dp)
        Spacer(Modifier.width(4.dp))
        Text(label, style = ConcatType.label, color = ink, maxLines = 1)
    }
}

@Composable
private fun CropPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTitle(stringResource(R.string.imageEditor_crop_title), Modifier.padding(0.dp).weight(1f))
            if (!controller.cropRect.isFull) {
                TextButton(onClick = { controller.resetCrop() }) { Text(stringResource(R.string.imageEditor_crop_reset), color = ConcatColors.accent, style = ConcatType.label) }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (aspect in CropAspect.entries) {
                ChoiceChip(stringResource(aspectLabel(aspect)), selected = controller.cropAspect == aspect, onClick = { controller.chooseCropAspect(aspect) })
            }
        }
        if (controller.perspectiveActive) {
            Text(
                stringResource(R.string.imageEditor_crop_perspectiveHint),
                style = ConcatType.caption, color = ConcatColors.fgDim,
                modifier = Modifier.padding(bottom = 8.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp).horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(stringResource(R.string.imageEditor_crop_perspectiveReset), { controller.resetPerspective() }, height = 36.dp)
                GhostButton(stringResource(R.string.imageEditor_crop_perspectiveCancel), { controller.cancelPerspective() }, height = 36.dp)
                AccentButton(
                    stringResource(R.string.imageEditor_crop_perspectiveApply),
                    { controller.applyPerspective() },
                    enabled = !controller.busy && perspectiveQuadValid(controller.perspectiveCorners),
                    icon = ConcatIcons.Check,
                    height = 36.dp,
                )
            }
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(stringResource(R.string.imageEditor_crop_rotateLeft), { controller.rotate(false) }, icon = ConcatIcons.Reset, height = 36.dp)
                GhostButton(stringResource(R.string.imageEditor_crop_rotateRight), { controller.rotate(true) }, icon = ConcatIcons.Redo, height = 36.dp)
                GhostButton(stringResource(R.string.imageEditor_crop_flipH), { controller.flip(true) }, icon = ConcatIcons.Split, height = 36.dp)
                GhostButton(stringResource(R.string.imageEditor_crop_flipV), { controller.flip(false) }, icon = ConcatIcons.Split, height = 36.dp)
                GhostButton(stringResource(R.string.imageEditor_crop_perspective), { controller.startPerspective() }, icon = ConcatIcons.Maximize, height = 36.dp)
            }
            Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.End) {
                AccentButton(stringResource(R.string.imageEditor_crop_apply), { controller.applyCrop() }, enabled = !controller.busy && !controller.cropRect.isFull, icon = ConcatIcons.Check, height = 36.dp)
            }
        }
    }
}

private fun aspectLabel(aspect: CropAspect): Int = when (aspect) {
    CropAspect.Free -> R.string.imageEditor_crop_asp_free
    CropAspect.Original -> R.string.imageEditor_crop_asp_orig
    CropAspect.Square -> R.string.imageEditor_crop_asp_square
    CropAspect.R4x3 -> R.string.imageEditor_crop_asp_ratio4x3
    CropAspect.R3x4 -> R.string.imageEditor_crop_asp_ratio3x4
    CropAspect.R16x9 -> R.string.imageEditor_crop_asp_ratio16x9
    CropAspect.R9x16 -> R.string.imageEditor_crop_asp_ratio9x16
}

@Composable
private fun AdjustPanel(controller: ImageEditorController) {
    val p = controller.photoAdjust
    val lutLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) controller.loadCubeLut(uri)
    }
    LaunchedEffect(
        controller.documentSerial, controller.selectedId, controller.photoAdjust.curveChannel,
        controller.photoAdjust.levelsChannel, controller.photoAdjust.kind, controller.undoCount, controller.redoCount,
    ) {
        if (controller.photoAdjust.kind == PhotoAdjustmentKind.Curves) controller.refreshCurveHistogram()
        if (controller.photoAdjust.kind == PhotoAdjustmentKind.Levels) controller.refreshLevelsHistogram()
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (kind in PhotoAdjustmentKind.entries) {
                ChoiceChip(
                    text = stringResource(photoKindLabel(kind)),
                    selected = p.kind == kind,
                    onClick = { controller.setPhotoKind(kind) },
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
            when (p.kind) {
                PhotoAdjustmentKind.BrightnessContrast -> BrightnessContrastEditor(controller, p.bc)
                PhotoAdjustmentKind.Levels -> LevelsEditor(controller, p)
                PhotoAdjustmentKind.Curves -> CurvesEditor(controller, p)
                PhotoAdjustmentKind.Exposure -> ExposureEditor(controller, p.exposure)
                PhotoAdjustmentKind.Vibrance -> VibranceEditor(controller, p.vibrance)
                PhotoAdjustmentKind.HueSaturation -> HueSaturationEditor(controller, p.hueSat)
                PhotoAdjustmentKind.ColorBalance -> ColorBalanceEditor(controller, p.colorBalance)
                PhotoAdjustmentKind.BlackWhite -> BlackWhiteEditor(controller, p)
                PhotoAdjustmentKind.PhotoFilter -> PhotoFilterEditor(controller, p)
                PhotoAdjustmentKind.ChannelMixer -> ChannelMixerEditor(controller, p.mixer)
                PhotoAdjustmentKind.ColorLookup -> ColorLookupEditor(controller, p.lookup) { lutLauncher.launch(arrayOf("*/*")) }
                PhotoAdjustmentKind.Invert -> Text(
                    stringResource(R.string.imageEditor_photo_invert_hint),
                    style = ConcatType.caption, color = ConcatColors.fgDim,
                    modifier = Modifier.padding(vertical = 8.dp),
                )
                PhotoAdjustmentKind.Posterize -> LabelledSlider(
                    R.string.imageEditor_photo_posterize_levels, p.posterizeLevels.toFloat(), 2f..64f,
                ) { v -> controller.updatePhotoAdjust { it.copy(posterizeLevels = v.roundToInt().coerceIn(2, 64)) } }
                PhotoAdjustmentKind.Threshold -> LabelledSlider(
                    R.string.imageEditor_photo_threshold_level, p.thresholdLevel, 0f..255f,
                ) { v -> controller.updatePhotoAdjust { it.copy(thresholdLevel = v.roundToInt().toFloat()) } }
                PhotoAdjustmentKind.GradientMap -> GradientMapEditor(controller, p.gradient)
                PhotoAdjustmentKind.SelectiveColor -> SelectiveColorEditor(controller, p.selective)
            }
            val neutral = isPhotoAdjustNeutral(p)
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(
                    stringResource(R.string.imageEditor_photo_reset),
                    { controller.resetPhotoAdjust() },
                    enabled = !neutral && !controller.busy,
                    height = 36.dp,
                )
                AccentButton(
                    stringResource(R.string.imageEditor_photo_apply),
                    { controller.applyPhotoAdjustment() },
                    enabled = !neutral && !controller.busy,
                    icon = ConcatIcons.Check,
                    height = 36.dp,
                )
            }
        }
    }
}

private fun photoKindLabel(kind: PhotoAdjustmentKind): Int = when (kind) {
    PhotoAdjustmentKind.BrightnessContrast -> R.string.imageEditor_photo_kind_bc
    PhotoAdjustmentKind.Levels -> R.string.imageEditor_photo_kind_levels
    PhotoAdjustmentKind.Curves -> R.string.imageEditor_photo_kind_curves
    PhotoAdjustmentKind.Exposure -> R.string.imageEditor_photo_kind_exposure
    PhotoAdjustmentKind.Vibrance -> R.string.imageEditor_photo_kind_vibrance
    PhotoAdjustmentKind.HueSaturation -> R.string.imageEditor_photo_kind_hueSat
    PhotoAdjustmentKind.ColorBalance -> R.string.imageEditor_photo_kind_colorBalance
    PhotoAdjustmentKind.BlackWhite -> R.string.imageEditor_photo_kind_blackWhite
    PhotoAdjustmentKind.PhotoFilter -> R.string.imageEditor_photo_kind_photoFilter
    PhotoAdjustmentKind.ChannelMixer -> R.string.imageEditor_photo_kind_channelMixer
    PhotoAdjustmentKind.ColorLookup -> R.string.imageEditor_photo_kind_colorLookup
    PhotoAdjustmentKind.Invert -> R.string.imageEditor_photo_kind_invert
    PhotoAdjustmentKind.Posterize -> R.string.imageEditor_photo_kind_posterize
    PhotoAdjustmentKind.Threshold -> R.string.imageEditor_photo_kind_threshold
    PhotoAdjustmentKind.GradientMap -> R.string.imageEditor_photo_kind_gradientMap
    PhotoAdjustmentKind.SelectiveColor -> R.string.imageEditor_photo_kind_selectiveColor
}

@Composable
private fun LabelledSlider(
    label: Int,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    describe: (Float) -> String = { it.roundToInt().toString() },
    onChange: (Float) -> Unit,
) {
    ValueSlider(stringResource(label), value, range, describe, onChange)
}

@Composable
private fun ChannelTabs(selected: ColorChannel, onSelect: (ColorChannel) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (ch in listOf(ColorChannel.Rgb, ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue)) {
            ChoiceChip(text = stringResource(channelTitle(ch)), selected = selected == ch, onClick = { onSelect(ch) })
        }
    }
}

private fun channelTitle(channel: ColorChannel): Int = when (channel) {
    ColorChannel.Rgb -> R.string.imageEditor_channels_rgb
    ColorChannel.Red -> R.string.imageEditor_channels_red
    ColorChannel.Green -> R.string.imageEditor_channels_green
    ColorChannel.Blue -> R.string.imageEditor_channels_blue
}

private fun curveChannelColor(channel: ColorChannel): Color = when (channel) {
    ColorChannel.Red -> Color(0xFFFF6B6B)
    ColorChannel.Green -> Color(0xFF65E07A)
    ColorChannel.Blue -> Color(0xFF6C9BFF)
    ColorChannel.Rgb -> Color(0xFFE6E6EB)
}

@Composable
private fun BrightnessContrastEditor(controller: ImageEditorController, bc: BrightnessContrastParams) {
    LabelledSlider(R.string.imageEditor_photo_brightness, bc.brightness, -150f..150f) { v ->
        controller.updatePhotoAdjust { it.copy(bc = it.bc.copy(brightness = v.roundToInt().toFloat())) }
    }
    LabelledSlider(R.string.imageEditor_photo_contrast, bc.contrast, -100f..100f) { v ->
        controller.updatePhotoAdjust { it.copy(bc = it.bc.copy(contrast = v.roundToInt().toFloat())) }
    }
    Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_legacy),
            selected = bc.legacy,
            onClick = { controller.updatePhotoAdjust { it.copy(bc = it.bc.copy(legacy = !it.bc.legacy)) } },
        )
    }
}

@Composable
private fun LevelsEditor(controller: ImageEditorController, p: PhotoAdjustParams) {
    val ch = p.levelsChannel
    val lv = p.levels.forChannel(ch)
    ChannelTabs(ch) { nextCh -> controller.updatePhotoAdjust { cur -> cur.copy(levelsChannel = nextCh) } }
    TonePickerRow(controller)
    val accent = curveChannelColor(ch)
    HistogramGraph(controller.levelsHistogram, accent, Modifier)
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.End,
    ) {
        GhostButton(
            stringResource(R.string.imageEditor_photo_levels_auto),
            { controller.autoLevels() },
            enabled = !controller.busy,
            height = 32.dp,
        )
    }
    LabelledSlider(R.string.imageEditor_photo_levels_inputBlack, lv.inBlack, 0f..254f) { v ->
        controller.updateLevels(ch) { it.copy(inBlack = v) }
    }
    LabelledSlider(R.string.imageEditor_photo_levels_inputWhite, lv.inWhite, 1f..255f) { v ->
        controller.updateLevels(ch) { it.copy(inWhite = v) }
    }
    LabelledSlider(R.string.imageEditor_photo_levels_gamma, lv.gamma, 0.01f..9.99f, { twoDecimals(it) }) { v ->
        controller.updateLevels(ch) { it.copy(gamma = v) }
    }
    LabelledSlider(R.string.imageEditor_photo_levels_outBlack, lv.outBlack, 0f..255f) { v ->
        controller.updateLevels(ch) { it.copy(outBlack = v) }
    }
    LabelledSlider(R.string.imageEditor_photo_levels_outWhite, lv.outWhite, 0f..255f) { v ->
        controller.updateLevels(ch) { it.copy(outWhite = v) }
    }
}

@Composable
private fun HistogramGraph(histogram: IntArray, accent: Color, modifier: Modifier) {
    val shape = RoundedCornerShape(Radii.md)
    ComposeCanvas(
        modifier.fillMaxWidth().height(64.dp).clip(shape)
            .background(ConcatColors.well)
            .border(1.dp, Color(0xFF34343C), shape)
            .padding(6.dp),
    ) {
        val maxCount = histogram.maxOrNull() ?: 0
        if (maxCount <= 0) return@ComposeCanvas
        val n = histogram.size
        val bw = size.width / n
        for (i in 0 until n) {
            val frac = sqrt(histogram[i].toFloat() / maxCount.toFloat())
            val bh = frac * size.height * 0.94f
            if (bh >= 1f) {
                drawRect(
                    color = accent.copy(alpha = 0.35f),
                    topLeft = Offset(i * bw, size.height - bh),
                    size = Size((bw - 1f).coerceAtLeast(1f), bh),
                )
            }
        }
    }
}

private fun twoDecimals(v: Float): String = String.format(java.util.Locale.US, "%.2f", v)

@Composable
private fun TonePickerRow(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().padding(bottom = 4.dp)) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            for (picker in TonePicker.entries) {
                ChoiceChip(
                    text = stringResource(tonePickerLabelKey(picker)),
                    selected = controller.tonePickerArmed == picker,
                    onClick = { controller.toggleTonePicker(picker) },
                )
            }
        }
        if (controller.tonePickerArmed != null) {
            Text(
                stringResource(R.string.imageEditor_photo_pickerHint),
                style = ConcatType.caption,
                color = ConcatColors.accent,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
    }
}

private fun tonePickerLabelKey(p: TonePicker): Int = when (p) {
    TonePicker.Black -> R.string.imageEditor_photo_pickerBlack
    TonePicker.Gray -> R.string.imageEditor_photo_pickerGray
    TonePicker.White -> R.string.imageEditor_photo_pickerWhite
}

@Composable
private fun CurvesEditor(controller: ImageEditorController, p: PhotoAdjustParams) {
    val pts = p.curveSet.forChannel(p.curveChannel)
    val accent = curveChannelColor(p.curveChannel)
    val pencilMode = p.curvePencil
    val storedPencil = p.curveSet.pencilForChannel(p.curveChannel)
    val fallbackPencil = remember(pts) { pencilMapFromCurve(pts) }
    val pencilMap = storedPencil ?: fallbackPencil
    // PhotoCraft overlays_for(): only the composite (RGB) channel shows the other channels'
    // curves behind the active one; R/G/B tabs show just their own curve.
    val overlays = remember(p.curveSet, p.curveChannel) {
        if (p.curveChannel != ColorChannel.Rgb) emptyList()
        else listOf(ColorChannel.Red, ColorChannel.Green, ColorChannel.Blue)
            .mapNotNull { ch ->
                val op = p.curveSet.forChannel(ch)
                if (isIdentityCurve(op)) null else op to curveChannelColor(ch)
            }
    }
    var showPresets by remember { mutableStateOf(false) }
    // End points are edited by the clipping handles on the tone bars, so only interior points
    // are selectable in the plot and shown in the Input/Output fields.
    val sel = controller.selectedCurvePoint.takeIf { it in 1 until pts.lastIndex }

    if (controller.curveIsolated && p.curveChannel != ColorChannel.Rgb) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(text = stringResource(channelTitle(p.curveChannel)), selected = true, onClick = {})
            ChoiceChip(
                text = stringResource(R.string.imageEditor_photo_curveAllChannels),
                selected = false,
                onClick = { controller.exitCurveIsolated() },
            )
        }
    } else {
        ChannelTabs(p.curveChannel) { controller.setCurveChannel(it) }
    }
    TonePickerRow(controller)
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_curveMode_points),
            selected = !pencilMode,
            onClick = { controller.setCurvePencilMode(false) },
        )
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_curveMode_pencil),
            selected = pencilMode,
            onClick = { controller.setCurvePencilMode(true) },
        )
        if (pencilMode) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_photo_curveSmooth),
                selected = false,
                onClick = { controller.smoothCurvePencil() },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_photo_curveToPoints),
                selected = false,
                onClick = { controller.fitCurvePointsFromPencil() },
            )
        }
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_curvePreset),
            selected = showPresets,
            onClick = { showPresets = true },
        )
        GhostButton(
            stringResource(R.string.imageEditor_photo_curveResetChannel),
            { controller.resetCurrentCurve() },
            enabled = !controller.busy,
            height = 32.dp,
        )
    }

    val shape = RoundedCornerShape(Radii.md)
    Box(
        Modifier.fillMaxWidth().height(194.dp).clip(shape)
            .background(ConcatColors.well)
            .border(1.dp, Color(0xFF34343C), shape),
    ) {
        CurvesGraph(controller, pts, pencilMode, pencilMap, overlays, controller.curveHistogram, accent, Modifier.fillMaxSize())
    }

    if (sel != null) {
        var inputText by remember(sel) { mutableStateOf(((pts[sel].x * 255f).roundToInt()).toString()) }
        var outputText by remember(sel) { mutableStateOf(((pts[sel].y * 255f).roundToInt()).toString()) }
        LaunchedEffect(sel, pts[sel].x, pts[sel].y) {
            inputText = (pts[sel].x * 255f).roundToInt().toString()
            outputText = (pts[sel].y * 255f).roundToInt().toString()
        }
        Row(
            Modifier.fillMaxWidth().padding(top = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(stringResource(R.string.imageEditor_photo_curveInput), style = ConcatType.caption, color = ConcatColors.fgMuted)
            OutlinedTextField(
                value = inputText,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(3)
                    inputText = digits
                    digits.toIntOrNull()?.let { n -> if (n in 0..255) controller.setCurvePointInput(sel, n / 255f) }
                },
                modifier = Modifier.width(74.dp),
                singleLine = true,
                textStyle = ConcatType.label.copy(color = ConcatColors.fg),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            Text(stringResource(R.string.imageEditor_photo_curveOutput), style = ConcatType.caption, color = ConcatColors.fgMuted)
            OutlinedTextField(
                value = outputText,
                onValueChange = { raw ->
                    val digits = raw.filter { it.isDigit() }.take(3)
                    outputText = digits
                    digits.toIntOrNull()?.let { n -> if (n in 0..255) controller.setCurvePointOutput(sel, n / 255f) }
                },
                modifier = Modifier.width(74.dp),
                singleLine = true,
                textStyle = ConcatType.label.copy(color = ConcatColors.fg),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            )
            if (sel > 0 && sel < pts.lastIndex) {
                TextButton(onClick = { controller.removeSelectedCurvePoint() }) {
                    Text(stringResource(R.string.imageEditor_photo_curveDelete), color = ConcatColors.accent, style = ConcatType.label)
                }
            }
        }
    }
    Text(
        if (pencilMode) stringResource(R.string.imageEditor_photo_curvePencilHint)
        else stringResource(R.string.imageEditor_photo_curveHint),
        style = ConcatType.caption,
        color = ConcatColors.fgDim,
        modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
    )

    if (showPresets) {
        CurvePresetDialog(controller) { showPresets = false }
    }
}

@Composable
private fun CurvePresetDialog(controller: ImageEditorController, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = { Text(stringResource(R.string.imageEditor_photo_curvePreset), style = ConcatType.title) },
        text = {
            Column(
                Modifier.heightIn(max = 380.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    for (kind in CurvePresetKind.entries) {
                        ChoiceChip(
                            text = stringResource(curvePresetLabel(kind)),
                            selected = false,
                            onClick = {
                                controller.applyCurvePreset(kind)
                                onDismiss()
                            },
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                if (controller.curvePresets.isEmpty()) {
                    Text(stringResource(R.string.imageEditor_photo_curvePresetEmpty), style = ConcatType.caption, color = ConcatColors.fgDim)
                } else {
                    controller.curvePresets.forEachIndexed { index, (presetName, _) ->
                        Row(
                            Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TextButton(
                                onClick = {
                                    controller.loadCurvePreset(index)
                                    onDismiss()
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(presetName, color = ConcatColors.accent, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            TextButton(onClick = { controller.deleteCurvePreset(index) }) {
                                Text(stringResource(R.string.imageEditor_photo_curvePresetDelete), color = ConcatColors.fgMuted)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                    placeholder = { Text(stringResource(R.string.imageEditor_photo_curvePresetName)) },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = {
                            if (name.isNotBlank()) {
                                controller.saveCurvePreset(name)
                                name = ""
                            }
                        },
                    ) {
                        Text(stringResource(R.string.imageEditor_photo_curveSavePreset), color = ConcatColors.accent)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.imageEditor_dialog_close)) }
        },
    )
}

private fun curvePresetLabel(kind: CurvePresetKind): Int = when (kind) {
    CurvePresetKind.Default -> R.string.imageEditor_photo_curve_preset_default
    CurvePresetKind.Lighten -> R.string.imageEditor_photo_curve_preset_lighten
    CurvePresetKind.Darken -> R.string.imageEditor_photo_curve_preset_darken
    CurvePresetKind.Contrast -> R.string.imageEditor_photo_curve_preset_contrast
    CurvePresetKind.Fade -> R.string.imageEditor_photo_curve_preset_fade
    CurvePresetKind.Film -> R.string.imageEditor_photo_curve_preset_film
}

@Composable
private fun CurvesGraph(
    controller: ImageEditorController,
    points: List<CurvePoint>,
    pencilMode: Boolean,
    pencilMap: List<Float>,
    overlays: List<Pair<List<CurvePoint>, Color>>,
    histogram: IntArray,
    accent: Color,
    modifier: Modifier,
) {
    val pointsState = rememberUpdatedState(points)
    var activeHandle by remember { mutableIntStateOf(-1) }
    ComposeCanvas(
        modifier.pointerInput(pencilMode) {
            val padPx = 11.dp.toPx()
            val barPx = 9.dp.toPx()
            val gapPx = 4.dp.toPx()
            val offPx = 18.dp.toPx()
            val handleReachPx = 24.dp.toPx()
            val plotW = (size.width - padPx * 2f - barPx - gapPx).coerceAtLeast(1f)
            val plotH = (size.height - padPx * 2f - barPx - gapPx).coerceAtLeast(1f)
            val underMidY = padPx + plotH + gapPx + barPx / 2f
            val rightMidX = padPx + plotW + gapPx + barPx / 2f
            fun toScreen(pt: CurvePoint): Offset = Offset(
                padPx + pt.x.coerceIn(0f, 1f) * plotW,
                padPx + (1f - pt.y.coerceIn(0f, 1f)) * plotH,
            )
            fun toNorm(pos: Offset): Offset = Offset(
                ((pos.x - padPx) / plotW).coerceIn(0f, 1f),
                (1f - (pos.y - padPx) / plotH).coerceIn(0f, 1f),
            )
            fun outsidePlot(pos: Offset): Boolean =
                pos.x < padPx - offPx || pos.x > padPx + plotW + offPx ||
                    pos.y < padPx - offPx || pos.y > padPx + plotH + offPx
            fun pickPoint(pos: Offset): Int {
                val pts = pointsState.value
                var best = -1
                var bestDist = handleReachPx
                // End points live on the tone-bar clipping handles, not on the plot.
                for (i in 1 until pts.lastIndex) {
                    val d = (toScreen(pts[i]) - pos).getDistance()
                    if (d <= bestDist) {
                        bestDist = d
                        best = i
                    }
                }
                return best
            }
            fun handleCenters(pts: List<CurvePoint>): Array<Offset> {
                val first = pts.firstOrNull() ?: CurvePoint(0f, 0f)
                val last = pts.lastOrNull() ?: CurvePoint(1f, 1f)
                return arrayOf(
                    Offset(padPx + first.x.coerceIn(0f, 1f) * plotW, underMidY),
                    Offset(padPx + last.x.coerceIn(0f, 1f) * plotW, underMidY),
                    Offset(rightMidX, padPx + (1f - first.y.coerceIn(0f, 1f)) * plotH),
                    Offset(rightMidX, padPx + (1f - last.y.coerceIn(0f, 1f)) * plotH),
                )
            }
            fun pickBarHandle(pos: Offset): Int {
                val pts = pointsState.value
                if (pts.size < 2) return -1
                val centers = handleCenters(pts)
                var nearest = -1
                var nearestD = Float.MAX_VALUE
                for (h in 0..3) {
                    val d = (centers[h] - pos).getDistance()
                    if (d < nearestD) { nearestD = d; nearest = h }
                }
                if (nearestD <= handleReachPx) return nearest
                val bottomZone = pos.y >= padPx + plotH + gapPx - 10.dp.toPx() &&
                    pos.x >= padPx - offPx && pos.x <= padPx + plotW + offPx
                val rightZone = pos.x >= padPx + plotW + gapPx - 10.dp.toPx() &&
                    pos.y >= padPx - offPx && pos.y <= padPx + plotH + offPx
                if (bottomZone) return if (abs(pos.x - centers[0].x) <= abs(pos.x - centers[1].x)) 0 else 1
                if (rightZone) return if (abs(pos.y - centers[2].y) <= abs(pos.y - centers[3].y)) 2 else 3
                return -1
            }
            fun applyHandle(handle: Int, pos: Offset) {
                val pts = controller.photoAdjust.curveSet.forChannel(controller.photoAdjust.curveChannel)
                if (pts.size < 2) return
                when (handle) {
                    CURVE_CLIP_INPUT_BLACK, CURVE_CLIP_INPUT_WHITE ->
                        controller.setCurveClipHandle(handle, ((pos.x - padPx) / plotW).coerceIn(0f, 1f))
                    CURVE_CLIP_OUTPUT_BLACK, CURVE_CLIP_OUTPUT_WHITE ->
                        controller.setCurveClipHandle(handle, (1f - (pos.y - padPx) / plotH).coerceIn(0f, 1f))
                }
            }
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val slop = viewConfiguration.touchSlop
                var started = false
                var dragPoint = -1
                var drawing = false
                val handleAtDown = pickBarHandle(down.position)
                if (handleAtDown >= 0) {
                    // Touching a tone bar grabs its nearest clipping handle immediately, like a slider.
                    started = true
                    activeHandle = handleAtDown
                    applyHandle(handleAtDown, down.position)
                    down.consume()
                }
                fun applyPointDrag(pos: Offset) {
                    if (dragPoint < 0) return
                    val ptsNow = controller.photoAdjust.curveSet.forChannel(controller.photoAdjust.curveChannel)
                    // PhotoCraft: dragging an interior point out of the plot removes it;
                    // the curve ends are cropped on the tone bars, not deleted.
                    if (outsidePlot(pos) && dragPoint > 0 && dragPoint < ptsNow.lastIndex) {
                        controller.removeCurvePointAt(dragPoint)
                        dragPoint = -1
                        return
                    }
                    val n = toNorm(pos)
                    controller.moveCurvePoint(dragPoint, n.x, n.y)
                }
                fun beginPlotDrag(pos: Offset) {
                    if (pencilMode) {
                        controller.beginCurvePencilStroke()
                        drawing = true
                        val n = toNorm(pos)
                        controller.drawCurvePencil(n.x, n.y)
                    } else {
                        val best = pickPoint(down.position)
                        if (best >= 0) {
                            controller.selectCurvePoint(best)
                            dragPoint = best
                        } else {
                            val n = toNorm(pos)
                            controller.addCurvePoint(n.x, n.y)
                            val sel = controller.selectedCurvePoint
                            val now = controller.photoAdjust.curveSet.forChannel(controller.photoAdjust.curveChannel)
                            dragPoint = if (sel in 1 until now.lastIndex) sel else -1
                        }
                    }
                }
                while (true) {
                    val ev = awaitPointerEvent()
                    val change = ev.changes.firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (!started) {
                            if (pencilMode) {
                                controller.beginCurvePencilStroke()
                                val n = toNorm(down.position)
                                controller.drawCurvePencil(n.x, n.y)
                                controller.endCurvePencilStroke()
                            } else {
                                val best = pickPoint(down.position)
                                if (best >= 0) controller.selectCurvePoint(best)
                                else {
                                    val n = toNorm(down.position)
                                    controller.addCurvePoint(n.x, n.y)
                                }
                            }
                        } else if (drawing) {
                            controller.endCurvePencilStroke()
                        }
                        activeHandle = -1
                        break
                    }
                    if (!started) {
                        if ((change.position - down.position).getDistance() > slop) {
                            started = true
                            beginPlotDrag(down.position)
                            if (pencilMode) {
                                val n = toNorm(change.position)
                                controller.drawCurvePencil(n.x, n.y)
                            } else {
                                applyPointDrag(change.position)
                            }
                            change.consume()
                        }
                    } else if (handleAtDown >= 0) {
                        applyHandle(handleAtDown, change.position)
                        change.consume()
                    } else if (drawing) {
                        val n = toNorm(change.position)
                        controller.drawCurvePencil(n.x, n.y)
                        change.consume()
                    } else {
                        applyPointDrag(change.position)
                        change.consume()
                    }
                }
                activeHandle = -1
            }
        },
    ) {
        val pad = 11.dp.toPx()
        val bar = 9.dp.toPx()
        val gap = 4.dp.toPx()
        val plotW = (size.width - pad * 2f - bar - gap).coerceAtLeast(1f)
        val plotH = (size.height - pad * 2f - bar - gap).coerceAtLeast(1f)
        val underTop = pad + plotH + gap
        val rightLeft = pad + plotW + gap
        val first = points.firstOrNull() ?: CurvePoint(0f, 0f)
        val last = points.lastOrNull() ?: CurvePoint(1f, 1f)
        val inA = first.x.coerceIn(0f, 1f)
        val inB = last.x.coerceIn(0f, 1f)
        val outA = first.y.coerceIn(0f, 1f)
        val outB = last.y.coerceIn(0f, 1f)
        val inLo = minOf(inA, inB); val inHi = maxOf(inA, inB)
        val outLo = minOf(outA, outB); val outHi = maxOf(outA, outB)

        // PhotoCraft tone bars: input tones under the plot, output tones beside it. The dimmed
        // track is the full 0..1 range; the bright segment between the handles is the active,
        // unclipped range.
        drawRect(
            brush = Brush.horizontalGradient(
                listOf(Color.White.copy(alpha = 0.10f), accent.copy(alpha = 0.20f), Color.White.copy(alpha = 0.10f)),
                startX = pad, endX = pad + plotW,
            ),
            topLeft = Offset(pad, underTop),
            size = Size(plotW, bar),
        )
        val activeL = pad + inLo * plotW
        val activeR = pad + inHi * plotW
        if (activeR - activeL >= 1f) {
            drawRect(
                brush = Brush.horizontalGradient(
                    listOf(Color.Black, accent, Color.White), startX = activeL, endX = activeR,
                ),
                topLeft = Offset(activeL, underTop),
                size = Size(activeR - activeL, bar),
            )
        }
        drawRect(
            brush = Brush.verticalGradient(
                listOf(Color.White.copy(alpha = 0.10f), accent.copy(alpha = 0.20f), Color.White.copy(alpha = 0.10f)),
                startY = pad, endY = pad + plotH,
            ),
            topLeft = Offset(rightLeft, pad),
            size = Size(bar, plotH),
        )
        val activeTop = pad + (1f - outHi) * plotH
        val activeBottom = pad + (1f - outLo) * plotH
        if (activeBottom - activeTop >= 1f) {
            drawRect(
                brush = Brush.verticalGradient(
                    listOf(Color.White, accent, Color.Black), startY = activeTop, endY = activeBottom,
                ),
                topLeft = Offset(rightLeft, activeTop),
                size = Size(bar, activeBottom - activeTop),
            )
        }

        // Channel histogram behind the curve (square-root scaled so shadow detail stays visible).
        val maxCount = histogram.maxOrNull() ?: 0
        if (maxCount > 0) {
            val n = histogram.size
            val bw = plotW / n
            val barGap = if (n > 128) 0f else 1.dp.toPx()
            for (i in 0 until n) {
                val frac = sqrt(histogram[i].toFloat() / maxCount.toFloat())
                val bh = frac * plotH * 0.92f
                if (bh >= 1f) {
                    drawRect(
                        color = accent.copy(alpha = 0.20f),
                        topLeft = Offset(pad + i * bw, pad + plotH - bh),
                        size = Size((bw - barGap).coerceAtLeast(1f), bh),
                    )
                }
            }
        }
        // Grid + diagonal identity reference.
        val grid = Color(0x1FFFFFFF)
        val hair = 1.dp.toPx()
        for (i in 1..3) {
            val gx = pad + plotW * i / 4f
            val gy = pad + plotH * i / 4f
            drawLine(grid, Offset(gx, pad), Offset(gx, pad + plotH), hair)
            drawLine(grid, Offset(pad, gy), Offset(pad + plotW, gy), hair)
        }
        drawLine(
            Color(0x40FFFFFF), Offset(pad, pad + plotH), Offset(pad + plotW, pad), hair,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)),
        )
        // Other channels' active curves, so multi-channel edits stay visible together.
        for ((otherPts, otherColor) in overlays) {
            val s = curveSamples(otherPts, 256)
            if (s.isEmpty()) continue
            val op = Path()
            for (i in s.indices) {
                val x = pad + i.toFloat() / (s.size - 1).coerceAtLeast(1) * plotW
                val y = pad + (1f - s[i].coerceIn(0f, 1f)) * plotH
                if (i == 0) op.moveTo(x, y) else op.lineTo(x, y)
            }
            drawPath(op, otherColor.copy(alpha = 0.55f), style = Stroke(width = 1.2.dp.toPx()))
        }
        // Active curve: control-point spline (already flat outside the clipped input range), or the
        // freehand pencil ramp drawn inside the clipping range held by the end points.
        if (pencilMode && pencilMap.size >= 2) {
            val path = Path()
            val inSpan = inB - inA
            val outSpan = outB - outA
            val lastMap = (pencilMap.size - 1).coerceAtLeast(1)
            val samples = 256
            for (k in 0..samples) {
                val x = k.toFloat() / samples
                val t = if (abs(inSpan) > 1e-5f) ((x - inA) / inSpan).coerceIn(0f, 1f) else 0f
                val pos = t * lastMap
                val mi = pos.toInt().coerceIn(0, lastMap - 1)
                val mf = pos - mi
                val m = (pencilMap[mi] * (1f - mf) + pencilMap[mi + 1] * mf).coerceIn(0f, 1f)
                val y = if (abs(inSpan) > 1e-5f) (outA + m * outSpan).coerceIn(0f, 1f) else outA
                val sx = pad + x * plotW
                val sy = pad + (1f - y) * plotH
                if (k == 0) path.moveTo(sx, sy) else path.lineTo(sx, sy)
            }
            drawPath(path, accent, style = Stroke(width = 2.dp.toPx()))
        } else {
            val samples = curveSamples(points, 256)
            if (samples.isNotEmpty()) {
                val path = Path()
                for (i in samples.indices) {
                    val x = pad + i.toFloat() / (samples.size - 1).coerceAtLeast(1) * plotW
                    val y = pad + (1f - samples[i].coerceIn(0f, 1f)) * plotH
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                drawPath(path, accent, style = Stroke(width = 2.dp.toPx()))
            }
        }
        // Interior control points (smooth circles / corner squares). The two end points are
        // represented by the four clipping handles on the tone bars instead of plot knobs.
        if (!pencilMode) {
            val sel = controller.selectedCurvePoint
            for (i in 1 until points.lastIndex) {
                val x = pad + points[i].x.coerceIn(0f, 1f) * plotW
                val y = pad + (1f - points[i].y.coerceIn(0f, 1f)) * plotH
                val selected = i == sel
                val outer = (if (selected) 7f else 5f).dp.toPx()
                val inner = (if (selected) 3f else 2.5f).dp.toPx()
                val center = Offset(x, y)
                if (selected) {
                    drawCircle(color = accent.copy(alpha = 0.25f), radius = outer + 4.dp.toPx(), center = center)
                }
                if (points[i].corner) {
                    drawRect(color = if (selected) accent else Color.White, topLeft = Offset(x - outer, y - outer), size = Size(outer * 2f, outer * 2f))
                    drawRect(color = if (selected) Color.Black else accent, topLeft = Offset(x - inner, y - inner), size = Size(inner * 2f, inner * 2f))
                } else {
                    drawCircle(color = if (selected) accent else Color.White, radius = outer, center = center)
                    drawCircle(color = if (selected) Color.Black else accent, radius = inner, center = center)
                }
            }
        }
        // Four clipping handles sitting on the two tone bars: input black/white on the bottom
        // bar and output black/white on the right bar.
        val handleR = 5.5.dp.toPx()
        val centers = arrayOf(
            Offset(pad + inA * plotW, underTop + bar / 2f),
            Offset(pad + inB * plotW, underTop + bar / 2f),
            Offset(rightLeft + bar / 2f, pad + (1f - outA) * plotH),
            Offset(rightLeft + bar / 2f, pad + (1f - outB) * plotH),
        )
        for (h in 0..3) {
            val c = centers[h]
            val selected = activeHandle == h
            if (selected) {
                drawCircle(accent.copy(alpha = 0.32f), radius = handleR + 4.5.dp.toPx(), center = c)
            }
            drawCircle(Color(0x88000000), radius = handleR + 1.2.dp.toPx(), center = c)
            drawCircle(Color.White, radius = handleR, center = c)
            drawCircle(accent, radius = handleR * 0.46f, center = c)
        }
    }
}

@Composable
private fun ExposureEditor(controller: ImageEditorController, e: ExposureParams) {
    LabelledSlider(R.string.imageEditor_photo_exposure_exposure, e.exposure, -3f..3f, { signed(it * 1f).let { s -> if (abs(it) < 0.05f) "0.00" else String.format(java.util.Locale.US, "%+.2f", it) } + " EV" }) { v ->
        controller.updatePhotoAdjust { it.copy(exposure = it.exposure.copy(exposure = v)) }
    }
    LabelledSlider(R.string.imageEditor_photo_exposure_offset, e.offset, -0.5f..0.5f, { twoDecimals(it) }) { v ->
        controller.updatePhotoAdjust { it.copy(exposure = it.exposure.copy(offset = v)) }
    }
    LabelledSlider(R.string.imageEditor_photo_exposure_gamma, e.gamma, 0.1f..3f, { twoDecimals(it) }) { v ->
        controller.updatePhotoAdjust { it.copy(exposure = it.exposure.copy(gamma = v)) }
    }
}

@Composable
private fun VibranceEditor(controller: ImageEditorController, v: VibranceParams) {
    LabelledSlider(R.string.imageEditor_photo_vibrance_vibrance, v.vibrance, -100f..100f, { signed(it) }) { value ->
        controller.updatePhotoAdjust { it.copy(vibrance = it.vibrance.copy(vibrance = value.roundToInt().toFloat())) }
    }
    LabelledSlider(R.string.imageEditor_photo_vibrance_saturation, v.saturation, -100f..100f, { signed(it) }) { value ->
        controller.updatePhotoAdjust { it.copy(vibrance = it.vibrance.copy(saturation = value.roundToInt().toFloat())) }
    }
    LabelledSlider(R.string.imageEditor_photo_vibrance_temperature, v.temperature, -100f..100f, { signed(it) }) { value ->
        controller.updatePhotoAdjust { it.copy(vibrance = it.vibrance.copy(temperature = value.roundToInt().toFloat())) }
    }
    LabelledSlider(R.string.imageEditor_photo_vibrance_tint, v.tint, -100f..100f, { signed(it) }) { value ->
        controller.updatePhotoAdjust { it.copy(vibrance = it.vibrance.copy(tint = value.roundToInt().toFloat())) }
    }
}

@Composable
private fun HueSaturationEditor(controller: ImageEditorController, h: HueSaturationParams) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_hueSat_colorize),
            selected = h.colorize,
            onClick = {
                controller.updatePhotoAdjust { cur ->
                    val hs = cur.hueSat
                    val next = if (!hs.colorize && hs.hue == 0f && hs.saturation == 0f && hs.lightness == 0f)
                        hs.copy(colorize = true, hue = 30f, saturation = 25f, lightness = 0f, activeRange = 0)
                    else hs.copy(colorize = !hs.colorize, activeRange = 0)
                    cur.copy(hueSat = next)
                }
            },
        )
        if (!h.colorize) {
            for (i in 0..6) {
                ChoiceChip(
                    text = stringResource(hueRangeLabel(i)),
                    selected = h.activeRange == i,
                    onClick = {
                        controller.updatePhotoAdjust { cur ->
                            cur.copy(hueSat = cur.hueSat.copy(activeRange = i))
                        }
                    },
                )
            }
        }
    }
    if (h.colorize) {
        LabelledSlider(R.string.imageEditor_photo_hueSat_hue, h.hue, 0f..360f, { "${it.roundToInt()}°" }) { v ->
            controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(hue = v.roundToInt().toFloat())) }
        }
        LabelledSlider(R.string.imageEditor_photo_hueSat_saturation, h.saturation, 0f..100f) { v ->
            controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(saturation = v.roundToInt().toFloat())) }
        }
        LabelledSlider(R.string.imageEditor_photo_hueSat_lightness, h.lightness, -100f..100f, { signed(it) }) { v ->
            controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(lightness = v.roundToInt().toFloat())) }
        }
        Text(
            stringResource(R.string.imageEditor_photo_hueSat_colorizeHint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp),
        )
    } else {
        val rangeIndex = h.activeRange.coerceIn(0, 6)
        val range = if (rangeIndex >= 1) h.ranges.getOrNull(rangeIndex - 1) else null
        if (range == null) {
            LabelledSlider(R.string.imageEditor_photo_hueSat_hue, h.hue, -180f..180f, { "${signed(it)}°" }) { v ->
                controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(hue = v.roundToInt().toFloat())) }
            }
            LabelledSlider(R.string.imageEditor_photo_hueSat_saturation, h.saturation, -100f..100f, { signed(it) }) { v ->
                controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(saturation = v.roundToInt().toFloat())) }
            }
            LabelledSlider(R.string.imageEditor_photo_hueSat_lightness, h.lightness, -100f..100f, { signed(it) }) { v ->
                controller.updatePhotoAdjust { it.copy(hueSat = it.hueSat.copy(lightness = v.roundToInt().toFloat())) }
            }
        } else {
            LabelledSlider(R.string.imageEditor_photo_hueSat_hue, range.hue, -180f..180f, { "${signed(it)}°" }) { v ->
                controller.updatePhotoAdjust { cur ->
                    cur.copy(hueSat = cur.hueSat.withRange(rangeIndex - 1) { it.copy(hue = v.roundToInt().toFloat()) })
                }
            }
            LabelledSlider(R.string.imageEditor_photo_hueSat_saturation, range.saturation, -100f..100f, { signed(it) }) { v ->
                controller.updatePhotoAdjust { cur ->
                    cur.copy(hueSat = cur.hueSat.withRange(rangeIndex - 1) { it.copy(saturation = v.roundToInt().toFloat()) })
                }
            }
            LabelledSlider(R.string.imageEditor_photo_hueSat_lightness, range.lightness, -100f..100f, { signed(it) }) { v ->
                controller.updatePhotoAdjust { cur ->
                    cur.copy(hueSat = cur.hueSat.withRange(rangeIndex - 1) { it.copy(lightness = v.roundToInt().toFloat()) })
                }
            }
            Text(
                stringResource(R.string.imageEditor_photo_hueSat_bounds),
                style = ConcatType.label, color = ConcatColors.fgMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            for (bi in 0..3) {
                val current = if (range.bounds.size >= 4) range.bounds[bi] else HueRangeParams.neutral(rangeIndex - 1).bounds[bi]
                LabelledSlider(
                    label = hueBoundLabel(bi),
                    value = current,
                    range = -180f..360f,
                    describe = { "${it.roundToInt()}°" },
                ) { v ->
                    controller.updatePhotoAdjust { cur ->
                        cur.copy(
                            hueSat = cur.hueSat.withRange(rangeIndex - 1) { r ->
                                r.copy(bounds = updateHueBounds(r.bounds, bi, v))
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun hueRangeLabel(index: Int): Int = when (index) {
    0 -> R.string.imageEditor_photo_hueSat_master
    1 -> R.string.imageEditor_photo_hueSat_reds
    2 -> R.string.imageEditor_photo_hueSat_yellows
    3 -> R.string.imageEditor_photo_hueSat_greens
    4 -> R.string.imageEditor_photo_hueSat_cyans
    5 -> R.string.imageEditor_photo_hueSat_blues
    else -> R.string.imageEditor_photo_hueSat_magentas
}

private fun hueBoundLabel(index: Int): Int = when (index) {
    0 -> R.string.imageEditor_photo_hueSat_boundFalloffLow
    1 -> R.string.imageEditor_photo_hueSat_boundCoreLow
    2 -> R.string.imageEditor_photo_hueSat_boundCoreHigh
    else -> R.string.imageEditor_photo_hueSat_boundFalloffHigh
}

private fun updateHueBounds(bounds: List<Float>, index: Int, value: Float): List<Float> {
    val b = if (bounds.size >= 4) bounds.toMutableList() else HueRangeParams.neutral(0).bounds.toMutableList()
    val v = value.coerceIn(-180f, 360f)
    when (index) {
        0 -> b[0] = v.coerceIn(-180f, (b[1] - 1f).coerceAtLeast(-179f))
        1 -> b[1] = v.coerceIn(b[0] + 1f, (b[2] - 1f).coerceAtLeast(b[0] + 2f))
        2 -> b[2] = v.coerceIn(b[1] + 1f, (b[3] - 1f).coerceAtLeast(b[1] + 2f))
        else -> b[3] = v.coerceIn(b[2] + 1f, 360f)
    }
    return b
}

@Composable
private fun ColorBalanceEditor(controller: ImageEditorController, cb: ColorBalanceParams) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val toneLabels = listOf(R.string.imageEditor_photo_colorBalance_shadows, R.string.imageEditor_photo_colorBalance_midtones, R.string.imageEditor_photo_colorBalance_highlights)
        for (i in 0..2) {
            ChoiceChip(
                text = stringResource(toneLabels[i]),
                selected = cb.activeTone == i,
                onClick = { controller.updatePhotoAdjust { it.copy(colorBalance = it.colorBalance.copy(activeTone = i)) } },
            )
        }
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_colorBalance_preserve),
            selected = cb.preserveLuminosity,
            onClick = { controller.updatePhotoAdjust { it.copy(colorBalance = it.colorBalance.copy(preserveLuminosity = !it.colorBalance.preserveLuminosity)) } },
        )
    }
    val tone = cb.activeTone
    val vals = cb.tone(tone)
    val labels = listOf(R.string.imageEditor_photo_colorBalance_cyanRed, R.string.imageEditor_photo_colorBalance_magentaGreen, R.string.imageEditor_photo_colorBalance_yellowBlue)
    for (i in 0..2) {
        LabelledSlider(labels[i], vals[i], -100f..100f, { signed(it) }) { v ->
            controller.updatePhotoAdjust { cur ->
                val arr = cur.colorBalance.tone(tone).toMutableList()
                arr[i] = v.roundToInt().toFloat()
                cur.copy(colorBalance = cur.colorBalance.withTone(tone, arr))
            }
        }
    }
}

@Composable
private fun BlackWhiteEditor(controller: ImageEditorController, p: PhotoAdjustParams) {
    val labels = listOf(
        R.string.imageEditor_photo_bw_reds, R.string.imageEditor_photo_bw_yellows, R.string.imageEditor_photo_bw_greens,
        R.string.imageEditor_photo_bw_cyans, R.string.imageEditor_photo_bw_blues, R.string.imageEditor_photo_bw_magentas,
    )
    for (i in 0..5) {
        LabelledSlider(labels[i], p.blackWhite[i], -50f..200f) { v ->
            controller.updatePhotoAdjust { cur ->
                val arr = cur.blackWhite.toMutableList()
                arr[i] = v.roundToInt().toFloat()
                cur.copy(blackWhite = arr)
            }
        }
    }
    ChoiceChip(
        text = stringResource(R.string.imageEditor_photo_bw_tint),
        selected = p.blackWhiteTint,
        onClick = { controller.updatePhotoAdjust { it.copy(blackWhiteTint = !it.blackWhiteTint) } },
    )
}

private fun photoFilterLabel(index: Int): Int = when (index) {
    0 -> R.string.imageEditor_photo_filter_warming85
    1 -> R.string.imageEditor_photo_filter_warming81
    2 -> R.string.imageEditor_photo_filter_cooling80
    3 -> R.string.imageEditor_photo_filter_cooling82
    4 -> R.string.imageEditor_photo_filter_red
    5 -> R.string.imageEditor_photo_filter_orange
    6 -> R.string.imageEditor_photo_filter_yellow
    7 -> R.string.imageEditor_photo_filter_green
    8 -> R.string.imageEditor_photo_filter_cyan
    9 -> R.string.imageEditor_photo_filter_blue
    else -> R.string.imageEditor_photo_filter_violet
}

@Composable
private fun PhotoFilterEditor(controller: ImageEditorController, p: PhotoAdjustParams) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in PhotoFilterColors.indices) {
            ChoiceChip(
                text = stringResource(photoFilterLabel(i)),
                selected = p.photoFilterColor == i,
                onClick = {
                    controller.updatePhotoAdjust { cur ->
                        val density = if (cur.photoFilterDensity <= 0f) 0.25f else cur.photoFilterDensity
                        cur.copy(photoFilterColor = i, photoFilterDensity = density)
                    }
                },
            )
        }
    }
    LabelledSlider(R.string.imageEditor_photo_filter_density, p.photoFilterDensity, 0f..1f, { "${(it * 100f).roundToInt()}%" }) { v ->
        controller.updatePhotoAdjust { it.copy(photoFilterDensity = v) }
    }
    ChoiceChip(
        text = stringResource(R.string.imageEditor_photo_filter_preserve),
        selected = p.photoFilterPreserve,
        onClick = { controller.updatePhotoAdjust { it.copy(photoFilterPreserve = !it.photoFilterPreserve) } },
    )
}

@Composable
private fun ChannelMixerEditor(controller: ImageEditorController, m: ChannelMixerParams) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val outLabels = listOf(R.string.imageEditor_photo_mixer_redOutput, R.string.imageEditor_photo_mixer_greenOutput, R.string.imageEditor_photo_mixer_blueOutput)
        for (r in 0..2) {
            ChoiceChip(
                text = stringResource(outLabels[r]),
                selected = m.activeRow == r,
                onClick = { controller.updatePhotoAdjust { it.copy(mixer = it.mixer.copy(activeRow = r)) } },
            )
        }
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_mixer_monochrome),
            selected = m.monochrome,
            onClick = { controller.updatePhotoAdjust { it.copy(mixer = it.mixer.copy(monochrome = !it.mixer.monochrome)) } },
        )
    }
    val row = m.activeRow.coerceIn(0, 2)
    val labels = listOf(
        R.string.imageEditor_photo_mixer_redSource, R.string.imageEditor_photo_mixer_greenSource,
        R.string.imageEditor_photo_mixer_blueSource, R.string.imageEditor_photo_mixer_constant,
    )
    for (col in 0..3) {
        val v = m.matrix[row][col]
        LabelledSlider(labels[col], v, -200f..200f, { "%d%%".format(it.roundToInt()) }) { nv ->
            controller.updatePhotoAdjust { cur ->
                cur.copy(mixer = cur.mixer.withCell(row, col, nv.roundToInt().toFloat()))
            }
        }
    }
}

@Composable
private fun ColorLookupEditor(controller: ImageEditorController, l: LookupParams, onImport: () -> Unit) {
    val labels = listOf(
        R.string.imageEditor_photo_lookup_none, R.string.imageEditor_photo_lookup_warm,
        R.string.imageEditor_photo_lookup_cool, R.string.imageEditor_photo_lookup_fade,
        R.string.imageEditor_photo_lookup_tealOrange,
    )
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in 0..4) {
            ChoiceChip(
                text = stringResource(labels[i]),
                selected = l.lookIndex == i,
                onClick = { controller.updatePhotoAdjust { it.copy(lookup = it.lookup.copy(lookIndex = i)) } },
            )
        }
        val customLabel = if (l.custom != null) l.customName ?: stringResource(R.string.imageEditor_photo_lookup_custom)
        else stringResource(R.string.imageEditor_photo_lookup_custom)
        ChoiceChip(
            text = customLabel,
            selected = l.lookIndex == 5,
            enabled = l.custom != null,
            onClick = { controller.updatePhotoAdjust { it.copy(lookup = it.lookup.copy(lookIndex = 5)) } },
        )
    }
    Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_lookup_tetrahedral),
            selected = l.tetrahedral,
            onClick = { controller.updatePhotoAdjust { it.copy(lookup = it.lookup.copy(tetrahedral = !it.lookup.tetrahedral)) } },
        )
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_lookup_dither),
            selected = l.dither,
            onClick = { controller.updatePhotoAdjust { it.copy(lookup = it.lookup.copy(dither = !it.lookup.dither)) } },
        )
        GhostButton(stringResource(R.string.imageEditor_photo_lookup_import), onImport, height = 32.dp)
    }
}

private val GradientPresetLabels = listOf(
    R.string.imageEditor_photo_gradient_blackWhite, R.string.imageEditor_photo_gradient_purpleOrange,
    R.string.imageEditor_photo_gradient_blueCyan, R.string.imageEditor_photo_gradient_sunset,
    R.string.imageEditor_photo_gradient_forest, R.string.imageEditor_photo_gradient_sepia,
)

@Composable
private fun GradientMapEditor(controller: ImageEditorController, g: GradientMapParams) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in GradientPresetLabels.indices) {
            ChoiceChip(
                text = stringResource(GradientPresetLabels[i]),
                selected = g.preset == i,
                onClick = { controller.updatePhotoAdjust { it.copy(gradient = it.gradient.copy(preset = i)) } },
            )
        }
    }
    Row(Modifier.padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_gradient_reverse),
            selected = g.reverse,
            onClick = { controller.updatePhotoAdjust { it.copy(gradient = it.gradient.copy(reverse = !it.gradient.reverse)) } },
        )
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_gradient_dither),
            selected = g.dither,
            onClick = { controller.updatePhotoAdjust { it.copy(gradient = it.gradient.copy(dither = !it.gradient.dither)) } },
        )
    }
}

private val SelectiveRangeLabels = listOf(
    R.string.imageEditor_photo_selective_range_reds, R.string.imageEditor_photo_selective_range_yellows,
    R.string.imageEditor_photo_selective_range_greens, R.string.imageEditor_photo_selective_range_cyans,
    R.string.imageEditor_photo_selective_range_blues, R.string.imageEditor_photo_selective_range_magentas,
    R.string.imageEditor_photo_selective_range_whites, R.string.imageEditor_photo_selective_range_neutrals,
    R.string.imageEditor_photo_selective_range_blacks,
)

@Composable
private fun SelectiveColorEditor(controller: ImageEditorController, s: SelectiveColorParams) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in SelectiveRangeLabels.indices) {
            ChoiceChip(
                text = stringResource(SelectiveRangeLabels[i]),
                selected = s.activeRange == i,
                onClick = { controller.updatePhotoAdjust { it.copy(selective = it.selective.copy(activeRange = i)) } },
            )
        }
        ChoiceChip(
            text = stringResource(R.string.imageEditor_photo_selective_relative),
            selected = s.relative,
            onClick = { controller.updatePhotoAdjust { it.copy(selective = it.selective.copy(relative = !it.selective.relative)) } },
        )
    }
    val range = s.activeRange.coerceIn(0, 8)
    val inkLabels = listOf(
        R.string.imageEditor_photo_selective_cyan, R.string.imageEditor_photo_selective_magenta,
        R.string.imageEditor_photo_selective_yellow, R.string.imageEditor_photo_selective_black,
    )
    for (ink in 0..3) {
        LabelledSlider(inkLabels[ink], s.ink(range, ink), -100f..100f, { signed(it) }) { v ->
            controller.updatePhotoAdjust { cur ->
                cur.copy(selective = cur.selective.withInk(range, ink, v.roundToInt().toFloat()))
            }
        }
    }
}

private fun signed(v: Float): String {
    val i = v.roundToInt()
    return if (i > 0) "+$i" else "$i"
}

@Composable
private fun RetouchPanel(controller: ImageEditorController) {
    val p = controller.retouch
    val natural = RetouchParams(0.5f, 0.18f, 0.10f, 0f, 0f, 0.35f, true, 0.5f)
    val polished = RetouchParams(0.72f, 0.30f, 0.18f, 0.25f, 0.55f, 0.30f, true, 0.5f)
    val oneTap = RetouchParams(0.62f, 0.26f, 0.15f, 0.20f, 0.85f, 0.32f, true, 0.6f)
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState())) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = Spacing.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PanelTitle(stringResource(R.string.imageEditor_retouch_title), Modifier.padding(0.dp).weight(1f))
            GhostButton(
                stringResource(R.string.imageEditor_retouch_reset),
                { controller.recommendRetouch() },
                enabled = !controller.busy,
                height = 32.dp,
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_retouch_presetNatural),
                selected = p.smooth == natural.smooth && p.whiten == natural.whiten && p.rosy == natural.rosy && p.blemish == natural.blemish && p.oilControl == natural.oilControl && p.detail == natural.detail,
                onClick = { controller.updateRetouch(natural.copy(skinOnly = controller.retouch.skinOnly, sensitivity = controller.retouch.sensitivity)) },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_retouch_presetPolished),
                selected = p.smooth == polished.smooth && p.whiten == polished.whiten && p.rosy == polished.rosy && p.blemish == polished.blemish && p.oilControl == polished.oilControl && p.detail == polished.detail,
                onClick = { controller.updateRetouch(polished.copy(skinOnly = controller.retouch.skinOnly, sensitivity = controller.retouch.sensitivity)) },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_retouch_presetOneTap),
                selected = p.smooth == oneTap.smooth && p.whiten == oneTap.whiten && p.rosy == oneTap.rosy && p.blemish == oneTap.blemish && p.oilControl == oneTap.oilControl && p.detail == oneTap.detail,
                onClick = { controller.updateRetouch(oneTap.copy(skinOnly = controller.retouch.skinOnly, sensitivity = controller.retouch.sensitivity)) },
            )
        }
        Column(Modifier.padding(horizontal = Spacing.lg)) {
            LabelledSlider(R.string.imageEditor_retouch_smooth, p.smooth, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(smooth = v))
            }
            LabelledSlider(R.string.imageEditor_retouch_whiten, p.whiten, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(whiten = v))
            }
            LabelledSlider(R.string.imageEditor_retouch_rosy, p.rosy, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(rosy = v))
            }
            LabelledSlider(R.string.imageEditor_retouch_oil, p.oilControl, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(oilControl = v))
            }
            LabelledSlider(R.string.imageEditor_retouch_blemish, p.blemish, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(blemish = v))
            }
            LabelledSlider(R.string.imageEditor_retouch_detail, p.detail, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                controller.updateRetouch(controller.retouch.copy(detail = v))
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ChoiceChip(
                    text = stringResource(R.string.imageEditor_retouch_skinOnly),
                    selected = p.skinOnly,
                    onClick = { controller.updateRetouch(controller.retouch.copy(skinOnly = !p.skinOnly)) },
                )
            }
            if (p.skinOnly) {
                LabelledSlider(R.string.imageEditor_retouch_sensitivity, p.sensitivity, 0f..1f, { "${(it * 100).roundToInt()}%" }) { v ->
                    controller.updateRetouch(controller.retouch.copy(sensitivity = v))
                }
            }
            if (controller.selectionMask != null) {
                Text(
                    stringResource(R.string.imageEditor_retouch_selectionHint),
                    style = ConcatType.caption, color = ConcatColors.fgDim,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
            Text(
                stringResource(R.string.imageEditor_retouch_hint),
                style = ConcatType.caption, color = ConcatColors.fgDim,
                modifier = Modifier.padding(top = 2.dp),
            )
            Row(
                Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(
                    stringResource(R.string.imageEditor_retouch_clear),
                    { controller.resetRetouch() },
                    enabled = !p.isNeutral && !controller.busy,
                    height = 36.dp,
                )
                AccentButton(
                    stringResource(R.string.imageEditor_retouch_apply),
                    { controller.applyRetouch() },
                    enabled = !p.isNeutral && !controller.busy,
                    icon = ConcatIcons.Check,
                    height = 36.dp,
                )
            }
        }
    }
}

@Composable
private fun FilterPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 0.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg), verticalAlignment = Alignment.CenterVertically) {
            PanelTitle(stringResource(R.string.imageEditor_filter_title), Modifier.padding(0.dp).weight(1f))
            if (controller.filterPreset != FilterPreset.Original) {
                TextButton(onClick = { controller.selectFilter(FilterPreset.Original) }) {
                    Text(stringResource(R.string.imageEditor_filter_original), color = ConcatColors.fgMuted, style = ConcatType.label)
                }
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Spacing.lg),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (preset in FilterPreset.entries) {
                val selected = controller.filterPreset == preset
                val shape = RoundedCornerShape(14.dp)
                Box(
                    Modifier.height(32.dp).clip(shape)
                        .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
                        .border(1.dp, if (selected) ConcatColors.accent else Color.Transparent, shape)
                        .clickable(onClickLabel = stringResource(filterLabel(preset))) { controller.selectFilter(preset) }
                        .padding(horizontal = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(filterLabel(preset)), style = ConcatType.label, color = if (selected) ConcatColors.accent else ConcatColors.fg, maxLines = 1)
                }
            }
        }
        if (controller.filterPreset != FilterPreset.Original) {
            Column(Modifier.padding(horizontal = Spacing.lg, vertical = 4.dp)) {
                ValueSlider(
                    label = stringResource(R.string.imageEditor_filter_intensity),
                    value = controller.filterStrength,
                    range = 0f..1f,
                    describe = { "${(it * 100).roundToInt()}%" },
                    onChange = { controller.changeFilterStrength(it) },
                )
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg).padding(bottom = 8.dp), horizontalArrangement = Arrangement.End) {
                AccentButton(stringResource(R.string.imageEditor_filter_apply), { controller.applyFilter() }, enabled = !controller.busy && controller.filterStrength > 0f, icon = ConcatIcons.Check, height = 36.dp)
            }
        } else {
            Spacer(Modifier.height(10.dp))
            Text(
                stringResource(R.string.imageEditor_filter_hint),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(horizontal = Spacing.lg, vertical = 4.dp),
            )
        }
    }
}

private fun filterLabel(p: FilterPreset): Int = when (p) {
    FilterPreset.Original -> R.string.imageEditor_filter_original
    FilterPreset.Bw -> R.string.imageEditor_filter_bw
    FilterPreset.Invert -> R.string.imageEditor_filter_invert
    FilterPreset.Sepia -> R.string.imageEditor_filter_sepia
    FilterPreset.Vintage -> R.string.imageEditor_filter_vintage
    FilterPreset.Film -> R.string.imageEditor_filter_film
    FilterPreset.Vivid -> R.string.imageEditor_filter_vivid
    FilterPreset.Soft -> R.string.imageEditor_filter_soft
    FilterPreset.Cool -> R.string.imageEditor_filter_cool
    FilterPreset.Warm -> R.string.imageEditor_filter_warm
    FilterPreset.TealOrange -> R.string.imageEditor_filter_tealOrange
    FilterPreset.Pink -> R.string.imageEditor_filter_pink
    FilterPreset.Dreamy -> R.string.imageEditor_filter_dreamy
    FilterPreset.Dark -> R.string.imageEditor_filter_dark
    FilterPreset.HighContrast -> R.string.imageEditor_filter_highContrast
    FilterPreset.Faded -> R.string.imageEditor_filter_faded
    FilterPreset.Japanese -> R.string.imageEditor_filter_japanese
    FilterPreset.Cream -> R.string.imageEditor_filter_cream
    FilterPreset.Cyber -> R.string.imageEditor_filter_cyber
    FilterPreset.Neon -> R.string.imageEditor_filter_neon
    FilterPreset.Red -> R.string.imageEditor_filter_red
    FilterPreset.Green -> R.string.imageEditor_filter_green
    FilterPreset.Blue -> R.string.imageEditor_filter_blue
    FilterPreset.Purple -> R.string.imageEditor_filter_purple
    FilterPreset.Orange -> R.string.imageEditor_filter_orange
    FilterPreset.OldPhoto -> R.string.imageEditor_filter_oldPhoto
    FilterPreset.LightLeak -> R.string.imageEditor_filter_lightLeak
    FilterPreset.Vignette -> R.string.imageEditor_filter_vignette
    FilterPreset.Grain -> R.string.imageEditor_filter_grain
    FilterPreset.Blur -> R.string.imageEditor_filter_blur
    FilterPreset.Gaussian -> R.string.imageEditor_filter_gaussian
    FilterPreset.Mosaic -> R.string.imageEditor_filter_mosaic
    FilterPreset.Pixel -> R.string.imageEditor_filter_pixel
    FilterPreset.Sharpen -> R.string.imageEditor_filter_sharpen
    FilterPreset.Emboss -> R.string.imageEditor_filter_emboss
    FilterPreset.Sketch -> R.string.imageEditor_filter_sketch
    FilterPreset.Comic -> R.string.imageEditor_filter_comic
    FilterPreset.Posterize -> R.string.imageEditor_filter_posterize
    FilterPreset.Threshold -> R.string.imageEditor_filter_threshold
    FilterPreset.Scanline -> R.string.imageEditor_filter_scanline
    FilterPreset.Glitch -> R.string.imageEditor_filter_glitch
    FilterPreset.Bloom -> R.string.imageEditor_filter_bloom
    FilterPreset.OilPaint -> R.string.imageEditor_filter_oilPaint
    FilterPreset.Twirl -> R.string.imageEditor_filter_twirl
    FilterPreset.Bulge -> R.string.imageEditor_filter_bulge
    FilterPreset.Relight -> R.string.imageEditor_filter_relight
}

@Composable
private fun BrushPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_brush_mode), Modifier.padding(0.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (mode in BrushMode.entries) {
                ChoiceChip(stringResource(brushLabel(mode)), selected = controller.brushMode == mode, onClick = { controller.brushMode = mode })
            }
        }
        if (controller.brushMode == BrushMode.Liquify) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (lm in LiquifyMode.entries) {
                    ChoiceChip(stringResource(liquifyLabel(lm)), selected = controller.liquifyMode == lm, onClick = { controller.liquifyMode = lm })
                }
            }
        }
        if (controller.brushMode == BrushMode.Clone) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (controller.cloneSource == null) stringResource(R.string.imageEditor_brush_cloneHint)
                    else stringResource(R.string.imageEditor_brush_cloneArmed),
                    style = ConcatType.caption, color = ConcatColors.fgMuted, modifier = Modifier.weight(1f),
                )
                GhostButton(stringResource(R.string.imageEditor_brush_cloneReset), { controller.resetCloneSource() }, height = 32.dp)
            }
        }
        ValueSlider(
            label = stringResource(R.string.imageEditor_brush_size),
            value = controller.brushSize,
            range = 2f..120f,
            describe = { it.roundToInt().toString() },
            onChange = { controller.brushSize = it },
        )
        ValueSlider(
            label = stringResource(R.string.imageEditor_brush_opacity),
            value = controller.brushOpacity,
            range = 0.05f..1f,
            describe = { "${(it * 100).roundToInt()}%" },
            onChange = { controller.brushOpacity = it },
        )
        Text(stringResource(R.string.imageEditor_brush_color), style = ConcatType.label, color = ConcatColors.fgMuted, modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
        ColorSwatchRow(selected = controller.brushColor, onPick = { controller.brushColor = it })
        Text(
            stringResource(R.string.imageEditor_brush_hint),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
        )
    }
}

private fun brushLabel(mode: BrushMode): Int = when (mode) {
    BrushMode.Pen -> R.string.imageEditor_brush_pen
    BrushMode.Soft -> R.string.imageEditor_brush_soft
    BrushMode.Marker -> R.string.imageEditor_brush_marker
    BrushMode.Eraser -> R.string.imageEditor_brush_eraser
    BrushMode.Clone -> R.string.imageEditor_brush_clone
    BrushMode.Heal -> R.string.imageEditor_brush_heal
    BrushMode.Smudge -> R.string.imageEditor_brush_smudge
    BrushMode.Dodge -> R.string.imageEditor_brush_dodge
    BrushMode.Burn -> R.string.imageEditor_brush_burn
    BrushMode.Liquify -> R.string.imageEditor_brush_liquify
}

private fun liquifyLabel(m: LiquifyMode): Int = when (m) {
    LiquifyMode.Push -> R.string.imageEditor_liquify_push
    LiquifyMode.Twirl -> R.string.imageEditor_liquify_twirl
    LiquifyMode.Pinch -> R.string.imageEditor_liquify_pinch
    LiquifyMode.Bloat -> R.string.imageEditor_liquify_bloat
}

@Composable
private fun channelChipText(controller: ImageEditorController): String? {
    val rgbName = stringResource(R.string.imageEditor_channels_rgb)
    val redName = stringResource(R.string.imageEditor_channels_red)
    val greenName = stringResource(R.string.imageEditor_channels_green)
    val blueName = stringResource(R.string.imageEditor_channels_blue)
    return when {
        controller.activeChannel != ColorChannel.Rgb -> {
            val active = when (controller.activeChannel) {
                ColorChannel.Red -> redName
                ColorChannel.Green -> greenName
                ColorChannel.Blue -> blueName
                ColorChannel.Rgb -> rgbName
            }
            stringResource(R.string.imageEditor_channels_viewing, active)
        }
        controller.hiddenChannels.isNotEmpty() -> {
            val hidden = buildList {
                if (ColorChannel.Red in controller.hiddenChannels) add(redName)
                if (ColorChannel.Green in controller.hiddenChannels) add(greenName)
                if (ColorChannel.Blue in controller.hiddenChannels) add(blueName)
            }.joinToString(" / ")
            stringResource(R.string.imageEditor_channels_hidden, hidden)
        }
        else -> null
    }
}

@Composable
private fun ChannelsPanel(controller: ImageEditorController, onOpenCurves: () -> Unit) {
    LaunchedEffect(controller.revision, controller.documentSerial, controller.activeChannel, controller.hiddenChannels, controller.busy) {
        if (!controller.busy) controller.refreshChannelThumbnails()
    }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTitle(stringResource(R.string.imageEditor_channels_title), Modifier.padding(0.dp).weight(1f))
            if (controller.hiddenChannels.isNotEmpty()) {
                TextButton(onClick = { controller.showAllChannels() }) {
                    Text(stringResource(R.string.imageEditor_channels_allOn), color = ConcatColors.accent, style = ConcatType.label)
                }
            }
        }
        val eyeLabel = stringResource(R.string.imageEditor_channels_visible)
        ChannelRow(
            label = stringResource(R.string.imageEditor_channels_rgb),
            thumb = controller.compositeThumb,
            selected = controller.activeChannel == ColorChannel.Rgb,
            visible = controller.hiddenChannels.size < 3,
            eyeLabel = eyeLabel,
            onClick = { controller.selectChannel(ColorChannel.Rgb) },
            onToggle = { controller.toggleAllChannels() },
        )
        ChannelRow(
            label = stringResource(R.string.imageEditor_channels_red),
            thumb = controller.channelThumbs.getOrNull(0),
            selected = controller.activeChannel == ColorChannel.Red,
            visible = ColorChannel.Red !in controller.hiddenChannels,
            eyeLabel = eyeLabel,
            onClick = { controller.selectChannel(ColorChannel.Red) },
            onToggle = { controller.toggleChannelVisibility(ColorChannel.Red) },
        )
        ChannelRow(
            label = stringResource(R.string.imageEditor_channels_green),
            thumb = controller.channelThumbs.getOrNull(1),
            selected = controller.activeChannel == ColorChannel.Green,
            visible = ColorChannel.Green !in controller.hiddenChannels,
            eyeLabel = eyeLabel,
            onClick = { controller.selectChannel(ColorChannel.Green) },
            onToggle = { controller.toggleChannelVisibility(ColorChannel.Green) },
        )
        ChannelRow(
            label = stringResource(R.string.imageEditor_channels_blue),
            thumb = controller.channelThumbs.getOrNull(2),
            selected = controller.activeChannel == ColorChannel.Blue,
            visible = ColorChannel.Blue !in controller.hiddenChannels,
            eyeLabel = eyeLabel,
            onClick = { controller.selectChannel(ColorChannel.Blue) },
            onToggle = { controller.toggleChannelVisibility(ColorChannel.Blue) },
        )
        GhostButton(
            text = stringResource(R.string.imageEditor_channels_curveButton),
            onClick = onOpenCurves,
            enabled = !controller.busy,
            height = 32.dp,
            modifier = Modifier.padding(top = 2.dp),
        )
        Text(
            stringResource(R.string.imageEditor_channels_hint),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun ChannelRow(
    label: String,
    thumb: android.graphics.Bitmap?,
    selected: Boolean,
    visible: Boolean,
    eyeLabel: String,
    onClick: () -> Unit,
    onToggle: () -> Unit,
) {
    val shape = RoundedCornerShape(Radii.md)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp).clip(shape)
            .background(if (selected) ConcatColors.accentSoft else ConcatColors.raised)
            .border(1.dp, if (selected) ConcatColors.accent else Color.Transparent, shape)
            .clickable(onClickLabel = label, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.width(66.dp).height(42.dp).clip(RoundedCornerShape(Radii.sm)).background(ConcatColors.well),
            contentAlignment = Alignment.Center,
        ) {
            if (thumb != null && !thumb.isRecycled) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = label,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                CircularProgressIndicator(color = ConcatColors.accent, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            label,
            style = ConcatType.body,
            color = if (selected) ConcatColors.accent else ConcatColors.fg,
            maxLines = 1,
            modifier = Modifier.weight(1f),
        )
        Box(
            Modifier.size(36.dp).clip(CircleShape)
                .clickable(onClickLabel = eyeLabel, onClick = onToggle),
            contentAlignment = Alignment.Center,
        ) {
            ConcatIcon(
                if (visible) ConcatIcons.Eye else ConcatIcons.EyeOff,
                tint = if (visible) ConcatColors.fg else ConcatColors.fgDim,
                size = 20.dp,
                label = eyeLabel,
            )
        }
    }
}

private fun eraseModeLabel(mode: EraseMode): Int = when (mode) {
    EraseMode.SmartFill -> R.string.imageEditor_erase_smart
    EraseMode.Transparent -> R.string.imageEditor_erase_transparent
}

@Composable
private fun ErasePanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_erase), Modifier.padding(0.dp))
        Text(
            stringResource(R.string.imageEditor_erase_mode),
            style = ConcatType.label,
            color = ConcatColors.fgMuted,
            modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (mode in EraseMode.entries) {
                ChoiceChip(
                    stringResource(eraseModeLabel(mode)),
                    selected = controller.eraseMode == mode,
                    onClick = { controller.eraseMode = mode },
                )
            }
        }
        Text(
            stringResource(
                if (controller.eraseMode == EraseMode.SmartFill) R.string.imageEditor_erase_smartDesc
                else R.string.imageEditor_erase_transparentDesc
            ),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 2.dp),
        )
        ValueSlider(
            label = stringResource(R.string.imageEditor_erase_size),
            value = controller.eraseBrushSize,
            range = 8f..160f,
            describe = { it.roundToInt().toString() },
            onChange = { controller.eraseBrushSize = it },
        )
        Text(
            stringResource(R.string.imageEditor_erase_hint),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            GhostButton(
                stringResource(R.string.imageEditor_erase_clear),
                { controller.clearEraseMask() },
                enabled = !controller.busy && controller.hasEraseMask,
                height = 36.dp,
            )
            AccentButton(
                stringResource(R.string.imageEditor_erase_apply),
                { controller.applyErase() },
                enabled = !controller.busy && controller.hasEraseMask,
                icon = ConcatIcons.Check,
                height = 36.dp,
            )
        }
    }
}

@Composable
private fun LayersPanel(controller: ImageEditorController, onPlaceClipboard: () -> Unit = {}) {
    val selected = controller.selectedLayer
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PanelTitle(stringResource(R.string.imageEditor_layers_title), Modifier.padding(0.dp).weight(1f))
            LayerAction(ConcatIcons.Plus, stringResource(R.string.imageEditor_layers_add)) { controller.addLayer() }
            LayerAction(ConcatIcons.Copy, stringResource(R.string.imageEditor_layers_duplicate)) { controller.duplicateLayer() }
            LayerAction(ConcatIcons.Paste, stringResource(R.string.imageEditor_select_paste), enabled = controller.hasClipboard) { controller.pasteClipboard(false) }
            LayerAction(ConcatIcons.Merge, stringResource(R.string.imageEditor_layers_merge)) { controller.mergeDown() }
            LayerAction(ConcatIcons.ChevronUp, stringResource(R.string.imageEditor_layers_up)) { controller.moveLayer(true) }
            LayerAction(ConcatIcons.ChevronDown, stringResource(R.string.imageEditor_layers_down)) { controller.moveLayer(false) }
            LayerAction(ConcatIcons.Reset, stringResource(R.string.imageEditor_layers_clear)) { controller.clearLayer() }
            LayerAction(ConcatIcons.Trash, stringResource(R.string.imageEditor_layers_delete)) { controller.deleteLayer() }
        }
        if (controller.hasClipboard) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                GhostButton(stringResource(R.string.imageEditor_select_paste), { controller.pasteClipboard(false) }, enabled = !controller.busy, height = 32.dp)
                GhostButton(stringResource(R.string.imageEditor_clipboard_pasteAnywhere), onPlaceClipboard, enabled = !controller.busy, height = 32.dp)
                GhostButton(stringResource(R.string.imageEditor_select_pasteInPlace), { controller.pasteClipboard(true) }, enabled = !controller.busy, height = 32.dp)
                GhostButton(stringResource(R.string.imageEditor_select_pasteTransform), { if (controller.pasteClipboard(true)) controller.startFreeTransform() }, enabled = !controller.busy, height = 32.dp)
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (layer in controller.layers.asReversed()) {
                val isSel = layer.id == controller.selectedId
                Column(
                    Modifier.width(78.dp).clip(RoundedCornerShape(Radii.md))
                        .background(if (isSel) ConcatColors.accentSoft else ConcatColors.raised)
                        .border(1.dp, if (isSel) ConcatColors.accent else Color.Transparent, RoundedCornerShape(Radii.md))
                        .clickable { controller.selectLayer(layer.id) }
                        .padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(Radii.sm)).background(ConcatColors.well),
                        contentAlignment = Alignment.Center,
                    ) {
                        Image(
                            bitmap = layer.bitmap.asImageBitmap(),
                            contentDescription = layer.name,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Box(
                            Modifier.align(Alignment.TopEnd).padding(2.dp).size(24.dp).clip(CircleShape)
                                .background(Color(0x99000000))
                                .clickable(onClickLabel = stringResource(R.string.imageEditor_layers_visible)) { controller.toggleLayerVisibility(layer.id) },
                            contentAlignment = Alignment.Center,
                        ) {
                            ConcatIcon(if (layer.visible) ConcatIcons.Eye else ConcatIcons.EyeOff, tint = if (layer.visible) ConcatColors.fg else ConcatColors.fgDim, size = 14.dp)
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                    Text(layer.name, style = ConcatType.caption, color = if (isSel) ConcatColors.accent else ConcatColors.fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (selected != null) {
            ValueSlider(
                label = stringResource(R.string.imageEditor_layers_opacity),
                value = selected.opacity,
                range = 0f..1f,
                describe = { "${(it * 100).roundToInt()}%" },
                onChange = { controller.setLayerOpacity(it) },
            )
            Text(stringResource(R.string.imageEditor_layers_blend), style = ConcatType.label, color = ConcatColors.fgMuted)
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp, horizontal = 0.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (blend in LayerBlend.entries) {
                    ChoiceChip(stringResource(blendLabel(blend)), selected = selected.blend == blend, onClick = { controller.setLayerBlend(blend) })
                }
            }
            Text(
                stringResource(R.string.imageEditor_layers_styleTitle),
                style = ConcatType.label, color = ConcatColors.fgMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            val ls = selected.style
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChip(stringResource(R.string.imageEditor_style_stroke), ls.strokeEnabled, onClick = { controller.setLayerStyle(ls.copy(strokeEnabled = !ls.strokeEnabled)) })
                ChoiceChip(stringResource(R.string.imageEditor_style_shadow), ls.shadowEnabled, onClick = { controller.setLayerStyle(ls.copy(shadowEnabled = !ls.shadowEnabled)) })
                ChoiceChip(stringResource(R.string.imageEditor_style_glow), ls.glowEnabled, onClick = { controller.setLayerStyle(ls.copy(glowEnabled = !ls.glowEnabled)) })
            }
            if (ls.strokeEnabled) {
                ValueSlider(stringResource(R.string.imageEditor_style_strokeWidth), ls.strokeWidth.toFloat(), 1f..16f, { "${it.roundToInt()} px" }, { controller.setLayerStyle(ls.copy(strokeWidth = it.roundToInt())) })
                ColorSwatchRow(selected = ls.strokeColor, onPick = { controller.setLayerStyle(ls.copy(strokeColor = it)) })
            }
            if (ls.shadowEnabled) {
                ValueSlider(stringResource(R.string.imageEditor_style_shadowRadius), ls.shadowRadius.toFloat(), 0f..32f, { "${it.roundToInt()} px" }, { controller.setLayerStyle(ls.copy(shadowRadius = it.roundToInt())) })
                ValueSlider(stringResource(R.string.imageEditor_style_opacity), ls.shadowOpacity, 0.05f..1f, { "${(it * 100).roundToInt()}%" }, { controller.setLayerStyle(ls.copy(shadowOpacity = it)) })
                ColorSwatchRow(selected = ls.shadowColor, onPick = { controller.setLayerStyle(ls.copy(shadowColor = it)) })
            }
            if (ls.glowEnabled) {
                ValueSlider(stringResource(R.string.imageEditor_style_glowRadius), ls.glowRadius.toFloat(), 1f..40f, { "${it.roundToInt()} px" }, { controller.setLayerStyle(ls.copy(glowRadius = it.roundToInt())) })
                ValueSlider(stringResource(R.string.imageEditor_style_opacity), ls.glowOpacity, 0.05f..1f, { "${(it * 100).roundToInt()}%" }, { controller.setLayerStyle(ls.copy(glowOpacity = it)) })
                ColorSwatchRow(selected = ls.glowColor, onPick = { controller.setLayerStyle(ls.copy(glowColor = it)) })
            }
            Text(
                stringResource(R.string.imageEditor_layers_transformTitle),
                style = ConcatType.label, color = ConcatColors.fgMuted,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (op in LayerTransformOp.entries) {
                    ChoiceChip(
                        text = stringResource(layerTransformLabel(op)),
                        selected = false,
                        onClick = { controller.transformSelectedLayer(op) },
                    )
                }
            }
            Text(stringResource(R.string.imageEditor_layers_transformHint), style = ConcatType.caption, color = ConcatColors.fgDim)
            Text(stringResource(R.string.imageEditor_layers_hint), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(bottom = 8.dp))
        }
    }
}

@Composable
private fun LayerAction(icon: ImageVector, label: String, enabled: Boolean = true, onClick: () -> Unit) {
    IconAction(icon, label, onClick, enabled = enabled, size = 18.dp, box = 34.dp)
}

private fun layerTransformLabel(op: LayerTransformOp): Int = when (op) {
    LayerTransformOp.FlipHorizontal -> R.string.imageEditor_layer_op_flipH
    LayerTransformOp.FlipVertical -> R.string.imageEditor_layer_op_flipV
    LayerTransformOp.Rotate90CW -> R.string.imageEditor_layer_op_rotateCW
    LayerTransformOp.Rotate90CCW -> R.string.imageEditor_layer_op_rotateCCW
    LayerTransformOp.ScaleHalf -> R.string.imageEditor_layer_op_half
    LayerTransformOp.Scale2x -> R.string.imageEditor_layer_op_scale2x
}

private fun blendLabel(b: LayerBlend): Int = when (b) {
    LayerBlend.Normal -> R.string.imageEditor_layers_blend_normal
    LayerBlend.Multiply -> R.string.imageEditor_layers_blend_multiply
    LayerBlend.Screen -> R.string.imageEditor_layers_blend_screen
    LayerBlend.Overlay -> R.string.imageEditor_layers_blend_overlay
    LayerBlend.Darken -> R.string.imageEditor_layers_blend_darken
    LayerBlend.Lighten -> R.string.imageEditor_layers_blend_lighten
    LayerBlend.Add -> R.string.imageEditor_layers_blend_add
    LayerBlend.ColorBurn -> R.string.imageEditor_layers_blend_colorBurn
    LayerBlend.ColorDodge -> R.string.imageEditor_layers_blend_colorDodge
    LayerBlend.HardLight -> R.string.imageEditor_layers_blend_hardLight
    LayerBlend.SoftLight -> R.string.imageEditor_layers_blend_softLight
    LayerBlend.Difference -> R.string.imageEditor_layers_blend_difference
    LayerBlend.Exclusion -> R.string.imageEditor_layers_blend_exclusion
    LayerBlend.Hue -> R.string.imageEditor_layers_blend_hue
    LayerBlend.Saturation -> R.string.imageEditor_layers_blend_saturation
    LayerBlend.Color -> R.string.imageEditor_layers_blend_color
    LayerBlend.Luminosity -> R.string.imageEditor_layers_blend_luminosity
}

@Composable
private fun SelectPanel(controller: ImageEditorController, onFreeTransform: () -> Unit) {
    val hasSelection = controller.selectionMask != null
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_select), Modifier.padding(0.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_rect),
                selected = controller.selectionShape == SelectionShape.Rectangle,
                onClick = { controller.selectionShape = SelectionShape.Rectangle },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_ellipse),
                selected = controller.selectionShape == SelectionShape.Ellipse,
                onClick = { controller.selectionShape = SelectionShape.Ellipse },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_lasso),
                selected = controller.selectionShape == SelectionShape.Lasso,
                onClick = { controller.selectionShape = SelectionShape.Lasso },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_similar),
                selected = controller.selectionShape == SelectionShape.Similar,
                onClick = { controller.selectionShape = SelectionShape.Similar },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_polygon),
                selected = controller.selectionShape == SelectionShape.Polygon,
                onClick = { controller.selectionShape = SelectionShape.Polygon },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_brush),
                selected = controller.selectionShape == SelectionShape.Brush,
                onClick = { controller.selectionShape = SelectionShape.Brush },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_select_magnetic),
                selected = controller.selectionShape == SelectionShape.Magnetic,
                onClick = { controller.selectionShape = SelectionShape.Magnetic },
            )
        }
        if (controller.selectionShape == SelectionShape.Magnetic && controller.magneticPoints.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GhostButton(stringResource(R.string.imageEditor_select_finish), { controller.finishMagneticSelection() }, enabled = controller.magneticPoints.size >= 3, height = 34.dp)
                GhostButton(stringResource(R.string.imageEditor_select_cancel), { controller.cancelMagnetic() }, height = 34.dp)
            }
        }
        if (controller.selectionShape == SelectionShape.Polygon && controller.polygonPoints.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                GhostButton(stringResource(R.string.imageEditor_select_finish), { controller.finishPolygonSelection() }, enabled = controller.polygonPoints.size >= 3, height = 34.dp)
                GhostButton(stringResource(R.string.imageEditor_select_cancel), { controller.cancelPolygon() }, height = 34.dp)
            }
        }
        if (controller.selectionShape == SelectionShape.Brush) {
            ValueSlider(
                label = stringResource(R.string.imageEditor_select_brushSize),
                value = controller.selectionBrushSize,
                range = 8f..240f,
                describe = { it.roundToInt().toString() },
                onChange = { controller.selectionBrushSize = it },
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(stringResource(R.string.imageEditor_select_replace), controller.selectionCombine == SelectionCombine.Replace, onClick = { controller.selectionCombine = SelectionCombine.Replace })
            ChoiceChip(stringResource(R.string.imageEditor_select_add), controller.selectionCombine == SelectionCombine.Add, onClick = { controller.selectionCombine = SelectionCombine.Add })
            ChoiceChip(stringResource(R.string.imageEditor_select_subtract), controller.selectionCombine == SelectionCombine.Subtract, onClick = { controller.selectionCombine = SelectionCombine.Subtract })
            ChoiceChip(stringResource(R.string.imageEditor_select_intersect), controller.selectionCombine == SelectionCombine.Intersect, onClick = { controller.selectionCombine = SelectionCombine.Intersect })
        }
        if (controller.selectionShape == SelectionShape.Similar) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ChoiceChip(
                    text = stringResource(R.string.imageEditor_fill_contiguous),
                    selected = !controller.fillGlobal,
                    onClick = { controller.fillGlobal = false },
                )
                ChoiceChip(
                    text = stringResource(R.string.imageEditor_fill_global),
                    selected = controller.fillGlobal,
                    onClick = { controller.fillGlobal = true },
                )
            }
            ValueSlider(
                label = stringResource(R.string.imageEditor_fill_tolerance),
                value = controller.fillTolerance,
                range = 0f..255f,
                describe = { it.roundToInt().toString() },
                onChange = { controller.fillTolerance = it },
            )
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_select_selectAll), { controller.selectAll() }, enabled = !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_invert), { controller.invertSelection() }, enabled = !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_clear), { controller.clearSelection() }, enabled = (hasSelection || controller.selectionRect != null) && !controller.busy, height = 34.dp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_select_cut), { controller.cutSelection() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_copy), { controller.copySelection() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_copyMerged), { controller.copyMergedSelection() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_paste), { controller.pasteClipboard(false) }, enabled = controller.hasClipboard && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_pasteInPlace), { controller.pasteClipboard(true) }, enabled = controller.hasClipboard && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_pasteTransform), { if (controller.pasteClipboard(true)) onFreeTransform() }, enabled = controller.hasClipboard && !controller.busy, height = 34.dp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_select_fill), { controller.fillSelection() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_erase), { controller.eraseSelectionPixels() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_copyLayer), { controller.copySelectionToLayer() }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_crop), { controller.cropToSelection() }, enabled = hasSelection && !controller.busy, height = 34.dp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_select_grow), { controller.editSelectionMask(4, SelectionModeEdit.Grow) }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_shrink), { controller.editSelectionMask(4, SelectionModeEdit.Shrink) }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_feather), { controller.editSelectionMask(3, SelectionModeEdit.Feather) }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_border), { controller.editSelectionMask(4, SelectionModeEdit.Border) }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_smooth), { controller.editSelectionMask(3, SelectionModeEdit.Smooth) }, enabled = hasSelection && !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_subject), { controller.selectSubject() }, enabled = !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_aiSubject), { controller.selectAiSubject() }, enabled = !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_select_opaque), { controller.selectOpaque() }, enabled = !controller.busy, height = 34.dp)
        }
        Text(
            stringResource(R.string.imageEditor_hair_title),
            style = ConcatType.label, color = ConcatColors.fgMuted,
            modifier = Modifier.padding(top = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_hair_refine), { controller.refineHairSelection() }, enabled = !controller.busy, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_hair_color), { controller.recolorHair() }, enabled = !controller.busy, height = 34.dp)
        }
        LabelledSlider(
            R.string.imageEditor_hair_radius, controller.hairRefineRadius, 2f..24f,
            { "${it.roundToInt()} px" },
        ) { v -> controller.hairRefineRadius = v }
        LabelledSlider(
            R.string.imageEditor_hair_strength, controller.hairColorStrength, 0.1f..1f,
            { "${(it * 100f).roundToInt()}%" },
        ) { v -> controller.hairColorStrength = v }
        Text(
            stringResource(R.string.imageEditor_hair_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 2.dp),
        )
        if (controller.hasClipboard) {
            Text(
                stringResource(R.string.imageEditor_select_clipboard, controller.clipboardW, controller.clipboardH),
                style = ConcatType.caption, color = ConcatColors.fgMuted,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        ColorSwatchRow(selected = controller.brushColor, onPick = { controller.brushColor = it })
        Text(
            if (hasSelection) stringResource(R.string.imageEditor_select_active)
            else when (controller.selectionShape) {
                SelectionShape.Lasso -> stringResource(R.string.imageEditor_select_lassoHint)
                SelectionShape.Similar -> stringResource(R.string.imageEditor_select_similarHint)
                SelectionShape.Polygon -> stringResource(R.string.imageEditor_select_polygonHint)
                SelectionShape.Brush -> stringResource(R.string.imageEditor_select_brushHint)
                SelectionShape.Magnetic -> stringResource(R.string.imageEditor_select_magneticHint)
                else -> stringResource(R.string.imageEditor_select_hint)
            },
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun MovePanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_move), Modifier.padding(0.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_move_selection),
                selected = controller.moveSelectionOnly,
                onClick = { controller.moveSelectionOnly = true },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_move_layer),
                selected = !controller.moveSelectionOnly,
                onClick = { controller.moveSelectionOnly = false },
            )
        }
        Text(
            stringResource(R.string.imageEditor_move_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun GradientPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_gradient), Modifier.padding(0.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_gradient_linear),
                selected = !controller.gradientRadial,
                onClick = { controller.gradientRadial = false },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_gradient_radial),
                selected = controller.gradientRadial,
                onClick = { controller.gradientRadial = true },
            )
        }
        Text(stringResource(R.string.imageEditor_gradient_colorA), style = ConcatType.label, color = ConcatColors.fgMuted)
        ColorSwatchRow(selected = controller.gradientColorA, onPick = { controller.gradientColorA = it })
        Text(stringResource(R.string.imageEditor_gradient_colorB), style = ConcatType.label, color = ConcatColors.fgMuted, modifier = Modifier.padding(top = 4.dp))
        ColorSwatchRow(selected = controller.gradientColorB, onPick = { controller.gradientColorB = it })
        Text(
            stringResource(R.string.imageEditor_gradient_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun FillPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_fill), Modifier.padding(0.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_fill_contiguous),
                selected = !controller.fillGlobal,
                onClick = { controller.fillGlobal = false },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_fill_global),
                selected = controller.fillGlobal,
                onClick = { controller.fillGlobal = true },
            )
        }
        ValueSlider(
            label = stringResource(R.string.imageEditor_fill_tolerance),
            value = controller.fillTolerance,
            range = 0f..255f,
            describe = { it.roundToInt().toString() },
            onChange = { controller.fillTolerance = it },
        )
        Text(stringResource(R.string.imageEditor_text_color), style = ConcatType.label, color = ConcatColors.fgMuted)
        ColorSwatchRow(selected = controller.brushColor, onPick = { controller.brushColor = it })
        Text(
            stringResource(R.string.imageEditor_fill_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun PickerPanel(controller: ImageEditorController) {
    val c = controller.pickedColor
    val hex = String.format(java.util.Locale.US, "#%06X", c and 0xFFFFFF)
    Column(Modifier.fillMaxWidth().padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_tool_picker), Modifier.padding(0.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(44.dp).clip(RoundedCornerShape(Radii.md)).background(Color(c))
                    .border(1.dp, ConcatColors.lineStrong, RoundedCornerShape(Radii.md)),
            )
            Spacer(Modifier.width(12.dp))
            Text(hex, style = ConcatType.timecode, color = ConcatColors.accent)
        }
        Spacer(Modifier.height(6.dp))
        ColorSwatchRow(selected = controller.brushColor, onPick = { controller.brushColor = it })
        Text(
            stringResource(R.string.imageEditor_picker_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

@Composable
private fun TextPanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_text_title), Modifier.padding(0.dp))
        OutlinedTextField(
            value = controller.textValue,
            onValueChange = { controller.textValue = it },
            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
            placeholder = { Text(stringResource(R.string.imageEditor_text_placeholder)) },
            maxLines = 3,
            singleLine = false,
        )
        ValueSlider(
            label = stringResource(R.string.imageEditor_text_size),
            value = controller.textSize,
            range = 12f..160f,
            describe = { it.roundToInt().toString() },
            onChange = { controller.textSize = it },
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.imageEditor_text_color), style = ConcatType.label, color = ConcatColors.fgMuted)
            Spacer(Modifier.width(10.dp))
            ChoiceChip(stringResource(R.string.imageEditor_text_bold), selected = controller.textBold, onClick = { controller.textBold = !controller.textBold })
        }
        ColorSwatchRow(selected = controller.textColor, onPick = { controller.textColor = it })
        Text(stringResource(R.string.imageEditor_text_placeHint), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(top = 6.dp, bottom = 8.dp))
    }
}

@Composable
private fun ShapePanel(controller: ImageEditorController) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_shape_title), Modifier.padding(0.dp))
        Text(stringResource(R.string.imageEditor_shape_kind), style = ConcatType.label, color = ConcatColors.fgMuted, modifier = Modifier.padding(top = 2.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (kind in ShapeKind.entries) {
                ChoiceChip(
                    text = stringResource(shapeKindLabel(kind)),
                    selected = controller.shapeKind == kind,
                    onClick = { controller.shapeKind = kind },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChoiceChip(
                text = stringResource(R.string.imageEditor_shape_fill),
                selected = controller.shapeFilled,
                onClick = { controller.shapeFilled = true },
            )
            ChoiceChip(
                text = stringResource(R.string.imageEditor_shape_stroke),
                selected = !controller.shapeFilled,
                onClick = { controller.shapeFilled = false },
            )
        }
        val alwaysStroke = controller.shapeKind == ShapeKind.Line || controller.shapeKind == ShapeKind.Arrow
        if (!controller.shapeFilled || alwaysStroke) {
            ValueSlider(
                label = stringResource(R.string.imageEditor_shape_strokeWidth),
                value = controller.shapeStrokeWidth,
                range = 1f..80f,
                describe = { "${it.roundToInt()} px" },
                onChange = { controller.shapeStrokeWidth = it },
            )
        }
        Text(stringResource(R.string.imageEditor_shape_color), style = ConcatType.label, color = ConcatColors.fgMuted)
        ColorSwatchRow(selected = controller.shapeColor, onPick = { controller.shapeColor = it })
        Text(
            stringResource(R.string.imageEditor_shape_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
        )
    }
}

private fun shapeKindLabel(kind: ShapeKind): Int = when (kind) {
    ShapeKind.Rectangle -> R.string.imageEditor_shape_kind_rectangle
    ShapeKind.RoundRect -> R.string.imageEditor_shape_kind_roundRect
    ShapeKind.Ellipse -> R.string.imageEditor_shape_kind_ellipse
    ShapeKind.Line -> R.string.imageEditor_shape_kind_line
    ShapeKind.Arrow -> R.string.imageEditor_shape_kind_arrow
    ShapeKind.Triangle -> R.string.imageEditor_shape_kind_triangle
    ShapeKind.Diamond -> R.string.imageEditor_shape_kind_diamond
    ShapeKind.Pentagon -> R.string.imageEditor_shape_kind_pentagon
    ShapeKind.Star -> R.string.imageEditor_shape_kind_star
    ShapeKind.Heart -> R.string.imageEditor_shape_kind_heart
}

@Composable
private fun StickerPanel(controller: ImageEditorController) {
    val selected = controller.selectedStickerLayer
    val spec = controller.stickerLive ?: selected?.sticker
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_sticker_title), Modifier.padding(0.dp))
        if (spec != null) {
            Text(
                stringResource(R.string.imageEditor_sticker_selected) + " · " + stringResource(R.string.imageEditor_sticker_size) +
                    " ${spec.size.roundToInt()} · " + stringResource(R.string.imageEditor_sticker_rotation) + " ${spec.rotation.roundToInt()}°",
                style = ConcatType.label,
                color = ConcatColors.accent,
                modifier = Modifier.padding(top = 2.dp, bottom = 2.dp),
            )
            ValueSlider(
                label = stringResource(R.string.imageEditor_sticker_size),
                value = spec.size,
                range = 24f..1400f,
                describe = { it.roundToInt().toString() },
                onChange = { controller.previewStickerSize(it) },
                onDone = { controller.commitStickerLive() },
            )
            ValueSlider(
                label = stringResource(R.string.imageEditor_sticker_rotation),
                value = spec.rotation,
                range = -180f..180f,
                describe = { "${it.roundToInt()}°" },
                onChange = { controller.previewStickerRotation(it) },
                onDone = { controller.commitStickerLive() },
            )
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                for (angle in listOf(-90f, 0f, 90f, 180f)) {
                    ChoiceChip("${angle.roundToInt()}°", spec.rotation.roundToInt() == angle.roundToInt(), onClick = {
                        controller.previewStickerRotation(angle)
                        controller.commitStickerLive()
                    })
                }
                ChoiceChip(stringResource(R.string.imageEditor_sticker_flipH), spec.flipH, onClick = { controller.flipSelectedSticker(true) })
                ChoiceChip(stringResource(R.string.imageEditor_sticker_flipV), spec.flipV, onClick = { controller.flipSelectedSticker(false) })
                ChoiceChip(stringResource(R.string.imageEditor_sticker_center), false, onClick = { controller.centerSelectedSticker() })
                ChoiceChip(stringResource(R.string.imageEditor_sticker_merge), false, onClick = { controller.mergeSelectedSticker() })
                ChoiceChip(stringResource(R.string.imageEditor_sticker_delete), false, onClick = { controller.deleteLayer() })
                ChoiceChip(stringResource(R.string.imageEditor_sticker_apply), false, onClick = { controller.deselectSticker() })
            }
            Text(
                stringResource(R.string.imageEditor_sticker_gestureHint),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(top = 4.dp, bottom = 6.dp),
            )
            Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(1.dp).background(ConcatColors.line))
        }
        Text(stringResource(R.string.imageEditor_sticker_shape), style = ConcatType.label, color = ConcatColors.fgMuted, modifier = Modifier.padding(top = 4.dp))
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (shape in StickerShape.entries) {
                ChoiceChip(stringResource(shapeLabel(shape)), selected = controller.stickerEmoji == null && controller.stickerShape == shape, onClick = {
                    controller.stickerEmoji = null
                    controller.stickerShape = shape
                    if (selected != null) controller.restyleSelectedSticker(null, shape)
                })
            }
        }
        Text(stringResource(R.string.imageEditor_sticker_emoji), style = ConcatType.label, color = ConcatColors.fgMuted)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (emoji in emojiStickers) {
                val shape = RoundedCornerShape(12.dp)
                val chosen = controller.stickerEmoji == emoji
                Box(
                    Modifier.size(40.dp).clip(shape)
                        .background(if (chosen) ConcatColors.accentSoft else ConcatColors.raised)
                        .border(1.dp, if (chosen) ConcatColors.accent else Color.Transparent, shape)
                        .clickable {
                            controller.stickerEmoji = emoji
                            if (selected != null) controller.restyleSelectedSticker(emoji, null)
                        },
                    contentAlignment = Alignment.Center,
                ) { Text(emoji, fontSize = 20.sp) }
            }
        }
        ValueSlider(
            label = stringResource(R.string.imageEditor_sticker_size),
            value = controller.stickerSize,
            range = 30f..360f,
            describe = { it.roundToInt().toString() },
            onChange = { controller.stickerSize = it },
        )
        if (controller.stickerEmoji == null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.imageEditor_sticker_color), style = ConcatType.label, color = ConcatColors.fgMuted)
            }
            ColorSwatchRow(selected = controller.stickerColor, onPick = {
                controller.stickerColor = it
                if (selected != null) controller.restyleSelectedSticker(null, null, it)
            })
        }
        Text(
            stringResource(if (selected != null) R.string.imageEditor_sticker_pickHint else R.string.imageEditor_sticker_placeHint),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
            modifier = Modifier.padding(top = 6.dp, bottom = 8.dp),
        )
    }
}

private val emojiStickers = listOf("😀", "😎", "🥰", "😍", "❤️", "🔥", "🌟", "✨", "🌈", "🌸", "🦋", "🐱", "🐶", "🎉", "👍", "💯")

private fun shapeLabel(shape: StickerShape): Int = when (shape) {
    StickerShape.Rect -> R.string.imageEditor_sticker_shape_rect
    StickerShape.RoundRect -> R.string.imageEditor_sticker_shape_round
    StickerShape.Circle -> R.string.imageEditor_sticker_shape_circle
    StickerShape.Heart -> R.string.imageEditor_sticker_shape_heart
    StickerShape.Star -> R.string.imageEditor_sticker_shape_star
    StickerShape.Arrow -> R.string.imageEditor_sticker_shape_arrow
    StickerShape.Line -> R.string.imageEditor_sticker_shape_line
    StickerShape.Triangle -> R.string.imageEditor_sticker_shape_triangle
}

@Composable
private fun FreeTransformPanel(controller: ImageEditorController) {
    val ft = controller.freeTransform
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_ft_title), Modifier.padding(0.dp))
        Text(
            stringResource(R.string.imageEditor_ft_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        if (!controller.freeTransformActive) {
            AccentButton(
                stringResource(R.string.imageEditor_ft_start),
                { controller.startFreeTransform() },
                enabled = !controller.busy,
                icon = ConcatIcons.Maximize,
                height = 38.dp,
            )
            return@Column
        }
        LabelledSlider(
            R.string.imageEditor_ft_rotation, ft.rotationDeg, -180f..180f,
            { "${it.roundToInt()}°" },
        ) { v -> controller.rotateFreeTransform(v) }
        LabelledSlider(
            R.string.imageEditor_ft_scale, ft.scaleX, 0.1f..4f,
            { "${(it * 100f).roundToInt()}%" },
        ) { v -> controller.updateFreeTransform(ft.copy(scaleX = v, scaleY = v)) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 2.dp, bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_layer_op_flipH), { controller.flipFreeTransform(true) }, icon = ConcatIcons.Split, height = 36.dp)
            GhostButton(stringResource(R.string.imageEditor_layer_op_flipV), { controller.flipFreeTransform(false) }, icon = ConcatIcons.Split, height = 36.dp)
            GhostButton(stringResource(R.string.imageEditor_ft_reset), { controller.resetFreeTransform() }, icon = ConcatIcons.Reset, height = 36.dp)
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            GhostButton(stringResource(R.string.imageEditor_ft_cancel), { controller.cancelFreeTransform() }, enabled = !controller.busy, height = 36.dp)
            AccentButton(
                stringResource(R.string.imageEditor_ft_apply),
                { controller.applyFreeTransform() },
                enabled = !controller.busy,
                icon = ConcatIcons.Check,
                height = 36.dp,
            )
        }
    }
}

@Composable
private fun PuppetPanel(controller: ImageEditorController) {
    val moved = controller.puppetPins.any { it.isMoved }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_puppet_title), Modifier.padding(0.dp))
        Text(
            stringResource(R.string.imageEditor_puppet_hint),
            style = ConcatType.caption, color = ConcatColors.fgDim,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (m in PuppetMode.entries) {
                ChoiceChip(
                    text = stringResource(
                        when (m) {
                            PuppetMode.Rigid -> R.string.imageEditor_puppet_modeRigid
                            PuppetMode.Normal -> R.string.imageEditor_puppet_modeNormal
                            PuppetMode.Distort -> R.string.imageEditor_puppet_modeDistort
                        },
                    ),
                    selected = controller.puppetMode == m,
                    onClick = { controller.puppetMode = m; controller.refreshPuppetPreview() },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (d in PuppetDensity.entries) {
                ChoiceChip(
                    text = stringResource(
                        when (d) {
                            PuppetDensity.Fewer -> R.string.imageEditor_puppet_densityFewer
                            PuppetDensity.Normal -> R.string.imageEditor_puppet_densityNormal
                            PuppetDensity.More -> R.string.imageEditor_puppet_densityMore
                        },
                    ),
                    selected = controller.puppetDensity == d,
                    onClick = { controller.puppetDensity = d; controller.refreshPuppetPreview() },
                )
            }
        }
        Text(
            stringResource(R.string.imageEditor_puppet_status, controller.puppetPins.size),
            style = ConcatType.caption, color = ConcatColors.fgMuted,
            modifier = Modifier.padding(bottom = 4.dp),
        )
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        ) {
            GhostButton(
                stringResource(R.string.imageEditor_puppet_reset),
                { controller.resetPuppetPins() },
                enabled = controller.puppetPins.isNotEmpty() && !controller.busy,
                icon = ConcatIcons.Reset,
                height = 36.dp,
            )
            AccentButton(
                stringResource(R.string.imageEditor_puppet_apply),
                { controller.applyPuppetWarp() },
                enabled = moved && !controller.busy && !controller.puppetPreviewing,
                icon = ConcatIcons.Check,
                height = 36.dp,
            )
        }
    }
}

@Composable
private fun MorePanel(controller: ImageEditorController, onPick: () -> Unit, onResize: () -> Unit, onToolbox: () -> Unit = {}, onFreeTransform: () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = Spacing.lg)) {
        PanelTitle(stringResource(R.string.imageEditor_more_title), Modifier.padding(0.dp))
        Text(stringResource(R.string.imageEditor_more_desc), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(bottom = 8.dp))
        Row(
            Modifier.fillMaxWidth().padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_openToolbox), onToolbox, icon = ConcatIcons.Wand, height = 40.dp)
            GhostButton(stringResource(R.string.imageEditor_clipboard_copyImage), { controller.copyDocumentToClipboard() }, icon = ConcatIcons.Copy, height = 40.dp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_crop_rotateLeft), { controller.rotate(false) }, icon = ConcatIcons.Reset, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_crop_rotateRight), { controller.rotate(true) }, icon = ConcatIcons.Redo, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_crop_flipH), { controller.flip(true) }, icon = ConcatIcons.Split, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_crop_flipV), { controller.flip(false) }, icon = ConcatIcons.Split, height = 38.dp)
        }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GhostButton(stringResource(R.string.imageEditor_resize_title), onResize, icon = ConcatIcons.Maximize, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_changeImage), onPick, icon = ConcatIcons.Import, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_tool_freeTransform), onFreeTransform, icon = ConcatIcons.Maximize, height = 38.dp)
            GhostButton(stringResource(R.string.imageEditor_anim_title), { controller.toggleTimeline() }, icon = ConcatIcons.Film, height = 38.dp)
        }
        if (controller.timelineVisible) AnimationTimelinePanel(controller)
        // Image information card
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            Text(stringResource(R.string.imageEditor_info_title), style = ConcatType.label, color = ConcatColors.fgMuted)
            Spacer(Modifier.height(4.dp))
            InfoRow(stringResource(R.string.imageEditor_info_size), "${controller.docW} × ${controller.docH}")
            InfoRow(stringResource(R.string.imageEditor_info_layers), controller.layers.size.toString())
            InfoRow(stringResource(R.string.imageEditor_info_memory), "${max(1L, controller.layers.sumOf { it.bitmap.byteCount.toLong() } / (1024 * 1024))} MB")
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AnimationTimelinePanel(controller: ImageEditorController) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf(false) }
    LaunchedEffect(playing, controller.animationFrames.size) {
        while (playing && controller.animationFrames.isNotEmpty()) {
            delay(280)
            val next = (controller.animationFrameIndex + 1) % controller.animationFrames.size
            controller.showAnimationFrame(next)
        }
    }
    DisposableEffect(Unit) { onDispose { playing = false } }
    Column(
        Modifier.fillMaxWidth().padding(bottom = 8.dp).clip(RoundedCornerShape(Radii.md)).background(ConcatColors.raised).padding(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            GhostButton(stringResource(R.string.imageEditor_anim_capture), { controller.captureAnimationFrame() }, height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_anim_fromLayers), { controller.makeAnimationFramesFromLayers() }, height = 34.dp)
            GhostButton(
                stringResource(if (playing) R.string.imageEditor_anim_stop else R.string.imageEditor_anim_play),
                { playing = !playing }, enabled = controller.animationFrames.size >= 2, height = 34.dp,
            )
            GhostButton(stringResource(R.string.imageEditor_anim_exportApng), {
                scope.launch {
                    val bytes: ByteArray? = withContext(kotlinx.coroutines.Dispatchers.IO) { controller.animationApngBytes(280) }
                    if (bytes == null) {
                        Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                    } else {
                        val payload: ByteArray = bytes
                        try {
                            val saved = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                saveImageBytesToGallery(context, payload, ".apng", "image/apng", "CyrilPhoto_Anim")
                            }
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }, enabled = controller.animationFrames.isNotEmpty(), height = 34.dp)
            GhostButton(stringResource(R.string.imageEditor_anim_exportGif), {
                scope.launch {
                    val bytes: ByteArray? = withContext(kotlinx.coroutines.Dispatchers.IO) { controller.animationGifBytes(280) }
                    if (bytes == null) {
                        Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                    } else {
                        val payload: ByteArray = bytes
                        try {
                            val saved = withContext(kotlinx.coroutines.Dispatchers.IO) {
                                saveGifToGallery(context, payload)
                            }
                            Toast.makeText(context, context.getString(R.string.toolbox_saved, saved), Toast.LENGTH_SHORT).show()
                        } catch (_: Throwable) {
                            Toast.makeText(context, context.getString(R.string.toolbox_failed), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }, enabled = controller.animationFrames.isNotEmpty(), height = 34.dp)
        }
        if (controller.animationFrames.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(top = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                controller.animationFrames.forEachIndexed { i, frame ->
                    val sel = i == controller.animationFrameIndex
                    Column(
                        Modifier.width(66.dp).clip(RoundedCornerShape(Radii.sm))
                            .background(if (sel) ConcatColors.accentSoft else ConcatColors.well)
                            .border(1.dp, if (sel) ConcatColors.accent else Color.Transparent, RoundedCornerShape(Radii.sm))
                            .clickable { playing = false; controller.showAnimationFrame(i) }
                            .padding(4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.fillMaxWidth().height(42.dp), contentAlignment = Alignment.Center) {
                            Image(frame.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(R.string.imageEditor_anim_frameShort, i + 1), style = ConcatType.caption, color = ConcatColors.fg)
                            Spacer(Modifier.width(2.dp))
                            Box(Modifier.size(18.dp).clip(CircleShape).clickable { controller.deleteAnimationFrame(i) }, contentAlignment = Alignment.Center) {
                                ConcatIcon(ConcatIcons.Trash, tint = ConcatColors.fgDim, size = 12.dp)
                            }
                        }
                    }
                }
            }
        } else {
            Text(stringResource(R.string.imageEditor_anim_empty), style = ConcatType.caption, color = ConcatColors.fgDim, modifier = Modifier.padding(top = 6.dp))
        }
    }
}

@Composable
private fun InfoRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, style = ConcatType.body, color = ConcatColors.fgMuted, modifier = Modifier.weight(1f))
        Text(value, style = ConcatType.body, color = ConcatColors.fg)
    }
}

@Composable
private fun ColorSwatchRow(selected: Int, onPick: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (c in paletteColors) {
            val isSel = c == selected
            Box(
                Modifier.size(30.dp).clip(CircleShape)
                    .background(Color(c))
                    .border(if (isSel) 2.5.dp else 1.dp, if (isSel) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                    .clickable { onPick(c) },
            )
        }
    }
}

private val paletteColors = listOf(
    0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF8E8E93.toInt(), 0xFFFF453A.toInt(),
    0xFFFF9F0A.toInt(), 0xFFFFD60A.toInt(), 0xFFCBF53F.toInt(), 0xFF30D158.toInt(),
    0xFF32D5C8.toInt(), 0xFF64D2FF.toInt(), 0xFF0A84FF.toInt(), 0xFF5856D6.toInt(),
    0xFFAF52DE.toInt(), 0xFFFF2D55.toInt(), 0xFF8B5A2B.toInt(), 0xFFF2C9A0.toInt(),
)

@Composable
private fun ResizeDialog(initialW: Int, initialH: Int, onDismiss: () -> Unit, onConfirm: (Int, Int) -> Unit) {
    var wText by remember { mutableStateOf(initialW.toString()) }
    var hText by remember { mutableStateOf(initialH.toString()) }
    var locked by remember { mutableStateOf(true) }
    val w = wText.toIntOrNull()
    val h = hText.toIntOrNull()
    val valid = w != null && h != null && w in 1..8192 && h in 1..8192
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = ConcatColors.launchRaised,
        title = { Text(stringResource(R.string.imageEditor_resize_title), style = ConcatType.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                OutlinedTextField(
                    value = wText,
                    onValueChange = { input ->
                        wText = input.filter { it.isDigit() }.take(5)
                        if (locked) {
                            val nw = wText.toIntOrNull()
                            if (nw != null && nw > 0) {
                                val nh = (nw.toLong() * initialH / initialW).toInt().coerceAtLeast(1)
                                hText = nh.toString()
                            }
                        }
                    },
                    label = { Text(stringResource(R.string.imageEditor_resize_width)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                OutlinedTextField(
                    value = hText,
                    onValueChange = { input ->
                        hText = input.filter { it.isDigit() }.take(5)
                        if (locked) {
                            val nh = hText.toIntOrNull()
                            if (nh != null && nh > 0) {
                                val nw = (nh.toLong() * initialW / initialH).toInt().coerceAtLeast(1)
                                wText = nw.toString()
                            }
                        }
                    },
                    label = { Text(stringResource(R.string.imageEditor_resize_height)) },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                ChoiceChip(stringResource(R.string.imageEditor_resize_lock), selected = locked, onClick = { locked = !locked })
            }
        },
        confirmButton = {
            TextButton(enabled = valid, onClick = { if (w != null && h != null) onConfirm(w, h) }) {
                Text(stringResource(R.string.imageEditor_apply))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.imageEditor_cancel)) } },
    )
}