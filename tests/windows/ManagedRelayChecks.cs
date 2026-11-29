using System.Net;
using System.Net.Http.Json;
using System.Net.WebSockets;
using System.Text.Json;
using ClipMesh.Windows;

static class ManagedRelayChecks
{
    public static async Task Run(Action<bool, string> check, string directory)
    {
        var executable = Path.Combine(Environment.CurrentDirectory, "build", "qa", "security-060", "clipmesh-relay.exe");
        if (!File.Exists(executable)) throw new FileNotFoundException("Build bundled relay before running lifecycle checks", executable);
        Directory.CreateDirectory(directory);
        RelaySettings settings;
        int? exitCode;
        using (var relay = await ManagedRelayHost.CreateAsync(directory, CancellationToken.None, executable))
        {
            settings = relay.Settings;
            using var socket = new ClientWebSocket();
            var endpoint = new UriBuilder(settings.Endpoint) { Query = $"device_id={settings.DeviceId}&token={settings.Token}&signing_public_key={Uri.EscapeDataString(settings.SigningPublicKey)}" }.Uri;
            await socket.ConnectAsync(endpoint, CancellationToken.None);
            check(socket.State == WebSocketState.Open, "fresh desktop installs create a working relay without account or manual keys");
            using var http = new HttpClient();
            using var request = new HttpRequestMessage(HttpMethod.Get, new UriBuilder(settings.Endpoint) { Scheme = "http", Path = "/v1/devices", Query = "" }.Uri);
            request.Headers.Authorization = new("Bearer", settings.Token);
            using var response = await http.SendAsync(request);
            var devices = await response.Content.ReadFromJsonAsync<string[]>();
            check(response.IsSuccessStatusCode && devices?.Contains(settings.DeviceId) == true, "desktop bootstrap registers an isolated account token through its private pipe");
            socket.Abort();
            await relay.StopAsync();
            exitCode = relay.ExitCode;
        }
        check(exitCode == 0, "desktop relay process exits normally after its owner releases stdin");
        using var restarted = await ManagedRelayHost.ResumeAsync(directory, settings, CancellationToken.None, executable);
        check(restarted.Settings.Token == settings.Token && restarted.Settings.EncryptionKey == settings.EncryptionKey,
            "desktop restart preserves paired credentials and endpoint");
        await restarted.StopAsync();
    }
}
