package pianocoach.drill

import kotlin.random.Random

/** What a played key did to the open prompt. */
sealed interface DrillAnswer {
    /** No prompt is open, or the set is over. */
    data object Ignored : DrillAnswer

    /** A note of the chord; the rest are still to come. */
    data object Partial : DrillAnswer

    /** A key that is not in the prompt; the prompt stays open. */
    data class Wrong(
        val played: Int,
    ) : DrillAnswer

    /** The prompt is answered; [levelChange] is +1, −1 or 0. */
    data class Right(
        val prompt: DrillPrompt,
        val responseMs: Long,
        val firstTry: Boolean,
        val levelChange: Int,
    ) : DrillAnswer
}

/**
 * One one-minute note reading set (docs/ux.md "Note reading drill"): chooses prompts, grades the
 * keys played and adapts the level. Pure and deterministic for a given [random]; times are the
 * caller's clock in ms. [weakNotes] are earlier misses per [DrillPrompt.label], so they come back more.
 */
class NoteDrill(
    startLevel: Int = 1,
    private val random: Random = Random.Default,
    private val weakNotes: Map<String, Int> = emptyMap(),
    val setMs: Long = SET_MS,
    private val bank: DrillBank = DrillLevels,
) {
    val startLevel = startLevel.coerceIn(1, bank.max)

    var level = this.startLevel
        private set

    /** The prompt on screen; null before the first, between answers and after the set. */
    var prompt: DrillPrompt? = null
        private set

    private var startedAtMs: Long? = null
    private var clockFromShown = false
    private var shownAtMs = 0L
    private var shown = 0
    private var previous: String? = null
    private var missedThis = false
    private val down = mutableSetOf<Int>()

    /** Keys of the open prompt found so far, held or not: an "Every" prompt is found one key at a time. */
    private val found = mutableSetOf<Int>()

    /** First-try outcomes since the level last changed. */
    private val outcomes = mutableListOf<Boolean>()

    /**
     * Missed prompts to bring back, one per prompt id: each may show from prompt number `from` and
     * must by `by`, at most three prompts after the miss. Served earliest deadline first, and at most
     * one is added per prompt, so every one meets its deadline.
     */
    private val comeBack = mutableMapOf<String, Recall>()

    private class Recall(
        val prompt: DrillPrompt,
        val from: Int,
        val by: Int,
    )

    private val times = mutableListOf<Long>()
    private val misses = mutableMapOf<String, Int>()
    private val missedLabels = mutableMapOf<String, Int>()

    var answered = 0
        private set
    var rightFirstTry = 0
        private set

    /** Answers in a row right at the first try since the level last changed. */
    val streak: Int get() = outcomes.takeLastWhile { it }.size

    /** Whether a prompt was [shown] on screen yet: before that, a UI need not run the minute. */
    val started: Boolean get() = clockFromShown

    fun isOver(nowMs: Long): Boolean = startedAtMs?.let { nowMs - it >= setMs } ?: false

    fun remainingMs(nowMs: Long): Long = startedAtMs?.let { (setMs - (nowMs - it)).coerceAtLeast(0) } ?: setMs

    /** Shows the next prompt at [nowMs]; the first one starts the minute. Null once the set is over. */
    fun next(nowMs: Long): DrillPrompt? {
        if (startedAtMs == null) startedAtMs = nowMs
        if (isOver(nowMs)) {
            prompt = null
            return null
        }
        shown++
        val due = comeBack.values.filter { it.from <= shown && it.prompt.id != previous }.minByOrNull { it.by }
        val p = due?.prompt ?: choose()
        // Shown again, however it was chosen: that is its come back.
        comeBack.remove(p.id)
        prompt = p
        previous = p.id
        shownAtMs = nowMs
        missedThis = false
        down.clear()
        found.clear()
        return p
    }

    /**
     * The open prompt appeared on screen at [nowMs] (once engraved and drawn): its response time runs
     * from then, and the first time this is called the minute starts over from then too.
     */
    fun shown(nowMs: Long) {
        if (prompt == null) return
        shownAtMs = nowMs
        if (!clockFromShown) {
            clockFromShown = true
            startedAtMs = nowMs
        }
    }

    private fun choose(): DrillPrompt {
        val fresh = bank.newAt(level)
        val pool = if (level > 1 && random.nextBoolean()) fresh else bank.upTo(level)
        val candidates = pool.filter { it.id != previous }
        val weights = candidates.map { 1.0 + 2.0 * ((weakNotes[it.label] ?: 0) + (missedLabels[it.label] ?: 0)) }
        var r = random.nextDouble() * weights.sum()
        for ((i, w) in weights.withIndex()) {
            r -= w
            if (r < 0) return candidates[i]
        }
        return candidates.last()
    }

    /** A key went down at [nowMs]. */
    fun onPlayed(
        pitch: Int,
        nowMs: Long,
    ): DrillAnswer {
        val p = prompt ?: return DrillAnswer.Ignored
        if (isOver(nowMs)) return DrillAnswer.Ignored
        if (pitch !in p.pitches) {
            missedThis = true
            return DrillAnswer.Wrong(pitch)
        }
        if (!p.together && pitch in found) return DrillAnswer.Ignored
        down += pitch
        found += pitch
        if (!p.together) return if (found.containsAll(p.pitches)) answer(p, nowMs) else DrillAnswer.Partial
        if (!down.containsAll(p.pitches)) return DrillAnswer.Partial
        return answer(p, nowMs)
    }

    /** A key came up: a chord needs all its notes down together. */
    fun onReleased(pitch: Int) {
        down -= pitch
    }

    private fun answer(
        p: DrillPrompt,
        nowMs: Long,
    ): DrillAnswer.Right {
        prompt = null
        answered++
        times += nowMs - shownAtMs
        val first = !missedThis
        if (first) {
            rightFirstTry++
        } else {
            misses.merge(p.label, 1, Int::plus)
            missedLabels.merge(p.label, 1, Int::plus)
            comeBack[p.id] = Recall(p, from = shown + 2 + random.nextInt(2), by = shown + 3)
        }
        outcomes += first
        val change =
            when {
                streak >= STREAK_UP && level < bank.max -> 1
                outcomes.takeLast(RECENT).count { !it } >= MISSES_DOWN && level > 1 -> -1
                else -> 0
            }
        if (change != 0) {
            level += change
            outcomes.clear()
        }
        return DrillAnswer.Right(p, nowMs - shownAtMs, first, change)
    }

    /** The set as saved; a prompt still open does not count. */
    fun record(finishedAtMs: Long) =
        DrillRecord(
            finishedAtMs = finishedAtMs,
            answered = answered,
            rightFirstTry = rightFirstTry,
            medianMs = median(times),
            startLevel = startLevel,
            endLevel = level,
            misses = misses.toMap(),
        )

    companion object {
        const val SET_MS = 60_000L
        const val STREAK_UP = 5
        const val RECENT = 4
        const val MISSES_DOWN = 2

        fun median(values: List<Long>): Long? {
            if (values.isEmpty()) return null
            val s = values.sorted()
            val m = s.size / 2
            return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
        }
    }
}
