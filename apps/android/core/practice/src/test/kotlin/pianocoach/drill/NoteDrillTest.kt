package pianocoach.drill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** AN40: the note reading drill of docs/ux.md "Note reading drill". */
class NoteDrillTest {
    private fun names(level: Int) = DrillLevels.newAt(level).map { it.label }

    private fun NoteDrill.playRight(nowMs: Long): DrillAnswer {
        val p = prompt!!
        var last: DrillAnswer = DrillAnswer.Ignored
        p.pitches.forEach { last = onPlayed(it, nowMs) }
        p.pitches.forEach { onReleased(it) }
        return last
    }

    private fun NoteDrill.playWrong(nowMs: Long): DrillAnswer {
        val wrong = (21..108).first { it !in prompt!!.pitches }
        return onPlayed(wrong, nowMs).also { onReleased(wrong) }
    }

    @Test
    fun eachLevelAddsItsNotes() {
        assertEquals("C4 D4 E4 F4 G4 A4 B4 C5 D5 E5 F5 G5".split(" "), names(1))
        assertTrue(DrillLevels.newAt(1).all { it.clef == Clef.TREBLE })
        assertEquals("F2 G2 A2 B2 C3 D3 E3 F3 G3 A3 B3 C4".split(" "), names(2))
        assertTrue(DrillLevels.newAt(2).all { it.clef == Clef.BASS })
        assertEquals("A5 B5 C6 C2 D2 E2".split(" "), names(3))
        val accidentals = DrillLevels.newAt(4)
        assertTrue(accidentals.all { DrillLevels.isBlack(it.pitches.single()) && it.notes.single().alter != 0 })
        assertTrue("F#4" in accidentals.map { it.label } && "Gb4" in accidentals.map { it.label } && "Bb2" in accidentals.map { it.label })
        assertFalse(accidentals.any { it.label.startsWith("E#") || it.label.startsWith("Cb") })
        val chords = DrillLevels.newAt(5)
        assertTrue(chords.all { it.notes.size in 2..3 && it.notes.all { n -> n.alter == 0 } })
        assertTrue(chords.all { it.pitches.max() - it.pitches.min() <= 12 })
        assertTrue("C4 E4 G4" in chords.filter { it.clef == Clef.TREBLE }.map { it.label })
        assertTrue("C3 G3" in chords.filter { it.clef == Clef.BASS }.map { it.label })
        assertEquals(
            DrillLevels.upTo(5).size,
            DrillLevels
                .upTo(5)
                .map { it.id }
                .toSet()
                .size,
        )
        assertEquals((1..3).sumOf { DrillLevels.newAt(it).size }, DrillLevels.upTo(3).size)
    }

    @Test
    fun promptsStayInTheLevelAndNeverRepeatBackToBack() {
        val drill = NoteDrill(random = Random(1), setMs = Long.MAX_VALUE)
        val allowed = DrillLevels.upTo(1).map { it.id }.toSet()
        var previous: String? = null
        repeat(300) { i ->
            val p = drill.next(i * 10L)!!
            assertTrue(p.id in allowed)
            assertTrue(p.id != previous)
            previous = p.id
            // A miss now and then keeps the level at 1 and sends notes back.
            if (i % 3 == 0) drill.playWrong(i * 10L)
            drill.playRight(i * 10L)
        }
        assertEquals(1, drill.level)
    }

    @Test
    fun aboutHalfThePromptsAreTheLevelsNewNotes() {
        val fresh = DrillLevels.newAt(3).map { it.id }.toSet()
        var newOnes = 0
        // Four right answers each, so the level stays at 3 and no miss weighs on the choice.
        repeat(250) { seed ->
            val drill = NoteDrill(startLevel = 3, random = Random(seed), setMs = Long.MAX_VALUE)
            repeat(4) { i ->
                if (drill.next(i * 10L)!!.id in fresh) newOnes++
                drill.playRight(i * 10L)
            }
            assertEquals(3, drill.level)
        }
        // Half from the new notes plus their share (6 of 30) of the whole range: about 60 %.
        assertTrue("new $newOnes of 1000", newOnes in 520..680)
    }

    @Test
    fun weakNotesComeBackMoreOften() {
        fun count(weak: Map<String, Int>): Int {
            val drill = NoteDrill(random = Random(3), weakNotes = weak, setMs = Long.MAX_VALUE)
            var f5 = 0
            repeat(600) { i ->
                if (drill.next(i * 10L)!!.label == "F5") f5++
                if (i % 2 == 0) drill.playWrong(i * 10L)
                drill.playRight(i * 10L)
            }
            return f5
        }
        assertTrue(count(mapOf("F5" to 3)) > 2 * count(emptyMap()))
    }

    @Test
    fun aMissedPromptComesBackOnceWithinTheNextThree() {
        repeat(20) { seed ->
            val drill = NoteDrill(random = Random(seed), setMs = Long.MAX_VALUE)
            val missed = drill.next(0)!!
            assertTrue(drill.playWrong(0) is DrillAnswer.Wrong)
            assertTrue((drill.playRight(100) as DrillAnswer.Right).firstTry.not())
            val after = (1..6).map { drill.next(it * 1000L)!!.also { _ -> drill.playRight(it * 1000L) }.id }
            assertTrue(after.first() != missed.id)
            assertTrue("seed $seed: $after", missed.id in after.subList(1, 3))
        }
    }

    /** M0 #275 R1: misses that overlap, or a prompt missed again, still come back within the next three. */
    @Test
    fun everyMissComesBackWithinTheNextThreeWhenMissesOverlap() {
        for (seed in 0 until 200) {
            val drill = NoteDrill(random = Random(seed), setMs = Long.MAX_VALUE)
            val pattern = Random(seed + 1_000)
            val shown = mutableListOf<String>()
            val missedAt = mutableListOf<Int>()
            repeat(300) { i ->
                val p = drill.next(i * 500L)!!
                shown += p.label
                if (pattern.nextInt(3) != 0) {
                    drill.onPlayed(21, i * 500L + 100)
                    drill.onReleased(21)
                    missedAt += i
                }
                p.pitches.forEach { drill.onPlayed(it, i * 500L + 200) }
                p.pitches.forEach(drill::onReleased)
            }
            for (i in missedAt.filter { it < 296 }) {
                assertTrue("seed $seed: ${shown[i]} at $i back in ${shown.subList(i + 1, i + 4)}", shown[i] in shown.subList(i + 1, i + 4))
            }
        }
        // The case M0 found: C4 at prompt 58 came back fourth.
        val drill = NoteDrill(random = Random(0))
        val prompts = mutableListOf<String>()
        repeat(63) { i ->
            val p = drill.next(i * 500L)!!
            prompts += p.label
            if (i % 4 != 0) {
                drill.onPlayed(21, i * 500L + 100)
                drill.onReleased(21)
            }
            p.pitches.forEach { drill.onPlayed(it, i * 500L + 200) }
            p.pitches.forEach(drill::onReleased)
        }
        assertTrue(prompts[58] in prompts.subList(59, 62))
    }

    @Test
    fun aStreakRaisesTheLevelAndMissesLowerIt() {
        val drill = NoteDrill(random = Random(5), setMs = Long.MAX_VALUE)
        var t = 0L
        repeat(4) {
            drill.next(t)
            assertEquals(0, (drill.playRight(t) as DrillAnswer.Right).levelChange)
            t += 1000
        }
        drill.next(t)
        assertEquals(1, (drill.playRight(t) as DrillAnswer.Right).levelChange)
        assertEquals(2, drill.level)
        assertEquals(0, drill.streak)

        // One miss alone does not lower it; two among the last four do.
        drill.next(t)
        drill.playWrong(t)
        assertEquals(0, (drill.playRight(t) as DrillAnswer.Right).levelChange)
        drill.next(t)
        drill.playRight(t)
        drill.next(t)
        drill.playWrong(t)
        assertEquals(-1, (drill.playRight(t) as DrillAnswer.Right).levelChange)
        assertEquals(1, drill.level)

        // Never below 1 or above 5.
        repeat(4) {
            drill.next(t)
            drill.playWrong(t)
            drill.playRight(t)
        }
        assertEquals(1, drill.level)
        val top = NoteDrill(startLevel = 9, random = Random(5), setMs = Long.MAX_VALUE)
        assertEquals(5, top.level)
        repeat(10) {
            top.next(t)
            top.playRight(t)
        }
        assertEquals(5, top.level)
    }

    @Test
    fun theMinuteRunsFromTheFirstPromptOnScreenNotFromItsEngraving() {
        val drill = NoteDrill(random = Random(2), setMs = 60_000)
        drill.next(0)
        assertFalse(drill.started)
        // Three seconds to engrave and draw the first prompt.
        drill.shown(3_000)
        assertTrue(drill.started)
        assertEquals(60_000, drill.remainingMs(3_000))
        drill.onPlayed(drill.prompt!!.pitches.single(), 4_000)
        drill.next(4_000)
        // Later prompts take their own time to draw but the minute keeps running.
        drill.shown(5_000)
        assertEquals(58_000, drill.remainingMs(5_000))
        assertFalse(drill.isOver(62_999))
        assertTrue(drill.isOver(63_000))
    }

    @Test
    fun aWrongKeyKeepsThePromptAndCountsOneMiss() {
        val drill = NoteDrill(random = Random(2), setMs = Long.MAX_VALUE)
        val p = drill.next(900)!!
        // Engraving took 100 ms: the time runs from the prompt on screen.
        drill.shown(1_000)
        val wrong = p.pitches.single() + 1
        assertEquals(DrillAnswer.Wrong(wrong), drill.onPlayed(wrong, 1_200))
        // The same note an octave up is wrong too.
        assertEquals(DrillAnswer.Wrong(p.pitches.single() + 12), drill.onPlayed(p.pitches.single() + 12, 1_300))
        assertEquals(p, drill.prompt)
        val right = drill.onPlayed(p.pitches.single(), 2_400) as DrillAnswer.Right
        assertEquals(1_400, right.responseMs)
        assertFalse(right.firstTry)
        assertNull(drill.prompt)
        assertEquals(DrillAnswer.Ignored, drill.onPlayed(p.pitches.single(), 2_500))
        val r = drill.record(3_000)
        assertEquals(1, r.answered)
        assertEquals(0, r.rightFirstTry)
        assertEquals(mapOf(p.label to 1), r.misses)
    }

    @Test
    fun aChordNeedsAllItsNotesDownTogether() {
        val drill = NoteDrill(startLevel = 5, random = Random(11), setMs = Long.MAX_VALUE)
        var p = drill.next(0)!!
        var t = 0L
        while (!p.isChord) {
            drill.playRight(t)
            t += 10
            p = drill.next(t)!!
        }
        val (low, high) = p.pitches.sorted().let { it.first() to it.last() }
        assertEquals(DrillAnswer.Partial, drill.onPlayed(low, t + 100))
        drill.onReleased(low)
        p.pitches.filter { it != low }.forEach { assertEquals(DrillAnswer.Partial, drill.onPlayed(it, t + 200)) }
        val right = drill.onPlayed(low, t + 300) as DrillAnswer.Right
        assertTrue(right.firstTry)
        assertEquals(300, right.responseMs)
        // A note outside the chord is a miss.
        p.pitches.forEach { drill.onReleased(it) }
        val next = drill.next(t + 400)!!
        assertTrue(drill.onPlayed(next.pitches.max() + 1, t + 500) is DrillAnswer.Wrong)
        assertTrue(high > low)
    }

    @Test
    fun theSetEndsAfterAMinuteAndAnOpenPromptDoesNotCount() {
        val drill = NoteDrill(random = Random(4))
        assertEquals(60_000, drill.remainingMs(500))
        drill.next(1_000)
        drill.playRight(2_000)
        drill.next(2_000)
        drill.playWrong(30_000)
        drill.playRight(31_000)
        drill.next(31_000)
        drill.playWrong(60_000)
        assertEquals(1_000, drill.remainingMs(60_000))
        assertFalse(drill.isOver(60_999))
        assertTrue(drill.isOver(61_000))
        assertEquals(DrillAnswer.Ignored, drill.onPlayed(drill.prompt!!.pitches.single(), 61_000))
        assertNull(drill.next(61_000))
        val r = drill.record(61_000)
        assertEquals(2, r.answered)
        assertEquals(1, r.rightFirstTry)
        assertEquals(50, r.accuracyPercent)
        assertEquals(15_000L, r.medianMs)
        assertEquals(1, r.misses.values.sum())
    }

    @Test
    fun theSummaryShowsTheMostMissedNotes() {
        val r = DrillRecord(0, 10, 6, 1_300, 1, 2, mapOf("F2" to 2, "A5" to 1, "B3" to 2, "C4" to 1))
        assertEquals(listOf("B3" to 2, "F2" to 2, "A5" to 1), r.mostMissed())
        assertEquals(60, r.accuracyPercent)
        assertEquals(0, DrillRecord(0, 0, 0, null, 1, 1).accuracyPercent)
        assertEquals(1_500L, NoteDrill.median(listOf(2_000, 1_000, 3_000, 1_000)))
        assertNull(NoteDrill.median(emptyList()))
    }

    @Test
    fun setsSurviveARoundTripNewestFirst() {
        val sets =
            listOf(
                DrillRecord(1_000, 12, 11, 1_400, 1, 2, mapOf("F2" to 1)),
                DrillRecord(5_000, 20, 15, null, 3, 3, mapOf("C4 E4 G4" to 2, "Bb2" to 3)),
            )
        assertEquals(sets.reversed(), DrillFile.decode(DrillFile.encode(sets)))
        assertEquals(mapOf("F2" to 1, "C4 E4 G4" to 2, "Bb2" to 3), DrillFile.weakNotes(sets))
        val text =
            """{"version":1,"sets":[{"finishedAt":1,"answered":2,"rightFirstTry":3,"startLevel":1,"endLevel":1},
              {"finishedAt":2,"answered":2,"rightFirstTry":1,"startLevel":1,"endLevel":7},
              {"finishedAt":3,"answered":2,"rightFirstTry":1,"medianMs":900,"startLevel":2,"endLevel":1}]}"""
        assertEquals(listOf(DrillRecord(3, 2, 1, 900, 2, 1)), DrillFile.decode(text))
        assertThrows(IllegalArgumentException::class.java) { DrillFile.decode("""{"version":2,"sets":[]}""") }
        assertThrows(IllegalArgumentException::class.java) { DrillFile.decode("nope") }
    }

    @Test
    fun meiWritesTheClefAccidentalsAndOneWholeNoteOrChord() {
        val note = DrillPrompt(Clef.BASS, listOf(DrillNote('B', -1, 2)))
        val mei = DrillNotation.mei(note)
        assertTrue(mei.contains("""clef.shape="F" clef.line="4""""))
        assertTrue(mei.contains("""<note xml:id="drill-n0" pname="b" oct="2" accid="f" dur="1"/>"""))
        assertFalse(mei.contains("meter"))
        val chord = DrillPrompt(Clef.TREBLE, listOf(DrillNote('G', 0, 4), DrillNote('C', 0, 4), DrillNote('E', 0, 4)))
        val chordMei = DrillNotation.mei(chord)
        assertTrue(chordMei.contains("""clef.shape="G" clef.line="2""""))
        assertTrue(
            chordMei.contains(
                """<chord xml:id="drill-chord" dur="1"><note xml:id="drill-n0" pname="c" oct="4"/><note xml:id="drill-n1" pname="e" oct="4"/>""",
            ),
        )
        assertEquals("C4 E4 G4", chord.label)
        assertEquals(listOf(60, 64, 67), chord.pitches.sorted())
        assertEquals("C#4", DrillNote.nameOf(61))
        assertEquals("A0", DrillNote.nameOf(21))
    }
}
