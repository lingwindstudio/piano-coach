namespace PianoCoach.Practice;

/// <summary>A piece's takes after a load or change. <paramref name="SetAsideAs"/> names the file an unreadable one was moved to, on the call that moved it.</summary>
public sealed record TakeState(IReadOnlyList<Take> Takes, string? SetAsideAs);

/// <summary>
/// A profile's takes (P17), one file per piece in its <c>takes-{profile}</c> folder, kept like the drill sets
/// (<see cref="DrillStore"/>): one load or change at a time, also across windows (one lock per profile); each change
/// applies to the file as it is then and replaces it whole; an unreadable file is moved aside, never overwritten; once
/// the profile is deleted no save brings its takes back.
/// </summary>
public sealed class TakeStore(string dir) : IDisposable
{
    private readonly SemaphoreSlim _gate = new(1, 1);

    public string Dir { get; } = Path.GetFullPath(dir);

    /// <summary>The file with the takes of the piece <paramref name="scoreId"/>.</summary>
    public string PathOf(string scoreId) => Path.Combine(Dir,
        Convert.ToHexStringLower(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(scoreId)))[..32] + ".json");

    public Task<TakeState> LoadAsync(string scoreId) => UpdateAsync(scoreId, null);

    /// <summary>Adds a sealed take, then keeps only what <see cref="Takes.Retain"/> keeps; throws <see cref="IOException"/> if the file cannot be read, set aside or saved.</summary>
    public Task<TakeState> AddAsync(Take take)
    {
        ArgumentNullException.ThrowIfNull(take);
        if (!Takes.IsValid(take))
        {
            throw new ArgumentException("The take is not well formed.", nameof(take));
        }

        return UpdateAsync(take.ScoreId, takes => Takes.Retain(takes.Where(t => t.Id != take.Id).Append(take)));
    }

    /// <summary>Keeps a take or lets it go with the recent ones; keeping one more than <see cref="Takes.MaxKept"/> throws <see cref="InvalidOperationException"/>.</summary>
    public Task<TakeState> SetKeptAsync(string scoreId, string id, bool kept) => UpdateAsync(scoreId, takes =>
    {
        if (kept && takes.Any(t => t.Id == id && !t.Kept) && !Takes.CanKeep(takes))
        {
            throw new InvalidOperationException($"Only {Takes.MaxKept} takes of a piece can be kept.");
        }

        return Takes.Retain(takes.Select(t => t.Id == id ? t with { Kept = kept } : t));
    });

    public Task<TakeState> DeleteAsync(string scoreId, string id) => UpdateAsync(scoreId, takes => [.. takes.Where(t => t.Id != id)]);

    public void Dispose() => _gate.Dispose();

    private async Task<TakeState> UpdateAsync(string scoreId, Func<IReadOnlyList<Take>, IReadOnlyList<Take>>? change)
    {
        ArgumentException.ThrowIfNullOrWhiteSpace(scoreId);
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            return await Task.Run(() => LocalFile.Locked(MutexName(Dir), "The takes are in use by another Piano Coach window. Try again.", () =>
            {
                var path = PathOf(scoreId);
                var takes = Read(path, out var setAside).Where(t => t.ScoreId == scoreId).ToList();
                if (change is null)
                {
                    return new TakeState(takes, setAside);
                }

                if (File.Exists(HistoryStore.RetiredPath(Dir)))
                {
                    throw new IOException("This profile was deleted, so the takes were not saved.");
                }

                var changed = change(takes);
                LocalFile.WriteWhole(path, TakeFile.Encode(changed));
                return new TakeState(changed, setAside);
            })).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    private static IReadOnlyList<Take> Read(string path, out string? setAside)
    {
        setAside = null;
        LocalFile.DeletePartials(path);
        if (!File.Exists(path))
        {
            return [];
        }

        try
        {
            return TakeFile.Decode(File.ReadAllText(path));
        }
        catch (Exception e) when (e is FormatException or System.Text.DecoderFallbackException)
        {
            setAside = LocalFile.SetAside(path);
            return [];
        }
    }

    internal static string MutexName(string dir) => LocalFile.MutexName("Takes", Path.GetFullPath(dir));

    /// <summary>Refuses saves to the takes of a profile being deleted (<see cref="ProfileStore"/>), holding their lock so a save already running finishes first.</summary>
    internal static void Retire(string dir) => LocalFile.Locked(MutexName(dir), "The takes are in use. Try again.", () =>
    {
        File.WriteAllBytes(HistoryStore.RetiredPath(dir), []);
        return true;
    });

    /// <summary>A delete that did not go through: saves are allowed again.</summary>
    internal static void Unretire(string dir) => File.Delete(HistoryStore.RetiredPath(dir));

    /// <summary>Deletes the takes of a deleted profile; the retired marker stays.</summary>
    internal static void Purge(string dir)
    {
        try
        {
            if (Directory.Exists(dir))
            {
                Directory.Delete(dir, recursive: true);
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            // The profile is gone and no save can bring its takes back; a file a reader holds open stays until the next delete.
        }
    }
}
