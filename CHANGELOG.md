# Changelog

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

First fixes from testing against a real OPNsense server on a Galaxy S23 (Android 17).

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
