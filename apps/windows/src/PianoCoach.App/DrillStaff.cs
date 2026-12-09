using System.Numerics;
using Microsoft.Graphics.Canvas.Svg;
using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Practice;
using PianoCoach.Score;
using Windows.Foundation;
using Windows.UI;

namespace PianoCoach.App;

/// <summary>
/// The note reading drill's staff (docs/ux.md "Note reading drill"): one prompt engraved by Verovio, cropped to its
/// staff and drawn large and centred on white paper; its notes can be tinted.
/// </summary>
public sealed partial class DrillStaff : UserControl
{
    // A small Verovio page keeps the one measure short, so the glyphs are large when it is scaled to fit.
    private const int PageWidth = 500;
    private const double MaxScale = 2.6;

    private readonly CanvasControl _canvas = new() { ClearColor = Colors.White };
    private SvgForDirect2D.Page? _page;
    private CanvasSvgDocument? _document;
    private Rect _crop;
    private int _notes;
    private Color? _tint;
    private int _generation;

    public DrillStaff()
    {
        Content = _canvas;
        _canvas.Draw += OnDraw;
        _canvas.CreateResources += (_, _) => _document = null;
        AutomationProperties.SetName(this, "Note to play: none");
    }

    /// <summary>Raised with the reason when a prompt cannot be engraved.</summary>
    public event EventHandler<string>? RenderFailed;

    /// <summary>Shows <paramref name="prompt"/> (nothing if null), laid out by <paramref name="render"/>.</summary>
    public async Task ShowAsync(DrillPrompt? prompt, Func<string, int, Task<IReadOnlyList<SvgForDirect2D.Page>>> render)
    {
        var generation = ++_generation;
        _tint = null;
        if (prompt is null)
        {
            SetPage(null, 0);
            AutomationProperties.SetName(this, "Note to play: none");
            return;
        }

        AutomationProperties.SetName(this, $"Note to play: {(prompt.Clef == Clef.Treble ? "treble" : "bass")} {prompt.Label}");
        try
        {
            var pages = await render(DrillScore.MusicXml(prompt), PageWidth);
            if (generation == _generation)
            {
                SetPage(pages.Count > 0 ? pages[0] : null, prompt.Notes.Count);
            }
        }
        catch (Exception ex) when (ex is FormatException or InvalidOperationException or ObjectDisposedException)
        {
            if (generation == _generation)
            {
                SetPage(null, 0);
                RenderFailed?.Invoke(this, ex.Message);
            }
        }
    }

    /// <summary>Colours the prompt's notes, or back to black.</summary>
    public void SetTint(Color? color)
    {
        _tint = color;
        if (_document is not null)
        {
            ApplyTint(_document);
        }

        _canvas.Invalidate();
    }

    private void SetPage(SvgForDirect2D.Page? page, int notes)
    {
        _page = page;
        _notes = notes;
        _document = null;
        if (page is { Width: > 0, Height: > 0 })
        {
            var system = page.Systems?.OrderBy(s => s.Top).FirstOrDefault();
            var top = system?.Top ?? 0;
            var bottom = system?.Bottom ?? 1;
            var right = page.Measures is { Count: > 0 } m ? Math.Min(1, m.Max(b => b.Right) + 0.02) : 1;
            _crop = new Rect(0, top * page.Height, right * page.Width, Math.Max(1, (bottom - top) * page.Height));
        }

        _canvas.Invalidate();
    }

    private void ApplyTint(CanvasSvgDocument doc)
    {
        for (var i = 0; i < _notes; i++)
        {
            CanvasSvgNamedElement? element;
            try
            {
                element = doc.FindElementById(DrillScore.NoteId(i));
            }
            catch (ArgumentException)
            {
                continue;
            }

            if (element is null)
            {
                continue;
            }

            if (_tint is { } c)
            {
                element.SetColorAttribute("fill", c);
                element.SetColorAttribute("stroke", c);
            }
            else
            {
                element.RemoveAttribute("fill");
                element.RemoveAttribute("stroke");
            }
        }
    }

    private void OnDraw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        if (_page is not { Width: > 0 } page || sender.ActualWidth <= 1 || sender.ActualHeight <= 1)
        {
            return;
        }

        if (_document is null)
        {
            _document = CanvasSvgDocument.LoadFromXml(sender, page.Svg);
            ApplyTint(_document);
        }

        var scale = (float)Math.Min(MaxScale, Math.Min(sender.ActualWidth / _crop.Width, sender.ActualHeight / _crop.Height));
        var x = (float)((sender.ActualWidth - _crop.Width * scale) / 2 - _crop.X * scale);
        var y = (float)((sender.ActualHeight - _crop.Height * scale) / 2 - _crop.Y * scale);
        var ds = args.DrawingSession;
        ds.Transform = Matrix3x2.CreateScale(scale) * Matrix3x2.CreateTranslation(x, y);
        ds.DrawSvg(_document, new Size(page.Width, page.Height));
        ds.Transform = Matrix3x2.Identity;
    }

    protected override AutomationPeer OnCreateAutomationPeer() => new FrameworkElementAutomationPeer(this);
}
