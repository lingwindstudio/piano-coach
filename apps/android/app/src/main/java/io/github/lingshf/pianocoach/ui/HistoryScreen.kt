package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import pianocoach.practice.HistoryEntry
import pianocoach.practice.MeasureErrors
import pianocoach.practice.PracticeHistory
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import java.text.DateFormat
import java.util.Date

/** How many recent sessions the screen lists; older ones still count for the best results. */
const val RECENT_SESSIONS = 50

/**
 * Practice history of one score (AN10): best accuracy per section and hands, then the recent
 * sessions, each removable, and Clear all (confirmed). Everything stays on the device.
 */
@Composable
fun HistoryScreen(
    scoreTitle: String,
    scoreId: String,
    entries: List<HistoryEntry>,
    error: String?,
    hotspots: List<MeasureErrors>,
    canPractiseHotspots: Boolean,
    onPractiseHotspots: () -> Unit,
    onDelete: (String) -> Unit,
    onClearAll: () -> Unit,
    onDismissError: () -> Unit,
    onClose: () -> Unit,
    /** The ids of the piece's takes that exist now: a performance's entry offers Play for its own (ux.md "Performance"). */
    takeIds: Set<String> = emptySet(),
    onPlayTake: (String) -> Unit = {},
) {
    val sessions = remember(entries, scoreId) { PracticeHistory.forScore(entries, scoreId) }
    val best = remember(entries, scoreId) { PracticeHistory.bestBySection(entries, scoreId) }
    var confirmClear by remember { mutableStateOf(false) }
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().testTag("history")) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("History: $scoreTitle", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = { confirmClear = true }, enabled = sessions.isNotEmpty(), modifier = Modifier.testTag("historyClearAll")) {
                        Text("Clear all")
                    }
                    TextButton(onClick = onClose) { Text("Close") }
                }
                Text(
                    "Finished sessions are kept on this device only.",
                    style = MaterialTheme.typography.bodySmall,
                )
                error?.let {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(it, color = Color(0xFFC62828), modifier = Modifier.weight(1f).testTag("historyError"))
                        TextButton(onClick = onDismissError) { Text("OK") }
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                if (sessions.isEmpty()) {
                    Text("No finished sessions yet. Finish a section to see it here.", modifier = Modifier.testTag("historyEmpty"))
                    return@Column
                }
                LazyColumn(Modifier.fillMaxWidth().testTag("historyList"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (hotspots.isNotEmpty()) {
                        item {
                            Text("Most mistakes", style = MaterialTheme.typography.titleMedium)
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(hotspotsLabel(hotspots), Modifier.weight(1f).testTag("historyHotspots"))
                                if (canPractiseHotspots) {
                                    OutlinedButton(onClick = onPractiseHotspots, modifier = Modifier.testTag("historyPractiseHotspots")) {
                                        Text("Practise these measures")
                                    }
                                }
                            }
                            HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        }
                    }
                    item { Text("Best by section", style = MaterialTheme.typography.titleMedium) }
                    items(best, key = { "best:${it.section}:${it.hands}" }) { b ->
                        Row(Modifier.fillMaxWidth().testTag("best:${sectionLabel(b.section)}:${b.hands}")) {
                            Text("${sectionLabel(b.section)} · ${handsLabel(b.hands)}", Modifier.weight(1f))
                            Text("${percent(b.best.accuracy)} best · ${b.sessions} ${if (b.sessions == 1) "session" else "sessions"}")
                        }
                    }
                    item {
                        HorizontalDivider(Modifier.padding(vertical = 8.dp))
                        Text("Recent sessions", style = MaterialTheme.typography.titleMedium)
                    }
                    items(sessions.take(RECENT_SESSIONS), key = { it.id }) { e ->
                        Row(Modifier.fillMaxWidth().testTag("session:${e.id}"), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                val performance = if (e.performance) " · Performance" else ""
                                Text(
                                    "${dateFormat.format(Date(e.finishedAtMs))}$performance · ${sectionLabel(e.section)} · ${handsLabel(e.hands)}",
                                    modifier = Modifier.testTag("sessionTitle:${e.id}"),
                                )
                                val t = e.timing
                                val result =
                                    if (e.rhythm && t != null) {
                                        "Rhythm ${e.tempoPercent}% · on time ${t.onTime} · early ${t.early} · late ${t.late} · missed ${t.missed}"
                                    } else if (e.tempoPercent != null && t != null) {
                                        "Tempo ${e.tempoPercent}% · on time ${t.onTime} · early ${t.early} · late ${t.late} · missed ${t.missed}"
                                    } else {
                                        "Wait · ${e.passes} ${if (e.passes == 1) "pass" else "passes"} · " +
                                            "goal ${e.goal}${if (e.goalReached) " reached" else ""}"
                                    }
                                val evenness = e.evenness?.let { " · evenness ±$it ms" }.orEmpty()
                                Text(
                                    "Accuracy ${percent(e.accuracy)} · $result$evenness · ${e.wrongNotes} wrong · ${duration(e.durationMs)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.testTag("sessionResult:${e.id}"),
                                )
                            }
                            e.takeId?.takeIf { it in takeIds }?.let { take ->
                                TextButton(onClick = { onPlayTake(take) }, modifier = Modifier.testTag("playSessionTake:${e.id}")) { Text("Play") }
                            }
                            TextButton(onClick = { onDelete(e.id) }, modifier = Modifier.testTag("deleteSession:${e.id}")) { Text("Delete") }
                        }
                    }
                }
            }
        }
        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text("Clear history?") },
                text = { Text("Remove all ${sessions.size} saved sessions of $scoreTitle? This cannot be undone.") },
                confirmButton = {
                    TextButton(onClick = {
                        confirmClear = false
                        onClearAll()
                    }, modifier = Modifier.testTag("historyClearConfirm")) { Text("Clear all") }
                },
                dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
            )
        }
    }
}

private fun sectionLabel(s: Section?) = s?.let { if (it.from == it.to) "m.${it.from}" else "m.${it.from}–${it.to}" } ?: "Whole score"

private fun handsLabel(h: HandSelection) =
    when (h) {
        HandSelection.RIGHT -> "right hand"
        HandSelection.LEFT -> "left hand"
        HandSelection.BOTH -> "both hands"
    }

private fun percent(a: Double) = "%.0f%%".format(a * 100)

/** A practice duration: m:ss under an hour, h:mm:ss from one hour (1:07:22). */
internal fun duration(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
