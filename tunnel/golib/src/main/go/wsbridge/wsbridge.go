// SPDX-License-Identifier: GPL-2.0-or-later

// Package wsbridge carries a VPN engine's traffic over WebSocket, speaking the protocol of
// wstunnel (github.com/erebe/wstunnel, v7+) so that a stock `wstunnel server` is the far end.
//
// The engine talks to a loopback listener (UDP or TCP) and the bridge relays every flow through
// its own WebSocket: one datagram per binary message for UDP, a byte stream for TCP. The app
// rewrites the engine's server address to 127.0.0.1:LocalPort(). Bound with gobind.
package wsbridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"sync"
	"sync/atomic"
	"time"
)

// Protector protects sockets from the VPN and resolves names on the underlying network before each dial ("" = last address).
type Protector interface {
	Protect(fd int32) bool
	Resolve(host string) string
}

// Logger receives log lines with an android.util.Log priority (3 debug, 4 info, 5 warn, 6 error).
type Logger interface {
	Log(priority int32, message string)
}

const (
	logDebug = 3
	logInfo  = 4
	logWarn  = 5
	logError = 6
)

// config is the JSON the app passes to Start.
type config struct {
	// URL of the wstunnel server: ws:// or wss://host[:port][/prefix]. The path is wstunnel's
	// upgrade path prefix (its secret with --restrict-http-upgrade-path-prefix), "v1" if empty.
	URL string `json:"url"`
	// Address to dial (ip:port, resolved by the app on the underlying network); empty = URL host.
	Connect string `json:"connect,omitempty"`
	// TLS server name and Host header; empty = the URL host.
	SNI string `json:"sni,omitempty"`
	// host:port the server connects to.
	Target string `json:"target"`
	// "udp" or "tcp".
	Mode    string            `json:"mode"`
	Headers map[string]string `json:"headers,omitempty"`
	// HTTP basic auth on the upgrade request (wstunnel --http-upgrade-credentials).
	Username string `json:"username,omitempty"`
	Password string `json:"password,omitempty"`
	// Server key pin: "pin-sha256:<base64>" or "sha256:<hex>" (SHA-256 of the public key).
	// When set, only the pin is checked, not the chain.
	Pin string `json:"pin,omitempty"`
	// Trusted CAs (PEM); empty = Go's system roots.
	CAPEM string `json:"caPem,omitempty"`
	// Seconds without data from the server before a WebSocket ping; 0 = 30.
	PingSec int `json:"pingSec,omitempty"`
	// Offer a client certificate from the first connection (the profile names one). Otherwise a
	// connection first goes without and offers one only if the server then refuses.
	ClientCertFirst bool `json:"clientCertFirst,omitempty"`
	// Mask frames with an all-zero key: for a wstunnel server without --websocket-mask-frame,
	// which forwards frames without unmasking them.
	ZeroMask bool `json:"zeroMask,omitempty"`
	// Idle UDP flows are closed after this many seconds; 0 = 180.
	IdleSec int `json:"idleSec,omitempty"`
	// This app's uid: with Owners, only its sockets may use the relay.
	UID int32 `json:"uid,omitempty"`
}

// Bridge is one running relay.
type Bridge struct {
	dialer *dialer
	log    Logger
	ctx    context.Context
	cancel context.CancelFunc
	port   int

	guard     *guard
	udp       *udpRelay
	tcp       net.Listener
	tcpActive atomic.Int32

	wg          sync.WaitGroup
	txBytes     atomic.Uint64
	rxBytes     atomic.Uint64
	connects    atomic.Uint64
	failures    atomic.Uint64
	pings       atomic.Uint64 // keepalive pings we sent
	serverPings atomic.Uint64
	lastError   atomic.Pointer[string]
	loss        atomic.Pointer[LossListener]
}

// LossListener tells the owner to negotiate a fresh VPN session.
type LossListener interface {
	Lost()
}

// RequireStableSession is called before the VPN starts. A failed WebSocket
// invalidates this bridge, even if a replacement stream would open successfully.
func (b *Bridge) RequireStableSession(listener LossListener) bool {
	if r := b.udp; r != nil {
		r.mu.Lock()
		defer r.mu.Unlock()
		if r.closed || len(r.flows) != 0 {
			return false
		}
	}
	if listener == nil || b.ctx.Err() != nil || b.tcpActive.Load() != 0 ||
		b.connects.Load() != 0 || b.failures.Load() != 0 || !b.loss.CompareAndSwap(nil, &listener) {
		return false
	}
	return b.ctx.Err() == nil && b.failures.Load() == 0
}

// Start checks that the server accepts a WebSocket for the target, then relays on a random 127.0.0.1 port (nil certs/owners: none/anyone).
func Start(configJSON string, protector Protector, owners Owners, certs ClientCerts, logger Logger) (*Bridge, error) {
	var cfg config
	if err := json.Unmarshal([]byte(configJSON), &cfg); err != nil {
		return nil, fmt.Errorf("WebSocket settings: %w", err)
	}
	if logger == nil {
		logger = nopLogger{}
	}
	d, err := newDialer(&cfg, protector, certs, logger)
	if err != nil {
		return nil, err
	}
	ctx, cancel := context.WithCancel(context.Background())
	b := &Bridge{dialer: d, log: logger, ctx: ctx, cancel: cancel, guard: &guard{owners: owners, uid: cfg.UID, log: logger}}

	check, checkCancel := context.WithTimeout(ctx, 15*time.Second)
	conn, err := d.dial(check)
	checkCancel()
	if err != nil {
		cancel()
		return nil, err
	}
	conn.CloseNow()

	switch d.mode {
	case modeUDP:
		pc, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			cancel()
			return nil, err
		}
		b.port = pc.LocalAddr().(*net.UDPAddr).Port
		b.guard.port = int32(b.port)
		b.udp = newUDPRelay(b, pc, time.Duration(cfg.idleSec())*time.Second)
		b.wg.Add(1)
		go func() { defer b.wg.Done(); b.udp.run() }()
	case modeTCP:
		l, err := net.ListenTCP("tcp", &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1)})
		if err != nil {
			cancel()
			return nil, err
		}
		b.tcp = l
		b.port = l.Addr().(*net.TCPAddr).Port
		b.guard.port = int32(b.port)
		b.wg.Add(1)
		go func() { defer b.wg.Done(); b.runTCP(l) }()
	}
	logger.Log(logInfo, fmt.Sprintf("%s relay on 127.0.0.1:%d to %s via %s", d.mode, b.port, d.target, d.redactedURL()))
	return b, nil
}

// LocalPort is the loopback port the engine must use as its server port.
func (b *Bridge) LocalPort() int32 { return int32(b.port) }

// Close stops the listener and every flow and waits for them.
func (b *Bridge) Close() {
	b.cancel()
	if b.udp != nil {
		b.udp.close()
	}
	if b.tcp != nil {
		b.tcp.Close()
	}
	b.wg.Wait()
	b.log.Log(logDebug, fmt.Sprintf("keepalive: %d pings sent, %d received from the server", b.pings.Load(), b.serverPings.Load()))
}

// LastError is the most recent WebSocket failure, or "".
func (b *Bridge) LastError() string {
	if p := b.lastError.Load(); p != nil {
		return *p
	}
	return ""
}

// Stats returns JSON counters: tx and rx (payload bytes), connects, failures, refused (local connections).
func (b *Bridge) Stats() string {
	out, _ := json.Marshal(map[string]uint64{
		"tx": b.txBytes.Load(), "rx": b.rxBytes.Load(),
		"connects": b.connects.Load(), "failures": b.failures.Load(), "refused": b.guard.refusedCount(),
	})
	return string(out)
}

func (b *Bridge) failed(err error) {
	if err == nil || errors.Is(err, context.Canceled) || b.ctx.Err() != nil {
		return
	}
	b.failures.Add(1)
	msg := err.Error()
	b.lastError.Store(&msg)
	if listener := b.loss.Swap(nil); listener != nil {
		// Quiesce the old mapping before notifying Android. Close and join
		// the workers on the owner's thread, never from the failing worker.
		b.cancel()
		if b.tcp != nil {
			b.tcp.Close()
		}
		(*listener).Lost()
	}
	b.log.Log(logWarn, msg)
}

func (c *config) pingInterval() time.Duration {
	if c.PingSec <= 0 {
		return 30 * time.Second
	}
	return time.Duration(c.PingSec) * time.Second
}

func (c *config) idleSec() int {
	if c.IdleSec <= 0 {
		return 180
	}
	return c.IdleSec
}

type nopLogger struct{}

func (nopLogger) Log(int32, string) {}
