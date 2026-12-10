import Foundation
import InputCore
import PlaybackCore
import Practice
import ScoreCore
import Testing

/// A take plays back on the demo output with its cursor, and Compare follows it with the demo (P17).
@Suite("P17 take playback")
struct TakePlaybackTests {
    private static func log(_ actions: [NoteAction]) -> [String] {
        actions.map {
            switch $0 {
            case .on(let pitch, let velocity): "+\(pitch)/\(velocity)"
            case .off(let pitch): "-\(pitch)"
            case .pedal(let down): down ? "pedal+" : "pedal-"
            }
        }
    }

    private static func take(_ events: [TakeEvent], tempo: Int? = 100) -> Take {
        Take(
            id: "t", scoreId: "s", recordedAtMs: 1_800_000_000_000, hands: .right, section: nil, tempoPercent: tempo,
            accuracy: 1, events: events)
    }

    @Test func aTakePlaysItsKeysPedalAndCursor() {
        let take = Self.take([
            TakeEvent(0, .cursor, 0), TakeEvent(100, .on, 60, velocity: 70), TakeEvent(150, .pedal, 100),
            TakeEvent(300, .cursor, 1), TakeEvent(300, .off, 60), TakeEvent(320, .on, 62, velocity: 90),
            TakeEvent(500, .off, 62), TakeEvent(600, .pedal, 0),
        ])
        let plan = TakePlayback.plan(take) { index in index < 2 ? (["n\(index)"], "m\(index)") : nil }
        #expect(plan.demoFromMs == nil)
        #expect(plan.schedule.durationMs == 600)
        #expect(plan.schedule.frames.map(\.timeMs) == [0, 300, 600])
        #expect(plan.schedule.frames.map(\.noteIDs) == [["n0"], ["n1"], []])
        #expect(plan.schedule.measures.map(\.measureID) == ["m0", "m1"])
        var cursor = DemoCursor(schedule: plan.schedule)
        #expect(Self.log(cursor.advance(to: 200)) == ["+60/70", "pedal+"])
        #expect(Self.log(cursor.advance(to: 400)) == ["-60", "+62/90"])
        #expect(Self.log(cursor.advance(to: 700)) == ["-62", "pedal-"])
        #expect(cursor.isAtEnd)
    }

    @Test func aKeyStruckTwiceSoundsTwiceUntilItsLastRelease() {
        // Two channels strike 60 while it sounds: the replay strikes it again and holds it until the second release.
        let take = Self.take([
            TakeEvent(0, .on, 60, velocity: 50), TakeEvent(100, .on, 60, velocity: 80), TakeEvent(200, .off, 60),
            TakeEvent(400, .off, 60),
        ])
        var cursor = DemoCursor(schedule: TakePlayback.plan(take) { _ in nil }.schedule)
        #expect(Self.log(cursor.advance(to: 150)) == ["+60/50", "-60", "+60/80"])
        #expect(Self.log(cursor.advance(to: 300)).isEmpty)
        #expect(Self.log(cursor.advance(to: 400)) == ["-60"])
    }

    @Test func aWaitModeTakePlaysLongSilencesShort() {
        let take = Self.take(
            [
                TakeEvent(0, .on, 60, velocity: 64), TakeEvent(100, .off, 60), TakeEvent(10_100, .on, 62, velocity: 64),
                TakeEvent(10_200, .off, 62),
            ], tempo: nil)
        let notes = TakePlayback.plan(take) { _ in nil }.schedule.notes
        #expect(notes.map(\.startMs) == [0, 1100])
    }

    @Test func compareFollowsTheTakeWithTheSectionsDemoAtTheTakesTempo() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("c-major-scale")
        let demo = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches, hands: .right)
        let span = try #require(demo.span(of: Section(from: 2, to: 2), measureNumbers: mei.measureNumberByID))
        let take = Self.take([TakeEvent(0, .on, 67, velocity: 64), TakeEvent(400, .off, 67)], tempo: 50)
        let plan = TakePlayback.plan(
            take, cursor: { _ in nil }, demo: TakePlayback.Demo(schedule: demo, span: span, speed: 0.5))
        let from = try #require(plan.demoFromMs)
        #expect(from == 400 + TakePlayback.comparePauseMs)
        #expect(plan.schedule.durationMs == from + (span.upperBound - span.lowerBound) * 2)
        let demoNotes = plan.schedule.notes.filter { $0.startMs >= from }
        let expected = demo.notes.filter { span.contains($0.startMs) }
        #expect(demoNotes.map(\.pitch) == expected.map(\.pitch))
        #expect(demoNotes.map(\.startMs) == expected.map { from + ($0.startMs - span.lowerBound) * 2 })
        #expect(plan.schedule.measureID(at: from) == demo.measureID(at: span.lowerBound))
        var cursor = DemoCursor(schedule: plan.schedule)
        let played = Self.log(cursor.advance(to: .infinity) + cursor.silence())
        #expect(played.filter { $0.hasPrefix("+") }.count == 1 + expected.count, "\(played)")
    }

    @Test func pedalMessagesAreDecodedFromBothProtocols() {
        let midi1 = MIDIEncoder.sustain(down: true)
        let midi2a: UInt32 = (0x4 << 28) | (0xB << 20) | (64 << 8)
        let words = [midi1, MIDIEncoder.noteOn(pitch: 60, velocity: 1), midi2a, 0x8000_0000, MIDIEncoder.allNotesOff()]
        #expect(MIDIDecoder.sustain(words: words) == [127, 64])
    }
}
