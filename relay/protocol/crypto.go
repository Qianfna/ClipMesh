// Package protocol contains the device-side primitives used to build and
// verify ClipMesh envelopes. The relay never calls Open: it only forwards the
// opaque result of Seal.
package protocol

import (
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"encoding/base64"
	"fmt"

	"golang.org/x/crypto/chacha20poly1305"
	"golang.org/x/crypto/curve25519"
)

type Identity struct {
	DeviceID        string
	SignPrivate     ed25519.PrivateKey
	SignPublic      ed25519.PublicKey
	ExchangePrivate [32]byte
	ExchangePublic  [32]byte
}

func NewIdentity(deviceID string) (Identity, error) {
	pub, private, err := ed25519.GenerateKey(rand.Reader)
	if err != nil {
		return Identity{}, err
	}
	var secret [32]byte
	if _, err = rand.Read(secret[:]); err != nil {
		return Identity{}, err
	}
	public, err := curve25519.X25519(secret[:], curve25519.Basepoint)
	if err != nil {
		return Identity{}, err
	}
	var exchangePublic [32]byte
	copy(exchangePublic[:], public)
	return Identity{DeviceID: deviceID, SignPrivate: private, SignPublic: pub, ExchangePrivate: secret, ExchangePublic: exchangePublic}, nil
}

func SharedKey(private [32]byte, peerPublic [32]byte) ([]byte, error) {
	shared, err := curve25519.X25519(private[:], peerPublic[:])
	if err != nil {
		return nil, err
	}
	derived := sha256.Sum256(append([]byte("clipmesh-v1"), shared...))
	return derived[:], nil
}

func Seal(key, plaintext []byte) (nonce, ciphertext []byte, err error) {
	aead, err := chacha20poly1305.New(key)
	if err != nil {
		return nil, nil, err
	}
	nonce = make([]byte, aead.NonceSize())
	if _, err = rand.Read(nonce); err != nil {
		return nil, nil, err
	}
	return nonce, aead.Seal(nil, nonce, plaintext, nil), nil
}

func Open(key, nonce, ciphertext []byte) ([]byte, error) {
	aead, err := chacha20poly1305.New(key)
	if err != nil {
		return nil, err
	}
	return aead.Open(nil, nonce, ciphertext, nil)
}

func Sign(private ed25519.PrivateKey, message []byte) []byte { return ed25519.Sign(private, message) }
func Verify(public ed25519.PublicKey, message, signature []byte) bool {
	return ed25519.Verify(public, message, signature)
}

func EncodeKey(key []byte) string { return base64.RawURLEncoding.EncodeToString(key) }
func DecodeKey(value string) ([]byte, error) {
	b, err := base64.RawURLEncoding.DecodeString(value)
	if err != nil {
		return nil, fmt.Errorf("decode key: %w", err)
	}
	return b, nil
}
