using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// Count-in and metronome (spec/matching-rules.md R14). Tempo mode always counts in one bar and, with the metronome on,
/// clicks on every quarter of the played measures. Wait mode counts in only with the metronome on, before the first pass
/// and after a restart; a note ends that count-in. Clicks go to the app's own audio (Metronome), never to the piano.
/// </summary>
public sealed partial class MainWindow
{
    private IReadOnlyList<PlayedMeasure> _playedMeasures = [];
    private TempoPoint[] _clickMap = [];

    /// <summary>The clicks of the running tempo run: the count-in, then the metronome's when it was on at the start.</summary>
    private List<Click> _clicks = [];
    private int _countInBeats;

    private ClickPlan? _waitCountIn;
    private int _waitClick;
    private double _waitCountInMs;
    private long _waitCountInTick;
    private DispatcherQueueTimer? _countInTimer;

    private bool MetronomeOn => MetronomeCheck.IsChecked == true;

    private int TempoPercentSetting => double.IsNaN(TempoBox.Value) ? 100 : (int)Math.Round(TempoBox.Value);

    /// <summary>Reads the score's played measures and tempo map for the clicks (R14.1).</summary>
    private void ReadClickTrack()
    {
        _playedMeasures = _score is null ? [] : [.. _score.Timeline.PlayedMeasures().Select(m => new PlayedMeasure(m.Measure, m.Occurrence, m.Quarter, m.Length))];
        _clickMap = _score is null ? [] : [.. _score.Timeline.TempoMap.Select(t => new TempoPoint(t.Quarter, t.Bpm))];
    }

    /// <summary>R14.2: the count-in length of a section's expected events.</summary>
    private int CountInBeats(IReadOnlyList<PracticeEvent> selected) => ClickTrack.CountInBeats(ClickTrack.Played(selected, _playedMeasures));

    private ClickPlan PlanClicks(IReadOnlyList<PracticeEvent> events, int percent) =>
        ClickTrack.Plan(events, _playedMeasures, _clickMap, _score?.Timeline.Tempo ?? TempoSession.DefaultMarkedBpm, percent);

    /// <summary>R14.3–R14.4, R14.7: the clicks of a tempo run, with the metronome setting as it is at its start.</summary>
    private void PlanTempoClicks(TempoSession tempo)
    {
        var plan = PlanClicks(tempo.Events, tempo.TempoPercent);
        _countInBeats = plan.CountInBeats;
        _clicks = [.. plan.CountIn, .. MetronomeOn ? plan.Clicks : []];
        _nextClick = 0;
        _metronome.ResetCount();
    }

    /// <summary>Gives the clicks due by song time <paramref name="song"/>; a click held up by more than a beat is left out.</summary>
    private bool GiveClicks(IReadOnlyList<Click> clicks, ref int next, double song, double beatMs)
    {
        var given = false;
        while (next < clicks.Count && clicks[next].TimeMs <= song)
        {
            if (song - clicks[next].TimeMs <= beatMs)
            {
                _metronome.Click(clicks[next].Accent);
            }

            next++;
            given = true;
        }

        return given;
    }

    /// <summary>Count-in clicks given so far in the running tempo run.</summary>
    private int CountInGiven => Math.Min(_nextClick, _countInBeats);

    // ---- Wait mode (R14.5) ----

    /// <summary>Starts the wait-mode count-in of a new or restarted session when the metronome is on.</summary>
    private async void StartWaitCountIn()
    {
        StopWaitCountIn();
        if (_session is not { Finished: false, PassStarted: false } session || !MetronomeOn || session.Events.Count == 0)
        {
            return;
        }

        // A chunk step counts in from its own first event.
        var plan = PlanClicks([.. session.Events.Skip(session.CurrentIndex)], Math.Clamp(TempoPercentSetting, 1, 1000));
        _waitCountIn = plan;
        _waitClick = 0;
        _waitCountInMs = 0;
        _waitCountInTick = Environment.TickCount64;
        _metronome.ResetCount();
        if (_countInTimer is null)
        {
            _countInTimer = DispatcherQueue.CreateTimer();
            _countInTimer.Interval = TimeSpan.FromMilliseconds(10);
            _countInTimer.Tick += (_, _) => _log.Guard("Count-in tick", OnWaitCountInTick, ReportFailure);
        }

        if (await _metronome.OpenAsync() is { } problem)
        {
            Show(InfoBarSeverity.Warning, "Metronome", problem);
        }

        if (ReferenceEquals(_waitCountIn, plan))
        {
            _waitCountInTick = Environment.TickCount64;
            _countInTimer.Start();
            OnWaitCountInTick();
        }
    }

    private void StopWaitCountIn()
    {
        _countInTimer?.Stop();
        _waitCountIn = null;
    }

    /// <summary>The count-in waits while the practice is held (paused, demo, settings, another screen).</summary>
    private bool WaitCountInHeld => _screen != Screen.Practice || _settingsOpen || _demo.Active || _selection.Loading || PracticePaused;

    private void OnWaitCountInTick()
    {
        if (_waitCountIn is not { } plan || _session is null || _tempo is not null)
        {
            StopWaitCountIn();
            return;
        }

        var now = Environment.TickCount64;
        var held = WaitCountInHeld;
        if (!held)
        {
            _waitCountInMs += now - _waitCountInTick;
        }

        _waitCountInTick = now;
        if (held)
        {
            return;
        }

        var given = GiveClicks(plan.CountIn, ref _waitClick, _waitCountInMs, plan.BeatMs);
        if (_waitCountInMs >= plan.FirstEventMs)
        {
            EndWaitCountIn();
        }
        else if (given)
        {
            LastResultText.Text = $"Count-in {_waitClick}/{plan.CountInBeats}";
            Refresh();
        }
    }

    /// <summary>The count-in is over (played through, or a note was played during it: R14.5).</summary>
    private void EndWaitCountIn()
    {
        if (_waitCountIn is null)
        {
            return;
        }

        StopWaitCountIn();
        if (LastResultText.Text.StartsWith("Count-in", StringComparison.Ordinal))
        {
            LastResultText.Text = "";
        }

        Refresh();
    }

    /// <summary>"Count-in 3 beats · metronome on · 3 clicks" for wait mode.</summary>
    private void RefreshWaitClicks()
    {
        if (_session is null || !MetronomeOn && _metronome.Clicks == 0)
        {
            return;
        }

        var beats = _waitCountIn?.CountInBeats ?? (_session.Events.Count > 0 ? CountInBeats(_session.Events) : 0);
        TempoInfo.Text = $"Count-in {beats} beats{(_waitCountIn is null ? "" : " (counting in)")} · metronome {(MetronomeOn ? "on" : "off")} · " +
            $"{_metronome.Clicks} click{(_metronome.Clicks == 1 ? "" : "s")}{(MidiInputService.FakePianoEnabled ? " (silent in test mode)" : "")}";
    }

    private void OnMetronomeClick(object sender, RoutedEventArgs e)
    {
        SyncTempoBox();
        RememberPieceSettings();
    }

    /// <summary>The tempo setting is shown in tempo mode and, for the count-in, in wait mode with the metronome on.</summary>
    private void SyncTempoBox() => TempoBox.Visibility = TempoMode || MetronomeOn ? Visibility.Visible : Visibility.Collapsed;
}
