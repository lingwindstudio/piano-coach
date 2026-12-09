package io.github.lingshf.pianocoach

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.LargeTest
import androidx.test.platform.app.InstrumentationRegistry
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.OutMessage
import io.github.lingshf.pianocoach.score.FingeringView
import io.github.lingshf.pianocoach.score.ScoreEngine
import io.github.lingshf.pianocoach.ui.AppViewModel
import io.github.lingshf.pianocoach.ui.PageRenderer
import io.github.lingshf.pianocoach.ui.PracticeMode
import io.github.lingshf.pianocoach.ui.ScoreFollow
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pianocoach.practice.Rhythm
import pianocoach.practice.Section
import pianocoach.practice.TempoGrade
import pianocoach.practice.TempoSession
import pianocoach.score.ExpectedEvent
import pianocoach.score.FingeringDisplay
import java.io.File

/**
 * AN13: the debug APK on an emulator, played with the fake piano. Unlike the Robolectric journeys
 * this runs the real activity, Verovio, the Oboe synth, the Android MIDI receiver path and real
 * time. Screenshots go to the instrumentation's additional test output, which Gradle pulls into
 * build/outputs/connected_android_test_additional_output.
 */
@LargeTest
@RunWith(AndroidJUnit4::class)
class EmulatorJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    private val vm: AppViewModel get() = ViewModelProvider(compose.activity)[AppViewModel::class.java]
    private val piano: FakePiano get() = checkNotNull(vm.fakePiano) { "debug builds have the fake piano" }

    private fun nowMs() = System.nanoTime() / 1_000_000

    /**
     * The clock time the tempo run started at. Song time is read between two clock readings close
     * together, so a pause of this thread (the emulator is busy) cannot shift every stamp by it.
     */
    private fun runStartMs(): Long {
        repeat(200) {
            val before = nowMs()
            val song =
                vm.core.tempo
                    .songTime()!!
                    .toLong()
            val after = nowMs()
            if (after - before <= 2) return after - song
        }
        throw AssertionError("could not read the song time without a pause")
    }

    private fun onUi(block: () -> Unit) = compose.runOnUiThread(block)

    private fun waitFor(
        what: String,
        timeoutMs: Long = 20_000,
        panelClock: Boolean = false,
        condition: () -> Boolean,
    ) {
        val start = SystemClock.uptimeMillis()
        val end = start + timeoutMs
        val clockStart = compose.mainClock.currentTime
        while (!condition()) {
            if (SystemClock.uptimeMillis() > end) throw AssertionError("Timed out after $timeoutMs ms waiting for: $what")
            // The fake piano panel plays in the composition's scope, whose delays follow the compose
            // test clock rather than wall time; while a panel performance runs that clock keeps up with
            // wall time (AN38: a fixed step per poll played slower than real time, slower still on a busy emulator).
            if (panelClock) {
                val behind = clockStart + (SystemClock.uptimeMillis() - start) - compose.mainClock.currentTime
                if (behind > 0) compose.mainClock.advanceTimeBy(behind)
            }
            compose.waitForIdle()
            SystemClock.sleep(50)
        }
    }

    private fun shot(name: String) {
        compose.waitForIdle()
        // Pages are drawn off the main thread; while the demo plays a newer highlight may be on its way.
        val end = SystemClock.uptimeMillis() + 5_000
        while (PageRenderer.pending.get() > 0 && SystemClock.uptimeMillis() < end) SystemClock.sleep(20)
        // A page's draw starts after it is composed: wait until no page is still without its notes.
        val drawEnd = SystemClock.uptimeMillis() + 10_000
        while (pagesDrawing() > 0 && SystemClock.uptimeMillis() < drawEnd) SystemClock.sleep(50)
        SystemClock.sleep(300)
        val out = screenshotDir()
        // The emulator now and then returns no screenshot; try again before failing.
        var bitmap: Bitmap? = null
        for (attempt in 0 until 3) {
            bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            if (bitmap != null) break
            SystemClock.sleep(500)
        }
        assertNotNull("screenshot $name", bitmap)
        File(out, "$name.png").outputStream().use { bitmap!!.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun screenshotDir(): File {
        val dir =
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let(::File)
                ?: File(compose.activity.externalMediaDirs.first(), "additional_test_output")
        return File(dir, "emulator-screenshots").apply { mkdirs() }
    }

    private fun pagesDrawn(): Int =
        compose
            .onAllNodes(
                androidx.compose.ui.test
                    .hasStateDescription(io.github.lingshf.pianocoach.ui.PAGE_DRAWN),
            ).fetchSemanticsNodes()
            .size

    private fun pagesDrawing(): Int =
        compose
            .onAllNodes(
                androidx.compose.ui.test
                    .hasStateDescription(io.github.lingshf.pianocoach.ui.PAGE_DRAWING),
            ).fetchSemanticsNodes()
            .size

    /** Opens the bundled Twinkle score (rendered by Verovio), measures 1–4. */
    private fun openTwinkle() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val twinkle =
            vm.ui.value.scores
                .first { it.asset.contains("twinkle") }
        onUi { vm.core.practise(twinkle) }
        waitFor("Twinkle loaded and rendered", 60_000) {
            val s = vm.ui.value
            s.selected == twinkle && !s.loading && s.error == null && s.pages.isNotEmpty() && vm.practice.view.value != null
        }
        onUi { vm.setSection(Section(1, 4)) }
        waitFor("section 1–4 set") { vm.ui.value.section == Section(1, 4) && vm.practice.view.value != null }
        compose.onNodeWithTag("score").assertIsDisplayed()
    }

    /** Opens the practice screen's Piano sheet (⋯ › Piano) unless it is already open. */
    private fun openPianoSheet() {
        compose.waitForIdle()
        if (compose.onAllNodesWithTag("inputStatus").fetchSemanticsNodes().isNotEmpty()) return
        compose.onNodeWithTag("practiceMenu").performClick()
        compose.onNodeWithTag("practicePiano").performClick()
        waitFor("the piano sheet") { compose.onAllNodesWithTag("inputStatus").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun closeSheet() {
        compose.waitForIdle()
        if (compose.onAllNodesWithTag("sheetDone").fetchSemanticsNodes().isEmpty()) return
        compose.onNodeWithTag("sheetDone").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the sheet closed") { compose.onAllNodesWithTag("sheetDone").fetchSemanticsNodes().isEmpty() }
    }

    private fun connectFakePiano() {
        openPianoSheet()
        // The device list is a height-capped LazyColumn inside the scrolling sheet, so the row can
        // stay clipped below the fold; invoke the button's own click action.
        compose.onNodeWithTag("inputStatus").performScrollTo()
        compose.onNodeWithTag("use-fake:${piano.name}").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        runCatching { waitFor("fake piano connected") { piano.connected.value } }.onFailure {
            shot("emu-debug-connect-failed")
            throw AssertionError("${it.message}; midi=${vm.midi.state.value} plugged=${piano.plugged.value}", it)
        }
        compose.onNodeWithTag("inputStatus").assertTextEquals("Connected: ${piano.name}")
        closeSheet()
    }

    /** The zoom controls live in the transport's zoom menu. */
    private fun openZoomMenu() {
        compose.waitForIdle()
        if (compose.onAllNodesWithTag("zoomReset").fetchSemanticsNodes().isEmpty()) compose.onNodeWithTag("zoomMenu").performClick()
        compose.waitForIdle()
    }

    private fun closeZoomMenu() {
        compose.waitForIdle()
        if (compose.onAllNodesWithTag("zoomReset").fetchSemanticsNodes().isNotEmpty()) {
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
        }
        waitFor("the zoom menu closed") { compose.onAllNodesWithTag("zoomReset").fetchSemanticsNodes().isEmpty() }
    }

    /**
     * Profiles are kept on the device: start every journey on the single profile, removing any
     * profile an earlier (failed) run left behind, so the app opens straight into practice.
     */
    @Before
    fun startAsTheOnlyProfile() {
        waitFor("profiles read") { vm.core.profiles.value.list != null }
        val extra =
            vm.core.profiles.value.list!!
                .profiles
                .drop(1)
        if (extra.isNotEmpty()) {
            onUi { vm.core.openProfiles() }
            extra.forEach { p -> onUi { assertTrue(vm.core.deleteProfile(p.id)) } }
            onUi { vm.core.closeProfiles() }
        }
        val first =
            vm.core.profiles.value.list!!
                .profiles
                .single()
        if (vm.core.profiles.value.list!!
                .activeId != first.id
        ) {
            onUi { vm.core.selectProfile(first.id) }
        }
        waitFor("first profile active") {
            vm.core.profiles.value.list
                ?.active
                ?.id == first.id
        }
    }

    private fun sectionEvents(): List<ExpectedEvent> {
        var events = emptyList<ExpectedEvent>()
        onUi { events = vm.core.sectionEvents() }
        return events
    }

    /** AN26: Verovio engraves the fingering with the ids the app taps by, and a mark is drawn. */
    @Test
    fun verovioEngravesFingeringAndATappedNoteTakesAMark() {
        openTwinkle()
        onUi { vm.core.setFingering(FingeringDisplay.ALL) }
        waitFor("fingering engraved") {
            vm.ui.value.pages
                .any { "class=\"fing\"" in it.svg }
        }
        val page =
            vm.ui.value.pages
                .first()
        val fing = Regex("""<g\b[^>]*class="fing"[^>]*data-startid="#([^"]+)"""").findAll(page.svg).map { it.groupValues[1] }.toList()
        assertTrue("fingering refers to its note: ${page.svg.take(400)}", fing.isNotEmpty())
        assertTrue(
            "every fingering's note has a head to tap",
            page.layout.noteHeads.keys
                .containsAll(fing),
        )
        val note = fing.first()

        onUi { vm.core.navigate(Screen.PRACTICE) }
        onUi { vm.core.onNoteTapped(note) }
        waitFor("picker for $note") {
            vm.ui.value.fingerPick
                ?.noteId == note
        }
        compose.onNodeWithTag("fingerPicker").assertIsDisplayed()
        shot("an26-finger-picker")
        val finger =
            if (vm.ui.value.fingerPick!!
                    .note.shown == 5
            ) {
                4
            } else {
                5
            }
        compose.onNodeWithTag("finger-$finger").performClick()
        val mark = Regex("""<g\b[^>]*class="fing"[^>]*data-startid="#$note"[^>]*>.*?</g>""", RegexOption.DOT_MATCHES_ALL)
        waitFor("finger $finger drawn on $note") {
            vm.ui.value.pages
                .any { p -> mark.find(p.svg)?.value?.contains(">$finger<") == true }
        }
        shot("an26-finger-marked")
        onUi { vm.core.onNoteTapped(note) }
        waitFor("picker again") {
            vm.ui.value.fingerPick
                ?.marked == true
        }
        compose.onNodeWithTag("fingerReset").performClick()
        waitFor("mark removed") { vm.ui.value.fingerPick == null }
    }

    @Test
    fun waitModeWithAMistakeThenACleanPassReachesTheGoal() {
        openTwinkle()
        onUi { vm.setGoal(1) }
        connectFakePiano()

        openPianoSheet()
        compose.onNodeWithText("Play with a mistake").performScrollTo().performClick()
        waitFor("first pass played", 30_000, panelClock = true) {
            vm.practice.view.value!!
                .passNumber >= 2
        }
        shot("emu-wait-1-after-mistake-pass")

        compose.onNodeWithTag("fakePianoPlay").performScrollTo().performClick()
        waitFor("report after the clean pass", 30_000, panelClock = true) { vm.ui.value.report != null }
        val report = vm.ui.value.report!!
        assertEquals(listOf(1 to false, 0 to true), report.passes.map { it.wrongNotes to it.clean })
        assertTrue(
            vm.practice.view.value!!
                .goalReached,
        )
        compose.onNodeWithTag("report").assertIsDisplayed()
        compose.onAllNodesWithText("Goal reached", substring = true).assertCountEquals(2) // status bar + report
        shot("emu-wait-2-goal-report")
    }

    @Test
    fun aSecondPlayersPracticeAndStarsStayInTheirOwnProfile() {
        val first =
            vm.core.profiles.value.list!!
                .active!!
        openTwinkle()
        // The history file is read in the background; give it time before taking the first player's entries.
        SystemClock.sleep(1_000)
        compose.waitForIdle()
        val firstHistory = vm.core.history.value
        connectFakePiano()

        // Profiles are plain named players: no gate, no modes. They are managed in Settings.
        compose.onNodeWithTag("back").performClick()
        compose.onNodeWithTag("openSettings").performClick()
        compose.onNodeWithTag("manageProfiles").performScrollTo().performClick()
        compose.onNodeWithTag("profilesDialog").assertIsDisplayed()
        compose.onNodeWithTag("addProfile").performClick()
        compose.onNodeWithTag("nickname").performTextInput("Mia")
        compose.onNodeWithTag("picture-cat").performClick()
        compose.onNodeWithTag("saveProfile").performClick()
        waitFor("second profile added") {
            vm.core.profiles.value.list!!
                .profiles.size == 2
        }
        compose.onNodeWithTag("closeProfiles").performClick()

        try {
            compose.onNodeWithTag("switchProfile").performClick()
            compose.onNodeWithTag("profilePicker").assertIsDisplayed()
            shot("emu-an17-1-picker")
            compose.onNodeWithTag("pickProfile-Mia").performClick()
            waitFor("second profile active") {
                vm.core.profiles.value.list!!
                    .active
                    ?.nickname == "Mia"
            }
            assertTrue(
                "a new player starts with no history",
                vm.core.history.value
                    .isEmpty(),
            )
            openTwinkle()
            onUi { vm.setGoal(1) }
            assertTrue("the piano stays connected across profiles", piano.connected.value)
            shot("emu-an17-2-second-player")

            openPianoSheet()
            compose.onNodeWithTag("fakePianoPlay").performScrollTo().performClick()
            waitFor("report after a clean pass", 60_000, panelClock = true) { vm.ui.value.report != null }
            compose.onNodeWithTag("report").assertIsDisplayed()
            compose.onNodeWithTag("stars-3").assertIsDisplayed()
            compose.onNodeWithTag("newBest").assertIsDisplayed()
            shot("emu-an17-3-result")
            waitFor("the second player's session saved") { vm.core.history.value.size == 1 }
            assertEquals(
                3,
                vm.core.history.value
                    .single()
                    .stars,
            )
            onUi { vm.core.dismissReport() }
            closeSheet()

            // Back to the first player: none of Mia's practice or stars show there.
            compose.onNodeWithTag("back").performClick()
            compose.onNodeWithTag("switchProfile").performClick()
            compose.onNodeWithTag("pickProfile-${first.nickname}").performClick()
            waitFor("first profile back") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == first.id &&
                    vm.core.history.value == firstHistory
            }
            onUi { vm.core.navigate(Screen.PRACTICE) }
            compose.onNodeWithTag("score").assertIsDisplayed()
        } finally {
            onUi { vm.core.openProfiles() }
            vm.core.profiles.value.list!!
                .profiles
                .filter { it.nickname == "Mia" }
                .forEach { p -> onUi { vm.core.deleteProfile(p.id) } }
            onUi { vm.core.closeProfiles() }
        }
    }

    /** AN40: a note reading set on the fake piano, engraved by Verovio, kept for its player only. */
    @Test
    fun aNoteReadingSetIsPlayedOnTheFakePianoAndKeptForThatPlayer() {
        val first =
            vm.core.profiles.value.list!!
                .active!!
        // The sets file is read in the background, as the history is.
        SystemClock.sleep(1_000)
        val firstSets = vm.core.drill.sets.value
        onUi { vm.core.openProfiles() }
        onUi { assertTrue(vm.core.addProfile("Ana", "cat")) }
        onUi { vm.core.closeProfiles() }
        val ana =
            vm.core.profiles.value.list!!
                .profiles
                .single { it.nickname == "Ana" }
        try {
            onUi { vm.core.selectProfile(ana.id) }
            waitFor("Ana active with no sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == ana.id &&
                    vm.core.drill.sets.value
                        .isEmpty()
            }
            onUi { vm.core.navigate(Screen.PRACTICE) }
            connectFakePiano()
            onUi { vm.core.navigate(Screen.HOME) }
            onUi { vm.core.drill.setMs = 20_000 }
            compose.onNodeWithTag("startDrill").performScrollTo().performClick()
            val drill = vm.core.drill.ui

            fun nextPrompt(answered: Int) =
                waitFor("prompt ${answered + 1} engraved and drawn") {
                    val u = drill.value
                    u.answered == answered &&
                        u.ready &&
                        u.prompt != null &&
                        compose
                            .onAllNodes(
                                androidx.compose.ui.test
                                    .hasTestTag("drillStaff") and
                                    androidx.compose.ui.test
                                        .hasStateDescription(io.github.lingshf.pianocoach.ui.PAGE_DRAWN),
                            ).fetchSemanticsNodes()
                            .size == 1
                }

            nextPrompt(0)
            assertNotNull("Verovio engraves the prompt", drill.value.svg)
            assertTrue(drill.value.svg!!.contains("drill-n0"))
            assertEquals(1, drill.value.level)
            compose.onNodeWithTag("drillLevel").assertTextContains("Treble", substring = true)
            shot("emu-an40-1-prompt")

            // A miss: the prompt stays and names the key played.
            val missed = drill.value.prompt!!
            val wrong = missed.pitches.single() + 1
            assertTrue(piano.noteOn(wrong))
            waitFor("the miss shown") { drill.value.feedback?.played == wrong }
            compose.onNodeWithTag("drillPlayed").assertTextContains("You played", substring = true)
            shot("emu-an40-2-miss")
            piano.noteOff(wrong)
            assertEquals(missed, drill.value.prompt)

            // Then right answers: five in a row at the first try raise the level.
            var answered = 0
            while (drill.value.level == 1) {
                val p = drill.value.prompt!!
                p.pitches.forEach { assertTrue(piano.noteOn(it)) }
                p.pitches.forEach { piano.noteOff(it) }
                answered++
                waitFor("answer $answered graded") { drill.value.answered == answered }
                if (drill.value.level == 1) nextPrompt(answered)
                assertTrue("the level rises within the set", answered <= 6)
            }
            assertEquals(6, answered)
            nextPrompt(answered)
            compose.onNodeWithTag("drillLevel").assertTextContains("Bass", substring = true)
            shot("emu-an40-3-level-up")

            waitFor("the set finished", 30_000) { drill.value.summary != null }
            val set = drill.value.summary!!
            assertEquals(6, set.answered)
            assertEquals(5, set.rightFirstTry)
            assertEquals(2, set.endLevel)
            assertEquals(mapOf(missed.label to 1), set.misses)
            compose.onNodeWithTag("drillSummary").assertIsDisplayed()
            compose.onNodeWithTag("drillMissed").assertTextContains("${missed.label} · 1", substring = true)
            shot("emu-an40-4-summary")

            compose.onNodeWithTag("drillBack").performClick()
            waitFor("Home") { vm.ui.value.screen == Screen.HOME }
            compose.onNodeWithTag("drillLast").performScrollTo().assertTextEquals(
                io.github.lingshf.pianocoach.ui
                    .drillLine(set),
            )
            onUi { vm.core.navigate(Screen.HISTORY) }
            compose.onAllNodesWithTag("historyDrill").assertCountEquals(1)
            shot("emu-an40-5-history")

            // The first player's sets are untouched, and Ana's set is still hers after switching back.
            onUi { vm.core.selectProfile(first.id) }
            waitFor("first profile back with its own sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == first.id &&
                    vm.core.drill.sets.value == firstSets
            }
            onUi { vm.core.selectProfile(ana.id) }
            waitFor("Ana's set reloaded from her file") { vm.core.drill.sets.value == listOf(set) }
        } finally {
            onUi { vm.core.drill.setMs = pianocoach.drill.NoteDrill.SET_MS }
            onUi { vm.core.selectProfile(first.id) }
            onUi { vm.core.openProfiles() }
            onUi { vm.core.deleteProfile(ana.id) }
            onUi { vm.core.closeProfiles() }
        }
    }

    /** AN41: a Finding keys set on the fake piano, named not engraved, kept for its player only. */
    @Test
    fun aFindingKeysSetIsPlayedOnTheFakePianoAndKeptForThatPlayer() {
        val first =
            vm.core.profiles.value.list!!
                .active!!
        SystemClock.sleep(1_000)
        val firstKeys = vm.core.keys.sets.value
        val firstDrills = vm.core.drill.sets.value
        onUi { vm.core.openProfiles() }
        onUi { assertTrue(vm.core.addProfile("Ben", "cat")) }
        onUi { vm.core.closeProfiles() }
        val ben =
            vm.core.profiles.value.list!!
                .profiles
                .single { it.nickname == "Ben" }
        try {
            onUi { vm.core.selectProfile(ben.id) }
            waitFor("Ben active with no sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == ben.id &&
                    vm.core.keys.sets.value
                        .isEmpty()
            }
            onUi { vm.core.navigate(Screen.PRACTICE) }
            connectFakePiano()
            onUi { vm.core.navigate(Screen.HOME) }
            onUi { vm.core.keys.setMs = 20_000 }
            compose.onNodeWithTag("startKeys").performScrollTo().performClick()
            waitFor("Finding keys") { vm.ui.value.screen == Screen.KEYS }
            val keys = vm.core.keys.ui

            fun nextPrompt(answered: Int) =
                waitFor("prompt ${answered + 1} shown") {
                    val u = keys.value
                    u.answered == answered && u.ready && u.prompt != null
                }

            nextPrompt(0)
            assertNull("A named prompt is not engraved", keys.value.svg)
            assertEquals(1, keys.value.level)
            compose.onNodeWithTag("keysPrompt").assertTextEquals(keys.value.prompt!!.display)
            compose.onNodeWithTag("drillLevel").assertTextContains("Middle octave", substring = true)
            shot("emu-an41-1-prompt")

            val missed = keys.value.prompt!!
            val wrong = missed.pitches.single() + 2
            assertTrue(piano.noteOn(wrong))
            waitFor("the miss shown") { keys.value.feedback?.played == wrong }
            compose.onNodeWithTag("drillPlayed").assertTextContains("You played", substring = true)
            shot("emu-an41-2-miss")
            piano.noteOff(wrong)
            assertEquals(missed, keys.value.prompt)

            var answered = 0
            while (keys.value.level == 1) {
                val p = keys.value.prompt!!
                p.pitches.forEach { assertTrue(piano.noteOn(it)) }
                p.pitches.forEach { piano.noteOff(it) }
                answered++
                waitFor("answer $answered graded") { keys.value.answered == answered }
                if (keys.value.level == 1) nextPrompt(answered)
                assertTrue("the level rises within the set", answered <= 6)
            }
            assertEquals(6, answered)
            nextPrompt(answered)
            compose.onNodeWithTag("drillLevel").assertTextContains("Black-key groups", substring = true)
            shot("emu-an41-3-level-up")

            waitFor("the set finished", 30_000) { keys.value.summary != null }
            val set = keys.value.summary!!
            assertEquals(6, set.answered)
            assertEquals(5, set.rightFirstTry)
            assertEquals(2, set.endLevel)
            assertEquals(mapOf(missed.label to 1), set.misses)
            compose.onNodeWithTag("drillSummary").assertIsDisplayed()
            shot("emu-an41-4-summary")

            compose.onNodeWithTag("drillBack").performClick()
            waitFor("Home") { vm.ui.value.screen == Screen.HOME }
            compose.onNodeWithTag("keysLast").performScrollTo().assertTextEquals(
                io.github.lingshf.pianocoach.ui
                    .drillLine(set, pianocoach.drill.KeyLevels),
            )
            assertTrue(
                "Note reading keeps no Finding keys set",
                vm.core.drill.sets.value
                    .isEmpty(),
            )
            onUi { vm.core.navigate(Screen.HISTORY) }
            compose.onAllNodesWithTag("historyKeys").assertCountEquals(1)
            compose.onAllNodesWithTag("historyDrill").assertCountEquals(0)
            shot("emu-an41-5-history")

            onUi { vm.core.selectProfile(first.id) }
            waitFor("first profile back with its own sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == first.id &&
                    vm.core.keys.sets.value == firstKeys &&
                    vm.core.drill.sets.value == firstDrills
            }
            onUi { vm.core.selectProfile(ben.id) }
            waitFor("Ben's set reloaded from his file") { vm.core.keys.sets.value == listOf(set) }
        } finally {
            onUi { vm.core.keys.setMs = pianocoach.drill.NoteDrill.SET_MS }
            onUi { vm.core.selectProfile(first.id) }
            onUi { vm.core.openProfiles() }
            onUi { vm.core.deleteProfile(ben.id) }
            onUi { vm.core.closeProfiles() }
        }
    }

    /** AN45: Play it back on the fake piano: phrases heard on the piano, played back, kept for that player only. */
    @Test
    fun aPlayItBackSetIsHeardOnTheFakePianoAndKeptForThatPlayer() {
        val first =
            vm.core.profiles.value.list!!
                .active!!
        SystemClock.sleep(1_000)
        val firstEars = vm.core.ear.sets.value
        onUi { vm.core.openProfiles() }
        onUi { assertTrue(vm.core.addProfile("Ben", "cat")) }
        onUi { vm.core.closeProfiles() }
        val ben =
            vm.core.profiles.value.list!!
                .profiles
                .single { it.nickname == "Ben" }
        try {
            onUi { vm.core.selectProfile(ben.id) }
            waitFor("Ben active with no sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == ben.id &&
                    vm.core.ear.sets.value
                        .isEmpty()
            }
            onUi { vm.core.navigate(Screen.PRACTICE) }
            connectFakePiano()
            onUi { vm.core.navigate(Screen.HOME) }
            compose.onNodeWithTag("startEar").performScrollTo().performClick()
            waitFor("Play it back") { vm.ui.value.screen == Screen.EAR }
            val ear = vm.core.ear.ui

            fun heard(from: Int) =
                piano.received.value
                    .drop(from)
                    .filter { it.type == OutMessage.Type.ON }
                    .map { it.pitch }

            fun yourTurn(answered: Int) =
                waitFor("phrase ${answered + 1} heard", 15_000) {
                    val u = ear.value
                    u.answered == answered && u.number == answered + 1 && u.phrase != null && !u.listening
                }

            var mark = 0
            yourTurn(0)
            val p1 = ear.value.phrase!!
            assertEquals("the phrase is heard on the piano", p1.pitches, heard(mark))
            assertEquals(1, ear.value.level)
            compose.onNodeWithTag("earStatus").assertTextEquals("Your turn")
            compose.onNodeWithTag("earFirst").assertTextContains("Starts on", substring = true)
            shot("emu-an45-1-your-turn")

            val wrong = p1.pitches[0] + 13
            assertTrue(piano.noteOn(wrong))
            waitFor("the miss shown") { ear.value.feedback?.played == wrong }
            compose.onNodeWithTag("earPlayed").assertTextContains("You played", substring = true)
            piano.noteOff(wrong)

            mark = piano.received.value.size
            compose.onNodeWithTag("earReplay").performClick()
            waitFor("replayed") { ear.value.replays == 1 }
            yourTurn(0)
            assertEquals("Replay plays it again", p1.pitches, heard(mark))

            compose.onNodeWithTag("earShowNotes").performClick()
            waitFor("notes engraved") { ear.value.svg != null }
            compose.onNodeWithTag("earStaff").assertIsDisplayed()
            shot("emu-an45-2-notes-shown")

            var answered = 0
            while (true) {
                val p = ear.value.phrase!!
                p.pitches.forEach {
                    assertTrue(piano.noteOn(it))
                    piano.noteOff(it)
                }
                answered++
                waitFor("answer $answered graded") { ear.value.answered == answered }
                if (answered == pianocoach.drill.EarDrill.PHRASES) break
                mark = piano.received.value.size
                yourTurn(answered)
                assertEquals(ear.value.phrase!!.pitches, heard(mark))
            }
            waitFor("the set finished") { ear.value.summary != null }
            val set = ear.value.summary!!
            assertEquals(10, set.answered)
            assertEquals(9, set.rightFirstTry)
            assertEquals(1, set.replays)
            compose.onNodeWithTag("earSummary").assertIsDisplayed()
            shot("emu-an45-3-summary")

            compose.onNodeWithTag("earBack").performClick()
            waitFor("Home") { vm.ui.value.screen == Screen.HOME }
            compose
                .onNodeWithTag("earLast")
                .performScrollTo()
                .assertTextEquals(
                    io.github.lingshf.pianocoach.ui
                        .earLine(set),
                )
            onUi { vm.core.navigate(Screen.HISTORY) }
            compose.onAllNodesWithTag("historyEar").assertCountEquals(1)
            shot("emu-an45-4-history")

            onUi { vm.core.selectProfile(first.id) }
            waitFor("first profile back with its own sets") {
                vm.core.profiles.value.list!!
                    .active
                    ?.id == first.id &&
                    vm.core.ear.sets.value == firstEars
            }
            onUi { vm.core.selectProfile(ben.id) }
            waitFor("Ben's set reloaded from his file") { vm.core.ear.sets.value == listOf(set) }
        } finally {
            onUi { vm.core.selectProfile(first.id) }
            onUi { vm.core.openProfiles() }
            onUi { vm.core.deleteProfile(ben.id) }
            onUi { vm.core.closeProfiles() }
        }
    }

    @Test
    fun tempoModeRunIsGradedByStampAndReported() {
        openTwinkle()
        connectFakePiano()
        compose.onNodeWithTag("settingsChip").performClick()
        compose.onNodeWithTag("practice-mode-tempo").performScrollTo().performClick()
        closeSheet()
        waitFor("tempo mode ready") { vm.ui.value.mode == PracticeMode.TEMPO && vm.core.tempo.view.value != null }
        val ready = vm.core.tempo.view.value!!
        shot("emu-tempo-1-ready")

        val events = sectionEvents()
        val plan = TempoSession(events, null, ready.bpm, ready.tempoPercent, ready.countInBeats)
        compose.onNodeWithTag("tempoStart").performClick()
        waitFor("tempo run started") {
            vm.core.tempo.view.value
                ?.started == true
        }
        val t0 = runStartMs()

        // Event 1 early, 2 late, 3 a wrong note then on time, 4 missed, the rest on time. Each note
        // is sent once its time has come and carries that time as its stamp, as a piano would.
        val missed = 4

        data class Note(val at: Long, val on: Boolean, val pitch: Int)
        val notes =
            events.indices
                .filter { it != missed }
                .flatMap { i ->
                    val offset =
                        when (i) {
                            1 -> -170
                            2 -> 180
                            else -> 20
                        }
                    val at = t0 + plan.due[i].toLong() + offset
                    val wrong = if (i == 3) listOf(Note(at - 60, true, 30), Note(at - 30, false, 30)) else emptyList()
                    wrong + events[i].pitches.flatMap { p -> listOf(Note(at, true, p), Note(at + 150, false, p)) }
                }.sortedBy { it.at }
        var runningShot = false
        for (n in notes) {
            if (!runningShot && n.at > t0 + plan.due[2].toLong() + 400) {
                shot("emu-tempo-2-running")
                runningShot = true
            }
            val wait = n.at - nowMs()
            if (wait > 0) SystemClock.sleep(wait)
            if (n.on) piano.noteOn(n.pitch, 80, n.at) else piano.noteOff(n.pitch, n.at)
        }

        waitFor("tempo report", 15_000) {
            vm.ui.value.tempoReport
                ?.finished == true
        }
        compose.waitForIdle()
        val report = vm.ui.value.tempoReport!!
        val grades = report.grades.associate { it.event to it.grade }
        assertEquals(TempoGrade.EARLY, grades[1])
        assertEquals(TempoGrade.LATE, grades[2])
        assertEquals(TempoGrade.ON_TIME, grades[3])
        assertEquals(TempoGrade.MISSED, grades[missed])
        assertEquals(events.size - 3, report.timing.onTime)
        assertEquals(1, report.wrongNoteCount)
        compose.onNodeWithTag("tempoReport").assertIsDisplayed()
        compose
            .onNodeWithTag("timingCounts")
            .assertTextContains("On time ${events.size - 3} · early 1 · late 1 · missed 1")
        shot("emu-tempo-3-report")
    }

    /** AN44: rhythm practice taps every event on one key; it is graded by time only and saved without stars. */
    @Test
    fun aRhythmRunTappedOnOneKeyIsReportedPerMeasureAndSavedWithoutStars() {
        openTwinkle()
        connectFakePiano()
        compose.onNodeWithTag("settingsChip").performClick()
        compose.onNodeWithTag("practice-more-settings").performScrollTo().performClick()
        compose.onNodeWithTag("practice-rhythm").performScrollTo().performClick()
        closeSheet()
        waitFor("rhythm ready") { vm.ui.value.rhythm && vm.ui.value.mode == PracticeMode.TEMPO && vm.core.tempo.view.value != null }
        compose.onNodeWithTag("rhythmHint").assertTextEquals("Tap the rhythm on any key")
        val ready = vm.core.tempo.view.value!!
        val takesBefore = vm.core.takes.value.takes.size
        val newestBefore =
            vm.core.history.value
                .firstOrNull()
                ?.id

        val events = Rhythm.events(sectionEvents())
        val plan = TempoSession(events, null, ready.bpm, ready.tempoPercent, ready.countInBeats)
        compose.onNodeWithTag("tempoStart").performClick()
        waitFor("rhythm run started") {
            vm.core.tempo.view.value
                ?.started == true
        }
        val t0 = runStartMs()
        shot("emu-rhythm-1-running")

        // One key far from the score: 1 early, 2 late, 4 missed, the rest on time, one extra tap in the widest gap.
        val key = 30
        val missed = 4
        val gap = (0 until events.size - 1).filter { it != missed && it + 1 != missed }.maxBy { plan.due[it + 1] - plan.due[it] }
        assertTrue("a gap with no open window", plan.due[gap + 1] - plan.due[gap] > 2 * TempoSession.WINDOW_MS + 100)
        val taps =
            events.indices.filter { it != missed }.map { i ->
                t0 + plan.due[i].toLong() +
                    when (i) {
                        1 -> -170
                        2 -> 180
                        else -> 20
                    }
            } + (t0 + ((plan.due[gap] + plan.due[gap + 1]) / 2).toLong())
        val notes = taps.flatMap { listOf(it to true, it + 80 to false) }.sortedBy { it.first }
        for ((at, on) in notes) {
            val wait = at - nowMs()
            if (wait > 0) SystemClock.sleep(wait)
            if (on) piano.noteOn(key, 80, at) else piano.noteOff(key, at)
        }

        waitFor("rhythm report", 15_000) {
            vm.ui.value.tempoReport
                ?.finished == true
        }
        compose.waitForIdle()
        val report = vm.ui.value.tempoReport!!
        val grades = report.grades.associate { it.event to it.grade }
        assertEquals(TempoGrade.EARLY, grades[1])
        assertEquals(TempoGrade.LATE, grades[2])
        assertEquals(TempoGrade.MISSED, grades[missed])
        assertEquals(events.size - 3, report.timing.onTime)
        assertEquals(1, report.wrongNoteCount)
        compose.onNodeWithTag("tempoReport").assertIsDisplayed()
        compose.onNodeWithTag("extraTaps").assertTextEquals("Extra taps 1")
        compose.onNodeWithTag("bestNote").assertDoesNotExist()
        compose.onNodeWithTag("beatMark:1").performScrollTo().performClick()
        compose.onNodeWithTag("beatDetail").assertTextContains("early", substring = true)
        shot("emu-rhythm-2-report")

        waitFor("rhythm run saved") {
            vm.core.history.value
                .firstOrNull()
                ?.id
                .let { it != null && it != newestBefore }
        }
        val saved =
            vm.core.history.value
                .first()
        assertTrue(saved.rhythm)
        assertEquals(0, saved.stars)
        assertNull(saved.measureMistakes)
        assertEquals(takesBefore, vm.core.takes.value.takes.size)
    }

    /** AN14: the demo plays on the connected piano; disconnecting it mid-demo falls back to this device. */
    @Test
    fun demoPlaysOnTheConnectedPianoAndFallsBackWhenItIsDisconnected() {
        openTwinkle()
        connectFakePiano()
        compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("demo notes received by the piano") { piano.received.value.count { it.type == OutMessage.Type.ON } >= 3 }
        assertTrue(vm.ui.value.demoOnPiano)
        compose.onNodeWithTag("feedback").assertTextEquals("Demo playing on the piano")
        shot("emu-demo-1-on-piano")

        onUi { vm.disconnect() }
        waitFor("demo carries on locally") { vm.ui.value.demoPlaying && !vm.ui.value.demoOnPiano }
        val received = piano.received.value
        assertEquals(OutMessage(OutMessage.Type.ALL_OFF), received.last())
        compose.onNodeWithTag("feedback").assertTextEquals("Demo playing")
        shot("emu-demo-2-fell-back-to-device")

        compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("demo stopped") { !vm.ui.value.demoPlaying }
        assertEquals("the piano hears nothing after the disconnect", received, piano.received.value)
    }

    /** AN42 (P17): a pass is a take; it plays back from the report to the piano, is kept, listed under Takes and exported. */
    @Test
    fun aPassIsATakeThatPlaysBackIsKeptListedAndExported() {
        openTwinkle()
        onUi { vm.setGoal(1) }
        connectFakePiano()
        openPianoSheet()
        compose.onNodeWithTag("fakePianoPlay").performScrollTo().performClick()
        waitFor("report after the pass", 30_000, panelClock = true) { vm.ui.value.report != null }
        runCatching {
            waitFor("the pass is a take") {
                val id = vm.ui.value.lastTakeId
                id != null &&
                    vm.core.takes.value.takes
                        .any { it.id == id }
            }
        }.onFailure {
            val t = vm.core.takes.value
            throw AssertionError("${it.message}; last=${vm.ui.value.lastTakeId} p=${t.profileId} s=${t.scoreId} n=${t.takes.size} e=${t.error}", it)
        }
        val id = vm.ui.value.lastTakeId!!
        val take =
            vm.core.takes.value.takes
                .first { it.id == id }
        val played = take.events.filter { it.kind == pianocoach.take.TakeEventKind.ON }.map { it.value }
        assertEquals(
            "every expected note of the section was played",
            sectionEvents().flatMap { it.pitches },
            played,
        )
        assertEquals(100, take.accuracyPercent)
        compose.onNodeWithTag("reportTakes").assertIsDisplayed()
        compose.onNodeWithTag("reportKeepTake").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("kept") {
            vm.core.takes.value.takes
                .first { it.id == id }
                .kept
        }
        compose.onNodeWithTag("reportKeepTake").assertTextContains("Kept", substring = true)
        shot("an42-1-report-take")

        val before = piano.received.value.size
        compose.onNodeWithTag("reportPlayTake").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the take plays") { vm.ui.value.playing == "Your take" }
        compose.onNodeWithTag("progress").assertTextEquals("Your take")
        compose.onNodeWithTag("feedback").assertTextEquals("Playing on the piano")
        shot("an42-2-playing-take")
        waitFor("the take played to the piano", 30_000) { !vm.ui.value.demoPlaying }
        assertEquals(
            "the piano hears the take's notes",
            played,
            piano.received.value
                .drop(before)
                .filter { it.type == OutMessage.Type.ON }
                .map { it.pitch },
        )

        onUi { vm.core.openPiece(vm.ui.value.selected!!) }
        val i =
            vm.core.takes.value.takes
                .indexOfFirst { it.id == id }
        compose.onNodeWithTag("detail-takes").performScrollTo()
        compose.onNodeWithTag("takeLabel-$i").performScrollTo().assertTextContains("★", substring = true)
        compose.onNodeWithTag("takeKeep-$i").assertTextEquals("Unkeep")
        compose.onNodeWithTag("takeExport-$i").assertIsDisplayed()
        shot("an42-3-detail-takes")

        val (name, bytes) = vm.core.exportTake(id)!!
        assertTrue(
            name,
            name.startsWith(
                vm.ui.value.selected!!
                    .title,
            ) &&
                name.endsWith(".mid"),
        )
        val uri =
            io.github.lingshf.pianocoach.ui
                .midiUri(compose.activity, name, bytes)
        val shared =
            compose.activity.contentResolver
                .openInputStream(uri)!!
                .use { it.readBytes() }
        assertTrue("the shared file is the take's MIDI file", shared.contentEquals(bytes))
        assertEquals("MThd", String(shared, 0, 4))

        // Kept takes are capped per piece: leave none behind for the next run.
        compose.onNodeWithTag("takeDelete-$i").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        waitFor("deleted") {
            vm.core.takes.value.takes
                .none { it.id == id }
        }
    }

    @Test
    fun unplugAndPlugInKeepsTheOldConnectionClosedUntilPickedAgain() {
        openTwinkle()
        connectFakePiano()
        vm.practice.view.value!!
            .current.pitches
            .forEach { assertTrue(piano.noteOn(it)) }
        waitFor("first note matched") {
            vm.practice.view.value!!
                .cursor == 1
        }
        val next =
            vm.practice.view.value!!
                .current.pitches

        openPianoSheet()
        compose.onNodeWithTag("fakePianoPlug").performScrollTo().performClick()
        waitFor("connection lost") { vm.midi.state.value is ConnectionState.Lost }
        compose.onNodeWithTag("inputStatus").assertTextContains("was disconnected", substring = true)
        compose.onNodeWithTag("use-fake:${piano.name}").assertDoesNotExist()
        compose.onNodeWithTag("fakePianoStatus").assertTextEquals("Unplugged")
        assertTrue(
            "a lost piano pauses practice",
            vm.practice.view.value!!
                .paused,
        )
        // Bytes still in flight on the lost connection are never graded (R2.3).
        next.forEach { piano.links[0].noteOn(it) }
        SystemClock.sleep(500)
        assertEquals(
            1,
            vm.practice.view.value!!
                .cursor,
        )
        shot("emu-plug-1-unplugged")

        compose.onNodeWithTag("fakePianoPlug").performScrollTo().performClick()
        waitFor("plugged in and listed") { piano.plugged.value }
        compose.onNodeWithTag("use-fake:${piano.name}").assertExists()
        SystemClock.sleep(500)
        assertTrue("never reopened on its own (D5)", vm.midi.state.value is ConnectionState.Lost)
        assertFalse(piano.noteOn(next[0]))

        connectFakePiano()
        next.forEach { piano.links[0].noteOn(it) }
        SystemClock.sleep(500)
        assertEquals(
            "the old connection stays closed",
            1,
            vm.practice.view.value!!
                .cursor,
        )
        next.forEach { assertTrue(piano.noteOn(it)) }
        waitFor("next note matched on the new connection") {
            vm.practice.view.value!!
                .cursor == 2
        }
        shot("emu-plug-2-reconnected")
    }

    private fun assertMeasureInView(what: String) {
        compose.waitForIdle()
        compose.onNodeWithTag("score-measure").assertExists()
        val view = compose.onNodeWithTag("score").getBoundsInRoot()
        val measure = compose.onNodeWithTag("score-measure").getBoundsInRoot()
        assertTrue("$what: measure $measure inside the score view $view", measure.top >= view.top && measure.bottom <= view.bottom)
    }

    /** How far the score is scrolled, in dp; page 0's unclipped position (its bounds are clipped once it scrolls away). */
    private fun scrolledBy(): Float {
        val density = compose.activity.resources.displayMetrics.density
        val view =
            compose
                .onNodeWithTag("score")
                .fetchSemanticsNode()
                .positionInRoot.y
        val page =
            compose
                .onNodeWithTag("score-page-0")
                .fetchSemanticsNode()
                .positionInRoot.y
        return (view - page) / density
    }

    private fun playUntilMeasure(measure: Int) {
        while (vm.practice.view.value!!
                .current.measure < measure
        ) {
            val cursor =
                vm.practice.view.value!!
                    .cursor
            val pitches =
                vm.practice.view.value!!
                    .current.pitches
            pitches.forEach { assertTrue(piano.noteOn(it)) }
            waitFor("event $cursor matched") {
                vm.practice.view.value!!
                    .cursor > cursor
            }
            pitches.forEach { piano.noteOff(it) }
        }
    }

    /** AN15: on a long score the view follows the measure, turns pages, pauses for a hand scroll and jumps to a section. */
    @Test
    fun aLongScoreFollowsTheMeasureAcrossPagesAndSections() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val prelude =
            vm.ui.value.scores
                .first { it.asset == "prelude-in-c.musicxml" }
        onUi { vm.core.practise(prelude) }
        waitFor("Prelude loaded and rendered", 90_000) {
            val s = vm.ui.value
            s.selected == prelude && !s.loading && s.error == null && s.pages.size > 1 && vm.practice.view.value != null
        }
        connectFakePiano()
        assertMeasureInView("start")
        assertEquals(0f, scrolledBy(), 1f)
        shot("emu-follow-1-start")

        playUntilMeasure(12)
        assertTrue(vm.ui.value.following)
        assertMeasureInView("measure 12")
        assertTrue("the view turned past the start", scrolledBy() > 0f)
        shot("emu-follow-2-measure-12")

        compose.onNodeWithTag("score-scroll").performTouchInput { swipeDown() }
        waitFor("following paused by the hand scroll") { !vm.ui.value.following }
        compose.onNodeWithTag("score-follow").assertIsDisplayed()
        val handScroll = scrolledBy()
        playUntilMeasure(13)
        compose.waitForIdle()
        assertEquals("a hand scroll is kept while playing", handScroll, scrolledBy(), 1f)
        shot("emu-follow-3-hand-scroll")

        compose.onNodeWithTag("score-follow").performClick()
        waitFor("following again") { vm.ui.value.following }
        compose.onNodeWithTag("score-follow").assertDoesNotExist()
        assertMeasureInView("after Follow")
        shot("emu-follow-4-follow-again")

        onUi { vm.setSection(Section(28, 31)) }
        waitFor("section 28–31 set") {
            vm.ui.value.section == Section(28, 31) &&
                vm.practice.view.value!!
                    .current.measure == 28
        }
        assertMeasureInView("section start")
        val sectionStart = vm.ui.value.followMeasure
        shot("emu-follow-5-section-28")

        compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the demo moves to the next measure", 30_000) { vm.ui.value.followMeasure != sectionStart }
        assertTrue(vm.ui.value.demoPlaying)
        assertMeasureInView("demo")
        shot("emu-follow-6-demo")
        compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("demo stopped, back at the section start") { !vm.ui.value.demoPlaying && vm.ui.value.followMeasure == sectionStart }
    }

    /**
     * The whole current system, as drawn (R8.11), is in the score view, and the next one too when both
     * fit. The view turns (current system to the top) only when they are not, as on Windows (#43).
     */
    private fun currentSystemInView(what: String) {
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        val view = compose.onNodeWithTag("score").getBoundsInRoot()
        val widthPx = (view.right - view.left).value * density
        val heightPx = (view.bottom - view.top).value * density
        val scrollPx = scrolledBy() * density
        val layouts =
            vm.ui.value.pages
                .map { it.layout }
        val (current, next) = ScoreFollow.spans(layouts, vm.ui.value.followMeasure!!, widthPx)!!
        val top = current.top - scrollPx
        val bottom = current.bottom - scrollPx
        val measure = compose.onNodeWithTag("score-measure").getBoundsInRoot()
        val state =
            "scroll $scrollPx px, measure ${vm.ui.value.followMeasure} at " +
                "${(measure.top - view.top).value * density}..${(measure.bottom - view.top).value * density} px, " +
                "system $current, following ${vm.ui.value.following}"
        assertTrue("$what: the system's top ($top px) is in view; $state", top >= -2f)
        // A system taller than the view shows from its top; otherwise all of it is in view.
        assertTrue(
            "$what: its bottom ($bottom px) is in the view ($heightPx px); $state",
            bottom <= heightPx + 2f || current.bottom - current.top > heightPx,
        )
        if (next.bottom - current.top <= heightPx) {
            assertTrue("$what: the next system (to ${next.bottom - scrollPx} px) is in view too; $state", next.bottom - scrollPx <= heightPx + 2f)
        }
    }

    private fun zoomTo(percent: Int, how: () -> Unit) {
        val before = vm.ui.value.engraving
        how()
        waitFor("engraved at $percent%", 30_000) {
            vm.ui.value.zoom == percent && vm.ui.value.engraving != before && vm.ui.value.following
        }
        compose.onNodeWithTag("zoomMenu").assertTextEquals("$percent%")
        // The follow scroll animates after the new pages are laid out.
        SystemClock.sleep(800)
    }

    /** AN18: zoom 50–200% re-engraves the score, which reflows; the whole current system stays in view. */
    @Test
    fun zoomReEngravesTheScoreAndKeepsTheWholeCurrentSystemInView() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val prelude =
            vm.ui.value.scores
                .first { it.asset == "prelude-in-c.musicxml" }
        onUi { vm.core.practise(prelude) }
        waitFor("Prelude loaded and rendered", 90_000) {
            val s = vm.ui.value
            s.selected == prelude && !s.loading && s.error == null && s.pages.isNotEmpty() && vm.practice.view.value != null
        }
        connectFakePiano()
        compose.onNodeWithTag("zoomMenu").assertTextEquals("100%")
        playUntilMeasure(12)
        // The follow scroll animates after the cursor moves.
        SystemClock.sleep(800)
        val systems = mutableMapOf<Int, Int>()

        currentSystemInView("100%")
        systems[100] = systemCount()
        shot("emu-zoom-100")

        zoomTo(50) { onUi { vm.core.setZoom(50) } }
        openZoomMenu()
        compose.onNodeWithTag("zoomOut").assertIsNotEnabled()
        closeZoomMenu()
        assertMeasureInView("50%")
        currentSystemInView("50%")
        systems[50] = systemCount()
        shot("emu-zoom-50")

        zoomTo(200) { onUi { vm.core.setZoom(200) } }
        openZoomMenu()
        compose.onNodeWithTag("zoomIn").assertIsNotEnabled()
        closeZoomMenu()
        assertMeasureInView("200%")
        currentSystemInView("200%")
        systems[200] = systemCount()
        shot("emu-zoom-200")

        assertTrue("smaller notes fit more measures on a line: $systems", systems[50]!! < systems[100]!! && systems[100]!! < systems[200]!!)

        openZoomMenu()
        zoomTo(175) { compose.onNodeWithTag("zoomOut").performClick() }
        zoomTo(100) { compose.onNodeWithTag("zoomReset").performClick() }
        closeZoomMenu()
        currentSystemInView("back to 100%")
        assertEquals("the same layout as before", systems[100], systemCount())
        val profiles = checkNotNull(vm.core.profiles.value.list)
        assertEquals(100, profiles.active?.zoom)
    }

    private fun systemCount() =
        vm.ui.value.pages
            .sumOf { it.layout.systems.size }

    /**
     * AN15: the demo's position follows measure starts, also through a leading rest (right hand of
     * the Prelude's measure 2), and its notes keep time while the highlighted page is redrawn.
     */
    @Test
    fun aLongScoreDemoFollowsRestsAndKeepsTimeWhilePagesRedraw() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val prelude =
            vm.ui.value.scores
                .first { it.asset == "prelude-in-c.musicxml" }
        onUi { vm.core.practise(prelude) }
        waitFor("Prelude loaded and rendered", 90_000) {
            val s = vm.ui.value
            s.selected == prelude && !s.loading && s.error == null && s.pages.size > 1 && vm.practice.view.value != null
        }
        connectFakePiano()

        // Real Verovio timing: the right hand's measure 2 starts with a rest, and the demo is in measure 2 then.
        onUi { vm.setHands(pianocoach.score.HandSelection.RIGHT) }
        val right = vm.core.demoSteps()
        val firstOfM2 = right.first { it.measure != right.first().measure }
        assertTrue("measure 2 starts with the right hand resting", firstOfM2.on.isEmpty())
        assertTrue("before its first right-hand note", right.first { it.on.isNotEmpty() && it.atMs >= firstOfM2.atMs }.atMs > firstOfM2.atMs)

        onUi {
            vm.setHands(pianocoach.score.HandSelection.BOTH)
            vm.setSection(Section(1, 4))
        }
        waitFor("section 1–4 set") { vm.ui.value.section == Section(1, 4) }
        val steps = vm.core.demoSteps()
        val expected = steps.flatMap { step -> step.on.map { step.atMs } }
        piano.clearReceived()
        compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
        // Polled without the test harness, whose idle sync runs on the main thread and would itself hold notes back.
        val end = SystemClock.uptimeMillis() + 60_000
        while (vm.ui.value.demoPlaying && SystemClock.uptimeMillis() < end) SystemClock.sleep(50)
        assertTrue("the demo played the section", !vm.ui.value.demoPlaying)
        val ons = piano.received.value.filter { it.type == OutMessage.Type.ON }
        assertEquals("every note of the section reached the piano", expected.size, ons.size)
        val late = ons.indices.map { i -> (ons[i].atMs - ons[0].atMs) - (expected[i] - expected[0]) }
        android.util.Log.i("EmulatorJourneyTest", "demo note lateness ms: max ${late.max()} min ${late.min()} over ${late.size}: $late")
        // Page renders and slow frames (up to a second of GPU work on the emulator) used to hold notes back.
        assertTrue("demo notes keep time (lateness ${late.min()}..${late.max()} ms)", late.all { it in -40..100 })
    }

    /**
     * AN16: a complex score (R8) with repeats, D.S. al Coda and a tempo map, imported from the test
     * APK's assets (the shared complex fixtures are never bundled in the app). Real Verovio engraves
     * it; practice, following and the demo use the played order.
     */
    @Test
    fun aComplexScoreIsPractisedAndPlayedInPerformanceOrder() {
        val name = "synthetic-ds-coda.musicxml"
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        val xml = assets.open("complex/$name").use { it.readBytes().decodeToString() }
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        onUi { vm.core.importScore({ name }) { assets.open("complex/$name") } }
        waitFor("the complex score imported, engraved and in performance order", 90_000) {
            val s = vm.ui.value
            s.selected?.imported == true &&
                !s.loading &&
                s.error == null &&
                s.importError == null &&
                s.pages.isNotEmpty() &&
                s.performanceOrder &&
                vm.practice.view.value != null
        }
        // The import asks for its library details (docs/ux.md), prefilled from the file; level 2 and a tag are saved.
        waitFor("the details dialog") { vm.ui.value.editingDetails != null }
        val prefilled =
            checkNotNull(
                vm.ui.value.editingDetails
                    ?.details,
            )
        compose.onNodeWithTag("detailsTitleEn").assertTextContains(prefilled.title.en)
        compose.onNodeWithTag("detailsLevel-2").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("detailsTag-dance").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithTag("detailsTag-sonata").performScrollTo().performSemanticsAction(SemanticsActions.OnClick)
        shot("emu-an23-import-details")
        compose.onNodeWithTag("saveDetails").performSemanticsAction(SemanticsActions.OnClick)
        waitFor("the details saved") {
            vm.ui.value.editingDetails == null &&
                vm.ui.value.selected
                    ?.piece
                    ?.level == 2
        }
        assertEquals(
            setOf("dance", "sonata"),
            vm.ui.value.selected
                ?.piece
                ?.tags,
        )
        assertEquals(
            "saving the details keeps the loaded score",
            vm.ui.value.selected
                ?.asset,
            vm.core.loadedScore
                ?.info
                ?.asset,
        )
        val imported = checkNotNull(vm.ui.value.selected)
        try {
            assertEquals("measure 1 is played three times, 3 and 4 twice", mapOf(1 to 3, 3 to 2, 4 to 2), vm.ui.value.repeats)
            val performance = pianocoach.score.PerformanceScore.parse(xml)!!
            val events = sectionEvents()
            assertEquals("R8 events in played order", performance.events(pianocoach.score.HandSelection.BOTH), events.map { it.copy(noteIds = emptyList()) })
            val pitchOf = checkNotNull(vm.core.loadedScore).pitches
            events.forEach { e ->
                assertEquals(
                    "event ${e.measure}/${e.beat} is linked to all its engraved notes",
                    e.pitches,
                    e.noteIds
                        .map { pitchOf.getValue(it) }
                        .distinct()
                        .sorted(),
                )
            }
            connectFakePiano()
            waitFor("the first page shows its notes") { pagesDrawn() > 0 && pagesDrawing() == 0 }
            shot("emu-an16-1-complex-loaded")

            // The demo walks the played measures: 1 2 | 1 3 4 5 | D.S. 1 3 4 | Coda 6.
            val score = checkNotNull(vm.core.loadedScore)
            val played = checkNotNull(score.played).map { it.measure }
            assertEquals(listOf(1, 2, 1, 3, 4, 5, 1, 3, 4, 6), played)
            val idOf = played.distinct().associateWith { m -> score.measureIdOf(events.first { it.measure == m })!! }
            val stepMeasures =
                vm.core
                    .demoSteps()
                    .mapNotNull { it.measure }
                    .fold(listOf<String>()) { a, m -> if (a.lastOrNull() == m) a else a + m }
            assertEquals("demo measures in played order", played.map { idOf.getValue(it) }, stepMeasures)

            onUi { vm.setDemoTempo(1.0) }
            // Every measure the view is told to follow, recorded as it is set: polling the state could
            // miss a short measure while the emulator is busy.
            val followed = java.util.Collections.synchronizedList(mutableListOf<String>())

            fun record(m: String) {
                if (followed.lastOrNull() != m) followed += m
            }
            onUi {
                vm.ui.value.followMeasure
                    ?.let(::record)
                vm.core.followListener = ::record
            }
            try {
                compose.onNodeWithTag("demo").performSemanticsAction(SemanticsActions.OnClick)
                waitFor("the demo started") { vm.ui.value.demoPlaying || followed.size >= 2 }
                waitFor("the demo passed the D.S.", 60_000) { followed.size >= 7 || !vm.ui.value.demoPlaying }
                shot("emu-an16-2-demo-after-ds")
                waitFor("the demo finished", 60_000) { !vm.ui.value.demoPlaying }
                compose.waitForIdle()
            } finally {
                onUi { vm.core.followListener = null }
            }
            // Following starts on the practice cursor (measure 1) and returns there after the demo.
            assertEquals("the view followed the D.S. jump back", stepMeasures + idOf.getValue(1), followed.toList())

            // Wait mode on the second pass of measure 1 (after the repeat) to measure 4: 1(2) 3 4.
            onUi {
                vm.setHands(pianocoach.score.HandSelection.RIGHT)
                vm.setGoal(1)
                vm.setSection(Section(1, 4, fromOccurrence = 2))
            }
            waitFor("section from the second pass of measure 1") {
                vm.ui.value.section == Section(1, 4, fromOccurrence = 2) &&
                    vm.practice.view.value!!
                        .current.occurrence == 2
            }
            val section = sectionEvents()
            assertEquals(listOf(1 to 2, 1 to 2, 3 to 1, 4 to 1), section.map { it.measure to it.occurrence })
            assertEquals(idOf.getValue(1), vm.ui.value.followMeasure)
            shot("emu-an16-3-section-pass-2")
            section.forEachIndexed { i, event ->
                waitFor("event $i is current") {
                    vm.practice.view.value!!
                        .cursor == i
                }
                waitFor("event $i's measure ${event.measure} followed") { vm.ui.value.followMeasure == idOf.getValue(event.measure) }
                event.pitches.forEach { assertTrue(piano.noteOn(it)) }
                waitFor("event $i matched") {
                    vm.practice.view.value!!
                        .cursor > i ||
                        vm.ui.value.report != null
                }
                event.pitches.forEach { piano.noteOff(it) }
            }
            waitFor("the section reached its goal") { vm.ui.value.report != null }
            shot("emu-an16-4-section-report")
        } finally {
            onUi { vm.deleteScore(imported) }
        }
    }

    /**
     * R8 scores whose piano changes staff count, or is a one-staff part after another, load through
     * the real path: the engraver gets declared staves, events link to their notes, pages draw.
     */
    @Test
    fun complexScoresWithLateStavesOrALaterPianoLoadAndLink() {
        val assets = InstrumentationRegistry.getInstrumentation().context.assets
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        for (name in listOf("synthetic-nested-repeats.musicxml", "synthetic-single-staff.musicxml")) {
            onUi { vm.core.importScore({ name }) { assets.open("complex/$name") } }
            waitFor("$name's details asked for") { vm.ui.value.editingDetails != null || vm.ui.value.importError != null }
            onUi { vm.core.closeDetails() }
            waitFor("$name imported and engraved", 90_000) {
                val s = vm.ui.value
                (s.selected?.imported == true && s.selected?.title != null && !s.loading && s.pages.isNotEmpty() && vm.core.loadedScore?.info == s.selected) ||
                    s.error != null ||
                    s.importError != null
            }
            val imported = checkNotNull(vm.ui.value.selected)
            try {
                assertEquals(name, null, vm.ui.value.error)
                val score = checkNotNull(vm.core.loadedScore)
                for (hands in pianocoach.score.HandSelection.entries) {
                    score.events(hands).forEach { e ->
                        assertEquals(
                            "$name $hands ${e.measure}/${e.beat}",
                            e.pitches,
                            e.noteIds
                                .map { score.pitches.getValue(it) }
                                .distinct()
                                .sorted(),
                        )
                    }
                }
                assertTrue(name, score.events(pianocoach.score.HandSelection.RIGHT).isNotEmpty())
                waitFor("$name drawn") { pagesDrawn() > 0 && pagesDrawing() == 0 && vm.ui.value.error == null }
                shot("emu-an16-5-${name.removeSuffix(".musicxml")}")
                val svg =
                    vm.ui.value.pages
                        .first()
                        .svg
                File(screenshotDir(), "emu-an16-5-${name.removeSuffix(".musicxml")}.svg").writeText(svg)
                val noteIds = score.events(pianocoach.score.HandSelection.BOTH).flatMap { it.noteIds }.toSet()
                assertTrue("$name: the first page engraves the linked notes", noteIds.any { "id=\"$it\"" in svg })
            } finally {
                onUi { vm.deleteScore(imported) }
                waitFor("$name removed") {
                    vm.ui.value.scores
                        .none { it == imported }
                }
            }
        }
    }

    /**
     * Listen on long pieces never crashes (Windows crashed on Clair de lune): the transport's Listen
     * tapped while the piece loads, Listen the instant it has loaded (then rapid stop/start), and the
     * piece page's Listen as soon as it is enabled. Each keeps playing without an error for 2 s.
     * The tap while loading calls the transport button's own callback (`core::toggleDemo`) on the UI
     * thread in the same step as the loading check, so the load cannot finish in between; a real click
     * on that button then stops it, covering the button's wiring.
     */
    @Test
    fun listenOnLongPiecesDuringAndRightAfterLoading() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val scores = vm.ui.value.scores
        val twinkle = scores.first { it.asset.contains("twinkle") }

        fun loaded(info: io.github.lingshf.pianocoach.score.ScoreInfo?) =
            vm.ui.value.let {
                it.selected == info &&
                    !it.loading &&
                    vm.core.loadedScore?.info == info
            }

        fun reset() {
            onUi { vm.core.practise(twinkle) }
            waitFor("Twinkle loaded", 60_000) { loaded(twinkle) }
        }

        fun playing(
            label: String,
            stopWithTransportClick: Boolean = false,
        ) {
            waitFor("$label playing") { vm.ui.value.let { it.demoPlaying || it.error != null || it.audioError != null } }
            assertEquals("$label error", null, vm.ui.value.error)
            assertEquals("$label audio", null, vm.ui.value.audioError)
            SystemClock.sleep(2_000)
            compose.waitForIdle()
            assertEquals("$label error after 2 s", null, vm.ui.value.error)
            assertEquals("$label audio after 2 s", null, vm.ui.value.audioError)
            assertTrue("$label still playing", vm.ui.value.demoPlaying)
            if (stopWithTransportClick) {
                compose.onNodeWithTag("demo").performClick()
            } else {
                onUi { vm.core.toggleDemo() }
            }
            waitFor("$label stopped") { !vm.ui.value.demoPlaying }
        }
        for (id in listOf("debussy-clair-de-lune", "beethoven-moonlight-3")) {
            val piece = scores.first { it.piece?.id == id }
            reset()
            onUi { vm.core.practise(piece) }
            var loadingAtTap = false
            onUi {
                loadingAtTap = vm.ui.value.loading
                if (loadingAtTap) vm.core.toggleDemo()
            }
            assertTrue("$id is still loading when Listen is tapped", loadingAtTap)
            waitFor("$id loaded", 300_000) { loaded(piece) || vm.ui.value.error != null }
            playing("$id (tapped while loading)", stopWithTransportClick = true)

            reset()
            onUi { vm.core.practise(piece) }
            val end = SystemClock.uptimeMillis() + 300_000
            while (!loaded(piece) && vm.ui.value.error == null) {
                if (SystemClock.uptimeMillis() > end) throw AssertionError("$id did not load")
                SystemClock.sleep(5)
            }
            onUi { vm.core.toggleDemo() }
            waitFor("$id playing right after loading") { vm.ui.value.demoPlaying || vm.ui.value.error != null }
            repeat(6) { onUi { vm.core.toggleDemo() } }
            playing("$id (right after loading)")

            reset()
            onUi { vm.core.openPiece(piece) }
            waitFor("$id piece page Listen", 300_000) {
                loaded(piece) && compose.onAllNodesWithTag("detail-listen").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("detail-listen").performClick()
            playing("$id (piece page)")

            // AN36: the real engraving's pedal marks and dynamics reach the schedule (Clair de lune has no pedal marks).
            val steps = vm.core.demoSteps()
            val pedalled = steps.count { it.pedal.isNotEmpty() }
            if (id == "beethoven-moonlight-3") assertTrue("$id pedal changes: $pedalled", pedalled >= 40) else assertEquals("$id pedal changes", 0, pedalled)
            val velocities = steps.flatMap { it.velocities }.toSet()
            assertTrue("$id velocities $velocities", velocities.size >= 3)
        }
    }

    /**
     * Every note of every library piece links to its engraved note, for each hand choice: this covers
     * cross-staff notes (K545, Moonlight III, Clair de lune, Arabesque 1, Liebestraum 3, the C# minor
     * Nocturne), principal notes after graces and cadenza runs (Apple #67's cases). Each note's pitch
     * and each page's layout are checked against what they replaced in AN35.
     */
    @Test
    fun verovioPitchesStillReadAfterARenderReloadsAnotherFingering() {
        // AN38: whether render reloads depends on when the profile's fingering arrives; force the reload.
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val info =
            vm.ui.value.scores
                .first { it.asset == "twinkle.musicxml" }
        val engine = ScoreEngine(InstrumentationRegistry.getInstrumentation().targetContext)
        runBlocking {
            val score = engine.load(info, FingeringView(FingeringDisplay.KEY_NOTES))
            engine.render(score, 800, 1000, 40, FingeringView(FingeringDisplay.ALL))
            assertEquals(score.pitches, engine.verovioPitches(score.pitches.keys))
        }
    }

    @Test
    fun everyLibraryNoteLinksToItsEngravedNote() {
        waitFor("bundled scores listed") {
            vm.ui.value.scores
                .isNotEmpty()
        }
        val pieces =
            vm.ui.value.scores
                .filterNot { it.imported }
                .mapNotNull { it.piece?.id }
        assertEquals(43, pieces.size)
        val problems = mutableListOf<String>()
        for (id in pieces) {
            val info =
                checkNotNull(
                    vm.ui.value.scores
                        .firstOrNull { it.piece?.id == id },
                ) { "$id is not bundled" }
            val engraved = vm.ui.value.engraving
            onUi { vm.core.practise(info) }
            waitFor("$id loaded and engraved", 180_000) {
                val s = vm.ui.value
                (s.selected == info && !s.loading && vm.core.loadedScore?.info == info && s.engraving > engraved) || s.error != null
            }
            assertEquals(id, null, vm.ui.value.error)
            val score = checkNotNull(vm.core.loadedScore)
            // AN35: every page's streamed layout equals the DOM walk it replaced.
            assertTrue(
                "$id engraved",
                vm.ui.value.pages
                    .isNotEmpty(),
            )
            vm.ui.value.pages.forEachIndexed { i, page ->
                if (page.layout != DomPageLayout.parse(page.svg)) problems += "$id page ${i + 1}: layout differs from the DOM walk"
            }
            // AN35: the pitches read from the MEI are exactly Verovio's per-note lookup.
            val verovio = runBlocking { vm.engine.verovioPitches(score.pitches.keys) }
            val wrong = score.pitches.filter { (note, pitch) -> verovio[note] != pitch }
            if (wrong.isNotEmpty()) {
                problems += "$id: ${wrong.size}/${score.pitches.size} pitches differ, e.g. ${wrong.entries.first()} vs ${verovio[wrong.keys.first()]}"
            }
            for (hands in pianocoach.score.HandSelection.entries) {
                val events = score.events(hands)
                assertTrue("$id $hands has events", events.isNotEmpty())
                val unlinked = events.filter { e -> e.noteIds.mapNotNull { score.pitches[it] }.toSet() != e.pitches.toSet() }
                if (unlinked.isNotEmpty()) {
                    problems +=
                        "$id $hands: ${unlinked.size}/${events.size} events miss notes, first m${unlinked.first().measure} beat ${unlinked.first().beat}"
                }
            }
        }
        assertEquals(emptyList<String>(), problems)
    }
}
