using PianoCoach.Input;
using PianoCoach.Playback;
using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>Takes (P17, docs/domain.md "Take", docs/ux.md "Record and compare"): capture, retention, gap rule, MIDI bytes, storage.</summary>
public sealed class TakeTests : IDisposable
{
    private static readonly DateTimeOffset T0 = new(2026, 12, 12, 18, 5, 0, TimeSpan.Zero);
    private readonly string _dir = Directory.CreateTempSubdirectory("pianocoach-takes-").FullName;

    public void Dispose() => Directory.Delete(_dir, true);

    private static TakeEvent On(long t, int pitch, int velocity = 64) => new(t, TakeEventKind.On, pitch, velocity);

    private static TakeEvent Off(long t, int pitch) => new(t, TakeEventKind.Off, pitch);

    private static TakeEvent Pedal(long t, int value) => new(t, TakeEventKind.Pedal, value);

    private static TakeEvent Cursor(long t, int index) => new(t, TakeEventKind.Cursor, index);

    private static (TakeRecorder<string> Recorder, List<(string Tag, IReadOnlyList<TakeEvent> Events)> Takes) Recorder()
    {
        var takes = new List<(string, IReadOnlyList<TakeEvent>)>();
        return (new TakeRecorder<string>((tag, events) => takes.Add((tag, events))), takes);
    }

    private static Take Take(string id, int minutes, bool kept = false, int? tempo = null, IReadOnlyList<TakeEvent>? events = null, string scoreId = "bundled:a.musicxml") =>
        new(id, scoreId, T0.AddMinutes(minutes), "Both", new Section(1, 4), tempo, 0.9, kept, events ?? [On(0, 60), Off(500, 60)]);

    [Fact]
    public void APassIsTimedFromItsFirstEventAndItsHeldKeysAndPedalAreReleasedIntoIt()
    {
        var (recorder, takes) = Recorder();
        recorder.Pedal(900, 127); // before the pass: carried into it at its start
        recorder.NoteOn(1000, 60, 80);
        recorder.Cursor(1000, 1);
        recorder.NoteOn(1400, 64, 70);
        recorder.NoteOff(1600, 60);
        recorder.EndPass(1700, "pass 1");
        Assert.Empty(takes); // 64 and the pedal are still down
        recorder.NoteOff(2000, 64);
        Assert.Empty(takes);
        recorder.Pedal(2100, 0);

        var (tag, events) = Assert.Single(takes);
        Assert.Equal("pass 1", tag);
        Assert.Equal([Pedal(0, 127), On(0, 60, 80), Cursor(0, 1), On(400, 64, 70), Off(600, 60), Off(1000, 64), Pedal(1100, 0)], events);
        Assert.True(Takes.IsWellFormed(events));
    }

    [Fact]
    public void AnEndedTakeIsSealedFourSecondsAfterItsPassWithWhatIsStillHeldReleasedThen()
    {
        var (recorder, takes) = Recorder();
        recorder.NoteOn(0, 64, 60);
        recorder.NoteOn(10, 60, 60);
        recorder.EndPass(500, "a");
        recorder.Tick(4499);
        Assert.Empty(takes);
        recorder.Tick(9000); // the app was idle: sealed as of 4 s after the pass ended
        var (_, events) = Assert.Single(takes);
        Assert.Equal([On(0, 64, 60), On(10, 60, 60), Off(4500, 60), Off(4500, 64)], events);

        recorder.NoteOff(9100, 60); // the late release belongs to no take
        Assert.Single(takes);
    }

    [Fact]
    public void TheNextKeyDownSealsTheEndedTakeAndStartsTheNextOne()
    {
        var (recorder, takes) = Recorder();
        recorder.NoteOn(0, 60, 50);
        recorder.EndPass(300, "a");
        recorder.NoteOn(800, 62, 50);
        Assert.Equal([On(0, 60, 50), Off(800, 60)], Assert.Single(takes).Events);
        recorder.NoteOff(900, 60); // 60 was released into the sealed take
        recorder.NoteOff(1000, 62);
        recorder.EndPass(1200, "b");
        Assert.Equal("b", takes[1].Tag);
        Assert.Equal([On(0, 62, 50), Off(200, 62)], takes[1].Events);
    }

    [Fact]
    public void TheSameKeyFromTwoChannelsNeedsTwoReleasesAndSealsBalanced()
    {
        var (recorder, takes) = Recorder();
        recorder.NoteOn(0, 60, 40); // the same key down on two MIDI channels
        recorder.NoteOn(5, 60, 45);
        recorder.NoteOff(100, 60);
        recorder.EndPass(200, "a");
        Assert.Empty(takes); // one is still down
        recorder.NoteOff(250, 60);
        var (_, events) = Assert.Single(takes);
        Assert.Equal([On(0, 60, 40), On(5, 60, 45), Off(100, 60), Off(250, 60)], events);
        Assert.True(Takes.IsWellFormed(events));
    }

    [Fact]
    public void ATempoTakeStartsAtTheFirstDueTimeSoALateFirstAttackKeepsItsDelay()
    {
        var (recorder, takes) = Recorder();
        recorder.StartPass(2000); // the first expected event is due at 2000, after the lead-in
        recorder.NoteOn(1950, 59, 60); // early: at 0
        recorder.NoteOff(2000, 59);
        recorder.NoteOn(2350, 60, 60); // 350 ms late
        recorder.NoteOff(2600, 60);
        recorder.EndPass(2700, "tempo");
        Assert.Equal([On(0, 59, 60), Off(0, 59), On(350, 60, 60), Off(600, 60)], Assert.Single(takes).Events);
    }

    [Fact]
    public void StartingAPassDueLaterDoesNotSealTheHeldTakeBeforeItsKeyIsReleased()
    {
        var (recorder, takes) = Recorder();
        recorder.NoteOn(0, 60, 60);
        recorder.EndPass(500, "a");
        recorder.StartPass(5000, 3); // the next tempo pass is due after a count-in, its cursor on event 3
        Assert.Empty(takes);
        recorder.NoteOff(1500, 60);
        Assert.Equal([On(0, 60, 60), Off(1500, 60)], Assert.Single(takes).Events);
        recorder.NoteOn(5100, 62, 60);
        recorder.NoteOff(5200, 62);
        recorder.EndPass(5300, "b");
        Assert.Equal([new(0, TakeEventKind.Cursor, 3), On(100, 62, 60), Off(200, 62)], takes[1].Events);
    }

    [Fact]
    public void ATakeLongerThanAMidiDeltaTimeCanHoldIsNotWellFormed()
    {
        Assert.True(Takes.IsWellFormed([On(0, 60), Off(Takes.MaxTimeMs, 60)]));
        Assert.False(Takes.IsWellFormed([On(0, 60), Off(Takes.MaxTimeMs + 1, 60)]));
    }

    [Fact]
    public void APassWithNoKeyPlayedIsNoTakeAndClosingDropsAPassNotEnded()
    {
        var (recorder, takes) = Recorder();
        recorder.Cursor(0, 0);
        recorder.Pedal(10, 100);
        recorder.EndPass(500, "empty");
        recorder.Pedal(600, 0);
        recorder.NoteOn(1000, 60, 60);
        recorder.NoteOff(1100, 60);
        recorder.Close(1200);
        Assert.Empty(takes);
    }

    [Fact]
    public void ClosingSealsAnEndedTakeAtOnce()
    {
        var (recorder, takes) = Recorder();
        recorder.NoteOn(0, 60, 60);
        recorder.Pedal(10, 127);
        recorder.EndPass(100, "a");
        recorder.Close(300);
        Assert.Equal([On(0, 60, 60), Pedal(10, 127), Off(300, 60), Pedal(300, 0)], Assert.Single(takes).Events);
    }

    [Fact]
    public void TheTenNewestTakesStayPlusUpToTwentyKept()
    {
        var takes = Enumerable.Range(0, 40).Select(i => Take($"t{i}", i, kept: i % 2 == 0)).ToList();
        var left = Takes.Retain(takes);
        Assert.Equal(30, left.Count);
        Assert.Equal(Enumerable.Range(0, 20).Select(i => $"t{38 - (2 * i)}"), left.Where(t => t.Kept).Select(t => t.Id));
        Assert.Equal(Enumerable.Range(0, 10).Select(i => $"t{39 - (2 * i)}"), left.Where(t => !t.Kept).Select(t => t.Id));
        Assert.Equal("t39", left[0].Id);
        Assert.False(Takes.CanKeep(left));
        Assert.True(Takes.CanKeep(left.Skip(1).Where(t => t.Id != "t38").ToList()));
    }

    [Fact]
    public void InWaitModeASilenceOverThreeSecondsPlaysAsOneSecond()
    {
        IReadOnlyList<TakeEvent> events =
        [
            On(0, 60), Off(500, 60),
            Cursor(800, 1), Pedal(1800, 50), Pedal(4000, 0), // in a 5 s silence
            On(5500, 62), Off(6000, 62),
            On(8000, 64), Off(8500, 64), // a 2 s gap stays
        ];
        Assert.Equal(
            [On(0, 60), Off(500, 60), Cursor(800, 1), Pedal(1500, 50), Pedal(1500, 0), On(1500, 62), Off(2000, 62), On(4000, 64), Off(4500, 64)],
            Takes.PlaybackEvents(Take("w", 0, events: events)));
        Assert.Equal(events, Takes.PlaybackEvents(Take("t", 0, tempo: 80, events: events)));
    }

    [Fact]
    public void ASilenceCountsOnlyWhileNoKeyIsDown()
    {
        IReadOnlyList<TakeEvent> events = [On(0, 60), On(100, 64), Off(200, 60), On(4000, 67), Off(4100, 64), Off(4200, 67)];
        Assert.Equal(events, Takes.PlaybackEvents(Take("w", 0, events: events)));
    }

    [Fact]
    public void AMidiFileIsFormatZeroWithOneTickPerMillisecondAndNoShortenedGaps()
    {
        var take = Take("m", 0, events: [On(0, 60, 100), Pedal(10, 127), Cursor(20, 3), Off(200, 60), Pedal(5200, 0)]);
        byte[] expected =
        [
            .. "MThd"u8, 0, 0, 0, 6, 0, 0, 0, 1, 0x03, 0xE8,
            .. "MTrk"u8, 0, 0, 0, 29,
            0x00, 0xFF, 0x51, 0x03, 0x0F, 0x42, 0x40,
            0x00, 0x90, 60, 100,
            0x0A, 0xB0, 64, 127,
            0x81, 0x3E, 0x80, 60, 0x40, // 190 ms
            0xA7, 0x08, 0xB0, 64, 0, // 5000 ms
            0x00, 0xFF, 0x2F, 0x00,
        ];
        Assert.Equal(expected, TakeMidiFile.Write(take));
        Assert.Equal("Für Elise_ part 1 2026-12-12 18.05.mid", TakeMidiFile.FileName("Für Elise: part 1", T0));
    }

    [Fact]
    public void AFileKeepsWellFormedTakesAndLeavesOutOthers()
    {
        var good = Take("good", 2, kept: true, tempo: 90) with { Section = new Section(3, 8, 2) };
        var wait = Take("wait", 1) with { Section = null };
        var json = TakeFile.Encode([good, wait]);
        Assert.Equal([good, wait], TakeFile.Decode(json), new TakeComparer());

        IReadOnlyList<Take> bad =
        [
            Take("out of order", 3, events: [On(100, 60), Off(50, 60)]),
            Take("unbalanced", 4, events: [On(0, 60), Off(10, 60), Off(20, 60)]),
            Take("held", 5, events: [On(0, 60)]),
            Take("pedal down", 6, events: [On(0, 60), Pedal(1, 10), Off(5, 60)]),
            Take("no note", 7, events: [Cursor(0, 1)]),
            Take("velocity", 8, events: [On(0, 60, 0), Off(5, 60)]),
        ];
        Assert.Equal(["good", "wait"], TakeFile.Decode(TakeFile.Encode([.. bad, good, wait])).Select(t => t.Id));
        Assert.Throws<FormatException>(() => TakeFile.Decode("{"));
        Assert.Throws<FormatException>(() => TakeFile.Decode(json.Replace("\"version\":1", "\"version\":2", StringComparison.Ordinal)));
    }

    private sealed class TakeComparer : IEqualityComparer<Take>
    {
        public bool Equals(Take? x, Take? y) => x is not null && y is not null && (x with { Events = y.Events }) == y && x.Events.SequenceEqual(y.Events);

        public int GetHashCode(Take obj) => obj.Id.GetHashCode(StringComparison.Ordinal);
    }

    [Fact]
    public async Task TakesAreSavedPerPieceKeptAndDeleted()
    {
        var dir = Path.Combine(_dir, "takes-a");
        using (var store = new TakeStore(dir))
        {
            Assert.Empty((await store.LoadAsync("bundled:a.musicxml")).Takes);
            for (var i = 0; i < 12; i++)
            {
                await store.AddAsync(Take($"t{i}", i));
            }

            await store.AddAsync(Take("other", 0, scoreId: "imported:b"));
            Assert.Equal(10, (await store.LoadAsync("bundled:a.musicxml")).Takes.Count); // t0, t1 dropped
            await store.SetKeptAsync("bundled:a.musicxml", "t2", kept: true);
            await store.DeleteAsync("bundled:a.musicxml", "t11");
        }

        using var reopened = new TakeStore(dir);
        var takes = (await reopened.LoadAsync("bundled:a.musicxml")).Takes;
        Assert.Equal(["t10", "t9", "t8", "t7", "t6", "t5", "t4", "t3", "t2"], takes.Select(t => t.Id));
        Assert.True(takes[^1].Kept);
        Assert.Equal(["other"], (await reopened.LoadAsync("imported:b")).Takes.Select(t => t.Id));
    }

    [Fact]
    public async Task NoMoreThanTwentyTakesOfAPieceCanBeKept()
    {
        using var store = new TakeStore(Path.Combine(_dir, "takes-a"));
        for (var i = 0; i < 21; i++)
        {
            await store.AddAsync(Take($"t{i}", i, kept: i < 20));
        }

        await Assert.ThrowsAsync<InvalidOperationException>(() => store.SetKeptAsync("bundled:a.musicxml", "t20", kept: true));
        await store.SetKeptAsync("bundled:a.musicxml", "t0", kept: false);
        await store.SetKeptAsync("bundled:a.musicxml", "t20", kept: true);
        Assert.Equal(20, (await store.LoadAsync("bundled:a.musicxml")).Takes.Count(t => t.Kept));
    }

    [Fact]
    public async Task AnUnreadableFileIsSetAsideNotOverwritten()
    {
        using var store = new TakeStore(Path.Combine(_dir, "takes-a"));
        var path = store.PathOf("bundled:a.musicxml");
        Directory.CreateDirectory(store.Dir);
        await File.WriteAllTextAsync(path, "not json");
        var state = await store.LoadAsync("bundled:a.musicxml");
        Assert.Empty(state.Takes);
        Assert.Equal(Path.GetFileName(path) + ".unreadable", state.SetAsideAs);
        await store.AddAsync(Take("new", 0));
        Assert.Equal("not json", await File.ReadAllTextAsync(path + ".unreadable"));
    }

    [Fact]
    public async Task DeletingAProfileDeletesItsTakesOnlyAndLaterSavesAreRefused()
    {
        using var profiles = new ProfileStore(_dir);
        await profiles.LoadAsync();
        var mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
        var leo = (await profiles.CreateAsync("Leo", "🐼")).Profiles[^1];
        using var miaTakes = new TakeStore(profiles.TakesDir(mia));
        using var leoTakes = new TakeStore(profiles.TakesDir(leo));
        await miaTakes.AddAsync(Take("m1", 1));
        await leoTakes.AddAsync(Take("l1", 1));

        await profiles.DeleteAsync(mia.Id);

        Assert.False(Directory.Exists(profiles.TakesDir(mia)));
        await Assert.ThrowsAsync<IOException>(() => miaTakes.AddAsync(Take("late", 2)));
        Assert.False(Directory.Exists(profiles.TakesDir(mia)));
        Assert.Equal(["l1"], (await leoTakes.LoadAsync("bundled:a.musicxml")).Takes.Select(t => t.Id));
    }

    [Fact]
    public async Task ADeleteThatFailsKeepsTheTakesAndTheyCanStillBeSaved()
    {
        using var profiles = new ProfileStore(_dir);
        await profiles.LoadAsync();
        var mia = (await profiles.CreateAsync("Mia", "🐱")).Profiles[^1];
        using var takes = new TakeStore(profiles.TakesDir(mia));
        await takes.AddAsync(Take("kept", 1));
        using (new FileStream(profiles.FilePath, FileMode.Open, FileAccess.Read, FileShare.Read)) // the list cannot be written
        {
            await Assert.ThrowsAsync<UnauthorizedAccessException>(() => profiles.DeleteAsync(mia.Id));
        }

        await takes.AddAsync(Take("after", 2));
        Assert.Equal(["after", "kept"], (await takes.LoadAsync("bundled:a.musicxml")).Takes.Select(t => t.Id));
    }

    private static readonly string[] CursorOneIds = ["n1"];

    private static IReadOnlyList<string>? CursorNotes(int index) => index == 1 ? CursorOneIds : null;

    [Fact]
    public void ATakePlaysItsNotesWithTheirVelocitiesThePedalFrom64AndItsKnownCursorMoves()
    {
        var take = Take("t", 0, tempo: 100, events:
        [
            Cursor(0, 1), On(0, 60, 90), Pedal(100, 40), Pedal(200, 100), Pedal(250, 127), Cursor(300, 7), Off(400, 60), Pedal(500, 10),
        ]);
        var (plan, from) = TakePlayback.Plan(take, CursorNotes);
        var actions = plan.Due(double.PositiveInfinity);
        Assert.Equal(double.PositiveInfinity, from);
        Assert.Equal(
            [(0d, DemoActionKind.Cursor), (0, DemoActionKind.NoteOn), (200, DemoActionKind.SustainOn), (400, DemoActionKind.NoteOff), (500, DemoActionKind.SustainOff), (500, DemoActionKind.End)],
            actions.Select(a => (a.AtMs, a.Kind)));
        Assert.Equal(CursorOneIds, actions[0].NoteIds);
        Assert.Equal(90, actions[1].Velocity);
        Assert.Equal(60, actions[3].Pitch);
    }

    [Fact]
    public void CompareFollowsTheTakeWithTheDemoAfterAPause()
    {
        var take = Take("t", 0, tempo: 100, events: [On(0, 60), Off(400, 60)]);
        var demo = DemoPlan.FromActions(
        [
            new(250, DemoActionKind.NoteOff, 62, []), new(0, DemoActionKind.NoteOn, 62, []), new(0, DemoActionKind.Measure, 0, []),
            new(250, DemoActionKind.End, 0, []),
        ]);
        var (plan, from) = TakePlayback.Plan(take, CursorNotes, demo);
        Assert.Equal(400 + TakePlayback.ComparePauseMs, from);
        Assert.Equal(from + 250, plan.DurationMs);
        Assert.Equal(
            [(0d, DemoActionKind.NoteOn, 60), (400, DemoActionKind.NoteOff, 60), (from, DemoActionKind.NoteOn, 62), (from, DemoActionKind.Measure, 0), (from + 250, DemoActionKind.NoteOff, 62), (from + 250, DemoActionKind.End, 0)],
            plan.Due(double.PositiveInfinity).Select(a => (a.AtMs, a.Kind, a.Pitch)));
    }

    [Fact]
    public void ATakeOfASectionFromThePickupIsValid() =>
        Assert.True(Takes.IsValid(new Take("t", "bundled:a.musicxml", T0, "Both", new Section(0, 4), null, 1, false, [On(0, 60), Off(500, 60)])));

    [Fact]
    public async Task SustainPedalMessagesArriveOnTheirOwnEvent()
    {
        using var input = new InputConnections<string, PedalLink>();
        var pedals = new List<int>();
        var notes = 0;
        input.PedalReceived += (_, v) => pedals.Add(v);
        input.NoteReceived += (_, _) => notes++;
        Assert.True(await input.ConnectAsync("piano", attempt => new PedalLink(attempt.Emit), _ => Task.CompletedTask));
        var emit = input.ConnectedLink!.Emit;
        emit([0xB3, 64, 127]);
        emit([0xB0, 7, 100]); // volume: not the pedal
        emit([0x90, 60, 80]);
        emit([0xB0, 64, 0]);
        Assert.Equal([127, 0], pedals);
        Assert.Equal(1, notes);
        Assert.Null(MidiParser.ParsePedal([0xB0, 64]));
    }

    private sealed class PedalLink(Action<byte[]> emit) : IDisposable
    {
        public Action<byte[]> Emit { get; } = emit;

        public void Dispose()
        {
        }
    }
}
