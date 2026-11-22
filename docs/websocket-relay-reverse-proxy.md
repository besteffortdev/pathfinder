# WebSocket relay behind a reverse proxy

Run the [wstunnel](https://github.com/erebe/wstunnel) server without TLS on localhost and let your
reverse proxy (Caddy, nginx, ...) terminate HTTPS with its valid certificate. The phone then needs
no certificate pin.

```
phone ──wss://vpn.example.com/s3cret-prefix──▶ reverse proxy (TLS, valid cert)
                                                 │ ws://127.0.0.1:8080
                                                 ▼
                                               wstunnel server ──▶ 127.0.0.1:51820 (WireGuard)
                                                                    127.0.0.1:1194  (OpenVPN)
                                                                    127.0.0.1:4500  (IKEv2)
```

Not yet tested against a real server. Use it as a fallback: put the direct profile first in a
failover group and the relayed one after it.

## 1. wstunnel server

Use wstunnel v7 or later. The path prefix works as a password: pick a long random one.

```sh
wstunnel server ws://127.0.0.1:8080 \
  --restrict-http-upgrade-path-prefix s3cret-prefix \
  --restrict-to 127.0.0.1:51820
```

Add one `--restrict-to` per VPN server it may reach, for example `127.0.0.1:1194` for OpenVPN or
`127.0.0.1:4500` for IKEv2. As a systemd service:

```ini
# /etc/systemd/system/wstunnel.service
[Unit]
After=network-online.target

[Service]
ExecStart=/usr/local/bin/wstunnel server ws://127.0.0.1:8080 --restrict-http-upgrade-path-prefix s3cret-prefix --restrict-to 127.0.0.1:51820
Restart=always
DynamicUser=yes

[Install]
WantedBy=multi-user.target
```

## 2. Reverse proxy

What the proxy must do:

- Forward the path unchanged. wstunnel checks the prefix in `/s3cret-prefix/events`, so a proxy
  that strips it causes a 404.
- Pass the WebSocket upgrade, including the `Sec-WebSocket-Protocol` header, which carries
  wstunnel's token. Caddy and nginx pass it by default.
- Keep idle connections open longer than the app's ping interval (30 s by default). nginx closes
  them after 60 s unless you raise it.

### Caddy

Caddy handles WebSockets and certificates by itself.

```caddy
vpn.example.com {
    @relay path /s3cret-prefix/*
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
location /s3cret-prefix/ {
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

## 3. The app

On Home, tap **⋮** on a WireGuard, OpenVPN or IKEv2 profile, then **WebSocket relay**. This isn't
available for profiles your organization manages; set those through the provisioning file
instead.

| Field | Value |
|---|---|
| Server URL | `wss://vpn.example.com/s3cret-prefix` |
| Target | The VPN server as the wstunnel server sees it: `127.0.0.1:51820`. Leave it empty only if the profile's own server address is right from there. |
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
    "url": "wss://vpn.example.com/s3cret-prefix",
    "target": "127.0.0.1:51820",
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
credentials → Install a certificate → VPN & app user certificate, or pushed by the MDM). When the
proxy asks for one, the app picks automatically: first the certificate chosen in the relay
dialog, then any other certificate it may use, keeping only those issued by a CA the proxy lists.
The key never leaves the phone's keystore.

Android lets an app use a certificate only after the user picks it once (**Choose certificate**
in the relay dialog) or the device admin grants it to the app. Certificates the app already uses
for OpenVPN or IKEv2 profiles count too.

Caddy:

```caddy
vpn.example.com {
    tls {
        client_auth {
            mode require_and_verify
            trust_pool file /etc/caddy/relay-clients-ca.pem
        }
    }
    @relay path /s3cret-prefix/*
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
empty, the app offers its first usable certificate.

With an MDM, set the relay's `clientCertAlias` in the provisioning file, install the certificate
with the MDM and grant it to the app.

## Troubleshooting

| Symptom | Cause |
|---|---|
| 404 | Wrong prefix, or the proxy strips or rewrites the path. |
| 401 or 403 | Basic auth or a header check at the proxy. |
| "asks for a client certificate and none … fits" | No certificate the app may use was issued by a CA the proxy accepts. Tap **Choose certificate**, or check `ssl_client_certificate` / `trust_pool`. |
| 502 | wstunnel isn't running or isn't listening on `127.0.0.1:8080`. |
| Drops every 60 s | The proxy's read timeout (nginx default). Raise it. |
| Test accepted, VPN never connects | Wrong target, or the target isn't in `--restrict-to`. Check the wstunnel server log. |

To test from a computer:

```sh
wstunnel client -L udp://51820:127.0.0.1:51820 \
  --http-upgrade-path-prefix s3cret-prefix \
  --http-upgrade-credentials phone:password \
  wss://vpn.example.com
```

Then point a WireGuard client at `127.0.0.1:51820`.
