# Changelog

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
