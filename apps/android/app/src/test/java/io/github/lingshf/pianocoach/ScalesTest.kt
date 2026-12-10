package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.ScaleMark
import io.github.lingshf.pianocoach.ui.ScaleProgress
import io.github.lingshf.pianocoach.ui.continuePiece
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import pianocoach.practice.HistoryEntry
import pianocoach.practice.LadderRecord
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import pianocoach.score.Scales

/** AN47 (ux.md "Scales"): the grid's marks, Home's last scale and Continue. */
class ScalesTest {
    private val d = Scales.MAJORS.first { it.slug == "d-major" }

    private fun entry(
        scoreId: String,
        at: Long,
        hands: HandSelection = HandSelection.BOTH,
        section: Section? = null,
        ladder: LadderRecord? = null,
        tempo: Int? = 100,
    ) = HistoryEntry("e$at", scoreId, "t", hands, section, 0, 2, 2, false, 1.0, 0, at, 1000, tempoPercent = tempo, ladder = ladder)

    private fun ladder(
        complete: Boolean,
        target: Int = 100,
        reached: Int? = 100,
    ) = LadderRecord(target, emptyList(), reached, complete, 5)

    @Test
    fun aRingOncePractisedAndADotOnlyForAWholeBothHandsLadderAtTheTargetOrAbove() {
        val id = Scales.id(d, 1)

        fun mark(vararg e: HistoryEntry) = ScaleProgress.marks(e.toList(), 1)[d]
        assertEquals(ScaleMark.NONE, mark())
        assertEquals(ScaleMark.PRACTISED, mark(entry(id, 1, ladder = ladder(false))))
        assertEquals(ScaleMark.PRACTISED, mark(entry(id, 1, section = Section(1, 1), ladder = ladder(true))))
        assertEquals(ScaleMark.PRACTISED, mark(entry(id, 1, hands = HandSelection.RIGHT, ladder = ladder(true))))
        assertEquals(ScaleMark.PRACTISED, mark(entry(id, 1, ladder = ladder(true, target = 90, reached = 90))))
        assertEquals(ScaleMark.COMPLETED, mark(entry(id, 1, ladder = ladder(false)), entry(id, 2, ladder = ladder(true, target = 110))))
        // Each octave count has its own marks.
        assertEquals(ScaleMark.NONE, ScaleProgress.marks(listOf(entry(id, 1, ladder = ladder(true))), 2)[d])
    }

    @Test
    fun homeShowsTheScalePractisedLast() {
        assertNull(ScaleProgress.lastLine(listOf(entry("piece.musicxml", 5))))
        val e = Scales.MINORS.first { it.slug == "fs-minor" }
        val history =
            listOf(
                entry(Scales.id(d, 1), 1, ladder = ladder(false, reached = 68)),
                entry(Scales.id(e, 2), 3, tempo = 80),
                entry("piece.musicxml", 9),
            )
        assertEquals("F♯ minor · 2 octaves · 80 %", ScaleProgress.lastLine(history))
        assertEquals("D major · reached 68 %", ScaleProgress.lastLine(history.take(1)))
    }

    @Test
    fun continueIgnoresScales() {
        val piece = ScoreInfo("piece.musicxml", "Piece")
        val other = ScoreInfo("other.musicxml", "Other")
        val history = listOf(entry(AppCore.historyId(piece), 1), entry(Scales.id(d, 1), 2))
        assertEquals(piece, continuePiece(listOf(piece, other), history, other))
        assertEquals(other, continuePiece(listOf(other), emptyList(), other))
        assertNull(continuePiece(listOf(other), emptyList(), AppCore.scaleInfo(d, 1)))
    }
}
