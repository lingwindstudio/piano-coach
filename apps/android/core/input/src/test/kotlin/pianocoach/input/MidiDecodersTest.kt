package pianocoach.input

import org.junit.Assert.assertEquals
import org.junit.Test

class MidiDecodersTest {
    @Test
    fun runningStatusRealtimeAndSysexAreHandled() {
        val d = Midi1Decoder()
        val bytes =
            byteArrayOf(
                0xF0.toByte(),
                0x41,
                0x10,
                0xF7.toByte(), // SysEx (Roland) skipped
                0x91.toByte(),
                60,
                100,
                0xF8.toByte(),
                64,
                90, // running status with clock in between
                62,
                0, // running-status velocity 0 = release
                0x80.toByte(),
                60,
                40,
            )
        assertEquals(
            listOf(
                KeyEvent.Played(60, 100, 5),
                KeyEvent.Played(64, 90, 5),
                KeyEvent.Released(62, 5),
                KeyEvent.Released(60, 5),
            ),
            d.decode(bytes, timeMs = 5),
        )
    }

    @Test
    fun runningStatusSpansPackets() {
        val d = Midi1Decoder()
        d.decode(byteArrayOf(0x90.toByte(), 60), timeMs = 0)
        assertEquals(listOf(KeyEvent.Played(60, 70, 1)), d.decode(byteArrayOf(70), timeMs = 1))
    }

    @Test
    fun umpMidi1AndMidi2NoteMessages() {
        val words =
            intArrayOf(
                0x20903C64, // MT2 note-on C4 vel 100
                0x40904000,
                0xFFFF0000.toInt(), // MT4 note-on E4 vel max
                0x40904000,
                0x00000000, // MT4 note-on vel 0 = release
                0x10F80000, // system real-time, ignored
                0x20803C00, // MT2 note-off
            )
        assertEquals(
            listOf(
                KeyEvent.Played(60, 100, 0),
                KeyEvent.Played(64, 127, 0),
                KeyEvent.Released(64, 0),
                KeyEvent.Released(60, 0),
            ),
            UmpDecoder.decode(words, 0),
        )
    }

    @Test
    fun sustainPedalIsDecodedAndOtherControllersAreNot() {
        val bytes = byteArrayOf(0xB0.toByte(), 64, 127, 7, 100, 64, 0, 0xB3.toByte(), 1, 20)
        assertEquals(listOf(KeyEvent.Pedal(127, 2), KeyEvent.Pedal(0, 2)), Midi1Decoder().decode(bytes, timeMs = 2))
        val words =
            intArrayOf(
                0x20B04050, // MT2 CC64 value 80
                0x40B04000,
                0x80000000.toInt(), // MT4 CC64 half way
                0x20B00740, // MT2 CC7, ignored
            )
        assertEquals(listOf(KeyEvent.Pedal(80, 0), KeyEvent.Pedal(64, 0)), UmpDecoder.decode(words, 0))
    }
}
