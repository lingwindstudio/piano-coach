import Foundation
import Observation
import Practice

/// Each profile's sets of one drill (docs/ux.md "Note reading drill", A36, `drills-<id>.json`; "Keyboard geography
/// drill", A37, `keys-<id>.json`), saved beside its history and like it kept off device backups. `DrillSetsLedger` reads a profile's file when the profile is
/// chosen, keeps sets finished meanwhile, never writes over a file it could not read and writes nothing for a
/// profile being deleted.
@MainActor
@Observable
final class DrillSetsStore {
    /// Shown once, e.g. when the saved sets could not be read or saved.
    var error: String?
    let kind: DrillKind

    /// Bumped on every change, so views reading the sets update.
    private var revision = 0
    @ObservationIgnored private let ledger: DrillSetsLedger

    init(kind: DrillKind = .notes, file: @escaping @Sendable (String) -> DrillSetsFile) {
        self.kind = kind
        // UI tests fail one bank's reads only (`-uiTestNoteDrillReadFails` or `-uiTestKeyDrillReadFails`), so the
        // test sees that bank's notice and no other.
        let failing = UserDefaults.standard.integer(
            forKey: kind == .keys ? "uiTestKeyDrillReadFails" : "uiTestNoteDrillReadFails")
        if failing > 0 {
            // UI tests: the first reads fail, as an unreadable file would.
            let countdown = Countdown(failing)
            ledger = DrillSetsLedger(
                read: { id in
                    if countdown.take() { throw CocoaError(.fileReadNoPermission) }
                    return try file(id).load()
                }, write: { id, sets in try file(id).save(sets) })
        } else {
            ledger = DrillSetsLedger(file: file)
        }
        ledger.onChange = { [weak self] in self?.revision += 1 }
        ledger.onProblem = { [weak self] problem in self?.error = self.map { Self.message(problem, $0.kind) } }
    }

    /// The level a new set starts at; nil while the profile's sets have not been read, so no set starts then.
    func startLevel(_ profileId: String) -> Int? {
        _ = revision
        return ledger.startLevel(profileId, kind: kind)
    }

    /// The profile's sets, newest first.
    func sets(profileId: String?) -> [DrillRecord] {
        _ = revision
        guard let profileId else { return [] }
        return ledger.sets(profileId: profileId)
    }

    func add(_ record: DrillRecord, profileId: String) {
        ledger.add(record, profileId: profileId)
    }

    /// Reads the profile's saved sets; `ProfileModel` calls it when the profile is chosen, the drill before a set.
    func load(_ profileId: String) async {
        await ledger.load(profileId)
    }

    /// Deletes a profile with `delete`; nothing is written for it meanwhile, and its sets are kept and written
    /// again if `delete` throws (`DrillSetsLedger.deleting`).
    func deleting<T: Sendable>(profileId: String, _ delete: @MainActor () async throws -> T) async throws -> T {
        try await ledger.deleting(profileId: profileId, delete)
    }

    private static func message(_ problem: DrillSetsLedger.Problem, _ kind: DrillKind) -> String {
        if kind == .keys {
            switch problem {
            case .setAside(let keptAs):
                return String(
                    localized: "Your finding keys sets could not be read. They were kept as \(keptAs) and start again.")
            case .unreadable:
                return String(
                    localized:
                        "Your finding keys sets could not be read. New sets are kept and saved once they can be read.")
            case .saveFailed(let reason):
                return String(localized: "Could not save your finding keys set: \(reason)")
            }
        }
        switch problem {
        case .setAside(let keptAs):
            return String(
                localized: "Your note reading sets could not be read. They were kept as \(keptAs) and start again.")
        case .unreadable:
            return String(
                localized:
                    "Your note reading sets could not be read. New sets are kept and saved once they can be read.")
        case .saveFailed(let reason):
            return String(localized: "Could not save your note reading set: \(reason)")
        }
    }
}

/// Counts down failures for `-uiTestNoteDrillReadFails` and `-uiTestKeyDrillReadFails`.
private final class Countdown: @unchecked Sendable {
    private let lock = NSLock()
    private var left: Int

    init(_ count: Int) { left = count }

    func take() -> Bool {
        lock.withLock {
            guard left > 0 else { return false }
            left -= 1
            return true
        }
    }
}
