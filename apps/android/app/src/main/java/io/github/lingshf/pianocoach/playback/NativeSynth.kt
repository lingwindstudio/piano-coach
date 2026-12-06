package io.github.lingshf.pianocoach.playback

/** Oboe synth in libpianocoach_audio.so. Safe to call from any thread. */
object NativeSynth : Synth {
    private val loadError: String? =
        runCatching { System.loadLibrary("pianocoach_audio") }
            .exceptionOrNull()
            ?.let { "Sound is unavailable: the audio library could not be loaded (${it.message})" }
    private val loaded get() = loadError == null

    override fun start(): String? =
        loadError ?: if (nativeStart()) null else "Sound is unavailable: the audio output could not be opened"

    override fun stop() {
        if (loaded) nativeStop()
    }

    override fun noteOn(
        pitch: Int,
        velocity: Int,
    ) {
        if (loaded) nativeNote(pitch, velocity.coerceIn(1, 127))
    }

    override fun noteOff(pitch: Int) {
        if (loaded) nativeNote(pitch, 0)
    }

    override fun sustain(down: Boolean) {
        if (loaded) nativeNote(if (down) 1 else 0, PEDAL)
    }

    override fun allNotesOff() {
        if (loaded) nativeNote(0, -1)
    }

    /** The velocity that marks a pedal command; its pitch is 1 for down, 0 for up. */
    private const val PEDAL = -2

    @JvmStatic private external fun nativeStart(): Boolean

    @JvmStatic private external fun nativeStop()

    @JvmStatic private external fun nativeNote(
        pitch: Int,
        velocity: Int,
    )
}
