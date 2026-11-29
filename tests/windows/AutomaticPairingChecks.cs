using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Net.Http.Json;
using ClipMesh.Windows;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Security;

static class AutomaticPairingChecks
{
    public static async Task Run(Action<bool, string> check)
    {
        var payload = new PairingPayload("ws://127.0.0.1:19876/v1/connect", "desktop-test", "test-only-token", Convert.ToBase64String(new byte[32]), "test-public");
        var privateKey = new X25519PrivateKeyParameters(new SecureRandom()); var publicKey = privateKey.GeneratePublicKey().GetEncoded();
        AutoPairApproval? prompt = null;
        using var server = new AutomaticPairing(payload, request => { prompt = request; return Task.FromResult(true); });
        var start = server.Begin(new(Convert.ToBase64String(publicKey), "Android test"));
        var shared = new byte[32]; privateKey.GenerateSecret(new X25519PublicKeyParameters(Convert.FromBase64String(start.PublicKey), 0), shared, 0);
        var info = Encoding.UTF8.GetBytes("clipmesh-auto-v1|" + start.Session).Concat(publicKey).Concat(Convert.FromBase64String(start.PublicKey)).ToArray();
        var key = HKDF.DeriveKey(HashAlgorithmName.SHA256, shared, 32, SHA256.HashData(info), info);
        var verification = (System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(SHA256.HashData(key.Concat(info).ToArray())) % 1000000).ToString("D6");
        var sealedData = await server.FinishAsync(start.Session, IPAddress.Parse("192.168.1.9"), CancellationToken.None);
        var plaintext = new byte[Convert.FromBase64String(sealedData.Ciphertext).Length];
        using (var aes = new AesGcm(key, 16)) aes.Decrypt(Convert.FromBase64String(sealedData.Nonce), Convert.FromBase64String(sealedData.Ciphertext), Convert.FromBase64String(sealedData.Tag), plaintext, Encoding.UTF8.GetBytes(start.Session));
        var actual = System.Text.Json.JsonSerializer.Deserialize<PairingPayload>(plaintext, PairingWire.Json)!;
        check(prompt?.Verification == verification && actual.Token == payload.Token, "automatic pairing independently agrees verification number and encrypts approved credentials");
        check(actual.Endpoint == "ws://192.168.1.9:19876/v1/connect", "automatic pairing repairs the desktop loopback address for the phone");
        bool replay = false;
        try { await server.FinishAsync(start.Session, IPAddress.Loopback, CancellationToken.None); } catch (InvalidOperationException) { replay = true; }
        check(replay, "automatic approval session is single-use");
        using var denied = new AutomaticPairing(payload, _ => Task.FromResult(false));
        var deniedStart = denied.Begin(new(Convert.ToBase64String(publicKey), "phone"));
        bool refused = false;
        try { await denied.FinishAsync(deniedStart.Session, IPAddress.Loopback, CancellationToken.None); } catch (InvalidOperationException) { refused = true; }
        check(refused && !denied.Consumed, "rejecting desktop approval never releases connection credentials");
        bool invalid = false;
        try { denied.Begin(new(Convert.ToBase64String(new byte[1]), "phone")); } catch (ArgumentException) { invalid = true; }
        check(invalid, "automatic pairing rejects malformed device public keys");
    }

    public static async Task Bridge()
    {
        var payload = new PairingPayload("ws://127.0.0.1:19876/v1/connect", "desktop-test", "local-test-connection-token", Convert.ToBase64String(new byte[32]), Convert.ToBase64String(new byte[32]));
        var done = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        await using var server = new PairingHost(payload, 0, IPAddress.Loopback, "246810", _ => Task.FromResult(true));
        server.Paired += () => done.TrySetResult();
        Console.WriteLine(server.Port); await done.Task.WaitAsync(TimeSpan.FromMinutes(2));
    }

    public static async Task UiClient(string address)
    {
        try
        {
            using var http = new HttpClient { BaseAddress = new Uri(address), Timeout = TimeSpan.FromSeconds(30) };
            async Task<T> Post<T>(string path, object body)
            {
                using var content = new StringContent(System.Text.Json.JsonSerializer.Serialize(body, PairingWire.Json), Encoding.UTF8, "application/json");
                using var response = await http.PostAsync(path, content);
                response.EnsureSuccessStatusCode();
                return (await response.Content.ReadFromJsonAsync<T>(PairingWire.Json))!;
            }
            var privateKey = new X25519PrivateKeyParameters(new SecureRandom());
            var publicKey = privateKey.GeneratePublicKey().GetEncoded();
            var begin = await Post<AutoPairStart>("/auto/start", new AutoPairRequest(Convert.ToBase64String(publicKey), "ClipMesh UI test phone"));
            var serverPublic = Convert.FromBase64String(begin.PublicKey); var secret = new byte[32];
            privateKey.GenerateSecret(new X25519PublicKeyParameters(serverPublic, 0), secret, 0);
            var info = Encoding.UTF8.GetBytes("clipmesh-auto-v1|" + begin.Session).Concat(publicKey).Concat(serverPublic).ToArray();
            var key = HKDF.DeriveKey(HashAlgorithmName.SHA256, secret, 32, SHA256.HashData(info), info);
            var sealedData = await Post<PairSealed>("/auto/finish/" + begin.Session, new { });
            var cipher = Convert.FromBase64String(sealedData.Ciphertext); var plain = new byte[cipher.Length];
            using var aes = new AesGcm(key, 16);
            aes.Decrypt(Convert.FromBase64String(sealedData.Nonce), cipher, Convert.FromBase64String(sealedData.Tag), plain, Encoding.UTF8.GetBytes(begin.Session));
            var payload = System.Text.Json.JsonSerializer.Deserialize<PairingPayload>(plain, PairingWire.Json)!;
            if (string.IsNullOrWhiteSpace(payload.Token)) throw new Exception("Empty test payload");
            CryptographicOperations.ZeroMemory(plain); CryptographicOperations.ZeroMemory(key); CryptographicOperations.ZeroMemory(secret);
            Console.WriteLine("Native automatic confirmation exchange: PASS");
        }
        catch { Console.Error.WriteLine("Native automatic confirmation exchange: FAILED"); Environment.ExitCode = 1; }
    }
}
