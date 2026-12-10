using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// Scales (docs/ux.md "Scales", P11): the Home card, the Scales screen with its octaves choice and grid of the 24 keys,
/// and each scale as a generated score practised like a piece. Scales are kept out of the Library, Continue and the
/// recent pieces; their tempo-mode sessions add evenness to the report and history.
/// </summary>
public sealed partial class MainWindow
{
    private const string ScaleSource = "scale";
    private const string ScalesHomeDefault = "Major and harmonic minor scales in every key, through the tempo ladder.";
    private const int ScaleKeySize = 48;

    private int _scaleOctaves = 1;

    private static bool IsScale(ScoreEntry entry) => entry.Piece.Source == ScaleSource;

    private void OnScalesChoose(object sender, RoutedEventArgs e) => ShowScreen(Screen.Scales);

    private void OnScalesOctaves(object sender, SelectionChangedEventArgs e)
    {
        _scaleOctaves = ScalesOctaves.SelectedIndex == 1 ? 2 : 1;
        RefreshScales();
    }

    /// <summary>The Home card: the last scale practised ("D major · reached 68 %"), else what Scales is.</summary>
    private void RefreshScalesHome() => ScalesHome.Text = ScaleProgress.LastLine(_entries) ?? ScalesHomeDefault;

    /// <summary>The grid of keys in circle-of-fifths order, majors then minors, each marked for the chosen octaves.</summary>
    private void RefreshScales()
    {
        if (ScalesGrid is null)
        {
            return;
        }

        var marks = ScaleProgress.Marks(_entries, _scaleOctaves);
        if (ScalesGrid.ColumnDefinitions.Count == 0)
        {
            for (var c = 0; c < Scales.Majors.Count; c++)
            {
                ScalesGrid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(ScaleKeySize) });
            }

            ScalesGrid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(ScaleKeySize) });
            ScalesGrid.RowDefinitions.Add(new RowDefinition { Height = new GridLength(ScaleKeySize) });
        }

        ScalesGrid.Children.Clear();
        foreach (var (row, keys) in new[] { (0, Scales.Majors), (1, Scales.Minors) })
        {
            for (var c = 0; c < keys.Count; c++)
            {
                var button = ScaleButton(keys[c], marks.GetValueOrDefault(keys[c]));
                Grid.SetRow(button, row);
                Grid.SetColumn(button, c);
                ScalesGrid.Children.Add(button);
            }
        }
    }

    private Button ScaleButton(ScaleKey key, ScaleMark mark)
    {
        var state = mark switch
        {
            ScaleMark.Completed => "ladder completed",
            ScaleMark.Practised => "practised",
            _ => "not practised",
        };
        var content = new Grid();
        content.Children.Add(new TextBlock { Text = key.Label, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center });
        if (mark != ScaleMark.None)
        {
            content.Children.Add(new TextBlock
            {
                Text = mark == ScaleMark.Completed ? "●" : "○",
                FontSize = 10,
                HorizontalAlignment = HorizontalAlignment.Center,
                VerticalAlignment = VerticalAlignment.Bottom,
                Foreground = (Brush)Application.Current.Resources["AccentTextFillColorPrimaryBrush"],
            });
        }

        var button = new Button
        {
            Content = content,
            Width = ScaleKeySize,
            Height = ScaleKeySize,
            Padding = new Thickness(0, 2, 0, 2),
            Margin = new Thickness(0),
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            VerticalContentAlignment = VerticalAlignment.Stretch,
        };
        AutomationProperties.SetAutomationId(button, "ScaleKey-" + key.Slug);
        AutomationProperties.SetName(button, $"{key.Name}, {state}");
        ToolTipService.SetToolTip(button, Scales.Title(key, _scaleOctaves));
        button.Click += (_, _) => OpenScale(key);
        return button;
    }

    /// <summary>Opens the detail page of <paramref name="key"/>'s scale for the chosen octaves, a generated score.</summary>
    private void OpenScale(ScaleKey key)
    {
        var id = Scales.Id(key, _scaleOctaves);
        var entry = ScoreBox.Items.OfType<ScoreEntry>().FirstOrDefault(s => IsScale(s) && s.Piece.Id == id);
        if (entry is null)
        {
            var title = Scales.Title(key, _scaleOctaves);
            var piece = new Piece(id, new Named(title, title, ""), new Named("", "", ""), null, [], key.Name, "4/4", Scales.TempoBpm,
                _scaleOctaves * 2, _scaleOctaves * 8, ScaleSource, "", "", "", "");
            entry = new ScoreEntry(title, "", false, piece);
            ScoreBox.Items.Add(entry); // after every library piece, so imports still go before them
        }

        OpenDetail(entry);
    }

    /// <summary>The generated MusicXML of a scale entry, or null for a piece.</summary>
    private static string? ScaleXml(ScoreEntry entry) =>
        IsScale(entry) && Scales.ParseId(entry.Piece.Id) is { } scale ? Scales.MusicXml(scale.Key, scale.Octaves) : null;

    /// <summary>
    /// A scale with no saved settings for this profile starts in tempo mode with the ladder on (docs/ux.md Scales,
    /// Practice). <see cref="ApplyPieceSettings"/> remembers those defaults at once, so they stay the scale's last
    /// settings after a session even when the user changes nothing (not keyed on history: Android #337 R1).
    /// </summary>
    private bool FirstScale(PieceSettings? saved) =>
        saved is null && PieceSettingsKey is { } key && Scales.IsScale(key);

    /// <summary>
    /// A tempo-mode session on a scale keeps its evenness over its finished <paramref name="passes"/>; rhythm runs and
    /// pieces have none.
    /// </summary>
    private static HistoryEntry WithEvenness(HistoryEntry entry, IEnumerable<TempoReport> passes) =>
        Scales.IsScale(entry.ScoreId) && entry.Mode == PracticeMode.Tempo && !entry.Rhythm ? entry with { EvennessMs = Evenness.Ms(passes) } : entry;

    /// <summary>The report's "Evenness ±18 ms" on a scale's finished tempo run or ladder; hidden otherwise.</summary>
    private void RefreshEvenness(TempoSession tempo, TempoReport report)
    {
        int? ms = null;
        if (_selection.CurrentKey is ScoreEntry entry && IsScale(entry) && !_rhythmRun)
        {
            ms = _ladder is { Finished: true } ? Evenness.Ms(_ladderPasses)
                : _ladder is null && tempo.Finished ? Evenness.Ms([report])
                : null;
        }

        ReportEvenness.Text = ms is { } v ? $"Evenness ±{v} ms" : "";
        ReportEvenness.Visibility = Shown(ms is not null);
    }
}
