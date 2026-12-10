package pianocoach.drill

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.random.Random

/** An interval or a triad to hear (docs/ux.md "Intervals and chords"): semitones above the lowest note and staff steps for spelling. */
enum class EarItem(
    val key: String,
    val label: String,
    val semitones: List<Int>,
    val steps: List<Int>,
) {
    MINOR_2ND("m2", "Minor 2nd", listOf(0, 1), listOf(0, 1)),
    MAJOR_2ND("M2", "Major 2nd", listOf(0, 2), listOf(0, 1)),
    MINOR_3RD("m3", "Minor 3rd", listOf(0, 3), listOf(0, 2)),
    MAJOR_3RD("M3", "Major 3rd", listOf(0, 4), listOf(0, 2)),
    PERFECT_4TH("P4", "Perfect 4th", listOf(0, 5), listOf(0, 3)),
    TRITONE("TT", "Tritone", listOf(0, 6), listOf(0, 3)),
    PERFECT_5TH("P5", "Perfect 5th", listOf(0, 7), listOf(0, 4)),
    MINOR_6TH("m6", "Minor 6th", listOf(0, 8), listOf(0, 5)),
    MAJOR_6TH("M6", "Major 6th", listOf(0, 9), listOf(0, 5)),
    MINOR_7TH("m7", "Minor 7th", listOf(0, 10), listOf(0, 6)),
    MAJOR_7TH("M7", "Major 7th", listOf(0, 11), listOf(0, 6)),
    OCTAVE("P8", "Octave", listOf(0, 12), listOf(0, 7)),
    MAJOR_TRIAD("maj", "Major triad", listOf(0, 4, 7), listOf(0, 2, 4)),
    MINOR_TRIAD("min", "Minor triad", listOf(0, 3, 7), listOf(0, 2, 4)),
    ;

    val isTriad: Boolean get() = semitones.size == 3

    /** The lowest note's range: C3–C5 for an interval, C3–G4 for a triad. */
    val lows: IntRange get() = if (isTriad) 48..67 else 48..72

    companion object {
        fun ofKey(key: String): EarItem? = entries.firstOrNull { it.key == key }
    }
}

/** How the notes sound: one after another up or down, or all together. */
enum class EarDirection(
    val key: String,
    val label: String,
) {
    UP("up", "up"),
    DOWN("down", "down"),
    TOGETHER("together", "together"),
    ;

    companion object {
        fun ofKey(key: String): EarDirection? = entries.firstOrNull { it.key == key }
    }
}

/** What is asked, without where: an [item] heard in a [direction]. Accuracy is kept per kind. */
data class EarKind(
    val item: EarItem,
    val direction: EarDirection,
) {
    /** "m6:down": how the kind is saved. */
    val key: String get() = "${item.key}:${direction.key}"

    /** "Minor 6th, down": the kind's name, shown only after the set. */
    val label: String get() = "${item.label}, ${direction.label}"

    companion object {
        fun ofKey(key: String): EarKind? {
            val (i, d) = key.split(':').takeIf { it.size == 2 } ?: return null
            return EarKind(EarItem.ofKey(i) ?: return null, EarDirection.ofKey(d) ?: return null)
        }

        /** "Minor 6th, down" for a saved key, or the key itself when it is unknown. */
        fun labelOf(key: String): String = ofKey(key)?.label ?: key
    }
}

/** One prompt: a [kind] whose lowest note is [low] (MIDI). */
data class IntervalPrompt(
    val kind: EarKind,
    val low: Int,
) {
    /** Low to high, spelt from the lowest note's letter with at most one sharp or flat each. */
    val notes: List<DrillNote> = spell(low, kind.item)

    /** The keys in the order they sound and are answered; together: low to high, any order. */
    val pitches: List<Int>
        get() =
            kind.item.semitones
                .map { low + it }
                .let { if (kind.direction == EarDirection.DOWN) it.reversed() else it }

    val together: Boolean get() = kind.direction == EarDirection.TOGETHER

    /** The note named on screen: the first to sound, or the lowest when together. */
    val given: DrillNote get() = if (kind.direction == EarDirection.DOWN) notes.last() else notes.first()

    /** "Starts on E4" or "Lowest note C4", with ♯ and ♭. */
    val givenLine: String get() = (if (together) "Lowest note " else "Starts on ") + DrillPrompt.display(given.name)

    /** Which prompt it is: never the same twice in a row. */
    val id: String get() = "${kind.key}:$low"

    /** Treble unless the notes lie mostly below middle C. */
    val clef: Clef get() = if (notes.sumOf { it.midi } >= 60 * notes.size) Clef.TREBLE else Clef.BASS

    companion object {
        private val SHARPS = listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B")
        private val FLATS = listOf("C", "Db", "D", "Eb", "E", "F", "Gb", "G", "Ab", "A", "Bb", "B")

        fun spell(
            low: Int,
            item: EarItem,
        ): List<DrillNote> {
            val octave = Math.floorDiv(low, 12) - 1
            val roots = listOf(SHARPS, FLATS).map { DrillNote.parse(it[Math.floorMod(low, 12)] + octave)!! }.distinct()
            val spelt =
                roots.mapNotNull { root ->
                    item.semitones.indices
                        .map { i ->
                            val d = root.diatonic + item.steps[i]
                            val natural = DrillNote.natural(d)
                            val alter = low + item.semitones[i] - natural.midi
                            if (alter in -1..1) DrillNote(natural.step, alter, natural.octave) else null
                        }.takeIf { notes -> notes.all { it != null } }
                        ?.filterNotNull()
                }
            return spelt.minByOrNull { notes -> notes.count { it.alter != 0 } }
                ?: item.semitones.map { DrillNote.parse(DrillNote.nameOf(low + it))!! }
        }
    }
}

/** The five levels; each adds kinds to the levels before it (docs/ux.md "Intervals and chords"). */
object IntervalLevels {
    const val MAX = 5

    val names = listOf("Up", "Up and down", "All intervals", "Together", "Triads")

    fun name(level: Int): String = names[level.coerceIn(1, MAX) - 1]

    private val intervals = EarItem.entries.filter { !it.isTriad }
    private val first = listOf(EarItem.MAJOR_2ND, EarItem.MAJOR_3RD, EarItem.PERFECT_5TH, EarItem.OCTAVE)
    private val second = listOf(EarItem.MINOR_3RD, EarItem.PERFECT_4TH, EarItem.MAJOR_6TH)
    private val third = intervals - first.toSet() - second.toSet()

    private fun of(
        items: List<EarItem>,
        vararg directions: EarDirection,
    ) = items.flatMap { i -> directions.map { EarKind(i, it) } }

    private val added =
        listOf(
            of(first, EarDirection.UP),
            of(second, EarDirection.UP) + of(first + second, EarDirection.DOWN),
            of(third, EarDirection.UP, EarDirection.DOWN),
            of(intervals, EarDirection.TOGETHER),
            of(listOf(EarItem.MAJOR_TRIAD, EarItem.MINOR_TRIAD), EarDirection.UP, EarDirection.DOWN, EarDirection.TOGETHER),
        )

    fun newAt(level: Int): List<EarKind> = added[level.coerceIn(1, MAX) - 1]

    fun upTo(level: Int): List<EarKind> = added.take(level.coerceIn(1, MAX)).flatten()

    /** A random prompt of [level]: half of them, on average, of its new kinds. */
    fun prompt(
        level: Int,
        random: Random,
    ): IntervalPrompt {
        val kinds = if (random.nextBoolean()) newAt(level) else upTo(level)
        val kind = kinds.random(random)
        return IntervalPrompt(kind, kind.item.lows.random(random))
    }
}

/** What a played key did to the prompt being answered. */
sealed interface IntervalAnswer {
    /** Not answering now: the sound is playing, or no prompt is open. */
    data object Ignored : IntervalAnswer

    /** Right so far: [count] of the prompt's notes are played (in order) or held (together). */
    data class Progress(
        val count: Int,
    ) : IntervalAnswer

    /** Not one of the notes, or not the next: a miss, and the answer starts again. */
    data class Wrong(
        val played: Int,
    ) : IntervalAnswer

    /** Answered; [levelChange] is +1, −1 or 0. */
    data class Right(
        val prompt: IntervalPrompt,
        val responseMs: Long,
        val firstTry: Boolean,
        val levelChange: Int,
    ) : IntervalAnswer
}

/**
 * One Intervals and chords set (docs/ux.md "Intervals and chords"): ten prompts answered by playing them, adapting
 * the level as Play it back does. Pure and deterministic for a given [random]; times are the caller's clock in ms.
 * The caller plays each prompt and calls [listened] when it has finished sounding; keys before then are ignored.
 */
class IntervalDrill(
    startLevel: Int = 1,
    private val random: Random = Random.Default,
    val prompts: Int = PROMPTS,
) {
    val startLevel = startLevel.coerceIn(1, IntervalLevels.MAX)

    var level = this.startLevel
        private set

    var prompt: IntervalPrompt? = null
        private set

    var answering = false
        private set

    var notesShown = false
        private set

    /** Notes played right so far: in order, or held down now when together. */
    val count: Int get() = if (prompt?.together == true) held.size else played

    var answered = 0
        private set
    var rightFirstTry = 0
        private set
    var replays = 0
        private set

    private var played = 0
    private val held = mutableSetOf<Int>()
    private var shown = 0
    private var previous: String? = null
    private var missedThis = false
    private var listenedAtMs = 0L
    private val times = mutableListOf<Long>()
    private val outcomes = mutableListOf<Boolean>()
    private val comeBack = mutableMapOf<String, Recall>()
    private val heard = mutableMapOf<String, Int>()
    private val right = mutableMapOf<String, Int>()

    private class Recall(
        val prompt: IntervalPrompt,
        val from: Int,
        val by: Int,
    )

    val streak: Int get() = outcomes.takeLastWhile { it }.size

    val isOver: Boolean get() = answered >= prompts

    /** The next prompt to play; null once the set has all its prompts. */
    fun next(): IntervalPrompt? {
        if (isOver) {
            prompt = null
            return null
        }
        shown++
        val due = comeBack.values.filter { it.from <= shown && it.prompt.id != previous }.minByOrNull { it.by }
        val p = due?.prompt ?: choose()
        comeBack.remove(p.id)
        prompt = p
        previous = p.id
        answering = false
        notesShown = false
        missedThis = false
        restart()
        return p
    }

    private fun choose(): IntervalPrompt {
        repeat(100) {
            val p = IntervalLevels.prompt(level, random)
            if (p.id != previous) return p
        }
        error("No new prompt at level $level")
    }

    private fun restart() {
        played = 0
        held.clear()
    }

    fun listened(nowMs: Long) {
        if (prompt == null) return
        answering = true
        listenedAtMs = nowMs
    }

    /** Replay: it sounds again and the answer starts again; not a miss. */
    fun replay() {
        if (prompt == null) return
        replays++
        answering = false
        restart()
    }

    /** Show notes: shown on a staff until answered, and counts as a miss. */
    fun showNotes() {
        if (prompt == null) return
        notesShown = true
        missedThis = true
    }

    /** A key went down at [nowMs]. */
    fun onPlayed(
        pitch: Int,
        nowMs: Long,
    ): IntervalAnswer {
        val p = prompt ?: return IntervalAnswer.Ignored
        if (!answering) return IntervalAnswer.Ignored
        if (p.together) {
            if (pitch !in p.pitches) {
                // The keys still down do not count again: the player lifts and plays it again.
                missedThis = true
                held.clear()
                return IntervalAnswer.Wrong(pitch)
            }
            held += pitch
            return if (held.size < p.pitches.size) IntervalAnswer.Progress(held.size) else answer(p, nowMs)
        }
        if (pitch != p.pitches[played]) {
            missedThis = true
            played = 0
            return IntervalAnswer.Wrong(pitch)
        }
        played++
        return if (played < p.pitches.size) IntervalAnswer.Progress(played) else answer(p, nowMs)
    }

    /** A key came up: it no longer counts toward a prompt played together. */
    fun onReleased(pitch: Int) {
        if (prompt?.together == true) held -= pitch
    }

    private fun answer(
        p: IntervalPrompt,
        nowMs: Long,
    ): IntervalAnswer.Right {
        prompt = null
        answering = false
        restart()
        answered++
        val ms = (nowMs - listenedAtMs).coerceAtLeast(0)
        times += ms
        val first = !missedThis
        heard.merge(p.kind.key, 1, Int::plus)
        if (first) {
            rightFirstTry++
            right.merge(p.kind.key, 1, Int::plus)
        } else {
            comeBack[p.id] = Recall(p, from = shown + 2 + random.nextInt(2), by = shown + 3)
        }
        outcomes += first
        val change =
            when {
                streak >= STREAK_UP && level < IntervalLevels.MAX -> 1
                outcomes.takeLast(RECENT).count { !it } >= MISSES_DOWN && level > 1 -> -1
                else -> 0
            }
        if (change != 0) {
            level += change
            outcomes.clear()
        }
        return IntervalAnswer.Right(p, ms, first, change)
    }

    fun record(finishedAtMs: Long) =
        IntervalRecord(
            finishedAtMs = finishedAtMs,
            answered = answered,
            rightFirstTry = rightFirstTry,
            replays = replays,
            medianMs = NoteDrill.median(times),
            startLevel = startLevel,
            endLevel = level,
            heard = heard.toMap(),
            right = right.toMap(),
        )

    companion object {
        const val PROMPTS = 10
        const val STREAK_UP = 3
        const val RECENT = 4
        const val MISSES_DOWN = 2

        /** Quarter notes at 90 bpm; together sounds for two beats. */
        const val BEAT_MS = 60_000.0 / 90
        const val TOGETHER_BEATS = 2
    }
}

/** One finished set; [heard] and [right] (at the first try) count per [EarKind.key]. */
data class IntervalRecord(
    val finishedAtMs: Long,
    val answered: Int,
    val rightFirstTry: Int,
    val replays: Int,
    val medianMs: Long?,
    val startLevel: Int,
    val endLevel: Int,
    val heard: Map<String, Int> = emptyMap(),
    val right: Map<String, Int> = emptyMap(),
) {
    /** Up to [limit] kinds missed most in this set, most first, then by name: ("Minor 6th, down", 2). */
    fun mostMissed(limit: Int = 3): List<Pair<String, Int>> =
        heard
            .map { (k, n) -> k to n - (right[k] ?: 0) }
            .filter { it.second > 0 }
            .map { EarKind.labelOf(it.first) to it.second }
            .sortedWith(compareByDescending<Pair<String, Int>> { it.second }.thenBy { it.first })
            .take(limit)
}

/** A profile's accuracy for one kind over all its sets. */
data class KindAccuracy(
    val key: String,
    val heard: Int,
    val right: Int,
) {
    val label: String get() = EarKind.labelOf(key)

    val percent: Int get() = Math.round(100.0 * right / heard).toInt()
}

object IntervalAccuracy {
    /** Kinds heard at least this often are listed. */
    const val MIN_HEARD = 3

    /** Per kind over [sets], those heard at least [MIN_HEARD] times, lowest accuracy first, then by name. */
    fun of(sets: List<IntervalRecord>): List<KindAccuracy> {
        val heard = mutableMapOf<String, Int>()
        val right = mutableMapOf<String, Int>()
        for (s in sets) {
            s.heard.forEach { (k, n) -> heard.merge(k, n, Int::plus) }
            s.right.forEach { (k, n) -> right.merge(k, n, Int::plus) }
        }
        return heard
            .filter { it.value >= MIN_HEARD }
            .map { (k, n) -> KindAccuracy(k, n, (right[k] ?: 0).coerceAtMost(n)) }
            .sortedWith(compareBy<KindAccuracy> { it.right.toDouble() / it.heard }.thenBy { it.label })
    }
}

/** `intervals-<profile>.json`: every Intervals and chords set of one profile, newest first. */
object IntervalFile {
    const val VERSION = 1

    fun encode(sets: List<IntervalRecord>): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "sets" to JsonArray(sets.sortedByDescending { it.finishedAtMs }.map(::toJson)),
            ),
        ).toString()

    /** The sets in [text], newest first; throws [IllegalArgumentException] if it is not an intervals file of this version. A set that cannot be read is left out. */
    fun decode(text: String): List<IntervalRecord> {
        val sets =
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                require(root.getValue("version").jsonPrimitive.int == VERSION) { "Unknown intervals file version" }
                root.getValue("sets").jsonArray
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Not an intervals file", e)
            }
        return sets.mapNotNull(::fromJson).sortedByDescending { it.finishedAtMs }
    }

    private fun counts(m: Map<String, Int>) = JsonObject(m.toSortedMap().mapValues { JsonPrimitive(it.value) })

    private fun toJson(s: IntervalRecord) =
        JsonObject(
            mapOf(
                "finishedAt" to JsonPrimitive(s.finishedAtMs),
                "answered" to JsonPrimitive(s.answered),
                "rightFirstTry" to JsonPrimitive(s.rightFirstTry),
                "replays" to JsonPrimitive(s.replays),
                "medianMs" to (s.medianMs?.let(::JsonPrimitive) ?: JsonNull),
                "startLevel" to JsonPrimitive(s.startLevel),
                "endLevel" to JsonPrimitive(s.endLevel),
                "heard" to counts(s.heard),
                "right" to counts(s.right),
            ),
        )

    private fun fromJson(json: JsonElement): IntervalRecord? =
        try {
            val o = json.jsonObject

            fun int(key: String) = o.getValue(key).jsonPrimitive.int

            fun counts(key: String) = o[key]?.jsonObject?.mapValues { it.value.jsonPrimitive.int }?.filterValues { it > 0 } ?: emptyMap()
            val answered = int("answered")
            val right = int("rightFirstTry")
            val levels = 1..IntervalLevels.MAX
            val median = o["medianMs"]?.takeIf { it != JsonNull }?.jsonPrimitive?.long
            require(answered >= 0 && right in 0..answered && int("replays") >= 0 && int("startLevel") in levels && int("endLevel") in levels)
            require(median == null || median >= 0)
            val heard = counts("heard")
            IntervalRecord(
                finishedAtMs = o.getValue("finishedAt").jsonPrimitive.long,
                answered = answered,
                rightFirstTry = right,
                replays = int("replays"),
                medianMs = median,
                startLevel = int("startLevel"),
                endLevel = int("endLevel"),
                heard = heard,
                right = counts("right").filter { (k, n) -> n <= (heard[k] ?: 0) },
            )
        } catch (e: Exception) {
            null
        }
}
