//go:build containercheck

package talkie

import (
	"encoding/json"
	"net/http/httptest"
	"os"
	"testing"
	"time"

	"github.com/pion/webrtc/v4"
)

// Run only via tools/check_container.py. The probe shares the target's
// loopback namespace but has its own CPU/memory cgroup and no database mount.
func TestContainerFamily(t *testing.T) {
	var accounts map[string]struct{ ID, Password string }
	if err := json.NewDecoder(os.Stdin).Decode(&accounts); err != nil || len(accounts) != 5 {
		t.Fatal("expected five disposable accounts on stdin")
	}
	f := &fixture{
		t: t, http: &httptest.Server{URL: "http://127.0.0.1:8080"},
		users: make(map[string]User), passwords: make(map[string]string),
	}
	var family []*rtcClient
	for _, name := range []string{"alice", "bob", "carol", "dora", "evan"} {
		f.users[name] = User{ID: accounts[name].ID}
		f.passwords[name] = accounts[name].Password
		family = append(family, newRTCClient(t, f, name, webrtc.NetworkTypeUDP4))
	}
	time.Sleep(7 * time.Second)
	const frames = 250
	total := 0
	for _, speaker := range family {
		before := make([]uint64, len(family))
		for i, listener := range family {
			before[i] = listener.readCount.Load()
		}
		req, lease := speaker.claim()
		speaker.renew(req, lease)
		speaker.audio(frames)
		speaker.release(req, lease)
		time.Sleep(250 * time.Millisecond)
		for i, listener := range family {
			got := int(listener.readCount.Load() - before[i])
			if listener == speaker {
				if got != 0 {
					t.Errorf("speaker received %d frames", got)
				}
				continue
			}
			total += got
			if got < frames*95/100 || got > frames {
				t.Errorf("%s to %s: received %d/%d", speaker.name, listener.name, got, frames)
			}
		}
	}
	t.Logf("source packets=%d, listener packets=%d/%d", frames*len(family), total, frames*len(family)*(len(family)-1))
}
