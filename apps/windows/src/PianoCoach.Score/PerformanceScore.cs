using System.Globalization;
using System.Numerics;
using System.Xml;
using System.Xml.Linq;

namespace PianoCoach.Score;

/// <summary>One played measure in performance order (R8.5). <paramref name="Index"/> is the written measure element (0-based).</summary>
public sealed record MeasurePlay(int Measure, int Occurrence, double Quarter, double Length, int Index);

/// <summary>A tempo-map entry (R8.7): <paramref name="Bpm"/> from performance quarter <paramref name="Quarter"/>.</summary>
public sealed record TempoChange(double Quarter, double Bpm);

/// <summary>An R8 expected event before it is linked to drawn notes.</summary>
public sealed record PerformanceEvent(
    double Quarter,
    int Measure,
    int Occurrence,
    double Beat,
    IReadOnlyList<int> Pitches,
    IReadOnlyList<int> Graces,
    IReadOnlyList<int> Ornaments,
    bool Arpeggio,
    int MeasureIndex,
    double Offset,
    IReadOnlyList<int> Staves);

/// <summary>
/// Expected events read straight from a <c>score-partwise</c> MusicXML file in performance order (spec/matching-rules.md
/// R8.1–R8.7): repeats, endings, D.C./D.S./Coda expanded, grace notes and ornaments marked, the score's tempo map.
/// </summary>
public sealed partial class PerformanceScore
{
    public const double DefaultBpm = 120;
    public const int MaxMeasuresPlayed = 100000;

    private static readonly Dictionary<string, int> Steps = new() { ["C"] = 0, ["D"] = 2, ["E"] = 4, ["F"] = 5, ["G"] = 7, ["A"] = 9, ["B"] = 11 };

    private static readonly HashSet<string> OrnamentNames =
    [
        "trill-mark", "mordent", "inverted-mordent", "turn", "delayed-turn", "inverted-turn", "delayed-inverted-turn",
        "vertical-turn", "inverted-vertical-turn", "shake", "haydn",
    ];

    private readonly List<WrittenMeasure> _written;
    private readonly bool _twoStaves;
    private readonly List<(Frac Quarter, int Play, Note Note)> _notes = [];
    private readonly List<Frac> _starts = [];

    private PerformanceScore(List<WrittenMeasure> written, bool twoStaves, int pianoPart, IReadOnlyList<int> partStaves)
    {
        _written = written;
        _twoStaves = twoStaves;
        PianoPart = pianoPart;
        PartStaves = partStaves;
        var order = PerformanceOrder(written);
        var seen = new Dictionary<int, int>();
        var measures = new List<MeasurePlay>();
        var changes = new List<(Frac At, double Bpm)>();
        var expressions = new List<(Frac At, Expression Mark)>();
        var q = Frac.Zero;
        foreach (var i in order)
        {
            var m = written[i];
            seen[i] = seen.GetValueOrDefault(i) + 1;
            _starts.Add(q);
            measures.Add(new MeasurePlay(m.Number, seen[i], q.ToDouble(), m.Length.ToDouble(), i));
            changes.AddRange(m.Tempos.OrderBy(t => t.Offset).ThenBy(t => t.Bpm).Select(t => (q + t.Offset, t.Bpm)));
            foreach (var n in m.Notes)
            {
                _notes.Add((q + n.Offset, measures.Count - 1, n));
            }

            foreach (var e in m.Expressions)
            {
                expressions.Add((q + e.Offset, e));
            }

            q += m.Length;
        }

        (Pedals, _levels, _accents) = Interpret(expressions);

        Measures = measures;
        Tempo = changes.Count > 0 ? changes[0].Bpm : DefaultBpm;
        var map = new List<(Frac At, double Bpm)> { (Frac.Zero, Tempo) };
        foreach (var (at, bpm) in changes)
        {
            if (bpm == map[^1].Bpm)
            {
                continue;
            }

            if (map[^1].At == at)
            {
                map[^1] = (at, bpm);
            }
            else
            {
                map.Add((at, bpm));
            }
        }

        TempoMap = [.. map.Select(t => new TempoChange(t.At.ToDouble(), t.Bpm))];
    }

    /// <summary>The first marked tempo (R6 <c>markedBpm</c>), 120 if none.</summary>
    public double Tempo { get; }

    public IReadOnlyList<TempoChange> TempoMap { get; }

    /// <summary>Played measures in performance order (R8.5).</summary>
    public IReadOnlyList<MeasurePlay> Measures { get; }

    /// <summary>Number of written measures.</summary>
    public int WrittenMeasures => _written.Count;

    /// <summary>0-based index of the piano part among the score's parts (R8.1).</summary>
    public int PianoPart { get; }

    /// <summary>Staff count of each part, in order.</summary>
    public IReadOnlyList<int> PartStaves { get; }

    /// <summary>True if any measure is played more than once (repeats or jumps).</summary>
    public bool HasRepeats => Measures.Any(m => m.Occurrence > 1);

    /// <summary>Reads <paramref name="musicXml"/>; null if it is not <c>score-partwise</c> or has no measures.</summary>
    /// <exception cref="UnsupportedScoreException">Its repeats or jumps cannot be expanded unambiguously (R8.3).</exception>
    public static PerformanceScore? TryParse(string musicXml)
    {
        XElement root;
        try
        {
            using var reader = XmlReader.Create(new StringReader(musicXml), new XmlReaderSettings { DtdProcessing = DtdProcessing.Ignore, XmlResolver = null });
            root = XDocument.Load(reader).Root!;
        }
        catch (XmlException)
        {
            return null;
        }

        if (root.Name.LocalName != "score-partwise")
        {
            return null;
        }

        var parts = root.Elements().Where(e => e.Name.LocalName == "part").ToList();
        if (parts.Count == 0)
        {
            return null;
        }

        var piano = ChoosePiano(root, parts);
        var written = new List<WrittenMeasure>();
        foreach (var p in parts)
        {
            ReadPart(p, written, p == piano);
        }

        return written.Count == 0 ? null : new PerformanceScore(written, StaffCount(piano) == 2, parts.IndexOf(piano), [.. parts.Select(StaffCount)]);
    }

    /// <summary>R8.4: the expected events of <paramref name="hands"/> in performance order.</summary>
    public IReadOnlyList<PerformanceEvent> Events(Hands hands)
    {
        bool InHands(Note n)
        {
            var hand = _twoStaves ? n.Staff : 1;
            return hands switch { Hands.Right => hand == 1, Hands.Left => hand == 2, _ => hand is 1 or 2 };
        }

        var selected = _notes.Where(t => InHands(t.Note)).ToList();
        var tieEnds = selected.Where(t => t.Note.TieStop && !t.Note.Grace).ToLookup(t => (t.Quarter, t.Note.Staff, t.Note.Midi), t => t.Note);
        var byOnset = new SortedDictionary<Frac, List<(int Play, Note Note)>>();
        foreach (var (pq, play, n) in selected)
        {
            if (!n.Grace && !n.TieStop && !SharesTieEnd(n, tieEnds[(pq, n.Staff, n.Midi)]))
            {
                if (!byOnset.TryGetValue(pq, out var list))
                {
                    byOnset[pq] = list = [];
                }

                list.Add((play, n));
            }
        }

        var onsets = byOnset.Keys.ToList();
        var graces = onsets.Select(_ => new SortedSet<int>()).ToList();
        foreach (var (pq, _, n) in selected)
        {
            if (!n.Grace)
            {
                continue;
            }

            var target = onsets.FindIndex(o => o >= pq);
            if (target >= 0)
            {
                graces[target].Add(n.Midi);
            }
        }

        var result = new List<PerformanceEvent>();
        for (var k = 0; k < onsets.Count; k++)
        {
            var pq = onsets[k];
            var group = byOnset[pq];
            var play = group[0].Play;
            var m = Measures[play];
            var offset = pq - _starts[play];
            result.Add(new PerformanceEvent(
                pq.ToDouble(),
                m.Measure,
                m.Occurrence,
                (offset + Frac.One).ToDouble(),
                [.. group.Select(g => g.Note.Midi).Distinct().Order()],
                [.. graces[k]],
                [.. group.Where(g => g.Note.Ornament).Select(g => g.Note.Midi).Distinct().Order()],
                group.Any(g => g.Note.Arpeggio),
                m.Index,
                offset.ToDouble(),
                [.. group.Select(g => g.Note.Staff).Distinct().Order()]));
        }

        return result;
    }

    // R8.4 shared tie ends: a note of another voice on the same staff, at the same quarter and pitch as a sounding tie end,
    // is part of the held note when it is hidden or drawn on the tie end's notehead: effective x (default-x + relative-x, each 0
    // when absent) within 0.5, so with neither given it is shared.
    private static bool SharesTieEnd(Note n, IEnumerable<Note> tieEnds) =>
        tieEnds.Any(t => t.Voice != n.Voice && (n.Hidden || Math.Abs(t.X - n.X) <= 0.5));

    // ---- Reading (R8.1, R8.2) ----

    private sealed record Note(Frac Offset, int Staff, int Midi, bool Grace, bool TieStop, bool Ornament, bool Arpeggio, string Voice, double X, bool Hidden, double Length = 1, int Boost = 0);

    private static double Attr(XElement e, string name) =>
        double.TryParse((string?)e.Attribute(name), NumberStyles.Float, CultureInfo.InvariantCulture, out var v) ? v : 0;

    private sealed class WrittenMeasure(int number)
    {
        public int Number { get; } = number;
        public Frac Length { get; set; } = Frac.Zero;
        public bool Forward { get; set; }
        public int? Backward { get; set; }
        public IReadOnlyList<int>? EndingStart { get; set; }
        public bool EndingStop { get; set; }
        public string? Segno { get; set; }
        public string? Coda { get; set; }
        public string? ToCoda { get; set; }
        public bool DaCapo { get; set; }
        public string? DalSegno { get; set; }
        public bool Fine { get; set; }
        public List<(Frac Offset, double Bpm)> Tempos { get; } = [];
        public List<Note> Notes { get; } = [];
        public List<Expression> Expressions { get; } = [];
    }

    private static XElement? Child(XElement e, string name) => e.Elements().FirstOrDefault(c => c.Name.LocalName == name);

    private static string? Text(XElement e, string name) => Child(e, name) is { } c && c.Value.Trim() is { Length: > 0 } v ? v : null;

    private static IEnumerable<XElement> Descendants(XElement e, string name) => e.Descendants().Where(d => d.Name.LocalName == name);

    private static int StaffCount(XElement part) =>
        Descendants(part, "staves")
            .Select(s => int.TryParse(s.Value.Trim(), NumberStyles.Integer, CultureInfo.InvariantCulture, out var n) ? n : 1)
            .DefaultIfEmpty(1)
            .Max();

    private static XElement ChoosePiano(XElement root, List<XElement> parts)
    {
        var two = parts.FirstOrDefault(p => StaffCount(p) == 2);
        if (two is not null)
        {
            return two;
        }

        var names = new Dictionary<string, string>();
        foreach (var sp in Descendants(root, "score-part"))
        {
            var label = (Text(sp, "part-name") ?? "").ToLowerInvariant();
            foreach (var snd in Descendants(sp, "instrument-sound"))
            {
                label += " " + snd.Value.ToLowerInvariant();
            }

            names[(string?)sp.Attribute("id") ?? ""] = label;
        }

        return parts.FirstOrDefault(p => names.GetValueOrDefault((string?)p.Attribute("id") ?? "", "").Contains("piano", StringComparison.Ordinal)) ?? parts[0];
    }

    private static void ReadPart(XElement part, List<WrittenMeasure> measures, bool piano)
    {
        var divisions = Frac.One;
        var number = 0;
        var i = 0;
        foreach (var m in part.Elements().Where(c => c.Name.LocalName == "measure"))
        {
            number = int.TryParse((string?)m.Attribute("number"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var n) ? n : number;
            if (i == measures.Count)
            {
                measures.Add(new WrittenMeasure(number));
            }

            var ms = measures[i++];
            var cursor = Frac.Zero;
            var lastOnset = Frac.Zero;
            var longest = Frac.Zero;
            foreach (var c in m.Elements())
            {
                switch (c.Name.LocalName)
                {
                    case "attributes":
                        if (Text(c, "divisions") is { } d && Frac.TryParse(d, out var dv) && dv > Frac.Zero)
                        {
                            divisions = dv;
                        }

                        break;
                    case "backup":
                        cursor -= Duration(c) / divisions;
                        break;
                    case "forward":
                        cursor += Duration(c) / divisions;
                        break;
                    case "direction":
                        foreach (var s in Descendants(c, "sound"))
                        {
                            ReadSound(s, ms, cursor);
                        }

                        if (piano)
                        {
                            var at = cursor + (Duration(c, "offset") / divisions);
                            ms.Expressions.AddRange(ReadDirection(c, at < Frac.Zero ? Frac.Zero : at));
                        }

                        break;
                    case "sound":
                        ReadSound(c, ms, cursor);
                        break;
                    case "barline":
                        ReadBarline(c, ms);
                        break;
                    case "note":
                        var grace = Child(c, "grace") is not null;
                        var chord = Child(c, "chord") is not null;
                        var onset = chord ? lastOnset : cursor;
                        lastOnset = onset;
                        if (!grace && !chord)
                        {
                            cursor += Duration(c) / divisions;
                        }

                        if (piano && ReadNote(c, onset, grace) is { } note)
                        {
                            ms.Notes.Add(note);
                        }

                        break;
                    default:
                        break;
                }

                if (cursor > longest)
                {
                    longest = cursor;
                }
            }

            if (longest > ms.Length)
            {
                ms.Length = longest;
            }
        }
    }

    private static Frac Duration(XElement e, string name = "duration") => Text(e, name) is { } d && Frac.TryParse(d, out var f) ? f : Frac.Zero;

    private static Note? ReadNote(XElement c, Frac onset, bool grace)
    {
        var pitch = Child(c, "pitch");
        if (pitch is null || Child(c, "cue") is not null)
        {
            return null;
        }

        var step = Steps.GetValueOrDefault((Text(pitch, "step") ?? "C").ToUpperInvariant());
        var alter = double.TryParse(Text(pitch, "alter"), NumberStyles.Float, CultureInfo.InvariantCulture, out var a) ? (int)Math.Round(a) : 0;
        var octave = int.TryParse(Text(pitch, "octave"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var o) ? o : 4;
        var staff = int.TryParse(Text(c, "staff"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var s) ? s : 1;
        var (length, boost) = Articulation(c);
        return new Note(
            onset,
            staff,
            ((octave + 1) * 12) + step + alter,
            grace,
            c.Elements().Any(t => t.Name.LocalName == "tie" && (string?)t.Attribute("type") == "stop"),
            Descendants(c, "ornaments").SelectMany(orn => orn.Elements()).Any(x => OrnamentNames.Contains(x.Name.LocalName)),
            Descendants(c, "arpeggiate").Any(),
            Text(c, "voice")?.Trim() ?? "1",
            Attr(c, "default-x") + Attr(c, "relative-x"),
            (string?)c.Attribute("print-object") == "no" || Text(c, "notehead")?.Trim() == "none",
            length,
            boost);
    }

    private static void ReadSound(XElement s, WrittenMeasure ms, Frac cursor)
    {
        string? Mark(string name) => ((string?)s.Attribute(name))?.Trim() is { } v && !v.Equals("no", StringComparison.OrdinalIgnoreCase) ? v : null;

        if (double.TryParse((string?)s.Attribute("tempo"), NumberStyles.Float, CultureInfo.InvariantCulture, out var bpm)
            && bpm > 0 && double.IsFinite(bpm) && ms.Tempos.All(t => t.Offset != cursor))
        {
            ms.Tempos.Add((cursor, bpm));
        }

        ms.Segno = string.IsNullOrEmpty(ms.Segno) ? Mark("segno") : ms.Segno;
        ms.Coda = string.IsNullOrEmpty(ms.Coda) ? Mark("coda") : ms.Coda;
        ms.ToCoda = string.IsNullOrEmpty(ms.ToCoda) ? Mark("tocoda") : ms.ToCoda;
        ms.DalSegno = string.IsNullOrEmpty(ms.DalSegno) ? Mark("dalsegno") : ms.DalSegno;
        ms.DaCapo |= Mark("dacapo") is not null;
        ms.Fine |= Mark("fine") is not null;
    }

    private static void ReadBarline(XElement b, WrittenMeasure ms)
    {
        if (Child(b, "repeat") is { } rep)
        {
            var direction = (string?)rep.Attribute("direction");
            if (direction == "forward")
            {
                ms.Forward = true;
            }
            else if (direction == "backward" && ms.Backward is null)
            {
                ms.Backward = int.TryParse((string?)rep.Attribute("times"), NumberStyles.Integer, CultureInfo.InvariantCulture, out var t) ? t : 0;
            }
        }

        if (Child(b, "ending") is { } end)
        {
            var kind = (string?)end.Attribute("type");
            if (kind == "start" && ms.EndingStart is null)
            {
                ms.EndingStart = [.. ((string?)end.Attribute("number") ?? "")
                    .Replace(',', ' ')
                    .Split(' ', StringSplitOptions.RemoveEmptyEntries)
                    .Select(t => int.TryParse(t, NumberStyles.Integer, CultureInfo.InvariantCulture, out var v) ? (int?)v : null)
                    .OfType<int>()];
            }
            else if (kind is "stop" or "discontinue")
            {
                ms.EndingStop = true;
            }
        }
    }

    // ---- Performance order (R8.3) ----

    private sealed record Ending(int First, int Last, IReadOnlyList<int> Numbers)
    {
        public bool Final { get; set; } = true;
    }

    private static Dictionary<int, Ending> Endings(List<WrittenMeasure> ms)
    {
        var spans = new List<Ending>();
        var i = 0;
        while (i < ms.Count)
        {
            if (ms[i].EndingStart is not { } numbers)
            {
                i++;
                continue;
            }

            var j = i;
            while (j + 1 < ms.Count && !ms[j].EndingStop && ms[j + 1].EndingStart is null)
            {
                j++;
            }

            spans.Add(new Ending(i, j, numbers));
            i = j + 1;
        }

        for (var k = 0; k + 1 < spans.Count; k++)
        {
            if (spans[k + 1].First == spans[k].Last + 1)
            {
                spans[k].Final = false;
            }
        }

        var byMeasure = new Dictionary<int, Ending>();
        foreach (var s in spans)
        {
            for (var k = s.First; k <= s.Last; k++)
            {
                byMeasure[k] = s;
            }
        }

        return byMeasure;
    }

    private sealed record Group(int First, int Last, IReadOnlyList<Ending> Spans);

    private sealed record Repeat(int Start, int Extent);

    private sealed class Frame(Repeat repeat)
    {
        public Repeat Repeat { get; } = repeat;

        public int Passes { get; set; } = 1;
    }

    private static Dictionary<int, Group> Groups(List<WrittenMeasure> ms, Dictionary<int, Ending> ends)
    {
        var groups = new Dictionary<int, Group>();
        var i = 0;
        while (i < ms.Count)
        {
            if (!ends.TryGetValue(i, out var first))
            {
                i++;
                continue;
            }

            var spans = new List<Ending> { first };
            while (ends.TryGetValue(spans[^1].Last + 1, out var next))
            {
                spans.Add(next);
            }

            var g = new Group(first.First, spans[^1].Last, spans);
            for (var k = g.First; k <= g.Last; k++)
            {
                groups[k] = g;
            }

            i = g.Last + 1;
        }

        return groups;
    }

    // R8.3 step 2: a backward repeat pairs with the innermost open forward repeat, else starts after the previous
    // outermost repeat (its volta group included), else at measure 0. A volta group belongs to the first repeat that
    // starts before it; later backward repeats in the group repeat the same region.
    private static (Dictionary<int, Repeat> ByBack, Dictionary<int, Repeat> ByGroup) Repeats(List<WrittenMeasure> ms, Dictionary<int, Group> groups)
    {
        var byBack = new Dictionary<int, Repeat>();
        var byGroup = new Dictionary<int, Repeat>();
        var forwards = new Stack<int>();
        var after = 0;
        for (var i = 0; i < ms.Count; i++)
        {
            if (ms[i].Forward)
            {
                forwards.Push(i);
            }

            if (ms[i].Backward is null)
            {
                continue;
            }

            var g = groups.GetValueOrDefault(i);
            if (g is not null && byGroup.TryGetValue(g.First, out var known))
            {
                byBack[i] = known;
                continue;
            }

            var start = forwards.Count > 0 ? forwards.Pop() : after;
            Repeat r;
            if (g is not null && start < g.First)
            {
                r = new Repeat(start, g.Last);
                byGroup[g.First] = r;
            }
            else
            {
                r = new Repeat(start, i);
            }

            byBack[i] = r;
            if (forwards.Count == 0)
            {
                after = r.Extent + 1;
            }
        }

        foreach (var g in groups.Values.Distinct())
        {
            if (!byGroup.ContainsKey(g.First))
            {
                throw new UnsupportedScoreException($"Measure {ms[g.First].Number}: a volta group without a backward repeat.")
                {
                    OrphanVolta = (g.First, g.Last),
                };
            }
        }

        return (byBack, byGroup);
    }

    private static List<int> PerformanceOrder(List<WrittenMeasure> ms)
    {
        var ends = Endings(ms);
        var groups = Groups(ms, ends);
        var (byBack, byGroup) = Repeats(ms, groups);
        var starts = byBack.Values.Distinct()
            .GroupBy(r => r.Start)
            .ToDictionary(g => g.Key, g => g.OrderByDescending(r => r.Extent).ToList());
        var order = new List<int>();
        var frames = new List<Frame>();
        var jumped = false;
        var used = new HashSet<(char, int)>();

        int Enter(int j)
        {
            frames.RemoveAll(f => j < f.Repeat.Start || j > f.Repeat.Extent);
            if (!jumped && starts.TryGetValue(j, out var rs))
            {
                foreach (var r in rs)
                {
                    if (!frames.Any(f => ReferenceEquals(f.Repeat, r)))
                    {
                        frames.Add(new Frame(r));
                    }
                }
            }

            return j;
        }

        Frame Passes(Repeat r)
        {
            var f = frames.FirstOrDefault(f => ReferenceEquals(f.Repeat, r));
            if (f is null)
            {
                f = new Frame(r);
                frames.Add(f);
            }

            return f;
        }

        var i = Enter(0);
        while (i < ms.Count)
        {
            if (!jumped && groups.TryGetValue(i, out var g) && g.First == i)
            {
                var k = Passes(byGroup[i]).Passes;
                if (!g.Spans.Any(s => s.Numbers.Contains(k)))
                {
                    throw new UnsupportedScoreException($"Measure {ms[i].Number}: no volta for pass {k} of its repeat.");
                }
            }

            if (ends.TryGetValue(i, out var span) && span.First == i)
            {
                var play = jumped ? span.Final : span.Numbers.Contains(Passes(byGroup[groups[i].First]).Passes);
                if (!play)
                {
                    i = Enter(span.Last + 1);
                    continue;
                }
            }

            if (order.Count == MaxMeasuresPlayed)
            {
                throw new UnsupportedScoreException(string.Create(CultureInfo.InvariantCulture, $"Measure {ms[i].Number}: the performance order passes {MaxMeasuresPlayed} played measures."));
            }

            order.Add(i);
            var m = ms[i];
            if (m.Backward is { } backward && !jumped)
            {
                var f = Passes(byBack[i]);
                var times = backward != 0 ? backward : ends.TryGetValue(i, out var e) ? (e.Numbers.Count == 0 ? 1 : e.Numbers.Max()) + 1 : 2;
                if (f.Passes < times)
                {
                    f.Passes++;
                    i = Enter(f.Repeat.Start);
                    continue;
                }
            }

            if (m.Fine && jumped)
            {
                break;
            }

            if (m.ToCoda is not null && jumped)
            {
                i = Enter(FindMark(ms, w => w.Coda, "coda", m.ToCoda, m.Number));
                continue;
            }

            if (m.DaCapo && used.Add(('c', i)))
            {
                jumped = true;
                i = Enter(0);
                continue;
            }

            if (m.DalSegno is not null && used.Add(('s', i)))
            {
                jumped = true;
                i = Enter(FindMark(ms, w => w.Segno, "segno", m.DalSegno, m.Number));
                continue;
            }

            i = Enter(i + 1);
        }

        return order;
    }

    // R8.3 step 4: the mark with the jump's value, else the only such mark.
    private static int FindMark(List<WrittenMeasure> ms, Func<WrittenMeasure, string?> kind, string name, string value, int at)
    {
        var marks = Enumerable.Range(0, ms.Count).Where(j => !string.IsNullOrEmpty(kind(ms[j]))).ToList();
        var exact = marks.Where(j => kind(ms[j]) == value).ToList();
        if (exact.Count == 1)
        {
            return exact[0];
        }

        if (exact.Count == 0 && marks.Count == 1)
        {
            return marks[0];
        }

        throw new UnsupportedScoreException($"Measure {at}: no unambiguous {name} for '{value}' ({marks.Count} {name} marks).");
    }
}

/// <summary>A score whose repeats or jumps cannot be expanded unambiguously (R8.3 step 4); it is not imported.</summary>
public sealed class UnsupportedScoreException : FormatException
{
    public UnsupportedScoreException()
    {
    }

    public UnsupportedScoreException(string message)
        : base(message)
    {
    }

    public UnsupportedScoreException(string message, Exception innerException)
        : base(message, innerException)
    {
    }

    /// <summary>For a volta group without a backward repeat: the 0-based positions of its first and last measure.</summary>
    public (int First, int Last)? OrphanVolta { get; init; }
}

/// <summary>An exact rational number of quarter notes, so onsets in different voices compare equal.</summary>
internal readonly record struct Frac(BigInteger Num, BigInteger Den) : IComparable<Frac>
{
    public static readonly Frac Zero = new(0, 1);
    public static readonly Frac One = new(1, 1);

    private static Frac Make(BigInteger num, BigInteger den)
    {
        if (den.IsZero)
        {
            return Zero;
        }

        if (den.Sign < 0)
        {
            num = -num;
            den = -den;
        }

        var g = BigInteger.GreatestCommonDivisor(num, den);
        return g.IsOne || g.IsZero ? new Frac(num, den) : new Frac(num / g, den / g);
    }

    /// <summary>Parses an integer or decimal such as <c>12</c> or <c>1.5</c>.</summary>
    public static bool TryParse(string text, out Frac value)
    {
        value = Zero;
        text = text.Trim();
        var neg = text.StartsWith('-');
        var body = neg || text.StartsWith('+') ? text[1..] : text;
        var parts = body.Split('.');
        if (parts.Length > 2 || parts.Any(p => !p.All(char.IsAsciiDigit)) || parts.All(p => p.Length == 0) || body.Length > 40)
        {
            return false;
        }

        var digits = parts[0] + (parts.Length == 2 ? parts[1] : "");
        var num = digits.Length == 0 ? BigInteger.Zero : BigInteger.Parse(digits, CultureInfo.InvariantCulture);
        var den = BigInteger.Pow(10, parts.Length == 2 ? parts[1].Length : 0);
        value = Make(neg ? -num : num, den);
        return true;
    }

    public double ToDouble() => (double)Num / (double)Den;

    public int CompareTo(Frac other) => (Num * other.Den).CompareTo(other.Num * Den);

    public static Frac operator +(Frac a, Frac b) => Make((a.Num * b.Den) + (b.Num * a.Den), a.Den * b.Den);

    public static Frac operator -(Frac a, Frac b) => Make((a.Num * b.Den) - (b.Num * a.Den), a.Den * b.Den);

    public static Frac operator /(Frac a, Frac b) => Make(a.Num * b.Den, a.Den * b.Num);

    public static bool operator <(Frac a, Frac b) => a.CompareTo(b) < 0;

    public static bool operator >(Frac a, Frac b) => a.CompareTo(b) > 0;

    public static bool operator <=(Frac a, Frac b) => a.CompareTo(b) <= 0;

    public static bool operator >=(Frac a, Frac b) => a.CompareTo(b) >= 0;
}
