using System.Text.RegularExpressions;

namespace PianoCoach.Practice;

/// <summary>The clef a drill prompt is written on (docs/ux.md "Note reading drill").</summary>
public enum Clef { Treble, Bass }

/// <summary>A written note: <paramref name="Step"/> is C…B, <paramref name="Alter"/> −1 flat, 0 natural, +1 sharp.</summary>
public sealed partial record DrillNote(char Step, int Alter, int Octave)
{
    public const string Steps = "CDEFGAB";
    private static readonly int[] Semitones = [0, 2, 4, 5, 7, 9, 11];
    private static readonly string[] SharpNames = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"];

    public int Midi => 12 * (Octave + 1) + Semitones[Steps.IndexOf(Step, StringComparison.Ordinal)] + Alter;

    /// <summary>Position on the staff: one per line or space.</summary>
    public int Diatonic => 7 * Octave + Steps.IndexOf(Step, StringComparison.Ordinal);

    /// <summary>"C4", "F#4", "Bb3".</summary>
    public string Name => $"{Step}{(Alter > 0 ? "#" : Alter < 0 ? "b" : "")}{Octave}";

    public static DrillNote Natural(int diatonic) => new(Steps[Mod(diatonic, 7)], 0, (int)Math.Floor(diatonic / 7.0));

    /// <summary>"C4" → C4; null when it is not a note name.</summary>
    public static DrillNote? Parse(string name)
    {
        var m = NamePattern().Match(name);
        return m.Success ? new DrillNote(m.Groups[1].Value[0], m.Groups[2].Value switch { "#" => 1, "b" => -1, _ => 0 }, int.Parse(m.Groups[3].Value,
            System.Globalization.CultureInfo.InvariantCulture)) : null;
    }

    /// <summary>The name of any played key, spelt with sharps: 64 → "E4", 61 → "C#4".</summary>
    public static string NameOf(int midi) => SharpNames[Mod(midi, 12)] + ((int)Math.Floor(midi / 12.0) - 1);

    public static bool IsBlack(int midi) => Mod(midi, 12) is 1 or 3 or 6 or 8 or 10;

    private static int Mod(int a, int n) => ((a % n) + n) % n;

    [GeneratedRegex(@"^([A-G])([#b]?)(\d)$")]
    private static partial Regex NamePattern();
}

/// <summary>
/// One thing to find and play: a note or a chord on one <paramref name="Clef"/> to read (note reading), or keys named by
/// <paramref name="Name"/> with no score (keyboard geography, no clef). <paramref name="Together"/>: the keys go down
/// together, like a chord; otherwise each is found in turn, in any order ("Every F#").
/// </summary>
public sealed partial record DrillPrompt(Clef? Clef, IReadOnlyList<DrillNote> Notes, string? Name = null, bool Together = true)
{
    public IReadOnlySet<int> Pitches { get; } = Notes.Select(n => n.Midi).ToHashSet();

    /// <summary>"C4", a chord low to high "C4 E4 G4", or the name; what misses are counted by.</summary>
    public string Label { get; } = Name ?? string.Join(" ", Notes.OrderBy(n => n.Midi).Select(n => n.Name));

    /// <summary>Unique within a drill: C4 on the treble clef is not C4 on the bass clef, nor the key named C4.</summary>
    public string Id => $"{Clef switch { PianoCoach.Practice.Clef.Treble => "treble", PianoCoach.Practice.Clef.Bass => "bass", _ => "keys" }}:{Label}";

    public bool IsChord => Notes.Count > 1;

    /// <summary>The label as shown, with ♯ and ♭: "F♯3", "Every B♭".</summary>
    public string Display => Show(Label);

    /// <summary>A stored label (or a played key's name) as shown, with ♯ and ♭.</summary>
    public static string Show(string label) => Flat().Replace(Sharp().Replace(label, "$1♯"), "$1♭");

    [GeneratedRegex("([A-G])#")]
    private static partial Regex Sharp();

    [GeneratedRegex("([A-G])b")]
    private static partial Regex Flat();
}

/// <summary>A drill's levels: each adds to the prompts of the levels before it.</summary>
public sealed class DrillBank(IReadOnlyList<string> names, IReadOnlyList<IReadOnlyList<DrillPrompt>> added)
{
    public int Max => added.Count;

    public string Name(int level) => names[Math.Clamp(level, 1, Max) - 1];

    /// <summary>What <paramref name="level"/> adds.</summary>
    public IReadOnlyList<DrillPrompt> NewAt(int level) => added[Math.Clamp(level, 1, Max) - 1];

    /// <summary>Everything up to and including <paramref name="level"/>.</summary>
    public IReadOnlyList<DrillPrompt> UpTo(int level) => [.. added.Take(Math.Clamp(level, 1, Max)).SelectMany(l => l)];
}

/// <summary>The five levels; each adds to the notes of the levels before it (docs/ux.md "Note reading drill").</summary>
public static class DrillLevels
{
    public const int Max = 5;

    public static readonly IReadOnlyList<string> Names = ["Treble", "Bass", "Ledger lines", "Accidentals", "Chords"];

    public static string Name(int level) => Names[Math.Clamp(level, 1, Max) - 1];

    private static List<DrillNote> Naturals(string from, string to) =>
        [.. Enumerable.Range(DrillNote.Parse(from)!.Diatonic, DrillNote.Parse(to)!.Diatonic - DrillNote.Parse(from)!.Diatonic + 1).Select(DrillNote.Natural)];

    private static readonly List<DrillNote> Treble = Naturals("C4", "G5");
    private static readonly List<DrillNote> Bass = Naturals("F2", "C4");
    private static readonly List<DrillNote> TrebleLedger = Naturals("A5", "C6");
    private static readonly List<DrillNote> BassLedger = Naturals("C2", "E2");

    private static IEnumerable<DrillPrompt> Singles(Clef clef, IEnumerable<DrillNote> notes) => notes.Select(n => new DrillPrompt(clef, [n]));

    private static readonly List<IReadOnlyList<DrillPrompt>> Added = BuildLevels();

    private static List<IReadOnlyList<DrillPrompt>> BuildLevels()
    {
        List<DrillPrompt> level1 = [.. Singles(Clef.Treble, Treble)];
        List<DrillPrompt> level2 = [.. Singles(Clef.Bass, Bass)];
        List<DrillPrompt> level3 = [.. Singles(Clef.Treble, TrebleLedger), .. Singles(Clef.Bass, BassLedger)];
        // Each natural of levels 1–3 a semitone up with a sharp or down with a flat, when that is a black key.
        List<DrillPrompt> level4 = [.. level1.Concat(level2).Concat(level3).SelectMany(p =>
            new[] { 1, -1 }.Select(a => p.Notes[0] with { Alter = a }).Where(n => DrillNote.IsBlack(n.Midi)).Select(n => new DrillPrompt(p.Clef, [n])))];
        // Thirds to octaves and root-position triads from each clef's naturals, at most an octave wide.
        List<DrillPrompt> level5 = [];
        foreach (var (clef, notes) in new[] { (Clef.Treble, Treble.Concat(TrebleLedger)), (Clef.Bass, BassLedger.Concat(Bass)) })
        {
            var steps = notes.Select(n => n.Diatonic).ToHashSet().Order().ToList();
            foreach (var gap in new[] { 2, 3, 4, 5, 7 })
            {
                level5.AddRange(steps.Where(s => steps.Contains(s + gap)).Select(s => new DrillPrompt(clef, [DrillNote.Natural(s), DrillNote.Natural(s + gap)])));
            }

            level5.AddRange(steps.Where(s => steps.Contains(s + 2) && steps.Contains(s + 4))
                .Select(s => new DrillPrompt(clef, [DrillNote.Natural(s), DrillNote.Natural(s + 2), DrillNote.Natural(s + 4)])));
        }

        return [level1, level2, level3, level4, level5];
    }

    /// <summary>What <paramref name="level"/> adds.</summary>
    public static IReadOnlyList<DrillPrompt> NewAt(int level) => Added[Math.Clamp(level, 1, Max) - 1];

    /// <summary>Everything up to and including <paramref name="level"/>.</summary>
    public static IReadOnlyList<DrillPrompt> UpTo(int level) => [.. Added.Take(Math.Clamp(level, 1, Max)).SelectMany(l => l)];

    public static DrillBank Bank { get; } = new(Names, Added);
}

/// <summary>The five keyboard geography levels (docs/ux.md "Keyboard geography drill"): keys found by name, no score.</summary>
public static class KeyLevels
{
    public const int Max = 5;

    /// <summary>The keys the drill uses: C2 to C6.</summary>
    public const int Low = 36;
    public const int High = 84;

    public static readonly IReadOnlyList<string> Names = ["Middle octave", "Black-key groups", "Naturals", "Sharps and flats", "Every octave"];

    private static DrillPrompt Named(DrillNote n) => new(null, [n], n.Name);

    private static List<DrillNote> Naturals(string from, string to) =>
        [.. Enumerable.Range(DrillNote.Parse(from)!.Diatonic, DrillNote.Parse(to)!.Diatonic - DrillNote.Parse(from)!.Diatonic + 1).Select(DrillNote.Natural)];

    private static readonly List<IReadOnlyList<DrillPrompt>> Added = BuildLevels();

    private static List<IReadOnlyList<DrillPrompt>> BuildLevels()
    {
        List<DrillPrompt> level1 = [.. Naturals("C4", "B4").Select(Named)];
        List<DrillPrompt> level2 = [.. Enumerable.Range(2, 4).SelectMany(o => new[]
        {
            new DrillPrompt(null, [new('C', 1, o), new('D', 1, o)], $"Two black keys · octave {o}"),
            new DrillPrompt(null, [new('F', 1, o), new('G', 1, o), new('A', 1, o)], $"Three black keys · octave {o}"),
        })];
        List<DrillPrompt> level3 = [.. Naturals("C2", "C6").Where(n => n.Octave != 4).Select(Named)];
        // Each black key from C#2 to A#5, once spelt as a sharp and once as a flat.
        List<DrillPrompt> level4 = [.. Enumerable.Range(2, 4).SelectMany(o => "CDFGA".SelectMany(step => new[]
        {
            Named(new DrillNote(step, 1, o)),
            Named(new DrillNote(DrillNote.Steps[DrillNote.Steps.IndexOf(step, StringComparison.Ordinal) + 1], -1, o)),
        }))];
        // "Every F#": the keys of that name from C2 to C6, found one at a time.
        List<DrillPrompt> level5 = [.. DrillNote.Steps.SelectMany(step => new[] { -1, 0, 1 }.Select(alter => (step, alter)))
            .Where(s => s.alter == 0 || DrillNote.IsBlack(new DrillNote(s.step, s.alter, 4).Midi))
            .Select(s =>
            {
                var keys = Enumerable.Range(2, 5).Select(o => new DrillNote(s.step, s.alter, o)).Where(n => n.Midi is >= Low and <= High).ToList();
                return new DrillPrompt(null, keys, $"Every {keys[0].Name[..^1]}", Together: false);
            })];
        return [level1, level2, level3, level4, level5];
    }

    /// <summary>What <paramref name="level"/> adds.</summary>
    public static IReadOnlyList<DrillPrompt> NewAt(int level) => Added[Math.Clamp(level, 1, Max) - 1];

    /// <summary>Everything up to and including <paramref name="level"/>.</summary>
    public static IReadOnlyList<DrillPrompt> UpTo(int level) => [.. Added.Take(Math.Clamp(level, 1, Max)).SelectMany(l => l)];

    public static DrillBank Bank { get; } = new(Names, Added);
}
