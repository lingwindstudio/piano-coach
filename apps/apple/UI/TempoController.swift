import Foundation
import InputCore
import Observation
import Practice
import ScoreCore

/// Runs one tempo-mode practice (R6) for the screen: the clock that moves the song on, the count-in
/// and metronome clicks (R14) and live grade feedback. All grading happens in `TempoSession`; clicks
/// never reach it.
@MainActor
@Observable
final class TempoController {
    /// Practice in tempo instead of wait mode.
    var enabled = false
    var tempoPercent = 100
    /// Run tempo-mode sessions as a tempo ladder (R11).
    var ladderEnabled = false
    /// Click on every played quarter after the count-in (R14.4); a change applies to the next run.
    var metronome = false

    /// The session behind the queue that feeds it played notes in arrival order.
    private(set) var input: TempoInputQueue?
    var session: TempoSession? { input?.session }
    /// The tempo ladder of the running session and its finished passes (R11); `nil` without the ladder. Kept after
    /// it finishes or is ended, for its report.
    private(set) var ladder: LadderSession?
    private(set) var lastResult: TempoSession.Result?
    private(set) var setupError: String?
    private(set) var pausedForDeviceLoss = false
    /// Song time of the last clock tick, for the beat display.
    private(set) var songMs = 0.0
    /// When the running pass started (`timeline` time), set anew by every start, restart and ladder pass; its events
    /// are due `session.due` after it. Takes are timed from it (P17).
    private(set) var runStartedAtMs: Int64?
    /// Report frozen when the player ends early.
    private(set) var endedReport: TempoReport?

    /// Where the clicks sound (the speaker); never part of grading.
    var clickOutput: (any ClickOutput)? {
        get { clicks.output }
        set { clicks.output = newValue }
    }
    /// The click output couldn't sound (`prepare()` failed) when the run began: the run keeps its timing and
    /// count-in beats, silently, and the screen shows the output's reason. Cleared by the next run or stop.
    private(set) var clickAudioFailed = false
    /// The click output's reason for `clickAudioFailed`, if it gave one.
    private(set) var clickFailureReason: String?
    @ObservationIgnored private var clock: Task<Void, Never>?
    @ObservationIgnored private let clicks = ClickTrack()
    /// The running run's clicks: the count-in, and the measures' quarters with the metronome on, at its tempo.
    @ObservationIgnored private var schedule: [MetronomePlan.Click] = []
    /// What every pass of a ladder session plays.
    @ObservationIgnored private var ladderSetup: (score: LoadedScore, hands: HandSelection, section: Section?)?
    /// Arrival stamps of played notes; expiry never passes a note still queued for grading.
    @ObservationIgnored var timeline = inputTimeline

    var isActive: Bool { session != nil }

    var currentEvent: ExpectedEvent? {
        guard let session, let index = session.nextEventIndex else { return nil }
        return session.events[index]
    }

    var currentNoteIDs: Set<String> { Set(currentEvent?.noteIDs ?? []) }
    var expectedPitches: Set<UInt8> { Set(currentEvent?.pitches ?? []) }

    /// 1-based count-in beat while counting in, else `nil`.
    var countInBeat: Int? {
        session?.countInBeat(atSongMs: songMs)
    }

    var liveReport: TempoReport? {
        guard var session else { return nil }
        return session.report(atMs: timeline.watermark().watermark)
    }

    /// The report to show: a ladder's finished passes together, else the ended or live run's.
    var shownReport: TempoReport? {
        if let ladder { return ladder.report }
        return endedReport ?? liveReport
    }

    /// The tempo percent of the next or running pass: the ladder step's, else the chosen tempo.
    var runPercent: Int { ladder?.percent ?? tempoPercent }

    /// A ladder session is running and has not finished.
    var ladderRunning: Bool { isActive && ladder.map { !$0.finished } == true }

    /// The score's first marked tempo, or the R6 default.
    static func markedBpm(_ score: LoadedScore) -> Double {
        if let tempo = score.performance?.tempo { return tempo }
        return score.timemap.lazy.compactMap(\.tempo).first { $0 > 0 } ?? TempoSession.defaultMarkedBpm
    }

    /// The count-in and click schedule of a run (R14) at `tempoPercent`: the score's played measures and
    /// tempo map, or a plain score's measures at its marked tempo. `nil` when there is nothing to play.
    static func metronomePlan(score: LoadedScore, hands: HandSelection, section: Section?, tempoPercent: Int)
        -> MetronomePlan?
    {
        let events = score.events(for: hands)
        let selected = section.map { $0.select(events) } ?? events
        if let performance = score.performance {
            return MetronomePlan(
                events: selected, measures: performance.metronomeMeasures, tempoMap: performance.tempoMap,
                tempoPercent: tempoPercent)
        }
        return MetronomePlan(
            events: selected, measures: ExpectedEventBuilder.metronomeMeasures(timemap: score.timemap, mei: score.mei),
            tempoMap: [TempoPoint(quarter: 0, bpm: markedBpm(score))], tempoPercent: tempoPercent)
    }

    /// The session for a score, hands and section; also gives the fake piano's in-time script its due times.
    /// The count-in is one bar (R14.2); dues follow the score's tempo map (R8.9). A ladder step's percent is not
    /// clamped (R11.1).
    static func plan(
        score: LoadedScore, hands: HandSelection, section: Section?, tempoPercent: Int, ladderStep: Bool = false
    ) throws -> TempoSession {
        let metronome = metronomePlan(score: score, hands: hands, section: section, tempoPercent: tempoPercent)
        return try TempoSession(
            events: score.events(for: hands), section: section, markedBpm: markedBpm(score),
            tempoMap: score.performance?.tempoMap, tempoPercent: tempoPercent, clampsTempo: !ladderStep,
            countInBeats: metronome?.countInBeats)
    }

    /// Starts a session; with the ladder on it is a ladder session from `ladderStartStep` (R11.5).
    func start(score: LoadedScore, hands: HandSelection, section: Section?, ladderStartStep: Int = 1) {
        ladder = ladderEnabled ? LadderSession(target: tempoPercent, startStep: ladderStartStep) : nil
        ladderSetup = ladderEnabled ? (score, hands, section) : nil
        startRun(score: score, hands: hands, section: section)
    }

    /// Counts the finished run as a ladder pass and moves (R11.2, R11.3); unless the ladder has finished, the next
    /// pass starts at once with its own count-in at the current step's tempo. Returns `true` when it started.
    func finishLadderPass() -> Bool {
        guard var ladder, let report = liveReport, report.finished else { return false }
        ladder.finish(report)
        self.ladder = ladder
        guard !ladder.finished, let setup = ladderSetup else { return false }
        startRun(score: setup.score, hands: setup.hands, section: setup.section)
        return isActive
    }

    private func startRun(score: LoadedScore, hands: HandSelection, section: Section?) {
        stopClock()
        do {
            input = TempoInputQueue(
                session: try Self.plan(
                    score: score, hands: hands, section: section, tempoPercent: runPercent,
                    ladderStep: ladder != nil))
            setupError = nil
        } catch {
            input = nil
            schedule = []
            setupError = String(localized: "No notes to play for this hand and section.")
            return
        }
        // The clicks follow the run's own tempo: a ladder pass counts in and clicks at its step's (R11, R14).
        let percent = session?.tempoPercent ?? runPercent
        let plan = Self.metronomePlan(score: score, hands: hands, section: section, tempoPercent: percent)
        schedule = plan?.schedule(metronome: metronome) ?? Self.countIn(of: session)
        lastResult = nil
        pausedForDeviceLoss = false
        endedReport = nil
        begin()
    }

    func restart() {
        guard session != nil else { return }
        stopClock()
        input?.clear()
        input?.session.restart()
        lastResult = nil
        pausedForDeviceLoss = false
        begin()
    }

    /// Queues a played note under its arrival receipt (`InputTimeline`) and grades every note whose
    /// earlier arrivals have all been handed over, in arrival order at their own stamps.
    func handle(_ message: NoteMessage, arrival: InputTimeline.Receipt) {
        enqueue(message, arrival: arrival)
        inputDelivered()
    }

    /// Queues a played note without grading; a MIDI callback queues its whole batch, then calls
    /// `inputDelivered()` once.
    func enqueue(_ message: NoteMessage, arrival: InputTimeline.Receipt) {
        guard case .on(let pitch, _) = message else { return }
        input?.enqueue(pitch: pitch, atMs: arrival.atMs, order: arrival.token)
    }

    /// Grades what is ready after an arrival was handed over (runs while paused too).
    func inputDelivered() {
        guard input != nil else { return }
        consume()
        if session?.isFinished == true { stopClock() }
    }

    func pause() {
        guard let session, session.isStarted, !session.isPaused, !session.isFinished else { return }
        consume()
        input?.session.pause(atMs: timeline.now())
        stopClock()
    }

    func resume() {
        guard session?.isPaused == true else { return }
        input?.session.resume(atMs: timeline.now())
        pausedForDeviceLoss = false
        consume()
        runClock()
    }

    /// Grades the arrival-ordered prefix of queued notes and misses windows closed by the watermark.
    private func consume() {
        guard input != nil else { return }
        let mark = timeline.watermark()
        let results = input?.advance(firstPending: mark.firstPending, watermarkMs: mark.watermark) ?? []
        if let last = results.last(where: { $0 != .ignored }) { lastResult = last }
    }

    func deviceLost() {
        guard let session, !session.isFinished, !session.isPaused else { return }
        pause()
        pausedForDeviceLoss = true
    }

    /// Ends the session. Returns `true` when there is a report worth showing. A ladder discards the run in
    /// progress and keeps its finished passes (R11.4).
    @discardableResult
    func end() -> Bool {
        consume()
        let report = liveReport
        stop()
        if let ladder {
            return ladder.report != nil
        }
        endedReport = (report?.grades.isEmpty ?? true) ? nil : report
        return endedReport != nil
    }

    func clearEndedReport() {
        endedReport = nil
        if !isActive { ladder = nil }
    }

    func stop() {
        stopClock()
        input = nil
        runStartedAtMs = nil
        lastResult = nil
        pausedForDeviceLoss = false
        songMs = 0
        clicks.reset()
        clickAudioFailed = false
        clickFailureReason = nil
    }

    // MARK: - Clock

    private func begin() {
        songMs = 0
        clickAudioFailed = !clicks.start()
        clickFailureReason = clicks.failureReason
        input?.clear()
        let now = timeline.now()
        input?.session.start(atMs: now)
        runStartedAtMs = now
        runClock()
    }

    private func runClock() {
        stopClock()
        clock = Task { [weak self] in
            while !Task.isCancelled {
                guard let self else { return }
                guard self.tick() else {
                    self.releaseClicks()
                    return
                }
                try? await Task.sleep(for: .milliseconds(10))
            }
        }
    }

    private func stopClock() {
        clock?.cancel()
        clock = nil
        releaseClicks()
    }

    /// Moves the song on: grades queued notes in arrival order, misses events whose window closed
    /// before every pending note's arrival and sounds due clicks. `false` when finished or paused.
    private func tick() -> Bool {
        guard let current = session, !current.isPaused else { return false }
        consume()
        guard let session else { return false }
        songMs = session.songTime(atMs: timeline.now())
        if session.isFinished { return false }
        clicks.advance(songMs: songMs, schedule: schedule)
        return true
    }

    /// The session's own count-in when the score's measures are unknown.
    private static func countIn(of session: TempoSession?) -> [MetronomePlan.Click] {
        guard let session else { return [] }
        return (0..<session.countInBeats).map {
            MetronomePlan.Click(timeMs: Double($0) * session.beatMs, accent: $0 == 0)
        }
    }

    private func releaseClicks() {
        clicks.releaseAll()
    }
}
