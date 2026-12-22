// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.concat.editor.R
import app.concat.editor.api.Clip
import app.concat.editor.api.ParamInfo
import app.concat.editor.ui.components.GhostButton
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.icons.ConcatIcons
import app.concat.editor.ui.isChineseUi
import app.concat.editor.ui.zhDescription
import app.concat.editor.ui.zhLabel
import app.concat.editor.ui.zhLabels
import app.concat.editor.ui.zhName
import app.concat.editor.ui.zhUnit
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Spacing
import kotlin.math.roundToInt
import org.json.JSONObject

/**
 * The panel of a selected effect layer — a clip on the effect track: how
 * long it runs (the tail trimmed by the difference), its frequency (the
 * package's speed/bpm knob, when it has one), its strength and every other
 * knob, each applied live through `setLink`, and a way to take it off the
 * track again.
 */
@Composable
fun EffectLayerPanel(clip: Clip, catalogue: CatalogueViewModel, editor: EditorViewModel, onClose: () -> Unit) {
    val state by catalogue.ui.collectAsStateWithLifecycle()
    val ui by editor.ui.collectAsStateWithLifecycle()
    val zh = isChineseUi()
    LaunchedEffect(Unit) { catalogue.load() }
    val link = clip.videoEffects.firstOrNull()
    val pkg = link?.let { catalogue.find(it.id) }
    // The clip's own length: a drag of its tail on the timeline moves the slider with it.
    var seconds by remember(clip.id) { mutableFloatStateOf(clip.duration.toFloat()) }
    LaunchedEffect(clip.duration) { seconds = clip.duration.toFloat() }
    val span = ui.view?.duration ?: 0.0
    val ceiling = maxOf(30f, (span + 15.0).toFloat(), clip.duration.toFloat() + 5f)
    ToolPanel(
        pkg?.zhName(zh) ?: clip.name.ifBlank { stringResource(R.string.phoneClipLook_effectPanel) },
        onClose = onClose,
        onConfirm = onClose,
    ) {
        ValueSlider(
            label = stringResource(R.string.phoneClipLook_effectDuration),
            value = seconds,
            range = 0.2f..ceiling,
            describe = { "%.1fs".format(it) },
            onChange = { seconds = it },
            onDone = { editor.setLayerDuration(clip.id, seconds.toDouble()) },
        )
        if (link == null || pkg == null) {
            if (state.loaded) PanelLabel(stringResource(R.string.phoneCatalogue_nothingToAdjust))
        } else {
            // The panel's own copy of the knobs, so a drag is not pulled back by replies still on their way.
            val values = remember(clip.id, link.id) {
                mutableStateMapOf<String, Double>().apply { putAll(link.params) }
            }
            fun send() {
                val out = JSONObject(link.raw.toString())
                val params = JSONObject()
                values.forEach { (key, value) -> params.put(key, value) }
                out.put("params", params).put("enabled", link.enabled)
                editor.setLink(clip.id, "videoEffects", 0, out)
            }
            val frequency = frequencyParam(pkg.params)
            val strength = strengthParam(pkg)
            val rest = pkg.params.filter { it.sliderable && it.key != frequency?.key && it.key != strength?.key }
            if (frequency != null) {
                PanelLabel(stringResource(R.string.phoneClipLook_effectFreq) + " · " + frequency.zhLabel(zh))
                EffectKnob(frequency, values[frequency.key] ?: frequency.default) {
                    values[frequency.key] = it
                    send()
                }
            }
            if (strength != null) {
                PanelLabel(stringResource(R.string.phoneClipLook_effectStrength))
                EffectKnob(strength, values[strength.key] ?: strength.default) {
                    values[strength.key] = it
                    send()
                }
            }
            if (rest.isNotEmpty()) {
                if (frequency != null || strength != null) PanelLabel(stringResource(R.string.phoneClipLook_effectParams))
                for (param in rest) {
                    EffectKnob(param, values[param.key] ?: param.default) {
                        values[param.key] = it
                        send()
                    }
                }
            }
            if (frequency == null && strength == null && rest.isEmpty()) {
                PanelLabel(pkg.zhDescription(zh).ifBlank { stringResource(R.string.phoneCatalogue_nothingToAdjust) })
            }
            Text(
                stringResource(R.string.phoneClipLook_effectNote),
                style = ConcatType.caption,
                color = ConcatColors.fgDim,
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
                GhostButton(
                    stringResource(R.string.phoneClipLook_effectRemove),
                    onClick = {
                        editor.removeEffectLayer(clip.id)
                        onClose()
                    },
                    icon = ConcatIcons.Trash,
                    height = 34.dp,
                )
            }
        }
    }
}

/** One knob in the effect layer's panel: a lime slider for a number, a switch for a flag, chips for a choice. */
@Composable
private fun EffectKnob(param: ParamInfo, value: Double, onChange: (Double) -> Unit) {
    val zh = isChineseUi()
    val label = param.zhLabel(zh)
    when (param.type) {
        "bool" -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = ConcatType.label, color = ConcatColors.fg, modifier = Modifier.weight(1f))
            Switch(checked = value != 0.0, onCheckedChange = { onChange(if (it) 1.0 else 0.0) })
        }
        "enum" -> Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            PanelLabel(label)
            val options = param.values.indices.toList()
            val current = param.values.indexOfFirst { it == value }.coerceAtLeast(0)
            val choices = param.zhLabels(zh)
            ChoiceChips(options, current, { choices.getOrNull(it) ?: param.labels.getOrNull(it) ?: param.values[it].toString() }) {
                onChange(param.values[it])
            }
        }
        else -> {
            val low = param.min.toFloat()
            val high = param.max.toFloat().coerceAtLeast(low + 1e-3f)
            val step = if (param.type == "int") param.step.coerceAtLeast(1.0) else param.step
            val steps = if (step > 0) (((high - low) / step).roundToInt() - 1).coerceIn(0, 200) else 0
            val int = param.type == "int" || step >= 1
            val unit = param.zhUnit(zh)
            ValueSlider(
                label = label,
                value = value.toFloat().coerceIn(low, high),
                range = low..high,
                describe = { if (int) "%.0f%s".format(it, unit) else "%.2f%s".format(it, unit) },
                onChange = { raw ->
                    var next = raw.toDouble()
                    if (step > 0) next = param.min + ((next - param.min) / step).roundToInt() * step
                    onChange(next.coerceIn(param.min, param.max))
                },
                steps = steps,
            )
        }
    }
}