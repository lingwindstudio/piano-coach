package pianocoach.score

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScalesTest {
    // The fingering of one octave going up, from docs/ux.md "Scales", per key label (right hand, left hand).
    private val oneOctaveUp =
        mapOf(
            "C" to ("12312345" to "54321321"),
            "G" to ("12312345" to "54321321"),
            "D" to ("12312345" to "54321321"),
            "A" to ("12312345" to "54321321"),
            "E" to ("12312345" to "54321321"),
            "B" to ("12312345" to "43214321"),
            "F♯" to ("23412312" to "43213214"),
            "D♭" to ("23123412" to "32143213"),
            "A♭" to ("34123123" to "32143213"),
            "E♭" to ("31234123" to "32143213"),
            "B♭" to ("41231234" to "32143213"),
            "F" to ("12341234" to "54321321"),
            "a" to ("12312345" to "54321321"),
            "e" to ("12312345" to "54321321"),
            "b" to ("12312345" to "43214321"),
            "f♯" to ("34123123" to "43213214"),
            "c♯" to ("34123123" to "32143213"),
            "g♯" to ("34123123" to "32143213"),
            "e♭" to ("31234123" to "21432132"),
            "b♭" to ("41231234" to "21321432"),
            "f" to ("12341234" to "54321321"),
            "c" to ("12312345" to "54321321"),
            "g" to ("12312345" to "54321321"),
            "d" to ("12312345" to "54321321"),
        )

    @Test
    fun theGridHasTwelveMajorsThenTwelveMinorsInCircleOfFifthsOrder() {
        assertEquals("C G D A E B F♯ D♭ A♭ E♭ B♭ F", Scales.MAJORS.joinToString(" ") { it.label })
        assertEquals("a e b f♯ c♯ g♯ e♭ b♭ f c g d", Scales.MINORS.joinToString(" ") { it.label })
        assertEquals(
            24,
            Scales.ALL
                .map { it.slug }
                .toSet()
                .size,
        )
    }

    @Test
    fun everyKeyIsSpelledOneLetterPerDegreeWithItsIntervals() {
        for (key in Scales.ALL) {
            for (octaves in 1..2) {
                for (hand in ScaleHand.values()) {
                    val notes = Scales.notes(key, hand, octaves)
                    val up = notes.take(7 * octaves + 1)
                    assertEquals(15 + 14 * (octaves - 1), notes.size)
                    assertEquals(up.dropLast(1).reversed(), notes.drop(7 * octaves + 1))
                    val steps = up.zipWithNext { a, b -> b.midi - a.midi }
                    val pattern = if (key.mode == ScaleMode.MAJOR) "2212221" else "2122131"
                    assertEquals("$key $hand", pattern.repeat(octaves), steps.joinToString(""))
                    up.zipWithNext { a, b -> assertEquals("$key", ("CDEFGABC".indexOf(a.step) + 1) % 7, "CDEFGAB".indexOf(b.step)) }
                    assertEquals(key.step, up.first().step)
                    assertEquals(key.alter, up.first().alter)
                    val tonicOctave = if (hand == ScaleHand.RIGHT) 4 else 3
                    assertEquals(tonicOctave, up.first().octave)
                    assertTrue(up.first().midi in 12 * (tonicOctave + 1) until 12 * (tonicOctave + 2))
                }
            }
        }
    }

    @Test
    fun harmonicMinorRaisesTheSeventhWithItsOwnSpelling() {
        fun seventh(label: String) = Scales.notes(Scales.MINORS.first { it.label == label }, ScaleHand.RIGHT, 1)[6]
        assertEquals(ScaleNote('G', 1, 5, 4), seventh("a"))
        assertEquals(ScaleNote('F', 2, 5, 2), seventh("g♯"))
        assertEquals(ScaleNote('D', 0, 5, 2), seventh("e♭"))
        val cFlat = Scales.notes(Scales.MINORS.first { it.label == "e♭" }, ScaleHand.RIGHT, 1)[5]
        assertEquals(ScaleNote('C', -1, 5, 1), cFlat)
        assertEquals(71, cFlat.midi)
    }

    @Test
    fun everyNoteHasTheStandardFingerGoingUpAndTheSameComingDown() {
        for (key in Scales.ALL) {
            val (right, left) = oneOctaveUp.getValue(key.label)
            for (octaves in 1..2) {
                // Two octaves: the first octave without its top note, then the one-octave pattern; only the end
                // tonic takes the extra finger, the middle one plays as degree 1.
                fun expectedUp(hand: ScaleHand): String {
                    val one = if (hand == ScaleHand.RIGHT) right else left
                    if (octaves == 1) return one
                    return if (hand == ScaleHand.RIGHT) {
                        one.dropLast(1) + one.first() + one.drop(1)
                    } else {
                        one.dropLast(1) + one.last() + one.drop(1)
                    }
                }
                for (hand in ScaleHand.values()) {
                    val fingers = Scales.notes(key, hand, octaves).joinToString("") { it.finger.toString() }
                    val up = expectedUp(hand)
                    assertEquals("$key $hand $octaves", up + up.dropLast(1).reversed(), fingers)
                }
            }
        }
    }

    @Test
    fun theScoreReadsBackAsTheScaleInBothHandsWithItsRhythm() {
        for (key in Scales.ALL) {
            for (octaves in 1..2) {
                val score = PerformanceScore.parse(Scales.musicXml(key, octaves))!!
                val right = Scales.notes(key, ScaleHand.RIGHT, octaves)
                val left = Scales.notes(key, ScaleHand.LEFT, octaves)
                assertEquals(right.map { listOf(it.midi) }, score.events(HandSelection.RIGHT).map { it.pitches })
                assertEquals(left.map { listOf(it.midi) }, score.events(HandSelection.LEFT).map { it.pitches })
                val both = score.events(HandSelection.BOTH)
                assertEquals(right.indices.map { listOf(left[it].midi, right[it].midi) }, both.map { it.pitches })
                assertEquals(right.indices.map { it * 0.5 }, both.map { it.quarter })
                assertEquals(2 * octaves, score.measures.size)
                assertEquals(60.0, score.tempo, 0.0)
            }
        }
    }

    @Test
    fun theLastNoteLastsToTheEndOfItsMeasure() {
        assertEquals(List(14) { 1 } + 2, Scales.durations(15))
        assertEquals(List(28) { 1 } + 4, Scales.durations(29))
        val one = Scales.musicXml(Scales.MAJORS[0], 1)
        assertEquals(2, Regex("<type>quarter</type>").findAll(one).count())
        val two = Scales.musicXml(Scales.MAJORS[0], 2)
        assertEquals(2, Regex("<type>half</type>").findAll(two).count())
    }

    @Test
    fun accidentalsAppearWhereTheSignatureOrTheMeasureDoesNotGiveThePitch() {
        fun accidentals(label: String) =
            Regex("<accidental>([a-z-]+)</accidental>")
                .findAll(Scales.musicXml(Scales.ALL.first { it.label == label }, 1))
                .map { it.groupValues[1] }
                .toList()
        assertEquals(emptyList<String>(), accidentals("C"))
        assertEquals(emptyList<String>(), accidentals("D♭"))
        // Raised seventh once per hand per measure: up in measure 1, down again at the start of measure 2.
        assertEquals(List(4) { "sharp" }, accidentals("a"))
        assertEquals(List(4) { "double-sharp" }, accidentals("g♯"))
        assertEquals(List(4) { "natural" }, accidentals("e♭"))
        val xml = Scales.musicXml(Scales.MINORS.first { it.label == "e♭" }, 1)
        assertTrue(xml.contains("<key><fifths>-6</fifths></key>"))
    }

    @Test
    fun keySignaturesFollowTheSpec() {
        val sharps = "G D A E B F♯ e b f♯ c♯ g♯".split(' ')
        val flats = "F B♭ E♭ A♭ D♭ d g c f b♭ e♭".split(' ')
        for (key in Scales.ALL) {
            when (key.label) {
                in sharps -> assertTrue(key.label, key.fifths > 0)
                in flats -> assertTrue(key.label, key.fifths < 0)
                else -> assertEquals(key.label, 0, key.fifths)
            }
            val signature = Scales.signatureAlters(key.fifths)
            val tonic = Scales.notes(key, ScaleHand.RIGHT, 1)
            val diatonic = if (key.mode == ScaleMode.MAJOR) tonic.take(7) else tonic.take(6)
            diatonic.forEach { assertEquals("${key.label} ${it.step}", signature.getValue(it.step), it.alter) }
        }
    }

    @Test
    fun fingersAreWrittenAboveForTheRightHandAndBelowForTheLeft() {
        val xml = Scales.musicXml(Scales.MAJORS.first { it.label == "F♯" }, 1)
        val notes = xml.split("<note>").drop(1)
        assertEquals(30, notes.size)
        val right = notes.filter { "<staff>1</staff>" in it }
        val left = notes.filter { "<staff>2</staff>" in it }
        val finger = Regex("""<fingering placement="(\w+)">(\d)</fingering>""")
        assertEquals("234123121321432", right.joinToString("") { finger.find(it)!!.groupValues[2] })
        assertTrue(right.all { finger.find(it)!!.groupValues[1] == "above" })
        assertEquals("432132141231234", left.joinToString("") { finger.find(it)!!.groupValues[2] })
        assertTrue(left.all { finger.find(it)!!.groupValues[1] == "below" })
    }

    @Test
    fun idsAndTitlesRoundTrip() {
        val fs = Scales.MINORS.first { it.label == "f♯" }
        assertEquals("scale:fs-minor:2", Scales.id(fs, 2))
        assertEquals(fs to 2, Scales.parseId("scale:fs-minor:2"))
        assertEquals("F♯ minor scale (harmonic) · 2 octaves", Scales.title(fs, 2))
        assertEquals("D major scale", Scales.title(Scales.MAJORS[2], 1))
        assertTrue(Scales.musicXml(fs, 2).contains("<work-title>F♯ minor scale (harmonic) · 2 octaves</work-title>"))
        for (key in Scales.ALL) for (o in 1..2) assertEquals(key to o, Scales.parseId(Scales.id(key, o)))
        assertNull(Scales.parseId("scale:fs-minor:3"))
        assertNull(Scales.parseId("scale:hs-major:1"))
        assertNull(Scales.parseId("builtin:twinkle"))
    }
}
