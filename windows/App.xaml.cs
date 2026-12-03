using System.Windows;
using System.Security.Cryptography;
using System.Text;

namespace ClipMesh.Windows;
public partial class App : Application
{
    Mutex? _instance;
    bool _ownsInstance;
    [System.STAThread]
    public static void Main()
    {
        // A clipboard utility has no animation workload that needs a dedicated GPU render path.
        System.Windows.Media.RenderOptions.ProcessRenderMode = System.Windows.Interop.RenderMode.SoftwareOnly;
        new App().Run();
    }
    protected override void OnStartup(StartupEventArgs e)
    {
        base.OnStartup(e);
        string? dataRoot = null;
        int pairingPort = PairingHost.DefaultPort;
        for (int i = 0; i < e.Args.Length - 1; i++)
            if (e.Args[i] == "--data-dir") dataRoot = Path.GetFullPath(e.Args[++i]);
            else if (e.Args[i] == "--pairing-port" && int.TryParse(e.Args[++i], out var port) && port is >= 0 and <= 65535) pairingPort = port;
        var root = Path.GetFullPath(dataRoot ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ClipMesh"));
        var hash = Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(root.TrimEnd(Path.DirectorySeparatorChar).ToUpperInvariant())));
        _instance = new Mutex(true, @"Local\ClipMesh-" + hash, out _ownsInstance);
        if (!_ownsInstance) { if (!e.Args.Contains("--tray")) MessageBox.Show("ClipMesh 已在系统托盘运行。", "ClipMesh"); Shutdown(); return; }
        // An alternate pairing port is for isolated QA profiles only.
        if (pairingPort != PairingHost.DefaultPort && dataRoot is null) { Shutdown(2); return; }
        ShutdownMode = ShutdownMode.OnExplicitShutdown;
        if (!LegalNotice.EnsureConsent(root)) { Shutdown(); return; }
        var window = new MainWindow(dataRoot, e.Args.Contains("--tray"), pairingPort);
        MainWindow = window; ShutdownMode = ShutdownMode.OnMainWindowClose; window.Show();
    }
    protected override void OnExit(ExitEventArgs e)
    {
        if (_ownsInstance) _instance?.ReleaseMutex();
        _instance?.Dispose();
        base.OnExit(e);
    }
}
