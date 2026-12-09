package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.FileProfileStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.MemoryTakeStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.practice.TakeShelf
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import pianocoach.score.HandSelection
import pianocoach.take.Take
import pianocoach.take.TakeEvent
import pianocoach.take.TakeEventKind.CURSOR
import pianocoach.take.TakeEventKind.OFF
import pianocoach.take.TakeEventKind.ON
import pianocoach.take.TakeEventKind.PEDAL

/** AN42 (docs/ux.md "Record and compare"): passes are recorded as takes, kept per profile and piece, and played back. */
@OptIn(ExperimentalCoroutinesApi::class)
class TakesAppTest {
    @get:Rule val folder = TemporaryFolder()

    private val info = ScoreInfo("two.musicxml", "Two notes")
    private val events = listOf(ExpectedEvent(1, 1.0, listOf(60), noteIds = listOf("n60")), ExpectedEvent(1, 2.0, listOf(62), noteIds = listOf("n62")))

    private class Rig(
        val core: AppCore,
        val synth: SilentSynth,
        val store: MemoryProfileStore,
    ) {
        var now = 1_000L
    }

    private fun TestScope.rig(store: MemoryProfileStore = MemoryProfileStore()): Rig {
        val synth = SilentSynth()
        var clock = { 0L }
        val core =
            AppCore(
                backgroundScope,
                ReadyBackend(EventsScore(info, events, fixtureScore("twinkle"))),
                synth,
                MutableSharedFlow(),
                PracticeController { clock() },
                clockMs = { clock() },
                profileStore = store,
                wallClockMs = { 1_765_000_000_000L },
            )
        return Rig(core, synth, store).also { r ->
            clock = { r.now }
            runCurrent()
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
        }
    }

    private fun Rig.key(
        pitch: Int,
        atMs: Long,
        down: Boolean,
    ) {
        now = atMs
        core.onScreenKey(pitch, down)
    }

    /** Runs the playback to its end; the demo runs in the background scope, out of reach of advanceUntilIdle. */
    private fun TestScope.playOut(
        r: Rig,
        each: () -> Unit = {},
    ) {
        repeat(3_000) {
            if (!r.core.ui.value.demoPlaying) return
            each()
            runCurrent()
            if (!r.core.ui.value.demoPlaying) return
            testScheduler.advanceTimeBy(100)
            runCurrent()
        }
        error("The playback did not end")
    }

    private fun Rig.tap(
        pitch: Int,
        atMs: Long,
    ) {
        key(pitch, atMs, true)
        key(pitch, atMs + 100, false)
    }

    @Test
    fun aWaitModePassIsSavedAsATakeWithItsNotesCursorAndFirstTryAccuracy() =
        runTest {
            val r = rig()
            r.tap(61, 1_000)
            r.tap(60, 1_500)
            r.tap(62, 2_000)
            runCurrent()

            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(r.core.ui.value.lastTakeId, take.id)
            assertEquals(AppCore.historyId(info), take.scoreId)
            assertNull("Wait mode has no tempo", take.tempoPercent)
            assertEquals("One of two events right at the first try", 50, take.accuracyPercent)
            assertEquals(HandSelection.BOTH, take.hands)
            assertEquals(
                listOf(
                    TakeEvent(0, CURSOR, 0),
                    TakeEvent(0, ON, 61, 90),
                    TakeEvent(100, OFF, 61),
                    TakeEvent(500, ON, 60, 90),
                    TakeEvent(500, CURSOR, 1),
                    TakeEvent(600, OFF, 60),
                    TakeEvent(1_000, ON, 62, 90),
                    TakeEvent(1_100, OFF, 62),
                ),
                take.events,
            )
            assertEquals(listOf(take), r.store.takes(Profiles.DEFAULT_ID).load(take.scoreId))

            // The next pass is the next take, newest first.
            r.tap(60, 3_000)
            r.tap(62, 3_200)
            runCurrent()
            assertEquals(2, r.core.takes.value.takes.size)
            assertEquals(
                100,
                r.core.takes.value.takes
                    .first()
                    .accuracyPercent,
            )
        }

    @Test
    fun theGoalReachingPassIsATakeToo() =
        runTest {
            val r = rig()
            r.core.setGoal(1)
            r.tap(60, 1_000)
            r.tap(62, 1_500)
            runCurrent()
            assertNotNull(r.core.ui.value.report)
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(r.core.ui.value.lastTakeId, take.id)
        }

    @Test
    fun anUnfinishedPassIsNoTakeAndNotesWhilePausedAreNotRecorded() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.core.pausePractice()
            r.tap(64, 1_200)
            r.core.togglePause()
            r.tap(62, 1_500)
            runCurrent()
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(listOf(60, 62), take.events.filter { it.kind == ON }.map { it.value })

            r.tap(60, 3_000)
            r.core.restartPractice()
            runCurrent()
            assertEquals("A pass left before its end is dropped", 1, r.core.takes.value.takes.size)
        }

    @Test
    fun aHeldPedalAndKeyAtThePassEndStayInTheTakeUntilReleased() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.key(62, 1_500, true)
            runCurrent()
            assertNull("The take waits for the held key", r.core.ui.value.lastTakeId)
            r.key(62, 2_500, false)
            runCurrent()
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(TakeEvent(1_500, OFF, 62), take.events.last())
            assertTrue(take.events.none { it.kind == PEDAL })
        }

    @Test
    fun aKeyNeverReleasedAfterThePassStillLetsTheTakeBeSaved() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.key(62, 1_500, true)
            runCurrent()
            testScheduler.advanceTimeBy(AppCore.TAKE_SEAL_MS - 100)
            runCurrent()
            assertNull(r.core.ui.value.lastTakeId)
            r.now = 1_500 + AppCore.TAKE_SEAL_MS
            testScheduler.advanceTimeBy(200)
            runCurrent()
            val take =
                r.core.takes.value.takes
                    .single()
            assertEquals(take.id, r.core.ui.value.lastTakeId)
            assertEquals(listOf(60, 62), take.events.filter { it.kind == ON }.map { it.value })
        }

    @Test
    fun playingATakeSendsItsNotesToTheDemoOutputAndCompareThenPlaysTheDemo() =
        runTest {
            val r = rig()
            r.tap(61, 1_000)
            r.tap(60, 1_500)
            r.tap(62, 2_000)
            runCurrent()
            val id =
                r.core.takes.value.takes
                    .single()
                    .id
            r.synth.played.clear()

            r.core.playTake(id)
            runCurrent()
            assertTrue(r.core.ui.value.demoPlaying)
            assertEquals(AppCore.YOUR_TAKE, r.core.ui.value.playing)
            playOut(r)
            assertEquals(listOf(61, 60, 62), r.synth.played)
            assertFalse(r.core.ui.value.demoPlaying)
            assertNull(r.core.ui.value.playing)

            r.synth.played.clear()
            r.core.compareTake(id)
            runCurrent()
            assertEquals(AppCore.YOUR_TAKE, r.core.ui.value.playing)
            // The demo runs on real time against virtual delays here, so it is stopped once it has started.
            playOut(r) { if (r.core.ui.value.playing == AppCore.DEMO) r.core.toggleDemo() }
            assertEquals("The take plays first", listOf(61, 60, 62), r.synth.played.take(3))
            assertTrue("The demo's notes follow", r.synth.played.size > 3)
            assertNull(r.core.ui.value.playing)
        }

    @Test
    fun playbackMovesTheCursorWhenItMovedInThePass() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.tap(62, 1_500)
            runCurrent()
            val steps =
                r.core.takeSteps(
                    r.core.takes.value.takes
                        .single(),
                )
            // As in the pass: the right 60 moves the cursor on to 62 at once, and the last note ends the pass there.
            assertEquals(listOf(60), steps.first().on)
            assertEquals(setOf("n62"), steps.first().sounding)
            assertTrue(steps.all { it.sounding == setOf("n62") })
        }

    @Test
    fun keepAndDeleteAreSavedAndKeepingIsCapped() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.tap(62, 1_500)
            runCurrent()
            val id =
                r.core.takes.value.takes
                    .single()
                    .id
            assertTrue(r.core.keepTake(id, true))
            runCurrent()
            val scoreId = AppCore.historyId(info)
            assertTrue(
                r.store
                    .takes(Profiles.DEFAULT_ID)
                    .load(scoreId)
                    .single()
                    .kept,
            )
            r.core.deleteTake(id)
            runCurrent()
            assertTrue(
                r.core.takes.value.takes
                    .isEmpty(),
            )
            assertTrue(
                r.store
                    .takes(Profiles.DEFAULT_ID)
                    .load(scoreId)
                    .isEmpty(),
            )

            val full = MemoryProfileStore()
            val kept = (1..20).map { take("k$it", scoreId, it.toLong(), kept = true) }
            (full.takes(Profiles.DEFAULT_ID) as MemoryTakeStore).takes[scoreId] = listOf(take("new", scoreId, 99)) + kept
            val r2 = rig(full)
            assertEquals(21, r2.core.takes.value.takes.size)
            assertFalse(r2.core.keepTake("new", true))
            assertNotNull(r2.core.takes.value.error)
            assertFalse(
                r2.core.takes.value.takes
                    .first { it.id == "new" }
                    .kept,
            )
        }

    @Test
    fun exportIsTheMidiFileNamedByPieceAndDate() =
        runTest {
            val r = rig()
            r.tap(60, 1_000)
            r.tap(62, 1_500)
            runCurrent()
            val (name, bytes) =
                r.core.exportTake(
                    r.core.takes.value.takes
                        .single()
                        .id,
                )!!
            assertTrue(name, Regex("Two notes \\d{4}-\\d\\d-\\d\\d \\d\\d\\.\\d\\d\\.mid").matches(name))
            assertEquals("MThd", String(bytes, 0, 4))
        }

    @Test
    fun eachProfileHasItsOwnTakesAndADeletedProfileKeepsNone() =
        runTest {
            val list = Profiles.add(ProfileList(listOf(Profiles.legacyDefault()), null), "k1", "Mia", "cat")
            val store = MemoryProfileStore(list = list)
            val r = rig(store)
            r.core.selectProfile("k1")
            runCurrent()
            r.tap(60, 1_000)
            r.key(62, 1_500, true)
            runCurrent()
            r.core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertTrue(
                "Switching ends the pass; the take is Mia's",
                r.core.takes.value.takes
                    .isEmpty(),
            )
            val scoreId = AppCore.historyId(info)
            assertEquals(1, store.takes("k1").load(scoreId).size)

            r.core.selectProfile("k1")
            runCurrent()
            assertEquals(1, r.core.takes.value.takes.size)
            r.tap(60, 3_000)
            r.key(62, 3_500, true)
            assertTrue(r.core.deleteProfile("k1"))
            runCurrent()
            r.key(62, 4_000, false)
            runCurrent()
            assertFalse("A take sealed after its profile was deleted is not saved", "k1" in store.takes)
        }

    @Test
    fun anUnreadableTakesFileIsNeverOverwrittenAndWritesStayInOrder() =
        runTest {
            val store = MemoryTakeStore()
            store.loadFault = UnreadableHistoryException("Your takes could not be read", setAside = false)
            val shelf = TakeShelf(backgroundScope) { store }
            shelf.show("p", "s")
            shelf.add("p", take("a", "s", 1))
            runCurrent()
            assertEquals(
                listOf("a"),
                shelf.state.value.takes
                    .map { it.id },
            )
            assertNotNull(shelf.state.value.error)
            assertTrue("Nothing is written over the unreadable file", store.takes.isEmpty())

            store.loadFault = null
            store.takes["s"] = listOf(take("old", "s", 0))
            shelf.add("p", take("b", "s", 2))
            runCurrent()
            assertEquals(listOf("b", "a", "old"), store.takes.getValue("s").map { it.id })
        }

    @Test
    fun aSlowSaveIsNotOvertakenByALaterOne() =
        runTest {
            val gate = CompletableDeferred<Unit>()
            val saves = mutableListOf<List<String>>()
            val store =
                object : io.github.lingshf.pianocoach.history.TakeStore {
                    override suspend fun load(scoreId: String) = emptyList<Take>()

                    override suspend fun save(
                        scoreId: String,
                        takes: List<Take>,
                    ) {
                        if (saves.isEmpty()) gate.await()
                        saves += takes.map { it.id }
                    }
                }
            val shelf = TakeShelf(backgroundScope) { store }
            shelf.show("p", "s")
            shelf.add("p", take("a", "s", 1))
            runCurrent()
            shelf.add("p", take("b", "s", 2))
            runCurrent()
            assertTrue(saves.isEmpty())
            gate.complete(Unit)
            runCurrent()
            assertEquals(listOf("b", "a"), saves.last())
        }

    @Test
    fun deletingAProfileDeletesItsTakesFolder() =
        runTest {
            val store = FileProfileStore(folder.root, testScheduler.let { kotlinx.coroutines.test.StandardTestDispatcher(it) })
            store.takes("p1").save("s", listOf(take("a", "s", 1)))
            assertEquals(1, store.takes("p1").load("s").size)
            store.deleteHistory("p1")
            assertTrue(store.takes("p1").load("s").isEmpty())
            assertTrue(folder.root.listFiles()!!.none { it.name.startsWith("takes-") })
        }

    private fun take(
        id: String,
        scoreId: String,
        at: Long,
        kept: Boolean = false,
    ) = Take(id, scoreId, at, HandSelection.BOTH, null, null, 100, kept, listOf(TakeEvent(0, ON, 60, 80), TakeEvent(10, OFF, 60)))
}
