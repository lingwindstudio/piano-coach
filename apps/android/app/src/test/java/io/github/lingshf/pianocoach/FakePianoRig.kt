package io.github.lingshf.pianocoach

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import io.github.lingshf.pianocoach.history.HistoryStore
import io.github.lingshf.pianocoach.history.MemoryHistoryStore
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.FakeStep
import io.github.lingshf.pianocoach.input.MidiInput
import io.github.lingshf.pianocoach.playback.Synth
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.LoadedScore
import io.github.lingshf.pianocoach.score.ScoreBackend
import io.github.lingshf.pianocoach.score.ScoreInfo
import io.github.lingshf.pianocoach.score.ScorePage
import io.github.lingshf.pianocoach.ui.AppCore
import io.github.lingshf.pianocoach.ui.PianoCoachScreen
import io.github.lingshf.pianocoach.ui.Screen
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import pianocoach.score.ExpectedEvent
import pianocoach.score.ExpectedEventBuilder
import pianocoach.score.HandSelection
import java.io.File
import java.io.InputStream

val fixturesDir = File(System.getProperty("fixtures.dir") ?: "../../../fixtures")

/** Screenshots of the fake-piano journeys; CI uploads this folder as evidence. */
val screenshotDir = File("build/outputs/fake-piano-screenshots")

fun fixtureScore(name: String) =
    LoadedScore(
        ScoreInfo("$name.musicxml", name),
        ExpectedEventBuilder.parseTimemap(File(fixturesDir, "verovio/$name.timemap.json").readText()),
        ExpectedEventBuilder.parseMei(File(fixturesDir, "verovio/$name.mei").readText()),
        ExpectedEventBuilder.parsePitchMap(File(fixturesDir, "verovio/$name.pitches.json").readText()),
    )

/** A score that is just the expected events of a practice fixture (no engraving, no demo). */
class EventsScore(info: ScoreInfo, private val fixed: List<ExpectedEvent>, base: LoadedScore) :
    LoadedScore(info, base.timemap, base.mei, base.pitches) {
    override fun events(hands: HandSelection) = fixed

    override val measures: IntRange get() = fixed.minOf { it.measure }..fixed.maxOf { it.measure }
}

/** Loads at once; [svg] is the one page every layout returns. */
class ReadyBackend(private val score: LoadedScore, private val svg: String? = null) : ScoreBackend {
    override suspend fun listScores() = listOf(score.info)

    override suspend fun load(info: ScoreInfo) = score

    override suspend fun importScore(displayName: () -> String, open: () -> InputStream): ScoreInfo = error("not in this test")

    override suspend fun deleteScore(info: ScoreInfo) = error("not in this test")

    override suspend fun render(score: LoadedScore, widthDp: Int, heightDp: Int, scale: Int) = svg?.let { ScorePage.of(listOf(it)) } ?: emptyList()

    override suspend fun engraveMei(mei: String, scale: Int): String? = "<svg/>"
}

/** Stands in for the Oboe synth (this device's sound) and records what it was asked to play. */
class SilentSynth : Synth {
    /** Note-ons, in order. */
    val played = mutableListOf<Int>()
    var allOffs = 0

    override fun start(): String? = null

    override fun stop() {}

    override fun noteOn(pitch: Int, velocity: Int) {
        played += pitch
    }

    override fun noteOff(pitch: Int) {}

    /** Pedal changes, in order (true for down). */
    val pedal = mutableListOf<Boolean>()

    override fun sustain(down: Boolean) {
        pedal += down
    }

    override fun allNotesOff() {
        allOffs++
    }
}

/**
 * The real screen, AppCore, PracticeController and MidiInput (with its lifecycle, decoder and
 * gate) driven by a [FakePiano]; only Verovio and audio are replaced. Times are virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FakePianoRig(
    val compose: ComposeContentTestRule,
    backend: ScoreBackend,
    historyStore: HistoryStore = MemoryHistoryStore(),
    val piano: FakePiano = FakePiano(),
    /** More simulated devices listed next to [piano]. */
    others: List<FakePiano> = emptyList(),
    /** The screen the journey starts on: practice unless it is about navigation. */
    screen: Screen = Screen.PRACTICE,
) {
    val scope = TestScope(StandardTestDispatcher())
    var now = 0L
    val midi = MidiInput(ApplicationProvider.getApplicationContext(), listOf(piano) + others)
    private var rootView: View? = null
    val synth = SilentSynth()
    val core =
        AppCore(
            scope,
            backend,
            synth,
            midi.keys,
            PracticeController { now },
            clockMs = { now },
            historyStore = historyStore,
            pianoOut = midi.pianoOut,
        )

    init {
        core.navigate(screen)
        compose.setContent {
            rootView = LocalView.current
            PianoCoachScreen(core, midi, piano, onImport = {}, onScan = {})
        }
        settle()
    }

    val view get() = core.practice.view.value!!

    fun settle() {
        repeat(3) {
            scope.runCurrent()
            compose.waitForIdle()
        }
    }

    /** Picks [which] in the device list, as a user would; a piano sheet opened for it is closed again. */
    fun connect(which: FakePiano = piano) {
        val opened = openPiano()
        compose.onNodeWithTag("device-list").performScrollTo()
        compose.onNodeWithTag("use-fake:${which.id}").performScrollTo().performClick()
        settle()
        if (opened) closeSheet()
    }

    private fun exists(tag: String) = compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()

    /** On the practice screen, opens ⋯ › Piano (the input and fake piano sheet); true when it was not open. */
    fun openPiano(): Boolean {
        if (exists("device-list") || !exists("practiceMenu")) return false
        menu("practicePiano")
        return true
    }

    /** Picks [item] from the practice screen's ⋯ menu. */
    fun menu(item: String) {
        compose.onNodeWithTag("practiceMenu").performClick()
        settle()
        compose.onNodeWithTag(item).performClick()
        settle()
    }

    /** Closes the open practice sheet with Done. */
    fun closeSheet() {
        compose.onNodeWithTag("sheetDone").performScrollTo().performClick()
        settle()
    }

    fun send(step: FakeStep) {
        now = step.atMs
        when (step.type) {
            FakeStep.Type.ON -> check(piano.noteOn(step.pitch, step.velocity, step.atMs)) { "the fake piano is not connected" }
            FakeStep.Type.OFF -> check(piano.noteOff(step.pitch, step.atMs))
            FakeStep.Type.PAUSE -> compose.onNodeWithTag("pause").assertContentDescriptionEquals("Pause").performClick()
            FakeStep.Type.RESUME -> compose.onNodeWithTag("pause").assertContentDescriptionEquals("Resume").performClick()
        }
        // MIDI input reaches AppCore through the main looper: deliver it before time moves on.
        ShadowLooper.idleMainLooper()
        scope.runCurrent()
    }

    /** Draws the screen (and open dialogs, oldest first, each over a scrim) with Robolectric's native graphics. */
    fun shot(name: String) {
        compose.waitForIdle()
        // Pages are drawn off the main thread: wait for the current pictures.
        val end = System.currentTimeMillis() + 10_000

        fun drawing() =
            io.github.lingshf.pianocoach.ui.PageRenderer.pending
                .get() > 0 ||
                compose
                    .onAllNodes(
                        androidx.compose.ui.test
                            .hasStateDescription(io.github.lingshf.pianocoach.ui.PAGE_DRAWING),
                    ).fetchSemanticsNodes()
                    .isNotEmpty()
        while (drawing() && System.currentTimeMillis() < end) {
            Thread.sleep(10)
            ShadowLooper.idleMainLooper()
        }
        compose.waitForIdle()
        val root = rootView!!.rootView
        val bitmap = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        root.draw(canvas)
        ShadowDialog.getShownDialogs().filter { it.isShowing }.mapNotNull { it.window?.decorView }.forEach { dialog ->
            canvas.drawColor(0x99000000.toInt())
            canvas.save()
            canvas.translate((root.width - dialog.width) / 2f, (root.height - dialog.height) / 2f)
            dialog.draw(canvas)
            canvas.restore()
        }
        screenshotDir.mkdirs()
        File(screenshotDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun close() {
        core.close()
        midi.close()
        scope.cancel()
    }
}
