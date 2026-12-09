using PianoCoach.Practice;

namespace PianoCoach.Playback;

/// <summary>Plays a take back (docs/ux.md "Record and compare") through the demo player, and Compare: the take, a pause, then the demo.</summary>
public static class TakePlayback
{
    /// <summary>The pause of Compare between the take and the demo.</summary>
    public const double ComparePauseMs = 1000;

    /// <summary>
    /// <paramref name="take"/> as played back (<see cref="Takes.PlaybackEvents"/>): its notes with their velocities, the pedal
    /// down from 64, and its cursor moves as <see cref="DemoActionKind.Cursor"/> with the drawn notes
    /// <paramref name="cursorNotes"/> gives for an expected event (moves to an event it does not know are left out). With
    /// <paramref name="then"/> (Compare), that plan's actions follow after <see cref="ComparePauseMs"/>, from
    /// <c>DemoFromMs</c>; <paramref name="then"/> is used up.
    /// </summary>
    public static (DemoPlan Plan, double DemoFromMs) Plan(Take take, Func<int, IReadOnlyList<string>?> cursorNotes, DemoPlan? then = null)
    {
        ArgumentNullException.ThrowIfNull(take);
        ArgumentNullException.ThrowIfNull(cursorNotes);
        var actions = new List<DemoAction>();
        var down = false;
        foreach (var e in Takes.PlaybackEvents(take))
        {
            switch (e.Kind)
            {
                case TakeEventKind.On:
                    actions.Add(new(e.TimeMs, DemoActionKind.NoteOn, e.Value, [], e.Velocity));
                    break;
                case TakeEventKind.Off:
                    actions.Add(new(e.TimeMs, DemoActionKind.NoteOff, e.Value, []));
                    break;
                case TakeEventKind.Pedal when (e.Value >= 64) != down:
                    down = !down;
                    actions.Add(new(e.TimeMs, down ? DemoActionKind.SustainOn : DemoActionKind.SustainOff, 0, []));
                    break;
                case TakeEventKind.Cursor when cursorNotes(e.Value) is { Count: > 0 } ids:
                    actions.Add(new(e.TimeMs, DemoActionKind.Cursor, 0, ids));
                    break;
            }
        }

        var from = double.PositiveInfinity;
        if (then is not null)
        {
            from = (actions.Count == 0 ? 0 : actions[^1].AtMs) + ComparePauseMs;
            var demo = then.Due(double.PositiveInfinity);
            actions.AddRange(demo.Select(a => a with { AtMs = a.AtMs + from }));
        }

        return (DemoPlan.FromActions(actions), from);
    }
}
