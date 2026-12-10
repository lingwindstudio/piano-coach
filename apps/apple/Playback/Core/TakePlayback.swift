import Practice

/// What `DemoPlayer` plays for a take (P17, docs/ux.md "Record and compare"): its keys, pedal and score cursor as a
/// `PlaybackSchedule`, so it sounds on the demo output with the cursor following; with Compare, after a short pause,
/// the demo of the take's section and hands at the take's tempo.
public enum TakePlayback {
    /// The silence between the take and the demo in Compare.
    public static let comparePauseMs: Double = 1500

    public struct Plan: Sendable {
        public var schedule: PlaybackSchedule
        /// Where the demo part starts in Compare, else `nil`: before it the player hears "Your take", from it "Demo".
        public var demoFromMs: Double?
    }

    /// The demo half of Compare: the take's hands' schedule, the span its section plays (`nil` = the whole piece) and
    /// the speed of the take's tempo (1 = written tempo; a wait-mode take compares at the written tempo).
    public struct Demo: Sendable {
        public var schedule: PlaybackSchedule
        public var span: Range<Double>?
        public var speed: Double

        public init(schedule: PlaybackSchedule, span: Range<Double>?, speed: Double) {
            self.schedule = schedule
            self.span = span
            self.speed = speed
        }
    }

    /// - Parameters:
    ///   - cursor: The note ids and measure (MEI id) of the expected event with an index among the piece's expected
    ///     events of the take's hands; `nil` for an index the score does not have.
    ///   - demo: Compare's demo, or `nil` to play only the take.
    public static func plan(
        _ take: Take, cursor: (Int) -> (noteIDs: [String], measureID: String?)?, demo: Demo? = nil
    ) -> Plan {
        var notes: [ScheduledNote] = []
        var pedals: [PedalChange] = []
        var frames: [HighlightFrame] = []
        var measures: [MeasureMark] = []
        // A key struck again while it sounds (two channels) ends the earlier note there and sounds until its last
        // release, so the replay strikes it twice and never cuts the second short.
        var open: [Int: (startMs: Double, velocity: Int, count: Int)] = [:]
        var pedalDown = false
        let events = Takes.playbackEvents(take)
        func note(_ pitch: Int, _ start: Double, _ end: Double, _ velocity: Int) {
            notes.append(
                ScheduledNote(
                    startMs: start, endMs: end, pitch: UInt8(pitch), noteID: "take-\(notes.count)",
                    velocity: UInt8(velocity)))
        }
        for e in events {
            let t = Double(e.timeMs)
            switch e.kind {
            case .on:
                if let o = open[e.value] {
                    note(e.value, o.startMs, t, o.velocity)
                    open[e.value] = (t, e.velocity, o.count + 1)
                } else {
                    open[e.value] = (t, e.velocity, 1)
                }
            case .off:
                guard let o = open[e.value] else { continue }
                if o.count > 1 {
                    open[e.value] = (o.startMs, o.velocity, o.count - 1)
                } else {
                    note(e.value, o.startMs, t, o.velocity)
                    open[e.value] = nil
                }
            case .pedal:
                let down = e.value >= 64
                if down != pedalDown {
                    pedalDown = down
                    pedals.append(PedalChange(timeMs: t, down: down))
                }
            case .cursor:
                guard let c = cursor(e.value) else { continue }
                frames.append(HighlightFrame(timeMs: t, noteIDs: c.noteIDs))
                if let measure = c.measureID, measures.last?.measureID != measure {
                    measures.append(MeasureMark(timeMs: t, measureID: measure))
                }
            }
        }
        let takeEnd = Double(events.last?.timeMs ?? 0)
        for (pitch, o) in open { note(pitch, o.startMs, takeEnd, o.velocity) }
        if pedalDown { pedals.append(PedalChange(timeMs: takeEnd, down: false)) }
        frames.append(HighlightFrame(timeMs: takeEnd, noteIDs: []))
        guard let demo, demo.speed > 0 else {
            return Plan(
                schedule: PlaybackSchedule(
                    notes: notes, pedals: pedals, frames: frames, measures: measures, durationMs: takeEnd),
                demoFromMs: nil)
        }
        let offset = takeEnd + comparePauseMs
        let source = demo.schedule
        let start = demo.span?.lowerBound ?? 0
        let end = demo.span?.upperBound ?? source.durationMs
        let inside = { (ms: Double) in ms >= start && ms < end }
        let at = { (ms: Double) in offset + (ms - start) / demo.speed }
        for n in source.notes where inside(n.startMs) {
            notes.append(
                ScheduledNote(
                    startMs: at(n.startMs), endMs: at(n.endMs), pitch: n.pitch, noteID: n.noteID, velocity: n.velocity)
            )
        }
        // The pedal as the score holds it where the section starts, then its marks inside the section.
        if source.pedals.last(where: { $0.timeMs < start })?.down == true {
            pedals.append(PedalChange(timeMs: offset, down: true))
        }
        pedals += source.pedals.filter { inside($0.timeMs) }.map { PedalChange(timeMs: at($0.timeMs), down: $0.down) }
        let demoEnd = at(end)
        if pedals.last?.down == true { pedals.append(PedalChange(timeMs: demoEnd, down: false)) }
        frames += source.frames.filter { inside($0.timeMs) }.map {
            HighlightFrame(timeMs: at($0.timeMs), noteIDs: $0.noteIDs)
        }
        if let first = source.measures.last(where: { $0.timeMs <= start }) {
            measures.append(MeasureMark(timeMs: offset, measureID: first.measureID))
        }
        measures += source.measures.filter { $0.timeMs > start && $0.timeMs < end }.map {
            MeasureMark(timeMs: at($0.timeMs), measureID: $0.measureID)
        }
        return Plan(
            schedule: PlaybackSchedule(
                notes: notes, pedals: pedals, frames: frames, measures: measures, durationMs: max(demoEnd, offset)),
            demoFromMs: offset)
    }
}
