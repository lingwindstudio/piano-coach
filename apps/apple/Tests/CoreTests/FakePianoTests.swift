import Foundation
import InputCore
import PlaybackCore
import ScoreCore
import Testing

@testable import Practice

@Suite("Fake piano scripts")
struct FakePianoScriptTests {
    /// The fake piano's MIDI, decoded as the app decodes a real device, gives the fixture results.
    @Test(arguments: PracticeFixture.names)
    func practiceFixtureReplays(name: String) throws {
        let fixture = try PracticeFixture(name)
        let script = try FakePianoScript(name: name, fixtureJSON: Fixtures.data("\(name).json"))
        #expect(script.steps.count == fixture.input.count)
        var session = try PracticeSession(
            events: fixture.expected, section: fixture.section, goal: fixture.goal ?? PracticeSession.defaultGoal)
        for (step, want) in zip(script.steps, fixture.input) {
            #expect(step.atMs == want.t)
            switch step.action {
            case .pause: session.pause(atMs: step.atMs)
            case .resume: session.resume(atMs: step.atMs)
            case .start: Issue.record("practice fixtures have no start step")
            case .noteOn, .noteOff:
                var result: PracticeSession.Result?
                for message in MIDIDecoder.decode(words: step.action.midiWords) {
                    if case .on(let pitch, _) = message { result = session.play(pitch: pitch, atMs: step.atMs) }
                }
                #expect(result?.rawValue == want.result, "\(name) t=\(step.atMs)")
            }
        }
    }

    @Test func tempoFixturesParse() throws {
        let folder = Fixtures.root.appendingPathComponent("tempo")
        let files = try FileManager.default.contentsOfDirectory(atPath: folder.path).filter { $0.hasSuffix(".json") }
        #expect(files.count >= 7)
        for file in files {
            let data = try Data(contentsOf: folder.appendingPathComponent(file))
            let script = try FakePianoScript(name: file, fixtureJSON: data)
            let rows = (try JSONSerialization.jsonObject(with: data) as! [String: Any])["input"] as! [[String: Any]]
            #expect(script.steps.count == rows.count, "\(file)")
            #expect(zip(script.steps, script.steps.dropFirst()).allSatisfy { $0.atMs <= $1.atMs }, "\(file)")
            for (step, row) in zip(script.steps, rows) where row["type"] as? String == "on" {
                let velocity = UInt8(row["velocity"] as! Int)
                let decoded = MIDIDecoder.decode(words: step.action.midiWords)
                #expect(
                    decoded == [
                        velocity == 0
                            ? .off(pitch: UInt8(row["pitch"] as! Int))
                            : .on(pitch: UInt8(row["pitch"] as! Int), velocity: velocity)
                    ])
            }
        }
        let chordScript = try FakePianoScript(name: "x", fixtureJSON: Fixtures.data("tempo/chord-latest-note.json"))
        #expect(chordScript.steps.first?.action == .start)
    }

    @Test func playAlongWithOneWrongNote() throws {
        let chords: [[UInt8]] = [[60, 64], [62], [64]]
        let script = FakePianoScript.playAlong(name: "piece", chords: chords, wrongBefore: 1)
        var session = try PracticeSession(
            events: chords.enumerated().map {
                ExpectedEvent(measure: 1, beat: Double($0.offset + 1), pitches: $0.element)
            })
        var results: [PracticeSession.Result] = []
        for step in script.steps {
            for case .on(let pitch, _) in MIDIDecoder.decode(words: step.action.midiWords) {
                results.append(session.play(pitch: pitch, atMs: step.atMs))
            }
        }
        #expect(results == [.match, .eventCompleted, .wrong, .eventCompleted, .passCompleted])
        #expect(session.report(atMs: script.durationMs).passes == [PassSummary(wrongNotes: 1, clean: false)])
        #expect(script.steps.filter { if case .noteOff = $0.action { true } else { false } }.count == 5)
    }

    /// The numbers `FakePianoUITests` expects from the app: the c-major-scale right hand played on the
    /// fake piano once with one wrong note and once clean, and the demo's exact note-on/off sequence.
    @Test func e2eJourneyExpectations() throws {
        let (timemap, mei, pitches) = try Fixtures.verovio("c-major-scale")
        let events = ExpectedEventBuilder.build(timemap: timemap, mei: mei, pitches: pitches, hands: .right)
        var session = try PracticeSession(events: events)
        var time: Int64 = 0
        for wrongBefore in [1, nil] {
            let script = FakePianoScript.playAlong(
                name: "piece", chords: events.map(\.pitches), wrongBefore: wrongBefore)
            for step in script.steps {
                for case .on(let pitch, _) in MIDIDecoder.decode(words: step.action.midiWords) {
                    _ = session.play(pitch: pitch, atMs: time + step.atMs)
                }
            }
            time += script.durationMs + 1
        }
        let report = session.report(atMs: time)
        #expect(report.completedEvents == 32 && report.firstTryEvents == 31 && report.wrongNoteCount == 1)
        #expect(report.streak == 1 && report.passes.map(\.clean) == [false, true])

        var cursor = DemoCursor(
            schedule: PlaybackSchedule(timemap: timemap, mei: mei, pitches: pitches, hands: .right))
        let log = cursor.advance(to: .infinity).map {
            switch $0 {
            case .on(let pitch, _): "+\(pitch)"
            case .off(let pitch): "-\(pitch)"
            case .pedal: "cc64"
            }
        }
        #expect(log.joined(separator: " ") == FakePianoScriptTests.scaleDemoLog)
    }

    /// Kept identical to `FakePianoUITests.scaleDemoLog`.
    static let scaleDemoLog = [60, 62, 64, 65, 67, 69, 71, 72, 72, 71, 69, 67, 65, 64, 62, 60]
        .map { "+\($0) -\($0)" }.joined(separator: " ")

    /// The demo-out recorder keeps only callbacks of the plugged-in endpoint that began after the last clear.
    @Test func recordGateDropsLateAndPreClearCallbacks() {
        let gate = RecordGate()
        let first = gate.plugIn()
        let beforeClear = gate.stamp(endpoint: first)
        gate.clear()
        #expect(!gate.accepts(beforeClear), "a callback that began before the clear is dropped")
        let afterClear = gate.stamp(endpoint: first)
        #expect(gate.accepts(afterClear), "the same endpoint keeps recording after a clear")

        let lateFromFirst = gate.stamp(endpoint: first)
        gate.unplug()
        #expect(!gate.accepts(lateFromFirst), "unplugged")
        let second = gate.plugIn()
        #expect(second != first)
        #expect(!gate.accepts(lateFromFirst), "queued before the replug")
        #expect(!gate.accepts(gate.stamp(endpoint: first)), "the old endpoint's callback after the replug")
        #expect(gate.accepts(gate.stamp(endpoint: second)))
        gate.unplug()
        #expect(!gate.accepts(gate.stamp(endpoint: second)), "callback after unplug")
    }

    @Test func rejectsUnknownSteps() {
        let json = Data(#"{"input": [{"t": 0, "type": "tap"}]}"#.utf8)
        #expect(throws: FakePianoScript.ParseError.unknownStep("tap")) {
            try FakePianoScript(name: "bad", fixtureJSON: json)
        }
    }
}

@Suite("Fake script runner")
struct FakeScriptRunnerTests {
    final class Log: @unchecked Sendable {
        private let lock = NSLock()
        private var entries: [(FakePianoScript.Action, ContinuousClock.Instant)] = []
        func add(_ action: FakePianoScript.Action) { lock.withLock { entries.append((action, .now)) } }
        var all: [(FakePianoScript.Action, ContinuousClock.Instant)] { lock.withLock { entries } }
    }

    static let notes = FakePianoScript(
        name: "notes",
        steps: [
            .init(atMs: 50, action: .noteOn(pitch: 60, velocity: 80)),
            .init(atMs: 100, action: .noteOff(pitch: 60)),
        ])

    /// A14b: notes keep their times while the main thread is busy (UI-test snapshots held it on the CI
    /// runner, so the fake piano's main-actor script sent a note late and the tempo report showed Late 1).
    @MainActor
    @Test func notesAreNotDelayedByABusyMainThread() async {
        let log = Log()
        let runner = FakeScriptRunner()
        let begin = ContinuousClock.now
        let task = Task.detached {
            await runner.run(Self.notes, clock: ContinuousClock(), send: log.add) { _ in }
        }
        // Hold the main thread until both notes are sent (or 30 s pass): a runner that needs the main actor
        // cannot send while it is held (checked by starting it on the main actor: fails at the deadline).
        // Short budgets failed from task-pool stalls, not the main thread: 450 ms on Windows (sends at
        // 0.6-1.2 s) and 5 s on the Linux runner with parallel suites (sends at 6.7-8.4 s).
        let sentWhileHeld = Self.hold { log.all.count == Self.notes.steps.count }
        await task.value
        let sent = log.all.map { $0.1 - begin }
        #expect(log.all.map(\.0) == Self.notes.steps.map(\.action))
        #expect(sentWhileHeld, "sent at \(sent), after the main thread was let go")
    }

    /// Holds the main thread, like a UI-test snapshot, until `done` or 30 s; whether `done` became true while it was held.
    @MainActor static func hold(_ done: () -> Bool) -> Bool {
        let deadline = ContinuousClock.now.advanced(by: .seconds(30))
        while !done() {
            guard ContinuousClock.now < deadline else { return false }
            Thread.sleep(forTimeInterval: 0.005)
        }
        return true
    }

    @Test func nothingIsSentOrControlledAfterCancel() async throws {
        let log = Log()
        let runner = FakeScriptRunner()
        let script = FakePianoScript(
            name: "long",
            steps: (0..<20).map { .init(atMs: Int64($0) * 20, action: .noteOn(pitch: 60, velocity: 80)) }
                + [.init(atMs: 400, action: .pause)])
        let task = Task.detached {
            await runner.run(script, clock: ContinuousClock(), send: log.add) { log.add($0) }
        }
        try await Task.sleep(for: .milliseconds(100))
        runner.cancel()
        let count = log.all.count
        try await Task.sleep(for: .milliseconds(500))
        await task.value
        #expect(log.all.count == count)
        #expect(count < 20)
    }

    /// Steps after `start` follow the moment the app actually started.
    @Test func stepsFollowTheEndOfStart() async {
        let log = Log()
        let runner = FakeScriptRunner()
        let script = FakePianoScript(
            name: "tempo",
            steps: [.init(atMs: 0, action: .start), .init(atMs: 100, action: .noteOn(pitch: 60, velocity: 80))])
        let begin = ContinuousClock.now
        await runner.run(script, clock: ContinuousClock(), send: log.add) { _ in
            try? await Task.sleep(for: .milliseconds(200))
        }
        #expect(log.all.map(\.0) == [.noteOn(pitch: 60, velocity: 80)])
        #expect((log.all.first?.1 ?? begin) - begin >= .milliseconds(300))
    }
}
