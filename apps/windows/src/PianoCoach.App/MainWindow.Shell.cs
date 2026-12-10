using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// The app shell (docs/ux.md redesign): a NavigationView with 首页, 曲库, 记录 and 设置, and the practice screen, which
/// takes the window without the pane. Pages are panels of one window, so a practice keeps running while another page is
/// shown; the top bar offers to return to it.
/// </summary>
public sealed partial class MainWindow
{
    private enum Screen { Home, Library, Records, Settings, Detail, Practice, Drill, Scales }

    private Screen _screen = Screen.Home;
    private bool _practiceOpened;
    private bool _syncingNav;

    private void InitShell()
    {
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        Nav.Loaded += (_, _) =>
        {
            if (Nav.SettingsItem is NavigationViewItem settings)
            {
                settings.Content = "设置";
                AutomationProperties.SetAutomationId(settings, "NavSettings");
            }
        };
        _syncingNav = true;
        Nav.SelectedItem = NavHome;
        _syncingNav = false;
        ScoreBox.SelectionChanged += (_, _) =>
        {
            if (_screen == Screen.Practice)
            {
                PageTitle.Text = PracticeTitle();
            }

            if (_screen == Screen.Detail)
            {
                RefreshDetail();
            }

            RefreshHome();
        };
        // On the detail page its own navigation item is selected; clicking it again goes back to that page.
        Nav.ItemInvoked += (_, a) =>
        {
            if (_screen == Screen.Detail && ReferenceEquals(a.InvokedItemContainer, Nav.SelectedItem))
            {
                ShowScreen(a.IsSettingsInvoked ? Screen.Settings : ReferenceEquals(Nav.SelectedItem, NavHome) ? Screen.Home : Screen.Library);
            }
        };
        UpdateDevicePill();
    }

    private void OnNavSelectionChanged(NavigationView sender, NavigationViewSelectionChangedEventArgs args)
    {
        if (_syncingNav)
        {
            return;
        }

        ShowScreen(args.IsSettingsSelected ? Screen.Settings : (args.SelectedItem as NavigationViewItem)?.Tag switch
        {
            "library" => Screen.Library,
            "records" => Screen.Records,
            _ => Screen.Home,
        });
    }

    private void ShowScreen(Screen screen)
    {
        // Back from practice goes to the piece's detail page; Back from there to the page it was opened from.
        if (screen is Screen.Practice or Screen.Detail && _screen is not (Screen.Practice or Screen.Detail))
        {
            _detailReturn = _screen;
        }

        if (screen != Screen.Drill)
        {
            LeaveDrill();
        }

        _screen = screen;
        DrillPage.Visibility = Shown(screen == Screen.Drill);
        HomePage.Visibility = Shown(screen == Screen.Home);
        ScalesPage.Visibility = Shown(screen == Screen.Scales);
        LibraryPage.Visibility = Shown(screen == Screen.Library);
        RecordsPage.Visibility = Shown(screen == Screen.Records);
        SettingsPage.Visibility = Shown(screen == Screen.Settings);
        PracticePage.Visibility = Shown(screen == Screen.Practice);
        DetailPage.Visibility = Shown(screen == Screen.Detail);
        Nav.IsPaneVisible = screen is not (Screen.Practice or Screen.Drill);
        PracticeBack.Visibility = Shown(screen is Screen.Practice or Screen.Detail or Screen.Drill or Screen.Scales);
        PracticeChip.Visibility = PracticeMore.Visibility = Shown(screen == Screen.Practice);
        PracticeDot.Visibility = Shown(screen is Screen.Practice or Screen.Drill);
        DrillLevelText.Visibility = Shown(screen == Screen.Drill);
        DevicePill.Visibility = ProfileButton.Visibility = Shown(screen is not (Screen.Practice or Screen.Drill));
        Grid.SetRow(Notice, screen == Screen.Practice ? 2 : 1);
        UpdateIme();
        if (screen != Screen.Practice)
        {
            _pendingListen = null;
            SettingsFlyout.Hide();
            PracticeMoreMenu.Hide();
            ViewFlyout.Hide();
        }

        ResumePracticeButton.Visibility = Shown(screen is not (Screen.Practice or Screen.Drill) && _practiceOpened);
        PageTitle.Text = screen switch
        {
            Screen.Library => "曲库",
            Screen.Records => "记录",
            Screen.Settings => "设置",
            Screen.Practice or Screen.Detail => PracticeTitle(),
            Screen.Drill => DrillTitle,
            Screen.Scales => "Scales",
            _ => "首页",
        };
        if (screen != Screen.Practice)
        {
            // The detail page belongs to the page it was opened from (Home, with Scales, or Library).
            _syncingNav = true;
            Nav.SelectedItem = (screen == Screen.Detail ? (_detailReturn is Screen.Home or Screen.Scales ? Screen.Home : Screen.Library) : screen) switch
            {
                Screen.Library => NavLibrary,
                Screen.Records => NavRecords,
                Screen.Settings => Nav.SettingsItem,
                _ => NavHome,
            };
            _syncingNav = false;
        }

        switch (screen)
        {
            case Screen.Home:
                RefreshHome();
                break;
            case Screen.Library:
                ShowLibrary();
                break;
            case Screen.Scales:
                RefreshScales();
                break;
            case Screen.Detail:
                EnterDetail();
                break;
            case Screen.Settings:
                SettingsImport.IsEnabled = SettingsOmrImport.IsEnabled = ImportItem.IsEnabled;
                break;
        }
    }

    private static Visibility Shown(bool on) => on ? Visibility.Visible : Visibility.Collapsed;

    private string PracticeTitle() => ScoreBox.SelectedItem is ScoreEntry e ? e.Both : "练习";

    /// <summary>Opens the practice screen on <paramref name="entry"/> (the current piece if null).</summary>
    private void OpenPractice(ScoreEntry? entry = null)
    {
        if (entry is not null && !ReferenceEquals(ScoreBox.SelectedItem, entry))
        {
            ScoreBox.SelectedItem = entry;
        }

        _practiceOpened = true;
        ShowScreen(Screen.Practice);
    }

    private void OnHomeContinue(object sender, RoutedEventArgs e) => OpenPractice(ContinuePiece());

    /// <summary>
    /// 首页's piece: the open practice's score, else this profile's most recently practised piece, else the selected score.
    /// Only library pieces: an open scale gives way to the recent piece, else the first one (docs/ux.md Scales).
    /// </summary>
    private ScoreEntry? ContinuePiece()
    {
        var selected = ScoreBox.SelectedItem is ScoreEntry s && !IsScale(s) ? s : null;
        return (_practiceOpened ? selected : null) ?? RecentPieces().FirstOrDefault() ?? selected ?? Scores.FirstOrDefault();
    }

    private void OnResumePractice(object sender, RoutedEventArgs e) => OpenPractice();

    private void OnPracticeBack(object sender, RoutedEventArgs e) => GoBack();

    /// <summary>Practice and its report go back to the piece's detail page (docs/ux.md flow); the detail page to where it was opened from.</summary>
    private void GoBack() => ShowScreen(_screen switch { Screen.Practice => Screen.Detail, Screen.Drill or Screen.Scales => Screen.Home, _ => _detailReturn });

    /// <summary>The piano status in the top bar: a green dot and the device, or "not connected".</summary>
    private void UpdateDevicePill()
    {
        var connected = _connectedDevice is not null;
        DevicePillText.Text = _connectedDevice is { } d ? d.ToString() : "未连接钢琴";
        DeviceDot.Fill = (Brush)Application.Current.Resources[connected ? "SystemFillColorSuccessBrush" : "SystemFillColorCautionBrush"];
        AutomationProperties.SetName(DevicePill, connected ? $"Piano: {_connectedDevice}" : "Piano: not connected");
        SyncKeyboardToPiano();
    }

    // ---- 首页 ----

    private static string HandsName(string? hands) => hands switch { "Right" => "右手", "Left" => "左手", _ => "双手" };

    /// <summary>The pieces of <see cref="Scores"/> this profile practised, most recent first.</summary>
    private List<ScoreEntry> RecentPieces()
    {
        var byId = Scores.GroupBy(ScoreIdOf).ToDictionary(g => g.Key, g => g.First());
        return _entries.OrderByDescending(e => e.FinishedAt).Select(e => e.ScoreId).Distinct()
            .Select(id => byId.GetValueOrDefault(id)).OfType<ScoreEntry>().ToList();
    }

    private void RefreshHome()
    {
        RefreshScalesHome();
        var entry = ContinuePiece();
        HomeContinue.IsEnabled = entry is not null;
        HomePieceTitle.Text = entry?.Both ?? "曲库还没有曲子";
        HomePieceDetails.Text = entry is null ? "" : string.Join(" · ", new[]
        {
            entry.Piece.Composer.Zh.Length > 0 ? entry.Piece.Composer.Zh : entry.Piece.Composer.En,
            entry.Imported && entry.Piece.Level is null ? "" : LevelName(entry.Piece.Level),
            entry.Piece.Key, entry.Piece.Metre,
        }.Where(p => p.Length > 0));
        if (entry is not null)
        {
            var best = Stars.Best(_entries, ScoreIdOf(entry));
            HomePieceSetup.Text = SetupText() + (best > 0 ? $" · 最佳 {Stars.Text(best)}" : "");
        }
        else
        {
            HomePieceSetup.Text = "";
        }

        var recent = RecentPieces();
        FillPieces(HomeRecent, HomeRecentHeading, recent.Where(e => e != entry).Take(3));
        var practised = recent.ToHashSet();
        var unpractised = Scores.Where(e => e != entry && !practised.Contains(e) && !e.Imported).ToList();
        FillPieces(HomeSuggest, HomeSuggestHeading,
            unpractised.Where(e => entry is not null && e.Piece.Level == entry.Piece.Level).Concat(unpractised).Distinct().Take(3));
    }

    private void FillPieces(StackPanel host, FrameworkElement heading, IEnumerable<ScoreEntry> pieces)
    {
        host.Children.Clear();
        foreach (var piece in pieces)
        {
            host.Children.Add(PieceButton(piece));
        }

        heading.Visibility = host.Visibility = Shown(host.Children.Count > 0);
    }

    /// <summary>A row that opens a piece's detail page: title, composer and level, and its best stars.</summary>
    private Button PieceButton(ScoreEntry entry)
    {
        var secondary = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
        var best = Stars.Best(_entries, ScoreIdOf(entry));
        var details = string.Join(" · ", new[] { entry.Piece.Composer.Zh.Length > 0 ? entry.Piece.Composer.Zh : entry.Piece.Composer.En, LevelName(entry.Piece.Level) }
            .Where(p => p.Length > 0));
        var grid = new Grid { ColumnSpacing = 12 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.Children.Add(new StackPanel
        {
            Spacing = 2,
            Children =
            {
                new TextBlock { Text = entry.Both, TextTrimming = TextTrimming.CharacterEllipsis },
                new TextBlock { Text = details, FontSize = 12, Foreground = secondary, TextTrimming = TextTrimming.CharacterEllipsis },
            },
        });
        var stars = new TextBlock { Text = best > 0 ? Stars.Text(best) : "", VerticalAlignment = VerticalAlignment.Center, Foreground = secondary };
        Grid.SetColumn(stars, 1);
        grid.Children.Add(stars);
        var chevron = new FontIcon { Glyph = "\uE76C", FontSize = 12, VerticalAlignment = VerticalAlignment.Center, Foreground = secondary };
        Grid.SetColumn(chevron, 2);
        grid.Children.Add(chevron);
        var button = new Button
        {
            Content = grid,
            HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch,
            Padding = new Thickness(16, 10, 16, 10),
            CornerRadius = new CornerRadius(8),
        };
        AutomationProperties.SetAutomationId(button, "HomePiece");
        AutomationProperties.SetName(button, entry.Both);
        button.Click += (_, _) => OpenDetail(entry);
        return button;
    }

    // ---- 记录 ----

    private void RefreshRecords(ProgressSummary s)
    {
        var total = s.Total;
        RecordsSummary.Text = s.Sessions == 0 ? "还没有完成的练习。"
            : $"共 {s.Sessions} 次 · {(int)total.TotalHours}:{total.Minutes:00} 小时 · 本周 {s.DaysThisWeek} 天 · 连续 {s.Streak} 天 · ★ {s.Stars}";
        RecordsSongs.Text = string.Join("\n", s.Scores.Select(x => $"{x.Title}    {Stars.Text(x.BestStars)}    {x.Sessions} 次 · 最近 {x.LastPlayed.ToLocalTime():yyyy-MM-dd}"));
        RecordsSongs.Visibility = Shown(s.Scores.Count > 0);
        RefreshDrillSets();
        RefreshEarSets();
        RefreshRecordsHotspots();
    }
}
