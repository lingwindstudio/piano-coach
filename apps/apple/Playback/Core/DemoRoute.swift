/// A MIDI endpoint as the routing rule sees it.
public struct DemoEndpoint: Equatable, Sendable {
    public let id: Int32
    public let name: String
    /// The device (CoreMIDI entity) the endpoint belongs to; `nil` for virtual endpoints.
    public let device: Int32?
    public let isOffline: Bool

    public init(id: Int32, name: String, device: Int32?, isOffline: Bool = false) {
        self.id = id
        self.name = name
        self.device = device
        self.isOffline = isOffline
    }
}

/// Where the demo plays. A connected piano plays it itself, with no local sound; with no piano
/// connected it plays on this device.
public enum DemoRoute: Equatable, Sendable {
    case speaker
    /// The MIDI destination of the connected piano.
    case piano(Int32)

    /// `connected` is the input the player connected (nil when none, or when it was lost). Its
    /// output is the online destination of the same device; failing that, the only online destination
    /// with the same name whose device is not known to be a different one. Anything else (no output,
    /// e.g. a keyboard that only sends; another device; several candidates) plays on this device, so
    /// the demo never goes to a piano that may not be the connected one.
    public init(connected: DemoEndpoint?, destinations: [DemoEndpoint]) {
        guard let connected else {
            self = .speaker
            return
        }
        let online = destinations.filter { !$0.isOffline }
        if let device = connected.device, let output = online.first(where: { $0.device == device }) {
            self = .piano(output.id)
            return
        }
        let sameName = online.filter { candidate in
            guard candidate.name == connected.name else { return false }
            guard let device = connected.device, let other = candidate.device else { return true }
            return device == other
        }
        self = sameName.count == 1 ? .piano(sameName[0].id) : .speaker
    }
}

/// Pianos whose notes may still be sounding: they were sent a note, then a note-off or all-notes-off
/// (CC123) could not be sent to them, and no all-notes-off has reached them since. Kept until then,
/// so a later successful note or the speaker playing does not hide it. A piano that was never sent a
/// note has nothing to release.
public struct OutputHealth: Equatable, Sendable {
    public enum Kind: Sendable {
        case note, noteOff, allNotesOff
        /// Sustain pedal (CC64) down or up. A held pedal keeps notes sounding through CC123, so a failed
        /// lift is cleared only by a lift that reaches the piano.
        case pedalDown, pedalUp
    }

    /// An all-notes-off that could not be sent, and why. Kept per piano, whether or not notes were
    /// sent to it, until an all-notes-off reaches that piano.
    public struct CleanupFailure: Equatable, Sendable {
        public let piano: DemoEndpoint
        public let error: String

        public init(piano: DemoEndpoint, error: String) {
            self.piano = piano
            self.error = error
        }
    }

    /// Pianos whose notes may still be sounding: a release or all-notes-off failed after notes were sent, or
    /// the pedal could not be lifted.
    public private(set) var unreleased: [DemoEndpoint] = []
    public private(set) var cleanupFailures: [CleanupFailure] = []
    /// Pedal lifts that could not be sent, and why: kept per piano, whatever CC123 does, until a lift
    /// reaches that piano.
    public private(set) var pedalFailures: [CleanupFailure] = []
    /// Pianos sent a note since their last confirmed all-notes-off.
    private var played: Set<Int32> = []
    /// Pianos whose notes could not be released since their last confirmed all-notes-off.
    private var notesStuck: Set<Int32> = []
    /// Pianos sent the pedal down without a confirmed lift since.
    private var pedalDown: Set<Int32> = []
    /// Pianos whose pedal lift failed, until a lift reaches them (CC123 does not lift it).
    private var pedalStuck: Set<Int32> = []

    public init() {}

    /// Whether the pedal was sent down to `piano` and no lift has reached it since.
    public func pedalHeld(on piano: DemoEndpoint) -> Bool { pedalDown.contains(piano.id) }

    /// Records an outcome with its error (`nil` when it was sent).
    public mutating func record(_ kind: Kind, to piano: DemoEndpoint, error: String?) {
        record(kind, to: piano, ok: error == nil)
        switch kind {
        case .allNotesOff:
            cleanupFailures.removeAll { $0.piano.id == piano.id }
            if let error { cleanupFailures.append(CleanupFailure(piano: piano, error: error)) }
        case .pedalUp:
            pedalFailures.removeAll { $0.piano.id == piano.id }
            if let error, pedalDown.contains(piano.id) {
                pedalFailures.append(CleanupFailure(piano: piano, error: error))
            }
        default:
            break
        }
    }

    public mutating func record(_ kind: Kind, to piano: DemoEndpoint, ok: Bool) {
        let id = piano.id
        switch (kind, ok) {
        case (.note, true):
            played.insert(id)
        case (.allNotesOff, true):
            played.remove(id)
            notesStuck.remove(id)
        case (.noteOff, false), (.allNotesOff, false):
            if played.contains(id) { notesStuck.insert(id) }
        case (.pedalDown, true):
            pedalDown.insert(id)
        case (.pedalUp, true):
            pedalDown.remove(id)
            pedalStuck.remove(id)
        case (.pedalUp, false):
            if pedalDown.contains(id) { pedalStuck.insert(id) }
        default:
            break
        }
        if notesStuck.contains(id) || pedalStuck.contains(id) {
            if !unreleased.contains(where: { $0.id == id }) { unreleased.append(piano) }
        } else {
            unreleased.removeAll { $0.id == id }
        }
    }
}
