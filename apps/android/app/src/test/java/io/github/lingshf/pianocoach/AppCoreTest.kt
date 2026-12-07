package io.github.lingshf.pianocoach

import io.github.lingshf.pianocoach.history.HistoryStore
import io.github.lingshf.pianocoach.history.MemoryHistoryStore
import io.github.lingshf.pianocoach.playback.Synth
import io.github.lingshf.pianocoach.score.FingeringStore
import io.github.lingshf.pianocoach.score.FingeringView
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.MemoryFingeringStore
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.score.ScorePage
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.FingerPick
import io.github.lingshf.pianocoach.ui.PracticeMode
import io.github.lingshf.pianocoach.ui.PracticeShortcut
import io.github.lingshf.pianocoach.ui.Screen
import io.github.lingshf.pianocoach.ui.settingsSummary
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import pianocoach.input.KeyEvent
import pianocoach.practice.ChunkVisit
import pianocoach.practice.ChunksRecord
import pianocoach.practice.HandsRecord
import pianocoach.practice.HandsVisit
import pianocoach.practice.HistoryEntry
import pianocoach.practice.LadderRecord
import pianocoach.practice.LadderStep
import pianocoach.practice.MeasureErrors
import pianocoach.practice.Section
import pianocoach.score.Bilingual
import pianocoach.score.ExpectedEventBuilder
import pianocoach.score.FingerMark
import pianocoach.score.FingerMarks
import pianocoach.score.FingeredNote
import pianocoach.score.FingeringDisplay
import pianocoach.score.HandSelection
import pianocoach.score.ImportDetails
import pianocoach.score.LibraryCatalog
import pianocoach.score.LibraryFilter
import pianocoach.score.ScoreImport
import pianocoach.score.TagFacet
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentLinkedDeque
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** AppCore orchestration with a fake Score backend and synth: no Verovio, audio or device. */
@OptIn(ExperimentalCoroutinesApi::class)
class AppCoreTest {
    private val fixtures = File(System.getProperty("fixtures.dir") ?: "../../../fixtures")

    private fun score(name: String) =
        LoadedScore(
            ScoreInfo("$name.musicxml", name),
            ExpectedEventBuilder.parseTimemap(File(fixtures, "verovio/$name.timemap.json").readText()),
            ExpectedEventBuilder.parseMei(File(fixtures, "verovio/$name.mei").readText()),
            ExpectedEventBuilder.parsePitchMap(File(fixtures, "verovio/$name.pitches.json").readText()),
        )

    private val cMajor = score("c-major-scale")
    private val twinkle = score("twinkle")

    /** Loads and renders complete only when the test says so, in any order. */
    private class FakeBackend(val scores: List<LoadedScore>) : ScoreBackend {
        val loads = mutableListOf<Pair<String, CompletableDeferred<LoadedScore>>>()
        val renders = mutableListOf<Pair<Int, CompletableDeferred<List<ScorePage>>>>()

        val imported = mutableListOf<ScoreInfo>()

        override suspend fun listScores() = scores.map { it.info } + imported

        override suspend fun catalog() =
            LibraryCatalog(
                emptyList(),
                listOf(
                    TagFacet("skill", Bilingual("技巧", "Skill"), mapOf("folk" to Bilingual("", "Folk"), "hands-together" to Bilingual("", "Hands together"))),
                ),
                emptyList(),
            )

        var deleteFails = false

        override suspend fun importScore(
            displayName: () -> String,
            open: () -> InputStream,
        ): ScoreInfo {
            val xml = ScoreImport.musicXml(open().use { ScoreImport.readBounded(it) })
            val name = ScoreImport.storedName(displayName(), imported.map { it.asset }.toSet())
            return ScoreInfo(name, name, imported = true).withDetails(ImportDetails.prefill(xml, name)).also { imported += it }
        }

        override suspend fun saveDetails(
            info: ScoreInfo,
            details: ImportDetails,
        ): ScoreInfo {
            val saved = info.withDetails(details)
            imported.replaceAll { if (it.asset == info.asset) saved else it }
            return saved
        }

        override suspend fun deleteScore(info: ScoreInfo) {
            if (deleteFails) throw java.io.IOException("the stored copy could not be removed")
            imported.remove(info)
        }

        override suspend fun load(info: ScoreInfo) = CompletableDeferred<LoadedScore>().also { loads += info.asset to it }.await()

        override suspend fun render(
            score: LoadedScore,
            widthDp: Int,
            heightDp: Int,
            scale: Int,
        ): List<ScorePage> = svgs?.let(ScorePage::of) ?: CompletableDeferred<List<ScorePage>>().also { renders += widthDp to it }.await()

        /** Engraved pages to return at once, through the engine's own page reading. */
        var svgs: List<String>? = null

        /** The fingering each render was asked to draw, in order. */
        val fingerings = mutableListOf<FingeringView>()

        /** The notes [noteAt] knows, by id. */
        var fingered = mapOf<String, FingeredNote>()

        override suspend fun render(
            score: LoadedScore,
            widthDp: Int,
            heightDp: Int,
            scale: Int,
            fingering: FingeringView,
        ): List<ScorePage> {
            fingerings += fingering
            return render(score, widthDp, heightDp, scale)
        }

        override suspend fun noteAt(
            score: LoadedScore,
            noteId: String,
            fingering: FingeringView,
        ): FingeredNote? {
            noteGate?.await()
            return fingered[noteId]
        }

        /** When set, [noteAt] answers only once it completes. */
        var noteGate: CompletableDeferred<Unit>? = null

        fun pending(asset: String) = loads.last { it.first == asset }.second

        fun finishLoad(score: LoadedScore) = pending(score.info.asset).complete(score)
    }

    private class FakeSynth(var error: String? = null) : Synth {
        val on = mutableListOf<Int>()
        val off = mutableListOf<Int>()
        val sounding = mutableSetOf<Int>()

        override fun start() = error

        override fun stop() {}

        override fun noteOn(
            pitch: Int,
            velocity: Int,
        ) {
            on += pitch
            sounding += pitch
        }

        override fun noteOff(pitch: Int) {
            off += pitch
            sounding -= pitch
        }

        val pedal = mutableListOf<Boolean>()

        override fun sustain(down: Boolean) {
            pedal += down
        }

        override fun allNotesOff() {
            sounding.clear()
        }
    }

    /** Runs queued work newest first, so a retired run's leftover work can come after a new run's. */
    private class NewestFirstDispatcher : CoroutineDispatcher() {
        val tasks = ConcurrentLinkedDeque<Runnable>()

        override fun dispatch(
            context: CoroutineContext,
            block: Runnable,
        ) {
            tasks.addLast(block)
        }

        fun runNewestFirst() {
            while (true) (tasks.pollLast() ?: return).run()
        }
    }

    private class Harness(
        scope: TestScope,
        val backend: FakeBackend,
        val synth: FakeSynth = FakeSynth(),
        clock: () -> Long = { 1000 },
        demoContext: CoroutineContext = EmptyCoroutineContext,
        val fingering: MemoryFingeringStore = MemoryFingeringStore(),
        readGate: CompletableDeferred<Unit>? = null,
        history: HistoryStore = MemoryHistoryStore(),
    ) {
        val keys = MutableSharedFlow<KeyEvent>(extraBufferCapacity = 64)
        val core =
            AppCore(
                scope.backgroundScope,
                backend,
                synth,
                keys,
                clockMs = clock,
                historyStore = history,
                demoContext = demoContext,
                fingeringStore =
                    readGate?.let { GatedFingeringStore(fingering, it) } ?: fingering,
            )

        fun expected() =
            core.practice.view.value!!
                .current.pitches

        fun play(pitch: Int) = check(keys.tryEmit(KeyEvent.Played(pitch, 90, 1000)))
    }

    private fun TestScope.harness(
        vararg scores: LoadedScore,
        synth: FakeSynth = FakeSynth(),
        clock: () -> Long = { 1000 },
        fingering: MemoryFingeringStore = MemoryFingeringStore(),
        readGate: CompletableDeferred<Unit>? = null,
        history: HistoryStore = MemoryHistoryStore(),
    ): Harness {
        val h = Harness(this, FakeBackend(scores.toList()), synth, clock, fingering = fingering, readGate = readGate, history = history)
        runCurrent()
        return h
    }

    @Test
    fun keysAreNeverGradedDuringTheDemoAndRebuildsStopIt() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()

            for (rebuild in listOf<() -> Unit>(
                { h.core.restartPractice() },
                { h.core.setHands(HandSelection.RIGHT) },
                { h.core.setSection(Section(1, 2)) },
                { h.core.setGoal(4) },
            )) {
                h.core.toggleDemo()
                assertTrue(h.core.ui.value.demoPlaying)
                h.expected().forEach { h.play(it) }
                h.expected().forEach { h.core.onScreenKey(it, down = true) }
                assertEquals(
                    "no key graded during the demo",
                    0,
                    h.core.practice.view.value!!
                        .cursor,
                )

                rebuild()
                assertFalse("a rebuild stops the demo", h.core.ui.value.demoPlaying)
                assertFalse(
                    "the new practice runs",
                    h.core.practice.view.value!!
                        .paused,
                )
                runCurrent()
                assertFalse("the stopped demo does not come back", h.core.ui.value.demoPlaying)
                h.expected().forEach { h.play(it) }
                assertEquals(
                    "keys are graded again",
                    1,
                    h.core.practice.view.value!!
                        .cursor,
                )
                h.core.restartPractice()
            }
        }

    @Test
    fun aDemoThatEndsOnItsOwnResumesPractice() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setSection(Section(1, 1))
            h.core.toggleDemo()
            assertTrue(
                h.core.practice.view.value!!
                    .paused,
            )
            advanceTimeBy(60_000)
            runCurrent()
            assertFalse(h.core.ui.value.demoPlaying)
            assertFalse(
                h.core.practice.view.value!!
                    .paused,
            )
            assertTrue(h.synth.on.isNotEmpty())
        }

    @Test
    fun aStoppedDemoFinishingLateNeverReleasesTheNextDemosNotes() =
        runTest(UnconfinedTestDispatcher()) {
            val demoThread = NewestFirstDispatcher()
            val h = Harness(this, FakeBackend(listOf(cMajor)), demoContext = demoThread)
            runCurrent()
            h.backend.finishLoad(cMajor)
            runCurrent()
            val first =
                h.core
                    .demoSteps()
                    .first()
                    .on
                    .toSet()
            assertTrue(first.isNotEmpty())

            h.core.toggleDemo()
            demoThread.runNewestFirst()
            assertEquals(first, h.synth.sounding)

            // Stop, then start again before the stopped run has finished: the new run goes first.
            h.core.toggleDemo()
            h.core.toggleDemo()
            assertTrue(h.core.ui.value.demoPlaying)
            demoThread.runNewestFirst()
            runCurrent()
            assertTrue(h.core.ui.value.demoPlaying)
            assertEquals("the old run's final release does not silence the new run", first, h.synth.sounding)
        }

    @Test
    fun aPageThatCannotBeDrawnIsShownUnlessItsEngravingWasReplaced() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.svgs = listOf(File(fixtures, "verovio/twinkle.page1.svg").readText())
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.setViewport(800, 600, 40)
            runCurrent()
            val old =
                h.core.ui.value.pages
                    .single()
            h.backend.svgs = listOf(File(fixtures, "verovio/twinkle.page1.svg").readText() + "<!-- re-engraved -->")
            h.core.setViewport(900, 600, 40)
            runCurrent()
            h.core.pageFailed(old, "bad")
            assertNull("a replaced page's failure is not shown", h.core.ui.value.error)

            h.core.pageFailed(h.core.ui.value.pages[0], "bad")
            assertEquals("Could not draw page 1 of the score: bad", h.core.ui.value.error)
        }

    @Test
    fun leavingThePracticeScreenPausesTheRunAndBackReturnsWhereItWasOpened() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Screen.HOME, h.core.ui.value.screen)

            h.core.navigate(Screen.LIBRARY)
            h.core.practise(twinkle.info)
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertFalse(
                h.core.practice.view.value!!
                    .paused,
            )

            h.core.navigate(Screen.SETTINGS)
            assertTrue(
                "practice waits while away",
                h.core.practice.view.value!!
                    .paused,
            )
            h.core.navigate(Screen.PRACTICE)
            h.core.back()
            assertEquals("Back goes where practice was last opened from", Screen.SETTINGS, h.core.ui.value.screen)
            assertEquals(twinkle.info, h.core.ui.value.selected)
        }

    @Test
    fun aLostPianoPausesPracticeUntilItIsBackButTheSettingsPauseStays() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.practise(twinkle.info)
            val paused = {
                h.core.practice.view.value!!
                    .paused
            }

            h.core.pianoLost()
            assertTrue("a disconnect pauses practice", paused())
            h.core.pianoBack()
            assertFalse("the piano coming back resumes it", paused())

            h.core.pausePractice()
            assertTrue(paused())
            h.core.pianoLost()
            h.core.pianoBack()
            assertTrue("a pause the player chose is never undone by a reconnect", paused())
        }

    @Test
    fun aPieceDetailOpensPracticeAndBackRetracesTheWay() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor, twinkle)
            h.backend.finishLoad(cMajor)
            runCurrent()

            h.core.navigate(Screen.LIBRARY)
            h.core.openPiece(twinkle.info)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Screen.DETAIL, h.core.ui.value.screen)
            assertEquals(twinkle.info, h.core.ui.value.selected)

            h.core.setTempoPreset(75)
            assertEquals(75, h.core.ui.value.tempoPercent)
            assertEquals(0.75, h.core.ui.value.demoTempo, 1e-9)

            h.core.navigate(Screen.PRACTICE)
            h.core.back()
            assertEquals("practice goes back to the detail", Screen.DETAIL, h.core.ui.value.screen)
            h.core.back()
            assertEquals("the detail goes back where it was opened", Screen.LIBRARY, h.core.ui.value.screen)

            h.core.navigate(Screen.HOME)
            h.core.openPiece(twinkle.info)
            h.core.listen()
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertTrue("Listen plays the demo", h.core.ui.value.demoPlaying)
            h.core.back()
            assertFalse("leaving practice stops the demo", h.core.ui.value.demoPlaying)
            h.core.back()
            assertEquals(Screen.HOME, h.core.ui.value.screen)
        }

    /** P2 Listen first (D8/R7): one tap plays the selected hands and section while the cursor follows. */
    @Test
    fun listenPlaysTheSelectedHandsAndSectionWithTheCursorFollowing() =
        runTest(UnconfinedTestDispatcher()) {
            fun measure(n: Int) =
                twinkle.mei.notes.values
                    .first { it.measureNumber == n }
                    .measureId
            val h = harness(twinkle)
            h.core.openPiece(twinkle.info)
            h.core.listen()
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertFalse("nothing plays before the piece has loaded", h.core.ui.value.demoPlaying)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertTrue("Listen tapped while the piece loads plays once it has loaded", h.core.ui.value.demoPlaying)
            h.core.toggleDemo()

            h.core.setHands(HandSelection.RIGHT)
            h.core.setSection(Section(9, 12))
            val events = h.core.sectionEvents()
            val pitches = events.flatMap { it.pitches }.toSet()
            val steps = h.core.demoSteps()
            assertEquals("the selected hand of the section, nothing else", pitches, steps.flatMap { it.on }.toSet())
            assertEquals(measure(9), steps.firstNotNullOf { it.measure })
            assertEquals(measure(12), steps.last { it.measure != null }.measure)

            val followed = mutableListOf<String>()
            h.core.followListener = { followed += it }
            h.synth.on.clear()
            h.core.listen()
            assertTrue("Listen from practice is one tap", h.core.ui.value.demoPlaying)
            repeat(200) { if (followed.distinct().size < 2) advanceTimeBy(100) }
            runCurrent()
            assertEquals("the cursor follows from the section start", listOf(measure(9), measure(10)), followed.distinct().take(2))
            assertTrue(h.synth.on.isNotEmpty())
            assertTrue("only the right hand's notes of the section sound", h.synth.on.all { it in pitches })
            h.core.toggleDemo()
        }

    @Test
    fun theTransportsListenWaitsForALoadingPieceAndATapAgainCancelsIt() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.core.navigate(Screen.PRACTICE)
            h.core.toggleDemo()
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertTrue("the transport's Listen plays once the piece has loaded", h.core.ui.value.demoPlaying)
            h.core.toggleDemo()
            assertFalse("and a second tap stops it", h.core.ui.value.demoPlaying)

            h.core.selectScore(twinkle.info)
            h.core.toggleDemo()
            h.core.toggleDemo()
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertFalse("a second tap while loading cancels the queued Listen", h.core.ui.value.demoPlaying)
        }

    @Test
    fun goingToTheBackgroundCancelsAListenQueuedWhileLoading() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.core.openPiece(twinkle.info)
            h.core.listen()
            h.core.onBackground()
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertFalse("Listen never starts by itself after the background", h.core.ui.value.demoPlaying)
        }

    @Test
    fun listenTappedWhileLoadingIsDroppedWhenPracticeIsLeft() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.core.openPiece(twinkle.info)
            h.core.listen()
            h.core.back()
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertFalse(h.core.ui.value.demoPlaying)
            h.core.navigate(Screen.PRACTICE)
            assertFalse("returning to practice does not start it either", h.core.ui.value.demoPlaying)
        }

    @Test
    fun aStaleLoadNeverOverwritesTheNewSelection() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor, twinkle)
            h.backend.finishLoad(cMajor)
            runCurrent()
            assertNotNull(h.core.practice.view.value)

            h.core.selectScore(twinkle.info)
            assertNull("the old practice stops while the new score loads", h.core.practice.view.value)
            h.core.toggleDemo()
            assertFalse("nothing to demo while loading", h.core.ui.value.demoPlaying)

            h.core.selectScore(cMajor.info)
            h.core.selectScore(twinkle.info)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(twinkle.pitches, h.core.ui.value.pitches)
            val twinkleFirst = h.expected()

            h.backend.pending(cMajor.info.asset).completeExceptionally(IllegalStateException("late failure"))
            runCurrent()
            assertEquals(twinkle.info, h.core.ui.value.selected)
            assertEquals(twinkle.pitches, h.core.ui.value.pitches)
            assertEquals(twinkleFirst, h.expected())
            assertNull("a stale failure is not shown", h.core.ui.value.error)
            assertFalse(h.core.ui.value.loading)
        }

    @Test
    fun aPageThatCannotBeFollowedFailsTheEngravingVisibly() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.svgs = listOf(File(fixtures, "verovio/twinkle.page1.svg").readText(), "<svg/>")
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.setViewport(800, 600, 40)
            runCurrent()
            assertEquals("Could not lay out page 2 of the score: the page has no size (viewBox)", h.core.ui.value.error)
            assertTrue(
                "no half-followable pages are shown",
                h.core.ui.value.pages
                    .isEmpty(),
            )

            h.backend.svgs = listOf(File(fixtures, "verovio/twinkle.page1.svg").readText())
            h.core.setViewport(900, 600, 40)
            runCurrent()
            assertEquals(1, h.core.ui.value.pages.size)
            assertTrue(
                h.core.ui.value.pages[0]
                    .layout.systems
                    .isNotEmpty(),
            )
        }

    @Test
    fun onlyTheLatestRenderIsPublished() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setViewport(800, 600, 40)
            h.core.setViewport(1200, 600, 40)
            val (w2, latest) = h.backend.renders.last()
            assertEquals(1200, w2)
            latest.complete(listOf(ScorePage("new")))
            h.backend.renders
                .first()
                .second
                .complete(listOf(ScorePage("old")))
            runCurrent()
            assertEquals(listOf(ScorePage("new")), h.core.ui.value.pages)

            h.core.setViewport(900, 600, 40)
            h.core.selectScore(cMajor.info)
            h.backend.renders
                .last()
                .second
                .complete(listOf(ScorePage("stale")))
            runCurrent()
            assertTrue(
                "a render for the previous selection is dropped",
                h.core.ui.value.pages
                    .isEmpty(),
            )
        }

    @Test
    fun theReportOpensWhenAOneEventSectionReachesItsGoal() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setHands(HandSelection.LEFT)
            h.core.setSection(Section(1, 1))
            h.core.setGoal(2)
            val pitches = h.expected()
            assertEquals(
                "one expected event in the section",
                1,
                h.core.practice.view.value!!
                    .totalEvents,
            )
            pitches.forEach { h.play(it) }
            assertNull(h.core.ui.value.report)
            pitches.forEach { h.play(it) }
            assertTrue(
                h.core.practice.view.value!!
                    .finished,
            )
            assertEquals(
                0,
                h.core.practice.view.value!!
                    .cursor,
            )
            val report = h.core.ui.value.report
            assertNotNull("the finished report is shown", report)
            assertTrue(report!!.goalReached)
        }

    @Test
    fun missingAudioIsShownAndTheDemoDoesNotPretendToPlay() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth(error = "no audio")
            val h = harness(cMajor, synth = synth)
            h.backend.finishLoad(cMajor)
            runCurrent()
            assertEquals("no audio", h.core.ui.value.audioError)
            h.core.toggleDemo()
            assertFalse(h.core.ui.value.demoPlaying)
            assertFalse(
                h.core.practice.view.value!!
                    .paused,
            )

            synth.error = null
            h.core.toggleDemo()
            assertTrue("audio is retried", h.core.ui.value.demoPlaying)
            assertNull(h.core.ui.value.audioError)
        }

    @Test
    fun importedScoreIsListedAndSelectedAndCanBeRemoved() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()

            val xml = "<score-partwise><work><work-title>My Song</work-title></work></score-partwise>"
            h.core.importScore({ "my song.xml" }) { xml.byteInputStream() }
            runCurrent()
            val mine = h.core.ui.value.selected!!
            assertTrue(mine.imported)
            assertEquals("My Song", mine.title)
            assertEquals(listOf(cMajor.info, mine), h.core.ui.value.scores)
            assertTrue("the imported score is loading", h.core.ui.value.loading)
            assertEquals("the imported piece opens for practice", Screen.PRACTICE, h.core.ui.value.screen)
            assertFalse(h.core.ui.value.importing)
            assertNull(h.core.ui.value.importError)

            h.core.deleteScore(cMajor.info)
            runCurrent()
            assertEquals("bundled scores cannot be removed", 2, h.core.ui.value.scores.size)

            h.backend.deleteFails = true
            h.core.deleteScore(mine)
            runCurrent()
            assertTrue(
                h.core.ui.value.importError!!
                    .contains("could not be removed"),
            )
            assertEquals("a failed removal keeps the list", listOf(cMajor.info, mine), h.core.ui.value.scores)
            assertEquals("and the selection", mine, h.core.ui.value.selected)

            h.backend.deleteFails = false
            h.core.deleteScore(mine)
            runCurrent()
            assertNull(h.core.ui.value.importError)
            assertEquals(listOf(cMajor.info), h.core.ui.value.scores)
            assertEquals("removing the selected score selects the first", cMajor.info, h.core.ui.value.selected)
        }

    @Test
    fun anImportAsksForItsLibraryDetailsPrefilledFromTheFileAndSavingThemKeepsTheLoadedScore() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()

            val xml =
                "<score-partwise><work><work-title>小星星 / Twinkle</work-title></work>" +
                    "<identification><creator type=\"composer\">Mozart</creator></identification></score-partwise>"
            h.core.importScore({ "twinkle.xml" }) { xml.byteInputStream() }
            runCurrent()
            val mine = h.core.ui.value.editingDetails!!
            assertEquals("the details open for the new piece", mine, h.core.ui.value.selected)
            assertEquals(ImportDetails(Bilingual("小星星", "Twinkle"), Bilingual("", "Mozart")), mine.details)
            val loads = h.backend.loads.size

            h.core.closeDetails()
            assertNull(h.core.ui.value.editingDetails)
            assertEquals(
                "closing keeps the prefilled details",
                mine,
                h.core.ui.value.scores
                    .last(),
            )

            h.core.editDetails(mine)
            h.core.saveDetails(mine, ImportDetails(Bilingual("", "Twinkle"), tags = setOf("my-own")))
            runCurrent()
            assertEquals("a tag outside the catalog is refused", "These tags are not in the library: my-own", h.core.ui.value.detailsError)
            assertEquals(mine, h.core.ui.value.editingDetails)
            val details = ImportDetails(Bilingual("小星星", "Twinkle Twinkle"), Bilingual("莫扎特", "Mozart"), 2, setOf("folk", "hands-together"))
            h.core.saveDetails(mine, details)
            runCurrent()
            val saved = h.core.ui.value.selected!!
            assertNull(h.core.ui.value.editingDetails)
            assertEquals(details, saved.details)
            assertEquals(
                saved,
                h.core.ui.value.scores
                    .last(),
            )
            assertEquals("the loaded score is not loaded again", loads, h.backend.loads.size)

            // It is now in the library like a built-in piece: level, tag and search filters find it.
            val library = LibraryCatalog(emptyList(), emptyList(), emptyList())
            val scores = h.core.ui.value.scores

            fun find(filter: LibraryFilter) = library.select(scores, filter, { it.piece }, { it.title })
            assertEquals(listOf(saved), find(LibraryFilter(level = 2)))
            assertEquals(listOf(saved), find(LibraryFilter(tags = setOf("hands-together"))))
            assertEquals(listOf(saved), find(LibraryFilter(query = "莫扎特")))

            h.core.deleteScore(saved)
            runCurrent()
            h.core.editDetails(cMajor.info)
            assertNull("a bundled piece has no editable details", h.core.ui.value.editingDetails)
        }

    @Test
    fun importedPiecesWhoseSavedDetailsCannotBeReadAreNamedInANotice() =
        runTest(UnconfinedTestDispatcher()) {
            val backend = FakeBackend(listOf(cMajor))
            backend.imported += ScoreInfo("Mine.musicxml", "Mine", imported = true, detailsUnreadable = true)
            val h = Harness(this, backend)
            h.backend.finishLoad(cMajor)
            runCurrent()
            val notice = h.core.ui.value.importError
            assertTrue("$notice", notice!!.startsWith("The saved details of Mine could not be read. They are kept"))
        }

    @Test
    fun aRejectedImportShowsWhyAndKeepsTheCurrentScore() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.finishLoad(cMajor)
            runCurrent()
            val before = h.core.practice.view.value

            h.core.importScore({ "notes.xml" }) { "<html></html>".byteInputStream() }
            runCurrent()
            assertEquals(cMajor.info, h.core.ui.value.selected)
            assertEquals(listOf(cMajor.info), h.core.ui.value.scores)
            assertTrue(
                h.core.ui.value.importError!!
                    .contains("not MusicXML"),
            )
            assertFalse(h.core.ui.value.importing)
            assertTrue("practice is untouched", before === h.core.practice.view.value)
            assertEquals("a failed import stays where it was", Screen.HOME, h.core.ui.value.screen)

            h.core.importScore({ "broken.xml" }) { throw java.io.IOException("permission revoked") }
            runCurrent()
            assertTrue(
                h.core.ui.value.importError!!
                    .contains("permission revoked"),
            )
            h.core.dismissImportError()
            assertNull(h.core.ui.value.importError)
        }

    /** A c-major tempo run on virtual time: the app clock is the test scheduler's clock. */
    private fun TestScope.tempoHarness(synth: FakeSynth = FakeSynth()): Harness {
        val h = harness(cMajor, synth = synth, clock = { testScheduler.currentTime })
        h.backend.finishLoad(cMajor)
        runCurrent()
        h.core.setMode(PracticeMode.TEMPO)
        return h
    }

    private fun Harness.tempoView() = core.tempo.view.value!!

    private fun TestScope.playAt(
        h: Harness,
        songMs: Double,
        pitches: List<Int>,
    ) {
        val start = testScheduler.currentTime - h.tempoView().songMs
        advanceTimeBy((start + songMs).toLong() - testScheduler.currentTime)
        runCurrent()
        pitches.forEach { check(h.keys.tryEmit(KeyEvent.Played(it, 90, testScheduler.currentTime))) }
        runCurrent()
    }

    @Test
    fun tempoModeGradesKeysAgainstTheClockAndReportsTiming() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = tempoHarness(synth)
            assertFalse("the metronome is off by default", h.core.ui.value.metronome)
            h.core.setMetronome(true)
            val v = h.tempoView()
            assertEquals("c-major-scale is marked 80 BPM", 80.0, v.bpm, 0.001)
            assertFalse(v.started)
            h.play(v.nextEvent!!.pitches.first())
            assertEquals("keys before Start are not graded", 0, h.tempoView().next)

            h.core.startTempo()
            runCurrent()
            assertTrue(h.tempoView().countingIn)
            val due0 = h.tempoView().nextDueMs!!
            assertEquals("the count-in is a measure of clicks", v.countInBeats * v.beatMs, due0, 0.001)

            playAt(h, due0 + 30, h.tempoView().nextEvent!!.pitches)
            assertEquals(pianocoach.practice.TempoResult.ON_TIME, h.tempoView().lastResult)
            playAt(h, h.tempoView().nextDueMs!! - 180, h.tempoView().nextEvent!!.pitches)
            assertEquals(pianocoach.practice.TempoResult.EARLY, h.tempoView().lastResult)
            playAt(h, h.tempoView().nextDueMs!! + 200, listOf(1))
            assertEquals(pianocoach.practice.TempoResult.WRONG, h.tempoView().lastResult)
            // Nothing correct inside the window: the clock grades the third note missed once its
            // window closes 250 ms after the beat (a late-delivered key is regraded by its stamp).
            advanceTimeBy(40)
            runCurrent()
            assertEquals(2, h.tempoView().next)
            advanceTimeBy(20)
            runCurrent()
            assertEquals(3, h.tempoView().next)
            assertNull("a missed note replaces the stale result", h.tempoView().lastResult)

            // Leave the rest unplayed: the run finishes on the clock and the report opens.
            advanceTimeBy(60_000)
            runCurrent()
            val report = h.core.ui.value.tempoReport
            assertNotNull("the report opens when the run finishes", report)
            report!!
            assertTrue(report.finished)
            assertEquals(1, report.timing.onTime)
            assertEquals(1, report.timing.early)
            assertEquals(report.totalEvents - 2, report.timing.missed)
            assertEquals(1, report.wrongNoteCount)
            assertNull("tempo reports are not wait-mode reports", h.core.ui.value.report)

            // Count-in clicks are accented on the first beat; the metronome keeps going while on.
            val clicks = synth.on.filter { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT }
            assertEquals(AppCore.CLICK_ACCENT, clicks.first())
            assertTrue("count-in and metronome clicks", clicks.size > v.countInBeats + report.totalEvents - 1)
            assertTrue("every click is released", synth.off.count { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT } >= clicks.size)
            assertTrue("clicks are not graded or practised notes", synth.on.none { it in v.nextEvent!!.pitches })
        }

    @Test
    fun fingeringIsToggledAndSavedWithoutRestartingPractice() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.svgs = emptyList()
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setViewport(800, 600, 42)
            runCurrent()
            assertEquals(FingeringView(FingeringDisplay.KEY_NOTES), h.backend.fingerings.last())
            h.expected().forEach { h.play(it) }
            val cursor =
                h.core.practice.view.value!!
                    .cursor
            assertEquals(1, cursor)

            h.core.setFingering(FingeringDisplay.OFF)
            runCurrent()
            assertFalse(h.core.ui.value.showFingering)
            assertEquals("drawn again without fingering", FingeringView.OFF, h.backend.fingerings.last())
            assertEquals("the setting is kept", FingeringDisplay.OFF, h.fingering.display)
            assertEquals(
                "practice keeps its place",
                cursor,
                h.core.practice.view.value!!
                    .cursor,
            )
        }

    @Test
    fun aTappedNoteGetsTheUsersFingerUntilReset() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.svgs = emptyList()
            h.backend.fingered = mapOf("e4" to FingeredNote(2, "E4", 3))
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setViewport(800, 600, 42)
            h.core.onNoteTapped("e4")
            runCurrent()
            assertNull("only on the practice screen", h.core.ui.value.fingerPick)

            h.core.navigate(Screen.PRACTICE)
            h.core.onNoteTapped("e4")
            runCurrent()
            assertEquals(FingerPick("e4", FingeredNote(2, "E4", 3), marked = false), h.core.ui.value.fingerPick)
            h.core.setFinger(2)
            runCurrent()
            assertNull(h.core.ui.value.fingerPick)
            val piece = AppCore.historyId(cMajor.info)
            assertEquals(
                mapOf(2 to FingerMark("E4", 2)),
                h.backend.fingerings
                    .last()
                    .marks,
            )
            assertEquals(mapOf(2 to FingerMark("E4", 2)), FingerMarks.decode(h.fingering.marks!!).of(piece))

            h.core.onNoteTapped("e4")
            runCurrent()
            assertTrue(
                "the picker knows the finger is the user's",
                h.core.ui.value.fingerPick!!
                    .marked,
            )
            h.core.setFinger(null)
            runCurrent()
            assertEquals(
                emptyMap<Int, FingerMark>(),
                h.backend.fingerings
                    .last()
                    .marks,
            )
            assertEquals(emptyMap<Int, FingerMark>(), FingerMarks.decode(h.fingering.marks!!).of(piece))

            h.core.setFingering(FingeringDisplay.OFF)
            h.core.onNoteTapped("e4")
            runCurrent()
            assertNull("no picker while fingering is hidden", h.core.ui.value.fingerPick)
        }

    @Test
    fun unreadableFingeringIsReportedAndNeverOverwritten() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor, fingering = MemoryFingeringStore(marks = "not json"))
            h.backend.fingered = mapOf("e4" to FingeredNote(2, "E4", null))
            h.backend.finishLoad(cMajor)
            runCurrent()
            assertTrue(
                h.core.ui.value.fingeringError!!
                    .startsWith("Your fingering could not be read"),
            )
            h.core.navigate(Screen.PRACTICE)
            h.core.onNoteTapped("e4")
            runCurrent()
            h.core.setFinger(1)
            runCurrent()
            assertEquals("not json", h.fingering.marks)
            assertTrue(
                h.core.ui.value.fingeringError!!
                    .contains("not saved"),
            )
        }

    @Test
    fun noClickSoundsWhilePausedEvenOneDueAsThePauseLands() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = tempoHarness(synth)
            h.core.setMetronome(true)
            h.core.startTempo()
            val clicks = { synth.on.count { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT } }
            // Up to (not including) the ticker's tick at the first metronome click, then pause on it (R14.4).
            advanceTimeBy(h.tempoView().countInBeats * h.tempoView().beatMs.toLong())
            assertEquals(h.tempoView().countInBeats, clicks())
            h.core.togglePause()
            advanceTimeBy(5_000)
            runCurrent()
            assertEquals("silent while paused", h.tempoView().countInBeats, clicks())
            h.core.togglePause()
            advanceTimeBy(10)
            runCurrent()
            assertEquals("the due click sounds on resume", h.tempoView().countInBeats + 1, clicks())
        }

    @Test
    fun metronomeOffClicksOnlyTheCountIn() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = tempoHarness(synth)
            h.core.setMetronome(false)
            h.core.startTempo()
            advanceTimeBy(60_000)
            runCurrent()
            assertTrue(h.tempoView().finished)
            assertEquals(h.tempoView().countInBeats, synth.on.count { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT })
        }

    @Test
    fun metronomeAccentsTheFirstBeatOfEachBarAfterOneBarOfCountIn() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = tempoHarness(synth)
            h.core.setMetronome(true)
            assertEquals("tempo mode always counts in one 4/4 bar (R14.2)", 4, h.tempoView().countInBeats)
            h.core.startTempo()
            advanceTimeBy(60_000)
            runCurrent()
            assertTrue(h.tempoView().finished)
            val clicks = synth.on.filter { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT }
            assertTrue("count-in and metronome clicks", clicks.size > 8)
            assertEquals(
                "accents only on bar starts",
                clicks.indices.filter { it % 4 == 0 },
                clicks.indices.filter { clicks[it] == AppCore.CLICK_ACCENT },
            )
        }

    @Test
    fun turningTheMetronomeOnWaitsForTheNextRun() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = tempoHarness(synth)
            h.core.startTempo()
            advanceTimeBy(5_000)
            runCurrent()
            h.core.setMetronome(true)
            advanceTimeBy(60_000)
            runCurrent()
            assertTrue(h.tempoView().finished)
            assertEquals("only the count-in", 4, synth.on.count { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT })
        }

    @Test
    fun waitModeCountsInOneBarBeforeTheFirstPassOnlyWithTheMetronome() =
        runTest(UnconfinedTestDispatcher()) {
            val synth = FakeSynth()
            val h = harness(cMajor, synth = synth, clock = { testScheduler.currentTime })
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.practise(cMajor.info)
            val clicks = { synth.on.filter { it == AppCore.CLICK || it == AppCore.CLICK_ACCENT } }
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue("off: wait mode starts at once", clicks().isEmpty())
            assertNull(h.core.ui.value.countIn)

            h.core.setMetronome(true)
            assertTrue("the setting applies at the next start", clicks().isEmpty())
            h.core.restartPractice()
            assertEquals("Count-in 1/4", h.core.ui.value.countIn)
            assertEquals(
                "the cursor is ready",
                0,
                h.core.practice.view.value!!
                    .cursor,
            )
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(listOf(AppCore.CLICK_ACCENT, AppCore.CLICK, AppCore.CLICK, AppCore.CLICK), clicks())
            assertNull(h.core.ui.value.countIn)

            // Later passes start at once.
            chunkPass(h)
            assertEquals(
                2,
                h.core.practice.view.value!!
                    .passNumber,
            )
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(4, clicks().size)

            // A note played during the count-in ends it and is graded as usual.
            h.core.restartPractice()
            assertEquals(5, clicks().size)
            h.core.practice.view.value!!
                .current.pitches
                .forEach { h.play(it) }
            assertNull(h.core.ui.value.countIn)
            assertEquals(
                1,
                h.core.practice.view.value!!
                    .cursor,
            )
            advanceTimeBy(10_000)
            runCurrent()
            assertEquals(5, clicks().size)
        }

    @Test
    fun tempoPauseFreezesTheClockAndTheDemoResetsTheRun() =
        runTest(UnconfinedTestDispatcher()) {
            val h = tempoHarness()
            h.core.startTempo()
            advanceTimeBy(500)
            runCurrent()
            h.core.togglePause()
            val frozen = h.tempoView().songMs
            advanceTimeBy(30_000)
            runCurrent()
            assertTrue(h.tempoView().paused)
            assertEquals("nothing is missed while paused", 0, h.tempoView().next)
            assertEquals(frozen, h.core.tempo.songTime()!!, 0.001)
            h.core.togglePause()
            assertFalse(h.tempoView().paused)

            h.core.toggleDemo()
            assertTrue(h.core.ui.value.demoPlaying)
            assertFalse("the demo sets the tempo run back to its start", h.tempoView().started)
            h.core.startTempo()
            assertFalse("no tempo run during the demo", h.tempoView().started)
            h.play(
                h
                    .tempoView()
                    .nextEvent!!
                    .pitches
                    .first(),
            )
            assertEquals(0, h.tempoView().next)

            h.core.toggleDemo()
            h.core.setTempoPercent(200)
            assertEquals("tempo is clamped to 120%", 120, h.core.ui.value.tempoPercent)
            assertEquals(96.0, h.tempoView().bpm, 0.001)
            h.core.setMode(PracticeMode.WAIT)
            assertNull(h.core.tempo.view.value)
            assertNotNull(h.core.practice.view.value)
        }

    /** AN15: the measure the score view follows, and when following resumes. */
    @Test
    fun theFollowedMeasureTracksPracticeTheDemoAndTempoAndSectionsResumeFollowing() =
        runTest(UnconfinedTestDispatcher()) {
            fun measure(n: Int) =
                twinkle.mei.notes.values
                    .first { it.measureNumber == n }
                    .measureId
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(measure(1), h.core.ui.value.followMeasure)
            assertTrue(h.core.ui.value.following)

            while (h.core.practice.view.value!!
                    .current.measure == 1
            ) {
                h.expected().forEach { h.play(it) }
            }
            assertEquals(measure(2), h.core.ui.value.followMeasure)

            h.core.pauseFollow()
            h.expected().forEach { h.play(it) }
            assertFalse("scrolling by hand stays paused while playing", h.core.ui.value.following)
            h.core.resumeFollow()
            assertTrue(h.core.ui.value.following)

            h.core.pauseFollow()
            h.core.setSection(Section(9, 12))
            assertTrue("a new section follows again", h.core.ui.value.following)
            assertEquals("and jumps to its start", measure(9), h.core.ui.value.followMeasure)

            h.core.pauseFollow()
            h.core.toggleDemo()
            assertTrue("the demo follows", h.core.ui.value.following)
            // The player paces itself on the wall clock, so step virtual time until the demo moves on.
            repeat(200) {
                if (h.core.ui.value.followMeasure == measure(9)) advanceTimeBy(100)
            }
            runCurrent()
            assertEquals("the demo moves on to the next measure", measure(10), h.core.ui.value.followMeasure)
            assertTrue(h.core.ui.value.demoPlaying)
            h.core.toggleDemo()
            assertEquals("back to the practice cursor", measure(9), h.core.ui.value.followMeasure)

            while (h.core.practice.view.value!!
                    .current.measure == 9
            ) {
                h.expected().forEach { h.play(it) }
            }
            h.core.pauseFollow()
            h.core.setMode(PracticeMode.TEMPO)
            assertTrue(h.core.ui.value.following)
            assertEquals("a tempo run starts at the section start", measure(9), h.core.ui.value.followMeasure)
        }

    @Test
    fun shortcutsActOnThePracticeScreenOnly() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertFalse("not on the practice screen", h.core.shortcut(PracticeShortcut.HANDS))
            h.core.navigate(Screen.PRACTICE)

            assertTrue(h.core.shortcut(PracticeShortcut.HANDS))
            assertEquals(HandSelection.RIGHT, h.core.ui.value.hands)
            h.core.shortcut(PracticeShortcut.HANDS)
            h.core.shortcut(PracticeShortcut.HANDS)
            assertEquals("H cycles back to both hands", HandSelection.BOTH, h.core.ui.value.hands)

            assertFalse("the whole piece has no neighbour", h.core.shortcut(PracticeShortcut.NEXT_SECTION))
            h.core.setSection(Section(1, 4))
            assertTrue(h.core.shortcut(PracticeShortcut.NEXT_SECTION))
            assertEquals(Section(5, 8), h.core.ui.value.section)
            h.core.shortcut(PracticeShortcut.PREVIOUS_SECTION)
            assertEquals(Section(1, 4), h.core.ui.value.section)
            assertFalse("already at the start", h.core.shortcut(PracticeShortcut.PREVIOUS_SECTION))

            assertTrue(h.core.shortcut(PracticeShortcut.PLAY_PAUSE))
            assertTrue(
                h.core.practice.view.value!!
                    .paused,
            )
            h.core.shortcut(PracticeShortcut.PLAY_PAUSE)
            assertFalse(
                h.core.practice.view.value!!
                    .paused,
            )
            val zoom = h.core.ui.value.zoom
            h.core.shortcut(PracticeShortcut.ZOOM_IN)
            assertTrue(h.core.ui.value.zoom > zoom)
            h.core.shortcut(PracticeShortcut.DEMO)
            assertTrue(h.core.ui.value.demoPlaying)
            h.core.shortcut(PracticeShortcut.DEMO)
            assertFalse(h.core.ui.value.demoPlaying)

            h.core.showReport()
            assertFalse("an open report takes no shortcuts", h.core.shortcut(PracticeShortcut.RESTART))
            h.core.dismissReport()
            assertTrue(h.core.shortcut(PracticeShortcut.BACK))
            assertEquals(Screen.HOME, h.core.ui.value.screen)
        }

    @Test
    fun tempoShortcutStartsTheRunAfterOneBarOfCountIn() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.navigate(Screen.PRACTICE)
            h.core.setMode(PracticeMode.TEMPO)
            val oneBar =
                h.core.tempo.view.value!!
                    .countInBeats
            assertEquals("one 4/4 bar", 4, oneBar)

            assertTrue(h.core.shortcut(PracticeShortcut.PLAY_PAUSE))
            assertTrue(
                h.core.tempo.view.value!!
                    .started,
            )
            h.core.shortcut(PracticeShortcut.PLAY_PAUSE)
            assertTrue(
                h.core.tempo.view.value!!
                    .paused,
            )
            h.core.restartPractice()
        }

    @Test
    fun theReportPractisesItsWorstMeasuresOrGoesBack() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.openPiece(twinkle.info)
            h.core.navigate(Screen.PRACTICE)
            h.core.setSection(Section(1, 4))
            // A wrong note in measure 1 and two in measure 3.
            val wrongIn = mutableSetOf<Int>()
            while (h.core.practice.view.value!!
                    .current.measure < 4
            ) {
                val m =
                    h.core.practice.view.value!!
                        .current.measure
                if (wrongIn.add(m)) {
                    if (m == 1) h.play(30)
                    if (m == 3) {
                        h.play(30)
                        h.play(31)
                    }
                }
                h.expected().forEach { h.play(it) }
            }
            h.core.showReport()
            val errors =
                h.core.ui.value.report!!
                    .measureErrors
            assertEquals(listOf(1, 3), errors.filter { it.errors > 0 }.map { it.measure })
            assertEquals(listOf(MeasureErrors(3, 2), MeasureErrors(1, 1)), h.core.reportHotspots())
            h.core.practiseWorstMeasures()
            assertNull(h.core.ui.value.report)
            assertEquals("the hotspots with one measure of context (R10.7)", Section(1, 4), h.core.ui.value.section)
            assertEquals(
                "a new session at the section start",
                0,
                h.core.practice.view.value!!
                    .cursor,
            )
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)

            h.core.showReport()
            h.core.reportBack()
            assertNull(h.core.ui.value.report)
            assertEquals("back to the detail it was opened from", Screen.DETAIL, h.core.ui.value.screen)
        }

    /** Saved marks that are read only once [gate] completes. */
    private class GatedFingeringStore(
        private val inner: MemoryFingeringStore,
        private val gate: CompletableDeferred<Unit>,
    ) : FingeringStore by inner {
        override suspend fun readMarks(): FingerMarks {
            gate.await()
            return inner.readMarks()
        }
    }

    @Test
    fun noFingerIsPickedOrSavedBeforeTheSavedFingeringIsRead() =
        runTest(UnconfinedTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val h = harness(cMajor, fingering = MemoryFingeringStore(marks = "not json"), readGate = gate)
            h.backend.fingered = mapOf("e4" to FingeredNote(2, "E4", null))
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.navigate(Screen.PRACTICE)
            h.core.onNoteTapped("e4")
            runCurrent()
            assertNull("no picker while the saved fingering is still being read", h.core.ui.value.fingerPick)
            h.core.setFinger(2)
            runCurrent()
            assertEquals("not json", h.fingering.marks)

            gate.complete(Unit)
            runCurrent()
            assertTrue(
                h.core.ui.value.fingeringError!!
                    .startsWith("Your fingering could not be read"),
            )
            h.core.setFinger(2)
            runCurrent()
            assertEquals("the unreadable file is never written over", "not json", h.fingering.marks)
        }

    @Test
    fun aFingerSetAfterALateReadIsKept() =
        runTest(UnconfinedTestDispatcher()) {
            val gate = CompletableDeferred<Unit>()
            val saved = FingerMarks.empty().apply { set(AppCore.historyId(cMajor.info), 0, "C4", 1) }
            val h = harness(cMajor, fingering = MemoryFingeringStore(marks = saved.encode()), readGate = gate)
            h.backend.fingered = mapOf("e4" to FingeredNote(2, "E4", null))
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.navigate(Screen.PRACTICE)
            h.core.onNoteTapped("e4")
            runCurrent()
            gate.complete(Unit)
            runCurrent()
            h.core.setFinger(3)
            runCurrent()
            assertEquals(
                mapOf(0 to FingerMark("C4", 1), 2 to FingerMark("E4", 3)),
                FingerMarks.decode(h.fingering.marks!!).of(AppCore.historyId(cMajor.info)),
            )
        }

    @Test
    fun aPickerOnItsWayIsDroppedWhenItNoLongerBelongs() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(cMajor)
            h.backend.fingered = mapOf("e4" to FingeredNote(2, "E4", null))
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.navigate(Screen.PRACTICE)

            fun tapThen(change: () -> Unit) {
                val gate = CompletableDeferred<Unit>()
                h.backend.noteGate = gate
                h.core.onNoteTapped("e4")
                runCurrent()
                change()
                gate.complete(Unit)
                runCurrent()
                assertNull(h.core.ui.value.fingerPick)
            }
            tapThen { h.core.setFingering(FingeringDisplay.OFF) }
            h.core.setFingering(FingeringDisplay.ALL)
            tapThen { h.core.toggleDemo() }
            if (h.core.ui.value.demoPlaying) h.core.toggleDemo()
            tapThen {
                h.core.navigate(Screen.DETAIL)
                h.core.navigate(Screen.PRACTICE)
            }

            h.backend.noteGate = null
            h.core.onNoteTapped("e4")
            runCurrent()
            assertEquals(
                FingeredNote(2, "E4", null),
                h.core.ui.value.fingerPick!!
                    .note,
            )
        }

    @Test
    fun historyPractisesAPiecesHotspotsOnceItHasLoaded() =
        runTest(UnconfinedTestDispatcher()) {
            val piece = AppCore.historyId(twinkle.info)

            fun entry(
                id: String,
                mistakes: List<MeasureErrors>?,
            ) = HistoryEntry(id, piece, "twinkle", HandSelection.BOTH, null, 1, 1, 0, false, 0.9, 1, 1000, 1000, measureMistakes = mistakes)
            val saved =
                listOf(
                    entry("a", listOf(MeasureErrors(2, 2), MeasureErrors(4, 1))),
                    entry("b", listOf(MeasureErrors(4, 2))),
                    entry("c", null),
                )
            val h = harness(cMajor, twinkle, history = MemoryHistoryStore(saved))
            h.backend.finishLoad(cMajor)
            runCurrent()
            h.core.setHands(HandSelection.RIGHT)
            assertEquals(listOf(MeasureErrors(4, 3), MeasureErrors(2, 2)), h.core.historyHotspots(piece))

            assertTrue("an unloaded piece offers Practise", h.core.canPractiseHistoryHotspots(piece))
            h.core.practiseHistoryHotspots(piece)
            runCurrent()
            assertEquals("practice waits for the piece's own measures", Screen.HOME, h.core.ui.value.screen)
            assertNull("nothing applied before the piece loads", h.core.ui.value.section)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertEquals(1, h.core.ui.value.historyPractised)
            assertEquals(twinkle.info, h.core.ui.value.selected)
            assertEquals(Section(1, 5), h.core.ui.value.section)
            assertEquals("the piece's own hands setting, not the other piece's (R10.7, AN31)", HandSelection.BOTH, h.core.ui.value.hands)
            assertEquals(
                1,
                h.core.practice.view.value!!
                    .current.measure,
            )

            // The section and hands are kept in the piece's settings (R10.8).
            h.core.selectScore(cMajor.info)
            h.backend.finishLoad(cMajor)
            runCurrent()
            assertEquals("the other piece keeps its own settings", HandSelection.RIGHT, h.core.ui.value.hands)
            assertNull(h.core.ui.value.section)
            h.core.selectScore(twinkle.info)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Section(1, 5), h.core.ui.value.section)
            assertEquals(HandSelection.BOTH, h.core.ui.value.hands)
        }

    /** Plays the current ladder pass on time, or [miss]es it, until the next pass (or the report) is up. */
    private fun TestScope.ladderPass(
        h: Harness,
        miss: Boolean = false,
    ) {
        val pass =
            h.core.ui.value.ladder!!
                .pass
        while (h.core.ui.value.ladder
                ?.pass == pass
        ) {
            val v = h.tempoView()
            val due = v.nextDueMs
            if (miss || due == null || v.finished) {
                advanceTimeBy(200)
                runCurrent()
            } else {
                playAt(h, due, v.nextEvent!!.pitches)
            }
        }
    }

    @Test
    fun theTempoLadderClimbsAfterTwoCleanPassesAndSavesOneSessionWhereTheNextStarts() =
        runTest(UnconfinedTestDispatcher()) {
            val h = tempoHarness()
            assertNull("off by default", h.core.ui.value.ladder)
            h.core.setTempoLadder(true)
            assertEquals(
                "Pass 1 · 60 % · step 1 of 5",
                h.core.ui.value.ladder!!
                    .text,
            )
            assertEquals(60, h.tempoView().tempoPercent)

            h.core.startTempo()
            runCurrent()
            ladderPass(h)
            assertTrue("the next pass starts at once", h.tempoView().started)
            assertNull("no report between passes", h.core.ui.value.tempoReport)
            assertEquals(
                "Pass 2 · 60 % · step 1 of 5",
                h.core.ui.value.ladder!!
                    .text,
            )
            ladderPass(h)
            assertEquals(
                "up after 2 clean passes",
                "Pass 3 · 70 % · step 2 of 5",
                h.core.ui.value.ladder!!
                    .text,
            )
            assertEquals(70, h.tempoView().tempoPercent)
            ladderPass(h, miss = true)
            assertEquals(
                "Pass 4 · 70 % · step 2 of 5",
                h.core.ui.value.ladder!!
                    .text,
            )

            // Stopping discards the pass under way; the finished ones are one saved session.
            advanceTimeBy(500)
            runCurrent()
            h.core.restartPractice()
            val saved =
                h.core.history.value
                    .filter { it.ladder != null }
            assertEquals(1, saved.size)
            val e = saved.single()
            assertEquals(3, e.passes)
            assertEquals(LadderRecord(100, listOf(LadderStep(1, 60, 2, 2), LadderStep(2, 70, 1, 0)), 60, false, 2), e.ladder)
            assertEquals(100, e.tempoPercent)
            assertTrue(e.timing!!.missed > 0)

            assertEquals(
                "the next session starts on the saved end step",
                "Pass 1 · 70 % · step 2 of 5",
                h.core.ui.value.ladder!!
                    .text,
            )
        }

    @Test
    fun ladderStepsMayGoBelowFiftyPercentAndTheSettingWaitsForTheNextStart() =
        runTest(UnconfinedTestDispatcher()) {
            val h = tempoHarness()
            h.core.setTempoPercent(50)
            h.core.setTempoLadder(true)
            assertEquals("60 % of 50 %", 30, h.tempoView().tempoPercent)
            h.core.startTempo()
            runCurrent()
            h.core.togglePause()
            h.core.setTempoLadder(false)
            assertNotNull("a paused session keeps going as it is", h.core.ui.value.ladder)
            assertEquals(30, h.tempoView().tempoPercent)
            h.core.restartPractice()
            assertNull(h.core.ui.value.ladder)
            assertEquals(50, h.tempoView().tempoPercent)

            h.core.setMode(PracticeMode.WAIT)
            h.core.setTempoLadder(true)
            assertNull("wait mode shows nothing of the ladder", h.core.ui.value.ladder)
        }

    @Test
    fun aCompletedLadderOpensTheReportWithWhatItReached() =
        runTest(UnconfinedTestDispatcher()) {
            val h = tempoHarness()
            h.core.setTempoLadder(true)
            h.core.startTempo()
            runCurrent()
            repeat(10) { ladderPass(h) }
            assertNull(h.core.ui.value.ladder)
            val summary = h.core.ui.value.ladderReport!!
            assertTrue(summary.record.complete)
            assertEquals("Reached 100 % of 100 %", summary.text)
            assertEquals(5, summary.record.endStep)
            assertEquals(3, summary.stars)
            assertNotNull(h.core.ui.value.tempoReport)
            assertEquals(
                10,
                h.core.history.value
                    .single { it.ladder != null }
                    .passes,
            )
        }

    @Test
    fun historyHotspotsOutsideTheLoadedPiecesMeasuresAreDroppedAndNeverPractiseTheWholePiece() =
        runTest(UnconfinedTestDispatcher()) {
            val piece = AppCore.historyId(twinkle.info)

            fun entry(
                id: String,
                mistakes: List<MeasureErrors>,
            ) = HistoryEntry(id, piece, "twinkle", HandSelection.BOTH, null, 1, 1, 0, false, 0.9, 1, 1000, 1000, measureMistakes = mistakes)
            val h = harness(cMajor, twinkle, history = MemoryHistoryStore(listOf(entry("a", listOf(MeasureErrors(999, 4))))))
            h.backend.finishLoad(cMajor)
            runCurrent()
            assertEquals("unknown until loaded", listOf(MeasureErrors(999, 4)), h.core.historyHotspots(piece))

            h.core.practiseHistoryHotspots(piece)
            h.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals("no fallback to the whole piece", Screen.HOME, h.core.ui.value.screen)
            assertEquals(0, h.core.ui.value.historyPractised)
            assertEquals(AppCore.NO_HOTSPOTS, h.core.ui.value.historyError)
            assertEquals(emptyList<MeasureErrors>(), h.core.historyHotspots(piece))
            assertFalse(h.core.canPractiseHistoryHotspots(piece))
            assertNull("no whole-piece run behind History", h.core.practice.view.value)
            assertNull(h.core.tempo.view.value)

            // Opened over Practice of another piece: the piece behind changes but no run starts and keys go nowhere.
            val over = harness(cMajor, twinkle, history = MemoryHistoryStore(listOf(entry("c", listOf(MeasureErrors(999, 4))))))
            over.backend.finishLoad(cMajor)
            runCurrent()
            over.core.navigate(Screen.PRACTICE)
            assertNotNull(over.core.practice.view.value)
            over.core.practiseHistoryHotspots(piece)
            over.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(Screen.PRACTICE, over.core.ui.value.screen)
            assertEquals(AppCore.NO_HOTSPOTS, over.core.ui.value.historyError)
            assertNull("no whole-piece run behind History", over.core.practice.view.value)
            twinkle.events(HandSelection.BOTH).flatMap { it.pitches }.forEach { over.play(it) }
            runCurrent()
            assertNull("keys start no run", over.core.practice.view.value)
            assertEquals(0, over.core.ui.value.historyPractised)

            // Opening the piece's practice afterwards is an explicit start of the whole piece.
            h.core.practise(twinkle.info)
            assertEquals(Screen.PRACTICE, h.core.ui.value.screen)
            assertEquals(
                0,
                h.core.practice.view.value!!
                    .cursor,
            )
            assertNull(h.core.ui.value.section)

            // Mixed: the stale measure is ignored, the real one sets the section.
            val mixed = harness(cMajor, twinkle, history = MemoryHistoryStore(listOf(entry("b", listOf(MeasureErrors(999, 5), MeasureErrors(2, 2))))))
            mixed.backend.finishLoad(cMajor)
            runCurrent()
            mixed.core.practiseHistoryHotspots(piece)
            mixed.backend.finishLoad(twinkle)
            runCurrent()
            assertEquals(listOf(MeasureErrors(2, 2)), mixed.core.historyHotspots(piece))
            assertTrue(mixed.core.canPractiseHistoryHotspots(piece))
            assertEquals(Screen.PRACTICE, mixed.core.ui.value.screen)
            assertEquals(Section(1, 3), mixed.core.ui.value.section)
        }

    /** Plays one chunked pass, after a wrong note when [wrong], until the next pass, step or the end. */
    private fun chunkPass(
        h: Harness,
        wrong: Boolean = false,
    ) {
        val start = h.core.practice.view.value!!
        if (wrong) h.play(20)
        while (true) {
            val v = h.core.practice.view.value!!
            if (v.finished || v.chunk != start.chunk || v.passNumber != start.passNumber) return
            v.current.pitches.forEach { h.play(it) }
        }
    }

    @Test
    fun chunksMoveOnAfterCleanPassesRestartAtStepOneAndSaveEveryPass() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.practise(twinkle.info)
            h.core.setHands(HandSelection.RIGHT)
            h.core.setSection(Section(1, 4))
            h.core.setGoal(2)
            val view = { h.core.practice.view.value!! }
            assertNull("off by default", view().chunk)
            h.core.setChunks(true)
            assertEquals("Chunk 1 of 3 · m. 1–2", view().chunk)

            chunkPass(h)
            assertEquals(2, view().passNumber)
            chunkPass(h)
            assertEquals("moves on after min(2, goal) clean passes", "Chunk 2 of 3 · m. 3–4", view().chunk)
            assertEquals(1, view().passNumber)
            assertEquals("the cursor goes to the step's first event", 3, view().current.measure)
            chunkPass(h, wrong = true)
            assertEquals("a pass with a wrong note stays", "Chunk 2 of 3 · m. 3–4", view().chunk)

            // The setting applies at the next start; this run keeps its chunks.
            h.core.setChunks(false)
            assertEquals("Chunk 2 of 3 · m. 3–4", view().chunk)
            h.core.setChunks(true)

            h.core.restartPractice()
            assertEquals("restart returns to step 1", "Chunk 1 of 3 · m. 1–2", view().chunk)
            val stopped =
                h.core.history.value
                    .single()
            assertEquals(3, stopped.passes)
            assertEquals(1, stopped.wrongNotes)
            assertEquals(ChunksRecord(listOf(ChunkVisit(1, 1, 2, 2, 2), ChunkVisit(2, 3, 4, 1, 0)), false), stopped.chunks)

            repeat(6) { chunkPass(h) }
            assertTrue(view().finished)
            assertTrue(view().goalReached)
            val report = h.core.ui.value.report!!
            assertEquals("the section's events", 14, report.totalEvents)
            assertEquals(6, report.passes.size)
            assertTrue(report.goalReached)
            val done =
                h.core.history.value
                    .first { it.id != stopped.id }
            assertEquals(6, done.passes)
            assertTrue(done.goalReached)
            assertEquals(
                ChunksRecord(listOf(ChunkVisit(1, 1, 2, 2, 2), ChunkVisit(2, 3, 4, 2, 2), ChunkVisit(3, 1, 4, 2, 2)), true),
                done.chunks,
            )
        }

    @Test
    fun handsInTurnPlaysRightLeftThenBothAndSavesWithBothHands() =
        runTest(UnconfinedTestDispatcher()) {
            val h = harness(twinkle)
            h.backend.finishLoad(twinkle)
            runCurrent()
            h.core.practise(twinkle.info)
            h.core.setHands(HandSelection.LEFT)
            h.core.setSection(Section(1, 4))
            h.core.setGoal(2)
            val view = { h.core.practice.view.value!! }
            h.core.setChunks(true)
            h.core.setHandsInTurn(true)
            assertFalse("turning hands in turn on turns chunks off", h.core.ui.value.chunks)
            assertEquals("Right hand · 1 of 3", view().chunk)
            assertEquals(14, view().totalEvents)
            assertEquals("In turn · Wait · m. 1–4", settingsSummary(h.core.ui.value))

            chunkPass(h)
            chunkPass(h, wrong = true)
            chunkPass(h)
            chunkPass(h)
            assertEquals("Left hand · 2 of 3", view().chunk)
            assertEquals(7, view().totalEvents)
            assertEquals("the cursor goes to the stage's first event", 0, view().cursor)
            repeat(2) { chunkPass(h) }
            assertEquals("Both hands · 3 of 3", view().chunk)
            repeat(2) { chunkPass(h) }
            assertTrue(view().goalReached)
            val report = h.core.ui.value.report!!
            assertEquals("the both-hands section's events", 14, report.totalEvents)
            assertEquals(8, report.passes.size)
            val done =
                h.core.history.value
                    .single()
            assertEquals(HandSelection.BOTH, done.hands)
            assertEquals(1, done.wrongNotes)
            assertEquals(
                HandsRecord(
                    listOf(HandsVisit(1, HandSelection.RIGHT, 4, 3), HandsVisit(2, HandSelection.LEFT, 2, 2), HandsVisit(3, HandSelection.BOTH, 2, 2)),
                    true,
                ),
                done.handsInTurn,
            )

            h.core.setChunks(true)
            assertFalse("turning chunks on turns hands in turn off", h.core.ui.value.handsInTurn)
            assertEquals("the kept hands choice applies again", HandSelection.LEFT, h.core.practiceHands())
        }
}
