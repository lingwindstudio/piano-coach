package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.FileProfileStore
import io.github.lingshf.pianocoach.history.MemoryPieceSettingsStore
import io.github.lingshf.pianocoach.history.MemoryProfileStore
import io.github.lingshf.pianocoach.history.PieceSettingsStore
import io.github.lingshf.pianocoach.history.ProfileStore
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.ui.AppCore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import pianocoach.practice.PieceSettings
import pianocoach.practice.PieceSettingsFile
import pianocoach.practice.Section
import pianocoach.profile.ProfileList
import pianocoach.profile.Profiles
import pianocoach.score.HandSelection
import java.io.File
import java.io.IOException

/** AN31: each profile keeps its practice settings of each piece across launches (R10.8, R14.7). */
@OptIn(ExperimentalCoroutinesApi::class)
class PieceSettingsAppTest {
    @get:Rule val tmp = TemporaryFolder()

    private val twinkle = fixtureScore("twinkle")
    private val cMajor = fixtureScore("c-major-scale")

    private fun backend(): ScoreBackend =
        object : ScoreBackend by ReadyBackend(twinkle) {
            override suspend fun listScores() = listOf(twinkle.info, cMajor.info)

            override suspend fun load(info: ScoreInfo): LoadedScore = if (info == cMajor.info) cMajor else twinkle

            override suspend fun load(
                info: ScoreInfo,
                fingering: io.github.lingshf.pianocoach.score.FingeringView,
            ) = load(info)
        }

    private fun TestScope.core(store: ProfileStore) =
        AppCore(backgroundScope, backend(), SilentSynth(), MutableSharedFlow(), profileStore = store).also { runCurrent() }

    private fun AppCore.shown() =
        ui.value.let { PieceSettings(it.hands, it.section, it.tempoPercent, it.tempoLadder, it.chunks, it.handsInTurn, it.metronome) }

    @Test
    fun eachPiecesSettingsAreKeptAcrossALaunch() =
        runTest(UnconfinedTestDispatcher()) {
            val dir = tmp.newFolder()
            val io = UnconfinedTestDispatcher(testScheduler)
            val first = core(FileProfileStore(dir, io))
            assertEquals(twinkle.info, first.ui.value.selected)
            first.setHands(HandSelection.LEFT)
            first.setSection(Section(1, 2))
            first.setTempoPercent(65)
            first.setTempoLadder(true)
            first.setHandsInTurn(true)
            first.setMetronome(true)
            runCurrent()
            val mine = PieceSettings(HandSelection.LEFT, Section(1, 2), 65, tempoLadder = true, handsInTurn = true, metronome = true)
            assertEquals(mine, first.shown())

            first.selectScore(cMajor.info)
            runCurrent()
            assertEquals("another piece opens with its own (default) settings, the metronome too (R14.7)", PieceSettings(), first.shown())
            first.setChunks(true)
            first.selectScore(twinkle.info)
            runCurrent()
            assertEquals(mine, first.shown())
            first.close()

            val second = core(FileProfileStore(dir, io))
            assertEquals(twinkle.info, second.ui.value.selected)
            assertEquals("restored after a new launch", mine, second.shown())
            assertEquals(HandSelection.BOTH, second.practiceHands())
            second.selectScore(cMajor.info)
            runCurrent()
            assertEquals(PieceSettings(chunks = true), second.shown())
            assertTrue(File(dir, "settings-${Profiles.DEFAULT_ID}.json").exists())
            second.close()
        }

    @Test
    fun eachProfileHasItsOwnSettingsOfAPiece() =
        runTest(UnconfinedTestDispatcher()) {
            var list = ProfileList(listOf(Profiles.legacyDefault()), null)
            list = Profiles.add(list, "k1", "Mia", "cat")
            val store = MemoryProfileStore(list = list)
            val core = core(store)
            core.selectProfile("p1")
            runCurrent()
            core.setMetronome(true)
            core.setHands(HandSelection.RIGHT)

            core.selectProfile("k1")
            runCurrent()
            assertEquals("Mia's own settings of the piece", PieceSettings(), core.shown())
            core.setTempoPercent(80)

            core.selectProfile("p1")
            runCurrent()
            assertEquals(PieceSettings(HandSelection.RIGHT, metronome = true), core.shown())
            core.selectProfile("k1")
            runCurrent()
            assertEquals(PieceSettings(tempoPercent = 80), core.shown())

            val piece = AppCore.historyId(twinkle.info)
            assertEquals(mapOf(piece to PieceSettings(HandSelection.RIGHT, metronome = true)), store.settings("p1").load())
            assertEquals(mapOf(piece to PieceSettings(tempoPercent = 80)), store.settings("k1").load())

            // Back to the defaults: nothing is kept for the piece. A deleted profile's settings go with it.
            core.setTempoPercent(100)
            runCurrent()
            assertEquals(emptyMap<String, PieceSettings>(), store.settings("k1").load())
            core.setMetronome(true)
            assertTrue(core.deleteProfile("k1"))
            runCurrent()
            assertFalse("k1" in store.settings)
            core.close()
        }

    @Test
    fun aSavedSectionThePieceNoLongerHasIsDropped() =
        runTest(UnconfinedTestDispatcher()) {
            val dir = tmp.newFolder()
            val piece = AppCore.historyId(twinkle.info)
            File(dir, "settings-${Profiles.DEFAULT_ID}.json").writeText(
                PieceSettingsFile.encode(mapOf(piece to PieceSettings(HandSelection.LEFT, Section(90, 95), metronome = true))),
            )
            val core = core(FileProfileStore(dir, UnconfinedTestDispatcher(testScheduler)))
            assertNull(core.ui.value.section)
            assertEquals(PieceSettings(HandSelection.LEFT, metronome = true), core.shown())
            core.close()
        }

    /** A profile's settings store whose reads wait for [gate] and fail while [failures] remain. */
    private class SlowSettings(
        val base: PieceSettingsStore,
    ) : PieceSettingsStore {
        var gate: CompletableDeferred<Unit>? = null
        var failures = 0
        var reads = 0

        override suspend fun load(): Map<String, PieceSettings> {
            reads++
            gate?.await()
            if (failures > 0) {
                failures--
                throw IOException("disk busy")
            }
            return base.load()
        }

        override suspend fun save(pieces: Map<String, PieceSettings>) = base.save(pieces)
    }

    private fun twoPlayers(slow: SlowSettings): Pair<MemoryProfileStore, ProfileStore> {
        var list = ProfileList(listOf(Profiles.legacyDefault()), null)
        list = Profiles.add(list, "k1", "Mia", "cat")
        val base = MemoryProfileStore(list = list)
        return base to
            object : ProfileStore by base {
                override fun settings(id: String) = if (id == "k1") slow else base.settings(id)
            }
    }

    @Test
    fun aChangeMadeBeforeTheProfilesSettingsAreReadIsKept() =
        runTest(UnconfinedTestDispatcher()) {
            val piece = AppCore.historyId(twinkle.info)
            val (base, store) = twoPlayers(SlowSettings(MemoryPieceSettingsStore()))
            val slow = store.settings("k1") as SlowSettings
            slow.base.save(mapOf(piece to PieceSettings(HandSelection.LEFT, tempoPercent = 70)))
            slow.gate = CompletableDeferred()
            val core = core(store)
            core.selectProfile("p1")
            runCurrent()

            core.selectProfile("k1")
            runCurrent()
            core.setMetronome(true)
            slow.gate!!.complete(Unit)
            runCurrent()
            assertEquals("the change is not replaced by the late read", PieceSettings(metronome = true), core.shown())
            assertEquals(mapOf(piece to PieceSettings(metronome = true)), slow.base.load())
            assertTrue(base.settings("p1").pieces.isEmpty())
            core.close()
        }

    @Test
    fun settingsThatCouldNotBeReadAreReadAgainWhenTheProfileIsChosen() =
        runTest(UnconfinedTestDispatcher()) {
            val piece = AppCore.historyId(twinkle.info)
            val (_, store) = twoPlayers(SlowSettings(MemoryPieceSettingsStore()))
            val slow = store.settings("k1") as SlowSettings
            slow.base.save(mapOf(piece to PieceSettings(HandSelection.LEFT, tempoPercent = 70)))
            slow.failures = 1
            val core = core(store)
            core.selectProfile("k1")
            runCurrent()
            assertEquals(PieceSettings(), core.shown())
            core.setMetronome(true)
            runCurrent()
            assertEquals(
                "nothing is written over settings that could not be read",
                PieceSettings(HandSelection.LEFT, tempoPercent = 70),
                slow.base.load()[piece],
            )

            core.selectProfile("p1")
            runCurrent()
            core.selectProfile("k1")
            runCurrent()
            assertEquals(2, slow.reads)
            assertEquals("the change made meanwhile is kept and written", PieceSettings(metronome = true), core.shown())
            assertEquals(PieceSettings(metronome = true), slow.base.load()[piece])
            core.close()
        }

    @Test
    fun aRunStartedBeforeTheProfilesSettingsAreReadKeepsGoingWithItsSettings() =
        runTest(UnconfinedTestDispatcher()) {
            val piece = AppCore.historyId(twinkle.info)
            val (_, store) = twoPlayers(SlowSettings(MemoryPieceSettingsStore()))
            val slow = store.settings("k1") as SlowSettings
            slow.base.save(mapOf(piece to PieceSettings(HandSelection.LEFT, tempoPercent = 70)))
            slow.gate = CompletableDeferred()
            val core = core(store)
            core.selectProfile("p1")
            runCurrent()

            core.selectProfile("k1")
            runCurrent()
            core.practise(twinkle.info)
            for (pitch in core.practice.view.value!!
                .current.pitches) {
                core.onScreenKey(pitch, true)
                core.onScreenKey(pitch, false)
            }
            runCurrent()
            assertEquals(1, core.practice.report()!!.completedEvents)
            slow.gate!!.complete(Unit)
            runCurrent()
            assertEquals("the late read does not restart the run", 1, core.practice.report()!!.completedEvents)
            assertEquals(PieceSettings(), core.shown())
            assertEquals("the run's settings become the piece's own", emptyMap<String, PieceSettings>(), slow.base.load())
            core.close()
        }
}
