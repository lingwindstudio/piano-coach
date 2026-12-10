import Foundation
import Testing

@testable import Practice

/// A36 note reading drill (docs/ux.md "Note reading drill").
@Suite("A36 note reading drill")
struct NoteDrillTests {
    private static let long: Int64 = 1_000_000_000

    /// Shows the next prompt at `now` and returns it.
    private static func show(_ drill: inout NoteDrill, at now: Int64) -> DrillPrompt? {
        let prompt = drill.next(at: now)
        drill.shown(at: now)
        return prompt
    }

    /// A key that is in no prompt of the drill.
    private static let wrongKey = 108

    private static func playRight(_ drill: inout NoteDrill, _ prompt: DrillPrompt, at now: Int64) -> DrillAnswer {
        var last = DrillAnswer.ignored
        for pitch in prompt.notes.map(\.midi) { last = drill.played(pitch, at: now) }
        for pitch in prompt.notes.map(\.midi) { drill.released(pitch) }
        return last
    }

    @Test func eachLevelAddsItsNotesOnItsClef() {
        func names(_ prompts: [DrillPrompt]) -> [String] { prompts.map(\.id) }
        #expect(
            names(DrillLevels.new(at: 1))
                == ["C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5", "D5", "E5", "F5", "G5"].map { "treble:\($0)" })
        #expect(
            names(DrillLevels.new(at: 2))
                == ["F2", "G2", "A2", "B2", "C3", "D3", "E3", "F3", "G3", "A3", "B3", "C4"].map { "bass:\($0)" })
        #expect(
            names(DrillLevels.new(at: 3))
                == ["treble:A5", "treble:B5", "treble:C6", "bass:C2", "bass:D2", "bass:E2"])
        // C4 is shown on either clef.
        #expect(DrillLevels.upTo(2).filter { $0.label == "C4" }.map(\.clef) == [.treble, .bass])

        let accidentals = DrillLevels.new(at: 4)
        #expect(
            accidentals.allSatisfy { !$0.isChord && $0.notes[0].alter != 0 && DrillLevels.isBlack($0.notes[0].midi) })
        #expect(accidentals.contains { $0.id == "treble:F#4" } && accidentals.contains { $0.id == "bass:Bb2" })
        #expect(!accidentals.contains { $0.label == "E#4" || $0.label == "Cb4" || $0.label == "B#3" })
        #expect(accidentals.count == Set(accidentals.map(\.id)).count)
        let naturals = DrillLevels.upTo(3)
        #expect(
            accidentals.allSatisfy { a in
                naturals.contains {
                    $0.clef == a.clef && $0.notes[0].step == a.notes[0].step
                        && $0.notes[0].octave == a.notes[0].octave
                }
            })

        let chords = DrillLevels.new(at: 5)
        #expect(!chords.isEmpty)
        #expect(
            chords.allSatisfy { chord in
                (2...3).contains(chord.notes.count) && chord.notes.allSatisfy { $0.alter == 0 }
                    && chord.notes.last!.midi - chord.notes.first!.midi <= 12
                    && chord.notes.allSatisfy { note in
                        naturals.contains { $0.clef == chord.clef && $0.notes == [note] }
                    }
            })
        #expect(chords.contains { $0.id == "treble:C4 E4 G4" } && chords.contains { $0.id == "bass:C3 C4" })
        #expect(DrillLevels.upTo(5).count == (1...5).map { DrillLevels.new(at: $0).count }.reduce(0, +))
        #expect(
            DrillLevels.name(3) == "Ledger lines" && DrillLevels.name(9) == "Chords" && DrillLevels.name(0) == "Treble")
    }

    @Test func notesAreNamedAndPitchedWithTheirOctave() {
        #expect(DrillNote("C", 0, 4).midi == 60 && DrillNote("B", -1, 3).midi == 58 && DrillNote("F", 1, 4).midi == 66)
        #expect(DrillNote.parse("Bb3")?.name == "Bb3" && DrillNote.parse("H3") == nil)
        #expect(
            DrillNote.name(ofKey: 64) == "E4" && DrillNote.name(ofKey: 61) == "C#4" && DrillNote.name(ofKey: 21) == "A0"
        )
    }

    @Test func aPromptIsNeverTheOneBeforeAndHalfComeFromTheNewNotes() {
        // At the top level with every answer right, the level stays and the choice is plain.
        var drill = NoteDrill(startLevel: 5, seed: 7, setMs: Self.long)
        var previous: String?
        var fresh = 0
        let total = 4000
        let newIds = Set(DrillLevels.new(at: 5).map(\.id))
        for i in 0..<total {
            let prompt = Self.show(&drill, at: Int64(i))!
            #expect(prompt.id != previous)
            previous = prompt.id
            if newIds.contains(prompt.id) { fresh += 1 }
            _ = Self.playRight(&drill, prompt, at: Int64(i))
        }
        #expect(drill.level == 5)
        // Half from the new notes, half from everything (of which the new notes are a share).
        let share = Double(newIds.count) / Double(DrillLevels.upTo(5).count)
        let expected = 0.5 + 0.5 * share
        #expect(abs(Double(fresh) / Double(total) - expected) < 0.04, "\(fresh) of \(total), expected \(expected)")
    }

    /// #275 R1 on Android: a missed prompt comes back within the next three prompts, even when misses overlap.
    @Test(arguments: [1, 3, 5], [0.3, 0.7, 1.0])
    func aMissedPromptComesBackWithinTheNextThree(level: Int, missRate: Double) {
        for seed in UInt64(0)..<40 {
            var drill = NoteDrill(startLevel: level, seed: seed, setMs: Self.long)
            var chance = DrillRandom(seed: seed &+ 1000)
            var shown: [String] = []
            var missedAt: [Int] = []
            for i in 0..<300 {
                let prompt = Self.show(&drill, at: Int64(i))!
                shown.append(prompt.id)
                if Double.random(in: 0..<1, using: &chance) < missRate {
                    // Two wrong keys still count one miss.
                    #expect(drill.played(Self.wrongKey, at: Int64(i)) == .wrong(played: Self.wrongKey))
                    _ = drill.played(Self.wrongKey, at: Int64(i))
                    missedAt.append(i)
                }
                guard case .right(_, _, let first, _) = Self.playRight(&drill, prompt, at: Int64(i)) else {
                    Issue.record("not answered")
                    return
                }
                #expect(first == (missedAt.last != i))
            }
            for i in missedAt where i + 3 < shown.count {
                #expect(
                    shown[(i + 1)...(i + 3)].contains(shown[i]),
                    "seed \(seed): \(shown[i]) missed at \(i) did not come back in \(shown[(i + 1)...(i + 3)])")
            }
        }
    }

    @Test func fiveRightInARowRaiseTheLevelAndTwoMissesInFourLowerIt() {
        var drill = NoteDrill(startLevel: 1, seed: 3, setMs: Self.long)
        var now: Int64 = 0
        func answer(missing: Bool) -> Int {
            now += 1
            let prompt = Self.show(&drill, at: now)!
            if missing { _ = drill.played(Self.wrongKey, at: now) }
            guard case .right(_, _, _, let change) = Self.playRight(&drill, prompt, at: now) else { return 99 }
            return change
        }
        for _ in 0..<4 { #expect(answer(missing: false) == 0) }
        #expect(answer(missing: false) == 1)
        #expect(drill.level == 2 && drill.streak == 0)
        // The count starts again: four more right do not raise it, the fifth does.
        for _ in 0..<4 { #expect(answer(missing: false) == 0) }
        #expect(answer(missing: false) == 1)
        #expect(drill.level == 3)
        // Two misses among the last four lower it, not one.
        #expect(answer(missing: true) == 0)
        #expect(answer(missing: false) == 0)
        #expect(answer(missing: false) == 0)
        #expect(answer(missing: true) == -1)
        #expect(drill.level == 2)
        // A miss five prompts back no longer counts after a change.
        #expect(answer(missing: true) == 0)
        for _ in 0..<3 { #expect(answer(missing: false) == 0) }
        #expect(answer(missing: true) == 0, "the miss four prompts back is out of the last four")
        #expect(answer(missing: true) == -1)
        #expect(drill.level == 1)
        // Never below 1 or above 5.
        #expect(answer(missing: true) == 0 && answer(missing: true) == 0 && drill.level == 1)
        var top = NoteDrill(startLevel: 5, seed: 1, setMs: Self.long)
        for i in 0..<12 {
            let prompt = Self.show(&top, at: Int64(i))!
            if case .right(_, _, _, let change) = Self.playRight(&top, prompt, at: Int64(i)) { #expect(change == 0) }
        }
        #expect(NoteDrill(startLevel: 9).level == 5 && NoteDrill(startLevel: 0).level == 1)
    }

    @Test func aSetStartsWhereTheProfilesLastSetEnded() {
        #expect(DrillRecord.startLevel(after: []) == 1)
        let sets = [
            DrillRecord(finishedAtMs: 10, answered: 5, rightFirstTry: 5, medianMs: 900, startLevel: 1, endLevel: 2),
            DrillRecord(finishedAtMs: 30, answered: 5, rightFirstTry: 5, medianMs: 900, startLevel: 3, endLevel: 4),
            DrillRecord(finishedAtMs: 20, answered: 5, rightFirstTry: 5, medianMs: 900, startLevel: 2, endLevel: 3),
        ]
        #expect(DrillRecord.startLevel(after: sets) == 4)
    }

    @Test func theExactPitchAnswersAndAWrongKeyIsOneMissThatKeepsThePrompt() {
        var drill = NoteDrill(startLevel: 1, seed: 11, setMs: Self.long)
        let prompt = Self.show(&drill, at: 1000)!
        let pitch = prompt.notes[0].midi
        // The same note an octave away is wrong.
        #expect(drill.played(pitch + 12, at: 1200) == .wrong(played: pitch + 12))
        #expect(drill.played(pitch - 1, at: 1300) == .wrong(played: pitch - 1))
        #expect(drill.prompt == prompt)
        #expect(
            drill.played(pitch, at: 2500) == .right(prompt: prompt, responseMs: 1500, firstTry: false, levelChange: 0))
        #expect(drill.prompt == nil)
        #expect(drill.played(pitch, at: 2600) == .ignored)
        let record = drill.record(finishedAtMs: 9)
        #expect(record.answered == 1 && record.rightFirstTry == 0 && record.misses == [prompt.label: 1])
    }

    @Test func aChordIsRightWhenAllItsNotesAreDownTogether() {
        var drill = NoteDrill(startLevel: 5, seed: 2, setMs: Self.long)
        var prompt = Self.show(&drill, at: 0)!
        var now: Int64 = 0
        while !prompt.isChord {
            _ = Self.playRight(&drill, prompt, at: now)
            now += 1
            prompt = Self.show(&drill, at: now)!
        }
        let pitches = prompt.notes.map(\.midi)
        #expect(drill.played(pitches[0], at: now) == .partial)
        // Letting the first go before the last is down is not together.
        drill.released(pitches[0])
        for pitch in pitches.dropFirst().dropLast() { #expect(drill.played(pitch, at: now) == .partial) }
        #expect(drill.played(pitches.last!, at: now) == .partial)
        guard case .right(let answered, _, let first, _) = drill.played(pitches[0], at: now + 700) else {
            Issue.record("the chord was not answered")
            return
        }
        #expect(answered == prompt && first)
    }

    /// Engraving the first prompt must not take time from the minute, and keys before a prompt is on screen do
    /// not answer it.
    @Test func theMinuteStartsWhenTheFirstPromptIsOnScreen() {
        var drill = NoteDrill(startLevel: 1, seed: 4)
        let prompt = drill.next(at: 0)!
        #expect(!drill.hasStarted && drill.remainingMs(at: 5000) == 60_000)
        #expect(drill.played(prompt.notes[0].midi, at: 5000) == .ignored, "answered before it was on screen")
        drill.shown(at: 5000)
        #expect(drill.remainingMs(at: 5000) == 60_000 && drill.remainingMs(at: 35_000) == 30_000)
        #expect(
            drill.played(prompt.notes[0].midi, at: 6200)
                == .right(prompt: prompt, responseMs: 1200, firstTry: true, levelChange: 0))
        // The next prompt's time runs from when it is on screen, not from when it was chosen.
        let second = drill.next(at: 6200)!
        drill.shown(at: 6500)
        #expect(
            drill.played(second.notes[0].midi, at: 7000)
                == .right(prompt: second, responseMs: 500, firstTry: true, levelChange: 0))

        // A prompt still open when the minute ends does not count.
        let open = drill.next(at: 7000)!
        drill.shown(at: 7000)
        _ = drill.played(Self.wrongKey, at: 7100)
        #expect(drill.isOver(at: 65_000) && !drill.isOver(at: 64_999))
        #expect(drill.played(open.notes[0].midi, at: 65_000) == .ignored)
        #expect(drill.next(at: 65_000) == nil)
        let record = drill.record(finishedAtMs: 65_000)
        #expect(record.answered == 2 && record.rightFirstTry == 2 && record.misses.isEmpty && record.medianMs == 850)
    }

    @Test func theSummaryCountsAccuracyMedianLevelsAndTheNotesMissedMost() {
        let record = DrillRecord(
            finishedAtMs: 1, answered: 25, rightFirstTry: 23, medianMs: 1449, startLevel: 1, endLevel: 2,
            misses: ["F2": 2, "A4": 1, "C4": 1, "G3": 1])
        #expect(record.accuracyPercent == 92)
        #expect(record.summaryLine == "92 % · 1.4 s · Bass")
        #expect(record.mostMissed().map { "\($0.label) · \($0.count)" } == ["F2 · 2", "A4 · 1", "C4 · 1"])
        let empty = DrillRecord(
            finishedAtMs: 1, answered: 0, rightFirstTry: 0, medianMs: nil, startLevel: 1, endLevel: 1)
        #expect(empty.accuracyPercent == 0 && empty.summaryLine == "0 % · – · Treble")
        #expect(
            NoteDrill.median([3, 1, 2]) == 2 && NoteDrill.median([4, 1, 3, 2]) == 2 && NoteDrill.median([]) == nil)
    }

    @Test func earlierMissesComeUpMoreOften() {
        func count(_ weak: [String: Int]) -> Int {
            var drill = NoteDrill(startLevel: 1, seed: 5, weakNotes: weak, setMs: Self.long)
            var hits = 0
            for i in 0..<2000 {
                let prompt = Self.show(&drill, at: Int64(i))!
                if prompt.label == "F5" { hits += 1 }
                _ = Self.playRight(&drill, prompt, at: Int64(i))
                if drill.level > 1 {
                    drill = NoteDrill(startLevel: 1, seed: UInt64(i), weakNotes: weak, setMs: Self.long)
                }
            }
            return hits
        }
        // Weight 7 against 1 for each of the other eleven, never twice in a row: about 28 % against 8 %.
        #expect(count(["F5": 3]) > Int(2.5 * Double(count([:]))))
        let sets = (0..<7).map {
            DrillRecord(
                finishedAtMs: Int64($0), answered: 1, rightFirstTry: 0, medianMs: 1, startLevel: 1, endLevel: 1,
                misses: ["F5": 1])
        }
        #expect(DrillRecord.weakNotes(sets) == ["F5": 5], "only the last five sets weigh")
    }

    @Test func theNotationIsOneClefWithTheNotesToTint() {
        let mei = DrillNotation.mei(DrillPrompt(.bass, [DrillNote("F", 1, 3)]))
        #expect(mei.contains(#"clef.shape="F" clef.line="4""#))
        #expect(mei.contains(#"<note xml:id="drill-n0" pname="f" oct="3" accid="s" dur="1"/>"#))
        #expect(!mei.contains("meter"))
        let chord = DrillNotation.mei(
            DrillPrompt(.treble, [DrillNote("G", 0, 4), DrillNote("C", 0, 4), DrillNote("E", 0, 4)]))
        #expect(chord.contains(#"clef.shape="G" clef.line="2""#))
        #expect(
            chord.contains(
                #"<chord xml:id="drill-chord" dur="1"><note xml:id="drill-n0" pname="c" oct="4"/><note xml:id="drill-n1" pname="e" oct="4"/><note xml:id="drill-n2" pname="g" oct="4"/></chord>"#
            ))
    }
}

/// A36 sets per profile: unreadable files are never written over and a deleted profile's sets never come back.
@MainActor
@Suite("A36 note reading sets")
struct DrillSetsTests {
    private static func directory() -> URL {
        FileManager.default.temporaryDirectory.appending(path: "drills-\(UUID().uuidString)")
    }

    private static func set(_ at: Int64, end: Int = 2) -> DrillRecord {
        DrillRecord(
            finishedAtMs: at, answered: 20, rightFirstTry: 18, medianMs: 1300, startLevel: 1, endLevel: end,
            misses: ["F2": 2])
    }

    @Test func setsComeBackNewestFirstAndBadOnesAreLeftOut() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let file = DrillSetsFile(url: dir.appending(path: "drills-default.json"))
        #expect(try file.load().isEmpty)
        let empty = DrillRecord(
            finishedAtMs: 5, answered: 0, rightFirstTry: 0, medianMs: nil, startLevel: 3, endLevel: 3)
        try file.save([Self.set(1), empty, Self.set(9)])
        #expect(try DrillSetsFile(url: file.url).load() == [Self.set(9), empty, Self.set(1)])

        let json: String =
            #"{"version":1,"sets":[{"finishedAt":1,"answered":2,"rightFirstTry":3,"startLevel":1,"endLevel":1},"#
            + #"{"finishedAt":2,"answered":2,"rightFirstTry":1,"startLevel":1,"endLevel":7},"#
            + #"{"finishedAt":3,"answered":2,"rightFirstTry":1,"medianMs":800,"startLevel":2,"endLevel":3,"#
            + #""misses":{"C4":1,"D4":0}}]}"#
        let data = Data(json.utf8)
        #expect(
            try DrillSetsFile.decode(data) == [
                DrillRecord(
                    finishedAtMs: 3, answered: 2, rightFirstTry: 1, medianMs: 800, startLevel: 2, endLevel: 3,
                    misses: ["C4": 1])
            ])
        #expect(throws: HistoryFileError.unreadable) {
            try DrillSetsFile.decode(Data(#"{"version":2,"sets":[]}"#.utf8))
        }
    }

    @Test func aFileThatIsNotADrillsFileIsKeptAsideNotWrittenOver() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let file = DrillSetsFile(url: dir.appending(path: "drills-default.json"))
        try Data("not json".utf8).write(to: file.url)
        #expect(throws: HistoryFileError.setAside(keptAs: "drills-default.json.unreadable")) { try file.load() }
        #expect(
            try String(contentsOf: dir.appending(path: "drills-default.json.unreadable"), encoding: .utf8) == "not json"
        )
    }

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

    /// The fake file: nil when there is none.
    actor Disk {
        var sets: [DrillRecord]?
        var reads = 0
        var writes = 0
        var failReads: Int
        var writing = false
        init(_ sets: [DrillRecord]?, failReads: Int = 0) {
            self.sets = sets
            self.failReads = failReads
        }
        func read() throws -> [DrillRecord] {
            reads += 1
            if failReads > 0 {
                failReads -= 1
                throw CocoaError(.fileReadNoPermission)
            }
            return sets ?? []
        }
        func begin() { writing = true }
        func write(_ value: [DrillRecord]) {
            sets = value
            writes += 1
            writing = false
        }
        func remove() { sets = nil }
    }

    @Test func whenTheSavedSetsCannotBeReadTheyAreNeverOverwritten() async {
        let disk = Disk([Self.set(1)], failReads: 2)
        var problems: [DrillSetsLedger.Problem] = []
        let ledger = DrillSetsLedger(read: { _ in try await disk.read() }, write: { _, sets in await disk.write(sets) })
        ledger.onProblem = { problems.append($0) }

        await ledger.load("mia")
        #expect(problems == [.unreadable] && !ledger.isLoaded("mia"))
        // Not read is not empty: no set may start, not even at level 1.
        #expect(ledger.startLevel("mia", kind: .notes) == nil)
        // A set finished meanwhile is kept and shown, not written over the unread file.
        ledger.add(Self.set(5, end: 3), profileId: "mia")
        await ledger.settle()
        #expect(problems == [.unreadable, .unreadable])
        let unwritten = (await disk.writes, await disk.sets)
        #expect(unwritten.0 == 0 && unwritten.1 == [Self.set(1)])
        #expect(ledger.sets(profileId: "mia") == [Self.set(5, end: 3)])

        // Once it can be read, both are kept and written.
        await ledger.load("mia")
        await ledger.settle()
        #expect(ledger.sets(profileId: "mia") == [Self.set(5, end: 3), Self.set(1)])
        #expect(await disk.sets == [Self.set(5, end: 3), Self.set(1)])
        #expect(DrillRecord.startLevel(after: ledger.sets(profileId: "mia")) == 3)
        #expect(ledger.startLevel("mia", kind: .notes) == 3)
    }

    @Test func aSetFinishedDuringASlowReadIsAddedToWhatItBringsBack() async {
        let disk = Disk([Self.set(1)])
        let gate = Gate()
        let ledger = DrillSetsLedger(
            read: { _ in
                await gate.wait()
                return try await disk.read()
            }, write: { _, sets in await disk.write(sets) })
        let reading = Task { await ledger.load("mia") }
        await Task.yield()
        ledger.add(Self.set(5), profileId: "mia")
        #expect(await disk.writes == 0)
        await gate.release()
        await reading.value
        await ledger.settle()
        let merged = (await disk.sets, await disk.reads)
        #expect(merged.0 == [Self.set(5), Self.set(1)] && merged.1 == 1)
    }

    struct DeleteFailed: Error {}

    /// A save still under way when the profile is deleted finishes before its file is removed, and nothing is
    /// written for it afterwards, so the deleted profile's sets never come back.
    @Test func aSaveInProgressNeverRecreatesADeletedProfilesSets() async throws {
        let disk = Disk([])
        let gate = Gate()
        let ledger = DrillSetsLedger(
            read: { _ in try await disk.read() },
            write: { _, sets in
                await disk.begin()
                await gate.wait()
                await disk.write(sets)
            })
        await ledger.load("mia")
        ledger.add(Self.set(1), profileId: "mia")
        while !(await disk.writing) { await Task.yield() }

        let deletion = Task {
            try await ledger.deleting(profileId: "mia") {
                let finished = await disk.writes
                await disk.remove()
                return finished
            }
        }
        // A set finished while it is being deleted is dropped.
        await Task.yield()
        ledger.add(Self.set(2), profileId: "mia")
        await gate.release()
        #expect(try await deletion.value == 1, "the file was removed while a save was still writing it")
        ledger.add(Self.set(3), profileId: "mia")
        await ledger.load("mia")
        await ledger.settle()
        #expect(await disk.sets == nil, "the deleted profile's sets were written again")
        #expect(await disk.writes == 1)
        #expect(ledger.sets(profileId: "mia").isEmpty)
    }

    @Test func aFailedDeletionKeepsTheSetsAndWritesThemAgain() async {
        let disk = Disk([Self.set(1)])
        let ledger = DrillSetsLedger(read: { _ in try await disk.read() }, write: { _, sets in await disk.write(sets) })
        await ledger.load("mia")
        ledger.add(Self.set(2), profileId: "mia")
        await #expect(throws: DeleteFailed.self) {
            try await ledger.deleting(profileId: "mia") { throw DeleteFailed() }
        }
        await ledger.settle()
        #expect(ledger.sets(profileId: "mia") == [Self.set(2), Self.set(1)])
        #expect(await disk.sets == [Self.set(2), Self.set(1)])
        ledger.add(Self.set(3), profileId: "mia")
        await ledger.settle()
        #expect(await disk.sets?.count == 3)
    }

    @Test func aDeletedProfileTakesItsSetsAlong() throws {
        let dir = Self.directory()
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ProfileStore(directory: dir)
        _ = try store.load()
        let (_, mia) = try store.create(nickname: "Mia", picture: "🐰")
        try DrillSetsFile(url: store.drillsURL(for: Profiles.defaultId)).save([Self.set(1)])
        try DrillSetsFile(url: store.drillsURL(for: mia.id)).save([Self.set(2)])

        _ = try store.delete(id: mia.id)
        #expect(!FileManager.default.fileExists(atPath: store.drillsURL(for: mia.id).path))
        #expect(try DrillSetsFile(url: store.drillsURL(for: Profiles.defaultId)).load() == [Self.set(1)])

        // One left behind by a failed removal goes at the next load; listed profiles keep theirs.
        try DrillSetsFile(url: store.drillsURL(for: "gone1")).save([Self.set(3)])
        _ = try store.load()
        #expect(!FileManager.default.fileExists(atPath: store.drillsURL(for: "gone1").path))
        #expect(try DrillSetsFile(url: store.drillsURL(for: Profiles.defaultId)).load() == [Self.set(1)])
    }
}
