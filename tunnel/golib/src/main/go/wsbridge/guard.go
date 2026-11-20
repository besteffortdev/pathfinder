// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"fmt"
	"net/netip"
	"sync"
	"time"
)

// Owners tells which app owns a loopback socket talking to the relay
// (ConnectivityManager.getConnectionOwnerUid on Android).
type Owners interface {
	// OwnerUid is the uid of the tcp or udp socket at 127.0.0.1:port sending to
	// 127.0.0.1:relayPort, or -1 when unknown (Android answers only once the VPN is up).
	OwnerUid(tcp bool, port int32, relayPort int32) int32
}

const (
	// Engines use one or two sockets; more is someone else.
	maxPeers = 16
	// A refused UDP source is not asked about again for this long.
	refuseFor  = 10 * time.Second
	maxRefused = 256
)

// guard keeps other apps out: the listener is on 127.0.0.1, where any app can reach it, and its
// sockets are protected, so without this a second app could reach the VPN server outside the
// tunnel, even in lockdown.
type guard struct {
	owners Owners
	uid    int32
	port   int32
	log    Logger

	mu      sync.Mutex
	refused map[netip.AddrPort]time.Time
	count   uint64
}

// allow decides about a new local peer; active is how many are already relayed.
// A peer owned by this app is let in. One owned by another app is refused. When Android can't
// tell (no VPN network yet: the relay starts before the engine's tun), only a first peer is let
// in: the engine is the one that sends right after the relay starts.
func (g *guard) allow(tcp bool, src netip.AddrPort, active int) bool {
	if g.owners == nil {
		return true
	}
	g.mu.Lock()
	defer g.mu.Unlock()
	if until, ok := g.refused[src]; ok && time.Now().Before(until) {
		return false
	}
	if active >= maxPeers {
		return g.refuse(src, "too many local connections")
	}
	uid := g.owners.OwnerUid(tcp, int32(src.Port()), g.port)
	switch {
	case uid == g.uid:
		return true
	case uid >= 0:
		return g.refuse(src, fmt.Sprintf("owned by uid %d", uid))
	case active == 0:
		return true
	default:
		return g.refuse(src, "owner unknown and the engine is already connected")
	}
}

func (g *guard) refuse(src netip.AddrPort, why string) bool {
	if g.refused == nil || len(g.refused) >= maxRefused {
		g.refused = map[netip.AddrPort]time.Time{}
	}
	g.refused[src] = time.Now().Add(refuseFor)
	g.count++
	// The first few, then every 100th: a flood must not flood the log too.
	if g.count <= 5 || g.count%100 == 0 {
		g.log.Log(logWarn, fmt.Sprintf("Refused a local connection from port %d (%s); %d so far", src.Port(), why, g.count))
	}
	return false
}

func (g *guard) refusedCount() uint64 {
	g.mu.Lock()
	defer g.mu.Unlock()
	return g.count
}
