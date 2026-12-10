using System.Text.Json;
using System.Text.Json.Serialization;

namespace PianoCoach.Practice;

public enum PracticeMode
{
    Wait,
    Tempo,
}

/// <summary>Tempo-mode grade counts of a saved session (R6).</summary>
public sealed record TimingCounts(int OnTime, int Early, int Late, int Missed);

/// <summary>
/// One finished practice session as kept on this PC (R4.4). <paramref name="Section"/> null = the whole score.
/// <paramref name="Goal"/> is set in wait mode, <paramref name="TempoPercent"/> and <paramref name="Timing"/> in tempo mode.
/// <paramref name="TotalEvents"/>, <paramref name="CompletedEvents"/> and <paramref name="FirstTryEvents"/> are the report's
/// counts (R5, R6.8) that stars are worked out from (R9); entries saved before they were kept have none.
/// <paramref name="Ladder"/> is set for a tempo-ladder session (R11.7): its <paramref name="TempoPercent"/> is the target, its counts are summed over the passes.
/// <paramref name="Chunks"/> is set for a wait-mode session practised in chunks (R12.8).
/// <paramref name="HandsInTurn"/> is set for a wait-mode session practised hands in turn (R13.7), saved with both hands.
/// <paramref name="MeasureMistakes"/> are the wrong notes per written measure in ascending order (R10.2), empty for a session without one and null in entries saved before they were kept.
/// <paramref name="EvennessMs"/> is set for a tempo-mode session on a scale (docs/ux.md "Scales", <see cref="Evenness"/>).
/// <paramref name="Rhythm"/> marks a rhythm practice run (docs/ux.md "Rhythm practice"): a tempo entry that gives no stars and keeps no measure mistakes, since only the timing was graded.
/// </summary>
public sealed record HistoryEntry(
    string Id,
    string ScoreId,
    string ScoreTitle,
    PracticeMode Mode,
    string Hands,
    Section? Section,
    int? Goal,
    int? TempoPercent,
    int Passes,
    int CleanPasses,
    bool GoalReached,
    double Accuracy,
    int WrongNotes,
    TimingCounts? Timing,
    long DurationMs,
    DateTimeOffset FinishedAt,
    int? TotalEvents = null,
    int? CompletedEvents = null,
    int? FirstTryEvents = null,
    IReadOnlyList<MeasureMistakes>? MeasureMistakes = null,
    LadderRecord? Ladder = null,
    ChunksRecord? Chunks = null,
    HandsInTurnRecord? HandsInTurn = null,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingDefault)] bool Rhythm = false,
    [property: JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)] int? EvennessMs = null);

/// <summary>Practice history rules (R4.4): finished reports only, newest first, at most <see cref="MaxEntries"/>; never uploaded.</summary>
public static class PracticeHistory
{
    public const int MaxEntries = 1000;
    private const int Version = 1;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        Converters = { new JsonStringEnumConverter() },
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
    };

    /// <summary>
    /// The entry for a finished wait-mode report, or, when the player <paramref name="stopped"/> it, for a partial one with
    /// at least one completed pass (R4.4; its counts include the pass in progress, R9.1); otherwise null.
    /// </summary>
    public static HistoryEntry? FromWait(string id, string scoreId, string scoreTitle, string hands, Section? section, int goal,
        PracticeReport report, DateTimeOffset finishedAt, bool stopped = false, ChunksRecord? chunks = null, HandsInTurnRecord? handsInTurn = null)
    {
        ArgumentNullException.ThrowIfNull(report);
        return report.Finished || (stopped && report.Passes.Count >= 1)
            ? new HistoryEntry(id, scoreId, scoreTitle, PracticeMode.Wait, hands, section, goal, null, report.Passes.Count,
                report.Passes.Count(p => p.Clean), report.GoalReached, report.Accuracy, report.WrongNoteCount, null, report.ElapsedMs, finishedAt,
                report.TotalEvents, report.CompletedEvents, report.FirstTryEvents, MistakeHotspots.Of(report.MeasureErrors), Chunks: chunks, HandsInTurn: handsInTurn)
            : null;
    }

    /// <summary>The entry for a finished tempo-mode report, or null if the run has not finished. A run is one pass, clean with zero wrong notes (R4.2).</summary>
    public static HistoryEntry? FromTempo(string id, string scoreId, string scoreTitle, string hands, Section? section, int tempoPercent,
        TempoReport report, DateTimeOffset finishedAt)
    {
        ArgumentNullException.ThrowIfNull(report);
        var t = report.Timing;
        return report.Finished
            ? new HistoryEntry(id, scoreId, scoreTitle, PracticeMode.Tempo, hands, section, null, tempoPercent, 1,
                report.WrongNoteCount == 0 ? 1 : 0, false, report.Accuracy, report.WrongNoteCount,
                new TimingCounts(t.OnTime, t.Early, t.Late, t.Missed), (long)Math.Round(report.ElapsedMs), finishedAt,
                report.TotalEvents, report.CompletedEvents, report.FirstTryEvents, MistakeHotspots.Of(report.MeasureErrors))
            : null;
    }

    /// <summary>
    /// The entry for a finished rhythm practice <paramref name="report"/> (docs/ux.md "Rhythm practice"), or null if the run
    /// has not finished: a tempo entry marked <see cref="HistoryEntry.Rhythm"/> with no measure mistakes (extra taps are
    /// not wrong notes of the piece) and no stars (<see cref="Stars.For(HistoryEntry)"/>).
    /// </summary>
    public static HistoryEntry? FromRhythm(string id, string scoreId, string scoreTitle, string hands, Section? section, int tempoPercent,
        TempoReport report, DateTimeOffset finishedAt) =>
        FromTempo(id, scoreId, scoreTitle, hands, section, tempoPercent, report, finishedAt) is { } e
            ? e with { MeasureMistakes = [], Rhythm = true }
            : null;

    /// <summary>
    /// The entry for a tempo-ladder session (R11.7) with its finished <paramref name="passes"/>, or null if none finished.
    /// Its counts and measure mistakes are summed over the passes; a pass is clean as on the ladder (R11.2).
    /// </summary>
    public static HistoryEntry? FromLadder(string id, string scoreId, string scoreTitle, string hands, Section? section, TempoLadder ladder,
        IReadOnlyList<TempoReport> passes, DateTimeOffset finishedAt)
    {
        ArgumentNullException.ThrowIfNull(ladder);
        ArgumentNullException.ThrowIfNull(passes);
        if (ladder.ToRecord() is not { } record || passes.Count != ladder.Passes)
        {
            return null;
        }

        var completed = passes.Sum(p => p.CompletedEvents);
        var firstTry = passes.Sum(p => p.FirstTryEvents);
        return new HistoryEntry(id, scoreId, scoreTitle, PracticeMode.Tempo, hands, section, null, ladder.Target, passes.Count,
            passes.Count(TempoLadder.IsClean), false, completed == 0 ? 0 : (double)firstTry / completed, passes.Sum(p => p.WrongNoteCount),
            new TimingCounts(passes.Sum(p => p.Timing.OnTime), passes.Sum(p => p.Timing.Early), passes.Sum(p => p.Timing.Late), passes.Sum(p => p.Timing.Missed)),
            passes.Sum(p => (long)Math.Round(p.ElapsedMs)), finishedAt, passes.Sum(p => p.TotalEvents), completed, firstTry,
            MistakeHotspots.Of(passes.SelectMany(p => p.MeasureErrors)), record);
    }

    /// <summary><paramref name="entries"/> plus <paramref name="entry"/> (replacing one with its id), newest first; only the newest <see cref="MaxEntries"/> are kept.</summary>
    public static IReadOnlyList<HistoryEntry> Add(IReadOnlyList<HistoryEntry> entries, HistoryEntry entry)
    {
        ArgumentNullException.ThrowIfNull(entries);
        ArgumentNullException.ThrowIfNull(entry);
        return NewestFirst(entries.Where(e => e.Id != entry.Id).Append(entry)).Take(MaxEntries).ToList();
    }

    public static IReadOnlyList<HistoryEntry> Remove(IReadOnlyList<HistoryEntry> entries, string id) =>
        [.. entries.Where(e => e.Id != id)];

    public static IReadOnlyList<HistoryEntry> RemoveScore(IReadOnlyList<HistoryEntry> entries, string scoreId) =>
        [.. entries.Where(e => e.ScoreId != scoreId)];

    public static IEnumerable<HistoryEntry> NewestFirst(IEnumerable<HistoryEntry> entries) =>
        entries.OrderByDescending(e => e.FinishedAt).ThenBy(e => e.Id, StringComparer.Ordinal);

    public static string Encode(IReadOnlyList<HistoryEntry> entries) => JsonSerializer.Serialize(new HistoryDocument(Version, entries), Json);

    /// <summary>The entries in <paramref name="text"/>; throws <see cref="FormatException"/> if it is not a history file of this version.</summary>
    public static IReadOnlyList<HistoryEntry> Decode(string text)
    {
        HistoryDocument? doc;
        try
        {
            doc = JsonSerializer.Deserialize<HistoryDocument>(text, Json);
        }
        catch (JsonException e)
        {
            throw new FormatException("Not a practice history file.", e);
        }

        if (doc is null || doc.Version != Version || doc.Entries is null || doc.Entries.Any(e => e is null || !IsValid(e)))
        {
            throw new FormatException("Not a practice history file of a known version.");
        }

        return [.. NewestFirst(doc.Entries).Take(MaxEntries)];
    }

    /// <summary>Longest session a history entry can record (a guard against damaged files, far beyond any real session).</summary>
    public static readonly TimeSpan MaxDuration = TimeSpan.FromDays(7);

    private static readonly string[] HandsNames = ["Both", "Right", "Left"];

    /// <summary>Every value of the entry is one the app can save and show; <see cref="Decode"/> rejects a file with any other, and <see cref="HistoryStore"/> refuses to save one.</summary>
    public static bool IsValid(HistoryEntry e) =>
        !string.IsNullOrWhiteSpace(e.Id) && !string.IsNullOrWhiteSpace(e.ScoreId) && !string.IsNullOrWhiteSpace(e.ScoreTitle)
        && Enum.IsDefined(e.Mode) && HandsNames.Contains(e.Hands)
        // A section may end before its start measure number when it runs on through a repeat or jump (R8.10).
        && e.Section is null or { From: >= 0, To: >= 0, FromOccurrence: >= 1 }
        && e.Passes >= 0 && e.CleanPasses >= 0 && e.CleanPasses <= e.Passes && e.WrongNotes >= 0
        && double.IsFinite(e.Accuracy) && e.Accuracy is >= 0 and <= 1
        && e.DurationMs >= 0 && e.DurationMs <= (long)MaxDuration.TotalMilliseconds
        && e.FinishedAt.Year is >= 2000 and <= 9000
        && (e.MeasureMistakes is null || (e.MeasureMistakes.All(m => m is { Measure: >= 0, Count: >= 1 })
            && e.MeasureMistakes.Zip(e.MeasureMistakes.Skip(1)).All(p => p.First.Measure < p.Second.Measure)))
        && ((e.TotalEvents, e.CompletedEvents, e.FirstTryEvents) is (null, null, null)
            || (e.TotalEvents is >= 0 && e.CompletedEvents is >= 0 && e.FirstTryEvents is >= 0 && e.FirstTryEvents <= e.CompletedEvents
                && (e.Mode == PracticeMode.Wait || e.CompletedEvents <= e.TotalEvents)))
        && (e.Mode == PracticeMode.Wait
            ? e.Goal is >= 1 && e.TempoPercent is null && e.Timing is null
            : e.Goal is null && e.TempoPercent is >= 50 and <= 120 && !e.GoalReached
                && e.Timing is { OnTime: >= 0, Early: >= 0, Late: >= 0, Missed: >= 0 })
        && (e.Ladder is null || IsValidLadder(e.Ladder, e))
        && (e.Chunks is null || IsValidChunks(e.Chunks, e))
        && (e.HandsInTurn is null || (e.Chunks is null && IsValidHandsInTurn(e.HandsInTurn, e)))
        && (!e.Rhythm || (e is { Mode: PracticeMode.Tempo, Ladder: null, Chunks: null, HandsInTurn: null } && e.MeasureMistakes is null or []))
        && (e.EvennessMs is null || (e.EvennessMs >= 0 && e.Mode == PracticeMode.Tempo && !e.Rhythm));

    private static readonly string[] StageHands = [HandsInTurn.Right, HandsInTurn.Left, HandsInTurn.Both];

    private static bool IsValidHandsInTurn(HandsInTurnRecord h, HistoryEntry e) =>
        e.Mode == PracticeMode.Wait && e.Hands == "Both" && h.Stages is { Count: >= 1 and <= 3 } stages
        && stages.Select((s, k) => s is not null && s.Stage == k + 1 && s.CleanPasses >= 0 && s.CleanPasses <= s.Passes
            && (s.Passes >= 1 || (s.Passes == 0 && k == stages.Count - 1))).All(ok => ok)
        && (stages.Select(s => s.Hands).SequenceEqual(StageHands.Take(stages.Count)) || stages is [{ Hands: HandsInTurn.Both }])
        && stages.Sum(s => s.Passes) == e.Passes && h.Completed == e.GoalReached
        && (!h.Completed || stages[^1].Hands == HandsInTurn.Both);

    private static bool IsValidChunks(ChunksRecord c, HistoryEntry e) =>
        e.Mode == PracticeMode.Wait && c.Steps is { Count: >= 1 } steps
        && steps.Select((s, k) => s is not null && s.Step == k + 1 && s.From >= 0 && s.To >= 0 && s.CleanPasses >= 0 && s.CleanPasses <= s.Passes
            && (s.Passes >= 1 || (s.Passes == 0 && k == steps.Count - 1))).All(ok => ok)
        && steps.Sum(s => s.Passes) == e.Passes && c.Completed == e.GoalReached;

    private static bool IsValidLadder(LadderRecord l, HistoryEntry e) =>
        e.Mode == PracticeMode.Tempo && l.Target == e.TempoPercent && l.Steps is { Count: >= 1 } steps
        && steps.All(s => s is { Step: >= 1 and <= TempoLadder.StepCount, Passes: >= 1, CleanPasses: >= 0 }
            && s.CleanPasses <= s.Passes && s.Percent == TempoLadder.PercentOf(l.Target, s.Step))
        && steps.Sum(s => s.Passes) == e.Passes && e.Passes <= TempoLadder.MaxPasses
        && (l.Reached is null || Enumerable.Range(1, TempoLadder.StepCount).Any(s => TempoLadder.PercentOf(l.Target, s) == l.Reached))
        && (!l.Complete || l.Reached == l.Target) && l.EndStep is >= 1 and <= TempoLadder.StepCount;

    private sealed record HistoryDocument(int Version, IReadOnlyList<HistoryEntry> Entries);
}
