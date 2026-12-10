using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using PianoCoach.Input;
using PianoCoach.Playback;
using PianoCoach.Practice;
using PianoCoach.Score;

namespace PianoCoach.App;

/// <summary>
/// Ear basics, Play it back (docs/ux.md "Play it back", backlog P7): a set of short phrases, each played on the piano (or
/// this PC) and then played back by ear. It runs on the drill screen; its sets are saved per profile in their own file and
/// listed on Home and in 记录. A phrase stops when the window goes to the background and plays again only from Replay,
/// which is then not counted.
/// </summary>
public sealed partial class MainWindow
{
    private const int EarLeadMs = 600;
    private const int EarRightMs = 700;

    private readonly Dictionary<string, EarStore> _earStores = [];
    private IReadOnlyList<EarRecord> _earRead = [];
    private bool _earLoaded;

    // The sets could not be read: Start stays off until Try again reads them, so a failed read is never taken for no sets
    // (a set would start below the level reached) and nothing is saved over the file.
    private bool _earReadFailed;
    private bool _earReading;

    // The drill screen runs a Play it back set (else a drill of _findingKeys' kind).
    private bool _playItBack;
    private EarDrill? _ear;
    private DemoPlayer? _earPlayer;

    // Bumped by every phrase play, stop, set start and end: a play waiting for its lead or its start goes nowhere after it.
    private int _earPlay;

    // The phrase play now sounding or about to: its stop by the app (background, leaving) is not an end of the phrase.
    private bool _earPlaying;

    // The phrase play (_earPlay) the player was started for: a Stopped of an earlier one is not this play's end.
    private int _earStarted;
    private Exception? _earFailure;
    private bool _windowShown = true;

    // The number (EarDrill.Shown) of the phrase waiting to be played back, 0 while none is; the ear's fake piano waits for it.
    private int _earOpen;

    /// <summary>Test mode only: PIANOCOACH_EAR_PHRASES shortens the set.</summary>
    private static int EarPhrases => MidiInputService.FakePianoEnabled
        && int.TryParse(Environment.GetEnvironmentVariable("PIANOCOACH_EAR_PHRASES"), out var n) && n > 0 ? n : EarDrill.Phrases;

    private void InitEar()
    {
        _earPlayer = new DemoPlayer(
            async () => MidiInputService.FakePianoEnabled ? new SilentDemoOutput() : await SynthOutput.OpenAsync(),
            action => OnUi("Phrase", action));
        _earPlayer.Failed += ex => _earFailure ??= ex;
        _earPlayer.Stopped += () => _log.Guard("Phrase", OnPhraseStopped, ReportFailure);
        _input.FakeEarScript = FakeEarScript;
        RefreshEarSets();
    }

    private EarStore EarStoreOf(Profile p)
    {
        if (!_earStores.TryGetValue(p.Id, out var store))
        {
            store = new EarStore(_profiles.EarPath(p));
            _earStores[p.Id] = store;
        }

        return store;
    }

    /// <summary>A profile was chosen: its Play it back sets are read anew; Start waits for them (the level carries over).</summary>
    private async Task LoadEarSetsAsync(Profile p)
    {
        _earRead = [];
        _earLoaded = false;
        _earReadFailed = false;
        _earReading = true;
        RefreshEarSets();
        try
        {
            var state = await EarStoreOf(p).LoadAsync();
            if (_closed || _profile?.Id != p.Id)
            {
                return;
            }

            _earRead = state.Sets;
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The Play it back sets could not be read", $"They were kept as {aside} in {HistoryDir}.");
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ObjectDisposedException)
        {
            if (_closed || _profile?.Id != p.Id)
            {
                return;
            }

            _log.Info($"Play it back sets could not be read: {ex.Message}");
            _earReading = false;
            _earReadFailed = true;
            ShowEarReadFailed(p, ex.Message);
            RefreshEarSets();
            return;
        }

        _earReading = false;
        _earLoaded = true;
        RefreshEarSets();
    }

    /// <summary>The sets could not be read: Try again reads them again, Back closes the notice (Home keeps Try again).</summary>
    private void ShowEarReadFailed(Profile p, string why)
    {
        Show(InfoBarSeverity.Warning, "Could not read the Play it back sets", $"{why} Your sets are kept; try again in a moment.");
        var retry = new Button { Content = "Try again" };
        AutomationProperties.SetAutomationId(retry, "NoticeEarRetry");
        retry.Click += (_, _) =>
        {
            Notice.IsOpen = false;
            RetryEarRead(p);
        };
        var back = new Button { Content = "Back" };
        AutomationProperties.SetAutomationId(back, "NoticeEarBack");
        back.Click += (_, _) => Notice.IsOpen = false;
        Notice.ActionButton = retry;
        Notice.Content = back;
    }

    private void OnEarRetry(object sender, RoutedEventArgs e)
    {
        if (_profile is { } p)
        {
            RetryEarRead(p);
        }
    }

    private void RetryEarRead(Profile p)
    {
        if (_earReading || !_earReadFailed || _profile?.Id != p.Id)
        {
            return;
        }

        _log.Info("Play it back sets are read again");
        _ = LoadEarSetsAsync(p);
    }

    private IReadOnlyList<EarRecord> EarSets => _profile is { } p ? _pendingSaves.WithUnsaved(EarStoreOf(p), _earRead) : _earRead;

    private void RefreshEarSets()
    {
        var sets = EarHistory.NewestFirst(EarSets).ToList();
        EarHome.Text = _earReadFailed ? "Your sets could not be read. Try again to start where you left off."
            : sets.Count > 0 ? $"Last set: {EarHistory.Brief(sets[0])}" : "Short phrases to hear and play back.";
        EarStart.IsEnabled = _earLoaded;
        EarRetry.Visibility = _earReadFailed ? Visibility.Visible : Visibility.Collapsed;
        EarRetry.IsEnabled = !_earReading;
        EarRecords.Text = sets.Count == 0 ? "No sets yet."
            : string.Join("\n", sets.Take(20).Select(s => $"{s.FinishedAt.ToLocalTime():yyyy-MM-dd HH:mm}    {EarHistory.Brief(s)}    {s.Replays} replay{(s.Replays == 1 ? "" : "s")}"));
    }

    private void StartEar()
    {
        if (!_earLoaded)
        {
            return; // Start is enabled only once the sets are read
        }

        _demo.Stop(); // a practice demo never sounds over a phrase
        var level = EarHistory.StartLevel(EarSets);
        _ear = new EarDrill(level, DrillSeed is { } seed ? new Random(seed) : null, EarPhrases);
        _earPlay++;
        _log.Info($"Play it back set started at level {level}");
        DrillStaff.Visibility = Visibility.Collapsed;
        KeysPrompt.Visibility = Visibility.Collapsed;
        EarPrompt.Visibility = Visibility.Visible;
        DrillSummaryPanel.Visibility = Visibility.Collapsed;
        DrillSummary.Text = "";
        DrillPlaying.Visibility = Visibility.Visible;
        DrillPlayed.Text = "";
        DrillTime.Value = 0;
        if (_screen != Screen.Drill)
        {
            ShowScreen(Screen.Drill);
        }
        else
        {
            PageTitle.Text = DrillTitle;
        }

        NextPhrase();
    }

    private string DrillTitle => _playItBack ? "Play it back" : Track.Title;

    private void NextPhrase()
    {
        if (_ear is not { } d)
        {
            return;
        }

        Volatile.Write(ref _earOpen, 0);
        if (d.Next() is not { } phrase)
        {
            FinishEar();
            return;
        }

        DrillPlayed.Text = "";
        EarStarts.Text = $"Starts on {phrase.First.Name}";
        _ = DrillStaff.ShowAsync(null, RenderDrill);
        DrillStaff.Visibility = Visibility.Collapsed;
        UpdateEar();
        PlayPhrase();
    }

    /// <summary>Plays the open phrase after a short lead; on the piano when one is connected, else on this PC (D8).</summary>
    private async void PlayPhrase()
    {
        if (_ear is not { Phrase: { } phrase } d)
        {
            return;
        }

        var play = ++_earPlay;
        _earPlaying = true;
        _earFailure = null;
        Volatile.Write(ref _earOpen, 0);
        UpdateEar();
        await Task.Delay(EarLeadMs);
        if (_closed || play != _earPlay || _ear != d || _earPlayer is not { } player)
        {
            return;
        }

        if (!_windowShown)
        {
            InterruptPhrase(); // hidden during the lead: it waits for Replay
            return;
        }

        var pianoOut = _input.ConnectedOut is { } o && o == _connectedOut ? o : null;
        var actions = new List<DemoAction>();
        for (var i = 0; i < phrase.Pitches.Count; i++)
        {
            actions.Add(new(i * EarDrill.BeatMs, DemoActionKind.NoteOn, phrase.Pitches[i], []));
            actions.Add(new((i + 0.9) * EarDrill.BeatMs, DemoActionKind.NoteOff, phrase.Pitches[i], []));
        }

        _earStarted = play;
        _log.Debug($"Phrase {d.Shown} played {(pianoOut is null ? "on this PC" : "on the piano")}");
        try
        {
            await player.StartAsync(DemoPlan.FromActions(actions), pianoOut is null ? null : new PianoDemoOutput(pianoOut));
        }
        catch (Exception ex) when (ex is InvalidOperationException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException)
        {
            _earFailure ??= ex; // its Stopped follows and stops the set
        }
    }

    /// <summary>
    /// A phrase play ended, its notes released (each note off, then sustain off and All Notes Off, also when a note off
    /// failed). Played to its end the answer starts now; a failed play stops the set; one stopped by the app waits for Replay.
    /// </summary>
    private void OnPhraseStopped()
    {
        if (_ear is not { } d || !_earPlaying || _earStarted != _earPlay)
        {
            return;
        }

        _earPlaying = false;
        if (_earFailure is { } failure)
        {
            StopEar($"The phrase could not be played, so this set was stopped and not saved.\n{failure.Message}");
            return;
        }

        if (_input.ConnectedFakePiano is { } piano)
        {
            // Test mode: the stuck-note check the E2E reads; a played phrase ends with sustain off, then All Notes Off.
            var sent = piano.Received;
            var released = sent.Count >= 2 && sent[^2].SequenceEqual(new byte[] { 0xB0, 64, 0 }) && sent[^1].SequenceEqual(new byte[] { 0xB0, 123, 0 });
            _log.Info($"Phrase {d.Shown} {(released ? "released on the piano: sustain off, all notes off" : "NOT released on the piano")}");
        }

        d.Listened(Now);
        Volatile.Write(ref _earOpen, d.Shown);
        UpdateEar();
    }

    /// <summary>
    /// The window went to the background (minimised or hidden; a window that only lost the focus is still in view): a
    /// phrase sounding or about to stops, and plays again only from Replay.
    /// </summary>
    private void InterruptPhrase()
    {
        if (_ear is not { } d || !_earPlaying)
        {
            return;
        }

        _earPlaying = false;
        _earPlay++;
        _earPlayer?.Stop();
        d.Interrupted();
        _log.Info($"Phrase {d.Shown} stopped: the window was hidden");
        UpdateEar();
    }

    private void OnWindowVisibility(bool shown)
    {
        _windowShown = shown;
        if (!shown)
        {
            InterruptPhrase();
        }
    }

    private void OnEarReplay(object sender, RoutedEventArgs e)
    {
        if (_ear is not { Phrase: not null } d || _earPlaying)
        {
            return; // nothing to replay, or it is playing now
        }

        d.Replay();
        DrillPlayed.Text = "";
        PlayPhrase();
    }

    private async void OnEarShowNotes(object sender, RoutedEventArgs e)
    {
        if (_ear is not { Phrase: { } phrase } d || d.NotesShown)
        {
            return;
        }

        d.ShowNotes();
        UpdateEar();
        DrillStaff.Visibility = Visibility.Visible;
        var shown = await DrillStaff.ShowAsync(EarScore.MusicXml(phrase), phrase.Pitches.Count, EarScore.NoteId,
            $"Phrase: {phrase.Label}", RenderDrill);
        if (shown == DrillShown.Failed && _ear == d && d.Phrase == phrase)
        {
            DrillStaff.Visibility = Visibility.Collapsed;
            Show(InfoBarSeverity.Warning, "The notes could not be drawn", DrillStaff.Failure);
        }
    }

    private void UpdateEar()
    {
        if (_ear is not { } d)
        {
            return;
        }

        DrillLevelText.Text = $"Level {d.Level} · {EarLevels.Name(d.Level)}";
        DrillStats.Text = $"{d.Answered} of {EarPhrases}";
        DrillTime.Value = (double)d.Answered / EarPhrases;
        EarStatus.Foreground = new SolidColorBrush(Microsoft.UI.Colors.Black);
        EarStatus.Text = d.Phrase is null ? "" : _earPlaying ? "Listen…" : d.Answering ? "Your turn" : "Stopped · Replay to hear it";
        EarCount.Text = d.Answering && d.Count > 0 ? $"{d.Count} of {d.Phrase!.Pitches.Count}" : "";
        EarReplay.IsEnabled = d.Phrase is not null && !_earPlaying;
        EarShowNotes.IsEnabled = d.Phrase is not null && !d.NotesShown;
    }

    /// <summary>A key went down while a Play it back set runs.</summary>
    private void OnEarPlayed(int pitch, long time)
    {
        if (_ear is not { } d || Volatile.Read(ref _earOpen) != d.Shown)
        {
            return; // not answering (the phrase plays, or none is open)
        }

        switch (d.Played(pitch, time))
        {
            case EarAnswer.Progress:
                UpdateEar(); // "You played …" stays until the phrase is right or played again
                break;
            case EarAnswer.Wrong wrong:
                DrillPlayed.Text = $"You played {NoteName(wrong.Played)}";
                DrillStaff.SetTint(DrillWrongColor);
                UpdateEar();
                break;
            case EarAnswer.Right right:
                Volatile.Write(ref _earOpen, 0);
                _log.Debug($"Phrase {right.Phrase.Label} right in {right.ResponseMs} ms{(right.FirstTry ? "" : " after a miss")}" +
                    (right.LevelChange != 0 ? $", level {d.Level}" : ""));
                DrillPlayed.Text = "";
                DrillStaff.SetTint(CurrentColor);
                UpdateEar();
                EarStatus.Text = "Right";
                EarStatus.Foreground = new SolidColorBrush(CurrentColor);
                var play = ++_earPlay;
                AfterDrill(EarRightMs, () =>
                {
                    if (play == _earPlay && _ear == d)
                    {
                        NextPhrase();
                    }
                });
                break;
        }
    }

    private void FinishEar()
    {
        if (_ear is not { } d)
        {
            return;
        }

        var set = d.Record(DateTimeOffset.Now);
        EndEar();
        _log.Info($"Play it back set finished: {set.RightFirstTry}/{set.Answered} right at the first try, {set.Replays} replays, level {set.StartLevel} to {set.EndLevel}");
        DrillSummary.Text = string.Join("\n", new[]
        {
            $"{set.RightFirstTry}/{set.Answered} right at the first try",
            $"{set.Replays} replay{(set.Replays == 1 ? "" : "s")}",
            set.MedianMs is { } ms ? $"Median {ms / 1000.0:0.0} s" : "",
            set.StartLevel == set.EndLevel ? $"Level {set.EndLevel} · {EarLevels.Name(set.EndLevel)}"
                : $"Level {set.StartLevel} → {set.EndLevel} · {EarLevels.Name(set.EndLevel)}",
        }.Where(l => l.Length > 0));
        if (_profile is { } p && EarHistory.IsValid(set))
        {
            // Closing waits for it (or asks), and until it is written it counts already: Again starts where it ended.
            var save = _pendingSaves.Add(new PendingEarSave(EarStoreOf(p), set));
            RefreshEarSets();
            _ = SaveEarSetAsync(p, save);
        }
    }

    private async Task SaveEarSetAsync(Profile p, PendingEarSave save)
    {
        var outcome = await save.TryAsync(Timeout.InfiniteTimeSpan);
        if (_closed)
        {
            return;
        }

        if (outcome == SaveOutcome.Saved && save.State is { } state && _profile?.Id == p.Id)
        {
            _earRead = state.Sets;
            _earLoaded = true;
            _earReadFailed = false;
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The Play it back sets could not be read", $"They were kept as {aside} in {HistoryDir}; this set starts a new list.");
            }
        }
        else if (outcome != SaveOutcome.Saved)
        {
            Show(InfoBarSeverity.Error, _profile?.Id == p.Id ? "The Play it back set was not saved" : $"{p.Name}: the Play it back set was not saved",
                save.Error ?? "");
        }

        RefreshEarSets();
    }

    /// <summary>Ends the set on screen: no phrase is open or sounding; the summary shows.</summary>
    private void EndEar()
    {
        _ear = null;
        _earPlay++;
        Volatile.Write(ref _earOpen, 0);
        if (_earPlaying)
        {
            _earPlaying = false;
            _earPlayer?.Stop();
        }

        _ = DrillStaff.ShowAsync(null, RenderDrill);
        DrillStaff.Visibility = Visibility.Collapsed;
        DrillPlaying.Visibility = Visibility.Collapsed;
        DrillSummaryPanel.Visibility = Visibility.Visible;
        DrillTime.Value = 1;
    }

    private void StopEar(string reason)
    {
        if (_ear is null)
        {
            return;
        }

        _log.Info($"Play it back set stopped: {reason.Replace('\n', ' ')}; nothing kept");
        EndEar();
        DrillSummary.Text = reason;
    }

    /// <summary>Leaving the drill screen: an unfinished set is dropped, its phrase stopped, nothing of it kept.</summary>
    private void LeaveEar()
    {
        if (_ear is null)
        {
            return;
        }

        _log.Info("Play it back set left before its end; nothing kept");
        EndEar();
    }

    /// <summary>
    /// The fake piano that plays phrases back (test mode): it answers the set this profile starts next (same level and
    /// seed), each phrase only once it heard it (its notes arrived on the piano) and the app waits for the answer; it
    /// plays a wrong key in the first phrase once, then everything right.
    /// </summary>
    private FakePianoScript FakeEarScript()
    {
        var plan = new EarDrill(EarHistory.StartLevel(EarSets), new Random(DrillSeed ?? 1), EarPhrases);
        var steps = new List<FakeStep>();
        var waits = new List<(int Shown, IReadOnlyList<int> Heard)>();
        var time = 0L;
        while (plan.Next() is { } phrase)
        {
            plan.Listened(time);
            if (plan.Shown == 1)
            {
                var wrong = phrase.Pitches[0] + 1;
                plan.Played(wrong, time);
                steps.Add(new(400, FakeStepKind.NoteOn, wrong, 70));
                waits.Add((plan.Shown, phrase.Pitches));
                steps.Add(new(120, FakeStepKind.NoteOff, wrong));
            }

            foreach (var pitch in phrase.Pitches)
            {
                plan.Played(pitch, time += 300);
                steps.Add(new(300, FakeStepKind.NoteOn, pitch, 80));
                waits.Add((plan.Shown, phrase.Pitches));
                steps.Add(new(150, FakeStepKind.NoteOff, pitch));
            }
        }

        var next = 0;
        async Task Gate(CancellationToken token)
        {
            var (shown, heard) = waits[Math.Min(next++, waits.Count - 1)];
            while (Volatile.Read(ref _earOpen) != shown || !Heard(heard))
            {
                await Task.Delay(15, token).ConfigureAwait(false);
            }
        }

        // The phrase's notes are the last ones the app sent to this piano.
        bool Heard(IReadOnlyList<int> pitches)
        {
            var ons = (_input.ConnectedFakePiano?.Received ?? []).Where(m => m.Length >= 3 && (m[0] & 0xF0) == 0x90 && m[2] > 0).Select(m => (int)m[1]).ToList();
            return ons.Count >= pitches.Count && ons.Skip(ons.Count - pitches.Count).SequenceEqual(pitches);
        }

        return new FakePianoScript(steps, Gate: Gate);
    }
}
