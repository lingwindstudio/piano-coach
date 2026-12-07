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

/** One finished note reading set, as saved for its profile. [misses] counts per [DrillPrompt.label]. */
data class DrillRecord(
    val finishedAtMs: Long,
    val answered: Int,
    val rightFirstTry: Int,
    /** null when nothing was answered. */
    val medianMs: Long?,
    val startLevel: Int,
    val endLevel: Int,
    val misses: Map<String, Int> = emptyMap(),
) {
    /** Right at the first try out of answered, rounded; 0 when nothing was answered. */
    val accuracyPercent: Int get() = if (answered == 0) 0 else Math.round(100.0 * rightFirstTry / answered).toInt()

    /** The notes missed most, most first, then by name. */
    fun mostMissed(limit: Int = 3): List<Pair<String, Int>> =
        misses.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(limit)
            .map { it.key to it.value }
}

/** `drills-<profile>.json`: every set of one profile, newest first. */
object DrillFile {
    const val VERSION = 1

    fun encode(sets: List<DrillRecord>): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "sets" to JsonArray(sets.sortedByDescending { it.finishedAtMs }.map(::toJson)),
            ),
        ).toString()

    /** The sets in [text], newest first; throws [IllegalArgumentException] if it is not a drills file of this version. A set that cannot be read is left out. */
    fun decode(text: String): List<DrillRecord> {
        val sets =
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                require(root.getValue("version").jsonPrimitive.int == VERSION) { "Unknown drills version" }
                root.getValue("sets").jsonArray
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Not a drills file", e)
            }
        return sets.mapNotNull(::fromJson).sortedByDescending { it.finishedAtMs }
    }

    /** Earlier misses of a profile per note, so they come back more in the next set. */
    fun weakNotes(sets: List<DrillRecord>): Map<String, Int> {
        val all = mutableMapOf<String, Int>()
        sets.take(RECENT_SETS).forEach { s -> s.misses.forEach { (k, v) -> all.merge(k, v, Int::plus) } }
        return all
    }

    /** The sets whose misses still weigh on the next set. */
    const val RECENT_SETS = 5

    private fun toJson(s: DrillRecord) =
        JsonObject(
            mapOf(
                "finishedAt" to JsonPrimitive(s.finishedAtMs),
                "answered" to JsonPrimitive(s.answered),
                "rightFirstTry" to JsonPrimitive(s.rightFirstTry),
                "medianMs" to (s.medianMs?.let(::JsonPrimitive) ?: JsonNull),
                "startLevel" to JsonPrimitive(s.startLevel),
                "endLevel" to JsonPrimitive(s.endLevel),
                "misses" to JsonObject(s.misses.toSortedMap().mapValues { JsonPrimitive(it.value) }),
            ),
        )

    private fun fromJson(json: JsonElement): DrillRecord? =
        try {
            val o = json.jsonObject

            fun int(key: String) = o.getValue(key).jsonPrimitive.int
            val answered = int("answered")
            val right = int("rightFirstTry")
            val levels = 1..DrillLevels.MAX
            require(answered >= 0 && right in 0..answered && int("startLevel") in levels && int("endLevel") in levels)
            DrillRecord(
                finishedAtMs = o.getValue("finishedAt").jsonPrimitive.long,
                answered = answered,
                rightFirstTry = right,
                medianMs = o["medianMs"]?.takeIf { it != JsonNull }?.jsonPrimitive?.long,
                startLevel = int("startLevel"),
                endLevel = int("endLevel"),
                misses = o["misses"]?.jsonObject?.mapValues { it.value.jsonPrimitive.int }?.filterValues { it > 0 } ?: emptyMap(),
            )
        } catch (e: Exception) {
            null
        }
}
