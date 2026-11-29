using System.Collections.ObjectModel;
using System.Text;
using System.Text.Json;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Data;
using System.Windows.Interop;
using System.Windows.Media.Imaging;
using Forms = System.Windows.Forms;

namespace ClipMesh.Windows;

public partial class MainWindow : Window
{
    readonly ObservableCollection<StoredClip> _history = new();
    readonly CancellationTokenSource _lifetime = new();
    readonly SemaphoreSlim _sendGate = new(1, 1);
    readonly TextBlock Status = new();
    readonly ListView History = new();
    readonly string _root;
    readonly int _pairingPort;
    ClipStore? _store;
    ClipboardMonitor? _monitor;
    Forms.NotifyIcon? _tray;
    WebSocketRelayTransport? _transport;
    RelaySettings? _settings;
    CloudRelay? _cloud;
    readonly TextBlock _cloudStatus = new() { Text = "云端未登录；局域网配对后即可使用", TextWrapping = TextWrapping.Wrap };
    readonly HashSet<Guid> _receivedIds = new();
    readonly System.Windows.Threading.DispatcherTimer _retryDelivery = new() { Interval = TimeSpan.FromSeconds(5) };
    byte[]? _encryptionKey;
    byte[]? _signingSeed;
    bool _paused;
    bool _exit;
    Task? _relayTask;
    ManagedRelayHost? _managedRelay;
    PairingHost? _pairing;
    readonly TextBlock _pairingStatus = new() { TextWrapping = TextWrapping.Wrap };
    readonly bool _previewMode;
    readonly Action<ClipRecord>? _clipboardWriter;

    public MainWindow(string? dataRoot = null, bool startInTray = false, int pairingPort = PairingHost.DefaultPort, bool previewMode = false, Action<ClipRecord>? clipboardWriter = null)
    {
        _pairingPort = pairingPort; _previewMode = previewMode; _clipboardWriter = clipboardWriter;
        _root = dataRoot ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ClipMesh");
        InitializeComponent(); History.ItemsSource = _history;
        CollectionViewSource.GetDefaultView(_history).Filter = value => value is StoredClip item && (_historyFilter == "all" || item.Kind == _historyFilter);
        _retryDelivery.Tick += async (_, _) => await FlushOutboxAsync(); if (!_previewMode) _retryDelivery.Start();
        SourceInitialized += (_, _) =>
        {
            if (_previewMode) return;
            _monitor = new ClipboardMonitor(new WindowInteropHelper(this).Handle, Capture,
                () => !_paused && _store is not null);
            _monitor.Start(); SetupTray();
        };
        Loaded += async (_, _) => { if (startInTray && File.Exists(Path.Combine(_root, "relay.json"))) Hide(); await InitializeAsync(); };
        StateChanged += (_, _) => { if (WindowState == WindowState.Minimized) Hide(); };
        Closing += (_, e) => { if (!_exit) { e.Cancel = true; Hide(); } };
        Closed += (_, _) =>
        {
            _lifetime.Cancel(); _transport?.Abort(); _monitor?.Dispose(); _managedRelay?.Dispose();
            _retryDelivery.Stop(); _cloud?.Dispose();
            if (_pairing is not null) _ = _pairing.DisposeAsync();
            if (_tray is not null) { _tray.Visible = false; _tray.ContextMenuStrip?.Dispose(); _tray.Dispose(); }
        };
    }

    async Task InitializeAsync()
    {
        try
        {
            _store = new ClipStore(_root);
            await _store.ImportLegacyAsync();
            RefreshHistory();
            Status.Text = "正在监听本机剪贴板";
        }
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException)
        {
            _store = null; Status.Text = "本地记录无法读取，原文件已保留；请检查数据目录"; return;
        }
        if (_previewMode) { Status.Text = "本地记录预览"; return; }
        _pairButton.IsEnabled = true;
        var file = Path.Combine(_root, "relay.json");
        if (!File.Exists(file)) { Status.Text = "首次使用，正在自动准备手机连接"; await BeginPairingAsync(reveal: false); return; }
        try
        {
            using var input = File.OpenRead(file);
            _settings = JsonSerializer.Deserialize<RelaySettings>(input) ?? throw new JsonException();
            _encryptionKey = Convert.FromBase64String(_settings.EncryptionKey);
            _signingSeed = Convert.FromBase64String(_settings.SigningSeed);
            if (_encryptionKey.Length != 32 || _signingSeed.Length != 32 ||
                !Uri.TryCreate(_settings.Endpoint, UriKind.Absolute, out var uri) || uri.Scheme is not ("ws" or "wss"))
                throw new FormatException();
            if (File.Exists(Path.Combine(_root, ManagedRelayHost.Marker)))
                _managedRelay = await ManagedRelayHost.ResumeAsync(_root, _settings, _lifetime.Token);
            _relayTask = RunRelayAsync();
            EnsureCloud();
        }
        catch { _settings = null; Status.Text = "中继配置无效或无法启动，正在记录本机剪贴板"; }
    }

    void ShowHistory() { Show(); WindowState = WindowState.Normal; Navigate("history"); Activate(); }

    void SetupTray()
    {
        var menu = new Forms.ContextMenuStrip();
        var open = new Forms.ToolStripMenuItem("打开历史记录"); open.Click += (_, _) => ShowHistory();
        var pause = new Forms.ToolStripMenuItem("暂停同步");
        pause.Click += (_, _) => { SetPaused(!_paused); pause.Text = _paused ? "恢复同步" : "暂停同步"; };
        var connect = new Forms.ToolStripMenuItem("连接手机"); connect.Click += async (_, _) => { ShowHistory(); await BeginPairingAsync(); };
        var clear = new Forms.ToolStripMenuItem("清空记录"); clear.Click += (_, _) => { ShowHistory(); ClearRecords(); };
        var exit = new Forms.ToolStripMenuItem("退出"); exit.Click += (_, _) => { _exit = true; Close(); };
        menu.Items.AddRange(new Forms.ToolStripItem[] { open, connect, pause, clear, exit });
        _tray = new Forms.NotifyIcon { Icon = System.Drawing.Icon.ExtractAssociatedIcon(Environment.ProcessPath!) ?? System.Drawing.SystemIcons.Application, Text = "ClipMesh", Visible = true, ContextMenuStrip = menu };
        _tray.DoubleClick += (_, _) => { Show(); WindowState = WindowState.Normal; Navigate("home"); Activate(); };
    }

    async Task BeginPairingAsync(bool reveal = true)
    {
        if (_previewMode) return;
        _pairButton.IsEnabled = false; Show(); WindowState = WindowState.Normal; Navigate("home"); Activate();
        if (reveal && _lanGroup is not null) _lanGroup.IsExpanded = true;
        try
        {
            if (_store is null) throw new IOException("Local storage unavailable");
            if (_pairing is not null) { await _pairing.DisposeAsync(); _pairing = null; }
            if (_settings is null)
            {
                if (File.Exists(Path.Combine(_root, "relay.json"))) throw new IOException("Existing relay settings require repair");
                _managedRelay = await ManagedRelayHost.CreateAsync(_root, _lifetime.Token);
                _settings = _managedRelay.Settings;
                _encryptionKey = Convert.FromBase64String(_settings.EncryptionKey);
                _signingSeed = Convert.FromBase64String(_settings.SigningSeed);
                _relayTask = RunRelayAsync();
                EnsureCloud();
            }
            _pairing = new PairingHost(new PairingPayload(_settings.Endpoint, _settings.DeviceId, _settings.Token,
                _settings.EncryptionKey, _settings.SigningPublicKey), port: _pairingPort, approve: request => Dispatcher.InvokeAsync(() =>
                {
                    Show(); WindowState = WindowState.Normal; Navigate("home"); Activate();
                    return MessageBox.Show(this, $"手机请求配对：{request.Name}\n请核对手机显示的校验码：{request.Verification}\n只有两端一致时才允许。", "允许手机连接", MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes;
                }).Task);
            _pairing.Paired += () => Dispatcher.BeginInvoke(() => _pairingStatus.Text = "手机已完成配对，后续可直接连接");
            _pairingStatus.Text = $"配对码：{_pairing.Code}（5 分钟有效）\n在手机展开局域网连接，核对两端代码后允许。";
        }
        catch { _pairingStatus.Text = "暂时无法开启配对，请检查本地中继文件或已有配置；也可使用原配对配置导入。"; }
        finally { _pairButton.IsEnabled = true; }
    }

    async void Capture(ClipRecord item)
    {
        if (_paused || _store is null || !ClipLimits.Accepts(item.Kind, item.Payload.Length)) return;
        try
        {
            _store.Add(item, queue: true);
            RefreshHistory();
            await FlushOutboxAsync();
        }
        catch { Status.Text = "无法保存剪贴板记录，请检查磁盘空间"; }
    }

    void RefreshHistory()
    {
        _history.Clear();
        foreach (var item in _store!.History) _history.Add(item);
        _clearButton.IsEnabled = true;
        _historyCount.Text = $"{_history.Count} / 100 条 · 本机保存";
        UpdateHistoryEmpty();
    }

    void ClearRecords()
    {
        if (_store is null) { Status.Text = "本地记录尚未加载，暂时无法清空"; return; }
        if (MessageBox.Show(this,
            "清空这台电脑的全部历史和待发送内容？\n此操作无法撤销。配对和连接设置会保留，系统剪贴板不会改变。\n其他设备上的记录不会删除，已经发出的内容无法撤回。",
            "清空记录", MessageBoxButton.YesNo, MessageBoxImage.Warning, MessageBoxResult.No) != MessageBoxResult.Yes) return;
        try
        {
            _store.ClearRecords();
            _monitor?.IgnoreCurrentClipboard();
            RefreshHistory();
            Status.Text = "已清空本机历史和待发送内容；新内容仍会正常记录";
            _copyStatus.Text = "已清空本机记录";
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException)
        {
            RefreshHistory();
            Status.Text = "清空未全部完成，请重试；配对设置已保留";
            _copyStatus.Text = "清空未全部完成，请重试";
        }
    }

    async Task RunRelayAsync()
    {
        int delaySeconds = 2;
        while (!_lifetime.IsCancellationRequested)
        {
            try
            {
                await using var transport = new WebSocketRelayTransport(new Uri(_settings!.Endpoint),
                    _settings.DeviceId, _settings.Token, _settings.SigningPublicKey);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
                timeout.CancelAfter(TimeSpan.FromSeconds(15));
                await transport.ConnectAsync(timeout.Token);
                _transport = transport;
                if (!_paused) Status.Text = "已连接中继";
                await FlushOutboxAsync();
                var connectedAt = DateTime.UtcNow;
                await foreach (var envelope in transport.ReceiveAsync(_lifetime.Token)) ApplyRemote(envelope);
                if (DateTime.UtcNow - connectedAt > TimeSpan.FromSeconds(30)) delaySeconds = 2;
            }
            catch (OperationCanceledException) when (_lifetime.IsCancellationRequested) { break; }
            catch { }
            finally { _transport = null; }
            if (_lifetime.IsCancellationRequested) break;
            if (!_paused) Status.Text = $"中继离线，{delaySeconds} 秒后重连";
            try { await Task.Delay(TimeSpan.FromSeconds(delaySeconds), _lifetime.Token); }
            catch (OperationCanceledException) { break; }
            delaySeconds = Math.Min(30, delaySeconds * 2);
        }
    }

    async Task FlushOutboxAsync()
    {
        if (_paused || (_transport is null && _cloud?.Connected != true) || _store is null) return;
        if (!await _sendGate.WaitAsync(0, _lifetime.Token)) return;
        try
        {
            while (!_paused && _store.Outbox.Count > 0)
            {
                var localAvailable = _transport is { } local && await local.HasPeerAsync(_lifetime.Token);
                var item = localAvailable ? _store.Outbox[0] : _store.Outbox.FirstOrDefault(x => _cloud?.CanSend(x) == true);
                if (item is null) break;
                var payload = _store.ReadPayload(item);
                var envelope = ClipEnvelope.FromPlaintext(_settings!.DeviceId, item.Kind, item.MimeType,
                    payload, _encryptionKey!, _signingSeed!, item.Id);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_lifetime.Token);
                timeout.CancelAfter(TimeSpan.FromSeconds(15));
                if (localAvailable && _transport is { } transport)
                    await transport.SendAsync(envelope, timeout.Token);
                else if (_cloud is null || !await _cloud.Send(item, payload, timeout.Token)) break;
                _store.MarkSent(item.Id);
            }
        }
        catch (OperationCanceledException) when (_lifetime.IsCancellationRequested) { }
        catch { _transport?.Abort(); if (!_paused) Status.Text = "本地已保存，等待中继连接"; }
        finally { _sendGate.Release(); }
    }

    void EnsureCloud()
    {
        if (_cloud is not null || _settings is null) return;
        var restoreCloud = LegalNotice.HasCloudConsent(_root, CloudRelay.DefaultEndpoint);
        if (!restoreCloud && File.Exists(Path.Combine(_root, "cloud-session.bin")))
            restoreCloud = LegalNotice.EnsureCloudConsent(this, _root, CloudRelay.DefaultEndpoint);
        _cloud = new CloudRelay(_root, _settings, restoreSession: restoreCloud, authorizeEndpoint: endpoint => LegalNotice.HasCloudConsent(_root, endpoint));
        if (!restoreCloud) _cloudStatus.Text = "云端尚未启用；局域网功能可正常使用";
        _cloud.Status += text => Dispatcher.BeginInvoke(() => { _cloudStatus.Text = text; _account?.RefreshAccount(); });
        _cloud.Deliver = envelope => Dispatcher.InvokeAsync(() => ApplyRemote(envelope, _cloud.Key)).Task;
        _cloud.Ready += () => Dispatcher.BeginInvoke(async () => await FlushOutboxAsync());
        _cloud.Start(); _account?.RefreshAccount();
    }

    bool ApplyRemote(ClipEnvelope envelope, byte[]? cloudKey = null)
    {
        if (_paused || _store is null || envelope.SourceDeviceId == _settings?.DeviceId) return false;
        if (_receivedIds.Contains(envelope.Id)) return true;
        try
        {
            var plain = ClipCrypto.Open(cloudKey ?? _encryptionKey!, Convert.FromBase64String(envelope.Nonce), Convert.FromBase64String(envelope.Ciphertext));
            if (!ClipLimits.Accepts(envelope.Kind, plain.Length)) return false;
            if (envelope.Kind == "text") Clipboard.SetText(Encoding.UTF8.GetString(plain));
            else
            {
                using var stream = new MemoryStream(plain);
                var image = new PngBitmapDecoder(stream, BitmapCreateOptions.PreservePixelFormat, BitmapCacheOption.OnLoad).Frames[0];
                Clipboard.SetImage(image);
            }
            _monitor?.IgnoreCurrentClipboard();
            _store.Add(new ClipRecord(envelope.Kind, envelope.MimeType, plain,
                DateTimeOffset.FromUnixTimeMilliseconds(envelope.CreatedAt)), queue: false);
            RefreshHistory();
            _receivedIds.Add(envelope.Id); if (_receivedIds.Count > 256) _receivedIds.Remove(_receivedIds.First());
            return true;
        }
        catch { Status.Text = "收到无法读取或保存的同步项"; return false; }
    }

    public void SetPaused(bool paused)
    {
        _paused = paused;
        Status.Text = paused ? "已暂停" : _previewMode ? "本地记录预览" : "正在监听本机剪贴板";
        _pauseButton.Content = paused ? "恢复同步" : "暂停同步";
        if (!paused) _ = FlushOutboxAsync();
    }
}
