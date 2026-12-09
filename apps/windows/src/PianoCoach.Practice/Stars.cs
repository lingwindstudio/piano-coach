namespace PianoCoach.Practice;

/// <summary>
/// Stars for one saved practice of the whole score or a section (spec/matching-rules.md R9, same on every platform):
/// first-try events of at least 60% of the events is 1 star, 80% is 2 and 95% is 3, compared in whole numbers.
/// </summary>
public static class Stars
{
    public const int Max = 3;

    /// <summary>
    /// R9.1–3. Wait mode: <paramref name="firstTry"/> of <paramref name="completed"/> (summed over passes), once at least one
    /// pass was completed. Tempo mode: <paramref name="firstTry"/> of <paramref name="total"/>, so a missed event counts
    /// against the player, and only a finished run earns stars.
    /// </summary>
    public static int For(PracticeMode mode, long total, long completed, long firstTry, int passes, bool finished)
    {
        if (mode == PracticeMode.Wait ? passes < 1 : !finished)
        {
            return 0;
        }

        var f = firstTry;
        var n = mode == PracticeMode.Wait ? completed : total;
        return n <= 0 ? 0 : 100 * f >= 95 * n ? 3 : 100 * f >= 80 * n ? 2 : 100 * f >= 60 * n ? 1 : 0;
    }

    /// <summary>
    /// Stars from an accuracy alone, for history saved before the counts were kept. Only floating-point noise
    /// (19 of 20 is 0.95 give or take 1e-16) counts as reaching a threshold; 94.999% does not.
    /// </summary>
    public static int For(double accuracy)
    {
        const double Noise = 1e-9;
        return accuracy >= 0.95 - Noise ? 3 : accuracy >= 0.8 - Noise ? 2 : accuracy >= 0.6 - Noise ? 1 : 0;
    }

    /// <summary>Stars for a saved entry (only finished practices are saved, R4.4); a rhythm run gives none.</summary>
    public static int For(HistoryEntry entry)
    {
        if (entry.Rhythm)
        {
            return 0;
        }

        if (entry.TotalEvents is { } total && entry.CompletedEvents is { } completed && entry.FirstTryEvents is { } firstTry)
        {
            return For(entry.Mode, total, completed, firstTry, entry.Passes, finished: true);
        }

        if (entry.Passes < 1)
        {
            return 0;
        }

        // Older tempo entries: their accuracy left missed events out (R6.8); rebuild the R9 counts from the timing counts.
        if (entry is { Mode: PracticeMode.Tempo, Timing: { } t })
        {
            var all = (long)t.OnTime + t.Early + t.Late + t.Missed; // four Int32 counts can sum past Int32
            var done = all - t.Missed;
            return For(PracticeMode.Tempo, all, done, (long)Math.Round(entry.Accuracy * done), 1, finished: true);
        }

        return For(entry.Accuracy);
    }

    /// <summary>The best stars a profile's history holds for a score (0 if it was never finished).</summary>
    public static int Best(IEnumerable<HistoryEntry> history, string scoreId) =>
        history.Where(e => e.ScoreId == scoreId).Select(For).DefaultIfEmpty(0).Max();

    /// <summary>"★★☆" for 2 of 3.</summary>
    public static string Text(int stars) => new string('★', stars) + new string('☆', Max - stars);
}

/// <summary>Days practised, for the daily goal, the streak and the week's stickers (W16); days are local calendar days.</summary>
public static class PracticeDays
{
    public static DateOnly DayOf(HistoryEntry entry, TimeZoneInfo zone) =>
        DateOnly.FromDateTime(TimeZoneInfo.ConvertTime(entry.FinishedAt, zone).DateTime);

    public static TimeSpan PractisedOn(IEnumerable<HistoryEntry> history, DateOnly day, TimeZoneInfo zone) =>
        TimeSpan.FromMilliseconds(history.Where(e => DayOf(e, zone) == day).Sum(e => e.DurationMs));

    /// <summary>Days in a row with practice, up to today; a streak that ended yesterday still counts until today is over.</summary>
    public static int Streak(IEnumerable<HistoryEntry> history, DateOnly today, TimeZoneInfo zone)
    {
        var days = history.Select(e => DayOf(e, zone)).ToHashSet();
        var day = days.Contains(today) ? today : today.AddDays(-1);
        var streak = 0;
        while (days.Contains(day))
        {
            streak++;
            day = day.AddDays(-1);
        }

        return streak;
    }

    /// <summary>Monday to Sunday of the week of <paramref name="today"/>: whether there was practice that day.</summary>
    public static IReadOnlyList<bool> Week(IEnumerable<HistoryEntry> history, DateOnly today, TimeZoneInfo zone)
    {
        var monday = today.AddDays(-(((int)today.DayOfWeek + 6) % 7));
        var days = history.Select(e => DayOf(e, zone)).ToHashSet();
        return [.. Enumerable.Range(0, 7).Select(i => days.Contains(monday.AddDays(i)))];
    }
}
