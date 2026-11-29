package main

import (
	"bytes"
	"crypto/ed25519"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"net/http/httptest"
	"strconv"
	"strings"
	"testing"
	"time"
)

func adminRequest(t *testing.T, s *server, path string, body any, nonce string) *httptest.ResponseRecorder {
	t.Helper()
	method := "GET"
	var raw []byte
	if body != nil {
		method = "POST"
		raw, _ = json.Marshal(body)
	}
	r := httptest.NewRequest(method, "http://localhost/internal/admin/"+path, bytes.NewReader(raw))
	at := strconv.FormatInt(time.Now().Unix(), 10)
	if nonce == "" {
		nonce = digest(randomToken())[:32]
	}
	canonical := method + "\n" + r.URL.Path + "\n" + at + "\n" + nonce + "\n" + digest(string(raw))
	mac := hmac.New(sha256.New, s.adminKey)
	mac.Write([]byte(canonical))
	r.Header.Set("X-Admin-Time", at)
	r.Header.Set("X-Admin-Nonce", nonce)
	r.Header.Set("X-Admin-Signature", hex.EncodeToString(mac.Sum(nil)))
	w := httptest.NewRecorder()
	s.routes().ServeHTTP(w, r)
	return w
}
func TestAdminRequiresIndependentSigningAndRejectsReplay(t *testing.T) {
	s, _ := fixture(t)
	s.adminKey = bytes.Repeat([]byte("k"), 32)
	for _, path := range []string{"overview", "invites"} {
		r := httptest.NewRequest("GET", "http://localhost/internal/admin/"+path, nil)
		r.Header.Set("Authorization", "Bearer ordinary-app-token")
		w := httptest.NewRecorder()
		s.routes().ServeHTTP(w, r)
		if w.Code == 200 {
			t.Fatal("application token authorized admin")
		}
	}
	nonce := strings.Repeat("a", 32)
	if w := adminRequest(t, s, "overview", nil, nonce); w.Code != 200 {
		t.Fatal(w.Body.String())
	}
	if w := adminRequest(t, s, "overview", nil, nonce); w.Code != 403 {
		t.Fatal("replay accepted")
	}
}
func TestAdminInviteLifecycleAndNoCodeInOverview(t *testing.T) {
	s, _ := fixture(t)
	s.adminKey = bytes.Repeat([]byte("k"), 32)
	w := adminRequest(t, s, "invites", map[string]int{"count": 2}, "")
	if w.Code != 201 {
		t.Fatal(w.Body.String())
	}
	var result struct{ Codes []string }
	json.Unmarshal(w.Body.Bytes(), &result)
	if len(result.Codes) != 2 {
		t.Fatal("wrong invite count")
	}
	overview := adminRequest(t, s, "overview", nil, "")
	for _, code := range result.Codes {
		if bytes.Contains(overview.Body.Bytes(), []byte(code)) {
			t.Fatal("raw invite exposed in history")
		}
	}
	if w = adminRequest(t, s, "invites/revoke", map[string]string{"id": digest(result.Codes[0])}, ""); w.Code != 200 {
		t.Fatal(w.Body.String())
	}
	if _, exists := s.data.Invites[digest(result.Codes[0])]; exists {
		t.Fatal("invitation not revoked")
	}
}
func TestAdminDisableAndResetRevokeSessionsButKeepPairing(t *testing.T) {
	s, h := fixture(t)
	s.adminKey = bytes.Repeat([]byte("k"), 32)
	provision(t, s, "alice")
	_, private, _ := ed25519.GenerateKey(rand.Reader)
	token := loginTest(t, s, h, "alice", "desktop", private)
	w := adminRequest(t, s, "accounts", map[string]string{"username": "alice", "action": "disable"}, "")
	if w.Code != 200 {
		t.Fatal(w.Body.String())
	}
	request(t, h, "devices", token, nil, 401)
	if !s.data.Accounts["alice"].Disabled || len(s.data.Accounts["alice"].Devices) != 1 {
		t.Fatal("disable affected identity or failed")
	}
	adminRequest(t, s, "accounts", map[string]string{"username": "alice", "action": "enable"}, "")
	token = loginTest(t, s, h, "alice", "desktop", private)
	w = adminRequest(t, s, "accounts", map[string]string{"username": "alice", "action": "reset-password", "password": "brand-new-long-password"}, "")
	if w.Code != 200 {
		t.Fatal(w.Body.String())
	}
	request(t, h, "devices", token, nil, 401)
	if !passwordOK(s.data.Accounts["alice"].Password, "brand-new-long-password") || !s.data.Accounts["alice"].Devices["desktop"].Approved {
		t.Fatal("password reset corrupted trust or password")
	}
	overview := adminRequest(t, s, "overview", nil, "")
	if bytes.Contains(overview.Body.Bytes(), []byte("passwordHash")) || bytes.Contains(overview.Body.Bytes(), []byte(token)) {
		t.Fatal("password/session secret in admin overview")
	}
}
