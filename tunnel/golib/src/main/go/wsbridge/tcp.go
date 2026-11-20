// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"fmt"
	"io"
	"net"
	"sync/atomic"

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
		if !b.guard.allow(true, src, int(b.tcpActive.Load())) {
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

	conn, err := b.dialer.dial(ctx)
	if err != nil {
		b.failed(err)
		return
	}
	b.connects.Add(1)
	remote := websocket.NetConn(ctx, conn, websocket.MessageBinary)
	defer remote.Close()

	errs := make(chan error, 3)
	go func() { errs <- copyCounting(remote, local, &b.txBytes) }()
	go func() { errs <- copyCounting(local, remote, &b.rxBytes) }()
	go func() { errs <- keepAlive(ctx, conn, b.dialer.ping) }()
	err = <-errs
	if err != nil && b.ctx.Err() == nil {
		b.failed(fmt.Errorf("WebSocket to %s closed: %v", b.dialer.target, err))
	}
}

func copyCounting(dst io.Writer, src io.Reader, counter *atomic.Uint64) error {
	buf := make([]byte, 32*1024)
	for {
		n, err := src.Read(buf)
		if n > 0 {
			if _, werr := dst.Write(buf[:n]); werr != nil {
				return werr
			}
			counter.Add(uint64(n))
		}
		if err == io.EOF {
			return nil
		}
		if err != nil {
			return err
		}
	}
}
