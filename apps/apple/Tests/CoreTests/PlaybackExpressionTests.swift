import Foundation
import InputCore
import PlaybackCore
import Practice
import ScoreCore
import Testing

/// Demo playback follows the score's pedal marks, dynamics and articulations (A33). Pedal is never graded.
@Suite("Demo expression")
struct PlaybackExpressionTests {
    /// One 4/4 measure played twice, the second time at half the tempo: a pp/f opening (per staff), an
    /// sf that is not a level, mf from beat 3; staccato, an accented chord and marcato; the pedal down
    /// on beat 1, changed at beat 2.5 and lifted at the end of the bar.
    static let mei = [
        #"<mei><music><body><mdiv><score>"#,
        #"<scoreDef meter.count="4" meter.unit="4"><staffGrp><staffDef n="1"/><staffDef n="2"/></staffGrp></scoreDef>"#,
        #"<section><measure xml:id="m1" n="1">"#,
        #"<staff n="1"><layer n="1">"#,
        #"<note xml:id="a"/>"#,
        #"<note xml:id="b"><artic artic="stacc"/></note>"#,
        #"<chord xml:id="ch"><note xml:id="c"/><note xml:id="d"/><artic artic="acc"/></chord>"#,
        #"<note xml:id="e" artic="marc"/>"#,
        #"</layer></staff>"#,
        #"<staff n="2"><layer n="1"><note xml:id="f"/></layer></staff>"#,
        #"<dynam staff="1" tstamp="1" val="33">pp</dynam>"#,
        #"<dynam staff="2" tstamp="1"><rend>f</rend></dynam>"#,
        #"<dynam staff="1" tstamp="2">sf</dynam>"#,
        #"<dynam staff="1" tstamp="3">mf</dynam>"#,
        #"<pedal staff="2" tstamp="1" dir="down"/>"#,
        #"<pedal staff="2" tstamp="2.5" dir="bounce"/>"#,
        #"<pedal staff="2" tstamp="5" dir="up"/>"#,
        #"</measure></section>"#,
        #"</score></mdiv></body></music></mei>"#,
    ].joined(separator: "\n")

    static let timemap = [
        #"[{"qstamp":0,"tstamp":0,"measureOn":"m1","on":["a","f"],"tempo":120},"#,
        #"{"qstamp":1,"tstamp":500,"on":["b"],"off":["a"]},"#,
        #"{"qstamp":2,"tstamp":1000,"on":["c","d"],"off":["b"]},"#,
        #"{"qstamp":3,"tstamp":1500,"on":["e"],"off":["c","d"]},"#,
        #"{"qstamp":4,"tstamp":2000,"measureOn":"m1","off":["e","f"],"tempo":60},"#,
        #"{"qstamp":5,"tstamp":3000},"#,
        #"{"qstamp":8,"tstamp":6000}]"#,
    ].joined(separator: "\n")

    static let pitches: [String: UInt8] = ["a": 60, "b": 62, "c": 64, "d": 67, "e": 72, "f": 48]

    static func schedule(hands: HandSelection = .both) throws -> PlaybackSchedule {
        PlaybackSchedule(
            timemap: try TimemapEntry.decode(Data(timemap.utf8)), mei: try MEIIndex(mei: Data(mei.utf8)),
            pitches: pitches, hands: hands)
    }

    @Test func dynamicsAndAccentsSetVelocityAndStaccatoShortens() throws {
        let notes = Dictionary(grouping: try Self.schedule().notes, by: \.noteID).mapValues { $0[0] }
        // Each staff takes its own mark at the opening; the sf is not a level.
        #expect(notes["a"]?.velocity == 33)
        #expect(notes["f"]?.velocity == 96)
        #expect(notes["b"]?.velocity == 33)
        // mf from beat 3, plus the chord's accent for both its notes, and marcato.
        #expect(notes["c"]?.velocity == 100)
        #expect(notes["d"]?.velocity == 100)
        #expect(notes["e"]?.velocity == 110)
        #expect(notes["b"]?.endMs == 750)
        #expect(notes["a"]?.endMs == 500)
    }

    @Test func pedalMarksBecomeSustainOnEveryPassAtItsTempo() throws {
        let pedals = try Self.schedule().pedals.map { "\(Int($0.timeMs))\($0.down ? "v" : "^")" }
        #expect(pedals == ["0v", "750^", "750v", "2000^", "2000v", "3500^", "3500v", "6000^"])
        // The pedal is not a hand's: it plays with one hand too.
        #expect(try Self.schedule(hands: .right).pedals.count == pedals.count)
    }

    @Test func theCursorSendsTheseInOrderAndLiftsThePedalWhenItStops() throws {
        var cursor = DemoCursor(schedule: try Self.schedule())
        #expect(
            cursor.advance(to: 0) == [.pedal(down: true), .on(pitch: 48, velocity: 96), .on(pitch: 60, velocity: 33)])
        #expect(
            cursor.advance(to: 750) == [
                .off(pitch: 60), .on(pitch: 62, velocity: 33), .off(pitch: 62), .pedal(down: false), .pedal(down: true),
            ])

        // Pause with the pedal down: notes off, then the pedal up; resume presses it again first.
        let paused = cursor.silence()
        #expect(paused == [.off(pitch: 48), .pedal(down: false)])
        #expect(cursor.resume() == [.pedal(down: true), .on(pitch: 48, velocity: 96)])

        // Stop (back to the start) lifts it; playing again presses it with the first notes.
        #expect(cursor.seek(to: 0).last == .pedal(down: false))
        #expect(!cursor.pedalDown)
        #expect(cursor.resume().isEmpty)
        #expect(cursor.advance(to: 0).first == .pedal(down: true))

        // Seeking into the second pass restores the pedal the score holds there.
        _ = cursor.seek(to: 4000)
        #expect(cursor.resume() == [.pedal(down: true)])
        let rest = cursor.advance(to: .infinity)
        #expect(rest == [.pedal(down: false)])
        #expect(!cursor.pedalDown)
    }

    @Test func aScoreWithoutMarksPlaysAsBefore() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("minuet-in-g")
        let schedule = PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches)
        #expect(schedule.pedals.isEmpty)
        #expect(schedule.notes.allSatisfy { $0.velocity == PlaybackSchedule.defaultVelocity })
        var cursor = DemoCursor(schedule: schedule)
        var actions = cursor.advance(to: schedule.durationMs / 2)
        actions += cursor.silence() + cursor.resume() + cursor.seek(to: 0)
        // No CC64 reaches a piano for a score without pedal marks.
        #expect(!actions.contains { if case .pedal = $0 { true } else { false } })
    }
}

@Suite("Piano sustain (R7)")
@MainActor
struct PianoSustainTests {
    let piano = DemoEndpoint(id: 2, name: "FP-10", device: 100)

    final class Wire {
        var sent: [PianoMessage] = []
    }

    @Test func everyReleaseLiftsThePedalBeforeAllNotesOff() {
        let wire = Wire()
        let outputs = PianoOutputs { message, _ in
            wire.sent.append(message)
            return nil
        }
        let run = outputs.startRun(on: piano)
        run.allNotesOff()
        #expect(wire.sent == [.sustain(false), .allNotesOff], "CC64 0 even without a pedal (R7.2)")

        wire.sent = []
        run.sustain(true)
        run.noteOn(60, velocity: 33)
        run.noteOff(60)
        run.allNotesOff()
        #expect(wire.sent == [.sustain(true), .noteOn(60, velocity: 33), .noteOff(60), .sustain(false), .allNotesOff])

        wire.sent = []
        run.sustain(true)
        outputs.cleanUp(piano)
        #expect(wire.sent == [.sustain(true), .sustain(false), .allNotesOff, .sustain(false), .allNotesOff])
        #expect(MIDIEncoder.sustain(down: true) == 0x20B0_407F)
        #expect(MIDIEncoder.sustain(down: false) == 0x20B0_4000)
    }

    /// A failed lift keeps the piano listed as maybe sounding, with its cause, through a successful CC123
    /// and the run's retirement, until a lift reaches the piano (the next clean-up or demo tries again).
    @Test func aFailedPedalLiftOutlastsAllNotesOffUntilALiftReachesThePiano() {
        let wire = Wire()
        var liftFails = true
        let outputs = PianoOutputs { message, _ in
            wire.sent.append(message)
            return message == .sustain(false) && liftFails ? "Could not send" : nil
        }
        let run = outputs.startRun(on: piano)
        run.sustain(true)
        run.noteOn(60, velocity: 80)
        run.allNotesOff()
        #expect(wire.sent == [.sustain(true), .noteOn(60, velocity: 80), .sustain(false), .allNotesOff])
        #expect(outputs.health.unreleased == [piano], "CC123 reached the piano, but the pedal is still down")
        #expect(outputs.health.pedalFailures == [.init(piano: piano, error: "Could not send")])
        #expect(outputs.health.cleanupFailures.isEmpty)

        // Clean-up retires the run (its lift fails again) and tries once more: the warning stays.
        wire.sent = []
        #expect(outputs.cleanUp(piano) == nil)
        #expect(wire.sent == [.sustain(false), .allNotesOff, .sustain(false), .allNotesOff])
        #expect(run.isRetired)
        #expect(outputs.health.unreleased == [piano])
        #expect(outputs.health.pedalFailures.map(\.piano) == [piano])

        // The next demo's check lifts it once the piano takes it.
        liftFails = false
        wire.sent = []
        #expect(outputs.demoOutput(for: piano) == .device(notice: .faulted(piano: piano.name, cause: "Could not send")))
        outputs.reconnected()
        #expect(outputs.demoOutput(for: piano) == .piano(piano))
        #expect(wire.sent == [.allNotesOff, .sustain(false)])
        #expect(outputs.health.unreleased.isEmpty)
        #expect(outputs.health.pedalFailures.isEmpty)
        #expect(!outputs.health.pedalHeld(on: piano))

        // A later clean-up still sends Sustain Off then CC123 (R7.2), and nothing is reported.
        wire.sent = []
        outputs.cleanUp(piano)
        #expect(wire.sent == [.sustain(false), .allNotesOff])
        #expect(outputs.health == OutputHealth())
    }

    @Test func aFailedLiftWithoutAPressIsNotAWarning() {
        var health = OutputHealth()
        health.record(.pedalUp, to: piano, error: "Could not send")
        #expect(health.unreleased.isEmpty)
        #expect(health.pedalFailures.isEmpty)
        health.record(.pedalDown, to: piano, error: nil)
        health.record(.pedalUp, to: piano, error: "Could not send")
        health.record(.allNotesOff, to: piano, error: nil)
        #expect(health.unreleased == [piano])
        health.record(.pedalUp, to: piano, error: nil)
        #expect(health.unreleased.isEmpty)
        #expect(health.pedalFailures.isEmpty)
    }
}
