using System.Diagnostics;

namespace PianoCoach.Playback;

/// <summary>Where demo notes sound: the connected piano, else the Windows GS synth (fakes in tests).</summary>
public interface IDemoOutput
{
    void NoteOn(int pitch);
    void NoteOff(int pitch);

    /// <summary>A note at the written dynamic; outputs without velocity play it as <see cref="NoteOn(int)"/>.</summary>
    void NoteOn(int pitch, int velocity) => NoteOn(pitch);

    /// <summary>Presses or lifts the sustain pedal (CC64).</summary>
    void Sustain(bool down)
    {
    }

    /// <summary>
    /// Called when a run ends (played to the end, stopped, replaced or failed), after its notes were released. A sounding
    /// output lifts the sustain pedal (CC64 0) and then sends All Notes Off (CC123) on each channel it used (R7.2).
    /// </summary>
    void AllNotesOff()
    {
    }
}

/// <summary>
/// Plays a <see cref="DemoPlan"/> on a background thread. Never touches practice state.
/// <para>Lifetime rules: <see cref="Active"/> is true from <see cref="StartAsync"/> (including the wait for the output)
/// until <see cref="Stopped"/> is raised. <see cref="Stop"/> cancels a pending start too. A run only starts after the
/// previous run released its notes, and <see cref="Stopped"/> is raised only after that release.</para>
/// <para><paramref name="post"/> marshals <see cref="ActionPlayed"/> and <see cref="Stopped"/> to the consumer
/// (the UI thread); actions from a stopped or replaced run are never delivered.</para>
/// </summary>
public sealed class DemoPlayer(Func<Task<IDemoOutput>> openOutput, Action<Action> post) : IDisposable
{
    private readonly object _lock = new();
    private Task<IDemoOutput>? _output;
    private Run? _run;
    private Task _lastRunDone = Task.CompletedTask;
    private int _revision;
    private bool _active;
    private bool _stopping;
    private bool _disposed;

    public event Action<DemoAction>? ActionPlayed;
    public event Action? Stopped;

    /// <summary>A run's output failed (also while releasing a stopped or replaced run); raised before <see cref="Stopped"/>.</summary>
    public event Action<Exception>? Failed;

    public bool Active
    {
        get
        {
            lock (_lock)
            {
                return _active;
            }
        }
    }

    /// <summary>Opening the output can take seconds; start it early so the first demo starts promptly.</summary>
    public Task WarmUp() => Output();

    private Task<IDemoOutput> Output()
    {
        lock (_lock)
        {
            return _output ??= Task.Run(openOutput);
        }
    }

    /// <summary>Completes when the last started run has released its notes (also after <see cref="Stop"/> or <see cref="Dispose"/>).</summary>
    public Task Idle
    {
        get
        {
            lock (_lock)
            {
                return _lastRunDone;
            }
        }
    }

    /// <summary>
    /// Plays <paramref name="plan"/> on <paramref name="output"/> (the connected piano), or on the player's own output
    /// if null. Returns false if the start was cancelled or replaced while waiting.
    /// </summary>
    public async Task<bool> StartAsync(DemoPlan plan, IDemoOutput? output = null)
    {
        int revision;
        Task previous;
        lock (_lock)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            revision = ++_revision;
            _active = true;
            _stopping = false;
            previous = CancelRun();
        }
        await previous.ConfigureAwait(false);
        Task<IDemoOutput> opening;
        lock (_lock)
        {
            if (revision != _revision || _disposed)
            {
                return false;
            }
            opening = output is null ? Output() : Task.FromResult(output);
        }
        try
        {
            output = await opening.ConfigureAwait(false);
        }
        catch
        {
            lock (_lock)
            {
                if (_output == opening)
                {
                    _output = null;
                }
                if (revision != _revision || _disposed)
                {
                    return false;
                }
            }
            post(() => Finish(revision));
            throw;
        }
        lock (_lock)
        {
            if (revision != _revision || _disposed)
            {
                return false;
            }
            _run = new Run(revision);
            _lastRunDone = _run.Done.Task;
            var run = _run;
            var sink = output;
            new Thread(() => Play(plan, sink, run)) { IsBackground = true, Name = "Demo playback", Priority = ThreadPriority.AboveNormal }.Start();
            return true;
        }
    }

    /// <summary>Stops playback or a pending start; <see cref="Stopped"/> follows once the notes are released.</summary>
    public void Stop()
    {
        int revision;
        Task previous;
        lock (_lock)
        {
            // Idempotent: a second Stop while the first one waits for the release changes nothing.
            if (!_active || _disposed || _stopping)
            {
                return;
            }
            _stopping = true;
            revision = ++_revision;
            previous = CancelRun();
        }
        previous.ContinueWith(_ => post(() => Finish(revision)), TaskScheduler.Default);
    }

    /// <summary>Cancels the current run; returns when the last started run has released its notes.</summary>
    private Task CancelRun()
    {
        if (_run is { } run)
        {
            _run = null;
            run.Cancel.Cancel();
        }
        return _lastRunDone;
    }

    /// <summary>
    /// Never throws: a failing output ends the run, every note it still holds gets a release attempt, the run is
    /// always settled. A failure is always reported through <see cref="Failed"/> (unless disposed), even for a run
    /// that was stopped or replaced, because its notes may still sound; it is posted before the run settles, so it
    /// arrives before the <see cref="Stopped"/> that follows.
    /// </summary>
    private void Play(DemoPlan plan, IDemoOutput output, Run run)
    {
        // Held activations per pitch: the same key down twice (a take's two channels, a unison) attacks again and is
        // released by its last NoteOff, not its first.
        var sounding = new Dictionary<int, int>();
        Exception? failure = null;
        try
        {
            var clock = Stopwatch.StartNew();
            while (!run.Cancel.IsCancellationRequested && !plan.Done)
            {
                foreach (var action in plan.Due(clock.Elapsed.TotalMilliseconds))
                {
                    if (run.Cancel.IsCancellationRequested)
                    {
                        break;
                    }
                    if (action.Kind == DemoActionKind.NoteOn)
                    {
                        sounding[action.Pitch] = sounding.GetValueOrDefault(action.Pitch) + 1;
                        output.NoteOn(action.Pitch, action.Velocity);
                    }
                    else if (action.Kind is DemoActionKind.SustainOn or DemoActionKind.SustainOff)
                    {
                        output.Sustain(action.Kind == DemoActionKind.SustainOn);
                    }
                    else if (action.Kind == DemoActionKind.NoteOff && sounding.TryGetValue(action.Pitch, out var held))
                    {
                        if (held > 1)
                        {
                            sounding[action.Pitch] = held - 1;
                        }
                        else
                        {
                            sounding.Remove(action.Pitch);
                            output.NoteOff(action.Pitch);
                        }
                    }
                    post(() => Deliver(run.Revision, action));
                }
                Thread.Sleep(2);
            }
        }
        catch (Exception ex)
        {
            failure = ex;
        }
        finally
        {
            foreach (var pitch in sounding.Keys)
            {
                try
                {
                    output.NoteOff(pitch);
                }
                catch (Exception ex)
                {
                    failure ??= ex;
                }
            }
            try
            {
                output.AllNotesOff();
            }
            catch (Exception ex)
            {
                failure ??= ex;
            }
            if (failure is { } f)
            {
                post(() => Report(f));
            }
            run.Done.TrySetResult();
            post(() => Finish(run.Revision));
        }
    }

    private bool IsCurrent(int revision)
    {
        lock (_lock)
        {
            return revision == _revision && !_disposed;
        }
    }

    private void Deliver(int revision, DemoAction action)
    {
        if (IsCurrent(revision))
        {
            ActionPlayed?.Invoke(action);
        }
    }

    private void Report(Exception failure)
    {
        lock (_lock)
        {
            if (_disposed)
            {
                return;
            }
        }
        Failed?.Invoke(failure);
    }

    private void Finish(int revision)
    {
        lock (_lock)
        {
            if (revision != _revision || !_active || _disposed)
            {
                return;
            }
            _active = false;
            _stopping = false;
            _run = null;
        }
        Stopped?.Invoke();
    }

    /// <summary>Stops any run; the output is disposed after the run released its notes.</summary>
    public void Dispose()
    {
        Task previous;
        Task<IDemoOutput>? output;
        lock (_lock)
        {
            if (_disposed)
            {
                return;
            }
            _disposed = true;
            _active = false;
            ++_revision;
            previous = CancelRun();
            output = _output;
        }
        if (output is not null)
        {
            Task.WhenAll(previous, output).ContinueWith(_ =>
            {
                if (output.IsCompletedSuccessfully && output.Result is IDisposable d)
                {
                    d.Dispose();
                }
            }, TaskScheduler.Default);
        }
    }

    private sealed class Run(int revision)
    {
        public int Revision { get; } = revision;
        public CancellationTokenSource Cancel { get; } = new();
        public TaskCompletionSource Done { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

    }
}
