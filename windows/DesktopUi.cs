using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Animation;

namespace ClipMesh.Windows;

// Native, shared visual tokens for the main window and account dialogs.
internal static class DesktopUi
{
    public static readonly Brush Ground = Brush("#F5F5F3"), Ink = Brush("#20211F"), Muted = Brush("#646662"), Active = Brush("#E9EAE6");
    public static SolidColorBrush Brush(string hex) { var b = (SolidColorBrush)new BrushConverter().ConvertFromString(hex)!; b.Freeze(); return b; }
    public static TextBlock Text(string value, double size = 14, bool bold = false, bool muted = false) => new() {
        Text = value, FontSize = size, Foreground = muted ? Muted : Ink,
        FontWeight = bold ? FontWeights.SemiBold : FontWeights.Normal, TextWrapping = TextWrapping.Wrap,
        VerticalAlignment = VerticalAlignment.Center
    };
    public static StackPanel Stack() => new();
    public static Border Card(UIElement child, double padding = 24) => new() {
        Background = Brushes.White, CornerRadius = new CornerRadius(22), Padding = new Thickness(padding),
        Margin = new Thickness(0, 0, 0, 16), Child = child
    };
    public static void Gap(Panel panel, double size = 12) => panel.Children.Add(new Border { Height = size });
    public static ScrollViewer Scroll(UIElement child) => new() {
        Content = child, VerticalScrollBarVisibility = ScrollBarVisibility.Auto, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
        Padding = new Thickness(0, 0, 8, 0), PanningMode = PanningMode.VerticalOnly
    };
    static readonly ControlTemplate ButtonTemplate = (ControlTemplate)XamlReader.Parse("""
      <ControlTemplate xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" TargetType="Button">
        <Border x:Name="chrome" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" CornerRadius="20" Background="{TemplateBinding Background}" BorderBrush="{TemplateBinding BorderBrush}" BorderThickness="{TemplateBinding BorderThickness}">
          <ContentPresenter Margin="{TemplateBinding Padding}" HorizontalAlignment="{TemplateBinding HorizontalContentAlignment}" VerticalAlignment="Center" RecognizesAccessKey="True"/>
        </Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsMouseOver" Value="True"><Setter TargetName="chrome" Property="Opacity" Value="0.82"/></Trigger>
          <Trigger Property="IsPressed" Value="True"><Setter TargetName="chrome" Property="Opacity" Value="0.62"/></Trigger>
          <Trigger Property="IsKeyboardFocused" Value="True"><Setter TargetName="chrome" Property="BorderBrush" Value="#646662"/><Setter TargetName="chrome" Property="BorderThickness" Value="2"/></Trigger>
          <Trigger Property="IsEnabled" Value="False"><Setter Property="Opacity" Value="0.55"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate>
      """);
    public static Button Button(string title, Action? action = null, bool primary = false) {
        var button = new Button { Content = title, Background = primary ? Ink : Active, Foreground = primary ? Brushes.White : Ink,
            BorderThickness = new Thickness(0), Padding = new Thickness(18, 10, 18, 10), MinHeight = 42, FontSize = 14,
            FontWeight = FontWeights.Medium, Cursor = System.Windows.Input.Cursors.Hand, Template = ButtonTemplate,
            Margin = new Thickness(0, 10, 0, 0), HorizontalContentAlignment = HorizontalAlignment.Center };
        AutomationProperties.SetName(button, title);
        if (action is not null) button.Click += (_, _) => action();
        return button;
    }
    public static void Style(Button button, bool primary = false) {
        button.Template = ButtonTemplate; button.Background = primary ? Ink : Active;
        button.Foreground = primary ? Brushes.White : Ink; button.BorderThickness = new Thickness(0);
        button.MinHeight = 42; button.Padding = new Thickness(18, 10, 18, 10); button.Cursor = System.Windows.Input.Cursors.Hand;
    }
    static ControlTemplate InputTemplate(Type target) => (ControlTemplate)XamlReader.Parse($$"""
      <ControlTemplate xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" TargetType="{{target.Name}}">
        <Border x:Name="outline" Background="{TemplateBinding Background}" BorderBrush="{TemplateBinding BorderBrush}" BorderThickness="1" CornerRadius="12">
          <ScrollViewer x:Name="PART_ContentHost" VerticalAlignment="Stretch"/>
        </Border>
        <ControlTemplate.Triggers>
          <Trigger Property="IsKeyboardFocusWithin" Value="True"><Setter TargetName="outline" Property="BorderBrush" Value="#20211F"/></Trigger>
          <Trigger Property="IsEnabled" Value="False"><Setter Property="Opacity" Value="0.6"/></Trigger>
        </ControlTemplate.Triggers>
      </ControlTemplate>
      """);
    static readonly ControlTemplate TextTemplate = InputTemplate(typeof(TextBox)), PasswordTemplate = InputTemplate(typeof(PasswordBox));
    public static void Field(Panel parent, string label, Control control) {
        parent.Children.Add(Text(label, 13, true));
        control.Margin = new Thickness(0, 8, 0, 18); control.Padding = new Thickness(14, 10, 14, 10);
        control.FontSize = 15; control.Height = 46; control.MinHeight = 46; control.Background = Ground; control.Foreground = Ink;
        // TextBoxBase/PasswordBox forward Padding to PART_ContentHost themselves.
        // Applying it on the border too would reduce the 46-DIP glyph viewport to 4 DIP.
        control.VerticalContentAlignment = VerticalAlignment.Center;
        control.BorderBrush = Brush("#DCDDDA"); control.Template = control is PasswordBox ? PasswordTemplate : TextTemplate;
        AutomationProperties.SetName(control, label); parent.Children.Add(control);
    }
    public static void Fade(UIElement element) {
        if (SystemParameters.ClientAreaAnimation) element.BeginAnimation(UIElement.OpacityProperty,
            new DoubleAnimation(0.25, 1, TimeSpan.FromMilliseconds(160)) { FillBehavior = FillBehavior.Stop });
    }
    public static Expander Group(string title, string detail, Panel body) {
        var header = Stack(); header.Children.Add(Text(title, 16, true)); Gap(header, 5); header.Children.Add(Text(detail, 12, muted: true));
        var group = new Expander { Header = header, Content = body, IsExpanded = false, HorizontalContentAlignment = HorizontalAlignment.Stretch };
        AutomationProperties.SetName(group, title); body.Margin = new Thickness(0, 16, 0, 0);
        group.Template = (ControlTemplate)XamlReader.Parse("""
          <ControlTemplate xmlns="http://schemas.microsoft.com/winfx/2006/xaml/presentation" xmlns:x="http://schemas.microsoft.com/winfx/2006/xaml" TargetType="Expander">
            <StackPanel>
              <ToggleButton x:Name="toggle" IsChecked="{Binding IsExpanded,RelativeSource={RelativeSource TemplatedParent},Mode=TwoWay}" HorizontalContentAlignment="Stretch" BorderThickness="0" Background="Transparent">
                <ToggleButton.Template><ControlTemplate TargetType="ToggleButton"><Border Background="{TemplateBinding Background}" Padding="0,4"><DockPanel><TextBlock x:Name="arrow" DockPanel.Dock="Right" Text="›" FontSize="24" Foreground="#646662" Margin="16,0,0,0" VerticalAlignment="Center"/><ContentPresenter/></DockPanel></Border><ControlTemplate.Triggers><Trigger Property="IsChecked" Value="True"><Setter TargetName="arrow" Property="Text" Value="⌄"/></Trigger><Trigger Property="IsKeyboardFocused" Value="True"><Setter Property="Background" Value="#E9EAE6"/></Trigger></ControlTemplate.Triggers></ControlTemplate></ToggleButton.Template>
                <ContentPresenter Content="{TemplateBinding Header}"/>
              </ToggleButton>
              <ContentPresenter x:Name="body" Content="{TemplateBinding Content}" Visibility="Collapsed"/>
            </StackPanel>
            <ControlTemplate.Triggers><Trigger Property="IsExpanded" Value="True"><Setter TargetName="body" Property="Visibility" Value="Visible"/></Trigger></ControlTemplate.Triggers>
          </ControlTemplate>
          """);
        group.Expanded += (_, _) => Fade(body); return group;
    }
    public static void Configure(Window window) {
        window.Background = Ground; window.Foreground = Ink; window.FontFamily = new FontFamily("Segoe UI, Microsoft YaHei UI");
        window.FontSize = 14; window.UseLayoutRounding = true; window.SnapsToDevicePixels = true;
    }
}
