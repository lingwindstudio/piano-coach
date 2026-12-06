/// A message to a piano's MIDI output.
public enum PianoMessage: Equatable, Sendable {
    case noteOn(UInt8, velocity: UInt8)
    case noteOff(UInt8)
    /// CC123.
    case allNotesOff
    /// CC64 127 (down) or 0 (up).
    case sustain(Bool)

    var kind: OutputHealth.Kind {
        switch self {
        case .noteOn: .note
        case .noteOff: .noteOff
        case .sustain(true): .pedalDown
        case .sustain(false): .pedalUp
        case .allNotesOff: .allNotesOff
        }
    }
}

/// Everything sent to pianos goes through here: it keeps `health`, and it ends the demo runs on a
/// piano before letting go of it (disconnect, the piano going away, background, quitting), so no note
/// reaches it afterwards, whatever the demo's own timer does next.
@MainActor
public final class PianoOutputs {
    /// Sends one message; returns why it failed, or `nil` when it was sent.
    public typealias Transport = @MainActor (PianoMessage, DemoEndpoint) -> String?

    public private(set) var health = OutputHealth() {
        didSet {
            if health != oldValue { onHealthChange?(health) }
        }
    }
    public var onHealthChange: ((OutputHealth) -> Void)?

    /// Pianos whose output failed during a demo, with the cause: later demos play on this device
    /// until the piano is reconnected (R7.1).
    public private(set) var faults: [Int32: String] = [:] {
        didSet {
            if faults != oldValue { onFaultsChange?(faults) }
        }
    }
    public var onFaultsChange: (([Int32: String]) -> Void)?

    private let transport: Transport
    private var runs: [WeakRun] = []

    public init(transport: @escaping Transport) {
        self.transport = transport
    }

    @discardableResult
    public func send(_ message: PianoMessage, to piano: DemoEndpoint) -> String? {
        let error = transport(message, piano)
        health.record(message.kind, to: piano, error: error)
        return error
    }

    /// Where the next demo plays (R7.1). A piano whose output faulted during a demo is skipped until it
    /// is reconnected; otherwise its output is checked with all notes off (CC123, harmless), and a
    /// refused or failed check plays the demo on this device. `notice` keeps the cause.
    public func demoOutput(for piano: DemoEndpoint?) -> DemoOutput {
        guard let piano else { return .device(notice: nil) }
        if let cause = faults[piano.id] { return .device(notice: .faulted(piano: piano.name, cause: cause)) }
        if let error = transport(.allNotesOff, piano) {
            return .device(notice: .notUsable(piano: piano.name, cause: error))
        }
        // A pedal an earlier demo could not lift is lifted before this one starts.
        if health.pedalHeld(on: piano) { send(.sustain(false), to: piano) }
        return .piano(piano)
    }

    /// The piano was connected again: its output is checked afresh before the next demo.
    public func reconnected() {
        faults.removeAll()
    }

    func fault(_ piano: DemoEndpoint, cause: String) {
        if faults[piano.id] == nil { faults[piano.id] = cause }
    }

    /// A new demo run on `piano`.
    public func startRun(on piano: DemoEndpoint) -> PianoRun {
        runs.removeAll { $0.run == nil || $0.run?.isRetired == true }
        let run = PianoRun(piano: piano, outputs: self)
        runs.append(WeakRun(run: run))
        return run
    }

    /// Lets go of `piano`: every run on it is retired (its held notes released, then CC123), a pedal not
    /// yet lifted is lifted, then a final CC123 is sent. Returns why that final release failed; the
    /// failure also stays in `health`.
    @discardableResult
    public func cleanUp(_ piano: DemoEndpoint) -> String? {
        for entry in runs {
            if let run = entry.run, run.piano.id == piano.id {
                run.retire()
            }
        }
        runs.removeAll { $0.run == nil || $0.run?.isRetired == true }
        // A lift that failed (now or in an earlier run) is tried again: CC123 does not lift the pedal.
        if health.pedalHeld(on: piano) { send(.sustain(false), to: piano) }
        return send(.allNotesOff, to: piano)
    }

    private struct WeakRun {
        weak var run: PianoRun?
    }
}

/// One demo run's notes to one piano. Once retired it sends nothing more.
@MainActor
public final class PianoRun {
    public let piano: DemoEndpoint
    /// The run's first send failure (a later successful send does not clear it).
    public private(set) var failure: String? {
        didSet {
            if let failure, oldValue == nil { onFailure?(failure) }
        }
    }
    public private(set) var isRetired = false
    public var onFailure: ((String) -> Void)?

    private weak var outputs: PianoOutputs?
    /// Notes sent on whose release has not been confirmed (a failed note-off or CC123 keeps them), in order.
    private var held: [UInt8] = []
    /// The pedal was sent down and its lift has not been confirmed.
    private var pedalHeld = false

    init(piano: DemoEndpoint, outputs: PianoOutputs) {
        self.piano = piano
        self.outputs = outputs
    }

    public func noteOn(_ pitch: UInt8, velocity: UInt8) {
        guard !isRetired else { return }
        if !held.contains(pitch) { held.append(pitch) }
        send(.noteOn(pitch, velocity: velocity))
    }

    public func noteOff(_ pitch: UInt8) {
        guard !isRetired else { return }
        release(pitch)
    }

    /// Sustain pedal (CC64) down or up.
    public func sustain(_ down: Bool) {
        guard !isRetired else { return }
        if down {
            pedalHeld = true
            send(.sustain(true))
        } else {
            liftPedal()
        }
    }

    /// Lifts the pedal first, since a held pedal keeps notes sounding through CC123; then CC123, and if
    /// that fails each held note is released on its own instead.
    public func allNotesOff() {
        guard !isRetired else { return }
        if pedalHeld { liftPedal() }
        if send(.allNotesOff) {
            held.removeAll()
        } else {
            for pitch in held { release(pitch) }
        }
    }

    /// Releases every note not yet confirmed released, sends CC123, and refuses anything after. Letting
    /// go of a piano (it may be gone) is not an output fault.
    func retire() {
        guard !isRetired else { return }
        retiring = true
        for pitch in held { release(pitch) }
        if pedalHeld { liftPedal() }
        if send(.allNotesOff) { held.removeAll() }
        retiring = false
        isRetired = true
    }

    private var retiring = false

    private func liftPedal() {
        if send(.sustain(false)) { pedalHeld = false }
    }

    private func release(_ pitch: UInt8) {
        if send(.noteOff(pitch)) { held.removeAll { $0 == pitch } }
    }

    /// Returns whether the message was sent. A failure while playing marks the piano's output faulted.
    @discardableResult
    private func send(_ message: PianoMessage) -> Bool {
        guard let outputs else { return false }
        guard let error = outputs.send(message, to: piano) else { return true }
        if !retiring { outputs.fault(piano, cause: error) }
        if failure == nil { failure = error }
        return false
    }
}

/// Where a demo plays, and why not on the piano (R7.1).
public enum DemoOutput: Equatable, Sendable {
    case piano(DemoEndpoint)
    case device(notice: DemoNotice?)
}

public enum DemoNotice: Equatable, Sendable {
    /// The piano's output could not be opened, or its check was refused or failed.
    case notUsable(piano: String, cause: String)
    /// The piano's output failed during an earlier demo, and it has not been reconnected since.
    case faulted(piano: String, cause: String)
}
