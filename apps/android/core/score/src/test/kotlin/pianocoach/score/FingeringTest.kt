package pianocoach.score

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/** docs/fingering.md (canonical since #190) against `fixtures/fingering`, plus Display fingering, Key notes and the user's marks. */
class FingeringTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "../../../fixtures")

    @Test
    fun suggestionsMatchTheSharedFixtures() {
        val files = File(fixtures, "fingering").listFiles()!!.filter { it.name.endsWith(".json") }.sortedBy { it.name }
        assertTrue("no fingering fixtures", files.size >= 9)
        for (file in files) {
            val fixture = Json.parseToJsonElement(file.readText()).jsonObject
            val xml = File(fixtures, fixture.getValue("score").jsonPrimitive.content).readText()
            val expected =
                fixture.getValue("notes").jsonArray.map {
                    val n = it.jsonObject
                    "${n.getValue("index").jsonPrimitive.int} ${n.getValue("pitch").jsonPrimitive.content} " +
                        "${n.getValue("hand").jsonPrimitive.content} ${n.getValue("finger").jsonPrimitive.int}"
                }
            val actual = Fingering.suggest(xml).map { "${it.index} ${it.pitch} ${if (it.hand == FingerHand.RIGHT) "R" else "L"} ${it.finger}" }
            assertEquals(file.name, expected, actual)
        }
    }

    @Test
    fun theUserMarkThenTheScoreThenASuggestionIsShown() {
        var notes = notes(Fingering.decorate(PIECE, emptyMap(), show = true))
        assertEquals(Triple("1", "above", Fingering.SUGGESTION_COLOR), fingerOf(notes[0]))
        assertEquals(Triple("2", "above", null), fingerOf(notes[1]))
        assertEquals(Triple("5", "above", Fingering.SUGGESTION_COLOR), fingerOf(notes[2]))
        assertEquals(Triple("1", "below", Fingering.SUGGESTION_COLOR), fingerOf(notes[3]))
        val kids = children(notes[2])
        assertEquals("notations", kids[kids.indexOfFirst { it.tagName == "lyric" } - 1].tagName)

        val marks = mapOf(0 to FingerMark("C4", 2), 1 to FingerMark("E4", 0), 2 to FingerMark("A4", 4))
        notes = notes(Fingering.decorate(PIECE, marks, show = true))
        assertEquals(Triple("2", "above", null), fingerOf(notes[0]))
        assertEquals(Triple(null, null, null), fingerOf(notes[1]))
        assertTrue(children(notes[1]).none { it.tagName == "notations" })
        assertEquals(Triple("5", "above", Fingering.SUGGESTION_COLOR), fingerOf(notes[2]))
        val colors = Fingering.colors(Fingering.decorate(PIECE, marks, show = true))
        assertEquals(mapOf("pcn3" to Fingering.SUGGESTION_COLOR, "pcn4" to Fingering.SUGGESTION_COLOR), colors)
    }

    @Test
    fun keyNotesSuggestOnlyAtPhraseStartsRestsAndHandMoves() {
        // docs/fingering.md "Key notes" 1-4 and one outer tone per key event.
        val key = Fingering.keySuggestions(PHRASES).map { "${it.index} ${it.pitch} ${it.finger}" }
        // C4: first; E4: after the rest; C5: the hand shifts; D5: a slur starts; the chord: one tone, as the hand moves; C3: the left hand's first.
        assertEquals(listOf("0 C4 1", "6 E4 3", "8 C5 1", "9 D5 2", "12 G4 5", "13 C3 1"), key)
        assertEquals(13, Fingering.suggest(PHRASES).size)

        val notes = notes(Fingering.decorate(PIECE, emptyMap(), FingeringDisplay.KEY_NOTES))
        assertEquals(Triple("1", "above", Fingering.SUGGESTION_COLOR), fingerOf(notes[0]))
        assertEquals("the score's own stays", Triple("2", "above", null), fingerOf(notes[1]))
        assertEquals(Triple(null, null, null), fingerOf(notes[2]))
        assertEquals(Triple("1", "below", Fingering.SUGGESTION_COLOR), fingerOf(notes[3]))
        val marked = notes(Fingering.decorate(PIECE, mapOf(2 to FingerMark("G4", 4)), FingeringDisplay.KEY_NOTES))
        assertEquals("the user's mark stays", Triple("4", "above", null), fingerOf(marked[2]))
    }

    @Test
    fun anUnplayedCueNoteDoesNotFillTheHandsRest() {
        // docs/fingering.md Key notes 3: rests, grace notes and cue notes never sound.
        fun score(middle: String) =
            """<score-partwise><part-list><score-part id="P1"><part-name>P</part-name></score-part></part-list>
                <part id="P1"><measure number="1"><attributes><divisions>1</divisions></attributes>
                <note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration></note>
                $middle
                <note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration></note>
                </measure></part></score-partwise>"""
        val rest = score("<note><rest/><duration>2</duration></note>")
        val cue = score("<note><cue/><pitch><step>G</step><octave>4</octave></pitch><duration>2</duration></note>")
        assertEquals(listOf(0, 2), Fingering.keySuggestions(rest).map { it.index })
        assertEquals(listOf(0, 2), Fingering.keySuggestions(cue).map { it.index })
    }

    @Test
    fun anEventWithoutASuggestionDoesNotMoveTheThumb() {
        // docs/fingering.md Key notes 4: the thumb compares with the previous event that has a suggestion.
        val pitch = { step: String -> "<pitch><step>$step</step><octave>4</octave></pitch><duration>1</duration>" }
        val sixTones = listOf("C", "D", "E", "F", "G", "A").mapIndexed { i, step -> "<note>${if (i > 0) "<chord/>" else ""}${pitch(step)}</note>" }
        val xml =
            """<score-partwise><part-list><score-part id="P1"><part-name>P</part-name></score-part></part-list>
                <part id="P1"><measure number="1"><attributes><divisions>1</divisions></attributes>
                <note>${pitch("C")}</note>${sixTones.joinToString("")}<note>${pitch("C")}</note>
                </measure></part></score-partwise>"""
        assertEquals(listOf(0, 7), Fingering.suggest(xml).map { it.index })
        assertEquals(listOf(0), Fingering.keySuggestions(xml).map { it.index })
    }

    @Test
    fun aSharedOuterLetterPutsTheKeyNumberOnTheHigherPitchForTheRightAndTheLowerForTheLeft() {
        // docs/fingering.md outer note: C4 and C#4 share the outer letter; MIDI pitch breaks the tie.
        val note = { step: String, alter: Int, octave: Int, staff: Int, chord: Boolean ->
            "<note>${if (chord) "<chord/>" else ""}<pitch><step>$step</step>${if (alter != 0) "<alter>$alter</alter>" else ""}" +
                "<octave>$octave</octave></pitch><duration>4</duration><staff>$staff</staff></note>"
        }
        val xml =
            """<score-partwise><part-list><score-part id="P1"><part-name>P</part-name></score-part></part-list>
                <part id="P1"><measure number="1"><attributes><divisions>1</divisions><staves>2</staves></attributes>
                ${note("A", 0, 3, 1, false)}${note("C", 0, 4, 1, true)}${note("C", 1, 4, 1, true)}
                <backup><duration>4</duration></backup>
                ${note("C", 1, 3, 2, false)}${note("C", 0, 3, 2, true)}${note("E", 0, 3, 2, true)}
                </measure></part></score-partwise>"""
        assertEquals(listOf("C#4", "C3"), Fingering.keySuggestions(xml).map { it.pitch })
    }

    @Test
    fun theOuterNoteOfEachEventMatchesTheSharedLetterFixture() {
        // fixtures/fingering/outer/shared-letter.json, docs/fingering.md outer note.
        val fixtures = java.io.File(System.getProperty("fixtures.dir") ?: "../../../fixtures")
        val json =
            kotlinx.serialization.json.Json
                .parseToJsonElement(java.io.File(fixtures, "fingering/outer/shared-letter.json").readText())
                .jsonObject
        val xml = java.io.File(fixtures, json.getValue("score").jsonPrimitive.content).readText()
        val events = json.getValue("events").jsonArray.map { it.jsonObject }
        assertTrue(events.isNotEmpty())
        val outer = Fingering.outerNotes(xml)
        val suggested = Fingering.suggest(xml).associateBy { it.index }
        assertEquals(events.map { it.getValue("outer").jsonPrimitive.int }, outer)
        for (e in events) {
            val i = e.getValue("outer").jsonPrimitive.int
            val s = suggested.getValue(i)
            assertEquals("note $i", e.getValue("pitch").jsonPrimitive.content, s.pitch)
            assertEquals("note $i", if (e.getValue("hand").jsonPrimitive.content == "R") FingerHand.RIGHT else FingerHand.LEFT, s.hand)
        }
    }

    @Test
    fun turnedOffNoFingeringIsLeftAndNoteAndMeasureIdsStayTheSame() {
        val on = Fingering.decorate(PIECE, emptyMap(), show = true)
        val off = Fingering.decorate(PIECE, emptyMap(), show = false)
        assertTrue(!off.contains("<fingering"))
        val ids = notes(on).map { it.getAttribute("id") }
        assertEquals(listOf("pcn1", "pcn2", "pcn3", "pcn4", "pcn5"), ids)
        assertEquals(ids, notes(off).map { it.getAttribute("id") })
        assertEquals(listOf("m1", "pcm1"), elements(on, "measure").map { it.getAttribute("id") })
        assertEquals(listOf("m1", "pcm1"), elements(off, "measure").map { it.getAttribute("id") })
        assertEquals(FingeredNote(2, "G4", 5), Fingering.noteOf(on, "pcn3"))
        assertNull(Fingering.noteOf(off, "pcn3")!!.shown)
        assertNull(Fingering.noteOf(on, "nope"))
        assertNotNull(Fingering.noteOf(on, "pcn4"))
        assertNull(Fingering.noteOf(on, "pcn5"))
    }

    @Test
    fun marksAreKeptPerPieceAndUnusableOnesAreLeftOut() {
        val marks = FingerMarks.empty()
        marks.set("twinkle", 0, "C4", 2)
        marks.set("twinkle", 3, "G4", 0)
        marks.set("imported:a.musicxml", 1, "D5", 4)
        marks.set("imported:a.musicxml", 1, "D5", null)
        val back = FingerMarks.decode(marks.encode())
        assertEquals(mapOf(0 to FingerMark("C4", 2), 3 to FingerMark("G4", 0)), back.of("twinkle"))
        assertEquals(emptyMap<Int, FingerMark>(), back.of("imported:a.musicxml"))
        assertTrue("imported:a" !in marks.encode())

        val messy =
            """{"pieces": {"p": {"0": {"pitch": "C4", "finger": 9}, "x": {"pitch": "C4", "finger": 1}, "2": {"pitch": "E4", "finger": 3},
            |"3": [], "4": "C4", "5": null, "6": {"pitch": 1, "finger": 1}, "7": {"pitch": "C4", "finger": "1"}}, "q": []}}
            """.trimMargin()
        assertEquals(mapOf(2 to FingerMark("E4", 3)), FingerMarks.decode(messy).of("p"))
        assertEquals(emptyMap<Int, FingerMark>(), FingerMarks.decode(messy).of("q"))
        for (bad in listOf("[]", "\"marks\"", "{")) {
            assertTrue(bad, runCatching { FingerMarks.decode(bad) }.isFailure)
        }
    }

    private fun elements(
        xml: String,
        name: String,
    ): List<Element> {
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(xml.byteInputStream())
        val l = doc.getElementsByTagName(name)
        return (0 until l.length).map { l.item(it) as Element }
    }

    private fun notes(xml: String) = elements(xml, "note")

    private fun children(e: Element) = (0 until e.childNodes.length).mapNotNull { e.childNodes.item(it) as? Element }

    private fun fingerOf(note: Element): Triple<String?, String?, String?> {
        val l = note.getElementsByTagName("fingering")
        assertTrue(l.length <= 1)
        val f = l.item(0) as? Element ?: return Triple(null, null, null)
        return Triple(f.textContent, f.getAttribute("placement").ifEmpty { null }, f.getAttribute("color").ifEmpty { null })
    }

    private companion object {
        const val PIECE = """<score-partwise version="4.0"><part-list><score-part id="P1"><part-name>P</part-name></score-part></part-list>
<part id="P1"><measure number="1" id="m1"><attributes><divisions>1</divisions><time><beats>3</beats><beat-type>4</beat-type></time><staves>2</staves></attributes>
<note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>E</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff><notations><technical><fingering>2</fingering></technical></notations></note>
<note><pitch><step>G</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff><lyric><text>la</text></lyric></note>
<backup><duration>3</duration></backup>
<note><pitch><step>C</step><octave>3</octave></pitch><duration>3</duration><staff>2</staff></note>
</measure><measure number="2"><note><rest/><duration>3</duration></note></measure></part></score-partwise>"""

        const val PHRASES = """<score-partwise version="4.0"><part-list><score-part id="P1"><part-name>P</part-name></score-part></part-list>
<part id="P1"><measure number="1"><attributes><divisions>1</divisions><staves>2</staves></attributes>
<note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>D</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>E</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>F</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
</measure><measure number="2">
<note><pitch><step>G</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><rest/><duration>1</duration><staff>1</staff></note>
<note><pitch><step>E</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>F</step><octave>4</octave></pitch><duration>1</duration><staff>1</staff></note>
</measure><measure number="3">
<note><pitch><step>C</step><octave>5</octave></pitch><duration>1</duration><staff>1</staff></note>
<note><pitch><step>D</step><octave>5</octave></pitch><duration>1</duration><staff>1</staff><notations><slur type="start"/></notations></note>
<note><pitch><step>C</step><octave>4</octave></pitch><duration>2</duration><staff>1</staff></note>
<note><chord/><pitch><step>E</step><octave>4</octave></pitch><duration>2</duration><staff>1</staff></note>
<note><chord/><pitch><step>G</step><octave>4</octave></pitch><duration>2</duration><staff>1</staff></note>
<backup><duration>4</duration></backup>
<note><pitch><step>C</step><octave>3</octave></pitch><duration>4</duration><staff>2</staff></note>
</measure></part></score-partwise>"""
    }

    @Test
    fun suggestionsArePaintedOnTheirPage() {
        val svg =
            """<g id="a" class="fing" data-startid="#pcn1"><text>1</text></g><g id="b" class="fing" data-startid="#pcn2"></g>""" +
                """<g class="note" id="pcn1"></g>"""
        val out = Fingering.colorSvg(svg, mapOf("pcn1" to Fingering.SUGGESTION_COLOR, "pcn3" to "#000000"))
        assertEquals(
            """<g id="a" class="fing" data-startid="#pcn1" fill="#8C8C8C" color="#8C8C8C"><text>1</text></g>""" +
                """<g id="b" class="fing" data-startid="#pcn2"></g><g class="note" id="pcn1"></g>""",
            out,
        )
        assertEquals(svg, Fingering.colorSvg(svg, mapOf("pcn1" to "red\" onload=\"x")))
    }

    @Test
    fun paintingMatchesTheGroupPatternItReplaced() {
        // AN35: the scan by class gives what the earlier pattern over every <g> gave.
        val group = Regex("""<g\b[^>]*\bclass="fing"[^>]*>""")
        val startId = Regex("""\bdata-startid="#?([^"]+)"""")
        val colors = mapOf("n1" to "#123456", "n2" to "#ABCDEF", "n3" to "nope")

        fun before(svg: String) =
            group.replace(svg) { m ->
                val color =
                    startId
                        .find(m.value)
                        ?.groupValues
                        ?.get(1)
                        ?.let(colors::get)
                if (color == null || !Regex("#[0-9A-Fa-f]{6}").matches(color)) m.value else m.value.dropLast(1) + " fill=\"$color\" color=\"$color\">"
            }
        val pages =
            listOf(
                """<svg><g class="fing" data-startid="#n1"/><g data-startid="n2" id="x" class="fing"><text>2</text></g></svg>""",
                """<g\nclass="fing"\tdata-startid="#n2">""",
                """<gx class="fing" data-startid="#n1"><g class="fingx" data-startid="#n1"><g data-class="fing" data-startid="#n1">""",
                """<text>class="fing" data-startid="#n1"></text><g class="fing" data-startid="#n3"><g class="fing">""",
                """<g class="fing" data-startid="#n1">class="fing"<g id="a" class="fing" data-startid="#n9">class="fing"""",
                """no groups at all""",
            ) +
                File(fixtures, "verovio")
                    .listFiles { f ->
                        f.name.endsWith(".svg")
                    }!!
                    .map { it.readText().replace("class=\"note\"", "class=\"fing\" data-startid=\"#n1\"") }
        for (svg in pages) assertEquals(svg.take(60), before(svg), Fingering.colorSvg(svg, colors))
    }
}
