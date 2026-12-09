using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Playback;
using PianoCoach.Practice;
using PianoCoach.Score;
using Windows.Storage;
using Windows.Storage.Pickers;

namespace PianoCoach.App;

/// <summary>
/// P17 (docs/ux.md "Record and compare"): every pass is kept as a take per profile and piece; the report and the piece's
/// page play it back on the demo output with the cursor, compare it with the demo, keep, export and delete it.
/// </summary>
public sealed partial class MainWindow
{
    /// <summary>What a pass was (its own hands and section, so Compare plays the demo of what was practised) and how it went.</summary>
    private sealed record TakeTag(Profile Profile, string ScoreId, Hands Hands, Section? Section, int? TempoPercent, double Accuracy, int Run);

    /// <summary>The velocity of a key of the on-screen keyboard or the computer keyboard, which have none.</summary>
    private const int UntouchedVelocity = 80;

    private TakeRecorder<TakeTag?> _takes = null!;
    private DispatcherQueueTimer _takeTimer = null!;
    private readonly Dictionary<string, TakeStore> _takeStores = [];

    /// <summary>The index of each practised event among the whole piece's expected events of its hands (the take cursor).</summary>
    private readonly Dictionary<PracticeEvent, int> _takeIndex = new(ReferenceEqualityComparer.Instance);
    private bool _takeOpen;
    private int _tempoCursor = -1;
    private int _passDone;
    private int _passFlawedDone;
    private readonly HashSet<PracticeEvent> _passFlawed = new(ReferenceEqualityComparer.Instance);

    /// <summary>Counts the practices shown (a new one, Again, a ladder pass), so a take saved late is the report's only if its practice is still shown.</summary>
    private int _takeRun;
    private Take? _reportTake;

    private string? _takesScoreId;
    private IReadOnlyList<Take> _pieceTakes = [];

    private Take? _demoTake;
    private double _demoCompareFrom = double.PositiveInfinity;
    private bool _demoInDemoPart;

    /// <summary>Test mode: exported takes are written here instead of through the save dialog.</summary>
    private static string? TestExportDir =>
        MidiInputService.FakePianoEnabled && Environment.GetEnvironmentVariable("PIANOCOACH_EXPORT_DIR") is { Length: > 0 } dir ? dir : null;

    private void InitTakes()
    {
        _takes = new TakeRecorder<TakeTag?>(OnTake);
        _takeTimer = DispatcherQueue.CreateTimer();
        _takeTimer.Interval = TimeSpan.FromMilliseconds(500);
        _takeTimer.Tick += (_, _) => _log.Guard("Take tick", () => _takes.Tick(Now), ReportFailure);
        _takeTimer.Start();
        _input.PedalReceived += (connection, value) => OnUi("Pedal", () =>
        {
            if (_input.IsCurrent(connection))
            {
                Advance(); // keys that arrived before the pedal come first
                _takes.Pedal(Now, value);
            }
        });
        Keyboard.NoteReleased += pitch => _takes.NoteOff(Now, pitch);
    }

    private TakeStore TakeStoreOf(Profile p)
    {
        if (!_takeStores.TryGetValue(p.Id, out var store))
        {
            store = new TakeStore(_profiles.TakesDir(p));
            _takeStores[p.Id] = store;
        }

        return store;
    }

    private TakeStore? CurrentTakeStore => _profile is { } p ? TakeStoreOf(p) : null;

    private string OwnerOf(TakeStore store) =>
        _profileList.FirstOrDefault(p => _takeStores.TryGetValue(p.Id, out var s) && s == store)?.Name ?? "Another profile";

    // ---- Recording ----

    /// <summary>Notes are recorded while a pass can be played: what <see cref="OnPlayed"/> grades, not a demo, a drill, a rhythm run (P6) or a finished practice.</summary>
    private bool Recording => _screen != Screen.Drill && !_demo.Active && !_selection.Loading && !(_tempo is not null && _rhythmRun)
        && (_tempo is { Started: true, Finished: false, Paused: false } || (_tempo is null && _session is { Finished: false, Paused: false }));

    /// <summary>A key went down, before it is graded.</summary>
    private void RecordOn(int pitch, int velocity, long time)
    {
        if (!Recording)
        {
            return;
        }

        if (!_takeOpen && _tempo is null && _session is { } session)
        {
            // A wait-mode take starts at its first key, with the cursor where the pass starts.
            _takeOpen = true;
            if (CursorIndex(session.CurrentEvent) is { } i)
            {
                _takes.Cursor(time, i);
            }
        }

        _takes.NoteOn(time, pitch, velocity);
    }

    private int? CursorIndex(PracticeEvent e) => _takeIndex.TryGetValue(e, out var i) ? i : null;

    /// <summary>After a wait-mode note was graded: the pass's accuracy so far, the cursor, and the end of the pass.</summary>
    private void RecordWaitResult(PracticeSession session, PracticeEvent? before, ChunkStep? step, HandStage? stage, GradeResult result, long time)
    {
        if (before is null || result is GradeResult.Ignored or GradeResult.Match)
        {
            return;
        }

        if (result == GradeResult.Wrong)
        {
            _passFlawed.Add(before);
            return;
        }

        _passDone++;
        if (_passFlawed.Contains(before))
        {
            _passFlawedDone++;
        }

        if (result is GradeResult.PassCompleted or GradeResult.GoalReached or GradeResult.PassLimitReached)
        {
            var hands = stage is { } s ? HandsOf(s.Hands) : SelectedHands;
            var section = step is { } c ? new Section(c.From, c.To, session.Events[c.FirstEvent].Occurrence) : session.Section;
            EndTakePass(time, hands, section, null, (double)(_passDone - _passFlawedDone) / _passDone);
        }
        else if (!session.Finished && CursorIndex(session.CurrentEvent) is { } i)
        {
            _takes.Cursor(time, i);
        }
    }

    /// <summary>A tempo pass starts: its take is timed from its first event's due time, so the lead-in to the first key stays.</summary>
    private void StartTempoTake(TempoSession tempo)
    {
        ResetTakePass();
        var first = tempo.NextEvent;
        if (first < 0 || tempo.StartedAt is not { } started || _rhythmRun)
        {
            return; // P6: a rhythm run is not recorded as a take
        }

        var origin = started + (long)Math.Round(tempo.Due(first));
        _takes.StartPass(origin, CursorIndex(tempo.Events[first]));
        _takeOpen = true;
        _tempoCursor = first;
    }

    /// <summary>The tempo cursor moved on (a played or missed event).</summary>
    private void RecordTempoCursor(TempoSession tempo, long time)
    {
        var next = tempo.Finished ? -1 : tempo.NextEvent;
        if (next >= 0 && next != _tempoCursor)
        {
            _tempoCursor = next;
            if (CursorIndex(tempo.Events[next]) is { } i)
            {
                _takes.Cursor(time, i);
            }
        }
    }

    private void EndTakePass(long time, Hands hands, Section? section, int? tempoPercent, double accuracy)
    {
        var tag = _profile is { } p && _setup is { } s
            ? new TakeTag(p, s.ScoreId, hands, section, tempoPercent, Math.Clamp(accuracy, 0, 1), _takeRun)
            : null;
        _takes.EndPass(time, tag);
        ResetTakePass();
    }

    private void ResetTakePass()
    {
        _takeOpen = false;
        _tempoCursor = -1;
        _passDone = _passFlawedDone = 0;
        _passFlawed.Clear();
    }

    /// <summary>The practice is left (a new one, Again, closing): the ended pass's take is kept, a pass not ended is not.</summary>
    private void CloseTakes()
    {
        _takes.Close(Now);
        ResetTakePass();
    }

    private static Hands HandsOf(string hands) => Enum.TryParse<Hands>(hands, ignoreCase: true, out var h) ? h : Hands.Both;

    private void OnTake(TakeTag? tag, IReadOnlyList<TakeEvent> events)
    {
        if (tag is null)
        {
            return;
        }

        var take = new Take(Guid.NewGuid().ToString("N"), tag.ScoreId, DateTimeOffset.Now, tag.Hands.ToString(), tag.Section, tag.TempoPercent,
            tag.Accuracy, false, events);
        if (!Takes.IsValid(take))
        {
            _log.Error("Take", new InvalidOperationException($"A take of {tag.ScoreId} was not well formed and is not kept."));
            return;
        }

        _ = TakeSaveAsync(_pendingSaves.Add(new PendingTakeSave(TakeStoreOf(tag.Profile), take)), tag.Run);
    }

    /// <summary>Writes a take in the background; closing the window waits for it like for the history (R4.4).</summary>
    private async Task TakeSaveAsync(PendingTakeSave save, int run)
    {
        var outcome = await save.TryAsync(Timeout.InfiniteTimeSpan);
        if (_closed)
        {
            return;
        }

        if (outcome != SaveOutcome.Saved || save.State is not { } state)
        {
            const string failure = "Could not keep this take";
            if (save.Store == CurrentTakeStore)
            {
                Show(InfoBarSeverity.Error, failure, save.Error ?? "");
            }
            else
            {
                Show(InfoBarSeverity.Warning, $"{OwnerOf(save.Store)}: {failure}", save.Error ?? "");
            }

            return;
        }

        if (save.Store != CurrentTakeStore)
        {
            return;
        }

        if (save.Take.ScoreId == _takesScoreId)
        {
            ShowTakes(state.Takes);
        }

        if (run == _takeRun && state.Takes.FirstOrDefault(t => t.Id == save.Take.Id) is { } saved)
        {
            _reportTake = saved;
            RefreshPracticeChrome();
        }
    }

    // ---- The piece's takes ----

    /// <summary>Reads the takes of the piece on its page for the current profile.</summary>
    private async void LoadTakes(ScoreEntry? entry)
    {
        var scoreId = entry is null ? null : ScoreIdOf(entry);
        _takesScoreId = scoreId;
        if (scoreId is null || CurrentTakeStore is not { } store)
        {
            ShowTakes([]);
            return;
        }

        try
        {
            var state = await store.LoadAsync(scoreId);
            if (_closed || _takesScoreId != scoreId || store != CurrentTakeStore)
            {
                return;
            }

            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The takes of this piece could not be read", $"They were kept as {aside}.");
            }

            ShowTakes(state.Takes);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            if (!_closed)
            {
                Show(InfoBarSeverity.Error, "Could not read the takes", ex.Message);
            }
        }
    }

    /// <summary>"2026-12-09 14:05 · m3–6 · right hand · Tempo 80% · 92% · 0:41", the take's row and its UI Automation name.</summary>
    internal static string TakeText(Take t) =>
        $"{(t.Kept ? "★ " : "")}{t.RecordedAt.ToLocalTime():yyyy-MM-dd HH:mm} · "
        + (t.Section is { } s ? (s.From == s.To ? $"m{s.From}" : $"m{s.From}–{s.To}") : "whole piece") + " · "
        + (HandsOf(t.Hands) switch { Hands.Right => "right hand", Hands.Left => "left hand", _ => "both hands" }) + " · "
        + (t.TempoPercent is { } p ? $"Tempo {p}%" : "Wait") + $" · {t.Accuracy:P0} · {Durations.Clock(TimeSpan.FromMilliseconds(t.LengthMs))}";

    private void ShowTakes(IReadOnlyList<Take> takes)
    {
        _pieceTakes = takes;
        if (_reportTake is { } r)
        {
            _reportTake = takes.FirstOrDefault(t => t.Id == r.Id) ?? (r.ScoreId == _takesScoreId ? null : r);
        }

        DetailTakes.Children.Clear();
        DetailTakesEmpty.Visibility = Shown(takes.Count == 0);
        for (var n = 0; n < takes.Count; n++)
        {
            var take = takes[n];
            var row = new Grid { ColumnSpacing = 8 };
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            row.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            var text = new TextBlock { Text = TakeText(take), VerticalAlignment = VerticalAlignment.Center, TextWrapping = TextWrapping.Wrap };
            AutomationProperties.SetAutomationId(text, $"Take-{n}");
            row.Children.Add(text);
            var buttons = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
            Grid.SetColumn(buttons, 1);
            Button Add(string id, string content, string name, RoutedEventHandler click)
            {
                var b = new Button { Content = content };
                AutomationProperties.SetAutomationId(b, $"{id}-{n}");
                AutomationProperties.SetName(b, name);
                b.Click += click;
                buttons.Children.Add(b);
                return b;
            }

            Add("TakePlay", "播放 · Play", "Play", (_, _) => PlayTakeFromDetail(take, compare: false));
            Add("TakeCompare", "对比 · Compare", "Compare", (_, _) => PlayTakeFromDetail(take, compare: true));
            Add("TakeKeep", take.Kept ? "★" : "☆", take.Kept ? "Kept" : "Keep", (_, _) => _ = KeepTakeAsync(take, !take.Kept));
            Add("TakeExport", "导出 · Export", "Export", (_, _) => _ = ExportTakeAsync(take));
            Add("TakeDelete", "删除 · Delete", "Delete", (_, _) => _ = ChangeTakesAsync(take, s => s.DeleteAsync(take.ScoreId, take.Id), "Could not delete the take"));
            row.Children.Add(buttons);
            DetailTakes.Children.Add(row);
        }
    }

    private Task KeepTakeAsync(Take take, bool keep)
    {
        if (keep && !Takes.CanKeep(_pieceTakes.Where(t => t.ScoreId == take.ScoreId).ToList()))
        {
            Show(InfoBarSeverity.Informational, "Already 20 kept takes", "Unkeep or delete a kept take of this piece to keep another.");
            return Task.CompletedTask;
        }

        return ChangeTakesAsync(take, s => s.SetKeptAsync(take.ScoreId, take.Id, keep), "Could not keep the take");
    }

    /// <summary>Keep, unkeep or delete one take of the current profile, then shows the piece's takes as saved.</summary>
    private async Task ChangeTakesAsync(Take take, Func<TakeStore, Task<TakeState>> change, string failure)
    {
        if (CurrentTakeStore is not { } store)
        {
            return;
        }

        try
        {
            var state = await change(store);
            if (_closed || store != CurrentTakeStore)
            {
                return;
            }

            if (take.ScoreId == _takesScoreId)
            {
                ShowTakes(state.Takes);
            }

            if (_reportTake?.Id == take.Id)
            {
                _reportTake = state.Takes.FirstOrDefault(t => t.Id == take.Id);
                RefreshPracticeChrome();
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or InvalidOperationException)
        {
            if (!_closed)
            {
                Show(InfoBarSeverity.Error, failure, ex.Message);
            }
        }
    }

    private async Task ExportTakeAsync(Take take)
    {
        var title = (ScoreBox.SelectedItem as ScoreEntry is { } e && ScoreIdOf(e) == take.ScoreId ? e.Title : null) ?? "Take";
        var name = TakeMidiFile.FileName(title, take.RecordedAt);
        try
        {
            var bytes = TakeMidiFile.Write(take);
            if (TestExportDir is { } dir)
            {
                Directory.CreateDirectory(dir);
                var path = Path.Combine(dir, name);
                await File.WriteAllBytesAsync(path, bytes);
                Show(InfoBarSeverity.Success, "Exported", path);
                return;
            }

            var picker = new FileSavePicker { SuggestedStartLocation = PickerLocationId.DocumentsLibrary, SuggestedFileName = Path.GetFileNameWithoutExtension(name) };
            picker.FileTypeChoices.Add("MIDI", [".mid"]);
            WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(this));
            if (await picker.PickSaveFileAsync() is not { } target)
            {
                return;
            }

            await FileIO.WriteBytesAsync(target, bytes);
            Show(InfoBarSeverity.Success, "Exported", target.Path);
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException)
        {
            Show(InfoBarSeverity.Error, "Could not export the take", ex.Message);
        }
    }

    // ---- Playback ----

    private void OnReportPlayTake(object sender, RoutedEventArgs e) => PlayTake(_reportTake, compare: false);

    private void OnReportCompare(object sender, RoutedEventArgs e) => PlayTake(_reportTake, compare: true);

    private void OnReportKeep(object sender, RoutedEventArgs e)
    {
        if (_reportTake is { } take)
        {
            _ = KeepTakeAsync(take, !take.Kept);
        }
    }

    private void PlayTakeFromDetail(Take take, bool compare)
    {
        OpenPractice();
        PlayTake(take, compare);
    }

    /// <summary>Plays <paramref name="take"/> (and with <paramref name="compare"/> then the demo of its section and hands at its tempo) on the demo output.</summary>
    private async void PlayTake(Take? take, bool compare)
    {
        if (take is null)
        {
            return;
        }

        if (_demo.Active)
        {
            _demoStoppedBy = "Stop listening button";
            _demo.Stop();
            return;
        }

        if (_score is null || _selection.Loading || _selection.CurrentKey is not ScoreEntry entry || ScoreIdOf(entry) != take.ScoreId)
        {
            Show(InfoBarSeverity.Informational, "The piece is still loading", "Play the take again once its score is shown.");
            return;
        }

        var hands = HandsOf(take.Hands);
        IReadOnlyList<ExpectedEvent> expected = _score.Timeline.ExpectedEvents(hands);
        IReadOnlyList<string>? Ids(int i) => i >= 0 && i < expected.Count ? expected[i].NoteIds : null;
        DemoPlan plan;
        double from;
        try
        {
            DemoPlan? demo = null;
            if (compare)
            {
                (double FromMs, double ToMs)? span = null;
                if (take.Section is { } section)
                {
                    var events = section.Select([.. expected.Select(ToPractice)]);
                    span = events.Count == 0 ? null : _score.Timeline.PlayedSpanMs((events[0].Measure, events[0].Occurrence), (events[^1].Measure, events[^1].Occurrence));
                }

                demo = new DemoPlan(_score.Timeline.PerformancePlaybackNotes(), (take.TempoPercent ?? 100) / 100.0, hands,
                    _score.Timeline.PerformanceMeasureMarks(), _score.Timeline.PerformancePedals(), span);
            }

            (plan, from) = TakePlayback.Plan(take, Ids, demo);
        }
        catch (Exception ex)
        {
            _log.Error("Take plan", ex);
            ReportFailure("Take", ex);
            return;
        }

        _demoTake = take;
        _demoCompareFrom = from;
        _demoInDemoPart = false;
        await PlayDemoAsync(plan, compare ? "Compare" : "Play my take", "your take");
    }

    /// <summary>"Your take" or "Demo" while a take or Compare plays, else null.</summary>
    private string? DemoLabel() => _demoTake is null ? null : _demoInDemoPart ? "Demo" : "Your take";

    private void OnTakeAction(DemoAction a)
    {
        if (_demoTake is null || _demoInDemoPart || a.AtMs < _demoCompareFrom)
        {
            return;
        }

        _demoInDemoPart = true;
        _demoNotes.Clear();
        _demoPitches.Clear();
        LastResultText.Text = "Demo";
    }

    private void RefreshReportTake(bool finished)
    {
        ReportTake.Visibility = Shown(finished && _reportTake is not null);
        if (_reportTake is { } take)
        {
            ReportKeep.Content = take.Kept ? "★ Kept" : "☆ Keep";
            AutomationProperties.SetName(ReportKeep, take.Kept ? "Kept" : "Keep");
        }
    }
}
