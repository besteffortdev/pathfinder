// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"bytes"
	"crypto/rand"
	"encoding/binary"
	"testing"
)

// maskedFrame builds a client frame as a WebSocket library sends it, masked with a random key.
func maskedFrame(opcode byte, payload []byte) []byte {
	h := []byte{0x80 | opcode}
	switch n := len(payload); {
	case n < 126:
		h = append(h, 0x80|byte(n))
	case n <= 0xffff:
		h = append(h, 0x80|126, byte(n>>8), byte(n))
	default:
		h = append(h, 0x80|127)
		h = binary.BigEndian.AppendUint64(h, uint64(n))
	}
	key := make([]byte, 4)
	rand.Read(key)
	h = append(h, key...)
	for i, b := range payload {
		h = append(h, b^key[i&3])
	}
	return h
}

// unmaskedFrames parses frames that must carry a zero key and returns their payloads.
func unmaskedFrames(t *testing.T, b []byte) [][]byte {
	t.Helper()
	var out [][]byte
	for len(b) > 0 {
		n := headerLen(b)
		if n == 0 || len(b) < n || b[1]&0x80 == 0 {
			t.Fatalf("bad header % x", b[:min(len(b), 14)])
		}
		if !bytes.Equal(b[n-4:n], []byte{0, 0, 0, 0}) {
			t.Fatalf("masking key % x, want zeros", b[n-4:n])
		}
		length := uint64(b[1] & 0x7f)
		switch length {
		case 126:
			length = uint64(binary.BigEndian.Uint16(b[2:]))
		case 127:
			length = binary.BigEndian.Uint64(b[2:])
		}
		out = append(out, b[n:n+int(length)])
		b = b[n+int(length):]
	}
	return out
}

func TestZeroMaskRewritesEveryFrame(t *testing.T) {
	request := []byte("GET /secret/events HTTP/1.1\r\nHost: h\r\nUpgrade: websocket\r\n\r\n")
	payloads := [][]byte{{}, []byte("ping"), bytes.Repeat([]byte{0}, 200), make([]byte, 70000)}
	rand.Read(payloads[3])
	stream := append([]byte{}, request...)
	for i, p := range payloads {
		opcode := byte(2)
		if i == 1 {
			opcode = 9 // a ping is rewritten too, so its pong echoes the same bytes
		}
		stream = append(stream, maskedFrame(opcode, p)...)
	}
	// Any split of the writes, down to one byte at a time (headers cut in the middle).
	for _, chunk := range []int{1, 3, 7, 1000, len(stream)} {
		c := &zeroMaskConn{}
		var out []byte
		for i := 0; i < len(stream); i += chunk {
			out = c.rewrite(out, stream[i:min(i+chunk, len(stream))])
		}
		if !bytes.HasPrefix(out, request) {
			t.Fatalf("chunk %d: request changed", chunk)
		}
		got := unmaskedFrames(t, out[len(request):])
		if len(got) != len(payloads) {
			t.Fatalf("chunk %d: %d frames", chunk, len(got))
		}
		for i := range payloads {
			if !bytes.Equal(got[i], payloads[i]) {
				t.Fatalf("chunk %d: frame %d payload differs", chunk, i)
			}
		}
	}
}

// The option works end to end against a server that unmasks (XOR with zeros), plain and TLS.
func TestZeroMaskRoundTrip(t *testing.T) {
	for name, secure := range map[string]bool{"ws": false, "wss": true} {
		t.Run(name, func(t *testing.T) {
			_, srv := startFake(t, secure)
			cfg := map[string]any{"url": wsURL(srv, "/secret"), "target": "10.0.0.1:51820", "mode": "udp", "zeroMask": true}
			if secure {
				cfg["pin"] = pinOf(srv)
			}
			b := mustStart(t, cfg)
			if got := udpRoundTrip(t, b.LocalPort(), "hello"); got != "echo:hello" {
				t.Fatalf("got %q", got)
			}
		})
	}
}
