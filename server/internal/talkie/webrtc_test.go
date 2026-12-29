package talkie

import (
	"net"
	"net/http"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
	"github.com/pion/ice/v4"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

type rtcClient struct {
	t                  *testing.T
	f                  *fixture
	name, token, id    string
	ws                 *websocket.Conn
	pc                 *webrtc.PeerConnection
	track              *webrtc.TrackLocalStaticRTP
	writeMu            sync.Mutex
	leaseMu            sync.Mutex
	request, lease     string
	events             chan message
	packets            chan *rtp.Packet
	stop               chan struct{}
	closed             sync.Once
	heartbeat          atomic.Bool
	seq                uint16
	ts                 uint32
	readCount          atomic.Uint64
	retired            map[string]bool
	retiredLeaseErrors atomic.Uint64
}

func newRTCClient(t *testing.T, f *fixture, name string, network webrtc.NetworkType) *rtcClient {
	return rtcClientWithAPI(t, f, name, clientAPI(t, network))
}
func rtcClientWithAPI(t *testing.T, f *fixture, name string, api *webrtc.API) *rtcClient {
	t.Helper()
	c := newWSClient(t, f, name, f.login(name))
	c.heartbeat.Store(true)
	pc, err := api.NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		t.Fatal(err)
	}
	c.pc = pc
	track, err := webrtc.NewTrackLocalStaticRTP(opus, "mic", "client")
	if err != nil {
		t.Fatal(err)
	}
	c.track = track
	sender, err := pc.AddTrack(track)
	if err != nil {
		t.Fatal(err)
	}
	go func() {
		buffer := make([]byte, 1500)
		for {
			if _, _, err := sender.Read(buffer); err != nil {
				return
			}
		}
	}()
	connected := make(chan struct{})
	var once sync.Once
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		if state == webrtc.PeerConnectionStateConnected {
			once.Do(func() { close(connected) })
		}
	})
	pc.OnTrack(func(track *webrtc.TrackRemote, _ *webrtc.RTPReceiver) {
		for {
			packet, _, err := track.ReadRTP()
			if err != nil {
				return
			}
			c.readCount.Add(1)
			select {
			case c.packets <- packet:
			case <-c.stop:
				return
			}
		}
	})
	offer, err := pc.CreateOffer(nil)
	if err != nil {
		t.Fatal(err)
	}
	gathered := webrtc.GatheringCompletePromise(pc)
	if err = pc.SetLocalDescription(offer); err != nil {
		t.Fatal(err)
	}
	select {
	case <-gathered:
	case <-time.After(4 * time.Second):
		t.Fatal("client ICE gathering timeout")
	}
	c.send(message{"type": "rtc_offer", "sdp": pc.LocalDescription().SDP})
	c.send(message{"type": "rtc_ice", "candidate": nil, "sdp_mid": nil, "sdp_mline_index": nil})
	answer := c.wait("rtc_answer", nil, 5*time.Second)
	if err = pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeAnswer, SDP: answer["sdp"].(string)}); err != nil {
		t.Fatal(err)
	}
	select {
	case <-connected:
	case <-time.After(5 * time.Second):
		t.Fatal("WebRTC did not connect")
	}
	c.state(true, true, true)
	c.wait("state", func(m message) bool {
		members, _ := m["members"].([]any)
		for _, value := range members {
			member := value.(map[string]any)
			if member["id"] == f.users[name].ID {
				return member["rtc_ready"] == true && member["listening"] == true
			}
		}
		return false
	}, 3*time.Second)
	return c
}

func TestICETimeoutRegression(t *testing.T) {
	for _, old := range []bool{true, false} {
		name := "default"
		var configure func(*webrtc.SettingEngine)
		if old {
			name = "previous_2s_4s_1s"
			configure = func(se *webrtc.SettingEngine) { se.SetICETimeouts(2*time.Second, 4*time.Second, time.Second) }
		}
		t.Run(name, func(t *testing.T) {
			f := configuredFixture(t, false, configure)
			conn, err := net.ListenPacket("udp4", "127.0.0.1:0")
			if err != nil {
				t.Fatal(err)
			}
			controlled := &controlledPacketConn{PacketConn: conn}
			mux := ice.NewUDPMuxDefault(ice.UDPMuxParams{UDPConn: controlled})
			t.Cleanup(func() { mux.Close() })
			api := configuredClientAPI(t, webrtc.NetworkTypeUDP4, func(se *webrtc.SettingEngine) { se.SetICEUDPMux(mux) })
			client := rtcClientWithAPI(t, f, "alice", api)
			// An explicit media-path blackhole removes STUN timer phase as a
			// confounder. WSS still pings every second; no RTP is generated.
			controlled.blocked.Store(true)
			sawNotReady := false
			end := time.Now().Add(3500 * time.Millisecond)
			for time.Now().Before(end) {
				f.app.Hub.mu.Lock()
				p := f.app.Hub.peers[client.id]
				if p != nil && !p.ready() {
					sawNotReady = true
				}
				f.app.Hub.mu.Unlock()
				time.Sleep(10 * time.Millisecond)
			}
			if old && !sawNotReady {
				t.Fatal("controlled 3.5s UDP silence did not reproduce previous 2s timeout")
			}
			if !old && sawNotReady {
				t.Fatal("default server timeouts lost receive-only readiness")
			}
			if controlled.dropped.Load() == 0 {
				t.Fatal("controlled UDP blackhole was not exercised")
			}
			f.app.Hub.mu.Lock()
			p := f.app.Hub.peers[client.id]
			alive := p != nil && time.Since(p.lastPing) < 1500*time.Millisecond
			f.app.Hub.mu.Unlock()
			if !alive {
				t.Fatal("WSS heartbeat was not maintained during media silence")
			}
			controlled.blocked.Store(false)
			t.Logf("controlled 3.5s outbound UDP blackhole, no RTP, WSS ping 1s: receive-only ready dip=%v", sawNotReady)
		})
	}
}
func newWSClient(t *testing.T, f *fixture, name, token string) *rtcClient {
	t.Helper()
	headers := http.Header{}
	headers.Set("Authorization", "Bearer "+token)
	dialer := websocket.Dialer{Subprotocols: []string{"talkie.v1"}, HandshakeTimeout: 3 * time.Second}
	ws, resp, err := dialer.Dial("ws"+strings.TrimPrefix(f.http.URL, "http")+"/ws", headers)
	if err != nil {
		if resp != nil {
			t.Fatalf("WS upgrade HTTP %d", resp.StatusCode)
		}
		t.Fatal("WS upgrade failed")
	}
	c := &rtcClient{t: t, f: f, name: name, token: token, ws: ws, events: make(chan message, 1024), packets: make(chan *rtp.Packet, 2048), stop: make(chan struct{}), ts: 123456, retired: make(map[string]bool)}
	go func() {
		defer close(c.events)
		for {
			var m message
			if err := ws.ReadJSON(&m); err != nil {
				return
			}
			if m["type"] == "floor_revoked" {
				request, _ := m["request_id"].(string)
				lease, _ := m["lease_id"].(string)
				c.retire(request, lease)
			}
			select {
			case c.events <- m:
			case <-c.stop:
				return
			}
		}
	}()
	welcome := c.wait("welcome", nil, 3*time.Second)
	c.id = welcome["connection_id"].(string)
	if welcome["heartbeat_interval_ms"] != float64(1000) || welcome["heartbeat_timeout_ms"] != float64(2500) || welcome["max_talk_ms"] != float64(60000) {
		t.Fatal("welcome timing differs from protocol")
	}
	go func() {
		ticker := time.NewTicker(time.Second)
		defer ticker.Stop()
		var seq int64
		for {
			select {
			case <-ticker.C:
				if !c.heartbeat.Load() {
					continue
				}
				seq++
				_ = c.sendHeartbeat(seq)
			case <-c.stop:
				return
			}
		}
	}()
	t.Cleanup(c.close)
	return c
}
func (c *rtcClient) close() {
	c.closed.Do(func() {
		close(c.stop)
		c.ws.Close()
		if c.pc != nil {
			c.pc.Close()
		}
	})
}
func (c *rtcClient) write(m message) error {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	return c.writeLocked(m)
}
func (c *rtcClient) writeLocked(m message) error {
	m["v"] = 1
	c.ws.SetWriteDeadline(time.Now().Add(time.Second))
	return c.ws.WriteJSON(m)
}
func (c *rtcClient) sendHeartbeat(seq int64) error {
	// Snapshot and write are one ordered operation relative to retirement.
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	m := message{"type": "ping", "seq": seq}
	c.leaseMu.Lock()
	if c.lease != "" {
		m["request_id"] = c.request
		m["lease_id"] = c.lease
	}
	c.leaseMu.Unlock()
	return c.writeLocked(m)
}
func (c *rtcClient) retire(request, lease string) {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	c.leaseMu.Lock()
	defer c.leaseMu.Unlock()
	if request != "" {
		c.retired[request] = true
	}
	if c.request == request && c.lease == lease {
		c.request = ""
		c.lease = ""
	}
}
func (c *rtcClient) retiredLeaseError(m message) bool {
	if m["type"] != "error" || m["code"] != "STALE_LEASE" {
		return false
	}
	request, _ := m["request_id"].(string)
	c.leaseMu.Lock()
	retired := request != "" && c.retired[request] && request != c.request
	c.leaseMu.Unlock()
	if retired {
		c.retiredLeaseErrors.Add(1)
	}
	return retired
}
func (c *rtcClient) send(m message) {
	c.t.Helper()
	if err := c.write(m); err != nil {
		c.t.Fatal("WS send failed")
	}
}
func (c *rtcClient) wait(kind string, predicate func(message) bool, timeout time.Duration) message {
	c.t.Helper()
	timer := time.NewTimer(timeout)
	defer timer.Stop()
	for {
		select {
		case m, ok := <-c.events:
			if !ok {
				c.t.Fatalf("connection closed waiting for %s", kind)
			}
			if m["type"] == "error" && kind != "error" {
				// A ping already in flight before remote revocation can be rejected
				// afterward. Accept only a known retired gesture, and count it;
				// current/unknown requests and every other error still fail.
				if c.retiredLeaseError(m) {
					continue
				}
				c.t.Fatalf("unexpected server error %s waiting for %s", m["code"], kind)
			}
			if m["type"] == kind && (predicate == nil || predicate(m)) {
				return m
			}
		case <-timer.C:
			c.t.Fatalf("timed out waiting for %s", kind)
		}
	}
}
func (c *rtcClient) state(listening, foreground, ready bool) {
	c.send(message{"type": "client_state", "listening": listening, "foreground": foreground, "audio_ready": ready})
}
func (c *rtcClient) claim() (string, string) {
	c.t.Helper()
	request := uuid.NewString()
	c.send(message{"type": "floor_request", "request_id": request})
	g := c.wait("floor_granted", func(m message) bool { return m["request_id"] == request }, 3*time.Second)
	return request, g["lease_id"].(string)
}
func (c *rtcClient) release(req, lease string) {
	c.retire(req, lease)
	c.send(message{"type": "floor_release", "request_id": req, "lease_id": lease})
	c.wait("floor_revoked", func(m message) bool { return m["lease_id"] == lease && m["reason"] == "RELEASED" }, 3*time.Second)
	c.leaseMu.Lock()
	c.lease = ""
	c.request = ""
	c.leaseMu.Unlock()
}
func (c *rtcClient) renew(req, lease string) {
	c.writeMu.Lock()
	defer c.writeMu.Unlock()
	c.leaseMu.Lock()
	if c.retired[req] {
		c.leaseMu.Unlock()
		c.t.Fatal("test client attempted to renew a retired gesture")
		return
	}
	c.request = req
	c.lease = lease
	c.leaseMu.Unlock()
}
func (c *rtcClient) audio(count int) {
	c.t.Helper()
	for i := 0; i < count; i++ {
		c.seq++
		c.ts += 960
		if err := c.track.WriteRTP(&rtp.Packet{Header: rtp.Header{Version: 2, PayloadType: 109, SequenceNumber: c.seq, Timestamp: c.ts, SSRC: 12345}, Payload: []byte{0xf8, 0xff, 0xfe}}); err != nil {
			c.t.Fatal("RTP write failed")
		}
		time.Sleep(20 * time.Millisecond)
	}
}
func (c *rtcClient) receive(count int) []*rtp.Packet {
	c.t.Helper()
	result := make([]*rtp.Packet, 0, count)
	timer := time.NewTimer(3 * time.Second)
	defer timer.Stop()
	for len(result) < count {
		select {
		case p := <-c.packets:
			result = append(result, p)
		case <-timer.C:
			c.t.Fatalf("received %d/%d RTP packets", len(result), count)
		}
	}
	return result
}
func (c *rtcClient) quiet() {
	c.t.Helper()
	select {
	case <-c.packets:
		c.t.Fatal("unauthorized RTP reached listener")
	case <-time.After(100 * time.Millisecond):
	}
}
func eventually(t *testing.T, fn func() bool) {
	t.Helper()
	deadline := time.Now().Add(3 * time.Second)
	for time.Now().Before(deadline) {
		if fn() {
			return
		}
		time.Sleep(10 * time.Millisecond)
	}
	t.Fatal("condition not reached")
}

func TestWebRTCBidirectionalAndFiltering(t *testing.T) {
	for _, network := range []webrtc.NetworkType{webrtc.NetworkTypeUDP4, webrtc.NetworkTypeTCP4} {
		t.Run(network.String(), func(t *testing.T) {
			f := newFixture(t, false)
			a := newRTCClient(t, f, "alice", network)
			b := newRTCClient(t, f, "bob", network)
			c := newRTCClient(t, f, "carol", network)
			a.audio(3)
			b.audio(3)
			c.audio(3)
			a.quiet()
			b.quiet()
			c.quiet()
			req, lease := a.claim()
			breq := uuid.NewString()
			b.send(message{"type": "floor_request", "request_id": breq})
			denied := b.wait("floor_denied", nil, time.Second)
			if denied["code"] != "BUSY" {
				t.Fatal("second speaker not denied")
			}
			// The losing participant cannot cancel/release the winner, even knowing its IDs.
			b.send(message{"type": "floor_cancel", "request_id": req})
			b.wait("floor_cancelled", nil, time.Second)
			b.send(message{"type": "floor_release", "request_id": req, "lease_id": lease})
			a.audio(5)
			b.audio(5)
			c.audio(5)
			bp, cp := b.receive(5), c.receive(5)
			a.quiet()
			if len(bp) != len(cp) {
				t.Fatal("fanout differs")
			}
			a.release(req, lease)
			a.audio(3)
			b.quiet()
			c.quiet()
			req, lease = b.claim()
			b.audio(5)
			ap, cp2 := a.receive(5), c.receive(5)
			b.quiet()
			if len(ap) != 5 {
				t.Fatal("reverse audio missing")
			}
			if cp2[0].SSRC != cp[4].SSRC || cp2[0].SequenceNumber != cp[4].SequenceNumber+1 || int32(cp2[0].Timestamp-cp[4].Timestamp) <= 0 {
				t.Fatal("downstream identity or timeline broke on speaker switch")
			}
			b.release(req, lease)
			counters := f.app.Hub.MediaStats()
			forwarded, dropped := counters.Forwarded, counters.Dropped
			if forwarded != 20 || dropped < 9 {
				t.Fatalf("forwarded=%d dropped=%d, want 20 and at least 9", forwarded, dropped)
			}
			t.Logf("%s: bidirectional SRTP, 10 admitted source packets -> 20 receiver writes; unauthorized, post-release and foreign-control filtering passed", network)
		})
	}
}

func TestWebRTCIdleLateListenerAndNoDatabaseHotPath(t *testing.T) {
	f := newFixture(t, false)
	a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
	b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
	// Longer than the removed 2s disconnected/4s failed thresholds; no RTP uplink.
	time.Sleep(6500 * time.Millisecond)
	f.app.Hub.mu.Lock()
	allReady := true
	for _, p := range f.app.Hub.peers {
		if !p.ready() {
			allReady = false
		}
	}
	f.app.Hub.mu.Unlock()
	if !allReady {
		t.Fatal("idle listener lost RTC readiness")
	}
	req, lease := a.claim()
	a.renew(req, lease)
	a.audio(5)
	b.receive(5)
	c := newRTCClient(t, f, "carol", webrtc.NetworkTypeUDP4)
	c.quiet() // no cached speech from before joining
	// Occupy SQLite's only connection. Any hidden media/control/sweep query stalls.
	tx, err := f.app.Store.db.Begin()
	if err != nil {
		t.Fatal(err)
	}
	func() {
		defer tx.Rollback()
		a.audio(10)
		b.receive(10)
		c.receive(10)
		a.send(message{"type": "ping", "seq": int64(999), "request_id": req, "lease_id": lease})
		a.wait("pong", func(m message) bool { return m["seq"] == float64(999) && m["lease_id"] == lease }, time.Second)
		time.Sleep(150 * time.Millisecond)
	}()
	c.state(true, true, false)
	c.wait("state", func(m message) bool {
		members := m["members"].([]any)
		for _, v := range members {
			member := v.(map[string]any)
			if member["id"] == f.users["carol"].ID {
				return member["rtc_ready"] == false
			}
		}
		return false
	}, time.Second)
	a.audio(5)
	b.receive(5)
	c.quiet()
	c.state(true, true, true)
	c.wait("state", func(m message) bool {
		members := m["members"].([]any)
		for _, v := range members {
			member := v.(map[string]any)
			if member["id"] == f.users["carol"].ID {
				return member["rtc_ready"] == true
			}
		}
		return false
	}, time.Second)
	a.audio(5)
	b.receive(5)
	c.receive(5)
	snapshot := f.app.Hub.MediaStats()
	var astats, bstats, cstats ConnectionMediaStats
	for _, stats := range snapshot.Connections {
		switch stats.ConnectionID {
		case a.id:
			astats = stats
		case b.id:
			bstats = stats
		case c.id:
			cstats = stats
		}
	}
	if astats.SenderAdmitted != 25 || bstats.WriteSuccess != 25 || cstats.WriteSuccess != 15 || cstats.ReceiverSkipped["audio_not_ready"] != 5 || bstats.WriteErrors != 0 || cstats.WriteErrors != 0 {
		t.Fatalf("fanout counter mismatch: admitted=%d B=%d C=%d C-not-ready=%d", astats.SenderAdmitted, bstats.WriteSuccess, cstats.WriteSuccess, cstats.ReceiverSkipped["audio_not_ready"])
	}
	if b.readCount.Load() != 25 || c.readCount.Load() != 15 {
		t.Fatal("SRTP receiver counts differ from successful server writes")
	}
	a.release(req, lease)
	a.audio(3)
	b.quiet()
	c.quiet()
	t.Log("6.5s receive-only idle preserved ready; late listener received only new audio; admitted 25, B writes/receives 25, late C writes/receives 15, C-not-ready skips 5, write errors 0; RTP and renewal ran while SQLite's sole connection was unavailable")
}

func TestWSLeaseExpiryCancelAndListenerLoss(t *testing.T) {
	f := newFixture(t, false)
	a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
	b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
	request := uuid.NewString()
	a.send(message{"type": "floor_cancel", "request_id": request})
	a.wait("floor_cancelled", nil, time.Second)
	a.send(message{"type": "floor_request", "request_id": request})
	denied := a.wait("floor_denied", nil, time.Second)
	if denied["code"] != "CANCELLED" {
		t.Fatal("cancel tombstone ignored")
	}
	request, lease := a.claim()
	started := time.Now()
	a.wait("floor_revoked", func(m message) bool { return m["lease_id"] == lease && m["reason"] == "LEASE_EXPIRED" }, 3*time.Second)
	if elapsed := time.Since(started); elapsed > 2800*time.Millisecond {
		t.Fatalf("lease expired after %s", elapsed)
	}
	a.audio(3)
	b.quiet() // ordinary ping maintained socket, not floor
	request, lease = a.claim()
	a.renew(request, lease)
	b.state(false, true, true)
	a.wait("floor_revoked", func(m message) bool { return m["lease_id"] == lease && m["reason"] == "NO_LISTENERS" }, time.Second)
	b.wait("state", memberState(f.users["bob"].ID, false, true), time.Second)
	b.state(true, true, true)
	b.wait("state", memberState(f.users["bob"].ID, true, true), time.Second)
	request, lease = a.claim()
	a.renew(request, lease)
	a.state(true, false, true)
	a.wait("floor_revoked", func(m message) bool { return m["reason"] == "NOT_FOREGROUND" }, time.Second)
	a.state(true, true, true)
	request, lease = a.claim()
	a.renew(request, lease)
	a.close()
	b.wait("state", func(m message) bool { return m["floor"] == nil }, time.Second)
}

func memberState(id string, listening, ready bool) func(message) bool {
	return func(m message) bool {
		members, _ := m["members"].([]any)
		for _, value := range members {
			member := value.(map[string]any)
			if member["id"] == id {
				return member["listening"] == listening && member["rtc_ready"] == ready
			}
		}
		return false
	}
}
func TestRetiredLeaseErrorCorrelation(t *testing.T) {
	c := &rtcClient{retired: map[string]bool{"old": true}, request: "current", lease: "new"}
	if !c.retiredLeaseError(message{"type": "error", "code": "STALE_LEASE", "request_id": "old"}) {
		t.Fatal("retired in-flight ping rejection not classified")
	}
	for _, m := range []message{{"type": "error", "code": "STALE_LEASE", "request_id": "current"}, {"type": "error", "code": "STALE_LEASE", "request_id": "unknown"}, {"type": "error", "code": "BAD_MESSAGE", "request_id": "old"}} {
		if c.retiredLeaseError(m) {
			t.Fatal("current, unknown or unrelated error was swallowed")
		}
	}
	if c.retiredLeaseErrors.Load() != 1 {
		t.Fatal("retired error was not counted")
	}
}

func TestWSConcurrentClaimsLoserCannotReleaseWinner(t *testing.T) {
	f := newFixture(t, false)
	a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
	b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
	c := newRTCClient(t, f, "carol", webrtc.NetworkTypeUDP4)
	for round := 0; round < 20; round++ {
		areq, breq := uuid.NewString(), uuid.NewString()
		var wg sync.WaitGroup
		wg.Add(2)
		go func() { defer wg.Done(); _ = a.write(message{"type": "floor_request", "request_id": areq}) }()
		go func() { defer wg.Done(); _ = b.write(message{"type": "floor_request", "request_id": breq}) }()
		wg.Wait()
		var winner, loser *rtcClient
		var grant message
		var wreq, lreq string
		deadline := time.NewTimer(time.Second)
		select {
		case m := <-a.events:
			for m["type"] != "floor_granted" && m["type"] != "floor_denied" {
				select {
				case m = <-a.events:
				case <-deadline.C:
					t.Fatal("claim result timeout")
				}
			}
			if m["type"] == "floor_granted" {
				winner, loser, grant, wreq, lreq = a, b, m, areq, breq
				b.wait("floor_denied", nil, time.Second)
			} else {
				winner, loser, wreq, lreq = b, a, breq, areq
				grant = b.wait("floor_granted", nil, time.Second)
			}
		case <-deadline.C:
			t.Fatal("claim result timeout")
		}
		deadline.Stop()
		lease := grant["lease_id"].(string)
		loser.send(message{"type": "floor_cancel", "request_id": lreq})
		loser.wait("floor_cancelled", nil, time.Second)
		loser.send(message{"type": "floor_release", "request_id": wreq, "lease_id": lease})
		winner.audio(1)
		c.receive(1)
		loser.receive(1)
		winner.quiet()
		winner.release(wreq, lease)
	}
	t.Log("20 real WS races: one grant each; loser cancel/release never revoked winner; observer received one admitted RTP per round")
}
