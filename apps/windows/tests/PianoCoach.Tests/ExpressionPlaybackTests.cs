using PianoCoach.Playback;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>The demo plays the written pedal, dynamics, hairpins and articulations (never graded).</summary>
public class ExpressionPlaybackTests
{
    private static PerformanceScore Library(string name) =>
        PerformanceScore.TryParse(File.ReadAllText(Path.Combine(FixtureTests.FixturesDir, "library", "scores", name + ".musicxml")))
        ?? throw new InvalidDataException(name);

    private static MeasurePlay First(PerformanceScore score, int measure) => score.Measures.First(m => m.Measure == measure);

    [Fact]
    public void MoonlightThreePedalMarksAreScheduledAsSustain()
    {
        var score = Library("beethoven-moonlight-3");
        var pedals = score.Pedals;

        Assert.True(pedals.Count(p => p.Down) >= 20, $"{pedals.Count(p => p.Down)} pedal downs");
        // Down and up alternate and the pedal is lifted at the end.
        Assert.All(pedals.Select((p, i) => (p, i)), x => Assert.Equal(x.i % 2 == 0, x.p.Down));
        Assert.False(pedals[^1].Down);
        Assert.True(pedals.Zip(pedals.Skip(1)).All(x => x.First.Quarter <= x.Second.Quarter));
        // The first pedal is the one written in measure 2 (bar 1 has none).
        var m2 = First(score, 2);
        Assert.InRange(pedals[0].Quarter, m2.Quarter, m2.Quarter + m2.Length);

        var marks = pedals.Select(p => new PedalMark(ScoreTimeline.QuarterToMs(score.TempoMap, p.Quarter), p.Down)).ToList();
        var plan = new DemoPlan([], pedals: marks);
        var actions = plan.Due(double.MaxValue);
        Assert.Equal(
            marks.Select(m => (m.AtMs, m.Down ? DemoActionKind.SustainOn : DemoActionKind.SustainOff)),
            actions.Where(a => a.Kind is DemoActionKind.SustainOn or DemoActionKind.SustainOff).Select(a => (a.AtMs, a.Kind)));
    }

    [Fact]
    public void ClairDeLuneDynamicsAndHairpinsSetTheVelocity()
    {
        var score = Library("debussy-clair-de-lune");

        // pp (MusicXML sound dynamics 36.67% of forte 90).
        Assert.Equal(33, score.Velocity(0));
        // m13 crescendo then m14 diminuendo: louder within the hairpin, back down after it.
        var m13 = First(score, 13);
        var m14 = First(score, 14);
        Assert.True(score.Velocity(m13.Quarter + (m13.Length * 0.9)) > score.Velocity(m13.Quarter));
        Assert.True(score.Velocity(m14.Quarter + (m14.Length * 0.9)) < score.Velocity(m14.Quarter + 0.01));
        // m31 p.
        Assert.Equal(49, score.Velocity(First(score, 31).Quarter));
        // The fixture writes no pedal marks, so Clair de lune plays without sustain.
        Assert.Empty(score.Pedals);
    }

    [Fact]
    public void PedalChangesAccentsAndArticulationsAreRead()
    {
        const string Xml = """
            <score-partwise version="4.0"><part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>
            <part id="P1"><measure number="1"><attributes><divisions>1</divisions></attributes>
            <direction><direction-type><pedal type="start"/></direction-type></direction>
            <direction><direction-type><dynamics><sf/></dynamics></direction-type></direction>
            <note><pitch><step>C</step><octave>4</octave></pitch><duration>1</duration><notations><articulations><staccato/><accent/></articulations></notations></note>
            <direction><direction-type><pedal type="change"/></direction-type></direction>
            <note><pitch><step>D</step><octave>4</octave></pitch><duration>1</duration><notations><articulations><staccatissimo/><strong-accent/></articulations></notations></note>
            <direction><direction-type><dynamics><fp/></dynamics></direction-type><sound damper-pedal="no"/></direction>
            <note><pitch><step>E</step><octave>4</octave></pitch><duration>1</duration></note>
            <direction><direction-type><dynamics><ff/></dynamics></direction-type><sound damper-pedal="yes"/></direction>
            <note><pitch><step>F</step><octave>4</octave></pitch><duration>1</duration></note>
            </measure></part></score-partwise>
            """;
        var score = PerformanceScore.TryParse(Xml)!;

        Assert.Equal(
            [new PedalChange(0, true), new PedalChange(1, false), new PedalChange(1, true), new PedalChange(2, false), new PedalChange(3, true)],
            score.Pedals);
        // sf accents its note and leaves the level; fp is forte at once, then piano.
        Assert.Equal([108, PerformanceScore.DefaultVelocity, 108, 108], new[] { 0d, 1, 2, 3 }.Select(score.Velocity));
        Assert.Equal(54, score.Velocity(2.5));
        Assert.Equal((0.5, 12), score.Articulation(0, 0, 1, 60));
        Assert.Equal((0.35, 20), score.Articulation(0, 1, 1, 62));
        Assert.Equal((1d, 0), score.Articulation(0, 2, 1, 64));
    }

    [Fact]
    public void ALevelWrittenInsideAHairpinEndsItAndHolds()
    {
        // p + crescendo at 0, f at 2, mf at 3, wedge stop at 4: the ramp reaches f, then mf holds past the stop.
        const string Xml = """
            <score-partwise version="4.0"><part-list><score-part id="P1"><part-name>Piano</part-name></score-part></part-list>
            <part id="P1"><measure number="1"><attributes><divisions>2</divisions></attributes>
            <direction><direction-type><dynamics><p/></dynamics></direction-type></direction>
            <direction><direction-type><wedge type="crescendo"/></direction-type></direction>
            <note><pitch><step>C</step><octave>4</octave></pitch><duration>4</duration></note>
            <direction><direction-type><dynamics><f/></dynamics></direction-type></direction>
            <note><pitch><step>D</step><octave>4</octave></pitch><duration>2</duration></note>
            <direction><direction-type><dynamics><mf/></dynamics></direction-type></direction>
            <note><pitch><step>E</step><octave>4</octave></pitch><duration>2</duration></note>
            </measure><measure number="2">
            <direction><direction-type><wedge type="stop"/></direction-type></direction>
            <note><pitch><step>F</step><octave>4</octave></pitch><duration>8</duration></note>
            </measure></part></score-partwise>
            """;
        var score = PerformanceScore.TryParse(Xml)!;

        Assert.Equal(54, score.Velocity(0));
        Assert.Equal(75, score.Velocity(1));
        Assert.Equal(96, score.Velocity(2));
        Assert.Equal(80, score.Velocity(3.5));
        Assert.Equal(80, score.Velocity(4.5));
        Assert.Equal(80, score.Velocity(7));
    }

    [Fact]
    public void ListeningToASectionKeepsItsDynamicsAndThePedalHeldIntoIt()
    {
        var notes = new[] { new PlaybackNote(0, 900, 60, 1, ["a"], 40), new PlaybackNote(1000, 1500, 62, 1, ["b"], 96) };
        var pedals = new[] { new PedalMark(500, true), new PedalMark(1200, false), new PedalMark(1300, true), new PedalMark(2500, false) };
        var plan = new DemoPlan(notes, pedals: pedals, span: (1000, 2000));

        var actions = plan.Due(double.MaxValue).Select(a => $"{a.AtMs} {a.Kind} {a.Velocity}").ToList();
        Assert.Equal(["0 NoteOn 96", "0 SustainOn 90", "200 SustainOff 90", "300 SustainOn 90", "500 NoteOff 90", "500 End 90"], actions);
    }

    [Theory]
    [InlineData(false, "0 SustainOff")]
    [InlineData(true, "0 SustainOn")]
    public void APedalWrittenExactlyAtTheSectionStartWinsOverTheOneHeldIntoIt(bool down, string expected)
    {
        var notes = new[] { new PlaybackNote(1000, 1200, 60, 1, ["a"], 54), new PlaybackNote(1500, 1800, 62, 1, ["b"], 96) };
        var pedals = new[] { new PedalMark(500, true), new PedalMark(1000, down) };
        var plan = new DemoPlan(notes, pedals: pedals, span: (1000, 2000));

        var sustain = plan.Due(double.MaxValue).Where(a => a.Kind is DemoActionKind.SustainOn or DemoActionKind.SustainOff)
            .Select(a => $"{a.AtMs} {a.Kind}").ToList();
        Assert.Equal([expected], sustain);
    }

    [Fact]
    public async Task ThePlayerSendsVelocityAndPedalAndLeavesTheLiftToAllNotesOff()
    {
        var output = new Recording();
        using var player = new DemoPlayer(() => Task.FromResult<IDemoOutput>(output), a => a());
        var stopped = new TaskCompletionSource();
        player.Stopped += () => stopped.TrySetResult();
        var plan = new DemoPlan([new PlaybackNote(0, 60_000, 60, 1, ["a"], 33)], pedals: [new PedalMark(0, true)]);

        Assert.True(await player.StartAsync(plan));
        await WaitFor(() => output.Log.Count >= 2);
        player.Stop();
        await stopped.Task.WaitAsync(TimeSpan.FromSeconds(5));

        Assert.Equal(["on 60 33", "pedal down", "off 60", "all off"], output.Log);
    }

    private static async Task WaitFor(Func<bool> condition)
    {
        for (var i = 0; i < 250 && !condition(); i++)
        {
            await Task.Delay(20);
        }

        Assert.True(condition());
    }

    private sealed class Recording : IDemoOutput
    {
        private readonly List<string> _log = [];

        public List<string> Log
        {
            get
            {
                lock (_log)
                {
                    return [.. _log];
                }
            }
        }

        private void Add(string s)
        {
            lock (_log)
            {
                _log.Add(s);
            }
        }

        public void NoteOn(int pitch) => Add($"on {pitch}");

        public void NoteOn(int pitch, int velocity) => Add($"on {pitch} {velocity}");

        public void NoteOff(int pitch) => Add($"off {pitch}");

        public void Sustain(bool down) => Add(down ? "pedal down" : "pedal up");

        public void AllNotesOff() => Add("all off");
    }
}
