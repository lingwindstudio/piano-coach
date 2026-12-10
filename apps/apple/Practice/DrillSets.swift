import Foundation

/// One finished note reading or finding keys set, as saved for its profile. `misses` counts per `DrillPrompt.label`.
public struct DrillRecord: Equatable, Sendable {
    public var finishedAtMs: Int64
    public var answered: Int
    public var rightFirstTry: Int
    /// nil when nothing was answered.
    public var medianMs: Int64?
    public var startLevel: Int
    public var endLevel: Int
    public var misses: [String: Int]

    public init(
        finishedAtMs: Int64, answered: Int, rightFirstTry: Int, medianMs: Int64?, startLevel: Int, endLevel: Int,
        misses: [String: Int] = [:]
    ) {
        self.finishedAtMs = finishedAtMs
        self.answered = answered
        self.rightFirstTry = rightFirstTry
        self.medianMs = medianMs
        self.startLevel = startLevel
        self.endLevel = endLevel
        self.misses = misses
    }

    /// Right at the first try out of answered, rounded; 0 when nothing was answered.
    public var accuracyPercent: Int {
        answered == 0 ? 0 : Int((100 * Double(rightFirstTry) / Double(answered)).rounded())
    }

    /// The notes missed most, most first, then by name.
    public func mostMissed(_ limit: Int = 3) -> [(label: String, count: Int)] {
        misses.filter { $0.value > 0 }.sorted { $0.value != $1.value ? $0.value > $1.value : $0.key < $1.key }
            .prefix(limit).map { ($0.key, $0.value) }
    }

    /// "1.4 s"; "–" when nothing was answered.
    public var medianText: String {
        guard let medianMs else { return "–" }
        return String(format: "%.1f s", Double(medianMs) / 1000)
    }

    /// The Home card's line for the last set: "92 % · 1.4 s · Bass".
    public var summaryLine: String { summaryLine(.notes) }

    /// The line for the last set of kind's drill: "95 % · 1.1 s · Naturals".
    public func summaryLine(_ kind: DrillKind) -> String {
        "\(accuracyPercent) % · \(medianText) · \(kind.name(endLevel))"
    }

    /// The level the profile's next set starts at: where its last set ended, else 1.
    public static func startLevel(after sets: [DrillRecord], kind: DrillKind = .notes) -> Int {
        sets.max { $0.finishedAtMs < $1.finishedAtMs }.map { kind.clamp($0.endLevel) } ?? 1
    }

    /// The sets whose misses still weigh on the next set.
    public static let recentSets = 5

    /// Earlier misses of a profile per note, so they come back more in the next set.
    public static func weakNotes(_ sets: [DrillRecord]) -> [String: Int] {
        var all: [String: Int] = [:]
        for set in sets.sorted(by: { $0.finishedAtMs > $1.finishedAtMs }).prefix(recentSets) {
            all.merge(set.misses, uniquingKeysWith: +)
        }
        return all
    }
}

/// `drills-<profile id>.json` (or `keys-<profile id>.json` for finding keys): every set of one drill of one profile, newest first, in the same format as
/// Android's. Like the history and the practice settings, saves replace the whole file atomically, an unreadable
/// file is renamed `….unreadable` (or `-N`) and never written over, and before every read and write the directory
/// is created and `protect` is applied to it.
public struct DrillSetsFile: Sendable {
    public static let version = 1

    public let url: URL
    public let kind: DrillKind
    private let protect: @Sendable (URL) throws -> Void

    public init(url: URL, kind: DrillKind = .notes, protect: @escaping @Sendable (URL) throws -> Void = { _ in }) {
        self.url = url
        self.kind = kind
        self.protect = protect
    }

    /// The saved sets, newest first; none if there is no file yet. Throws `HistoryFileError.setAside` after
    /// moving a file that is not a drills file out of the way, or another error when it cannot be read now.
    public func load() throws -> [DrillRecord] {
        try prepare()
        guard FileManager.default.fileExists(atPath: url.path) else { return [] }
        let data = try Data(contentsOf: url)
        do {
            return try Self.decode(data, kind: kind)
        } catch {
            let directory = url.deletingLastPathComponent()
            let existing = Set((try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? [])
            let aside = HistoryFile.asideName(for: url.lastPathComponent, existing: existing)
            do {
                try FileManager.default.moveItem(at: url, to: directory.appending(path: aside))
            } catch {
                throw HistoryFileError.unreadable
            }
            throw HistoryFileError.setAside(keptAs: aside)
        }
    }

    public func save(_ sets: [DrillRecord]) throws {
        try prepare()
        #if os(iOS)
            try Self.encode(sets).write(to: url, options: [.atomic, .completeFileProtection])
        #else
            try Self.encode(sets).write(to: url, options: .atomic)
        #endif
    }

    public static func encode(_ sets: [DrillRecord]) throws -> Data {
        let json: [String: Any] = [
            "version": version,
            "sets": sets.sorted { $0.finishedAtMs > $1.finishedAtMs }.map { set -> [String: Any] in
                [
                    "finishedAt": set.finishedAtMs, "answered": set.answered, "rightFirstTry": set.rightFirstTry,
                    "medianMs": set.medianMs.map { $0 as Any } ?? NSNull(), "startLevel": set.startLevel,
                    "endLevel": set.endLevel, "misses": set.misses,
                ]
            },
        ]
        return try JSONSerialization.data(withJSONObject: json, options: [.sortedKeys])
    }

    /// The sets in `data`, newest first; throws `HistoryFileError.unreadable` if it is not a drills file of this
    /// version. A set that cannot be read is left out.
    public static func decode(_ data: Data, kind: DrillKind = .notes) throws -> [DrillRecord] {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            (object["version"] as? NSNumber)?.intValue == version, let sets = object["sets"] as? [Any]
        else { throw HistoryFileError.unreadable }
        return sets.compactMap { Self.record($0, kind: kind) }.sorted { $0.finishedAtMs > $1.finishedAtMs }
    }

    private static func record(_ value: Any, kind: DrillKind) -> DrillRecord? {
        guard let o = value as? [String: Any] else { return nil }
        func int(_ key: String) -> Int? { (o[key] as? NSNumber)?.intValue }
        let levels = 1...kind.max
        guard let finished = (o["finishedAt"] as? NSNumber)?.int64Value, let answered = int("answered"),
            let right = int("rightFirstTry"), let start = int("startLevel"), let end = int("endLevel"),
            answered >= 0, (0...answered).contains(right), levels.contains(start), levels.contains(end)
        else { return nil }
        let median: Int64?
        if o["medianMs"] == nil || o["medianMs"] is NSNull {
            median = nil
        } else if let n = o["medianMs"] as? NSNumber {
            median = n.int64Value
        } else {
            return nil
        }
        var misses: [String: Int] = [:]
        for (label, count) in o["misses"] as? [String: Any] ?? [:] {
            if let n = (count as? NSNumber)?.intValue, n > 0 { misses[label] = n }
        }
        return DrillRecord(
            finishedAtMs: finished, answered: answered, rightFirstTry: right, medianMs: median, startLevel: start,
            endLevel: end, misses: misses)
    }

    private func prepare() throws {
        do {
            try FileManager.default.createDirectory(
                at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
            try protect(url.deletingLastPathComponent())
        } catch {
            throw HistoryFileError.unprotected(reason: error.localizedDescription)
        }
    }
}

/// Each profile's sets of one drill in memory, read from and written to its `drills-<id>.json` (A36) or `keys-<id>.json` (A37). Reads and
/// writes run off the main actor; writes one at a time, in order. The same rules as `PracticeSettingsLedger`:
/// - A set finished while the profile's file is still being read is added to what the read brings back.
/// - A read that fails is tried again (on the next `load` or set). Until one succeeds, new sets are kept in
///   memory and not written, so the unread file is never written over.
/// - Once a profile is being deleted nothing is written for it, a write under way finishes before the files are
///   removed, and a set finished meanwhile is dropped, so a deleted profile's file never comes back.
@MainActor
public final class DrillSetsLedger {
    public enum Problem: Equatable, Sendable {
        /// The file was not a drills file; it was kept under this name and the profile starts again.
        case setAside(keptAs: String)
        /// The file could not be read; new sets are kept and saved once it can be.
        case unreadable
        case saveFailed(String)
    }

    public typealias Read = @Sendable (String) async throws -> [DrillRecord]
    public typealias Write = @Sendable (String, [DrillRecord]) async throws -> Void

    public var onChange: (() -> Void)?
    public var onProblem: ((Problem) -> Void)?

    private var sets: [String: [DrillRecord]] = [:]
    private var loaded: Set<String> = []
    private var reading: [String: Task<Void, Never>] = [:]
    /// Profiles with sets not yet written because their file has not been read.
    private var unsaved: Set<String> = []
    private var forgotten: Set<String> = []
    private var lastWrite: Task<Void, Never>?
    private let read: Read
    private let write: Write

    public init(read: @escaping Read, write: @escaping Write) {
        self.read = read
        self.write = write
    }

    /// Reads and writes `file(profileId)` off the main actor.
    public convenience init(file: @escaping @Sendable (String) -> DrillSetsFile) {
        self.init(
            read: { id in try await Task.detached(priority: .userInitiated) { try file(id).load() }.value },
            write: { id, sets in try await Task.detached(priority: .utility) { try file(id).save(sets) }.value })
    }

    /// The profile's sets known so far, newest first.
    public func sets(profileId: String) -> [DrillRecord] { sets[profileId] ?? [] }

    /// Whether the profile's file has been read (or found missing).
    public func isLoaded(_ profileId: String) -> Bool { loaded.contains(profileId) }

    /// The level a new set starts at; nil until the profile's file has been read, so a failed read never starts
    /// a set as if there were no history.
    public func startLevel(_ profileId: String, kind: DrillKind) -> Int? {
        loaded.contains(profileId) ? DrillRecord.startLevel(after: sets(profileId: profileId), kind: kind) : nil
    }

    /// Reads the profile's file unless it has been read; a read in progress is awaited, a failed one tried again.
    public func load(_ profileId: String) async {
        await startRead(profileId)?.value
    }

    /// Adds a finished set; dropped for a profile that is being or has been deleted.
    public func add(_ record: DrillRecord, profileId: String) {
        guard !forgotten.contains(profileId) else { return }
        sets[profileId, default: []].insert(record, at: 0)
        sets[profileId]?.sort { $0.finishedAtMs > $1.finishedAtMs }
        onChange?()
        if loaded.contains(profileId) {
            save(profileId)
        } else {
            unsaved.insert(profileId)
            startRead(profileId)
        }
    }

    @discardableResult
    private func startRead(_ profileId: String) -> Task<Void, Never>? {
        guard !loaded.contains(profileId), !forgotten.contains(profileId) else { return nil }
        if let running = reading[profileId] { return running }
        let read = read
        let task = Task {
            let result: Result<[DrillRecord], Error>
            do {
                result = .success(try await read(profileId))
            } catch {
                result = .failure(error)
            }
            self.finishRead(profileId, result)
        }
        reading[profileId] = task
        return task
    }

    private func finishRead(_ profileId: String, _ result: Result<[DrillRecord], Error>) {
        reading[profileId] = nil
        guard !forgotten.contains(profileId) else { return }
        let saved: [DrillRecord]
        switch result {
        case .success(let read):
            saved = read
        case .failure(HistoryFileError.setAside(let keptAs)):
            saved = []
            onProblem?(.setAside(keptAs: keptAs))
        case .failure:
            // Not marked read: the next load or set tries again; until then nothing is written.
            onProblem?(.unreadable)
            return
        }
        loaded.insert(profileId)
        let added = sets[profileId] ?? []
        sets[profileId] = (added + saved).sorted { $0.finishedAtMs > $1.finishedAtMs }
        onChange?()
        if unsaved.remove(profileId) != nil {
            save(profileId)
        }
    }

    private func save(_ profileId: String) {
        let all = sets[profileId] ?? []
        let previous = lastWrite
        let write = write
        lastWrite = Task {
            await previous?.value
            guard !self.forgotten.contains(profileId) else { return }
            do {
                try await write(profileId, all)
            } catch {
                self.onProblem?(.saveFailed(error.localizedDescription))
            }
        }
    }

    /// Deletes a profile with `delete`: nothing is written for it from now on, and a write already under way
    /// finishes before `delete` runs. If `delete` throws, the profile keeps its sets and is read and written again;
    /// if it succeeds, its sets are dropped and its file is never written again.
    public func deleting<T: Sendable>(profileId: String, _ delete: @MainActor () async throws -> T) async throws -> T {
        let wasRetired = forgotten.contains(profileId)
        forgotten.insert(profileId)
        await lastWrite?.value
        let result: T
        do {
            result = try await delete()
        } catch {
            if !wasRetired { reinstate(profileId) }
            throw error
        }
        unsaved.remove(profileId)
        sets[profileId] = nil
        onChange?()
        return result
    }

    private func reinstate(_ profileId: String) {
        forgotten.remove(profileId)
        if loaded.contains(profileId) {
            save(profileId)
        } else if unsaved.contains(profileId) {
            startRead(profileId)
        }
    }

    /// Waits for the reads and writes started so far.
    public func settle() async {
        for task in reading.values {
            await task.value
        }
        await lastWrite?.value
    }
}
