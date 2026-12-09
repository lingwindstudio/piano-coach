using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace PianoCoach.Practice;

/// <summary>
/// A profile's takes of one piece as JSON (version 1). Each event is <c>[t, "on"|"off"|"pedal"|"cursor", value]</c>,
/// an "on" with its velocity as a fourth item.
/// </summary>
public static class TakeFile
{
    private const int Version = 1;

    public static string Encode(IReadOnlyList<Take> takes)
    {
        ArgumentNullException.ThrowIfNull(takes);
        var list = new JsonArray();
        foreach (var t in takes)
        {
            var events = new JsonArray();
            foreach (var e in t.Events)
            {
                var item = new JsonArray(e.TimeMs, KindName(e.Kind), e.Value);
                if (e.Kind == TakeEventKind.On)
                {
                    item.Add(e.Velocity);
                }

                events.Add(item);
            }

            list.Add(new JsonObject
            {
                ["id"] = t.Id,
                ["scoreId"] = t.ScoreId,
                ["recordedAt"] = t.RecordedAt.ToString("O", CultureInfo.InvariantCulture),
                ["hands"] = t.Hands,
                ["section"] = t.Section is { } s ? new JsonObject { ["from"] = s.From, ["to"] = s.To, ["fromOccurrence"] = s.FromOccurrence } : null,
                ["tempoPercent"] = t.TempoPercent,
                ["accuracy"] = t.Accuracy,
                ["kept"] = t.Kept,
                ["events"] = events,
            });
        }

        return new JsonObject { ["version"] = Version, ["takes"] = list }.ToJsonString();
    }

    /// <summary>
    /// The takes in <paramref name="text"/>, newest first; a take that is not well formed (<see cref="Takes.IsValid"/>)
    /// is left out. Throws <see cref="FormatException"/> if it is not a takes file of this version.
    /// </summary>
    public static IReadOnlyList<Take> Decode(string text)
    {
        JsonNode? root;
        try
        {
            root = JsonNode.Parse(text);
        }
        catch (JsonException e)
        {
            throw new FormatException("Not a takes file.", e);
        }

        if (root is not JsonObject doc || !TryInt(doc["version"], out var version) || version != Version || doc["takes"] is not JsonArray list)
        {
            throw new FormatException("Not a takes file of a known version.");
        }

        var takes = new List<Take>();
        foreach (var node in list)
        {
            if (TryTake(node, out var take) && Takes.IsValid(take) && takes.All(t => t.Id != take.Id))
            {
                takes.Add(take);
            }
        }

        return [.. Takes.NewestFirst(takes)];
    }

    private static string KindName(TakeEventKind kind) => kind switch
    {
        TakeEventKind.On => "on",
        TakeEventKind.Off => "off",
        TakeEventKind.Pedal => "pedal",
        _ => "cursor",
    };

    private static bool TryTake(JsonNode? node, out Take take)
    {
        take = null!;
        if (node is not JsonObject o
            || !TryString(o["id"], out var id) || !TryString(o["scoreId"], out var scoreId) || !TryString(o["hands"], out var hands)
            || !TryString(o["recordedAt"], out var at)
            || !DateTimeOffset.TryParseExact(at, "O", CultureInfo.InvariantCulture, DateTimeStyles.None, out var recordedAt)
            || !TryDouble(o["accuracy"], out var accuracy) || o["kept"] is not JsonValue keptValue || !keptValue.TryGetValue<bool>(out var kept)
            || o["events"] is not JsonArray items)
        {
            return false;
        }

        Section? section = null;
        if (o["section"] is JsonObject s)
        {
            if (!TryInt(s["from"], out var from) || !TryInt(s["to"], out var to) || !TryInt(s["fromOccurrence"], out var occurrence))
            {
                return false;
            }

            section = new Section(from, to, occurrence);
        }
        else if (o["section"] is not null)
        {
            return false;
        }

        int? tempo = null;
        if (o["tempoPercent"] is { } tempoNode)
        {
            if (!TryInt(tempoNode, out var t))
            {
                return false;
            }

            tempo = t;
        }

        var events = new List<TakeEvent>(items.Count);
        foreach (var item in items)
        {
            if (item is not JsonArray e || e.Count < 3 || !TryLong(e[0], out var time) || !TryString(e[1], out var kindName) || !TryInt(e[2], out var value))
            {
                return false;
            }

            TakeEventKind kind;
            var velocity = 0;
            switch (kindName)
            {
                case "on" when e.Count == 4 && TryInt(e[3], out velocity):
                    kind = TakeEventKind.On;
                    break;
                case "off" when e.Count == 3:
                    kind = TakeEventKind.Off;
                    break;
                case "pedal" when e.Count == 3:
                    kind = TakeEventKind.Pedal;
                    break;
                case "cursor" when e.Count == 3:
                    kind = TakeEventKind.Cursor;
                    break;
                default:
                    return false;
            }

            events.Add(new TakeEvent(time, kind, value, velocity));
        }

        take = new Take(id, scoreId, recordedAt, hands, section, tempo, accuracy, kept, events);
        return true;
    }

    private static bool TryString(JsonNode? n, out string value)
    {
        value = "";
        return n is JsonValue v && v.TryGetValue(out value!);
    }

    private static bool TryLong(JsonNode? n, out long value)
    {
        value = 0;
        return n is JsonValue v && v.GetValueKind() == JsonValueKind.Number && v.TryGetValue(out value);
    }

    private static bool TryInt(JsonNode? n, out int value)
    {
        value = 0;
        return n is JsonValue v && v.GetValueKind() == JsonValueKind.Number && v.TryGetValue(out value);
    }

    private static bool TryDouble(JsonNode? n, out double value)
    {
        value = 0;
        return n is JsonValue v && v.GetValueKind() == JsonValueKind.Number && v.TryGetValue(out value);
    }
}

/// <summary>
/// A take as a Standard MIDI File (docs/ux.md "Record and compare"): format 0, one track, 1000 ticks per quarter at
/// 60 bpm so one tick is one millisecond, as recorded (no shortened gaps), notes and pedal on channel 1.
/// </summary>
public static class TakeMidiFile
{
    public static byte[] Write(Take take)
    {
        ArgumentNullException.ThrowIfNull(take);
        var track = new List<byte> { 0x00, 0xFF, 0x51, 0x03, 0x0F, 0x42, 0x40 };
        long last = 0;
        foreach (var e in take.Events)
        {
            byte[] message = e.Kind switch
            {
                TakeEventKind.On => [0x90, (byte)e.Value, (byte)e.Velocity],
                TakeEventKind.Off => [0x80, (byte)e.Value, 0x40],
                TakeEventKind.Pedal => [0xB0, 64, (byte)e.Value],
                _ => [],
            };
            if (message.Length == 0)
            {
                continue;
            }

            var time = Math.Max(e.TimeMs, last);
            WriteVarLength(track, time - last);
            last = time;
            track.AddRange(message);
        }

        track.AddRange([0x00, 0xFF, 0x2F, 0x00]);
        var file = new List<byte>(14 + 8 + track.Count);
        file.AddRange("MThd"u8.ToArray());
        file.AddRange([0, 0, 0, 6, 0, 0, 0, 1, 0x03, 0xE8]);
        file.AddRange("MTrk"u8.ToArray());
        file.AddRange([(byte)(track.Count >> 24), (byte)(track.Count >> 16), (byte)(track.Count >> 8), (byte)track.Count]);
        file.AddRange(track);
        return [.. file];
    }

    /// <summary>"&lt;piece&gt; &lt;yyyy-mm-dd hh.mm&gt;.mid", with characters a file name cannot have replaced.</summary>
    public static string FileName(string pieceTitle, DateTimeOffset recordedAt)
    {
        ArgumentNullException.ThrowIfNull(pieceTitle);
        var invalid = Path.GetInvalidFileNameChars();
        var title = new string([.. pieceTitle.Select(c => invalid.Contains(c) || char.IsControl(c) ? '_' : c)]).Trim().TrimEnd('.');
        return $"{(title.Length > 0 ? title : "Take")} {recordedAt.ToString("yyyy-MM-dd HH.mm", CultureInfo.InvariantCulture)}.mid";
    }

    private static void WriteVarLength(List<byte> bytes, long value)
    {
        var buffer = new Stack<byte>();
        buffer.Push((byte)(value & 0x7F));
        while ((value >>= 7) > 0)
        {
            buffer.Push((byte)((value & 0x7F) | 0x80));
        }

        bytes.AddRange(buffer);
    }
}
