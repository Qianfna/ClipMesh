package main

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"net/http"
	"net/http/httptest"
	"net/url"
	"path/filepath"
	"strings"
	"testing"
	"time"

	"nhooyr.io/websocket"
)

func TestWebSocketAccountIsolationAndOfflineDelivery(t *testing.T) {
	s := newServer(filepath.Join(t.TempDir(), "accounts.json"))
	s.tokens["alice-test"] = "alice"
	s.tokens["bob-test"] = "bob"
	phoneKey, _, _ := ed25519.GenerateKey(rand.Reader)
	bobKey, _, _ := ed25519.GenerateKey(rand.Reader)
	sourceKey, sourcePrivate, _ := ed25519.GenerateKey(rand.Reader)
	s.publicKeys["alice"] = map[string]ed25519.PublicKey{"phone": phoneKey, "desktop": sourceKey}
	s.publicKeys["bob"] = map[string]ed25519.PublicKey{"phone": bobKey}
	mux := http.NewServeMux()
	mux.HandleFunc("/v1/connect", s.connect)
	mux.HandleFunc("/health", s.health)
	server := httptest.NewServer(mux)
	defer server.Close()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	connect := func(id, token string, key ed25519.PublicKey) *websocket.Conn {
		t.Helper()
		query := url.Values{"device_id": {id}, "token": {token}, "signing_public_key": {base64.StdEncoding.EncodeToString(key)}}
		conn, _, err := websocket.Dial(ctx, "ws"+strings.TrimPrefix(server.URL, "http")+"/v1/connect?"+query.Encode(), nil)
		if err != nil {
			t.Fatal(err)
		}
		t.Cleanup(func() { _ = conn.CloseNow() })
		return conn
	}
	// Two accounts register the same device ID. One is online, the intended peer is offline.
	bob := connect("phone", "bob-test", bobKey)
	defer bob.CloseNow()
	source := connect("desktop", "alice-test", sourceKey)
	defer source.CloseNow()
	raw, _ := json.Marshal(signedTestEnvelope(t, "desktop", sourcePrivate))
	if err := source.Write(ctx, websocket.MessageText, raw); err != nil {
		t.Fatal(err)
	}
	deadline := time.Now().Add(2 * time.Second)
	for {
		s.mu.Lock()
		queued := len(s.queues[deviceKey("alice", "phone")])
		bobQueued := len(s.queues[deviceKey("bob", "phone")])
		s.mu.Unlock()
		if bobQueued != 0 {
			t.Fatal("message queued for wrong account")
		}
		if queued == 1 {
			break
		}
		if time.Now().After(deadline) {
			t.Fatal("offline message not queued for correct account")
		}
		time.Sleep(time.Millisecond)
	}
	phone := connect("phone", "alice-test", phoneKey)
	defer phone.CloseNow()
	_, received, err := phone.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	if string(received) != string(raw) {
		t.Fatal("offline delivery changed envelope")
	}
	second := signedTestEnvelope(t, "desktop", sourcePrivate)
	second.ID = "second"
	// Re-sign after changing the ID.
	canonical := "clip|second|desktop|1700000000000|1700000000000-device-clip-1|text|text/plain|" + second.Nonce + "|" + second.Ciphertext
	second.Signature = base64.StdEncoding.EncodeToString(ed25519.Sign(sourcePrivate, []byte(canonical)))
	raw, _ = json.Marshal(second)
	if err := source.Write(ctx, websocket.MessageText, raw); err != nil {
		t.Fatal(err)
	}
	_, received, err = phone.Read(ctx)
	if err != nil || string(received) != string(raw) {
		t.Fatal("online delivery failed", err)
	}
	s.mu.Lock()
	if len(s.queues) != 0 || s.queuedBytes != 0 || len(s.clients) != 3 {
		t.Error("queue accounting or same-ID connections corrupted")
	}
	s.mu.Unlock()
	bobCtx, bobCancel := context.WithTimeout(context.Background(), 100*time.Millisecond)
	defer bobCancel()
	if _, leaked, err := bob.Read(bobCtx); err == nil {
		t.Fatalf("cross-account envelope leaked (%d bytes)", len(leaked))
	}
	response, err := http.Get(server.URL + "/health")
	if err != nil {
		t.Fatal(err)
	}
	defer response.Body.Close()
	if response.StatusCode != http.StatusOK {
		t.Fatal("health check failed")
	}
}
