package talkie

import (
	"net"
	"sync/atomic"
	"testing"
	"time"

	"github.com/pion/rtp"
	"github.com/pion/webrtc/v4"
)

type stalledRTPWriter struct {
	entered  chan struct{}
	attempts atomic.Uint64
}

func (w *stalledRTPWriter) WriteRTP(packet *rtp.Packet) error {
	w.attempts.Add(1)
	select {
	case w.entered <- struct{}{}:
	default:
	}
	sender, receiver := net.Pipe()
	defer sender.Close()
	defer receiver.Close()
	data, err := packet.Marshal()
	if err != nil {
		return err
	}
	_, err = (mediaConn{sender}).Write(data)
	return err
}
func TestTCPStalledWriteHasDeadline(t *testing.T) {
	a, b := net.Pipe()
	defer a.Close()
	defer b.Close()
	started := time.Now()
	_, err := (mediaConn{a}).Write(make([]byte, 100))
	elapsed := time.Since(started)
	if err == nil {
		t.Fatal("stalled TCP-style write had no deadline")
	}
	if elapsed > 150*time.Millisecond {
		t.Fatalf("stalled write took %s", elapsed)
	}
	t.Logf("unread net.Conn timed out and closed after %s (configured 25ms)", elapsed)
}
func TestSlowListenerDoesNotBlockFastListenerOrRelease(t *testing.T) {
	f := newFixture(t, false)
	a := newRTCClient(t, f, "alice", webrtc.NetworkTypeUDP4)
	b := newRTCClient(t, f, "bob", webrtc.NetworkTypeUDP4)
	c := newRTCClient(t, f, "carol", webrtc.NetworkTypeUDP4)
	stalled := &stalledRTPWriter{entered: make(chan struct{}, 16)}
	f.app.Hub.mu.Lock()
	f.app.Hub.peers[c.id].media.writer = stalled
	f.app.Hub.mu.Unlock()
	req, lease := a.claim()
	a.renew(req, lease)
	a.audio(10)
	b.receive(10)
	snapshot := f.app.Hub.MediaStats()
	var bstats, cstats ConnectionMediaStats
	for _, s := range snapshot.Connections {
		if s.ConnectionID == b.id {
			bstats = s
		}
		if s.ConnectionID == c.id {
			cstats = s
		}
	}
	if bstats.WriteSuccess != 10 || bstats.BusyDrops != 0 || cstats.WriteErrors == 0 || cstats.BusyDrops == 0 {
		t.Fatalf("slow isolation mismatch: fast=%d fast-busy=%d slow-errors=%d slow-busy=%d", bstats.WriteSuccess, bstats.BusyDrops, cstats.WriteErrors, cstats.BusyDrops)
	}
	// Wait for a known live slow write and release while it is still in progress.
	for len(stalled.entered) > 0 {
		<-stalled.entered
	}
	a.seq++
	a.ts += 960
	if err := a.track.WriteRTP(&rtp.Packet{Header: rtp.Header{Version: 2, PayloadType: 109, SequenceNumber: a.seq, Timestamp: a.ts}, Payload: []byte{0xf8, 0xff, 0xfe}}); err != nil {
		t.Fatal(err)
	}
	select {
	case <-stalled.entered:
	case <-time.After(time.Second):
		t.Fatal("slow writer did not start")
	}
	start := time.Now()
	a.release(req, lease)
	elapsed := time.Since(start)
	if elapsed > 150*time.Millisecond {
		t.Fatalf("release blocked by slow listener for %s", elapsed)
	}
	before := f.app.Hub.MediaStats().Forwarded
	a.audio(3)
	after := f.app.Hub.MediaStats().Forwarded
	if before != after {
		t.Fatal("retired lease wrote another packet")
	}
	t.Logf("fast listener received 10/10 despite 25ms stalled writes; slow busy drops=%d/errors=%d; release during write=%s; no post-release writes", cstats.BusyDrops, cstats.WriteErrors, elapsed)
}

func TestOldDispatchCannotCrossNewLease(t *testing.T) {
	f := NewFloor()
	now := time.Now()
	old, _ := f.Acquire("speaker", "old", now, true)
	f.Release("speaker", "old", old.ID)
	fresh, _ := f.Acquire("speaker", "fresh", now, true)
	if unlock := f.LockAllowed("speaker", old.ID, now); unlock != nil {
		unlock()
		t.Fatal("old frame crossed into new lease")
	}
	unlock := f.LockAllowed("speaker", fresh.ID, now)
	if unlock == nil {
		t.Fatal("new lease not admitted")
	}
	unlock()
}
