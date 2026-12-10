using System.Globalization;
using System.Text;
using Microsoft.UI.Xaml;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// The tempo ladder (spec/matching-rules.md R11): tempo-mode passes at 60–100 % of the chosen tempo, one after another,
/// moving up after two clean passes in a row and down after two with mistakes. The ladder session is saved as one entry.
/// </summary>
public sealed partial class MainWindow
{
    private TempoLadder? _ladder;
    private readonly List<TempoReport> _ladderPasses = [];
    private Func<int, TempoSession>? _ladderRun;

    /// <summary>Ladder sessions being saved, which may not be in the loaded history yet.</summary>
    private readonly LadderEnds _ladderEnds = new();

    private bool LadderOn => TempoMode && LadderCheck.IsChecked == true;

    /// <summary>R11.5: the end step of this profile's latest saved ladder session on the piece, otherwise step 1.</summary>
    private int LadderStartStep(string scoreId) => _ladderEnds.StartStep(CurrentStore, scoreId, _entries);

    /// <summary>
    /// Once the history is read (after a profile switch) or changed (a save settled, a delete, clear all), a ladder session
    /// that has not started yet starts again at the step the history now gives (R11.5).
    /// </summary>
    private void RefreshLadderStart()
    {
        if (_ladder is { Passes: 0 } ladder && _ladderRun is { } run && _tempo is { Started: false } && _setup is { } s
            && s.Store == CurrentStore && LadderStartStep(s.ScoreId) != ladder.Step)
        {
            _tempo = StartLadder(ladder.Target, run);
            ResetPracticeView();
        }
    }

    /// <summary>Sets up a ladder session whose passes are made by <paramref name="run"/>; returns its first pass.</summary>
    private TempoSession StartLadder(int target, Func<int, TempoSession> run)
    {
        _ladder = new TempoLadder(target, _setup is { } s ? LadderStartStep(s.ScoreId) : 1);
        _ladderRun = run;
        return run(_ladder.Percent);
    }

    private void ClearLadder()
    {
        _ladder = null;
        _ladderRun = null;
        _ladderPasses.Clear();
    }

    /// <summary>R11.3: records the finished pass; returns true if the ladder goes on with another pass.</summary>
    private bool NextLadderPass(TempoSession tempo)
    {
        if (_ladder is not { Finished: false } ladder || _ladderRun is null)
        {
            return false;
        }

        var report = tempo.Report(_played.Watermark);
        _ladderPasses.Add(report);
        var clean = TempoLadder.IsClean(report);
        ladder.Record(clean);
        var t = report.Timing;
        LastResultText.Text = $"Pass {ladder.Passes} {(clean ? "clean" : "with mistakes")}: {report.WrongNoteCount} wrong, {t.Missed} missed.";
        if (ladder.Finished)
        {
            return false;
        }

        if (_pendingSetup)
        {
            NewSession(); // the changed settings start a new ladder session; this one is saved as stopped
            return true;
        }

        // R11.2: the next pass starts at once with its own count-in, once the input of this one is handed out.
        var next = _ladderRun(ladder.Percent);
        _tempo = next;
        _reportHotspots = null;
        OnUi("Next ladder pass", () =>
        {
            if (ReferenceEquals(_tempo, next) && !next.Started)
            {
                StartTempo(next);
            }
        });
        return true;
    }

    /// <summary>The saved entry of the ladder session (R11.7), or null before a pass finished.</summary>
    private HistoryEntry? LadderEntry(SessionSetup s) =>
        _ladder is { } ladder
            && PracticeHistory.FromLadder(Guid.NewGuid().ToString("N"), s.ScoreId, s.ScoreTitle, s.Hands, s.Section, ladder, _ladderPasses, DateTimeOffset.Now) is { } entry
            ? WithEvenness(entry, _ladderPasses)
            : null;

    private void RememberLadderEnd(SessionSetup s, HistoryEntry entry)
    {
        if (s.Store is { } store)
        {
            _ladderEnds.Saving(store, entry);
        }
    }

    /// <summary>"Pass 4 · 68 % · step 4 of 5" (R11.6).</summary>
    private string LadderProgress() =>
        _ladder is { } l ? $"Pass {(l.Finished ? l.Passes : l.Passes + 1)} · {l.Percent} % · step {l.Step} of {TempoLadder.StepCount} · " : "";

    /// <summary>R11.8: "Reached 68 % of 75 %" or "Not yet reached the first step", then the passes' summed counts.</summary>
    private string FormatLadderReport(TempoLadder ladder)
    {
        var sb = new StringBuilder();
        var record = ladder.ToRecord();
        sb.AppendLine(record?.Reached is { } r ? $"Reached {r} % of {ladder.Target} %" : "Not yet reached the first step");
        var passes = _ladderPasses;
        sb.AppendLine(CultureInfo.CurrentCulture, $"Passes     {passes.Count}, {passes.Count(TempoLadder.IsClean)} clean");
        if (record is not null)
        {
            sb.AppendLine(CultureInfo.CurrentCulture, $"Steps      {string.Join(" → ", record.Steps.Select(s => $"{s.Percent} % ×{s.Passes}"))}");
        }

        var completed = passes.Sum(p => p.CompletedEvents);
        var firstTry = passes.Sum(p => p.FirstTryEvents);
        sb.AppendLine(CultureInfo.CurrentCulture, $"Accuracy   {(completed == 0 ? 0 : (double)firstTry / completed):P0}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Wrong      {passes.Sum(p => p.WrongNoteCount)}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Timing     {passes.Sum(p => p.Timing.OnTime)} on time, {passes.Sum(p => p.Timing.Early)} early, " +
            $"{passes.Sum(p => p.Timing.Late)} late, {passes.Sum(p => p.Timing.Missed)} missed");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Time       {Durations.Clock(passes.Sum(p => p.ElapsedMs))}");
        return sb.ToString();
    }

    private void SyncLadderVisibility() => LadderCheck.Visibility = TempoMode ? Visibility.Visible : Visibility.Collapsed;
}
