namespace PianoCoach.Input;

public enum NoteKind { On, Off }

/// <summary>A note message from any source. Only <see cref="IsPlayedNote"/> messages are graded (R2).</summary>
public readonly record struct NoteMessage(NoteKind Kind, int Pitch, int Velocity, int Channel)
{
    public bool IsPlayedNote => Kind == NoteKind.On && Velocity > 0;
}

/// <summary>Turns MIDI 1.0 bytes and MIDI 2.0 UMP words into note messages (R2). Channels are kept but not used for grading.</summary>
public static class MidiParser
{
    /// <summary>Parses one complete MIDI 1.0 channel message (status byte first). Returns null for non-note messages.</summary>
    public static NoteMessage? ParseMidi1(ReadOnlySpan<byte> message)
    {
        if (message.Length < 3)
        {
            return null;
        }

        var status = message[0];
        var channel = status & 0x0F;
        var pitch = message[1] & 0x7F;
        var velocity = message[2] & 0x7F;
        return (status & 0xF0) switch
        {
            0x90 when velocity > 0 => new NoteMessage(NoteKind.On, pitch, velocity, channel),
            0x90 => new NoteMessage(NoteKind.Off, pitch, 0, channel),
            0x80 => new NoteMessage(NoteKind.Off, pitch, velocity, channel),
            _ => null,
        };
    }

    /// <summary>The value (0–127) of a MIDI 1.0 sustain pedal message (control change 64), or null for any other message.</summary>
    public static int? ParsePedal(ReadOnlySpan<byte> message) =>
        message.Length >= 3 && (message[0] & 0xF0) == 0xB0 && (message[1] & 0x7F) == 64 ? message[2] & 0x7F : null;

    /// <summary>
    /// Parses a UMP packet: message type 2 (MIDI 1.0 channel voice, 1 word) or 4 (MIDI 2.0 channel voice, 2 words).
    /// MIDI 2.0 velocity (16 bit) is scaled to 0–127; a non-zero 16-bit velocity always stays &gt; 0.
    /// </summary>
    public static NoteMessage? ParseUmp(ReadOnlySpan<uint> words)
    {
        if (words.Length == 0)
        {
            return null;
        }

        var w0 = words[0];
        var type = (int)(w0 >> 28);
        var opcode = (int)(w0 >> 20) & 0xF;
        var channel = (int)(w0 >> 16) & 0xF;
        var pitch = (int)(w0 >> 8) & 0x7F;
        switch (type)
        {
            case 2:
                return ParseMidi1([(byte)((opcode << 4) | channel), (byte)pitch, (byte)(w0 & 0x7F)]);
            case 4 when words.Length >= 2:
                var v16 = (int)(words[1] >> 16);
                var v7 = v16 == 0 ? 0 : Math.Max(1, v16 >> 9);
                return opcode switch
                {
                    0x9 when v16 > 0 => new NoteMessage(NoteKind.On, pitch, v7, channel),
                    0x9 => new NoteMessage(NoteKind.Off, pitch, 0, channel),
                    0x8 => new NoteMessage(NoteKind.Off, pitch, v7, channel),
                    _ => null,
                };
            default:
                return null;
        }
    }
}
