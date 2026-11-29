using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Security;

namespace ClipMesh.Windows;

public sealed record AutoPairStart(string Session, string PublicKey, string Verification);
public sealed record AutoPairRequest(string PublicKey, string Name);
public sealed record AutoPairApproval(string Name, string Verification);

public sealed class AutomaticPairing : IDisposable
{
    readonly PairingPayload _payload;
    readonly Func<AutoPairApproval, Task<bool>> _approve;
    readonly Dictionary<string, (byte[] Key, string Verify, string Name, DateTimeOffset Expires)> _sessions = new();
    readonly DateTimeOffset _expires = DateTimeOffset.UtcNow.AddMinutes(5);
    int _attempts;
    public bool Consumed { get; private set; }
    public AutomaticPairing(PairingPayload payload, Func<AutoPairApproval, Task<bool>> approve) { _payload = payload; _approve = approve; }

    public AutoPairStart Begin(AutoPairRequest request)
    {
        if (Consumed || DateTimeOffset.UtcNow >= _expires || ++_attempts > 5) throw new InvalidOperationException();
        var publicBytes = Convert.FromBase64String(request.PublicKey);
        if (publicBytes.Length != 32) throw new ArgumentException();
        var privateKey = new X25519PrivateKeyParameters(new SecureRandom());
        var ownPublic = privateKey.GeneratePublicKey().GetEncoded(); var secret = new byte[32];
        privateKey.GenerateSecret(new X25519PublicKeyParameters(publicBytes, 0), secret, 0);
        var session = Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
        var info = Encoding.UTF8.GetBytes("clipmesh-auto-v1|" + session).Concat(publicBytes).Concat(ownPublic).ToArray();
        var key = HKDF.DeriveKey(HashAlgorithmName.SHA256, secret, 32, SHA256.HashData(info), info);
        CryptographicOperations.ZeroMemory(secret);
        var check = SHA256.HashData(key.Concat(info).ToArray());
        var verification = (System.Buffers.Binary.BinaryPrimitives.ReadUInt32BigEndian(check) % 1000000).ToString("D6");
        var name = new string((request.Name ?? "手机").Where(x => !char.IsControl(x)).Take(48).ToArray());
        _sessions[session] = (key, verification, name, DateTimeOffset.UtcNow.AddSeconds(90));
        return new(session, Convert.ToBase64String(ownPublic), verification);
    }

    public async Task<PairSealed> FinishAsync(string id, IPAddress address, CancellationToken cancellationToken)
    {
        if (Consumed || !_sessions.Remove(id, out var session) || session.Expires <= DateTimeOffset.UtcNow || DateTimeOffset.UtcNow >= _expires)
            throw new InvalidOperationException();
        try
        {
            var approved = await _approve(new(session.Name, session.Verify)).WaitAsync(TimeSpan.FromSeconds(80), cancellationToken);
            if (!approved || cancellationToken.IsCancellationRequested || DateTimeOffset.UtcNow >= session.Expires) throw new InvalidOperationException();
            var uri = new Uri(_payload.Endpoint);
            var payload = uri.IsLoopback ? _payload with { Endpoint = new UriBuilder(uri) { Host = address.ToString() }.Uri.ToString() } : _payload;
            var nonce = RandomNumberGenerator.GetBytes(12); var salt = RandomNumberGenerator.GetBytes(32);
            var plain = JsonSerializer.SerializeToUtf8Bytes(payload, PairingWire.Json); var ciphertext = new byte[plain.Length]; var tag = new byte[16];
            using var aes = new AesGcm(session.Key, 16);
            aes.Encrypt(nonce, plain, ciphertext, tag, Encoding.UTF8.GetBytes(id));
            CryptographicOperations.ZeroMemory(plain); Consumed = true;
            return new(Convert.ToBase64String(salt), Convert.ToBase64String(nonce), Convert.ToBase64String(ciphertext), Convert.ToBase64String(tag));
        }
        finally { CryptographicOperations.ZeroMemory(session.Key); }
    }
    public void Dispose() { Consumed = true; foreach (var session in _sessions.Values) CryptographicOperations.ZeroMemory(session.Key); _sessions.Clear(); }
}
