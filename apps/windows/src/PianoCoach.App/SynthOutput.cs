using PianoCoach.Playback;
using Windows.Devices.Midi;

namespace PianoCoach.App;

/// <summary>Demo output on the built-in Microsoft GS Wavetable Synth: written dynamics as velocity, the sustain pedal as CC64.</summary>
public sealed class SynthOutput(MidiSynthesizer synth) : IDemoOutput, IDisposable
{
    public static async Task<IDemoOutput> OpenAsync() =>
        new SynthOutput(await MidiSynthesizer.CreateAsync()
            ?? throw new InvalidOperationException("The Windows MIDI synthesizer is not available."));

    public void NoteOn(int pitch) => NoteOn(pitch, PianoCoach.Score.PlaybackNote.UnmarkedVelocity);

    public void NoteOn(int pitch, int velocity) => synth.SendMessage(new MidiNoteOnMessage(0, (byte)pitch, (byte)Math.Clamp(velocity, 1, 127)));

    public void Sustain(bool down) => synth.SendMessage(new MidiControlChangeMessage(0, 64, (byte)(down ? 127 : 0)));

    public void NoteOff(int pitch) => synth.SendMessage(new MidiNoteOffMessage(0, (byte)pitch, 0));

    public void AllNotesOff()
    {
        Sustain(false);
        synth.SendMessage(new MidiControlChangeMessage(0, 123, 0));
    }

    public void Dispose() => synth.Dispose();
}
