using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// W16, D11: local profiles, each with its own history, stars, streak and daily goal. Every profile sees the same app (no
/// kid, adult or parent modes); profiles are added, renamed and deleted in Settings › Profiles. A profile shows as its
/// name and initials (the stored picture is kept but no longer shown). The MIDI connection belongs to the app and stays
/// connected when the profile changes.
/// </summary>
public sealed partial class MainWindow
{
    private readonly ProfileStore _profiles = new(HistoryDir);
    private readonly Dictionary<string, HistoryStore> _stores = [];
    private IReadOnlyList<Profile> _profileList = [];
    private Profile? _profile;
    private IReadOnlyList<HistoryEntry> _entries = [];
    private bool _fromPassNeeded;

    private HistoryStore Store(Profile p)
    {
        if (!_stores.TryGetValue(p.Id, out var store))
        {
            store = new HistoryStore(_profiles.HistoryPath(p));
            _stores[p.Id] = store;
        }

        return store;
    }

    private HistoryStore? CurrentStore => _profile is { } p ? Store(p) : null;

    /// <summary>The name of the profile whose history <paramref name="store"/> is ("Another profile" if it was deleted).</summary>
    private string OwnerOf(HistoryStore store) =>
        _profileList.FirstOrDefault(p => _stores.TryGetValue(p.Id, out var s) && s == store)?.Name ?? "Another profile";

    private string OwnerOf(PendingWrite save) => save switch
    {
        PendingSave s => OwnerOf(s.Store),
        PendingTakeSave t => OwnerOf(t.Store),
        PendingEarSave e => _profileList.FirstOrDefault(p => _earStores.TryGetValue(p.Id, out var s) && s == e.Store)?.Name ?? "Another profile",
        PendingDrillSave d => _profileList.FirstOrDefault(p => DrillTracks.Any(t => t.Stores.TryGetValue(p.Id, out var s) && s == d.Store))?.Name ?? "Another profile",
        _ => "Another profile",
    };

    private void DisposeProfiles()
    {
        foreach (var store in _stores.Values)
        {
            store.Dispose();
        }

        foreach (var store in DrillTracks.SelectMany(t => t.Stores.Values))
        {
            store.Dispose();
        }

        foreach (var store in _takeStores.Values)
        {
            store.Dispose();
        }

        foreach (var store in _earStores.Values)
        {
            store.Dispose();
        }

        _profiles.Dispose();
    }

    private async Task StartProfilesAsync()
    {
        try
        {
            var state = await _profiles.LoadAsync();
            if (_closed)
            {
                return;
            }

            _profileList = state.Profiles;
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The profiles list could not be read", $"It was kept as {aside} in {HistoryDir}; the profiles of the saved histories were restored.");
            }
            else if (state.Migrated)
            {
                Show(InfoBarSeverity.Informational, "Profiles are here",
                    $"Your practice history from before is now in the profile \"{Profiles.DefaultName}\". Add one for each player in Settings › Profiles.");
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            if (_closed)
            {
                return;
            }

            Show(InfoBarSeverity.Error, "Could not read the profiles", ex.Message);
            HistoryStatus.Text = "The history could not be read.";
            return;
        }

        if (_profileList.Count > 1)
        {
            ShowPicker(cancellable: false);
        }
        else
        {
            UseProfile(_profileList[0]);
        }
    }

    /// <summary>Switches to <paramref name="p"/>: its history and a fresh practice of the current score.</summary>
    private void UseProfile(Profile p)
    {
        if (_demo.Active)
        {
            _demoStoppedBy = "profile switch";
            _demo.Stop();
        }

        var switched = _profile?.Id != p.Id;
        _profile = p;
        PickerPanel.Visibility = Visibility.Collapsed;
        ShowProfileName(p);
        if (switched)
        {
            _entries = [];
            _historyLoaded = false;
            HistoryList.ItemsSource = null;
            HistoryStatus.Text = "Loading…";
            ApplyProfileZoom(p);
        }

        if (!_selection.Loading)
        {
            if (switched)
            {
                ApplyPieceSettings(); // D11: each profile has its own settings for the piece
            }

            NewSession();
        }

        RefreshToday();
        if (switched)
        {
            _ = LoadHistoryAsync();
            LoadDrillSets(p);
        }
    }

    private void ShowProfileName(Profile p)
    {
        ProfilePicture.DisplayName = p.Name;
        ProfileNameText.Text = p.Name;
        AutomationProperties.SetName(ProfileButton, $"Profile: {p.Name}");
    }

    /// <summary>The profile's minutes today against its daily goal, and its week and streak, on 首页; also refreshes 记录.</summary>
    private void RefreshToday()
    {
        if (_profile is not { } p)
        {
            TodayText.Text = TodayDetails.Text = "";
            TodayProgress.Value = 0;
            return;
        }

        var s = ProfileProgress.Summarize(_entries, DateOnly.FromDateTime(DateTime.Now), TimeZoneInfo.Local);
        var minutes = Math.Floor(s.Today.TotalMinutes);
        TodayText.Text = $"{minutes:0} / {p.DailyGoalMinutes} 分钟";
        TodayProgress.Value = p.DailyGoalMinutes > 0 ? Math.Min(1, minutes / p.DailyGoalMinutes) : 0;
        TodayDetails.Text = (minutes >= p.DailyGoalMinutes ? "今天的目标完成了 · " : "") + $"本周 {s.DaysThisWeek} 天" + (s.Streak > 0 ? $" · 连续 {s.Streak} 天" : "");
        AutomationProperties.SetName(TodayText, $"Today {minutes:0} of {p.DailyGoalMinutes} min{(minutes >= p.DailyGoalMinutes ? ", goal reached" : "")}" +
            (s.Streak > 0 ? $" · {s.Streak}-day streak" : ""));
        RefreshRecords(s);
        RefreshHome();
        RefreshDetail(); // best stars are this profile's
    }

    // ---- Stars ----

    /// <summary>The finished practice's stars, in the result line; says when they beat the profile's best for the score.</summary>
    private void ShowStars(HistoryEntry entry)
    {
        var stars = Stars.For(entry);
        var before = Stars.Best(_entries, entry.ScoreId);
        LastResultText.Text += $" {Stars.Text(stars)}" + (stars > before && before > 0 ? " New best!" : "");
        ReportStars.Text = Stars.Text(stars) + (stars > before && before > 0 ? "  新纪录 · New best" : "");
        ReportStars.Visibility = Visibility.Visible;
    }

    // ---- Picker ----

    private void OnProfileButton(object sender, RoutedEventArgs e) => ShowPicker(cancellable: true);

    private void OnPickerCancel(object sender, RoutedEventArgs e) => PickerPanel.Visibility = Visibility.Collapsed;

    private void ShowPicker(bool cancellable)
    {
        PickerList.Children.Clear();
        foreach (var p in _profileList)
        {
            var button = new Button
            {
                Margin = new Thickness(8),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                VerticalAlignment = VerticalAlignment.Stretch,
                CornerRadius = new CornerRadius(8),
                Tag = p,
                Content = new StackPanel
                {
                    Spacing = 10,
                    HorizontalAlignment = HorizontalAlignment.Center,
                    Children =
                    {
                        new PersonPicture { DisplayName = p.Name, Width = 64, Height = 64 },
                        new TextBlock { Text = p.Name, HorizontalAlignment = HorizontalAlignment.Center, TextTrimming = TextTrimming.CharacterEllipsis },
                    },
                },
            };
            AutomationProperties.SetName(button, p.Name);
            AutomationProperties.SetAutomationId(button, "PickProfile");
            button.Click += (_, _) => UseProfile(p);
            PickerList.Children.Add(button);
        }

        PickerCancelButton.Visibility = cancellable && _profile is not null ? Visibility.Visible : Visibility.Collapsed;
        PickerPanel.Visibility = Visibility.Visible;
    }

    // ---- Profiles ----

    private async void OnManageProfiles(object sender, RoutedEventArgs e) => await ShowProfilesAsync();

    private sealed record ProfileItem(Profile Profile)
    {
        public override string ToString() => Profile.Name;
    }

    /// <summary>One profile's practice (W18): totals, today, streak, best stars per song and the latest sessions.</summary>
    private static string ProfileProgressText(Profile p, IReadOnlyList<HistoryEntry> entries)
    {
        var s = ProfileProgress.Summarize(entries, DateOnly.FromDateTime(DateTime.Now), TimeZoneInfo.Local);
        if (s.Sessions == 0)
        {
            return $"{p.Name} has no finished sessions yet.";
        }

        static string Plural(int n, string what) => $"{n} {what}{(n == 1 ? "" : "s")}";
        var total = s.Total;
        var lines = new List<string>
        {
            $"{p.Name}: {Plural(s.Sessions, "session")}, {(int)total.TotalHours}:{total.Minutes:00} h practised · " +
                $"today {Math.Floor(s.Today.TotalMinutes):0} of {p.DailyGoalMinutes} min · {Plural(s.DaysThisWeek, "day")} this week · " +
                $"{s.Streak}-day streak · ★ {s.Stars} in total",
            "",
            "Songs (best stars)",
        };
        lines.AddRange(s.Scores.Select(x => $"  {x.Title}  {Stars.Text(x.BestStars)} · {Plural(x.Sessions, "session")} · last {x.LastPlayed.ToLocalTime():yyyy-MM-dd}"));
        lines.Add("");
        lines.Add($"Latest {Plural(s.Recent.Count, "session")}");
        lines.AddRange(s.Recent.Select(e => $"  {new HistoryRow(e)}"));
        return string.Join("\n", lines);
    }

    private async Task ShowProfilesAsync()
    {
        var list = new ComboBox { Header = "Profile", HorizontalAlignment = HorizontalAlignment.Stretch };
        var name = new TextBox { Header = "Name", MaxLength = Profiles.MaxNameLength };
        var add = new Button { Content = "Add as new" };
        var save = new Button { Content = "Save", Style = (Style)Application.Current.Resources["AccentButtonStyle"] };
        var delete = new Button { Content = "Delete…" };
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap };
        var progress = new TextBlock { TextWrapping = TextWrapping.Wrap, IsTextSelectionEnabled = true };
        foreach (var (element, id) in new (FrameworkElement, string)[]
        {
            (list, "ProfilesList"), (name, "ProfileName"), (add, "ProfileAdd"),
            (save, "ProfileSave"), (delete, "ProfileDelete"), (status, "ProfileStatus"), (progress, "ProfileProgress"),
        })
        {
            AutomationProperties.SetAutomationId(element, id);
        }

        AutomationProperties.SetName(name, "Name");
        var confirmDelete = false;
        var progressFor = 0;
        var setAside = new Dictionary<string, string>(); // profile id → where its unreadable history was kept

        async Task ShowProgress(Profile p)
        {
            var asked = ++progressFor;
            progress.Text = $"Reading {p.Name}'s practice…";
            string text;
            try
            {
                var state = await Store(p).LoadAsync();
                if (state.SetAsideAs is { } aside)
                {
                    setAside[p.Id] = aside;
                }

                text = ProfileProgressText(p, state.Entries);
                if (setAside.TryGetValue(p.Id, out var kept))
                {
                    text = $"⚠ {p.Name}'s practice history could not be read. It was kept as {kept} in {HistoryDir} and a new history was started.\n\n{text}";
                }
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                text = $"{p.Name}'s practice history could not be read: {ex.Message}";
            }

            if (asked == progressFor && !_closed)
            {
                progress.Text = text;
                AutomationProperties.SetName(progress, text);
            }
        }

        void Fill(string? selectId)
        {
            list.ItemsSource = _profileList.Select(p => new ProfileItem(p)).ToList();
            list.SelectedIndex = Math.Max(0, _profileList.ToList().FindIndex(p => p.Id == (selectId ?? _profile?.Id)));
            add.IsEnabled = _profileList.Count < Profiles.MaxProfiles;
        }

        list.SelectionChanged += (_, _) =>
        {
            confirmDelete = false;
            delete.Content = "Delete…";
            if (list.SelectedItem is ProfileItem { Profile: var p })
            {
                name.Text = p.Name;
                delete.IsEnabled = _profileList.Count > 1;
                _ = ShowProgress(p);
            }
        };

        async Task Run(Func<Task<ProfileState>> change, string done, Func<ProfileState, string?> select)
        {
            try
            {
                var state = await change();
                _profileList = state.Profiles;
                Fill(select(state));
                status.Text = done;
                if (_profile is { } current && _profileList.FirstOrDefault(p => p.Id == current.Id) is { } updated)
                {
                    // A new name or picture does not interrupt the practice.
                    _profile = updated;
                    ShowProfileName(updated);
                }
            }
            catch (ArgumentException ex)
            {
                status.Text = ex.Message;
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                status.Text = ex.Message;
            }
        }

        add.Click += async (_, _) => await Run(() => _profiles.CreateAsync(name.Text, Profiles.Avatars[0]), $"Added {Profiles.CleanName(name.Text)}.", s => s.Profiles[^1].Id);
        save.Click += async (_, _) =>
        {
            if (list.SelectedItem is ProfileItem { Profile: var p })
            {
                await Run(() => _profiles.ChangeAsync(p.Id, name.Text, p.Avatar), "Saved.", _ => p.Id);
            }
        };
        delete.Click += async (_, _) =>
        {
            if (list.SelectedItem is not ProfileItem { Profile: var p })
            {
                return;
            }

            if (!confirmDelete)
            {
                confirmDelete = true;
                delete.Content = $"Really delete {p.Name} and their history?";
                return;
            }

            await Run(() => _profiles.DeleteAsync(p.Id), $"Deleted {p.Name}.", _ => null);
            if (_profileList.All(x => x.Id != p.Id))
            {
                PieceSettingsStore.Forget(p.Id);
            }
            if (_stores.Remove(p.Id, out var store))
            {
                store.Dispose();
            }

            foreach (var track in DrillTracks)
            {
                if (track.Stores.Remove(p.Id, out var drills))
                {
                    drills.Dispose();
                }
            }

            if (_takeStores.Remove(p.Id, out var takes))
            {
                takes.Dispose();
            }
        };

        Fill(null);
        var dialog = new ContentDialog
        {
            XamlRoot = Content.XamlRoot,
            RequestedTheme = Root.RequestedTheme,
            Title = "Profiles",
            Content = new ScrollViewer
            {
                Content = new StackPanel
                {
                    Spacing = 12,
                    MinWidth = 400,
                    Children =
                    {
                        new TextBlock { Text = $"Up to {Profiles.MaxProfiles} players. Only a nickname; everything stays on this PC.", TextWrapping = TextWrapping.Wrap },
                        list, name,
                        new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8, Children = { save, add, delete } },
                        status,
                        new TextBlock { Text = "练习记录 · Progress", Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"] },
                        progress,
                    },
                },
            },
            CloseButtonText = "Done",
        };
        await dialog.ShowAsync();

        if (_closed)
        {
            return;
        }

        if (_profile is { } me && _profileList.All(p => p.Id != me.Id))
        {
            _profile = null;
            if (_profileList.Count > 1)
            {
                ShowPicker(cancellable: false);
            }
            else
            {
                UseProfile(_profileList[0]);
            }

            return;
        }

        if (PickerPanel.Visibility == Visibility.Visible)
        {
            ShowPicker(cancellable: _profile is not null);
        }
    }
}
