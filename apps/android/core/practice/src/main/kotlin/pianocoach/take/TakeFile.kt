package pianocoach.take

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import pianocoach.practice.Section
import pianocoach.score.HandSelection

/** The takes of one profile and piece, newest first. Each event is `[timeMs, kind, value]`, plus the velocity for "on". */
object TakeFile {
    const val VERSION = 1

    fun encode(takes: List<Take>): String =
        JsonObject(
            mapOf(
                "version" to JsonPrimitive(VERSION),
                "takes" to JsonArray(takes.sortedByDescending { it.recordedAtMs }.map(::toJson)),
            ),
        ).toString()

    /** Throws [IllegalArgumentException] if [text] is not a takes file of this version; a take that cannot be read is left out. */
    fun decode(text: String): List<Take> {
        val takes =
            try {
                val root = Json.parseToJsonElement(text).jsonObject
                require(root.getValue("version").jsonPrimitive.int == VERSION) { "Unknown takes version" }
                root.getValue("takes").jsonArray
            } catch (e: IllegalArgumentException) {
                throw e
            } catch (e: Exception) {
                throw IllegalArgumentException("Not a takes file", e)
            }
        return takes.mapNotNull(::fromJson).sortedByDescending { it.recordedAtMs }
    }

    private fun toJson(t: Take) =
        JsonObject(
            mapOf(
                "id" to JsonPrimitive(t.id),
                "scoreId" to JsonPrimitive(t.scoreId),
                "recordedAt" to JsonPrimitive(t.recordedAtMs),
                "hands" to JsonPrimitive(t.hands.name),
                "section" to (
                    t.section?.let {
                        JsonArray(listOf(it.from, it.to, it.fromOccurrence).map(::JsonPrimitive))
                    } ?: JsonNull
                ),
                "tempoPercent" to (t.tempoPercent?.let(::JsonPrimitive) ?: JsonNull),
                "accuracy" to JsonPrimitive(t.accuracyPercent),
                "kept" to JsonPrimitive(t.kept),
                "performance" to JsonPrimitive(t.performance),
                "events" to
                    JsonArray(
                        t.events.map { e ->
                            JsonArray(
                                listOfNotNull(
                                    JsonPrimitive(e.timeMs),
                                    JsonPrimitive(e.kind.wire),
                                    JsonPrimitive(e.value),
                                    e.velocity.takeIf { e.kind == TakeEventKind.ON }?.let(::JsonPrimitive),
                                ),
                            )
                        },
                    ),
            ),
        )

    private fun fromJson(json: JsonElement): Take? =
        try {
            val o = json.jsonObject

            fun p(key: String) = o.getValue(key).jsonPrimitive
            val section = o["section"]?.takeIf { it != JsonNull }?.jsonArray?.map { it.jsonPrimitive.int }
            Take(
                id = p("id").content,
                scoreId = p("scoreId").content,
                recordedAtMs = p("recordedAt").long,
                hands = HandSelection.valueOf(p("hands").content),
                section = section?.let { Section(it[0], it[1], it.getOrElse(2) { 1 }) },
                tempoPercent = o["tempoPercent"]?.takeIf { it != JsonNull }?.jsonPrimitive?.int,
                accuracyPercent = p("accuracy").int.also { require(it in 0..100) },
                kept = p("kept").boolean,
                performance = o["performance"]?.jsonPrimitive?.boolean ?: false,
                events =
                    o
                        .getValue("events")
                        .jsonArray
                        .map { a ->
                            val e = a.jsonArray
                            val kind = TakeEventKind.of(e[1].jsonPrimitive.content)
                            TakeEvent(e[0].jsonPrimitive.long, kind, e[2].jsonPrimitive.int, if (kind == TakeEventKind.ON) e[3].jsonPrimitive.int else 0)
                        }.also(::requireWellFormed),
            )
        } catch (e: Exception) {
            null
        }

    /** [Take]'s invariant: in time order from 0, every ON closed by a later OFF, the pedal up at the end. */
    private fun requireWellFormed(events: List<TakeEvent>) {
        val down = HashMap<Int, Int>()
        var last = 0L
        var pedal = 0
        for (e in events) {
            require(e.timeMs >= last)
            last = e.timeMs
            when (e.kind) {
                TakeEventKind.ON -> {
                    require(e.value in 0..127 && e.velocity in 1..127)
                    down.merge(e.value, 1, Int::plus)
                }
                TakeEventKind.OFF -> {
                    val n = down[e.value] ?: throw IllegalArgumentException("OFF without ON")
                    if (n == 1) down.remove(e.value) else down[e.value] = n - 1
                }
                TakeEventKind.PEDAL -> {
                    require(e.value in 0..127)
                    pedal = e.value
                }
                TakeEventKind.CURSOR -> require(e.value >= 0)
            }
        }
        require(down.isEmpty() && pedal == 0)
    }
}
