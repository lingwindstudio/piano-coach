package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PracticeMode
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.practice.ChunkPlan
import pianocoach.practice.HandsPlan
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import pianocoach.take.TakeEventKind.ON

@OptIn(ExperimentalCoroutinesApi::class)
class TakePassContextTest {
    private class Rig(val core: AppCore) {
        var now = 1_000L

        fun tap(pitch: Int, at: Long) {
            now = at
            core.onScreenKey(pitch, true)
            now = at + 50
            core.onScreenKey(pitch, false)
        }
    }

    private fun TestScope.rig(score: LoadedScore): Rig {
        var clock = { 1_000L }
        val core =
            AppCore(
                backgroundScope,
                ReadyBackend(score),
                SilentSynth(),
                MutableSharedFlow(),
                clockMs = { clock() },
                profileStore = MemoryProfileStore(),
            )
        return Rig(core).also {
            clock = { it.now }
            runCurrent()
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
        }
    }

    @Test
    fun aTempoTakeKeepsTheDelayBetweenTheFirstExpectedEventAndTheFirstPlayedNote() =
        runTest {
            val score =
                EventsScore(
                    ScoreInfo("timed.musicxml", "Two timed notes"),
                    listOf(ExpectedEvent(1, 1.0, listOf(60)), ExpectedEvent(1, 2.0, listOf(62))),
                    fixtureScore("twinkle"),
                )
            val r = rig(score)
            r.core.setMode(PracticeMode.TEMPO)
            runCurrent()
            val ready = r.core.tempo.view.value!!
            val firstDue = r.now + (ready.countInBeats * ready.beatMs).toLong()
            r.core.startTempo()
            runCurrent()

            fun advanceTo(at: Long) {
                while (r.now < at) {
                    val delta = minOf(10L, at - r.now)
                    r.now += delta
                    testScheduler.advanceTimeBy(delta)
                    runCurrent()
                }
                r.core.tempo.tick()
                runCurrent()
            }

            advanceTo(firstDue + 200)
            r.tap(60, r.now)
            runCurrent()
            advanceTo(firstDue + ready.beatMs.toLong() + 20)
            r.tap(62, r.now)
            runCurrent()
            advanceTo(firstDue + ready.beatMs.toLong() + 1_000)
            assertTrue(r.core.ui.value.tempoReport != null)
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(
                "The pass starts at its first expected event, not at a late first attack",
                200L,
                take.events.first { it.kind == ON }.timeMs,
            )
        }

    @Test
    fun aRightHandStageTakeKeepsTheHandsActuallyPlayed() =
        runTest {
            val score = fixtureScore("c-major-scale")
            val r = rig(score)
            r.core.setGoal(1)
            r.core.setHandsInTurn(true)
            runCurrent()
            val stage = HandsPlan.of(score::events, null, 1).stages.first()
            assertTrue(stage.hands == pianocoach.score.HandSelection.RIGHT)
            for (event in stage.events) {
                for (pitch in event.pitches) r.tap(pitch, r.now + 100)
                runCurrent()
            }
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(stage.events.flatMap { it.pitches }, take.events.filter { it.kind == ON }.map { it.value })
            assertEquals("Compare must use this pass's hands, not the entire session's", stage.hands, take.hands)
        }

    @Test
    fun aChunkTakeKeepsOnlyTheMeasuresActuallyPlayed() =
        runTest {
            val events = (1..8).map { ExpectedEvent(it, 1.0, listOf(59 + it), quarter = (it - 1) * 4.0) }
            val score = EventsScore(ScoreInfo("chunks.musicxml", "Eight measures"), events, fixtureScore("twinkle"))
            val r = rig(score)
            r.core.setGoal(1)
            r.core.setChunks(true)
            runCurrent()
            val range =
                ChunkPlan
                    .of(events, 1)
                    .steps
                    .first()
                    .range
            for (event in events.subList(range.firstEvent, range.lastEvent + 1)) {
                for (pitch in event.pitches) r.tap(pitch, r.now + 100)
                runCurrent()
            }
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(listOf(60, 61), take.events.filter { it.kind == ON }.map { it.value })
            assertEquals("Compare must not play the full piece for the first chunk", range.from, take.section?.from)
            assertEquals(range.to, take.section?.to)
        }
}
