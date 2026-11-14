// SPDX-License-Identifier: GPL-2.0-or-later

package main

import (
	"os"
	"sync"

	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/tun"
)

// socketTun is a tun.Device on a SOCK_DGRAM socket: one datagram per IP packet. The packet
// filter (tunnel/packet) holds the other end and the real tun.
type socketTun struct {
	file      *os.File
	mtu       int
	events    chan tun.Event
	closeOnce sync.Once
}

func newSocketTun(fd int, mtu int) (*socketTun, error) {
	// Non-blocking, so reads go through the Go poller and Close wakes them up.
	if err := unix.SetNonblock(fd, true); err != nil {
		return nil, err
	}
	if mtu <= 0 {
		mtu = 1280
	}
	t := &socketTun{
		file:   os.NewFile(uintptr(fd), "packet-filter"),
		mtu:    mtu,
		events: make(chan tun.Event, 1),
	}
	t.events <- tun.EventUp
	return t, nil
}

func (t *socketTun) File() *os.File { return t.file }

func (t *socketTun) Read(bufs [][]byte, sizes []int, offset int) (int, error) {
	n, err := t.file.Read(bufs[0][offset:])
	if err != nil {
		return 0, err
	}
	sizes[0] = n
	return 1, nil
}

func (t *socketTun) Write(bufs [][]byte, offset int) (int, error) {
	for i, buf := range bufs {
		if _, err := t.file.Write(buf[offset:]); err != nil {
			return i, err
		}
	}
	return len(bufs), nil
}

func (t *socketTun) MTU() (int, error) { return t.mtu, nil }

func (t *socketTun) Name() (string, error) { return "packet-filter", nil }

func (t *socketTun) Events() <-chan tun.Event { return t.events }

func (t *socketTun) BatchSize() int { return 1 }

func (t *socketTun) Close() error {
	var err error
	t.closeOnce.Do(func() {
		err = t.file.Close()
		close(t.events)
	})
	return err
}
