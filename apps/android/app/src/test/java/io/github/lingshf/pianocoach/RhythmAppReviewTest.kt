package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pianocoach.practice.Rhythm
import pianocoach.practice.Section
import pianocoach.practice.TempoResult
import pianocoach.practice.TempoSession
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RhythmAppReviewTest {
    @get:Rule val compose = createComposeRule()

    private fun rig(): FakePianoRig {
        val rig = FakePianoRig(compose, ReadyBackend(fixtureScore("twinkle"), File(fixturesDir, "verovio/twinkle.page1.svg").readText()))
        rig.now = 1000
        rig.connect()
        return rig
    }

    private fun FakePianoRig.advanceTo(at: Long) {
        while (now < at) {
            val step = minOf(AppCore.TEMPO_TICK_MS, at - now)
            now += step
            scope.advanceTimeBy(step)
            scope.runCurrent()
        }
    }

    @Test
    fun aRhythmSectionReportUsesOnlyThePlayedSectionForItsRowsAndGradeIndices() {
        val rig = rig()
        try {
            rig.core.setSection(Section(3, 4))
            rig.core.setRhythm(true)
            rig.settle()
            val events = Rhythm.events(rig.core.sectionEvents())
            assertEquals(listOf(3, 4), events.map { it.measure }.distinct())
            val ready = rig.core.tempo.view.value!!
            val plan = TempoSession(events, null, ready.bpm, ready.tempoPercent, ready.countInBeats)
            val start = rig.now
            rig.core.startTempo()
            rig.settle()
            for (due in plan.due) {
                val at = start + due.toLong() + 10
                rig.advanceTo(at)
                rig.send(FakeStep(at, FakeStep.Type.ON, 30, 80))
                rig.send(FakeStep(at + 50, FakeStep.Type.OFF, 30))
            }
            rig.advanceTo(start + plan.due.last().toLong() + 1000)
            rig.settle()
            val report = rig.core.ui.value.tempoReport!!
            assertTrue(report.finished)
            assertEquals(events.map { it.measure }, report.grades.map { it.measure })
            rig.shot("review-rhythm-section-3-4-report")
            assertEquals(
                "Only the played measures may be reported; report event indices are section-relative",
                listOf(3, 4),
                rig.core.rhythmRows()!!.map { it.measure },
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun whenTheRunningScreenPromisesAnyKeyAnArbitraryPitchIsActuallyATimedTap() {
        val rig = rig()
        try {
            rig.core.setSection(Section(1, 1))
            rig.core.setMode(PracticeMode.TEMPO)
            rig.settle()
            rig.core.startTempo()
            rig.settle()
            rig.core.setRhythm(true)
            rig.settle()
            compose.onNodeWithTag("rhythmHint").assertTextEquals("Tap the rhythm on any key")
            rig.shot("review-rhythm-live-setting-mismatch")
            // Author adaptation: turning rhythm on starts practice again, as choosing the mode does, so the plain
            // run under way ends and the any-key promise holds for the rhythm run started next.
            assertEquals(
                false,
                rig.core.tempo.view.value!!
                    .started,
            )
            val again = rig.core.tempo.view.value!!
            val first = rig.now + (again.countInBeats * again.beatMs).toLong()
            rig.core.startTempo()
            rig.settle()
            rig.advanceTo(first + 20)
            rig.send(FakeStep(rig.now, FakeStep.Type.ON, 30, 80))
            rig.settle()
            val actual = rig.core.tempo.view.value!!
            assertEquals(
                "The visible any-key promise must match the controller used by this running pass",
                TempoResult.ON_TIME,
                actual.lastResult,
            )
        } finally {
            rig.close()
        }
    }

    @Test
    fun deferringRhythmDuringALadderDoesNotSilentlyConvertItsNextPassToRhythm() {
        val rig = rig()
        try {
            rig.core.setSection(Section(1, 1))
            rig.core.setMode(PracticeMode.TEMPO)
            rig.core.setTempoLadder(true)
            rig.settle()
            val events = rig.core.sectionEvents()
            val ready = rig.core.tempo.view.value!!
            val plan = TempoSession(events, null, ready.bpm, ready.tempoPercent, ready.countInBeats)
            val start = rig.now
            rig.core.startTempo()
            rig.settle()
            rig.core.setRhythm(true)
            rig.settle()
            for ((i, event) in events.withIndex()) {
                val at = start + plan.due[i].toLong() + 10
                rig.advanceTo(at)
                for (pitch in event.pitches) rig.send(FakeStep(at, FakeStep.Type.ON, pitch, 80))
                for (pitch in event.pitches) rig.send(FakeStep(at + 50, FakeStep.Type.OFF, pitch))
            }
            rig.settle()
            // Either finish the old ladder before a new rhythm run, or keep its immutable normal-note setup.
            if (rig.core.ui.value.ladder != null) {
                val next = rig.core.tempo.view.value
                assertNotNull(next)
                assertEquals(
                    "A kept ladder must not grade a mapped rhythm pass toward its clean-pass progress",
                    events.first().pitches,
                    next!!.nextEvent!!.pitches,
                )
            } else {
                assertTrue(rig.core.ui.value.rhythm)
            }
        } finally {
            rig.close()
        }
    }
}
