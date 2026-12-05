using PianoCoach.Practice;

namespace PianoCoach.Tests;

/// <summary>W33 (R10.8, R14.7, D11): each profile's practice settings per piece, kept across launches.</summary>
public sealed class PieceSettingsTests : IDisposable
{
    private static readonly PieceSettings Defaults = new("Both", false, 1, 1, 32, "Wait", 3, 100, false, false, false, false);

    private readonly string _dir = Directory.CreateTempSubdirectory("pianocoach-settings-").FullName;

    private string FilePath => Path.Combine(_dir, "piece-settings.json");

    public void Dispose() => Directory.Delete(_dir, recursive: true);

    [Fact]
    public void SettingsAreKeptPerProfileAndPieceAcrossARestart()
    {
        var practised = new PieceSettings("Left", true, 7, 2, 12, "Tempo", 5, 85, true, true, false, false);
        var inTurn = Defaults with { SectionOn = true, From = 0, To = 4, Chunks = false, HandsInTurn = true };
        var first = new PieceSettingsStore(FilePath);
        Assert.True(first.Remember("anna", "bundled:minuet", practised));
        Assert.True(first.Remember("anna", "private:etude", inTurn));
        Assert.True(first.Remember("ben", "bundled:minuet", Defaults with { Metronome = true }));

        var next = new PieceSettingsStore(FilePath);
        Assert.Equal(practised, next.For("anna", "bundled:minuet"));
        Assert.Equal(inTurn, next.For("anna", "private:etude"));
        Assert.Equal(Defaults with { Metronome = true }, next.For("ben", "bundled:minuet"));
        Assert.Null(next.For("ben", "private:etude"));
        Assert.Null(next.For("cara", "bundled:minuet"));
    }

    [Fact]
    public void ADeletedProfileForgetsItsSettingsAndNoOtherProfiles()
    {
        var store = new PieceSettingsStore(FilePath);
        store.Remember("anna", "bundled:minuet", Defaults with { Hands = "Right" });
        store.Remember("ben", "bundled:minuet", Defaults with { Hands = "Left" });

        Assert.True(store.Forget("anna"));

        Assert.Null(store.For("anna", "bundled:minuet"));
        var next = new PieceSettingsStore(FilePath);
        Assert.Null(next.For("anna", "bundled:minuet"));
        Assert.Equal("Left", next.For("ben", "bundled:minuet")!.Hands);
    }

    [Fact]
    public void SettingsTheCardCannotShowAreNeverKept()
    {
        var store = new PieceSettingsStore(FilePath);
        Assert.Throws<ArgumentException>(() => store.Remember("anna", "s", Defaults with { Chunks = true, HandsInTurn = true }));
        Assert.Throws<ArgumentException>(() => store.Remember("anna", "s", Defaults with { TempoPercent = 49 }));
        Assert.Throws<ArgumentException>(() => store.Remember("anna", "s", Defaults with { From = 5, To = 4 }));
        Assert.False(File.Exists(FilePath));
    }

    [Fact]
    public void AnInvalidEntryIsDroppedAndAFileThatIsNotSettingsIsSetAside()
    {
        var good = PieceSettingsStore.Encode(new Dictionary<string, Dictionary<string, PieceSettings>>
        {
            ["anna"] = new() { ["a"] = Defaults, ["b"] = Defaults with { Goal = 0 } },
        });
        Assert.True(PieceSettingsStore.TryDecode(good, out var decoded));
        Assert.Equal(Defaults, decoded["anna"]["a"]);
        Assert.False(decoded["anna"].ContainsKey("b"));

        File.WriteAllText(FilePath, "not json");
        var store = new PieceSettingsStore(FilePath);
        Assert.Null(store.For("anna", "a"));
        Assert.Equal("not json", File.ReadAllText(FilePath + ".unreadable"));
        Assert.True(store.Remember("anna", "a", Defaults));
        Assert.Equal(Defaults, new PieceSettingsStore(FilePath).For("anna", "a"));
    }

    [Fact]
    public void ALockedFileKeepsChangesUntilItCanBeWrittenAndNeverLosesTheOthers()
    {
        new PieceSettingsStore(FilePath).Remember("ben", "a", Defaults with { Hands = "Left" });
        var store = new PieceSettingsStore(FilePath);
        using (new FileStream(FilePath, FileMode.Open, FileAccess.Read, FileShare.None))
        {
            Assert.False(store.Remember("anna", "a", Defaults with { Hands = "Right" }));
            Assert.True(store.NewSaveFailure);
            Assert.False(store.Forget("ben"));
            Assert.False(store.NewSaveFailure); // one notice per run of failures
            Assert.Equal("Right", store.For("anna", "a")!.Hands);
            Assert.Null(store.For("ben", "a"));
        }

        Assert.True(store.Remember("anna", "b", Defaults));
        var next = new PieceSettingsStore(FilePath);
        Assert.Equal("Right", next.For("anna", "a")!.Hands);
        Assert.Equal(Defaults, next.For("anna", "b"));
        Assert.Null(next.For("ben", "a"));
    }

    [Fact]
    public void AFailedReadIsTriedAgainAndWaitingChangesAreWrittenByTheNextRead()
    {
        new PieceSettingsStore(FilePath).Remember("ben", "a", Defaults with { Hands = "Left" });
        var store = new PieceSettingsStore(FilePath);
        using (new FileStream(FilePath, FileMode.Open, FileAccess.Read, FileShare.None))
        {
            Assert.Null(store.For("ben", "a"));
            Assert.NotNull(store.LastError);
        }

        Assert.Equal("Left", store.For("ben", "a")!.Hands);

        using (new FileStream(FilePath, FileMode.Open, FileAccess.Read, FileShare.None))
        {
            Assert.False(store.Remember("anna", "a", Defaults with { Hands = "Right" }));
            Assert.True(store.NewSaveFailure);
            Assert.NotNull(store.LastError);
        }

        Assert.Equal("Left", store.For("ben", "a")!.Hands); // no further change: the read writes what was waiting
        Assert.Null(store.LastError);
        Assert.Equal("Right", new PieceSettingsStore(FilePath).For("anna", "a")!.Hands);
        Assert.True(store.Remember("anna", "b", Defaults));
        Assert.False(store.NewSaveFailure);
    }
}
