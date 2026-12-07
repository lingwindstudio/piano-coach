using System.Text.RegularExpressions;

namespace PianoCoach.Tests;

/// <summary>
/// PIANOCOACH_DATA_DIR isolates an install (W35): everything the app writes (logs, history, profiles, settings, imported
/// scores, OMR work folders) lives under <c>MainWindow.DataDir</c>. These checks keep any other per-user location out of
/// the app's code; tests/ui/DataDirIsolationE2E.ps1 checks the running app writes nothing to the real per-user folders.
/// </summary>
public sealed class DataIsolationTests
{
    private static readonly Regex PerUserFolder = new(
        @"SpecialFolder\.|GetTempPath|GetTempFileName|ApplicationData\.Current|KnownFolders\.|Environment\.GetEnvironmentVariable\(""(LOCALAPPDATA|APPDATA|TEMP|TMP|USERPROFILE)""\)|IsolatedStorage");

    [Fact]
    public void OnlyTheDataFolderResolvesAPerUserLocation()
    {
        var src = Path.Combine(Path.GetDirectoryName(FixtureTests.FixturesDir)!, "apps", "windows", "src");
        var uses = Directory.EnumerateFiles(src, "*.cs", SearchOption.AllDirectories)
            .Where(f => !f.Contains($"{Path.DirectorySeparatorChar}obj{Path.DirectorySeparatorChar}") && !f.Contains($"{Path.DirectorySeparatorChar}bin{Path.DirectorySeparatorChar}"))
            .SelectMany(f => File.ReadLines(f).Select((line, i) => (File: Path.GetRelativePath(src, f), Line: i + 1, Text: line.Trim())))
            .Where(l => !l.Text.StartsWith("//", StringComparison.Ordinal) && PerUserFolder.IsMatch(l.Text))
            .Select(l => $"{l.File}:{l.Line}: {l.Text}")
            .ToList();

        var only = Assert.Single(uses);
        Assert.StartsWith($"PianoCoach.App{Path.DirectorySeparatorChar}MainWindow.History.cs:", only);
        Assert.Contains("SpecialFolder.LocalApplicationData", only);
    }
}
