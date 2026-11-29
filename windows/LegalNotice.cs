using System.Diagnostics;
using System.Reflection;
using System.Windows;
using System.Windows.Controls;

namespace ClipMesh.Windows;

public static class LegalNotice
{
    public const string PolicyVersion = "2026-11-29-security-v2";
    public const string Repository = "https://github.com/Qianfna/ClipMesh";
    const string ConsentFile = "privacy-consent.txt";
    public static System.Windows.Media.Imaging.BitmapFrame CreateIcon() {
        using var stream = typeof(LegalNotice).Assembly.GetManifestResourceStream("ClipMesh.Icon")
            ?? throw new InvalidOperationException("缺少应用图标");
        var frame = System.Windows.Media.Imaging.BitmapFrame.Create(stream,
            System.Windows.Media.Imaging.BitmapCreateOptions.None, System.Windows.Media.Imaging.BitmapCacheOption.OnLoad);
        frame.Freeze(); return frame;
    }
    public static string PrivacyText => Read("ClipMesh.Privacy");
    public static string LicenseText => Read("ClipMesh.License");
    static string Read(string name) {
        using var stream = typeof(LegalNotice).Assembly.GetManifestResourceStream(name)
            ?? throw new InvalidOperationException("缺少随包法律文档");
        using var reader = new StreamReader(stream); return reader.ReadToEnd();
    }
    public static void ShowPrivacy(Window owner) => ShowDocument(owner, "ClipMesh 隐私政策", PrivacyText);
    public static void ShowLicense(Window owner) => ShowDocument(owner, "ClipMesh 个人非商业使用许可证", LicenseText);
    static void ShowDocument(Window owner, string title, string text) {
        var dialog = new Window { Title = title, Owner = owner, Icon = owner.Icon,
            Width = 700, Height = 640, MinWidth = 440, MinHeight = 400,
            WindowStartupLocation = WindowStartupLocation.CenterOwner };
        DesktopUi.Configure(dialog);
        var layout = new DockPanel { Margin = new Thickness(24) };
        var close = DesktopUi.Button("关闭", () => dialog.Close());
        DockPanel.SetDock(close, Dock.Bottom); layout.Children.Add(close);
        layout.Children.Add(new TextBox { Text = text, IsReadOnly = true, TextWrapping = TextWrapping.Wrap,
            VerticalScrollBarVisibility = ScrollBarVisibility.Auto, Background = DesktopUi.Ground,
            BorderThickness = new Thickness(0), Padding = new Thickness(8), FontSize = 14 });
        dialog.Content = layout; dialog.ShowDialog();
    }
    public static void OpenRepository(Window owner) {
        try { Process.Start(new ProcessStartInfo(Repository) { UseShellExecute = true }); }
        catch { MessageBox.Show(owner, "无法打开浏览器。仓库地址：" + Repository, "项目仓库"); }
    }
    static string CloudConsentPath(string root) => Path.Combine(root, "cloud-privacy-consent.txt");
    static string CloudConsentValue(string endpoint) => PolicyVersion + "|" + endpoint;
    public static bool HasCloudConsent(string root, string endpoint) {
        try { return File.Exists(CloudConsentPath(root)) && File.ReadAllText(CloudConsentPath(root)) == CloudConsentValue(endpoint); }
        catch (IOException) { return false; } catch (UnauthorizedAccessException) { return false; }
    }
    public static bool EnsureCloudConsent(Window owner, string root, string endpoint) {
        if (HasCloudConsent(root, endpoint)) return true;
        var dialog = new Window { Owner = owner, Icon = owner.Icon, Title = "可选云端 · 美国数据处理告知",
            Width = 620, Height = 570, MinWidth = 460, MinHeight = 460, WindowStartupLocation = WindowStartupLocation.CenterOwner };
        DesktopUi.Configure(dialog); var panel = DesktopUi.Stack(); panel.Margin = new Thickness(28);
        panel.Children.Add(DesktopUi.Text("美国云端与数据出境", 23, true)); DesktopUi.Gap(panel, 16);
        panel.Children.Add(DesktopUi.Text("接收方：Qianfna 维护的 ClipMesh 云端服务；托管方：Instabox；处理地点：美国。", 15)); DesktopUi.Gap(panel);
        panel.Children.Add(DesktopUi.Text("为了注册、登录、管理设备及在线转发，账号验证信息、设备与连接信息、来源 IP、消息元数据及同步密文会发送至美国。账号密码由服务器验证，剪贴板正文加密不涵盖账号或元数据。", 14)); DesktopUi.Gap(panel);
        panel.Children.Add(DesktopUi.Text("权利及隐私联系：qianfan_work@outlook.com。可申请查阅、更正、删除及注销；退出登录不等于注销账号。关于页可撤回同意并退出。拒绝云端不影响本机记录及局域网。", 14));
        panel.Children.Add(DesktopUi.Text("服务地址：" + endpoint, 12, muted: true));
        panel.Children.Add(DesktopUi.Button("阅读完整隐私政策", () => ShowPrivacy(dialog)));
        var choice = new CheckBox { Content = "我单独同意上述美国云端处理与数据出境", Margin = new Thickness(0,16,0,4) }; panel.Children.Add(choice);
        bool accepted = false; var agree = DesktopUi.Button("同意并使用云端", () => { accepted = true; dialog.Close(); }); agree.IsEnabled = false;
        choice.Checked += (_,_) => agree.IsEnabled = true; choice.Unchecked += (_,_) => agree.IsEnabled = false;
        panel.Children.Add(agree); panel.Children.Add(DesktopUi.Button("暂不使用云端", () => dialog.Close()));
        dialog.Content = DesktopUi.Scroll(panel); dialog.ShowDialog(); if (!accepted) return false;
        try { Directory.CreateDirectory(root); File.WriteAllText(CloudConsentPath(root), CloudConsentValue(endpoint)); return true; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { MessageBox.Show(owner, "无法保存云端选择，未启用云端。", "ClipMesh"); return false; }
    }
    public static bool EnsureConsent(string root) {
        var path = Path.Combine(root, ConsentFile);
        try { if (File.Exists(path) && File.ReadAllText(path) == PolicyVersion) return true; }
        catch (IOException) { } catch (UnauthorizedAccessException) { }
        bool accepted = false;
        var dialog = new Window { Title = "启用 ClipMesh 前", Width = 620, Height = 540,
            MinWidth = 460, MinHeight = 460, WindowStartupLocation = WindowStartupLocation.CenterScreen,
            Icon = CreateIcon() };
        DesktopUi.Configure(dialog);
        var content = DesktopUi.Stack(); content.Margin = new Thickness(28);
        content.Children.Add(DesktopUi.Text("剪贴板与隐私", 24, true)); DesktopUi.Gap(content, 16);
        content.Children.Add(DesktopUi.Text("启用后，ClipMesh 会记录可读取的文本与图片，保存在本机，并按你的连接和账号设置同步至已配对或已批准的设备。现有连接配置会继续生效。", 15)); DesktopUi.Gap(content);
        content.Children.Add(DesktopUi.Text("本机历史、队列和身份密钥采用本机加密保护，历史最多最近 100 条 / 32 MiB。剪贴板可能包含密码、验证码等敏感信息；Windows 端不能保证自动识别，请在复制前暂停同步。", 14)); DesktopUi.Gap(content);
        content.Children.Add(DesktopUi.Text("局域网功能无需云端账号。可选云端服务处理账号与连接信息；本机加密不能抵御已控制当前系统账户或应用进程的恶意程序。你可在关于页阅读完整政策，或撤回同意并退出。", 14));
        content.Children.Add(DesktopUi.Button("阅读完整隐私政策", () => ShowPrivacy(dialog)));
        var decision = new CheckBox { Content = "我已阅读隐私政策，同意上述必要的数据处理", Margin = new Thickness(0,16,0,4) };
        content.Children.Add(decision);
        var agree = DesktopUi.Button("同意并启用", () => { accepted = true; dialog.Close(); }); agree.IsEnabled = false;
        decision.Checked += (_,_) => agree.IsEnabled = true; decision.Unchecked += (_,_) => agree.IsEnabled = false;
        content.Children.Add(agree); content.Children.Add(DesktopUi.Button("不同意并退出", () => dialog.Close()));
        dialog.Content = DesktopUi.Scroll(content); dialog.ShowDialog();
        if (!accepted) return false;
        try { Directory.CreateDirectory(root); File.WriteAllText(path, PolicyVersion); return true; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) {
            MessageBox.Show("无法保存隐私选择，应用未启用。请检查数据目录权限。", "ClipMesh"); return false;
        }
    }
    public static bool WithdrawConsent(Window owner, string root) {
        if (MessageBox.Show(owner, "撤回后立即退出并停止本机监听及连接。下次启用前需重新同意。\n已有本机记录、系统剪贴板和其他设备副本不会自动删除；可先在历史页清空本机记录。",
            "撤回同意", MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return false;
        try { File.Delete(CloudConsentPath(root)); File.Delete(Path.Combine(root, ConsentFile)); return true; }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) {
            MessageBox.Show(owner, "无法删除本机同意记录，请检查数据目录权限。", "撤回未完成"); return false;
        }
    }
}
