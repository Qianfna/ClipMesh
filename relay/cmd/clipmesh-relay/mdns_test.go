package main

import (
	"encoding/binary"
	"net"
	"testing"
)

func TestMDNSPacketHasServiceRecords(t *testing.T) {
	packet := mdnsPacket(8787, net.IPv4(192, 168, 1, 10))
	if len(packet) < 12 || binary.BigEndian.Uint16(packet[2:4]) != 0x8400 {
		t.Fatal("invalid mDNS response header")
	}
	if binary.BigEndian.Uint16(packet[6:8]) != 4 {
		t.Fatal("expected PTR, SRV, TXT and A records")
	}
}
