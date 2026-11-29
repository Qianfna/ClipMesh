using System.Net.WebSockets;
using System.Text.Json;

namespace ClipMesh.Windows;

public sealed class WebSocketRelayTransport(Uri endpoint, string deviceId, string token, string signingPublicKey) : IRelayTransport
{
    static readonly System.Net.Http.HttpClient PresenceHttp = new() { Timeout = TimeSpan.FromSeconds(2) };
    readonly ClientWebSocket _socket = new();
    readonly SemaphoreSlim _sendGate = new(1, 1);

    public async Task<bool> HasPeerAsync(CancellationToken cancellationToken)
    {
        try {
            var root = new UriBuilder(endpoint) { Scheme = endpoint.Scheme == "wss" ? "https" : "http", Path = "/v1/presence", Query = "" }.Uri;
            using var request = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Get, root);
            request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer", token);
            using var response = await PresenceHttp.SendAsync(request, cancellationToken);
            if (!response.IsSuccessStatusCode) return false;
            return (JsonSerializer.Deserialize<string[]>(await response.Content.ReadAsStringAsync(cancellationToken)) ?? Array.Empty<string>()).Any(id => id != deviceId);
        } catch { return false; }
    }

    public async Task ConnectAsync(CancellationToken cancellationToken)
    {
        var query = endpoint.Query.TrimStart('?');
        var uri = new UriBuilder(endpoint) { Query = (query.Length > 0 ? query + "&" : "") +
            $"device_id={Uri.EscapeDataString(deviceId)}&token={Uri.EscapeDataString(token)}&signing_public_key={Uri.EscapeDataString(signingPublicKey)}" }.Uri;
        await _socket.ConnectAsync(uri, cancellationToken);
    }

    public async Task SendAsync(ClipEnvelope envelope, CancellationToken cancellationToken)
    {
        await _sendGate.WaitAsync(cancellationToken);
        try
        {
            var bytes = envelope.ToUtf8Json();
            await _socket.SendAsync(bytes.AsMemory(), WebSocketMessageType.Text, true, cancellationToken);
        }
        finally { _sendGate.Release(); }
    }

    public async IAsyncEnumerable<ClipEnvelope> ReceiveAsync([System.Runtime.CompilerServices.EnumeratorCancellation] CancellationToken cancellationToken)
    {
        var buffer = new byte[16 * 1024];
        while (_socket.State == WebSocketState.Open && !cancellationToken.IsCancellationRequested)
        {
            using var message = new MemoryStream();
            ValueWebSocketReceiveResult result;
            do
            {
                result = await _socket.ReceiveAsync(buffer.AsMemory(), cancellationToken);
                if (result.MessageType == WebSocketMessageType.Close) yield break;
                if (result.MessageType != WebSocketMessageType.Text || message.Length + result.Count > ClipLimits.MaxWireBytes)
                    throw new InvalidDataException("Relay message exceeds size limit or has an unsupported type");
                message.Write(buffer, 0, result.Count);
            } while (!result.EndOfMessage);
            message.Position = 0;
            var item = await JsonSerializer.DeserializeAsync<ClipEnvelope>(message, ClipEnvelope.JsonOptions, cancellationToken);
            if (item?.Type == "clip") yield return item;
        }
    }

    public void Abort() => _socket.Abort();
    public ValueTask DisposeAsync() { _socket.Abort(); _socket.Dispose(); return ValueTask.CompletedTask; }
}
