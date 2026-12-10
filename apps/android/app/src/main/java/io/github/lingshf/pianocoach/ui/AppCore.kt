package io.github.lingshf.pianocoach.ui

import io.github.lingshf.pianocoach.history.HistoryStore
import io.github.lingshf.pianocoach.history.MemoryHistoryStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.ProfileStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.playback.DemoPlayer
import io.github.lingshf.pianocoach.playback.DemoSchedule
import io.github.lingshf.pianocoach.playback.DemoStep
import io.github.lingshf.pianocoach.playback.PianoOutput
import io.github.lingshf.pianocoach.playback.Synth
import io.github.lingshf.pianocoach.practice.DrillController
import io.github.lingshf.pianocoach.practice.EarController
import io.github.lingshf.pianocoach.practice.IntervalController
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.practice.TakeShelf
import io.github.lingshf.pianocoach.practice.TakesState
import io.github.lingshf.pianocoach.practice.TempoController
import io.github.lingshf.pianocoach.score.FingeringStore
import io.github.lingshf.pianocoach.score.FingeringView
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.MemoryFingeringStore
import io.github.lingshf.pianocoach.score.PrivateFolderState
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.score.ScorePage
import io.github.lingshf.pianocoach.score.UnreadableFingeringException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import pianocoach.drill.EarDrill
import pianocoach.drill.IntervalDrill
import pianocoach.drill.KeyLevels
import pianocoach.input.KeyEvent
import pianocoach.practice.Evenness
import pianocoach.practice.HandsPlan
import pianocoach.practice.HistoryEntry
import pianocoach.practice.Hotspots
import pianocoach.practice.LadderRecord
import pianocoach.practice.MeasureErrors
import pianocoach.practice.Metronome
import pianocoach.practice.MetronomePlan
import pianocoach.practice.NoteResult
import pianocoach.practice.Performance
import pianocoach.practice.PieceSettings
import pianocoach.practice.PracticeHistory
import pianocoach.practice.PracticeReport
import pianocoach.practice.PracticeSession
import pianocoach.practice.Rhythm
import pianocoach.practice.RhythmMeasure
import pianocoach.practice.Section
import pianocoach.practice.Stars
import pianocoach.practice.TempoLadder
import pianocoach.practice.TempoReport
import pianocoach.practice.TempoSession
import pianocoach.profile.Profile
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.profile.ScoreZoom
import pianocoach.score.ExpectedEvent
import pianocoach.score.FingerMarks
import pianocoach.score.FingeredNote
import pianocoach.score.FingeringDisplay
import pianocoach.score.HandSelection
import pianocoach.score.ImportDetails
import pianocoach.score.LibraryCatalog
import pianocoach.score.LibraryFilter
import pianocoach.score.PerformanceScore
import pianocoach.score.ScaleKey
import pianocoach.score.Scales
import pianocoach.take.Take
import pianocoach.take.TakeEvent
import pianocoach.take.TakeEventKind
import pianocoach.take.TakeMidiFile
import pianocoach.take.TakeRecorder
import pianocoach.take.Takes
import java.io.InputStream
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.roundToInt

/** Wait mode waits for each note (D1–D4); tempo mode plays the section once against the clock (D7). */
enum class PracticeMode { WAIT, TEMPO }

/**
 * Where the player is (docs/ux.md "Navigation"): the top-level destinations, a piece's detail and
 * the practice screen, which is full screen; both go back to where they were opened from.
 */
enum class Screen { HOME, LIBRARY, HISTORY, SETTINGS, DETAIL, PRACTICE, DRILL, KEYS, EAR, INTERVALS, SCALES }

/** The practice screen's hardware-keyboard shortcuts (docs/ux.md "Practice screen"). */
enum class PracticeShortcut { PLAY_PAUSE, RESTART, DEMO, HANDS, PREVIOUS_SECTION, NEXT_SECTION, BACK, ZOOM_IN, ZOOM_OUT }

/** The section moved by its own length within [measures] (the [ and ] shortcuts), keeping its length at the edges. */
fun Section.shifted(
    direction: Int,
    measures: IntRange,
): Section {
    val length = maxOf(0, to - from)
    val span = minOf(length, measures.last - measures.first)
    val start = minOf(measures.last - span, maxOf(measures.first, from + Integer.signum(direction) * (length + 1)))
    return Section(start, start + span)
}

/** Both → right → left → both (the H shortcut). */
fun HandSelection.next(): HandSelection =
    when (this) {
        HandSelection.BOTH -> HandSelection.RIGHT
        HandSelection.RIGHT -> HandSelection.LEFT
        HandSelection.LEFT -> HandSelection.BOTH
    }

data class AppUiState(
    val screen: Screen = Screen.HOME,
    /** The screen the practice screen goes back to. */
    val backTo: Screen = Screen.HOME,
    /** The top-level screen the piece detail goes back to. */
    val detailBack: Screen = Screen.LIBRARY,
    val scores: List<ScoreInfo> = emptyList(),
    /** The library catalog (D12) and what the adult library shows (docs/ux.md "Library"). */
    val library: LibraryCatalog? = null,
    val libraryFilter: LibraryFilter = LibraryFilter(),
    val selected: ScoreInfo? = null,
    val loading: Boolean = true,
    val error: String? = null,
    val audioError: String? = null,
    val importing: Boolean = false,
    val importError: String? = null,
    /** The imported score whose library details are being edited: right after import, prefilled from the file. */
    val editingDetails: ScoreInfo? = null,
    val detailsError: String? = null,
    /** The private scores folder (docs/ux.md), null when none is chosen. */
    val privateFolder: PrivateFolderState? = null,
    val pages: List<ScorePage> = emptyList(),
    /** Counts published engravings: the view redraws (and re-reports) every page of a new one, even one equal to the last. */
    val engraving: Int = 0,
    val pitches: Map<String, Int> = emptyMap(),
    val measures: IntRange? = null,
    /** How often each repeated measure is played (R8.10); empty when the score plays straight through. */
    val repeats: Map<Int, Int> = emptyMap(),
    /** The score has repeats or jumps, so a section may end in a measure numbered before its start (R8.10). */
    val performanceOrder: Boolean = false,
    val hands: HandSelection = HandSelection.BOTH,
    val section: Section? = null,
    val goal: Int = PracticeSession.DEFAULT_GOAL,
    /** The measure the screen follows (AN15): the current notes', or the demo's while it plays. */
    val followMeasure: String? = null,
    /** The score view keeps [followMeasure] and the next system in view; scrolling by hand pauses it. */
    val following: Boolean = true,
    /** The score zoom in percent ([ScoreZoom]), the active profile's own (AN18). */
    val zoom: Int = ScoreZoom.DEFAULT,
    val demoPlaying: Boolean = false,
    /** The demo plays on the connected piano rather than on this device (AN14). */
    val demoOnPiano: Boolean = false,
    /** The connected piano cannot play the demo, or it stopped taking the demo (AN14). */
    val pianoError: String? = null,
    /**
     * Notes the app started on a piano may still sound there: their release did not get through
     * (AN14). It outlives that connection and clears once all notes off reaches that piano again.
     */
    val pianoStuckNotes: String? = null,
    val demoTempo: Double = 1.0,
    val demoHighlight: Set<String> = emptySet(),
    /** What plays when a take is played or compared (AN42): [AppCore.YOUR_TAKE] or [AppCore.DEMO]; null for Listen. */
    val playing: String? = null,
    /** The take of the last pass played on the selected piece in this profile, for the report's Play my take. */
    val lastTakeId: String? = null,
    val report: PracticeReport? = null,
    val historyError: String? = null,
    /** Bumped when History's "Practise these measures" starts practice, so History closes. */
    val historyPractised: Int = 0,
    val mode: PracticeMode = PracticeMode.WAIT,
    /** The Scales screen's Octaves choice (ux.md "Scales"): 1 or 2. */
    val scaleOctaves: Int = 1,
    /** Tempo mode: percent of the marked tempo (R6.1). */
    val tempoPercent: Int = 100,
    /**
     * Metronome (R14), off by default: clicks through a tempo run, and a count-in before a wait-mode
     * session's first pass. It applies at the next start.
     */
    val metronome: Boolean = false,
    /** A wait-mode count-in under way: "Count-in 2/4" (R14.5). */
    val countIn: String? = null,
    val tempoReport: TempoReport? = null,
    /** Tempo mode: the tempo ladder setting (R11), off by default; it applies at the next start. */
    val tempoLadder: Boolean = false,
    /** Practise in chunks (R12), wait mode only; applies at the next start. */
    val chunks: Boolean = false,
    /** Hands in turn (R13), wait mode only, never on with [chunks]; applies at the next start. */
    val handsInTurn: Boolean = false,
    /** Rhythm only (ux.md "Rhythm practice"): tempo mode where any key is a tap; ladder, chunks and hands in turn off. */
    val rhythm: Boolean = false,
    /** The running ladder session's progress (R11.6), else null. */
    val ladder: LadderStatus? = null,
    /** The finished ladder session shown with [tempoReport] (R11.7). */
    val ladderReport: LadderSummary? = null,
    /** The profile's best stars on this score before the session in [report] was saved (R9.4), to say when it beats them. */
    val bestBefore: Int? = null,
    /** The fingering drawn on the score (docs/fingering.md): the user's own, else the score's, else suggested ones. */
    val fingering: FingeringDisplay = FingeringDisplay.KEY_NOTES,
    /** The note the user tapped to set its finger, while the finger picker is open. */
    val fingerPick: FingerPick? = null,
    /** The user's fingering could not be read or saved. */
    val fingeringError: String? = null,
    /** A performance (P20, ux.md "Performance") on the practice screen, else null. */
    val performance: PerformanceUi? = null,
) {
    val showFingering: Boolean get() = fingering != FingeringDisplay.OFF
}

/**
 * The performance screen (ux.md "Performance"): ready until Begin, then playing until its report. [line] reads
 * "Whole piece · both hands · 90 % (♩ = 108)"; [stopped] shows that an unfinished one was discarded.
 */
data class PerformanceUi(
    val line: String,
    val begun: Boolean = false,
    val stopped: Boolean = false,
    /** The profile's settings of the piece, which hold its target tempo, are still being read: Begin is off. */
    val reading: Boolean = false,
    /** They could not be read: Begin is off and the screen offers Try again and Back. */
    val readFailed: Boolean = false,
)

/** A running ladder session's progress text (R11.6): the pass being played, its tempo and step. */
data class LadderStatus(
    val pass: Int,
    val percent: Int,
    val step: Int,
) {
    val text: String get() = "Pass $pass · $percent % · step $step of ${TempoLadder.STEPS.size}"
}

/** A finished ladder session for the report (R11.7): its record and stars over all its passes. */
data class LadderSummary(
    val record: LadderRecord,
    val stars: Int,
    /** Measure errors summed over the passes, for the report's hotspots (R10). */
    val measureErrors: List<MeasureErrors>,
) {
    val text: String get() =
        record.reached?.let { "Reached $it % of ${record.target} %" } ?: "Not yet reached the first step"
}

/** A tapped note for the finger picker; [marked] when the user set its finger before. */
data class FingerPick(
    val noteId: String,
    val note: FingeredNote,
    val marked: Boolean,
)

/** The profiles (D11): [list] is null until read. */
data class ProfilesState(
    val list: ProfileList? = null,
    val loading: Boolean = true,
    val error: String? = null,
    /** The profiles dialog is open. */
    val managing: Boolean = false,
)

/**
 * Orchestrates Score, Input, Practice and Playback for the screen; no practice rule lives here.
 * All calls and all [scope] coroutines run on one thread (Main in the app).
 *
 * - Results of a load or render apply only while their score selection (and viewport) is current.
 * - While the demo plays, no key is graded, and every action that rebuilds practice stops the demo
 *   first (demo playback is never a pass).
 * - The demo plays on the connected piano over MIDI with no local sound, or on this device when no
 *   piano that accepts MIDI is open ([pianoOut], AN14). If that piano goes away mid-demo, its notes
 *   are released (all notes off) and the demo carries on locally. Stopping the demo, going to the
 *   background or closing releases every note (CC123). A piano whose MIDI in could not be opened
 *   or failed its check at connect has the demo play on this device, and [AppUiState.pianoError]
 *   says why (D8, R7). If the piano stops taking messages mid-demo, that demo stops with a notice
 *   (it is not moved to this device unasked) and the next one plays on this device until the
 *   piano is reconnected. A demo is never silent.
 */
class AppCore(
    private val scope: CoroutineScope,
    private val backend: ScoreBackend,
    private val synth: Synth,
    keys: Flow<KeyEvent>,
    val practice: PracticeController = PracticeController(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
    historyStore: HistoryStore = MemoryHistoryStore(),
    private val wallClockMs: () -> Long = System::currentTimeMillis,
    val tempo: TempoController = TempoController(clockMs),
    private val pianoOut: StateFlow<PianoOutput> = MutableStateFlow(PianoOutput.None),
    /**
     * Where the demo keeps time. The app uses a background dispatcher so a slow frame cannot hold
     * notes back; the run still belongs to [scope], and what it shows is applied there.
     */
    private val demoContext: CoroutineContext = EmptyCoroutineContext,
    /** The profiles and each one's history (D11); by default one profile whose history is [historyStore]. */
    private val profileStore: ProfileStore = MemoryProfileStore(historyStore),
    private val newProfileId: () -> String = { UUID.randomUUID().toString() },
    private val fingeringStore: FingeringStore = MemoryFingeringStore(),
) {
    companion object {
        private const val CLOSE_SAVE_MS = 3_000L

        /** Verovio's scale for a note reading prompt; the staff is then fitted to the screen. */
        private const val DRILL_SCALE = 100

        /** How hard a Play it back phrase's notes are struck. */
        private const val PHRASE_VELOCITY = 80

        /** History's Practise when the loaded piece's own measures give no hotspot (R10.4). */
        const val NO_HOTSPOTS = "No mistakes in this version of the piece's measures; nothing to practise."

        /** Labels of what plays in a take's playback or comparison (docs/ux.md "Record and compare"). */
        const val YOUR_TAKE = "Your take"
        const val DEMO = "Demo"

        /** The pause between the take and the demo in Compare. */
        const val COMPARE_PAUSE_MS = 1_500L

        /** How long an ended pass's take waits for keys still down before it is saved as it is. */
        const val TAKE_SEAL_MS = 4_000L

        private val PASS_ENDS = setOf(NoteResult.PASS_COMPLETED, NoteResult.GOAL_REACHED, NoteResult.PASS_LIMIT_REACHED)

        private const val NEXT_ON_DEVICE = "The next demo plays on this device until the piano is reconnected."

        /** How often a tempo run checks the clock for clicks and missed notes. */
        const val TEMPO_TICK_MS = 10L

        /** Metronome clicks: high, short, quiet notes on the synth (accented first beat, R14.6). */
        const val CLICK_ACCENT = 96
        const val CLICK = 89

        /** The score a history entry belongs to: bundled, imported and private pieces never share an id. */
        fun historyId(info: ScoreInfo) =
            when {
                info.imported -> "imported:${info.asset}"
                // The asset is already "private:<id>": the piece's own id, whatever folder it is read from.
                info.isPrivate -> info.asset
                // A generated scale (ux.md "Scales"): its asset is its id, "scale:d-major:1".
                Scales.isScale(info.asset) -> info.asset
                else -> "bundled:${info.asset}"
            }

        /** The piece Scales opens for [key] in [octaves]. */
        fun scaleInfo(
            key: ScaleKey,
            octaves: Int,
        ) = ScoreInfo(Scales.id(key, octaves), Scales.title(key, octaves))
    }

    /** Where the demo plays now: the piano it started on, or [synth]. */
    private var demoOut: Synth = synth

    /** The note reading drill (AN40); its sets belong to the active profile. */
    val drill = DrillController(scope, { backend.engraveMei(it, DRILL_SCALE) }, clockMs, wallClockMs)

    /** The keyboard geography drill (AN41): keys found by name; its sets are kept apart from [drill]'s. */
    val keys = DrillController(scope, { null }, clockMs, wallClockMs, bank = KeyLevels)

    /** The Play it back ear drill (AN45): phrases played on the demo output and played back; its sets are kept apart too. */
    val ear = EarController(scope, { backend.engraveMei(it, DRILL_SCALE) }, { playPhrase(it) }, clockMs, wallClockMs)

    /** The Intervals and chords ear drill (AN49): intervals and triads on the demo output, answered on the piano. */
    val intervals =
        IntervalController(
            scope,
            { backend.engraveMei(it, DRILL_SCALE) },
            { pitches, together -> playPhrase(pitches, IntervalDrill.BEAT_MS, together) },
            clockMs,
            wallClockMs,
        )

    /** The active profile's takes of the selected piece (AN42). */
    private val shelf = TakeShelf(scope, profileStore::takes)
    val takes: StateFlow<TakesState> = shelf.state

    /** Where a pass's take belongs and what it was, fixed when the pass ends. */
    private class TakeTag(
        val profileId: String,
        val scoreId: String,
        val hands: HandSelection,
        val section: Section?,
        val tempoPercent: Int?,
        val accuracy: Int,
        /** A performance's take, saved under the id its History entry already names. */
        val performanceTakeId: String? = null,
    )

    /** The settings shown before a performance, put back when it is left; a performance never changes them. */
    private var beforePerformance: AppUiState? = null

    /** The take id of the performance being played, fixed at Begin. */
    private var performanceTakeId: String? = null

    /** Records each pass of practice as a take; keys are fed to it in [onKey], the cursor as it moves. */
    private val recorder = TakeRecorder<TakeTag>(::onTake)

    // The wait-mode pass being recorded: whether it has started, and its events and first-try events so far.
    private var passOpen = false
    private var passSerial = 0
    private var takesSealed = 0
    private var passEvents = 0
    private var passFirstTry = 0
    private var wrongInEvent = false
    private var passList: List<ExpectedEvent> = emptyList()

    /** The hands and section of the pass being recorded, fixed when it opens (a stage or chunk may move on as it ends). */
    private var passHands = HandSelection.BOTH
    private var passSection: Section? = null

    /** The drill shown on [screen], if any. */
    private fun drillOn(screen: Screen): DrillController? =
        when (screen) {
            Screen.DRILL -> drill
            Screen.KEYS -> keys
            else -> null
        }

    /** The piano the demo plays on, or null when it plays on this device. */
    private var demoPiano: PianoOutput.Ready? = null

    /**
     * Pianos that may still sound notes, each with its line of [AppUiState.pianoStuckNotes], by
     * device identity, or by the connection itself for a piano without one (it cannot be
     * recognised when opened again, so it is never assumed silenced by another connection).
     */
    private val stuckOwners = LinkedHashMap<Any, String>()

    /**
     * Guards [demoOut] between the demo's timing thread ([demoContext]) and this scope, which
     * switches and releases it. Only the run numbered [demoLiveRun] reaches [demoOut]: once a run
     * is released or ended none of its notes (nor its final release) go out, so a stopped run
     * finishing late cannot touch the next run's notes, and no note lands on a released piano.
     */
    private val demoLock = Any()
    private var demoLiveRun = 0

    private fun demoPlayer(run: Int) =
        DemoPlayer(
            object : Synth {
                override fun start() = null

                override fun stop() = Unit

                override fun noteOn(
                    pitch: Int,
                    velocity: Int,
                ) = synchronized(demoLock) { if (demoLiveRun == run) demoOut.noteOn(pitch, velocity) }

                override fun noteOff(pitch: Int) = synchronized(demoLock) { if (demoLiveRun == run) demoOut.noteOff(pitch) }

                override fun sustain(down: Boolean) = synchronized(demoLock) { if (demoLiveRun == run) demoOut.sustain(down) }

                override fun allNotesOff() = synchronized(demoLock) { if (demoLiveRun == run) demoOut.allNotesOff() }
            },
        )

    private val _ui = MutableStateFlow(AppUiState())
    val ui: StateFlow<AppUiState> = _ui.asStateFlow()

    private var loaded: LoadedScore? = null

    /** A tempo ladder session (R11): its passes so far, saved after each one under one history id. */
    private class LadderRun(
        val target: Int,
        val start: Int,
        val info: ScoreInfo,
        val hands: HandSelection,
        val section: Section?,
    ) {
        val id: String = UUID.randomUUID().toString()
        var ladder = TempoLadder(target, start)
        val passes = mutableListOf<TempoReport>()

        /** Replays the passes, after a late note regraded one (R6.4). */
        fun replay() {
            ladder = TempoLadder(target, start).also { l -> passes.forEach { l.pass(TempoLadder.clean(it.wrongNoteCount, it.timing.missed)) } }
        }
    }

    private var ladderRun: LadderRun? = null

    /** The finished ladder session whose report is shown, still regraded by late notes. */
    private var lastLadder: LadderRun? = null

    /** Measures of the pieces loaded in this session, by history id, to check History's hotspots (R10.4). */
    private val pieceMeasures = mutableMapOf<String, List<Int>>()

    /** The loaded piece has no run yet because History's Practise found no hotspots in it. */
    private var startDeferred = false

    /** The selection whose Listen was tapped while it loaded: its demo starts once it has loaded (P2). */
    private var pendingListen: Int? = null

    /** The score practice and the demo use now, for tests. */
    internal val loadedScore: LoadedScore? get() = loaded
    private var selection = 0
    private var viewport: Triple<Int, Int, Int>? = null

    /** The count-in and metronome clicks of the prepared tempo run (R14). */
    private var tempoPlan: MetronomePlan? = null

    /** The events of the prepared tempo run when it is a rhythm run (ux.md "Rhythm practice"), else null. */
    private var tempoRhythmEvents: List<ExpectedEvent>? = null

    /** A wait-mode count-in is due before the session's first pass (R14.5), once the practice screen shows. */
    private var waitCountInPending = false
    private var waitCountInJob: Job? = null

    // The view's size and its Verovio scale at 100%; [viewport] is that at the current zoom.
    private var baseViewport: Triple<Int, Int, Int>? = null
    private var loadJob: Job? = null
    private var renderJob: Job? = null
    private var demoJob: Job? = null
    private var tempoJob: Job? = null
    private var demoToken = 0
    private var demoWasPaused = false
    private var imports = 0

    private val _history = MutableStateFlow<List<HistoryEntry>>(emptyList())

    /** Every saved session of the active profile (AN10, D11), newest first; empty while none is active. */
    val history: StateFlow<List<HistoryEntry>> = _history.asStateFlow()

    /**
     * One profile's history, kept from its first selection until the profile is deleted, so
     * switching away and back never reads the file again over a save still on its way. Only this
     * slot reads or writes that profile's file (removing a deleted score's sessions also edits it).
     */
    private inner class Slot(
        val profileId: String,
        val store: HistoryStore,
    ) {
        var entries: List<HistoryEntry> = emptyList()
        val loaded = CompletableDeferred<Boolean>()

        /** The saved history could not be read (nor set aside), so nothing is saved for this profile now. */
        var unreadable = false

        /** Set once the profile is deleted: nothing of it is written again. */
        var retired = false

        // Removals made before the saved history is read; applied when it is merged in.
        val removedScores = mutableSetOf<String>()
        val removedEntries = mutableSetOf<String>()

        /** The profile's practice settings of each piece, by history id (AN31); [settingsRead] says whether they may be written. */
        val settingsStore = profileStore.settings(profileId)
        var settings: Map<String, PieceSettings> = emptyMap()
        var settingsRead = CompletableDeferred<Boolean>()

        /** The read failed without setting the file aside: it is read again when the profile is next chosen. */
        var settingsFailed = false

        /** Pieces changed while the settings were not read: those changes win over the file. */
        val settingsEditedEarly = mutableSetOf<String>()

        fun publish() {
            if (slot !== this) return
            _history.value = entries
            reResolveReadyLadder()
        }
    }

    private var slot: Slot? = null
    private val slots = mutableMapOf<String, Slot>()

    /**
     * The profile and piece whose saved settings the practice settings now show (AN31). Only then
     * is a change remembered, so a piece never takes the settings of the piece or profile before it.
     */
    private var settingsFor: Pair<Slot, String>? = null

    /** The wait-mode practice under way and where its report belongs, kept until it is left (R4.4). */
    private class WaitRun(
        val info: ScoreInfo,
        val hands: HandSelection,
        val section: Section?,
        val goal: Int,
        val slot: Slot,
    )

    private var waitRun: WaitRun? = null

    /** Histories set aside while another profile was active; shown when their profile is chosen. */
    private val setAsideNotices = mutableMapOf<String, String>()

    /**
     * The profile list as last written to disk. Every write starts from it, under [historyWrites],
     * so a change never writes back a list captured before another change failed or was undone.
     */
    private var savedProfiles: ProfileList? = null

    private suspend fun saveProfiles(list: ProfileList) {
        val disk = list.copy(activeId = null)
        profileStore.save(disk)
        savedProfiles = disk
    }

    /** Every history and profile list write, in order, so a deleted profile's file is never written after it went. */
    private val historyWrites = Mutex()

    private val _profiles = MutableStateFlow(ProfilesState())

    /** The profiles, the active one and whether the profiles dialog is open. */
    val profiles: StateFlow<ProfilesState> = _profiles.asStateFlow()

    /** The user's fingers on every piece; [marksWritable] is false while unreadable marks are still in their file. */
    private var marks = FingerMarks.empty()
    private var marksWritable = true

    /** Completed once the saved fingering has been read (or failed to be): no finger is picked or saved before. */
    private val fingeringRead = CompletableDeferred<Unit>()

    /** Bumped whenever a finger picker on its way would be stale (fingering hidden, demo, practice left). */
    private var tapToken = 0
    private val fingeringWrites = Mutex()

    /** Fingering as drawn on [info] now. */
    private fun fingeringView(info: ScoreInfo): FingeringView = FingeringView(_ui.value.fingering, marks.of(historyId(info)))

    init {
        _ui.update { it.copy(audioError = synth.start()) }
        scope.launch { readFingering() }
        scope.launch {
            var previous: PianoOutput.Ready? = null
            pianoOut.collectLatest { out ->
                val ready = out as? PianoOutput.Ready
                val old = previous
                previous = ready
                if (_ui.value.demoPlaying && demoPiano != null && demoPiano !== ready) demoToDevice()
                // The connection released its notes before it was retired: keep that outcome.
                if (old != null && old !== ready) checkRelease(old)
                _ui.update { it.copy(pianoError = (out as? PianoOutput.Unavailable)?.let { u -> playsOnDevice(u.reason) }) }
                if (ready?.identity != null && ready.identity in stuckOwners) {
                    // The piano is back: silence what may still be sounding on it.
                    ready.notes.allNotesOff()
                    checkRelease(ready)
                }
                ready
                    ?.notes
                    ?.failure
                    ?.filterNotNull()
                    ?.collect { reason -> pianoFailed(ready, reason) }
            }
        }
        scope.launch {
            try {
                val list = profileStore.load()
                savedProfiles = list.copy(activeId = null)
                // With more than one profile the app opens on the picker (D11).
                _profiles.update { it.copy(list = list.copy(activeId = null), loading = false) }
                Profiles.startProfile(list)?.let { selectProfile(it.id) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _profiles.update { it.copy(loading = false, error = e.message ?: "The profiles could not be read") }
            }
        }
        scope.launch { keys.collect(::onKey) }
        scope.launch {
            practice.view
                .map { it?.current }
                .distinctUntilChanged()
                .collect { if (_ui.value.mode == PracticeMode.WAIT) follow(it) }
        }
        scope.launch {
            tempo.view
                .map { it?.nextEvent }
                .distinctUntilChanged()
                .collect {
                    if (_ui.value.mode != PracticeMode.TEMPO) return@collect
                    if (it != null && passOpen) recordCursor(clockMs(), it)
                    follow(it)
                }
        }
        // Observed on its own: the last note of a one-event section changes neither cursor nor pass.
        scope.launch {
            practice.view.map { it?.finished == true }.distinctUntilChanged().collect { finished ->
                if (!finished) return@collect
                val report = practice.report()
                _ui.update { it.copy(report = report) }
                report?.let(::record)
            }
        }
        scope.launch {
            // Opens the report once when a run finishes; an open report follows late regrades.
            // The run is saved once; a late regrade replaces the saved entry (same id).
            var opened = false
            var saved: String? = null
            tempo.view.collect { v ->
                if (v?.finished != true) {
                    opened = false
                    saved = null
                } else if (!opened) {
                    opened = true
                    val r = tempo.report()
                    // A performance with no note played leaves no take (P17), so its entry names none.
                    val took = passOpen
                    if (passOpen) endTakePass(clockMs(), r?.let { (it.accuracy * 100).roundToInt() } ?: 0, v.tempoPercent)
                    val run = ladderRun
                    val done = lastLadder
                    if (run != null && r != null) {
                        ladderPassFinished(run, r)
                    } else if (done != null) {
                        // The finished session's last pass, current again after a dropped next pass.
                        if (r != null) ladderRegraded(done, r)
                    } else {
                        _ui.update { it.copy(tempoReport = r) }
                        saved = r?.let { recordTempo(it, v.tempoPercent, null, performanceTakeId?.takeIf { took }) }
                    }
                } else if (_ui.value.tempoReport != null) {
                    val r = tempo.report()
                    val done = lastLadder
                    if (done != null) {
                        if (r != null) ladderRegraded(done, r)
                        return@collect
                    }
                    _ui.update { if (it.tempoReport != null) it.copy(tempoReport = r) else it }
                    val id = saved
                    if (r != null && id != null) recordTempo(r, v.tempoPercent, id)
                }
            }
        }
        scope.launch {
            tempo.previousReport.collect { r ->
                val run = ladderRun
                if (r != null && run != null && run.passes.isNotEmpty()) ladderRegraded(run, r)
            }
        }
        scope.launch {
            try {
                val list = backend.listScores()
                val catalog = backend.catalog()
                _ui.update {
                    it.copy(
                        scores = list,
                        library = catalog,
                        privateFolder = backend.privateFolder(),
                        importError =
                            unreadableDetailsNotice(list) ?: it.importError,
                    )
                }
                list.firstOrNull()?.let(::selectScore) ?: _ui.update { it.copy(loading = false, error = "No scores bundled") }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(loading = false, error = e.message ?: "Could not list the scores") }
            }
        }
    }

    fun selectScore(info: ScoreInfo) {
        saveStoppedPractice()
        stopDemo()
        closeTake()
        shelf.show(slot?.profileId, historyId(info))
        loadJob?.cancel()
        renderJob?.cancel()
        val sel = ++selection
        loaded = null
        settingsFor = null
        ladderRun = null
        lastLadder = null
        startDeferred = false
        practice.stop()
        stopTempo()
        _ui.update {
            it.copy(
                selected = info,
                loading = true,
                error = null,
                pages = emptyList(),
                pitches = emptyMap(),
                measures = null,
                repeats = emptyMap(),
                performanceOrder = false,
                section = null,
                followMeasure = null,
                following = true,
                report = null,
                tempoReport = null,
                ladderReport = null,
                fingerPick = null,
                lastTakeId = null,
            )
        }
        loadJob =
            scope.launch {
                val score =
                    try {
                        backend.load(info, fingeringView(info))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (sel == selection) _ui.update { it.copy(loading = false, error = e.message ?: "Could not load the score") }
                        return@launch
                    }
                if (sel != selection) return@launch
                // The active profile's settings of this piece (AN31); another profile chosen meanwhile is waited for too.
                while (true) {
                    val s = slot ?: break
                    s.settingsRead.await()
                    // A scale never practised opens with its own defaults (ux.md "Scales"): its history is read first.
                    if (Scales.isScale(info.asset)) s.loaded.await()
                    if (slot === s) break
                }
                if (sel != selection) return@launch
                loaded = score
                pieceMeasures[historyId(info)] = Hotspots.measures(score.events(HandSelection.BOTH))
                restoreSettings(info, score)
                val hotspotsOf = pendingHotspots?.takeIf { it == historyId(info) }
                pendingHotspots = null
                val target =
                    hotspotsOf?.let { id -> hotspotTarget(hotspots(Hotspots.cumulative(_history.value, id)), _ui.value.hands) }
                if (hotspotsOf != null) {
                    if (target != null) {
                        _ui.update { it.copy(hands = target.hands, section = target.section, historyPractised = it.historyPractised + 1) }
                        // Kept in the piece's settings, with the rest of them as they were (R10.8).
                        rememberSettings()
                        navigate(Screen.PRACTICE)
                    } else {
                        _ui.update { it.copy(historyError = NO_HOTSPOTS) }
                    }
                }
                // No valid hotspots: the piece is shown but no run starts until Practice is opened or restarted.
                val deferStart = hotspotsOf != null && target == null
                _ui.update {
                    it.copy(
                        measures = score.measures,
                        repeats =
                            score.played
                                ?.groupingBy { m -> m.measure }
                                ?.eachCount()
                                ?.filterValues { n -> n > 1 }
                                .orEmpty(),
                        performanceOrder = score.performance?.linear == false,
                        pitches = score.pitches,
                        loading = false,
                    )
                }
                if (deferStart) startDeferred = true else restartPractice()
                if (pendingListen == sel) {
                    pendingListen = null
                    if (_ui.value.screen == Screen.PRACTICE && !_ui.value.demoPlaying) playOrStopDemo()
                }
                viewport?.let(::render)
            }
    }

    /**
     * Imports a user's score (AN9) and opens it on the practice screen. [open] is called off the main
     * thread; failures are shown in [AppUiState.importError] and leave the current score and screen as they are.
     */
    fun importScore(
        displayName: () -> String,
        open: () -> InputStream,
    ) {
        imports++
        _ui.update { it.copy(importing = true, importError = null) }
        scope.launch {
            try {
                val info = backend.importScore(displayName, open)
                val list = backend.listScores()
                _ui.update { it.copy(scores = list, editingDetails = info, detailsError = null) }
                practise(info)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(importError = "Could not import the file: ${e.message ?: "the file could not be read"}") }
            } finally {
                imports--
                _ui.update { it.copy(importing = imports > 0) }
            }
        }
    }

    /**
     * Reads private pieces in place from [uri] (docs/ux.md), or stops (null): the library lists
     * them, or says why it could not. The score being practised stays loaded either way.
     */
    fun setPrivateFolder(uri: String?) {
        scope.launch {
            try {
                backend.setPrivateFolder(uri)
                val list = backend.listScores()
                _ui.update { it.copy(scores = list, privateFolder = backend.privateFolder()) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(privateFolder = PrivateFolderState(it.privateFolder?.name ?: "Private scores", 0, e.message ?: "it could not be read")) }
            }
        }
    }

    /** Opens the library details of an imported score (docs/ux.md) for editing. */
    fun editDetails(info: ScoreInfo) {
        if (info.imported) _ui.update { it.copy(editingDetails = info, detailsError = null) }
    }

    /** Closes the details unchanged; an import keeps the details prefilled from its file. */
    fun closeDetails() {
        _ui.update { it.copy(editingDetails = null, detailsError = null) }
    }

    /** Saves [details] for [info]; the list and selection show them without reloading the score. */
    fun saveDetails(
        info: ScoreInfo,
        details: ImportDetails,
    ) {
        val unknown = details.unknownTags(_ui.value.library)
        if (unknown.isNotEmpty()) {
            _ui.update { it.copy(detailsError = "These tags are not in the library: ${unknown.joinToString()}") }
            return
        }
        scope.launch {
            try {
                val saved = backend.saveDetails(info, details)
                val list = backend.listScores()
                _ui.update { s ->
                    s.copy(
                        scores = list,
                        selected = s.selected?.let { if (it.imported && it.asset == saved.asset) saved else it },
                        editingDetails = null,
                        detailsError = null,
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(detailsError = "Could not save the details: ${e.message ?: "unknown error"}") }
            }
        }
    }

    /**
     * Removes an imported score; if it was selected, the first score is selected instead. If removal
     * fails the error is shown and the list, selection and practice stay as they were.
     */
    fun deleteScore(info: ScoreInfo) {
        if (!info.imported) return
        scope.launch {
            try {
                backend.deleteScore(info)
                val list = backend.listScores()
                _ui.update { s -> s.copy(scores = list, importError = null, editingDetails = s.editingDetails?.takeIf { it.asset != info.asset }) }
                if (_ui.value.selected == info) {
                    // A practice of the deleted score is not saved.
                    waitRun = null
                    list.firstOrNull()?.let(::selectScore)
                }
                clearHistory(historyId(info))
                if (marksWritable && marks.forget(historyId(info))) saveMarks()
                val failed = clearInOtherProfiles(historyId(info))
                if (failed != null) {
                    _ui.update {
                        it.copy(importError = "${info.title} was deleted, but its sessions could not be removed from every profile: $failed")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(importError = "Could not delete ${info.title}: ${e.message ?: "unknown error"}") }
            }
        }
    }

    fun setLibraryFilter(filter: LibraryFilter) = _ui.update { it.copy(libraryFilter = filter) }

    /** Says which imported pieces' saved details could not be read, and that they were kept. */
    private fun unreadableDetailsNotice(list: List<ScoreInfo>): String? =
        list
            .filter { it.detailsUnreadable }
            .takeIf { it.isNotEmpty() }
            ?.let { bad ->
                "The saved details of ${bad.joinToString { it.title }} could not be read. They are kept in the app's storage; " +
                    "the file's own title is shown until you save the details again."
            }

    private suspend fun readFingering() {
        try {
            val before = loaded?.let { fingeringView(it.info) }
            val display = runCatching { fingeringStore.readDisplay() }.getOrDefault(FingeringDisplay.KEY_NOTES)
            val error =
                try {
                    marks = fingeringStore.readMarks()
                    null
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // Marks still in their file are not overwritten by an empty set.
                    marksWritable = e is UnreadableFingeringException && e.setAside
                    "${e.message ?: "Your fingering could not be read"}. The score's own and suggested fingers are shown."
                }
            _ui.update { it.copy(fingering = display, fingeringError = error ?: it.fingeringError) }
            if (loaded?.let { fingeringView(it.info) } != before) viewport?.let(::render)
        } finally {
            fingeringRead.complete(Unit)
        }
    }

    /** Chooses the fingering drawn on the score; practice and its place stay as they are. */
    fun setFingering(display: FingeringDisplay) {
        if (display == _ui.value.fingering) return
        tapToken++
        _ui.update { it.copy(fingering = display, fingerPick = null) }
        viewport?.let(::render)
        scope.launch {
            try {
                fingeringWrites.withLock { fingeringStore.writeDisplay(display) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(fingeringError = "Could not save the fingering setting: ${e.message ?: "unknown error"}") }
            }
        }
    }

    /** A tap on note [noteId] of the practice score opens the finger picker for it while fingering is shown. */
    fun onNoteTapped(noteId: String) {
        val score = loaded ?: return
        if (!canPick()) return
        val sel = selection
        val token = ++tapToken

        // Still the same tap on the same score, and a picker still belongs on screen.
        fun current() = sel == selection && loaded === score && token == tapToken && canPick()
        scope.launch {
            fingeringRead.await()
            if (!current()) return@launch
            val view = fingeringView(score.info)
            val note =
                try {
                    backend.noteAt(score, noteId, view)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                } ?: return@launch
            if (!current() || fingeringView(score.info) != view) return@launch
            _ui.update { it.copy(fingerPick = FingerPick(noteId, note, note.index in marks.of(historyId(score.info)))) }
        }
    }

    private fun canPick(): Boolean {
        val ui = _ui.value
        return ui.screen == Screen.PRACTICE && ui.showFingering && !ui.demoPlaying
    }

    /** Sets the picked note's finger (0 for none), or with null goes back to the score's or the suggested one. */
    fun setFinger(finger: Int?) {
        if (!fingeringRead.isCompleted) return
        val pick = _ui.value.fingerPick ?: return
        val score = loaded ?: return
        _ui.update { it.copy(fingerPick = null) }
        if (!marksWritable) {
            _ui.update { it.copy(fingeringError = "Your fingering could not be read, so a new finger is not saved over it.") }
            return
        }
        marks.set(historyId(score.info), pick.note.index, pick.note.pitch, finger)
        viewport?.let(::render)
        saveMarks()
    }

    fun dismissFingerPick() = _ui.update { it.copy(fingerPick = null) }

    fun dismissFingeringError() = _ui.update { it.copy(fingeringError = null) }

    private fun saveMarks() {
        val copy = FingerMarks.decode(marks.encode())
        scope.launch {
            try {
                fingeringWrites.withLock { fingeringStore.writeMarks(copy) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _ui.update { it.copy(fingeringError = "Could not save your fingering: ${e.message ?: "unknown error"}") }
            }
        }
    }

    fun dismissImportError() {
        _ui.update { it.copy(importError = null) }
    }

    /**
     * The score view could not draw [page] (for example AndroidSVG rejected it): the error is shown
     * rather than a silently blank page. A page from an engraving already replaced is ignored.
     */
    fun pageFailed(
        page: ScorePage,
        reason: String,
    ) {
        val index = _ui.value.pages.indexOfFirst { it === page }
        if (index < 0) return
        _ui.update { it.copy(error = "Could not draw page ${index + 1} of the score: $reason") }
    }

    /**
     * Called by the score view with its size and its Verovio [scale] at 100%; re-engraves only when
     * the size or the zoom changes, so the systems reflow for the view's width (R8.11).
     */
    fun setViewport(
        widthDp: Int,
        heightDp: Int,
        scale: Int,
    ) {
        baseViewport = Triple(widthDp, heightDp, scale)
        applyViewport()
    }

    private fun applyViewport() {
        val b = baseViewport ?: return
        val v = Triple(b.first, b.second, ScoreZoom.scale(b.third, _ui.value.zoom))
        if (v == viewport) return
        viewport = v
        render(v)
    }

    /**
     * Sets the score zoom (clamped to 50–200%) for the active profile and engraves the score again
     * at it; following resumes, so the current measure stays in view (AN18).
     */
    fun setZoom(percent: Int) {
        val zoom = ScoreZoom.clamp(percent)
        if (zoom == _ui.value.zoom) return
        _ui.update { it.copy(zoom = zoom, following = true) }
        applyViewport()
        val id = slot?.profileId ?: return
        val list = _profiles.value.list?.takeIf { l -> l.profiles.any { it.id == id } } ?: return
        val next = Profiles.setZoom(list, id, zoom)
        _profiles.update { it.copy(list = next) }
        scope.launch {
            historyWrites.withLock {
                // A profile deleted meanwhile is not written back.
                val base = savedProfiles ?: return@withLock
                if (base.profiles.none { it.id == id }) return@withLock
                try {
                    saveProfiles(Profiles.setZoom(base, id, zoom))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _profiles.update { it.copy(error = "Could not save the zoom: ${e.message ?: "unknown error"}") }
                }
            }
        }
    }

    private fun render(v: Triple<Int, Int, Int>) {
        val score = loaded ?: return
        val sel = selection

        fun current() = sel == selection && v == viewport
        renderJob?.cancel()
        renderJob =
            scope.launch {
                val pages =
                    try {
                        backend.render(score, v.first, v.second, v.third, fingeringView(score.info))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (current()) _ui.update { it.copy(error = e.message ?: "Could not engrave the score") }
                        return@launch
                    }
                if (!current()) return@launch
                _ui.update { it.copy(pages = pages, engraving = it.engraving + 1) }
            }
    }

    /**
     * Told every measure the view is set to follow, in order, on this scope. [UiState.followMeasure]
     * holds only the latest, so tests that check the whole sequence read it here.
     */
    internal var followListener: ((String) -> Unit)? = null

    /** Follows the measure of [event] (R8.11); nothing changes while the demo leads or without an event. */
    private fun follow(event: ExpectedEvent?) {
        if (_ui.value.demoPlaying) return
        loaded?.measureIdOf(event)?.let { m ->
            _ui.update { it.copy(followMeasure = m) }
            followListener?.invoke(m)
        }
    }

    /**
     * Goes to [to]. Leaving the practice screen stops the demo and pauses the run, which waits
     * there to be resumed.
     */
    fun navigate(to: Screen) {
        val from = _ui.value.screen
        if (from == to) return
        if (from == Screen.PRACTICE) leavePractice()
        drillOn(from)?.stop()
        if (from == Screen.EAR) ear.stop()
        if (from == Screen.INTERVALS) intervals.stop()
        _ui.update {
            it.copy(
                screen = to,
                backTo = if (to == Screen.PRACTICE) from else it.backTo,
                detailBack = if (to == Screen.DETAIL && from != Screen.PRACTICE) from else it.detailBack,
            )
        }
        if (to == Screen.PRACTICE && startDeferred && loaded != null) restartPractice()
        if (to == Screen.PRACTICE) startWaitCountIn()
        if (from == Screen.PRACTICE) leavePerformance()
        drillOn(to)?.start()
        if (to == Screen.EAR) ear.start()
        if (to == Screen.INTERVALS) intervals.start()
    }

    /** Home's Start a set, or the summary's Again: a fresh one-minute note reading set. */
    fun startDrill() {
        if (_ui.value.screen == Screen.DRILL) drill.start() else navigate(Screen.DRILL)
    }

    /** Home's Finding keys Start a set, or its summary's Again: a fresh one-minute keyboard geography set. */
    fun startKeys() {
        if (_ui.value.screen == Screen.KEYS) keys.start() else navigate(Screen.KEYS)
    }

    /** Home's Play it back Start a set, or its summary's Again: a fresh set of ten phrases. */
    fun startEar() {
        if (_ui.value.screen == Screen.EAR) ear.start() else navigate(Screen.EAR)
    }

    /** Home's Intervals and chords Start a set, or its summary's Again: a fresh set of ten prompts. */
    fun startIntervals() {
        if (_ui.value.screen == Screen.INTERVALS) intervals.start() else navigate(Screen.INTERVALS)
    }

    /**
     * Plays a Play it back phrase through the demo output (D8): the connected piano when usable, else this device.
     * Returns why it could not play (the first failure), or null once it has played. However it ends (played, failed
     * or cancelled) the output is released as R7 does, Sustain Off then All Notes Off, and notes that may still sound
     * on the piano are reported as for the demo.
     */
    private suspend fun playPhrase(
        pitches: List<Int>,
        beatMs: Double = EarDrill.BEAT_MS,
        together: Boolean = false,
    ): String? {
        stopDemo()
        val piano =
            (pianoOut.value as? PianoOutput.Ready)?.takeIf {
                if (it.notes.failure.value == null) it.notes.allNotesOff()
                it.notes.failure.value == null
            }
        val out: Synth = piano?.notes ?: synth
        if (piano == null) synth.start()?.let { return it }
        val beat = beatMs.toLong()
        var failed: String? = null
        try {
            withContext(demoContext) {
                if (together) {
                    // Struck at once and held for two beats (docs/ux.md "Intervals and chords").
                    for (pitch in pitches) {
                        out.noteOn(pitch, PHRASE_VELOCITY)
                        failed = piano?.notes?.failure?.value
                        if (failed != null) return@withContext
                    }
                    delay(beat * IntervalDrill.TOGETHER_BEATS * 9 / 10)
                    for (pitch in pitches) out.noteOff(pitch)
                    failed = piano?.notes?.failure?.value
                    if (failed != null) return@withContext
                    delay(beat * IntervalDrill.TOGETHER_BEATS - beat * IntervalDrill.TOGETHER_BEATS * 9 / 10)
                    return@withContext
                }
                for (pitch in pitches) {
                    out.noteOn(pitch, PHRASE_VELOCITY)
                    failed = piano?.notes?.failure?.value
                    if (failed != null) break
                    delay(beat * 9 / 10)
                    out.noteOff(pitch)
                    failed = piano?.notes?.failure?.value
                    if (failed != null) break
                    delay(beat - beat * 9 / 10)
                }
            }
        } finally {
            out.allNotesOff()
            piano?.let(::checkRelease)
        }
        return failed ?: piano?.notes?.failure?.value
    }

    /** Back from the practice screen or a piece's detail to where it was opened, else Home. */
    fun back() =
        navigate(
            when (_ui.value.screen) {
                Screen.PRACTICE -> _ui.value.backTo
                Screen.DETAIL -> _ui.value.detailBack
                else -> Screen.HOME
            },
        )

    /** Opens [info]'s detail: its facts, practice settings, Start and Listen (docs/ux.md "Piece detail"). */
    fun openPiece(info: ScoreInfo) {
        if (info != _ui.value.selected) selectScore(info)
        navigate(Screen.DETAIL)
    }

    /** Scales' key grid: opens [key]'s scale in the chosen octaves as a piece; Back returns to Scales. */
    fun openScale(key: ScaleKey) = openPiece(scaleInfo(key, _ui.value.scaleOctaves))

    /** Scales' Octaves choice, 1 or 2. */
    fun setScaleOctaves(octaves: Int) {
        if (octaves in 1..2) _ui.update { it.copy(scaleOctaves = octaves) }
    }

    /**
     * The evenness of the tempo report shown now (ux.md "Scales"), on a scale only: over the finished passes of the
     * ladder session it belongs to (finished or under way), else of the one run; null for a rhythm run or with fewer
     * than two graded events.
     */
    fun reportEvenness(): Int? {
        val u = _ui.value
        val info = u.selected ?: return null
        val report = u.tempoReport ?: return null
        if (!Scales.isScale(historyId(info))) return null
        val run = if (u.ladderReport != null) lastLadder else ladderRun
        if (run != null) return Evenness.ms(run.passes)
        return if (tempoRhythmEvents != null) null else Evenness.ms(listOf(report))
    }

    /**
     * Listen (P2, D8/R7): the practice screen playing the selected hands and section with the
     * cursor following. Tapped while the piece loads, it plays once the piece has loaded.
     */
    fun listen() {
        navigate(Screen.PRACTICE)
        if (!_ui.value.demoPlaying) startListen()
    }

    /** Plays now, or once a piece still loading has loaded. */
    private fun startListen() {
        if (loaded == null) {
            if (_ui.value.loading) pendingListen = selection
            return
        }
        playOrStopDemo()
    }

    /**
     * The practice transport's Listen / Stop listening (and the D shortcut): stops a playing or
     * queued Listen, else Listens like the piece page, waiting for a piece still loading.
     */
    fun toggleDemo() {
        if (_ui.value.performance != null) return
        when {
            _ui.value.demoPlaying -> playOrStopDemo()
            pendingListen != null -> pendingListen = null
            else -> startListen()
        }
    }

    /**
     * A tempo preset (docs/ux.md "Practice settings"): tempo mode plays at [percent] and the demo
     * at the same speed.
     */
    fun setTempoPreset(percent: Int) {
        setDemoTempo(percent / 100.0)
        setTempoPercent(percent)
    }

    /** Opens [info] for practice (the one already loaded stays as it is). */
    fun practise(info: ScoreInfo) {
        if (info != _ui.value.selected) selectScore(info)
        navigate(Screen.PRACTICE)
    }

    /**
     * The detail screen's Perform (P20, ux.md "Performance"): the performance screen, ready to Begin. It plays the whole
     * piece with both hands in tempo mode at the piece's target tempo, the count-in and no metronome after it; the
     * piece's settings are shown again, unchanged, when it is left. Not offered on scales.
     */
    fun perform() {
        val info = _ui.value.selected ?: return
        val score = loaded ?: return
        if (Scales.isScale(historyId(info)) || _ui.value.loading) return
        stopDemo()
        if (_ui.value.performance == null) {
            val s = _ui.value
            beforePerformance = s
            // The setup is fixed for the performance; only its target tempo comes from the piece's settings, once read.
            _ui.update {
                it.copy(
                    performance = PerformanceUi("", reading = true),
                    mode = PracticeMode.TEMPO,
                    hands = HandSelection.BOTH,
                    section = null,
                    tempoLadder = false,
                    chunks = false,
                    handsInTurn = false,
                    rhythm = false,
                    // The count-in still plays (R14); no clicks follow it.
                    metronome = false,
                )
            }
            awaitPerformanceSettings(info, score)
        }
        navigate(Screen.PRACTICE)
        readyPerformance(stopped = false)
    }

    /**
     * Sets the performance's target tempo from the active profile's settings of the piece once they are read (#350):
     * until then Begin is off, and a failed read is never taken for no settings.
     */
    private fun awaitPerformanceSettings(
        info: ScoreInfo,
        score: LoadedScore,
    ) {
        val s = slot
        val read = s?.settingsRead

        fun stillOpen() = _ui.value.performance != null && slot === s && loaded === score && _ui.value.selected == info

        fun settle(ok: Boolean) {
            if (!stillOpen()) return
            val p = _ui.value.performance ?: return
            if (!ok) {
                _ui.update { it.copy(performance = p.copy(reading = false, readFailed = true)) }
                return
            }
            val id = historyId(info)
            val before = beforePerformance
            val settings =
                if (s != null && id !in s.settingsEditedEarly) {
                    s.settings[id] ?: defaultSettings(s, id)
                } else {
                    before?.let { PieceSettings(it.hands, it.section, it.tempoPercent, it.tempoLadder, it.chunks, it.handsInTurn, it.metronome) }
                        ?: PieceSettings()
                }
            val percent = Performance.tempoPercent(settings)
            val bpm = (score.tempoMap.first().bpm * percent / 100).roundToInt()
            _ui.update {
                it.copy(
                    performance = p.copy(line = "Whole piece · both hands · $percent % (♩ = $bpm)", reading = false, readFailed = false),
                    tempoPercent = percent,
                )
            }
            if (!p.begun) restartPractice()
        }
        when {
            s == null || read == null -> settle(true)
            s.settingsFailed -> settle(false)
            read.isCompleted -> settle(read.getCompleted())
            else -> scope.launch { settle(read.await()) }
        }
    }

    /** The performance screen's Try again after its settings could not be read. */
    fun retryPerformanceSettings() {
        val p = _ui.value.performance ?: return
        val info = _ui.value.selected ?: return
        val score = loaded ?: return
        val s = slot ?: return
        if (!p.readFailed) return
        _ui.update { it.copy(performance = p.copy(reading = true, readFailed = false), historyError = null) }
        if (s.settingsFailed || !s.settingsRead.isCompleted) {
            if (s.settingsFailed) {
                s.settingsFailed = false
                s.settingsRead = CompletableDeferred()
                loadSettings(s)
            }
            val read = s.settingsRead
            scope.launch {
                if (read.await()) restoreSettings(info, score)
            }
        }
        awaitPerformanceSettings(info, score)
    }

    /** The performance screen's ready state: a fresh run at the first page, waiting for Begin. */
    private fun readyPerformance(stopped: Boolean) {
        val p = _ui.value.performance ?: return
        performanceTakeId = null
        _ui.update { it.copy(performance = p.copy(begun = false, stopped = stopped)) }
        restartPractice()
    }

    /** Begin: the count-in, then the performance; nothing pauses it. */
    fun beginPerformance() {
        val p = _ui.value.performance ?: return
        if (p.begun || p.reading || p.readFailed || tempo.view.value == null) return
        performanceTakeId = UUID.randomUUID().toString()
        _ui.update { it.copy(performance = p.copy(begun = true, stopped = false)) }
        startTempo()
    }

    /** A performance under way: begun and not yet finished. */
    private fun performing(): Boolean = _ui.value.performance?.begun == true && tempo.view.value?.finished != true

    /** End, confirmed: the unfinished performance is discarded, with no notice since the player ended it. */
    fun endPerformance() {
        if (performing()) readyPerformance(stopped = false)
    }

    /** The report's Perform again. */
    fun performAgain() {
        if (_ui.value.performance == null) return
        closeTake()
        dismissReport()
        readyPerformance(stopped = false)
    }

    /** Leaves a performance (any way off the practice screen): the piece's own settings are shown again. */
    private fun leavePerformance() {
        val before = beforePerformance ?: return
        beforePerformance = null
        performanceTakeId = null
        closeTake()
        stopTempo()
        _ui.update {
            it.copy(
                performance = null,
                tempoReport = null,
                mode = before.mode,
                hands = before.hands,
                section = before.section,
                tempoPercent = before.tempoPercent,
                tempoLadder = before.tempoLadder,
                chunks = before.chunks,
                handsInTurn = before.handsInTurn,
                rhythm = before.rhythm,
                metronome = before.metronome,
            )
        }
        restartPractice()
    }

    private fun leavePractice() {
        pendingListen = null
        // A count-in cut short by leaving plays again on return, until a note is played.
        if (waitCountInJob?.isActive == true) waitCountInPending = true
        stopWaitCountIn()
        tapToken++
        _ui.update { it.copy(fingerPick = null) }
        pausedForPiano = false
        pauseRunning()
    }

    /** Stops the demo (unless [keepDemo]) and pauses a running practice; true when there was one to pause. */
    private fun pauseRunning(keepDemo: Boolean = false): Boolean {
        if (!keepDemo) stopDemo()
        return if (_ui.value.mode == PracticeMode.TEMPO) {
            tempo.view.value
                ?.takeIf { it.started && !it.paused && !it.finished }
                ?.let { tempo.pause() } != null
        } else {
            practice.view.value
                ?.takeIf { !it.paused && !it.finished }
                ?.let { practice.pause() } != null
        }
    }

    /** The settings chip pauses practice before its settings open (docs/ux.md "Practice settings"). */
    fun pausePractice() {
        if (_ui.value.performance != null) return
        pausedForPiano = false
        pauseRunning()
    }

    private var pausedForPiano = false

    /**
     * The piano disconnected: a running practice pauses (docs/ux.md "Practice screen").
     * A demo carries on through this device's speaker.
     */
    fun pianoLost() {
        if (_ui.value.performance != null) {
            if (_ui.value.screen == Screen.PRACTICE && performing()) readyPerformance(stopped = true)
            return
        }
        if (_ui.value.screen == Screen.PRACTICE && pauseRunning(keepDemo = true)) pausedForPiano = true
    }

    /** The piano is connected again: practice paused by [pianoLost] carries on. */
    fun pianoBack() {
        if (!pausedForPiano || _ui.value.performance != null) return
        pausedForPiano = false
        if (_ui.value.screen != Screen.PRACTICE) return
        if (_ui.value.mode == PracticeMode.TEMPO) {
            tempo.view.value
                ?.takeIf { it.started && it.paused && !it.finished }
                ?.let { tempo.resume() }
        } else {
            practice.view.value
                ?.takeIf { it.paused && !it.finished }
                ?.let { practice.resume() }
        }
    }

    /** The user scrolled the score by hand: it stays where they put it until [resumeFollow]. */
    fun pauseFollow() {
        _ui.update { it.copy(following = false) }
    }

    fun resumeFollow() {
        _ui.update { it.copy(following = true) }
    }

    /** The event practice is at now: the wait cursor or the next tempo event. */
    private fun practiceEvent(): ExpectedEvent? =
        if (_ui.value.mode == PracticeMode.TEMPO) tempo.view.value?.nextEvent else practice.view.value?.current

    fun setHands(hands: HandSelection) {
        _ui.update { it.copy(hands = hands) }
        rememberSettings()
        if (!practice.stepsUnderWay) restartPractice()
    }

    fun setSection(section: Section?) {
        _ui.update { it.copy(section = section) }
        rememberSettings()
        if (!practice.stepsUnderWay) restartPractice()
    }

    /** A practice-screen shortcut; false when it does nothing now (so the key is not consumed). */
    fun shortcut(s: PracticeShortcut): Boolean {
        val ui = _ui.value
        if (ui.screen != Screen.PRACTICE || ui.report != null || ui.tempoReport != null) return false
        // A performance has only Back and the zoom; nothing else may pause or change it.
        if (ui.performance != null && s !in setOf(PracticeShortcut.BACK, PracticeShortcut.ZOOM_IN, PracticeShortcut.ZOOM_OUT)) return false
        when (s) {
            PracticeShortcut.PLAY_PAUSE ->
                if (ui.mode == PracticeMode.TEMPO && tempo.view.value?.started != true) {
                    if (tempo.view.value == null || ui.demoPlaying) return false
                    startTempo()
                } else {
                    if (ui.demoPlaying) return false
                    togglePause()
                }
            PracticeShortcut.RESTART -> restartPractice()
            PracticeShortcut.DEMO -> toggleDemo()
            PracticeShortcut.HANDS -> setHands(ui.hands.next())
            PracticeShortcut.PREVIOUS_SECTION, PracticeShortcut.NEXT_SECTION -> {
                val section = ui.section ?: return false
                val measures = ui.measures ?: return false
                val moved = section.shifted(if (s == PracticeShortcut.NEXT_SECTION) 1 else -1, measures)
                if (moved == section) return false
                setSection(moved)
            }
            PracticeShortcut.BACK -> back()
            PracticeShortcut.ZOOM_IN -> setZoom(ScoreZoom.zoomIn(ui.zoom))
            PracticeShortcut.ZOOM_OUT -> setZoom(ScoreZoom.zoomOut(ui.zoom))
        }
        return true
    }

    /** Mistake hotspots (R10) of [counts] among the loaded piece's measures; none while nothing is loaded. */
    fun hotspots(counts: List<MeasureErrors>): List<MeasureErrors> {
        val score = loaded ?: return emptyList()
        return Hotspots.rank(counts, Hotspots.measures(score.events(HandSelection.BOTH)))
    }

    /** Where "Practise these measures" sends [hotspots] with [hands] (R10.7); null hides the button. */
    fun hotspotTarget(
        hotspots: List<MeasureErrors>,
        hands: HandSelection,
    ): Hotspots.Target? {
        val score = loaded ?: return null
        return Hotspots.section(hotspots, hands, score::events)
    }

    /**
     * The hands of the session the open report is about: a wait-mode run keeps its own (both for hands
     * in turn, R13.7) even when the settings were edited during it; tempo runs restart on any edit.
     */
    fun reportHands(): HandSelection {
        val s = _ui.value
        val run = waitRun?.takeIf { s.report != null && it.info == s.selected && it.slot === slot }
        return run?.hands ?: practiceHands(s)
    }

    /** The open report's hotspots: the measures where that session's wrong notes fell. */
    fun reportHotspots(): List<MeasureErrors> =
        // A rhythm report counts its extra taps in its beat rows instead.
        if (_ui.value.report == null &&
            tempoRhythmEvents != null
        ) {
            emptyList()
        } else {
            hotspots(
                (
                    _ui.value.report?.measureErrors ?: _ui.value.ladderReport?.measureErrors
                        ?: _ui.value.tempoReport?.measureErrors
                ).orEmpty(),
            )
        }

    /**
     * The report's "Practise these measures" (R10.7): the report session's hands (both when a hotspot
     * has none of theirs) and the hotspots' section, as a new session; mode and tempo stay.
     */
    fun practiseWorstMeasures() {
        val target = hotspotTarget(reportHotspots(), reportHands()) ?: return
        dismissReport()
        // After a performance the piece's own settings come back first; then mode and tempo stay as R10.7 says.
        leavePerformance()
        practiseTarget(target)
    }

    /**
     * A piece's whole-history hotspots (R10.2) for the active profile, by history id, among the
     * piece's measures (R10.4). A piece not loaded in this session has no known measures yet, so its
     * counts are shown as saved until Practise loads it.
     */
    fun historyHotspots(scoreId: String): List<MeasureErrors> {
        val counts = Hotspots.cumulative(_history.value, scoreId)
        return Hotspots.rank(counts, pieceMeasures[scoreId] ?: counts.map { it.measure })
    }

    /**
     * Whether History offers "Practise these measures" for [scoreId]: the piece is in the library and,
     * once its measures are known, its hotspots give a section. A piece not loaded yet gets the button,
     * and Practise loads it before deciding.
     */
    fun canPractiseHistoryHotspots(scoreId: String): Boolean {
        if (_ui.value.scores.none { historyId(it) == scoreId } || historyHotspots(scoreId).isEmpty()) return false
        val selected = _ui.value.selected
        if (selected != null && historyId(selected) == scoreId && loaded != null) {
            return hotspotTarget(historyHotspots(scoreId), _ui.value.hands) != null
        }
        return true
    }

    /**
     * History's "Practise these measures": opens the piece on its whole-history hotspots with the
     * piece's current hands. A piece that is not loaded is loaded first; practice starts only when its
     * real measures still give a section, else History says so and stays open.
     */
    fun practiseHistoryHotspots(scoreId: String) {
        val info = _ui.value.scores.firstOrNull { historyId(it) == scoreId } ?: return
        if (info == _ui.value.selected && loaded != null) {
            val target = hotspotTarget(historyHotspots(scoreId), _ui.value.hands) ?: return
            navigate(Screen.PRACTICE)
            _ui.update { it.copy(historyPractised = it.historyPractised + 1) }
            practiseTarget(target)
        } else if (info != _ui.value.selected || !_ui.value.loading) {
            selectScore(info)
            pendingHotspots = scoreId
        } else {
            pendingHotspots = scoreId
        }
    }

    /** History's Practise waiting for its piece to load. */
    private var pendingHotspots: String? = null

    private fun practiseTarget(target: Hotspots.Target) {
        _ui.update { it.copy(hands = target.hands, section = target.section) }
        rememberSettings()
        restartPractice()
    }

    /** The report's Back: leaves practice for where it was opened (docs/ux.md flow Report → Detail or Home). */
    fun reportBack() {
        dismissReport()
        if (_ui.value.screen == Screen.PRACTICE) back()
    }

    fun setGoal(goal: Int) {
        _ui.update { it.copy(goal = goal.coerceIn(1, 20)) }
        // A chunked run under way keeps its steps; the edit applies at its next start (R12.6).
        if (!practice.stepsUnderWay) restartPractice()
    }

    /** The expected events of the selected hands and section, in order; empty while nothing is loaded. */
    fun sectionEvents(): List<ExpectedEvent> {
        val score = loaded ?: return emptyList()
        val s = _ui.value
        val events = score.events(practiceHands(s))
        return s.section?.select(events) ?: events
    }

    private var fakePerformance: Job? = null

    /**
     * Debug builds: [piano] plays [steps], replacing a performance still running. It runs in the app's scope, not the
     * screen's, so like a real piano it goes on when the activity is recreated (a configuration change). Pause and
     * resume steps pause and resume practice.
     */
    fun playOnFakePiano(
        piano: FakePiano,
        steps: List<FakeStep>,
    ) {
        fakePerformance?.cancel()
        fakePerformance =
            scope.launch {
                piano.play(steps) { step ->
                    val view = practice.view.value
                    val paused = view != null && view.paused
                    if ((step.type == FakeStep.Type.PAUSE) != paused) togglePause()
                }
            }
    }

    fun stopFakePiano() {
        fakePerformance?.cancel()
        fakePerformance = null
    }

    fun restartPractice() {
        stopWaitCountIn()
        waitCountInPending = false
        saveStoppedPractice()
        stopDemo()
        closeTake()
        ladderRun = null
        lastLadder = null
        _ui.update { it.copy(ladder = null, ladderReport = null) }
        val score = loaded ?: return
        startDeferred = false
        val s = _ui.value
        val hands = practiceHands(s)
        val events = score.events(hands)
        val inSection = sectionEvents()
        // A new run starts at the section's start, so the view follows again.
        _ui.update { it.copy(report = null, tempoReport = null, following = true) }
        stopTempo()
        if (inSection.isEmpty()) {
            practice.stop()
            _ui.update { it.copy(error = "No notes to play in this section for the selected hand") }
            return
        }
        _ui.update { it.copy(error = null) }
        if (s.mode == PracticeMode.TEMPO) {
            practice.stop()
            val info = s.selected
            if (s.tempoLadder && !s.rhythm && info != null) {
                val start = TempoLadder.startStep(slot?.entries.orEmpty(), historyId(info))
                ladderRun = LadderRun(s.tempoPercent, start, info, s.hands, s.section)
            }
            prepareTempo(score, s, inSection.first())
        } else {
            val plan = if (s.handsInTurn) HandsPlan.of(score::events, s.section, s.goal) else null
            practice.start(events, s.section, s.goal, chunked = s.chunks, hands = plan)
            waitRun = s.selected?.let { info -> slot?.let { WaitRun(info, hands, s.section, s.goal, it) } }
            waitCountInPending = s.metronome
        }
        follow(practiceEvent())
        startWaitCountIn()
    }

    /**
     * The wait-mode count-in (R14.5): one bar of clicks at the tempo setting before the session's first
     * pass, on the practice screen. The cursor is ready meanwhile; a played note ends it.
     */
    private fun startWaitCountIn() {
        val s = _ui.value
        if (!waitCountInPending || s.screen != Screen.PRACTICE || s.mode != PracticeMode.WAIT || s.demoPlaying) return
        val score = loaded ?: return
        val events = sectionEvents().takeIf { it.isNotEmpty() } ?: return
        if (practice.view.value == null) return
        waitCountInPending = false
        val plan = Metronome.plan(events, score.playedMeasures, score.tempoMap, s.tempoPercent)
        _ui.update { it.copy(audioError = synth.start()) }
        stopWaitCountIn()
        waitCountInJob =
            scope.launch {
                try {
                    plan.countIn.forEachIndexed { k, c ->
                        _ui.update { it.copy(countIn = "Count-in ${k + 1}/${plan.countInBeats}") }
                        click(accent = c.accent)
                        delay(plan.beatMs.toLong())
                    }
                } finally {
                    _ui.update { it.copy(countIn = null) }
                }
            }
    }

    private fun stopWaitCountIn() {
        waitCountInJob?.cancel()
        waitCountInJob = null
        _ui.update { it.copy(countIn = null) }
    }

    fun setMode(mode: PracticeMode) {
        if (mode == _ui.value.mode) return
        // Choosing wait mode turns rhythm practice off (ux.md "Rhythm practice").
        _ui.update { it.copy(mode = mode, rhythm = it.rhythm && mode == PracticeMode.TEMPO) }
        restartPractice()
    }

    /**
     * Rhythm only (ux.md "Rhythm practice"): on selects tempo mode and turns the tempo ladder, chunks and hands
     * in turn off. Like choosing the mode it starts practice again, even with a run under way, so the run on screen
     * is always graded, recorded and reported as the setting says.
     */
    fun setRhythm(on: Boolean) {
        val before = _ui.value
        if (on == before.rhythm) return
        _ui.update {
            if (on) {
                it.copy(rhythm = true, mode = PracticeMode.TEMPO, tempoLadder = false, chunks = false, handsInTurn = false)
            } else {
                it.copy(rhythm = false)
            }
        }
        rememberSettings()
        restartPractice()
    }

    /** The rhythm report's rows of the run shown, or null when it is not a rhythm run. */
    fun rhythmRows(): List<RhythmMeasure>? {
        val r = _ui.value.tempoReport ?: return null
        return tempoRhythmEvents?.let { Rhythm.measures(it, r) }
    }

    /** Prepares a tempo run at the setting's tempo, or the ladder step's when a ladder session runs. */
    private fun prepareTempo(
        score: LoadedScore,
        s: AppUiState,
        first: ExpectedEvent,
        keepPrevious: Boolean = false,
    ) {
        val all = score.events(s.hands).let { if (s.rhythm) Rhythm.events(it) else it }
        val inSection = s.section?.select(all)?.takeIf { it.isNotEmpty() } ?: all.dropWhile { it.quarter < first.quarter - 1e-9 }.ifEmpty { listOf(first) }
        val ladder = ladderRun?.ladder
        val session =
            tempo.prepare(
                all,
                s.section,
                score.tempoMap.first().bpm,
                ladder?.percent ?: s.tempoPercent,
                Metronome.countInBeats(inSection, score.playedMeasures),
                score.tempoMap,
                minPercent = if (ladder != null) 1 else TempoSession.MIN_PERCENT,
                keepPrevious = keepPrevious,
            )
        // The run's own events, numbered as its report numbers them (the section's, not the whole piece's).
        tempoRhythmEvents = session.events.takeIf { s.rhythm }
        tempoPlan = tempo.view.value?.let { Metronome.plan(inSection, score.playedMeasures, score.tempoMap, it.tempoPercent) }
        _ui.update { it.copy(ladder = ladder?.let { l -> LadderStatus(l.passes + 1, l.percent, l.step) }) }
    }

    /**
     * A finished ladder pass (R11.2–R11.4): moves, saves the session so far, then starts the next pass at
     * once with its count-in, or shows the report when the session has finished.
     */
    private fun ladderPassFinished(
        run: LadderRun,
        report: TempoReport,
    ) {
        run.passes += report
        run.ladder.pass(TempoLadder.clean(report.wrongNoteCount, report.timing.missed))
        ladderMoved(run, report, nextPass = true)
    }

    /**
     * A late note regraded the last finished pass of [run] (R6.4): its clean state, the move, the saved
     * record and the report follow. A pass already prepared or playing at a tempo the move no longer
     * gives is started again at the right one.
     */
    private fun ladderRegraded(
        run: LadderRun,
        report: TempoReport,
    ) {
        if (run.passes.isEmpty() || run.passes.last() == report) return
        val before = run.ladder
        run.passes[run.passes.lastIndex] = report
        run.replay()
        val l = run.ladder
        if (run === lastLadder || l.finished || l.step != before.step) {
            ladderMoved(run, report, nextPass = run !== lastLadder || !l.finished)
        } else {
            run.ladder.record()?.let { recordLadder(run, it) }
        }
    }

    private fun ladderMoved(
        run: LadderRun,
        report: TempoReport,
        nextPass: Boolean,
    ) {
        val record = run.ladder.record() ?: return
        recordLadder(run, record)
        val score = loaded
        if (run.ladder.finished || score == null) {
            // A late note can finish the session while its next pass already runs: that pass is dropped and
            // the finished one is current again, so later late notes still regrade it.
            val dropNext = ladderRun === run && tempo.view.value?.finished != true
            if (ladderRun === run) stopTempoTicker()
            ladderRun = null
            lastLadder = run
            if (dropNext) tempo.dropToPrevious()
            val stars = Stars.forTempo(run.passes.sumOf { it.totalEvents }, run.passes.sumOf { it.firstTryEvents }, true)
            val errors =
                run.passes
                    .flatMap { it.measureErrors }
                    .groupBy { it.measure }
                    .map { (m, e) -> MeasureErrors(m, e.sumOf { it.errors }) }
            _ui.update { it.copy(ladder = null, tempoReport = report, ladderReport = LadderSummary(record, stars, errors)) }
            return
        }
        if (!nextPass) return
        // A finished session a late note reopened goes on from its next pass.
        if (lastLadder === run) {
            lastLadder = null
            ladderRun = run
            _ui.update { it.copy(tempoReport = null, ladderReport = null) }
        }
        // The setting values of this session, not ones changed during it (R11.5); a ladder is never a rhythm run.
        val s = _ui.value.copy(hands = run.hands, section = run.section, rhythm = false)
        val first = (run.section?.select(score.events(run.hands)) ?: score.events(run.hands)).firstOrNull() ?: return
        stopTempoTicker()
        prepareTempo(score, s, first, keepPrevious = true)
        startTempo()
    }

    /**
     * Before the first pass, the start step follows the piece's history as it is read or changed (R11.5).
     */
    private fun reResolveReadyLadder() {
        val run = ladderRun ?: return
        val score = loaded ?: return
        if (run.passes.isNotEmpty() || tempo.view.value?.started != false) return
        val start = TempoLadder.startStep(slot?.entries.orEmpty(), historyId(run.info))
        if (start == run.start) return
        ladderRun = LadderRun(run.target, start, run.info, run.hands, run.section)
        val s = _ui.value.copy(hands = run.hands, section = run.section, rhythm = false)
        val first = (run.section?.select(score.events(run.hands)) ?: score.events(run.hands)).firstOrNull() ?: return
        prepareTempo(score, s, first)
    }

    private fun recordLadder(
        run: LadderRun,
        record: LadderRecord,
    ) {
        val slot = slot ?: return
        val entry =
            PracticeHistory
                .ladderEntry(
                    id = run.id,
                    scoreId = historyId(run.info),
                    scoreTitle = run.info.title,
                    hands = run.hands,
                    section = run.section,
                    ladder = record,
                    passes = run.passes,
                    finishedAtMs = wallClockMs(),
                )?.let { e -> e.copy(evenness = if (Scales.isScale(e.scoreId)) Evenness.ms(run.passes) else null) } ?: return
        if (run.passes.size == 1) _ui.update { it.copy(bestBefore = PracticeHistory.bestStars(slot.entries, entry.scoreId)) }
        slot.entries = PracticeHistory.add(slot.entries, entry)
        slot.publish()
        saveHistory(slot)
    }

    /**
     * The tempo ladder setting (R11): a run already under way (even paused) keeps going as it is, unless turning
     * the ladder on ends rhythm practice, which starts practice again as [setRhythm] does.
     */
    fun setTempoLadder(on: Boolean) {
        val endsRhythm = on && _ui.value.rhythm
        _ui.update { it.copy(tempoLadder = on, rhythm = it.rhythm && !on) }
        rememberSettings()
        if (_ui.value.mode == PracticeMode.TEMPO && (endsRhythm || tempo.view.value?.started != true)) restartPractice()
    }

    /** Practise in chunks (R12): applies at the next start, so only a run with no note played yet restarts. */
    fun setChunks(on: Boolean) {
        _ui.update { it.copy(chunks = on, handsInTurn = it.handsInTurn && !on) }
        rememberSettings()
        if (_ui.value.mode == PracticeMode.WAIT && practice.view.value?.started != true) restartPractice()
    }

    /** Hands in turn (R13.2): turning it on turns chunks off; applies at the next start like [setChunks]. */
    fun setHandsInTurn(on: Boolean) {
        _ui.update { it.copy(handsInTurn = on, chunks = it.chunks && !on) }
        rememberSettings()
        if (_ui.value.mode == PracticeMode.WAIT && practice.view.value?.started != true) restartPractice()
    }

    /** The hands a wait run plays: both while hands in turn is on, whatever the kept choice (R13.2). */
    fun practiceHands(s: AppUiState = _ui.value) = if (s.mode == PracticeMode.WAIT && s.handsInTurn) HandSelection.BOTH else s.hands

    fun setTempoPercent(percent: Int) {
        _ui.update { it.copy(tempoPercent = percent.coerceIn(TempoSession.MIN_PERCENT, TempoSession.MAX_PERCENT)) }
        rememberSettings()
        if (_ui.value.mode == PracticeMode.TEMPO) restartPractice()
    }

    /** The metronome setting (R14); it applies at the next start or the next count-in of a ladder. */
    fun setMetronome(on: Boolean) {
        _ui.update { it.copy(metronome = on) }
        rememberSettings()
    }

    /**
     * Starts the prepared tempo run: one bar of count-in clicks, then the metronome if it is on, all
     * through the synth (R14.3, R14.4). Clicks never affect grading. A synth that cannot start is shown,
     * but the run still starts so it can be played with the visual count-in.
     */
    fun startTempo() {
        val s = _ui.value
        if (s.mode != PracticeMode.TEMPO || s.demoPlaying) return
        val v = tempo.view.value ?: return
        if (v.started) return
        val plan = tempoPlan
        val clicks =
            plan?.countIn.orEmpty().map { it.timeMs to it.accent } +
                (if (s.metronome) plan?.clicks.orEmpty().map { it.timeMs to it.accent } else emptyList())
        _ui.update { it.copy(audioError = synth.start(), tempoReport = null) }
        tempo.begin()
        stopTempoTicker()
        // Started once it is [tempoJob], so it knows itself as the current ticker.
        tempoJob =
            scope.launch(start = CoroutineStart.LAZY) {
                val self = coroutineContext[Job]
                var click = 0
                try {
                    while (true) {
                        tempo.tick()
                        // A finished ladder pass starts the next one, with its own ticker, from inside tick().
                        if (tempoJob !== self) break
                        val now = tempo.view.value ?: break
                        if (now.finished) break
                        val song = tempo.songTime() ?: break
                        // Silent while paused (R14.4); the song clock is frozen, so clicks resume in place.
                        while (!now.paused && click < clicks.size && clicks[click].first <= song) {
                            // A click more than a moment late (the app was busy) is skipped, not played late.
                            if (song - clicks[click].first < 60) click(accent = clicks[click].second)
                            click++
                        }
                        delay(TEMPO_TICK_MS)
                    }
                } finally {
                    // A replaced ticker leaves the clicks to its replacement.
                    if (tempoJob === self || tempoJob == null) {
                        synth.noteOff(CLICK_ACCENT)
                        synth.noteOff(CLICK)
                    }
                }
            }
        tempoJob?.start()
    }

    private fun click(accent: Boolean) {
        val pitch = if (accent) CLICK_ACCENT else CLICK
        // Clearly softer than the piano (R14.6).
        synth.noteOn(pitch, if (accent) 64 else 44)
        scope.launch {
            delay(40)
            synth.noteOff(pitch)
        }
    }

    private fun stopTempo() {
        stopTempoTicker()
        tempo.stop()
        tempoRhythmEvents = null
    }

    private fun stopTempoTicker() {
        tempoJob?.cancel()
        tempoJob = null
    }

    fun togglePause() {
        if (_ui.value.demoPlaying || _ui.value.performance != null) return
        if (_ui.value.mode == PracticeMode.TEMPO) {
            val t = tempo.view.value ?: return
            if (t.paused) tempo.resume() else tempo.pause()
            return
        }
        val v = practice.view.value ?: return
        if (v.paused) practice.resume() else practice.pause()
    }

    fun showReport() {
        if (_ui.value.mode == PracticeMode.TEMPO) {
            _ui.update { it.copy(tempoReport = tempo.report()) }
        } else {
            _ui.update { it.copy(report = practice.report()) }
        }
    }

    fun dismissReport() {
        _ui.update { it.copy(report = null, tempoReport = null, ladderReport = null) }
    }

    /** On-screen keyboard: same path as MIDI input (D1), plus the built-in sound. */
    fun onScreenKey(
        pitch: Int,
        down: Boolean,
    ) {
        val t = clockMs()
        if (down) {
            synth.noteOn(pitch, 90)
            onKey(KeyEvent.Played(pitch, 90, t))
        } else {
            synth.noteOff(pitch)
            onKey(KeyEvent.Released(pitch, t))
        }
    }

    private fun onKey(key: KeyEvent) {
        if (_ui.value.screen == Screen.EAR) {
            ear.onKey(key)
            return
        }
        if (_ui.value.screen == Screen.INTERVALS) {
            intervals.onKey(key)
            return
        }
        drillOn(_ui.value.screen)?.let {
            it.onKey(key)
            return
        }
        if (_ui.value.demoPlaying) return
        if (_ui.value.mode == PracticeMode.TEMPO) {
            val v = tempo.view.value
            if (tempoRhythmEvents != null) {
                // Any key is a tap, played as the one rhythm pitch; a rhythm run is not recorded as a take.
                tempo.onKey(if (key is KeyEvent.Played) key.copy(pitch = Rhythm.PITCH) else key)
                return
            }
            // Keys before Begin are not graded or recorded.
            if (_ui.value.performance?.begun == false) return
            recordKey(key, v != null && v.started && !v.paused && !v.finished)
            tempo.onKey(key)
        } else {
            // A played note ends the count-in and is graded as usual (R14.5).
            if (key is KeyEvent.Played) {
                waitCountInPending = false
                stopWaitCountIn()
            }
            val v = practice.view.value
            recordKey(key, v != null && !v.paused && !v.finished)
            val result = practice.onKey(key)
            if (key is KeyEvent.Played && passOpen) {
                if (result == NoteResult.WRONG) wrongInEvent = true
                if (result == NoteResult.EVENT_COMPLETED || result in PASS_ENDS) {
                    passEvents++
                    if (!wrongInEvent) passFirstTry++
                    wrongInEvent = false
                }
                if (result in PASS_ENDS) {
                    endTakePass(key.timeMs, if (passEvents == 0) 0 else passFirstTry * 100 / passEvents, null)
                } else {
                    practice.view.value
                        ?.current
                        ?.takeIf { it != v?.current }
                        ?.let { recordCursor(key.timeMs, it) }
                }
            }
        }
    }

    /**
     * Feeds [key] to the take of the pass being played (AN42, docs/ux.md "Record and compare"). A note is recorded
     * only while the pass [grades] it; its first note opens the pass's take at the event practice is at.
     */
    private fun recordKey(
        key: KeyEvent,
        grades: Boolean,
    ) {
        when (key) {
            is KeyEvent.Played -> {
                if (!grades) return
                if (!passOpen) {
                    passOpen = true
                    passSerial++
                    openPass()
                    passEvents = 0
                    passFirstTry = 0
                    wrongInEvent = false
                    val tempoOrigin = if (_ui.value.mode == PracticeMode.TEMPO) tempo.firstDueClockMs(key.timeMs) else null
                    // A tempo pass is timed from its first event's beat, so a late first attack keeps its delay.
                    if (tempoOrigin != null && tempoOrigin < key.timeMs) passList.firstOrNull()?.let { recordCursor(tempoOrigin, it) }
                    practiceEvent()?.let { recordCursor(key.timeMs, it) }
                }
                recorder.noteOn(key.timeMs, key.pitch, key.velocity)
            }
            is KeyEvent.Released -> recorder.noteOff(key.timeMs, key.pitch)
            is KeyEvent.Pedal -> recorder.pedal(key.timeMs, key.value)
        }
    }

    /** Fixes the hands, section and events of the pass opening now: a hands-in-turn stage's hands, a chunk's measures. */
    private fun openPass() {
        val s = _ui.value
        val wait = s.mode == PracticeMode.WAIT
        passHands = (if (wait) practice.stageHands() else null) ?: practiceHands(s)
        val chunk = if (wait) practice.chunkEvents()?.takeIf { it.isNotEmpty() } else null
        passSection = chunk?.let { Section(it.first().measure, it.last().measure, it.first().occurrence) } ?: s.section
        passList = loaded?.events(passHands)?.let { passSection?.select(it) ?: it }.orEmpty()
    }

    private fun recordCursor(
        timeMs: Long,
        event: ExpectedEvent,
    ) {
        val i = passList.indexOf(event)
        if (i >= 0) recorder.cursor(timeMs, i)
    }

    /** The pass being recorded ended with [accuracy] percent; its take is saved once its keys are up. */
    private fun endTakePass(
        timeMs: Long,
        accuracy: Int,
        tempoPercent: Int?,
    ) {
        passOpen = false
        val profileId = slot?.profileId
        val scoreId = _ui.value.selected?.let(::historyId)
        if (profileId == null || scoreId == null) return recorder.close(timeMs)
        _ui.update { it.copy(lastTakeId = null) }
        val sealedBefore = takesSealed
        val performance = performanceTakeId?.takeIf { _ui.value.performance?.begun == true }
        recorder.endPass(timeMs, TakeTag(profileId, scoreId, passHands, passSection, tempoPercent, accuracy.coerceIn(0, 100), performance))
        if (takesSealed != sealedBefore) return
        // Keys still down (or a piano unplugged before their release) do not hold the take back for long.
        val serial = passSerial
        scope.launch {
            delay(TAKE_SEAL_MS)
            if (serial == passSerial && !passOpen) recorder.close(clockMs())
        }
    }

    /** Practice was left: the ended pass's take is finished, an unfinished pass is not kept. */
    private fun closeTake() {
        passOpen = false
        recorder.close(clockMs())
    }

    private fun onTake(
        tag: TakeTag,
        events: List<TakeEvent>,
    ) {
        takesSealed++
        // Like its History entry, a performance is saved only once the profile's history has been read.
        val history = slots[tag.profileId]
        if (tag.performanceTakeId != null && (history == null || history.unreadable)) return
        val take =
            Take(
                id = tag.performanceTakeId ?: UUID.randomUUID().toString(),
                scoreId = tag.scoreId,
                recordedAtMs = wallClockMs(),
                hands = tag.hands,
                section = tag.section,
                tempoPercent = tag.tempoPercent,
                accuracyPercent = tag.accuracy,
                kept = false,
                events = events,
            )
        if (tag.performanceTakeId == null) {
            shelf.add(tag.profileId, take)
        } else if (history != null && !history.loaded.isCompleted) {
            scope.launch { if (history.loaded.await() && !history.retired) shelf.addPerformance(tag.profileId, take) }
        } else {
            shelf.addPerformance(tag.profileId, take)
        }
        if (slot?.profileId == tag.profileId && _ui.value.selected?.let(::historyId) == tag.scoreId) {
            _ui.update { it.copy(lastTakeId = take.id) }
        }
    }

    /** Plays take [id] of the shown piece through the demo output; [compare] then plays the demo after a pause. */
    fun playTake(
        id: String,
        compare: Boolean = false,
    ) {
        val take = shelf.take(id) ?: return
        val score = loaded ?: return
        if (_ui.value.demoPlaying) stopDemo()
        val parts = mutableListOf(YOUR_TAKE to takeSteps(take, score))
        if (compare) {
            val tempo = take.tempoPercent?.let { it / 100.0 } ?: _ui.value.demoTempo
            parts += DEMO to demoSteps(score, take.hands, tempo, take.section)
        }
        _ui.update { it.copy(report = null, tempoReport = null, ladderReport = null) }
        navigate(Screen.PRACTICE)
        startPlayback(score, parts)
    }

    fun compareTake(id: String) = playTake(id, compare = true)

    /** Keeps (★) or unkeeps take [id]; false when as many as can be kept are kept. */
    fun keepTake(
        id: String,
        kept: Boolean,
    ) = shelf.keep(id, kept)

    fun deleteTake(id: String) = shelf.delete(id)

    fun dismissTakesError() = shelf.dismissError()

    /** Take [id] as a Standard MIDI File, with the name to offer it under; null if it is gone. */
    fun exportTake(id: String): Pair<String, ByteArray>? {
        val take = shelf.take(id) ?: return null
        val piece = _ui.value.selected?.title ?: "Take"
        val at =
            java.text
                .SimpleDateFormat("yyyy-MM-dd HH.mm", java.util.Locale.ROOT)
                .format(java.util.Date(take.recordedAtMs))
        val name = "$piece $at.mid".replace(Regex("[\\\\/:*?\"<>|]"), "_")
        return name to TakeMidiFile.write(take)
    }

    /** [take]'s notes and pedal as played back, with the cursor on the event it was at. */
    internal fun takeSteps(
        take: Take,
        score: LoadedScore? = loaded,
    ): List<DemoStep> {
        val events = score?.events(take.hands)?.let { take.section?.select(it) ?: it }.orEmpty()
        var sounding = emptySet<String>()
        var measure: String? = null
        return Takes.playbackEvents(take).groupBy { it.timeMs }.map { (t, group) ->
            val on = ArrayList<Int>()
            val velocities = ArrayList<Int>()
            val off = ArrayList<Int>()
            val pedal = ArrayList<Boolean>()
            for (e in group) {
                when (e.kind) {
                    TakeEventKind.ON -> {
                        on += e.value
                        velocities += e.velocity
                    }
                    TakeEventKind.OFF -> off += e.value
                    TakeEventKind.PEDAL -> pedal += e.value >= 64
                    TakeEventKind.CURSOR ->
                        events.getOrNull(e.value)?.let { ev ->
                            sounding = ev.noteIds.toSet()
                            measure = score?.measureIdOf(ev) ?: measure
                        }
                }
            }
            DemoStep(t, on, off, sounding, measure, velocities, pedal)
        }
    }

    fun setDemoTempo(factor: Double) {
        _ui.update { it.copy(demoTempo = factor.coerceIn(PerformanceScore.MIN_DEMO_SPEED, 2.0)) }
    }

    private fun playOrStopDemo() {
        tapToken++
        _ui.update { it.copy(fingerPick = null) }
        if (_ui.value.demoPlaying) {
            stopDemo()
            return
        }
        val score = loaded ?: return
        startPlayback(score, listOf(null to demoSteps(score)))
    }

    /**
     * Plays [parts] one after another through the demo output, with [COMPARE_PAUSE_MS] between them; each part's
     * label shows while it plays (null for Listen).
     */
    private fun startPlayback(
        score: LoadedScore,
        parts: List<Pair<String?, List<DemoStep>>>,
    ) {
        val piano =
            when (val out = pianoOut.value) {
                is PianoOutput.Unavailable -> {
                    _ui.update { it.copy(pianoError = playsOnDevice(out.reason)) }
                    null
                }
                // A piano that stopped taking messages is not trusted again until it is reconnected.
                // Otherwise it is checked before each demo with All Notes Off (CC123, D8/R7.1).
                is PianoOutput.Ready -> {
                    if (out.notes.failure.value == null) out.notes.allNotesOff()
                    val failure = out.notes.failure.value
                    if (failure != null) _ui.update { it.copy(pianoError = playsOnDevice(failure)) }
                    out.takeIf { failure == null }
                }
                PianoOutput.None -> null
            }
        // Retry the audio output each time, and never show a silent demo as playing.
        if (piano == null) {
            synth.start()?.let { error ->
                _ui.update { it.copy(audioError = error) }
                return
            }
        }
        val s = _ui.value
        if (parts.all { it.second.isEmpty() }) {
            _ui.update { it.copy(audioError = null, error = "No notes to play in this section for the selected hand") }
            return
        }
        // A tempo run cannot wait for the demo: it is set back to its start.
        if (s.mode == PracticeMode.TEMPO && tempo.view.value?.started == true) restartPractice()
        stopWaitCountIn()
        val token = ++demoToken
        demoWasPaused = practice.view.value?.paused == true
        practice.pause()
        synchronized(demoLock) {
            demoPiano = piano
            demoOut = piano?.notes ?: synth
            demoLiveRun = token
        }
        _ui.update { it.copy(audioError = null, demoPlaying = true, demoOnPiano = piano != null, following = true, playing = parts.first().first) }
        demoJob =
            scope.launch {
                try {
                    for ((i, part) in parts.withIndex()) {
                        if (i > 0) {
                            delay(COMPARE_PAUSE_MS)
                            _ui.update { it.copy(playing = part.first) }
                        }
                        withContext(demoContext) {
                            demoPlayer(token).play(part.second) { ids, m ->
                                scope.launch {
                                    if (token == demoToken) {
                                        _ui.update { it.copy(demoHighlight = ids, followMeasure = m ?: it.followMeasure) }
                                        m?.let { followListener?.invoke(it) }
                                    }
                                }
                            }
                        }
                    }
                } finally {
                    if (token == demoToken) {
                        // The player's final release has been sent: its outcome is read before the run retires.
                        val played = demoPiano
                        endDemo()
                        played?.let(::demoEndedOn)
                    }
                }
            }
    }

    /** What the demo plays now for the loaded score, hands, tempo and section. */
    internal fun demoSteps(
        score: LoadedScore? = loaded,
        hands: HandSelection = _ui.value.hands,
        tempo: Double = _ui.value.demoTempo,
        section: Section? = _ui.value.section,
    ): List<DemoStep> {
        score ?: return emptyList()
        val played = score.played ?: return DemoSchedule.build(score.timemap, score.mei, score.pitches, hands, tempo, section?.from, section?.to)
        return DemoSchedule.build(score.timemap, score.mei, score.pitches, hands, played, score.tempoMap, tempo, section)
    }

    private fun stopDemo() {
        demoJob?.cancel()
        demoJob = null
        synchronized(demoLock) { demoLiveRun = 0 }
        if (_ui.value.demoPlaying) {
            val piano = demoPiano
            demoOut.allNotesOff()
            endDemo()
            piano?.let(::demoEndedOn)
        }
    }

    /**
     * A demo on [piano] ended and released its notes: notes left sounding are reported, and a
     * message that did not reach the piano (on its open connection) is shown, as no demo is left
     * playing for [pianoFailed] to stop.
     */
    private fun demoEndedOn(piano: PianoOutput.Ready) {
        checkRelease(piano)
        val reason = piano.notes.failure.value ?: return
        if (pianoOut.value === piano && _ui.value.pianoError == null) {
            _ui.update { it.copy(pianoError = "The demo on ${piano.name} ended with an error: $reason. $NEXT_ON_DEVICE") }
        }
    }

    /** The piano the demo played on went away: release its notes and carry on with local sound. */
    private fun demoToDevice() {
        val piano = demoPiano
        synchronized(demoLock) {
            demoOut.allNotesOff()
            demoPiano = null
            demoOut = synth
        }
        piano?.let(::checkRelease)
        synth.start()?.let { error ->
            stopDemo()
            _ui.update { it.copy(audioError = error) }
            return
        }
        _ui.update { it.copy(demoOnPiano = false) }
    }

    /**
     * After a release on [piano]: notes still sounding there are reported (and stay reported after
     * it disconnects); a release that got all notes off through clears a report about that piano.
     */
    private fun checkRelease(piano: PianoOutput.Ready) {
        val owner: Any = piano.identity ?: piano
        when {
            piano.notes.stuck -> {
                val reason = piano.notes.failure.value ?: "all notes off did not reach it"
                val hint =
                    if (piano.identity != null) {
                        "Reconnect it to silence them."
                    } else {
                        "Switch it off and on to silence them; it cannot be recognised when reconnected."
                    }
                stuckOwners[owner] = "Notes may still sound on ${piano.name}: $reason. $hint"
                publishStuck()
            }
            piano.notes.released == true && stuckOwners.remove(owner) != null -> publishStuck()
        }
    }

    private fun publishStuck() {
        _ui.update { it.copy(pianoStuckNotes = stuckOwners.values.joinToString("\n").ifEmpty { null }) }
    }

    /** The user dealt with the notes left sounding (for example by switching the piano off). */
    fun dismissStuckNotes() {
        stuckOwners.clear()
        publishStuck()
    }

    /**
     * A message did not reach [piano]: a demo playing on it stops (nothing shows as playing that
     * is not heard) and the error says so. Notes left sounding are reported by [checkRelease].
     */
    private fun pianoFailed(
        piano: PianoOutput.Ready,
        reason: String,
    ) {
        // A connection being closed fails its sends; the output collector moves the demo instead.
        if (_ui.value.demoPlaying && demoPiano === piano && pianoOut.value === piano) {
            stopDemo()
            _ui.update { it.copy(pianoError = "The demo stopped: $reason. $NEXT_ON_DEVICE") }
        }
    }

    private fun playsOnDevice(reason: String) = "The demo plays on this device: $reason. Reconnect the piano to play it there."

    /**
     * The app left the screen: a demo stops and releases its notes (AN14), a Play it back phrase stops and waits
     * for Replay, and a Listen queued for a loading piece never starts by itself.
     */
    fun onBackground() {
        if (_ui.value.screen == Screen.PRACTICE && performing()) readyPerformance(stopped = true)
        pendingListen = null
        stopDemo()
        ear.interrupt()
        intervals.interrupt()
    }

    private fun endDemo() {
        demoToken++
        synchronized(demoLock) {
            demoLiveRun = 0
            demoOut = synth
            demoPiano = null
        }
        _ui.update { it.copy(demoPlaying = false, demoOnPiano = false, demoHighlight = emptySet(), playing = null) }
        if (!demoWasPaused) practice.resume()
        follow(practiceEvent())
    }

    /**
     * Saves the wait-mode practice being left (restart, another score, setting or profile, closing)
     * as a partial report with its stars if at least one pass was completed and it has not finished
     * (R4.4, R9.1); a finished one was saved when it finished. Returns the slot to write, if any.
     */
    private fun stoppedPracticeSlot(): Slot? {
        val run = waitRun ?: return null
        waitRun = null
        val report = practice.report() ?: return null
        if (report.finished || run.slot.retired) return null
        val entry =
            PracticeHistory
                .entry(
                    id = UUID.randomUUID().toString(),
                    scoreId = historyId(run.info),
                    scoreTitle = run.info.title,
                    hands = run.hands,
                    section = run.section,
                    goal = run.goal,
                    report = report,
                    finishedAtMs = wallClockMs(),
                    stopped = true,
                )?.copy(chunks = practice.chunksRecord(), handsInTurn = practice.handsRecord())
                ?: return null
        run.slot.entries = PracticeHistory.add(run.slot.entries, entry)
        run.slot.publish()
        return run.slot
    }

    private fun saveStoppedPractice() {
        stoppedPracticeSlot()?.let(::saveHistory)
    }

    private fun record(report: PracticeReport) {
        val s = _ui.value
        val info = s.selected ?: return
        val slot = slot ?: return
        // The run's own settings: edits made while a chunked run was under way wait for the next start (R12.6).
        val run = waitRun?.takeIf { it.info == info && it.slot === slot }
        val entry =
            PracticeHistory
                .entry(
                    id = UUID.randomUUID().toString(),
                    scoreId = historyId(info),
                    scoreTitle = info.title,
                    hands = run?.hands ?: s.hands,
                    section = if (run != null) run.section else s.section,
                    goal = run?.goal ?: s.goal,
                    report = report,
                    finishedAtMs = wallClockMs(),
                )?.copy(chunks = practice.chunksRecord(), handsInTurn = practice.handsRecord())
                ?: return
        _ui.update { it.copy(bestBefore = PracticeHistory.bestStars(slot.entries, entry.scoreId)) }
        slot.entries = PracticeHistory.add(slot.entries, entry)
        slot.publish()
        saveHistory(slot)
    }

    /** Saves a finished tempo run; [id] non-null replaces that entry after a late regrade. Returns the entry id. */
    private fun recordTempo(
        report: TempoReport,
        tempoPercent: Int,
        id: String?,
        takeId: String? = null,
    ): String? {
        val s = _ui.value
        val info = s.selected ?: return null
        val slot = slot ?: return null
        val save = if (tempoRhythmEvents != null) PracticeHistory::rhythmEntry else PracticeHistory::tempoEntry
        val before = slot.entries.firstOrNull { it.id == id }
        val entry =
            if (s.performance != null) {
                PracticeHistory.performanceEntry(
                    id ?: UUID.randomUUID().toString(),
                    historyId(info),
                    info.title,
                    tempoPercent,
                    report,
                    before?.finishedAtMs ?: wallClockMs(),
                    if (id != null) before?.takeId else takeId,
                ) ?: return null
            } else {
                save(
                    id ?: UUID.randomUUID().toString(),
                    historyId(info),
                    info.title,
                    s.hands,
                    s.section,
                    tempoPercent,
                    report,
                    before?.finishedAtMs ?: wallClockMs(),
                )?.let { e -> e.copy(evenness = if (!e.rhythm && Scales.isScale(e.scoreId)) Evenness.ms(listOf(report)) else null) } ?: return null
            }
        // A rhythm run gives no stars, so it has no best to beat.
        if (id == null) _ui.update { it.copy(bestBefore = if (entry.rhythm) null else it.bestBefore) }
        if (id == null && !entry.rhythm) _ui.update { it.copy(bestBefore = PracticeHistory.bestStars(slot.entries, entry.scoreId)) }
        slot.entries = PracticeHistory.add(slot.entries, entry)
        slot.publish()
        saveHistory(slot)
        return entry.id
    }

    fun deleteHistoryEntry(id: String) {
        val slot = slot ?: return
        if (!slot.loaded.isCompleted) slot.removedEntries += id
        slot.entries = slot.entries.filter { it.id != id }
        slot.publish()
        saveHistory(slot)
    }

    /** Removes every saved session of one score. */
    fun clearHistory(scoreId: String) {
        clearIn(slot ?: return, scoreId)
    }

    private fun clearIn(
        slot: Slot,
        scoreId: String,
    ) {
        if (!slot.loaded.isCompleted) slot.removedScores += scoreId
        if (slot.entries.none { it.scoreId == scoreId }) return
        slot.entries = slot.entries.filter { it.scoreId != scoreId }
        slot.publish()
        saveHistory(slot)
    }

    /**
     * An imported score is shared by every profile, so its sessions go from the other profiles'
     * files too, and from their kept slots (a history still being read drops them when it arrives).
     * Returns why a history could not be cleaned, or null. A history that could not be read and was
     * set aside is reported here, and again when its profile is chosen, since a later read finds no file.
     */
    private suspend fun clearInOtherProfiles(scoreId: String): String? {
        val ids =
            _profiles.value.list
                ?.profiles
                ?.map { it.id }
                .orEmpty()
        val failures = mutableListOf<String>()
        historyWrites.withLock {
            for (id in ids) {
                if (id == slot?.profileId) continue
                slots[id]?.let { clearIn(it, scoreId) }
                try {
                    val store = profileStore.history(id)
                    val entries = store.load()
                    if (entries.any { it.scoreId == scoreId }) store.save(entries.filter { it.scoreId != scoreId })
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    val message = e.message ?: e::class.java.simpleName
                    if (e is UnreadableHistoryException && e.setAside) setAsideNotices[id] = message
                    failures += "${nicknameOf(id)}: $message"
                }
            }
        }
        return failures.distinct().joinToString("; ").ifEmpty { null }
    }

    private fun nicknameOf(id: String) =
        _profiles.value.list
            ?.profiles
            ?.firstOrNull { it.id == id }
            ?.nickname ?: id

    fun dismissHistoryError() {
        _ui.update { it.copy(historyError = null) }
    }

    private fun loadHistory(slot: Slot) {
        scope.launch {
            // Sessions finished before the file is read are merged in, and nothing is written
            // until it has been read (or set aside), so an old history is never overwritten.
            var dropped = false
            val writable =
                try {
                    val read = slot.store.load()
                    val saved = read.filter { it.scoreId !in slot.removedScores && it.id !in slot.removedEntries }
                    dropped = saved.size != read.size
                    slot.entries = slot.entries.fold(saved) { all, e -> PracticeHistory.add(all, e) }
                    slot.publish()
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (this@AppCore.slot === slot) _ui.update { it.copy(historyError = e.message ?: "The practice history could not be read") }
                    e is UnreadableHistoryException && e.setAside
                }
            // A history that could not be read is read again the next time its profile is chosen.
            if (!writable) slots.remove(slot.profileId, slot)
            slot.unreadable = !writable
            slot.loaded.complete(writable)
            if (writable && (dropped || slot.entries.isNotEmpty())) saveHistory(slot)
        }
    }

    private fun saveHistory(slot: Slot) {
        scope.launch {
            if (!slot.loaded.await()) return@launch
            historyWrites.withLock {
                if (slot.retired) return@withLock
                try {
                    slot.store.save(slot.entries)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (this@AppCore.slot === slot) {
                        _ui.update { it.copy(historyError = "Could not save the practice history: ${e.message ?: "unknown error"}") }
                    }
                }
            }
        }
    }

    /**
     * Makes [id] the active profile: its history, its zoom and a fresh practice (D11). Another profile's sessions are never shown or written.
     */
    fun selectProfile(id: String) {
        val list = _profiles.value.list ?: return
        val profile = list.profiles.firstOrNull { it.id == id } ?: return
        stopDemo()
        if (drillOn(_ui.value.screen) != null || _ui.value.screen == Screen.EAR || _ui.value.screen == Screen.INTERVALS) navigate(Screen.HOME)
        drill.setStore(profileStore.drills(id), id)
        keys.setStore(profileStore.keyDrills(id), id)
        ear.setStore(profileStore.ears(id), id)
        intervals.setStore(profileStore.intervals(id), id)
        val kept = slots[id]
        val next = kept ?: Slot(id, profileStore.history(id)).also { slots[id] = it }
        closeTake()
        slot = next
        settingsFor = null
        _history.value = next.entries
        shelf.show(id, _ui.value.selected?.let(::historyId))
        _profiles.update { it.copy(list = Profiles.select(list, id), managing = false) }
        _ui.update {
            it.copy(
                historyError = setAsideNotices.remove(id),
                report = null,
                tempoReport = null,
                ladderReport = null,
                bestBefore = null,
                mode = PracticeMode.WAIT,
                goal = PracticeSession.DEFAULT_GOAL,
                demoTempo = 1.0,
                zoom = profile.zoom,
                following = true,
                lastTakeId = null,
            )
        }
        applyViewport()
        if (kept == null) {
            loadHistory(next)
            loadSettings(next)
        } else if (next.settingsFailed) {
            next.settingsFailed = false
            next.settingsRead = CompletableDeferred()
            loadSettings(next)
        }
        val info = _ui.value.selected
        val score = loaded
        if (info != null && score != null) {
            // Until this profile's settings are read the piece shows the defaults, then its own (AN31).
            restoreSettings(info, score)
            val read = next.settingsRead
            if (!read.isCompleted) {
                scope.launch {
                    read.await()
                    // A change made meanwhile is kept, not replaced by the file.
                    if (slot !== next || loaded !== score || historyId(info) in next.settingsEditedEarly) return@launch
                    if (_ui.value.performance != null) {
                        // A performance keeps its own settings; the piece's, now read, are shown when it is left.
                        restoreSettings(info, score)
                        return@launch
                    }
                    if (practice.view.value?.started == true) {
                        // A run already under way keeps its settings, which become the piece's own.
                        keepShownSettings(next, historyId(info))
                        return@launch
                    }
                    restoreSettings(info, score)
                    restartPractice()
                }
            }
        }
        restartPractice()
    }

    /**
     * Shows the active profile's saved settings of [info] (AN31, R10.8, R14.7), or the defaults when
     * it has none or no profile is active. A saved section the piece no longer has is dropped.
     */
    private fun restoreSettings(
        info: ScoreInfo,
        score: LoadedScore,
    ) {
        val s = slot
        val id = historyId(info)
        val stored = s?.settings?.get(id)
        val saved = stored ?: defaultSettings(s, id)
        val section = saved.section?.takeIf { it.select(score.events(HandSelection.BOTH)).isNotEmpty() }
        // A scale never practised starts in tempo mode with the tempo ladder on (ux.md "Scales").
        val firstScale = stored == null && Scales.isScale(id) && s?.entries.orEmpty().none { it.scoreId == id }

        fun AppUiState.restored() =
            copy(
                mode = if (firstScale) PracticeMode.TEMPO else mode,
                hands = saved.hands,
                section = section,
                tempoPercent = saved.tempoPercent,
                tempoLadder = saved.tempoLadder,
                // A piece kept with the tempo ladder on leaves rhythm practice, which never runs a ladder.
                rhythm = rhythm && !saved.tempoLadder,
                chunks = saved.chunks,
                handsInTurn = saved.handsInTurn,
                metronome = saved.metronome,
            )
        val before = beforePerformance
        // During a performance its settings stay as they are; the piece's are those shown again when it is left.
        if (_ui.value.performance != null && before != null) beforePerformance = before.restored() else _ui.update { it.restored() }
        settingsFor = s?.let { it to id }
        // The first-use defaults are kept as the scale's own: they would turn the ladder off once it has history.
        if (s != null && firstScale && s.settingsRead.isCompleted) keepShownSettings(s, id)
    }

    /** Keeps the practice settings shown now as the active profile's settings of the piece (AN31). */
    private fun rememberSettings() {
        if (_ui.value.performance != null) return
        val (s, id) = settingsFor ?: return
        if (s !== slot) return
        val u = _ui.value
        val now = PieceSettings(u.hands, u.section, u.tempoPercent, u.tempoLadder, u.chunks, u.handsInTurn, u.metronome)
        if ((s.settings[id] ?: defaultSettings(s, id)) == now) return
        if (!s.settingsRead.isCompleted || s.settingsFailed) s.settingsEditedEarly += id
        keepShownSettings(s, id)
    }

    private fun keepShownSettings(
        s: Slot,
        id: String,
    ) {
        val u = _ui.value
        val now = PieceSettings(u.hands, u.section, u.tempoPercent, u.tempoLadder, u.chunks, u.handsInTurn, u.metronome)
        val unsavedScale = Scales.isScale(id) && id !in s.settings
        if (!unsavedScale && (s.settings[id] ?: defaultSettings(s, id)) == now) return
        // A scale's settings are always kept: its defaults change once it has been practised.
        s.settings = if (now == PieceSettings() && !Scales.isScale(id)) s.settings - id else s.settings + (id to now)
        saveSettings(s)
    }

    /** What a piece with no saved settings opens with: for a scale never practised, the tempo ladder on (ux.md "Scales"). */
    private fun defaultSettings(
        s: Slot?,
        id: String,
    ): PieceSettings =
        if (Scales.isScale(id) && s?.entries.orEmpty().none { it.scoreId == id }) PieceSettings(tempoLadder = true) else PieceSettings()

    private fun loadSettings(slot: Slot) {
        scope.launch {
            val read = slot.settingsRead
            val writable =
                try {
                    val saved = slot.settingsStore.load()
                    val early = slot.settingsEditedEarly
                    slot.settings = saved.filterKeys { it !in early } + slot.settings.filterKeys { it in early }
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (this@AppCore.slot === slot) _ui.update { it.copy(historyError = e.message ?: "The practice settings could not be read") }
                    val setAside = e is UnreadableHistoryException && e.setAside
                    slot.settingsFailed = !setAside
                    setAside
                }
            read.complete(writable)
            // Changes made before the read are written now that the file may be.
            if (writable && slot.settingsEditedEarly.isNotEmpty()) saveSettings(slot)
        }
    }

    private fun saveSettings(slot: Slot) {
        scope.launch {
            if (!slot.settingsRead.await()) return@launch
            historyWrites.withLock {
                if (slot.retired) return@withLock
                try {
                    slot.settingsStore.save(slot.settings)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (this@AppCore.slot === slot) {
                        _ui.update { it.copy(historyError = "Could not save the practice settings: ${e.message ?: "unknown error"}") }
                    }
                }
            }
        }
    }

    /** Back to the picker: no profile is active and none of their history is shown. */
    fun showProfilePicker() {
        val list = _profiles.value.list ?: return
        saveStoppedPractice()
        stopDemo()
        stopTempo()
        practice.stop()
        if (drillOn(_ui.value.screen) != null || _ui.value.screen == Screen.EAR || _ui.value.screen == Screen.INTERVALS) navigate(Screen.HOME)
        drill.setStore(null)
        keys.setStore(null)
        ear.setStore(null)
        intervals.setStore(null)
        closeTake()
        slot = null
        shelf.show(null, null)
        _history.value = emptyList()
        _profiles.update { it.copy(list = list.copy(activeId = null), managing = false) }
        _ui.update { it.copy(report = null, tempoReport = null, ladderReport = null, historyError = null, lastTakeId = null) }
    }

    /** Opens the profiles dialog: add, rename and delete players (D11). */
    fun openProfiles() {
        _profiles.update { it.copy(managing = true, error = null) }
    }

    fun closeProfiles() {
        _profiles.update { it.copy(managing = false, error = null) }
    }

    /** Runs a change on the profile list and saves it. */
    private fun changeProfiles(change: (ProfileList) -> ProfileList): Boolean {
        val list = _profiles.value.list ?: return false
        val next =
            try {
                change(list)
            } catch (e: IllegalArgumentException) {
                _profiles.update { it.copy(error = e.message) }
                return false
            }
        _profiles.update { it.copy(list = next, error = null) }
        scope.launch {
            historyWrites.withLock {
                try {
                    saveProfiles(change(savedProfiles ?: next))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _profiles.update { it.copy(error = "Could not save the profiles: ${e.message ?: "unknown error"}") }
                }
            }
        }
        return true
    }

    fun addProfile(
        nickname: String,
        picture: String,
    ): Boolean {
        val id by lazy { newProfileId() }
        return changeProfiles({ Profiles.add(it, id, nickname, picture) })
    }

    fun updateProfile(
        id: String,
        nickname: String,
        picture: String,
    ): Boolean = changeProfiles({ Profiles.update(it, id, nickname, picture) })

    /**
     * Deletes a profile and its history (the UI asks again first). The list without the profile is
     * saved before the file goes, so a failed save never loses a listed profile's history; a crash in
     * between leaves an unlisted file, which is kept (files are never removed for being unlisted).
     * If either step fails the profile comes back, is listed on disk again and keeps its history slot.
     */
    fun deleteProfile(id: String): Boolean {
        val state = _profiles.value
        val list = state.list ?: return false
        val index = list.profiles.indexOfFirst { it.id == id }
        val next =
            try {
                Profiles.remove(list, id)
            } catch (e: IllegalArgumentException) {
                _profiles.update { it.copy(error = e.message) }
                return false
            }
        val profile = list.profiles[index]
        _profiles.update { it.copy(list = next, error = null) }
        // A drill set still being saved for this profile must not recreate its file.
        drill.forget(id)
        keys.forget(id)
        ear.forget(id)
        intervals.forget(id)
        shelf.forget(id)
        if (slot?.profileId == id) {
            showProfilePicker()
            _profiles.update { it.copy(managing = true) }
        }
        scope.launch {
            historyWrites.withLock {
                val base = savedProfiles ?: next
                val onDisk = base.profiles.firstOrNull { it.id == id } ?: profile
                var unlisted = false
                try {
                    if (base.profiles.any { it.id == id }) saveProfiles(Profiles.remove(base, id))
                    unlisted = true
                    profileStore.deleteHistory(id)
                    // Inside the lock, so no queued save of this profile writes its file again.
                    slots.remove(id)?.retired = true
                    setAsideNotices.remove(id)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _profiles.update { s ->
                        val now = s.list ?: return@update s
                        if (now.profiles.any { it.id == id }) s else s.copy(list = withProfileAt(now, profile, index))
                    }
                    val relisted =
                        !unlisted ||
                            try {
                                savedProfiles?.let { if (it.profiles.none { p -> p.id == id }) saveProfiles(withProfileAt(it, onDisk, index)) }
                                true
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                false
                            }
                    val why = e.message ?: "unknown error"
                    _profiles.update {
                        it.copy(
                            error =
                                "Could not delete ${profile.nickname}: $why" +
                                    if (relisted) "" else ". Its history is still on this device but the profile list could not be saved",
                        )
                    }
                }
            }
        }
        return true
    }

    private fun withProfileAt(
        list: ProfileList,
        profile: Profile,
        index: Int,
    ) = list.copy(profiles = list.profiles.toMutableList().apply { add(minOf(index, size), profile) })

    fun dismissProfileError() {
        _profiles.update { it.copy(error = null) }
    }

    fun close() {
        // The scope is going away, so a stopped practice is written here, waiting a moment at most.
        stoppedPracticeSlot()?.let { s ->
            runCatching {
                runBlocking(Dispatchers.IO) {
                    withTimeoutOrNull(CLOSE_SAVE_MS) {
                        if (s.loaded.await()) historyWrites.withLock { if (!s.retired) s.store.save(s.entries) }
                    }
                }
            }
        }
        stopDemo()
        closeTake()
        tempoJob?.cancel()
        loadJob?.cancel()
        renderJob?.cancel()
        synth.stop()
    }
}
