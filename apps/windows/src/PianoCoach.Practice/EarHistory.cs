using System.Globalization;
using System.Text;
using System.Text.Json;

namespace PianoCoach.Practice;

/// <summary>
/// A profile's finished Play it back sets (docs/ux.md "Play it back"): newest first, at most <see cref="MaxSets"/>, in
/// <c>ear-{profile}.json</c> apart from the other drills; never uploaded.
/// </summary>
public static class EarHistory
{
    public const int MaxSets = 500;
    private const int Version = 1;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
    };

    private sealed record EarDocument(int Version, IReadOnlyList<EarRecord> Sets);

    /// <summary><paramref name="sets"/> plus <paramref name="set"/> (replacing one with its id), newest first; only the newest <see cref="MaxSets"/> are kept.</summary>
    public static IReadOnlyList<EarRecord> Add(IReadOnlyList<EarRecord> sets, EarRecord set)
    {
        ArgumentNullException.ThrowIfNull(sets);
        ArgumentNullException.ThrowIfNull(set);
        return [.. NewestFirst(sets.Where(s => s.Id != set.Id).Append(set)).Take(MaxSets)];
    }

    public static IEnumerable<EarRecord> NewestFirst(IEnumerable<EarRecord> sets) =>
        sets.OrderByDescending(s => s.FinishedAt).ThenBy(s => s.Id, StringComparer.Ordinal);

    /// <summary>The level a new set starts at: where the newest set ended, else 1.</summary>
    public static int StartLevel(IReadOnlyList<EarRecord> sets) => sets.Count > 0 ? NewestFirst(sets).First().EndLevel : 1;

    /// <summary>A set in one line, as on the Home card: "8/10 · Level 3" (the level it ended on).</summary>
    public static string Brief(EarRecord s)
    {
        ArgumentNullException.ThrowIfNull(s);
        return string.Create(CultureInfo.InvariantCulture, $"{s.RightFirstTry}/{s.Answered} · Level {s.EndLevel}");
    }

    public static string Encode(IReadOnlyList<EarRecord> sets) => JsonSerializer.Serialize(new EarDocument(Version, sets), Json);

    /// <summary>The sets in <paramref name="text"/>; throws <see cref="FormatException"/> if it is not a Play it back file of this version.</summary>
    public static IReadOnlyList<EarRecord> Decode(string text)
    {
        EarDocument? doc;
        try
        {
            doc = JsonSerializer.Deserialize<EarDocument>(text, Json);
        }
        catch (JsonException e)
        {
            throw new FormatException("Not a Play it back file.", e);
        }

        if (doc is null || doc.Version != Version || doc.Sets is null || doc.Sets.Any(s => s is null || !IsValid(s)))
        {
            throw new FormatException("Not a Play it back file of a known version.");
        }

        return [.. NewestFirst(doc.Sets).Take(MaxSets)];
    }

    /// <summary>Every value of the set is one the app can save and show; <see cref="Decode"/> rejects a file with any other.</summary>
    public static bool IsValid(EarRecord s) =>
        !string.IsNullOrWhiteSpace(s.Id) && s.FinishedAt.Year is >= 2000 and <= 9000
        && s.Answered >= 0 && s.RightFirstTry >= 0 && s.RightFirstTry <= s.Answered && s.Replays >= 0
        && (s.MedianMs is null ? s.Answered == 0 : s.MedianMs >= 0 && s.Answered > 0)
        && s.StartLevel is >= 1 and <= EarLevels.Max && s.EndLevel is >= 1 and <= EarLevels.Max;
}

/// <summary>
/// The MusicXML of a Play it back phrase (docs/ux.md "Play it back", Show notes): one staff with a single clef, the notes
/// as quarter notes in order, no time signature and no bar line, for Verovio to engrave. The notes are
/// <see cref="NoteId"/>(0), (1)… in order.
/// </summary>
public static class EarScore
{
    public static string NoteId(int index) => "ear-n" + index.ToString(CultureInfo.InvariantCulture);

    public static string MusicXml(EarPhrase phrase)
    {
        ArgumentNullException.ThrowIfNull(phrase);
        var (sign, line) = phrase.Clef == Clef.Treble ? ("G", 2) : ("F", 4);
        var notes = new StringBuilder();
        for (var i = 0; i < phrase.Notes.Count; i++)
        {
            var n = phrase.Notes[i];
            notes.Append(CultureInfo.InvariantCulture,
                $"<note id=\"{NoteId(i)}\"><pitch><step>{n.Step}</step><octave>{n.Octave}</octave></pitch><duration>1</duration><type>quarter</type></note>");
        }

        return $"""
            <?xml version="1.0" encoding="UTF-8"?>
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name print-object="no">Play it back</part-name></score-part></part-list>
              <part id="P1">
                <measure number="1">
                  <attributes>
                    <divisions>1</divisions>
                    <key><fifths>0</fifths></key>
                    <clef><sign>{sign}</sign><line>{line}</line></clef>
                  </attributes>
                  {notes}
                  <barline location="right"><bar-style>none</bar-style></barline>
                </measure>
              </part>
            </score-partwise>
            """;
    }
}
