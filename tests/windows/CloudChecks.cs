using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using ClipMesh.Windows;

internal static class CloudChecks
{
    public static async Task OfflineLogout(Action<bool,string> check, string root)
    {
        Directory.CreateDirectory(root);
        var key=Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
        var lan=new RelaySettings("ws://127.0.0.1:8787/v1/connect","synthetic-device","synthetic-token",key,key,"");
        using var cloud=new CloudRelay(root,lan,authorizeEndpoint:_=>false);
        typeof(CloudRelay).GetProperty(nameof(CloudRelay.Session))!.SetValue(cloud,
            new CloudSession("https://unapproved.example","synthetic-user","synthetic-session"));
        var file=Path.Combine(root,"cloud-session.bin");File.WriteAllText(file,"synthetic session marker only");
        var revoked=await cloud.Logout();
        check(!revoked && cloud.Session is null && !cloud.Connected,"failed remote logout still stops local session");
        check(!File.Exists(file),"failed remote logout removes local token file");
    }
    public static async Task Live(string endpoint, string invitationFile)
    {
        var root = Path.Combine(Environment.CurrentDirectory, "build", "cloud-live-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(root);
        var key = RandomNumberGenerator.GetBytes(32); var password = Convert.ToBase64String(RandomNumberGenerator.GetBytes(32));
        var username = "qa-" + Guid.NewGuid().ToString("N")[..12];
        RelaySettings Identity(string id) => new("ws://127.0.0.1:8787/v1/connect", id, "synthetic-lan-token-only", Convert.ToBase64String(key), Convert.ToBase64String(RandomNumberGenerator.GetBytes(32)), "");
        var desktopRoot = Path.Combine(root, "desktop"); var phoneRoot = Path.Combine(root, "phone"); Directory.CreateDirectory(desktopRoot); Directory.CreateDirectory(phoneRoot);
        var desktopLan = Identity("desktop"); var phoneLan = Identity("phone");
        File.WriteAllText(Path.Combine(phoneRoot,"relay.json"), JsonSerializer.Serialize(phoneLan));
        using var desktop = new CloudRelay(desktopRoot, desktopLan); using var phone = new CloudRelay(phoneRoot, phoneLan);
        async Task Wait(Func<bool> condition) { using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(45)); while (!condition()) await Task.Delay(200,timeout.Token); }
        void Check(bool value, string label) { if (!value) throw new Exception(label); Console.WriteLine("PASS " + label); }
        try
        {
            await desktop.Register(endpoint, username, password, File.ReadAllText(invitationFile).Trim());
            await desktop.Login(endpoint,username,password); await phone.Login(endpoint,username,password);
            var devices = await desktop.Devices(); var target = devices.Single(d=>d.DeviceId=="phone");
            Check(!target.Approved,"live new device waits for existing-device approval");
            await desktop.Approve(target); await Wait(()=>desktop.Connected&&phone.Connected);
            var received = new TaskCompletionSource<ClipEnvelope>(TaskCreationOptions.RunContinuationsAsynchronously);
            phone.Deliver = e => { ClipCrypto.Open(phone.Key,Convert.FromBase64String(e.Nonce),Convert.FromBase64String(e.Ciphertext)); received.TrySetResult(e);return Task.FromResult(true); };
            var item = new StoredClip(Guid.NewGuid(),"text","text/plain","synthetic",20,DateTimeOffset.UtcNow,"synthetic cloud acceptance");
            var payload = Encoding.UTF8.GetBytes("ClipMesh 云端合成验收文本");
            Check(await desktop.Send(item,payload,CancellationToken.None),"live WSS forwarding acknowledgement");
            var envelope = await received.Task.WaitAsync(TimeSpan.FromSeconds(30));
            Check(ClipCrypto.Open(phone.Key,Convert.FromBase64String(envelope.Nonce),Convert.FromBase64String(envelope.Ciphertext)).SequenceEqual(payload),"live native client signature verification and end-to-end UTF-8 decryption");
            var reversed = new TaskCompletionSource<bool>(TaskCreationOptions.RunContinuationsAsynchronously);
            var image=Convert.FromBase64String("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a5XcAAAAASUVORK5CYII=");
            desktop.Deliver = e => { var plain=ClipCrypto.Open(desktop.Key,Convert.FromBase64String(e.Nonce),Convert.FromBase64String(e.Ciphertext));reversed.TrySetResult(e.Kind=="image"&&plain.SequenceEqual(image));return Task.FromResult(true); };
            Check(await phone.Send(item with { Id=Guid.NewGuid(),Kind="image",MimeType="image/png" },image,CancellationToken.None) && await reversed.Task.WaitAsync(TimeSpan.FromSeconds(20)),"live reverse image envelope and receiver-signed acknowledgement");
            phone.Stop(); await Task.Delay(500);
            var offlineItem=item with { Id = Guid.NewGuid() };
            Check(!await desktop.Send(offlineItem,payload,CancellationToken.None),"live offline target is not acknowledged as delivered");
            phone.Start(); await Wait(()=>phone.Connected); await Task.Delay(300);
            Check(await desktop.Send(offlineItem,payload,CancellationToken.None),"live reconnect retries the same pending message successfully");
            bool rejected=false;try{await desktop.Revoke(target,"incorrect-test-password");}catch{rejected=true;}
            Check(rejected,"live wrong password cannot kick a device");
            await desktop.Revoke(target,password); await Wait(()=>!phone.Connected);
            rejected=false;try{await phone.Devices();}catch{rejected=true;}
            Check(rejected,"live revoked session cannot access cloud API");
            Check(File.ReadAllText(Path.Combine(phoneRoot,"relay.json"))==JsonSerializer.Serialize(phoneLan),"live cloud revocation leaves LAN pairing unchanged");
            using (var client = new System.Net.Http.HttpClient()) {
                var body = JsonSerializer.Serialize(new { password });
                using var request = new System.Net.Http.HttpRequestMessage(System.Net.Http.HttpMethod.Post, endpoint.TrimEnd('/') + "/cloud/v1/invites");
                request.Content = new System.Net.Http.StringContent(body,Encoding.UTF8,"application/json");
                request.Headers.Authorization = new System.Net.Http.Headers.AuthenticationHeaderValue("Bearer",desktop.Session!.Token);
                var canonical = "clipmesh-cloud-request|POST|/cloud/v1/invites|"+desktop.Session.Token+"|"+Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(body))).ToLowerInvariant();
                request.Headers.Add("X-ClipMesh-Proof",Convert.ToBase64String(ClipCrypto.Sign(Convert.FromBase64String(desktopLan.SigningSeed),Encoding.UTF8.GetBytes(canonical))));
                using var response=await client.SendAsync(request);
                Check(response.StatusCode==System.Net.HttpStatusCode.Forbidden,"live ordinary account cannot create invitations even with a valid password and device proof");
            }
            await desktop.Logout();
        }
        finally {
            if (desktop.Session is not null) try { await desktop.Logout(); } catch { }
            desktop.Stop();phone.Stop();if(Path.GetFullPath(root).StartsWith(Path.GetFullPath(Path.Combine(Environment.CurrentDirectory,"build"))+Path.DirectorySeparatorChar,StringComparison.OrdinalIgnoreCase))Directory.Delete(root,true);
        }
    }
}
