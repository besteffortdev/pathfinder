// SPDX-License-Identifier: GPL-2.0-or-later
//
// zeroMaskConn rewrites the client's WebSocket frames to carry an all-zero masking key, so the
// payload goes out as it is. A wstunnel server started without --websocket-mask-frame forwards
// frames without unmasking them (wstunnel's own client doesn't mask); a server that does unmask
// XORs with zeros and gets the same bytes. Masking only protects plain-HTTP proxy caches, and the
// relay runs over TLS. The HTTP upgrade request before the first frame passes unchanged.

package wsbridge

import (
	"encoding/binary"
	"net"
	"sync"
)

// zeroMaskConn rewrites outgoing WebSocket frames to an all-zero masking key (why: see the file header).
type zeroMaskConn struct {
	net.Conn
	mu sync.Mutex
	// The upgrade request: passed through until its blank line.
	requestDone bool
	tail        uint32 // last four bytes of the request
	// The frame header being collected, then the payload still to unmask.
	header []byte
	key    [4]byte
	pos    int    // payload bytes of this frame already written
	left   uint64 // payload bytes of this frame still to come
	out    []byte
}

func (c *zeroMaskConn) Write(p []byte) (int, error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.out = c.rewrite(c.out[:0], p)
	if len(c.out) > 0 {
		if _, err := c.Conn.Write(c.out); err != nil {
			return 0, err
		}
	}
	return len(p), nil
}

// rewrite appends p, rewritten, to out, holding back a frame header split across writes.
func (c *zeroMaskConn) rewrite(out, p []byte) []byte {
	for len(p) > 0 {
		switch {
		case !c.requestDone:
			i := 0
			for i < len(p) && !c.requestDone {
				c.tail = c.tail<<8 | uint32(p[i])
				c.requestDone = c.tail == 0x0d0a0d0a // "\r\n\r\n"
				i++
			}
			out = append(out, p[:i]...)
			p = p[i:]
		case c.left > 0:
			n := len(p)
			if uint64(n) > c.left {
				n = int(c.left)
			}
			for i := 0; i < n; i++ {
				out = append(out, p[i]^c.key[(c.pos+i)&3])
			}
			c.pos += n
			c.left -= uint64(n)
			p = p[n:]
		default:
			c.header = append(c.header, p[0])
			p = p[1:]
			if need := headerLen(c.header); need > 0 && len(c.header) == need {
				out = append(out, c.finishHeader()...)
			}
		}
	}
	return out
}

// headerLen is the full length of the header begun in h, or 0 while unknown.
func headerLen(h []byte) int {
	if len(h) < 2 {
		return 0
	}
	n := 2
	switch h[1] & 0x7f {
	case 126:
		n += 2
	case 127:
		n += 8
	}
	if h[1]&0x80 != 0 {
		n += 4
	}
	return n
}

// finishHeader zeroes the masking key and sets up the payload. Returns the header to write.
func (c *zeroMaskConn) finishHeader() []byte {
	h := c.header
	length := uint64(h[1] & 0x7f)
	switch length {
	case 126:
		length = uint64(binary.BigEndian.Uint16(h[2:]))
	case 127:
		length = binary.BigEndian.Uint64(h[2:])
	}
	c.key = [4]byte{}
	if h[1]&0x80 != 0 {
		copy(c.key[:], h[len(h)-4:])
		clear(h[len(h)-4:])
	}
	c.pos, c.left = 0, length
	c.header = h[:0]
	return h
}
