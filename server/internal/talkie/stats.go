package talkie

import (
	"github.com/pion/webrtc/v4"
	"sort"
	"sync/atomic"
	"time"
)

// These are packet counters, not audible-delivery acknowledgements. Snapshots
// copy only counters and non-secret connection IDs; no RTP/SDP/token is retained.
type ConnectionMediaStats struct {
	ConnectionID    string            `json:"connection_id"`
	JoinedAtMS      int64             `json:"joined_at_ms"`
	ClosedAtMS      int64             `json:"closed_at_ms,omitempty"`
	ReadySinceMS    int64             `json:"ready_since_ms,omitempty"`
	RTCState        string            `json:"rtc_state"`
	RTCTransitions  uint64            `json:"rtc_transitions"`
	Listening       bool              `json:"listening"`
	AudioReady      bool              `json:"audio_ready"`
	RTPRead         uint64            `json:"rtp_read"`
	InvalidPayload  uint64            `json:"invalid_payload"`
	OutOfOrder      uint64            `json:"out_of_order"`
	SenderAdmitted  uint64            `json:"sender_admitted"`
	SenderRejected  map[string]uint64 `json:"sender_rejected"`
	NoRecipient     uint64            `json:"no_recipient"`
	ReceiverSkipped map[string]uint64 `json:"receiver_skipped"`
	WriteAttempts   uint64            `json:"write_attempts"`
	WriteSuccess    uint64            `json:"write_success"`
	WriteErrors     uint64            `json:"write_errors"`
	Eligible        uint64            `json:"eligible"`
	Dispatched      uint64            `json:"dispatched"`
	BusyDrops       uint64            `json:"busy_drops"`
}
type MediaStats struct {
	AtMS        int64                  `json:"at_ms"`
	Scope       string                 `json:"scope"`
	Forwarded   uint64                 `json:"forwarded"`
	Dropped     uint64                 `json:"dropped"`
	Connections []ConnectionMediaStats `json:"connections"`
}

func copyCounts(in map[string]uint64) map[string]uint64 {
	out := make(map[string]uint64, len(in))
	for k, v := range in {
		out[k] = v
	}
	return out
}
func (h *Hub) peerStatsLocked(p *peer) ConnectionMediaStats {
	s := *p.stats
	s.Listening = p.listening
	s.AudioReady = p.audioReady
	s.SenderRejected = copyCounts(s.SenderRejected)
	s.ReceiverSkipped = copyCounts(s.ReceiverSkipped)
	if p.media != nil {
		s.RTCState = webrtc.PeerConnectionState(p.media.rtcState.Load()).String()
		s.RTCTransitions = p.media.rtcTransitions.Load()
		s.RTPRead = p.media.rtpRead.Load()
		s.InvalidPayload = p.media.invalidPayload.Load()
		s.OutOfOrder = p.media.outOfOrder.Load()
		s.WriteAttempts = p.media.writeAttempts.Load()
		s.WriteSuccess = p.media.writeSuccess.Load()
		s.WriteErrors = p.media.writeErrors.Load()
	}
	return s
}

// MediaStats is inexpensive and does not query SQLite. Callers log AFTER it
// releases the media mutex. Current connections plus the last 32 closes remain.
func (h *Hub) MediaStats() MediaStats {
	h.mu.Lock()
	defer h.mu.Unlock()
	snapshot := MediaStats{AtMS: time.Now().UnixMilli(), Scope: "process totals; per connection since join; last 32 closed", Forwarded: atomic.LoadUint64(&h.forwarded), Dropped: h.dropped, Connections: make([]ConnectionMediaStats, 0, len(h.peers)+len(h.mediaHistory))}
	for _, p := range h.peers {
		snapshot.Connections = append(snapshot.Connections, h.peerStatsLocked(p))
	}
	for _, s := range h.mediaHistory {
		s.SenderRejected = copyCounts(s.SenderRejected)
		s.ReceiverSkipped = copyCounts(s.ReceiverSkipped)
		snapshot.Connections = append(snapshot.Connections, s)
	}
	sort.Slice(snapshot.Connections, func(i, j int) bool { return snapshot.Connections[i].JoinedAtMS < snapshot.Connections[j].JoinedAtMS })
	return snapshot
}
func (h *Hub) readinessLocked(p *peer, wasReady bool, now time.Time) {
	if p.ready() && !wasReady {
		p.stats.ReadySinceMS = now.UnixMilli()
	} else if !p.ready() {
		p.stats.ReadySinceMS = 0
	}
}
