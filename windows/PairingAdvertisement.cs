using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Buffers.Binary;

namespace ClipMesh.Windows;

// Small mDNS/DNS-SD responder, active only during the short pairing window.
public sealed class PairingAdvertisement : IDisposable
{
    readonly CancellationTokenSource _stop = new();
    readonly List<UdpClient> _sockets = new();
    readonly List<Task> _tasks = new();
    public PairingAdvertisement(int port)
    {
        foreach (var network in NetworkInterface.GetAllNetworkInterfaces().Where(x => x.OperationalStatus == OperationalStatus.Up && x.NetworkInterfaceType != NetworkInterfaceType.Loopback))
        foreach (var address in network.GetIPProperties().UnicastAddresses.Where(x => x.Address.AddressFamily == AddressFamily.InterNetwork && !IPAddress.IsLoopback(x.Address)))
        {
            UdpClient? socket = null;
            try
            {
                socket = new UdpClient(AddressFamily.InterNetwork);
                socket.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
                socket.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastTimeToLive, 255);
                socket.Client.Bind(new IPEndPoint(IPAddress.Any, 5353));
                socket.JoinMulticastGroup(IPAddress.Parse("224.0.0.251"), address.Address);
                socket.Client.SetSocketOption(SocketOptionLevel.IP, SocketOptionName.MulticastInterface, address.Address.GetAddressBytes());
                _sockets.Add(socket);
                var packet = Packet(port, address.Address);
                _tasks.Add(ReceiveAsync(socket, packet));
                _tasks.Add(AnnounceAsync(socket, packet));
            }
            catch (SocketException) { socket?.Dispose(); }
        }
    }
    async Task ReceiveAsync(UdpClient socket, byte[] packet)
    {
        try
        {
            while (!_stop.IsCancellationRequested)
            {
                var request = await socket.ReceiveAsync(_stop.Token);
                if (request.Buffer.Length < 12 || (request.Buffer[2] & 0x80) != 0) continue;
                if (System.Text.Encoding.ASCII.GetString(request.Buffer).Contains("_clipmesh-pair", StringComparison.Ordinal))
                    await socket.SendAsync(packet, new IPEndPoint(IPAddress.Parse("224.0.0.251"), 5353), _stop.Token);
            }
        }
        catch (Exception ex) when (ex is SocketException or OperationCanceledException or ObjectDisposedException) { }
    }
    async Task AnnounceAsync(UdpClient socket, byte[] packet)
    {
        try
        {
            while (!_stop.IsCancellationRequested)
            {
                await socket.SendAsync(packet, new IPEndPoint(IPAddress.Parse("224.0.0.251"), 5353), _stop.Token);
                await Task.Delay(TimeSpan.FromSeconds(15), _stop.Token);
            }
        }
        catch (Exception ex) when (ex is SocketException or OperationCanceledException or ObjectDisposedException) { }
    }
    static byte[] Name(string name) => name.Split('.').SelectMany(x => new[] { (byte)x.Length }.Concat(System.Text.Encoding.ASCII.GetBytes(x))).Append((byte)0).ToArray();
    static byte[] Record(string name, ushort type, byte[] data)
    {
        using var stream = new MemoryStream(); stream.Write(Name(name));
        Span<byte> header = stackalloc byte[10];
        BinaryPrimitives.WriteUInt16BigEndian(header, type); BinaryPrimitives.WriteUInt16BigEndian(header[2..], 1);
        BinaryPrimitives.WriteUInt32BigEndian(header[4..], 30); BinaryPrimitives.WriteUInt16BigEndian(header[8..], (ushort)data.Length);
        stream.Write(header); stream.Write(data); return stream.ToArray();
    }
    public static byte[] Packet(int port, IPAddress address)
    {
        var service = "_clipmesh-pair._tcp.local";
        var suffix = Convert.ToHexString(address.GetAddressBytes()).ToLowerInvariant();
        var computer = new string(Environment.MachineName.Where(char.IsAsciiLetterOrDigit).Take(24).ToArray());
        var instance = "ClipMesh-" + computer + "-" + suffix + "." + service; var host = "clipmesh-pair-" + suffix + ".local";
        var srv = new byte[6]; BinaryPrimitives.WriteUInt16BigEndian(srv.AsSpan(4), (ushort)port);
        var txt = System.Text.Encoding.ASCII.GetBytes("protocol=clipmesh-jpake-v1");
        var header = new byte[12]; header[2] = 0x84; header[7] = 4;
        return header.Concat(Record(service, 12, Name(instance))).Concat(Record(instance, 33, srv.Concat(Name(host)).ToArray()))
            .Concat(Record(instance, 16, new[] { (byte)txt.Length }.Concat(txt).ToArray())).Concat(Record(host, 1, address.GetAddressBytes())).ToArray();
    }
    public void Dispose() { _stop.Cancel(); foreach (var socket in _sockets) socket.Dispose(); }
}
