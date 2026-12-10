package io.github.lingshf.pianocoach.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import io.github.lingshf.pianocoach.practice.TakesState
import pianocoach.score.HandSelection
import pianocoach.take.Take
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The report's quiet take row (docs/ux.md "Record and compare"): Play my take, Compare and ★ Keep. */
@Composable
fun ReportTakeRow(
    take: Take?,
    onPlay: (String) -> Unit,
    onCompare: (String) -> Unit,
    onKeep: (String, Boolean) -> Unit,
) {
    take ?: return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.testTag("reportTakes")) {
        TextButton(onClick = { onPlay(take.id) }, modifier = Modifier.testTag("reportPlayTake")) { Text("Play my take") }
        TextButton(onClick = { onCompare(take.id) }, modifier = Modifier.testTag("reportCompareTake")) { Text("Compare") }
        TextButton(onClick = { onKeep(take.id, !take.kept) }, modifier = Modifier.testTag("reportKeepTake")) {
            Text(if (take.kept) "★ Kept" else "☆ Keep")
        }
    }
}

/** A piece's takes, newest first, each with Play, Compare, Keep, Export and Delete. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TakesList(
    takes: TakesState,
    onPlay: (String) -> Unit,
    onCompare: (String) -> Unit,
    onKeep: (String, Boolean) -> Unit,
    onExport: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.testTag("detail-takes"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Takes", style = MaterialTheme.typography.titleSmall)
        takes.error?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f).testTag("takesError"))
                TextButton(onClick = onDismissError) { Text("OK") }
            }
        }
        if (takes.takes.isEmpty()) {
            Text("Your passes will appear here.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("takesEmpty"))
        }
        takes.takes.forEachIndexed { i, take ->
            if (i > 0) HorizontalDivider()
            Column(Modifier.testTag("take-$i")) {
                Text(takeLabel(take), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.testTag("takeLabel-$i"))
                FlowRow {
                    TextButton(onClick = { onPlay(take.id) }, modifier = Modifier.testTag("takePlay-$i")) { Text("Play") }
                    TextButton(onClick = { onCompare(take.id) }, modifier = Modifier.testTag("takeCompare-$i")) { Text("Compare") }
                    TextButton(onClick = { onKeep(take.id, !take.kept) }, modifier = Modifier.testTag("takeKeep-$i")) {
                        Text(if (take.kept) "Unkeep" else "Keep")
                    }
                    TextButton(onClick = { onExport(take.id) }, modifier = Modifier.testTag("takeExport-$i")) { Text("Export") }
                    TextButton(onClick = { onDelete(take.id) }, modifier = Modifier.testTag("takeDelete-$i")) { Text("Delete") }
                }
            }
        }
    }
}

/** "★ 2026-12-09 14.05 · m. 3–8 · Both hands · Tempo 75% · 92% · 0:34"; a performance's reads "Performance" after its date. */
fun takeLabel(take: Take): String {
    val date = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.ROOT).format(Date(take.recordedAtMs))
    val section = take.section?.let { "m. ${it.from}–${it.to}" } ?: "Whole piece"
    val hands =
        when (take.hands) {
            HandSelection.RIGHT -> "Right hand"
            HandSelection.LEFT -> "Left hand"
            HandSelection.BOTH -> "Both hands"
        }
    val mode = take.tempoPercent?.let { "Tempo $it%" } ?: "Wait"
    val seconds = (take.lengthMs + 500) / 1000
    val length = "%d:%02d".format(Locale.ROOT, seconds / 60, seconds % 60)
    return listOfNotNull("★".takeIf { take.kept }, date, "Performance".takeIf { take.performance }, section, hands, mode, "${take.accuracyPercent}%", length)
        .joinToString(" · ")
}

/** [bytes] written as the MIDI file [name] (replacing the last one), as a content URI other apps can be granted. */
fun midiUri(
    context: Context,
    name: String,
    bytes: ByteArray,
): Uri {
    val dir = File(context.cacheDir, "takes").apply { mkdirs() }
    dir.listFiles()?.forEach { it.delete() }
    val file = File(dir, name).apply { writeBytes(bytes) }
    return FileProvider.getUriForFile(context, "${context.packageName}.files", file)
}

/** Offers [bytes] as the MIDI file [name] through the share sheet. */
fun shareMidi(
    context: Context,
    name: String,
    bytes: ByteArray,
) {
    val uri = midiUri(context, name, bytes)
    val send =
        Intent(Intent.ACTION_SEND)
            .setType("audio/midi")
            .putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_TITLE, name)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, name).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
