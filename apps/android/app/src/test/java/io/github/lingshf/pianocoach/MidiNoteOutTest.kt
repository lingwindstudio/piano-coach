package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.playback.MidiNoteOut
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MidiNoteOutTest {
    private fun sent(
        ump: Boolean,
        play: MidiNoteOut.() -> Unit,
    ): List<List<Int>> {
        val out = mutableListOf<List<Int>>()
        MidiNoteOut(ump) { b -> out += b.map { it.toInt() and 0xFF } }.play()
        return out
    }

    @Test
    fun allNotesOffReleasesWhatIsStillSoundingThenSendsSustainOffThenCc123() {
        val bytes =
            sent(false) {
                noteOn(60, 80)
                noteOn(64, 0)
                noteOff(60)
                noteOn(67, 90)
                allNotesOff()
            }
        assertEquals(
            listOf(
                listOf(0x90, 60, 80),
                listOf(0x90, 64, 1),
                listOf(0x80, 60, 0),
                listOf(0x90, 67, 90),
                listOf(0x80, 64, 0),
                listOf(0x80, 67, 0),
                listOf(0xB0, 64, 0),
                listOf(0xB0, 123, 0),
            ),
            bytes,
        )
    }

    @Test
    fun theScorePedalIsCc64AndIsReleasedBeforeCc123() {
        val bytes =
            sent(false) {
                sustain(true)
                noteOn(60, 70)
                noteOff(60)
                sustain(false)
                sustain(true)
                noteOn(62, 70)
                allNotesOff()
                // Released already: Sustain Off and CC123 again (R7.2).
                allNotesOff()
            }
        assertEquals(
            listOf(
                listOf(0xB0, 64, 127),
                listOf(0x90, 60, 70),
                listOf(0x80, 60, 0),
                listOf(0xB0, 64, 0),
                listOf(0xB0, 64, 127),
                listOf(0x90, 62, 70),
                listOf(0x80, 62, 0),
                listOf(0xB0, 64, 0),
                listOf(0xB0, 123, 0),
                listOf(0xB0, 64, 0),
                listOf(0xB0, 123, 0),
            ),
            bytes,
        )
    }

    @Test
    fun aPedalWhoseReleaseFailedIsStuckUntilItIsReleased() {
        var broken = true
        val out = MidiNoteOut { b -> if (broken && b[1].toInt() == 64 && b[2].toInt() == 0) throw java.io.IOException("port closed") }
        out.sustain(true)
        out.allNotesOff()
        assertEquals(false, out.released)
        assertTrue(out.stuck)
        broken = false
        out.allNotesOff()
        assertEquals(true, out.released)
        assertFalse(out.stuck)
    }

    @Test
    fun umpConnectionsGetMidi1ChannelVoicePackets() {
        assertEquals(
            listOf(
                listOf(0x20, 0x90, 60, 80),
                listOf(0x20, 0x80, 60, 0),
                listOf(0x20, 0xB0, 64, 0),
                listOf(0x20, 0xB0, 123, 0),
            ),
            sent(true) {
                noteOn(60, 80)
                allNotesOff()
            },
        )
    }

    @Test
    fun aFailedReleaseStillTriesEveryNoteAndCc123AndIsReported() {
        val bytes = mutableListOf<List<Int>>()
        val out =
            MidiNoteOut { b ->
                val m = b.map { it.toInt() and 0xFF }
                bytes += m
                if (m == listOf(0x80, 60, 0)) throw java.io.IOException("port closed")
            }
        out.noteOn(60, 80)
        out.noteOn(64, 80)
        assertNull(out.failure.value)
        out.allNotesOff()
        assertEquals(
            listOf(listOf(0x80, 60, 0), listOf(0x80, 64, 0), listOf(0xB0, 64, 0), listOf(0xB0, 123, 0)),
            bytes.drop(2),
        )
        assertEquals("a note release did not reach the piano (port closed)", out.failure.value)
        assertEquals("a port that failed is not trusted again", out.failure.value, out.start())

        // CC123 got through, so only Sustain Off and CC123 are sent again.
        bytes.clear()
        out.allNotesOff()
        assertEquals(listOf(listOf(0xB0, 64, 0), listOf(0xB0, 123, 0)), bytes)
    }

    @Test
    fun notesWhoseReleaseFailedAreReleasedAgainNextTime() {
        var broken = true
        val bytes = mutableListOf<List<Int>>()
        val out =
            MidiNoteOut { b ->
                if (broken) throw java.io.IOException("port closed")
                bytes += b.map { it.toInt() and 0xFF }
            }
        out.noteOn(60, 80)
        assertEquals("a note did not reach the piano (port closed)", out.failure.value)
        out.allNotesOff()
        assertEquals("all notes off did not reach the piano (port closed)", out.failure.value)
        assertEquals(false, out.released)
        assertTrue(out.stuck)
        broken = false
        out.allNotesOff()
        assertEquals(true, out.released)
        assertFalse(out.stuck)
        assertEquals(listOf(listOf(0x80, 60, 0), listOf(0xB0, 64, 0), listOf(0xB0, 123, 0)), bytes)
    }
}
