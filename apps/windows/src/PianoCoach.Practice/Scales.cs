using System.Globalization;
using System.Text;

namespace PianoCoach.Practice;

/// <summary>Major or harmonic minor (docs/ux.md "Scales").</summary>
public enum ScaleMode
{
    Major,
    HarmonicMinor,
}

/// <summary>Which hand a scale note belongs to: the right on the treble staff (1), the left on the bass staff (2).</summary>
public enum ScaleHand
{
    Right = 1,
    Left = 2,
}

/// <summary>
/// The key of a scale: its tonic's letter <see cref="Step"/> (one of <c>CDEFGAB</c>) and <see cref="Alter"/> (-1 flat,
/// 1 sharp), its <see cref="Mode"/> and its key signature in <see cref="Fifths"/> (negative for flats).
/// </summary>
public sealed record ScaleKey(char Step, int Alter, ScaleMode Mode, int Fifths)
{
    private static string Sign(int alter) => alter switch { -1 => "♭", 1 => "♯", _ => "" };

    /// <summary>"F♯" for a major key, "e♭" for a minor key, as the grid shows them.</summary>
    public string Label => (Mode == ScaleMode.Major ? Step.ToString() : char.ToLowerInvariant(Step).ToString()) + Sign(Alter);

    /// <summary>"F♯ major" or "F♯ minor".</summary>
    public string Name => $"{Step}{Sign(Alter)} {(Mode == ScaleMode.Major ? "major" : "minor")}";

    /// <summary>"fs-major", "eb-minor": stable ASCII, used in ids.</summary>
    public string Slug => $"{char.ToLowerInvariant(Step)}{Alter switch { -1 => "b", 1 => "s", _ => "" }}-{(Mode == ScaleMode.Major ? "major" : "minor")}";
}

/// <summary>One note of a scale: its spelling, MIDI pitch and finger.</summary>
public sealed record ScaleNote(char Step, int Alter, int Octave, int Finger)
{
    public int Midi => ((Octave + 1) * 12) + Scales.Natural(Step) + Alter;
}

/// <summary>
/// Generated scales (backlog P11 part 1, docs/ux.md "Scales"): major and harmonic minor in all 24 keys, 1 or 2 octaves,
/// as a grand-staff MusicXML score with standard fingering. Pure and deterministic.
/// </summary>
public static class Scales
{
    public const int TempoBpm = 60;
    public const string IdPrefix = "scale:";

    private const string Steps = "CDEFGAB";
    private const string SharpOrder = "FCGDAEB";
    private const int Divisions = 2;
    private const int Measure = 8;

    private static readonly int[] MajorIntervals = [0, 2, 4, 5, 7, 9, 11];
    private static readonly int[] MinorIntervals = [0, 2, 3, 5, 7, 8, 11];

    /// <summary>Majors in circle-of-fifths order: C G D A E B F♯ D♭ A♭ E♭ B♭ F.</summary>
    public static IReadOnlyList<ScaleKey> Majors { get; } =
    [
        new('C', 0, ScaleMode.Major, 0), new('G', 0, ScaleMode.Major, 1), new('D', 0, ScaleMode.Major, 2),
        new('A', 0, ScaleMode.Major, 3), new('E', 0, ScaleMode.Major, 4), new('B', 0, ScaleMode.Major, 5),
        new('F', 1, ScaleMode.Major, 6), new('D', -1, ScaleMode.Major, -5), new('A', -1, ScaleMode.Major, -4),
        new('E', -1, ScaleMode.Major, -3), new('B', -1, ScaleMode.Major, -2), new('F', 0, ScaleMode.Major, -1),
    ];

    /// <summary>Harmonic minors in circle-of-fifths order: a e b f♯ c♯ g♯ e♭ b♭ f c g d.</summary>
    public static IReadOnlyList<ScaleKey> Minors { get; } =
    [
        new('A', 0, ScaleMode.HarmonicMinor, 0), new('E', 0, ScaleMode.HarmonicMinor, 1), new('B', 0, ScaleMode.HarmonicMinor, 2),
        new('F', 1, ScaleMode.HarmonicMinor, 3), new('C', 1, ScaleMode.HarmonicMinor, 4), new('G', 1, ScaleMode.HarmonicMinor, 5),
        new('E', -1, ScaleMode.HarmonicMinor, -6), new('B', -1, ScaleMode.HarmonicMinor, -5), new('F', 0, ScaleMode.HarmonicMinor, -4),
        new('C', 0, ScaleMode.HarmonicMinor, -3), new('G', 0, ScaleMode.HarmonicMinor, -2), new('D', 0, ScaleMode.HarmonicMinor, -1),
    ];

    public static IReadOnlyList<ScaleKey> All { get; } = [.. Majors, .. Minors];

    internal static int Natural(char step) => step switch
    {
        'C' => 0,
        'D' => 2,
        'E' => 4,
        'F' => 5,
        'G' => 7,
        'A' => 9,
        'B' => 11,
        _ => throw new ArgumentOutOfRangeException(nameof(step)),
    };

    /// <summary>The fingers for degrees 1–7 going up, plus the right hand's top tonic and the left hand's bottom tonic.</summary>
    private static (string Right, int RightTop, int LeftBottom, string Left) FingeringOf(ScaleKey key)
    {
        const string standard = "1231234", leftStandard = "1432132", flatLeft = "3214321";
        var major = key.Mode == ScaleMode.Major;
        return (key.Step, key.Alter) switch
        {
            ('F', 0) => ("1234123", 4, 5, leftStandard),
            ('B', 0) => (standard, 5, 4, "1321432"),
            ('F', 1) => major ? ("2341231", 2, 4, "4321321") : ("3412312", 3, 4, "4321321"),
            ('D', -1) => ("2312341", 2, 3, flatLeft),
            ('A', -1) => ("3412312", 3, 3, flatLeft),
            ('E', -1) => major ? ("3123412", 3, 3, flatLeft) : ("3123412", 3, 2, "2143213"),
            ('B', -1) => major ? ("4123123", 4, 3, flatLeft) : ("4123123", 4, 2, "2132143"),
            ('C', 1) or ('G', 1) => ("3412312", 3, 3, flatLeft),
            _ => (standard, 5, 5, leftStandard),
        };
    }

    /// <summary>
    /// The notes of one <paramref name="hand"/> going up <paramref name="octaves"/> octaves from the tonic (C4–B4 for the
    /// right hand, an octave lower for the left) and back down, with their fingers.
    /// </summary>
    public static IReadOnlyList<ScaleNote> Notes(ScaleKey key, ScaleHand hand, int octaves)
    {
        ArgumentNullException.ThrowIfNull(key);
        ArgumentOutOfRangeException.ThrowIfLessThan(octaves, 1);
        ArgumentOutOfRangeException.ThrowIfGreaterThan(octaves, 2);
        var tonicIndex = Steps.IndexOf(key.Step, StringComparison.Ordinal);
        var tonicPc = Natural(key.Step) + key.Alter;
        var tonicOctave = hand == ScaleHand.Right ? 4 : 3;
        var (right, rightTop, leftBottom, left) = FingeringOf(key);
        var inner = hand == ScaleHand.Right ? right : left;
        var intervals = key.Mode == ScaleMode.Major ? MajorIntervals : MinorIntervals;
        var top = 7 * octaves;
        var up = new List<ScaleNote>(top + 1);
        for (var d = 0; d <= top; d++)
        {
            var stepIndex = tonicIndex + d;
            var step = Steps[stepIndex % 7];
            var target = tonicPc + intervals[d % 7];
            var alter = ((((target - Natural(step) + 6) % 12) + 12) % 12) - 6;
            var finger = (hand, d) switch
            {
                (ScaleHand.Right, var t) when t == top => rightTop,
                (ScaleHand.Left, 0) => leftBottom,
                _ => inner[d % 7] - '0',
            };
            up.Add(new ScaleNote(step, alter, tonicOctave + (stepIndex / 7), finger));
        }

        return [.. up, .. Enumerable.Reverse(up).Skip(1)];
    }

    /// <summary>"scale:fs-minor:2", the scale's piece id.</summary>
    public static string Id(ScaleKey key, int octaves)
    {
        ArgumentNullException.ThrowIfNull(key);
        return $"{IdPrefix}{key.Slug}:{octaves.ToString(CultureInfo.InvariantCulture)}";
    }

    /// <summary>The key and octaves of a scale <paramref name="id"/>, or null when it is not one.</summary>
    public static (ScaleKey Key, int Octaves)? ParseId(string? id)
    {
        if (id is null || !id.StartsWith(IdPrefix, StringComparison.Ordinal))
        {
            return null;
        }

        var parts = id[IdPrefix.Length..].Split(':');
        if (parts.Length != 2 || All.FirstOrDefault(k => k.Slug == parts[0]) is not { } key || parts[1] is not ("1" or "2"))
        {
            return null;
        }

        return (key, parts[1][0] - '0');
    }

    public static bool IsScale(string? id) => ParseId(id) is not null;

    /// <summary>"D major scale", "F♯ minor scale (harmonic) · 2 octaves".</summary>
    public static string Title(ScaleKey key, int octaves)
    {
        ArgumentNullException.ThrowIfNull(key);
        var title = key.Mode == ScaleMode.Major ? $"{key.Name} scale" : $"{key.Name} scale (harmonic)";
        return octaves == 2 ? title + " · 2 octaves" : title;
    }

    /// <summary>Eighths (1 division each), with the last note lasting to the end of its measure.</summary>
    public static IReadOnlyList<int> Durations(int count)
    {
        var before = count - 1;
        return [.. Enumerable.Repeat(1, before), Measure - (before % Measure)];
    }

    /// <summary>The alter the key signature with <paramref name="fifths"/> gives each step.</summary>
    public static IReadOnlyDictionary<char, int> SignatureAlters(int fifths)
    {
        var result = Steps.ToDictionary(s => s, _ => 0);
        foreach (var s in fifths > 0 ? SharpOrder.Take(fifths) : SharpOrder.Reverse().Take(-fifths))
        {
            result[s] = fifths > 0 ? 1 : -1;
        }

        return result;
    }

    /// <summary>
    /// The score: one piano part on a grand staff, the key signature, 4/4, quarter = <see cref="TempoBpm"/>, eighth notes
    /// up and down with the last note lasting to the end of its measure, accidentals where the key signature or an
    /// earlier note in the measure does not give the pitch, and every note's finger (right above, left below).
    /// </summary>
    public static string MusicXml(ScaleKey key, int octaves)
    {
        var right = Notes(key, ScaleHand.Right, octaves);
        var left = Notes(key, ScaleHand.Left, octaves);
        var durations = Durations(right.Count);
        var measures = durations.Sum() / Measure;
        var starts = new int[durations.Count];
        for (var i = 1; i < starts.Length; i++)
        {
            starts[i] = starts[i - 1] + durations[i - 1];
        }

        var sb = new StringBuilder();
        sb.Append("""<?xml version="1.0" encoding="UTF-8"?><score-partwise version="4.0">""");
        sb.Append("<work><work-title>").Append(Title(key, octaves).Replace("&", "&amp;", StringComparison.Ordinal).Replace("<", "&lt;", StringComparison.Ordinal)).Append("</work-title></work>");
        sb.Append("""<part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list><part id="P1">""");
        for (var m = 0; m < measures; m++)
        {
            sb.Append(CultureInfo.InvariantCulture, $"""<measure number="{m + 1}">""");
            if (m == 0)
            {
                sb.Append(CultureInfo.InvariantCulture, $"<attributes><divisions>{Divisions}</divisions><key><fifths>{key.Fifths}</fifths></key>");
                sb.Append("""<time><beats>4</beats><beat-type>4</beat-type></time><staves>2</staves>""");
                sb.Append("""<clef number="1"><sign>G</sign><line>2</line></clef><clef number="2"><sign>F</sign><line>4</line></clef></attributes>""");
                sb.Append(CultureInfo.InvariantCulture, $"""<direction placement="above"><direction-type><metronome><beat-unit>quarter</beat-unit><per-minute>{TempoBpm}</per-minute></metronome></direction-type><sound tempo="{TempoBpm}"/></direction>""");
            }

            var inMeasure = Enumerable.Range(0, right.Count).Where(i => starts[i] / Measure == m).ToList();
            AppendHand(sb, key, right, durations, inMeasure, ScaleHand.Right);
            sb.Append(CultureInfo.InvariantCulture, $"<backup><duration>{Measure}</duration></backup>");
            AppendHand(sb, key, left, durations, inMeasure, ScaleHand.Left);
            if (m == measures - 1)
            {
                sb.Append("""<barline location="right"><bar-style>light-heavy</bar-style></barline>""");
            }

            sb.Append("</measure>");
        }

        sb.Append("</part></score-partwise>");
        return sb.ToString();
    }

    private static void AppendHand(StringBuilder sb, ScaleKey key, IReadOnlyList<ScaleNote> notes, IReadOnlyList<int> durations, List<int> indices, ScaleHand hand)
    {
        var signature = SignatureAlters(key.Fifths);
        var shown = new Dictionary<(char, int), int>();
        for (var pos = 0; pos < indices.Count; pos++)
        {
            var n = notes[indices[pos]];
            var d = durations[indices[pos]];
            var current = shown.TryGetValue((n.Step, n.Octave), out var a) ? a : signature[n.Step];
            sb.Append(CultureInfo.InvariantCulture, $"<note><pitch><step>{n.Step}</step>");
            if (n.Alter != 0)
            {
                sb.Append(CultureInfo.InvariantCulture, $"<alter>{n.Alter}</alter>");
            }

            sb.Append(CultureInfo.InvariantCulture, $"<octave>{n.Octave}</octave></pitch><duration>{d}</duration>");
            sb.Append(CultureInfo.InvariantCulture, $"<voice>{(hand == ScaleHand.Right ? 1 : 5)}</voice><type>{TypeOf(d)}</type>");
            if (n.Alter != current)
            {
                sb.Append("<accidental>").Append(AccidentalOf(n.Alter)).Append("</accidental>");
                shown[(n.Step, n.Octave)] = n.Alter;
            }

            sb.Append(CultureInfo.InvariantCulture, $"<staff>{(int)hand}</staff>");
            if (d == 1)
            {
                sb.Append(CultureInfo.InvariantCulture, $"""<beam number="1">{(pos % 2 == 0 ? "begin" : "end")}</beam>""");
            }

            sb.Append(CultureInfo.InvariantCulture, $"""<notations><technical><fingering placement="{(hand == ScaleHand.Right ? "above" : "below")}">{n.Finger}</fingering></technical></notations></note>""");
        }
    }

    private static string TypeOf(int divisions) => divisions switch
    {
        1 => "eighth",
        2 => "quarter",
        4 => "half",
        8 => "whole",
        _ => throw new ArgumentOutOfRangeException(nameof(divisions)),
    };

    private static string AccidentalOf(int alter) => alter switch
    {
        -2 => "flat-flat",
        -1 => "flat",
        0 => "natural",
        1 => "sharp",
        2 => "double-sharp",
        _ => throw new ArgumentOutOfRangeException(nameof(alter)),
    };
}

/// <summary>
/// Evenness of a scale session (docs/ux.md "Scales"): the population standard deviation of the R6 offsets of every event
/// graded on time, early or late in the finished passes together (a stopped pass is left out), rounded half up to whole
/// ms; null with fewer than two such events.
/// </summary>
public static class Evenness
{
    public static int? Ms(IEnumerable<TempoReport> passes) =>
        OfOffsets([.. passes.Where(r => r.Finished).SelectMany(r => r.Grades).Where(g => g.OffsetMs is not null).Select(g => g.OffsetMs!.Value)]);

    public static int? OfOffsets(IReadOnlyList<double> offsets)
    {
        ArgumentNullException.ThrowIfNull(offsets);
        if (offsets.Count < 2)
        {
            return null;
        }

        var mean = offsets.Average();
        var sd = Math.Sqrt(offsets.Sum(o => (o - mean) * (o - mean)) / offsets.Count);
        return (int)Math.Round(sd, MidpointRounding.AwayFromZero);
    }
}
