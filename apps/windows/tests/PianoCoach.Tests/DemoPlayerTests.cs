using PianoCoach.Playback;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>Demo lifetime with a fake output: pending starts, replacement and Stop→Start release order.</summary>
public class DemoPlayerTests
{
    private sealed class FakeOutput : IDemoOutput
    {
        private readonly List<string> _log = [];

        public void NoteOn(int pitch) => Add($"on{pitch}");

        public void NoteOff(int pitch) => Add($"off{pitch}");

        private void Add(string entry)
        {
            lock (_log)
            {
                _log.Add(entry);
            }
        }

        public string[] Log
        {
            get
            {
                lock (_log)
                {
                    return [.. _log];
                }
            }
        }
    }

    private static DemoPlan Plan(int pitch, double offMs) => new([new PlaybackNote(0, offMs, pitch, 1, [$"n{pitch}"])]);

    // These tests check order, not latency: Stopped arrives after thread-pool hops (the run's release, then Stop's
    // continuation), which a loaded CI runner running the suite in parallel can delay by seconds.
    private const int TimeoutMs = 30_000;

    private static void WaitUntil(Func<bool> condition)
    {
        var deadline = DateTime.UtcNow.AddMilliseconds(TimeoutMs);
        while (!condition())
        {
            Assert.True(DateTime.UtcNow < deadline, "timed out");
            Thread.Sleep(5);
        }
    }

    [Fact]
    public async Task StopCancelsAPendingStart()
    {
        var output = new FakeOutput();
        var open = new TaskCompletionSource<IDemoOutput>();
        using var player = new DemoPlayer(() => open.Task, a => a());
        var stopped = 0;
        player.Stopped += () => Interlocked.Increment(ref stopped);

        var start = player.StartAsync(Plan(60, 20));
        Assert.True(player.Active);
        player.Stop();
        WaitUntil(() => Volatile.Read(ref stopped) == 1);
        Assert.False(player.Active);

        open.SetResult(output);
        Assert.False(await start);
        Thread.Sleep(50);
        Assert.Empty(output.Log);
    }

    [Fact]
    public async Task ALaterStartReplacesAPendingOne()
    {
        var output = new FakeOutput();
        var open = new TaskCompletionSource<IDemoOutput>();
        using var player = new DemoPlayer(() => open.Task, a => a());
        var played = new List<int>();
        player.ActionPlayed += a =>
        {
            lock (played)
            {
                played.Add(a.Pitch);
            }
        };
        var stopped = 0;
        player.Stopped += () => Interlocked.Increment(ref stopped);

        var first = player.StartAsync(Plan(60, 20));
        var second = player.StartAsync(Plan(62, 20));
        open.SetResult(output);

        Assert.False(await first);
        Assert.True(await second);
        WaitUntil(() => Volatile.Read(ref stopped) == 1);
        Assert.Equal(["on62", "off62"], output.Log);
        lock (played)
        {
            Assert.DoesNotContain(60, played);
        }
    }

    [Fact]
    public async Task StopThenStartReleasesTheOldNoteBeforeTheSamePitchSoundsAgain()
    {
        var output = new FakeOutput();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());

        Assert.True(await player.StartAsync(Plan(60, 5000)));
        WaitUntil(() => output.Log.Length == 1);
        player.Stop();
        Assert.True(await player.StartAsync(Plan(60, 5000)));
        WaitUntil(() => output.Log.Length == 3);

        Assert.Equal(["on60", "off60", "on60"], output.Log);
        Assert.True(player.Active);
    }

    private sealed class VelocityOutput : IDemoOutput
    {
        private readonly List<string> _log = [];

        public void NoteOn(int pitch) => NoteOn(pitch, 0);

        public void NoteOn(int pitch, int velocity) => Add($"on{pitch}v{velocity}");

        public void NoteOff(int pitch) => Add($"off{pitch}");

        public void AllNotesOff() => Add("allOff");

        private void Add(string entry)
        {
            lock (_log)
            {
                _log.Add(entry);
            }
        }

        public string[] Log
        {
            get
            {
                lock (_log)
                {
                    return [.. _log];
                }
            }
        }
    }

    [Fact]
    public async Task TheSameKeyDownTwiceIsStruckAgainAndSoundsUntilItsLastRelease()
    {
        var output = new VelocityOutput();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());
        var stopped = 0;
        player.Stopped += () => Interlocked.Increment(ref stopped);

        // A take with one key down on two channels: on v60 @0, on v110 @30, off @60, off @120.
        Assert.True(await player.StartAsync(DemoPlan.FromActions([
            new(0, DemoActionKind.NoteOn, 60, [], 60),
            new(30, DemoActionKind.NoteOn, 60, [], 110),
            new(60, DemoActionKind.NoteOff, 60, []),
            new(120, DemoActionKind.NoteOff, 60, []),
        ])));
        WaitUntil(() => Volatile.Read(ref stopped) == 1);

        Assert.Equal(["on60v60", "on60v110", "off60", "allOff"], output.Log);
    }

    [Fact]
    public async Task StopReleasesAKeyDownTwiceOnce()
    {
        var output = new VelocityOutput();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());
        var stopped = 0;
        player.Stopped += () => Interlocked.Increment(ref stopped);

        Assert.True(await player.StartAsync(DemoPlan.FromActions([
            new(0, DemoActionKind.NoteOn, 60, [], 60),
            new(0, DemoActionKind.NoteOn, 60, [], 70),
            new(60_000, DemoActionKind.NoteOff, 60, []),
            new(60_000, DemoActionKind.NoteOff, 60, []),
        ])));
        WaitUntil(() => output.Log.Length == 2);
        player.Stop();
        WaitUntil(() => Volatile.Read(ref stopped) == 1);

        Assert.Equal(["on60v60", "on60v70", "off60", "allOff"], output.Log);
    }

    private sealed class FailingOutput(bool failOn, bool failOff) : IDemoOutput
    {
        private int _offs;
        private int _ons;
        private int _allOff;

        public int Offs => Volatile.Read(ref _offs);

        public int AllOff => Volatile.Read(ref _allOff);

        public void AllNotesOff() => Interlocked.Increment(ref _allOff);

        public int Ons => Volatile.Read(ref _ons);

        public void NoteOn(int pitch)
        {
            if (failOn)
            {
                throw new InvalidOperationException("note-on failed");
            }
            Interlocked.Increment(ref _ons);
        }

        public void NoteOff(int pitch)
        {
            Interlocked.Increment(ref _offs);
            if (failOff)
            {
                throw new InvalidOperationException("note-off failed");
            }
        }
    }

    /// <summary>NoteOff blocks until released, then throws.</summary>
    private sealed class GatedFailingOff : IDemoOutput
    {
        public ManualResetEventSlim On { get; } = new();
        public ManualResetEventSlim InOff { get; } = new();
        public ManualResetEventSlim Release { get; } = new();

        public void NoteOn(int pitch) => On.Set();

        public void NoteOff(int pitch)
        {
            InOff.Set();
            Release.Wait();
            throw new InvalidOperationException("release failed");
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task AReleaseFailureIsReportedAfterARepeatedStopOrARestart(bool restart)
    {
        var output = new GatedFailingOff();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());
        var events = new List<string>();
        player.Failed += ex =>
        {
            lock (events)
            {
                events.Add(ex.Message);
            }
        };
        player.Stopped += () =>
        {
            lock (events)
            {
                events.Add("stopped");
            }
        };

        Assert.True(await player.StartAsync(Plan(60, 5000)));
        Assert.True(output.On.Wait(TimeoutMs));
        player.Stop();
        Assert.True(output.InOff.Wait(TimeoutMs));
        var next = restart ? player.StartAsync(Plan(62, 5000)) : null;
        player.Stop();
        output.Release.Set();
        if (next is not null)
        {
            Assert.False(await next);
        }
        WaitUntil(() =>
        {
            lock (events)
            {
                return events.Contains("stopped");
            }
        });

        Thread.Sleep(50);
        lock (events)
        {
            Assert.Equal(["release failed", "stopped"], events);
        }
        Assert.False(player.Active);
    }

    [Fact]
    public async Task AnOutputThatFailsAfterStopOnlyCancelsTheStaleStart()
    {
        var open = new TaskCompletionSource<IDemoOutput>();
        using var player = new DemoPlayer(() => open.Task, a => a());
        var failed = 0;
        player.Failed += _ => Interlocked.Increment(ref failed);

        var start = player.StartAsync(Plan(60, 20));
        player.Stop();
        WaitUntil(() => !player.Active);
        open.SetException(new InvalidOperationException("late output-open failure"));

        Assert.False(await start);
        Assert.Equal(0, Volatile.Read(ref failed));
    }

    [Fact]
    public async Task ACurrentOutputOpenFailureIsStillThrown()
    {
        var stopped = 0;
        using var player = new DemoPlayer(() => Task.FromException<IDemoOutput>(new InvalidOperationException("no synth")), a => a());
        player.Stopped += () => Interlocked.Increment(ref stopped);

        await Assert.ThrowsAsync<InvalidOperationException>(() => player.StartAsync(Plan(60, 20)));
        WaitUntil(() => Volatile.Read(ref stopped) == 1);
        Assert.False(player.Active);
    }

    [Theory]
    [InlineData(true, false, "note-on failed")]
    [InlineData(false, true, "note-off failed")]
    public async Task AFailingOutputEndsTheRunAndReportsIt(bool failOn, bool failOff, string message)
    {
        var output = new FailingOutput(failOn, failOff);
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());
        var events = new List<string>();
        player.Failed += ex =>
        {
            lock (events)
            {
                events.Add(ex.Message);
            }
        };
        player.Stopped += () =>
        {
            lock (events)
            {
                events.Add("stopped");
            }
        };

        // Two notes: the run ends at the first failure, and every note still held gets a release attempt.
        var plan = new DemoPlan([new PlaybackNote(0, 5000, 60, 1, ["a"]), new PlaybackNote(0, 5000, 64, 1, ["b"])]);
        Assert.True(await player.StartAsync(plan));
        if (failOff)
        {
            WaitUntil(() => output.Ons == 2);
            player.Stop();
        }
        WaitUntil(() =>
        {
            lock (events)
            {
                return events.Count == 2;
            }
        });

        lock (events)
        {
            Assert.Equal([message, "stopped"], events);
        }
        Assert.False(player.Active);
        Assert.Equal(failOn ? 1 : 2, output.Offs);
        Assert.Equal(1, output.AllOff); // sustain off and All Notes Off still go out after a failed note off (P7)
        Assert.True(await player.StartAsync(Plan(67, 5)));
    }
}
