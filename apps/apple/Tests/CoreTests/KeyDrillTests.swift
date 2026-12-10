import Foundation
import Testing

@testable import Practice

/// A37 finding keys drill (docs/ux.md "Keyboard geography drill").
@Suite("A37 finding keys drill")
struct KeyDrillTests {
    private static let long: Int64 = 1_000_000_000

    private static func labels(_ level: Int) -> [String] { KeyLevels.new(at: level).map(\.label) }

    @Test func eachLevelHoldsItsKeys() {
        #expect(Self.labels(1) == ["C4", "D4", "E4", "F4", "G4", "A4", "B4"])
        #expect(Self.labels(2).count == 8 && Self.labels(2).first == "Two black keys · octave 2")
        #expect(KeyLevels.new(at: 2)[1].pitches == [42, 44, 46] && KeyLevels.new(at: 2)[1].together)
        #expect(Self.labels(3).count == 22 && Self.labels(3).first == "C2" && Self.labels(3).last == "C6")
        #expect(!Self.labels(3).contains("C4") && Self.labels(3).contains("C5"))
        #expect(Self.labels(4).count == 40 && Self.labels(4).prefix(2) == ["C#2", "Db2"])
        #expect(Self.labels(4).suffix(2) == ["A#5", "Bb5"])
        let every = KeyLevels.new(at: 5)
        #expect(every.count == 17 && every.allSatisfy { !$0.together && $0.clef == nil })
        #expect(every.first { $0.label == "Every C" }?.pitches == [36, 48, 60, 72, 84])
        #expect(every.first { $0.label == "Every F#" }?.pitches == [42, 54, 66, 78])
        #expect(every.first { $0.label == "Every Eb" }?.display == "Every E♭")
        #expect(KeyLevels.upTo(5).allSatisfy { $0.pitches.allSatisfy { (36...84).contains($0) } })
        #expect(Set(KeyLevels.upTo(5).map(\.id)).count == KeyLevels.upTo(5).count)
        #expect(KeyLevels.upTo(5).allSatisfy { $0.id.hasPrefix("keys:") })
        #expect(DrillPrompt(named: nil, [DrillNote("F", 1, 3)]).display == "F♯3")
        #expect(
            DrillPrompt(named: "Two black keys · octave 3", [DrillNote("C", 1, 3)]).display
                == "Two black keys · octave 3")
        #expect(KeyLevels.name(1) == "Middle octave" && DrillKind.keys.name(9) == "Every octave")
    }

    @Test func aSetDrawsOnlyFindingKeysPromptsAndRisesToTheTop() {
        var drill = NoteDrill(startLevel: 1, seed: 7, setMs: Self.long, kind: .keys)
        let all = Set(KeyLevels.upTo(5).map(\.id))
        for i in 0..<200 {
            let now = Int64(i)
            guard let prompt = drill.next(at: now) else { break }
            drill.shown(at: now)
            #expect(all.contains(prompt.id))
            for pitch in prompt.notes.map(\.midi) { _ = drill.played(pitch, at: now) }
            for pitch in prompt.notes.map(\.midi) { drill.released(pitch) }
        }
        #expect(drill.level == KeyLevels.max)
        #expect(drill.record(finishedAtMs: 1).summaryLine(.keys).hasSuffix("· Every octave"))
    }

    @Test func everyKeyOfAnEveryPromptIsFoundInAnyOrderAndAMissCountsOnce() {
        var drill = NoteDrill(startLevel: 5, seed: 1, setMs: Self.long, kind: .keys)
        var now: Int64 = 0
        var prompt: DrillPrompt
        repeat {
            now += 1
            prompt = drill.next(at: now)!
            drill.shown(at: now)
            if prompt.label == "Every F#" { break }
            for pitch in prompt.notes.map(\.midi) { _ = drill.played(pitch, at: now) }
            for pitch in prompt.notes.map(\.midi) { drill.released(pitch) }
        } while now < 500
        #expect(prompt.label == "Every F#")
        // Found one by one, released in between, in any order.
        #expect(drill.played(66, at: now) == .partial)
        drill.released(66)
        #expect(drill.played(66, at: now) == .ignored, "a key already found")
        #expect(drill.played(43, at: now) == .wrong(played: 43))
        #expect(drill.played(42, at: now) == .partial)
        drill.released(42)
        #expect(drill.played(43, at: now) == .wrong(played: 43))
        #expect(drill.played(78, at: now) == .partial)
        #expect(drill.found == [42, 66, 78])
        now += 2000
        #expect(drill.played(54, at: now) == .right(prompt: prompt, responseMs: 2000, firstTry: false, levelChange: 0))
        #expect(drill.prompt == nil)
        #expect(drill.record(finishedAtMs: 1).misses["Every F#"] == 1)
        _ = drill.next(at: now)
        #expect(drill.found.isEmpty)
    }

    @Test func aBlackKeyGroupGoesDownTogether() {
        var drill = NoteDrill(startLevel: 2, seed: 3, setMs: Self.long, kind: .keys)
        var now: Int64 = 0
        var prompt: DrillPrompt
        repeat {
            now += 1
            prompt = drill.next(at: now)!
            drill.shown(at: now)
            if prompt.isChord { break }
            _ = drill.played(prompt.notes[0].midi, at: now)
            drill.released(prompt.notes[0].midi)
        } while now < 500
        #expect(prompt.isChord && prompt.together)
        let keys = prompt.notes.map(\.midi)
        #expect(drill.played(keys[0], at: now) == .partial)
        drill.released(keys[0])
        for key in keys.dropFirst() { #expect(drill.played(key, at: now) == .partial) }
        guard case .right(_, _, let first, _) = drill.played(keys[0], at: now) else {
            Issue.record("the group should be right once all its keys are down")
            return
        }
        #expect(first)
    }

    @Test func findingKeysSetsAreKeptApartAndGoWithTheProfile() throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: "keydrill-\(UUID().uuidString)")
        defer { try? FileManager.default.removeItem(at: dir) }
        let store = ProfileStore(directory: dir)
        _ = try store.load()
        let (_, mia) = try store.create(nickname: "Mia", picture: "🐰")
        #expect(store.keysURL(for: mia.id).lastPathComponent == "keys-\(mia.id).json")
        let set = DrillRecord(
            finishedAtMs: 5, answered: 3, rightFirstTry: 2, medianMs: 1100, startLevel: 1, endLevel: 3,
            misses: ["Every F#": 2])
        for id in [Profiles.defaultId, mia.id] {
            try DrillSetsFile(url: store.keysURL(for: id), kind: .keys).save([set])
        }
        #expect(try DrillSetsFile(url: store.keysURL(for: mia.id), kind: .keys).load() == [set])
        #expect(try DrillSetsFile(url: store.drillsURL(for: mia.id)).load().isEmpty)
        #expect(set.summaryLine(.keys) == "67 % · 1.1 s · Naturals")
        #expect(DrillRecord.startLevel(after: [set], kind: .keys) == 3)

        _ = try store.delete(id: mia.id)
        #expect(!FileManager.default.fileExists(atPath: store.keysURL(for: mia.id).path))
        // One left behind by a failed removal goes at the next load; listed profiles keep theirs.
        try DrillSetsFile(url: store.keysURL(for: "gone1"), kind: .keys).save([set])
        _ = try store.load()
        #expect(!FileManager.default.fileExists(atPath: store.keysURL(for: "gone1").path))
        #expect(try DrillSetsFile(url: store.keysURL(for: Profiles.defaultId), kind: .keys).load() == [set])
    }

    @Test func aNamedPromptIsNeverEngraved() {
        // Note reading prompts keep their clef and MEI; finding keys prompts have none.
        #expect(DrillLevels.upTo(5).allSatisfy { $0.clef != nil })
        #expect(KeyLevels.upTo(5).allSatisfy { $0.clef == nil })
        #expect(DrillNotation.mei(DrillLevels.new(at: 1)[0]).contains(#"clef.shape="G""#))
    }
}
