package main

import (
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"crypto/subtle"
	"crypto/x509"
	"encoding/base64"
	"encoding/json"
	"flag"
	"fmt"
	"log"
	"net/http"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"time"

	"golang.org/x/crypto/argon2"
	"nhooyr.io/websocket"
)

const (
	maxQueueAge        = 24 * time.Hour
	maxQueueCount      = 128
	maxQueueBytes      = 32 * 1024 * 1024
	maxTotalQueueBytes = 64 * 1024 * 1024
	maxTotalQueueCount = 4096
	maxWireBytes       = 28 * 1024 * 1024
	writeTimeout       = 5 * time.Second
)

type envelope struct {
	Type           string `json:"type"`
	ID             string `json:"id"`
	SourceDeviceID string `json:"sourceDeviceId"`
	CreatedAt      int64  `json:"createdAt"`
	OrderKey       string `json:"orderKey"`
	Kind           string `json:"kind"`
	MimeType       string `json:"mimeType"`
	Ciphertext     string `json:"ciphertext"`
	Nonce          string `json:"nonce"`
	Signature      string `json:"signature"`
}

type queued struct {
	data    []byte
	expires time.Time
}
type client struct {
	deviceID, owner string
	conn            *websocket.Conn
}
type server struct {
	mu          sync.Mutex
	clients     map[string]*client
	queues      map[string][]queued
	users       map[string][]byte
	tokens      map[string]string
	usersFile   string
	devices     map[string]map[string]bool
	publicKeys  map[string]map[string]ed25519.PublicKey
	keysFile    string
	queuedBytes int64
	queuedCount int
}

func newServer(usersFile string) *server {
	s := &server{clients: map[string]*client{}, queues: map[string][]queued{}, users: map[string][]byte{}, tokens: map[string]string{}, usersFile: usersFile, keysFile: filepath.Join(filepath.Dir(usersFile), "device-keys.json"), devices: map[string]map[string]bool{}, publicKeys: map[string]map[string]ed25519.PublicKey{}}
	s.loadUsers()
	s.loadKeys()
	return s
}

func (s *server) loadUsers() {
	b, err := os.ReadFile(s.usersFile)
	if err == nil {
		_ = json.Unmarshal(b, &s.users)
	}
}
func (s *server) saveUsers() { b, _ := json.Marshal(s.users); _ = os.WriteFile(s.usersFile, b, 0600) }
func (s *server) loadKeys() {
	b, err := os.ReadFile(s.keysFile)
	if err == nil {
		_ = json.Unmarshal(b, &s.publicKeys)
	}
}
func (s *server) saveKeys() {
	b, _ := json.Marshal(s.publicKeys)
	_ = os.WriteFile(s.keysFile, b, 0600)
}

func hashPassword(password string) []byte {
	salt := make([]byte, 16)
	if _, err := rand.Read(salt); err != nil {
		panic(err)
	}
	key := argon2.IDKey([]byte(password), salt, 1, 64*1024, 4, 32)
	return append(salt, key...)
}
func checkPassword(stored []byte, password string) bool {
	if len(stored) != 48 {
		return false
	}
	key := argon2.IDKey([]byte(password), stored[:16], 1, 64*1024, 4, 32)
	return subtle.ConstantTimeCompare(key, stored[16:]) == 1
}
func newToken() string {
	b := make([]byte, 32)
	_, _ = rand.Read(b)
	return base64.RawURLEncoding.EncodeToString(b)
}

func (s *server) register(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email, Password string }
	if json.NewDecoder(r.Body).Decode(&in) != nil || !strings.Contains(in.Email, "@") || len(in.Password) < 10 {
		http.Error(w, "invalid credentials", 400)
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	if _, ok := s.users[in.Email]; ok {
		http.Error(w, "account exists", 409)
		return
	}
	s.users[in.Email] = hashPassword(in.Password)
	s.saveUsers()
	json.NewEncoder(w).Encode(map[string]string{"status": "created"})
}
func (s *server) login(w http.ResponseWriter, r *http.Request) {
	var in struct{ Email, Password string }
	if json.NewDecoder(r.Body).Decode(&in) != nil {
		http.Error(w, "invalid request", 400)
		return
	}
	s.mu.Lock()
	defer s.mu.Unlock()
	stored, ok := s.users[in.Email]
	if !ok || !checkPassword(stored, in.Password) {
		http.Error(w, "invalid credentials", 401)
		return
	}
	t := newToken()
	s.tokens[t] = in.Email
	json.NewEncoder(w).Encode(map[string]string{"token": t})
}
func (s *server) authorize(r *http.Request) (string, bool) {
	token := r.Header.Get("Authorization")
	token = strings.TrimPrefix(token, "Bearer ")
	owner, ok := s.tokens[token]
	return owner, ok
}
func (s *server) devicesList(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	owner, ok := s.authorize(r)
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	out := []string{}
	for id := range s.publicKeys[owner] {
		out = append(out, id)
	}
	_ = json.NewEncoder(w).Encode(out)
}
func (s *server) revokeDevice(w http.ResponseWriter, r *http.Request) {
	s.mu.Lock()
	defer s.mu.Unlock()
	owner, ok := s.authorize(r)
	if !ok {
		http.Error(w, "unauthorized", 401)
		return
	}
	id := strings.TrimPrefix(r.URL.Path, "/v1/devices/")
	if s.devices[owner] != nil {
		delete(s.devices[owner], id)
	}
	if s.publicKeys[owner] != nil {
		delete(s.publicKeys[owner], id)
	}
	s.saveKeys()
	key := deviceKey(owner, id)
	if c := s.clients[key]; c != nil {
		// CloseNow never waits for a peer handshake while holding the server lock.
		_ = c.conn.CloseNow()
		delete(s.clients, key)
	}
	s.dropQueueLocked(key)
	w.WriteHeader(http.StatusNoContent)
}
func (s *server) connect(w http.ResponseWriter, r *http.Request) {
	deviceID, token, publicKeyValue := r.URL.Query().Get("device_id"), r.URL.Query().Get("token"), r.URL.Query().Get("signing_public_key")
	publicKey, keyErr := parsePublicKey(publicKeyValue)
	if deviceID == "" || token == "" || keyErr != nil {
		http.Error(w, "device_id and token required", 400)
		return
	}
	s.mu.Lock()
	if _, ok := s.tokens[token]; !ok {
		s.mu.Unlock()
		http.Error(w, "unauthorized", 401)
		return
	}
	owner, ok := s.tokens[token]
	if !ok {
		s.mu.Unlock()
		http.Error(w, "unauthorized", 401)
		return
	}
	ws, err := websocket.Accept(w, r, &websocket.AcceptOptions{InsecureSkipVerify: true})
	if err != nil {
		s.mu.Unlock()
		return
	}
	ws.SetReadLimit(maxWireBytes)
	session := &client{deviceID: deviceID, owner: owner, conn: ws}
	if s.devices[owner] == nil {
		s.devices[owner] = map[string]bool{}
	}
	if s.publicKeys[owner] == nil {
		s.publicKeys[owner] = map[string]ed25519.PublicKey{}
	}
	if existing := s.publicKeys[owner][deviceID]; existing != nil && !ed25519.PublicKey(existing).Equal(ed25519.PublicKey(publicKey)) {
		s.mu.Unlock()
		_ = ws.Close(websocket.StatusPolicyViolation, "device key mismatch")
		return
	}
	if s.publicKeys[owner][deviceID] == nil {
		s.publicKeys[owner][deviceID] = ed25519.PublicKey(publicKey)
		s.saveKeys()
	}
	verificationKey := ed25519.PublicKey(append([]byte(nil), s.publicKeys[owner][deviceID]...))
	s.devices[owner][deviceID] = true
	key := deviceKey(owner, deviceID)
	previous := s.clients[key]
	s.clients[key] = session
	s.expireQueuesLocked(time.Now())
	pending := s.queues[key]
	s.dropQueueLocked(key)
	s.mu.Unlock()
	if previous != nil {
		_ = previous.conn.CloseNow()
	}
	ctx := context.Background()
	defer func() {
		s.mu.Lock()
		if s.clients[key] == session {
			delete(s.clients, key)
		}
		s.mu.Unlock()
		_ = session.conn.CloseNow()
	}()
	for i, q := range pending {
		if !q.expires.After(time.Now()) {
			continue
		}
		if err := writeEnvelope(session, q.data); err != nil {
			s.mu.Lock()
			if s.publicKeys[owner][deviceID] != nil {
				for _, unsent := range pending[i:] {
					s.enqueueLocked(key, unsent)
				}
			}
			s.mu.Unlock()
			return
		}
		pending[i].data = nil
	}
	for {
		_, data, err := session.conn.Read(ctx)
		if err != nil {
			return
		}
		var e envelope
		if json.Unmarshal(data, &e) != nil || !validEnvelope(e, deviceID, verificationKey) {
			continue
		}
		s.forward(session, data)
	}
}

func parsePublicKey(value string) (ed25519.PublicKey, error) {
	raw, err := base64.RawURLEncoding.DecodeString(value)
	if err != nil {
		raw, err = base64.URLEncoding.DecodeString(value)
	}
	if err != nil {
		raw, err = base64.StdEncoding.DecodeString(value)
	}
	if err != nil {
		return nil, err
	}
	if len(raw) == ed25519.PublicKeySize {
		return ed25519.PublicKey(raw), nil
	}
	parsed, err := x509.ParsePKIXPublicKey(raw)
	if err != nil {
		return nil, err
	}
	key, ok := parsed.(ed25519.PublicKey)
	if !ok {
		return nil, fmt.Errorf("public key is not Ed25519")
	}
	return key, nil
}

func validEnvelope(e envelope, deviceID string, publicKey ed25519.PublicKey) bool {
	if e.Type != "clip" || e.ID == "" || e.SourceDeviceID != deviceID || e.CreatedAt <= 0 || e.OrderKey == "" {
		return false
	}
	if e.Kind != "text" && e.Kind != "image" {
		return false
	}
	signature, err := base64.StdEncoding.DecodeString(e.Signature)
	if err != nil || len(signature) != ed25519.SignatureSize {
		return false
	}
	if e.Ciphertext == "" || e.Nonce == "" || e.Signature == "" {
		return false
	}
	limit := 5*1024*1024 + 16
	if e.Kind == "image" {
		limit = 20*1024*1024 + 16
	}
	if len(e.Ciphertext) > base64.StdEncoding.EncodedLen(limit) {
		return false
	}
	ciphertext, err := base64.StdEncoding.DecodeString(e.Ciphertext)
	if err != nil || len(ciphertext) > limit {
		return false
	}
	nonce, err := base64.StdEncoding.DecodeString(e.Nonce)
	if err != nil || len(nonce) != 12 {
		return false
	}
	canonical := fmt.Sprintf("%s|%s|%s|%d|%s|%s|%s|%s|%s", e.Type, e.ID, e.SourceDeviceID, e.CreatedAt, e.OrderKey, e.Kind, e.MimeType, e.Nonce, e.Ciphertext)
	return ed25519.Verify(publicKey, []byte(canonical), signature)
}
func deviceKey(owner, id string) string { return fmt.Sprintf("%d:%s%s", len(owner), owner, id) }

func writeEnvelope(c *client, data []byte) error {
	ctx, cancel := context.WithTimeout(context.Background(), writeTimeout)
	defer cancel()
	return c.conn.Write(ctx, websocket.MessageText, data)
}

func (s *server) forward(source *client, data []byte) {
	s.mu.Lock()
	now := time.Now()
	s.expireQueuesLocked(now)
	if s.clients[deviceKey(source.owner, source.deviceID)] != source {
		s.mu.Unlock()
		return
	}
	type target struct {
		id, key    string
		connection *client
	}
	var targets []target
	for id := range s.publicKeys[source.owner] {
		if id == source.deviceID {
			continue
		}
		key := deviceKey(source.owner, id)
		targets = append(targets, target{id, key, s.clients[key]})
	}
	s.mu.Unlock()
	for _, t := range targets {
		if t.connection != nil {
			if err := writeEnvelope(t.connection, data); err == nil {
				continue
			}
		}
		s.mu.Lock()
		if s.publicKeys[source.owner][t.id] != nil {
			s.enqueueLocked(t.key, queued{data: data, expires: now.Add(maxQueueAge)})
		}
		s.mu.Unlock()
	}
}
func (s *server) health(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Content-Type", "application/json")
	_, _ = w.Write([]byte(`{"status":"ok"}`))
}

func main() {
	listen := flag.String("listen", ":8787", "HTTP/WebSocket listen address")
	data := flag.String("data", "./data", "data directory")
	cert := flag.String("tls-cert", "", "TLS certificate PEM (optional)")
	key := flag.String("tls-key", "", "TLS private key PEM (optional)")
	desktop := flag.Bool("desktop-session", false, "receive desktop session through stdin; exit when owner closes it")
	flag.Parse()
	_ = os.MkdirAll(filepath.Clean(*data), 0700)
	s := newServer(filepath.Join(filepath.Clean(*data), "accounts.json"))
	var ownerClosed <-chan struct{}
	if *desktop {
		var err error
		ownerClosed, err = attachDesktopSession(os.Stdin, s)
		if err != nil {
			log.Fatal("desktop bootstrap failed")
		}
	}
	go func() {
		ticker := time.NewTicker(time.Minute)
		defer ticker.Stop()
		for now := range ticker.C {
			s.mu.Lock()
			s.expireQueuesLocked(now)
			s.mu.Unlock()
		}
	}()
	mux := http.NewServeMux()
	mux.HandleFunc("/health", s.health)
	mux.HandleFunc("/v1/register", s.register)
	mux.HandleFunc("/v1/login", s.login)
	mux.HandleFunc("/v1/connect", s.connect)
	mux.HandleFunc("/v1/devices", s.devicesList)
	mux.HandleFunc("/v1/presence", func(w http.ResponseWriter, r *http.Request) {
		s.mu.Lock()
		defer s.mu.Unlock()
		owner, ok := s.authorize(r)
		if !ok {
			http.Error(w, "unauthorized", 401)
			return
		}
		ids := []string{}
		for _, c := range s.clients {
			if c.owner == owner {
				ids = append(ids, c.deviceID)
			}
		}
		_ = json.NewEncoder(w).Encode(ids)
	})
	mux.HandleFunc("/v1/devices/", s.revokeDevice)
	stopMDNS := startMDNSAdvertiser(listenPort(*listen))
	defer stopMDNS()
	log.Printf("clipmesh relay listening on %s", *listen)
	httpServer := &http.Server{Addr: *listen, Handler: mux, ReadHeaderTimeout: 10 * time.Second}
	if ownerClosed != nil {
		go func() {
			<-ownerClosed
			ctx, cancel := context.WithTimeout(context.Background(), 3*time.Second)
			defer cancel()
			_ = httpServer.Shutdown(ctx)
		}()
	}
	var err error
	if *cert != "" && *key != "" {
		err = httpServer.ListenAndServeTLS(*cert, *key)
	} else {
		err = httpServer.ListenAndServe()
	}
	if err != nil && err != http.ErrServerClosed {
		fmt.Fprintln(os.Stderr, err)
		os.Exit(1)
	}
}
