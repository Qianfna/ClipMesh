using System.Net;
using System.Net.Sockets;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using ClipMesh.Windows;

static class TransportChecks
{
    public static async Task Run(Action<bool, string> check)
    {
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var listener = new TcpListener(IPAddress.Loopback, 0);
        listener.Start();
        try
        {
            var endpoint = new Uri($"ws://127.0.0.1:{((IPEndPoint)listener.LocalEndpoint).Port}/sync?existing=1");
            var envelope = ClipEnvelope.FromPlaintext("checks", "text", "text/plain", new byte[64 * 1024],
                RandomNumberGenerator.GetBytes(32), RandomNumberGenerator.GetBytes(32));
            var serverTask = Task.Run(async () =>
            {
                using var peer = await listener.AcceptTcpClientAsync(timeout.Token);
                using var stream = peer.GetStream();
                var header = new StringBuilder();
                var one = new byte[1];
                while (!header.ToString().EndsWith("\r\n\r\n"))
                {
                    if (header.Length > 8192 || await stream.ReadAsync(one, timeout.Token) == 0)
                        throw new InvalidDataException("Invalid test handshake");
                    header.Append((char)one[0]);
                }
                var request = header.ToString();
                check(request.StartsWith("GET /sync?existing=1&device_id=checks&"), "WebSocket connect preserves endpoint query");
                var key = request.Split("\r\n").First(x => x.StartsWith("Sec-WebSocket-Key:", StringComparison.OrdinalIgnoreCase)).Split(':', 2)[1].Trim();
                var accept = Convert.ToBase64String(SHA1.HashData(Encoding.ASCII.GetBytes(key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11")));
                await stream.WriteAsync(Encoding.ASCII.GetBytes("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n"), timeout.Token);
                using var socket = WebSocket.CreateFromStream(stream, true, null, Timeout.InfiniteTimeSpan);
                var raw = envelope.ToUtf8Json();
                await socket.SendAsync(raw.AsMemory(0, 1000), WebSocketMessageType.Text, false, timeout.Token);
                await socket.SendAsync(raw.AsMemory(1000), WebSocketMessageType.Text, true, timeout.Token);
                var buffer = new byte[16 * 1024];
                for (int i = 0; i < 8; i++)
                {
                    using var message = new MemoryStream();
                    ValueWebSocketReceiveResult received;
                    do
                    {
                        received = await socket.ReceiveAsync(buffer.AsMemory(), timeout.Token);
                        message.Write(buffer, 0, received.Count);
                    } while (!received.EndOfMessage);
                    if (ClipEnvelope.Parse(Encoding.UTF8.GetString(message.ToArray()))?.Id != envelope.Id)
                        throw new InvalidDataException("Concurrent sends corrupted WebSocket message");
                }
                await socket.SendAsync(new byte[] { 1 }.AsMemory(), WebSocketMessageType.Binary, true, timeout.Token);
            }, timeout.Token);
            await using var client = new WebSocketRelayTransport(endpoint, "checks", "local-test", "local-test");
            await client.ConnectAsync(timeout.Token);
            await using var messages = client.ReceiveAsync(timeout.Token).GetAsyncEnumerator();
            check(await messages.MoveNextAsync() && messages.Current.Id == envelope.Id,
                "fragmented WebSocket message survives 16 KiB receive chunks");
            await Task.WhenAll(Enumerable.Range(0, 8).Select(_ => client.SendAsync(envelope, timeout.Token)));
            await serverTask;
            check(serverTask.IsCompletedSuccessfully, "eight concurrent sends remain complete JSON messages");
            bool rejected = false;
            try { await messages.MoveNextAsync(); }
            catch (InvalidDataException) { rejected = true; }
            check(rejected, "unsupported binary WebSocket frame rejected");
        }
        finally { listener.Stop(); }
    }
}
