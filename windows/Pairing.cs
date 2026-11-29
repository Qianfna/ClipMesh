using System.Text;
using System.Text.Json;

namespace ClipMesh.Windows;

public sealed record PairingPayload(string Endpoint, string DeviceId, string Token, string EncryptionKey, string SigningPublicKey)
{
    public string ToUri()
    {
        var json = JsonSerializer.Serialize(this, new JsonSerializerOptions { PropertyNamingPolicy = JsonNamingPolicy.CamelCase });
        var encoded = Convert.ToBase64String(Encoding.UTF8.GetBytes(json)).TrimEnd('=').Replace('+', '-').Replace('/', '_');
        return $"clipmesh://pair?data={Uri.EscapeDataString(encoded)}";
    }
    public static PairingPayload? Parse(string value)
    {
        if (!Uri.TryCreate(value, UriKind.Absolute, out var uri) || uri.Scheme != "clipmesh" || uri.Host != "pair") return null;
        var data = uri.Query.TrimStart('?').Split('&', StringSplitOptions.RemoveEmptyEntries).Select(part => part.Split('=', 2)).Where(parts => parts.Length == 2 && parts[0] == "data").Select(parts => Uri.UnescapeDataString(parts[1])).FirstOrDefault(); if (string.IsNullOrWhiteSpace(data)) return null;
        try { var bytes = Convert.FromBase64String(data.Replace('-', '+').Replace('_', '/') + new string('=', (4 - data.Length % 4) % 4)); return JsonSerializer.Deserialize<PairingPayload>(Encoding.UTF8.GetString(bytes), new JsonSerializerOptions { PropertyNameCaseInsensitive = true }); } catch { return null; }
    }
}
