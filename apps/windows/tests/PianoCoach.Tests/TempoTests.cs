using System.Text.Json.Nodes;
using PianoCoach.Input;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>Tempo mode (R6) against fixtures/tempo.</summary>
public class TempoTests
{
    public static TheoryData<string> TempoFiles() =>
        [.. Directory.GetFiles(Path.Combine(FixtureTests.FixturesDir, "tempo"), "*.json").Select(p => Path.GetFileName(p))];

    internal static TempoSession FromFixture(JsonNode fx) => new(
        [.. fx["expected"]!.AsArray().Select(e => new PracticeEvent(
            e!["measure"]!.GetValue<int>(), e["beat"]!.GetValue<double>(),
            [.. e["pitches"]!.AsArray().Select(p => p!.GetValue<int>())], e["quarter"]!.GetValue<double>()))],
        null, fx["markedBpm"]!.GetValue<double>(), fx["tempoPercent"]!.GetValue<int>(), fx["countInBeats"]!.GetValue<int>());

    [Theory]
    [MemberData(nameof(TempoFiles))]
    public void TempoMatchesFixture(string file)
    {
        var fx = JsonNode.Parse(File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "tempo", file)))!;
        var session = FromFixture(fx);
        var step = 0;
        foreach (var input in fx["input"]!.AsArray())
        {
            var t = input!["t"]!.GetValue<long>();
            var type = input["type"]!.GetValue<string>();
            var where = $"{file} input[{step++}] t={t}";
            switch (type)
            {
                case "start": session.Start(t); continue;
                case "pause": session.Pause(t); continue;
                case "resume": session.Resume(t); continue;
            }
            var pitch = (byte)input["pitch"]!.GetValue<int>();
            var bytes = type == "on"
                ? new byte[] { 0x90, pitch, (byte)input["velocity"]!.GetValue<int>() }
                : new byte[] { 0x80, pitch, 0 };
            var note = MidiParser.ParseMidi1(bytes)!.Value;
            var got = note.IsPlayedNote ? Name(session.Play(note.Pitch, t)) : "ignored";
            Assert.True(input["result"]!.GetValue<string>() == got, $"{where}: got {got}, want {input["result"]}");
        }

        AssertReport(fx["report"]!, session.Report(fx["reportAt"]!.GetValue<long>()), file);
    }

    private static string Name<T>(T value) where T : Enum => char.ToLowerInvariant(value.ToString()[0]) + value.ToString()[1..];

    private static void Near(double want, double got, string what) => Assert.True(Math.Abs(want - got) < 1e-6, $"{what}: got {got}, want {want}");

    internal static void AssertReport(JsonNode want, TempoReport got, string file)
    {
        Assert.Equal(want["totalEvents"]!.GetValue<int>(), got.TotalEvents);
        Assert.Equal(want["completedEvents"]!.GetValue<int>(), got.CompletedEvents);
        Assert.Equal(want["firstTryEvents"]!.GetValue<int>(), got.FirstTryEvents);
        Near(want["accuracy"]!.GetValue<double>(), got.Accuracy, $"{file} accuracy");
        Assert.Equal(want["wrongNoteCount"]!.GetValue<int>(), got.WrongNoteCount);
        Near(want["elapsedMs"]!.GetValue<double>(), got.ElapsedMs, $"{file} elapsedMs");
        Assert.Equal(want["finished"]!.GetValue<bool>(), got.Finished);

        var grades = want["grades"]!.AsArray();
        Assert.Equal(grades.Count, got.Grades.Count);
        for (var i = 0; i < grades.Count; i++)
        {
            var w = grades[i]!;
            var g = got.Grades[i];
            var where = $"{file} grades[{i}]";
            Assert.True(w["event"]!.GetValue<int>() == g.Event, $"{where} event");
            Assert.True(w["measure"]!.GetValue<int>() == g.Measure, $"{where} measure");
            Assert.True(w["beat"]!.GetValue<double>() == g.Beat, $"{where} beat");
            Assert.True(w["grade"]!.GetValue<string>() == Name(g.Grade), $"{where} grade {g.Grade}");
            if (w["offsetMs"] is { } offset)
            {
                Near(offset.GetValue<double>(), g.OffsetMs ?? double.NaN, $"{where} offsetMs");
            }
            else
            {
                Assert.Null(g.OffsetMs);
            }
        }

        var t = want["timing"]!;
        Assert.Equal(t["onTime"]!.GetValue<int>(), got.Timing.OnTime);
        Assert.Equal(t["early"]!.GetValue<int>(), got.Timing.Early);
        Assert.Equal(t["late"]!.GetValue<int>(), got.Timing.Late);
        Assert.Equal(t["missed"]!.GetValue<int>(), got.Timing.Missed);
        Near(t["meanOffsetMs"]!.GetValue<double>(), got.Timing.MeanOffsetMs, $"{file} meanOffsetMs");
        Near(t["meanAbsOffsetMs"]!.GetValue<double>(), got.Timing.MeanAbsOffsetMs, $"{file} meanAbsOffsetMs");

        var wrong = want["wrongNotes"]!.AsArray();
        Assert.Equal(wrong.Count, got.WrongNotes.Count);
        for (var i = 0; i < wrong.Count; i++)
        {
            var w = wrong[i]!;
            var g = got.WrongNotes[i];
            Assert.Equal(w["event"]!.GetValue<int>(), g.Event);
            Assert.Equal(w["measure"]!.GetValue<int>(), g.Measure);
            Assert.Equal(w["beat"]!.GetValue<double>(), g.Beat);
            Assert.Equal(w["expected"]!.AsArray().Select(p => p!.GetValue<int>()), g.Expected);
            Assert.Equal(w["played"]!.GetValue<int>(), g.Played);
        }

        Assert.Equal(
            want["measureErrors"]!.AsArray().Select(m => new MeasureErrors(m!["measure"]!.GetValue<int>(), m["errors"]!.GetValue<int>())),
            got.MeasureErrors);
    }

    [Fact]
    public void TempoIsClampedAndTheFirstEventComesAfterTheCountIn()
    {
        var events = new PracticeEvent[] { new(2, 1, [60], 4), new(2, 2, [62], 5), new(3, 1, [64], 8) };
        var slow = new TempoSession(events, new Section(2, 3), 100, 10, 4);
        Assert.Equal(50, slow.TempoPercent);
        Assert.Equal(1200, slow.BeatMs, 6);
        Assert.Equal(4 * 1200, slow.Due(0), 6); // the section's first event comes right after the count-in
        Assert.Equal(5 * 1200, slow.Due(1), 6);
        Assert.Equal(120, new TempoSession(events, null, 100, 500, 3).TempoPercent);
        Assert.Throws<ArgumentException>(() => new TempoSession(events, new Section(7, 8), 100, 100, 4));
    }

    // workerStartMs: the piano's worker starts that late after the tempo start (Task.Run on a busy machine); the shared
    // origin keeps its notes on the session's beat (M0 review of 590bd97).
    [Theory]
    [InlineData(0)]
    [InlineData(254)]
    [InlineData(900)]
    public async Task FakePianoPlaysAScoreInTempoWithEachKindOfGrade(int workerStartMs)
    {
        var timeline = FixtureTests.LoadTimeline("minuet-in-g");
        var events = timeline.ExpectedEvents(Hands.Both).Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter)).ToList();
        var section = new Section(1, 4);
        var session = new TempoSession(events, section, timeline.Tempo, 80, 3); // the minuet is in 3/4
        var n = session.Events.Count;
        var script = FakePiano.InTempo(
            [.. Enumerable.Range(0, n).Select(session.Due)], [.. session.Events.Select(e => e.Pitches)], wrongPitch: 30, loseAtEnd: true);
        long now = 0;
        var lost = false;
        var piano = new FakePiano(new FakePianoScript(script, new FakeOrigin(() => now, 0)), (ms, _) =>
        {
            now += ms;
            return Task.CompletedTask;
        });
        piano.MessageSent += bytes =>
        {
            if (MidiParser.ParseMidi1(bytes) is { IsPlayedNote: true } note)
            {
                session.Play(note.Pitch, now);
            }
        };
        piano.ConnectionLost += () => lost = true;

        session.Start(0);
        now = workerStartMs;
        await piano.PlayAsync(CancellationToken.None);

        var report = session.Report(now);
        Assert.True(lost);
        Assert.True(report.Finished);
        Assert.Equal(new[] { TempoGrade.OnTime, TempoGrade.OnTime, TempoGrade.Early, TempoGrade.Late, TempoGrade.Missed },
            report.Grades.Take(5).Select(g => g.Grade));
        Assert.Equal((n - 3, 1, 1, 1), (report.Timing.OnTime, report.Timing.Early, report.Timing.Late, report.Timing.Missed));
        Assert.Equal(-FakePiano.TempoOffsetMs, report.Grades[2].OffsetMs!.Value, 1.0); // steps are whole milliseconds
        Assert.Equal(FakePiano.TempoOffsetMs, report.Grades[3].OffsetMs!.Value, 1.0);
        Assert.Equal((1, 1, 30), (report.WrongNoteCount, report.WrongNotes[0].Event, report.WrongNotes[0].Played));
        Assert.Equal(n - 1, report.CompletedEvents);
        Assert.Equal(n - 2, report.FirstTryEvents);
    }

    // W43: the scales E2E's ladder passes are clean, so the ladder moves up, and their evenness is the alternating offset.
    [Fact]
    public async Task FakePianoPlaysAnEvenCleanPass()
    {
        var timeline = FixtureTests.LoadTimeline("minuet-in-g");
        var events = timeline.ExpectedEvents(Hands.Both).Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter)).ToList();
        var session = new TempoSession(events, new Section(1, 4), timeline.Tempo, 60, 3);
        var n = session.Events.Count;
        long now = 0;
        var piano = new FakePiano(new FakePianoScript(
            FakePiano.Even([.. Enumerable.Range(0, n).Select(session.Due)], [.. session.Events.Select(e => e.Pitches)], FakePiano.EvenOffsetMs),
            new FakeOrigin(() => now, 0)), (ms, _) =>
        {
            now += ms;
            return Task.CompletedTask;
        });
        piano.MessageSent += bytes =>
        {
            if (MidiParser.ParseMidi1(bytes) is { IsPlayedNote: true } note)
            {
                session.Play(note.Pitch, now);
            }
        };

        session.Start(0);
        await piano.PlayAsync(CancellationToken.None);
        session.Update(now + 10_000);

        var report = session.Report(now + 10_000);
        Assert.True(report.Finished);
        Assert.True(TempoLadder.IsClean(report));
        Assert.Equal(n, report.Timing.OnTime);
        Assert.Equal(new[] { 20.0, -20.0, 20.0 }, report.Grades.Take(3).Select(g => Math.Round(g.OffsetMs!.Value)));
        Assert.Equal(FakePiano.EvenOffsetMs, Evenness.Ms([report]));
    }

    // W43: the ladder E2E holds its second pass at a gate. A worker that woke late just before the gate must not bring the
    // notes after the release forward (they were early by that lateness, so a busy runner failed the clean pass).
    [Fact]
    public async Task NotesAfterAHeldGateAreTimedFromTheRelease()
    {
        long now = 0;
        var delays = 0;
        var ons = 0;
        var played = new List<(int Pitch, long At)>();
        async Task Gate(CancellationToken token)
        {
            if (++ons == 2)
            {
                await Task.Yield();
                now = 1000;
            }
        }

        FakeStep[] script = [new(100, FakeStepKind.NoteOn, 60, 80), new(50, FakeStepKind.NoteOff, 60), new(0, FakeStepKind.NoteOn, 62, 80), new(200, FakeStepKind.NoteOn, 64, 80)];
        var piano = new FakePiano(new FakePianoScript(script, new FakeOrigin(() => now, 0), Gate), (ms, _) =>
        {
            now += ms + (++delays == 2 ? 300 : 0); // the note-off is 300 ms late
            return Task.CompletedTask;
        });
        piano.MessageSent += bytes =>
        {
            if (MidiParser.ParseMidi1(bytes) is { IsPlayedNote: true } note)
            {
                played.Add((note.Pitch, now));
            }
        };

        await piano.PlayAsync(CancellationToken.None);

        Assert.Equal(new[] { (60, 100L), (62, 1000L), (64, 1200L) }, played);
    }

    // P6: the rhythm E2E's script. Every key counts as the one rhythm pitch, so the wrong note of the tempo plan would
    // take the second event; it comes before the first window instead and is an extra tap of the first measure.
    [Fact]
    public async Task FakePianoTapsARhythmWithEachKindOfGradeAndAnExtraTap()
    {
        var timeline = FixtureTests.LoadTimeline("minuet-in-g");
        var events = Rhythm.Events([.. timeline.ExpectedEvents(Hands.Both).Select(e => new PracticeEvent(e.Measure, e.Beat, e.Pitches, e.Quarter))]);
        var session = new TempoSession(events, new Section(1, 4), timeline.Tempo, 80, 3);
        var n = session.Events.Count;
        long now = 0;
        var piano = new FakePiano(new FakePianoScript(
            FakePiano.InTempo([.. Enumerable.Range(0, n).Select(session.Due)], [.. session.Events.Select(e => e.Pitches)], wrongPitch: 30, extraBeforeStart: true),
            new FakeOrigin(() => now, 0)), (ms, _) =>
        {
            now += ms;
            return Task.CompletedTask;
        });
        piano.MessageSent += bytes =>
        {
            if (MidiParser.ParseMidi1(bytes) is { IsPlayedNote: true })
            {
                session.Play(Rhythm.Pitch, now); // as the app plays any key in a rhythm run
            }
        };

        session.Start(0);
        await piano.PlayAsync(CancellationToken.None);
        session.Update(now + 10_000);

        var report = session.Report(now);
        Assert.True(report.Finished);
        Assert.Equal(new[] { TempoGrade.OnTime, TempoGrade.OnTime, TempoGrade.Early, TempoGrade.Late, TempoGrade.Missed },
            report.Grades.Take(5).Select(g => g.Grade));
        Assert.Equal((n - 3, 1, 1, 1), (report.Timing.OnTime, report.Timing.Early, report.Timing.Late, report.Timing.Missed));
        Assert.Equal((1, 1), (report.WrongNoteCount, report.WrongPerEvent[0]));
        var rows = Rhythm.Measures(session.Events, report);
        Assert.Equal(1, rows[0].ExtraTaps);
        Assert.Equal(1, rows.Sum(r => r.ExtraTaps));
    }

    // Input waits on the UI thread while time moves on: the app hands out queued input (InputInbox.Drain) before
    // the timer's Update and reports only up to the input watermark, so a window never closes before a note that
    // arrived in it (M0 review of 2a46c554).
    [Fact]
    public void QueuedNoteIsGradedBeforeALaterTimerTickClosesItsWindow()
    {
        long clock = 0;
        var tempo = new TempoSession([new PracticeEvent(1, 1, [60], 0)], null, 120, 100, 0);
        var queue = new InputInbox<int>(() => clock);
        tempo.Start(queue.Drain((_, _) => { }));
        var results = new List<TempoResult>();

        clock = 250;
        queue.Add(60);
        clock = 251; // the timer tick runs first on the UI thread
        tempo.Update(queue.Drain((time, pitch) => results.Add(tempo.Play(pitch, time))));

        Assert.Equal([TempoResult.Late], results);
        Assert.Equal(0, tempo.Report(queue.Watermark).Timing.Missed);
    }

    // M0 #71: the window is asked to close (saves are waited for) while the piano keeps playing; the practice saved at
    // that moment must be all there is, so input that arrives after closing is dropped and time stops there.
    [Fact]
    public void AfterClosingTheInputNoMorePassesArePlayed()
    {
        long clock = 0;
        var session = new PracticeSession([new PracticeEvent(1, 1, [60], 0)], null, 3);
        var queue = new InputInbox<int>(() => clock);
        void Handle(long time, int pitch) => session.Play(pitch, time);

        queue.Add(60);
        clock = 100;
        queue.Add(60); // played just before closing: still counts
        queue.Close();
        Assert.Equal(100, queue.Drain(Handle));
        Assert.Equal(3, session.Pass);

        clock = 200;
        queue.Add(60); // the third pass would reach the goal
        Assert.Equal(100, queue.Drain(Handle));
        Assert.Equal((3, false), (session.Pass, session.GoalReached));
    }

    // M0 #75 R1: time stops when the input is closed, not when a late drain happens to run.
    [Fact]
    public void ALateDrainAfterClosingKeepsTheClosingTime()
    {
        long clock = 50;
        var queue = new InputInbox<int>(() => clock);
        queue.Add(60);
        clock = 100;
        Assert.Equal(100, queue.Close());

        clock = 1000;
        var arrivals = new List<long>();
        Assert.Equal(100, queue.Drain((time, _) => arrivals.Add(time)));
        Assert.Equal([50L], arrivals);
        Assert.Equal(100, queue.Drain((_, _) => { }));
    }

    // M0 #75 R2: input accepted while the last drain before closing runs is handed out by the closing drain, so the report
    // taken after it (as the window does on close: close, drain, then report) has every event played before closing.
    [Fact]
    public void TheReportAfterClosingHasTheInputAcceptedDuringTheLastDrain()
    {
        long clock = 0;
        var queue = new InputInbox<int>(() => clock);
        var session = new PracticeSession([new PracticeEvent(1, 1, [60], 0)], null, 3);
        queue.Add(60);
        queue.Drain((time, pitch) =>
        {
            session.Play(pitch, time);
            clock = 50;
            queue.Add(60);
        });
        clock = 100;
        queue.Close();

        clock = 1000;
        var through = queue.Drain((time, pitch) => session.Play(pitch, time));
        Assert.Equal(100, through);
        Assert.Equal(2, session.Report(through).CompletedEvents);
    }

    [Fact]
    public void ReportWhileHandlingInputDoesNotExpireTheNextQueuedNote()
    {
        long clock = 0;
        var tempo = new TempoSession([new PracticeEvent(1, 1, [60], 0), new PracticeEvent(1, 2, [62], 1)], null, 120, 100, 0);
        var queue = new InputInbox<int>(() => clock);
        tempo.Start(queue.Drain((_, _) => { }));
        var results = new List<TempoResult>();

        queue.Add(60);
        clock = 500;
        queue.Add(62);
        clock = 751; // the UI resumes; each handled note refreshes the report
        var now = queue.Drain((time, pitch) =>
        {
            results.Add(tempo.Play(pitch, time));
            _ = tempo.Report(queue.Watermark);
            Assert.Equal(time, queue.Drain((_, _) => throw new InvalidOperationException("re-entered")));
        });

        Assert.Equal([TempoResult.OnTime, TempoResult.OnTime], results);
        Assert.Equal(751, now);
        Assert.Equal(2, tempo.Report(now).CompletedEvents);
    }

    [Fact]
    public async Task InputArrivingDuringADrainIsNeverOlderThanThatDrainsTime()
    {
        const int Producers = 4, Each = 20000;
        long clock = 0;
        var inbox = new InputInbox<int>(() => Interlocked.Increment(ref clock));
        var producers = Enumerable.Range(0, Producers).Select(_ => Task.Run(() =>
        {
            for (var i = 0; i < Each; i++)
            {
                inbox.Add(0);
            }
        })).ToArray();

        var handled = 0;
        long previous = 0;
        void Drain()
        {
            var floor = previous;
            previous = inbox.Drain((time, _) =>
            {
                Assert.True(time > floor, $"input stamped {time} handed out after time advanced to {floor}");
                handled++;
            });
        }

        while (!producers.All(p => p.IsCompleted))
        {
            Drain();
        }

        await Task.WhenAll(producers);
        Drain();
        Assert.Equal(Producers * Each, handled);
    }

    [Fact]
    public async Task FakeWorkerStartDelayDoesNotMoveItsNotesOffThePracticeBeat()
    {
        var tempo = new TempoSession([new PracticeEvent(1, 1, [60], 0)], null, 120, 100, 4);
        tempo.Start(0);
        long clock = 254; // the worker runs 254 ms after the tempo start, inside the 4-beat count-in
        var piano = new FakePiano(
            new FakePianoScript(FakePiano.InTempo([tempo.Due(0)], tempo.Events.Select(e => e.Pitches).ToList(), 61),
                new FakeOrigin(() => clock, tempo.StartedAt!.Value)),
            (ms, _) =>
            {
                clock += ms;
                return Task.CompletedTask;
            });
        var results = new List<TempoResult>();
        piano.MessageSent += bytes =>
        {
            if (MidiParser.ParseMidi1(bytes) is { IsPlayedNote: true } note)
            {
                results.Add(tempo.Play(note.Pitch, clock));
            }
        };

        await piano.PlayAsync(CancellationToken.None);

        Assert.Equal([TempoResult.OnTime], results);
        Assert.Equal(0, tempo.GradeOf(0)!.OffsetMs);
    }
}
