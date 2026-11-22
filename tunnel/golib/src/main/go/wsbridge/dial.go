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
	// The server asked for a client certificate and none fitted (last handshake).
	certMissing *atomic.Bool
}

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
	dial := func(ctx context.Context, _, _ string) (net.Conn, error) {
		return netDialer.DialContext(ctx, "tcp", dialAddr)
	}
	missing := &atomic.Bool{}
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
		tlsConfig.GetClientCertificate = clientCertificate(certs, log, missing)
		transport.TLSClientConfig = tlsConfig
	}

	scheme := "ws"
	if secure {
		scheme = "wss"
	}
	return &dialer{
		mode:        m,
		target:      cfg.Target,
		targetHost:  strings.Trim(host, "[]"),
		targetPort:  uint16(port),
		upgradeURL:  scheme + "://" + u.Host + "/" + prefix + "/events",
		host:        hostHeader,
		connect:     dialAddr,
		header:      header,
		client:      &http.Client{Transport: transport},
		ping:        cfg.pingInterval(),
		certMissing: missing,
	}, nil
}

// dial opens one WebSocket for one flow, its destination in wstunnel's JWT.
func (d *dialer) dial(ctx context.Context) (*websocket.Conn, error) {
	token, err := d.token()
	if err != nil {
		return nil, err
	}
	conn, resp, err := websocket.Dial(ctx, d.upgradeURL, &websocket.DialOptions{
		HTTPClient:      d.client,
		HTTPHeader:      d.header,
		Host:            d.host,
		Subprotocols:    []string{"v1", "authorization.bearer." + token},
		CompressionMode: websocket.CompressionDisabled,
	})
	if err != nil {
		if d.certMissing.Load() {
			// A proxy refuses without a certificate with an alert or a 400/403 page.
			return nil, fmt.Errorf("WebSocket server %s asks for a client certificate and none of the certificates this app may use fits: choose one in the profile's WebSocket relay settings", d.redactedURL())
		}
		if resp != nil {
			return nil, fmt.Errorf("WebSocket server %s refused the tunnel to %s: HTTP %d", d.redactedURL(), d.target, resp.StatusCode)
		}
		return nil, fmt.Errorf("WebSocket server %s: %w", d.redactedURL(), err)
	}
	conn.SetReadLimit(maxMessage)
	return conn, nil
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
		protocol = map[string]any{"Udp": map[string]any{"timeout": nil}}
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
