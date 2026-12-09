using Microsoft.Graphics.Canvas.UI.Xaml;
using Microsoft.UI;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.Foundation;
using Windows.UI;

namespace PianoCoach.App;

/// <summary>On-screen keyboard (input fallback). Shows key colors; reports presses. Does not judge anything.</summary>
public sealed partial class KeyboardView : UserControl
{
    public const int Lowest = 21;   // A0, lowest key of an 88-key piano
    public const int Highest = 108; // C8

    private static readonly bool[] BlackPc = [false, true, false, true, false, false, true, false, true, false, true, false];
    private readonly CanvasControl _canvas = new();
    private readonly Dictionary<int, Color> _colors = [];
    private readonly HashSet<int> _down = [];
    private readonly Dictionary<int, char> _labels = [];
    private int? _pointerPitch;

    public KeyboardView()
    {
        Content = _canvas;
        _canvas.Draw += OnDraw;
        _canvas.PointerPressed += OnPressed;
        _canvas.PointerReleased += OnReleased;
        _canvas.PointerCanceled += OnReleased;
        _canvas.PointerExited += OnReleased;
        Unloaded += (_, _) => _canvas.RemoveFromVisualTree();
        IsTabStop = true;
    }

    /// <summary>Letters of the computer keys that play these pitches (W17), drawn on the keys; empty to remove them.</summary>
    public void SetLabels(IReadOnlyDictionary<int, char> labels)
    {
        _labels.Clear();
        foreach (var (p, c) in labels)
        {
            _labels[p] = c;
        }

        _canvas.Invalidate();
    }

    /// <summary>Whether each C is named with its octave ("C4"); finding keys never names the keys.</summary>
    public bool ShowOctaveNames
    {
        get => _octaveNames;
        set
        {
            if (_octaveNames != value)
            {
                _octaveNames = value;
                _canvas.Invalidate();
            }
        }
    }

    private bool _octaveNames = true;

    /// <summary>A key was pressed on screen: a played note with velocity 64.</summary>
    public event Action<int>? NotePressed;

    /// <summary>The key pressed on screen was let go (or the pointer left it).</summary>
    public event Action<int>? NoteReleased;

    public void SetColors(IReadOnlyDictionary<int, Color> colors)
    {
        _colors.Clear();
        foreach (var (p, c) in colors)
        {
            _colors[p] = c;
        }

        _canvas.Invalidate();
    }

    /// <summary>Shows a key as held (MIDI input or pointer).</summary>
    public void SetDown(int pitch, bool down)
    {
        if (down ? _down.Add(pitch) : _down.Remove(pitch))
        {
            _canvas.Invalidate();
        }
    }

    private static bool IsBlack(int pitch) => BlackPc[pitch % 12];

    private static int WhiteIndex(int pitch)
    {
        var n = 0;
        for (var p = Lowest; p < pitch; p++)
        {
            if (!IsBlack(p))
            {
                n++;
            }
        }

        return n;
    }

    private static readonly int WhiteCount = WhiteIndex(Highest + 1);

    private Rect KeyRect(int pitch)
    {
        var w = _canvas.ActualWidth / WhiteCount;
        var h = _canvas.ActualHeight;
        if (!IsBlack(pitch))
        {
            return new Rect(WhiteIndex(pitch) * w, 0, w, h);
        }

        var bw = w * 0.6;
        return new Rect(WhiteIndex(pitch + 1) * w - bw / 2, 0, bw, h * 0.62);
    }

    private int? HitTest(Point p)
    {
        for (var pitch = Lowest; pitch <= Highest; pitch++)
        {
            if (IsBlack(pitch) && KeyRect(pitch).Contains(p))
            {
                return pitch;
            }
        }

        for (var pitch = Lowest; pitch <= Highest; pitch++)
        {
            if (!IsBlack(pitch) && KeyRect(pitch).Contains(p))
            {
                return pitch;
            }
        }

        return null;
    }

    private void OnPressed(object sender, PointerRoutedEventArgs e)
    {
        if (HitTest(e.GetCurrentPoint(_canvas).Position) is not { } pitch)
        {
            return;
        }

        _pointerPitch = pitch;
        SetDown(pitch, true);
        NotePressed?.Invoke(pitch);
    }

    private void OnReleased(object sender, PointerRoutedEventArgs e)
    {
        if (_pointerPitch is not { } pitch)
        {
            return;
        }

        _pointerPitch = null;
        SetDown(pitch, false);
        NoteReleased?.Invoke(pitch);
    }

    private void OnDraw(CanvasControl sender, CanvasDrawEventArgs args)
    {
        var ds = args.DrawingSession;
        foreach (var black in new[] { false, true })
        {
            for (var pitch = Lowest; pitch <= Highest; pitch++)
            {
                if (IsBlack(pitch) != black)
                {
                    continue;
                }

                var r = KeyRect(pitch);
                var fill = _colors.TryGetValue(pitch, out var c) ? c : black ? Colors.Black : Colors.White;
                if (_down.Contains(pitch))
                {
                    fill = Mix(fill, Colors.Gray);
                }

                ds.FillRectangle(r, fill);
                ds.DrawRectangle(r, Colors.DimGray);
                if (_labels.TryGetValue(pitch, out var letter))
                {
                    var format = new Microsoft.Graphics.Canvas.Text.CanvasTextFormat
                    {
                        FontSize = 14,
                        FontWeight = Microsoft.UI.Text.FontWeights.Bold,
                        HorizontalAlignment = Microsoft.Graphics.Canvas.Text.CanvasHorizontalAlignment.Center,
                    };
                    var y = black ? r.Bottom - 22 : r.Bottom - 42;
                    ds.DrawText(letter.ToString(), new Rect(r.X, y, r.Width, 20), black ? Colors.White : Colors.RoyalBlue, format);
                }

                if (_octaveNames && !black && pitch % 12 == 0)
                {
                    ds.DrawText($"C{pitch / 12 - 1}", (float)r.X + 3, (float)(r.Bottom - 20), Colors.DimGray,
                        new Microsoft.Graphics.Canvas.Text.CanvasTextFormat { FontSize = 11 });
                }
            }
        }
    }

    private static Color Mix(Color a, Color b) =>
        Color.FromArgb(255, (byte)((a.R + b.R) / 2), (byte)((a.G + b.G) / 2), (byte)((a.B + b.B) / 2));
}
