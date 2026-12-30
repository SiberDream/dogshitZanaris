using System;
using System.Diagnostics;
using System.IO;
using System.IO.Compression;
using System.Reflection;
using System.Threading;
using System.Windows.Forms;

internal static class WindowsLauncher
{
    private const string AppName = "dogshitZanaris";

    [STAThread]
    private static int Main(string[] args)
    {
        try
        {
            Application.EnableVisualStyles();
#if INSTALLER
            using (var payload = OpenPayload())
            using (var archive = new ZipArchive(payload, ZipArchiveMode.Read))
            {
                if (archive.GetEntry(AppName + ".exe") == null || archive.GetEntry("server-url.txt") == null)
                    throw new InvalidDataException("The installer payload is incomplete.");
                if (args.Length == 1 && args[0] == "--verify-payload") return 0;
                var choice = MessageBox.Show("Install dogshitZanaris and create a desktop shortcut?\n\nYes creates the shortcut. No installs without it.",
                    AppName, MessageBoxButtons.YesNoCancel, MessageBoxIcon.Question);
                if (choice == DialogResult.Cancel) return 0;
                var directory = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "dogshitzanaris");
                Directory.CreateDirectory(directory);
                if (Process.GetProcessesByName(AppName).Length > 0)
                    throw new InvalidOperationException("Close dogshitZanaris before installing an update.");
                foreach (var entry in archive.Entries)
                {
                    var target = Path.GetFullPath(Path.Combine(directory, entry.FullName));
                    if (!target.StartsWith(directory + Path.DirectorySeparatorChar, StringComparison.OrdinalIgnoreCase))
                        throw new InvalidDataException("The installer contains an invalid path.");
                    if (entry.Name.Length == 0) continue;
                    Directory.CreateDirectory(Path.GetDirectoryName(target));
                    entry.ExtractToFile(target, true);
                }
                var exe = Path.Combine(directory, AppName + ".exe");
                var programs = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
                Shortcut(Path.Combine(programs, AppName + ".lnk"), exe, directory);
                if (choice == DialogResult.Yes)
                    Shortcut(Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.DesktopDirectory), AppName + ".lnk"), exe, directory);
                Process.Start(exe);
            }
#else
            var directory = AppDomain.CurrentDomain.BaseDirectory.TrimEnd(Path.DirectorySeparatorChar);
            var profile = Path.Combine(directory, "profile");
            var info = new ProcessStartInfo
            {
                FileName = Path.Combine(directory, "java", "bin", "javaw.exe"),
                Arguments = "-Dlog4j.configurationFile=log4j2.xml -cp \"launcher;rsprox/*\" Launch",
                WorkingDirectory = directory,
                UseShellExecute = false,
            };
            // Applies to RSProx and to the RuneLite process it launches.
            info.EnvironmentVariables["JAVA_TOOL_OPTIONS"] = "-Duser.home=\"" + profile + "\"";
            bool firstInstance;
            using (var instance = new Mutex(true, @"Local\dogshitZanaris.Launcher", out firstInstance))
            {
                if (firstInstance)
                {
                    try
                    {
                        using (var process = Process.Start(info))
                            process.WaitForExit();
                    }
                    finally
                    {
                        instance.ReleaseMutex();
                    }
                }
            }
            if (!firstInstance)
                MessageBox.Show("Click Launch another client in the open launcher window.",
                    AppName, MessageBoxButtons.OK, MessageBoxIcon.Information);
#endif
            return 0;
        }
        catch (Exception error)
        {
            MessageBox.Show(error.Message, AppName, MessageBoxButtons.OK, MessageBoxIcon.Error);
            return 1;
        }
    }

#if INSTALLER
    private static Stream OpenPayload()
    {
#if EXTERNAL_PAYLOAD
        var path = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "launcher.zip");
        if (!File.Exists(path))
            throw new FileNotFoundException("Extract the entire installer ZIP, then run Setup.exe from the extracted folder.");
        return File.OpenRead(path);
#else
        return Assembly.GetExecutingAssembly().GetManifestResourceStream("launcher.zip");
#endif
    }
#endif

    private static void Shortcut(string path, string exe, string directory)
    {
        dynamic shell = Activator.CreateInstance(Type.GetTypeFromProgID("WScript.Shell"));
        dynamic link = shell.CreateShortcut(path);
        link.TargetPath = exe;
        link.WorkingDirectory = directory;
        link.Save();
    }
}
