using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.Encodings.Web;
using Org.BouncyCastle.Crypto.Modes;
using Org.BouncyCastle.Crypto.Parameters;
using Org.BouncyCastle.Crypto.Signers;

namespace ClipMesh.Windows;

public sealed record ClipEnvelope(string Type, Guid Id, string SourceDeviceId, long CreatedAt, string OrderKey, string Kind, string MimeType, string Ciphertext, string Nonce, string Signature)
{
    public static ClipEnvelope FromPlaintext(string deviceId, string kind, string mimeType, ReadOnlySpan<byte> plaintext, ReadOnlySpan<byte> encryptionKey, ReadOnlySpan<byte> signingSeed, Guid? messageId = null)
    {
        var nonce = RandomNumberGenerator.GetBytes(12);
        var cipher = new Org.BouncyCastle.Crypto.Modes.ChaCha20Poly1305();
        cipher.Init(true, new AeadParameters(new KeyParameter(encryptionKey.ToArray()), 128, nonce));
        var ciphertext = new byte[cipher.GetOutputSize(plaintext.Length)];
        var count = cipher.ProcessBytes(plaintext.ToArray(), 0, plaintext.Length, ciphertext, 0);
        cipher.DoFinal(ciphertext, count);
        var now = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(); var id = messageId ?? Guid.NewGuid();
        var orderKey = $"{now:D13}-{deviceId}-{id:N}";
        var signed = Encoding.UTF8.GetBytes($"clip|{id:D}|{deviceId}|{now}|{orderKey}|{kind}|{mimeType}|{Convert.ToBase64String(nonce)}|{Convert.ToBase64String(ciphertext)}");
        var signature = ClipCrypto.Sign(signingSeed, signed);
        return new("clip", id, deviceId, now, orderKey, kind, mimeType, Convert.ToBase64String(ciphertext), Convert.ToBase64String(nonce), Convert.ToBase64String(signature));
    }
    public string ToJson() => JsonSerializer.Serialize(this, JsonOptions);
    public byte[] ToUtf8Json() => JsonSerializer.SerializeToUtf8Bytes(this, JsonOptions);
    public static ClipEnvelope? Parse(string json) => JsonSerializer.Deserialize<ClipEnvelope>(json, JsonOptions);
    // Wire JSON is never embedded in HTML. Keep base64 '+' bytes unescaped to avoid
    // expanding a 20 MiB image past the shared WebSocket envelope limit.
    internal static readonly JsonSerializerOptions JsonOptions = new(JsonSerializerDefaults.Web)
    {
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };
}

public static class ClipCrypto
{
    public static byte[] Open(ReadOnlySpan<byte> key, ReadOnlySpan<byte> nonce, ReadOnlySpan<byte> ciphertext)
    {
        var cipher = new Org.BouncyCastle.Crypto.Modes.ChaCha20Poly1305();
        cipher.Init(false, new AeadParameters(new KeyParameter(key.ToArray()), 128, nonce.ToArray()));
        var plaintext = new byte[cipher.GetOutputSize(ciphertext.Length)];
        var count = cipher.ProcessBytes(ciphertext.ToArray(), 0, ciphertext.Length, plaintext, 0);
        count += cipher.DoFinal(plaintext, count);
        return plaintext[..count];
    }
    public static bool VerifyEnvelope(ClipEnvelope e,string publicKey)
    {
        try {var canonical=$"{e.Type}|{e.Id:D}|{e.SourceDeviceId}|{e.CreatedAt}|{e.OrderKey}|{e.Kind}|{e.MimeType}|{e.Nonce}|{e.Ciphertext}";
            var verifier=new Ed25519Signer();verifier.Init(false,new Ed25519PublicKeyParameters(Convert.FromBase64String(publicKey),0));
            var bytes=Encoding.UTF8.GetBytes(canonical);verifier.BlockUpdate(bytes,0,bytes.Length);return verifier.VerifySignature(Convert.FromBase64String(e.Signature));
        }catch{return false;}
    }
    public static byte[] Sign(ReadOnlySpan<byte> seed, ReadOnlySpan<byte> message)
    {
        if (seed.Length != 32) throw new ArgumentException("Ed25519 seed must be 32 bytes", nameof(seed));
        var signer = new Ed25519Signer();
        signer.Init(true, new Ed25519PrivateKeyParameters(seed.ToArray(), 0));
        signer.BlockUpdate(message.ToArray(), 0, message.Length);
        return signer.GenerateSignature();
    }
}

public interface IRelayTransport : IAsyncDisposable
{
    Task ConnectAsync(CancellationToken cancellationToken);
    Task SendAsync(ClipEnvelope envelope, CancellationToken cancellationToken);
    IAsyncEnumerable<ClipEnvelope> ReceiveAsync(CancellationToken cancellationToken);
}

public sealed record RelaySettings(string Endpoint, string DeviceId, string Token, string EncryptionKey, string SigningSeed, string SigningPublicKey);
