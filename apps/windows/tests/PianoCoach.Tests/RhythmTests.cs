using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>Rhythm practice (docs/ux.md "Rhythm practice", backlog P6): any key is a tap, graded by R6 unchanged.</summary>
public class RhythmTests
{
    private static readonly DateTimeOffset At = new(2026, 12, 1, 10, 0, 0, TimeSpan.Zero);

    // 120 BPM at 100 %: one quarter = 500 ms, no count-in, so event i is due at its quarter * 500 ms after start.
    private static TempoSession Session(IReadOnlyList<PracticeEvent> events)
    {
        var s = new TempoSession(Rhythm.Events(events), null, 120, 100, 0);
        s.Start(0);
        return s;
    }

    private static long Due(TempoSession s, int i) => (long)s.Due(i);

    [Fact]
    public void EventsNeedOneTapAndDropGracesOrnamentsAndArpeggio()
    {
        var events = Rhythm.Events([
            new PracticeEvent(1, 1, [48, 60, 64], 0, 1, [59], [62], true),
            new PracticeEvent(1, 2, [72], 1, 2),
        ]);

        Assert.All(events, e => Assert.Equal([Rhythm.Pitch], e.Pitches));
        Assert.All(events, e => Assert.True(e.Graces is null && e.Ornaments is null && !e.Arpeggio));
        Assert.Equal([(1, 1.0, 0.0, 1), (1, 2.0, 1.0, 2)], events.Select(e => (e.Measure, e.Beat, e.Quarter, e.Occurrence)));
    }

    [Fact]
    public void TapsAreGradedOnTimeEarlyLateAndMissedWithExtraAndIgnoredTaps()
    {
        var s = Session([
            new PracticeEvent(1, 1, [60, 64], 0),
            new PracticeEvent(1, 2, [62], 2),
            new PracticeEvent(1, 3, [64], 4),
            new PracticeEvent(1, 4, [65], 6),
        ]);

        Assert.Equal(TempoResult.OnTime, s.Play(Rhythm.Pitch, Due(s, 0) + 20)); // a chord is one tap
        Assert.Equal(TempoResult.Ignored, s.Play(Rhythm.Pitch, Due(s, 0) + 60)); // second tap in a graded window
        Assert.Equal(TempoResult.Early, s.Play(Rhythm.Pitch, Due(s, 1) - 200));
        Assert.Equal(TempoResult.Wrong, s.Play(Rhythm.Pitch, Due(s, 1) + 400)); // nothing open: an extra tap
        Assert.Equal(TempoResult.Late, s.Play(Rhythm.Pitch, Due(s, 3) + 150)); // event 2 is missed
        var report = s.Report(Due(s, 3) + 1000);

        Assert.True(report.Finished);
        Assert.Equal(
            [(0, TempoGrade.OnTime, 20.0), (1, TempoGrade.Early, -200.0), (2, TempoGrade.Missed, (double?)null), (3, TempoGrade.Late, 150.0)],
            Rhythm.Measures(s.Events, report).Single().Marks.Select(m => (m.Event, m.Grade, m.OffsetMs)));
        Assert.Equal(1, Rhythm.Measures(s.Events, report).Single().ExtraTaps);
    }

    [Fact]
    public void RowsSplitPerPlayedMeasureIncludingARepeatStraightAfterItself()
    {
        var s = Session([
            new PracticeEvent(1, 1, [60], 0),
            new PracticeEvent(1, 3, [60], 2),
            new PracticeEvent(2, 1, [60], 4),
            new PracticeEvent(2, 1, [60], 6, 2),
            new PracticeEvent(3, 1, [60], 8),
        ]);
        foreach (var i in new[] { 0, 1, 3 })
        {
            s.Play(Rhythm.Pitch, Due(s, i));
        }

        s.Play(Rhythm.Pitch, Due(s, 3) + 400); // extra tap counted against measure 2's second play
        s.Play(Rhythm.Pitch, Due(s, 4));
        var rows = Rhythm.Measures(s.Events, s.Report(Due(s, 4) + 1000));

        Assert.Equal([(1, 1, 2, 0), (2, 1, 1, 0), (2, 2, 1, 1), (3, 1, 1, 0)], rows.Select(r => (r.Measure, r.Occurrence, r.Marks.Count, r.ExtraTaps)));
        Assert.Equal(TempoGrade.Missed, rows[1].Marks.Single().Grade);
        Assert.Equal([1.0, 3.0], rows[0].Marks.Select(m => m.Beat));
    }

    [Fact]
    public void ExtraTapsAreNotCappedLikeWrongNoteRecords()
    {
        var s = Session([new PracticeEvent(1, 1, [60], 0), new PracticeEvent(5, 1, [60], 16)]);
        const int taps = TempoSession.MaxWrongNoteRecords + 200;
        for (var i = 0; i < taps; i++)
        {
            s.Play(Rhythm.Pitch, 1000 + i); // between the two windows, nearest the first
        }

        var report = s.Report(Due(s, 1) + 1000);

        Assert.Equal(TempoSession.MaxWrongNoteRecords, report.WrongNotes.Count);
        Assert.Equal([taps, 0], Rhythm.Measures(s.Events, report).Select(r => r.ExtraTaps));
    }

    [Fact]
    public void HistoryKeepsARhythmRunWithNoStarsOrMeasureMistakes()
    {
        var s = Session([new PracticeEvent(1, 1, [60], 0), new PracticeEvent(1, 3, [60], 2)]);
        var unfinished = Session(s.Events).Report(Due(s, 0));
        s.Play(Rhythm.Pitch, Due(s, 0));
        s.Play(Rhythm.Pitch, Due(s, 1));
        var report = s.Report(Due(s, 1) + 1000);

        Assert.Null(PracticeHistory.FromRhythm("r", "score", "Title", "Both", null, 80, unfinished, At));
        var entry = PracticeHistory.FromRhythm("r", "score", "Title", "Both", null, 80, report, At)!;
        var tempo = PracticeHistory.FromTempo("t", "score", "Title", "Both", null, 80, report, At)!;

        Assert.True(entry.Rhythm);
        Assert.Equal(PracticeMode.Tempo, entry.Mode);
        Assert.Empty(entry.MeasureMistakes!);
        Assert.Equal(0, Stars.For(entry));
        Assert.Equal(3, Stars.For(tempo)); // the same clean run in tempo mode
        Assert.Equal(0, Stars.Best([entry], "score"));
        Assert.True(PracticeHistory.IsValid(entry));
        Assert.False(PracticeHistory.IsValid(entry with { MeasureMistakes = [new MeasureMistakes(1, 1)] }));
        Assert.False(PracticeHistory.IsValid(entry with { Mode = PracticeMode.Wait }));

        var text = PracticeHistory.Encode([entry, tempo]);
        Assert.Equal([entry.Rhythm, tempo.Rhythm], PracticeHistory.Decode(text).Select(e => e.Rhythm));
        Assert.Equal(1, text.Split("\"rhythm\"", StringSplitOptions.None).Length - 1); // only written when set
    }
}
