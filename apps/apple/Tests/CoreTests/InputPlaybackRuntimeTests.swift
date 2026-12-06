import Foundation
import InputCore
import PlaybackCore
import Testing

@Suite("Input connection (R2.3)")
struct ConnectionGateTests {
    @Test func staleConnectionNotesAreDropped() throws {
        let fixture = try Fixtures.json("input/connection-switch.json") as! [String: Any]
        let steps = fixture["steps"] as! [[String: Any]]
        var gate = ConnectionGate()
        var tags: [Int] = []
        var checked = 0
        for step in steps {
            switch step["op"] as! String {
            case "connect":
                tags.append(gate.open())
            case "disconnect", "lost":
                gate.close()
            case "note":
                let tag = tags[(step["connection"] as! Int) - 1]
                #expect(gate.accepts(tag: tag) == (step["delivered"] as! Bool), "pitch \(step["pitch"]!)")
                checked += 1
            default:
                Issue.record("unknown op \(step)")
            }
        }
        #expect(checked == 9)
        #expect(!gate.accepts(tag: 0))
    }
}

/// Records what a `NoteOutput` would be asked to play.
private struct FakeOutput {
    var sounding: Set<UInt8> = []
    var log: [NoteAction] = []

    mutating func apply(_ actions: [NoteAction]) {
        for action in actions {
            log.append(action)
            switch action {
            case .on(let pitch, _):
                sounding.insert(pitch)
            case .off(let pitch):
                sounding.remove(pitch)
            case .pedal:
                break
            }
        }
    }
}

@Suite("Demo cursor")
struct DemoCursorTests {
    private func schedule() throws -> PlaybackSchedule {
        let (timemap, mei, pitches) = try Fixtures.verovio("minuet-in-g")
        return PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches)
    }

    @Test func pauseAndResumeKeepHeldNotes() throws {
        let schedule = try schedule()
        let held = try #require(schedule.notes.first { $0.endMs - $0.startMs > 2 })
        let middle = (held.startMs + held.endMs) / 2
        var cursor = DemoCursor(schedule: schedule)
        var output = FakeOutput()

        output.apply(cursor.advance(to: middle))
        #expect(output.sounding.contains(held.pitch))

        output.apply(cursor.silence())
        #expect(output.sounding.isEmpty)
        #expect(cursor.positionMs == middle)

        output.apply(cursor.resume())
        #expect(output.sounding == Set(schedule.notesSounding(at: middle).map(\.pitch)))
        #expect(output.sounding.contains(held.pitch))

        output.apply(cursor.advance(to: held.endMs))
        #expect(output.log.last { $0 == .off(pitch: held.pitch) } != nil)
    }

    @Test func playingToTheEndLeavesNothingSounding() throws {
        let schedule = try schedule()
        var cursor = DemoCursor(schedule: schedule)
        var output = FakeOutput()
        var time = 0.0
        while !cursor.isAtEnd {
            time += 37
            output.apply(cursor.advance(to: time))
            if Int(time) % 1000 < 37 {
                output.apply(cursor.silence())
                output.apply(cursor.resume())
            }
        }
        #expect(output.sounding.isEmpty)
        let ons = output.log.filter { if case .on = $0 { true } else { false } }.count
        let offs = output.log.count - ons
        #expect(ons == offs)
        #expect(ons >= schedule.notes.count)
    }

    @Test func resumeAtAPlayedOnsetStrikesItAgain() throws {
        let schedule = try schedule()
        let start = schedule.notes[0].startMs
        let first = Set(schedule.notes.filter { $0.startMs == start && $0.endMs > start }.map(\.pitch))
        var cursor = DemoCursor(schedule: schedule)
        var output = FakeOutput()

        output.apply(cursor.advance(to: start))
        #expect(output.sounding == first)
        output.apply(cursor.silence())
        output.apply(cursor.resume())
        #expect(output.sounding == first)
        #expect(output.log.count == first.count * 3)
    }

    @Test func resumeBeforeAnOnsetLeavesItToAdvance() throws {
        let schedule = try schedule()
        let start = schedule.notes[0].startMs
        var cursor = DemoCursor(schedule: schedule)
        _ = cursor.seek(to: start)
        #expect(cursor.resume().isEmpty)
        let ons = cursor.advance(to: start)
        #expect(Set(ons).count == ons.count)
        #expect(!ons.isEmpty)
    }

    @Test func seekReleasesAndRestartsFromThere() throws {
        let schedule = try schedule()
        var cursor = DemoCursor(schedule: schedule)
        var output = FakeOutput()
        output.apply(cursor.advance(to: schedule.durationMs / 2))
        output.apply(cursor.seek(to: 0))
        #expect(output.sounding.isEmpty)
        #expect(cursor.positionMs == 0)
        let first = schedule.notes.filter { $0.startMs == schedule.notes[0].startMs }
        output.apply(cursor.advance(to: schedule.notes[0].startMs))
        #expect(output.sounding == Set(first.map(\.pitch)))
    }
}

@Suite("Demo route")
struct DemoRouteTests {
    private let fp10In = DemoEndpoint(id: 1, name: "FP-10", device: 100)
    private let fp10Out = DemoEndpoint(id: 2, name: "FP-10", device: 100)
    private let otherOut = DemoEndpoint(id: 3, name: "Synth", device: 200)

    @Test func noPianoPlaysOnThisDevice() {
        #expect(DemoRoute(connected: nil, destinations: [fp10Out, otherOut]) == .speaker)
    }

    @Test func connectedPianoPlaysTheDemoItself() {
        #expect(DemoRoute(connected: fp10In, destinations: [otherOut, fp10Out]) == .piano(2))
    }

    @Test func outputIsTheSameDeviceEvenWhenNamesDiffer() {
        let port2 = DemoEndpoint(id: 4, name: "FP-10 Port 2", device: 100)
        let sameName = DemoEndpoint(id: 5, name: "FP-10", device: 300)
        #expect(DemoRoute(connected: fp10In, destinations: [sameName, port2]) == .piano(4))
    }

    @Test func virtualEndpointsPairByName() {
        let fakeIn = DemoEndpoint(id: 10, name: "Fake Piano", device: nil)
        let fakeOut = DemoEndpoint(id: 11, name: "Fake Piano", device: nil)
        #expect(DemoRoute(connected: fakeIn, destinations: [otherOut, fakeOut]) == .piano(11))
    }

    @Test func pianoWithoutAnOutputFallsBackToThisDevice() {
        let offline = DemoEndpoint(id: 2, name: "FP-10", device: 100, isOffline: true)
        #expect(DemoRoute(connected: fp10In, destinations: [otherOut]) == .speaker)
        #expect(DemoRoute(connected: fp10In, destinations: [offline, otherOut]) == .speaker)
    }

    @Test func aSameNamedOutputOfAnotherDeviceIsNotTheConnectedPiano() {
        let otherFP10 = DemoEndpoint(id: 5, name: "FP-10", device: 300)
        #expect(DemoRoute(connected: fp10In, destinations: [otherFP10]) == .speaker)
    }

    @Test func nameFallbackNeedsASingleCandidate() {
        let fakeIn = DemoEndpoint(id: 10, name: "Fake Piano", device: nil)
        let first = DemoEndpoint(id: 11, name: "Fake Piano", device: nil)
        let second = DemoEndpoint(id: 12, name: "Fake Piano", device: nil)
        #expect(DemoRoute(connected: fakeIn, destinations: [first, second]) == .speaker)
        let offlineSecond = DemoEndpoint(id: 12, name: "Fake Piano", device: nil, isOffline: true)
        #expect(DemoRoute(connected: fakeIn, destinations: [first, offlineSecond]) == .piano(11))
    }
}

@Suite("Output health")
struct OutputHealthTests {
    let piano = DemoEndpoint(id: 2, name: "FP-10", device: 100)

    @Test func aFailedReleaseStaysUntilAllNotesOffReachesThatPiano() {
        var health = OutputHealth()
        health.record(.note, to: piano, ok: true)
        health.record(.noteOff, to: piano, ok: false)
        health.record(.note, to: piano, ok: true)
        health.record(.noteOff, to: piano, ok: true)
        health.record(.allNotesOff, to: DemoEndpoint(id: 9, name: "Other", device: nil), ok: true)
        #expect(health.unreleased == [piano])
        health.record(.allNotesOff, to: piano, ok: true)
        #expect(health.unreleased.isEmpty)
    }

    @Test func onlyAPianoThatWasSentANoteCanBeLeftSounding() {
        var health = OutputHealth()
        health.record(.allNotesOff, to: piano, ok: false)
        health.record(.note, to: piano, ok: false)
        health.record(.noteOff, to: piano, ok: false)
        #expect(health.unreleased.isEmpty)
        health.record(.note, to: piano, ok: true)
        health.record(.allNotesOff, to: piano, ok: false)
        #expect(health.unreleased == [piano])
        health.record(.allNotesOff, to: piano, ok: true)
        health.record(.allNotesOff, to: piano, ok: false)
        #expect(health.unreleased.isEmpty)
    }
}

/// `MIDIManager` lets go of a piano (disconnect, piano gone, background, quit) only through
/// `PianoOutputs.cleanUp`; `MIDIDeviceOutput` sends a demo run only through `PianoRun`.
@Suite("Piano cleanup (R7)")
@MainActor
struct PianoCleanupTests {
    let piano = DemoEndpoint(id: 2, name: "FP-10", device: 100)

    final class Wire {
        var sent: [PianoMessage] = []
        var failing: (PianoMessage) -> Bool = { _ in false }
    }

    func outputs(_ wire: Wire) -> PianoOutputs {
        PianoOutputs { message, _ in
            wire.sent.append(message)
            return wire.failing(message) ? "Could not send" : nil
        }
    }

    @Test func theDemoPlaysOnThePianoOnlyWhenItsOutputChecksOut() {
        let wire = Wire()
        let outputs = outputs(wire)
        #expect(outputs.demoOutput(for: nil) == .device(notice: nil))
        #expect(outputs.demoOutput(for: piano) == .piano(piano))
        #expect(wire.sent == [.allNotesOff])

        // Refused or not openable: this device, with the cause; the input stays (not this type's job).
        wire.failing = { _ in true }
        #expect(outputs.demoOutput(for: piano) == .device(notice: .notUsable(piano: "FP-10", cause: "Could not send")))
        // A failed check is not a fault: once the output works the demo goes back to the piano.
        wire.failing = { _ in false }
        #expect(outputs.demoOutput(for: piano) == .piano(piano))
        #expect(outputs.health == OutputHealth())
    }

    @Test func anOutputFaultMidDemoSendsLaterDemosToThisDeviceUntilReconnected() {
        let wire = Wire()
        let outputs = outputs(wire)
        var faults: [[Int32: String]] = []
        outputs.onFaultsChange = { faults.append($0) }
        let run = outputs.startRun(on: piano)
        var reported: [String] = []
        run.onFailure = { reported.append($0) }
        run.noteOn(60, velocity: 80)
        wire.failing = { $0 == .noteOn(62, velocity: 80) }
        run.noteOn(62, velocity: 80)
        // The demo stops: its notes are released best effort.
        wire.failing = { _ in false }
        run.allNotesOff()

        #expect(reported == ["Could not send"])
        #expect(outputs.faults == [2: "Could not send"])
        let sentBefore = wire.sent.count
        #expect(outputs.demoOutput(for: piano) == .device(notice: .faulted(piano: "FP-10", cause: "Could not send")))
        #expect(wire.sent.count == sentBefore, "a faulted piano was checked again")
        // Another piano is not affected.
        let other = DemoEndpoint(id: 9, name: "Other", device: nil)
        #expect(outputs.demoOutput(for: other) == .piano(other))

        outputs.reconnected()
        #expect(outputs.demoOutput(for: piano) == .piano(piano))
        #expect(faults == [[2: "Could not send"], [:]])
    }

    @Test func lettingGoOfAPianoThatIsGoneIsNotAnOutputFault() {
        let wire = Wire()
        let outputs = outputs(wire)
        let run = outputs.startRun(on: piano)
        run.noteOn(60, velocity: 80)
        wire.failing = { _ in true }
        outputs.cleanUp(piano)
        #expect(run.failure == "Could not send")
        #expect(outputs.faults.isEmpty)
    }

    @Test func lettingGoRetiresTheRunBeforeItsNextDueNote() {
        let wire = Wire()
        let outputs = outputs(wire)
        let run = outputs.startRun(on: piano)
        var reported: [String] = []
        run.onFailure = { reported.append($0) }
        run.noteOn(48, velocity: 80)
        run.noteOn(60, velocity: 80)
        run.noteOff(48)
        wire.failing = { $0 == .allNotesOff }

        let error = outputs.cleanUp(piano)
        // The demo's timer has not paused it yet: its next due note and its own release come later.
        run.noteOn(62, velocity: 80)
        run.noteOff(60)
        run.allNotesOff()

        #expect(
            wire.sent == [
                .noteOn(48, velocity: 80), .noteOn(60, velocity: 80), .noteOff(48),
                .noteOff(60), .sustain(false), .allNotesOff, .sustain(false), .allNotesOff,
            ])
        #expect(run.isRetired)
        #expect(error == "Could not send")
        #expect(reported == ["Could not send"])
        #expect(outputs.health.unreleased == [piano])
        #expect(outputs.health.cleanupFailures.map(\.piano) == [piano])
    }

    @Test func aFailedIdleReleaseStaysVisibleUntilOneReachesThatPiano() {
        let wire = Wire()
        let outputs = outputs(wire)
        var changes = 0
        outputs.onHealthChange = { _ in changes += 1 }
        let other = DemoEndpoint(id: 9, name: "Other", device: nil)
        wire.failing = { _ in true }

        // Nothing was played: no notes can be sounding, but the failed release is still reported.
        outputs.cleanUp(piano)
        #expect(outputs.health.unreleased.isEmpty)
        #expect(outputs.health.cleanupFailures == [.init(piano: piano, error: "Could not send")])
        #expect(changes == 1)

        wire.failing = { _ in false }
        outputs.cleanUp(other)
        #expect(outputs.health.cleanupFailures.map(\.piano) == [piano])
        outputs.cleanUp(piano)
        #expect(outputs.health.cleanupFailures.isEmpty)
    }

    @Test func aFailedNoteOffIsTriedAgainWhenThePianoIsLetGo() {
        let wire = Wire()
        let outputs = outputs(wire)
        let run = outputs.startRun(on: piano)
        run.noteOn(60, velocity: 80)
        wire.failing = { $0 == .noteOff(60) }
        run.noteOff(60)
        wire.failing = { $0 == .allNotesOff }

        outputs.cleanUp(piano)

        #expect(
            wire.sent == [
                .noteOn(60, velocity: 80), .noteOff(60), .noteOff(60), .sustain(false), .allNotesOff,
                .sustain(false), .allNotesOff,
            ])
        #expect(run.failure == "Could not send")
    }

    @Test func aFailedAllNotesOffFallsBackToEachHeldNote() {
        let wire = Wire()
        let outputs = outputs(wire)
        let run = outputs.startRun(on: piano)
        run.noteOn(60, velocity: 80)
        run.noteOn(64, velocity: 80)
        wire.failing = { $0 == .allNotesOff || $0 == .noteOff(64) }
        run.allNotesOff()
        #expect(
            wire.sent == [
                .noteOn(60, velocity: 80), .noteOn(64, velocity: 80), .sustain(false), .allNotesOff, .noteOff(60),
                .noteOff(64),
            ])

        // 60 was released; 64 is still unconfirmed, so letting go tries it again before CC123.
        wire.sent = []
        wire.failing = { _ in false }
        outputs.cleanUp(piano)
        #expect(wire.sent == [.noteOff(64), .sustain(false), .allNotesOff, .sustain(false), .allNotesOff])
        #expect(run.isRetired)
    }

    @Test func runsOnOtherPianosKeepPlaying() {
        let wire = Wire()
        let outputs = outputs(wire)
        let run = outputs.startRun(on: piano)
        outputs.cleanUp(DemoEndpoint(id: 9, name: "Other", device: nil))
        run.noteOn(60, velocity: 80)
        #expect(!run.isRetired)
        #expect(wire.sent == [.sustain(false), .allNotesOff, .noteOn(60, velocity: 80)])
    }
}
