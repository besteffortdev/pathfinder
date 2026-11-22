// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"crypto"
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/hex"
	"encoding/json"
	"fmt"
	"math/big"
	"net/http/httptest"
	"strings"
	"sync"
	"testing"
	"time"
)

// fakeCerts stands in for the app: it signs like Java's Signature with the named algorithm.
type fakeCerts struct {
	alias   string
	key     crypto.Signer
	chain   [][]byte
	accept  string // hex DN the certificate's issuer has; Choose returns "" when not offered
	mu      sync.Mutex
	issuers string
	algs    []string
}

func (f *fakeCerts) Choose(issuers string) string {
	f.mu.Lock()
	defer f.mu.Unlock()
	f.issuers = issuers
	for _, name := range strings.Split(issuers, ",") {
		if name == f.accept {
			return f.alias
		}
	}
	return ""
}

func (f *fakeCerts) Chain(alias string) []byte {
	var out []byte
	for _, der := range f.chain {
		out = append(out, der...)
	}
	return out
}

func (f *fakeCerts) Sign(alias, algorithm string, message []byte) ([]byte, error) {
	f.mu.Lock()
	f.algs = append(f.algs, algorithm)
	f.mu.Unlock()
	hashes := map[string]crypto.Hash{"SHA256": crypto.SHA256, "SHA384": crypto.SHA384, "SHA512": crypto.SHA512}
	h := hashes[strings.SplitN(algorithm, "with", 2)[0]]
	if h == 0 {
		return nil, fmt.Errorf("unexpected algorithm %s", algorithm)
	}
	d := h.New()
	d.Write(message)
	digest := d.Sum(nil)
	switch {
	case strings.HasSuffix(algorithm, "withRSA/PSS"):
		return rsa.SignPSS(rand.Reader, f.key.(*rsa.PrivateKey), h, digest, &rsa.PSSOptions{SaltLength: rsa.PSSSaltLengthEqualsHash})
	case strings.HasSuffix(algorithm, "withRSA"):
		return rsa.SignPKCS1v15(rand.Reader, f.key.(*rsa.PrivateKey), h, digest)
	case strings.HasSuffix(algorithm, "withECDSA"):
		return ecdsa.SignASN1(rand.Reader, f.key.(*ecdsa.PrivateKey), digest)
	}
	return nil, fmt.Errorf("unexpected algorithm %s", algorithm)
}

// mtlsServer requires a client certificate issued by its CA; returns the CA and the server.
func mtlsServer(t *testing.T) (*x509.Certificate, *ecdsa.PrivateKey, *httptest.Server) {
	t.Helper()
	caKey, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	template := &x509.Certificate{
		SerialNumber:          big.NewInt(1),
		Subject:               pkix.Name{CommonName: "Relay clients CA"},
		NotBefore:             time.Now().Add(-time.Hour),
		NotAfter:              time.Now().Add(time.Hour),
		IsCA:                  true,
		BasicConstraintsValid: true,
		KeyUsage:              x509.KeyUsageCertSign,
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &caKey.PublicKey, caKey)
	if err != nil {
		t.Fatal(err)
	}
	ca, _ := x509.ParseCertificate(der)
	pool := x509.NewCertPool()
	pool.AddCert(ca)
	handler := &fakeServer{prefix: "secret"}
	srv := httptest.NewUnstartedServer(handler)
	srv.TLS = &tls.Config{ClientAuth: tls.RequireAndVerifyClientCert, ClientCAs: pool}
	srv.StartTLS()
	t.Cleanup(srv.Close)
	return ca, caKey, srv
}

func clientCert(t *testing.T, ca *x509.Certificate, caKey *ecdsa.PrivateKey, key crypto.Signer) []byte {
	t.Helper()
	template := &x509.Certificate{
		SerialNumber: big.NewInt(2),
		Subject:      pkix.Name{CommonName: "phone"},
		NotBefore:    time.Now().Add(-time.Hour),
		NotAfter:     time.Now().Add(time.Hour),
		KeyUsage:     x509.KeyUsageDigitalSignature,
		ExtKeyUsage:  []x509.ExtKeyUsage{x509.ExtKeyUsageClientAuth},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, ca, key.Public(), caKey)
	if err != nil {
		t.Fatal(err)
	}
	return der
}

func pinOf(srv *httptest.Server) string {
	sum := sha256.Sum256(srv.Certificate().RawSubjectPublicKeyInfo)
	return "pin-sha256:" + base64.StdEncoding.EncodeToString(sum[:])
}

func startWithCerts(srv *httptest.Server, certs ClientCerts) (*Bridge, error) {
	raw, _ := json.Marshal(map[string]any{"url": wsURL(srv, "/secret"), "target": "h:1", "mode": "udp", "pin": pinOf(srv)})
	return Start(string(raw), nil, nil, certs, nil)
}

func TestClientCertificateSignsThroughTheApp(t *testing.T) {
	ca, caKey, srv := mtlsServer(t)
	rsaKey, _ := rsa.GenerateKey(rand.Reader, 2048)
	ecKey, _ := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	for name, key := range map[string]crypto.Signer{"rsa": rsaKey, "ecdsa": ecKey} {
		t.Run(name, func(t *testing.T) {
			certs := &fakeCerts{alias: "phone", key: key, chain: [][]byte{clientCert(t, ca, caKey, key), ca.Raw}, accept: hex.EncodeToString(ca.RawSubject)}
			b, err := startWithCerts(srv, certs)
			if err != nil {
				t.Fatal(err)
			}
			defer b.Close()
			if got := udpRoundTrip(t, b.LocalPort(), "x"); got != "echo:x" {
				t.Fatalf("got %q", got)
			}
			certs.mu.Lock()
			defer certs.mu.Unlock()
			if !strings.Contains(certs.issuers, hex.EncodeToString(ca.RawSubject)) {
				t.Fatalf("issuers %q", certs.issuers)
			}
			want := map[string]string{"rsa": "withRSA/PSS", "ecdsa": "withECDSA"}[name]
			if len(certs.algs) == 0 || !strings.HasSuffix(certs.algs[0], want) {
				t.Fatalf("algorithms %v", certs.algs)
			}
		})
	}
}

func TestNoFittingClientCertificateSaysSo(t *testing.T) {
	_, _, srv := mtlsServer(t)
	for name, certs := range map[string]ClientCerts{"none offered": &fakeCerts{accept: "other"}, "no provider": nil} {
		t.Run(name, func(t *testing.T) {
			_, err := startWithCerts(srv, certs)
			if err == nil || !strings.Contains(err.Error(), "asks for a client certificate") {
				t.Fatalf("err %v", err)
			}
		})
	}
}

func TestServerWithoutClientAuthNeverAsks(t *testing.T) {
	_, srv := startFake(t, true)
	certs := &fakeCerts{alias: "phone", accept: "x"}
	b, err := startWithCerts(srv, certs)
	if err != nil {
		t.Fatal(err)
	}
	b.Close()
	if certs.issuers != "" || len(certs.algs) != 0 {
		t.Fatal("a server that asks for nothing got asked")
	}
}
