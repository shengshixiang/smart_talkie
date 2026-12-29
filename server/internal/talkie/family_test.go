package talkie

import (
	"testing"

	"github.com/pion/webrtc/v4"
)

// Use the full five-member family, rotating through every speaker. Each listener
// must get the current speaker's frames with a continuous receiver-side timeline.
func TestFiveMemberFamily(t *testing.T) {
	f := newFixture(t, false)
	for _, name := range []string{"dora", "evan"} {
		f.passwords[name] = randomID()
		user, err := f.app.Store.CreateUser(name, name, f.passwords[name])
		if err != nil {
			t.Fatal(err)
		}
		f.users[name] = user
	}
	var family []*rtcClient
	for _, name := range []string{"alice", "bob", "carol", "dora", "evan"} {
		family = append(family, newRTCClient(t, f, name, webrtc.NetworkTypeUDP4))
	}
	const frames = 50
	seen := map[*rtcClient]int{}
	lastSeq := map[*rtcClient]uint16{}
	lastTime := map[*rtcClient]uint32{}
	for _, speaker := range family {
		req, lease := speaker.claim()
		speaker.renew(req, lease)
		speaker.audio(frames)
		for _, listener := range family {
			if listener == speaker {
				continue
			}
			for _, packet := range listener.receive(frames) {
				if seen[listener] > 0 && (packet.SequenceNumber != lastSeq[listener]+1 ||
					packet.Timestamp-lastTime[listener] != 960) {
					t.Fatalf("receiver timeline discontinuity at %s, speaker %s", listener.name, speaker.name)
				}
				lastSeq[listener], lastTime[listener] = packet.SequenceNumber, packet.Timestamp
				seen[listener]++
			}
		}
		speaker.release(req, lease)
	}
	for _, listener := range family {
		listener.quiet()
		if seen[listener] != frames*(len(family)-1) {
			t.Errorf("%s received %d frames", listener.name, seen[listener])
		}
	}
}
