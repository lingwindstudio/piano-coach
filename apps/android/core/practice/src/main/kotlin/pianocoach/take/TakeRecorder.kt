package pianocoach.take

/**
 * Turns what is played during a practice session into one take per pass (P17). Pure and not thread-safe; the app
 * feeds it on its practice dispatcher with one monotonic clock.
 *
 * A pass's take starts at its first note or cursor move ([cursor]); the pedal, if already down, is put down at its
 * start. [endPass] closes the pass but its take still gets the releases of the keys and pedal held at that moment,
 * until they are all up, the next note is played or the session ends ([close]); whatever is still held then is
 * released at that time. A pass with no note is no take. [onTake] gets the [endPass] tag and the take's events.
 */
class TakeRecorder<T>(private val onTake: (T, List<TakeEvent>) -> Unit) {
    private class Open(val origin: Long) {
        val events = ArrayList<TakeEvent>()

        /** Held activations per pitch: the same key can be down twice when it comes from two MIDI channels. */
        val down = HashMap<Int, Int>()
        var notes = 0
        var pedal = 0

        fun add(
            t: Long,
            kind: TakeEventKind,
            value: Int,
            velocity: Int = 0,
        ) {
            val time = maxOf(t - origin, events.lastOrNull()?.timeMs ?: 0L)
            events += TakeEvent(time, kind, value, velocity)
        }

        fun pedal(
            t: Long,
            value: Int,
        ) {
            if (value == pedal) return
            pedal = value
            add(t, TakeEventKind.PEDAL, value)
        }

        fun release(
            t: Long,
            pitch: Int,
        ): Boolean {
            val n = down[pitch] ?: return false
            if (n == 1) down.remove(pitch) else down[pitch] = n - 1
            add(t, TakeEventKind.OFF, pitch)
            return true
        }
    }

    private var current: Open? = null
    private var ended: Pair<T, Open>? = null
    private var pedal = 0

    /** A key went down ([velocity] > 0). */
    fun noteOn(
        timeMs: Long,
        pitch: Int,
        velocity: Int,
    ) {
        sealEnded(timeMs)
        val take = current ?: begin(timeMs)
        take.add(timeMs, TakeEventKind.ON, pitch, velocity.coerceIn(1, 127))
        take.down.merge(pitch, 1, Int::plus)
        take.notes++
    }

    fun noteOff(
        timeMs: Long,
        pitch: Int,
    ) {
        ended?.second?.let {
            if (it.release(timeMs, pitch)) {
                sealIfReleased()
                return
            }
        }
        current?.release(timeMs, pitch)
    }

    /** The sustain pedal (CC64) changed to [value]. */
    fun pedal(
        timeMs: Long,
        value: Int,
    ) {
        pedal = value.coerceIn(0, 127)
        current?.pedal(timeMs, pedal)
        ended?.second?.let {
            it.pedal(timeMs, pedal)
            sealIfReleased()
        }
    }

    /** The cursor moved on to the event with [index]. */
    fun cursor(
        timeMs: Long,
        index: Int,
    ) {
        (current ?: begin(timeMs)).add(timeMs, TakeEventKind.CURSOR, index)
    }

    /** The pass ended; its take is handed to [onTake] with [tag] once its held keys and pedal are up. */
    fun endPass(
        timeMs: Long,
        tag: T,
    ) {
        sealEnded(timeMs)
        val take = current ?: return
        current = null
        if (take.notes == 0) return
        ended = tag to take
        sealIfReleased()
    }

    /** The session ended or was left: the ended pass's take is finished now and an unfinished pass is dropped. */
    fun close(timeMs: Long) {
        sealEnded(timeMs)
        current = null
    }

    private fun begin(timeMs: Long) =
        Open(timeMs).also {
            current = it
            it.pedal(timeMs, pedal)
        }

    private fun sealIfReleased() {
        val (_, take) = ended ?: return
        if (take.down.isEmpty() && take.pedal == 0) sealEnded(0)
    }

    private fun sealEnded(timeMs: Long) {
        val (tag, take) = ended ?: return
        ended = null
        take.down.keys
            .sorted()
            .forEach { pitch -> repeat(take.down.getValue(pitch)) { take.add(timeMs, TakeEventKind.OFF, pitch) } }
        take.down.clear()
        take.pedal(timeMs, 0)
        onTake(tag, take.events.toList())
    }
}
