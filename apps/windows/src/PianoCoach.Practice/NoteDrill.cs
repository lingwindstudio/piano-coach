namespace PianoCoach.Practice;

/// <summary>What a played key did to the open prompt.</summary>
public abstract record DrillAnswer
{
    /// <summary>No prompt is open, or the set is over.</summary>
    public sealed record Ignored : DrillAnswer;

    /// <summary>A key of the prompt; the rest are still to come (a chord, a black-key group or an "Every" prompt).</summary>
    public sealed record ChordNote : DrillAnswer;

    /// <summary>A key that is not in the prompt; the prompt stays open.</summary>
    public sealed record Wrong(int Played) : DrillAnswer;

    /// <summary>The prompt is answered; <paramref name="LevelChange"/> is +1, −1 or 0.</summary>
    public sealed record Right(DrillPrompt Prompt, long ResponseMs, bool FirstTry, int LevelChange) : DrillAnswer;
}

/// <summary>A finished note reading or finding keys set as saved per profile (docs/ux.md "Note reading drill", "Keyboard geography drill").</summary>
public sealed record DrillRecord(string Id, DateTimeOffset FinishedAt, int Answered, int RightFirstTry, long? MedianMs, int StartLevel, int EndLevel,
    IReadOnlyDictionary<string, int> Misses)
{
    /// <summary>Right at the first try / answered; null when nothing was answered.</summary>
    [System.Text.Json.Serialization.JsonIgnore]
    public double? Accuracy => Answered == 0 ? null : (double)RightFirstTry / Answered;

    /// <summary>Up to <paramref name="count"/> notes missed most, most first ("F2 · 2").</summary>
    public IReadOnlyList<KeyValuePair<string, int>> MostMissed(int count = 3) =>
        [.. Misses.OrderByDescending(m => m.Value).ThenBy(m => m.Key, StringComparer.Ordinal).Take(count)];
}

/// <summary>
/// One one-minute drill set (docs/ux.md "Note reading drill"; "Keyboard geography drill" with <see cref="KeyLevels"/>):
/// chooses prompts from its levels, grades the keys played and adapts the level.
/// Deterministic for a given <see cref="Random"/>; times are the caller's clock in ms.
/// </summary>
public sealed class NoteDrill
{
    public const long SetMs = 60_000;
    public const int StreakUp = 5;
    public const int Recent = 4;
    public const int MissesDown = 2;

    /// <summary>A missed prompt comes back within this many prompts after it.</summary>
    public const int ComeBackWithin = 3;

    private readonly Random _random;
    private readonly DrillBank _bank;
    private readonly long _setMs;
    private long? _startedAtMs;
    private long _shownAtMs;
    private int _shown;
    private string? _previous;
    private bool _missedThis;
    private readonly HashSet<int> _down = [];

    // Keys of the open prompt found so far, held or not: an "Every" prompt is found one key at a time.
    private readonly HashSet<int> _found = [];
    private readonly List<bool> _outcomes = [];

    // Missed prompts still to come back, by id, with the number of the last prompt they may be shown as. Each prompt is
    // owed at most once, and showing it settles it, so the deadlines differ (one new per prompt shown, due three later)
    // and serving the earliest when it falls due always keeps every one of them.
    private readonly Dictionary<string, (DrillPrompt Prompt, int Due)> _owed = [];
    private readonly List<long> _times = [];
    private readonly Dictionary<string, int> _misses = [];

    public NoteDrill(int startLevel = 1, Random? random = null, long setMs = SetMs, DrillBank? bank = null)
    {
        _bank = bank ?? DrillLevels.Bank;
        StartLevel = Math.Clamp(startLevel, 1, _bank.Max);
        Level = StartLevel;
        _random = random ?? new Random();
        _setMs = setMs;
    }

    public int StartLevel { get; }

    /// <summary>The levels prompts come from: note reading unless given.</summary>
    public DrillBank Bank => _bank;

    public int Level { get; private set; }

    /// <summary>The prompt on screen; null before the first, between answers and after the set.</summary>
    public DrillPrompt? Prompt { get; private set; }

    /// <summary>How many keys of the open prompt are found: held down together, or found one at a time for an "Every" prompt.</summary>
    public int Found => Prompt is null ? 0 : Prompt.Together ? _down.Count : _found.Count;

    /// <summary>How many prompts have been shown (the first is 1).</summary>
    public int Shown => _shown;

    public int Answered { get; private set; }

    public int RightFirstTry { get; private set; }

    /// <summary>Answers in a row right at the first try since the level last changed.</summary>
    public int Streak => _outcomes.AsEnumerable().Reverse().TakeWhile(o => o).Count();

    public bool IsOver(long nowMs) => _startedAtMs is { } s && nowMs - s >= _setMs;

    public long RemainingMs(long nowMs) => _startedAtMs is { } s ? Math.Max(0, _setMs - (nowMs - s)) : _setMs;

    /// <summary>Shows the next prompt at <paramref name="nowMs"/>; the first one starts the minute. Null once the set is over.</summary>
    public DrillPrompt? Next(long nowMs)
    {
        _startedAtMs ??= nowMs;
        if (IsOver(nowMs))
        {
            Prompt = null;
            return null;
        }

        _shown++;
        var owed = _owed.Values.Where(o => o.Prompt.Id != _previous).OrderBy(o => o.Due).Select(o => ((DrillPrompt, int)?)o).FirstOrDefault();
        // Due now: it must be this one. Otherwise an owed prompt comes back early now and then, so its place is not predictable.
        var p = owed is { } o && (o.Item2 <= _shown || _random.Next(3) == 0) ? o.Item1 : Choose();
        _owed.Remove(p.Id);
        Prompt = p;
        _previous = p.Id;
        _shownAtMs = nowMs;
        _missedThis = false;
        _down.Clear();
        _found.Clear();
        return p;
    }

    /// <summary>Half of the prompts, on average, from the current level's new prompts, the rest from the whole range; never the one before.</summary>
    private DrillPrompt Choose()
    {
        var pool = Level > 1 && _random.Next(2) == 0 ? _bank.NewAt(Level) : _bank.UpTo(Level);
        var candidates = pool.Where(c => c.Id != _previous).ToList();
        return candidates[_random.Next(candidates.Count)];
    }

    /// <summary>A key went down at <paramref name="nowMs"/>.</summary>
    public DrillAnswer Played(int pitch, long nowMs)
    {
        if (Prompt is not { } p || IsOver(nowMs))
        {
            return new DrillAnswer.Ignored();
        }

        if (!p.Pitches.Contains(pitch))
        {
            _missedThis = true;
            return new DrillAnswer.Wrong(pitch);
        }

        if (!p.Together)
        {
            // Found already: neither right nor a miss again.
            return !_found.Add(pitch) ? new DrillAnswer.Ignored() : _found.IsSupersetOf(p.Pitches) ? Answer(p, nowMs) : new DrillAnswer.ChordNote();
        }

        _down.Add(pitch);
        return _down.IsSupersetOf(p.Pitches) ? Answer(p, nowMs) : new DrillAnswer.ChordNote();
    }

    /// <summary>A key came up: a chord needs all its notes down together.</summary>
    public void Released(int pitch) => _down.Remove(pitch);

    /// <summary>
    /// The prompt is on screen at <paramref name="nowMs"/> (it may take a moment to draw after <see cref="Next"/>): its
    /// response time counts from now, and the first one starts the minute from now.
    /// </summary>
    public void Drawn(long nowMs)
    {
        if (Prompt is null)
        {
            return;
        }

        if (_shown == 1)
        {
            _startedAtMs = nowMs;
        }

        _shownAtMs = nowMs;
    }

    private DrillAnswer.Right Answer(DrillPrompt p, long nowMs)
    {
        Prompt = null;
        Answered++;
        _times.Add(nowMs - _shownAtMs);
        var first = !_missedThis;
        if (first)
        {
            RightFirstTry++;
        }
        else
        {
            _misses[p.Label] = _misses.GetValueOrDefault(p.Label) + 1;
            _owed[p.Id] = (p, _shown + ComeBackWithin);
        }

        _outcomes.Add(first);
        var change = Streak >= StreakUp && Level < _bank.Max ? 1
            : _outcomes.TakeLast(Recent).Count(o => !o) >= MissesDown && Level > 1 ? -1
            : 0;
        if (change != 0)
        {
            Level += change;
            _outcomes.Clear();
        }

        return new DrillAnswer.Right(p, nowMs - _shownAtMs, first, change);
    }

    /// <summary>The set as saved; a prompt still open does not count.</summary>
    public DrillRecord Record(DateTimeOffset finishedAt, string? id = null) =>
        new(id ?? Guid.NewGuid().ToString("N"), finishedAt, Answered, RightFirstTry, Median(_times), StartLevel, Level, new Dictionary<string, int>(_misses));

    public static long? Median(IReadOnlyList<long> values)
    {
        if (values.Count == 0)
        {
            return null;
        }

        var s = values.Order().ToList();
        var m = s.Count / 2;
        return s.Count % 2 == 1 ? s[m] : (s[m - 1] + s[m]) / 2;
    }
}
