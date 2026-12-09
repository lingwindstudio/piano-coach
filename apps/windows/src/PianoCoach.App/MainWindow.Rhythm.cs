using System.Globalization;
using System.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using PianoCoach.Practice;

namespace PianoCoach.App;

/// <summary>
/// Rhythm practice (docs/ux.md "Rhythm practice", backlog P6): tempo mode where any key is a tap and only the timing is
/// graded. Turning it on or off starts practice again, so a run is graded wholly one way; the run gives no stars, is not
/// recorded as a take, and its report has one row of beats per played measure.
/// </summary>
public sealed partial class MainWindow
{
    /// <summary>The current practice is a rhythm run (set when it is set up, so a later settings change does not regrade it).</summary>
    private bool _rhythmRun;

    private object? _rhythmRowsFor;

    private const double RhythmRowWidth = 320;
    private const double RhythmRowHeight = 26;

    /// <summary>Rhythm only is chosen; it applies in tempo mode.</summary>
    private bool RhythmOn => TempoMode && RhythmCheck?.IsChecked == true;

    /// <summary>Turning rhythm on selects tempo mode and turns off the ladder, chunks and hands in turn; either way practice starts again.</summary>
    private void OnRhythmClick(object sender, RoutedEventArgs e)
    {
        if (_selection.Loading)
        {
            return;
        }

        if (RhythmCheck.IsChecked == true)
        {
            var wasBatch = _batchSettings;
            _batchSettings = true;
            try
            {
                ModeBox.SelectedIndex = 1;
                LadderCheck.IsChecked = false;
                ChunksCheck.IsChecked = false;
                HandsInTurnCheck.IsChecked = false;
            }
            finally
            {
                _batchSettings = wasBatch;
            }
        }

        RememberPieceSettings();
        NewSession(); // even mid-run: a run is graded wholly one way
    }

    /// <summary>
    /// Choosing wait mode or the tempo ladder turns rhythm off; true when it did, so the caller starts practice again
    /// at once, even mid-run, as turning it off directly does (a run is graded wholly one way).
    /// </summary>
    private bool TurnOffRhythmFor(object sender)
    {
        // ModeBox raises SelectionChanged while the XAML is still loading, before RhythmCheck exists.
        if (RhythmCheck is not { IsChecked: true })
        {
            return false;
        }

        if ((ReferenceEquals(sender, ModeBox) && !TempoMode) || (ReferenceEquals(sender, LadderCheck) && LadderCheck.IsChecked == true))
        {
            RhythmCheck.IsChecked = false;
            return true;
        }

        return false;
    }

    private void RefreshRhythm(bool finished)
    {
        var rhythm = _tempo is not null && _rhythmRun;
        RhythmHint.Visibility = Shown(rhythm && _quickFix is null);
        var show = rhythm && finished;
        RhythmRows.Visibility = Shown(show);
        if (!show)
        {
            _rhythmRowsFor = null;
            RhythmRows.Children.Clear();
        }
        else if (!ReferenceEquals(_rhythmRowsFor, _tempo))
        {
            _rhythmRowsFor = _tempo;
            RhythmRows.Children.Clear();
            var rows = Rhythm.Measures(_tempo!.Events, _tempo.Report(_played.Watermark));
            for (var i = 0; i < rows.Count; i++)
            {
                RhythmRows.Children.Add(RhythmRow(rows[i], i));
            }
        }
    }

    /// <summary>"m5: beat 1 on time +3 ms, beat 2 early −80 ms, beat 3 missed; 1 extra tap" (the row's accessible name).</summary>
    internal static string RhythmRowText(RhythmMeasure row)
    {
        var marks = string.Join(", ", row.Marks.Select(m =>
            $"beat {m.Beat.ToString("0.##", CultureInfo.InvariantCulture)} {GradeName(m.Grade).ToLowerInvariant()}" +
            (m.OffsetMs is { } o ? $" {o.ToString("+0;-0;0", CultureInfo.InvariantCulture)} ms" : "")));
        return $"m{row.Measure}{(row.Occurrence > 1 ? $" ({Ordinal(row.Occurrence)} time)" : "")}: {marks}" +
            (row.ExtraTaps > 0 ? $"; {row.ExtraTaps} extra tap{(row.ExtraTaps == 1 ? "" : "s")}" : "");
    }

    /// <summary>One measure: each event a mark at its beat, above the line when early, below when late, on it when on time, hollow when missed.</summary>
    private static Grid RhythmRow(RhythmMeasure row, int index)
    {
        var grid = new Grid { ColumnSpacing = 8 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(48) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(RhythmRowWidth) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var secondary = (Brush)Application.Current.Resources["TextFillColorSecondaryBrush"];
        var label = new TextBlock
        {
            Text = $"m{row.Measure}{(row.Occurrence > 1 ? $" ({row.Occurrence})" : "")}",
            FontSize = 12,
            VerticalAlignment = VerticalAlignment.Center,
        };
        // The grid has no automation peer; the label carries the whole row for screen readers and the E2E test.
        AutomationProperties.SetAutomationId(label, $"RhythmRow{index}");
        AutomationProperties.SetName(label, RhythmRowText(row));
        grid.Children.Add(label);

        var canvas = new Canvas { Width = RhythmRowWidth, Height = RhythmRowHeight };
        canvas.Children.Add(new Line { X1 = 0, X2 = RhythmRowWidth, Y1 = RhythmRowHeight / 2, Y2 = RhythmRowHeight / 2, Stroke = secondary, StrokeThickness = 1 });
        var span = Math.Max(4, Math.Ceiling(row.Marks.Count == 0 ? 0 : row.Marks.Max(m => m.Beat)));
        foreach (var m in row.Marks)
        {
            const double size = 8;
            var brush = (Brush)Application.Current.Resources[m.Grade switch
            {
                TempoGrade.OnTime => "SystemFillColorSuccessBrush",
                TempoGrade.Missed => "SystemFillColorCriticalBrush",
                _ => "SystemFillColorCautionBrush",
            }];
            var dot = new Ellipse
            {
                Width = size,
                Height = size,
                Stroke = brush,
                StrokeThickness = 1.5,
                Fill = m.Grade == TempoGrade.Missed ? null : brush,
            };
            var y = RhythmRowHeight / 2 + m.Grade switch { TempoGrade.Early => -7, TempoGrade.Late => 7, _ => 0 } - size / 2;
            Canvas.SetLeft(dot, 4 + (m.Beat - 1) / span * (RhythmRowWidth - 8 - size));
            Canvas.SetTop(dot, y);
            ToolTipService.SetToolTip(dot, $"{GradeName(m.Grade)}{(m.OffsetMs is { } o ? $" {o:+0;-0;0} ms" : "")} · beat {m.Beat:0.##}");
            canvas.Children.Add(dot);
        }

        Grid.SetColumn(canvas, 1);
        grid.Children.Add(canvas);
        if (row.ExtraTaps > 0)
        {
            var extra = new TextBlock { Text = $"+{row.ExtraTaps} extra", FontSize = 12, VerticalAlignment = VerticalAlignment.Center, Foreground = secondary };
            Grid.SetColumn(extra, 2);
            grid.Children.Add(extra);
        }

        return grid;
    }

    private static string FormatRhythmReport(TempoReport r)
    {
        var sb = new StringBuilder();
        var t = r.Timing;
        sb.AppendLine(CultureInfo.CurrentCulture, $"Taps       {r.CompletedEvents} of {r.TotalEvents} events tapped");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Timing     {t.OnTime} on time, {t.Early} early, {t.Late} late, {t.Missed} missed");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Offset     mean {t.MeanOffsetMs:+0;-0;0} ms, mean size {t.MeanAbsOffsetMs:0} ms");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Extra taps {r.WrongNoteCount}");
        sb.AppendLine(CultureInfo.CurrentCulture, $"Time       {Durations.Clock(r.ElapsedMs)}");
        return sb.ToString();
    }
}
