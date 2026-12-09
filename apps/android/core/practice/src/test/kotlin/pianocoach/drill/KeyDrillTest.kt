package pianocoach.drill

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** AN41: the keyboard geography levels and answering their prompts (docs/ux.md "Keyboard geography drill"). */
class KeyDrillTest {
    private fun labels(level: Int) = KeyLevels.newAt(level).map { it.label }

    @Test
    fun theLevelsNameKeysWithNoScore() {
        assertEquals(listOf("C4", "D4", "E4", "F4", "G4", "A4", "B4"), labels(1))
        assertTrue(KeyLevels.upTo(5).all { it.clef == null && it.name != null })

        val groups = KeyLevels.newAt(2).associate { it.label to it.pitches }
        assertEquals(8, groups.size)
        assertEquals(setOf(49, 51), groups["Two black keys · octave 3"])
        assertEquals(setOf(78, 80, 82), groups["Three black keys · octave 5"])
        assertTrue(KeyLevels.newAt(2).all { it.together })

        // C2–C6 naturals, without the middle octave already in level 1.
        assertEquals(29 - 7, labels(3).size)
        assertTrue("C2" in labels(3) && "C6" in labels(3) && "C4" !in labels(3))

        val black = KeyLevels.newAt(4)
        assertTrue(black.all { DrillLevels.isBlack(it.pitches.single()) && it.pitches.single() in 37..82 })
        assertTrue("C#3" in labels(4) && "Db3" in labels(4) && "A#5" in labels(4) && "Bb5" in labels(4))
        assertEquals(40, black.size)

        val every = KeyLevels.newAt(5).associateBy { it.label }
        assertEquals(17, every.size)
        assertEquals(setOf(36, 48, 60, 72, 84), every.getValue("Every C").pitches)
        assertEquals(setOf(42, 54, 66, 78), every.getValue("Every F#").pitches)
        assertEquals(every.getValue("Every A#").pitches, every.getValue("Every Bb").pitches)
        assertTrue(every.values.none { it.together })

        assertEquals(
            KeyLevels.upTo(5).size,
            KeyLevels
                .upTo(5)
                .map { it.id }
                .toSet()
                .size,
        )
        assertEquals("Every B♭", every.getValue("Every Bb").display)
        assertEquals("Two black keys · octave 2", KeyLevels.newAt(2).first().display)
        assertEquals("F♯3", DrillPrompt.display("F#3"))
    }

    @Test
    fun aSetDrawsOnlyFromTheKeyLevels() {
        val drill = NoteDrill(startLevel = 3, random = Random(4), setMs = Long.MAX_VALUE, bank = KeyLevels)
        repeat(50) {
            val allowed = KeyLevels.upTo(drill.level).map { it.id }.toSet()
            val p = drill.next(0)!!
            assertTrue(p.id in allowed)
            p.pitches.forEach { drill.onPlayed(it, 0) }
            p.pitches.forEach { drill.onReleased(it) }
        }
        // Right every time: it rose to the top.
        assertEquals(KeyLevels.MAX, drill.level)
        assertEquals(KeyLevels.MAX, NoteDrill(startLevel = 9, bank = KeyLevels).startLevel)
    }

    @Test
    fun everyKeyOfAnEveryPromptIsFoundInTurnAndAMissCountsOnce() {
        val every = KeyLevels.newAt(5).first { it.label == "Every F#" }
        val drill = NoteDrill(startLevel = 5, random = Random(1), setMs = Long.MAX_VALUE, bank = KeyLevels)
        var p = drill.next(0)!!
        while (p != every) {
            p.pitches.forEach { drill.onPlayed(it, 0) }
            p.pitches.forEach { drill.onReleased(it) }
            p = drill.next(0) ?: error("set over")
        }
        drill.shown(1_000)
        assertEquals(DrillAnswer.Partial, drill.onPlayed(42, 1_100))
        drill.onReleased(42)
        // Found already: neither right nor a miss again.
        assertEquals(DrillAnswer.Ignored, drill.onPlayed(42, 1_200))
        assertEquals(DrillAnswer.Wrong(43), drill.onPlayed(43, 1_300))
        assertEquals(DrillAnswer.Wrong(44), drill.onPlayed(44, 1_350))
        assertEquals(DrillAnswer.Partial, drill.onPlayed(78, 1_400))
        drill.onReleased(78)
        assertEquals(DrillAnswer.Partial, drill.onPlayed(54, 1_500))
        val right = drill.onPlayed(66, 1_900) as DrillAnswer.Right
        assertEquals(900, right.responseMs)
        assertFalse(right.firstTry)
        assertNull(drill.prompt)
        assertEquals(mapOf("Every F#" to 1), drill.record(2_000).misses)
    }

    @Test
    fun aBlackKeyGroupGoesDownTogether() {
        val group = KeyLevels.newAt(2).first { it.label == "Two black keys · octave 4" }
        val drill = NoteDrill(startLevel = 2, random = Random(3), setMs = Long.MAX_VALUE, bank = KeyLevels)
        var p = drill.next(0)!!
        while (p != group) {
            p.pitches.forEach { drill.onPlayed(it, 0) }
            p.pitches.forEach { drill.onReleased(it) }
            p = drill.next(0) ?: error("set over")
        }
        assertEquals(DrillAnswer.Partial, drill.onPlayed(61, 0))
        drill.onReleased(61)
        assertEquals(DrillAnswer.Partial, drill.onPlayed(63, 0))
        assertTrue(drill.onPlayed(61, 10) is DrillAnswer.Right)
    }
}
