using System.Text.Json.Nodes;

namespace PianoCoach.Score;

/// <summary>A loaded score: its R1 timeline, its drawn pages, and the link from a note id to its page.</summary>
public sealed class ScoreDocument
{
    private readonly Dictionary<string, int> _pageOfNote;

    private ScoreDocument(string musicXml, ScoreTimeline timeline, IReadOnlyList<SvgForDirect2D.Page> pages, Dictionary<string, int> pageOfNote)
    {
        MusicXml = musicXml;
        Timeline = timeline;
        Pages = pages;
        _pageOfNote = pageOfNote;
    }

    /// <summary>The MusicXML it was loaded from, kept to lay it out again at another width or zoom.</summary>
    public string MusicXml { get; }

    public ScoreTimeline Timeline { get; }

    /// <summary>Pages normalized for Direct2D, in order.</summary>
    public IReadOnlyList<SvgForDirect2D.Page> Pages { get; }

    /// <summary>0-based page that draws <paramref name="noteId"/>, or -1.</summary>
    public int PageOf(string noteId) => _pageOfNote.GetValueOrDefault(noteId, -1);

    /// <summary>Verovio's scale: a page <c>pageWidth</c> units wide is drawn <c>pageWidth * Scale / 100</c> SVG pixels wide.</summary>
    public const int Scale = 40;

    /// <summary>The Verovio page width (in its units) whose page is <paramref name="pixels"/> SVG pixels wide.</summary>
    public static int PageWidthFor(double pixels) => (int)Math.Clamp(Math.Round(pixels * 100 / Scale), 500, 60000);

    /// <param name="pageWidth">Verovio page width in its units (default page is 2100).</param>
    public static ScoreDocument Load(VerovioToolkit toolkit, string musicXml, int pageWidth = 2100, int scale = Scale)
    {
        SetLayout(toolkit, pageWidth, scale);
        var timeline = toolkit.LoadTimeline(musicXml);
        var pages = RenderPages(toolkit, musicXml);
        var map = new Dictionary<string, int>();
        foreach (var id in timeline.PlaybackNotes().SelectMany(n => n.NoteIds).Distinct())
        {
            map[id] = toolkit.GetPageWithElement(id) - 1;
        }

        return new ScoreDocument(musicXml, timeline, pages, map);
    }

    /// <summary>
    /// Lays <paramref name="musicXml"/> out again <paramref name="pageWidth"/> units wide: the systems reflow, note ids
    /// stay those of <see cref="Load"/> (they are the MusicXML's), so the timeline's note ids still find their notes.
    /// Verovio's generated ids (measures) are seeded per thread, so another load may name the measures afresh: given the
    /// timeline's <paramref name="measureIds"/>, the drawn measures (one box per measure, in document order) take them back.
    /// </summary>
    public static IReadOnlyList<SvgForDirect2D.Page> Render(VerovioToolkit toolkit, string musicXml, int pageWidth, int scale = Scale, IReadOnlyList<string>? measureIds = null)
    {
        SetLayout(toolkit, pageWidth, scale);
        toolkit.LoadData(VerovioToolkit.StaffCountsUpFront(musicXml));
        var pages = RenderPages(toolkit, musicXml);
        return measureIds is null ? pages : WithMeasureIds(pages, measureIds);
    }

    /// <summary>The pages with their measure boxes named <paramref name="measureIds"/> in order; as they are if the counts differ.</summary>
    public static IReadOnlyList<SvgForDirect2D.Page> WithMeasureIds(IReadOnlyList<SvgForDirect2D.Page> pages, IReadOnlyList<string> measureIds)
    {
        if (pages.Sum(p => p.Measures?.Count ?? 0) != measureIds.Count)
        {
            return pages;
        }

        var next = 0;
        return [.. pages.Select(p => p.Measures is not { } boxes ? p : p with { Measures = [.. boxes.Select(b => b with { Id = measureIds[next++] })] })];
    }

    private static List<SvgForDirect2D.Page> RenderPages(VerovioToolkit toolkit, string musicXml)
    {
        var fingers = musicXml.Contains("<fingering", StringComparison.Ordinal)
            ? FingerGlyphs.Load(toolkit.ResourcePath)?.WithColors(FingerColors(musicXml))
            : null;
        return [.. Enumerable.Range(1, toolkit.PageCount).Select(p => SvgForDirect2D.Normalize(toolkit.RenderToSvg(p), fingers))];
    }

    // The colour of each note's fingering that has one (see Fingering.Decorate), by note id.
    private static Dictionary<string, string> FingerColors(string musicXml)
    {
        var colors = new Dictionary<string, string>(StringComparer.Ordinal);
        foreach (var f in Fingering.Parse(musicXml).Descendants("fingering"))
        {
            if ((string?)f.Attribute("color") is { } color && f.Ancestors("note").FirstOrDefault()?.Attribute("id")?.Value is { } id)
            {
                colors[id] = color;
            }
        }

        return colors;
    }

    private static void SetLayout(VerovioToolkit toolkit, int pageWidth, int scale) =>
        toolkit.SetOptions(new JsonObject
        {
            ["xmlIdSeed"] = 1,
            ["pageWidth"] = pageWidth,
            ["scale"] = scale,
            ["adjustPageHeight"] = true,
            ["minLastJustification"] = 0,
            ["footer"] = "none",
            ["header"] = "none",
            ["svgAdditionalAttribute"] = new JsonArray("fing@startid"),
        });
}
