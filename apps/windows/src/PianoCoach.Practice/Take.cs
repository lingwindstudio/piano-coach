namespace PianoCoach.Practice;

public enum TakeEventKind
{
    /// <summary>A key went down: <see cref="TakeEvent.Value"/> is the pitch, <see cref="TakeEvent.Velocity"/> 1–127.</summary>
    On,

    /// <summary>A key came up: <see cref="TakeEvent.Value"/> is the pitch.</summary>
    Off,

    /// <summary>The sustain pedal (CC64) changed to <see cref="TakeEvent.Value"/>, 0–127.</summary>
    Pedal,

    /// <summary>
    /// The score cursor moved on to the expected event with index <see cref="TakeEvent.Value"/> among the whole piece's
    /// expected events of the take's hands.
    /// </summary>
    Cursor,
}

/// <summary>One thing that happened in a take, <paramref name="TimeMs"/> from its start.</summary>
public readonly record struct TakeEvent(long TimeMs, TakeEventKind Kind, int Value, int Velocity = 0);

/// <summary>
/// One recorded pass (P17, docs/domain.md "Take", docs/ux.md "Record and compare"). <paramref name="Hands"/> and
/// <paramref name="Section"/> are the pass's own (a hands-in-turn stage, a chunk), so Compare plays the demo of what was
/// practised; <paramref name="TempoPercent"/> is null for a wait-mode take. <paramref name="Events"/> are in time order
/// from 0, every <see cref="TakeEventKind.On"/> closed by a later <see cref="TakeEventKind.Off"/> and the pedal up at the
/// end (<see cref="Takes.IsWellFormed"/>).
/// </summary>
public sealed record Take(
    string Id,
    string ScoreId,
    DateTimeOffset RecordedAt,
    string Hands,
    Section? Section,
    int? TempoPercent,
    double Accuracy,
    bool Kept,
    IReadOnlyList<TakeEvent> Events)
{
    public long LengthMs => Events.Count > 0 ? Events[^1].TimeMs : 0;

    public bool WaitMode => TempoPercent is null;
}

/// <summary>Rules for a profile's takes of one piece (docs/ux.md "Record and compare").</summary>
public static class Takes
{
    /// <summary>Takes not kept with Keep that stay, newest first.</summary>
    public const int Recent = 10;

    /// <summary>At most this many takes of a piece can be kept with Keep.</summary>
    public const int MaxKept = 20;

    /// <summary>A wait-mode silence longer than this with no key down plays as <see cref="GapPlayedMs"/>.</summary>
    public const long GapMs = 3000;

    public const long GapPlayedMs = 1000;

    public static IEnumerable<Take> NewestFirst(IEnumerable<Take> takes) =>
        takes.OrderByDescending(t => t.RecordedAt).ThenBy(t => t.Id, StringComparer.Ordinal);

    /// <summary><paramref name="takes"/> trimmed to the kept ones (at most <see cref="MaxKept"/>, newest) plus the <see cref="Recent"/> newest others, newest first.</summary>
    public static IReadOnlyList<Take> Retain(IEnumerable<Take> takes)
    {
        ArgumentNullException.ThrowIfNull(takes);
        var newest = NewestFirst(takes).ToList();
        var stay = newest.Where(t => t.Kept).Take(MaxKept).Concat(newest.Where(t => !t.Kept).Take(Recent)).Select(t => t.Id).ToHashSet(StringComparer.Ordinal);
        return [.. newest.Where(t => stay.Contains(t.Id))];
    }

    public static bool CanKeep(IReadOnlyList<Take> takes) => takes.Count(t => t.Kept) < MaxKept;

    /// <summary>
    /// <paramref name="take"/>'s events as played back. In a wait-mode take each silence with no key down, from a release to
    /// the next key, longer than <see cref="GapMs"/> plays as <see cref="GapPlayedMs"/>; events inside it (pedal, cursor) keep
    /// their offset from its start, at most <see cref="GapPlayedMs"/>. Tempo-mode takes play as recorded.
    /// </summary>
    public static IReadOnlyList<TakeEvent> PlaybackEvents(Take take)
    {
        ArgumentNullException.ThrowIfNull(take);
        var events = take.Events;
        if (!take.WaitMode)
        {
            return events;
        }

        var result = new List<TakeEvent>(events.Count);
        long shift = 0;
        var down = 0;
        long silentFrom = 0;
        long? silentTo = null;
        for (var i = 0; i < events.Count; i++)
        {
            var e = events[i];
            long time;
            if (silentTo is not { } to)
            {
                time = e.TimeMs - shift;
            }
            else if (e.TimeMs < to)
            {
                time = silentFrom - shift + Math.Min(e.TimeMs - silentFrom, GapPlayedMs);
            }
            else
            {
                shift += to - silentFrom - GapPlayedMs;
                silentTo = null;
                time = e.TimeMs - shift;
            }

            result.Add(e with { TimeMs = time });
            if (e.Kind == TakeEventKind.On)
            {
                down++;
            }
            else if (e.Kind == TakeEventKind.Off && --down == 0)
            {
                for (var j = i + 1; j < events.Count; j++)
                {
                    if (events[j].Kind == TakeEventKind.On)
                    {
                        if (events[j].TimeMs - e.TimeMs > GapMs)
                        {
                            silentFrom = e.TimeMs;
                            silentTo = events[j].TimeMs;
                        }

                        break;
                    }
                }
            }
        }

        return result;
    }

    /// <summary>The <see cref="Take"/> invariant: in time order from 0, values in range, every On closed by a later Off, the pedal up at the end.</summary>
    /// <summary>The latest event time (about 74 hours): a standard MIDI file delta time has at most 4 bytes.</summary>
    public const long MaxTimeMs = 0x0FFFFFFF;

    public static bool IsWellFormed(IReadOnlyList<TakeEvent> events)
    {
        ArgumentNullException.ThrowIfNull(events);
        var down = new Dictionary<int, int>();
        long last = 0;
        var pedal = 0;
        foreach (var e in events)
        {
            if (e.TimeMs < last || e.TimeMs > MaxTimeMs)
            {
                return false;
            }

            last = e.TimeMs;
            switch (e.Kind)
            {
                case TakeEventKind.On when e.Value is >= 0 and <= 127 && e.Velocity is >= 1 and <= 127:
                    down[e.Value] = down.GetValueOrDefault(e.Value) + 1;
                    break;
                case TakeEventKind.Off when e.Velocity == 0 && down.TryGetValue(e.Value, out var n):
                    if (n == 1)
                    {
                        down.Remove(e.Value);
                    }
                    else
                    {
                        down[e.Value] = n - 1;
                    }

                    break;
                case TakeEventKind.Pedal when e.Value is >= 0 and <= 127 && e.Velocity == 0:
                    pedal = e.Value;
                    break;
                case TakeEventKind.Cursor when e.Value >= 0 && e.Velocity == 0:
                    break;
                default:
                    return false;
            }
        }

        return down.Count == 0 && pedal == 0;
    }

    /// <summary>Every value of the take is one the app can save and play; <see cref="TakeFile.Decode"/> leaves out a take with any other.</summary>
    public static bool IsValid(Take t) =>
        t is not null && !string.IsNullOrWhiteSpace(t.Id) && !string.IsNullOrWhiteSpace(t.ScoreId)
        && t.RecordedAt.Year is >= 2000 and <= 9000 && !string.IsNullOrWhiteSpace(t.Hands)
        && (t.Section is null || (t.Section.From >= 0 && t.Section.To >= t.Section.From && t.Section.FromOccurrence >= 1))
        && (t.TempoPercent is null or (>= 1 and <= 400)) && t.Accuracy is >= 0 and <= 1
        && t.Events is not null && t.Events.Any(e => e.Kind == TakeEventKind.On) && IsWellFormed(t.Events);
}
