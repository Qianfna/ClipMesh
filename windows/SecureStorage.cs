using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ClipMesh.Windows;

/// <summary>Authenticated files with a sealed, one-time legacy snapshot. Unknown plaintext is never a decryption fallback.</summary>
public sealed class SecureStorage : IDisposable
{
    static readonly byte[] Magic=new byte[]{67,77,69,83,50,0,255,128,0,26,13,10};
    const int Header=40;
    static readonly ConcurrentDictionary<string,object> Gates=new(StringComparer.OrdinalIgnoreCase);
    static readonly HashSet<string> Essential=new(StringComparer.OrdinalIgnoreCase){"relay.json","desktop-relay.json","history-index.json","outbox-index.json","trusted-peers-v2.json","received-v2.json"};
    readonly string _root,_masterPath;readonly object _gate;readonly byte[] _key;
    readonly HashSet<string> _legacyCache;readonly HashSet<string> _protectedCache;
    sealed class Master {
        public int Version{get;set;}=2;
        public byte[] Key{get;set;}=Array.Empty<byte>();
        public Dictionary<string,string> Legacy{get;set;}=new(StringComparer.OrdinalIgnoreCase);
        public HashSet<string> Protected{get;set;}=new(StringComparer.OrdinalIgnoreCase);
    }
    public SecureStorage(string root)
    {
        _root=Path.GetFullPath(root);Directory.CreateDirectory(_root);_masterPath=Path.Combine(_root,"storage-key.dpapi");_gate=Gates.GetOrAdd(_root,_=>new());
        lock(_gate){
            Master master;
            if(File.Exists(_masterPath))master=Load();
            else{
                if(Directory.EnumerateFiles(_root,"*",new EnumerationOptions{RecurseSubdirectories=true,AttributesToSkip=FileAttributes.ReparsePoint}).Any(IsEncryptedFile))
                    throw new CryptographicException("Encrypted files exist but the storage key is missing");
                master=new Master{Key=RandomNumberGenerator.GetBytes(32)};
                foreach(var path in KnownLegacyFiles()){
                    using var input=File.OpenRead(path);master.Legacy[Relative(path)]=Convert.ToHexString(SHA256.HashData(input));
                }
                Save(master);
            }
            _key=master.Key.ToArray();_legacyCache=new(master.Legacy.Keys,StringComparer.OrdinalIgnoreCase);_protectedCache=new(master.Protected,StringComparer.OrdinalIgnoreCase);CryptographicOperations.ZeroMemory(master.Key);
        }
    }
    IEnumerable<string> KnownLegacyFiles()
    {
        var names=new[]{"history-index.json","outbox-index.json","history.json","outbox.jsonl","relay.json","desktop-relay.json","history-index.json.tmp","outbox-index.json.tmp","relay.json.tmp"};
        foreach(var name in names){var path=Path.Combine(_root,name);if(File.Exists(path))yield return path;}
        var blobs=Path.Combine(_root,"clips");if(Directory.Exists(blobs))foreach(var path in Directory.EnumerateFiles(blobs))
            if(Path.GetExtension(path) is ".blob" or ".tmp" && Path.GetFileNameWithoutExtension(path).Length==64 && Path.GetFileNameWithoutExtension(path).All(Uri.IsHexDigit))yield return path;
    }
    Master Load()
    {
        if(new FileInfo(_masterPath).Length>2*1024*1024)throw new CryptographicException("Invalid storage master record");
        var raw=UserSecret.Unprotect(File.ReadAllBytes(_masterPath));
        try{var value=JsonSerializer.Deserialize<Master>(raw)??throw new CryptographicException("Invalid storage master record");
            if(value.Version!=2||value.Key.Length!=32)throw new CryptographicException("Unsupported storage master record; original data retained");return value;
        }finally{CryptographicOperations.ZeroMemory(raw);}
    }
    void Save(Master value)
    {
        var raw=JsonSerializer.SerializeToUtf8Bytes(value);byte[] sealedRecord;
        try{sealedRecord=UserSecret.Protect(raw);}finally{CryptographicOperations.ZeroMemory(raw);}
        var temp=_masterPath+".update.tmp";
        using(var stream=new FileStream(temp,FileMode.Create,FileAccess.Write,FileShare.None)){stream.Write(sealedRecord);stream.Flush(true);}
        Replace(temp,_masterPath);
    }
    static void Replace(string temporary,string target){for(int attempt=0;;attempt++){try{File.Move(temporary,target,true);return;}catch(Exception error)when(attempt<5&&error is IOException or UnauthorizedAccessException){Thread.Sleep(10*(attempt+1));}}}
    string Relative(string path)
    {
        var full=Path.GetFullPath(path);var relative=Path.GetRelativePath(_root,full);
        if(relative==".."||relative.StartsWith(".."+Path.DirectorySeparatorChar)||Path.IsPathRooted(relative))throw new IOException("Storage path outside profile");
        return relative.Replace('\\','/').ToUpperInvariant();
    }
    byte[] Aad(string path)=>Encoding.UTF8.GetBytes("clipmesh-storage-v2|"+Relative(path));
    void MarkProtected(string path)
    {
        var relative=Relative(path);if(!_legacyCache.Contains(relative)&&(!Essential.Contains(relative)||_protectedCache.Contains(relative)))return;
        lock(_gate){var master=Load();try{
            if(!CryptographicOperations.FixedTimeEquals(master.Key,_key))throw new CryptographicException("Storage key changed while the profile was open");
            bool changed=master.Legacy.Remove(relative);if(Essential.Contains(relative))changed|=master.Protected.Add(relative);
            if(changed)Save(master);_legacyCache.Remove(relative);if(Essential.Contains(relative))_protectedCache.Add(relative);
        }finally{CryptographicOperations.ZeroMemory(master.Key);}}
    }
    void AuthorizeLegacy(string path,byte[] raw)
    {
        var relative=Relative(path);lock(_gate){var master=Load();try{
            if(!CryptographicOperations.FixedTimeEquals(master.Key,_key)||!master.Legacy.TryGetValue(relative,out var expected)||expected!=Convert.ToHexString(SHA256.HashData(raw)))
                throw new CryptographicException("Unrecognized plaintext or modified encrypted header; original retained");
        }finally{CryptographicOperations.ZeroMemory(master.Key);}}
    }
    public bool Exists(string path)
    {
        if(File.Exists(path))return true;var relative=Relative(path);
        lock(_gate){var master=Load();try{if(master.Protected.Contains(relative)||master.Legacy.ContainsKey(relative))throw new CryptographicException("Previously protected file is missing; original profile retained");}finally{CryptographicOperations.ZeroMemory(master.Key);}}
        return false;
    }
    public static bool IsEncryptedFile(string path){using var stream=File.OpenRead(path);Span<byte> header=stackalloc byte[12];return stream.Read(header)==12&&header.SequenceEqual(Magic);}
    public byte[] Read(string path,bool migrate=true)
    {
        _ = Relative(path);
        if(new FileInfo(path).Length>64L*1024*1024)throw new IOException("Local file exceeds protected migration budget; original retained");
        byte[] raw;using(var stream=new FileStream(path,FileMode.Open,FileAccess.Read,FileShare.Read|FileShare.Delete)){if(stream.Length>64L*1024*1024)throw new IOException("Protected file exceeds budget");raw=new byte[(int)stream.Length];stream.ReadExactly(raw);}
        if(raw.AsSpan().StartsWith(Magic)){
            if(raw.Length<Header)throw new CryptographicException("Truncated encrypted file");
            var plain=new byte[raw.Length-Header];using(var aes=new AesGcm(_key,16))aes.Decrypt(raw.AsSpan(12,12),raw.AsSpan(Header),raw.AsSpan(24,16),plain,Aad(path));
            MarkProtected(path);return plain;
        }
        AuthorizeLegacy(path,raw);if(migrate)Write(path,raw);return raw;
    }
    public void Write(string path,ReadOnlySpan<byte> plain)
    {
        var nonce=RandomNumberGenerator.GetBytes(12);var raw=new byte[Header+plain.Length];Magic.CopyTo(raw,0);nonce.CopyTo(raw,12);
        using(var aes=new AesGcm(_key,16))aes.Encrypt(nonce,plain,raw.AsSpan(Header),raw.AsSpan(24,16),Aad(path));
        var temp=path+".sealed-tmp";Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        using(var stream=new FileStream(temp,FileMode.Create,FileAccess.Write,FileShare.None)){stream.Write(raw);stream.Flush(true);}
        Replace(temp,path);MarkProtected(path);
    }
    public string Fingerprint(ReadOnlySpan<byte> bytes)=>Convert.ToHexString(HMACSHA256.HashData(_key,bytes));
    public T? ReadJson<T>(string path){var bytes=Read(path,false);var value=JsonSerializer.Deserialize<T>(bytes);if(!IsEncryptedFile(path))Write(path,bytes);return value;}
    public void WriteJson<T>(string path,T value)=>Write(path,JsonSerializer.SerializeToUtf8Bytes(value));
    public void Dispose()=>CryptographicOperations.ZeroMemory(_key);
}
