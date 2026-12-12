import Foundation

/// One thing that happened in a take, `timeMs` from its start.
public struct TakeEvent: Sendable, Equatable, Hashable {
    public enum Kind: String, Sendable {
        /// A key went down: `value` is the pitch, `velocity` 1–127.
        case on
        /// A key came up: `value` is the pitch.
        case off
        /// The sustain pedal (CC64) changed to `value`, 0–127.
        case pedal
        /// The score cursor moved on to the expected event with index `value` among the piece's expected events of
        /// the take's hands.
        case cursor
    }

    public var timeMs: Int64
    public var kind: Kind
    public var value: Int
    public var velocity: Int

    public init(_ timeMs: Int64, _ kind: Kind, _ value: Int, velocity: Int = 0) {
        self.timeMs = timeMs
        self.kind = kind
        self.value = value
        self.velocity = velocity
    }
}

/// One recorded pass (P17, docs/domain.md "Take", docs/ux.md "Record and compare"). `hands` and `section` are the
/// pass's own (a hands-in-turn stage, a chunk), so Compare plays the demo of what was practised; `tempoPercent` is
/// nil for a wait-mode take. `events` are in time order from 0, every `.on` closed by a later `.off` and the pedal up
/// at the end (`Takes.isWellFormed`).
public struct Take: Sendable, Equatable, Identifiable {
    public var id: String
    public var scoreId: String
    /// Epoch milliseconds.
    public var recordedAtMs: Int64
    public var hands: HandSelection
    public var section: Section?
    public var tempoPercent: Int?
    public var accuracy: Double
    public var kept: Bool
    public var events: [TakeEvent]

    public init(
        id: String, scoreId: String, recordedAtMs: Int64, hands: HandSelection, section: Section?,
        tempoPercent: Int?, accuracy: Double, kept: Bool = false, events: [TakeEvent]
    ) {
        self.id = id
        self.scoreId = scoreId
        self.recordedAtMs = recordedAtMs
        self.hands = hands
        self.section = section
        self.tempoPercent = tempoPercent
        self.accuracy = accuracy
        self.kept = kept
        self.events = events
    }

    public var lengthMs: Int64 { events.last?.timeMs ?? 0 }
    public var waitMode: Bool { tempoPercent == nil }
}

/// Rules for a profile's takes of one piece (docs/ux.md "Record and compare").
public enum Takes {
    /// Takes not kept with Keep that stay, newest first.
    public static let recent = 10
    /// At most this many takes of a piece can be kept with Keep.
    public static let maxKept = 20
    /// A wait-mode silence longer than this with no key down plays as `gapPlayedMs`.
    public static let gapMs: Int64 = 3000
    public static let gapPlayedMs: Int64 = 1000
    /// The latest event time (about 74 hours): a Standard MIDI File delta time has at most 4 bytes.
    public static let maxTimeMs: Int64 = 0x0FFF_FFFF

    public static func newestFirst(_ takes: [Take]) -> [Take] {
        takes.sorted { $0.recordedAtMs != $1.recordedAtMs ? $0.recordedAtMs > $1.recordedAtMs : $0.id < $1.id }
    }

    /// `takes` trimmed to the kept ones (at most `maxKept`, newest) plus the `recent` newest others, newest first.
    public static func retain(_ takes: [Take]) -> [Take] {
        let newest = newestFirst(takes)
        let stay = Set(
            newest.filter(\.kept).prefix(maxKept).map(\.id) + newest.filter { !$0.kept }.prefix(recent).map(\.id))
        return newest.filter { stay.contains($0.id) }
    }

    public static func canKeep(_ takes: [Take]) -> Bool { takes.filter(\.kept).count < maxKept }

    /// The take's events as played back. In a wait-mode take each silence with no key down, from a release to the next
    /// key, longer than `gapMs` plays as `gapPlayedMs`; events inside it (pedal, cursor) keep their offset from its
    /// start, at most `gapPlayedMs`. Tempo-mode takes play as recorded.
    public static func playbackEvents(_ take: Take) -> [TakeEvent] {
        let events = take.events
        guard take.waitMode else { return events }
        var result: [TakeEvent] = []
        result.reserveCapacity(events.count)
        var shift: Int64 = 0
        var down = 0
        var silentFrom: Int64 = 0
        var silentTo: Int64?
        for (i, e) in events.enumerated() {
            var played = e
            if let to = silentTo {
                if e.timeMs < to {
                    played.timeMs = silentFrom - shift + min(e.timeMs - silentFrom, gapPlayedMs)
                } else {
                    shift += to - silentFrom - gapPlayedMs
                    silentTo = nil
                    played.timeMs = e.timeMs - shift
                }
            } else {
                played.timeMs = e.timeMs - shift
            }
            result.append(played)
            if e.kind == .on {
                down += 1
            } else if e.kind == .off {
                down -= 1
                if down == 0, let next = events[(i + 1)...].first(where: { $0.kind == .on }),
                    next.timeMs - e.timeMs > gapMs
                {
                    silentFrom = e.timeMs
                    silentTo = next.timeMs
                }
            }
        }
        return result
    }

    /// The `Take` invariant: in time order from 0 up to `maxTimeMs`, values in range, every on closed by a later off,
    /// the pedal up at the end.
    public static func isWellFormed(_ events: [TakeEvent]) -> Bool {
        var down: [Int: Int] = [:]
        var last: Int64 = 0
        var pedal = 0
        for e in events {
            guard e.timeMs >= last, e.timeMs <= maxTimeMs else { return false }
            last = e.timeMs
            switch e.kind {
            case .on:
                guard (0...127).contains(e.value), (1...127).contains(e.velocity) else { return false }
                down[e.value, default: 0] += 1
            case .off:
                guard e.velocity == 0, let n = down[e.value] else { return false }
                down[e.value] = n == 1 ? nil : n - 1
            case .pedal:
                guard (0...127).contains(e.value), e.velocity == 0 else { return false }
                pedal = e.value
            case .cursor:
                guard e.value >= 0, e.velocity == 0 else { return false }
            }
        }
        return down.isEmpty && pedal == 0
    }

    /// Every value of the take is one the app can save and play; `TakeFile.decode` leaves out a take with any other.
    /// A section may run from a later written measure to an earlier one (R8.10).
    public static func isValid(_ t: Take) -> Bool {
        !t.id.trimmingCharacters(in: .whitespaces).isEmpty && !t.scoreId.trimmingCharacters(in: .whitespaces).isEmpty
            && t.recordedAtMs > 946_684_800_000 && t.recordedAtMs < 32_503_680_000_000
            && (t.section.map { $0.from >= 0 && $0.to >= 0 && $0.fromOccurrence >= 1 } ?? true)
            && (t.tempoPercent.map { (1...400).contains($0) } ?? true) && (0...1).contains(t.accuracy)
            && t.events.contains { $0.kind == .on } && isWellFormed(t.events)
    }
}
