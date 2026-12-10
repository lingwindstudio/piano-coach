namespace PianoCoach.Practice;

/// <summary>A key's progress in the Scales grid (docs/ux.md "Scales").</summary>
public enum ScaleMark
{
    None,
    Practised,
    Completed,
}

/// <summary>The Scales grid's marks and Home's last scale, from a profile's history (docs/ux.md "Scales").</summary>
public static class ScaleProgress
{
    /// <summary>
    /// Each key's mark for <paramref name="octaves"/>: a ring once practised, a filled dot once a tempo ladder on it was
    /// completed on the whole scale with both hands together at a target of 100 % or more.
    /// </summary>
    public static IReadOnlyDictionary<ScaleKey, ScaleMark> Marks(IEnumerable<HistoryEntry> history, int octaves)
    {
        ArgumentNullException.ThrowIfNull(history);
        var byId = history.ToLookup(e => e.ScoreId, StringComparer.Ordinal);
        return Scales.All.ToDictionary(k => k, k =>
        {
            var entries = byId[Scales.Id(k, octaves)].ToList();
            return entries.Any(Completes) ? ScaleMark.Completed : entries.Count > 0 ? ScaleMark.Practised : ScaleMark.None;
        });
    }

    private static bool Completes(HistoryEntry e) =>
        e is { Ladder: { Complete: true, Target: >= 100 }, Hands: "Both", Section: null };

    /// <summary>"D major · reached 68 %": the scale practised last, or null when none was.</summary>
    public static string? LastLine(IEnumerable<HistoryEntry> history)
    {
        ArgumentNullException.ThrowIfNull(history);
        var e = history.Where(h => Scales.IsScale(h.ScoreId)).MaxBy(h => h.FinishedAt);
        if (e is null || Scales.ParseId(e.ScoreId) is not var (key, octaves))
        {
            return null;
        }

        var result = e.Ladder is { } l
            ? l.Reached is { } r ? $"reached {r} %" : "first step not reached yet"
            : e.TempoPercent is { } t ? $"{t} %" : "wait mode";
        return string.Join(" · ", new[] { key.Name, octaves == 2 ? "2 octaves" : null, result }.OfType<string>());
    }
}
