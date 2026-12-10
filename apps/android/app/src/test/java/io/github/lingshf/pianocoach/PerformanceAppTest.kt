package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.HistoryStore
import io.github.lingshf.pianocoach.history.MemoryHistoryStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.practice.HistoryEntry
import pianocoach.practice.Section
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection

/** P20 Performance (ux.md "Performance") in AppCore: one take at the target tempo, saved as a performance with its take. */
@OptIn(ExperimentalCoroutinesApi::class)
class PerformanceAppTest {
    private val info = ScoreInfo("three.musicxml", "Three notes")
    private val events =
        listOf(
            ExpectedEvent(1, 1.0, listOf(60), noteIds = listOf("n60")),
            ExpectedEvent(1, 2.0, listOf(62), noteIds = listOf("n62")),
            ExpectedEvent(1, 3.0, listOf(64), noteIds = listOf("n64")),
        )

    private class Rig(
        val core: AppCore,
        val store: MemoryProfileStore,
    ) {
        var now = 1_000L
    }

    private fun TestScope.rig(store: MemoryProfileStore = MemoryProfileStore()): Rig {
        var clock = { 0L }
        val core =
            AppCore(
                backgroundScope,
                ReadyBackend(EventsScore(info, events, fixtureScore("twinkle"))),
                SilentSynth(),
                MutableSharedFlow(),
                PracticeController { clock() },
                clockMs = { clock() },
                profileStore = store,
                wallClockMs = { 1_765_000_000_000L },
            )
        return Rig(core, store).also { r ->
            clock = { r.now }
            runCurrent()
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
        }
    }

    private fun TestScope.advance(
        r: Rig,
        ms: Long,
    ) {
        var left = ms
        while (left > 0) {
            val step = minOf(AppCore.TEMPO_TICK_MS, left)
            r.now += step
            testScheduler.advanceTimeBy(step)
            left -= step
        }
        runCurrent()
    }

    /** Plays the next [count] events when they fall due, each a little late; [wrong] strikes a wrong note first. */
    private fun TestScope.playDue(
        r: Rig,
        count: Int,
        wrong: Boolean = false,
    ) {
        var played = 0
        var struck = !wrong
        repeat(10_000) {
            if (played == count) return
            val v = r.core.tempo.view.value!!
            val due = v.nextDueMs
            if (v.next != null && due != null && v.songMs >= due + 20) {
                if (!struck) {
                    r.core.onScreenKey(30, true)
                    r.core.onScreenKey(30, false)
                    struck = true
                }
                for (p in v.nextEvent!!.pitches) r.core.onScreenKey(p, true)
                runCurrent()
                for (p in v.nextEvent!!.pitches) r.core.onScreenKey(p, false)
                runCurrent()
                played++
            }
            advance(r, AppCore.TEMPO_TICK_MS)
        }
        error("The events did not fall due")
    }

    /** The piece's own settings, unlike a performance's in every way. */
    private fun TestScope.ownSettings(r: Rig) {
        r.core.setHands(HandSelection.RIGHT)
        r.core.setMode(PracticeMode.TEMPO)
        r.core.setTempoPercent(80)
        r.core.setTempoLadder(true)
        r.core.setMetronome(true)
        r.core.setSection(Section(1, 1))
        runCurrent()
    }

    private fun Rig.entries(): List<HistoryEntry> = core.history.value

    @Test
    fun aFinishedPerformanceIsSavedWithItsKeptTakeAndThePieceSettingsStayAsTheyWere() =
        runTest {
            val r = rig()
            ownSettings(r)
            val before = r.core.ui.value

            r.core.perform()
            runCurrent()
            val ready = r.core.ui.value
            assertNotNull(ready.performance)
            assertEquals(PracticeMode.TEMPO, ready.mode)
            assertEquals(HandSelection.BOTH, ready.hands)
            assertNull("the whole piece", ready.section)
            assertEquals(80, ready.tempoPercent)
            assertFalse(ready.tempoLadder)
            assertFalse("the count-in only", ready.metronome)
            assertTrue(ready.performance!!.line.startsWith("Whole piece · both hands · 80 %"))

            r.core.beginPerformance()
            runCurrent()
            playDue(r, events.size, wrong = true)
            advance(r, 2_000)

            val report = r.core.ui.value.tempoReport!!
            assertTrue(report.finished)
            assertEquals(1, report.wrongNoteCount)
            assertNull("no ladder in a performance", r.core.ui.value.ladderReport)
            val entry = r.entries().single()
            assertTrue(entry.performance)
            assertEquals(80, entry.tempoPercent)
            assertNotNull(entry.takeId)

            advance(r, AppCore.TAKE_SEAL_MS + 500)
            val take =
                r.store
                    .takes(Profiles.DEFAULT_ID)
                    .load(AppCore.historyId(info))
                    .single()
            assertEquals(entry.takeId, take.id)
            assertTrue(take.performance)
            assertTrue("the first performance is kept", take.kept)

            // Back from the report: the piece's settings again, as they were and as saved.
            r.core.reportBack()
            runCurrent()
            val after = r.core.ui.value
            assertNull(after.performance)
            assertEquals(before.mode, after.mode)
            assertEquals(before.hands, after.hands)
            assertEquals(before.section, after.section)
            assertEquals(before.tempoPercent, after.tempoPercent)
            assertEquals(before.tempoLadder, after.tempoLadder)
            assertEquals(before.metronome, after.metronome)
        }

    @Test
    fun endBackgroundAndALostPianoDiscardTheRunAndSaveNothing() =
        runTest {
            val r = rig()
            r.core.perform()
            runCurrent()

            r.core.beginPerformance()
            playDue(r, 1)
            r.core.endPerformance()
            runCurrent()
            assertFalse(
                r.core.ui.value.performance!!
                    .begun,
            )
            assertFalse(
                "End shows no notice",
                r.core.ui.value.performance!!
                    .stopped,
            )

            r.core.beginPerformance()
            playDue(r, 2)
            r.core.onBackground()
            runCurrent()
            assertFalse(
                r.core.ui.value.performance!!
                    .begun,
            )
            assertTrue(
                r.core.ui.value.performance!!
                    .stopped,
            )

            advance(r, AppCore.TAKE_SEAL_MS + 4_000)
            assertTrue(r.entries().isEmpty())
            assertTrue(
                r.store
                    .takes(Profiles.DEFAULT_ID)
                    .load(AppCore.historyId(info))
                    .isEmpty(),
            )
            assertNull(r.core.ui.value.tempoReport)
        }

    @Test
    fun aPerformanceIsNotSavedWhenTheHistoryCouldNotBeRead() =
        runTest {
            val unreadable =
                object : HistoryStore {
                    var saves = 0

                    override suspend fun load(): List<HistoryEntry> = throw UnreadableHistoryException("Your history could not be read", false)

                    override suspend fun save(entries: List<HistoryEntry>) {
                        saves++
                    }
                }
            val store = MemoryProfileStore(unreadable)
            val r = rig(store)
            r.core.perform()
            runCurrent()
            r.core.beginPerformance()
            playDue(r, events.size)
            advance(r, 2_000 + AppCore.TAKE_SEAL_MS + 500)

            assertTrue(
                r.core.ui.value.tempoReport!!
                    .finished,
            )
            assertEquals(0, unreadable.saves)
            assertTrue(
                store
                    .takes(Profiles.DEFAULT_ID)
                    .load(AppCore.historyId(info))
                    .isEmpty(),
            )
        }

    @Test
    fun aPerformanceIsKeptOnlyWhileTheSavedTakesLeaveRoom() =
        runTest {
            val store = MemoryProfileStore(MemoryHistoryStore())
            val r = rig(store)
            repeat(2) {
                r.core.perform()
                runCurrent()
                r.core.beginPerformance()
                playDue(r, events.size)
                advance(r, 2_000 + AppCore.TAKE_SEAL_MS + 500)
                r.core.performAgain()
                runCurrent()
            }
            val takes = store.takes(Profiles.DEFAULT_ID).load(AppCore.historyId(info))
            assertEquals(2, takes.size)
            assertTrue(takes.all { it.performance && it.kept })
            assertEquals(2, r.entries().count { it.performance })
        }
}
