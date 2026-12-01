# VPN chaining over WebSocket: plan

Status (2026-11-19): T1–T3 built, not yet tested on a device or against a real wstunnel server.

- Go relay `tunnel/golib/src/main/go/wsbridge` (gobind: `Wsbridge.start(json, Protector, Logger)`):
  UDP (one WebSocket per local source, one datagram per binary message, redial with backoff,
  idle close) and TCP; a check upgrade at start reports a wrong prefix, pin or target before
  the engine starts. `go test` against a fake server; `TestWstunnelInterop` runs against a real
  binary when `WSTUNNEL_BIN` is set (not run yet).
- Wire format checked in wstunnel's source: `GET /<prefix>/events`, `Sec-WebSocket-Protocol:
  v1, authorization.bearer.<JWT>`, claims `{id, p, r, rp}` with `p` = `{"Udp":{"timeout":null}}`
  or `{"Tcp":{"proxy_protocol":false}}` (serde's externally tagged enum); the server reads it
  with `insecure_decode`. The server's UDP timeout field is only a connect timeout.
- Model: `Transport.WebSocket` in `NetworkOptions.transport` (JSON column, no migration). The
  prefix stays in the URL; basic auth is a `credentialsRef` ("user:password") in SecretStore, so
  `Profile.secretRefs()`/`Profile.mapSecretRefs()` (protocol + relay) replace the settings-only
  ones wherever whole profiles are deleted, cloned, exported, imported or redacted (the wizard's
  edit keeps the relay and still deletes only the old protocol secrets). `TransportEndpoints`
  (core/model, tested): default targets, mode, rewrites.
- Home: the dialog has credentials, headers ("Name: value" lines) and **Test** (one WebSocket via
  `RelayFactory`, now in tunnel/api); `RelayBox` under the health box while connected
  (`RelayStatusSource`, stats polled every 2 s); the export dialog warns that native formats
  drop the relay. Connection history kind `RELAY` (start, and end when it had trouble).
- Loopback guard (`wsbridge/guard.go`): the listener on 127.0.0.1 is reachable by every app and
  its sockets are protected, so another app could reach the VPN server outside the tunnel, even
  in lockdown. Each new UDP source or TCP connection is checked with
  `ConnectivityManager.getConnectionOwnerUid` (the `Owners` callback): this app's uid (the
  OpenVPN child process shares it) is let in, another uid refused (remembered 10 s), at most 16
  peers. Android answers only once the VPN network exists (kill switch tun or the engine's), so
  while it can't tell only a first sender is let in: the engine sends right after the relay
  starts. Refusals are counted (`refused` in stats, Home box, history). Not tested on a device:
  that the lookup finds wildcard-bound UDP sockets on loopback (the packet filter relies on the
  same lookup for tun flows).
- `tunnel/transport`: `TransportingEngine` wraps every engine through `EngineDecorator`
  (optional binding in `EngineRegistry`); `GoRelayFactory` resolves the relay host like the
  engines do and passes AndroidCAStore as PEM.
- IKEv2: `connection.natt` in our `android_service.c` makes charon send from its NAT-T socket.
- Provisioning file `network.transport` (schema, parser, writer, example), Home ⋮ "WebSocket relay".
- Client certificates (2026-11-21): `ClientCerts` callback (`clientcert.go`, Go tests with a mutual-TLS server), automatic choice among granted KeyChain aliases (`RelayClientCerts`, `KnownAliases`), `clientCertAlias` in the model and file, "Choose certificate" in the dialog.

Next: T0/T4 against a real wstunnel server (WireGuard first), then the remaining T4 checks.

Goal: carry an existing profile (WireGuard, IKEv2, and OpenVPN where possible) inside a
WebSocket connection (`ws://` / `wss://`, optionally behind a CDN). Networks that only let
HTTPS through, or that block VPN handshakes by fingerprint, then see one TLS connection to a
web server.

Terms: the **inner** profile is the existing VPN. The **transport** is the WebSocket hop that
carries it. "Chaining" here means inner-through-transport. Full VPN-in-VPN is covered at the
end as a later extension of the same design.

## 1. What others do (web research)

| Who | What | Takeaway |
|---|---|---|
| [wstunnel](https://github.com/erebe/wstunnel) (erebe, Rust, **BSD-3-Clause**) | Generic TCP/UDP-over-WebSocket tunnel. Transports: ws/wss, HTTP/2, WebTransport. Its README documents WireGuard: `wstunnel client -L 'udp://51820:localhost:51820?timeout_sec=0' wss://server:443`, server `wstunnel server --restrict-to localhost:51820 wss://[::]:443`, WireGuard endpoint = `localhost:51820`, MTU 1300–1400. | De facto standard server. Pathfinder can speak its protocol without shipping its code. |
| [Hetzner tutorial](https://community.hetzner.com/tutorials/obfuscating-wireguard-using-wstunnel), [computerscot](https://computerscot.github.io/wireguard-through-wstunnel.html), [kirill888](https://kirill888.github.io/notes/wireguard-via-websocket) | WireGuard + wstunnel. On Android the only route is the wstunnel binary in Termux plus the WireGuard app pointed at localhost. | Nobody ships WireGuard-over-WebSocket built into an Android client. This would be new. |
| [Windscribe "WStunnel"](https://windscribe.com/knowledge-base/articles/what-is-the-wstunnel-protocol), [Android app](https://github.com/Windscribe/Android-App) | OpenVPN over WebSocket on port 443, in the Android app (an OpenVPN engine plus a `WSTunnelLib` helper). Slower, offered as a last resort. WireGuard is not carried. The repo says both GPL-2.0 and "proprietary", so don't copy code. | Proof that OpenVPN over WebSocket on Android works in a shipping product. |
| [Mullvad](https://mullvad.net/en/blog/introducing-lightweight-wireguard-obfuscation) | WireGuard obfuscation on Android: UDP-over-TCP, Shadowsocks, QUIC (MASQUE, HTTP/3), LWO (header scrambling). Automatic fallback after failed attempts. | Same pattern: a local shim between wireguard-go and the network, plus "try plain first, then obfuscated". Our failover groups already do the second part. |
| [udptlspipe](https://github.com/ameshkov/udptlspipe), [Zia](https://github.com/MarcelCoding/zia) | Small UDP-over-WebSocket/TLS pipes for WireGuard, CDN-friendly. udptlspipe recommends MTU 1280. | Confirms the "one datagram per WebSocket message" approach and the low MTU. |
| sing-box / Xray ([issue](https://www.Github.com/XTLS/Xray-core/issues/2850)) | WireGuard outbound with `detour` / `dialerProxy` through VLESS/VMess-over-WS. Users report it as slow and fragile. sing-box moved WireGuard to "endpoints" in 1.13. | Full proxy cores are heavy and license-awkward (sing-box is GPL-3.0). A dedicated transport is simpler. |
| [AmneziaVPN](https://docs.amnezia.org/documentation/protocols-info) | OpenVPN over Cloak / Shadowsocks. 5.x reportedly dropped them as separate containers and runs them through its Xray core. | Same idea with other obfuscators. |
| IPsec | No WebSocket implementation found. The standard for TCP is [RFC 9329](https://www.rfc-editor.org/rfc/rfc9329.html) (obsoletes 8229). strongSwan [#2189](https://wiki.strongswan.org/issues/2189) is still open, and no 6.0.x release note mentions it. | IKEv2 has to go through a local UDP forwarder (section 4.3). Native IKE-over-TCP isn't available in charon. |
| OpenVPN `socks-proxy` | OpenVPN 2 has SOCKS5 UDP ASSOCIATE code (`socks.c`), but reports conflict on whether UDP works ([ticket 577](https://community.openvpn.net/openvpn/ticket/577)). | Don't depend on it. Rewrite `remote` to a local forwarder instead (section 4.2). |

### wstunnel wire protocol (v7+, read from `wstunnel/src/tunnel/transport/{websocket,jwt}.rs`)

- Upgrade request: `GET /<prefix>/events`. `prefix` defaults to `v1`; with `--restrict-http-upgrade-path-prefix` it is the shared secret.
- Destination: `Sec-WebSocket-Protocol: v1, authorization.bearer.<JWT>`. JWT claims `{id: uuid, p: LocalProtocol, r: host, rp: port}`, HS256. The client signs with a random per-process key and the server decodes with `insecure_decode`, so the JWT only carries the destination and is not a credential.
- Optional `Authorization: Basic` (`--http-upgrade-credentials`) and custom headers. Server restrictions: `--restrict-to host:port` or a YAML `--restrict-config`.
- Data: binary frames; for UDP, presumably one datagram per frame (**verify in `io.rs`**). Ping every 30 s. Server UDP idle timeout is set by the client (`timeout_sec=0` disables it).
- **To confirm before coding:** the serde JSON of `LocalProtocol` (`p`) for `Udp{timeout}` and `Tcp{proxy_protocol}`. Also confirm the protocol is the same in the current release; v7 was a rewrite and the protocol may change again, which is why the interop test in T1 matters.
- CDN: WebSocket goes through Cloudflare. HTTP/2 does not, because the CDN buffers the request. With an SNI override, the Host header must match.

## 2. Decisions proposed

1. **Speak the wstunnel protocol, in Go, inside `libgojni.so`.** Don't bundle the Rust binary (a second toolchain, another ~MB per ABI, a separate process). `github.com/coder/websocket` (ISC) is already in our module graph through Tailscale, so the size cost is small. Users run a stock `wstunnel server`. Our own path prefix is its secret.
2. **One generic loopback forwarder**, not per-engine socket hooks. The transport listens on `127.0.0.1:<random>` (UDP and/or TCP) and relays to the WebSocket. The inner engine's endpoint is rewritten to that address. This works the same for WireGuard, IKEv2 and OpenVPN with no engine-internal changes. (WireGuard can get a direct `conn.Bind` later as an optimisation, T5.)
3. **The transport is a property of the profile** (`Profile.transport: Transport?`), not a separate chained profile. It is simpler for the wizard, the provisioning file, failover and export. Group failover gives "plain first, WebSocket as fallback" by putting the same server twice in a group, once with a transport.
4. **The outer WebSocket socket is protected** (`VpnService.protect`), the same as engine sockets. It works under the kill switch and lockdown, and the loopback hop never touches the tun.
5. **The WebSocket server name is resolved in Kotlin** with `DnsResolver` on `ConnectivityNetworkMonitor.underlying()` (as `BlockingTun` does). Go gets an IP plus SNI/Host, so Go's resolver can't leak into the tun or the sink DNS.

## 3. Model and formats

```kotlin
// core/model
@Serializable
sealed interface Transport {
    @Serializable @SerialName("websocket")
    data class WebSocket(
        val url: String,                 // wss://host[:port][/prefix]; prefix = upgrade path secret
        val target: String? = null,      // host:port the server dials; null = the inner profile's endpoint
        val mode: Mode = Mode.AUTO,      // AUTO (by engine), UDP, TCP
        val sni: String? = null,         // TLS SNI override (CDN fronting); Host header follows
        val headers: Map<String, String> = emptyMap(),
        val credentialsRef: SecretRef? = null,  // basic auth user:pass, in SecretStore
        val prefixRef: SecretRef? = null,       // if the prefix is a secret, keep it out of `url`
        val serverCertPin: String? = null,      // reuse ServerCertPin (sha256 of SPKI), as SSL VPN
        val pingSec: Int = 30,
    ) : Transport
}
```

- Room: a JSON column `transport` on profiles (migration v8). `ProfileFormats`/native exports (`.conf`, `.ovpn`, `.sswan`) can't carry it: export warns, `.vpnconf.json` carries it.
- Provisioning file: a `transport` object on any profile. Schema in `config/format/schema/`, parsed in `ProvisioningParser`, written by `ProvisioningWriter`, round-trip test. `prefix`/`credentials` go to SecretStore like other secrets.
- Managed: comes in through `provisioning_payload` (no new keys). Maybe add `allowed_transports` later.
- `target` default: WireGuard → the peer's `endpoint`; IKEv2 → `server:4500`; OpenVPN → the first `remote`. A typical wstunnel server runs next to the VPN server, so `target` will often be `127.0.0.1:51820`.

## 4. Per engine

### 4.1 WireGuard (best fit)
- UDP mode. Peer endpoint rewritten to `127.0.0.1:P` in the UAPI settings string. wireguard-go's roaming only ever sees the forwarder's address.
- One WebSocket per local source port (wstunnel's `udp://` semantics). The server-side `timeout_sec=0` and our keepalive keep it open. If the WebSocket drops, the forwarder redials and WireGuard rehandshakes. The endpoint stays the same.
- Health: the handshake-age check still works. Lower the default MTU when a transport is set (1280 unless the profile sets one; the guides use 1280–1400) and test the actual effect, because the outer hop is TCP and the loopback leg has no fragmentation.
- TCP-over-TCP: inner TCP inside outer TCP slows down under loss ("TCP meltdown"). This is acceptable as a fallback. Document it.

### 4.2 OpenVPN
- If the inner profile is `proto tcp`: TCP mode. The forwarder accepts one TCP connection per `remote` attempt and opens one WebSocket for it (Windscribe's model). OpenVPN's own TCP reconnect logic just works.
- If `proto udp`: UDP mode as for WireGuard.
- `OpenVpnEngine` rewrites the config text it pipes to stdin: drop `remote`/`<connection>` blocks and `remote-random`, then add `remote 127.0.0.1 P <proto>`. Keep `verify-x509-name`/`remote-cert-tls` (they check the certificate, not the address). Multiple remotes: phase 1 uses the first (or `target`). Later, one forwarder per remote.
- Don't use `socks-proxy`/`http-proxy` (UDP via SOCKS is unclear, see section 1).

### 4.3 IKEv2 / IPsec
- UDP mode, target `server:4500`. Set `connection.server = 127.0.0.1`, `connection.port = P`, and `connection.remote_id` = the original server name when the profile leaves it empty. Otherwise charon would expect the ID `127.0.0.1` and certificate checks would fail.
- `android_service.c` already sets `.force_encap = TRUE`, so ESP is UDP-encapsulated on the same flow and ESP and IKE share the one forwarded port. **Verify** that charon uses the non-ESP marker (NAT-T framing) from the first packet when the remote port isn't 500. If not, add a `connection.natt_port` setting to our modified bridge, or forward 500 and 4500 separately.
- Disable MOBIKE when a transport is set (address updates can't pass through a forwarder, and the WebSocket already survives network changes by redialing).
- Native RFC 9329 (IKE over TCP) only when strongSwan ships it, and it's not WebSocket anyway.

### 4.4 Not in scope at first
- SSL VPN: OpenConnect is already HTTPS. If needed later, a TCP-mode forwarder plus `openconnect_set_http_proxy`/SNI handling.
- NetBird/Tailscale: they have their own relays (DERP/WebSocket relays), so don't add a transport.

## 5. Architecture

```
inner engine ──udp/tcp──▶ 127.0.0.1:P (Go forwarder) ──wss (protected socket)──▶ wstunnel server ──▶ VPN server
```

- **Go** (`tunnel/golib/src/main/go/wsbridge*.go`, exported via JNI glue like `wireguard_jni.c`, or a small gobind package):
  `wsStart(config json, protectCb) → handle, localPort`, `wsStop(handle)`, `wsStats(handle)`.
  `net.Dialer{Control}` calls back into Java `protect(fd)` before connect. TLS uses Go `crypto/tls` (system roots from a PEM bundle as for SSL VPN, or the pin). Option later: uTLS for a browser-like ClientHello (fingerprinting).
- **Kotlin** (`tunnel/api`: `TransportRunner` interface, `EndpointRewrite`. Implementation in `tunnel/transport`, which depends on `tunnel/golib`):
  `AppVpnService`/`DefaultConnectionManager` start the transport before `engine.start()`, rewrite the profile's endpoint (a pure function per protocol, unit-tested), and stop the transport after the engine. A transport failure fails the attempt with a clear reason ("WebSocket: HTTP 403 at upgrade", "TLS: pin mismatch"), which feeds failover and `ConnectionLog`.
- Stats: bytes and reconnects per transport. Optionally show "via WebSocket" in Home's `HealthBox` and in diagnostics (`Redactor` must strip the prefix and credentials).
- Packet filter / kill switch: unaffected. The loopback leg never enters the tun. The protected WebSocket socket bypasses it the same way engine sockets do.

## 6. Phases

- **T0 Spike (1–2 days):** a wstunnel server on a Linux VPS or in Docker next to a WireGuard server. Hard-code a Go forwarder plus a WireGuard profile with endpoint `127.0.0.1`, and check the handshake on the API 34 emulator. Pin down the `LocalProtocol` JSON and the UDP framing against the real server.
- **T1 Go transport:** `wsbridge` with UDP and TCP modes, protect callback, TLS + pin + SNI/Host, basic auth, prefix, ping, redial with backoff. A Go interop test that starts the pinned `wstunnel` release binary (fetched like the other `FetchSourceArchive` downloads, test only, never shipped) and echoes UDP/TCP.
- **T2 Model + engines:** `Transport` model, Room v8, endpoint rewrites (WireGuard, OpenVPN, IKEv2) with unit tests, `TransportRunner` wiring, error reasons, connection history events.
- **T3 Formats + UI:** provisioning schema/parser/writer, encrypted export, wizard "Advanced → Carry over WebSocket" (URL, target, SNI, credentials, pin), Home badge, docs (`docs/profiles.md`, `docs/provisioning-file.md`, server setup snippet), `THIRD_PARTY_NOTICES.md` (coder/websocket ISC, if not listed yet).
- **T4 Device tests:** phone + emulator: WireGuard / OpenVPN TCP / OpenVPN UDP / IKEv2 over wss, behind Cloudflare, under the kill switch and lockdown, Wi-Fi ↔ LTE handover (redial), group failover plain → WebSocket, no secrets in logcat/diagnostics, throughput versus plain.
- **T5 Later:** a direct wireguard-go `conn.Bind` over WebSocket (no loopback hop), uTLS fingerprints, HTTP/2 transport (not through Cloudflare), maybe other transports behind the same `Transport` interface (Mullvad-style UDP-over-TCP, QUIC/MASQUE, Xray VLESS-WS: Xray is MPL-2.0; avoid sing-box, which is GPL-3.0, given the GPL-2.0-only OpenVPN part).

## 7. Later: real VPN-in-VPN chaining

The same seam generalises. The forwarder's outbound dialer is pluggable: `direct` (protected socket), `websocket`, or **another VPN running in userspace**. For example, an outer WireGuard through wireguard-go's `tun/netstack` gives a Go `Dial` function. The inner engine still talks to `127.0.0.1:P`, and the forwarder dials the inner server through the outer tunnel. This gives a double-hop (WireGuard → IKEv2, WireGuard → OpenVPN) without two tuns, and nests: inner → outer WireGuard → WebSocket. Only Go-based outers qualify (WireGuard, and possibly NetBird/Tailscale through their netstack), because charon and OpenVPN can't act as a userspace dialer. Model: `Transport.ViaProfile(profileId)`. Design it after T4.

## 8. Risks / open questions

- wstunnel's protocol isn't specified, only implemented. Pin a tested server version in the docs and keep the interop test.
- Speed: TLS + WebSocket + TCP-over-TCP. Windscribe and Mullvad both present this as a fallback. Measure in T4.
- Exact charon behaviour with a non-500 remote port (4.3).
- Admins must run the server (wstunnel). OPNsense has no package, so document Docker/systemd and a Cloudflare setup.
- Battery: a WebSocket ping every 30 s plus the WireGuard keepalive. Use one keepalive where possible.
