package com.clipmesh.android;
import android.content.ClipData;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import com.clipmesh.android.IClipboardCallback;
interface IClipboardBridge {
    void destroy() = 16777114;
    void start(IClipboardCallback callback, int userId) = 1;
    ClipData getClip() = 2;
    ParcelFileDescriptor openImage(in Uri uri) = 3;
    void stop() = 4;
    String getMime(in Uri uri) = 5;
    void startShell(IClipboardCallback callback, int userId, int port, String secret) = 6;
}
