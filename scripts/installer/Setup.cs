using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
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

    [STAThread]
    private static int Main(string[] args)
    {
        bool silent = Array.Exists(args, a => a.StartsWith("/q", StringComparison.OrdinalIgnoreCase) ||
            a.Equals("/quiet", StringComparison.OrdinalIgnoreCase) || a.Equals("/passive", StringComparison.OrdinalIgnoreCase));
        string directory = null;
        try
        {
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
        }
    }
}
