namespace PianoCoach.Practice;

/// <summary>What a test piano plays for prompt number <paramref name="Shown"/>: <paramref name="Wrong"/> first if given, then the prompt's pitches.</summary>
public sealed record DrillTurn(int Shown, int? Wrong, IReadOnlyList<int> Pitches);

/// <summary>
/// The answers a test piano plays to a drill it cannot see: a drill made the same way (same start level and seed)
/// shows the same prompts for the same answers, so the plan is found by answering a copy.
/// </summary>
public static class DrillRehearsal
{
    /// <summary>
    /// <paramref name="turns"/> answers to <paramref name="drill"/> (a fresh copy of the one to be answered): the prompts
    /// whose numbers are in <paramref name="missAt"/> get a wrong key (a semitone below the lowest note) first.
    /// </summary>
    public static IReadOnlyList<DrillTurn> Plan(NoteDrill drill, int turns, IReadOnlySet<int> missAt)
    {
        ArgumentNullException.ThrowIfNull(drill);
        ArgumentNullException.ThrowIfNull(missAt);
        var plan = new List<DrillTurn>();
        for (var i = 0; i < turns && drill.Next(0) is { } p; i++)
        {
            var pitches = p.Pitches.Order().ToList();
            int? wrong = missAt.Contains(drill.Shown) ? pitches[0] - 1 : null;
            if (wrong is { } w)
            {
                drill.Played(w, 0);
            }

            foreach (var pitch in pitches)
            {
                drill.Played(pitch, 0);
            }

            plan.Add(new DrillTurn(drill.Shown, wrong, pitches));
        }

        return plan;
    }
}
