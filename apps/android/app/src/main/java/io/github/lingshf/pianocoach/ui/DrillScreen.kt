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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.practice.DrillController
import io.github.lingshf.pianocoach.practice.DrillFeedback
import io.github.lingshf.pianocoach.practice.DrillUi
import io.github.lingshf.pianocoach.practice.HistoryRead
import kotlinx.coroutines.CancellationException
import pianocoach.drill.DrillBank
import pianocoach.drill.DrillLevels
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillPrompt
import pianocoach.drill.DrillRecord
import pianocoach.drill.KeyLevels
import java.util.Locale
import kotlin.math.roundToInt

/** The calm accent and miss colours of the practice screen. */
internal const val RIGHT_COLOR = "#2E9E48"
internal const val WRONG_COLOR = "#C0463E"

/** "92 % · 1.4 s · Bass": a finished set of [bank]'s drill on Home and in History. */
fun drillLine(
    record: DrillRecord,
    bank: DrillBank = DrillLevels,
): String = "${record.accuracyPercent} % · ${seconds(record.medianMs)} · ${bank.name(record.endLevel)}"

internal fun seconds(ms: Long?) = ms?.let { String.format(Locale.US, "%.1f s", it / 1000.0) } ?: "–"

/** Tints the prompt's notes after an answer, and hides Verovio's placeholders as the score view does. */
fun drillCss(
    prompt: DrillPrompt,
    feedback: DrillFeedback?,
): String =
    buildString {
        append(".placeholder { display: none; }\n")
        val color = feedback?.let { if (it.right) RIGHT_COLOR else WRONG_COLOR } ?: return@buildString
        append(prompt.notes.indices.joinToString(", ") { "#${DrillNotation.noteId(it)}, #${DrillNotation.noteId(it)} *" })
        append(" { fill: $color; stroke: $color; color: $color; }\n")
    }

/**
 * A drill, full screen like the practice screen: note reading (docs/ux.md "Note reading drill") or,
 * for [AppCore.keys], finding keys (docs/ux.md "Keyboard geography drill").
 */
@Composable
fun DrillScreen(
    core: AppCore,
    connection: ConnectionState,
    wide: Boolean,
    compactHeight: Boolean,
    drill: DrillController = core.drill,
) {
    val ui by drill.ui.collectAsState()
    val read by drill.historyRead.collectAsState()
    val bank = drill.bank
    val keys = drill === core.keys
    val again = if (keys) core::startKeys else core::startDrill
    val connected = connection is ConnectionState.Connected
    var keyboardChoice by rememberSaveable(connected) { mutableStateOf<Boolean?>(null) }
    val showKeyboard = keyboardChoice ?: !connected
    Column(Modifier.fillMaxSize().testTag("drillScreen")) {
        Row(
            Modifier.fillMaxWidth().height(48.dp).padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = core::back, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Text(if (keys) "Finding keys" else "Note reading", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AssistChip(
                onClick = {},
                enabled = false,
                label = { Text(bank.name(ui.level)) },
                modifier = Modifier.padding(horizontal = 4.dp).testTag("drillLevel"),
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
        ui.error?.let { Banner(it, "OK", drill::dismissError, tag = "drillError") }
        val summary = ui.summary
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            if (summary != null) {
                DrillSummary(summary, bank, onAgain = again, onBack = core::back)
            } else if (!ui.running && read == HistoryRead.LOADING) {
                Text("Reading your sets…", style = MaterialTheme.typography.bodyLarge, modifier = Modifier.testTag("drillReading"))
            } else if (!ui.running && read == HistoryRead.FAILED) {
                // Never a set from sets that could not be read: it would start at level 1 and could overwrite them.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.testTag("drillReadFailed"),
                ) {
                    Text(DrillController.READ_ERROR, style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = core::back, modifier = Modifier.testTag("drillReadBack")) { Text("Back") }
                        Button(onClick = { drill.retryRead(thenStart = true) }, modifier = Modifier.testTag("drillReadRetry")) {
                            Text("Try again")
                        }
                    }
                }
            } else if (!ui.running) {
                // The set stopped because its note could not be drawn; the banner above says so.
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.testTag("drillStopped"),
                ) {
                    Text("This set stopped and was not kept.", style = MaterialTheme.typography.bodyLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        OutlinedButton(onClick = core::back, modifier = Modifier.testTag("drillStoppedBack")) { Text("Back") }
                        Button(onClick = again, modifier = Modifier.testTag("drillTryAgain")) { Text("Try again") }
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (keys) {
                        KeysPrompt(ui, onDrawn = drill::onDrawn)
                    } else {
                        DrillStaff(
                            ui,
                            onDrawn = drill::onDrawn,
                            onFailed = drill::onDrawFailed,
                            modifier = Modifier.weight(1f, fill = false).widthIn(max = 520.dp).fillMaxWidth(),
                        )
                    }
                    Text(
                        ui.feedback?.playedName?.let { "You played ${DrillPrompt.display(it)}" } ?: "",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("drillPlayed"),
                    )
                    Text(
                        "${ui.answered} · ${ui.accuracyPercent?.let { "$it %" } ?: "–"}",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("drillStats"),
                    )
                    LinearProgressIndicator(
                        progress = { (ui.remainingMs.toFloat() / ui.setMs.coerceAtLeast(1)).coerceIn(0f, 1f) },
                        modifier =
                            Modifier
                                .widthIn(max = 320.dp)
                                .fillMaxWidth()
                                .height(3.dp)
                                .testTag("drillTime"),
                    )
                }
            }
        }
        if (showKeyboard && summary == null) {
            val pitches = remember(bank, ui.level) { bank.upTo(ui.level).flatMap { it.pitches } }
            PianoKeyboard(
                range = keyboardRangeFor(pitches, if (wide) 4 else 2),
                // The keys never give the answer away; they show only chord notes already held and a miss.
                expected = emptySet(),
                matched = ui.held,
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

/**
 * A named prompt in large type ("F♯3", "Every E♭"), with "2 of 4" while an "Every" prompt is being
 * found. Tells the drill once it is on screen ([onDrawn]): its keys and time count from then.
 */
@Composable
private fun KeysPrompt(
    ui: DrillUi,
    onDrawn: (DrillPrompt) -> Unit,
) {
    val prompt = ui.prompt
    LaunchedEffect(prompt) {
        if (prompt == null) return@LaunchedEffect
        withFrameNanos {}
        onDrawn(prompt)
    }
    val color =
        ui.feedback?.let { if (it.right) Color(RIGHT_COLOR.toColorInt()) else Color(WRONG_COLOR.toColorInt()) }
            ?: MaterialTheme.colorScheme.onSurface
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            prompt?.display.orEmpty(),
            style = MaterialTheme.typography.displayMedium,
            color = color,
            textAlign = TextAlign.Center,
            modifier = Modifier.testTag("keysPrompt"),
        )
        val every = prompt?.takeIf { !it.together }
        Text(
            every?.let { "${ui.held.size} of ${it.notes.size}" } ?: "",
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag("keysFound"),
        )
    }
}

/**
 * One clef with the prompt, drawn from Verovio's SVG. Tells the drill once the prompt is on screen
 * ([onDrawn]: its keys and time count from then) or that it cannot be drawn ([onFailed]).
 */
@Composable
private fun DrillStaff(
    ui: DrillUi,
    onDrawn: (DrillPrompt) -> Unit,
    onFailed: (DrillPrompt) -> Unit,
    modifier: Modifier,
) {
    val prompt = ui.prompt
    val svgText = ui.svg
    val css = prompt?.let { drillCss(it, ui.feedback) }.orEmpty()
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
                prompt?.let(onFailed)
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
                prompt?.let(onFailed)
                null
            }
    }
    val pic = picture
    LaunchedEffect(pic) {
        if (pic == null || prompt == null) return@LaunchedEffect
        // One frame later the picture is on screen.
        withFrameNanos {}
        onDrawn(prompt)
    }
    val description = prompt?.let { if (it.isChord) "Chord" else "Note" }.orEmpty()
    if (pic == null) {
        Box(modifier.height(160.dp).semantics { stateDescription = PAGE_DRAWING }.testTag("drillStaff"))
        return
    }
    Box(
        modifier
            .aspectRatio(pic.width.toFloat() / pic.height.coerceAtLeast(1))
            .semantics {
                contentDescription = description
                stateDescription = PAGE_DRAWN
            }.testTag("drillStaff"),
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

internal fun renderDrill(
    svg: SVG,
    css: String,
): Picture {
    val w = svg.documentWidth.takeIf { it > 0 } ?: svg.documentViewBox?.width() ?: 1f
    val h = svg.documentHeight.takeIf { it > 0 } ?: svg.documentViewBox?.height() ?: 1f
    return svg.renderToPicture(w.roundToInt().coerceAtLeast(1), h.roundToInt().coerceAtLeast(1), RenderOptions().css(css))
}

@Composable
private fun DrillSummary(
    record: DrillRecord,
    bank: DrillBank,
    onAgain: () -> Unit,
    onBack: () -> Unit,
) {
    Card(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("drillSummary")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Set finished", style = MaterialTheme.typography.titleLarge)
            SummaryRow("Answered", "${record.answered}")
            SummaryRow("Right at the first try", if (record.answered == 0) "–" else "${record.accuracyPercent} %")
            SummaryRow("Median time", seconds(record.medianMs))
            SummaryRow("Level reached", bank.name(record.endLevel))
            val missed = record.mostMissed(3)
            if (missed.isNotEmpty()) {
                HorizontalDivider()
                Text("Missed most", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(missed.joinToString("   ") { (note, n) -> "${DrillPrompt.display(note)} · $n" }, modifier = Modifier.testTag("drillMissed"))
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("drillBack")) { Text("Back") }
                Button(onClick = onAgain, modifier = Modifier.testTag("drillAgain")) { Text("Again") }
            }
        }
    }
}

@Composable
internal fun SummaryRow(
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

/**
 * Home's Note reading card, or with [keys] its Finding keys card: the last set and Start a set. While the sets
 * could not be [read], Start is off and Try again reads them again.
 */
@Composable
fun DrillCard(
    last: DrillRecord?,
    onStart: () -> Unit,
    keys: Boolean = false,
    read: HistoryRead = HistoryRead.READY,
    onRetry: () -> Unit = {},
) {
    val tag = if (keys) "keys" else "drill"
    Card(Modifier.fillMaxWidth().testTag("${tag}Card")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                if (keys) "Finding keys" else "Note reading",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                last?.let { drillLine(it, if (keys) KeyLevels else DrillLevels) }
                    ?: if (keys) "One minute of keys to find by name, without a score." else "One minute of single notes and chords to read and play.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("${tag}Last"),
            )
            if (read == HistoryRead.FAILED) {
                Text(
                    DrillController.READ_ERROR,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("${tag}ReadFailed"),
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(
                    onClick = onStart,
                    enabled = read == HistoryRead.READY,
                    modifier = Modifier.testTag(if (keys) "startKeys" else "startDrill"),
                ) { Text("Start a set") }
                if (read == HistoryRead.FAILED) {
                    Button(onClick = onRetry, modifier = Modifier.testTag("${tag}RetryRead")) { Text("Try again") }
                }
            }
        }
    }
}
