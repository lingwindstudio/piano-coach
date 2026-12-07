/// Profile selection where only the latest choice counts: a choice still waiting for its profile to be read
/// when another one is made does nothing once it is read (A32), so a slower earlier choice never replaces a
/// newer one.
@MainActor
public final class LatestSelection {
    private var latest = 0

    public init() {}

    /// Runs `prepare`, then reports whether this is still the latest choice, which may then be committed.
    public func choose(_ prepare: @MainActor () async -> Void) async -> Bool {
        latest += 1
        let mine = latest
        await prepare()
        return mine == latest
    }
}
