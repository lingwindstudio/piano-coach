package io.github.lingshf.pianocoach.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.MidiInput

/** Root screen bound to the app's [AppViewModel]. */
@Composable
fun PianoCoachApp(
    vm: AppViewModel,
    requestBluetooth: (onGranted: () -> Unit) -> Unit,
) {
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let(vm::importScore) }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> uri?.let(vm::setPrivateFolder) }
    PianoCoachScreen(
        vm.core,
        vm.midi,
        vm.fakePiano,
        onImport = { importer.launch(ScoreImportTypes) },
        onScan = { requestBluetooth { vm.scanBluetooth() } },
        onPickPrivateFolder = { folderPicker.launch(null) },
        onRemovePrivateFolder = vm::removePrivateFolder,
    )
}

/**
 * The app: top-level screens in a navigation shell (docs/ux.md "Navigation") and the full-screen
 * practice screen. [fakePiano] (debug builds and tests) adds a panel that plays the simulated piano.
 */
@Composable
fun PianoCoachScreen(
    core: AppCore,
    midi: MidiInput,
    fakePiano: FakePiano?,
    onImport: () -> Unit,
    onScan: () -> Unit,
    onPickPrivateFolder: (() -> Unit)? = null,
    onRemovePrivateFolder: () -> Unit = { core.setPrivateFolder(null) },
) {
    val state by core.ui.collectAsState()
    val profiles by core.profiles.collectAsState()
    val active = profiles.list?.active
    val sources by midi.sources.collectAsState()
    val connection by midi.state.collectAsState()
    val scanning by midi.scanning.collectAsState()
    val scanError by midi.scanError.collectAsState()
    val history by core.history.collectAsState()
    val takes by core.takes.collectAsState()
    val drillSets by core.drill.sets.collectAsState()
    val keySets by core.keys.sets.collectAsState()
    val drillRead by core.drill.historyRead.collectAsState()
    val keysRead by core.keys.historyRead.collectAsState()
    val earSets by core.ear.sets.collectAsState()
    val earRead by core.ear.historyRead.collectAsState()
    val intervalSets by core.intervals.sets.collectAsState()
    val intervalRead by core.intervals.historyRead.collectAsState()

    val context = LocalContext.current
    val licenseDocs = remember(context) { LicenseDocs(context.assets) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    var historyScore by rememberSaveable { mutableStateOf<String?>(null) }
    var historyTitle by rememberSaveable { mutableStateOf("") }
    var historyPractisedSeen by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(state.historyPractised) {
        if (state.historyPractised != historyPractisedSeen) {
            historyPractisedSeen = state.historyPractised
            historyScore = null
        }
    }

    val inputPanel = @Composable { m: Modifier ->
        InputSourcePanel(
            sources,
            connection,
            scanning,
            scanError,
            midi.available,
            onConnect = midi::connect,
            onDisconnect = midi::disconnect,
            onScan = onScan,
            modifier = m,
        )
    }
    val reconnect =
        when (val c = connection) {
            is ConnectionState.Lost -> sources.firstOrNull { it.name == c.name }
            is ConnectionState.Failed -> sources.firstOrNull { it.name == c.name }
            else -> null
        }?.let { s -> { midi.connect(s) } }
    val pianoPill = @Composable { compact: Boolean ->
        PianoPill(connection, reconnect, midi::disconnect, onSettings = { core.navigate(Screen.SETTINGS) }, compact = compact)
    }

    LaunchedEffect(connection) {
        when (connection) {
            is ConnectionState.Lost -> core.pianoLost()
            is ConnectionState.Connected -> core.pianoBack()
            else -> {}
        }
    }
    val importBanner = @Composable {
        state.importError?.let { Banner(it, "OK", core::dismissImportError, tag = "importError") }
    }

    PianoCoachTheme {
        Surface(Modifier.fillMaxSize()) {
            if (active == null) {
                Box(Modifier.safeDrawingPadding()) { ProfilePicker(profiles, onPick = core::selectProfile, onManage = core::openProfiles) }
            } else {
                BackHandler(enabled = state.screen != Screen.HOME) { core.back() }
                BoxWithConstraints(Modifier.safeDrawingPadding()) {
                    val rail = maxWidth >= RailWidth
                    val wide = maxWidth >= 840.dp
                    if (state.screen == Screen.PRACTICE) {
                        PracticeScreen(
                            core,
                            state,
                            fakePiano,
                            input = inputPanel,
                            connection = connection,
                            onReconnect = reconnect,
                            onHistory = { info ->
                                historyScore = AppCore.historyId(info)
                                historyTitle = info.title
                            },
                            wide = wide,
                            compactHeight = maxHeight < 480.dp,
                            widthDp = maxWidth.value.toInt(),
                        )
                    } else if (state.screen == Screen.DRILL) {
                        DrillScreen(core, connection, wide = wide, compactHeight = maxHeight < 480.dp)
                    } else if (state.screen == Screen.KEYS) {
                        DrillScreen(core, connection, wide = wide, compactHeight = maxHeight < 480.dp, drill = core.keys)
                    } else if (state.screen == Screen.EAR) {
                        EarScreen(core, connection, wide = wide, compactHeight = maxHeight < 480.dp)
                    } else if (state.screen == Screen.INTERVALS) {
                        IntervalScreen(core, connection, wide = wide, compactHeight = maxHeight < 480.dp)
                    } else if (state.screen == Screen.SCALES) {
                        NavigationShell(Screen.HOME, rail, core::navigate) { m ->
                            ScalesScreen(
                                history,
                                state.scaleOctaves,
                                onOctaves = core::setScaleOctaves,
                                onOpen = core::openScale,
                                onBack = core::back,
                                modifier = m,
                            )
                        }
                    } else if (state.screen == Screen.DETAIL) {
                        NavigationShell(state.detailBack, rail, core::navigate) { m ->
                            Column(m) {
                                importBanner()
                                PieceDetailScreen(
                                    core,
                                    state,
                                    history,
                                    pianoPill = { pianoPill(!rail) },
                                    onHistory = { info ->
                                        historyScore = AppCore.historyId(info)
                                        historyTitle = info.title
                                    },
                                    wide = wide,
                                    modifier = Modifier.weight(1f).fillMaxWidth(),
                                    takes = takes,
                                    onExportTake = { id -> core.exportTake(id)?.let { (name, bytes) -> shareMidi(context, name, bytes) } },
                                )
                            }
                        }
                    } else {
                        NavigationShell(state.screen, rail, core::navigate) { m ->
                            Column(m) {
                                val title =
                                    when (state.screen) {
                                        Screen.LIBRARY -> "Library"
                                        Screen.HISTORY -> "History"
                                        Screen.SETTINGS -> "Settings"
                                        else -> "Piano Coach"
                                    }
                                ScreenHeader(title) {
                                    TopActions(
                                        active,
                                        piano = { pianoPill(!rail) },
                                        onSwitchProfile = core::showProfilePicker,
                                        onSettings = { core.navigate(Screen.SETTINGS) }.takeIf { state.screen != Screen.SETTINGS },
                                    )
                                }
                                importBanner()
                                val body = Modifier.weight(1f).fillMaxWidth()
                                when (state.screen) {
                                    Screen.LIBRARY ->
                                        LibraryScreen(
                                            state.scores,
                                            state.library,
                                            state.libraryFilter,
                                            history,
                                            state.selected,
                                            onFilter = core::setLibraryFilter,
                                            onOpen = core::openPiece,
                                            onClose = {},
                                            privateFolder = state.privateFolder,
                                            onPickPrivateFolder = onPickPrivateFolder,
                                            onRemovePrivateFolder = onRemovePrivateFolder,
                                            asScreen = true,
                                            onImport = onImport,
                                            modifier = body,
                                        )
                                    Screen.HISTORY ->
                                        HistoryOverview(history, onOpen = { id, t ->
                                            historyScore = id
                                            historyTitle = t
                                        }, modifier = body, drills = drillSets, keys = keySets, ears = earSets, intervals = intervalSets)
                                    Screen.SETTINGS ->
                                        SettingsScreen(
                                            piano = { inputPanel(Modifier.fillMaxWidth()) },
                                            profiles = { ProfilesSettings(profiles, core::showProfilePicker, core::openProfiles) },
                                            onLicenses = { showLicenses = true },
                                            modifier = body,
                                            fingering = state.fingering,
                                            onFingering = core::setFingering,
                                            developer = fakePiano?.let { f -> { FakePianoPanel(f, core, Modifier.fillMaxWidth()) } },
                                        )
                                    else ->
                                        HomeScreen(
                                            state.scores,
                                            history,
                                            state.selected,
                                            onPractise = core::practise,
                                            onLibrary = { core.navigate(Screen.LIBRARY) },
                                            onOpen = core::openPiece,
                                            modifier = body,
                                            lastDrill = drillSets.firstOrNull(),
                                            onStartDrill = core::startDrill,
                                            drillRead = drillRead,
                                            onRetryDrill = { core.drill.retryRead() },
                                            lastKeys = keySets.firstOrNull(),
                                            onStartKeys = core::startKeys,
                                            keysRead = keysRead,
                                            onRetryKeys = { core.keys.retryRead() },
                                            lastEar = earSets.firstOrNull(),
                                            onStartEar = core::startEar,
                                            earRead = earRead,
                                            onRetryEar = { core.ear.retryRead() },
                                            lastInterval = intervalSets.firstOrNull(),
                                            onStartIntervals = core::startIntervals,
                                            intervalRead = intervalRead,
                                            onRetryIntervals = { core.intervals.retryRead() },
                                            onScales = { core.navigate(Screen.SCALES) },
                                        )
                                }
                            }
                        }
                    }
                }
            }
            state.editingDetails?.let { info ->
                ImportDetailsDialog(info, state.library, state.detailsError, onSave = core::saveDetails, onClose = core::closeDetails)
            }
            historyScore?.let { scoreId ->
                HistoryScreen(
                    historyTitle,
                    scoreId,
                    history,
                    state.historyError,
                    hotspots = remember(history, scoreId, state.measures) { core.historyHotspots(scoreId) },
                    canPractiseHotspots =
                        remember(history, scoreId, state.measures, state.scores, state.hands) { core.canPractiseHistoryHotspots(scoreId) },
                    onPractiseHotspots = { core.practiseHistoryHotspots(scoreId) },
                    onDelete = core::deleteHistoryEntry,
                    onClearAll = { core.clearHistory(scoreId) },
                    onDismissError = core::dismissHistoryError,
                    onClose = { historyScore = null },
                    takeIds = if (takes.scoreId == scoreId) takes.takes.map { it.id }.toSet() else emptySet(),
                    onPlayTake = { core.playTake(it) },
                )
            }
            if (showLicenses) {
                val credits = remember(state.scores) { state.scores.mapNotNull { it.piece?.attribution ?: it.attribution }.distinct() }
                LicensesScreen(licenseDocs, onClose = { showLicenses = false }, credits = credits)
            }
            if (profiles.managing) {
                ProfilesDialog(
                    profiles,
                    onAdd = core::addProfile,
                    onUpdate = core::updateProfile,
                    onDelete = core::deleteProfile,
                    onDismissError = core::dismissProfileError,
                    onClose = core::closeProfiles,
                )
            }
            if (state.report != null || state.tempoReport != null) {
                val hotspots = remember(state.report, state.tempoReport, state.measures) { core.reportHotspots() }
                val canPractise = remember(hotspots, state.report, state.hands, state.handsInTurn) { core.hotspotTarget(hotspots, core.reportHands()) != null }
                val lastTake = takes.takes.firstOrNull { it.id == state.lastTakeId }
                val takeRow = @Composable {
                    ReportTakeRow(lastTake, { core.playTake(it) }, core::compareTake, { id, kept -> core.keepTake(id, kept) })
                }
                state.report?.let { r ->
                    ReportScreen(
                        r,
                        state.bestBefore,
                        hotspots,
                        canPractise,
                        core::restartPractice,
                        core::practiseWorstMeasures,
                        core::reportBack,
                        core::dismissReport,
                        takeRow,
                    )
                }
                state.tempoReport?.let { r ->
                    val rhythmRows = remember(r) { core.rhythmRows() }
                    val evenness = remember(r, state.ladderReport) { core.reportEvenness() }
                    val performance = state.performance != null
                    TempoReportScreen(
                        r,
                        state.ladderReport,
                        state.bestBefore,
                        hotspots,
                        canPractise,
                        if (performance) core::performAgain else core::restartPractice,
                        core::practiseWorstMeasures,
                        core::reportBack,
                        // A finished performance has no score to go back to: closing the report leaves it.
                        if (performance) core::reportBack else core::dismissReport,
                        if (rhythmRows != null) ({}) else takeRow,
                        rhythmRows,
                        evenness,
                        performance = performance,
                    )
                }
            }
        }
    }
}

/** MIME types the system picker may report for MusicXML and MXL files. */
private val ScoreImportTypes =
    arrayOf(
        "application/vnd.recordare.musicxml+xml",
        "application/vnd.recordare.musicxml",
        "application/xml",
        "text/xml",
        "application/zip",
        "application/octet-stream",
    )
