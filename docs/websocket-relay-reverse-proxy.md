# Deploying the WebSocket relay behind a reverse proxy

The WebSocket relay carries a VPN connection (WireGuard, OpenVPN or IKEv2) inside ordinary HTTPS,
for networks that only let web traffic through. On the server side, a
[wstunnel](https://github.com/erebe/wstunnel) server unwraps it. Your reverse proxy (Caddy,
nginx, ...) handles HTTPS with its valid certificate, so the phone needs no certificate pin.

Not yet tested against a real server. Use the relay as a fallback: put the direct profile first
in a failover group and the relayed one after it.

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
    command: ["/home/app/wstunnel", "server", "ws://0.0.0.0:8080", "--restrict-to", "wireguard:51820"]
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
    command: ["/home/app/wstunnel", "server", "ws://0.0.0.0:8080", "--restrict-to", "192.168.1.1:51820"]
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
wstunnel server ws://127.0.0.1:8080 \
  --restrict-http-upgrade-path-prefix 3f9c0e… \
  --restrict-to 127.0.0.1:51820
```

Add one `--restrict-to` per VPN server it may reach, for example `127.0.0.1:1194` for OpenVPN or
`127.0.0.1:4500` for IKEv2. As a systemd service:

```ini
# /etc/systemd/system/wstunnel.service
[Unit]
After=network-online.target

[Service]
ExecStart=/usr/local/bin/wstunnel server ws://127.0.0.1:8080 --restrict-http-upgrade-path-prefix 3f9c0e… --restrict-to 127.0.0.1:51820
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
- Keep idle connections open longer than the app's ping interval (30 s by default). nginx closes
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
| Test accepted, VPN never connects | wstunnel logs "Tunnel accepted", but the VPN server doesn't answer. The packets now come from the wstunnel host (with Docker, its address after NAT), not the phone: the firewall must let them reach the VPN server, and the server must accept clients from that address. For IKEv2 (target port 4500) check the IPsec connection's local and remote addresses and its log, and set the profile's server identity: through the relay the app sees the server as `127.0.0.1`. |
| Connects, but no internet | WireGuard's NAT on the server: check `docker compose logs wireguard`. |

To test from a computer:

```sh
wstunnel client -L udp://51820:wireguard:51820 \
  --http-upgrade-path-prefix 3f9c0e… \
  --http-upgrade-credentials phone:password \
  wss://vpn.example.com
```

Then point a WireGuard client at `127.0.0.1:51820`.
