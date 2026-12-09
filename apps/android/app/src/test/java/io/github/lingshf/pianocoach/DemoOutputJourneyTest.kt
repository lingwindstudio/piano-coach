package io.github.lingshf.pianocoach

import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.lingshf.pianocoach.input.ConnectionState
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.input.OutMessage
import io.github.lingshf.pianocoach.input.SourceKind
import io.github.lingshf.pianocoach.playback.DemoSchedule
import io.github.lingshf.pianocoach.practice.EarController
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import java.io.File

/**
 * AN14: the demo plays on the connected piano over MIDI (no local sound), or on this device when
 * no piano is connected; a piano that goes away mid-demo gets its notes released and the demo
 * carries on locally; stop, background and exit release every note (CC123). The fake piano records
 * the MIDI it receives; [SilentSynth] records this device's sound.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34], qualifiers = "w1280dp-h800dp-land-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DemoOutputJourneyTest {
    @get:Rule val compose = createComposeRule()

    private val twinkle = fixtureScore("twinkle")
    private val schedule = DemoSchedule.build(twinkle.timemap, twinkle.mei, twinkle.pitches, HandSelection.BOTH, 1.0, 1, 4)

    private fun rig(
        connected: Boolean,
        piano: FakePiano = FakePiano(),
        others: List<FakePiano> = emptyList(),
    ): FakePianoRig {
        val rig =
            FakePianoRig(
                compose,
                ReadyBackend(twinkle, File(fixturesDir, "verovio/twinkle.page1.svg").readText()),
                piano = piano,
                others = others,
            )
        rig.core.setSection(Section(1, 4))
        rig.settle()
        if (connected) rig.connect()
        return rig
    }

    /** Starts the demo and lets it play its first notes. */
    private fun FakePianoRig.startDemo() {
        compose.onNodeWithTag("demo").performClick()
        settle()
        assertTrue(core.ui.value.demoPlaying)
        scope.advanceTimeBy(1300)
        settle()
    }

    private fun FakePianoRig.finishDemo() {
        scope.advanceUntilIdle()
        settle()
        assertFalse(core.ui.value.demoPlaying)
    }

    private fun List<OutMessage>.ons() = filter { it.type == OutMessage.Type.ON }.map { it.pitch }

    /** Pitches the piano was told to sound and not yet told to release. */
    private fun List<OutMessage>.sounding(): Set<Int> {
        val down = mutableSetOf<Int>()
        forEach {
            when (it.type) {
                OutMessage.Type.ON -> down += it.pitch
                OutMessage.Type.OFF -> down -= it.pitch
                OutMessage.Type.ALL_OFF -> down.clear()
            }
        }
        return down
    }

    @Test
    fun withoutAPianoTheDemoPlaysOnThisDevice() {
        val rig = rig(connected = false)
        rig.startDemo()
        compose.onNodeWithTag("feedback").assertTextContains("Demo playing")
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, rig.synth.played)
        assertEquals(emptyList<OutMessage>(), rig.piano.received.value)
        rig.close()
    }

    @Test
    fun stoppingTheDemoReleasesEveryNoteOnThePiano() {
        val rig = rig(connected = true)
        rig.startDemo()
        compose.onNodeWithTag("feedback").assertTextContains("Demo playing on the piano")
        rig.shot("an14-demo-on-piano")
        val before = rig.piano.received.value
        val down = before.sounding()
        assertTrue("notes are sounding on the piano mid-demo", down.isNotEmpty())

        compose.onNodeWithTag("demo").performClick()
        rig.settle()
        assertFalse(rig.core.ui.value.demoPlaying)
        val after =
            rig.piano.received.value
                .drop(before.size)
        assertEquals(down, after.filter { it.type == OutMessage.Type.OFF }.map { it.pitch }.toSet())
        assertEquals(OutMessage(OutMessage.Type.ALL_OFF), after.last())
        assertEquals(
            emptySet<Int>(),
            rig.piano.received.value
                .sounding(),
        )
        assertEquals("no local sound", emptyList<Int>(), rig.synth.played)

        // Nothing more reaches the piano once stopped.
        val count = rig.piano.received.value.size
        rig.scope.advanceUntilIdle()
        rig.settle()
        assertTrue(
            rig.piano.received.value
                .drop(count)
                .none { it.type == OutMessage.Type.ON },
        )
        rig.close()
    }

    @Test
    fun disconnectingMidDemoReleasesThePianoAndCarriesOnLocally() {
        val rig = rig(connected = true)
        rig.startDemo()
        val onPiano =
            rig.piano.received.value
                .ons()
        assertTrue(onPiano.isNotEmpty())

        rig.midi.disconnect()
        rig.settle()
        val received = rig.piano.received.value
        assertEquals(OutMessage(OutMessage.Type.ALL_OFF), received.last())
        assertEquals(emptySet<Int>(), received.sounding())
        assertTrue(rig.core.ui.value.demoPlaying)
        assertFalse(rig.core.ui.value.demoOnPiano)
        compose.onNodeWithTag("feedback").assertTextContains("Demo playing")
        rig.shot("an14-demo-fell-back-to-device")

        rig.finishDemo()
        assertEquals("the piano hears nothing after it was disconnected", received, rig.piano.received.value)
        // The rest of the demo played on this device, with no note dropped or repeated.
        assertEquals(schedule.flatMap { it.on }, onPiano + rig.synth.played)
        rig.close()
    }

    @Test
    fun unpluggingMidDemoCarriesOnLocally() {
        val rig = rig(connected = true)
        rig.startDemo()
        val onPiano =
            rig.piano.received.value
                .ons()
        val count = rig.piano.received.value.size

        rig.piano.unplug()
        rig.settle()
        assertTrue(rig.core.ui.value.demoPlaying)
        assertFalse(rig.core.ui.value.demoOnPiano)
        rig.finishDemo()
        assertEquals("an unplugged piano hears nothing", count, rig.piano.received.value.size)
        assertEquals(schedule.flatMap { it.on }, onPiano + rig.synth.played)
        rig.close()
    }

    @Test
    fun aPlayItBackPhraseStopsOnThePianoInTheBackgroundAndWaitsForReplay() {
        val rig = rig(connected = true)
        rig.core.startEar()
        rig.settle()
        rig.scope.advanceTimeBy(EarController.LEAD_MS + 100)
        rig.settle()
        val before = rig.piano.received.value
        assertTrue("a phrase note is sounding on the piano", before.sounding().isNotEmpty())

        rig.core.onBackground()
        rig.settle()
        // Released as R7 does it: MidiNoteOut sends Sustain Off then All Notes Off (MidiNoteOutTest).
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .last(),
        )
        assertEquals(
            emptySet<Int>(),
            rig.piano.received.value
                .sounding(),
        )
        val count = rig.piano.received.value.size
        rig.scope.advanceTimeBy(10_000)
        rig.settle()
        assertEquals("nothing plays again by itself", count, rig.piano.received.value.size)
        compose.onNodeWithTag("earStatus").assertTextContains("Tap Replay to hear it")

        compose.onNodeWithTag("earReplay").performClick()
        rig.settle()
        rig.scope.advanceTimeBy(100)
        rig.settle()
        assertTrue(
            rig.piano.received.value
                .drop(count)
                .ons()
                .isNotEmpty(),
        )
        rig.close()
    }

    @Test
    fun goingToTheBackgroundOrExitingReleasesEveryNote() {
        val rig = rig(connected = true)
        rig.startDemo()
        rig.core.onBackground()
        rig.settle()
        assertFalse(rig.core.ui.value.demoPlaying)
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .last(),
        )
        assertEquals(
            emptySet<Int>(),
            rig.piano.received.value
                .sounding(),
        )

        rig.piano.clearReceived()
        rig.startDemo()
        assertTrue(
            rig.piano.received.value
                .sounding()
                .isNotEmpty(),
        )
        rig.core.close()
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .last(),
        )
        assertEquals(
            emptySet<Int>(),
            rig.piano.received.value
                .sounding(),
        )
        assertEquals(emptyList<Int>(), rig.synth.played)
        rig.close()
    }

    @Test
    fun aPianoThatStopsTakingMessagesStopsTheDemoAndSaysSo() {
        val rig = rig(connected = true)
        rig.startDemo()
        rig.piano.sendFault = "port closed"
        rig.scope.advanceTimeBy(1000)
        rig.settle()
        assertFalse("a demo nobody hears is not shown as playing", rig.core.ui.value.demoPlaying)
        compose
            .onNodeWithTag("piano-error")
            .assertTextContains("The demo stopped: a note did not reach the piano (port closed). The next demo plays on this device", substring = true)
        compose.onNodeWithTag("piano-stuck-notes").assertTextContains("Notes may still sound on ${rig.piano.name}", substring = true)
        rig.shot("an14-piano-stopped-taking-midi")
        rig.finishDemo()
        assertEquals("it does not move to this device unasked", emptyList<Int>(), rig.synth.played)

        // Until the piano is reconnected, the next demo plays on this device (D8, R7).
        val heard = rig.piano.received.value.size
        rig.startDemo()
        assertFalse(rig.core.ui.value.demoOnPiano)
        // The cause is the last send that failed (the release after the stop).
        compose.onNodeWithTag("piano-error").assertTextContains("The demo plays on this device: ", substring = true)
        compose.onNodeWithTag("piano-error").assertTextContains("did not reach the piano (port closed)", substring = true)
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, rig.synth.played)
        assertEquals(heard, rig.piano.received.value.size)
        rig.synth.played.clear()

        rig.piano.sendFault = null
        rig.connect()
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        // Reconnecting silences what may still have been sounding.
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .last(),
        )
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.piano.clearReceived()
        rig.startDemo()
        assertTrue(rig.core.ui.value.demoOnPiano)
        assertTrue(
            rig.piano.received.value
                .ons()
                .isNotEmpty(),
        )
        rig.close()
    }

    @Test
    fun aReleaseThatDoesNotReachThePianoIsShown() {
        val rig = rig(connected = true)
        rig.startDemo()
        rig.piano.sendFault = "port closed"
        compose.onNodeWithTag("demo").performClick()
        rig.settle()
        assertFalse(rig.core.ui.value.demoPlaying)
        compose
            .onNodeWithTag(
                "piano-stuck-notes",
            ).assertTextContains("Notes may still sound on ${rig.piano.name}: all notes off did not reach the piano", substring = true)
        assertEquals(emptyList<Int>(), rig.synth.played)
        rig.close()
    }

    @Test
    fun aReleaseThatFailsWhileDisconnectingIsStillShown() {
        val rig = rig(connected = true)
        rig.startDemo()
        val onPiano =
            rig.piano.received.value
                .ons()
        assertTrue(
            rig.piano.received.value
                .sounding()
                .isNotEmpty(),
        )
        rig.piano.sendFault = "port closed"
        rig.midi.disconnect()
        rig.settle()

        // The demo carries on here, and the notes left on the piano are reported.
        assertTrue(rig.core.ui.value.demoPlaying)
        assertFalse(rig.core.ui.value.demoOnPiano)
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        compose.onNodeWithTag("piano-stuck-notes").assertTextContains("Notes may still sound on ${rig.piano.name}", substring = true)
        rig.shot("an14-release-failed-on-disconnect")
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, onPiano + rig.synth.played)
        compose.onNodeWithTag("piano-stuck-notes").assertExists()

        // Reconnected, it is silenced and plays the next demo.
        rig.piano.sendFault = null
        rig.connect()
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .last(),
        )
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.piano.clearReceived()
        rig.startDemo()
        assertTrue(rig.core.ui.value.demoOnPiano)
        assertTrue(
            rig.piano.received.value
                .ons()
                .isNotEmpty(),
        )
        rig.close()
    }

    /** Plays a demo on [which] and disconnects it while its release fails, so notes are left sounding on it. */
    private fun FakePianoRig.leaveNotesSoundingOn(which: FakePiano) {
        connect(which)
        startDemo()
        assertTrue(core.ui.value.demoOnPiano)
        which.sendFault = "port closed"
        midi.disconnect()
        settle()
        finishDemo()
        which.sendFault = null
    }

    @Test
    fun anotherPianoWithTheSameNameDoesNotSilenceOrClearTheWarning() {
        val first = FakePiano(id = "serial-1")
        val twin = FakePiano(id = "serial-2")
        val rig = rig(connected = false, piano = first, others = listOf(twin))
        rig.leaveNotesSoundingOn(first)
        compose.onNodeWithTag("piano-stuck-notes").assertTextContains("Notes may still sound on ${first.name}", substring = true)

        rig.connect(twin)
        assertTrue("the other device is not sent all notes off", twin.received.value.none { it.type == OutMessage.Type.ALL_OFF })
        compose.onNodeWithTag("piano-stuck-notes").assertExists()
        // A healthy demo on the other device does not clear it either.
        rig.startDemo()
        compose.onNodeWithTag("demo").performClick()
        rig.settle()
        compose.onNodeWithTag("piano-stuck-notes").assertExists()

        rig.connect(first)
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            first.received.value
                .last(),
        )
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.close()
    }

    @Test
    fun eachPianoWithNotesLeftSoundingStaysReportedUntilItIsSilenced() {
        val first = FakePiano("Piano A")
        val second = FakePiano("Piano B")
        val rig = rig(connected = false, piano = first, others = listOf(second))
        rig.leaveNotesSoundingOn(first)
        rig.leaveNotesSoundingOn(second)
        val stuck = compose.onNodeWithTag("piano-stuck-notes")
        stuck.assertTextContains("Notes may still sound on Piano A", substring = true)
        stuck.assertTextContains("Notes may still sound on Piano B", substring = true)
        rig.shot("an14-two-pianos-left-sounding")

        rig.connect(second)
        assertEquals(
            OutMessage(OutMessage.Type.ALL_OFF),
            second.received.value
                .last(),
        )
        assertEquals(
            "Notes may still sound on Piano A",
            rig.core.ui.value.pianoStuckNotes!!
                .substringBefore(":"),
        )
        assertFalse(
            rig.core.ui.value.pianoStuckNotes!!
                .contains("Piano B"),
        )

        rig.connect(first)
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.close()
    }

    @Test
    fun aPianoWithoutAnIdentityIsNotAssumedSilencedWhenReconnected() {
        val piano = FakePiano(identified = false)
        val rig = rig(connected = false, piano = piano)
        rig.leaveNotesSoundingOn(piano)
        compose.onNodeWithTag("piano-stuck-notes").assertTextContains("Switch it off and on", substring = true)

        piano.clearReceived()
        rig.connect()
        assertEquals("nothing is sent to a device that may be a different one", emptyList<OutMessage>(), piano.received.value)
        compose.onNodeWithTag("piano-stuck-notes").assertExists()

        compose.onNodeWithTag("piano-stuck-dismiss").performClick()
        rig.settle()
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.close()
    }

    @Test
    fun aFinalReleaseThatFailsAfterTheLastNoteIsShown() {
        val rig = rig(connected = true)
        rig.startDemo()
        // Every scheduled note and release gets through; only the final all notes off fails.
        val notes = schedule.sumOf { it.on.size }
        while (rig.piano.received.value
                .ons()
                .size < notes ||
            rig.piano.received.value
                .sounding()
                .isNotEmpty()
        ) {
            assertTrue("the demo is still playing", rig.core.ui.value.demoPlaying)
            rig.scope.advanceTimeBy(50)
            rig.settle()
        }
        assertTrue("still in the tail after the last note", rig.core.ui.value.demoPlaying)
        assertEquals(
            emptySet<Int>(),
            rig.piano.received.value
                .sounding(),
        )
        rig.piano.sendFault = "port closed"
        rig.finishDemo()

        compose
            .onNodeWithTag("piano-error")
            .assertTextContains("The demo on ${rig.piano.name} ended with an error: all notes off did not reach the piano (port closed)", substring = true)
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        rig.shot("an14-final-release-failed")
        rig.close()
    }

    @Test
    fun aHealthyDisconnectLeavesNoWarning() {
        val rig = rig(connected = true)
        rig.startDemo()
        rig.midi.disconnect()
        rig.settle()
        compose.onNodeWithTag("piano-stuck-notes").assertDoesNotExist()
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        rig.close()
    }

    @Test
    fun eachDemoChecksThePianoFirstAndPlaysHereWhenTheCheckDoesNotReachIt() {
        val rig = rig(connected = true)
        rig.piano.clearReceived()
        rig.startDemo()
        assertTrue(rig.core.ui.value.demoOnPiano)
        assertEquals(
            "the demo starts with All Notes Off as its check",
            OutMessage(OutMessage.Type.ALL_OFF),
            rig.piano.received.value
                .first(),
        )
        rig.finishDemo()
        rig.synth.played.clear()

        // The piano looks connected, but its MIDI in refuses the check: the demo plays here with the cause.
        rig.piano.sendFault = "port refused"
        val heard = rig.piano.received.value.size
        rig.startDemo()
        assertFalse(rig.core.ui.value.demoOnPiano)
        compose
            .onNodeWithTag("piano-error")
            .assertTextContains("The demo plays on this device: all notes off did not reach the piano (port refused)", substring = true)
        rig.shot("an19-demo-check-refused")
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, rig.synth.played)
        assertEquals("nothing reached the piano", heard, rig.piano.received.value.size)
        rig.close()
    }

    @Test
    fun aPianoWhoseMidiInIsBusyKeepsItsKeysAndPlaysTheDemoHere() = midiInUnavailable(FakePiano.MidiIn.BUSY)

    @Test
    fun aPianoWhoseMidiInFailsToOpenKeepsItsKeysAndPlaysTheDemoHere() = midiInUnavailable(FakePiano.MidiIn.BROKEN)

    private fun midiInUnavailable(midiIn: FakePiano.MidiIn) {
        val rig = rig(connected = false)
        rig.piano.midiIn = midiIn
        rig.playsHereWith("its MIDI in", "an14-piano-midi-in-${midiIn.name.lowercase()}")
    }

    /**
     * Connects [FakePianoRig.piano], whose MIDI in is not usable: its keys still play the practice,
     * and the demo plays on this device with a notice that keeps [cause] (D8, R7).
     */
    private fun FakePianoRig.playsHereWith(
        cause: String,
        shot: String,
    ) {
        val rig = this
        rig.connect()
        assertEquals(ConnectionState.Connected(rig.piano.name), rig.midi.state.value)
        compose.onNodeWithTag("piano-error").assertTextContains("The demo plays on this device: $cause", substring = true)

        // Its keys still play the practice.
        val seq = rig.view.feedbackSeq
        rig.send(
            FakeStep(
                1000,
                FakeStep.Type.ON,
                rig.view.current.pitches
                    .first(),
                80,
            ),
        )
        rig.settle()
        assertTrue(rig.view.feedbackSeq > seq)

        rig.startDemo()
        assertFalse(rig.core.ui.value.demoOnPiano)
        compose.onNodeWithTag("piano-error").assertTextContains("The demo plays on this device: $cause", substring = true)
        rig.shot(shot)
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, rig.synth.played)
        assertEquals(
            emptyList<Int>(),
            rig.piano.received.value
                .ons(),
        )
        rig.close()
    }

    private fun bluetoothPiano(check: FakePiano.BleCheck) = FakePiano("Fake FP-10", SourceKind.BLUETOOTH).apply { bleCheck = check }

    @Test
    fun anUnpairedBluetoothPianoIsPairedAndThenPlaysTheDemo() {
        val piano = bluetoothPiano(FakePiano.BleCheck.PAIRED_ONLY)
        val rig = rig(connected = true, piano = piano)
        assertEquals(1, piano.pairingRequests)
        assertTrue(piano.paired)
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        rig.startDemo()
        assertTrue(rig.core.ui.value.demoOnPiano)
        assertTrue(
            piano.received.value
                .ons()
                .isNotEmpty(),
        )
        assertEquals(emptyList<Int>(), rig.synth.played)

        // Already paired: it is not asked again.
        rig.finishDemo()
        rig.connect()
        assertEquals(1, piano.pairingRequests)
        rig.close()
    }

    @Test
    fun aBluetoothPianoThatOnlyTakesMidiWhenPairedAndRefusesPairingPlaysTheDemoHere() {
        val piano = bluetoothPiano(FakePiano.BleCheck.PAIRED_ONLY).apply { acceptsPairing = false }
        rig(connected = false, piano = piano)
            .playsHereWith("it only takes MIDI from a paired device and pairing did not succeed", "an19-ble-refused-plays-here")
    }

    @Test
    fun aBluetoothPianoThatDoesNotAnswerTheCheckPlaysTheDemoHere() =
        rig(connected = false, piano = bluetoothPiano(FakePiano.BleCheck.NO_ANSWER))
            .playsHereWith("it did not answer a test MIDI write", "an19-ble-no-answer")

    @Test
    fun aBluetoothPianoThatTakesNoAcknowledgedWritesStillPlaysTheDemo() {
        val piano = bluetoothPiano(FakePiano.BleCheck.ACK_NOT_SUPPORTED)
        val rig = rig(connected = true, piano = piano)
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        rig.startDemo()
        assertTrue(rig.core.ui.value.demoOnPiano)
        assertTrue(
            piano.received.value
                .ons()
                .isNotEmpty(),
        )
        rig.close()
    }

    @Test
    fun aKeyboardWithoutMidiInPlaysTheDemoOnThisDevice() {
        val rig = rig(connected = false)
        rig.piano.midiIn = FakePiano.MidiIn.ABSENT
        rig.connect()
        compose.onNodeWithTag("piano-error").assertDoesNotExist()
        rig.startDemo()
        assertFalse(rig.core.ui.value.demoOnPiano)
        rig.finishDemo()
        assertEquals(schedule.flatMap { it.on }, rig.synth.played)
        rig.close()
    }
}
