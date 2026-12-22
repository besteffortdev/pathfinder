# Provisioning file reference

A provisioning file is a JSON document named `*.vpnconf.json`. The same document can be placed in
the provisioning folder ([Importing](importing.md#provisioning-folder)) or pushed by an MDM in
`provisioning_payload` ([Managed configuration](managed-configuration.md)).

- Formal definition: [`config/format/schema/vpn-provisioning.schema.json`](../config/format/schema/vpn-provisioning.schema.json)
- Full example, every key set: [`full-example.vpnconf.json`](full-example.vpnconf.json). Not in it: `sslvpn.pkcs12`/`pkcs12Password` (a real PKCS#12 file in Base64) and `zerotier.planet` (a real planet file in Base64).
- Shorter example: [`config/format/schema/example.vpnconf.json`](../config/format/schema/example.vpnconf.json)

## Envelope

```json
{
  "format": "vpn-provisioning",
  "version": 1,
  "encryption": { "alg": "none" },
  "payload": { }
}
```

With `"alg": "none"` the file holds clear-text keys; it is deleted after import by default. The
payload can instead be encrypted with a [password](#password-protection) or for your
[organization key](#organization-key).

## Password protection

A file can be encrypted with a password instead. The app asks for it in **Import a file** and on
the provisioning folder's approval card, and **Export to a file** can set one.

```json
{
  "format": "vpn-provisioning",
  "version": 1,
  "encryption": { "alg": "PBKDF2-SHA256-AES256GCM", "iterations": 600000, "salt": "<base64>", "nonce": "<base64>" },
  "payload": "<base64>"
}
```

- Key: PBKDF2-HMAC-SHA256 of the UTF-8 password with `salt` (16 bytes or more) and `iterations`
  (100,000 to 10,000,000; the app and the tool use 600,000), 256 bits.
- `payload`: AES-256-GCM over the payload JSON (UTF-8) with the 12-byte `nonce` and a 128-bit tag
  appended, in Base64.
- Additional authenticated data: `vpn-provisioning:1:PBKDF2-SHA256-AES256GCM:<iterations>:<salt as written>`.

The password protects the file, not the MDM channel: a folder file still waits for the user
(who types the password), so encrypted files suit people moving their own profiles more than
silent fleet provisioning. Use a long password; a short one can be guessed offline.

### The `vpnconf` tool

Build it with `./gradlew :tools:vpnconf:jar` (Java 17 or later), then:

```sh
java -jar tools/vpnconf/build/libs/vpnconf.jar encrypt office.vpnconf.json -o office-protected.vpnconf.json
java -jar vpnconf.jar check office-protected.vpnconf.json      # what the app would import, warnings, errors
java -jar vpnconf.jar decrypt office-protected.vpnconf.json -o clear.vpnconf.json
java -jar vpnconf.jar keygen --encryption -o org-key.pem       # organization key, also writes org-key.pub.pem
java -jar vpnconf.jar encrypt office.vpnconf.json --to org-key.pub.pem -o office-sealed.vpnconf.json
java -jar vpnconf.jar check office-sealed.vpnconf.json --key org-key.pem
java -jar vpnconf.jar keygen -o signing-key.pem                # also writes signing-key.pub.pem
java -jar vpnconf.jar sign office-protected.vpnconf.json --key signing-key.pem
java -jar vpnconf.jar verify office-protected.vpnconf.json --pubkey signing-key.pub.pem
```

It asks for passwords at the prompt, or takes `--password-env NAME` or `--password-file PATH` for
scripts. Sign after encrypting: the signature covers the file's exact bytes.

## Organization key

For fleets, encrypt files for a key the MDM delivers instead of a password. The devices then open
them without asking anything. Make an X25519 key pair once, put the private key in the managed key
`provisioning_decryption_key`, and encrypt each file for the public key:

```sh
openssl genpkey -algorithm X25519 -out org-key.pem              # or: vpnconf keygen --encryption
openssl pkey -in org-key.pem -pubout -out org-key.pub.pem
java -jar vpnconf.jar encrypt office.vpnconf.json --to org-key.pub.pem -o office-sealed.vpnconf.json
```

```json
{
  "format": "vpn-provisioning",
  "version": 1,
  "encryption": { "alg": "HPKE-X25519-SHA256-AES256GCM", "kid": "c07adf732f7f090b", "enc": "<base64>" },
  "payload": "<base64>"
}
```

- RFC 9180 HPKE, base mode: DHKEM(X25519, HKDF-SHA256), HKDF-SHA256, AES-256-GCM.
- `enc`: the 32-byte encapsulated key. `payload`: the ciphertext of the payload JSON (UTF-8), tag
  appended. Both Base64.
- `kid`: the first 8 bytes of SHA-256 of the raw 32-byte public key, in hex.
- HPKE `info`: `vpn-provisioning:1:HPKE-X25519-SHA256-AES256GCM:<kid>`; no additional data.

`provisioning_decryption_key` may hold several PEM blocks: while you rotate keys, list the new key
with the old one until every file uses the new one. A folder file encrypted for a key the device
doesn't have yet stays in the folder and is read again when the key arrives. Files encrypted for
another key are refused.

Anyone with the public key can make such a file, so encryption keeps the file's keys away from
other apps and people but doesn't prove who wrote it. Folder files still wait for the user's
approval unless they are also [signed](#signing).

### Requiring encryption

With the managed key `provisioning_require_encryption` on, folder files and files picked with
**Import a file** must be encrypted, for the organization key or with a password; clear-text files
are refused. The managed `provisioning_payload` is not affected.

## Signing

Files in the provisioning folder wait for the user to approve them, because any app can write to
`Documents/`. To have them apply on their own, set the managed key `provisioning_signing_key` to a
PEM public key and put a detached signature next to each file (`<file>.sig`). Unsigned files and
bad signatures are then refused and moved to `failed/`.

```sh
openssl ecparam -name prime256v1 -genkey -noout -out signing-key.pem   # keep it private
openssl ec -in signing-key.pem -pubout -out signing-public.pem         # paste into provisioning_signing_key
openssl dgst -sha256 -sign signing-key.pem -out office.vpnconf.json.sig office.vpnconf.json
```

EC P-256, RSA (SHA-256, PKCS#1 v1.5) and Ed25519 keys work; the `.sig` may be binary, as openssl
writes it, or Base64. Copy the `.sig` first, then the file. The signature covers the exact bytes, so
any change to the file needs a new one. Files picked with **Import a file** and the managed
`provisioning_payload` are not affected.

## Payload

| Field | Type | Meaning |
|---|---|---|
| `mode` | `"merge"` (default) or `"replace"` | `merge` adds and updates by `id`. `replace` also removes profiles and groups that earlier imports from the same source created and this file doesn't list. Profiles created on the device are never touched. |
| `profiles` | array | [Profiles](#profiles). |
| `failoverGroups` | array | [Failover groups](#failover-groups). |
| `firewallRules` | array | [Firewall rules](#firewall-rules). Replaces the rules earlier files imported; `[]` removes them, and leaving the field out keeps them. |
| `firewallDefault` | `"allow"` or `"block"` | What happens to traffic no rule matches. `block` lets only what an `allow` rule matches through (DNS lookups to the VPN's DNS servers and the app's own connections excepted). Sets the user's **Block everything else** switch; the managed `firewall_default` key wins. Leave it out to keep the user's choice. |
| `dnsFilter` | object | [Ad blocking](#dnsfilter). |
| `settings` | object | [Settings](#settings). |

## Profiles

Common fields:

| Field | Required | Meaning |
|---|---|---|
| `id` | yes | `A-Z a-z 0-9 . _ -`, up to 64 characters, not only dots. Importing again with the same id updates the profile. |
| `name` | yes | Shown in the app, up to 100 characters. Unique among profiles and failover groups, ignoring case: a later profile or group in the file with a name already used is left out, and so is one whose name a profile or group already on the device has (each reported, with a notification). |
| `protocol` | yes | `wireguard`, `openvpn`, `ikev2`, `sslvpn`, `netbird`, `tailscale` or `zerotier`. |
| `locked` | no, default `true` | The user can't delete the profile. |
| `network` | no | DNS, MTU and split tunnel, below. |

Then exactly one protocol section matching `protocol` (optional for `netbird` and `tailscale`, required for `zerotier`).

### `network`

```json
"network": {
  "dns": ["10.0.0.1"],
  "searchDomains": ["corp.example.com"],
  "mtu": 1420,
  "splitTunnel": {
    "appMode": "exclude",
    "packages": ["com.example.bank"],
    "includedRoutes": [],
    "excludedRoutes": ["192.168.0.0/16"],
    "allowLan": true
  }
}
```

`appMode` is `all`, `include_only` (only `packages` use the VPN) or `exclude` (`packages` bypass it).

#### `network.transport`: through a WebSocket relay

WireGuard, OpenVPN and IKEv2 profiles can reach their server through a WebSocket to a
[wstunnel](https://github.com/erebe/wstunnel) server (v7 or later), for networks that only let
web traffic through. The app keeps a relay on `127.0.0.1` and points the engine at it, and the
wstunnel server forwards to the target.

```json
"network": {
  "transport": {
    "type": "websocket",
    "url": "wss://relay.example.com/s3cret-prefix",
    "target": "127.0.0.1:51820",
    "mode": "auto",
    "sni": "cdn-front.example.com",
    "headers": { "X-Client": "pathfinder" },
    "serverCertPin": "pin-sha256:…",
    "pingSec": 30
  }
}
```

| Key | Meaning |
|---|---|
| `type` | `websocket` (the only one so far). |
| `url` | `ws://` or `wss://host[:port][/prefix]`. The path is the server's upgrade path prefix (`--restrict-http-upgrade-path-prefix`), which acts as its password; `v1` (wstunnel's default) when empty. |
| `target` | `host:port` the wstunnel server connects to, as seen from that server. Default: the profile's own server: the WireGuard peer's endpoint (one peer only), the `.ovpn`'s first `remote`, or the IKEv2 server's port 4500. |
| `mode` | Use `auto` or `udp` for WireGuard and IKEv2. OpenVPN accepts `udp`, `tcp`, or `auto` to follow the `.ovpn` protocol. A forced `tcp` value on a UDP-only profile is preserved on import and fails at connection time. |
| `sni` | TLS server name and `Host` header, when they differ from the URL's host (behind a CDN, both must name the CDN site). |
| `headers` | Extra HTTP headers on the upgrade request. |
| `serverCertPin` | `pin-sha256:<base64>` or `sha256:<hex>` of the server's public key. It replaces the certificate check; without it the server needs a certificate Android trusts. |
| `pingSec` | Seconds without data from the server before the app sends a WebSocket ping, 5–600 (default 30; Cloudflare closes idle WebSockets after 100 s). Data or pings from the server count, so with wstunnel (which pings every 30 s by default) the app sends none. |
| `username`, `password` | HTTP basic auth on the upgrade request (wstunnel's `--http-upgrade-credentials`), both or neither; kept in secure storage like other passwords. The user name can't contain `:`. |
| `clientCertAlias` | A client certificate in the Android credential store, sent from the first connection when the server asks for one (mutual TLS at a reverse proxy). Without it, the app first connects without a certificate (enough when the proxy makes it optional) and, if refused, picks one it may use that the server's CA list accepts. The device admin must grant it to the app, or the user picks it once on the phone. |
| `maskFrames` | `true` (default): frames are masked with a random key, as the WebSocket standard asks. `false`: an all-zero key, for a wstunnel server started without `--websocket-mask-frame` (it forwards frames without unmasking them, so the VPN server would receive scrambled data). |

Server side, for example next to a WireGuard server (behind a reverse proxy: see [WebSocket relay behind a reverse proxy](websocket-relay-reverse-proxy.md)):

```sh
wstunnel server --restrict-to 127.0.0.1:51820 --restrict-http-upgrade-path-prefix s3cret-prefix wss://[::]:443
```

Notes: the WebSocket is TCP, so a TCP connection inside the VPN runs over TCP twice and slows down
on lossy networks; use it as a fallback (a failover group with the direct profile first). OpenVPN's
`remote`, `<connection>`, `proto`, `port` and proxy options are replaced by the relay; IKEv2 runs
without MOBIKE and its identity check uses the server name (or `remoteId`).

### WireGuard

Either a whole wg-quick file in `wireguardConf`:

```json
{ "id": "wg-1", "name": "WG Montreal", "protocol": "wireguard",
  "wireguardConf": "[Interface]\nPrivateKey = …\nAddress = 10.8.0.2/32\n[Peer]\nPublicKey = …\nEndpoint = vpn1.example.com:51820\nAllowedIPs = 0.0.0.0/0, ::/0" }
```

or structured fields in `wireguard`:

| Field | Required | Meaning |
|---|---|---|
| `privateKey` | yes | Base64, 32 bytes. |
| `addresses` | yes | This device's tunnel addresses, CIDR. |
| `listenPort` | no | Local UDP port. |
| `peers[].publicKey` | yes | Base64, 32 bytes. |
| `peers[].endpoint` | yes | `host:port` or `[ipv6]:port`. |
| `peers[].allowedIps` | yes | CIDR list routed to this peer. |
| `peers[].presharedKey` | no | Base64, 32 bytes. |
| `peers[].persistentKeepalive` | no | Seconds; 25 is typical behind NAT. |

### OpenVPN

| Field | Required | Meaning |
|---|---|---|
| `openvpn.config` | yes | The full `.ovpn` text for a `tun` client, certificates and keys inline (`<ca>`, `<cert>`, `<key>`, `<tls-crypt>`, `<pkcs12>`…). File references are rejected. |
| `openvpn.username`, `openvpn.password` | together | For `auth-user-pass`. Without them, the user is asked. |
| `openvpn.keyChainAlias` | no | Client certificate installed in Android's credential store, instead of inline `<cert>`/`<key>`. |
| `openvpn.keyPassword` | no | Passphrase of an encrypted inline `<key>`. |

### IKEv2

| Field | Required | Meaning |
|---|---|---|
| `ikev2.server` | yes | Host name or IP. |
| `ikev2.port` | no, 500 | |
| `ikev2.remoteId`, `ikev2.localId` | no | IKE identities. |
| `ikev2.serverCa` | no | `{"type": "system"}` (default, includes installed CAs), `{"type": "pem", "pem": "-----BEGIN CERTIFICATE-----…"}`, or `{"type": "keychain", "keyChainAlias": "user:1a2b3c4d.0"}`. |
| `ikev2.auth.type` | yes | `psk`, `eap-mschapv2`, `eap-md5`, `eap-tls`, `certificate`, `certificate+eap`. |
| `ikev2.auth.psk` | for `psk` | |
| `ikev2.auth.username`, `password` | for the EAP types and `certificate+eap` | |
| `ikev2.auth.keyChainAlias` | for `eap-tls`, `certificate`, `certificate+eap` | Client certificate in Android's credential store (the MDM installs it). |
| `ikev2.ikeProposal`, `espProposal` | no | strongSwan proposal strings. |
| `ikev2.mobike` | no, `true` | |
| `ikev2.postQuantum` | no, `off` | Hybrid ML-KEM key exchange (RFC 9370): `off`, `prefer` (falls back to the classic exchange) or `require`. Ignored when `ikeProposal` is set. |

### SSL VPN

| Field | Required | Meaning |
|---|---|---|
| `sslvpn.flavor` | yes | `anyconnect`, `fortinet`, `globalprotect`, `pulse`, `f5`, `array`. |
| `sslvpn.server` | yes | Host, `host:port` or URL with a path. |
| `sslvpn.group` | no | AnyConnect group, GlobalProtect gateway or realm. |
| `sslvpn.username`, `password` | together | Optional: without them, the user is asked when connecting. |
| `sslvpn.pkcs12` | no | Client certificate and key: a PKCS#12 (`.p12`/`.pfx`) file in Base64 (`base64 -w0 cert.p12`). The import is refused if `pkcs12Password` doesn't open it. |
| `sslvpn.pkcs12Password` | no | Password of the PKCS#12 file. |
| `sslvpn.serverCertPin` | no | Trust only this certificate: `pin-sha256:<base64>`, `sha256:<hex>` or `sha1:<hex>`. |
| `sslvpn.keyChainAlias` | no | Not usable for SSL VPN (OpenConnect needs the key itself): the connection fails. Use `pkcs12`. |

### NetBird

```json
{ "id": "mesh", "name": "Office mesh", "protocol": "netbird",
  "netbird": { "managementUrl": "https://netbird.example.com", "setupKey": "A1B2C3D4-…" } }
```

| Field | Required | Meaning |
|---|---|---|
| `netbird.managementUrl` | no, NetBird's cloud | Self-hosted management server (`https://…`). |
| `netbird.setupKey` | no | Registers the device without a browser sign-in. Use a reusable key with an expiry, and auto-groups for its access rules. Without one, the user signs in on first connect. |
| `netbird.deviceName` | no | Name in the dashboard (up to 64 characters); default: the phone's name. |

The device's NetBird identity is created on its first connection and stays on the device. Firewall
rules and DNS filtering don't apply to NetBird connections.

### Tailscale

```json
{ "id": "tailnet", "name": "Lab tailnet", "protocol": "tailscale",
  "tailscale": { "controlUrl": "https://headscale.example.com", "authKey": "…", "deviceName": "field-phone" } }
```

| Field | Required | Meaning |
|---|---|---|
| `tailscale.controlUrl` | no, Tailscale | A Headscale (or other) control server (`https://…`). |
| `tailscale.authKey` | no | A pre-authorized auth key (`tskey-auth-…`, or a Headscale pre-auth key): logs the device in on its first connection without a browser. Use a reusable key with tags for its access rules. Without one, the user signs in on first connect. |
| `tailscale.deviceName` | no | Machine name in the admin console (up to 63 characters); default: the phone's name. |

The device's Tailscale login is created on its first connection and stays on the device; the key
is only used for that first login. Firewall rules and DNS filtering don't apply to Tailscale
connections.

### ZeroTier

```json
{ "id": "zt-office", "name": "Office ZeroTier", "protocol": "zerotier",
  "zerotier": { "networkId": "8056c2e21c000001", "allowDefault": false, "allowDns": true } }
```

| Field | Required | Meaning |
|---|---|---|
| `zerotier.networkId` | yes | The network's 16 hex-digit ID. |
| `zerotier.allowDefault` | no, `false` | Accept a default route the network pushes (all traffic through it, e.g. to an exit node). |
| `zerotier.allowGlobal` | no, `false` | Accept addresses and routes in public IP space. Off: only private, CGNAT and ZeroTier's own ranges. |
| `zerotier.allowDns` | no, `true` | Use the DNS servers and search domain set in the network's controller. |
| `zerotier.planet` | no | A custom planet file (your own root servers), Base64. Default: ZeroTier's roots. |
| `zerotier.moons` | no | Moons to orbit: `"worldId"` or `"worldId:seed"` (hex). |

Each profile is its own ZeroTier device: its identity is created on the first connection (or
when Home's ⋮ → **Device ID** is opened) and stays on the device. Private networks need the admin
to authorize that device ID in the controller (ZeroTier Central: Members); until then the
connection fails with the ID to authorize. No key is in the file. Unlike NetBird and Tailscale,
firewall rules and DNS filtering apply to ZeroTier connections.

## Failover groups

```json
{
  "id": "default",
  "name": "Auto",
  "profiles": ["wg-1", "ovpn-toronto", "ikev2-hq"],
  "locked": true,
  "policy": {
    "connectTimeoutSec": 15,
    "healthCheck": { "type": "http", "url": "https://connectivity.example.com/204", "expectStatus": 204 },
    "retriesPerProfile": 1,
    "onRuntimeFailure": "next",
    "failBack": true,
    "failBackIntervalSec": 300,
    "loop": true
  }
}
```

| Policy field | Default | Meaning |
|---|---|---|
| `connectTimeoutSec` | 15 | Connecting only: time one profile gets to come up and pass the check once (1–300). See [Seconds per attempt](creating-profiles.md#3--connecting-seconds-per-attempt). |
| `healthCheck.type` | `handshake` | `handshake` (protocol liveness), `http` (`url` must answer `expectStatus`), `dns` (`hostname` must resolve through the VPN), `ping` (`hostname`, an address or a name, must answer an ICMP echo through the VPN). |
| `checkIntervalSec` | 30 | While connected, seconds between checks (5–3600). |
| `failuresBeforeLost` | 2 | While connected, failed checks in a row that count as a lost connection (1–10). |
| `retriesPerProfile` | 1 | Attempts per profile before moving on (1–10). |
| `onRuntimeFailure` | `next` | When a connected profile stops working: `next`, `retry_same` or `stop`. |
| `order` | `priority` | `priority`: try the profiles in list order. `fastest`: before each round, time each profile's server from outside the VPN and try the fastest first ([how it is timed](creating-profiles.md#fastest-server-first)). |
| `failBack` | `false` | Periodically try higher profiles again (traffic pauses briefly). With `order: fastest`: time the servers again and move to one that answers clearly faster. |
| `failBackIntervalSec` | 300 | 30–86400. |
| `loop` | `true` | Start over, with a growing pause, when every profile failed. |

Profiles in `profiles` that don't exist, are disabled or aren't allowed are skipped when connecting.

## Firewall rules

```json
{ "id": "browser-no-quic", "action": "block", "appPackage": "com.android.chrome",
  "protocol": "udp", "ports": "443", "priority": 20 }
```

| Field | Default | Meaning |
|---|---|---|
| `id` | required | Unique id. |
| `action` | required | `allow` or `block`. |
| `enabled` | `true` | |
| `direction` | `outbound` | or `inbound`. |
| `appPackage` | every app | Package name of one app. |
| `protocol` | `any` | `tcp`, `udp`, `icmp`. |
| `destination` | anywhere | IP, CIDR or host name (subdomains included). |
| `ports` | all | `443`, `8000-8100`, or a comma list. Not with `icmp`. |
| `priority` | 100 | Lower runs first, within one source's rules (0–10000). |

The first matching rule decides; unmatched traffic is allowed. Managed rules come first, then the
file's (locked), then the user's.

## `dnsFilter`

```json
"dnsFilter": {
  "enabled": true,
  "mode": "upstream_filtering_dns",
  "upstream": ["https://dns.adguard-dns.com/dns-query"],
  "blocklistUrls": [],
  "allowlist": ["intranet.example.com"],
  "denylist": ["ads.example.net"],
  "blockDoh": true
}
```

- `mode`: `upstream_filtering_dns` uses `upstream`, which is IP addresses or one `https://` DoH URL.
- `local_blocklist` downloads `blocklistUrls` (hosts files or domain lists) and blocks on the device.
- `blockDoh` (default `false`): also block well-known DNS-over-HTTPS servers, by name and by address
  (HTTPS to them is refused), so browsers fall back to DNS the filter sees. The DoH server in `upstream` stays reachable.

This sets the device's ad blocking. The user can change it unless the MDM sets `dns_filter_mode`
(or `dns_block_doh` for `blockDoh`).

## `settings`

| Field | Meaning |
|---|---|
| `defaultConnectTarget` | A profile or group id or name (`Office`, `profile:wg-office`, `group:Failover`), from this file or already on the device: what Home, the tile and always-on connect to. Names ignore case; ids win over names; without a prefix, profiles are tried before groups. |
| `killSwitch` | Turns the kill switch on or off; the user can change it unless the MDM locks it. |
| `autoConnectOnBoot` | Reserved: ignored with a warning. Use the managed `auto_connect_on_boot` key or Android's always-on VPN instead. |

## Errors and warnings

Each import is listed in **Home → Import → History** as success, partial, failed or duplicate,
with one line per problem naming the profile or group and the field at fault. A profile with an
error is skipped; the rest of the file is still imported. Warnings flag settings that were
accepted but ignored, such as `autoConnectOnBoot`.
