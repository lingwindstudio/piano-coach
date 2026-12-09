namespace PianoCoach.Practice;

/// <summary>
/// Turns what is played during a practice session into one take per pass (P17, docs/domain.md "Take"). Not thread-safe:
/// the app feeds it from one thread with one monotonic clock in milliseconds.
/// <para>
/// A pass's take starts at <see cref="StartPass"/> (tempo mode: the first expected event's due time, so a late first
/// attack keeps its delay and an early one is at 0), else at its first note or cursor move. <see cref="EndPass"/> ends
/// the pass, but its take still gets the releases of the keys and pedal held then; it is sealed once they are all up,
/// <see cref="SealAfterMs"/> after the pass ended, when the next key goes down or when the session ends
/// (<see cref="Close"/>), and whatever is still held is released at that moment. A pass with no key played is no take.
/// The same key down twice (from two MIDI channels) needs two releases.
/// </para>
/// </summary>
public sealed class TakeRecorder<T>(Action<T, IReadOnlyList<TakeEvent>> onTake)
{
    public const long SealAfterMs = 4000;

    private sealed class Open(long origin)
    {
        public List<TakeEvent> Events { get; } = [];

        /// <summary>Held activations per pitch.</summary>
        public Dictionary<int, int> Down { get; } = [];

        public int Notes { get; set; }

        public int Pedal { get; private set; }

        public void Add(long t, TakeEventKind kind, int value, int velocity = 0) =>
            Events.Add(new(Math.Max(t - origin, Events.Count > 0 ? Events[^1].TimeMs : 0), kind, value, velocity));

        public void SetPedal(long t, int value)
        {
            if (value != Pedal)
            {
                Pedal = value;
                Add(t, TakeEventKind.Pedal, value);
            }
        }

        public bool Release(long t, int pitch)
        {
            if (!Down.TryGetValue(pitch, out var n))
            {
                return false;
            }

            if (n == 1)
            {
                Down.Remove(pitch);
            }
            else
            {
                Down[pitch] = n - 1;
            }

            Add(t, TakeEventKind.Off, pitch);
            return true;
        }
    }

    private Open? _current;
    private (T Tag, Open Take, long EndedAt)? _ended;
    private int _pedal;

    /// <summary>
    /// A pass starts with its take timed from <paramref name="originMs"/>, which may still be ahead; a pass already open is
    /// dropped. An ended take still held is left to the next call with the clock, as the origin is not the time now; so is
    /// the pass's first cursor <paramref name="cursor"/>, recorded at the origin (never pass a future time to <see cref="Cursor"/>).
    /// </summary>
    public void StartPass(long originMs, int? cursor = null)
    {
        var take = Begin(originMs);
        if (cursor is { } index)
        {
            take.Add(originMs, TakeEventKind.Cursor, index);
        }
    }

    /// <summary>A key went down (<paramref name="velocity"/> &gt; 0).</summary>
    public void NoteOn(long timeMs, int pitch, int velocity)
    {
        Expire(timeMs);
        Seal(timeMs);
        var take = _current ?? Begin(timeMs);
        take.Add(timeMs, TakeEventKind.On, pitch, Math.Clamp(velocity, 1, 127));
        take.Down[pitch] = take.Down.GetValueOrDefault(pitch) + 1;
        take.Notes++;
    }

    public void NoteOff(long timeMs, int pitch)
    {
        Expire(timeMs);
        if (_ended is { } ended && ended.Take.Release(timeMs, pitch))
        {
            SealIfReleased();
            return;
        }

        _current?.Release(timeMs, pitch);
    }

    /// <summary>The sustain pedal (CC64) changed to <paramref name="value"/>.</summary>
    public void Pedal(long timeMs, int value)
    {
        Expire(timeMs);
        _pedal = Math.Clamp(value, 0, 127);
        _current?.SetPedal(timeMs, _pedal);
        if (_ended is { } ended)
        {
            ended.Take.SetPedal(timeMs, _pedal);
            SealIfReleased();
        }
    }

    /// <summary>The cursor moved on to the expected event with <paramref name="index"/>.</summary>
    public void Cursor(long timeMs, int index)
    {
        Expire(timeMs);
        (_current ?? Begin(timeMs)).Add(timeMs, TakeEventKind.Cursor, index);
    }

    /// <summary>The pass ended; its take goes to the callback with <paramref name="tag"/> once sealed.</summary>
    public void EndPass(long timeMs, T tag)
    {
        Expire(timeMs);
        Seal(timeMs);
        var take = _current;
        _current = null;
        if (take is null || take.Notes == 0)
        {
            return;
        }

        _ended = (tag, take, timeMs);
        SealIfReleased();
    }

    /// <summary>Time passed with nothing played: an ended take still held <see cref="SealAfterMs"/> after its pass is sealed.</summary>
    public void Tick(long timeMs) => Expire(timeMs);

    /// <summary>The session ended or was left: the ended pass's take is sealed now and a pass not ended is dropped.</summary>
    public void Close(long timeMs)
    {
        Expire(timeMs);
        Seal(timeMs);
        _current = null;
    }

    private Open Begin(long origin)
    {
        _current = new Open(origin);
        _current.SetPedal(origin, _pedal);
        return _current;
    }

    private void Expire(long timeMs)
    {
        if (_ended is { } ended && timeMs - ended.EndedAt >= SealAfterMs)
        {
            Seal(ended.EndedAt + SealAfterMs);
        }
    }

    private void SealIfReleased()
    {
        if (_ended is { } ended && ended.Take.Down.Count == 0 && ended.Take.Pedal == 0)
        {
            Seal(0);
        }
    }

    private void Seal(long timeMs)
    {
        if (_ended is not { } ended)
        {
            return;
        }

        _ended = null;
        var take = ended.Take;
        foreach (var (pitch, n) in take.Down.OrderBy(d => d.Key).ToList())
        {
            for (var i = 0; i < n; i++)
            {
                take.Add(timeMs, TakeEventKind.Off, pitch);
            }
        }

        take.Down.Clear();
        take.SetPedal(timeMs, 0);
        onTake(ended.Tag, [.. take.Events]);
    }
}
