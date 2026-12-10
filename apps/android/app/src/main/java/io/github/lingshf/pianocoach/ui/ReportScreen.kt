package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import pianocoach.practice.MeasureErrors
import pianocoach.practice.PracticeReport
import pianocoach.practice.RhythmMeasure
import pianocoach.practice.Stars
import pianocoach.practice.TempoReport

/**
 * The report a finished (or stopped) practice opens, full screen (docs/ux.md "Report"): stars, the
 * best-ever note, time and accuracy, the measures with most mistakes, then **Again**, **Practise
 * these measures** and **Back**. The close button returns to the score.
 */
@Composable
fun ReportScreen(
    report: PracticeReport,
    bestBefore: Int?,
    hotspots: List<MeasureErrors>,
    canPractiseHotspots: Boolean,
    onAgain: () -> Unit,
    onMeasures: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    takeRow: @Composable () -> Unit = {},
) {
    val title =
        when {
            report.goalReached -> "Goal reached"
            report.finished -> "Practice finished"
            else -> "Practice report"
        }
    ReportFrame("report", title, Stars.of(report), bestBefore, hotspots, canPractiseHotspots, onAgain, onMeasures, onBack, onClose, takeRow) {
        ReportBody(report)
    }
}

/** The tempo run's report: the same frame with timing counts and per-note grades. */
@Composable
fun TempoReportScreen(
    report: TempoReport,
    ladder: LadderSummary?,
    bestBefore: Int?,
    hotspots: List<MeasureErrors>,
    canPractiseHotspots: Boolean,
    onAgain: () -> Unit,
    onMeasures: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    takeRow: @Composable () -> Unit = {},
    rhythm: List<RhythmMeasure>? = null,
    /** A scale's evenness in ms (ux.md "Scales"), else null. */
    evenness: Int? = null,
    /** A performance's report (ux.md "Performance"): titled so, with Perform again for Again. */
    performance: Boolean = false,
) {
    val title =
        when {
            performance -> "Performance"
            rhythm != null -> if (report.finished) "Rhythm run finished" else "Rhythm report"
            ladder != null -> "Tempo ladder finished"
            report.finished -> "Tempo run finished"
            else -> "Tempo report"
        }
    // A rhythm run gives no stars (ux.md "Rhythm practice").
    val stars = if (rhythm != null) null else ladder?.stars ?: Stars.of(report)
    ReportFrame(
        "tempoReport",
        title,
        stars,
        bestBefore,
        hotspots,
        canPractiseHotspots,
        onAgain,
        onMeasures,
        onBack,
        onClose,
        takeRow,
        againLabel = if (performance) "Perform again" else "Again",
    ) {
        if (ladder != null) {
            Text(ladder.text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("ladderReached"))
            Text("Last pass", style = MaterialTheme.typography.labelLarge)
        }
        evenness?.let { Text("Evenness ±$it ms", style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("evenness")) }
        if (rhythm != null) RhythmReportBody(report, rhythm) else TempoReportBody(report)
    }
}

@Composable
private fun ReportFrame(
    tag: String,
    title: String,
    stars: Int?,
    bestBefore: Int?,
    hotspots: List<MeasureErrors>,
    canPractiseHotspots: Boolean,
    onAgain: () -> Unit,
    onMeasures: () -> Unit,
    onBack: () -> Unit,
    onClose: () -> Unit,
    takeRow: @Composable () -> Unit,
    againLabel: String = "Again",
    body: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag(tag)) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onClose, modifier = Modifier.testTag("reportClose")) {
                        Icon(Icons.Filled.Close, contentDescription = "Back to the score")
                    }
                    Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = 8.dp))
                }
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier
                            .widthIn(max = 640.dp)
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (stars != null) {
                            StarsRow(stars, size = 40, animate = !reduceMotion())
                            BestNote(stars, bestBefore)
                        }
                        takeRow()
                        if (hotspots.isNotEmpty()) {
                            Text("Most mistakes", style = MaterialTheme.typography.titleSmall)
                            Text(hotspotsLabel(hotspots), modifier = Modifier.testTag("worstMeasures"))
                        }
                        HorizontalDivider()
                        body()
                    }
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(onClick = onBack, modifier = Modifier.testTag("reportBack")) { Text("Back") }
                    Spacer(Modifier.weight(1f))
                    if (canPractiseHotspots) {
                        OutlinedButton(onClick = onMeasures, modifier = Modifier.testTag("reportMeasures")) { Text("Practise these measures") }
                    }
                    Button(onClick = onAgain, modifier = Modifier.testTag("reportAgain")) { Text(againLabel) }
                }
            }
        }
    }
}

/** The best-ever note (R9.4): a new best, the best so far, or the first result on this piece. */
@Composable
private fun BestNote(
    stars: Int,
    bestBefore: Int?,
) {
    when {
        bestBefore == null -> Text("First result for this piece", modifier = Modifier.testTag("bestNote"))
        stars > bestBefore -> Text("New best for this piece!", color = Palette.Good, modifier = Modifier.testTag("newBest"))
        else -> Text("Your best: $bestBefore of ${Stars.MAX} stars", modifier = Modifier.testTag("bestNote"))
    }
}

/** Mistake hotspots in rank order (R10.6): "m. 7 · 3, m. 2 · 1". */
fun hotspotsLabel(hotspots: List<MeasureErrors>) = hotspots.joinToString(", ") { "m. ${it.measure} · ${it.errors}" }
