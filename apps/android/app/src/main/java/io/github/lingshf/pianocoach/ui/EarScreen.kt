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
import io.github.lingshf.pianocoach.practice.EarController
import io.github.lingshf.pianocoach.practice.EarUi
import io.github.lingshf.pianocoach.practice.HistoryRead
import kotlinx.coroutines.CancellationException
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillPrompt
import pianocoach.drill.EarLevels
import pianocoach.drill.EarPhrase
import pianocoach.drill.EarRecord

/** "8/10 · Level 3": a finished Play it back set on Home and in History. */
fun earLine(record: EarRecord): String = "${record.rightFirstTry}/${record.answered} · Level ${record.endLevel}"

/** Tints the shown phrase's notes once it is played right, and hides Verovio's placeholders. */
fun earCss(
    phrase: EarPhrase,
    feedback: DrillFeedback?,
): String =
    buildString {
        append(".placeholder { display: none; }\n")
        if (feedback?.right != true) return@buildString
        append(phrase.notes.indices.joinToString(", ") { "#${DrillNotation.phraseNoteId(it)}, #${DrillNotation.phraseNoteId(it)} *" })
        append(" { fill: $RIGHT_COLOR; stroke: $RIGHT_COLOR; color: $RIGHT_COLOR; }\n")
    }

/** Play it back, full screen like the other drills (docs/ux.md "Play it back"). */
@Composable
fun EarScreen(
    core: AppCore,
    connection: ConnectionState,
    wide: Boolean,
    compactHeight: Boolean,
) {
    val drill = core.ear
    val ui by drill.ui.collectAsState()
    val connected = connection is ConnectionState.Connected
    var keyboardChoice by rememberSaveable(connected) { mutableStateOf<Boolean?>(null) }
    val showKeyboard = keyboardChoice ?: !connected
    Column(Modifier.fillMaxSize().testTag("earScreen")) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = core::back, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text("Play it back", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AssistChip(
                onClick = {},
                enabled = false,
                label = { Text("Level ${ui.level}") },
                modifier = Modifier.padding(horizontal = 4.dp).testTag("earLevel"),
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
        ui.error?.let { Banner(it, "OK", drill::dismissError, tag = "earError") }
        val summary = ui.summary
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            if (summary != null) {
                EarSummary(summary, onAgain = core::startEar, onBack = core::back)
            } else if (!ui.running) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.testTag("earStopped"),
                ) {
                    Text("This set stopped and was not kept.", style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = core::back, modifier = Modifier.testTag("earStoppedBack")) { Text("Back") }
                        Button(onClick = core::startEar, modifier = Modifier.testTag("earTryAgain")) { Text("Try again") }
                    }
                }
            } else {
                EarPrompt(ui, onReplay = drill::replay, onShowNotes = drill::showNotes)
            }
        }
        if (showKeyboard && summary == null) {
            val range = remember(ui.level) { EarLevels.at(ui.level).let { listOf(it.low.midi, it.high.midi) } }
            PianoKeyboard(
                range = keyboardRangeFor(range, if (wide) 4 else 2),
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

/** "Listen…", then "Your turn" with the first note and the notes played right so far; Replay and Show notes. */
@Composable
private fun EarPrompt(
    ui: EarUi,
    onReplay: () -> Unit,
    onShowNotes: () -> Unit,
) {
    val phrase = ui.phrase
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
            modifier = Modifier.testTag("earNumber"),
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
            modifier = Modifier.testTag("earStatus"),
        )
        Text(
            phrase?.let { "Starts on ${DrillPrompt.display(it.first.name)}" }.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.testTag("earFirst"),
        )
        Text(
            phrase?.takeIf { !ui.listening && !ui.interrupted }?.let { "${ui.count} of ${it.notes.size}" }.orEmpty(),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("earCount"),
        )
        if (ui.notesShown && phrase != null) {
            EarStaff(phrase, ui.svg, ui.feedback, Modifier.widthIn(max = 520.dp).heightIn(max = 140.dp))
        }
        Text(
            ui.feedback?.playedName?.let { "You played ${DrillPrompt.display(it)}" } ?: "",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("earPlayed"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onReplay, enabled = !ui.listening, modifier = Modifier.testTag("earReplay")) { Text("Replay") }
            OutlinedButton(onClick = onShowNotes, enabled = !ui.notesShown, modifier = Modifier.testTag("earShowNotes")) { Text("Show notes") }
        }
        Text(
            "${ui.rightFirstTry}/${ui.answered}",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("earStats"),
        )
    }
}

/** The shown phrase from Verovio's SVG; its note names while it engraves or if it cannot be drawn. */
@Composable
private fun EarStaff(
    phrase: EarPhrase,
    svgText: String?,
    feedback: DrillFeedback?,
    modifier: Modifier,
) {
    val css = earCss(phrase, feedback)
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
            phrase.notes.joinToString("  ") { DrillPrompt.display(it.name) },
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.testTag("earNotes"),
        )
        return
    }
    Box(
        modifier
            .aspectRatio(pic.width.toFloat() / pic.height.coerceAtLeast(1))
            .semantics { contentDescription = phrase.notes.joinToString(" ") { it.name } }
            .testTag("earStaff"),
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
private fun EarSummary(
    record: EarRecord,
    onAgain: () -> Unit,
    onBack: () -> Unit,
) {
    Card(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("earSummary")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Set finished", style = MaterialTheme.typography.titleLarge)
            SummaryRow("Right at the first try", "${record.rightFirstTry}/${record.answered}")
            SummaryRow("Replays", "${record.replays}")
            SummaryRow("Median time", seconds(record.medianMs))
            SummaryRow("Level", if (record.startLevel == record.endLevel) "${record.endLevel}" else "${record.startLevel} → ${record.endLevel}")
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("earBack")) { Text("Back") }
                Button(onClick = onAgain, modifier = Modifier.testTag("earAgain")) { Text("Again") }
            }
        }
    }
}

/** Home's Play it back card: the last set and Start a set. */
@Composable
fun EarCard(
    last: EarRecord?,
    onStart: () -> Unit,
    read: HistoryRead = HistoryRead.READY,
    onRetry: () -> Unit = {},
) {
    Card(Modifier.fillMaxWidth().testTag("earCard")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Play it back", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                last?.let(::earLine) ?: "Ten short phrases to hear and play back on the piano.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("earLast"),
            )
            if (read == HistoryRead.FAILED) {
                Text(
                    EarController.READ_ERROR,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("earReadFailed"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onStart,
                    enabled = read != HistoryRead.FAILED,
                    modifier = Modifier.testTag("startEar"),
                ) { Text("Start a set") }
                if (read == HistoryRead.FAILED) {
                    Button(onClick = onRetry, modifier = Modifier.testTag("earRetryRead")) { Text("Try again") }
                }
            }
        }
    }
}
