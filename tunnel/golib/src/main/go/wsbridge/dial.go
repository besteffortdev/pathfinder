// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"bytes"
	"context"
	"crypto/hmac"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"net"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"sync/atomic"
	"syscall"
	"time"

	"github.com/coder/websocket"
)

type mode string

const (
	modeUDP mode = "udp"
	modeTCP mode = "tcp"
)

// Larger than any datagram (wstunnel reads up to 64 KiB per message).
const maxMessage = 64*1024 + 1024

type dialer struct {
	mode       mode
	target     string
	targetHost string
	targetPort uint16
	upgradeURL string // scheme://host/<prefix>/events, the URL host kept for display
	host       string // Host header and SNI
	connect    string
	header     http.Header
	client     *http.Client
	ping       time.Duration
	certs      ClientCerts
	log        Logger
	// Offer a client certificate from the first attempt: set when the profile names one, or once
	// a server refused a connection without one. Otherwise each connection first goes without.
	certFirst atomic.Bool
	// Idle UDP timeout in seconds, also asked of the server.
	udpIdle int
}

// How long a dial keeps asking the app for the server's address before it uses the last one.
const (
	lookupRetryFor   = 5 * time.Second
	lookupRetryEvery = 500 * time.Millisecond
)

func newDialer(cfg *config, protector Protector, certs ClientCerts, log Logger) (*dialer, error) {
	u, err := url.Parse(cfg.URL)
	if err != nil || u.Host == "" {
		return nil, fmt.Errorf("WebSocket URL %q is not valid", cfg.URL)
	}
	secure := false
	switch u.Scheme {
	case "wss", "https":
		secure = true
	case "ws", "http":
	default:
		return nil, fmt.Errorf("WebSocket URL must start with ws:// or wss://")
	}
	m := mode(strings.ToLower(cfg.Mode))
	if m != modeUDP && m != modeTCP {
		return nil, fmt.Errorf("WebSocket mode must be udp or tcp, not %q", cfg.Mode)
	}
	host, portText, err := net.SplitHostPort(cfg.Target)
	port, perr := strconv.ParseUint(portText, 10, 16)
	if err != nil || perr != nil || host == "" || port == 0 {
		return nil, fmt.Errorf("WebSocket target %q must be host:port", cfg.Target)
	}

	prefix := strings.Trim(u.Path, "/")
	if prefix == "" {
		prefix = "v1"
	}
	defaultPort := "80"
	if secure {
		defaultPort = "443"
	}
	dialAddr := cfg.Connect
	if dialAddr == "" {
		dialAddr = u.Host
		if u.Port() == "" {
			dialAddr = net.JoinHostPort(u.Hostname(), defaultPort)
		}
	}
	serverName := cfg.SNI
	if serverName == "" {
		serverName = u.Hostname()
	}
	hostHeader := serverName
	if u.Port() != "" && u.Port() != defaultPort {
		hostHeader = net.JoinHostPort(serverName, u.Port())
	}

	header := http.Header{}
	for k, v := range cfg.Headers {
		header.Set(k, v)
	}
	if cfg.Username != "" || cfg.Password != "" {
		header.Set("Authorization", "Basic "+base64.StdEncoding.EncodeToString([]byte(cfg.Username+":"+cfg.Password)))
	}

	netDialer := &net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}
	if protector != nil {
		netDialer.Control = func(network, address string, c syscall.RawConn) error {
			var ok bool
			if err := c.Control(func(fd uintptr) { ok = protector.Protect(int32(fd)) }); err != nil {
				return err
			}
			if !ok {
				return errors.New("could not protect the WebSocket socket from the VPN")
			}
			return nil
		}
	}
	// The app resolved the server for "connect": look it up again before each dial (see Protector).
	var lastAddr atomic.Pointer[string]
	lastAddr.Store(&dialAddr)
	resolveHost := u.Hostname()
	_, connectPort, _ := net.SplitHostPort(cfg.Connect)
	reresolve := protector != nil && cfg.Connect != "" && connectPort != "" && net.ParseIP(resolveHost) == nil
	dial := func(ctx context.Context, _, _ string) (net.Conn, error) {
		addr := *lastAddr.Load()
		if reresolve {
			// Right after a network change the new network's DNS may not answer yet: the last address
			// (often the old network's, e.g. a LAN address) would only time out, so ask again first.
			ip := protector.Resolve(resolveHost)
			for waited := time.Duration(0); ip == "" && waited < lookupRetryFor; waited += lookupRetryEvery {
				select {
				case <-ctx.Done():
					return nil, ctx.Err()
				case <-time.After(lookupRetryEvery):
				}
				ip = protector.Resolve(resolveHost)
			}
			if ip == "" {
				log.Log(logWarn, fmt.Sprintf("%s did not resolve for %s: trying %s", resolveHost, lookupRetryFor, addr))
			}
			if ip != "" {
				if fresh := net.JoinHostPort(ip, connectPort); fresh != addr {
					log.Log(logInfo, fmt.Sprintf("%s is now %s", resolveHost, fresh))
					addr = fresh
					lastAddr.Store(&fresh)
				}
			}
		}
		return netDialer.DialContext(ctx, "tcp", addr)
	}
	transport := &http.Transport{
		Proxy:               nil,
		DialContext:         dial,
		TLSHandshakeTimeout: 10 * time.Second,
		DisableKeepAlives:   true,
		ForceAttemptHTTP2:   false,
	}
	if secure {
		tlsConfig, err := tlsConfigFor(serverName, cfg.Pin, cfg.CAPEM)
		if err != nil {
			return nil, err
		}
		tlsConfig.GetClientCertificate = clientCertificate(certs, log)
		transport.TLSClientConfig = tlsConfig
		if cfg.ZeroMask {
			// The frames are rewritten above TLS, so this transport does the handshake itself.
			transport.DialTLSContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
				raw, err := dial(ctx, network, addr)
				if err != nil {
					return nil, err
				}
				hctx, cancel := context.WithTimeout(ctx, 10*time.Second)
				defer cancel()
				tc := tls.Client(raw, tlsConfig)
				if err := tc.HandshakeContext(hctx); err != nil {
					raw.Close()
					return nil, err
				}
				return &zeroMaskConn{Conn: tc}, nil
			}
		}
	} else if cfg.ZeroMask {
		transport.DialContext = func(ctx context.Context, network, addr string) (net.Conn, error) {
			raw, err := dial(ctx, network, addr)
			if err != nil {
				return nil, err
			}
			return &zeroMaskConn{Conn: raw}, nil
		}
	}

	scheme := "ws"
	if secure {
		scheme = "wss"
	}
	d := &dialer{
		mode:       m,
		target:     cfg.Target,
		targetHost: strings.Trim(host, "[]"),
		targetPort: uint16(port),
		upgradeURL: scheme + "://" + u.Host + "/" + prefix + "/events",
		host:       hostHeader,
		connect:    dialAddr,
		header:     header,
		client:     &http.Client{Transport: transport},
		ping:       cfg.pingInterval(),
		certs:      certs,
		log:        log,
		udpIdle:    cfg.idleSec(),
	}
	d.certFirst.Store(cfg.ClientCertFirst)
	return d, nil
}

// dial opens one WebSocket for one flow, its destination in wstunnel's JWT. Unless a certificate
// is wanted from the start, it first connects without one: a proxy whose client certificate is
// optional (HAProxy verify optional) lets that through. If the server asked for one and refused,
// it tries again with one and keeps offering it for the next connections.
func (d *dialer) dial(ctx context.Context) (*websocket.Conn, error) {
	first := d.certFirst.Load()
	conn, a, resp, err := d.attempt(ctx, first)
	if err != nil && !first && a.asked.Load() && d.certs != nil {
		d.log.Log(logInfo, fmt.Sprintf("without a client certificate: %s; trying with one", d.refusal(resp, err)))
		retryConn, retry, retryResp, retryErr := d.attempt(ctx, true)
		switch {
		case retryErr == nil:
			d.certFirst.Store(true)
			conn, err = retryConn, nil
		case !retry.missing.Load():
			// A certificate was sent and still refused: that is the answer to report.
			a, resp, err = retry, retryResp, retryErr
		}
	}
	if err != nil {
		// Asked for a certificate, sent none: the refusal is about it only when TLS failed or the
		// proxy said so (nginx 495/496); otherwise the server's own answer comes first.
		const none = "it asks for a client certificate and none of the certificates this app may use fits: choose one in the profile's WebSocket relay settings"
		if a.missing.Load() && certRefusal(resp, err) {
			return nil, fmt.Errorf("WebSocket server %s refused the connection: %s", d.redactedURL(), none)
		}
		msg := fmt.Sprintf("WebSocket server %s: %s", d.redactedURL(), d.refusal(resp, err))
		if a.missing.Load() {
			msg += "; " + none
		}
		return nil, errors.New(msg)
	}
	conn.SetReadLimit(maxMessage)
	return conn, nil
}

func (d *dialer) attempt(ctx context.Context, offer bool) (*websocket.Conn, *attempt, *http.Response, error) {
	a := &attempt{offer: offer}
	token, err := d.token()
	if err != nil {
		return nil, a, nil, err
	}
	conn, resp, err := websocket.Dial(withAttempt(ctx, a), d.upgradeURL, &websocket.DialOptions{
		HTTPClient:      d.client,
		HTTPHeader:      d.header,
		Host:            d.host,
		Subprotocols:    []string{"v1", "authorization.bearer." + token},
		CompressionMode: websocket.CompressionDisabled,
		OnPingReceived:  pingHook(ctx),
	})
	return conn, a, resp, err
}

// certRefusal: a refusal that can only be about the missing certificate. A TLS alert during the
// handshake, or nginx's 495/496. A 400 or 403 may come from wstunnel or an access rule.
func certRefusal(resp *http.Response, err error) bool {
	if resp == nil {
		return err != nil && strings.Contains(err.Error(), "tls:")
	}
	return resp.StatusCode == 495 || resp.StatusCode == 496
}

// refusal says what the server answered, with the usual cause.
func (d *dialer) refusal(resp *http.Response, err error) string {
	if resp == nil {
		return err.Error()
	}
	why := map[int]string{
		http.StatusBadRequest:         "wrong path prefix in the URL, or the server doesn't allow the target " + d.target + " (wstunnel --restrict-to)",
		http.StatusUnauthorized:       "wrong user name or password",
		http.StatusForbidden:          "refused by an access rule at the proxy",
		http.StatusNotFound:           "wrong path in the URL",
		http.StatusProxyAuthRequired:  "wrong user name or password",
		http.StatusBadGateway:         "the proxy can't reach the wstunnel server",
		http.StatusServiceUnavailable: "the proxy can't reach the wstunnel server",
		http.StatusGatewayTimeout:     "the proxy can't reach the wstunnel server",
	}[resp.StatusCode]
	if why == "" {
		return fmt.Sprintf("refused the tunnel to %s: HTTP %d", d.target, resp.StatusCode)
	}
	return fmt.Sprintf("refused the tunnel to %s: HTTP %d, %s", d.target, resp.StatusCode, why)
}

// redactedURL leaves out the path prefix, which may be the server's secret.
func (d *dialer) redactedURL() string {
	u, err := url.Parse(d.upgradeURL)
	if err != nil {
		return "?"
	}
	return u.Scheme + "://" + u.Host
}

// token is wstunnel's JWT: {id, p: LocalProtocol, r: host, rp: port}, HS256. The server
// decodes it without checking the signature, so a random key per token is fine.
func (d *dialer) token() (string, error) {
	var protocol any
	switch d.mode {
	case modeUDP:
		// wstunnel's server closes a UDP tunnel idle for this long (std::time::Duration);
		// without it, after 10 s, sooner than VPN keepalives (IKEv2 NAT-T: 20 s).
		protocol = map[string]any{"Udp": map[string]any{"timeout": map[string]any{"secs": d.udpIdle, "nanos": 0}}}
	case modeTCP:
		protocol = map[string]any{"Tcp": map[string]any{"proxy_protocol": false}}
	}
	id := make([]byte, 16)
	key := make([]byte, 32)
	if _, err := rand.Read(id); err != nil {
		return "", err
	}
	if _, err := rand.Read(key); err != nil {
		return "", err
	}
	id[6] = id[6]&0x0f | 0x40
	id[8] = id[8]&0x3f | 0x80
	claims, err := json.Marshal(map[string]any{
		"id": fmt.Sprintf("%x-%x-%x-%x-%x", id[0:4], id[4:6], id[6:8], id[8:10], id[10:]),
		"p":  protocol,
		"r":  d.targetHost,
		"rp": d.targetPort,
	})
	if err != nil {
		return "", err
	}
	enc := base64.RawURLEncoding
	unsigned := enc.EncodeToString([]byte(`{"typ":"JWT","alg":"HS256"}`)) + "." + enc.EncodeToString(claims)
	mac := hmac.New(sha256.New, key)
	mac.Write([]byte(unsigned))
	return unsigned + "." + enc.EncodeToString(mac.Sum(nil)), nil
}

func tlsConfigFor(serverName, pin, caPEM string) (*tls.Config, error) {
	cfg := &tls.Config{
		ServerName: serverName,
		MinVersion: tls.VersionTLS12,
		NextProtos: []string{"http/1.1"},
	}
	if pin != "" {
		want, err := parsePin(pin)
		if err != nil {
			return nil, err
		}
		// The pin replaces the chain check, as for SSL VPN profiles.
		cfg.InsecureSkipVerify = true
		cfg.VerifyConnection = func(state tls.ConnectionState) error {
			if len(state.PeerCertificates) == 0 {
				return errors.New("WebSocket server sent no certificate")
			}
			got := sha256.Sum256(state.PeerCertificates[0].RawSubjectPublicKeyInfo)
			if !bytes.Equal(got[:], want) {
				return fmt.Errorf("WebSocket server key does not match the pin (server has pin-sha256:%s)", base64.StdEncoding.EncodeToString(got[:]))
			}
			return nil
		}
		return cfg, nil
	}
	if caPEM != "" {
		pool := x509.NewCertPool()
		if !pool.AppendCertsFromPEM([]byte(caPEM)) {
			return nil, errors.New("WebSocket: no usable CA certificate")
		}
		cfg.RootCAs = pool
	}
	return cfg, nil
}

func parsePin(pin string) ([]byte, error) {
	switch {
	case strings.HasPrefix(pin, "pin-sha256:"):
		b, err := base64.StdEncoding.DecodeString(strings.TrimPrefix(pin, "pin-sha256:"))
		if err == nil && len(b) == sha256.Size {
			return b, nil
		}
	case strings.HasPrefix(pin, "sha256:"):
		b, err := hex.DecodeString(strings.TrimPrefix(pin, "sha256:"))
		if err == nil && len(b) == sha256.Size {
			return b, nil
		}
	}
	return nil, fmt.Errorf("WebSocket server pin %q must be pin-sha256:<base64> or sha256:<hex> of the public key", pin)
}

type pingHookKey struct{}

type pingSink struct {
	seen  *atomic.Int64
	count *atomic.Uint64
}

// withPingHook makes dial record (UnixNano) each ping the server sends in seen: wstunnel's
// server pings every 30 s by default, which proves the connection works as well as our own.
func withPingHook(ctx context.Context, seen *atomic.Int64, count *atomic.Uint64) context.Context {
	return context.WithValue(ctx, pingHookKey{}, pingSink{seen, count})
}

func pingHook(ctx context.Context) func(context.Context, []byte) bool {
	sink, ok := ctx.Value(pingHookKey{}).(pingSink)
	if !ok {
		return nil
	}
	return func(context.Context, []byte) bool {
		sink.seen.Store(time.Now().UnixNano())
		if sink.count != nil {
			sink.count.Add(1)
		}
		return true // and answer it
	}
}
