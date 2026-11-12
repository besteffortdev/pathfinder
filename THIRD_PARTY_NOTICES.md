# Third-party notices

Pathfinder VPN is GPL-2.0-or-later. The APK as a whole is distributed under GPLv2 because it
contains GPLv2-only code (OpenVPN). Bundled third-party code:

| Component | Used for | License | Source |
|---|---|---|---|
| OpenVPN 2.x (ics-openvpn fork) | OpenVPN engine (`libovpnexec.so`) | GPL-2.0-only, with the OpenSSL linking exception | `third_party/ics-openvpn/main/src/main/cpp/openvpn`, https://github.com/schwabe/openvpn |
| ics-openvpn build scripts | Native build of OpenVPN, OpenSSL, LZO, LZ4 | GPL-2.0-only | `third_party/ics-openvpn`, https://github.com/schwabe/ics-openvpn |
| OpenSSL 3.x (ics-openvpn fork) | TLS and crypto for OpenVPN | Apache-2.0 | `third_party/ics-openvpn/main/src/main/cpp/openssl` |
| LZO | OpenVPN compression | GPL-2.0-or-later | `third_party/ics-openvpn/main/src/main/cpp/lzo` |
| LZ4 (lib) | OpenVPN compression | BSD-2-Clause | `third_party/ics-openvpn/main/src/main/cpp/lz4` |
| strongSwan 6.1.0 (libstrongswan, libcharon, libipsec, Android libandroidbridge) | IKEv2 engine | GPL-2.0-or-later | Release tarball and tag archive from https://download.strongswan.org / https://github.com/strongswan/strongswan, fetched into `third_party/strongswan` by `:tunnel:ikev2:prepareStrongswan` |
| strongSwan Android helpers (`NetworkManager.java`, `SimpleFetcher.java`) | Used unchanged by the IKEv2 engine | GPL-2.0-or-later | Same strongSwan tag archive |
| Modified strongSwan files | `tunnel/ikev2/src/main/jni/libandroidbridge/backend/android_service.c` (PSK, EAP method, MOBIKE), `tunnel/ikev2/.../org/strongswan/android/logic/Scheduler.kt` (rewrite of `Scheduler.java`) | GPL-2.0-or-later | This repository; the changes are listed in each file |
| OpenSSL 3.x (ics-openvpn fork), second build | Crypto for strongSwan (`libcrypto`, linked into `libstrongswan.so`) | Apache-2.0 | `third_party/ics-openvpn/main/src/main/cpp/openssl` |
| WireGuard tunnel library (wireguard-go) | WireGuard engine | Apache-2.0 / MIT | `com.wireguard.android:tunnel` (Maven) |
| ZXing Android Embedded | QR code scanning | Apache-2.0 | `com.journeyapps:zxing-android-embedded` (Maven) |
| AndroidX, Kotlin, kotlinx, Dagger/Hilt | App framework | Apache-2.0 | Maven |

Not used: ics-openvpn's OpenVPN 3 core (AGPL-3.0, not compatible with GPLv2-only code), its
asio, mbed TLS and fmt submodules, and its Java/Kotlin app code.
