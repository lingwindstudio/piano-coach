import Foundation
import Testing

@testable import Practice

@Suite("A32 practice settings per piece")
struct PracticeSettingsFileTests {
    private static func directory() -> URL {
        FileManager.default.temporaryDirectory.appending(path: "piece-settings-\(UUID().uuidString)")
    }

    @Test func everySettingOfEveryPieceComesBackAfterARestart() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        var inTurn = PracticeSettings(
            hands: .left, section: Section(from: 5, to: 3, fromOccurrence: 2), mode: .wait, tempoPercent: 65,
            metronome: true, goal: 4)
        inTurn.setHandsInTurn(true)
        var chunks = PracticeSettings(hands: .right, mode: .wait)
        chunks.setChunks(true)
        let pieces = [
            "twinkle": inTurn,
            "ode": PracticeSettings(hands: .both, mode: .tempo, tempoPercent: 75, tempoLadder: true),
            "minuet": chunks,
        ]
        let file = PracticeSettingsFile(url: dir.appending(path: "settings-default.json"))
        #expect(try file.load().isEmpty)
        try file.save(pieces)
        // A new file value stands for the next launch.
        let restored = try PracticeSettingsFile(url: file.url).load()
        #expect(restored == pieces)
        #expect(restored["twinkle"]?.inTurn == true && restored["twinkle"]?.hands == .left)
        #expect(restored["minuet"]?.chunking == true && restored["ode"]?.laddering == true)
    }

    @Test func aPieceThatCannotBeReadOpensWithTheDefaultsAndOlderSettingsAreOff() throws {
        let data = Data(
            """
            {"version":1,"pieces":{\
            "bad":{"hands":"sideways","mode":"wait","tempoPercent":100,"goal":3},\
            "old":{"hands":"right","mode":"tempo","tempoPercent":90,"goal":3},\
            "list":[1]}}
            """.utf8)
        let pieces = try PracticeSettingsFile.decode(data)
        #expect(pieces == ["old": PracticeSettings(hands: .right, mode: .tempo, tempoPercent: 90, goal: 3)])
        #expect(throws: HistoryFileError.unreadable) {
            try PracticeSettingsFile.decode(Data(#"{"version":2,"pieces":{}}"#.utf8))
        }
    }

    @Test func anUnreadableFileIsKeptAsideAndNeverWrittenOver() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = PracticeSettingsFile(url: dir.appending(path: "settings-default.json"))
        try Data("not json".utf8).write(to: file.url)
        #expect(throws: HistoryFileError.setAside(keptAs: "settings-default.json.unreadable")) {
            try file.load()
        }
        let kept = try Data(contentsOf: dir.appending(path: "settings-default.json.unreadable"))
        #expect(String(decoding: kept, as: UTF8.self) == "not json")
        #expect(try file.load().isEmpty)
    }

    @Test func aDeletedProfileTakesItsSettingsAlong() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ProfileStore(directory: dir)
        _ = try store.load()
        let (_, mia) = try store.create(nickname: "Mia", picture: "🐰")
        let settings = ["twinkle": PracticeSettings(hands: .right)]
        try PracticeSettingsFile(url: store.settingsURL(for: Profiles.defaultId)).save(settings)
        try PracticeSettingsFile(url: store.settingsURL(for: mia.id)).save(settings)

        _ = try store.delete(id: mia.id)
        #expect(!FileManager.default.fileExists(atPath: store.settingsURL(for: mia.id).path))
        #expect(try PracticeSettingsFile(url: store.settingsURL(for: Profiles.defaultId)).load() == settings)

        // One left behind by a failed removal goes at the next load; listed profiles keep theirs.
        try PracticeSettingsFile(url: store.settingsURL(for: "gone1")).save(settings)
        _ = try store.load()
        #expect(!FileManager.default.fileExists(atPath: store.settingsURL(for: "gone1").path))
        #expect(try PracticeSettingsFile(url: store.settingsURL(for: Profiles.defaultId)).load() == settings)
    }
}

/// A32 lifecycle rules (the two AN31 review findings): an edit made while the file is read is not overwritten by
/// the late read, and a failed read is tried again with no write skipped silently.
@MainActor
@Suite("A32 practice settings ledger")
struct PracticeSettingsLedgerTests {
    /// Holds a read until it is opened.
    actor Gate {
        private var open = false
        private var waiting: [CheckedContinuation<Void, Never>] = []
        func wait() async {
            if open { return }
            await withCheckedContinuation { waiting.append($0) }
        }
        func release() {
            open = true
            for continuation in waiting { continuation.resume() }
            waiting = []
        }
    }

    /// What the fake file holds and how often it was read and written.
    actor Disk {
        var pieces: [String: PracticeSettings]
        var reads = 0
        var writes: [[String: PracticeSettings]] = []
        var failReads: Int
        init(_ pieces: [String: PracticeSettings], failReads: Int = 0) {
            self.pieces = pieces
            self.failReads = failReads
        }
        func read() throws -> [String: PracticeSettings] {
            reads += 1
            if failReads > 0 {
                failReads -= 1
                throw HistoryFileError.unreadable
            }
            return pieces
        }
        func write(_ value: [String: PracticeSettings]) {
            pieces = value
            writes.append(value)
        }
    }

    private let saved = PracticeSettings(hands: .left, tempoPercent: 75, metronome: true)
    private let edit = PracticeSettings(hands: .right, tempoPercent: 90)

    @Test func anEditDuringASlowReadIsNotOverwrittenByIt() async {
        let disk = Disk(["twinkle": saved, "ode": saved])
        let gate = Gate()
        let ledger = PracticeSettingsLedger(
            read: { _ in
                await gate.wait()
                return try await disk.read()
            },
            write: { _, pieces in await disk.write(pieces) })
        let reading = Task { await ledger.load("mia") }
        await Task.yield()
        ledger.set(edit, profileId: "mia", scoreId: "twinkle")
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == edit)
        #expect(await disk.writes.isEmpty, "written before the file was read")

        await gate.release()
        await reading.value
        await ledger.settle()
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == edit, "the late read overwrote the edit")
        #expect(ledger.settings(profileId: "mia", scoreId: "ode") == saved)
        #expect(await disk.pieces == ["twinkle": edit, "ode": saved])
        #expect(await disk.reads == 1)
    }

    @Test func aFailedReadIsTriedAgainAndTheEditsAreThenWritten() async {
        let disk = Disk(["ode": saved], failReads: 2)
        var problems: [PracticeSettingsLedger.Problem] = []
        let ledger = PracticeSettingsLedger(
            read: { _ in try await disk.read() }, write: { _, pieces in await disk.write(pieces) })
        ledger.onProblem = { problems.append($0) }

        await ledger.load("mia")
        #expect(problems == [.unreadable])
        #expect(ledger.settings(profileId: "mia", scoreId: "ode") == PracticeSettings())

        // An edit while the file can't be read: kept, not written over the unread file, and said so again.
        ledger.set(edit, profileId: "mia", scoreId: "twinkle")
        await ledger.settle()
        #expect(problems == [.unreadable, .unreadable])
        #expect(await disk.writes.isEmpty)
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == edit)

        // The next try reads the file, keeps the edit and writes both.
        await ledger.load("mia")
        await ledger.settle()
        #expect(await disk.reads == 3)
        #expect(ledger.settings(profileId: "mia", scoreId: "ode") == saved)
        #expect(await disk.pieces == ["twinkle": edit, "ode": saved])
        #expect(problems.count == 2)

        // Later edits are written at once.
        ledger.set(saved, profileId: "mia", scoreId: "twinkle")
        await ledger.settle()
        #expect(await disk.pieces == ["twinkle": saved, "ode": saved])
    }

    @Test func aRunStartedBeforeALateRestoreKeepsItsSettingsAndSavesThem() async {
        let disk = Disk(["twinkle": saved], failReads: 1)
        let gate = Gate()
        let ledger = PracticeSettingsLedger(
            read: { _ in
                if await disk.reads > 0 { await gate.wait() }
                return try await disk.read()
            },
            write: { _, pieces in await disk.write(pieces) })
        var changes = 0
        ledger.onChange = { changes += 1 }

        // The first read fails, so the piece opens with the defaults and a run starts with them.
        await ledger.load("mia")
        let running = ledger.settings(profileId: "mia", scoreId: "twinkle")
        #expect(running == PracticeSettings())
        ledger.set(running, profileId: "mia", scoreId: "twinkle")

        // The retried read brings back other settings while the run goes on.
        await gate.release()
        await ledger.settle()
        #expect(await disk.reads == 2)
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == running, "the late restore changed the run")
        #expect(await disk.pieces == ["twinkle": running], "the run's settings were not saved")
        #expect(changes == 2)
    }

    struct DeleteFailed: Error {}

    @Test func aFailedDeletionKeepsTheProfilesSettingsAndWritesThemAgain() async {
        let disk = Disk(["twinkle": saved])
        let ledger = PracticeSettingsLedger(
            read: { _ in try await disk.read() }, write: { _, pieces in await disk.write(pieces) })
        await ledger.load("mia")
        // An edit whose write was still pending when the deletion began.
        ledger.set(edit, profileId: "mia", scoreId: "ode")

        await #expect(throws: DeleteFailed.self) {
            try await ledger.deleting(profileId: "mia") { throw DeleteFailed() }
        }
        #expect(
            ledger.settings(profileId: "mia", scoreId: "twinkle") == saved, "a failed deletion dropped the settings")
        await ledger.settle()
        #expect(await disk.pieces == ["twinkle": saved, "ode": edit], "the pending edit was not written")
        ledger.set(edit, profileId: "mia", scoreId: "twinkle")
        await ledger.settle()
        #expect(await disk.pieces == ["twinkle": edit, "ode": edit], "the profile was no longer written")
    }

    @Test func aDeletedProfileIsNeverWrittenAgain() async throws {
        let disk = Disk(["twinkle": saved])
        let ledger = PracticeSettingsLedger(
            read: { _ in try await disk.read() }, write: { _, pieces in await disk.write(pieces) })
        await ledger.load("mia")
        // A write still pending when the deletion begins is not made.
        ledger.set(edit, profileId: "mia", scoreId: "ode")
        let writesBefore = try await ledger.deleting(profileId: "mia") { await disk.writes.count }
        #expect(writesBefore == 0)
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == PracticeSettings())
        ledger.set(saved, profileId: "mia", scoreId: "ode")
        await ledger.load("mia")
        await ledger.settle()
        #expect(await disk.writes.isEmpty, "a deleted profile was written")
        #expect(await disk.reads == 1)
    }

    @Test func aSlowerEarlierChoiceOfProfileDoesNotReplaceALaterOne() async {
        let selection = LatestSelection()
        let gate = Gate()
        var committed: [String] = []
        let slow = Task {
            if await selection.choose({ await gate.wait() }) { committed.append("ben") }
        }
        await Task.yield()
        if await selection.choose({}) { committed.append("cara") }
        await gate.release()
        await slow.value
        #expect(committed == ["cara"], "the earlier, slower choice replaced the later one")
    }

    @Test func modeAndGoalAreSharedByEveryPieceAndNotSavedWithOne() async {
        let disk = Disk(["twinkle": PracticeSettings(hands: .left, mode: .tempo, goal: 7)])
        let ledger = PracticeSettingsLedger(
            read: { _ in try await disk.read() }, write: { _, pieces in await disk.write(pieces) })
        await ledger.load("mia")
        // A mode and goal in the file are not the piece's.
        #expect(ledger.settings(profileId: "mia", scoreId: "twinkle") == PracticeSettings(hands: .left))

        var chosen = ledger.settings(profileId: "mia", scoreId: "ode")
        chosen.mode = .tempo
        chosen.goal = 5
        chosen.metronome = true
        ledger.set(chosen, profileId: "mia", scoreId: "ode")
        await ledger.settle()
        #expect(ledger.settings(profileId: "mia", scoreId: "ode") == chosen)
        #expect(
            ledger.settings(profileId: "mia", scoreId: "twinkle")
                == PracticeSettings(hands: .left, mode: .tempo, goal: 5), "mode and goal are not shared")
        #expect(ledger.settings(profileId: "leo", scoreId: "ode") == PracticeSettings(mode: .tempo, goal: 5))
        #expect(await disk.pieces["ode"] == PracticeSettings(metronome: true), "mode and goal saved with the piece")
    }
}
