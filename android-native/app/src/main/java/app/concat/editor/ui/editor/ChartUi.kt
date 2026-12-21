// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

package app.concat.editor.ui.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.concat.editor.R
import app.concat.editor.ui.components.ChoiceChip
import app.concat.editor.ui.components.PanelLabel
import app.concat.editor.ui.components.ToolPanel
import app.concat.editor.ui.components.ValueSlider
import app.concat.editor.ui.theme.ConcatColors
import app.concat.editor.ui.theme.ConcatType
import app.concat.editor.ui.theme.Radii
import app.concat.editor.ui.theme.Spacing

/** The colours a curtain opens in: pure black first, then the rest of the usual flats. */
val CURTAIN_COLOURS = listOf(
    "#000000", "#ffffff", "#1c1c1e", "#2c2c2e", "#48484a",
    "#cbf53f", "#ff375f", "#ff9f0a", "#0a84ff", "#30d158", "#bf5af2", "#ffd60a",
)

/**
 * The chart panel: pick a kind (bars, pie, line), type the data - one
 * item a line, `名称,数值` - and how long the chart takes to draw itself.
 * The check lays it down at the playhead through [ChartFx]'s plan.
 */
@Composable
fun ChartPanel(onAdd: (ChartKind, List<ChartPoint>, Float) -> Unit, onClose: () -> Unit) {
    var kind by remember { mutableStateOf(ChartKind.Bar) }
    var text by remember { mutableStateOf("一月,12\n二月,20\n三月,15\n四月,28") }
    var seconds by remember { mutableFloatStateOf(0.9f) }
    val points = remember(text) { parseChartData(text) }
    val room = chartCapacity(kind)
    val ready = points.isNotEmpty()
    ToolPanel(
        stringResource(R.string.phoneClipLook_chart),
        onClose = onClose,
        onConfirm = {
            if (ready) {
                onAdd(kind, points, seconds)
                onClose()
            }
        },
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceChip(stringResource(R.string.phoneClipLook_chartBar), kind == ChartKind.Bar, onClick = { kind = ChartKind.Bar })
            ChoiceChip(stringResource(R.string.phoneClipLook_chartPie), kind == ChartKind.Pie, onClick = { kind = ChartKind.Pie })
            ChoiceChip(stringResource(R.string.phoneClipLook_chartLine), kind == ChartKind.Line, onClick = { kind = ChartKind.Line })
        }
        PanelLabel(stringResource(R.string.phoneClipLook_chartData))
        BasicTextField(
            value = text,
            onValueChange = { text = it },
            textStyle = ConcatType.body.copy(color = ConcatColors.fg),
            cursorBrush = SolidColor(ConcatColors.accent),
            modifier = Modifier.fillMaxWidth().heightIn(min = 92.dp),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(Radii.md)).background(ConcatColors.launchField)
                        .padding(horizontal = Spacing.md, vertical = 10.dp),
                ) {
                    if (text.isEmpty()) Text(stringResource(R.string.phoneClipLook_chartPlaceholder), style = ConcatType.body, color = ConcatColors.fgDim)
                    field()
                }
            },
        )
        val summary = if (!ready) {
            stringResource(R.string.phoneClipLook_chartBad)
        } else {
            val total = points.sumOf { it.value.coerceAtLeast(0.0) }
            stringResource(R.string.phoneClipLook_chartSummary, points.size.coerceAtMost(room), room, "%.1f".format(total)) +
                if (points.size > room) "  " + stringResource(R.string.phoneClipLook_chartCapped, points.size, room) else ""
        }
        Text(summary, style = ConcatType.caption, color = if (ready) ConcatColors.fgMuted else ConcatColors.accent)
        ValueSlider(
            stringResource(R.string.phoneClipLook_chartSeconds),
            seconds,
            0.3f..3.0f,
            { "%.1fs".format(it) },
            onChange = { seconds = it },
        )
        Text(
            stringResource(R.string.phoneClipLook_chartNote),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
        )
    }
}

/**
 * The curtain panel: a colour, and the check lays a frame-filling sheet of
 * it at the playhead - pure black for a blackout between scenes, or any of
 * the flats to fade through or wipe over.
 */
@Composable
fun CurtainPanel(onAdd: (String) -> Unit, onClose: () -> Unit) {
    var colour by remember { mutableStateOf(CURTAIN_COLOURS.first()) }
    ToolPanel(
        stringResource(R.string.phoneClipLook_curtain),
        onClose = onClose,
        onConfirm = {
            onAdd(colour)
            onClose()
        },
    ) {
        PanelLabel(stringResource(R.string.phoneClipLook_curtainNote))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (hex in CURTAIN_COLOURS) {
                val picked = hex.equals(colour, ignoreCase = true)
                Box(
                    Modifier.size(40.dp).clip(CircleShape)
                        .border(if (picked) 2.dp else 1.dp, if (picked) ConcatColors.accent else ConcatColors.lineStrong, CircleShape)
                        .padding(if (picked) 4.dp else 0.dp)
                        .clip(CircleShape)
                        .background(colourOf(hex))
                        .clickable { colour = hex },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(Spacing.xs)) {
            ChoiceChip(stringResource(R.string.phoneClipLook_curtainAdd), true, onClick = {
                onAdd(colour)
                onClose()
            })
        }
        Text(
            stringResource(R.string.phoneClipLook_curtainHint, colour),
            style = ConcatType.caption,
            color = ConcatColors.fgDim,
        )
    }
}