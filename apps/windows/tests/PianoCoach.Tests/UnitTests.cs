using PianoCoach.Input;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>Platform unit tests for cases the shared fixtures leave out.</summary>
public class UnitTests
{
    private static readonly PracticeEvent[] TwoEvents = [new(1, 1, [60]), new(1, 2, [62])];

    [Fact]
    public void PassLimitEndsSessionAt100()
    {
        var session = new PracticeSession(TwoEvents, goal: 1);
        GradeResult last = default;
        for (var pass = 1; pass <= 100; pass++)
        {
            session.Play(61, pass * 10); // wrong note: every pass is unclean, so the goal is never reached
            session.Play(60, pass * 10 + 1);
            last = session.Play(62, pass * 10 + 2);
        }
        Assert.Equal(GradeResult.PassLimitReached, last);
        Assert.True(session.Finished);
        Assert.Equal(100, session.Report(5000).Passes.Count);
        Assert.Equal(GradeResult.Ignored, session.Play(60, 6000));
    }

    [Fact]
    public void WrongNoteRecordsAreCapped()
    {
        var session = new PracticeSession(TwoEvents);
        for (var i = 0; i < 1005; i++)
        {
            session.Play(70, i);
        }

        var report = session.Report(2000);
        Assert.Equal(PracticeSession.MaxWrongNoteRecords, report.WrongNotes.Count);
        Assert.Equal(1005, report.WrongNoteCount);
    }

    [Fact]
    public void RestartClearsProgressButKeepsSetup()
    {
        var session = new PracticeSession(TwoEvents, goal: 2);
        session.Play(60, 0);
        session.Play(61, 10);
        session.Restart();
        var report = session.Report(100);
        Assert.Equal(0, report.CompletedEvents);
        Assert.Equal(0, report.WrongNoteCount);
        Assert.Equal(0, report.ElapsedMs);
        Assert.Equal(0, session.CurrentIndex);
        Assert.Equal(2, session.Goal);
    }

    [Fact]
    public void SetGoalKeepsPositionAndAppliesAtPassEnd()
    {
        var session = new PracticeSession(TwoEvents, goal: 3);
        session.Play(60, 0);
        session.Play(62, 1); // pass 1 clean
        session.Play(60, 2);
        session.SetGoal(2);
        Assert.Equal(1, session.CurrentIndex);
        Assert.Equal(2, session.Pass);
        Assert.Equal(GradeResult.GoalReached, session.Play(62, 3));
        Assert.Throws<ArgumentOutOfRangeException>(() => session.SetGoal(0));
    }

    [Fact]
    public void AWrongFirstNoteStartsThePass()
    {
        var session = new PracticeSession(TwoEvents, goal: 2);
        Assert.False(session.PassStarted);
        session.Play(61, 0);
        Assert.True(session.PassStarted);
        session.Play(60, 1);
        session.Play(62, 2); // pass 1 ends; pass 2 has no input yet
        Assert.False(session.PassStarted);
        session.Play(70, 3);
        Assert.True(session.PassStarted);
    }

    [Fact]
    public void EmptySectionIsRejected() =>
        Assert.Throws<ArgumentException>(() => new PracticeSession(TwoEvents, new Section(5, 6)));

    [Theory]
    [InlineData(new byte[] { 0x93, 60, 100 }, true)]
    [InlineData(new byte[] { 0x90, 60, 0 }, false)]
    [InlineData(new byte[] { 0x80, 60, 64 }, false)]
    public void Midi1NoteMessages(byte[] bytes, bool played) =>
        Assert.Equal(played, MidiParser.ParseMidi1(bytes)!.Value.IsPlayedNote);

    [Fact]
    public void Midi1IgnoresOtherMessages() => Assert.Null(MidiParser.ParseMidi1([0xB0, 64, 127]));

    [Fact]
    public void UmpMidi2NoteOn()
    {
        var on = MidiParser.ParseUmp([0x4091_3C00u, 0x0001_0000u])!.Value; // tiny 16-bit velocity stays > 0
        Assert.True(on.IsPlayedNote);
        Assert.Equal(60, on.Pitch);
        Assert.Equal(1, on.Channel);
        Assert.False(MidiParser.ParseUmp([0x4090_3C00u, 0x0000_0000u])!.Value.IsPlayedNote);
        Assert.True(MidiParser.ParseUmp([0x2090_3C40u])!.Value.IsPlayedNote);
    }

    [Fact]
    public void BleMidiRunningStatusAndTimestamps()
    {
        var parser = new BleMidiParser();
        // header, ts, NoteOn C4, running-status E4 (no ts), ts + running-status G4
        var msgs = parser.Feed([0x80, 0x81, 0x90, 60, 100, 64, 90, 0x82, 67, 80]);
        Assert.Equal([[0x90, 60, 100], [0x90, 64, 90], [0x90, 67, 80]], msgs);
        // running status carries into the next packet
        Assert.Equal([[0x90, 72, 0]], parser.Feed([0x80, 0x81, 72, 0]));
    }

    [Fact]
    public void BleMidiRealtimeAndSysExAcrossPackets()
    {
        var parser = new BleMidiParser();
        var first = parser.Feed([0x80, 0x80, 0xF0, 0x7E, 0x01, 0x81, 0xF8, 0x02]);
        Assert.Equal([[0xF8]], first);
        var second = parser.Feed([0x80, 0x03, 0x82, 0xF7, 0x83, 0x80, 60, 0]);
        Assert.Equal([[0xF0, 0x7E, 0x01, 0x02, 0x03, 0xF7], [0x80, 60, 0]], second);
    }

    [Fact]
    public void BleMidiRejectsPacketWithoutHeader() => Assert.Empty(new BleMidiParser().Feed([0x10, 0x90, 60, 1]));

    [Fact]
    public void PlaybackMergesTiedNotes()
    {
        var timeline = FixtureTests.LoadTimeline("ode-to-joy");
        var notes = timeline.PlaybackNotes();
        var tied = Assert.Single(notes, n => n.NoteIds.Count > 1);
        Assert.True(tied.OffMs > tied.OnMs);
        Assert.DoesNotContain(notes, n => n.NoteIds[0] == tied.NoteIds[1]);
        Assert.Equal(notes.OrderBy(n => n.OnMs), notes, ReferenceEqualityComparer.Instance);
    }

    [Fact]
    public void DemoPlanReleasesBeforeRestrikeAndScalesSpeed()
    {
        var notes = FixtureTests.LoadTimeline("twinkle").PlaybackNotes();
        var plan = new PianoCoach.Playback.DemoPlan(notes, speed: 0.5, hands: Hands.Right);
        var first = plan.Due(1200); // the first two right-hand C4 quarters at 100 bpm = 600 ms each, doubled
        Assert.Equal(
            [(0.0, "NoteOn"), (1200.0, "NoteOff"), (1200.0, "NoteOn")],
            first.Select(a => (a.AtMs, a.Kind.ToString())));
        Assert.All(first, a => Assert.Equal(60, a.Pitch));
        Assert.Empty(plan.Due(1200));
        var rest = plan.Due(double.MaxValue);
        Assert.Equal(PianoCoach.Playback.DemoActionKind.End, rest[^1].Kind);
        Assert.True(plan.Done);
    }

    [Fact]
    public void ListenPlaysOnlyTheSectionFromItsStart()
    {
        // P2/R7: notes and followed measures starting in the span play from its start; a note held past it is released there.
        PlaybackNote[] notes = [new(0, 1000, 60, 1, ["a"]), new(1000, 3000, 62, 1, ["b"]), new(1500, 1800, 48, 2, ["c"]), new(2000, 2500, 64, 1, ["d"])];
        MeasureMark[] marks = [new(0, "m1", 1000), new(1000, "m2", 2000), new(2000, "m3", 3000)];
        var plan = new PianoCoach.Playback.DemoPlan(notes, speed: 0.5, hands: Hands.Right, measures: marks, span: (1000, 2000));

        var actions = plan.Due(double.MaxValue);
        Assert.Equal(
            [(0.0, "Measure", "m2"), (0.0, "NoteOn", "b"), (2000.0, "NoteOff", "b"), (2000.0, "End", "")],
            actions.Select(a => (a.AtMs, a.Kind.ToString(), a.NoteIds.Count > 0 ? a.NoteIds[0] : "")).OrderBy(a => a.AtMs).ThenBy(a => a.Item2 == "End"));
        Assert.Equal(2000, plan.DurationMs);
    }

    [Fact]
    public void PlayedSpanCoversTheSectionsMeasures()
    {
        var timeline = FixtureTests.LoadTimeline("twinkle");
        var marks = timeline.PerformanceMeasureMarks();
        Assert.Equal((marks[1].OnMs, marks[2].EndMs), timeline.PlayedSpanMs((2, 1), (3, 1)));
        Assert.Equal((marks[1].OnMs, marks[1].EndMs), timeline.PlayedSpanMs((2, 1), (2, 1)));
        Assert.Null(timeline.PlayedSpanMs((3, 1), (2, 1)));
        Assert.Null(timeline.PlayedSpanMs((2, 2), (3, 1)));

        var section = new PianoCoach.Playback.DemoPlan(timeline.PlaybackNotes(), hands: Hands.Right, measures: marks, span: timeline.PlayedSpanMs((2, 1), (3, 1)));
        var expected = timeline.ExpectedEvents(Hands.Right).Where(e => e.Measure is 2 or 3).Sum(e => e.Pitches.Count);
        Assert.Equal(expected, section.Due(double.MaxValue).Count(a => a.Kind == PianoCoach.Playback.DemoActionKind.NoteOn));
    }

    [Fact]
    public void SvgNormalizerFlattensVerovioOutput()
    {
        const string svg = """
            <svg width="1800px" height="900px" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
              <desc>x</desc><defs><g id="E0A4"><path d="M0 0"/></g></defs>
              <style type="text/css">path {stroke:currentColor}</style>
              <svg class="definition-scale" viewBox="0 0 18000 9000">
                <g id="n1" class="note"><use xlink:href="#E0A4"/><path d="M1 1 L1 9" stroke-width="18"/></g>
                <g id="s1" class="section placeholder systemMilestone"><ellipse cx="1510" cy="-540" rx="90" ry="90"/></g>
                <text><tspan>Piano</tspan></text>
              </svg>
            </svg>
            """;
        var page = SvgForDirect2D.Normalize(svg);
        Assert.Equal((1800.0, 900.0), (page.Width, page.Height));
        Assert.Contains("viewBox=\"0 0 18000 9000\"", page.Svg);
        Assert.Contains("stroke=\"black\"", page.Svg);
        Assert.Contains("id=\"n1\"", page.Svg);
        Assert.DoesNotContain("<style", page.Svg);
        Assert.DoesNotContain("Piano", page.Svg);
        Assert.DoesNotContain("<ellipse", page.Svg);
        Assert.Contains("width=\"100%\"", page.Svg);
        Assert.Single(System.Text.RegularExpressions.Regex.Matches(page.Svg, "<svg"));
    }

    [Fact]
    public void SystemExtentsCoverWhatIsDrawnButNotTheNeighbourStaves()
    {
        // Two systems on a 1000-high page: staff lines at y 200–300 and 600–700. The first has a slur arching to y 100
        // and a glyph (scale 0.5: em 500) at y 400; the second has a slur whose control points overshoot into the
        // first system's staff (to y 250) and a pedal mark at y 850.
        const string svg = """
            <svg width="100px" height="100px" xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink">
              <svg viewBox="0 0 1000 1000">
                <g class="system">
                  <g id="m1" class="measure"><g class="staff"><path d="M0 200 L900 200"/><path d="M0 300 L900 300"/></g>
                    <g class="slur"><path d="M100 190 C200 100 300 100 400 190"/></g>
                    <use xlink:href="#E050" transform="translate(50, 400) scale(0.5, 0.5)"/></g>
                </g>
                <g class="system" transform="translate(0, 400)">
                  <g id="m2" class="measure"><g class="staff"><path d="M0 200 L900 200"/><path d="M0 300 L900 300"/></g>
                    <g class="slur"><path d="M100 190 C200 -150 300 -150 400 190"/></g>
                    <g class="pedal"><ellipse cx="80" cy="440" rx="10" ry="10"/></g>
                    <g class="relative"><path d="m0 0 l0 900"/></g></g>
                </g>
              </svg>
            </svg>
            """;
        var page = SvgForDirect2D.Normalize(svg);
        var systems = page.Systems!;
        Assert.Equal([0, 1], systems.Select(s => s.Index));
        // First: the glyph reaches 0.75 em (375) above y 400 (0.025, above the slur's 0.1) and half an em below, cut at the
        // second system's top staff line (0.6).
        Assert.Equal((0.025, 0.6, 0.2, 0.3), (Math.Round(systems[0].Top, 3), Math.Round(systems[0].Bottom, 3), systems[0].StaffTop, systems[0].StaffBottom));
        // Second: the overshooting slur is cut at the first system's bottom staff line; the pedal mark (850) is included.
        Assert.Equal((0.3, 0.85, 0.6, 0.7), (Math.Round(systems[1].Top, 3), Math.Round(systems[1].Bottom, 3), systems[1].StaffTop, systems[1].StaffBottom));
    }

    [Fact]
    public void ScoreZoomStepsClampsAndRemembersPerProfile()
    {
        Assert.Equal((110, 90, 200, 50), (ScoreZoom.In(100), ScoreZoom.Out(100), ScoreZoom.In(200), ScoreZoom.Out(50)));
        Assert.Equal((125, 110), (ScoreZoom.In(112), ScoreZoom.Out(112)));
        Assert.Equal((50, 200, 100, 133), (ScoreZoom.Clamp(10), ScoreZoom.Clamp(999), ScoreZoom.Clamp(double.NaN), ScoreZoom.Clamp(133.4)));
        Assert.True(ScoreZoom.TryParse(ScoreZoom.Serialize(new Dictionary<string, int> { ["kid"] = 150, ["parent"] = 75 }), out var map));
        Assert.Equal(new Dictionary<string, int> { ["kid"] = 150, ["parent"] = 75 }, map);
        Assert.True(ScoreZoom.TryParse("{\"a\": 400, \"b\": 1}", out map));
        Assert.Equal(new Dictionary<string, int> { ["a"] = 200, ["b"] = 50 }, map);
        Assert.False(ScoreZoom.TryParse("not json", out _));
        Assert.True(ScoreZoom.TryParse(null, out map) && map.Count == 0);
    }

    // M0 #43: a zoom file that cannot be read when the app starts must not be replaced by a map of only the new zoom.
    [Fact]
    public void ZoomPreferencesNeverOverwriteAFileTheyCouldNotRead()
    {
        var dir = Directory.CreateTempSubdirectory("pc-zoom-").FullName;
        try
        {
            var path = Path.Combine(dir, "zoom.json");
            File.WriteAllText(path, "{\"default\":150,\"kid\":75}");
            var prefs = new ZoomPreferences(path);
            using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.None))
            {
                Assert.Equal(100, prefs.For("default"));
                Assert.False(prefs.Remember("default", 110));
                Assert.Equal(110, prefs.For("default"));
            }

            Assert.Equal("{\"default\":150,\"kid\":75}", File.ReadAllText(path));
            Assert.True(prefs.Remember("default", 125));
            Assert.True(ScoreZoom.TryParse(File.ReadAllText(path), out var saved));
            Assert.Equal(new Dictionary<string, int> { ["default"] = 125, ["kid"] = 75 }, saved);
            Assert.Equal((125, 75), (new ZoomPreferences(path).For("default"), new ZoomPreferences(path).For("kid")));

            // Not a zoom map: set aside, not silently lost.
            File.WriteAllText(path, "garbage");
            var fresh = new ZoomPreferences(path);
            Assert.Equal(100, fresh.For("kid"));
            Assert.True(fresh.Remember("kid", 90));
            Assert.Equal("garbage", File.ReadAllText(path + ".unreadable"));
            Assert.Equal(90, new ZoomPreferences(path).For("kid"));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void ZoomPreferencesReportAWriteTheyCouldNotMake()
    {
        var dir = Directory.CreateTempSubdirectory("pc-zoom-").FullName;
        try
        {
            var path = Path.Combine(dir, "zoom.json");
            File.WriteAllText(path, "{\"kid\":75}");
            Directory.CreateDirectory(path + ".tmp"); // the temp file cannot be written
            var prefs = new ZoomPreferences(path);
            Assert.False(prefs.Remember("default", 150));
            Assert.NotNull(prefs.LastError);
            Assert.Equal("{\"kid\":75}", File.ReadAllText(path));
            Assert.Equal(150, prefs.For("default"));

            Directory.Delete(path + ".tmp");
            Assert.True(prefs.Remember("default", 150));
            Assert.Null(prefs.LastError);
            Assert.Equal((150, 75), (new ZoomPreferences(path).For("default"), new ZoomPreferences(path).For("kid")));
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void AScrollDuringAZoomOrRelayoutIsTheUsers()
    {
        var scrolls = new ScrollOwnership();
        scrolls.Ours(400);
        Assert.False(scrolls.Settled(401)); // our follow scroll

        // A zoom starts a re-layout and scrolls to the current system, but the user's scroll lands first.
        scrolls.LayoutStarted();
        scrolls.Ours(900);
        Assert.True(scrolls.Settled(1500));
        Assert.True(scrolls.UserMoved);
        Assert.True(scrolls.Settled(900)); // the stale request was dropped: a later settle there is not ours

        // Our moves settle in order; a skipped one (superseded) does not make the next one the user's.
        scrolls.LayoutStarted();
        scrolls.Ours(100);
        scrolls.Ours(200);
        Assert.False(scrolls.Settled(200));
        Assert.False(scrolls.UserMoved);

        scrolls.OursAnywhere(); // the pinch reset
        Assert.False(scrolls.Settled(37));
        Assert.False(scrolls.Settled(37)); // no movement is never the user's
        Assert.True(scrolls.Settled(80));
    }

    // M0 #48 R2: a pinch queues a reset and then a scroll to the current system; if both settle as one move, the reset
    // must not stay behind and swallow the user's next scroll.
    [Fact]
    public void APinchResetThatSettlesWithItsScrollDoesNotSwallowTheNextUserScroll()
    {
        var scrolls = new ScrollOwnership();
        scrolls.OursAnywhere();
        scrolls.LayoutStarted();
        scrolls.Ours(0);
        Assert.False(scrolls.Settled(0));
        Assert.True(scrolls.Settled(250));
        Assert.True(scrolls.UserMoved);

        // A reset asked for after a scroll still waits for its own settle.
        scrolls.Ours(500);
        scrolls.OursAnywhere();
        Assert.False(scrolls.Settled(500));
        Assert.False(scrolls.Settled(613));
        Assert.True(scrolls.Settled(700));
    }

    // M0 #48 R1: a zoom file locked when it is first read must not hide the notice of the first save that fails.
    [Fact]
    public void AFailedFirstReadStillReportsTheFirstFailedSaveOnce()
    {
        var dir = Directory.CreateTempSubdirectory("pc-zoom-").FullName;
        try
        {
            var path = Path.Combine(dir, "zoom.json");
            File.WriteAllText(path, "{\"default\":150,\"kid\":75}");
            var prefs = new ZoomPreferences(path);
            using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.None))
            {
                Assert.Equal(100, prefs.For("default"));
                Assert.NotNull(prefs.LastError);
                Assert.False(prefs.Remember("default", 110));
                Assert.True(prefs.NewSaveFailure);
                Assert.False(prefs.Remember("default", 125));
                Assert.False(prefs.NewSaveFailure); // once per run of failures
            }

            Assert.True(prefs.Remember("default", 125));
            Assert.False(prefs.NewSaveFailure);
            using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.None))
            {
                Assert.False(prefs.Remember("default", 150));
                Assert.True(prefs.NewSaveFailure); // a new run after a save
            }
        }
        finally
        {
            Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public async Task ARendererFailureIsReportedButAClosedWindowIsNot()
    {
        var (pages, error) = await ScoreRelayout.TryAsync(_ => throw new InvalidOperationException("Verovio refused width 9000"), 9000);
        Assert.Null(pages);
        Assert.Equal("Verovio refused width 9000", error);
        Assert.Equal("bad svg", (await ScoreRelayout.TryAsync(_ => throw new FormatException("bad svg"), 1)).Error);

        var closed = await ScoreRelayout.TryAsync(_ => throw new ObjectDisposedException("toolkit"), 1);
        Assert.Equal((null, null), (closed.Pages, closed.Error));

        IReadOnlyList<SvgForDirect2D.Page> laid = [];
        Assert.Same(laid, (await ScoreRelayout.TryAsync(_ => Task.FromResult(laid), 1)).Pages);
    }

    [Fact]
    public void BleScanTakesTheNameFromAPacketWithoutTheMidiService()
    {
        // As captured from a Roland FP-10: UUID in the scan response, name in the plain advertisement.
        var scan = new PianoCoach.Input.BleScanResults();
        scan.Observe(0xD6243548BAE0, "", offersMidiService: true);
        scan.Observe(0xD6243548BAE0, "FP-10", offersMidiService: false);
        scan.Observe(0x229204D1B86B, "Bose Flex 2 SoundLink", offersMidiService: false);
        scan.Observe(0x111111111111, null, offersMidiService: true);
        Assert.Equal([(0xD6243548BAE0UL, (string?)"FP-10"), (0x111111111111UL, null)], scan.MidiDevices());
    }

    [Fact]
    public void ExpectedEventsCarryDrawableIds()
    {
        var ev = FixtureTests.LoadTimeline("twinkle").ExpectedEvents(Hands.Both)[0];
        Assert.Equal(3, ev.NoteIds.Count);
    }

    [Fact]
    public void NormalizedFixturePageKeepsEveryNoteAndDropsWhatDirect2DCannotDraw()
    {
        var svg = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "verovio", "twinkle.page1.svg"));
        var page = SvgForDirect2D.Normalize(svg);
        Assert.True(page.Width > 0 && page.Height > 0);
        foreach (var id in FixtureTests.LoadTimeline("twinkle").ExpectedEvents(Hands.Both).SelectMany(e => e.NoteIds))
        {
            Assert.Contains($"id=\"{id}\"", page.Svg);
        }

        Assert.DoesNotContain("<style", page.Svg);
        Assert.DoesNotContain("<text", page.Svg);
        Assert.Single(System.Text.RegularExpressions.Regex.Matches(page.Svg, "<svg"));
    }
}
