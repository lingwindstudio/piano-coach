package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.playback.DemoPlayer
import io.github.lingshf.pianocoach.playback.DemoSchedule
import io.github.lingshf.pianocoach.playback.DemoStep
import io.github.lingshf.pianocoach.playback.Synth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import pianocoach.practice.Section
import pianocoach.score.ExpectedEventBuilder.MarkKind
import pianocoach.score.ExpectedEventBuilder.MeiIndex
import pianocoach.score.ExpectedEventBuilder.MeiMark
import pianocoach.score.ExpectedEventBuilder.MeiNote
import pianocoach.score.ExpectedEventBuilder.TimemapEntry
import pianocoach.score.HandSelection
import pianocoach.score.PerformanceScore

/** Demo and Listen play the score's pedal, dynamics and articulations (AN36); none of it is graded. */
class DemoExpressionTest {
    private val xml =
        """
        <score-partwise><part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>
        <part id="P1">
          <measure number="1"><attributes><divisions>1</divisions><time><beats>4</beats><beat-type>4</beat-type></time></attributes>
            <sound tempo="60"/>${notes(4)}</measure>
          <measure number="2">${notes(4)}</measure>
        </part></score-partwise>
        """.trimIndent()

    private fun notes(n: Int) = "<note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration></note>".repeat(n)

    private val ids = listOf("a1", "a2", "a3", "a4", "b1", "b2", "b3", "b4")
    private val pitches = ids.zip(listOf(60, 62, 64, 65, 67, 69, 71, 72)).toMap()

    /** Quarter notes at 60 BPM, so a quarter is a second. */
    private val timemap =
        ids.mapIndexed { i, id ->
            TimemapEntry(i.toDouble(), listOf(id), if (i < 4) "m1" else "m2", i * 1000.0, off = listOfNotNull(ids.getOrNull(i - 1)))
        } + TimemapEntry(8.0, emptyList(), null, 8000.0, off = listOf("b4"))

    private fun mei(
        marks: List<MeiMark>,
        articulations: Map<String, Set<String>> = emptyMap(),
    ) = MeiIndex(
        notes = ids.associateWith { MeiNote(1, if (it.startsWith("a")) "m1" else "m2", if (it.startsWith("a")) 1 else 2, false) },
        measureNumbers = mapOf("m1" to 1, "m2" to 2),
        measureOrder = listOf("m1", "m2"),
        marks = marks,
        meterUnits = mapOf("m1" to 4, "m2" to 4),
        articulations = articulations,
    )

    private fun schedule(
        mei: MeiIndex,
        section: Section? = null,
    ): List<DemoStep> {
        val p = PerformanceScore.parse(xml)!!
        return if (section == null) {
            DemoSchedule.build(timemap, mei, pitches, HandSelection.BOTH, p.measures, p.tempoMap)
        } else {
            DemoSchedule.build(timemap, mei, pitches, HandSelection.BOTH, p.measures, p.tempoMap, 1.0, section)
        }
    }

    private fun List<DemoStep>.velocities() = filter { it.on.isNotEmpty() }.associate { it.on.single() to it.velocities.single() }

    @Test
    fun unmarkedMusicPlaysAsBefore() {
        val steps = schedule(mei(emptyList()))
        assertEquals(pitches.values.associateWith { 80 }, steps.velocities())
        assertEquals(emptyList<Boolean>(), steps.flatMap { it.pedal })
    }

    @Test
    fun dynamicsHairpinsAccentsAndSforzandiSetTheVelocity() {
        val steps =
            schedule(
                mei(
                    listOf(
                        MeiMark(MarkKind.DYNAMIC, "m1", tstamp = 1.0, text = "p dolce"),
                        // From beat 2 to beat 4 (quarters 1 to 3), up to the f written at measure 2.
                        MeiMark(MarkKind.CRESCENDO, "m1", tstamp = 2.0, tstamp2 = "0m+4"),
                        MeiMark(MarkKind.DYNAMIC, "m2", tstamp = 1.0, text = "f"),
                        MeiMark(MarkKind.DYNAMIC, "m2", startId = "b3", text = "sfz"),
                        MeiMark(MarkKind.DYNAMIC, "m2", tstamp = 4.0, text = "fp"),
                    ),
                    articulations = mapOf("b2" to setOf("acc")),
                ),
            )
        assertEquals(
            mapOf(60 to 49, 62 to 49, 64 to 73, 65 to 96, 67 to 96, 69 to 116, 71 to 112, 72 to 96),
            steps.velocities(),
        )
    }

    @Test
    fun aHairpinWithoutATargetMovesOneStepAndHolds() {
        val steps =
            schedule(
                mei(
                    listOf(
                        MeiMark(MarkKind.DYNAMIC, "m1", tstamp = 1.0, text = "mf"),
                        MeiMark(MarkKind.DIMINUENDO, "m1", startId = "a1", endId = "a3"),
                    ),
                ),
            )
        assertEquals(listOf(80, 72, 64, 64, 64, 64, 64, 64), steps.filter { it.on.isNotEmpty() }.map { it.velocities.single() })
    }

    private fun hairpins(vararg marks: MeiMark) =
        schedule(mei(listOf(MeiMark(MarkKind.DYNAMIC, "m1", tstamp = 1.0, text = "mf")) + marks))
            .filter { it.on.isNotEmpty() }
            .map { it.velocities.single() }

    @Test
    fun aFollowingHairpinStartsFromTheLevelThePreviousOneLeft() {
        // #257 R1: adjacent, crescendo over quarters 0 to 2 (80 to 96), diminuendo over 4 to 6 (96 to 80).
        assertEquals(
            listOf(80, 88, 96, 96, 96, 88, 80, 80),
            hairpins(
                MeiMark(MarkKind.CRESCENDO, "m1", tstamp = 1.0, tstamp2 = "0m+3"),
                MeiMark(MarkKind.DIMINUENDO, "m2", tstamp = 1.0, tstamp2 = "0m+3"),
            ),
        )
        // Separated, with held music between: the diminuendo over 5 to 7 still starts at 96.
        assertEquals(
            listOf(80, 88, 96, 96, 96, 96, 88, 80),
            hairpins(
                MeiMark(MarkKind.CRESCENDO, "m1", tstamp = 1.0, tstamp2 = "0m+3"),
                MeiMark(MarkKind.DIMINUENDO, "m2", tstamp = 2.0, tstamp2 = "0m+4"),
            ),
        )
        // A level written since resets it: crescendo over 0 to 1, p at 4, then the diminuendo goes 49 to 33.
        assertEquals(
            listOf(80, 96, 96, 96, 49, 41, 33, 33),
            hairpins(
                MeiMark(MarkKind.CRESCENDO, "m1", tstamp = 1.0, tstamp2 = "0m+2"),
                MeiMark(MarkKind.DYNAMIC, "m2", tstamp = 1.0, text = "p"),
                MeiMark(MarkKind.DIMINUENDO, "m2", tstamp = 1.0, tstamp2 = "0m+3"),
            ),
        )
    }

    @Test
    fun staccatoShortensTheNote() {
        val steps = schedule(mei(emptyList(), mapOf("a2" to setOf("stacc"), "a3" to setOf("stacciss"))))
        assertEquals(1500L, steps.single { 62 in it.off }.atMs)
        assertEquals(2250L, steps.single { 64 in it.off }.atMs)
        assertEquals(4000L, steps.single { 65 in it.off }.atMs)
    }

    private val pedalMarks =
        listOf(
            MeiMark(MarkKind.PEDAL_DOWN, "m1", tstamp = 1.0),
            MeiMark(MarkKind.PEDAL_CHANGE, "m1", startId = "a3"),
            MeiMark(MarkKind.PEDAL_UP, "m2", tstamp = 3.5),
        )

    @Test
    fun thePedalIsPressedAndReleasedWhereItIsWritten() {
        val steps = schedule(mei(pedalMarks))
        assertEquals(
            listOf(0L to listOf(true), 2000L to listOf(false, true), 6500L to listOf(false)),
            steps.filter { it.pedal.isNotEmpty() }.map { it.atMs to it.pedal },
        )
        // A step of its own between two notes: nothing is struck then.
        assertEquals(emptyList<Int>(), steps.single { it.atMs == 6500L }.on)
    }

    @Test
    fun aSectionStartingWithThePedalDownStartsWithItDown() {
        val steps = schedule(mei(pedalMarks), Section(2, 2))
        assertEquals(listOf(0L to listOf(true), 2500L to listOf(false)), steps.filter { it.pedal.isNotEmpty() }.map { it.atMs to it.pedal })
        assertEquals(67, steps.first().on.single())
    }

    @Test
    fun thePedalIsPlayedWhicheverHandsAreSelected() {
        val p = PerformanceScore.parse(xml)!!
        // Measure 1 for the right hand, measure 2 for the left.
        val mei = mei(pedalMarks).let { m -> m.copy(notes = m.notes.mapValues { (id, n) -> if (id.startsWith("b")) n.copy(staff = 2) else n }) }

        fun pedals(hands: HandSelection) =
            DemoSchedule.build(timemap, mei, pitches, hands, p.measures, p.tempoMap).filter { it.pedal.isNotEmpty() }.map { it.atMs to it.pedal }
        assertEquals(listOf(0L to listOf(true), 2000L to listOf(false, true), 6500L to listOf(false)), pedals(HandSelection.RIGHT))
        assertEquals(listOf(0L to listOf(true), 2500L to listOf(false)), pedals(HandSelection.LEFT))
    }

    @Test
    fun thePlayerReleasesThenMovesThePedalThenStrikesAtTheStepsVelocities() {
        val calls = mutableListOf<String>()
        val synth =
            object : Synth {
                override fun start(): String? = null

                override fun stop() {}

                override fun noteOn(
                    pitch: Int,
                    velocity: Int,
                ) {
                    calls += "on $pitch $velocity"
                }

                override fun noteOff(pitch: Int) {
                    calls += "off $pitch"
                }

                override fun sustain(down: Boolean) {
                    calls += "pedal $down"
                }

                override fun allNotesOff() {
                    calls += "all off"
                }
            }
        val steps =
            listOf(
                DemoStep(0, on = listOf(60, 64), off = emptyList(), sounding = emptySet(), velocities = listOf(49, 112), pedal = listOf(true)),
                DemoStep(1, on = listOf(62), off = listOf(60, 64), sounding = emptySet(), pedal = listOf(false, true)),
            )
        runBlocking { DemoPlayer(synth).play(steps) { _, _ -> } }
        assertEquals(
            listOf("pedal true", "on 60 49", "on 64 112", "off 60", "off 64", "pedal false", "pedal true", "on 62 80", "all off"),
            calls,
        )
    }
}
