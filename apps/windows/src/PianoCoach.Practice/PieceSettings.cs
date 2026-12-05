using System.Text.Json;
using System.Text.Json.Serialization;

namespace PianoCoach.Practice;

/// <summary>
/// A piece's practice settings for one profile (W33; R10.8, R14.7): what the practice settings card shows when the piece
/// opens. <see cref="Hands"/> is "Both", "Right" or "Left"; <see cref="Mode"/> is "Wait" or "Tempo". The section's
/// measures are kept even while <see cref="SectionOn"/> is off, as the card keeps them.
/// </summary>
public sealed record PieceSettings(
    string Hands,
    bool SectionOn,
    int From,
    int FromPass,
    int To,
    string Mode,
    int Goal,
    int TempoPercent,
    bool Metronome,
    bool Ladder,
    bool Chunks,
    bool HandsInTurn)
{
    public const int MinTempo = 50;
    public const int MaxTempo = 120;

    /// <summary>
    /// Settings the card can show: known hands and mode, a section from measure 0 (a pickup, R10.7) with from ≤ to,
    /// goal 1–100, tempo 50–120 %, and never chunks with hands in turn (R13).
    /// </summary>
    public bool IsValid =>
        Hands is "Both" or "Right" or "Left" && Mode is "Wait" or "Tempo"
        && From >= 0 && To >= From && FromPass >= 1
        && Goal is >= 1 and <= 100 && TempoPercent is >= MinTempo and <= MaxTempo
        && !(Chunks && HandsInTurn);
}

/// <summary>
/// Every profile's settings for every piece in one small JSON file, read and written on the UI thread like the zoom.
/// A file that cannot be read now (locked, no access) is never overwritten: changes stay in memory and are merged in by the
/// next read or change that can reach it. A file that is not a settings file is set aside as <c>.unreadable</c> before a new one is written; a
/// single invalid entry in it is dropped. Writes go to a temporary file that then replaces the old one.
/// </summary>
public sealed class PieceSettingsStore(string path)
{
    private const int Version = 1;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        RespectNullableAnnotations = true,
        RespectRequiredConstructorParameters = true,
    };

    private Dictionary<string, Dictionary<string, PieceSettings>>? _saved;
    private readonly Dictionary<(string Profile, string Score), PieceSettings> _pending = [];
    private readonly HashSet<string> _forgotten = [];
    private bool _saveFailing;

    /// <summary>Why the last <see cref="Remember"/> could not save (null once it saved).</summary>
    public string? LastError { get; private set; }

    /// <summary>True if the last <see cref="Remember"/> failed and the one before it did not: worth one notice.</summary>
    public bool NewSaveFailure { get; private set; }

    /// <summary>The settings <paramref name="profileId"/> last used on <paramref name="scoreId"/>, or null if there are none.</summary>
    public PieceSettings? For(string profileId, string scoreId)
    {
        if (_pending.TryGetValue((profileId, scoreId), out var s))
        {
            return s;
        }

        if (_forgotten.Contains(profileId))
        {
            return null;
        }

        // A read that failed before is tried again; once it works, changes still waiting are written too.
        if (TryLoad() && (_pending.Count > 0 || _forgotten.Count > 0))
        {
            Save();
        }

        return _saved?.GetValueOrDefault(profileId)?.GetValueOrDefault(scoreId);
    }

    /// <summary>Remembers the settings; true if they are on disk, false if they are only kept until the file can be written.</summary>
    public bool Remember(string profileId, string scoreId, PieceSettings settings)
    {
        if (!settings.IsValid)
        {
            throw new ArgumentException("These settings cannot be kept.", nameof(settings));
        }

        _pending[(profileId, scoreId)] = settings;
        return Save();
    }

    /// <summary>Forgets every piece's settings of a deleted profile; true once that is on disk.</summary>
    public bool Forget(string profileId)
    {
        foreach (var key in _pending.Keys.Where(k => k.Profile == profileId).ToList())
        {
            _pending.Remove(key);
        }

        _forgotten.Add(profileId);
        return Save();
    }

    private bool Save()
    {
        if (!TryLoad())
        {
            return Failed();
        }

        var next = _saved!.Where(kv => !_forgotten.Contains(kv.Key))
            .ToDictionary(kv => kv.Key, kv => new Dictionary<string, PieceSettings>(kv.Value));
        foreach (var ((profile, score), value) in _pending)
        {
            if (!next.TryGetValue(profile, out var pieces))
            {
                next[profile] = pieces = [];
            }

            pieces[score] = value;
        }

        var temp = path + ".tmp";
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(Path.GetFullPath(path))!);
            File.WriteAllText(temp, Encode(next));
            File.Move(temp, path, overwrite: true);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            LastError = ex.Message;
            return Failed();
        }

        _saved = next;
        _pending.Clear();
        _forgotten.Clear();
        LastError = null;
        _saveFailing = NewSaveFailure = false;
        return true;
    }

    public static string Encode(IReadOnlyDictionary<string, Dictionary<string, PieceSettings>> profiles) =>
        JsonSerializer.Serialize(new SettingsDocument(Version, profiles
            .OrderBy(kv => kv.Key, StringComparer.Ordinal)
            .ToDictionary(kv => kv.Key, kv => (Dictionary<string, PieceSettings?>?)kv.Value
                .OrderBy(p => p.Key, StringComparer.Ordinal).ToDictionary(p => p.Key, p => (PieceSettings?)p.Value))), Json);

    /// <summary>The settings in <paramref name="text"/> without any invalid entry; false if it is not a settings file of this version.</summary>
    public static bool TryDecode(string text, out Dictionary<string, Dictionary<string, PieceSettings>> profiles)
    {
        profiles = [];
        SettingsDocument? doc;
        try
        {
            doc = JsonSerializer.Deserialize<SettingsDocument>(text, Json);
        }
        catch (JsonException)
        {
            return false;
        }

        if (doc is null || doc.Version != Version || doc.Profiles is null)
        {
            return false;
        }

        foreach (var (profile, pieces) in doc.Profiles)
        {
            var kept = new Dictionary<string, PieceSettings>();
            foreach (var (score, value) in pieces ?? [])
            {
                if (value is { IsValid: true })
                {
                    kept[score] = value;
                }
            }

            if (kept.Count > 0)
            {
                profiles[profile] = kept;
            }
        }

        return true;
    }

    private bool Failed()
    {
        NewSaveFailure = !_saveFailing;
        _saveFailing = true;
        return false;
    }

    private bool TryLoad()
    {
        if (_saved is not null)
        {
            return true;
        }

        try
        {
            if (!File.Exists(path))
            {
                _saved = [];
                return true;
            }

            if (!TryDecode(File.ReadAllText(path), out var profiles))
            {
                File.Move(path, path + ".unreadable", overwrite: true);
            }

            _saved = profiles;
            return true;
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            LastError = ex.Message;
            return false;
        }
    }

    private sealed record SettingsDocument(
        int Version,
        [property: JsonPropertyName("profiles")] IReadOnlyDictionary<string, Dictionary<string, PieceSettings?>?>? Profiles);
}
