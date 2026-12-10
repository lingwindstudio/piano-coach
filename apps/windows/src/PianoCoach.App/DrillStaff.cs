using System.Numerics;
using System.Runtime.InteropServices;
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
    private TaskCompletionSource<DrillShown>? _drawn;
    private string _name = "";
    private Func<int, string> _noteId = DrillScore.NoteId;

    public DrillStaff()
    {
        Content = _canvas;
        _canvas.Draw += OnDraw;
        _canvas.CreateResources += (_, _) => _document = null;
        AutomationProperties.SetName(this, "Note to play: none");
    }

    /// <summary>
    /// Raised with the reason when the prompt already drawn cannot be drawn again (its SVG reloaded after the graphics
    /// device was reset); a prompt being shown reports its failure from <see cref="ShowAsync"/> instead.
    /// </summary>
    public event EventHandler<string>? RenderFailed;

    /// <summary>Why the last <see cref="ShowAsync"/> that returned <see cref="DrillShown.Failed"/> failed.</summary>
    public string Failure { get; private set; } = "";

    /// <summary>
    /// Shows <paramref name="prompt"/> (nothing if null), laid out by <paramref name="render"/>. The prompt before it goes at
    /// once; the task ends when this one is on screen (its first draw), when it cannot be engraved or drawn, or when a
    /// later call replaced it. The automation name says the prompt only once it is drawn.
    /// </summary>
    public Task<DrillShown> ShowAsync(DrillPrompt? prompt, Func<string, int, Task<IReadOnlyList<SvgForDirect2D.Page>>> render) =>
        prompt is null ? ShowAsync(null, 0, DrillScore.NoteId, "", render)
            : ShowAsync(DrillScore.MusicXml(prompt), prompt.Notes.Count, DrillScore.NoteId,
                $"Note to play: {(prompt.Clef == Clef.Treble ? "treble" : "bass")} {prompt.Label}", render);

    /// <summary>
    /// Shows the one-measure score <paramref name="xml"/> (nothing if null) whose <paramref name="notes"/> notes have the ids
    /// <paramref name="noteId"/>, named <paramref name="name"/> once drawn; otherwise as <see cref="ShowAsync(DrillPrompt?, Func{string, int, Task{IReadOnlyList{SvgForDirect2D.Page}}})"/>.
    /// </summary>
    public async Task<DrillShown> ShowAsync(string? xml, int notes, Func<int, string> noteId, string name,
        Func<string, int, Task<IReadOnlyList<SvgForDirect2D.Page>>> render)
    {
        var generation = ++_generation;
        _drawn?.TrySetResult(DrillShown.Replaced);
        _drawn = null;
        _tint = null;
        SetPage(null, 0);
        AutomationProperties.SetName(this, "Note to play: none");
        if (xml is null)
        {
            return DrillShown.Drawn;
        }

        IReadOnlyList<SvgForDirect2D.Page> pages;
        try
        {
            pages = await render(xml, PageWidth);
        }
        catch (Exception ex) when (ex is FormatException or InvalidOperationException or ObjectDisposedException)
        {
            return generation == _generation ? Fail(ex.Message) : DrillShown.Replaced;
        }

        if (generation != _generation)
        {
            return DrillShown.Replaced;
        }

        if (pages is not [{ Width: > 0, Height: > 0 } page, ..])
        {
            return Fail("Verovio engraved no page for this note.");
        }

        var drawn = new TaskCompletionSource<DrillShown>(TaskCreationOptions.RunContinuationsAsynchronously);
        _drawn = drawn;
        _name = name;
        _noteId = noteId;
        SetPage(page, notes);
        return await drawn.Task;
    }

    private DrillShown Fail(string reason)
    {
        SetPage(null, 0);
        Failure = reason;
        return DrillShown.Failed;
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
                element = doc.FindElementById(_noteId(i));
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

        try
        {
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
        catch (Exception ex) when (ex is ArgumentException or FormatException or COMException && !sender.Device.IsDeviceLost(ex.HResult))
        {
            // A lost device is left to the canvas, which recreates it and draws again.
            _page = null;
            _document = null;
            if (_drawn is { } pending)
            {
                _drawn = null;
                Failure = ex.Message;
                pending.TrySetResult(DrillShown.Failed);
            }
            else
            {
                RenderFailed?.Invoke(this, ex.Message);
            }

            return;
        }

        if (_drawn is { } shown)
        {
            _drawn = null;
            AutomationProperties.SetName(this, _name);
            shown.TrySetResult(DrillShown.Drawn);
        }
    }
    protected override AutomationPeer OnCreateAutomationPeer() => new FrameworkElementAutomationPeer(this);
}

/// <summary>How <see cref="DrillStaff.ShowAsync"/> ended.</summary>
public enum DrillShown
{
    /// <summary>The prompt is on screen (or, for none, the staff is empty).</summary>
    Drawn,

    /// <summary>It could not be engraved or drawn; <see cref="DrillStaff.Failure"/> says why.</summary>
    Failed,

    /// <summary>A later prompt (or none) replaced it before it was drawn.</summary>
    Replaced,
}
