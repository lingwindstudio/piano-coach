import Foundation

/// A profile's takes of one piece as JSON (version 1). Each event is `[t, "on"|"off"|"pedal"|"cursor", value]`, an
/// "on" with its velocity as a fourth item.
public enum TakeFile {
    public static let version = 1

    public static func encode(_ takes: [Take]) throws -> Data {
        let list: [[String: Any]] = takes.map { t in
            [
                "id": t.id, "scoreId": t.scoreId, "recordedAt": t.recordedAtMs, "hands": t.hands.rawValue,
                "section": t.section.map { ["from": $0.from, "to": $0.to, "fromOccurrence": $0.fromOccurrence] }
                    as Any? ?? NSNull(),
                "tempoPercent": t.tempoPercent as Any? ?? NSNull(), "accuracy": t.accuracy, "kept": t.kept,
                "events": t.events.map { e -> [Any] in
                    e.kind == .on
                        ? [e.timeMs, e.kind.rawValue, e.value, e.velocity] : [e.timeMs, e.kind.rawValue, e.value]
                },
            ]
        }
        return try JSONSerialization.data(withJSONObject: ["version": version, "takes": list], options: [.sortedKeys])
    }

    /// The takes in `data`, newest first; a take that is not well formed (`Takes.isValid`) or repeats an id is left
    /// out. Throws `HistoryFileError.unreadable` if it is not a takes file of this version.
    public static func decode(_ data: Data) throws -> [Take] {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            int(object["version"]) == version, let list = object["takes"] as? [Any]
        else { throw HistoryFileError.unreadable }
        var takes: [Take] = []
        for item in list {
            if let take = take(item), Takes.isValid(take), !takes.contains(where: { $0.id == take.id }) {
                takes.append(take)
            }
        }
        return Takes.newestFirst(takes)
    }

    /// A JSON number that is a whole number.
    private static func int64(_ value: Any?) -> Int64? {
        guard let n = value as? NSNumber else { return nil }
        let d = n.doubleValue
        guard d.rounded() == d, abs(d) < 9.0e15 else { return nil }
        return Int64(d)
    }

    private static func int(_ value: Any?) -> Int? { int64(value).flatMap { Int(exactly: $0) } }

    private static func take(_ value: Any) -> Take? {
        guard let o = value as? [String: Any], let id = o["id"] as? String, let scoreId = o["scoreId"] as? String,
            let at = int64(o["recordedAt"]), let handsName = o["hands"] as? String,
            let hands = HandSelection(rawValue: handsName), let accuracyNumber = o["accuracy"] as? NSNumber,
            let kept = o["kept"] as? Bool, let items = o["events"] as? [Any]
        else { return nil }
        var section: Section?
        if let s = o["section"] as? [String: Any] {
            guard let from = int(s["from"]), let to = int(s["to"]), let occurrence = int(s["fromOccurrence"]),
                occurrence >= 1
            else { return nil }
            section = Section(from: from, to: to, fromOccurrence: occurrence)
        } else if !(o["section"] == nil || o["section"] is NSNull) {
            return nil
        }
        var tempo: Int?
        if let raw = o["tempoPercent"], !(raw is NSNull) {
            guard let t = int(raw) else { return nil }
            tempo = t
        }
        var events: [TakeEvent] = []
        events.reserveCapacity(items.count)
        for item in items {
            guard let e = item as? [Any], e.count >= 3, let time = int64(e[0]), let name = e[1] as? String,
                let kind = TakeEvent.Kind(rawValue: name), let value = int(e[2])
            else { return nil }
            if kind == .on {
                guard e.count == 4, let velocity = int(e[3]) else { return nil }
                events.append(TakeEvent(time, kind, value, velocity: velocity))
            } else {
                guard e.count == 3 else { return nil }
                events.append(TakeEvent(time, kind, value))
            }
        }
        return Take(
            id: id, scoreId: scoreId, recordedAtMs: at, hands: hands, section: section, tempoPercent: tempo,
            accuracy: accuracyNumber.doubleValue, kept: kept, events: events)
    }
}

/// A take as a Standard MIDI File (docs/ux.md "Record and compare"): format 0, one track, 1000 ticks per quarter at
/// 60 bpm so one tick is one millisecond, as recorded (no shortened gaps), notes and pedal on channel 1.
public enum TakeMidiFile {
    public static func write(_ take: Take) -> Data {
        var track: [UInt8] = [0x00, 0xFF, 0x51, 0x03, 0x0F, 0x42, 0x40]
        var last: Int64 = 0
        for e in take.events {
            let message: [UInt8]
            switch e.kind {
            case .on: message = [0x90, UInt8(e.value & 0x7F), UInt8(e.velocity & 0x7F)]
            case .off: message = [0x80, UInt8(e.value & 0x7F), 0x40]
            case .pedal: message = [0xB0, 64, UInt8(e.value & 0x7F)]
            case .cursor: continue
            }
            let time = max(e.timeMs, last)
            writeVarLength(&track, time - last)
            last = time
            track += message
        }
        track += [0x00, 0xFF, 0x2F, 0x00]
        var file: [UInt8] = Array("MThd".utf8) + [0, 0, 0, 6, 0, 0, 0, 1, 0x03, 0xE8] + Array("MTrk".utf8)
        let n = UInt32(track.count)
        file += [UInt8(n >> 24 & 0xFF), UInt8(n >> 16 & 0xFF), UInt8(n >> 8 & 0xFF), UInt8(n & 0xFF)]
        return Data(file + track)
    }

    /// "<piece> <yyyy-mm-dd hh.mm>.mid" in `timeZone`, with characters a file name cannot have replaced.
    public static func fileName(pieceTitle: String, recordedAtMs: Int64, timeZone: TimeZone = .current) -> String {
        let invalid = Set("/\\:*?\"<>|")
        var title = String(
            pieceTitle.map { c in
                invalid.contains(c) || c.unicodeScalars.contains { $0.properties.generalCategory == .control } ? "_" : c
            }
        )
        .trimmingCharacters(in: .whitespaces)
        while title.hasSuffix(".") { title.removeLast() }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = timeZone
        let c = calendar.dateComponents(
            [.year, .month, .day, .hour, .minute], from: Date(timeIntervalSince1970: Double(recordedAtMs) / 1000))
        func two(_ v: Int?) -> String { String(format: "%02d", v ?? 0) }
        let stamp =
            "\(String(format: "%04d", c.year ?? 0))-\(two(c.month))-\(two(c.day)) \(two(c.hour)).\(two(c.minute))"
        return "\(title.isEmpty ? "Take" : title) \(stamp).mid"
    }

    private static func writeVarLength(_ bytes: inout [UInt8], _ value: Int64) {
        var v = value
        var buffer: [UInt8] = [UInt8(v & 0x7F)]
        v >>= 7
        while v > 0 {
            buffer.append(UInt8(v & 0x7F) | 0x80)
            v >>= 7
        }
        bytes += buffer.reversed()
    }
}

/// A piece's takes after a load or change. `setAsideAs` names the file an unreadable one was moved to, on the call
/// that moved it.
public struct TakeState: Sendable, Equatable {
    public var takes: [Take]
    public var setAsideAs: String?

    public init(takes: [Take], setAsideAs: String? = nil) {
        self.takes = takes
        self.setAsideAs = setAsideAs
    }
}

public enum TakeStoreError: Error, Equatable {
    /// The profile is being or has been deleted; nothing was read or saved.
    case profileDeleted
    /// Only `Takes.maxKept` takes of a piece can be kept.
    case tooManyKept
    /// The take is not well formed.
    case invalidTake
}

/// A profile's takes (P17), one file per piece in its `takes-<profile id>` folder beside its history. Each change
/// reads the file as it is then, applies to it and replaces it whole atomically; a file that is not a takes file is
/// moved aside (`….unreadable`), and one that cannot be read now is an error and never written over. Before every
/// read and write the folder is created and `protect` is applied to it.
public struct TakeFolder: Sendable {
    public let directory: URL
    private let protect: @Sendable (URL) throws -> Void

    public init(directory: URL, protect: @escaping @Sendable (URL) throws -> Void = { _ in }) {
        self.directory = directory
        self.protect = protect
    }

    /// The file with the takes of the piece `scoreId`: a stable 128-bit hash of the id, so any id makes a file name.
    public func url(for scoreId: String) -> URL {
        var a: UInt64 = 0xcbf2_9ce4_8422_2325
        var b: UInt64 = 0x6c62_272e_07bb_0142
        for byte in scoreId.utf8 {
            a = (a ^ UInt64(byte)) &* 0x0000_0100_0000_01B3
            b = (b ^ UInt64(byte)) &* 0x0000_0100_0000_01B3
        }
        return directory.appending(path: String(format: "%016llx%016llx.json", a, b))
    }

    public func load(_ scoreId: String) throws -> TakeState {
        try update(scoreId, nil)
    }

    /// Reads the piece's takes and, if `change` is given, writes what it returns.
    public func update(_ scoreId: String, _ change: (([Take]) throws -> [Take])?) throws -> TakeState {
        try prepare()
        let url = url(for: scoreId)
        var takes: [Take] = []
        var setAside: String?
        if FileManager.default.fileExists(atPath: url.path) {
            let data = try Data(contentsOf: url)
            do {
                takes = try TakeFile.decode(data).filter { $0.scoreId == scoreId }
            } catch {
                let existing = Set((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? [])
                let aside = HistoryFile.asideName(for: url.lastPathComponent, existing: existing)
                do {
                    try FileManager.default.moveItem(at: url, to: directory.appending(path: aside))
                } catch {
                    throw HistoryFileError.unreadable
                }
                setAside = aside
            }
        }
        guard let change else { return TakeState(takes: takes, setAsideAs: setAside) }
        let changed = try change(takes)
        let data = try TakeFile.encode(changed)
        #if os(iOS)
            try data.write(to: url, options: [.atomic, .completeFileProtection])
        #else
            try data.write(to: url, options: .atomic)
        #endif
        return TakeState(takes: changed, setAsideAs: setAside)
    }

    private func prepare() throws {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try protect(directory)
        } catch {
            throw HistoryFileError.unprotected(reason: error.localizedDescription)
        }
    }
}

/// Every profile's takes, read and changed off the main actor one operation at a time, in order (docs/ux.md "Record
/// and compare"). Once a profile is being deleted nothing is read or written for it, an operation under way finishes
/// before its files are removed, and one queued meanwhile is refused, so a deleted profile's takes never come back.
@MainActor
public final class TakesLedger {
    public typealias Change = @Sendable ([Take]) throws -> [Take]
    public typealias Update = @Sendable (_ profileId: String, _ scoreId: String, _ change: Change?) throws -> TakeState

    private let update: Update
    private var forgotten: Set<String> = []
    private var last: Task<Void, Never>?

    public init(update: @escaping Update) {
        self.update = update
    }

    /// Reads and writes `folder(profileId)`.
    public convenience init(folder: @escaping @Sendable (String) -> TakeFolder) {
        self.init(update: { profileId, scoreId, change in try folder(profileId).update(scoreId, change) })
    }

    public func load(profileId: String, scoreId: String) async throws -> TakeState {
        try await run(profileId, scoreId, nil)
    }

    /// Adds a sealed take, then keeps only what `Takes.retain` keeps.
    public func add(_ take: Take, profileId: String) async throws -> TakeState {
        guard Takes.isValid(take) else { throw TakeStoreError.invalidTake }
        return try await run(profileId, take.scoreId) { takes in
            Takes.retain(takes.filter { $0.id != take.id } + [take])
        }
    }

    /// Keeps a take, or lets it go with the recent ones; keeping one more than `Takes.maxKept` throws `tooManyKept`.
    public func setKept(_ kept: Bool, id: String, profileId: String, scoreId: String) async throws -> TakeState {
        try await run(profileId, scoreId) { takes in
            if kept, takes.contains(where: { $0.id == id && !$0.kept }), !Takes.canKeep(takes) {
                throw TakeStoreError.tooManyKept
            }
            return Takes.retain(takes.map { $0.id == id ? Self.with($0, kept: kept) : $0 })
        }
    }

    public func delete(id: String, profileId: String, scoreId: String) async throws -> TakeState {
        try await run(profileId, scoreId) { takes in takes.filter { $0.id != id } }
    }

    /// Waits for every operation queued so far, e.g. a take still saving when the piece is closed.
    public func settle() async {
        await last?.value
    }

    /// Deletes a profile with `delete`: nothing is read or written for it from now on, and an operation already under
    /// way finishes before `delete` runs. If `delete` throws, the profile's takes can be used again.
    public func deleting<T: Sendable>(profileId: String, _ delete: @MainActor () async throws -> T) async throws -> T {
        let wasRetired = forgotten.contains(profileId)
        forgotten.insert(profileId)
        await last?.value
        do {
            return try await delete()
        } catch {
            if !wasRetired { forgotten.remove(profileId) }
            throw error
        }
    }

    private nonisolated static func with(_ take: Take, kept: Bool) -> Take {
        var t = take
        t.kept = kept
        return t
    }

    private func run(_ profileId: String, _ scoreId: String, _ change: Change?) async throws -> TakeState {
        guard !forgotten.contains(profileId) else { throw TakeStoreError.profileDeleted }
        let previous = last
        let update = update
        let task = Task { () -> Result<TakeState, Error> in
            await previous?.value
            guard !self.forgotten.contains(profileId) else { return .failure(TakeStoreError.profileDeleted) }
            return await Task.detached(priority: .userInitiated) {
                Result { try update(profileId, scoreId, change) }
            }.value
        }
        last = Task { _ = await task.value }
        return try await task.value.get()
    }
}
