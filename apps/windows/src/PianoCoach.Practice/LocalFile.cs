namespace PianoCoach.Practice;

/// <summary>
/// Files kept in the app's private local folder: one lock per file across windows and app instances, files that cannot be
/// read are moved aside (never overwritten), and writes go to a flushed partial file that then replaces the old one whole.
/// </summary>
internal static class LocalFile
{
    private static readonly TimeSpan LockTimeout = TimeSpan.FromSeconds(10);

    /// <summary>One lock name per file (by full path, case-insensitive like the file system), shared by every process of this user's session.</summary>
    public static string MutexName(string kind, string fullPath) => $@"Local\PianoCoach.{kind}." +
        Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(fullPath.ToUpperInvariant())));

    /// <summary>Runs <paramref name="body"/> holding the named lock; throws <see cref="IOException"/> with <paramref name="busy"/> if another owner keeps it.</summary>
    public static T Locked<T>(string mutexName, string busy, Func<T> body)
    {
        using var mutex = new Mutex(false, mutexName);
        try
        {
            if (!mutex.WaitOne(LockTimeout))
            {
                throw new IOException(busy);
            }
        }
        catch (AbandonedMutexException)
        {
            // An owner ended without releasing it (a crash); its write either moved into place or left a partial file.
        }

        try
        {
            return body();
        }
        finally
        {
            mutex.ReleaseMutex();
        }
    }

    /// <summary>Deletes partial files of a write that was cut short (crash, power loss); the file itself is still whole.</summary>
    public static void DeletePartials(string path)
    {
        var dir = Path.GetDirectoryName(path)!;
        if (Directory.Exists(dir))
        {
            foreach (var partial in Directory.EnumerateFiles(dir, Path.GetFileName(path) + ".*.partial"))
            {
                File.Delete(partial);
            }
        }
    }

    /// <summary>Moves an unreadable file to <c>.unreadable</c> (or <c>.unreadable-N</c>) and returns that file name; throws if it cannot be kept.</summary>
    public static string SetAside(string path)
    {
        var aside = Enumerable.Range(0, int.MaxValue)
            .Select(i => path + (i == 0 ? ".unreadable" : $".unreadable-{i}"))
            .First(p => !File.Exists(p));
        File.Move(path, aside);
        return Path.GetFileName(aside);
    }

    /// <summary>
    /// Moves <paramref name="partial"/> over <paramref name="path"/>. Windows refuses to replace a file that any program
    /// has open, even one sharing delete (a virus scan, the search indexer, a backup), so a refused replace is tried again
    /// for up to <paramref name="busyFor"/> (one second by default) before it fails.
    /// </summary>
    public static void ReplaceWhenFree(string partial, string path, TimeSpan? busyFor = null)
    {
        var deadline = Environment.TickCount64 + (long)(busyFor ?? TimeSpan.FromSeconds(1)).TotalMilliseconds;
        while (true)
        {
            try
            {
                File.Move(partial, path, overwrite: true);
                return;
            }
            catch (Exception e) when (e is UnauthorizedAccessException or IOException && File.Exists(partial) && Environment.TickCount64 < deadline)
            {
                Thread.Sleep(50);
            }
        }
    }

    public static void WriteWhole(string path, string text)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var partial = $"{path}.{Guid.NewGuid():N}.partial";
        try
        {
            using (var stream = new FileStream(partial, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            using (var writer = new StreamWriter(stream, new System.Text.UTF8Encoding(false)))
            {
                writer.Write(text);
                writer.Flush();
                stream.Flush(flushToDisk: true);
            }

            ReplaceWhenFree(partial, path);
        }
        catch
        {
            try
            {
                File.Delete(partial);
            }
            catch (Exception cleanup) when (cleanup is IOException or UnauthorizedAccessException)
            {
            }

            throw;
        }
    }
}
