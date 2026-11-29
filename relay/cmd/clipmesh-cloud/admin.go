package main

import (
	"bytes"
	"crypto/hmac"
	"crypto/sha256"
	"encoding/hex"
	"encoding/json"
	"io"
	"net/http"
	"sort"
	"strconv"
	"strings"
	"time"
)

// The public application's credentials NEVER authorize these endpoints. Only
// the isolated administration service holds the server-generated signing key.
func (s *server) adminOnly(next http.HandlerFunc) http.HandlerFunc {
	return func(w http.ResponseWriter, r *http.Request) {
		if len(s.adminKey) < 32 {
			fail(w, 403, "administrator access denied")
			return
		}
		timestamp := r.Header.Get("X-Admin-Time")
		nonce := r.Header.Get("X-Admin-Nonce")
		sig, err := hex.DecodeString(r.Header.Get("X-Admin-Signature"))
		at, parseErr := strconv.ParseInt(timestamp, 10, 64)
		if err != nil || parseErr != nil || at < time.Now().Unix()-60 || at > time.Now().Unix()+60 || len(nonce) != 32 {
			fail(w, 403, "administrator access denied")
			return
		}
		body, err := io.ReadAll(http.MaxBytesReader(w, r.Body, 16*1024))
		if err != nil {
			fail(w, 413, "request too large")
			return
		}
		defer clear(body)
		canonical := r.Method + "\n" + r.URL.Path + "\n" + timestamp + "\n" + nonce + "\n" + digest(string(body))
		mac := hmac.New(sha256.New, s.adminKey)
		mac.Write([]byte(canonical))
		if !hmac.Equal(sig, mac.Sum(nil)) {
			fail(w, 403, "administrator access denied")
			return
		}
		s.mu.Lock()
		if s.adminNonces == nil {
			s.adminNonces = map[string]int64{}
		}
		for n, expiry := range s.adminNonces {
			if expiry < time.Now().Unix() {
				delete(s.adminNonces, n)
			}
		}
		_, replayed := s.adminNonces[nonce]
		if replayed || len(s.adminNonces) >= 4096 {
			s.mu.Unlock()
			fail(w, 403, "administrator access denied")
			return
		}
		s.adminNonces[nonce] = time.Now().Unix() + 120
		s.mu.Unlock()
		r.Body = io.NopCloser(bytes.NewReader(body))
		next(w, r)
	}
}
func (s *server) adminOverview(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	accounts := []map[string]any{}
	invites := []map[string]any{}
	now := time.Now().Unix()
	for name, a := range s.data.Accounts {
		devices := []map[string]any{}
		sessions := 0
		for _, v := range s.data.Sessions {
			if v.User == name && v.Expires > now {
				sessions++
			}
		}
		for id, d := range a.Devices {
			devices = append(devices, map[string]any{"id": id, "name": d.Name, "approved": d.Approved, "online": s.peers[peerKey(name, id)] != nil})
		}
		sort.Slice(devices, func(i, j int) bool { return devices[i]["name"].(string) < devices[j]["name"].(string) })
		accounts = append(accounts, map[string]any{"username": name, "disabled": a.Disabled, "devices": devices, "sessions": sessions})
	}
	sort.Slice(accounts, func(i, j int) bool { return accounts[i]["username"].(string) < accounts[j]["username"].(string) })
	for hash, expiry := range s.data.Invites {
		if expiry > now {
			invites = append(invites, map[string]any{"id": hash, "expiresAt": expiry})
		}
	}
	sort.Slice(invites, func(i, j int) bool { return invites[i]["expiresAt"].(int64) > invites[j]["expiresAt"].(int64) })
	answer(w, 200, map[string]any{"accounts": accounts, "invitations": invites, "onlineDevices": len(s.peers), "payloadPersistence": false})
}
func (s *server) adminInvite(w http.ResponseWriter, r *http.Request) {
	var in struct{ Count int }
	if !decode(w, r, &in) {
		return
	}
	if in.Count < 1 || in.Count > 20 {
		fail(w, 400, "count must be 1-20")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, expiry := range s.data.Invites {
		if expiry < time.Now().Unix() {
			delete(s.data.Invites, k)
		}
	}
	if len(s.data.Invites)+in.Count > 1000 {
		fail(w, 429, "invitation limit")
		return
	}
	codes := []string{}
	expiry := time.Now().Add(24 * time.Hour).Unix()
	for i := 0; i < in.Count; i++ {
		code := randomToken()
		codes = append(codes, code)
		s.data.Invites[digest(code)] = expiry
	}
	if s.save() != nil {
		for _, code := range codes {
			delete(s.data.Invites, digest(code))
		}
		fail(w, 503, "storage unavailable")
		return
	}
	answer(w, 201, map[string]any{"codes": codes, "expiresAt": expiry})
}
func (s *server) adminInviteRevoke(w http.ResponseWriter, r *http.Request) {
	var in struct{ ID string }
	if !decode(w, r, &in) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	expiry, ok := s.data.Invites[in.ID]
	if !ok {
		fail(w, 404, "invitation not found")
		return
	}
	delete(s.data.Invites, in.ID)
	if s.save() != nil {
		s.data.Invites[in.ID] = expiry
		fail(w, 503, "storage unavailable")
		return
	}
	answer(w, 200, map[string]string{"status": "revoked"})
}
func (s *server) adminAccount(w http.ResponseWriter, r *http.Request) {
	var in struct{ Username, Action, Password, DeviceID string }
	if !decode(w, r, &in) {
		return
	}
	in.Username = strings.ToLower(strings.TrimSpace(in.Username))
	if in.Action == "reset-password" && (len(in.Password) < 12 || len(in.Password) > 256) {
		fail(w, 400, "password must be 12-256 bytes")
		return
	}
	var hashed string
	if in.Action == "reset-password" {
		select {
		case s.hashSlots <- struct{}{}:
			defer func() { <-s.hashSlots }()
		default:
			fail(w, 429, "busy")
			return
		}
		hashed = hashPassword(in.Password)
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	a := s.data.Accounts[in.Username]
	if a == nil {
		fail(w, 404, "account not found")
		return
	}
	before, _ := json.Marshal(s.data)
	switch in.Action {
	case "disable":
		a.Disabled = true
	case "enable":
		a.Disabled = false
	case "reset-password":
		a.Password = hashed
	case "logout-all":
	case "revoke-device":
		if a.Devices[in.DeviceID] == nil {
			fail(w, 404, "device not found")
			return
		}
		a.Devices[in.DeviceID].Approved = false
	default:
		fail(w, 400, "invalid account operation")
		return
	}
	revoke := in.Action != "enable"
	if revoke {
		for key, v := range s.data.Sessions {
			if v.User == in.Username && (in.Action != "revoke-device" || v.DeviceID == in.DeviceID) {
				delete(s.data.Sessions, key)
			}
		}
	}
	if s.save() != nil {
		_ = json.Unmarshal(before, &s.data)
		fail(w, 503, "storage unavailable")
		return
	}
	if revoke {
		for key, p := range s.peers {
			if p.user == in.Username && (in.Action != "revoke-device" || p.id == in.DeviceID) {
				_ = p.ws.CloseNow()
				delete(s.peers, key)
			}
		}
	}
	answer(w, 200, map[string]string{"status": "updated", "lanPairing": "unchanged"})
}
