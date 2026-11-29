using System.Net;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ClipMesh.Windows;

public sealed class PairingHost : IAsyncDisposable
{
    readonly TcpListener _listener;
    readonly CancellationTokenSource _stop = new();
    readonly PairingExchange _exchange;
    readonly Task _loop;
    readonly PairingAdvertisement? _advertisement;
    readonly AutomaticPairing? _automatic;
    public const int DefaultPort = 8788;
    public int Port => ((IPEndPoint)_listener.LocalEndpoint).Port;
    public string Code { get; }
    public event Action? Paired;

    public PairingHost(PairingPayload payload, int port = DefaultPort, IPAddress? address = null, string? code = null, Func<AutoPairApproval, Task<bool>>? approve = null)
    {
        Code = code ?? RandomNumberGenerator.GetInt32(1000000).ToString("D6");
        _exchange = new PairingExchange(Code, payload);
        if (approve is not null) _automatic = new AutomaticPairing(payload, approve);
        _listener = new TcpListener(address ?? IPAddress.Any, port);
        _listener.Start(8);
        if (address is null) _advertisement = new PairingAdvertisement(Port);
        _stop.CancelAfter(TimeSpan.FromMinutes(5));
        _loop = Task.Run(RunAsync);
    }

    async Task RunAsync()
    {
        try
        {
            while (!_stop.IsCancellationRequested && !_exchange.Consumed && _automatic?.Consumed != true)
            {
                using var connection = await _listener.AcceptTcpClientAsync(_stop.Token);
                using var timeout = CancellationTokenSource.CreateLinkedTokenSource(_stop.Token);
                timeout.CancelAfter(TimeSpan.FromSeconds(90));
                await HandleAsync(connection, timeout.Token);
            }
        }
        catch (OperationCanceledException) { }
        catch (SocketException) when (_stop.IsCancellationRequested) { }
        finally { _listener.Stop(); _advertisement?.Dispose(); _exchange.Dispose(); _automatic?.Dispose(); }
    }

    async Task HandleAsync(TcpClient connection, CancellationToken token)
    {
        try
        {
            using var stream = connection.GetStream();
            var header = new MemoryStream(); var one = new byte[1];
            while (header.Length < 8192)
            {
                if (await stream.ReadAsync(one, token) == 0) return;
                header.WriteByte(one[0]);
                if (header.Length >= 4 && header.GetBuffer().AsSpan((int)header.Length - 4, 4).SequenceEqual("\r\n\r\n"u8)) break;
            }
            if (header.Length >= 8192) return;
            var lines = Encoding.ASCII.GetString(header.GetBuffer(), 0, (int)header.Length).Split("\r\n");
            var request = lines[0].Split(' ');
            if (request.Length != 3) return;
            var path = request[1];
            var lengthText = lines.Skip(1).Where(x => x.StartsWith("Content-Length:", StringComparison.OrdinalIgnoreCase)).Select(x => x.Split(':', 2)[1].Trim()).ToArray();
            if (lines.Any(x => x.StartsWith("Transfer-Encoding:", StringComparison.OrdinalIgnoreCase)) || lengthText.Length > 1) return;
            int length = 0;
            if (lengthText.Length == 1 && (!int.TryParse(lengthText[0], out length) || length < 0 || length > 16384)) return;
            var body = new byte[length];
            await stream.ReadExactlyAsync(body, token);
            object response;
            try
            {
                if (request[0] == "GET" && path == "/pair/info") response = new { name = Environment.MachineName, protocol = "clipmesh-jpake-v1", automatic = _automatic is not null };
                else if (request[0] == "POST" && path == "/auto/start" && _automatic is not null)
                    response = _automatic.Begin(JsonSerializer.Deserialize<AutoPairRequest>(body, PairingWire.Json) ?? throw new JsonException());
                else if (request[0] == "POST" && path.StartsWith("/auto/finish/", StringComparison.Ordinal) && _automatic is not null)
                    response = await _automatic.FinishAsync(path[13..], ((IPEndPoint)connection.Client.LocalEndPoint!).Address, token);
                else if (request[0] == "POST" && path == "/pair/start") response = _exchange.Begin(JsonSerializer.Deserialize<PairRound1>(body, PairingWire.Json) ?? throw new JsonException());
                else if (request[0] == "POST" && path.StartsWith("/pair/round2/", StringComparison.Ordinal))
                    response = _exchange.Middle(path[13..], JsonSerializer.Deserialize<PairRound2>(body, PairingWire.Json) ?? throw new JsonException());
                else if (request[0] == "POST" && path.StartsWith("/pair/finish/", StringComparison.Ordinal))
                    response = _exchange.Finish(path[13..], JsonSerializer.Deserialize<PairRound3>(body, PairingWire.Json) ?? throw new JsonException(), ((IPEndPoint)connection.Client.LocalEndPoint!).Address);
                else { await RespondAsync(stream, 404, new { error = "not found" }, token); return; }
            }
            catch { await RespondAsync(stream, 403, new { error = "配对码错误、尝试次数过多或配对已过期，请重新开启电脑配对" }, token); return; }
            await RespondAsync(stream, 200, response, token);
            if (_exchange.Consumed || _automatic?.Consumed == true) Paired?.Invoke();
        }
        catch (Exception ex) when (ex is IOException or OperationCanceledException or SocketException or JsonException) { }
    }

    static async Task RespondAsync(Stream stream, int status, object data, CancellationToken token)
    {
        var bytes = JsonSerializer.SerializeToUtf8Bytes(data, PairingWire.Json);
        var header = Encoding.ASCII.GetBytes($"HTTP/1.1 {status} {(status == 200 ? "OK" : "Rejected")}\r\nContent-Type: application/json; charset=utf-8\r\nCache-Control: no-store\r\nConnection: close\r\nContent-Length: {bytes.Length}\r\n\r\n");
        await stream.WriteAsync(header, token); await stream.WriteAsync(bytes, token);
    }

    public async ValueTask DisposeAsync()
    {
        _stop.Cancel(); _listener.Stop();
        try { await _loop; } catch (SocketException) { }
        _stop.Dispose();
    }
}
