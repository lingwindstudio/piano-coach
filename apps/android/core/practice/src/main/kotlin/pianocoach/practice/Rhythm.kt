package pianocoach.practice

import pianocoach.score.ExpectedEvent

/** One graded event in a rhythm report row. */
data class BeatMark(
    val event: Int,
    val beat: Double,
    val grade: TempoGrade,
    val offsetMs: Double?,
)

/** One measure of a rhythm report: its graded events by beat and the extra taps counted against it. */
data class RhythmMeasure(
    val measure: Int,
    val marks: List<BeatMark>,
    val extraTaps: Int,
)

/**
 * Rhythm practice (ux.md "Rhythm practice", backlog P6): tempo mode where any key is a tap. It is R6
 * as written with every expected event needing the same single pitch and every key pressed played
 * as that pitch, so [TempoSession] grades it unchanged.
 */
object Rhythm {
    /** The one pitch every rhythm event needs; any value works since taps are mapped to it. */
    const val PITCH = 60

    /** The events of the selected hands, each needing one tap: no chords, graces, ornaments or arpeggios. */
    fun events(events: List<ExpectedEvent>): List<ExpectedEvent> =
        events.map { it.copy(pitches = listOf(PITCH), graces = emptyList(), ornaments = emptyList(), arpeggio = false) }

    /**
     * The report per measure, in play order: each run of consecutive [events] in one played measure (written
     * measure and occurrence) is a row, so a repeated measure gets a row each time, even straight after itself,
     * with its graded events and every extra tap counted against its events.
     */
    fun measures(
        events: List<ExpectedEvent>,
        report: TempoReport,
    ): List<RhythmMeasure> {
        val grades = report.grades.associateBy { it.event }
        val rows = ArrayList<RhythmMeasure>()
        var from = 0
        while (from < events.size) {
            var to = from
            while (to + 1 < events.size &&
                events[to + 1].measure == events[from].measure &&
                events[to + 1].occurrence == events[from].occurrence
            ) {
                to++
            }
            val range = from..to
            rows +=
                RhythmMeasure(
                    measure = events[from].measure,
                    marks = range.mapNotNull { i -> grades[i]?.let { BeatMark(i, it.beat, it.grade, it.offsetMs) } },
                    extraTaps = range.sumOf { report.wrongPerEvent.getOrElse(it) { 0 } },
                )
            from = to + 1
        }
        return rows
    }
}
