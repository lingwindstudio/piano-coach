package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.history.IntervalStore
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.input.OutMessage
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.practice.IntervalController
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import pianocoach.drill.IntervalDrill
import pianocoach.drill.IntervalRecord
import java.io.File
import java.io.IOException

/** AN49: Intervals and chords on Home, its read rule, and a set answered on the fake piano. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class IntervalJourneyTest {
    @get:Rule val compose = createComposeRule()

    private val twinkle = fixtureScore("twinkle")

    private fun rig(screen: Screen) = FakePianoRig(compose, ReadyBackend(twinkle, File(fixturesDir, "verovio/twinkle.page1.svg").readText()), screen = screen)

    private class FlakyStore(
        var sets: List<IntervalRecord>,
    ) : IntervalStore {
        var failing = true
        var saves = 0

        override suspend fun load(): List<IntervalRecord> = if (failing) throw IOException("busy") else sets

        override suspend fun save(sets: List<IntervalRecord>) {
            saves++
            this.sets = sets
        }
    }

    @Test
    fun aFailedReadKeepsStartOffOffersTryAgainAndWritesNothing() {
        val rig = rig(Screen.HOME)
        val saved = IntervalRecord(9, 10, 8, 1, 1200, 3, 3)
        val store = FlakyStore(listOf(saved))
        rig.core.intervals.setStore(store, "p")
        rig.settle()
        assertEquals(HistoryRead.FAILED, rig.core.intervals.historyRead.value)

        compose.onNodeWithTag("startIntervals").assertDoesNotExist()
        compose.onNodeWithTag("intervalCardReadFailed").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("intervalCardRetry").performClick()
        rig.settle()
        assertEquals(HistoryRead.FAILED, rig.core.intervals.historyRead.value)

        // The screen itself shows the notice with Try again and Back, and no set starts.
        rig.core.startIntervals()
        rig.settle()
        assertEquals(Screen.INTERVALS, rig.core.ui.value.screen)
        compose.onNodeWithTag("intervalReadFailed").assertIsDisplayed()
        compose.onNodeWithTag("intervalReadFailedBack").assertIsDisplayed()
        assertFalse(rig.core.intervals.ui.value.running)
        compose.onNodeWithTag("intervalReadFailedBack").performClick()
        rig.settle()
        assertEquals(Screen.HOME, rig.core.ui.value.screen)

        store.failing = false
        compose.onNodeWithTag("intervalCardRetry").performScrollTo().performClick()
        rig.settle()
        assertEquals(HistoryRead.READY, rig.core.intervals.historyRead.value)
        assertFalse("Try again only reads", rig.core.intervals.ui.value.running)
        compose.onNodeWithTag("intervalCardRetry").assertDoesNotExist()
        compose
            .onNodeWithTag("startIntervals")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        rig.settle()
        assertEquals(Screen.INTERVALS, rig.core.ui.value.screen)
        assertTrue(rig.core.intervals.ui.value.running)
        assertEquals(3, rig.core.intervals.ui.value.level)
        assertEquals(0, store.saves)
    }

    @Test
    fun aSetHeardOnThePianoAnsweredOnItIsKeptForThatProfileOnly() {
        val rig = rig(Screen.PRACTICE)
        rig.connect()
        rig.core.navigate(Screen.HOME)
        rig.settle()
        compose
            .onNodeWithTag("startIntervals")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        rig.settle()
        assertEquals(Screen.INTERVALS, rig.core.ui.value.screen)

        var at = 0L

        fun press(pitches: List<Int>) {
            pitches.forEach { rig.send(FakeStep(at++, FakeStep.Type.ON, it, 80)) }
            pitches.forEach { rig.send(FakeStep(at++, FakeStep.Type.OFF, it)) }
        }

        fun hear(): List<Int> {
            compose.onNodeWithTag("intervalStatus").assertTextContains("Listen…")
            rig.scope.advanceTimeBy(IntervalController.LEAD_MS + 4_000)
            rig.settle()
            compose.onNodeWithTag("intervalStatus").assertTextContains("Your turn")
            val prompt = checkNotNull(rig.core.intervals.ui.value.prompt)
            // The prompt sounded on the piano (the demo output), not on this device.
            val ons =
                rig.piano.received.value
                    .filter { it.type == OutMessage.Type.ON }
                    .map { it.pitch }
            assertTrue("the prompt's notes were sent to the piano", ons.takeLast(prompt.pitches.size).sorted() == prompt.pitches.sorted())
            return prompt.pitches
        }

        val first = hear()
        assertTrue(rig.synth.played.isEmpty())
        // A wrong answer shows the key played; then the right one.
        val wrong = first.max() + 13
        press(listOf(wrong))
        assertEquals(wrong, rig.core.intervals.ui.value.feedback?.played)
        press(first)
        assertEquals(1, rig.core.intervals.ui.value.answered)
        repeat(IntervalDrill.PROMPTS - 1) {
            rig.scope.advanceTimeBy(IntervalController.RIGHT_MS + 1)
            rig.settle()
            press(hear())
        }
        rig.settle()
        compose.onNodeWithTag("intervalSummary").assertIsDisplayed()
        val set = rig.core.intervals.sets.value.single()
        assertEquals(10, set.answered)
        assertEquals(9, set.rightFirstTry)

        compose.onNodeWithTag("intervalBack").performClick()
        rig.settle()
        assertEquals(Screen.HOME, rig.core.ui.value.screen)
        compose.onNodeWithTag("intervalLast").performScrollTo().assertIsDisplayed()
        rig.core.navigate(Screen.HISTORY)
        rig.settle()
        compose.onNodeWithTag("historyIntervalAccuracy").assertIsDisplayed()
        assertEquals(1, compose.onAllNodesWithTag("historyIntervals").fetchSemanticsNodes().size)

        // Another profile has none of it.
        assertTrue(rig.core.addProfile("Mia", "cat"))
        rig.settle()
        val mia =
            rig.core.profiles.value.list!!
                .profiles
                .first { it.nickname == "Mia" }
        rig.core.selectProfile(mia.id)
        rig.settle()
        assertEquals(emptyList<IntervalRecord>(), rig.core.intervals.sets.value)
        rig.core.navigate(Screen.HOME)
        rig.settle()
        compose.onNodeWithTag("intervalLast").assertDoesNotExist()
        rig.close()
    }
}
