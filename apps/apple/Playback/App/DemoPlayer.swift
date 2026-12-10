import Foundation
import Observation
import PlaybackCore
import Practice

/// Plays a score through a `NoteOutput` with the highlight following along. Speed scales the
/// written tempo; demo playback never counts as practice. Note, velocity and pedal timing live in
/// `DemoCursor`. Pausing, stopping or finishing releases the notes it played, lifts the pedal and calls
/// `endDemo` (CC123).
@MainActor
@Observable
final class DemoPlayer {
    enum State {
        case stopped, playing, paused
    }

    private(set) var state: State = .stopped
    /// Position in score milliseconds at the written tempo.
    private(set) var positionMs: Double = 0
    private(set) var highlighted: Set<String> = []
    /// The measure at `positionMs` (MEI id), even while nothing sounds.
    private(set) var currentMeasureID: String?
    /// 0.5 = half speed, 1 = written tempo.
    var speed: Double = 1.0 {
        didSet { rebase() }
    }
    /// Plays at this rate instead of `speed` while set: a take plays as it was recorded (P17).
    var fixedRate: Double? {
        didSet { rebase() }
    }

    @ObservationIgnored private var cursor: DemoCursor?
    @ObservationIgnored private var output: NoteOutput?
    @ObservationIgnored private var anchorUptime: TimeInterval = 0
    @ObservationIgnored private var anchorPositionMs: Double = 0
    @ObservationIgnored private var ticker: Task<Void, Never>?

    var durationMs: Double { cursor?.schedule.durationMs ?? 0 }

    /// Loads the piece, or only `span` of it (a section).
    func load(_ schedule: PlaybackSchedule, span: Range<Double>? = nil) {
        stop()
        cursor = DemoCursor(schedule: schedule, span: span)
        positionMs = cursor?.startMs ?? 0
    }

    func play(through newOutput: NoteOutput) {
        guard cursor != nil, state != .playing else {
            return
        }
        if output !== newOutput {
            apply(cursor?.silence() ?? [])  // already released when it paused or stopped
        }
        output = newOutput
        if cursor?.isAtEnd == true {
            let startMs = cursor?.startMs ?? 0
            apply(cursor?.seek(to: startMs) ?? [])
            positionMs = cursor?.positionMs ?? 0
        }
        state = .playing
        rebase()
        apply(cursor?.resume() ?? [])
        ticker = Task { [weak self] in
            while !Task.isCancelled {
                self?.tick()
                try? await Task.sleep(for: .milliseconds(5))
            }
        }
    }

    func pause() {
        guard state == .playing else {
            return
        }
        ticker?.cancel()
        ticker = nil
        apply(cursor?.silence() ?? [])
        output?.endDemo()
        state = .paused
    }

    func stop() {
        ticker?.cancel()
        ticker = nil
        let startMs = cursor?.startMs ?? 0
        apply(cursor?.seek(to: startMs) ?? [])
        if state != .stopped {
            output?.endDemo()
        }
        state = .stopped
        positionMs = cursor?.startMs ?? 0
        highlighted = []
        currentMeasureID = nil
    }

    private func rebase() {
        anchorUptime = ProcessInfo.processInfo.systemUptime
        anchorPositionMs = positionMs
    }

    private func tick() {
        guard state == .playing, cursor != nil else {
            return
        }
        let elapsed = (ProcessInfo.processInfo.systemUptime - anchorUptime) * 1000 * (fixedRate ?? speed)
        apply(cursor?.advance(to: anchorPositionMs + elapsed) ?? [])
        positionMs = cursor?.positionMs ?? 0
        updateHighlight()
        if cursor?.isAtEnd == true {
            ticker?.cancel()
            ticker = nil
            apply(cursor?.silence() ?? [])
            output?.endDemo()
            state = .stopped
            highlighted = []
            currentMeasureID = nil
        }
    }

    private func apply(_ actions: [NoteAction]) {
        guard let output else {
            return
        }
        for action in actions {
            switch action {
            case .on(let pitch, let velocity):
                output.noteOn(pitch: pitch, velocity: velocity)
            case .off(let pitch):
                output.noteOff(pitch: pitch)
            case .pedal(let down):
                output.sustain(down)
            }
        }
    }

    private func updateHighlight() {
        let measure = cursor?.schedule.measureID(at: positionMs)
        if measure != currentMeasureID {
            currentMeasureID = measure
        }
        guard let schedule = cursor?.schedule, let index = schedule.frameIndex(at: positionMs) else {
            if !highlighted.isEmpty {
                highlighted = []
            }
            return
        }
        let ids = Set(schedule.frames[index].noteIDs)
        if ids != highlighted {
            highlighted = ids
        }
    }
}
