# Deploying the WebSocket relay behind a reverse proxy

The WebSocket relay carries a VPN connection (WireGuard, OpenVPN or IKEv2) inside ordinary HTTPS,
for networks that only let web traffic through. On the server side, a
[wstunnel](https://github.com/erebe/wstunnel) server unwraps it. Your reverse proxy (Caddy,
nginx, ...) handles HTTPS with its valid certificate, so the phone needs no certificate pin.

Tested end to end: IKEv2 through HAProxy on a router to wstunnel in Docker connects, keeps its keepalives and rekeys; see [Problems met in a real setup](#problems-met-in-a-real-setup). Use the relay as a fallback: put the direct profile first
in a failover group and the relayed one after it.

## Recovering after a relay restart

When a WebSocket closes unexpectedly, Pathfinder shows **Reconnecting** and keeps the VPN
routes in place while it retries. It starts a new session through a fresh WebSocket. IKEv2
renegotiates its IPsec session, OpenVPN reconnects over TCP or UDP, and WireGuard starts
with a fresh peer handshake. WireGuard and IKEv2 use UDP between the engine and the relay.

Before showing **Connected**, Pathfinder waits for Android to apply the routes, runs the
configured health check and requires traffic back through the new VPN tunnel. It sends a
small DNS query and a ping to a DNS server routed through the tunnel. Ordinary return traffic
also counts. On an idle network with no routed DNS server, or one that answers neither,
configure a health check for a reachable service inside the VPN. WebSocket pings alone cannot satisfy this check.

Pathfinder retries the same profile first. Failover and scheduled switches can use other
WebSocket profiles in the group, including ones using a different VPN protocol. Direct
profiles are skipped during recovery, but not before a relay has connected. A group configured to stop on failure still stops
retrying and keeps traffic blocked.

## How it works

```
 PHONE                                        SERVER (Docker host)
┌───────────────────────────────┐            ┌────────────────────────────────────────────┐
│ any app                       │            │ reverse proxy :443                         │
│   │ IP packet                 │            │   │ TLS ends here; checks path, auth, cert  │
│   ▼                           │            │   ▼ plain WebSocket (http://…:8080)         │
│ Android tun ─▶ WireGuard      │            │ wstunnel                                   │
│   │ encrypted UDP             │            │   │ checks prefix and target, unwraps       │
│   ▼                           │  HTTPS     │   ▼ UDP datagram to wireguard:51820         │
│ relay on 127.0.0.1 ───────────┼──(TCP 443)─▶ WireGuard server                          │
│   wraps each datagram in a    │            │   │ decrypts the original IP packet          │
│   WebSocket message           │            │   ▼ NAT                                     │
└───────────────────────────────┘            │ internet / your LAN                        │
                                             └────────────────────────────────────────────┘
```

Step by step, for one packet from an app on the phone:

1. **Android tun.** The phone routes the app's IP packet into the VPN interface. WireGuard
   encrypts it into a UDP datagram for its server.
2. **Relay in the app.** With the relay on, the app points WireGuard at `127.0.0.1:<port>`
   instead of the real server. The relay there puts each datagram into one WebSocket binary
   message. It sends the message over TLS to `vpn.example.com:443`, on the phone's real network
   (Wi-Fi or mobile data), not into the VPN. Its first request, `GET /<prefix>/events`, names the
   target (`wireguard:51820`, UDP) in a token.
   It also looks `vpn.example.com` up on that network, again before every connection: what the
   VPN's own DNS says (an inside address, with split-horizon DNS) never matters, and after a move
   from Wi-Fi to mobile data the relay dials the new answer (it asks again for up to 5 s while
   the new network's DNS isn't ready). On mobile data the name needs a public DNS record.
3. **The network in between** sees one HTTPS connection to `vpn.example.com`. Its contents are
   encrypted twice: by TLS, and inside that by WireGuard.
4. **Reverse proxy.** It ends TLS with its valid certificate, checks what you configured (path,
   basic auth, client certificate) and forwards the WebSocket, unencrypted, to wstunnel on the
   same host.
5. **wstunnel** checks the path prefix (its password) and that the requested target is in
   `--restrict-to`. It then sends each message's payload as a UDP datagram to the WireGuard
   container.
6. **WireGuard server** decrypts, gets the app's original packet back and sends it on to the
   internet or your LAN through NAT.

Replies take the same path backwards. Layers on the wire, outside in:

```
TCP 443 ▸ TLS (proxy's certificate) ▸ WebSocket message ▸ WireGuard (UDP payload, encrypted) ▸ the app's IP packet
```

What each party sees:

| Who | Sees |
|---|---|
| The local network or firewall | HTTPS to `vpn.example.com`, its size and timing. |
| Reverse proxy | The path, headers, credentials and client certificate; the content is still WireGuard-encrypted. |
| wstunnel | The target and the encrypted datagrams. |
| WireGuard server | The app's traffic, as with a direct connection. |

Because the WebSocket runs over TCP, a TCP connection inside the VPN runs over TCP twice. On lossy
networks that is slower than WireGuard's own UDP, which is why the relay is best as a fallback.

**MTU.** The app sets the VPN interface's MTU: what the server pushes (OpenVPN), else the profile's
`MTU` (`network.mtu` in a provisioning file), else the engine's default (IKEv2 1400, WireGuard
1280). The relay needs no lower value:

- Phone to proxy, the packets travel inside a TCP stream, which TCP cuts into segments of its own
  size: nothing is fragmented there, and each VPN packet arrives whole as one WebSocket message
  (up to 64 KiB).
- Only the hop from wstunnel to the VPN server is UDP again. At IKEv2's 1400, an ESP packet with
  AES-CBC and SHA-256 is about 1476 bytes with its UDP and IP headers, under the usual 1500 (and
  PPPoE's 1492). WireGuard at 1280 is 1340.
- Lower the profile's MTU only if that hop runs over a smaller link (another tunnel). A packet
  from the server that is too big is fragmented on that hop and reassembled by wstunnel's host
  before it enters the WebSocket. For a path that silently loses big packets, the app's
  [packet size check](settings.md#packet-size) lowers the TCP segment size by itself.

## Option A: Docker Compose (WireGuard + wstunnel)

On a Linux host with Docker, in a new folder:

`.env`, with a long random prefix (`openssl rand -hex 24`), which works as a password:

```sh
WSTUNNEL_PREFIX=3f9c0e…
```

`docker-compose.yml`:

```yaml
services:
  wireguard:
    image: lscr.io/linuxserver/wireguard:latest
    cap_add:
      - NET_ADMIN
    environment:
      - PUID=1000
      - PGID=1000
      - TZ=Etc/UTC
      - SERVERURL=vpn.example.com   # written into the phone's config
      - SERVERPORT=51820
      - PEERS=phone                 # one config per name, comma-separated
      - INTERNAL_SUBNET=10.13.13.0
    volumes:
      - ./wireguard:/config
    sysctls:
      - net.ipv4.conf.all.src_valid_mark=1
    # Uncomment to also allow direct connections (the faster first profile of a failover group):
    # ports:
    #   - "51820:51820/udp"
    restart: unless-stopped

  wstunnel:
    image: ghcr.io/erebe/wstunnel:latest
    command: ["/home/app/wstunnel", "server", "ws://0.0.0.0:8080", "--websocket-mask-frame", "--restrict-to", "wireguard:51820"]
    environment:
      - WSTUNNEL_RESTRICT_HTTP_UPGRADE_PATH_PREFIX=${WSTUNNEL_PREFIX}
    ports:
      - "127.0.0.1:8080:8080"       # only the reverse proxy on this host can reach it
    depends_on:
      - wireguard
    restart: unless-stopped
```

```sh
docker compose up -d
docker compose logs wstunnel      # should show it listening on 0.0.0.0:8080
```

- WireGuard isn't published to the internet: only wstunnel reaches it, over the Compose network,
  by its service name `wireguard`.
- wstunnel listens without TLS and only on `127.0.0.1`. HTTPS is the proxy's job.
- The phone's WireGuard config and QR code are in `./wireguard/peer_phone/`. Import them in the
  app (**+** → WireGuard → QR code or file).
- If your reverse proxy runs in Docker too, drop the `ports:` of `wstunnel`. Put `wstunnel` on the
  proxy's network instead, and point the proxy at `http://wstunnel:8080`.

### Variant: the VPN server is elsewhere (a router, OPNsense, ...)

Run only wstunnel and point it at the existing server's LAN address:

```yaml
services:
  wstunnel:
    image: ghcr.io/erebe/wstunnel:latest
    command: ["/home/app/wstunnel", "server", "ws://0.0.0.0:8080", "--websocket-mask-frame", "--restrict-to", "192.168.1.1:51820"]
    environment:
      - WSTUNNEL_RESTRICT_HTTP_UPGRADE_PATH_PREFIX=${WSTUNNEL_PREFIX}
    ports:
      - "127.0.0.1:8080:8080"
    restart: unless-stopped
```

The flow is the same, except wstunnel sends the UDP over your LAN, from the Docker host's
address. The router must accept WireGuard from that address on its LAN interface. In the app, set
the target to `192.168.1.1:51820`, and keep using the WireGuard profile you already have.

## Option B: wstunnel without Docker

Use wstunnel v7 or later, next to an existing VPN server:

```sh
wstunnel server ws://127.0.0.1:8080 --websocket-mask-frame \
  --restrict-http-upgrade-path-prefix 3f9c0e… \
  --restrict-to 127.0.0.1:51820
```

`--websocket-mask-frame` makes wstunnel unmask the app's frames. The app masks them as the
WebSocket standard asks; wstunnel's own client doesn't, so by default its server forwards them
as they arrive and the VPN server receives scrambled data. If you can't change the server, turn
on **Unmasked frames** in the app instead (see [The app](#the-app)).
Add one `--restrict-to` per VPN server it may reach, for example `127.0.0.1:1194` for OpenVPN or
`127.0.0.1:4500` for IKEv2. As a systemd service:

```ini
# /etc/systemd/system/wstunnel.service
[Unit]
After=network-online.target

[Service]
ExecStart=/usr/local/bin/wstunnel server ws://127.0.0.1:8080 --websocket-mask-frame --restrict-http-upgrade-path-prefix 3f9c0e… --restrict-to 127.0.0.1:51820
Restart=always
DynamicUser=yes

[Install]
WantedBy=multi-user.target
```

## Reverse proxy

What the proxy must do:

- Forward the path unchanged. wstunnel checks the prefix in `/<prefix>/events`, so a proxy that
  strips it causes a 404.
- Pass the WebSocket upgrade, including the `Sec-WebSocket-Protocol` header, which carries
  wstunnel's token. Caddy and nginx pass it by default; in Nginx Proxy Manager, turn on
  **Websockets Support**.
- Keep idle connections open longer than the app's ping interval (30 s by default; the app pings
  only after that long without data or a ping from the server, and wstunnel pings every 30 s by
  default, so the phone itself sends none). nginx closes
  them after 60 s unless you raise it.

### Caddy

```caddy
vpn.example.com {
    @relay path /3f9c0e…/*
    handle @relay {
        # Optional second factor, see "Authentication" below
        basic_auth {
            phone $2a$14$...   # caddy hash-password
        }
        reverse_proxy 127.0.0.1:8080
    }
    respond 404
}
```

### nginx

```nginx
location /3f9c0e…/ {
    # Optional second factor, see "Authentication" below
    auth_basic "relay";
    auth_basic_user_file /etc/nginx/relay.htpasswd;

    proxy_pass http://127.0.0.1:8080;      # no URI part: the path is kept
    proxy_http_version 1.1;
    proxy_set_header Upgrade $http_upgrade;
    proxy_set_header Connection "upgrade";
    proxy_set_header Host $host;
    proxy_buffering off;
    proxy_read_timeout 1h;
    proxy_send_timeout 1h;
}
```

If the proxy is behind Cloudflare, enable WebSockets there. Cloudflare closes WebSockets that stay
idle for 100 s, which the default 30 s ping already prevents.

## The app

On Home, tap **⋮** on the WireGuard profile, then **WebSocket relay**. For a profile your
organization manages, the dialog is read-only and the relay comes from the provisioning file.

| Field | Value |
|---|---|
| Server URL | `wss://vpn.example.com/3f9c0e…` (the prefix is the path) |
| Target | The VPN server as wstunnel sees it: `wireguard:51820` with Docker (option A), `127.0.0.1:51820` on the host (option B). |
| TLS name, server key pin | Leave them empty: the proxy's certificate is valid. |
| User name, password | The proxy's basic auth, if you set one up. |
| Client certificate | Automatic. Tap **Choose certificate** once if the proxy asks for one (see [Client certificates](#client-certificates)). |
| Unmasked frames | Off when wstunnel runs with `--websocket-mask-frame`. On when it doesn't: the app then masks with an all-zero key, which leaves the data readable for wstunnel and is still a valid frame for proxies. Masking only protects plain-HTTP caches; the relay runs over TLS. |

Tap **Test**. "Accepted" means the proxy, the prefix and the authentication are right. For UDP the
test can't tell whether the VPN server itself answers. The row then reads "via WebSocket".

The same settings in a [provisioning file](provisioning-file.md#networktransport-through-a-websocket-relay):

```json
"network": {
  "transport": {
    "type": "websocket",
    "url": "wss://vpn.example.com/3f9c0e…",
    "target": "wireguard:51820",
    "username": "phone",
    "password": "…"
  }
}
```

## Authentication

Pick one or combine them, all checked at the proxy:

- **Client certificate** (mutual TLS): the strongest, see below.
- **Basic auth**: the app sends the user name and password on every connection and keeps them in
  secure storage.
- **A secret header**, for example `X-Relay-Key: …`, or Cloudflare Access service tokens
  (`CF-Access-Client-Id`, `CF-Access-Client-Secret`). Headers are stored with the profile in plain
  text and included when you export it, so basic auth is safer.

The path prefix alone also keeps others out, as long as it stays secret.

### Client certificates

The certificate comes from the phone's credential store (Settings → Security → Encryption &
credentials → Install a certificate → VPN & app user certificate, or pushed by the MDM). The key
never leaves the phone's keystore. When the proxy asks for one:

- **No certificate chosen in the relay dialog:** the app first connects without one, which is
  enough when the proxy makes it optional. If the proxy then refuses, the app retries with a
  certificate it may use that was issued by a CA the proxy lists, and keeps sending it for the
  rest of the session.
- **Certificate chosen:** it is sent from the first connection; if the proxy doesn't accept it,
  the app tries its other usable certificates.

### Optional client certificates (HAProxy)

Some proxies make the certificate optional for the whole server and enforce it per site, as in
HAProxy with `verify optional`. A certificate that is sent must still verify, or HAProxy refuses
the connection. Leave the relay's certificate on **Automatic** if the relay's site doesn't need
one:

```haproxy
frontend https
    bind :443 ssl crt /etc/haproxy/certs/ ca-file /etc/haproxy/clients-ca.pem verify optional
    # Sites that need a certificate check it; the relay's doesn't:
    http-request deny if { req.hdr(host) -i private.example.com } !{ ssl_c_used }
    use_backend wstunnel if { req.hdr(host) -i vpn.example.com } { path_beg /3f9c0e…/ }

backend wstunnel
    timeout tunnel 1h
    server wstunnel 127.0.0.1:8080
```

If the relay's site needs a certificate too, add `http-request deny if !{ ssl_c_used }` for it:
the app then retries with one.

Android lets an app use a certificate only after the user picks it once (**Choose certificate**
in the relay dialog, which also works for managed profiles) or the device admin grants it to the
app. Certificates the app already uses for OpenVPN or IKEv2 profiles count too.

Caddy:

```caddy
vpn.example.com {
    tls {
        client_auth {
            mode require_and_verify
            trust_pool file /etc/caddy/relay-clients-ca.pem
        }
    }
    @relay path /3f9c0e…/*
    reverse_proxy @relay 127.0.0.1:8080
    respond 404
}
```

nginx (in the `server` block, so the certificate is asked for during the handshake):

```nginx
ssl_client_certificate /etc/nginx/relay-clients-ca.pem;
ssl_verify_client on;
```

The proxy must ask during the handshake. A certificate asked for later, only for one path (TLS
renegotiation or post-handshake authentication), isn't supported. If the proxy's CA list is
empty, the app offers its first usable certificate. The app retries with a certificate after any
refusal once the proxy has asked for one. The error blames the certificate only for a TLS refusal
or nginx's 495/496; otherwise it shows the server's answer and adds the certificate as a hint.

With an MDM, set the relay's `clientCertAlias` in the provisioning file, install the certificate
with the MDM and grant it to the app.

## Troubleshooting

| Symptom | Cause |
|---|---|
| HTTP 400 | wstunnel's answer to every refusal: wrong prefix in the URL, the proxy strips or rewrites the path, or the target isn't in `--restrict-to`. `docker compose logs wstunnel` shows "Tunnel accepted" when both are right. |
| 404 | Wrong path at the proxy. |
| 401 or 403 | Basic auth, a header check or an access rule at the proxy. |
| "asks for a client certificate and none … fits" | No certificate the app may use was issued by a CA the proxy accepts. Tap **Choose certificate**, or check `ssl_client_certificate` / `trust_pool`. |
| 502 | wstunnel isn't running, or the proxy can't reach it (`127.0.0.1:8080`, or `wstunnel:8080` on a shared Docker network). |
| Drops every 60 s | The proxy's read timeout (nginx default). Raise it. |
| Test accepted, VPN never connects | wstunnel logs "Tunnel accepted", but the VPN server doesn't answer. First check that wstunnel runs with `--websocket-mask-frame`, or turn on **Unmasked frames**: otherwise the packets reach the VPN server scrambled. Then: the packets now come from the wstunnel host (with Docker, its address after NAT), not the phone: the firewall must let them reach the VPN server, and the server must accept clients from that address. For IKEv2 (target port 4500) check the IPsec connection's local and remote addresses and its log, and set the profile's server identity: through the relay the app sees the server as `127.0.0.1`. |
| Connects, but no internet | WireGuard's NAT on the server: check `docker compose logs wireguard`. |

To test from a computer:

```sh
wstunnel client -L udp://51820:wireguard:51820 \
  --http-upgrade-path-prefix 3f9c0e… \
  --http-upgrade-credentials phone:password \
  wss://vpn.example.com
```

Then point a WireGuard client at `127.0.0.1:51820`.

## Problems met in a real setup

The first relay set up end to end ran through HAProxy on a router to wstunnel in Docker, carrying
an IKEv2 profile. In the order they showed up:

| Problem | What was seen | Fix |
|---|---|---|
| **WebSocket relay** missing from ⋮ | Managed profiles, a connected VPN or a policy that forbids changes hid the entry. | 1.15.0: always listed for WireGuard, OpenVPN and IKEv2; read-only with the reason. Managed profiles get the relay from the provisioning file (`network.transport`). |
| Refused by a proxy where the client certificate is optional | HAProxy `verify optional` asks every client. The app sent a certificate it could use for OpenVPN, HAProxy couldn't verify it and refused. | 1.15.2: with no certificate chosen, the app first connects without one and offers one only if the server then refuses. |
| "Asks for a client certificate" although none was needed | HAProxy always asks, so any refusal was blamed on the certificate. The real answer came from wstunnel. | 1.15.3: the error gives the HTTP answer and its usual cause; the certificate is only a hint. |
| HTTP 400 "Invalid request" from wstunnel | The relay URL had no path, so the app asked for `/v1/events` and wstunnel refused the prefix. | Put the prefix in the URL: `wss://host/<prefix>`. Check with `docker compose logs wstunnel` ("Tunnel accepted due to matched restriction"). |
| Target refused (also 400) | With an empty Target the app asks for the profile's server, port 4500 for IKEv2. A host name doesn't match an IP in `--restrict-to`. | Type the target exactly as in `--restrict-to`, e.g. `192.168.1.10:4500`. |
| `ws://` attempt timed out | The proxy only listens on 443. | Use `wss://`. |
| UDP tunnel closed after 10 s of silence | wstunnel's server default when the client sets no timeout; IKEv2 NAT-T keepalives come every 20 s. | 1.15.3: the app asks for its own idle timeout (3 minutes). |
| Tunnel accepted, IKEv2 never answered | The firewall passed the packets, the IPsec log stayed empty. A capture showed the same 4 bytes repeating where IKE has zeros: the data was still masked. wstunnel unmasks only with `--websocket-mask-frame` (its own client doesn't mask). | Add `--websocket-mask-frame` to the server, or (1.15.4) turn on **Unmasked frames** in the app. |
| IKEv2 ports | Should the IPsec connection use 4500 instead of 500? | No: the server listens on both; through the relay the app sends from the NAT-T port to 4500 with the non-ESP marker. Keep the defaults. |
| IKEv2 source address | Clients now come from the Docker host (its address after Docker's NAT), not the phone's network. | Allow that address in the IPsec connection's remote addresses and the firewall, and make sure IPsec listens on that interface. |
| IKEv2 server identity | Through the relay the app sees the server as `127.0.0.1`. | Set the profile's server identity (remote ID) to the name in the server's certificate. |

What helped most:

- **wstunnel's log** tells whether the prefix and the target were accepted ("Tunnel accepted …",
  "Opening UDP connection to …").
- **The firewall's live log** on the VPN server's port shows whether wstunnel's packets get there.
- **A packet capture** (`tcpdump -i <interface> -w relay.pcap port 4500 or port 8080`) shows what
  wstunnel actually sends. An IKE packet on 4500 starts with `00 00 00 00`; four bytes repeating
  there, and wherever the packet holds zeros, mean masked data.
- **The app's log** (`adb logcat -s WebSocket ConnectionLog charon`): "udp relay on … to …" when
  the relay starts, then the engine's own messages (charon's retransmits mean no answer came back).
