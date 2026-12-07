using System.Runtime.CompilerServices;
using System.Text.Json;
using System.Xml;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using PianoCoach.Score;

namespace PianoCoach.App;

/// <summary>
/// Finger numbers on the practice score (docs/fingering.md): the user's own, then the score's, then a suggestion (lighter).
/// Settings › Display and the practice ⋯ menu choose Off, Key notes (the default: suggestions only where the hand starts,
/// comes back after a rest or moves) or All; clicking a note sets its finger.
/// Guidance only: which finger played a note cannot be told over MIDI, so it is never graded.
/// </summary>
public sealed partial class MainWindow
{
    private static readonly string[] FingeringNames = ["off", "key", "all"];
    private readonly ConditionalWeakTable<ScoreDocument, string> _plainXmlOf = [];
    private FingeringDisplay _fingering = FingeringDisplay.KeyNotes;
    private bool _syncingFingering;
    private FingerMarks? _fingerMarks;
    private string? _fingerPiece;
    private string? _plainXml;

    /// <summary>The MusicXML the practice score is drawn from: the score with its fingering (or none) and note ids.</summary>
    private string? _scoreXml;

    private static string FingerFile => Path.Combine(HistoryDir, "fingering.json");

    private FingerMarks Marks
    {
        get
        {
            if (_fingerMarks is null)
            {
                try
                {
                    _fingerMarks = FingerMarks.Load(FingerFile);
                }
                catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
                {
                    _fingerMarks = FingerMarks.Empty();
                    Show(InfoBarSeverity.Warning, "Your fingering could not be read",
                        $"Suggested and printed fingering is shown ({ex.Message}). Setting a finger saves your fingering again.");
                }
            }

            return _fingerMarks;
        }
    }

    private RadioMenuFlyoutItem[] FingeringItems => [FingeringOffItem, FingeringKeyItem, FingeringAllItem];

    private void InitFingering()
    {
        _fingering = LoadFingering(DisplayFile);
        FingeringBox.ItemsSource = new[] { "关 · Off", "关键音 · Key notes", "全部 · All" };
        ShowFingeringChoice();
        FingeringBox.SelectionChanged += (_, _) => SetFingering((FingeringDisplay)Math.Max(0, FingeringBox.SelectedIndex));
        foreach (var (item, i) in FingeringItems.Select((item, i) => (item, i)))
        {
            item.RegisterPropertyChangedCallback(ToggleMenuFlyoutItem.IsCheckedProperty, (_, _) =>
            {
                if (item.IsChecked)
                {
                    SetFingering((FingeringDisplay)i);
                }
            });
        }

        Score.PickNotes = true;
        Score.NoteClicked += OnFingerNoteClicked;
    }

    private void ShowFingeringChoice()
    {
        _syncingFingering = true;
        FingeringBox.SelectedIndex = (int)_fingering;
        foreach (var (item, i) in FingeringItems.Select((item, i) => (item, i)))
        {
            item.IsChecked = i == (int)_fingering;
        }

        _syncingFingering = false;
    }

    /// <summary>
    /// Which fingering is shown: display.json's "off", "key" or "all"; Key notes when none is saved. A saved true (shown,
    /// before there was a choice) is Key notes, false is Off. Problems with the file are reported for the theme.
    /// </summary>
    internal static FingeringDisplay LoadFingering(string file)
    {
        try
        {
            using var doc = JsonDocument.Parse(File.ReadAllText(file));
            if (doc.RootElement.ValueKind != JsonValueKind.Object || !doc.RootElement.TryGetProperty("fingering", out var f))
            {
                return FingeringDisplay.KeyNotes;
            }

            return f.ValueKind switch
            {
                JsonValueKind.False => FingeringDisplay.Off,
                JsonValueKind.String when Array.IndexOf(FingeringNames, f.GetString()) is >= 0 and var i => (FingeringDisplay)i,
                _ => FingeringDisplay.KeyNotes,
            };
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            return FingeringDisplay.KeyNotes;
        }
    }

    /// <summary>The score as it is drawn: with fingering (or none) and note ids; as it is if it cannot be read. Safe off the UI thread.</summary>
    private static string WithFingering(string musicXml, IReadOnlyDictionary<int, FingerMark> marks, FingeringDisplay display)
    {
        try
        {
            return Fingering.Decorate(musicXml, marks, display);
        }
        catch (Exception ex) when (ex is XmlException or FormatException)
        {
            return musicXml;
        }
    }

    /// <summary>Loads a practice score drawn with its fingering; <see cref="CommitScore"/> keeps the plain score for changes.</summary>
    private async Task<ScoreDocument> LoadWithFingeringAsync(ScoreLoader loader, ScoreEntry entry, string musicXml)
    {
        var marks = Marks.Of(entry.Piece.Id); // read here: a warning about the file is shown on the UI thread
        var display = _fingering;
        var shown = await Task.Run(() => WithFingering(musicXml, marks, display));
        var doc = await loader.LoadAsync(shown, Score.WantedPageWidth);
        _plainXmlOf.AddOrUpdate(doc, musicXml);
        return doc;
    }

    /// <summary>Called by <see cref="CommitScore"/>: the new score's fingering can now be changed.</summary>
    private void UseFingeringOf(ScoreDocument score)
    {
        _scoreXml = score.MusicXml;
        _plainXml = _plainXmlOf.TryGetValue(score, out var plain) ? plain : score.MusicXml; // quick fix draws its own plain score
        _fingerPiece = (_selection.CurrentKey as ScoreEntry)?.Piece.Id;
    }

    private void SetFingering(FingeringDisplay display)
    {
        if (_syncingFingering)
        {
            return;
        }

        var changed = display != _fingering;
        _fingering = display;
        ShowFingeringChoice();
        if (!changed)
        {
            return;
        }

        SaveDisplay();
        _ = RedrawFingeringAsync();
    }

    // Draws the practice score (and its preview) again with the current fingering; the practice and place stay.
    private async Task RedrawFingeringAsync()
    {
        if (_loader is not { } loader || _score is not { } score || _plainXml is not { } plain || _fingerPiece is not { } piece)
        {
            return;
        }

        var marks = Marks.Of(piece);
        var display = _fingering;
        var xml = await Task.Run(() => WithFingering(plain, marks, display));
        if (!ReferenceEquals(score, _score) || _quickFix is not null)
        {
            return; // another score, or quick fix draws its own; the next load uses the new fingering
        }

        _scoreXml = xml;
        Score.Rerender(width => loader.RenderAsync(xml, width, score.Timeline.MeasureIds));
        _previewOf = null;
        RefreshPreview();
    }

    private void OnFingerNoteClicked(object? sender, string id)
    {
        if (_quickFix is not null || _fingering == FingeringDisplay.Off || _screen != Screen.Practice || _scoreXml is not { } xml
            || _fingerPiece is not { } piece || Fingering.NoteOf(xml, id) is not { } note)
        {
            return;
        }

        var marked = Marks.Of(piece).TryGetValue(note.Index, out var mark) && mark.Pitch == note.Pitch;
        var menu = new MenuFlyout();
        menu.Items.Add(new MenuFlyoutItem { Text = $"Finger for {note.Pitch}", IsEnabled = false });
        for (var f = 1; f <= 5; f++)
        {
            var finger = f;
            var item = new ToggleMenuFlyoutItem { Text = $"{finger}", IsChecked = note.Shown == finger };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(item, $"Finger{finger}");
            item.Click += (_, _) => SetFinger(piece, note.Index, note.Pitch, finger);
            menu.Items.Add(item);
        }

        menu.Items.Add(new MenuFlyoutSeparator());
        var none = new MenuFlyoutItem { Text = "No finger", IsEnabled = note.Shown is not null };
        none.Click += (_, _) => SetFinger(piece, note.Index, note.Pitch, 0);
        menu.Items.Add(none);
        var reset = new MenuFlyoutItem { Text = "Use the score's or suggested finger", IsEnabled = marked };
        reset.Click += (_, _) => SetFinger(piece, note.Index, note.Pitch, null);
        menu.Items.Add(reset);
        menu.ShowAt(Score, new FlyoutShowOptions { Position = Score.PickedAt });
    }

    private void SetFinger(string piece, int index, string pitch, int? finger)
    {
        Marks.Set(piece, index, pitch, finger);
        try
        {
            Marks.Save(FingerFile);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            Show(InfoBarSeverity.Warning, "Fingering not saved", $"It is shown now but could not be remembered: {ex.Message}");
        }

        _ = RedrawFingeringAsync();
    }

    /// <summary>Forgets the fingering set on a deleted piece.</summary>
    private void ForgetFingering(string piece)
    {
        if (Marks.Of(piece).Count == 0)
        {
            return;
        }

        foreach (var index in Marks.Of(piece).Keys)
        {
            Marks.Set(piece, index, "", null);
        }

        try
        {
            Marks.Save(FingerFile);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
        }
    }
}
