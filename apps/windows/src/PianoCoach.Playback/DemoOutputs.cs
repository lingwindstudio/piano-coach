using PianoCoach.Input;

namespace PianoCoach.Playback;

/// <summary>
/// The demo on the connected piano (MIDI note-on/note-off at the written dynamics and the written sustain pedal, CC64,
/// on channel 1). At the end of a run it releases every note it switched on, then sends Sustain Off (CC64 0) and All
/// Notes Off (CC123) on each channel used (R7.2).
/// </summary>
public sealed class PianoDemoOutput(PianoOut piano) : IDemoOutput
{
    public void NoteOn(int pitch) => NoteOn(pitch, PianoCoach.Score.PlaybackNote.UnmarkedVelocity);

    public void NoteOn(int pitch, int velocity) => piano.Send([0x90, (byte)pitch, (byte)Math.Clamp(velocity, 1, 127)]);

    public void Sustain(bool down) => piano.Send([0xB0, 64, (byte)(down ? 127 : 0)]);

    public void NoteOff(int pitch) => piano.Send([0x80, (byte)pitch, 0]);

    public void AllNotesOff() => piano.ReleaseAll();
}

/// <summary>A demo sink that makes no sound (fake-piano test mode); counts what it was asked to play.</summary>
public sealed class SilentDemoOutput : IDemoOutput
{
    private int _messages;

    public int Messages => Volatile.Read(ref _messages);

    public void NoteOn(int pitch) => Interlocked.Increment(ref _messages);

    public void NoteOff(int pitch) => Interlocked.Increment(ref _messages);

    public void Sustain(bool down) => Interlocked.Increment(ref _messages);
}
