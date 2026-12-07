package io.github.lingshf.pianocoach.playback

import kotlinx.coroutines.delay
import pianocoach.practice.Section
import pianocoach.score.ExpectedEventBuilder.MarkKind
import pianocoach.score.ExpectedEventBuilder.MeiIndex
import pianocoach.score.ExpectedEventBuilder.MeiMark
import pianocoach.score.ExpectedEventBuilder.TimemapEntry
import pianocoach.score.HandSelection
import pianocoach.score.PerformanceScore
import pianocoach.score.PlayedMeasure
import pianocoach.score.TempoPoint
import kotlin.math.roundToInt

/**
 * A note command for the synth or a highlight change, at [atMs] from the demo start. [measure] is
 * the id of the measure the demo is in then, also through rests and silent measures. [velocities]
 * go with [on] (80 where missing); [pedal] lists the sustain pedal changes, true for down, applied
 * after [off] and before [on] (AN36).
 */
data class DemoStep(
    val atMs: Long,
    val on: List<Int>,
    val off: List<Int>,
    val sounding: Set<String>,
    val measure: String? = null,
    val velocities: List<Int> = emptyList(),
    val pedal: List<Boolean> = emptyList(),
)

/**
 * Playback context: turns the score timemap into a timed list of synth commands and highlighted
 * note ids. It never touches Practice; demo playback is never a pass.
 */
object DemoSchedule {
    fun build(
        timemap: List<TimemapEntry>,
        mei: MeiIndex,
        pitches: Map<String, Int>,
        hands: HandSelection,
        tempoFactor: Double = 1.0,
        fromMeasure: Int? = null,
        toMeasure: Int? = null,
    ): List<DemoStep> {
        fun keep(id: String): Boolean {
            val n = mei.notes[id] ?: return false
            if (n.staff !in hands.staves) return false
            if (fromMeasure != null && n.measureNumber < fromMeasure) return false
            if (toMeasure != null && n.measureNumber > toMeasure) return false
            return true
        }
        val numberOf = mei.notes.values.associate { it.measureId to it.measureNumber } + mei.measureNumbers

        fun startsMeasure(e: TimemapEntry): Boolean {
            val id = e.measureOn ?: return false
            val n = numberOf[id] ?: return fromMeasure == null && toMeasure == null
            return (fromMeasure == null || n >= fromMeasure) && (toMeasure == null || n <= toMeasure)
        }
        val entries = timemap.sortedBy { it.tstampMs }
        val firstOn = entries.firstOrNull { e -> e.on.any(::keep) } ?: return emptyList()
        val start = firstOn.tstampMs
        val end = entries.last { e -> e.on.any(::keep) || e.off.any(::keep) }.tstampMs
        // The position starts in the first note's measure, even when the demo skips a leading rest.
        var measure = firstOn.on.firstNotNullOfOrNull { id -> mei.notes[id]?.takeIf { keep(id) }?.measureId }
        val sounding = LinkedHashSet<String>()
        val steps = ArrayList<DemoStep>()
        for (e in entries) {
            if (e.tstampMs < start || e.tstampMs > end) continue
            val offIds = e.off.filter(::keep)
            val onIds = e.on.filter(::keep)
            val boundary = e.tstampMs > start && startsMeasure(e)
            if (offIds.isEmpty() && onIds.isEmpty() && !boundary) continue
            if (boundary) measure = e.measureOn
            sounding.removeAll(offIds.toSet())
            sounding.addAll(onIds)
            steps +=
                DemoStep(
                    atMs = ((e.tstampMs - start) / tempoFactor).toLong(),
                    // Tie continuations sound on but are not struck again.
                    on = onIds.filter { mei.notes[it]?.tieEnd != true }.mapNotNull { pitches[it] },
                    // A tie continues the sound: do not release a pitch whose tie continuation starts now.
                    off =
                        offIds
                            .filter { id -> onIds.none { mei.notes[it]?.tieEnd == true && pitches[it] == pitches[id] } }
                            .mapNotNull { pitches[it] },
                    sounding = sounding.toSet(),
                    measure = measure,
                )
        }
        return steps
    }

    /**
     * The demo of a score in performance order (R8): each [played] measure sounds the notes Verovio
     * engraved in its written measure, moved to its performance quarter and timed by [tempoMap]. The
     * section runs as R8.10 says: from measure `from` at its `fromOccurrence` to the first `to` after it.
     * It plays the score's pedal, dynamics, hairpins, accents and staccato as [Expression] reads them (AN36).
     */
    fun build(
        timemap: List<TimemapEntry>,
        mei: MeiIndex,
        pitches: Map<String, Int>,
        hands: HandSelection,
        played: List<PlayedMeasure>,
        tempoMap: List<TempoPoint>,
        tempoFactor: Double = 1.0,
        section: Section? = null,
    ): List<DemoStep> {
        val (first, last) = range(played, section) ?: return emptyList()
        val start = HashMap<String, Double>()
        timemap.forEach { e -> e.measureOn?.let { start.putIfAbsent(it, e.qstamp) } }
        // Each note's written start and end, once even if Verovio has repeated the measure.
        val onAt = LinkedHashMap<String, Double>()
        val offAt = HashMap<String, Double>()
        // Verovio's order of notes at one time, kept so the commands come in the same order.
        val onRank = HashMap<String, Int>()
        val offRank = HashMap<String, Int>()
        for (e in timemap.sortedBy { it.qstamp }) {
            e.on.forEach { onAt.putIfAbsent(it, e.qstamp) }
            e.off.forEach { id -> if (onAt[id]?.let { it <= e.qstamp } == true) offAt.putIfAbsent(id, e.qstamp) }
            e.on.forEach { onRank.putIfAbsent(it, onRank.size) }
            e.off.forEach { offRank.putIfAbsent(it, offRank.size) }
        }
        // AN36: a staccato note sounds for part of its written length.
        for ((id, artics) in mei.articulations) {
            val factor = Expression.lengthFactor(artics) ?: continue
            val on = onAt[id] ?: continue
            offAt[id]?.let { offAt[id] = on + (it - on) * factor }
        }
        val expression = Expression.of(mei, played, start, onAt)
        val byMeasure = onAt.keys.filter { id -> mei.notes[id]?.let { it.staff in hands.staves } == true }.groupBy { mei.notes.getValue(it).measureId }

        class Action(val q: Double, val id: String, val on: Boolean)
        val actions = ArrayList<Action>()
        val bounds = ArrayList<Pair<Double, String>>()
        for (pm in played.subList(first, last + 1)) {
            val id = mei.measureOrder.getOrNull(pm.index) ?: continue
            // Silent measures are still followed (R8.11).
            bounds += pm.quarter to id
            val shift = pm.quarter - (start[id] ?: continue)
            for (note in byMeasure[id].orEmpty()) {
                actions += Action(onAt.getValue(note) + shift, note, true)
                offAt[note]?.let { actions += Action(it + shift, note, false) }
            }
        }
        val firstOn = actions.filter { it.on }.minOfOrNull { it.q } ?: return emptyList()
        // The demo runs to the end of its last measure, trailing rests included.
        val end = maxOf(actions.maxOf { it.q }, played[last].let { it.quarter + it.length })

        fun key(q: Double) = Math.round(q * 1e6)
        val pedalAt = expression.pedals.groupBy({ key(it.first) }, { it.second })
        val times = (actions.map { key(it.q) } + bounds.map { key(it.first) } + pedalAt.keys + key(end)).filter { it in key(firstOn)..key(end) }.toSortedSet()
        // The pedal as it is where the demo starts, also when the section starts inside a pedalled passage.
        val pedalledAtStart =
            expression.pedals
                .lastOrNull { key(it.first) < key(firstOn) }
                ?.second
                ?.last() == true
        val at = actions.groupBy { key(it.q) }
        val boundAt = bounds.associate { key(it.first) to it.second }
        val t0 = PerformanceScore.timeMs(tempoMap, firstOn)
        var measure = bounds.lastOrNull { key(it.first) <= key(firstOn) }?.second
        val sounding = LinkedHashSet<String>()
        val steps = ArrayList<DemoStep>()
        for (k in times) {
            val here = at[k].orEmpty().sortedBy { if (it.on) onRank[it.id] else offRank[it.id] }
            val onIds = here.filter { it.on }.map { it.id }
            val offIds = here.filter { !it.on }.map { it.id }
            val boundary = k > key(firstOn) && k < key(end) && k in boundAt
            if (boundary) measure = boundAt.getValue(k)
            sounding.removeAll(offIds.toSet())
            sounding.addAll(onIds)
            val strikes = onIds.filter { mei.notes[it]?.tieEnd != true }.mapNotNull { id -> pitches[id]?.let { id to it } }
            val pedal = pedalAt[k].orEmpty().flatten()
            steps +=
                DemoStep(
                    atMs = ((PerformanceScore.timeMs(tempoMap, k / 1e6) - t0) / tempoFactor).toLong(),
                    on = strikes.map { it.second },
                    off =
                        offIds
                            .filter { id -> onIds.none { mei.notes[it]?.tieEnd == true && pitches[it] == pitches[id] } }
                            .mapNotNull { pitches[it] },
                    sounding = sounding.toSet(),
                    measure = measure,
                    velocities = strikes.map { expression.velocity(k / 1e6, it.first) },
                    pedal = if (steps.isEmpty() && pedalledAtStart) listOf(true) + pedal else pedal,
                )
        }
        return steps
    }

    /** The first and last index in [played] of [section] (R8.10), or null if it is not played. */
    fun range(
        played: List<PlayedMeasure>,
        section: Section?,
    ): Pair<Int, Int>? {
        if (played.isEmpty()) return null
        section ?: return 0 to played.lastIndex
        val first =
            played.indexOfFirst { it.measure == section.from && it.occurrence == section.fromOccurrence }.takeIf { it >= 0 }
                ?: played.indexOfFirst { it.measure >= section.from }.takeIf { it >= 0 }
                ?: return null
        var last = (first until played.size).firstOrNull { played[it].measure == section.to }
        if (last == null) last = (first until played.size).lastOrNull { played[it].measure <= section.to } ?: return null
        return first to last
    }
}

/**
 * The score's pedal and dynamics in performance quarters (AN36), for Demo and Listen; never graded (R8).
 * [pedals] are the pedal changes in time order, each as its list of states (a change is up, then down).
 * Dynamics are global to the piano: the last level mark sets the level ([LEVELS], as on Apple);
 * sf-type marks only strike the notes they are on (at ff; fp at f, then p); a hairpin ramps from the
 * level sounding at its start (a previous hairpin's, unless a level is written since) to the next
 * level written up to 2 quarters after its end, else one step ([STEP]), and holds it until the next
 * level mark or hairpin; an accent adds [ACCENT], a marcato [MARCATO]. Unmarked music plays at [UNMARKED].
 */
internal class Expression private constructor(
    val pedals: List<Pair<Double, List<Boolean>>>,
    private val levels: List<Pair<Double, Int>>,
    private val strikes: List<Pair<Double, Int>>,
    private val ramps: List<Ramp>,
    private val articulations: Map<String, Set<String>>,
) {
    private class Ramp(val from: Double, val to: Double, val start: Int, val end: Int)

    fun velocity(
        q: Double,
        id: String,
    ): Int {
        strikes.lastOrNull { kotlin.math.abs(it.first - q) < EPS }?.let { return it.second }
        val base = level(q, levels, ramps).roundToInt()
        val artics = articulations[id].orEmpty()
        val accent =
            when {
                "marc" in artics -> MARCATO
                "acc" in artics -> ACCENT
                else -> 0
            }
        return (base + accent).coerceIn(1, 127)
    }

    companion object {
        const val UNMARKED = 80
        const val STEP = 16
        const val ACCENT = 20
        const val MARCATO = 30
        private const val EPS = 1e-6
        val LEVELS = mapOf("pppp" to 8, "ppp" to 16, "pp" to 33, "p" to 49, "mp" to 64, "mf" to 80, "f" to 96, "ff" to 112, "fff" to 127, "ffff" to 127)
        private val ACCENTED = setOf("sf", "sfz", "sffz", "fz", "ffz", "rf", "rfz", "sfp", "sfpp", "fp", "fzp")
        private val AFTER = mapOf("sfp" to "p", "fp" to "p", "fzp" to "p", "sfpp" to "pp")
        private val MEASURE_BEAT = Regex("^(\\d+)m\\+([\\d.]+)$")

        /**
         * The dynamic level at [q]: the last hairpin rules until a level is written after its start; past
         * its end it holds its end. Otherwise the last written level, or [UNMARKED].
         */
        private fun level(
            q: Double,
            levels: List<Pair<Double, Int>>,
            ramps: List<Ramp>,
        ): Double {
            val ramp = ramps.lastOrNull { q >= it.from - EPS }
            val written = levels.lastOrNull { it.first <= q + EPS }
            return when {
                ramp == null || (written != null && written.first > ramp.from + EPS) -> (written?.second ?: UNMARKED).toDouble()
                q >= ramp.to -> ramp.end.toDouble()
                else -> ramp.start + (ramp.end - ramp.start) * (q - ramp.from) / (ramp.to - ramp.from)
            }
        }

        /** How much of its written length a note with [artics] sounds, or null for all of it. */
        fun lengthFactor(artics: Set<String>): Double? =
            when {
                "stacciss" in artics -> 0.25
                "stacc" in artics || "spicc" in artics -> 0.5
                else -> null
            }

        /**
         * Places [mei]'s marks in performance quarters: each [played] measure's marks move with it, as its
         * notes do. [start] is each written measure's start and [onAt] each note's, in written quarters.
         */
        fun of(
            mei: MeiIndex,
            played: List<PlayedMeasure>,
            start: Map<String, Double>,
            onAt: Map<String, Double>,
        ): Expression {
            class Placed(val q: Double, val end: Double?, val mark: MeiMark)
            val marksIn = mei.marks.groupBy { it.measureId }

            fun beatsToQuarters(measureId: String) = 4.0 / (mei.meterUnits[measureId] ?: 4)

            fun measureBeat(
                value: String,
                from: Int,
            ): Double? {
                val (measures, beat) = MEASURE_BEAT.find(value)?.destructured ?: return null
                val pm = played.getOrNull(from + measures.toInt()) ?: return null
                val id = mei.measureOrder.getOrNull(pm.index) ?: return null
                return pm.quarter + (beat.toDouble() - 1) * beatsToQuarters(id)
            }
            val placed = ArrayList<Placed>()
            for ((i, pm) in played.withIndex()) {
                val id = mei.measureOrder.getOrNull(pm.index) ?: continue
                val written = start[id] ?: continue
                val shift = pm.quarter - written
                for (m in marksIn[id].orEmpty()) {
                    val q = (m.startId?.let { onAt[it] } ?: m.tstamp?.let { written + (it - 1) * beatsToQuarters(id) } ?: continue) + shift
                    val end = m.endId?.let { onAt[it] }?.plus(shift) ?: m.tstamp2?.let { measureBeat(it, i) }
                    placed += Placed(q, end, m)
                }
            }
            placed.sortBy { it.q }
            val pedals =
                placed.mapNotNull { p ->
                    when (p.mark.kind) {
                        MarkKind.PEDAL_DOWN -> p.q to listOf(true)
                        MarkKind.PEDAL_UP -> p.q to listOf(false)
                        MarkKind.PEDAL_CHANGE -> p.q to listOf(false, true)
                        else -> null
                    }
                }
            val levels = ArrayList<Pair<Double, Int>>()
            val strikes = ArrayList<Pair<Double, Int>>()
            for (p in placed) {
                if (p.mark.kind != MarkKind.DYNAMIC) continue
                val word =
                    p.mark.text
                        .split(Regex("\\s+"))
                        .first()
                        .lowercase()
                if (word in ACCENTED) {
                    strikes += p.q to LEVELS.getValue(if (word.startsWith("fp")) "f" else "ff")
                    AFTER[word]?.let { levels += p.q to LEVELS.getValue(it) }
                } else {
                    LEVELS[word]?.let { levels += p.q to it }
                }
            }
            val ramps = ArrayList<Ramp>()
            for (p in placed) {
                val up = p.mark.kind == MarkKind.CRESCENDO
                if (!up && p.mark.kind != MarkKind.DIMINUENDO) continue
                val end = p.end?.takeIf { it > p.q } ?: continue
                // Starts where the music is: a previous hairpin's level unless a level is written since (#257 R1).
                val from = level(p.q, levels, ramps).roundToInt()
                val target = levels.firstOrNull { it.first > p.q + EPS && it.first <= end + 2 }
                val to = target?.second ?: (from + if (up) STEP else -STEP).coerceIn(1, 127)
                ramps += Ramp(p.q, end, from, to)
            }
            return Expression(pedals, levels, strikes, ramps, mei.articulations)
        }
    }
}

/**
 * Plays a [DemoStep] list through [synth]; cancel the coroutine to stop. [onStep] gets each step's
 * sounding notes and measure, and finally nothing.
 */
class DemoPlayer(private val synth: Synth) {
    suspend fun play(steps: List<DemoStep>, onStep: (sounding: Set<String>, measure: String?) -> Unit) {
        val t0 = System.nanoTime()
        try {
            for (step in steps) {
                val wait = step.atMs - (System.nanoTime() - t0) / 1_000_000
                if (wait > 0) delay(wait)
                step.off.forEach(synth::noteOff)
                step.pedal.forEach(synth::sustain)
                step.on.forEachIndexed { i, pitch -> synth.noteOn(pitch, step.velocities.getOrElse(i) { Expression.UNMARKED }) }
                onStep(step.sounding, step.measure)
            }
            delay(600)
        } finally {
            synth.allNotesOff()
            onStep(emptySet(), null)
        }
    }
}
