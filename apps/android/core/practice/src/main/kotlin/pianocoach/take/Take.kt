package pianocoach.take

import pianocoach.practice.Section
import pianocoach.score.HandSelection

enum class TakeEventKind(val wire: String) {
    ON("on"),
    OFF("off"),

    /** Sustain pedal (CC64) value 0–127. */
    PEDAL("pedal"),

    /** The score cursor moved on to the expected event with this index in the pass's section. */
    CURSOR("cursor"),
    ;

    companion object {
        fun of(wire: String) = entries.first { it.wire == wire }
    }
}

/** [value] is the pitch (ON, OFF), the pedal value or the cursor's event index; [velocity] is set for ON only. */
data class TakeEvent(
    val timeMs: Long,
    val kind: TakeEventKind,
    val value: Int,
    val velocity: Int = 0,
)

/**
 * One pass as played (P17, ux.md "Record and compare"). [events] are in time order, timed from the first note or cursor
 * move of the pass, with every ON closed by an OFF and the pedal up at the end. [tempoPercent] is null for wait mode.
 */
data class Take(
    val id: String,
    val scoreId: String,
    val recordedAtMs: Long,
    val hands: HandSelection,
    val section: Section?,
    val tempoPercent: Int?,
    val accuracyPercent: Int,
    val kept: Boolean,
    val events: List<TakeEvent>,
    /** Recorded as a performance (ux.md "Performance"). */
    val performance: Boolean = false,
) {
    val lengthMs: Long get() = events.lastOrNull()?.timeMs ?: 0L
    val waitMode: Boolean get() = tempoPercent == null
}

object Takes {
    /** Unkept takes kept per profile and piece, newest first. */
    const val RECENT = 10

    /** At most this many takes per piece can be kept with Keep. */
    const val MAX_KEPT = 20

    /** A wait-mode silence longer than this with no key down plays as [GAP_PLAYED_MS]. */
    const val GAP_MS = 3_000L
    const val GAP_PLAYED_MS = 1_000L

    /** [takes] trimmed to the kept ones (at most [MAX_KEPT], newest) plus the [RECENT] newest others, newest first. */
    fun retain(takes: List<Take>): List<Take> {
        val newest = takes.sortedByDescending { it.recordedAtMs }
        val kept =
            newest
                .filter { it.kept }
                .take(MAX_KEPT)
                .map { it.id }
                .toSet()
        val recent =
            newest
                .filter { !it.kept }
                .take(RECENT)
                .map { it.id }
                .toSet()
        return newest.filter { it.id in kept || it.id in recent }
    }

    fun canKeep(takes: List<Take>) = takes.count { it.kept } < MAX_KEPT

    /** [take] marked as a performance, kept automatically while the piece's other [takes] leave room (ux.md "Performance"). */
    fun asPerformance(
        take: Take,
        takes: List<Take>,
    ) = take.copy(performance = true, kept = canKeep(takes.filter { it.id != take.id }))

    /**
     * [take]'s events as played back. In a wait-mode take each silence with no key down, from a release to the next
     * note, that is longer than [GAP_MS] plays as [GAP_PLAYED_MS]; events inside it keep their offset from its start,
     * at most [GAP_PLAYED_MS]. Tempo-mode takes play as recorded.
     */
    fun playbackEvents(take: Take): List<TakeEvent> {
        val events = take.events
        if (!take.waitMode) return events
        val out = ArrayList<TakeEvent>(events.size)
        var shift = 0L
        var down = 0
        // A silence being shortened: it starts at [silentFrom] and the next note is at [silentTo].
        var silentFrom = 0L
        var silentTo: Long? = null
        for ((i, e) in events.withIndex()) {
            val to = silentTo
            val time =
                when {
                    to == null -> e.timeMs - shift
                    e.timeMs < to -> silentFrom - shift + minOf(e.timeMs - silentFrom, GAP_PLAYED_MS)
                    else -> {
                        shift += to - silentFrom - GAP_PLAYED_MS
                        silentTo = null
                        e.timeMs - shift
                    }
                }
            out += e.copy(timeMs = time)
            when (e.kind) {
                TakeEventKind.ON -> down++
                TakeEventKind.OFF ->
                    if (--down == 0) {
                        val next = (i + 1 until events.size).firstOrNull { events[it].kind == TakeEventKind.ON }
                        val nextOn = next?.let { events[it].timeMs }
                        if (nextOn != null && nextOn - e.timeMs > GAP_MS) {
                            silentFrom = e.timeMs
                            silentTo = nextOn
                        }
                    }
                else -> {}
            }
        }
        return out
    }
}
