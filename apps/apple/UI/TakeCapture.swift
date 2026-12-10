import Foundation
import InputCore
import Observation
import Practice

/// Records the passes of the practice screen's sessions as takes (P17) with `TakeRecorder` and hands each sealed one
/// to `save`. Times are `monotonicMilliseconds()`, the clock of the input timeline and the sessions. The screen opens a
/// pass at its first expected event (`startPass`), feeds it keys, pedal and cursor moves, and ends it.
@MainActor
@Observable
final class TakeCapture {
    /// What a pass practised, saved with its take.
    struct Pass {
        var scoreId: String
        var profileId: String
        var hands: HandSelection
        var section: Section?
        /// `nil` in wait mode.
        var tempoPercent: Int?
        /// The piece's expected events for `hands`: the take's cursor indices are into these.
        var events: [ExpectedEvent]
    }

    private struct Tag {
        var pass: Pass
        var accuracy: Double
        var run: Int
    }

    /// The newest take of the current run (the report's "Play my take"), once sealed.
    private(set) var latest: Take?
    /// A pass of the current run ended and its take is not sealed yet ("Saving your take…").
    private(set) var sealing = false
    /// A sealed take, to be saved.
    @ObservationIgnored var save: ((Take, _ profileId: String) -> Void)?

    @ObservationIgnored private var recorder: TakeRecorder<Tag>!
    @ObservationIgnored private var pass: Pass?
    @ObservationIgnored private var index: [String: Int] = [:]
    @ObservationIgnored private var lastCursor: Int?
    @ObservationIgnored private var run = 0
    /// Wait mode's tally for the pass's accuracy: events done, and those with a wrong note first.
    @ObservationIgnored private var done = 0
    @ObservationIgnored private var flawed = 0
    @ObservationIgnored private var eventFlawed = false
    @ObservationIgnored private var ticker: Task<Void, Never>?

    init() {
        recorder = TakeRecorder { [weak self] tag, events in self?.sealed(tag, events) }
    }

    /// Whether a pass is being recorded.
    var isRecording: Bool { pass != nil }

    /// A new session (Start, Restart, a new report run): the earlier one's take is sealed now.
    func newRun() {
        close()
        run += 1
        latest = nil
        sealing = false
    }

    /// Opens a pass at `originMs` (tempo mode: the first event's due time, which may still be ahead) with the cursor
    /// on `event`; a pass not ended is dropped.
    func startPass(_ originMs: Int64, _ pass: Pass, event: ExpectedEvent?) {
        if self.pass?.events != pass.events || index.isEmpty {
            index = [:]
            for (i, e) in pass.events.enumerated() { index[Self.key(e)] = index[Self.key(e)] ?? i }
        }
        self.pass = pass
        done = 0
        flawed = 0
        eventFlawed = false
        lastCursor = event.flatMap { index[Self.key($0)] }
        recorder.startPass(originMs, cursor: lastCursor)
    }

    func noteOn(_ timeMs: Int64, pitch: UInt8, velocity: UInt8) {
        guard pass != nil else { return }
        recorder.noteOn(timeMs, pitch: Int(pitch), velocity: Int(velocity))
    }

    /// Releases reach a take still held after its pass, so they are recorded whether or not a pass is open.
    func noteOff(_ timeMs: Int64, pitch: UInt8) {
        recorder.noteOff(timeMs, pitch: Int(pitch))
    }

    func pedal(_ timeMs: Int64, value: UInt8) {
        recorder.pedal(timeMs, value: Int(value))
    }

    /// The cursor is on `event` now.
    func cursor(_ timeMs: Int64, event: ExpectedEvent?) {
        guard pass != nil, let event, let i = index[Self.key(event)], i != lastCursor else { return }
        lastCursor = i
        recorder.cursor(timeMs, index: i)
    }

    /// A wait-mode key's grade, for the pass's accuracy.
    func graded(_ result: PracticeSession.Result?) {
        switch result {
        case .wrong: eventFlawed = true
        case .eventCompleted, .passCompleted, .goalReached, .passLimitReached:
            done += 1
            if eventFlawed { flawed += 1 }
            eventFlawed = false
        default: break
        }
    }

    /// Ends the pass; `accuracy` is the tempo run's, else wait mode's tally (first-try events over events done).
    func endPass(_ timeMs: Int64, accuracy: Double? = nil) {
        guard let pass else { return }
        self.pass = nil
        let score = accuracy ?? (done == 0 ? 1 : Double(done - flawed) / Double(done))
        recorder.endPass(timeMs, tag: Tag(pass: pass, accuracy: min(max(score, 0), 1), run: run))
        sealing = recorder.isHolding || sealing
        watchHolding()
    }

    /// The session ended or was left: a held take is sealed now, a pass not ended is dropped.
    func close() {
        pass = nil
        recorder.close(monotonicMilliseconds())
        ticker?.cancel()
        ticker = nil
        sealing = false
    }

    private func watchHolding() {
        guard recorder.isHolding, ticker == nil else { return }
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(for: .milliseconds(500))
                guard let self, !Task.isCancelled else { return }
                self.recorder.tick(monotonicMilliseconds())
                if !self.recorder.isHolding {
                    self.ticker = nil
                    return
                }
            }
        }
    }

    private func sealed(_ tag: Tag, _ events: [TakeEvent]) {
        let take = Take(
            id: UUID().uuidString, scoreId: tag.pass.scoreId,
            recordedAtMs: Int64((Date().timeIntervalSince1970 * 1000).rounded()), hands: tag.pass.hands,
            section: tag.pass.section, tempoPercent: tag.pass.tempoPercent, accuracy: tag.accuracy, events: events)
        if tag.run == run {
            latest = take
            sealing = false
        }
        save?(take, tag.pass.profileId)
    }

    private static func key(_ event: ExpectedEvent) -> String {
        "\(event.occurrence)|\(event.noteIDs.joined(separator: ","))"
    }
}
