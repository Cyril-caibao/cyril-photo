// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawWithContent
import app.concat.editor.api.ClipKind
import kotlin.math.hypot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import androidx.annotation.StringRes
import app.concat.editor.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import app.concat.editor.api.Clip
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.theme.Spacing
import org.json.JSONObject

/*
 * The clip's look beyond its placement: crop, mask and animation. Each is a
 * field of `updateClip`'s patch (`crop`, `masks`, `motion`), so every
 * change here is one undo step, sent when a slider is let go or a chip is
 * tapped. JSON `null` takes a crop or the animation off.
 */

/** A row of chips that scrolls sideways when it is wider than the panel. */
@Composable
private fun <T> Chips(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
    ) {
        for (option in options) ChoiceChip(label(option), option == selected, onClick = { onSelect(option) })
    }
}

private fun JSONObject?.number(name: String, default: Double): Double =
    this?.optDouble(name, default)?.takeIf { !it.isNaN() } ?: default

/**
 * How much is cut off each side, as fractions of the picture. Each side
 * stops short of meeting its opposite, so something is always left.
 */
@Composable
fun CropPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val crop = clip.crop
    var left by remember(clip.id) { mutableFloatStateOf(crop.number("left", 0.0).toFloat()) }
    var top by remember(clip.id) { mutableFloatStateOf(crop.number("top", 0.0).toFloat()) }
    var right by remember(clip.id) { mutableFloatStateOf(crop.number("right", 0.0).toFloat()) }
    var bottom by remember(clip.id) { mutableFloatStateOf(crop.number("bottom", 0.0).toFloat()) }
    fun send() {
        val none = left <= 0f && top <= 0f && right <= 0f && bottom <= 0f
        onApply(
            JSONObject().put(
                "crop",
                if (none) JSONObject.NULL
                else JSONObject().put("left", left.toDouble()).put("top", top.toDouble())
                    .put("right", right.toDouble()).put("bottom", bottom.toDouble()),
            ),
        )
    }
    fun percent(value: Float) = "${(value * 100).toInt()}%"
    // Each side may take what its opposite leaves, less a tenth of the picture.
    fun room(opposite: Float) = 0f..(0.9f - opposite).coerceAtLeast(0f)
    ToolPanel(
        stringResource(R.string.clipInspector_crop),
        onClose = onClose,
        onConfirm = onClose,
        actions = {
            ChoiceChip(stringResource(R.string.phoneCommon_reset), false, onClick = {
                left = 0f; top = 0f; right = 0f; bottom = 0f
                send()
            })
        },
    ) {
        ValueSlider(stringResource(R.string.common_left), left, room(right), ::percent, onChange = { left = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_right), right, room(left), ::percent, onChange = { right = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_top), top, room(bottom), ::percent, onChange = { top = it }, onDone = ::send)
        ValueSlider(stringResource(R.string.common_bottom), bottom, room(top), ::percent, onChange = { bottom = it }, onDone = ::send)
    }
}

/** The shapes a mask is drawn from, by the document's names; null is no mask. */
private val MASK_SHAPES = listOf(null, "linear", "mirror", "circle", "rectangle", "heart", "star")

@Composable
private fun shapeLabel(shape: String?): String = when (shape) {
    null -> stringResource(R.string.phoneCommon_none)
    "linear" -> stringResource(R.string.mediaPane_shapeLine)
    "mirror" -> stringResource(R.string.phoneClipLook_band)
    "rectangle" -> stringResource(R.string.phoneClipLook_box)
    "circle" -> stringResource(R.string.mask_circle)
    "heart" -> stringResource(R.string.mask_heart)
    "star" -> stringResource(R.string.mask_star)
    else -> shape.replaceFirstChar { it.uppercase() }
}

/**
 * One mask: a shape, how soft its edge is, and whether it
 * keeps the inside or the outside. A clip that already has several keeps
 * the rest; this edits the top one. Its place and size are kept as they
 * were, so a mask moved elsewhere (on the desktop) stays where it is.
 */
@Composable
fun MaskPanel(clip: Clip, onApply: (JSONObject) -> Unit, onClose: () -> Unit) {
    val first = clip.masks.firstOrNull()
    var shape by remember(clip.id) { mutableStateOf(first?.optJSONObject("source")?.optString("shape")?.ifEmpty { null }) }
    var feather by remember(clip.id) { mutableFloatStateOf(first.number("feather", 0.0).toFloat()) }
    var invert by remember(clip.id) { mutableStateOf(first?.optBoolean("invert") ?: false) }
    fun send() {
        val rest = clip.masks.drop(1)
        val masks = org.json.JSONArray()
        val chosen = shape
        if (chosen != null) {
            // A new shape is a new mask (its own size); the same shape keeps its numbers.
            val sameShape = first?.optJSONObject("source")?.optString("shape") == chosen
            val mask = if (first != null && sameShape) JSONObject(first.toString())
            else JSONObject().apply { first?.optString("id")?.takeIf { it.isNotEmpty() }?.let { put("id", it) } }
                .put("source", JSONObject().put("kind", "shape").put("shape", chosen))
            mask.put("feather", feather.toDouble()).put("invert", invert)
            masks.put(mask)
        }
        rest.forEach { masks.put(it) }
        onApply(JSONObject().put("masks", masks))
    }
    ToolPanel(stringResource(R.string.mask_title), onClose = onClose, onConfirm = onClose) {
        Chips(MASK_SHAPES, shape, { shapeLabel(it) }) {
            shape = it
            send()
        }
        if (shape != null) {
            ValueSlider(stringResource(R.string.clipInspector_feather), feather, 0f..1f, { "${(it * 100).toInt()}%" }, onChange = { feather = it }, onDone = ::send)
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                ChoiceChip(stringResource(R.string.phoneClipLook_keepInside), !invert, onClick = { invert = false; send() })
                ChoiceChip(stringResource(R.string.phoneClipLook_keepOutside), invert, onClick = { invert = true; send() })
            }
        }
    }
}

/** Which of a clip's three motions the Animation panel is showing. */
private enum class Phase(val field: String, @StringRes val title: Int) {
    Enter("in", R.string.motion_in),
    Exit("out", R.string.motion_out),
    Loop("loop", R.string.motion_loop),
}

private val ENTRANCES = listOf("fade", "slide-left", "slide-right", "slide-up", "slide-down", "zoom-in", "zoom-out", "pop", "drop", "rise", "spin", "flip", "swing", "squash")
private val LOOPS = listOf("pulse", "heartbeat", "float", "wiggle", "sway", "jitter", "spin", "flicker", "breathe")

/** One tap sets both halves of a clip's motion: how it comes on and how it goes off. */
private data class Combo(@StringRes val name: Int, val enter: String, val exit: String)

private val COMBOS = listOf(
    Combo(R.string.phoneClipLook_comboFade, "fade", "fade"),
    Combo(R.string.phoneClipLook_comboPop, "pop", "zoom-out"),
    Combo(R.string.phoneClipLook_comboSlide, "slide-left", "slide-right"),
    Combo(R.string.phoneClipLook_comboZoom, "zoom-in", "zoom-out"),
    Combo(R.string.phoneClipLook_comboSpin, "spin", "spin"),
    Combo(R.string.phoneClipLook_comboRise, "rise", "drop"),
)

@Composable
private fun moveLabel(kind: String?): String = when (kind) {
    null -> stringResource(R.string.phoneCommon_none)
    "fade" -> stringResource(R.string.motion_fade)
    "slide-left" -> stringResource(R.string.phoneClipLook_slideLeft)
    "slide-right" -> stringResource(R.string.phoneClipLook_slideRight)
    "slide-up" -> stringResource(R.string.phoneClipLook_slideUp)
    "slide-down" -> stringResource(R.string.phoneClipLook_slideDown)
    "zoom-in" -> stringResource(R.string.phoneClipLook_zoomIn)
    "zoom-out" -> stringResource(R.string.phoneClipLook_zoomOut)
    "pop" -> stringResource(R.string.motion_pop)
    "drop" -> stringResource(R.string.motion_drop)
    "rise" -> stringResource(R.string.motion_rise)
    "spin" -> stringResource(R.string.motion_spin)
    "flip" -> stringResource(R.string.motion_flip)
    "swing" -> stringResource(R.string.motion_swing)
    "squash" -> stringResource(R.string.motion_squash)
    "pulse" -> stringResource(R.string.motion_pulse)
    "heartbeat" -> stringResource(R.string.motion_heartbeat)
    "float" -> stringResource(R.string.motion_float)
    "wiggle" -> stringResource(R.string.motion_wiggle)
    "sway" -> stringResource(R.string.motion_sway)
    "jitter" -> stringResource(R.string.motion_jitter)
    "flicker" -> stringResource(R.string.motion_flicker)
    "breathe" -> stringResource(R.string.motion_breathe)
    else -> kind.replace('-', ' ').replaceFirstChar { it.uppercase() }
}

/** Where a move has a title at [s]: -1 arriving, 0 at rest, 1 gone. Mirrors the engine's curves. */
data class Pose(
    val dx: Float = 0f,
    val dy: Float = 0f,
    val scale: Float = 1f,
    val scaleX: Float = 1f,
    val scaleY: Float = 1f,
    val rotation: Float = 0f,
    val opacity: Float = 1f,
)

private fun easeOut(x: Float): Float { val p = 1f - x.coerceIn(0f, 1f); return 1f - p * p * p }
private fun easeIn(x: Float): Float { val p = x.coerceIn(0f, 1f); return p * p * p }
private fun sinusoid(x: Float): Float = 0.5f - 0.5f * cos(x * Math.PI.toFloat() * 2f)

private fun poseOf(kind: String, s: Float): Pose {
    val clamped = s.coerceIn(-1f, 1f)
    val gone = abs(clamped)
    val travel = if (clamped < 0f) -(1f - easeOut(1f - gone)) else easeIn(gone)
    return when (kind) {
        "fade" -> Pose(opacity = 1f - gone)
        "slide-left" -> Pose(dx = -travel)
        "slide-right" -> Pose(dx = travel)
        "slide-up" -> Pose(dy = -travel)
        "slide-down" -> Pose(dy = travel)
        "zoom-in" -> Pose(scale = Math.pow(2.0, (travel * 1.2f).toDouble()).toFloat(), opacity = 1f - Math.pow(gone.toDouble(), 1.5).toFloat())
        "zoom-out" -> Pose(scale = Math.pow(2.0, (-travel * 1.2f).toDouble()).toFloat(), opacity = 1f - Math.pow(gone.toDouble(), 1.5).toFloat())
        "pop" -> if (clamped < 0f) {
            val p = 1f - gone
            Pose(scale = (1f + 1.7f * (p - 0.6f) * (p - 0.6f) * (p - 0.6f) - 0.7f * (p - 0.6f) * (p - 0.6f)).coerceAtLeast(0f), opacity = (p * 5f).coerceAtMost(1f))
        } else {
            Pose(scale = 1f - (1f + 1.7f * (gone + 0.6f) * (gone + 0.6f) * (gone + 0.6f) - 0.7f * (gone + 0.6f) * (gone + 0.6f)), opacity = ((1f - gone) * 5f).coerceAtMost(1f))
        }
        "drop" -> if (clamped < 0f) Pose(dy = -(1f - easeOut(1f - gone)) * 1.15f - 0.15f * sin(gone * 9f) * (1f - gone)) else Pose(dy = gone * gone * 1.2f)
        "rise" -> Pose(dy = -travel * 0.35f, opacity = 1f - gone)
        "spin" -> Pose(rotation = travel * 360f, scale = 1f - 0.25f * gone, opacity = 1f - gone)
        "flip" -> Pose(scaleX = abs(cos(travel * Math.PI.toFloat() / 2f)).coerceAtLeast(0.02f), opacity = 1f - gone)
        "swing" -> Pose(rotation = travel * 22f)
        "squash" -> Pose(scaleX = 1f + 0.4f * gone, scaleY = 1f - 0.45f * gone)
        // Loops: the cycle, one lap at a time.
        "pulse" -> Pose(scale = 1f + 0.08f * sinusoid(clamped * 0.5f + 0.5f))
        "heartbeat" -> Pose(scale = 1f + 0.09f * (sinusoid(clamped * 0.5f + 0.5f) * 2f - 1f).coerceAtLeast(0f))
        "float" -> Pose(dy = -0.04f * sin(clamped * Math.PI.toFloat() * 2f))
        "wiggle" -> Pose(rotation = 6f * sin(clamped * Math.PI.toFloat() * 6f))
        "sway" -> Pose(dx = 0.05f * sin(clamped * Math.PI.toFloat() * 2f))
        "jitter" -> Pose(dx = 0.02f * sin(clamped * 47f), dy = 0.02f * cos(clamped * 53f))
        "flicker" -> Pose(opacity = if (sin(clamped * Math.PI.toFloat() * 8f) > 0f) 1f else 0.35f)
        "breathe" -> Pose(scale = 1f + 0.035f * sinusoid(clamped * 0.5f + 0.5f))
        else -> Pose()
    }
}

/** The sample title the previews move: one line, centre stage. */
@Composable
private fun PreviewStage(pose: Pose) {
    Box(
        Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(10.dp)).background(ConcatColors.well),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "文字动效",
            color = ConcatColors.accent,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.graphicsLayer {
                translationX = pose.dx * size.width
                translationY = pose.dy * size.height
                scaleX = pose.scale * pose.scaleX
                scaleY = pose.scale * pose.scaleY
                rotationZ = pose.rotation
                alpha = pose.opacity.coerceIn(0f, 1f)
            },
        )
    }
}

/**
 * The move as it will look: a sample title running the entrance, holding, then
 * the exit, with the same curves the engine draws the real clip by.
 */
@Composable
private fun MotionPreview(kind: String?, phase: Phase, seconds: Float) {
    val lap = (seconds.coerceIn(0.2f, 3f) + 0.9f) * 1000f
    val transition = rememberInfiniteTransition(label = "motionPreview")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(lap.toInt().coerceAtLeast(600), easing = LinearEasing)),
        label = "t",
    )
    val pose = when {
        kind == null -> Pose()
        phase == Phase.Loop -> poseOf(kind, t)
        else -> {
            val s = when {
                t < 0.35f -> t / 0.35f - 1f
                t < 0.7f -> 0f
                else -> (t - 0.7f) / 0.3f
            }
            // The exit only shows its half; the entrance only its own.
            when (phase) {
                Phase.Enter -> poseOf(kind, s)
                else -> poseOf(kind, if (t < 0.7f) 0f else (t - 0.7f) / 0.3f)
            }
        }
    }
    PreviewStage(pose)
}

/** A creative score as it will look: the entrance, a hold, then its own reverse. */
@Composable
private fun KeyMotionPreview(preset: KeyPreset, scope: KeyScope, seconds: Float) {
    val lap = (seconds.coerceIn(0.15f, 3f) * 2f + 0.6f) * 1000f
    val transition = rememberInfiniteTransition(label = "keyPreview")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(lap.toInt().coerceAtLeast(500), easing = LinearEasing)),
        label = "keyT",
    )
    // The clip in miniature: entrance, a still middle, the exit - as one lap.
    val pose = when {
        t < 0.42f -> if (scope == KeyScope.Exit) Pose() else preset.poseAt((t / 0.42f).toDouble())
        t < 0.6f -> if (scope == KeyScope.Exit) Pose() else preset.poseAt(1.0)
        t < 0.98f -> {
            val back = 1.0 - (t - 0.6f) / 0.38f
            if (scope == KeyScope.Enter) PresetRest else preset.poseAt(back)
        }
        else -> if (scope == KeyScope.Enter) PresetRest else preset.poseAt(0.0)
    }
    PreviewStage(pose)
}

/** The title at rest, which is what an entrance hands over to and an exit starts from. */
private val PresetRest = Pose()

/**
 * How the clip comes on, goes off, and moves all along (`motion`): a move
 * by name for each, and how long it takes. All three empty takes the
 * animation off.
 */
/**
 * A wipe as it will look: the sample title cut by a moving edge - a
 * straight line for the light-bar wipes, a growing circle or star for the
 * shape ones - with the bright bar riding the edge on the directional
 * wipes, and the entrance, a hold and the exit played as one lap.
 */
@Composable
private fun WipePreview(edge: WipeEdge, scope: KeyScope, seconds: Float) {
    val lap = (seconds.coerceIn(0.15f, 3f) * 2f + 0.6f) * 1000f
    val transition = rememberInfiniteTransition(label = "wipePreview")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(lap.toInt().coerceAtLeast(500), easing = LinearEasing)),
        label = "wipeT",
    )
    // How much of the title is showing right now, 0..1.
    fun easeOut(x: Float) = 1f - (1f - x.coerceIn(0f, 1f)).let { it * it * it }
    fun easeIn(x: Float) = x.coerceIn(0f, 1f).let { it * it * it }
    val shown = when {
        scope == KeyScope.Exit -> if (t < 0.6f) 1f else 1f - easeIn((t - 0.6f) / 0.38f)
        t < 0.42f -> easeOut(t / 0.42f)
        t < 0.6f -> 1f
        else -> 1f - easeIn((t - 0.6f) / 0.38f)
    }.coerceIn(0f, 1f)
    Box(
        Modifier.fillMaxWidth().height(84.dp).clip(RoundedCornerShape(10.dp)).background(ConcatColors.well),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.fillMaxSize().drawWithContent {
                val w = size.width
                val h = size.height
                val p = shown
                // Where the edge sits, 0..1 across the frame in its own direction.
                val at = when (edge) {
                    WipeEdge.Rtl, WipeEdge.Btt -> 1f - p
                    else -> p
                }
                when (edge) {
                    WipeEdge.Ltr -> clipRect(0f, 0f, w * p, h) { this@drawWithContent.drawContent() }
                    WipeEdge.Rtl -> clipRect(w * (1f - p), 0f, w, h) { this@drawWithContent.drawContent() }
                    WipeEdge.Ttb -> clipRect(0f, 0f, w, h * p) { this@drawWithContent.drawContent() }
                    WipeEdge.Btt -> clipRect(0f, h * (1f - p), w, h) { this@drawWithContent.drawContent() }
                    WipeEdge.Split -> clipRect(w * (0.5f - p * 0.5f), 0f, w * (0.5f + p * 0.5f), h) { this@drawWithContent.drawContent() }
                    else -> {
                        // Circle, star or heart: the shape opening about the middle.
                        val r = p * hypot(w, h) * 0.55f
                        val path = Path()
                        when (edge) {
                            WipeEdge.Star -> {
                                for (i in 0 until 10) {
                                    val rad = if (i % 2 == 0) r else r * 0.45f
                                    val a = (-90.0 + i * 36.0) * Math.PI / 180.0
                                    val x = w / 2f + (rad * Math.cos(a)).toFloat()
                                    val y = h / 2f + (rad * Math.sin(a)).toFloat()
                                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                                }
                                path.close()
                            }
                            WipeEdge.Heart -> {
                                path.moveTo(w / 2f, h / 2f + r * 0.7f)
                                path.cubicTo(w / 2f - r * 1.4f, h / 2f - r * 0.1f, w / 2f - r * 0.55f, h / 2f - r * 0.95f, w / 2f, h / 2f - r * 0.35f)
                                path.cubicTo(w / 2f + r * 0.55f, h / 2f - r * 0.95f, w / 2f + r * 1.4f, h / 2f - r * 0.1f, w / 2f, h / 2f + r * 0.7f)
                                path.close()
                            }
                            else -> path.addOval(androidx.compose.ui.geometry.Rect(w / 2f - r, h / 2f - r, w / 2f + r, h / 2f + r))
                        }
                        clipPath(path) { this@drawWithContent.drawContent() }
                    }
                }
                // The bar that sweeps, on the directional wipes.
                if (edge == WipeEdge.Ltr || edge == WipeEdge.Rtl || edge == WipeEdge.Ttb || edge == WipeEdge.Btt) {
                    val on = scope != KeyScope.Enter && t >= 0.6f && t < 0.98f || scope != KeyScope.Exit && t < 0.42f
                    if (on) {
                        if (edge == WipeEdge.Ltr || edge == WipeEdge.Rtl) {
                            drawRect(Color.White.copy(alpha = 0.9f), Offset(w * at - 1.5f, 0f), Size(3f, h))
                        } else {
                            drawRect(Color.White.copy(alpha = 0.9f), Offset(0f, h * at - 1.5f), Size(w, 3f))
                        }
                    }
                }
            },
        ) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.phoneClipLook_animation), color = ConcatColors.accent, fontSize = 20.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** How far a creative score reaches: the entrance, the exit, or both. */
private enum class KeyScope(@StringRes val title: Int) {
    Enter(R.string.motion_in),
    Exit(R.string.motion_out),
    Both(R.string.phoneClipLook_keyBoth),
}

@Composable
private fun scopeLabel(scope: KeyScope): String = stringResource(scope.title)

/**
 * How the clip comes on, goes off, and moves all along (`motion`): a move
 * by name for each, and how long it takes. All three empty takes the
 * animation off.
 *
 * The creative presets are the other half: scores of keyframes on the clip's
 * own numbers (`setClipKey`), which reach shapes a named move cannot - the
 * pieces snapping together, a card turning, a damped swing - and whose exit
 * is simply the same score run backwards. Applying one clears the numbers it
 * writes, then lays the entrance and/or the reversed exit, and drops the
 * named move of that half so the two do not play at once.
 */
@Composable
fun AnimationPanel(
    clip: Clip,
    onApply: (JSONObject) -> Unit,
    onApplyKeys: (KeyPreset, Boolean, Boolean, Float, JSONObject?) -> Unit,
    onClearKeys: () -> Unit,
    onApplyWipe: (WipePreset, Boolean, Boolean, Float) -> Unit = { _, _, _, _ -> },
    onShatter: (Boolean, Boolean, Float) -> Unit = { _, _, _ -> },
    onClose: () -> Unit,
) {
    var phase by remember(clip.id) { mutableStateOf(Phase.Enter) }
    val motion = clip.motion
    val kinds = remember(clip.id) {
        Phase.entries.associateWith { motion?.optJSONObject(it.field)?.optString("kind")?.ifEmpty { null } }.toMutableMap()
    }
    val seconds = remember(clip.id) {
        Phase.entries.associateWith { (motion?.optJSONObject(it.field)).number("seconds", if (it == Phase.Loop) 1.0 else 0.5).toFloat() }.toMutableMap()
    }
    var shown by remember(clip.id) { mutableStateOf(kinds[Phase.Enter]) }
    var length by remember(clip.id) { mutableFloatStateOf(seconds.getValue(Phase.Enter)) }
    var scope by remember(clip.id) { mutableStateOf(KeyScope.Both) }
    var chosen by remember(clip.id) { mutableStateOf<KeyPreset?>(null) }
    var chosenWipe by remember(clip.id) { mutableStateOf<WipePreset?>(null) }
    val keyed = clip.keys.isNotEmpty()
    // Stretch keys do nothing to a title, so the presets that lean on them
    // are only offered where they can be seen to work (pictures and shapes).
    val presetsHere = if (clip.kind == ClipKind.Text) KEY_PRESETS.filterNot { it.needsStretch } else KEY_PRESETS
    val canvas = clip.kind == ClipKind.Text || clip.kind == ClipKind.Shape || clip.kind == ClipKind.Image

    /** The motion left once [hitEnter]/[hitExit] are taken over by keys: the loop, and the other half. */
    fun motionWithout(hitEnter: Boolean, hitExit: Boolean): JSONObject? {
        val out = JSONObject()
        for (each in Phase.entries) {
            if (each == Phase.Enter && hitEnter) continue
            if (each == Phase.Exit && hitExit) continue
            val kind = kinds[each] ?: continue
            val move = JSONObject().put("kind", kind).put("seconds", seconds.getValue(each).toDouble())
            if (each == Phase.Loop) move.put("amount", motion?.optJSONObject("loop").number("amount", 1.0))
            out.put(each.field, move)
        }
        return if (out.length() == 0) null else out
    }

    fun send() {
        kinds[phase] = shown
        seconds[phase] = length
        val out = JSONObject()
        for (each in Phase.entries) {
            val kind = kinds[each] ?: continue
            val move = JSONObject().put("kind", kind).put("seconds", seconds.getValue(each).toDouble())
            if (each == Phase.Loop) move.put("amount", motion?.optJSONObject("loop").number("amount", 1.0))
            out.put(each.field, move)
        }
        onApply(JSONObject().put("motion", if (out.length() == 0) JSONObject.NULL else out))
    }

    fun applyCombo(combo: Combo) {
        kinds[Phase.Enter] = combo.enter
        kinds[Phase.Exit] = combo.exit
        seconds[Phase.Enter] = seconds.getValue(Phase.Enter).coerceAtLeast(0.3f)
        seconds[Phase.Exit] = seconds.getValue(Phase.Exit).coerceAtLeast(0.3f)
        shown = kinds[phase]
        send()
    }

    fun applyPreset(preset: KeyPreset) {
        val hitEnter = scope != KeyScope.Exit
        val hitExit = scope != KeyScope.Enter
        if (hitEnter) kinds[Phase.Enter] = null
        if (hitExit) kinds[Phase.Exit] = null
        chosen = preset
        chosenWipe = null
        onApplyKeys(preset, hitEnter, hitExit, length.coerceAtLeast(0.15f), motionWithout(hitEnter, hitExit))
    }

    /** A wipe takes over whichever halves the scope names, as its mask rides those ends of the clip. */
    fun applyWipe(preset: WipePreset) {
        val hitEnter = scope != KeyScope.Exit
        val hitExit = scope != KeyScope.Enter
        if (hitEnter) kinds[Phase.Enter] = null
        if (hitExit) kinds[Phase.Exit] = null
        chosen = null
        chosenWipe = preset
        onApplyWipe(preset, hitEnter, hitExit, length.coerceAtLeast(0.15f))
    }

    // An entrance and an exit share the clip; each may take up to half of it.
    val most = if (phase == Phase.Loop) 4f else (clip.duration / 2).coerceIn(0.1, 3.0).toFloat()
    val presets = if (phase == Phase.Loop) LOOPS else ENTRANCES
    ToolPanel(stringResource(R.string.phoneClipLook_animation), onClose = onClose, onConfirm = onClose) {
        PanelLabel(stringResource(R.string.phoneClipLook_livePreview))
        val preview = chosen
        val previewWipe = chosenWipe
        when {
            previewWipe != null -> WipePreview(previewWipe.edge, scope, length)
            preview != null -> KeyMotionPreview(preview, scope, length)
            else -> MotionPreview(shown, phase, length)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            for (each in Phase.entries) {
                ChoiceChip(stringResource(each.title) + if (kinds[each] != null) " •" else "", phase == each, onClick = {
                    phase = each
                    shown = kinds[each]
                    length = seconds.getValue(each)
                })
            }
        }
        PanelLabel(stringResource(R.string.phoneClipLook_presets))
        for (row in (listOf<String?>(null) + presets).chunked(3)) {
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.padding(vertical = 2.dp)) {
                for (kind in row) {
                    val label = if (kind == null) stringResource(R.string.phoneCommon_none) else moveLabel(kind)
                    ChoiceChip(
                        label,
                        selected = (chosen == null && chosenWipe == null && shown == kind),
                        onClick = {
                            chosen = null
                            chosenWipe = null
                            shown = kind
                            send()
                        },
                    )
                }
            }
        }
        if (phase != Phase.Loop) {
            PanelLabel(stringResource(R.string.phoneClipLook_combos))
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(Spacing.xs),
            ) {
                for (combo in COMBOS) {
                    ChoiceChip(stringResource(combo.name), selected = chosen == null && chosenWipe == null && kinds[Phase.Enter] == combo.enter && kinds[Phase.Exit] == combo.exit, onClick = {
                        chosen = null
                        chosenWipe = null
                        applyCombo(combo)
                    })
                }
            }
            PanelLabel(stringResource(R.string.phoneClipLook_creative))
            Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                for (each in KeyScope.entries) {
                    ChoiceChip(scopeLabel(each), scope == each, onClick = { scope = each })
                }
            }
            for (row in presetsHere.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.padding(vertical = 2.dp)) {
                    for (preset in row) {
                        ChoiceChip(stringResource(preset.label), chosen === preset, onClick = { applyPreset(preset) })
                    }
                }
            }
            Text(
                stringResource(R.string.phoneClipLook_keyHint),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
            PanelLabel(stringResource(R.string.phoneClipLook_wipeTitle))
            for (row in WIPE_PRESETS.chunked(3)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.padding(vertical = 2.dp)) {
                    for (wipe in row) {
                        ChoiceChip(stringResource(wipe.label), chosenWipe === wipe, onClick = { applyWipe(wipe) })
                    }
                }
            }
            Text(
                stringResource(R.string.phoneClipLook_wipeHint),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
                modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
            )
            if (canvas) {
                PanelLabel(stringResource(R.string.phoneClipLook_shatter))
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs), modifier = Modifier.padding(vertical = 2.dp)) {
                    ChoiceChip(stringResource(R.string.phoneClipLook_shatter), false, onClick = {
                        chosen = null
                        chosenWipe = null
                        onShatter(scope != KeyScope.Exit, scope != KeyScope.Enter, length.coerceAtLeast(0.15f))
                    })
                }
                Text(
                    stringResource(R.string.phoneClipLook_shatterHint),
                    style = ConcatType.caption,
                    color = ConcatColors.fgDim,
                    modifier = Modifier.padding(top = 2.dp, bottom = 4.dp),
                )
            }
            if (keyed) {
                Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
                    ChoiceChip(stringResource(R.string.phoneClipLook_keyClear), false, onClick = {
                        chosen = null
                        chosenWipe = null
                        onClearKeys()
                    })
                }
            }
        }
        if (shown != null || chosen != null || chosenWipe != null) {
            ValueSlider(
                stringResource(if (phase == Phase.Loop) R.string.phoneClipLook_oneLap else R.string.motion_length),
                length.coerceAtMost(most),
                0.1f..most,
                { "%.1fs".format(it) },
                onChange = { length = it },
                onDone = {
                    val preset = chosen
                    val wipe = chosenWipe
                    when {
                        wipe != null -> applyWipe(wipe)
                        preset != null -> applyPreset(preset)
                        else -> send()
                    }
                },
            )
        }
    }
}
