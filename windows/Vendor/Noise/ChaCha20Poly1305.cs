#nullable disable
// Adapted from MIT Noise.NET; see licenses/Noise.NET-LICENSE.
using System;
using System.Buffers.Binary;
using System.Security.Cryptography;
using Org.BouncyCastle.Crypto.Parameters;
namespace Noise;
internal sealed class ChaCha20Poly1305 : Cipher {
    static int Apply(bool encrypt,ReadOnlySpan<byte> k,ulong n,ReadOnlySpan<byte> ad,ReadOnlySpan<byte> input,Span<byte> output) {
        if(k.Length!=32)throw new ArgumentException();
        var nonce=new byte[12];BinaryPrimitives.WriteUInt64LittleEndian(nonce.AsSpan(4),n);
        var cipher=new Org.BouncyCastle.Crypto.Modes.ChaCha20Poly1305();
        cipher.Init(encrypt,new AeadParameters(new KeyParameter(k.ToArray()),128,nonce,ad.ToArray()));
        var result=new byte[cipher.GetOutputSize(input.Length)];var source=input.ToArray();
        try { var size=cipher.ProcessBytes(source,0,source.Length,result,0);size+=cipher.DoFinal(result,size);result.AsSpan(0,size).CopyTo(output);return size; }
        catch(Org.BouncyCastle.Crypto.InvalidCipherTextException error){throw new CryptographicException("Noise authentication failed",error);}
        finally {CryptographicOperations.ZeroMemory(source);CryptographicOperations.ZeroMemory(result);}
    }
    public int Encrypt(ReadOnlySpan<byte> k,ulong n,ReadOnlySpan<byte> ad,ReadOnlySpan<byte> plaintext,Span<byte> ciphertext)=>Apply(true,k,n,ad,plaintext,ciphertext);
    public int Decrypt(ReadOnlySpan<byte> k,ulong n,ReadOnlySpan<byte> ad,ReadOnlySpan<byte> ciphertext,Span<byte> plaintext)=>Apply(false,k,n,ad,ciphertext,plaintext);
}
