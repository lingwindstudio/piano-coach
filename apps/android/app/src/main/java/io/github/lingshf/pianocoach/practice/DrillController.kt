package io.github.lingshf.pianocoach.practice

import io.github.lingshf.pianocoach.history.DrillStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pianocoach.drill.DrillAnswer
import pianocoach.drill.DrillBank
import pianocoach.drill.DrillFile
import pianocoach.drill.DrillLevels
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillNote
import pianocoach.drill.DrillPrompt
import pianocoach.drill.DrillRecord
import pianocoach.drill.KeyLevels
import pianocoach.drill.NoteDrill
import pianocoach.input.KeyEvent
import java.io.IOException
import java.util.IdentityHashMap
import kotlin.random.Random

/** How the last key played on the open prompt went: tints its notes and, for a miss, names the key. */
data class DrillFeedback(
    val right: Boolean,
    val played: Int? = null,
) {
    val playedName: String? get() = played?.let(DrillNote::nameOf)
}

data class DrillUi(
    val running: Boolean = false,
    val level: Int = 1,
    val prompt: DrillPrompt? = null,
    /** The prompt engraved by Verovio; null while it engraves. */
    val svg: String? = null,
    /** Keys are graded, and the minute runs, only once the prompt is drawn on screen ([DrillController.onDrawn]). */
    val ready: Boolean = false,
    val answered: Int = 0,
    val rightFirstTry: Int = 0,
    val remainingMs: Long = NoteDrill.SET_MS,
    val setMs: Long = NoteDrill.SET_MS,
    /** Notes of an open chord held down so far. */
    val held: Set<Int> = emptySet(),
    val feedback: DrillFeedback? = null,
    /** The finished set; shown until Again or Back. */
    val summary: DrillRecord? = null,
    val error: String? = null,
) {
    val accuracyPercent: Int? get() = if (answered == 0) null else rightFirstTry * 100 / answered
}

/**
 * The note reading drill on Android (AN40, docs/ux.md "Note reading drill"): runs one [NoteDrill]
 * set against the keys played, engraves each prompt and saves finished sets to the active profile's
 * [DrillStore]. Everything runs on [scope]; [clockMs] is monotonic, [wallClockMs] dates the sets.
 */
class DrillController(
    private val scope: CoroutineScope,
    private val engrave: suspend (String) -> String?,
    private val clockMs: () -> Long,
    private val wallClockMs: () -> Long,
    private val random: () -> Random = { Random.Default },
    /** Note reading ([DrillLevels]), or keyboard geography ([KeyLevels]) whose prompts are named, not engraved. */
    val bank: DrillBank = DrillLevels,
) {
    /** The length of a set; the app keeps one minute, tests may shorten it. */
    var setMs: Long = NoteDrill.SET_MS

    private val _ui = MutableStateFlow(DrillUi())
    val ui: StateFlow<DrillUi> = _ui.asStateFlow()

    private val _sets = MutableStateFlow<List<DrillRecord>>(emptyList())

    /** The active profile's finished sets, newest first. */
    val sets: StateFlow<List<DrillRecord>> = _sets.asStateFlow()

    private var store: DrillStore? = null
    private var storeId: String? = null
    private var storeToken = 0

    /** Whether [_sets] holds everything in [store]: until then a finished set is saved only after reading it again. */
    private var loaded = false

    private val _historyRead = MutableStateFlow(HistoryRead.READY)

    /** Whether the active profile's sets are known: a set starts only then, at the level they reached. */
    val historyRead: StateFlow<HistoryRead> = _historyRead.asStateFlow()

    /** Start was asked for while the sets were being read: the set begins once they are. */
    private var startWhenRead = false

    /** Per store: what is still to be saved and what was saved last, so saves never roll each other back. */
    private class Saving {
        val lock = Mutex()

        /** Finished sets not yet written; kept through failed reads and writes until one succeeds. */
        val pending = mutableListOf<DrillRecord>()

        /** What this controller last wrote, or null before the first write. */
        var committed: List<DrillRecord>? = null
    }

    private val saving = IdentityHashMap<DrillStore, Saving>()

    /** Saves still on their way, by profile: [forget] cancels them when that profile is deleted. */
    private val saves = mutableMapOf<String?, MutableSet<Job>>()
    private var drill: NoteDrill? = null
    private var ticker: Job? = null
    private var step: Job? = null
    private var feedbackJob: Job? = null

    /**
     * Shows [store]'s sets: profile [profileId]'s, or none when no profile is active. Stops a running set.
     */
    fun setStore(
        store: DrillStore?,
        profileId: String? = null,
    ) {
        stop()
        this.store = store
        storeId = profileId
        loaded = false
        _sets.value = emptyList()
        val token = ++storeToken
        if (store == null) {
            _historyRead.value = HistoryRead.READY
            return
        }
        read(store, token)
    }

    private fun read(
        store: DrillStore,
        token: Int,
    ) {
        _historyRead.value = HistoryRead.LOADING
        scope.launch {
            val read =
                try {
                    store.load()
                } catch (e: UnreadableHistoryException) {
                    if (token != storeToken) return@launch
                    // A file moved aside leaves nothing to keep: from here on, empty is the truth.
                    loaded = e.setAside
                    // A file still in place is shown by [historyRead]'s notice instead.
                    if (e.setAside) _ui.update { it.copy(error = e.message) }
                    readDone()
                    return@launch
                } catch (e: IOException) {
                    if (token != storeToken) return@launch
                    // The failed read is shown by [historyRead]'s notice, with Try again and Back.
                    readDone()
                    return@launch
                }
            if (token != storeToken) return@launch
            loaded = true
            // A set may have finished while reading: keep it alongside what was read.
            _sets.value = merge(_sets.value, read)
            readDone()
        }
    }

    private fun readDone() {
        _historyRead.value = if (loaded) HistoryRead.READY else HistoryRead.FAILED
        val begin = startWhenRead && loaded
        startWhenRead = false
        if (begin) start()
    }

    /**
     * Try again after the sets could not be read: reads them again, and with [thenStart] starts a set once they are.
     * Nothing is written until a read succeeds.
     */
    fun retryRead(thenStart: Boolean = false) {
        val target = store ?: return
        if (_historyRead.value != HistoryRead.FAILED) return
        _ui.update { it.copy(error = null) }
        startWhenRead = thenStart
        read(target, storeToken)
    }

    /** Profile [profileId] is being deleted: a save still on its way for it is dropped, not written. */
    fun forget(profileId: String) {
        saves.remove(profileId)?.forEach { it.cancel() }
    }

    /**
     * Starts a set at the level the last one ended on, with its weak notes coming back more. Never from sets that
     * are not known: while they are read the set waits for them, and if they could not be read none starts.
     */
    fun start() {
        stop()
        if (store != null && !loaded) {
            startWhenRead = _historyRead.value == HistoryRead.LOADING
            return
        }
        val past = _sets.value
        val d = NoteDrill(past.firstOrNull()?.endLevel ?: 1, random(), DrillFile.weakNotes(past), setMs, bank)
        drill = d
        _ui.value = DrillUi(running = true, level = d.level, setMs = setMs, remainingMs = setMs, error = _ui.value.error)
        showNext(d)
        ticker =
            scope.launch {
                while (isActive && drill === d) {
                    delay(TICK_MS)
                    // The minute starts once the first prompt is on screen.
                    if (!d.started) continue
                    val now = clockMs()
                    if (d.isOver(now)) {
                        finish(d)
                        break
                    }
                    _ui.update { it.copy(remainingMs = d.remainingMs(now)) }
                }
            }
    }

    /** Leaves the drill; a set still running keeps nothing. */
    fun stop() {
        drill = null
        startWhenRead = false
        ticker?.cancel()
        step?.cancel()
        feedbackJob?.cancel()
        ticker = null
        step = null
        feedbackJob = null
        _ui.update { DrillUi(error = it.error) }
    }

    fun onKey(key: KeyEvent) {
        val d = drill ?: return
        when (key) {
            is KeyEvent.Played -> {
                if (!_ui.value.ready) return
                when (val answer = d.onPlayed(key.pitch, key.timeMs)) {
                    DrillAnswer.Ignored -> {}
                    DrillAnswer.Partial -> _ui.update { it.copy(held = it.held + key.pitch) }
                    is DrillAnswer.Wrong -> showFeedback(DrillFeedback(false, answer.played), WRONG_MS)
                    is DrillAnswer.Right -> {
                        feedbackJob?.cancel()
                        _ui.update {
                            it.copy(
                                ready = false,
                                level = d.level,
                                answered = d.answered,
                                rightFirstTry = d.rightFirstTry,
                                held = emptySet(),
                                feedback = DrillFeedback(true),
                            )
                        }
                        step =
                            scope.launch {
                                delay(RIGHT_MS)
                                if (drill === d) showNext(d)
                            }
                    }
                }
            }
            is KeyEvent.Released -> {
                d.onReleased(key.pitch)
                // The keys of an "Every" prompt stay found once played.
                val together = _ui.value.prompt?.together != false
                if (together && key.pitch in _ui.value.held) _ui.update { it.copy(held = it.held - key.pitch) }
            }
            is KeyEvent.Pedal -> {}
        }
    }

    /** The UI drew [prompt]'s engraving: keys count from now, and the first prompt starts the minute. */
    fun onDrawn(prompt: DrillPrompt) {
        val d = drill ?: return
        val ui = _ui.value
        if (d.prompt !== prompt || ui.prompt !== prompt || (prompt.clef != null && ui.svg == null) || ui.ready) return
        val now = clockMs()
        d.shown(now)
        _ui.update { it.copy(ready = true, remainingMs = d.remainingMs(now)) }
    }

    /** The UI could not draw [prompt]'s engraving: the set stops with a message rather than quizzing blind. */
    fun onDrawFailed(prompt: DrillPrompt) {
        val d = drill ?: return
        if (d.prompt === prompt) cannotShow()
    }

    /** Clears the summary after Back. */
    fun dismissSummary() {
        _ui.update { if (it.running) it else it.copy(summary = null) }
    }

    fun dismissError() {
        _ui.update { it.copy(error = null) }
    }

    private fun showFeedback(
        feedback: DrillFeedback,
        forMs: Long,
    ) {
        feedbackJob?.cancel()
        _ui.update { it.copy(feedback = feedback) }
        feedbackJob =
            scope.launch {
                delay(forMs)
                _ui.update { if (it.feedback === feedback) it.copy(feedback = null) else it }
            }
    }

    private fun showNext(d: NoteDrill) {
        val p = d.next(clockMs())
        if (p == null) {
            finish(d)
            return
        }
        feedbackJob?.cancel()
        _ui.update { it.copy(prompt = p, svg = null, ready = false, held = emptySet(), feedback = null, level = d.level) }
        // A named prompt has nothing to engrave: it is ready once the UI shows it.
        if (p.clef == null) return
        step =
            scope.launch {
                val svg =
                    try {
                        engrave(DrillNotation.mei(p))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                if (drill !== d || d.prompt !== p) return@launch
                if (svg.isNullOrBlank()) {
                    cannotShow()
                    return@launch
                }
                // Not ready yet: the UI acknowledges with onDrawn once the engraving is on screen.
                _ui.update { it.copy(svg = svg) }
            }
    }

    private fun cannotShow() {
        stop()
        _ui.update { it.copy(error = ENGRAVE_ERROR) }
    }

    private fun finish(d: NoteDrill) {
        if (drill !== d) return
        drill = null
        ticker?.cancel()
        step?.cancel()
        feedbackJob?.cancel()
        val record = d.record(wallClockMs())
        _sets.value = merge(listOf(record), _sets.value)
        _ui.update {
            it.copy(
                running = false,
                prompt = null,
                svg = null,
                ready = false,
                held = emptySet(),
                feedback = null,
                remainingMs = 0,
                summary = record,
            )
        }
        val target = store ?: return
        val token = storeToken
        val id = storeId
        val state = saving.getOrPut(target) { Saving() }
        state.pending += record
        val job =
            scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                try {
                    // What is on file was never read: read it now so saving cannot overwrite it. Until
                    // then the sets shown are only those finished here, and all of them are kept.
                    val read = if (token == storeToken && loaded) emptyList() else target.load()
                    state.lock.withLock {
                        // Built here, not before the read: a save that committed meanwhile is kept.
                        val shown = if (token == storeToken) _sets.value else emptyList()
                        val sets = merge(merge(state.pending, read), merge(state.committed.orEmpty(), shown))
                        target.save(sets)
                        state.committed = sets
                        state.pending.removeAll(sets)
                        if (token == storeToken) {
                            loaded = true
                            _sets.value = merge(_sets.value, sets)
                        }
                    }
                } catch (e: IOException) {
                    if (token == storeToken) _ui.update { it.copy(error = SAVE_ERROR) }
                }
            }
        saves.getOrPut(id) { mutableSetOf() } += job
        job.invokeOnCompletion { saves[id]?.remove(job) }
        job.start()
    }

    private fun merge(
        a: List<DrillRecord>,
        b: List<DrillRecord>,
    ): List<DrillRecord> = (a + b).distinct().sortedByDescending { it.finishedAtMs }.take(MAX_SETS)

    companion object {
        const val READ_ERROR = "Your sets could not be read. Try again, or go back."
        const val TICK_MS = 200L

        /** How long a right answer stays tinted before the next prompt. */
        const val RIGHT_MS = 350L

        /** How long a miss stays tinted and named. */
        const val WRONG_MS = 1_000L

        const val ENGRAVE_ERROR = "The note could not be drawn. Try again, or go back."
        const val SAVE_ERROR = "This set could not be saved; the sets on this device were left as they were."

        /** Sets kept per profile. */
        const val MAX_SETS = 500
    }
}

/** Reading a drill's sets for the active profile (docs/ux.md: a set starts only from sets that were read). */
enum class HistoryRead { LOADING, READY, FAILED }
