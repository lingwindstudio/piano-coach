using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>Practice history (R4.4): finished sessions are kept per profile (history-{id}.json, W16) on this PC only, never uploaded.</summary>
public sealed partial class MainWindow
{
    /// <summary>
    /// The app's data folder (history, settings, logs, imported scores, OMR work folders): PIANOCOACH_DATA_DIR if set
    /// (real or test mode, for an isolated install), else %LOCALAPPDATA%\PianoCoach. The only place the app resolves a
    /// per-user folder; everything it writes is under this one (<c>DataIsolationTests</c>).
    /// </summary>
    internal static string DataDir { get; } =
        Environment.GetEnvironmentVariable("PIANOCOACH_DATA_DIR") is { Length: > 0 } data
            ? Path.GetFullPath(data)
            : Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "PianoCoach");

    /// <summary><see cref="DataDir"/>; in test mode PIANOCOACH_HISTORY_DIR can point it at a scratch folder.</summary>
    internal static string HistoryDir { get; } =
        MidiInputService.FakePianoEnabled && Environment.GetEnvironmentVariable("PIANOCOACH_HISTORY_DIR") is { Length: > 0 } dir
            ? dir
            : DataDir;

    private bool _historyLoaded;
    private bool _closed;

    /// <summary>What a session was set up with, kept for its history entry.</summary>
    private sealed record SessionSetup(HistoryStore? Store, string ScoreId, string ScoreTitle, string Hands, Section? Section, int Goal, int TempoPercent);

    private SessionSetup? _setup;
    private bool _historySaved;

    private static string ScoreIdOf(ScoreEntry entry) =>
        IsScale(entry) ? entry.Piece.Id : entry.Piece.Source == "private" ? "private:" + entry.Piece.Id : (entry.Imported ? "imported:" : "bundled:") + Path.GetFileName(entry.Path);

    /// <summary>A row of the history list; its text is also its UI Automation name.</summary>
    private sealed record HistoryRow(HistoryEntry Entry)
    {
        public override string ToString()
        {
            var e = Entry;
            var time = TimeSpan.FromMilliseconds(e.DurationMs);
            var result = e.Ladder is { } l
                ? (l.Reached is { } r ? $"reached {r}% of {l.Target}%" : "not yet reached the first step") + $" in {e.Passes} passes{(l.Complete ? ", complete" : "")}"
                : e.Mode == PracticeMode.Tempo && e.Timing is { } t
                ? $"{t.OnTime} on time, {t.Early} early, {t.Late} late, {t.Missed} missed"
                : e.Chunks is { Completed: false } c
                ? $"stopped at step {c.Steps.Count} after {e.Passes} passes, {e.CleanPasses} clean"
                : e.HandsInTurn is { Completed: false, Stages: [.., var last] }
                ? $"stopped at the {(last.Hands == HandsInTurn.Both ? "both hands" : $"{last.Hands} hand")} stage after {e.Passes} passes, {e.CleanPasses} clean"
                : e.GoalReached ? $"goal reached ({e.CleanPasses} of {e.Passes} passes clean)" : $"stopped after {e.Passes} passes, {e.CleanPasses} clean";
            var mode = e.Ladder is not null ? $"Tempo ladder {e.TempoPercent}%" : e.Rhythm ? $"Rhythm {e.TempoPercent}%" : e.Mode == PracticeMode.Tempo ? $"Tempo {e.TempoPercent}%" : e.Chunks is not null ? "Wait, in chunks" : e.HandsInTurn is not null ? "Wait, hands in turn" : "Wait";
            var part = (e.Section is { } s ? $"m{s.From}–{s.To}" : "whole score") + (e.Hands == "Both" ? "" : $", {e.Hands.ToLowerInvariant()} hand");
            var evenness = e.EvennessMs is { } ms ? $" · evenness ±{ms} ms" : "";
            return $"{e.FinishedAt.ToLocalTime():yyyy-MM-dd HH:mm} · {e.ScoreTitle} ({part}) · {mode} · {result}{evenness} · " +
                $"{e.Accuracy:P0}, {e.WrongNotes} {(e.Rhythm ? "extra" : "wrong")}, {Durations.Clock(time)}" + (e.Rhythm ? "" : $" · {Stars.Text(Stars.For(e))}");
        }
    }

    private void RememberSetup(Section? section, int goal)
    {
        _historySaved = false;
        _setup = _selection.CurrentKey is ScoreEntry entry
            ? new SessionSetup(CurrentStore, ScoreIdOf(entry), entry.Title, HandsInTurnOn ? "Both" : HandsBox.SelectedItem as string ?? "Both", section, goal,
                double.IsNaN(TempoBox.Value) ? 100 : (int)Math.Round(TempoBox.Value))
            : null;
    }

    /// <summary>Saves the session that has just finished, once.</summary>
    private void SaveFinishedSession()
    {
        if (_historySaved || _setup is not { } s)
        {
            return;
        }

        var id = Guid.NewGuid().ToString("N");
        var entry = _ladder is not null ? LadderEntry(s)
            : _tempo is { } rhythm && _rhythmRun
            ? PracticeHistory.FromRhythm(id, s.ScoreId, s.ScoreTitle, s.Hands, s.Section, rhythm.TempoPercent, rhythm.Report(_played.Watermark), DateTimeOffset.Now)
            : _tempo is { } tempo && tempo.Report(_played.Watermark) is var report
            ? PracticeHistory.FromTempo(id, s.ScoreId, s.ScoreTitle, s.Hands, s.Section, tempo.TempoPercent, report, DateTimeOffset.Now) is { } run
                ? WithEvenness(run, [report]) : null
            : _session is { } session
                ? PracticeHistory.FromWait(id, s.ScoreId, s.ScoreTitle, s.Hands, s.Section, s.Goal, session.Report(_played.Watermark), DateTimeOffset.Now,
                    chunks: session.ChunksRecord(), handsInTurn: session.HandsRecord())
                : null;
        if (entry is null)
        {
            return;
        }

        _historySaved = true;
        RememberLadderEnd(s, entry);
        if (s.Store == CurrentStore && !entry.Rhythm) // P6: a rhythm run gives no stars
        {
            ShowStars(entry);
        }

        if (s.Store is { } store)
        {
            _ = LeaveSaveAsync(_pendingSaves.Add(new PendingSave(store, entry))); // closing waits for it too
        }
    }

    /// <summary>
    /// Saves the wait-mode practice the player is leaving (restart, another score or setting, another profile) if it has a
    /// completed pass and was not saved yet (R4.4). A failure is shown, also when it was another profile's history.
    /// </summary>
    private void SaveStoppedSession()
    {
        if (StoppedSave() is { } save)
        {
            _ = LeaveSaveAsync(_pendingSaves.Add(save));
        }
    }

    /// <summary>
    /// Writes a finished or left practice in the background. It stays in <see cref="_pendingSaves"/> until it is written, so closing the
    /// window waits for it (or asks) even when the new practice has nothing to save.
    /// </summary>
    private async Task LeaveSaveAsync(PendingSave save)
    {
        const string failure = "Could not save this session to the history";
        var outcome = await save.TryAsync(Timeout.InfiniteTimeSpan);
        if (_closed)
        {
            return;
        }

        if (outcome == SaveOutcome.Saved && save.Store == CurrentStore)
        {
            await LoadHistoryAsync();
        }

        // Saved (and re-read) or failed: from now on the history alone says where the ladder starts (R11.5).
        _ladderEnds.Settled(save.Store, save.Entry);
        if (_closed)
        {
            return;
        }

        RefreshLadderStart();
        if (outcome == SaveOutcome.Saved)
        {
            return;
        }

        if (save.Store == CurrentStore)
        {
            Show(InfoBarSeverity.Error, failure, save.Error ?? "");
        }
        else
        {
            // A profile the player just left (its stopped practice is saved after the switch): say whose it was.
            Show(InfoBarSeverity.Warning, $"{OwnerOf(save.Store)}: {failure}", save.Error ?? "");
        }
    }

    /// <summary>The report of the wait-mode practice being left, if R4.4 saves it (marked as saved: the caller saves it).</summary>
    private PendingSave? StoppedSave()
    {
        if (_historySaved || _setup is not { } s)
        {
            return null;
        }

        // A ladder session is saved with its finished passes; the pass in progress is dropped (R11.4).
        var entry = _ladder is not null ? LadderEntry(s)
            : _tempo is null && _session is { Finished: false } session
                ? PracticeHistory.FromWait(Guid.NewGuid().ToString("N"), s.ScoreId, s.ScoreTitle, s.Hands, s.Section, s.Goal,
                    session.Report(_played.Watermark), DateTimeOffset.Now, stopped: true, chunks: session.ChunksRecord(), handsInTurn: session.HandsRecord())
                : null;
        if (entry is null || s.Store is not { } store)
        {
            return null;
        }

        _historySaved = true;
        RememberLadderEnd(s, entry);
        return new PendingSave(store, entry);
    }

    private Task LoadHistoryAsync() => ChangeHistoryAsync(CurrentStore, null, "Could not read the practice history");

    /// <summary>Applies a change on a worker (the store runs one at a time and always on the saved history), then shows the result.</summary>
    private async Task ChangeHistoryAsync(HistoryStore? store, Func<IReadOnlyList<HistoryEntry>, IReadOnlyList<HistoryEntry>>? change, string failure)
    {
        if (store is null)
        {
            return;
        }

        try
        {
            var state = await store.UpdateAsync(change);
            if (_closed || store != CurrentStore)
            {
                return; // another profile's history: saved, not shown
            }

            _historyLoaded = true;
            _entries = state.Entries;
            ShowHistory(state.Entries);
            RefreshToday();
            RefreshScalesHome();
            if (_screen == Screen.Scales)
            {
                RefreshScales();
            }

            RefreshLadderStart();
            if (state.SetAsideAs is { } aside)
            {
                Show(InfoBarSeverity.Warning, "The practice history could not be read", $"It was kept as {aside} in {HistoryDir} and a new history was started.");
            }
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or ObjectDisposedException)
        {
            if (_closed)
            {
                return;
            }

            if (store == CurrentStore)
            {
                Show(InfoBarSeverity.Error, failure, ex.Message);
                if (!_historyLoaded)
                {
                    HistoryStatus.Text = "The history could not be read.";
                }
            }
            else
            {
                Show(InfoBarSeverity.Warning, $"{OwnerOf(store)}: {failure}", ex.Message);
            }
        }
    }

    private void ShowHistory(IReadOnlyList<HistoryEntry> entries)
    {
        HistoryList.ItemsSource = entries.Select(e => new HistoryRow(e)).ToList();
        HistoryStatus.Text = entries.Count == 0
            ? "No finished sessions yet. They are kept on this PC only."
            : $"{entries.Count} finished session{(entries.Count == 1 ? "" : "s")}, kept on this PC only.";
        ClearHistoryButton.IsEnabled = entries.Count > 0;
        DeleteHistoryButton.IsEnabled = false;
    }

    private void OnHistorySelectionChanged(object sender, SelectionChangedEventArgs e) =>
        DeleteHistoryButton.IsEnabled = HistoryList.SelectedItem is HistoryRow;

    private async void OnDeleteHistory(object sender, RoutedEventArgs e)
    {
        if (HistoryList.SelectedItem is not HistoryRow row)
        {
            return;
        }

        DeleteHistoryButton.IsEnabled = false;
        await ChangeHistoryAsync(CurrentStore, list => PracticeHistory.Remove(list, row.Entry.Id), "Could not delete the session");
    }

    private async void OnClearHistory(object sender, RoutedEventArgs e)
    {
        var confirm = new ContentDialog
        {
            XamlRoot = Content.XamlRoot,
            RequestedTheme = Root.RequestedTheme,
            Title = "Clear the practice history?",
            Content = $"This deletes every saved session of {_profile?.Name ?? "this profile"} from this PC. Other profiles and your scores are not touched.",
            PrimaryButtonText = "Clear all",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await confirm.ShowAsync() != ContentDialogResult.Primary)
        {
            return;
        }

        await ChangeHistoryAsync(CurrentStore, _ => [], "Could not clear the history");
    }
}
