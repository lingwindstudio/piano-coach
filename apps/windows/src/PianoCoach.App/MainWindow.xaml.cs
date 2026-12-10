using System.Diagnostics;
using System.Diagnostics.CodeAnalysis;
using System.Globalization;
using System.Text;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Input;
using PianoCoach.Playback;
using PianoCoach.Practice;
using PianoCoach.Score;
using Windows.Storage.Pickers;
using Windows.UI;

namespace PianoCoach.App;

/// <summary>UI context: shows state and sends commands. All judging is done by <see cref="PracticeSession"/> (D1).</summary>
[SuppressMessage("Design", "CA1001", Justification = "A WinUI window is not disposed; its Closed handler disposes these fields.")]
public sealed partial class MainWindow : Window
{
    private static readonly Color CurrentColor = Color.FromArgb(255, 0, 120, 215);
    private static readonly Color DemoColor = Colors.DarkOrange;
    private static readonly Color MatchedKey = Colors.LightGreen;
    private static readonly Color ExpectedKey = Color.FromArgb(255, 150, 200, 255);
    private static readonly Color WrongKey = Color.FromArgb(255, 235, 80, 80);

    private readonly Stopwatch _clock = Stopwatch.StartNew();
    private readonly MidiInputService _input = new();
    private readonly DemoPlayer _demo;
    private readonly NoteEcho _echo;

    // The piano the running demo plays on (null: this PC). Routing is automatic (D8): a connected piano, else the PC.
    private MidiDeviceEntry? _demoPiano;
    private FakePiano? _connectedFake;
    private PianoOut? _connectedOut;
    private MidiDeviceEntry? _connectedDevice;
    /// <summary>The device a connect is waiting for, if any; another pick can still be connected, and Disconnect gives up the wait.</summary>
    private MidiDeviceEntry? _connectingDevice;
    private int _connectAttempt;
    // Why the connected piano's MIDI out stopped working (the demo then plays on the PC), else null.
    private string? _connectedOutFault;

    // Test mode reports why a demo stopped and how much of it played (diagnoses short demo-out counts in the UIA run).
    private string _demoStoppedBy = "end";
    // Listen tapped on the piece's page while it loads plays once it has loaded, if practice is still open (P2).
    private ScoreEntry? _pendingListen;
    private int _demoPlayed;
    private int _demoLengthMs;
    private long _demoStartedAt;
    private int _demoOutBefore;
    private readonly HashSet<string> _demoNotes = [];
    private readonly HashSet<int> _demoPitches = [];
    private string? _demoFollowId;
    private readonly Dictionary<PracticeEvent, ExpectedEvent> _drawn = new(ReferenceEqualityComparer.Instance);

    private readonly ScoreSelection<ScoreDocument> _selection = new();
    private readonly Metronome _metronome = new(silent: MidiInputService.FakePianoEnabled);
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _tempoTimer;
    private readonly InputInbox<QueuedInput> _played;
    private ScoreLoader? _loader;
    private static readonly TimeSpan CloseSaveLimit = TimeSpan.FromSeconds(3);
    private readonly PendingSaves _pendingSaves = new();
    private bool _closeSaving;
    private bool _closeAnyway;
    private bool _closeRequested;
    private Catalog? _catalog;
    private ScoreDocument? _score;
    private PracticeSession? _session;
    private TempoSession? _tempo;
    private int _nextClick;
    private int? _lastWrong;
    private int _receivedNotes;
    private bool _pausedForDemo;

    public MainWindow()
    {
        InitializeComponent();
        InitShell();
        InitPracticeScreen();
        AppWindow.Resize(new Windows.Graphics.SizeInt32(1400, 900));
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "PianoCoach.ico"));
        _demo = new DemoPlayer(
            async () => MidiInputService.FakePianoEnabled ? new SilentDemoOutput() : await SynthOutput.OpenAsync(),
            action => OnUi("Demo", action));
        _demo.ActionPlayed += OnDemoAction;
        _demo.Stopped += OnDemoStopped;
        Score.FollowChanged += (_, _) => FollowButton.Visibility = Score.Following ? Visibility.Collapsed : Visibility.Visible;
        _demo.Failed += ex => Show(InfoBarSeverity.Error, "Demo stopped", ex.Message);
        _ = _demo.WarmUp();
        // Input without a sound of its own (computer keyboard, on-screen keys) sounds here as it is played; a piano does not.
        _echo = new NoteEcho(async () => MidiInputService.FakePianoEnabled ? new SilentDemoOutput() : await SynthOutput.OpenAsync());
        _echo.Failed += ex => _log.Error("Note sound", ex);
        _ = _echo.WarmUp();
        _tempoTimer = DispatcherQueue.CreateTimer();
        _tempoTimer.Interval = TimeSpan.FromMilliseconds(10);
        _tempoTimer.Tick += (_, _) => _log.Guard("Tempo tick", OnTempoTick, ReportFailure);
        // A note's time is taken when it arrives (tempo mode grades timing). Input is handed out in arrival order
        // before time advances (timer, report, pause, start), so no window closes before a note that arrived in it.
        _played = new InputInbox<QueuedInput>(() => Now);
        _input.NoteReceived += (connection, n) =>
        {
            if (_input.ConnectedKeyboard is not null && _input.IsCurrent(connection))
            {
                if (n.IsPlayedNote)
                {
                    _echo.NoteOn(n.Pitch);
                }
                else
                {
                    _echo.NoteOff(n.Pitch);
                }
            }

            _played.Add(new QueuedInput(connection, n, n.Pitch));
            _log.Debug($"Input {connection}: {n.Kind} {NoteName(n.Pitch)} velocity {n.Velocity}");
            OnUi("Input", () => Advance());
        };
        _input.ConnectionLost += d => OnUi("Device lost", () => OnDeviceLost(d));
        Keyboard.NotePressed += pitch =>
        {
            _echo.NoteOn(pitch);
            _log.Debug($"On-screen key: {NoteName(pitch)}");
            _played.Add(new QueuedInput(-1, null, pitch));
            Advance();
        };
        Keyboard.NoteReleased += _echo.NoteOff;
        DrillKeyboard.NotePressed += pitch =>
        {
            _echo.NoteOn(pitch);
            _played.Add(new QueuedInput(-1, null, pitch));
            Advance();
        };
        DrillKeyboard.NoteReleased += pitch =>
        {
            _echo.NoteOff(pitch);
            OnDrillReleased(pitch);
        };
        _input.FakeScript = FakeScript;
        InitDrill();
        InitTakes();
        DeviceBox.ItemsSource = new[] { MidiInputService.ComputerKeyboardDevice };
        DeviceBox.SelectionChanged += (_, _) => UpdateConnectButton();
        UpdateConnectButton();
        Root.PreviewKeyDown += OnQuickFixKey;
        Root.PreviewKeyDown += (_, e) => OnKey(e, down: true);
        Root.PreviewKeyUp += (_, e) => OnKey(e, down: false);
        Root.GotFocus += (_, _) => UpdateIme();
        InitZoom();
        VisibilityChanged += (_, a) => _log.Guard("Visibility", () => OnWindowVisibility(a.Visible), ReportFailure);
        Activated += (_, a) =>
        {
            if (a.WindowActivationState == WindowActivationState.Deactivated)
            {
                _input.ConnectedKeyboard?.ReleaseAll(); // its key-up events go to another window now
                _echo.ReleaseAll();
            }
        };
        Closed += (_, e) =>
        {
            if (!_closeRequested)
            {
                // Closing ends the practice at this moment: input that arrived before it counts, nothing after it, and time
                // stops there (so the saves waited for below are everything there is to save).
                _closeRequested = true;
                _played.Close();
                _tempoTimer.Stop();
                Advance();
                CloseTakes(); // the take of a pass that ended is kept, and closing waits for it
                _takeTimer.Stop();
            }

            if (StoppedSave() is { } stopped)
            {
                _pendingSaves.Add(stopped);
            }

            if (!_closeAnyway && _pendingSaves.Any)
            {
                // Stopped practices are being saved (R4.4): the window stays until they are, or the player says to close anyway.
                e.Handled = true;
                if (!_closeSaving)
                {
                    _ = CloseAfterSaveAsync();
                }

                return;
            }

            LeaveQuickFixForAnotherScore();
            (_quickFixSound as IDisposable)?.Dispose();
            _echo.Dispose();
            _closed = true;
            _tempoTimer.Stop();
            StopWaitCountIn();
            _selection.Close();
            _demo.Dispose();
            _earPlayer?.Dispose();
            _input.Dispose();
            _metronome.Dispose();
            _loader?.Dispose();
            StopWatching();
            DisposeProfiles();
        };
        InitDisplay();
        SyncZoomDefaultBox();

        LoadScoreList();
        _ = StartProfilesAsync();
        _ = Task.Run(DeletePendingOmrFolders); // recognition folders a cancel could not remove last time
    }

    private long Now => _clock.ElapsedMilliseconds;

    private sealed record QueuedInput(int Connection, NoteMessage? Midi, int Pitch);

    /// <summary>
    /// Handles all input that has arrived, then returns the time practice may be advanced to. A note whose handling fails
    /// is logged and reported; the notes after it are still handled.
    /// </summary>
    private long Advance() => _played.Drain((time, input) => _log.Guard($"Note {input.Pitch}", () =>
    {
        if (input.Midi is { } note)
        {
            OnMidiNote(input.Connection, note, time);
        }
        else
        {
            RecordOn(input.Pitch, UntouchedVelocity, time);
            OnPlayed(input.Pitch, time);
        }
    }, ReportFailure));

    private readonly AppLog _log = AppLog.Current;

    /// <summary>Runs <paramref name="action"/> on the UI thread; if it fails, the failure is logged and shown, not fatal.</summary>
    private bool OnUi(string where, Action action) => DispatcherQueue.TryEnqueue(() => _log.Guard(where, action, ReportFailure));

    /// <summary>Shows a failure that was caught (and logged) so the player knows; the app goes on.</summary>
    internal void ReportFailure(string where, Exception error)
    {
        if (_closed)
        {
            return;
        }

        Show(InfoBarSeverity.Error, "Something went wrong",
            $"{error.Message} ({where}). Piano Coach keeps running; the details are in {_log.CurrentFile}.");
    }

    // ---- Score ----

    private void LoadScoreList()
    {
        var verovioDir = Path.Combine(AppContext.BaseDirectory, "verovio");
        try
        {
            VerovioToolkit.UseLibraryFrom(verovioDir);
            _loader = new ScoreLoader(new VerovioToolkit(Path.Combine(verovioDir, "data")));
        }
        catch (Exception e) when (e is DllNotFoundException or InvalidOperationException or EntryPointNotFoundException)
        {
            Show(InfoBarSeverity.Error, "Verovio is missing", $"verovio.dll was not found in {verovioDir}. Build it with native\\build-verovio.ps1.");
            return;
        }
        var dir = Path.Combine(AppContext.BaseDirectory, "Scores");
        try
        {
            _catalog = Catalog.Load(Path.Combine(AppContext.BaseDirectory, "Library", "catalog.json"));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException or System.Text.Json.JsonException)
        {
            Show(InfoBarSeverity.Error, "The song library could not be read", e.Message);
        }

        // Test mode first lists the bundled fixture scores that are not library pieces (the scale the UI test starts on).
        var catalogued = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        foreach (var piece in LibraryBrowse.Sort([.. _catalog?.Pieces ?? [], .. PrivatePieces()], LibrarySort.Level, _ => null))
        {
            var file = piece.Source == "private" ? piece.File : Path.Combine(dir, AppFileOf(piece));
            if (File.Exists(file))
            {
                catalogued.Add(Path.GetFileName(file));
                ScoreBox.Items.Add(new ScoreEntry(piece.Title.En, file, false, piece));
            }
        }

        if (MidiInputService.FakePianoEnabled || _catalog is null)
        {
            var extras = Directory.EnumerateFiles(dir, "*.musicxml").Where(f => !catalogued.Contains(Path.GetFileName(f))).Order().ToList();
            for (var i = 0; i < extras.Count; i++)
            {
                var name = Path.GetFileNameWithoutExtension(extras[i]);
                ScoreBox.Items.Insert(i, new ScoreEntry(name, extras[i], false, Piece.Imported("bundled:" + Path.GetFileName(extras[i]), name, extras[i])));
            }
        }

        if (ScoreBox.Items.Count > 0)
        {
            ScoreBox.SelectedIndex = 0;
        }

        SetImportEnabled(true);
        _ = AddImportedScoresAsync();
    }

    /// <summary>
    /// Saves every stopped practice not written yet before closing, waiting up to <see cref="CloseSaveLimit"/>; if one fails or is still
    /// waiting, asks whether to try again or close without it ("Practice not saved").
    /// </summary>
    private async Task CloseAfterSaveAsync()
    {
        _closeSaving = true;
        try
        {
            while (true)
            {
                ProgressText.Text = "Saving your practice…";
                var unsaved = await _pendingSaves.TryAllAsync(CloseSaveLimit);
                ProgressText.Text = "";
                if (unsaved.Count == 0)
                {
                    break;
                }

                foreach (var popup in Microsoft.UI.Xaml.Media.VisualTreeHelper.GetOpenPopupsForXamlRoot(Root.XamlRoot))
                {
                    if (popup.Child is ContentDialog open)
                    {
                        open.Hide(); // only one dialog can be shown
                    }
                }

                var dialog = new ContentDialog
                {
                    XamlRoot = Root.XamlRoot,
                    Title = "Practice not saved",
                    Content = new TextBlock
                    {
                        Text = (unsaved.Count > 1 ? $"{unsaved.Count} practices and drill sets"
                                : unsaved[0] is PendingDrillSave d ? $"This {TrackOf(d.Store)?.What ?? "drill"} set"
                                : unsaved[0] is PendingEarSave ? "This Play it back set"
                                : unsaved[0] is PendingTakeSave ? "This take" : "This practice")
                            + $" could not be saved to {string.Join(" and ", unsaved.Select(OwnerOf).Distinct())}'s history. "
                            + string.Join(" ", unsaved.Select(u => u.Error).Distinct()),
                        TextWrapping = TextWrapping.Wrap,
                    },
                    PrimaryButtonText = "Retry",
                    CloseButtonText = "Close anyway",
                    DefaultButton = ContentDialogButton.Primary,
                };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(dialog, "PracticeNotSaved");
                if (await dialog.ShowAsync() != ContentDialogResult.Primary)
                {
                    _closeAnyway = true; // the only way to close without these saves
                    break;
                }
            }
        }
        finally
        {
            _closeSaving = false;
        }

        Close(); // closes now unless something new is waiting to be saved
    }
    /// <summary>
    /// A score in the picker: a library piece bundled with the app, or imported by the user into <see cref="ImportedScoresDir"/>
    /// (a piece with no level: "未分级 Unrated" in the Library). <see cref="Title"/> is the English title.
    /// </summary>
    private sealed record ScoreEntry(string Title, string Path, bool Imported, Piece Piece)
    {
        /// <summary>
        /// An imported score with the titles, composer, level and tags given on import (<see cref="ScoreMeta"/>), if any,
        /// and the key, metre, tempo, measures and length read from the file (<paramref name="facts"/>).
        /// </summary>
        public static ScoreEntry Import(string path, ScoreMeta? meta, ScoreFacts facts)
        {
            var name = System.IO.Path.GetFileNameWithoutExtension(path);
            var composer = meta?.Composer ?? new BilingualTitle("", facts.Composer);
            var details = new ImportedDetails(composer.Zh.Trim(), composer.En.Trim(), facts.Key, facts.Metre, facts.Tempo, facts.Measures, facts.DurationSeconds);
            var piece = Piece.Imported("imported:" + System.IO.Path.GetFileName(path), name, path,
                meta?.Title.Zh.Trim() ?? "", meta?.Title.En.Trim() ?? "", meta?.Level, meta?.Tags, details);
            var t = piece.Title;
            return new(t.Zh != t.En ? $"{t.Zh} · {t.En}" : t.En, path, true, piece);
        }

        public string? Attribution => Piece.Attribution is { Length: > 0 } a ? a : null;

        /// <summary>Both titles when they differ ("Jasmine Flower · 茉莉花"); an imported score's <see cref="Title"/> has both already.</summary>
        public string Both => !Imported && Piece.Title.Zh is { Length: > 0 } zh && zh != Title ? $"{Title} · {zh}" : Title;

        /// <summary>An imported score shows its titles as given on import, Chinese first ("小星星 · Twinkle (imported)").</summary>
        public override string ToString() => Imported ? $"{Title} (imported)" : Both;
    }

    /// <summary>
    /// Pieces from a local checkout of the private lingshf/scores repo (<see cref="PrivateLibrary"/>): the folder in
    /// PIANOCOACH_PRIVATE_SCORES, else a "scores" checkout beside the one the app runs from (not in test mode).
    /// </summary>
    private IReadOnlyList<Piece> PrivatePieces()
    {
        var root = PrivateLibrary.Find(Environment.GetEnvironmentVariable(PrivateLibrary.Variable),
            MidiInputService.FakePianoEnabled ? null : AppContext.BaseDirectory);
        if (root is null || _catalog is null)
        {
            return [];
        }

        try
        {
            return PrivateLibrary.Load(root, _catalog);
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or InvalidDataException)
        {
            Show(InfoBarSeverity.Warning, "Your private scores were not added", $"{root}: {e.Message}");
            return [];
        }
    }

    /// <summary>The file name a catalog piece is bundled under: its own, except the full Für Elise (the easy one has its name).</summary>
    private static string AppFileOf(Piece piece) =>
        ThirdPartyNotices.BundledScores.FirstOrDefault(b => "complex/scores/" + b.Fixture == piece.File)?.File ?? Path.GetFileName(piece.File);

    /// <summary>Imported scores come after the test-only extras and before the library pieces, in the order they were added.</summary>
    private void AddImported(ScoreEntry entry) =>
        ScoreBox.Items.Insert(Scores.TakeWhile(s => s.Imported || s.Piece.Level is null).Count(), entry);

    /// <summary><see cref="DataDir"/>\Scores; in test mode (fake piano) PIANOCOACH_SCORES_DIR can point it at a scratch folder.</summary>
    private static string ImportedScoresDir { get; } =
        MidiInputService.FakePianoEnabled && Environment.GetEnvironmentVariable("PIANOCOACH_SCORES_DIR") is { Length: > 0 } dir
            ? dir
            : Path.Combine(DataDir, "Scores");

    private async Task AddImportedScoresAsync()
    {
        try
        {
            var files = await Task.Run(() =>
            {
                ScoreImport.Sweep(ImportedScoresDir);
                return Directory.Exists(ImportedScoresDir)
                    ? Directory.EnumerateFiles(ImportedScoresDir, "*." + ScoreImport.Extension).Order(StringComparer.OrdinalIgnoreCase)
                        .Select(f => (File: f, Meta: ScoreMeta.Load(f), Facts: FactsOf(f))).ToList()
                    : [];
            });
            foreach (var (file, meta, facts) in files)
            {
                AddImported(ScoreEntry.Import(file, meta, facts));
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            Show(InfoBarSeverity.Warning, "Could not list your imported scores", e.Message);
        }
    }

    /// <summary>The library details of a stored score; none if it cannot be read (it then shows no key, metre or length).</summary>
    private static ScoreFacts FactsOf(string path)
    {
        try
        {
            return ScoreFacts.Read(File.ReadAllText(path));
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException)
        {
            return ScoreFacts.None;
        }
    }

    private async void OnImport(object sender, RoutedEventArgs e)
    {
        if (_loader is null)
        {
            return;
        }

        var picker = new FileOpenPicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary };
        foreach (var type in new[] { ".musicxml", ".xml", ".mxl" })
        {
            picker.FileTypeFilter.Add(type);
        }

        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
        var file = await picker.PickSingleFileAsync();
        if (file is null)
        {
            return;
        }

        SetImportEnabled(false);
        try
        {
            var text = await Task.Run(async () =>
            {
                using var stream = await file.OpenStreamForReadAsync();
                return ScoreImport.MusicXml(ScoreImport.ReadBounded(stream));
            });

            // Check that Verovio can read it and that it has notes to practise before keeping a copy.
            var check = await _loader.LoadAsync(text);
            if (!check.Timeline.ExpectedEvents(Hands.Both).Any())
            {
                throw new FormatException("The score has no notes to practise.");
            }

            // Like a recognised score: the titles, composer, level and tags, prefilled from the file (docs/ux.md).
            var facts = await Task.Run(() => ScoreFacts.Read(text));
            var form = new ImportForm(facts.Title.Length > 0 ? facts.Title : Path.GetFileNameWithoutExtension(file.Name), facts.Composer);
            var panel = new StackPanel { Spacing = 10, Width = 520 };
            panel.Children.Add(new TextBlock { Text = ImportFactsText(facts), TextWrapping = TextWrapping.Wrap, Opacity = 0.8 });
            form.AddTo(panel);
            var add = new ContentDialog
            {
                XamlRoot = Content.XamlRoot,
                RequestedTheme = Root.RequestedTheme,
                Title = "Add score",
                Content = new ScrollViewer { Content = panel, MaxHeight = 560 },
                PrimaryButtonText = "Add to my scores",
                CloseButtonText = "Cancel",
                DefaultButton = ContentDialogButton.Primary,
            };
            if (await add.ShowAsync() != ContentDialogResult.Primary)
            {
                return;
            }

            var meta = form.Meta("musicxml");
            var path = await Task.Run(() =>
            {
                return ScoreImport.Store(ImportedScoresDir, file.Name, text, meta);
            });
            var entry = ScoreEntry.Import(path, meta, facts);
            AddImported(entry);
            ScoreBox.SelectedItem = entry;
            Show(InfoBarSeverity.Success, "Score imported", $"\"{file.Name}\" is now in the score list.");
        }
        catch (Exception ex) when (ex is ScoreImportException or FormatException or IOException or UnauthorizedAccessException or ObjectDisposedException)
        {
            Show(InfoBarSeverity.Error, $"Could not import \"{file.Name}\"", ex.Message);
        }
        finally
        {
            SetImportEnabled(true);
        }
    }

    private async void OnDeleteScore(object sender, RoutedEventArgs e) => await DeleteScoreAsync();

    /// <summary>Deletes the selected imported score after asking; true when it was deleted.</summary>
    private async Task<bool> DeleteScoreAsync()
    {
        if (ScoreBox.SelectedItem is not ScoreEntry { Imported: true } entry)
        {
            return false;
        }

        var confirm = new ContentDialog
        {
            XamlRoot = Content.XamlRoot,
            RequestedTheme = Root.RequestedTheme,
            Title = $"Delete \"{entry.Title}\"?",
            Content = "This removes your imported copy and its practice history from Piano Coach. The original file is not touched.",
            PrimaryButtonText = "Delete",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await confirm.ShowAsync() != ContentDialogResult.Primary)
        {
            return false;
        }

        try
        {
            await Task.Run(() =>
            {
                File.Delete(entry.Path);
                File.Delete(ScoreMeta.PathFor(entry.Path));
            });
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            Show(InfoBarSeverity.Error, $"Could not delete \"{entry.Title}\"", ex.Message);
            return false;
        }

        ScoreBox.Items.Remove(entry);
        ForgetFingering(entry.Piece.Id);
        foreach (var p in _profileList)
        {
            _ = ChangeHistoryAsync(Store(p), list => PracticeHistory.RemoveScore(list, ScoreIdOf(entry)), $"Could not remove the history of \"{entry.Title}\"");
        }

        if (ScoreBox.SelectedItem is null && ScoreBox.Items.Count > 0)
        {
            ScoreBox.SelectedIndex = 0;
        }

        return true;
    }

    private async void OnScoreChanged(object sender, SelectionChangedEventArgs e)
    {
        var entry = ScoreBox.SelectedItem as ScoreEntry;
        DeleteScoreItem.IsEnabled = QuickFixItem.IsEnabled = EditMuseScoreItem.IsEnabled = FixAudiverisItem.IsEnabled = SaveScoreAsItem.IsEnabled = entry?.Imported == true;
        ToolTipService.SetToolTip(ScoreBox, entry?.ToString()); // the picker is narrower than long titles
        if (_loader is not { } loader || entry is null)
        {
            return;
        }

        if (!Equals(entry, _selection.CurrentKey))
        {
            LeaveQuickFixForAnotherScore();
            if (_demo.Active)
            {
                _demoStoppedBy = $"score change to {entry.Title}";
            }
            _demo.Stop();
        }

        // The current score and its practice stay as they are until the new one has loaded; input and settings wait.
        _log.Info($"Loading score \"{entry.Title}\" from {(IsScale(entry) ? "the scale generator" : entry.Path)}");
        try
        {
            var select = _selection.SelectAsync(entry, async () =>
            {
                var xml = await Task.Run(() => ScaleXml(entry) ?? (entry.Piece.Source == "private"
                    ? ScoreImport.MusicXml(File.ReadAllBytes(entry.Path)) : File.ReadAllText(entry.Path)));
                var doc = await LoadWithFingeringAsync(loader, entry, xml);
                if (SlowLoad(entry)) { await Task.Delay(5000); }
                return doc.Timeline.ExpectedEvents(Hands.Both).Any() ? doc : throw new FormatException("The score has no notes to practise.");
            });
            SetLoading(_selection.Loading);
            if (await select == SelectOutcome.Loaded)
            {
                _log.Info($"Loaded score \"{entry.Title}\"");
                CommitScore(_selection.Current!);
                WatchSelected();
                var listen = Equals(_pendingListen, entry);
                _pendingListen = null;
                if (listen && _screen == Screen.Practice && !_demo.Active)
                {
                    OnDemo(DemoListen, new RoutedEventArgs());
                }
            }
        }
        catch (Exception ex) when (ex is FormatException or IOException or UnauthorizedAccessException or ObjectDisposedException or ScoreImportException)
        {
            Show(InfoBarSeverity.Error, $"Could not load \"{entry.Title}\"", ex.Message);
            ScoreBox.SelectedItem = _selection.CurrentKey; // back to the score that is still loaded
        }
        finally
        {
            SetLoading(_selection.Loading);
        }
    }

    /// <param name="place">Where the user was, kept when the same score reloads after an outside edit; null starts at the top.</param>
    private void CommitScore(ScoreDocument score, PracticePlace? place = null)
    {
        var loader = _loader!;
        _score = score;
        UseFingeringOf(score);
        Score.SetPages(_score.Pages, width => loader.RenderAsync(score.MusicXml, width, score.Timeline.MeasureIds));
        RefreshPreview();
        var attribution = (_selection.CurrentKey as ScoreEntry)?.Attribution;
        ScoreAttribution.Text = attribution ?? "";
        ScoreAttribution.Visibility = attribution is null ? Visibility.Collapsed : Visibility.Visible;
        var all = _score.Timeline.ExpectedEvents(Hands.Both);
        var last = all.Max(ev => ev.Measure);
        var first = Math.Min(1, all.Min(ev => ev.Measure)); // a pickup is measure 0 (R10.7 may start a section there)
        var times = all.Max(ev => ev.Occurrence);
        _batchSettings = true; // the new piece's ranges are not the user's changes
        try
        {
            FromBox.Minimum = ToBox.Minimum = first;
            FromBox.Maximum = ToBox.Maximum = last;
            ToBox.Value = last;
            FromBox.Value = 1;
            FromPassBox.Maximum = times;
            FromPassBox.Value = 1;
            _fromPassNeeded = times > 1;
            FromPassBox.Visibility = _fromPassNeeded ? Visibility.Visible : Visibility.Collapsed;
            if (place?.Clamp(last, times) is { } kept)
            {
                SectionCheck.IsChecked = kept.Section;
                FromBox.Value = kept.From;
                ToBox.Value = kept.To;
                FromPassBox.Value = kept.FromPass;
                Score.KeepScroll(kept.ScrollOffset, kept.Following);
            }
        }
        finally
        {
            _batchSettings = false;
        }

        if (place is null)
        {
            ApplyPieceSettings(); // R10.8, R14.7: the piece opens with this profile's settings for it
        }

        NewSession();
        RefreshRecordsHotspots();
    }

    /// <summary>In test mode PIANOCOACH_SLOW_LOAD holds the load of a score whose file name contains it for 5 s (E2E: settings during a load).</summary>
    private static bool SlowLoad(ScoreEntry entry) =>
        MidiInputService.FakePianoEnabled && Environment.GetEnvironmentVariable("PIANOCOACH_SLOW_LOAD") is { Length: > 0 } part
        && Path.GetFileName(entry.Path).Contains(part, StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// While another score loads, notes are not graded and practice settings cannot change: the loaded piece's own settings
    /// (W33) replace the card, so an edit now would be lost.
    /// </summary>
    private void SetLoading(bool loading)
    {
        foreach (var control in new Control[] { HandsBox, SectionCheck, FromBox, FromPassBox, ToBox, GoalBox, RestartButton, DemoButton, ModeBox, TempoBox,
            MetronomeCheck, RhythmCheck, LadderCheck, ChunksCheck, HandsInTurnCheck })
        {
            control.IsEnabled = !loading;
        }

        PauseButton.IsEnabled = !loading && !_demo.Active;
        StartButton.IsEnabled = !loading && !_demo.Active && _tempo is { Started: false };
        if (loading)
        {
            ProgressText.Text = $"Loading {(_selection.PendingKey as ScoreEntry)?.Title}…";
            SyncFakeGate();
        }
        else
        {
            Refresh();
        }
    }
    // ---- Practice ----

    /// <summary>The hands practised: both while hands in turn is on (R13.2), otherwise the hands choice.</summary>
    private Hands SelectedHands => HandsInTurnOn ? Hands.Both : HandsBox.SelectedIndex switch { 1 => Hands.Right, 2 => Hands.Left, _ => Hands.Both };

    /// <summary>Hands in turn (R13) applies in wait mode only.</summary>
    private bool HandsInTurnOn => !TempoMode && HandsInTurnCheck.IsChecked == true;

    /// <summary>R13: hands in turn and practise in chunks are never on together; turning one on turns the other off.</summary>
    private void OnPractiseKindClick(object sender, RoutedEventArgs e)
    {
        var other = ReferenceEquals(sender, ChunksCheck) ? HandsInTurnCheck : ChunksCheck;
        if (sender is CheckBox { IsChecked: true })
        {
            other.IsChecked = false;
        }

        SyncHandsInTurn();
        OnSettingsChanged(sender, e);
    }

    private void SyncHandsInTurn()
    {
        HandsInTurnCheck.Visibility = ChunksCheck.Visibility;
        HandsBox.Visibility = HandsInTurnOn ? Visibility.Collapsed : Visibility.Visible;
        HandsInTurnBox.Visibility = HandsInTurnOn ? Visibility.Visible : Visibility.Collapsed;
    }

    private void OnSettingsChanged(object sender, object e)
    {
        if (_selection.Loading || _batchSettings)
        {
            return;
        }

        var rhythmOff = TurnOffRhythmFor(sender);
        RememberPieceSettings();
        if (rhythmOff)
        {
            NewSession(); // P6: leaving rhythm starts again even mid-run, like the Rhythm only toggle
            return;
        }

        // R12.6, R13.5: a chunked or hands-in-turn session keeps its goal; a change waits for the next start like any other setting.
        if (ReferenceEquals(sender, GoalBox) && _session is { Finished: false, ChunkSteps: null, HandStages: null } && !_pendingSetup)
        {
            // The goal is checked when a pass ends, so it changes without losing the pass in progress.
            _session.SetGoal(double.IsNaN(GoalBox.Value) ? PracticeSession.DefaultGoal : (int)GoalBox.Value);
            if (_setup is not null)
            {
                _setup = _setup with { Goal = _session.Goal };
            }

            Refresh();
        }
        else if (MidPass)
        {
            _pendingSetup = true; // docs/ux.md: changes apply to the next pass; the current one keeps its place
            Refresh();
        }
        else
        {
            NewSession();
        }
    }

    /// <summary>A pass (or tempo run) has started and not ended: setting changes wait for the next pass.</summary>
    private bool MidPass =>
        _session is { PassStarted: true }
        || _tempo is { Started: true, Finished: false };

    private const string NothingToPractice = "Nothing to practice";

    /// <summary>The section chosen in the settings, or null for the whole piece.</summary>
    private Section? ChosenSection() =>
        SectionCheck.IsChecked == true && !double.IsNaN(FromBox.Value) && !double.IsNaN(ToBox.Value)
            ? new Section((int)FromBox.Value, (int)ToBox.Value, double.IsNaN(FromPassBox.Value) ? 1 : (int)FromPassBox.Value)
            : null;

    private static PracticeEvent ToPractice(ExpectedEvent ev) =>
        new(ev.Measure, ev.Beat, ev.Pitches, ev.Quarter, ev.Occurrence, ev.Graces, ev.Ornaments, ev.Arpeggio);

    /// <summary>"measure 5", or "measure 5 (2nd time)" when repeats play it again (R8).</summary>
    internal static string MeasureLabel(PracticeEvent e) =>
        e.Occurrence <= 1 ? $"measure {e.Measure}" : $"measure {e.Measure} ({Ordinal(e.Occurrence)} time)";

    private static string Ordinal(int n) => n + ((n % 100) is 11 or 12 or 13 ? "th" : (n % 10) switch { 1 => "st", 2 => "nd", 3 => "rd", _ => "th" });

    private bool TempoMode => ModeBox.SelectedIndex == 1;

    private void NewSession()
    {
        if (_score is null)
        {
            return;
        }

        _tempoTimer.Stop();
        StopWaitCountIn();
        Advance(); // input that arrived before the change belongs to the old practice
        SaveStoppedSession();
        CloseTakes();
        _session = null;
        _tempo = null;
        ClearLadder();
        _pendingSetup = false;
        _drawn.Clear();
        _takeIndex.Clear();
        _rhythmRun = RhythmOn;
        var drawn = _score.Timeline.ExpectedEvents(SelectedHands);
        IReadOnlyList<PracticeEvent> practice = [.. drawn.Select(ToPractice)];
        if (_rhythmRun)
        {
            practice = Rhythm.Events(practice);
        }

        var events = new List<PracticeEvent>();
        foreach (var (ev, pe) in drawn.Zip(practice))
        {
            _drawn[pe] = ev;
            _takeIndex[pe] = events.Count;
            events.Add(pe);
        }
        var section = ChosenSection();
        var goal = double.IsNaN(GoalBox.Value) ? PracticeSession.DefaultGoal : (int)GoalBox.Value;
        RememberSetup(section, goal);
        ReadClickTrack();
        Score.ResumeFollow(jump: false); // R8.11: a new (section) practice jumps to its start
        try
        {
            if (TempoMode)
            {
                var percent = double.IsNaN(TempoBox.Value) ? 100 : (int)Math.Round(TempoBox.Value);
                // R14.2: one bar of the section's first played measure (the next one after a pickup), at least 2 beats.
                var countIn = CountInBeats(section is null ? events : section.Select(events));
                TempoPoint[] map = [.. _score.Timeline.TempoMap.Select(t => new TempoPoint(t.Quarter, t.Bpm))];
                var bpm = _score.Timeline.Tempo;
                _tempo = LadderOn
                    ? StartLadder(percent, p => new TempoSession(events, section, bpm, p, countIn, map, minPercent: 1))
                    : new TempoSession(events, section, bpm, percent, countIn, map);
            }
            else if (HandsInTurnOn)
            {
                _session = PracticeSession.InTurn(events, HandEvents(Hands.Right), HandEvents(Hands.Left), section, goal);
            }
            else
            {
                _session = new PracticeSession(events, section, goal, chunked: ChunksCheck.IsChecked == true);
            }

            if (Notice.Title == NothingToPractice)
            {
                Notice.IsOpen = false;
            }

            _log.Info($"Practice started: {(_selection.CurrentKey as ScoreEntry)?.Title ?? "score"}, {(_rhythmRun ? "rhythm" : TempoMode ? "tempo" : HandsInTurnOn ? "hands in turn" : "wait")} mode, hands {SelectedHands}, "
                + $"{(section is null ? "whole piece" : $"measures {section.From}–{section.To}")}, input {_connectedDevice?.ToString() ?? "on-screen keyboard"}");
        }
        catch (ArgumentException ex)
        {
            Show(InfoBarSeverity.Warning, NothingToPractice, ex.Message);
        }

        GoalBox.Visibility = ChunksCheck.Visibility = TempoMode ? Visibility.Collapsed : Visibility.Visible;
        SyncHandsInTurn();
        SyncTempoBox();
        SyncLadderVisibility();
        ResetPracticeView();
    }

    private void OnRestart(object sender, RoutedEventArgs e)
    {
        if (_tempo is not null || _pendingSetup)
        {
            NewSession(); // a tempo run is played once; restarting sets up a new one
            return;
        }

        Advance();
        SaveStoppedSession();
        CloseTakes();
        _session?.Restart();
        _historySaved = false;
        ResetPracticeView();
    }

    private void ResetPracticeView()
    {
        _takeRun++;
        _reportTake = null;
        TintHotspots([]); // R10.6: the tint clears when practice starts
        _lastWrong = null;
        _pausedForDemo = false;
        _nextClick = 0;
        _metronome.ResetCount();
        PauseButton.IsChecked = false;
        LastResultText.Text = _tempo is null ? "" : "Press Start, then play along after the count-in.";
        _reportDismissed = false;
        _pausedForLoss = false;
        ReportStars.Visibility = Visibility.Collapsed;
        HoldForDemo();
        HoldForSettings();
        Refresh();
        StartWaitCountIn(); // R14.5: before the first pass and after a restart
    }

    private bool HasPractice => _session is not null || _tempo is not null;

    private bool PracticePaused => _session?.Paused ?? _tempo?.Paused ?? false;

    /// <param name="why">What paused it, for the log: a pause nobody asked for is the first thing to look for in a stall.</param>
    private void PausePractice(string why)
    {
        var was = PracticePaused;
        var time = Advance();
        _session?.Pause(time);
        _tempo?.Pause(time);
        if (!was && PracticePaused)
        {
            _log.Info($"Practice paused: {why}");
        }

        SyncFakeGate();
    }

    private void ResumePractice(string why)
    {
        var was = PracticePaused;
        var time = Advance();
        _session?.Resume(time);
        _tempo?.Resume(time);
        if (was && !PracticePaused)
        {
            _log.Info($"Practice resumed: {why}");
        }

        SyncFakeGate();
    }

    private volatile bool _fakeMayPlay;

    /// <summary>Whether the practice takes notes now, for the fake piano's gate (read on its worker).</summary>
    private void SyncFakeGate() => _fakeMayPlay = HasPractice && !PracticePaused && !_selection.Loading;

    /// <summary>
    /// The fake piano's gate in wait mode: it presses a key only while the practice takes notes, so a pause (Space, the
    /// settings, a demo) holds the piano instead of letting its open-loop script run ahead of the cursor.
    /// </summary>
    private async Task FakeGate(CancellationToken token)
    {
        while (!_fakeMayPlay)
        {
            await Task.Delay(50, token).ConfigureAwait(false);
        }
    }

    /// <summary>While a demo is starting or playing, practice ignores notes and its active time (or song time) does not run.</summary>
    private void HoldForDemo()
    {
        if (_demo.Active && HasPractice && !PracticePaused)
        {
            PausePractice("demo");
            _pausedForDemo = true;
        }
        PauseButton.IsEnabled = !_demo.Active;
        StartButton.IsEnabled = !_demo.Active && _tempo is { Started: false };
    }

    private void ReleaseFromDemo()
    {
        if (_pausedForDemo && _settingsOpen)
        {
            // The settings are still open: practice stays paused until they close.
            _pausedForSettings = true;
            PauseButton.IsChecked = true;
        }
        else if (_pausedForDemo)
        {
            ResumePractice("demo ended");
        }

        _pausedForDemo = false;
        PauseButton.IsEnabled = true;
        StartButton.IsEnabled = _tempo is { Started: false };
    }

    private void OnPause(object sender, RoutedEventArgs e)
    {
        if (!HasPractice)
        {
            return;
        }

        var how = ReferenceEquals(sender, PauseButton) ? "Pause button" : "Space key";
        if (PauseButton.IsChecked == true)
        {
            PausePractice(how);
        }
        else
        {
            ResumePractice(how);
        }

        PauseButton.IsChecked = PracticePaused;
        _pausedForSettings = _pausedForLoss = false;
        Refresh();
    }

    private void OnMidiNote(int connection, NoteMessage note, long time)
    {
        if (!_input.IsCurrent(connection))
        {
            return; // R2.3: queued from a connection that was closed, switched or lost
        }
        Keyboard.SetDown(note.Pitch, note.IsPlayedNote);
        DrillKeyboard.SetDown(note.Pitch, note.IsPlayedNote);
        if (!note.IsPlayedNote)
        {
            _takes.NoteOff(time, note.Pitch);
            OnDrillReleased(note.Pitch);
        }
        else
        {
            RecordOn(note.Pitch, note.Velocity, time);
        }

        if (note.IsPlayedNote)
        {
            _receivedNotes++;
            MidiActivity.Text = $"Receiving: {_receivedNotes} note{(_receivedNotes == 1 ? "" : "s")}, last {NoteName(note.Pitch)} (velocity {note.Velocity})"
                + (_input.ConnectedKeyboard is not null ? $" · sounded on this PC: {_echo.Sounded}" : "");
            OnPlayed(note.Pitch, time);
        }
    }

    /// <summary>One played note from the piano or the on-screen keyboard at <paramref name="time"/>: the same path for both (D1).</summary>
    private void OnPlayed(int pitch, long time)
    {
        if (_screen == Screen.Drill)
        {
            if (_playItBack)
            {
                OnEarPlayed(pitch, time);
            }
            else
            {
                OnDrillPlayed(pitch, time);
            }

            return;
        }

        if (_demo.Active || _selection.Loading)
        {
            return;
        }

        if (_tempo is not null)
        {
            OnTempoPlayed(_tempo, pitch, time);
            return;
        }

        if (_session is null)
        {
            return;
        }

        StopWaitCountIn(); // R14.5: a note ends the count-in and is graded as usual
        var stepNow = _session.Step;
        var stageNow = _session.Stage;
        var step = stepNow?.Step;
        var stage = stageNow?.Stage;
        var before = _session.Finished ? null : _session.CurrentEvent;
        var result = _session.Play(pitch, time);
        RecordWaitResult(_session, before, stepNow, stageNow, result, time);
        _lastWrong = result == GradeResult.Wrong ? pitch : null;
        LastResultText.Text = result switch
        {
            GradeResult.Wrong => $"Wrong note: {NoteName(pitch)}",
            // R12.7: moving on to the next chunk step is quiet: no banner, no sound.
            GradeResult.PassCompleted when _session.Step is { } s => s.Step != step ? $"Pass done. Next: {ChunkMeasures(s)}." : "Pass done. Back to the start of the chunk.",
            // R13.6: moving on to the next hands stage is quiet too.
            GradeResult.PassCompleted when _session.Stage is { } s && s.Stage != stage => $"Pass done. Next: {StageName(s).ToLowerInvariant()}.",
            GradeResult.PassCompleted => "Pass done. Back to the start of the section.",
            GradeResult.GoalReached => $"Goal reached: {_session.Goal} clean passes in a row!",
            GradeResult.PassLimitReached => $"Stopped after {PracticeSession.PassLimit} passes.",
            GradeResult.Ignored => _session.Paused ? "Paused." : LastResultText.Text,
            _ => "",
        };
        if (result is GradeResult.PassCompleted && _pendingSetup)
        {
            NewSession();
            LastResultText.Text = "Pass done. The new settings start now.";
            return;
        }

        if (result is GradeResult.GoalReached)
        {
            Show(InfoBarSeverity.Success, "Goal reached", LastResultText.Text);
        }

        if (_session.Finished)
        {
            SaveFinishedSession();
        }

        Refresh();
    }

    private void Refresh()
    {
        SyncFakeGate();
        RefreshPractice();
        RefreshPracticeChrome();
    }

    private void RefreshPractice()
    {
        UpdateHighlights();
        TempoInfo.Text = "";
        if (_tempo is { } tempo)
        {
            RefreshTempo(tempo);
            return;
        }

        if (_session is null)
        {
            ProgressText.Text = "";
            ReportText.Text = "";
            return;
        }

        RefreshWaitClicks();
        var cur = _session.Finished ? null : _session.CurrentEvent;
        ProgressText.Text = (_session.Step is { } step ? $"Chunk {step.Step} of {_session.ChunkSteps!.Count} · {ChunkMeasures(step)} · " : "") +
            (_session is { Stage: { } stage, HandStages.Count: > 1 } ? $"{StageName(stage)} · {stage.Stage} of {_session.HandStages!.Count} · " : "") +
            (cur is null ? $"Finished · clean streak {_session.Streak}/{_session.Needed}" : $"Pass {_session.StepPass} in progress · clean streak {_session.Streak}/{_session.Needed}") +
            (cur is null ? "" : $" · {MeasureLabel(cur)}, beat {cur.Beat:0.##}: {string.Join(" ", cur.Pitches.Select(NoteName))}") +
            (_session.Paused ? " · paused" : "");
        ReportText.Text = FormatReport(_session.Report(Now));
    }

    /// <summary>R13.6: "Right hand", "Left hand" or "Both hands".</summary>
    private static string StageName(HandStage stage) =>
        stage.Hands switch { HandsInTurn.Right => "Right hand", HandsInTurn.Left => "Left hand", _ => "Both hands" };

    /// <summary>The expected events of one hand, drawn like the practised ones (R13.1).</summary>
    private List<PracticeEvent> HandEvents(Hands hands)
    {
        var events = new List<PracticeEvent>();
        foreach (var ev in _score!.Timeline.ExpectedEvents(hands))
        {
            var pe = ToPractice(ev);
            _drawn[pe] = ev;
            _takeIndex[pe] = events.Count;
            events.Add(pe);
        }

        return events;
    }

    /// <summary>R12.7: "m. 1–4", the written measures of the step's first and last event.</summary>
    private static string ChunkMeasures(ChunkStep step) => step.From == step.To ? $"m. {step.From}" : $"m. {step.From}–{step.To}";

    private void UpdateHighlights()
    {
        if (_quickFix is not null)
        {
            QuickFixHighlights();
            return;
        }

        var notes = new Dictionary<string, Color>();
        var keys = new Dictionary<int, Color>();
        string? follow = null;
        if (_demo.Active)
        {
            foreach (var id in _demoNotes)
            {
                notes[id] = DemoColor;
            }

            foreach (var p in _demoPitches)
            {
                keys[p] = DemoColor;
            }

            follow = _demoFollowId;
        }
        else if (_session is { Finished: false } s)
        {
            follow = HighlightEvent(s.CurrentEvent, s.MatchedPitches, notes, keys);
        }
        else if (_tempo is { Finished: false, NextEvent: >= 0 and var next } tempo)
        {
            follow = HighlightEvent(tempo.Events[next], [.. tempo.MatchedPitches(next)], notes, keys);
        }
        Score.SetColors(notes);
        Score.Follow(follow);
        Keyboard.SetColors(keys);
    }

    /// <summary>Colors <paramref name="current"/> and returns a drawn note id to follow (R8.11), if any.</summary>
    private string? HighlightEvent(PracticeEvent current, IReadOnlyCollection<int> matched, Dictionary<string, Color> notes, Dictionary<int, Color> keys)
    {
        var ev = _drawn[current];
        foreach (var id in ev.NoteIds)
        {
            notes[id] = CurrentColor;
        }

        // P6: a rhythm run takes any key, so no key is shown as expected.
        foreach (var p in _rhythmRun ? Enumerable.Empty<int>() : ev.Pitches)
        {
            keys[p] = matched.Contains(p) ? MatchedKey : ExpectedKey;
        }

        if (_lastWrong is { } w)
        {
            keys[w] = WrongKey;
        }

        return ev.NoteIds.Count > 0 ? ev.NoteIds[0] : null;
    }

    private static string FormatReport(PracticeReport r)
    {
        var sb = new StringBuilder();
        sb.AppendLine(CultureInfo.CurrentCulture, $"Events     {r.CompletedEvents} done, {r.FirstTryEvents} first try (of {r.TotalEvents} per pass)");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Accuracy   {r.Accuracy:P0}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Wrong      {r.WrongNoteCount}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Time       {Durations.Clock(r.ElapsedMs)}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Streak     {r.Streak}{(r.GoalReached ? " (goal reached)" : "")}");
        if (r.Passes.Count > 0)
        {
            sb.AppendLine(CultureInfo.CurrentCulture, $"Passes     {r.Passes.Count} finished, {r.Passes.Count(p => p.Clean)} clean");
            var shown = r.Passes.Select((p, i) => (Number: i + 1, Pass: p)).TakeLast(10);
            foreach (var (number, p) in shown)
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  pass {number}: {(p.Clean ? "clean" : $"{p.WrongNotes} wrong note{(p.WrongNotes == 1 ? "" : "s")}")}");
            }
        }

        if (r.MeasureErrors.Count > 0)
        {
            sb.AppendLine().AppendLine("Errors by measure");
            foreach (var m in r.MeasureErrors.OrderByDescending(m => m.Errors).ThenBy(m => m.Measure))
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  m{m.Measure,-4} {new string('■', Math.Min(m.Errors, 20))} {m.Errors}");
            }
        }
        if (r.WrongNotes.Count > 0)
        {
            sb.AppendLine().AppendLine("Last wrong notes");
            foreach (var w in r.WrongNotes.TakeLast(15).Reverse())
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  pass {w.Pass} m{w.Measure} b{w.Beat:0.##}: played {NoteName(w.Played)}, wanted {string.Join(" ", w.Expected.Select(NoteName))}");
            }
        }
        return sb.ToString();
    }

    private static readonly string[] Names = ["C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B"];

    // ---- Tempo mode (R6) ----

    private async void OnStart(object sender, RoutedEventArgs e)
    {
        if (_tempo is not { Started: false } tempo)
        {
            return;
        }

        StartButton.IsEnabled = false;
        if (await _metronome.OpenAsync() is { } problem)
        {
            Show(InfoBarSeverity.Warning, "Metronome", problem);
        }

        if (ReferenceEquals(tempo, _tempo) && !_demo.Active && !_selection.Loading)
        {
            StartTempo(tempo);
        }
        else
        {
            StartButton.IsEnabled = _tempo is { Started: false } && !_demo.Active;
        }
    }

    private void StartTempo(TempoSession tempo)
    {
        PlanTempoClicks(tempo);
        tempo.Start(Advance());
        Interlocked.Exchange(ref _lastTempoStart, tempo.StartedAt!.Value);
        StartTempoTake(tempo);
        StartButton.IsEnabled = false;
        LastResultText.Text = "Count-in…";
        _tempoTimer.Start();
        OnTempoTick();
    }

    /// <summary>Gives the count-in and metronome clicks due by song time (R14.3–R14.4) and closes missed windows.</summary>
    private void OnTempoTick()
    {
        var now = Advance();
        if (_tempo is not { Started: true } tempo || tempo.Finished)
        {
            _tempoTimer.Stop();
            return;
        }

        var song = tempo.SongTime(now);
        // Song time stands still while paused, so no click sounds then; a click held up by the UI thread is left out.
        var changed = GiveClicks(_clicks, ref _nextClick, song, tempo.BeatMs);

        var updated = tempo.Update(now);
        RecordTempoCursor(tempo, now);
        if (updated && tempo.LastGrade is { Grade: TempoGrade.Missed } missed)
        {
            _lastWrong = null;
            LastResultText.Text = $"Missed: measure {missed.Measure}, beat {missed.Beat:0.##}";
            changed = true;
        }

        if (tempo.Finished)
        {
            OnTempoFinished(tempo);
        }
        else if (changed)
        {
            Refresh();
        }
    }

    private void OnTempoPlayed(TempoSession tempo, int pitch, long time)
    {
        var result = tempo.Play(_rhythmRun ? Rhythm.Pitch : pitch, time); // P6: any key is a tap
        RecordTempoCursor(tempo, time);
        _lastWrong = result == TempoResult.Wrong && !_rhythmRun ? pitch : null;
        LastResultText.Text = result switch
        {
            TempoResult.Wrong when _rhythmRun => "Extra tap",
            TempoResult.Wrong => $"Wrong note: {NoteName(pitch)}",
            TempoResult.OnTime or TempoResult.Early or TempoResult.Late when tempo.LastGrade is { } g =>
                $"{GradeName(g.Grade)} ({g.OffsetMs:+0;-0;0} ms) · measure {g.Measure}, beat {g.Beat:0.##}",
            TempoResult.Ignored when !tempo.Started => "Press Start first.",
            TempoResult.Ignored when tempo.Paused => "Paused.",
            _ => LastResultText.Text,
        };
        if (tempo.Finished)
        {
            OnTempoFinished(tempo);
            return;
        }

        Refresh();
    }

    private void OnTempoFinished(TempoSession tempo)
    {
        _tempoTimer.Stop();
        if (!_rhythmRun)
        {
            EndTakePass(_played.Watermark, SelectedHands, tempo.Section, tempo.TempoPercent, tempo.Report(_played.Watermark).Accuracy);
        }
        if (_ladder is not null)
        {
            if (NextLadderPass(tempo))
            {
                Refresh();
                return;
            }
        }
        else
        {
            var t = tempo.Report(_played.Watermark).Timing;
            LastResultText.Text = $"Finished: {t.OnTime} on time, {t.Early} early, {t.Late} late, {t.Missed} missed.";
        }

        SaveFinishedSession();
        Refresh();
    }

    private void RefreshTempo(TempoSession tempo)
    {
        // Refresh runs while input is handed out, so it reports only up to the input watermark, never past queued input.
        var now = _played.Watermark;
        var song = tempo.SongTime(now);
        var countIn = tempo.CountInBeats * tempo.BeatMs;
        var state = !tempo.Started ? $"ready, press Start for a {tempo.CountInBeats}-beat count-in"
            : tempo.Finished ? "finished"
            : song < countIn ? $"count-in {Math.Max(CountInGiven, 1)}/{tempo.CountInBeats}"
            : "playing";
        var next = tempo.Finished ? -1 : tempo.NextEvent;
        ProgressText.Text = LadderProgress() + $"Tempo ♩ = {tempo.StartBpm * tempo.TempoPercent / 100:0.#} ({tempo.TempoPercent}% of {tempo.StartBpm:0.#}{(tempo.FollowsTempoMap ? ", follows the score's tempo changes" : "")}) · {state}" +
            (next < 0 ? "" : $" · next: {MeasureLabel(tempo.Events[next])}, beat {tempo.Events[next].Beat:0.##}: " +
                (_rhythmRun ? "tap" : string.Join(" ", tempo.Events[next].Pitches.Select(NoteName)))) +
            (tempo.Paused ? " · paused" : "");
        TempoInfo.Text = $"Count-in {tempo.CountInBeats} beats · metronome {(MetronomeCheck.IsChecked == true ? "on" : "off")} · " +
            $"{_metronome.Clicks} click{(_metronome.Clicks == 1 ? "" : "s")}{(MidiInputService.FakePianoEnabled ? " (silent in test mode)" : "")}";
        var report = tempo.Report(now);
        ReportText.Text = _ladder is { Finished: true } ladder ? FormatLadderReport(ladder)
            : _rhythmRun ? FormatRhythmReport(report) : FormatTempoReport(report);
        RefreshEvenness(tempo, report);
    }

    private static string GradeName(TempoGrade grade) => grade switch
    {
        TempoGrade.OnTime => "On time",
        TempoGrade.Early => "Early",
        TempoGrade.Late => "Late",
        _ => "Missed",
    };

    private static string FormatTempoReport(TempoReport r)
    {
        var sb = new StringBuilder();
        sb.AppendLine(CultureInfo.CurrentCulture, $"Events     {r.CompletedEvents} played, {r.FirstTryEvents} first try (of {r.TotalEvents})");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Accuracy   {r.Accuracy:P0}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Wrong      {r.WrongNoteCount}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Time       {Durations.Clock(r.ElapsedMs)}");
        var t = r.Timing;
        sb.AppendLine(CultureInfo.CurrentCulture, $"Timing     {t.OnTime} on time, {t.Early} early, {t.Late} late, {t.Missed} missed");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Offset     mean {t.MeanOffsetMs:+0;-0;0} ms, mean size {t.MeanAbsOffsetMs:0} ms");
        var off = r.Grades.Where(g => g.Grade != TempoGrade.OnTime).ToList();
        if (off.Count > 0)
        {
            sb.AppendLine().AppendLine("Not on time");
            foreach (var g in off.TakeLast(15))
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  m{g.Measure} b{g.Beat:0.##}: {GradeName(g.Grade).ToLowerInvariant()}{(g.OffsetMs is { } o ? $" {o:+0;-0;0} ms" : "")}");
            }
        }

        if (r.MeasureErrors.Count > 0)
        {
            sb.AppendLine().AppendLine("Errors by measure");
            foreach (var m in r.MeasureErrors.OrderByDescending(m => m.Errors).ThenBy(m => m.Measure))
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  m{m.Measure,-4} {new string('■', Math.Min(m.Errors, 20))} {m.Errors}");
            }
        }

        if (r.WrongNotes.Count > 0)
        {
            sb.AppendLine().AppendLine("Last wrong notes");
            foreach (var w in r.WrongNotes.TakeLast(15).Reverse())
            {
                sb.AppendLine(CultureInfo.CurrentCulture, $"  m{w.Measure} b{w.Beat:0.##}: played {NoteName(w.Played)}, wanted {string.Join(" ", w.Expected.Select(NoteName))}");
            }
        }

        return sb.ToString();
    }

    private static string NoteName(int pitch) => Names[pitch % 12] + (pitch / 12 - 1);

    // ---- Demo playback ----

    /// <summary>The sender of <see cref="OnDemo"/> for the D shortcut (for the log).</summary>
    private static readonly object DemoKey = new();

    /// <summary>The sender of <see cref="OnDemo"/> for Listen on the piece's page (for the log).</summary>
    private static readonly object DemoListen = new();

    private static string DemoSource(object sender) =>
        ReferenceEquals(sender, DemoKey) ? "D key" : ReferenceEquals(sender, DemoListen) ? "Listen" : "Demo button";

    private async void OnDemo(object sender, RoutedEventArgs e)
    {
        if (_demo.Active)
        {
            _log.Info($"Demo stopped: {DemoSource(sender)}");
            _demoStoppedBy = "Stop listening button";
            _demo.Stop();
            return;
        }
        if (_score is null)
        {
            return;
        }
        // Listen (P2, D8/R7): the selected hands of the chosen section, from the section's first to its last played
        // measure with a note of those hands, like the practice of it.
        (double FromMs, double ToMs)? span = null;
        if (ChosenSection() is { } section)
        {
            var events = section.Select([.. _score.Timeline.ExpectedEvents(SelectedHands).Select(ToPractice)]);
            span = events.Count == 0 ? null : _score.Timeline.PlayedSpanMs((events[0].Measure, events[0].Occurrence), (events[^1].Measure, events[^1].Occurrence));
            if (span is null)
            {
                Show(InfoBarSeverity.Warning, "Nothing to listen to", "The selected hands play no notes in this section.");
                return;
            }
        }
        var speed = SpeedBox.SelectedIndex switch { 0 => 0.5, 1 => 0.75, _ => 1.0 };
        // An exception escaping this async handler would end the app (WinUI fails fast), so a score the demo cannot
        // plan is reported and the app goes on.
        DemoPlan plan;
        try
        {
            plan = new DemoPlan(_score.Timeline.PerformancePlaybackNotes(), speed, SelectedHands, _score.Timeline.PerformanceMeasureMarks(), _score.Timeline.PerformancePedals(), span);
        }
        catch (Exception ex)
        {
            _log.Error("Demo plan", ex);
            ReportFailure("Demo", ex);
            return;
        }

        _demoTake = null;
        await PlayDemoAsync(plan, DemoSource(sender) + (span is { } s ? $", {s.FromMs:0}–{s.ToMs:0} ms" : ""), span is null ? "the piece" : "the section");
    }

    /// <summary>
    /// Plays <paramref name="plan"/> on the demo output (a demo, a take or Compare) while the practice waits; <paramref name="source"/>
    /// says in the log what started it.
    /// </summary>
    private async Task PlayDemoAsync(DemoPlan plan, string source, string what)
    {
        // With a piano connected the demo plays on it and nothing sounds on the PC; otherwise on the PC. A piano whose MIDI
        // in is unavailable or failed never leaves the demo silent: it plays on the PC, and the app says why (D8).
        var pianoOut = _input.ConnectedOut is { } o && o == _connectedOut ? o : null;
        if (pianoOut is null && _input.Connected is { } connected && (_input.ConnectedOutProblem ?? _connectedOutFault) is { } problem)
        {
            Show(InfoBarSeverity.Warning, "Demo plays on this PC",
                $"{connected} is connected, but {problem}. The demo plays on this PC instead; reconnect the piano to try again.");
        }

        _demoStoppedBy = "end";
        _demoPlayed = 0;
        _demoLengthMs = (int)Math.Round(plan.DurationMs);
        _demoStartedAt = Environment.TickCount64;
        if (_input.ConnectedFakePiano is { } piano)
        {
            _demoOutBefore = piano.Received.Count;
            MidiActivity.Text = "Demo-out: playing…";
        }
        _demoPiano = pianoOut is null ? null : _input.Connected;
        var where = _demoPiano is { } p ? $"on {p.Name}" : MidiInputService.FakePianoEnabled ? "on this PC (silent in test mode)" : "on this PC";
        // A demo pauses the practice; the log says what started it (an unasked-for demo looks like a stall).
        _log.Info($"Demo started: {source}");
        var start = _demo.StartAsync(plan, pianoOut is null ? null : new PianoDemoOutput(pianoOut));
        SetDemoLabel("Cancel listening", stop: true);
        // A demo closes the report; a take played from it comes back to it (Keep is decided after listening).
        _reportDismissed |= _demoTake is null;
        LastResultText.Text = "Starting to play… Practice waits until it stops.";
        HoldForDemo();
        Refresh();
        try
        {
            if (await start && _demo.Active)
            {
                SetDemoLabel("Stop listening", stop: true);
                LastResultText.Text = DemoLabel() is { } label ? label : $"Playing {what} {where}. Practice waits until it stops.";
            }
        }
        catch (Exception ex) when (ex is InvalidOperationException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException)
        {
            Show(InfoBarSeverity.Error, "Demo unavailable", ex.Message);
        }
        catch (Exception ex)
        {
            _log.Error("Demo start", ex);
            ReportFailure("Demo", ex);
        }
    }

    private void OnDemoAction(DemoAction a)
    {
        if (a.Kind is DemoActionKind.NoteOn or DemoActionKind.NoteOff)
        {
            _demoPlayed++;
        }
        switch (a.Kind)
        {
            case DemoActionKind.NoteOn:
                _demoNotes.UnionWith(a.NoteIds);
                _demoPitches.Add(a.Pitch);
                break;
            case DemoActionKind.Measure:
                // Following goes by played measure, so a measure of rests is followed too (R8.11).
                _demoFollowId = a.NoteIds[0];
                break;
            case DemoActionKind.NoteOff:
                _demoNotes.ExceptWith(a.NoteIds);
                _demoPitches.Remove(a.Pitch);
                break;
            case DemoActionKind.Cursor:
                // A take's cursor: the expected event it moved on to.
                _demoNotes.Clear();
                _demoNotes.UnionWith(a.NoteIds);
                _demoFollowId = a.NoteIds[0];
                break;
        }
        OnTakeAction(a);
        UpdateHighlights();
    }

    private void OnFollow(object sender, RoutedEventArgs e) => Score.ResumeFollow();

    private void OnDemoStopped()
    {
        _demoTake = null;
        _demoFollowId = null;
        _demoNotes.Clear();
        _demoPitches.Clear();
        SetDemoLabel("Listen", stop: false);
        LastResultText.Text = "";
        ReleaseFromDemo();
        Refresh();
        _demoPiano = null;
        if (_input.ConnectedFakePiano is { } fake)
        {
            MidiActivity.Text = $"Demo-out: the fake piano received {DescribeOut(fake.Received.Skip(_demoOutBefore))}. " +
                $"Stopped by: {_demoStoppedBy}, {_demoPlayed} note-on/off shown, after {Environment.TickCount64 - _demoStartedAt} of {_demoLengthMs} ms.";
        }
    }

    /// <summary>
    /// Test mode: what the app sent to the fake piano, e.g. "42 MIDI note messages, then 1 Sustain Off and 1 All Notes Off"
    /// ("then" only when the last two messages are Sustain Off followed by All Notes Off, the R7.2 order).
    /// </summary>
    private static string DescribeOut(IEnumerable<byte[]> messages)
    {
        var list = messages.ToList();
        var notes = list.Count(m => m.Length == 3 && (m[0] & 0xE0) == 0x80);
        var sustainOff = list.Count(m => m is [_, 64, 0] && (m[0] & 0xF0) == 0xB0);
        var allOff = list.Count(m => m.Length == 3 && (m[0] & 0xF0) == 0xB0 && m[1] == 123);
        var ordered = list is [.., [0xB0, 64, 0], [0xB0, 123, 0]] ? "then " : "";
        var other = list.Count - notes - sustainOff - allOff;
        return $"{notes} MIDI note messages, {ordered}{sustainOff} Sustain Off and {allOff} All Notes Off" + (other > 0 ? $" ({other} other)" : "");
    }

    /// <summary>The demo plays on the piano being closed, switched or lost: stop it (its notes were already released there).</summary>
    private void StopDemoOnPiano(string reason)
    {
        if (_demo.Active && _demoPiano is not null)
        {
            _demoStoppedBy = reason;
            _demo.Stop();
        }
    }

    /// <summary>
    /// What a fake piano plays (called on the UI thread when it connects). Wait mode: the session's events for every pass
    /// to the goal, with one wrong note in the first pass. Tempo mode: it starts a new run and plays it in time with one of
    /// each grade (<see cref="FakePiano.InTempo"/>).
    /// </summary>
    private FakePianoScript FakeScript(bool loseAtEnd)
    {
        if (_tempo is not null && !_demo.Active && !_selection.Loading)
        {
            NewSession();
            if (_tempo is { } tempo)
            {
                StartTempo(tempo);
                var pitches = tempo.Events.Select(ev => ev.Pitches).ToList();
                if (_ladder is not null && _selection.CurrentKey is ScoreEntry scale && IsScale(scale))
                {
                    return EvenLadderScript(tempo, pitches);
                }

                var wrongTempo = Enumerable.Range(1, 24).Select(d => pitches[Math.Min(1, pitches.Count - 1)].Max() + d)
                    .FirstOrDefault(p => p <= 108 && !pitches.Any(c => c.Contains(p)), 21);
                // Due times count from the tempo start, so the piano times its script from that same instant.
                return new FakePianoScript(
                    FakePiano.InTempo([.. Enumerable.Range(0, pitches.Count).Select(tempo.Due)], pitches, wrongTempo, loseAtEnd, extraBeforeStart: _rhythmRun),
                    new FakeOrigin(() => Now, tempo.StartedAt!.Value));
            }
        }

        if (_session is null || _session.Events.Count == 0)
        {
            return new FakePianoScript(loseAtEnd ? [new FakeStep(1000, FakeStepKind.Lose)] : []);
        }

        var events = _session.Events.Select(ev => ev.Pitches).ToList();
        var wrongAt = Math.Min(1, events.Count - 1);
        var wrong = Enumerable.Range(1, 12).Select(d => events[wrongAt].Max() + d).First(p => !events[wrongAt].Contains(p));
        // The first pass has a wrong note, so reaching the goal of clean passes in a row takes one more pass.
        SyncFakeGate();
        // The dropping fake tests a lost connection, not practice: it plays and drops even while the practice is paused.
        return new FakePianoScript(FakePiano.PlayThrough(events, _session.Goal + 1, wrongAt, wrong, loseAtEnd), Gate: loseAtEnd ? null : FakeGate);
    }

    /// <summary>When the latest tempo run or ladder pass started (the clock of <see cref="Now"/>); read by the fake piano's worker.</summary>
    private long _lastTempoStart = -1;

    /// <summary>
    /// The scales E2E's ladder (W43): two clean, even passes, so the ladder moves up. The second starts when the ladder's
    /// next pass has counted in: its first note waits for that pass's start, and the rest keep their times after it.
    /// </summary>
    private FakePianoScript EvenLadderScript(TempoSession first, List<IReadOnlyList<int>> pitches)
    {
        var due = Enumerable.Range(0, pitches.Count).Select(first.Due).ToList();
        var pass = FakePiano.Even(due, pitches, FakePiano.EvenOffsetMs);
        var perPass = pass.Count(step => step.Kind == FakeStepKind.NoteOn);
        var firstStart = first.StartedAt!.Value;
        var ons = 0;
        async Task Gate(CancellationToken token)
        {
            if (Interlocked.Increment(ref ons) != perPass + 1)
            {
                return;
            }

            while (Interlocked.Read(ref _lastTempoStart) == firstStart)
            {
                await Task.Delay(10, token);
            }

            var wait = Interlocked.Read(ref _lastTempoStart) + pass[0].DelayMs - Now;
            if (wait > 0)
            {
                await Task.Delay((int)wait, token);
            }
        }

        return new FakePianoScript([.. pass, pass[0] with { DelayMs = 0 }, .. pass.Skip(1)], new FakeOrigin(() => Now, firstStart), Gate);
    }

    // ---- Input devices (D5: explicit choice, lost devices are reported, never swapped) ----

    private async void OnRefreshDevices(object sender, RoutedEventArgs e)
    {
        RefreshButton.IsEnabled = false;
        if (MidiInputService.FakePianoEnabled)
        {
            DeviceBox.ItemsSource = new[] { MidiInputService.ComputerKeyboardDevice }.Concat(MidiInputService.FakeDevices()).ToList();
            DeviceStatus.Text = "Test mode: fake pianos and the computer keyboard only (no USB/Bluetooth scan; the demo is silent). Pick one and press Connect."
                + (_connectedDevice is { } current ? $" Still connected: {current}." : "");
            RefreshButton.IsEnabled = true;
            return;
        }
        DeviceStatus.Text = "Looking for USB and Bluetooth MIDI devices…";
        try
        {
            var usb = MidiInputService.FindUsbAsync();
            var ble = MidiInputService.ScanBluetoothAsync(TimeSpan.FromSeconds(5));
            var found = new List<MidiDeviceEntry> { MidiInputService.ComputerKeyboardDevice };
            found.AddRange(await usb);
            try { found.AddRange(await ble); }
            catch (Exception ex) when (ex is InvalidOperationException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException)
            {
                DeviceStatus.Text = "Bluetooth scan failed: " + ex.Message;
            }
            DeviceBox.ItemsSource = found;
            if (found.Count == 1)
            {
                DeviceStatus.Text = "No MIDI devices found. Check the cable or turn on Bluetooth on the piano, or play with the computer keyboard.";
            }
            else if (_input.Connected is null)
            {
                DeviceStatus.Text = $"{found.Count - 1} MIDI device(s) found. Pick one and press Connect."
                    + (_connectingDevice is { } waiting ? $" Still connecting to {waiting}; Disconnect stops that." : "");
            }
        }
        finally
        {
            RefreshButton.IsEnabled = true;
        }
    }

    /// <summary>
    /// Connect is offered for any picked device that is not connected and not being connected; while the picked device is
    /// connected the button says so (and names it) and Disconnect is the action. While a connect waits, Disconnect gives
    /// it up and picking another device lets Connect switch to it.
    /// </summary>
    private void UpdateConnectButton()
    {
        var picked = DeviceBox.SelectedItem as MidiDeviceEntry;
        var isConnected = picked is not null && picked == _connectedDevice;
        var isConnecting = picked is not null && picked == _connectingDevice;
        ConnectButton.Content = isConnected ? "Connected ✓" : isConnecting ? "Connecting…" : "Connect";
        ConnectButton.IsEnabled = picked is not null && !isConnected && !isConnecting;
        var name = _connectedDevice is { } d ? $"Connected to {d}" : "Not connected";
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetHelpText(ConnectButton, name);
        ToolTipService.SetToolTip(ConnectButton, isConnected ? name : _connectedDevice is null ? "Connect to the picked device" : $"{name}; Connect switches to the picked device");
        DisconnectButton.IsEnabled = _connectedDevice is not null || _connectingDevice is not null;
        UpdateDevicePill();
    }

    private async void OnConnect(object sender, RoutedEventArgs e)
    {
        if (DeviceBox.SelectedItem is not MidiDeviceEntry device)
        {
            DeviceStatus.Text = "Pick a device first.";
            return;
        }
        var attempt = ++_connectAttempt;
        _connectingDevice = device;
        UpdateConnectButton();
        DeviceStatus.Text = $"Connecting to {device}…";
        StopDemoOnPiano("switching device");
        _echo.ReleaseAll();
        var previousOut = _connectedOut;
        try
        {
            _log.Info($"Connecting {device}");
            var connected = await _input.ConnectAsync(device);
            _log.Info($"Connect {device}: {(connected ? "connected" : "not connected")}");
            if (attempt != _connectAttempt)
            {
                return; // a later connect replaced this one: the connection, the status and the error are that one's
            }

            ForgetClosedOut(previousOut);
            UpdateKeyMap();
            _connectedDevice = connected ? device : null;
            if (!connected)
            {
                return; // replaced by a later connect, a disconnect or closing the window
            }
            _connectedOut = _input.ConnectedOut;
            _connectedOutFault = null;
            DeviceStatus.Text = $"Connected: {device}. " + (_connectedOut is not null ? "The demo plays on the piano."
                : _input.ConnectedOutProblem is { } problem ? $"The demo plays on this PC: {problem}."
                : device.Kind == MidiDeviceKind.ComputerKeyboard ? "Play with the letter keys; the demo plays on this PC."
                : "It has no MIDI in, so the demo plays on this PC.");
            if (_input.ConnectedKeyboard is { } keys)
            {
                keys.OctaveChanged += () => OnUi("Keyboard octave", UpdateKeyMap);
                Keyboard.Focus(FocusState.Programmatic);
            }
            if (_connectedOut is { } pianoOut)
            {
                pianoOut.Faulted += ex => OnUi("Piano MIDI out", () => OnPianoOutFaulted(device, pianoOut, ex));
            }
            _connectedFake = _input.ConnectedFakePiano;
            _receivedNotes = 0;
            MidiActivity.Text = device.Kind == MidiDeviceKind.ComputerKeyboard ? "Waiting for notes… press a letter key." : "Waiting for notes… play a key on the piano.";
            Notice.IsOpen = false;
        }
        catch (Exception ex) when (ex is InvalidOperationException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException or TimeoutException)
        {
            if (attempt != _connectAttempt)
            {
                _log.Info($"Connect {device} (replaced by a later connect) failed: {ex.Message}");
                return;
            }

            ForgetClosedOut(previousOut);
            _connectedDevice = null;
            var why = ex is TimeoutException
                ? $"{device} did not answer within {MidiInputService.OpenTimeout(device)?.TotalSeconds:0} seconds. Check that the piano is on and near this PC, turn its Bluetooth off and on, then press Find devices and try again."
                : ex.Message;
            DeviceStatus.Text = $"Could not connect to {device}: {why}";
            Show(InfoBarSeverity.Error, $"Could not connect to {device}", why);
        }
        finally
        {
            if (attempt == _connectAttempt)
            {
                _connectingDevice = null;
            }
            UpdateConnectButton();
        }
    }

    private void OnDisconnect(object sender, RoutedEventArgs e)
    {
        var fake = _input.ConnectedFakePiano;
        var before = fake?.Received.Count ?? 0;
        StopDemoOnPiano("disconnect");
        _input.Disconnect();
        _echo.ReleaseAll();
        UpdateKeyMap();
        ReportUnconfirmedRelease(_connectedOut);
        _connectedOut = null;
        _connectedDevice = null;
        UpdateConnectButton();
        MidiActivity.Text = fake is null ? "" : $"Disconnected: on closing the fake piano received {DescribeOut(fake.Received.Skip(before))}.";
        DeviceStatus.Text = "Not connected. The on-screen keyboard works without a device; the demo plays on this PC.";
    }

    /// <summary>
    /// W17: with the computer keyboard connected, letter keys play notes through the same input path as a piano, unless
    /// a text box has the focus, Ctrl or Alt is held, the profile picker is open or another page than practice is shown.
    /// Key-ups always release.
    /// </summary>
    private void OnKey(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e, bool down)
    {
        UpdateIme();
        if (_input.ConnectedKeyboard is not { } keys || KeyboardLetter(e) is not { } key)
        {
            return;
        }

        if (!down)
        {
            e.Handled = keys.KeyUp(key);
            return;
        }

        if (_quickFix is not null || _screen is not (Screen.Practice or Screen.Drill))
        {
            KeysNotPlayed(_quickFix is not null ? "quick fix open" : $"{_screen} page shown");
            return;
        }

        static bool Held(Windows.System.VirtualKey k) =>
            Microsoft.UI.Input.InputKeyboardSource.GetKeyStateForCurrentThread(k).HasFlag(Windows.UI.Core.CoreVirtualKeyStates.Down);
        var focused = Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(Root.XamlRoot);
        if (focused is TextBox or PasswordBox or RichEditBox || PickerPanel.Visibility == Visibility.Visible
            || Held(Windows.System.VirtualKey.Control) || Held(Windows.System.VirtualKey.Menu))
        {
            KeysNotPlayed(focused is TextBox or PasswordBox or RichEditBox ? "a text box has the focus" : "picker open or Ctrl/Alt held");
            return;
        }

        // A fresh press of a key still marked held means its key-up went elsewhere (focus moved): release it first.
        if (!e.KeyStatus.WasKeyDown)
        {
            keys.KeyUp(key);
        }

        _keysNotPlayed = null;
        e.Handled = keys.KeyDown(key);
    }

    private string? _keysNotPlayed;

    /// <summary>Logs why letter keys are not played, once per change of reason; never the keys themselves (they may be typed text).</summary>
    private void KeysNotPlayed(string reason)
    {
        if (_keysNotPlayed != reason)
        {
            _keysNotPlayed = reason;
            _log.Debug($"Computer keyboard letters not played: {reason}");
        }
    }

    /// <summary>
    /// The upper-case letter of a key event. An input method (e.g. Chinese Pinyin) reports letter keys it takes as
    /// VK_PROCESSKEY (229); the physical key's scan code still names the letter.
    /// </summary>
    private static char? KeyboardLetter(Microsoft.UI.Xaml.Input.KeyRoutedEventArgs e)
    {
        var vk = (int)e.Key;
        if (vk is < 'A' or > 'Z')
        {
            vk = e.Key == ProcessKey || vk == 0 ? (int)MapVirtualKeyW(e.KeyStatus.ScanCode, 1) : 0;
        }

        return vk is >= 'A' and <= 'Z' ? (char)vk : null;
    }

    [System.Runtime.InteropServices.DllImport("user32.dll")]
    private static extern uint MapVirtualKeyW(uint code, uint mapType);

    [System.Runtime.InteropServices.DllImport("imm32.dll")]
    [return: System.Runtime.InteropServices.MarshalAs(System.Runtime.InteropServices.UnmanagedType.Bool)]
    private static extern bool ImmAssociateContextEx(IntPtr window, IntPtr context, uint flags);

    private const uint ImeChildren = 0x1, ImeDefault = 0x10;
    private bool _imeOff;

    /// <summary>
    /// While the computer keyboard plays notes (connected, practice page, no quick fix, no text box focused) the
    /// window's input method (e.g. Chinese Pinyin) is switched off, so letter keys reach the app as plain keys instead
    /// of being composed; it is switched back on otherwise. Letters an input method still takes are read from their
    /// scan code (<see cref="KeyboardLetter"/>).
    /// </summary>
    private void UpdateIme()
    {
        var off = _input.ConnectedKeyboard is not null && _screen is (Screen.Practice or Screen.Drill) && _quickFix is null
            && Root.XamlRoot is { } root
            && Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(root) is not (TextBox or PasswordBox or RichEditBox);
        if (off == _imeOff)
        {
            return;
        }

        if (ImmAssociateContextEx(WinRT.Interop.WindowNative.GetWindowHandle(this), IntPtr.Zero, off ? ImeChildren : ImeChildren | ImeDefault))
        {
            _imeOff = off;
            _log.Debug(off ? "Input method off for computer-keyboard notes" : "Input method back on");
        }
    }

    /// <summary>VK_PROCESSKEY: a key an input method took (not in the WinRT VirtualKey enum).</summary>
    private const Windows.System.VirtualKey ProcessKey = (Windows.System.VirtualKey)229;

    /// <summary>Shows which letters play which keys while the computer keyboard is connected (on the keys, and as text).</summary>
    private void UpdateKeyMap()
    {
        var keys = _input.ConnectedKeyboard;
        Keyboard.SetLabels(keys?.Labels ?? new Dictionary<int, char>());
        DrillKeyboard.SetLabels(keys?.Labels ?? new Dictionary<int, char>());
        var map = keys is null ? "" : $"Keys: {keys.Describe()}";
        KeyMapText.Text = map;
        KeyMapText.Visibility = keys is null ? Visibility.Collapsed : Visibility.Visible;
        UpdateIme();
    }

    private void OnDeviceLost(MidiDeviceEntry device)
    {
        _echo.ReleaseAll();
        UpdateKeyMap();
        var demoStopped = _demo.Active && _demoPiano is not null;
        StopDemoOnPiano("piano lost");
        _connectedDevice = null;
        UpdateConnectButton();
        MidiActivity.Text = _connectedFake?.Received is [.., [0xB0, 123, 0]] ? "Lost: the fake piano's last message was All Notes Off." : "";
        DeviceStatus.Text = $"Lost connection to {device}.";
        // The link closed its output before this runs; its release error is reported whether or not a demo was playing.
        var closed = _connectedOut;
        _connectedOut = null;
        Show(InfoBarSeverity.Warning, "Piano disconnected", PianoOut.LossNotice(device.ToString(), demoStopped, closed));
        OnPianoLost(device);
    }

    /// <summary>The piano stopped accepting MIDI out (e.g. a refused Bluetooth write): stop a demo on it and say so.</summary>
    private void OnPianoOutFaulted(MidiDeviceEntry device, PianoOut pianoOut, Exception error)
    {
        if (_connectedOut != pianoOut)
        {
            return;
        }
        StopDemoOnPiano("piano MIDI out failed");
        _connectedOut = null;
        _connectedOutFault = $"it stopped accepting MIDI ({error.Message})";
        Show(InfoBarSeverity.Error, "Piano MIDI out failed",
            $"{device} stopped accepting MIDI: {error.Message}. The demo stopped; press Listen again to play it on this PC. Reconnect the piano to play the demo on it again.");
    }

    /// <summary>After a connect closed the previous link: report its release and stop treating it as the current out.</summary>
    private void ForgetClosedOut(PianoOut? previous)
    {
        ReportUnconfirmedRelease(previous);
        if (_connectedOut == previous)
        {
            _connectedOut = null;
        }
    }

    /// <summary>A closed piano output whose note release (All Notes Off) could not be confirmed is reported, not hidden.</summary>
    private void ReportUnconfirmedRelease(PianoOut? closed)
    {
        if (closed is { CloseError: { } error } && _input.ConnectedOut != closed)
        {
            Show(InfoBarSeverity.Warning, "Notes may still sound",
                $"{error.Message} If a note keeps sounding on the piano, switch it off and on.");
        }
    }

    private void Show(InfoBarSeverity severity, string title, string message)
    {
        Notice.Severity = severity;
        Notice.Title = title;
        Notice.Message = message;
        Notice.ActionButton = null;
        Notice.Content = null;
        Notice.IsOpen = true;
    }

    /// <summary>
    /// A file of sets could not be read: the notice offers Try again (reads it again) and Back (closes the notice; the Home
    /// card keeps Try again). A failed read is never taken for no sets, so nothing starts below the level reached.
    /// </summary>
    private void ShowReadFailed(string title, string why, Action retry)
    {
        Show(InfoBarSeverity.Warning, title, $"{why} Your sets are kept; try again in a moment.");
        var again = new Button { Content = "Try again" };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(again, "NoticeRetry");
        again.Click += (_, _) =>
        {
            Notice.IsOpen = false;
            retry();
        };
        var back = new Button { Content = "Back" };
        Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(back, "NoticeBack");
        back.Click += (_, _) => Notice.IsOpen = false;
        Notice.ActionButton = again;
        Notice.Content = back;
    }

    // ---- About ----

    internal const string Copyright = "© 2026 lingshf. All rights reserved.";

    private async void OnAbout(object sender, RoutedEventArgs e)
    {
        var verovioDir = Path.Combine(AppContext.BaseDirectory, "verovio");
        static string? ReadOrNull(string path)
        {
            try
            {
                return File.ReadAllText(path).Trim();
            }
            catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
            {
                return null;
            }
        }

        var (verovioSource, verovioNotices) = await Task.Run(() => (
            ReadOrNull(Path.Combine(verovioDir, "verovio-source.txt")),
            ReadOrNull(Path.Combine(verovioDir, ThirdPartyNotices.VerovioNoticesFile))));

        var panel = new StackPanel { Spacing = 4, MaxWidth = 560 };
        var version = typeof(MainWindow).Assembly.GetName().Version;
        panel.Children.Add(new TextBlock
        {
            Text = $"Piano Coach for Windows {version?.ToString(3)}",
            Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"],
        });
        panel.Children.Add(new TextBlock { Text = Copyright });
        panel.Children.Add(new TextBlock { Text = "It uses these components:", TextWrapping = TextWrapping.Wrap, Margin = new Thickness(0, 8, 0, 0) });
        foreach (var c in ThirdPartyNotices.Components)
        {
            panel.Children.Add(new TextBlock
            {
                Text = $"{c.Name} {c.Version}".TrimEnd() + " · " + c.License,
                Style = (Style)Application.Current.Resources["BodyStrongTextBlockStyle"],
                TextWrapping = TextWrapping.Wrap,
                Margin = new Thickness(0, 12, 0, 0),
            });
            panel.Children.Add(new TextBlock { Text = c.Use, TextWrapping = TextWrapping.Wrap });
            var links = new StackPanel { Orientation = Orientation.Horizontal };
            links.Children.Add(new HyperlinkButton { Content = "Source", NavigateUri = new Uri(c.SourceUrl) });
            if (c.LicenseUrl is not null)
            {
                links.Children.Add(new HyperlinkButton { Content = "License", NavigateUri = new Uri(c.LicenseUrl) });
            }

            if (c.Name == "Verovio")
            {
                var open = new HyperlinkButton { Content = "License files in this app" };
                open.Click += (_, _) => Process.Start(new ProcessStartInfo("explorer.exe", $"\"{verovioDir}\"") { UseShellExecute = true });
                links.Children.Add(open);
            }
            panel.Children.Add(links);

            if (c.Name == "Verovio")
            {
                panel.Children.Add(new TextBlock
                {
                    Text = verovioSource is null
                        ? "The Verovio source note (verovio-source.txt) is missing from this copy of the app."
                        : "This copy: " + verovioSource,
                    TextWrapping = TextWrapping.Wrap,
                    IsTextSelectionEnabled = true,
                    Foreground = (Microsoft.UI.Xaml.Media.Brush)Application.Current.Resources["TextFillColorSecondaryBrush"],
                });

                var notices = new Expander
                {
                    Header = "Notices of the components inside Verovio",
                    HorizontalAlignment = HorizontalAlignment.Stretch,
                    HorizontalContentAlignment = HorizontalAlignment.Stretch,
                    Margin = new Thickness(0, 4, 0, 0),
                    Content = new TextBlock
                    {
                        Text = verovioNotices
                            ?? $"The notices file ({ThirdPartyNotices.VerovioNoticesFile}) is missing from this copy of the app.",
                        TextWrapping = TextWrapping.Wrap,
                        IsTextSelectionEnabled = true,
                        FontFamily = new Microsoft.UI.Xaml.Media.FontFamily("Cascadia Mono, Consolas"),
                        FontSize = 11,
                    },
                };
                Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(notices, "VerovioNotices");
                panel.Children.Add(notices);
            }
        }

        if (_catalog is { } catalog)
        {
            // docs/ux.md: each library piece's attribution line is on the About screen.
            var privates = Scores.Select(s => s.Piece).Where(p => p.Source == "private").ToList();
            var credits = new Expander
            {
                Header = $"The {catalog.Pieces.Count} pieces of the song library" + (privates.Count > 0 ? $" and {privates.Count} private ones" : ""),
                HorizontalAlignment = HorizontalAlignment.Stretch,
                HorizontalContentAlignment = HorizontalAlignment.Stretch,
                Margin = new Thickness(0, 12, 0, 0),
                Content = new TextBlock
                {
                    Text = string.Join("\n", catalog.Pieces.Concat(privates).Select(p => $"{p.Title.En} ({p.Title.Zh}): {p.Attribution}")),
                    TextWrapping = TextWrapping.Wrap,
                    IsTextSelectionEnabled = true,
                    FontSize = 12,
                },
            };
            Microsoft.UI.Xaml.Automation.AutomationProperties.SetAutomationId(credits, "LibraryCredits");
            panel.Children.Add(credits);
        }

        await new ContentDialog
        {
            XamlRoot = Content.XamlRoot,
            RequestedTheme = Root.RequestedTheme,
            Title = "About and open-source licenses",
            Content = new ScrollViewer { Content = panel, MaxHeight = 480 },
            CloseButtonText = "Close",
            DefaultButton = ContentDialogButton.Close,
        }.ShowAsync();
    }
}
