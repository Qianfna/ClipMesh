using System.Reflection;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using ClipMesh.Windows;

if(args.Contains("--network-fixture")){await NetworkFixture(args);return;}
if(args.Contains("--interop-server")){Interop();return;}
int passed=0;
void Check(bool ok,string name){if(!ok)throw new Exception(name);Console.WriteLine("PASS "+name);passed++;}
var root=Path.Combine(Environment.CurrentDirectory,"build","qa","security-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(root);
try{
    using(var vectors=JsonDocument.Parse(File.ReadAllText("tests/security/vectors/cacophony.json"))){
        int count=0;
        foreach(var v in vectors.RootElement.GetProperty("vectors").EnumerateArray()){
            if(!v.GetProperty("protocol_name").GetString()!.EndsWith("_25519_ChaChaPoly_SHA256")||v.GetProperty("protocol_name").GetString()!.Contains("psk"))continue;
            byte[] B(string key)=>v.TryGetProperty(key,out var x)?Convert.FromHexString(x.GetString()!):Array.Empty<byte>();
            var protocol=Noise.Protocol.Parse(v.GetProperty("protocol_name").GetString());
            using var init=protocol.Create(true,B("init_prologue"),s:B("init_static"),rs:B("init_remote_static"));
            using var resp=protocol.Create(false,B("resp_prologue"),s:B("resp_static"),rs:B("resp_remote_static"));
            init.GetType().GetMethod("SetDh",BindingFlags.NonPublic|BindingFlags.Instance)!.Invoke(init,new object[]{new FixedDh(B("init_ephemeral"))});
            resp.GetType().GetMethod("SetDh",BindingFlags.NonPublic|BindingFlags.Instance)!.Invoke(resp,new object[]{new FixedDh(B("resp_ephemeral"))});
            Noise.HandshakeState a=init,b=resp;Noise.Transport? at=null,bt=null;byte[]? hash=null;var output=new byte[65535];var clear=new byte[65535];
            foreach(var message in v.GetProperty("messages").EnumerateArray()){
                var input=Convert.FromHexString(message.GetProperty("payload").GetString()!);var expected=Convert.FromHexString(message.GetProperty("ciphertext").GetString()!);int size,read;
                if(at is null){var sent=a.WriteMessage(input,output);size=sent.BytesWritten;at=sent.Transport;var received=b.ReadMessage(output.AsSpan(0,size),clear);read=received.BytesRead;bt=received.Transport;hash=sent.HandshakeHash??hash;}
                else{size=at.WriteMessage(input,output);read=bt!.ReadMessage(output.AsSpan(0,size),clear);}
                if(!output.AsSpan(0,size).SequenceEqual(expected)||!clear.AsSpan(0,read).SequenceEqual(input))throw new Exception("Public Noise vector mismatch: "+protocol.HandshakePattern);
                (a,b)=(b,a);if(at?.IsOneWay!=true)(at,bt)=(bt,at);
            }
            if(v.TryGetProperty("handshake_hash",out var hh)&&hash is not null&&!hash.SequenceEqual(Convert.FromHexString(hh.GetString()!)))throw new Exception("Noise handshake hash mismatch");
            at?.Dispose();bt?.Dispose();count++;
        }
        Check(count>=10,"public Noise 25519/ChaChaPoly/SHA256 vectors: "+count);
    }
    var storedRoot=Path.Combine(root,"storage");var store=new ClipStore(storedRoot);var secret=Encoding.UTF8.GetBytes("synthetic-secret-never-on-disk");var row=store.Add(new("text","text/plain",secret,DateTimeOffset.UtcNow),true);
    Check(Directory.EnumerateFiles(storedRoot,"*",SearchOption.AllDirectories).Where(p=>!p.EndsWith(".dpapi")).All(p=>!Encoding.UTF8.GetString(File.ReadAllBytes(p)).Contains("synthetic-secret")),"history body, preview, index and outbox contain no plaintext fixture");
    Check(new ClipStore(storedRoot).ReadPayload(row).SequenceEqual(secret),"protected history survives restart");
    using(var vault=new SecureStorage(storedRoot)){
        var file=Path.Combine(storedRoot,"test.bin");vault.Write(file,secret);var second=Path.Combine(storedRoot,"wrong-purpose.bin");File.Copy(file,second);bool rejected=false;try{vault.Read(second);}catch(CryptographicException){rejected=true;}Check(rejected,"encrypted files reject path substitution");
        var bytes=File.ReadAllBytes(file);bytes[^1]^=1;File.WriteAllBytes(file,bytes);rejected=false;try{vault.Read(file);}catch(CryptographicException){rejected=true;}Check(rejected,"local authentication rejects modified ciphertext");
    }
    var payloadFile=Directory.GetFiles(Path.Combine(storedRoot,"clips"),"*.blob").Single();
    var protectedOriginal=File.ReadAllBytes(payloadFile);var damagedHeader=protectedOriginal.ToArray();damagedHeader[0]^=1;File.WriteAllBytes(payloadFile,damagedHeader);
    bool headerRejected=false;try{using var vault=new SecureStorage(storedRoot);vault.Read(payloadFile);}catch(CryptographicException){headerRejected=true;}
    Check(headerRejected,"modified encrypted header never becomes an unauthenticated legacy fallback");
    File.WriteAllBytes(payloadFile,Encoding.UTF8.GetBytes("a chosen fake body"));bool plainRejected=false;try{using var vault=new SecureStorage(storedRoot);vault.Read(payloadFile);}catch(CryptographicException){plainRejected=true;}
    Check(plainRejected,"new protected files reject plaintext replacement even with a valid storage key");File.WriteAllBytes(payloadFile,protectedOriginal);
    var legacyRoot=Path.Combine(root,"legacy-marker");Directory.CreateDirectory(Path.Combine(legacyRoot,"clips"));
    var markerText=Encoding.UTF8.GetBytes("CMES1 is ordinary clipboard text");var oldHash=Convert.ToHexString(SHA256.HashData(markerText));
    var oldRow=new StoredClip(Guid.NewGuid(),"text","text/plain",oldHash,markerText.Length,DateTimeOffset.UtcNow,"CMES1 ordinary preview");
    File.WriteAllBytes(Path.Combine(legacyRoot,"clips",oldHash+".blob"),markerText);
    File.WriteAllText(Path.Combine(legacyRoot,"history-index.json"),JsonSerializer.Serialize(new[]{oldRow}));
    File.WriteAllText(Path.Combine(legacyRoot,"storage-v2-imported"),"already imported");
    File.WriteAllText(Path.Combine(legacyRoot,"history.json"),"retained synthetic plaintext backup");
    var upgraded=new ClipStore(legacyRoot);await upgraded.ImportLegacyAsync();
    Check(upgraded.ReadPayload(upgraded.History.Single()).SequenceEqual(markerText),"ordinary marker-like clipboard text is not misclassified as encrypted data");
    Check(SecureStorage.IsEncryptedFile(Path.Combine(legacyRoot,"history.json")),"already-imported legacy plaintext backups are protected too");
    var keyPath=Path.Combine(legacyRoot,"storage-key.dpapi");File.Delete(keyPath);bool missingRejected=false;
    try{_ = new ClipStore(legacyRoot);}catch(CryptographicException){missingRejected=true;}
    Check(missingRejected&&!File.Exists(keyPath),"lost storage key never silently regenerates over encrypted records");
    var ar=Path.Combine(root,"alice");var br=Path.Combine(root,"bob");Directory.CreateDirectory(ar);Directory.CreateDirectory(br);
    var group=RandomNumberGenerator.GetBytes(32);var sa=RandomNumberGenerator.GetBytes(32);var sb=RandomNumberGenerator.GetBytes(32);var ta=new PeerTrust(ar){ApproveUnknown=(_,_)=>true};var tb=new PeerTrust(br){ApproveUnknown=(_,_)=>true};
    var copies=new List<byte[]>();int delivered=0;
    using var alice=new SecureSessions(ar,"alice",group,sa,"lan",ta,c=>true);
    using var bob=new SecureSessions(br,"bob",group,sb,"lan",tb,c=>{copies.Add(c.Payload.ToArray());return true;});alice.Delivered+=_=>delivered++;
    void Pump(){for(int n=0;n<20000;n++){bool sent=false;while(alice.TryDequeue(out var e)){CheckReceive(bob,e!);sent=true;}while(bob.TryDequeue(out var e)){CheckReceive(alice,e!);sent=true;}if(!sent)return;}throw new Exception("protocol loop");}
    void CheckReceive(SecureSessions peer,ClipEnvelope envelope){if(!peer.Receive(envelope))throw new Exception("Unexpected protocol rejection");}
    alice.Announce();bob.Announce();Pump();
    var id=Guid.NewGuid();var value=new StoredClip(id,"text","text/plain","",secret.Length,DateTimeOffset.UtcNow,"synthetic");alice.Announce();alice.Queue(value,secret);Pump();
    Check(copies.Count==1&&copies[0].SequenceEqual(secret)&&delivered==1,"independent Noise XX session delivers and confirms text");
    var image=RandomNumberGenerator.GetBytes(2*1024*1024+17);var picture=value with{Id=Guid.NewGuid(),Kind="image",MimeType="image/png",PayloadBytes=image.Length};alice.Queue(picture,image);Pump();
    Check(copies.Count==2&&copies[^1].SequenceEqual(image),"chunked multi-megabyte image authenticates through message-key rekeying");
    alice.Queue(value,secret);Pump();Check(copies.Count==2,"application replay does not write clipboard twice");
    bob.Reset();System.Threading.Thread.Sleep(2);bob.Announce();Pump();var afterUnlock=value with{Id=Guid.NewGuid()};alice.Queue(afterUnlock,secret);Pump();
    Check(copies.Count==3&&copies[^1].SequenceEqual(secret),"receiver-only restart or unlock replaces the sender's stale session immediately");
    foreach(var peer in new[]{alice,bob}){
        var sessions=(System.Collections.IDictionary)typeof(SecureSessions).GetField("_sessions",BindingFlags.NonPublic|BindingFlags.Instance)!.GetValue(peer)!;
        foreach(var entry in sessions.Values)entry!.GetType().GetField("Created")!.SetValue(entry,DateTimeOffset.UtcNow.AddMinutes(-10));
    }
    var longSession=value with{Id=Guid.NewGuid()};alice.Queue(longSession,secret);Pump();
    Check(copies.Count==4&&copies[^1].SequenceEqual(secret),"message-key ratchet keeps established transfers valid without a disruptive idle timer");
    var lostReceipt=value with{Id=Guid.NewGuid()};alice.Queue(lostReceipt,secret);
    while(alice.TryDequeue(out var packet))CheckReceive(bob,packet!);
    while(bob.TryDequeue(out _)){} // Discard the first encrypted receipt on a synthetic link.
    var sessionMap=(System.Collections.IDictionary)typeof(SecureSessions).GetField("_sessions",BindingFlags.NonPublic|BindingFlags.Instance)!.GetValue(alice)!;
    foreach(var entry in sessionMap.Values)entry!.GetType().GetField("SentAt")!.SetValue(entry,DateTimeOffset.UtcNow.AddSeconds(-31));
    Check(!alice.Queue(lostReceipt,secret),"lost receipt starts a fresh session after timeout");Pump();
    Check(alice.HasReadyPeers,"lost receipt recovery completes a fresh handshake");
    var deliveredBeforeRetry=delivered;Check(alice.Queue(lostReceipt,secret),"retained item can queue after fresh handshake");Pump();
    Check(copies.Count==5&&delivered==deliveredBeforeRetry+1,"lost receipt recovery acknowledges retained item without duplicate application delivery");
    alice.Queue(value with{Id=Guid.NewGuid()},secret);alice.TryDequeue(out var tampered);var changed=tampered! with{MimeType="text/plain"};Check(!bob.Receive(changed),"modified envelope metadata is rejected");
    alice.Reset();bob.Reset();alice.Announce();bob.Announce();Pump();
    tb.Block("alice");alice.Queue(value with{Id=Guid.NewGuid()},secret);alice.TryDequeue(out var denied);Check(denied is not null&&!bob.Receive(denied),"blocked device cannot reuse a live or new secure session");
    Check(ta.Pins["bob"].PublicKey==bob.PublicKey&&tb.Pins["alice"].PublicKey==alice.PublicKey,"device identity pins are persisted independently of cloud routing");
    Console.WriteLine(passed+" security checks passed; public vectors and synthetic profiles only.");
}finally{if(!Path.GetFullPath(root).StartsWith(Path.GetFullPath(Path.Combine(Environment.CurrentDirectory,"build","qa"))+Path.DirectorySeparatorChar))throw new Exception("Invalid fixture cleanup");Directory.Delete(root,true);}

static void Interop(){
    var root=Path.Combine(Environment.CurrentDirectory,"build","qa","interop-"+Guid.NewGuid().ToString("N"));Directory.CreateDirectory(root);
    var group=Enumerable.Range(0,32).Select(i=>(byte)i).ToArray();var seed=Enumerable.Range(32,32).Select(i=>(byte)i).ToArray();
    var trust=new PeerTrust(root){ApproveUnknown=(_,_)=>true};var received=new List<string>();
    using var peer=new SecureSessions(root,"alice",group,seed,"lan",trust,c=>{received.Add(Convert.ToBase64String(c.Payload));return true;});
    try{string? line;while((line=Console.ReadLine()) is not null){using var command=JsonDocument.Parse(line);var x=command.RootElement;var op=x.GetProperty("op").GetString();bool ok=true;
        if(op=="start")peer.Announce();else if(op=="receive")ok=peer.Receive(ClipEnvelope.Parse(x.GetProperty("envelope").GetString()!)!);
        else if(op=="send"){var bytes=Convert.FromBase64String(x.GetProperty("payload").GetString()!);peer.Queue(new(Guid.NewGuid(),"text","text/plain","",bytes.Length,DateTimeOffset.UtcNow,""),bytes);}else if(op=="stop")break;
        var outgoing=new List<string>();while(peer.TryDequeue(out var e))outgoing.Add(e!.ToJson());Console.WriteLine(JsonSerializer.Serialize(new{ok,outgoing,received=received.ToArray()}));Console.Out.Flush();}
    }finally{Directory.Delete(root,true);}
}

static async Task NetworkFixture(string[] arguments){
    var configPath=arguments[Array.IndexOf(arguments,"--network-fixture")+1];using var cfg=JsonDocument.Parse(File.ReadAllText(configPath));var f=cfg.RootElement;
    var root=f.GetProperty("root").GetString()!;Directory.CreateDirectory(root);var token=f.GetProperty("token").GetString()!;var group=Convert.FromBase64String(f.GetProperty("key").GetString()!);var seed=Convert.FromBase64String(f.GetProperty("seed").GetString()!);
    var publicKey=Convert.ToBase64String(new Org.BouncyCastle.Crypto.Parameters.Ed25519PrivateKeyParameters(seed,0).GeneratePublicKey().GetEncoded());
    var trust=new PeerTrust(root){ApproveUnknown=(_,_)=>true};var received=new System.Collections.Concurrent.ConcurrentQueue<string>();
    using var channel=new SecureSessions(root,"alice",group,seed,"lan",trust,c=>{received.Enqueue(Convert.ToHexString(SHA256.HashData(c.Payload)).ToLowerInvariant());return true;});
    await using var transport=new WebSocketRelayTransport(new Uri(f.GetProperty("endpoint").GetString()!),"alice",token,publicKey);
    using var life=new CancellationTokenSource();var gate=new SemaphoreSlim(1,1);
    async Task Flush(){if(!await gate.WaitAsync(0))return;try{while(channel.TryDequeue(out var e))await transport.SendAsync(e!,life.Token);}catch(OperationCanceledException){}finally{gate.Release();}}
    channel.WireAvailable+=()=>{_=Flush();};await transport.ConnectAsync(life.Token);
    var reader=Task.Run(async()=>{try{await foreach(var e in transport.ReceiveAsync(life.Token))channel.Receive(e);}catch(OperationCanceledException){}catch(Exception e){Console.Error.WriteLine("Fixture receive loop stopped: "+e.GetType().Name+": "+e.Message);}});
    var ticker=Task.Run(async()=>{try{while(!life.IsCancellationRequested){channel.Announce();await Task.Delay(1000,life.Token);}}catch(OperationCanceledException){}});
    var pending=new List<(StoredClip Item,byte[] Bytes)>();channel.Delivered+=id=>{lock(pending){var index=pending.FindIndex(x=>x.Item.Id.ToString()==id);if(index>=0){CryptographicOperations.ZeroMemory(pending[index].Bytes);pending.RemoveAt(index);}}};
    var retry=Task.Run(async()=>{try{while(!life.IsCancellationRequested){(StoredClip Item,byte[] Bytes)? next=null;lock(pending){if(pending.Count>0)next=(pending[0].Item,pending[0].Bytes.ToArray());}if(next is { } work){try{channel.Queue(work.Item,work.Bytes);}finally{CryptographicOperations.ZeroMemory(work.Bytes);}}await Task.Delay(1000,life.Token);}}catch(OperationCanceledException){}});
    Console.WriteLine(JsonSerializer.Serialize(new{ready=true,publicKey}));Console.Out.Flush();
    try{string? line;while((line=await Console.In.ReadLineAsync()) is not null){using var command=JsonDocument.Parse(line);var x=command.RootElement;var op=x.GetProperty("op").GetString();if(op=="stop")break;
        if(op=="send"){var data=Convert.FromBase64String(x.GetProperty("payload").GetString()!);var row=new StoredClip(Guid.NewGuid(),"text","text/plain","",data.Length,DateTimeOffset.UtcNow,"");lock(pending)pending.Add((row,data));}
        Console.WriteLine(JsonSerializer.Serialize(new{ok=true,received=received.ToArray(),pending=pending.Count,readerCompleted=reader.IsCompleted,protocol=channel.FixtureSnapshot()}));Console.Out.Flush();}
    }finally{life.Cancel();transport.Abort();await Task.WhenAll(reader,ticker,retry);channel.Dispose();lock(pending)foreach(var row in pending)CryptographicOperations.ZeroMemory(row.Bytes);}
}

internal sealed class FixedDh : Noise.Dh {
    readonly byte[] _value;readonly Noise.Curve25519 _dh=new();public FixedDh(byte[] value){_value=value;}
    public int DhLen=>32;public Noise.KeyPair GenerateKeyPair()=>_dh.GenerateKeyPair(_value);
    public Noise.KeyPair GenerateKeyPair(ReadOnlySpan<byte> value)=>_dh.GenerateKeyPair(value);
    public void Dh(Noise.KeyPair key,ReadOnlySpan<byte> peer,Span<byte> result)=>_dh.Dh(key,peer,result);
}
