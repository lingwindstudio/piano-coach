package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.HistoryStore
import io.github.lingshf.pianocoach.history.MemoryHistoryStore
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.input.KeyEvent
import pianocoach.practice.HistoryEntry
import pianocoach.practice.LadderRecord
import pianocoach.practice.LadderStep
import pianocoach.score.HandSelection

/** M0's #169 regressions (R1, R2, R4): tickers, the ready start step and late notes across passes. */
@OptIn(ExperimentalCoroutinesApi::class)
class LadderRegressionTest {
    private val score = fixtureScore("c-major-scale")

    private class Run(val core: AppCore, val keys: MutableSharedFlow<KeyEvent>)

    private fun TestScope.ready(history: HistoryStore = MemoryHistoryStore()): Run {
        val keys = MutableSharedFlow<KeyEvent>(extraBufferCapacity = 64)
        val core =
            AppCore(
                backgroundScope,
                ReadyBackend(score),
                SilentSynth(),
                keys,
                clockMs = { testScheduler.currentTime + 1000 },
                historyStore = history,
            )
        runCurrent()
        core.setMode(PracticeMode.TEMPO)
        core.setTempoLadder(true)
        return Run(core, keys)
    }

    private fun saved(endStep: Int = 4) =
        HistoryEntry(
            "old",
            AppCore.historyId(score.info),
            "Scale",
            HandSelection.BOTH,
            null,
            0,
            1,
            0,
            false,
            1.0,
            0,
            1,
            1000,
            tempoPercent = 100,
            ladder = LadderRecord(100, listOf(LadderStep(endStep, 90, 1, 0)), null, false, endStep),
        )

    private fun TestScope.playNext(run: Run) {
        val v = run.core.tempo.view.value!!
        advanceTimeBy((v.nextDueMs!! - v.songMs).toLong().coerceAtLeast(0))
        runCurrent()
        v.nextEvent!!.pitches.forEach {
            check(run.keys.tryEmit(KeyEvent.Played(it, 90, testScheduler.currentTime + 1000)))
        }
        runCurrent()
    }

    private fun TestScope.finishPass(run: Run) {
        val pass =
            run.core.ui.value.ladder!!
                .pass
        while (run.core.ui.value.ladder
                ?.pass == pass
        ) {
            playNext(run)
        }
    }

    @Test
    fun passRolloverKeepsOnlyOneTicker() =
        runTest(UnconfinedTestDispatcher()) {
            val run = ready()
            run.core.startTempo()
            advanceTimeBy(50)
            runCurrent()
            val before = backgroundScope.coroutineContext[Job]!!.children.count { it.isActive }
            finishPass(run)
            // The keys stay down, so the take's seal timer (AN42) runs out first; a leaked ticker would not.
            advanceTimeBy(AppCore.TAKE_SEAL_MS + 50)
            runCurrent()
            val after = backgroundScope.coroutineContext[Job]!!.children.count { it.isActive }
            assertEquals("a finished pass must not retain its ticker", before, after)
        }

    @Test
    fun readyLadderUsesHistoryAfterItsInitialReadCompletes() =
        runTest(UnconfinedTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val memory = MemoryHistoryStore(listOf(saved()))
            val store =
                object : HistoryStore {
                    override suspend fun load(): List<HistoryEntry> {
                        gate.await()
                        return memory.load()
                    }

                    override suspend fun save(entries: List<HistoryEntry>) = memory.save(entries)
                }
            val run = ready(store)
            gate.complete(Unit)
            runCurrent()
            assertEquals(
                4,
                run.core.history.value
                    .single()
                    .ladder!!
                    .endStep,
            )
            run.core.startTempo()
            assertEquals(
                "the first actual start must use loaded endStep",
                4,
                run.core.ui.value.ladder!!
                    .step,
            )
        }

    @Test
    fun readyLadderReResolvesAfterItsSavedSessionIsDeleted() =
        runTest(UnconfinedTestDispatcher()) {
            val run = ready(MemoryHistoryStore(listOf(saved())))
            assertEquals(
                4,
                run.core.ui.value.ladder!!
                    .step,
            )
            run.core.deleteHistoryEntry("old")
            runCurrent()
            assertEquals(0, run.core.history.value.size)
            run.core.startTempo()
            assertEquals(
                "no saved ladder remains",
                1,
                run.core.ui.value.ladder!!
                    .step,
            )
        }

    @Test
    fun delayedFinalNoteOfAPassStillCountsByItsStamp() =
        runTest(UnconfinedTestDispatcher()) {
            val run = ready()
            run.core.startTempo()
            finishPass(run)
            while (run.core.tempo.view.value!!
                    .next!! < run.core.tempo.view.value!!
                    .totalEvents - 1
            ) {
                playNext(run)
            }
            val last = run.core.tempo.view.value!!
            val delta = (last.nextDueMs!! - last.songMs).toLong()
            val stamp = testScheduler.currentTime + 1000 + delta
            advanceTimeBy(delta + 270)
            runCurrent()
            assertEquals(
                3,
                run.core.ui.value.ladder!!
                    .pass,
            )
            last.nextEvent!!.pitches.forEach { check(run.keys.tryEmit(KeyEvent.Played(it, 90, stamp))) }
            runCurrent()
            val entry =
                run.core.history.value
                    .single { it.ladder != null }
            assertEquals("both passes were clean by their input stamps", 2, entry.cleanPasses)
            assertEquals(2, entry.ladder!!.endStep)
        }

    @Test
    fun aLateNoteThatCompletesTheLadderShowsTheFinalReport() =
        runTest(UnconfinedTestDispatcher()) {
            val run = ready(MemoryHistoryStore(listOf(saved(endStep = 5))))
            run.core.startTempo()
            finishPass(run)
            while (run.core.tempo.view.value!!
                    .next!! < run.core.tempo.view.value!!
                    .totalEvents - 1
            ) {
                playNext(run)
            }
            val last = run.core.tempo.view.value!!
            val delta = (last.nextDueMs!! - last.songMs).toLong()
            val stamp = testScheduler.currentTime + 1000 + delta
            advanceTimeBy(delta + 270)
            runCurrent()
            assertEquals(
                "the missed note left the ladder running",
                3,
                run.core.ui.value.ladder!!
                    .pass,
            )
            last.nextEvent!!.pitches.forEach { check(run.keys.tryEmit(KeyEvent.Played(it, 90, stamp))) }
            runCurrent()
            val ui = run.core.ui.value
            assertEquals(null, ui.ladder)
            assertTrue(ui.ladderReport!!.record.complete)
            assertEquals(0, ui.tempoReport!!.timing.missed)
            val entry =
                run.core.history.value
                    .single { it.ladder != null && it.id != "old" }
            assertEquals(2, entry.cleanPasses)
            assertTrue(entry.ladder!!.complete)
            assertTrue(
                "the finished pass is current again",
                run.core.tempo.view.value!!
                    .finished,
            )
        }
}
