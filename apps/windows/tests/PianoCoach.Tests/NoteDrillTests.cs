using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>The note reading drill (docs/ux.md "Note reading drill"): levels, prompt choice, adapting, answering and the summary.</summary>
public sealed class NoteDrillTests
{
    private const int A0 = 21; // never in a prompt

    private static List<string> Names(IEnumerable<DrillPrompt> prompts) => [.. prompts.Select(p => p.Label)];

    private static void PlayRight(NoteDrill d, DrillPrompt p, long t)
    {
        foreach (var pitch in p.Pitches)
        {
            d.Played(pitch, t);
        }

        foreach (var pitch in p.Pitches)
        {
            d.Released(pitch);
        }
    }

    [Fact]
    public void EachLevelAddsItsNotesOnItsClef()
    {
        Assert.Equal(["C4", "D4", "E4", "F4", "G4", "A4", "B4", "C5", "D5", "E5", "F5", "G5"], Names(DrillLevels.NewAt(1)));
        Assert.All(DrillLevels.NewAt(1), p => Assert.Equal(Clef.Treble, p.Clef));
        Assert.Equal(["F2", "G2", "A2", "B2", "C3", "D3", "E3", "F3", "G3", "A3", "B3", "C4"], Names(DrillLevels.NewAt(2)));
        Assert.All(DrillLevels.NewAt(2), p => Assert.Equal(Clef.Bass, p.Clef));
        Assert.Contains(DrillLevels.UpTo(2), p => p.Id == "treble:C4");
        Assert.Contains(DrillLevels.UpTo(2), p => p.Id == "bass:C4");
        Assert.Equal(["A5", "B5", "C6", "C2", "D2", "E2"], Names(DrillLevels.NewAt(3)));

        var accidentals = DrillLevels.NewAt(4);
        Assert.All(accidentals, p => Assert.True(DrillNote.IsBlack(p.Notes[0].Midi) && p.Notes[0].Alter != 0));
        Assert.Contains(accidentals, p => p.Label == "F#4");
        Assert.Contains(accidentals, p => p.Label == "Gb4");
        Assert.DoesNotContain(accidentals, p => p.Label is "E#4" or "Cb5" or "B#3" or "Fb2");
        Assert.Equal(accidentals.Count, accidentals.Select(p => p.Id).Distinct().Count());

        var chords = DrillLevels.NewAt(5);
        Assert.NotEmpty(chords);
        Assert.All(chords, p =>
        {
            Assert.InRange(p.Notes.Count, 2, 3);
            Assert.All(p.Notes, n => Assert.Equal(0, n.Alter));
            Assert.InRange(p.Pitches.Max() - p.Pitches.Min(), 1, 12);
            Assert.All(p.Notes, n => Assert.Contains(DrillLevels.UpTo(3), s => s.Clef == p.Clef && s.Label == n.Name));
        });
        Assert.Contains(chords, p => p.Id == "treble:C4 E4 G4");
        Assert.Contains(chords, p => p.Id == "bass:C3 C4");
        Assert.Equal(DrillLevels.UpTo(4).Count + chords.Count, DrillLevels.UpTo(5).Count);
    }

    [Fact]
    public void APromptIsNeverTheOneBeforeAndHalfComeFromTheNewNotes()
    {
        var d = new NoteDrill(startLevel: 2, new Random(7), setMs: long.MaxValue);
        var bass = DrillLevels.NewAt(2).Select(p => p.Id).ToHashSet();
        string? previous = null;
        var fresh = 0;
        const int Prompts = 4000;
        for (var i = 0; i < Prompts; i++)
        {
            var p = d.Next(i)!;
            Assert.NotEqual(previous, p.Id);
            previous = p.Id;
            fresh += bass.Contains(p.Id) ? 1 : 0;
            if (i % 5 == 4)
            {
                d.Played(A0, i); // one miss in five keeps the level
            }

            PlayRight(d, p, i);
            Assert.Equal(2, d.Level);
        }

        // Half from the 12 new notes, half from all 24 (12 of them new): 0.5 + 0.5 × 12/24 = 75 %.
        Assert.InRange(fresh / (double)Prompts, 0.70, 0.80);
    }
    /// <summary>Plays <paramref name="prompts"/> prompts, missing those <paramref name="miss"/> picks once, and checks every missed one is back within three.</summary>
    private static void AssertMissesComeBack(NoteDrill d, int prompts, Func<int, DrillPrompt, bool> miss, long stepMs = 500)
    {
        var shown = new List<string>();
        var missedAt = new List<int>();
        for (var i = 0; i < prompts; i++)
        {
            var t = i * stepMs;
            var p = d.Next(t);
            Assert.NotNull(p);
            shown.Add(p.Id);
            if (miss(i, p))
            {
                Assert.IsType<DrillAnswer.Wrong>(d.Played(A0, t));
                missedAt.Add(i);
            }

            PlayRight(d, p, t + 1);
        }

        foreach (var i in missedAt.Where(i => i + NoteDrill.ComeBackWithin < prompts))
        {
            var next = shown.Skip(i + 1).Take(NoteDrill.ComeBackWithin).ToList();
            Assert.True(next.Contains(shown[i]), $"{shown[i]} missed at prompt {i + 1} did not come back within three: {string.Join(", ", next)}");
        }

        Assert.All(shown.Zip(shown.Skip(1)), pair => Assert.NotEqual(pair.First, pair.Second));
    }

    [Fact]
    public void AMissedPromptComesBackWithinThreeEvenAfterMissesInARow()
    {
        // #275 R1's reproduction: an ordinary minute, every prompt but each fourth missed once.
        AssertMissesComeBack(new NoteDrill(random: new Random(0)), 63, (i, _) => i % 4 != 0);
        // Every prompt missed, and long runs of misses at every level.
        for (var level = 1; level <= DrillLevels.Max; level++)
        {
            AssertMissesComeBack(new NoteDrill(level, new Random(level), setMs: long.MaxValue), 300, (_, _) => true);
            for (var seed = 0; seed < 40; seed++)
            {
                var pattern = new Random(1000 + seed);
                AssertMissesComeBack(new NoteDrill(level, new Random(seed), setMs: long.MaxValue), 200, (_, _) => pattern.Next(3) != 0);
            }
        }
    }

    [Fact]
    public void AMissedPromptComesBackOnce()
    {
        var d = new NoteDrill(random: new Random(3), setMs: long.MaxValue);
        var missed = d.Next(0)!;
        d.Played(A0, 0);
        PlayRight(d, missed, 1);
        var after = new List<string>();
        for (var i = 1; i <= NoteDrill.ComeBackWithin + 5; i++)
        {
            var p = d.Next(i * 10)!;
            after.Add(p.Id);
            PlayRight(d, p, i * 10 + 1);
        }

        var back = after.IndexOf(missed.Id);
        Assert.InRange(back, 0, NoteDrill.ComeBackWithin - 1);
    }

    [Fact]
    public void FiveRightInARowRaiseTheLevelAndTwoMissesInFourLowerIt()
    {
        var d = new NoteDrill(random: new Random(1), setMs: long.MaxValue);
        long t = 0;
        DrillAnswer.Right Answer(bool missFirst)
        {
            var p = d.Next(t += 100)!;
            if (missFirst)
            {
                d.Played(A0, t);
            }

            DrillAnswer last = new DrillAnswer.Ignored();
            foreach (var pitch in p.Pitches)
            {
                last = d.Played(pitch, t + 50);
            }

            foreach (var pitch in p.Pitches)
            {
                d.Released(pitch);
            }

            return Assert.IsType<DrillAnswer.Right>(last);
        }

        for (var i = 0; i < 4; i++)
        {
            Assert.Equal(0, Answer(false).LevelChange);
        }

        Assert.Equal(1, Answer(false).LevelChange);
        Assert.Equal(2, d.Level);
        Assert.Equal(0, d.Streak); // the count starts again

        Assert.Equal(0, Answer(true).LevelChange);
        Assert.Equal(0, Answer(false).LevelChange);
        Assert.Equal(0, Answer(false).LevelChange);
        Assert.Equal(-1, Answer(true).LevelChange); // two misses among the last four
        Assert.Equal(1, d.Level);
        Assert.Equal(0, Answer(true).LevelChange);
        Assert.Equal(0, Answer(true).LevelChange); // never below 1

        var top = new NoteDrill(startLevel: 5, new Random(2), setMs: long.MaxValue);
        for (var i = 0; i < 6; i++)
        {
            var p = top.Next(i)!;
            PlayRight(top, p, i);
        }

        Assert.Equal(5, top.Level); // never above 5
        Assert.Equal(5, new NoteDrill(startLevel: 9).StartLevel);
        Assert.Equal(1, new NoteDrill(startLevel: 0).StartLevel);
    }

    [Fact]
    public void AWrongKeyIsOneMissAndThePromptStaysUntilItIsPlayedRight()
    {
        var d = new NoteDrill(random: new Random(5), setMs: long.MaxValue);
        var p = d.Next(1000)!;
        var wrong = p.Pitches.First() + 1;
        Assert.Equal(new DrillAnswer.Wrong(wrong), d.Played(wrong, 1200));
        Assert.Equal(new DrillAnswer.Wrong(wrong + 1), d.Played(wrong + 1, 1300));
        Assert.Same(p, d.Prompt);
        var right = Assert.IsType<DrillAnswer.Right>(d.Played(p.Pitches.First(), 2400));
        Assert.False(right.FirstTry);
        Assert.Equal(1400, right.ResponseMs); // from the prompt appearing to the right answer
        Assert.Null(d.Prompt);
        var record = d.Record(DateTimeOffset.UnixEpoch);
        Assert.Equal(1, record.Answered);
        Assert.Equal(0, record.RightFirstTry);
        Assert.Equal(1, record.Misses[p.Label]); // at most one miss per prompt
        Assert.Equal(new DrillAnswer.Ignored(), d.Played(60, 2500)); // nothing open
    }

    [Fact]
    public void AChordIsRightWhenAllItsNotesAreDownTogether()
    {
        var d = new NoteDrill(startLevel: 5, new Random(4), setMs: long.MaxValue);
        DrillPrompt p;
        var t = 0;
        do
        {
            p = d.Next(t++)!;
            if (!p.IsChord)
            {
                PlayRight(d, p, t);
            }
        }
        while (!p.IsChord);

        var notes = p.Pitches.Order().ToList();
        Assert.IsType<DrillAnswer.ChordNote>(d.Played(notes[0], t));
        d.Released(notes[0]);
        foreach (var n in notes.Skip(1).SkipLast(1))
        {
            Assert.IsType<DrillAnswer.ChordNote>(d.Played(n, t));
        }

        Assert.IsType<DrillAnswer.ChordNote>(d.Played(notes[^1], t)); // the first note came up again
        var right = Assert.IsType<DrillAnswer.Right>(d.Played(notes[0], t + 10));
        Assert.True(right.FirstTry);
    }

    [Fact]
    public void TheMinuteStartsWithTheFirstPromptAndAnOpenPromptDoesNotCount()
    {
        var d = new NoteDrill(random: new Random(6));
        Assert.Equal(NoteDrill.SetMs, d.RemainingMs(5000));
        var p = d.Next(10_000)!;
        Assert.Equal(NoteDrill.SetMs - 2000, d.RemainingMs(12_000));
        PlayRight(d, p, 11_000);
        var open = d.Next(69_000)!;
        Assert.Equal(new DrillAnswer.Ignored(), d.Played(open.Pitches.First(), 70_000));
        Assert.True(d.IsOver(70_000));
        Assert.Null(d.Next(70_000));
        var record = d.Record(DateTimeOffset.UnixEpoch);
        Assert.Equal(1, record.Answered);
        Assert.Equal(1000, record.MedianMs);
    }

    [Fact]
    public void TheMinuteAndTheAnswerTimeStartWhenThePromptIsDrawn()
    {
        var d = new NoteDrill(random: new Random(6));
        var p = d.Next(10_000)!;
        d.Drawn(13_000); // engraving took three seconds
        Assert.Equal(NoteDrill.SetMs, d.RemainingMs(13_000));
        Assert.Equal(500, Assert.IsType<DrillAnswer.Right>(d.Played(p.Pitches.First(), 13_500)).ResponseMs);
        d.Released(p.Pitches.First());

        var q = d.Next(14_000)!;
        d.Drawn(14_200); // a later prompt does not restart the minute
        Assert.Equal(NoteDrill.SetMs - 1200, d.RemainingMs(14_200));
        Assert.Equal(800, Assert.IsType<DrillAnswer.Right>(d.Played(q.Pitches.First(), 15_000)).ResponseMs);
    }

    [Fact]
    public void TheSummaryHasAccuracyMedianLevelsAndTheNotesMissedMost()
    {
        var record = new DrillRecord("x", DateTimeOffset.UnixEpoch, 10, 8, 1400, 1, 2,
            new Dictionary<string, int> { ["E4"] = 1, ["F2"] = 2, ["A2"] = 2, ["G5"] = 1 });
        Assert.Equal(0.8, record.Accuracy);
        Assert.Equal(["A2", "F2", "E4"], record.MostMissed().Select(m => m.Key));
        Assert.Null((record with { Answered = 0, RightFirstTry = 0 }).Accuracy);
        Assert.Equal(1400, NoteDrill.Median([2000, 800, 1400]));
        Assert.Equal(1100, NoteDrill.Median([800, 1400]));
        Assert.Null(NoteDrill.Median([]));
    }

    [Theory]
    [InlineData(1)]
    [InlineData(2)]
    [InlineData(7)]
    public void ARehearsedPlanAnswersATwinDrillMissingOnlyWherePlanned(int seed)
    {
        var plan = DrillRehearsal.Plan(new NoteDrill(1, new Random(seed)), 7, new HashSet<int> { 1 });
        Assert.Equal([1, 2, 3, 4, 5, 6, 7], plan.Select(t => t.Shown));
        Assert.Equal([true, false, false, false, false, false, false], plan.Select(t => t.Wrong is not null));

        var d = new NoteDrill(1, new Random(seed));
        var levels = new List<int>();
        foreach (var turn in plan)
        {
            var p = d.Next(0)!;
            Assert.Equal(turn.Pitches, p.Pitches.Order());
            if (turn.Wrong is { } w)
            {
                Assert.DoesNotContain(w, p.Pitches);
                Assert.Equal(new DrillAnswer.Wrong(w), d.Played(w, 0));
            }

            DrillAnswer last = new DrillAnswer.Ignored();
            foreach (var pitch in turn.Pitches)
            {
                last = d.Played(pitch, 100);
            }

            Assert.IsType<DrillAnswer.Right>(last);
            levels.Add(d.Level);
        }

        Assert.Equal([1, 1, 1, 1, 1, 2, 2], levels); // five right at the first try after the miss raise the level
        Assert.Equal(6, d.RightFirstTry);
    }
}
