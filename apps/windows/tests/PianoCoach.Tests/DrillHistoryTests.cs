using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>Note reading sets saved per profile (docs/ux.md "Note reading drill").</summary>
public sealed class DrillHistoryTests : IDisposable
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 9, 18, 0, 0, TimeSpan.Zero);
    private readonly string _dir = Directory.CreateTempSubdirectory("pianocoach-drill-").FullName;

    public void Dispose() => Directory.Delete(_dir, true);

    private static DrillRecord Set(string id, int minutes, int endLevel = 2, Dictionary<string, int>? misses = null) =>
        new(id, T0.AddMinutes(minutes), 12, 11, 1400, 1, endLevel, misses ?? new() { ["F2"] = 1 });

    [Fact]
    public async Task SetsAreSavedNewestFirstAndANewSetStartsWhereTheNewestEnded()
    {
        var path = Path.Combine(_dir, "drill-a.json");
        using (var store = new DrillStore(path))
        {
            Assert.Equal(1, DrillHistory.StartLevel((await store.LoadAsync()).Sets));
            await store.AddAsync(Set("first", 1, endLevel: 3, misses: new() { ["F2"] = 2, ["C4 E4 G4"] = 1 }));
            await store.AddAsync(Set("second", 2, endLevel: 2));
        }

        using var reopened = new DrillStore(path);
        var sets = (await reopened.LoadAsync()).Sets;
        Assert.Equal(["second", "first"], sets.Select(s => s.Id));
        Assert.Equal(2, DrillHistory.StartLevel(sets));
        Assert.Equal(["F2 · 2", "C4 E4 G4 · 1"], sets[1].MostMissed().Select(m => $"{m.Key} · {m.Value}"));
        Assert.Equal(11.0 / 12, sets[0].Accuracy);
        Assert.DoesNotContain("accuracy", File.ReadAllText(path), StringComparison.Ordinal);
        Assert.Equal("92 % · 1.4 s · Bass", DrillHistory.Brief(sets[0]));
        Assert.Equal("No answers · Treble", DrillHistory.Brief(new("none", T0, 0, 0, null, 1, 1, new Dictionary<string, int>())));
    }

    [Fact]
    public async Task AFinishedSetThatCannotBeWrittenYetWaitsForClosingAndIsSavedOnRetry()
    {
        var path = Path.Combine(_dir, "drill-a.json");
        using (var store = new DrillStore(path))
        {
            await store.AddAsync(Set("old", 1, endLevel: 1));
        }

        using var drills = new DrillStore(path);
        var saves = new PendingSaves();
        var save = saves.Add(new PendingDrillSave(drills, Set("new", 2, endLevel: 2)));
        using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.None)) // another program holds the file
        {
            Assert.Equal(SaveOutcome.Failed, await save.TryAsync(TimeSpan.FromSeconds(10)));
            Assert.Null(save.State);
            Assert.True(saves.Any); // closing asks: retry or close anyway
            IReadOnlyList<DrillRecord> stored = [Set("old", 1, endLevel: 1)]; // as read before
            var counted = saves.WithUnsaved(drills, stored); // Home, 记录 and Again until closing retries it (M0 #289)
            Assert.Equal(["new", "old"], DrillHistory.NewestFirst(counted).Select(s => s.Id));
            Assert.Equal(2, DrillHistory.StartLevel(counted));
            using (var other = new DrillStore(Path.Combine(_dir, "drill-b.json")))
            {
                Assert.Same(stored, saves.WithUnsaved(other, stored)); // not another profile's
            }

            Assert.Same(save, Assert.Single(await saves.TryAllAsync(TimeSpan.FromSeconds(10))));
            Assert.Equal(2, DrillHistory.StartLevel(saves.WithUnsaved(drills, stored)));
        }

        Assert.Empty(await saves.TryAllAsync(TimeSpan.FromSeconds(10))); // Retry
        Assert.False(saves.Any);
        Assert.Equal(["new", "old"], save.State!.Sets.Select(s => s.Id));
        Assert.Equal(2, DrillHistory.StartLevel((await drills.LoadAsync()).Sets));
    }

    [Fact]
    public async Task AnUnreadableFileIsSetAsideNotOverwrittenAndAnInvalidSetIsRefused()
    {
        var path = Path.Combine(_dir, "drill-a.json");
        File.WriteAllText(path, """{"version":1,"sets":[{"id":"x","finishedAt":"2026-12-09T18:00:00+00:00","answered":1,"rightFirstTry":2,"medianMs":5,"startLevel":1,"endLevel":1,"misses":{}}]}""");
        using var store = new DrillStore(path);

        var state = await store.LoadAsync();

        Assert.Empty(state.Sets);
        Assert.Equal("drill-a.json.unreadable", state.SetAsideAs);
        Assert.Throws<ArgumentException>(() => { _ = store.AddAsync(Set("bad", 1) with { EndLevel = DrillLevels.Max + 1 }); });
    }

    // Note reading sets, and finding keys sets (W39) kept apart from them.
    private static string PathOf(ProfileStore profiles, Profile p, bool keys) => keys ? profiles.KeysPath(p) : profiles.DrillPath(p);

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task DeletingAProfileDeletesItsSetsOnlyAndLaterSavesAreRefused(bool keys)
    {
        using var profiles = new ProfileStore(_dir);
        await profiles.LoadAsync();
        var mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
        var leo = (await profiles.CreateAsync("Leo", "🐼")).Profiles[^1];
        Assert.NotEqual(profiles.DrillPath(mia), profiles.KeysPath(mia));
        using var miaSets = new DrillStore(PathOf(profiles, mia, keys));
        using var leoSets = new DrillStore(PathOf(profiles, leo, keys));
        await miaSets.AddAsync(Set("m1", 1));
        await leoSets.AddAsync(Set("l1", 1));

        await profiles.DeleteAsync(mia.Id);

        Assert.False(File.Exists(PathOf(profiles, mia, keys)));
        await Assert.ThrowsAsync<IOException>(() => miaSets.AddAsync(Set("late", 2)));
        Assert.False(File.Exists(PathOf(profiles, mia, keys)));
        Assert.Equal(["l1"], (await leoSets.LoadAsync()).Sets.Select(s => s.Id));
        await leoSets.AddAsync(Set("l2", 2));
    }

    [Fact]
    public async Task ADeleteThatFailsKeepsTheSetsAndTheyCanStillBeSaved()
    {
        using var profiles = new ProfileStore(_dir);
        await profiles.LoadAsync();
        var mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
        using var sets = new DrillStore(profiles.DrillPath(mia));
        await sets.AddAsync(Set("kept", 1));
        using (new FileStream(profiles.FilePath, FileMode.Open, FileAccess.Read, FileShare.Read)) // the list cannot be written
        {
            await Assert.ThrowsAsync<UnauthorizedAccessException>(() => profiles.DeleteAsync(mia.Id));
        }

        Assert.Contains((await profiles.LoadAsync()).Profiles, p => p.Id == mia.Id);
        await sets.AddAsync(Set("after", 2));
        Assert.Equal(["after", "kept"], (await sets.LoadAsync()).Sets.Select(s => s.Id));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ADeleteCutShortAfterTheSetsWereRetiredIsUndoneOnTheNextLoad(bool keys)
    {
        Profile mia;
        string path;
        using (var profiles = new ProfileStore(_dir))
        {
            await profiles.LoadAsync();
            mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
            path = PathOf(profiles, mia, keys);
        }

        File.WriteAllBytes(path + ".retired", []); // the app stopped before the list was written
        using var reopened = new ProfileStore(_dir);
        Assert.Contains((await reopened.LoadAsync()).Profiles, p => p.Id == mia.Id);
        using var sets = new DrillStore(path);
        await sets.AddAsync(Set("after", 1));
    }
}
