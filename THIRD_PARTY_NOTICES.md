# Third-party notices

Pathfinder VPN is GPL-2.0-or-later. The APK as a whole is distributed under GPLv2 because it
contains GPLv2-only code (OpenVPN). Bundled third-party code:

| Component | Used for | License | Source |
|---|---|---|---|
| OpenVPN 2.x (ics-openvpn fork) | OpenVPN engine (`libovpnexec.so`) | GPL-2.0-only, with the OpenSSL linking exception | `third_party/ics-openvpn/main/src/main/cpp/openvpn`, https://github.com/schwabe/openvpn |
| ics-openvpn build scripts | Native build of OpenVPN, OpenSSL, LZO, LZ4 | GPL-2.0-only | `third_party/ics-openvpn`, https://github.com/schwabe/ics-openvpn |
| OpenSSL 4.x (ics-openvpn fork) | TLS and crypto for OpenVPN | Apache-2.0 | `third_party/ics-openvpn/main/src/main/cpp/openssl` |
| LZO | OpenVPN compression | GPL-2.0-or-later | `third_party/ics-openvpn/main/src/main/cpp/lzo` |
| LZ4 (lib) | OpenVPN compression | BSD-2-Clause | `third_party/ics-openvpn/main/src/main/cpp/lz4` |
| strongSwan 6.1.0 (libstrongswan, libcharon, libipsec, Android libandroidbridge) | IKEv2 engine | GPL-2.0-or-later | Release tarball and tag archive from https://download.strongswan.org / https://github.com/strongswan/strongswan, fetched into `third_party/strongswan` by `:tunnel:ikev2:prepareStrongswan` |
| strongSwan Android helpers (`NetworkManager.java`, `SimpleFetcher.java`) | Used unchanged by the IKEv2 engine | GPL-2.0-or-later | Same strongSwan tag archive |
| Modified strongSwan files | `tunnel/ikev2/src/main/jni/libandroidbridge/backend/android_service.c` (PSK, EAP method, MOBIKE), `tunnel/ikev2/.../org/strongswan/android/logic/Scheduler.kt` (rewrite of `Scheduler.java`) | GPL-2.0-or-later | This repository; the changes are listed in each file |
| OpenSSL 4.x (ics-openvpn fork), second build | Crypto for strongSwan (`libcrypto`, linked into `libstrongswan.so`) | Apache-2.0 | `third_party/ics-openvpn/main/src/main/cpp/openssl` |
| OpenConnect 9.21 (libopenconnect, its JNI glue `jni.c` and Java binding `LibOpenConnect.java`, built-in JSON parser) | SSL VPN engine (`libopenconnect.so`) | LGPL-2.1-or-later (json/json.c: BSD-2-Clause) | Release tarball from https://www.infradead.org/openconnect/, fetched into `third_party/openconnect` by `:tunnel:openconnect:prepareOpenconnect`; used unchanged (our build files and `config.h` are in `tunnel/openconnect/src/main/cpp`) |
| libxml2 2.15.4 | XML/HTML parsing for OpenConnect | MIT | Tag archive from https://gitlab.gnome.org/GNOME/libxml2, fetched into `third_party/libxml2` by `:tunnel:openconnect:prepareLibxml2` |
| OpenSSL 4.x (ics-openvpn fork), third build, with DTLS | TLS/DTLS and crypto for OpenConnect (linked into `libopenconnect.so`) | Apache-2.0 | `third_party/ics-openvpn/main/src/main/cpp/openssl`; DTLS turned back on by `tunnel/openconnect/src/main/cpp/openssl-config/` |
| LZ4 (lib), second build | OpenConnect compression | BSD-2-Clause | `third_party/ics-openvpn/main/src/main/cpp/lz4` |
| zlib | OpenConnect compression | Zlib | The NDK's system library |
| ZeroTier One 1.16.2 (`node/`, `osdep/OSUtils` and `include/` only) | ZeroTier engine core, built from source into `libzerotier.so` with our own JNI glue (`tunnel/zerotier/src/main/cpp`); `node/Metrics.cpp` is compiled from a copy without its metrics-file writer. The source-available `nonfree/` directory, the service, the controller and the GPL-3.0 Java bindings (`java/`) are not used. | MPL-2.0 | https://github.com/zerotier/ZeroTierOne, release tarball (SHA-256 pinned in `libs.versions.toml`) fetched into `third_party/zerotier` by `:tunnel:zerotier:prepareZerotier` |
| prometheus-cpp-lite (`ext/prometheus-cpp-lite-1.0`, headers) | Metrics types the ZeroTier core is built with (nothing is exported) | MIT | Same tarball |
| wireguard-go (`golang.zx2c4.com/wireguard`) | WireGuard engine, built from source into `libgojni.so` with our own glue (`tunnel/golib/src/main/go`) | MIT | Go module pinned by `tunnel/golib/src/main/go/go.sum` |
| NetBird client (`github.com/netbirdio/netbird`, `client/` only) | NetBird engine, built from source into `libgojni.so` through its `client/android` package. The AGPL-3.0 server parts (`management/`, `signal/`, `relay/`) are not linked (`go list -deps`). | BSD-3-Clause | Go module pinned by the same `go.sum` |
| NetBird's forks: `netbirdio/wireguard-go`, `netbirdio/ice`, `netbirdio/go-nat`, `netbirdio/easyjson` | NetBird dependencies | MIT | Same `go.sum` |
| Tailscale (`tailscale.com`) and its Android backend (`github.com/tailscale/tailscale-android`, `libtailscale` package only) | Tailscale engine, built from source into `libgojni.so` through gobind | BSD-3-Clause | Same `go.sum` |
| Tailscale's forks and helpers: `tailscale/wireguard-go` (MIT), `tailscale/netlink` (Apache-2.0), `tailscale/xnet`, `peercred`, `hujson`, `certstore`, `web-client-prebuilt` (BSD-3-Clause) | Tailscale dependencies | As listed | Same `go.sum` |
| golang.org/x/mobile (gobind) | Java bindings for the NetBird and Tailscale clients and the WebSocket relay (`go.Seq` and the generated classes) | BSD-3-Clause | Same `go.sum`; `:tunnel:golib:generateGoBindings` |
| coder/websocket (`github.com/coder/websocket`) | WebSocket client of the relay (`tunnel/golib/src/main/go/wsbridge`), which speaks wstunnel's protocol (no wstunnel code is included) | ISC | Same `go.sum` |
| Go standard library and runtime | Inside `libgojni.so` (built with a pinned Go toolchain, runtime clock patched to CLOCK_BOOTTIME) | BSD-3-Clause | https://go.dev/dl/, fetched into `third_party/go` by `:tunnel:golib:prepareGo` |
| golang.org/x/crypto, x/sys, x/net, x/oauth2, x/sync, x/text, x/time, x/exp | wireguard-go and NetBird dependencies | BSD-3-Clause | Same `go.sum` |
| Other NetBird and Tailscale dependencies: cilium/ebpf, insomniacslk/dhcp, pkg/sftp, gaissmai/bart, go4.org, fxamacker/cbor, pion (ice, stun, turn, dtls, mdns, transport), gRPC, protobuf, quic-go, gVisor netstack, miekg/dns, logrus, zap, go-rosenpass, cloudflare/circl (cunicu fork), klauspost/compress, mdlayher netlink, vishvananda netlink, google/nftables, prometheus client, AWS SDK v2, certmagic and the rest of `go.sum` | Linked into `libgojni.so` | MIT, BSD-2/3-Clause, Apache-2.0, ISC, MPL-2.0 (HashiCorp modules, unmodified) | Same `go.sum`; each module's license is in `third_party/.gocache/mod` |
| WireGuard logo (`feature/wizard/src/main/res/drawable/logo_wireguard.xml`) | Protocol choice in the wizard | Vector from the WireGuard Android app (Apache-2.0); "WireGuard" and the "WireGuard" logo are registered trademarks of Jason A. Donenfeld | https://git.zx2c4.com/wireguard-android, used to identify the protocol (https://www.wireguard.com/trademark-policy/) |
| OpenVPN logo (`logo_openvpn.xml`) | Protocol choice in the wizard | OpenVPN is a registered trademark of OpenVPN Inc. | https://openvpn.net/branding/, unaltered |
| NetBird logo (`logo_netbird.xml`) | Protocol choice in the wizard | From NetBird's client sources (BSD-3-Clause repository); NetBird is a trademark of NetBird GmbH | `client/ui/frontend/src/assets/logos/netbird.svg` |
| ZeroTier logo (`logo_zerotier.xml`) | Protocol choice in the wizard | ZeroTier is a trademark of ZeroTier, Inc.; no endorsement implied | https://www.zerotier.com/media-kit/ (ZeroTier-Icon-Gold-and-Black.svg, unaltered), used to identify the protocol |
| Mullvad VPN logo (`logo_mullvad.xml`) | Mullvad button in the WireGuard wizard | Mullvad is a trademark of Mullvad VPN AB; press kit images "made available for editorial purposes in which our work is described" | https://mullvad.net/en/press (round color logo, ring text left out), used to identify the service |
| Proton VPN logo (`logo_proton_vpn.xml`) | Proton VPN button in the WireGuard wizard | Proton VPN is a trademark of Proton AG; brand assets "may be freely used, provided the accompanying media refers back to proton.me" | Proton VPN badge from proton.me (https://proton.me/media/kit), white tile left out, gradient approximated |
| Tailscale logo (`logo_tailscale.xml`) | Protocol choice in the wizard | Drawn after Tailscale's 3×3 dot mark; Tailscale is a trademark of Tailscale Inc. | https://tailscale.com/brand, used to identify the service |
| Vico (`com.patrykandpatrick.vico:compose-m3`) | Throughput graph on Home | Apache-2.0 | Maven |
| Space Grotesk (variable) | Display and title font (`core/designsystem/src/main/res/font/space_grotesk.ttf`) | OFL-1.1 | https://github.com/floriankarsten/space-grotesk via google/fonts; license in `core/designsystem/licenses/OFL-SpaceGrotesk.txt` |
| Inter (variable) | Body and label font (`core/designsystem/src/main/res/font/inter.ttf`) | OFL-1.1 | https://github.com/rsms/inter via google/fonts; license in `core/designsystem/licenses/OFL-Inter.txt` |
| ZXing Android Embedded | QR code scanning | Apache-2.0 | `com.journeyapps:zxing-android-embedded` (Maven) |
| Tink (`com.google.crypto.tink:tink-android`; `tink` in `tools/vpnconf`) | HPKE for files encrypted for an organization key; Ed25519 for Proton VPN sign-in and WireGuard keys | Apache-2.0 | Maven |
| jBCrypt (`org.mindrot:jbcrypt`) | bcrypt for the Proton VPN sign-in (SRP password hash) | ISC | Maven |
| AndroidX, Kotlin, kotlinx, Dagger/Hilt | App framework | Apache-2.0 | Maven |

Not used: ics-openvpn's OpenVPN 3 core (AGPL-3.0, not compatible with GPLv2-only code), its
asio, mbed TLS and fmt submodules, and its Java/Kotlin app code.
