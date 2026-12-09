import Foundation

/// The clef a note reading prompt is written on (docs/ux.md "Note reading drill").
public enum DrillClef: String, Sendable, Codable {
    case treble, bass
}

/// A written note: `step` is C…B, `alter` −1 flat, 0 natural, +1 sharp.
public struct DrillNote: Hashable, Sendable {
    public static let steps: [Character] = ["C", "D", "E", "F", "G", "A", "B"]
    private static let semitones = [0, 2, 4, 5, 7, 9, 11]

    public let step: Character
    public let alter: Int
    public let octave: Int

    public init(_ step: Character, _ alter: Int = 0, _ octave: Int) {
        precondition(Self.steps.contains(step) && (-1...1).contains(alter))
        self.step = step
        self.alter = alter
        self.octave = octave
    }

    private var stepIndex: Int { Self.steps.firstIndex(of: step)! }

    public var midi: Int { 12 * (octave + 1) + Self.semitones[stepIndex] + alter }

    /// Position on the staff: one per line or space.
    public var diatonic: Int { 7 * octave + stepIndex }

    /// "C4", "F#4", "Bb3".
    public var name: String { "\(step)\(alter > 0 ? "#" : alter < 0 ? "b" : "")\(octave)" }

    public static func natural(_ diatonic: Int) -> DrillNote {
        let octave = Int((Double(diatonic) / 7).rounded(.down))
        return DrillNote(steps[diatonic - 7 * octave], 0, octave)
    }

    /// "C4" → C4; nil when it is not a note name.
    public static func parse(_ name: String) -> DrillNote? {
        let chars = Array(name)
        guard chars.count >= 2, steps.contains(chars[0]) else { return nil }
        var alter = 0
        var rest = chars.dropFirst()
        if rest.first == "#" {
            alter = 1
            rest = rest.dropFirst()
        } else if rest.first == "b" {
            alter = -1
            rest = rest.dropFirst()
        }
        guard let octave = Int(String(rest)), (0...9).contains(octave) else { return nil }
        return DrillNote(chars[0], alter, octave)
    }

    /// The name of any played key, spelt with sharps: 64 → "E4", 61 → "C#4".
    public static func name(ofKey midi: Int) -> String {
        let names = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"]
        let octave = Int((Double(midi) / 12).rounded(.down)) - 1
        return names[midi - 12 * (octave + 1)] + "\(octave)"
    }
}

/// One thing to read and play: a note or a chord on one clef.
public struct DrillPrompt: Hashable, Sendable {
    public let clef: DrillClef
    /// Lowest first.
    public let notes: [DrillNote]

    public init(_ clef: DrillClef, _ notes: [DrillNote]) {
        precondition(!notes.isEmpty)
        self.clef = clef
        self.notes = notes.sorted { $0.midi < $1.midi }
    }

    public var pitches: Set<Int> { Set(notes.map(\.midi)) }

    /// "C4", or a chord low to high "C4 E4 G4"; what misses are counted by.
    public var label: String { notes.map(\.name).joined(separator: " ") }

    /// Unique within the drill: C4 on the treble clef is not C4 on the bass clef.
    public var id: String { "\(clef.rawValue):\(label)" }

    public var isChord: Bool { notes.count > 1 }
}

/// The five levels; each adds to the notes of the levels before it (docs/ux.md "Note reading drill").
public enum DrillLevels {
    public static let max = 5
    public static let names = ["Treble", "Bass", "Ledger lines", "Accidentals", "Chords"]

    public static func clamp(_ level: Int) -> Int { Swift.min(Swift.max(level, 1), max) }

    public static func name(_ level: Int) -> String { names[clamp(level) - 1] }

    private static func naturals(_ from: String, _ to: String) -> [DrillNote] {
        (DrillNote.parse(from)!.diatonic...DrillNote.parse(to)!.diatonic).map(DrillNote.natural)
    }

    private static let treble = naturals("C4", "G5")
    private static let bass = naturals("F2", "C4")
    private static let trebleLedger = naturals("A5", "C6")
    private static let bassLedger = naturals("C2", "E2")

    private static func singles(_ clef: DrillClef, _ notes: [DrillNote]) -> [DrillPrompt] {
        notes.map { DrillPrompt(clef, [$0]) }
    }

    private static let level1 = singles(.treble, treble)
    private static let level2 = singles(.bass, bass)
    private static let level3 = singles(.treble, trebleLedger) + singles(.bass, bassLedger)

    /// Each natural of levels 1–3 a semitone up with a sharp or down with a flat, when that is a black key.
    private static let level4 = (level1 + level2 + level3).flatMap { prompt in
        let note = prompt.notes[0]
        return [1, -1].map { DrillNote(note.step, $0, note.octave) }.filter { isBlack($0.midi) }
            .map { DrillPrompt(prompt.clef, [$0]) }
    }

    /// Seconds to octaves and root-position triads from each clef's naturals, at most an octave wide.
    private static let level5 = [(DrillClef.treble, treble + trebleLedger), (.bass, bassLedger + bass)].flatMap {
        clef, notes in
        let steps = Set(notes.map(\.diatonic))
        let sorted = steps.sorted()
        let dyads = [2, 3, 4, 5, 7].flatMap { gap in sorted.filter { steps.contains($0 + gap) }.map { [$0, $0 + gap] } }
        let triads = sorted.filter { steps.contains($0 + 2) && steps.contains($0 + 4) }.map { [$0, $0 + 2, $0 + 4] }
        return (dyads + triads).map { DrillPrompt(clef, $0.map(DrillNote.natural)) }
    }

    private static let added = [level1, level2, level3, level4, level5]

    /// What `level` adds.
    public static func new(at level: Int) -> [DrillPrompt] { added[clamp(level) - 1] }

    /// Everything up to and including `level`.
    public static func upTo(_ level: Int) -> [DrillPrompt] { added.prefix(clamp(level)).flatMap { $0 } }

    public static func isBlack(_ midi: Int) -> Bool { [1, 3, 6, 8, 10].contains(((midi % 12) + 12) % 12) }
}

/// A small seeded generator (SplitMix64), so a set is repeatable in tests and UI tests.
public struct DrillRandom: RandomNumberGenerator, Sendable {
    private var state: UInt64

    public init(seed: UInt64) { state = seed }

    public mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

/// What a played key did to the open prompt.
public enum DrillAnswer: Equatable, Sendable {
    /// No prompt is on screen, or the set is over.
    case ignored
    /// A note of the chord; the rest are still to come.
    case partial
    /// A key that is not in the prompt; the prompt stays open.
    case wrong(played: Int)
    /// The prompt is answered; `levelChange` is +1, −1 or 0.
    case right(prompt: DrillPrompt, responseMs: Int64, firstTry: Bool, levelChange: Int)
}

/// One one-minute note reading set (docs/ux.md "Note reading drill"): chooses prompts, grades the keys played
/// and adapts the level. Deterministic for a given seed; times are the caller's clock in ms.
///
/// `next()` chooses a prompt; it is not on screen until `shown(at:)`, once it has been engraved. Keys are ignored
/// until then, the response time runs from then, and the first prompt shown starts the minute, so engraving never
/// takes time from the set.
public struct NoteDrill: Sendable {
    public static let setMs: Int64 = 60_000
    public static let streakUp = 5
    public static let recent = 4
    public static let missesDown = 2

    public let startLevel: Int
    public let setMs: Int64
    public private(set) var level: Int
    /// The prompt chosen; it is on screen once `isShown`.
    public private(set) var prompt: DrillPrompt?
    public private(set) var isShown = false
    public private(set) var answered = 0
    public private(set) var rightFirstTry = 0
    public private(set) var misses: [String: Int] = [:]

    private var random: DrillRandom
    private let weakNotes: [String: Int]
    private var startedAtMs: Int64?
    private var shownAtMs: Int64 = 0
    /// Prompts chosen so far; the current one is number `count`.
    private var count = 0
    private var previous: String?
    private var missedThis = false
    private var down: Set<Int> = []
    /// First-try outcomes since the level last changed.
    private var outcomes: [Bool] = []
    private var times: [Int64] = []

    /// A missed prompt to bring back: shown from prompt number `from` and by `by`, at most three prompts after
    /// the one it was missed on. At most one is added per prompt, each with its own deadline, and the earliest
    /// deadline is served first, so every one comes back in time however many misses overlap.
    private struct Recall: Sendable {
        let prompt: DrillPrompt
        let from: Int
        let by: Int
    }

    private var recalls: [String: Recall] = [:]

    /// `weakNotes` are earlier misses per `DrillPrompt.label`; those notes come up more often.
    public init(
        startLevel: Int = 1, seed: UInt64 = UInt64.random(in: 0...UInt64.max), weakNotes: [String: Int] = [:],
        setMs: Int64 = NoteDrill.setMs
    ) {
        self.startLevel = DrillLevels.clamp(startLevel)
        level = self.startLevel
        random = DrillRandom(seed: seed)
        self.weakNotes = weakNotes
        self.setMs = setMs
    }

    /// Answers in a row right at the first try since the level last changed.
    public var streak: Int { outcomes.reversed().prefix { $0 }.count }

    public var hasStarted: Bool { startedAtMs != nil }

    public func isOver(at nowMs: Int64) -> Bool { startedAtMs.map { nowMs - $0 >= setMs } ?? false }

    public func remainingMs(at nowMs: Int64) -> Int64 {
        startedAtMs.map { Swift.max(0, setMs - (nowMs - $0)) } ?? setMs
    }

    /// Chooses the next prompt, not yet on screen; nil once the set is over.
    public mutating func next(at nowMs: Int64) -> DrillPrompt? {
        isShown = false
        down = []
        missedThis = false
        if isOver(at: nowMs) {
            prompt = nil
            return nil
        }
        count += 1
        let due = recalls.values.filter { $0.from <= count && $0.prompt.id != previous }.min { $0.by < $1.by }
        let chosen = due?.prompt ?? choose()
        // Shown again, however it was chosen: that is its coming back.
        recalls[chosen.id] = nil
        prompt = chosen
        previous = chosen.id
        return chosen
    }

    /// The chosen prompt is on screen; the first one starts the minute.
    public mutating func shown(at nowMs: Int64) {
        guard prompt != nil, !isShown else { return }
        if startedAtMs == nil { startedAtMs = nowMs }
        isShown = true
        shownAtMs = nowMs
    }

    private mutating func choose() -> DrillPrompt {
        let pool = level > 1 && Bool.random(using: &random) ? DrillLevels.new(at: level) : DrillLevels.upTo(level)
        let candidates = pool.filter { $0.id != previous }
        let weights = candidates.map { 1 + 2 * Double((weakNotes[$0.label] ?? 0) + (misses[$0.label] ?? 0)) }
        var r = Double.random(in: 0..<weights.reduce(0, +), using: &random)
        for (index, weight) in weights.enumerated() {
            r -= weight
            if r < 0 { return candidates[index] }
        }
        return candidates[candidates.count - 1]
    }

    /// A key went down.
    public mutating func played(_ pitch: Int, at nowMs: Int64) -> DrillAnswer {
        guard let prompt, isShown, !isOver(at: nowMs) else { return .ignored }
        guard prompt.pitches.contains(pitch) else {
            missedThis = true
            return .wrong(played: pitch)
        }
        down.insert(pitch)
        guard down.isSuperset(of: prompt.pitches) else { return .partial }
        return answer(prompt, at: nowMs)
    }

    /// A key came up: a chord needs all its notes down together.
    public mutating func released(_ pitch: Int) {
        down.remove(pitch)
    }

    private mutating func answer(_ prompt: DrillPrompt, at nowMs: Int64) -> DrillAnswer {
        self.prompt = nil
        isShown = false
        answered += 1
        let responseMs = nowMs - shownAtMs
        times.append(responseMs)
        let first = !missedThis
        if first {
            rightFirstTry += 1
        } else {
            misses[prompt.label, default: 0] += 1
            recalls[prompt.id] = Recall(
                prompt: prompt, from: count + 2 + Int.random(in: 0...1, using: &random), by: count + 3)
        }
        outcomes.append(first)
        var change = 0
        if streak >= Self.streakUp && level < DrillLevels.max {
            change = 1
        } else if outcomes.suffix(Self.recent).filter({ !$0 }).count >= Self.missesDown && level > 1 {
            change = -1
        }
        if change != 0 {
            level += change
            outcomes = []
        }
        return .right(prompt: prompt, responseMs: responseMs, firstTry: first, levelChange: change)
    }

    /// The set as saved; a prompt still open does not count.
    public func record(finishedAtMs: Int64) -> DrillRecord {
        DrillRecord(
            finishedAtMs: finishedAtMs, answered: answered, rightFirstTry: rightFirstTry,
            medianMs: Self.median(times), startLevel: startLevel, endLevel: level, misses: misses)
    }

    public static func median(_ values: [Int64]) -> Int64? {
        guard !values.isEmpty else { return nil }
        let sorted = values.sorted()
        let middle = sorted.count / 2
        return sorted.count % 2 == 1 ? sorted[middle] : (sorted[middle - 1] + sorted[middle]) / 2
    }
}

/// MEI for one prompt: one clef, one whole note or chord, no time signature or bar line, for Verovio.
public enum DrillNotation {
    /// The xml:id of the prompt's `index`th note, lowest first, so the screen can tint it.
    public static func noteId(_ index: Int) -> String { "drill-n\(index)" }

    public static func mei(_ prompt: DrillPrompt) -> String {
        let clef = prompt.clef == .treble ? #"clef.shape="G" clef.line="2""# : #"clef.shape="F" clef.line="4""#
        let notes = prompt.notes.enumerated().map { index, note in
            let accid = note.alter > 0 ? #" accid="s""# : note.alter < 0 ? #" accid="f""# : ""
            let dur = prompt.isChord ? "" : #" dur="1""#
            return
                #"<note xml:id="\#(noteId(index))" pname="\#(note.step.lowercased())" oct="\#(note.octave)"\#(accid)\#(dur)/>"#
        }
        let body = prompt.isChord ? #"<chord xml:id="drill-chord" dur="1">\#(notes.joined())</chord>"# : notes[0]
        return """
            <?xml version="1.0" encoding="UTF-8"?>
            <mei xmlns="http://www.music-encoding.org/ns/mei" meiversion="5.0"><music><body><mdiv><score>
            <scoreDef><staffGrp><staffDef n="1" lines="5" \(clef)/></staffGrp></scoreDef>
            <section><measure n="1" right="invis"><staff n="1"><layer n="1">\(body)</layer></staff></measure></section>
            </score></mdiv></body></music></mei>

            """
    }
}
