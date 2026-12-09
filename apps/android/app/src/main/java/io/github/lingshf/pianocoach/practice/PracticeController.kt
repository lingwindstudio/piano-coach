package io.github.lingshf.pianocoach.practice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import pianocoach.input.KeyEvent
import pianocoach.practice.ChunkMove
import pianocoach.practice.ChunkPlan
import pianocoach.practice.ChunkSession
import pianocoach.practice.ChunksRecord
import pianocoach.practice.HandsPlan
import pianocoach.practice.HandsRecord
import pianocoach.practice.HandsSession
import pianocoach.practice.NoteResult
import pianocoach.practice.PracticeReport
import pianocoach.practice.PracticeSession
import pianocoach.practice.Section
import pianocoach.practice.StepProgress
import pianocoach.practice.chunkedReport
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection

/** What the UI shows about the running practice; derived only from [PracticeSession]. */
data class PracticeView(
    val totalEvents: Int,
    val cursor: Int,
    val current: ExpectedEvent,
    val matchedPitches: Set<Int>,
    val passNumber: Int,
    val streak: Int,
    val goal: Int,
    val paused: Boolean,
    val finished: Boolean,
    val goalReached: Boolean,
    val lastResult: NoteResult? = null,
    val lastPlayed: Int? = null,
    /** Increments on every graded note so the UI can flash feedback even for repeated results. */
    val feedbackSeq: Long = 0,
    /** A note has been graded since the start or restart. */
    val started: Boolean = false,
    /** The step of a chunked session, "Chunk 3 of 7 · m. 1–4" (R12.7); null otherwise. */
    val chunk: String? = null,
)

/**
 * Feeds played notes from every input source (MIDI or on-screen keyboard) into the one
 * [PracticeSession] (D1). A chunked session (R12) plays each step as a session of its own and
 * reports them as one. Thread-safe; times are milliseconds on [clockMs].
 */
class PracticeController(private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private var session: PracticeSession? = null
    private var sectionEvents: List<ExpectedEvent> = emptyList()
    private var steps: StepProgress? = null

    /** Reports of the chunked session's finished steps. */
    private val stepReports = mutableListOf<PracticeReport>()
    private var started = false
    private var seq = 0L
    private val _view = MutableStateFlow<PracticeView?>(null)
    val view: StateFlow<PracticeView?> = _view.asStateFlow()

    @Synchronized
    fun start(
        events: List<ExpectedEvent>,
        section: Section?,
        goal: Int,
        chunked: Boolean = false,
        hands: HandsPlan? = null,
    ) {
        sectionEvents = section?.select(events) ?: events
        steps =
            when {
                // [events] are both hands' here, so the report covers the both-hands section (R13.7).
                hands != null -> HandsSession(hands)
                chunked && sectionEvents.isNotEmpty() -> ChunkSession(ChunkPlan.of(sectionEvents, goal), events = sectionEvents)
                else -> null
            }
        session = if (steps == null) PracticeSession(events, section, goal) else null
        stepReports.clear()
        startStep()
        started = false
        publish(null, null)
    }

    @Synchronized
    fun stop() {
        session = null
        steps = null
        stepReports.clear()
        _view.value = null
    }

    /** Grades [Played] keys; releases are never graded (R2). */
    @Synchronized
    fun onKey(key: KeyEvent): NoteResult? {
        val s = session ?: return null
        if (key !is KeyEvent.Played) return null
        if (steps?.finished == true) return null
        val time = key.timeMs.takeIf { it > 0 } ?: clockMs()
        var result = s.play(key.pitch, time)
        started = true
        val c = steps
        if (c != null && result in PASS_ENDS) {
            when (
                c.pass(
                    s
                        .report(time)
                        .passes
                        .last()
                        .clean,
                )
            ) {
                ChunkMove.STAY -> {}
                // Moving on shows nothing more than a finished pass (R12.7).
                ChunkMove.NEXT -> {
                    stepReports += s.report(time)
                    startStep()
                    result = NoteResult.PASS_COMPLETED
                }
                ChunkMove.GOAL_REACHED -> result = NoteResult.GOAL_REACHED
                ChunkMove.PASS_LIMIT_REACHED -> result = NoteResult.PASS_LIMIT_REACHED
            }
        }
        publish(result, key.pitch, graded = true)
        return result
    }

    /**
     * A chunked or hands-in-turn session with a note played and not finished: setting edits wait for
     * its next start (R12.6, R13.5).
     */
    val stepsUnderWay: Boolean
        @Synchronized get() = steps?.let { started && !it.finished } ?: false

    /** The hands of the hands-in-turn stage being played (R13.1), or null when it is not one. */
    @Synchronized fun stageHands(): HandSelection? = (steps as? HandsSession)?.stage?.hands

    /** The events of the chunked step being played (R12.3), or null when it is not chunked. */
    @Synchronized fun chunkEvents(): List<ExpectedEvent>? = (steps as? ChunkSession)?.stepEvents

    /** The chunked session's record (R12.8), or null when it is not chunked. */
    @Synchronized fun chunksRecord(): ChunksRecord? = (steps as? ChunkSession)?.record()

    /** The hands-in-turn session's record (R13.7), or null when it is not one. */
    @Synchronized fun handsRecord(): HandsRecord? = (steps as? HandsSession)?.record()

    private fun startStep() {
        val c = steps ?: return
        session = PracticeSession(c.stepEvents, null, c.needed, c.passLimit - c.passes)
    }

    @Synchronized fun pause() {
        session?.pause(clockMs())
        publish()
    }

    @Synchronized fun resume() {
        session?.resume(clockMs())
        publish()
    }

    @Synchronized fun restart() {
        val c = steps
        if (c != null) {
            // A chunked session restarts at step 1 (R12.5), hands in turn at the first stage (R13.4).
            steps =
                when (c) {
                    is HandsSession -> HandsSession(c.plan)
                    is ChunkSession -> ChunkSession(c.plan, events = sectionEvents)
                    else -> c
                }
            stepReports.clear()
            startStep()
        } else {
            session?.restart()
        }
        started = false
        publish(null, null)
    }

    @Synchronized fun report(): PracticeReport? {
        val s = session ?: return null
        val c = steps ?: return s.report(clockMs())
        return chunkedReport(sectionEvents.size, stepReports + s.report(clockMs()), c.goalReached, c.finished)
    }

    private fun publish(
        result: NoteResult? = _view.value?.lastResult,
        played: Int? = _view.value?.lastPlayed,
        graded: Boolean = false,
    ) {
        val s = session ?: return
        if (graded) seq++
        _view.value =
            PracticeView(
                totalEvents = s.events.size,
                cursor = s.cursor,
                current = s.currentEvent,
                matchedPitches = s.matchedPitches.toSet(),
                passNumber = s.passNumber,
                streak = s.streak,
                goal = s.goal,
                paused = s.paused,
                finished = steps?.finished ?: s.finished,
                goalReached = steps?.goalReached ?: s.goalReached,
                lastResult = result,
                lastPlayed = played,
                feedbackSeq = seq,
                started = started,
                chunk = steps?.text(),
            )
    }

    private companion object {
        val PASS_ENDS = setOf(NoteResult.PASS_COMPLETED, NoteResult.GOAL_REACHED, NoteResult.PASS_LIMIT_REACHED)
    }
}
