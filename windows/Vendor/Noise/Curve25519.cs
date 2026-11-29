#nullable disable
// Adapted from MIT Noise.NET; see licenses/Noise.NET-LICENSE.
using System;
using System.Security.Cryptography;
using Org.BouncyCastle.Crypto.Parameters;
namespace Noise;
internal sealed class Curve25519 : Dh {
    public int DhLen => 32;
    public KeyPair GenerateKeyPair() => GenerateKeyPair(RandomNumberGenerator.GetBytes(32));
    public KeyPair GenerateKeyPair(ReadOnlySpan<byte> value) {
        if(value.Length!=32) throw new ArgumentException();
        var seed=value.ToArray(); var key=new X25519PrivateKeyParameters(seed,0);
        return new KeyPair(seed,key.GeneratePublicKey().GetEncoded());
    }
    public void Dh(KeyPair key,ReadOnlySpan<byte> publicKey,Span<byte> shared) {
        if(publicKey.Length!=32 || shared.Length!=32)throw new ArgumentException();
        var result=new byte[32];try {
            new X25519PrivateKeyParameters(key.PrivateKey,0).GenerateSecret(new X25519PublicKeyParameters(publicKey.ToArray(),0),result,0);
            if(CryptographicOperations.FixedTimeEquals(result,new byte[32]))throw new CryptographicException("Invalid X25519 shared secret");
            result.CopyTo(shared);
        } finally { CryptographicOperations.ZeroMemory(result); }
    }
}
