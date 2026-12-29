package talkie

import (
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

func TestRevocationStopsSpeakerAndListener(t *testing.T) {
	for _, action := range []string{"replacement", "logout", "disable", "reset", "kick"} {
		for _, target := range []string{"speaker", "listener"} {
			t.Run(action+"/"+target, func(t *testing.T) {
				f := newFixture(t, false)
				a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
				b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
				name, client := "alice", a
				if target == "listener" {
					name, client = "bob", b
				}
				cookie, csrf := f.admin()
				req, lease := a.claim()
				a.renew(req, lease)
				a.audio(3)
				b.receive(3)
				f.app.Hub.mu.Lock()
				old := f.app.Hub.peers[client.id]
				f.app.Hub.mu.Unlock()
				reason := ""
				id := f.users[name].ID
				switch action {
				case "replacement":
					f.login(name)
					reason = "REPLACED"
				case "logout":
					r, _ := f.req("POST", "/api/logout", nil, client.token, nil, "", "")
					requireStatus(t, r, 204)
					reason = "LOGOUT"
				case "disable":
					r, _ := f.req("PATCH", "/admin/api/users/"+id, message{"disabled": true}, "", cookie, csrf, f.http.URL)
					requireStatus(t, r, 200)
					reason = "DISABLED"
				case "reset":
					r, _ := f.req("POST", "/admin/api/users/"+id+"/reset-password", message{"password": randomID()}, "", cookie, csrf, f.http.URL)
					requireStatus(t, r, 204)
					reason = "PASSWORD_RESET"
				case "kick":
					r, _ := f.req("POST", "/admin/api/users/"+id+"/kick", nil, "", cookie, csrf, f.http.URL)
					requireStatus(t, r, 204)
					reason = "KICKED"
				}
				client.wait("session_revoked", func(m message) bool { return m["reason"] == reason }, time.Second)
				r, _ := f.req("GET", "/api/me", nil, client.token, nil, "", "")
				requireStatus(t, r, 401)
				f.app.Hub.mu.Lock()
				closed := old.closed
				baseline := atomic.LoadUint64(&f.app.Hub.forwarded)
				g := f.app.Hub.floor.Current()
				f.app.Hub.mu.Unlock()
				if !closed {
					t.Fatal("revoked peer is still active")
				}
				if g != nil {
					t.Fatal("revocation left floor active")
				}
				// Race 128 late callbacks against the completed revocation. None can send.
				var wg sync.WaitGroup
				for i := 0; i < 128; i++ {
					wg.Add(1)
					go func() {
						defer wg.Done()
						f.app.Hub.forward(old, &rtp.Packet{Header: rtp.Header{Version: 2, Timestamp: 999}, Payload: []byte{0xf8, 0xff, 0xfe}})
					}()
				}
				wg.Wait()
				if target == "listener" {
					a.audio(3)
				}
				f.app.Hub.mu.Lock()
				got := atomic.LoadUint64(&f.app.Hub.forwarded)
				f.app.Hub.mu.Unlock()
				if got != baseline {
					t.Fatal("revocation allowed further receiver writes")
				}
			})
		}
	}
}
func TestSameTokenSocketReplacementAndLateClose(t *testing.T) {
	f := newFixture(t, false)
	old := newWSClient(t, f, "alice", f.login("alice"))
	old.heartbeat.Store(true)
	fresh := newWSClient(t, f, "alice", old.token)
	fresh.heartbeat.Store(true)
	old.wait("session_revoked", func(m message) bool { return m["reason"] == "REPLACED" }, time.Second)
	old.close()
	fresh.send(message{"type": "ping", "seq": 123})
	fresh.wait("pong", func(m message) bool { return m["seq"] == float64(123) }, time.Second)
	f.app.Hub.mu.Lock()
	active := f.app.Hub.peers[fresh.id]
	f.app.Hub.mu.Unlock()
	if active == nil || active.closed {
		t.Fatal("old close retired replacement")
	}
	r, _ := f.req("GET", "/api/me", nil, fresh.token, nil, "", "")
	requireStatus(t, r, 200)
}
func TestConcurrentLoginAndSocketRegistration(t *testing.T) {
	f := newFixture(t, false)
	const count = 20
	tokens := make(chan string, count)
	sockets := make(chan *websocket.Conn, count)
	var wg sync.WaitGroup
	for i := 0; i < count; i++ {
		wg.Add(1)
		go func() {
			defer wg.Done()
			r, result := f.req("POST", "/api/login", message{"username": "alice", "password": f.passwords["alice"], "device_id": uuid.NewString()}, "", nil, "", "")
			if r.StatusCode != 200 {
				t.Errorf("concurrent login HTTP %d", r.StatusCode)
				return
			}
			token := result["token"].(string)
			tokens <- token
			header := http.Header{"Authorization": []string{"Bearer " + token}}
			d := websocket.Dialer{Subprotocols: []string{"talkie.v1"}, HandshakeTimeout: 5 * time.Second}
			ws, response, err := d.Dial("ws"+strings.TrimPrefix(f.http.URL, "http")+"/ws", header)
			if err == nil {
				sockets <- ws
			} else if response == nil || response.StatusCode != 401 {
				t.Error("unexpected concurrent upgrade result")
			}
		}()
	}
	wg.Wait()
	close(tokens)
	close(sockets)
	defer func() {
		for socket := range sockets {
			socket.Close()
		}
	}()
	valid := 0
	latest := ""
	for token := range tokens {
		if _, err := f.app.Store.Authenticate(token); err == nil {
			valid++
			latest = token
		}
	}
	if valid != 1 {
		t.Fatalf("%d valid tokens after concurrent login", valid)
	}
	f.app.Hub.mu.Lock()
	for _, p := range f.app.Hub.peers {
		if p.token != latest {
			t.Error("old token registered after revocation")
		}
	}
	f.app.Hub.mu.Unlock()
}
func TestSessionExpiryHTTPAndLiveSocket(t *testing.T) {
	f := newFixture(t, false)
	f.app.Config.SessionTTL = 2 * time.Second
	a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
	b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
	request, lease := a.claim()
	a.renew(request, lease)
	a.wait("session_revoked", func(m message) bool { return m["reason"] == "EXPIRED" }, 3*time.Second)
	f.app.Hub.mu.Lock()
	g := f.app.Hub.floor.Current()
	f.app.Hub.mu.Unlock()
	if g != nil {
		t.Fatal("session expiry retained floor")
	}
	for _, path := range []string{"/api/me", "/api/logout"} {
		method := "GET"
		if path == "/api/logout" {
			method = "POST"
		}
		r, result := f.req(method, path, nil, a.token, nil, "", "")
		requireStatus(t, r, 401)
		if result["error"].(map[string]any)["code"] != "SESSION_EXPIRED" {
			t.Fatal("expired token code differs from protocol")
		}
	}
	_ = b
}
func TestRoleAndWSOriginBoundaries(t *testing.T) {
	f := newFixture(t, false)
	cookie, _ := f.admin()
	token := f.login("alice")
	d := websocket.Dialer{Subprotocols: []string{"talkie.v1"}}
	for _, header := range []http.Header{{"Authorization": []string{"Bearer " + cookie.Value}}, {"Cookie": []string{cookie.String()}}, {"Authorization": []string{"Bearer " + token}, "Origin": []string{"http://evil.invalid"}}} {
		ws, r, err := d.Dial("ws"+strings.TrimPrefix(f.http.URL, "http")+"/ws", header)
		if err == nil {
			ws.Close()
			t.Fatal("WS accepted wrong role or Origin")
		}
		if r == nil || (r.StatusCode != 401 && r.StatusCode != 403) {
			t.Fatal("unexpected role rejection")
		}
	}
}
