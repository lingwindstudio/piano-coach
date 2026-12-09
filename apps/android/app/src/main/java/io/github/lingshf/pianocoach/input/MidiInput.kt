package io.github.lingshf.pianocoach.input

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.media.midi.MidiDevice
import android.media.midi.MidiDeviceInfo
import android.media.midi.MidiInputPort
import android.media.midi.MidiManager
import android.media.midi.MidiOutputPort
import android.media.midi.MidiReceiver
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import io.github.lingshf.pianocoach.playback.MidiNoteOut
import io.github.lingshf.pianocoach.playback.PianoOutput
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import pianocoach.input.BleMidiOutCheck
import pianocoach.input.ConnectionKeyEvent
import pianocoach.input.ConnectionLifecycle
import pianocoach.input.KeyEvent
import pianocoach.input.Midi1Decoder
import pianocoach.input.UmpDecoder

enum class SourceKind { USB, BLUETOOTH, OTHER }

/** A MIDI source the user can pick. Nothing is opened until [MidiInput.connect] (D5). */
data class MidiSource(
    val key: String,
    val name: String,
    val kind: SourceKind,
    val ump: Boolean = false,
    internal val info: MidiDeviceInfo? = null,
    internal val bluetooth: BluetoothDevice? = null,
    internal val fake: FakePiano? = null,
)

sealed interface ConnectionState {
    data object None : ConnectionState

    data class Connecting(val name: String) : ConnectionState

    data class Connected(val name: String) : ConnectionState

    /** The selected device went away. It is reported and never silently replaced (D5). */
    data class Lost(val name: String) : ConnectionState

    data class Failed(val name: String, val reason: String) : ConnectionState
}

/**
 * Input context on Android: discovers MIDI sources (USB, already-paired MIDI services and
 * BLE-MIDI peripherals found by our own scan), opens only the one the user picks, and turns
 * its bytes into [KeyEvent]s. It never grades notes. When the open piano accepts MIDI, [pianoOut]
 * plays on it (AN14). [fakes] are simulated pianos (debug builds and
 * tests) that are listed and opened through the same path.
 */
class MidiInput(
    private val context: Context,
    private val fakes: List<FakePiano> = emptyList(),
) {
    private val midi = context.getSystemService(MidiManager::class.java)
    private val handlerThread = HandlerThread("midi-input").apply { start() }
    internal val handler = Handler(handlerThread.looper)
    internal val ble = BleMidiLink(context, handler)

    private val attached = MutableStateFlow<List<MidiSource>>(emptyList())
    private val scanned = MutableStateFlow<List<MidiSource>>(emptyList())
    private val _sources = MutableStateFlow<List<MidiSource>>(emptyList())
    val sources: StateFlow<List<MidiSource>> = _sources.asStateFlow()

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.None)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val _scanError = MutableStateFlow<String?>(null)

    /** Why the last Bluetooth scan could not start or stopped early; null when it is fine. */
    val scanError: StateFlow<String?> = _scanError.asStateFlow()

    private val _keys = MutableSharedFlow<ConnectionKeyEvent>(extraBufferCapacity = 512)

    /** Played/released keys from the open connection only; checked when consumed, so queued notes from an old connection are dropped (R2.3). */
    val keys: Flow<KeyEvent> = _keys.filter { gate.accepts(it.connection) }.map { it.event }

    val available: Boolean get() = midi != null || fakes.isNotEmpty()

    private val _pianoOut = MutableStateFlow<PianoOutput>(PianoOutput.None)

    /**
     * Whether the open piano plays the demo (AN14): its notes, [PianoOutput.None] when no piano is
     * open or it has no MIDI in, or [PianoOutput.Unavailable] when its MIDI in could not be opened
     * (its keys still work). It changes as soon as the connection ends; by then all its notes were
     * released.
     */
    val pianoOut: StateFlow<PianoOutput> = _pianoOut.asStateFlow()

    /** The open connection; closing it releases the notes played on it and ends the connection. */
    private abstract inner class OpenConnection(val name: String) : AutoCloseable {
        abstract val output: PianoOutput

        protected abstract fun release()

        final override fun close() {
            // Released before the output is retired, so whoever sees it go can read the outcome.
            (output as? PianoOutput.Ready)?.notes?.allNotesOff()
            _pianoOut.compareAndSet(output, PianoOutput.None)
            release()
        }
    }

    /** A real device, the port its keys come from and, when it has one, the port to play on. */
    private inner class DeviceConnection(
        val device: MidiDevice,
        val port: MidiOutputPort,
        val input: MidiInputPort?,
        inputProblem: String?,
        ump: Boolean,
        val infoId: Int,
        name: String,
        identity: String?,
    ) : OpenConnection(name) {
        override val output = pianoOutput(name, identity, input?.let { p -> MidiNoteOut(ump) { p.send(it, 0, it.size) } }, inputProblem)

        override fun release() {
            runCatching { input?.close() }
            runCatching { port.close() }
            runCatching { device.close() }
        }
    }

    private inner class FakeConnection(val piano: FakePiano, name: String) : OpenConnection(name) {
        var link: FakePiano.Link? = null
        override val output: PianoOutput

        init {
            val (opened, openProblem) = openMidiIn(piano.midiIn != FakePiano.MidiIn.ABSENT, piano::openMidiIn)
            // Like a BLE piano: paired, then checked with one acknowledged write (D8, R7).
            val checkProblem = opened?.let { piano.checkMidiIn() }
            val port = opened.takeIf { checkProblem == null }
            val problem = openProblem ?: checkProblem
            val identity = if (piano.identified) "fake:${piano.id}" else null
            output = pianoOutput(name, identity, port?.let { MidiNoteOut { bytes -> link?.let { piano.receive(it, bytes) } } }, problem)
        }

        override fun release() {
            link?.let(piano::detach)
        }
    }

    private val socket =
        object : FakePiano.Socket {
            override fun unplugged(piano: FakePiano) {
                publish()
                lifecycle.lost(onLost = { _state.value = ConnectionState.Lost(it.name) }) { (it as? FakeConnection)?.piano === piano }
            }

            override fun pluggedIn(piano: FakePiano) = publish()
        }

    // Every connection state write runs inside the [lifecycle] transition that decided it (same
    // lock), so a late callback can never publish over a newer state.
    private val lifecycle = ConnectionLifecycle<OpenConnection>()
    private val gate get() = lifecycle.gate

    // MidiManager keys its listeners by callback, so the legacy and the UMP registrations each need their own
    // object; registering one object twice leaks a system listener that close() can no longer unregister.
    private val deviceCallback = newDeviceCallback()
    private val umpDeviceCallback = newDeviceCallback()

    private fun newDeviceCallback() =
        object : MidiManager.DeviceCallback() {
            override fun onDeviceAdded(device: MidiDeviceInfo) = refreshAttached()

            override fun onDeviceRemoved(device: MidiDeviceInfo) {
                refreshAttached()
                lifecycle.lost(onLost = { _state.value = ConnectionState.Lost(it.name) }) { (it as? DeviceConnection)?.infoId == device.id }
            }
        }

    init {
        fakes.forEach { it.socket = socket }
        publish()
        midi?.let {
            @Suppress("DEPRECATION")
            it.registerDeviceCallback(deviceCallback, handler)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                it.registerDeviceCallback(MidiManager.TRANSPORT_UNIVERSAL_MIDI_PACKETS, { r -> handler.post(r) }, umpDeviceCallback)
            }
            refreshAttached()
        }
    }

    private fun refreshAttached() {
        val m = midi ?: return

        @Suppress("DEPRECATION")
        val bytes =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                m.getDevicesForTransport(MidiManager.TRANSPORT_MIDI_BYTE_STREAM).toList()
            } else {
                m.devices.toList()
            }
        val ump =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                m.getDevicesForTransport(MidiManager.TRANSPORT_UNIVERSAL_MIDI_PACKETS).toList()
            } else {
                emptyList()
            }
        attached.value =
            (bytes.map { it to false } + ump.map { it to true })
                .filter { (info, _) -> info.outputPortCount > 0 }
                .map { (info, isUmp) ->
                    MidiSource(
                        key = "midi:${info.id}:${if (isUmp) "ump" else "bytes"}",
                        name = displayName(info) + if (isUmp) " (MIDI 2.0)" else "",
                        kind =
                            when (info.type) {
                                MidiDeviceInfo.TYPE_USB -> SourceKind.USB
                                MidiDeviceInfo.TYPE_BLUETOOTH -> SourceKind.BLUETOOTH
                                else -> SourceKind.OTHER
                            },
                        ump = isUmp,
                        info = info,
                    )
                }
        publish()
    }

    private fun publish() {
        val a = attached.value
        val attachedAddresses =
            a.mapNotNull {
                it.info
                    ?.properties
                    ?.getParcelable<BluetoothDevice>(MidiDeviceInfo.PROPERTY_BLUETOOTH_DEVICE)
                    ?.address
            }
        val simulated = fakes.filter { it.plugged.value }.map { MidiSource("fake:${it.id}", it.name, it.kind, fake = it) }
        _sources.value = a + scanned.value.filter { it.bluetooth?.address !in attachedAddresses } + simulated
    }

    // --- Bluetooth LE MIDI scan --------------------------------------------------------------

    fun hasBluetoothPermissions(): Boolean =
        bluetoothPermissions().all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    private val scanCallback =
        object : ScanCallback() {
            @SuppressLint("MissingPermission")
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val dev = result.device
                val name = result.scanRecord?.deviceName ?: runCatching { dev.name }.getOrNull() ?: dev.address
                scanned.update { list ->
                    if (list.any { it.bluetooth?.address == dev.address }) {
                        list
                    } else {
                        list + MidiSource("ble:${dev.address}", name, SourceKind.BLUETOOTH, bluetooth = dev)
                    }
                }
                publish()
            }

            override fun onScanFailed(errorCode: Int) {
                _scanning.value = false
                _scanError.value = "Bluetooth scan failed (error $errorCode)"
            }
        }

    @SuppressLint("MissingPermission")
    fun startBluetoothScan(): Boolean {
        _scanError.value = null
        if (!hasBluetoothPermissions()) return scanFailed("Bluetooth permission was not granted")
        val adapter =
            context.getSystemService(BluetoothManager::class.java)?.adapter
                ?: return scanFailed("This device has no Bluetooth")
        if (!adapter.isEnabled) return scanFailed("Bluetooth is off. Turn it on and scan again")
        val scanner = adapter.bluetoothLeScanner ?: return scanFailed("Bluetooth LE scanning is not available")
        scanned.value = emptyList()
        publish()
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(BLE_MIDI_SERVICE)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        runCatching { scanner.startScan(listOf(filter), settings, scanCallback) }
            .onFailure { return scanFailed("Bluetooth scan could not start: ${it.message}") }
        _scanning.value = true
        handler.postDelayed({ stopBluetoothScan() }, SCAN_MILLIS)
        return true
    }

    /** Reports a scan that could not run; shown in the input panel. */
    fun scanFailed(reason: String): Boolean {
        _scanError.value = reason
        return false
    }

    @SuppressLint("MissingPermission")
    fun stopBluetoothScan() {
        if (!_scanning.value) return
        runCatching {
            context
                .getSystemService(BluetoothManager::class.java)
                ?.adapter
                ?.bluetoothLeScanner
                ?.stopScan(scanCallback)
        }
        _scanning.value = false
    }

    // --- Explicit connection -------------------------------------------------------------------

    /** Opens [source] on the user's explicit choice (D5), closing any current connection. */
    @SuppressLint("MissingPermission")
    fun connect(source: MidiSource) {
        source.fake?.let { return connectFake(source, it) }
        val m = midi ?: return
        stopBluetoothScan()
        val ticket = lifecycle.request { _state.value = ConnectionState.Connecting(source.name) } ?: return
        ble.cancelAll()
        val gen = ble.current
        if (source.info == null && !hasBluetoothPermissions()) return fail(ticket, source, "Bluetooth permission is missing")
        val bluetooth =
            source.bluetooth
                ?: source.info
                    ?.takeIf { it.type == MidiDeviceInfo.TYPE_BLUETOOTH }
                    ?.properties
                    ?.getParcelable<BluetoothDevice>(MidiDeviceInfo.PROPERTY_BLUETOOTH_DEVICE)

        fun open(paired: Boolean?) {
            val listener = MidiManager.OnDeviceOpenedListener { opened -> onOpened(ticket, gen, source, opened, bluetooth, paired) }
            when {
                source.info != null -> m.openDevice(source.info, listener, handler)
                source.bluetooth != null -> m.openBluetoothDevice(source.bluetooth, listener, handler)
            }
        }
        // A BLE piano is paired before MIDI is written to it: an unpaired FP-10 drops every write (D8, R7).
        when {
            bluetooth == null -> open(null)
            hasBluetoothPermissions() -> handler.post { ble.pair(bluetooth, gen) { paired -> open(paired) } }
            else -> open(null)
        }
    }

    /**
     * Runs on [handler]. For a BLE piano ([bluetooth]), its MIDI in counts only once one
     * acknowledged write got through, or the piano says it takes none ([BleMidiOutCheck]);
     * [paired] is null when the check cannot run (no Bluetooth permission).
     */
    private fun onOpened(
        ticket: Int,
        gen: Int,
        source: MidiSource,
        opened: MidiDevice?,
        bluetooth: BluetoothDevice?,
        paired: Boolean?,
    ) {
        if (opened == null) return fail(ticket, source, "the device could not be opened")
        val info = opened.info
        val portIndex = info.ports.firstOrNull { it.type == MidiDeviceInfo.PortInfo.TYPE_OUTPUT }?.portNumber ?: 0
        val out = opened.openOutputPort(portIndex)
        if (out == null) {
            opened.close()
            return fail(ticket, source, "the device is busy")
        }
        // The piano's MIDI in, for the demo (AN14); without one the demo plays on this device.
        val inPort = info.ports.firstOrNull { it.type == MidiDeviceInfo.PortInfo.TYPE_INPUT }
        val (input, inputProblem) = openMidiIn(inPort != null) { opened.openInputPort(inPort!!.portNumber) }

        fun commit(problem: String?) {
            if (problem != null) runCatching { input?.close() }
            committed(ticket, source, opened, out, input.takeIf { problem == null }, inputProblem ?: problem)
        }
        when {
            bluetooth == null || input == null -> commit(null)
            paired == null -> commit("its MIDI in could not be checked (Bluetooth permission is missing)")
            else -> ble.check(bluetooth, gen) { outcome -> commit(BleMidiOutCheck.problem(outcome, paired)) }
        }
    }

    private fun committed(
        ticket: Int,
        source: MidiSource,
        opened: MidiDevice,
        out: MidiOutputPort,
        input: MidiInputPort?,
        inputProblem: String?,
    ) {
        val info = opened.info
        val props = info.properties
        val identity =
            deviceIdentity(
                bluetoothAddress =
                    props.getParcelable<BluetoothDevice>(MidiDeviceInfo.PROPERTY_BLUETOOTH_DEVICE)?.address
                        ?: source.bluetooth?.address,
                manufacturer = props.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER),
                product = props.getString(MidiDeviceInfo.PROPERTY_PRODUCT),
                serial = props.getString(MidiDeviceInfo.PROPERTY_SERIAL_NUMBER),
            )
        val open = DeviceConnection(opened, out, input, inputProblem, source.ump, info.id, source.name, identity)
        lifecycle.opened(ticket, open) { connection ->
            runCatching { out.connect(receiverFor(source.ump, connection)) }
            _pianoOut.value = open.output
            _state.value = ConnectionState.Connected(source.name)
        }
    }

    /** Opens a simulated piano through the same lifecycle, gate and decoder as a device. */
    private fun connectFake(source: MidiSource, piano: FakePiano) {
        stopBluetoothScan()
        val ticket = lifecycle.request { _state.value = ConnectionState.Connecting(source.name) } ?: return
        if (!piano.plugged.value) return fail(ticket, source, "it is not plugged in")
        val open = FakeConnection(piano, source.name)
        lifecycle.opened(ticket, open) { connection ->
            open.link = piano.attach(receiverFor(false, connection))
            _pianoOut.value = open.output
            _state.value = ConnectionState.Connected(source.name)
        }
    }

    private fun fail(ticket: Int, source: MidiSource, reason: String) {
        lifecycle.failed(ticket) { _state.value = ConnectionState.Failed(source.name, reason) }
    }

    fun disconnect() {
        lifecycle.disconnect { _state.value = ConnectionState.None }
        ble.cancelAll()
    }

    private fun receiverFor(ump: Boolean, connection: Int): MidiReceiver =
        if (ump) {
            object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                    UmpDecoder
                        .decode(UmpDecoder.fromBytes(msg, offset, count), timestamp / 1_000_000)
                        .forEach { _keys.tryEmit(ConnectionKeyEvent(connection, it)) }
                }
            }
        } else {
            val decoder = Midi1Decoder()
            object : MidiReceiver() {
                override fun onSend(msg: ByteArray, offset: Int, count: Int, timestamp: Long) {
                    decoder
                        .decode(msg, offset, count, timestamp / 1_000_000)
                        .forEach { _keys.tryEmit(ConnectionKeyEvent(connection, it)) }
                }
            }
        }

    fun close() {
        fakes.forEach { it.socket = null }
        stopBluetoothScan()
        lifecycle.close()
        // Synchronously: quitSafely drops the delayed pairing/check timeouts that would clean up.
        ble.cancelAll()
        midi?.unregisterDeviceCallback(deviceCallback)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) midi?.unregisterDeviceCallback(umpDeviceCallback)
        handlerThread.quitSafely()
    }

    companion object {
        /** BLE-MIDI service UUID from the MIDI Association's BLE-MIDI specification. */
        val BLE_MIDI_SERVICE: java.util.UUID = java.util.UUID.fromString("03B80E5A-EDE8-4B33-A751-6CE34EC4C700")
        private const val SCAN_MILLIS = 15_000L

        /**
         * Opens the piano's MIDI in when it [advertised] one: the port, or why it could not be
         * opened. A piano without one gives neither (the demo then plays on this device).
         */
        internal fun <P : Any> openMidiIn(
            advertised: Boolean,
            open: () -> P?,
        ): Pair<P?, String?> {
            if (!advertised) return null to null
            return try {
                open()?.let { it to null } ?: (null to "its MIDI in is busy or could not be opened")
            } catch (e: Exception) {
                null to "its MIDI in could not be opened (${e.message ?: e::class.java.simpleName})"
            }
        }

        private fun pianoOutput(
            name: String,
            identity: String?,
            notes: MidiNoteOut?,
            problem: String?,
        ): PianoOutput =
            notes?.let { PianoOutput.Ready(name, identity, it) } ?: problem?.let { PianoOutput.Unavailable(it) } ?: PianoOutput.None

        /**
         * A device identity that stays the same when the piano is opened again: its Bluetooth
         * address, or its USB serial number. Null when it has neither (the name is not enough).
         */
        internal fun deviceIdentity(
            bluetoothAddress: String?,
            manufacturer: String?,
            product: String?,
            serial: String?,
        ): String? =
            when {
                !bluetoothAddress.isNullOrBlank() -> "ble:${bluetoothAddress.uppercase()}"
                // Length-prefixed, so no field's contents can be mistaken for a separator.
                !serial.isNullOrBlank() -> "usb:" + listOf(manufacturer.orEmpty(), product.orEmpty(), serial).joinToString("") { "${it.length}:$it" }
                else -> null
            }

        fun bluetoothPermissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
            } else {
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
            }

        private fun displayName(info: MidiDeviceInfo): String {
            val p = info.properties
            return p.getString(MidiDeviceInfo.PROPERTY_NAME)
                ?: listOfNotNull(p.getString(MidiDeviceInfo.PROPERTY_MANUFACTURER), p.getString(MidiDeviceInfo.PROPERTY_PRODUCT))
                    .joinToString(" ")
                    .ifEmpty { "MIDI device ${info.id}" }
        }
    }
}
