using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;
using Microsoft.Win32;
using System.Windows.Forms;

[assembly: AssemblyTitle("Установка Листамии")]
[assembly: AssemblyDescription("Установка Листамии")]
[assembly: AssemblyCompany("Listamia")]
[assembly: AssemblyProduct("Listamia")]
[assembly: AssemblyVersion("0.2.4.0")]
[assembly: AssemblyFileVersion("0.2.4.0")]

internal static class Setup
{
    // Quote each argument according to Windows command-line escaping rules.
    private static string Quote(string value)
    {
        var result = new StringBuilder("\"");
        int slashes = 0;
        foreach (char c in value)
        {
            if (c == '\\') { slashes++; continue; }
            if (c == '"') result.Append('\\', slashes * 2 + 1);
            else result.Append('\\', slashes);
            result.Append(c);
            slashes = 0;
        }
        result.Append('\\', slashes * 2);
        return result.Append('"').ToString();
    }

    private static bool InsideInstalledDirectory()
    {
        string self = Path.GetFullPath(Assembly.GetExecutingAssembly().Location);
        using (var uninstall = Registry.CurrentUser.OpenSubKey(@"Software\Microsoft\Windows\CurrentVersion\Uninstall"))
        {
            if (uninstall == null) return false;
            foreach (string key in uninstall.GetSubKeyNames())
            {
                using (var entry = uninstall.OpenSubKey(key))
                {
                    if (entry == null || !String.Equals(entry.GetValue("DisplayName") as string,"Listamia",StringComparison.OrdinalIgnoreCase)) continue;
                    string location = entry.GetValue("InstallLocation") as string;
                    if (String.IsNullOrWhiteSpace(location) || !Path.IsPathRooted(location)) continue;
                    string dir = Path.GetFullPath(location).TrimEnd('\\','/') + Path.DirectorySeparatorChar;
                    if (self.StartsWith(dir,StringComparison.OrdinalIgnoreCase)) return true;
                }
            }
        }
        return false;
    }

    [STAThread]
    private static int Main(string[] args)
    {
        bool silent = Array.Exists(args, a => a.StartsWith("/q", StringComparison.OrdinalIgnoreCase) ||
            a.Equals("/quiet", StringComparison.OrdinalIgnoreCase) || a.Equals("/passive", StringComparison.OrdinalIgnoreCase));
        string directory = null;
        Mutex mutex = null;
        bool ownsMutex = false;
        try
        {
            mutex = new Mutex(false,@"Local\ListamiaSetup");
            try { ownsMutex = mutex.WaitOne(0); }
            catch (AbandonedMutexException) { ownsMutex = true; }
            if (!ownsMutex)
            {
                if (!silent) MessageBox.Show("Установка Листамии уже запущена.", "Листамия", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return 1618;
            }
            if (InsideInstalledDirectory())
            {
                if (!silent) MessageBox.Show("Переместите установщик из папки установленной Листамии в папку загрузок и запустите его снова.",
                    "Установка Листамии", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return 1602;
            }

            string root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
            while (DiaryShutdown.IsRunning(root))
            {
                if (DiaryShutdown.RequestAndWait(root)) break;
                if (silent) return 1602;
                if (MessageBox.Show("Листамия ещё работает. Сохраните открытые изменения, затем выберите «Выйти» в меню значка Листамии рядом с часами. После этого повторите попытку.",
                    "Установка Листамии", MessageBoxButtons.RetryCancel, MessageBoxIcon.Information) != DialogResult.Retry) return 1602;
            }

            directory = Path.Combine(Path.GetTempPath(), "ListamiaSetup-" + Guid.NewGuid().ToString("N"));
            Directory.CreateDirectory(directory);
            string package = Path.Combine(directory, "Listamia.msi");
            using (var embedded = Assembly.GetExecutingAssembly().GetManifestResourceStream("Listamia.msi"))
            {
                if (embedded == null) throw new IOException("Не найден установочный пакет");
                using (var output = new FileStream(package, FileMode.CreateNew, FileAccess.Write, FileShare.None))
                    embedded.CopyTo(output);
            }
            var arguments = new StringBuilder("/i ").Append(Quote(package)).Append(" /norestart");
            foreach (string arg in args) arguments.Append(' ').Append(Quote(arg));
            var info = new ProcessStartInfo(Path.Combine(Environment.SystemDirectory,"msiexec.exe"), arguments.ToString());
            info.UseShellExecute = false;
            using (var process = Process.Start(info))
            {
                if (process == null) throw new IOException("Не удалось запустить установщик");
                process.WaitForExit();
                int code = process.ExitCode;
                if (!silent && code == 3010)
                    MessageBox.Show("Для завершения установки Windows требуется перезагрузка. Сохраните свою работу и перезагрузите компьютер в удобное время.",
                        "Листамия", MessageBoxButtons.OK, MessageBoxIcon.Information);
                return code;
            }
        }
        catch (Exception)
        {
            if (!silent) MessageBox.Show("Не удалось запустить установку. Проверьте свободное место и права доступа, затем повторите попытку.",
                "Установка Листамии", MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1603;
        }
        finally
        {
            if (directory != null)
                try { Directory.Delete(directory,true); } catch (IOException) { } catch (UnauthorizedAccessException) { }
            if (mutex != null) { if (ownsMutex) mutex.ReleaseMutex(); mutex.Dispose(); }
        }
    }
}
