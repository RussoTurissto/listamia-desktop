using System;
using System.IO;
using System.Linq;
using System.Security.Cryptography;

internal static class PreserveDiary
{
    private static string Canonical(string path)
    {
        if (String.IsNullOrWhiteSpace(path) || !Path.IsPathRooted(path))
            throw new InvalidOperationException("Missing absolute profile path");
        return Path.GetFullPath(path).TrimEnd(Path.DirectorySeparatorChar, Path.AltDirectorySeparatorChar);
    }

    private static bool Same(string a, string b)
    {
        return String.Equals(a, b, StringComparison.OrdinalIgnoreCase);
    }

    private static bool ContainsPath(string parent, string child)
    {
        return Same(parent, child) || child.StartsWith(parent + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase);
    }

    private static void RejectLink(string path)
    {
        if ((File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
            throw new IOException("Unexpected profile link: " + Path.GetFileName(path));
    }

    private static bool ProfileFile(string path)
    {
        string name = Path.GetFileName(path);
        return Same(name, "diary.db") || Same(name, "diary.db-wal") || Same(name, "diary.db-journal")
            || (name.StartsWith("diary.pre-", StringComparison.OrdinalIgnoreCase) && name.EndsWith(".db", StringComparison.OrdinalIgnoreCase));
    }

    private static string Digest(string path)
    {
        RejectLink(path);
        using (var stream = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read))
        using (var sha = SHA256.Create())
            return BitConverter.ToString(sha.ComputeHash(stream));
    }

    private static void CopyProfile(string root, string install, string previousVersion)
    {
        string legacy = Path.Combine(root, "Listamia");
        string destination = Path.Combine(root, "ListamiaData");
        // Installer and profile must never be nested, even for custom install directories.
        if (ContainsPath(install, destination) || ContainsPath(destination, install))
            throw new InvalidOperationException("Installation directory overlaps diary data");
        // A 0.2.3 or newer profile is already outside the installation tree.
        // Never compare an actively used current database to a stale legacy copy.
        Version old;
        if (Version.TryParse(previousVersion, out old) && old >= new Version(0,2,3) && Directory.Exists(destination))
        {
            RejectLink(destination);
            return;
        }
        if (!Directory.Exists(legacy)) return;
        RejectLink(legacy);
        if (!Directory.GetFiles(legacy).Any(ProfileFile)) return;

        string lockPath = Path.Combine(legacy, "instance.lock");
        if (File.Exists(lockPath)) RejectLink(lockPath);
        // Refuse to migrate a running old application. Retain all original files.
        using (var gate = new FileStream(lockPath, FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None))
        {
            string stage = Path.Combine(root, "ListamiaData.migration-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(stage);
            try
            {
                string[] files = Directory.GetFiles(legacy).Where(ProfileFile).ToArray();
                foreach (string file in files)
                {
                    RejectLink(file);
                    string copy = Path.Combine(stage, Path.GetFileName(file));
                    File.Copy(file, copy, false);
                    if (Digest(file) != Digest(copy)) throw new IOException("Profile copy verification failed");
                }
                if (Directory.Exists(destination))
                {
                    RejectLink(destination);
                    // An interrupted install can be retried only if its preserved copy still matches.
                    foreach (string file in files)
                    {
                        string name = Path.GetFileName(file);
                        string target = Path.Combine(destination, name);
                        if (!File.Exists(target) || Digest(target) != Digest(Path.Combine(stage, name)))
                            throw new IOException("Conflicting profile; both copies retained");
                    }
                    foreach (string name in new[] {"diary.db", "diary.db-wal", "diary.db-journal"})
                        if (File.Exists(Path.Combine(destination, name)) && !files.Any(f => Same(Path.GetFileName(f), name)))
                            throw new IOException("Conflicting SQLite profile");
                }
                else
                {
                    Directory.Move(stage, destination);
                }
            }
            finally
            {
                if (Directory.Exists(stage)) Directory.Delete(stage, true);
            }
        }
    }

    private static int Main(string[] args)
    {
        string log = null;
        try
        {
            if (args.Length != 3) throw new ArgumentException("Expected profile root, install directory, and previous version");
            string root = Canonical(args[0]);
            string currentUserRoot = Canonical(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData));
            // Never run migration against a different Windows account.
            if (!Same(root, currentUserRoot)) throw new InvalidOperationException("Installer user profile mismatch");
            log = Path.Combine(root, "ListamiaData-migration.log");
            if (DiaryShutdown.IsRunning(root)) throw new IOException("Listamia is still running; close it before updating");
            CopyProfile(root, Canonical(args[1]), args[2]);
            File.WriteAllText(log, "PASS: profile preservation completed");
            return 0;
        }
        catch (Exception e)
        {
            if (log != null)
            {
                try { File.WriteAllText(log, "FAIL: " + e.GetType().Name + ": " + e.Message); }
                catch { }
            }
            return 1;
        }
    }
}
