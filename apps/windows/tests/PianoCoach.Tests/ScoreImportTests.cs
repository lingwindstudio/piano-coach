using System.IO.Compression;
using System.Text;
using PianoCoach.Score;

namespace PianoCoach.Tests;

/// <summary>W8 import rules, matching the Apple and Android import rules.</summary>
public class ScoreImportTests
{
    private const string Score = "<?xml version=\"1.0\" encoding=\"UTF-16\"?>\n<!DOCTYPE score-partwise PUBLIC \"-//Recordare//DTD MusicXML 4.0 Partwise//EN\" \"http://www.musicxml.org/dtds/partwise.dtd\">\n<!-- c -->\n<score-partwise version=\"4.0\"><work><work-title>Ode</work-title></work></score-partwise>";

    private static ImportFailure Fails(byte[] data) => Assert.Throws<ScoreImportException>(() => ScoreImport.MusicXml(data)).Reason;

    private static byte[] Zip(params (string Name, byte[] Data)[] entries)
    {
        using var memory = new MemoryStream();
        using (var zip = new ZipArchive(memory, ZipArchiveMode.Create, true))
        {
            foreach (var (name, data) in entries)
            {
                using var stream = zip.CreateEntry(name).Open();
                stream.Write(data);
            }
        }

        return memory.ToArray();
    }

    [Fact]
    public void DecodesUtf8AndBomEncodingsStrictlyAndRewritesTheDeclaration()
    {
        foreach (var data in new[]
        {
            Encoding.UTF8.GetBytes(Score),
            [0xEF, 0xBB, 0xBF, .. Encoding.UTF8.GetBytes(Score)],
            [0xFF, 0xFE, .. Encoding.Unicode.GetBytes(Score)],
            [0xFE, 0xFF, .. Encoding.BigEndianUnicode.GetBytes(Score)],
        })
        {
            var text = ScoreImport.MusicXml(data);
            Assert.StartsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?>", text, StringComparison.Ordinal);
            Assert.Contains("<work-title>Ode</work-title>", text, StringComparison.Ordinal);
        }

        Assert.Equal(ImportFailure.NotMusicXml, Fails(Encoding.Unicode.GetBytes(Score)));
        Assert.Equal(ImportFailure.NotMusicXml, Fails([.. Encoding.UTF8.GetBytes("<score-partwise>"), 0xC3, 0x28]));
        Assert.Equal(ImportFailure.Empty, Fails([]));
    }

    [Theory]
    [InlineData("<score-timewise/>", "score-timewise")]
    [InlineData("<?xml version='1.0'?><!DOCTYPE x [<!ENTITY a '>'>]><score-partwise>", "score-partwise")]
    [InlineData("<html><score-partwise/></html>", "html")]
    [InlineData("text<score-partwise/>", null)]
    [InlineData("<!-- open", null)]
    public void RootElementSkipsOnlyTheProlog(string text, string? root) => Assert.Equal(root, ScoreImport.RootElement(text));

    [Fact]
    public void RefusesAnotherRootElement() => Assert.Equal(ImportFailure.NotMusicXml, Fails(Encoding.UTF8.GetBytes("<?xml version=\"1.0\"?><html/>")));

    [Fact]
    public void MxlUsesTheContainerRootfile()
    {
        var container = Encoding.UTF8.GetBytes("<container><rootfiles><rootfile full-path=\"score/main.musicxml\"/></rootfiles></container>");
        var data = Zip(
            ("mimetype", Encoding.ASCII.GetBytes("application/vnd.recordare.musicxml")),
            ("META-INF/container.xml", container),
            ("other.xml", Encoding.UTF8.GetBytes("<score-partwise><work><work-title>Other</work-title></work></score-partwise>")),
            ("score/main.musicxml", Encoding.UTF8.GetBytes(Score)));
        Assert.Contains("Ode", ScoreImport.MusicXml(data), StringComparison.Ordinal);
    }

    [Fact]
    public void MxlWithoutContainerUsesTheFirstScoreEntry()
    {
        var data = Zip(("META-INF/other.xml", [1]), ("a.xml", Encoding.UTF8.GetBytes(Score)));
        Assert.Contains("Ode", ScoreImport.MusicXml(data), StringComparison.Ordinal);
    }

    [Fact]
    public void MxlLimitsCountEveryEntry()
    {
        var tooMany = Enumerable.Range(0, ScoreImport.MaxEntries).Select(i => ($"d{i}/", Array.Empty<byte>())).Append(("a.xml", Encoding.UTF8.GetBytes(Score)));
        Assert.Equal(ImportFailure.TooLarge, Fails(Zip([.. tooMany])));

        // Two skipped entries that together unpack past 20 MB are refused even though the score itself is small.
        var half = new byte[(ScoreImport.MaxBytes / 2) + 1];
        Assert.Equal(ImportFailure.TooLarge, Fails(Zip(("a.xml", Encoding.UTF8.GetBytes(Score)), ("b.bin", half), ("c.bin", half))));
    }

    [Fact]
    public void MxlRefusesDuplicateNamesAndBrokenArchives()
    {
        var score = Encoding.UTF8.GetBytes(Score);
        Assert.Equal(ImportFailure.NotMusicXml, Fails(Zip(("a.xml", score), ("a.xml", score))));
        Assert.Equal(ImportFailure.NotMusicXml, Fails([0x50, 0x4B, 0x03, 0x04, 1, 2, 3]));
    }

    [Fact]
    public void ReadBoundedStopsPast20Mb()
    {
        using var big = new MemoryStream(new byte[ScoreImport.MaxBytes + 1]);
        Assert.Equal(ImportFailure.TooLarge, Assert.Throws<ScoreImportException>(() => ScoreImport.ReadBounded(big)).Reason);
        using var ok = new MemoryStream(new byte[ScoreImport.MaxBytes]);
        Assert.Equal(ScoreImport.MaxBytes, ScoreImport.ReadBounded(ok).Length);
    }

    [Fact]
    public void MxlRootfileIsReadAsXml()
    {
        var decoy = Encoding.UTF8.GetBytes("<score-partwise><work><work-title>Decoy</work-title></work></score-partwise>");
        byte[] Mxl(string container, string rootName) => Zip(
            ("META-INF/container.xml", Encoding.UTF8.GetBytes(container)),
            ("decoy.xml", decoy),
            (rootName, Encoding.UTF8.GetBytes(Score)));

        // Entities in the attribute are decoded, and a commented-out rootfile is not the rootfile.
        Assert.Contains("Ode", ScoreImport.MusicXml(Mxl("<container><rootfiles><rootfile full-path=\"music/A&amp;B.xml\"/></rootfiles></container>", "music/A&B.xml")), StringComparison.Ordinal);
        Assert.Contains("Ode", ScoreImport.MusicXml(Mxl("<container><!-- <rootfile full-path=\"decoy.xml\"/> --><rootfiles><rootfile full-path='main.xml'/></rootfiles></container>", "main.xml")), StringComparison.Ordinal);

        // A container with a DTD is not parsed (no entity expansion or external resource); the first score entry is used.
        Assert.Contains("Decoy", ScoreImport.MusicXml(Mxl("<!DOCTYPE c [<!ENTITY p \"main.xml\">]><container><rootfiles><rootfile full-path=\"&p;\"/></rootfiles></container>", "main.xml")), StringComparison.Ordinal);
    }

    [Fact]
    public void StoreRenamesACompleteFileIntoPlace()
    {
        var dir = Directory.CreateTempSubdirectory("pianocoach-store-").FullName;
        try
        {
            File.WriteAllText(Path.Combine(dir, "Ode.musicxml"), "taken");
            var path = ScoreImport.Store(dir, "Ode.mxl", "<score-partwise/>");
            Assert.Equal(Path.Combine(dir, "Ode 2.musicxml"), path);
            Assert.Equal("<score-partwise/>", File.ReadAllText(path));
            Assert.Equal(["Ode 2.musicxml", "Ode.musicxml"], Directory.GetFiles(dir).Select(Path.GetFileName).Order(StringComparer.Ordinal));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    [Fact]
    public void StoreLeavesNothingBehindWhenTheWriteFails()
    {
        var dir = Directory.CreateTempSubdirectory("pianocoach-store-").FullName;
        try
        {
            Assert.Throws<IOException>(() => ScoreImport.Store(dir, "Ode.mxl", output =>
            {
                output.Write(Encoding.UTF8.GetBytes("<score-partwise><part>"));
                throw new IOException("disk full");
            }));
            Assert.Empty(Directory.GetFiles(dir));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    /// <summary>M0 #79 R1: a refused sidecar fails the whole import; nothing of it is left or listed after a restart.</summary>
    [Fact]
    public void AnImportWhoseSidecarIsRefusedLeavesNothing()
    {
        var dir = Directory.CreateTempSubdirectory("pianocoach-store-").FullName;
        try
        {
            var blocker = Path.Combine(dir, "form-blocked" + ScoreMeta.Suffix);
            Directory.CreateDirectory(blocker);
            var meta = new ScoreMeta { Title = new("小星星", "Twinkle"), Level = 1 };
            Assert.ThrowsAny<Exception>(() => ScoreImport.Store(dir, "form-blocked.musicxml", "<score-partwise/>", meta));
            Assert.Empty(Directory.GetFiles(dir));
            Assert.True(Directory.Exists(blocker));

            ScoreImport.Sweep(dir);
            Assert.Empty(Directory.EnumerateFiles(dir, "*." + ScoreImport.Extension));

            Directory.Delete(blocker);
            var stored = ScoreImport.Store(dir, "form-blocked.musicxml", "<score-partwise/>", meta);
            Assert.Equal((meta.Title, meta.Level), ScoreMeta.Load(stored) is { } m ? (m.Title, m.Level) : default);
            Assert.Equal(["form-blocked.meta.json", "form-blocked.musicxml"], Directory.GetFiles(dir).Select(Path.GetFileName).Order(StringComparer.Ordinal));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    /// <summary>M0 #82 R1: two imports of the same name with details both succeed under different names, each with its own details.</summary>
    [Fact]
    public async Task ConcurrentImportsOfOneNameWithDetailsAllSucceed()
    {
        var dir = Directory.CreateTempSubdirectory("pianocoach-store-").FullName;
        try
        {
            for (var pair = 0; pair < 30; pair++)
            {
                using var go = new Barrier(2);
                var paths = await Task.WhenAll(Enumerable.Range(0, 2).Select(i => Task.Run(() =>
                {
                    var meta = new ScoreMeta { Title = new("", $"Ode {pair}-{i}") };
                    go.SignalAndWait();
                    return (Path: ScoreImport.Store(dir, "Ode.musicxml", $"<score-partwise id=\"{pair}-{i}\"/>", meta), Title: meta.Title);
                })));
                Assert.NotEqual(paths[0].Path, paths[1].Path);
                foreach (var (path, title) in paths)
                {
                    Assert.Equal(title, ScoreMeta.Load(path)?.Title);
                }
            }

            Assert.Equal(60, Directory.GetFiles(dir, "*.musicxml").Length);
            Assert.Equal(60, Directory.GetFiles(dir, "*" + ScoreMeta.Suffix).Length);
            Assert.Empty(Directory.GetFiles(dir, "*.partial"));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    [Fact]
    public void SweepRemovesWhatAnInterruptedImportLeft()
    {
        var dir = Directory.CreateTempSubdirectory("pianocoach-store-").FullName;
        try
        {
            foreach (var name in new[] { "Kept.musicxml", "Kept.meta.json", "Legacy.musicxml", "~import-1.partial", "Gone.meta.json", "Kept.meta.json.partial", "Kept.meta.json.ab12.partial" })
            {
                File.WriteAllText(Path.Combine(dir, name), "{}");
            }

            ScoreImport.Sweep(dir);
            Assert.Equal(["Kept.meta.json", "Kept.musicxml", "Legacy.musicxml"], Directory.GetFiles(dir).Select(Path.GetFileName).Order(StringComparer.Ordinal));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    [Theory]
    [InlineData("Hymn.MXL", "Hymn.musicxml")]
    [InlineData("ode.MXL", "ode 3.musicxml")]
    [InlineData("a:b?\u0001.xml", "ab.musicxml")]
    [InlineData("...", "Score.musicxml")]
    public void StoredNameIsSafeAndUnique(string original, string expected) =>
        Assert.Equal(expected, ScoreImport.StoredName(original, ["Ode.musicxml", "ODE 2.musicxml"]));

    [Fact]
    public async Task OverwriteWaitsOutAProgramBrieflyReadingTheStoredScore()
    {
        var dir = Directory.CreateTempSubdirectory("pc-overwrite-").FullName;
        try
        {
            var path = Path.Combine(dir, "Ode.musicxml");
            File.WriteAllText(path, "old");
            var reader = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
            var released = Task.Run(async () =>
            {
                await Task.Delay(300);
                await reader.DisposeAsync();
            });

            ScoreImport.Overwrite(path, "new");
            await released;

            Assert.Equal("new", File.ReadAllText(path));
            Assert.Equal([path], Directory.GetFiles(dir));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }

    [Fact]
    public void OverwriteFailsAndLeavesNoPartialWhenTheStoredScoreStaysOpen()
    {
        var dir = Directory.CreateTempSubdirectory("pc-overwrite-").FullName;
        try
        {
            var path = Path.Combine(dir, "Ode.musicxml");
            File.WriteAllText(path, "old");
            using (new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete))
            {
                Assert.Throws<UnauthorizedAccessException>(() => ScoreImport.Overwrite(path, "new", TimeSpan.FromMilliseconds(200)));
            }

            Assert.Equal("old", File.ReadAllText(path));
            Assert.Equal([path], Directory.GetFiles(dir));
        }
        finally
        {
            Directory.Delete(dir, true);
        }
    }
}
