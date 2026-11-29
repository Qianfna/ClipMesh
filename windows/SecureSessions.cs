using System.Collections.Concurrent;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace ClipMesh.Windows;

public sealed record SecureClip(string Id,string Source,string Kind,string MimeType,long CreatedAt,byte[] Payload);
public sealed record PeerPin(string PublicKey,bool Blocked=false);

/// <summary>Persistent, encrypted identity pins and application-message replay journal.</summary>
public sealed class PeerTrust
{
    readonly SecureStorage _storage;readonly string _file;readonly object _gate=new();
    readonly Dictionary<string,PeerPin> _pins;
    public Func<string,string,bool>? ApproveUnknown { get; set; }
    public PeerTrust(string root){_storage=new SecureStorage(root);_file=Path.Combine(root,"trusted-peers-v2.json");_pins=_storage.Exists(_file)?_storage.ReadJson<Dictionary<string,PeerPin>>(_file)??new():new();}
    public IReadOnlyDictionary<string,PeerPin> Pins {get{lock(_gate)return new Dictionary<string,PeerPin>(_pins);}}
    public bool Accept(string id,string key)
    {
        lock(_gate){if(_pins.TryGetValue(id,out var pin))return !pin.Blocked&&pin.PublicKey==key;
            if(_pins.Count>=16 || ApproveUnknown?.Invoke(id,Fingerprint(key))!=true)return false;
            _pins[id]=new(key);Save();return true;}
    }
    public void Pin(string id,string key){lock(_gate){if(_pins.TryGetValue(id,out var old)&&old.PublicKey!=key)throw new CryptographicException("Peer identity changed");_pins[id]=new(key);Save();}}
    public void Block(string id){lock(_gate){if(_pins.TryGetValue(id,out var p)){_pins[id]=p with{Blocked=true};Save();}}}
    public bool Allowed(string id,string key){lock(_gate)return _pins.TryGetValue(id,out var p)&&!p.Blocked&&p.PublicKey==key;}
    public static string Fingerprint(string key)=>Convert.ToHexString(SHA256.HashData(Convert.FromBase64String(key)))[..12];
    void Save()=>_storage.WriteJson(_file,_pins);
}

/// <summary>Noise XX transport, message-key rekeying, bounded reassembly, explicit peer pins. No legacy fallback.</summary>
public sealed class SecureSessions : IDisposable
{
    public const string Mime="application/x-clipmesh-v2";
    public const int ChunkSize=24*1024;
    readonly object _gate=new();readonly string _own,_public,_route;readonly byte[] _seed,_wireKey;
    readonly PeerTrust _trust;readonly Func<SecureClip,bool> _deliver;readonly Func<string,string,bool>? _authorize;
    readonly SecureStorage _storage;readonly string _replayPath;readonly HashSet<string> _received;
    readonly Dictionary<string,Session> _sessions=new();readonly Queue<(ClipEnvelope Envelope,bool Data)> _out=new();int _dataPending;
    readonly Dictionary<string,HashSet<string>> _targets=new();readonly Dictionary<string,HashSet<string>> _delivered=new();
    readonly Dictionary<string,DateTimeOffset> _attempts=new();
    readonly Dictionary<string,(string Epoch,long At)> _epochs=new();string _instance=Guid.NewGuid().ToString("N");bool _disposed;
    public event Action? WireAvailable;public event Action<string>? Delivered;public event Action? Ready;
    public event Action<string>? Status;
    sealed class Session : IDisposable {
        public string Peer="",Public="",Id="";public bool Initiator,Ready;public int Stage;public long Tx,Rx;
        public DateTimeOffset Created=DateTimeOffset.UtcNow;public Noise.HandshakeState? Handshake;public Noise.Transport? Transport;
        public string? Incoming;public MemoryStream? Buffer;public int NextChunk,Chunks;public string Kind="",Mime="";public long At,Length;
        public string? InFlight;public DateTimeOffset SentAt;
        public void Dispose(){if(Buffer is not null&&Buffer.TryGetBuffer(out var bytes))CryptographicOperations.ZeroMemory(bytes.AsSpan());Handshake?.Dispose();Handshake=null;Transport?.Dispose();Transport=null;Buffer?.Dispose();Buffer=null;}
    }
    public SecureSessions(string root,string own,byte[] groupKey,byte[] seed,string route,PeerTrust trust,
        Func<SecureClip,bool> deliver,Func<string,string,bool>? authorize=null)
    {
        _own=own;_seed=seed.ToArray();_route=route;_trust=trust;_deliver=deliver;_authorize=authorize;
        _public=Convert.ToBase64String(new Org.BouncyCastle.Crypto.Parameters.Ed25519PrivateKeyParameters(seed,0).GeneratePublicKey().GetEncoded());
        _wireKey=SHA256.HashData(Encoding.UTF8.GetBytes("clipmesh-wire-v2|").Concat(groupKey).ToArray());
        _storage=new SecureStorage(root);_replayPath=Path.Combine(root,"received-v2.json");
        _received=_storage.Exists(_replayPath)?(_storage.ReadJson<HashSet<string>>(_replayPath)??new()):new();
    }
    public string PublicKey=>_public;
    public bool HasReadyPeers {get{lock(_gate)return _sessions.Values.Any(s=>s.Ready&&_trust.Allowed(s.Peer,s.Public)&&(_authorize is null||_authorize(s.Peer,s.Public)));}}
#if CLIPMESH_SECURITY_TEST
    public object FixtureSnapshot(){lock(_gate)return new{sessions=_sessions.Values.Select(s=>new{peer=s.Peer,stage=s.Stage,ready=s.Ready,tx=s.Tx,rx=s.Rx}).ToArray(),queued=_out.Count};}
#endif
    public bool TryDequeue(out ClipEnvelope? value){lock(_gate){if(_out.Count==0){value=null;return false;}var packet=_out.Dequeue();if(packet.Data)_dataPending--;value=packet.Envelope;return true;}}
    public void Announce(){lock(_gate){if(_disposed)return;Expire();Emit(new {v=2,type="hello",from=_own,to="*",sid=_instance,step=0,body="",publicKey=_public});}WireAvailable?.Invoke();}
    public void Reset(){lock(_gate){foreach(var s in _sessions.Values)s.Dispose();_sessions.Clear();_out.Clear();_dataPending=0;_targets.Clear();_delivered.Clear();_attempts.Clear();_epochs.Clear();_instance=Guid.NewGuid().ToString("N");}}
    public void Block(string peer){lock(_gate){_trust.Block(peer);Drop(peer);_out.Clear();_dataPending=0;}}
    void Drop(string peer){if(_sessions.Remove(peer,out var s))s.Dispose();}
    void Expire(){foreach(var s in _sessions.Values.ToArray())if(!s.Ready&&DateTimeOffset.UtcNow-s.Created>TimeSpan.FromSeconds(20))Drop(s.Peer);}
    void Emit(object frame,bool data=false){var bytes=JsonSerializer.SerializeToUtf8Bytes(frame);if(bytes.Length>256*1024)throw new IOException("Oversized protocol frame");_out.Enqueue((ClipEnvelope.FromPlaintext(_own,"text",Mime,bytes,_wireKey,_seed),data));if(data)_dataPending++;}
    void EmitHandshake(Session s,byte[] body,int step)=>Emit(new {v=2,type="hs",from=_own,to=s.Peer,sid=s.Id,step,body=Convert.ToBase64String(body),publicKey=_public});
    Session Create(string peer,string pub,string sid,bool initiator)
    {
        Drop(peer);var s=new Session{Peer=peer,Public=pub,Id=sid,Initiator=initiator};
        var low=string.CompareOrdinal(_own,peer)<0?_own:peer;var high=low==_own?peer:_own;
        var lowKey=low==_own?_public:pub;var highKey=high==_own?_public:pub;
        var prologue=Encoding.UTF8.GetBytes($"clipmesh-noise-v2|{_route}|{low}|{high}|{sid}|{lowKey}|{highKey}");
        var secret=RandomNumberGenerator.GetBytes(32);
        try{s.Handshake=new Noise.Protocol(Noise.HandshakePattern.XX).Create(initiator,prologue,s:secret);}finally{CryptographicOperations.ZeroMemory(secret);}
        _sessions[peer]=s;return s;
    }
    void Start(string peer,string key)
    {
        if(string.CompareOrdinal(_own,peer)>=0)return;
        var s=Create(peer,key,Guid.NewGuid().ToString("N"),true);var bytes=new byte[1024];var result=s.Handshake!.WriteMessage(Array.Empty<byte>(),bytes);
        s.Stage=1;EmitHandshake(s,bytes[..result.BytesWritten],1);
    }
    public bool Receive(ClipEnvelope envelope)
    {
        bool wake=false;lock(_gate){
            if(_disposed||envelope.SourceDeviceId==_own||envelope.MimeType!=Mime||envelope.Ciphertext.Length>400*1024)return false;
            try{
                Expire();var plain=ClipCrypto.Open(_wireKey,Convert.FromBase64String(envelope.Nonce),Convert.FromBase64String(envelope.Ciphertext));
                using var doc=JsonDocument.Parse(plain);var f=doc.RootElement;var peer=f.GetProperty("from").GetString()!;var to=f.GetProperty("to").GetString()!;
                if(f.GetProperty("v").GetInt32()!=2||peer!=envelope.SourceDeviceId||!ValidId(peer)||(to!=_own&&to!="*"))return false;
                var key=f.GetProperty("publicKey").GetString()!;
                if(Convert.FromBase64String(key).Length!=32||!ClipCrypto.VerifyEnvelope(envelope,key))return false;
                if(_authorize is not null&&!_authorize(peer,key)){Drop(peer);return false;}
                if(!_trust.Accept(peer,key))return false;
                var type=f.GetProperty("type").GetString();var sid=f.GetProperty("sid").GetString()!;
                if(type=="hello"){
                    if(!Regex.IsMatch(sid,"^[a-f0-9]{32}$")||Math.Abs(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()-envelope.CreatedAt)>600000)return false;
                    if(_epochs.TryGetValue(peer,out var epoch)){
                        if(envelope.CreatedAt<epoch.At||(envelope.CreatedAt==epoch.At&&sid!=epoch.Epoch))return false;
                        if(epoch.Epoch!=sid)Drop(peer);
                    }
                    else if(_sessions.TryGetValue(peer,out var existing)&&existing.Ready)Drop(peer);
                    _epochs[peer]=(sid,envelope.CreatedAt);
                    if(!_sessions.ContainsKey(peer)){if(string.CompareOrdinal(_own,peer)<0)Start(peer,key);else Emit(new{v=2,type="hello",from=_own,to=peer,sid=_instance,step=0,body="",publicKey=_public});}
                }else if(type=="hs"){
                    if(to!=_own||!Regex.IsMatch(sid,"^[a-f0-9]{32}$")||Math.Abs(DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()-envelope.CreatedAt)>600000)return false;
                    var step=f.GetProperty("step").GetInt32();var body=Convert.FromBase64String(f.GetProperty("body").GetString()!);if(body.Length>1024)return false;
                    if(step==1){if(string.CompareOrdinal(peer,_own)>=0)return false;
                        if(_sessions.TryGetValue(peer,out var same)&&same.Id==sid)return true;
                        var s=Create(peer,key,sid,false);s.Handshake!.ReadMessage(body,new byte[1024]);var output=new byte[1024];var response=s.Handshake.WriteMessage(Array.Empty<byte>(),output);s.Stage=2;EmitHandshake(s,output[..response.BytesWritten],2);
                    }else{
                        if(!_sessions.TryGetValue(peer,out var s)||s.Id!=sid||s.Public!=key||s.Handshake is null)return false;
                        if(step==2&&s.Initiator&&s.Stage==1){s.Handshake.ReadMessage(body,new byte[1024]);var output=new byte[1024];var response=s.Handshake.WriteMessage(Array.Empty<byte>(),output);s.Transport=response.Transport;s.Handshake.Dispose();s.Handshake=null;s.Stage=3;EmitHandshake(s,output[..response.BytesWritten],3);}
                        else if(step==3&&!s.Initiator&&s.Stage==2){var response=s.Handshake.ReadMessage(body,new byte[1024]);s.Transport=response.Transport;s.Handshake.Dispose();s.Handshake=null;s.Ready=true;SendInner(s,"ready");wake=true;}
                        else return false;
                    }
                }else if(type=="transport"){
                    if(to!=_own||!_sessions.TryGetValue(peer,out var s)||s.Id!=sid||s.Transport is null)return false;
                    var ciphertext=Convert.FromBase64String(f.GetProperty("body").GetString()!);if(ciphertext.Length>65535)return false;
                    var output=new byte[ciphertext.Length];var count=s.Transport.ReadMessage(ciphertext,output);
                    if(s.Initiator)s.Transport.RekeyResponderToInitiator();else s.Transport.RekeyInitiatorToResponder();
                    using var inner=JsonDocument.Parse(output.AsMemory(0,count));var x=inner.RootElement;
                    if(x.GetProperty("from").GetString()!=peer||x.GetProperty("to").GetString()!=_own||x.GetProperty("sid").GetString()!=sid||x.GetProperty("seq").GetInt64()!=s.Rx++)throw new CryptographicException("Invalid session binding or sequence");
                    var action=x.GetProperty("type").GetString();
                    if(action=="ready"){s.Ready=true;wake=true;}
                    else if(action=="receipt"){
                        var id=x.GetProperty("id").GetString()!;
                        if(s.InFlight==id){s.InFlight=null;if(!_delivered.TryGetValue(id,out var set))_delivered[id]=set=new();set.Add(peer);
                            if(_targets.TryGetValue(id,out var targets)&&targets.All(set.Contains)){_targets.Remove(id);_delivered.Remove(id);Delivered?.Invoke(id);} }
                    }else if(action=="chunk"&&s.Ready)AcceptChunk(s,x);
                    else throw new CryptographicException("Unexpected session frame");
                    CryptographicOperations.ZeroMemory(output);
                }else return false;
            }catch(Exception error)when(error is CryptographicException or FormatException or JsonException or ArgumentException or InvalidOperationException or IOException){
#if CLIPMESH_SECURITY_TEST
                Console.Error.WriteLine("Synthetic-fixture protocol rejection: "+error.GetType().Name+": "+error.Message);
#endif
                Drop(envelope.SourceDeviceId);Status?.Invoke("安全会话校验未通过，待发送内容保留；正在等待重新握手");return false;
            }
        }
        WireAvailable?.Invoke();if(wake)Ready?.Invoke();return true;
    }
    static bool ValidId(string id)=>Regex.IsMatch(id,"^[A-Za-z0-9_.:-]{1,96}$");
    void SendInner(Session s,string type,string id="",string kind="",string mime="",long at=0,long total=0,int index=0,int count=0,byte[]? data=null)
    {
        if(s.Transport is null)throw new InvalidOperationException();
        var plain=JsonSerializer.SerializeToUtf8Bytes(new{type,from=_own,to=s.Peer,sid=s.Id,seq=s.Tx++,id,kind,mime,at,total,index,count,data=data is null?"":Convert.ToBase64String(data)});
        var bytes=new byte[plain.Length+16];s.Transport.WriteMessage(plain,bytes);
        if(s.Initiator)s.Transport.RekeyInitiatorToResponder();else s.Transport.RekeyResponderToInitiator();
        CryptographicOperations.ZeroMemory(plain);Emit(new{v=2,type="transport",from=_own,to=s.Peer,sid=s.Id,step=0,body=Convert.ToBase64String(bytes),publicKey=_public},type=="chunk");
    }
    void AcceptChunk(Session s,JsonElement x)
    {
        var id=x.GetProperty("id").GetString()!;if(!Guid.TryParseExact(id,"D",out _))throw new CryptographicException("Invalid message id");
        var replay=s.Peer+"|"+id;if(x.GetProperty("index").GetInt32()==0&&File.Exists(_replayPath))_received.UnionWith(_storage.ReadJson<HashSet<string>>(_replayPath)??new());if(_received.Contains(replay)){var part=x.GetProperty("index").GetInt32();if(part==0||part==x.GetProperty("count").GetInt32()-1)SendInner(s,"receipt",id);return;}
        var index=x.GetProperty("index").GetInt32();var chunks=x.GetProperty("count").GetInt32();var total=x.GetProperty("total").GetInt64();
        var kind=x.GetProperty("kind").GetString()!;var mime=x.GetProperty("mime").GetString()!;var at=x.GetProperty("at").GetInt64();
        if(!ClipLimits.Accepts(kind,total)||chunks!=(total+ChunkSize-1)/ChunkSize||index<0||index>=chunks||mime.Length>128||at<=0)throw new CryptographicException("Invalid clipboard metadata");
        var data=Convert.FromBase64String(x.GetProperty("data").GetString()!);var expected=index==chunks-1?total-(long)index*ChunkSize:ChunkSize;
        if(data.Length!=expected)throw new CryptographicException("Invalid fragment size");
        if(index==0){if(_sessions.Values.Where(x=>x!=s&&x.Buffer is not null).Sum(x=>x.Length)+total>64L*1024*1024)throw new IOException("Concurrent image reassembly budget exceeded");if(s.Buffer is not null&&s.Buffer.TryGetBuffer(out var oldBytes))CryptographicOperations.ZeroMemory(oldBytes.AsSpan());s.Buffer?.Dispose();s.Buffer=new MemoryStream((int)total);s.Incoming=id;s.NextChunk=0;s.Chunks=chunks;s.Kind=kind;s.Mime=mime;s.At=at;s.Length=total;}
        if(s.Incoming!=id||s.NextChunk!=index||s.Chunks!=chunks||s.Kind!=kind||s.Mime!=mime||s.At!=at||s.Length!=total||s.Buffer is null)throw new CryptographicException("Fragment sequence mismatch");
        s.Buffer.Write(data);CryptographicOperations.ZeroMemory(data);s.NextChunk++;
        if(s.NextChunk==s.Chunks){var payload=s.Buffer.ToArray();if(s.Buffer.TryGetBuffer(out var buffered))CryptographicOperations.ZeroMemory(buffered.AsSpan());s.Buffer.Dispose();s.Buffer=null;s.Incoming=null;
            try{if(!_deliver(new(id,s.Peer,kind,mime,at,payload)))return;
                if(File.Exists(_replayPath))_received.UnionWith(_storage.ReadJson<HashSet<string>>(_replayPath)??new());_received.Add(replay);while(_received.Count>1024)_received.Remove(_received.First());_storage.WriteJson(_replayPath,_received);SendInner(s,"receipt",id);
            }finally{CryptographicOperations.ZeroMemory(payload);} }
    }
    public bool Queue(StoredClip item,byte[] payload)
    {
        lock(_gate){if(_disposed||payload.LongLength!=item.PayloadBytes||!ClipLimits.Accepts(item.Kind,payload.Length))return false;Expire();
            if(_dataPending==0&&_sessions.Values.Any(s=>s.InFlight is not null&&DateTimeOffset.UtcNow-s.SentAt>=TimeSpan.FromSeconds(30))) {
                Reset();Announce();Status?.Invoke("接收方回执超时，正在重新握手并重试；待发送内容保留");return false;
            }
            foreach(var pair in _targets.ToArray()) {
                pair.Value.RemoveWhere(id=>_trust.Pins.TryGetValue(id,out var pin)&&(pin.Blocked||(_authorize is not null&&!_authorize(id,pin.PublicKey))));
                if(pair.Value.Count==0){_targets.Remove(pair.Key);_delivered.Remove(pair.Key);}
            }
            var ready=_sessions.Values.Where(s=>s.Ready&&_trust.Allowed(s.Peer,s.Public)&&(_authorize is null||_authorize(s.Peer,s.Public))).ToArray();
            if(ready.Length==0)return false;
            if(_dataPending>0)return true;
            var id=item.Id.ToString("D");
            if(!_targets.TryGetValue(id,out var targets))_targets[id]=targets=new(ready.Select(s=>s.Peer));
            if(!_delivered.TryGetValue(id,out var done))_delivered[id]=done=new();
            foreach(var peer in targets.Where(p=>!done.Contains(p)).ToArray()){
                var s=ready.FirstOrDefault(s=>s.Peer==peer);if(s is null)continue;
                if(s.InFlight==id&&DateTimeOffset.UtcNow-s.SentAt<TimeSpan.FromSeconds(30))continue;
                if(s.InFlight is not null&&s.InFlight!=id)return false;
                s.InFlight=id;s.SentAt=DateTimeOffset.UtcNow;var chunks=(payload.Length+ChunkSize-1)/ChunkSize;
                for(int index=0;index<chunks;index++){var data=payload.AsSpan(index*ChunkSize,Math.Min(ChunkSize,payload.Length-index*ChunkSize)).ToArray();try{SendInner(s,"chunk",id,item.Kind,item.MimeType,item.CreatedAt.ToUnixTimeMilliseconds(),payload.Length,index,chunks,data);}finally{CryptographicOperations.ZeroMemory(data);}}
                break;
            }
        }
        WireAvailable?.Invoke();return true;
    }
    public void Dispose(){lock(_gate){if(_disposed)return;Reset();_disposed=true;CryptographicOperations.ZeroMemory(_seed);CryptographicOperations.ZeroMemory(_wireKey);_storage.Dispose();}}
}
