# Settings and features

Open **Settings** from the top of Home. It is a menu in groups (Appearance, Security, Connection,
Filtering, Troubleshooting); each row shows its current value and opens its own page, and **Back**
returns to the menu. Anything your organization sets shows *Set by your organization* and can't be
changed. **Managed by your organization**, the last row when a device management policy applies,
lists every rule in force and any setting the app ignored.

## Home screen

- **The round button** connects to the default profile or group. While connecting it shows a
  sweeping ring and a moving needle (tap to cancel). Once connected it turns amber and says
  *Protected* (tap to disconnect).
- The text under it says what is happening: *Connecting to…*, *Switching to…* when a group fails
  over, *Traffic blocked by the kill switch*, or the last error.
- **VPN address** (while connected): the address(es) the server gave this device inside the
  tunnel, IPv4 and IPv6. A long press selects it for copying.
- **Throughput graph** (while connected): download and upload over the last minute, current
  speed and totals since connecting. It counts the VPN's encrypted traffic, overhead included.
- **Switching while connected**: tap another profile or group; it gets a light outline and its own
  **Connect** button. Tap **Connect** to move to it (it becomes the default; traffic stays blocked
  until it connects), or tap the row again to cancel. Not available when your organization turns
  off `allow_profile_switch`.
- The **notification** shows the state and a **Disconnect** button. Your organization can hide
  **Disconnect** with `allow_user_disconnect`.

## Kill switch

**Settings → Kill switch**

- **Block traffic while reconnecting or failing over**: traffic is blocked instead of going
  out unprotected.
- **Stay blocked when no profile works, until you disconnect**: when every attempt fails, keep
  blocking until you tap Disconnect. Your organization can lock it (`block_on_stop`).
- **Always reconnect**: never give up. After a failure (a server that doesn't answer, a wrong
  setting, a profile that isn't there yet), try the default connection again every 10 seconds
  until you tap Disconnect, reading the profiles again each time, so a corrected profile pushed
  by your organization is picked up. Between tries traffic follows the kill switch: blocked with
  it on, going out normally with it off. Your organization can lock it (`always_reconnect`).

When an active WebSocket relay drops, Pathfinder keeps the VPN routes in place even with the
kill switch off. Recovery retries the same profile first and skips direct profiles in the group.
With Always reconnect on, a default changed since the connection started is used, even a direct one.
See [Recovering after a relay restart](websocket-relay-reverse-proxy.md#recovering-after-a-relay-restart).

Switching to another profile or group while connected always blocks until the new one connects,
even with the kill switch off. If it can't connect, traffic stays blocked until you tap Disconnect.
With Android's **Block connections without VPN** on, traffic is also blocked while reconnecting,
whatever the kill switch says: Android blocks apps then anyway, but would still answer their DNS
queries over the Wi-Fi or mobile network. While traffic is blocked, DNS queries are blocked too:
Android would otherwise send them to the Wi-Fi or mobile network's resolver, even with **Block
connections without VPN** on. Only Pathfinder VPN's own lookups of VPN server names are answered,
over the Wi-Fi or mobile network. Android keeps the same VPN connection from blocking to
connected, so apps see one continuous VPN instead of a new one at every switch. The tunnel that was
running becomes the blocking one, so a switch replaces the VPN interface once instead of twice:
each replacement is a moment in which Android has been seen to let a DNS query out.

The strongest protection is Android's own setting: **Settings → System VPN settings → Open Android
VPN settings**, then on Pathfinder VPN turn on **Always-on VPN** and **Block connections without
VPN**. It blocks traffic even when the app isn't running. An MDM can set both remotely. The
Settings screen shows whether they are on (read again each time it opens; known only while the VPN
is running).

Android doesn't restart an always-on VPN that was force stopped. Pathfinder VPN reconnects as soon
as anything starts it again: opening the app, a widget or the Quick Settings tile. An MDM can
block force stop entirely (see [managed configuration](managed-configuration.md)).

## Split tunneling

**Home → ⋮ on a profile → Split tunneling**

**Which apps use the VPN**

- All apps (default).
- Only the selected apps.
- All apps except the selected ones.

Search the list and tick apps. **Show system apps** adds preinstalled ones.

**Which addresses use the VPN**

- **Allow LAN access**: printers, casting and local servers stay reachable outside the VPN. The
  VPN's own DNS servers stay in the tunnel, even with a private address.
- **Only these addresses**: send only these ranges through the VPN. Leave empty to use what the
  server sends.
- **Never these addresses**: ranges that always bypass the VPN.

Use one address or prefix per line, e.g. `192.168.1.0/24` or `fd00::/8`. Changes apply at the next
connection, and an active connection restarts. Your organization's app list, excluded addresses
and LAN access apply on top of each profile's settings.

## Ad blocking

**Settings → Filtering → Ad blocking.** Turn on **Block ads and trackers**, then choose a mode:

- **Filtering DNS**: a resolver that refuses ad domains (presets such as AdGuard DNS, or your own
  AdGuard Home / Pi-hole). Enter IP addresses, which replace the profile's DNS servers, or one
  `https://` DNS-over-HTTPS URL, which the app reaches through the VPN.
- **Local blocklists**: the device itself answers blocked names with nothing. Pick presets or add
  `https://` URLs of hosts files or AdBlock-style domain lists. Lists download when saved and then
  daily. **Update now** forces a download; each list shows its domain count and last update.

**Always block** and **Never block** lists work in both modes and include subdomains.

**Block DNS-over-HTTPS servers** also blocks the names of well-known public DoH servers (Google,
Cloudflare, Quad9, OpenDNS, AdGuard, NextDNS, Mullvad and others), and tells Firefox through its
canary domain (`use-application-dns.net`) to keep its own DoH off. Browsers and apps with "secure
DNS" then fall back to the DNS the app filters. The filtering DNS you chose stays reachable, and
**Never block** wins over it. For apps that have a server's address built in and skip the lookup,
HTTPS (TCP and QUIC, port 443) to the well-known addresses of these providers (`8.8.8.8`, `1.1.1.1`,
`9.9.9.9`, `94.140.14.14`…) is refused too; plain DNS to them still works and is filtered. A
provider stays reachable when it serves your filtering DNS or one of its names is on **Never
block**. Servers not on the list, and NextDNS by address (each user has their own), still get
past it. Your organization can lock it (`dns_block_doh`).

While filtering is on, DNS-over-TLS (port 853) is refused, so apps fall back to DNS the app can
filter. Changes apply live; a new DNS server makes the connection restart.

## Firewall

**Settings → Filtering → Firewall → Add rule**

| Field | Values |
|---|---|
| Action | Block or allow. |
| Direction | Outgoing (default) or incoming. |
| App | One app, or all apps. |
| Protocol | Any, TCP, UDP or ICMP. |
| Destination | An IP address, a range (`10.0.0.0/8`) or a host name (subdomains included). Empty: anywhere. |
| Ports | `443`, `8000-8100`, or a comma-separated list. |

The **first matching rule** decides; traffic that matches no rule is allowed, unless
**Block everything else** is on. Your organization's
rules come first, then a provisioning file's, then yours. Those from your organization or a
file are shown but locked. Blocked TCP connections are refused at once, so apps fail fast.

**Block everything else** (top of the Firewall screen) turns the firewall into an allowlist: only
traffic an *Allow* rule matches gets through, and new incoming connections are dropped. Two
kinds of traffic still pass, so the VPN keeps working:

- DNS lookups to the VPN's DNS servers (not to other servers), so host-name rules and ad
  blocking still work;
- Pathfinder's own connections: HTTP and DNS health checks, DNS over HTTPS, blocklist downloads.

A **Ping** health check is not covered (Android can't tell which app sent a ping): add an *Allow*
rule for ICMP to its address, or use another check. Changing the switch reconnects. Your
organization can set it (`firewall_default`), and a provisioning file can (`firewallDefault`).

Limits worth knowing:

- **Host names** match the addresses that ordinary DNS (UDP port 53) answered for them. With a
  host-name rule or ad blocking on, DNS over TCP and DNS over TLS (port 853) are refused, so
  Android's resolver falls back to ordinary DNS. A **Private DNS** set to a specific provider
  (strict mode) then stops resolving; *Automatic* keeps working. Apps that bring their own DNS
  over HTTPS (some browsers) or connect to hard-coded addresses still get past host-name rules:
  turn on ad blocking with **Block DNS-over-HTTPS servers**, block those by address, or turn off the
  browser's secure DNS.
- **App rules** apply to TCP and UDP. Android can't tell which app sent an ICMP packet (ping), so
  ICMP only matches rules for all apps. When Android can't name a connection's app yet, its
  packets are held back for up to 3.5 seconds rather than let through.
- Traffic outside the tunnel (split tunneling, *Allow LAN*) never reaches the firewall.

Ad blocking and the firewall run the VPN's traffic through the app's packet filter. With both
off, traffic goes straight to the VPN engine.

## Appearance

- **Theme**: Dark (default), Light, or follow the system. Your organization can force one.
- **App icon**: the normal icon or a discreet one (Calculator, Notes, Weather, Utilities). A
  discreet icon also makes the notification neutral, with your own **Notification text** and a
  **Stop** button. The icon changes when you leave the app, and the launcher may take a few
  seconds. Android's VPN dialogs, the status-bar key and the widget picker still show the real
  app name. On Samsung phones, **Show app icons** (Settings → Notifications → Advanced settings)
  puts the real icon on the notification; turn it off to see the neutral one.
- **Hide from the home screen and app list**: no launcher icon at all; the VPN, the tile, widgets
  and always-on keep working. To open the app: Android Settings → Apps → Pathfinder VPN → the
  app's settings link (*Additional settings in the app*), a long press on the Quick Settings tile,
  or a tap on the notification. Not available when your organization sets the icon, and your
  organization can force it on or off (`hide_launcher_icon`).

## Automatic connection

Connect or disconnect by itself when the device changes networks:

| Switch | What it does |
|---|---|
| **Connect on Wi-Fi networks you don't trust** | Joining a Wi-Fi network that isn't in the trusted list connects the default profile or group. A network that hides its name counts as not trusted. |
| **Connect on mobile data** | Switching to mobile data connects. |
| **Disconnect on trusted Wi-Fi** | Joining a trusted network disconnects. Never while Android's *Block connections without VPN* is on, or when your organization doesn't allow disconnecting (unless it turned this rule on itself). |

**Trusted Wi-Fi networks** lists the names; **Trust the current Wi-Fi** adds the one you are on,
and **Choose from nearby networks** lists the networks around you to tick (location must be on;
the list offers to turn it on). Type the name of a network that isn't in range.
The rules act when the network changes, not all the time: connecting or disconnecting by hand
holds until the next change. They need the VPN to have been approved once in the app.

Android shows Wi-Fi names only to apps with precise location set to **Allow all the time** and
with location turned on; the section asks for each in turn. The app reads the network's name and
nothing else: it doesn't record or send your location. Mobile data alone needs no permission.

Every action is written to the connection history.

## Packet size

Settings → Connection → **Packet size**. Some networks lose large packets without telling
anyone (no ICMP "too big" comes back): the VPN connects and small pages load, but some sites,
downloads or video calls hang. With **Adjust packet size automatically** on (the default):

1. A few seconds after the VPN connects, and again when the phone changes networks, the app
   pings the VPN's DNS server through the tunnel: a small packet, then one as large as the VPN
   interface allows (its MTU). When both answer, that's all, two pings.
2. When only the small one answers, it looks for the largest size that still gets through
   (about ten more pings, within 8 bytes).
3. New TCP connections then get a maximum segment size (MSS) that fits, in both directions: the
   app rewrites it in the connection's first packets. Nothing reconnects; connections already
   open keep their size.

Each limit found, and its end when the network gets better, is in the connection history
("packets over 1332 bytes are lost on this network").

Limits:

- The DNS server must answer pings (most routers and public resolvers do). Otherwise nothing
  is checked and logcat (tag `AppVpnService`) says so. A DNS server outside the tunnel (split
  tunneling) isn't used.
- Only TCP is adjusted. UDP (QUIC, games, calls) is up to the app sending it; most use small
  packets or find the size themselves.
- With it on, the packet path of the firewall runs for every connection, even without rules.
  Turn it off if you suspect it slows a fast connection. Turning it off applies from the next
  connection.
- Not for NetBird, which uses the VPN interface itself (as for the firewall and ad blocking).
  The profile's **MTU** (or the one the server pushes) is still the upper limit: the check only
  lowers from there.

## App lock

**Settings → App lock** asks for your fingerprint, face or screen lock (PIN, pattern or
password):

- **To change settings, profiles and sign-in details**: Settings, Import, the profile wizard,
  split tunneling, the group editor and every action in a row's **More** menu ask first.
  Connecting, disconnecting and switching profiles don't.
- **To open the app**: the whole app asks, and its screens are hidden in the recent apps view
  (Android 13 and later).

One unlock lasts until the app has been out of sight for a minute. Widgets, the Quick Settings
tile and the notification never ask. Turning the lock on asks once, to check that your screen lock
works. It needs a screen lock in Android settings; if you remove yours, the app no longer locks.
Your organization can set the lock (`app_lock`); the choice is then greyed out.

## Screen protection

The profile wizard (which shows private keys, passwords and QR codes), **Sign-in details**, the
**Export** dialog and QR code, the SSL VPN sign-in screen, and the password dialogs on the Import screen can't be captured: screenshots and screen recordings come
out black, and the recent apps view hides them. Always on.

## Widgets

Long-press the launcher, choose **Widgets → Pathfinder VPN**:

| Widget | Shows | Tap |
|---|---|---|
| Small (1×1, 2×1) | Status dot and label | Connect / disconnect |
| Medium (2×2, 4×1) | Status, profile, error | **Connect / Disconnect**, **Reconnect** |
| Large (4×2 and up) | Status and every profile and group | A row makes it the default and connects |

The large widget lists nothing when switching profiles isn't allowed. Before the first
connection has been approved in the app, a tap opens the app instead.

## Quick Settings tile

Edit the Quick Settings panel and drag **Pathfinder VPN** in. A tap connects to or disconnects from the
default profile or group.

## Connection history and diagnostics

**Settings → Troubleshooting → Connection history** lists, by day, when a connection started,
connected, failed over, lost its health checks, dropped or gave up, and why, plus what the
automatic connection rules did. Failures are in red. The last 500 entries are kept; **Clear**
empties the list.

**Share diagnostics** makes a small zip with two files. `summary.txt` lists the app and engine
versions, creation time, device model, Android version, security patch and CPU architectures.
`connection-history.txt` contains UTC times and event types only. This option skips profile
data, managed settings, import history and log collection.

**Share detailed diagnostics…** asks for confirmation each time. Use it only with trusted
support. It adds connection and health details, settings, the names of configured management
keys, profile and group information, server names and addresses, history messages, import
history and recent app and IKEv2 logs when available. Logs over two million characters are
omitted. The app filters known secret values and common credential patterns, but free text
can still identify people or contain sensitive data. Review the archive before sending it.

## Client certificates

**Settings → Troubleshooting → Client certificates** lists the certificates your profiles use: from
Android's credential store (by alias) or a PKCS#12 file inside an SSL VPN profile. Each shows its
name, issuer, expiry (red once expired), key type, the profiles using it, and whether the app can
use it. Problems are spelled out, e.g. *Not installed, or this app may not use it* when the
certificate was removed or the app was never allowed to use it (pick it again with **⋮ →
Certificate**).

Android only shows an app the certificates someone picked for it or your organization granted, so
the app can't list everything installed by itself. **Check a certificate on this device** opens
Android's list of every installed certificate; the one you pick is checked and added to the page
(and the app may use it from then on).

## Import

**Home → Import**: provisioning folder access, **Scan now**, **Import a file**, **Delete files
after import**, and the import history. See [Importing configurations](importing.md).
