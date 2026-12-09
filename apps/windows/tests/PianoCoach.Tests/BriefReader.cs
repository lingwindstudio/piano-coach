namespace PianoCoach.Tests;

/// <summary>
/// Another program holding a file open for reading (a scan, the indexer, a test script polling it) until a write to it
/// is under way: it lets go <see cref="HoldAfterPartialMs"/> after a <c>*.partial</c> appears next to the file, so the
/// write's first replace is refused. The release runs on its own thread, so a busy thread pool cannot delay it.
/// </summary>
internal sealed class BriefReader : IDisposable
{
    public const int HoldAfterPartialMs = 100;

    private readonly FileStream _stream;
    private readonly Thread _thread;
    private volatile bool _cancelled;

    public BriefReader(string path)
    {
        _stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.ReadWrite | FileShare.Delete);
        var dir = Path.GetDirectoryName(Path.GetFullPath(path))!;
        _thread = new Thread(() =>
        {
            while (!_cancelled && Directory.GetFiles(dir, "*.partial").Length == 0)
            {
                Thread.Sleep(5);
            }

            Thread.Sleep(HoldAfterPartialMs);
            _stream.Dispose();
        })
        {
            IsBackground = true,
        };
        _thread.Start();
    }

    public void Dispose()
    {
        _cancelled = true;
        _thread.Join();
    }
}
