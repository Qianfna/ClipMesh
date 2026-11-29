// clipmesh-cloud is deliberately separate from the LAN relay: no payload queue,
// pairing listener, discovery, content database or content logging is installed.
package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/sha256"
	"crypto/subtle"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"flag"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"path/filepath"
	"regexp"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/argon2"
	"nhooyr.io/websocket"
)

const maxWire = 28 * 1024 * 1024

var usernamePattern = regexp.MustCompile(`^[a-z0-9][a-z0-9_.-]{2,63}$`)
var idPattern = regexp.MustCompile(`^[A-Za-z0-9_.-]{1,96}$`)

type device struct {
	Name      string `json:"name"`
	PublicKey string `json:"publicKey"`
	KeyTag    string `json:"keyTag"`
	Approved  bool   `json:"approved"`
}
type session struct {
	User     string `json:"user"`
	DeviceID string `json:"deviceId"`
	Expires  int64  `json:"expires"`
}
type account struct {
	Password string             `json:"passwordHash"`
	Devices  map[string]*device `json:"devices"`
	Disabled bool               `json:"disabled,omitempty"`
}
type state struct {
	Accounts map[string]*account `json:"accounts"`
	Invites  map[string]int64    `json:"inviteHashes"`
	Sessions map[string]session  `json:"sessions"`
}
type peer struct {
	ws              *websocket.Conn
	send            sync.Mutex
	token, user, id string
}
type bucket struct {
	Start time.Time
	Count int
}
type server struct {
	mu          sync.Mutex
	data        state
	file        string
	peers       map[string]*peer
	rate        map[string]bucket
	hashSlots   chan struct{}
	behindProxy bool
	deliveries  map[string]*delivery
	adminKey    []byte
	adminNonces map[string]int64
}

// Short-lived delivery bookkeeping contains IDs only, never envelopes/payloads.
type delivery struct {
	source  *peer
	targets map[string]bool
	total   int
	expires time.Time
}

func randomToken() string {
	b := make([]byte, 32)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return base64.RawURLEncoding.EncodeToString(b)
}
func digest(s string) string { b := sha256.Sum256([]byte(s)); return hex.EncodeToString(b[:]) }
func hashPassword(p string) string {
	salt := make([]byte, 16)
	if _, e := rand.Read(salt); e != nil {
		panic(e)
	}
	return base64.StdEncoding.EncodeToString(append(salt, argon2.IDKey([]byte(p), salt, 2, 64*1024, 2, 32)...))
}
func passwordOK(encoded, p string) bool {
	b, e := base64.StdEncoding.DecodeString(encoded)
	if e != nil || len(b) != 48 {
		return false
	}
	h := argon2.IDKey([]byte(p), b[:16], 2, 64*1024, 2, 32)
	return subtle.ConstantTimeCompare(h, b[16:]) == 1
}
func newServer(file string) (*server, error) {
	s := &server{file: file, peers: map[string]*peer{}, rate: map[string]bucket{}, hashSlots: make(chan struct{}, 2), deliveries: map[string]*delivery{}}
	s.data = state{map[string]*account{}, map[string]int64{}, map[string]session{}}
	b, e := os.ReadFile(file)
	if e == nil {
		e = json.Unmarshal(b, &s.data)
	}
	if e != nil && !os.IsNotExist(e) {
		return nil, e
	}
	if s.data.Accounts == nil || s.data.Invites == nil || s.data.Sessions == nil {
		return nil, fmt.Errorf("invalid account state")
	}
	return s, nil
}

// Caller holds mu. Atomic replacement prevents a crash from truncating accounts.
func (s *server) save() error {
	b, e := json.Marshal(s.data)
	if e != nil {
		return e
	}
	if e = os.MkdirAll(filepath.Dir(s.file), 0700); e != nil {
		return e
	}
	if e = os.WriteFile(s.file+".tmp", b, 0600); e != nil {
		return e
	}
	return os.Rename(s.file+".tmp", s.file)
}
func answer(w http.ResponseWriter, code int, v any) {
	w.Header().Set("Content-Type", "application/json")
	w.WriteHeader(code)
	_ = json.NewEncoder(w).Encode(v)
}
func fail(w http.ResponseWriter, code int, message string) {
	answer(w, code, map[string]string{"error": message})
}
func decode(w http.ResponseWriter, r *http.Request, v any) bool {
	r.Body = http.MaxBytesReader(w, r.Body, 16*1024)
	d := json.NewDecoder(r.Body)
	d.DisallowUnknownFields()
	if d.Decode(v) != nil || d.Decode(new(any)) != io.EOF {
		fail(w, 400, "invalid request")
		return false
	}
	return true
}
func (s *server) allowed(r *http.Request) bool {
	host, _, _ := net.SplitHostPort(r.RemoteAddr)
	k := r.URL.Path + "|" + host
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.rate) > 2048 {
		for key, b := range s.rate {
			if now.Sub(b.Start) > time.Minute {
				delete(s.rate, key)
			}
		}
	}
	if len(s.rate) > 4096 {
		return false
	}
	b := s.rate[k]
	if now.Sub(b.Start) > time.Minute {
		b = bucket{Start: now}
	}
	b.Count++
	s.rate[k] = b
	return b.Count <= 30
}
func (s *server) auth(r *http.Request) (session, string, bool) {
	token := strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")
	hash := digest(token)
	a, ok := s.data.Sessions[hash]
	if !ok || a.Expires <= time.Now().Unix() {
		return a, hash, false
	}
	u := s.data.Accounts[a.User]
	if u == nil || u.Disabled || u.Devices[a.DeviceID] == nil {
		return a, hash, false
	}
	if r.URL.Path != "/cloud/v1/connect" {
		pub, _ := base64.StdEncoding.DecodeString(u.Devices[a.DeviceID].PublicKey)
		proof, _ := base64.StdEncoding.DecodeString(r.Header.Get("X-ClipMesh-Proof"))
		canonical := "clipmesh-cloud-request|" + r.Method + "|" + r.URL.Path + "|" + token + "|" + r.Header.Get("X-ClipMesh-BodyHash")
		if !ed25519.Verify(pub, []byte(canonical), proof) {
			return a, hash, false
		}
	}
	return a, hash, true
}
func (s *server) authorized(a session) bool {
	u := s.data.Accounts[a.User]
	return u != nil && u.Devices[a.DeviceID] != nil && u.Devices[a.DeviceID].Approved
}
func peerKey(user, id string) string { return user + "/" + id }
func (s *server) routes() http.Handler {
	m := http.NewServeMux()
	m.HandleFunc("GET /health", func(w http.ResponseWriter, r *http.Request) {
		answer(w, 200, map[string]any{"status": "ok", "mode": "online-only", "payloadPersistence": false})
	})
	m.HandleFunc("POST /cloud/v1/register", s.register)
	m.HandleFunc("POST /cloud/v1/login", s.login)
	m.HandleFunc("GET /cloud/v1/devices", s.devices)
	m.HandleFunc("POST /cloud/v1/approve", s.approve)
	m.HandleFunc("POST /cloud/v1/revoke", s.revoke)
	m.HandleFunc("POST /cloud/v1/logout", s.logout)
	m.HandleFunc("POST /cloud/v1/invites", s.invite)
	m.HandleFunc("GET /cloud/v1/connect", s.connect)
	m.HandleFunc("GET /internal/admin/overview", s.adminOnly(s.adminOverview))
	m.HandleFunc("POST /internal/admin/invites", s.adminOnly(s.adminInvite))
	m.HandleFunc("POST /internal/admin/invites/revoke", s.adminOnly(s.adminInviteRevoke))
	m.HandleFunc("POST /internal/admin/accounts", s.adminOnly(s.adminAccount))
	return http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		var body []byte
		if r.Method == "POST" {
			var err error
			body, err = io.ReadAll(http.MaxBytesReader(w, r.Body, 16*1024))
			if err != nil {
				fail(w, 413, "request too large")
				return
			}
			defer clear(body)
			r.Body = io.NopCloser(bytes.NewReader(body))
		}
		r.Header.Set("X-ClipMesh-BodyHash", digest(string(body)))
		w.Header().Set("Cache-Control", "no-store")
		w.Header().Set("X-Content-Type-Options", "nosniff")
		if r.TLS == nil && !s.behindProxy {
			fail(w, 400, "TLS required")
			return
		}
		if r.URL.RawQuery != "" {
			fail(w, 400, "query credentials are not accepted")
			return
		}
		if r.Method == "POST" && !s.allowed(r) {
			fail(w, 429, "too many attempts")
			return
		}
		m.ServeHTTP(w, r)
	})
}
func (s *server) register(w http.ResponseWriter, r *http.Request) {
	var in struct{ Username, Password, Invite string }
	if !decode(w, r, &in) {
		return
	}
	in.Username = strings.ToLower(strings.TrimSpace(in.Username))
	if !usernamePattern.MatchString(in.Username) || len(in.Password) < 12 || len(in.Password) > 256 {
		fail(w, 400, "username: 3-64 letters/digits/_.-; password: 12-256 bytes")
		return
	}
	select {
	case s.hashSlots <- struct{}{}:
		defer func() { <-s.hashSlots }()
	default:
		fail(w, 429, "busy")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	h := digest(in.Invite)
	if s.data.Invites[h] <= time.Now().Unix() {
		fail(w, 403, "invitation required")
		return
	}
	if s.data.Accounts[in.Username] != nil {
		fail(w, 409, "account exists")
		return
	}
	if len(s.data.Accounts) >= 500 {
		fail(w, 429, "account limit")
		return
	}
	s.data.Accounts[in.Username] = &account{Password: hashPassword(in.Password), Devices: map[string]*device{}}
	expiry := s.data.Invites[h]
	delete(s.data.Invites, h)
	if s.save() != nil {
		delete(s.data.Accounts, in.Username)
		s.data.Invites[h] = expiry
		fail(w, 503, "account storage unavailable")
		return
	}
	answer(w, 201, map[string]string{"status": "created"})
}
func (s *server) login(w http.ResponseWriter, r *http.Request) {
	var in struct {
		Username, Password, DeviceID, Name, PublicKey, KeyTag, Proof string
		Time                                                         int64
	}
	if !decode(w, r, &in) {
		return
	}
	in.Username = strings.ToLower(strings.TrimSpace(in.Username))
	pub, e := base64.StdEncoding.DecodeString(in.PublicKey)
	if !idPattern.MatchString(in.DeviceID) || len(pub) != 32 || e != nil || len(in.KeyTag) != 64 || len(in.Name) > 80 || len(in.Password) > 256 {
		fail(w, 400, "invalid device")
		return
	}
	proof, _ := base64.StdEncoding.DecodeString(in.Proof)
	canonical := fmt.Sprintf("clipmesh-cloud-login|%s|%s|%s|%s|%d", in.Username, in.DeviceID, in.PublicKey, in.KeyTag, in.Time)
	if in.Time < time.Now().Unix()-180 || in.Time > time.Now().Unix()+180 || !ed25519.Verify(pub, []byte(canonical), proof) {
		fail(w, 401, "device proof required")
		return
	}
	select {
	case s.hashSlots <- struct{}{}:
		defer func() { <-s.hashSlots }()
	default:
		fail(w, 429, "busy")
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	u := s.data.Accounts[in.Username]
	if u == nil || u.Disabled || !passwordOK(u.Password, in.Password) {
		fail(w, 401, "invalid credentials")
		return
	}
	d := u.Devices[in.DeviceID]
	first := len(u.Devices) == 0
	if d != nil && (d.PublicKey != in.PublicKey || d.KeyTag != in.KeyTag) {
		fail(w, 409, "device identity changed; revoke its previous cloud identity first")
		return
	}
	if d == nil {
		if len(u.Devices) >= 16 {
			fail(w, 429, "device limit")
			return
		}
		for _, other := range u.Devices {
			if other.Approved && other.KeyTag != in.KeyTag {
				fail(w, 409, "pair locally with an approved device before cloud login")
				return
			}
		}
		d = &device{in.Name, in.PublicKey, in.KeyTag, first}
		u.Devices[in.DeviceID] = d
	}
	for key, a := range s.data.Sessions {
		if a.Expires < time.Now().Unix() || (a.User == in.Username && a.DeviceID == in.DeviceID) {
			delete(s.data.Sessions, key)
		}
	}
	token := randomToken()
	expiry := time.Now().Add(30 * 24 * time.Hour).Unix()
	s.data.Sessions[digest(token)] = session{in.Username, in.DeviceID, expiry}
	if s.save() != nil {
		delete(s.data.Sessions, digest(token))
		fail(w, 503, "account storage unavailable")
		return
	}
	if old := s.peers[peerKey(in.Username, in.DeviceID)]; old != nil {
		_ = old.ws.CloseNow()
	}
	answer(w, 200, map[string]any{"token": token, "approved": d.Approved, "firstDevice": first, "expiresAt": expiry})
}
func (s *server) devices(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	a, _, ok := s.auth(r)
	if !ok {
		fail(w, 401, "login required")
		return
	}
	u := s.data.Accounts[a.User]
	if u == nil {
		fail(w, 401, "login required")
		return
	}
	out := []map[string]any{}
	for id, d := range u.Devices {
		out = append(out, map[string]any{"deviceId": id, "name": d.Name, "publicKey": d.PublicKey, "keyTag": d.KeyTag, "approved": d.Approved, "online": s.peers[peerKey(a.User, id)] != nil})
	}
	answer(w, 200, out)
}
func (s *server) approve(w http.ResponseWriter, r *http.Request) {
	var in struct{ DeviceID, PublicKey string }
	if !decode(w, r, &in) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	a, _, ok := s.auth(r)
	if !ok || !s.authorized(a) {
		fail(w, 403, "approved device required")
		return
	}
	u := s.data.Accounts[a.User]
	d := u.Devices[in.DeviceID]
	if d == nil || d.PublicKey != in.PublicKey || d.KeyTag != u.Devices[a.DeviceID].KeyTag {
		fail(w, 409, "device changed or local pairing differs")
		return
	}
	d.Approved = true
	if s.save() != nil {
		d.Approved = false
		fail(w, 503, "storage unavailable")
		return
	}
	answer(w, 200, map[string]string{"status": "approved"})
}
func (s *server) revoke(w http.ResponseWriter, r *http.Request) {
	var in struct{ DeviceID, Password string }
	if !decode(w, r, &in) {
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	a, _, ok := s.auth(r)
	if !ok || !s.authorized(a) {
		fail(w, 403, "approved device required")
		return
	}
	u := s.data.Accounts[a.User]
	if len(in.Password) > 256 || !passwordOK(u.Password, in.Password) {
		fail(w, 401, "password verification failed")
		return
	}
	if in.DeviceID == a.DeviceID {
		fail(w, 400, "use logout for this device")
		return
	}
	d := u.Devices[in.DeviceID]
	if d == nil {
		fail(w, 404, "device not found")
		return
	}
	d.Approved = false
	for token, t := range s.data.Sessions {
		if t.User == a.User && t.DeviceID == in.DeviceID {
			delete(s.data.Sessions, token)
		}
	}
	if s.save() != nil {
		fail(w, 503, "storage unavailable")
		return
	}
	if p := s.peers[peerKey(a.User, in.DeviceID)]; p != nil {
		_ = p.ws.CloseNow()
		delete(s.peers, peerKey(a.User, in.DeviceID))
	}
	answer(w, 200, map[string]string{"status": "revoked", "lanPairing": "unchanged"})
}
func (s *server) logout(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	a, h, ok := s.auth(r)
	if !ok {
		fail(w, 401, "login required")
		return
	}
	delete(s.data.Sessions, h)
	if s.save() != nil {
		fail(w, 503, "storage unavailable")
		return
	}
	if p := s.peers[peerKey(a.User, a.DeviceID)]; p != nil && p.token == h {
		_ = p.ws.CloseNow()
	}
	answer(w, 200, map[string]string{"status": "logged out"})
}
func (s *server) invite(w http.ResponseWriter, r *http.Request) {
	// Invitations are a server-administrator operation, available only through
	// the local CLI. No application account, password or device approval grants
	// permission to mint them. Keep an explicit deny for older app versions.
	fail(w, http.StatusForbidden, "administrator operation; not available to application accounts")
}

type envelope struct {
	Type, ID, SourceDeviceID, OrderKey, Kind, MimeType, Ciphertext, Nonce, Signature string
	CreatedAt                                                                        int64
}

func validEnvelope(raw []byte, id string, public ed25519.PublicKey) (string, bool) {
	var e envelope
	if json.Unmarshal(raw, &e) != nil || e.Type != "clip" || e.SourceDeviceID != id || len(e.ID) > 96 || !idPattern.MatchString(e.ID) || e.CreatedAt <= 0 || len(e.OrderKey) > 256 || len(e.MimeType) > 128 {
		return "", false
	}
	limit := 5*1024*1024 + 16
	if e.Kind == "image" {
		limit = 20*1024*1024 + 16
	} else if e.Kind != "text" {
		return "", false
	}
	if len(e.Ciphertext) > base64.StdEncoding.EncodedLen(limit) {
		return "", false
	}
	ct, er := base64.StdEncoding.DecodeString(e.Ciphertext)
	nonce, en := base64.StdEncoding.DecodeString(e.Nonce)
	sig, es := base64.StdEncoding.DecodeString(e.Signature)
	if er != nil || en != nil || es != nil || len(ct) < 16 || len(ct) > limit || len(nonce) != 12 {
		return "", false
	}
	canonical := fmt.Sprintf("%s|%s|%s|%d|%s|%s|%s|%s|%s", e.Type, e.ID, e.SourceDeviceID, e.CreatedAt, e.OrderKey, e.Kind, e.MimeType, e.Nonce, e.Ciphertext)
	return e.ID, ed25519.Verify(public, []byte(canonical), sig)
}
func (p *peer) write(raw []byte) error {
	p.send.Lock()
	defer p.send.Unlock()
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	return p.ws.Write(ctx, websocket.MessageText, raw)
}
func (s *server) receipt(p *peer, raw []byte, public ed25519.PublicKey) bool {
	var in struct{ Type, ID, SourceDeviceID, Signature string }
	if json.Unmarshal(raw, &in) != nil || in.Type != "received" || !idPattern.MatchString(in.ID) || !idPattern.MatchString(in.SourceDeviceID) {
		return false
	}
	sig, _ := base64.StdEncoding.DecodeString(in.Signature)
	if !ed25519.Verify(public, []byte("clipmesh-cloud-received|"+in.ID+"|"+in.SourceDeviceID+"|"+p.id), sig) {
		return false
	}
	s.mu.Lock()
	a, exists := s.data.Sessions[p.token]
	if !exists || !s.authorized(a) || s.peers[peerKey(p.user, p.id)] != p {
		s.mu.Unlock()
		return false
	}
	key := peerKey(p.user, in.SourceDeviceID) + "/" + in.ID
	pending := s.deliveries[key]
	if pending == nil || pending.expires.Before(time.Now()) {
		delete(s.deliveries, key)
		s.mu.Unlock()
		return true
	}
	if _, expected := pending.targets[p.id]; !expected {
		s.mu.Unlock()
		return false
	}
	pending.targets[p.id] = true
	done := 0
	for _, received := range pending.targets {
		if received {
			done++
		}
	}
	if done != len(pending.targets) {
		s.mu.Unlock()
		return true
	}
	delete(s.deliveries, key)
	source := pending.source
	active := s.peers[peerKey(p.user, in.SourceDeviceID)] == source
	s.mu.Unlock()
	if active {
		ack, _ := json.Marshal(map[string]any{"type": "delivery", "id": in.ID, "delivered": done, "targets": pending.total})
		return source.write(ack) == nil
	}
	return true
}
func (s *server) connect(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	a, h, ok := s.auth(r)
	if !ok || !s.authorized(a) {
		s.mu.Unlock()
		fail(w, 401, "approved cloud login required")
		return
	}
	d := s.data.Accounts[a.User].Devices[a.DeviceID]
	public, _ := base64.StdEncoding.DecodeString(d.PublicKey)
	proof, _ := base64.StdEncoding.DecodeString(r.Header.Get("X-ClipMesh-Proof"))
	if !ed25519.Verify(public, []byte("clipmesh-cloud-connect|"+strings.TrimPrefix(r.Header.Get("Authorization"), "Bearer ")), proof) {
		s.mu.Unlock()
		fail(w, 401, "device proof required")
		return
	}
	if len(s.peers) >= 128 {
		s.mu.Unlock()
		fail(w, 429, "connection limit")
		return
	}
	s.mu.Unlock()
	ws, e := websocket.Accept(w, r, &websocket.AcceptOptions{OriginPatterns: []string{}})
	if e != nil {
		return
	}
	ws.SetReadLimit(maxWire)
	p := &peer{ws: ws, token: h, user: a.User, id: a.DeviceID}
	key := peerKey(a.User, a.DeviceID)
	s.mu.Lock()
	latest, _, valid := s.auth(r)
	if !valid || !s.authorized(latest) {
		s.mu.Unlock()
		_ = ws.CloseNow()
		return
	}
	old := s.peers[key]
	s.peers[key] = p
	s.mu.Unlock()
	if old != nil {
		_ = old.ws.CloseNow()
	}
	defer func() {
		s.mu.Lock()
		if s.peers[key] == p {
			delete(s.peers, key)
		}
		s.mu.Unlock()
		_ = ws.CloseNow()
	}()
	ctx, cancel := context.WithDeadline(context.Background(), time.Unix(a.Expires, 0))
	defer cancel()
	for {
		kind, raw, err := ws.Read(ctx)
		if err != nil {
			return
		}
		if kind != websocket.MessageText {
			return
		}
		if len(raw) < 2048 {
			var control struct{ Type string }
			_ = json.Unmarshal(raw, &control)
			if control.Type == "received" {
				if !s.receipt(p, raw, public) {
					return
				}
				clear(raw)
				continue
			}
		}
		id, valid := validEnvelope(raw, a.DeviceID, public)
		if !valid {
			_ = ws.Close(websocket.StatusPolicyViolation, "invalid signed envelope")
			return
		}
		s.mu.Lock()
		current, exists := s.data.Sessions[h]
		if !exists || !s.authorized(current) || s.peers[key] != p {
			s.mu.Unlock()
			return
		}
		targets := []*peer{}
		expected := map[string]bool{}
		all := 0
		for target, d := range s.data.Accounts[a.User].Devices {
			if target != a.DeviceID && d.Approved {
				all++
				if q := s.peers[peerKey(a.User, target)]; q != nil {
					targets = append(targets, q)
					expected[target] = false
				}
			}
		}
		for k, pending := range s.deliveries {
			if pending.expires.Before(time.Now()) {
				delete(s.deliveries, k)
			}
		}
		pendingKey := key + "/" + id
		// Forward to online recipients even when another approved device is offline.
		// Keep the full target count in receipts so offline delivery is never claimed.
		available := len(targets) > 0 && len(s.deliveries) < 128
		if available {
			s.deliveries[pendingKey] = &delivery{p, expected, all, time.Now().Add(20 * time.Second)}
		}
		s.mu.Unlock()
		if !available {
			ack, _ := json.Marshal(map[string]any{"type": "delivery", "id": id, "delivered": 0, "targets": all})
			if p.write(ack) != nil {
				return
			}
		} else {
			for _, target := range targets {
				if target.write(raw) != nil {
					s.mu.Lock()
					delete(s.deliveries, pendingKey)
					s.mu.Unlock()
					ack, _ := json.Marshal(map[string]any{"type": "delivery", "id": id, "delivered": 0, "targets": all})
					_ = p.write(ack)
					break
				}
			}
		}
		clear(raw)
	}
}
func main() {
	listen := flag.String("listen", ":8790", "listen address")
	file := flag.String("state", "./data/cloud-accounts.json", "account metadata only")
	proxy := flag.Bool("behind-tls-proxy", false, "dedicated port is reachable only through HTTPS ingress")
	inviteFile := flag.String("create-invite-file", "", "create a single-use 24h invitation in a private file and exit")
	adminKeyFile := flag.String("admin-key-file", "", "private internal management signing key file (optional)")
	flag.Parse()
	s, e := newServer(*file)
	if e != nil {
		log.Fatal("cannot load cloud account state")
	}
	if *inviteFile != "" {
		code := randomToken()
		s.data.Invites[digest(code)] = time.Now().Add(24 * time.Hour).Unix()
		if e = s.save(); e == nil {
			e = os.WriteFile(*inviteFile, []byte(code), 0600)
		}
		if e != nil {
			log.Fatal("invitation creation failed")
		}
		return
	}
	s.behindProxy = *proxy
	if *adminKeyFile != "" {
		key, err := os.ReadFile(*adminKeyFile)
		if err != nil || len(key) < 32 {
			log.Fatal("invalid internal administrator signing key")
		}
		s.adminKey = key
		s.adminNonces = map[string]int64{}
	}
	srv := &http.Server{Addr: *listen, Handler: s.routes(), ReadHeaderTimeout: 10 * time.Second, ReadTimeout: 30 * time.Second, IdleTimeout: 60 * time.Second, MaxHeaderBytes: 16 * 1024}
	log.Print("ClipMesh cloud relay: authenticated online-only forwarding; no content logs or queues")
	if srv.ListenAndServe() != nil {
		log.Fatal("cloud listener stopped")
	}
}
