using System.Diagnostics;
using PianoCoach.Input;

namespace PianoCoach.Tests;

public class PianoOutTests
{
    // The FP-10 over Bluetooth: an unpaired PC's writes without response "succeed" but nothing sounds; only the check
    // write with response shows the refusal (ATT 0x05), and after in-app pairing it succeeds.
    [Fact]
    public void ABluetoothPianoThatRefusesMidiFromAnUnpairedPcIsReported()
    {
        Assert.Null(BleMidiOutCheck.Problem(success: true, reachable: true, protocolError: null, paired: true));
        Assert.Equal("it only takes MIDI from a paired PC and pairing did not succeed",
            BleMidiOutCheck.Problem(success: false, reachable: true, BleMidiOutCheck.InsufficientAuthentication, paired: false));
        Assert.Equal("it refuses MIDI from this PC even though it is paired",
            BleMidiOutCheck.Problem(success: false, reachable: true, BleMidiOutCheck.InsufficientEncryption, paired: true));
        Assert.Equal("it did not answer a test MIDI write", BleMidiOutCheck.Problem(success: false, reachable: false, null, paired: true));
        // A piano that only supports writes without response (Write Not Permitted / Request Not Supported) still plays.
        Assert.Null(BleMidiOutCheck.Problem(success: false, reachable: true, protocolError: 0x03, paired: false));
        Assert.Null(BleMidiOutCheck.Problem(success: false, reachable: true, protocolError: 0x06, paired: false));
    }

    // Any other failed check write is a real failure, not an unsupported write: the demo plays on the PC.
    [Theory]
    [InlineData((byte)0x08, "it rejected a test MIDI write (ATT error 0x08)")]
    [InlineData((byte)0x0D, "it rejected a test MIDI write (ATT error 0x0D)")]
    [InlineData((byte)0x0E, "it rejected a test MIDI write (ATT error 0x0E)")]
    [InlineData(null, "a test MIDI write failed (AccessDenied)")]
    public void OtherFailedCheckWritesKeepTheirReason(byte? protocolError, string problem) =>
        Assert.Equal(problem, BleMidiOutCheck.Problem(success: false, reachable: true, protocolError, paired: true, "AccessDenied"));

    [Fact]
    public void ReleaseAllAttemptsEveryHeldNoteAndCc123BeforeReportingFailure()
    {
        using var output = new FailingOutput();
        output.Send([0x90, 60, 90]);
        output.Send([0x90, 64, 90]);
        output.FailOff60 = true;

        Assert.IsType<IOException>(Record.Exception(output.ReleaseAll));
        Assert.Equal(new byte[][] { [0x80, 60, 0], [0x80, 64, 0], [0xB0, 64, 0], [0xB0, 123, 0] }, output.Attempts.Skip(2));
    }

    [Fact]
    public void FailedNoteOffStaysTrackedForTheNextReleaseAttempt()
    {
        using var output = new FailingOutput();
        output.Send([0x90, 60, 90]);
        output.FailOff60 = true;
        Assert.NotNull(Record.Exception(() => output.Send([0x80, 60, 0])));

        output.FailOff60 = false;
        output.Attempts.Clear();
        output.ReleaseAll();

        Assert.Equal(new byte[][] { [0x80, 60, 0], [0xB0, 64, 0], [0xB0, 123, 0] }, output.Attempts);
    }

    [Fact]
    public void DisposeNeverThrowsButKeepsAnUnconfirmedRelease()
    {
        var output = new FailingOutput();
        output.Send([0x90, 60, 90]);
        output.FailOff60 = true;

        output.Dispose();

        Assert.IsType<IOException>(output.CloseError);
        Assert.Equal(new byte[][] { [0x80, 60, 0], [0xB0, 64, 0], [0xB0, 123, 0] }, output.Attempts.Skip(1));
    }

    [Fact]
    public void LossAfterAFailedReleaseKeepsTheWarningWithoutADemo()
    {
        var output = new FailingOutput();
        output.Send([0x90, 60, 90]);
        output.FailOff60 = true;
        output.FailCc123 = true;
        Assert.IsType<IOException>(Record.Exception(output.ReleaseAll)); // the demo already settled with a failed release

        output.Dispose(); // the link closes its output when the piano is lost

        var notice = PianoOut.LossNotice("FP-10", demoStopped: false, output);
        Assert.Contains("could not be confirmed", notice);
        Assert.Contains("switch the piano off and on", notice);
        Assert.DoesNotContain("demo on it stopped", notice);
    }

    [Fact]
    public void LossNoticeReportsAnIdleCloseFailureButNotAHealthyLoss()
    {
        var failing = new FailingOutput { FailCc123 = true };
        failing.Dispose();
        Assert.Contains("could not be confirmed", PianoOut.LossNotice("FP-10", false, failing));

        var healthy = new FailingOutput();
        healthy.Send([0x90, 60, 90]);
        healthy.Dispose();
        Assert.Null(healthy.CloseError);
        Assert.DoesNotContain("could not be confirmed", PianoOut.LossNotice("FP-10", false, healthy));
        Assert.Contains("demo on it stopped", PianoOut.LossNotice("FP-10", true, healthy));
        Assert.DoesNotContain("could not be confirmed", PianoOut.LossNotice("FP-10", false, null));
    }

    [Fact]
    public void QueuedOutSendsInOrderAndClosesCleanly()
    {
        var sent = new List<byte[]>();
        var output = new QueuedPianoOut(m => { lock (sent) { sent.Add(m); } return Task.CompletedTask; }, TimeSpan.FromSeconds(5));
        output.Send([0x90, 60, 90]);
        output.Send([0x80, 60, 0]);

        output.Dispose();

        Assert.Null(output.CloseError);
        Assert.Equal(new byte[][] { [0x90, 60, 90], [0x80, 60, 0], [0xB0, 64, 0], [0xB0, 123, 0] }, sent);
    }

    [Fact]
    public async Task QueuedOutReportsARefusedWriteAndThenRejectsMessages()
    {
        var faulted = new TaskCompletionSource<Exception>(TaskCreationOptions.RunContinuationsAsynchronously);
        var output = new QueuedPianoOut(_ => throw new IOException("write not accepted (ProtocolError)"), TimeSpan.FromSeconds(5));
        output.Faulted += e => faulted.TrySetResult(e);

        output.Send([0x90, 60, 90]);
        Assert.Contains("ProtocolError", (await faulted.Task.WaitAsync(TimeSpan.FromSeconds(5))).Message);

        Assert.IsType<IOException>(Record.Exception(() => output.Send([0x90, 62, 90])));
        Assert.IsType<IOException>(Record.Exception(output.ReleaseAll));
        output.Dispose();
        Assert.NotNull(output.Fault);
        Assert.IsType<IOException>(output.CloseError);
    }

    [Fact]
    public void QueuedOutCloseIsBoundedAndReportsAnUndrainedQueue()
    {
        using var stuck = new ManualResetEventSlim();
        var output = new QueuedPianoOut(_ => Task.Run(stuck.Wait), TimeSpan.FromMilliseconds(100));
        output.Send([0x90, 60, 90]);

        var clock = Stopwatch.StartNew();
        output.Dispose();
        clock.Stop();
        stuck.Set();

        Assert.True(clock.ElapsedMilliseconds < 3000, $"close took {clock.ElapsedMilliseconds} ms");
        Assert.IsType<TimeoutException>(Assert.IsType<IOException>(output.CloseError).InnerException);
    }

    private static readonly Guid A = Guid.NewGuid();
    private static readonly Guid B = Guid.NewGuid();

    [Fact]
    public void ChoosesTheOutOfTheInputsDevice()
    {
        var input = new MidiPortInfo("in", "FP-10", A);
        var other = new MidiPortInfo("o1", "FP-10", B);
        var own = new MidiPortInfo("o2", "FP-10", A);
        var gs = new MidiPortInfo("gs", "Microsoft GS Wavetable Synth", A);

        Assert.Same(own, PianoOutSelection.Choose(input, [gs, other, own]));
        Assert.Null(PianoOutSelection.Choose(input, [gs, other]));
        Assert.Null(PianoOutSelection.Choose(input, [gs]));
    }

    [Fact]
    public void FallsBackToAUniqueNameOnlyWhenContainersDoNotConflict()
    {
        var unknownIn = new MidiPortInfo("in", "FP-10", null);
        var out1 = new MidiPortInfo("o1", "FP-10", B);
        var out2 = new MidiPortInfo("o2", "FP-10", A);

        Assert.Same(out1, PianoOutSelection.Choose(unknownIn, [out1, new MidiPortInfo("x", "Other", B)]));
        Assert.Null(PianoOutSelection.Choose(unknownIn, [out1, out2]));
        Assert.Null(PianoOutSelection.Choose(new MidiPortInfo("in", "FP-10", A), [out1]));
        var unknownOut = new MidiPortInfo("o3", "FP-10", null);
        Assert.Same(unknownOut, PianoOutSelection.Choose(new MidiPortInfo("in", "FP-10", A), [unknownOut]));
    }

    [Fact]
    public async Task OpeningTellsAnAbsentOutFromAFailedOne()
    {
        var input = new MidiPortInfo("in", "FP-10", A);
        var port = new MidiPortInfo("out", "FP-10", A);
        Task<MidiPortInfo> In() => Task.FromResult(input);
        Task<IReadOnlyList<MidiPortInfo>> Outs() => Task.FromResult<IReadOnlyList<MidiPortInfo>>([port]);
        Task<IReadOnlyList<MidiPortInfo>> NoOuts() => Task.FromResult<IReadOnlyList<MidiPortInfo>>([]);

        Assert.Equal(new PianoOutResult(null, null), await PianoOutSelection.OpenAsync(In, NoOuts, _ => throw new InvalidOperationException("not called")));

        var refused = await PianoOutSelection.OpenAsync(In, Outs, _ => Task.FromResult<PianoOut?>(null));
        Assert.Null(refused.Out);
        Assert.Contains("could not be opened", refused.Problem);

        var thrown = await PianoOutSelection.OpenAsync(In, Outs, _ => throw new UnauthorizedAccessException("in use"));
        Assert.Null(thrown.Out);
        Assert.Contains("in use", thrown.Problem);

        var lookup = await PianoOutSelection.OpenAsync(In, () => throw new IOException("enumeration failed"), _ => Task.FromResult<PianoOut?>(null));
        Assert.Null(lookup.Out);
        Assert.Contains("enumeration failed", lookup.Problem);

        using var opened = new FailingOutput();
        Assert.Same(opened, (await PianoOutSelection.OpenAsync(In, Outs, _ => Task.FromResult<PianoOut?>(opened))).Out);
    }

    private sealed class FailingOutput : PianoOut
    {
        public List<byte[]> Attempts { get; } = [];
        public bool FailOff60 { get; set; }
        public bool FailCc123 { get; set; }

        protected override void Write(byte[] message)
        {
            Attempts.Add([.. message]);
            if (FailOff60 && message is [0x80, 60, 0])
            {
                throw new IOException("the first note-off could not be sent");
            }

            if (FailCc123 && message is [0xB0, 123, 0])
            {
                throw new IOException("All Notes Off could not be sent");
            }
        }
    }
}
