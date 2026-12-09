namespace PianoCoach.Input;

/// <summary>
/// One attempt to connect a device: the callbacks a device link uses to deliver MIDI bytes or report loss, tagged with
/// its connection number. Calls from a replaced, closed or lost attempt are ignored (R2.3).
/// </summary>
public sealed class InputAttempt
{
    private readonly Action<int, byte[]> _emit;
    private readonly Action<int> _lost;
    private readonly Func<int, bool> _isCurrent;

    internal InputAttempt(int connection, Action<int, byte[]> emit, Action<int> lost, Func<int, bool> isCurrent)
    {
        Connection = connection;
        _emit = emit;
        _lost = lost;
        _isCurrent = isCurrent;
    }

    public int Connection { get; }

    /// <summary>Raw MIDI 1.0 bytes arrived on this connection.</summary>
    public void Emit(byte[] message) => _emit(Connection, message);

    /// <summary>The device of this connection went away.</summary>
    public void Lost() => _lost(Connection);

    /// <summary>Throws <see cref="OperationCanceledException"/> if the attempt was replaced, e.g. during an await.</summary>
    public void EnsureCurrent()
    {
        if (!_isCurrent(Connection))
        {
            throw new OperationCanceledException();
        }
    }
}

/// <summary>
/// The platform-neutral part of the Input context (D5, R2.3): at most one explicitly chosen connection. Connecting
/// closes the previous one; a lost device is reported once and never replaced. Every note carries its connection, and
/// the consumer must check <see cref="IsCurrent"/> right before grading, so notes queued from an old, switched or lost
/// connection are dropped. <typeparamref name="TLink"/> holds one connection's device resources. Thread-safe.
/// </summary>
public sealed class InputConnections<TDevice, TLink> : IDisposable
    where TDevice : class
    where TLink : class, IDisposable
{
    private readonly object _lock = new();
    private readonly ConnectionGate _gate = new();
    private TDevice? _device;
    private TLink? _link;
    private int _connection;
    private CancellationTokenSource? _opening;
    private bool _disposed;

    /// <summary>A note and the connection it arrived on. Raised on the device's thread.</summary>
    public event Action<int, NoteMessage>? NoteReceived;

    /// <summary>A sustain pedal value (0–127) and the connection it arrived on. Raised on the device's thread.</summary>
    public event Action<int, int>? PedalReceived;

    /// <summary>The connected device went away. Raised once, on the device's thread.</summary>
    public event Action<TDevice>? ConnectionLost;

    public TDevice? Connected
    {
        get
        {
            lock (_lock)
            {
                return _device;
            }
        }
    }

    public TLink? ConnectedLink
    {
        get
        {
            lock (_lock)
            {
                return _link;
            }
        }
    }

    public bool IsCurrent(int connection) => _gate.IsCurrent(connection);

    /// <summary>
    /// Closes the current connection, creates a link for <paramref name="device"/> and opens it. Returns false if a
    /// later connect, a disconnect or disposal replaced this attempt while it was opening; the link is then released.
    /// If opening fails, the link is released and the exception rethrown. <paramref name="connected"/> runs once the
    /// link is current, before any other connect can replace it.
    /// An open still waiting is given up on at once when a later connect, a disconnect or disposal replaces it, and after
    /// <paramref name="timeout"/> (then <see cref="TimeoutException"/> is thrown and nothing is connected). Its link is
    /// released then and again once the open finishes, if it ever does.
    /// </summary>
    public async Task<bool> ConnectAsync(TDevice device, Func<InputAttempt, TLink> create, Func<TLink, Task> open, Action<TLink>? connected = null,
        TimeSpan? timeout = null)
    {
        ArgumentNullException.ThrowIfNull(device);
        ArgumentNullException.ThrowIfNull(create);
        ArgumentNullException.ThrowIfNull(open);
        int connection;
        CancellationTokenSource waiting;
        lock (_lock)
        {
            ObjectDisposedException.ThrowIf(_disposed, this);
            CloseCurrent();
            connection = _gate.Connect();
            _opening = waiting = new CancellationTokenSource();
        }
        var link = create(new InputAttempt(connection, Emit, Lost, _gate.IsCurrent));
        var opening = Task.CompletedTask;
        try
        {
            opening = open(link);
            await opening.WaitAsync(timeout ?? Timeout.InfiniteTimeSpan, waiting.Token).ConfigureAwait(false);
        }
        catch (OperationCanceledException) when (waiting.IsCancellationRequested)
        {
            GiveUp(link, opening);
            return false;
        }
        catch (TimeoutException) when (!opening.IsCompleted)
        {
            lock (_lock)
            {
                if (_gate.IsCurrent(connection))
                {
                    _gate.Close();
                }
            }
            GiveUp(link, opening);
            throw new TimeoutException($"No answer within {timeout!.Value.TotalSeconds:0} seconds.");
        }
        catch (OperationCanceledException)
        {
            link.Dispose();
            return false;
        }
        catch
        {
            link.Dispose();
            lock (_lock)
            {
                if (_gate.IsCurrent(connection))
                {
                    _gate.Close();
                }
            }
            throw;
        }
        lock (_lock)
        {
            if (_disposed || !_gate.IsCurrent(connection))
            {
                link.Dispose();
                return false;
            }
            _device = device;
            _link = link;
            _connection = connection;
            connected?.Invoke(link);
            return true;
        }
    }

    public void Disconnect()
    {
        lock (_lock)
        {
            CloseCurrent();
        }
    }

    public void Dispose()
    {
        lock (_lock)
        {
            _disposed = true;
            CloseCurrent();
        }
    }

    private void Emit(int connection, byte[] message)
    {
        if (MidiParser.ParseMidi1(message) is { } note && _gate.IsCurrent(connection))
        {
            NoteReceived?.Invoke(connection, note);
        }
        else if (MidiParser.ParsePedal(message) is { } pedal && _gate.IsCurrent(connection))
        {
            PedalReceived?.Invoke(connection, pedal);
        }
    }

    private void Lost(int connection)
    {
        TDevice device;
        lock (_lock)
        {
            if (_link is not { } link || _device is null || _connection != connection || !_gate.Lose(connection))
            {
                return;
            }
            device = _device;
            _device = null;
            _link = null;
            link.Dispose();
        }
        ConnectionLost?.Invoke(device);
    }

    /// <summary>Releases the link of an open that is no longer waited for, now and again once the open finishes.</summary>
    private static void GiveUp(TLink link, Task opening)
    {
        link.Dispose();
        _ = opening.ContinueWith(t =>
        {
            _ = t.Exception; // observed: nobody waits for it any more
            link.Dispose();
        }, CancellationToken.None, TaskContinuationOptions.ExecuteSynchronously, TaskScheduler.Default);
    }

    private void CloseCurrent()
    {
        _opening?.Cancel();
        _opening = null;
        _gate.Close();
        _link?.Dispose();
        _link = null;
        _device = null;
    }
}
