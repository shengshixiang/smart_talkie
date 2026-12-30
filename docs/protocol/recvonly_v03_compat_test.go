// This file is injected into internal/talkie only by check_recvonly_v03.py.
// It exercises production server code without changing the server tree.
package talkie

import (
	"net"
	"strings"
	"sync"
	"testing"
	"time"

	"github.com/pion/ice/v4"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

func v03Loopback(se *webrtc.SettingEngine) {
	se.SetIPFilter(func(ip net.IP) bool { return ip.IsLoopback() })
}

func v03Port(t *testing.T, addr net.Addr) {
	t.Helper()
	host, port, err := net.SplitHostPort(addr.String())
	if err != nil || !net.ParseIP(host).IsLoopback() || port == "0" || port == "17880" || port == "7881" || port == "7882" || port == "9443" {
		t.Fatalf("unsafe test bind: %s", addr)
	}
}

func v03API(t *testing.T, network webrtc.NetworkType) *webrtc.API {
	t.Helper()
	udp, err := net.ListenPacket("udp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	v03Port(t, udp.LocalAddr())
	um := ice.NewUDPMuxDefault(ice.UDPMuxParams{UDPConn: udp})
	t.Cleanup(func() { _ = um.Close() })
	tcp, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	v03Port(t, tcp.Addr())
	tm := ice.NewTCPMuxDefault(ice.TCPMuxParams{Listener: tcp, ReadBufferSize: 128})
	t.Cleanup(func() { _ = tm.Close() })
	return configuredClientAPI(t, network, func(se *webrtc.SettingEngine) {
		v03Loopback(se)
		se.SetICEUDPMux(um)
		se.SetICETCPMux(tm)
	})
}

func v03SDP(t *testing.T, sdp, direction string, noUplink bool) {
	t.Helper()
	media, audio, dirs, candidates := 0, 0, 0, 0
	inAudio := false
	for _, line := range strings.Split(sdp, "\r\n") {
		if strings.HasPrefix(line, "m=") {
			media++
			inAudio = strings.HasPrefix(line, "m=audio ")
			if inAudio {
				audio++
			}
		}
		if inAudio && (line == "a=sendrecv" || line == "a=recvonly" || line == "a=sendonly" || line == "a=inactive") {
			dirs++
			if line != "a="+direction {
				t.Fatalf("SDP direction %s, want %s", line, direction)
			}
		}
		if noUplink && (strings.HasPrefix(line, "a=ssrc:") || strings.HasPrefix(line, "a=msid:")) {
			t.Fatal("recvonly offer unexpectedly advertises an uplink source")
		}
		if strings.HasPrefix(line, "a=candidate:") {
			fields := strings.Fields(line)
			if len(fields) < 8 || !net.ParseIP(fields[4]).IsLoopback() {
				t.Fatal("non-loopback ICE candidate")
			}
			candidates++
		}
	}
	if media != 1 || audio != 1 || dirs != 1 || candidates == 0 {
		t.Fatalf("SDP media=%d audio=%d explicit_directions=%d candidates=%d", media, audio, dirs, candidates)
	}
}

func v03Client(t *testing.T, f *fixture, name string, network webrtc.NetworkType, recvonly bool) *rtcClient {
	t.Helper()
	c := newWSClient(t, f, name, f.login(name))
	c.heartbeat.Store(true)
	pc, err := v03API(t, network).NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		t.Fatal(err)
	}
	c.pc = pc
	if recvonly {
		_, err = pc.AddTransceiverFromKind(webrtc.RTPCodecTypeAudio, webrtc.RTPTransceiverInit{Direction: webrtc.RTPTransceiverDirectionRecvonly})
		if err != nil {
			t.Fatal(err)
		}
	} else {
		c.track, err = webrtc.NewTrackLocalStaticRTP(opus, "mic", "client")
		if err != nil {
			t.Fatal(err)
		}
		sender, addErr := pc.AddTrack(c.track)
		if addErr != nil {
			t.Fatal(addErr)
		}
		go func() {
			buffer := make([]byte, 1500)
			for {
				if _, _, e := sender.Read(buffer); e != nil {
					return
				}
			}
		}()
	}
	connected := make(chan struct{})
	var once sync.Once
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		if state == webrtc.PeerConnectionStateConnected {
			once.Do(func() { close(connected) })
		}
	})
	pc.OnTrack(func(track *webrtc.TrackRemote, _ *webrtc.RTPReceiver) {
		for {
			packet, _, readErr := track.ReadRTP()
			if readErr != nil {
				return
			}
			// ReadRTP is downstream of the client's SRTP authentication/decryption.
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
		t.Fatal("ICE gathering timeout")
	}
	offerDirection, answerDirection := "sendrecv", "sendrecv"
	if recvonly {
		offerDirection, answerDirection = "recvonly", "sendonly"
	}
	v03SDP(t, pc.LocalDescription().SDP, offerDirection, recvonly)
	if recvonly {
		if c.track != nil {
			t.Fatal("recvonly has a local track")
		}
		for _, sender := range pc.GetSenders() {
			if sender.Track() != nil {
				t.Fatal("recvonly sender has an uplink track")
			}
		}
	}
	c.send(message{"type": "rtc_offer", "sdp": pc.LocalDescription().SDP})
	c.send(message{"type": "rtc_ice", "candidate": nil, "sdp_mid": nil, "sdp_mline_index": nil})
	answer := c.wait("rtc_answer", nil, 5*time.Second)
	v03SDP(t, answer["sdp"].(string), answerDirection, false)
	if err = pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeAnswer, SDP: answer["sdp"].(string)}); err != nil {
		t.Fatal(err)
	}
	select {
	case <-connected:
	case <-time.After(5 * time.Second):
		t.Fatal("WebRTC did not connect")
	}
	v03State(t, c, true)
	t.Logf("%s SDP one audio m-line: offer=%s answer=%s uplink_track=%v; connected and listening ready", name, offerDirection, answerDirection, c.track != nil)
	return c
}

func v03State(t *testing.T, c *rtcClient, ready bool) {
	t.Helper()
	c.state(true, true, ready)
	c.wait("state", func(m message) bool {
		members, _ := m["members"].([]any)
		for _, value := range members {
			member := value.(map[string]any)
			if member["id"] == c.f.users[c.name].ID {
				return member["rtc_ready"] == ready && member["listening"] == true
			}
		}
		return false
	}, 3*time.Second)
	v03Ready(t, c, ready)
}

func v03Ready(t *testing.T, c *rtcClient, ready bool) {
	t.Helper()
	eventually(t, func() bool {
		c.f.app.Hub.mu.Lock()
		defer c.f.app.Hub.mu.Unlock()
		p := c.f.app.Hub.peers[c.id]
		return p != nil && p.listening && p.connected && p.audioReady == ready && p.ready() == ready
	})
}

func v03Stats(t *testing.T, f *fixture, c *rtcClient) ConnectionMediaStats {
	t.Helper()
	for _, s := range f.app.Hub.MediaStats().Connections {
		if s.ConnectionID == c.id {
			return s
		}
	}
	t.Fatal("missing connection stats")
	return ConnectionMediaStats{}
}

func v03Phase(t *testing.T, f *fixture, clients []*rtcClient, speaker int, count int, listenerReady bool) []*rtp.Packet {
	t.Helper()
	before := make([]ConnectionMediaStats, len(clients))
	reads := make([]uint64, len(clients))
	for i, c := range clients {
		before[i] = v03Stats(t, f, c)
		reads[i] = c.readCount.Load()
	}
	req, lease := clients[speaker].claim()
	clients[speaker].renew(req, lease)
	started := time.Now()
	clients[speaker].audio(count) // Exactly count WriteRTP successes; 20 ms pacing.
	var listenerPackets []*rtp.Packet
	for i, c := range clients {
		if i == speaker || (i == 2 && !listenerReady) {
			continue
		}
		packets := c.receive(count)
		if i == 2 {
			listenerPackets = packets
		}
	}
	// Include a 200 ms tail for delayed/duplicate/leaked packets before asserting exact totals.
	time.Sleep(200 * time.Millisecond)
	clients[speaker].release(req, lease)
	for i, c := range clients {
		after := v03Stats(t, f, c)
		wantRead, wantWrite, wantUp, wantAdmitted := uint64(count), uint64(count), uint64(0), uint64(0)
		if i == speaker {
			wantRead, wantWrite, wantUp, wantAdmitted = 0, 0, uint64(count), uint64(count)
		}
		if i == 2 && !listenerReady {
			wantRead, wantWrite = 0, 0
		}
		gotRead := c.readCount.Load() - reads[i]
		if gotRead != wantRead || after.WriteSuccess-before[i].WriteSuccess != wantWrite || after.RTPRead-before[i].RTPRead != wantUp || after.SenderAdmitted-before[i].SenderAdmitted != wantAdmitted || after.WriteErrors-before[i].WriteErrors != 0 {
			t.Fatalf("speaker=%s client=%s received=%d/%d writes=%d/%d upstream=%d/%d admitted=%d/%d errors=%d", clients[speaker].name, c.name, gotRead, wantRead, after.WriteSuccess-before[i].WriteSuccess, wantWrite, after.RTPRead-before[i].RTPRead, wantUp, after.SenderAdmitted-before[i].SenderAdmitted, wantAdmitted, after.WriteErrors-before[i].WriteErrors)
		}
		if i == 2 && !listenerReady && after.ReceiverSkipped["audio_not_ready"]-before[i].ReceiverSkipped["audio_not_ready"] != uint64(count) {
			t.Fatal("not-ready listener skip mismatch")
		}
		t.Logf("phase speaker=%s client=%s send=%d server_upstream=%d admitted=%d server_writes=%d actual_decrypted_RTP=%d write_errors=%d window=%s", clients[speaker].name, c.name, int(wantUp), after.RTPRead-before[i].RTPRead, after.SenderAdmitted-before[i].SenderAdmitted, after.WriteSuccess-before[i].WriteSuccess, gotRead, after.WriteErrors-before[i].WriteErrors, time.Since(started).Round(time.Millisecond))
	}
	return listenerPackets
}

func TestV03RecvonlyCoexistence(t *testing.T) {
	for _, network := range []webrtc.NetworkType{webrtc.NetworkTypeUDP4, webrtc.NetworkTypeTCP4} {
		t.Run(network.String(), func(t *testing.T) {
			f := configuredFixture(t, false, v03Loopback)
			v03Port(t, f.http.Listener.Addr())
			clients := []*rtcClient{v03Client(t, f, "alice", network, false), v03Client(t, f, "bob", network, false), v03Client(t, f, "carol", network, true)}
			// A true recvonly peer sends no media during this idle period or later.
			time.Sleep(6500 * time.Millisecond)
			for _, c := range clients {
				// An unchanged client_state does not cause a state broadcast.
				// Inspect current server readiness without expecting a new event.
				v03Ready(t, c, true)
				if c.readCount.Load() != 0 || v03Stats(t, f, c).RTPRead != 0 {
					t.Fatal("unexpected RTP during idle")
				}
			}
			t.Log("6.5s idle: all three connected/listening/ready; all upstream and downstream RTP counts zero")
			var last *rtp.Packet
			for _, speaker := range []int{0, 1, 0} {
				packets := v03Phase(t, f, clients, speaker, 60, true)
				if last != nil && (packets[0].SSRC != last.SSRC || packets[0].SequenceNumber != last.SequenceNumber+1 || int32(packets[0].Timestamp-last.Timestamp) <= 0) {
					t.Fatal("recvonly timeline broke on speaker switch")
				}
				last = packets[len(packets)-1]
			}
			v03State(t, clients[2], false)
			v03Phase(t, f, clients, 1, 10, false)
			v03State(t, clients[2], true)
			v03Phase(t, f, clients, 1, 10, true)
			for _, c := range clients {
				s := v03Stats(t, f, c)
				t.Logf("TOTAL client=%s upstream=%d admitted=%d writes=%d actual_decrypted_RTP=%d not_ready_skips=%d errors=%d", c.name, s.RTPRead, s.SenderAdmitted, s.WriteSuccess, c.readCount.Load(), s.ReceiverSkipped["audio_not_ready"], s.WriteErrors)
			}
		})
	}
}
