using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Input;
using PianoCoach.Practice;
using PianoCoach.Score;
using Windows.UI;

namespace PianoCoach.App;

/// <summary>
/// The note reading drill (docs/ux.md "Note reading drill", backlog P3): a one-minute set of notes and chords to read and
/// play, opened from the Home card; its finished sets are saved per profile and listed on Home and in 记录. It never
/// touches a piece's history or stars.
/// </summary>
public sealed partial class MainWindow
{
    private static readonly Color DrillWrongColor = Color.FromArgb(255, 0xC4, 0x2B, 0x1C);
    private const int DrillRightMs = 300;
    private const int DrillWrongMs = 600;

    private readonly Dictionary<string, DrillStore> _drillStores = [];
    private IReadOnlyList<DrillRecord> _drillSets = [];

    // Finished sets still being saved, with their profile's id: they count (level, Home, 记录) until the save ends.
    private readonly List<(string Profile, PendingDrillSave Save)> _drillSaving = [];
    private bool _drillSetsLoaded;
    private NoteDrill? _drill;
    private int _drillGeneration;
    private int _drillTint;
    private DispatcherQueueTimer? _drillTimer;

    // The number (NoteDrill.Shown) of the prompt waiting for its answer, 0 while none is; the drill's fake piano waits for it.
    private int _drillOpen;

    /// <summary>Test mode only: a fixed seed, so the fake piano that reads notes knows the prompts (default 1).</summary>
    private static int? DrillSeed => !MidiInputService.FakePianoEnabled ? null
        : int.TryParse(Environment.GetEnvironmentVariable("PIANOCOACH_DRILL_SEED"), out var seed) ? seed : 1;

    /// <summary>Test mode only: PIANOCOACH_DRILL_SECONDS shortens the set.</summary>
    private static long DrillSetMs => MidiInputService.FakePianoEnabled
        && int.TryParse(Environment.GetEnvironmentVariable("PIANOCOACH_DRILL_SECONDS"), out var s) && s > 0 ? s * 1000L : NoteDrill.SetMs;

    private DrillStore DrillStoreOf(Profile p)
    {
        if (!_drillStores.TryGetValue(p.Id, out var store))
        {
            store = new DrillStore(_profiles.DrillPath(p));
            _drillStores[p.Id] = store;
        }

        return store;
    }

    private void InitDrill()
    {
        _drillTimer = DispatcherQueue.CreateTimer();
        _drillTimer.Interval = TimeSpan.FromMilliseconds(100);
        _drillTimer.Tick += (_, _) => _log.Guard("Drill tick", OnDrillTick, ReportFailure);
        DrillStaff.RenderFailed += (_, reason) => StopUndrawableDrill(reason);
        _input.FakeDrillScript = FakeDrillScript;
        RefreshDrillSets();
    }

    private async Task LoadDrillSetsAsync(Profile p)
    {
        try
        {
            var state = await DrillStoreOf(p).LoadAsync();
            if (_closed || _profile?.Id != p.Id)
            {
                return;
            }

            _drillSets = state.Sets;
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The note reading sets could not be read", $"They were kept as {aside} in {HistoryDir}.");
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ObjectDisposedException)
        {
            if (_closed || _profile?.Id != p.Id)
            {
                return;
            }

            Show(InfoBarSeverity.Error, "Could not read the note reading sets", ex.Message);
        }

        _drillSetsLoaded = true; // a set starts at level 1 if they could not be read
        RefreshDrillSets();
    }

    /// <summary>The current profile's sets: those read or saved, and those finished and still being saved.</summary>
    private IReadOnlyList<DrillRecord> DrillSets => _drillSaving.Where(s => s.Profile == _profile?.Id)
        .Aggregate(_drillSets, (sets, s) => DrillHistory.Add(sets, s.Save.Set));

    /// <summary>The Home card's last set and the sets in 记录, newest first.</summary>
    private void RefreshDrillSets()
    {
        var sets = DrillHistory.NewestFirst(DrillSets).ToList();
        DrillHome.Text = sets.Count > 0 ? $"Last set: {DrillHistory.Brief(sets[0])}" : "One minute of notes to read and play.";
        DrillStart.IsEnabled = _drillSetsLoaded;
        DrillRecords.Text = sets.Count == 0 ? "No sets yet."
            : string.Join("\n", sets.Take(20).Select(s => $"{s.FinishedAt.ToLocalTime():yyyy-MM-dd HH:mm}    {DrillHistory.Brief(s)}    {s.Answered} answered"));
    }

    private void OnDrillStart(object sender, RoutedEventArgs e) => StartDrill();

    private void OnDrillBack(object sender, RoutedEventArgs e) => GoBack();

    private void StartDrill()
    {
        var level = DrillHistory.StartLevel(DrillSets);
        _drill = new NoteDrill(level, DrillSeed is { } seed ? new Random(seed) : null, DrillSetMs);
        _drillGeneration++;
        _log.Info($"Note reading set started at level {level}");
        DrillSummaryPanel.Visibility = Visibility.Collapsed;
        DrillPlaying.Visibility = Visibility.Visible;
        DrillPlayed.Text = "";
        DrillTime.Value = 1;
        if (_screen != Screen.Drill)
        {
            ShowScreen(Screen.Drill);
        }

        ShowDrillPrompt(); // the minute starts when its first prompt is drawn
    }

    /// <summary>
    /// Shows the next prompt. It is answered (keys count, its time runs) only once it is drawn; the set stops, unsaved, if
    /// it cannot be.
    /// </summary>
    private async void ShowDrillPrompt()
    {
        if (_drill is not { } d)
        {
            return;
        }

        Volatile.Write(ref _drillOpen, 0);
        if (d.Next(Now) is not { } prompt)
        {
            FinishDrill();
            return;
        }

        _drillTint++;
        DrillPlayed.Text = "";
        UpdateDrillStats();
        var generation = _drillGeneration;
        var shown = await DrillStaff.ShowAsync(prompt, RenderDrill);
        if (_closed || generation != _drillGeneration || _drill != d || d.Prompt != prompt)
        {
            return;
        }

        _log.Guard("Drill prompt", () =>
        {
            if (shown == DrillShown.Failed)
            {
                StopUndrawableDrill(DrillStaff.Failure);
            }
            else if (shown == DrillShown.Drawn)
            {
                Advance(); // keys that went down before it was drawn do not answer it
                d.Drawn(Now);
                Volatile.Write(ref _drillOpen, d.Shown);
                _drillTimer?.Start();
            }
        }, ReportFailure);
    }

    private Task<IReadOnlyList<SvgForDirect2D.Page>> RenderDrill(string xml, int width) =>
        _loader is { } loader ? loader.RenderAsync(xml, width) : throw new InvalidOperationException("Verovio is not ready.");

    private void UpdateDrillStats()
    {
        if (_drill is not { } d)
        {
            return;
        }

        DrillLevelText.Text = $"Level {d.Level} · {DrillLevels.Name(d.Level)}";
        DrillStats.Text = d.Answered == 0 ? "0" : $"{d.Answered} · {Math.Round(100.0 * d.RightFirstTry / d.Answered)} %";
    }

    /// <summary>A key went down on the drill screen (piano, computer keyboard or on-screen keys).</summary>
    private void OnDrillPlayed(int pitch, long time)
    {
        if (_drill is not { } d || Volatile.Read(ref _drillOpen) != d.Shown)
        {
            return; // no prompt drawn to answer
        }

        switch (d.Played(pitch, time))
        {
            case DrillAnswer.Wrong wrong:
                DrillPlayed.Text = $"You played {NoteName(wrong.Played)}";
                var tint = ++_drillTint;
                DrillStaff.SetTint(DrillWrongColor);
                UpdateDrillStats();
                AfterDrill(DrillWrongMs, () =>
                {
                    if (tint == _drillTint)
                    {
                        DrillStaff.SetTint(null);
                    }
                });
                break;
            case DrillAnswer.Right right:
                Volatile.Write(ref _drillOpen, 0);
                _log.Debug($"Drill: {right.Prompt.Id} right in {right.ResponseMs} ms{(right.FirstTry ? "" : " after a miss")}" +
                    (right.LevelChange != 0 ? $", level {d.Level}" : ""));
                _drillTint++;
                DrillPlayed.Text = "";
                DrillStaff.SetTint(CurrentColor);
                UpdateDrillStats();
                var generation = _drillGeneration;
                AfterDrill(DrillRightMs, () =>
                {
                    if (generation == _drillGeneration && _drill is not null)
                    {
                        ShowDrillPrompt();
                    }
                });
                break;
        }
    }

    private void OnDrillReleased(int pitch) => _drill?.Released(pitch);

    private async void AfterDrill(int ms, Action action)
    {
        await Task.Delay(ms);
        if (!_closed)
        {
            _log.Guard("Drill", action, ReportFailure);
        }
    }

    private void OnDrillTick()
    {
        var now = Advance(); // notes that arrived before the minute ended still count
        if (_drill is not { } d)
        {
            return;
        }

        if (d.IsOver(now))
        {
            FinishDrill();
            return;
        }

        DrillTime.Value = (double)d.RemainingMs(now) / DrillSetMs;
    }

    private void FinishDrill()
    {
        if (_drill is not { } d)
        {
            return;
        }

        _drillTimer?.Stop();
        _drill = null;
        _drillGeneration++;
        Volatile.Write(ref _drillOpen, 0);
        var set = d.Record(DateTimeOffset.Now);
        _log.Info($"Note reading set finished: {set.Answered} answered, {set.RightFirstTry} right at the first try, level {set.StartLevel} to {set.EndLevel}");
        _ = DrillStaff.ShowAsync(null, RenderDrill);
        DrillPlaying.Visibility = Visibility.Collapsed;
        DrillSummaryPanel.Visibility = Visibility.Visible;
        DrillTime.Value = 0;
        var missed = set.MostMissed();
        DrillSummary.Text = set.Answered == 0 ? "No prompts answered."
            : string.Join("\n", new[]
            {
                $"{set.Answered} answered · {Math.Round(set.Accuracy!.Value * 100)} % right at the first try",
                $"Median {set.MedianMs!.Value / 1000.0:0.0} s",
                $"Level reached: {DrillLevels.Name(set.EndLevel)}",
                missed.Count > 0 ? "Missed most: " + string.Join(", ", missed.Select(m => $"{m.Key} · {m.Value}")) : "",
            }.Where(l => l.Length > 0));
        if (_profile is { } p && DrillHistory.IsValid(set))
        {
            // Closing waits for it (or asks), and until it is written it counts already: Again starts where it ended.
            var save = _pendingSaves.Add(new PendingDrillSave(DrillStoreOf(p), set));
            _drillSaving.Add((p.Id, save));
            RefreshDrillSets();
            _ = SaveDrillSetAsync(p, save);
        }
    }

    private async Task SaveDrillSetAsync(Profile p, PendingDrillSave save)
    {
        var outcome = await save.TryAsync(Timeout.InfiniteTimeSpan);
        if (_closed)
        {
            return;
        }

        _drillSaving.RemoveAll(s => s.Save == save);
        if (outcome == SaveOutcome.Saved && save.State is { } state && _profile?.Id == p.Id)
        {
            _drillSets = state.Sets;
            _drillSetsLoaded = true;
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The note reading sets could not be read", $"They were kept as {aside} in {HistoryDir}; this set starts a new list.");
            }
        }
        else if (outcome != SaveOutcome.Saved)
        {
            Show(InfoBarSeverity.Error, _profile?.Id == p.Id ? "The note reading set was not saved" : $"{p.Name}: the note reading set was not saved",
                save.Error ?? "");
        }

        RefreshDrillSets();
    }

    /// <summary>A prompt could not be engraved or drawn: the set stops there and nothing of it is kept.</summary>
    private void StopUndrawableDrill(string reason)
    {
        if (_drill is null)
        {
            return;
        }

        _log.Info($"Note reading set stopped, a prompt could not be drawn: {reason}; nothing kept");
        _drillTimer?.Stop();
        _drill = null;
        _drillGeneration++;
        Volatile.Write(ref _drillOpen, 0);
        _ = DrillStaff.ShowAsync(null, RenderDrill);
        DrillPlaying.Visibility = Visibility.Collapsed;
        DrillSummaryPanel.Visibility = Visibility.Visible;
        DrillTime.Value = 0;
        DrillSummary.Text = $"The note could not be drawn, so this set was stopped and not saved.\n{reason}";
    }

    /// <summary>Leaving the drill screen: an unfinished set is dropped, nothing of it kept.</summary>
    private void LeaveDrill()
    {
        if (_drill is null)
        {
            return;
        }

        _log.Info("Note reading set left before its end; nothing kept");
        _drillTimer?.Stop();
        _drill = null;
        _drillGeneration++;
        Volatile.Write(ref _drillOpen, 0);
        _ = DrillStaff.ShowAsync(null, RenderDrill);
    }

    /// <summary>
    /// The fake piano that reads notes (test mode): it answers a drill like the next one this profile starts (same level
    /// and seed), each prompt only once it is shown; it misses the first prompt once, then plays the rest right.
    /// </summary>
    private FakePianoScript FakeDrillScript()
    {
        var plan = DrillRehearsal.Plan(new NoteDrill(DrillHistory.StartLevel(DrillSets), new Random(DrillSeed ?? 1)), 7, new HashSet<int> { 1 });
        var steps = new List<FakeStep>();
        var waits = new List<int>();
        foreach (var turn in plan)
        {
            if (turn.Wrong is { } wrong)
            {
                steps.Add(new(400, FakeStepKind.NoteOn, wrong, 70));
                waits.Add(turn.Shown);
                steps.Add(new(120, FakeStepKind.NoteOff, wrong));
            }

            var delay = turn.Wrong is null ? 400 : 700;
            foreach (var pitch in turn.Pitches)
            {
                steps.Add(new(delay, FakeStepKind.NoteOn, pitch, 80));
                waits.Add(turn.Shown);
                delay = 10;
            }

            delay = 100;
            foreach (var pitch in turn.Pitches)
            {
                steps.Add(new(delay, FakeStepKind.NoteOff, pitch));
                delay = 0;
            }
        }

        var next = 0;
        async Task Gate(CancellationToken token)
        {
            var shown = waits[Math.Min(next++, waits.Count - 1)];
            while (Volatile.Read(ref _drillOpen) != shown)
            {
                await Task.Delay(15, token).ConfigureAwait(false);
            }
        }

        return new FakePianoScript(steps, Gate: Gate);
    }
}
