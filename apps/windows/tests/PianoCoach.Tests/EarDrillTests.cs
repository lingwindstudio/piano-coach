using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>The Play it back ear drill (docs/ux.md "Play it back").</summary>
public sealed class EarDrillTests : IDisposable
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 9, 18, 0, 0, TimeSpan.Zero);
    private readonly string _dir = Directory.CreateTempSubdirectory("pianocoach-ear-").FullName;

    public void Dispose() => Directory.Delete(_dir, true);

    private static EarPhrase P(string names) => new([.. names.Split(' ').Select(n => DrillNote.Parse(n)!)]);

    /// <summary>Hears the next phrase to its end at <paramref name="atMs"/>.</summary>
    private static EarPhrase Hear(EarDrill d, long atMs = 0)
    {
        var p = d.Next()!;
        d.Listened(atMs);
        return p;
    }

    private static EarAnswer PlayAll(EarDrill d, EarPhrase p, long atMs = 1000)
    {
        EarAnswer a = new EarAnswer.Ignored();
        foreach (var pitch in p.Pitches)
        {
            a = d.Played(pitch, atMs);
        }

        return a;
    }

    private static int WrongKey(EarPhrase p) => p.Pitches[0] == 50 ? 51 : 50;

    [Theory]
    [InlineData(1, 2, "C4", "G4", 1)]
    [InlineData(2, 3, "C4", "G4", 2)]
    [InlineData(3, 3, "C4", "C5", 4)]
    [InlineData(4, 4, "C4", "C5", 7)]
    [InlineData(5, 5, "A3", "E5", 7)]
    public void EveryPhraseOfALevelHasItsSizeRangeAndMovesAndTheLevelReachesThemAll(int level, int size, string low, string high, int maxMove)
    {
        var random = new Random(level);
        var phrases = Enumerable.Range(0, 2000).Select(_ => EarLevels.Phrase(level, random)).ToList();
        var (lo, hi) = (DrillNote.Parse(low)!.Diatonic, DrillNote.Parse(high)!.Diatonic);
        var moves = new HashSet<int>();
        foreach (var p in phrases)
        {
            Assert.True(EarLevels.Fits(p, level), p.Label);
            Assert.Equal(size, p.Notes.Count);
            Assert.All(p.Notes, n => Assert.Equal(0, n.Alter));
            moves.UnionWith(p.Notes.Zip(p.Notes.Skip(1), (a, b) => Math.Abs(b.Diatonic - a.Diatonic)));
        }

        Assert.Equal(Enumerable.Range(level == 1 ? 0 : 1, level == 1 ? 2 : maxMove), moves.Order());
        Assert.Contains(phrases, p => p.Notes.Any(n => n.Diatonic == lo));
        Assert.Contains(phrases, p => p.Notes.Any(n => n.Diatonic == hi));
        Assert.False(EarLevels.Fits(P("C4 D4"), level) && level != 1);
    }

    [Fact]
    public void APhraseOutsideTheLevelDoesNotFitIt()
    {
        Assert.True(EarLevels.Fits(P("E4 E4"), 1));
        Assert.False(EarLevels.Fits(P("E4 G4"), 1)); // a third
        Assert.False(EarLevels.Fits(P("C4 D4 D4"), 2)); // the same note
        Assert.False(EarLevels.Fits(P("C4 E4 A4"), 2)); // A4 out of range
        Assert.False(EarLevels.Fits(P("C4 A4 C5"), 3)); // a sixth
        Assert.True(EarLevels.Fits(P("C4 C5 D4 E4"), 4));
        Assert.True(EarLevels.Fits(P("A3 A4 E5 D5 D4"), 5));
        Assert.False(EarLevels.Fits(P("A3 A4 E5 D5 B3"), 5)); // D5 down to B3 is more than an octave
        Assert.Equal(Clef.Bass, P("A3 B3").Clef);
        Assert.Equal(Clef.Treble, P("A3 C4").Clef);
        Assert.Equal("Starts on E4", $"Starts on {P("E4 F4").First.Name}");
    }

    [Fact]
    public void APhraseIsNeverTheOneBeforeAndAMissedPhraseComesBackOnceWithinTheNextThree()
    {
        for (var seed = 0; seed < 200; seed++)
        {
            var d = new EarDrill(random: new Random(seed), phrases: 40);
            var labels = new List<string>();
            var missedAt = new Dictionary<string, int>();
            while (!d.IsOver)
            {
                var p = Hear(d);
                labels.Add(p.Label);
                var miss = labels.Count % 5 == 1 && !missedAt.ContainsKey(p.Label);
                if (miss)
                {
                    Assert.IsType<EarAnswer.Wrong>(d.Played(WrongKey(p), 10));
                    missedAt[p.Label] = labels.Count;
                }

                Assert.IsType<EarAnswer.Right>(PlayAll(d, p));
            }

            Assert.All(labels.Zip(labels.Skip(1)), pair => Assert.NotEqual(pair.First, pair.Second));
            foreach (var (label, at) in missedAt.Where(m => m.Value + 3 <= labels.Count))
            {
                Assert.Contains(label, labels.Skip(at).Take(EarDrill.ComeBackWithin));
            }
        }
    }

    [Fact]
    public void KeysBeforeThePhraseHasPlayedAreIgnoredAndAWrongKeyIsAMissThatRestartsTheAnswer()
    {
        var d = new EarDrill(startLevel: 2, random: new Random(3));
        var p = d.Next()!;
        Assert.IsType<EarAnswer.Ignored>(d.Played(p.Pitches[0], 10)); // still playing
        Assert.Equal(0, d.Count);
        d.Listened(2000);

        Assert.Equal(new EarAnswer.Progress(1), d.Played(p.Pitches[0], 2100));
        Assert.Equal(new EarAnswer.Wrong(WrongKey(p)), d.Played(WrongKey(p), 2200));
        Assert.Equal(0, d.Count);
        Assert.IsType<EarAnswer.Wrong>(d.Played(p.Pitches[1] == p.Pitches[0] ? WrongKey(p) : p.Pitches[1], 2300)); // must start again from the first
        var right = Assert.IsType<EarAnswer.Right>(PlayAll(d, p, 4500));

        Assert.False(right.FirstTry);
        Assert.Equal(2500, right.ResponseMs); // from the end of the phrase to the last right note
        Assert.Null(d.Phrase);
        Assert.IsType<EarAnswer.Ignored>(d.Played(60, 4600));
    }

    [Fact]
    public void ReplayStartsTheAnswerAgainAndIsCountedButIsNotAMiss()
    {
        var d = new EarDrill(random: new Random(4));
        var p = Hear(d, 1000);
        d.Played(p.Pitches[0], 1100);

        d.Replay();
        Assert.Equal(0, d.Count);
        Assert.False(d.Answering);
        Assert.IsType<EarAnswer.Ignored>(d.Played(p.Pitches[0], 1200)); // replaying
        d.Listened(3000);
        var right = Assert.IsType<EarAnswer.Right>(PlayAll(d, p, 3400));

        Assert.True(right.FirstTry);
        Assert.Equal(400, right.ResponseMs);
        Assert.Equal(1, d.Replays);
    }

    [Fact]
    public void APhraseStoppedByGoingToTheBackgroundIsNotAnsweredAndItsNextReplayIsNotCounted()
    {
        var d = new EarDrill(random: new Random(5));
        var p = d.Next()!;
        d.Interrupted(); // stopped while it played
        Assert.IsType<EarAnswer.Ignored>(d.Played(p.Pitches[0], 100));

        d.Replay();
        Assert.Equal(0, d.Replays);
        d.Listened(1000);
        d.Replay(); // a Replay the player asked for
        Assert.Equal(1, d.Replays);
        d.Listened(2000);
        d.Interrupted(); // heard already: the answer goes on
        Assert.True(d.Answering);
        Assert.True(Assert.IsType<EarAnswer.Right>(PlayAll(d, p)).FirstTry);
        d.Replay(); // no phrase open
        Assert.Equal(1, d.Replays);
    }

    [Fact]
    public void ShowNotesIsOneMissThatStaysShownUntilThePhraseIsPlayedRight()
    {
        var d = new EarDrill(startLevel: 3, random: new Random(6));
        var p = Hear(d);
        d.ShowNotes();
        Assert.True(d.NotesShown);
        d.Played(WrongKey(p), 10); // and a wrong key: still one miss for the phrase
        Assert.True(d.NotesShown);
        Assert.False(Assert.IsType<EarAnswer.Right>(PlayAll(d, p)).FirstTry);

        Hear(d);
        Assert.False(d.NotesShown);
        Assert.Equal(0, d.RightFirstTry);

        // One missed phrase among the last four does not lower the level; a second does.
        Assert.Equal(3, d.Level);
        Assert.Equal(0, Assert.IsType<EarAnswer.Right>(PlayAll(d, d.Phrase!)).LevelChange);
        var q = Hear(d);
        d.ShowNotes();
        Assert.Equal(-1, Assert.IsType<EarAnswer.Right>(PlayAll(d, q)).LevelChange);
        Assert.Equal(2, d.Level);
    }

    [Fact]
    public void ThreeFirstTryPhrasesInARowRaiseTheLevelUpToFiveAndTwoMissesAmongTheLastFourLowerItDownToOne()
    {
        var d = new EarDrill(startLevel: 4, random: new Random(7), phrases: 40);
        var changes = new List<int>();
        for (var i = 0; i < 6; i++)
        {
            changes.Add(Assert.IsType<EarAnswer.Right>(PlayAll(d, Hear(d))).LevelChange);
        }

        Assert.Equal([0, 0, 1, 0, 0, 0], changes); // 5 is the top
        Assert.Equal(5, d.Level);
        Assert.True(EarLevels.Fits(Hear(d), 5));
        d.Played(WrongKey(d.Phrase!), 0);
        PlayAll(d, d.Phrase!);
        PlayAll(d, Hear(d)); // right
        var p = Hear(d);
        d.Played(WrongKey(p), 0);
        Assert.Equal(-1, Assert.IsType<EarAnswer.Right>(PlayAll(d, p)).LevelChange); // missed, right, missed: 2 of the last 4
        Assert.Equal(4, d.Level);

        var low = new EarDrill(startLevel: 1, random: new Random(8));
        for (var i = 0; i < 2; i++)
        {
            var q = Hear(low);
            low.ShowNotes();
            Assert.Equal(0, Assert.IsType<EarAnswer.Right>(PlayAll(low, q)).LevelChange);
        }

        Assert.Equal(1, low.Level);
    }

    [Fact]
    public void ASetIsTenPhrasesAndItsRecordHasTheSummary()
    {
        var d = new EarDrill(startLevel: 2, random: new Random(9));
        for (var i = 0; i < EarDrill.Phrases; i++)
        {
            var p = d.Next()!;
            d.Listened(i * 10_000);
            if (i == 0)
            {
                d.Replay();
                d.Listened(i * 10_000);
            }

            if (i is 1 or 2)
            {
                d.Played(WrongKey(p), i * 10_000);
            }

            PlayAll(d, p, (i * 10_000) + ((i + 1) * 100));
        }

        Assert.True(d.IsOver);
        Assert.Null(d.Next());
        var r = d.Record(T0, "s1");
        Assert.Equal(new EarRecord("s1", T0, 10, 8, 1, 550, 2, d.Level), r);
        Assert.Equal($"8/10 · Level {d.Level}", EarHistory.Brief(r));
        Assert.Equal(new EarRecord("e", T0, 0, 0, 0, null, 1, 1), new EarDrill().Record(T0, "e"));
    }

    private static EarRecord Set(string id, int minutes, int endLevel = 2) => new(id, T0.AddMinutes(minutes), 10, 8, 1, 1400, 1, endLevel);

    [Fact]
    public async Task SetsAreSavedNewestFirstAndANewSetStartsWhereTheNewestEndedAndABadFileIsSetAside()
    {
        var path = Path.Combine(_dir, "ear-a.json");
        using (var store = new EarStore(path))
        {
            Assert.Equal(1, EarHistory.StartLevel((await store.LoadAsync()).Sets));
            await store.AddAsync(Set("first", 1, endLevel: 3));
            await store.AddAsync(Set("second", 2, endLevel: 4));
            Assert.Throws<ArgumentException>(() => { _ = store.AddAsync(Set("bad", 3) with { Replays = -1 }); });
        }

        using (var reopened = new EarStore(path))
        {
            var sets = (await reopened.LoadAsync()).Sets;
            Assert.Equal(["second", "first"], sets.Select(s => s.Id));
            Assert.Equal(4, EarHistory.StartLevel(sets));
        }

        File.WriteAllText(path, File.ReadAllText(path).Replace("\"endLevel\":4", "\"endLevel\":6", StringComparison.Ordinal));
        using var bad = new EarStore(path);
        var state = await bad.LoadAsync();
        Assert.Empty(state.Sets);
        Assert.Equal("ear-a.json.unreadable", state.SetAsideAs);
    }

    [Fact]
    public async Task AFinishedSetCountsForItsOwnStoreBeforeItIsWrittenAndOnceSavedComesBackAsRead()
    {
        using var mine = new EarStore(Path.Combine(_dir, "ear-mine.json"));
        using var other = new EarStore(Path.Combine(_dir, "ear-other.json"));
        var saves = new PendingSaves();
        var save = saves.Add(new PendingEarSave(mine, Set("new", 5, endLevel: 3)));

        Assert.Equal(3, EarHistory.StartLevel(saves.WithUnsaved(mine, [Set("old", 1, endLevel: 1)])));
        Assert.Empty(saves.WithUnsaved(other, []));

        Assert.Equal(SaveOutcome.Saved, await save.TryAsync(TimeSpan.FromSeconds(10)));
        Assert.Equal(["new"], save.State!.Sets.Select(s => s.Id));
        Assert.False(saves.Any);
    }

    [Fact]
    public async Task SetsAreKeptApartFromTheOtherDrillsAndDeletingAProfileDeletesOnlyItsSets()
    {
        using var profiles = new ProfileStore(_dir);
        await profiles.LoadAsync();
        var mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
        var leo = (await profiles.CreateAsync("Leo", "🐼")).Profiles[^1];
        Assert.Equal(3, new[] { profiles.EarPath(mia), profiles.DrillPath(mia), profiles.KeysPath(mia) }.Distinct().Count());
        using var miaSets = new EarStore(profiles.EarPath(mia));
        using var leoSets = new EarStore(profiles.EarPath(leo));
        await miaSets.AddAsync(Set("m1", 1));
        await leoSets.AddAsync(Set("l1", 1));

        await profiles.DeleteAsync(mia.Id);

        Assert.False(File.Exists(profiles.EarPath(mia)));
        await Assert.ThrowsAsync<IOException>(() => miaSets.AddAsync(Set("late", 2)));
        Assert.False(File.Exists(profiles.EarPath(mia)));
        Assert.Equal(["l1"], (await leoSets.LoadAsync()).Sets.Select(s => s.Id));
    }

    [Theory]
    [InlineData("C4 E4 G4 E4", "G")]
    [InlineData("A3 B3", "F")]
    [InlineData("A3 A4 E5 D5 D4", "G")]
    public void RealVerovioEngravesThePhraseOnOneStaffInOrderWithNoTimeSignature(string names, string sign)
    {
        var xml = EarScore.MusicXml(P(names));
        Assert.Contains($"<sign>{sign}</sign>", xml, StringComparison.Ordinal);
        if (!VerovioTests.Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(VerovioTests.Dir!, "data"));
        var page = Assert.Single(ScoreDocument.Render(tk, xml, 1000));
        Assert.Single(page.Systems!);
        Assert.Equal(Enumerable.Range(0, names.Split(' ').Length).Select(EarScore.NoteId), page.Heads!.OrderBy(h => h.X).Select(h => h.Id));
        Assert.DoesNotContain("meterSig", page.Svg, StringComparison.Ordinal);
    }
}
