// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"fmt"
	"io"
	"net"
	"sync/atomic"
	"time"

	"github.com/coder/websocket"
)

// runTCP gives each accepted connection (OpenVPN over TCP) its own WebSocket.
func (b *Bridge) runTCP(l net.Listener) {
	for {
		c, err := l.Accept()
		if err != nil {
			if b.ctx.Err() == nil {
				b.failed(fmt.Errorf("WebSocket relay: %w", err))
			}
			return
		}
		src := c.RemoteAddr().(*net.TCPAddr).AddrPort()
		if b.ctx.Err() != nil || !b.guard.allow(true, src, int(b.tcpActive.Load())) {
			c.Close()
			continue
		}
		b.tcpActive.Add(1)
		b.wg.Add(1)
		go func() { defer b.wg.Done(); defer b.tcpActive.Add(-1); b.relayTCP(c) }()
	}
}

func (b *Bridge) relayTCP(local net.Conn) {
	defer local.Close()
	ctx, cancel := context.WithCancel(b.ctx)
	defer cancel()
	go func() { <-ctx.Done(); local.Close() }()

	var received atomic.Int64
	conn, err := b.dialer.dial(withPingHook(ctx, &received, &b.serverPings))
	if err != nil {
		b.failed(err)
		return
	}
	b.connects.Add(1)
	remote := websocket.NetConn(ctx, conn, websocket.MessageBinary)
	defer remote.Close()

	errs := make(chan error, 3)
	received.Store(time.Now().UnixNano())
	go func() { errs <- copyCounting(remote, local, &b.txBytes, nil) }()
	go func() { errs <- copyCounting(local, remote, &b.rxBytes, &received) }()
	go func() { errs <- keepAlive(ctx, conn, b.dialer.ping, &received, &b.pings) }()
	err = <-errs
	// A clean EOF also ends OpenVPN's stream. An explicit bridge shutdown
	// cancels the parent context and must not schedule another session.
	if err == nil && b.loss.Load() != nil {
		err = io.EOF
	}
	if err != nil && b.ctx.Err() == nil {
		b.failed(fmt.Errorf("WebSocket to %s closed: %v", b.dialer.target, err))
	}
}

// copyCounting copies and counts; seen (if set) gets the time of each read.
func copyCounting(dst io.Writer, src io.Reader, counter *atomic.Uint64, seen *atomic.Int64) error {
	buf := make([]byte, 32*1024)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			if _, werr := dst.Write(buf[:n]); werr != nil {
				return werr
			}
			counter.Add(uint64(n))
			if seen != nil {
				seen.Store(time.Now().UnixNano())
			}
		}
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
	}
}
