// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"crypto/sha256"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"os"
	"os/exec"
	"strings"
	"sync"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"
)

// fakeServer imitates wstunnel's upgrade (/<prefix>/events, JWT in Sec-WebSocket-Protocol) and echoes with a prefix.
type fakeServer struct {
	prefix   string
	accepted atomic.Int32
	claims   atomic.Pointer[map[string]any]
	dropNext atomic.Bool
	tcpConn  atomic.Pointer[websocket.Conn]
}

func (s *fakeServer) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/"+s.prefix+"/events" {
		// wstunnel answers every refusal (prefix, target) like this.
		http.Error(w, "Invalid request", http.StatusBadRequest)
		return
	}
	var token string
	for _, p := range strings.Split(r.Header.Get("Sec-WebSocket-Protocol"), ",") {
		if t, ok := strings.CutPrefix(strings.TrimSpace(p), "authorization.bearer."); ok {
			token = t
		}
	}
	parts := strings.Split(token, ".")
	if len(parts) != 3 {
		http.Error(w, "no jwt", http.StatusBadRequest)
		return
	}
	raw, _ := base64.RawURLEncoding.DecodeString(parts[1])
	var claims map[string]any
	if err := json.Unmarshal(raw, &claims); err != nil {
		http.Error(w, "bad jwt", http.StatusBadRequest)
		return
	}
	s.claims.Store(&claims)
	conn, err := websocket.Accept(w, r, &websocket.AcceptOptions{Subprotocols: []string{"v1"}})
	if err != nil {
		return
	}
	s.accepted.Add(1)
	defer conn.CloseNow()
	ctx := r.Context()
	if s.dropNext.Swap(false) {
		return
	}
	if _, udp := claims["p"].(map[string]any)["Udp"]; udp {
		for {
			typ, p, err := conn.Read(ctx)
			if err != nil || s.dropNext.Swap(false) {
				return
			}
			if err := conn.Write(ctx, typ, append([]byte("echo:"), p...)); err != nil {
				return
			}
		}
	}
	s.tcpConn.Store(conn)
	nc := websocket.NetConn(ctx, conn, websocket.MessageBinary)
	io.Copy(nc, nc)
}

func startFake(t *testing.T, tlsServer bool) (*fakeServer, *httptest.Server) {
	fake := &fakeServer{prefix: "secret"}
	var srv *httptest.Server
	if tlsServer {
		srv = httptest.NewTLSServer(fake)
	} else {
		srv = httptest.NewServer(fake)
	}
	t.Cleanup(srv.Close)
	return fake, srv
}

func wsURL(srv *httptest.Server, path string) string {
	return strings.Replace(srv.URL, "http", "ws", 1) + path
}

func mustStart(t *testing.T, cfg map[string]any) *Bridge {
	t.Helper()
	b, err := startJSON(cfg)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(b.Close)
	return b
}

func startJSON(cfg map[string]any) (*Bridge, error) {
	raw, _ := json.Marshal(cfg)
	return Start(string(raw), nil, nil, nil, nil)
}

func udpRoundTrip(t *testing.T, port int32, payload string) string {
	t.Helper()
	c, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(port)})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	return exchange(t, c, payload)
}

func exchange(t *testing.T, c net.Conn, payload string) string {
	t.Helper()
	buf := make([]byte, 2048)
	for attempt := 0; attempt < 20; attempt++ {
		if _, err := c.Write([]byte(payload)); err != nil {
			t.Fatal(err)
		}
		c.SetReadDeadline(time.Now().Add(250 * time.Millisecond))
		n, err := c.Read(buf)
		if err == nil {
			return string(buf[:n])
		}
	}
	t.Fatal("no answer through the bridge")
	return ""
}

func TestUdpRoundTripAndClaims(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "10.0.0.1:51820", "mode": "udp"})
	if got := udpRoundTrip(t, b.LocalPort(), "hello"); got != "echo:hello" {
		t.Fatalf("got %q", got)
	}
	claims := *fake.claims.Load()
	if claims["r"] != "10.0.0.1" || claims["rp"] != float64(51820) {
		t.Fatalf("claims %v", claims)
	}
	p, _ := json.Marshal(claims["p"])
	// The server's idle timeout follows ours (180 s by default); without one wstunnel closes after 10 s.
	if string(p) != `{"Udp":{"timeout":{"nanos":0,"secs":180}}}` {
		t.Fatalf("protocol %s", p)
	}
}

func TestEachSourceGetsItsOwnWebSocket(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp"})
	udpRoundTrip(t, b.LocalPort(), "a")
	udpRoundTrip(t, b.LocalPort(), "b")
	// One check at Start, then one per source.
	if n := fake.accepted.Load(); n != 3 {
		t.Fatalf("accepted %d", n)
	}
}

func TestWrongPrefixFailsAtStart(t *testing.T) {
	_, srv := startFake(t, false)
	_, err := startJSON(map[string]any{"url": wsURL(srv, "/nope"), "target": "h:1", "mode": "udp"})
	if err == nil || !strings.Contains(err.Error(), "HTTP 400") || !strings.Contains(err.Error(), "path prefix") {
		t.Fatalf("err %v", err)
	}
	if strings.Contains(err.Error(), "nope") {
		t.Fatalf("the prefix leaked into the error: %v", err)
	}
}

func TestTcpRoundTrip(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "vpn.example:1194", "mode": "tcp"})
	c, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", b.LocalPort()))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.Write([]byte("stream"))
	buf := make([]byte, 6)
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := io.ReadFull(c, buf); err != nil || string(buf) != "stream" {
		t.Fatalf("got %q, %v", buf, err)
	}
	p, _ := json.Marshal((*fake.claims.Load())["p"])
	if string(p) != `{"Tcp":{"proxy_protocol":false}}` {
		t.Fatalf("protocol %s", p)
	}
}

func TestPin(t *testing.T) {
	_, srv := startFake(t, true)
	sum := sha256.Sum256(srv.Certificate().RawSubjectPublicKeyInfo)
	right := "pin-sha256:" + base64.StdEncoding.EncodeToString(sum[:])
	wrong := "sha256:" + strings.Repeat("00", 32)

	_, err := startJSON(map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp", "pin": wrong})
	if err == nil || !strings.Contains(err.Error(), right) {
		t.Fatalf("err %v", err)
	}
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp", "pin": right})
	if got := udpRoundTrip(t, b.LocalPort(), "x"); got != "echo:x" {
		t.Fatalf("got %q", got)
	}
}

func TestUntrustedCertificateFails(t *testing.T) {
	_, srv := startFake(t, true)
	if _, err := startJSON(map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp"}); err == nil {
		t.Fatal("self-signed certificate accepted")
	}
}

type lossSignal chan struct{}

func (s lossSignal) Lost() { close(s) }

func TestStableTCPRequiresNewSessionAfterClose(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1194", "mode": "tcp"})
	lost := make(lossSignal)
	if !b.RequireStableSession(lost) || b.RequireStableSession(make(lossSignal)) {
		t.Fatal("expected exactly one loss listener")
	}
	c, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", b.LocalPort()))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.SetDeadline(time.Now().Add(5 * time.Second))
	if _, err := c.Write([]byte("before")); err != nil {
		t.Fatal(err)
	}
	buf := make([]byte, 6)
	if _, err := io.ReadFull(c, buf); err != nil || string(buf) != "before" {
		t.Fatalf("echo %q: %v", buf, err)
	}
	fake.tcpConn.Load().Close(websocket.StatusNormalClosure, "restart")
	select {
	case <-lost:
	case <-time.After(5 * time.Second):
		t.Fatal("missing TCP loss notification")
	}
	if b.LastError() == "" || b.ctx.Err() == nil {
		t.Fatal("TCP session survived a remote close")
	}
}

// OpenVPN closing its own connection (refused credentials, a disconnect) is not a lost relay.
func TestStableTCPEngineCloseIsNotALoss(t *testing.T) {
	_, srv := startFake(t, false)
	for name, abort := range map[string]bool{"close": false, "reset": true} {
		t.Run(name, func(t *testing.T) {
			b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1194", "mode": "tcp"})
			lost := make(lossSignal)
			if !b.RequireStableSession(lost) {
				t.Fatal("could not pin relay")
			}
			c, err := net.DialTCP("tcp", nil, &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(b.LocalPort())})
			if err != nil {
				t.Fatal(err)
			}
			if got := exchange(t, c, "login"); got != "login" {
				t.Fatal(got)
			}
			if abort {
				c.SetLinger(0)
			}
			c.Close()
			for end := time.Now().Add(5 * time.Second); b.tcpActive.Load() != 0; time.Sleep(10 * time.Millisecond) {
				if time.Now().After(end) {
					t.Fatal("the relayed connection did not end")
				}
			}
			select {
			case <-lost:
				t.Fatal("the engine's own close was reported as a lost relay")
			default:
			}
			if b.LastError() != "" || b.failures.Load() != 0 {
				t.Fatalf("counted as a failure: %s", b.LastError())
			}
		})
	}
}

func TestStableUDPRequiresNewSessionAfterDrop(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:4500", "mode": "udp"})
	lost := make(lossSignal)
	if !b.RequireStableSession(lost) {
		t.Fatal("could not pin relay")
	}
	c, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(b.LocalPort())})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	if got := exchange(t, c, "before"); got != "echo:before" {
		t.Fatal(got)
	}
	fake.dropNext.Store(true)
	if _, err := c.Write([]byte("ike")); err != nil {
		t.Fatal(err)
	}
	select {
	case <-lost:
	case <-time.After(5 * time.Second):
		t.Fatal("missing loss notification")
	}
	// Simulate the normal redial delay having elapsed.
	b.udp.mu.Lock()
	b.udp.retryAt = time.Time{}
	b.udp.mu.Unlock()
	if b.LastError() == "" || b.udp.flow(c.LocalAddr().(*net.UDPAddr).AddrPort()) != nil {
		t.Fatal("lost relay allowed a new mapping")
	}
}

func TestRedialAfterDrop(t *testing.T) {
	fake, srv := startFake(t, false)
	b := mustStart(t, map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp"})
	c, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(b.LocalPort())})
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	fake.dropNext.Store(true)
	// The first WebSocket closes at once; the bridge opens another after its backoff.
	if got := exchange(t, c, "again"); got != "echo:again" {
		t.Fatalf("got %q", got)
	}
	if b.LastError() == "" {
		t.Fatal("drop not reported")
	}
}

// TestWstunnelInterop runs against a real wstunnel binary (WSTUNNEL_BIN) and a local UDP echo.
func TestWstunnelInterop(t *testing.T) {
	bin := os.Getenv("WSTUNNEL_BIN")
	if bin == "" {
		t.Skip("WSTUNNEL_BIN not set")
	}
	echo, err := net.ListenUDP("udp", &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1)})
	if err != nil {
		t.Fatal(err)
	}
	defer echo.Close()
	go func() {
		buf := make([]byte, 65536)
		for {
			n, a, err := echo.ReadFromUDPAddrPort(buf)
			if err != nil {
				return
			}
			echo.WriteToUDPAddrPort(append([]byte("echo:"), buf[:n]...), a)
		}
	}()
	tcpEcho, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	defer tcpEcho.Close()
	go func() {
		for {
			c, err := tcpEcho.Accept()
			if err != nil {
				return
			}
			go func() { defer c.Close(); io.Copy(c, c) }()
		}
	}()

	l, _ := net.Listen("tcp", "127.0.0.1:0")
	port := l.Addr().(*net.TCPAddr).Port
	l.Close()
	ctx, cancel := context.WithCancel(context.Background())
	defer cancel()
	cmd := exec.CommandContext(ctx, bin, "server", "--restrict-http-upgrade-path-prefix", "secret",
		fmt.Sprintf("ws://127.0.0.1:%d", port))
	cmd.Stdout, cmd.Stderr = os.Stdout, os.Stderr
	if err := cmd.Start(); err != nil {
		t.Fatal(err)
	}
	url := fmt.Sprintf("ws://127.0.0.1:%d/secret", port)
	var b *Bridge
	for i := 0; i < 50; i++ {
		b, err = startJSON(map[string]any{"url": url, "target": echo.LocalAddr().String(), "mode": "udp"})
		if err == nil {
			break
		}
		time.Sleep(100 * time.Millisecond)
	}
	if err != nil {
		t.Fatal(err)
	}
	defer b.Close()
	big := strings.Repeat("w", 1400)
	if got := udpRoundTrip(t, b.LocalPort(), big); got != "echo:"+big {
		t.Fatalf("udp got %d bytes", len(got))
	}

	_, err = startJSON(map[string]any{"url": fmt.Sprintf("ws://127.0.0.1:%d/wrong", port), "target": echo.LocalAddr().String(), "mode": "udp"})
	if err == nil {
		t.Fatal("wrong prefix accepted")
	}
	t.Logf("wrong prefix: %v", err)

	tb, err := startJSON(map[string]any{"url": url, "target": tcpEcho.Addr().String(), "mode": "tcp"})
	if err != nil {
		t.Fatal(err)
	}
	defer tb.Close()
	c, err := net.Dial("tcp", fmt.Sprintf("127.0.0.1:%d", tb.LocalPort()))
	if err != nil {
		t.Fatal(err)
	}
	defer c.Close()
	c.Write([]byte("tcp-through"))
	buf := make([]byte, 11)
	c.SetReadDeadline(time.Now().Add(5 * time.Second))
	if _, err := io.ReadFull(c, buf); err != nil || string(buf) != "tcp-through" {
		t.Fatalf("tcp got %q, %v", buf, err)
	}
	t.Log(b.Stats(), tb.Stats())
}

type fakeOwners struct {
	mu   sync.Mutex
	uids map[int32]int32
}

func (f *fakeOwners) set(port int, uid int32) {
	f.mu.Lock()
	defer f.mu.Unlock()
	if f.uids == nil {
		f.uids = map[int32]int32{}
	}
	f.uids[int32(port)] = uid
}

func (f *fakeOwners) OwnerUid(tcp bool, port int32, relayPort int32) int32 {
	f.mu.Lock()
	defer f.mu.Unlock()
	if uid, ok := f.uids[port]; ok {
		return uid
	}
	return -1
}

func startGuarded(t *testing.T, srv *httptest.Server, mode string, owners Owners) *Bridge {
	t.Helper()
	raw, _ := json.Marshal(map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": mode, "uid": 42})
	b, err := Start(string(raw), nil, owners, nil, nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(b.Close)
	return b
}

func udpSocket(t *testing.T, port int32) *net.UDPConn {
	t.Helper()
	c, err := net.DialUDP("udp", nil, &net.UDPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(port)})
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { c.Close() })
	return c
}

func noAnswer(t *testing.T, c net.Conn) {
	t.Helper()
	buf := make([]byte, 64)
	for i := 0; i < 3; i++ {
		c.Write([]byte("x"))
		c.SetReadDeadline(time.Now().Add(200 * time.Millisecond))
		if _, err := c.Read(buf); err == nil {
			t.Fatal("a refused socket got an answer")
		}
	}
}

func refusedCount(t *testing.T, b *Bridge) float64 {
	var stats map[string]float64
	json.Unmarshal([]byte(b.Stats()), &stats)
	return stats["refused"]
}

func TestOtherAppsAreRefused(t *testing.T) {
	fake, srv := startFake(t, false)
	owners := &fakeOwners{}
	b := startGuarded(t, srv, "udp", owners)
	mine, theirs := udpSocket(t, b.LocalPort()), udpSocket(t, b.LocalPort())
	owners.set(mine.LocalAddr().(*net.UDPAddr).Port, 42)
	owners.set(theirs.LocalAddr().(*net.UDPAddr).Port, 10123)
	noAnswer(t, theirs)
	if got := exchange(t, mine, "hi"); got != "echo:hi" {
		t.Fatalf("got %q", got)
	}
	// Asked once, then remembered: one refusal, and only the check and our WebSocket reached the server.
	if n := refusedCount(t, b); n != 1 {
		t.Fatalf("refused %v", n)
	}
	if n := fake.accepted.Load(); n != 2 {
		t.Fatalf("accepted %d", n)
	}
}

func TestUnknownOwnerOnlyLetsTheFirstIn(t *testing.T) {
	_, srv := startFake(t, false)
	b := startGuarded(t, srv, "udp", &fakeOwners{})
	first, second := udpSocket(t, b.LocalPort()), udpSocket(t, b.LocalPort())
	if got := exchange(t, first, "a"); got != "echo:a" {
		t.Fatalf("got %q", got)
	}
	noAnswer(t, second)
}

func TestTcpFromAnotherAppIsClosed(t *testing.T) {
	_, srv := startFake(t, false)
	owners := &fakeOwners{}
	b := startGuarded(t, srv, "tcp", owners)
	addr := &net.TCPAddr{IP: net.IPv4(127, 0, 0, 1), Port: int(b.LocalPort())}
	mine, err := net.DialTCP("tcp", nil, addr)
	if err != nil {
		t.Fatal(err)
	}
	defer mine.Close()
	if got := exchange(t, mine, "a"); got != "a" {
		t.Fatalf("got %q", got)
	}
	// The engine is connected, so an unknown owner is refused too.
	theirs, err := net.DialTCP("tcp", nil, addr)
	if err != nil {
		t.Fatal(err)
	}
	defer theirs.Close()
	theirs.SetReadDeadline(time.Now().Add(2 * time.Second))
	if _, err := theirs.Read(make([]byte, 8)); err == nil {
		t.Fatal("the second connection was relayed")
	}
	if n := refusedCount(t, b); n != 1 {
		t.Fatalf("refused %v", n)
	}
}
