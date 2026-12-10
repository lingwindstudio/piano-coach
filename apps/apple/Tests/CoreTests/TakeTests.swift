import Foundation
import Testing

@testable import Practice

/// P17 record and compare (docs/ux.md "Record and compare", docs/domain.md "Take").
@Suite("P17 takes")
struct TakeTests {
    private final class Sink {
        var takes: [(tag: String, events: [TakeEvent])] = []
    }

    private static func recorder() -> (TakeRecorder<String>, Sink) {
        let sink = Sink()
        return (TakeRecorder<String> { sink.takes.append(($0, $1)) }, sink)
    }

    private static func take(
        _ events: [TakeEvent], id: String = "a", at: Int64 = 1_700_000_000_000, kept: Bool = false,
        tempo: Int? = nil, score: String = "piece"
    ) -> Take {
        Take(
            id: id, scoreId: score, recordedAtMs: at, hands: .both, section: Section(from: 3, to: 1, fromOccurrence: 2),
            tempoPercent: tempo, accuracy: 0.75, kept: kept, events: events)
    }

    private static let simple = [TakeEvent(0, .on, 60, velocity: 80), TakeEvent(50, .off, 60)]

    @Test func aPassIsCapturedWithVelocitiesPedalAndCursorTimes() {
        let (r, sink) = Self.recorder()
        r.pedal(900, value: 64)
        r.noteOn(1000, pitch: 60, velocity: 90)
        r.cursor(1200, index: 1)
        r.noteOn(1300, pitch: 64, velocity: 200)
        r.noteOff(1400, pitch: 60)
        r.endPass(1500, tag: "p1")
        #expect(sink.takes.isEmpty, "a key and the pedal are still down")
        r.noteOff(1600, pitch: 64)
        #expect(sink.takes.isEmpty)
        r.pedal(1700, value: 0)
        #expect(sink.takes.count == 1 && sink.takes[0].tag == "p1")
        #expect(
            sink.takes[0].events == [
                TakeEvent(0, .pedal, 64), TakeEvent(0, .on, 60, velocity: 90), TakeEvent(200, .cursor, 1),
                TakeEvent(300, .on, 64, velocity: 127), TakeEvent(400, .off, 60), TakeEvent(600, .off, 64),
                TakeEvent(700, .pedal, 0),
            ])
        #expect(Takes.isWellFormed(sink.takes[0].events))
    }

    @Test func aTempoTakeKeepsItsLeadInAndAPassWithoutNotesIsNoTake() {
        let (r, sink) = Self.recorder()
        r.startPass(2000, cursor: 0)
        r.cursor(2500, index: 1)
        r.endPass(3000, tag: "silent")
        r.tick(10_000)
        #expect(sink.takes.isEmpty)

        r.startPass(12_000, cursor: 0)
        r.noteOn(12_150, pitch: 60, velocity: 70)
        r.noteOff(12_300, pitch: 60)
        r.endPass(12_400, tag: "late")
        #expect(sink.takes.map(\.tag) == ["late"])
        #expect(sink.takes[0].events.first == TakeEvent(0, .cursor, 0))
        #expect(sink.takes[0].events[1] == TakeEvent(150, .on, 60, velocity: 70))
    }

    @Test func aHeldTakeIsSealedAfterFourSecondsByTheNextKeyOrAtClose() {
        let (r, sink) = Self.recorder()
        r.noteOn(0, pitch: 60, velocity: 80)
        r.endPass(100, tag: "a")
        r.startPass(200, cursor: 0)
        r.cursor(300, index: 1)
        #expect(sink.takes.isEmpty, "a later pass and its first cursor never seal a held take")
        r.tick(4099)
        #expect(sink.takes.isEmpty)
        r.tick(4100)
        #expect(sink.takes.count == 1 && sink.takes[0].events.last == TakeEvent(4100, .off, 60))

        r.noteOn(5000, pitch: 62, velocity: 80)
        r.endPass(5100, tag: "b")
        r.noteOn(5200, pitch: 64, velocity: 80)
        #expect(sink.takes.map(\.tag) == ["a", "b"])
        // Its pass started at 200 with the cursor, so it is timed from there.
        #expect(sink.takes[1].events.first == TakeEvent(0, .cursor, 0))
        #expect(sink.takes[1].events.last == TakeEvent(5000, .off, 62))
        r.endPass(5300, tag: "c")
        r.close(5400)
        #expect(sink.takes.map(\.tag) == ["a", "b", "c"])

        r.noteOn(6000, pitch: 65, velocity: 80)
        r.close(6100)
        #expect(sink.takes.count == 3, "a pass not ended is dropped")
    }

    @Test func theSameKeyFromTwoChannelsIsReleasedTwice() {
        let (r, sink) = Self.recorder()
        r.noteOn(0, pitch: 60, velocity: 80)
        r.noteOn(10, pitch: 60, velocity: 70)
        r.noteOff(100, pitch: 60)
        r.endPass(150, tag: "a")
        #expect(sink.takes.isEmpty)
        r.noteOff(200, pitch: 60)
        #expect(sink.takes.first?.events.map(\.kind) == [.on, .on, .off, .off])
        #expect(Takes.isWellFormed(sink.takes[0].events))
    }

    @Test func theTenLatestAndUpToTwentyKeptTakesStay() {
        let all = (0..<40).map { i in
            Self.take(Self.simple, id: "t\(i)", at: 1_700_000_000_000 + Int64(i), kept: i < 25)
        }
        let kept = Takes.retain(all)
        #expect(kept.filter(\.kept).map(\.id) == (5..<25).reversed().map { "t\($0)" })
        #expect(kept.filter { !$0.kept }.map(\.id) == (30..<40).reversed().map { "t\($0)" })
        #expect(kept.first?.id == "t39")
        #expect(!Takes.canKeep(kept) && Takes.canKeep(Array(kept.dropFirst(11))))
    }

    @Test func aLongWaitModeSilencePlaysAsOneSecond() {
        let events = [
            TakeEvent(0, .on, 60, velocity: 80), TakeEvent(100, .off, 60), TakeEvent(600, .cursor, 1),
            TakeEvent(2000, .pedal, 64), TakeEvent(9100, .on, 62, velocity: 80), TakeEvent(9200, .off, 62),
            TakeEvent(9200, .pedal, 0), TakeEvent(12_000, .on, 64, velocity: 80), TakeEvent(12_100, .off, 64),
        ]
        let played = Takes.playbackEvents(Self.take(events)).map(\.timeMs)
        #expect(played == [0, 100, 600, 1100, 1100, 1200, 1200, 4000, 4100])
        #expect(Takes.playbackEvents(Self.take(events, tempo: 80)) == events, "tempo takes play as recorded")
    }

    @Test func theMidiFileIsFormatZeroWithOneTickAMillisecond() {
        let events = [
            TakeEvent(0, .pedal, 64), TakeEvent(0, .on, 60, velocity: 100), TakeEvent(5, .cursor, 1),
            TakeEvent(200, .off, 60), TakeEvent(200, .pedal, 0),
        ]
        let bytes = [UInt8](TakeMidiFile.write(Self.take(events)))
        let header: [UInt8] = Array("MThd".utf8) + [0, 0, 0, 6, 0, 0, 0, 1, 0x03, 0xE8] + Array("MTrk".utf8)
        let track: [UInt8] = [
            0x00, 0xFF, 0x51, 0x03, 0x0F, 0x42, 0x40, 0x00, 0xB0, 64, 64, 0x00, 0x90, 60, 100, 0x81, 0x48, 0x80, 60,
            0x40, 0x00, 0xB0, 64, 0, 0x00, 0xFF, 0x2F, 0x00,
        ]
        #expect(bytes == header + [0, 0, 0, UInt8(track.count)] + track)
        let utc = TimeZone(identifier: "UTC")!
        #expect(
            TakeMidiFile.fileName(pieceTitle: "Für Elise: A/B.", recordedAtMs: 1_700_000_000_000, timeZone: utc)
                == "Für Elise_ A_B 2023-11-14 22.13.mid")
        #expect(TakeMidiFile.fileName(pieceTitle: " ", recordedAtMs: 0, timeZone: utc) == "Take 1970-01-01 00.00.mid")
    }

    @Test func savedTakesRoundTripAndBadOnesAreSkipped() throws {
        let good = Self.take(
            [
                TakeEvent(0, .pedal, 64), TakeEvent(0, .on, 61, velocity: 99), TakeEvent(10, .cursor, 3),
                TakeEvent(40, .off, 61), TakeEvent(40, .pedal, 0),
            ], id: "good", kept: true, tempo: 90)
        #expect(try TakeFile.decode(TakeFile.encode([good])) == [good])
        let bad: [[TakeEvent]] = [
            [TakeEvent(100, .on, 60, velocity: 80), TakeEvent(50, .off, 60)], [TakeEvent(0, .on, 60, velocity: 80)],
            [TakeEvent(0, .off, 60)], [TakeEvent(0, .pedal, 64)], [TakeEvent(0, .cursor, 1)],
        ]
        for (i, events) in bad.enumerated() {
            let data = try TakeFile.encode([good, Self.take(events, id: "bad\(i)", at: 1_800_000_000_000), good])
            #expect(try TakeFile.decode(data) == [good], "bad\(i)")
        }
        #expect(throws: HistoryFileError.unreadable) { try TakeFile.decode(Data("{\"version\":2,\"takes\":[]}".utf8)) }
    }

    @Test func aFileThatIsNotTakesIsSetAsideAndOneThatCannotBeReadIsNeverWritten() throws {
        let dir = ProfileTests.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let folder = TakeFolder(directory: dir)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        try Data("not takes".utf8).write(to: folder.url(for: "piece"))
        let added = try folder.update("piece") { $0 + [Self.take(Self.simple)] }
        #expect(
            added.takes.map(\.id) == ["a"]
                && added.setAsideAs == folder.url(for: "piece").lastPathComponent + ".unreadable")
        #expect(try folder.load("piece").takes.map(\.id) == ["a"])
        #expect(try folder.load("other").takes.isEmpty)
        #expect(folder.url(for: "piece") != folder.url(for: "other"))

        // A file that cannot be read now (here a folder in its place) fails the change and nothing is written.
        let blocked = folder.url(for: "blocked")
        try FileManager.default.createDirectory(at: blocked, withIntermediateDirectories: true)
        #expect(throws: (any Error).self) { try folder.update("blocked") { _ in [Self.take(Self.simple)] } }
        var isDirectory: ObjCBool = false
        #expect(
            FileManager.default.fileExists(atPath: blocked.path, isDirectory: &isDirectory) && isDirectory.boolValue)
    }

    @MainActor @Test func keepingIsCappedAndChangesApplyInOrder() async throws {
        let dir = ProfileTests.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let ledger = TakesLedger { _ in TakeFolder(directory: dir) }
        _ = try await ledger.add(Self.take(Self.simple, id: "x", at: 1_700_000_000_001), profileId: "p")
        _ = try await ledger.setKept(true, id: "x", profileId: "p", scoreId: "piece")
        #expect(try await ledger.load(profileId: "p", scoreId: "piece").takes.map(\.kept) == [true])
        for i in 0..<19 {
            _ = try await ledger.add(
                Self.take(Self.simple, id: "k\(i)", at: 1_700_000_000_100 + Int64(i), kept: true), profileId: "p")
        }
        _ = try await ledger.add(Self.take(Self.simple, id: "new"), profileId: "p")
        await #expect(throws: TakeStoreError.tooManyKept) {
            try await ledger.setKept(true, id: "new", profileId: "p", scoreId: "piece")
        }
        let state = try await ledger.delete(id: "x", profileId: "p", scoreId: "piece")
        #expect(state.takes.count == 20 && !state.takes.contains { $0.id == "x" })
        await #expect(throws: TakeStoreError.invalidTake) {
            try await ledger.add(Self.take([TakeEvent(0, .on, 60, velocity: 80)]), profileId: "p")
        }
    }

    @MainActor @Test func aDeletedProfilesTakesNeverComeBack() async throws {
        let dir = ProfileTests.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ProfileStore(directory: dir)
        _ = try store.load()
        let (_, mia) = try store.create(nickname: "Mia", picture: "🐰")
        let ledger = TakesLedger { TakeFolder(directory: store.takesURL(for: $0)) }
        _ = try await ledger.add(Self.take(Self.simple), profileId: mia.id)
        #expect(FileManager.default.fileExists(atPath: store.takesURL(for: mia.id).path))

        let saving = Task { try await ledger.add(Self.take(Self.simple, id: "b"), profileId: mia.id) }
        await Task.yield()
        _ = try await ledger.deleting(profileId: mia.id) { try store.delete(id: mia.id) }
        _ = try? await saving.value
        await ledger.settle()
        #expect(!FileManager.default.fileExists(atPath: store.takesURL(for: mia.id).path))
        await #expect(throws: TakeStoreError.profileDeleted) {
            try await ledger.add(Self.take(Self.simple, id: "c"), profileId: mia.id)
        }
        #expect(!FileManager.default.fileExists(atPath: store.takesURL(for: mia.id).path))

        // Takes left behind by a deletion that could not remove them go at the next load.
        try FileManager.default.createDirectory(at: store.takesURL(for: "gone"), withIntermediateDirectories: true)
        _ = try store.load()
        #expect(!FileManager.default.fileExists(atPath: store.takesURL(for: "gone").path))
        #expect(!FileManager.default.fileExists(atPath: store.takesURL(for: Profiles.defaultId).path))
    }
}
