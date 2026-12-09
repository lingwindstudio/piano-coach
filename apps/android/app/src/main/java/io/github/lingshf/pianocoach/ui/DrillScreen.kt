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
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.caverock.androidsvg.RenderOptions
import com.caverock.androidsvg.SVG
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.practice.DrillFeedback
import io.github.lingshf.pianocoach.practice.DrillUi
import kotlinx.coroutines.CancellationException
import pianocoach.drill.DrillLevels
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillPrompt
import pianocoach.drill.DrillRecord
import java.util.Locale
import kotlin.math.roundToInt

/** The calm accent and miss colours of the practice screen. */
private const val RIGHT_COLOR = "#2E9E48"
private const val WRONG_COLOR = "#C0463E"

/** "92 % · 1.4 s · Bass": a finished set on Home and in History. */
fun drillLine(record: DrillRecord): String = "${record.accuracyPercent} % · ${seconds(record.medianMs)} · ${DrillLevels.name(record.endLevel)}"

private fun seconds(ms: Long?) = ms?.let { String.format(Locale.US, "%.1f s", it / 1000.0) } ?: "–"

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

/** The note reading drill, full screen like the practice screen (docs/ux.md "Note reading drill"). */
@Composable
fun DrillScreen(
    core: AppCore,
    connection: ConnectionState,
    wide: Boolean,
    compactHeight: Boolean,
) {
    val ui by core.drill.ui.collectAsState()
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
            Text("Note reading", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            AssistChip(
                onClick = {},
                enabled = false,
                label = { Text(DrillLevels.name(ui.level)) },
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
        ui.error?.let { Banner(it, "OK", core.drill::dismissError, tag = "drillError") }
        val summary = ui.summary
        Box(Modifier.weight(1f).fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
            if (summary != null) {
                DrillSummary(summary, onAgain = core::startDrill, onBack = core::back)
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
                        Button(onClick = core::startDrill, modifier = Modifier.testTag("drillTryAgain")) { Text("Try again") }
                    }
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    DrillStaff(
                        ui,
                        onDrawn = core.drill::onDrawn,
                        onFailed = core.drill::onDrawFailed,
                        modifier = Modifier.weight(1f, fill = false).widthIn(max = 520.dp).fillMaxWidth(),
                    )
                    Text(
                        ui.feedback?.playedName?.let { "You played $it" } ?: "",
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
            val pitches = remember(ui.level) { DrillLevels.upTo(ui.level).flatMap { it.pitches } }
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
                PageRenderer.offMain { render(d, css) }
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

private fun render(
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
    onAgain: () -> Unit,
    onBack: () -> Unit,
) {
    Card(Modifier.widthIn(max = 420.dp).fillMaxWidth().testTag("drillSummary")) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Set finished", style = MaterialTheme.typography.titleLarge)
            SummaryRow("Answered", "${record.answered}")
            SummaryRow("Right at the first try", if (record.answered == 0) "–" else "${record.accuracyPercent} %")
            SummaryRow("Median time", seconds(record.medianMs))
            SummaryRow("Level reached", DrillLevels.name(record.endLevel))
            val missed = record.mostMissed(3)
            if (missed.isNotEmpty()) {
                HorizontalDivider()
                Text("Missed most", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(missed.joinToString("   ") { (note, n) -> "$note · $n" }, modifier = Modifier.testTag("drillMissed"))
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                OutlinedButton(onClick = onBack, modifier = Modifier.testTag("drillBack")) { Text("Back") }
                Button(onClick = onAgain, modifier = Modifier.testTag("drillAgain")) { Text("Again") }
            }
        }
    }
}

@Composable
private fun SummaryRow(
    label: String,
    value: String,
) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.titleMedium)
    }
}

/** Home's Note reading card: the last set and Start a set. */
@Composable
fun DrillCard(
    last: DrillRecord?,
    onStart: () -> Unit,
) {
    Card(Modifier.fillMaxWidth().testTag("drillCard")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Note reading", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                last?.let(::drillLine) ?: "One minute of single notes and chords to read and play.",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("drillLast"),
            )
            OutlinedButton(onClick = onStart, modifier = Modifier.testTag("startDrill")) { Text("Start a set") }
        }
    }
}
