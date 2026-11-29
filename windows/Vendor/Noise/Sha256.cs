#nullable disable
// Adapted from MIT Noise.NET; see licenses/Noise.NET-LICENSE.
using System;
using System.Security.Cryptography;
namespace Noise;
internal sealed class Sha256 : Hash {
    readonly IncrementalHash hash=IncrementalHash.CreateHash(HashAlgorithmName.SHA256);
    public int HashLen=>32;public int BlockLen=>64;
    public void AppendData(ReadOnlySpan<byte> value)=>hash.AppendData(value);
    public void GetHashAndReset(Span<byte> value){if(!hash.TryGetHashAndReset(value,out var length)||length!=32)throw new CryptographicException();}
    public void Dispose()=>hash.Dispose();
}
