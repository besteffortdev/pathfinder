<p align="center"><img src="docs/images/logo-banner.svg" alt="Pathfinder VPN logo"></p>

# Pathfinder VPN

An Android VPN client for WireGuard, OpenVPN, IPsec/IKEv2, SSL VPN (AnyConnect, Fortinet,
GlobalProtect, Pulse, F5, Array) and NetBird, Tailscale (or Headscale) and ZeroTier mesh networks, built so it can be provisioned and locked down by an MDM.

- **Seven protocols, one app.** Every engine runs inside the app's own VPN service, so the kill
  switch and split tunneling work the same for all of them, and ad blocking and the firewall for
  all but NetBird and Tailscale.
  - <img src="docs/images/protocols/wireguard.svg" width="24" height="24" alt=""> **WireGuard**:
    wg-quick files, QR codes, or servers straight from a Mullvad or Proton VPN account.
  - <img src="docs/images/protocols/openvpn.svg" width="24" height="24" alt=""> **OpenVPN**:
    `.ovpn` files, with a user name and password or a device certificate.
  - <img src="docs/images/protocols/ipsec.svg" width="24" height="24" alt=""> **IPsec / IKEv2**:
    strongSwan with six sign-in methods, `.sswan` files and post-quantum key exchange.
  - <img src="docs/images/protocols/ssl.svg" width="24" height="24" alt=""> **SSL VPN**:
    AnyConnect, Fortinet, GlobalProtect, Pulse, F5 and Array through OpenConnect, with SAML sign-in.
  - <img src="docs/images/protocols/netbird.svg" width="24" height="24" alt=""> **NetBird**:
    NetBird cloud or a self-hosted server, with a setup key or a browser sign-in.
  - <img src="docs/images/protocols/tailscale.svg" width="24" height="24" alt=""> **Tailscale**:
    tailscale.com or your own Headscale server.
  - <img src="docs/images/protocols/zerotier.svg" width="24" height="24" alt=""> **ZeroTier**:
    join a network by its id, with optional default route and DNS.
- **Failover groups.** Try several profiles in order, with health checks and optional fail-back.
- **Provisioning without taps.** Drop a `*.vpnconf.json` file in a folder, or push it through
  Android managed configurations (SOTI, Knox Manage, Intune, Workspace ONE…).
- **WebSocket relay.** Carry a WireGuard, OpenVPN or IKEv2 profile inside a WebSocket to a
  [wstunnel](https://github.com/erebe/wstunnel) server, for networks that only let HTTPS out or
  to hide behind a CDN. After a relay drops, Pathfinder keeps VPN routes in place, starts a
  fresh session through a relay and checks for return traffic before showing **Connected**.
- **Privacy tools.** Kill switch, per-app and per-route split tunneling, DNS ad blocking
  (filtering resolver or local blocklists), firewall rules per app, address and port.
- **Discreet mode.** Alternative launcher icons (Calculator, Notes, Weather, Utilities) with a
  neutral notification.
- **Widgets and Quick Settings tile** for one-tap connect, reconnect and profile switching.

Android 11 (API 30) or later. The app is sideloaded or pushed by an MDM; it is not on the Play Store.

## Screenshots

Taken on Android 17 with demo profiles.

| Home | Profiles | Provisioning file |
|:---:|:---:|:---:|
| <img src="docs/images/screenshot-home.png" alt="Home screen with the connect button and the Work failover group as default" width="240"> | <img src="docs/images/screenshot-profiles.png" alt="Profile list with one profile per protocol" width="240"> | <img src="docs/images/screenshot-import.png" alt="Import screen asking to apply a provisioning file" width="240"> |

| Settings | Ad blocking |
|:---:|:---:|
| <img src="docs/images/screenshot-settings.png" alt="Settings menu" width="240"> | <img src="docs/images/screenshot-adblock.png" alt="Ad blocking settings" width="240"> |

## Documentation

| Guide | For |
|---|---|
| [Importing configurations](docs/importing.md) | `.conf`, `.ovpn`, `.sswan`, QR codes, the provisioning folder, exporting |
| [Creating and managing profiles](docs/creating-profiles.md) | The add-profile wizard per protocol, editing, cloning, failover groups |
| [Settings and features](docs/settings.md) | Kill switch, split tunneling, ad blocking, firewall, appearance, widgets |
| [Provisioning file reference](docs/provisioning-file.md) | Every field of `*.vpnconf.json`, with a [full example](docs/full-example.vpnconf.json) |
| [Managed configuration (MDM)](docs/managed-configuration.md) | Keys an administrator can set remotely |
| [WebSocket relay behind a reverse proxy](docs/websocket-relay-reverse-proxy.md) | Server setup for the relay with Caddy or nginx terminating TLS |
| [Building from source](docs/building.md) | Toolchain, native builds, tests |
| [Security notes](docs/security.md) | How the app protects traffic and keys, Android limits, bundled library versions |
| [Enterprise assurance](docs/enterprise-assurance.md) | Enterprise Pilot build, FIPS validation requirements and reliability test plan |
| [Known limitations](docs/known-limitations.md) | Where traffic or DNS can still leave the VPN, Android limits, and what is untested |

## Quick start

1. Install the APK and open **Pathfinder VPN**.
2. Tap **Add profile**, pick the protocol and import your provider's file (or scan its QR code,
   or type the settings in).
3. Tap the profile to make it the default, then tap the round **Tap to connect** button and
   accept Android's VPN request the first time.

## Project status

All features above are implemented and tested on an emulator. Connections to real servers of
each protocol still need field testing; see `CLAUDE.md` for what was and was not tested per phase.

## License

GPL-2.0-or-later. The APK as a whole is GPLv2 because it contains GPLv2-only code (OpenVPN 2).
Bundled third-party components and their licenses are listed in
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
