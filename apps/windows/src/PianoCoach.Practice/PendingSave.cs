namespace PianoCoach.Practice;

public enum SaveOutcome
{
    Saved,
    Failed,
    TimedOut,
}

/// <summary>
/// A write that must not be lost silently: a practice report (R4.4: a stopped practice on close or on a profile switch) or a
/// finished note reading set. <see cref="TryAsync"/> waits a bounded time; after a failure or a timeout the record is kept,
/// and trying again first waits for a write that is still running, then writes again. The record keeps its id, so it is
/// saved once.
/// </summary>
public abstract class PendingWrite
{
    private Task? _write;

    /// <summary>Why the last try failed, or null.</summary>
    public string? Error { get; private set; }

    public bool Saved => _write is { IsCompletedSuccessfully: true };

    /// <summary>What <see cref="Error"/> says when the write is still waiting at the limit.</summary>
    protected abstract string Busy { get; }

    protected abstract Task WriteAsync();

    public async Task<SaveOutcome> TryAsync(TimeSpan limit)
    {
        if (_write is null || _write.IsFaulted || _write.IsCanceled)
        {
            _write = WriteAsync();
        }

        var write = _write;
        if (await Task.WhenAny(write, Task.Delay(limit)).ConfigureAwait(false) != write)
        {
            Error = Busy;
            return SaveOutcome.TimedOut;
        }

        try
        {
            await write.ConfigureAwait(false);
            Error = null;
            return SaveOutcome.Saved;
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ObjectDisposedException)
        {
            Error = e.Message;
            return SaveOutcome.Failed;
        }
    }
}

/// <summary>A practice report on its way into a history.</summary>
public sealed class PendingSave(HistoryStore store, HistoryEntry entry) : PendingWrite
{
    public HistoryStore Store { get; } = store;

    public HistoryEntry Entry { get; } = entry;

    protected override string Busy => "The history file is still busy (another Piano Coach window may be using it).";

    protected override Task WriteAsync() => Store.UpdateAsync(list => PracticeHistory.Add(list, Entry));
}

/// <summary>A finished note reading set on its way into its profile's sets.</summary>
public sealed class PendingDrillSave(DrillStore store, DrillRecord set) : PendingWrite
{
    public DrillStore Store { get; } = store;

    public DrillRecord Set { get; } = set;

    /// <summary>The sets as saved, once the write went through.</summary>
    public DrillState? State { get; private set; }

    protected override string Busy => "The note reading sets are still busy (another Piano Coach window may be using them).";

    protected override async Task WriteAsync() => State = await Store.AddAsync(Set).ConfigureAwait(false);
}

/// <summary>A finished Play it back set on its way into its profile's sets.</summary>
public sealed class PendingEarSave(EarStore store, EarRecord set) : PendingWrite
{
    public EarStore Store { get; } = store;

    public EarRecord Set { get; } = set;

    /// <summary>The sets as saved, once the write went through.</summary>
    public EarState? State { get; private set; }

    protected override string Busy => "The Play it back sets are still busy (another Piano Coach window may be using them).";

    protected override async Task WriteAsync() => State = await Store.AddAsync(Set).ConfigureAwait(false);
}

/// <summary>A recorded take on its way into its profile's takes of the piece.</summary>
public sealed class PendingTakeSave(TakeStore store, Take take) : PendingWrite
{
    public TakeStore Store { get; } = store;

    public Take Take { get; } = take;

    /// <summary>The piece's takes as saved, once the write went through.</summary>
    public TakeState? State { get; private set; }

    protected override string Busy => "The takes are still busy (another Piano Coach window may be using them).";

    protected override async Task WriteAsync() => State = await Store.AddAsync(Take).ConfigureAwait(false);
}

/// <summary>
/// Every save of this window that is not known to be written yet: the stopped practices (those started when the player
/// left a practice, and the one made on close), the finished drill and Play it back sets and the recorded takes. Closing waits for all of them (R4.4).
/// </summary>
public sealed class PendingSaves
{
    private readonly Lock _lock = new();
    private readonly List<PendingWrite> _saves = [];

    public T Add<T>(T save)
        where T : PendingWrite
    {
        lock (_lock)
        {
            _saves.Add(save);
        }

        return save;
    }

    /// <summary>Whether any save is not written yet.</summary>
    public bool Any
    {
        get
        {
            lock (_lock)
            {
                _saves.RemoveAll(s => s.Saved);
                return _saves.Count > 0;
            }
        }
    }

    /// <summary>
    /// <paramref name="sets"/> as read from <paramref name="store"/> together with the finished sets still on their way
    /// into it: a set counts (level, Home, 记录) from when it is finished, also while its write failed and waits for closing.
    /// </summary>
    public IReadOnlyList<DrillRecord> WithUnsaved(DrillStore store, IReadOnlyList<DrillRecord> sets)
    {
        lock (_lock)
        {
            return _saves.OfType<PendingDrillSave>().Where(s => s.Store == store).Aggregate(sets, (all, s) => DrillHistory.Add(all, s.Set));
        }
    }

    /// <summary>The Play it back sets read from <paramref name="store"/> together with those finished and not written yet.</summary>
    public IReadOnlyList<EarRecord> WithUnsaved(EarStore store, IReadOnlyList<EarRecord> sets)
    {
        lock (_lock)
        {
            return _saves.OfType<PendingEarSave>().Where(s => s.Store == store).Aggregate(sets, (all, s) => EarHistory.Add(all, s.Set));
        }
    }

    /// <summary>Tries every unwritten save at once within <paramref name="limit"/>; returns those still not saved (failed or busy).</summary>
    public async Task<IReadOnlyList<PendingWrite>> TryAllAsync(TimeSpan limit)
    {
        PendingWrite[] open;
        lock (_lock)
        {
            _saves.RemoveAll(s => s.Saved);
            open = [.. _saves];
        }

        var outcomes = await Task.WhenAll(open.Select(s => s.TryAsync(limit))).ConfigureAwait(false);
        lock (_lock)
        {
            _saves.RemoveAll(s => s.Saved);
        }

        return [.. open.Where((_, i) => outcomes[i] != SaveOutcome.Saved)];
    }
}
