using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// W33 (R10.8, R14.7): each profile's practice settings per piece, saved to piece-settings.json and put back on the
/// settings card when the piece opens or the profile changes. A piece without saved settings starts from the defaults.
/// </summary>
public sealed partial class MainWindow
{
    private PieceSettingsStore? _pieceSettingsStore;

    private PieceSettingsStore PieceSettingsStore => _pieceSettingsStore ??= new PieceSettingsStore(Path.Combine(HistoryDir, "piece-settings.json"));

    private string? PieceSettingsKey => _selection.CurrentKey is ScoreEntry entry ? ScoreIdOf(entry) : null;

    /// <summary>The card's settings now; the defaults for a card that shows something it cannot keep.</summary>
    private PieceSettings CardSettings()
    {
        static int Whole(NumberBox box, int fallback) => double.IsNaN(box.Value) ? fallback : (int)Math.Round(box.Value);
        var from = Whole(FromBox, 1);
        return new PieceSettings(
            HandsBox.SelectedIndex switch { 1 => "Right", 2 => "Left", _ => "Both" },
            SectionCheck.IsChecked == true,
            from,
            Whole(FromPassBox, 1),
            Math.Max(from, Whole(ToBox, from)),
            TempoMode ? "Tempo" : "Wait",
            Math.Clamp(Whole(GoalBox, PracticeSession.DefaultGoal), 1, 100),
            Math.Clamp(Whole(TempoBox, 100), PieceSettings.MinTempo, PieceSettings.MaxTempo),
            MetronomeCheck.IsChecked == true,
            LadderCheck.IsChecked == true,
            ChunksCheck.IsChecked == true,
            HandsInTurnCheck.IsChecked == true && ChunksCheck.IsChecked != true);
    }

    /// <summary>Saves the card for the active profile and the current piece, after the user changed it.</summary>
    private void RememberPieceSettings()
    {
        if (_profile is not { } p || PieceSettingsKey is not { } key || _score is null || _selection.Loading)
        {
            return;
        }

        if (!PieceSettingsStore.Remember(p.Id, key, CardSettings()) && PieceSettingsStore.NewSaveFailure)
        {
            Show(InfoBarSeverity.Warning, "Practice settings not saved",
                $"They apply now but could not be remembered for next time: {PieceSettingsStore.LastError}");
        }
    }

    /// <summary>
    /// Puts the active profile's saved settings for the current piece on the card (the defaults if there are none),
    /// fitted to the piece's measures. The caller starts the new session; no change handler runs meanwhile.
    /// </summary>
    private void ApplyPieceSettings()
    {
        if (_score is null)
        {
            return;
        }

        var saved = _profile is { } p && PieceSettingsKey is { } key ? PieceSettingsStore.For(p.Id, key) : null;
        var first = (int)FromBox.Minimum;
        var last = (int)ToBox.Maximum;
        var s = saved ?? new PieceSettings("Both", false, Math.Max(first, 1), 1, last, "Wait", PracticeSession.DefaultGoal, 100,
            false, false, false, false);
        var wasBatch = _batchSettings;
        _batchSettings = true;
        try
        {
            HandsBox.SelectedIndex = s.Hands switch { "Right" => 1, "Left" => 2, _ => 0 };
            ModeBox.SelectedIndex = s.Mode == "Tempo" ? 1 : 0;
            GoalBox.Value = s.Goal;
            TempoBox.Value = s.TempoPercent;
            var from = Math.Clamp(s.From, first, last);
            FromBox.Value = from;
            ToBox.Value = Math.Clamp(s.To, from, last);
            FromPassBox.Value = Math.Clamp(s.FromPass, 1, (int)FromPassBox.Maximum);
            SectionCheck.IsChecked = s.SectionOn;
            MetronomeCheck.IsChecked = s.Metronome;
            LadderCheck.IsChecked = s.Ladder;
            ChunksCheck.IsChecked = s.Chunks;
            HandsInTurnCheck.IsChecked = s.HandsInTurn && !s.Chunks;
        }
        finally
        {
            _batchSettings = wasBatch;
        }

        SyncHandsInTurn();
        SyncTempoBox();
        SyncLadderVisibility();
    }
}
