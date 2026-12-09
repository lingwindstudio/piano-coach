package io.github.lingshf.pianocoach.practice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import pianocoach.input.KeyEvent
import pianocoach.practice.GradeRecord
import pianocoach.practice.Section
import pianocoach.practice.TempoReport
import pianocoach.practice.TempoResult
import pianocoach.practice.TempoSession
import pianocoach.score.ExpectedEvent
import pianocoach.score.TempoPoint
import kotlin.math.roundToLong

/** What the UI shows about a tempo-mode run (AN11); derived only from [TempoSession]. */
data class TempoView(
    val totalEvents: Int,
    val bpm: Double,
    val tempoPercent: Int,
    val countInBeats: Int,
    val beatMs: Double,
    val started: Boolean,
    val paused: Boolean,
    val finished: Boolean,
    /** Song time when the view was published. */
    val songMs: Double,
    /** The first event not graded yet and the pitches of it already played; null once all are graded. */
    val next: Int?,
    val nextEvent: ExpectedEvent?,
    /** Song time [nextEvent] is due at (R6.2). */
    val nextDueMs: Double?,
    val matchedPitches: Set<Int>,
    val lastGrade: GradeRecord?,
    val lastResult: TempoResult? = null,
    val lastPlayed: Int? = null,
    val feedbackSeq: Long = 0,
) {
    /** Still in the count-in: song time before the first click after it. */
    val countingIn: Boolean get() = started && songMs < countInBeats * beatMs
}

/**
 * Feeds played notes into the one [TempoSession] (D1, D7). Thread-safe; times are milliseconds on
 * [clockMs]. Call [tick] as time passes so missed events show up without a key press.
 *
 * Grading depends only on when things happened, never on when they reached the app: every input
 * (start, pause, resume, played note) is kept with its time. A note stamped earlier than what the
 * session has already been advanced to (by [tick], [report] or a later note) arrives out of order,
 * so the run is rebuilt from the recorded inputs in time order and then advanced again. A note
 * that was delivered after its window was closed is therefore still graded by its own stamp.
 */
class TempoController(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private sealed interface Input {
        val atMs: Long

        data class Start(override val atMs: Long) : Input

        data class Pause(override val atMs: Long) : Input

        data class Resume(override val atMs: Long) : Input

        data class Play(override val atMs: Long, val pitch: Int) : Input
    }

    private class Setup(
        val events: List<ExpectedEvent>,
        val section: Section?,
        val markedBpm: Double,
        val percent: Int,
        val countIn: Int?,
        val tempoMap: List<TempoPoint>?,
        val minPercent: Int,
    )

    private var setup: Setup? = null
    private var session: TempoSession? = null
    private val inputs = ArrayList<Input>()

    /** The pass before this one (kept by [prepare]), still graded by notes stamped before this pass began. */
    private class Previous(
        val setup: Setup,
        val inputs: ArrayList<Input>,
        val endMs: Long,
    )

    private var previous: Previous? = null
    private val _previousReport = MutableStateFlow<TempoReport?>(null)

    /** The kept previous pass's report each time a late note regrades it. */
    val previousReport: StateFlow<TempoReport?> = _previousReport.asStateFlow()

    /** The latest time the session has been advanced to. */
    private var appliedMs = Long.MIN_VALUE
    private var seq = 0L
    private val _view = MutableStateFlow<TempoView?>(null)
    val view: StateFlow<TempoView?> = _view.asStateFlow()

    /**
     * Prepares a run that has not started; [begin] starts the count-in. With [keepPrevious] a finished run
     * is kept, so a note stamped before the new run begins still grades it (see [previousReport]).
     */
    @Synchronized
    fun prepare(
        events: List<ExpectedEvent>,
        section: Section?,
        markedBpm: Double,
        tempoPercent: Int,
        countInBeats: Int? = null,
        tempoMap: List<TempoPoint>? = null,
        minPercent: Int = TempoSession.MIN_PERCENT,
        keepPrevious: Boolean = false,
    ): TempoSession {
        val old = setup
        previous =
            when {
                !keepPrevious -> null
                old != null && session?.finished == true -> Previous(old, ArrayList(inputs), appliedMs).also { _previousReport.value = null }
                // The pass after it prepared again (a late note changed the ladder's move): the same previous pass.
                else -> previous
            }
        seq = 0
        inputs.clear()
        appliedMs = Long.MIN_VALUE
        setup = Setup(events, section, markedBpm, tempoPercent, countInBeats, tempoMap, minPercent)
        return fresh().also {
            session = it
            publish(null, null)
        }
    }

    private fun fresh(): TempoSession {
        val u = setup!!
        return TempoSession(u.events, u.section, u.markedBpm, u.percent, u.countIn, tempoMap = u.tempoMap, minPercent = u.minPercent)
    }

    /** Drops the pass under way and makes the kept previous pass current again, finished as it was. */
    @Synchronized
    fun dropToPrevious() {
        val p = previous ?: return
        previous = null
        setup = p.setup
        inputs.clear()
        inputs += p.inputs
        appliedMs = p.endMs
        session = fresh().also { s -> inputs.forEach { apply(s, it) } }.also { it.advance(p.endMs) }
        publish(null, null)
    }

    @Synchronized
    fun stop() {
        setup = null
        session = null
        previous = null
        inputs.clear()
        _view.value = null
    }

    @Synchronized
    fun begin() {
        val s = session ?: return
        if (s.started) return
        record(Input.Start(now()))
        publish()
    }

    @Synchronized
    fun onKey(key: KeyEvent): TempoResult? {
        session ?: return null
        if (key !is KeyEvent.Played) return null
        val clock = clockMs()
        // A stamp from the future (or none) counts as now.
        val at = key.timeMs.takeIf { it > 0 }?.coerceAtMost(clock) ?: clock
        val p = previous
        val begun = inputs.firstOrNull { it is Input.Start }?.atMs
        if (p != null && at <= p.endMs && (begun == null || at < begun)) return regradePrevious(p, Input.Play(at, key.pitch))
        val result = record(Input.Play(at, key.pitch)) ?: TempoResult.IGNORED
        if (result != TempoResult.IGNORED) seq++
        publish(result, key.pitch)
        return result
    }

    @Synchronized
    fun pause() {
        val s = session ?: return
        if (!s.started || s.paused || s.finished) return
        record(Input.Pause(now()))
        publish()
    }

    @Synchronized
    fun resume() {
        val s = session ?: return
        if (!s.paused) return
        record(Input.Resume(now()))
        publish()
    }

    private fun regradePrevious(
        p: Previous,
        input: Input.Play,
    ): TempoResult {
        val at = p.inputs.indexOfFirst { it.atMs > input.atMs }.let { if (it < 0) p.inputs.size else it }
        p.inputs.add(at, input)
        val u = p.setup
        val s = TempoSession(u.events, u.section, u.markedBpm, u.percent, u.countIn, tempoMap = u.tempoMap, minPercent = u.minPercent)
        var result: TempoResult? = null
        for (i in p.inputs) {
            val r = apply(s, i)
            if (i === input) result = r
        }
        s.advance(p.endMs)
        _previousReport.value = s.report(p.endMs)
        return result ?: TempoResult.IGNORED
    }

    /** Song time now, or null when nothing is running. */
    @Synchronized
    fun songTime(): Double? = session?.takeIf { it.started }?.songTime(now())

    /** The clock time the first event of the running session was due at, seen from clock time [atMs]; null when none runs. */
    @Synchronized
    fun firstDueClockMs(atMs: Long): Long? {
        val s = session?.takeIf { it.started } ?: return null
        val due = s.due.firstOrNull() ?: return null
        return atMs - (s.songTime(atMs) - due).roundToLong()
    }

    /** Closes expired windows (missed events) and republishes. */
    @Synchronized
    fun tick() {
        val s = session ?: return
        val before = s.nextEvent()
        s.advance(now())
        // An event the clock just graded missed is newer than the last played result.
        if (s.nextEvent() != before) publish(null, null) else publish()
    }

    @Synchronized
    fun report(): TempoReport? = session?.report(now())

    /** The clock, also marking that the session is advanced to it. */
    private fun now(): Long = clockMs().also { appliedMs = maxOf(appliedMs, it) }

    /** Applies [input] in time order; returns the result for a played note. */
    private fun record(input: Input): TempoResult? {
        val s = session!!
        if (input.atMs >= appliedMs || inputs.isEmpty()) {
            inputs += input
            appliedMs = maxOf(appliedMs, input.atMs)
            return apply(s, input)
        }
        // Out of order: rebuild the run from all inputs in time order, then bring it back up to date.
        val at = inputs.indexOfFirst { it.atMs > input.atMs }.let { if (it < 0) inputs.size else it }
        inputs.add(at, input)
        val rebuilt = fresh()
        var result: TempoResult? = null
        for (i in inputs) {
            val r = apply(rebuilt, i)
            if (i === input) result = r
        }
        rebuilt.advance(appliedMs)
        session = rebuilt
        return result
    }

    private fun apply(
        s: TempoSession,
        input: Input,
    ): TempoResult? =
        when (input) {
            is Input.Start -> null.also { s.start(input.atMs) }
            is Input.Pause -> null.also { s.pause(input.atMs) }
            is Input.Resume -> null.also { s.resume(input.atMs) }
            is Input.Play -> s.play(input.pitch, input.atMs)
        }

    private fun publish(
        result: TempoResult? = _view.value?.lastResult,
        played: Int? = _view.value?.lastPlayed,
    ) {
        val s = session ?: return
        val next = s.nextEvent()
        val last = (s.events.indices).mapNotNull { s.grade(it) }.maxByOrNull { it.event }
        _view.value =
            TempoView(
                totalEvents = s.events.size,
                bpm = s.bpm,
                tempoPercent = s.tempoPercent,
                countInBeats = s.countInBeats,
                beatMs = s.beatMs,
                started = s.started,
                paused = s.paused,
                finished = s.finished,
                songMs = s.songTime(clockMs()),
                next = next,
                nextEvent = next?.let { s.events[it] },
                nextDueMs = next?.let { s.due[it] },
                matchedPitches = next?.let { s.matched(it) }.orEmpty(),
                lastGrade = last,
                lastResult = result,
                lastPlayed = played,
                feedbackSeq = seq,
            )
    }
}
