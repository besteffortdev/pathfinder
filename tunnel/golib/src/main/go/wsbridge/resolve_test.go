package wsbridge

import (
	"encoding/json"
	"net"
	"strings"
	"sync/atomic"
	"testing"
	"time"
)

// resolver protects nothing and answers every name with one address, counting the lookups.
type resolver struct {
	ip      string
	failFor int32 // answers "" to the first lookups
	lookups atomic.Int32
}

func (r *resolver) Protect(int32) bool { return true }
func (r *resolver) Resolve(string) string {
	if r.lookups.Add(1) <= r.failFor {
		return ""
	}
	return r.ip
}

// The app resolved the server on the network of the moment (here an unreachable TEST-NET address,
// like a LAN address after a move to mobile data): each dial looks the name up again instead.
func TestEachDialResolvesTheServerAgain(t *testing.T) {
	_, srv := startFake(t, false)
	_, port, _ := net.SplitHostPort(strings.TrimPrefix(srv.URL, "http://"))
	r := &resolver{ip: "127.0.0.1"}
	raw, _ := json.Marshal(map[string]any{
		"url": "ws://relay.test:" + port + "/secret", "connect": "192.0.2.1:" + port,
		"target": "10.0.0.1:51820", "mode": "udp",
	})
	b, err := Start(string(raw), r, nil, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(b.Close)
	if got := udpRoundTrip(t, b.LocalPort(), "hello"); got != "echo:hello" {
		t.Fatalf("got %q", got)
	}
	if n := r.lookups.Load(); n < 2 {
		t.Fatalf("%d lookups for 2 dials (the check at start, then the flow)", n)
	}
}

// Right after a move to mobile data its DNS may not answer yet: the dial asks again instead of
// using the last address (here unreachable) and waiting out the connect timeout.
func TestDialAsksAgainWhileTheLookupFails(t *testing.T) {
	_, srv := startFake(t, false)
	_, port, _ := net.SplitHostPort(strings.TrimPrefix(srv.URL, "http://"))
	r := &resolver{ip: "127.0.0.1", failFor: 3}
	raw, _ := json.Marshal(map[string]any{
		"url": "ws://relay.test:" + port + "/secret", "connect": "192.0.2.1:" + port,
		"target": "10.0.0.1:51820", "mode": "udp",
	})
	start := time.Now()
	b, err := Start(string(raw), r, nil, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(b.Close)
	if took := time.Since(start); took > 3*time.Second {
		t.Fatalf("start took %s: it dialed the stale address", took)
	}
	if n := r.lookups.Load(); n != 4 {
		t.Fatalf("%d lookups, want 3 failures then 1 answer", n)
	}
}
