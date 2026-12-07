package io.github.lingshf.pianocoach.ui

import android.app.Application
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.lingshf.pianocoach.history.FileHistoryStore
import io.github.lingshf.pianocoach.input.FakePiano
import io.github.lingshf.pianocoach.input.MidiInput
import io.github.lingshf.pianocoach.input.MidiSource
import io.github.lingshf.pianocoach.playback.NativeSynth
import io.github.lingshf.pianocoach.playback.PianoSamples
import io.github.lingshf.pianocoach.practice.PracticeController
import io.github.lingshf.pianocoach.score.FileFingeringStore
import io.github.lingshf.pianocoach.score.ScoreEngine
import io.github.lingshf.pianocoach.score.ScoreInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import pianocoach.practice.Section
import pianocoach.score.HandSelection
import java.io.File
import java.util.concurrent.Executors

/** Binds [AppCore] to the Android adapters: Verovio, the Oboe synth and the MIDI input and output. */
class AppViewModel(app: Application) : AndroidViewModel(app) {
    /** The simulated piano, only in debuggable builds; release builds keep just the real devices. */
    val fakePiano = if (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) FakePiano() else null
    val midi = MidiInput(app, listOfNotNull(fakePiano))
    internal val engine = ScoreEngine(app)

    /**
     * The demo keeps time on its own audio-priority thread (AN38): on the shared default dispatcher,
     * page renders and draws could take every worker and hold a note back by most of a second.
     */
    private val demoThread =
        Executors
            .newSingleThreadExecutor { r ->
                Thread({
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
                    r.run()
                }, "demo")
            }.asCoroutineDispatcher()
    val core =
        AppCore(
            viewModelScope,
            engine,
            NativeSynth,
            midi.keys,
            historyStore = FileHistoryStore(File(app.filesDir, "history.json")),
            pianoOut = midi.pianoOut,
            demoContext = demoThread,
            fingeringStore = FileFingeringStore(app.filesDir),
        )
    val practice: PracticeController get() = core.practice
    val ui: StateFlow<AppUiState> get() = core.ui

    init {
        // The sampled piano (AN37) replaces the simple tone once decoded; a failure keeps the tone.
        viewModelScope.launch(Dispatchers.IO) { PianoSamples.load(app.assets) }
    }

    fun selectScore(info: ScoreInfo) = core.selectScore(info)

    /** A document the user picked with the system file picker (AN9); it is copied into app storage. */
    fun importScore(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        // Both run on the IO dispatcher: a provider's metadata query can block like its stream.
        val name = {
            runCatching {
                resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: uri.lastPathSegment ?: "Score"
        }
        core.importScore(name) { resolver.openInputStream(uri) ?: error("The file could not be opened") }
    }

    /**
     * A lingshf/scores checkout the user picked (docs/ux.md): its private pieces are read in place,
     * so the app keeps read access across restarts and gives up any folder it had before.
     */
    fun setPrivateFolder(uri: Uri) {
        val resolver = getApplication<Application>().contentResolver
        runCatching { resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        releaseFolders(keep = uri)
        core.setPrivateFolder(uri.toString())
    }

    fun removePrivateFolder() {
        releaseFolders(keep = null)
        core.setPrivateFolder(null)
    }

    // Only the private folder takes a persisted grant: imports copy the file once.
    private fun releaseFolders(keep: Uri?) {
        val resolver = getApplication<Application>().contentResolver
        resolver.persistedUriPermissions.filter { it.uri != keep }.forEach {
            runCatching { resolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    fun deleteScore(info: ScoreInfo) = core.deleteScore(info)

    fun dismissImportError() = core.dismissImportError()

    fun setViewport(
        widthDp: Int,
        heightDp: Int,
        scale: Int,
    ) = core.setViewport(widthDp, heightDp, scale)

    fun setHands(hands: HandSelection) = core.setHands(hands)

    fun setSection(section: Section?) = core.setSection(section)

    fun setGoal(goal: Int) = core.setGoal(goal)

    fun restartPractice() = core.restartPractice()

    fun togglePause() = core.togglePause()

    fun showReport() = core.showReport()

    fun dismissReport() = core.dismissReport()

    fun onScreenKey(
        pitch: Int,
        down: Boolean,
    ) = core.onScreenKey(pitch, down)

    fun setDemoTempo(factor: Double) = core.setDemoTempo(factor)

    fun toggleDemo() = core.toggleDemo()

    fun connect(source: MidiSource) = midi.connect(source)

    fun disconnect() = midi.disconnect()

    fun scanBluetooth(): Boolean = midi.startBluetoothScan()

    /** The user declined the Bluetooth permissions needed to scan. */
    fun bluetoothDenied() {
        midi.scanFailed("Bluetooth permission was denied, so Bluetooth MIDI devices cannot be found")
    }

    override fun onCleared() {
        core.close()
        midi.close()
        demoThread.close()
    }
}
