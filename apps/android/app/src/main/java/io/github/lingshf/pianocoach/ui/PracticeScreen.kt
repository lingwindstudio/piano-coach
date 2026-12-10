package io.github.lingshf.pianocoach.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.score.LibraryAssets
import io.github.lingshf.pianocoach.score.ScoreInfo
import pianocoach.practice.NoteResult
import pianocoach.practice.TempoResult
import pianocoach.score.FingeringDisplay
import pianocoach.score.HandSelection

/** The sheets the practice screen opens over the score. */
private enum class PracticeSheet { NONE, SETTINGS, PIANO }

/**
 * The practice shortcut for a hardware key (docs/ux.md "Practice screen"): Space play/pause, R
 * restart, D demo, H hands, [ ] section, Esc back, and + / - zoom. None with Ctrl, Alt or Meta held.
 */
fun practiceShortcut(event: KeyEvent): PracticeShortcut? {
    if (event.type != KeyEventType.KeyDown || event.isCtrlPressed || event.isAltPressed || event.isMetaPressed) return null
    return when (event.key) {
        Key.Spacebar -> PracticeShortcut.PLAY_PAUSE
        Key.R -> PracticeShortcut.RESTART
        Key.D -> PracticeShortcut.DEMO
        Key.H -> PracticeShortcut.HANDS
        Key.LeftBracket -> PracticeShortcut.PREVIOUS_SECTION
        Key.RightBracket -> PracticeShortcut.NEXT_SECTION
        Key.Escape -> PracticeShortcut.BACK
        Key.Plus, Key.Equals, Key.NumPadAdd -> PracticeShortcut.ZOOM_IN
        Key.Minus, Key.NumPadSubtract -> PracticeShortcut.ZOOM_OUT
        else -> null
    }
}

/** "Right · 75 % · m. 5–12": the practice settings in one line, for the practice screen's summary chip. */
fun settingsSummary(state: AppUiState): String {
    val hands =
        when {
            state.mode == PracticeMode.TEMPO && state.rhythm -> "Rhythm"
            state.mode == PracticeMode.WAIT && state.handsInTurn -> "In turn"
            state.hands == HandSelection.RIGHT -> "Right"
            state.hands == HandSelection.LEFT -> "Left"
            else -> "Both"
        }
    val mode = if (state.mode == PracticeMode.TEMPO) "${state.tempoPercent} %" else "Wait"
    val section = state.section?.let { "m. ${it.from}–${it.to}" } ?: "All"
    return "$hands · $mode · $section"
}

/**
 * The focused practice screen of docs/ux.md: a 48 dp top bar, the score filling the rest, the
 * on-screen keyboard when no piano is connected, and a 56 dp transport. Settings, the piano and the
 * debug fake piano open in bottom sheets. With little height (a phone in landscape) both bars share one row.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PracticeScreen(
    core: AppCore,
    state: AppUiState,
    fakePiano: FakePiano?,
    input: @Composable (Modifier) -> Unit,
    connection: ConnectionState,
    onReconnect: (() -> Unit)?,
    onHistory: (ScoreInfo) -> Unit,
    wide: Boolean,
    compactHeight: Boolean,
    widthDp: Int,
) {
    val view by core.practice.view.collectAsState()
    val tempoView by core.tempo.view.collectAsState()
    val tempoMode = state.mode == PracticeMode.TEMPO
    val current = if (tempoMode) tempoView?.nextEvent?.takeIf { tempoView?.started == true } else view?.current
    val matchedPitches = if (tempoMode) tempoView?.matchedPitches.orEmpty() else view?.matchedPitches.orEmpty()
    // A performance shows the cursor only: no grade, wrong-note or timing marks while playing (ux.md "Performance").
    val performance = state.performance
    val currentIds = if (state.demoPlaying) emptyList() else current?.noteIds.orEmpty()
    val matchedIds = if (performance != null) emptyList() else currentIds.filter { state.pitches[it] in matchedPitches }
    val highlight =
        remember(currentIds, matchedIds, state.demoHighlight) {
            Highlight(currentIds - matchedIds.toSet(), matchedIds, state.demoHighlight)
        }
    val allPitches = remember(state.pitches) { state.pitches.values.toSet() }
    val demoPitches = state.demoHighlight.mapNotNull { state.pitches[it] }.toSet()
    val rhythm = tempoMode && state.rhythm
    val wrong =
        if (state.demoPlaying || rhythm || performance != null) {
            null
        } else if (tempoMode) {
            tempoView?.takeIf { it.lastResult == TempoResult.WRONG }?.lastPlayed
        } else {
            view?.takeIf { it.lastResult == NoteResult.WRONG }?.lastPlayed
        }
    val selected = state.selected
    val connected = connection is ConnectionState.Connected
    // The keyboard is shown without a piano and hidden with one, until the player toggles it.
    var keyboardChoice by rememberSaveable(connected) { mutableStateOf<Boolean?>(null) }
    val showKeyboard = if (performance != null) !connected else keyboardChoice ?: !connected
    var sheet by rememberSaveable { mutableStateOf(PracticeSheet.NONE) }
    var confirmEnd by rememberSaveable { mutableStateOf(false) }
    if (performance?.begun != true) confirmEnd = false

    val paused = if (tempoMode) tempoView?.paused == true else view?.paused == true
    val canPause =
        !state.demoPlaying &&
            if (tempoMode) tempoView?.let { it.started && !it.finished } == true else view?.finished == false

    val performanceBar: @Composable RowScope.() -> Unit = {
        if (performance?.begun != true) {
            IconButton(onClick = core::back, modifier = Modifier.testTag("back")) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
        Text(
            selected?.piece?.title?.inLanguage(LibraryAssets.chinese) ?: selected?.title.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).testTag("practiceTitle"),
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
        if (performance?.begun == true) {
            TextButton(onClick = { confirmEnd = true }, modifier = Modifier.testTag("performanceEnd")) { Text("End") }
        }
    }
    val topBar: @Composable RowScope.() -> Unit = {
        IconButton(onClick = core::back, modifier = Modifier.testTag("back")) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
        }
        Text(
            selected?.piece?.title?.inLanguage(LibraryAssets.chinese) ?: selected?.title.orEmpty(),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(if (compactHeight) 0.6f else 1f).testTag("practiceTitle"),
        )
        AssistChip(
            onClick = {
                core.pausePractice()
                sheet = PracticeSheet.SETTINGS
            },
            label = { Text(settingsSummary(state), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 200.dp)) },
            modifier = Modifier.padding(horizontal = 4.dp).testTag("settingsChip"),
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
        PracticeMenu(
            canReport = if (tempoMode) tempoView != null else view != null,
            canHistory = selected != null,
            onReport = core::showReport,
            onHistory = { selected?.let(onHistory) },
            onPiano = { sheet = PracticeSheet.PIANO },
            fingering = state.fingering,
            onFingering = core::setFingering,
        )
    }
    val transport: @Composable RowScope.() -> Unit = {
        if (tempoMode && tempoView?.started != true) {
            FilledIconButton(
                onClick = core::startTempo,
                enabled = tempoView != null && !state.demoPlaying,
                modifier = Modifier.testTag("tempoStart"),
            ) { Icon(Icons.Filled.PlayArrow, contentDescription = "Start") }
        } else {
            FilledIconButton(onClick = core::togglePause, enabled = canPause, modifier = Modifier.testTag("pause")) {
                Icon(if (paused) Icons.Filled.PlayArrow else PauseIcon, contentDescription = if (paused) "Resume" else "Pause")
            }
        }
        IconButton(onClick = core::restartPractice, modifier = Modifier.testTag("restart")) {
            Icon(Icons.Filled.Refresh, contentDescription = "Restart")
        }
        TransportStatus(
            view,
            tempoView,
            tempoMode,
            state.demoPlaying,
            state.demoOnPiano,
            Modifier.weight(1f).padding(horizontal = 8.dp),
            rhythm = rhythm,
            ladder = state.ladder,
            countIn = state.countIn,
            playing = state.playing,
        )
        IconButton(onClick = core::toggleDemo, modifier = Modifier.testTag("demo")) {
            Icon(
                if (state.demoPlaying) StopIcon else HeadphonesIcon,
                contentDescription = if (state.demoPlaying) "Stop listening" else "Listen",
            )
        }
        IconToggleButton(
            checked = showKeyboard,
            onCheckedChange = { keyboardChoice = it },
            modifier = Modifier.testTag("keyboardToggle"),
        ) { Icon(KeyboardIcon, contentDescription = if (showKeyboard) "Hide keyboard" else "Show keyboard") }
        ZoomMenu(state.zoom, core::setZoom)
    }

    val keys = remember { FocusRequester() }
    LaunchedEffect(Unit) { keys.requestFocus() }
    Column(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { e -> practiceShortcut(e)?.let(core::shortcut) == true }
            .focusRequester(keys)
            .focusable()
            .testTag("practiceScreen"),
    ) {
        if (performance != null) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(end = 4.dp)
                    .testTag("practiceTopBar"),
                verticalAlignment = Alignment.CenterVertically,
            ) { performanceBar() }
        } else if (compactHeight) {
            Row(Modifier.fillMaxWidth().height(48.dp).testTag("practiceTopBar"), verticalAlignment = Alignment.CenterVertically) {
                topBar()
                transport()
            }
        } else {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .padding(end = 4.dp)
                    .testTag("practiceTopBar"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                topBar()
            }
        }
        PracticeBanners(core, state, connection, onReconnect = onReconnect ?: { sheet = PracticeSheet.PIANO })
        if (performance?.stopped == true) {
            Banner("The performance stopped. Nothing was saved.", tag = "performanceStopped")
        }
        if (rhythm) {
            Text(
                "Tap the rhythm on any key",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp).testTag("rhythmHint"),
            )
        }
        Box(Modifier.weight(1f).fillMaxWidth().testTag("practiceScore")) {
            ScoreView(
                state.pages,
                state.engraving,
                highlight,
                state.followMeasure,
                state.following,
                onUserScroll = core::pauseFollow,
                onFollow = core::resumeFollow,
                onViewport = { w, h -> core.setViewport(w, h, verovioScaleFor(widthDp)) },
                modifier = Modifier.fillMaxSize(),
                onPageError = core::pageFailed,
                zoom = state.zoom,
                onZoom = core::setZoom,
                showZoom = false,
                onNoteTap = if (state.showFingering && !state.demoPlaying && performance == null) core::onNoteTapped else null,
            )
            if (state.loading) CircularProgressIndicator(Modifier.align(Alignment.Center))
            selected?.attribution?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodySmall,
                    modifier =
                        Modifier
                            .align(Alignment.BottomStart)
                            .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.85f))
                            .padding(4.dp)
                            .testTag("attribution"),
                )
            }
        }
        if (showKeyboard) {
            PianoKeyboard(
                range = keyboardRangeFor(allPitches, if (wide) 4 else 2),
                expected =
                    if (state.demoPlaying) {
                        demoPitches
                    } else if (rhythm || performance != null) {
                        emptySet()
                    } else {
                        current?.pitches?.toSet().orEmpty()
                    },
                matched = if (rhythm || performance != null) emptySet() else matchedPitches,
                wrong = wrong,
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
        if (performance != null && !performance.begun) {
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 16.dp)
                    .testTag("performanceReady"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    when {
                        performance.readFailed -> "Your settings for this piece could not be read."
                        performance.reading -> "Reading your settings…"
                        else -> performance.line
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).testTag("performanceLine"),
                )
                if (performance.readFailed) {
                    TextButton(onClick = core::back, modifier = Modifier.testTag("performanceReadBack")) { Text("Back") }
                    Button(onClick = core::retryPerformanceSettings, modifier = Modifier.testTag("performanceRetry")) { Text("Try again") }
                } else {
                    Button(
                        onClick = core::beginPerformance,
                        enabled = tempoView != null && !state.loading && !performance.reading,
                        modifier = Modifier.testTag("performanceBegin"),
                    ) { Text("Begin") }
                }
            }
        } else if (performance == null && !compactHeight) {
            HorizontalDivider()
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(56.dp)
                    .padding(horizontal = 8.dp)
                    .testTag("practiceTransport"),
                verticalAlignment = Alignment.CenterVertically,
            ) { transport() }
        }
    }

    if (confirmEnd) {
        // Playing goes on while this shows: a performance never pauses.
        AlertDialog(
            onDismissRequest = { confirmEnd = false },
            text = { Text("End the performance? It will not be saved.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmEnd = false
                    core.endPerformance()
                }, modifier = Modifier.testTag("performanceEndConfirm")) { Text("End") }
            },
            dismissButton = {
                TextButton(onClick = { confirmEnd = false }, modifier = Modifier.testTag("performanceKeepPlaying")) { Text("Keep playing") }
            },
        )
    }

    if (sheet != PracticeSheet.NONE) {
        val close = { sheet = PracticeSheet.NONE }
        ModalBottomSheet(
            onDismissRequest = close,
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            modifier = Modifier.testTag(if (sheet == PracticeSheet.SETTINGS) "practiceSheet" else "practiceTools"),
        ) {
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (sheet == PracticeSheet.SETTINGS) {
                    PracticeSettingsCard(core, state, Modifier.fillMaxWidth(), tagPrefix = "practice")
                } else {
                    input(Modifier.fillMaxWidth())
                    fakePiano?.let { FakePianoPanel(it, core, Modifier.fillMaxWidth()) }
                }
                TextButton(onClick = close, modifier = Modifier.align(Alignment.End).testTag("sheetDone")) { Text("Done") }
            }
        }
    }
}

/** The top bar's ⋯: the report, the piece's history and the piano (with the fake piano in debug builds). */
@Composable
private fun PracticeMenu(
    canReport: Boolean,
    canHistory: Boolean,
    onReport: () -> Unit,
    onHistory: () -> Unit,
    onPiano: () -> Unit,
    fingering: FingeringDisplay,
    onFingering: (FingeringDisplay) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.testTag("practiceMenu")) {
            Icon(Icons.Filled.MoreVert, contentDescription = "More")
        }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Report") }, enabled = canReport, onClick = {
                open = false
                onReport()
            }, modifier = Modifier.testTag("reportButton"))
            DropdownMenuItem(text = { Text("Practice history") }, enabled = canHistory, onClick = {
                open = false
                onHistory()
            }, modifier = Modifier.testTag("openHistory"))
            DropdownMenuItem(text = { Text("Piano") }, onClick = {
                open = false
                onPiano()
            }, modifier = Modifier.testTag("practicePiano"))
            for (choice in FingeringDisplay.entries) {
                DropdownMenuItem(
                    text = { Text("Fingering: ${choice.label}") },
                    onClick = {
                        open = false
                        onFingering(choice)
                    },
                    trailingIcon = { RadioButton(selected = choice == fingering, onClick = null) },
                    modifier = Modifier.testTag("practiceFingering-${choice.name}"),
                )
            }
        }
    }
}

/** The transport's ⋯: the zoom steps, kept out of the score. */
@Composable
private fun ZoomMenu(
    zoom: Int,
    onZoom: (Int) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            modifier = Modifier.testTag("zoomMenu").semantics { contentDescription = "Zoom $zoom percent" },
        ) { Text("$zoom%") }
        DropdownMenu(open, onDismissRequest = { open = false }) {
            ZoomBar(zoom, onZoom)
        }
    }
}

/** Errors and notices over the score; each one goes away when it is resolved or dismissed. */
@Composable
private fun PracticeBanners(
    core: AppCore,
    state: AppUiState,
    connection: ConnectionState,
    onReconnect: () -> Unit,
) {
    if (connection is ConnectionState.Lost) {
        Banner(
            // A performance is not paused but stopped; its own notice says so.
            if (state.performance != null) "${connection.name} was disconnected." else "${connection.name} was disconnected. Practice is paused.",
            action = "Reconnect",
            onAction = onReconnect,
            tag = "pianoBanner",
            actionTag = "bannerReconnect",
        )
    }
    state.audioError?.let { Banner(it, tag = "audioError") }
    state.pianoError?.let { Banner(it, tag = "piano-error") }
    state.pianoStuckNotes?.let { Banner(it, "Dismiss", core::dismissStuckNotes, tag = "piano-stuck-notes", actionTag = "piano-stuck-dismiss") }
    state.error?.let { Banner(it, tag = "practice-error") }
    state.importError?.let { Banner(it, "OK", core::dismissImportError, tag = "importError") }
    state.fingeringError?.let { Banner(it, "OK", core::dismissFingeringError, tag = "fingeringError") }
    state.fingerPick?.let { FingerPicker(it, core::setFinger, core::dismissFingerPick) }
}

/** The finger for a tapped note (docs/fingering.md): 1–5, none, or back to the score's or the suggested one. */
@Composable
private fun FingerPicker(
    pick: FingerPick,
    onFinger: (Int?) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Finger for ${pick.note.pitch}") },
        text = {
            Column {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    for (f in 1..5) {
                        val shown = pick.note.shown == f
                        if (shown) {
                            Button(onClick = { onFinger(f) }, modifier = Modifier.testTag("finger-$f")) { Text("$f") }
                        } else {
                            OutlinedButton(onClick = { onFinger(f) }, modifier = Modifier.testTag("finger-$f")) { Text("$f") }
                        }
                    }
                }
                TextButton(onClick = { onFinger(0) }, modifier = Modifier.testTag("fingerNone")) { Text("No finger") }
                TextButton(onClick = { onFinger(null) }, enabled = pick.marked, modifier = Modifier.testTag("fingerReset")) {
                    Text("Use the score's or suggested finger")
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss, modifier = Modifier.testTag("fingerCancel")) { Text("Cancel") } },
        modifier = Modifier.testTag("fingerPicker"),
    )
}

/** A one-line notice with an optional action; the text node carries [tag]. */
@Composable
fun Banner(
    text: String,
    action: String? = null,
    onAction: () -> Unit = {},
    tag: String = "banner",
    actionTag: String = "$tag-action",
) {
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).testTag(tag),
            )
            if (action != null) TextButton(onClick = onAction, modifier = Modifier.testTag(actionTag)) { Text(action) }
        }
    }
}

private fun icon(
    name: String,
    path: String,
): ImageVector =
    ImageVector
        .Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(path), fill = SolidColor(Color.Black))
        .build()

// Material Symbols paths (Apache 2.0), drawn here so the app keeps to the core icon set.
private val PauseIcon = icon("Pause", "M6,19h4V5H6v14zM14,5v14h4V5h-4z")
private val StopIcon = icon("Stop", "M6,6h12v12H6z")
private val HeadphonesIcon =
    icon(
        "Headphones",
        "M12,1c-4.97,0 -9,4.03 -9,9v7c0,1.66 1.34,3 3,3h3v-8H5v-2c0,-3.87 3.13,-7 7,-7s7,3.13 7,7v2h-4v8h3c1.66,0 3,-1.34 3,-3v-7c0,-4.97 -4.03,-9 -9,-9z",
    )
internal val KeyboardIcon =
    icon(
        "Keyboard",
        "M20,5H4c-1.1,0 -1.99,0.9 -1.99,2L2,17c0,1.1 0.9,2 2,2h16c1.1,0 2,-0.9 2,-2V7c0,-1.1 -0.9,-2 -2,-2zM11,8h2v2h-2V8zM11,11h2v2h-2v-2z" +
            "M8,8h2v2H8V8zM8,11h2v2H8v-2zM7,13H5v-2h2v2zM7,10H5V8h2v2zM16,17H8v-2h8v2zM16,13h-2v-2h2v2zM16,10h-2V8h2v2z" +
            "M19,13h-2v-2h2v2zM19,10h-2V8h2v2z",
    )
