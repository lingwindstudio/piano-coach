using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>The drill prompt's MusicXML (docs/ux.md "Note reading drill") engraved by the real Verovio.</summary>
public class DrillScoreTests
{
    [Theory]
    [InlineData("treble:C4")]
    [InlineData("bass:F#2")]
    [InlineData("treble:C4 E4 G4")]
    public void RealVerovioEngravesThePromptOnOneStaffWithItsNotesNamed(string id)
    {
        if (!VerovioTests.Init.Value)
        {
            return;
        }

        var prompt = DrillLevels.UpTo(DrillLevels.Max).Single(p => p.Id == id);
        using var tk = new VerovioToolkit(Path.Combine(VerovioTests.Dir!, "data"));
        var pages = ScoreDocument.Render(tk, DrillScore.MusicXml(prompt), 1000);
        var page = Assert.Single(pages);
        Assert.Single(page.Systems!);
        Assert.Equal(Enumerable.Range(0, prompt.Notes.Count).Select(DrillScore.NoteId), page.Heads!.Select(h => h.Id).Order(StringComparer.Ordinal));
        Assert.DoesNotContain("meterSig", page.Svg, StringComparison.Ordinal);
        if (Environment.GetEnvironmentVariable("DRILL_SVG_OUT") is { } dir)
        {
            File.WriteAllText(Path.Combine(dir, id.Replace(':', '-').Replace(' ', '_').Replace('#', 's') + ".svg"), page.Svg);
        }
    }
}
