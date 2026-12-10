import Foundation
import Observation
import Practice

/// The users on this device and the current one with its own `HistoryModel`. Switching never
/// shows another profile's history: each profile reads and writes only its own file, through one
/// `HistoryModel` kept for as long as the profile exists, so its writes stay in order across switching,
/// clean-ups and deletion. File access runs off the main actor.
@MainActor
@Observable
final class ProfileModel {
    private(set) var profiles: [Profile] = []
    private(set) var current: Profile?
    private(set) var history: HistoryModel?
    private(set) var loaded = false
    /// The large-picture picker is showing (at launch with two or more profiles, or after "Switch").
    var choosing = false
    /// The profiles sheet (add, rename, delete) is showing.
    var showProfiles = false
    /// The profile being added or changed from Settings. It is shown above the navigation, so it stays while
    /// deleting the current profile switches to another one.
    var editing: ProfileEditTarget?
    /// Shown once, e.g. when the profiles list could not be read.
    var error: String?

    @ObservationIgnored let store: ProfileStore
    /// Each profile's practice settings per piece, saved beside its history.
    @ObservationIgnored let practiceSettings: PracticeSettingsStore
    /// Each profile's note reading sets (A36), saved beside its history.
    @ObservationIgnored let drills: DrillSetsStore
    /// Each profile's finding keys sets (A37), kept apart from note reading.
    @ObservationIgnored let keyDrills: DrillSetsStore
    /// Each profile's takes (P17), one file per piece in a folder beside its history.
    @ObservationIgnored let takes: TakesStore
    /// The one writer of each profile's history file.
    @ObservationIgnored private var histories: [String: HistoryModel] = [:]
    /// Only the latest choice of profile is committed once its settings are read.
    @ObservationIgnored private let selection = LatestSelection()

    init(directory: URL = ProfileModel.defaultDirectory) {
        let store = ProfileStore(directory: directory, protect: HistoryModel.excludeFromBackup)
        self.store = store
        practiceSettings = PracticeSettingsStore { id in
            PracticeSettingsFile(url: store.settingsURL(for: id), protect: { try HistoryModel.excludeFromBackup($0) })
        }
        drills = DrillSetsStore { id in
            DrillSetsFile(url: store.drillsURL(for: id), protect: { try HistoryModel.excludeFromBackup($0) })
        }
        keyDrills = DrillSetsStore(kind: .keys) { id in
            DrillSetsFile(
                url: store.keysURL(for: id), kind: .keys, protect: { try HistoryModel.excludeFromBackup($0) })
        }
        takes = TakesStore { id in
            TakeFolder(directory: store.takesURL(for: id), protect: { try HistoryModel.excludeFromBackup($0) })
        }
        Task { await load() }
    }

    /// The app-private directory; UI tests start from an empty one (`-uiTestFreshData YES`), or keep one named by
    /// `-uiTestDataDir` across relaunches.
    static var defaultDirectory: URL {
        let defaults = UserDefaults.standard
        if let name = defaults.string(forKey: "uiTestDataDir"), !name.isEmpty {
            return FileManager.default.temporaryDirectory.appending(path: name)
        }
        if defaults.bool(forKey: "uiTestFreshData") {
            return FileManager.default.temporaryDirectory.appending(path: "uitest-\(UUID().uuidString)")
        }
        return HistoryModel.directory
    }

    private func load() async {
        let store = store
        let result = await Task.detached(priority: .userInitiated) { Result { try store.load() } }.value
        switch result {
        case .success(let state):
            profiles = state.profiles
            if let aside = state.setAsideAs {
                error = String(localized: "The profiles could not be read. They were kept as \(aside) and rebuilt.")
            }
        case .failure(let failure):
            // Practice still works with the default profile; nothing about profiles is saved.
            profiles = [
                Profile(id: Profiles.defaultId, nickname: Profiles.defaultNickname, picture: Profiles.defaultPicture)
            ]
            error = String(localized: "The profiles could not be read: \(failure.localizedDescription)")
        }
        loaded = true
        if profiles.count == 1 {
            await choose(profiles[0].id)
            seedLastPieceForUITests()
        } else {
            choosing = true
        }
    }

    /// UI tests (`-uiTestLastPiece <score id>`): one five-minute session of that piece finished just now, so
    /// Home has a piece to continue.
    private func seedLastPieceForUITests() {
        guard let scoreId = UserDefaults.standard.string(forKey: "uiTestLastPiece"), let history else { return }
        let now = Self.nowMs()
        let json: [String: Any] = [
            "id": "uitest-last-piece", "scoreId": scoreId, "scoreTitle": scoreId, "mode": "wait", "hands": "right",
            "totalEvents": 16, "completedEvents": 16, "firstTryEvents": 15, "accuracy": 15.0 / 16.0,
            "wrongNotes": 1, "finishedAtMs": now, "durationMs": 5 * 60 * 1000,
        ]
        guard let data = try? JSONSerialization.data(withJSONObject: json),
            let entry = try? JSONDecoder().decode(HistoryEntry.self, from: data)
        else { return }
        history.add(entry)
    }

    func select(_ id: String) {
        Task { await choose(id) }
    }

    /// The profile becomes current once its practice settings have been read (or the read failed and will be
    /// tried again), so no piece opens with the defaults and writes them over the saved settings. A choice
    /// made while an earlier one waits for its read wins: the earlier one then does nothing.
    private func choose(_ id: String) async {
        guard profiles.contains(where: { $0.id == id }) else { return }
        let practiceSettings = practiceSettings
        let drills = drills
        let keyDrills = keyDrills
        guard
            await selection.choose({
                await practiceSettings.load(id)
                await drills.load(id)
                await keyDrills.load(id)
            })
        else { return }
        if current?.id != id {
            guard let profile = profiles.first(where: { $0.id == id }) else { return }
            current = profile
            history = history(for: id)
        }
        choosing = false
    }

    private func history(for id: String) -> HistoryModel {
        if let model = histories[id] { return model }
        let model = HistoryModel(url: store.historyURL(for: id))
        histories[id] = model
        return model
    }

    // MARK: - Changes

    func add(nickname: String, picture: String) async throws {
        let store = store
        let result = try await Task.detached { try store.create(nickname: nickname, picture: picture) }.value
        profiles = result.profiles
    }

    func change(id: String, nickname: String, picture: String) async throws {
        let store = store
        profiles = try await Task.detached { try store.change(id: id, nickname: nickname, picture: picture) }.value
        if let updated = profiles.first(where: { $0.id == current?.id }) { current = updated }
    }

    /// Deletes a profile, its history and its drill sets. Deleting the current profile first switches to another one.
    /// The profile's history writer (current or not) finishes its pending writes and stops first, so the
    /// deleted file is not written again. Throws `historyNotRemoved` if the profile is gone but its file
    /// could not be removed yet.
    func delete(id: String) async throws {
        guard profiles.count > 1 else { throw ProfileError.lastProfile }
        if current?.id == id, let other = profiles.first(where: { $0.id != id }) {
            await choose(other.id)
        }
        if let writer = histories.removeValue(forKey: id) {
            await writer.retire()
        }
        let store = store
        // The settings and drills files are not written while the profile is deleted; if deletion fails, the
        // profile keeps its settings and sets and they are written again.
        let drills = drills
        let keyDrills = keyDrills
        let takes = takes
        let deletion = try await practiceSettings.deleting(profileId: id) {
            try await drills.deleting(profileId: id) {
                try await keyDrills.deleting(profileId: id) {
                    try await takes.deleting(profileId: id) {
                        try await Task.detached { try store.delete(id: id) }.value
                    }
                }
            }
        }
        profiles = deletion.profiles
        if let reason = deletion.historyKept { throw ProfileError.historyNotRemoved(reason: reason) }
    }

    /// Clears a deleted imported score from every profile's history and waits until it is saved.
    /// Returns one message per profile whose history could not be cleared (empty when all were).
    func clearEverywhere(scoreId: String) async -> [String] {
        var failures: [String] = []
        for profile in profiles {
            if let failure = await history(for: profile.id).clearAndSave(scoreId: scoreId) {
                failures.append("\(profile.nickname): \(failure)")
            }
        }
        return failures
    }

    /// What to tell the user when a deleted score's sessions could not be cleared everywhere.
    static func clearFailed(_ failures: [String]) -> String {
        String(
            localized:
                "The score was deleted, but its sessions could not be cleared from every history: \(failures.joined(separator: "; "))"
        )
    }

    static func nowMs() -> Int64 { Int64((Date().timeIntervalSince1970 * 1000).rounded()) }
}

extension ProfileError: LocalizedError {
    public var errorDescription: String? {
        switch self {
        case .nicknameEmpty: String(localized: "Type a nickname.")
        case .nicknameTooLong: String(localized: "Use a nickname of up to 20 letters.")
        case .nicknameTaken(let name): String(localized: "There is already a profile called \(name).")
        case .unknownPicture: String(localized: "Choose one of the pictures.")
        case .full: String(localized: "This device already has 6 profiles.")
        case .notFound: String(localized: "That profile no longer exists.")
        case .lastProfile: String(localized: "The last profile cannot be deleted.")
        case .unreadable: String(localized: "The profiles could not be read.")
        case .historyNotRemoved(let reason):
            String(
                localized:
                    "The profile was deleted, but its history file could not be removed yet (\(reason)). It is removed the next time the app starts."
            )
        }
    }
}
