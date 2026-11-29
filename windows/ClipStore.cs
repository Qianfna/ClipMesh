using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace ClipMesh.Windows;

public static class ClipLimits
{
    public const int MaxTextBytes = 5 * 1024 * 1024;
    public const int MaxImageBytes = 20 * 1024 * 1024;
    public const int MaxWireBytes = 28 * 1024 * 1024;
    public const int HistoryCount = 100;
    public const int OutboxCount = 128;
    public const long StorageBytes = 32 * 1024 * 1024;
    public static bool Accepts(string kind, long bytes) => bytes > 0 &&
        (kind == "text" && bytes <= MaxTextBytes || kind == "image" && bytes <= MaxImageBytes);
}

public sealed record ClipRecord(string Kind, string MimeType, byte[] Payload, DateTimeOffset CreatedAt)
{
    public string Preview => Kind == "text"
        ? Encoding.UTF8.GetString(Payload.AsSpan(0, Math.Min(480, Payload.Length))).Replace('\r', ' ').Replace('\n', ' ')
        : $"图片 {Payload.Length / 1024} KB";
}

public sealed record StoredClip(Guid Id, string Kind, string MimeType, string Blob, long PayloadBytes,
    DateTimeOffset CreatedAt, string Preview);

// The UI retains metadata only. Payloads are shared by history/outbox and loaded only for sending.
// Callers serialize mutations on the UI dispatcher; this store needs no background worker or timer.
public sealed class ClipStore
{
    const string ClearMarker = "clear-records.pending";
    readonly string _root;
    readonly string _blobs;
    readonly List<StoredClip> _history;
    readonly List<StoredClip> _outbox;
    readonly HashSet<string> _garbage = new(StringComparer.Ordinal);
    public IReadOnlyList<StoredClip> History => _history;
    public IReadOnlyList<StoredClip> Outbox => _outbox;

    public ClipStore(string root)
    {
        _root = root;
        _blobs = Path.Combine(root, "clips");
        Directory.CreateDirectory(_blobs);
        bool resumeClear = File.Exists(Path.Combine(_root, ClearMarker));
        _history = resumeClear ? new() : ReadIndex("history-index.json");
        _outbox = resumeClear ? new() : ReadIndex("outbox-index.json");
        if (resumeClear) { CompleteClear(); return; }
        Trim(_history, ClipLimits.HistoryCount);
        Trim(_outbox, ClipLimits.OutboxCount);
        Commit();
        foreach (var path in Directory.EnumerateFiles(_blobs, "*.blob"))
            DeleteIfUnused(Path.GetFileNameWithoutExtension(path));
    }

    List<StoredClip> ReadIndex(string name)
    {
        var path = Path.Combine(_root, name);
        if (!File.Exists(path)) return new();
        // A corrupt index is reported to the caller, never silently replaced by an empty history.
        using var input = File.OpenRead(path);
        return (JsonSerializer.Deserialize<List<StoredClip>>(input) ?? new())
            .Where(x => ValidBlob(x.Blob) && ClipLimits.Accepts(x.Kind, x.PayloadBytes) &&
                File.Exists(BlobPath(x.Blob)) && new FileInfo(BlobPath(x.Blob)).Length == x.PayloadBytes).ToList();
    }

    public StoredClip Add(ClipRecord item, bool queue)
    {
        if (File.Exists(Path.Combine(_root, ClearMarker))) throw new IOException("Record clearing must be retried first");
        if (!ClipLimits.Accepts(item.Kind, item.Payload.Length)) throw new ArgumentException("Clipboard item exceeds size limit");
        var blob = Convert.ToHexString(SHA256.HashData(item.Payload));
        var path = BlobPath(blob);
        if (!File.Exists(path))
        {
            File.WriteAllBytes(path + ".tmp", item.Payload);
            File.Move(path + ".tmp", path, true);
        }
        var row = new StoredClip(Guid.NewGuid(), item.Kind, item.MimeType, blob,
            item.Payload.Length, item.CreatedAt, item.Preview);
        // Consecutive identical captures do not grow history or trigger another send.
        if (_history.Count > 0 && _history[0].Blob == blob && _history[0].Kind == item.Kind)
            return _history[0];
        int position = _history.FindIndex(x => x.CreatedAt < row.CreatedAt);
        _history.Insert(position < 0 ? _history.Count : position, row);
        if (queue) _outbox.Add(row);
        Trim(_history, ClipLimits.HistoryCount);
        Trim(_outbox, ClipLimits.OutboxCount);
        Commit();
        return row;
    }

    public byte[] ReadPayload(StoredClip item) => File.ReadAllBytes(BlobPath(item.Blob));

    public void MarkSent(Guid id)
    {
        var item = _outbox.Find(x => x.Id == id);
        if (item is null) return;
        _outbox.Remove(item);
        _garbage.Add(item.Blob);
        Commit();
    }

    public void ClearRecords()
    {
        // Journal the user's confirmed request before changing either index. A restart
        // resumes an interrupted clear instead of importing or sending the old records.
        File.WriteAllText(Path.Combine(_root, ClearMarker), "clear-local-records-v1");
        _history.Clear(); _outbox.Clear(); _garbage.Clear();
        CompleteClear();
    }

    void CompleteClear()
    {
        WriteIndex("history-index.json", _history);
        WriteIndex("outbox-index.json", _outbox);
        File.WriteAllText(Path.Combine(_root, "storage-v2-imported"), "Local records explicitly cleared.");
        foreach (var name in new[] { "history.json", "outbox.jsonl" }) File.Delete(Path.Combine(_root, name));
        foreach (var path in Directory.EnumerateFiles(_blobs))
            if (Path.GetExtension(path) is ".blob" or ".tmp" && ValidBlob(Path.GetFileNameWithoutExtension(path)))
                File.Delete(path);
        File.Delete(Path.Combine(_root, ClearMarker));
    }

    void Trim(List<StoredClip> items, int maxCount)
    {
        long total = items.Sum(x => x.PayloadBytes);
        while (items.Count > maxCount || total > ClipLimits.StorageBytes)
        {
            // History is newest first, outbox oldest first.
            int index = ReferenceEquals(items, _outbox) ? 0 : items.Count - 1;
            var old = items[index];
            items.RemoveAt(index);
            total -= old.PayloadBytes;
            _garbage.Add(old.Blob);
        }
    }

    void Commit()
    {
        WriteIndex("history-index.json", _history);
        WriteIndex("outbox-index.json", _outbox);
        foreach (var blob in _garbage) DeleteIfUnused(blob);
        _garbage.Clear();
    }

    void WriteIndex(string name, List<StoredClip> items)
    {
        var path = Path.Combine(_root, name);
        using (var output = File.Create(path + ".tmp")) JsonSerializer.Serialize(output, items);
        // A recently closed file may still be held briefly by an indexer or scanner.
        // Keep the committed file intact and retry the atomic rename for a bounded time.
        for (int attempt = 0; ; attempt++)
        {
            try { File.Move(path + ".tmp", path, true); break; }
            catch (Exception ex) when (attempt < 5 && ex is IOException or UnauthorizedAccessException)
            { Thread.Sleep(10 * (attempt + 1)); }
        }
    }

    void DeleteIfUnused(string blob)
    {
        if (!ValidBlob(blob) || _history.Any(x => x.Blob == blob) || _outbox.Any(x => x.Blob == blob)) return;
        File.Delete(BlobPath(blob));
    }

    static bool ValidBlob(string value) => value.Length == 64 && value.All(Uri.IsHexDigit);
    string BlobPath(string blob) => Path.Combine(_blobs, blob + ".blob");

    public async Task ImportLegacyAsync()
    {
        var marker = Path.Combine(_root, "storage-v2-imported");
        if (File.Exists(marker)) return;
        var history = Path.Combine(_root, "history.json");
        if (File.Exists(history))
        {
            using var input = File.OpenRead(history);
            await foreach (var item in JsonSerializer.DeserializeAsyncEnumerable<ClipRecord>(input))
                if (item is not null && ClipLimits.Accepts(item.Kind, item.Payload.Length)) AddImported(item, false);
        }
        var queue = Path.Combine(_root, "outbox.jsonl");
        if (File.Exists(queue))
        {
            using var input = File.OpenText(queue);
            while (await input.ReadLineAsync() is { } line)
            {
                if (string.IsNullOrWhiteSpace(line)) continue;
                var item = JsonSerializer.Deserialize<ClipRecord>(line);
                if (item is not null && ClipLimits.Accepts(item.Kind, item.Payload.Length)) AddImported(item, true);
            }
        }
        File.WriteAllText(marker, "Legacy source files retained for recovery.");
    }

    void AddImported(ClipRecord item, bool queue)
    {
        var blob = Convert.ToHexString(SHA256.HashData(item.Payload));
        var existing = _history.Concat(_outbox).FirstOrDefault(x => x.Blob == blob && x.CreatedAt == item.CreatedAt);
        if (existing is not null)
        {
            if (queue && !_outbox.Any(x => x.Id == existing.Id))
            {
                _outbox.Add(existing);
                Trim(_outbox, ClipLimits.OutboxCount);
                Commit();
            }
            return;
        }
        Add(item, queue);
        _history.Sort((a, b) => b.CreatedAt.CompareTo(a.CreatedAt));
        Commit();
    }
}
