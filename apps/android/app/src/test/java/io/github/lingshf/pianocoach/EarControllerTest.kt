package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.FileEarStore
import io.github.lingshf.pianocoach.history.MemoryEarStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import io.github.lingshf.pianocoach.playback.Synth
import io.github.lingshf.pianocoach.practice.EarController
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pianocoach.drill.EarDrill
import pianocoach.drill.EarRecord
import pianocoach.input.KeyEvent
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import java.io.File
import kotlin.random.Random

/** AN45: the Play it back controller, its per-profile store and its place in the app. */
@OptIn(ExperimentalCoroutinesApi::class)
class EarControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    /** Each phrase as asked to play; playing takes [PLAY_MS]. */
    private val heard = mutableListOf<List<Int>>()

    private fun TestScope.controller(
        play: suspend (List<Int>) -> String? = {
            heard += it
            delay(PLAY_MS)
            null
        },
        engrave: suspend (String) -> String? = { "<svg/>" },
    ) = EarController(backgroundScope, engrave, play, { testScheduler.currentTime }, { 1_000L + testScheduler.currentTime }, { Random(7) })

    private fun EarController.tap(pitch: Int) {
        onKey(KeyEvent.Played(pitch, 80, 0))
        onKey(KeyEvent.Released(pitch, 0))
    }

    /** Lets the open phrase play to its end. */
    private fun TestScope.hear() {
        advanceTimeBy(EarController.LEAD_MS + PLAY_MS + 1)
        runCurrent()
    }

    private fun TestScope.answer(c: EarController) {
        hear()
        checkNotNull(c.ui.value.phrase).pitches.forEach { c.tap(it) }
        advanceTimeBy(EarController.RIGHT_MS + 1)
        runCurrent()
    }

    @Test
    fun aPhraseIsHeardThenPlayedBackAndASetIsSavedToTheProfile() =
        runTest {
            val store = MemoryEarStore()
            val c = controller()
            c.setStore(store)
            runCurrent()
            c.start()
            runCurrent()
            val first = checkNotNull(c.ui.value.phrase)
            assertTrue(c.ui.value.listening)
            // Keys while the phrase plays are not answers.
            c.tap(first.pitches[0])
            assertEquals(0, c.ui.value.count)
            hear()
            assertEquals(listOf(first.pitches), heard)
            assertFalse(c.ui.value.listening)

            // A wrong note shows what was played and the phrase starts again.
            c.tap(first.pitches[0])
            assertEquals(1, c.ui.value.count)
            val wrong = first.pitches[1] + 13
            c.tap(wrong)
            assertEquals(0, c.ui.value.count)
            assertEquals(
                wrong,
                c.ui.value.feedback
                    ?.played,
            )

            // Replay plays it again, with no answers taken meanwhile; Replay is ignored while it plays.
            c.replay()
            c.replay()
            assertTrue(c.ui.value.listening)
            assertEquals(1, c.ui.value.replays)
            assertNull(c.ui.value.feedback)
            advanceTimeBy(PLAY_MS + 1)
            runCurrent()
            assertEquals(2, heard.size)

            // Show notes engraves the phrase and stays until it is played right.
            c.showNotes()
            runCurrent()
            assertTrue(c.ui.value.notesShown)
            assertEquals("<svg/>", c.ui.value.svg)
            first.pitches.forEach { c.tap(it) }
            assertEquals(
                true,
                c.ui.value.feedback
                    ?.right,
            )
            assertEquals(1, c.ui.value.answered)
            assertEquals(0, c.ui.value.rightFirstTry)
            advanceTimeBy(EarController.RIGHT_MS + 1)
            runCurrent()
            assertEquals(2, c.ui.value.number)
            // The next phrase is never shown as your turn before it has played.
            assertTrue(c.ui.value.listening)
            assertFalse(c.ui.value.notesShown)
            assertNull(c.ui.value.svg)

            repeat(EarDrill.PHRASES - 1) { answer(c) }
            val summary = checkNotNull(c.ui.value.summary)
            assertFalse(c.ui.value.running)
            assertEquals(EarDrill.PHRASES, summary.answered)
            assertEquals(EarDrill.PHRASES - 1, summary.rightFirstTry)
            assertEquals(1, summary.replays)
            assertEquals(listOf(summary), store.sets)
            assertEquals(listOf(summary), c.sets.value)
            assertEquals(EarDrill.PHRASES + 1, heard.size)

            // The next set starts where this one ended.
            c.start()
            assertEquals(summary.endLevel, c.ui.value.level)
        }

    @Test
    fun aPhraseThatCannotPlayStopsTheSetAndKeepsNothing() =
        runTest {
            val store = MemoryEarStore()
            val c = controller(play = { "no sound" })
            c.setStore(store)
            runCurrent()
            c.start()
            hear()
            assertFalse(c.ui.value.running)
            assertEquals("${EarController.PLAY_ERROR} no sound", c.ui.value.error)
            assertNull(c.ui.value.summary)
            assertEquals(emptyList<EarRecord>(), store.sets)
        }

    @Test
    fun showNotesThatCannotBeEngravedLeavesTheNamesAndStillCountsAsAMiss() =
        runTest {
            val c = controller(engrave = { null })
            c.start()
            hear()
            c.showNotes()
            runCurrent()
            assertTrue(c.ui.value.notesShown)
            assertNull(c.ui.value.svg)
            checkNotNull(c.ui.value.phrase).pitches.forEach { c.tap(it) }
            assertEquals(0, c.ui.value.rightFirstTry)
        }

    @Test
    fun theFileKeepsTheSetsAndSetsAsideOneItCannotRead() =
        runTest {
            val file = File(tmp.root, "ear-p.json")
            val sets = listOf(EarRecord(2, 10, 8, 1, 2100, 1, 2), EarRecord(1, 10, 10, 0, null, 1, 1))
            FileEarStore(file).save(sets)
            assertEquals(sets, FileEarStore(file).load())
            file.writeText("not json")
            val e = runCatching { FileEarStore(file).load() }.exceptionOrNull()
            assertTrue(e is UnreadableHistoryException && e.setAside)
            assertFalse(file.exists())
            assertEquals(emptyList<EarRecord>(), FileEarStore(file).load())
        }

    @Test
    fun eachProfileHasItsOwnSetsAndLeavingStopsThePhraseSounding() =
        runTest {
            val list = Profiles.add(ProfileList(listOf(Profiles.legacyDefault()), null), "k1", "Mia", "cat")
            val store = MemoryProfileStore(list = list)
            val mine = EarRecord(9, 10, 7, 2, 1800, 2, 3)
            store.ears("k1").sets = listOf(mine)
            val info = ScoreInfo("two.musicxml", "Two notes")
            val score = EventsScore(info, listOf(ExpectedEvent(1, 1.0, listOf(60))), fixtureScore("twinkle"))
            val synth = SoundingSynth()
            val core =
                AppCore(
                    backgroundScope,
                    ReadyBackend(score),
                    synth,
                    MutableSharedFlow(),
                    PracticeController { 0L },
                    clockMs = { testScheduler.currentTime },
                    profileStore = store,
                )
            runCurrent()
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertEquals(emptyList<EarRecord>(), core.ear.sets.value)
            core.selectProfile("k1")
            runCurrent()
            assertEquals(listOf(mine), core.ear.sets.value)

            core.startEar()
            runCurrent()
            assertEquals(Screen.EAR, core.ui.value.screen)
            assertEquals(3, core.ear.ui.value.level)
            val p = checkNotNull(core.ear.ui.value.phrase)
            advanceTimeBy(EarController.LEAD_MS + 1)
            runCurrent()
            // The phrase sounds on this device, one note at a time.
            assertEquals(listOf(p.pitches[0]), synth.on)
            assertEquals(setOf(p.pitches[0]), synth.sounding)
            advanceTimeBy(p.pitches.size * EarDrill.BEAT_MS.toLong() + 1)
            runCurrent()
            assertEquals(p.pitches, synth.on)
            assertTrue(synth.sounding.isEmpty())
            p.pitches.forEach {
                core.onScreenKey(it, true)
                core.onScreenKey(it, false)
            }
            assertEquals(1, core.ear.ui.value.answered)

            // Leaving mid-phrase lets go of the note sounding and keeps nothing.
            advanceTimeBy(EarController.RIGHT_MS + EarController.LEAD_MS + 1)
            runCurrent()
            assertEquals(1, synth.sounding.size)
            core.back()
            runCurrent()
            assertEquals(Screen.HOME, core.ui.value.screen)
            assertTrue(synth.sounding.isEmpty())
            assertFalse(core.ear.ui.value.running)
            assertEquals(listOf(mine), store.ears("k1").sets)

            // Switching player mid-phrase goes Home, silences and shows only the new player's sets.
            core.startEar()
            advanceTimeBy(EarController.LEAD_MS + 1)
            runCurrent()
            assertEquals(1, synth.sounding.size)
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertEquals(Screen.HOME, core.ui.value.screen)
            assertTrue(synth.sounding.isEmpty())
            assertEquals(emptyList<EarRecord>(), core.ear.sets.value)
            assertNotNull(store.ears(Profiles.DEFAULT_ID))
        }

    /** This device's sound, keeping which notes are still sounding. */
    private class SoundingSynth : Synth {
        val on = mutableListOf<Int>()
        val sounding = mutableSetOf<Int>()

        override fun start(): String? = null

        override fun stop() {}

        override fun noteOn(
            pitch: Int,
            velocity: Int,
        ) {
            on += pitch
            sounding += pitch
        }

        override fun noteOff(pitch: Int) {
            sounding -= pitch
        }

        override fun sustain(down: Boolean) {}

        override fun allNotesOff() {
            sounding.clear()
        }
    }

    private companion object {
        const val PLAY_MS = 2_000L
    }
}
