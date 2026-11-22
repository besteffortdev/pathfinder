// SPDX-License-Identifier: GPL-2.0-or-later

package wsbridge

import (
	"context"
	"crypto"
	"crypto/ecdsa"
	"crypto/rsa"
	"crypto/tls"
	"crypto/x509"
	"encoding/hex"
	"errors"
	"fmt"
	"io"
	"strings"
	"sync/atomic"
)

// ClientCerts supplies a TLS client certificate when the server asks for one (mutual TLS at a
// reverse proxy). The keys stay in Android's KeyChain, so the app signs.
type ClientCerts interface {
	// Choose returns the alias of a certificate for this server, or "" for none. issuers lists
	// the CAs the server accepts as hex DER distinguished names, comma-separated (empty: any).
	Choose(issuers string) string
	// Chain returns the alias's certificates as concatenated DER, leaf first.
	Chain(alias string) []byte
	// Sign signs the whole message with the alias's key; algorithm is a JCA name such as
	// SHA256withRSA/PSS or SHA384withECDSA (keys enrolled by an MDM often refuse raw operations).
	Sign(alias string, algorithm string, message []byte) ([]byte, error)
}

// attempt is one connection's certificate decision, carried in the handshake context: offer says
// whether a certificate may be sent; asked and missing record what happened.
type attempt struct {
	offer   bool
	asked   atomic.Bool // the server asked for a certificate
	missing atomic.Bool // ... and none was sent
}

type attemptKey struct{}

func withAttempt(ctx context.Context, a *attempt) context.Context {
	return context.WithValue(ctx, attemptKey{}, a)
}

// clientCertificate answers the server's certificate request. Without a usable certificate, or
// on an attempt that may not offer one, it sends none: a server that only asks (HAProxy's
// verify optional, nginx's optional) then lets the connection through.
func clientCertificate(certs ClientCerts, log Logger) func(*tls.CertificateRequestInfo) (*tls.Certificate, error) {
	return func(info *tls.CertificateRequestInfo) (*tls.Certificate, error) {
		a, _ := info.Context().Value(attemptKey{}).(*attempt)
		if a == nil {
			a = &attempt{offer: true}
		}
		a.asked.Store(true)
		missing := &a.missing
		none := &tls.Certificate{}
		if certs == nil || !a.offer {
			missing.Store(true)
			return none, nil
		}
		issuers := make([]string, len(info.AcceptableCAs))
		for i, name := range info.AcceptableCAs {
			issuers[i] = hex.EncodeToString(name)
		}
		alias := certs.Choose(strings.Join(issuers, ","))
		if alias == "" {
			missing.Store(true)
			return none, nil
		}
		chain, err := x509.ParseCertificates(certs.Chain(alias))
		if err != nil || len(chain) == 0 {
			log.Log(logWarn, fmt.Sprintf("client certificate %q: no usable chain", alias))
			missing.Store(true)
			return none, nil
		}
		switch chain[0].PublicKey.(type) {
		case *rsa.PublicKey, *ecdsa.PublicKey:
		default:
			log.Log(logWarn, fmt.Sprintf("client certificate %q: only RSA and ECDSA keys are supported", alias))
			missing.Store(true)
			return none, nil
		}
		cert := &tls.Certificate{Leaf: chain[0], PrivateKey: &keyChainKey{certs: certs, alias: alias, public: chain[0].PublicKey}}
		for _, c := range chain {
			cert.Certificate = append(cert.Certificate, c.Raw)
		}
		if err := info.SupportsCertificate(cert); err != nil {
			log.Log(logWarn, fmt.Sprintf("client certificate %q does not suit the server: %v", alias, err))
			missing.Store(true)
			return none, nil
		}
		return cert, nil
	}
}

// keyChainKey signs through the app. crypto/tls passes the whole message to SignMessage
// (crypto.MessageSigner), so the key signs with a standard hash-and-sign algorithm.
type keyChainKey struct {
	certs  ClientCerts
	alias  string
	public crypto.PublicKey
}

func (k *keyChainKey) Public() crypto.PublicKey { return k.public }

func (k *keyChainKey) Sign(io.Reader, []byte, crypto.SignerOpts) ([]byte, error) {
	return nil, errors.New("client certificate keys sign whole messages only")
}

func (k *keyChainKey) SignMessage(_ io.Reader, message []byte, opts crypto.SignerOpts) ([]byte, error) {
	algorithm, err := jcaAlgorithm(k.public, opts)
	if err != nil {
		return nil, err
	}
	sig, err := k.certs.Sign(k.alias, algorithm, message)
	if err != nil {
		return nil, fmt.Errorf("client certificate %q could not sign: %w", k.alias, err)
	}
	if len(sig) == 0 {
		return nil, fmt.Errorf("client certificate %q could not sign", k.alias)
	}
	return sig, nil
}

// jcaAlgorithm names the signature for Java: TLS asks for PSS with a salt as long as the hash,
// which is what Android uses.
func jcaAlgorithm(public crypto.PublicKey, opts crypto.SignerOpts) (string, error) {
	var hash string
	switch opts.HashFunc() {
	case crypto.SHA1:
		hash = "SHA1"
	case crypto.SHA256:
		hash = "SHA256"
	case crypto.SHA384:
		hash = "SHA384"
	case crypto.SHA512:
		hash = "SHA512"
	default:
		return "", fmt.Errorf("hash %v is not supported", opts.HashFunc())
	}
	switch public.(type) {
	case *rsa.PublicKey:
		if _, pss := opts.(*rsa.PSSOptions); pss {
			return hash + "withRSA/PSS", nil
		}
		return hash + "withRSA", nil
	case *ecdsa.PublicKey:
		return hash + "withECDSA", nil
	}
	return "", fmt.Errorf("key type %T is not supported", public)
}
