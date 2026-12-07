using System.Globalization;
using System.Text.Json;
using System.Xml.Linq;

namespace PianoCoach.Score;

public enum Hands { Both, Right, Left }

/// <summary>An expected event (R1, or R8 for MusicXML) plus the note ids that draw it.</summary>
public sealed record ExpectedEvent(
    double Quarter,
    int Measure,
    double Beat,
    IReadOnlyList<int> Pitches,
    IReadOnlyList<string> NoteIds,
    int Occurrence = 1,
    IReadOnlyList<int>? Graces = null,
    IReadOnlyList<int>? Ornaments = null,
    bool Arpeggio = false);

/// <summary>One sounding note for demo playback (tied notes merged into one); <paramref name="Velocity"/> from the written dynamics.</summary>
public sealed record PlaybackNote(double OnMs, double OffMs, int Pitch, int Staff, IReadOnlyList<string> NoteIds, int Velocity = PlaybackNote.UnmarkedVelocity)
{
    /// <summary>Velocity of a note whose dynamics are unknown (no MusicXML).</summary>
    public const int UnmarkedVelocity = 90;
}

/// <summary>The sustain pedal goes down or comes up at <paramref name="AtMs"/> (score tempo).</summary>
public sealed record PedalMark(double AtMs, bool Down);

/// <summary>Verovio's view of a score: timemap + MEI + note pitches, from which R1 events are derived.</summary>
/// <summary>A played measure starting at <paramref name="OnMs"/> (score tempo); <paramref name="MeasureId"/> is its drawn id.</summary>
public sealed record MeasureMark(double OnMs, string MeasureId, double EndMs);

public sealed class ScoreTimeline
{
    private readonly List<TimemapEntry> _entries;
    private readonly Dictionary<string, int> _staffOf;
    private readonly Dictionary<string, int> _measureNumber;
    private readonly Dictionary<string, string> _tieStartToEnd;
    private readonly HashSet<string> _tieEnds;
    private readonly Func<string, int> _pitchOf;

    private ScoreTimeline(List<TimemapEntry> entries, XDocument mei, Func<string, int> pitchOf, PerformanceScore? performance)
    {
        Performance = performance;
        _entries = entries;
        // Resolved now, while the toolkit still holds this score: later loads replace the toolkit's document.
        var pitches = new Dictionary<string, int>();
        foreach (var id in entries.SelectMany(e => e.On ?? []))
        {
            if (!pitches.ContainsKey(id))
            {
                pitches[id] = pitchOf(id);
            }
        }

        _pitchOf = id => pitches[id];
        _staffOf = [];
        _measureNumber = [];
        _tieStartToEnd = [];
        _tieEnds = [];

        _measureIndex = [];
        var measureIds = new List<string>();
        foreach (var measure in mei.Descendants(Mei + "measure"))
        {
            var id = XmlId(measure);
            if (id is null)
            {
                continue;
            }

            _measureIndex[id] = measureIds.Count;
            measureIds.Add(id);
            if (int.TryParse((string?)measure.Attribute("n"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var n))
            {
                _measureNumber[id] = n;
            }
        }

        MeasureIds = measureIds;
        _staffOrder = [.. mei.Descendants(Mei + "scoreDef").Take(1).Descendants(Mei + "staffDef")
            .Select(s => int.TryParse((string?)s.Attribute("n"), out var n) ? n : 0)];
        // A cross-staff note (or chord) is written in its voice's <staff>, with @staff naming the staff it is drawn on,
        // which is the staff MusicXML gives it.
        foreach (var note in mei.Descendants(Mei + "note"))
        {
            var id = XmlId(note);
            var staff = (string?)note.Attribute("staff")
                ?? (string?)note.Ancestors(Mei + "chord").FirstOrDefault()?.Attribute("staff")
                ?? (string?)note.Ancestors(Mei + "staff").FirstOrDefault()?.Attribute("n");
            if (id is not null && int.TryParse(staff, out var s))
            {
                _staffOf[id] = s;
            }

            if (id is not null && IsMeiGrace(note))
            {
                _graceIds.Add(id);
            }
        }
        foreach (var tie in mei.Descendants(Mei + "tie"))
        {
            var start = ((string?)tie.Attribute("startid"))?.TrimStart('#');
            var end = ((string?)tie.Attribute("endid"))?.TrimStart('#');
            if (end is null)
            {
                continue;
            }

            _tieEnds.Add(end);
            if (start is not null)
            {
                _tieStartToEnd[start] = end;
            }
        }
        Tempo = performance?.Tempo ?? entries.Select(e => e.Tempo).FirstOrDefault(t => t is not null) ?? 120;
    }

    private readonly Dictionary<string, int> _measureIndex;
    private readonly HashSet<string> _graceIds = [];

    /// <summary>A grace note in Verovio's MEI: its own @grace, or that of its chord or grace group.</summary>
    public static bool IsMeiGrace(XElement note) =>
        note.AncestorsAndSelf().Any(e => e.Name.LocalName == "graceGrp" || e.Attribute("grace") is not null);
    private readonly List<int> _staffOrder;

    /// <summary>The R8 reading of the MusicXML, or null when the score is not <c>score-partwise</c> (then R1 applies).</summary>
    public PerformanceScore? Performance { get; }

    /// <summary>Verovio measure ids in written order (index = written measure element).</summary>
    public IReadOnlyList<string> MeasureIds { get; }

    /// <summary>The score's tempo map (R8.7); one entry at <see cref="Tempo"/> without MusicXML.</summary>
    public IReadOnlyList<TempoChange> TempoMap => Performance?.TempoMap ?? [new TempoChange(0, Tempo)];

    private static readonly XNamespace Mei = "http://www.music-encoding.org/ns/mei";
    private static readonly XNamespace Xml = XNamespace.Xml;
    private static string? XmlId(XElement e) => (string?)e.Attribute(Xml + "id");

    public double Tempo { get; }

    /// <param name="timemapJson">Verovio renderToTimemap with includeMeasures=true, includeRests=false.</param>
    /// <param name="meiXml">Verovio getMEI output.</param>
    /// <param name="pitchOf">Note id → MIDI pitch (Verovio getMIDIValuesForElement).</param>
    /// <param name="musicXml">The MusicXML Verovio loaded; when it is <c>score-partwise</c>, events follow R8.</param>
    public static ScoreTimeline Parse(string timemapJson, string meiXml, Func<string, int> pitchOf, string? musicXml = null)
    {
        var performance = musicXml is null ? null : PerformanceScore.TryParse(musicXml);
        using var doc = JsonDocument.Parse(timemapJson);
        var entries = doc.RootElement.EnumerateArray().Select(e => new TimemapEntry
        {
            Qstamp = e.TryGetProperty("qstamp", out var q) ? q.GetDouble() : 0,
            Tstamp = e.TryGetProperty("tstamp", out var t) ? t.GetDouble() : 0,
            Tempo = e.TryGetProperty("tempo", out var tempo) ? tempo.GetDouble() : null,
            MeasureOn = e.TryGetProperty("measureOn", out var m) ? m.GetString() : null,
            On = e.TryGetProperty("on", out var on) ? [.. on.EnumerateArray().Select(x => x.GetString()!)] : null,
            Off = e.TryGetProperty("off", out var off) ? [.. off.EnumerateArray().Select(x => x.GetString()!)] : null,
        }).ToList();
        return new ScoreTimeline(entries, XDocument.Parse(meiXml), pitchOf, performance);
    }

    /// <summary>Rule R8 for MusicXML (performance order), else rule R1.</summary>
    public IReadOnlyList<ExpectedEvent> ExpectedEvents(Hands hands) => Performance is { } p ? PerformanceEvents(p, hands) : WrittenEvents(hands);

    /// <summary>Verovio staff number of the piano part's staff <paramref name="local"/> (1 or 2), or 0 if unknown.</summary>
    private int VerovioStaff(PerformanceScore p, int local)
    {
        var before = p.PartStaves.Take(p.PianoPart).Sum();
        return p.PartStaves.Sum() == _staffOrder.Count && before + local - 1 < _staffOrder.Count ? _staffOrder[before + local - 1] : 0;
    }

    private List<ExpectedEvent> PerformanceEvents(PerformanceScore p, Hands hands)
    {
        // Drawn notes by (written measure, quarter offset in it, staff, pitch); Verovio does not expand repeats.
        var drawn = new Dictionary<(int, long, int), List<(int Staff, string Id, int Seq)>>();
        var seq = 0;
        var index = -1;
        double start = 0;
        foreach (var entry in _entries.OrderBy(e => e.Qstamp))
        {
            if (entry.MeasureOn is not null)
            {
                index = _measureIndex.GetValueOrDefault(entry.MeasureOn, -1);
                start = entry.Qstamp;
            }

            foreach (var id in entry.On ?? [])
            {
                // Written events are principal notes (their grace notes are listed with them), so a drawn grace note
                // never stands for one, even of the same pitch.
                if (_tieEnds.Contains(id) || _graceIds.Contains(id))
                {
                    continue;
                }

                var key = (index, OffsetKey(entry.Qstamp - start), _pitchOf(id));
                if (!drawn.TryGetValue(key, out var ids))
                {
                    drawn[key] = ids = [];
                }

                ids.Add((_staffOf.GetValueOrDefault(id), id, seq++));
            }
        }

        var staffKnown = VerovioStaff(p, 1) != 0;
        var events = p.Events(hands);
        var exact = events.Select(e =>
        {
            var staves = e.Staves.Select(s => VerovioStaff(p, s)).ToHashSet();
            var found = e.Pitches.ToDictionary(pitch => pitch, pitch => (drawn.GetValueOrDefault((e.MeasureIndex, OffsetKey(e.Offset), pitch)) ?? [])
                .Where(d => !staffKnown || staves.Contains(d.Staff))
                .ToList());
            return (Staves: staves, Found: found);
        }).ToList();
        var used = exact.SelectMany(x => x.Found.Values).SelectMany(l => l).Select(d => d.Id).ToHashSet();

        // Verovio plays on-beat grace notes before their principal, so the principal's timemap onset can come a little
        // later than its written offset: take the nearest unused drawn note of that pitch up to half a quarter later (or
        // 1/32 earlier, for written durations that do not quite add up, as in irregular cadenza runs), or, after grace
        // notes (which Verovio may play for longer, past the other hand's next notes), up to the next written onset of that
        // pitch in the measure. Each written note gets its fallback once, in written order, and reserves it; repeat
        // occurrences reuse it.
        var late = OffsetKey(0.5);
        var early = OffsetKey(1.0 / 32);
        var fallback = new Dictionary<(int, long, int, string), List<(int Staff, string Id, int Seq)>>();
        var writtenOrder = Enumerable.Range(0, events.Count).OrderBy(i => events[i].MeasureIndex).ThenBy(i => OffsetKey(events[i].Offset)).ThenBy(i => i).ToList();
        for (var n = 0; n < writtenOrder.Count; n++)
        {
            var i = writtenOrder[n];
            var e = events[i];
            var staffKey = string.Join(',', exact[i].Staves.Order());
            var offset = OffsetKey(e.Offset);

            foreach (var pitch in exact[i].Found.Where(kv => kv.Value.Count == 0).Select(kv => kv.Key))
            {
                var key = (e.MeasureIndex, offset, pitch, staffKey);
                if (fallback.ContainsKey(key))
                {
                    continue;
                }

                var limit = offset + late;
                if (e.Graces.Count > 0)
                {
                    var next = writtenOrder.Skip(n + 1).Select(j => events[j]).TakeWhile(x => x.MeasureIndex == e.MeasureIndex)
                        .FirstOrDefault(x => OffsetKey(x.Offset) > offset && x.Pitches.Contains(pitch));
                    limit = Math.Max(limit, next is null ? offset + OffsetKey(4) : OffsetKey(next.Offset) - 1);
                }

                var pick = drawn.Where(d => d.Key.Item1 == e.MeasureIndex && d.Key.Item3 == pitch
                        && d.Key.Item2 >= offset - early && d.Key.Item2 <= limit)
                    .OrderBy(d => Math.Abs(d.Key.Item2 - offset))
                    .Select(d => d.Value.Where(x => !used.Contains(x.Id) && (!staffKnown || exact[i].Staves.Contains(x.Staff)))
                        .GroupBy(x => x.Staff).Select(g => g.MinBy(x => x.Seq)).ToList())
                    .FirstOrDefault(l => l.Count > 0) ?? [];
                used.UnionWith(pick.Select(x => x.Id));
                fallback[key] = pick;
            }
        }

        return [.. events.Select((e, i) =>
        {
            var staffKey = string.Join(',', exact[i].Staves.Order());
            var ids = exact[i].Found.SelectMany(kv => kv.Value.Count > 0
                    ? kv.Value
                    : fallback[(e.MeasureIndex, OffsetKey(e.Offset), kv.Key, staffKey)])
                .OrderBy(d => d.Seq)
                .Select(d => d.Id)
                .ToList();
            return new ExpectedEvent(e.Quarter, e.Measure, e.Beat, e.Pitches, ids, e.Occurrence, e.Graces, e.Ornaments, e.Arpeggio);
        })];
    }

    /// <summary>Length in quarters of the played measure holding the first event of a section (count-in, R6.3).</summary>
    public double MeasureQuarters(int number, int occurrence) =>
        Performance?.Measures.FirstOrDefault(m => m.Measure == number && m.Occurrence == occurrence)?.Length ?? MeasureQuarters(number);

    /// <summary>
    /// The played measures in performance order (R8.5) with their start quarter and length; a score without performance
    /// order plays each written measure once.
    /// </summary>
    public IReadOnlyList<MeasurePlay> PlayedMeasures()
    {
        if (Performance is { } p)
        {
            return p.Measures;
        }

        var starts = _entries.Where(e => e.MeasureOn is not null).OrderBy(e => e.Qstamp).ToList();
        var end = _entries.Count == 0 ? 0 : _entries.Max(e => e.Qstamp);
        var result = new List<MeasurePlay>();
        for (var i = 0; i < starts.Count; i++)
        {
            var number = _measureNumber.TryGetValue(starts[i].MeasureOn!, out var n) ? n : 0;
            result.Add(new MeasurePlay(number, 1, starts[i].Qstamp, (i + 1 < starts.Count ? starts[i + 1].Qstamp : end) - starts[i].Qstamp, i));
        }

        return result;
    }

    /// <summary>
    /// Listen (P2, R7): the performance milliseconds from the start of played measure <paramref name="from"/> to the end
    /// of played measure <paramref name="to"/> at or after it, on the clock of <see cref="PerformancePlaybackNotes"/>;
    /// null if either is not played.
    /// </summary>
    public (double FromMs, double ToMs)? PlayedSpanMs((int Measure, int Occurrence) from, (int Measure, int Occurrence) to)
    {
        var played = PlayedMeasures();
        var i = played.ToList().FindIndex(m => (m.Measure, m.Occurrence) == from);
        var j = i < 0 ? -1 : played.ToList().FindIndex(i, m => (m.Measure, m.Occurrence) == to);
        if (j < 0)
        {
            return null;
        }
        if (Performance is { } p)
        {
            return (QuarterToMs(p.TempoMap, played[i].Quarter), QuarterToMs(p.TempoMap, played[j].Quarter + played[j].Length));
        }

        // Without performance order the marks are the same drawn measures in the same order.
        var marks = PerformanceMeasureMarks();
        return j < marks.Count ? (marks[i].OnMs, marks[j].EndMs) : null;
    }

    private static long OffsetKey(double quarters) => (long)Math.Round(quarters * 10000);

    private List<ExpectedEvent> WrittenEvents(Hands hands)
    {
        var result = new List<ExpectedEvent>();
        string? measureId = null;
        double measureStart = 0;
        foreach (var entry in _entries.OrderBy(e => e.Qstamp))
        {
            if (entry.MeasureOn is not null)
            {
                measureId = entry.MeasureOn;
                measureStart = entry.Qstamp;
            }
            if (entry.On is not { Count: > 0 })
            {
                continue;
            }

            var ids = entry.On
                .Where(id => !_tieEnds.Contains(id) && InHands(id, hands))
                .ToList();
            if (ids.Count == 0)
            {
                continue;
            }

            var pitches = ids.Select(_pitchOf).Distinct().Order().ToList();
            var measure = measureId is not null && _measureNumber.TryGetValue(measureId, out var n) ? n : 0;
            result.Add(new ExpectedEvent(entry.Qstamp, measure, entry.Qstamp - measureStart + 1, pitches, ids));
        }
        return result;
    }

    /// <summary>Length of measure <paramref name="number"/> in quarter notes (0 if it is not in the score).</summary>
    public double MeasureQuarters(int number)
    {
        var starts = _entries.Where(e => e.MeasureOn is not null).OrderBy(e => e.Qstamp).ToList();
        var end = _entries.Count == 0 ? 0 : _entries.Max(e => e.Qstamp);
        for (var i = 0; i < starts.Count; i++)
        {
            if (_measureNumber.TryGetValue(starts[i].MeasureOn!, out var n) && n == number)
            {
                return (i + 1 < starts.Count ? starts[i + 1].Qstamp : end) - starts[i].Qstamp;
            }
        }
        return 0;
    }

    private bool InHands(string id, Hands hands)
    {
        var staff = _staffOf.GetValueOrDefault(id);
        return hands switch
        {
            Hands.Right => staff == 1,
            Hands.Left => staff == 2,
            _ => staff is 1 or 2,
        };
    }

    /// <summary>All notes of both staves for demo playback; a tie chain sounds once until its last note ends.</summary>
    public IReadOnlyList<PlaybackNote> PlaybackNotes()
    {
        var onAt = new Dictionary<string, double>();
        var offAt = new Dictionary<string, double>();
        foreach (var e in _entries)
        {
            foreach (var id in e.On ?? [])
            {
                onAt[id] = e.Tstamp;
            }

            foreach (var id in e.Off ?? [])
            {
                offAt[id] = e.Tstamp;
            }
        }
        var lastTime = _entries.Count == 0 ? 0 : _entries.Max(e => e.Tstamp);
        var notes = new List<PlaybackNote>();
        foreach (var (id, on) in onAt)
        {
            if (_tieEnds.Contains(id))
            {
                continue;
            }

            var chain = new List<string> { id };
            var last = id;
            while (_tieStartToEnd.TryGetValue(last, out var next) && chain.Count < 64)
            {
                chain.Add(next);
                last = next;
            }
            var off = offAt.TryGetValue(last, out var o) ? o : lastTime;
            notes.Add(new PlaybackNote(on, off, _pitchOf(id), _staffOf.GetValueOrDefault(id), chain));
        }
        return [.. notes.OrderBy(n => n.OnMs).ThenBy(n => n.Pitch)];
    }

    /// <summary>
    /// Demo notes in performance order (R8.3, R8.7): each played measure sounds its written notes, timed by the score's
    /// tempo map. Only the piano part sounds; <see cref="PlaybackNote.Staff"/> is its staff (1 = right, 2 = left).
    /// Without MusicXML this is <see cref="PlaybackNotes"/>.
    /// </summary>
    public IReadOnlyList<PlaybackNote> PerformancePlaybackNotes()
    {
        if (Performance is not { } p)
        {
            return PlaybackNotes();
        }

        var ordered = _entries.OrderBy(e => e.Qstamp).ToList();
        var measureStart = new Dictionary<int, double>();
        var onQ = new Dictionary<string, (double Q, int Measure)>();
        var offQ = new Dictionary<string, double>();
        var index = -1;
        foreach (var e in ordered)
        {
            if (e.MeasureOn is not null && _measureIndex.TryGetValue(e.MeasureOn, out var mi))
            {
                index = mi;
                measureStart.TryAdd(mi, e.Qstamp);
            }

            foreach (var id in e.On ?? [])
            {
                onQ.TryAdd(id, (e.Qstamp, index));
            }

            foreach (var id in e.Off ?? [])
            {
                offQ.TryAdd(id, e.Qstamp);
            }
        }

        // The timemap is already in performance order, so each note is measured within its first pass and a chain's
        // end is counted in written measures from its start (R8.5 lengths).
        var lengthOf = new Dictionary<int, double>();
        foreach (var m in p.Measures)
        {
            lengthOf.TryAdd(m.Index, m.Length);
        }

        var lastQ = ordered.Count == 0 ? 0 : ordered[^1].Qstamp;
        var before = p.PartStaves.Take(p.PianoPart).Sum();
        var known = p.PartStaves.Sum() == _staffOrder.Count;
        int LocalStaff(string id)
        {
            var staff = _staffOf.GetValueOrDefault(id);
            if (!known)
            {
                return staff;
            }

            var position = _staffOrder.IndexOf(staff) - before;
            return position >= 0 && position < p.PartStaves[p.PianoPart] ? position + 1 : 0;
        }

        // Written notes by measure: onset and end (of the whole tie chain) in quarters from the measure start. A note a
        // tie carries in from another measure is kept apart with the measure of its tie start: it sounds on its own only
        // when that measure is not the one played just before (a jump or repeat skipped the start of the tie).
        // Two ties can end on the same note (Clair de lune has them); the first tie start is kept.
        var tieStartOf = new Dictionary<string, string>();
        foreach (var (start, end) in _tieStartToEnd)
        {
            tieStartOf.TryAdd(end, start);
        }
        var byMeasure = new Dictionary<int, List<(double Offset, double End, int Pitch, int Staff, List<string> Ids)>>();
        var carried = new Dictionary<int, List<(double Offset, double End, int Pitch, int Staff, List<string> Ids, int From)>>();
        foreach (var (id, (q, measure)) in onQ)
        {
            var staff = LocalStaff(id);
            if (measure < 0 || staff == 0)
            {
                continue;
            }

            var tieFrom = -1;
            if (_tieEnds.Contains(id))
            {
                if (!tieStartOf.TryGetValue(id, out var tieStart) || !onQ.TryGetValue(tieStart, out var startAt) || startAt.Measure == measure)
                {
                    continue;
                }

                tieFrom = startAt.Measure;
            }

            var chain = new List<string> { id };
            var last = id;
            while (_tieStartToEnd.TryGetValue(last, out var next) && chain.Count < 64)
            {
                chain.Add(next);
                last = next;
            }

            var from = measureStart.GetValueOrDefault(measure, q);
            var end = (offQ.TryGetValue(last, out var o) ? o : lastQ) - from;
            if (last != id && onQ.TryGetValue(last, out var tail) && tail.Measure > measure && measureStart.TryGetValue(tail.Measure, out var tailFrom))
            {
                end = offQ.GetValueOrDefault(last, tailFrom) - tailFrom;
                for (var i = measure; i < tail.Measure; i++)
                {
                    end += lengthOf.GetValueOrDefault(i);
                }
            }

            if (tieFrom >= 0)
            {
                if (!carried.TryGetValue(measure, out var tails))
                {
                    carried[measure] = tails = [];
                }

                tails.Add((q - from, Math.Max(q - from, end), _pitchOf(id), staff, chain, tieFrom));
                continue;
            }

            if (!byMeasure.TryGetValue(measure, out var list))
            {
                byMeasure[measure] = list = [];
            }

            list.Add((q - from, Math.Max(q - from, end), _pitchOf(id), staff, chain));
        }

        // Each played measure sounds its notes once. A tie into the next written measure holds only while that measure
        // is also played next; after a repeat or jump it ends with its own measure, so every occurrence is struck again.
        var notes = new List<PlaybackNote>();
        for (var k = 0; k < p.Measures.Count; k++)
        {
            var m = p.Measures[k];
            var previous = k == 0 ? -1 : p.Measures[k - 1].Index;
            var sounding = (byMeasure.GetValueOrDefault(m.Index) ?? [])
                .Concat((carried.GetValueOrDefault(m.Index) ?? []).Where(t => t.From != previous).Select(t => (t.Offset, t.End, t.Pitch, t.Staff, t.Ids)));
            foreach (var n in sounding)
            {
                var covered = m.Length;
                for (var j = k; n.End > covered + 1e-9 && j + 1 < p.Measures.Count && p.Measures[j + 1].Index == p.Measures[j].Index + 1; j++)
                {
                    covered += p.Measures[j + 1].Length;
                }

                var on = m.Quarter + n.Offset;
                var off = m.Quarter + Math.Min(n.End, covered);
                // Articulations shape the demo only: a staccato sounds shorter, an accent louder (never graded).
                var (length, boost) = p.Articulation(m.Index, n.Offset, n.Staff, n.Pitch);
                if (length < 1 && n.Ids.Count == 1)
                {
                    off = on + ((off - on) * length);
                }

                var velocity = Math.Clamp(p.Velocity(on) + boost, 1, 127);
                notes.Add(new PlaybackNote(QuarterToMs(p.TempoMap, on), QuarterToMs(p.TempoMap, off), n.Pitch, n.Staff, n.Ids, velocity));
            }
        }

        return [.. notes.OrderBy(n => n.OnMs).ThenBy(n => n.Pitch)];
    }

    /// <summary>The written sustain pedal in performance order (score tempo), for the demo only; none without MusicXML.</summary>
    public IReadOnlyList<PedalMark> PerformancePedals() =>
        Performance is { } p ? [.. p.Pedals.Select(c => new PedalMark(QuarterToMs(p.TempoMap, c.Quarter), c.Down))] : [];

    /// <summary>
    /// Start of each played measure for the demo to follow (R8.5, R8.11), rests included: performance order with the
    /// tempo map, or the drawn order without MusicXML. <see cref="MeasureMark.MeasureId"/> is the drawn measure id;
    /// <see cref="MeasureMark.EndMs"/> is where the measure ends, so trailing rests stay in the performance span.
    /// </summary>
    public IReadOnlyList<MeasureMark> PerformanceMeasureMarks()
    {
        if (Performance is { } p)
        {
            return [.. p.Measures.Where(m => m.Index < MeasureIds.Count)
                .Select(m => new MeasureMark(QuarterToMs(p.TempoMap, m.Quarter), MeasureIds[m.Index], QuarterToMs(p.TempoMap, m.Quarter + m.Length)))];
        }

        var starts = _entries.Where(e => e.MeasureOn is not null).OrderBy(e => e.Qstamp).ToList();
        var last = _entries.Count == 0 ? 0 : _entries.Max(e => e.Tstamp);
        return [.. starts.Select((e, i) => new MeasureMark(e.Tstamp, e.MeasureOn!, i + 1 < starts.Count ? starts[i + 1].Tstamp : Math.Max(last, e.Tstamp)))];
    }

    /// <summary>Milliseconds from the start to <paramref name="quarter"/> under a tempo map (quarter-note beats).</summary>
    public static double QuarterToMs(IReadOnlyList<TempoChange> map, double quarter)
    {
        double ms = 0;
        for (var i = 0; i < map.Count && map[i].Quarter < quarter; i++)
        {
            var end = i + 1 < map.Count ? Math.Min(map[i + 1].Quarter, quarter) : quarter;
            ms += (end - map[i].Quarter) * 60000 / map[i].Bpm;
        }

        return ms;
    }

    private sealed class TimemapEntry
    {
        public double Qstamp { get; set; }
        public double Tstamp { get; set; }
        public double? Tempo { get; set; }
        public string? MeasureOn { get; set; }
        public List<string>? On { get; set; }
        public List<string>? Off { get; set; }
    }
}
