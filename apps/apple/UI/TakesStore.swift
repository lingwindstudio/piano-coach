import Foundation
import Observation
import Practice

/// Each profile's takes (P17, docs/ux.md "Record and compare"), one file per piece in its `takes-<id>` folder beside
/// its history and like it kept off device backups. `TakesLedger` reads and writes them one at a time off the main
/// actor; a file that cannot be read is never written over, and nothing is written for a profile being deleted.
@MainActor
@Observable
final class TakesStore {
    /// Shown once, e.g. when a take could not be saved.
    var error: String?

    /// The pieces' takes read so far, newest first, under `key(profileId, scoreId)`.
    private var takes: [String: [Take]] = [:]
    /// Pieces whose takes could not be read: their list shows why instead of an empty one.
    private(set) var unreadable: Set<String> = []
    @ObservationIgnored private let ledger: TakesLedger

    init(folder: @escaping @Sendable (String) -> TakeFolder) {
        ledger = TakesLedger(folder: folder)
    }

    private static func key(_ profileId: String, _ scoreId: String) -> String { "\(profileId)\n\(scoreId)" }

    /// The piece's takes, newest first; `nil` until they are read.
    func takes(profileId: String?, scoreId: String) -> [Take]? {
        guard let profileId else { return nil }
        return takes[Self.key(profileId, scoreId)]
    }

    func isUnreadable(profileId: String?, scoreId: String) -> Bool {
        guard let profileId else { return false }
        return unreadable.contains(Self.key(profileId, scoreId))
    }

    func load(profileId: String, scoreId: String) async {
        await apply(profileId, scoreId, reading: true) { try await $0.load(profileId: profileId, scoreId: scoreId) }
    }

    func add(_ take: Take, profileId: String) {
        Task { await apply(profileId, take.scoreId) { try await $0.add(take, profileId: profileId) } }
    }

    func setKept(_ kept: Bool, take: Take, profileId: String) {
        Task {
            await apply(profileId, take.scoreId) {
                try await $0.setKept(kept, id: take.id, profileId: profileId, scoreId: take.scoreId)
            }
        }
    }

    func delete(_ take: Take, profileId: String) {
        Task {
            await apply(profileId, take.scoreId) {
                try await $0.delete(id: take.id, profileId: profileId, scoreId: take.scoreId)
            }
        }
    }

    /// Deletes a profile with `delete`; nothing is read or written for it meanwhile, and its takes can be used again
    /// if `delete` throws (`TakesLedger.deleting`).
    func deleting<T: Sendable>(profileId: String, _ delete: @MainActor () async throws -> T) async throws -> T {
        let result = try await ledger.deleting(profileId: profileId, delete)
        let prefix = Self.key(profileId, "")
        takes = takes.filter { !$0.key.hasPrefix(prefix) }
        unreadable = unreadable.filter { !$0.hasPrefix(prefix) }
        return result
    }

    private func apply(
        _ profileId: String, _ scoreId: String, reading: Bool = false,
        _ operation: (TakesLedger) async throws -> TakeState
    ) async {
        let key = Self.key(profileId, scoreId)
        do {
            let state = try await operation(ledger)
            takes[key] = state.takes
            unreadable.remove(key)
            if let aside = state.setAsideAs {
                self.error = String(
                    localized: "Your takes of this piece could not be read. They were kept as \(aside).")
            }
        } catch TakeStoreError.profileDeleted {
            return
        } catch TakeStoreError.tooManyKept {
            self.error = String(localized: "You can keep up to \(Takes.maxKept) takes of a piece. Let one go first.")
        } catch {
            if reading || takes[key] == nil { unreadable.insert(key) }
            self.error =
                reading
                ? String(localized: "Your takes could not be read: \(error.localizedDescription)")
                : String(localized: "Could not save your take: \(error.localizedDescription)")
        }
    }
}
