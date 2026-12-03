using System.IO;
using System.Reflection;
using System.Security;
using System.Text.Json;
using System.Windows;
using System.Windows.Automation.Peers;
using System.Windows.Automation.Provider;
using System.Windows.Controls;
using System.Windows.Threading;
using ClipMesh.Windows;
using Microsoft.Win32;

internal static class Program
{
    static readonly Dictionary<string, bool> Results = new();
    static readonly string Output = Path.Combine(Environment.CurrentDirectory, "build", "qa", "windows-startup-065");
    const BindingFlags Private = BindingFlags.Instance | BindingFlags.NonPublic;
    static void Check(bool ok, string name)
    {
        if (!ok) throw new Exception(name);
        Results[name] = true; Console.WriteLine("PASS " + name);
    }
    static void Pump() => Dispatcher.CurrentDispatcher.Invoke(() => { }, DispatcherPriority.ApplicationIdle);
    static T Field<T>(MainWindow window, string name) => (T)typeof(MainWindow).GetField(name, Private)!.GetValue(window)!;
    static void Invoke(MainWindow window, string name, params object[] args)
    {
        typeof(MainWindow).GetMethod(name, Private)!.Invoke(window, args); Pump();
    }
    static void Toggle(CheckBox box)
    {
        var peer = new CheckBoxAutomationPeer(box);
        ((IToggleProvider)peer.GetPattern(PatternInterface.Toggle)).Toggle(); Pump();
    }
    static void Close(MainWindow window)
    {
        typeof(MainWindow).GetField("_exit", Private)!.SetValue(window, true); window.Close(); Pump();
    }
    [STAThread] static int Main()
    {
        Directory.CreateDirectory(Output);
        var tag = Guid.NewGuid().ToString("N");
        var keyPath = @"Software\ClipMesh\StartupChecks\" + tag;
        using var user = RegistryKey.OpenBaseKey(RegistryHive.CurrentUser, RegistryView.Registry64);
        var app = new Application { ShutdownMode = ShutdownMode.OnExplicitShutdown };
        System.Windows.Media.RenderOptions.ProcessRenderMode = System.Windows.Interop.RenderMode.SoftwareOnly;
        try
        {
            // Synthetic subkey, never the actual Windows Run key.
            var fixture = Path.Combine(Output, "空 格 program " + tag); Directory.CreateDirectory(fixture);
            var exe = Path.Combine(fixture, "ClipMesh.Windows.exe"); File.WriteAllText(exe, "synthetic executable fixture, never launched");
            var startup = new WindowsStartupRegistration(exe, keyPath);
            Check(!startup.IsEnabled && user.OpenSubKey(keyPath) is null, "default_off_does_not_create_registration");
            startup.SetEnabled(true);
            using (var key = user.OpenSubKey(keyPath))
                Check(startup.IsEnabled && (string?)key!.GetValue("ClipMesh") == '"' + exe + "\" --tray"
                    && key.GetValueKind("ClipMesh") == RegistryValueKind.String, "enable_quotes_unicode_and_spaces_with_tray_argument");
            startup.SetEnabled(true); Check(startup.IsEnabled, "enable_is_idempotent");
            startup.SetEnabled(false); startup.SetEnabled(false); Check(!startup.IsEnabled, "disable_removes_registration_and_is_idempotent");
            var otherCommand = "\"E:\\Other ClipMesh\\ClipMesh.Windows.exe\" --tray";
            using (var key = user.CreateSubKey(keyPath)) { key.SetValue("ClipMesh", otherCommand); key.SetValue("Unrelated", "keep"); }
            startup.SetEnabled(false);
            using (var key = user.OpenSubKey(keyPath))
                Check((string?)key!.GetValue("ClipMesh") == otherCommand && (string?)key.GetValue("Unrelated") == "keep", "disable_preserves_other_installation_and_unrelated_values");
            startup.SetEnabled(true);
            Check(new WindowsStartupRegistration(exe, keyPath).IsEnabled, "registration_survives_service_recreation");
            var missing = new WindowsStartupRegistration(Path.Combine(fixture, "missing.exe"), keyPath);
            bool rejected = false; try { missing.SetEnabled(true); } catch (FileNotFoundException) { rejected = true; }
            Check(rejected && startup.IsEnabled, "missing_executable_does_not_replace_existing_registration");
            rejected = false; try { _ = new WindowsStartupRegistration("relative.exe", keyPath); } catch (ArgumentException) { rejected = true; }
            Check(rejected, "relative_path_rejected");
            startup.SetEnabled(false);
            var profile = Path.Combine(Output, "profile-" + tag);
            var window = new MainWindow(profile, previewMode: true, startupRegistration: startup);
            window.Show(); Pump(); Invoke(window, "Navigate", "settings");
            var box = Field<CheckBox>(window, "_startupToggle");
            Check(box.Content as string == "开机自启" && box.IsEnabled && box.IsChecked == false, "native_settings_exposes_opt_in_toggle");
            Toggle(box); Check(startup.IsEnabled && box.IsChecked == true, "native_toggle_enables_registration");
            Toggle(box); Check(!startup.IsEnabled && box.IsChecked == false, "native_toggle_disables_registration");
            startup.SetEnabled(true); Invoke(window, "Navigate", "settings");
            Check(box.IsChecked == true, "reopening_settings_reads_current_registration");
            startup.SetEnabled(false); Close(window);
            var failure = new FailingStartup();
            window = new MainWindow(Path.Combine(Output, "failure-" + tag), previewMode: true, startupRegistration: failure);
            window.Show(); Pump(); Invoke(window, "Navigate", "settings"); box = Field<CheckBox>(window, "_startupToggle");
            Toggle(box);
            Check(box.IsChecked == false && Field<TextBlock>(window, "_startupStatus").Text.Contains("未保存"), "failed_enable_rolls_back_toggle_and_displays_error");
            failure.Enabled = true; Invoke(window, "Navigate", "settings"); Toggle(box);
            Check(box.IsChecked == true && Field<TextBlock>(window, "_startupStatus").Text.Contains("未保存"), "failed_disable_preserves_enabled_state");
            failure.ReadFailure = true; Invoke(window, "Navigate", "settings");
            Check(!box.IsEnabled && Field<TextBlock>(window, "_startupStatus").Text.Contains("无法读取"), "read_failure_does_not_crash_settings"); Close(window);
            window = new MainWindow(Path.Combine(Output, "tray-" + tag), startInTray: true, previewMode: true);
            window.Show(); Pump();
            Check(!window.IsVisible && !window.ShowInTaskbar && !window.ShowActivated, "tray_start_hides_without_pairing_file_or_activation");
            Check(!Field<CheckBox>(window, "_startupToggle").IsEnabled, "isolated_profile_cannot_modify_real_startup");
            Invoke(window, "ShowHistory");
            Check(window.IsVisible && window.WindowState == WindowState.Normal && window.ShowInTaskbar && window.ShowActivated, "tray_open_restores_normal_window_and_taskbar"); Close(window);
            File.WriteAllText(Path.Combine(Output, "startup-results.json"), JsonSerializer.Serialize(new {
                checks = Results, real_run_key_modified = false, real_clipboard_used = false, reboot_tested = false
            }, new JsonSerializerOptions { WriteIndented = true }));
            Console.WriteLine(Results.Count + " startup checks passed."); return 0;
        }
        catch (Exception error) { Console.Error.WriteLine(error); return 1; }
        finally
        {
            foreach (var window in app.Windows.Cast<Window>().ToArray())
            {
                if (window is MainWindow main) Close(main); else window.Close();
            }
            // Remove only this run's GUID-named synthetic registry key.
            user.DeleteSubKeyTree(keyPath, throwOnMissingSubKey: false); app.Shutdown();
        }
    }
    sealed class FailingStartup : IStartupRegistration
    {
        public bool Enabled, ReadFailure;
        public bool IsEnabled => ReadFailure ? throw new SecurityException("Synthetic read failure") : Enabled;
        public void SetEnabled(bool enabled) => throw new UnauthorizedAccessException("Synthetic write failure");
    }
}
