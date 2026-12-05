namespace PianoCoach.Playback;

/// <summary>
/// Sounds the notes of an input that has no sound of its own (the computer keyboard, the on-screen keyboard) on this
/// device's audio as they are played. A real piano sounds by itself and is never echoed. The output is opened once
/// (<see cref="WarmUp"/> opens it ahead of the first note, so that note is not late); a note pressed while it still
/// opens sounds when it is ready if it is still held. Thread-safe.
/// </summary>
public sealed class NoteEcho(Func<Task<IDemoOutput>> openOutput) : IDisposable
{
    private readonly object _lock = new();
    private readonly HashSet<int> _held = [];
    private Task<IDemoOutput?>? _opening;
    private IDemoOutput? _output;
    private bool _disposed;
    private int _sounded;

    /// <summary>Opening or writing to the output failed; the note is dropped (the echo is best effort).</summary>
    public event Action<Exception>? Failed;

    /// <summary>Note-ons sent to the output so far.</summary>
    public int Sounded => Volatile.Read(ref _sounded);

    public Task WarmUp() => Open();

    public void NoteOn(int pitch)
    {
        IDemoOutput? output;
        lock (_lock)
        {
            if (_disposed)
            {
                return;
            }

            if (!_held.Add(pitch))
            {
                Send(_output, o => o.NoteOff(pitch)); // a repeated note-on restarts the note
            }

            output = _output;
        }

        if (output is null)
        {
            _ = Open();
            return;
        }

        Sound(output, pitch);
    }

    public void NoteOff(int pitch)
    {
        IDemoOutput? output;
        lock (_lock)
        {
            if (!_held.Remove(pitch))
            {
                return;
            }

            output = _output;
        }

        Send(output, o => o.NoteOff(pitch));
    }

    /// <summary>Releases every sounding note (input switched or lost, window deactivated or closed).</summary>
    public void ReleaseAll()
    {
        int[] pitches;
        IDemoOutput? output;
        lock (_lock)
        {
            pitches = [.. _held];
            _held.Clear();
            output = _output;
        }

        Send(output, o =>
        {
            foreach (var p in pitches)
            {
                o.NoteOff(p);
            }

            o.AllNotesOff();
        });
    }

    public void Dispose()
    {
        ReleaseAll();
        IDemoOutput? output;
        lock (_lock)
        {
            _disposed = true;
            output = _output;
            _output = null;
        }

        (output as IDisposable)?.Dispose();
    }

    private Task Open()
    {
        Task<IDemoOutput?> opening;
        lock (_lock)
        {
            if (_disposed || _output is not null)
            {
                return Task.CompletedTask;
            }

            if (_opening is null || _opening.IsCompleted)
            {
                _opening = OpenOnce(); // first time, or the last attempt failed
            }

            opening = _opening;
        }

        return opening;
    }

    private async Task<IDemoOutput?> OpenOnce()
    {
        IDemoOutput output;
        try
        {
            output = await openOutput().ConfigureAwait(false);
        }
        catch (Exception ex)
        {
            Failed?.Invoke(ex);
            return null;
        }

        int[] held;
        lock (_lock)
        {
            if (_disposed)
            {
                (output as IDisposable)?.Dispose();
                return output;
            }

            _output = output;
            held = [.. _held];
        }

        foreach (var pitch in held)
        {
            Sound(output, pitch);
        }

        return output;
    }

    private void Sound(IDemoOutput output, int pitch)
    {
        if (Send(output, o => o.NoteOn(pitch)))
        {
            Interlocked.Increment(ref _sounded);
        }
    }

    private bool Send(IDemoOutput? output, Action<IDemoOutput> send)
    {
        if (output is null)
        {
            return false;
        }

        try
        {
            send(output);
            return true;
        }
        catch (Exception ex)
        {
            Failed?.Invoke(ex);
            return false;
        }
    }
}
