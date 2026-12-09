namespace PianoCoach.Practice;

/// <summary>One graded event in a rhythm report row: a mark at its beat, early or late by <paramref name="OffsetMs"/> (null when missed).</summary>
public sealed record BeatMark(int Event, double Beat, TempoGrade Grade, double? OffsetMs);

/// <summary>One played measure of a rhythm report: its graded events by beat and the extra taps counted against them.</summary>
public sealed record RhythmMeasure(int Measure, int Occurrence, IReadOnlyList<BeatMark> Marks, int ExtraTaps);

/// <summary>
/// Rhythm practice (docs/ux.md "Rhythm practice", backlog P6): tempo mode where any key is a tap. It is R6 as written
/// with every expected event needing the same one pitch and every key pressed played as that pitch, so
/// <see cref="TempoSession"/> grades it unchanged: a tap goes to the earliest open event, a second tap inside the window
/// of an event already graded is ignored, and a tap with no event open is a wrong note, shown as an extra tap.
/// </summary>
public static class Rhythm
{
    /// <summary>The one pitch every rhythm event needs; the app plays every key pressed as it.</summary>
    public const int Pitch = 60;

    /// <summary>The events of the selected hands, each needing one tap: a chord is one tap; graces, ornaments and arpeggios are dropped.</summary>
    public static IReadOnlyList<PracticeEvent> Events(IReadOnlyList<PracticeEvent> events)
    {
        ArgumentNullException.ThrowIfNull(events);
        return [.. events.Select(e => e with { Pitches = [Pitch], Graces = null, Ornaments = null, Arpeggio = false })];
    }

    /// <summary>
    /// The report rows of a run over <paramref name="events"/> (the session's events), in play order: each run of
    /// consecutive events in one played measure (written measure and occurrence) is a row, so a repeated measure gets a
    /// row each time, even straight after itself, with its graded events and every extra tap counted against its events.
    /// </summary>
    public static IReadOnlyList<RhythmMeasure> Measures(IReadOnlyList<PracticeEvent> events, TempoReport report)
    {
        ArgumentNullException.ThrowIfNull(events);
        ArgumentNullException.ThrowIfNull(report);
        var grades = report.Grades.ToDictionary(g => g.Event);
        var rows = new List<RhythmMeasure>();
        for (var from = 0; from < events.Count;)
        {
            var to = from;
            while (to + 1 < events.Count && events[to + 1].Measure == events[from].Measure && events[to + 1].Occurrence == events[from].Occurrence)
            {
                to++;
            }

            var range = Enumerable.Range(from, to - from + 1);
            rows.Add(new RhythmMeasure(
                events[from].Measure,
                events[from].Occurrence,
                [.. range.Where(grades.ContainsKey).Select(i => new BeatMark(i, grades[i].Beat, grades[i].Grade, grades[i].OffsetMs))],
                range.Sum(i => i < report.WrongPerEvent.Count ? report.WrongPerEvent[i] : 0)));
            from = to + 1;
        }

        return rows;
    }
}
