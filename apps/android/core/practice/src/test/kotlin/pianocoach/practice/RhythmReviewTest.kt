package pianocoach.practice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection

class RhythmReviewTest {
    @Test
    fun anImmediatelyRepeatedMeasureHasSeparateRowsForItsOccurrences() {
        val events =
            Rhythm.events(
                listOf(
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0, occurrence = 1, measureIndex = 0),
                    ExpectedEvent(1, 2.0, listOf(62), quarter = 1.0, occurrence = 1, measureIndex = 0),
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 4.0, occurrence = 2, measureIndex = 0),
                    ExpectedEvent(1, 2.0, listOf(62), quarter = 5.0, occurrence = 2, measureIndex = 0),
                ),
            )
        val session = TempoSession(events, markedBpm = 120.0, countInBeats = 0)
        session.start(0)
        listOf(0L, 500L, 2_000L, 2_500L).forEach { session.play(Rhythm.PITCH, it) }
        val report = session.report(3_000)
        assertTrue(report.finished)
        assertEquals(4, report.timing.onTime)
        val rows = Rhythm.measures(events, report)
        assertEquals("Each played occurrence of a one-measure repeat needs its own row", 2, rows.size)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), rows.map { row -> row.marks.map { it.event } })
    }

    @Test
    fun extraTapRowsCountAllTapsBeyondTheR6WrongRecordCap() {
        val events =
            Rhythm.events(
                listOf(
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0),
                    ExpectedEvent(2, 1.0, listOf(62), quarter = 20.0),
                ),
            )
        val session = TempoSession(events, markedBpm = 120.0, countInBeats = 0)
        session.start(0)
        assertEquals(TempoResult.ON_TIME, session.play(Rhythm.PITCH, 0))
        repeat(1_003) { i -> assertEquals(TempoResult.WRONG, session.play(Rhythm.PITCH, 1_000L + i)) }
        assertEquals(TempoResult.ON_TIME, session.play(Rhythm.PITCH, 10_000))
        val report = session.report(10_001)
        assertEquals(1_003, report.wrongNoteCount)
        assertEquals(1_000, report.wrongNotes.size)
        assertEquals(listOf(MeasureErrors(1, 1_003)), report.measureErrors)
        val rows = Rhythm.measures(events, report)
        assertEquals("The row must use uncapped counts, not the capped diagnostic records", 1_003, rows.first().extraTaps)
        assertEquals(report.wrongNoteCount, rows.sumOf { it.extraTaps })
    }

    @Test
    fun aSecondTapInOverlappingWindowsAnswersTheNextOpenEventByR6() {
        val events =
            Rhythm.events(
                listOf(
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0),
                    ExpectedEvent(1, 1.5, listOf(62), quarter = 0.5),
                    ExpectedEvent(1, 2.0, listOf(64), quarter = 1.0),
                ),
            )
        val session = TempoSession(events, markedBpm = 120.0, countInBeats = 0)
        session.start(0)
        assertEquals(TempoResult.ON_TIME, session.play(Rhythm.PITCH, 0))
        assertEquals(TempoResult.EARLY, session.play(Rhythm.PITCH, 1))
        val report = session.report(1)
        assertEquals(2, report.completedEvents)
        assertEquals(0, report.wrongNoteCount)
    }

    @Test
    fun rhythmMappingRetainsPerformanceAndCursorIdentityAndHistoryCannotBecomeABest() {
        val original =
            ExpectedEvent(
                7,
                2.5,
                listOf(36, 60, 67),
                quarter = 31.5,
                noteIds = listOf("n1", "n2", "n3"),
                occurrence = 3,
                graces = listOf(59),
                ornaments = listOf(67),
                arpeggio = true,
                measureIndex = 6,
            )
        val mapped = Rhythm.events(listOf(original)).single()
        assertEquals(
            original.copy(pitches = listOf(Rhythm.PITCH), graces = emptyList(), ornaments = emptyList(), arpeggio = false),
            mapped,
        )
        val session = TempoSession(listOf(mapped), countInBeats = 0)
        session.start(0)
        session.play(Rhythm.PITCH, 0)
        val entry =
            PracticeHistory.rhythmEntry(
                "rhythm",
                "score",
                "Score",
                HandSelection.LEFT,
                null,
                75,
                session.report(1),
                100,
            )!!
        assertEquals(0, entry.goal)
        assertFalse(entry.goalReached)
        assertEquals(0, entry.stars)
        assertNull(entry.measureMistakes)
        assertTrue(PracticeHistory.bestBySection(listOf(entry), "score").isEmpty())
        assertTrue(Hotspots.cumulative(listOf(entry), "score").isEmpty())
        assertEquals(0, PracticeHistory.bestStars(listOf(entry), "score"))
        val json = PracticeHistory.encode(listOf(entry))
        assertTrue(json.contains("\"rhythm\":true"))
        assertEquals(entry, PracticeHistory.decode(json).single())
        val normalJson = PracticeHistory.encode(listOf(entry.copy(rhythm = false)))
        assertFalse(normalJson.contains("\"rhythm\":"))
    }
}
