using System.Xml.Linq;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>
/// Runs the real verovio.dll on the bundled MusicXML and checks R1 against the shared expected events.
/// Needs VEROVIO_DIR (folder with verovio.dll and data/); CI sets it after building Verovio.
/// </summary>
public class VerovioTests
{
    internal static readonly string? Dir = Environment.GetEnvironmentVariable("VEROVIO_DIR");
    internal static readonly Lazy<bool> Init = new(() =>
    {
        if (Dir is null)
        {
            return false;
        }

        VerovioToolkit.UseLibraryFrom(Dir);
        return true;
    });

    [Fact]
    public void RealVerovioLoadsAScoreWhoseOrphanVoltaWasLeftOut()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "complex", "rejected", "volta-without-repeat.musicxml"));
        var live = tk.LoadTimeline(OmrRepair.WithoutEndings(xml, 1, 2));
        Assert.Equal([1, 2, 3, 4], live.ExpectedEvents(Hands.Both).Select(e => e.Measure));
    }

    [Fact]
    public void RealVerovioDrawsFingerNumbersAsGlyphsWithSuggestionsLighter()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "scores", "c-major-scale.musicxml"));
        var marks = new Dictionary<int, FingerMark> { [0] = new("C4", 2) };
        var doc = ScoreDocument.Load(tk, Fingering.Decorate(xml, marks, FingeringDisplay.All));
        var svg = XDocument.Parse(doc.Pages[0].Svg);
        XNamespace s = "http://www.w3.org/2000/svg";
        Assert.Empty(svg.Descendants(s + "text"));
        var fings = svg.Descendants(s + "g").Where(g => ((string?)g.Attribute("class"))?.Split(' ').Contains("fing") == true).ToList();
        Assert.Equal(Fingering.Suggest(xml).Count, fings.Count);
        Assert.All(fings, f => Assert.NotEmpty(f.Descendants(s + "use")));
        var colored = fings.Count(f => f.Descendants(s + "g").Any(g => (string?)g.Attribute("fill") == Fingering.SuggestionColor));
        Assert.Equal(fings.Count - 1, colored);
        Assert.Contains(svg.Descendants(s + "g"), g => (string?)g.Attribute("id") == "pc-finger-2");

        var off = ScoreDocument.Load(tk, Fingering.Decorate(xml, marks, FingeringDisplay.Off));
        Assert.DoesNotContain(XDocument.Parse(off.Pages[0].Svg).Descendants(s + "g"), g => ((string?)g.Attribute("class"))?.Contains("fing") == true);

        // Turning fingering off draws the score again without it: the demo still follows the score's measures.
        var redrawn = ScoreDocument.Render(tk, Fingering.Decorate(xml, marks, FingeringDisplay.Off), 2100, measureIds: doc.Timeline.MeasureIds);
        Assert.Equal(doc.Timeline.MeasureIds, redrawn.SelectMany(p => p.Measures!).Select(box => box.Id));
    }

    [Theory]
    [MemberData(nameof(ComplexFixtureTests.Scores), MemberType = typeof(ComplexFixtureTests))]
    public void RealVerovioLoadsComplexScoresInPerformanceOrder(string name)
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "complex", "scores", name + ".musicxml"));
        var live = tk.LoadTimeline(xml);
        var performance = PerformanceScore.TryParse(xml)!;
        foreach (var hands in Enum.GetValues<Hands>())
        {
            var want = performance.Events(hands);
            var got = live.ExpectedEvents(hands);
            Assert.Equal(want.Select(e => (e.Measure, e.Occurrence, string.Join(",", e.Pitches))), got.Select(e => (e.Measure, e.Occurrence, string.Join(",", e.Pitches))));
            var undrawn = got.Where(e => e.NoteIds.Count == 0).ToList();
            Assert.True(undrawn.Count == 0, $"{hands}: {undrawn.Count} events without drawn notes, e.g. {string.Join("; ", undrawn.Take(4).Select(e => $"q{e.Quarter} m{e.Measure} b{e.Beat} [{string.Join(",", e.Pitches)}]"))}");
        }
    }

    [Theory]
    [MemberData(nameof(LibraryCatalogTests.BundledIds), MemberType = typeof(LibraryCatalogTests))]
    public void RealVerovioLoadsEveryLibraryPiece(string id)
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var xml = LibraryCatalogTests.Xml(id);
        var live = tk.LoadTimeline(xml);
        var want = PerformanceScore.TryParse(xml)!.Events(Hands.Both);
        var got = live.ExpectedEvents(Hands.Both);
        Assert.Equal(want.Select(e => (e.Measure, e.Occurrence, string.Join(",", e.Pitches))), got.Select(e => (e.Measure, e.Occurrence, string.Join(",", e.Pitches))));
        // Every written note links to a drawn principal note of its pitch (never a grace note), including cross-staff
        // notes, principals after grace notes and cadenza runs whose written durations do not add up.
        var graces = GraceIds(tk);
        var undrawn = got.SelectMany(e => e.Pitches.Except(e.NoteIds.Where(n => !graces.Contains(n)).Select(tk.GetMidiPitch)).Select(pitch => (e, pitch))).ToList();
        Assert.True(undrawn.Count == 0, $"{undrawn.Count} notes without drawn notes, e.g. {string.Join("; ", undrawn.Take(4).Select(u => $"q{u.e.Quarter} m{u.e.Measure} b{u.e.Beat} {u.pitch}"))}");
        var linkedGraces = got.SelectMany(e => e.NoteIds.Where(graces.Contains).Select(n => (e, n))).ToList();
        Assert.True(linkedGraces.Count == 0, $"{linkedGraces.Count} principal notes link a grace note, e.g. {string.Join("; ", linkedGraces.Take(4).Select(u => $"q{u.e.Quarter} m{u.e.Measure} b{u.e.Beat} {u.n}"))}");
    }

    private static HashSet<string> GraceIds(VerovioToolkit tk) =>
        [.. XDocument.Parse(tk.GetMei()).Descendants().Where(e => e.Name.LocalName == "note" && ScoreTimeline.IsMeiGrace(e))
            .Select(e => (string)e.Attribute(XNamespace.Xml + "id")!)];

    // M0 #74 with Verovio itself: the principal after a same-pitch grace note links to its own glyph.
    [Fact]
    public void RealVerovioLinksThePrincipalAfterASamePitchGraceNote()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var first = tk.LoadTimeline(ComplexFixtureTests.SamePitchGraceXml).ExpectedEvents(Hands.Both)[0];
        var graces = GraceIds(tk);
        var principal = Assert.Single(XDocument.Parse(tk.GetMei()).Descendants().Where(e => e.Name.LocalName == "note"),
            e => !ScoreTimeline.IsMeiGrace(e) && tk.GetMidiPitch((string)e.Attribute(XNamespace.Xml + "id")!) == 60);
        Assert.NotEmpty(graces);
        Assert.Equal([(string)principal.Attribute(XNamespace.Xml + "id")!], first.NoteIds);
    }

    [Fact]
    public void RenderingAtAnotherWidthReflowsWithTheSameIds()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var xml = File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "complex", "scores", "chopin-nocturne-op9-no2.musicxml"));
        var doc = ScoreDocument.Load(tk, xml, ScoreDocument.PageWidthFor(1600));
        // The app lays out again on a pool thread: the elements keep their ids there too.
        IReadOnlyList<SvgForDirect2D.Page> narrow = [];
        var thread = new Thread(() => narrow = ScoreDocument.Render(tk, xml, ScoreDocument.PageWidthFor(600)));
        thread.Start();
        thread.Join();
        // A page PageWidthFor(px) wide is px SVG pixels wide (Verovio's units * scale / 100).
        Assert.Equal(1600, doc.Pages[0].Width, 0);
        Assert.Equal(600, narrow[0].Width, 0);
        static int Systems(IReadOnlyList<SvgForDirect2D.Page> pages) => pages.Sum(p => p.Systems!.Count);
        Assert.True(Systems(narrow) > Systems(doc.Pages) * 2, $"{Systems(narrow)} narrow vs {Systems(doc.Pages)} wide systems");
        // Every note the timeline plays, and every measure the demo follows, is found (by id) in both layouts.
        var ids = doc.Timeline.PlaybackNotes().SelectMany(n => n.NoteIds).Distinct().ToList();
        foreach (var pages in new[] { doc.Pages, narrow })
        {
            var drawn = pages.SelectMany(p => p.MeasureOfNote!.Keys).ToHashSet();
            Assert.All(ids, id => Assert.Contains(id, drawn));
            Assert.Equal(doc.Timeline.MeasureIds, pages.SelectMany(p => p.Measures!).Select(box => box.Id));
            // Each system's extent holds its staves and stays inside the page.
            Assert.All(pages.SelectMany(p => p.Systems!), s => Assert.True(0 <= s.Top && s.Top <= s.StaffTop && s.StaffBottom <= s.Bottom && s.Bottom <= 1, s.ToString()));
        }
    }

    [Theory]
    [MemberData(nameof(ComplexFixtureTests.Scores), MemberType = typeof(ComplexFixtureTests))]
    public void DemoAndFollowingUsePerformanceOrder(string name)
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var doc = ScoreDocument.Load(tk, File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "complex", "scores", name + ".musicxml")));
        var timeline = doc.Timeline;
        var map = timeline.TempoMap;
        var demo = timeline.PerformancePlaybackNotes();
        foreach (var hands in Enum.GetValues<Hands>())
        {
            // Every expected event sounds in the demo at its performance time (R8.7), in the hand it belongs to. Verovio
            // rolls arpeggios and plays on-beat graces first, so such notes may start up to half a quarter later (as ScoreTimeline maps them).
            var notes = demo.Where(n => hands switch { Hands.Right => n.Staff == 1, Hands.Left => n.Staff == 2, _ => true }).ToList();
            var missing = timeline.ExpectedEvents(hands)
                .SelectMany(e => e.Pitches.Select(pitch => (e, pitch)))
                .Where(x => !notes.Any(n => n.Pitch == x.pitch && n.OnMs > ScoreTimeline.QuarterToMs(map, x.e.Quarter) - 1 && n.OnMs < ScoreTimeline.QuarterToMs(map, x.e.Quarter + 0.5) + 1))
                .ToList();
            Assert.True(missing.Count == 0, $"{hands}: {missing.Count} expected notes not in the demo, e.g. {string.Join("; ", missing.Take(4).Select(x => $"m{x.e.Measure}/{x.e.Occurrence} b{x.e.Beat} {x.pitch} want {ScoreTimeline.QuarterToMs(map, x.e.Quarter):0} got {string.Join(",", notes.Where(n => n.Pitch == x.pitch).Select(n => n.OnMs).OrderBy(o => Math.Abs(o - ScoreTimeline.QuarterToMs(map, x.e.Quarter))).Take(2).Select(o => o.ToString("0", System.Globalization.CultureInfo.InvariantCulture)))}"))}");
        }

        // Every drawn event can be followed: its first note lies in a located measure on its page (R8.11).
        foreach (var e in timeline.ExpectedEvents(Hands.Both))
        {
            var page = doc.Pages[doc.PageOf(e.NoteIds[0])];
            Assert.True(page.MeasureOfNote!.TryGetValue(e.NoteIds[0], out var m), $"m{e.Measure} note {e.NoteIds[0]} has no measure box");
            var box = page.Measures![m];
            Assert.True(box.Left >= 0 && box.Right <= 1 && box.Top >= 0 && box.Bottom <= 1 && box.Left < box.Right && box.Top < box.Bottom, $"m{e.Measure}: {box}");
        }

        // The demo follows every played measure in performance order, rests included, and each one is drawn (R8.11).
        var marks = timeline.PerformanceMeasureMarks();
        Assert.Equal(timeline.Performance!.Measures.Count, marks.Count);
        Assert.True(marks.Zip(marks.Skip(1)).All(x => x.First.OnMs < x.Second.OnMs));
        var drawn = doc.Pages.SelectMany(page => page.Measures!).Select(box => box.Id).ToHashSet();
        Assert.All(marks, mark => Assert.Contains(mark.MeasureId, drawn));
    }

    [Fact]
    public void DemoFollowsAMeasureOfRests()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var doc = ScoreDocument.Load(tk, OneStaffScore(
            Measure(1, Whole("C", "")),
            Measure(2, """<note><rest measure="yes"/><duration>4</duration><type>whole</type><staff>1</staff></note>"""),
            Measure(3, Whole("D", ""))));
        var timeline = doc.Timeline;
        var plan = new Playback.DemoPlan(timeline.PerformancePlaybackNotes(), hands: Hands.Right, measures: timeline.PerformanceMeasureMarks());

        var follow = plan.Due(2000).Last(a => a.Kind == Playback.DemoActionKind.Measure).NoteIds[0];
        Assert.Equal(timeline.MeasureIds[1], follow);
        Assert.Contains(doc.Pages.SelectMany(page => page.Measures!), box => box.Id == follow);
    }

    [Fact]
    public void DemoKeepsTrailingRestMeasures()
    {
        if (!Init.Value)
        {
            return;
        }

        const string Rest = """<note><rest measure="yes"/><duration>4</duration><type>whole</type><staff>1</staff></note>""";
        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var timeline = ScoreDocument.Load(tk, OneStaffScore(Measure(1, Whole("C", "")), Measure(2, Rest), Measure(3, Rest))).Timeline;
        var plan = new Playback.DemoPlan(timeline.PerformancePlaybackNotes(), speed: 0.5, hands: Hands.Right, measures: timeline.PerformanceMeasureMarks());

        var actions = plan.Due(double.MaxValue);
        Assert.Equal(12000, plan.DurationMs);
        Assert.Equal(timeline.MeasureIds.Take(3), actions.Where(a => a.Kind == Playback.DemoActionKind.Measure).Select(a => a.NoteIds[0]));
        Assert.Equal([0d, 4000, 8000], actions.Where(a => a.Kind == Playback.DemoActionKind.Measure).Select(a => a.AtMs));
        Assert.Equal(Playback.DemoActionKind.End, actions[^1].Kind);
    }

    [Fact]
    public async Task RepeatedTiesStrikeEachOccurrenceAndKeepALaterTie()
    {
        if (!Init.Value)
        {
            return;
        }

        // m1 (tied into m2) is repeated: 1, 1, 2, 3, 4. Only the second m1 continues into m2; m3 ties into m4 on its own.
        const string start = """<tie type="start"/><notations><tied type="start"/></notations>""";
        const string stop = """<tie type="stop"/><notations><tied type="stop"/></notations>""";
        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var doc = ScoreDocument.Load(tk, OneStaffScore(
            Measure(1, Whole("C", start) + """<barline><repeat direction="backward" times="2"/></barline>"""),
            Measure(2, Whole("C", stop)),
            Measure(3, Whole("C", start)),
            Measure(4, Whole("C", stop))));
        Assert.Equal([1, 1, 2, 3, 4], doc.Timeline.Performance!.Measures.Select(m => m.Measure));

        var notes = doc.Timeline.PerformancePlaybackNotes();
        Assert.Equal([(0.0, 2000.0), (2000.0, 6000.0), (6000.0, 10000.0)], notes.Select(n => (n.OnMs, n.OffMs)));

        var output = new Recorder();
        using var player = new Playback.DemoPlayer(() => Task.FromResult<Playback.IDemoOutput>(output), a => a());
        Assert.True(await player.StartAsync(new Playback.DemoPlan(notes, speed: 100, hands: Hands.Right)));
        await player.Idle.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(["on60", "off60", "on60", "off60", "on60", "off60"], output.Commands);
    }

    [Fact]
    public async Task ATieEndReachedByARepeatSoundsAtItsOwnOnset()
    {
        if (!Init.Value)
        {
            return;
        }

        // m1 ties into m2; m2-m3 repeat: 1, 2, 3, 2, 3. The second m2 is reached from m3, so its tied C is struck there.
        const string start = """<tie type="start"/><notations><tied type="start"/></notations>""";
        const string stop = """<tie type="stop"/><notations><tied type="stop"/></notations>""";
        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var doc = ScoreDocument.Load(tk, OneStaffScore(
            Measure(1, Whole("C", start)),
            Measure(2, """<barline location="left"><repeat direction="forward"/></barline>""" + Whole("C", stop)),
            Measure(3, Whole("D", "") + """<barline location="right"><repeat direction="backward"/></barline>""")));
        Assert.Equal([1, 2, 3, 2, 3], doc.Timeline.Performance!.Measures.Select(m => m.Measure));

        var notes = doc.Timeline.PerformancePlaybackNotes();
        Assert.Equal([(0.0, 4000.0, 60), (4000.0, 6000.0, 62), (6000.0, 8000.0, 60), (8000.0, 10000.0, 62)], notes.Select(n => (n.OnMs, n.OffMs, n.Pitch)));
        Assert.Single(notes[2].NoteIds);
        Assert.Equal(notes[0].NoteIds[1], notes[2].NoteIds[0]);

        var output = new Recorder();
        using var player = new Playback.DemoPlayer(() => Task.FromResult<Playback.IDemoOutput>(output), a => a());
        Assert.True(await player.StartAsync(new Playback.DemoPlan(notes, speed: 100, hands: Hands.Right)));
        await player.Idle.WaitAsync(TimeSpan.FromSeconds(5));
        Assert.Equal(["on60", "off60", "on62", "off62", "on60", "off60", "on62", "off62"], output.Commands);
    }

    /// <summary>
    /// The b583 crash: two ties ending on one note in Clair de lune made planning its demo throw, and WinUI closed the
    /// app. Every library score builds a demo plan for each hand selection.
    /// </summary>
    [Fact]
    public void EveryLibraryScorePlansADemo()
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        foreach (var path in Directory.GetFiles(Path.Combine(FixtureTests.FixturesDir, "library", "scores"), "*.musicxml"))
        {
            var timeline = ScoreDocument.Load(tk, File.ReadAllText(path)).Timeline;
            var notes = timeline.PerformancePlaybackNotes();
            Assert.NotEmpty(notes);
            foreach (var hands in new[] { Hands.Both, Hands.Right, Hands.Left })
            {
                var plan = new Playback.DemoPlan(notes, hands: hands, measures: timeline.PerformanceMeasureMarks());
                Assert.True(plan.DurationMs > 0, Path.GetFileName(path));
            }
        }
    }

    [Fact]
    public void DemoPlaysTheWrittenDynamicsArticulationsAndPedal()
    {
        if (!Init.Value)
        {
            return;
        }

        static string Quarter(string step, string marks = "") =>
            $"<note><pitch><step>{step}</step><octave>4</octave></pitch><duration>1</duration><type>quarter</type><staff>1</staff>{(marks.Length > 0 ? $"<notations><articulations>{marks}</articulations></notations>" : "")}</note>";
        static string Direction(string type, string sound = "") => $"<direction><direction-type>{type}</direction-type>{sound}</direction>";
        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var timeline = ScoreDocument.Load(tk, OneStaffScore(
            Measure(1, Direction("<dynamics><f/></dynamics>", "<sound dynamics=\"106.67\"/>") + Direction("<pedal type=\"start\"/>")
                + Quarter("C", "<staccato/>") + Quarter("D", "<accent/>") + Direction("<pedal type=\"stop\"/>")
                + "<note><pitch><step>E</step><octave>4</octave></pitch><duration>2</duration><type>half</type><staff>1</staff></note>"),
            Measure(2, Direction("<dynamics><p/></dynamics>") + Whole("F", "")))).Timeline;

        Assert.Equal(
            [(0d, 250d, 96), (500, 1000, 108), (1000, 2000, 96), (2000, 4000, 54)],
            timeline.PerformancePlaybackNotes().Select(n => (n.OnMs, n.OffMs, n.Velocity)));
        Assert.Equal([new PedalMark(0, true), new PedalMark(1000, false)], timeline.PerformancePedals());

        var plan = new Playback.DemoPlan(timeline.PerformancePlaybackNotes(), measures: timeline.PerformanceMeasureMarks(), pedals: timeline.PerformancePedals());
        var actions = plan.Due(double.MaxValue);
        Assert.Equal(
            [Playback.DemoActionKind.NoteOn, Playback.DemoActionKind.SustainOn],
            actions.Where(a => a.AtMs == 0 && a.Kind != Playback.DemoActionKind.Measure).Select(a => a.Kind));
        Assert.Equal(
            [Playback.DemoActionKind.SustainOff, Playback.DemoActionKind.NoteOff, Playback.DemoActionKind.NoteOn],
            actions.Where(a => a.AtMs == 1000).Select(a => a.Kind));
    }

    private static string Whole(string step, string tie) =>
        $"<note><pitch><step>{step}</step><octave>4</octave></pitch><duration>4</duration>{tie[..Math.Max(0, tie.IndexOf("<notations>", StringComparison.Ordinal))]}<type>whole</type><staff>1</staff>{(tie.Contains("<notations>", StringComparison.Ordinal) ? tie[tie.IndexOf("<notations>", StringComparison.Ordinal)..] : "")}</note>";

    private static string Measure(int number, string body) =>
        number == 1
            ? $"<measure number=\"1\"><attributes><divisions>1</divisions><staves>1</staves><time><beats>4</beats><beat-type>4</beat-type></time></attributes>{body}</measure>"
            : $"<measure number=\"{number}\">{body}</measure>";

    private static string OneStaffScore(params string[] measures) =>
        "<score-partwise version=\"4.0\"><part-list><score-part id=\"P1\"><part-name>Piano</part-name></score-part></part-list><part id=\"P1\">"
        + string.Concat(measures) + "</part></score-partwise>";

    private sealed class Recorder : Playback.IDemoOutput
    {
        private readonly List<string> _commands = [];

        public string[] Commands
        {
            get
            {
                lock (_commands)
                {
                    return [.. _commands];
                }
            }
        }

        public void NoteOn(int pitch) => Add($"on{pitch}");

        public void NoteOff(int pitch) => Add($"off{pitch}");

        private void Add(string command)
        {
            lock (_commands)
            {
                _commands.Add(command);
            }
        }
    }

    [Theory]
    [MemberData(nameof(FixtureTests.Scores), MemberType = typeof(FixtureTests))]
    public void RealVerovioMatchesExpectedEvents(string name)
    {
        if (!Init.Value)
        {
            return; // not configured locally; CI always sets VEROVIO_DIR
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        tk.SetOptions(new() { ["xmlIdSeed"] = 1 });
        var live = tk.LoadTimeline(File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "scores", name + ".musicxml")));
        var exported = FixtureTests.LoadTimeline(name);
        foreach (var hands in Enum.GetValues<Hands>())
        {
            var a = live.ExpectedEvents(hands);
            var b = exported.ExpectedEvents(hands);
            Assert.Equal(b.Select(e => (e.Quarter, e.Measure, e.Beat, string.Join(",", e.Pitches), string.Join(",", e.NoteIds))),
                         a.Select(e => (e.Quarter, e.Measure, e.Beat, string.Join(",", e.Pitches), string.Join(",", e.NoteIds))));
        }
        Assert.StartsWith("6.4.1", tk.Version);
        var page = SvgForDirect2D.Normalize(tk.RenderToSvg(1));
        Assert.Contains($"id=\"{live.ExpectedEvents(Hands.Both)[0].NoteIds[0]}\"", page.Svg);
    }

    [Theory]
    [MemberData(nameof(FixtureTests.Scores), MemberType = typeof(FixtureTests))]
    public void AppLayoutKeepsExpectedEventsAndFindsEveryNote(string name)
    {
        if (!Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var doc = ScoreDocument.Load(tk, File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "scores", name + ".musicxml")));
        var exported = FixtureTests.LoadTimeline(name);
        Assert.Equal(exported.ExpectedEvents(Hands.Both).SelectMany(e => e.NoteIds), doc.Timeline.ExpectedEvents(Hands.Both).SelectMany(e => e.NoteIds));
        Assert.NotEmpty(doc.Pages);
        foreach (var id in doc.Timeline.ExpectedEvents(Hands.Both).SelectMany(e => e.NoteIds))
        {
            var p = doc.PageOf(id);
            Assert.InRange(p, 0, doc.Pages.Count - 1);
            Assert.Contains($"id=\"{id}\"", doc.Pages[p].Svg);
        }
    }

    [Fact]
    public async Task LoaderRunsLoadsOneAtATimeOffTheCallerAndThenDisposes()
    {
        if (!Init.Value)
        {
            return;
        }

        var names = Directory.GetFiles(Path.Combine(FixtureTests.FixturesDir, "scores"), "*.musicxml").Select(p => Path.GetFileNameWithoutExtension(p)).ToList();
        var loader = new ScoreLoader(new VerovioToolkit(Path.Combine(Dir!, "data")));
        var docs = await Task.WhenAll(names.Select(n => loader.LoadAsync(File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "scores", n + ".musicxml")))));
        for (var i = 0; i < names.Count; i++)
        {
            Assert.Equal(FixtureTests.LoadTimeline(names[i]).ExpectedEvents(Hands.Both).Select(e => (e.Measure, e.Beat, string.Join(",", e.Pitches))), docs[i].Timeline.ExpectedEvents(Hands.Both).Select(e => (e.Measure, e.Beat, string.Join(",", e.Pitches))));
        }

        loader.Dispose();
        await Assert.ThrowsAsync<ObjectDisposedException>(() => loader.LoadAsync("<score-partwise/>"));
    }

    [Fact]
    public void GracedPrincipalsInTwoVoicesKeepTheirOwnDrawnNotes()
    {
        if (!Init.Value)
        {
            return;
        }

        // Verovio plays each on-beat grace first, moving the C4 principals (written q0 and q0.01) to q0.5 and q0.508.
        const string xml = """
            <score-partwise version="4.0">
              <part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>
              <part id="P1"><measure number="1">
                <attributes><divisions>100</divisions><staves>1</staves>
                  <time><beats>4</beats><beat-type>4</beat-type></time><clef><sign>G</sign><line>2</line></clef>
                </attributes>
                <note><grace steal-time-following="50"/><pitch><step>G</step><octave>4</octave></pitch><voice>1</voice><type>eighth</type><staff>1</staff></note>
                <note><pitch><step>C</step><octave>4</octave></pitch><duration>100</duration><voice>1</voice><type>quarter</type><staff>1</staff></note>
                <backup><duration>100</duration></backup><forward><duration>1</duration></forward>
                <note><grace steal-time-following="50"/><pitch><step>A</step><octave>4</octave></pitch><voice>2</voice><type>eighth</type><staff>1</staff></note>
                <note><pitch><step>C</step><octave>4</octave></pitch><duration>100</duration><voice>2</voice><type>quarter</type><staff>1</staff></note>
              </measure></part>
            </score-partwise>
            """;
        using var tk = new VerovioToolkit(Path.Combine(Dir!, "data"));
        var events = tk.LoadTimeline(xml).ExpectedEvents(Hands.Both);
        System.Xml.Linq.XNamespace mei = "http://www.music-encoding.org/ns/mei";
        var principals = System.Xml.Linq.XDocument.Parse(tk.GetMei()).Descendants(mei + "layer")
            .OrderBy(l => (string?)l.Attribute("n"))
            .Select(l => (string)l.Descendants(mei + "note").Single(n => (string?)n.Attribute("pname") == "c").Attribute(System.Xml.Linq.XNamespace.Xml + "id")!);
        Assert.Equal([0.0, 0.01], events.Select(e => e.Quarter));
        Assert.Equal(principals, events.Select(e => Assert.Single(e.NoteIds)));
    }
}
