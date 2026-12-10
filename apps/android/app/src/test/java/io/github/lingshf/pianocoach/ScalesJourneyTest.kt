package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.score.ScorePage
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import io.github.lingshf.pianocoach.ui.Screen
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
import pianocoach.score.Scales
import java.io.InputStream

/** AN47 (ux.md "Scales") on the real screens: open Scales, pick D major, two clean passes, stop, the report. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScalesJourneyTest {
    @get:Rule val compose = createComposeRule()

    /** A library of one piece; a scale loads as the C-major-scale fixture's events (Verovio does not run here). */
    private class ScaleBackend : ScoreBackend {
        val piece = fixtureScore("twinkle")
        private val scale = fixtureScore("c-major-scale")
        val loaded = mutableListOf<String>()

        override suspend fun listScores() = listOf(piece.info)

        override suspend fun load(info: ScoreInfo): LoadedScore {
            loaded += info.asset
            return if (Scales.isScale(info.asset)) LoadedScore(info, scale.timemap, scale.mei, scale.pitches) else piece
        }

        override suspend fun importScore(
            displayName: () -> String,
            open: () -> InputStream,
        ): ScoreInfo = error("not in this test")

        override suspend fun deleteScore(info: ScoreInfo) = error("not in this test")

        override suspend fun render(
            score: LoadedScore,
            widthDp: Int,
            heightDp: Int,
            scale: Int,
        ) = emptyList<ScorePage>()

        override suspend fun engraveMei(
            mei: String,
            scale: Int,
        ): String? = "<svg/>"
    }

    private fun FakePianoRig.advanceTo(t: Long) {
        while (now < t) {
            val step = minOf(AppCore.TEMPO_TICK_MS, t - now)
            now += step
            scope.advanceTimeBy(step)
        }
        scope.runCurrent()
    }

    /** Plays the current ladder pass cleanly, alternately [jitterMs] late and early. */
    private fun FakePianoRig.playPass(jitterMs: Long = 0) {
        var i = 0
        val pass =
            core.ui.value.ladder!!
                .pass
        while (core.ui.value.ladder
                ?.pass == pass
        ) {
            val v = core.tempo.view.value!!
            val offset = if (i++ % 2 == 0) jitterMs else -jitterMs
            val at = now + ((v.nextDueMs!! - v.songMs).toLong() + offset).coerceAtLeast(0)
            advanceTo(at)
            val pitches = v.nextEvent!!.pitches
            pitches.forEach { send(FakeStep(at, FakeStep.Type.ON, it, 80)) }
            pitches.forEach { send(FakeStep(at + 1, FakeStep.Type.OFF, it)) }
        }
    }

    @Test
    fun aScaleIsPractisedThroughTheLadderWithItsEvennessReportedSavedAndMarked() {
        val backend = ScaleBackend()
        val rig = FakePianoRig(compose, backend, screen = Screen.HOME)
        rig.now = 1000
        compose.onNodeWithTag("scalesLast").assertTextContains("every key", substring = true)
        compose.onNodeWithTag("chooseScale").performScrollTo().performClick()
        rig.settle()
        compose.onNodeWithTag("scalesScreen").assertIsDisplayed()
        compose.onNodeWithTag("scaleKey:d-major").assertContentDescriptionEquals("D major, not practised")
        rig.shot("scales-grid")

        compose.onNodeWithTag("scaleKey:d-major").performClick()
        rig.settle()
        val id = Scales.id(Scales.MAJORS.first { it.slug == "d-major" }, 1)
        assertEquals(
            id,
            rig.core.ui.value.selected!!
                .asset,
        )
        assertEquals(PracticeMode.TEMPO, rig.core.ui.value.mode)
        assertTrue("a scale never practised starts on the tempo ladder", rig.core.ui.value.tempoLadder)
        compose.onNodeWithTag("detail-facts").assertDoesNotExist()

        compose.onNodeWithTag("detail-start").performClick()
        rig.settle()
        assertEquals(Screen.PRACTICE, rig.core.ui.value.screen)
        rig.connect()
        compose.onNodeWithTag("tempoStart").performClick()
        rig.settle()
        rig.playPass(jitterMs = 20)
        rig.playPass(jitterMs = 20)
        val ladder = rig.core.ui.value.ladder!!
        assertEquals("two clean passes move the ladder up", 2, ladder.step)

        // Stop: pause the run and look at its report.
        rig.send(FakeStep(rig.now + 10, FakeStep.Type.PAUSE, 0))
        rig.settle()
        rig.menu("reportButton")
        val evenness = rig.core.reportEvenness()
        // Only the two finished passes count, not the paused third one.
        assertTrue("evenness $evenness", evenness!! in 15..25)
        compose.onNodeWithTag("evenness").assertTextEquals("Evenness ±$evenness ms")
        rig.shot("scales-report")
        compose.onNodeWithTag("reportClose").performClick()
        rig.settle()

        val saved =
            rig.core.history.value
                .filter { it.scoreId == id }
        assertTrue(saved.isNotEmpty())
        val last = saved.maxBy { it.finishedAtMs }
        assertNotNull(last.evenness)
        assertNotNull(last.ladder)

        rig.core.back()
        rig.settle()
        assertEquals(Screen.DETAIL, rig.core.ui.value.screen)
        compose.onNodeWithTag("detail-more").performClick()
        rig.settle()
        compose.onNodeWithTag("detail-history").performClick()
        rig.settle()
        compose.onNodeWithTag("sessionResult:${last.id}").assertTextContains("evenness ±${last.evenness} ms", substring = true)
        rig.shot("scales-history")
        compose.onNodeWithText("Close").performClick()
        rig.settle()

        compose.onNodeWithTag("detail-back").performClick()
        rig.settle()
        assertEquals(Screen.SCALES, rig.core.ui.value.screen)
        compose.onNodeWithTag("scaleKey:d-major").assertContentDescriptionEquals("D major, practised")
    }

    @Test
    fun theGridShowsAPractisedScaleAndHomeTheLastOne() {
        val rig = FakePianoRig(compose, ScaleBackend(), screen = Screen.HOME)
        val d = Scales.MAJORS.first { it.slug == "d-major" }
        rig.core.openScale(d)
        rig.settle()
        rig.now = 1000
        compose.onNodeWithTag("detail-start").performClick()
        rig.settle()
        rig.connect()
        compose.onNodeWithTag("tempoStart").performClick()
        rig.settle()
        rig.playPass()
        rig.core.navigate(Screen.HOME)
        rig.settle()
        compose.onNodeWithTag("scalesLast").assertTextEquals("D major · first step not reached yet")
        compose.onNodeWithTag("chooseScale").performScrollTo().performClick()
        rig.settle()
        compose.onNodeWithTag("scaleKey:d-major").assertContentDescriptionEquals("D major, practised")
        compose.onNodeWithTag("octaves-2").performClick()
        rig.settle()
        compose.onNodeWithTag("scaleKey:d-major").assertContentDescriptionEquals("D major, not practised")
    }
}
