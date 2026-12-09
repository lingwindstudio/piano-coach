package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.FakePianoScripts
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.input.MidiInput
import io.github.lingshf.pianocoach.input.OutMessage
import io.github.lingshf.pianocoach.playback.DemoSchedule
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pianocoach.input.KeyEvent
import pianocoach.practice.NoteResult
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import java.io.File

/** User journeys on the real screen with the fake piano instead of an FP-10. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FakePianoJourneyTest {
    @get:Rule val compose = createComposeRule()

    private val twinkle = fixtureScore("twinkle")

    private fun twinkleRig() = FakePianoRig(compose, ReadyBackend(twinkle, File(fixturesDir, "verovio/twinkle.page1.svg").readText()))

    /** AN15: a page the screen could not follow on is an engraving error, not a silently still score. */
    @Test
    fun aPageThatCannotBeFollowedIsShownAsAnError() {
        val rig = FakePianoRig(compose, ReadyBackend(twinkle, "<svg/>"))
        rig.settle()
        compose.onNodeWithText("Could not lay out page 1 of the score: the page has no size (viewBox)").assertIsDisplayed()
    }

    @Test
    fun aPageThatFollowsButCannotBeDrawnIsShownAsAnError() {
        // The layout is valid, but AndroidSVG rejects the page: it must not stay silently blank.
        val page = File(fixturesDir, "verovio/twinkle.page1.svg").readText()
        val end = page.lastIndexOf("</svg>")
        val bad = page.substring(0, end) + "<rect x=\"not-a-length\" y=\"0\" width=\"1\" height=\"1\"/>" + page.substring(end)
        val rig = FakePianoRig(compose, ReadyBackend(twinkle, bad))
        rig.settle()
        rig.shot("an15-page-not-drawable")
        assertTrue(
            rig.core.ui.value.pages
                .single()
                .layout.systems
                .isNotEmpty(),
        )
        compose.onNodeWithText("Could not draw page 1 of the score: the page is not drawable SVG", substring = true).assertIsDisplayed()

        // Picking the same score again re-engraves the same bytes: the page is drawn again and fails again.
        val before =
            rig.core.ui.value.pages
                .single()
        rig.core.selectScore(twinkle.info)
        rig.settle()
        rig.shot("an15-page-not-drawable-reselected")
        assertTrue(
            "a new engraving was published",
            rig.core.ui.value.pages
                .single() !== before,
        )
        compose.onNodeWithText("Could not draw page 1 of the score: the page is not drawable SVG", substring = true).assertIsDisplayed()
    }

    @Test
    fun chordsAWrongNoteAGoalAndTheDemoSentToThePiano() {
        val rig = twinkleRig()
        rig.core.setSection(Section(1, 4))
        rig.core.setGoal(1)
        rig.settle()
        rig.openPiano()
        compose.onNodeWithTag("device-list").performScrollTo()
        compose.onNodeWithText(rig.piano.name).assertIsDisplayed()
        rig.connect()
        compose.onNodeWithTag("inputStatus").assertTextEquals("Connected: ${rig.piano.name}")
        rig.closeSheet()

        val events = rig.core.sectionEvents()
        assertEquals(listOf(48, 55, 60), events[0].pitches)
        val first = FakePianoScripts.perform(events, wrongBefore = setOf(2))
        val second = FakePianoScripts.perform(events, startMs = first.last().atMs + 1000)

        // Two of the three chord tones: the keyboard shows them matched and the cursor waits.
        first.take(2).forEach(rig::send)
        rig.settle()
        assertEquals(NoteResult.MATCH, rig.view.lastResult)
        assertEquals(setOf(48, 55), rig.view.matchedPitches)
        rig.shot("journey-1-chord-half-played")

        val wrongAt = first.indexOfFirst { it.type == FakeStep.Type.ON && it.pitch == events[2].pitches.max() + 1 }
        first.subList(2, wrongAt + 1).forEach(rig::send)
        rig.settle()
        assertEquals(NoteResult.WRONG, rig.view.lastResult)
        compose.onNodeWithTag("feedback").assertTextContains("Wrong note", substring = true)
        rig.shot("journey-2-wrong-note")

        first.drop(wrongAt + 1).forEach(rig::send)
        second.forEach(rig::send)
        rig.settle()
        assertTrue(rig.view.goalReached)
        val report = rig.core.ui.value.report!!
        assertEquals(listOf(1 to false, 0 to true), report.passes.map { it.wrongNotes to it.clean })
        compose.onNodeWithText("Goal reached").assertIsDisplayed()
        rig.shot("journey-3-goal-report")

        // Demo-out (AN14): the demo plays on the connected piano with no local sound, and no key is graded.
        compose.onNodeWithTag("reportClose").performClick()
        rig.settle()
        rig.piano.clearReceived()
        compose.onNodeWithTag("demo").performClick()
        rig.settle()
        assertTrue(rig.core.ui.value.demoPlaying)
        rig.scope.advanceTimeBy(1300)
        rig.settle()
        assertTrue(
            rig.core.ui.value.demoHighlight
                .isNotEmpty(),
        )
        rig.shot("journey-4-demo-playing")
        val seq = rig.view.feedbackSeq
        assertTrue(rig.piano.noteOn(60, 80, 99_000))
        rig.scope.advanceUntilIdle()
        rig.settle()
        assertFalse(rig.core.ui.value.demoPlaying)
        assertEquals("the piano is not graded during the demo", seq, rig.view.feedbackSeq)
        val schedule = DemoSchedule.build(twinkle.timemap, twinkle.mei, twinkle.pitches, HandSelection.BOTH, 1.0, 1, 4)
        val received = rig.piano.received.value
        assertEquals(schedule.flatMap { it.on }, received.filter { it.type == OutMessage.Type.ON }.map { it.pitch })
        assertEquals(schedule.flatMap { it.off }, received.filter { it.type == OutMessage.Type.OFF }.map { it.pitch })
        assertEquals(OutMessage(OutMessage.Type.ALL_OFF), received.last())
        assertEquals("no local sound while a piano plays the demo", emptyList<Int>(), rig.synth.played)
        rig.close()
    }

    @Test
    fun unplugShowsLostDropsLateNotesAndReconnectsOnlyWhenPicked() {
        val rig = twinkleRig()
        rig.connect()
        val p0 = rig.view.current.pitches
        p0.forEach { rig.send(FakeStep(1000, FakeStep.Type.ON, it, 80)) }
        rig.settle()
        assertEquals(1, rig.view.cursor)
        val next = rig.view.current.pitches

        rig.piano.unplug()
        rig.settle()
        // Practice pauses and a banner offers Reconnect (docs/ux.md); the piano sheet shows why.
        assertTrue(rig.view.paused)
        compose.onNodeWithTag("pianoBanner").assertTextContains("was disconnected", substring = true)
        rig.openPiano()
        compose.onNodeWithTag("inputStatus").assertTextContains("was disconnected", substring = true)
        compose.onNodeWithTag("use-fake:${rig.piano.name}").assertDoesNotExist()
        compose.onNodeWithTag("fakePianoStatus").assertTextEquals("Unplugged")
        // Bytes still in flight from the lost connection are never graded (R2.3).
        next.forEach { rig.piano.links[0].noteOn(it, 80, 2000) }
        rig.settle()
        assertEquals(1, rig.view.cursor)
        rig.shot("journey-5-unplugged")

        compose.onNodeWithTag("fakePianoPlug").performScrollTo().performClick()
        rig.settle()
        assertTrue("never reopened on its own (D5)", rig.midi.state.value is ConnectionState.Lost)
        assertFalse(rig.piano.noteOn(next[0], 80, 2100))
        rig.connect()
        compose.onNodeWithTag("inputStatus").assertTextEquals("Connected: ${rig.piano.name}")
        assertFalse("practice carries on with the piano back", rig.view.paused)
        compose.onNodeWithTag("pianoBanner").assertDoesNotExist()
        next.forEach { rig.piano.links[0].noteOn(it, 80, 2200) }
        rig.settle()
        assertEquals("the old connection stays closed", 1, rig.view.cursor)
        next.forEach { rig.send(FakeStep(2300, FakeStep.Type.ON, it, 80)) }
        rig.settle()
        assertEquals(2, rig.view.cursor)
        rig.close()
    }

    /** Lets the panel's performance (it runs in the app's scope) play for [ms] while the screen keeps up. */
    private fun FakePianoRig.runFor(ms: Long) {
        repeat((ms / 50).toInt()) {
            scope.advanceTimeBy(50)
            compose.mainClock.advanceTimeBy(50)
            settle()
        }
    }

    private fun FakePianoRig.until(condition: () -> Boolean) {
        repeat(200) {
            if (condition()) return
            runFor(50)
        }
        throw AssertionError("condition not reached in 10 s: cursor ${view.cursor}, last ${view.lastResult}, seq ${view.feedbackSeq}")
    }

    @Test
    fun aPanelPerformanceEndsWithItsConnectionAndNeverReachesTheNextOne() {
        val rig = twinkleRig()
        rig.connect()
        rig.openPiano()
        val play = compose.onNodeWithTag("fakePianoPlay")

        // Disconnect while a performance is running, then pick the piano again.
        play.performScrollTo().performClick()
        rig.until { rig.view.cursor >= 2 }
        rig.midi.disconnect()
        rig.settle()
        rig.connect()
        compose.onNodeWithTag("inputStatus").assertTextEquals("Connected: ${rig.piano.name}")
        var seq = rig.view.feedbackSeq
        rig.runFor(1500)
        assertEquals("the old performance does not play into the new connection", seq, rig.view.feedbackSeq)

        // A new performance plays on the new connection.
        play.performScrollTo().performClick()
        rig.until { rig.view.feedbackSeq > seq }

        // Unplug while it runs, plug in and pick it again: the old script stays stopped.
        compose.onNodeWithTag("fakePianoPlug").performScrollTo().performClick()
        rig.settle()
        compose.onNodeWithTag("fakePianoPlug").performScrollTo().performClick()
        rig.settle()
        rig.connect()
        compose.onNodeWithTag("inputStatus").assertTextEquals("Connected: ${rig.piano.name}")
        seq = rig.view.feedbackSeq
        rig.runFor(1500)
        assertEquals("the unplugged performance does not resume", seq, rig.view.feedbackSeq)
        assertEquals(3, rig.piano.links.size)
        rig.close()
    }

    @Test
    fun theFixtureMenuPlaysPracticeFixtureMidiOnly() {
        val rig = twinkleRig()
        rig.connect()
        rig.openPiano()
        compose.onNodeWithTag("fakePianoFixtures").performScrollTo().performClick()
        rig.settle()
        compose.onNodeWithTag("fixture:tempo/basic-grades").assertDoesNotExist()
        val seq = rig.view.feedbackSeq
        compose.onNodeWithTag("fixture:practice/chord-and-wrong-notes").performClick()
        rig.until { rig.view.feedbackSeq > seq }
        rig.close()
    }

    /** fixtures/input/connection-switch.json with two simulated pianos through the real adapter. */
    @Test
    fun connectionSwitchFixtureThroughTheRealAdapter() {
        val fx = Json.parseToJsonElement(File(fixturesDir, "input/connection-switch.json").readText()).jsonObject
        val pianos = listOf("FP-10 Bluetooth", "FP-10 USB").associateWith { FakePiano(it) }
        val midi = MidiInput(ApplicationProvider.getApplicationContext(), pianos.values.toList())
        val scope = TestScope(StandardTestDispatcher())
        val got = mutableListOf<Int>()
        scope.launch { midi.keys.collect { if (it is KeyEvent.Played) got += it.pitch } }
        scope.runCurrent()
        val links = mutableListOf<FakePiano.Link>()
        var current: FakePiano? = null
        fx["steps"]!!.jsonArray.forEachIndexed { i, raw ->
            val s = raw.jsonObject
            when (s["op"]!!.jsonPrimitive.content) {
                "connect" -> {
                    val p = pianos.getValue(s["device"]!!.jsonPrimitive.content)
                    if (!p.plugged.value) p.plugIn()
                    midi.connect(midi.sources.value.single { it.name == p.name })
                    assertEquals(ConnectionState.Connected(p.name), midi.state.value)
                    links += p.links.last()
                    current = p
                }
                "disconnect" -> midi.disconnect()
                "lost" -> {
                    current!!.unplug()
                    assertEquals(ConnectionState.Lost(current!!.name), midi.state.value)
                }
                "note" -> {
                    val pitch = s["pitch"]!!.jsonPrimitive.int
                    links[s["connection"]!!.jsonPrimitive.int - 1].noteOn(pitch, 80, 1000L + i)
                    scope.runCurrent()
                    assertEquals("step $i", s["delivered"]!!.jsonPrimitive.boolean, pitch in got)
                }
            }
        }
        midi.close()
        scope.cancel()
    }
}
