package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.FileProfileStore
import io.github.lingshf.pianocoach.history.MemoryDrillStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.practice.DrillController
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pianocoach.drill.DrillRecord
import pianocoach.drill.KeyLevels
import pianocoach.input.KeyEvent
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import kotlin.random.Random

/** AN41: the keyboard geography drill in the drill controller, its own store and its place in the app. */
@OptIn(ExperimentalCoroutinesApi::class)
class KeyDrillControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun TestScope.keys(engraved: MutableList<String> = mutableListOf()) =
        DrillController(
            backgroundScope,
            {
                engraved += it
                "<svg/>"
            },
            { testScheduler.currentTime },
            { 1_000L + testScheduler.currentTime },
            { Random(3) },
            bank = KeyLevels,
        )

    private fun DrillController.press(pitch: Int) {
        onKey(KeyEvent.Played(pitch, 80, 0))
        onKey(KeyEvent.Released(pitch, 0))
    }

    @Test
    fun aNamedPromptIsNotEngravedAndIsReadyOnceShown() =
        runTest {
            val engraved = mutableListOf<String>()
            val c = keys(engraved)
            c.setStore(MemoryDrillStore())
            c.start()
            runCurrent()
            val p = checkNotNull(c.ui.value.prompt)
            assertNull(p.clef)
            assertNull(c.ui.value.svg)
            assertFalse(c.ui.value.ready)
            c.onDrawn(p)
            assertTrue(c.ui.value.ready)
            assertTrue(engraved.isEmpty())
            assertEquals("Middle octave", KeyLevels.name(c.ui.value.level))
        }

    @Test
    fun anEveryPromptKeepsFoundKeysUntilAllArePlayed() =
        runTest {
            val store = MemoryDrillStore(listOf(DrillRecord(1, 10, 10, 900, 5, KeyLevels.MAX)))
            val c = keys()
            c.setStore(store)
            runCurrent()
            c.start()
            var guard = 0
            while (true) {
                runCurrent()
                val p = checkNotNull(c.ui.value.prompt)
                c.onDrawn(p)
                if (!p.together) break
                p.pitches.forEach { c.onKey(KeyEvent.Played(it, 80, 0)) }
                p.pitches.forEach { c.onKey(KeyEvent.Released(it, 0)) }
                advanceTimeBy(DrillController.RIGHT_MS + 1)
                assertTrue("No Every prompt came up", ++guard < 200)
            }
            val every = checkNotNull(c.ui.value.prompt)
            assertTrue(every.label.startsWith("Every "))
            val keys = every.pitches.sorted()
            c.press(keys[0])
            c.press(keys[0])
            assertEquals(setOf(keys[0]), c.ui.value.held)
            assertNull(c.ui.value.feedback)
            keys.drop(1).dropLast(1).forEach { c.press(it) }
            assertEquals(keys.size - 1, c.ui.value.held.size)
            c.press(keys.last())
            assertEquals(
                true,
                c.ui.value.feedback
                    ?.right,
            )
        }

    @Test
    fun keySetsAreKeptApartPerProfileAndDeletedWithIt() =
        runTest {
            val list = Profiles.add(ProfileList(listOf(Profiles.legacyDefault()), null), "k1", "Mia", "cat")
            val store = MemoryProfileStore(list = list)
            val info = ScoreInfo("two.musicxml", "Two notes")
            val score = EventsScore(info, listOf(ExpectedEvent(1, 1.0, listOf(60))), fixtureScore("twinkle"))
            val core =
                AppCore(
                    backgroundScope,
                    ReadyBackend(score),
                    SilentSynth(),
                    MutableSharedFlow(),
                    PracticeController { 0L },
                    clockMs = { testScheduler.currentTime },
                    profileStore = store,
                )
            runCurrent()
            core.selectProfile("k1")
            runCurrent()
            core.keys.setMs = 1_000
            core.startKeys()
            runCurrent()
            assertEquals(Screen.KEYS, core.ui.value.screen)
            assertFalse(core.drill.ui.value.running)
            val p = checkNotNull(core.keys.ui.value.prompt)
            core.keys.onDrawn(p)
            p.pitches.forEach { core.onScreenKey(it, true) }
            p.pitches.forEach { core.onScreenKey(it, false) }
            assertEquals(1, core.keys.ui.value.answered)
            advanceTimeBy(1_200)
            runCurrent()
            val set = checkNotNull(core.keys.ui.value.summary)
            assertEquals(listOf(set), store.keyDrills("k1").sets)
            assertTrue(store.drills("k1").sets.isEmpty())
            assertTrue(
                core.drill.sets.value
                    .isEmpty(),
            )

            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertEquals(Screen.HOME, core.ui.value.screen)
            assertTrue(
                core.keys.sets.value
                    .isEmpty(),
            )
            assertTrue(core.deleteProfile("k1"))
            runCurrent()
            assertFalse("k1" in store.keyDrills)
        }

    @Test
    fun theFileStoreKeepsKeySetsInTheirOwnFileAndDeletesIt() =
        runTest {
            val store = FileProfileStore(tmp.root, Dispatchers.Unconfined)
            val keys = store.keyDrills("p")
            val set = DrillRecord(1, 1, 1, null, 1, 1)
            keys.save(listOf(set))
            assertEquals(listOf(set), store.keyDrills("p").load())
            assertEquals(emptyList<DrillRecord>(), store.drills("p").load())
            store.deleteHistory("p")
            keys.save(listOf(DrillRecord(2, 1, 1, null, 1, 1)))
            assertEquals(emptyList<DrillRecord>(), store.keyDrills("p").load())
            assertTrue(
                tmp.root
                    .listFiles()
                    .orEmpty()
                    .none { it.name.startsWith("keys-") },
            )
        }
}
