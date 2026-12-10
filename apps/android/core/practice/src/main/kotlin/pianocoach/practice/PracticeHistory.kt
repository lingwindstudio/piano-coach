package pianocoach.practice

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import pianocoach.score.HandSelection
import kotlin.math.roundToLong

/** Tempo-mode grade counts of a saved run (R6). */
data class TimingCounts(
    val onTime: Int,
    val early: Int,
    val late: Int,
    val missed: Int,
)

/**
 * One finished practice session as kept on the device (AN10). [section] null = the whole score.
 * A tempo-mode run has its [tempoPercent] and [timing] set; it is one pass, clean with no wrong
 * notes, and has no goal ([goal] 0).
 */
data class HistoryEntry(
    val id: String,
    val scoreId: String,
    val scoreTitle: String,
    val hands: HandSelection,
    val section: Section?,
    val goal: Int,
    val passes: Int,
    val cleanPasses: Int,
    val goalReached: Boolean,
    val accuracy: Double,
    val wrongNotes: Int,
    /** When the session finished, epoch milliseconds. */
    val finishedAtMs: Long,
    /** Practice time without pauses, as in the report. */
    val durationMs: Long,
    /** Stars earned (R9). */
    val stars: Int = Stars.forLegacy(accuracy, passes),
    val tempoPercent: Int? = null,
    val timing: TimingCounts? = null,
    /** Wrong notes per written measure, ascending (R10.2); null for a session saved without them. */
    val measureMistakes: List<MeasureErrors>? = null,
    /** Set for a tempo ladder session (R11.7), whose passes, counts and stars cover all its finished passes. */
    val ladder: LadderRecord? = null,
    /** Set for a chunked session (R12.8), whose counts cover every pass of every step. */
    val chunks: ChunksRecord? = null,
    /** Set for a hands-in-turn session (R13.7), saved with both hands; counts cover every pass of every stage. */
    val handsInTurn: HandsRecord? = null,
    /** A rhythm practice run (ux.md "Rhythm practice"): no stars, no measure mistakes, not a section best. */
    val rhythm: Boolean = false,
    /** A tempo-mode session on a scale (ux.md "Scales"): its evenness in ms, else null. */
    val evenness: Int? = null,
    /** A performance (ux.md "Performance"): the whole piece once, both hands, in tempo mode. */
    val performance: Boolean = false,
    /** The id of the performance's take (P17), if one was recorded. */
    val takeId: String? = null,
) {
    val tempo: Boolean get() = tempoPercent != null
}

/** The best accuracy for one section and hand selection of a score. */
data class SectionBest(
    val section: Section?,
    val hands: HandSelection,
    val best: HistoryEntry,
    val sessions: Int,
)

/**
 * Practice history (AN10): finished reports only, kept on the device and never uploaded. Free of
 * Android so the rules are unit tested; the app only reads and writes the file.
 */
object PracticeHistory {
    const val MAX_ENTRIES = 1000
    private const val VERSION = 1

    /**
     * The entry for a finished [report] or, when the player [stopped] it, for a partial one with at
     * least one completed pass (R4.4; its counts include the pass under way, R9.1); otherwise null.
     */
    fun entry(
        id: String,
        scoreId: String,
        scoreTitle: String,
        hands: HandSelection,
        section: Section?,
        goal: Int,
        report: PracticeReport,
        finishedAtMs: Long,
        stopped: Boolean = false,
    ): HistoryEntry? {
        if (!report.finished && !(stopped && report.passes.isNotEmpty())) return null
        return HistoryEntry(
            id = id,
            scoreId = scoreId,
            scoreTitle = scoreTitle,
            hands = hands,
            section = section,
            goal = goal,
            passes = report.passes.size,
            cleanPasses = report.passes.count { it.clean },
            goalReached = report.goalReached,
            accuracy = report.accuracy,
            wrongNotes = report.wrongNoteCount,
            finishedAtMs = finishedAtMs,
            durationMs = report.elapsedMs,
            stars = Stars.of(report),
            measureMistakes = report.measureErrors.sortedBy { it.measure },
        )
    }

    /** The entry for a finished tempo-mode [report] (one run, clean with no wrong notes), or null if it has not finished. */
    fun tempoEntry(
        id: String,
        scoreId: String,
        scoreTitle: String,
        hands: HandSelection,
        section: Section?,
        tempoPercent: Int,
        report: TempoReport,
        finishedAtMs: Long,
    ): HistoryEntry? {
        if (!report.finished) return null
        val t = report.timing
        return HistoryEntry(
            id = id,
            scoreId = scoreId,
            scoreTitle = scoreTitle,
            hands = hands,
            section = section,
            goal = 0,
            passes = 1,
            cleanPasses = if (report.wrongNoteCount == 0) 1 else 0,
            goalReached = false,
            accuracy = report.accuracy,
            wrongNotes = report.wrongNoteCount,
            finishedAtMs = finishedAtMs,
            durationMs = report.elapsedMs.roundToLong(),
            stars = Stars.of(report),
            tempoPercent = tempoPercent,
            timing = TimingCounts(t.onTime, t.early, t.late, t.missed),
            measureMistakes = report.measureErrors.sortedBy { it.measure },
        )
    }

    /**
     * The entry for a finished rhythm practice [report] (ux.md "Rhythm practice"): a tempo entry marked
     * [HistoryEntry.rhythm] with no stars and no measure mistakes, since only the timing was graded.
     */
    fun rhythmEntry(
        id: String,
        scoreId: String,
        scoreTitle: String,
        hands: HandSelection,
        section: Section?,
        tempoPercent: Int,
        report: TempoReport,
        finishedAtMs: Long,
    ): HistoryEntry? =
        tempoEntry(id, scoreId, scoreTitle, hands, section, tempoPercent, report, finishedAtMs)
            ?.copy(stars = 0, measureMistakes = null, rhythm = true)

    /**
     * The entry for a finished performance [report] (ux.md "Performance"): a tempo entry of the whole piece with both
     * hands, marked [HistoryEntry.performance], with its take's id; null if it has not finished.
     */
    fun performanceEntry(
        id: String,
        scoreId: String,
        scoreTitle: String,
        tempoPercent: Int,
        report: TempoReport,
        finishedAtMs: Long,
        takeId: String?,
    ): HistoryEntry? =
        tempoEntry(id, scoreId, scoreTitle, HandSelection.BOTH, null, tempoPercent, report, finishedAtMs)
            ?.copy(performance = true, takeId = takeId)

    /**
     * A tempo ladder session (R11.7) over its finished [passes]: counts, timing and measure errors summed,
     * stars by R9 tempo mode over all passes together; null before the first finished pass.
     */
    fun ladderEntry(
        id: String,
        scoreId: String,
        scoreTitle: String,
        hands: HandSelection,
        section: Section?,
        ladder: LadderRecord,
        passes: List<TempoReport>,
        finishedAtMs: Long,
    ): HistoryEntry? {
        val done = passes.filter { it.finished }
        if (done.isEmpty()) return null
        val total = done.sumOf { it.totalEvents }
        val firstTry = done.sumOf { it.firstTryEvents }
        return HistoryEntry(
            id = id,
            scoreId = scoreId,
            scoreTitle = scoreTitle,
            hands = hands,
            section = section,
            goal = 0,
            passes = done.size,
            cleanPasses = done.count { TempoLadder.clean(it.wrongNoteCount, it.timing.missed) },
            goalReached = ladder.complete,
            accuracy = done.sumOf { it.completedEvents }.let { if (it == 0) 1.0 else firstTry.toDouble() / it },
            wrongNotes = done.sumOf { it.wrongNoteCount },
            finishedAtMs = finishedAtMs,
            durationMs = done.sumOf { it.elapsedMs }.roundToLong(),
            stars = Stars.forTempo(total, firstTry, true),
            tempoPercent = ladder.target,
            timing =
                TimingCounts(
                    done.sumOf { it.timing.onTime },
                    done.sumOf { it.timing.early },
                    done.sumOf { it.timing.late },
                    done.sumOf { it.timing.missed },
                ),
            measureMistakes =
                done
                    .flatMap { it.measureErrors }
                    .groupBy { it.measure }
                    .map { (m, e) -> MeasureErrors(m, e.sumOf { it.errors }) }
                    .sortedBy { it.measure },
            ladder = ladder,
        )
    }

    /** [entries] plus [entry]; only the newest [MAX_ENTRIES] are kept. */
    fun add(
        entries: List<HistoryEntry>,
        entry: HistoryEntry,
    ): List<HistoryEntry> = newestFirst(entries.filter { it.id != entry.id } + entry).take(MAX_ENTRIES)

    /** The profile's best stars on one score (R9.4): the most any saved session earned, with any hands, section or mode. */
    fun bestStars(
        entries: List<HistoryEntry>,
        scoreId: String,
    ): Int = entries.filter { it.scoreId == scoreId }.maxOfOrNull { it.stars } ?: 0

    /** The sessions of one score, newest first. */
    fun forScore(
        entries: List<HistoryEntry>,
        scoreId: String,
    ): List<HistoryEntry> = newestFirst(entries.filter { it.scoreId == scoreId })

    /**
     * Best accuracy per section and hand selection of one score (rhythm runs left out), whole score first, then by the
     * first measure. On equal accuracy the earlier session is the best.
     */
    fun bestBySection(
        entries: List<HistoryEntry>,
        scoreId: String,
    ): List<SectionBest> =
        entries
            .filter { it.scoreId == scoreId && !it.rhythm }
            .groupBy { it.section to it.hands }
            .map { (key, group) ->
                val best = group.sortedWith(compareByDescending<HistoryEntry> { it.accuracy }.thenBy { it.finishedAtMs }).first()
                SectionBest(key.first, key.second, best, group.size)
            }.sortedWith(
                compareBy<SectionBest>(
                    { it.section != null },
                    { it.section?.from ?: 0 },
                    { it.section?.fromOccurrence ?: 0 },
                    { it.section?.to ?: 0 },
                    { it.hands.ordinal },
                ),
            )

    private fun newestFirst(entries: List<HistoryEntry>) = entries.sortedWith(compareByDescending<HistoryEntry> { it.finishedAtMs }.thenBy { it.id })

    fun encode(entries: List<HistoryEntry>): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "entries" to JsonArray(entries.map(::toJson)),
            ),
        ).toString()

    /** The entries in [text]; throws [IllegalArgumentException] if it is not a history file. */
    fun decode(text: String): List<HistoryEntry> =
        try {
            val root = Json.parseToJsonElement(text).jsonObject
            require(root.getValue("version").jsonPrimitive.int == VERSION) { "Unknown history version" }
            root.getValue("entries").jsonArray.map { fromJson(it.jsonObject) }
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (e: Exception) {
            throw IllegalArgumentException("Not a practice history file", e)
        }

    private fun toJson(e: HistoryEntry) =
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(e.id),
                "scoreId" to JsonPrimitive(e.scoreId),
                "scoreTitle" to JsonPrimitive(e.scoreTitle),
                "hands" to JsonPrimitive(e.hands.name),
                "section" to
                    (
                        e.section?.let {
                            JsonArray(
                                listOfNotNull(
                                    JsonPrimitive(it.from),
                                    JsonPrimitive(it.to),
                                    it.fromOccurrence
                                        .takeIf { o ->
                                            o != 1
                                        }?.let(::JsonPrimitive),
                                ),
                            )
                        }
                            ?: JsonNull
                    ),
                "goal" to JsonPrimitive(e.goal),
                "passes" to JsonPrimitive(e.passes),
                "cleanPasses" to JsonPrimitive(e.cleanPasses),
                "goalReached" to JsonPrimitive(e.goalReached),
                "accuracy" to JsonPrimitive(e.accuracy),
                "wrongNotes" to JsonPrimitive(e.wrongNotes),
                "finishedAtMs" to JsonPrimitive(e.finishedAtMs),
                "durationMs" to JsonPrimitive(e.durationMs),
                "stars" to JsonPrimitive(e.stars),
            ) +
                listOfNotNull(
                    e.tempoPercent?.let { "tempoPercent" to JsonPrimitive(it) },
                    e.timing?.let {
                        "timing" to JsonArray(listOf(it.onTime, it.early, it.late, it.missed).map(::JsonPrimitive))
                    },
                    e.measureMistakes?.let { list ->
                        "measureMistakes" to
                            JsonArray(
                                list.map { JsonObject(mapOf("measure" to JsonPrimitive(it.measure), "count" to JsonPrimitive(it.errors))) },
                            )
                    },
                    e.ladder?.let { "ladder" to ladderJson(it) },
                    e.chunks?.let { "chunks" to chunksJson(it) },
                    e.handsInTurn?.let { "handsInTurn" to handsJson(it) },
                    ("rhythm" to JsonPrimitive(true)).takeIf { e.rhythm },
                    e.evenness?.let { "evenness" to JsonPrimitive(it) },
                    ("performance" to JsonPrimitive(true)).takeIf { e.performance },
                    e.takeId?.let { "takeId" to JsonPrimitive(it) },
                ),
        )

    private fun fromJson(o: JsonObject): HistoryEntry {
        fun p(key: String) = o.getValue(key).jsonPrimitive
        val section = o["section"]?.takeIf { it != JsonNull }?.jsonArray
        val accuracy = p("accuracy").double
        val passes = p("passes").int
        return HistoryEntry(
            id = p("id").content,
            scoreId = p("scoreId").content,
            scoreTitle = p("scoreTitle").content,
            hands = HandSelection.valueOf(p("hands").content),
            section = section?.let { Section(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int, it.getOrNull(2)?.jsonPrimitive?.int ?: 1) },
            goal = p("goal").int,
            passes = passes,
            cleanPasses = p("cleanPasses").int,
            goalReached = p("goalReached").boolean,
            accuracy = accuracy,
            wrongNotes = p("wrongNotes").int,
            finishedAtMs = p("finishedAtMs").long,
            durationMs = p("durationMs").long,
            // Sessions saved before stars (AN17) are rated from their accuracy.
            stars = o["stars"]?.jsonPrimitive?.int?.coerceIn(0, Stars.MAX) ?: Stars.forLegacy(accuracy, passes),
            tempoPercent = o["tempoPercent"]?.jsonPrimitive?.int,
            timing =
                o["timing"]?.jsonArray?.map { it.jsonPrimitive.int }?.let {
                    require(it.size == 4) { "Bad timing counts" }
                    TimingCounts(it[0], it[1], it[2], it[3])
                },
            measureMistakes =
                o["measureMistakes"]?.jsonArray?.map {
                    val m = it.jsonObject
                    MeasureErrors(m.getValue("measure").jsonPrimitive.int, m.getValue("count").jsonPrimitive.int)
                },
            ladder = o["ladder"]?.takeIf { it != JsonNull }?.let { ladderFromJson(it.jsonObject) },
            chunks = o["chunks"]?.takeIf { it != JsonNull }?.let { chunksFromJson(it.jsonObject) },
            handsInTurn = o["handsInTurn"]?.takeIf { it != JsonNull }?.let { handsFromJson(it.jsonObject) },
            rhythm = o["rhythm"]?.jsonPrimitive?.boolean ?: false,
            evenness = o["evenness"]?.jsonPrimitive?.int,
            performance = o["performance"]?.jsonPrimitive?.boolean ?: false,
            takeId = o["takeId"]?.takeIf { it != JsonNull }?.jsonPrimitive?.content,
        )
    }

    /** A ladder record in the shared `ladder` shape (R11.7). */
    fun ladderJson(l: LadderRecord) =
        JsonObject(
            mapOf(
                "target" to JsonPrimitive(l.target),
                "steps" to
                    JsonArray(
                        l.steps.map {
                            JsonObject(
                                mapOf(
                                    "step" to JsonPrimitive(it.step),
                                    "percent" to JsonPrimitive(it.percent),
                                    "passes" to JsonPrimitive(it.passes),
                                    "cleanPasses" to JsonPrimitive(it.cleanPasses),
                                ),
                            )
                        },
                    ),
                "reached" to (l.reached?.let(::JsonPrimitive) ?: JsonNull),
                "complete" to JsonPrimitive(l.complete),
                "endStep" to JsonPrimitive(l.endStep),
            ),
        )

    fun ladderFromJson(o: JsonObject): LadderRecord {
        fun i(
            obj: JsonObject,
            k: String,
        ) = obj.getValue(k).jsonPrimitive.int
        val steps =
            o.getValue("steps").jsonArray.map {
                val s = it.jsonObject
                LadderStep(i(s, "step"), i(s, "percent"), i(s, "passes"), i(s, "cleanPasses"))
            }
        return LadderRecord(
            target = i(o, "target"),
            steps = steps,
            reached = o["reached"]?.takeIf { it != JsonNull }?.jsonPrimitive?.int,
            complete = o.getValue("complete").jsonPrimitive.boolean,
            // Saved before endStep (#156): the last visited step.
            endStep = (o["endStep"]?.jsonPrimitive?.int ?: steps.lastOrNull()?.step ?: 1).coerceIn(1, TempoLadder.STEPS.size),
        )
    }

    /** A chunked session's record in the shared `chunks` shape (R12.8). */
    fun chunksJson(c: ChunksRecord) =
        JsonObject(
            mapOf(
                "steps" to
                    JsonArray(
                        c.steps.map {
                            JsonObject(
                                mapOf(
                                    "step" to JsonPrimitive(it.step),
                                    "from" to JsonPrimitive(it.from),
                                    "to" to JsonPrimitive(it.to),
                                    "passes" to JsonPrimitive(it.passes),
                                    "cleanPasses" to JsonPrimitive(it.cleanPasses),
                                ),
                            )
                        },
                    ),
                "completed" to JsonPrimitive(c.completed),
            ),
        )

    fun chunksFromJson(o: JsonObject): ChunksRecord =
        ChunksRecord(
            o.getValue("steps").jsonArray.map {
                val s = it.jsonObject

                fun i(k: String) = s.getValue(k).jsonPrimitive.int
                ChunkVisit(i("step"), i("from"), i("to"), i("passes"), i("cleanPasses"))
            },
            o.getValue("completed").jsonPrimitive.boolean,
        )

    /** A hands-in-turn session's record in the shared `handsInTurn` shape (R13.7). */
    fun handsJson(h: HandsRecord) =
        JsonObject(
            mapOf(
                "stages" to
                    JsonArray(
                        h.stages.map {
                            JsonObject(
                                mapOf(
                                    "stage" to JsonPrimitive(it.stage),
                                    "hands" to JsonPrimitive(it.hands.name.lowercase()),
                                    "passes" to JsonPrimitive(it.passes),
                                    "cleanPasses" to JsonPrimitive(it.cleanPasses),
                                ),
                            )
                        },
                    ),
                "completed" to JsonPrimitive(h.completed),
            ),
        )

    fun handsFromJson(o: JsonObject): HandsRecord =
        HandsRecord(
            o.getValue("stages").jsonArray.map {
                val s = it.jsonObject

                fun i(k: String) = s.getValue(k).jsonPrimitive.int
                HandsVisit(
                    i("stage"),
                    HandSelection.valueOf(
                        s
                            .getValue("hands")
                            .jsonPrimitive.content
                            .uppercase(),
                    ),
                    i("passes"),
                    i("cleanPasses"),
                )
            },
            o.getValue("completed").jsonPrimitive.boolean,
        )
}
