using System.Text.Json.Nodes;
using PianoCoach.Input;
using PianoCoach.Playback;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>
/// End to end without hardware: a <see cref="FakePiano"/> sends raw MIDI through the same parser and connection gate the
/// app uses, into Practice; the demo plays on the connected piano and always ends with All Notes Off; a dropped connection is reported once and later
/// notes are not graded. Time is virtual, so these run instantly.
/// </summary>
public class FakePianoTests
{
    /// <summary>
    /// The app's input wiring without WinUI: the same <see cref="InputConnections{TDevice, TLink}"/> and
    /// <see cref="FakePianoLink"/> the app uses, and the app's rule of grading a note only if its connection is still
    /// current. With <see cref="Queued"/>, notes wait in a queue like the UI dispatcher until <see cref="Drain"/>.
    /// </summary>
    private sealed class Rig : IDisposable
    {
        private readonly Queue<(int Connection, NoteMessage Note)> _queue = new();
        private Task _playing = Task.CompletedTask;

        public Rig(PracticeSession session)
        {
            Session = session;
            Input.NoteReceived += (connection, note) =>
            {
                lock (_queue)
                {
                    _queue.Enqueue((connection, note));
                }
                if (!Queued)
                {
                    Drain();
                }
            };
            Input.ConnectionLost += device =>
            {
                lock (Lost)
                {
                    Lost.Add(device);
                }
            };
        }

        public InputConnections<string, FakePianoLink> Input { get; } = new();
        public PracticeSession Session { get; }
        public List<GradeResult> Results { get; } = [];
        public List<string> Lost { get; } = [];
        public bool Queued { get; set; }

        /// <summary>Like MainWindow.OnPlayed while another score loads: notes are dropped, not graded.</summary>
        public Func<bool> Dropping { get; set; } = () => false;
        public long Now { get; private set; }

        public FakePiano Piano(IReadOnlyList<FakeStep> script) => new(script, (ms, _) =>
        {
            Now += ms;
            return Task.CompletedTask;
        });

        /// <summary>Connects <paramref name="piano"/> as the app does and lets it play its script to the end.</summary>
        public async Task<FakePianoLink> ConnectAndPlayAsync(string name, FakePiano piano)
        {
            Assert.True(await Input.ConnectAsync(name, attempt => new FakePianoLink(piano, attempt), _ => Task.CompletedTask, link => _playing = link.Start()));
            var link = Input.ConnectedLink!;
            await _playing;
            return link;
        }

        /// <summary>Grades queued notes like MainWindow.OnMidiNote: notes from a connection that is no longer current are dropped.</summary>
        public void Drain()
        {
            while (true)
            {
                (int Connection, NoteMessage Note) item;
                lock (_queue)
                {
                    if (!_queue.TryDequeue(out item))
                    {
                        return;
                    }
                }
                if (Input.IsCurrent(item.Connection) && item.Note.IsPlayedNote && !Dropping())
                {
                    Results.Add(Session.Play(item.Note.Pitch, Now));
                }
            }
        }

        public void Dispose() => Input.Dispose();
    }

    /// <summary>Practice fixtures without pause/resume, which are UI commands rather than something a piano sends.</summary>
    public static TheoryData<string> PianoOnlyPracticeFiles() =>
        [.. Directory.GetFiles(Path.Combine(FixtureTests.FixturesDir, "practice"), "*.json").Select(Path.GetFileName).OfType<string>()
            .Where(f => !File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "practice", f)).Contains("\"pause\"", StringComparison.Ordinal))];

    [Theory]
    [MemberData(nameof(PianoOnlyPracticeFiles))]
    public async Task FakePianoPlaysThePracticeFixtures(string file)
    {
        var fx = JsonNode.Parse(File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "practice", file)))!;
        var events = fx["expected"]!.AsArray().Select(e => new PracticeEvent(
            e!["measure"]!.GetValue<int>(), e["beat"]!.GetValue<double>(),
            [.. e["pitches"]!.AsArray().Select(p => p!.GetValue<int>())])).ToList();
        var section = fx["section"] is { } s ? new Section(s["from"]!.GetValue<int>(), s["to"]!.GetValue<int>()) : null;
        var session = new PracticeSession(events, section, fx["goal"]?.GetValue<int>() ?? PracticeSession.DefaultGoal);
        var inputs = fx["input"]!.AsArray();
        var script = new List<FakeStep>();
        long last = 0;
        foreach (var input in inputs)
        {
            var t = input!["t"]!.GetValue<long>();
            var pitch = input["pitch"]!.GetValue<int>();
            script.Add(input["type"]!.GetValue<string>() == "on"
                ? new FakeStep((int)(t - last), FakeStepKind.NoteOn, pitch, input["velocity"]!.GetValue<int>())
                : new FakeStep((int)(t - last), FakeStepKind.NoteOff, pitch));
            last = t;
        }

        using var rig = new Rig(session);
        await rig.ConnectAndPlayAsync("fake", rig.Piano(script));

        var want = inputs.Select(i => i!["result"]?.GetValue<string>()).OfType<string>();
        Assert.Equal(want, rig.Results.Select(r => char.ToLowerInvariant(r.ToString()[0]) + r.ToString()[1..]));
        FixtureTests.AssertReport(fx["report"]!, session.Report(fx["reportAt"]!.GetValue<long>()), file);
    }

    [Fact]
    public async Task FakePianoPractisesAScoreWithChordsAndAWrongNoteThenDropsTheConnection()
    {
        var events = FixtureTests.LoadTimeline("minuet-in-g").ExpectedEvents(Hands.Both);
        var session = new PracticeSession([.. events.Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches))], goal: 2);
        var chords = session.Events.Select(e => e.Pitches).ToList();
        Assert.Contains(chords, c => c.Count > 1);
        using var rig = new Rig(session);

        var link = await rig.ConnectAndPlayAsync("fake-drops", rig.Piano(FakePiano.PlayThrough(chords, passes: 3, wrongAtEvent: 1, wrongPitch: 30, loseAtEnd: true)));

        var report = session.Report(rig.Now);
        Assert.True(report.GoalReached);
        Assert.Equal([new PassSummary(1, false), new PassSummary(0, true), new PassSummary(0, true)], report.Passes);
        var wrong = Assert.Single(report.WrongNotes);
        Assert.Equal((1, 1, 30), (wrong.Pass, wrong.Event, wrong.Played));
        Assert.Equal(["fake-drops"], rig.Lost);
        Assert.Null(rig.Input.Connected);

        // A device callback still in flight after the loss is ignored, and a second loss report is not raised again.
        var graded = rig.Results.Count;
        link.Attempt.Emit([0x90, (byte)chords[0][0], 80]);
        link.Attempt.Lost();
        Assert.Equal(graded, rig.Results.Count);
        Assert.Single(rig.Lost);
        Assert.Throws<OperationCanceledException>(link.Attempt.EnsureCurrent);
    }

    /// <summary>
    /// The native Clair de lune stall: wait mode, both hands, goal 1, paused for 4 s in the second pass at m. 41 beat 2.75.
    /// The session ignores notes while paused and takes the expected one after; an open-loop piano plays on meanwhile, so
    /// it is ahead of the cursor for the rest of the script and every later note is wrong. The app's gate holds the piano
    /// while practice is paused, so the same pause costs nothing. A demo started mid-pass (the D key, the Demo button,
    /// Listen) pauses the practice the same way until it ends: the 30-minute hold is that demo (Moonlight 3, b490 batch).
    /// </summary>
    [Theory]
    [InlineData(false, 4_000)]
    [InlineData(true, 4_000)]
    [InlineData(false, 1_800_000)]
    [InlineData(true, 1_800_000)]
    public async Task APauseMidPassHoldsAGatedFakePianoAndLosesAnOpenLoopOne(bool gated, int holdMs)
    {
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "library", "scores", "debussy-clair-de-lune.musicxml"));
        var events = (PerformanceScore.TryParse(xml) ?? throw new InvalidDataException("clair")).Events(Hands.Both)
            .Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter, e.Occurrence, e.Graces, e.Ornaments, e.Arpeggio)).ToList();
        var session = new PracticeSession(events, goal: 1);
        var pauseAt = events.FindIndex(e => e.Measure == 41 && Math.Abs(e.Beat - 2.75) < 1e-6);
        Assert.True(pauseAt > 0);
        using var rig = new Rig(session);
        long resumeAt = -1;
        var now = 0L;
        Task Delay(int ms, CancellationToken token)
        {
            now += ms;
            if (resumeAt < 0 && session.Pass == 2 && session.CurrentIndex == pauseAt)
            {
                session.Pause(now);
                resumeAt = now + holdMs;
            }
            else if (session.Paused && now >= resumeAt)
            {
                session.Resume(now);
            }

            return Task.CompletedTask;
        }

        Task Gate(CancellationToken token)
        {
            if (session.Paused)
            {
                now = Math.Max(now, resumeAt);
                session.Resume(now); // the user resumes; the piano waited
            }

            return Task.CompletedTask;
        }

        var script = FakePiano.PlayThrough([.. events.Select(e => e.Pitches)], passes: 2, wrongAtEvent: 1, wrongPitch: 108);
        await rig.ConnectAndPlayAsync("fake", new FakePiano(script, Delay, gate: gated ? Gate : null));

        Assert.True(resumeAt > 0, "the pause happened");
        var report = session.Report(now);
        if (gated)
        {
            Assert.True(session.GoalReached, $"stopped at {session.CurrentIndex} in pass {session.Pass}");
            Assert.Equal([new PassSummary(1, false), new PassSummary(0, true)], report.Passes);
        }
        else
        {
            Assert.False(session.Finished);
            Assert.Equal((2, 41), (session.Pass, events[session.CurrentIndex].Measure));
            if (holdMs < 60_000)
            {
                Assert.Contains(report.WrongNotes, w => w.Pass == 2); // it plays on ahead of the cursor
            }
            else
            {
                Assert.DoesNotContain(report.WrongNotes, w => w.Pass == 2); // its whole script went by while paused
            }
        }
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task AGatedFakePianoHoldsWhileAnotherScoreLoadsAndGoesOnFromItsPlaceWhenTheLoadFails(bool gated)
    {
        // M0 #200 R1: selecting another piece (Library) loads it without pausing; notes are dropped while it loads, so the
        // fake must hold then, and after a failed load (the old score stays) go on from the same note.
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "library", "scores", "debussy-clair-de-lune.musicxml"));
        var events = (PerformanceScore.TryParse(xml) ?? throw new InvalidDataException("clair")).Events(Hands.Both)
            .Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter, e.Occurrence, e.Graces, e.Ornaments, e.Arpeggio)).ToList();
        var session = new PracticeSession(events, goal: 1);
        var selection = new ScoreSelection<object>();
        Assert.Equal(SelectOutcome.Loaded, await selection.SelectAsync("clair", () => Task.FromResult(new object())));
        var loadAt = events.FindIndex(e => e.Measure == 41 && Math.Abs(e.Beat - 2.75) < 1e-6);
        using var rig = new Rig(session) { Dropping = () => selection.Loading };
        var load = new TaskCompletionSource<object>();
        var failAt = long.MaxValue;
        Task<SelectOutcome>? selecting = null;
        int? heldAt = null;
        var now = 0L;
        Task Delay(int ms, CancellationToken token)
        {
            now += ms;
            if (selecting is null && session.Pass == 2 && session.CurrentIndex == loadAt)
            {
                selecting = selection.SelectAsync("other", () => load.Task);
                Assert.True(selection.Loading);
                failAt = now + 3000;
            }
            else if (selection.Loading && now >= failAt)
            {
                load.SetException(new FormatException("not a score")); // the old score stays
            }

            return Task.CompletedTask;
        }

        Task Gate(CancellationToken token)
        {
            if (selection.Loading)
            {
                heldAt = session.CurrentIndex;
                now = Math.Max(now, failAt);
                load.SetException(new FormatException("not a score")); // the old score stays
            }

            return Task.CompletedTask;
        }

        var script = FakePiano.PlayThrough([.. events.Select(e => e.Pitches)], passes: 2, wrongAtEvent: 1, wrongPitch: 108);
        await rig.ConnectAndPlayAsync("fake", new FakePiano(script, Delay, gate: gated ? Gate : null));

        await Assert.ThrowsAsync<FormatException>(() => selecting!);
        Assert.Equal("clair", selection.CurrentKey);
        if (gated)
        {
            Assert.Equal(loadAt, heldAt);
            Assert.True(session.GoalReached, $"stopped at {session.CurrentIndex} in pass {session.Pass}");
            Assert.Equal([new PassSummary(1, false), new PassSummary(0, true)], session.Report(now).Passes);
        }
        else
        {
            Assert.False(session.Finished); // the dropped notes put the open-loop fake ahead of the cursor
        }
    }

    [Fact]
    public void ResumingAfterAnyPauseReArmsTheCurrentExpectedSet()
    {
        // The native Clair de lune stall (b490): a pause at m41 beat 2.75 of pass 2, then many wrong notes at beat 3.25.
        // Whatever arrives while paused and whatever was wrong before, the same onset completes with its own pitches.
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "library", "scores", "debussy-clair-de-lune.musicxml"));
        var events = (PerformanceScore.TryParse(xml) ?? throw new InvalidDataException("clair")).Events(Hands.Both)
            .Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter, e.Occurrence, e.Graces, e.Ornaments, e.Arpeggio)).ToList();
        var session = new PracticeSession(events, goal: 1);
        var t = 0L;
        void PlayEvent(PracticeEvent e)
        {
            foreach (var pitch in e.Pitches)
            {
                Assert.NotEqual(GradeResult.Wrong, session.Play(pitch, t += 10));
            }
        }

        Assert.Equal(GradeResult.Wrong, session.Play(108, t += 10)); // pass 1 is not clean
        foreach (var e in events)
        {
            PlayEvent(e);
        }

        Assert.Equal(2, session.Pass);
        var stuck = events.FindIndex(e => e.Measure == 41 && Math.Abs(e.Beat - 3.25) < 1e-6);
        Assert.True(stuck > 0);
        while (session.CurrentIndex < stuck)
        {
            PlayEvent(session.CurrentEvent);
        }

        var chord = session.CurrentEvent.Pitches.Order().ToList();
        Assert.True(chord.Count > 1);
        Assert.Equal(GradeResult.Match, session.Play(chord[0], t += 10)); // part of the chord, then a pause
        foreach (var at in new[] { 0, 1, 2 })
        {
            session.Pause(t += 10);
            Assert.True(session.Paused);
            foreach (var stray in new[] { 21, 60, chord[^1], 108 })
            {
                Assert.Equal(GradeResult.Ignored, session.Play(stray, t += 10)); // nothing is graded while paused
            }

            session.Resume(t += 4000);
            Assert.False(session.Paused);
            Assert.Equal(stuck, session.CurrentIndex);
            Assert.Equal(GradeResult.Wrong, session.Play(22 + at, t += 10)); // wrong notes after resuming do not desync
        }

        Assert.Equal([chord[0]], session.MatchedPitches);
        PlayEvent(session.CurrentEvent); // the whole chord again: the held part is not wrong, the rest completes it
        Assert.Equal(stuck + 1, session.CurrentIndex);
        while (!session.Finished)
        {
            PlayEvent(session.CurrentEvent);
        }

        Assert.True(session.GoalReached);
    }

    [Fact]
    public async Task AfterReconnectingTheSamePianoOnlyNotesOfTheNewConnectionAreGraded()
    {
        var session = new PracticeSession([new PracticeEvent(1, 1, [60]), new PracticeEvent(1, 2, [62])]);
        using var rig = new Rig(session) { Queued = true };
        var piano = rig.Piano([new FakeStep(10, FakeStepKind.NoteOn, 60, 80), new FakeStep(10, FakeStepKind.NoteOff, 60)]);

        var first = await rig.ConnectAndPlayAsync("fake", piano); // its note waits in the queue, not yet graded
        var second = await rig.ConnectAndPlayAsync("fake", piano); // the same piano again: the first link is closed
        first.Attempt.Emit([0x90, 62, 80]); // a late callback of the first connection
        rig.Drain();

        Assert.NotEqual(first.Attempt.Connection, second.Attempt.Connection);
        Assert.Equal([GradeResult.EventCompleted], rig.Results); // only the replayed note of the second connection
        Assert.Equal(1, session.Report(rig.Now).CompletedEvents);
        Assert.Empty(rig.Lost);

        rig.Input.Disconnect();
        second.Attempt.Emit([0x90, 62, 80]);
        rig.Drain();
        Assert.Single(rig.Results);
    }

    private static readonly byte[] SustainOff = [0xB0, 64, 0];
    private static readonly byte[] AllOff = [0xB0, 123, 0];

    private static async Task WaitForAsync(Func<bool> condition)
    {
        var until = DateTime.UtcNow.AddSeconds(10);
        while (!condition())
        {
            Assert.True(DateTime.UtcNow < until, "timed out");
            await Task.Delay(5);
        }
    }

    [Fact]
    public async Task WithAPianoConnectedTheDemoPlaysOnlyOnItAndEndsWithAllNotesOff()
    {
        using var rig = new Rig(new PracticeSession([new PracticeEvent(1, 1, [60])], null, 1));
        var piano = rig.Piano([]);
        var link = await rig.ConnectAndPlayAsync("piano", piano);
        var pc = new List<string>();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(new RecordingOutput(pc)), a => a());
        var stopped = new TaskCompletionSource();
        player.Stopped += () => stopped.TrySetResult();
        var plan = new DemoPlan([new PlaybackNote(0, 30, 60, 1, ["a"]), new PlaybackNote(10, 40, 64, 2, ["b"])]);

        Assert.True(await player.StartAsync(plan, new PianoDemoOutput(link.Out)));
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(10));

        Assert.Empty(pc);
        Assert.Equal([[0x90, 60, 90], [0x90, 64, 90], [0x80, 60, 0], [0x80, 64, 0], SustainOff, AllOff], piano.Received);
    }

    [Fact]
    public async Task WithoutAPianoTheDemoPlaysOnThePc()
    {
        var pc = new List<string>();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(new RecordingOutput(pc)), a => a());
        var stopped = new TaskCompletionSource();
        player.Stopped += () => stopped.TrySetResult();

        Assert.True(await player.StartAsync(new DemoPlan([new PlaybackNote(0, 20, 60, 1, ["a"])])));
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(10));

        Assert.Equal(["on 60", "off 60", "all off"], pc);
    }

    [Fact]
    public async Task StoppingADemoReleasesItsHeldNotesOnThePianoThenSendsAllNotesOff()
    {
        using var rig = new Rig(new PracticeSession([new PracticeEvent(1, 1, [60])], null, 1));
        var piano = rig.Piano([]);
        var link = await rig.ConnectAndPlayAsync("piano", piano);
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(new SilentDemoOutput()), a => a());
        var stopped = new TaskCompletionSource();
        player.Stopped += () => stopped.TrySetResult();

        Assert.True(await player.StartAsync(new DemoPlan([new PlaybackNote(0, 60_000, 60, 1, ["a"]), new PlaybackNote(0, 60_000, 64, 1, ["b"])]), new PianoDemoOutput(link.Out)));
        await WaitForAsync(() => piano.Received.Count == 2);
        player.Stop();
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(10));

        var received = piano.Received;
        Assert.Equal([SustainOff, AllOff], received.TakeLast(2));
        Assert.Equal([60, 64], received.Where(m => m[0] == 0x80).Select(m => (int)m[1]).Order());
        Assert.Equal(6, received.Count);
    }

    [Fact]
    public async Task DisconnectingDuringADemoReleasesHeldNotesAndSendsAllNotesOffThenNothingMore()
    {
        using var rig = new Rig(new PracticeSession([new PracticeEvent(1, 1, [60])], null, 1));
        var piano = rig.Piano([]);
        var link = await rig.ConnectAndPlayAsync("piano", piano);
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(new SilentDemoOutput()), a => a());
        var stopped = new TaskCompletionSource();
        player.Stopped += () => stopped.TrySetResult();
        var plan = new DemoPlan([new PlaybackNote(0, 60_000, 60, 1, ["a"]), new PlaybackNote(200, 300, 62, 2, ["b"])]);

        Assert.True(await player.StartAsync(plan, new PianoDemoOutput(link.Out)));
        await WaitForAsync(() => piano.Received.Count == 1);
        rig.Input.Disconnect();
        Assert.Equal([[0x90, 60, 90], [0x80, 60, 0], SustainOff, AllOff], piano.Received);

        await Task.Delay(400); // the demo's later notes go to a closed output
        player.Stop();
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(10));
        Assert.Equal(4, piano.Received.Count);
    }

    [Fact]
    public async Task ALostPianoGetsItsNotesReleasedAndAllNotesOffBestEffortAndLaterSendsAreIgnored()
    {
        using var rig = new Rig(new PracticeSession([new PracticeEvent(1, 1, [60])], null, 1));
        var piano = rig.Piano([]);
        var link = await rig.ConnectAndPlayAsync("piano", piano);
        link.Out.Send([0x90, 60, 90]);

        link.Attempt.Lost();
        link.Out.Send([0x90, 62, 90]);

        Assert.Equal(["piano"], rig.Lost);
        Assert.Equal([[0x90, 60, 90], [0x80, 60, 0], SustainOff, AllOff], piano.Received);
    }

    [Fact]
    public void PianoOutReleasesOnlyNotesStillHeld()
    {
        var piano = new FakePiano([]);
        using var output = new FakePianoOut(piano);
        output.Send([0x90, 64, 90]);
        output.Send([0x90, 60, 90]);
        output.Send([0x90, 67, 90]);
        output.Send([0x90, 67, 0]); // velocity 0 is a note-off
        output.Send([0x80, 64, 0]);

        output.ReleaseAll();
        output.ReleaseAll();

        Assert.Equal([[0x80, 60, 0], SustainOff, AllOff, SustainOff, AllOff], piano.Received.Skip(5));
    }

    [Fact]
    public void BleMidiPacketsDecodeBackToTheSameMessages()
    {
        foreach (var time in new long[] { 0, 127, 128, 0x1FFF, 0x2000 + 5, long.MaxValue })
        {
            foreach (byte[] message in new[] { new byte[] { 0x90, 60, 100 }, [0x80, 60, 0], [0xB0, 123, 0] })
            {
                var packet = BleMidiParser.Encode(message, time);
                Assert.Equal(0x80 | (int)((time & 0x1FFF) >> 7), (int)packet[0]);
                Assert.Equal(0x80 | (int)(time & 0x7F), (int)packet[1]);
                Assert.Equal([message], new BleMidiParser().Feed(packet));
            }
        }
    }
    private sealed class RecordingOutput(List<string> log) : IDemoOutput
    {
        public void NoteOn(int pitch)
        {
            lock (log)
            {
                log.Add($"on {pitch}");
            }
        }

        public void NoteOff(int pitch)
        {
            lock (log)
            {
                log.Add($"off {pitch}");
            }
        }

        public void AllNotesOff()
        {
            lock (log)
            {
                log.Add("all off");
            }
        }
    }
}
