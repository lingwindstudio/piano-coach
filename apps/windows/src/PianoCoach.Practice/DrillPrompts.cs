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

/// <summary>One thing to read and play: a note or a chord on one clef.</summary>
public sealed record DrillPrompt(Clef Clef, IReadOnlyList<DrillNote> Notes)
{
    public IReadOnlySet<int> Pitches { get; } = Notes.Select(n => n.Midi).ToHashSet();

    /// <summary>"C4", or a chord low to high "C4 E4 G4"; what misses are counted by.</summary>
    public string Label { get; } = string.Join(" ", Notes.OrderBy(n => n.Midi).Select(n => n.Name));

    /// <summary>Unique within the drill: C4 on the treble clef is not C4 on the bass clef.</summary>
    public string Id => $"{(Clef == Clef.Treble ? "treble" : "bass")}:{Label}";

    public bool IsChord => Notes.Count > 1;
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
}
