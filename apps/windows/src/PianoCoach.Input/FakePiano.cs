namespace PianoCoach.Input;

public enum FakeStepKind { NoteOn, NoteOff, Lose }

/// <summary>One scripted action of a <see cref="FakePiano"/>, done <paramref name="DelayMs"/> after the previous one.</summary>
public readonly record struct FakeStep(int DelayMs, FakeStepKind Kind, int Pitch = 0, int Velocity = 0);

/// <summary>
/// Where a script's time 0 is: <paramref name="At"/> on <paramref name="Clock"/> (milliseconds, monotonic). Sharing it
/// with the practice (the tempo session's start) keeps the notes on its beat however late the piano's worker starts.
/// </summary>
public sealed record FakeOrigin(Func<long> Clock, long At);

/// <summary>
/// A fake piano's script, timed from <paramref name="Origin"/> if given, else from when it starts playing. With a
/// <paramref name="Gate"/> it is closed-loop: each key press first waits for the gate (the app listening for notes), and the
/// rest of the script is timed from when the gate lets it go, so a paused practice never loses notes the piano played meanwhile.
/// </summary>
public sealed record FakePianoScript(IReadOnlyList<FakeStep> Steps, FakeOrigin? Origin = null, Func<CancellationToken, Task>? Gate = null);

/// <summary>
/// A simulated piano for tests and demos without hardware. It plays a script as raw MIDI 1.0 bytes (the same bytes a
/// USB or BLE piano delivers, so they go through <see cref="MidiParser"/>), can drop its connection, and records every
/// message the app sends to it. Thread-safe.
/// </summary>
public sealed class FakePiano(
    IReadOnlyList<FakeStep> script, Func<int, CancellationToken, Task>? delay = null, FakeOrigin? origin = null, Func<CancellationToken, Task>? gate = null)
{
    private readonly Func<int, CancellationToken, Task> _delay = delay ?? ((ms, token) => Task.Delay(ms, token));
    private readonly bool _injectedDelay = delay is not null;

    public FakePiano(FakePianoScript script, Func<int, CancellationToken, Task>? delay = null)
        : this((script ?? throw new ArgumentNullException(nameof(script))).Steps, delay, script.Origin, script.Gate)
    {
    }
    private readonly List<byte[]> _received = [];

    /// <summary>A MIDI message from the piano to the app.</summary>
    public event Action<byte[]>? MessageSent;

    /// <summary>The piano dropped the connection (a <see cref="FakeStepKind.Lose"/> step).</summary>
    public event Action? ConnectionLost;

    /// <summary>Messages the app sent to the piano, in order.</summary>
    public IReadOnlyList<byte[]> Received
    {
        get
        {
            lock (_received)
            {
                return [.. _received];
            }
        }
    }

    /// <summary>
    /// Plays the script until it ends, the piano is lost, or <paramref name="token"/> is cancelled. With a real or shared
    /// clock each step is scheduled against the script's time 0 (the <see cref="FakeOrigin"/> if given), so neither timer
    /// slack nor a late start of this worker moves the notes (tempo mode grades timing).
    /// </summary>
    public async Task PlayAsync(CancellationToken token)
    {
        var stopwatch = System.Diagnostics.Stopwatch.StartNew();
        long Elapsed() => origin is { } o ? o.Clock() - o.At : stopwatch.ElapsedMilliseconds;
        long at = 0;
        foreach (var step in script)
        {
            at += step.DelayMs;
            var wait = _injectedDelay && origin is null ? step.DelayMs : (int)Math.Max(0, at - Elapsed());
            if (wait > 0)
            {
                await _delay(wait, token).ConfigureAwait(false);
            }

            token.ThrowIfCancellationRequested();
            if (gate is not null && step.Kind == FakeStepKind.NoteOn)
            {
                var pending = gate(token);
                var held = !pending.IsCompleted;
                await pending.ConfigureAwait(false);
                if (held)
                {
                    // The rest of the script goes on from the release, so a worker that woke late before the gate does
                    // not bring the notes after it forward.
                    at = Math.Max(at, Elapsed());
                }
            }

            switch (step.Kind)
            {
                case FakeStepKind.NoteOn:
                    MessageSent?.Invoke([0x90, (byte)step.Pitch, (byte)step.Velocity]);
                    break;
                case FakeStepKind.NoteOff:
                    MessageSent?.Invoke([0x80, (byte)step.Pitch, 0]);
                    break;
                default:
                    ConnectionLost?.Invoke();
                    return;
            }
        }
    }

    /// <summary>The app sends a MIDI message to the piano (demo-out).</summary>
    public void Receive(ReadOnlySpan<byte> message)
    {
        lock (_received)
        {
            _received.Add(message.ToArray());
        }
    }

    /// <summary>
    /// A script that plays <paramref name="events"/> (each a chord of pitches) <paramref name="passes"/> times. In the
    /// first pass, before event <paramref name="wrongAtEvent"/>, it plays the wrong pitch <paramref name="wrongPitch"/>.
    /// Chord notes are pressed in reverse order. With <paramref name="loseAtEnd"/> the piano drops the connection afterwards.
    /// </summary>
    public static IReadOnlyList<FakeStep> PlayThrough(
        IReadOnlyList<IReadOnlyList<int>> events, int passes, int? wrongAtEvent = null, int wrongPitch = 61, bool loseAtEnd = false, int gapMs = 350)
    {
        ArgumentNullException.ThrowIfNull(events);
        var steps = new List<FakeStep>();
        var wait = 1000;
        void Add(FakeStepKind kind, int pitch = 0, int velocity = 0)
        {
            steps.Add(new(wait, kind, pitch, velocity));
            wait = 0;
        }

        for (var pass = 1; pass <= passes; pass++)
        {
            for (var i = 0; i < events.Count; i++)
            {
                if (pass == 1 && i == wrongAtEvent)
                {
                    wait += gapMs;
                    Add(FakeStepKind.NoteOn, wrongPitch, 70);
                    wait = gapMs / 2;
                    Add(FakeStepKind.NoteOff, wrongPitch);
                }

                var chord = events[i];
                wait += gapMs;
                for (var n = chord.Count - 1; n >= 0; n--)
                {
                    Add(FakeStepKind.NoteOn, chord[n], 80);
                    wait = 20;
                }

                wait = gapMs / 2;
                foreach (var pitch in chord)
                {
                    Add(FakeStepKind.NoteOff, pitch);
                }
            }
        }

        if (loseAtEnd)
        {
            wait += gapMs;
            Add(FakeStepKind.Lose);
        }

        return steps;
    }

    /// <summary>How <see cref="InTempo"/> plays each event, in order; events after these are played on time.</summary>
    public static readonly IReadOnlyList<string> TempoPlan = ["on time", "wrong note, then on time", "early", "late", "skipped"];

    /// <summary>Offset of the early and late notes in <see cref="InTempo"/>, in milliseconds.</summary>
    public const int TempoOffsetMs = 175;

    /// <summary>How long before the first event the extra tap of <see cref="InTempo"/> comes (more than any accept window).</summary>
    public const int ExtraTapLeadMs = 400;

    /// <summary>
    /// A tempo-mode script (R6) for events due at <paramref name="dueMs"/> (milliseconds after the script starts) with
    /// pitches <paramref name="events"/>, played as <see cref="TempoPlan"/> says. A chord's notes are pressed 20 ms apart so
    /// the latest one lands on the target time. <paramref name="wrongPitch"/> is played 120 ms before the second event, or,
    /// with <paramref name="extraBeforeStart"/> (rhythm practice, P6, where any key would take the second event), 400 ms
    /// before the first, outside every window, so it is an extra tap.
    /// </summary>
    public static IReadOnlyList<FakeStep> InTempo(
        IReadOnlyList<double> dueMs, IReadOnlyList<IReadOnlyList<int>> events, int wrongPitch, bool loseAtEnd = false, bool extraBeforeStart = false)
    {
        ArgumentNullException.ThrowIfNull(dueMs);
        ArgumentNullException.ThrowIfNull(events);
        var timed = new List<(double At, FakeStep Step)>();
        void Press(double at, IReadOnlyList<int> chord, int velocity)
        {
            for (var n = 0; n < chord.Count; n++)
            {
                var on = at - 20 * (chord.Count - 1 - n);
                timed.Add((on, new FakeStep(0, FakeStepKind.NoteOn, chord[chord.Count - 1 - n], velocity)));
                timed.Add((on + 80, new FakeStep(0, FakeStepKind.NoteOff, chord[chord.Count - 1 - n])));
            }
        }

        if (extraBeforeStart && events.Count > 0)
        {
            Press(dueMs[0] - ExtraTapLeadMs, [wrongPitch], 70);
        }

        for (var i = 0; i < events.Count; i++)
        {
            switch (i)
            {
                case 1:
                    if (!extraBeforeStart)
                    {
                        Press(dueMs[i] - 120, [wrongPitch], 70);
                    }

                    Press(dueMs[i], events[i], 80);
                    break;
                case 2: Press(dueMs[i] - TempoOffsetMs, events[i], 80); break;
                case 3: Press(dueMs[i] + TempoOffsetMs, events[i], 80); break;
                case 4: break;
                default: Press(dueMs[i], events[i], 80); break;
            }
        }

        if (loseAtEnd)
        {
            timed.Add(((dueMs.Count > 0 ? dueMs[^1] : 0) + 1000, new FakeStep(0, FakeStepKind.Lose)));
        }

        var steps = new List<FakeStep>();
        long last = 0;
        foreach (var (at, step) in timed.Select((t, order) => (t, order)).OrderBy(x => x.t.At).ThenBy(x => x.order).Select(x => x.t))
        {
            var time = Math.Max((long)Math.Round(at), last);
            steps.Add(step with { DelayMs = (int)(time - last) });
            last = time;
        }

        return steps;
    }

    /// <summary>The offset of <see cref="Even"/> in the app's scales E2E, which is the evenness it reports.</summary>
    public const int EvenOffsetMs = 20;

    /// <summary>
    /// A clean tempo pass (no wrong or missed notes, R11.2): each event's chord pressed together at its due time
    /// <paramref name="offsetMs"/> late, then early, in turn, and released 80 ms later. The scales E2E plays it so the
    /// ladder moves up and evenness (docs/ux.md Scales) has a known spread.
    /// </summary>
    public static IReadOnlyList<FakeStep> Even(IReadOnlyList<double> dueMs, IReadOnlyList<IReadOnlyList<int>> events, int offsetMs)
    {
        ArgumentNullException.ThrowIfNull(dueMs);
        ArgumentNullException.ThrowIfNull(events);
        var steps = new List<FakeStep>();
        long last = 0;
        for (var i = 0; i < events.Count; i++)
        {
            var on = Math.Max((long)Math.Round(dueMs[i] + (i % 2 == 0 ? offsetMs : -offsetMs)), last);
            for (var n = 0; n < events[i].Count; n++)
            {
                steps.Add(new FakeStep(n == 0 ? (int)(on - last) : 0, FakeStepKind.NoteOn, events[i][n], 80));
            }

            for (var n = 0; n < events[i].Count; n++)
            {
                steps.Add(new FakeStep(n == 0 ? 80 : 0, FakeStepKind.NoteOff, events[i][n]));
            }

            last = on + 80;
        }

        return steps;
    }
}
