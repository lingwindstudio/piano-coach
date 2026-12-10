namespace PianoCoach.Practice;

/// <summary>A phrase to hear and play back: 2 to 5 naturals in quarter notes (docs/ux.md "Play it back").</summary>
public sealed record EarPhrase
{
    public EarPhrase(IReadOnlyList<DrillNote> notes)
    {
        ArgumentNullException.ThrowIfNull(notes);
        if (notes.Count is < 2 or > 5)
        {
            throw new ArgumentException("A phrase has 2 to 5 notes.", nameof(notes));
        }

        Notes = [.. notes];
        Pitches = [.. notes.Select(n => n.Midi)];
        Label = string.Join(" ", notes.Select(n => n.Name));
    }

    public IReadOnlyList<DrillNote> Notes { get; }

    public IReadOnlyList<int> Pitches { get; }

    /// <summary>"C4 D4 E4": the notes in order; also what tells two phrases apart.</summary>
    public string Label { get; }

    public DrillNote First => Notes[0];

    /// <summary>Treble unless every note is below middle C.</summary>
    public Clef Clef => Notes.Any(n => n.Midi >= 60) ? Clef.Treble : Clef.Bass;

    public bool Equals(EarPhrase? other) => other is not null && Label == other.Label;

    public override int GetHashCode() => Label.GetHashCode(StringComparison.Ordinal);
}

/// <summary>The five Play it back levels: notes per phrase, range, and the moves allowed between notes in staff steps.</summary>
public static class EarLevels
{
    public const int Max = 5;

    public static readonly IReadOnlyList<string> Names = ["Two notes", "Three notes", "Wider range", "Four notes", "Five notes"];

    public static string Name(int level) => Names[Math.Clamp(level, 1, Max) - 1];

    /// <summary>A level: <paramref name="Size"/> notes from <paramref name="Low"/> to <paramref name="High"/>, each 1 to <paramref name="MaxMove"/> staff steps from the one before, or the same when <paramref name="AllowSame"/>.</summary>
    public sealed record Level(int Size, DrillNote Low, DrillNote High, int MaxMove, bool AllowSame);

    private static DrillNote N(string name) => DrillNote.Parse(name)!;

    private static readonly Level[] Levels =
    [
        new(2, N("C4"), N("G4"), 1, AllowSame: true),
        new(3, N("C4"), N("G4"), 2, AllowSame: false),
        new(3, N("C4"), N("C5"), 4, AllowSame: false),
        new(4, N("C4"), N("C5"), 7, AllowSame: false),
        new(5, N("A3"), N("E5"), 7, AllowSame: false),
    ];

    public static Level At(int level) => Levels[Math.Clamp(level, 1, Max) - 1];

    /// <summary>A random phrase of <paramref name="level"/>: each note an allowed move up or down from the one before, in range.</summary>
    public static EarPhrase Phrase(int level, Random random)
    {
        ArgumentNullException.ThrowIfNull(random);
        var l = At(level);
        var (low, high) = (l.Low.Diatonic, l.High.Diatonic);
        var steps = new List<int> { random.Next(low, high + 1) };
        while (steps.Count < l.Size)
        {
            var from = steps[^1];
            var moves = Enumerable.Range(1, l.MaxMove).SelectMany(m => new[] { m, -m }).Concat(l.AllowSame ? [0] : []);
            var options = moves.Select(m => from + m).Where(d => d >= low && d <= high).ToList();
            steps.Add(options[random.Next(options.Count)]);
        }

        return new EarPhrase([.. steps.Select(DrillNote.Natural)]);
    }

    /// <summary>Whether <paramref name="phrase"/> could be a phrase of <paramref name="level"/>.</summary>
    public static bool Fits(EarPhrase phrase, int level)
    {
        ArgumentNullException.ThrowIfNull(phrase);
        var l = At(level);
        var d = phrase.Notes.Select(n => n.Diatonic).ToList();
        return d.Count == l.Size
            && phrase.Notes.All(n => n.Alter == 0 && n.Diatonic >= l.Low.Diatonic && n.Diatonic <= l.High.Diatonic)
            && d.Zip(d.Skip(1), (a, b) => Math.Abs(b - a)).All(m => (m >= 1 && m <= l.MaxMove) || (m == 0 && l.AllowSame));
    }
}

/// <summary>What a played key did to the phrase being answered.</summary>
public abstract record EarAnswer
{
    /// <summary>Not answering now: the phrase is playing or has not been heard, or no phrase is open.</summary>
    public sealed record Ignored : EarAnswer;

    /// <summary>The phrase's next note: <paramref name="Count"/> of its notes are played right so far.</summary>
    public sealed record Progress(int Count) : EarAnswer;

    /// <summary>Not the next note: a miss, and the answer starts again from the first note.</summary>
    public sealed record Wrong(int Played) : EarAnswer;

    /// <summary>The whole phrase in order; <paramref name="LevelChange"/> is +1, −1 or 0.</summary>
    public sealed record Right(EarPhrase Phrase, long ResponseMs, bool FirstTry, int LevelChange) : EarAnswer;
}

/// <summary>A finished Play it back set as saved per profile (docs/ux.md "Play it back").</summary>
public sealed record EarRecord(string Id, DateTimeOffset FinishedAt, int Answered, int RightFirstTry, int Replays, long? MedianMs, int StartLevel, int EndLevel);

/// <summary>
/// One Play it back set (docs/ux.md "Play it back"): ten phrases graded by pitch sequence, adapting the level.
/// Deterministic for a given <see cref="Random"/>; times are the caller's clock in ms. The caller plays each phrase and
/// calls <see cref="Listened"/> once it has finished playing; keys before then are ignored.
/// </summary>
public sealed class EarDrill
{
    public const int Phrases = 10;
    public const int StreakUp = 3;
    public const int Recent = 4;
    public const int MissesDown = 2;

    /// <summary>A missed phrase comes back within this many phrases after it.</summary>
    public const int ComeBackWithin = 3;

    /// <summary>Quarter notes at 90 bpm.</summary>
    public const double BeatMs = 60_000.0 / 90;

    private readonly Random _random;
    private readonly int _phrases;
    private int _shown;
    private string? _previous;
    private bool _missedThis;
    private bool _freeReplay;
    private long _listenedAtMs;
    private readonly List<long> _times = [];
    private readonly List<bool> _outcomes = [];

    // Missed phrases still to come back, by label, with the first and the last phrase number they may be shown as.
    private readonly Dictionary<string, (EarPhrase Phrase, int From, int Due)> _owed = [];

    public EarDrill(int startLevel = 1, Random? random = null, int phrases = Phrases)
    {
        StartLevel = Math.Clamp(startLevel, 1, EarLevels.Max);
        Level = StartLevel;
        _random = random ?? new Random();
        _phrases = phrases;
    }

    public int StartLevel { get; }

    public int Level { get; private set; }

    /// <summary>The phrase open now; null before the first, between answers and after the set.</summary>
    public EarPhrase? Phrase { get; private set; }

    /// <summary>The open phrase has been heard to its end and can be answered.</summary>
    public bool Answering { get; private set; }

    /// <summary>The notes of the open phrase are shown (Show notes).</summary>
    public bool NotesShown { get; private set; }

    /// <summary>Notes of the open phrase played right so far, in order.</summary>
    public int Count { get; private set; }

    /// <summary>How many phrases have been given (the first is 1).</summary>
    public int Shown => _shown;

    public int Answered { get; private set; }

    public int RightFirstTry { get; private set; }

    public int Replays { get; private set; }

    /// <summary>Phrases in a row right at the first try since the level last changed.</summary>
    public int Streak => _outcomes.AsEnumerable().Reverse().TakeWhile(o => o).Count();

    public bool IsOver => Answered >= _phrases;

    /// <summary>The next phrase to play; null once the set has all its phrases.</summary>
    public EarPhrase? Next()
    {
        if (IsOver)
        {
            Phrase = null;
            return null;
        }

        _shown++;
        var due = _owed.Values.Where(o => o.From <= _shown && o.Phrase.Label != _previous).OrderBy(o => o.Due).Select(o => o.Phrase).FirstOrDefault();
        var p = due ?? Choose();
        _owed.Remove(p.Label);
        Phrase = p;
        _previous = p.Label;
        Answering = false;
        NotesShown = false;
        _missedThis = false;
        _freeReplay = false;
        Count = 0;
        return p;
    }

    private EarPhrase Choose()
    {
        for (var i = 0; i < 100; i++)
        {
            var p = EarLevels.Phrase(Level, _random);
            if (p.Label != _previous)
            {
                return p;
            }
        }

        throw new InvalidOperationException($"No new phrase at level {Level}.");
    }

    /// <summary>The phrase has finished playing at <paramref name="nowMs"/>: the answer starts, and its time counts from now.</summary>
    public void Listened(long nowMs)
    {
        if (Phrase is null)
        {
            return;
        }

        Answering = true;
        _listenedAtMs = nowMs;
    }

    /// <summary>
    /// The phrase stopped before its end (the app went to the background): it is not answering until it is heard again,
    /// and the Replay that plays it again is not counted.
    /// </summary>
    public void Interrupted()
    {
        if (Phrase is null || Answering)
        {
            return;
        }

        _freeReplay = true;
        Count = 0;
    }

    /// <summary>Replay: the phrase plays again and the answer starts again from the first note; not a miss.</summary>
    public void Replay()
    {
        if (Phrase is null)
        {
            return;
        }

        if (_freeReplay)
        {
            _freeReplay = false;
        }
        else
        {
            Replays++;
        }

        Answering = false;
        Count = 0;
    }

    /// <summary>Show notes: the phrase is shown until it is played right, and counts as a miss.</summary>
    public void ShowNotes()
    {
        if (Phrase is null)
        {
            return;
        }

        NotesShown = true;
        _missedThis = true;
    }

    /// <summary>A key went down at <paramref name="nowMs"/>.</summary>
    public EarAnswer Played(int pitch, long nowMs)
    {
        if (Phrase is not { } p || !Answering)
        {
            return new EarAnswer.Ignored();
        }

        if (pitch != p.Pitches[Count])
        {
            _missedThis = true;
            Count = 0;
            return new EarAnswer.Wrong(pitch);
        }

        Count++;
        return Count < p.Pitches.Count ? new EarAnswer.Progress(Count) : Answer(p, nowMs);
    }

    private EarAnswer.Right Answer(EarPhrase p, long nowMs)
    {
        Phrase = null;
        Answering = false;
        Answered++;
        var ms = Math.Max(0, nowMs - _listenedAtMs);
        _times.Add(ms);
        var first = !_missedThis;
        if (first)
        {
            RightFirstTry++;
        }
        else
        {
            // Not the very next phrase (never the one before), and at the latest the third after it.
            _owed[p.Label] = (p, _shown + 2 + _random.Next(ComeBackWithin - 1), _shown + ComeBackWithin);
        }

        _outcomes.Add(first);
        var change = Streak >= StreakUp && Level < EarLevels.Max ? 1
            : _outcomes.TakeLast(Recent).Count(o => !o) >= MissesDown && Level > 1 ? -1
            : 0;
        if (change != 0)
        {
            Level += change;
            _outcomes.Clear();
        }

        return new EarAnswer.Right(p, ms, first, change);
    }

    /// <summary>The set as saved; a phrase still open does not count.</summary>
    public EarRecord Record(DateTimeOffset finishedAt, string? id = null) =>
        new(id ?? Guid.NewGuid().ToString("N"), finishedAt, Answered, RightFirstTry, Replays, NoteDrill.Median(_times), StartLevel, Level);
}
