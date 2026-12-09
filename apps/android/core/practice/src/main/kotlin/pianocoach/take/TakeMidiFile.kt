package pianocoach.take

import java.io.ByteArrayOutputStream

/**
 * A take as a Standard MIDI File (ux.md "Record and compare"): format 0, one track, 1000 ticks per quarter at 60 bpm,
 * so one tick is one millisecond; notes and the sustain pedal on channel 1 as recorded, without shortened gaps.
 */
object TakeMidiFile {
    const val TICKS_PER_QUARTER = 1000
    private const val MICROSECONDS_PER_QUARTER = 1_000_000

    fun write(take: Take): ByteArray {
        val track = ByteArrayOutputStream()
        track.varLength(0)
        track.bytes(0xFF, 0x51, 0x03)
        track.bytes(MICROSECONDS_PER_QUARTER shr 16 and 0xFF, MICROSECONDS_PER_QUARTER shr 8 and 0xFF, MICROSECONDS_PER_QUARTER and 0xFF)
        var last = 0L
        for (e in take.events) {
            val message =
                when (e.kind) {
                    TakeEventKind.ON -> intArrayOf(0x90, e.value, e.velocity.coerceIn(1, 127))
                    TakeEventKind.OFF -> intArrayOf(0x80, e.value, 0x40)
                    TakeEventKind.PEDAL -> intArrayOf(0xB0, 64, e.value.coerceIn(0, 127))
                    TakeEventKind.CURSOR -> continue
                }
            track.varLength(e.timeMs - last)
            last = e.timeMs
            track.bytes(*message)
        }
        track.varLength(0)
        track.bytes(0xFF, 0x2F, 0x00)

        val out = ByteArrayOutputStream()
        out.write("MThd".toByteArray(Charsets.US_ASCII))
        out.int32(6)
        out.bytes(0, 0, 0, 1, TICKS_PER_QUARTER shr 8, TICKS_PER_QUARTER and 0xFF)
        out.write("MTrk".toByteArray(Charsets.US_ASCII))
        out.int32(track.size())
        track.writeTo(out)
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.bytes(vararg b: Int) = b.forEach { write(it) }

    private fun ByteArrayOutputStream.int32(v: Int) = bytes(v ushr 24 and 0xFF, v shr 16 and 0xFF, v shr 8 and 0xFF, v and 0xFF)

    private fun ByteArrayOutputStream.varLength(value: Long) {
        require(value in 0..0x0FFFFFFF) { "Delta time out of range" }
        var shift = 21
        while (shift > 0 && value shr shift == 0L) shift -= 7
        while (shift > 0) {
            write((value shr shift and 0x7F or 0x80).toInt())
            shift -= 7
        }
        write((value and 0x7F).toInt())
    }
}
