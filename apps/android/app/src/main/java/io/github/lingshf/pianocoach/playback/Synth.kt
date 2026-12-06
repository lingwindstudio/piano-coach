package io.github.lingshf.pianocoach.playback

/** The sound output used by the demo and the on-screen keyboard. */
interface Synth {
    /** Starts audio if needed. Returns null when it is playing, or why it cannot. */
    fun start(): String?

    fun stop()

    fun noteOn(
        pitch: Int,
        velocity: Int,
    )

    fun noteOff(pitch: Int)

    /** The sustain pedal (CC64): while it is down, released notes keep sounding until it comes up. */
    fun sustain(down: Boolean)

    /** Releases every note and the pedal. */
    fun allNotesOff()
}
