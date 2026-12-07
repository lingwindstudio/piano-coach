import Foundation

/// Each profile's practice settings for each piece in memory, read from and written to the profile's settings
/// file (A32, R10.8, R14.7). Reads and writes run off the main actor; writes one at a time, in order.
///
/// Mode and goal are not kept per piece (as Android AN31): they are the same for every piece and profile while
/// the app runs, and a piece's saved entry holds their defaults, which are ignored when read.
///
/// Two rules keep a change from being lost:
/// - An edit made while the profile's file is still being read wins over what the read brings back.
/// - A read that fails is tried again (on the next `load` or edit). Until one succeeds, edits are kept in memory
///   and not written, so the unread file is never written over; `onProblem` says so each time, and the first
///   successful read writes them.
@MainActor
public final class PracticeSettingsLedger {
    public enum Problem: Equatable, Sendable {
        /// The file was not a settings file; it was kept under this name and the profile starts again.
        case setAside(keptAs: String)
        /// The file could not be read; edits are kept and saved once it can be.
        case unreadable
        case saveFailed(String)
    }

    public typealias Read = @Sendable (String) async throws -> [String: PracticeSettings]
    public typealias Write = @Sendable (String, [String: PracticeSettings]) async throws -> Void

    /// Called after the settings change (an edit or a finished read).
    public var onChange: (() -> Void)?
    public var onProblem: ((Problem) -> Void)?

    private struct Key: Hashable {
        let profileId: String
        let scoreId: String
    }

    private var settings: [Key: PracticeSettings] = [:]
    private var mode = PracticeSettings().mode
    private var goal = PracticeSettings().goal
    private var loaded: Set<String> = []
    private var reading: [String: Task<Void, Never>] = [:]
    /// Profiles with edits not yet written because their file has not been read.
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
    public convenience init(file: @escaping @Sendable (String) -> PracticeSettingsFile) {
        self.init(
            read: { profileId in try await Task.detached(priority: .userInitiated) { try file(profileId).load() }.value
            },
            write: { profileId, pieces in
                try await Task.detached(priority: .utility) { try file(profileId).save(pieces) }.value
            })
    }

    /// The settings for this profile and piece, or the defaults.
    public func settings(profileId: String?, scoreId: String) -> PracticeSettings {
        var value = profileId.flatMap { settings[Key(profileId: $0, scoreId: scoreId)] } ?? PracticeSettings()
        value.mode = mode
        value.goal = goal
        return value
    }

    /// `value` without the settings shared by every piece.
    private static func pieceOnly(_ value: PracticeSettings) -> PracticeSettings {
        var piece = value
        piece.mode = PracticeSettings().mode
        piece.goal = PracticeSettings().goal
        return piece
    }

    public func set(_ value: PracticeSettings, profileId: String?, scoreId: String) {
        if value.mode != mode || value.goal != goal {
            mode = value.mode
            goal = value.goal
            onChange?()
        }
        guard let profileId, !forgotten.contains(profileId) else { return }
        let key = Key(profileId: profileId, scoreId: scoreId)
        let piece = Self.pieceOnly(value)
        guard settings[key] != piece else { return }
        settings[key] = piece
        onChange?()
        if loaded.contains(profileId) {
            save(profileId)
        } else {
            unsaved.insert(profileId)
            startRead(profileId)
        }
    }

    /// Reads the profile's file unless it has been read; a read in progress is awaited, and a failed one is
    /// tried again.
    public func load(_ profileId: String) async {
        await startRead(profileId)?.value
    }

    /// The read of the profile's file in progress, started now if needed; `nil` once it has been read.
    @discardableResult
    private func startRead(_ profileId: String) -> Task<Void, Never>? {
        guard !loaded.contains(profileId), !forgotten.contains(profileId) else { return nil }
        if let running = reading[profileId] { return running }
        let read = read
        let task = Task {
            let result: Result<[String: PracticeSettings], Error>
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

    /// Deletes a profile with `delete`: its file is not written from now on, while `delete` runs (a write
    /// already under way finishes first). If `delete` throws, the profile keeps its settings and is read and written again as before; if it
    /// succeeds, its settings are dropped and its file is never written again.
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
        forget(profileId: profileId)
        return result
    }

    /// A deleted profile: its settings are dropped and its file is no longer written.
    private func forget(profileId: String) {
        forgotten.insert(profileId)
        unsaved.remove(profileId)
        settings = settings.filter { $0.key.profileId != profileId }
        onChange?()
    }

    /// A profile whose deletion failed: written again, with any write skipped while it was being deleted.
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

    private func finishRead(_ profileId: String, _ result: Result<[String: PracticeSettings], Error>) {
        reading[profileId] = nil
        guard !forgotten.contains(profileId) else { return }
        let pieces: [String: PracticeSettings]
        switch result {
        case .success(let read):
            pieces = read
        case .failure(HistoryFileError.setAside(let keptAs)):
            pieces = [:]
            onProblem?(.setAside(keptAs: keptAs))
        case .failure:
            // Not marked read: the next load or edit tries again; until then nothing is written.
            onProblem?(.unreadable)
            return
        }
        loaded.insert(profileId)
        for (scoreId, value) in pieces {
            let key = Key(profileId: profileId, scoreId: scoreId)
            // An edit made while the file was read wins over the saved value.
            if settings[key] == nil {
                settings[key] = Self.pieceOnly(value)
            }
        }
        onChange?()
        if unsaved.remove(profileId) != nil {
            save(profileId)
        }
    }

    private func save(_ profileId: String) {
        let pieces = Dictionary(
            uniqueKeysWithValues: settings.filter { $0.key.profileId == profileId }.map { ($0.key.scoreId, $0.value) })
        let previous = lastWrite
        let write = write
        lastWrite = Task {
            await previous?.value
            guard !self.forgotten.contains(profileId) else { return }
            do {
                try await write(profileId, pieces)
            } catch {
                self.onProblem?(.saveFailed(error.localizedDescription))
            }
        }
    }
}
