# Changelog

## 1.24.2 (2026-12-26)

### Fixed
- A failover group that mixes direct and WebSocket relay profiles tries its direct profiles again
  when no relay has connected yet. Direct profiles are skipped only after a relayed connection drops.
- With **Always reconnect** on, replacing the active profile from the MDM or a file connects the
  default profile instead of turning the VPN off, and a changed default is used after a relay drops.
- NetBird and Tailscale no longer fail with "Android did not confirm the VPN routes" when they
  update their routes just after connecting.
- WebSocket relay profiles connect on a quiet phone with the firewall's **Block everything else** on.
- OpenVPN over a TCP WebSocket relay shows its own error, such as a wrong password, instead of
  "WebSocket lost".
- Enterprise Pilot refuses IKE server identities that match any server, such as `%any`.
- **Allow LAN access** no longer sends lookups for a VPN DNS server with a private address, such as
  Proton's 10.2.0.1 or Mullvad's 10.64.0.1, outside the tunnel.
- An export with a password is never saved in clear text when Android closes the app behind the
  file picker; the export stops with a message instead.
- An imported file can no longer replace your own or your organization's firewall rules that have
  the same id.
- A blocked incoming packet no longer makes the firewall block an allowed app's own traffic to the
  same address.
- Configuration changes that arrive while a group is failing over reach the running session.
- A failover group leaves an SSL VPN whose server stopped answering without waiting 5 minutes.
- With a discreet app icon, the sign-in and import notifications are neutral too.
- Automatic connection on untrusted Wi-Fi or mobile data works again right after a restart.
- Profiles refused by `allowed_protocols` are imported once the organization allows their protocol.
- Switching ad blocking or the firewall on or off, and the widget's **Reconnect** during a failover,
  keep the running connection instead of moving to the default one.
- Editing a switched-off firewall rule leaves it off, and editing an imported group keeps the
  status its web health check expects.
- "Sign-in needed" and "Some profiles or groups were not imported" no longer replace each other.
- `.ovpn` files with a comment at the end of a line are accepted.
- WireGuard profiles that route only IPv6 start their handshake without waiting for app traffic.
- ZeroTier traffic and the WebSocket relay box on Home use less battery.
- `vpnconf` writes private keys and decrypted files readable only by their owner on Linux and macOS.

## 1.24.1 (2026-12-22)

### Fixed
- After a WebSocket relay drops, Pathfinder starts a fresh IKEv2/IPsec, OpenVPN or WireGuard
  session. Home, the status notification and the widget show **Reconnecting** during recovery.
- Pathfinder waits for traffic to return through the VPN before showing **Connected**. A relay
  that responds to WebSocket pings can no longer make a stalled tunnel appear to have recovered.
- Pathfinder keeps VPN routes in place during recovery and skips direct profiles when retrying,
  failing over or switching back to a preferred server.

### Changed
- OpenVPN supports TCP and UDP relay modes. For WireGuard and IKEv2, choose **Auto** or **UDP**.
  Existing profiles that force TCP still import and show an explanation when you try to connect.
- If an idle tunnel has no routed DNS server or blocks ping, configure a health check for a
  reachable service inside the VPN so Pathfinder can verify the connection.

## 1.24.0 (2026-12-16)

### Added
- **Share detailed diagnostics** in Settings → Troubleshooting → Connection history lets you
  include profiles, server addresses, settings, history messages and recent logs after confirmation.
- A separate **Enterprise Pilot** build supports managed IKEv2 profiles with client certificates
  and explicit cipher suites. It is available from source for interoperability testing.
  FIPS validation remains unconfirmed.

### Changed
- **Share diagnostics** now includes only version and device information, event times and event
  types. Detailed reports omit managed configuration values, filter more credentials and skip
  oversized logs.

### Fixed
- The VPN waits for Android to confirm the new tunnel interface before starting its health check.
  A late callback from the old network no longer clears the new connection.
- Background speed comparisons preserve ongoing health checks. Scheduled fail-back waits for
  connectivity and tries the remaining backups if the preferred and current servers both fail.
- When the first profile arrives after startup, Pathfinder rereads the settings delivered with it.

## 1.23.0 (2026-12-08)

### Added
- **Always reconnect** (Settings → Kill switch): the app never gives up after a failure. It
  tries the default connection again every 10 seconds until you disconnect, including when a
  server doesn't answer, a setting is wrong or the profile isn't there yet. Each try reads the
  profiles again, so a corrected profile from your organization is used as soon as it arrives.
  Home shows "Connecting" with the reason, and each retry appears in the connection history.
  Between tries traffic follows the kill switch.
- Managed key `always_reconnect` (`user`, `on`, `off`) locks the switch. With
  `allow_user_disconnect` off, the VPN can no longer end up stopped with no way to connect again.

## 1.22.2 (2026-12-08)

### Changed
- **Libraries updated**: Jetpack Compose 1.13 (BOM 2026.12.00), Lifecycle 2.11.1, Annotation
  1.11.0, Browser 1.10.0 (the sign-in pages that open in a Custom Tab), WorkManager 2.12.0 (folder
  scans and blocklist updates), kotlinx.serialization 1.13.0, Hilt 2.61 and Vico 3.4.0 (the
  throughput graph on Home). Nothing changes on screen.
- Built with Android Gradle Plugin 9.5.3 and KSP 2.3.15 against SDK 37.2 (Compose 1.13 needs
  it); the app still targets Android 17 (API 37).

## 1.22.1 (2026-11-30)

### Changed
- **NetBird 0.84.0**: the NetBird client library inside the app is updated from 0.83.1.
- **Tailscale**: the Tailscale library is updated to tailscale-android of 1 December 2026
  (Tailscale core 1.107 pre-release). It resumes event watchers that were paused while the app
  was in the background, and clears a stale network map when the server sends an empty status.
- Go support libraries (x/crypto, x/sys, gVisor and Tailscale's WireGuard fork) updated with them.

## 1.22.0 (2026-11-30)

### Added
- **Home shows your VPN address.** Once connected, the line under the status gives the address
  the server gave this device inside the tunnel (IPv4 and IPv6, for every protocol). A long press
  selects it for copying.

### Changed
- **The WebSocket relay uses Android's address order** for its server: IPv6 first where the
  network supports it, instead of always IPv4 first. On IPv6-only mobile networks this avoids the
  slower 464XLAT path.

## 1.21.3 (2026-11-27)

### Fixed
- **Deleting a profile can no longer erase the app's other data.** A provisioning file could give
  a profile the id `..`; deleting that profile then removed every stored key and password. Ids
  made only of dots are now refused at import, with a message on the Import screen.
- **A malformed packet no longer stops traffic.** A short ICMP packet made the firewall and ad
  blocking read past the packet's end, and any packet the filter could not handle ended traffic in
  that direction until you reconnected. Such packets are now dropped one at a time.
- **Huge files in the provisioning folder no longer crash the app.** Files over 1 MB go to
  `failed/` with a reason, even when they grow after the size check or come with a large `.sig`.
- **Closing the export dialog during an export** no longer shows "could not export".
- **Saved keys and passwords survive a crash while saving**: a secret is written to a temporary
  file first, so an interrupted write never leaves it unreadable.
- **ZeroTier** checks packet sizes before handing them to its engine, and frees memory it held on
  its own threads.

## 1.21.2 (2026-11-27)

### Changed
- **Every protocol has an icon.** In Add profile, ZeroTier now shows its logo, and IPsec / IKEv2
  and SSL VPN show the words "IPsec" and "SSL" on the same white disc as the other protocols.

## 1.21.1 (2026-11-24)

### Changed
- **Provider logos.** In Add profile → WireGuard, the **Get servers from a Mullvad account** and
  **Get servers from a Proton VPN account** buttons show the Mullvad and Proton VPN logos.

## 1.21.0 (2026-11-24)

### Added
- **Proton VPN servers from your account.** Add profile → WireGuard → **Get servers from a Proton
  VPN account**: sign in with your Proton email or username and password (then your authenticator
  code if two-factor authentication is on; Proton's CAPTCHA page appears if it asks for one),
  choose NetShield (off, malware, or malware, ads and trackers) and tick servers by country, city
  or one by one, as for Mullvad. Only online servers your plan includes are listed, with Secure
  Core, P2P, Tor, Streaming and Free servers marked. **Import selected** asks Proton for one
  WireGuard certificate for this phone ("Pathfinder VPN" and the date at account.protonvpn.com,
  where you can revoke it) and creates one profile per server, named like "Montreal (CA#42)".
  The certificate is valid for a year; import again after that. The password is never stored and
  the app signs out after the import. If signing in fails, "Connection failed" shows with
  Proton's message in a card you swipe away. The app identifies itself to Proton as an unofficial
  third-party app, as Proton asks. See [creating profiles](docs/creating-profiles.md#wireguard).

## 1.20.0 (2026-11-24)

### Added
- **Mullvad servers from your account.** Add profile → WireGuard → **Get servers from a Mullvad
  account**: Mullvad's server list loads, you enter your account number and tick servers by
  country, by city or one by one (a search finds a country, city or server name). **Import
  selected** creates one WireGuard profile per server, named like "Gothenburg (se-got-wg-001)",
  with Mullvad's DNS. The phone uses one key, registered as one device on your account; importing
  again reuses it, so the phone never takes more than one device slot. Up to 100 servers per
  import; the account number is not stored. If Mullvad refuses (for example five devices
  already), its answer is shown. See [creating profiles](docs/creating-profiles.md#wireguard).

### Changed
- **Back leaves the profile editor.** While editing a profile, Back now returns to Home instead of
  the "Where is the configuration?" page. To load a new file or QR code into a WireGuard, OpenVPN
  or IKEv2 profile, tap **Replace the configuration** at the bottom of the editor.

## 1.19.1 (2026-11-23)

### Changed
- **[Known limitations](docs/known-limitations.md): two Android-level leaks the app can't fix,**
  measured on a phone.
  - **Private DNS (DNS-over-TLS) under lockdown.** When Android's Private DNS points at a provider
    hostname, the system resolver keeps a DoT connection to that fixed provider. With a healthy
    tunnel it stays inside the VPN, but while the tunnel rebuilds under lockdown the resolver
    re-opens it on Wi-Fi or mobile data (a system uid, which lockdown exempts), telling that
    provider your real IP and the names you look up. Set Private DNS to Off, or to the VPN
    resolver's own hostname, to avoid it.
  - **QUIC connection-close VPN bypass (CVE-2026-45182).** A system-process path lets an app send
    a packet outside the VPN even under lockdown; Google closed it as won't-fix, GrapheneOS
    patched it. The page explains how to check and mitigate it.

## 1.19.0 (2026-11-23)

### Changed
- **New application ID: `com.pathfinder.vpn`** (was `com.example.pathfinder_vpn`). Android treats
  it as a different app: it does not install over 1.18.1 and starts without profiles or settings.
  Administrators: push the new app, point always-on, managed configuration and any allow lists
  at `com.pathfinder.vpn`, provision it again, then remove the old app. See
  [managed configuration](docs/managed-configuration.md). The test DPC is now
  `com.pathfinder.vpn.testdpc`.

### Fixed
- **A dead tunnel could be reported as connected.** Right after a new tunnel was set up, the
  first health check could leave over Wi-Fi or mobile data before Android had applied the new
  routes, and pass. Seen once: WireGuard showed Connected on mobile data although its server was
  unreachable, for 28 s. The app now waits until Android reports the new routes (a few tens of
  milliseconds) before checking, as Mullvad does.
- Docs: the `firewall_default` managed key was missing from the keys table.

### Added
- [Known limitations](docs/known-limitations.md): where traffic or DNS can still leave the VPN,
  measured on a phone, and what has not been tested.

## 1.18.1 (2026-11-22)

### Fixed
- **WebSocket relay: faster move from Wi-Fi to mobile data.** Right after Wi-Fi drops, mobile
  data's DNS may not answer yet. The relay then fell back to the server's last address (the
  home one, with split-horizon DNS) and waited out a 10 s connection timeout: the first move
  took about 16 s, later ones 2 s. Now it asks again every half second for up to 5 s before
  falling back. While the VPN is up and no Wi-Fi or mobile network is ready yet, the server is
  never looked up through the VPN itself.
- The relay logs a failed lookup of its server once per reason instead of at every attempt
  (logcat tag `WebSocket`).

## 1.18.0 (2026-11-22)

### Changed
- **Fewer DNS leaks when switching or reconnecting.** Each time the VPN interface is replaced,
  Android can let a DNS query out to the Wi-Fi or mobile network for a few milliseconds, even with
  **Block connections without VPN** on. A switch used to replace it twice (to a blocking one, then
  to the new tunnel). Now the running tunnel itself becomes the blocking one, so a switch or a
  reconnect replaces it only once. Measured on a phone: no app traffic or DNS outside the VPN
  across a series of switches, with and without Android's lockdown.
- **A switch that fails stays blocked.** If the profile or group you switch to can't connect,
  traffic stays blocked until you tap Disconnect, instead of going out unprotected.
- **Lockdown now also blocks between reconnect attempts.** With Android's **Block connections
  without VPN** on, the app keeps traffic blocked while reconnecting even with the kill switch
  off. Android blocks apps then anyway, but still answered their DNS queries over mobile data.

### Fixed
- **WebSocket relay after a move to mobile data.** The relay looked its server up through the VPN
  itself. With split-horizon DNS that gave a home address, which the relay kept dialing on mobile
  data. Now the server is looked up on the Wi-Fi or mobile network, again before every
  connection, so the relay follows network changes. Fastest server first times servers the same
  way.
- **Settings shows Android's Always-on and Block connections without VPN as they are now.** They
  used to be read only when the VPN connected, so a change in Android's settings showed late.
- The relay logs why a lookup of its server failed, and the blocking tunnel logs the first
  packets it drops (logcat tags `WebSocket`, `BlockingTun`).
- Docs: [kill switch](docs/settings.md#kill-switch) and the
  [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) (server lookups). New
  `tools/leaktest`: a kit that proves leaks on a phone without root.

## 1.17.2 (2026-11-22)

### Changed
- **WebSocket relay: no more pings from the phone with wstunnel.** wstunnel's server pings the
  phone every 30 s by default. The app now counts those pings as signs of life, so it sends its
  own ping (`pingSec`) only when the server has sent nothing at all for that long. With a stock
  wstunnel the phone sends no keepalive pings. A dead connection is still noticed as quickly as
  before. To make the phone wake up less often, raise wstunnel's `--websocket-ping-frequency-sec`
  on the server (under 100 s behind Cloudflare).
- Docs: `pingSec` in [the provisioning file](docs/provisioning-file.md) and the
  [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) explain the server's pings.

## 1.17.1 (2026-11-22)

### Changed
- **WebSocket relay pings only when the line is quiet.** The app used to send a WebSocket ping
  every 30 s (`pingSec`) no matter what. Now it pings only after that long without anything
  from the server, so a relay that carries traffic, or the VPN's own keepalives, sends no extra
  pings and wakes the phone less. A dead connection is still noticed as quickly as before.
- Docs: `pingSec` in [the provisioning file](docs/provisioning-file.md) and the
  [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) say when pings are sent.

## 1.17.0 (2026-11-22)

### Added
- **Fastest server first** for failover groups: in the group editor, stage 1, choose **In this
  order** or **Fastest server first**. Provisioning file: `policy.order: "fastest"`. Before
  connecting, the app times each profile's server from outside the VPN and tries the fastest
  first. Profiles it can't time come last, in list order. The times are listed in the connection
  history.
  - How a server is timed: a TCP connect for TCP servers and WebSocket relays; a ping, or a TCP
    connect to the port, for UDP servers. Mesh VPNs aren't timed.
  - With **Move to a faster server** on (stage 5, the old "Return to a higher profile" switch),
    the app times the servers again every 5 minutes while connected. It switches only to one
    that answers at least 30 % and 20 ms faster.

### Changed
- Docs: [Creating profiles](docs/creating-profiles.md#fastest-server-first) explains how servers
  are timed; [the provisioning file](docs/provisioning-file.md) lists `order`.

## 1.16.0 (2026-11-22)

### Added
- **Packet size check** (Settings → Connection → Packet size, on by default). Some networks
  lose large packets without saying so: the VPN connects, but some sites or downloads hang.
  A few seconds after connecting, and again when the phone changes networks, the app pings the
  VPN's DNS server through the tunnel with a small packet and a full-size one. If only the small
  one gets through, it finds the largest size that does and lowers the TCP segment size (MSS) of
  new connections in both directions, without reconnecting. Each limit found is in the connection
  history. It needs a DNS server that answers pings, adjusts TCP only, and doesn't apply to
  NetBird. With it on, the firewall's packet path runs for every connection; turn it off if a fast
  connection seems slower.
- **IKEv2 remembers the server's key exchange method.** When a server accepts only one
  Diffie-Hellman group (for example MODP 2048), the phone used to offer another one first and get
  told to start over (INVALID_KE_PAYLOAD). The app now remembers what each profile's server
  picked and offers it first, saving a round trip on every connection, which also helps during
  failover. If the server changes its choice, it asks as before and the new one is kept.

### Changed
- Docs: [Settings](docs/settings.md#packet-size) explains the packet size check;
  [Creating profiles](docs/creating-profiles.md) covers the key exchange memory.

## 1.15.5 (2026-11-22)

### Changed
- Docs: the [WebSocket relay guide](docs/websocket-relay-reverse-proxy.md) now says it's tested
  end to end. An IKEv2 profile through HAProxy on a router and wstunnel in Docker connects,
  answers the server's liveness checks and renews its keys. A new paragraph explains the MTU:
  the phone-to-proxy leg is TCP, so nothing is fragmented there, and the default MTUs fit the
  UDP hop from wstunnel to the VPN server.

## 1.15.4 (2026-11-22)

### Added
- **Unmasked frames** in the WebSocket relay settings (provisioning file:
  `network.transport.maskFrames: false`). A wstunnel server started without
  `--websocket-mask-frame` forwards the app's frames without unmasking them, so the VPN server
  receives scrambled data and never answers. With the option on, the app masks with an all-zero
  key: the frames stay valid and the data arrives unchanged. Off by default. Alternatively, add
  `--websocket-mask-frame` to the server.

### Changed
- Docs: the [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) adds
  `--websocket-mask-frame` to every server example. A new section lists the problems met
  setting up a real relay (HAProxy, wstunnel in Docker, IKEv2 on a router), with what was seen
  and the fix, and how to diagnose them.

## 1.15.3 (2026-11-21)

### Fixed
- **WebSocket relay errors show what the server answered.** A proxy that only asks for a client
  certificate (HAProxy `verify optional`) made every refusal read "asks for a client
  certificate", even when wstunnel had refused the path prefix or the target. The error now gives
  the HTTP answer and its usual cause, for example "HTTP 400, wrong path prefix in the URL, or
  the server doesn't allow the target …". The certificate is blamed only when TLS refused the
  connection; otherwise it is added as a hint.
- **UDP through the relay no longer drops after 10 s of silence.** wstunnel closes a UDP tunnel
  that has been quiet for 10 s unless the client says otherwise. VPN keepalives are slower than
  that (IKEv2 NAT-T: 20 s), so the tunnel reopened from a new port. The relay now asks wstunnel
  for its own idle timeout (3 minutes).

### Changed
- Docs: the [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) troubleshooting covers
  wstunnel's 400 answer and a VPN server that doesn't answer through the relay (firewall, IPsec
  addresses, server identity).

## 1.15.2 (2026-11-21)

### Fixed
- **WebSocket relay through a proxy where the client certificate is optional** (HAProxy
  `verify optional`, nginx `ssl_verify_client optional`). With no certificate chosen in the relay
  dialog, the app sent any certificate it could use, and the proxy refused one it couldn't
  verify. It now connects without a certificate first. Only if the server refuses does it retry
  with one, and it keeps sending it for the rest of the session. A certificate chosen with
  **Choose certificate** is still sent from the first connection.
- The "asks for a client certificate" error no longer hides other refusals: a wrong path (404) or
  password (401) shows its HTTP code.

### Changed
- Docs: the [reverse proxy guide](docs/websocket-relay-reverse-proxy.md) explains when a
  certificate is sent and has an HAProxy example with optional client certificates.

## 1.15.1 (2026-11-21)

### Changed
- Docs: [WebSocket relay behind a reverse proxy](docs/websocket-relay-reverse-proxy.md) now
  explains the network flow step by step (what each hop does and sees), and adds a Docker
  Compose deployment (WireGuard + wstunnel, or wstunnel alone in front of an existing VPN server
  such as a router).

## 1.15.0 (2026-11-21)

### Added
- **Client certificates for the WebSocket relay.** When the relay's server (for example a
  reverse proxy doing mutual TLS) asks for a client certificate, the app picks one installed on
  the phone automatically: one it may use and that the server's CA list accepts. The key stays in
  the phone's keystore. **Choose certificate** in the relay dialog gives the app access to a
  certificate once and tries it first. The provisioning file takes it as
  `network.transport.clientCertAlias`.
- Docs: [WebSocket relay behind a reverse proxy](docs/websocket-relay-reverse-proxy.md) (wstunnel
  with Caddy or nginx, basic auth, client certificates) and a
  [full provisioning file example](docs/full-example.vpnconf.json) with every key.

### Changed
- Home ⋮ **WebSocket relay** is listed for every WireGuard, OpenVPN and IKEv2 profile. For a
  managed profile, or while connected, it shows the settings and why they can't change, instead
  of being hidden.

## 1.14.2 (2026-11-21)

### Fixed
- **Large font sizes** (checked at 200%):
  - The Pathfinder logo on Home no longer breaks into "Path / find / er". When Import and Settings
    leave too little room, only the shield is shown.
  - The connect button's label ("Tap to disconnect") wraps inside the button instead of being cut
    off at its edge.
  - The protocol badge on Home shows the whole code ("OVPN", not "OVP").
  - Screen titles such as **Connection history** break between words, not mid-word.
  - Times in the connection history stay on one line.

## 1.14.1 (2026-11-20)

### Fixed
- **Battery:** with Home left open and the screen off, the health check box on Home kept waking
  the app every second. It now updates only while Home is visible (measured on a phone: main
  thread wakeups with the screen off went from about 4.7 to 0.2 a second).
- **Contrast:** secondary, amber and error text in dialogs and menus was below 4.5:1. Dialogs and
  menus now use a slightly darker (dark theme) or lighter (light theme) surface, so all their text
  reaches 4.5:1 or more.
- **Touch targets:** choice, checkbox and switch rows in the firewall rule dialog, the profile
  wizard, the export and WebSocket relay dialogs, the failover group editor and split tunneling are
  now at least 48 dp tall.
- **TalkBack:** the firewall's **Block everything else** row is read as one switch, and each rule's
  switch says which rule it turns on or off. The protocol badge on Home is skipped (the row already
  names the protocol), and at very large font sizes its code no longer overflows the badge.
- The import history said "3 imported, 1 failover group(s) updated profile(s)"; each count now
  names what it counts.

## 1.14.0 (2026-11-20)

### Added
- **Files encrypted for your organization's key.** A provisioning file can be encrypted for an
  X25519 key (HPKE) instead of a password. The MDM delivers the private key in the new managed key
  `provisioning_decryption_key` (several keys while rotating), and the app then opens such files
  without asking, in the provisioning folder and in **Import a file**. A folder file that arrives
  before the key waits in the folder and is read as soon as the key is set. Folder files still
  wait for **Apply** unless they are also signed.
- New managed key `provisioning_require_encryption`: folder files and files picked in **Import a
  file** must be encrypted (for the organization key or with a password); clear-text files are
  refused with the reason in the history. The managed payload is not affected.
- Settings shows both policies in the managed section.
- `vpnconf`: `keygen --encryption` makes a key pair, `encrypt FILE --to PUB.pem` encrypts for it,
  and `decrypt`/`check` take `--key KEY.pem`. Keys made by `openssl genpkey -algorithm X25519`
  work too.

## 1.13.0 (2026-11-20)

### Added
- **ZeroTier**: a new protocol in the wizard (Add → ZeroTier). Enter the 16-digit network ID;
  "Send all traffic through the network" (off by default) accepts the network's default route,
  "Use the network's DNS" (on) its DNS servers. Advanced settings accept public routes, moons
  and a custom planet (your own root servers). Built on the open-source ZeroTier One core.
- Home → ⋮ **Device ID** on a ZeroTier profile shows the ID the network admin authorizes
  (ZeroTier Central: Members), with Copy, even before the first connection. On a private
  network the first connection stops with "not authorized" and the same ID.
- The firewall and ad blocking work on ZeroTier connections.
- Provisioning files and managed payloads take a `zerotier` block (`networkId`, `allowDefault`,
  `allowGlobal`, `allowDns`, `planet`, `moons`), and `allowed_protocols` accepts `zerotier`.
  Exports keep it; the other device joins as a new member to authorize. SSO-protected networks
  aren't supported yet.

## 1.12.0 (2026-11-20)

### Added
- **WebSocket relay** (Home → ⋮ **WebSocket relay**): a WireGuard, OpenVPN or IKEv2 profile can
  travel inside a WebSocket (`wss://`) to a stock [wstunnel](https://github.com/erebe/wstunnel)
  server, which passes it on to the VPN server. This gets through networks that only let HTTPS
  out, and works behind a CDN. Enter the server URL (its path is the server's secret prefix);
  optionally a target other than the profile's server, UDP or TCP, the TLS name behind a CDN, a
  server key pin, a user name and password, and extra headers. **Test** checks that the server
  accepts the connection. The profile's row then reads "via WebSocket". Always-on, lockdown and
  the kill switch work as before, and only this app can use the relay.
- While connected through a relay, Home shows it under the health checks: the relay server,
  where it connects, reconnects and the last error. The connection history notes when the relay
  starts and, if it had trouble, when it ends.
- Provisioning files and managed payloads take the relay as `network.transport` (`type`
  `websocket`, `url`, `target`, `mode`, `sni`, `headers`, `serverCertPin`, `pingSec`,
  `username`, `password`); exports keep it. The `.conf`, `.ovpn` and `.sswan` exports can't hold
  it, and the export dialog says so.

## 1.11.1 (2026-11-15)

### Fixed
- When an MDM installs the app, makes it the always-on VPN and sends the profiles through the
  managed configuration, the VPN now connects by itself. Android started the VPN before the
  profiles were imported, so it stopped with "No connect target" until someone opened the app
  and tapped Connect; it now waits for the default connection and connects as soon as it exists.
- As always-on VPN, a profile or failover group that can't connect keeps retrying instead of
  giving up after its first round, since Android never restarts an always-on VPN that stopped.

## 1.11.0 (2026-11-15)

### Added
- The default connection can be given by name: the managed `default_connect_target` key and a
  provisioning file's `settings.defaultConnectTarget` accept a profile or failover group id or
  name (`Office`, `group:Failover`, `profile:wg-office`; names ignore case). A name that doesn't
  exist yet is applied as soon as a profile or group with that name arrives.
- A notification ("Some profiles or groups were not imported") when an import leaves out
  profiles or groups because their name is taken; tapping it opens the Import screen.

### Changed
- Profile and failover group names are now unique together, ignoring case. The wizard and the
  group editor ask for another name when one is taken, and **Clone** picks a free one. In a
  provisioning file or managed payload, the first profile or group with a name wins: later ones
  with the same name, and ones whose name a profile or group already on the phone has, are left
  out and listed in the Import history. The approval screen for folder files lists them too.

## 1.10.0 (2026-11-14)

### Added
- **Tailscale** mesh networks (**Add profile → Tailscale**): give the phone a name and tap
  **Sign in** to join your tailnet with your Tailscale account in the browser. **Manual setup**
  takes a Headscale or other control server URL and an auth key, which joins the phone without
  signing in. Connected, the phone gets its 100.x address and MagicDNS names. Home → ⋮ **Sign in
  with browser** works for Tailscale as for NetBird. Provisioning files take a `tailscale` block
  (`controlUrl`, `authKey`, `deviceName`) and the managed `allowed_protocols` key accepts
  `tailscale`. Firewall and ad blocking don't apply to Tailscale profiles.

### Changed
- All screen, notification, tile and widget text now comes from Android string resources, the
  first step towards French and other languages. The text itself is unchanged; messages from
  the VPN engines and file checks are still English only.

## 1.9.1 (2026-11-13)

### Fixed
- After signing in to NetBird in the browser, the app comes back by itself (to the wizard, or to
  the connection that asked for the sign-in) instead of leaving you on NetBird's "You can now
  close this window" page. Sign-in pages now open in a browser tab inside the app.
- Adding a profile while a VPN is running no longer makes it the default connection. The default
  is what Home outlines and what always-on VPN and the tile connect, so a reconnect could switch
  to the new profile, even where your organization locks switching. A new profile now becomes the
  default only while no VPN runs and switching is allowed; otherwise tap it on Home to switch.

## 1.9.0 (2026-11-13)

### Added
- **NetBird** mesh networks (**Add profile → NetBird**): give the phone a name and tap **Sign in**
  to join with your NetBird account in the browser. **Manual setup** takes a self-hosted server
  URL and a setup key, which joins the phone without signing in. The phone then reaches your other
  peers and the networks they route, directly or through NetBird's relays. Home → ⋮ → **Sign in
  with browser** joins an existing profile again with your account. Provisioning files have a
  `netbird` block (server, setup key, device name), and the managed key `allowed_protocols` accepts
  `netbird`. Firewall and ad blocking don't apply to NetBird connections yet.
- The **New profile** page shows each protocol's official logo.

### Changed
- WireGuard and NetBird now share one native library. The app is larger: NetBird adds about 40 MB.

## 1.8.0 (2026-11-13)

### Added
- **Block everything else** (**Settings → Firewall**, top of the screen): only traffic an *Allow*
  rule matches gets through, and new incoming connections are dropped. DNS lookups to the VPN's
  DNS servers and the app's own connections (health checks, DNS over HTTPS, blocklist updates)
  still work; a *Ping* health check needs an *Allow* rule. Changing it reconnects. Provisioning
  files set it with `firewallDefault` (`allow` / `block`); the managed key `firewall_default`
  locks it.

## 1.7.0 (2026-11-13)

### Added
- **Automatic connection** (**Settings → Automatic connection**): connect on Wi-Fi networks you
  don't trust and on mobile data, and disconnect on trusted Wi-Fi. Add trusted networks by name,
  with **Trust the current Wi-Fi**, or with **Choose from nearby networks**. Works while the app is
  closed. Needs location set to "Allow all the time" to read Wi-Fi names, and never disconnects
  while *Block connections without VPN* is on. Managed keys `auto_connect_untrusted_wifi`,
  `auto_connect_mobile_data`, `disconnect_on_trusted_wifi` and `trusted_wifi_ssids`.
- **Connection history** (**Settings → Troubleshooting → Connection history**): when the VPN
  connected, failed over, lost its health checks, dropped or gave up, and why, plus what the
  automatic connection rules did.
- **Share diagnostics** on the history screen: a zip for support with versions, settings, your
  organization's configuration, profiles without keys, both histories and the engine logs. Keys,
  passwords and user names are removed.
- **Export one profile** (Home → ⋮ → **Export**): a WireGuard `.conf` or QR code, an OpenVPN
  `.ovpn`, a strongSwan `.sswan`, or a Pathfinder file (optionally password-protected).
- **SSL VPN sign-in**: one-time codes, a second password and missing user names or passwords are
  asked while connecting (or through a *Sign-in needed* notification); web sign-in (SAML / single
  sign-on) opens in the app. Client certificates as PKCS#12 files in the wizard and in
  provisioning files (`sslvpn.pkcs12`, `pkcs12Password`). The user name and password are now
  optional.
- **Client certificates** (**Settings → Troubleshooting**): the certificates your profiles use,
  with expiry and whether the app can use them; **Check a certificate on this device** opens
  Android's list of installed certificates.

### Changed
- **Settings** is now a menu in groups (Appearance, Security, Connection, Filtering,
  Troubleshooting); each row shows its current value and opens its own page.
- **Block DNS-over-HTTPS servers** also blocks the well-known DoH servers by address (Google,
  Cloudflare, Quad9, OpenDNS, AdGuard, Mullvad and others), for apps that skip the name lookup.
  HTTPS to them is refused; plain DNS to them still works and is filtered.
- **Text fields** have a visible border before you tap them, in both themes.

### Fixed
- **Choose from nearby networks** showed an empty list while location was off; it now says so and
  offers **Turn on location**, and **Scan again** works.

## 1.6.1 (2026-11-13)

### Added
- **Managed key `app_lock`** (`user`, `off`, `changes`, `open`): your organization can set the
  app lock; **Settings → App lock** then shows the choice greyed out with "Set by your
  organization." It needs a device screen lock, so require a passcode in the device policy.

## 1.6.0 (2026-11-13)

### Added
- **App lock** (**Settings → App lock**): asks for your fingerprint, face or screen lock either
  **to change settings, profiles and sign-in details** (connecting and switching stay free) or
  **to open the app** (also hidden in the recent apps view on Android 13 and later). One unlock
  lasts until the app has been out of sight for a minute; widgets, the Quick Settings tile and the
  notification never ask. Needs a screen lock in Android settings.
- **Screen protection**: the profile wizard, **Sign-in details** and the Import screen's password
  dialogs can't be captured in screenshots or screen recordings, and are hidden in the recent apps
  view.

## 1.5.0 (2026-11-13)

### Added
- **Post-quantum key exchange for IKEv2**: the IKEv2 form's **Advanced settings** has
  **Post-quantum key exchange (ML-KEM)**: Off, **When the server supports it** (falls back to the
  classic exchange) or **Required**. It adds ML-KEM-768/1024 after X25519 (RFC 9370), so recorded
  traffic stays safe from a future quantum computer; the server needs strongSwan 6 or another
  server with ML-KEM. Provisioning files set it with `ikev2.postQuantum` (`off`, `prefer`,
  `require`). OpenVPN and SSL VPN already offer the hybrid X25519MLKEM768 in TLS 1.3; see the
  security notes for each protocol.
- **OpenVPN import warning** when `tls-groups` or `tls-version-max` in the file rule out the
  post-quantum key exchange.

### Fixed
- **IKEv2 servers that accept none of the offered algorithms** were reported as "Authentication
  failed". The error now says so and points to the proposals and the post-quantum setting.

## 1.4.0 (2026-11-13)

### Added
- **Password-protected provisioning files**: **Home → Import → Export to a file** first offers a
  password (8 characters or more, typed twice); the exported file is then encrypted (PBKDF2-SHA256,
  AES-256-GCM) instead of holding your keys in clear text. **Import a file** asks for the password,
  and an encrypted file in the provisioning folder shows **Enter password** on its card, then what
  it changes before you apply it. The format is documented in the provisioning file reference.
- **`vpnconf` command line** for administrators (`./gradlew :tools:vpnconf:jar`, then
  `java -jar vpnconf.jar`): encrypt and decrypt files, `check` what the app would import, and
  `keygen`, `sign` and `verify` for `provisioning_signing_key`.

## 1.3.0 (2026-11-13)

### Fixed
- **Files planted in the provisioning folder**: any app can create files in `Documents/` without a
  permission, and the app used to apply every `*.vpnconf.json` there silently. A planted file could
  add a profile and make it the default, send all DNS lookups to its own server or turn off the
  kill switch. New folder files now wait on **Home → Import** (with a notification) and list what
  they would change; tap **Apply** or **Don't apply**. Files picked with **Import a file** and the
  managed `provisioning_payload` are unchanged.

### Added
- **Managed key `provisioning_signing_key`**: a PEM public key (EC P-256, RSA or Ed25519). Folder
  files signed with it (`<file>.sig`, from `openssl dgst -sha256 -sign`) apply on their own, and
  unsigned ones are refused. See the provisioning file reference, "Signing".
- **OpenVPN import warning** when nothing checks that the server certificate belongs to a server
  (`remote-cert-tls server`, `verify-x509-name` or `peer-fingerprint`): any other client of the
  same VPN could then pose as the server.
- **Security notes** (`docs/security.md`): known VPN client weaknesses (TunnelVision, TunnelCrack,
  IPv6 and DNS leaks) and where the app stands, Android leaks no app can fix, and bundled library
  versions.

## 1.2.0 (2026-11-13)

### Added
- **Block DNS-over-HTTPS servers** (Settings → Filtering → Ad blocking): blocks the names of
  well-known public DoH servers (Google, Cloudflare, Quad9, OpenDNS, AdGuard, NextDNS, Mullvad and
  others) and tells Firefox to keep its own DoH off, so browsers and apps with "secure DNS" fall
  back to the DNS the ad blocker filters. Your chosen filtering DNS stays reachable. Also
  `dnsFilter.blockDoh` in provisioning files and the managed key `dns_block_doh` (`user`, `on`,
  `off`).
- **Switch while connected** (Home): tap another profile or group to highlight it and get its own
  **Connect** button, then tap it to move straight there; traffic stays blocked until the new one
  connects. Tap the row again to cancel.

### Changed
- Firewall docs point to the new DoH switch for apps that bring their own DNS over HTTPS.

## 1.1.1 (2026-11-13)

### Fixed
- **DNS leak while the kill switch blocks**: during a reconnect, a failover or "stay blocked",
  Android sent every app's DNS queries to the Wi-Fi or mobile network's resolver, even with
  **Block connections without VPN** on (47 of 48 test lookups on a phone). DNS now goes
  nowhere while traffic is blocked; only the app's own lookups of VPN server names are answered.
  The same fix covers IKEv2 re-authentication.
- **Switching while connected**: switching to another profile or group now blocks traffic until
  the new one connects, even with the kill switch off, instead of letting it out unprotected.
- **One VPN through switches**: the blocking tunnel now covers the same apps as the real one, so
  Android keeps a single VPN connection from blocking to connected instead of rebuilding it at
  every switch or failover.
- **Firewall host rules and ad blocking**: DNS over TCP (port 53) and DNS over TLS (port 853) are
  refused while they are on, so lookups can no longer get past them that way. A Private DNS set to
  a specific provider stops resolving while they are on; *Automatic* keeps working.
- **App rules**: when Android can't yet tell which app a connection belongs to, its packets are
  held back for up to 3.5 seconds instead of passing a rule meant for that app.

### Changed
- **Settings → Filtering → Firewall** docs list the limits: DNS over HTTPS and hard-coded
  addresses get past host-name rules, and app rules don't cover ping (ICMP).

## 1.1.0 (2026-11-12)

### Added
- **Export** (Home → Import → Export to a file): writes your profiles, failover groups, firewall
  rules, ad blocking, default connection and kill switch as a provisioning file
  (`pathfinder-<date>.vpnconf.json`) that "Import a file" or the provisioning folder reads on
  another device. Keys and passwords are in clear text. Profiles and rules from your organization
  are left out; certificates from Android's credential store are referenced by alias only.
- **Managed keys** `block_on_stop` (`user`, `on`, `off`) and `hide_launcher_icon` (`user`, `hide`,
  `show`) lock "Stay blocked when no profile works, until you disconnect" and "Hide from the home
  screen and app list". `hide` wins over `app_icon`.

## 1.0.2 (2026-11-12)

### Added
- **Reconnect after a force stop**: Android never restarts a force-stopped always-on VPN. The app
  now reconnects as soon as anything starts it again (opening it, a widget, the tile). The docs
  list the MDM policies that block force stop (`setUserControlDisabledPackages`, Knox).

## 1.0.1 (2026-11-12)

First fixes from testing against a real server on a phone (Android 17).

### Fixed
- **Servers on the local network** (Android 17): the app now asks for the local network
  permission. Without it every packet to a LAN server failed (`sendmsg: operation not permitted`),
  so a VPN server on the home network never connected.
- **OpenVPN with a client certificate** from Android's credential store: TLS 1.3 servers failed
  ("RSA padding mode not supported by management-client <pss>"). Signatures now use standard
  algorithms (e.g. SHA256withRSA/PSS), which MDM-enrolled keys also allow.
- **OpenVPN routes**: every pushed route was treated as excluded from the VPN, so a pushed
  default route sent nothing through the tunnel ("Your internet access is blocked").
- **Health checks** could run far past their time limit on a dead tunnel (DNS lookups cannot be
  interrupted): every check now gives up after 10 seconds, and name checks skip Android's DNS
  cache.
- Switches that are off now show their knob.

### Added
- **Ping** health check: an address or name must answer an ICMP echo through the VPN.
- **Seconds between checks** and **Failed checks before switching** per failover group (also
  `checkIntervalSec` and `failuresBeforeLost` in provisioning files), for faster switching.
- A **health box** under the graph on Home: the check, when it last passed, and while it fails,
  how many failures and about how long until the group switches.
- **Hide from the home screen and app list** (Settings → App icon): the app keeps running and
  opens from Android Settings → Apps → Pathfinder VPN, a long press on the Quick Settings tile, or
  the notification.

### Changed
- The failover group editor is split into numbered cards: profiles, health check, connecting,
  while connected, returning to a higher profile. The docs explain "Seconds per attempt" versus
  "Seconds between checks".

## 1.0.0 (2026-11-12)

First release. Android 11 or later, 64-bit devices (arm64-v8a, x86_64).

### Protocols
- **WireGuard**: wireguard-go built from source; import a `.conf` file or QR code, or enter the
  settings, with key pair generation.
- **OpenVPN 2.7**: `.ovpn` import with inline certificates, user name and password, client
  certificates from Android's credential store.
- **IPsec / IKEv2** (strongSwan 6.1): pre-shared key, EAP-MSCHAPv2, EAP-MD5, EAP-TLS,
  certificate, certificate + EAP, MOBIKE; `.sswan` import.
- **SSL VPN** (OpenConnect 9.21): AnyConnect / ocserv, Fortinet, GlobalProtect, Pulse / Ivanti,
  F5, Array; user name and password, server certificate pinning.

### Connections
- Failover groups: ordered profiles, health checks (handshake, HTTP, DNS), retry and fail-back
  policies.
- Kill switch, including "stay blocked until you disconnect".
- Per-app and per-route split tunneling, LAN access.
- Throughput graph while connected.

### Privacy
- Ad blocking with a filtering DNS (plain or DNS-over-HTTPS) or local blocklists, with allow and deny lists.
- Firewall rules per app, protocol, address or host name, and port.
- Discreet launcher icons with a neutral notification.

### Management
- Provisioning files (`*.vpnconf.json`) from a watched folder, with import history.
- Android managed configuration: inline provisioning payload, locked profiles, allowed
  protocols, kill switch, split tunnel, ad blocking and firewall policies, theme and icon.
- Edit, clone, enable/disable and bulk actions for profiles.

### Interface
- Compass Shield design: dark and light themes, connect button, home-screen widgets (small,
  medium, large) and a Quick Settings tile.

### Known limitations
- Tested on an Android 14 emulator; connections to real servers of each protocol still need
  field testing.
- SSL VPN: no OTP, second password, SAML/SSO or client certificates yet.
- Provisioning files are not encrypted yet (the `encryption.alg` must be `none`); they are
  deleted after import by default.
- `settings.autoConnectOnBoot` in provisioning files is ignored; use the managed
  `auto_connect_on_boot` key or Android's always-on VPN.
