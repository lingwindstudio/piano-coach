package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.history.EarStore
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import pianocoach.drill.EarRecord
import java.io.File
import java.io.IOException

/** Play it back follows the drills' read rule on Home: after a failed read, Try again, not an enabled Start. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class EarReadUiTest {
    @get:Rule val compose = createComposeRule()

    private class FlakyStore(
        var sets: List<EarRecord>,
    ) : EarStore {
        var failing = true
        var saves = 0

        override suspend fun load(): List<EarRecord> = if (failing) throw IOException("busy") else sets

        override suspend fun save(sets: List<EarRecord>) {
            saves++
            this.sets = sets
        }
    }

    @Test
    fun homeOffersTryAgainUntilTheSetsAreRead() {
        val twinkle = fixtureScore("twinkle")
        val rig = FakePianoRig(compose, ReadyBackend(twinkle, File(fixturesDir, "verovio/twinkle.page1.svg").readText()), screen = Screen.HOME)
        val saved = EarRecord(9, 10, 7, 2, 1800, 2, 3)
        val store = FlakyStore(listOf(saved))
        rig.core.ear.setStore(store, "p")
        rig.settle()
        assertEquals(HistoryRead.FAILED, rig.core.ear.historyRead.value)

        compose.onNodeWithTag("startEar").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("earReadFailed").assertIsDisplayed()
        compose.onNodeWithTag("earRetryRead").performClick()
        rig.settle()
        assertEquals(HistoryRead.FAILED, rig.core.ear.historyRead.value)
        compose.onNodeWithTag("startEar").assertIsNotEnabled()
        assertEquals(0, store.saves)

        store.failing = false
        compose.onNodeWithTag("earRetryRead").performClick()
        rig.settle()
        assertEquals(HistoryRead.READY, rig.core.ear.historyRead.value)
        assertEquals(listOf(saved), rig.core.ear.sets.value)
        compose.onNodeWithTag("earRetryRead").assertDoesNotExist()
        compose
            .onNodeWithTag("startEar")
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        rig.settle()
        assertEquals(Screen.EAR, rig.core.ui.value.screen)
        assertTrue(rig.core.ear.ui.value.running)
        assertEquals(3, rig.core.ear.ui.value.level)
        assertEquals(0, store.saves)
    }
}
