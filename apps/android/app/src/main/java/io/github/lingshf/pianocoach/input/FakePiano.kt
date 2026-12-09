package io.github.lingshf.pianocoach.input

import android.media.midi.MidiReceiver
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import pianocoach.input.BleMidiOutCheck
import pianocoach.score.ExpectedEvent

/** One scripted action of a [FakePiano] performance; [atMs] is the script time. */
data class FakeStep(val atMs: Long, val type: Type, val pitch: Int = 0, val velocity: Int = 0) {
    enum class Type { ON, OFF, PAUSE, RESUME }
}

/** A MIDI message the app sent to the piano (the demo, AN14), recorded by [FakePiano]; CC123 is [Type.ALL_OFF]. */
data class OutMessage(val type: Type, val pitch: Int = 0, val velocity: Int = 0) {
    enum class Type { ON, OFF, ALL_OFF }

    /** When the piano received it (monotonic ms); not part of equality. */
    var atMs: Long = 0L
        internal set
}

/**
 * A simulated MIDI keyboard for debug builds and tests, used instead of a real piano (FP-10).
 * [MidiInput] lists it like any other source while it is plugged in and opens it only when the
 * user picks it (D5). Its notes are MIDI 1.0 bytes that go through the same receiver, decoder
 * and connection gate as a real device, so R2.3 applies unchanged. It can be unplugged and
 * plugged in again, and it records the MIDI the app sends to it while it is connected and plugged
 * in ([received]); an unplugged piano hears nothing.
 */
class FakePiano(
    val name: String = "Fake piano (debug)",
    val kind: SourceKind = SourceKind.OTHER,
    /** Tells pianos with the same [name] apart, like a serial number. */
    val id: String = name,
    /** False for a device that reports no identity (no serial number): it cannot be recognised when opened again. */
    val identified: Boolean = true,
) {
    /**
     * One connection the app opened. Like bytes already in flight, a link still delivers after
     * the app closed it, carrying its old connection number, so tests can check they are dropped.
     */
    class Link internal constructor(private val receiver: MidiReceiver) {
        fun send(bytes: ByteArray, timeMs: Long = nowMs()) = receiver.send(bytes, 0, bytes.size, timeMs * 1_000_000)

        fun noteOn(pitch: Int, velocity: Int = 80, timeMs: Long = nowMs()) =
            send(byteArrayOf(0x90.toByte(), pitch.toByte(), velocity.toByte()), timeMs)

        fun noteOff(pitch: Int, timeMs: Long = nowMs()) = send(byteArrayOf(0x80.toByte(), pitch.toByte(), 0), timeMs)

        /** The sustain pedal (CC64) to [value]. */
        fun pedal(value: Int, timeMs: Long = nowMs()) = send(byteArrayOf(0xB0.toByte(), 64, value.toByte()), timeMs)
    }

    /** How [MidiInput] hears about plugging; set while the piano is registered with it. */
    internal interface Socket {
        fun unplugged(piano: FakePiano)

        fun pluggedIn(piano: FakePiano)
    }

    internal var socket: Socket? = null

    /** The piano's MIDI in, which the demo plays on (AN14); takes effect on the next connection. */
    enum class MidiIn {
        WORKS,

        /** An input-only keyboard: the demo plays on the device. */
        ABSENT,

        /** Advertised, but opening it gives nothing (in use elsewhere). */
        BUSY,

        /** Advertised, but opening it throws. */
        BROKEN,
    }

    @Volatile var midiIn = MidiIn.WORKS

    /**
     * How the piano answers the acknowledged check write a BLE piano gets at connect (D8, R7);
     * [BleCheck.NONE] for a cable, which is not checked. Takes effect on the next connection.
     */
    enum class BleCheck {
        NONE,

        /** Like the FP-10: it acknowledges writes once paired and refuses them (ATT 0x05) until then. */
        PAIRED_ONLY,

        /** Its MIDI characteristic takes writes without response only. */
        ACK_NOT_SUPPORTED,

        /** It never answers the check. */
        NO_ANSWER,
    }

    @Volatile var bleCheck = BleCheck.NONE

    /** Whether it is paired with this device; the app pairs it when it accepts [acceptsPairing]. */
    @Volatile var paired = false

    @Volatile var acceptsPairing = true

    /** How many times the app asked to pair it. */
    @Volatile var pairingRequests = 0
        private set

    /** Pairs (when asked) and checks its MIDI in as the app does a BLE piano: why it is not usable, or null. */
    internal fun checkMidiIn(): String? {
        if (bleCheck == BleCheck.NONE) return null
        if (!paired) {
            pairingRequests++
            paired = acceptsPairing
        }
        val outcome =
            when (bleCheck) {
                BleCheck.PAIRED_ONLY ->
                    if (paired) BleMidiOutCheck.Outcome.Acknowledged else BleMidiOutCheck.Outcome.Rejected(BleMidiOutCheck.INSUFFICIENT_AUTHENTICATION)
                BleCheck.ACK_NOT_SUPPORTED -> BleMidiOutCheck.Outcome.AckNotSupported
                else -> BleMidiOutCheck.Outcome.NoAnswer
            }
        return BleMidiOutCheck.problem(outcome, paired)
    }

    /** When set, every MIDI message the app sends fails with this reason (a port that broke). */
    @Volatile var sendFault: String? = null

    internal fun openMidiIn(): Unit? =
        when (midiIn) {
            MidiIn.WORKS -> Unit
            MidiIn.BUSY -> null
            MidiIn.BROKEN -> throw java.io.IOException("the port failed to open")
            MidiIn.ABSENT -> error("this piano has no MIDI in")
        }

    private val lock = Any()
    private val history = mutableListOf<Link>()
    private val _plugged = MutableStateFlow(true)
    val plugged: StateFlow<Boolean> = _plugged.asStateFlow()
    private val active = MutableStateFlow<Link?>(null)
    val connected: StateFlow<Boolean> get() = _connected
    private val _connected = MutableStateFlow(false)
    private val _received = MutableStateFlow<List<OutMessage>>(emptyList())

    /** Every MIDI message the app sent to this piano on its open connection, oldest first. */
    val received: StateFlow<List<OutMessage>> = _received.asStateFlow()

    /** Every link the app opened, oldest first (connection 1 is `links[0]` for a single piano). */
    val links: List<Link> get() = synchronized(lock) { history.toList() }

    internal fun attach(receiver: MidiReceiver): Link =
        synchronized(lock) {
            Link(receiver).also {
                history += it
                active.value = it
                _connected.value = true
            }
        }

    internal fun detach(link: Link) =
        synchronized(lock) {
            if (active.value === link) {
                active.value = null
                _connected.value = false
            }
        }

    /** Pulls the cable: the app sees the device go away (Lost) and it leaves the device list. */
    fun unplug() {
        _plugged.value = false
        socket?.unplugged(this)
    }

    /** Plugs it back in; it shows up again but is not reopened until the user picks it (D5). */
    fun plugIn() {
        _plugged.value = true
        socket?.pluggedIn(this)
    }

    /** Plays on the open connection; returns false when the app has not opened this piano. */
    fun noteOn(pitch: Int, velocity: Int = 80, timeMs: Long = nowMs()): Boolean =
        active.value?.let {
            it.noteOn(pitch, velocity, timeMs)
            true
        } ?: false

    fun noteOff(pitch: Int, timeMs: Long = nowMs()): Boolean =
        active.value?.let {
            it.noteOff(pitch, timeMs)
            true
        } ?: false

    fun pedal(value: Int, timeMs: Long = nowMs()): Boolean =
        active.value?.let {
            it.pedal(value, timeMs)
            true
        } ?: false

    /**
     * Plays [steps] on the connection open when it starts. In [realtime] it waits between steps
     * and stamps notes with the current time; otherwise it plays at once with the script times as
     * timestamps. A piano cannot pause the app, so pause and resume steps go to [onControl].
     *
     * A performance belongs to its connection: once that one is closed (disconnect, unplug, or the
     * piano picked again) it stops, so a script never carries over into a later connection (R2.3).
     * Returns false when nothing was open or the connection ended before the last step.
     */
    suspend fun play(
        steps: List<FakeStep>,
        realtime: Boolean = true,
        onControl: (FakeStep) -> Unit = {},
    ): Boolean {
        val link = active.value ?: return false
        var last = steps.firstOrNull()?.atMs ?: return true
        for (s in steps) {
            if (realtime && s.atMs > last) delay(s.atMs - last)
            if (active.value !== link) return false
            last = s.atMs
            val t = if (realtime) nowMs() else s.atMs
            when (s.type) {
                FakeStep.Type.ON -> link.noteOn(s.pitch, s.velocity, t)
                FakeStep.Type.OFF -> link.noteOff(s.pitch, t)
                FakeStep.Type.PAUSE, FakeStep.Type.RESUME -> onControl(s)
            }
        }
        return true
    }

    fun clearReceived() {
        _received.value = emptyList()
    }

    /**
     * MIDI 1.0 bytes the app sent on [link]; kept only while that link is open and the cable is in.
     * Throws while [sendFault] is set, like a port that broke.
     */
    internal fun receive(link: Link, bytes: ByteArray) {
        sendFault?.let { throw java.io.IOException(it) }
        if (bytes.size < 3) return
        val status = bytes[0].toInt() and 0xF0
        val data1 = bytes[1].toInt()
        val data2 = bytes[2].toInt()
        val m =
            when {
                status == 0x90 && data2 != 0 -> OutMessage(OutMessage.Type.ON, data1, data2)
                status == 0x90 || status == 0x80 -> OutMessage(OutMessage.Type.OFF, data1)
                status == 0xB0 && data1 == 123 -> OutMessage(OutMessage.Type.ALL_OFF)
                else -> return
            }.also { it.atMs = nowMs() }
        synchronized(lock) {
            if (active.value === link && _plugged.value) _received.update { it + m }
        }
    }

    internal companion object {
        fun nowMs() = System.nanoTime() / 1_000_000
    }
}

/** Fake piano performances: the shared fixture inputs and generated plays of the current notes. */
object FakePianoScripts {
    /**
     * The `input` steps of a shared practice fixture (fixtures/practice): note-on/off with
     * velocity (a velocity-0 note-on stays a note-on, as on the wire), pause and resume.
     */
    fun parseFixture(json: String): List<FakeStep> {
        val root = Json.parseToJsonElement(json)
        val input = (root as? JsonObject)?.get("input") as? JsonArray ?: return emptyList()
        return input.mapNotNull { item ->
            val o = item as? JsonObject ?: return@mapNotNull null

            fun num(k: String) = (o[k] as? JsonPrimitive)?.content?.toDoubleOrNull()

            val t = num("t")?.toLong() ?: return@mapNotNull null
            when ((o["type"] as? JsonPrimitive)?.content) {
                "on" -> FakeStep(t, FakeStep.Type.ON, num("pitch")!!.toInt(), num("velocity")?.toInt() ?: 80)
                "off" -> FakeStep(t, FakeStep.Type.OFF, num("pitch")!!.toInt())
                "pause" -> FakeStep(t, FakeStep.Type.PAUSE)
                "resume" -> FakeStep(t, FakeStep.Type.RESUME)
                else -> null
            }
        }
    }

    /**
     * Plays [events] in order, [gapMs] apart, chord tones a few ms apart and released before the
     * next event. Before each event index in [wrongBefore] it first plays a wrong neighbour note.
     */
    fun perform(
        events: List<ExpectedEvent>,
        gapMs: Long = 400,
        wrongBefore: Set<Int> = emptySet(),
        startMs: Long = 1000,
    ): List<FakeStep> {
        val steps = mutableListOf<FakeStep>()
        var t = startMs
        events.forEachIndexed { i, e ->
            if (i in wrongBefore) {
                val wrong = (e.pitches.max() + 1).let { if (it in e.pitches) it + 1 else it }
                steps += FakeStep(t, FakeStep.Type.ON, wrong, 70)
                steps += FakeStep(t + 60, FakeStep.Type.OFF, wrong)
                t += gapMs / 2
            }
            e.pitches.sorted().forEachIndexed { k, p -> steps += FakeStep(t + 8L * k, FakeStep.Type.ON, p, 80) }
            e.pitches.forEach { p -> steps += FakeStep(t + gapMs - 40, FakeStep.Type.OFF, p) }
            t += gapMs
        }
        return steps
    }
}
