import Foundation
import Observation
import Practice

/// Each profile's practice settings for each piece (docs/ux.md "Practice settings", A32): the piece detail's
/// settings card writes them and the practice screen starts its sessions from them. They are saved in the
/// profile's `settings-<id>.json` (`PracticeSettingsFile`, beside its history and like it kept off device backups),
/// so a piece opens with its settings after a restart too (R10.8, R14.7). `PracticeSettingsLedger` reads a profile's
/// file when the profile is chosen, keeps edits made meanwhile, retries a failed read and writes in order.
@MainActor
@Observable
final class PracticeSettingsStore {
    /// Shown once, e.g. when the saved settings could not be read or saved.
    var error: String?

    /// Bumped on every change, so views reading settings update.
    private var revision = 0
    @ObservationIgnored private let ledger: PracticeSettingsLedger

    init(file: @escaping @Sendable (String) -> PracticeSettingsFile) {
        ledger = PracticeSettingsLedger(file: file)
        ledger.onChange = { [weak self] in self?.revision += 1 }
        ledger.onProblem = { [weak self] problem in self?.error = Self.message(problem) }
    }

    /// The settings for this profile and piece, or the defaults.
    func settings(profileId: String?, scoreId: String) -> PracticeSettings {
        _ = revision
        return ledger.settings(profileId: profileId, scoreId: scoreId)
    }

    func set(_ value: PracticeSettings, profileId: String?, scoreId: String) {
        ledger.set(value, profileId: profileId, scoreId: scoreId)
    }

    /// Reads the profile's saved settings; `ProfileModel` calls it when the profile is chosen.
    func load(_ profileId: String) async {
        await ledger.load(profileId)
    }

    /// Deletes a profile with `delete`; its settings are kept and written again if `delete` throws
    /// (`PracticeSettingsLedger.deleting`).
    func deleting<T: Sendable>(profileId: String, _ delete: @MainActor () async throws -> T) async throws -> T {
        try await ledger.deleting(profileId: profileId, delete)
    }

    private static func message(_ problem: PracticeSettingsLedger.Problem) -> String {
        switch problem {
        case .setAside(let keptAs):
            String(localized: "Your practice settings could not be read. They were kept as \(keptAs) and start again.")
        case .unreadable:
            String(
                localized: "Your practice settings could not be read. Changes are kept and saved once they can be read."
            )
        case .saveFailed(let reason):
            String(localized: "Could not save your practice settings: \(reason)")
        }
    }
}
