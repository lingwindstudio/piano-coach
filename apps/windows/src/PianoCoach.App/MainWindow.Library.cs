using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// The song library (D12, docs/ux.md "Library"): levels, tag and length filters, search in Chinese,
/// English or pinyin, and sorting.
/// </summary>
public sealed partial class MainWindow
{
    private static readonly (PieceLength Length, string Label)[] LengthChips =
        [(PieceLength.Short, "短 Short (< 1 min)"), (PieceLength.Medium, "中 Medium (1–3 min)"), (PieceLength.Long, "长 Long (> 3 min)")];

    private string LevelName(int? level) =>
        _catalog?.Level(level) is { } l ? $"{l.Level} {l.Name.Zh} {l.Name.En}" : "未分级 Unrated";

    private static string LengthName(PieceLength length) => length switch
    {
        PieceLength.Short => "short",
        PieceLength.Medium => "medium",
        _ => "long",
    };

    /// <summary>When each score was last practised by this profile.</summary>
    private Func<Piece, DateTimeOffset?> LastPractised()
    {
        var last = _entries.GroupBy(e => e.ScoreId).ToDictionary(g => g.Key, g => g.Max(e => e.FinishedAt));
        var ids = Scores.ToDictionary(s => s.Piece, ScoreIdOf);
        return p => ids.TryGetValue(p, out var id) && last.TryGetValue(id, out var at) ? at : null;
    }

    private Action? _refreshLibrary;

    /// <summary>Shows 曲库: built once, then refreshed for the current scores and this profile's history.</summary>
    private void ShowLibrary()
    {
        if (_refreshLibrary is null)
        {
            BuildLibrary();
        }

        _refreshLibrary?.Invoke();
    }

    private void BuildLibrary()
    {
        var catalog = _catalog;
        if (catalog is null || !Scores.Any())
        {
            return;
        }

        var search = new TextBox { Header = "Search", PlaceholderText = "中文, English or pinyin (mlh = 茉莉花)", MinWidth = 300 };
        AutomationProperties.SetAutomationId(search, "LibrarySearch");
        var level = new ComboBox { Header = "Level", MinWidth = 200 };
        level.Items.Add("All levels");
        foreach (var l in catalog.Levels)
        {
            level.Items.Add($"{l.Level} {l.Name.Zh} {l.Name.En}");
        }

        level.Items.Add("未分级 Unrated");
        level.SelectedIndex = 0;
        AutomationProperties.SetAutomationId(level, "LibraryLevel");
        var sort = new ComboBox { Header = "Sort", MinWidth = 160, ItemsSource = new[] { "Level", "Title", "Recently practised" }, SelectedIndex = 0 };
        AutomationProperties.SetAutomationId(sort, "LibrarySort");

        var tags = new HashSet<string>();
        var lengths = new HashSet<PieceLength>();
        var chips = new StackPanel { Spacing = 10 };
        void AddChipRow(string label, IEnumerable<(string Id, string Text, Action<bool> Toggle)> values)
        {
            // The chips wrap onto more lines (no scrolling); the labels stay in one column so every line starts at the same x.
            var line = new Grid { ColumnSpacing = 12 };
            line.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(130) });
            line.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            line.Children.Add(new TextBlock { Text = label, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 5, 0, 0), TextWrapping = TextWrapping.Wrap, Opacity = 0.8 });
            var row = new WrapPanel { HorizontalSpacing = 6, VerticalSpacing = 6 };
            Grid.SetColumn(row, 1);
            line.Children.Add(row);
            foreach (var (id, text, toggle) in values)
            {
                var chip = new ToggleButton { Content = text, CornerRadius = new CornerRadius(14), Padding = new Thickness(10, 3, 10, 4) };
                AutomationProperties.SetAutomationId(chip, id);
                chip.Checked += (_, _) => toggle(true);
                chip.Unchecked += (_, _) => toggle(false);
                row.Children.Add(chip);
            }

            chips.Children.Add(line);
        }

        var list = new ListView { SelectionMode = ListViewSelectionMode.Single, IsItemClickEnabled = true };
        AutomationProperties.SetAutomationId(list, "LibraryList");
        var count = new TextBlock { Opacity = 0.8 };
        AutomationProperties.SetAutomationId(count, "LibraryCount");
        var byPiece = new Dictionary<Piece, ScoreEntry>();
        Func<Piece, DateTimeOffset?> lastPractised = _ => null;

        void Refresh()
        {
            var filter = new LibraryFilter(
                level.SelectedIndex switch { <= 0 => null, var i when i > catalog.Levels.Count => 0, var i => catalog.Levels[i - 1].Level },
                tags, lengths, search.Text);
            var shown = LibraryBrowse.Sort(LibraryBrowse.Apply(catalog, byPiece.Keys, filter), (LibrarySort)Math.Max(0, sort.SelectedIndex), lastPractised).ToList();
            list.Items.Clear();
            foreach (var piece in shown)
            {
                list.Items.Add(LibraryRow(piece, byPiece[piece]));
            }

            count.Text = shown.Count == 0 ? "No pieces match. Clear a filter or the search." : $"{shown.Count} of {byPiece.Count} pieces";
        }

        foreach (var facet in catalog.Facets)
        {
            AddChipRow($"{facet.Label.Zh} {facet.Label.En}", facet.Values.Select(v => ($"Tag-{v.Key}", $"{v.Value.Zh} {v.Value.En}",
                (Action<bool>)(on => { _ = on ? tags.Add(v.Key) : tags.Remove(v.Key); Refresh(); }))));
        }

        AddChipRow("长度 Length", LengthChips.Select(c => ($"Length-{c.Length}", c.Label,
            (Action<bool>)(on => { _ = on ? lengths.Add(c.Length) : lengths.Remove(c.Length); Refresh(); }))));

        search.TextChanged += (_, _) => Refresh();
        level.SelectionChanged += (_, _) => Refresh();
        sort.SelectionChanged += (_, _) => Refresh();
        var open = new Button { Content = "打开 · Open", Style = (Style)Application.Current.Resources["AccentButtonStyle"], IsEnabled = false };
        AutomationProperties.SetAutomationId(open, "LibraryOpen");
        AutomationProperties.SetName(open, "Open selected piece");
        // docs/ux.md Library: a "+" menu for import (MusicXML, image/PDF through OMR).
        var importMenu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
        var importXml = new MenuFlyoutItem { Text = ImportItem.Text, Icon = new FontIcon { Glyph = "\uE8E5" } };
        AutomationProperties.SetAutomationId(importXml, "LibraryImport");
        importXml.Click += OnImport;
        var importOmr = new MenuFlyoutItem { Text = OmrImportItem.Text };
        AutomationProperties.SetAutomationId(importOmr, "LibraryOmrImport");
        importOmr.Click += OnOmrImport;
        importMenu.Items.Add(importXml);
        importMenu.Items.Add(importOmr);
        importMenu.Opening += (_, _) => importXml.IsEnabled = importOmr.IsEnabled = ImportItem.IsEnabled;
        var add = new Button { Content = new FontIcon { Glyph = "\uE710", FontSize = 14 }, Flyout = importMenu, Padding = new Thickness(10, 7, 10, 7) };
        AutomationProperties.SetAutomationId(add, "LibraryAdd");
        AutomationProperties.SetName(add, "Add a score");
        ToolTipService.SetToolTip(add, "添加曲谱 · Add a score");
        list.SelectionChanged += (_, _) => open.IsEnabled = list.SelectedItem is not null;
        list.ItemClick += (_, a) =>
        {
            if ((a.ClickedItem as FrameworkElement)?.Tag is ScoreEntry chosen)
            {
                OpenDetail(chosen);
            }
        };
        open.Click += (_, _) =>
        {
            if ((list.SelectedItem as FrameworkElement)?.Tag is ScoreEntry chosen)
            {
                OpenDetail(chosen);
            }
        };

        var header = new Grid { ColumnSpacing = 12 };
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        header.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        header.Children.Add(new WrapPanel { HorizontalSpacing = 12, VerticalSpacing = 8, Children = { search, level, sort } });
        var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, VerticalAlignment = VerticalAlignment.Bottom, Children = { add, open } };
        Grid.SetColumn(actions, 1);
        header.Children.Add(actions);
        var page = new Grid { RowSpacing = 12, Padding = new Thickness(24, 8, 24, 16) };
        foreach (var height in new[] { GridLength.Auto, GridLength.Auto, GridLength.Auto, new GridLength(1, GridUnitType.Star) })
        {
            page.RowDefinitions.Add(new RowDefinition { Height = height });
        }

        page.Children.Add(header);
        Grid.SetRow(chips, 1);
        page.Children.Add(chips);
        Grid.SetRow(count, 2);
        page.Children.Add(count);
        Grid.SetRow(list, 3);
        page.Children.Add(list);
        LibraryPage.Children.Clear();
        // Narrow windows: the wrapped filters can fill the height, so the page scrolls vertically (never sideways) with the list.
        list.MinHeight = 320;
        LibraryPage.Children.Add(new ScrollViewer
        {
            Content = page,
            HorizontalScrollMode = ScrollMode.Disabled,
            HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto,
        });
        _refreshLibrary = () =>
        {
            byPiece = Scores.ToDictionary(s => s.Piece);
            lastPractised = LastPractised();
            Refresh();
        };
    }

    /// <summary>A list row: English title large, Chinese under it, the composer, and level, key, metre and length.</summary>
    private StackPanel LibraryRow(Piece piece, ScoreEntry entry)
    {
        var secondary = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
        var panel = new StackPanel { Spacing = 1, Padding = new Thickness(0, 4, 0, 6), Tag = entry };
        panel.Children.Add(new TextBlock { Text = piece.Title.En, FontSize = 16, FontWeight = Microsoft.UI.Text.FontWeights.SemiBold });
        if (piece.Title.Zh != piece.Title.En)
        {
            panel.Children.Add(new TextBlock { Text = piece.Title.Zh, Foreground = secondary });
        }

        var composer = piece.Composer.En.Length == 0 ? "" : piece.Composer.Zh.Length > 0 && piece.Composer.Zh != piece.Composer.En
            ? $"{piece.Composer.En} · {piece.Composer.Zh}" : piece.Composer.En;
        var parts = new List<string> { LevelName(piece.Level) };
        parts.AddRange(new[] { piece.Key, piece.Metre }.Where(p => p.Length > 0));
        if (!entry.Imported || piece.DurationSeconds > 0)
        {
            parts.Add(LengthName(piece.Length));
        }

        if (entry.Imported || piece.Source == "private")
        {
            parts.Add(entry.Imported ? "imported" : "private");
        }

        var details = string.Join(" · ", parts);
        panel.Children.Add(new TextBlock { Text = composer.Length > 0 ? $"{composer}   ·   {details}" : details, FontSize = 12, Foreground = secondary });
        AutomationProperties.SetName(panel, $"{entry.Both} — {(composer.Length > 0 ? composer + " — " : "")}{details}");
        return panel;
    }

    /// <summary>The library's pieces: every entry but the scales (docs/ux.md Scales), which only show in History.</summary>
    private IEnumerable<ScoreEntry> Scores => ScoreBox.Items.OfType<ScoreEntry>().Where(s => !IsScale(s));
}
