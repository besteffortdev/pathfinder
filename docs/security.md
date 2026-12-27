# Security notes

How Pathfinder VPN protects traffic, keys and settings, and what Android does not let it control.

## Traffic

| Risk | How the app handles it |
|---|---|
| **Routes from the local network** pulling traffic out of the tunnel. | Android ignores routes pushed by DHCP, so they can't bypass the VPN. |
| **"Allow LAN access" exempting too much.** | It exempts only fixed private, link-local and multicast ranges (`10/8`, `172.16/12`, `192.168/16`, `169.254/16`, `224/4`, `fc00::/7`, `fe80::/10`, `ff00::/8`), never the network's own prefix. The VPN's own DNS servers are kept in the tunnel, even with an address in these ranges. |
| **Traffic to the VPN server's address** going outside the tunnel. | Engines reach their servers through protected sockets, so no route ever exempts the server address. |
| **IPv6 leaks** from a tunnel that only carries IPv4. | Android blocks an address family the VPN doesn't configure. Only a profile that routes part of the traffic (WireGuard `AllowedIPs` that aren't a full tunnel, or **Only these addresses**) lets the other family use the normal network, as intended. |
| **DNS leaks** during reconnects, failover and blocking. | Blocking tunnels answer DNS themselves, and a switch keeps the running tunnel in place until the new one is up. See [Kill switch](settings.md#kill-switch). |
| **An OpenVPN server that isn't checked**: without `remote-cert-tls server`, `verify-x509-name` or `peer-fingerprint`, any certificate from the same CA is accepted as the server. | The import warns about such files. The setting itself belongs in the file. |

## Keys and settings

| Risk | How the app handles it |
|---|---|
| **Untrusted provisioning files**: any app can create files in `Documents/`. | Folder files wait for the user's approval, or need the organization's signature (`provisioning_signing_key`). See [Importing](importing.md#provisioning-folder). |
| **Clear-text keys in files**: provisioning files and exports hold every key. | Exports and files can be protected with a password (PBKDF2-SHA256, AES-256-GCM), or encrypted for an organization key the MDM delivers (HPKE, X25519); `provisioning_require_encryption` refuses clear-text files. See [Password protection](provisioning-file.md#password-protection) and [Organization key](provisioning-file.md#organization-key). |
| **Someone else using the unlocked phone** to read keys or change the VPN. | Optional **App lock** (biometrics or the device screen lock) for changes or for opening the app. See [App lock](settings.md#app-lock). |
| **Screenshots and screen recording** of keys. | Screens and dialogs that show keys or passwords block screenshots, screen recording and the recents thumbnail. |
| **Backups** of keys. | Backups and device-to-device transfer exclude all app data; secrets are encrypted with an Android Keystore key that never leaves the device. |
| **Other apps controlling the VPN**. | The VPN service and tile accept only the system; the widget receivers only redraw, and widget taps go through the app's own private intents. The launcher entries only open the app. |
| **Sharing support information.** | The default report contains version and device information plus event times and types. Only a confirmed detailed report collects profiles, messages and logs. Filtering is best effort. See [Connection history and diagnostics](settings.md#connection-history-and-diagnostics). |
| **Location access** for Wi-Fi rules. | Asked only when automatic connection by Wi-Fi name is turned on; used to read the network name, never stored or sent. |
| **SAML sign-in** in the app's WebView. | Runs in a screen that blocks screenshots; the VPN cookie goes only to OpenConnect, and the identity provider keeps its own sign-in cookies in the app as a browser would. Codes and second passwords are never saved. |

## Post-quantum key exchange

| Protocol | In the app |
|---|---|
| IKEv2 | Opt-in per profile: **Post-quantum key exchange** in the form, `postQuantum` in the provisioning file. Adds ML-KEM-768/1024 after X25519; "prefer" falls back to the classic exchange, "require" refuses servers without it. |
| OpenVPN | On by default: TLS 1.3 offers the hybrid X25519MLKEM768 group first; the server decides. The import warns when `tls-groups` or `tls-version-max` rule it out. |
| SSL VPN | On by default, as for OpenVPN; the gateway decides. |
| WireGuard | Not in the protocol. A preshared key (`PresharedKey`) per peer adds a symmetric secret. |

## Android limits

The app can't fix these:

- **Accessibility services** can read the text of every screen, including those that block
  screenshots. Android grants them separately.
- **QUIC connection close** (Android 16 and later): any app can have the system send a small UDP
  packet outside the VPN, even with **Block connections without VPN**.
- **Connectivity checks**: Android checks each network outside the VPN (captive portal detection),
  even in lockdown. They reveal that the device is online, nothing about the traffic.
- **Same-network probing**: an attacker on the same Wi-Fi can probe for the VPN's address and, in
  theory, inject into tunneled TCP connections. The fix belongs in the Android kernel.

## Enterprise assurance

Pathfinder makes no FIPS validation claim. See the [FIPS 140-3 assessment and reliability test plan](enterprise-assurance.md) for deployment requirements and evidence still needed.

## Bundled libraries

| Component | Version |
|---|---|
| OpenVPN | 2.8 development snapshot (via ics-openvpn, 2026-11-03) |
| OpenSSL (OpenVPN, OpenConnect, strongSwan) | 4.1.0 |
| strongSwan | 6.1.0 |
| OpenConnect | 9.21 |
| libxml2 | 2.15.4 |
| Go (wireguard-go, NetBird, Tailscale) | 1.27.4 |
