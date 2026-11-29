using System.Windows;
using System.Windows.Controls;

namespace ClipMesh.Windows;

public sealed class CloudWindow : Window
{
    readonly AccountPanel _account;
    public CloudWindow(CloudRelay cloud)
    {
        Title = "ClipMesh · 账号与设备"; Width = 640; Height = 660; MinWidth = 460; MinHeight = 480;
        WindowStartupLocation = WindowStartupLocation.CenterOwner; DesktopUi.Configure(this);
        _account = new AccountPanel(this, () => cloud);
        Content = DesktopUi.Scroll(DesktopUi.Card(_account));
        ((FrameworkElement)Content).Margin = new Thickness(24);
        Loaded += async (_, _) => { if (cloud.Session is not null) await _account.RefreshDevices(); };
        Closed += (_, _) => _account.ClearPassword();
    }
}

internal sealed class AccountPanel : StackPanel
{
    readonly Window _owner;
    readonly Func<CloudRelay?> _getCloud;
    readonly bool _compact;
    readonly TextBlock _status = DesktopUi.Text("", 13, muted: true);
    readonly TextBox _username = new(), _invite = new();
    readonly PasswordBox _password = new();
    bool _registering, _busy;
    string? _lastUser;
    public AccountPanel(Window owner, Func<CloudRelay?> cloud, bool compact = false)
    {
        _owner = owner; _getCloud = cloud; _compact = compact; Draw();
        owner.Closed += (_, _) => _password.Clear();
    }
    protected override Size ArrangeOverride(Size arrangeSize)
    {
        var result = base.ArrangeOverride(arrangeSize);
        // The signed-in card must fill the shared row even when the adjacent status wraps.
        if (_compact && Children.Count == 1 && Children[0] is Grid layout)
            layout.Arrange(new Rect(arrangeSize));
        return result;
    }
    public void ClearPassword() => _password.Clear();
    public void RefreshAccount() { if (_lastUser != _getCloud()?.Session?.Username) Draw(); }
    void Label(string text, double size = 14) { Children.Add(DesktopUi.Text(text, size, size >= 16, size < 16)); DesktopUi.Gap(this, 10); }
    void Button(string text, Func<Task> action, Panel? parent = null, bool primary = false)
    {
        var button = DesktopUi.Button(text, primary: primary);
        button.Click += async (_, _) => {
            if (_busy) return;
            _busy = true; button.IsEnabled = false;
            try { await Run(action); } finally { _busy = false; button.IsEnabled = true; }
        };
        (parent ?? this).Children.Add(button);
    }
    async Task Run(Func<Task> action)
    {
        try { await action(); }
        catch (CloudRequestException error) { if (error.StatusCode == 401 && _getCloud()?.Session is null) Draw(); _status.Text = error.Message; }
        catch { _status.Text = "暂时无法完成操作，请检查网络后重试"; }
        finally { _password.Clear(); }
    }
    void Draw()
    {
        if (_status.Parent is Panel oldStatusParent) oldStatusParent.Children.Remove(_status);
        Children.Clear(); var cloud = _getCloud(); _lastUser = cloud?.Session?.Username;
        if (cloud?.Session is null)
        {
            if (!_compact || _registering) Label(_registering ? "创建账号" : "登录 ClipMesh", 22);
            if (!_compact || _registering) Label(_registering ? "使用管理员提供的邀请码" : "登录后，连接你的设备");
            DesktopUi.Gap(this, 6);
            DesktopUi.Field(this, "账号", _username); DesktopUi.Field(this, _registering ? "密码 · 至少 12 位" : "密码", _password);
            if (_registering) DesktopUi.Field(this, "邀请码", _invite);
            Button(_registering ? "创建账号" : "登录", async () => {
                var name = _username.Text.Trim(); var secret = _password.Password;
                if (name.Length < 3 || secret.Length == 0) { _status.Text = "请输入用户名和密码"; return; }
                if (_registering && secret.Length < 12) { _status.Text = "密码至少需要 12 位"; return; }
                if (_registering && string.IsNullOrWhiteSpace(_invite.Text)) { _status.Text = "请输入邀请码"; return; }
                var ready = _getCloud(); if (ready is null) { _status.Text = "请先通过局域网入口连接手机，完成本机身份准备"; return; }
                if (!LegalNotice.EnsureCloudConsent(_owner, ready.DataRoot, CloudRelay.DefaultEndpoint)) { _status.Text = "云端未启用，仍可使用局域网"; return; }
                _password.Clear();
                if (_registering) {
                    await ready.Register(CloudRelay.DefaultEndpoint, name, secret, _invite.Text.Trim());
                    _invite.Clear(); _registering = false; Draw(); _status.Text = "注册成功，请登录";
                } else {
                    await ready.Login(CloudRelay.DefaultEndpoint, name, secret);
                    if (_compact) { Draw(); _status.Text = "已登录"; } else await RefreshDevices();
                }
            }, primary: true);
            Button(_registering ? "已有账号，返回登录" : "使用邀请码注册", () => { _registering = !_registering; _password.Clear(); _status.Text = ""; Draw(); return Task.CompletedTask; });
            Children.Add(DesktopUi.Button("隐私政策", () => LegalNotice.ShowPrivacy(_owner)));
            _status.Margin = new Thickness(0, 12, 0, 0); Children.Add(_status); return;
        }
        if (_compact) {
            var layout = new Grid { MinHeight = 176 };
            layout.RowDefinitions.Add(new RowDefinition()); layout.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
            var identity = DesktopUi.Stack(); identity.Children.Add(DesktopUi.Text(cloud.Session.Username, 22, true)); DesktopUi.Gap(identity, 10);
            identity.Children.Add(DesktopUi.Text("已登录 · 云端账号", 13, muted: true)); identity.Children.Add(_status); layout.Children.Add(identity);
            var manage = DesktopUi.Button("管理账号与设备", () => { new CloudWindow(cloud) { Owner = _owner }.ShowDialog(); RefreshAccount(); });
            manage.Margin = new Thickness(0, 20, 0, 0); Grid.SetRow(manage, 1); layout.Children.Add(manage); Children.Add(layout); return;
        }
        Label(cloud.Session.Username, 22); Label("已登录 · 云端账号");
        if (_compact) Button("管理账号与设备", () => { new CloudWindow(cloud) { Owner = _owner }.ShowDialog(); RefreshAccount(); return Task.CompletedTask; });
        else {
            Button("刷新设备", RefreshDevices);
            Button("退出登录", async () => {
                if (MessageBox.Show(_owner, "退出账号？局域网配对会保留。", "退出登录", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                var revoked = await cloud.Logout(); Draw(); _status.Text = revoked ? "已退出登录" : "已在本机退出；服务器未确认撤销，需等待会话到期或联系开发者";
            });
        }
        Children.Add(_status);
    }
    public async Task RefreshDevices()
    {
        var cloud = _getCloud(); if (cloud?.Session is null) { Draw(); return; }
        await Run(async () => {
            var devices = await cloud.Devices(); Draw();
            var own = devices.FirstOrDefault(d => d.DeviceId == cloud.DeviceId);
            if (own is { Approved: false }) { Label("请在原设备上核对并批准本机"); Label("本机核对码：" + own.Fingerprint, 20); }
            foreach (var device in devices)
            {
                var self = device.DeviceId == cloud.DeviceId;
                var card = DesktopUi.Stack(); card.Margin = new Thickness(0, 20, 0, 0);
                card.Children.Add(DesktopUi.Text(device.Name + (self ? " · 此设备" : ""), 16, true)); DesktopUi.Gap(card, 5);
                card.Children.Add(DesktopUi.Text(!device.Approved ? "等待批准" : device.Online ? "在线" : "离线", 13, muted: true)); Children.Add(card);
                if (self || own?.Approved != true) continue;
                if (!device.Approved) Button("批准此设备", async () => {
                    if (MessageBox.Show(_owner, $"请核对另一台设备显示的代码：\n{device.Fingerprint}\n一致才允许连接。", "确认设备", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                    await cloud.Approve(device); await RefreshDevices();
                }, card);
                else Button("退出此设备", async () => {
                    var password = PasswordPrompt(); if (password is null) return;
                    await cloud.Revoke(device, password); await RefreshDevices(); _status.Text = "该设备已退出云端";
                }, card);
            }
        });
    }
    string? PasswordPrompt()
    {
        var dialog = new Window { Owner = _owner, Title = "验证密码", Width = 400, Height = 290, ResizeMode = ResizeMode.NoResize, WindowStartupLocation = WindowStartupLocation.CenterOwner };
        DesktopUi.Configure(dialog); var panel = DesktopUi.Stack(); panel.Margin = new Thickness(24); dialog.Content = panel;
        var input = new PasswordBox(); DesktopUi.Field(panel, "账号密码", input);
        var confirm = DesktopUi.Button("确认退出", () => { if (input.Password.Length != 0) dialog.DialogResult = true; }, true); confirm.IsDefault = true; panel.Children.Add(confirm);
        var accepted = dialog.ShowDialog() == true; var value = accepted ? input.Password : null; input.Clear(); return value;
    }
}
