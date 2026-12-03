using Microsoft.Win32;

namespace ClipMesh.Windows;

public interface IStartupRegistration
{
    bool IsEnabled { get; }
    void SetEnabled(bool enabled);
}

// Current-user opt-in only. No service, scheduled task or administrator rights.
public sealed class WindowsStartupRegistration : IStartupRegistration
{
    public const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    public const string ValueName = "ClipMesh";
    readonly string _executablePath;
    readonly string _runKeyPath;
    public string Command { get; }

    public WindowsStartupRegistration(string executablePath, string runKeyPath = RunKeyPath)
    {
        if (!Path.IsPathFullyQualified(executablePath) || executablePath.Any(c => c == '"' || char.IsControl(c)))
            throw new ArgumentException("需要有效的程序绝对路径。", nameof(executablePath));
        _executablePath = Path.GetFullPath(executablePath);
        _runKeyPath = runKeyPath;
        Command = "\"" + _executablePath + "\" --tray";
    }

    public bool IsEnabled
    {
        get
        {
            using var user = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, RegistryView.Registry64);
            using var key = user.OpenSubKey(_runKeyPath);
            return string.Equals(key?.GetValue(ValueName, null, RegistryValueOptions.DoNotExpandEnvironmentNames) as string,
                Command, StringComparison.OrdinalIgnoreCase);
        }
    }

    public void SetEnabled(bool enabled)
    {
        if (enabled)
        {
            if (!File.Exists(_executablePath)) throw new FileNotFoundException("找不到 ClipMesh 程序。", _executablePath);
            if (Command.Length > 260) throw new IOException("程序路径太长，请将 ClipMesh 安装到较短的路径。 ");
            using var user = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, RegistryView.Registry64);
            using var key = user.CreateSubKey(_runKeyPath, writable: true);
            key.SetValue(ValueName, Command, RegistryValueKind.String);
        }
        else
        {
            using var user = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, RegistryView.Registry64);
            using var key = user.OpenSubKey(_runKeyPath, writable: true);
            // Another installation may now own the registration; preserve it.
            if (string.Equals(key?.GetValue(ValueName) as string, Command, StringComparison.OrdinalIgnoreCase))
                key!.DeleteValue(ValueName, throwOnMissingValue: false);
        }
    }
}
