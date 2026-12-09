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
import pianocoach.drill.DrillAnswer
import pianocoach.drill.DrillFile
import pianocoach.drill.DrillNotation
import pianocoach.drill.DrillNote
import pianocoach.drill.DrillPrompt
import pianocoach.drill.DrillRecord
import pianocoach.drill.NoteDrill
import pianocoach.input.KeyEvent
import java.io.IOException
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
    /** The prompt engraved by Verovio; null while it engraves or where it cannot (the label is shown instead). */
    val svg: String? = null,
    /** Keys are graded only once the prompt is on screen. */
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
) {
    /** The length of a set; the app keeps one minute, tests may shorten it. */
    var setMs: Long = NoteDrill.SET_MS

    private val _ui = MutableStateFlow(DrillUi())
    val ui: StateFlow<DrillUi> = _ui.asStateFlow()

    private val _sets = MutableStateFlow<List<DrillRecord>>(emptyList())

    /** The active profile's finished sets, newest first. */
    val sets: StateFlow<List<DrillRecord>> = _sets.asStateFlow()

    private var store: DrillStore? = null
    private var storeToken = 0
    private var drill: NoteDrill? = null
    private var ticker: Job? = null
    private var step: Job? = null
    private var feedbackJob: Job? = null

    /** Shows [store]'s sets: the active profile's, or none when no profile is active. Stops a running set. */
    fun setStore(store: DrillStore?) {
        stop()
        this.store = store
        _sets.value = emptyList()
        val token = ++storeToken
        if (store == null) return
        scope.launch {
            val loaded =
                try {
                    store.load()
                } catch (e: UnreadableHistoryException) {
                    if (token == storeToken) _ui.update { it.copy(error = e.message) }
                    return@launch
                } catch (e: IOException) {
                    if (token == storeToken) _ui.update { it.copy(error = "The note reading sets could not be read") }
                    return@launch
                }
            if (token == storeToken) _sets.value = loaded
        }
    }

    /** Starts a set at the level the last one ended on, with its weak notes coming back more. */
    fun start() {
        stop()
        val past = _sets.value
        val d = NoteDrill(past.firstOrNull()?.endLevel ?: 1, random(), DrillFile.weakNotes(past), setMs)
        drill = d
        _ui.value = DrillUi(running = true, level = d.level, setMs = setMs, remainingMs = setMs)
        showNext(d)
        ticker =
            scope.launch {
                while (isActive && drill === d) {
                    delay(TICK_MS)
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
                if (key.pitch in _ui.value.held) _ui.update { it.copy(held = it.held - key.pitch) }
            }
        }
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
                d.shown(clockMs())
                _ui.update { it.copy(svg = svg, ready = true) }
            }
    }

    private fun finish(d: NoteDrill) {
        if (drill !== d) return
        drill = null
        ticker?.cancel()
        step?.cancel()
        feedbackJob?.cancel()
        val record = d.record(wallClockMs())
        val all = (listOf(record) + _sets.value).take(MAX_SETS)
        _sets.value = all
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
        scope.launch {
            try {
                target.save(all)
            } catch (e: IOException) {
                if (token == storeToken) _ui.update { it.copy(error = "This set could not be saved") }
            }
        }
    }

    companion object {
        const val TICK_MS = 200L

        /** How long a right answer stays tinted before the next prompt. */
        const val RIGHT_MS = 350L

        /** How long a miss stays tinted and named. */
        const val WRONG_MS = 1_000L

        /** Sets kept per profile. */
        const val MAX_SETS = 500
    }
}
