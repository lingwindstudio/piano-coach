package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.IntervalStore
import io.github.lingshf.pianocoach.history.MemoryIntervalStore
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.practice.IntervalController
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.drill.IntervalDrill
import pianocoach.drill.IntervalRecord
import pianocoach.input.KeyEvent
import java.io.IOException
import kotlin.random.Random

/** AN49: the Intervals and chords controller and its per-profile sets. */
@OptIn(ExperimentalCoroutinesApi::class)
class IntervalControllerTest {
    /** Each prompt as asked to play, with whether together; playing takes [PLAY_MS]. */
    private val heard = mutableListOf<Pair<List<Int>, Boolean>>()

    private fun TestScope.controller() =
        IntervalController(
            backgroundScope,
            { "<svg/>" },
            { pitches, together ->
                heard += pitches to together
                delay(PLAY_MS)
                null
            },
            { testScheduler.currentTime },
            { 1_000L + testScheduler.currentTime },
            { Random(7) },
        )

    private fun TestScope.hear() {
        advanceTimeBy(IntervalController.LEAD_MS + PLAY_MS + 1)
        runCurrent()
    }

    /** Plays [pitches] down, then lifts them: in order, or held together. */
    private fun IntervalController.play(pitches: List<Int>) {
        pitches.forEach { onKey(KeyEvent.Played(it, 80, 0)) }
        pitches.forEach { onKey(KeyEvent.Released(it, 0)) }
    }

    private fun TestScope.answer(c: IntervalController) {
        hear()
        c.play(checkNotNull(c.ui.value.prompt).pitches)
        advanceTimeBy(IntervalController.RIGHT_MS + 1)
        runCurrent()
    }

    private fun saved(level: Int) = IntervalRecord(500L, 10, 10, 0, 900L, level, level)

    @Test
    fun aPromptIsHeardThenAnsweredAndTheSetIsSaved() =
        runTest {
            val store = MemoryIntervalStore()
            val c = controller()
            c.setStore(store, "p")
            runCurrent()
            c.start()
            runCurrent()
            val first = checkNotNull(c.ui.value.prompt)
            assertTrue(c.ui.value.listening)
            // Keys while it sounds are not answers.
            c.play(first.pitches)
            assertEquals(0, c.ui.value.answered)
            hear()
            assertEquals(listOf(first.pitches to first.together), heard)

            // A wrong key shows what was played and the answer starts again.
            val wrong = first.pitches.max() + 13
            c.onKey(KeyEvent.Played(wrong, 80, 0))
            c.onKey(KeyEvent.Released(wrong, 0))
            assertEquals(wrong, c.ui.value.feedback?.played)
            assertEquals(0, c.ui.value.count)

            // Replay sounds it again; Show notes engraves it.
            c.replay()
            assertEquals(1, c.ui.value.replays)
            advanceTimeBy(PLAY_MS + 1)
            runCurrent()
            c.showNotes()
            runCurrent()
            assertTrue(c.ui.value.notesShown)
            assertEquals("<svg/>", c.ui.value.svg)
            c.play(first.pitches)
            assertEquals(true, c.ui.value.feedback?.right)
            assertEquals(1, c.ui.value.answered)
            assertEquals(0, c.ui.value.rightFirstTry)
            advanceTimeBy(IntervalController.RIGHT_MS + 1)
            runCurrent()
            assertEquals(2, c.ui.value.number)

            repeat(IntervalDrill.PROMPTS - 1) { answer(c) }
            val summary = checkNotNull(c.ui.value.summary)
            assertFalse(c.ui.value.running)
            assertEquals(10, summary.answered)
            assertEquals(9, summary.rightFirstTry)
            assertEquals(1, summary.replays)
            assertEquals(listOf(summary), store.sets)
            assertEquals(listOf(summary), c.sets.value)
        }

    @Test
    fun promptsPlayedTogetherSoundTogetherAndAreAnsweredWithKeysHeldTogether() =
        runTest {
            val c = controller()
            c.setStore(MemoryIntervalStore(listOf(saved(5))), "p")
            runCurrent()
            c.start()
            runCurrent()
            assertEquals(5, c.ui.value.level)
            // At level 5 harmonic prompts come up within a set.
            var guard = 0
            while (c.ui.value.prompt?.together != true && guard++ < IntervalDrill.PROMPTS) answer(c)
            val p = checkNotNull(c.ui.value.prompt)
            assertTrue("a harmonic prompt in the set", p.together)
            hear()
            assertEquals(p.pitches to true, heard.last())
            // Played one after another, lifting each key, it is not yet answered.
            p.pitches.forEach {
                c.onKey(KeyEvent.Played(it, 80, 0))
                c.onKey(KeyEvent.Released(it, 0))
            }
            assertEquals(0, c.ui.value.count)
            val before = c.ui.value.answered
            c.play(p.pitches)
            assertEquals(before + 1, c.ui.value.answered)
        }

    @Test
    fun aFailedReadStartsNothingWritesNothingAndTryAgainStartsAtTheSavedLevel() =
        runTest {
            var fail = true
            var writes = 0
            val store =
                object : IntervalStore {
                    var sets = listOf(saved(3))

                    override suspend fun load(): List<IntervalRecord> = if (fail) throw IOException("busy") else sets

                    override suspend fun save(sets: List<IntervalRecord>) {
                        writes++
                        this.sets = sets
                    }
                }
            val c = controller()
            c.setStore(store, "p")
            runCurrent()
            assertEquals(HistoryRead.FAILED, c.historyRead.value)
            c.start()
            runCurrent()
            assertFalse(c.ui.value.running)
            assertNull(c.ui.value.prompt)
            assertTrue(heard.isEmpty())

            fail = false
            c.retryRead()
            runCurrent()
            assertEquals(HistoryRead.READY, c.historyRead.value)
            // Try again only reads.
            assertFalse(c.ui.value.running)
            assertEquals(0, writes)
            c.start()
            runCurrent()
            assertEquals(3, c.ui.value.level)
            repeat(IntervalDrill.PROMPTS) { answer(c) }
            assertEquals(1, writes)
            assertEquals(2, store.sets.size)
        }

    @Test
    fun startWaitsForTheReadAndALateReadForAnotherProfileIsDropped() =
        runTest {
            val slow = CompletableDeferred<List<IntervalRecord>>()
            val old =
                object : IntervalStore {
                    override suspend fun load() = slow.await()

                    override suspend fun save(sets: List<IntervalRecord>) = error("not written")
                }
            val c = controller()
            c.setStore(old, "a")
            runCurrent()
            assertEquals(HistoryRead.LOADING, c.historyRead.value)
            c.start()
            runCurrent()
            assertFalse(c.ui.value.running)

            val other = MemoryIntervalStore(listOf(saved(2)))
            c.setStore(other, "b")
            runCurrent()
            slow.complete(listOf(saved(4)))
            runCurrent()
            assertEquals(listOf(saved(2)), c.sets.value)
            assertFalse("the start asked before the switch does not run", c.ui.value.running)

            val waiting = CompletableDeferred<List<IntervalRecord>>()
            c.setStore(
                object : IntervalStore {
                    override suspend fun load() = waiting.await()

                    override suspend fun save(sets: List<IntervalRecord>) {}
                },
                "c",
            )
            c.start()
            runCurrent()
            assertFalse(c.ui.value.running)
            waiting.complete(listOf(saved(4)))
            runCurrent()
            assertTrue(c.ui.value.running)
            assertEquals(4, c.ui.value.level)
        }

    private companion object {
        const val PLAY_MS = 1_000L
    }
}
