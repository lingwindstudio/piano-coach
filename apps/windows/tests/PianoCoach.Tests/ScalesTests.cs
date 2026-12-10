using System.Xml.Linq;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>Generated scales (docs/ux.md "Scales"): all 24 keys for 1 and 2 octaves, evenness and the grid marks.</summary>
public class ScalesTests
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 1, 10, 0, 0, TimeSpan.Zero);

    public static TheoryData<string, int> AllScales()
    {
        var data = new TheoryData<string, int>();
        foreach (var k in Scales.All)
        {
            data.Add(k.Slug, 1);
            data.Add(k.Slug, 2);
        }

        return data;
    }

    private static ScaleKey Key(string slug) => Scales.All.Single(k => k.Slug == slug);

    [Fact]
    public void TheGridHasTheTwentyFourKeysInCircleOfFifthsOrderWithTheirSignatures()
    {
        Assert.Equal("C G D A E B F♯ D♭ A♭ E♭ B♭ F", string.Join(' ', Scales.Majors.Select(k => k.Label)));
        Assert.Equal("a e b f♯ c♯ g♯ e♭ b♭ f c g d", string.Join(' ', Scales.Minors.Select(k => k.Label)));
        // Sharps for G D A E B F♯ and e b f♯ c♯ g♯; flats for F B♭ E♭ A♭ D♭ and d g c f b♭ e♭.
        Assert.Equal([0, 1, 2, 3, 4, 5, 6, -5, -4, -3, -2, -1], Scales.Majors.Select(k => k.Fifths));
        Assert.Equal([0, 1, 2, 3, 4, 5, -6, -5, -4, -3, -2, -1], Scales.Minors.Select(k => k.Fifths));
        Assert.Equal(24, Scales.All.Select(k => k.Slug).Distinct().Count());
    }

    [Theory]
    [MemberData(nameof(AllScales))]
    public void EachHandGoesUpAndDownTheScaleSpelledOnConsecutiveLetters(string slug, int octaves)
    {
        var key = Key(slug);
        var intervals = key.Mode == ScaleMode.Major ? new[] { 0, 2, 4, 5, 7, 9, 11 } : [0, 2, 3, 5, 7, 8, 11];
        var right = Scales.Notes(key, ScaleHand.Right, octaves);
        var left = Scales.Notes(key, ScaleHand.Left, octaves);
        Assert.Equal((14 * octaves) + 1, right.Count);
        Assert.InRange(right[0].Midi, 60, 71);
        Assert.Equal(key.Step, right[0].Step);
        Assert.Equal(key.Alter, right[0].Alter);
        Assert.Equal(right.Select(n => n.Midi - 12), left.Select(n => n.Midi));
        Assert.Equal(right.Select(n => (n.Step, n.Alter)), left.Select(n => (n.Step, n.Alter)));
        var top = 7 * octaves;
        for (var d = 0; d <= top; d++)
        {
            Assert.Equal(right[0].Midi + (12 * (d / 7)) + intervals[d % 7], right[d].Midi);
            Assert.Equal("CDEFGAB"[("CDEFGAB".IndexOf(key.Step, StringComparison.Ordinal) + d) % 7], right[d].Step);
            Assert.Equal(right[d], right[(2 * top) - d]);
        }
    }

    [Theory]
    [InlineData("a-minor", 'G', 1)]
    [InlineData("gs-minor", 'F', 2)]
    [InlineData("eb-minor", 'D', 0)]
    [InlineData("bb-minor", 'A', 0)]
    [InlineData("c-minor", 'B', 0)]
    public void HarmonicMinorRaisesTheSeventh(string slug, char step, int alter)
    {
        var n = Scales.Notes(Key(slug), ScaleHand.Right, 1)[6];
        Assert.Equal((step, alter), (n.Step, n.Alter));
    }

    // docs/ux.md "Scales" fingering table, written out independently of the generator.
    private static readonly Dictionary<string, (string Right, int Top, int Bottom, string Left)> Table = new()
    {
        ["c-major"] = ("1231234", 5, 5, "1432132"),
        ["g-major"] = ("1231234", 5, 5, "1432132"),
        ["d-major"] = ("1231234", 5, 5, "1432132"),
        ["a-major"] = ("1231234", 5, 5, "1432132"),
        ["e-major"] = ("1231234", 5, 5, "1432132"),
        ["a-minor"] = ("1231234", 5, 5, "1432132"),
        ["e-minor"] = ("1231234", 5, 5, "1432132"),
        ["d-minor"] = ("1231234", 5, 5, "1432132"),
        ["g-minor"] = ("1231234", 5, 5, "1432132"),
        ["c-minor"] = ("1231234", 5, 5, "1432132"),
        ["f-major"] = ("1234123", 4, 5, "1432132"),
        ["f-minor"] = ("1234123", 4, 5, "1432132"),
        ["b-major"] = ("1231234", 5, 4, "1321432"),
        ["b-minor"] = ("1231234", 5, 4, "1321432"),
        ["fs-major"] = ("2341231", 2, 4, "4321321"),
        ["db-major"] = ("2312341", 2, 3, "3214321"),
        ["ab-major"] = ("3412312", 3, 3, "3214321"),
        ["eb-major"] = ("3123412", 3, 3, "3214321"),
        ["bb-major"] = ("4123123", 4, 3, "3214321"),
        ["fs-minor"] = ("3412312", 3, 4, "4321321"),
        ["cs-minor"] = ("3412312", 3, 3, "3214321"),
        ["gs-minor"] = ("3412312", 3, 3, "3214321"),
        ["eb-minor"] = ("3123412", 3, 2, "2143213"),
        ["bb-minor"] = ("4123123", 4, 2, "2132143"),
    };

    [Theory]
    [MemberData(nameof(AllScales))]
    public void EveryNoteHasItsFingerFromTheTableTheSameGoingDown(string slug, int octaves)
    {
        var (rightFingers, top, bottom, leftFingers) = Table[slug];
        var t = 7 * octaves;
        var right = Scales.Notes(Key(slug), ScaleHand.Right, octaves);
        var left = Scales.Notes(Key(slug), ScaleHand.Left, octaves);
        for (var d = 0; d <= t; d++)
        {
            Assert.Equal(d == t ? top : rightFingers[d % 7] - '0', right[d].Finger);
            Assert.Equal(d == 0 ? bottom : leftFingers[d % 7] - '0', left[d].Finger);
            Assert.Equal(right[d].Finger, right[(2 * t) - d].Finger);
            Assert.Equal(left[d].Finger, left[(2 * t) - d].Finger);
        }
    }

    [Theory]
    [MemberData(nameof(AllScales))]
    public void TheScoreReadsBackAsEighthsUpAndDownWithTheLastNoteToTheEndOfItsMeasure(string slug, int octaves)
    {
        var key = Key(slug);
        var score = PerformanceScore.TryParse(Scales.MusicXml(key, octaves)) ?? throw new InvalidDataException(slug);
        Assert.Equal(2 * octaves, score.Measures.Count);
        Assert.Equal([new TempoChange(0, 60)], score.TempoMap);
        foreach (var (hands, hand) in new[] { (Hands.Right, ScaleHand.Right), (Hands.Left, ScaleHand.Left) })
        {
            var events = score.Events(hands);
            Assert.Equal(Scales.Notes(key, hand, octaves).Select(n => n.Midi), events.Select(e => Assert.Single(e.Pitches)));
            Assert.Equal(Enumerable.Range(0, events.Count).Select(i => i * 0.5), events.Select(e => e.Quarter));
        }

        var both = score.Events(Hands.Both);
        Assert.Equal((14 * octaves) + 1, both.Count);
        Assert.All(both, e => Assert.Equal(2, e.Pitches.Count));

        var doc = XDocument.Parse(Scales.MusicXml(key, octaves));
        Assert.Equal(key.Fifths, (int)doc.Descendants("fifths").Single());
        Assert.Equal(Scales.Title(key, octaves), (string)doc.Descendants("work-title").Single());
        foreach (var m in doc.Descendants("measure"))
        {
            foreach (var staff in new[] { "1", "2" })
            {
                Assert.Equal(8, m.Elements("note").Where(n => (string)n.Element("staff")! == staff).Sum(n => (int)n.Element("duration")!));
            }
        }

        var last = doc.Descendants("note").Where(n => (string)n.Element("staff")! == "1").Last();
        Assert.Equal(octaves == 1 ? "quarter" : "half", (string)last.Element("type")!);
    }

    [Theory]
    [MemberData(nameof(AllScales))]
    public void AccidentalsShowExactlyWhereTheSignatureOrAnEarlierNoteDoesNotGiveThePitch(string slug, int octaves)
    {
        var key = Key(slug);
        var signature = Scales.SignatureAlters(key.Fifths);
        var doc = XDocument.Parse(Scales.MusicXml(key, octaves));
        foreach (var m in doc.Descendants("measure"))
        {
            foreach (var staff in new[] { "1", "2" })
            {
                var inForce = new Dictionary<(char, int), int>();
                foreach (var n in m.Elements("note").Where(n => (string)n.Element("staff")! == staff))
                {
                    var pitch = n.Element("pitch")!;
                    var step = ((string)pitch.Element("step")!)[0];
                    var octave = (int)pitch.Element("octave")!;
                    var alter = (int?)pitch.Element("alter") ?? 0;
                    var current = inForce.TryGetValue((step, octave), out var a) ? a : signature[step];
                    var shown = (string?)n.Element("accidental");
                    if (alter == current)
                    {
                        Assert.Null(shown);
                    }
                    else
                    {
                        Assert.Equal(alter switch { -1 => "flat", 0 => "natural", 1 => "sharp", 2 => "double-sharp", _ => "?" }, shown);
                        inForce[(step, octave)] = alter;
                    }

                    var fingering = n.Descendants("fingering").Single();
                    Assert.Equal(staff == "1" ? "above" : "below", (string)fingering.Attribute("placement")!);
                }
            }
        }
    }

    [Fact]
    public void ASharpMinorSevenAndAFlatMinorSevenShowTheirAccidentals()
    {
        var gs = XDocument.Parse(Scales.MusicXml(Key("gs-minor"), 1));
        Assert.Contains(gs.Descendants("note"), n => (string?)n.Element("accidental") == "double-sharp" && (string)n.Element("pitch")!.Element("step")! == "F");
        var eb = XDocument.Parse(Scales.MusicXml(Key("eb-minor"), 1));
        Assert.Contains(eb.Descendants("note"), n => (string?)n.Element("accidental") == "natural" && (string)n.Element("pitch")!.Element("step")! == "D");
    }

    [Fact]
    public void IdsAndTitlesNameTheKeyAndOctaves()
    {
        foreach (var k in Scales.All)
        {
            foreach (var o in new[] { 1, 2 })
            {
                Assert.Equal((k, o), Scales.ParseId(Scales.Id(k, o)));
            }
        }

        Assert.Equal("scale:fs-minor:2", Scales.Id(Key("fs-minor"), 2));
        Assert.Equal("D major scale", Scales.Title(Key("d-major"), 1));
        Assert.Equal("F♯ minor scale (harmonic) · 2 octaves", Scales.Title(Key("fs-minor"), 2));
        Assert.Null(Scales.ParseId("scale:fs-minor:3"));
        Assert.Null(Scales.ParseId("scale:h-major:1"));
        Assert.Null(Scales.ParseId("imported:scale.musicxml"));
        Assert.False(Scales.IsScale("bundled:minuet"));
    }

    [Theory]
    [InlineData(new double[0], null)]
    [InlineData(new[] { 40.0 }, null)]
    [InlineData(new[] { 0.0, 1.0 }, 1)]
    [InlineData(new[] { 0.0, 3.0 }, 2)]
    [InlineData(new[] { -10.0, 10.0, -10.0, 10.0 }, 10)]
    [InlineData(new[] { 0.0, 0.0, 0.0 }, 0)]
    [InlineData(new[] { 1.0, 2.0, 3.0, 4.0 }, 1)]
    public void EvennessIsThePopulationDeviationRoundedHalfUp(double[] offsets, int? expected) =>
        Assert.Equal(expected, Evenness.OfOffsets(offsets));

    [Fact]
    public void EvennessPoolsTheFinishedPassesAndLeavesMissesAndStoppedPassesOut()
    {
        TempoReport Pass(bool finished, params TempoGradeRecord[] grades) =>
            new(grades.Length, grades.Length, grades.Length, 1, 0, 1000, finished, grades, new TempoTiming(0, 0, 0, 0, 0, 0), [], [], []);
        static TempoGradeRecord G(int i, TempoGrade grade, double? offset) => new(i, 1, 1 + (i * 0.5), grade, offset);
        var a = Pass(true, G(0, TempoGrade.OnTime, -20), G(1, TempoGrade.Missed, null));
        var b = Pass(true, G(0, TempoGrade.Late, 20));
        var stopped = Pass(false, G(0, TempoGrade.Early, -200), G(1, TempoGrade.Late, 300));
        Assert.Equal(20, Evenness.Ms([a, b, stopped]));
        Assert.Null(Evenness.Ms([a, stopped]));
    }

    private static HistoryEntry Entry(string scoreId, int minute, string hands = "Both", Section? section = null, LadderRecord? ladder = null, int? tempo = null) =>
        new("e" + minute, scoreId, "S", PracticeMode.Tempo, hands, section, null, ladder?.Target ?? tempo ?? 100, 1, 1, false, 1, 0,
            new TimingCounts(1, 0, 0, 0), 1000, T0.AddMinutes(minute), Ladder: ladder);

    private static LadderRecord Ladder(bool complete, int target = 100, int? reached = null) =>
        new(target, [new LadderStep(5, target, 1, 1)], complete ? target : reached, complete, 5);

    [Fact]
    public void AKeyHasARingOncePractisedAndADotOnlyForAWholeBothHandsLadderAtTheTargetOrAbove()
    {
        var d = Key("d-major");
        var id = Scales.Id(d, 1);
        ScaleMark Mark(params HistoryEntry[] h) => ScaleProgress.Marks(h, 1)[d];
        Assert.Equal(ScaleMark.None, Mark());
        Assert.Equal(ScaleMark.Practised, Mark(Entry(id, 1, tempo: 80)));
        Assert.Equal(ScaleMark.Practised, Mark(Entry(id, 1, ladder: Ladder(false))));
        Assert.Equal(ScaleMark.Practised, Mark(Entry(id, 1, section: new Section(1, 1), ladder: Ladder(true))));
        Assert.Equal(ScaleMark.Practised, Mark(Entry(id, 1, hands: "Right", ladder: Ladder(true))));
        Assert.Equal(ScaleMark.Practised, Mark(Entry(id, 1, ladder: Ladder(true, target: 90))));
        Assert.Equal(ScaleMark.Completed, Mark(Entry(id, 1, ladder: Ladder(false)), Entry(id, 2, ladder: Ladder(true, target: 110))));
        Assert.Equal(ScaleMark.None, ScaleProgress.Marks([Entry(id, 1, ladder: Ladder(true))], 2)[d]);
        Assert.Equal(ScaleMark.None, ScaleProgress.Marks([Entry(id, 1, ladder: Ladder(true))], 1)[Key("d-minor")]);
    }

    [Fact]
    public void HomeShowsTheScalePractisedLast()
    {
        Assert.Null(ScaleProgress.LastLine([Entry("bundled:minuet", 1)]));
        Assert.Equal("D major · reached 68 %", ScaleProgress.LastLine(
        [
            Entry(Scales.Id(Key("c-major"), 1), 1),
            Entry(Scales.Id(Key("d-major"), 1), 2, ladder: Ladder(false, reached: 68)),
            Entry("bundled:minuet", 3),
        ]));
        Assert.Equal("F♯ minor · 2 octaves · first step not reached yet", ScaleProgress.LastLine([Entry(Scales.Id(Key("fs-minor"), 2), 1, ladder: Ladder(false))]));
        Assert.Equal("A♭ major · 80 %", ScaleProgress.LastLine([Entry(Scales.Id(Key("ab-major"), 1), 1, tempo: 80)]));
    }

    [Fact]
    public void HistoryKeepsAScaleSessionsEvenness()
    {
        var e = Entry(Scales.Id(Key("d-major"), 1), 1) with { EvennessMs = 18 };
        Assert.Equal(18, Assert.Single(PracticeHistory.Decode(PracticeHistory.Encode([e]))).EvennessMs);
        Assert.DoesNotContain("evenness", PracticeHistory.Encode([e with { EvennessMs = null }]), StringComparison.OrdinalIgnoreCase);
        Assert.False(PracticeHistory.IsValid(e with { EvennessMs = -1 }));
        Assert.False(PracticeHistory.IsValid(e with { Rhythm = true }));
    }

    [Theory]
    [InlineData("d-major", 1)]
    [InlineData("gs-minor", 2)]
    public void RealVerovioEngravesTheScaleOnAGrandStaffWithItsFingers(string slug, int octaves)
    {
        if (!VerovioTests.Init.Value)
        {
            return;
        }

        using var tk = new VerovioToolkit(Path.Combine(VerovioTests.Dir!, "data"));
        var pages = ScoreDocument.Render(tk, Scales.MusicXml(Key(slug), octaves), 1000);
        var svg = string.Concat(pages.Select(p => p.Svg));
        Assert.Equal(2 * ((14 * octaves) + 1), pages.Sum(p => p.Heads!.Count));
        Assert.Contains("class=\"fing", svg, StringComparison.Ordinal);
    }
}
