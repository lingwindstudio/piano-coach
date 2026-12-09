package pianocoach.drill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class EarDrillTest {
    private fun EarDrill.playRight(nowMs: Long): EarAnswer {
        val p = phrase!!
        listened(nowMs)
        var last: EarAnswer = EarAnswer.Ignored
        for (pitch in p.pitches) last = onPlayed(pitch, nowMs + 500)
        return last
    }

    private fun EarDrill.playWrongThenRight(nowMs: Long): EarAnswer {
        val p = phrase!!
        listened(nowMs)
        onPlayed(p.pitches[0] + 1, nowMs)
        var last: EarAnswer = EarAnswer.Ignored
        for (pitch in p.pitches) last = onPlayed(pitch, nowMs + 500)
        return last
    }

    @Test
    fun everyLevelMakesPhrasesThatFitIt() {
        val random = Random(7)
        for (level in 1..EarLevels.MAX) {
            repeat(500) {
                val p = EarLevels.phrase(level, random)
                assertTrue("level $level: ${p.label}", EarLevels.fits(p, level))
            }
        }
        assertTrue(EarLevels.fits(EarPhrase(listOf(DrillNote.parse("E4")!!, DrillNote.parse("E4")!!)), 1))
        assertFalse(EarLevels.fits(EarPhrase(listOf(DrillNote.parse("C4")!!, DrillNote.parse("E4")!!)), 1))
        assertFalse(EarLevels.fits(EarPhrase(listOf(DrillNote.parse("C4")!!, DrillNote.parse("C4")!!, DrillNote.parse("D4")!!)), 2))
        assertFalse(EarLevels.fits(EarPhrase(List(5) { DrillNote.parse(if (it % 2 == 0) "A3" else "B3")!! }), 4))
    }

    @Test
    fun keysWhileThePhrasePlaysAreIgnoredAndTheAnswerIsTheSequence() {
        val d = EarDrill(random = Random(1))
        val p = d.next()!!
        assertEquals(EarAnswer.Ignored, d.onPlayed(p.pitches[0], 0))
        d.listened(1_000)
        assertEquals(EarAnswer.Progress(1), d.onPlayed(p.pitches[0], 1_200))
        val right = d.onPlayed(p.pitches[1], 2_500) as EarAnswer.Right
        assertEquals(1_500L, right.responseMs)
        assertTrue(right.firstTry)
        assertNull(d.phrase)
        assertEquals(EarAnswer.Ignored, d.onPlayed(60, 3_000))
    }

    @Test
    fun aWrongKeyIsOneMissAndTheAnswerStartsAgain() {
        val d = EarDrill(startLevel = 2, random = Random(2))
        val p = d.next()!!
        d.listened(0)
        assertEquals(EarAnswer.Progress(1), d.onPlayed(p.pitches[0], 10))
        val wrong = p.pitches[1] + 12
        assertEquals(EarAnswer.Wrong(wrong), d.onPlayed(wrong, 20))
        assertEquals(0, d.count)
        // The second note is not taken as the first.
        if (p.pitches[1] != p.pitches[0]) assertEquals(EarAnswer.Wrong(p.pitches[1]), d.onPlayed(p.pitches[1], 30))
        for (pitch in p.pitches.dropLast(1)) d.onPlayed(pitch, 40)
        val right = d.onPlayed(p.pitches.last(), 50) as EarAnswer.Right
        assertFalse(right.firstTry)
        assertEquals(0, d.rightFirstTry)
        assertEquals(1, d.answered)
    }

    @Test
    fun anOctaveOffIsWrong() {
        val d = EarDrill(random = Random(3))
        val p = d.next()!!
        d.listened(0)
        assertEquals(EarAnswer.Wrong(p.pitches[0] + 12), d.onPlayed(p.pitches[0] + 12, 1))
    }

    @Test
    fun replayRestartsTheAnswerWithoutAMissAndShowNotesIsAMiss() {
        val d = EarDrill(random = Random(4))
        val p = d.next()!!
        d.listened(0)
        d.onPlayed(p.pitches[0], 10)
        d.replay()
        assertEquals(0, d.count)
        assertEquals(EarAnswer.Ignored, d.onPlayed(p.pitches[1], 20))
        val right = d.playRight(1_000) as EarAnswer.Right
        assertTrue(right.firstTry)
        assertEquals(1, d.replays)

        val q = d.next()!!
        assertFalse(d.notesShown)
        d.showNotes()
        assertTrue(d.notesShown)
        assertEquals(q, d.phrase)
        assertFalse((d.playRight(2_000) as EarAnswer.Right).firstTry)
        assertEquals(1, d.rightFirstTry)
    }

    @Test
    fun threeRightInARowRaiseTheLevelAndTwoMissesInFourLowerIt() {
        val d = EarDrill(startLevel = 2, random = Random(5))
        repeat(2) {
            d.next()
            assertEquals(0, (d.playRight(0) as EarAnswer.Right).levelChange)
        }
        d.next()
        assertEquals(1, (d.playRight(0) as EarAnswer.Right).levelChange)
        assertEquals(3, d.level)
        d.next()
        assertEquals(0, (d.playWrongThenRight(0) as EarAnswer.Right).levelChange)
        d.next()
        d.playRight(0)
        d.next()
        assertEquals(-1, (d.playWrongThenRight(0) as EarAnswer.Right).levelChange)
        assertEquals(2, d.level)
        assertEquals(3, d.next()!!.notes.size)
    }

    @Test
    fun theLevelStaysWithinOneToFive() {
        val top = EarDrill(startLevel = 9, random = Random(6))
        assertEquals(5, top.startLevel)
        repeat(3) {
            top.next()
            assertEquals(0, (top.playRight(0) as EarAnswer.Right).levelChange)
        }
        val bottom = EarDrill(startLevel = 0, random = Random(6))
        repeat(2) {
            bottom.next()
            assertEquals(0, (bottom.playWrongThenRight(0) as EarAnswer.Right).levelChange)
        }
        assertEquals(1, bottom.level)
    }

    @Test
    fun noPhraseRepeatsTheOneBeforeAndAMissedPhraseComesBackOnceWithinThree() {
        repeat(30) { seed ->
            val d = EarDrill(random = Random(seed), phrases = 1_000)
            var before: String? = null
            val missedAt = mutableMapOf<String, Int>()
            for (i in 1..200) {
                val p = d.next()!!
                assertNotEquals("seed $seed phrase $i", before, p.label)
                before = p.label
                missedAt.remove(p.label)
                missedAt.forEach { (label, at) -> assertTrue("seed $seed: $label missed at $at not back by $i", i - at < 3) }
                // Miss every fifth phrase, at level 1 where phrases repeat by chance too.
                if (i % 5 == 0) {
                    d.playWrongThenRight(0)
                    missedAt[p.label] = i
                } else {
                    d.playRight(0)
                }
            }
        }
    }

    @Test
    fun aSetIsTenPhrasesAndItsRecordSummarisesIt() {
        val d = EarDrill(startLevel = 3, random = Random(8))
        var t = 0L
        for (i in 0 until EarDrill.PHRASES) {
            d.next()!!
            if (i == 0) d.replay()
            d.listened(t)
            val p = d.phrase!!
            if (i < 2) d.onPlayed(p.pitches[0] + 1, t)
            for (pitch in p.pitches) d.onPlayed(pitch, t + 1_000L * (i + 1))
            t += 20_000
        }
        assertTrue(d.isOver)
        assertNull(d.next())
        val r = d.record(99)
        assertEquals(EarRecord(99, 10, 8, 1, 5_500, 3, r.endLevel), r)
        assertEquals(d.level, r.endLevel)
    }

    @Test
    fun aPhraseIsEngravedInOrderAsQuarterNotesOnOneClef() {
        val high = EarPhrase(listOf("E4", "C4", "G4").map { DrillNote.parse(it)!! })
        val mei = DrillNotation.mei(high)
        assertTrue(mei.contains("""clef.shape="G""""))
        assertEquals(
            listOf("e4", "c4", "g4"),
            Regex("""<note xml:id="ear-n\d" pname="(.)" oct="(\d)" dur="4"/>""").findAll(mei).map { it.groupValues[1] + it.groupValues[2] }.toList(),
        )
        assertTrue(DrillNotation.mei(EarPhrase(listOf("A3", "B3").map { DrillNote.parse(it)!! })).contains("""clef.shape="F""""))
    }

    @Test
    fun theFileKeepsSetsNewestFirstAndSkipsBrokenOnes() {
        val a = EarRecord(1, 10, 7, 2, 1_800, 1, 2)
        val b = EarRecord(5, 0, 0, 0, null, 3, 3)
        assertEquals(listOf(b, a), EarFile.decode(EarFile.encode(listOf(a, b))))
        val broken =
            """{"version":1,"sets":[{"finishedAt":2,"answered":3,"rightFirstTry":4,"replays":0,"medianMs":1,"startLevel":1,"endLevel":1},""" +
                """{"finishedAt":3,"answered":1,"rightFirstTry":1,"replays":0,"medianMs":1,"startLevel":1,"endLevel":6},""" +
                """{"finishedAt":4,"answered":1,"rightFirstTry":1,"replays":0,"medianMs":1,"startLevel":1,"endLevel":1}]}"""
        assertEquals(listOf(EarRecord(4, 1, 1, 0, 1, 1, 1)), EarFile.decode(broken))
        assertThrows(IllegalArgumentException::class.java) { EarFile.decode("""{"version":2,"sets":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { EarFile.decode("not json") }
    }
}
