using System.Text.Json;

namespace PianoCoach.Practice;

/// <summary>
/// A profile's finished note reading sets (docs/ux.md "Note reading drill"): newest first, at most <see cref="MaxSets"/>,
/// in <c>drill-{profile}.json</c> next to its practice history; never uploaded.
/// </summary>
public static class DrillHistory
{
    public const int MaxSets = 500;
    private const int Version = 1;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
    };

    private sealed record DrillDocument(int Version, IReadOnlyList<DrillRecord> Sets);

    /// <summary><paramref name="sets"/> plus <paramref name="set"/> (replacing one with its id), newest first; only the newest <see cref="MaxSets"/> are kept.</summary>
    public static IReadOnlyList<DrillRecord> Add(IReadOnlyList<DrillRecord> sets, DrillRecord set)
    {
        ArgumentNullException.ThrowIfNull(sets);
        ArgumentNullException.ThrowIfNull(set);
        return [.. NewestFirst(sets.Where(s => s.Id != set.Id).Append(set)).Take(MaxSets)];
    }

    public static IEnumerable<DrillRecord> NewestFirst(IEnumerable<DrillRecord> sets) =>
        sets.OrderByDescending(s => s.FinishedAt).ThenBy(s => s.Id, StringComparer.Ordinal);

    /// <summary>The level a new set starts at: where the newest set ended, else 1.</summary>
    public static int StartLevel(IReadOnlyList<DrillRecord> sets) => sets.Count > 0 ? NewestFirst(sets).First().EndLevel : 1;

    /// <summary>A set in one line, as on the Home card: "92 % · 1.4 s · Bass" (the level it ended on, of <paramref name="bank"/>: note reading unless given).</summary>
    public static string Brief(DrillRecord s, DrillBank? bank = null)
    {
        ArgumentNullException.ThrowIfNull(s);
        var level = (bank ?? DrillLevels.Bank).Name(s.EndLevel);
        return s.Accuracy is { } a && s.MedianMs is { } m
            ? string.Create(System.Globalization.CultureInfo.InvariantCulture, $"{Math.Round(a * 100)} % · {m / 1000.0:0.0} s · {level}")
            : $"No answers · {level}";
    }

    public static string Encode(IReadOnlyList<DrillRecord> sets) => JsonSerializer.Serialize(new DrillDocument(Version, sets), Json);

    /// <summary>The sets in <paramref name="text"/>; throws <see cref="FormatException"/> if it is not a drill file of this version.</summary>
    public static IReadOnlyList<DrillRecord> Decode(string text)
    {
        DrillDocument? doc;
        try
        {
            doc = JsonSerializer.Deserialize<DrillDocument>(text, Json);
        }
        catch (JsonException e)
        {
            throw new FormatException("Not a note reading file.", e);
        }

        if (doc is null || doc.Version != Version || doc.Sets is null || doc.Sets.Any(s => s is null || !IsValid(s)))
        {
            throw new FormatException("Not a note reading file of a known version.");
        }

        return [.. NewestFirst(doc.Sets).Take(MaxSets)];
    }

    /// <summary>Every value of the set is one the app can save and show; <see cref="Decode"/> rejects a file with any other.</summary>
    public static bool IsValid(DrillRecord s) =>
        !string.IsNullOrWhiteSpace(s.Id) && s.FinishedAt.Year is >= 2000 and <= 9000
        && s.Answered >= 0 && s.RightFirstTry >= 0 && s.RightFirstTry <= s.Answered
        && (s.MedianMs is null ? s.Answered == 0 : s.MedianMs >= 0 && s.Answered > 0)
        && s.StartLevel is >= 1 and <= DrillLevels.Max && s.EndLevel is >= 1 and <= DrillLevels.Max
        && s.Misses is not null && s.Misses.All(m => !string.IsNullOrWhiteSpace(m.Key) && m.Value >= 1);
}
