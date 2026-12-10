/// A note message from any input source, already normalized by rule R2:
/// note-on with velocity 0 is a release.
public enum NoteMessage: Sendable, Equatable {
    case on(pitch: UInt8, velocity: UInt8)
    case off(pitch: UInt8)
}

/// Decodes Universal MIDI Packets (as delivered by `MIDIEventList`) and MIDI 1.0 byte streams.
/// Channels and groups are ignored (R2).
public enum MIDIDecoder {
    /// Number of 32-bit words in a UMP whose first word is `word`.
    public static func packetWordCount(_ word: UInt32) -> Int {
        switch word >> 28 {
        case 0x0, 0x1, 0x2, 0x6, 0x7: 1
        case 0x3, 0x4, 0x8, 0x9, 0xA: 2
        case 0xB, 0xC: 3
        default: 4
        }
    }

    /// Decodes a sequence of UMP words, which may hold several packets.
    public static func decode(words: [UInt32]) -> [NoteMessage] {
        var messages: [NoteMessage] = []
        var index = 0
        while index < words.count {
            let count = packetWordCount(words[index])
            let packet = Array(words[index..<min(index + count, words.count)])
            if let message = decode(packet: packet) {
                messages.append(message)
            }
            index += count
        }
        return messages
    }

    /// What a piano was sent, for the fake piano's demo-out log: `+60` note-on, `-60` note-off and
    /// `cc123` for a control change (123 = all notes off). Other messages are left out.
    public static func describe(words: [UInt32]) -> [String] {
        var entries: [String] = []
        var index = 0
        while index < words.count {
            let count = packetWordCount(words[index])
            let packet = Array(words[index..<min(index + count, words.count)])
            let type = packet[0] >> 28
            if type == 0x2 || type == 0x4, (packet[0] >> 20) & 0xF == 0xB {
                entries.append("cc\((packet[0] >> 8) & 0x7F)")
            } else if let message = decode(packet: packet) {
                switch message {
                case .on(let pitch, _): entries.append("+\(pitch)")
                case .off(let pitch): entries.append("-\(pitch)")
                }
            }
            index += count
        }
        return entries
    }

    /// The sustain pedal (control change 64) values in a sequence of UMP words, in order, as
    /// 7-bit values (a MIDI 2.0 32-bit value is scaled down). Takes record these.
    public static func sustain(words: [UInt32]) -> [UInt8] {
        var values: [UInt8] = []
        var index = 0
        while index < words.count {
            let count = packetWordCount(words[index])
            let packet = Array(words[index..<min(index + count, words.count)])
            let type = packet[0] >> 28
            if (packet[0] >> 20) & 0xF == 0xB, (packet[0] >> 8) & 0x7F == 64 {
                if type == 0x2 {
                    values.append(UInt8(packet[0] & 0x7F))
                } else if type == 0x4, packet.count >= 2 {
                    values.append(UInt8(packet[1] >> 25))
                }
            }
            index += count
        }
        return values
    }

    /// Decodes one UMP: MIDI 1.0 channel voice (type 0x2) or MIDI 2.0 channel voice (type 0x4).
    public static func decode(packet: [UInt32]) -> NoteMessage? {
        guard let first = packet.first else { return nil }
        let type = first >> 28
        let status = UInt8((first >> 20) & 0xF)
        let pitch = UInt8((first >> 8) & 0x7F)
        switch type {
        case 0x2:
            return note(status: status, pitch: pitch, velocity: UInt8(first & 0x7F))
        case 0x4:
            guard packet.count >= 2 else { return nil }
            let velocity16 = UInt16(packet[1] >> 16)
            // Scale 16-bit velocity to 7 bits; any non-zero velocity stays non-zero.
            let velocity = velocity16 == 0 ? 0 : max(1, UInt8(velocity16 >> 9))
            return note(status: status, pitch: pitch, velocity: velocity)
        default:
            return nil
        }
    }

    /// Decodes MIDI 1.0 bytes with running status. System messages are skipped.
    public static func decode(bytes: [UInt8]) -> [NoteMessage] {
        var messages: [NoteMessage] = []
        var runningStatus: UInt8?
        var data: [UInt8] = []
        for byte in bytes {
            if byte >= 0xF8 {
                continue
            }
            if byte & 0x80 != 0 {
                runningStatus = byte < 0xF0 ? byte : nil
                data.removeAll()
                continue
            }
            guard let status = runningStatus else { continue }
            data.append(byte)
            let needed = (status & 0xF0 == 0xC0 || status & 0xF0 == 0xD0) ? 1 : 2
            guard data.count == needed else { continue }
            if needed == 2, let message = note(status: status >> 4, pitch: data[0], velocity: data[1]) {
                messages.append(message)
            }
            data.removeAll()
        }
        return messages
    }

    private static func note(status: UInt8, pitch: UInt8, velocity: UInt8) -> NoteMessage? {
        switch status {
        case 0x9: velocity == 0 ? .off(pitch: pitch) : .on(pitch: pitch, velocity: velocity)
        case 0x8: .off(pitch: pitch)
        default: nil
        }
    }
}

/// Encodes MIDI 1.0 channel voice messages as UMP words (type 0x2), for output to a piano.
public enum MIDIEncoder {
    public static func noteOn(pitch: UInt8, velocity: UInt8, channel: UInt8 = 0, group: UInt8 = 0) -> UInt32 {
        word(status: 0x9, channel: channel, group: group, data1: pitch, data2: velocity)
    }

    public static func noteOff(pitch: UInt8, channel: UInt8 = 0, group: UInt8 = 0) -> UInt32 {
        word(status: 0x8, channel: channel, group: group, data1: pitch, data2: 0)
    }

    /// Control change 123 (all notes off).
    public static func allNotesOff(channel: UInt8 = 0, group: UInt8 = 0) -> UInt32 {
        word(status: 0xB, channel: channel, group: group, data1: 123, data2: 0)
    }

    /// Control change 64 (sustain pedal): 127 down, 0 up.
    public static func sustain(down: Bool, channel: UInt8 = 0, group: UInt8 = 0) -> UInt32 {
        word(status: 0xB, channel: channel, group: group, data1: 64, data2: down ? 127 : 0)
    }

    private static func word(status: UInt8, channel: UInt8, group: UInt8, data1: UInt8, data2: UInt8) -> UInt32 {
        (0x2 << 28) | (UInt32(group & 0xF) << 24) | (UInt32(status) << 20) | (UInt32(channel & 0xF) << 16)
            | (UInt32(data1 & 0x7F) << 8) | UInt32(data2 & 0x7F)
    }
}
