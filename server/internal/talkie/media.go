package talkie

import (
	"errors"
	"io"
	"net"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/pion/ice/v4"
	"github.com/pion/interceptor"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

var opus = webrtc.RTPCodecCapability{MimeType: webrtc.MimeTypeOpus, ClockRate: 48000, Channels: 2, SDPFmtpLine: "minptime=10;useinbandfec=1;stereo=0;sprop-stereo=0;maxaveragebitrate=20000"}

type Media struct {
	api *webrtc.API
	udp ice.UDPMux
	tcp ice.TCPMux
}

// ICE-TCP has no application write queue. Bound a stalled kernel write so one
// slow listener cannot hold the floor/media mutex indefinitely. TCP's own
// retransmission and in-flight data are transport behavior, not a speech cache.
type mediaListener struct{ net.Listener }
type mediaConn struct{ net.Conn }

func (l mediaListener) Accept() (net.Conn, error) {
	c, err := l.Listener.Accept()
	if err != nil {
		return nil, err
	}
	return mediaConn{c}, nil
}
func (c mediaConn) Write(b []byte) (int, error) {
	if err := c.Conn.SetWriteDeadline(time.Now().Add(25 * time.Millisecond)); err != nil {
		return 0, err
	}
	n, err := c.Conn.Write(b)
	if err != nil {
		_ = c.Conn.Close()
	}
	return n, err
}

func NewMedia(c Config) (*Media, error) {
	return newMedia(c, nil)
}
func newMedia(c Config, configure func(*webrtc.SettingEngine)) (*Media, error) {
	conn, err := net.ListenPacket("udp4", c.UDPAddr)
	if err != nil {
		return nil, err
	}
	udp := ice.NewUDPMuxDefault(ice.UDPMuxParams{UDPConn: conn})
	listener, err := net.Listen("tcp4", c.TCPAddr)
	if err != nil {
		udp.Close()
		return nil, err
	}
	tcp := ice.NewTCPMuxDefault(ice.TCPMuxParams{Listener: mediaListener{listener}, ReadBufferSize: 128, WriteBufferSize: 0})
	se := webrtc.SettingEngine{}
	se.SetLite(true)
	se.SetNetworkTypes([]webrtc.NetworkType{webrtc.NetworkTypeUDP4, webrtc.NetworkTypeTCP4})
	se.SetICEUDPMux(udp)
	se.SetICETCPMux(tcp)
	se.SetIncludeLoopbackCandidate(true)
	se.SetICEMulticastDNSMode(ice.MulticastDNSModeDisabled)
	if len(c.AdvertiseIPs) > 0 {
		se.SetNAT1To1IPs(c.AdvertiseIPs, webrtc.ICECandidateTypeHost)
	}
	if configure != nil {
		configure(&se)
	}
	engine := &webrtc.MediaEngine{}
	if err = engine.RegisterCodec(webrtc.RTPCodecParameters{RTPCodecCapability: opus, PayloadType: 111}, webrtc.RTPCodecTypeAudio); err != nil {
		udp.Close()
		tcp.Close()
		return nil, err
	}
	// No NACK retransmit cache: speech after release is never replayed by this service.
	api := webrtc.NewAPI(webrtc.WithSettingEngine(se), webrtc.WithMediaEngine(engine), webrtc.WithInterceptorRegistry(&interceptor.Registry{}))
	return &Media{api: api, udp: udp, tcp: tcp}, nil
}
func (m *Media) Close() error { return errors.Join(m.udp.Close(), m.tcp.Close()) }

type MediaPeer struct {
	pc             *webrtc.PeerConnection
	track          *webrtc.TrackLocalStaticRTP
	negotiation    sync.Mutex
	rtpRead        atomic.Uint64
	invalidPayload atomic.Uint64
	outOfOrder     atomic.Uint64
	rtcState       atomic.Int32
	rtcTransitions atomic.Uint64
	writeAttempts  atomic.Uint64
	writeSuccess   atomic.Uint64
	writeErrors    atomic.Uint64
	writer         interface{ WriteRTP(*rtp.Packet) error }
	// Outbound RTP state is owned by this listener's sole immediate-write worker.
	sequence        uint16
	timestamp       uint32
	source          string
	sourceTimestamp uint32
}

func (m *Media) Peer(onPacket func(*rtp.Packet), onState func(bool)) (*MediaPeer, error) {
	pc, err := m.api.NewPeerConnection(webrtc.Configuration{})
	if err != nil {
		return nil, err
	}
	track, err := webrtc.NewTrackLocalStaticRTP(opus, "family-audio", "family")
	if err != nil {
		pc.Close()
		return nil, err
	}
	sender, err := pc.AddTrack(track)
	if err != nil {
		pc.Close()
		return nil, err
	}
	p := &MediaPeer{pc: pc, track: track}
	p.rtcState.Store(int32(webrtc.PeerConnectionStateNew))
	go func() {
		b := make([]byte, 1500)
		for {
			if _, _, err := sender.Read(b); err != nil {
				return
			}
		}
	}()
	pc.OnConnectionStateChange(func(state webrtc.PeerConnectionState) {
		p.rtcState.Store(int32(state))
		p.rtcTransitions.Add(1)
		onState(state == webrtc.PeerConnectionStateConnected)
	})
	pc.OnTrack(func(remote *webrtc.TrackRemote, receiver *webrtc.RTPReceiver) {
		if remote.Kind() != webrtc.RTPCodecTypeAudio || !strings.EqualFold(remote.Codec().MimeType, webrtc.MimeTypeOpus) {
			return
		}
		var last uint16
		var lastTS uint32
		started := false
		for {
			packet, _, err := remote.ReadRTP()
			if err != nil {
				return
			}
			p.rtpRead.Add(1)
			// No replay, out-of-order frames, empty frames or huge datagrams.
			if len(packet.Payload) == 0 || len(packet.Payload) > 1500 {
				p.invalidPayload.Add(1)
				continue
			}
			if started && (int16(packet.SequenceNumber-last) <= 0 || int32(packet.Timestamp-lastTS) <= 0) {
				p.outOfOrder.Add(1)
				continue
			}
			last = packet.SequenceNumber
			lastTS = packet.Timestamp
			started = true
			onPacket(packet)
		}
	})
	return p, nil
}
func (p *MediaPeer) Answer(sdp string) (string, error) {
	p.negotiation.Lock()
	defer p.negotiation.Unlock()
	if len(sdp) > 64*1024 {
		return "", errors.New("SDP too large")
	}
	if p.pc.SignalingState() != webrtc.SignalingStateStable {
		return "", errors.New("negotiation already in progress")
	}
	if err := p.pc.SetRemoteDescription(webrtc.SessionDescription{Type: webrtc.SDPTypeOffer, SDP: sdp}); err != nil {
		return "", err
	}
	answer, err := p.pc.CreateAnswer(nil)
	if err != nil {
		return "", err
	}
	gathered := webrtc.GatheringCompletePromise(p.pc)
	if err = p.pc.SetLocalDescription(answer); err != nil {
		return "", err
	}
	select {
	case <-gathered:
	case <-time.After(6 * time.Second):
		return "", errors.New("ICE gathering timed out")
	}
	description := p.pc.LocalDescription()
	if description == nil {
		return "", io.ErrClosedPipe
	}
	return description.SDP, nil
}
func (p *MediaPeer) Candidate(c webrtc.ICECandidateInit) error { return p.pc.AddICECandidate(c) }
func (p *MediaPeer) Close()                                    { _ = p.pc.Close() }
func (p *MediaPeer) Forward(source string, packet *rtp.Packet) error {
	step := uint32(960)
	changed := p.source != source
	if !changed {
		delta := packet.Timestamp - p.sourceTimestamp
		if delta > 0 && delta <= 5760 {
			step = delta
		}
	}
	p.sequence++
	p.timestamp += step
	p.source = source
	p.sourceTimestamp = packet.Timestamp
	// Preserve just the Opus payload; each listener has one stable SSRC/track and timeline.
	out := &rtp.Packet{Header: rtp.Header{Version: 2, SequenceNumber: p.sequence, Timestamp: p.timestamp, Marker: changed}, Payload: packet.Payload}
	if p.writer != nil {
		return p.writer.WriteRTP(out)
	}
	return p.track.WriteRTP(out)
}
