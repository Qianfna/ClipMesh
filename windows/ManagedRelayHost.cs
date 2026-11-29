using System.Diagnostics;
using System.Net;
using System.Net.Http;
using System.Net.Sockets;
using System.Security.Cryptography;
using System.Text.Json;
using Org.BouncyCastle.Crypto.Parameters;

namespace ClipMesh.Windows;

public sealed class ManagedRelayHost : IDisposable
{
    readonly Process _process;
    Task? _stopping;
    public int? ExitCode { get; private set; }
    public RelaySettings Settings { get; }
    ManagedRelayHost(Process process, RelaySettings settings) { _process = process; Settings = settings; }
    public const string Marker = "desktop-relay.json";
    sealed record Owner(string Id);

    public static async Task<ManagedRelayHost> CreateAsync(string root, CancellationToken token, string? executable = null)
    {
        var listener = new TcpListener(IPAddress.Loopback, 0); listener.Start();
        var port = ((IPEndPoint)listener.LocalEndpoint).Port; listener.Stop();
        var seed = RandomNumberGenerator.GetBytes(32);
        var publicKey = new Ed25519PrivateKeyParameters(seed, 0).GeneratePublicKey().GetEncoded();
        var settings = new RelaySettings($"ws://127.0.0.1:{port}/v1/connect", Guid.NewGuid().ToString(),
            Convert.ToHexString(RandomNumberGenerator.GetBytes(32)), Convert.ToBase64String(RandomNumberGenerator.GetBytes(32)),
            Convert.ToBase64String(seed), Convert.ToBase64String(publicKey));
        var owner = new Owner("desktop-" + Guid.NewGuid().ToString("N"));
        var host = await StartCoreAsync(root, settings, owner, token, executable);
        try
        {
            WriteAtomic(Path.Combine(root, "relay.json"), settings);
            WriteAtomic(Path.Combine(root, Marker), owner);
            return host;
        }
        catch { host.Dispose(); throw; }
    }

    public static Task<ManagedRelayHost> ResumeAsync(string root, RelaySettings settings, CancellationToken token, string? executable = null)
    {
        var owner = ReadOwner(root) ?? throw new JsonException();
        return StartCoreAsync(root, settings, owner, token, executable);
    }

    static Owner? ReadOwner(string root) { using var store=new SecureStorage(root);return store.ReadJson<Owner>(Path.Combine(root,Marker)); }

    static void WriteAtomic<T>(string path, T value)
    {
        using var storage = new SecureStorage(Path.GetDirectoryName(path)!);
        storage.WriteJson(path, value);
    }

    static async Task<ManagedRelayHost> StartCoreAsync(string root, RelaySettings settings, Owner owner, CancellationToken token, string? executable)
    {
        var endpoint = new Uri(settings.Endpoint);
        if (!endpoint.IsLoopback) throw new InvalidOperationException("Desktop relay must use a local endpoint");
        executable ??= Path.GetFullPath(Path.Combine(AppContext.BaseDirectory, "..", "relay", "clipmesh-relay.exe"));
        if (!File.Exists(executable)) throw new FileNotFoundException("Bundled relay missing", executable);
        var info = new ProcessStartInfo(executable) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardInput = true,
            RedirectStandardError = true, RedirectStandardOutput = true };
        foreach (var argument in new[] { "-listen", "0.0.0.0:" + endpoint.Port, "-data", Path.Combine(root, "local-relay"), "-desktop-session" }) info.ArgumentList.Add(argument);
        var process = Process.Start(info) ?? throw new IOException("Unable to start local relay");
        var host = new ManagedRelayHost(process, settings);
        // Drain output without persisting it; bootstrap material is never included in arguments.
        _ = process.StandardError.ReadToEndAsync(); _ = process.StandardOutput.ReadToEndAsync();
        try
        {
            await process.StandardInput.WriteLineAsync(JsonSerializer.Serialize(new { owner = owner.Id, token = settings.Token }));
            await process.StandardInput.FlushAsync();
            using var client = new HttpClient { Timeout = TimeSpan.FromSeconds(1) };
            var health = $"http://127.0.0.1:{endpoint.Port}/health";
            for (var attempt = 0; attempt < 40; attempt++)
            {
                token.ThrowIfCancellationRequested();
                if (process.HasExited) throw new IOException("Local relay exited during startup");
                try
                {
                    using var result = await client.GetAsync(health, token);
                    if (result.IsSuccessStatusCode && !process.HasExited) return host;
                }
                catch (HttpRequestException) { }
                catch (TaskCanceledException) when (!token.IsCancellationRequested) { }
                await Task.Delay(100, token);
            }
            throw new IOException("Local relay did not become ready");
        }
        catch { host.Dispose(); throw; }
    }

    public void Dispose()
    {
        _ = StopAsync();
    }

    public Task StopAsync() => _stopping ??= StopCoreAsync();

    async Task StopCoreAsync()
    {
        try
        {
            try { _process.StandardInput.Close(); } catch { }
            using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            try { await _process.WaitForExitAsync(timeout.Token); }
            catch (OperationCanceledException) { if (!_process.HasExited) _process.Kill(); await _process.WaitForExitAsync(); }
            ExitCode = _process.ExitCode;
        }
        finally { _process.Dispose(); }
    }
}
