using System.Globalization;
using System.Xml.Linq;

namespace PianoCoach.Score;

/// <summary>A sustain pedal change in performance order: the pedal goes down or comes up at <paramref name="Quarter"/>.</summary>
public sealed record PedalChange(double Quarter, bool Down);

/// <summary>
/// How the demo plays the written expression (never graded): the sustain pedal, the dynamics and hairpins as note-on
/// velocities, and the articulations as note lengths and accents.
/// </summary>
public sealed partial class PerformanceScore
{
    /// <summary>Velocity when the score marks no dynamic (mf).</summary>
    public const int DefaultVelocity = 80;

    private static readonly Dictionary<string, int> Levels = new()
    {
        ["pppppp"] = 12,
        ["ppppp"] = 16,
        ["pppp"] = 22,
        ["ppp"] = 30,
        ["pp"] = 40,
        ["p"] = 54,
        ["mp"] = 68,
        ["mf"] = 80,
        ["f"] = 96,
        ["ff"] = 108,
        ["fff"] = 118,
        ["ffff"] = 124,
        ["fffff"] = 126,
        ["ffffff"] = 127,
    };

    private static readonly HashSet<string> Accents = ["sf", "sfz", "sffz", "fz", "rf", "rfz", "sfzp", "sfp", "fp"];

    private const int AccentVelocity = 108;
    private const int HairpinStep = 16;

    private readonly List<(double Q, double Velocity, bool Ramp)> _levels;
    private readonly Dictionary<double, int> _accents;

    private enum ExpressionKind { PedalDown, PedalUp, PedalChange, Level, Accent, Crescendo, Diminuendo, WedgeStop }

    /// <summary>A written direction; <paramref name="Velocity"/> is set for levels and accents (sf, fp: the accent, then the level).</summary>
    private sealed record Expression(Frac Offset, ExpressionKind Kind, int Velocity = 0, int After = 0);

    /// <summary>Sustain pedal changes in performance order (a pedal change is an up and a down at the same quarter).</summary>
    public IReadOnlyList<PedalChange> Pedals { get; }

    /// <summary>Note-on velocity of a note starting at performance quarter <paramref name="quarter"/>: the marked dynamic, along a hairpin, or an sf accent.</summary>
    public int Velocity(double quarter)
    {
        if (_accents.TryGetValue(Math.Round(quarter, 6), out var accent))
        {
            return accent;
        }

        var i = _levels.FindLastIndex(l => l.Q <= quarter + 1e-9);
        if (i < 0)
        {
            return DefaultVelocity;
        }

        var (q, v, ramp) = _levels[i];
        if (ramp && i + 1 < _levels.Count && _levels[i + 1].Q > q)
        {
            var (q1, v1, _) = _levels[i + 1];
            v += (v1 - v) * Math.Clamp((quarter - q) / (q1 - q), 0, 1);
        }

        return (int)Math.Round(v);
    }

    /// <summary>
    /// The articulation of the written note at <paramref name="offset"/> quarters into written measure
    /// <paramref name="measureIndex"/>: a length factor (staccato 0.5, staccatissimo 0.35, portato 0.75) and a velocity boost (accents).
    /// </summary>
    public (double Length, int Boost) Articulation(int measureIndex, double offset, int staff, int midi)
    {
        if (measureIndex < 0 || measureIndex >= _written.Count)
        {
            return (1, 0);
        }

        foreach (var n in _written[measureIndex].Notes)
        {
            if (!n.Grace && n.Staff == staff && n.Midi == midi && Math.Abs(n.Offset.ToDouble() - offset) < 1e-6)
            {
                return (n.Length, n.Boost);
            }
        }

        return (1, 0);
    }

    private static (double Length, int Boost) Articulation(XElement note)
    {
        var length = 1.0;
        var boost = 0;
        foreach (var a in Descendants(note, "articulations").SelectMany(x => x.Elements()))
        {
            switch (a.Name.LocalName)
            {
                case "staccato":
                    length = Math.Min(length, 0.5);
                    break;
                case "staccatissimo" or "spiccato":
                    length = Math.Min(length, 0.35);
                    break;
                case "detached-legato":
                    length = Math.Min(length, 0.75);
                    break;
                case "accent":
                    boost = Math.Max(boost, 12);
                    break;
                case "strong-accent":
                    boost = Math.Max(boost, 20);
                    break;
                default:
                    break;
            }
        }

        return (length, boost);
    }

    private static IEnumerable<Expression> ReadDirection(XElement direction, Frac at)
    {
        var sound = Descendants(direction, "sound").FirstOrDefault();
        var marked = sound is not null && double.TryParse((string?)sound.Attribute("dynamics"), NumberStyles.Float, CultureInfo.InvariantCulture, out var pct) && pct >= 0 && double.IsFinite(pct)
            ? (int?)Math.Clamp((int)Math.Round(pct * 0.9), 1, 127)
            : null;
        var pedals = Descendants(direction, "pedal").ToList();
        foreach (var p in pedals)
        {
            switch ((string?)p.Attribute("type"))
            {
                case "start" or "resume":
                    yield return new Expression(at, ExpressionKind.PedalDown);
                    break;
                case "change":
                    yield return new Expression(at, ExpressionKind.PedalChange);
                    break;
                case "stop" or "discontinue":
                    yield return new Expression(at, ExpressionKind.PedalUp);
                    break;
                default:
                    break;
            }
        }

        if (pedals.Count == 0 && ((string?)sound?.Attribute("damper-pedal"))?.Trim() is { Length: > 0 } damper)
        {
            var down = damper.Equals("yes", StringComparison.OrdinalIgnoreCase)
                || (double.TryParse(damper, NumberStyles.Float, CultureInfo.InvariantCulture, out var amount) && amount > 0);
            yield return new Expression(at, down ? ExpressionKind.PedalDown : ExpressionKind.PedalUp);
        }

        var names = Descendants(direction, "dynamics").SelectMany(d => d.Elements()).Select(e => e.Name.LocalName).ToList();
        if (names.FirstOrDefault(Accents.Contains) is { } accent)
        {
            // An accent leaves the level as it was, except fp/sfp: forte at once, then piano.
            var after = accent is "fp" or "sfp" or "sfzp" ? Levels["p"] : 0;
            yield return new Expression(at, ExpressionKind.Accent, Math.Max(marked ?? 0, AccentVelocity), after);
        }
        else if (names.FirstOrDefault(Levels.ContainsKey) is { } level)
        {
            yield return new Expression(at, ExpressionKind.Level, marked ?? Levels[level]);
        }
        else if (names.Count == 0 && marked is { } velocity && pedals.Count == 0)
        {
            yield return new Expression(at, ExpressionKind.Level, velocity);
        }

        foreach (var w in Descendants(direction, "wedge"))
        {
            switch ((string?)w.Attribute("type"))
            {
                case "crescendo":
                    yield return new Expression(at, ExpressionKind.Crescendo);
                    break;
                case "diminuendo":
                    yield return new Expression(at, ExpressionKind.Diminuendo);
                    break;
                case "stop":
                    yield return new Expression(at, ExpressionKind.WedgeStop);
                    break;
                default:
                    break;
            }
        }
    }

    /// <summary>
    /// Turns the directions (in performance order) into pedal changes and a velocity curve. A hairpin ramps from the
    /// level at its start to the next marked level within a measure of its end, or one step (±16) if none is marked.
    /// A level written inside the hairpin ends it there and holds.
    /// </summary>
    private static (IReadOnlyList<PedalChange>, List<(double, double, bool)>, Dictionary<double, int>) Interpret(List<(Frac At, Expression Mark)> marks)
    {
        var ordered = marks.Select((m, i) => (Q: m.At.ToDouble(), m.Mark, i)).OrderBy(m => m.Q).ThenBy(m => m.i).ToList();
        var pedals = new List<PedalChange>();
        var down = false;
        foreach (var (q, mark, _) in ordered)
        {
            switch (mark.Kind)
            {
                case ExpressionKind.PedalDown or ExpressionKind.PedalChange:
                    if (down)
                    {
                        pedals.Add(new PedalChange(q, false));
                    }

                    pedals.Add(new PedalChange(q, true));
                    down = true;
                    break;
                case ExpressionKind.PedalUp when down:
                    pedals.Add(new PedalChange(q, false));
                    down = false;
                    break;
                default:
                    break;
            }
        }

        var levels = new List<(double Q, double Velocity, bool Ramp)> { (0, DefaultVelocity, false) };
        var accents = new Dictionary<double, int>();
        double current = DefaultVelocity;

        // A hairpin's end level is only added once the hairpin is reached; a level written before then cuts it short.
        (double End, double Target)? pending = null;
        void Reach(double q)
        {
            if (pending is { } p && q >= p.End - 1e-9)
            {
                levels.Add((p.End, p.Target, false));
                current = p.Target;
                pending = null;
            }
        }

        void SetLevel(double q, double velocity)
        {
            pending = null;
            current = velocity;
            levels.Add((q, current, false));
        }

        for (var i = 0; i < ordered.Count; i++)
        {
            var (q, mark, _) = ordered[i];
            Reach(q);
            switch (mark.Kind)
            {
                case ExpressionKind.Level:
                    SetLevel(q, mark.Velocity);
                    break;
                case ExpressionKind.Accent:
                    accents[Math.Round(q, 6)] = mark.Velocity;
                    if (mark.After > 0)
                    {
                        SetLevel(q, mark.After);
                    }

                    break;
                case ExpressionKind.Crescendo or ExpressionKind.Diminuendo:
                    var up = mark.Kind == ExpressionKind.Crescendo;
                    var stop = ordered.Skip(i + 1).FirstOrDefault(m => m.Mark.Kind is ExpressionKind.WedgeStop or ExpressionKind.Crescendo or ExpressionKind.Diminuendo);
                    var end = stop.Mark?.Kind == ExpressionKind.WedgeStop ? stop.Q : q + 4;
                    var next = ordered.Skip(i + 1).FirstOrDefault(m => m.Mark.Kind == ExpressionKind.Level && m.Q <= end + 4);
                    var target = next.Mark is { } n && (up ? n.Velocity > current : n.Velocity < current)
                        ? n.Velocity
                        : Math.Clamp(current + (up ? HairpinStep : -HairpinStep), Levels["ppp"], Levels["fff"]);
                    if (end > q)
                    {
                        levels.Add((q, current, true));
                        pending = (end, target);
                    }

                    break;
                default:
                    break;
            }
        }

        Reach(double.MaxValue);

        return (pedals, [.. levels.Select((l, i) => (l, i)).OrderBy(x => x.l.Q).ThenBy(x => x.i).Select(x => x.l)], accents);
    }
}
