package wsbridge

import (
	"context"
	"net/http"
	"net/http/httptest"
	"strings"
	"sync/atomic"
	"testing"
	"time"

	"github.com/coder/websocket"
)

type serverKind int

const (
	quiet   serverKind = iota
	chatty             // a message every 20 ms
	pinging            // a ping every 100 ms, like wstunnel's every 30 s
)

// runKeepAlive runs keepAlive at 100 ms for 700 ms against a server of that kind and returns
// how many pings the server got.
func runKeepAlive(t *testing.T, kind serverKind) int32 {
	t.Helper()
	var pings atomic.Int32
	srv := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		conn, err := websocket.Accept(w, r, &websocket.AcceptOptions{
			OnPingReceived: func(context.Context, []byte) bool { pings.Add(1); return true },
		})
		if err != nil {
			return
		}
		defer conn.CloseNow()
		ctx := conn.CloseRead(r.Context()) // reads (and answers pings) in the background
		for {
			switch kind {
			case chatty:
				if conn.Write(ctx, websocket.MessageBinary, []byte("x")) != nil {
					return
				}
				time.Sleep(20 * time.Millisecond)
			case pinging:
				time.Sleep(100 * time.Millisecond)
				if conn.Ping(ctx) != nil {
					return
				}
			default:
				<-ctx.Done()
				return
			}
		}
	}))
	t.Cleanup(srv.Close)

	var received atomic.Int64
	ctx, cancel := context.WithTimeout(context.Background(), 700*time.Millisecond)
	defer cancel()
	conn, _, err := websocket.Dial(ctx, strings.Replace(srv.URL, "http", "ws", 1), &websocket.DialOptions{
		OnPingReceived: pingHook(withPingHook(ctx, &received, nil)),
	})
	if err != nil {
		t.Fatal(err)
	}
	defer conn.CloseNow()
	received.Store(time.Now().UnixNano())
	go func() { // what toLocal and copyCounting do
		for {
			if _, _, err := conn.Read(ctx); err != nil {
				return
			}
			received.Store(time.Now().UnixNano())
		}
	}()
	keepAlive(ctx, conn, 100*time.Millisecond, &received, nil)
	return pings.Load()
}

func TestNoPingsWhileDataArrives(t *testing.T) {
	if n := runKeepAlive(t, chatty); n != 0 {
		t.Fatalf("%d pings while the server was sending", n)
	}
}

func TestNoPingsWhenTheServerPings(t *testing.T) {
	if n := runKeepAlive(t, pinging); n != 0 {
		t.Fatalf("%d pings while the server was pinging at the same interval", n)
	}
}

func TestPingsWhenQuiet(t *testing.T) {
	if n := runKeepAlive(t, quiet); n < 4 {
		t.Fatalf("only %d pings in 700 ms at 100 ms", n)
	}
}
