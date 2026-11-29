package main

import (
	"bytes"
	"context"
	"crypto/ed25519"
	"crypto/rand"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/clipmesh/clipmesh/relay/protocol"
	"nhooyr.io/websocket"
)

var testSigners sync.Map
var testPasswords sync.Map

func fixture(t *testing.T) (*server, *httptest.Server) {
	t.Helper()
	s, e := newServer(filepath.Join(t.TempDir(), "state.json"))
	if e != nil {
		t.Fatal(e)
	}
	s.behindProxy = true
	h := httptest.NewServer(s.routes())
	t.Cleanup(h.Close)
	return s, h
}
func request(t *testing.T, h *httptest.Server, path, token string, input any, status int) []byte {
	t.Helper()
	var r *http.Request
	var body []byte
	if input == nil {
		r, _ = http.NewRequest("GET", h.URL+"/cloud/v1/"+path, nil)
	} else {
		b, _ := json.Marshal(input)
		body = b
		r, _ = http.NewRequest("POST", h.URL+"/cloud/v1/"+path, bytes.NewReader(b))
	}
	if token != "" {
		r.Header.Set("Authorization", "Bearer "+token)
		if private, ok := testSigners.Load(token); ok {
			canonical := "clipmesh-cloud-request|" + r.Method + "|" + r.URL.Path + "|" + token + "|" + digest(string(body))
			r.Header.Set("X-ClipMesh-Proof", base64.StdEncoding.EncodeToString(ed25519.Sign(private.(ed25519.PrivateKey), []byte(canonical))))
		}
	}
	resp, e := (&http.Client{Timeout: 30 * time.Second}).Do(r)
	if e != nil {
		t.Fatal(e)
	}
	defer resp.Body.Close()
	var out bytes.Buffer
	out.ReadFrom(resp.Body)
	if resp.StatusCode != status {
		t.Fatalf("%s status %d, want %d: %s", path, resp.StatusCode, status, out.String())
	}
	return out.Bytes()
}
func loginTest(t *testing.T, s *server, h *httptest.Server, user, id string, private ed25519.PrivateKey) string {
	t.Helper()
	public := base64.StdEncoding.EncodeToString(private.Public().(ed25519.PublicKey))
	tag := strings.Repeat("a", 64)
	now := time.Now().Unix()
	password := "test-only-long-password"
	if p, ok := testPasswords.Load(user); ok {
		password = p.(string)
	}
	proof := base64.StdEncoding.EncodeToString(ed25519.Sign(private, []byte(fmt.Sprintf("clipmesh-cloud-login|%s|%s|%s|%s|%d", user, id, public, tag, now))))
	raw := request(t, h, "login", "", map[string]any{"username": user, "password": password, "deviceId": id, "name": id, "publicKey": public, "keyTag": tag, "time": now, "proof": proof}, 200)
	var out struct{ Token string }
	json.Unmarshal(raw, &out)
	testSigners.Store(out.Token, private)
	t.Cleanup(func() { testSigners.Delete(out.Token) })
	return out.Token
}
func provision(t *testing.T, s *server, user string) {
	t.Helper()
	s.data.Accounts[user] = &account{Password: hashPassword("test-only-long-password"), Devices: map[string]*device{}}
}
func socket(t *testing.T, h *httptest.Server, token string, private ed25519.PrivateKey) *websocket.Conn {
	t.Helper()
	headers := http.Header{}
	headers.Set("Authorization", "Bearer "+token)
	headers.Set("X-ClipMesh-Proof", base64.StdEncoding.EncodeToString(ed25519.Sign(private, []byte("clipmesh-cloud-connect|"+token))))
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()
	ws, _, e := websocket.Dial(ctx, "ws"+strings.TrimPrefix(h.URL, "http")+"/cloud/v1/connect", &websocket.DialOptions{HTTPHeader: headers})
	if e != nil {
		t.Fatal(e)
	}
	t.Cleanup(func() { ws.CloseNow() })
	return ws
}
func signedEnvelope(t *testing.T, private ed25519.PrivateKey, key []byte) []byte {
	t.Helper()
	nonce, ct, e := protocol.Seal(key, []byte("secret clipboard sentinel"))
	if e != nil {
		t.Fatal(e)
	}
	value := map[string]any{"type": "clip", "id": "5e7542d0-7fb0-47c7-a24c-597f81c030ec", "sourceDeviceId": "desktop", "createdAt": time.Now().UnixMilli(), "orderKey": "cloud-test", "kind": "text", "mimeType": "text/plain", "ciphertext": base64.StdEncoding.EncodeToString(ct), "nonce": base64.StdEncoding.EncodeToString(nonce)}
	canonical := fmt.Sprintf("clip|%s|desktop|%d|cloud-test|text|text/plain|%s|%s", value["id"], value["createdAt"], value["nonce"], value["ciphertext"])
	value["signature"] = base64.StdEncoding.EncodeToString(ed25519.Sign(private, []byte(canonical)))
	b, _ := json.Marshal(value)
	return b
}
func receivedReceipt(private ed25519.PrivateKey, id, source, target string) []byte {
	proof := ed25519.Sign(private, []byte("clipmesh-cloud-received|"+id+"|"+source+"|"+target))
	b, _ := json.Marshal(map[string]string{"type": "received", "id": id, "sourceDeviceId": source, "signature": base64.StdEncoding.EncodeToString(proof)})
	return b
}

func TestInviteOnlyRegistrationAndOneTimeConsumption(t *testing.T) {
	s, h := fixture(t)
	code := randomToken()
	s.data.Invites[digest(code)] = time.Now().Add(time.Hour).Unix()
	input := map[string]string{"username": "alice", "password": "long-test-password", "invite": "invalid"}
	request(t, h, "register", "", input, 403)
	input["invite"] = code
	request(t, h, "register", "", input, 201)
	input["username"] = "bob"
	request(t, h, "register", "", input, 403)
	b, _ := os.ReadFile(s.file)
	if bytes.Contains(b, []byte(code)) || bytes.Contains(b, []byte("long-test-password")) {
		t.Fatal("raw invitation or password persisted")
	}
}
func TestLoginApprovalIsolationAndPasswordVerifiedRevocation(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	_, desktop, _ := ed25519.GenerateKey(rand.Reader)
	_, phone, _ := ed25519.GenerateKey(rand.Reader)
	a := loginTest(t, s, h, "alice", "desktop", desktop)
	b := loginTest(t, s, h, "alice", "phone", phone)
	request(t, h, "approve", b, map[string]string{"deviceId": "desktop", "publicKey": base64.StdEncoding.EncodeToString(desktop.Public().(ed25519.PublicKey))}, 403)
	request(t, h, "approve", a, map[string]string{"deviceId": "phone", "publicKey": base64.StdEncoding.EncodeToString(phone.Public().(ed25519.PublicKey))}, 200)
	ws := socket(t, h, b, phone)
	request(t, h, "revoke", a, map[string]string{"deviceId": "phone", "password": "wrong"}, 401)
	request(t, h, "devices", b, nil, 200)
	request(t, h, "revoke", a, map[string]string{"deviceId": "phone", "password": "test-only-long-password"}, 200)
	request(t, h, "devices", b, nil, 401)
	ctx, cancel := context.WithTimeout(context.Background(), time.Second)
	defer cancel()
	if _, _, e := ws.Read(ctx); e == nil {
		t.Fatal("revoked socket remained open")
	}
	loginTest(t, s, h, "alice", "phone", phone)
	s.mu.Lock()
	defer s.mu.Unlock()
	if s.data.Accounts["alice"].Devices["phone"].Approved {
		t.Fatal("revoked device auto-approved on login")
	}
}
func TestOnlineE2EEOfflineRetryAndNoPayloadPersistence(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	provision(t, s, "bob")
	_, desktop, _ := ed25519.GenerateKey(rand.Reader)
	_, phone, _ := ed25519.GenerateKey(rand.Reader)
	_, stranger, _ := ed25519.GenerateKey(rand.Reader)
	a := loginTest(t, s, h, "alice", "desktop", desktop)
	b := loginTest(t, s, h, "alice", "phone", phone)
	c := loginTest(t, s, h, "bob", "other", stranger)
	request(t, h, "approve", a, map[string]string{"deviceId": "phone", "publicKey": base64.StdEncoding.EncodeToString(phone.Public().(ed25519.PublicKey))}, 200)
	sender := socket(t, h, a, desktop)
	_ = socket(t, h, c, stranger)
	key := make([]byte, 32)
	rand.Read(key)
	wire := signedEnvelope(t, desktop, key)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	sender.Write(ctx, websocket.MessageText, wire)
	_, ack, e := sender.Read(ctx)
	if e != nil {
		t.Fatal(e)
	}
	var receipt struct{ Delivered, Targets int }
	json.Unmarshal(ack, &receipt)
	if receipt.Delivered != 0 || receipt.Targets != 1 {
		t.Fatal("offline recipient was falsely delivered or account isolation failed")
	}
	receiver := socket(t, h, b, phone)
	sender.Write(ctx, websocket.MessageText, wire)
	_, received, e := receiver.Read(ctx)
	if e != nil {
		t.Fatal(e)
	}
	receiver.Write(ctx, websocket.MessageText, receivedReceipt(phone, "5e7542d0-7fb0-47c7-a24c-597f81c030ec", "desktop", "phone"))
	_, ack, e = sender.Read(ctx)
	if e != nil {
		t.Fatal(e)
	}
	json.Unmarshal(ack, &receipt)
	if receipt.Delivered != 1 {
		t.Fatal("online payload not forwarded")
	}
	var v struct{ Ciphertext, Nonce string }
	json.Unmarshal(received, &v)
	ct, _ := base64.StdEncoding.DecodeString(v.Ciphertext)
	nonce, _ := base64.StdEncoding.DecodeString(v.Nonce)
	plain, e := protocol.Open(key, nonce, ct)
	if e != nil || string(plain) != "secret clipboard sentinel" {
		t.Fatal("end-to-end decrypt failed")
	}
	files, _ := os.ReadDir(filepath.Dir(s.file))
	if len(files) != 1 {
		t.Fatal("unexpected payload files")
	}
	state, _ := os.ReadFile(s.file)
	if bytes.Contains(state, plain) || bytes.Contains(state, []byte(v.Ciphertext)) || bytes.Contains(state, []byte(a)) {
		t.Fatal("payload or raw session stored")
	}
	if bytes.Contains(wire, plain) {
		t.Fatal("plaintext leaked to wire")
	}
}
func TestCloudRejectsPlainHTTPQueryCredentialsAndTampering(t *testing.T) {
	s, h := fixture(t)
	resp, e := http.Get(h.URL + "/cloud/v1/devices?token=forbidden")
	if e != nil {
		t.Fatal(e)
	}
	resp.Body.Close()
	if resp.StatusCode != 400 {
		t.Fatal("query credentials accepted")
	}
	rec := httptest.NewRecorder()
	s.behindProxy = false
	s.routes().ServeHTTP(rec, httptest.NewRequest("GET", "http://public/health", nil))
	if rec.Code != 400 {
		t.Fatal("plain HTTP accepted without explicit TLS ingress")
	}
	pub, priv, _ := ed25519.GenerateKey(rand.Reader)
	wire := signedEnvelope(t, priv, make([]byte, 32))
	wire = bytes.Replace(wire, []byte("text/plain"), []byte("text/html"), 1)
	if _, ok := validEnvelope(wire, "desktop", pub); ok {
		t.Fatal("tampering accepted")
	}
}
func TestStoredSessionsReloadWithoutRawTokens(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	_, priv, _ := ed25519.GenerateKey(rand.Reader)
	token := loginTest(t, s, h, "alice", "desktop", priv)
	loaded, e := newServer(s.file)
	if e != nil {
		t.Fatal(e)
	}
	if loaded.data.Sessions[digest(token)].DeviceID != "desktop" {
		t.Fatal("session did not survive restart")
	}
}

func TestBearerTokenAloneCannotManageDevices(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	_, priv, _ := ed25519.GenerateKey(rand.Reader)
	token := loginTest(t, s, h, "alice", "desktop", priv)
	testSigners.Delete(token)
	request(t, h, "devices", token, nil, 401)
	request(t, h, "revoke", token, map[string]string{"deviceId": "phone", "password": "test-only-long-password"}, 403)
}

// Opt-in deployment acceptance. All content and credentials are generated test
// fixtures, not the user's clipboard, password or account. No secret is printed.
func TestLiveCloud(t *testing.T) {
	endpoint := os.Getenv("CLIPMESH_LIVE_ENDPOINT")
	if endpoint == "" {
		t.Skip("live acceptance is opt-in")
	}
	path := os.Getenv("CLIPMESH_INVITE_FILE")
	invite, e := os.ReadFile(path)
	if e != nil {
		t.Fatal("cannot read private bootstrap invitation")
	}
	h := &httptest.Server{URL: endpoint}
	user := "qa-" + digest(randomToken())[:12]
	password := randomToken()
	testPasswords.Store(user, password)
	defer testPasswords.Delete(user)
	request(t, h, "register", "", map[string]string{"username": user, "password": password, "invite": strings.TrimSpace(string(invite))}, 201)
	clear(invite)
	_, desktop, _ := ed25519.GenerateKey(rand.Reader)
	_, phone, _ := ed25519.GenerateKey(rand.Reader)
	a := loginTest(t, nil, h, user, "desktop", desktop)
	b := loginTest(t, nil, h, user, "phone", phone)
	request(t, h, "approve", a, map[string]string{"deviceId": "phone", "publicKey": base64.StdEncoding.EncodeToString(phone.Public().(ed25519.PublicKey))}, 200)
	sender := socket(t, h, a, desktop)
	receiver := socket(t, h, b, phone)
	key := make([]byte, 32)
	rand.Read(key)
	wire := signedEnvelope(t, desktop, key)
	ctx, cancel := context.WithTimeout(context.Background(), 20*time.Second)
	defer cancel()
	if sender.Write(ctx, websocket.MessageText, wire) != nil {
		t.Fatal("live WSS send failed")
	}
	_, raw, e := receiver.Read(ctx)
	if e != nil {
		t.Fatal("live WSS receive failed")
	}
	var message struct{ Ciphertext, Nonce string }
	json.Unmarshal(raw, &message)
	ct, _ := base64.StdEncoding.DecodeString(message.Ciphertext)
	nonce, _ := base64.StdEncoding.DecodeString(message.Nonce)
	plain, e := protocol.Open(key, nonce, ct)
	if e != nil || string(plain) != "secret clipboard sentinel" {
		t.Fatal("live encrypted payload could not be decrypted")
	}
	receiver.Write(ctx, websocket.MessageText, receivedReceipt(phone, "5e7542d0-7fb0-47c7-a24c-597f81c030ec", "desktop", "phone"))
	_, _, e = sender.Read(ctx)
	if e != nil {
		t.Fatal("live forwarding acknowledgement failed")
	}
	request(t, h, "revoke", a, map[string]string{"deviceId": "phone", "password": password}, 200)
	request(t, h, "devices", b, nil, 401)
	request(t, h, "invites", a, map[string]string{"password": password}, 403)
	request(t, h, "logout", a, map[string]string{}, 200)
}

func TestInvitationCreationIsAdministratorOnly(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	_, private, _ := ed25519.GenerateKey(rand.Reader)
	token := loginTest(t, s, h, "alice", "desktop", private)
	request(t, h, "invites", token, map[string]string{"password": "test-only-long-password"}, 403)
	request(t, h, "invites", "", map[string]string{"password": "test-only-long-password"}, 403)
	s.mu.Lock()
	defer s.mu.Unlock()
	if len(s.data.Invites) != 0 {
		t.Fatal("ordinary application access minted an invitation")
	}
}

// A retired/offline approved device must not block Noise handshakes between online devices.
func TestOfflineThirdDeviceDoesNotBlockOnlineForwarding(t *testing.T) {
	s, h := fixture(t)
	provision(t, s, "alice")
	_, desktop, _ := ed25519.GenerateKey(rand.Reader)
	_, phone, _ := ed25519.GenerateKey(rand.Reader)
	_, old, _ := ed25519.GenerateKey(rand.Reader)
	a := loginTest(t, s, h, "alice", "desktop", desktop)
	b := loginTest(t, s, h, "alice", "phone", phone)
	_ = loginTest(t, s, h, "alice", "retired", old)
	for id, key := range map[string]ed25519.PrivateKey{"phone": phone, "retired": old} {
		request(t, h, "approve", a, map[string]string{"deviceId": id, "publicKey": base64.StdEncoding.EncodeToString(key.Public().(ed25519.PublicKey))}, 200)
	}
	sender := socket(t, h, a, desktop)
	receiver := socket(t, h, b, phone)
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	wire := signedEnvelope(t, desktop, make([]byte, 32))
	if err := sender.Write(ctx, websocket.MessageText, wire); err != nil {
		t.Fatal(err)
	}
	_, received, err := receiver.Read(ctx)
	if err != nil {
		t.Fatal("offline third device blocked online forwarding:", err)
	}
	if !bytes.Equal(received, wire) {
		t.Fatal("forwarded frame changed")
	}
	if err = receiver.Write(ctx, websocket.MessageText, receivedReceipt(phone, "5e7542d0-7fb0-47c7-a24c-597f81c030ec", "desktop", "phone")); err != nil {
		t.Fatal(err)
	}
	_, raw, err := sender.Read(ctx)
	if err != nil {
		t.Fatal(err)
	}
	var ack struct{ Delivered, Targets int }
	if err = json.Unmarshal(raw, &ack); err != nil {
		t.Fatal(err)
	}
	if ack.Delivered != 1 || ack.Targets != 2 {
		t.Fatalf("offline recipient must remain undelivered: %+v", ack)
	}
}
