package protocol

import "testing"

func TestSealOpenAndSignature(t *testing.T) {
	a, err := NewIdentity("a")
	if err != nil {
		t.Fatal(err)
	}
	b, err := NewIdentity("b")
	if err != nil {
		t.Fatal(err)
	}
	ka, err := SharedKey(a.ExchangePrivate, b.ExchangePublic)
	if err != nil {
		t.Fatal(err)
	}
	kb, err := SharedKey(b.ExchangePrivate, a.ExchangePublic)
	if err != nil {
		t.Fatal(err)
	}
	if string(ka) != string(kb) {
		t.Fatal("X25519 keys differ")
	}
	nonce, sealed, err := Seal(ka, []byte("clipboard"))
	if err != nil {
		t.Fatal(err)
	}
	plain, err := Open(kb, nonce, sealed)
	if err != nil || string(plain) != "clipboard" {
		t.Fatalf("open failed: %v", err)
	}
	sig := Sign(a.SignPrivate, sealed)
	if !Verify(a.SignPublic, sealed, sig) {
		t.Fatal("signature rejected")
	}
	sealed[0] ^= 1
	if _, err := Open(kb, nonce, sealed); err == nil {
		t.Fatal("tampered ciphertext accepted")
	}
}
