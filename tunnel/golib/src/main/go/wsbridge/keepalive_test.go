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

// pingCounter is a WebSocket server that counts pings and optionally sends a message every 20 ms.
func pingCounter(t *testing.T, chatty bool) (*atomic.Int32, *websocket.Conn) {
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
		for chatty {
			if conn.Write(ctx, websocket.MessageBinary, []byte("x")) != nil {
				return
			}
			time.Sleep(20 * time.Millisecond)
		}
		<-ctx.Done()
	}))
	t.Cleanup(srv.Close)
	conn, _, err := websocket.Dial(context.Background(), strings.Replace(srv.URL, "http", "ws", 1), nil)
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { conn.CloseNow() })
	return &pings, conn
}

func runKeepAlive(t *testing.T, chatty bool) int32 {
	pings, conn := pingCounter(t, chatty)
	var received atomic.Int64
	received.Store(time.Now().UnixNano())
	ctx, cancel := context.WithTimeout(context.Background(), 700*time.Millisecond)
	defer cancel()
	go func() { // what toLocal/copyCounting do
		for {
			if _, _, err := conn.Read(ctx); err != nil {
				return
			}
			received.Store(time.Now().UnixNano())
		}
	}()
	keepAlive(ctx, conn, 100*time.Millisecond, &received)
	return pings.Load()
}

func TestNoPingsWhileDataArrives(t *testing.T) {
	if n := runKeepAlive(t, true); n != 0 {
		t.Fatalf("%d pings while the server was sending", n)
	}
}

func TestPingsWhenQuiet(t *testing.T) {
	if n := runKeepAlive(t, false); n < 4 {
		t.Fatalf("only %d pings in 700 ms at 100 ms", n)
	}
}
