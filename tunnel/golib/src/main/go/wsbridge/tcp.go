// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"errors"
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

	ends := make(chan end, 3)
	received.Store(time.Now().UnixNano())
	go func() {
		rerr, werr := copyCounting(remote, local, &b.txBytes, nil)
		ends <- end{engine: werr == nil, err: errors.Join(rerr, werr)}
	}()
	go func() {
		rerr, werr := copyCounting(local, remote, &b.rxBytes, &received)
		ends <- end{engine: werr != nil, err: errors.Join(rerr, werr)}
	}()
	go func() { ends <- end{err: keepAlive(ctx, conn, b.dialer.ping, &received, &b.pings)} }()
	first := <-ends
	// OpenVPN closing its own socket (refused credentials, a disconnect) says why itself:
	// reporting a loss would hide that. An explicit bridge shutdown cancels the parent context
	// and must not schedule another session either.
	if first.engine || b.ctx.Err() != nil {
		return
	}
	err = first.err
	// A clean EOF from the server also ends OpenVPN's stream.
	if err == nil && b.loss.Load() != nil {
		err = io.EOF
	}
	if err != nil {
		b.failed(fmt.Errorf("WebSocket to %s closed: %v", b.dialer.target, err))
	}
}

// end is how one direction of a TCP relay stopped: engine = OpenVPN's socket, else the WebSocket.
type end struct {
	engine bool
	err    error
}

// copyCounting copies and counts until src ends (rerr, nil for EOF) or dst refuses (werr); seen (if set) gets the time of each read.
func copyCounting(dst io.Writer, src io.Reader, counter *atomic.Uint64, seen *atomic.Int64) (rerr, werr error) {
	buf := make([]byte, 32*1024)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			if _, werr := dst.Write(buf[:n]); werr != nil {
				return nil, werr
			}
			counter.Add(uint64(n))
			if seen != nil {
				seen.Store(time.Now().UnixNano())
			}
		}
		if err == io.EOF {
			return nil, nil
		}
		if err != nil {
			return err, nil
		}
	}
}
