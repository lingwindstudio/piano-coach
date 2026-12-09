package pianocoach.practice

import org.junit.Assert.assertEquals
import org.junit.Test
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection

class RhythmTest {
    // 120 bpm, no count-in: event i is due at quarter × 500 ms.
    private val score =
        listOf(
            ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0),
            ExpectedEvent(1, 2.0, listOf(62), quarter = 1.0, graces = listOf(61)),
            ExpectedEvent(1, 3.0, listOf(64), quarter = 2.0, ornaments = listOf(65)),
            ExpectedEvent(1, 4.0, listOf(65), quarter = 3.0),
            ExpectedEvent(2, 2.0, listOf(48, 60, 64, 67), quarter = 5.0, arpeggio = true),
            ExpectedEvent(1, 1.0, listOf(60), quarter = 6.0, occurrence = 2),
            ExpectedEvent(1, 2.0, listOf(62), quarter = 7.0, occurrence = 2),
        )

    private fun session(): Pair<List<ExpectedEvent>, TempoSession> {
        val events = Rhythm.events(score)
        return events to TempoSession(events, markedBpm = 120.0, countInBeats = 0).also { it.start(0) }
    }

    // The app plays every key pressed as Rhythm.PITCH.
    private fun TempoSession.tap(at: Long) = play(Rhythm.PITCH, at)

    @Test
    fun everyEventNeedsOneTapOfTheSamePitch() {
        val events = Rhythm.events(score)
        assertEquals(List(score.size) { listOf(Rhythm.PITCH) }, events.map { it.pitches })
        assertEquals(score.map { it.quarter }, events.map { it.quarter })
        assertEquals(score.map { it.measure to it.beat }, events.map { it.measure to it.beat })
        assert(events.none { it.arpeggio || it.graces.isNotEmpty() || it.ornaments.isNotEmpty() })
    }

    @Test
    fun tapsAreGradedByR6() {
        val (events, s) = session()
        assertEquals(TempoResult.ON_TIME, s.tap(0))
        assertEquals(TempoResult.EARLY, s.tap(350))
        // A second tap inside an already graded event's window.
        assertEquals(TempoResult.IGNORED, s.tap(400))
        assertEquals(TempoResult.LATE, s.tap(1200))
        // Event 3 (due 1500) gets no tap; at 2100 no window is open: an extra tap, nearest event 4.
        assertEquals(TempoResult.WRONG, s.tap(2100))
        // The four-note arpeggiated chord is one tap.
        assertEquals(TempoResult.ON_TIME, s.tap(2500))
        assertEquals(TempoResult.ON_TIME, s.tap(3000))
        assertEquals(TempoResult.ON_TIME, s.tap(3550))

        val r = s.report(4000)
        assertEquals(true, r.finished)
        assertEquals(TimingStats(4, 1, 1, 1, 100.0 / 6, 400.0 / 6), r.timing)
        assertEquals(listOf(MeasureErrors(2, 1)), r.measureErrors)
        assertEquals(
            listOf(
                RhythmMeasure(
                    1,
                    listOf(
                        BeatMark(0, 1.0, TempoGrade.ON_TIME, 0.0),
                        BeatMark(1, 2.0, TempoGrade.EARLY, -150.0),
                        BeatMark(2, 3.0, TempoGrade.LATE, 200.0),
                        BeatMark(3, 4.0, TempoGrade.MISSED, null),
                    ),
                    0,
                ),
                RhythmMeasure(2, listOf(BeatMark(4, 2.0, TempoGrade.ON_TIME, 0.0)), 1),
                RhythmMeasure(
                    1,
                    listOf(BeatMark(5, 1.0, TempoGrade.ON_TIME, 0.0), BeatMark(6, 2.0, TempoGrade.ON_TIME, 50.0)),
                    0,
                ),
            ),
            Rhythm.measures(events, r),
        )
    }

    @Test
    fun aMeasureRepeatedStraightAfterItselfGetsARowEachTime() {
        val events =
            Rhythm.events(
                listOf(
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0),
                    ExpectedEvent(1, 2.0, listOf(62), quarter = 1.0),
                    ExpectedEvent(1, 1.0, listOf(60), quarter = 2.0, occurrence = 2),
                    ExpectedEvent(1, 2.0, listOf(62), quarter = 3.0, occurrence = 2),
                ),
            )
        val s = TempoSession(events, markedBpm = 120.0, countInBeats = 0).also { it.start(0) }
        listOf(0L, 500L, 1000L, 1500L).forEach { s.tap(it) }
        val rows = Rhythm.measures(events, s.report(2000))
        assertEquals(listOf(listOf(0, 1), listOf(2, 3)), rows.map { r -> r.marks.map { it.event } })
    }

    @Test
    fun extraTapsAreCountedPastTheKeptWrongNoteRecords() {
        val events = Rhythm.events(listOf(ExpectedEvent(1, 1.0, listOf(60), quarter = 0.0), ExpectedEvent(2, 1.0, listOf(60), quarter = 20.0)))
        val s = TempoSession(events, markedBpm = 120.0, countInBeats = 0).also { it.start(0) }
        s.tap(0)
        val extra = TempoSession.MAX_WRONG_RECORDS + 3
        repeat(extra) { s.tap(1000L + it) }
        val r = s.report(1000L + extra)
        assertEquals(extra, r.wrongNoteCount)
        assertEquals(TempoSession.MAX_WRONG_RECORDS, r.wrongNotes.size)
        assertEquals(listOf(extra, 0), Rhythm.measures(events, r).map { it.extraTaps })
    }

    @Test
    fun aRhythmRunIsSavedWithoutStarsMistakesOrASectionBest() {
        val (_, s) = session()
        listOf(0L, 500L, 1000L, 1500L, 2100L, 2500L, 3000L, 3500L).forEach { s.tap(it) }
        val report = s.report(4000)
        assertEquals(1, report.wrongNoteCount)
        val entry = PracticeHistory.rhythmEntry("r", "song", "Song", HandSelection.RIGHT, null, 80, report, 1_000)!!
        assertEquals(true, entry.rhythm)
        assertEquals(0, entry.stars)
        assertEquals(null, entry.measureMistakes)
        assertEquals(80, entry.tempoPercent)
        assertEquals(TimingCounts(7, 0, 0, 0), entry.timing)
        assertEquals(listOf(entry), PracticeHistory.decode(PracticeHistory.encode(listOf(entry))))

        val tempo = PracticeHistory.tempoEntry("t", "song", "Song", HandSelection.RIGHT, null, 80, report, 2_000)!!
        assertEquals(false, PracticeHistory.decode(PracticeHistory.encode(listOf(tempo))).single().rhythm)
        assertEquals(listOf("t"), PracticeHistory.bestBySection(listOf(entry, tempo), "song").map { it.best.id })
        assertEquals(listOf(MeasureErrors(2, 1)), Hotspots.cumulative(listOf(entry, tempo), "song"))
        assertEquals(null, PracticeHistory.rhythmEntry("u", "song", "Song", HandSelection.RIGHT, null, 80, session().second.report(0), 0))
    }

    @Test
    fun rowsBeforeTheEndListOnlyGradedEvents() {
        val (events, s) = session()
        s.tap(0)
        val rows = Rhythm.measures(events, s.report(100))
        assertEquals(listOf(1, 2, 1), rows.map { it.measure })
        assertEquals(listOf(listOf(0), emptyList(), emptyList()), rows.map { row -> row.marks.map { it.event } })
    }
}
