package io.github.lingshf.pianocoach.playback

import android.content.res.AssetManager
import android.util.Log

/**
 * The bundled piano sound (AN37): Salamander Grand Piano V3 (Alexander Holm, CC BY 3.0) trimmed to
 * `assets/piano/NNN_L.ogg`, MIDI root NNN (A0, C1, D#1 … C8, every third key) and velocity layer L (0–3). [NativeSynth]
 * decodes them all and switches over at once; until then, and if any fails, it keeps its additive tone.
 */
object PianoSamples {
    @Volatile var loaded = false
        private set

    /** Loads the samples; null on success, else why the simple tone stays. Blocking: call off the main thread. */
    @Synchronized
    fun load(assets: AssetManager): String? {
        if (loaded) return null
        val error = NativeSynth.loadSamples(assets)
        if (error == null) {
            loaded = true
            return null
        }
        return "Piano samples unavailable, using the simple tone: $error".also { Log.w("PianoSamples", it) }
    }
}
