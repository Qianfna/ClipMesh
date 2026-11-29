using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using Org.BouncyCastle.Crypto.Agreement.JPake;
using BigInteger = Org.BouncyCastle.Math.BigInteger;

namespace ClipMesh.Windows;

public sealed record PairRound1(string Id, string X1, string X2, string[] Proof1, string[] Proof2);
public sealed record PairRound2(string Id, string Value, string[] Proof);
public sealed record PairRound3(string Id, string Tag);
public sealed record PairStart(string Session, PairRound1 Round);
public sealed record PairMiddle(PairRound2 Round, PairRound3 Confirmation);
public sealed record PairSealed(string Salt, string Nonce, string Ciphertext, string Tag);

public static class PairingWire
{
    public static readonly JsonSerializerOptions Json = new(JsonSerializerDefaults.Web);
    public static PairRound1 Encode(JPakeRound1Payload p) => new(p.ParticipantId, p.Gx1.ToString(16), p.Gx2.ToString(16),
        p.KnowledgeProofForX1.Select(x => x.ToString(16)).ToArray(), p.KnowledgeProofForX2.Select(x => x.ToString(16)).ToArray());
    public static PairRound2 Encode(JPakeRound2Payload p) => new(p.ParticipantId, p.A.ToString(16), p.KnowledgeProofForX2s.Select(x => x.ToString(16)).ToArray());
    public static PairRound3 Encode(JPakeRound3Payload p) => new(p.ParticipantId, p.MacTag.ToString(16));
    public static JPakeRound1Payload Decode(PairRound1 p) => new(Id(p.Id), Number(p.X1), Number(p.X2), Proof(p.Proof1), Proof(p.Proof2));
    public static JPakeRound2Payload Decode(PairRound2 p) => new(Id(p.Id), Number(p.Value), Proof(p.Proof));
    public static JPakeRound3Payload Decode(PairRound3 p) => new(Id(p.Id), Number(p.Tag, signed: true));
    static string Id(string id) => id is { Length: > 0 and <= 96 } && id.All(x => char.IsAsciiLetterOrDigit(x) || x == '-')
        ? id : throw new ArgumentException("Invalid participant identifier");
    static BigInteger Number(string value, bool signed = false)
    {
        if (string.IsNullOrEmpty(value) || value.Length > 780) throw new ArgumentException("Invalid proof size");
        var digits = signed && value[0] == '-' ? value[1..] : value;
        if (digits.Length == 0 || !digits.All(Uri.IsHexDigit)) throw new ArgumentException("Invalid proof value");
        return new BigInteger(value, 16);
    }
    static BigInteger[] Proof(string[] proof) => proof is { Length: 2 }
        ? proof.Select(x => Number(x)).ToArray() : throw new ArgumentException("Invalid proof");
    public static byte[] DeriveKey(BigInteger material, byte[] salt, string session) =>
        HKDF.DeriveKey(HashAlgorithmName.SHA256, material.ToByteArrayUnsigned(), 32, salt, Encoding.UTF8.GetBytes("clipmesh-pair-v1|" + session));
    public static PairingPayload Open(PairSealed envelope, BigInteger material, string session)
    {
        var key = DeriveKey(material, Convert.FromBase64String(envelope.Salt), session);
        try
        {
            var cipher = Convert.FromBase64String(envelope.Ciphertext);
            var plain = new byte[cipher.Length];
            using var aes = new AesGcm(key, 16);
            aes.Decrypt(Convert.FromBase64String(envelope.Nonce), cipher, Convert.FromBase64String(envelope.Tag), plain, Encoding.UTF8.GetBytes(session));
            return JsonSerializer.Deserialize<PairingPayload>(plain, Json) ?? throw new JsonException();
        }
        finally { CryptographicOperations.ZeroMemory(key); }
    }
}

// J-PAKE performs password authentication and mutual key confirmation before any
// connection credentials leave the computer. Each session and pairing window is single-use.
public sealed class PairingExchange : IDisposable
{
    sealed class Session(JPakeParticipant participant, DateTimeOffset expires)
    {
        public readonly JPakeParticipant Participant = participant;
        public readonly DateTimeOffset Expires = expires;
        public BigInteger? Material;
        public int Round = 1;
    }
    readonly Dictionary<string, Session> _sessions = new();
    readonly PairingPayload _payload;
    readonly char[] _password;
    readonly Func<DateTimeOffset> _clock;
    readonly DateTimeOffset _expires;
    int _attempts;
    bool _consumed;
    public bool Consumed => _consumed;

    public PairingExchange(string code, PairingPayload payload, Func<DateTimeOffset>? clock = null)
    {
        if (code.Length != 6 || !code.All(char.IsAsciiDigit)) throw new ArgumentException("Pairing code must have six digits");
        _payload = payload; _password = code.ToCharArray(); _clock = clock ?? (() => DateTimeOffset.UtcNow);
        _expires = _clock().AddMinutes(5);
    }

    void CheckWindow()
    {
        if (_consumed || _clock() >= _expires) throw new InvalidOperationException("Pairing window closed");
    }

    public PairStart Begin(PairRound1 incoming)
    {
        CheckWindow();
        if (++_attempts > 5) throw new InvalidOperationException("Pairing attempt limit reached");
        foreach (var stale in _sessions.Where(x => x.Value.Expires <= _clock()).Select(x => x.Key).ToArray()) _sessions.Remove(stale);
        var participant = new JPakeParticipant("desktop-" + Guid.NewGuid().ToString("N"), _password, JPakePrimeOrderGroups.NIST_3072);
        var outgoing = participant.CreateRound1PayloadToSend();
        participant.ValidateRound1PayloadReceived(PairingWire.Decode(incoming));
        var id = Convert.ToHexString(RandomNumberGenerator.GetBytes(16)).ToLowerInvariant();
        _sessions[id] = new Session(participant, _clock().AddMinutes(2));
        return new(id, PairingWire.Encode(outgoing));
    }

    Session Get(string id, int round)
    {
        CheckWindow();
        if (!_sessions.TryGetValue(id, out var session) || session.Expires <= _clock() || session.Round != round)
            throw new InvalidOperationException("Pairing session expired or replayed");
        return session;
    }

    public PairMiddle Middle(string id, PairRound2 incoming)
    {
        var session = Get(id, 1);
        try
        {
            var outgoing = session.Participant.CreateRound2PayloadToSend();
            session.Participant.ValidateRound2PayloadReceived(PairingWire.Decode(incoming));
            session.Material = session.Participant.CalculateKeyingMaterial();
            session.Round = 2;
            return new(PairingWire.Encode(outgoing), PairingWire.Encode(session.Participant.CreateRound3PayloadToSend(session.Material)));
        }
        catch { _sessions.Remove(id); throw; }
    }

    public PairSealed Finish(string id, PairRound3 incoming, IPAddress localAddress)
    {
        var session = Get(id, 2);
        try
        {
            session.Participant.ValidateRound3PayloadReceived(PairingWire.Decode(incoming), session.Material!);
            var uri = new Uri(_payload.Endpoint);
            var payload = uri.IsLoopback ? _payload with { Endpoint = new UriBuilder(uri) { Host = localAddress.ToString() }.Uri.ToString() } : _payload;
            var salt = RandomNumberGenerator.GetBytes(32);
            var nonce = RandomNumberGenerator.GetBytes(12);
            var key = PairingWire.DeriveKey(session.Material!, salt, id);
            try
            {
                var plain = JsonSerializer.SerializeToUtf8Bytes(payload, PairingWire.Json);
                var cipher = new byte[plain.Length]; var tag = new byte[16];
                using var aes = new AesGcm(key, 16);
                aes.Encrypt(nonce, plain, cipher, tag, Encoding.UTF8.GetBytes(id));
                CryptographicOperations.ZeroMemory(plain);
                _consumed = true; _sessions.Clear(); Array.Clear(_password);
                return new(Convert.ToBase64String(salt), Convert.ToBase64String(nonce), Convert.ToBase64String(cipher), Convert.ToBase64String(tag));
            }
            finally { CryptographicOperations.ZeroMemory(key); }
        }
        catch { _sessions.Remove(id); throw; }
    }

    public void Dispose() { _consumed = true; _sessions.Clear(); Array.Clear(_password); }
}
