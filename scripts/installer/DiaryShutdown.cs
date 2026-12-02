using System;
using System.IO;
using System.Threading;

internal static class DiaryShutdown
{
    private static readonly string[] Profiles = { "ListamiaData", "Listamia" };

    private static bool Locked(string directory)
    {
        string path = Path.Combine(directory, "instance.lock");
        if (!File.Exists(path)) return false;
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Unexpected diary lock link");
        try
        {
            using (var stream = new FileStream(path, FileMode.Open, FileAccess.ReadWrite, FileShare.None)) { }
            return false;
        }
        catch (IOException) { return true; }
    }

    internal static bool IsRunning(string root)
    {
        foreach (string profile in Profiles)
            if (Locked(Path.Combine(root, profile))) return true;
        return false;
    }

    internal static bool RequestAndWait(string root)
    {
        var requests = new System.Collections.Generic.List<string>();
        try
        {
            foreach (string profile in Profiles)
            {
                string directory = Path.Combine(root, profile);
                if (!Locked(directory)) continue;
                if ((File.GetAttributes(directory) & FileAttributes.ReparsePoint) != 0)
                    throw new IOException("Unexpected diary directory link");
                string request = Path.Combine(directory, "close-for-update.request");
                // Do not follow links or overwrite existing files.
                try
                {
                    using (var file = new FileStream(request, FileMode.CreateNew, FileAccess.Write, FileShare.Read)) { }
                    requests.Add(request);
                }
                catch (IOException) { if (!File.Exists(request)) throw; }
            }
            var timer = System.Diagnostics.Stopwatch.StartNew();
            while (IsRunning(root) && timer.ElapsedMilliseconds < 12000) Thread.Sleep(150);
            return !IsRunning(root);
        }
        finally
        {
            foreach (string request in requests)
                try { File.Delete(request); } catch (IOException) { }
        }
    }
}
