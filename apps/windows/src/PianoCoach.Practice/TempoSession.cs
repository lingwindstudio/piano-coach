namespace PianoCoach.Practice;

public enum TempoGrade { OnTime, Early, Late, Missed }

/// <summary>What one played note did in tempo mode (R6.5).</summary>
public enum TempoResult { Ignored, Wrong, Match, OnTime, Early, Late }

public sealed record TempoGradeRecord(int Event, int Measure, double Beat, TempoGrade Grade, double? OffsetMs);

public sealed record TempoWrongNote(int Event, int Measure, double Beat, IReadOnlyList<int> Expected, int Played);

public sealed record TempoTiming(int OnTime, int Early, int Late, int Missed, double MeanOffsetMs, double MeanAbsOffsetMs);

public sealed record TempoReport(
    int TotalEvents,
    int CompletedEvents,
    int FirstTryEvents,
    double Accuracy,
    int WrongNoteCount,
    double ElapsedMs,
    bool Finished,
    IReadOnlyList<TempoGradeRecord> Grades,
    TempoTiming Timing,
    IReadOnlyList<TempoWrongNote> WrongNotes,
    IReadOnlyList<MeasureErrors> MeasureErrors,
    IReadOnlyList<int> WrongPerEvent);

/// <summary>
/// Tempo mode over one section, played once (spec/matching-rules.md R6, D7). Song time starts at <see cref="Start"/>,
/// runs only while not paused and stops at the finish; every event is due on the beat grid after the count-in.
/// The single judge of timing (D1). Not thread-safe; call from one thread. Times are in milliseconds of one clock.
/// </summary>
public sealed class TempoSession
{
    public const int MinPercent = 50;
    public const int MaxPercent = 120;
    public const double DefaultMarkedBpm = 120;
    public const double OnTimeMs = 100;
    public const double AcceptMs = 250;
    public const int MaxWrongNoteRecords = 1000;

    private readonly double[] _due;
    private readonly HashSet<int>[] _need;
    private readonly TempoGradeRecord?[] _grades;
    private readonly int[] _wrongPerEvent;
    private readonly SortedDictionary<int, int> _wrongPerMeasure = [];
    private readonly List<TempoWrongNote> _wrong = [];
    private long? _started;
    private long? _pausedAt;
    private long _pausedTotal;
    private double? _finishedAt;

    public TempoSession(IReadOnlyList<PracticeEvent> scoreEvents, Section? section, double markedBpm, int tempoPercent, int countInBeats, IReadOnlyList<TempoPoint>? tempoMap = null, int minPercent = MinPercent)
    {
        ArgumentNullException.ThrowIfNull(scoreEvents);
        ArgumentOutOfRangeException.ThrowIfLessThan(countInBeats, 0);
        Events = section is null ? [.. scoreEvents] : section.Select(scoreEvents);
        if (Events.Count == 0)
        {
            throw new ArgumentException("The section has no expected events.", nameof(section));
        }

        Section = section;
        MarkedBpm = markedBpm > 0 ? markedBpm : DefaultMarkedBpm;
        TempoPercent = Math.Clamp(tempoPercent, Math.Min(minPercent, MinPercent), MaxPercent); // a ladder step may be below 50 (R11.1)
        CountInBeats = countInBeats;
        _map = ClickTrack.Map(tempoMap, MarkedBpm);
        var p = TempoPercent / 100.0;
        var first = Events[0].Quarter;
        StartBpm = BpmAt(first);
        BeatMs = 60000 / (StartBpm * p);
        var baseMs = MapMs(first);
        _due = [.. Events.Select(e => (CountInBeats * BeatMs) + ((MapMs(e.Quarter) - baseMs) / p))];
        _need = [.. Events.Select(e => new HashSet<int>(e.Pitches))];
        _firstOffset = new double?[Events.Count];
        _grades = new TempoGradeRecord?[Events.Count];
        _wrongPerEvent = new int[Events.Count];
    }

    /// <summary>Earliest a grace note before its event is ignored (R8.9).</summary>
    public const double GraceLeadMs = 500;

    private readonly TempoPoint[] _map;
    private readonly double?[] _firstOffset;

    private double BpmAt(double quarter) => ClickTrack.BpmAt(_map, quarter);

    private double MapMs(double quarter) => ClickTrack.MapMs(_map, quarter);

    /// <summary>The tempo map used for timing (R8.7).</summary>
    public IReadOnlyList<TempoPoint> TempoMap => _map;

    /// <summary>Score tempo at the section start (count-in and metronome beat, R8.9).</summary>
    public double StartBpm { get; }

    /// <summary>True if the tempo changes within the score (R8.7), so dues follow the tempo map.</summary>
    public bool FollowsTempoMap => _map.Select(t => t.Bpm).Distinct().Skip(1).Any();


    public IReadOnlyList<PracticeEvent> Events { get; }
    public Section? Section { get; }
    public double MarkedBpm { get; }
    public int TempoPercent { get; }
    public double Bpm => MarkedBpm * TempoPercent / 100;
    public double BeatMs { get; }
    public int CountInBeats { get; }

    public bool Started => _started is not null;

    /// <summary>The time passed to <see cref="Start"/>: song time 0, the start of the count-in.</summary>
    public long? StartedAt => _started;
    public bool Paused => _pausedAt is not null;
    public bool Finished => _finishedAt is not null;

    /// <summary>Song time at which event <paramref name="index"/> is due.</summary>
    public double Due(int index) => _due[index];

    public TempoGradeRecord? GradeOf(int index) => _grades[index];

    /// <summary>The grade given most recently (by a played note or a closed window), if any.</summary>
    public TempoGradeRecord? LastGrade { get; private set; }

    /// <summary>Pitches of event <paramref name="index"/> already played (a chord is graded by its latest note).</summary>
    public IEnumerable<int> MatchedPitches(int index) => Events[index].Pitches.Where(p => !_need[index].Contains(p));

    /// <summary>The earliest event not graded yet, or -1 when all are graded.</summary>
    public int NextEvent => Array.FindIndex(_grades, g => g is null);

    /// <summary>Song time (R6.2): 0 before start, frozen while paused and after the finish.</summary>
    public double SongTime(long timeMs)
    {
        if (_started is not { } started)
        {
            return 0;
        }

        if (_finishedAt is { } finished)
        {
            return finished;
        }

        return (_pausedAt ?? timeMs) - started - _pausedTotal;
    }

    public void Start(long timeMs) => _started ??= timeMs;

    public void Pause(long timeMs)
    {
        if (_started is not null && _pausedAt is null)
        {
            _pausedAt = timeMs;
        }
    }

    public void Resume(long timeMs)
    {
        if (_pausedAt is { } since)
        {
            _pausedTotal += timeMs - since;
            _pausedAt = null;
        }
    }

    /// <summary>Grades events whose window has closed as missed (R6.6). Returns true if any was.</summary>
    public bool Update(long timeMs)
    {
        if (_started is null || _finishedAt is not null)
        {
            return false;
        }

        return CloseWindows(SongTime(timeMs));
    }

    /// <summary>Grades one played note (note-on with velocity &gt; 0) at <paramref name="timeMs"/> (R6.5).</summary>
    public TempoResult Play(int pitch, long timeMs)
    {
        if (_started is null || _pausedAt is not null || _finishedAt is not null)
        {
            return TempoResult.Ignored;
        }

        var now = SongTime(timeMs);
        CloseWindows(now);
        if (_finishedAt is not null)
        {
            return TempoResult.Ignored;
        }

        var inWindow = Enumerable.Range(0, _due.Length).Where(i => _due[i] - AcceptMs <= now && now <= _due[i] + AcceptMs).ToList();
        foreach (var i in inWindow)
        {
            if (_grades[i] is null && _need[i].Remove(pitch))
            {
                var offset = now - _due[i];
                _firstOffset[i] ??= offset;
                if (_need[i].Count > 0)
                {
                    return TempoResult.Match;
                }

                if (Events[i].Arpeggio)
                {
                    offset = _firstOffset[i]!.Value;
                }

                var grade = Math.Abs(offset) <= OnTimeMs ? TempoGrade.OnTime : offset < 0 ? TempoGrade.Early : TempoGrade.Late;
                Grade(i, grade, offset, now);
                return grade switch { TempoGrade.OnTime => TempoResult.OnTime, TempoGrade.Early => TempoResult.Early, _ => TempoResult.Late };
            }
        }

        if (inWindow.Any(i => Events[i].Pitches.Contains(pitch)))
        {
            return TempoResult.Ignored;
        }

        for (var i = 0; i < _due.Length; i++)
        {
            if (Events[i].GraceNotes.Contains(pitch) && _due[i] - GraceLeadMs <= now && now <= _due[i] + AcceptMs)
            {
                return TempoResult.Ignored;
            }

            var later = i + 1 < _due.Length ? _due[i + 1] : _due[i];
            if (Events[i].OrnamentNotes.Any(o => Math.Abs(pitch - o) <= PracticeSession.OrnamentRange)
                && _due[i] - AcceptMs <= now && now <= Math.Max(_due[i] + AcceptMs, later))
            {
                return TempoResult.Ignored;
            }
        }

        var nearest = 0;
        for (var i = 1; i < _due.Length; i++)
        {
            if (Math.Abs(_due[i] - now) < Math.Abs(_due[nearest] - now))
            {
                nearest = i;
            }
        }

        var ev = Events[nearest];
        _wrongPerEvent[nearest]++;
        _wrongPerMeasure[ev.Measure] = _wrongPerMeasure.GetValueOrDefault(ev.Measure) + 1;
        if (_wrong.Count < MaxWrongNoteRecords)
        {
            _wrong.Add(new TempoWrongNote(nearest, ev.Measure, ev.Beat, ev.Pitches, pitch));
        }

        return TempoResult.Wrong;
    }

    public TempoReport Report(long timeMs)
    {
        Update(timeMs);
        var graded = _grades.OfType<TempoGradeRecord>().ToList();
        var hit = graded.Where(g => g.Grade != TempoGrade.Missed).ToList();
        var offsets = hit.Select(g => g.OffsetMs!.Value).ToList();
        var firstTry = hit.Count(g => _wrongPerEvent[g.Event] == 0);
        int Count(TempoGrade grade) => graded.Count(g => g.Grade == grade);
        return new TempoReport(
            Events.Count,
            hit.Count,
            firstTry,
            hit.Count == 0 ? 1.0 : (double)firstTry / hit.Count,
            _wrongPerEvent.Sum(),
            SongTime(timeMs),
            Finished,
            graded,
            new TempoTiming(
                Count(TempoGrade.OnTime), Count(TempoGrade.Early), Count(TempoGrade.Late), Count(TempoGrade.Missed),
                offsets.Count == 0 ? 0 : offsets.Average(),
                offsets.Count == 0 ? 0 : offsets.Average(Math.Abs)),
            [.. _wrong],
            [.. _wrongPerMeasure.Select(kv => new MeasureErrors(kv.Key, kv.Value))],
            [.. _wrongPerEvent]);
    }

    private bool CloseWindows(double now)
    {
        var closed = false;
        for (var i = 0; i < _due.Length; i++)
        {
            if (_grades[i] is null && _due[i] + AcceptMs < now)
            {
                Grade(i, TempoGrade.Missed, null, _due[i] + AcceptMs);
                closed = true;
            }
        }
        return closed;
    }

    private void Grade(int index, TempoGrade grade, double? offset, double at)
    {
        var ev = Events[index];
        _grades[index] = new TempoGradeRecord(index, ev.Measure, ev.Beat, grade, offset);
        LastGrade = _grades[index];
        if (Array.TrueForAll(_grades, g => g is not null))
        {
            _finishedAt = at;
        }
    }
}
