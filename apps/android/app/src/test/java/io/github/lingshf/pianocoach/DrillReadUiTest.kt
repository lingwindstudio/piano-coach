package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.history.DrillStore
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.ui.Screen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import pianocoach.drill.DrillRecord
import java.io.File
import java.io.IOException

/** Windows #331/#336 rule on Android: a drill whose sets could not be read keeps Start off, with Try again and Back. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
class DrillReadUiTest {
    @get:Rule val compose = createComposeRule()

    private class FlakyStore(
        var sets: List<DrillRecord>,
    ) : DrillStore {
        var failing = true
        var saves = 0

        override suspend fun load(): List<DrillRecord> = if (failing) throw IOException("busy") else sets

        override suspend fun save(sets: List<DrillRecord>) {
            saves++
            this.sets = sets
        }
    }

    @Test
    fun findingKeysWaitsForItsSetsWithTryAgainAndBack() {
        val twinkle = fixtureScore("twinkle")
        val rig = FakePianoRig(compose, ReadyBackend(twinkle, File(fixturesDir, "verovio/twinkle.page1.svg").readText()), screen = Screen.HOME)
        val saved = DrillRecord(10, 4, 3, 900, 2, 3)
        val store = FlakyStore(listOf(saved))
        rig.core.keys.setStore(store, "p")
        rig.settle()
        assertEquals(HistoryRead.FAILED, rig.core.keys.historyRead.value)

        // Home: Start is off and Try again reads again (still failing).
        compose.onNodeWithTag("startKeys").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("keysReadFailed").assertIsDisplayed()
        compose.onNodeWithTag("keysRetryRead").performClick()
        rig.settle()
        compose.onNodeWithTag("startKeys").assertIsNotEnabled()

        // The drill screen itself never starts a level 1 set: the notice offers Try again and Back.
        rig.core.navigate(Screen.KEYS)
        rig.settle()
        compose.onNodeWithTag("drillReadFailed").assertIsDisplayed()
        assertFalse(rig.core.keys.ui.value.running)
        compose.onNodeWithTag("drillReadBack").performClick()
        rig.settle()
        assertEquals(Screen.HOME, rig.core.ui.value.screen)
        rig.core.navigate(Screen.KEYS)
        rig.settle()

        store.failing = false
        compose.onNodeWithTag("drillReadRetry").performClick()
        rig.settle()
        assertTrue(rig.core.keys.ui.value.running)
        assertEquals(3, rig.core.keys.ui.value.level)
        assertEquals(0, store.saves)
        assertEquals(listOf(saved), store.sets)

        rig.core.back()
        rig.settle()
        compose.onNodeWithTag("startKeys").performScrollTo().assertIsEnabled()
    }
}
