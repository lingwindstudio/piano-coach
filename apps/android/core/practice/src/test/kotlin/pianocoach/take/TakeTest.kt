package pianocoach.take

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import pianocoach.take.TakeEventKind.CURSOR
import pianocoach.take.TakeEventKind.OFF
import pianocoach.take.TakeEventKind.ON
import pianocoach.take.TakeEventKind.PEDAL

/** AN42: capturing passes as takes, keeping them, playing them back and exporting them (docs/ux.md "Record and compare"). */
class TakeTest {
    private val takes = mutableListOf<Pair<String, List<TakeEvent>>>()
    private val recorder = TakeRecorder<String> { tag, events -> takes += tag to events }

    private fun take(
        events: List<TakeEvent>,
        tempoPercent: Int? = null,
        at: Long = 0,
        kept: Boolean = false,
        id: String = "t$at",
    ) = Take(id, "piece", at, HandSelection.BOTH, Section(1, 4), tempoPercent, 90, kept, events)

    @Test
    fun aPassIsRecordedFromItsFirstNoteWithVelocitiesPedalAndCursor() {
        recorder.pedal(900, 127)
        recorder.noteOn(1_000, 60, 80)
        recorder.cursor(1_000, 1)
        recorder.noteOff(1_300, 60)
        recorder.noteOn(1_400, 64, 0)
        recorder.pedal(1_500, 0)
        recorder.noteOff(1_600, 64)
        recorder.endPass(1_600, "pass 1")

        assertEquals(
            listOf(
                "pass 1" to
                    listOf(
                        TakeEvent(0, PEDAL, 127),
                        TakeEvent(0, ON, 60, 80),
                        TakeEvent(0, CURSOR, 1),
                        TakeEvent(300, OFF, 60),
                        TakeEvent(400, ON, 64, 1),
                        TakeEvent(500, PEDAL, 0),
                        TakeEvent(600, OFF, 64),
                    ),
            ),
            takes,
        )
    }

    @Test
    fun keysAndPedalHeldAtTheEndOfAPassAreReleasedInItsTake() {
        recorder.pedal(0, 100)
        recorder.noteOn(0, 60, 70)
        recorder.noteOn(0, 64, 70)
        recorder.endPass(500, "1")
        assertTrue("still held", takes.isEmpty())

        recorder.noteOff(800, 60)
        recorder.noteOn(1_000, 67, 90) // the next pass's first note: what is still held ends now
        recorder.noteOff(1_100, 64) // was held over from pass 1: not in pass 2's take
        recorder.noteOff(1_200, 67)
        recorder.pedal(1_300, 0)
        recorder.endPass(1_300, "2")

        assertEquals(
            listOf(
                TakeEvent(0, PEDAL, 100),
                TakeEvent(0, ON, 60, 70),
                TakeEvent(0, ON, 64, 70),
                TakeEvent(800, OFF, 60),
                TakeEvent(1_000, OFF, 64),
                TakeEvent(1_000, PEDAL, 0),
            ),
            takes[0].second,
        )
        assertEquals(
            listOf(TakeEvent(0, PEDAL, 100), TakeEvent(0, ON, 67, 90), TakeEvent(200, OFF, 67), TakeEvent(300, PEDAL, 0)),
            takes[1].second,
        )
        assertEquals(listOf("1", "2"), takes.map { it.first })
    }

    @Test
    fun aPassWithNoNoteIsNoTakeAndLeavingDropsAnUnfinishedPass() {
        recorder.cursor(0, 1) // tempo mode: the cursor moves on its own
        recorder.cursor(500, 2)
        recorder.endPass(1_000, "silent")
        assertTrue(takes.isEmpty())

        recorder.noteOn(2_000, 60, 64)
        recorder.endPass(2_100, "held")
        recorder.noteOn(2_500, 62, 64) // an unfinished pass
        recorder.close(3_000)
        assertEquals(listOf("held" to listOf(TakeEvent(0, ON, 60, 64), TakeEvent(500, OFF, 60))), takes)

        recorder.noteOff(3_100, 62)
        recorder.endPass(3_200, "after close")
        assertEquals(1, takes.size)
    }

    @Test
    fun theTenLatestAndUpToTwentyKeptTakesAreKept() {
        val all = (1..50).map { take(emptyList(), at = it.toLong(), kept = it % 2 == 0) }
        val kept = Takes.retain(all)

        assertEquals((50 downTo 12 step 2).map { it.toLong() }, kept.filter { it.kept }.map { it.recordedAtMs })
        assertEquals((49 downTo 31 step 2).map { it.toLong() }, kept.filter { !it.kept }.map { it.recordedAtMs })
        assertEquals(kept.sortedByDescending { it.recordedAtMs }, kept)
        assertFalse(Takes.canKeep(kept))
        assertTrue(Takes.canKeep(kept.drop(1)))
    }

    @Test
    fun aLongWaitModeSilencePlaysAsOneSecond() {
        val events =
            listOf(
                TakeEvent(0, ON, 60, 80),
                TakeEvent(500, OFF, 60),
                TakeEvent(2_000, PEDAL, 127), // inside the silence: 1.5 s in, at most 1 s
                TakeEvent(5_500, ON, 62, 80), // 5 s silence → 1 s
                TakeEvent(5_500, CURSOR, 1),
                TakeEvent(5_700, OFF, 62),
                TakeEvent(8_000, ON, 64, 80), // 2.3 s: kept
                TakeEvent(9_000, ON, 65, 80),
                TakeEvent(9_100, OFF, 64),
                TakeEvent(14_000, OFF, 65), // a key held for 5 s is no silence
                TakeEvent(14_000, PEDAL, 0),
            )
        assertEquals(
            listOf(0L, 500, 1_500, 1_500, 1_500, 1_700, 4_000, 5_000, 5_100, 10_000, 10_000),
            Takes.playbackEvents(take(events)).map { it.timeMs },
        )
        assertEquals(events, Takes.playbackEvents(take(events, tempoPercent = 80)))
    }

    @Test
    fun aTakeIsExportedAsAMidiFileWithOneTickPerMillisecond() {
        val events =
            listOf(
                TakeEvent(0, ON, 60, 80),
                TakeEvent(0, CURSOR, 0),
                TakeEvent(200, PEDAL, 127),
                TakeEvent(1_000, OFF, 60),
                TakeEvent(20_000, PEDAL, 0),
            )
        val track =
            intArrayOf(
                0x00,
                0xFF,
                0x51,
                0x03,
                0x0F,
                0x42,
                0x40,
                0x00,
                0x90,
                60,
                80,
                0x81,
                0x48,
                0xB0,
                64,
                127,
                0x86,
                0x20,
                0x80,
                60,
                0x40,
                0x81,
                0x94,
                0x38,
                0xB0,
                64,
                0,
                0x00,
                0xFF,
                0x2F,
                0x00,
            )
        val expected =
            "MThd".toByteArray() + bytes(0, 0, 0, 6, 0, 0, 0, 1, 0x03, 0xE8) +
                "MTrk".toByteArray() + bytes(0, 0, 0, track.size) + bytes(*track)

        assertArrayEquals(expected, TakeMidiFile.write(take(events)))
    }

    @Test
    fun takesAreSavedAndReadBack() {
        val a = take(listOf(TakeEvent(0, PEDAL, 64), TakeEvent(0, ON, 61, 99), TakeEvent(10, CURSOR, 3), TakeEvent(40, OFF, 61)), at = 5)
        val b =
            take(
                listOf(TakeEvent(0, ON, 60, 1), TakeEvent(9, OFF, 60)),
                tempoPercent = 80,
                at = 9,
                kept = true,
            ).copy(section = null, hands = HandSelection.LEFT)

        val text = TakeFile.encode(listOf(a, b))
        assertEquals(listOf(b, a), TakeFile.decode(text))

        val broken = text.replace("\"accuracy\":90", "\"accuracy\":900")
        assertEquals(emptyList<Take>(), TakeFile.decode(broken))
        assertThrows(IllegalArgumentException::class.java) { TakeFile.decode(text.replace("\"version\":1", "\"version\":2")) }
        assertThrows(IllegalArgumentException::class.java) { TakeFile.decode("not json") }
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
}
