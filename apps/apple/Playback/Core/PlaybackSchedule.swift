import Practice
import ScoreCore

/// One note the demo plays, in score milliseconds at the written tempo.
public struct ScheduledNote: Sendable, Equatable {
    public var startMs: Double
    public var endMs: Double
    public var pitch: UInt8
    public var noteID: String
    /// From the written dynamics and accents.
    public var velocity: UInt8 = PlaybackSchedule.defaultVelocity
}

/// The sustain pedal going down or up, from the score's pedal marks (never graded).
public struct PedalChange: Sendable, Equatable {
    public var timeMs: Double
    public var down: Bool
}

/// Notes sounding from a moment on, for the follow-along highlight.
public struct HighlightFrame: Sendable, Equatable {
    public var timeMs: Double
    public var noteIDs: [String]
}

/// Where a measure starts, in score milliseconds at the written tempo.
public struct MeasureMark: Sendable, Equatable {
    public var timeMs: Double
    /// The MEI `measure` id.
    public var measureID: String
}

/// Demo playback plan built from the Verovio timemap. Tied notes sound once, for the whole tie, with
/// the velocity of the written dynamics and accents and the length of staccato; pedal marks become
/// sustain. Demo playback never counts as a pass (docs/domain.md, glossary).
public struct PlaybackSchedule: Sendable {
    /// Before the first dynamic mark (mf).
    public static let defaultVelocity: UInt8 = 80

    public private(set) var notes: [ScheduledNote] = []
    /// In time order; at one moment a lift comes before a press, so a pedal change catches the new notes only.
    public private(set) var pedals: [PedalChange] = []
    public private(set) var frames: [HighlightFrame] = []
    /// Measure starts in time order, including measures where nothing sounds.
    public private(set) var measures: [MeasureMark] = []
    public private(set) var durationMs: Double = 0

    public init(timemap: [TimemapEntry], mei: MEIIndex, pitches: [String: UInt8], hands: HandSelection = .both) {
        var onTime: [String: Double] = [:]
        var offTime: [String: Double] = [:]
        for entry in timemap {
            for id in entry.on ?? [] where onTime[id] == nil { onTime[id] = entry.tstamp }
            for id in entry.off ?? [] { offTime[id] = entry.tstamp }
            durationMs = max(durationMs, entry.tstamp)
            if let measure = entry.measureOn {
                measures.append(MeasureMark(timeMs: entry.tstamp, measureID: measure))
            }
            let visible = (entry.on ?? []).filter { id in mei.staffOfNote[id].map(hands.staves.contains) ?? false }
            if !visible.isEmpty {
                frames.append(HighlightFrame(timeMs: entry.tstamp, noteIDs: visible))
            }
        }
        let controls = Controls(timemap: timemap, mei: mei, onTime: onTime)
        let dynamics = controls.dynamics
        for (id, start) in onTime where !mei.tieEnds.contains(id) {
            guard let pitch = pitches[id], let staff = mei.staffOfNote[id], hands.staves.contains(staff) else {
                continue
            }
            var last = id
            var seen: Set<String> = [id]
            while let next = mei.tieTargets[last], seen.insert(next).inserted {
                last = next
            }
            let end = max(offTime[last] ?? offTime[id] ?? start, start)
            let artics = mei.articulationsOfNote[id] ?? []
            let length = Self.lengthFactors.compactMap { artics.contains($0.key) ? $0.value : nil }.min() ?? 1
            let accent = Self.accents.compactMap { artics.contains($0.key) ? $0.value : nil }.max() ?? 0
            let level = Int(dynamics.velocity(at: start, staff: staff) ?? Self.defaultVelocity)
            notes.append(
                ScheduledNote(
                    startMs: start, endMs: start + (end - start) * length, pitch: pitch, noteID: id,
                    velocity: UInt8(min(127, level + accent))))
        }
        notes.sort { ($0.startMs, $0.pitch) < ($1.startMs, $1.pitch) }
        pedals = controls.pedals
    }

    /// A schedule made of its parts, e.g. a take's (`TakePlayback`).
    public init(
        notes: [ScheduledNote], pedals: [PedalChange], frames: [HighlightFrame], measures: [MeasureMark],
        durationMs: Double
    ) {
        self.notes = notes.sorted { ($0.startMs, $0.pitch) < ($1.startMs, $1.pitch) }
        self.pedals = pedals
        self.frames = frames
        self.measures = measures
        self.durationMs = durationMs
    }

    /// Share of the written length a note sounds: staccato half, staccatissimo and spiccato a quarter.
    static let lengthFactors: [String: Double] = ["stacc": 0.5, "stacciss": 0.25, "spicc": 0.25]
    /// Velocity added by an accent or marcato.
    static let accents: [String: Int] = ["acc": 20, "marc": 30]

    /// Index of the last frame starting at or before `timeMs`.
    public func frameIndex(at timeMs: Double) -> Int? {
        Self.lastIndex(count: frames.count, atOrBefore: timeMs) { frames[$0].timeMs }
    }

    /// The measure being played at `timeMs`, from the playback position rather than the last note, so
    /// a silent measure or an opening rest is still current. `nil` before the first measure starts.
    public func measureID(at timeMs: Double) -> String? {
        Self.lastIndex(count: measures.count, atOrBefore: timeMs) { measures[$0].timeMs }.map { measures[$0].measureID }
    }

    private static func lastIndex(count: Int, atOrBefore timeMs: Double, time: (Int) -> Double) -> Int? {
        var low = 0
        var high = count - 1
        var found: Int?
        while low <= high {
            let mid = (low + high) / 2
            if time(mid) <= timeMs {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /// The time the demo plays for `section`, from the start of its first measure to the start of the measure
    /// after its last, in performance order like `Section.select` (R8.10): without repeats the measures
    /// between the two ends; with repeats from the `from` measure's chosen pass to the first `to` measure at or
    /// after it. `nil` when an end is not in the score.
    public func span(of section: Section, measureNumbers: [String: Int]) -> Range<Double>? {
        let numbers = measures.map { measureNumbers[$0.measureID] }
        let repeated = Set(numbers.compactMap { $0 }).count < numbers.compactMap { $0 }.count
        let first: Int
        let last: Int
        if !repeated && section.fromOccurrence == 1 {
            let inside = numbers.indices.filter { numbers[$0].map(section.contains(measure:)) ?? false }
            guard let low = inside.first, let high = inside.last else { return nil }
            first = low
            last = high
        } else {
            guard
                let start = numbers.indices.filter({ numbers[$0] == section.from }).dropFirst(
                    section.fromOccurrence - 1
                ).first,
                let end = numbers[start...].firstIndex(where: { $0 == section.to })
            else { return nil }
            first = start
            last = end
        }
        let endMs = last + 1 < measures.count ? measures[last + 1].timeMs : durationMs
        return measures[first].timeMs..<max(endMs, measures[first].timeMs)
    }

    /// What Listen plays for an optional section: the whole piece when none is chosen, the section's span,
    /// or nothing when a chosen section is never played in that order (never the whole piece instead).
    public func listenRange(of section: Section?, measureNumbers: [String: Int]) -> ListenRange {
        guard let section else { return .wholePiece }
        return span(of: section, measureNumbers: measureNumbers).map(ListenRange.section) ?? .unplayable
    }

    /// Notes already started and still held at `timeMs`, to re-sound them when playback resumes.
    public func notesSounding(at timeMs: Double) -> [ScheduledNote] {
        notes.filter { $0.startMs < timeMs && $0.endMs > timeMs }
    }
}

/// Places the MEI's pedal and dynamic marks on the timemap's clock, once per time their measure is played.
private struct Controls {
    var pedals: [PedalChange] = []
    var dynamics = Dynamics()

    init(timemap: [TimemapEntry], mei: MEIIndex, onTime: [String: Double]) {
        var tempos: [Double] = []
        var tempo = 120.0
        var starts: [String: [Int]] = [:]
        for (k, entry) in timemap.enumerated() {
            tempo = entry.tempo ?? tempo
            tempos.append(tempo)
            if let measure = entry.measureOn { starts[measure, default: []].append(k) }
        }
        /// Score milliseconds `quarters` after the timemap entry `k`, at the tempo in force there.
        func time(from k: Int, after quarters: Double) -> Double {
            let target = timemap[k].qstamp + quarters
            var j = k
            while j + 1 < timemap.count, timemap[j + 1].qstamp <= target + 1e-6 { j += 1 }
            let rest = target - timemap[j].qstamp
            return timemap[j].tstamp + (abs(rest) < 1e-6 ? 0 : rest * 60_000 / max(tempos[j], 1e-3))
        }
        var levels: [(timeMs: Double, staff: Int?, velocity: UInt8)] = []
        for control in mei.controls {
            var times: [Double] = []
            if let note = control.startID {
                times = onTime[note].map { [$0] } ?? []
            } else if let tstamp = control.tstamp {
                let beat = mei.beatQuartersOfMeasureID[control.measureID] ?? 1
                times = (starts[control.measureID] ?? []).map { time(from: $0, after: (tstamp - 1) * beat) }
            }
            for ms in times {
                switch control.kind {
                case .pedal(.down): pedals.append(PedalChange(timeMs: ms, down: true))
                case .pedal(.up): pedals.append(PedalChange(timeMs: ms, down: false))
                case .pedal(.bounce):
                    pedals.append(PedalChange(timeMs: ms, down: false))
                    pedals.append(PedalChange(timeMs: ms, down: true))
                case .dynamic(let velocity): levels.append((ms, control.staff, velocity))
                }
            }
        }
        // Stable: a lift sorts before a press at the same moment, and a bounce stays up-then-down.
        pedals = pedals.enumerated()
            .sorted {
                ($0.element.timeMs, $0.element.down ? 1 : 0, $0.offset) < (
                    $1.element.timeMs, $1.element.down ? 1 : 0, $1.offset
                )
            }
            .map(\.element)
        dynamics = Dynamics(levels)
    }
}

/// Written levels by time. A mark applies from its moment on to every staff; where marks on several
/// staves share a moment, each staff takes its own.
struct Dynamics {
    private var moments: [(timeMs: Double, byStaff: [Int?: UInt8], first: UInt8)] = []

    init() {}

    init(_ levels: [(timeMs: Double, staff: Int?, velocity: UInt8)]) {
        for level in levels.sorted(by: { $0.timeMs < $1.timeMs }) {
            if let last = moments.last, abs(last.timeMs - level.timeMs) <= Self.toleranceMs {
                if moments[moments.count - 1].byStaff[level.staff] == nil {
                    moments[moments.count - 1].byStaff[level.staff] = level.velocity
                }
            } else {
                moments.append((level.timeMs, [level.staff: level.velocity], level.velocity))
            }
        }
    }

    /// Timemap times are whole milliseconds; a mark this close to a note's onset is on it.
    static let toleranceMs = 1.0

    func velocity(at timeMs: Double, staff: Int) -> UInt8? {
        guard let k = moments.lastIndex(where: { $0.timeMs <= timeMs + Self.toleranceMs }) else { return nil }
        return moments[k].byStaff[staff] ?? moments[k].first
    }
}

/// What Listen plays: see `PlaybackSchedule.listenRange(of:measureNumbers:)`.
public enum ListenRange: Equatable, Sendable {
    case wholePiece
    case section(Range<Double>)
    case unplayable

    /// The span to give `DemoCursor`; `nil` (the whole piece) only when no section was chosen.
    public var span: Range<Double>? {
        switch self {
        case .wholePiece: nil
        case .section(let span): span
        case .unplayable: 0..<0
        }
    }
}
