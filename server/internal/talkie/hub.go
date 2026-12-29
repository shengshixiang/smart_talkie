package talkie

import (
	"encoding/json"
	"net/http"
	"sort"
	"strings"
	"sync"
	"sync/atomic"
	"time"

	"github.com/google/uuid"
	"github.com/gorilla/websocket"
	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

type message map[string]any
type member struct {
	ID          string `json:"id"`
	DisplayName string `json:"display_name"`
	Listening   bool   `json:"listening"`
	Ready       bool   `json:"rtc_ready"`
}
type clientMessage struct {
	V             int             `json:"v"`
	Type          string          `json:"type"`
	RequestID     string          `json:"request_id"`
	LeaseID       string          `json:"lease_id"`
	Seq           *int64          `json:"seq"`
	Listening     *bool           `json:"listening"`
	Foreground    *bool           `json:"foreground"`
	AudioReady    *bool           `json:"audio_ready"`
	SDP           string          `json:"sdp"`
	Candidate     json.RawMessage `json:"candidate"`
	SDPMid        *string         `json:"sdp_mid"`
	SDPMLineIndex *uint16         `json:"sdp_mline_index"`
}
type peer struct {
	id                                           string
	user                                         User
	token                                        string
	ws                                           *websocket.Conn
	out                                          chan message
	done                                         chan struct{}
	closed                                       bool
	final                                        message
	closeCode                                    int
	media                                        *MediaPeer
	lastPing                                     time.Time
	expires                                      time.Time
	listening, foreground, audioReady, connected bool
	negotiating, offered, remoteSet              bool
	pending                                      []webrtc.ICECandidateInit
	candidates                                   map[string]bool
	iceEnded                                     bool
	messageWindow                                time.Time
	messageCount                                 int
	stats                                        *ConnectionMediaStats
	rtpJobs                                      chan rtpJob
}

type rtpJob struct {
	sourceID, leaseID string
	packet            *rtp.Packet
}

func (p *peer) ready() bool { return p.connected && p.audioReady }

type Hub struct {
	mu sync.Mutex
	// Authentication mutations and registration serialize here, independently of RTP.
	// Revoke peers under mu BEFORE committing a revocation in SQLite.
	authMu       sync.RWMutex
	store        *Store
	media        *Media
	floor        *Floor
	peers        map[string]*peer
	version      uint64
	stop         chan struct{}
	wg           sync.WaitGroup
	closeOnce    sync.Once
	forwarded    uint64
	dropped      uint64
	mediaHistory []ConnectionMediaStats
	closing      bool
}

func NewHub(store *Store, media *Media) *Hub {
	h := &Hub{store: store, media: media, floor: NewFloor(), peers: make(map[string]*peer), stop: make(chan struct{})}
	h.wg.Add(1)
	go func() {
		defer h.wg.Done()
		ticker := time.NewTicker(50 * time.Millisecond)
		defer ticker.Stop()
		for {
			select {
			case now := <-ticker.C:
				h.mu.Lock()
				h.sweepLocked(now)
				h.mu.Unlock()
			case <-h.stop:
				return
			}
		}
	}()
	return h
}
func (h *Hub) Close() {
	h.closeOnce.Do(func() {
		close(h.stop)
		h.mu.Lock()
		h.closing = true
		for _, p := range h.peers {
			h.closeLocked(p, 1001, nil, "DISCONNECTED")
		}
		h.mu.Unlock()
		h.wg.Wait()
	})
}
func (h *Hub) sendLocked(p *peer, m message) {
	if p.closed {
		return
	}
	m["v"] = 1
	select {
	case p.out <- m:
	default:
		h.closeLocked(p, 4003, nil, "DISCONNECTED")
	}
}
func (h *Hub) membersLocked() []member {
	members := make([]member, 0, len(h.peers))
	for _, p := range h.peers {
		members = append(members, member{p.user.ID, p.user.DisplayName, p.listening, p.ready()})
	}
	sort.Slice(members, func(i, j int) bool { return members[i].ID < members[j].ID })
	return members
}
func (h *Hub) floorViewLocked() any {
	g := h.floor.Current()
	if g == nil {
		return nil
	}
	p := h.peers[g.Owner]
	if p == nil {
		return nil
	}
	return message{"holder_id": p.user.ID, "request_id": g.RequestID, "lease_id": g.ID, "granted_at_ms": g.GrantedAt.UnixMilli(), "lease_expires_at_ms": g.Expires.UnixMilli(), "talk_deadline_ms": g.Deadline.UnixMilli()}
}
func (h *Hub) stateLocked() {
	h.version++
	members, floor := h.membersLocked(), h.floorViewLocked()
	// Build separate map objects because sendLocked adds the envelope version.
	for _, p := range h.peers {
		h.sendLocked(p, message{"type": "state", "state_version": h.version, "server_time_ms": time.Now().UnixMilli(), "members": members, "floor": floor})
	}
}
func (h *Hub) revokeLocked(g *Grant, reason string) {
	if g == nil {
		return
	}
	h.version++
	if p := h.peers[g.Owner]; p != nil {
		h.sendLocked(p, message{"type": "floor_revoked", "request_id": g.RequestID, "lease_id": g.ID, "reason": reason, "state_version": h.version})
	}
	h.stateLocked()
}
func (h *Hub) closeLocked(p *peer, code int, final message, reason string) {
	if p.closed {
		return
	}
	p.closed = true
	// Floor's exclusive gate also drains already-admitted listener writes.
	g := h.floor.Revoke(p.id)
	p.stats.ClosedAtMS = time.Now().UnixMilli()
	h.mediaHistory = append(h.mediaHistory, h.peerStatsLocked(p))
	if len(h.mediaHistory) > 32 {
		h.mediaHistory = h.mediaHistory[len(h.mediaHistory)-32:]
	}
	p.closeCode = code
	p.final = final
	delete(h.peers, p.id)
	// Retire this exact connection; a late close cannot touch its replacement.
	h.floor.Forget(p.id)
	close(p.done)
	if p.media != nil {
		go p.media.Close()
	}
	h.revokeLocked(g, reason)
	h.ensureListenersLocked(time.Now())
	h.stateLocked()
}
func (h *Hub) revokeUserLocked(id, reason string) {
	for _, p := range h.peers {
		if p.user.ID == id {
			h.closeLocked(p, 4001, message{"v": 1, "type": "session_revoked", "reason": reason}, "SESSION_REVOKED")
		}
	}
}
func (h *Hub) listenersLocked(owner string, now time.Time) bool {
	for _, p := range h.peers {
		if p.id != owner && p.listening && p.ready() && now.Before(p.expires) && now.Sub(p.lastPing) < HeartbeatTimeout {
			return true
		}
	}
	return false
}
func (h *Hub) ensureListenersLocked(now time.Time) {
	if g := h.floor.Current(); g != nil && !h.listenersLocked(g.Owner, now) {
		h.revokeLocked(h.floor.Revoke(g.Owner), "NO_LISTENERS")
	}
}
func (h *Hub) sweepLocked(now time.Time) {
	for _, p := range h.peers {
		if now.Sub(p.lastPing) >= HeartbeatTimeout {
			h.closeLocked(p, 4003, nil, "DISCONNECTED")
			continue
		}
		if !now.Before(p.expires) {
			h.closeLocked(p, 4001, message{"v": 1, "type": "session_revoked", "reason": "EXPIRED"}, "SESSION_REVOKED")
		}
	}
	if g := h.floor.Current(); g != nil {
		reason := ""
		if !now.Before(g.Deadline) {
			reason = "MAX_DURATION"
		} else if !now.Before(g.Expires) {
			reason = "LEASE_EXPIRED"
		}
		if reason != "" {
			h.revokeLocked(h.floor.Revoke(g.Owner), reason)
		}
	}
	h.ensureListenersLocked(now)
}
func (h *Hub) forward(p *peer, packet *rtp.Packet) {
	h.mu.Lock()
	defer h.mu.Unlock()
	now := time.Now()
	reason := ""
	switch {
	case p.closed || h.peers[p.id] != p:
		reason = "closed"
	case !now.Before(p.expires):
		reason = "session_expired"
	case now.Sub(p.lastPing) >= HeartbeatTimeout:
		reason = "heartbeat_expired"
	case !p.foreground:
		reason = "background"
	case !p.listening:
		reason = "not_listening"
	case !p.ready():
		reason = "not_ready"
	case !h.floor.Allowed(p.id, now):
		reason = "no_valid_lease"
	}
	if reason != "" {
		h.dropped++
		p.stats.SenderRejected[reason]++
		return
	}
	p.stats.SenderAdmitted++
	grant := h.floor.Current()
	recipients := 0
	for _, listener := range h.peers {
		if listener == p {
			continue
		}
		reason = ""
		switch {
		case !listener.listening:
			reason = "not_listening"
		case !listener.connected:
			reason = "rtc_not_connected"
		case !listener.audioReady:
			reason = "audio_not_ready"
		case !now.Before(listener.expires):
			reason = "session_expired"
		case now.Sub(listener.lastPing) >= HeartbeatTimeout:
			reason = "heartbeat_expired"
		case !h.floor.Allowed(p.id, time.Now()):
			reason = "lease_expired_during_fanout"
		}
		if reason != "" {
			listener.stats.ReceiverSkipped[reason]++
			continue
		}
		listener.stats.Eligible++
		// Unbuffered/nonblocking: a slow listener drops this live frame instead
		// of accumulating speech or delaying other listeners/control messages.
		select {
		case listener.rtpJobs <- rtpJob{sourceID: p.id, leaseID: grant.ID, packet: packet}:
			recipients++
			listener.stats.Dispatched++
		default:
			listener.stats.BusyDrops++
		}
	}
	if recipients == 0 {
		p.stats.NoRecipient++
	}
}

func (h *Hub) mediaWriteLoop(p *peer) {
	defer h.wg.Done()
	for {
		select {
		case <-p.done:
			return
		case job := <-p.rtpJobs:
			h.mu.Lock()
			now := time.Now()
			source := h.peers[job.sourceID]
			if p.closed || source == nil || source.closed || !p.listening || !p.ready() || !now.Before(p.expires) || now.Sub(p.lastPing) >= HeartbeatTimeout || !source.foreground || !source.listening || !source.ready() || !now.Before(source.expires) || now.Sub(source.lastPing) >= HeartbeatTimeout {
				p.stats.ReceiverSkipped["ineligible_before_write"]++
				h.mu.Unlock()
				continue
			}
			unlock := h.floor.LockAllowed(source.id, job.leaseID, now)
			if unlock == nil {
				p.stats.ReceiverSkipped["stale_before_write"]++
				h.mu.Unlock()
				continue
			}
			p.media.writeAttempts.Add(1)
			h.mu.Unlock()
			err := p.media.Forward(job.sourceID, job.packet)
			if err == nil {
				p.media.writeSuccess.Add(1)
				atomic.AddUint64(&h.forwarded, 1)
			} else {
				p.media.writeErrors.Add(1)
			}
			unlock() // No network I/O or media lock acquisition while holding Hub.mu.
		}
	}
}
func (h *Hub) RTCState(p *peer, connected bool) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if p.closed || p.connected == connected {
		return
	}
	wasReady := p.ready()
	p.connected = connected
	p.stats.RTCTransitions++
	p.stats.RTCState = "not_connected"
	if connected {
		p.stats.RTCState = "connected"
	}
	h.readinessLocked(p, wasReady, time.Now())
	if !connected {
		h.revokeLocked(h.floor.Revoke(p.id), "AUDIO_INTERRUPTED")
	}
	h.ensureListenersLocked(time.Now())
	h.stateLocked()
}
func (h *Hub) ServeWS(w http.ResponseWriter, r *http.Request, origin func(string) bool) {
	p := h.registerWS(w, r, origin)
	if p == nil {
		return
	}
	defer func() { h.mu.Lock(); h.closeLocked(p, 1000, nil, "DISCONNECTED"); h.mu.Unlock() }()
	p.ws.SetReadLimit(128 * 1024)
	for {
		kind, data, err := p.ws.ReadMessage()
		if err != nil {
			return
		}
		if kind != websocket.TextMessage {
			h.bad(p, "BAD_MESSAGE", "")
			continue
		}
		var m clientMessage
		if json.Unmarshal(data, &m) != nil {
			h.bad(p, "BAD_MESSAGE", "")
			continue
		}
		h.handle(p, m)
	}
}
func (h *Hub) registerWS(w http.ResponseWriter, r *http.Request, origin func(string) bool) *peer {
	h.authMu.RLock()
	defer h.authMu.RUnlock()
	if value := r.Header.Get("Origin"); value != "" && !origin(value) {
		httpError(w, 403, "FORBIDDEN", "Origin 不合法")
		return nil
	}
	if !contains(websocket.Subprotocols(r), "talkie.v1") {
		httpError(w, 400, "BAD_REQUEST", "需要 talkie.v1 子协议")
		return nil
	}
	token := bearer(r)
	u, err := h.store.Authenticate(token)
	if err != nil {
		authError(w, err)
		return nil
	}
	expires := time.UnixMilli(h.store.SessionExpiry(token))
	h.mu.Lock()
	defer h.mu.Unlock()
	if h.closing {
		httpError(w, 503, "NOT_READY", "服务正在关闭")
		return nil
	}
	upgrader := websocket.Upgrader{Subprotocols: []string{"talkie.v1"}, CheckOrigin: func(*http.Request) bool { return true }, HandshakeTimeout: 3 * time.Second}
	ws, err := upgrader.Upgrade(w, r, nil)
	if err != nil {
		return nil
	}
	for _, old := range h.peers {
		if old.user.ID == u.ID {
			h.closeLocked(old, 4001, message{"v": 1, "type": "session_revoked", "reason": "REPLACED"}, "SESSION_REVOKED")
		}
	}
	p := &peer{id: randomID(), user: u, token: token, ws: ws, out: make(chan message, 128), done: make(chan struct{}), lastPing: time.Now(), expires: expires, candidates: make(map[string]bool)}
	p.stats = &ConnectionMediaStats{ConnectionID: p.id, JoinedAtMS: time.Now().UnixMilli(), RTCState: "new", SenderRejected: make(map[string]uint64), ReceiverSkipped: make(map[string]uint64)}
	p.rtpJobs = make(chan rtpJob)
	p.media, err = h.media.Peer(func(packet *rtp.Packet) { h.forward(p, packet) }, func(ready bool) { h.RTCState(p, ready) })
	if err != nil {
		ws.Close()
		return nil
	}
	h.peers[p.id] = p
	h.wg.Add(1)
	go h.mediaWriteLoop(p)
	h.version++
	h.sendLocked(p, message{"type": "welcome", "connection_id": p.id, "self_id": u.ID, "server_time_ms": time.Now().UnixMilli(), "heartbeat_interval_ms": 1000, "heartbeat_timeout_ms": 2500, "max_talk_ms": 60000, "state_version": h.version, "members": h.membersLocked(), "floor": h.floorViewLocked()})
	h.stateLocked()
	h.wg.Add(1)
	go h.writeLoop(p)
	return p
}
func contains(values []string, want string) bool {
	for _, s := range values {
		if s == want {
			return true
		}
	}
	return false
}
func (h *Hub) writeLoop(p *peer) {
	defer h.wg.Done()
	defer p.ws.Close()
	for {
		select {
		case m := <-p.out:
			p.ws.SetWriteDeadline(time.Now().Add(time.Second))
			if p.ws.WriteJSON(m) != nil {
				h.mu.Lock()
				h.closeLocked(p, 4003, nil, "DISCONNECTED")
				h.mu.Unlock()
				return
			}
		case <-p.done:
			p.ws.SetWriteDeadline(time.Now().Add(time.Second))
			if p.final != nil {
				_ = p.ws.WriteJSON(p.final)
			}
			_ = p.ws.WriteControl(websocket.CloseMessage, websocket.FormatCloseMessage(p.closeCode, ""), time.Now().Add(time.Second))
			return
		}
	}
}
func (h *Hub) bad(p *peer, code, request string) {
	h.mu.Lock()
	defer h.mu.Unlock()
	h.errorLocked(p, code, request)
}
func (h *Hub) errorLocked(p *peer, code, request string) {
	m := message{"type": "error", "code": code, "message": "信令请求无法处理"}
	if request != "" {
		m["request_id"] = request
	}
	h.sendLocked(p, m)
}
func (h *Hub) grantLocked(p *peer, g *Grant) {
	h.sendLocked(p, message{"type": "floor_granted", "request_id": g.RequestID, "lease_id": g.ID, "holder_id": p.user.ID, "granted_at_ms": g.GrantedAt.UnixMilli(), "lease_expires_at_ms": g.Expires.UnixMilli(), "talk_deadline_ms": g.Deadline.UnixMilli(), "state_version": h.version})
}
func (h *Hub) handle(p *peer, m clientMessage) {
	h.mu.Lock()
	defer h.mu.Unlock()
	if p.closed {
		return
	}
	now := time.Now()
	h.sweepLocked(now)
	if p.closed {
		return
	}
	if now.Sub(p.messageWindow) >= time.Second {
		p.messageWindow = now
		p.messageCount = 0
	}
	p.messageCount++
	if p.messageCount > 100 {
		h.errorLocked(p, "RATE_LIMITED", m.RequestID)
		return
	}
	if m.V != 1 {
		h.errorLocked(p, "UNSUPPORTED_VERSION", m.RequestID)
		h.closeLocked(p, 4002, message{"v": 1, "type": "error", "code": "UNSUPPORTED_VERSION", "message": "协议版本不兼容"}, "DISCONNECTED")
		return
	}
	if !now.Before(p.expires) {
		h.closeLocked(p, 4001, message{"v": 1, "type": "session_revoked", "reason": "EXPIRED"}, "SESSION_REVOKED")
		return
	}
	switch m.Type {
	case "ping":
		if m.Seq == nil {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		p.lastPing = now
		pong := message{"type": "pong", "seq": *m.Seq, "server_time_ms": now.UnixMilli()}
		if m.RequestID != "" || m.LeaseID != "" {
			if g := h.floor.Renew(p.id, m.RequestID, m.LeaseID, now); g != nil {
				pong["lease_id"] = g.ID
				pong["lease_expires_at_ms"] = g.Expires.UnixMilli()
				h.stateLocked()
			} else {
				h.errorLocked(p, "STALE_LEASE", m.RequestID)
			}
		}
		h.sendLocked(p, pong)
	case "client_state":
		if m.Listening == nil || m.Foreground == nil || m.AudioReady == nil {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		changed := p.listening != *m.Listening || p.foreground != *m.Foreground || p.audioReady != *m.AudioReady
		wasReady := p.ready()
		p.listening = *m.Listening
		p.foreground = *m.Foreground
		p.audioReady = *m.AudioReady
		h.readinessLocked(p, wasReady, now)
		if !p.foreground {
			h.revokeLocked(h.floor.Revoke(p.id), "NOT_FOREGROUND")
		} else if !p.listening || !p.audioReady {
			h.revokeLocked(h.floor.Revoke(p.id), "AUDIO_INTERRUPTED")
		}
		h.ensureListenersLocked(now)
		if changed {
			h.stateLocked()
		}
	case "floor_request", "floor_cancel", "floor_release":
		if _, err := uuid.Parse(m.RequestID); err != nil {
			h.errorLocked(p, "BAD_MESSAGE", m.RequestID)
			return
		}
		if m.Type == "floor_cancel" {
			g := h.floor.Cancel(p.id, m.RequestID)
			h.revokeLocked(g, "CANCELLED")
			h.sendLocked(p, message{"type": "floor_cancelled", "request_id": m.RequestID})
		} else if m.Type == "floor_release" {
			if m.LeaseID == "" {
				h.errorLocked(p, "BAD_MESSAGE", m.RequestID)
				return
			}
			h.revokeLocked(h.floor.Release(p.id, m.RequestID, m.LeaseID), "RELEASED")
		} else {
			code := ""
			if !p.foreground {
				code = "NOT_FOREGROUND"
			} else if !p.listening || !p.ready() {
				code = "NOT_READY"
			}
			var g *Grant
			if code == "" {
				var reason string
				g, reason = h.floor.Acquire(p.id, m.RequestID, now, h.listenersLocked(p.id, now))
				switch reason {
				case "busy":
					code = "BUSY"
				case "no_listeners":
					code = "NO_LISTENERS"
				case "stale_request":
					code = "CANCELLED"
				case "invalid_request":
					code = "NOT_READY"
				}
			}
			if code != "" {
				denied := message{"type": "floor_denied", "request_id": m.RequestID, "code": code}
				if current := h.floor.Current(); current != nil {
					if holder := h.peers[current.Owner]; holder != nil {
						denied["holder_id"] = holder.user.ID
					}
				}
				h.sendLocked(p, denied)
			} else {
				h.version++
				h.grantLocked(p, g)
				h.stateLocked()
			}
		}
		if h.floor.Exhausted(p.id) {
			h.closeLocked(p, 4003, message{"v": 1, "type": "error", "code": "RATE_LIMITED", "message": "请重新连接"}, "DISCONNECTED")
		}
	case "rtc_offer":
		if m.SDP == "" || len(m.SDP) > 64*1024 || p.offered {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		p.offered = true
		p.negotiating = true
		h.wg.Add(1)
		go func() {
			defer h.wg.Done()
			answer, err := p.media.Answer(m.SDP)
			h.mu.Lock()
			defer h.mu.Unlock()
			if p.closed {
				return
			}
			p.negotiating = false
			if err != nil {
				h.errorLocked(p, "RTC_NEGOTIATION_FAILED", "")
				return
			}
			p.remoteSet = true
			for _, c := range p.pending {
				if err = p.media.Candidate(c); err != nil {
					h.errorLocked(p, "RTC_NEGOTIATION_FAILED", "")
					return
				}
			}
			p.pending = nil
			h.sendLocked(p, message{"type": "rtc_answer", "sdp": answer})
			h.sendLocked(p, message{"type": "rtc_ice", "candidate": nil, "sdp_mid": nil, "sdp_mline_index": nil})
		}()
	case "rtc_ice":
		if len(m.Candidate) == 0 || len(m.Candidate) > 8192 {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		var candidate *string
		if json.Unmarshal(m.Candidate, &candidate) != nil {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		if p.iceEnded {
			h.errorLocked(p, "BAD_MESSAGE", "")
			return
		}
		if candidate == nil {
			p.iceEnded = true
			candidate = new(string)
		}
		if p.candidates[*candidate] {
			return
		}
		p.candidates[*candidate] = true
		if len(p.candidates) > 256 {
			h.errorLocked(p, "RATE_LIMITED", "")
			h.closeLocked(p, 4003, nil, "DISCONNECTED")
			return
		}
		c := webrtc.ICECandidateInit{Candidate: *candidate, SDPMid: m.SDPMid, SDPMLineIndex: m.SDPMLineIndex}
		if !p.remoteSet {
			p.pending = append(p.pending, c)
		} else if err := p.media.Candidate(c); err != nil {
			h.errorLocked(p, "RTC_NEGOTIATION_FAILED", "")
		}
	default:
		h.errorLocked(p, "BAD_MESSAGE", m.RequestID)
	}
}
func bearer(r *http.Request) string {
	value := r.Header.Get("Authorization")
	if !strings.HasPrefix(value, "Bearer ") {
		return ""
	}
	return strings.TrimPrefix(value, "Bearer ")
}
