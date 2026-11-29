package main

import (
	"bytes"
	"path/filepath"
	"testing"
	"time"
)

func TestQueueCountAndExpiredPayloadRelease(t *testing.T) {
	s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
	key := deviceKey("owner", "phone")
	for i := 0; i < maxQueueCount+20; i++ {
		s.enqueueLocked(key, queued{data: []byte{byte(i)}, expires: time.Now().Add(time.Hour)})
	}
	if len(s.queues[key]) != maxQueueCount || s.queuedCount != maxQueueCount || s.queuedBytes != maxQueueCount {
		t.Fatal("queue count not bounded or accounting incorrect")
	}
	if s.queues[key][0].data[0] != 20 {
		t.Fatal("oldest item not evicted")
	}
	backing := s.queues[key]
	s.expireQueuesLocked(time.Now().Add(2 * time.Hour))
	if len(s.queues) != 0 || s.queuedBytes != 0 || s.queuedCount != 0 {
		t.Fatal("expired queue retained")
	}
	for _, item := range backing {
		if item.data != nil {
			t.Fatal("backing slice retains ciphertext")
		}
	}
}

func TestQueueByteAndGlobalBudgets(t *testing.T) {
	s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
	data := bytes.Repeat([]byte{1}, 12*1024*1024)
	for _, key := range []string{"a", "b", "c", "d"} {
		for i := 0; i < 4; i++ {
			s.enqueueLocked(key, queued{data: data, expires: time.Now().Add(time.Hour)})
		}
	}
	if s.queuedBytes > maxTotalQueueBytes {
		t.Fatal("global byte limit exceeded")
	}
	var total int64
	for _, queue := range s.queues {
		var size int
		for _, item := range queue {
			size += len(item.data)
		}
		if size > maxQueueBytes {
			t.Fatal("device byte limit exceeded")
		}
		total += int64(size)
	}
	if total != s.queuedBytes {
		t.Fatal("global byte accounting drift")
	}
	for key := range s.queues {
		s.dropQueueLocked(key)
	}
	if s.queuedBytes != 0 || s.queuedCount != 0 {
		t.Fatal("queue removal accounting drift")
	}
}

func TestQueueGlobalCountAndAccountIsolation(t *testing.T) {
	s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
	for i := 0; i < maxTotalQueueCount+100; i++ {
		s.enqueueLocked(string(rune(i)), queued{data: []byte{1}, expires: time.Now().Add(time.Hour)})
	}
	if s.queuedCount != maxTotalQueueCount {
		t.Fatal("global item limit exceeded")
	}
	if deviceKey("alice", "phone") == deviceKey("bob", "phone") {
		t.Fatal("accounts share a device queue")
	}
}
