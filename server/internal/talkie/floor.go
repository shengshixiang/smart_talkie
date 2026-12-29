package talkie

import (
	"sync"
	"time"
)

const MaxTalk = 60 * time.Second
const HeartbeatTimeout = 2500 * time.Millisecond

type Grant struct {
	Owner     string
	RequestID string
	ID        string
	Expires   time.Time
	GrantedAt time.Time
	Deadline  time.Time
}

// Floor serializes all claims, cancellation tombstones and release decisions.
// A request is used once for the lifetime of a connection, including denied ones.
type Floor struct {
	mu        sync.RWMutex
	grant     *Grant
	seen      map[string]map[string]bool
	exhausted map[string]bool
}

func NewFloor() *Floor {
	return &Floor{seen: make(map[string]map[string]bool), exhausted: make(map[string]bool)}
}
func (f *Floor) remember(owner, req string) bool {
	m := f.seen[owner]
	if m == nil {
		m = make(map[string]bool)
		f.seen[owner] = m
	}
	if m[req] {
		return false
	}
	if len(m) >= 4096 {
		f.exhausted[owner] = true
		return false
	}
	m[req] = true
	return true
}
func (f *Floor) Acquire(owner, req string, now time.Time, listeners bool) (*Grant, string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if req == "" || len(req) > 128 {
		return nil, "invalid_request"
	}
	if f.grant != nil && f.grant.Owner == owner && f.grant.RequestID == req {
		g := *f.grant
		return &g, ""
	}
	if !f.remember(owner, req) {
		return nil, "stale_request"
	}
	if !listeners {
		return nil, "no_listeners"
	}
	if f.grant != nil {
		return nil, "busy"
	}
	g := &Grant{Owner: owner, RequestID: req, ID: randomID(), Expires: now.Add(HeartbeatTimeout), GrantedAt: now, Deadline: now.Add(MaxTalk)}
	f.grant = g
	copy := *g
	return &copy, ""
}
func (f *Floor) Cancel(owner, req string) *Grant {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.remember(owner, req)
	if f.grant != nil && f.grant.Owner == owner && f.grant.RequestID == req {
		g := f.grant
		f.grant = nil
		return g
	}
	return nil
}
func (f *Floor) Release(owner, req, id string) *Grant {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.grant != nil && f.grant.Owner == owner && f.grant.RequestID == req && f.grant.ID == id {
		g := f.grant
		f.grant = nil
		return g
	}
	return nil
}
func (f *Floor) Revoke(owner string) *Grant {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.grant != nil && (owner == "" || f.grant.Owner == owner) {
		g := f.grant
		f.grant = nil
		return g
	}
	return nil
}
func (f *Floor) Forget(owner string) {
	f.mu.Lock()
	defer f.mu.Unlock()
	delete(f.seen, owner)
	delete(f.exhausted, owner)
}
func (f *Floor) Current() *Grant {
	f.mu.RLock()
	defer f.mu.RUnlock()
	if f.grant == nil {
		return nil
	}
	g := *f.grant
	return &g
}
func (f *Floor) Allowed(owner string, now time.Time) bool {
	f.mu.RLock()
	defer f.mu.RUnlock()
	return f.grant != nil && f.grant.Owner == owner && now.Before(f.grant.Expires) && now.Before(f.grant.Deadline)
}
func (f *Floor) Renew(owner, req, id string, now time.Time) *Grant {
	f.mu.Lock()
	defer f.mu.Unlock()
	g := f.grant
	if g == nil || g.Owner != owner || g.RequestID != req || g.ID != id || !now.Before(g.Expires) || !now.Before(g.Deadline) {
		return nil
	}
	g.Expires = now.Add(HeartbeatTimeout)
	if g.Expires.After(g.Deadline) {
		g.Expires = g.Deadline
	}
	copy := *g
	return &copy
}
func (f *Floor) Exhausted(owner string) bool {
	f.mu.RLock()
	defer f.mu.RUnlock()
	return f.exhausted[owner]
}

// LockAllowed is the final write gate. Revocation waits for already admitted
// bounded writes; old packets cannot cross into a new lease by the same owner.
// Call while Hub.mu is held, release Hub.mu before I/O, and never reacquire it
// until the returned unlock has been called.
func (f *Floor) LockAllowed(owner, lease string, now time.Time) func() {
	f.mu.RLock()
	g := f.grant
	if g == nil || g.Owner != owner || g.ID != lease || !now.Before(g.Expires) || !now.Before(g.Deadline) {
		f.mu.RUnlock()
		return nil
	}
	return f.mu.RUnlock
}
