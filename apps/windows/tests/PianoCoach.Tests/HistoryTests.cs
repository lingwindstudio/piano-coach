using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>Practice history (R4.4): finished reports only, kept in one local file written atomically.</summary>
public sealed class HistoryTests : IDisposable
{
    private static readonly DateTimeOffset T0 = new(2026, 11, 28, 18, 0, 0, TimeSpan.Zero);
    private readonly string _dir = Directory.CreateTempSubdirectory("pianocoach-history-").FullName;

    public void Dispose()
    {
        foreach (var f in Directory.EnumerateFiles(_dir))
        {
            File.SetAttributes(f, FileAttributes.Normal);
        }

        Directory.Delete(_dir, true);
    }

    private string HistoryPath => Path.Combine(_dir, "history.json");

    private static HistoryEntry Entry(string id, int minutes, string score = "bundled:a.musicxml") =>
        new(id, score, "A", PracticeMode.Wait, "Both", null, 3, null, 3, 3, true, 1, 0, null, 60_000, T0.AddMinutes(minutes));

    [Fact]
    public async Task ASaveWaitsOutAProgramBrieflyReadingTheHistory()
    {
        using var store = new HistoryStore(HistoryPath);
        await store.UpdateAsync(_ => [Entry("first", 1)]);
        var reader = new FileStream(HistoryPath, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        var released = Task.Run(async () =>
        {
            await Task.Delay(300);
            await reader.DisposeAsync();
        });

        await store.UpdateAsync(l => [.. l, Entry("second", 2)]);
        await released;

        Assert.Equal(["first", "second"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id).Order());
        Assert.Equal([HistoryPath], Directory.GetFiles(_dir));
    }

    [Fact]
    public async Task AFailedPendingSaveKeepsTheReportAndARetrySavesItOnce()
    {
        Directory.CreateDirectory(HistoryPath); // every write to the history fails
        using var store = new HistoryStore(HistoryPath);
        var save = new PendingSave(store, Entry("stopped", 1));

        Assert.Equal(SaveOutcome.Failed, await save.TryAsync(TimeSpan.FromSeconds(10)));
        Assert.False(save.Saved);
        Assert.NotNull(save.Error);

        Directory.Delete(HistoryPath);
        Assert.Equal(SaveOutcome.Saved, await save.TryAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(SaveOutcome.Saved, await save.TryAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(["stopped"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task APendingSaveThatWaitsTooLongTimesOutAndARetryFinishesTheSameWrite()
    {
        using var other = new HistoryStore(HistoryPath);
        using var store = new HistoryStore(HistoryPath);
        using var inside = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var holder = other.UpdateAsync(l =>
        {
            inside.Set();
            release.Wait(TimeSpan.FromSeconds(10)); // another window holds the file
            return l;
        });
        Assert.True(inside.Wait(TimeSpan.FromSeconds(10)));
        var save = new PendingSave(store, Entry("stopped", 1));

        Assert.Equal(SaveOutcome.TimedOut, await save.TryAsync(TimeSpan.FromMilliseconds(200)));
        Assert.False(save.Saved);

        release.Set();
        await holder;
        Assert.Equal(SaveOutcome.Saved, await save.TryAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(["stopped"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task ASaveLeftBehindByARestartOrSwitchIsStillTrackedWhenTheWindowCloses()
    {
        // M0's #66 case: one completed pass, the history is held by another window, the player restarts (or switches
        // profile) and closes; the new practice has nothing to save, but the earlier one must not be lost silently.
        using var other = new HistoryStore(HistoryPath);
        using var store = new HistoryStore(HistoryPath);
        using var inside = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var holder = other.UpdateAsync(l =>
        {
            inside.Set();
            release.Wait(TimeSpan.FromSeconds(10));
            return l;
        });
        Assert.True(inside.Wait(TimeSpan.FromSeconds(10)));
        var saves = new PendingSaves();
        var left = saves.Add(new PendingSave(store, Entry("left", 1)));
        var leaving = left.TryAsync(Timeout.InfiniteTimeSpan); // started on restart, not awaited by anyone

        Assert.True(saves.Any);
        var unsaved = await saves.TryAllAsync(TimeSpan.FromMilliseconds(200)); // closing
        Assert.Same(left, Assert.Single(unsaved));
        Assert.NotNull(left.Error);

        release.Set();
        await holder;
        Assert.Empty(await saves.TryAllAsync(TimeSpan.FromSeconds(10))); // Retry
        Assert.Equal(SaveOutcome.Saved, await leaving);
        Assert.False(saves.Any);
        Assert.Equal(["left"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task ClosingTriesEveryPendingSaveAndReportsOnlyTheOnesNotSaved()
    {
        var blocked = Path.Combine(Path.GetDirectoryName(HistoryPath)!, "history-other.json");
        Directory.CreateDirectory(blocked); // a folder where the other profile's file should be
        using var mine = new HistoryStore(HistoryPath);
        using var theirs = new HistoryStore(blocked);
        var saves = new PendingSaves();
        saves.Add(new PendingSave(mine, Entry("mine", 1)));
        var failing = saves.Add(new PendingSave(theirs, Entry("theirs", 1)));

        Assert.Same(failing, Assert.Single(await saves.TryAllAsync(TimeSpan.FromSeconds(10))));
        Assert.Equal(["mine"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));

        Directory.Delete(blocked);
        Assert.Empty(await saves.TryAllAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(["theirs"], PracticeHistory.Decode(File.ReadAllText(blocked)).Select(e => e.Id));
    }

    [Fact]
    public void AStoppedWaitSessionIsSavedOnlyAfterACompletedPass()
    {
        var session = new PracticeSession([new PracticeEvent(1, 1, [60]), new PracticeEvent(1, 2, [62])], new Section(1, 1), 3);
        session.Play(60, 0);
        Assert.Null(PracticeHistory.FromWait("x", "s", "S", "Both", null, 3, session.Report(100), T0, stopped: true));

        session.Play(61, 200);
        session.Play(62, 300);
        session.Play(60, 400); // the second pass is under way when the player stops
        Assert.Null(PracticeHistory.FromWait("x", "s", "S", "Both", null, 3, session.Report(500), T0));
        var entry = PracticeHistory.FromWait("x", "s", "S", "Both", null, 3, session.Report(500), T0, stopped: true);

        Assert.NotNull(entry);
        Assert.Equal((1, 0, false, 1), (entry.Passes, entry.CleanPasses, entry.GoalReached, entry.WrongNotes));
        Assert.Equal((2, 3, 2), (entry.TotalEvents, entry.CompletedEvents, entry.FirstTryEvents));
        Assert.True(PracticeHistory.IsValid(entry));
        Assert.Equal(Stars.For(PracticeMode.Wait, 2, 3, 2, 1, false), Stars.For(entry));
    }

    [Fact]
    public async Task ASectionFromThePickupMeasureIsSavedAndLoaded()
    {
        var session = new PracticeSession([new PracticeEvent(0, 1, [60]), new PracticeEvent(2, 1, [62])], new Section(0, 2), 1);
        session.Play(60, 0);
        session.Play(62, 100);
        var entry = PracticeHistory.FromWait("x", "s", "S", "Both", new Section(0, 2), 1, session.Report(200), T0);

        Assert.NotNull(entry);
        Assert.True(PracticeHistory.IsValid(entry));
        using (var store = new HistoryStore(HistoryPath))
        {
            Assert.Equal(SaveOutcome.Saved, await new PendingSave(store, entry).TryAsync(TimeSpan.FromSeconds(10)));
        }

        Assert.Equal(new Section(0, 2), PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Single().Section);
    }

    [Fact]
    public void OnlyAFinishedWaitSessionMakesAnEntry()
    {
        var session = new PracticeSession([new PracticeEvent(1, 1, [60])], new Section(1, 1), 1);
        Assert.Null(PracticeHistory.FromWait("x", "s", "S", "Right", new Section(1, 1), 1, session.Report(0), T0));

        session.Play(61, 0);
        session.Play(60, 100);
        Assert.Equal(GradeResult.GoalReached, session.Play(60, 300));
        var entry = PracticeHistory.FromWait("x", "s", "S", "Right", new Section(1, 1), 1, session.Report(400), T0);

        Assert.NotNull(entry);
        Assert.Equal((PracticeMode.Wait, 2, 1, true, 1, 1, (int?)null), (entry.Mode, entry.Passes, entry.CleanPasses, entry.GoalReached, entry.WrongNotes, entry.Goal, entry.TempoPercent));
        Assert.Equal(0.5, entry.Accuracy, 6);
        Assert.Equal(300, entry.DurationMs);
        Assert.Equal(new Section(1, 1), entry.Section);
    }

    [Fact]
    public void OnlyAFinishedTempoRunMakesAnEntryWithItsTiming()
    {
        var tempo = new TempoSession([new PracticeEvent(1, 1, [60], 0), new PracticeEvent(1, 2, [62], 1)], null, 120, 100, 0);
        tempo.Start(0);
        Assert.Null(PracticeHistory.FromTempo("t", "s", "S", "Both", null, 100, tempo.Report(0), T0));

        tempo.Play(60, 0);
        tempo.Play(65, 400);
        tempo.Play(62, 650);
        var entry = PracticeHistory.FromTempo("t", "s", "S", "Both", null, 100, tempo.Report(650), T0);

        Assert.NotNull(entry);
        Assert.Equal((PracticeMode.Tempo, 1, 0, 1, 100, (int?)null), (entry.Mode, entry.Passes, entry.CleanPasses, entry.WrongNotes, entry.TempoPercent, entry.Goal));
        Assert.Equal(new TimingCounts(1, 0, 1, 0), entry.Timing);
    }

    [Fact]
    public void AddKeepsTheNewestThousandNewestFirstAndRemoveDeletesOneOrAScore()
    {
        IReadOnlyList<HistoryEntry> list = [];
        for (var i = 0; i < PracticeHistory.MaxEntries + 5; i++)
        {
            list = PracticeHistory.Add(list, Entry($"e{i}", i, i % 2 == 0 ? "bundled:a.musicxml" : "imported:b.musicxml"));
        }

        Assert.Equal(PracticeHistory.MaxEntries, list.Count);
        Assert.Equal("e1004", list[0].Id);
        Assert.Equal("e5", list[^1].Id);
        Assert.Equal(PracticeHistory.MaxEntries - 1, PracticeHistory.Remove(list, "e500").Count);
        Assert.All(PracticeHistory.RemoveScore(list, "imported:b.musicxml"), e => Assert.Equal("bundled:a.musicxml", e.ScoreId));
        Assert.Single(PracticeHistory.Add([Entry("same", 1)], Entry("same", 2)));
    }

    [Fact]
    public void EncodeDecodeRoundTripsBothModes()
    {
        var tempo = new HistoryEntry("t", "imported:x.musicxml", "Für Elise", PracticeMode.Tempo, "Left", new Section(2, 5), null, 80, 1, 0, false,
            0.75, 2, new TimingCounts(5, 1, 1, 1), 12_345, T0.AddHours(1));
        var back = PracticeHistory.Decode(PracticeHistory.Encode([Entry("w", 0), tempo]));
        Assert.Equal([tempo, Entry("w", 0)], back);
    }

    [Fact]
    public void MistakesPerMeasureRoundTripAndOldEntriesStayValid()
    {
        var w = Entry("w", 0) with { MeasureMistakes = [new(2, 1), new(7, 3)] };
        var back = Assert.Single(PracticeHistory.Decode(PracticeHistory.Encode([w])));
        Assert.Equal(w.MeasureMistakes, back.MeasureMistakes);
        Assert.Contains("\"measureMistakes\":[{\"measure\":2,\"count\":1}", PracticeHistory.Encode([w]), StringComparison.Ordinal);
        Assert.Null(Assert.Single(PracticeHistory.Decode(PracticeHistory.Encode([Entry("old", 0)]))).MeasureMistakes);
    }

    [Theory]
    [InlineData("not json")]
    [InlineData("{\"version\":2,\"entries\":[]}")]
    [InlineData("{\"version\":1}")]
    [InlineData("{\"version\":1,\"entries\":[{\"id\":\"x\"}]}")]
    [InlineData("{\"version\":1,\"entries\":[null]}")]
    public void DecodeRejectsWhatIsNotAHistoryFile(string text) =>
        Assert.Throws<FormatException>(() => PracticeHistory.Decode(text));

    public static TheoryData<string> UnsafeEntries => new()
    {
        "durationMs too long", "negative duration", "accuracy above 1", "unknown hands", "empty title",
        "more clean passes than passes", "negative wrong notes", "section occurrence 0", "wait without goal",
        "tempo without timing", "tempo percent out of range", "finished at year 1", "mistake count 0", "mistake measure twice", "mistake measures out of order",
    };

    private static HistoryEntry Unsafe(string what)
    {
        var w = Entry("x", 0);
        var tempo = new HistoryEntry("t", "s", "S", PracticeMode.Tempo, "Both", null, null, 100, 1, 1, false, 1, 0, new TimingCounts(1, 0, 0, 0), 1000, T0);
        return what switch
        {
            "durationMs too long" => w with { DurationMs = long.MaxValue },
            "negative duration" => w with { DurationMs = -1 },
            "accuracy above 1" => w with { Accuracy = 1.5 },
            "unknown hands" => w with { Hands = "Feet" },
            "empty title" => w with { ScoreTitle = " " },
            "more clean passes than passes" => w with { CleanPasses = 4 },
            "negative wrong notes" => w with { WrongNotes = -1 },
            "section occurrence 0" => w with { Section = new Section(5, 2, 0) },
            "wait without goal" => w with { Goal = null },
            "tempo without timing" => tempo with { Timing = null },
            "tempo percent out of range" => tempo with { TempoPercent = 500 },
            "mistake count 0" => w with { MeasureMistakes = [new(3, 0)] },
            "mistake measure twice" => w with { MeasureMistakes = [new(3, 1), new(3, 2)] },
            "mistake measures out of order" => w with { MeasureMistakes = [new(5, 1), new(3, 2)] },
            _ => w with { FinishedAt = DateTimeOffset.MinValue },
        };
    }

    [Theory]
    [MemberData(nameof(UnsafeEntries))]
    public void DecodeRejectsAValueTheAppNeverWritesOrCannotShow(string what) =>
        Assert.Throws<FormatException>(() => PracticeHistory.Decode(PracticeHistory.Encode([Entry("ok", 1), Unsafe(what)])));

    [Fact]
    public async Task AnUnsafeValueSetsTheFileAsideLikeAnyUnreadableFile()
    {
        var text = PracticeHistory.Encode([Entry("x", 0) with { DurationMs = long.MaxValue }]);
        File.WriteAllText(HistoryPath, text);
        using var store = new HistoryStore(HistoryPath);
        var state = await store.LoadAsync();
        Assert.Empty(state.Entries);
        Assert.Equal("history.json.unreadable", state.SetAsideAs);
        Assert.Equal(text, File.ReadAllText(HistoryPath + ".unreadable"));
    }

    [Fact]
    public async Task ASessionTooLongToSaveIsRefusedAndTheHistoryStaysReadable()
    {
        var tooLong = (long)PracticeHistory.MaxDuration.TotalMilliseconds + 1;
        var session = new PracticeSession([new PracticeEvent(1, 1, [60]), new PracticeEvent(1, 2, [62])], new Section(1, 1), 1);
        session.Play(60, 0);
        session.Play(62, tooLong);
        var entry = PracticeHistory.FromWait("long", "bundled:a.musicxml", "A", "Right", null, 1, session.Report(tooLong), T0)!;
        using var store = new HistoryStore(HistoryPath);
        await store.UpdateAsync(l => PracticeHistory.Add(l, Entry("earlier", 1)));

        await Assert.ThrowsAsync<IOException>(() => store.UpdateAsync(l => PracticeHistory.Add(l, entry)));

        var loaded = await store.LoadAsync();
        Assert.Null(loaded.SetAsideAs);
        Assert.Equal(["earlier"], loaded.Entries.Select(e => e.Id));
        Assert.Empty(Directory.GetFiles(_dir, "*.partial"));
    }

    [Fact]
    public async Task AnotherOwnerCannotResurrectADeletedSession()
    {
        File.WriteAllText(HistoryPath, PracticeHistory.Encode([Entry("deleted", 1)]));
        using var first = new HistoryStore(HistoryPath);
        using var second = new HistoryStore(HistoryPath);
        await first.LoadAsync();
        await second.LoadAsync();
        await first.UpdateAsync(l => PracticeHistory.Remove(l, "deleted"));
        var after = await second.UpdateAsync(l => PracticeHistory.Add(l, Entry("new", 2)));
        Assert.Equal(["new"], after.Entries.Select(e => e.Id));
        Assert.Equal(["new"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task TwoOwnersKeepEachOthersSavedSessions()
    {
        using var first = new HistoryStore(HistoryPath);
        using var second = new HistoryStore(HistoryPath);
        await first.LoadAsync();
        await second.LoadAsync();
        await first.UpdateAsync(l => PracticeHistory.Add(l, Entry("first", 1)));
        await second.UpdateAsync(l => PracticeHistory.Add(l, Entry("second", 2)));
        await Task.WhenAll(Enumerable.Range(0, 20).Select(i => (i % 2 == 0 ? first : second).UpdateAsync(l => PracticeHistory.Add(l, Entry($"e{i}", 10 + i)))));
        Assert.Equal(22, PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Count);
    }

    [Fact]
    public async Task AnOwnerWaitsWhileAnotherHoldsTheFileAndItsPartialIsNotRemoved()
    {
        using var first = new HistoryStore(HistoryPath);
        using var second = new HistoryStore(HistoryPath);
        await first.UpdateAsync(l => PracticeHistory.Add(l, Entry("a", 1)));
        using var inside = new ManualResetEventSlim();
        using var release = new ManualResetEventSlim();
        var slow = first.UpdateAsync(l =>
        {
            File.WriteAllText(HistoryPath + ".other.partial", "another owner's write in progress");
            inside.Set();
            release.Wait(TimeSpan.FromSeconds(10));
            File.Delete(HistoryPath + ".other.partial");
            return PracticeHistory.Add(l, Entry("b", 2));
        });
        Assert.True(inside.Wait(TimeSpan.FromSeconds(10)));
        var waiting = second.UpdateAsync(l => PracticeHistory.Add(l, Entry("c", 3)));
        await Task.Delay(300);
        Assert.False(waiting.IsCompleted);
        Assert.True(File.Exists(HistoryPath + ".other.partial"));
        release.Set();
        await slow;
        Assert.Equal(["c", "b", "a"], (await waiting).Entries.Select(e => e.Id));
    }

    [Fact]
    public async Task SavedHistoryIsReadBackAndNoPartialFileIsLeft()
    {
        using (var store = new HistoryStore(HistoryPath))
        {
            await store.UpdateAsync(l => PracticeHistory.Add(l, Entry("a", 1)));
            await store.UpdateAsync(l => PracticeHistory.Add(l, Entry("b", 2)));
        }

        using var again = new HistoryStore(HistoryPath);
        var state = await again.LoadAsync();
        Assert.Equal(["b", "a"], state.Entries.Select(e => e.Id));
        Assert.Null(state.SetAsideAs);
        Assert.Equal(["history.json"], Directory.EnumerateFiles(_dir).Select(Path.GetFileName));
    }

    [Fact]
    public async Task ADeleteBeforeTheFirstLoadAppliesToTheSavedHistory()
    {
        File.WriteAllText(HistoryPath, PracticeHistory.Encode([Entry("a", 1), Entry("b", 2)]));
        using var store = new HistoryStore(HistoryPath);
        var load = store.LoadAsync();
        var delete = store.UpdateAsync(l => PracticeHistory.Remove(l, "a"));
        await Task.WhenAll(load, delete);

        Assert.Equal(["b"], (await delete).Entries.Select(e => e.Id));
        Assert.Equal(["b"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task ConcurrentAddsAreAllKept()
    {
        using var store = new HistoryStore(HistoryPath);
        await Task.WhenAll(Enumerable.Range(0, 40).Select(i => store.UpdateAsync(l => PracticeHistory.Add(l, Entry($"e{i}", i)))));
        Assert.Equal(40, PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Count);
    }

    [Fact]
    public async Task AnUnreadableFileIsSetAsideUnderItsOwnNameNotOverwritten()
    {
        File.WriteAllText(HistoryPath + ".unreadable", "older copy");
        File.WriteAllText(HistoryPath, "{ broken");
        using (var store = new HistoryStore(HistoryPath))
        {
            var state = await store.LoadAsync();
            Assert.Empty(state.Entries);
            Assert.Equal("history.json.unreadable-1", state.SetAsideAs);
            await store.UpdateAsync(l => PracticeHistory.Add(l, Entry("new", 1)));
        }

        Assert.Equal("older copy", File.ReadAllText(HistoryPath + ".unreadable"));
        Assert.Equal("{ broken", File.ReadAllText(HistoryPath + ".unreadable-1"));
        Assert.Equal(["new"], PracticeHistory.Decode(File.ReadAllText(HistoryPath)).Select(e => e.Id));
    }

    [Fact]
    public async Task AFailedSaveKeepsTheOldFileAndEntriesAndLeavesNoPartialFile()
    {
        var before = PracticeHistory.Encode([Entry("a", 1)]);
        File.WriteAllText(HistoryPath, before);
        File.WriteAllText(HistoryPath + ".0123.partial", "cut short");
        using var store = new HistoryStore(HistoryPath);
        Assert.Single((await store.LoadAsync()).Entries);
        Assert.False(File.Exists(HistoryPath + ".0123.partial"));

        File.SetAttributes(HistoryPath, FileAttributes.ReadOnly); // the move over it fails
        await Assert.ThrowsAnyAsync<UnauthorizedAccessException>(() => store.UpdateAsync(l => PracticeHistory.Add(l, Entry("b", 2))));

        Assert.Equal(before, File.ReadAllText(HistoryPath));
        Assert.Equal(["history.json"], Directory.EnumerateFiles(_dir).Select(Path.GetFileName));
        File.SetAttributes(HistoryPath, FileAttributes.Normal);
        Assert.Equal(["a"], (await store.LoadAsync()).Entries.Select(e => e.Id));
    }

    [Fact]
    public async Task ASectionRunningOnThroughARepeatIsSaved()
    {
        PracticeEvent[] events = [new(1, 1, [60], 0), new(2, 1, [62], 1), new(3, 1, [64], 2), new(2, 1, [62], 3, 2), new(3, 1, [64], 4, 2)];
        var section = new Section(3, 2);
        var session = new PracticeSession(events, section, 1);
        Assert.Equal([events[2], events[3]], session.Events);
        session.Play(64, 100);
        Assert.Equal(GradeResult.GoalReached, session.Play(62, 600));
        var entry = PracticeHistory.FromWait("w", "s", "S", "Both", section, 1, session.Report(600), T0);

        using var store = new HistoryStore(HistoryPath);
        await store.UpdateAsync(list => PracticeHistory.Add(list, entry!));
        Assert.Equal(section, Assert.Single((await store.LoadAsync()).Entries).Section);
    }

    [Theory]
    [InlineData(2, -1, 1)]
    [InlineData(-1, 2, 1)]
    [InlineData(2, 2, 0)]
    [InlineData(2, 2, -1)]
    public void ANegativeSectionMeasureOrNonpositiveOccurrenceIsRejected(int from, int to, int occurrence)
    {
        var entry = Entry("bad", 1) with { Section = new Section(from, to, occurrence) };
        Assert.Throws<FormatException>(() => PracticeHistory.Decode(PracticeHistory.Encode([entry])));
    }

    private static TempoReport Pass(int wrong, int missed, params MeasureErrors[] errors) =>
        new(4, 4 - missed, 4 - missed - wrong, 1, wrong, 1000, true, [], new TempoTiming(4 - missed, 0, 0, missed, 0, 0), [], errors);

    [Fact]
    public void ALadderSessionIsOneEntrySummedOverItsPassesAndRoundTrips()
    {
        var ladder = new TempoLadder(75);
        TempoReport[] passes = [Pass(0, 0), Pass(0, 0), Pass(1, 0, new MeasureErrors(2, 1)), Pass(0, 1, new MeasureErrors(2, 2), new MeasureErrors(3, 1))];
        foreach (var p in passes)
        {
            ladder.Record(TempoLadder.IsClean(p));
        }

        var entry = PracticeHistory.FromLadder("l", "s", "S", "Both", null, ladder, passes, T0);

        Assert.NotNull(entry);
        Assert.Equal((PracticeMode.Tempo, 75, 4, 2, 1), (entry.Mode, entry.TempoPercent, entry.Passes, entry.CleanPasses, entry.WrongNotes));
        Assert.Equal((16, 15, 14), (entry.TotalEvents, entry.CompletedEvents, entry.FirstTryEvents));
        Assert.Equal(new TimingCounts(15, 0, 0, 1), entry.Timing);
        Assert.Equal([new MeasureMistakes(2, 3), new MeasureMistakes(3, 1)], entry.MeasureMistakes);
        Assert.Equal((45, false, 1), (entry.Ladder!.Reached, entry.Ladder.Complete, entry.Ladder.EndStep));
        var back = PracticeHistory.Decode(PracticeHistory.Encode([entry])).Single();
        Assert.Equal(entry.Ladder.Steps, back.Ladder!.Steps);
        Assert.Equal((45, 1), (back.Ladder.Reached, back.Ladder.EndStep));
        Assert.Null(PracticeHistory.FromLadder("l", "s", "S", "Both", null, new TempoLadder(75), [], T0));
    }

    [Theory]
    [InlineData("target")]
    [InlineData("percent")]
    [InlineData("passes")]
    [InlineData("reached")]
    [InlineData("complete")]
    [InlineData("endStep")]
    public void ADamagedLadderIsRejected(string what)
    {
        var good = new LadderRecord(75, [new LadderStep(1, 45, 2, 2), new LadderStep(2, 53, 1, 0)], 45, false, 2);
        var ladder = what switch
        {
            "target" => good with { Target = 80 },
            "percent" => good with { Steps = [new LadderStep(1, 46, 2, 2), new LadderStep(2, 53, 1, 0)] },
            "passes" => good with { Steps = [new LadderStep(1, 45, 2, 2)] },
            "reached" => good with { Reached = 50 },
            "complete" => good with { Complete = true },
            _ => good with { EndStep = 6 },
        };
        var entry = Entry("l", 1) with
        {
            Mode = PracticeMode.Tempo,
            Goal = null,
            GoalReached = false,
            TempoPercent = 75,
            Passes = 3,
            CleanPasses = 2,
            Timing = new TimingCounts(1, 0, 0, 0),
        };
        Assert.True(PracticeHistory.IsValid(entry with { Ladder = good }));
        Assert.False(PracticeHistory.IsValid(entry with { Ladder = ladder }));
    }

    [Fact]
    public void AChunkedSessionSavesTheStepsItReachedAndRoundTrips()
    {
        var events = Enumerable.Range(1, 4).Select(m => new PracticeEvent(m, 1, [60 + m], m * 4)).ToArray();
        var session = new PracticeSession(events, goal: 3, chunked: true);
        long t = 0;
        foreach (var e in events.Take(2).Concat(events.Take(2)).Append(events[2]))
        {
            session.Play(e.Pitches[0], t++);
        }

        var entry = PracticeHistory.FromWait("c", "s", "S", "Both", null, 3, session.Report(t), T0, stopped: true, chunks: session.ChunksRecord());

        Assert.NotNull(entry);
        Assert.Equal([new ChunkStepRecord(1, 1, 2, 2, 2), new ChunkStepRecord(2, 3, 4, 0, 0)], entry.Chunks!.Steps);
        Assert.False(entry.Chunks.Completed);
        var back = PracticeHistory.Decode(PracticeHistory.Encode([entry])).Single();
        Assert.Equal(entry.Chunks.Steps, back.Chunks!.Steps);
    }

    [Theory]
    [InlineData("mode")]
    [InlineData("order")]
    [InlineData("passes")]
    [InlineData("clean")]
    [InlineData("empty")]
    [InlineData("completed")]
    public void DamagedChunksAreRejected(string what)
    {
        var good = new ChunksRecord([new ChunkStepRecord(1, 1, 2, 2, 2), new ChunkStepRecord(2, 3, 4, 1, 0), new ChunkStepRecord(3, 1, 4, 0, 0)], false);
        var entry = Entry("c", 1) with { Passes = 3, CleanPasses = 2, GoalReached = false };
        var chunks = what switch
        {
            "order" => good with { Steps = [good.Steps[1], good.Steps[0], good.Steps[2]] },
            "passes" => good with { Steps = [good.Steps[0], good.Steps[1] with { Passes = 0 }, good.Steps[2] with { Passes = 1 }] },
            "clean" => good with { Steps = [good.Steps[0], good.Steps[1] with { CleanPasses = 2 }, good.Steps[2]] },
            "empty" => good with { Steps = [] },
            "completed" => good with { Completed = true },
            _ => good,
        };
        if (what == "mode")
        {
            entry = entry with { Mode = PracticeMode.Tempo, Goal = null, TempoPercent = 100, Timing = new TimingCounts(1, 0, 0, 0) };
        }
        else
        {
            Assert.True(PracticeHistory.IsValid(entry with { Chunks = good }));
        }

        Assert.False(PracticeHistory.IsValid(entry with { Chunks = chunks }));
    }

    [Fact]
    public void AHandsInTurnSessionSavesTheStagesItReachedAndRoundTrips()
    {
        PracticeEvent[] right = [new(1, 1, [72], 0), new(1, 2, [74], 1)];
        PracticeEvent[] left = [new(1, 1, [48], 0)];
        PracticeEvent[] both = [new(1, 1, [48, 72], 0), new(1, 2, [74], 1)];
        var session = PracticeSession.InTurn(both, right, left, goal: 1);
        long t = 0;
        foreach (var p in new[] { 72, 74, 48 })
        {
            session.Play(p, t++);
        }

        var entry = PracticeHistory.FromWait("h", "s", "S", "Both", null, 1, session.Report(t), T0, stopped: true, handsInTurn: session.HandsRecord());

        Assert.NotNull(entry);
        Assert.Equal(
            [new HandStageRecord(1, "right", 1, 1), new HandStageRecord(2, "left", 1, 1), new HandStageRecord(3, "both", 0, 0)],
            entry.HandsInTurn!.Stages);
        Assert.Equal(2, entry.TotalEvents);
        var back = PracticeHistory.Decode(PracticeHistory.Encode([entry])).Single();
        Assert.Equal(entry.HandsInTurn.Stages, back.HandsInTurn!.Stages);
        Assert.Contains("\"handsInTurn\"", PracticeHistory.Encode([entry]), StringComparison.Ordinal);
    }

    [Theory]
    [InlineData("hands")]
    [InlineData("stageHands")]
    [InlineData("order")]
    [InlineData("passes")]
    [InlineData("completed")]
    [InlineData("chunks")]
    [InlineData("empty")]
    public void DamagedHandsInTurnIsRejected(string what)
    {
        var good = new HandsInTurnRecord([new HandStageRecord(1, "right", 2, 2), new HandStageRecord(2, "left", 1, 0)], false);
        var entry = Entry("h", 1) with { Passes = 3, CleanPasses = 2, GoalReached = false };
        Assert.True(PracticeHistory.IsValid(entry with { HandsInTurn = good }));
        Assert.True(PracticeHistory.IsValid(entry with { Passes = 2, HandsInTurn = new([new HandStageRecord(1, "both", 2, 2)], false) }));
        var bad = what switch
        {
            "hands" => entry with { Hands = "Right", HandsInTurn = good },
            "stageHands" => entry with { HandsInTurn = good with { Stages = [good.Stages[0] with { Hands = "left" }, good.Stages[1]] } },
            "order" => entry with { HandsInTurn = good with { Stages = [good.Stages[1], good.Stages[0]] } },
            "passes" => entry with { Passes = 4, HandsInTurn = good },
            "completed" => entry with { HandsInTurn = good with { Completed = true } },
            "chunks" => entry with { HandsInTurn = good, Chunks = new ChunksRecord([new ChunkStepRecord(1, 1, 2, 3, 2)], false) },
            _ => entry with { HandsInTurn = good with { Stages = [] } },
        };
        Assert.False(PracticeHistory.IsValid(bad));
    }
}
