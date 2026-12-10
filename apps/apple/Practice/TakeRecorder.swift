/// Turns what is played during a practice session into one take per pass (P17, docs/domain.md "Take"). Not thread-safe:
/// the app feeds it from one actor with one monotonic clock in milliseconds.
///
/// A pass's take starts at `startPass` (tempo mode: the first expected event's due time, so a late first attack keeps
/// its delay and an early one is at 0), else at its first note or cursor move. `endPass` ends the pass, but its take
/// still gets the releases of the keys and pedal held then; it is sealed once they are all up, `sealAfterMs` after the
/// pass ended, when the next key goes down or when the session ends (`close`), and whatever is still held is released
/// at that moment. A pass with no key played is no take. The same key down twice (from two MIDI channels) needs two
/// releases.
public final class TakeRecorder<Tag> {
    public static var sealAfterMs: Int64 { 4000 }

    private final class Open {
        let origin: Int64
        var events: [TakeEvent] = []
        /// Held activations per pitch.
        var down: [Int: Int] = [:]
        var notes = 0
        private(set) var pedal = 0

        init(origin: Int64) { self.origin = origin }

        func add(_ t: Int64, _ kind: TakeEvent.Kind, _ value: Int, velocity: Int = 0) {
            events.append(TakeEvent(max(t - origin, events.last?.timeMs ?? 0), kind, value, velocity: velocity))
        }

        func setPedal(_ t: Int64, _ value: Int) {
            guard value != pedal else { return }
            pedal = value
            add(t, .pedal, value)
        }

        func release(_ t: Int64, _ pitch: Int) -> Bool {
            guard let n = down[pitch] else { return false }
            down[pitch] = n == 1 ? nil : n - 1
            add(t, .off, pitch)
            return true
        }
    }

    private let onTake: (Tag, [TakeEvent]) -> Void
    private var current: Open?
    private var ended: (tag: Tag, take: Open, endedAt: Int64)?
    private var pedal = 0

    public init(onTake: @escaping (Tag, [TakeEvent]) -> Void) {
        self.onTake = onTake
    }

    /// A pass starts with its take timed from `originMs`, which may still be ahead; a pass already open is dropped. An
    /// ended take still held is left to the next call with the clock, as the origin is not the time now; so is the
    /// pass's first `cursor`, recorded at the origin (never pass a future time to `cursor(_:index:)`).
    public func startPass(_ originMs: Int64, cursor: Int? = nil) {
        let take = begin(originMs)
        if let cursor { take.add(originMs, .cursor, cursor) }
    }

    /// A key went down.
    public func noteOn(_ timeMs: Int64, pitch: Int, velocity: Int) {
        expire(timeMs)
        seal(timeMs)
        let take = current ?? begin(timeMs)
        take.add(timeMs, .on, pitch, velocity: min(max(velocity, 1), 127))
        take.down[pitch, default: 0] += 1
        take.notes += 1
    }

    public func noteOff(_ timeMs: Int64, pitch: Int) {
        expire(timeMs)
        if let ended, ended.take.release(timeMs, pitch) {
            sealIfReleased()
            return
        }
        _ = current?.release(timeMs, pitch)
    }

    /// The sustain pedal (CC64) changed to `value`.
    public func pedal(_ timeMs: Int64, value: Int) {
        expire(timeMs)
        pedal = min(max(value, 0), 127)
        current?.setPedal(timeMs, pedal)
        if let ended {
            ended.take.setPedal(timeMs, pedal)
            sealIfReleased()
        }
    }

    /// The cursor moved on to the expected event with `index`.
    public func cursor(_ timeMs: Int64, index: Int) {
        expire(timeMs)
        (current ?? begin(timeMs)).add(timeMs, .cursor, index)
    }

    /// The pass ended; its take goes to `onTake` with `tag` once sealed.
    public func endPass(_ timeMs: Int64, tag: Tag) {
        expire(timeMs)
        seal(timeMs)
        let take = current
        current = nil
        guard let take, take.notes > 0 else { return }
        ended = (tag, take, timeMs)
        sealIfReleased()
    }

    /// Time passed with nothing played: an ended take still held `sealAfterMs` after its pass is sealed.
    public func tick(_ timeMs: Int64) { expire(timeMs) }

    /// The session ended or was left: the ended pass's take is sealed now and a pass not ended is dropped.
    public func close(_ timeMs: Int64) {
        expire(timeMs)
        seal(timeMs)
        current = nil
    }

    /// Whether an ended pass's take is still waiting for keys or the pedal to come up.
    public var isHolding: Bool { ended != nil }

    @discardableResult
    private func begin(_ origin: Int64) -> Open {
        let take = Open(origin: origin)
        take.setPedal(origin, pedal)
        current = take
        return take
    }

    private func expire(_ timeMs: Int64) {
        if let ended, timeMs - ended.endedAt >= Self.sealAfterMs {
            seal(ended.endedAt + Self.sealAfterMs)
        }
    }

    private func sealIfReleased() {
        if let ended, ended.take.down.isEmpty, ended.take.pedal == 0 { seal(0) }
    }

    private func seal(_ timeMs: Int64) {
        guard let ended else { return }
        self.ended = nil
        let take = ended.take
        for (pitch, n) in take.down.sorted(by: { $0.key < $1.key }) {
            for _ in 0..<n { take.add(timeMs, .off, pitch) }
        }
        take.down = [:]
        take.setPedal(timeMs, 0)
        onTake(ended.tag, take.events)
    }
}
