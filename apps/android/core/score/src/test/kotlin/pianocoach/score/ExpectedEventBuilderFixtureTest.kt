package pianocoach.score

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** R1 against the Verovio output and the expected events in the shared fixtures. */
class ExpectedEventBuilderFixtureTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "../../../fixtures")

    private fun scoreNames(): List<String> =
        File(fixtures, "expected").listFiles()!!.map { it.name.removeSuffix(".expected-events.json") }.sorted()

    @Test
    fun allScoresMatchExpectedEventsForEveryHandSelection() {
        val names = scoreNames()
        assertTrue("no fixtures found in $fixtures", names.isNotEmpty())
        for (name in names) {
            val timemap = File(fixtures, "verovio/$name.timemap.json").readText()
            val mei = ExpectedEventBuilder.parseMei(File(fixtures, "verovio/$name.mei").readText())
            val pitches = ExpectedEventBuilder.parsePitchMap(File(fixtures, "verovio/$name.pitches.json").readText())
            val expected = Json.parseToJsonElement(File(fixtures, "expected/$name.expected-events.json").readText()).jsonObject
            for (hands in HandSelection.entries) {
                val key = hands.name.lowercase()
                val want = expected.getValue(key).jsonArray.map { it.jsonObject.toEvent() }
                val got =
                    ExpectedEventBuilder
                        .build(ExpectedEventBuilder.parseTimemap(timemap), mei, hands) { pitches[it] }
                        .map { it.copy(noteIds = emptyList()) }
                assertEquals("$name/$key", want, got)
            }
        }
    }

    @Test
    fun meiPitchesAreVerovioPitchesForEveryFixtureNote() {
        val names = scoreNames()
        assertTrue(names.isNotEmpty())
        for (name in names) {
            val want = ExpectedEventBuilder.parsePitchMap(File(fixtures, "verovio/$name.pitches.json").readText())
            val got = ExpectedEventBuilder.parseMei(File(fixtures, "verovio/$name.mei").readText()).pitches
            assertEquals(name, want, got.filterKeys { it in want })
        }
    }

    @Test
    fun meiPitchFollowsVerovioPrecedence() {
        val mei =
            ExpectedEventBuilder.parseMei(
                """
                <mei xmlns="http://www.music-encoding.org/ns/mei"><music><body><mdiv><score><section>
                <measure xml:id="m1" n="1"><staff n="1"><layer n="1">
                <note xml:id="pnum" pname="c" oct="4" pnum="61"/>
                <note xml:id="ges" pname="c" oct="4" pname.ges="d" oct.ges="5"/>
                <note xml:id="child" pname="f" oct="4"><accid accid="s" accid.ges="n"/></note>
                <note xml:id="written" pname="b" oct="3"><accid accid="f"/></note>
                <note xml:id="attr" pname="e" oct="2" accid="x"/>
                <note xml:id="flat" pname="a" oct="4" accid.ges="ff"/>
                </layer></staff></measure></section></score></mdiv></body></music></mei>
                """.trimIndent(),
            )
        assertEquals(
            mapOf("pnum" to 61, "ges" to 74, "child" to 65, "written" to 58, "attr" to 42, "flat" to 67),
            mei.pitches,
        )
    }

    @Test
    fun aRepeatCopyTakesTheNearestWrittenNotesPitch() {
        // M0's #246 case: written foo (C4) and foo-rend1 (D4); Verovio's copy of foo-rend1 is foo-rend1-rend2.
        val mei = ExpectedEventBuilder.MeiIndex(emptyMap(), pitches = mapOf("foo" to 60, "foo-rend1" to 62))
        assertEquals(62, mei.pitchOf("foo-rend1-rend2"))
        assertEquals(62, mei.pitchOf("foo-rend1"))
        assertEquals(60, mei.pitchOf("foo-rend2"))
        assertEquals(60, mei.pitchOf("foo-rend2-rend3"))
        assertEquals(null, mei.pitchOf("bar-rend1"))
        assertEquals(null, mei.pitchOf("foo-rendx"))
    }

    @Test
    fun twoTiesEndingOnOneNoteMarkItOnce() {
        // Clair de lune's MEI ends two ties on goma0gm; the Windows playback map threw on that duplicate.
        val mei =
            ExpectedEventBuilder.parseMei(
                """
                <mei xmlns="http://www.music-encoding.org/ns/mei"><music><body><mdiv><score><section>
                <measure xml:id="m1" n="1"><staff n="1">
                <layer n="1"><note xml:id="a" pname="a" oct="4"/><note xml:id="goma0gm" pname="a" oct="4"/></layer>
                <layer n="2"><note xml:id="b" pname="a" oct="4"/></layer></staff>
                <tie startid="#a" endid="#goma0gm"/><tie startid="#b" endid="#goma0gm"/>
                </measure></section></score></mdiv></body></music></mei>
                """.trimIndent(),
            )
        assertEquals(setOf("goma0gm"), mei.notes.filterValues { it.tieEnd }.keys)
        assertEquals(69, mei.pitches["goma0gm"])
    }

    @Test
    fun keepsNoteIdsForHighlighting() {
        val name = scoreNames().first()
        val pitches = ExpectedEventBuilder.parsePitchMap(File(fixtures, "verovio/$name.pitches.json").readText())
        val events =
            ExpectedEventBuilder.build(
                File(fixtures, "verovio/$name.timemap.json").readText(),
                File(fixtures, "verovio/$name.mei").readText(),
                HandSelection.BOTH,
            ) { pitches[it] }
        assertTrue(events.all { e -> e.noteIds.isNotEmpty() && e.noteIds.all { it in pitches } })
    }

    @Test
    fun measureQuartersCoverEveryMeasureIncludingTheLast() {
        fun quarters(name: String) =
            ExpectedEventBuilder.measureQuarters(
                ExpectedEventBuilder.parseTimemap(File(fixtures, "verovio/$name.timemap.json").readText()),
                ExpectedEventBuilder.parseMei(File(fixtures, "verovio/$name.mei").readText()),
            )
        assertEquals((1..4).associateWith { 4.0 }, quarters("c-major-scale"))
        val minuet = quarters("minuet-in-g")
        assertEquals(8, minuet.size)
        assertEquals(setOf(3.0), minuet.values.toSet())
    }

    @Test
    fun markedTempoIsTheFirstTempoInTheTimemapOr120() {
        val c = ExpectedEventBuilder.parseTimemap(File(fixtures, "verovio/c-major-scale.timemap.json").readText())
        assertEquals(80.0, ExpectedEventBuilder.markedBpm(c), 0.0)
        assertEquals(120.0, ExpectedEventBuilder.markedBpm(c.map { it.copy(tempo = null) }), 0.0)
    }

    private fun JsonObject.toEvent() =
        ExpectedEvent(
            measure = getValue("measure").jsonPrimitive.int,
            beat = getValue("beat").jsonPrimitive.double,
            pitches = getValue("pitches").jsonArray.map { it.jsonPrimitive.int },
            quarter = getValue("quarter").jsonPrimitive.double,
        )
}
