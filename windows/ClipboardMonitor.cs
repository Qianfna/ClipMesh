using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media.Imaging;

namespace ClipMesh.Windows;

sealed class ClipboardMonitor : IDisposable
{
    const int WmClipboardUpdate = 0x031D;
    readonly nint _hwnd; readonly Action<ClipRecord> _onClip; readonly Func<bool> _enabled; HwndSource? _source;
    uint _ignoredSequence;
    [DllImport("user32.dll")] static extern uint GetClipboardSequenceNumber();
    [DllImport("user32.dll")] static extern bool AddClipboardFormatListener(nint hwnd);
    [DllImport("user32.dll")] static extern bool RemoveClipboardFormatListener(nint hwnd);
    public ClipboardMonitor(nint hwnd, Action<ClipRecord> onClip, Func<bool> enabled) { _hwnd = hwnd; _onClip = onClip; _enabled = enabled; }
    public void IgnoreCurrentClipboard() => _ignoredSequence = GetClipboardSequenceNumber();
    public void Start() { _source = HwndSource.FromHwnd(_hwnd); _source.AddHook(WndProc); AddClipboardFormatListener(_hwnd); }
    nint WndProc(nint hwnd, int msg, nint wParam, nint lParam, ref bool handled) { if (msg == WmClipboardUpdate) { Capture(); handled = true; } return 0; }
    void Capture()
    {
        if (!_enabled() || GetClipboardSequenceNumber() == _ignoredSequence) return;
        try
        {
            if (Clipboard.ContainsText()) { var text = Clipboard.GetText(); if (System.Text.Encoding.UTF8.GetByteCount(text) > ClipLimits.MaxTextBytes) return; var bytes = System.Text.Encoding.UTF8.GetBytes(text); _onClip(new("text", "text/plain;charset=utf-8", bytes, DateTimeOffset.UtcNow)); return; }
            if (Clipboard.ContainsImage())
            {
                var image = Clipboard.GetImage();
                if (image == null) return;
                if ((long)image.PixelWidth * image.PixelHeight > 32 * 1024 * 1024) return;
                using var ms = new MemoryStream();
                var encoder = new PngBitmapEncoder();
                encoder.Frames.Add(BitmapFrame.Create(image));
                encoder.Save(ms);
                if (ms.Length > ClipLimits.MaxImageBytes) return;
                _onClip(new("image", "image/png", ms.ToArray(), DateTimeOffset.UtcNow));
            }
        } catch (ExternalException) { }
    }
    public void Dispose() { RemoveClipboardFormatListener(_hwnd); _source?.RemoveHook(WndProc); }
}
