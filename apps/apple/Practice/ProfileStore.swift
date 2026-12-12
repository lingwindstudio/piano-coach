import Foundation

/// `profiles.json` plus one `history-<id>.json`, one `settings-<id>.json` (practice settings per piece) and one
/// `drills-<id>.json` (note reading sets), one `keys-<id>.json` (finding keys sets) and one `takes-<id>` folder (recorded
/// passes, `TakeFolder`) per profile, in the app-private history directory (never uploaded or
/// synced). Every write replaces a whole file atomically.
///
/// The first load with profiles creates the default profile. If there is a history from before profiles
/// (`history.json`), it is copied whole into the default profile's file (unless that file already exists,
/// so a newer history is never replaced by the old one) before the profiles list is written, and only then
/// renamed to `history.json.migrated`, so a load cut short copies it again and nothing is lost.
///
/// An unreadable profiles list stays in place until the list rebuilt from the history files has replaced
/// it, so recovery cut short is repeated. A deleted profile's history is renamed `deleted-<id>.json`
/// before the list is written, so recovery never brings it back, and removed afterwards (or at the next load).
public struct ProfileStore: Sendable {
    /// The new list after `delete`, and why the deleted history file is still on disk, if it is
    /// (it is removed at the next load and never comes back as a profile).
    public struct Deletion: Sendable, Equatable {
        public var profiles: [Profile]
        public var historyKept: String?
    }

    public struct State: Sendable, Equatable {
        public var profiles: [Profile]
        /// The name an unreadable profiles list was kept as; the list was rebuilt from the history files.
        public var setAsideAs: String?
        /// This load moved the history from before profiles into the default profile.
        public var migrated: Bool
    }

    public let directory: URL
    private let protect: @Sendable (URL) throws -> Void
    private let remove: @Sendable (URL) throws -> Void

    public init(directory: URL, protect: @escaping @Sendable (URL) throws -> Void = { _ in }) {
        self.init(directory: directory, protect: protect, remove: { try FileManager.default.removeItem(at: $0) })
    }

    init(
        directory: URL, protect: @escaping @Sendable (URL) throws -> Void,
        remove: @escaping @Sendable (URL) throws -> Void
    ) {
        self.directory = directory
        self.protect = protect
        self.remove = remove
    }

    public var profilesURL: URL { directory.appending(path: "profiles.json") }
    public var legacyHistoryURL: URL { directory.appending(path: "history.json") }

    public func historyURL(for id: String) -> URL {
        directory.appending(path: "history-\(id).json")
    }

    /// The profile's practice settings per piece (`PracticeSettingsFile`).
    public func settingsURL(for id: String) -> URL {
        directory.appending(path: "settings-\(id).json")
    }

    /// The profile's note reading sets (`DrillSetsFile`).
    public func drillsURL(for id: String) -> URL {
        directory.appending(path: "drills-\(id).json")
    }

    /// The profile's finding keys sets (DrillSetsFile), kept apart from note reading.
    public func keysURL(for id: String) -> URL {
        directory.appending(path: "keys-\(id).json")
    }

    /// The profile's takes, one file per piece (`TakeFolder`).
    public func takesURL(for id: String) -> URL {
        directory.appending(path: "takes-\(id)", directoryHint: .isDirectory)
    }

    func deletedHistoryURL(for id: String) -> URL {
        directory.appending(path: "deleted-\(id).json")
    }

    public func load() throws -> State {
        try prepare()
        let fm = FileManager.default
        sweepDeleted()
        if fm.fileExists(atPath: profilesURL.path) {
            // A file that cannot be read now (not one that is not a profiles list) is an error, not a reason to rebuild.
            let data = try Data(contentsOf: profilesURL)
            if let profiles = try? Profiles.decode(data) {
                sweepSettings(keeping: profiles)
                return State(profiles: profiles, setAsideAs: nil, migrated: false)
            }
            let recovered = try recover()
            let existing = Set(try fm.contentsOfDirectory(atPath: directory.path))
            let aside = directory.appending(
                path: HistoryFile.asideName(for: profilesURL.lastPathComponent, existing: existing))
            try fm.copyItem(at: profilesURL, to: aside)
            do {
                try write(recovered)
            } catch {
                try? fm.removeItem(at: aside)
                throw error
            }
            return State(profiles: recovered, setAsideAs: aside.lastPathComponent, migrated: false)
        }
        let migrated = fm.fileExists(atPath: legacyHistoryURL.path)
        if migrated {
            try copyLegacyHistory()
        }
        let list = [
            Profile(id: Profiles.defaultId, nickname: Profiles.defaultNickname, picture: Profiles.defaultPicture)
        ]
        try write(list)
        if migrated {
            // The copy is in place and listed; the old file is only a backup now.
            let backup = directory.appending(path: "history.json.migrated")
            try? fm.removeItem(at: backup)
            try? fm.moveItem(at: legacyHistoryURL, to: backup)
        }
        return State(profiles: list, setAsideAs: nil, migrated: migrated)
    }

    /// Copies the history from before profiles into the default profile's file, whole or not at all
    /// (through a temporary file), and only if that file does not exist yet: an existing one is either an
    /// earlier copy or newer than the old history.
    private func copyLegacyHistory() throws {
        let fm = FileManager.default
        let target = historyURL(for: Profiles.defaultId)
        guard !fm.fileExists(atPath: target.path) else { return }
        let temporary = directory.appending(path: "history.json.copying")
        try? fm.removeItem(at: temporary)
        try fm.copyItem(at: legacyHistoryURL, to: temporary)
        do {
            try fm.moveItem(at: temporary, to: target)
        } catch {
            try? fm.removeItem(at: temporary)
            throw error
        }
    }

    /// Removes histories of deleted profiles left behind when their removal failed.
    private func sweepDeleted() {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        for name in names where name.hasPrefix("deleted-") && name.hasSuffix(".json") {
            try? remove(directory.appending(path: name))
        }
    }

    /// Removes practice settings, drill sets and takes of profiles that are no longer listed (their removal at
    /// deletion failed).
    private func sweepSettings(keeping profiles: [Profile]) {
        let names = (try? FileManager.default.contentsOfDirectory(atPath: directory.path)) ?? []
        let kept = Set(
            profiles.flatMap {
                [settingsURL(for: $0.id), drillsURL(for: $0.id), keysURL(for: $0.id), takesURL(for: $0.id)].map(
                    \.lastPathComponent)
            })
        for name in names
        where
            ((name.hasPrefix("settings-") || name.hasPrefix("drills-") || name.hasPrefix("keys-"))
            && name.hasSuffix(".json") || name.hasPrefix("takes-"))
            && !kept.contains(name)
        {
            try? remove(directory.appending(path: name))
        }
    }

    /// Adds a profile and returns the new list and the profile.
    public func create(nickname: String, picture: String) throws -> (profiles: [Profile], created: Profile) {
        let id = UUID().uuidString.lowercased().replacingOccurrences(of: "-", with: "")
        let list = try Profiles.adding(to: current(), id: id, nickname: nickname, picture: picture)
        try write(list)
        return (list, list.last!)
    }

    public func change(id: String, nickname: String, picture: String) throws -> [Profile] {
        let list = try Profiles.changing(current(), id: id, nickname: nickname, picture: picture)
        try write(list)
        return list
    }

    /// Deletes a profile and its practice history. The history is renamed `deleted-<id>.json` first, so once
    /// the list is written the profile cannot come back, even if the file then cannot be removed. If the
    /// history cannot be renamed or the list cannot be written, nothing is deleted.
    public func delete(id: String) throws -> Deletion {
        let list = try Profiles.removing(current(), id: id)
        let fm = FileManager.default
        let history = historyURL(for: id)
        let deleted = deletedHistoryURL(for: id)
        let renamed = fm.fileExists(atPath: history.path)
        if renamed {
            try? remove(deleted)
            try fm.moveItem(at: history, to: deleted)
        }
        do {
            try write(list)
        } catch {
            if renamed { try? fm.moveItem(at: deleted, to: history) }
            throw error
        }
        // The profile's practice settings, drill sets and takes go too; one left behind is removed at the next load.
        for url in [settingsURL(for: id), drillsURL(for: id), keysURL(for: id), takesURL(for: id)]
        where fm.fileExists(atPath: url.path) {
            try? remove(url)
        }
        guard renamed else { return Deletion(profiles: list, historyKept: nil) }
        do {
            try remove(deleted)
            return Deletion(profiles: list, historyKept: nil)
        } catch {
            return Deletion(profiles: list, historyKept: error.localizedDescription)
        }
    }

    private func current() throws -> [Profile] {
        try prepare()
        return try Profiles.decode(Data(contentsOf: profilesURL))
    }

    private func write(_ list: [Profile]) throws {
        try prepare()
        #if os(iOS)
            try Profiles.encode(list).write(to: profilesURL, options: [.atomic, .completeFileProtection])
        #else
            try Profiles.encode(list).write(to: profilesURL, options: .atomic)
        #endif
    }

    /// Profiles for the history files still here, so an unreadable list hides nobody's sessions.
    private func recover() throws -> [Profile] {
        let names = try FileManager.default.contentsOfDirectory(atPath: directory.path)
        let prefix = "history-"
        let suffix = ".json"
        var ids: [String] = []
        for name in names where name.hasPrefix(prefix) && name.hasSuffix(suffix) {
            let id = String(name.dropFirst(prefix.count).dropLast(suffix.count))
            if id.range(of: "^[a-z0-9]{1,32}$", options: .regularExpression) != nil { ids.append(id) }
        }
        ids.sort()
        if let index = ids.firstIndex(of: Profiles.defaultId) { ids.insert(ids.remove(at: index), at: 0) }
        if ids.isEmpty { ids = [Profiles.defaultId] }
        return ids.prefix(Profiles.maxProfiles).enumerated().map { index, id in
            Profile(
                id: id, nickname: id == Profiles.defaultId ? Profiles.defaultNickname : "Player \(index + 1)",
                picture: Profiles.defaultPicture)
        }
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
