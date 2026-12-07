/// A note to start or stop, or the sustain pedal, on a `NoteOutput`.

/// The demo's position in a `PlaybackSchedule` and the notes it has sounded. Platform-free so the
/// pause/resume and seek behaviour is tested with a fake output; `DemoPlayer` only applies the actions.
public enum NoteAction: Sendable, Hashable {
    case on(pitch: UInt8, velocity: UInt8)
    case off(pitch: UInt8)
    /// Sustain (CC64) down or up.
    case pedal(down: Bool)
}
public struct DemoCursor: Sendable {
    public let schedule: PlaybackSchedule
    /// Where play starts and ends: the whole piece, or a section's span.
    public let startMs: Double
    public let endMs: Double
    public private(set) var positionMs: Double
    public private(set) var sounding: Set<UInt8> = []
    /// Whether the output was told the pedal is down.
    public private(set) var pedalDown = false

    private enum Change: Sendable {
        case off(UInt8)
        case pedal(down: Bool)
        case on(UInt8, velocity: UInt8)

        /// At one moment: releases, then the pedal (lifted before pressed), then attacks, so repeated
        /// pitches re-strike and a pedal change does not catch the notes it should clear.
        var rank: Int {
            switch self {
            case .off: 0
            case .pedal(let down): down ? 2 : 1
            case .on: 3
            }
        }
    }

    private struct Cue: Sendable {
        var timeMs: Double
        var change: Change
    }

    private let cues: [Cue]
    private var nextCue = 0
    /// The pedal as the cues played so far leave it, restored on `resume`.
    private var scorePedalDown = false

    /// `span` limits play to part of the piece (a section): notes starting outside it do not sound.
    public init(schedule: PlaybackSchedule, span: Range<Double>? = nil) {
        self.schedule = schedule
        startMs = span?.lowerBound ?? 0
        endMs = span?.upperBound ?? schedule.durationMs
        positionMs = startMs
        let notes = schedule.notes.filter { span?.contains($0.startMs) ?? true }.flatMap { note in
            [
                Cue(timeMs: note.startMs, change: .on(note.pitch, velocity: note.velocity)),
                Cue(timeMs: note.endMs, change: .off(note.pitch)),
            ]
        }
        let pedals = schedule.pedals.filter { pedal in span.map { pedal.timeMs < $0.upperBound } ?? true }.map {
            Cue(timeMs: $0.timeMs, change: .pedal(down: $0.down))
        }
        let cues = (notes + pedals).enumerated()
            .sorted {
                ($0.element.timeMs, $0.element.change.rank, $0.offset) < (
                    $1.element.timeMs, $1.element.change.rank, $1.offset
                )
            }
            .map(\.element)
        self.cues = cues
        nextCue = cues.firstIndex { $0.timeMs >= startMs } ?? cues.count
        scorePedalDown = cues[..<nextCue].reduce(false) { down, cue in
            if case .pedal(let pressed) = cue.change { pressed } else { down }
        }
    }

    public var isAtEnd: Bool { positionMs >= endMs }

    /// Moves forward to `ms`, no further than the end, returning the note changes due on the way.
    public mutating func advance(to ms: Double) -> [NoteAction] {
        positionMs = min(max(positionMs, ms), endMs)
        var actions: [NoteAction] = []
        while nextCue < cues.count, cues[nextCue].timeMs <= positionMs {
            switch cues[nextCue].change {
            case .on(let pitch, let velocity):
                actions.append(.on(pitch: pitch, velocity: velocity))
                sounding.insert(pitch)
            case .off(let pitch):
                if sounding.remove(pitch) != nil { actions.append(.off(pitch: pitch)) }
            case .pedal(let down):
                scorePedalDown = down
                actions += setPedal(down)
            }
            nextCue += 1
        }
        return actions
    }

    /// Releases everything sounding, then lifts the pedal; the position is kept.
    public mutating func silence() -> [NoteAction] {
        defer { sounding.removeAll() }
        return sounding.sorted().map { .off(pitch: $0) } + (pedalDown ? setPedal(false) : [])
    }

    private mutating func setPedal(_ down: Bool) -> [NoteAction] {
        // A bounce lifts and presses at one moment, so both are sent even though the state ends the same.
        pedalDown = down
        return [.pedal(down: down)]
    }

    /// Presses the pedal again if the score holds it here, then strikes again the notes that are held at
    /// the current position, e.g. after a pause.
    /// Notes starting exactly here are struck again only if `advance` already played their onset;
    /// otherwise the next `advance` plays them, so they never sound twice.
    public mutating func resume() -> [NoteAction] {
        let onsetPlayed = cues[..<nextCue].contains {
            if case .on = $0.change { $0.timeMs == positionMs } else { false }
        }
        let held = schedule.notes.filter {
            $0.startMs >= startMs && $0.endMs > positionMs
                && ($0.startMs < positionMs || (onsetPlayed && $0.startMs == positionMs))
        }
        var actions: [NoteAction] = scorePedalDown && !pedalDown ? setPedal(true) : []
        for note in held where !sounding.contains(note.pitch) {
            actions.append(.on(pitch: note.pitch, velocity: note.velocity))
            sounding.insert(note.pitch)
        }
        return actions
    }

    /// Jumps to `ms`, releasing what was sounding.
    public mutating func seek(to ms: Double) -> [NoteAction] {
        let actions = silence()
        positionMs = ms
        nextCue = cues.firstIndex { $0.timeMs >= ms } ?? cues.count
        scorePedalDown = false
        for cue in cues[..<nextCue] {
            if case .pedal(let down) = cue.change { scorePedalDown = down }
        }
        return actions
    }
}
