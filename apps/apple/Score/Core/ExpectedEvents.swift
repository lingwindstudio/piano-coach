import Foundation
import Practice

#if canImport(FoundationXML)
    import FoundationXML
#endif

/// One entry of Verovio's `renderToTimemap` output.
public struct TimemapEntry: Sendable, Decodable, Equatable {
    public var qstamp: Double
    public var tstamp: Double
    public var on: [String]?
    public var off: [String]?
    public var measureOn: String?
    public var tempo: Double?

    public static func decode(_ json: Data) throws -> [TimemapEntry] {
        try JSONDecoder().decode([TimemapEntry].self, from: json)
    }
}

/// What the expected-event rules need from Verovio's MEI export: staff and measure of every note,
/// measure numbers, and which notes end a tie. A cross-staff note (or chord) is written in its voice's
/// `<staff>` with `@staff` naming the staff it is drawn on, which is the staff MusicXML gives it.
public struct MEIIndex: Sendable {
    public private(set) var staffOfNote: [String: Int] = [:]
    public private(set) var measureOfNote: [String: Int] = [:]
    public private(set) var measureNumberByID: [String: Int] = [:]
    public private(set) var tieEnds: Set<String> = []
    /// Notes drawn as grace notes (`@grace` on the note or its chord); never a principal's note.
    public private(set) var graceNotes: Set<String> = []
    /// Tie start note id -> tie end note id.
    public private(set) var tieTargets: [String: String] = [:]
    /// Written meter length in quarter notes of each measure number, from the meter in force.
    public private(set) var meterQuartersOfMeasure: [Int: Double] = [:]
    /// Measure ids in document order: index k is the k-th written MusicXML measure.
    public private(set) var measureIDs: [String] = []
    /// Staff numbers of the first `scoreDef`, in order (Verovio numbers staves across all parts).
    public private(set) var staffOrder: [Int] = []
    /// 0-based position of each note's `<measure>` among all `<measure>` elements of the MEI.
    public private(set) var measureOrdinalOfNote: [String: Int] = [:]
    /// Quarter notes per beat (`@tstamp` unit) of each measure id, from the meter in force (1 without one).
    public private(set) var beatQuartersOfMeasureID: [String: Double] = [:]
    /// Pedal and dynamic marks in document order, for playback only (pedal is never graded).
    public private(set) var controls: [MEIControl] = []
    /// MEI `@artic` values (`stacc`, `acc`, …) of each note, its own and its chord's.
    public private(set) var articulationsOfNote: [String: Set<String>] = [:]

    public init(mei: Data) throws {
        let delegate = Delegate()
        let parser = XMLParser(data: mei)
        parser.delegate = delegate
        guard parser.parse() else {
            throw parser.parserError ?? CocoaError(.fileReadCorruptFile)
        }
        self = delegate.index
    }

    fileprivate init() {}

    private final class Delegate: NSObject, XMLParserDelegate {
        var index = MEIIndex()
        private var staff: Int?
        /// `@staff` of the enclosing chord, for a chord drawn on another staff.
        private var chordStaff: Int?
        private var chordGrace = false
        private var measure: Int?
        /// `<measure>` elements started so far.
        private var measures = 0
        private var meterQuarters: Double?
        private var beatQuarters = 1.0
        private var measureID: String?
        private var scoreDefs = 0
        private var inFirstScoreDef = false
        private var noteID: String?
        private var chordNotes: [String] = []
        private var chordArtics: Set<String> = []
        /// The `<dynam>` being read and its text so far.
        private var dynam: MEIControl?
        private var dynamVelocity: UInt8?
        private var dynamText = ""
        private var inNote = false

        func parser(
            _ parser: XMLParser,
            didStartElement name: String,
            namespaceURI: String?,
            qualifiedName: String?,
            attributes: [String: String]
        ) {
            let id = attributes["xml:id"]
            switch name {
            case "measure":
                measures += 1
                measure = attributes["n"].flatMap(Int.init)
                measureID = id
                if let id {
                    index.measureIDs.append(id)
                    index.beatQuartersOfMeasureID[id] = beatQuarters
                    if let measure { index.measureNumberByID[id] = measure }
                }
                if let measure, let meterQuarters, index.meterQuartersOfMeasure[measure] == nil {
                    index.meterQuartersOfMeasure[measure] = meterQuarters
                }
            case "meterSig":
                setMeter(count: attributes["count"], unit: attributes["unit"])
            case "scoreDef", "staffDef":
                if name == "scoreDef" {
                    scoreDefs += 1
                    inFirstScoreDef = scoreDefs == 1
                } else if inFirstScoreDef {
                    index.staffOrder.append(attributes["n"].flatMap(Int.init) ?? 0)
                }
                setMeter(count: attributes["meter.count"], unit: attributes["meter.unit"])
            case "staff":
                staff = attributes["n"].flatMap(Int.init)
            case "chord":
                chordStaff = attributes["staff"].flatMap(Int.init)
                chordGrace = attributes["grace"] != nil
                chordNotes = []
                chordArtics = Self.artics(attributes["artic"])
            case "note":
                inNote = true
                noteID = id
                if let id {
                    index.staffOfNote[id] = attributes["staff"].flatMap(Int.init) ?? chordStaff ?? staff
                    index.measureOfNote[id] = measure
                    if measures > 0 { index.measureOrdinalOfNote[id] = measures - 1 }
                    if chordGrace || attributes["grace"] != nil { index.graceNotes.insert(id) }
                    chordNotes.append(id)
                    addArtics(Self.artics(attributes["artic"]), to: id)
                }
            case "artic":
                let artics = Self.artics(attributes["artic"])
                if inNote {
                    if let noteID { addArtics(artics, to: noteID) }
                } else {
                    chordArtics.formUnion(artics)
                }
            case "pedal", "dynam":
                guard let measureID else { break }
                let control = MEIControl(
                    kind: .dynamic(velocity: 0), measureID: measureID,
                    tstamp: attributes["tstamp"].flatMap(Double.init),
                    startID: attributes["startid"].map(Self.reference),
                    staff: attributes["staff"].flatMap { Int($0.split(separator: " ").first ?? "") })
                if name == "dynam" {
                    dynam = control
                    dynamText = ""
                    dynamVelocity = attributes["val"].flatMap(Double.init).map(Self.velocity)
                } else if let direction = attributes["dir"].flatMap(MEIControl.Pedal.init(rawValue:)) {
                    var pedal = control
                    pedal.kind = .pedal(direction)
                    index.controls.append(pedal)
                }
            case "tie":
                if let start = attributes["startid"].map(Self.reference),
                    let end = attributes["endid"].map(Self.reference)
                {
                    index.tieEnds.insert(end)
                    index.tieTargets[start] = end
                }
            default:
                break
            }
        }

        /// A meter inside a measure changes that measure too.
        private func setMeter(count: String?, unit: String?) {
            guard let count = count.flatMap(Double.init), let unit = unit.flatMap(Double.init), count > 0, unit > 0
            else { return }
            meterQuarters = count * 4 / unit
            beatQuarters = 4 / unit
            if let measure {
                index.meterQuartersOfMeasure[measure] = meterQuarters
            }
            if let measureID {
                index.beatQuartersOfMeasureID[measureID] = beatQuarters
            }
        }

        private func addArtics(_ artics: Set<String>, to note: String) {
            guard !artics.isEmpty else { return }
            index.articulationsOfNote[note, default: []].formUnion(artics)
        }

        func parser(_ parser: XMLParser, foundCharacters string: String) {
            if dynam != nil { dynamText += string }
        }

        func parser(_ parser: XMLParser, didEndElement name: String, namespaceURI: String?, qualifiedName: String?) {
            if name == "staff" {
                staff = nil
            } else if name == "note" {
                inNote = false
                noteID = nil
            } else if name == "chord" {
                for note in chordNotes { addArtics(chordArtics, to: note) }
                chordNotes = []
                chordArtics = []
                chordStaff = nil
                chordGrace = false
            } else if name == "scoreDef" {
                inFirstScoreDef = false
            } else if name == "dynam", var control = dynam {
                dynam = nil
                // Without `@val`, the marking's text if it is a level (pp, mf, …); sf and the like are not.
                guard let velocity = dynamVelocity ?? MEIControl.velocity(ofMarking: dynamText) else { return }
                control.kind = .dynamic(velocity: velocity)
                index.controls.append(control)
            }
        }

        private static func artics(_ value: String?) -> Set<String> {
            Set((value ?? "").split(separator: " ").map(String.init))
        }

        private static func velocity(_ value: Double) -> UInt8 {
            UInt8(min(127, max(1, value.rounded())))
        }

        private static func reference(_ value: String) -> String {
            value.hasPrefix("#") ? String(value.dropFirst()) : value
        }
    }
}

/// A pedal or dynamic mark from the MEI, placed at a beat of a measure (`@tstamp`) or on a note (`@startid`).
public struct MEIControl: Sendable, Equatable {
    public enum Pedal: String, Sendable {
        /// `bounce`: lifted and pressed again at once (a pedal change).
        case down, up, bounce
    }

    public enum Kind: Sendable, Equatable {
        case pedal(Pedal)
        /// A written level as a MIDI velocity.
        case dynamic(velocity: UInt8)
    }

    public var kind: Kind
    public var measureID: String
    /// 1 = the measure's first beat, in the meter's beat unit.
    public var tstamp: Double?
    public var startID: String?
    public var staff: Int?

    /// Velocities of written levels; pp 33 is Verovio's `@val` for MusicXML's pp (`<sound dynamics="36.67"/>`).
    static let levels: [String: UInt8] = [
        "pppp": 20, "ppp": 26, "pp": 33, "p": 49, "mp": 64, "mf": 80, "f": 96, "ff": 112, "fff": 120, "ffff": 127,
    ]

    static func velocity(ofMarking text: String) -> UInt8? {
        levels[text.trimmingCharacters(in: .whitespacesAndNewlines)]
    }
}

/// Builds the ordered expected events for a hand selection (rule R1).
public enum ExpectedEventBuilder {
    public static func build(
        timemap: [TimemapEntry],
        mei: MEIIndex,
        pitches: [String: UInt8],
        hands: HandSelection
    ) -> [ExpectedEvent] {
        var measureStart: [Int: Double] = [:]
        for entry in timemap {
            if let id = entry.measureOn, let number = mei.measureNumberByID[id], measureStart[number] == nil {
                measureStart[number] = entry.qstamp
            }
        }
        var events: [ExpectedEvent] = []
        for entry in timemap {
            let ids = (entry.on ?? []).filter { id in
                guard let staff = mei.staffOfNote[id], hands.staves.contains(staff) else { return false }
                return !mei.tieEnds.contains(id) && pitches[id] != nil
            }
            guard let first = ids.first, let measure = mei.measureOfNote[first] else { continue }
            let start = measureStart[measure] ?? entry.qstamp
            events.append(
                ExpectedEvent(
                    quarter: entry.qstamp,
                    timeMs: entry.tstamp,
                    measure: measure,
                    beat: entry.qstamp - start + 1,
                    pitches: ids.compactMap { pitches[$0] },
                    noteIDs: ids
                )
            )
        }
        return events
    }
}

/// Links R8 events (performance order) to Verovio's drawn notes, which follow the written order: a
/// repeated measure's events reuse the same note ids. A port of the Windows `ScoreTimeline`.
public enum PerformanceNoteIDs {
    public static func resolve(
        _ events: [PerformanceEvent],
        score: PerformanceScore,
        timemap: [TimemapEntry],
        mei: MEIIndex,
        pitches: [String: UInt8]
    ) -> [ExpectedEvent] {
        let measureIndex = Dictionary(
            mei.measureIDs.enumerated().map { ($1, $0) }, uniquingKeysWith: { first, _ in first })
        struct Drawn {
            var staff: Int
            var id: String
            var seq: Int
        }
        struct Key: Hashable {
            var measure: Int
            var offset: Int
            var pitch: UInt8
        }
        // Drawn notes by (written measure, quarter offset in it, pitch); Verovio does not expand repeats.
        var drawn: [Key: [Drawn]] = [:]
        var seq = 0
        var index = -1
        var start = 0.0
        let ordered = timemap.enumerated().sorted { ($0.element.qstamp, $0.offset) < ($1.element.qstamp, $1.offset) }
        for entry in ordered.map(\.element) {
            if let id = entry.measureOn {
                index = measureIndex[id] ?? -1
                start = entry.qstamp
            }
            // R8 events carry their grace notes as a pitch set, so a principal never links to a grace glyph,
            // even one of the same pitch at the principal's written offset.
            for id in entry.on ?? [] where !mei.tieEnds.contains(id) && !mei.graceNotes.contains(id) {
                guard let pitch = pitches[id] else { continue }
                drawn[Key(measure: index, offset: offsetKey(entry.qstamp - start), pitch: pitch), default: []]
                    .append(Drawn(staff: mei.staffOfNote[id] ?? 0, id: id, seq: seq))
                seq += 1
            }
        }

        func verovioStaff(_ local: Int) -> Int {
            let before = score.partStaves.prefix(score.pianoPart).reduce(0, +)
            let k = before + local - 1
            return score.partStaves.reduce(0, +) == mei.staffOrder.count && k >= 0 && k < mei.staffOrder.count
                ? mei.staffOrder[k] : 0
        }
        let staffKnown = verovioStaff(1) != 0
        let exact: [(staves: Set<Int>, found: [UInt8: [Drawn]])] = events.map { e in
            let staves = Set(e.staves.map(verovioStaff))
            var found: [UInt8: [Drawn]] = [:]
            for pitch in e.event.pitches {
                found[pitch] = (drawn[Key(measure: e.measureIndex, offset: offsetKey(e.offset), pitch: pitch)] ?? [])
                    .filter { !staffKnown || staves.contains($0.staff) }
            }
            return (staves, found)
        }
        var used = Set(exact.flatMap { $0.found.values.flatMap { $0.map(\.id) } })

        // Verovio plays on-beat grace notes before their principal, so the principal's timemap onset can
        // come a little later than its written offset: take the nearest unused drawn note of that pitch up
        // to half a quarter later (or 1/32 earlier, for written durations that do not quite add up, as in
        // irregular cadenza runs), or, after grace notes (which Verovio may play for longer), up to the next
        // written onset of that pitch in the measure. Each written note gets its fallback once, in written order, and
        // reserves it; repeat occurrences reuse it.
        struct FallbackKey: Hashable {
            var measure: Int
            var offset: Int
            var pitch: UInt8
            var staves: [Int]
        }
        let late = offsetKey(0.5)
        let early = offsetKey(1.0 / 32)
        var fallback: [FallbackKey: [Drawn]] = [:]
        let writtenOrder = events.indices.sorted {
            (events[$0].measureIndex, offsetKey(events[$0].offset), $0)
                < (events[$1].measureIndex, offsetKey(events[$1].offset), $1)
        }
        for (n, i) in writtenOrder.enumerated() {
            let e = events[i]
            let staves = exact[i].staves.sorted()
            let offset = offsetKey(e.offset)
            for pitch in e.event.pitches where exact[i].found[pitch]?.isEmpty ?? true {
                var limit = offset + late
                if !e.event.graces.isEmpty {
                    // Up to the next written onset of this pitch: Verovio can delay the principal past the
                    // other hand's next notes (K545 m23, Nocturne in C# minor m6).
                    let next = writtenOrder[(n + 1)...].lazy.map { events[$0] }
                        .first {
                            $0.measureIndex != e.measureIndex
                                || (offsetKey($0.offset) > offset && $0.event.pitches.contains(pitch))
                        }
                    limit =
                        next.flatMap { $0.measureIndex == e.measureIndex ? offsetKey($0.offset) - 1 : nil }
                        ?? offset + offsetKey(4)
                }
                let key = FallbackKey(measure: e.measureIndex, offset: offset, pitch: pitch, staves: staves)
                guard fallback[key] == nil else { continue }
                let candidates = drawn.filter {
                    $0.key.measure == e.measureIndex && $0.key.pitch == pitch && $0.key.offset >= offset - early
                        && $0.key.offset <= max(limit, offset + late)
                }
                .sorted { abs($0.key.offset - offset) < abs($1.key.offset - offset) }
                var pick: [Drawn] = []
                for (_, notes) in candidates {
                    let free = notes.filter {
                        !used.contains($0.id) && (!staffKnown || exact[i].staves.contains($0.staff))
                    }
                    let byStaff = Dictionary(grouping: free, by: \.staff).values.compactMap {
                        $0.min { $0.seq < $1.seq }
                    }
                    if !byStaff.isEmpty {
                        pick = byStaff
                        break
                    }
                }
                used.formUnion(pick.map(\.id))
                fallback[key] = pick
            }
        }

        return events.enumerated().map { i, e in
            let staves = exact[i].staves.sorted()
            let offset = offsetKey(e.offset)
            var event = e.event
            event.noteIDs = e.event.pitches.flatMap { pitch in
                let found = exact[i].found[pitch] ?? []
                return found.isEmpty
                    ? fallback[FallbackKey(measure: e.measureIndex, offset: offset, pitch: pitch, staves: staves)] ?? []
                    : found
            }
            .sorted { $0.seq < $1.seq }
            .map(\.id)
            return event
        }
    }

    private static func offsetKey(_ quarters: Double) -> Int { Int((quarters * 10000).rounded(.toNearestOrEven)) }
}
