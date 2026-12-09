namespace PianoCoach.Practice;

/// <summary>A profile's note reading sets after a load or save. <paramref name="SetAsideAs"/> names the file an unreadable one was moved to, on the call that moved it.</summary>
public sealed record DrillState(IReadOnlyList<DrillRecord> Sets, string? SetAsideAs);

/// <summary>
/// <c>drill-{profile}.json</c> (docs/ux.md "Note reading drill"), kept like the practice history (<see cref="HistoryStore"/>):
/// one load or save at a time, also across windows (a lock per file); each save applies to the file as it is then and
/// replaces it whole; an unreadable file is moved aside, never overwritten; once its profile is deleted no save brings it back.
/// </summary>
public sealed class DrillStore(string path) : IDisposable
{
    private readonly SemaphoreSlim _gate = new(1, 1);

    public string FilePath { get; } = Path.GetFullPath(path);

    public Task<DrillState> LoadAsync() => UpdateAsync(null);

    /// <summary>Adds a finished set; throws <see cref="IOException"/> if the file cannot be read, set aside or saved.</summary>
    public Task<DrillState> AddAsync(DrillRecord set)
    {
        if (!DrillHistory.IsValid(set))
        {
            throw new ArgumentException("The set has values out of range.", nameof(set));
        }

        return UpdateAsync(sets => DrillHistory.Add(sets, set));
    }

    private async Task<DrillState> UpdateAsync(Func<IReadOnlyList<DrillRecord>, IReadOnlyList<DrillRecord>>? change)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            return await Task.Run(() => LocalFile.Locked(MutexName(FilePath), "The note reading sets are in use by another Piano Coach window. Try again.", () =>
            {
                var sets = Read(out var setAside);
                if (change is not null)
                {
                    if (File.Exists(HistoryStore.RetiredPath(FilePath)))
                    {
                        throw new IOException("This profile was deleted, so the set was not saved.");
                    }

                    sets = change(sets);
                    LocalFile.WriteWhole(FilePath, DrillHistory.Encode(sets));
                }

                return new DrillState(sets, setAside);
            })).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    public void Dispose() => _gate.Dispose();

    internal static string MutexName(string path) => LocalFile.MutexName("Drill", Path.GetFullPath(path));

    /// <summary>
    /// Refuses saves to the sets of a profile being deleted (<see cref="ProfileStore"/>), holding their lock so a save
    /// already running finishes first; <see cref="Purge"/> then deletes them once the delete is committed.
    /// </summary>
    internal static void Retire(string path) => LocalFile.Locked(MutexName(path), "The note reading sets are in use. Try again.", () =>
    {
        File.WriteAllBytes(HistoryStore.RetiredPath(path), []);
        return true;
    });

    /// <summary>A delete that did not go through: saves are allowed again.</summary>
    internal static void Unretire(string path) => File.Delete(HistoryStore.RetiredPath(path));

    /// <summary>Deletes the sets of a deleted profile, also any unreadable copies set aside; the retired marker stays.</summary>
    internal static void Purge(string path)
    {
        try
        {
            LocalFile.DeletePartials(path);
            File.Delete(path);
            foreach (var unreadable in Directory.GetFiles(Path.GetDirectoryName(path)!, Path.GetFileName(path) + ".unreadable*"))
            {
                File.Delete(unreadable);
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // The profile is gone and no save can bring its sets back; a copy a reader holds open stays until the next delete.
        }
    }

    private IReadOnlyList<DrillRecord> Read(out string? setAside)
    {
        setAside = null;
        LocalFile.DeletePartials(FilePath);
        if (!File.Exists(FilePath))
        {
            return [];
        }

        try
        {
            return DrillHistory.Decode(File.ReadAllText(FilePath));
        }
        catch (Exception e) when (e is FormatException or System.Text.DecoderFallbackException)
        {
            setAside = LocalFile.SetAside(FilePath);
            return [];
        }
    }
}
