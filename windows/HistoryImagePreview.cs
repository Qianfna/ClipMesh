using System.Windows;
using System.Windows.Automation;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace ClipMesh.Windows;

// A recycled list item owns only its visible, bounded thumbnail. No thumbnail files or global image cache.
public sealed class HistoryImagePreview : Border
{
    public static readonly DependencyProperty DataDirectoryProperty = DependencyProperty.Register(
        nameof(DataDirectory), typeof(string), typeof(HistoryImagePreview), new PropertyMetadata("", Reload));
    public string DataDirectory { get => (string)GetValue(DataDirectoryProperty); set => SetValue(DataDirectoryProperty, value); }
    static readonly SemaphoreSlim DecodeGate = new(2, 2);
    readonly Image _image = new() { Stretch = Stretch.Uniform, Margin = new Thickness(8) };
    readonly TextBlock _message = DesktopUi.Text("正在加载图片", 12, muted: true);
    CancellationTokenSource? _pending;
    long _generation;
    public HistoryImagePreview()
    {
        Width = 176; Height = 112; Margin = new Thickness(0, 0, 20, 0); CornerRadius = new CornerRadius(12);
        Background = DesktopUi.Ground; VerticalAlignment = VerticalAlignment.Center; Visibility = Visibility.Collapsed;
        _message.HorizontalAlignment = HorizontalAlignment.Center; _message.TextAlignment = TextAlignment.Center;
        var content = new Grid(); content.Children.Add(_image); content.Children.Add(_message); Child = content;
        AutomationProperties.SetAutomationId(_image, "history-image-thumbnail");
        DataContextChanged += (_, _) => Refresh(); Loaded += (_, _) => Refresh(); Unloaded += (_, _) => Release();
        IsVisibleChanged += (_, _) => { if (IsVisible) Refresh(); else Release(); };
    }
    static void Reload(DependencyObject value, DependencyPropertyChangedEventArgs _) => ((HistoryImagePreview)value).Refresh();
    void Release() { ++_generation; _pending?.Cancel(); _pending?.Dispose(); _pending = null; _image.Source = null; }
    async void Refresh()
    {
        Release();
        if (DataContext is not StoredClip { Kind: "image" } item) { Visibility = Visibility.Collapsed; return; }
        if (Visibility != Visibility.Visible) { Visibility = Visibility.Visible; return; }
        if (!IsLoaded || !IsVisible) return;
        _message.Text = "正在加载图片"; _message.Visibility = Visibility.Visible;
        if (item.Blob.Length != 64 || !item.Blob.All(Uri.IsHexDigit)) { _message.Text = "图片预览不可用"; return; }
        var path = Path.Combine(DataDirectory, "clips", item.Blob + ".blob");
        var pending = new CancellationTokenSource(); _pending = pending; var cancellation = pending.Token; var generation = _generation;
        try {
            var source = await Task.Run(async () => {
                await DecodeGate.WaitAsync(cancellation);
                try { cancellation.ThrowIfCancellationRequested(); return Decode(path, cancellation); }
                finally { DecodeGate.Release(); }
            }, cancellation);
            if (!Dispatcher.HasShutdownStarted) _ = Dispatcher.BeginInvoke(() => {
                if (generation != _generation || cancellation.IsCancellationRequested || !IsLoaded || !IsVisible) return;
                _image.Source = source; _message.Visibility = Visibility.Collapsed;
            });
        }
        catch (OperationCanceledException) { }
        catch (Exception error) when (error is System.Security.Cryptography.CryptographicException or IOException or FormatException or UnauthorizedAccessException or NotSupportedException or ArgumentException or InvalidOperationException or System.Runtime.InteropServices.COMException) {
            if (!Dispatcher.HasShutdownStarted) _ = Dispatcher.BeginInvoke(() => {
                if (generation == _generation && !cancellation.IsCancellationRequested) _message.Text = "图片预览不可用";
            });
        }
    }
    static BitmapSource Decode(string path, CancellationToken cancellation)
    {
        using var storage=new SecureStorage(Path.GetDirectoryName(Path.GetDirectoryName(path))!);
        using var stream = new MemoryStream(storage.Read(path));
        if (stream.Length is <= 0 or > ClipLimits.MaxImageBytes) throw new IOException("Invalid image size");
        var decoder = BitmapDecoder.Create(stream, BitmapCreateOptions.DelayCreation, BitmapCacheOption.None);
        // WPF materializes every frame when Frames is accessed. Restrict the codec before that happens.
        if (decoder is not PngBitmapDecoder and not JpegBitmapDecoder and not BmpBitmapDecoder)
            throw new NotSupportedException("Preview supports single-frame PNG, JPEG and BMP");
        cancellation.ThrowIfCancellationRequested();
        var frame = decoder.Frames[0]; var width = frame.PixelWidth; var height = frame.PixelHeight;
        if (width <= 0 || height <= 0 || (long)width * height > 100_000_000) throw new IOException("Image dimensions exceed preview limit");
        cancellation.ThrowIfCancellationRequested(); stream.Position = 0;
        var thumbnail = new BitmapImage(); thumbnail.BeginInit(); thumbnail.CacheOption = BitmapCacheOption.OnLoad;
        thumbnail.StreamSource = stream;
        var scale = Math.Min(1d, Math.Min(352d / width, 224d / height));
        if (scale < 1) {
            if (width / 352d >= height / 224d) thumbnail.DecodePixelWidth = Math.Max(1, (int)(width * scale));
            else thumbnail.DecodePixelHeight = Math.Max(1, (int)(height * scale));
        }
        thumbnail.EndInit(); thumbnail.Freeze(); cancellation.ThrowIfCancellationRequested(); return thumbnail;
    }
}
