namespace PianoCoach.Practice;

/// <summary>The profiles after a load or change. <paramref name="SetAsideAs"/> names the file an unreadable profiles list was moved to;
/// <paramref name="Migrated"/> is true on the load that moved the history from before profiles into the default profile.</summary>
public sealed record ProfileState(IReadOnlyList<Profile> Profiles, string? SetAsideAs, bool Migrated);

/// <summary>
/// <c>profiles.json</c> and one <c>history-{id}.json</c> per profile in the app's private local folder (W16; never uploaded).
/// The first load after an upgrade creates the default profile and copies the old <c>history.json</c> into it before the
/// profiles list is written, then renames the old file to <c>history.json.migrated</c>; a load cut short repeats the copy, so
/// no session is lost.
/// </summary>
public sealed class ProfileStore(string dir) : IDisposable
{
    private readonly SemaphoreSlim _gate = new(1, 1);

    public string Dir { get; } = Path.GetFullPath(dir);

    public string FilePath => Path.Combine(Dir, "profiles.json");

    public string LegacyHistoryPath => Path.Combine(Dir, "history.json");

    public string HistoryPath(Profile profile) => HistoryPath(profile.Id);

    private string HistoryPath(string id) => Path.Combine(Dir, $"history-{id}.json");

    /// <summary>The profile's note reading sets (<see cref="DrillStore"/>).</summary>
    public string DrillPath(Profile profile) => DrillPath(profile.Id);

    private string DrillPath(string id) => Path.Combine(Dir, $"drill-{id}.json");

    /// <summary>The profile's finding keys sets (<see cref="DrillStore"/>), apart from its note reading sets.</summary>
    public string KeysPath(Profile profile) => KeysPath(profile.Id);

    private string KeysPath(string id) => Path.Combine(Dir, $"keys-{id}.json");

    /// <summary>The profile's Play it back sets (<see cref="EarStore"/>), apart from its other drills.</summary>
    public string EarPath(Profile profile) => EarPath(profile.Id);

    private string EarPath(string id) => Path.Combine(Dir, $"ear-{id}.json");

    private IEnumerable<string> DrillPaths(string id) => [DrillPath(id), KeysPath(id), EarPath(id)];

    /// <summary>The folder of the profile's takes (<see cref="TakeStore"/>).</summary>
    public string TakesDir(Profile profile) => TakesDir(profile.Id);

    private string TakesDir(string id) => Path.Combine(Dir, $"takes-{id}");

    public Task<ProfileState> LoadAsync() => RunAsync(null);

    /// <summary>Adds a profile; throws <see cref="ArgumentException"/> if it is not allowed.</summary>
    public Task<ProfileState> CreateAsync(string name, string avatar) =>
        RunAsync(list => Profiles.Add(list, Guid.NewGuid().ToString("N"), name, avatar));

    /// <summary>Renames a profile or gives it a new avatar, in one write.</summary>
    public Task<ProfileState> ChangeAsync(string id, string name, string avatar) =>
        RunAsync(list => Profiles.Change(list, id, name, avatar));

    /// <summary>Deletes a profile, its practice history, its note reading and finding keys sets and its takes.</summary>
    public Task<ProfileState> DeleteAsync(string id) =>
        RunAsync(list => Profiles.Remove(list, id), deleted: id);

    public void Dispose() => _gate.Dispose();

    private async Task<ProfileState> RunAsync(Func<IReadOnlyList<Profile>, IReadOnlyList<Profile>>? change, string? deleted = null)
    {
        await _gate.WaitAsync().ConfigureAwait(false);
        try
        {
            return await Task.Run(() => LocalFile.Locked(LocalFile.MutexName("Profiles", FilePath),
                "The profiles are in use by another Piano Coach window. Try again.", () =>
                {
                    var state = Read();
                    if (change is null)
                    {
                        return state;
                    }

                    var list = change(state.Profiles);
                    if (deleted is null)
                    {
                        LocalFile.WriteWhole(FilePath, Profiles.Encode(list));
                    }
                    else
                    {
                        Delete(deleted, list);
                    }

                    return state with { Profiles = list };
                })).ConfigureAwait(false);
        }
        finally
        {
            _gate.Release();
        }
    }

    /// <summary>
    /// Holding the history's own lock (so a save already running finishes first): retires the file name so no later save
    /// can bring the history back, moves the history out of the way, then saves the list without the profile. If any step
    /// fails, the history and its file name are put back before the error is reported; if the app stops part-way, the next
    /// load finds the profile still listed with its file name retired and puts them back (<see cref="Repair"/>). Once the
    /// list is written the delete is committed: a <c>.deleted</c> marker records that before the moved copy is removed, so
    /// a copy left behind is never taken for an unfinished delete if the list later has to be rebuilt (<see cref="Recover"/>).
    /// </summary>
    private void Delete(string id, IReadOnlyList<Profile> list)
    {
        var path = HistoryPath(id);
        LocalFile.Locked(HistoryStore.MutexName(path), "The profile's practice history is in use. Try again.", () =>
        {
            LocalFile.DeletePartials(path);
            var moved = path + ".deleting";
            File.WriteAllBytes(HistoryStore.RetiredPath(path), []);
            try
            {
                foreach (var drill in DrillPaths(id))
                {
                    DrillStore.Retire(drill);
                }

                TakeStore.Retire(TakesDir(id));
                if (File.Exists(path))
                {
                    File.Move(path, moved, overwrite: true);
                }

                LocalFile.WriteWhole(FilePath, Profiles.Encode(list));
            }
            catch
            {
                Restore(path);
                foreach (var drill in DrillPaths(id))
                {
                    DrillStore.Unretire(drill);
                }

                TakeStore.Unretire(TakesDir(id));
                throw;
            }

            foreach (var drill in DrillPaths(id))
            {
                DrillStore.Purge(drill);
            }

            TakeStore.Purge(TakesDir(id));

            try
            {
                if (File.Exists(moved))
                {
                    File.WriteAllBytes(DeletedPath(path), []);
                    File.Delete(moved);
                    File.Delete(DeletedPath(path));
                }
            }
            catch (Exception e) when (e is IOException or UnauthorizedAccessException)
            {
                // The profile is gone and its file name retired; a leftover copy is only read back if the commit marker
                // could not be written either, and then keeping the sessions is the safe side.
            }

            return true;
        });
    }

    /// <summary>A listed profile whose history is retired or moved aside is left from a delete that did not finish: undo it.</summary>
    private IReadOnlyList<Profile> Repair(IReadOnlyList<Profile> list)
    {
        foreach (var path in list.SelectMany(p => DrillPaths(p.Id)))
        {
            DrillStore.Unretire(path);
        }

        foreach (var profile in list)
        {
            TakeStore.Unretire(TakesDir(profile.Id));
        }

        foreach (var path in list.Select(HistoryPath))
        {
            if (File.Exists(HistoryStore.RetiredPath(path)) || File.Exists(path + ".deleting"))
            {
                LocalFile.Locked(HistoryStore.MutexName(path), "The profile's practice history is in use. Try again.", () =>
                {
                    Restore(path);
                    return true;
                });
            }
        }

        return list;
    }

    private static string DeletedPath(string path) => path + ".deleted";

    private static void Restore(string path)
    {
        var moved = path + ".deleting";
        if (File.Exists(moved) && !File.Exists(path))
        {
            File.Move(moved, path);
        }

        if (File.Exists(HistoryStore.RetiredPath(path)))
        {
            File.Delete(HistoryStore.RetiredPath(path));
        }
    }

    private ProfileState Read()
    {
        LocalFile.DeletePartials(FilePath);
        if (File.Exists(FilePath))
        {
            try
            {
                return new ProfileState(Repair(Profiles.Decode(File.ReadAllText(FilePath))), null, false);
            }
            catch (Exception e) when (e is FormatException or System.Text.DecoderFallbackException)
            {
                var aside = LocalFile.SetAside(FilePath);
                var recovered = Repair(Recover());
                LocalFile.WriteWhole(FilePath, Profiles.Encode(recovered));
                return new ProfileState(recovered, aside, false);
            }
        }

        // First run with profiles: the history from before (if any) belongs to the default profile. The old file's lock is
        // held throughout, so a save to it that is already running is in the copy, and the old name is retired before the
        // list is written, so no later save can land where nobody reads it. Until the list is written the migration is not
        // done: a failure (or a stop) part-way leaves no list, and the next load copies the old file again.
        return LocalFile.Locked(HistoryStore.MutexName(LegacyHistoryPath), "The practice history is in use by another Piano Coach window. Try again.", () =>
        {
            Directory.CreateDirectory(Dir);
            LocalFile.DeletePartials(LegacyHistoryPath);
            var migrated = File.Exists(LegacyHistoryPath);
            var history = HistoryPath(Profiles.DefaultId);
            if (migrated)
            {
                File.Copy(LegacyHistoryPath, history, overwrite: true);
            }

            File.Delete(HistoryStore.RetiredPath(history));
            IReadOnlyList<Profile> list = [new Profile(Profiles.DefaultId, Profiles.DefaultName, "🙂", Profiles.DefaultGoalMinutes)];
            if (migrated)
            {
                File.WriteAllBytes(HistoryStore.RetiredPath(LegacyHistoryPath), []);
            }

            try
            {
                LocalFile.WriteWhole(FilePath, Profiles.Encode(list));
            }
            catch
            {
                // Not migrated: the old history stays in use (and is copied again next time).
                if (migrated)
                {
                    File.Delete(HistoryStore.RetiredPath(LegacyHistoryPath));
                }

                throw;
            }

            if (migrated)
            {
                try
                {
                    File.Move(LegacyHistoryPath, LegacyHistoryPath + ".migrated", overwrite: true);
                }
                catch (Exception e) when (e is IOException or UnauthorizedAccessException)
                {
                    // The copy is in place and the list names it; the old file is only a backup now.
                }
            }

            return new ProfileState(list, null, migrated);
        });
    }

    /// <summary>
    /// Profiles for the history files that are still here, so an unreadable list does not hide anyone's sessions; this
    /// includes a history moved aside by a delete that was never committed (no <c>.deleted</c> marker), which
    /// <see cref="Repair"/> then puts back.
    /// </summary>
    private IReadOnlyList<Profile> Recover()
    {
        var pending = Directory.EnumerateFiles(Dir, "history-*.json.deleting")
            .Select(f => f[..^".deleting".Length])
            .Where(f => !File.Exists(DeletedPath(f)));
        var ids = Directory.EnumerateFiles(Dir, "history-*.json").Where(f => f.EndsWith(".json", StringComparison.Ordinal)).Concat(pending)
            .Select(f => Path.GetFileNameWithoutExtension(f)["history-".Length..])
            .Distinct(StringComparer.Ordinal)
            .Where(id => Profiles.IsValid(new Profile(id, "x", "🙂", 1)))
            .OrderBy(id => id == Profiles.DefaultId ? 0 : 1).ThenBy(id => File.GetLastWriteTimeUtc(File.Exists(HistoryPath(id)) ? HistoryPath(id) : HistoryPath(id) + ".deleting")).ThenBy(id => id, StringComparer.Ordinal)
            .Take(Profiles.MaxProfiles)
            .ToList();
        if (ids.Count == 0)
        {
            ids.Add(Profiles.DefaultId);
        }

        return [.. ids.Select((id, i) => new Profile(id, id == Profiles.DefaultId ? Profiles.DefaultName : $"Player {i + 1}", "🙂", Profiles.DefaultGoalMinutes))];
    }
}
