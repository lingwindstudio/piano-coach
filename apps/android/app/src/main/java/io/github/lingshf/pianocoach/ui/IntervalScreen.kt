package io.github.lingshf.pianocoach.ui

import android.graphics.Picture
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.caverock.androidsvg.SVG
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.practice.DrillFeedback
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.practice.IntervalController
import io.github.lingshf.pianocoach.practice.IntervalUi
import kotlinx.coroutines.CancellationException
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillPrompt
import pianocoach.drill.EarKind
import pianocoach.drill.IntervalPrompt
import pianocoach.drill.IntervalRecord
import pianocoach.drill.KindAccuracy

/** "8/10 · Level 3": a finished Intervals and chords set on Home and in History. */
fun intervalLine(record: IntervalRecord): String = "${record.rightFirstTry}/${record.answered} · Level ${record.endLevel}"

/** "Minor 6th, down · 2": the summary's missed prompts, named only there. */
fun missedLine(
    key: String,
    misses: Int,
): String = "${EarKind.labelOf(key)} · $misses"

/** "Minor 6th, down 40% (2/5)": one row of the profile's accuracy in History. */
fun accuracyLine(a: KindAccuracy): String = "${a.label} ${a.percent}% (${a.right}/${a.heard})"

/** Tints the shown notes once the prompt is answered right, and hides Verovio's placeholders. */
fun intervalCss(
    prompt: IntervalPrompt,
    feedback: DrillFeedback?,
): String =
    buildString {
        append(".placeholder { display: none; }\n")
        if (feedback?.right != true) return@buildString
        append(prompt.notes.indices.joinToString(", ") { "#${DrillNotation.intervalNoteId(it)}, #${DrillNotation.intervalNoteId(it)} *" })
        append(" { fill: $RIGHT_COLOR; stroke: $RIGHT_COLOR; color: $RIGHT_COLOR; }\n")
    }

/** Intervals and chords, full screen like Play it back (docs/ux.md "Intervals and chords"). */
@Composable
fun IntervalScreen(
    core: AppCore,
    connection: ConnectionState,
    wide: Boolean,
    compactHeight: Boolean,
) {
    val drill = core.intervals
    val ui by drill.ui.collectAsState()
    val read by drill.historyRead.collectAsState()
    val connected = connection is ConnectionState.Connected
    var keyboardChoice by rememberSaveable(connected) { mutableStateOf<Boolean?>(null) }
    val showKeyboard = keyboardChoice ?: !connected
    Column(Modifier.fillMaxSize().testTag("intervalScreen")) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = core::back, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Intervals and chords", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AssistChip(
                onClick = {},
                enabled = false,
                label = { Text("Level ${ui.level}") },
                modifier = Modifier.padding(horizontal = 4.dp).testTag("intervalLevel"),
            )
            val (label, dot) = pianoStatus(connection)
            Box(
                Modifier
                    .padding(horizontal = 8.dp)
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(dot)
                    .semantics { contentDescription = "Piano: $label" }
                    .testTag("pianoStatus"),
            )
            IconToggleButton(
                checked = showKeyboard,
                onCheckedChange = { keyboardChoice = it },
                modifier = Modifier.testTag("keyboardToggle"),
            ) { Icon(KeyboardIcon, contentDescription = if (showKeyboard) "Hide keyboard" else "Show keyboard") }
        }
        ui.error?.let { Banner(it, "OK", drill::dismissError, tag = "intervalError") }
        val summary = ui.summary
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            when {
                summary != null -> IntervalSummary(summary, onAgain = core::startIntervals, onBack = core::back)
                ui.running -> IntervalPromptView(ui, onReplay = drill::replay, onShowNotes = drill::showNotes)
                read == HistoryRead.FAILED ->
                    Notice(
                        IntervalController.READ_ERROR,
                        tag = "intervalReadFailed",
                        onBack = core::back,
                        action = "Try again",
                        actionTag = "intervalRetryRead",
                        onAction = drill::retryRead,
                    )
                read == HistoryRead.LOADING ->
                    Text(
                        "Reading your sets…",
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.testTag("intervalReading"),
                    )
                else ->
                    Notice(
                        "This set stopped and was not kept.",
                        tag = "intervalStopped",
                        onBack = core::back,
                        action = "Start a set",
                        actionTag = "intervalStart",
                        onAction = core::startIntervals,
                    )
            }
        }
        if (showKeyboard && summary == null) {
            // An octave above the lowest note holds every answer, and the range does not tell which one.
            val low = ui.prompt?.notes?.minOf { it.midi } ?: 60
            PianoKeyboard(
                range = keyboardRangeFor(listOf(low, low + 12), if (wide) 4 else 2),
                // The keys never give the answer away; they show only a miss.
                expected = emptySet(),
                matched = emptySet(),
                wrong = ui.feedback?.takeIf { !it.right }?.played,
                onKey = core::onScreenKey,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(
                            if (compactHeight) {
                                96.dp
                            } else if (wide) {
                                180.dp
                            } else {
                                130.dp
                            },
                        ).testTag("keyboard"),
            )
        }
    }
}

@Composable
private fun Notice(
    text: String,
    tag: String,
    onBack: () -> Unit,
    action: String,
    actionTag: String,
    onAction: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = Modifier.testTag(tag),
    ) {
        Text(text, style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onBack, modifier = Modifier.testTag("${tag}Back")) { Text("Back") }
            Button(onClick = onAction, modifier = Modifier.testTag(actionTag)) { Text(action) }
        }
    }
}

/** "Listen…", then "Your turn" with the given note and the notes played right so far; Replay and Show notes. */
@Composable
private fun IntervalPromptView(
    ui: IntervalUi,
    onReplay: () -> Unit,
    onShowNotes: () -> Unit,
) {
    val prompt = ui.prompt
    val color =
        ui.feedback?.let { if (it.right) Color(RIGHT_COLOR.toColorInt()) else Color(WRONG_COLOR.toColorInt()) }
            ?: MaterialTheme.colorScheme.onSurface
    Column(
        Modifier.verticalScroll(rememberScrollState()),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            "${ui.number} of ${ui.total}",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("intervalNumber"),
        )
        Text(
            when {
                ui.listening -> "Listen…"
                ui.interrupted -> "Tap Replay to hear it"
                else -> "Your turn"
            },
            style = MaterialTheme.typography.displaySmall,
            color = color,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("intervalStatus"),
        )
        Text(
            prompt?.givenLine.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("intervalGiven"),
        )
        Text(
            prompt?.takeIf { !ui.listening && !ui.interrupted }?.let { "${ui.count} of ${it.pitches.size}" }.orEmpty(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("intervalCount"),
        )
        if (ui.notesShown && prompt != null) {
            IntervalStaff(prompt, ui.svg, ui.feedback, Modifier.widthIn(max = 420.dp).heightIn(max = 140.dp))
        }
        Text(
            ui.feedback?.playedName?.let { "You played ${DrillPrompt.display(it)}" } ?: "",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("intervalPlayed"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onReplay, enabled = !ui.listening, modifier = Modifier.testTag("intervalReplay")) { Text("Replay") }
            OutlinedButton(onClick = onShowNotes, enabled = !ui.notesShown, modifier = Modifier.testTag("intervalShowNotes")) {
                Text("Show notes")
            }
        }
        Text(
            "${ui.rightFirstTry}/${ui.answered}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("intervalStats"),
        )
    }
}

/** The shown prompt from Verovio's SVG; its note names while it engraves or if it cannot be drawn. */
@Composable
private fun IntervalStaff(
    prompt: IntervalPrompt,
    svgText: String?,
    feedback: DrillFeedback?,
    modifier: Modifier,
) {
    val css = intervalCss(prompt, feedback)
    var doc by remember(svgText) { mutableStateOf<SVG?>(null) }
    var picture by remember(svgText) { mutableStateOf<Picture?>(null) }
    LaunchedEffect(svgText) {
        val text = svgText ?: return@LaunchedEffect
        doc =
            try {
                PageRenderer.offMain { SVG.getFromString(text) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
    }
    LaunchedEffect(doc, css) {
        val d = doc ?: return@LaunchedEffect
        picture =
            try {
                PageRenderer.offMain { renderDrill(d, css) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            }
    }
    val pic = picture
    if (pic == null) {
        Text(
            prompt.notes.joinToString("  ") { DrillPrompt.display(it.name) },
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("intervalNotes"),
        )
        return
    }
    Box(
        modifier
            .aspectRatio(pic.width.toFloat() / pic.height.coerceAtLeast(1))
            .semantics { contentDescription = prompt.notes.joinToString(" ") { it.name } }
            .testTag("intervalStaff"),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            drawIntoCanvas { canvas ->
                val c = canvas.nativeCanvas
                c.save()
                c.scale(size.width / pic.width, size.height / pic.height)
                c.drawPicture(pic)
                c.restore()
            }
        }
    }
}

@Composable
private fun IntervalSummary(
    record: IntervalRecord,
    onAgain: () -> Unit,
    onBack: () -> Unit,
) {
    Card(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("intervalSummary")) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Set finished", style = MaterialTheme.typography.titleLarge)
            SummaryRow("Right at the first try", "${record.rightFirstTry}/${record.answered}")
            SummaryRow("Replays", "${record.replays}")
            SummaryRow("Median time", seconds(record.medianMs))
            SummaryRow("Level", if (record.startLevel == record.endLevel) "${record.endLevel}" else "${record.startLevel} → ${record.endLevel}")
            val missed = record.mostMissed(3)
            if (missed.isNotEmpty()) {
                Text("Missed most", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                missed.forEach { (key, n) ->
                    Text(missedLine(key, n), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("intervalMissed"))
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("intervalBack")) { Text("Back") }
                Button(onClick = onAgain, modifier = Modifier.testTag("intervalAgain")) { Text("Again") }
            }
        }
    }
}

/** Home's Intervals and chords card: the last set and Start a set, off until the profile's sets were read. */
@Composable
fun IntervalCard(
    last: IntervalRecord?,
    onStart: () -> Unit,
    read: HistoryRead = HistoryRead.READY,
    onRetry: () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth().testTag("intervalCard")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Intervals and chords", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                last?.let(::intervalLine) ?: "Ten intervals and chords to hear and play on the piano.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("intervalLast"),
            )
            if (read == HistoryRead.FAILED) {
                Text(
                    IntervalController.READ_ERROR,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("intervalCardReadFailed"),
                )
                Button(onClick = onRetry, modifier = Modifier.testTag("intervalCardRetry")) { Text("Try again") }
            } else {
                OutlinedButton(
                    onClick = onStart,
                    enabled = read == HistoryRead.READY,
                    modifier = Modifier.testTag("startIntervals"),
                ) { Text("Start a set") }
            }
        }
    }
}
