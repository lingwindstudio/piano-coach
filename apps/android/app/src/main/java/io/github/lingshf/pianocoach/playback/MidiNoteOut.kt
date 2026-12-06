package io.github.lingshf.pianocoach.playback

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Plays on a connected piano over MIDI out (AN14): MIDI 1.0 note messages on channel 1, as raw
 * bytes or, for a MIDI 2.0 connection, as UMP MIDI 1.0 channel voice packets, and the score's
 * sustain pedal as CC64 (AN36). It never makes a local sound. [allNotesOff] tries to release every
 * note it started, then sends CC64 0 (Sustain Off: a held pedal keeps notes sounding through All
 * Notes Off) and then CC123 (All Notes Off), per R7.2, even when some of those sends fail. A [send]
 * that throws never escapes; it is reported in [failure] instead. Thread-safe.
 */
class MidiNoteOut(private val ump: Boolean = false, private val send: (ByteArray) -> Unit) : Synth {
    private val sounding = LinkedHashSet<Int>()
    private var pedalled = false
    private val _failure = MutableStateFlow<String?>(null)

    /**
     * Why the last failed send did not reach the piano, or null while every send did. Once set it
     * stays set: the port is not trusted again (the user reconnects the piano).
     */
    val failure: StateFlow<String?> = _failure.asStateFlow()

    /**
     * Whether the last [allNotesOff] got CC123 through (everything it started is silent), or null
     * before the first one.
     */
    @Volatile var released: Boolean? = null
        private set

    /** Notes it started may still sound: their release and CC123 did not reach the piano. */
    val stuck: Boolean get() = synchronized(this) { sounding.isNotEmpty() || pedalled }

    override fun start(): String? = _failure.value

    override fun stop() = allNotesOff()

    override fun noteOn(
        pitch: Int,
        velocity: Int,
    ) = synchronized(this) {
        // Tracked even when the send fails: it may have sounded, so it is released later.
        sounding += pitch
        message(NOTE_ON, pitch, velocity.coerceIn(1, 127), "a note")
        Unit
    }

    override fun noteOff(pitch: Int) =
        synchronized(this) {
            if (message(NOTE_OFF, pitch, 0, "a note release")) sounding -= pitch
        }

    override fun sustain(down: Boolean) =
        synchronized(this) {
            // Tracked even when the send fails: the pedal may be down, so it is released later.
            if (down) pedalled = true
            if (message(CONTROL_CHANGE, SUSTAIN, if (down) 127 else 0, "the pedal") && !down) pedalled = false
        }

    override fun allNotesOff() =
        synchronized(this) {
            sounding.toList().forEach { if (message(NOTE_OFF, it, 0, "a note release")) sounding -= it }
            // R7.2: Sustain Off before All Notes Off on the channel, whether or not this pedalled.
            if (message(CONTROL_CHANGE, SUSTAIN, 0, "the pedal release")) pedalled = false
            val ok = message(CONTROL_CHANGE, ALL_NOTES_OFF, 0, "all notes off")
            if (ok) sounding.clear()
            released = ok && !pedalled
        }

    /** Sends one message; false (and [failure] set) when it did not reach the piano. */
    private fun message(
        status: Int,
        data1: Int,
        data2: Int,
        what: String,
    ): Boolean {
        val bytes =
            if (ump) {
                // UMP message type 2 (MIDI 1.0 channel voice), group 0, big-endian word.
                byteArrayOf(0x20, status.toByte(), data1.toByte(), data2.toByte())
            } else {
                byteArrayOf(status.toByte(), data1.toByte(), data2.toByte())
            }
        return try {
            send(bytes)
            true
        } catch (e: Exception) {
            _failure.value = "$what did not reach the piano (${e.message ?: e::class.java.simpleName})"
            false
        }
    }

    companion object {
        const val NOTE_ON = 0x90
        const val NOTE_OFF = 0x80
        const val CONTROL_CHANGE = 0xB0
        const val ALL_NOTES_OFF = 123
        const val SUSTAIN = 64
    }
}
