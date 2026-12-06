using PianoCoach.Input;
using PianoCoach.Playback;

namespace PianoCoach.Tests;

/// <summary>Input without its own sound (computer keyboard, on-screen keys) sounds on this PC as it is played.</summary>
public class NoteEchoTests
{
    private sealed class Output : IDemoOutput
    {
        public List<string> Log { get; } = [];

        public void NoteOn(int pitch) => Log.Add($"on{pitch}");

        public void NoteOff(int pitch) => Log.Add($"off{pitch}");

        public void AllNotesOff() => Log.Add("allOff");
    }

    private static void Echo(NoteEcho echo, byte[] midi)
    {
        var note = MidiParser.ParseMidi1(midi)!.Value;
        if (note.IsPlayedNote)
        {
            echo.NoteOn(note.Pitch);
        }
        else
        {
            echo.NoteOff(note.Pitch);
        }
    }

    [Fact]
    public async Task AComputerKeyboardNoteSoundsOnTheSynthUntilItsKeyIsReleased()
    {
        var output = new Output();
        using var echo = new NoteEcho(() => Task.FromResult<IDemoOutput>(output));
        await echo.WarmUp();
        var keys = new ComputerKeyboard(m => Echo(echo, m));

        keys.KeyDown('A');
        Assert.Equal(["on60"], output.Log);
        keys.KeyDown('A'); // a held key's repeat does not sound again
        keys.KeyUp('A');
        keys.KeyDown('D');
        keys.KeyUp('D');

        Assert.Equal(["on60", "off60", "on64", "off64"], output.Log);
        Assert.Equal(2, echo.Sounded);
    }

    [Fact]
    public async Task ANotePressedWhileTheSynthOpensSoundsWhenItIsReadyOnlyIfStillHeld()
    {
        var output = new Output();
        var open = new TaskCompletionSource<IDemoOutput>();
        using var echo = new NoteEcho(() => open.Task);

        echo.NoteOn(60);
        echo.NoteOn(62);
        echo.NoteOff(62);
        open.SetResult(output);
        await echo.WarmUp();

        Assert.Equal(["on60"], output.Log);
    }

    [Fact]
    public async Task ReleaseAllStopsHeldNotesAndAFailedOpenIsRetried()
    {
        var output = new Output();
        var attempts = 0;
        var failures = new List<Exception>();
        using var echo = new NoteEcho(() => ++attempts == 1
            ? Task.FromException<IDemoOutput>(new InvalidOperationException("no synth"))
            : Task.FromResult<IDemoOutput>(output));
        echo.Failed += failures.Add;

        await echo.WarmUp();
        Assert.Single(failures);
        echo.NoteOn(60);
        await echo.WarmUp();
        echo.NoteOn(64);
        echo.ReleaseAll();

        Assert.Equal(["on60", "on64"], output.Log[..2]);
        Assert.Equal(["off60", "off64"], output.Log[2..4].Order());
        Assert.Equal("allOff", output.Log[^1]);
        Assert.Equal(5, output.Log.Count);
        Assert.Equal(2, attempts);
    }

    private sealed class GatedOutput : IDemoOutput
    {
        public System.Collections.Concurrent.ConcurrentQueue<string> Log { get; } = new();

        public TaskCompletionSource FirstOn { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        public ManualResetEventSlim Continue { get; } = new(false);

        public void NoteOn(int pitch)
        {
            Log.Enqueue($"on{pitch}");
            if (FirstOn.TrySetResult())
            {
                Continue.Wait(TimeSpan.FromSeconds(10));
            }
        }

        public void NoteOff(int pitch) => Log.Enqueue($"off{pitch}");

        public void AllNotesOff() => Log.Enqueue("allOff");
    }

    [Fact]
    public async Task AReleaseAllDuringTheReadyFlushIsNeverOvertakenByItsNoteOns()
    {
        var output = new GatedOutput();
        var open = new TaskCompletionSource<IDemoOutput>(TaskCreationOptions.RunContinuationsAsynchronously);
        using var echo = new NoteEcho(() => open.Task);
        echo.NoteOn(60);
        echo.NoteOn(62);
        var warmUp = echo.WarmUp();
        open.SetResult(output);
        await output.FirstOn.Task.WaitAsync(TimeSpan.FromSeconds(10)); // the flush is sounding the held notes

        var release = Task.Run(echo.ReleaseAll);
        await Task.Delay(100);
        Assert.False(release.IsCompleted); // waits for the flush instead of interleaving with it
        output.Continue.Set();
        await Task.WhenAll(release, warmUp).WaitAsync(TimeSpan.FromSeconds(10));
        echo.NoteOff(62);

        var log = output.Log.ToArray();
        Assert.Equal(["on60", "on62"], log[..2].Order());
        Assert.Equal(["off60", "off62"], log[2..4].Order());
        Assert.Equal(["allOff"], log[4..]);
    }
}
