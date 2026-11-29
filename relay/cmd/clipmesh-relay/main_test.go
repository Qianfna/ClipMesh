package main

import (
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"fmt"
	"path/filepath"
	"testing"
)

func signedTestEnvelope(t *testing.T, deviceID string, private ed25519.PrivateKey) envelope {
	t.Helper()
	_, _, _ = ed25519.GenerateKey(rand.Reader)
	e := envelope{Type: "clip", ID: "clip-1", SourceDeviceID: deviceID, CreatedAt: 1700000000000, OrderKey: "1700000000000-device-clip-1", Kind: "text", MimeType: "text/plain", Ciphertext: base64.StdEncoding.EncodeToString([]byte("cipher")), Nonce: base64.StdEncoding.EncodeToString(make([]byte, 12))}
	canonical := fmt.Sprintf("%s|%s|%s|%d|%s|%s|%s|%s|%s", e.Type, e.ID, e.SourceDeviceID, e.CreatedAt, e.OrderKey, e.Kind, e.MimeType, e.Nonce, e.Ciphertext)
	e.Signature = base64.StdEncoding.EncodeToString(ed25519.Sign(private, []byte(canonical)))
	return e
}

func TestValidEnvelopeRejectsTampering(t *testing.T) {
	public, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	e := signedTestEnvelope(t, "device", private)
	if !validEnvelope(e, "device", public) {
		t.Fatal("valid envelope rejected")
	}
	e.Ciphertext = base64.StdEncoding.EncodeToString([]byte("tampered"))
	if validEnvelope(e, "device", public) {
		t.Fatal("tampered envelope accepted")
	}
	if validEnvelope(e, "other-device", public) {
		t.Fatal("wrong source accepted")
	}
}

func TestPasswordHashRoundTrip(t *testing.T) {
	stored := hashPassword("correct-horse-battery")
	if !checkPassword(stored, "correct-horse-battery") {
		t.Fatal("correct password rejected")
	}
	if checkPassword(stored, "wrong-password") {
		t.Fatal("wrong password accepted")
	}
}
func TestDeviceKeysReloadFromDisk(t *testing.T) {
	dir := t.TempDir()
	first := newServer(filepath.Join(dir, "accounts.json"))
	public, _, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		t.Fatal(err)
	}
	first.publicKeys["user@example.com"] = map[string]ed25519.PublicKey{"phone": public}
	first.saveKeys()
	second := newServer(filepath.Join(dir, "accounts.json"))
	if _, ok := second.publicKeys["user@example.com"]["phone"]; !ok {
		t.Fatal("device key was not reloaded")
	}
}
