using System.Text;
using System.Text.Json;
using ClipMesh.Windows;

if(args.Length==2 && args[0]=="--experience-pairing") {
    var payload=JsonSerializer.Deserialize<PairingPayload>(File.ReadAllText(args[1]),PairingWire.Json)!;
    await using var host=new PairingHost(payload,0,System.Net.IPAddress.Loopback,"246810",_=>Task.FromResult(true));
    Console.WriteLine(host.Port);Console.Out.Flush();await Console.In.ReadLineAsync();return;
}

if (args.Length == 3 && args[0] == "--cloud-live") { await CloudChecks.Live(args[1], args[2]); return; }

if (args.Contains("--pairing-server")) { await PairingChecks.Bridge(); return; }
if (args.Contains("--automatic-pairing-server")) { await AutomaticPairingChecks.Bridge(); return; }
if (args.Length == 2 && args[0] == "--automatic-client") { await AutomaticPairingChecks.UiClient(args[1]); return; }
if (args.Contains("--pairing-checks")) { await PairingChecks.Run((ok, name) => { if (!ok) throw new Exception(name); Console.WriteLine("PASS " + name); }); return; }

int passed = 0;
void Check(bool condition, string name)
{
    if (!condition) throw new Exception(name);
    Console.WriteLine("PASS " + name); passed++;
}
ClipRecord Text(string value, int age = 0) => new("text", "text/plain;charset=utf-8",
    Encoding.UTF8.GetBytes(value), DateTimeOffset.UtcNow.AddSeconds(age));
var workspace = Environment.CurrentDirectory;
var root = Path.Combine(workspace, "build", "checks-" + Guid.NewGuid().ToString("N"));
Directory.CreateDirectory(root);
try
{
// All fixtures are isolated under the project's build directory, never the user's clipboard data.
var store = new ClipStore(Path.Combine(root, "records"));
var first = store.Add(Text("hello"), true);
store.Add(Text("hello"), true);
Check(store.History.Count == 1 && store.Outbox.Count == 1, "duplicate captures coalesce");
Check(Directory.GetFiles(Path.Combine(root, "records", "clips")).Length == 1, "history/outbox share one payload file");
store.MarkSent(first.Id);
Check(store.Outbox.Count == 0 && Encoding.UTF8.GetString(store.ReadPayload(first)) == "hello", "sent payload retained for history");
for (int i = 0; i < 150; i++) store.Add(Text("record-" + i, i), true);
Check(store.History.Count == ClipLimits.HistoryCount && store.Outbox.Count == ClipLimits.OutboxCount, "history and outbox count limits");
var reopened = new ClipStore(Path.Combine(root, "records"));
Check(reopened.History.Count == 100 && reopened.Outbox.Count == 128, "restart preserves bounded indexes");
Check(Directory.GetFiles(Path.Combine(root, "records", "clips"), "*.blob").Length == 128, "unreferenced payload files reclaimed");
var images = new ClipStore(Path.Combine(root, "images"));
for (int i = 0; i < 4; i++)
{
    var payload = new byte[12 * 1024 * 1024]; payload[0] = (byte)i;
    images.Add(new("image", "image/png", payload, DateTimeOffset.UtcNow.AddSeconds(i)), true);
}
Check(images.History.Sum(x => x.PayloadBytes) <= ClipLimits.StorageBytes &&
    images.Outbox.Sum(x => x.PayloadBytes) <= ClipLimits.StorageBytes, "image history and outbox byte budgets");
Check(Directory.GetFiles(Path.Combine(root, "images", "clips"), "*.blob").Length == 2, "evicted large images release disk space");
Check(new FileInfo(Path.Combine(root, "images", "history-index.json")).Length < 4096,
    "large image history index contains metadata only");
var legacyRoot = Path.Combine(root, "legacy"); Directory.CreateDirectory(legacyRoot);
var legacy = Enumerable.Range(0, 150).Select(i => Text("legacy-" + i, -i)).ToList();
File.WriteAllText(Path.Combine(legacyRoot, "history.json"), JsonSerializer.Serialize(legacy));
File.WriteAllText(Path.Combine(legacyRoot, "outbox.jsonl"), JsonSerializer.Serialize(legacy[0]) + "\n");
var migrated = new ClipStore(legacyRoot);
await migrated.ImportLegacyAsync();
Check(migrated.History.Count == 100 && migrated.History[0].Preview == "legacy-0" && migrated.History[^1].Preview == "legacy-99",
    "legacy import preserves newest 100 records in order");
Check(migrated.Outbox.Count == 1, "legacy pending item survives history import deduplication");
await migrated.ImportLegacyAsync();
Check(migrated.Outbox.Count == 1 && File.Exists(Path.Combine(legacyRoot, "history.json")), "migration is idempotent and preserves legacy source");
File.WriteAllText(Path.Combine(legacyRoot, "relay.json"), "test-pairing-settings");
File.WriteAllText(Path.Combine(legacyRoot, "identity.keep"), "test-identity");
migrated.ClearRecords();
Check(migrated.History.Count == 0 && migrated.Outbox.Count == 0 &&
    Directory.GetFiles(Path.Combine(legacyRoot, "clips"), "*.blob").Length == 0,
    "clear removes history, pending items and shared payloads");
var cleared = new ClipStore(legacyRoot); await cleared.ImportLegacyAsync();
Check(cleared.History.Count == 0 && cleared.Outbox.Count == 0 &&
    !File.Exists(Path.Combine(legacyRoot, "history.json")) && !File.Exists(Path.Combine(legacyRoot, "outbox.jsonl")),
    "cleared legacy records cannot reappear after restart");
Check(File.ReadAllText(Path.Combine(legacyRoot, "relay.json")) == "test-pairing-settings" &&
    File.ReadAllText(Path.Combine(legacyRoot, "identity.keep")) == "test-identity", "clear preserves pairing and unrelated files");
cleared.ClearRecords(); cleared.Add(Text("new after clear"), true);
Check(cleared.History.Count == 1 && cleared.Outbox.Count == 1, "clear is idempotent and new captures still work");
var interruptedRoot = Path.Combine(root, "interrupted-clear");
var interrupted = new ClipStore(interruptedRoot); interrupted.Add(Text("old pending"), true);
File.WriteAllText(Path.Combine(interruptedRoot, "clear-records.pending"), "clear-local-records-v1");
var recovered = new ClipStore(interruptedRoot);
Check(recovered.History.Count == 0 && recovered.Outbox.Count == 0 &&
    Directory.GetFiles(Path.Combine(interruptedRoot, "clips")).Length == 0 &&
    !File.Exists(Path.Combine(interruptedRoot, "clear-records.pending")), "interrupted clear resumes before old items can be sent");
var key = System.Security.Cryptography.RandomNumberGenerator.GetBytes(32);
var seed = System.Security.Cryptography.RandomNumberGenerator.GetBytes(32);
var envelope = ClipEnvelope.FromPlaintext("checks", "text", "text/plain", Encoding.UTF8.GetBytes("跨设备同步"), key, seed);
var parsed = ClipEnvelope.Parse(Encoding.UTF8.GetString(envelope.ToUtf8Json()))!;
using (var cloud = new CloudRelay(root, new RelaySettings("ws://127.0.0.1:8787/v1/connect", "checks", "test-only-token", Convert.ToBase64String(key), Convert.ToBase64String(seed), "")))
{
    Check(!cloud.Key.SequenceEqual(key) && cloud.Key.Length == 32 && cloud.KeyTag.Length == 64, "cloud key is domain separated from LAN key");
    var sealedCloud = ClipEnvelope.FromPlaintext("checks", "text", "text/plain", Encoding.UTF8.GetBytes("cloud-private"), cloud.Key, seed, first.Id);
    Check(sealedCloud.Id == first.Id && Encoding.UTF8.GetString(ClipCrypto.Open(cloud.Key, Convert.FromBase64String(sealedCloud.Nonce), Convert.FromBase64String(sealedCloud.Ciphertext))) == "cloud-private", "cloud retry keeps message identity and decrypts with cloud key");
    bool rejected = false; try { ClipCrypto.Open(key, Convert.FromBase64String(sealedCloud.Nonce), Convert.FromBase64String(sealedCloud.Ciphertext)); } catch { rejected = true; }
    Check(rejected, "LAN key cannot decrypt cloud envelope");
    Check(cloud.Session is null && !cloud.CanSend(first), "pre-login records cannot silently enter cloud transfer");
}
Check(Encoding.UTF8.GetString(ClipCrypto.Open(key, Convert.FromBase64String(parsed.Nonce),
    Convert.FromBase64String(parsed.Ciphertext))) == "跨设备同步", "encrypted UTF-8 envelope round trip");
await TransportChecks.Run(Check);
await PairingChecks.Run(Check);
await AutomaticPairingChecks.Run(Check);
await CloudChecks.OfflineLogout(Check, Path.Combine(root, "offline-logout"));
await ManagedRelayChecks.Run(Check, Path.Combine(root, "managed-relay"));
var maximumImage = envelope with { Kind = "image", Ciphertext = new string('+', ((ClipLimits.MaxImageBytes + 16 + 2) / 3) * 4) };
Check(maximumImage.ToUtf8Json().Length < ClipLimits.MaxWireBytes, "20 MiB image envelope fits wire budget without base64 escaping overhead");
var corruptRoot = Path.Combine(root, "corrupt"); Directory.CreateDirectory(corruptRoot);
File.WriteAllText(Path.Combine(corruptRoot, "history-index.json"), "{bad index}");
bool corruptRejected = false;
try { _ = new ClipStore(corruptRoot); } catch (JsonException) { corruptRejected = true; }
Check(corruptRejected && File.ReadAllText(Path.Combine(corruptRoot, "history-index.json")) == "{bad index}",
    "corrupt history is reported and preserved");
Console.WriteLine($"{passed} checks passed.");
}
catch (Exception error)
{
    Console.Error.WriteLine("CHECK FAILED: " + error.Message);
    Environment.ExitCode = 1;
}
finally
{
    var buildRoot = Path.GetFullPath(Path.Combine(workspace, "build")) + Path.DirectorySeparatorChar;
    if (!Path.GetFullPath(root).StartsWith(buildRoot, StringComparison.OrdinalIgnoreCase))
        throw new InvalidOperationException("Unexpected fixture cleanup path");
    Directory.Delete(root, true);
}
