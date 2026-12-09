using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>W39: the keyboard geography levels and answering their prompts (docs/ux.md "Keyboard geography drill").</summary>
public sealed class KeyDrillTests
{
    private static readonly int[] TwoInThree = [49, 51];
    private static readonly int[] ThreeInFive = [78, 80, 82];
    private static readonly int[] EveryC = [36, 48, 60, 72, 84];
    private static readonly int[] EveryFSharp = [42, 54, 66, 78];

    private static List<string> Labels(int level) => [.. KeyLevels.NewAt(level).Select(p => p.Label)];

    private static void AnswerUntil(NoteDrill d, DrillPrompt wanted)
    {
        var p = d.Next(0)!;
        while (p != wanted)
        {
            foreach (var k in p.Pitches)
            {
                d.Played(k, 0);
            }

            foreach (var k in p.Pitches)
            {
                d.Released(k);
            }

            p = d.Next(0) ?? throw new InvalidOperationException("set over");
        }
    }

    [Fact]
    public void TheLevelsNameKeysWithNoScore()
    {
        Assert.Equal(["C4", "D4", "E4", "F4", "G4", "A4", "B4"], Labels(1));
        Assert.All(KeyLevels.UpTo(KeyLevels.Max), p => Assert.True(p.Clef is null && p.Name is not null));
        Assert.Equal(KeyLevels.Max, KeyLevels.Bank.Max);
        Assert.Equal("Naturals", KeyLevels.Bank.Name(3));

        var groups = KeyLevels.NewAt(2).ToDictionary(p => p.Label, p => p.Pitches);
        Assert.Equal(8, groups.Count);
        Assert.Equal(TwoInThree, groups["Two black keys · octave 3"].Order());
        Assert.Equal(ThreeInFive, groups["Three black keys · octave 5"].Order());
        Assert.All(KeyLevels.NewAt(2), p => Assert.True(p.Together));

        // C2–C6 naturals, without the middle octave already in level 1.
        Assert.Equal(29 - 7, Labels(3).Count);
        Assert.Contains("C2", Labels(3));
        Assert.Contains("C6", Labels(3));
        Assert.DoesNotContain("C4", Labels(3));

        var black = KeyLevels.NewAt(4);
        Assert.Equal(40, black.Count);
        Assert.All(black, p => Assert.True(DrillNote.IsBlack(p.Pitches.Single()) && p.Pitches.Single() is >= 37 and <= 82));
        Assert.Subset(Labels(4).ToHashSet(), new HashSet<string> { "C#3", "Db3", "A#5", "Bb5" });

        var every = KeyLevels.NewAt(5).ToDictionary(p => p.Label);
        Assert.Equal(17, every.Count);
        Assert.Equal(EveryC, every["Every C"].Pitches.Order());
        Assert.Equal(EveryFSharp, every["Every F#"].Pitches.Order());
        Assert.Equal(every["Every A#"].Pitches.Order(), every["Every Bb"].Pitches.Order());
        Assert.All(every.Values, p => Assert.False(p.Together));

        var all = KeyLevels.UpTo(KeyLevels.Max);
        Assert.Equal(all.Count, all.Select(p => p.Id).Distinct().Count());
        Assert.DoesNotContain(all, p => DrillLevels.UpTo(DrillLevels.Max).Any(n => n.Id == p.Id)); // apart from note reading
    }

    [Fact]
    public void PromptsAreShownWithSharpAndFlatSigns()
    {
        var every = KeyLevels.NewAt(5).ToDictionary(p => p.Label);
        Assert.Equal("Every B♭", every["Every Bb"].Display);
        Assert.Equal("Every F♯", every["Every F#"].Display);
        Assert.Equal("Every E", every["Every E"].Display);
        Assert.Equal("Two black keys · octave 2", KeyLevels.NewAt(2)[0].Display);
        Assert.Equal("F♯3", DrillPrompt.Show("F#3"));
        Assert.Equal("D♭3", KeyLevels.NewAt(4).Single(p => p.Label == "Db3").Display);
    }

    [Fact]
    public void ASetDrawsOnlyFromTheKeyLevels()
    {
        var d = new NoteDrill(startLevel: 3, new Random(4), setMs: long.MaxValue, bank: KeyLevels.Bank);
        for (var i = 0; i < 50; i++)
        {
            var allowed = KeyLevels.UpTo(d.Level).Select(p => p.Id).ToHashSet();
            var p = d.Next(0)!;
            Assert.Contains(p.Id, allowed);
            foreach (var k in p.Pitches)
            {
                d.Played(k, 0);
            }

            foreach (var k in p.Pitches)
            {
                d.Released(k);
            }
        }

        // Right every time: it rose to the top.
        Assert.Equal(KeyLevels.Max, d.Level);
        Assert.Equal(KeyLevels.Max, new NoteDrill(startLevel: 9, bank: KeyLevels.Bank).StartLevel);
    }

    [Fact]
    public void EveryKeyOfAnEveryPromptIsFoundInTurnAndAMissCountsOnce()
    {
        var every = KeyLevels.NewAt(5).Single(p => p.Label == "Every F#");
        var d = new NoteDrill(startLevel: 5, new Random(1), setMs: long.MaxValue, bank: KeyLevels.Bank);
        AnswerUntil(d, every);
        d.Drawn(1_000);

        Assert.Equal(0, d.Found);
        Assert.IsType<DrillAnswer.ChordNote>(d.Played(42, 1_100));
        d.Released(42);
        Assert.Equal(1, d.Found); // "1 of 4": a found key stays found
        Assert.IsType<DrillAnswer.Ignored>(d.Played(42, 1_200)); // found already: neither right nor a miss again
        Assert.Equal(new DrillAnswer.Wrong(43), d.Played(43, 1_300));
        Assert.Equal(new DrillAnswer.Wrong(44), d.Played(44, 1_350));
        Assert.IsType<DrillAnswer.ChordNote>(d.Played(78, 1_400));
        d.Released(78);
        Assert.IsType<DrillAnswer.ChordNote>(d.Played(54, 1_500)); // one at a time: nothing needs to stay down
        Assert.Equal(3, d.Found);
        var right = Assert.IsType<DrillAnswer.Right>(d.Played(66, 1_900));
        Assert.Equal(900, right.ResponseMs);
        Assert.False(right.FirstTry);
        Assert.Null(d.Prompt);
        Assert.Equal(new Dictionary<string, int> { ["Every F#"] = 1 }, d.Record(DateTimeOffset.UnixEpoch).Misses);
    }

    [Fact]
    public void ABlackKeyGroupGoesDownTogether()
    {
        var group = KeyLevels.NewAt(2).Single(p => p.Label == "Two black keys · octave 4");
        var d = new NoteDrill(startLevel: 2, new Random(3), setMs: long.MaxValue, bank: KeyLevels.Bank);
        AnswerUntil(d, group);

        Assert.IsType<DrillAnswer.ChordNote>(d.Played(61, 0));
        Assert.Equal(1, d.Found);
        d.Released(61);
        Assert.Equal(0, d.Found); // a group counts the keys held
        Assert.IsType<DrillAnswer.ChordNote>(d.Played(63, 0)); // C#4 is up again: not together yet
        Assert.IsType<DrillAnswer.Right>(d.Played(61, 10));
        Assert.Equal(0, d.Found);
    }

    [Fact]
    public void ASetBriefNamesTheKeyLevel()
    {
        var set = new DrillRecord("a", DateTimeOffset.UnixEpoch, 20, 19, 1_100, 3, 3, new Dictionary<string, int>());
        Assert.Equal("95 % · 1.1 s · Naturals", DrillHistory.Brief(set, KeyLevels.Bank));
        Assert.Equal("95 % · 1.1 s · Ledger lines", DrillHistory.Brief(set));
    }

    [Fact]
    public void AKeyPromptIsNotEngraved() =>
        Assert.Throws<ArgumentException>(() => DrillScore.MusicXml(KeyLevels.NewAt(1)[0]));
}
