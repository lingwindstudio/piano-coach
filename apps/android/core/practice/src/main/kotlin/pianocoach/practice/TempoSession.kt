package pianocoach.practice

import pianocoach.score.ExpectedEvent
import pianocoach.score.PerformanceScore
import pianocoach.score.TempoPoint
import kotlin.math.abs

/** How a tempo-mode event was played (R6.5, R6.6). */
enum class TempoGrade(val wire: String) {
    ON_TIME("onTime"),
    EARLY("early"),
    LATE("late"),
    MISSED("missed"),
}

/** Result of one played note in tempo mode (R6.5). */
enum class TempoResult(val wire: String) {
    IGNORED("ignored"),
    WRONG("wrong"),
    MATCH("match"),
    ON_TIME("onTime"),
    EARLY("early"),
    LATE("late"),
}

data class GradeRecord(
    val event: Int,
    val measure: Int,
    val beat: Double,
    val grade: TempoGrade,
    /** Song time of the completing note minus the due time; null when missed. */
    val offsetMs: Double?,
)

data class TempoWrongNote(
    val event: Int,
    val measure: Int,
    val beat: Double,
    val expected: List<Int>,
    val played: Int,
)

data class TimingStats(
    val onTime: Int,
    val early: Int,
    val late: Int,
    val missed: Int,
    val meanOffsetMs: Double,
    val meanAbsOffsetMs: Double,
)

data class TempoReport(
    val totalEvents: Int,
    val completedEvents: Int,
    val firstTryEvents: Int,
    val accuracy: Double,
    val wrongNoteCount: Int,
    val elapsedMs: Double,
    val finished: Boolean,
    val grades: List<GradeRecord>,
    val timing: TimingStats,
    val wrongNotes: List<TempoWrongNote>,
    val measureErrors: List<MeasureErrors>,
    /** Wrong notes counted against each event, by index; uncapped unlike [wrongNotes]. */
    val wrongPerEvent: List<Int> = emptyList(),
)

/**
 * Tempo-mode practice of one section, played once against the clock (D7, R6). Wait mode
 * ([PracticeSession]) is unchanged.
 *
 * Pure Kotlin and not thread-safe; callers serialise access. Times passed in are milliseconds on any
 * monotonic clock ("real time"); grading uses song time, which starts at [start] and runs only while
 * not paused and not finished.
 */
class TempoSession(
    allEvents: List<ExpectedEvent>,
    val section: Section? = null,
    markedBpm: Double = DEFAULT_BPM,
    tempoPercent: Int = 100,
    countInBeats: Int? = null,
    /** The score's tempo changes in performance order (R8.7); null = [markedBpm] throughout. */
    tempoMap: List<TempoPoint>? = null,
    /** Lowest tempo percent; a tempo ladder step may go below [MIN_PERCENT] (R11.1). */
    minPercent: Int = MIN_PERCENT,
) {
    val events: List<ExpectedEvent> = section?.select(allEvents) ?: allEvents

    init {
        require(events.isNotEmpty()) { "section has no expected events" }
        require(markedBpm > 0) { "marked tempo must be positive" }
    }

    val tempoPercent: Int = tempoPercent.coerceIn(minPercent.coerceAtLeast(1), MAX_PERCENT)
    private val tempoMap: List<TempoPoint> = tempoMap?.takeIf { it.isNotEmpty() } ?: listOf(TempoPoint(0.0, markedBpm))

    /** The tempo at the section's first event, scaled (R8.9); count-in clicks use it. */
    val bpm: Double = PerformanceScore.bpmAt(this.tempoMap, events.first().quarter) * this.tempoPercent / 100.0
    val beatMs: Double = 60000.0 / bpm

    /**
     * Quarter clicks before the first event; by default the quarters of the section's first measure,
     * measured on the whole score (a section never makes a measure look shorter or longer).
     */
    val countInBeats: Int = (countInBeats ?: defaultCountIn(allEvents, events.first().measure)).coerceAtLeast(0)

    /** Song time at which each event is due (R6.3, R8.9). */
    val due: List<Double> =
        PerformanceScore.timeMs(this.tempoMap, events.first().quarter).let { t0 ->
            events.map { this.countInBeats * beatMs + (PerformanceScore.timeMs(this.tempoMap, it.quarter) - t0) * 100.0 / this.tempoPercent }
        }

    /** Song times of the count-in clicks; the first is accented. */
    val countInClicks: List<Double> = List(this.countInBeats) { it * beatMs }

    var started = false
        private set
    var paused = false
        private set
    val finished: Boolean get() = finishedAt != null

    private val need = events.map { it.pitches.toMutableSet() }
    private val firstOffset = arrayOfNulls<Double>(events.size)
    private val grades = arrayOfNulls<GradeRecord>(events.size)
    private val wrongPerEvent = IntArray(events.size)
    private val errorsByMeasure = sortedMapOf<Int, Int>()
    private val wrongNotes = ArrayList<TempoWrongNote>()
    private var startedAt = 0L
    private var pausedAt: Long? = null
    private var pausedTotal = 0L
    private var finishedAt: Double? = null

    /** Pitches already matched for each event (for highlighting a partly played chord). */
    fun matched(event: Int): Set<Int> = events[event].pitches.toSet() - need[event]

    fun grade(event: Int): GradeRecord? = grades[event]

    fun start(timeMs: Long) {
        if (started) return
        started = true
        startedAt = timeMs
    }

    fun pause(timeMs: Long) {
        if (!started || paused || finished) return
        paused = true
        pausedAt = timeMs
    }

    fun resume(timeMs: Long) {
        val at = pausedAt ?: return
        pausedTotal += timeMs - at
        pausedAt = null
        paused = false
    }

    /** Song time at real time [timeMs] (R6.2); 0 before [start]. */
    fun songTime(timeMs: Long): Double {
        if (!started) return 0.0
        finishedAt?.let { return it }
        return ((pausedAt ?: timeMs) - startedAt - pausedTotal).toDouble()
    }

    /** Grades a played note (note-on with velocity > 0) at real time [timeMs] (R6.5). */
    fun play(
        pitch: Int,
        timeMs: Long,
    ): TempoResult {
        if (!started || paused || finished) return TempoResult.IGNORED
        val now = songTime(timeMs)
        closeWindows(now)
        if (finished) return TempoResult.IGNORED

        val open = due.indices.filter { due[it] - WINDOW_MS <= now && now <= due[it] + WINDOW_MS }
        for (i in open) {
            if (grades[i] != null || pitch !in need[i]) continue
            need[i].remove(pitch)
            if (firstOffset[i] == null) firstOffset[i] = now - due[i]
            if (need[i].isNotEmpty()) return TempoResult.MATCH
            val offset = if (events[i].arpeggio) firstOffset[i]!! else now - due[i]
            val grade =
                when {
                    abs(offset) <= ON_TIME_MS -> TempoGrade.ON_TIME
                    offset < 0 -> TempoGrade.EARLY
                    else -> TempoGrade.LATE
                }
            setGrade(i, grade, offset, now)
            return TempoResult.valueOf(grade.name)
        }
        if (open.any { pitch in events[it].pitches }) return TempoResult.IGNORED
        for (i in events.indices) {
            val e = events[i]
            if (pitch in e.graces && due[i] - GRACE_LEAD_MS <= now && now <= due[i] + WINDOW_MS) return TempoResult.IGNORED
            val until = maxOf(due[i] + WINDOW_MS, due.getOrElse(i + 1) { due[i] })
            if (nearOrnament(pitch, e.ornaments) && due[i] - WINDOW_MS <= now && now <= until) return TempoResult.IGNORED
        }

        val nearest = due.indices.minWith(compareBy<Int>({ abs(due[it] - now) }, { it }))
        val e = events[nearest]
        wrongPerEvent[nearest]++
        errorsByMeasure.merge(e.measure, 1, Int::plus)
        if (wrongNotes.size < MAX_WRONG_RECORDS) wrongNotes += TempoWrongNote(nearest, e.measure, e.beat, e.pitches, pitch)
        return TempoResult.WRONG
    }

    /** Grades expired windows as missed (R6.6); call this as song time advances to update the view. */
    fun advance(timeMs: Long) {
        if (started && !finished) closeWindows(songTime(timeMs))
    }

    /** Index of the first event not yet graded, or null once all are. */
    fun nextEvent(): Int? = grades.indexOfFirst { it == null }.takeIf { it >= 0 }

    fun report(timeMs: Long): TempoReport {
        advance(timeMs)
        val graded = grades.filterNotNull()
        val hit = graded.filter { it.grade != TempoGrade.MISSED }
        val firstTry = hit.count { wrongPerEvent[it.event] == 0 }
        val offsets = hit.mapNotNull { it.offsetMs }

        fun count(g: TempoGrade) = graded.count { it.grade == g }
        return TempoReport(
            totalEvents = events.size,
            completedEvents = hit.size,
            firstTryEvents = firstTry,
            accuracy = if (hit.isEmpty()) 1.0 else firstTry.toDouble() / hit.size,
            wrongNoteCount = wrongPerEvent.sum(),
            elapsedMs = songTime(timeMs),
            finished = finished,
            grades = graded,
            timing =
                TimingStats(
                    onTime = count(TempoGrade.ON_TIME),
                    early = count(TempoGrade.EARLY),
                    late = count(TempoGrade.LATE),
                    missed = count(TempoGrade.MISSED),
                    meanOffsetMs = if (offsets.isEmpty()) 0.0 else offsets.average(),
                    meanAbsOffsetMs = if (offsets.isEmpty()) 0.0 else offsets.map(::abs).average(),
                ),
            wrongNotes = wrongNotes.toList(),
            wrongPerEvent = wrongPerEvent.toList(),
            measureErrors = errorsByMeasure.map { MeasureErrors(it.key, it.value) },
        )
    }

    private fun closeWindows(now: Double) {
        for (i in due.indices) {
            if (grades[i] == null && due[i] + WINDOW_MS < now) setGrade(i, TempoGrade.MISSED, null, due[i] + WINDOW_MS)
        }
    }

    private fun setGrade(
        i: Int,
        grade: TempoGrade,
        offset: Double?,
        at: Double,
    ) {
        val e = events[i]
        grades[i] = GradeRecord(i, e.measure, e.beat, grade, offset)
        if (grades.all { it != null }) finishedAt = at
    }

    companion object {
        const val DEFAULT_BPM = 120.0
        const val MIN_PERCENT = 50
        const val MAX_PERCENT = 120
        const val ON_TIME_MS = 100.0
        const val WINDOW_MS = 250.0
        const val GRACE_LEAD_MS = 500.0
        const val MAX_WRONG_RECORDS = 1000

        /**
         * Quarters in [measure] (default: the first one), estimated from all the score's events when
         * the app has no measure lengths: the start of the next measure minus its start; for the last
         * measure the length of the one before; 4 if the score has one measure.
         */
        fun defaultCountIn(
            events: List<ExpectedEvent>,
            measure: Int = events.first().measure,
        ): Int {
            fun start(e: ExpectedEvent) = e.quarter - (e.beat - 1.0)
            val starts =
                events
                    .groupBy { it.measure }
                    .mapValues { (_, es) -> start(es.first()) }
                    .entries
                    .sortedBy { it.value }
            val i = starts.indexOfFirst { it.key == measure }
            val length =
                when {
                    i < 0 -> return 4
                    i + 1 < starts.size -> starts[i + 1].value - starts[i].value
                    i > 0 -> starts[i].value - starts[i - 1].value
                    else -> return 4
                }
            return countInFromQuarters(length)
        }

        /** A measure of [quarters] quarter notes as whole count-in clicks (1–12). */
        fun countInFromQuarters(quarters: Double): Int = Math.round(quarters).toInt().coerceIn(1, 12)
    }
}
