# Security notes

Known weaknesses of VPN clients, and where Pathfinder VPN stands on each. Last reviewed
2026-11-13 (version 1.2.0).

## Attacks on VPN clients in general

| Issue | Status |
|---|---|
| **TunnelVision** (CVE-2024-3661): a rogue DHCP server pushes routes (option 121) that pull traffic out of the tunnel. | Not affected: Android ignores DHCP option 121. |
| **TunnelCrack LocalNet** (CVE-2023-36672, CVE-2023-35838): a rogue Wi-Fi hands out a public range as the "local network", and "allow LAN" exempts it. | Not affected: **Allow LAN access** exempts only fixed private, link-local and multicast ranges (`10/8`, `172.16/12`, `192.168/16`, `169.254/16`, `224/4`, `fc00::/7`, `fe80::/10`, `ff00::/8`), never the network's own prefix. |
| **TunnelCrack ServerIP** (CVE-2023-36673, CVE-2023-36671): a spoofed DNS answer for the VPN server makes the client route a victim address outside the tunnel. | Not affected: engines reach their servers through protected sockets, so no route ever exempts the server address. OpenVPN's server host route is compiled out on Android. |
| **IPv6 leaks**: a tunnel that only carries IPv4 lets IPv6 out. | Not affected: Android blocks an address family the VPN doesn't configure. Only a profile that routes part of the traffic (WireGuard `AllowedIPs` that aren't a full tunnel, or **Only these addresses**) lets the other family use the normal network, as intended. |
| **DNS leaks** during reconnects, failover and blocking. | Fixed in 1.1.1: blocking tunnels answer DNS themselves. See [Kill switch](settings.md#kill-switch). |
| **TLS server impersonation** in OpenVPN: without `remote-cert-tls server`, `verify-x509-name` or `peer-fingerprint`, any client certificate from the same CA is accepted as the server. | The import warns about such files. The setting itself belongs in the file. |
| **Untrusted provisioning files**: any app can create files in `Documents/` without a permission. | Folder files wait for the user's approval, or need the organization's signature (`provisioning_signing_key`). See [Importing](importing.md#provisioning-folder). |
| **Clear-text keys in files**: provisioning files and exports hold every key. | Exports and files can be protected with a password (PBKDF2-SHA256, AES-256-GCM), or encrypted for an organization key the MDM delivers (HPKE, X25519); `provisioning_require_encryption` refuses clear-text files. See [Password protection](provisioning-file.md#password-protection) and [Organization key](provisioning-file.md#organization-key). |
| **Someone else using the unlocked phone** to read keys or change the VPN. | Optional **App lock** (biometrics or the device screen lock) for changes or for opening the app. See [App lock](settings.md#app-lock). |
| **Screenshots and screen recording** of keys (other apps' screen capture, cloud screenshot sync, recents thumbnails). | Screens and dialogs that show keys or passwords set FLAG_SECURE. Accessibility services can still read their text; Android grants those separately. |
| **Backups** of keys. | Backups and device-to-device transfer exclude all app data; secrets are encrypted with an Android Keystore key that never leaves the device. |
| **Other apps controlling the VPN**. | The VPN service and tile accept only the system; the exported widget receivers only redraw, and widget taps go through the app's own private intents. The launcher entries only open the app. |
| **Diagnostics bundles** leaking secrets. | Stored keys, passwords and user names are replaced wherever they appear; private keys and key-, password-, token- and cookie-like values are removed. Server names and addresses stay. See [Connection history and diagnostics](settings.md#connection-history-and-diagnostics). |
| **Location access** for Wi-Fi rules. | Asked only when automatic connection by Wi-Fi name is turned on; used to read the network name, never stored or sent. |
| **SAML sign-in** in the app's WebView. | Runs in a FLAG_SECURE screen inside the app; the VPN cookie goes only to OpenConnect, and the identity provider keeps its own sign-in cookies in the app as a browser would. Codes and second passwords are never saved. |

## Post-quantum key exchange

Traffic recorded today could be decrypted once a large quantum computer breaks the classic key
exchange ("harvest now, decrypt later"). Where each protocol stands:

| Protocol | Status |
|---|---|
| IKEv2 | Opt-in per profile: **Post-quantum key exchange** in the form, `postQuantum` in the provisioning file. Adds ML-KEM-768/1024 after X25519 (RFC 9370); "prefer" falls back to the classic exchange, "require" refuses servers without it. Needs strongSwan 6 or another server with ML-KEM. |
| OpenVPN | On by default: TLS 1.3 offers the hybrid X25519MLKEM768 group first (OpenSSL 4). The server decides; it needs OpenSSL 3.5 or later. The import warns when `tls-groups` or `tls-version-max` rule it out. |
| SSL VPN | On by default, as for OpenVPN; the gateway decides. |
| WireGuard | No ML-KEM in the protocol. A preshared key (`PresharedKey`) per peer, distributed out of band, adds a symmetric secret a quantum computer can't recover. |

## Android limits no app can fix

- **QUIC connection-close leak** (Android 16, reported by Mullvad, May 2026): any app can have the
  system send a small UDP packet outside the VPN, even with **Block connections without VPN**.
  Google won't fix it. Mullvad's post gives an `adb` command that turns the feature off until the
  next system update.
- **Connectivity checks**: Android checks each network outside the VPN (captive portal detection),
  even in lockdown. They reveal that the device is online, nothing about the traffic.
- **CVE-2019-14899**: an attacker on the same Wi-Fi can probe for the VPN's address and, in theory,
  inject into tunneled TCP connections. The fix belongs in the kernel's reverse-path filtering.

## Bundled libraries

| Component | Version | Notes |
|---|---|---|
| OpenVPN | 2.8 development snapshot (via ics-openvpn, 2026-11-03) | Includes the 2026 fixes (e.g. CVE-2026-11771, NTLM proxy). |
| OpenSSL (OpenVPN, OpenConnect, strongSwan) | 4.1.0 | Five low-severity issues announced 2026-11-10 (QUIC, AES-GCM-SIV, CMS); 4.1.1 is due 2026-12-01. Update then. |
| strongSwan | 6.1.0 | Fixes the September 2026 batch, including CVE-2026-78135 (Child SA before authentication). |
| OpenConnect | 9.21 | No open client advisories known. |
| libxml2 | 2.15.4 | Fixes CVE-2026-86137 to 86144 and CVE-2026-11979. |
| wireguard-go / Go | Go 1.27.4 | `govulncheck`: no vulnerable code reached. `golang.org/x/crypto` and `x/net` are old, but the affected code (SSH, HTML) isn't used. |

To check again: `govulncheck` in `tunnel/golib/src/main/go` (Android target, NDK clang as
`CC`), plus the advisory pages of each project above.
