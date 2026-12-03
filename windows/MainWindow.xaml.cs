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
    PeerTrust? _peerTrust;
    SecureSessions? _secureLan, _secureCloud;
    readonly SemaphoreSlim _lanWireGate=new(1,1),_cloudWireGate=new(1,1);
    readonly HashSet<string> _askedPeers=new();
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
    readonly IStartupRegistration? _startup;

    public MainWindow(string? dataRoot = null, bool startInTray = false, int pairingPort = PairingHost.DefaultPort, bool previewMode = false, Action<ClipRecord>? clipboardWriter = null, IStartupRegistration? startupRegistration = null)
    {
        _pairingPort = pairingPort; _previewMode = previewMode; _clipboardWriter = clipboardWriter;
        _root = dataRoot ?? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "ClipMesh");
        _startup = startupRegistration ?? (!previewMode && dataRoot is null
            ? new WindowsStartupRegistration(Path.Combine(AppContext.BaseDirectory, "ClipMesh.Windows.exe")) : null);
        InitializeComponent(); History.ItemsSource = _history;
        if (startInTray) { ShowActivated = false; ShowInTaskbar = false; WindowState = WindowState.Minimized; }
        CollectionViewSource.GetDefaultView(_history).Filter = value => value is StoredClip item && (_historyFilter == "all" || item.Kind == _historyFilter);
        _retryDelivery.Tick += async (_, _) => {
            if(_transport is not null)_secureLan?.Announce();
            if(_cloud?.Connected==true)_secureCloud?.Announce();
            await FlushOutboxAsync();
        }; if (!_previewMode) _retryDelivery.Start();
        SourceInitialized += (_, _) =>
        {
            if (_previewMode) return;
            _monitor = new ClipboardMonitor(new WindowInteropHelper(this).Handle, Capture,
                () => !_paused && _store is not null);
            _monitor.Start(); SetupTray();
        };
        Loaded += async (_, _) => { if (startInTray) Hide(); await InitializeAsync(); };
        StateChanged += (_, _) => { if (WindowState == WindowState.Minimized) Hide(); };
        Closing += (_, e) => { if (!_exit) { e.Cancel = true; Hide(); } };
        Closed += (_, _) =>
        {
            _lifetime.Cancel(); _transport?.Abort(); _monitor?.Dispose(); _managedRelay?.Dispose();
            _retryDelivery.Stop(); _secureLan?.Dispose(); _secureCloud?.Dispose(); _cloud?.Dispose();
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
        catch (Exception ex) when (ex is IOException or UnauthorizedAccessException or JsonException or System.Security.Cryptography.CryptographicException)
        {
            _store = null; Status.Text = "本地记录无法读取，原文件已保留；请检查数据目录"; return;
        }
        if (_previewMode) { Status.Text = "本地记录预览"; return; }
        _pairButton.IsEnabled = true;
        var file = Path.Combine(_root, "relay.json");
        try
        {
            using var storage = new SecureStorage(_root);
            if(!storage.Exists(file)){Status.Text="首次使用，正在准备手机连接";await BeginPairingAsync(reveal:false);return;}
            var stale=Path.Combine(_root,"relay.json.tmp");if(File.Exists(stale)){var bytes=storage.Read(stale);System.Security.Cryptography.CryptographicOperations.ZeroMemory(bytes);}
            _settings = storage.ReadJson<RelaySettings>(file) ?? throw new JsonException();
            _encryptionKey = Convert.FromBase64String(_settings.EncryptionKey);
            _signingSeed = Convert.FromBase64String(_settings.SigningSeed);
            if (_encryptionKey.Length != 32 || _signingSeed.Length != 32 ||
                !Uri.TryCreate(_settings.Endpoint, UriKind.Absolute, out var uri) || uri.Scheme is not ("ws" or "wss"))
                throw new FormatException();
            var actualPublic=new Org.BouncyCastle.Crypto.Parameters.Ed25519PrivateKeyParameters(_signingSeed,0).GeneratePublicKey().GetEncoded();
            if(!System.Security.Cryptography.CryptographicOperations.FixedTimeEquals(actualPublic,Convert.FromBase64String(_settings.SigningPublicKey)))throw new FormatException("设备身份配置不一致");
            if (File.Exists(Path.Combine(_root, ManagedRelayHost.Marker)))
                _managedRelay = await ManagedRelayHost.ResumeAsync(_root, _settings, _lifetime.Token);
            InitializeSecureSessions();
            _relayTask = RunRelayAsync();
            EnsureCloud();
        }
        catch { _settings = null; Status.Text = "中继配置无效或无法启动，正在记录本机剪贴板"; }
    }

    void ShowMainWindow()
    {
        ShowInTaskbar = true; ShowActivated = true; WindowState = WindowState.Normal; Show(); Activate();
    }
    void ShowHistory() { ShowMainWindow(); Navigate("history"); }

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
        _tray.DoubleClick += (_, _) => { ShowMainWindow(); Navigate("home"); };
    }

    async Task BeginPairingAsync(bool reveal = true)
    {
        if (_previewMode) return;
        _pairButton.IsEnabled = false;
        if (reveal) { ShowMainWindow(); Navigate("home"); }
        if (reveal && _lanGroup is not null) _lanGroup.IsExpanded = true;
        try
        {
            if (_store is null) throw new IOException("Local storage unavailable");
            if (_pairing is not null) { await _pairing.DisposeAsync(); _pairing = null; }
            if (_settings is null)
            {
                using var existing=new SecureStorage(_root);
                if (existing.Exists(Path.Combine(_root, "relay.json"))) throw new IOException("Existing relay settings require repair");
                _managedRelay = await ManagedRelayHost.CreateAsync(_root, _lifetime.Token);
                _settings = _managedRelay.Settings;
                _encryptionKey = Convert.FromBase64String(_settings.EncryptionKey);
                _signingSeed = Convert.FromBase64String(_settings.SigningSeed);
                InitializeSecureSessions();
                _relayTask = RunRelayAsync();
                EnsureCloud();
            }
            _pairing = new PairingHost(new PairingPayload(_settings.Endpoint, _settings.DeviceId, _settings.Token,
                _settings.EncryptionKey, _settings.SigningPublicKey), port: _pairingPort, approve: request => Dispatcher.InvokeAsync(() =>
                {
                    ShowMainWindow(); Navigate("home");
                    return MessageBox.Show(this, $"手机请求配对：{request.Name}\n请核对手机显示的校验码：{request.Verification}\n只有两端一致时才允许。", "允许手机连接", MessageBoxButton.YesNo, MessageBoxImage.Question) == MessageBoxResult.Yes;
                }).Task);
            _pairing.Paired += () => Dispatcher.BeginInvoke(() => _pairingStatus.Text = "配对资料已交付给手机。请查看两端同步状态；如提示身份批准，在设备安全中核对后允许。以后无需重复配对。手机换网后先查找电脑；配对失败不会清除原配置。");
            _pairingStatus.Text = $"配对码：{_pairing.Code}（5 分钟有效，失效后重新点“连接手机”）\n手机与电脑接入同一局域网，展开手机的“局域网连接”自动查找。自动请求出现后核对两端校验码并批准，无需填 IP 或密钥。未发现时检查访客网络隔离和本应用防火墙权限。普通手机可用系统分享或回到首页发送；增强授权可跳过。";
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
                _transport = transport; _secureLan?.Reset(); _secureLan?.Announce();
                if (!_paused) Status.Text = "中继已连接，等待建立独立安全会话";
                await FlushOutboxAsync();
                var connectedAt = DateTime.UtcNow;
                await foreach (var envelope in transport.ReceiveAsync(_lifetime.Token)) { if(!_paused)_secureLan?.Receive(envelope); }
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
            var localAvailable = _transport is { } local && await local.HasPeerAsync(_lifetime.Token);
            var item = localAvailable ? _store.Outbox.FirstOrDefault() : _store.Outbox.FirstOrDefault(x=>_cloud?.CanSend(x)==true);
            if(item is null)return;
            var payload=_store.ReadPayload(item);
            try {
                var channel=localAvailable?_secureLan:_secureCloud;
                if(channel?.Queue(item,payload)!=true && !_paused)Status.Text="等待对端升级至 0.6.0 并建立安全会话";
            } finally {System.Security.Cryptography.CryptographicOperations.ZeroMemory(payload);}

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
        _secureCloud = CreateSecureSession("cloud",_cloud.Key,(id,key)=>_cloud.IsApprovedPeer(id,key));
        _cloud.Deliver = envelope => Dispatcher.InvokeAsync(() => !_paused && _secureCloud.Receive(envelope)).Task;
        _cloud.Ready += () => Dispatcher.BeginInvoke(() => { _secureCloud.Reset(); _secureCloud.Announce(); });
        _cloud.Start(); _account?.RefreshAccount();
    }

    void InitializeSecureSessions()
    {
        if(_settings is null||_encryptionKey is null||_signingSeed is null)return;
        _peerTrust??=new PeerTrust(_root);
        _peerTrust.ApproveUnknown=(id,fingerprint)=> {
            if(_askedPeers.Count>=8||!_askedPeers.Add(id))return false;
            return MessageBox.Show(this,$"发现升级后的设备：{id}\n\n请打开对端 ClipMesh 的“设备安全”，核对它的身份校验码：\n{fingerprint}\n\n只有一致且属于你的设备时才允许。拒绝后可在设备安全中重新核对。", "固定设备身份",MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes;
        };
        _secureLan?.Dispose();_secureLan=CreateSecureSession("lan",_encryptionKey);
    }
    SecureSessions CreateSecureSession(string route,byte[] key,Func<string,string,bool>? authorize=null)
    {
        var session=new SecureSessions(_root,_settings!.DeviceId,key,_signingSeed!,route,_peerTrust!,AcceptSecureClip,authorize);
        session.WireAvailable+=()=>{_ = FlushSecureWire(route);};
        session.Ready+=()=>{if(!_paused){if(route=="cloud")_cloudStatus.Text="云端独立安全会话已建立";else Status.Text="独立安全会话已建立";}_ = FlushOutboxAsync();};
        session.Status+=text=>Status.Text=text;
        session.Delivered+=id=>{
            if(_store is not null&&Guid.TryParse(id,out var guid)){_store.MarkSent(guid);RefreshHistory();_ = FlushOutboxAsync();}
        };
        return session;
    }
    async Task FlushSecureWire(string route)
    {
        var gate=route=="lan"?_lanWireGate:_cloudWireGate;
        if(!await gate.WaitAsync(0))return;
        try{
            var channel=route=="lan"?_secureLan:_secureCloud;
            while(!_paused&&!_lifetime.IsCancellationRequested&&channel?.TryDequeue(out var envelope)==true){
                if(route=="lan") {if(_transport is null)break;await _transport.SendAsync(envelope!,_lifetime.Token);}
                else {if(_cloud is null||!await _cloud.SendWire(envelope!,_lifetime.Token))break;}
            }
        }catch(OperationCanceledException){}catch{if(route=="lan")_transport?.Abort();Status.Text="安全连接已中断，待发送内容保留";}
        finally{gate.Release();}
    }
    bool AcceptSecureClip(SecureClip item)
    {
        if(_paused||_store is null)return false;
        if(Guid.TryParse(item.Id,out var id)&&_receivedIds.Contains(id))return true;
        try{
            if(!ClipLimits.Accepts(item.Kind,item.Payload.Length))return false;
            if(_clipboardWriter is not null)_clipboardWriter(new(item.Kind,item.MimeType,item.Payload,DateTimeOffset.FromUnixTimeMilliseconds(item.CreatedAt)));
            else if(!_previewMode){
                if(item.Kind=="text")Clipboard.SetText(Encoding.UTF8.GetString(item.Payload));
                else{using var stream=new MemoryStream(item.Payload);var image=new BitmapImage();image.BeginInit();image.CacheOption=BitmapCacheOption.OnLoad;image.StreamSource=stream;image.EndInit();image.Freeze();Clipboard.SetImage(image);}
                _monitor?.IgnoreCurrentClipboard();
            }
            _store.Add(new ClipRecord(item.Kind,item.MimeType,item.Payload,DateTimeOffset.FromUnixTimeMilliseconds(item.CreatedAt)),false);
            if(id!=Guid.Empty)_receivedIds.Add(id);while(_receivedIds.Count>1024)_receivedIds.Remove(_receivedIds.First());RefreshHistory();return true;
        }catch{Status.Text="已校验的同步内容无法保存或写入剪贴板，发送端仍保留待发送项";return false;}
    }
    void OpenDeviceSecurity()
    {
        if(_settings is null||_peerTrust is null){MessageBox.Show(this,"请先完成局域网配对。","设备安全");return;}
        var dialog=new Window{Owner=this,Title="ClipMesh · 设备安全",Width=560,Height=600,WindowStartupLocation=WindowStartupLocation.CenterOwner};DesktopUi.Configure(dialog);
        var panel=DesktopUi.Stack();panel.Margin=new Thickness(24);
        panel.Children.Add(DesktopUi.Text("本机身份校验码",20,true));DesktopUi.Gap(panel);
        panel.Children.Add(DesktopUi.Text(PeerTrust.Fingerprint(_settings.SigningPublicKey),22,true));
        panel.Children.Add(DesktopUi.Text("首次信任设备时，在另一台设备逐字核对此码。",13,muted:true));
        foreach(var (id,pin) in _peerTrust.Pins){
            DesktopUi.Gap(panel,20);panel.Children.Add(DesktopUi.Text(id,13,true));panel.Children.Add(DesktopUi.Text(PeerTrust.Fingerprint(pin.PublicKey)+(pin.Blocked?" · 已禁止":" · 已固定身份"),13));
            if(!pin.Blocked)panel.Children.Add(DesktopUi.Button("禁止此设备并清除安全会话",()=>{_peerTrust.Block(id);_secureLan?.Reset();_secureCloud?.Reset();dialog.Close();}));
        }
        panel.Children.Add(DesktopUi.Button("重新核对未允许的新设备",()=>{_askedPeers.Clear();_secureLan?.Reset();_secureLan?.Announce();dialog.Close();}));
        panel.Children.Add(DesktopUi.Button("关闭",()=>dialog.Close()));dialog.Content=DesktopUi.Scroll(panel);dialog.ShowDialog();
    }

    public void SetPaused(bool paused)
    {
        _paused = paused;
        Status.Text = paused ? "已暂停" : _previewMode ? "本地记录预览" : "正在监听本机剪贴板";
        _pauseButton.Content = paused ? "恢复同步" : "暂停同步";
        if(paused){_secureLan?.Reset();_secureCloud?.Reset();}
        else{_secureLan?.Announce();_secureCloud?.Announce();_ = FlushOutboxAsync();}
    }
}
