package io.github.lingshf.pianocoach.practice

import io.github.lingshf.pianocoach.history.EarStore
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
import pianocoach.drill.EarAnswer
import pianocoach.drill.EarDrill
import pianocoach.drill.EarPhrase
import pianocoach.drill.EarRecord
import pianocoach.input.KeyEvent
import java.io.IOException
import java.util.IdentityHashMap
import kotlin.random.Random

data class EarUi(
    val running: Boolean = false,
    val level: Int = 1,
    val phrase: EarPhrase? = null,
    /** The phrase's number in the set, from 1. */
    val number: Int = 0,
    val total: Int = EarDrill.PHRASES,
    /** "Listen…": the phrase is playing and keys are ignored. */
    val listening: Boolean = false,
    /** The app went to the background before the phrase had played: it waits for Replay, keys are ignored. */
    val interrupted: Boolean = false,
    /** Notes of the phrase played right so far. */
    val count: Int = 0,
    /** Show notes was used: the phrase is shown until it is played right. */
    val notesShown: Boolean = false,
    /** The shown phrase engraved by Verovio; null while it engraves or if it could not be (its names show instead). */
    val svg: String? = null,
    val feedback: DrillFeedback? = null,
    val answered: Int = 0,
    val rightFirstTry: Int = 0,
    val replays: Int = 0,
    /** The finished set; shown until Again or Back. */
    val summary: EarRecord? = null,
    val error: String? = null,
)

/**
 * The Play it back ear drill on Android (AN45, docs/ux.md "Play it back"): runs one [EarDrill] set, playing each
 * phrase with [play] (the demo output; it returns an error message if nothing could sound) and grading the keys
 * played back. Finished sets are saved to the active profile's [EarStore]. Everything runs on [scope]; [clockMs]
 * is the keys' clock, [wallClockMs] dates the sets.
 */
class EarController(
    private val scope: CoroutineScope,
    private val engrave: suspend (String) -> String?,
    private val play: suspend (List<Int>) -> String?,
    private val clockMs: () -> Long,
    private val wallClockMs: () -> Long,
    private val random: () -> Random = { Random.Default },
) {
    private val _ui = MutableStateFlow(EarUi())
    val ui: StateFlow<EarUi> = _ui.asStateFlow()

    private val _sets = MutableStateFlow<List<EarRecord>>(emptyList())

    /** The active profile's finished sets, newest first. */
    val sets: StateFlow<List<EarRecord>> = _sets.asStateFlow()

    private var store: EarStore? = null
    private var storeId: String? = null
    private var storeToken = 0
    private var loaded = false

    private val _historyRead = MutableStateFlow(HistoryRead.READY)

    /** Whether the active profile's sets are known; while they could not be read, Home offers Try again, not Start. */
    val historyRead: StateFlow<HistoryRead> = _historyRead.asStateFlow()

    /** Reading the active profile's sets; a set starts only once they are known (its level comes from them). */
    private var loading: Job? = null

    /** Per store, as in [DrillController]: what is still to be saved and what was saved last. */
    private class Saving {
        val lock = Mutex()
        val pending = mutableListOf<EarRecord>()
        var committed: List<EarRecord>? = null
    }

    private val saving = IdentityHashMap<EarStore, Saving>()
    private val saves = mutableMapOf<String?, MutableSet<Job>>()
    private var drill: EarDrill? = null

    /** Playing the phrase, or waiting to show the next one. */
    private var step: Job? = null

    /** The app went to the background while a set was waiting for the profile's sets: its first phrase waits for Replay. */
    private var startInterrupted = false
    private var engraving: Job? = null
    private var feedbackJob: Job? = null

    /** Shows [store]'s sets: profile [profileId]'s, or none when no profile is active. Stops a running set. */
    fun setStore(
        store: EarStore?,
        profileId: String? = null,
    ) {
        stop()
        this.store = store
        storeId = profileId
        loaded = false
        _sets.value = emptyList()
        val token = ++storeToken
        _historyRead.value = if (store == null) HistoryRead.READY else HistoryRead.LOADING
        loading = if (store == null) null else scope.launch { load(store, token) }
    }

    /** Try again after the sets could not be read: reads them again; nothing is written until a read succeeds. */
    fun retryRead() {
        val target = store ?: return
        if (_historyRead.value != HistoryRead.FAILED) return
        val token = storeToken
        _ui.update { it.copy(error = null) }
        _historyRead.value = HistoryRead.LOADING
        loading = scope.launch { load(target, token) }
    }

    private suspend fun load(
        store: EarStore,
        token: Int,
    ) {
        val read =
            try {
                store.load()
            } catch (e: UnreadableHistoryException) {
                if (token != storeToken) return
                loaded = e.setAside
                _ui.update { it.copy(error = e.message) }
                _historyRead.value = if (loaded) HistoryRead.READY else HistoryRead.FAILED
                return
            } catch (e: IOException) {
                if (token == storeToken) {
                    _ui.update { it.copy(error = READ_ERROR) }
                    _historyRead.value = HistoryRead.FAILED
                }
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
     * them; if they cannot be read (and were not set aside), it reads them again, and no set starts without them.
     */
    fun start() {
        stop()
        val target = store
        if (target == null || loaded) {
            begin()
            return
        }
        val token = storeToken
        val wait = loading
        _ui.update { EarUi(running = true, listening = true, error = it.error) }
        step =
            scope.launch {
                wait?.join()
                if (token != storeToken) return@launch
                if (!loaded) {
                    _historyRead.value = HistoryRead.LOADING
                    load(target, token)
                }
                if (token != storeToken) return@launch
                if (loaded) {
                    step = null
                    begin(play = !startInterrupted)
                } else {
                    _ui.update { EarUi(error = it.error ?: READ_ERROR) }
                }
            }
    }

    private fun begin(play: Boolean = true) {
        startInterrupted = false
        val d = EarDrill(_sets.value.firstOrNull()?.endLevel ?: 1, random())
        drill = d
        _ui.value = EarUi(running = true, level = d.level, error = _ui.value.error)
        showNext(d, play)
    }

    /** Leaves the drill; a set still running keeps nothing, and a phrase playing stops. */
    fun stop() {
        drill = null
        startInterrupted = false
        step?.cancel()
        engraving?.cancel()
        feedbackJob?.cancel()
        step = null
        engraving = null
        feedbackJob = null
        _ui.update { EarUi(error = it.error) }
    }

    /** Replay: the phrase plays again and the answer starts again; not a miss. After [interrupt] it is not counted. */
    fun replay() {
        val d = drill ?: return
        if (d.phrase == null || _ui.value.listening) return
        if (!_ui.value.interrupted) d.replay()
        feedbackJob?.cancel()
        _ui.update { it.copy(replays = d.replays, feedback = null, interrupted = false) }
        listen(d, 0)
    }

    /**
     * The app went to the background: a phrase playing (or about to) stops and is not resumed by itself; the
     * player taps Replay to hear it. An answer already open is left as it is. A set still waiting for the profile's
     * sets keeps waiting, but its first phrase then waits for Replay too.
     */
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
        if (d.phrase == null) showNext(d, play = false) else _ui.update { it.copy(listening = false, interrupted = true, count = 0) }
    }

    /** Show notes: the phrase is engraved and stays shown until it is played right; a miss. */
    fun showNotes() {
        val d = drill ?: return
        val p = d.phrase ?: return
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
                if (drill === d && d.phrase === p && !svg.isNullOrBlank()) _ui.update { it.copy(svg = svg) }
            }
    }

    fun onKey(key: KeyEvent) {
        val d = drill ?: return
        if (key !is KeyEvent.Played) return
        when (val answer = d.onPlayed(key.pitch, key.timeMs)) {
            EarAnswer.Ignored -> {}
            is EarAnswer.Progress -> _ui.update { it.copy(count = answer.count) }
            is EarAnswer.Wrong -> {
                _ui.update { it.copy(count = 0) }
                showFeedback(DrillFeedback(false, answer.played), DrillController.WRONG_MS)
            }
            is EarAnswer.Right -> {
                feedbackJob?.cancel()
                _ui.update {
                    it.copy(
                        count = answer.phrase.notes.size,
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
        d: EarDrill,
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
                phrase = p,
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

    /** Plays the open phrase after [leadMs]; the answer opens once it has finished playing. */
    private fun listen(
        d: EarDrill,
        leadMs: Long,
    ) {
        val p = d.phrase ?: return
        step?.cancel()
        _ui.update { it.copy(listening = true, count = 0) }
        step =
            scope.launch {
                delay(leadMs)
                val error = play(p.pitches)
                if (drill !== d || d.phrase !== p) return@launch
                if (error != null) {
                    stop()
                    _ui.update { it.copy(error = "$PLAY_ERROR $error") }
                    return@launch
                }
                d.listened(clockMs())
                _ui.update { it.copy(listening = false) }
            }
    }

    private fun finish(d: EarDrill) {
        if (drill !== d) return
        drill = null
        step?.cancel()
        engraving?.cancel()
        feedbackJob?.cancel()
        val record = d.record(wallClockMs())
        _sets.value = merge(listOf(record), _sets.value)
        _ui.update {
            it.copy(running = false, phrase = null, listening = false, notesShown = false, svg = null, feedback = null, summary = record)
        }
        val target = store ?: return
        val token = storeToken
        val id = storeId
        val state = saving.getOrPut(target) { Saving() }
        state.pending += record
        val job =
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    val read = if (token == storeToken && loaded) emptyList() else target.load()
                    state.lock.withLock {
                        val shown = if (token == storeToken) _sets.value else emptyList()
                        val sets = merge(merge(state.pending, read), merge(state.committed.orEmpty(), shown))
                        target.save(sets)
                        state.committed = sets
                        state.pending.removeAll(sets)
                        if (token == storeToken) {
                            loaded = true
                            _historyRead.value = HistoryRead.READY
                            _sets.value = merge(_sets.value, sets)
                        }
                    }
                } catch (e: IOException) {
                    if (token == storeToken) _ui.update { it.copy(error = DrillController.SAVE_ERROR) }
                }
            }
        saves.getOrPut(id) { mutableSetOf() } += job
        job.invokeOnCompletion { saves[id]?.remove(job) }
        job.start()
    }

    private fun merge(
        a: List<EarRecord>,
        b: List<EarRecord>,
    ): List<EarRecord> = (a + b).distinct().sortedByDescending { it.finishedAtMs }.take(DrillController.MAX_SETS)

    companion object {
        /** A moment before each new phrase plays. */
        const val LEAD_MS = 600L

        /** How long a phrase played right stays tinted before the next one. */
        const val RIGHT_MS = 700L

        const val PLAY_ERROR = "The phrase could not be played, so this set stopped:"

        const val READ_ERROR = "Your Play it back sets could not be read. Try again, or go back."
    }
}
