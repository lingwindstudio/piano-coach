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
import kotlin.math.abs
import kotlin.random.Random

/** A phrase to hear and play back: naturals in quarter notes (docs/ux.md "Play it back"). */
data class EarPhrase(
    val notes: List<DrillNote>,
) {
    init {
        require(notes.size in 2..5) { "A phrase has 2 to 5 notes" }
    }

    val pitches: List<Int> get() = notes.map { it.midi }

    val first: DrillNote get() = notes.first()

    /** "C4 D4 E4": the notes in order. */
    val label: String get() = notes.joinToString(" ") { it.name }

    /** Treble unless every note is below middle C. */
    val clef: Clef get() = if (notes.any { it.midi >= 60 }) Clef.TREBLE else Clef.BASS
}

/** The five Play it back levels: notes per phrase, range and the moves allowed between notes, in staff steps. */
object EarLevels {
    const val MAX = 5

    val names = listOf("Two notes", "Three notes", "Wider range", "Four notes", "Five notes")

    fun name(level: Int): String = names[level.coerceIn(1, MAX) - 1]

    class Level(
        val size: Int,
        val low: DrillNote,
        val high: DrillNote,
        val moves: IntRange,
        val allowSame: Boolean,
    )

    private fun n(name: String) = DrillNote.parse(name)!!

    private val levels =
        listOf(
            Level(2, n("C4"), n("G4"), 1..1, allowSame = true),
            Level(3, n("C4"), n("G4"), 1..2, allowSame = false),
            Level(3, n("C4"), n("C5"), 1..4, allowSame = false),
            Level(4, n("C4"), n("C5"), 1..7, allowSame = false),
            Level(5, n("A3"), n("E5"), 1..7, allowSame = false),
        )

    fun at(level: Int): Level = levels[level.coerceIn(1, MAX) - 1]

    /** A random phrase of [level]: each note a move of [Level.moves] staff steps up or down from the one before. */
    fun phrase(
        level: Int,
        random: Random,
    ): EarPhrase {
        val l = at(level)
        val range = l.low.diatonic..l.high.diatonic
        val steps = mutableListOf(range.random(random))
        while (steps.size < l.size) {
            val from = steps.last()
            val moves = (if (l.allowSame) listOf(0) else emptyList()) + l.moves.flatMap { listOf(it, -it) }
            steps += moves.map { from + it }.filter { it in range }.random(random)
        }
        return EarPhrase(steps.map(DrillNote::natural))
    }

    /** Whether [phrase] could be a phrase of [level]. */
    fun fits(
        phrase: EarPhrase,
        level: Int,
    ): Boolean {
        val l = at(level)
        val d = phrase.notes.map { it.diatonic }
        return d.size == l.size &&
            phrase.notes.all { it.alter == 0 && it.diatonic in l.low.diatonic..l.high.diatonic } &&
            d.zipWithNext { a, b -> abs(b - a) }.all { it in l.moves || (it == 0 && l.allowSame) }
    }
}

/** What a played key did to the phrase being answered. */
sealed interface EarAnswer {
    /** Not answering now: the phrase is playing, or no phrase is open. */
    data object Ignored : EarAnswer

    /** The next note: [count] of the phrase's notes are played right so far. */
    data class Progress(
        val count: Int,
    ) : EarAnswer

    /** Not the next note: a miss, and the answer starts again from the first note. */
    data class Wrong(
        val played: Int,
    ) : EarAnswer

    /** The whole phrase in order; [levelChange] is +1, −1 or 0. */
    data class Right(
        val phrase: EarPhrase,
        val responseMs: Long,
        val firstTry: Boolean,
        val levelChange: Int,
    ) : EarAnswer
}

/**
 * One Play it back set (docs/ux.md "Play it back"): ten phrases, graded by pitch sequence, adapting the level.
 * Pure and deterministic for a given [random]; times are the caller's clock in ms. The caller plays each phrase
 * and calls [listened] when it has finished playing; keys before then are ignored.
 */
class EarDrill(
    startLevel: Int = 1,
    private val random: Random = Random.Default,
    val phrases: Int = PHRASES,
) {
    val startLevel = startLevel.coerceIn(1, EarLevels.MAX)

    var level = this.startLevel
        private set

    /** The phrase open now; null before the first, between answers and after the set. */
    var phrase: EarPhrase? = null
        private set

    /** Whether the open phrase can be answered: it has been played and is not playing again. */
    var answering = false
        private set

    /** Whether the notes of the open phrase are shown (Show notes). */
    var notesShown = false
        private set

    /** Notes of the open phrase played right so far. */
    var count = 0
        private set

    var answered = 0
        private set
    var rightFirstTry = 0
        private set
    var replays = 0
        private set

    private var shown = 0
    private var previous: String? = null
    private var missedThis = false
    private var listenedAtMs = 0L
    private val times = mutableListOf<Long>()
    private val outcomes = mutableListOf<Boolean>()
    private val comeBack = mutableMapOf<String, Recall>()

    private class Recall(
        val phrase: EarPhrase,
        val from: Int,
        val by: Int,
    )

    val streak: Int get() = outcomes.takeLastWhile { it }.size

    val isOver: Boolean get() = answered >= phrases

    /** The next phrase to play; null once the set has all its phrases. */
    fun next(): EarPhrase? {
        if (isOver) {
            phrase = null
            return null
        }
        shown++
        val due = comeBack.values.filter { it.from <= shown && it.phrase.label != previous }.minByOrNull { it.by }
        val p = due?.phrase ?: choose()
        comeBack.remove(p.label)
        phrase = p
        previous = p.label
        answering = false
        notesShown = false
        missedThis = false
        count = 0
        return p
    }

    private fun choose(): EarPhrase {
        repeat(100) {
            val p = EarLevels.phrase(level, random)
            if (p.label != previous) return p
        }
        error("No new phrase at level $level")
    }

    /** The phrase has finished playing at [nowMs]: the answer starts. */
    fun listened(nowMs: Long) {
        if (phrase == null) return
        answering = true
        listenedAtMs = nowMs
    }

    /** Replay: the phrase plays again and the answer starts again; not a miss. */
    fun replay() {
        if (phrase == null) return
        replays++
        answering = false
        count = 0
    }

    /** Show notes: the phrase is shown on a staff until it is played right, and counts as a miss. */
    fun showNotes() {
        if (phrase == null) return
        notesShown = true
        missedThis = true
    }

    /** A key went down at [nowMs]. */
    fun onPlayed(
        pitch: Int,
        nowMs: Long,
    ): EarAnswer {
        val p = phrase ?: return EarAnswer.Ignored
        if (!answering) return EarAnswer.Ignored
        if (pitch != p.pitches[count]) {
            missedThis = true
            count = 0
            return EarAnswer.Wrong(pitch)
        }
        count++
        if (count < p.notes.size) return EarAnswer.Progress(count)
        return answer(p, nowMs)
    }

    private fun answer(
        p: EarPhrase,
        nowMs: Long,
    ): EarAnswer.Right {
        phrase = null
        answering = false
        answered++
        val ms = (nowMs - listenedAtMs).coerceAtLeast(0)
        times += ms
        val first = !missedThis
        if (first) {
            rightFirstTry++
        } else {
            comeBack[p.label] = Recall(p, from = shown + 2 + random.nextInt(2), by = shown + 3)
        }
        outcomes += first
        val change =
            when {
                streak >= STREAK_UP && level < EarLevels.MAX -> 1
                outcomes.takeLast(RECENT).count { !it } >= MISSES_DOWN && level > 1 -> -1
                else -> 0
            }
        if (change != 0) {
            level += change
            outcomes.clear()
        }
        return EarAnswer.Right(p, ms, first, change)
    }

    /** The set as saved. */
    fun record(finishedAtMs: Long) =
        EarRecord(
            finishedAtMs = finishedAtMs,
            answered = answered,
            rightFirstTry = rightFirstTry,
            replays = replays,
            medianMs = NoteDrill.median(times),
            startLevel = startLevel,
            endLevel = level,
        )

    companion object {
        const val PHRASES = 10
        const val STREAK_UP = 3
        const val RECENT = 4
        const val MISSES_DOWN = 2

        /** Quarter notes at 90 bpm. */
        const val BEAT_MS = 60_000.0 / 90
    }
}

/** One finished Play it back set, as saved for its profile. */
data class EarRecord(
    val finishedAtMs: Long,
    val answered: Int,
    val rightFirstTry: Int,
    val replays: Int,
    /** null when nothing was answered. */
    val medianMs: Long?,
    val startLevel: Int,
    val endLevel: Int,
)

/** `ear-<profile>.json`: every Play it back set of one profile, newest first. */
object EarFile {
    const val VERSION = 1

    fun encode(sets: List<EarRecord>): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "sets" to JsonArray(sets.sortedByDescending { it.finishedAtMs }.map(::toJson)),
            ),
        ).toString()

    /** The sets in [text], newest first; throws [IllegalArgumentException] if it is not an ear file of this version. A set that cannot be read is left out. */
    fun decode(text: String): List<EarRecord> {
        val sets =
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                require(root.getValue("version").jsonPrimitive.int == VERSION) { "Unknown ear file version" }
                root.getValue("sets").jsonArray
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Not an ear file", e)
            }
        return sets.mapNotNull(::fromJson).sortedByDescending { it.finishedAtMs }
    }

    private fun toJson(s: EarRecord) =
        JsonObject(
            mapOf(
                "finishedAt" to JsonPrimitive(s.finishedAtMs),
                "answered" to JsonPrimitive(s.answered),
                "rightFirstTry" to JsonPrimitive(s.rightFirstTry),
                "replays" to JsonPrimitive(s.replays),
                "medianMs" to (s.medianMs?.let(::JsonPrimitive) ?: JsonNull),
                "startLevel" to JsonPrimitive(s.startLevel),
                "endLevel" to JsonPrimitive(s.endLevel),
            ),
        )

    private fun fromJson(json: JsonElement): EarRecord? =
        try {
            val o = json.jsonObject

            fun int(key: String) = o.getValue(key).jsonPrimitive.int
            val answered = int("answered")
            val right = int("rightFirstTry")
            val levels = 1..EarLevels.MAX
            val median = o["medianMs"]?.takeIf { it != JsonNull }?.jsonPrimitive?.long
            require(answered >= 0 && right in 0..answered && int("replays") >= 0 && int("startLevel") in levels && int("endLevel") in levels)
            require(median == null || median >= 0)
            EarRecord(
                finishedAtMs = o.getValue("finishedAt").jsonPrimitive.long,
                answered = answered,
                rightFirstTry = right,
                replays = int("replays"),
                medianMs = median,
                startLevel = int("startLevel"),
                endLevel = int("endLevel"),
            )
        } catch (e: Exception) {
            null
        }
}
