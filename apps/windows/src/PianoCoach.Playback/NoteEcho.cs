namespace PianoCoach.Playback;

/// <summary>
/// Sounds the notes of an input that has no sound of its own (the computer keyboard, the on-screen keyboard) on this
/// device's audio as they are played. A real piano sounds by itself and is never echoed. The output is opened once
/// (<see cref="WarmUp"/> opens it ahead of the first note, so that note is not late); a note pressed while it still
/// opens sounds when it is ready if it is still held. Thread-safe: each change of the held notes and the messages it
/// sends happen together under one lock, so the output always hears note-ons and note-offs in the order of the
/// changes (a release can never be overtaken by the note-ons of the output becoming ready).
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
        bool open;
        List<Exception> errors = [];
        lock (_lock)
        {
            if (_disposed)
            {
                return;
            }

            if (!_held.Add(pitch))
            {
                Send(o => o.NoteOff(pitch), errors); // a repeated note-on restarts the note
            }

            Sound(pitch, errors);
            open = _output is null;
        }

        Report(errors);
        if (open)
        {
            _ = Open();
        }
    }

    public void NoteOff(int pitch)
    {
        List<Exception> errors = [];
        lock (_lock)
        {
            if (_held.Remove(pitch))
            {
                Send(o => o.NoteOff(pitch), errors);
            }
        }

        Report(errors);
    }

    /// <summary>Releases every sounding note (input switched or lost, window deactivated or closed).</summary>
    public void ReleaseAll()
    {
        List<Exception> errors = [];
        lock (_lock)
        {
            int[] pitches = [.. _held];
            _held.Clear();
            Send(o =>
            {
                foreach (var p in pitches)
                {
                    o.NoteOff(p);
                }

                o.AllNotesOff();
            }, errors);
        }

        Report(errors);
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

        List<Exception> errors = [];
        lock (_lock)
        {
            if (_disposed)
            {
                (output as IDisposable)?.Dispose();
                return output;
            }

            _output = output;
            foreach (var pitch in _held)
            {
                Sound(pitch, errors); // the notes still held now, sent before any later change can be
            }
        }

        Report(errors);
        return output;
    }

    // Callers hold _lock.
    private void Sound(int pitch, List<Exception> errors)
    {
        if (Send(o => o.NoteOn(pitch), errors))
        {
            Interlocked.Increment(ref _sounded);
        }
    }

    // Callers hold _lock; failures are reported by Report after it is released.
    private bool Send(Action<IDemoOutput> send, List<Exception> errors)
    {
        if (_output is null)
        {
            return false;
        }

        try
        {
            send(_output);
            return true;
        }
        catch (Exception ex)
        {
            errors.Add(ex);
            return false;
        }
    }

    private void Report(List<Exception> errors)
    {
        foreach (var ex in errors)
        {
            Failed?.Invoke(ex);
        }
    }
}
