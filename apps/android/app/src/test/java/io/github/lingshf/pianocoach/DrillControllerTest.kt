package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.DrillStore
import io.github.lingshf.pianocoach.history.FileDrillStore
import io.github.lingshf.pianocoach.history.FileProfileStore
import io.github.lingshf.pianocoach.history.MemoryDrillStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.ProfileStore
import io.github.lingshf.pianocoach.history.UnreadableHistoryException
import io.github.lingshf.pianocoach.practice.DrillController
import io.github.lingshf.pianocoach.practice.HistoryRead
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import pianocoach.drill.DrillRecord
import pianocoach.input.KeyEvent
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.score.ExpectedEvent
import java.io.File
import java.io.IOException
import kotlin.random.Random

/** AN40: the note reading drill's controller, its per-profile store and its place in the app. */
@OptIn(ExperimentalCoroutinesApi::class)
class DrillControllerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun TestScope.controller(engrave: suspend (String) -> String? = { "<svg/>" }) =
        DrillController(backgroundScope, engrave, { testScheduler.currentTime }, { 1_000L + testScheduler.currentTime }, { Random(7) })

    private fun DrillController.play(pitch: Int) {
        onKey(KeyEvent.Played(pitch, 80, 0))
        onKey(KeyEvent.Released(pitch, 0))
    }

    /** The UI has drawn the open prompt, once engraved. */
    private fun TestScope.draw(c: DrillController) {
        runCurrent()
        c.onDrawn(checkNotNull(c.ui.value.prompt))
    }

    /** Draws and plays the open prompt right; a chord goes down together. */
    private fun TestScope.answer(c: DrillController) {
        draw(c)
        val p = checkNotNull(c.ui.value.prompt)
        p.pitches.forEach { c.onKey(KeyEvent.Played(it, 80, testScheduler.currentTime)) }
        p.pitches.forEach { c.onKey(KeyEvent.Released(it, testScheduler.currentTime)) }
    }

    @Test
    fun aSetGradesKeysAdaptsAndIsSavedToTheProfile() =
        runTest {
            val store = MemoryDrillStore()
            val c = controller()
            c.setStore(store)
            runCurrent()
            c.start()
            runCurrent()
            assertEquals("<svg/>", c.ui.value.svg)
            // Engraved but not yet on screen: keys wait.
            assertFalse(c.ui.value.ready)
            draw(c)
            assertTrue(c.ui.value.ready)
            val first = checkNotNull(c.ui.value.prompt)
            val wrong = first.pitches.single() + 1
            c.play(wrong)
            assertEquals(
                false,
                c.ui.value.feedback
                    ?.right,
            )
            assertEquals(
                wrong,
                c.ui.value.feedback
                    ?.played,
            )
            assertEquals(first, c.ui.value.prompt)
            assertEquals(0, c.ui.value.answered)
            answer(c)
            assertEquals(
                true,
                c.ui.value.feedback
                    ?.right,
            )
            assertEquals(1, c.ui.value.answered)
            assertEquals(0, c.ui.value.rightFirstTry)
            repeat(5) {
                advanceTimeBy(DrillController.RIGHT_MS + 1)
                answer(c)
            }
            assertEquals(2, c.ui.value.level)
            assertEquals(5, c.ui.value.rightFirstTry)
            assertTrue(store.sets.isEmpty())
            advanceTimeBy(60_000)
            runCurrent()
            val set = checkNotNull(c.ui.value.summary)
            assertFalse(c.ui.value.running)
            assertEquals(6, set.answered)
            assertEquals(2, set.endLevel)
            assertEquals(mapOf(first.label to 1), set.misses)
            assertEquals(listOf(set), store.sets)
            assertEquals(listOf(set), c.sets.value)
        }

    @Test
    fun keysWaitForTheEngravedPromptAndTimeRunsFromIt() =
        runTest {
            val engraved = CompletableDeferred<String?>()
            val c = controller { engraved.await() }
            c.start()
            runCurrent()
            val p = checkNotNull(c.ui.value.prompt)
            assertFalse(c.ui.value.ready)
            c.play(p.pitches.single())
            assertEquals(0, c.ui.value.answered)
            advanceTimeBy(300)
            engraved.complete("<svg/>")
            runCurrent()
            assertFalse(c.ui.value.ready)
            advanceTimeBy(100)
            c.onDrawn(p)
            assertTrue(c.ui.value.ready)
            // Nothing of the minute went while it engraved and drew.
            assertEquals(60_000L, c.ui.value.remainingMs)
            advanceTimeBy(200)
            answer(c)
            advanceTimeBy(60_000)
            runCurrent()
            assertEquals(
                200L,
                c.ui.value.summary
                    ?.medianMs,
            )
        }

    @Test
    fun leavingEarlyKeepsNothingAndTheNextSetStartsWhereTheLastEnded() =
        runTest {
            val last = DrillRecord(500, 10, 9, 1200, 2, 3, mapOf("F2" to 2))
            val store = MemoryDrillStore(listOf(last))
            val c = controller()
            c.setStore(store)
            runCurrent()
            assertEquals(listOf(last), c.sets.value)
            c.start()
            runCurrent()
            assertEquals(3, c.ui.value.level)
            answer(c)
            c.stop()
            advanceTimeBy(120_000)
            assertNull(c.ui.value.summary)
            assertEquals(listOf(last), store.sets)
            assertEquals(listOf(last), c.sets.value)
        }

    @Test
    fun theFileKeepsTheSetsAndSetsAsideOneItCannotRead() =
        runTest {
            val file = File(tmp.root, "drills-p.json")
            val sets = listOf(DrillRecord(2, 4, 3, 900, 1, 2, mapOf("C4" to 1)), DrillRecord(1, 1, 1, null, 1, 1))
            FileDrillStore(file).save(sets)
            assertEquals(sets, FileDrillStore(file).load())
            file.writeText("not json")
            val e = runCatching { FileDrillStore(file).load() }.exceptionOrNull()
            assertTrue(e is UnreadableHistoryException && e.setAside)
            assertFalse(file.exists())
            assertTrue(File(tmp.root, "drills-p.json.unreadable").exists())
            assertEquals(emptyList<DrillRecord>(), FileDrillStore(file).load())
        }

    @Test
    fun eachProfileHasItsOwnSetsAndTheDrillTakesTheKeys() =
        runTest {
            val list = Profiles.add(ProfileList(listOf(Profiles.legacyDefault()), null), "k1", "Mia", "cat")
            val store = MemoryProfileStore(list = list)
            val mine = DrillRecord(9, 3, 3, 800, 1, 2)
            store.drills("k1").sets = listOf(mine)
            val info = ScoreInfo("two.musicxml", "Two notes")
            val score = EventsScore(info, listOf(ExpectedEvent(1, 1.0, listOf(60))), fixtureScore("twinkle"))
            val practice = PracticeController { 0L }
            val core =
                AppCore(
                    backgroundScope,
                    ReadyBackend(score),
                    SilentSynth(),
                    MutableSharedFlow(),
                    practice,
                    clockMs = { testScheduler.currentTime },
                    profileStore = store,
                )
            runCurrent()
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertEquals(emptyList<DrillRecord>(), core.drill.sets.value)
            core.selectProfile("k1")
            runCurrent()
            assertEquals(listOf(mine), core.drill.sets.value)

            core.startDrill()
            runCurrent()
            assertEquals(Screen.DRILL, core.ui.value.screen)
            assertEquals(2, core.drill.ui.value.level)
            val p = checkNotNull(core.drill.ui.value.prompt)
            core.drill.onDrawn(p)
            core.onScreenKey(p.pitches.single(), true)
            core.onScreenKey(p.pitches.single(), false)
            assertEquals(1, core.drill.ui.value.answered)

            // Switching player leaves the drill, discards the open set and shows only the new player's sets.
            core.selectProfile(Profiles.DEFAULT_ID)
            runCurrent()
            assertEquals(Screen.HOME, core.ui.value.screen)
            assertFalse(core.drill.ui.value.running)
            assertEquals(emptyList<DrillRecord>(), core.drill.sets.value)
            assertEquals(listOf(mine), store.drills("k1").sets)
            assertNotNull(store.drills(Profiles.DEFAULT_ID))
        }

    /** Cross-platform rule (Windows #331/#336): a failed read is never empty history; no set, no write. */
    @Test
    fun aFailedReadKeepsStartOffUntilTryAgainReadsTheSavedLevel() =
        runTest {
            val old = DrillRecord(10, 4, 3, 900, 2, 3, mapOf("F2" to 1))
            val persisted = MemoryDrillStore(listOf(old))
            var failing = true
            var saves = 0
            val store =
                object : DrillStore {
                    override suspend fun load(): List<DrillRecord> = if (failing) throw IOException("busy") else persisted.load()

                    override suspend fun save(sets: List<DrillRecord>) {
                        saves++
                        persisted.save(sets)
                    }
                }
            val c = controller()
            c.setMs = 1_000
            c.setStore(store)
            assertEquals(HistoryRead.LOADING, c.historyRead.value)
            runCurrent()
            assertEquals(HistoryRead.FAILED, c.historyRead.value)
            assertEquals(emptyList<DrillRecord>(), c.sets.value)
            // Start does nothing: no level 1 set from sets that could not be read.
            c.start()
            advanceTimeBy(5_000)
            runCurrent()
            assertFalse(c.ui.value.running)
            assertNull(c.ui.value.prompt)
            assertNull(c.ui.value.summary)
            // Try again while still failing: still off, still nothing written.
            c.retryRead(thenStart = true)
            assertEquals(HistoryRead.LOADING, c.historyRead.value)
            runCurrent()
            assertEquals(HistoryRead.FAILED, c.historyRead.value)
            assertFalse(c.ui.value.running)
            assertEquals(0, saves)
            assertEquals(listOf(old), persisted.sets)
            // Readable again: Try again reads it and the set starts at the saved level.
            failing = false
            c.retryRead(thenStart = true)
            runCurrent()
            assertEquals(HistoryRead.READY, c.historyRead.value)
            assertEquals(listOf(old), c.sets.value)
            assertTrue(c.ui.value.running)
            assertEquals(3, c.ui.value.level)
            answer(c)
            advanceTimeBy(1_200)
            runCurrent()
            val newest = checkNotNull(c.ui.value.summary)
            assertEquals(listOf(newest, old), persisted.sets)
        }

    /** Start pressed while the sets are still being read waits for them, then starts at the saved level. */
    @Test
    fun startWhileReadingWaitsForTheSavedLevel() =
        runTest {
            val old = DrillRecord(10, 4, 3, 900, 2, 3)
            val slowRead = CompletableDeferred<List<DrillRecord>>()
            val store =
                object : DrillStore {
                    override suspend fun load(): List<DrillRecord> = slowRead.await()

                    override suspend fun save(sets: List<DrillRecord>) = Unit
                }
            val c = controller()
            c.setStore(store, "p")
            runCurrent()
            c.start()
            runCurrent()
            assertEquals(HistoryRead.LOADING, c.historyRead.value)
            assertFalse(c.ui.value.running)
            slowRead.complete(listOf(old))
            runCurrent()
            assertTrue(c.ui.value.running)
            assertEquals(3, c.ui.value.level)
        }

    /** Leaving while the sets are read cancels the wait: a set does not start by itself later. */
    @Test
    fun leavingWhileReadingStartsNothingLater() =
        runTest {
            val slowRead = CompletableDeferred<List<DrillRecord>>()
            val store =
                object : DrillStore {
                    override suspend fun load(): List<DrillRecord> = slowRead.await()

                    override suspend fun save(sets: List<DrillRecord>) = Unit
                }
            val c = controller()
            c.setStore(store, "p")
            c.start()
            c.stop()
            slowRead.complete(emptyList())
            runCurrent()
            assertEquals(HistoryRead.READY, c.historyRead.value)
            assertFalse(c.ui.value.running)
        }

    /** A file that could not be read and could not be moved aside stays failed and is never written. */
    @Test
    fun aFileThatCannotBeSetAsideIsNeverWritten() =
        runTest {
            var saves = 0
            val store =
                object : DrillStore {
                    override suspend fun load(): List<DrillRecord> = throw UnreadableHistoryException("Your sets could not be read", false)

                    override suspend fun save(sets: List<DrillRecord>) {
                        saves++
                    }
                }
            val c = controller()
            c.setStore(store, "p")
            runCurrent()
            assertEquals(HistoryRead.FAILED, c.historyRead.value)
            c.start()
            advanceTimeBy(120_000)
            runCurrent()
            assertFalse(c.ui.value.running)
            assertEquals(0, saves)
        }

    @Test
    fun anEngravingFailureStopsTheSetWithAMessage() =
        runTest {
            val store = MemoryDrillStore()
            for (engrave in listOf<suspend (String) -> String?>({ throw IllegalStateException("no renderer") }, { null })) {
                val c = controller(engrave)
                c.setStore(store)
                c.start()
                runCurrent()
                assertFalse(c.ui.value.running)
                assertFalse(c.ui.value.ready)
                assertNull(c.ui.value.summary)
                assertEquals(DrillController.ENGRAVE_ERROR, c.ui.value.error)
            }
            // Engraved, but the screen could not draw it.
            val c = controller()
            c.setStore(store)
            c.start()
            runCurrent()
            c.onDrawFailed(checkNotNull(c.ui.value.prompt))
            assertFalse(c.ui.value.running)
            assertEquals(DrillController.ENGRAVE_ERROR, c.ui.value.error)
            advanceTimeBy(120_000)
            assertTrue(store.sets.isEmpty())
        }

    @Test
    fun aSaveStillOnItsWayDoesNotRecreateADeletedProfilesSets() =
        runTest {
            val list = Profiles.add(ProfileList(listOf(Profiles.legacyDefault()), null), "k1", "Mia", "cat")
            val backing = MemoryProfileStore(list = list)
            val writing = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var persisted: List<DrillRecord> = emptyList()
            var deleted = false
            val slowStore =
                object : DrillStore {
                    override suspend fun load() = persisted

                    override suspend fun save(sets: List<DrillRecord>) {
                        writing.complete(Unit)
                        release.await()
                        persisted = sets
                    }
                }
            val profiles =
                object : ProfileStore by backing {
                    override fun drills(id: String): DrillStore = if (id == "k1") slowStore else backing.drills(id)

                    override suspend fun deleteHistory(id: String) {
                        backing.deleteHistory(id)
                        if (id == "k1") {
                            persisted = emptyList()
                            deleted = true
                        }
                    }
                }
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
                    profileStore = profiles,
                )
            runCurrent()
            core.selectProfile("k1")
            runCurrent()
            core.drill.setMs = 1_000
            core.startDrill()
            runCurrent()
            answer(core.drill)
            advanceTimeBy(1_200)
            runCurrent()
            assertTrue(writing.isCompleted)
            assertTrue(core.deleteProfile("k1"))
            runCurrent()
            assertTrue(deleted)
            release.complete(Unit)
            runCurrent()
            assertTrue("The save recreated the deleted profile's sets: $persisted", persisted.isEmpty())
        }

    @Test
    fun theFileStoreWritesNothingForADeletedProfile() =
        runTest {
            val store = FileProfileStore(tmp.root, kotlinx.coroutines.Dispatchers.Unconfined)
            val drills = store.drills("p")
            drills.save(listOf(DrillRecord(1, 1, 1, null, 1, 1)))
            store.deleteHistory("p")
            drills.save(listOf(DrillRecord(2, 1, 1, null, 1, 1)))
            assertEquals(emptyList<DrillRecord>(), store.drills("p").load())
        }
}
