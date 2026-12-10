package pianocoach.practice

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection

/** AN10: what a finished session keeps and how the history is summarised. */
class PracticeHistoryTest {
    private val events = listOf(ExpectedEvent(1, 1.0, listOf(60)), ExpectedEvent(2, 1.0, listOf(62)))

    private fun entry(
        id: String,
        at: Long,
        accuracy: Double,
        section: Section? = null,
        hands: HandSelection = HandSelection.BOTH,
        score: String = "bundled:a",
    ) = HistoryEntry(id, score, "A", hands, section, 3, 3, 3, true, accuracy, 0, at, 1000)

    @Test
    fun onlyAFinishedSessionIsRecordedWithItsReport() {
        val session = PracticeSession(events, goal = 1)
        session.play(60, 0)
        session.play(61, 500)
        assertNull(
            "an unfinished session is not history",
            PracticeHistory.entry("x", "bundled:a", "A", HandSelection.BOTH, null, 1, session.report(600), 0),
        )
        session.play(62, 1000)
        session.play(60, 2000)
        session.play(62, 2500)
        val e = PracticeHistory.entry("x", "bundled:a", "A", HandSelection.RIGHT, Section(1, 2), 1, session.report(3000), 42)!!
        assertEquals(2, e.passes)
        assertEquals(1, e.cleanPasses)
        assertTrue(e.goalReached)
        assertEquals(1, e.wrongNotes)
        assertEquals(0.75, e.accuracy, 1e-9)
        assertEquals(2500, e.durationMs)
        assertEquals(42, e.finishedAtMs)
        assertEquals(Section(1, 2), e.section)
        assertEquals(HandSelection.RIGHT, e.hands)
        assertEquals("75 % first try is one star (R9)", 1, e.stars)
    }

    @Test
    fun aStoppedSessionIsRecordedOnlyAfterACompletedPass() {
        val session = PracticeSession(events, goal = 3)
        session.play(60, 0)
        assertNull(PracticeHistory.entry("x", "bundled:a", "A", HandSelection.BOTH, null, 3, session.report(100), 0, stopped = true))
        session.play(61, 200)
        session.play(62, 300)
        session.play(60, 400) // the second pass is under way
        assertNull(PracticeHistory.entry("x", "bundled:a", "A", HandSelection.BOTH, null, 3, session.report(500), 0))
        val e = PracticeHistory.entry("x", "bundled:a", "A", HandSelection.BOTH, null, 3, session.report(500), 0, stopped = true)!!
        assertEquals(1, e.passes)
        assertEquals(0, e.cleanPasses)
        assertEquals(false, e.goalReached)
        assertEquals(1, e.wrongNotes)
        assertEquals("2 of 3 completed events first try (R9.1)", 1, e.stars)
    }

    @Test
    fun bestStarsPerScoreAndSessionsFromBeforeStars() {
        val all = listOf(entry("a", 1, 0.95), entry("b", 2, 0.8, Section(1, 1)), entry("c", 3, 1.0, score = "bundled:other"))
        assertEquals(3, PracticeHistory.bestStars(all, "bundled:a"))
        assertEquals(0, PracticeHistory.bestStars(all, "bundled:none"))
        // A file written before AN17 has no stars: they come from the saved accuracy, without rounding.
        val old = PracticeHistory.encode(all).replace(Regex(",\"stars\":\\d"), "")
        assertTrue("stars" !in old)
        assertEquals(listOf(3, 2, 3), PracticeHistory.decode(old).map { it.stars })
        assertEquals(listOf(0, 1, 1, 2, 2, 3, 0), listOf(0.5999999, 0.6, 0.7999999, 0.8, 0.9499999, 0.95, Double.NaN).map { Stars.forLegacy(it, 1) })
        assertEquals(0, Stars.forLegacy(1.0, 0))
        assertEquals(19.0 / 20, 0.95, 0.0)
    }

    @Test
    fun recentSessionsAreNewestFirstAndCapped() {
        var all = emptyList<HistoryEntry>()
        all = PracticeHistory.add(all, entry("1", 100, 0.5))
        all = PracticeHistory.add(all, entry("2", 300, 0.5, score = "imported:b"))
        all = PracticeHistory.add(all, entry("3", 200, 0.5))
        assertEquals(listOf("3", "1"), PracticeHistory.forScore(all, "bundled:a").map { it.id })
        repeat(PracticeHistory.MAX_ENTRIES) { all = PracticeHistory.add(all, entry("n$it", 1000L + it, 0.5)) }
        assertEquals(PracticeHistory.MAX_ENTRIES, all.size)
        assertTrue("the oldest are dropped", all.none { it.id in setOf("1", "2", "3") })
    }

    @Test
    fun bestAccuracyPerSectionAndHands() {
        val s = Section(3, 4)
        val all =
            listOf(
                entry("a", 1, 0.6, s),
                entry("b", 2, 0.9, s),
                entry("c", 3, 0.9, s),
                entry("d", 4, 0.7),
                entry("e", 5, 1.0, s, HandSelection.LEFT),
                entry("f", 6, 1.0, score = "bundled:other"),
            )
        val best = PracticeHistory.bestBySection(all, "bundled:a")
        assertEquals(listOf(null to HandSelection.BOTH, s to HandSelection.LEFT, s to HandSelection.BOTH), best.map { it.section to it.hands })
        assertEquals("on a tie the first time counts", "b", best[2].best.id)
        assertEquals(3, best[2].sessions)
        assertEquals("d", best[0].best.id)
    }

    @Test
    fun aFinishedTempoRunIsRecordedWithItsStarsAndTiming() {
        fun report(finished: Boolean) =
            TempoReport(
                totalEvents = 10,
                completedEvents = 9,
                firstTryEvents = 8,
                accuracy = 0.8,
                wrongNoteCount = 2,
                elapsedMs = 4000.4,
                finished = finished,
                grades = emptyList(),
                timing = TimingStats(5, 2, 1, 2, 0.0, 0.0),
                wrongNotes = emptyList(),
                measureErrors = emptyList(),
            )
        assertNull(PracticeHistory.tempoEntry("t", "bundled:a", "A", HandSelection.BOTH, null, 80, report(false), 0))
        val e = PracticeHistory.tempoEntry("t", "bundled:a", "A", HandSelection.LEFT, Section(2, 3), 80, report(true), 7)!!
        assertEquals("8 of 10 first try is two stars (R9)", 2, e.stars)
        assertEquals(80, e.tempoPercent)
        assertEquals(TimingCounts(5, 2, 1, 2), e.timing)
        assertEquals(1, e.passes)
        assertEquals("wrong notes make the run not clean", 0, e.cleanPasses)
        assertEquals(4000, e.durationMs)
        assertTrue(e.tempo)
        assertEquals(2, PracticeHistory.bestStars(listOf(e), "bundled:a"))
        val both = listOf(e, entry("w", 1, 0.5))
        assertEquals(both, PracticeHistory.decode(PracticeHistory.encode(both)))
        assertNull(PracticeHistory.decode(PracticeHistory.encode(both))[1].timing)
    }

    @Test
    fun aPerformanceIsATempoEntryOfTheWholePieceWithItsTake() {
        fun report(finished: Boolean) =
            TempoReport(
                totalEvents = 20,
                completedEvents = 20,
                firstTryEvents = 19,
                accuracy = 0.95,
                wrongNoteCount = 1,
                elapsedMs = 9000.0,
                finished = finished,
                grades = emptyList(),
                timing = TimingStats(18, 1, 1, 0, 0.0, 0.0),
                wrongNotes = emptyList(),
                measureErrors = listOf(MeasureErrors(3, 1)),
            )
        assertNull("an unfinished performance is not saved", PracticeHistory.performanceEntry("p", "bundled:a", "A", 90, report(false), 0, "take1"))
        val e = PracticeHistory.performanceEntry("p", "bundled:a", "A", 90, report(true), 5, "take1")!!
        assertTrue(e.performance)
        assertEquals("take1", e.takeId)
        assertEquals(HandSelection.BOTH, e.hands)
        assertNull(e.section)
        assertEquals(90, e.tempoPercent)
        assertEquals("19 of 20 first try is three stars (R9)", 3, e.stars)
        assertEquals(listOf(MeasureErrors(3, 1)), e.measureMistakes)
        assertNull("never a ladder record", e.ladder)
        assertEquals(3, PracticeHistory.bestStars(listOf(e), "bundled:a"))
        val none = PracticeHistory.performanceEntry("q", "bundled:a", "A", 90, report(true), 6, null)!!
        val all = listOf(e, none, entry("w", 1, 0.5))
        val read = PracticeHistory.decode(PracticeHistory.encode(all))
        assertEquals(all, read)
        assertEquals(listOf(true, true, false), read.map { it.performance })
        assertEquals(listOf("take1", null, null), read.map { it.takeId })
    }

    @Test
    fun aPerformancePlaysAtThePiecesTargetTempo() {
        assertEquals("never practised", 100, Performance.tempoPercent(PieceSettings()))
        assertEquals(75, Performance.tempoPercent(PieceSettings(tempoPercent = 75)))
        assertEquals(
            "the ladder's target",
            90,
            Performance.tempoPercent(PieceSettings(tempoPercent = 90, tempoLadder = true, hands = HandSelection.LEFT, section = Section(2, 3))),
        )
        assertEquals(120, Performance.tempoPercent(PieceSettings(tempoPercent = 130)))
    }

    @Test
    fun theFileRoundTripsAndRejectsOtherContent() {
        val all = listOf(entry("a", 1, 0.25, Section(2, 5), HandSelection.LEFT), entry("b", 2, 1.0), entry("c", 3, 0.5, Section(1, 4, fromOccurrence = 2)))
        assertEquals(all, PracticeHistory.decode(PracticeHistory.encode(all)))
        for (bad in listOf("", "[]", """{"version":2,"entries":[]}""", """{"version":1,"entries":[{"id":"x"}]}""")) {
            try {
                PracticeHistory.decode(bad)
                fail("accepted $bad")
            } catch (e: IllegalArgumentException) {
                // expected
            }
        }
    }
}
