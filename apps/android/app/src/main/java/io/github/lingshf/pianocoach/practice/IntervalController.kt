package io.github.lingshf.pianocoach.practice

import io.github.lingshf.pianocoach.history.IntervalStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import pianocoach.drill.DrillNotation
import pianocoach.drill.IntervalAnswer
import pianocoach.drill.IntervalDrill
import pianocoach.drill.IntervalPrompt
import pianocoach.drill.IntervalRecord
import pianocoach.input.KeyEvent
import java.io.IOException
import java.util.IdentityHashMap
import kotlin.random.Random

data class IntervalUi(
    val running: Boolean = false,
    val level: Int = 1,
    val prompt: IntervalPrompt? = null,
    /** The prompt's number in the set, from 1. */
    val number: Int = 0,
    val total: Int = IntervalDrill.PROMPTS,
    /** "Listen…": the prompt is sounding and keys are ignored. */
    val listening: Boolean = false,
    /** The app went to the background before the prompt had sounded: it waits for Replay, keys are ignored. */
    val interrupted: Boolean = false,
    /** Notes played right so far: in order, or held down together. */
    val count: Int = 0,
    val notesShown: Boolean = false,
    /** The shown prompt engraved by Verovio; null while it engraves or if it could not be (its names show instead). */
    val svg: String? = null,
    val feedback: DrillFeedback? = null,
    val answered: Int = 0,
    val rightFirstTry: Int = 0,
    val replays: Int = 0,
    /** The finished set; shown until Again or Back. */
    val summary: IntervalRecord? = null,
    val error: String? = null,
)

/**
 * The Intervals and chords ear drill on Android (AN49, docs/ux.md "Intervals and chords"): runs one [IntervalDrill]
 * set, sounding each prompt with [play] (the demo output: the pitches, and whether together; it returns an error
 * message if nothing could sound) and grading the keys played. A set starts only after the profile's saved sets were
 * read; a failed read is never taken as none and nothing is written after one. Finished sets are saved to the
 * active profile's [IntervalStore]. Everything runs on [scope].
 */
class IntervalController(
    private val scope: CoroutineScope,
    private val engrave: suspend (String) -> String?,
    private val play: suspend (List<Int>, Boolean) -> String?,
    private val clockMs: () -> Long,
    private val wallClockMs: () -> Long,
    private val random: () -> Random = { Random.Default },
) {
    private val _ui = MutableStateFlow(IntervalUi())
    val ui: StateFlow<IntervalUi> = _ui.asStateFlow()

    private val _sets = MutableStateFlow<List<IntervalRecord>>(emptyList())

    /** The active profile's finished sets, newest first. */
    val sets: StateFlow<List<IntervalRecord>> = _sets.asStateFlow()

    private var store: IntervalStore? = null
    private var storeId: String? = null
    private var storeToken = 0
    private var loaded = false

    private val _historyRead = MutableStateFlow(HistoryRead.READY)

    /** Whether the active profile's sets are known; Start is off until they are, and Try again is offered after a failure. */
    val historyRead: StateFlow<HistoryRead> = _historyRead.asStateFlow()

    private var loading: Job? = null

    private class Saving {
        val lock = Mutex()
        val pending = mutableListOf<IntervalRecord>()
        var committed: List<IntervalRecord>? = null
    }

    private val saving = IdentityHashMap<IntervalStore, Saving>()
    private val saves = mutableMapOf<String?, MutableSet<Job>>()
    private var drill: IntervalDrill? = null

    /** Sounding the prompt, waiting for the sets to be read, or waiting to show the next prompt. */
    private var step: Job? = null
    private var startInterrupted = false
    private var engraving: Job? = null
    private var feedbackJob: Job? = null

    /** Shows [store]'s sets: profile [profileId]'s, or none when no profile is active. Stops a running set. */
    fun setStore(
        store: IntervalStore?,
        profileId: String? = null,
    ) {
        stop()
        this.store = store
        storeId = profileId
        loaded = false
        _sets.value = emptyList()
        _ui.update { it.copy(error = null, summary = null) }
        val token = ++storeToken
        _historyRead.value = if (store == null) HistoryRead.READY else HistoryRead.LOADING
        loading = if (store == null) null else scope.launch { load(store, token) }
    }

    /** Try again after the sets could not be read: reads them again. It never starts a set by itself. */
    fun retryRead() {
        val target = store ?: return
        if (_historyRead.value != HistoryRead.FAILED) return
        val token = storeToken
        _ui.update { it.copy(error = null) }
        _historyRead.value = HistoryRead.LOADING
        loading = scope.launch { load(target, token) }
    }

    private suspend fun load(
        store: IntervalStore,
        token: Int,
    ) {
        val read =
            try {
                store.load()
            } catch (e: UnreadableHistoryException) {
                if (token != storeToken) return
                loaded = e.setAside
                if (loaded) _ui.update { it.copy(error = e.message) }
                _historyRead.value = if (loaded) HistoryRead.READY else HistoryRead.FAILED
                return
            } catch (e: IOException) {
                if (token == storeToken) _historyRead.value = HistoryRead.FAILED
                return
            }
        if (token != storeToken) return
        loaded = true
        _sets.value = merge(_sets.value, read)
        _historyRead.value = HistoryRead.READY
    }

    /** Profile [profileId] is being deleted: a save still on its way for it is dropped, not written. */
    fun forget(profileId: String) {
        saves.remove(profileId)?.forEach { it.cancel() }
    }

    /**
     * Starts a set at the level the last one ended on. While the profile's sets are still being read it waits for
     * them; if they could not be read nothing starts (the screen offers Try again and Back).
     */
    fun start() {
        stop()
        _ui.update { it.copy(summary = null) }
        if (store == null || loaded) {
            begin()
            return
        }
        if (_historyRead.value != HistoryRead.LOADING) return
        val token = storeToken
        val wait = loading
        step =
            scope.launch {
                wait?.join()
                if (token != storeToken || !loaded) return@launch
                step = null
                begin(play = !startInterrupted)
            }
    }

    private fun begin(play: Boolean = true) {
        startInterrupted = false
        val d = IntervalDrill(_sets.value.firstOrNull()?.endLevel ?: 1, random())
        drill = d
        _ui.value = IntervalUi(running = true, level = d.level, error = _ui.value.error)
        showNext(d, play)
    }

    /** Leaves the drill; a set still running keeps nothing, and a prompt sounding stops. */
    fun stop() {
        drill = null
        startInterrupted = false
        step?.cancel()
        engraving?.cancel()
        feedbackJob?.cancel()
        step = null
        engraving = null
        feedbackJob = null
        _ui.update { IntervalUi(error = it.error, summary = it.summary) }
    }

    /** Replay: the prompt sounds again and the answer starts again; not a miss. After [interrupt] it is not counted. */
    fun replay() {
        val d = drill ?: return
        if (d.prompt == null || _ui.value.listening) return
        if (!_ui.value.interrupted) d.replay()
        feedbackJob?.cancel()
        _ui.update { it.copy(replays = d.replays, feedback = null, interrupted = false) }
        listen(d, 0)
    }

    /** The app went to the background: a prompt sounding (or about to) stops and waits for Replay. */
    fun interrupt() {
        val s = step ?: return
        if (!s.isActive) return
        val d = drill
        if (d == null) {
            startInterrupted = true
            return
        }
        s.cancel()
        step = null
        if (d.prompt == null) showNext(d, play = false) else _ui.update { it.copy(listening = false, interrupted = true, count = 0) }
    }

    /** Show notes: the prompt is engraved and stays shown until it is answered; a miss. */
    fun showNotes() {
        val d = drill ?: return
        val p = d.prompt ?: return
        if (d.notesShown) return
        d.showNotes()
        _ui.update { it.copy(notesShown = true, svg = null) }
        engraving =
            scope.launch {
                val svg =
                    try {
                        engrave(DrillNotation.mei(p))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                if (drill === d && _ui.value.prompt === p && !svg.isNullOrBlank()) _ui.update { it.copy(svg = svg) }
            }
    }

    fun onKey(key: KeyEvent) {
        val d = drill ?: return
        if (key is KeyEvent.Released) {
            d.onReleased(key.pitch)
            if (d.prompt != null && d.answering) _ui.update { it.copy(count = d.count) }
            return
        }
        if (key !is KeyEvent.Played) return
        when (val answer = d.onPlayed(key.pitch, key.timeMs)) {
            IntervalAnswer.Ignored -> {}
            is IntervalAnswer.Progress -> _ui.update { it.copy(count = answer.count) }
            is IntervalAnswer.Wrong -> {
                _ui.update { it.copy(count = 0) }
                showFeedback(DrillFeedback(false, answer.played), DrillController.WRONG_MS)
            }
            is IntervalAnswer.Right -> {
                feedbackJob?.cancel()
                _ui.update {
                    it.copy(
                        count = answer.prompt.pitches.size,
                        level = d.level,
                        answered = d.answered,
                        rightFirstTry = d.rightFirstTry,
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

    private fun showNext(
        d: IntervalDrill,
        play: Boolean = true,
    ) {
        val p = d.next()
        if (p == null) {
            finish(d)
            return
        }
        feedbackJob?.cancel()
        engraving?.cancel()
        _ui.update {
            it.copy(
                prompt = p,
                number = d.answered + 1,
                listening = play,
                interrupted = !play,
                count = 0,
                notesShown = false,
                svg = null,
                feedback = null,
                level = d.level,
            )
        }
        if (play) listen(d, LEAD_MS)
    }

    private fun listen(
        d: IntervalDrill,
        leadMs: Long,
    ) {
        val p = d.prompt ?: return
        step?.cancel()
        _ui.update { it.copy(listening = true, count = 0) }
        step =
            scope.launch {
                delay(leadMs)
                val error = play(p.pitches, p.together)
                if (drill !== d || d.prompt !== p) return@launch
                if (error != null) {
                    stop()
                    _ui.update { it.copy(error = "$PLAY_ERROR $error") }
                    return@launch
                }
                d.listened(clockMs())
                _ui.update { it.copy(listening = false) }
            }
    }

    private fun finish(d: IntervalDrill) {
        if (drill !== d) return
        drill = null
        step?.cancel()
        engraving?.cancel()
        feedbackJob?.cancel()
        val record = d.record(wallClockMs())
        _sets.value = merge(listOf(record), _sets.value)
        _ui.update {
            it.copy(running = false, prompt = null, listening = false, notesShown = false, svg = null, feedback = null, summary = record)
        }
        val target = store ?: return
        val token = storeToken
        val id = storeId
        val state = saving.getOrPut(target) { Saving() }
        state.pending += record
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    // A set only starts once the sets were read, but the profile may have changed since.
                    val read = if (token == storeToken && loaded) emptyList() else target.load()
                    state.lock.withLock {
                        val shown = if (token == storeToken) _sets.value else emptyList()
                        val sets = merge(merge(state.pending, read), merge(state.committed.orEmpty(), shown))
                        target.save(sets)
                        state.committed = sets
                        state.pending.removeAll(sets)
                        if (token == storeToken) _sets.value = merge(_sets.value, sets)
                    }
                } catch (e: UnreadableHistoryException) {
                    if (token == storeToken) _ui.update { it.copy(error = DrillController.SAVE_ERROR) }
                } catch (e: IOException) {
                    if (token == storeToken) _ui.update { it.copy(error = DrillController.SAVE_ERROR) }
                }
            }
        saves.getOrPut(id) { mutableSetOf() } += job
        job.invokeOnCompletion { saves[id]?.remove(job) }
        job.start()
    }

    private fun merge(
        a: List<IntervalRecord>,
        b: List<IntervalRecord>,
    ): List<IntervalRecord> = (a + b).distinct().sortedByDescending { it.finishedAtMs }.take(DrillController.MAX_SETS)

    companion object {
        /** A moment before each new prompt sounds. */
        const val LEAD_MS = 600L

        /** How long a prompt answered right stays tinted before the next one. */
        const val RIGHT_MS = 700L

        const val PLAY_ERROR = "The prompt could not be played, so this set stopped:"

        const val READ_ERROR = "Your sets could not be read."
    }
}
