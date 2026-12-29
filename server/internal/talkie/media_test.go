package talkie

import (
	"net"
	"strconv"
	"strings"
	"sync/atomic"
	"testing"

	"github.com/pion/ice/v4"
	"github.com/pion/interceptor"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

type controlledPacketConn struct {
	net.PacketConn
	blocked atomic.Bool
	dropped atomic.Uint64
}

func (c *controlledPacketConn) WriteTo(b []byte, addr net.Addr) (int, error) {
	if c.blocked.Load() {
		c.dropped.Add(1)
		return len(b), nil
	}
	return c.PacketConn.WriteTo(b, addr)
}

func clientAPI(t *testing.T, network webrtc.NetworkType) *webrtc.API {
	return configuredClientAPI(t, network, nil)
}
func configuredClientAPI(t *testing.T, network webrtc.NetworkType, configure func(*webrtc.SettingEngine)) *webrtc.API {
	t.Helper()
	engine := &webrtc.MediaEngine{}
	if err := engine.RegisterCodec(webrtc.RTPCodecParameters{RTPCodecCapability: opus, PayloadType: 109}, webrtc.RTPCodecTypeAudio); err != nil {
		t.Fatal(err)
	}
	se := webrtc.SettingEngine{}
	se.SetIncludeLoopbackCandidate(true)
	se.SetNetworkTypes([]webrtc.NetworkType{network})
	se.SetICEMulticastDNSMode(ice.MulticastDNSModeDisabled)
	if configure != nil {
		configure(&se)
	}
	return webrtc.NewAPI(webrtc.WithMediaEngine(engine), webrtc.WithSettingEngine(se), webrtc.WithInterceptorRegistry(&interceptor.Registry{}))
}
func TestAdvertisedEmulatorCandidatesUseBoundPorts(t *testing.T) {
	m, err := NewMedia(Config{UDPAddr: "127.0.0.1:0", TCPAddr: "127.0.0.1:0", AdvertiseIPs: []string{"10.0.2.2"}})
	if err != nil {
		t.Fatal(err)
	}
	defer m.Close()
	p, err := m.Peer(func(*rtp.Packet) {}, func(bool) {})
	if err != nil {
		t.Fatal(err)
	}
	defer p.Close()
	client, err := clientAPI(t, webrtc.NetworkTypeUDP4).NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		t.Fatal(err)
	}
	defer client.Close()
	if _, err = client.AddTransceiverFromKind(webrtc.RTPCodecTypeAudio); err != nil {
		t.Fatal(err)
	}
	offer, err := client.CreateOffer(nil)
	if err != nil {
		t.Fatal(err)
	}
	if err = client.SetLocalDescription(offer); err != nil {
		t.Fatal(err)
	}
	answer, err := p.Answer(offer.SDP)
	if err != nil {
		t.Fatal(err)
	}
	udpPort := m.udp.GetListenAddresses()[0].(*net.UDPAddr).Port
	tcpPort := m.tcp.(*ice.TCPMuxDefault).LocalAddr().(*net.TCPAddr).Port
	var udp, tcp bool
	for _, line := range strings.Split(answer, "\r\n") {
		if !strings.HasPrefix(line, "a=candidate:") {
			continue
		}
		fields := strings.Fields(line)
		if len(fields) < 8 {
			t.Fatal("invalid candidate")
		}
		if fields[4] != "10.0.2.2" {
			t.Fatalf("candidate published unexpected IP %s", fields[4])
		}
		switch strings.ToLower(fields[2]) {
		case "udp":
			if fields[5] != strconv.Itoa(udpPort) {
				t.Fatal("UDP candidate port differs from bound port")
			}
			udp = true
			t.Logf("candidate UDP 10.0.2.2:%d matches loopback mux", udpPort)
		case "tcp":
			if fields[5] != strconv.Itoa(tcpPort) || !strings.Contains(line, "tcptype passive") {
				t.Fatal("TCP candidate mismatch")
			}
			tcp = true
			t.Logf("candidate TCP 10.0.2.2:%d passive matches loopback mux", tcpPort)
		}
	}
	if !udp || !tcp {
		t.Fatalf("missing candidates: udp=%v tcp=%v", udp, tcp)
	}
	if !strings.Contains(answer, "a=rtpmap:109 opus/48000/2") {
		t.Fatal("server did not negotiate client Opus payload type 109")
	}
}

func TestReceiverTimelineSurvivesSpeakerSwitch(t *testing.T) {
	// Timeline mapping is also verified over SRTP in TestWebRTCBidirectionalAndFiltering.
	p := &MediaPeer{sequence: 100, timestamp: 10000, source: "a", sourceTimestamp: 6000}
	track, err := webrtc.NewTrackLocalStaticRTP(opus, "audio", "family")
	if err != nil {
		t.Fatal(err)
	}
	p.track = track
	for _, input := range []struct {
		source string
		ts     uint32
	}{{"a", 6960}, {"b", 987000}, {"b", 987960}, {"a", 10000}} {
		previousSeq, previousTS := p.sequence, p.timestamp
		if err = p.Forward(input.source, &rtp.Packet{Header: rtp.Header{Version: 2, Timestamp: input.ts}, Payload: []byte{0xf8, 0xff, 0xfe}}); err != nil {
			t.Fatal(err)
		}
		if p.sequence != previousSeq+1 || p.timestamp != previousTS+960 {
			t.Fatal("receiver timeline jumped on source switch")
		}
	}
}
