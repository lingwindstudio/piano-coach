package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pianocoach.practice.Rhythm
import pianocoach.practice.Section
import pianocoach.practice.TempoGrade
import pianocoach.practice.TempoSession
import java.io.File

/** AN44 (ux.md "Rhythm practice") on the real screen: the rhythm tapped on one key of the fake piano. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RhythmJourneyTest {
    @get:Rule val compose = createComposeRule()

    private fun FakePianoRig.advanceTo(t: Long) {
        while (now < t) {
            val step = minOf(AppCore.TEMPO_TICK_MS, t - now)
            now += step
            scope.advanceTimeBy(step)
        }
        scope.runCurrent()
    }

    private fun rig() =
        FakePianoRig(compose, ReadyBackend(fixtureScore("twinkle"), File(fixturesDir, "verovio/twinkle.page1.svg").readText()))

    @Test
    fun rhythmTappedOnOneKeyIsGradedReportedPerMeasureAndSavedWithoutStars() {
        val rig = rig()
        rig.now = 1000
        rig.core.setSection(Section(1, 4))
        rig.settle()
        rig.connect()
        rig.core.setTempoLadder(true)
        rig.settle()

        compose.onNodeWithTag("settingsChip").performClick()
        rig.settle()
        compose.onNodeWithTag("practice-more-settings").performScrollTo().performClick()
        rig.settle()
        compose
            .onNodeWithTag("practice-rhythm")
            .performScrollTo()
            .assertIsOff()
            .performClick()
        rig.settle()
        compose.onNodeWithTag("practice-rhythm").assertIsOn()
        compose.onNodeWithTag("practice-ladder").performScrollTo().assertIsOff()
        rig.closeSheet()
        val ui = rig.core.ui.value
        assertEquals(PracticeMode.TEMPO, ui.mode)
        assertFalse(ui.tempoLadder)
        compose.onNodeWithTag("settingsChip").assertTextEquals("Rhythm · 100 % · m. 1–4")
        compose.onNodeWithTag("rhythmHint").assertTextEquals("Tap the rhythm on any key")

        val ready = rig.core.tempo.view.value!!
        val events = rig.core.sectionEvents()
        val plan = TempoSession(Rhythm.events(events), null, ready.bpm, 100)
        compose.onNodeWithTag("tempoStart").performClick()
        rig.settle()
        val start = rig.now

        // Every tap on the same key, far from the score's pitches: 1 early, 2 late, 4 missed, the rest on time,
        // and one extra tap in the widest gap between two windows.
        val key = 30
        val missed = 4
        val gap = (0 until events.size - 1).filter { it != missed && it + 1 != missed }.maxBy { plan.due[it + 1] - plan.due[it] }
        assertTrue("a gap with no open window", plan.due[gap + 1] - plan.due[gap] > 2 * TempoSession.WINDOW_MS + 100)
        val extraAt = start + ((plan.due[gap] + plan.due[gap + 1]) / 2).toLong()
        val taps =
            events.indices.filter { it != missed }.map { i ->
                start + plan.due[i].toLong() +
                    when (i) {
                        1 -> -150
                        2 -> 180
                        else -> 10
                    }
            } + extraAt
        for (at in taps.sorted()) {
            rig.advanceTo(at)
            rig.send(FakeStep(at, FakeStep.Type.ON, key, 80))
            rig.send(FakeStep(at + 80, FakeStep.Type.OFF, key))
        }
        rig.advanceTo(start + plan.due.last().toLong() + 1000)
        rig.settle()

        val report = rig.core.ui.value.tempoReport!!
        assertTrue(report.finished)
        val grades = report.grades.associate { it.event to it.grade }
        assertEquals(TempoGrade.EARLY, grades[1])
        assertEquals(TempoGrade.LATE, grades[2])
        assertEquals(TempoGrade.MISSED, grades[missed])
        assertEquals(events.size - 3, report.timing.onTime)
        assertEquals(1, report.wrongNoteCount)
        compose.onNodeWithTag("tempoReport").assertIsDisplayed()
        compose.onNodeWithTag("timingCounts").assertTextContains("On time ${events.size - 3} · early 1 · late 1 · missed 1")
        compose.onNodeWithTag("extraTaps").assertTextEquals("Extra taps 1")
        compose.onNodeWithTag("bestNote").assertDoesNotExist()
        val rows = rig.core.rhythmRows()!!
        assertEquals(1, rows.sumOf { it.extraTaps })
        val extraRow = rows.indexOfFirst { it.extraTaps == 1 }
        compose.onNodeWithTag("rowExtra:$extraRow").performScrollTo().assertTextEquals("+1 extra")
        compose.onNodeWithTag("beatMark:1").performScrollTo().performTouchInput { longClick() }
        rig.settle()
        compose.onNodeWithTag("beatDetail").assertTextContains("early (-150 ms)", substring = true)
        compose.onNodeWithTag("beatMark:$missed").assertContentDescriptionContains("missed", substring = true)
        rig.shot("rhythm-report")

        val saved =
            rig.core.history.value
                .single()
        assertTrue(saved.rhythm)
        assertEquals(0, saved.stars)
        assertNull(saved.measureMistakes)
        assertEquals(100, saved.tempoPercent)
        assertTrue(
            "not recorded as a take",
            rig.core.takes.value.takes
                .isEmpty(),
        )
        rig.close()
    }

    @Test
    fun choosingWaitModeOrTheLadderTurnsRhythmOff() {
        val rig = rig()
        rig.now = 1000
        rig.settle()
        rig.core.setRhythm(true)
        rig.settle()
        assertEquals(PracticeMode.TEMPO, rig.core.ui.value.mode)
        rig.core.setMode(PracticeMode.WAIT)
        rig.settle()
        assertFalse(rig.core.ui.value.rhythm)
        compose.onNodeWithTag("rhythmHint").assertDoesNotExist()
        rig.core.setRhythm(true)
        rig.core.setTempoLadder(true)
        rig.settle()
        assertFalse("the ladder turns rhythm off", rig.core.ui.value.rhythm)
        rig.close()
    }
}
