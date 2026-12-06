using System.Runtime.InteropServices;
using System.Threading.Channels;

namespace PianoCoach.Input;

/// <summary>
/// MIDI 1.0 out to the connected piano (one per connection). It remembers which notes may be sounding and which
/// channels were used, so <see cref="ReleaseAll"/> and closing can release each note and then, on each channel used,
/// send Sustain Off (CC64 0) and All Notes Off (CC123) (R7.2): a stopped demo,
/// a disconnect, a switch to another device or closing the app never leaves a note sounding on the piano. A note-on
/// is tracked before it is written (a half-written one may sound); a release is untracked only once it was written.
/// Releasing attempts every held note and All Notes Off before it reports any failure. After <see cref="Dispose"/>
/// (the connection was closed or lost) every send is ignored. Thread-safe; messages go out in order.
/// </summary>
public abstract class PianoOut : IDisposable
{
    /// <summary>All Notes Off (control change 123) on channel 1.</summary>
    public static IReadOnlyList<byte> AllNotesOff { get; } = [0xB0, 123, 0];

    private readonly object _lock = new();
    private readonly SortedSet<(int Channel, int Pitch)> _held = [];
    private readonly SortedSet<int> _channels = [0];
    private bool _closed;
    private Exception? _closeError;

    /// <summary>The transport failed after it accepted a message (raised on any thread); later sends throw.</summary>
    public event Action<Exception>? Faulted;

    /// <summary>After <see cref="Dispose"/>: why releasing the notes or freeing the device could not be confirmed, else null.</summary>
    public Exception? CloseError
    {
        get
        {
            lock (_lock)
            {
                return _closeError;
            }
        }
    }

    /// <summary>Sends one MIDI 1.0 message; ignored once closed. Throws if the device did not take it.</summary>
    public void Send(byte[] message)
    {
        ArgumentNullException.ThrowIfNull(message);
        lock (_lock)
        {
            if (_closed)
            {
                return;
            }

            if (message.Length > 0 && message[0] is >= 0x80 and < 0xF0)
            {
                _channels.Add(message[0] & 0x0F);
            }

            if (message.Length >= 3 && (message[0] & 0xF0) == 0x90 && message[2] > 0)
            {
                _held.Add((message[0] & 0x0F, message[1] & 0x7F));
                Write(message);
            }
            else
            {
                Write(message);
                Untrack(message);
            }
        }
    }

    /// <summary>
    /// Releases every note that may be sounding, then sends Sustain Off and All Notes Off on each channel used. Every message is
    /// attempted; if any failed, an <see cref="IOException"/> is thrown afterwards and the unreleased notes stay tracked.
    /// </summary>
    public void ReleaseAll()
    {
        lock (_lock)
        {
            if (_closed)
            {
                return;
            }

            if (Silence() is { Count: > 0 } errors)
            {
                throw ReleaseFailure(errors);
            }
        }
    }

    /// <summary>
    /// Releases held notes and sends Sustain Off and All Notes Off (best effort: the device may already be gone), then frees the
    /// device. Never throws; a failure is kept in <see cref="CloseError"/>.
    /// </summary>
    public void Dispose()
    {
        List<Exception> errors;
        lock (_lock)
        {
            if (_closed)
            {
                return;
            }

            errors = Silence();
            _closed = true;
        }

        try
        {
            Release();
        }
        catch (Exception e) when (IsTransportError(e))
        {
            errors.Add(e);
        }

        lock (_lock)
        {
            _closeError = errors.Count > 0 ? ReleaseFailure(errors) : null;
        }
        GC.SuppressFinalize(this);
    }

    /// <summary>Writes one message to the device, in order with the earlier ones; throws if it cannot.</summary>
    protected abstract void Write(byte[] message);

    /// <summary>Frees the device once the last message (All Notes Off) was handed over; throws if that is not confirmed.</summary>
    protected virtual void Release()
    {
    }

    /// <summary>Reports a transport failure that happened after a message was accepted.</summary>
    protected void OnFaulted(Exception error) => Faulted?.Invoke(error);

    /// <summary>
    /// The notice for a lost piano. A closed output whose release was not confirmed is always mentioned, whether or not
    /// a demo was playing when the piano was lost; <paramref name="demoStopped"/> only adds that the demo stopped.
    /// </summary>
    public static string LossNotice(string device, bool demoStopped, PianoOut? closed)
    {
        var text = $"{device} is no longer connected.";
        if (demoStopped)
        {
            text += " The demo on it stopped.";
        }

        if (closed?.CloseError is { } error)
        {
            text += $" Releasing its notes could not be confirmed ({error.Message}); if a note keeps sounding, switch the piano off and on.";
        }

        return text + " Pick a device and press Connect to continue. The on-screen keyboard still works.";
    }

    internal static bool IsTransportError(Exception e) => e is IOException or InvalidOperationException or ObjectDisposedException
        or COMException or UnauthorizedAccessException or TimeoutException;

    private List<Exception> Silence()
    {
        var errors = new List<Exception>();
        var channels = _held.Select(h => h.Channel).Concat(_channels).Distinct().Order().ToList();
        foreach (var (channel, pitch) in _held.ToList())
        {
            if (TryWrite([(byte)(0x80 | channel), (byte)pitch, 0], errors))
            {
                _held.Remove((channel, pitch));
            }
        }

        foreach (var channel in channels)
        {
            TryWrite([(byte)(0xB0 | channel), 64, 0], errors);
            if (TryWrite([(byte)(0xB0 | channel), 123, 0], errors))
            {
                _held.RemoveWhere(h => h.Channel == channel);
            }
        }

        return errors;
    }

    private bool TryWrite(byte[] message, List<Exception> errors)
    {
        try
        {
            Write(message);
            return true;
        }
        catch (Exception e) when (IsTransportError(e))
        {
            errors.Add(e);
            return false;
        }
    }

    private static IOException ReleaseFailure(List<Exception> errors) =>
        new($"Could not confirm releasing the piano's notes: {errors[0].Message}",
            errors.Count == 1 ? errors[0] : new AggregateException(errors));

    private void Untrack(byte[] message)
    {
        if (message.Length < 3)
        {
            return;
        }

        var kind = message[0] & 0xF0;
        var channel = message[0] & 0x0F;
        if (kind is 0x80 or 0x90)
        {
            _held.Remove((channel, message[1] & 0x7F));
        }
        else if (kind == 0xB0 && message[1] is 123 or 120)
        {
            _held.RemoveWhere(h => h.Channel == channel);
        }
    }
}

/// <summary>MIDI out to a <see cref="FakePiano"/>: everything sent is recorded in <see cref="FakePiano.Received"/>.</summary>
public sealed class FakePianoOut(FakePiano piano) : PianoOut
{
    protected override void Write(byte[] message) => piano.Receive(message);
}

/// <summary>
/// MIDI out over an asynchronous transport (BLE-MIDI GATT writes): messages are queued and sent in order by one
/// worker. If a send fails (an exception, or a write the device did not accept) the output is faulted:
/// <see cref="PianoOut.Faulted"/> is raised, the rest of the queue is dropped and every later message throws.
/// Closing waits at most <c>drainTimeout</c> for the queue, ending with All Notes Off, and reports a timeout or
/// fault in <see cref="PianoOut.CloseError"/> instead of claiming the notes were released.
/// </summary>
public sealed class QueuedPianoOut : PianoOut
{
    private readonly Channel<byte[]> _queue = Channel.CreateUnbounded<byte[]>(new UnboundedChannelOptions { SingleReader = true });
    private readonly Func<byte[], Task> _send;
    private readonly TimeSpan _drainTimeout;
    private readonly Task _worker;
    private Exception? _fault;

    public QueuedPianoOut(Func<byte[], Task> send, TimeSpan drainTimeout)
    {
        _send = send;
        _drainTimeout = drainTimeout;
        _worker = Task.Run(RunAsync);
    }

    /// <summary>Why the transport stopped, or null while it works.</summary>
    public Exception? Fault => Volatile.Read(ref _fault);

    protected override void Write(byte[] message)
    {
        if (Fault is { } fault)
        {
            throw new IOException($"The piano's MIDI out stopped working: {fault.Message}", fault);
        }

        if (!_queue.Writer.TryWrite(message))
        {
            throw new IOException("The piano's MIDI out is closed.");
        }
    }

    protected override void Release()
    {
        _queue.Writer.TryComplete();
        bool drained;
        try
        {
            drained = _worker.Wait(_drainTimeout);
        }
        catch (AggregateException e)
        {
            throw new IOException("The piano's MIDI out failed while closing.", e.InnerException ?? e);
        }

        if (!drained)
        {
            throw new TimeoutException($"The last messages to the piano (ending with All Notes Off) were not confirmed within {_drainTimeout.TotalMilliseconds:0} ms.");
        }

        if (Fault is { } fault)
        {
            throw new IOException($"The piano's MIDI out stopped working: {fault.Message}", fault);
        }
    }

    private async Task RunAsync()
    {
        await foreach (var message in _queue.Reader.ReadAllAsync().ConfigureAwait(false))
        {
            try
            {
                await _send(message).ConfigureAwait(false);
            }
            catch (Exception e)
            {
                Volatile.Write(ref _fault, e);
                _queue.Writer.TryComplete();
                OnFaulted(e);
                return;
            }
        }
    }
}

/// <summary>A MIDI port as Windows lists it: its id, name and device container (null if unknown).</summary>
public sealed record MidiPortInfo(string Id, string Name, Guid? Container);

/// <summary>The piano's MIDI out for a connection, or why it has none: absent (<see cref="Problem"/> null) or failed.</summary>
public sealed record PianoOutResult(PianoOut? Out, string? Problem);

/// <summary>Finds and opens the MIDI out port of the same device as a selected MIDI input.</summary>
public static class PianoOutSelection
{
    /// <summary>
    /// The out port of the same device as <paramref name="input"/>: one in the input's known container (preferring
    /// the same name), else the only out port with exactly the input's name, unless both containers are known and
    /// differ (another device). Never the Windows GS synth. Null if there is no such port or it is ambiguous.
    /// </summary>
    public static MidiPortInfo? Choose(MidiPortInfo input, IEnumerable<MidiPortInfo> outs)
    {
        ArgumentNullException.ThrowIfNull(input);
        var candidates = outs.Where(o => !o.Name.Contains("GS Wavetable", StringComparison.OrdinalIgnoreCase)).ToList();
        if (Known(input.Container))
        {
            var same = candidates.Where(o => o.Container == input.Container).ToList();
            if (same.Count > 0)
            {
                return same.FirstOrDefault(o => SameName(o, input)) ?? same[0];
            }
        }

        var named = candidates.Where(o => SameName(o, input)).ToList();
        return named is [var only] && !(Known(input.Container) && Known(only.Container)) ? only : null;
    }

    /// <summary>
    /// Looks up and opens the out port (<see cref="Choose"/>). No matching port is <c>(null, null)</c>: the demo plays
    /// on the PC. A lookup or open that fails gives a <see cref="PianoOutResult.Problem"/>: the piano may have an out
    /// port, so the caller must not quietly play the demo elsewhere.
    /// </summary>
    public static async Task<PianoOutResult> OpenAsync(Func<Task<MidiPortInfo>> input, Func<Task<IReadOnlyList<MidiPortInfo>>> outs,
        Func<MidiPortInfo, Task<PianoOut?>> open)
    {
        ArgumentNullException.ThrowIfNull(input);
        ArgumentNullException.ThrowIfNull(outs);
        ArgumentNullException.ThrowIfNull(open);
        MidiPortInfo? port;
        try
        {
            port = Choose(await input().ConfigureAwait(false), await outs().ConfigureAwait(false));
        }
        catch (Exception e) when (PianoOut.IsTransportError(e) || e is ArgumentException)
        {
            return new PianoOutResult(null, $"its MIDI out could not be looked up ({e.Message})");
        }

        if (port is null)
        {
            return new PianoOutResult(null, null);
        }

        try
        {
            return await open(port).ConfigureAwait(false) is { } opened
                ? new PianoOutResult(opened, null)
                : new PianoOutResult(null, $"its MIDI out \"{port.Name}\" could not be opened (another app may be using it)");
        }
        catch (Exception e) when (PianoOut.IsTransportError(e) || e is ArgumentException)
        {
            return new PianoOutResult(null, $"its MIDI out \"{port.Name}\" could not be opened ({e.Message})");
        }
    }

    private static bool Known(Guid? container) => container is { } g && g != Guid.Empty;

    private static bool SameName(MidiPortInfo a, MidiPortInfo b) => string.Equals(a.Name, b.Name, StringComparison.OrdinalIgnoreCase);
}
