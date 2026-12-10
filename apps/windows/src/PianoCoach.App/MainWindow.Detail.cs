using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.App;

/// <summary>
/// The piece detail page (docs/ux.md Navigation): titles, composer, level and length, best stars and attribution; the
/// practice settings card; Start, Listen and the score tools. The settings card is the practice chip's own panel, moved
/// here while the page is shown, so both edit the same settings (changes during a pass apply to the next one).
/// </summary>
public sealed partial class MainWindow
{
    private Screen _detailReturn = Screen.Library;

    /// <summary>Shows the detail page of <paramref name="entry"/> (the current piece if null), selecting it for practice.</summary>
    private void OpenDetail(ScoreEntry? entry = null)
    {
        if (entry is not null && !ReferenceEquals(ScoreBox.SelectedItem, entry))
        {
            ScoreBox.SelectedItem = entry;
        }

        ShowScreen(Screen.Detail);
    }

    /// <summary>Called by ShowScreen: the settings panel joins the page, without the score picker and Continue.</summary>
    private void EnterDetail()
    {
        SettingsFlyout.Hide();
        if (SettingsFlyout.Content == SettingsPanel)
        {
            SettingsFlyout.Content = null;
            DetailSettingsHost.Child = SettingsPanel;
        }

        ScoreBox.Visibility = SettingsDone.Visibility = Visibility.Collapsed;
        RefreshDetail();
    }

    /// <summary>The chip's flyout takes the settings panel back before it opens.</summary>
    private void OnSettingsOpening(object sender, object e)
    {
        _settingsClosing = false;
        if (DetailSettingsHost.Child == SettingsPanel)
        {
            DetailSettingsHost.Child = null;
            SettingsFlyout.Content = SettingsPanel;
        }

        ScoreBox.Visibility = SettingsDone.Visibility = Visibility.Visible;
    }

    private void RefreshDetail()
    {
        if (ScoreBox.SelectedItem is not ScoreEntry entry)
        {
            DetailTitle.Text = "曲库还没有曲子";
            DetailSubtitle.Text = DetailComposer.Text = DetailMeta.Text = DetailBest.Text = DetailAttribution.Text = "";
            DetailStart.IsEnabled = DetailListen.IsEnabled = false;
            RefreshPreview();
            LoadTakes(null);
            return;
        }

        var piece = entry.Piece;
        DetailStart.IsEnabled = DetailListen.IsEnabled = true;
        var zh = !entry.Imported && piece.Title.Zh is { Length: > 0 } z ? z : "";
        DetailTitle.Text = zh.Length > 0 ? zh : entry.Title;
        DetailSubtitle.Text = zh.Length > 0 && zh != entry.Title ? entry.Title : "";
        DetailSubtitle.Visibility = Shown(DetailSubtitle.Text.Length > 0);
        var composer = new[] { piece.Composer.Zh, piece.Composer.En }.Where(c => c.Length > 0).Distinct().ToList();
        DetailComposer.Text = string.Join(" · ", composer);
        DetailComposer.Visibility = Shown(composer.Count > 0);
        // A scale is no library piece: no level or length (docs/ux.md Scales).
        var meta = IsScale(entry) ? [] : new List<string> { LevelName(piece.Level) };
        meta.AddRange(new[] { piece.Key, piece.Metre }.Where(p => p.Length > 0));
        if (!IsScale(entry) && (!entry.Imported || piece.DurationSeconds > 0))
        {
            meta.Add(LengthName(piece.Length));
        }

        if (entry.Imported || piece.Source == "private")
        {
            meta.Add(entry.Imported ? "imported" : "private");
        }

        DetailMeta.Text = string.Join(" · ", meta);
        var best = Stars.Best(_entries, ScoreIdOf(entry));
        DetailBest.Text = best > 0 ? $"最佳 {Stars.Text(best)}" : "还没有练过 · Not practised yet";
        AutomationProperties.SetName(DetailBest, best > 0 ? $"Best: {best} stars" : "Not practised yet");
        DetailAttribution.Text = entry.Attribution ?? "";
        DetailAttribution.Visibility = Shown(entry.Attribution is not null);
        if (_screen == Screen.Detail)
        {
            PageTitle.Text = entry.Both;
        }

        RefreshPreview();
        LoadTakes(entry);
    }

    /// <summary>The preview shows the selected piece once it has loaded (the practice score); a spinner until then.</summary>
    private void RefreshPreview()
    {
        var loaded = _score is { } score && _loader is { } loader && ScoreBox.SelectedItem is not null && Equals(_selection.CurrentKey, ScoreBox.SelectedItem)
            && (_scoreXml ?? score.MusicXml) is { } xml
            ? (Func<int, Task<IReadOnlyList<SvgForDirect2D.Page>>>)(width => loader.RenderAsync(xml, width, score.Timeline.MeasureIds)) : null;
        if (!ReferenceEquals(_previewOf, loaded is null ? null : _score))
        {
            _previewOf = loaded is null ? null : _score;
            DetailPreview.SetScore(loaded);
        }

        ShowPreviewLoading();
    }

    private ScoreDocument? _previewOf;

    private void OnPreviewChanged(object? sender, EventArgs e) => ShowPreviewLoading();

    private void OnPreviewFailed(object? sender, string reason) =>
        Show(InfoBarSeverity.Warning, "Score preview unavailable", $"The piece can still be practised: {reason}");

    private void ShowPreviewLoading()
    {
        DetailPreviewLoading.IsActive = DetailPreview.IsLoading && ScoreBox.SelectedItem is not null;
        DetailPreviewLoading.Visibility = Shown(DetailPreviewLoading.IsActive);
    }

    /// <summary>Start: a finished practice starts a new attempt with the current settings; an unfinished one resumes.</summary>
    private void OnDetailStart(object sender, RoutedEventArgs e)
    {
        if (_session is { Finished: true } || _tempo is { Finished: true })
        {
            NewSession();
        }

        OpenPractice();
    }

    /// <summary>
    /// Listen (P2): the practice screen playing the selected hands of the section, with the score following. While the
    /// piece still loads the shown score may be another one, so Listen waits for it (dropped if practice is left first).
    /// </summary>
    private void OnDetailListen(object sender, RoutedEventArgs e)
    {
        OpenPractice();
        if (_selection.Loading)
        {
            _pendingListen = ScoreBox.SelectedItem as ScoreEntry;
            _log.Info("Listen waits for the piece to load");
        }
        else if (!_demo.Active)
        {
            OnDemo(DemoListen, e);
        }
    }

    /// <summary>The score tools of this piece (docs/ux.md): quick fix, MuseScore/Audiveris, save as, delete (imported scores).</summary>
    private void OnDetailMore(object sender, RoutedEventArgs e)
    {
        var menu = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
        void Add(string id, MenuFlyoutItem like, RoutedEventHandler click)
        {
            var item = new MenuFlyoutItem { Text = like.Text, IsEnabled = like.IsEnabled, Icon = like.Icon is FontIcon f ? new FontIcon { Glyph = f.Glyph } : null };
            AutomationProperties.SetAutomationId(item, id);
            ToolTipService.SetToolTip(item, ToolTipService.GetToolTip(like));
            item.Click += click;
            menu.Items.Add(item);
        }

        Add("DetailQuickFix", QuickFixItem, (s, a) => { OpenPractice(); OnQuickFix(s, a); });
        Add("DetailEditMuseScore", EditMuseScoreItem, OnEditInMuseScore);
        Add("DetailFixAudiveris", FixAudiverisItem, OnFixInAudiveris);
        Add("DetailSaveAs", SaveScoreAsItem, OnSaveScoreAs);
        menu.Items.Add(new MenuFlyoutSeparator());
        Add("DetailDelete", DeleteScoreItem, async (_, _) =>
        {
            if (await DeleteScoreAsync())
            {
                ShowScreen(_detailReturn);
            }
        });
        if (!QuickFixItem.IsEnabled)
        {
            menu.Items.Add(new MenuFlyoutSeparator());
            menu.Items.Add(new MenuFlyoutItem { Text = "Built-in pieces cannot be edited", IsEnabled = false });
        }

        menu.ShowAt((FrameworkElement)sender);
    }

    // ---- Piano status popover ----

    /// <summary>The piano pill's popover (docs/ux.md Navigation): the status, Reconnect for the last piano, and the device choice.</summary>
    private void OnDevicePill(object sender, RoutedEventArgs e)
    {
        var panel = new StackPanel { Spacing = 10, MaxWidth = 340 };
        var status = new TextBlock { Text = DeviceStatus.Text, TextWrapping = TextWrapping.Wrap };
        AutomationProperties.SetAutomationId(status, "DevicePillStatus");
        panel.Children.Add(status);
        var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        var flyout = new Flyout { Content = panel, Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
        if (_connectedDevice is null && DeviceBox.SelectedItem is MidiDeviceEntry last)
        {
            var reconnect = new Button { Content = $"连接 · Connect {last}", Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
            AutomationProperties.SetAutomationId(reconnect, "DevicePillConnect");
            reconnect.Click += (_, a) =>
            {
                flyout.Hide();
                DeviceBox.SelectedItem = last;
                OnConnect(reconnect, a);
            };
            buttons.Children.Add(reconnect);
        }

        var choose = new Button { Content = "选择设备… · Choose device" };
        AutomationProperties.SetAutomationId(choose, "DevicePillChoose");
        choose.Click += (_, _) =>
        {
            flyout.Hide();
            ShowScreen(Screen.Settings);
        };
        buttons.Children.Add(choose);
        panel.Children.Add(buttons);
        flyout.ShowAt((FrameworkElement)sender);
    }
}
