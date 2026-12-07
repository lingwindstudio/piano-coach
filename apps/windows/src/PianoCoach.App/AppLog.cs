namespace PianoCoach.App;

/// <summary>
/// A plain text log in dated files (<c>app-yyyyMMdd.log</c>, the last <see cref="KeepDays"/> days kept), so a failure
/// leaves a record: caught errors with their stack, and what the app was doing (the score it loads, the device it
/// connects). Each line is appended and closed at once, so it is on disk even if the process then dies. Writing never throws.
/// </summary>
internal sealed class AppLog
{
    public const int KeepDays = 14;

    private readonly object _gate = new();
    private readonly Func<DateTimeOffset> _now;
    private bool _pruned;

    public AppLog(string directory, Func<DateTimeOffset>? now = null)
    {
        Directory = directory;
        _now = now ?? (() => DateTimeOffset.Now);
    }

    /// <summary>
    /// The app's log. It writes nothing until the app points it at the logs folder in its data folder on start
    /// (PIANOCOACH_DATA_DIR or %LOCALAPPDATA%\PianoCoach), so no line can land outside that folder.
    /// </summary>
    public static AppLog Current { get; set; } = new("");

    public string Directory { get; }

    public string CurrentFile => Path.Combine(Directory, $"app-{_now():yyyyMMdd}.log");

    public void Info(string message) => Write("INFO ", message);

    /// <summary>Detail for diagnosing input (each note and dropped key); written like <see cref="Info"/>.</summary>
    public void Debug(string message) => Write("DEBUG", message);

    public void Error(string where, Exception error) => Write("ERROR", $"{where}: {error}");

    /// <summary>
    /// Runs <paramref name="action"/>. If it throws, the error is logged and handed to <paramref name="report"/> (which
    /// must not throw either; a failure there is only logged) and false is returned: one failing input or callback never
    /// takes the app down.
    /// </summary>
    public bool Guard(string where, Action action, Action<string, Exception>? report = null)
    {
        try
        {
            action();
            return true;
        }
        catch (Exception e)
        {
            Error(where, e);
            try
            {
                report?.Invoke(where, e);
            }
            catch (Exception r)
            {
                Error($"{where} (reporting it)", r);
            }

            return false;
        }
    }

    private void Write(string level, string message)
    {
        try
        {
            if (Directory.Length == 0)
            {
                return;
            }

            lock (_gate)
            {
                System.IO.Directory.CreateDirectory(Directory);
                File.AppendAllText(CurrentFile, $"{_now():yyyy-MM-dd HH:mm:ss.fff zzz} {level} [{Environment.CurrentManagedThreadId}] {message}{Environment.NewLine}");
                if (!_pruned)
                {
                    _pruned = true;
                    Prune();
                }
            }
        }
        catch (Exception e) when (e is IOException or UnauthorizedAccessException or ArgumentException or NotSupportedException)
        {
            // A log that cannot be written must not become the failure.
        }
    }

    private void Prune()
    {
        var oldest = $"app-{_now().AddDays(-KeepDays):yyyyMMdd}.log";
        foreach (var file in System.IO.Directory.EnumerateFiles(Directory, "app-*.log"))
        {
            if (string.CompareOrdinal(Path.GetFileName(file), oldest) < 0)
            {
                File.Delete(file);
            }
        }
    }
}
