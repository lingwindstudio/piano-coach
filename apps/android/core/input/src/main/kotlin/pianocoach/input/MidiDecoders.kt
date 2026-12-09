package pianocoach.input

/** A key event from any input source (R2). Only [Played] is graded by Practice. */
sealed interface KeyEvent {
    val pitch: Int
    val timeMs: Long

    /** Note-on with velocity > 0. */
    data class Played(override val pitch: Int, val velocity: Int, override val timeMs: Long) : KeyEvent

    /** Note-off or velocity-0 note-on: only ends a note. */
    data class Released(override val pitch: Int, override val timeMs: Long) : KeyEvent

    /** The sustain pedal (CC64) moved to [value] 0–127; never graded, only recorded in takes (P17). Its [pitch] is -1. */
    data class Pedal(val value: Int, override val timeMs: Long) : KeyEvent {
        override val pitch: Int get() = -1
    }
}

/**
 * Turns a MIDI 1.0 byte stream into [KeyEvent]s (R2.1). Handles running status, ignores
 * channels, system real-time bytes and SysEx. One instance per connected port, since
 * running status spans packets.
 */
class Midi1Decoder {
    private var status = 0
    private val data = IntArray(2)
    private var count = 0
    private var inSysex = false

    fun decode(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size - offset, timeMs: Long): List<KeyEvent> {
        val out = ArrayList<KeyEvent>(2)
        for (i in offset until offset + length) {
            val b = bytes[i].toInt() and 0xFF
            when {
                b >= 0xF8 -> Unit // real-time, may appear anywhere
                b == 0xF0 -> {
                    inSysex = true
                    status = 0
                }
                b == 0xF7 -> inSysex = false
                b >= 0xF0 -> {
                    status = 0
                    inSysex = false
                } // system common cancels running status
                b >= 0x80 -> {
                    status = b
                    count = 0
                    inSysex = false
                }
                inSysex || status == 0 -> Unit
                else -> {
                    data[count++] = b
                    if (count == dataLength(status)) {
                        count = 0
                        when (status and 0xF0) {
                            0x90 -> out += if (data[1] > 0) KeyEvent.Played(data[0], data[1], timeMs) else KeyEvent.Released(data[0], timeMs)
                            0x80 -> out += KeyEvent.Released(data[0], timeMs)
                            0xB0 -> if (data[0] == SUSTAIN) out += KeyEvent.Pedal(data[1], timeMs)
                        }
                    }
                }
            }
        }
        return out
    }

    private fun dataLength(status: Int) =
        when (status and 0xF0) {
            0xC0, 0xD0 -> 1
            else -> 2
        }
}

/** Decodes Universal MIDI Packets (MIDI 2.0 transport, Android 13+) into [KeyEvent]s (R2.1). */
object UmpDecoder {
    /** [words] are 32-bit UMP words in host order. */
    fun decode(words: IntArray, timeMs: Long): List<KeyEvent> {
        val out = ArrayList<KeyEvent>()
        var i = 0
        while (i < words.size) {
            val w0 = words[i]
            val mt = (w0 ushr 28) and 0xF
            val size =
                when (mt) {
                    0x0, 0x1, 0x2, 0x6, 0x7 -> 1
                    0x3, 0x4, 0x8, 0x9, 0xA -> 2
                    0xB, 0xC -> 3
                    else -> 4
                }
            val opcode = (w0 ushr 20) and 0xF
            val note = (w0 ushr 8) and 0x7F
            when (mt) {
                0x2 -> {
                    val velocity = w0 and 0x7F
                    when (opcode) {
                        0x9 -> out += if (velocity > 0) KeyEvent.Played(note, velocity, timeMs) else KeyEvent.Released(note, timeMs)
                        0x8 -> out += KeyEvent.Released(note, timeMs)
                        0xB -> if (note == SUSTAIN) out += KeyEvent.Pedal(velocity, timeMs)
                    }
                }
                0x4 ->
                    if (i + 1 < words.size) {
                        val velocity16 = (words[i + 1] ushr 16) and 0xFFFF
                        when (opcode) {
                            0x9 -> out += if (velocity16 > 0) KeyEvent.Played(note, maxOf(1, velocity16 ushr 9), timeMs) else KeyEvent.Released(note, timeMs)
                            0x8 -> out += KeyEvent.Released(note, timeMs)
                            // MIDI 2.0 control change: a 32-bit value, scaled to 0-127.
                            0xB -> if (note == SUSTAIN) out += KeyEvent.Pedal(words[i + 1] ushr 25, timeMs)
                        }
                    }
            }
            i += size
        }
        return out
    }

    fun fromBytes(bytes: ByteArray, offset: Int, length: Int): IntArray {
        val n = length / 4
        return IntArray(n) { k ->
            val p = offset + k * 4
            ((bytes[p].toInt() and 0xFF) shl 24) or ((bytes[p + 1].toInt() and 0xFF) shl 16) or
                ((bytes[p + 2].toInt() and 0xFF) shl 8) or (bytes[p + 3].toInt() and 0xFF)
        }
    }
}

/** The sustain pedal's control number (CC64). */
private const val SUSTAIN = 64
