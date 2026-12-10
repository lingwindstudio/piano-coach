package pianocoach.practice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pianocoach.score.HandSelection

class EvennessTest {
    private fun pass(
        vararg offsets: Double?,
        finished: Boolean = true,
    ): TempoReport {
        val grades =
            offsets.mapIndexed { i, o ->
                val grade =
                    when {
                        o == null -> TempoGrade.MISSED
                        o < -50 -> TempoGrade.EARLY
                        o > 50 -> TempoGrade.LATE
                        else -> TempoGrade.ON_TIME
                    }
                GradeRecord(i, 1, 1.0 + i, grade, o)
            }
        return TempoReport(
            totalEvents = offsets.size,
            completedEvents = grades.count { it.offsetMs != null },
            firstTryEvents = 0,
            accuracy = 1.0,
            wrongNoteCount = 0,
            elapsedMs = 0.0,
            finished = finished,
            grades = grades,
            timing = TimingStats(0, 0, 0, 0, 0.0, 0.0),
            wrongNotes = emptyList(),
            measureErrors = emptyList(),
        )
    }

    @Test
    fun noneOrOneGradedEventHasNoEvenness() {
        assertNull(Evenness.ms(emptyList()))
        assertNull(Evenness.ms(listOf(pass())))
        assertNull(Evenness.ms(listOf(pass(12.0, null, null))))
    }

    @Test
    fun missedEventsAreLeftOutAndPassesArePooled() {
        // Offsets -10 and 10 in one pass and 30 and -30 in another: mean 0, population variance 500.
        assertEquals(22, Evenness.ms(listOf(pass(-10.0, null, 10.0), pass(30.0, -30.0))))
        assertEquals(0, Evenness.ms(listOf(pass(40.0), pass(40.0, null))))
        assertEquals(100, Evenness.ms(listOf(pass(-80.0, 120.0))))
    }

    @Test
    fun aStoppedPassIsLeftOut() {
        assertEquals(10, Evenness.ms(listOf(pass(-10.0, 10.0), pass(500.0, -500.0, finished = false))))
        assertNull(Evenness.ms(listOf(pass(5.0), pass(-90.0, 90.0, finished = false))))
    }

    @Test
    fun historyKeepsTheEvennessOnlyWhenThereIsOne() {
        val e = HistoryEntry("a", "scale:d-major:1", "D major scale", HandSelection.BOTH, null, 1, 1, 1, true, 1.0, 0, 0, 1000, evenness = 18)
        val json = PracticeHistory.encode(listOf(e, e.copy(id = "b", evenness = null)))
        assertEquals(1, Regex("\"evenness\"").findAll(json).count())
        assertEquals(listOf(18, null), PracticeHistory.decode(json).map { it.evenness })
    }

    @Test
    fun theDeviationIsRoundedHalfUp() {
        assertEquals(1, Evenness.ofOffsets(listOf(0.0, 1.0)))
        assertEquals(0, Evenness.ofOffsets(listOf(0.0, 0.998)))
        assertEquals(3, Evenness.ofOffsets(listOf(0.0, 5.0)))
        assertEquals(2, Evenness.ofOffsets(listOf(0.0, 4.998)))
    }
}
