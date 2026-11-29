package main

import (
	"encoding/binary"
	"net"
	"strconv"
	"strings"
	"time"
)

const mdnsGroup = "224.0.0.251:5353"

func localIPv4() net.IP {
	interfaces, _ := net.Interfaces()
	for _, iface := range interfaces {
		if iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
			continue
		}
		addresses, _ := iface.Addrs()
		for _, address := range addresses {
			if ip, _, err := net.ParseCIDR(address.String()); err == nil && ip.To4() != nil {
				return ip.To4()
			}
		}
	}
	return net.IPv4(127, 0, 0, 1)
}

func dnsName(name string) []byte {
	var out []byte
	for _, label := range strings.Split(strings.TrimSuffix(name, "."), ".") {
		out = append(out, byte(len(label)))
		out = append(out, label...)
	}
	return append(out, 0)
}
func dnsRecord(name string, kind uint16, ttl uint32, data []byte) []byte {
	out := append(dnsName(name), 0, 0, 0, 0, 0, 0, 0, 0)
	binary.BigEndian.PutUint16(out[len(out)-8:], kind)
	binary.BigEndian.PutUint16(out[len(out)-6:], 1)
	binary.BigEndian.PutUint32(out[len(out)-4:], ttl)
	length := make([]byte, 2)
	binary.BigEndian.PutUint16(length, uint16(len(data)))
	out = append(out, length...)
	return append(out, data...)
}
func mdnsPacket(port int, ip net.IP) []byte {
	service := "_clipmesh._tcp.local"
	instance := "ClipMesh Relay." + service
	host := "clipmesh.local"
	ptr := dnsRecord(service, 12, 120, dnsName(instance))
	srvData := make([]byte, 6)
	binary.BigEndian.PutUint16(srvData[4:], uint16(port))
	srvData = append(srvData, dnsName(host)...)
	srv := dnsRecord(instance, 33, 120, srvData)
	txtValue := []byte("path=/v1/connect")
	txt := dnsRecord(instance, 16, 120, append([]byte{byte(len(txtValue))}, txtValue...))
	ipv4 := dnsRecord(host, 1, 120, []byte(ip.To4()))
	packet := make([]byte, 12)
	binary.BigEndian.PutUint16(packet[2:], 0x8400)
	binary.BigEndian.PutUint16(packet[6:], 4)
	return append(packet, append(append(ptr, srv...), append(txt, ipv4...)...)...)
}
func startMDNSAdvertiser(port int) func() {
	conn, err := net.DialUDP("udp4", nil, &net.UDPAddr{IP: net.ParseIP("224.0.0.251"), Port: 5353})
	if err != nil {
		return func() {}
	}
	stop := make(chan struct{})
	packet := mdnsPacket(port, localIPv4())
	go func() {
		ticker := time.NewTicker(30 * time.Second)
		defer ticker.Stop()
		defer conn.Close()
		for {
			_, _ = conn.WriteToUDP(packet, &net.UDPAddr{IP: net.ParseIP("224.0.0.251"), Port: 5353})
			select {
			case <-ticker.C:
			case <-stop:
				return
			}
		}
	}()
	return func() { close(stop) }
}

func listenPort(address string) int {
	_, value, err := net.SplitHostPort(address)
	if err != nil {
		return 8787
	}
	port, err := strconv.Atoi(value)
	if err != nil {
		return 8787
	}
	return port
}
