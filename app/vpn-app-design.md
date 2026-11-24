| NetBird (mesh) | `github.com/netbirdio/netbird/client/android` (Go), bound with gobind | BSD-3-Clause (client; the AGPL server directories are not linked) | Embedding API made for Android apps: `TunAdapter` (we return the tun fd and protect sockets), `URLOpener` (SSO), setup keys. Uses its own wireguard-go fork and pion ICE/relays. See 6.6. |
| Tailscale (mesh, after NetBird) | `tailscale.com` + `tailscale-android/libtailscale` (Go) | BSD-3-Clause | Headscale or Tailscale control server, pre-auth keys, browser login. Same Go library as NetBird. |
# Multi-Protocol Android VPN Client: Project Design (v2)

> Purpose: bootstrap document for a new Android project. Paste this whole file into Claude in Android Studio and ask it to scaffold Phase 0, then work phase by phase. Section 0 lists decisions already made; do not re-ask them.

## 0. Decisions

| Topic | Decision |
|---|---|
| Language / UI | Kotlin, Jetpack Compose, Material 3 (dynamic color, light/dark/system) |
| minSdk / targetSdk | **minSdk 30** (Android 11), targetSdk = latest stable. Use API 33+ features behind `Build.VERSION` checks |
| Distribution | Private, sideloaded APK, pushed by MDM. **Source published on GitHub** (open source) |
| License | **GPL-2.0-or-later** for the app (see 6.4; required by the OpenVPN and strongSwan libraries) |
| MDM | SOTI MobiControl first. Must also work with Samsung Knox (Knox Manage / Knox Service Plugin) and any Android Enterprise MDM through managed configurations |
| Provisioning file location | Phone user storage, **`Documents/VpnProvisioning/`** by default (configurable) |
| Profiles | Admin-provisioned **and** user-created (wizard behind a "+" button). Admin can disable user profiles by policy |
| IKEv2 auth | All of them: PSK, EAP-MSCHAPv2 (username/password), EAP-MD5, EAP-TLS, certificate (RSA/ECDSA), certificate + EAP. Client certs come from the **Android user credential store** (KeyChain) |
| Protocols | WireGuard, OpenVPN, IPsec/IKEv2, **SSL VPN** (OpenConnect family: Cisco AnyConnect / ocserv, Fortinet, GlobalProtect, Pulse/Ivanti, F5). OpenVPN over TCP/443 also counts as "VPN over SSL" and is covered by the OpenVPN engine |
| Build | Gradle Kotlin DSL, version catalog, convention plugins in `build-logic/` |
| DI / async / storage | Hilt, Coroutines + Flow, Room, DataStore, WorkManager, kotlinx.serialization |
| Widgets | Jetpack Glance |

## 1. Goals

1. Many profiles per protocol, side by side.
2. Manual selection of one profile, or a **failover group** (ordered list tried until one works).
3. **File import** from a watched folder so an MDM can provision by pushing a file. Plain JSON now, encrypted envelope later, same format.
4. **Managed configurations** (AppConfig) for settings and profiles, so SOTI, Knox and any Android Enterprise MDM can configure or reconfigure the app remotely.
5. **User wizard** to add profiles: pick protocol, then import a native file (`.ovpn`, WireGuard `.conf`, QR code) or fill a form (IKEv2, SSL VPN).
6. Privacy and control features: **kill switch, split tunneling, firewall rules, ad/tracker blocking**.
7. UX: dark mode, **discreet alternate app icons**, **three home-screen widgets**, Quick Settings tile.

Out of scope: IKEv1/XAuth, L2TP, PPTP (deprecated / weak), iOS.

## 2. Key Android constraints

- **Only one VPN can be active on the device at a time.** Failover is sequential: tear down A, bring up B.
- `VpnService.prepare()` needs one-time user consent, unless the MDM sets the app as always-on VPN.
- Always-on and **lockdown** ("Block connections without VPN") are system settings, set by the MDM (`DevicePolicyManager.setAlwaysOnVpnPackage(pkg, lockdown = true)`) or by the user in Settings. The app cannot flip lockdown itself.
- Declare **exactly one** `VpnService` with the `android.net.VpnService` intent filter. Every engine runs inside it, which is what makes kill switch, firewall, split tunneling and ad blocking work the same for every protocol.
- **Native IKEv2 (`Ikev2VpnProfile`) is not used as the main IKEv2 engine**, because it runs inside the OS, outside our tun interface. Our kill switch, firewall, split tunneling and ad blocking would not apply, and it lacks EAP-TLS / EAP-MD5. We use strongSwan inside our service instead (6.3). Native IKEv2 stays an optional "lightweight mode" for later.
- Scoped storage: on Android 11+ an app cannot list other apps' files in `Documents/` without either a Storage Access Framework (SAF) grant or "All files access" (`MANAGE_EXTERNAL_STORAGE`). Section 8 covers both. Both are fine for a sideloaded app.
- Android 14+: VPN service must run in the foreground with an ongoing notification (foreground service type `systemExempted`).

## 3. Module layout

```
vpn-app/
├── app/                          # Application, MainActivity, nav graph, Hilt root, activity-aliases for icons
├── build-logic/                  # Convention plugins (android-library, compose, hilt, ndk)
├── core/
│   ├── model/                    # Pure Kotlin domain models (no Android deps)
│   ├── common/                   # Result types, dispatchers, logging facade (redacting)
│   ├── database/                 # Room DB, DAOs, entities, migrations
│   ├── datastore/                # App settings (theme, icon, kill switch, etc.)
│   ├── secrets/                  # Android Keystore wrapper for keys/passwords at rest
│   ├── certs/                    # KeyChain access: pick alias, load PrivateKey + chain for IKEv2/OpenVPN/SSL VPN
│   ├── designsystem/             # Theme (light/dark/dynamic), components, icons
│   └── testing/                  # Fakes and fixtures
├── config/
│   ├── format/                   # Provisioning schema, envelope, validators, JSON Schema file
│   ├── parsers/                  # Native formats: .ovpn, WireGuard .conf, QR, strongSwan .sswan
│   ├── importer/                 # ImportPipeline: parse -> decrypt -> validate -> merge
│   ├── watcher/                  # Watched folder: SAF tree or file path; FileObserver + WorkManager
│   └── managed/                  # Managed configurations (app_restrictions.xml), policy repository
├── integrations/
│   └── knox/                     # Optional, later phase: Knox SDK helpers (license activation, Knox VPN framework)
├── tunnel/
│   ├── api/                      # TunnelEngine, EngineRegistry, TunConfig, TunFdProvider
│   ├── service/                  # AppVpnService (the only VpnService), notification, QS tile, always-on entry
│   ├── orchestrator/             # ConnectionManager, FailoverController, HealthMonitor, KillSwitch
│   ├── packet/                   # Optional packet pipeline: firewall rules + DNS filter between tun and engine
│   ├── wireguard/                # WireGuardEngine (wireguard-go)
│   ├── openvpn/                  # OpenVpnEngine (ics-openvpn core, NDK)
│   ├── ikev2/                    # Ikev2Engine (strongSwan libcharon, NDK)
│   └── openconnect/              # SslVpnEngine (libopenconnect, NDK)
├── feature/
│   ├── home/                     # Connect toggle, status, active profile/group, data counters
│   ├── profiles/                 # List, detail, edit, delete (locked if admin-provisioned)
│   ├── wizard/                   # "+" flow: protocol picker -> import file / scan QR / manual form
│   ├── failover/                 # Create and reorder failover groups
│   ├── splittunnel/              # Per-app and per-route split tunneling
│   ├── firewall/                 # Firewall rules UI
│   ├── adblock/                  # DNS filtering settings and blocklists
│   ├── importing/                # Manual import, folder setup, import history and errors
│   └── settings/                 # Theme, app icon, kill switch, diagnostics, effective managed policy
├── widget/                       # Glance widgets: small, medium, large
└── tools/test-servers/           # docker-compose: WireGuard, OpenVPN, strongSwan, ocserv
```

Package root: `com.pathfinder.vpn` (also the application ID). Each module uses `com.pathfinder.vpn.<module path>`.

Dependency direction: `feature/*`, `widget` -> `tunnel/api`, `tunnel/orchestrator` (via interfaces), `config/*`, `core/*`. Engines -> `tunnel/api`, `core/model`, `core/certs`, `core/secrets` only. Nothing depends on `app`.

## 4. Data model (`core/model`)

```kotlin
enum class Protocol { WIREGUARD, OPENVPN, IKEV2, SSL_VPN }

enum class ProfileSource { USER, FILE_IMPORT, MANAGED_CONFIG }

data class Profile(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val source: ProfileSource,
    val locked: Boolean,            // admin-provisioned: user cannot edit/delete
    val network: NetworkOptions,
    val settings: ProtocolSettings,
    val updatedAt: Instant,
)

data class NetworkOptions(
    val dnsServers: List<String> = emptyList(),
    val searchDomains: List<String> = emptyList(),
    val mtu: Int? = null,
    val splitTunnel: SplitTunnel = SplitTunnel(),
)

data class SplitTunnel(
    val appMode: AppMode = AppMode.ALL,          // ALL, INCLUDE_ONLY, EXCLUDE
    val packages: List<String> = emptyList(),
    val includedRoutes: List<String> = emptyList(),  // CIDR; empty = full tunnel / server-pushed
    val excludedRoutes: List<String> = emptyList(),  // e.g. LAN 192.168.0.0/16
    val allowLan: Boolean = false,
) { enum class AppMode { ALL, INCLUDE_ONLY, EXCLUDE } }

/** Reference to a client certificate in the Android user credential store. */
data class CertRef(val keyChainAlias: String)

sealed interface ProtocolSettings {
    data class WireGuard(
        val privateKeyRef: SecretRef,
        val addresses: List<String>,
        val listenPort: Int? = null,
        val peers: List<Peer>,
    ) : ProtocolSettings {
        data class Peer(
            val publicKey: String,
            val presharedKeyRef: SecretRef? = null,
            val endpoint: String,
            val allowedIps: List<String>,
            val persistentKeepalive: Int? = null,
        )
    }

    data class OpenVpn(
        val ovpnConfig: String,             // .ovpn text with inline certs, without its secret blocks
        val usernameRef: SecretRef? = null,
        val passwordRef: SecretRef? = null,
        val clientCert: CertRef? = null,    // instead of inline <cert>/<key>
        val keyMaterialRef: SecretRef? = null, // <key>, <tls-auth>, <tls-crypt>, <pkcs12>, ...
        val keyPasswordRef: SecretRef? = null, // passphrase of an encrypted inline key
    ) : ProtocolSettings

    data class Ikev2(
        val server: String,
        val port: Int = 500,
        val remoteId: String? = null,
        val localId: String? = null,
        val serverCa: ServerCa = ServerCa.SystemStore,
        val auth: Auth,
        val ikeProposal: String? = null,    // strongSwan syntax, e.g. "aes256-sha256-modp2048"; null = defaults
        val espProposal: String? = null,
        val mobike: Boolean = true,
    ) : ProtocolSettings {
        sealed interface ServerCa {
            data object SystemStore : ServerCa
            data class Pem(val pem: String) : ServerCa
            data class KeyChainCa(val alias: String) : ServerCa
        }
        sealed interface Auth {
            data class Psk(val pskRef: SecretRef) : Auth
            data class EapMschapv2(val username: String, val passwordRef: SecretRef) : Auth
            data class EapMd5(val username: String, val passwordRef: SecretRef) : Auth
            data class EapTls(val clientCert: CertRef) : Auth
            data class Certificate(val clientCert: CertRef) : Auth        // IKEv2 pubkey (RSA/ECDSA)
            data class CertificateAndEap(val clientCert: CertRef, val username: String, val passwordRef: SecretRef) : Auth
        }
    }

    data class SslVpn(
        val flavor: Flavor,
        val server: String,                 // URL or host[:port]
        val usernameRef: SecretRef? = null,
        val passwordRef: SecretRef? = null,
        val group: String? = null,          // AnyConnect auth group / GP gateway
        val clientCert: CertRef? = null,
        val serverCertPin: String? = null,  // "pin-sha256:..."
    ) : ProtocolSettings {
        enum class Flavor { ANYCONNECT, FORTINET, GLOBALPROTECT, PULSE, F5, ARRAY }
    }
}

data class FailoverGroup(
    val id: String,
    val name: String,
    val profileIds: List<String>,           // ordered, first = highest priority
    val policy: FailoverPolicy,
    val source: ProfileSource,
    val locked: Boolean,
)

data class FailoverPolicy(
    val connectTimeoutSec: Int = 15,
    val healthCheck: HealthCheck = HealthCheck.Handshake,
    val retriesPerProfile: Int = 1,
    val onRuntimeFailure: RuntimeFailureAction = RuntimeFailureAction.NEXT,
    val failBack: Boolean = false,
    val failBackIntervalSec: Int = 300,
    val loop: Boolean = true,
)

sealed interface HealthCheck {
    data object Handshake : HealthCheck
    data class HttpProbe(val url: String, val expectStatus: Int = 204) : HealthCheck
    data class DnsProbe(val hostname: String) : HealthCheck
}

enum class RuntimeFailureAction { NEXT, RETRY_SAME, STOP }

data class FirewallRule(
    val id: String,
    val enabled: Boolean,
    val action: Action,                     // ALLOW, BLOCK
    val direction: Direction = Direction.OUTBOUND,
    val appPackage: String? = null,         // null = any app
    val protocol: L4 = L4.ANY,              // ANY, TCP, UDP, ICMP
    val destination: String? = null,        // CIDR or hostname
    val ports: String? = null,              // "443", "8000-8100"
    val priority: Int,
    val source: ProfileSource,
) { enum class Action { ALLOW, BLOCK }; enum class Direction { OUTBOUND, INBOUND }; enum class L4 { ANY, TCP, UDP, ICMP } }

data class DnsFilterSettings(
    val enabled: Boolean,
    val mode: Mode,                         // UPSTREAM_FILTERING_DNS or LOCAL_BLOCKLIST
    val upstream: List<String>,             // e.g. AdGuard DNS, NextDNS, Pi-hole/AdGuard Home; DoH URLs allowed
    val blocklistUrls: List<String>,        // hosts / AdBlock-style lists (LOCAL_BLOCKLIST mode)
    val allowlist: List<String>,
    val denylist: List<String>,
) { enum class Mode { UPSTREAM_FILTERING_DNS, LOCAL_BLOCKLIST } }

data class KillSwitchSettings(
    val enabled: Boolean,                   // keep traffic blocked during reconnect/failover and on failure
    val blockOnStop: Boolean = false,       // stay blocked after a failure until user disconnects
)

sealed interface ConnectTarget {
    data class Single(val profileId: String) : ConnectTarget
    data class Group(val groupId: String) : ConnectTarget
}

sealed interface TunnelState {
    data object Disconnected : TunnelState
    data class Connecting(val profileId: String, val attempt: Int, val groupId: String?) : TunnelState
    data class Connected(val profileId: String, val since: Instant, val groupId: String?) : TunnelState
    data class FailingOver(val fromProfileId: String, val toProfileId: String, val reason: String) : TunnelState
    data class Blocking(val reason: String) : TunnelState        // kill switch engaged, no tunnel
    data class Error(val profileId: String?, val reason: String) : TunnelState
}
```

Room tables: `profiles` (common columns + `settings_json`), `failover_groups` (members as an ordered JSON list, so a group may name a profile another source provides later), `firewall_rules`, `import_history`, `secrets` (Keystore-wrapped AES-GCM blobs). Global settings (theme, icon, kill switch, DNS filter) in DataStore.

## 5. Provisioning file format (`config/format`)

One JSON file carries profiles, failover groups, and optional global settings. Extension: `*.vpnconf.json` (later `*.vpnconf` when encrypted). Wrapped in an envelope from day one.

### 5.1 Envelope

```json
{
  "format": "vpn-provisioning",
  "version": 1,
  "encryption": { "alg": "none" },
  "payload": { ... }
}
```

Later, encrypted and signed:

```json
{
  "format": "vpn-provisioning",
  "version": 1,
  "encryption": { "alg": "HPKE-X25519-SHA256-AES256GCM", "kid": "mdm-2026-01", "enc": "<base64>" },
  "payload": "<base64 ciphertext of the payload JSON>",
  "signature": { "alg": "Ed25519", "kid": "signer-1", "sig": "<base64>" }
}
```

Done (Phase 10): `PBKDF2-SHA256-AES256GCM` (password, `ProvisioningCrypto`) and `HPKE-X25519-SHA256-AES256GCM` (`ProvisioningKeys`, Tink; `kid` = first 8 bytes of SHA-256 of the public key, HPKE info binds format, version, alg and kid). The decryption key comes through managed configurations (`provisioning_decryption_key`, PEM X25519, several for rotation); a device key pair in Keystore was not built (it would need one file per device). Signatures are detached `.sig` files (`provisioning_signing_key`), not the in-envelope `signature` above. `provisioning_require_encryption` refuses clear-text folder and picked files.

### 5.2 Payload

```json
{
  "mode": "merge",
  "profiles": [
    {
      "id": "wg-montreal-1",
      "name": "WG Montreal 1",
      "protocol": "wireguard",
      "locked": true,
      "network": {
        "dns": ["10.0.0.1"],
        "mtu": 1420,
        "splitTunnel": { "appMode": "exclude", "packages": ["com.example.bank"], "excludedRoutes": ["192.168.0.0/16"] }
      },
      "wireguardConf": "[Interface]\nPrivateKey = ...\nAddress = 10.8.0.2/32\n[Peer]\nPublicKey = ...\nEndpoint = vpn1.example.com:51820\nAllowedIPs = 0.0.0.0/0, ::/0"
    },
    {
      "id": "ovpn-toronto",
      "name": "OpenVPN Toronto (TCP 443)",
      "protocol": "openvpn",
      "openvpn": { "config": "client\ndev tun\nproto tcp\nremote ovpn.example.com 443\n<ca>...</ca>", "username": "jdoe", "password": "secret" }
    },
    {
      "id": "ikev2-hq-cert",
      "name": "IKEv2 HQ (cert)",
      "protocol": "ikev2",
      "ikev2": {
        "server": "ikev2.example.com",
        "remoteId": "ikev2.example.com",
        "auth": { "type": "certificate", "keyChainAlias": "corp-device-cert" }
      }
    },
    {
      "id": "ikev2-hq-psk",
      "name": "IKEv2 HQ (PSK)",
      "protocol": "ikev2",
      "ikev2": { "server": "ikev2.example.com", "localId": "device@example.com", "auth": { "type": "psk", "psk": "secret" } }
    },
    {
      "id": "ssl-anyconnect",
      "name": "Corp SSL VPN",
      "protocol": "sslvpn",
      "sslvpn": { "flavor": "anyconnect", "server": "https://ssl.example.com", "group": "Employees", "username": "jdoe", "password": "secret" }
    }
  ],
  "failoverGroups": [
    {
      "id": "default",
      "name": "Auto",
      "profiles": ["wg-montreal-1", "ovpn-toronto", "ikev2-hq-cert", "ssl-anyconnect"],
      "policy": { "connectTimeoutSec": 15, "healthCheck": { "type": "http", "url": "https://connectivity.example.com/204" }, "failBack": true }
    }
  ],
  "firewallRules": [
    { "id": "block-telemetry", "action": "block", "destination": "telemetry.example.com", "priority": 10 }
  ],
  "dnsFilter": { "enabled": true, "mode": "upstream_filtering_dns", "upstream": ["https://dns.adguard-dns.com/dns-query"] },
  "settings": { "killSwitch": true, "defaultConnectTarget": "group:default", "autoConnectOnBoot": true }
}
```

Rules:
- WireGuard: structured fields or raw `wireguardConf` (parsed with wireguard's `Config.parse()`).
- OpenVPN: raw `.ovpn` text, inline certs, or `keyChainAlias` for a cert in the user store.
- IKEv2: `auth.type` is one of `psk`, `eap-mschapv2`, `eap-md5`, `eap-tls`, `certificate`, `certificate+eap`. Certificates are always referenced by KeyChain alias (MDM installs them into the user/work credential store).
- `mode`: `merge` (upsert by `id`) or `replace` (remove same-source items not in the file). **User-created profiles are never touched by imports.**
- Secrets go straight into `core/secrets`. Source file is moved to `processed/` or deleted after import (configurable), since it holds clear-text keys until encryption ships.
- Validation is per item: one bad profile does not block the others. Each import writes `import_history`.
- Ship `vpn-provisioning.schema.json` so admins can validate files before pushing.

## 6. Tunnel layer

### 6.1 Engine abstraction (`tunnel/api`)

```kotlin
interface TunnelEngine {
    val protocol: Protocol
    suspend fun start(profile: Profile, tun: TunFdProvider): Result<Unit>
    suspend fun stop()
    val state: StateFlow<EngineState>          // Idle, Connecting, Connected(serverConfig), Failed(reason)
    suspend fun statistics(): EngineStats?     // rx/tx, last handshake, for health checks
}

interface TunFdProvider {
    /** Engine reports addresses/routes/DNS it negotiated; the service merges NetworkOptions + policy and establishes tun. */
    fun establish(config: TunConfig): ParcelFileDescriptor
    fun protect(socketFd: Int): Boolean
}
```

`EngineRegistry` maps `Protocol` -> `TunnelEngine` via Hilt `@IntoMap`. Adding a protocol = new module + one binding.

Note: OpenVPN, strongSwan and OpenConnect negotiate addresses and routes with the server, so `establish()` is called by the engine after negotiation (callback style), not before.

### 6.2 Service and orchestration

- `AppVpnService`: the only `VpnService`. Builds the tun from `TunConfig` + split tunnel + policy, owns the foreground notification and Quick Settings tile, handles `onRevoke()`. When the system starts it for always-on, it connects to the default target.
- `ConnectionManager`: `state: StateFlow<TunnelState>`, `connect(ConnectTarget)`, `disconnect()`. All transitions go through one actor/`Mutex`.
- `FailoverController`: iterates the group's profiles in order, each attempt bounded by `connectTimeoutSec` + health check; backoff when the list is exhausted; optional fail-back to higher-priority profiles.
- `HealthMonitor`: engine state, WireGuard handshake age, `ConnectivityManager` callbacks, optional HTTP/DNS probe through the tunnel.
- `KillSwitch` (see 7.1).

### 6.3 Protocol libraries

| Protocol | Library | License | Notes |
|---|---|---|---|
| WireGuard | `com.wireguard.android:tunnel` (wireguard-go) | Apache 2.0 / MIT | Stock `GoBackend` ships its own `VpnService`. To keep one service, vendor the `tunnel` module and call native `wgTurnOn(ifName, tunFd, settings)` with our own tun fd. Phase 1 may use `GoBackend` as is, then switch. |
| OpenVPN | `ics-openvpn` core (OpenVPN 2.x + OpenSSL via NDK), management interface driven from Kotlin | GPLv2 | Most compatible with real-world `.ovpn` files (TCP/443, `tls-crypt`, etc.). Extract the core, not its UI/service. |
| IPsec / IKEv2 | strongSwan `libcharon` Android port (NDK), as in the strongSwan Android app | GPLv2+ | Runs inside our service. Supports cert, EAP-MSCHAPv2, EAP-MD5, EAP-TLS, cert+EAP, MOBIKE. **PSK**: the strongSwan Android frontend does not expose PSK, but libcharon supports it; enable it in our config bridge. Client keys from KeyChain are passed to charon through the same JNI callbacks the strongSwan app uses. |
| SSL VPN | `libopenconnect` (NDK), as used by "OpenConnect for Android" (ics-openconnect) | LGPLv2.1 (ics-openconnect app code GPLv2) | Covers AnyConnect/ocserv, Fortinet, GlobalProtect, Pulse, F5, Array. Needs a WebView step for SAML/SSO servers (later). |
| Native IKEv2 (optional) | `Ikev2VpnProfile` + `VpnManager` | Platform | Optional lightweight mode; firewall/adblock/split/kill switch do not apply in this mode. |

### 6.4 Licensing

Because the code goes on GitHub and is distributed as an APK, the GPL applies. ics-openvpn is GPLv2-only and strongSwan is GPLv2+, so license the app **GPL-2.0-or-later** (combined APK is GPLv2). WireGuard (Apache/MIT) and libopenconnect (LGPL) are compatible. Avoid OpenVPN 3 Core (AGPLv3), which is not compatible with GPLv2-only code. Keep a `THIRD_PARTY_NOTICES.md` and an in-app licenses screen.

### 6.6 Mesh VPNs (NetBird, Tailscale, ZeroTier)

- **One Go library.** Two Go c-shared libraries in one process are not supported (each has its own runtime and signal handlers), so `tunnel/golib` builds a single `libgojni.so`: our wireguard-go JNI glue plus the gobind bindings of each mesh client. gobind (from `golang.org/x/mobile`, pinned in its go.mod) generates the Java classes (`go.Seq`, `com.pathfinder.vpn.tunnel.golib.android.*`) at build time; `go.Seq.setContext` is called once before use. NetBird's Android exec workaround links to an `os` internal with `go:linkname`; Go 1.27 already handles that case, so the library links with `-checklinkname=0`. Size: about 42 MB uncompressed per ABI (WireGuard alone: 3 MB).
- **Engine.** `tunnel/netbird`: `NetbirdEngine` implements `TunAdapter.ConfigureInterface` by calling `establish()` (the service merges split tunnel, policy and sink DNS as for any engine) and `ProtectSocket` with `protect()`. Route and DNS changes from the netmap call `establish()` again; the service already replaces the tun in place. State and config files live under `noBackupFilesDir/netbird/<profileId>/`; the WireGuard private key in them stays on the device (excluded from backup).
- **Sign-in.** A setup key (profile secret, provisioning file `netbird.setupKey`, never logged) registers without a browser: the MDM path. Otherwise SSO through `URLOpener` opens the IdP page in `SignInActivity`'s web view or the browser, as SSL VPN SAML does. `management_url` defaults to NetBird's cloud; self-hosted servers set it.
- **Health.** A mesh has no single server: Connected means management and signal are connected (NetBird's `ConnectionListener`); the handshake check does not apply. Failover groups may mix a mesh profile with classic ones (for example NetBird first, WireGuard to the office as a fallback).
- **Not in scope yet.** NetBird SSH, Rosenpass settings, exit-node selection UI, per-network route selection (all networks the admin allows are used).
- **Tailscale.** `tunnel/tailscale` runs Tailscale's own Android backend (`libtailscale` from `tailscale-android`, BSD-3) in the same `libgojni.so` (cgo, `-llog`; about 13 MB more per ABI). The backend can start only once per process and holds one set of Tailscale login profiles, so each Pathfinder profile maps to one of them: its `ipn.ProfileID` in `EngineFiles.dir(tailscale, profileId)/profile`. A session switches the backend to that login (LocalAPI `profiles/<id>`), sets WantRunning and hands it an `IPNService` whose builder collects into a `TunConfig` (`TailscaleTun`) and calls `establish()`; disconnect is `ServiceDisconnect` + WantRunning off. A `Mutex` lets one session or wizard sign-in use the backend at a time. Logins nobody refers to any more are deleted when a session starts. State goes through `AppContext.encryptToPref` into `TailscaleStateStore` (AES-GCM, Keystore key, noBackupFilesDir). Log upload is off, Tailscale's syspolicy keys are absent, Taildrop gets a helper that refuses files, and there's no Google DNS fallback. The app reports the best non-VPN network (`OnAndroidNetworkChanged`) and the interface list. Sign-in: an auth key on the first login (`start` with `AuthKey`), else `login-interactive` and the bus's `BrowseToURL` in a Custom Tab; Headscale through `controlUrl`. Needs a real tun (`TUNGETIFF`), so there's no packet filter, as for NetBird.
- **ZeroTier.** `tunnel/zerotier` builds only ZeroTier One's core (`node/`, `osdep/OSUtils`, MPL-2.0 since 1.16) from the release tarball into `libzerotier.so` with our own JNI (`zerotier_jni.cpp`); upstream's `java/` bindings are GPL-3.0 (incompatible with GPLv2-only OpenVPN) and `nonfree/` is not open source, so neither is used. The core speaks Ethernet frames: `EthernetBridge` (pure, tested) emulates a tap over the IP tun (ARP and NDP, broadcast/multicast MAC mapping, held packets, multicast subscriptions per address) and maps RFC4193/6PLANE peers to MACs directly (the core answers neighbor solicitations for those itself, from its own thread). The engine owns the protected UDP socket, the tun and the core's state files (identity per profile in EngineFiles). The network's admin authorizes the device: ACCESS_DENIED fails the attempt with the device ID, and Home's ⋮ → Device ID shows it (`DeviceIdentity`, tunnel/api). Unlike NetBird and Tailscale the packet filter works (one packet per read). Not yet: SSO networks, a peer list.

### 6.5 Other libraries

Hilt, Room, DataStore, WorkManager, kotlinx.serialization, coroutines, Compose BOM + Navigation Compose, Glance (widgets), CameraX + ML Kit barcode or ZXing (WireGuard QR import), Tink (future HPKE envelope), Timber, JUnit5/Turbine/MockK.

## 7. Privacy and control features

All of these work because every engine runs inside our `VpnService` and tun.

### 7.1 Kill switch

Two layers:
1. **System lockdown (strongest).** Android's "Block connections without VPN". Set by the MDM (`setAlwaysOnVpnPackage(..., lockdown = true)`; SOTI and Knox both expose this) or by the user. The app detects it (`VpnService.isLockdownEnabled()`, API 29+) and shows status; if off, a button opens `Settings.ACTION_VPN_SETTINGS`.
2. **App kill switch.** During reconnect and failover, keep the tun interface established with routes but no engine attached, so traffic is dropped instead of leaking. On final failure, stay in `TunnelState.Blocking` until the user disconnects (if `blockOnStop`). Covers the gap when lockdown is not set.

### 7.2 Split tunneling

- **Per app**: `VpnService.Builder.addAllowedApplication` / `addDisallowedApplication` (include-only or exclude mode, cannot mix).
- **Per route**: include CIDRs via `addRoute`; exclude via `Builder.excludeRoute(IpPrefix)` on API 33+, and on 30–32 compute the complement of excluded ranges into `addRoute` entries (helper `RouteCalculator`).
- **Allow LAN**: shortcut that excludes RFC1918 + link-local ranges.
- Merged order: server-pushed routes -> profile split tunnel -> managed policy overrides (policy wins).
- UI: app picker with search and system-app toggle; route editor.

### 7.3 Ad and tracker blocking

- **Mode A, upstream filtering DNS (Phase early, low cost)**: set the tun DNS to a filtering resolver (AdGuard DNS, NextDNS, self-hosted AdGuard Home / Pi-hole). Optional DoH/DoT via a small local forwarder.
- **Mode B, local blocklist (later)**: `tunnel/packet` intercepts DNS packets (UDP/TCP 53 to the tun DNS address), answers blocked names with `0.0.0.0`/NXDOMAIN, forwards the rest. Blocklists in hosts or AdBlock domain format, refreshed by WorkManager, stored in a compact trie or Bloom filter + sorted file.
- Allowlist/denylist editable by user, overridable by admin.

### 7.4 Firewall rules

- **Per-app block** (no packet pipeline needed): apps the admin/user blocks are routed into the tun and dropped. Works together with split tunneling.
- **IP/port/hostname rules**: enforced in `tunnel/packet`, a userspace pipeline between tun and engine. The service keeps the real tun fd, the engine gets one end of a `socketpair(AF_UNIX, SOCK_DGRAM)` as its "tun", and a native (or Kotlin, first) loop parses IP/TCP/UDP headers and applies rules. App attribution uses `ConnectivityManager.getConnectionOwnerUid()` (API 29+). Hostname rules resolve through the DNS filter's cache.
- **Risk**: the pipeline adds CPU cost and must be benchmarked; engines must accept a socketpair fd (verify for wireguard-go, OpenVPN, charon, openconnect). If a rule set is empty, the pipeline is bypassed and the engine gets the tun fd directly.
- Rules are ordered by `priority`; default action is allow. Admin rules are locked and evaluated first.

## 8. Provisioning folder (`config/watcher`, `config/importer`)

Default folder: **`/storage/emulated/0/Documents/VpnProvisioning/`** (user storage, as requested). Configurable by the `provisioning_directory` managed config key.

How the app gets read access on Android 11+ (files pushed by SOTI are owned by another app, so `Documents/` is not readable by default):
1. **All files access (`MANAGE_EXTERNAL_STORAGE`)**, preferred for this sideloaded app. Read the folder with plain `java.io.File` and watch it with `FileObserver`. The user grants it once in Settings (deep link `Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION`). SOTI MobiControl and Knox can pre-grant it on managed devices (SOTI: script `appops set <pkg> MANAGE_EXTERNAL_STORAGE allow` on supported devices; Knox: application policy runtime permission grant). Verify on your device models.
2. **SAF tree URI** fallback: on first run the app asks the user to pick the `Documents/VpnProvisioning` folder (`ACTION_OPEN_DOCUMENT_TREE`, persisted with `takePersistableUriPermission`). No special permission, but needs one user tap and cannot use `FileObserver`, so it relies on scans.
3. **Inline managed config** (`provisioning_payload`): no file at all. Most reliable for MDM and works with any EMM.

The import screen shows which method is active and whether the folder is reachable.

Detection: `FileObserver` (`CLOSE_WRITE`, `MOVED_TO`) when using file paths; WorkManager periodic scan (15 min), plus scans on app start, boot, managed-config change, and network connect. Only `*.vpnconf.json` / `*.vpnconf`; ignore files whose size is still changing.

Pipeline:
1. Read file, SHA-256; skip if already imported.
2. Parse envelope, decrypt by `alg` (v1: none), verify signature if configured.
3. Parse and validate payload (schema + semantic checks: keys, CIDRs, unique IDs, group references, KeyChain aliases exist or are flagged as "cert missing").
4. Store secrets, upsert in one Room transaction.
5. Move file to `processed/` or delete; on failure move to `failed/` with a `.error.txt`.
6. Write `import_history`; if the active profile changed, reconnect.

## 9. Managed configurations and Knox (`config/managed`, `integrations/knox`)

### 9.1 Android managed configurations (primary, works with SOTI, Knox Manage, Intune, Workspace ONE)

`res/xml/app_restrictions.xml`, referenced from the manifest with `android.content.APP_RESTRICTIONS`. Proposed keys:

| Key | Type | Purpose |
|---|---|---|
| `provisioning_payload` | string (hidden) | Full provisioning JSON inline, same format as the file |
| `provisioning_directory` | string | Override watched folder |
| `delete_after_import` | bool | |
| `default_connect_target` | string | `profile:<id>` or `group:<id>` |
| `auto_connect_on_boot` | bool | |
| `allow_user_profiles` | bool | Show/hide the "+" wizard |
| `allow_profile_switch` | bool | Can the user pick another profile (app + large widget) |
| `allow_user_disconnect` | bool | |
| `allowed_protocols` | multi-select | |
| `kill_switch` | choice | `off`, `on`, `on_locked` (user cannot turn off) |
| `block_on_stop` | choice | `user`, `on`, `off`: locks staying blocked after a final failure |
| `split_tunnel_app_mode` / `split_tunnel_packages` | choice / string | Global per-app policy |
| `excluded_routes` / `allow_lan` | string / bool | |
| `dns_servers` / `search_domains` | string | Global overrides |
| `dns_filter_mode` / `dns_filter_upstream` / `dns_blocklist_urls` | choice / string / string | Ad blocking policy |
| `firewall_rules` | string (JSON array) | Admin firewall rules, locked |
| `health_check_url` / `failover_connect_timeout_sec` | string / integer | |
| `app_icon` | choice | Force a discreet icon (see 10.2) |
| `hide_launcher_icon` | choice | `user`, `hide`, `show`: locks hiding the launcher icon (wins over `app_icon`) |
| `app_lock` | choice | `user`, `off`, `changes`, `open`: locks the app lock (Settings → App lock) |
| `auto_connect_untrusted_wifi`, `auto_connect_mobile_data`, `disconnect_on_trusted_wifi` | choice | `user`, `on`, `off`: lock the Wi-Fi and mobile data rules (Settings → Automatic connection) |
| `trusted_wifi_ssids` | string | trusted Wi-Fi names, comma or newline separated |
| `theme` | choice | `system`, `light`, `dark` |
| `decryption_key` / `signing_public_key` | string (hidden) | Encrypted-envelope phase |

Behavior: `ManagedConfigRepository` reads `RestrictionsManager.applicationRestrictions` at app/service start and on `ACTION_APPLICATION_RESTRICTIONS_CHANGED` (dynamic receiver). Exposes `Flow<ManagedPolicy>`. Precedence: **managed config > imported file > user setting**. Changing a key from the MDM reconfigures the app live, which covers "reconfigure remotely" for SOTI and Knox without extra code.

### 9.2 Samsung Knox

- **Knox Manage / Knox Service Plugin** deliver the same managed configurations above. No Knox SDK needed for that.
- Knox device policies the admin can use with our app: always-on VPN + lockdown, pre-granting permissions, pushing certificates into the credential store, silent install/update.
- **Optional later phase (`integrations/knox`)**: Knox VPN SDK / Generic VPN framework, which lets Knox own per-app and per-profile VPN routing for a third-party VPN client. Requires Samsung Knox partner onboarding and a license key. Only worth it if a customer needs Knox-container VPN routing; managed configurations already cover remote reconfiguration.

### 9.3 Standard enterprise VPN deployment paths we support

- Android Enterprise managed configurations (9.1).
- Always-on VPN + lockdown set by the MDM.
- Certificates deployed by the MDM into the credential store and referenced by alias (`KeyChain.choosePrivateKeyAlias`; for managed devices, the MDM can pre-grant alias access with `DevicePolicyManager.grantKeyPairToApp` / delegated cert selection so no user prompt appears).
- File drop into the provisioning folder (8).

## 10. UI

### 10.1 Screens

- **Home**: connect toggle, state (including "failing over to X", "blocked by kill switch"), active profile/group, counters.
- **Profiles**: grouped by protocol, lock icon on admin profiles, "+" FAB opens the wizard (hidden if `allow_user_profiles = false`).
- **Wizard** (`feature/wizard`):
  1. Pick protocol: WireGuard, OpenVPN, IPsec/IKEv2, SSL VPN.
  2. WireGuard: import `.conf` file, scan QR code, or manual form (generate key pair button).
     OpenVPN: import `.ovpn` (SAF picker), then ask for credentials or pick a client cert if the file needs one.
     IKEv2: manual form (server, IDs, server CA, auth type with fields per type, cert picker from the user store). Optional import of strongSwan `.sswan` profiles.
     SSL VPN: manual form (flavor, server URL, group, credentials or cert).
  3. Name the profile, optional split tunnel, save, optional "connect now".
- **Failover groups**: drag to reorder, per-group policy.
- **Split tunneling**, **Firewall**, **Ad blocking**: as in section 7.
- **Settings**: theme, app icon, kill switch, import folder setup, diagnostics/log export, effective managed policy, licenses.

### 10.2 Dark mode and discreet app icon

- Theme: system / light / dark, Material You dynamic color on by default, stored in DataStore, overridable by `theme` managed key.
- App icon: several `<activity-alias>` entries in `app/` (default, "Calculator", "Notes", "Weather", plain), each with its own icon and label, only one enabled. Switch with `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)`. Notes: some launchers take a few seconds to refresh; the foreground notification uses a neutral small icon and configurable text when a discreet icon is active.

### 10.3 Widgets (`widget/`, Jetpack Glance) and Quick Settings tile

| Widget | Size | Content |
|---|---|---|
| Small | 1x1 / 2x1 | Status dot + short label (Connected / Off / Failing over) |
| Medium | 2x2 / 4x1 | Status, active profile name, Connect/Disconnect and Reconnect buttons |
| Large | 4x2+ | Status + scrollable list of profiles and groups; tap to switch. List hidden (status only) when `allow_profile_switch = false` |

Widgets observe `ConnectionManager.state` and are refreshed with `GlanceAppWidget.updateAll()` on state change. Actions go through `ActionCallback` -> a bound command into `AppVpnService`. If VPN consent is missing, a tap opens the app. Also a **Quick Settings tile** (`TileService`) for toggle.

## 11. Security notes

- Never log keys or passwords; redacting Timber tree.
- Secrets encrypted with a Keystore key usable without device unlock (always-on starts before unlock is possible after reboot; use device-protected storage for what the service needs at boot).
- Exclude DB and secrets from backup.
- Plain-text provisioning files are a known v1 risk: delete after import by default, prioritize encryption.
- Open source repo: never commit test keys that are used on real servers; `tools/test-servers` generates throwaway keys.

## 12. Testing

- Unit: parsers (golden `.ovpn`, `.conf`, `.sswan`, provisioning files), FailoverController with fake engines and virtual clock, RouteCalculator, firewall rule matching, DNS filter, policy precedence.
- Instrumented: Room migrations, importer on a real folder with both access methods, VpnService start with a fake engine, widgets.
- Manual matrix: each protocol on Wi-Fi/cellular, network switch, server down mid-session, kill switch leak test (no traffic during failover), always-on + lockdown, reboot auto-connect, SOTI and Knox managed config change.
- `tools/test-servers/`: docker-compose with WireGuard, OpenVPN (UDP and TCP/443), strongSwan (PSK, cert, EAP), ocserv.

## 13. Phased roadmap

**Phase 0: Skeleton.** Multi-module Gradle, convention plugins, Hilt, Room, DataStore, Compose shell with theme (dark mode), `core/model`, `tunnel/api`, `AppVpnService` with a fake engine, GitHub Actions CI (lint, unit tests), LICENSE (GPL-2.0-or-later).

**Phase 1: WireGuard + wizard v1.** WireGuardEngine, "+" wizard for WireGuard (file, QR, manual), profile list, connect/disconnect, notification, QS tile, always-on support, secrets storage.

**Phase 2: Provisioning file.** Envelope + payload format, JSON Schema, ImportPipeline, `Documents/VpnProvisioning` with All files access and SAF fallback, import history UI.

**Phase 3: Managed configurations.** `app_restrictions.xml`, policy repository and precedence, inline payload, locked profiles. Test with TestDPC, then SOTI MobiControl, then Knox Manage.

**Phase 4: Failover + kill switch + split tunneling.** FailoverController, HealthMonitor, fail-back, app kill switch, lockdown detection, per-app and per-route split tunneling, RouteCalculator.

**Phase 5: OpenVPN.** NDK build of ics-openvpn core, OpenVpnEngine, `.ovpn` wizard import, credentials and KeyChain certs.

**Phase 6: IPsec/IKEv2.** NDK build of strongSwan, Ikev2Engine with all auth types, KeyChain cert bridge, manual wizard form, `.sswan` import, cross-protocol failover tests.

**Phase 7: SSL VPN.** libopenconnect NDK build, SslVpnEngine (AnyConnect/ocserv first, then Fortinet and GlobalProtect), wizard form.

**Phase 8: Widgets + discreet icon.** Glance small/medium/large widgets, activity-alias icon switcher, `app_icon` / `allow_profile_switch` policy.

**Phase 9: Ad blocking + firewall.** Mode A filtering DNS and per-app block first; then `tunnel/packet` pipeline for local blocklists and IP/port/hostname rules, with benchmarks.

**Phase 10: Encrypted provisioning (done).** HPKE envelope via Tink, key delivery, signature verification, policy to reject plain-text files.

**Phase 11: Hardening and optional Knox SDK (done; Knox on hold).** SAML/SSO for SSL VPN, diagnostics export, battery testing, accessibility, release signing, optional Knox VPN framework integration.

**Phase 12: Mesh VPNs (6.6).** `tunnel/golib` (one Go library for every Go engine, gobind bindings), then NetBird (setup key, SSO, routes and DNS from the netmap, peer list on Home), then Tailscale (Headscale or Tailscale cloud, pre-auth key, browser login) on the same library. ZeroTier (C++, Ethernet frames over an IP tun) only if still needed afterwards.

## 14. Open questions

1. SSL VPN: which server products do you need first (Cisco AnyConnect/ocserv, Fortinet, Palo Alto GlobalProtect, other)? Or did "VPN over SSL" mean OpenVPN over TCP 443 / SSTP?
2. Is "Mobi" SOTI MobiControl? (Assumed yes.)
3. Firewall: is per-app blocking plus IP/port rules enough, or do you need inbound rules or logging of blocked connections?
