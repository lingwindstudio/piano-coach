import Foundation
import PlaybackCore
import Practice
import ScoreCore
import Testing

/// Listen plays only the chosen section (P2): its span in the demo schedule, and a cursor held to it.
struct PlaybackSectionTests {
    private static func log(_ actions: [NoteAction]) -> [String] {
        actions.map {
            switch $0 {
            case .on(let pitch, _): "+\(pitch)"
            case .off(let pitch): "-\(pitch)"
            case .pedal(let down): down ? "pedal+" : "pedal-"
            }
        }
    }

    @Test func aSectionPlaysOnlyItsMeasures() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("c-major-scale")
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches, hands: .right)
        let starts = schedule.measures.map(\.timeMs)
        let span = try #require(schedule.span(of: Section(from: 2, to: 3), measureNumbers: mei.measureNumberByID))
        #expect(span == starts[1]..<starts[3])
        // Without repeats a section keeps either direction; the last measure runs to the end; a missing one is nil.
        #expect(schedule.span(of: Section(from: 3, to: 2), measureNumbers: mei.measureNumberByID) == span)
        #expect(
            schedule.span(of: Section(from: 4, to: 4), measureNumbers: mei.measureNumberByID)
                == starts[3]..<schedule.durationMs)
        #expect(schedule.span(of: Section(from: 9, to: 9), measureNumbers: mei.measureNumberByID) == nil)

        var cursor = DemoCursor(schedule: schedule, span: span)
        #expect(cursor.positionMs == span.lowerBound && !cursor.isAtEnd)
        let played = Self.log(cursor.advance(to: .infinity) + cursor.silence())
        #expect(
            played == [67, 69, 71, 72, 72, 71, 69, 67].flatMap { ["+\($0)", "-\($0)"] }, "\(played)")
        #expect(cursor.positionMs == span.upperBound && cursor.isAtEnd)

        // Played again from the section's start: nothing from before it is struck again.
        _ = cursor.seek(to: cursor.startMs)
        #expect(cursor.resume().isEmpty)
        #expect(Self.log(cursor.advance(to: span.lowerBound)) == ["+67"])
    }

    /// `PlaybackExpressionTests`' measure is played twice (0–2 s, then 2–6 s at half the tempo), with the pedal.
    @Test func withRepeatsASectionStartsAtTheChosenPass() throws {
        let schedule = try PlaybackExpressionTests.schedule()
        let numbers = ["m1": 1]
        #expect(schedule.span(of: Section(from: 1, to: 1), measureNumbers: numbers) == 0..<2000)
        #expect(schedule.span(of: Section(from: 1, to: 1, fromOccurrence: 2), measureNumbers: numbers) == 2000..<6000)
        #expect(schedule.span(of: Section(from: 1, to: 1, fromOccurrence: 3), measureNumbers: numbers) == nil)
    }

    @Test func aPedalHeldIntoTheSpanIsPressedAndNothingAfterItSounds() throws {
        var cursor = DemoCursor(schedule: try PlaybackExpressionTests.schedule(), span: 1000..<1500)
        // Down since 750 ms; the notes struck before the span are not struck again.
        #expect(Self.log(cursor.resume()) == ["pedal+"])
        let played = Self.log(cursor.advance(to: .infinity) + cursor.silence())
        // The chord at 1 s plays; the marcato note at the end of the span and the lift at 2 s do not.
        #expect(played == ["+64", "+67", "-64", "-67", "pedal-"], "\(played)")
        #expect(cursor.isAtEnd && cursor.positionMs == 1500)
    }

    /// M0 #266 R1: with repeats the ends move independently, so a chosen section may never be played in that
    /// order. It then plays nothing; only no section at all plays the whole piece.
    @Test func anUnplayableSectionPlaysNothingRatherThanTheWholePiece() throws {
        let meiXML = PlaybackExpressionTests.mei.replacingOccurrences(
            of: "</measure></section>",
            with: """
                </measure><measure xml:id="m2" n="2"><staff n="1"><layer n="1">
                <rest dur="1"/></layer></staff></measure></section>
                """)
        let map = PlaybackExpressionTests.timemap.replacingOccurrences(
            of: #"{"qstamp":8,"tstamp":6000}]"#,
            with: #"{"qstamp":8,"tstamp":6000,"measureOn":"m2"},{"qstamp":12,"tstamp":10000}]"#)
        let mei = try MEIIndex(mei: Data(meiXML.utf8))
        let schedule = PlaybackSchedule(
            timemap: try TimemapEntry.decode(Data(map.utf8)), mei: mei, pitches: PlaybackExpressionTests.pitches)
        #expect(schedule.measures.map { mei.measureNumberByID[$0.measureID] } == [1, 1, 2])
        func attacks(_ range: ListenRange) -> Int {
            var cursor = DemoCursor(schedule: schedule, span: range.span)
            return cursor.advance(to: .infinity).filter { if case .on = $0 { true } else { false } }.count
        }

        let unplayable = schedule.listenRange(of: Section(from: 2, to: 1), measureNumbers: mei.measureNumberByID)
        #expect(unplayable == .unplayable)
        #expect(attacks(unplayable) == 0)
        let whole = schedule.listenRange(of: nil, measureNumbers: mei.measureNumberByID)
        #expect(whole == .wholePiece)
        #expect(attacks(whole) == 6)
        #expect(
            schedule.listenRange(of: Section(from: 1, to: 2), measureNumbers: mei.measureNumberByID)
                == .section(0..<10000))
    }
}
