// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"fmt"
	"net"
	"net/netip"
	"sync"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

// udpRelay maps each local source address (one per engine socket) to its own WebSocket.
type udpRelay struct {
	b    *Bridge
	pc   *net.UDPConn
	idle time.Duration

	mu      sync.Mutex
	flows   map[netip.AddrPort]*udpFlow
	backoff time.Duration
	retryAt time.Time
	closed  bool
}

type udpFlow struct {
	relay    *udpRelay
	src      netip.AddrPort
	out      chan []byte
	ctx      context.Context
	cancel   context.CancelFunc
	last     atomic.Int64 // unix nanos of the last packet either way
	received atomic.Int64 // unix nanos of the last message, ping or pong from the server
}

func newUDPRelay(b *Bridge, pc *net.UDPConn, idle time.Duration) *udpRelay {
	return &udpRelay{b: b, pc: pc, idle: idle, flows: map[netip.AddrPort]*udpFlow{}}
}

func (r *udpRelay) run() {
	go r.reapIdle()
	buf := make([]byte, maxMessage)
	for {
		n, src, err := r.pc.ReadFromUDPAddrPort(buf)
		if err != nil {
			if r.b.ctx.Err() == nil {
				r.b.failed(fmt.Errorf("WebSocket relay: %w", err))
			}
			return
		}
		flow := r.flow(src)
		if flow == nil {
			continue // backing off after a failed WebSocket
		}
		packet := make([]byte, n)
		copy(packet, buf[:n])
		select {
		case flow.out <- packet:
		default: // the WebSocket is slower than the engine: drop, as a network would
		}
	}
}

func (r *udpRelay) flow(src netip.AddrPort) *udpFlow {
	r.mu.Lock()
	defer r.mu.Unlock()
	if f := r.flows[src]; f != nil {
		return f
	}
	if r.closed || r.b.ctx.Err() != nil || time.Now().Before(r.retryAt) {
		return nil
	}
	if !r.b.guard.allow(false, src, len(r.flows)) {
		return nil
	}
	ctx, cancel := context.WithCancel(r.b.ctx)
	f := &udpFlow{relay: r, src: src, out: make(chan []byte, 512), ctx: ctx, cancel: cancel}
	f.last.Store(time.Now().UnixNano())
	r.flows[src] = f
	r.b.wg.Add(1)
	go func() { defer r.b.wg.Done(); f.run() }()
	return f
}

func (r *udpRelay) remove(f *udpFlow, failed bool) {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.flows[f.src] == f {
		delete(r.flows, f.src)
	}
	if failed {
		if r.b.loss.Load() != nil {
			r.closed = true
		}
		r.backoff = min(max(r.backoff*2, 500*time.Millisecond), 30*time.Second)
		r.retryAt = time.Now().Add(r.backoff)
	} else {
		r.backoff = 0
	}
}

func (r *udpRelay) reapIdle() {
	tick := time.NewTicker(r.idle / 4)
	defer tick.Stop()
	for {
		select {
		case <-r.b.ctx.Done():
			return
		case <-tick.C:
		}
		limit := time.Now().Add(-r.idle).UnixNano()
		r.mu.Lock()
		if r.b.loss.Load() != nil {
			// Do not evict an idle VPN's mapping. WebSocket pings still detect failure.
			r.mu.Unlock()
			return
		}
		for _, f := range r.flows {
			if f.last.Load() < limit {
				f.cancel()
			}
		}
		r.mu.Unlock()
	}
}

func (r *udpRelay) close() {
	r.mu.Lock()
	r.closed = true
	for _, f := range r.flows {
		f.cancel()
	}
	r.mu.Unlock()
	r.pc.Close()
}

func (f *udpFlow) run() {
	b := f.relay.b
	conn, err := b.dialer.dial(withPingHook(f.ctx, &f.received, &b.serverPings))
	if err != nil {
		f.cancel()
		f.relay.remove(f, true)
		b.failed(err)
		return
	}
	b.connects.Add(1)
	f.relay.mu.Lock()
	f.relay.backoff = 0
	f.relay.mu.Unlock()
	f.received.Store(time.Now().UnixNano())
	b.log.Log(logDebug, fmt.Sprintf("WebSocket open for %s", f.src))

	errs := make(chan error, 3)
	go func() { errs <- f.toLocal(conn) }()
	go func() { errs <- f.toServer(conn) }()
	go func() { errs <- keepAlive(f.ctx, conn, b.dialer.ping, &f.received, &b.pings) }()
	err = <-errs
	// Only the idle reaper cancels a live flow. An EOF on a quiet
	// socket is still a failure when the mapping must stay stable.
	idle := f.ctx.Err() != nil && isIdle(f)
	f.cancel()
	conn.CloseNow()
	// Closed by Close or for being idle: not a failure. The next packet opens a new WebSocket.
	lost := b.ctx.Err() == nil && !idle
	f.relay.remove(f, lost)
	if lost {
		b.failed(fmt.Errorf("WebSocket for %s closed: %v", f.src, err))
	}
}

func isIdle(f *udpFlow) bool {
	return time.Since(time.Unix(0, f.last.Load())) >= f.relay.idle
}

func (f *udpFlow) toServer(conn *websocket.Conn) error {
	for {
		select {
		case <-f.ctx.Done():
			return f.ctx.Err()
		case p := <-f.out:
			if err := conn.Write(f.ctx, websocket.MessageBinary, p); err != nil {
				return err
			}
			f.last.Store(time.Now().UnixNano())
			f.relay.b.txBytes.Add(uint64(len(p)))
		}
	}
}

func (f *udpFlow) toLocal(conn *websocket.Conn) error {
	for {
		typ, p, err := conn.Read(f.ctx)
		if err != nil {
			return err
		}
		if typ != websocket.MessageBinary {
			continue
		}
		f.last.Store(time.Now().UnixNano())
		f.received.Store(time.Now().UnixNano())
		f.relay.b.rxBytes.Add(uint64(len(p)))
		if _, err := f.relay.pc.WriteToUDPAddrPort(p, f.src); err != nil {
			return err
		}
	}
}

// keepAlive pings after [every] plus a fifth with nothing from the server (NATs, CDNs), so a busy or server-pinged tunnel sends none.
func keepAlive(ctx context.Context, conn *websocket.Conn, every time.Duration, received *atomic.Int64, sent *atomic.Uint64) error {
	// The slack: a server that pings at the same interval would otherwise lose the race by a
	// few milliseconds every time, and both sides would ping.
	limit := every + every/5
	timer := time.NewTimer(limit)
	defer timer.Stop()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case <-timer.C:
		}
		if quiet := time.Since(time.Unix(0, received.Load())); quiet < limit {
			timer.Reset(limit - quiet)
			continue
		}
		pingCtx, cancel := context.WithTimeout(ctx, 15*time.Second)
		err := conn.Ping(pingCtx)
		cancel()
		if err != nil {
			return fmt.Errorf("ping: %w", err)
		}
		received.Store(time.Now().UnixNano()) // the pong
		if sent != nil {
			sent.Add(1)
		}
		timer.Reset(limit)
	}
}
