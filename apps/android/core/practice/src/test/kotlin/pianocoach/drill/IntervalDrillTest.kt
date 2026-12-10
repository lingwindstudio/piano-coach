package pianocoach.drill

import org.junit.Assert
import org.junit.Test
import kotlin.random.Random

private fun assertEquals(
    expected: Any?,
    actual: Any?,
    message: String? = null,
) = Assert.assertEquals(message, expected, actual)

private fun assertEquals(
    expected: Double,
    actual: Double,
    delta: Double,
    message: String,
) = Assert.assertEquals(message, expected, actual, delta)

private fun assertNotEquals(
    unexpected: Any?,
    actual: Any?,
) = Assert.assertNotEquals(unexpected, actual)

private fun assertTrue(
    condition: Boolean,
    message: String? = null,
) = Assert.assertTrue(message, condition)

private fun assertFalse(condition: Boolean) = Assert.assertFalse(condition)

private inline fun <reified T> assertIs(
    value: Any?,
    message: String? = null,
): T {
    Assert.assertTrue(message ?: "expected ${T::class.simpleName}, was $value", value is T)
    return value as T
}

private inline fun <reified T : Throwable> assertFailsWith(crossinline block: () -> Unit) {
    Assert.assertThrows(T::class.java) { block() }
}

class IntervalDrillTest {
    private fun kinds(vararg s: String) = s.map { EarKind.ofKey(it)!! }.toSet()

    @Test
    fun levelsAddTheSpecifiedKinds() {
        assertEquals(kinds("M2:up", "M3:up", "P5:up", "P8:up"), IntervalLevels.upTo(1).toSet())
        assertEquals(
            kinds("m3:up", "P4:up", "M6:up", "M2:down", "M3:down", "P5:down", "P8:down", "m3:down", "P4:down", "M6:down"),
            IntervalLevels.newAt(2).toSet(),
        )
        assertEquals(24, IntervalLevels.upTo(3).size)
        assertTrue(IntervalLevels.upTo(3).none { it.direction == EarDirection.TOGETHER || it.item.isTriad })
        assertEquals(12, IntervalLevels.newAt(4).size)
        assertTrue(IntervalLevels.newAt(4).all { it.direction == EarDirection.TOGETHER && !it.item.isTriad })
        assertEquals(kinds("maj:up", "maj:down", "maj:together", "min:up", "min:down", "min:together"), IntervalLevels.newAt(5).toSet())
        assertEquals(42, IntervalLevels.upTo(5).toSet().size)
    }

    @Test
    fun promptsStayInTheirLevelAndRange() {
        val random = Random(1)
        for (level in 1..5) {
            val newKinds = IntervalLevels.newAt(level).toSet()
            var fromNew = 0
            repeat(2000) {
                val p = IntervalLevels.prompt(level, random)
                assertTrue(p.kind in IntervalLevels.upTo(level))
                if (p.kind in newKinds) fromNew++
                assertTrue(p.low in if (p.kind.item.isTriad) 48..67 else 48..72, "${p.id}")
                assertEquals(
                    p.kind.item.semitones
                        .map { p.low + it },
                    p.notes.map { it.midi },
                )
            }
            // Half from the new kinds, plus the new kinds' share of the other half.
            val share = newKinds.size.toDouble() / IntervalLevels.upTo(level).size
            assertEquals(0.5 + share / 2, fromNew / 2000.0, 0.05, "level $level")
        }
        val lows = (1..3000).map { IntervalLevels.prompt(5, random) }
        assertTrue(lows.any { DrillNote.nameOf(it.low).contains('#') }, "black keys are given notes too")
        assertEquals(48, lows.minOf { it.low })
    }

    @Test
    fun spellingAndGivenNote() {
        val tritone = IntervalPrompt(EarKind(EarItem.TRITONE, EarDirection.UP), 60)
        assertEquals(listOf("C4", "F#4"), tritone.notes.map { it.name })
        val minor = IntervalPrompt(EarKind(EarItem.MINOR_TRIAD, EarDirection.DOWN), 61)
        assertEquals(listOf("C#4", "E4", "G#4"), minor.notes.map { it.name })
        assertEquals(listOf(68, 64, 61), minor.pitches)
        assertEquals("Starts on G♯4", minor.givenLine)
        val major = IntervalPrompt(EarKind(EarItem.MAJOR_TRIAD, EarDirection.TOGETHER), 63)
        assertEquals(listOf("Eb4", "G4", "Bb4"), major.notes.map { it.name })
        assertEquals("Lowest note E♭4", major.givenLine)
        assertEquals(Clef.BASS, IntervalPrompt(EarKind(EarItem.MAJOR_3RD, EarDirection.UP), 48).clef)
    }

    private fun drill(vararg prompts: IntervalPrompt): Pair<IntervalDrill, ArrayDeque<IntervalPrompt>> =
        IntervalDrill(random = Random(3)) to ArrayDeque(prompts.toList())

    private fun IntervalDrill.answer(
        p: IntervalPrompt,
        at: Long,
    ): IntervalAnswer {
        listened(at)
        var last: IntervalAnswer = IntervalAnswer.Ignored
        p.pitches.forEach { last = onPlayed(it, at + 500) }
        if (p.together) p.pitches.forEach(::onReleased)
        return last
    }

    @Test
    fun upAndDownAnswerInOrderAndAWrongKeyStartsAgain() {
        val d = IntervalDrill(random = Random(7))
        val p = d.next()!!
        assertFalse(d.answering)
        assertEquals(IntervalAnswer.Ignored, d.onPlayed(p.pitches[0], 10), "keys during the sound are ignored")
        d.listened(1000)
        if (p.together) return
        assertEquals(IntervalAnswer.Progress(1), d.onPlayed(p.pitches[0], 1100))
        assertIs<IntervalAnswer.Wrong>(d.onPlayed(p.pitches[0] + 13, 1200))
        assertEquals(0, d.count)
        p.pitches.dropLast(1).forEach { d.onPlayed(it, 1300) }
        val right = assertIs<IntervalAnswer.Right>(d.onPlayed(p.pitches.last(), 2500))
        assertFalse(right.firstTry)
        assertEquals(1500L, right.responseMs)
        assertEquals(1, d.answered)
        assertEquals(0, d.rightFirstTry)
    }

    @Test
    fun downIsAnsweredFromTheTop() {
        val d = IntervalDrill(startLevel = 2, random = Random(11), prompts = 500)
        var p = d.next()!!
        while (p.kind.direction != EarDirection.DOWN) {
            d.answer(p, 0)
            p = d.next()!!
        }
        d.listened(0)
        assertIs<IntervalAnswer.Wrong>(d.onPlayed(p.pitches.min(), 10), "the lowest is not first when down")
        d.onPlayed(p.pitches[0], 20)
        assertIs<IntervalAnswer.Right>(d.onPlayed(p.pitches[1], 30))
    }

    private fun togetherDrill(): Pair<IntervalDrill, IntervalPrompt> {
        val d = IntervalDrill(startLevel = 5, random = Random(5), prompts = 500)
        repeat(200) {
            val p = d.next()!!
            if (p.together && p.kind.item.isTriad) return d to p
            d.answer(p, 0)
            if (d.isOver) error("no triad together")
        }
        error("no triad together")
    }

    @Test
    fun togetherNeedsAllDownAtOnceInAnyOrder() {
        val (d, p) = togetherDrill()
        val answered = d.answered
        d.listened(0)
        val (low, mid, high) = p.pitches
        assertEquals(IntervalAnswer.Progress(1), d.onPlayed(high, 10))
        assertEquals(IntervalAnswer.Progress(2), d.onPlayed(low, 20))
        d.onReleased(high)
        assertEquals(IntervalAnswer.Progress(2), d.onPlayed(mid, 30), "a lifted key no longer counts")
        val right = assertIs<IntervalAnswer.Right>(d.onPlayed(high, 40))
        assertTrue(right.firstTry)
        assertEquals(answered + 1, d.answered)
    }

    @Test
    fun togetherWrongKeyIsAMissAndLiftsTheAnswer() {
        val (d, p) = togetherDrill()
        d.listened(0)
        d.onPlayed(p.pitches[0], 10)
        assertIs<IntervalAnswer.Wrong>(d.onPlayed(p.pitches[0] + 1, 20))
        assertEquals(0, d.count)
        p.pitches.forEach(d::onReleased)
        val right = assertIs<IntervalAnswer.Right>(d.answer(p, 100))
        assertFalse(right.firstTry)
    }

    @Test
    fun replayIsNotAMissButShowNotesIs() {
        val d = IntervalDrill(random = Random(2))
        val p = d.next()!!
        d.listened(0)
        d.onPlayed(p.pitches[0], 10)
        d.replay()
        assertEquals(0, d.count)
        assertEquals(IntervalAnswer.Ignored, d.onPlayed(p.pitches[0], 20))
        assertTrue(assertIs<IntervalAnswer.Right>(d.answer(p, 100)).firstTry)
        assertEquals(1, d.replays)

        val q = d.next()!!
        d.showNotes()
        assertTrue(d.notesShown)
        d.listened(0)
        assertIs<IntervalAnswer.Wrong>(d.onPlayed(q.pitches[0] + 1, 10))
        assertFalse(assertIs<IntervalAnswer.Right>(d.answer(q, 100)).firstTry)
        assertEquals(
            1,
            d
                .record(0)
                .heard.values
                .sum() -
                d
                    .record(0)
                    .right.values
                    .sum(),
            "one miss at most per prompt",
        )
    }

    @Test
    fun neverTheSamePromptTwiceAndAMissComesBackWithinThree() {
        repeat(30) { seed ->
            val d = IntervalDrill(startLevel = 1, random = Random(seed), prompts = 40)
            var previous: String? = null
            var missed: String? = null
            var missedAt = 0
            var shown = 0
            while (true) {
                val p = d.next() ?: break
                shown++
                assertNotEquals(previous, p.id)
                if (p.id == missed) missed = null
                if (missed != null) assertTrue(shown - missedAt <= 3, "seed $seed: $missed did not come back")
                previous = p.id
                if (shown == 2) {
                    d.showNotes()
                    missed = p.id
                    missedAt = shown
                }
                d.answer(p, 0)
            }
            assertEquals(null, missed, "seed $seed")
        }
    }

    @Test
    fun threeRightRaiseAndTwoMissesInFourLower() {
        val d = IntervalDrill(startLevel = 2, random = Random(9))
        repeat(2) { d.answer(d.next()!!, 0) }
        val up = assertIs<IntervalAnswer.Right>(d.answer(d.next()!!, 0))
        assertEquals(1, up.levelChange)
        assertEquals(3, d.level)
        d.next()!!.also { d.showNotes() }.let { d.answer(it, 0) }
        d.answer(d.next()!!, 0)
        val p = d.next()!!
        d.showNotes()
        assertEquals(-1, assertIs<IntervalAnswer.Right>(d.answer(p, 0)).levelChange)
        assertEquals(2, d.level)
    }

    @Test
    fun aSetHasTenAndTheSummaryNamesTheMostMissed() {
        val d = IntervalDrill(random = Random(4))
        val misses = mutableMapOf<String, Int>()
        var i = 0
        while (true) {
            val p = d.next() ?: break
            if (i++ % 3 == 0) {
                d.showNotes()
                misses.merge(p.kind.label, 1, Int::plus)
            }
            d.answer(p, i * 1000L)
        }
        assertTrue(d.isOver)
        val r = d.record(99)
        assertEquals(10, r.answered)
        assertEquals(6, r.rightFirstTry)
        assertEquals(10, r.heard.values.sum())
        assertEquals(6, r.right.values.sum())
        assertEquals(500L, r.medianMs)
        val most = r.mostMissed()
        assertTrue(most.size <= 3)
        assertEquals(
            misses.entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .take(3)
                .map { it.key to it.value },
            most,
        )
        assertTrue(most.all { it.first.contains(", ") }, "named like \"Minor 6th, down\"")
    }

    @Test
    fun accuracyPerKindOverAllSetsLowestFirst() {
        val sets =
            listOf(
                IntervalRecord(
                    2,
                    10,
                    8,
                    0,
                    1,
                    1,
                    1,
                    heard = mapOf("m6:down" to 2, "P5:up" to 2, "M2:up" to 6),
                    right =
                        mapOf(
                            "m6:down" to 0,
                            "P5:up" to 2,
                            "M2:up" to 6,
                        ),
                ),
                IntervalRecord(1, 4, 3, 0, 1, 1, 1, heard = mapOf("m6:down" to 1, "P5:up" to 2, "M3:up" to 1), right = mapOf("m6:down" to 1, "P5:up" to 1)),
            )
        val acc = IntervalAccuracy.of(sets)
        assertEquals(listOf("Minor 6th, down", "Perfect 5th, up", "Major 2nd, up"), acc.map { it.label })
        assertEquals(listOf(33, 75, 100), acc.map { it.percent })
    }

    @Test
    fun fileRoundTripsAndRejectsOtherFiles() {
        val a = IntervalRecord(5, 10, 7, 2, 1800, 2, 3, mapOf("M2:up" to 4, "m3:down" to 6), mapOf("M2:up" to 4, "m3:down" to 3))
        val b = IntervalRecord(9, 0, 0, 0, null, 1, 1)
        val text = IntervalFile.encode(listOf(a, b))
        assertEquals(listOf(b, a), IntervalFile.decode(text))
        assertFailsWith<IllegalArgumentException> { IntervalFile.decode("not json") }
        assertFailsWith<IllegalArgumentException> { IntervalFile.decode("""{"version":2,"sets":[]}""") }
        val bad = """{"version":1,"sets":[{"finishedAt":1,"answered":1,"rightFirstTry":2,"replays":0,"startLevel":1,"endLevel":1}]}"""
        assertEquals(emptyList<IntervalRecord>(), IntervalFile.decode(bad))
    }
}
