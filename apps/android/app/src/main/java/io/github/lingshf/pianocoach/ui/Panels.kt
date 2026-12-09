package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.MidiSource
import io.github.lingshf.pianocoach.input.SourceKind
import io.github.lingshf.pianocoach.practice.PracticeView
import io.github.lingshf.pianocoach.practice.TempoView
import pianocoach.practice.NoteResult
import pianocoach.practice.PracticeReport
import pianocoach.practice.Section
import pianocoach.practice.TempoGrade
import pianocoach.practice.TempoReport
import pianocoach.practice.TempoResult

private val noteNames = arrayOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")

fun noteName(pitch: Int): String = noteNames[pitch.mod(12)] + (pitch / 12 - 1)

internal fun beatText(beat: Double) = if (beat % 1.0 == 0.0) beat.toInt().toString() else beat.toString()

/** The section's measure range (and its pass at a repeat), then the clean-pass goal when [onGoal] is given. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SectionSteppers(
    state: AppUiState,
    onSection: (Section?) -> Unit,
    onGoal: ((Int) -> Unit)?,
) {
    val all = state.measures ?: return
    val sec = state.section ?: Section(all.first, all.last)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.Center) {
        Text("Measures", Modifier.align(Alignment.CenterVertically))
        // With repeats or jumps a section follows performance order (R8.10), so its end may be numbered lower.
        val anyOrder = state.performanceOrder
        Stepper("from", sec.from, if (anyOrder) all else all.first..sec.to) { onSection(Section(it, sec.to).orWhole(all)) }
        state.repeats[sec.from]?.let { passes ->
            Stepper("pass", sec.fromOccurrence, 1..passes) { onSection(Section(sec.from, sec.to, it).orWhole(all)) }
        }
        Stepper("to", sec.to, if (anyOrder) all else sec.from..all.last) { onSection(Section(sec.from, it, sec.fromOccurrence).orWhole(all)) }
        onGoal?.let { Stepper("goal", state.goal, 1..20, onChange = it) }
    }
}

private fun Section.orWhole(all: IntRange): Section? = if (from == all.first && to == all.last && fromOccurrence == 1) null else this

@Composable
fun Stepper(
    label: String,
    value: Int,
    range: IntRange,
    step: Int = 1,
    tag: String = label,
    onChange: (Int) -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (label.isNotEmpty()) Text(label, style = MaterialTheme.typography.labelMedium)
        TextButton(onClick = { onChange((value - step).coerceIn(range)) }, enabled = value - step >= range.first) { Text("−") }
        Text("$value", Modifier.testTag("stepper-$tag"))
        TextButton(onClick = { onChange((value + step).coerceIn(range)) }, enabled = value + step <= range.last) { Text("+") }
    }
}

/** The transport's middle: progress ("Pass 2 · Clean 1/3 · m. 8 b. 1") over the latest feedback. */
@Composable
fun TransportStatus(
    view: PracticeView?,
    tempoView: TempoView?,
    tempoMode: Boolean,
    demoPlaying: Boolean,
    demoOnPiano: Boolean,
    modifier: Modifier = Modifier,
    ladder: LadderStatus? = null,
    countIn: String? = null,
    playing: String? = null,
    rhythm: Boolean = false,
) {
    val (status, shown) =
        if (tempoMode) tempoStatus(tempoView, demoPlaying, demoOnPiano, rhythm) else practiceStatus(view, demoPlaying, demoOnPiano, countIn)
    // A take is not the demo: its playback says only where it plays.
    val feedback = if (demoPlaying && playing != null) (if (demoOnPiano) "Playing on the piano" else "Playing") to shown.second else shown
    // A ladder session shows its pass, tempo and step quietly instead (R11.6).
    val progress =
        when {
            // A take's playback or comparison says quietly which one is playing (AN42).
            demoPlaying && playing != null -> playing
            tempoMode && ladder != null -> ladder.text
            else -> status
        }
    Column(modifier.testTag("status"), verticalArrangement = Arrangement.Center) {
        Text(
            progress,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("progress"),
        )
        Text(
            feedback.first,
            color = feedback.second,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.testTag("feedback"),
        )
    }
}

private fun demoText(onPiano: Boolean) = (if (onPiano) "Demo playing on the piano" else "Demo playing") to Color(0xFFE07A10)

private fun practiceStatus(
    view: PracticeView?,
    demoPlaying: Boolean,
    demoOnPiano: Boolean,
    countIn: String? = null,
): Pair<String, Pair<String, Color>> {
    if (view == null) return "Loading…" to ("" to Color.Unspecified)
    val e = view.current
    val progress =
        view.chunk?.let { "$it · Pass ${view.passNumber}" }
            ?: "Pass ${view.passNumber} · Clean ${view.streak}/${view.goal} · Note ${view.cursor + 1}/${view.totalEvents} · m. ${e.measure} b. ${beatText(
                e.beat,
            )}"
    val feedback =
        when {
            demoPlaying -> demoText(demoOnPiano)
            countIn != null -> countIn to Color(0xFF1E63D6)
            view.goalReached -> "Goal reached!" to Color(0xFF2E7D32)
            view.finished -> "Finished" to Color.Gray
            view.paused -> "Paused" to Color.Gray
            view.lastResult == NoteResult.WRONG -> "Wrong note ${view.lastPlayed?.let(::noteName) ?: ""}" to Color(0xFFC62828)
            view.lastResult == NoteResult.PASS_COMPLETED -> "Pass complete" to Color(0xFF2E7D32)
            else -> "Play ${e.pitches.joinToString(" ") { noteName(it) }}" to Color(0xFF1E63D6)
        }
    return progress to feedback
}

private fun tempoStatus(
    view: TempoView?,
    demoPlaying: Boolean,
    demoOnPiano: Boolean,
    rhythm: Boolean = false,
): Pair<String, Pair<String, Color>> {
    if (view == null) return "Loading…" to ("" to Color.Unspecified)
    val e = view.nextEvent
    val progress =
        "${"%.0f".format(view.bpm)} BPM (${view.tempoPercent}%)" +
            (if (e != null) " · Note ${view.next!! + 1}/${view.totalEvents} · m. ${e.measure} b. ${beatText(e.beat)}" else "")
    val feedback =
        when {
            demoPlaying -> demoText(demoOnPiano)
            view.finished -> "Finished" to Color.Gray
            !view.started -> "Press Start: ${view.countInBeats} count-in clicks, then play along" to Color(0xFF1E63D6)
            view.paused -> "Paused" to Color.Gray
            view.countingIn -> "Count-in ${(view.songMs / view.beatMs).toInt() + 1}/${view.countInBeats}" to Color(0xFF1E63D6)
            rhythm && view.lastResult == TempoResult.WRONG -> "Extra tap" to Color(0xFFC62828)
            view.lastResult == TempoResult.WRONG -> "Wrong note ${view.lastPlayed?.let(::noteName) ?: ""}" to Color(0xFFC62828)
            view.lastResult == TempoResult.ON_TIME -> "On time" to Color(0xFF2E7D32)
            view.lastResult == TempoResult.EARLY -> "Early" to Color(0xFFE07A10)
            view.lastResult == TempoResult.LATE -> "Late" to Color(0xFFE07A10)
            view.lastGrade?.grade == TempoGrade.MISSED -> "Missed" to Color(0xFFC62828)
            rhythm && e != null -> "Tap" to Color(0xFF1E63D6)
            e != null -> "Play ${e.pitches.joinToString(" ") { noteName(it) }}" to Color(0xFF1E63D6)
            else -> "" to Color.Unspecified
        }
    return progress to feedback
}

/** The tempo report's figures: timing counts and means, accuracy, per-note grades and wrong notes by measure. */
@Composable
fun TempoReportBody(report: TempoReport) {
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
        Text("Accuracy ${"%.0f".format(report.accuracy * 100)}% (${report.firstTryEvents}/${report.completedEvents} without a wrong note)")
        Text("Wrong notes ${report.wrongNoteCount} · played ${report.completedEvents}/${report.totalEvents} notes")
        if (report.grades.isNotEmpty()) {
            HorizontalDivider()
            Text("Notes", style = MaterialTheme.typography.titleSmall)
            report.grades.take(100).forEach { g ->
                val label =
                    when (g.grade) {
                        TempoGrade.ON_TIME -> "on time"
                        TempoGrade.EARLY -> "early"
                        TempoGrade.LATE -> "late"
                        TempoGrade.MISSED -> "missed"
                    }
                Text(
                    "m.${g.measure} b.${beatText(g.beat)}: $label" + (g.offsetMs?.let { " (${"%+.0f".format(it)} ms)" } ?: ""),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (report.measureErrors.isNotEmpty()) {
            HorizontalDivider()
            Text("Wrong notes by measure", style = MaterialTheme.typography.titleSmall)
            report.measureErrors.forEach { Text("Measure ${it.measure}: ${it.errors}") }
        }
    }
}

@Composable
fun InputSourcePanel(
    sources: List<MidiSource>,
    state: ConnectionState,
    scanning: Boolean,
    scanError: String?,
    midiAvailable: Boolean,
    onConnect: (MidiSource) -> Unit,
    onDisconnect: () -> Unit,
    onScan: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(modifier, colors = CardDefaults.cardColors()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Input", style = MaterialTheme.typography.titleSmall)
            val status =
                when (state) {
                    ConnectionState.None -> "On-screen keyboard only. Pick a MIDI device to use your piano."
                    is ConnectionState.Connecting -> "Connecting to ${state.name}…"
                    is ConnectionState.Connected -> "Connected: ${state.name}"
                    is ConnectionState.Lost -> "${state.name} was disconnected. Pick it again to reconnect."
                    is ConnectionState.Failed -> "Could not connect to ${state.name}: ${state.reason}"
                }
            Text(
                status,
                color = if (state is ConnectionState.Lost || state is ConnectionState.Failed) Color(0xFFC62828) else Color.Unspecified,
                modifier = Modifier.testTag("inputStatus"),
            )
            if (!midiAvailable) {
                Text("This device has no MIDI support.")
                return@Column
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onScan, enabled = !scanning) { Text(if (scanning) "Scanning…" else "Find Bluetooth MIDI") }
                if (state is ConnectionState.Connected || state is ConnectionState.Connecting) {
                    OutlinedButton(onClick = onDisconnect) { Text("Disconnect") }
                }
            }
            scanError?.let { Text(it, color = Color(0xFFC62828), modifier = Modifier.testTag("scanError")) }
            if (sources.isEmpty()) Text("No MIDI devices found. Connect USB or tap Find Bluetooth MIDI.", style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.heightIn(max = 180.dp).testTag("device-list")) {
                items(sources, key = { it.key }) { s ->
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            when (s.kind) {
                                SourceKind.USB -> "USB"
                                SourceKind.BLUETOOTH -> "BT"
                                SourceKind.OTHER -> "MIDI"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.width(40.dp),
                        )
                        Text(s.name, Modifier.weight(1f))
                        TextButton(onClick = { onConnect(s) }, modifier = Modifier.testTag("use-${s.key}")) { Text("Use") }
                    }
                }
            }
        }
    }
}

@Composable
fun ReportBody(report: PracticeReport) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Accuracy ${"%.0f".format(report.accuracy * 100)}% (${report.firstTryEvents}/${report.completedEvents} first try)")
        Text("Wrong notes ${report.wrongNoteCount} · passes ${report.passes.size} · clean streak ${report.streak}")
        Text("Practice time ${duration(report.elapsedMs)}")
        if (report.measureErrors.isNotEmpty()) {
            HorizontalDivider()
            Text("Mistakes by measure", style = MaterialTheme.typography.titleSmall)
            report.measureErrors.forEach { Text("Measure ${it.measure}: ${it.errors}") }
            HorizontalDivider()
            Text("Wrong notes", style = MaterialTheme.typography.titleSmall)
            report.wrongNotes.take(50).forEach { w ->
                Text(
                    "Pass ${w.pass}, m.${w.measure} b.${beatText(
                        w.beat,
                    )}: played ${noteName(w.played)}, expected ${w.expected.joinToString(" ") { noteName(it) }}",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Spacer(Modifier.width(1.dp))
    }
}
