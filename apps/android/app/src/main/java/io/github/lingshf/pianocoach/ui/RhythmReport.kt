package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import pianocoach.practice.BeatMark
import pianocoach.practice.RhythmMeasure
import pianocoach.practice.TempoGrade
import pianocoach.practice.TempoReport
import kotlin.math.ceil

/**
 * The rhythm report (ux.md "Rhythm practice"): the timing line, then one row of beats per measure, each mark above
 * the line when early, below when late, on it when on time and hollow when missed. Holding a mark shows its offset.
 */
@Composable
fun RhythmReportBody(
    report: TempoReport,
    rows: List<RhythmMeasure>,
) {
    var detail by remember(report) { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val t = report.timing
        Text(
            "On time ${t.onTime} · early ${t.early} · late ${t.late} · missed ${t.missed}",
            modifier = Modifier.testTag("timingCounts"),
        )
        Text(
            "Mean offset ${"%+.0f".format(t.meanOffsetMs)} ms · mean |offset| ${"%.0f".format(t.meanAbsOffsetMs)} ms",
            modifier = Modifier.testTag("timingMeans"),
        )
        Text("Extra taps ${report.wrongNoteCount}", modifier = Modifier.testTag("extraTaps"))
        HorizontalDivider()
        Text(
            detail ?: "Touch and hold a beat for its offset",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("beatDetail"),
        )
        val span = maxOf(4.0, ceil(rows.flatMap { it.marks }.maxOfOrNull { it.beat } ?: 0.0))
        rows.forEachIndexed { i, row -> RhythmRow(i, row, span) { detail = it } }
    }
}

/** "m. 2 b. 3: early (-150 ms)": one mark's detail. */
fun beatLabel(
    measure: Int,
    mark: BeatMark,
): String {
    val grade =
        when (mark.grade) {
            TempoGrade.ON_TIME -> "on time"
            TempoGrade.EARLY -> "early"
            TempoGrade.LATE -> "late"
            TempoGrade.MISSED -> "missed"
        }
    return "m. $measure b. ${beatText(mark.beat)}: $grade" + (mark.offsetMs?.let { " (${"%+.0f".format(it)} ms)" } ?: "")
}

@Composable
private fun RhythmRow(
    index: Int,
    row: RhythmMeasure,
    span: Double,
    onDetail: (String) -> Unit,
) {
    val line = MaterialTheme.colorScheme.outline
    Row(Modifier.fillMaxWidth().height(44.dp).testTag("rhythmRow:$index"), verticalAlignment = Alignment.CenterVertically) {
        Text("m. ${row.measure}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(52.dp))
        BoxWithConstraints(Modifier.weight(1f).height(44.dp)) {
            val mark = 12.dp
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(line),
            )
            row.marks.forEach { m ->
                val label = beatLabel(row.measure, m)
                val x = (maxWidth - mark) * ((m.beat - 1.0) / span).toFloat().coerceIn(0f, 1f)
                val y =
                    when (m.grade) {
                        TempoGrade.EARLY -> (-12).dp
                        TempoGrade.LATE -> 12.dp
                        else -> 0.dp
                    }
                val color =
                    when (m.grade) {
                        TempoGrade.ON_TIME -> Palette.Good
                        TempoGrade.MISSED -> line
                        else -> Palette.Hint
                    }
                Box(
                    Modifier
                        .align(Alignment.CenterStart)
                        .offset(x, y)
                        .size(mark)
                        .clip(CircleShape)
                        .then(if (m.grade == TempoGrade.MISSED) Modifier.border(2.dp, color, CircleShape) else Modifier.background(color))
                        .semantics { contentDescription = label }
                        .pointerInput(label) { detectTapGestures(onLongPress = { onDetail(label) }, onTap = { onDetail(label) }) }
                        .testTag("beatMark:${m.event}"),
                )
            }
        }
        Text(
            if (row.extraTaps > 0) "+${row.extraTaps} extra" else "",
            style = MaterialTheme.typography.labelSmall,
            color = Palette.Hint,
            modifier = Modifier.width(64.dp).testTag("rowExtra:$index"),
        )
    }
}
