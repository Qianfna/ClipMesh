using System.Net.Http;
using System.Net.Http.Headers;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Runtime.InteropServices;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Crypto.Signers;

namespace ClipMesh.Windows;

public sealed record CloudSession(string Endpoint, string Username, string Token, long Since = 0);
public sealed record CloudDevice(string DeviceId, string Name, string PublicKey, string KeyTag, bool Approved, bool Online)
{
    public string Fingerprint => CloudRelay.Fingerprint(PublicKey);
    public override string ToString() => $"{Name} · {(Approved ? Online ? "在线" : "离线" : "等待批准")}";
}

public sealed class CloudRequestException(int status, string path) : Exception(MessageFor(status, path))
{
    public int StatusCode { get; } = status;
    static string MessageFor(int status, string path) => status switch {
        400 => path == "register" ? "用户名需为3～64位字母或数字等，密码至少12位。" : "请检查填写的信息后重试。",
        401 => path == "login" ? "用户名或密码不正确。" : path == "revoke" ? "密码不正确，请重试。" : "登录已失效，请重新登录。",
        403 => path == "register" ? "邀请码无效或已过期，请联系管理员。" : "当前账号或设备无权执行此操作。",
        409 => path == "register" ? "该用户名已被使用。" : "请先与原设备完成配对，再重新登录。",
        429 => "操作过于频繁，请稍后再试。", _ => "暂时无法连接，请稍后重试。"
    };
}

// Passwords are used for the one request only. Session tokens are protected with
// the current Windows user's DPAPI identity; LAN settings remain separate.
public sealed class CloudRelay : IDisposable
{
    public const string DefaultEndpoint = "https://8790-agq2kpbpx72tsqb5tojyvru52e.instabox.tech";
    static readonly HttpClient Http = new(new HttpClientHandler { AllowAutoRedirect = false }) { Timeout = TimeSpan.FromSeconds(20) };
    static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    readonly string _file;
    readonly Func<string, bool>? _authorizeEndpoint;
    readonly RelaySettings _lan;
    readonly byte[] _seed;
    readonly SemaphoreSlim _send = new(1, 1);
    readonly SemaphoreSlim _wireSend = new(1, 1);
    readonly Dictionary<Guid, TaskCompletionSource<bool>> _acks = new();
    readonly Dictionary<string, CloudDevice> _devices = new();
    ClientWebSocket? _socket;
    CancellationTokenSource? _run;
    Task? _task;
    int _generation;
    long _lastDeviceRefresh;
    public CloudSession? Session { get; private set; }
    public byte[] Key { get; }
    public string KeyTag { get; }
    public string PublicKey { get; }
    public string DeviceId => _lan.DeviceId;
    public string DataRoot => Path.GetDirectoryName(_file)!;
    public bool Connected => _socket?.State == WebSocketState.Open;
    public event Action<string>? Status;
    public Func<ClipEnvelope, Task<bool>>? Deliver { get; set; }
    public event Action? Ready;

    public CloudRelay(string root, RelaySettings lan, bool restoreSession = true, Func<string, bool>? authorizeEndpoint = null)
    {
        _file = Path.Combine(root, "cloud-session.bin"); _lan = lan; _authorizeEndpoint = authorizeEndpoint;
        _seed = Convert.FromBase64String(lan.SigningSeed);
        PublicKey = Convert.ToBase64String(new Ed25519PrivateKeyParameters(_seed, 0).GeneratePublicKey().GetEncoded());
        Key = SHA256.HashData(Encoding.UTF8.GetBytes("clipmesh-cloud-v1").Concat(Convert.FromBase64String(lan.EncryptionKey)).ToArray());
        KeyTag = Convert.ToHexString(SHA256.HashData(Key)).ToLowerInvariant();
        if (restoreSession && File.Exists(_file))
        {
            try { var raw = UserSecret.Unprotect(File.ReadAllBytes(_file)); Session = JsonSerializer.Deserialize<CloudSession>(raw, Json); CryptographicOperations.ZeroMemory(raw); if (Session is not null) { ValidateEndpoint(Session.Endpoint); if (_authorizeEndpoint is not null && !_authorizeEndpoint(Session.Endpoint)) Session = null; } }
            catch { Session = null; }
        }
    }
    public static string Fingerprint(string publicKey) => Convert.ToHexString(SHA256.HashData(Convert.FromBase64String(publicKey)))[..12];
    static Uri ValidateEndpoint(string endpoint)
    {
        var uri = new Uri(endpoint);
        if (uri.Scheme != "https" || uri.UserInfo.Length != 0 || uri.Query.Length != 0 || uri.Fragment.Length != 0 || uri.AbsolutePath != "/")
            throw new InvalidDataException("云端地址必须是 HTTPS 根地址");
        return uri;
    }
    async Task<JsonElement> Call(string endpoint, string path, object? body = null, bool auth = true)
    {
        if (_authorizeEndpoint is not null && !_authorizeEndpoint(endpoint)) throw new InvalidOperationException("请先阅读并单独同意该云端的数据处理");
        var root = ValidateEndpoint(endpoint);
        using var request = new HttpRequestMessage(body is null ? HttpMethod.Get : HttpMethod.Post, new Uri(root, "cloud/v1/" + path));
        if (auth) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", Session?.Token ?? throw new InvalidOperationException("请先登录"));
        var raw = body is null ? "" : JsonSerializer.Serialize(body, Json);
        if (body is not null) request.Content = new StringContent(raw, Encoding.UTF8, "application/json");
        if (auth) request.Headers.Add("X-ClipMesh-Proof", Convert.ToBase64String(ClipCrypto.Sign(_seed, Encoding.UTF8.GetBytes("clipmesh-cloud-request|" + request.Method.Method + "|" + request.RequestUri!.AbsolutePath + "|" + Session!.Token + "|" + Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(raw))).ToLowerInvariant()))));
        using var response = await Http.SendAsync(request);
        if (auth && path == "devices" && response.StatusCode == System.Net.HttpStatusCode.Unauthorized) {
            Stop(); Session = null; if (File.Exists(_file)) File.Delete(_file);
            Status?.Invoke("云端登录已失效，请重新登录；局域网配对保留");
        }
        if (!response.IsSuccessStatusCode) throw new CloudRequestException((int)response.StatusCode, path);
        using var doc = JsonDocument.Parse(await response.Content.ReadAsStringAsync()); return doc.RootElement.Clone();
    }
    public Task<JsonElement> Register(string endpoint, string username, string password, string invite) => Call(endpoint, "register", new { username, password, invite }, false);
    public async Task Login(string endpoint, string username, string password)
    {
        username = username.Trim().ToLowerInvariant(); var time = DateTimeOffset.UtcNow.ToUnixTimeSeconds();
        var proof = Convert.ToBase64String(ClipCrypto.Sign(_seed, Encoding.UTF8.GetBytes($"clipmesh-cloud-login|{username}|{DeviceId}|{PublicKey}|{KeyTag}|{time}")));
        var result = await Call(endpoint, "login", new { username, password, deviceId = DeviceId, name = Environment.MachineName,
            publicKey = PublicKey, keyTag = KeyTag, proof, time }, false);
        var since = Session?.Username == username ? Session.Since : DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        Stop(); Session = new(endpoint, username, result.GetProperty("token").GetString()!, since);
        var raw = JsonSerializer.SerializeToUtf8Bytes(Session, Json);
        File.WriteAllBytes(_file + ".tmp", UserSecret.Protect(raw)); File.Move(_file + ".tmp", _file, true); CryptographicOperations.ZeroMemory(raw);
        Start();
    }
    public async Task<CloudDevice[]> Devices()
    {
        var result = await Call(Session!.Endpoint, "devices");
        var devices = JsonSerializer.Deserialize<CloudDevice[]>(result.GetRawText(), Json) ?? Array.Empty<CloudDevice>();
        lock (_devices) { _devices.Clear(); foreach (var d in devices) _devices[d.DeviceId] = d; }
        Interlocked.Exchange(ref _lastDeviceRefresh,DateTimeOffset.UtcNow.ToUnixTimeMilliseconds());
        return devices;
    }
    public bool IsApprovedPeer(string id,string publicKey){lock(_devices)return _devices.TryGetValue(id,out var d)&&d.Approved&&d.KeyTag==KeyTag&&d.PublicKey==publicKey;}
    public async Task<bool> SendWire(ClipEnvelope envelope,CancellationToken cancellation){
        var socket=_socket;if(socket?.State!=WebSocketState.Open||Session is null)return false;
        await Write(socket,envelope.ToUtf8Json(),cancellation);return true;
    }
    public Task<JsonElement> Approve(CloudDevice device) => Call(Session!.Endpoint, "approve", new { deviceId = device.DeviceId, publicKey = device.PublicKey });
    public Task<JsonElement> Revoke(CloudDevice device, string password) => Call(Session!.Endpoint, "revoke", new { deviceId = device.DeviceId, password });
    public async Task<bool> Logout()
    {
        Stop();
        bool revoked = Session is null;
        try {
            if (Session is not null) { await Call(Session.Endpoint, "logout", new { }); revoked = true; }
        }
        catch (Exception error) when (error is HttpRequestException or TaskCanceledException or CloudRequestException or InvalidOperationException or JsonException) { revoked = false; }
        finally {
            Session = null;
            if (File.Exists(_file)) File.Delete(_file);
            Status?.Invoke(revoked ? "云端已退出，局域网配对保留" : "本机云端已停止；服务器尚未确认退出，局域网配对保留");
        }
        return revoked;
    }
    public bool CanSend(StoredClip item) => Session is { } active && item.CreatedAt.ToUnixTimeMilliseconds() >= active.Since;
    public void Start() { if (Session is null || _run is not null || (_authorizeEndpoint is not null && !_authorizeEndpoint(Session.Endpoint))) return; _run = new(); _task = Run(_run.Token, ++_generation); }
    public void Stop() { ++_generation; _run?.Cancel(); _socket?.Abort(); _run?.Dispose(); _run = null; }
    async Task Run(CancellationToken cancellation, int generation)
    {
        while (!cancellation.IsCancellationRequested && generation == _generation && Session is { } session)
        {
            try
            {
                var devices = await Devices();
                if (!devices.Any(d => d.DeviceId == DeviceId && d.Approved)) { Status?.Invoke("等待原设备批准连接"); await Task.Delay(5000, cancellation); continue; }
                using var socket = new ClientWebSocket();
                socket.Options.SetRequestHeader("Authorization", "Bearer " + session.Token);
                socket.Options.SetRequestHeader("X-ClipMesh-Proof", Convert.ToBase64String(ClipCrypto.Sign(_seed, Encoding.UTF8.GetBytes("clipmesh-cloud-connect|" + session.Token))));
                socket.Options.KeepAliveInterval = TimeSpan.FromSeconds(20);
                var uri = new UriBuilder(new Uri(ValidateEndpoint(session.Endpoint), "cloud/v1/connect")) { Scheme = "wss", Port = new Uri(session.Endpoint).Port }.Uri;
                await socket.ConnectAsync(uri, cancellation); _socket = socket; Status?.Invoke("云端已连接，等待独立安全会话"); Ready?.Invoke();
                var buffer = new byte[16384];
                while (socket.State == WebSocketState.Open)
                {
                    using var output = new MemoryStream(); ValueWebSocketReceiveResult chunk;
                    do { chunk = await socket.ReceiveAsync(buffer.AsMemory(), cancellation); if (chunk.MessageType == WebSocketMessageType.Close) throw new IOException();
                        if (chunk.MessageType != WebSocketMessageType.Text || output.Length + chunk.Count > ClipLimits.MaxWireBytes) throw new IOException("无效云端封包");
                        output.Write(buffer, 0, chunk.Count); } while (!chunk.EndOfMessage);
                    using var doc = JsonDocument.Parse(output.ToArray()); var obj = doc.RootElement;
                    if (obj.GetProperty("type").GetString() == "delivery")
                    {
                        if (Guid.TryParse(obj.GetProperty("id").GetString(), out var id)) lock (_acks)
                            if (_acks.TryGetValue(id, out var ack)) ack.TrySetResult(obj.GetProperty("targets").GetInt32() > 0 && obj.GetProperty("delivered").GetInt32() == obj.GetProperty("targets").GetInt32());
                    }
                    else if (obj.GetProperty("type").GetString() == "clip")
                    {
                        var envelope = JsonSerializer.Deserialize<ClipEnvelope>(output.ToArray(), ClipEnvelope.JsonOptions)!;
                        if(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()-Interlocked.Read(ref _lastDeviceRefresh)>5000)await Devices();
                        CloudDevice[] peers;lock(_devices)peers=_devices.Values.ToArray();var peer = peers.FirstOrDefault(d => d.DeviceId == envelope.SourceDeviceId && d.Approved && d.KeyTag == KeyTag);
                        if (peer is not null && Verify(envelope, peer.PublicKey)) {
                            var handled=Deliver is not null&&await Deliver(envelope);
                            // V2 packets are pairwise-targeted inside the encrypted frame. The gateway receipt is transport-only.
                            if(!handled&&envelope.MimeType!="application/x-clipmesh-v2")continue;
                            var canonical = $"clipmesh-cloud-received|{envelope.Id:D}|{envelope.SourceDeviceId}|{DeviceId}";
                            var receipt = JsonSerializer.SerializeToUtf8Bytes(new { type = "received", id = envelope.Id, sourceDeviceId = envelope.SourceDeviceId,
                                signature = Convert.ToBase64String(ClipCrypto.Sign(_seed, Encoding.UTF8.GetBytes(canonical))) }, Json);
                            await Write(socket,receipt,cancellation);
                        }
                    }
                }
            }
            catch (OperationCanceledException) when (cancellation.IsCancellationRequested) { break; }
            catch { if (!cancellation.IsCancellationRequested) Status?.Invoke("云端离线或登录失效，待发送内容留在本机；局域网可继续使用"); }
            finally { if (generation == _generation) { _socket = null; lock (_acks) { foreach (var ack in _acks.Values) ack.TrySetResult(false); _acks.Clear(); } } }
            try { await Task.Delay(5000, cancellation); } catch (OperationCanceledException) { break; }
        }
    }
    static bool Verify(ClipEnvelope e, string publicKey)
    {
        try { var canonical = $"{e.Type}|{e.Id:D}|{e.SourceDeviceId}|{e.CreatedAt}|{e.OrderKey}|{e.Kind}|{e.MimeType}|{e.Nonce}|{e.Ciphertext}";
            var signer = new Ed25519Signer(); signer.Init(false, new Ed25519PublicKeyParameters(Convert.FromBase64String(publicKey), 0));
            var raw = Encoding.UTF8.GetBytes(canonical); signer.BlockUpdate(raw, 0, raw.Length); return signer.VerifySignature(Convert.FromBase64String(e.Signature)); } catch { return false; }
    }
    public async Task<bool> Send(StoredClip item, byte[] payload, CancellationToken cancellation)
    {
        if (!Connected || !CanSend(item)) return false; await _send.WaitAsync(cancellation);
        try
        {
            var socket = _socket; if (socket?.State != WebSocketState.Open) return false;
            var envelope = ClipEnvelope.FromPlaintext(DeviceId, item.Kind, item.MimeType, payload, Key, _seed, item.Id);
            var ack = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously); lock (_acks) _acks[item.Id] = ack;
            try { await Write(socket,envelope.ToUtf8Json(),cancellation); return await ack.Task.WaitAsync(TimeSpan.FromSeconds(15), cancellation); }
            finally { lock (_acks) _acks.Remove(item.Id); }
        }
        catch { return false; }
        finally { _send.Release(); }
    }
    async Task Write(ClientWebSocket socket,byte[] data,CancellationToken cancellation) { await _wireSend.WaitAsync(cancellation);try{await socket.SendAsync(data.AsMemory(),WebSocketMessageType.Text,true,cancellation);}finally{_wireSend.Release();} }
    public void Dispose() { Stop(); CryptographicOperations.ZeroMemory(Key); CryptographicOperations.ZeroMemory(_seed); }
}

internal static class UserSecret
{
    [StructLayout(LayoutKind.Sequential)] struct Blob { public int Length; public IntPtr Data; }
    [DllImport("crypt32.dll", SetLastError = true)] static extern bool CryptProtectData(ref Blob input, IntPtr description, IntPtr entropy, IntPtr reserved, IntPtr prompt, int flags, out Blob output);
    [DllImport("crypt32.dll", SetLastError = true)] static extern bool CryptUnprotectData(ref Blob input, IntPtr description, IntPtr entropy, IntPtr reserved, IntPtr prompt, int flags, out Blob output);
    [DllImport("kernel32.dll")] static extern IntPtr LocalFree(IntPtr pointer);
    public static byte[] Protect(byte[] input) => Transform(input, true);
    public static byte[] Unprotect(byte[] input) => Transform(input, false);
    static byte[] Transform(byte[] value, bool protect)
    {
        var input = new Blob { Length = value.Length, Data = Marshal.AllocHGlobal(value.Length) };
        try { Marshal.Copy(value, 0, input.Data, value.Length); Blob result;
            var ok = protect ? CryptProtectData(ref input, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 1, out result) : CryptUnprotectData(ref input, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, IntPtr.Zero, 1, out result);
            if (!ok) throw new CryptographicException();
            try { var output = new byte[result.Length]; Marshal.Copy(result.Data, output, 0, output.Length); return output; } finally { LocalFree(result.Data); }
        } finally { for (int i = 0; i < input.Length; i++) Marshal.WriteByte(input.Data, i, 0); Marshal.FreeHGlobal(input.Data); }
    }
}
