using System.Security;
using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;

namespace ClipMesh.Windows;

public partial class MainWindow
{
    CheckBox _startupToggle = null!;
    TextBlock _startupStatus = null!;
    bool _refreshingStartup;

    FrameworkElement BuildStartupSetting()
    {
        var panel = DesktopUi.Stack();
        _startupToggle = new CheckBox {
            Content = "开机自启", FontSize = 14, Foreground = DesktopUi.Ink,
            Margin = new Thickness(0, 16, 0, 0), Padding = new Thickness(4),
            ToolTip = "登录 Windows 后自动启动 ClipMesh，并在系统托盘运行。"
        };
        AutomationProperties.SetAutomationId(_startupToggle, "startup-enabled");
        _startupStatus = DesktopUi.Text("", 13, muted: true);
        AutomationProperties.SetAutomationId(_startupStatus, "startup-status");
        panel.Children.Add(_startupToggle); panel.Children.Add(_startupStatus);
        _startupToggle.Checked += (_, _) => ChangeStartup(true);
        _startupToggle.Unchecked += (_, _) => ChangeStartup(false);
        RefreshStartup();
        return panel;
    }

    void SetStartupStatus(string text)
    {
        _startupStatus.Text = text;
        _startupStatus.Visibility = string.IsNullOrEmpty(text) ? Visibility.Collapsed : Visibility.Visible;
    }

    static bool IsStartupError(Exception error) => error is IOException or UnauthorizedAccessException or SecurityException;

    void RefreshStartup()
    {
        _refreshingStartup = true;
        try
        {
            _startupToggle.IsEnabled = _startup is not null;
            _startupToggle.IsChecked = _startup?.IsEnabled == true;
            SetStartupStatus("");
        }
        catch (Exception error) when (IsStartupError(error))
        {
            _startupToggle.IsChecked = false; _startupToggle.IsEnabled = false;
            SetStartupStatus("无法读取开机启动设置，请检查系统权限后重新打开设置。");
        }
        finally { _refreshingStartup = false; }
    }

    void ChangeStartup(bool enabled)
    {
        if (_refreshingStartup || _startup is null) return;
        try
        {
            _startup.SetEnabled(enabled);
            RefreshStartup();
            if (_startupToggle.IsChecked != enabled)
                SetStartupStatus("开机启动设置未保存，请重新尝试。");
        }
        catch (Exception error) when (IsStartupError(error))
        {
            RefreshStartup();
            SetStartupStatus("开机启动设置未保存，请检查程序路径、系统权限或安全软件后重试。");
        }
    }
}
