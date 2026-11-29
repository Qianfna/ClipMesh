using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Controls.Primitives;
using System.Windows.Data;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace ClipMesh.Windows;

public partial class MainWindow
{
    readonly Grid _pages = new();
    readonly Dictionary<string, FrameworkElement> _pageViews = new();
    readonly Dictionary<string, Button> _navigation = new();
    readonly TextBlock _historyCount = DesktopUi.Text("0 / 100 条", 13, muted: true);
    readonly TextBlock _copyStatus = DesktopUi.Text("", 13, muted: true);
    readonly Button _pauseButton = DesktopUi.Button("暂停同步");
    readonly Button _clearButton = DesktopUi.Button("清空记录");
    readonly Button _pairButton = DesktopUi.Button("连接手机");
    Expander? _lanGroup;
    AccountPanel? _account;
    string _currentPage = "home", _historyFilter = "all";

    void InitializeComponent()
    {
        Title = "ClipMesh"; Width = 980; Height = 800; MinWidth = 720; MinHeight = 620;
        WindowStartupLocation = WindowStartupLocation.CenterScreen; DesktopUi.Configure(this);
        Icon = LegalNotice.CreateIcon();
        var shell = new Grid { Background = DesktopUi.Ground }; shell.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        shell.RowDefinitions.Add(new RowDefinition()); shell.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var top = new DockPanel { Margin = new Thickness(32, 24, 32, 20) };
        var brand = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center };
        var mark = new Grid { Width = 30, Height = 30, Margin = new Thickness(0, 0, 12, 0) };
        mark.Children.Add(new Border { Width = 18, Height = 21, BorderBrush = DesktopUi.Ink, BorderThickness = new Thickness(2.5), CornerRadius = new CornerRadius(5), HorizontalAlignment = HorizontalAlignment.Left, VerticalAlignment = VerticalAlignment.Top });
        mark.Children.Add(new Border { Width = 18, Height = 21, BorderBrush = DesktopUi.Ink, BorderThickness = new Thickness(2.5), CornerRadius = new CornerRadius(5), HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Bottom });
        brand.Children.Add(mark); brand.Children.Add(DesktopUi.Text("ClipMesh", 21, true)); top.Children.Add(brand);
        shell.Children.Add(top); Grid.SetRow(_pages, 1); _pages.Margin = new Thickness(32, 0, 24, 16); shell.Children.Add(_pages);
        AddPage("home", BuildHome()); AddPage("history", BuildHistory()); AddPage("settings", BuildSettings());
        var nav = new UniformGrid { Columns = 3, MaxWidth = 600, HorizontalAlignment = HorizontalAlignment.Center, Margin = new Thickness(24, 10, 24, 10) };
        foreach (var (key, title) in new[] { ("home", "首页"), ("history", "历史"), ("settings", "设置") }) {
            var button = DesktopUi.Button(title, () => Navigate(key)); button.Margin = new Thickness(8, 0, 8, 0); button.MinWidth = 130;
            AutomationProperties.SetAutomationId(button, "nav-" + key); _navigation[key] = button; nav.Children.Add(button);
        }
        var bottom = new Border { Background = Brushes.White, Child = nav }; Grid.SetRow(bottom, 2); shell.Children.Add(bottom);
        Content = shell; Navigate("home");
    }
    void AddPage(string key, FrameworkElement view) { view.Visibility = Visibility.Collapsed; _pageViews[key] = view; _pages.Children.Add(view); }
    void Navigate(string key)
    {
        _currentPage = key;
        foreach (var (name, view) in _pageViews) view.Visibility = name == key ? Visibility.Visible : Visibility.Collapsed;
        foreach (var (name, button) in _navigation) {
            button.Background = name == key ? DesktopUi.Active : Brushes.White;
            button.Foreground = name == key ? DesktopUi.Ink : DesktopUi.Muted;
            button.FontWeight = name == key ? FontWeights.SemiBold : FontWeights.Normal;
            AutomationProperties.SetItemStatus(button, name == key ? "当前页面" : "");
        }
        if (key == "home") _account?.RefreshAccount();
        DesktopUi.Fade(_pageViews[key]);
    }
    static void Heading(Panel parent, string title, string subtitle)
    {
        parent.Children.Add(DesktopUi.Text(title, 27, true)); DesktopUi.Gap(parent, 8);
        parent.Children.Add(DesktopUi.Text(subtitle, 14, muted: true)); DesktopUi.Gap(parent, 24);
    }
    FrameworkElement BuildHome()
    {
        var cards = new Grid();
        cards.ColumnDefinitions.Add(new ColumnDefinition()); cards.ColumnDefinitions.Add(new ColumnDefinition());
        cards.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        cards.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        void Place(UIElement body, string id, int row, int column, double minimum) {
            var card = DesktopUi.Card(body); card.MinHeight = minimum;
            card.Margin = new Thickness(column == 0 ? 0 : 10, row == 0 ? 0 : 10, column == 0 ? 10 : 0, row == 0 ? 10 : 0);
            AutomationProperties.SetAutomationId(card, id); Grid.SetRow(card, row); Grid.SetColumn(card, column); cards.Children.Add(card);
        }
        _account = new AccountPanel(this, () => _cloud, compact: true);
        Place(_account, "home-account-card", 0, 0, 224);
        var sync = new Grid(); sync.RowDefinitions.Add(new RowDefinition()); sync.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var connection = DesktopUi.Stack(); connection.Children.Add(DesktopUi.Text("同步状态", 17, true)); DesktopUi.Gap(connection, 18);
        Status.Text = "正在加载本地记录"; Status.Foreground = DesktopUi.Ink; Status.FontSize = 15; Status.TextWrapping = TextWrapping.Wrap; connection.Children.Add(Status);
        _cloudStatus.Foreground = DesktopUi.Muted; _cloudStatus.FontSize = 13; _cloudStatus.Margin = new Thickness(0, 12, 0, 0); connection.Children.Add(_cloudStatus);
        sync.Children.Add(connection); _pauseButton.Click += (_, _) => SetPaused(!_paused);
        _pauseButton.Margin = new Thickness(0, 20, 0, 0); Grid.SetRow(_pauseButton, 1); sync.Children.Add(_pauseButton);
        Place(sync, "home-sync-card", 0, 1, 224);
        var lan = new Grid(); lan.RowDefinitions.Add(new RowDefinition()); lan.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var details = DesktopUi.Stack(); _pairingStatus.Foreground = DesktopUi.Muted; _pairingStatus.FontSize = 13; details.Children.Add(_pairingStatus);
        _lanGroup = DesktopUi.Group("局域网连接", "同一 Wi-Fi · 无需登录", details); lan.Children.Add(_lanGroup);
        _pairButton.IsEnabled = false; DesktopUi.Style(_pairButton); _pairButton.Margin = new Thickness(0, 18, 0, 0);
        _pairButton.Click += async (_, _) => { if (!_previewMode) await BeginPairingAsync(); };
        AutomationProperties.SetAutomationId(_pairButton, "pair-phone"); Grid.SetRow(_pairButton, 1); lan.Children.Add(_pairButton);
        Place(lan, "home-lan-card", 1, 0, 174);
        var local = new Grid(); local.RowDefinitions.Add(new RowDefinition()); local.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var summary = DesktopUi.Stack(); summary.Children.Add(DesktopUi.Text("本机历史", 17, true)); DesktopUi.Gap(summary, 14);
        _historyCount.FontSize = 15; summary.Children.Add(_historyCount); local.Children.Add(summary);
        var actions = new Grid(); actions.ColumnDefinitions.Add(new ColumnDefinition()); actions.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(12) }); actions.ColumnDefinitions.Add(new ColumnDefinition());
        var history = DesktopUi.Button("查看历史", () => Navigate("history"), primary: true); history.Margin = new Thickness(0, 18, 0, 0); actions.Children.Add(history);
        var settings = DesktopUi.Button("打开设置", () => Navigate("settings")); settings.Margin = history.Margin; Grid.SetColumn(settings, 2); actions.Children.Add(settings);
        Grid.SetRow(actions, 1); local.Children.Add(actions); Place(local, "home-history-card", 1, 1, 174);
        return DesktopUi.Scroll(cards);
    }
    FrameworkElement BuildHistory()
    {
        var page = new Grid(); page.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        page.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto }); page.RowDefinitions.Add(new RowDefinition());
        page.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        var header = DesktopUi.Stack(); Heading(header, "历史记录", "本机保存的文本与图片");
        var toolbar = new DockPanel { Margin = new Thickness(0, 0, 0, 16) };
        DesktopUi.Style(_clearButton); _clearButton.IsEnabled = false; _clearButton.Margin = new Thickness(0);
        _clearButton.Click += (_, _) => ClearRecords(); DockPanel.SetDock(_clearButton, Dock.Right); toolbar.Children.Add(_clearButton);
        var filters = new StackPanel { Orientation = Orientation.Horizontal };
        foreach (var (key, title) in new[] { ("all", "全部"), ("text", "文本"), ("image", "图片") }) {
            var filter = DesktopUi.Button(title); filter.Tag = key; filter.MinWidth = 80; filter.Margin = new Thickness(0, 0, 8, 0);
            filter.Click += (_, _) => {
                _historyFilter = key;
                foreach (Button item in filters.Children) { item.Background = Equals(item.Tag, key) ? DesktopUi.Ink : Brushes.White; item.Foreground = Equals(item.Tag, key) ? Brushes.White : DesktopUi.Muted; }
                CollectionViewSource.GetDefaultView(_history).Refresh(); UpdateHistoryEmpty();
            };
            filter.Background = key == "all" ? DesktopUi.Ink : Brushes.White; filter.Foreground = key == "all" ? Brushes.White : DesktopUi.Muted;
            filters.Children.Add(filter);
        }
        toolbar.Children.Add(filters); page.Children.Add(header); Grid.SetRow(toolbar, 1); page.Children.Add(toolbar);
        var listFrame = new Grid(); History.Background = Brushes.Transparent; History.BorderThickness = new Thickness(0);
        History.HorizontalContentAlignment = HorizontalAlignment.Stretch;
        VirtualizingPanel.SetIsVirtualizing(History, true); VirtualizingPanel.SetVirtualizationMode(History, VirtualizationMode.Recycling);
        ScrollViewer.SetCanContentScroll(History, true); ScrollViewer.SetHorizontalScrollBarVisibility(History, ScrollBarVisibility.Disabled);
        History.ItemContainerStyle = new Style(typeof(ListViewItem));
        History.ItemContainerStyle.Setters.Add(new Setter(Control.HorizontalContentAlignmentProperty, HorizontalAlignment.Stretch));
        History.ItemContainerStyle.Setters.Add(new Setter(Control.PaddingProperty, new Thickness(0)));
        History.ItemContainerStyle.Setters.Add(new Setter(Control.MarginProperty, new Thickness(0, 0, 0, 12)));
        History.ItemContainerStyle.Setters.Add(new Setter(Control.TemplateProperty, new System.Windows.Controls.ControlTemplate(typeof(ListViewItem)) { VisualTree = ContainerFactory() }));
        History.ItemTemplate = HistoryTemplate(); listFrame.Children.Add(History);
        var empty = DesktopUi.Stack(); empty.Name = "HistoryEmpty"; empty.HorizontalAlignment = HorizontalAlignment.Center; empty.VerticalAlignment = VerticalAlignment.Center;
        empty.Children.Add(DesktopUi.Text("还没有历史记录", 20, true)); DesktopUi.Gap(empty);
        empty.Children.Add(DesktopUi.Text("复制后的文本与图片会出现在这里", 14, muted: true));
        _historyEmpty = empty; listFrame.Children.Add(empty); Grid.SetRow(listFrame, 2); page.Children.Add(listFrame);
        var footer = DesktopUi.Stack();
        var retention = DesktopUi.Text("历史最多保留最近 100 条，载荷容量上限 32 MiB。", 13, muted: true);
        AutomationProperties.SetAutomationId(retention, "history-retention");
        footer.Children.Add(retention); _copyStatus.Margin = new Thickness(0, 8, 0, 0); footer.Children.Add(_copyStatus);
        Grid.SetRow(footer, 3); page.Children.Add(footer);
        return page;
    }
    FrameworkElement? _historyEmpty;
    static FrameworkElementFactory ContainerFactory() => new(typeof(ContentPresenter));
    DataTemplate HistoryTemplate()
    {
        var card = new FrameworkElementFactory(typeof(Border)); card.SetValue(Border.BackgroundProperty, Brushes.White); card.SetValue(Border.CornerRadiusProperty, new CornerRadius(20)); card.SetValue(Border.PaddingProperty, new Thickness(22));
        var row = new FrameworkElementFactory(typeof(DockPanel)); card.AppendChild(row);
        var copy = new FrameworkElementFactory(typeof(Button)); copy.SetValue(ContentControl.ContentProperty, "复制"); copy.SetValue(FrameworkElement.WidthProperty, 84d); copy.SetValue(FrameworkElement.MarginProperty, new Thickness(20, 0, 0, 0));
        copy.SetValue(FrameworkElement.VerticalAlignmentProperty, VerticalAlignment.Center); copy.SetValue(DockPanel.DockProperty, Dock.Right);
        var copyStyle = new Style(typeof(Button)); var sample = DesktopUi.Button("复制");
        foreach (var property in new DependencyProperty[] { Control.TemplateProperty, Control.BackgroundProperty, Control.ForegroundProperty, Control.PaddingProperty, Control.MinHeightProperty, Control.BorderThicknessProperty }) copyStyle.Setters.Add(new Setter(property, sample.GetValue(property)));
        copy.SetValue(FrameworkElement.StyleProperty, copyStyle); copy.AddHandler(Button.ClickEvent, new RoutedEventHandler((sender, _) => { var button = (Button)sender; if (button.DataContext is StoredClip item) CopyHistory(item, button); }));
        row.AppendChild(copy);
        var thumbnail = new FrameworkElementFactory(typeof(HistoryImagePreview));
        thumbnail.SetValue(HistoryImagePreview.DataDirectoryProperty, _root);
        thumbnail.SetValue(DockPanel.DockProperty, Dock.Left); row.AppendChild(thumbnail);
        var texts = new FrameworkElementFactory(typeof(StackPanel)); texts.SetValue(FrameworkElement.VerticalAlignmentProperty, VerticalAlignment.Center); row.AppendChild(texts);
        var meta = new FrameworkElementFactory(typeof(TextBlock)); meta.SetValue(TextBlock.ForegroundProperty, DesktopUi.Muted); meta.SetValue(TextBlock.FontSizeProperty, 12d);
        var binding = new MultiBinding { Converter = new HistoryMetaConverter() }; binding.Bindings.Add(new Binding("CreatedAt")); binding.Bindings.Add(new Binding("Kind")); meta.SetBinding(TextBlock.TextProperty, binding); texts.AppendChild(meta);
        var preview = new FrameworkElementFactory(typeof(TextBlock)); preview.SetBinding(TextBlock.TextProperty, new Binding("Preview")); preview.SetValue(TextBlock.ForegroundProperty, DesktopUi.Ink); preview.SetValue(TextBlock.FontSizeProperty, 15d);
        preview.SetValue(TextBlock.MarginProperty, new Thickness(0, 12, 0, 0)); preview.SetValue(TextBlock.TextWrappingProperty, TextWrapping.Wrap); preview.SetValue(TextBlock.MaxHeightProperty, 68d); preview.SetValue(TextBlock.TextTrimmingProperty, TextTrimming.CharacterEllipsis); texts.AppendChild(preview);
        return new DataTemplate(typeof(StoredClip)) { VisualTree = card };
    }
    void UpdateHistoryEmpty() { if (_historyEmpty is not null) _historyEmpty.Visibility = CollectionViewSource.GetDefaultView(_history).IsEmpty ? Visibility.Visible : Visibility.Collapsed; }
    FrameworkElement BuildSettings()
    {
        var content = DesktopUi.Stack(); Heading(content, "设置", "管理账号、连接与同步行为");
        var account = DesktopUi.Stack(); account.Children.Add(DesktopUi.Button("管理账号与设备", OpenCloudWindow));
        content.Children.Add(DesktopUi.Card(DesktopUi.Group("账号与设备", "登录状态与设备管理", account)));
        var sync = DesktopUi.Stack(); sync.Children.Add(DesktopUi.Text("暂停后停止捕获和发送，已有历史仍可查看。", 13, muted: true));
        sync.Children.Add(DesktopUi.Button("暂停 / 恢复同步", () => SetPaused(!_paused)));
        content.Children.Add(DesktopUi.Card(DesktopUi.Group("同步与后台", "剪贴板监听 · 系统托盘", sync)));
        var devices = DesktopUi.Stack(); devices.Children.Add(DesktopUi.Button("连接手机", async () => { Navigate("home"); if (_lanGroup is not null) _lanGroup.IsExpanded = true; if (!_previewMode) await BeginPairingAsync(); }));
        devices.Children.Add(DesktopUi.Button("手机后台授权", AuthorizePhone));
        devices.Children.Add(DesktopUi.Button("设备安全与身份校验", OpenDeviceSecurity));
        devices.Children.Add(DesktopUi.Button("授权帮助", () => MessageBox.Show(this, "手机端可通过 Shizuku 保留授权，或使用电脑授权工具。电脑临时授权在手机重启、桥接退出后需重新启用。", "手机后台授权", MessageBoxButton.OK, MessageBoxImage.Information)));
        content.Children.Add(DesktopUi.Card(DesktopUi.Group("设备连接", "局域网配对 · 手机后台授权", devices)));
        var about = DesktopUi.Stack(); about.Children.Add(DesktopUi.Text("ClipMesh 0.6.0", 16, true)); DesktopUi.Gap(about);
        about.Children.Add(DesktopUi.Text("作者：Qianfna", 14)); DesktopUi.Gap(about, 6);
        about.Children.Add(DesktopUi.Text("© 2026 Qianfna", 13, muted: true));
        about.Children.Add(DesktopUi.Button("github.com/Qianfna/ClipMesh ↗", () => LegalNotice.OpenRepository(this)));
        about.Children.Add(DesktopUi.Button("隐私政策", () => LegalNotice.ShowPrivacy(this)));
        about.Children.Add(DesktopUi.Button("个人非商业使用许可证", () => LegalNotice.ShowLicense(this)));
        about.Children.Add(DesktopUi.Text("隐私联系：qianfan_work@outlook.com", 13, muted: true));
        about.Children.Add(DesktopUi.Button("撤回同意并退出", () => {
            if (LegalNotice.WithdrawConsent(this, _root)) { _exit = true; Close(); }
        }));
        about.Children.Add(DesktopUi.Button("退出应用", () => { _exit = true; Close(); }));
        content.Children.Add(DesktopUi.Card(DesktopUi.Group("关于 ClipMesh", "版本、作者与隐私", about)));
        return DesktopUi.Scroll(content);
    }
    void OpenCloudWindow()
    {
        if (_previewMode || _settings is null) { _cloudStatus.Text = "请先连接手机，完成本机身份准备"; return; }
        EnsureCloud(); new CloudWindow(_cloud!) { Owner = this }.ShowDialog(); _account?.RefreshAccount();
    }
    void AuthorizePhone()
    {
        if (_previewMode) return;
        var script = Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "工具", "启用手机自动发送.ps1"));
        if (!File.Exists(script)) { _cloudStatus.Text = "缺少手机授权工具，请使用完整电脑发布包"; return; }
        var start = new System.Diagnostics.ProcessStartInfo("powershell.exe") { UseShellExecute = true };
        foreach (var arg in new[] { "-NoLogo", "-NoProfile", "-NoExit", "-ExecutionPolicy", "Bypass", "-File", script }) start.ArgumentList.Add(arg);
        System.Diagnostics.Process.Start(start);
    }
    void CopyHistory(StoredClip item, Button button)
    {
        if (_store is null) return;
        try {
            if (!_store.History.Any(x => x.Id == item.Id)) throw new IOException();
            var payload = _store.ReadPayload(item);
            if (_clipboardWriter is not null) _clipboardWriter(new ClipRecord(item.Kind, item.MimeType, payload, item.CreatedAt));
            else if (!_previewMode) {
                if (item.Kind == "text") Clipboard.SetText(System.Text.Encoding.UTF8.GetString(payload));
                else { using var input = new MemoryStream(payload); var image = new BitmapImage(); image.BeginInit(); image.CacheOption = BitmapCacheOption.OnLoad; image.StreamSource = input; image.EndInit(); image.Freeze(); Clipboard.SetImage(image); }
                _monitor?.IgnoreCurrentClipboard();
            } else { _copyStatus.Text = "预览模式未写入系统剪贴板"; return; }
            button.Content = "已复制"; _copyStatus.Text = item.Kind == "text" ? "已复制完整文本" : "已复制图片";
            _ = ResetCopyButton(button);
        } catch { _copyStatus.Text = "复制失败，记录可能已失效或剪贴板正被占用，请重试"; }
    }
    async Task ResetCopyButton(Button button) { await Task.Delay(1600); if (!_exit) button.Content = "复制"; }
}

internal sealed class HistoryMetaConverter : IMultiValueConverter
{
    public object Convert(object[] values, Type targetType, object parameter, System.Globalization.CultureInfo culture) =>
        values[0] is DateTimeOffset date ? $"{date.ToLocalTime():MM月dd日 HH:mm}  ·  {(values[1] as string == "image" ? "图片" : "文本")}" : "";
    public object[] ConvertBack(object value, Type[] targetTypes, object parameter, System.Globalization.CultureInfo culture) => throw new NotSupportedException();
}
