# Creating and managing profiles

A **profile** is one VPN connection (one server, one protocol). A **failover group** is an ordered
list of profiles tried one after the other.

## Adding a profile

On Home, tap **Add profile**, then answer **Which kind of VPN?** The button is hidden when your
organization doesn't allow user profiles (`allow_user_profiles`), and protocols it doesn't allow
are not offered.

The last step always asks for a **name** (not already used by another profile or failover group,
ignoring case) and offers **Connect after saving**. A new profile
becomes the default connection (outlined on Home, used by always-on and the tile) only while no VPN
is running and your organization allows switching; otherwise tap it on Home to switch to it.

### WireGuard

**Where is the configuration?**

- **Import a .conf file** or **Scan a QR code**: see [Importing configurations](importing.md).
- **Enter it manually**:
  - *This device*: paste the private key, or tap **Generate key pair**. Send the **public key**
    shown to the server's administrator so they can add this device as a peer.
  - Address(es) of this device in the tunnel, e.g. `10.8.0.2/32`, and optional DNS servers.
  - *Server*: its public key, endpoint (`host:port`), allowed IPs (`0.0.0.0/0, ::/0` to send
    everything through the VPN), optional pre-shared key and keepalive (25 s helps behind NAT).
- **Get servers from a Mullvad account**: Mullvad's server list loads at once. Enter your
  16-digit account number, then tick servers: a country's or a city's box ticks all its servers,
  tapping the rest of the row opens it, and the search field finds a country, city or server name
  (e.g. `se-got`). **Import selected** makes one WireGuard key for this phone, adds it to your
  account as a device (Mullvad allows five) and creates one profile per server, named like
  "Gothenburg (se-got-wg-001)", with Mullvad's DNS (10.64.0.1) and everything through the VPN.
  Up to 100 servers per import. Importing again reuses the key of the Mullvad profiles already on
  the phone, so the phone stays one device on your account. The account number is not stored. If
  Mullvad refuses (for example because the account already has five devices), its answer is shown;
  remove a device at mullvad.net and try again. Put several of them in a failover group with
  *Fastest server first* to connect to the quickest one.
- **Get servers from a Proton VPN account**: sign in with your Proton email (or username) and
  password, then the code from your authenticator app if the account has two-factor
  authentication (security keys alone aren't supported). If Proton asks you to prove you're
  human, it shows its CAPTCHA page. If signing in fails, the page says "Connection failed" and
  Proton's own message appears in a card at the bottom; swipe it away (or tap it) to close it.
  After signing in you choose **NetShield** (Proton's DNS filter:
  off, malware, or malware, ads and trackers) and tick servers as for Mullvad; the list holds the
  servers your plan includes that are online, with Secure Core, P2P, Tor, Streaming and Free
  servers marked. **Import selected** asks Proton for one WireGuard certificate for this phone
  (named "Pathfinder VPN" and the date in your WireGuard configurations at account.protonvpn.com,
  where you can revoke it) and creates one profile per server, named like "Montreal (CA#42)",
  with Proton's DNS (10.2.0.1). The certificate is valid for a year: after that the profiles stop
  connecting, so import again (or extend it on the website). The password is only used to sign
  in and is never stored; the app signs out after the import or when you leave the wizard.

### OpenVPN

**Import a .ovpn file** from your provider or administrator. If the file asks for a user name and
password, the wizard asks for them. If it needs a client certificate that isn't inside the file,
pick one from Android's credential store. See [Importing configurations](importing.md#openvpn-ovpn)
for what a file must contain.

### IPsec / IKEv2

**Enter the settings** or **Import a .sswan file**. The form has:

| Field | Notes |
|---|---|
| Server address, Port | Host name or IP address; port 500 by default. |
| Server identity | Optional. Leave empty to use the server address. |
| Server CA | **Use system CAs** (includes CAs you or your MDM installed), or a **CA certificate file** (PEM). |
| Local identity | Optional, e.g. `device@example.com` for a pre-shared key. |
| Authentication | Pre-shared key, EAP-MSCHAPv2, EAP-MD5 (user name and password), EAP-TLS, certificate, or certificate + EAP. |
| Client certificate | For the certificate types: picked from Android's credential store. **Install the profile's certificate** opens Android's installer for a `.p12` that came with a `.sswan`. |
| MOBIKE | Keeps the connection when the device switches between Wi-Fi and mobile data. On by default. |
| IKE / ESP proposal | Optional cipher suites in strongSwan syntax, e.g. `aes256-sha256-modp2048` and `aes256gcm16`. Leave empty for strongSwan's defaults. |
| Key exchange memory | Not a setting: the app remembers which key exchange method (Diffie-Hellman group) the server picked and offers it first next time. Servers that only accept one method, such as MODP 2048, then answer the first request instead of asking the phone to start over with another one (INVALID_KE_PAYLOAD): one round trip less per connection. If the server changes its mind, it asks as before and the new choice is kept. |
| Post-quantum key exchange | Adds ML-KEM-768/1024 (RFC 9370) after the classic key exchange, so recorded traffic stays safe from a future quantum computer. **When the server supports it** falls back to the classic exchange; **Required** refuses servers without it ("The server accepted none of the offered algorithms"). The server needs strongSwan 6 or another IKEv2 server with ML-KEM in its IKE proposal. Ignored when an IKE proposal is set: add `ke1_mlkem768` to it yourself. Off by default. |

### SSL VPN

| Field | Notes |
|---|---|
| Server type | Cisco AnyConnect / ocserv, Fortinet, Palo Alto GlobalProtect, Pulse / Ivanti Connect Secure, F5, Array. |
| Server | Host name, `host:port`, or a URL with a path (an AnyConnect group URL). |
| Group | AnyConnect group, GlobalProtect gateway or realm. Optional; picked automatically at sign-in. |
| User name / password | Optional: left empty, they are asked when connecting. Can also be set later with **⋮ → Sign-in details**. |
| Client certificate | Optional PKCS#12 file (`.p12`/`.pfx`) with its password, kept in the app's secure storage. Certificates installed in Android's credential store can't be used for SSL VPN. |
| Server certificate pin | Optional. When set, only that exact certificate is trusted (`pin-sha256:…`, `sha256:…` or `sha1:…`); a wrong pin's error message shows the server's real one. |

What the server asks beyond the saved details appears while connecting, on a **Sign in to …**
screen (or a *Sign-in needed* notification when the app is in the background):

- **One-time codes** (OTP, FortiToken, RSA), a **second password** or a challenge answer: typed
  each time, never saved.
- **Web sign-in (SAML / single sign-on)**: the identity provider's page opens in the app; the
  connection goes on once you have signed in. Servers that require the system browser open it
  instead.

Time spent on these screens doesn't count against a group's seconds per attempt. **Cancel** stops
the attempt.

### NetBird (mesh network)

Joins this phone to a [NetBird](https://netbird.io) network: it reaches the other peers (and the
networks they route) directly, peer to peer, or through NetBird's relays when a direct path fails.

The page has a **Device name** (optional: how the phone appears in the dashboard; empty means
the phone's name) and **Sign in**: NetBird's sign-in page opens in your browser, and once you have
signed in the wizard goes on to the profile name. **Cancel** or Back stops the sign-in.

**Manual setup**, under the button, opens a page for other servers or a setup key:

| Field | Notes |
|---|---|
| Server URL | Leave empty for NetBird's cloud. For a self-hosted NetBird: its management URL, e.g. `https://netbird.example.com`. |
| Setup key | Optional. A key from the dashboard (*Setup Keys*) joins the phone on its first connection, without signing in; the button then reads **Next**. Without a key, **Sign in** signs in to this server with the browser. |
| Device name | As above. |

The phone's identity (its WireGuard key) is created by the sign-in (or the first connection with a
setup key) and kept in the app; leaving the wizard without saving discards it. Deleting the
profile deletes it, and the dashboard then shows a new peer next time. Routes, DNS and
access rules come from the dashboard. NetBird has no profile file of its own: share it as a
`.vpnconf.json` (with the setup key) instead.

Firewall and ad blocking don't apply to NetBird connections yet: NetBird needs a real tun, so the
packet filter is left out while it runs.

### Tailscale (mesh network)

Joins this phone to a [Tailscale](https://tailscale.com) network (tailnet), or to a
[Headscale](https://headscale.net) server: it reaches the other machines directly or through
Tailscale's relays, and the subnets and exit nodes the admin allows.

The page works as for NetBird: a **Device name** (the machine name in the admin console) and
**Sign in**, which opens Tailscale's login page in your browser. **Manual setup** has:

| Field | Notes |
|---|---|
| Control server URL | Leave empty for Tailscale. For Headscale: its URL, e.g. `https://headscale.example.com`. |
| Auth key | Optional. A pre-authorized key (admin console → Settings → Keys, or `headscale preauthkeys create`) logs the phone in on its first connection, without the browser. |
| Device name | As above. |

The phone's login (its node key) is kept in the app, encrypted with a key from Android's keystore;
leaving the wizard without saving discards it at the next connection, and deleting the profile
removes it. Several Tailscale profiles can exist (for example two tailnets), but only one connects
at a time. When the login expires, the next connection asks you to sign in again. Diagnostic
logs are never sent to Tailscale, and files sent with Taildrop are refused. Firewall and ad
blocking don't apply to Tailscale connections, as for NetBird.

### ZeroTier (mesh network)

Joins this phone to a [ZeroTier](https://www.zerotier.com) network, managed in ZeroTier Central
or a self-hosted controller. The phone reaches the other members directly or through ZeroTier's
roots, and the routes the network pushes.

| Field | Notes |
|---|---|
| Network ID | The network's 16 hex digits, e.g. `8056c2e21c000001`. |
| Send all traffic through the network | Accept a default route if the network has one (an exit node). Off by default. |
| Use the network's DNS | The DNS servers and search domain set in the controller. On by default. |
| Advanced: Allow public addresses and routes | Accept addresses and routes outside private IP ranges. |
| Advanced: Moons, custom planet file | Only for self-hosted root servers. |

Each profile is its own ZeroTier device with its own identity, kept in the app and removed with
the profile. On a private network the first connection fails with "Device … is not authorized":
the admin authorizes that ID in the controller (ZeroTier Central: Members), then connect again.
Home's ⋮ → **Device ID** shows the ID at any time, with **Copy**, even before the first
connection. Unlike NetBird and Tailscale, firewall and ad blocking work on ZeroTier connections.
Not supported yet: SSO-authenticated networks.

## The profile menu (⋮)

Each row on Home has a **⋮** menu. Options depend on the profile:

| Item | What it does |
|---|---|
| **Edit** | Opens the wizard filled in with the profile. Saving keeps its place in groups, its split-tunnel settings and whether it's enabled. Not available while a VPN is connected. |
| **Clone** | Makes "Name (copy)" with its own copy of the keys and passwords. |
| **Split tunneling** | Which apps and addresses use the VPN for this profile. See [Settings](settings.md#split-tunneling). |
| **WebSocket relay** | WireGuard, OpenVPN and IKEv2: reach the server through a WebSocket to a [wstunnel](https://github.com/erebe/wstunnel) server, for networks that only let web traffic through. Enter the server URL (`wss://host/prefix`, the path being the server's prefix), and the target only when the wstunnel server must connect somewhere other than this profile's server. Optional: the TLS name behind a CDN, a server key pin, a user name and password (wstunnel's `--http-upgrade-credentials`, kept in secure storage) and extra headers, one `Name: value` per line. Client certificates (mutual TLS at a reverse proxy): the app first connects without one, so a proxy where it is optional lets it through; if the server refuses, it sends one installed on the phone that it may use and that the server accepts. **Choose certificate** gives it access to one and sends it from the first connection. **Unmasked frames**: turn on for a wstunnel server started without `--websocket-mask-frame`. **Test** opens one WebSocket and says whether the server accepted it (for UDP the server can't tell whether the VPN server answers). The row then reads "via WebSocket", and while connected Home shows the relay under the health checks with its reconnects and last error; the connection history notes when it starts and, if it had trouble, when it ends. **Remove** connects directly again. Slower than a direct connection, so best as a fallback in a failover group. Details in [the provisioning file](provisioning-file.md#networktransport-through-a-websocket-relay). While a VPN is connected, or for a profile your organization manages, the dialog only shows the settings and why they can't change (managed profiles get theirs from the provisioning file); **Choose certificate** still gives the app access to a certificate. See also [WebSocket relay behind a reverse proxy](websocket-relay-reverse-proxy.md). |
| **Sign-in details** | User name and password for OpenVPN and SSL VPN. |
| **Sign in with browser** | NetBird and Tailscale: the phone leaves the network and joins again with your account, through the browser. Removes the setup or auth key from the profile and connects. The dashboard or admin console then lists the phone as a new device; remove the old one there. Not offered for a provisioned profile with a key. |
| **Device ID** | ZeroTier: the ID the network's admin authorizes, with **Copy**. |
| **Certificate** | Pick the client certificate from Android's credential store. |
| **Export** | Share the profile as a file: a WireGuard `.conf` or QR code, an OpenVPN `.ovpn`, a strongSwan `.sswan` (not for pre-shared keys), or a provisioning file (`.vpnconf.json`, optionally password-protected) for any protocol. Passwords are left out unless you tick **Include the user name and password**; private keys are always in the file, so treat it as secret. Not available for managed profiles. |
| **Disable / Enable** | A disabled profile is dimmed and never connects, including from groups, widgets and the tile. |
| **Delete** | Removes the profile and its keys from the device. |

Profiles set by your organization show **managed** and can't be edited, cloned, disabled or
deleted. Profiles from a provisioning file show **provisioned**.

When editing, **Back** returns to Home without saving. To load a new file or QR code into a
WireGuard, OpenVPN or IKEv2 profile instead, tap **Replace the configuration**. Editing a
WireGuard profile with several peers lets you rename it or replace its configuration, but not
use the manual form, which holds one peer.

### Several profiles at once

Tap **Select** next to *Profiles*, tick the profiles (or **Select all**), then use **Enable**,
**Disable** or **Delete** at the top. Back or **Cancel** leaves selection mode.

## The default connection

Tap a profile or group on Home to make it the **default**: it gets an amber outline. The round
button on Home, the Quick Settings tile, the widgets and Android's always-on VPN all connect to
the default. Your organization can set it (`default_connect_target`) or stop you changing it
(`allow_profile_switch`).

## Failover groups

With two profiles or more, tap **New group** on Home. The editor has one card per stage, in the
order they happen.

### 1 · Profiles

Add profiles and order them with **Up** and **Down**. Then choose how the group picks one:

- **In this order**: they are tried from the top; the first one that connects is used.
- **Fastest server first**: see below.

#### Fastest server first

Before connecting, and before each new round after every profile failed, the app times each
profile's server and tries them fastest first. Profiles it can't time come last, in list order.
The connection history lists the times ("Response times: Home 12 ms, Office 48 ms, Cloud no
answer").

How a server is timed, always from outside the VPN (even while one is connected), best of 3:

| Profile | Timed with |
|---|---|
| Through a [WebSocket relay](websocket-relay-reverse-proxy.md) | A TCP connect to the relay's host and port (the hop the phone makes) |
| OpenVPN over TCP, SSL VPN | A TCP connect to the server's port |
| WireGuard, IKEv2, OpenVPN over UDP | A ping to the server; if it doesn't answer, a TCP connect to the server's port (a host that refuses it at once has answered) |
| NetBird, Tailscale, ZeroTier | Not timed: they have no single server |

A server behind a firewall that drops both pings and TCP on its port can't be timed. Timing takes
up to 5 seconds, all servers at once. It measures how far away a server is, not how loaded it is
or how fast the VPN will run. Logcat tag `ServerTimer` shows what each profile was timed with
and the result. Firewalls such as OPNsense and pfSense drop pings and closed ports by default: to
have a WireGuard or IKEv2 server timed, allow ICMP echo requests to it from where the phone is.

### 2 · Health check

How the app tells that a profile works. The same check is used in stage 3 (once, to accept a new
connection) and in stage 4 (over and over, to notice one that stops working).

- *The server answers*: the WireGuard handshake. Other protocols use their own connection state.
- *A web address answers through the VPN*: the address must answer `204 No Content`.
- *A name resolves through the VPN*: for example an intranet name. Android's DNS cache is never
  used, so a cached answer can't hide a dead tunnel.
- *An address answers a ping through the VPN*: for example the router at the other end
  (`192.168.1.1`), or a name. Up to 3 pings; the first reply passes.

A single check gives up after 10 seconds.

### 3 · Connecting: Seconds per attempt

**Seconds per attempt** (default 15) covers bringing up the profile, waiting for Android to
confirm the new VPN interface and passing the first health check. If Android does not report
the interface change within 3 seconds, the attempt fails before the health check runs.
The group applies its normal retry and failover rules. The attempt timeout has no effect
once a profile is connected.

### 4 · While connected: Seconds between checks, Failed checks before switching

Once a profile is connected, the health check repeats every **Seconds between checks**
(default 30). When **Failed checks before switching** (default 2) checks fail in a row, the
connection counts as lost and the group does what **Then** says: try the next profile, reconnect
the same one first, or stop. The card shows how soon a server that goes down is noticed with the
values you entered: with 5 seconds and 1 failure, about 1 to 15 seconds; with the defaults, about
31 to 80 seconds.

| | Seconds per attempt | Seconds between checks |
|---|---|---|
| When | Connecting to a profile | After it connected |
| Question | Did it come up and pass the check in time? | Does it still pass the check? |
| On failure | Try the next profile | After *Failed checks before switching* failures in a row, do what **Then** says |
| Example | 15: WireGuard gets 15 s to handshake and answer the ping | 5: ping every 5 s while connected |

Turning a server off while connected is a stage 4 situation: only **Seconds between checks** and
**Failed checks before switching** decide how fast the group switches.

On Home, a box under the graph shows the check, when it last passed, and while it fails, how many
more failures (and about how long) until the group switches.

### 5 · Returning to a higher profile

**Return to a higher profile**: while a lower profile is in use, try the profiles above it again
every 5 minutes while online. Traffic pauses briefly while it does. If both the preferred
profiles and the current one fail, the remaining backups are tried before the round ends.

With **Fastest server first** this card is **Moving to a faster server**: every 5 minutes the app
times the servers again and moves to one that answers at least 30 % and 20 ms faster than the
current one (the history says "Switching to Office, which answers faster (12 ms, against 48 ms
for Home)"). Timing the servers does not restart the ongoing health checks or reset their
failure count. Smaller differences don't make it reconnect. With this option off, the app
stays on the current server until it fails.

When every profile has failed, the group starts over after a pause that grows each time. Without
a network the app waits instead of failing over. Turn on the [kill switch](settings.md#kill-switch)
so nothing leaks between attempts.

A single profile behaves like a group of one: if its first connection fails it stops. Once it
has connected, it keeps retrying when it drops. It always uses *The server answers*, 15
seconds per attempt and the default check timing; to change them, put the profile alone in a
group and connect to the group. An MDM's
`health_check_url` and `failover_connect_timeout_sec` override both, for profiles and groups.

## Servers on your local network

On Android 17, the app needs the **local network** permission (asked on first launch) to reach a
server on the same network as the phone, for example a home router such as OPNsense reached by
its LAN address, or by a name your router resolves to one. Without it every attempt times out
(logcat shows `sendmsg: operation not permitted`). If you denied it, allow it in Android's
Settings → Apps → Pathfinder VPN → Permissions.
