import CoreMIDI
import Foundation
import InputCore
import Observation
import PlaybackCore

/// A MIDI source or destination as the system reports it.
struct MIDIEndpointInfo: Identifiable, Hashable, Sendable {
    /// `kMIDIPropertyUniqueID`, stable across reconnects of the same device.
    let id: MIDIUniqueID
    let name: String
    let isOffline: Bool
    /// Unique ID of the device (entity) the endpoint belongs to; `nil` for virtual endpoints.
    var device: MIDIUniqueID? = nil
}

/// CoreMIDI client (UMP / `MIDIEventList` APIs). Inputs are only opened when the player picks a
/// device; nothing is connected automatically, including after a device returns.
@MainActor
@Observable
final class MIDIManager {
    enum ConnectionState: Equatable {
        case none
        case connected(MIDIEndpointInfo)
        /// The chosen device disappeared; practice must pause until the player reconnects.
        case lost(MIDIEndpointInfo)
    }

    private(set) var sources: [MIDIEndpointInfo] = []
    private(set) var destinations: [MIDIEndpointInfo] = []
    private(set) var connection: ConnectionState = .none
    private(set) var setupError: String?
    /// Pianos whose notes could not be confirmed released, and all-notes-off that could not be sent
    /// (each kept until a CC123 reaches that piano).
    private(set) var health = OutputHealth()
    /// Pianos whose output failed during a demo (cause by destination ID); demos play on this device
    /// until the piano is reconnected (R7.1).
    private(set) var outputFaults: [MIDIUniqueID: String] = [:]
    /// Testing only: a refusal for a destination's output (the fake piano), as if the piano refused it.
    @ObservationIgnored var outputRefusal: (@MainActor (MIDIUniqueID) -> String?)?

    /// Called on the main actor with each callback's decoded note messages, in arrival order, and the
    /// arrival receipt `inputTimeline` stamped in the CoreMIDI callback before decoding and the
    /// main-thread hop. Only queue the notes here; grade them in `onDelivered`.
    @ObservationIgnored var onNotes: (([NoteMessage], InputTimeline.Receipt) -> Void)?
    /// Sustain pedal values (CC64) from the connected piano, for recording takes.
    @ObservationIgnored var onPedal: ((UInt8) -> Void)?
    /// Called on the main actor once each callback's receipt is released (also for empty or ignored
    /// callbacks), so queued notes can be graded.
    @ObservationIgnored var onDelivered: (() -> Void)?
    /// Called once when the connected source goes away.
    @ObservationIgnored var onConnectionLost: (() -> Void)?

    @ObservationIgnored private var client = MIDIClientRef()
    @ObservationIgnored private var inputPort = MIDIPortRef()
    @ObservationIgnored private var outputPort = MIDIPortRef()
    @ObservationIgnored private var connectedEndpoint: MIDIEndpointRef?
    /// Tags each connection so messages still queued from an old one are dropped (D5).
    @ObservationIgnored private var gate = ConnectionGate()
    /// Everything sent to pianos; ends demo runs on a piano before it is let go.
    @ObservationIgnored private var outputs: PianoOutputs?

    private static let lastSourceKey = "midi.lastSourceName"

    /// Name of the device used last time, offered as a one-tap reconnect (never auto-opened).
    var lastSourceName: String? { UserDefaults.standard.string(forKey: Self.lastSourceKey) }

    init() {
        let outputs = PianoOutputs { [weak self] message, piano in
            guard let self else { return String(localized: "MIDI is unavailable.") }
            return self.transmit(message, to: piano)
        }
        outputs.onHealthChange = { [weak self] health in self?.health = health }
        outputs.onFaultsChange = { [weak self] faults in self?.outputFaults = faults }
        self.outputs = outputs
        // CoreMIDI calls these blocks on its own threads, hence @Sendable and the hop to main.
        let status = MIDIClientCreateWithBlock("PianoCoach" as CFString, &client) {
            @Sendable [weak self] notification in
            let id = notification.pointee.messageID
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    self?.handleSetupChange(id)
                }
            }
        }
        guard status == noErr else {
            setupError = "CoreMIDI is unavailable (\(status))."
            return
        }
        let inputStatus = MIDIInputPortCreateWithProtocol(client, "Input" as CFString, ._1_0, &inputPort) {
            @Sendable [weak self] list, refCon in
            let receipt = inputTimeline.receive()
            let words = Self.words(list)
            let messages = MIDIDecoder.decode(words: words)
            let pedals = MIDIDecoder.sustain(words: words)
            let source = Int(bitPattern: refCon)
            DispatchQueue.main.async {
                MainActor.assumeIsolated {
                    // The whole batch is queued before the receipt is released, then graded once.
                    inputTimeline.deliver(
                        receipt,
                        enqueue: {
                            guard let self, !messages.isEmpty || !pedals.isEmpty, self.gate.accepts(tag: source)
                            else { return }
                            for value in pedals { self.onPedal?(value) }
                            if !messages.isEmpty { self.onNotes?(messages, receipt) }
                        },
                        completed: { self?.onDelivered?() })
                }
            }
        }
        let outputStatus = MIDIOutputPortCreate(client, "Output" as CFString, &outputPort)
        if inputStatus != noErr || outputStatus != noErr {
            setupError = "Could not create MIDI ports (\(inputStatus), \(outputStatus))."
        }
        refresh()
    }

    func refresh() {
        let previousPiano = demoDestination
        sources = (0..<MIDIGetNumberOfSources()).map { Self.info(MIDIGetSource($0)) }
        destinations = (0..<MIDIGetNumberOfDestinations()).map { Self.info(MIDIGetDestination($0)) }
        checkConnection()
        // The piano was lost (or its output went away): all notes off to its old output, best effort.
        if let previousPiano, demoDestination?.id != previousPiano.id {
            cleanUp(previousPiano)
        }
    }

    func connect(_ source: MIDIEndpointInfo) {
        disconnect()
        guard let endpoint = Self.endpoint(source.id, sources: true) else {
            refresh()
            return
        }
        let tag = gate.open()
        let status = MIDIPortConnectSource(inputPort, endpoint, UnsafeMutableRawPointer(bitPattern: tag))
        guard status == noErr else {
            gate.close()
            setupError = "Could not open \(source.name) (\(status))."
            return
        }
        setupError = nil
        connectedEndpoint = endpoint
        connection = .connected(source)
        outputs?.reconnected()
        UserDefaults.standard.set(source.name, forKey: Self.lastSourceKey)
    }

    func disconnect() {
        // All notes off before letting go of the piano, whether or not a demo is playing (R7).
        if let piano = demoDestination {
            cleanUp(piano)
        }
        gate.close()
        if let endpoint = connectedEndpoint {
            let status = MIDIPortDisconnectSource(inputPort, endpoint)
            // The device may already be gone; anything else is worth showing.
            if status != noErr, status != kMIDIObjectNotFound {
                setupError = "Could not close the MIDI input (\(status))."
            }
        }
        connectedEndpoint = nil
        connection = .none
    }

    /// The connected piano's own output, where the demo plays; `nil` plays it on this device.
    var demoDestination: MIDIEndpointInfo? {
        guard case .connected(let input) = connection else { return nil }
        guard
            case .piano(let id) = DemoRoute(
                connected: input.demoEndpoint, destinations: destinations.map(\.demoEndpoint))
        else { return nil }
        return destinations.first { $0.id == id }
    }

    /// The connected piano's output unless it failed during a demo since it was connected: where the
    /// demo is expected to play.
    var demoPiano: MIDIEndpointInfo? {
        demoDestination.flatMap { outputFaults[$0.id] == nil ? $0 : nil }
    }

    /// Where the next demo plays: the piano's output is checked first (R7.1).
    func demoOutput() -> DemoOutput {
        outputs?.demoOutput(for: demoDestination?.demoEndpoint) ?? .device(notice: nil)
    }

    /// A demo run on a piano. `cleanUp` retires it.
    func startRun(on destination: MIDIEndpointInfo) -> PianoRun? {
        outputs?.startRun(on: destination.demoEndpoint)
    }

    /// Lets go of a piano: its demo runs stop sending and release their notes, then Sustain Off (CC64 0)
    /// and all notes off (CC123). A failure stays in `health` until a later one reaches that piano.
    func cleanUp(_ destination: MIDIEndpointInfo) {
        outputs?.cleanUp(destination.demoEndpoint)
    }

    /// Lets go of the connected piano, e.g. when the app goes to the background or quits.
    func cleanUpConnectedPiano() {
        if let piano = demoDestination {
            cleanUp(piano)
        }
    }
    // MARK: - Private

    /// Sends one MIDI 1.0 message; returns why it failed, or `nil` when it was sent.
    private func transmit(_ message: PianoMessage, to destination: DemoEndpoint) -> String? {
        let word: UInt32
        switch message {
        case .noteOn(let pitch, let velocity): word = MIDIEncoder.noteOn(pitch: pitch, velocity: velocity)
        case .noteOff(let pitch): word = MIDIEncoder.noteOff(pitch: pitch)
        case .allNotesOff: word = MIDIEncoder.allNotesOff()
        case .sustain(let down): word = MIDIEncoder.sustain(down: down)
        }
        if let refusal = outputRefusal?(destination.id) {
            return refusal
        }
        guard let endpoint = Self.endpoint(destination.id, sources: false) else {
            return String(localized: "The MIDI output of \(destination.name) is no longer available.")
        }
        var list = MIDIEventList()
        let status = withUnsafeMutablePointer(to: &list) { pointer -> OSStatus in
            let packet: UnsafeMutablePointer<MIDIEventPacket> = MIDIEventListInit(pointer, ._1_0)
            let added = withUnsafePointer(to: word) { wordPointer in
                MIDIEventListAdd(pointer, MemoryLayout<MIDIEventList>.size, packet, 0, 1, wordPointer)
            }
            guard added != nil else { return OSStatus(kMIDIMessageSendErr) }
            return MIDISendEventList(outputPort, endpoint, pointer)
        }
        return status == noErr ? nil : String(localized: "Could not send to \(destination.name) (\(status)).")
    }

    private func handleSetupChange(_ id: MIDINotificationMessageID) {
        switch id {
        case .msgSetupChanged, .msgObjectAdded, .msgObjectRemoved, .msgPropertyChanged:
            refresh()
        default:
            break
        }
    }

    private func checkConnection() {
        guard case .connected(let device) = connection else { return }
        let present = sources.first { $0.id == device.id }
        if present == nil || present?.isOffline == true {
            gate.close()
            if let endpoint = connectedEndpoint {
                _ = MIDIPortDisconnectSource(inputPort, endpoint)  // the device is gone; failure is expected
            }
            connectedEndpoint = nil
            connection = .lost(device)
            onConnectionLost?()
        }
    }

    nonisolated static func decode(_ list: UnsafePointer<MIDIEventList>) -> [NoteMessage] {
        MIDIDecoder.decode(words: words(list))
    }

    nonisolated static func words(_ list: UnsafePointer<MIDIEventList>) -> [UInt32] {
        var words: [UInt32] = []
        for packet in list.unsafeSequence() {
            let count = Int(packet.pointee.wordCount)
            words += withUnsafeBytes(of: packet.pointee.words) { raw in
                Array(raw.bindMemory(to: UInt32.self).prefix(count))
            }
        }
        return words
    }

    private static func info(_ endpoint: MIDIEndpointRef) -> MIDIEndpointInfo {
        var uniqueID: MIDIUniqueID = 0
        MIDIObjectGetIntegerProperty(endpoint, kMIDIPropertyUniqueID, &uniqueID)
        var offline: Int32 = 0
        MIDIObjectGetIntegerProperty(endpoint, kMIDIPropertyOffline, &offline)
        var name: Unmanaged<CFString>?
        MIDIObjectGetStringProperty(endpoint, kMIDIPropertyDisplayName, &name)
        let display = name.map { $0.takeRetainedValue() as String } ?? "MIDI device"
        var entity = MIDIEntityRef()
        var device: MIDIUniqueID?
        if MIDIEndpointGetEntity(endpoint, &entity) == noErr, entity != 0 {
            var entityID: MIDIUniqueID = 0
            if MIDIObjectGetIntegerProperty(entity, kMIDIPropertyUniqueID, &entityID) == noErr {
                device = entityID
            }
        }
        return MIDIEndpointInfo(id: uniqueID, name: display, isOffline: offline != 0, device: device)
    }

    private static func endpoint(_ uniqueID: MIDIUniqueID, sources: Bool) -> MIDIEndpointRef? {
        let count = sources ? MIDIGetNumberOfSources() : MIDIGetNumberOfDestinations()
        for index in 0..<count {
            let endpoint = sources ? MIDIGetSource(index) : MIDIGetDestination(index)
            if info(endpoint).id == uniqueID {
                return endpoint
            }
        }
        return nil
    }
}

extension MIDIEndpointInfo {
    var demoEndpoint: DemoEndpoint { DemoEndpoint(id: id, name: name, device: device, isOffline: isOffline) }
}

/// Milliseconds on a monotonic clock, for Practice timestamps.
func monotonicMilliseconds() -> Int64 {
    Int64(ProcessInfo.processInfo.systemUptime * 1000)
}

/// Arrival stamps for every played note (CoreMIDI and the on-screen keyboard), on the same clock.
let inputTimeline = InputTimeline { monotonicMilliseconds() }
