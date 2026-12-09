using PianoCoach.Score;

namespace PianoCoach.Playback;

/// <summary>
/// <see cref="Measure"/> marks the start of a played measure (its drawn id in NoteIds); it sounds nothing.
/// <see cref="SustainOn"/>/<see cref="SustainOff"/> press and lift the written sustain pedal (never graded).
/// <see cref="Cursor"/> moves a take's cursor to an expected event (its drawn notes in NoteIds); it sounds nothing.
/// </summary>
public enum DemoActionKind { NoteOn, NoteOff, End, Measure, SustainOn, SustainOff, Cursor }

/// <summary><paramref name="Velocity"/> is the note-on velocity from the written dynamics.</summary>
public readonly record struct DemoAction(double AtMs, DemoActionKind Kind, int Pitch, IReadOnlyList<string> NoteIds, int Velocity = PlaybackNote.UnmarkedVelocity);

/// <summary>
/// Demo playback plan: note-on/off actions in time order, scaled by a speed factor.
/// Pure logic; the app sends the actions to a synthesizer and highlights the ids. Never touches practice state.
/// </summary>
public sealed class DemoPlan
{
    private readonly List<DemoAction> _actions;
    private int _next;

    /// <param name="speed">1 = score tempo, 0.5 = half speed.</param>
    /// <param name="measures">Played measure starts for following, rests included (R8.11).</param>
    /// <param name="pedals">The written sustain pedal; played whichever hands sound.</param>
    /// <param name="span">
    /// Listen (P2): only this part of the performance plays, in score milliseconds, e.g. the selected section's played
    /// measures. Notes, pedal changes and measures starting in it play from its start; a note held past its end is
    /// released there, and a pedal down when it starts is pressed at its start.
    /// </param>
    public DemoPlan(IEnumerable<PlaybackNote> notes, double speed = 1.0, Hands hands = Hands.Both, IEnumerable<MeasureMark>? measures = null,
        IEnumerable<PedalMark>? pedals = null, (double FromMs, double ToMs)? span = null)
    {
        ArgumentOutOfRangeException.ThrowIfNegativeOrZero(speed);
        var (from, to) = span ?? (0, double.PositiveInfinity);
        bool Inside(double ms) => ms >= from && ms < to;

        _actions = [];
        foreach (var n in notes.Where(n => Inside(n.OnMs) && hands switch { Hands.Right => n.Staff == 1, Hands.Left => n.Staff == 2, _ => true }))
        {
            _actions.Add(new((n.OnMs - from) / speed, DemoActionKind.NoteOn, n.Pitch, n.NoteIds, n.Velocity));
            _actions.Add(new((Math.Min(n.OffMs, to) - from) / speed, DemoActionKind.NoteOff, n.Pitch, n.NoteIds));
        }
        var pedalDown = false;
        var changedAtStart = false;
        foreach (var p in (pedals ?? []).OrderBy(p => p.AtMs))
        {
            if (p.AtMs < from)
            {
                pedalDown = p.Down;
            }
            else if (Inside(p.AtMs))
            {
                changedAtStart |= p.AtMs == from;
                _actions.Add(new((p.AtMs - from) / speed, p.Down ? DemoActionKind.SustainOn : DemoActionKind.SustainOff, 0, []));
            }
        }
        // A pedal written exactly at the start already sets it there; the one held from before is not pressed again.
        if (pedalDown && from > 0 && !changedAtStart)
        {
            _actions.Add(new(0, DemoActionKind.SustainOn, 0, []));
        }
        var marks = measures?.Where(m => Inside(m.OnMs)).ToList() ?? [];
        // The demo lasts the whole played span (R8.11): trailing rest measures are followed and timed too.
        var end = Math.Max(_actions.Count == 0 ? 0 : _actions.Max(a => a.AtMs), marks.Count == 0 ? 0 : (Math.Min(marks.Max(m => m.EndMs), to) - from) / speed);
        foreach (var m in marks)
        {
            _actions.Add(new((m.OnMs - from) / speed, DemoActionKind.Measure, 0, [m.MeasureId]));
        }

        _actions.Add(new(end, DemoActionKind.End, 0, []));
        // At equal times: measure marks first, the pedal lifted before notes end, offs before ons so a repeated pitch is
        // struck again, the pedal pressed after the new notes (a legato pedal change catches them); End last.
        _actions.Sort((a, b) => a.AtMs != b.AtMs ? a.AtMs.CompareTo(b.AtMs) : Rank(a.Kind).CompareTo(Rank(b.Kind)));
    }

    private DemoPlan(List<DemoAction> actions) => _actions = actions;

    /// <summary>A plan of <paramref name="actions"/> as given (a recorded take): kept in their order at equal times, then End.</summary>
    public static DemoPlan FromActions(IEnumerable<DemoAction> actions)
    {
        ArgumentNullException.ThrowIfNull(actions);
        var list = actions.Where(a => a.Kind != DemoActionKind.End).OrderBy(a => a.AtMs).ToList();
        list.Add(new(list.Count == 0 ? 0 : list[^1].AtMs, DemoActionKind.End, 0, []));
        return new DemoPlan(list);
    }

    private static int Rank(DemoActionKind k) => k switch
    {
        DemoActionKind.Measure => -2,
        DemoActionKind.SustainOff => -1,
        DemoActionKind.NoteOff => 0,
        DemoActionKind.NoteOn => 1,
        DemoActionKind.SustainOn => 2,
        _ => 3,
    };

    public double DurationMs => _actions[^1].AtMs;
    public bool Done => _next >= _actions.Count;

    /// <summary>Returns the actions due at or before <paramref name="elapsedMs"/> that were not returned yet.</summary>
    public IReadOnlyList<DemoAction> Due(double elapsedMs)
    {
        var due = new List<DemoAction>();
        while (_next < _actions.Count && _actions[_next].AtMs <= elapsedMs)
        {
            due.Add(_actions[_next++]);
        }

        return due;
    }
}
