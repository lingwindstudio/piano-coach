package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** P20 on the real screens (ux.md "Performance"): Perform from the piece, Begin, play on the fake piano, End or lose the piano. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PerformanceJourneyTest {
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
        FakePianoRig(
            compose,
            ReadyBackend(fixtureScore("twinkle"), File(fixturesDir, "verovio/twinkle.page1.svg").readText()),
        ).also {
            it.now = 1000
            it.settle()
            it.connect()
            it.core.navigate(Screen.DETAIL)
            it.settle()
        }

    /** Plays the events as they fall due until [until] is false; a wrong note before the first one. */
    private fun FakePianoRig.playWhile(until: () -> Boolean) {
        var wrong = true
        repeat(100_000) {
            if (!until()) return
            val v = core.tempo.view.value!!
            val due = v.nextDueMs
            if (v.next != null && due != null && v.songMs >= due + 20) {
                if (wrong) {
                    send(FakeStep(now, FakeStep.Type.ON, 30, 80))
                    send(FakeStep(now, FakeStep.Type.OFF, 30))
                    wrong = false
                }
                v.nextEvent!!.pitches.forEach { send(FakeStep(now, FakeStep.Type.ON, it, 80)) }
                v.nextEvent!!.pitches.forEach { send(FakeStep(now, FakeStep.Type.OFF, it)) }
            }
            advanceTo(now + AppCore.TEMPO_TICK_MS)
        }
        error("still playing")
    }

    @Test
    fun aPerformancePlayedToTheEndIsReportedAndListedInHistory() {
        val rig = rig()
        compose.onNodeWithTag("detail-perform").performClick()
        rig.settle()
        compose.onNodeWithTag("performanceLine").assertTextContains("Whole piece · both hands · 100 %", substring = true)
        compose.onNodeWithTag("settingsChip").assertDoesNotExist()
        compose.onNodeWithTag("pause").assertDoesNotExist()
        rig.shot("performance-1-ready")

        compose.onNodeWithTag("performanceBegin").performClick()
        rig.settle()
        compose.onNodeWithTag("performanceEnd").assertIsDisplayed()
        rig.playWhile { rig.core.ui.value.tempoReport == null }
        rig.settle()
        rig.shot("performance-2-report")

        compose.onNodeWithTag("tempoReport").assertIsDisplayed()
        compose.onNodeWithText("Performance").assertIsDisplayed()
        compose.onNodeWithTag("reportAgain").assertTextEquals("Perform again")
        val entry =
            rig.core.history.value
                .single()
        assertTrue(entry.performance)

        // History marks it; the take is sealed a moment after the end and then offers Play.
        rig.advanceTo(rig.now + AppCore.TAKE_SEAL_MS + 500)
        rig.settle()
        compose.onNodeWithTag("reportBack").performClick()
        rig.settle()
        assertNull(rig.core.ui.value.performance)
        rig.close()
    }

    @Test
    fun endIsConfirmedAndALostPianoStopsThePerformanceWithNothingSaved() {
        val rig = rig()
        compose.onNodeWithTag("detail-perform").performClick()
        rig.settle()
        compose.onNodeWithTag("performanceBegin").performClick()
        rig.settle()
        val start = rig.now
        rig.playWhile { rig.now < start + 4_000 }

        // End asks first; Keep playing carries on, the run never paused.
        compose.onNodeWithTag("performanceEnd").performClick()
        rig.settle()
        rig.shot("performance-3-end")
        compose.onNodeWithTag("performanceKeepPlaying").performClick()
        rig.settle()
        assertTrue(
            rig.core.ui.value.performance!!
                .begun,
        )
        assertEquals(
            false,
            rig.core.tempo.view.value!!
                .paused,
        )
        compose.onNodeWithTag("performanceEnd").performClick()
        rig.settle()
        compose.onNodeWithTag("performanceEndConfirm").performClick()
        rig.settle()
        compose.onNodeWithTag("performanceBegin").assertIsDisplayed()
        compose.onNodeWithTag("performanceStopped").assertDoesNotExist()

        compose.onNodeWithTag("performanceBegin").performClick()
        rig.settle()
        val again = rig.now
        rig.playWhile { rig.now < again + 4_000 }
        rig.piano.unplug()
        rig.settle()
        compose.onNodeWithTag("performanceStopped").assertIsDisplayed()
        compose.onNodeWithTag("performanceBegin").assertIsDisplayed()
        rig.shot("performance-4-stopped")

        rig.advanceTo(rig.now + AppCore.TAKE_SEAL_MS + 4_000)
        rig.settle()
        assertTrue(
            rig.core.history.value
                .isEmpty(),
        )
        assertTrue(
            rig.core.takes.value.takes
                .isEmpty(),
        )
        rig.close()
    }
}
