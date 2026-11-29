using System.Net;
using System.Net.Http.Json;
using System.Security.Cryptography;
using ClipMesh.Windows;
using Org.BouncyCastle.Crypto.Agreement.JPake;

static class PairingChecks
{
    static PairingPayload Payload() => new("ws://127.0.0.1:19876/v1/connect", "desktop-test", "local-test-connection-token",
        Convert.ToBase64String(new byte[32]), Convert.ToBase64String(new byte[32]));

    static (PairMiddle Middle, Org.BouncyCastle.Math.BigInteger Material, JPakeRound3Payload Proof, string Session) Prepare(PairingExchange server, string password)
    {
        var client = new JPakeParticipant("phone-test", password.ToCharArray(), JPakePrimeOrderGroups.NIST_3072);
        var start = server.Begin(PairingWire.Encode(client.CreateRound1PayloadToSend()));
        client.ValidateRound1PayloadReceived(PairingWire.Decode(start.Round));
        var middle = server.Middle(start.Session, PairingWire.Encode(client.CreateRound2PayloadToSend()));
        client.ValidateRound2PayloadReceived(PairingWire.Decode(middle.Round));
        var material = client.CalculateKeyingMaterial();
        var proof = client.CreateRound3PayloadToSend(material);
        return (middle, material, proof, start.Session);
    }

    public static async Task Run(Action<bool, string> check)
    {
        using var server = new PairingExchange("246810", Payload());
        var prepared = Prepare(server, "246810");
        var sealedPayload = server.Finish(prepared.Session, PairingWire.Encode(prepared.Proof), IPAddress.Parse("192.168.8.23"));
        var opened = PairingWire.Open(sealedPayload, prepared.Material, prepared.Session);
        check(opened.Token == Payload().Token && opened.Endpoint == "ws://192.168.8.23:19876/v1/connect", "short-code pairing releases encrypted configuration and fixes loopback address");
        bool replayed = false;
        try { server.Finish(prepared.Session, PairingWire.Encode(prepared.Proof), IPAddress.Loopback); } catch (InvalidOperationException) { replayed = true; }
        check(replayed && server.Consumed, "successful pairing window is single-use");
        bool tampered = false;
        var ciphertext = Convert.FromBase64String(sealedPayload.Ciphertext); ciphertext[0] ^= 1;
        try { PairingWire.Open(sealedPayload with { Ciphertext = Convert.ToBase64String(ciphertext) }, prepared.Material, prepared.Session); }
        catch (CryptographicException) { tampered = true; }
        check(tampered, "pairing configuration authentication rejects tampering");
        using var wrong = new PairingExchange("246810", Payload());
        var bad = Prepare(wrong, "246811");
        bool rejected = false;
        try { wrong.Finish(bad.Session, PairingWire.Encode(bad.Proof), IPAddress.Loopback); } catch { rejected = true; }
        check(rejected && !wrong.Consumed, "wrong six-digit code cannot obtain credentials");
        var clock = DateTimeOffset.UtcNow;
        using var expired = new PairingExchange("246810", Payload(), () => clock);
        clock = clock.AddMinutes(6);
        var guest = new JPakeParticipant("phone-test", "246810".ToCharArray(), JPakePrimeOrderGroups.NIST_3072);
        bool timeout = false;
        try { expired.Begin(PairingWire.Encode(guest.CreateRound1PayloadToSend())); } catch (InvalidOperationException) { timeout = true; }
        check(timeout, "expired five-minute pairing window rejects new exchanges");
        using var attempts = new PairingExchange("246810", Payload());
        var malformed = new PairRound1("phone-test", "bad-value", "0", new[] { "0", "0" }, new[] { "0", "0" });
        for (int i = 0; i < 5; i++) { try { attempts.Begin(malformed); } catch { } }
        bool limited = false;
        try { attempts.Begin(malformed); } catch (InvalidOperationException) { limited = true; }
        check(limited, "pairing window limits all attempts including malformed handshakes");

        await using var host = new PairingHost(Payload(), port: 0, address: IPAddress.Loopback, code: "246810");
        using var http = new HttpClient { BaseAddress = new Uri($"http://127.0.0.1:{host.Port}") };
        var info = await http.GetFromJsonAsync<System.Text.Json.JsonElement>("/pair/info");
        check(info.GetProperty("protocol").GetString() == "clipmesh-jpake-v1" && !info.TryGetProperty("token", out _), "pairing discovery endpoint never reveals credentials");
        using var content = new StringContent(System.Text.Json.JsonSerializer.Serialize(malformed, PairingWire.Json), System.Text.Encoding.UTF8, "application/json");
        using var invalid = await http.PostAsync("/pair/start", content);
        check(invalid.StatusCode == HttpStatusCode.Forbidden, "HTTP pairing rejects malformed proof without crashing listener");
    }

    public static async Task Bridge()
    {
        var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await using var host = new PairingHost(Payload(), port: 0, address: IPAddress.Loopback, code: "246810");
        host.Paired += () => done.TrySetResult();
        Console.WriteLine(host.Port);
        await done.Task.WaitAsync(TimeSpan.FromMinutes(2));
    }
}
