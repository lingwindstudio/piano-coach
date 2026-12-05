import Foundation

/// One profile's practice settings for each piece (A32, R10.8, R14.7): `settings-<profile id>.json` beside the
/// profile's history, so the section, hands, mode, tempo, ladder, chunks, hands in turn, metronome and goal are
/// restored when the piece opens, after a restart too. Like the history, saves write a whole new file that
/// atomically replaces the old one, an unreadable file is renamed `….unreadable` (or `-N`) and never overwritten,
/// and before every read and write the directory is created and `protect` is applied to it.
public struct PracticeSettingsFile: Sendable {
    public static let version = 1

    public let url: URL
    private let protect: @Sendable (URL) throws -> Void

    public init(url: URL, protect: @escaping @Sendable (URL) throws -> Void = { _ in }) {
        self.url = url
        self.protect = protect
    }

    /// The saved settings by score id; none if there is no file yet.
    public func load() throws -> [String: PracticeSettings] {
        try prepare()
        guard FileManager.default.fileExists(atPath: url.path) else { return [:] }
        let data = try Data(contentsOf: url)
        do {
            return try Self.decode(data)
        } catch {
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

    public func save(_ pieces: [String: PracticeSettings]) throws {
        try prepare()
        #if os(iOS)
            try Self.encode(pieces).write(to: url, options: [.atomic, .completeFileProtection])
        #else
            try Self.encode(pieces).write(to: url, options: .atomic)
        #endif
    }

    public static func encode(_ pieces: [String: PracticeSettings]) throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.sortedKeys]
        return try encoder.encode(Contents(version: version, pieces: pieces))
    }

    /// The settings in `data`; throws `HistoryFileError.unreadable` if it is not a settings file of this version.
    /// A piece whose settings cannot be read is left out, so it opens with the defaults.
    public static func decode(_ data: Data) throws -> [String: PracticeSettings] {
        guard let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
            (object["version"] as? NSNumber)?.intValue == version,
            let pieces = object["pieces"] as? [String: Any]
        else {
            throw HistoryFileError.unreadable
        }
        var result: [String: PracticeSettings] = [:]
        for (scoreId, value) in pieces {
            guard JSONSerialization.isValidJSONObject(value),
                let piece = try? JSONSerialization.data(withJSONObject: value),
                let settings = try? JSONDecoder().decode(PracticeSettings.self, from: piece)
            else { continue }
            result[scoreId] = settings
        }
        return result
    }

    private struct Contents: Encodable {
        var version: Int
        var pieces: [String: PracticeSettings]
    }

    private var directory: URL { url.deletingLastPathComponent() }

    private func prepare() throws {
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            try protect(directory)
        } catch {
            throw HistoryFileError.unprotected(reason: error.localizedDescription)
        }
    }
}
