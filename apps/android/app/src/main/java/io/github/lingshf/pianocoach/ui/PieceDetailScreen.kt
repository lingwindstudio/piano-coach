package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.github.lingshf.pianocoach.practice.TakesState
import io.github.lingshf.pianocoach.score.LibraryAssets
import io.github.lingshf.pianocoach.score.ScoreInfo
import pianocoach.practice.HistoryEntry
import pianocoach.practice.TempoSession
import pianocoach.score.HandSelection
import pianocoach.score.Scales

/** The tempo presets on the settings card (docs/ux.md "Practice settings"). */
val TempoPresets = listOf(50, 75, 90, 100)

/**
 * A piece's detail (docs/ux.md "Piece detail"): its facts and best stars, a score preview, the
 * practice settings card, **Start** and **Listen**, and a ⋯ menu.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PieceDetailScreen(
    core: AppCore,
    state: AppUiState,
    history: List<HistoryEntry>,
    pianoPill: @Composable () -> Unit,
    onHistory: (ScoreInfo) -> Unit,
    wide: Boolean,
    modifier: Modifier = Modifier,
    takes: TakesState = TakesState(),
    onExportTake: (String) -> Unit = {},
) {
    val info = state.selected ?: return
    val chinese = LibraryAssets.chinese
    val best = history.filter { it.scoreId == AppCore.historyId(info) }.maxOfOrNull { it.stars }
    var menu by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf(false) }
    Column(modifier.fillMaxSize().testTag("detailScreen")) {
        Row(Modifier.fillMaxWidth().height(48.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = core::back, modifier = Modifier.testTag("detail-back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
            Box(Modifier.weight(1f))
            pianoPill()
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.testTag("detail-more")) {
                    Icon(Icons.Filled.MoreVert, contentDescription = "More options")
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(
                        text = { Text("Practice history") },
                        onClick = {
                            menu = false
                            onHistory(info)
                        },
                        modifier = Modifier.testTag("detail-history"),
                    )
                    if (info.imported) {
                        DropdownMenuItem(
                            text = { Text("Edit details") },
                            onClick = {
                                menu = false
                                core.editDetails(info)
                            },
                            modifier = Modifier.testTag("detail-edit"),
                        )
                        DropdownMenuItem(
                            text = { Text("Remove") },
                            onClick = {
                                menu = false
                                confirmRemove = true
                            },
                            modifier = Modifier.testTag("detail-remove"),
                        )
                    }
                }
            }
        }
        val facts = @Composable { m: Modifier ->
            Column(m, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Column { BothTitles(info, MaterialTheme.typography.headlineSmall, MaterialTheme.typography.titleSmall, chinese) }
                // A scale is generated, not a library piece: it has no library facts (ux.md "Scales").
                if (!Scales.isScale(info.asset)) PieceFacts(info, state.library, Modifier.testTag("detail-facts"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Best ", style = MaterialTheme.typography.bodyMedium)
                    if (best == null) Text("not practised yet", style = MaterialTheme.typography.bodyMedium) else StarsRow(best, size = 18)
                }
            }
        }
        val preview = @Composable { m: Modifier ->
            Box(m.testTag("detail-preview")) {
                ScoreView(
                    state.pages.take(1),
                    state.engraving,
                    Highlight(),
                    measure = null,
                    following = true,
                    onUserScroll = {},
                    onFollow = {},
                    onViewport = { _, _ -> },
                    modifier = Modifier.fillMaxSize(),
                    zoom = state.zoom,
                    showZoom = false,
                )
                if (state.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
        }
        val settings = @Composable { m: Modifier -> PracticeSettingsCard(core, state, m) }
        val takesList = @Composable { m: Modifier ->
            TakesList(
                takes,
                onPlay = { core.playTake(it) },
                onCompare = core::compareTake,
                onKeep = { id, kept -> core.keepTake(id, kept) },
                onExport = onExportTake,
                onDelete = core::deleteTake,
                onDismissError = core::dismissTakesError,
                modifier = m,
            )
        }
        val actions = @Composable { m: Modifier ->
            Row(m, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = { core.navigate(Screen.PRACTICE) },
                    enabled = !state.loading && state.error == null,
                    modifier = Modifier.weight(1f).testTag("detail-start"),
                ) { Text("Start") }
                OutlinedButton(
                    onClick = core::listen,
                    enabled = !state.loading && state.error == null,
                    modifier = Modifier.weight(1f).testTag("detail-listen"),
                ) { Text("Listen") }
                // A performance plays the whole piece as on stage (ux.md "Performance"); scales are not performed.
                if (!Scales.isScale(info.asset)) {
                    OutlinedButton(
                        onClick = core::perform,
                        enabled = !state.loading && state.error == null,
                        modifier = Modifier.weight(1f).testTag("detail-perform"),
                    ) { Text("Perform") }
                }
            }
        }
        if (wide) {
            Row(Modifier.weight(1f).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    facts(Modifier.fillMaxWidth())
                    preview(Modifier.fillMaxWidth().height(320.dp))
                    takesList(Modifier.fillMaxWidth())
                }
                Column(
                    Modifier.widthIn(max = 420.dp).weight(1f).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    settings(Modifier.fillMaxWidth())
                    actions(Modifier.fillMaxWidth())
                }
            }
        } else {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                facts(Modifier.fillMaxWidth())
                preview(Modifier.fillMaxWidth().height(200.dp))
                settings(Modifier.fillMaxWidth())
                takesList(Modifier.fillMaxWidth())
            }
            actions(Modifier.fillMaxWidth().padding(16.dp))
        }
        state.error?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
    }
    if (confirmRemove) {
        AlertDialog(
            onDismissRequest = { confirmRemove = false },
            title = { Text("Remove ${info.title}?") },
            text = { Text("The imported copy is deleted from this app. The original file is not changed.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemove = false
                    core.back()
                    core.deleteScore(info)
                }, modifier = Modifier.testTag("detail-remove-confirm")) { Text("Remove") }
            },
            dismissButton = { TextButton(onClick = { confirmRemove = false }) { Text("Cancel") } },
        )
    }
}

/**
 * The practice settings card: hands, section, mode and tempo presets, with **More** for a custom
 * tempo, the clean-pass goal, and the metronome (docs/ux.md "Practice settings").
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PracticeSettingsCard(
    core: AppCore,
    state: AppUiState,
    modifier: Modifier = Modifier,
    tagPrefix: String = "detail",
) {
    var more by rememberSaveable { mutableStateOf(false) }
    val tempoMode = state.mode == PracticeMode.TEMPO
    Card(modifier.testTag("practiceSettings")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Practice settings", style = MaterialTheme.typography.titleMedium)
            Text("Hands", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                // While hands in turn is on the choice is kept but shown as "In turn" (R13.2).
                val inTurn = !tempoMode && state.handsInTurn
                if (inTurn) {
                    FilterChip(
                        selected = true,
                        onClick = { core.setHandsInTurn(false) },
                        label = { Text("In turn") },
                        modifier = Modifier.testTag("$tagPrefix-hands-in-turn"),
                    )
                }
                HandSelection.entries.forEach { h ->
                    FilterChip(
                        selected = !inTurn && state.hands == h,
                        onClick = {
                            if (inTurn) core.setHandsInTurn(false)
                            core.setHands(h)
                        },
                        label = {
                            Text(
                                when (h) {
                                    HandSelection.RIGHT -> "Right"
                                    HandSelection.LEFT -> "Left"
                                    HandSelection.BOTH -> "Both"
                                },
                            )
                        },
                        modifier = Modifier.testTag("$tagPrefix-hands-${h.name.lowercase()}"),
                    )
                }
            }
            Text("Section", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = state.section == null,
                    onClick = { core.setSection(null) },
                    label = { Text("All") },
                    modifier = Modifier.testTag("$tagPrefix-section-all"),
                )
            }
            SectionSteppers(state, core::setSection, onGoal = null)
            Text("Mode", style = MaterialTheme.typography.labelLarge)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = !tempoMode,
                    onClick = { core.setMode(PracticeMode.WAIT) },
                    label = { Text("Wait") },
                    modifier = Modifier.testTag("$tagPrefix-mode-wait"),
                )
                FilterChip(
                    selected = tempoMode,
                    onClick = { core.setMode(PracticeMode.TEMPO) },
                    label = { Text("Tempo") },
                    modifier = Modifier.testTag("$tagPrefix-mode-tempo"),
                )
            }
            Text("Tempo", style = MaterialTheme.typography.labelLarge)
            val current = if (tempoMode) state.tempoPercent else (state.demoTempo * 100).toInt()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TempoPresets.forEach { p ->
                    FilterChip(
                        selected = current == p,
                        onClick = { core.setTempoPreset(p) },
                        label = { Text("$p %") },
                        modifier = Modifier.testTag("$tagPrefix-tempo-$p"),
                    )
                }
            }
            TextButton(onClick = { more = !more }, modifier = Modifier.testTag("$tagPrefix-more-settings")) {
                Text(if (more) "Fewer settings" else "More settings")
            }
            if (more) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Custom tempo (%)", Modifier.weight(1f))
                    Stepper("", current, TempoSession.MIN_PERCENT..TempoSession.MAX_PERCENT, step = 5, tag = "$tagPrefix-tempo") { core.setTempoPreset(it) }
                }
                if (!tempoMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Clean passes to finish", Modifier.weight(1f))
                        Stepper("", state.goal, 1..20, tag = "$tagPrefix-goal", onChange = core::setGoal)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Practise in chunks", Modifier.weight(1f))
                        Switch(checked = state.chunks, onCheckedChange = core::setChunks, modifier = Modifier.testTag("$tagPrefix-chunks"))
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Hands in turn", Modifier.weight(1f))
                        Switch(
                            checked = state.handsInTurn,
                            onCheckedChange = core::setHandsInTurn,
                            modifier = Modifier.testTag("$tagPrefix-hands-in-turn-switch"),
                        )
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Metronome", Modifier.weight(1f))
                    Switch(checked = state.metronome, onCheckedChange = core::setMetronome, modifier = Modifier.testTag("$tagPrefix-metronome"))
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Rhythm only", Modifier.weight(1f))
                    Switch(
                        checked = tempoMode && state.rhythm,
                        onCheckedChange = core::setRhythm,
                        modifier = Modifier.testTag("$tagPrefix-rhythm"),
                    )
                }
                if (tempoMode) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Tempo ladder", Modifier.weight(1f))
                        Switch(checked = state.tempoLadder, onCheckedChange = core::setTempoLadder, modifier = Modifier.testTag("$tagPrefix-ladder"))
                    }
                }
            }
        }
    }
}
