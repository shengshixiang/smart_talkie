package talkie

import (
	"fmt"
	"github.com/pion/rtp"
	"sync"
	"sync/atomic"
	"testing"
	"time"
)

func TestFloorAtomicContention(t *testing.T) {
	for round := 0; round < 20; round++ {
		f := NewFloor()
		start := make(chan struct{})
		var wg sync.WaitGroup
		var granted atomic.Int32
		for i := 0; i < 64; i++ {
			wg.Add(1)
			go func(i int) {
				defer wg.Done()
				<-start
				if g, _ := f.Acquire(fmt.Sprint(i), fmt.Sprint(i), time.Now(), true); g != nil {
					granted.Add(1)
				}
			}(i)
		}
		close(start)
		wg.Wait()
		if got := granted.Load(); got != 1 {
			t.Fatalf("round %d: granted %d", round, got)
		}
	}
}
func TestFloorCancellationAndLeaseIdentity(t *testing.T) {
	f := NewFloor()
	now := time.Now()
	f.Cancel("a", "cancel-before-request")
	if g, reason := f.Acquire("a", "cancel-before-request", now, true); g != nil || reason != "stale_request" {
		t.Fatal("cancel tombstone did not win")
	}
	g, _ := f.Acquire("a", "a1", now, true)
	duplicate, _ := f.Acquire("a", "a1", now.Add(time.Second), true)
	if duplicate == nil || duplicate.ID != g.ID || !duplicate.Expires.Equal(g.Expires) || !duplicate.Deadline.Equal(g.Deadline) {
		t.Fatal("duplicate request changed grant")
	}
	if f.Release("b", "a1", g.ID) != nil || f.Release("a", "a1", "old-lease") != nil || f.Cancel("a", "other") != nil {
		t.Fatal("foreign or old control changed floor")
	}
	if f.Cancel("a", "a1") == nil || f.Allowed("a", now) {
		t.Fatal("cancel-after-grant failed")
	}
	g2, _ := f.Acquire("a", "a2", now, true)
	if g2 == nil || g2.ID == g.ID {
		t.Fatal("new gesture did not get fresh lease")
	}
	if f.Release("a", "a1", g.ID) != nil || !f.Allowed("a", now) {
		t.Fatal("late release damaged newer lease")
	}
	f.Release("a", "a2", g2.ID)
	if g, _ := f.Acquire("a", "a2", now, true); g != nil {
		t.Fatal("released request acquired again")
	}
}
func TestLeaseExpiryRenewAndHardDeadline(t *testing.T) {
	f := NewFloor()
	now := time.Now()
	g, _ := f.Acquire("a", "a1", now, true)
	if f.Renew("a", "a1", "stale", now.Add(time.Second)) != nil {
		t.Fatal("wrong lease renewed")
	}
	if !f.Allowed("a", now.Add(2499*time.Millisecond)) || f.Allowed("a", now.Add(2500*time.Millisecond)) {
		t.Fatal("lease boundary incorrect")
	}
	if f.Renew("a", "a1", g.ID, now.Add(2500*time.Millisecond)) != nil {
		t.Fatal("expired lease resurrected")
	}
	f.Revoke("")
	g, _ = f.Acquire("a", "a2", now, true)
	for second := 1; second < 60; second++ {
		g = f.Renew("a", "a2", g.ID, now.Add(time.Duration(second)*time.Second))
		if g == nil {
			t.Fatalf("renew failed at %ds", second)
		}
	}
	if !g.Expires.Equal(now.Add(MaxTalk)) || !g.Deadline.Equal(now.Add(MaxTalk)) || f.Allowed("a", now.Add(MaxTalk)) {
		t.Fatal("60 second cap changed")
	}
	if f.Renew("a", "a2", g.ID, now.Add(MaxTalk)) != nil {
		t.Fatal("hard deadline renewed")
	}
}
func TestFloorCancelRace(t *testing.T) {
	for i := 0; i < 1000; i++ {
		f := NewFloor()
		var wg sync.WaitGroup
		wg.Add(2)
		go func() { defer wg.Done(); f.Acquire("a", "r", time.Now(), true) }()
		go func() { defer wg.Done(); f.Cancel("a", "r") }()
		wg.Wait()
		if f.Current() != nil {
			t.Fatal("cancel race left grant active")
		}
	}
}

func BenchmarkFloorAuthorize(b *testing.B) {
	f := NewFloor()
	f.Acquire("speaker", "request", time.Now(), true)
	b.ReportAllocs()
	for b.Loop() {
		if !f.Allowed("speaker", time.Now()) {
			b.Fatal("unexpected expiry")
		}
	}
}

func TestCancellationTombstoneLimit(t *testing.T) {
	f := NewFloor()
	for i := 0; i < 4096; i++ {
		f.Cancel("owner", fmt.Sprint(i))
	}
	if f.Exhausted("owner") {
		t.Fatal("4096th gesture should still be allowed")
	}
	f.Cancel("owner", "0")
	if f.Exhausted("owner") {
		t.Fatal("duplicate exceeded tombstone budget")
	}
	f.Cancel("owner", "overflow")
	if !f.Exhausted("owner") || len(f.seen["owner"]) != 4096 {
		t.Fatal("overflow was not bounded")
	}
	f.Forget("owner")
	if f.Exhausted("owner") || len(f.seen) != 0 {
		t.Fatal("disconnect did not forget tombstones")
	}
}

func BenchmarkCachedPacketGateWithFourListeners(b *testing.B) {
	now := time.Now()
	h := &Hub{floor: NewFloor(), peers: make(map[string]*peer)}
	for i := 0; i < 5; i++ {
		id := fmt.Sprint(i)
		h.peers[id] = &peer{id: id, lastPing: now, expires: now.Add(time.Hour), foreground: true, listening: true, audioReady: true, connected: true, stats: &ConnectionMediaStats{SenderRejected: make(map[string]uint64), ReceiverSkipped: make(map[string]uint64)}}
	}
	h.floor.Acquire("0", "request", now, true)
	packet := &rtp.Packet{Header: rtp.Header{Version: 2}, Payload: []byte{0xf8, 0xff, 0xfe}}
	// Real memory gate/fanout decision, four busy immediate sinks, no Store or I/O.
	b.ReportAllocs()
	for b.Loop() {
		h.forward(h.peers["0"], packet)
	}
}
