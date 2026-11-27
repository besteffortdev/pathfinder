# Knox VPN framework: research notes (2026-11-12)

Goal: understand what restarts Cisco AnyConnect after a force stop and whether Pathfinder can do the same.

## How a vendor client integrates

- SDK: `knoxsdk.jar`. It is not on Maven. Download it from developer.samsungknox.com (account needed, SDK Agreement): SDK Tools > SDK Downloads. Add `supportlib.jar` if the app targets API 26 or lower.
- The client keeps extending `VpnService`, passes a `GenericVpnContext` to `prepare()` and calls `Builder.setSession(profileName)` in `establish()`. `GenericVpnService` is the legacy Knox 2.0 route; don't use it.
- The client exposes a bind intent with action `<packageName>.BIND_SERVICE`. Calls are accepted only from `Process.SYSTEM_UID`.
- The client implements the `IKnoxVpnService` AIDL so an MDM can configure it. Methods named in the docs: `startConnection`, `stopConnection`, `removeConnection`, `setAutoRetryOnConnectionError`, `setServerCertValidationUserAcceptanceCriteria(String, boolean, in List<String>, int)`.
  - The full AIDL and the manifest details were on seap.samsung.com, which no longer resolves. The PDF https://docs.samsungknox.com/dev/knox-sdk/assets/IKnoxVpnService_Description.pdf could not be parsed by the fetch tool; read it manually.
  - The interface probably ships inside `knoxsdk.jar`.
- Docs say "the SDK does not require any licensing" for the vendor side. The MDM needs a license with `com.samsung.android.knox.permission.KNOX_VPN_GENERIC`; Knox Service Plugin needs a free KPE Premium license.
- Not supported: secondary users. A device-wide client must be in user 0. The work profile is a separate VPN scope.

## How an MDM targets a client

- `EnterpriseKnoxManager.getGenericVpnPolicy(vpnClientPackageName, userId)`, then `createVpnProfile(json)`, `addPackagesToVpn`, `activateVpnProfile(profile, true)`, `getState`.
- The framework binds to the vendor app and broadcasts `com.samsung.android.mdm.VPN_BIND_RESULT` with extras `vpn_bind_vendor` (package) and `vpn_bind_status`.
- Profile JSON: `KNOX_VPN_PARAMETERS` with three objects:
  - `profile_attribute`: `profileName`, `host`, `vpn_type`, `vpn_route_type`.
  - `knox`: `uidpid_search_enabled`, `chaining_enabled`, `ConnectionType` = `keepon` (default; the tunnel does not depend on apps starting) | `ondemand`.
  - `vendor`: free-form, defined by the vendor (AnyConnect uses `AnyConnectVPNConnection`).
- **Knox Service Plugin limits this:** the VPN Vendor field is a fixed dropdown (Knox built-in, Cisco AnyConnect, Pulse Secure, Net Motion, Sectra Mobile, STEE) with no free-text package. Pathfinder cannot be chosen through KSP. Only an MDM that calls the Knox SDK directly with our package name could target it.

## What Cisco AnyConnect does (researched 2026-11-27)

AnyConnect is a stock `VpnService` app that also implements the Knox VPN vendor side (Cisco guide 214488, 2019, "Knox 2.2 and above"):

- It implements every `IKnoxVpnService` call. The MDM creates the profile with `KNOX_VPN_PARAMETERS`, and its `vendor` object is `AnyConnectVPNConnection` with these keys:
  - `host`: ASA name, address or group URL.
  - `authentication`: for IPsec only. One of `EAP-AnyConnect` (default), `EAP-GTC`, `EAP-MD5`, `EAP-MSCHAPv2`, `IKE-PSK`, `IKE-RSA`, `IKE-ECDSA`.
  - `ike-identity`, `usergroup`.
  - `certalias`: a KeyChain alias, which the user approves once.
  - `ccmcertalias`: a Knox TIMA CCM key, which must be allowed through the Knox `CertificatePolicy`.
- With `vpn_route_type` 1 (per-app VPN), Knox itself routes the packages the MDM added (`addPackagesToVpn`, `addAllContainerPackages`) into AnyConnect's tun. This includes apps in the Knox/work container, while AnyConnect itself stays in user 0.
- With `uidpid_search_enabled` 1 ("inline packet metadata"), Knox prepends 8 bytes to every packet read from the tun: a 4-byte uid, then a 4-byte pid. The byte order is not documented. AnyConnect forwards this so the ASA can apply per-app policies. This is a Cisco headend feature; nobody else uses it.
- Knox stores only `profile_attribute` and `knox`. The `vendor` object is handed to the client, which keeps it.
- Samsung's SRG rules require two behaviours:
  - On a server certificate problem (name mismatch, key usage, revocation), show a status bar warning, suspend the VPN, then show an allow/deny dialog. Allow means skip the check for this connection only.
  - Use FIPS-capable crypto (`setVpnModeOfOperation`).
- Knox calls `startConnection` itself when a profile is idle or failed and a network comes up. For `ConnectionType` `keepon` it keeps the profile up without waiting for apps. The client must close the tunnel when the network drops. `setAutoRetryOnConnectionError` asks for retries on timeouts and lost servers, but not on configuration or authentication errors.

## AIDL (`IKnoxVpnService_Description.pdf`, 2013; read on 2026-11-27)

Package `com.samsung.android.knox.net.vpn.serviceprovider` (was `com.sec.vpn` before Knox 3.4). The 16 methods in document order:

1. `int createConnection(in String jsonProfile)`: 0 = ok, 1 = not created
2. `int removeConnection(String profileName)`
3. `String getConnection(String profileName)`
4. `List<String> getAllConnections()`
5. `boolean setUserCertificate(String profileName, in byte[] pkcs12Blob, String password)`
6. `boolean setCACertificate(String profileName, in byte[] blob)`
7. `CertificateInfo getUserCertificate(String profileName)`
8. `CertificateInfo getCACertificate(String profileName)`
9. `int startConnection(String profileName)`
10. `int stopConnection(String profileName)`
11. `int getState(String profileName)`: IDLE 1, CONNECTING 2, DISCONNECTING 3, CONNECTED 4, FAILED 5, DELETED 6
12. `String getErrorString(String profileName)`
13. `int getVpnModeOfOperation(String profileName)`: 1 = FIPS
14. `int setVpnModeOfOperation(String profileName, int vpnMode)`
15. `boolean setServerCertValidationUserAcceptanceCriteria(String profileName, boolean enableValidation, in List<String> condition, int frequency)`
16. `boolean setAutoRetryOnConnectionError(String profileName, boolean enable)`

Don't write this AIDL by hand. Binder transaction codes follow the order in the real `.aidl`, and the `CertificateInfo` parcel layout is not documented. Both have to come from `knoxsdk.jar`.

## Can Pathfinder do the same?

Yes for the vendor side. The app already has the pieces:

| Knox call | Pathfinder |
|---|---|
| `createConnection(json)` | Read `vendor.PathfinderVpnConnection`, which holds one profile in the `*.vpnconf.json` profile format. Import it through `ImportPipeline` as a locked profile from a new source, `KNOX` (precedence like `MANAGED_CONFIG`). Its name is `profile_attribute.profileName`. |
| `removeConnection` / `getConnection` / `getAllConnections` | Delete it, write it back (`ProfileFormats`), or list the KNOX profiles. |
| `setUserCertificate` (PKCS#12) | SecretStore: SSL VPN already takes a PKCS#12. OpenVPN and IKEv2 would need a PKCS#12 key outside KeyChain, which is new work. |
| `setCACertificate` | The profile's server CA PEM. IKEv2 has it already; OpenVPN uses an inline `<ca>`. |
| `startConnection` / `stopConnection` / `getState` / `getErrorString` | `ConnectionManager` with target `profile:<id>`, and the service state mapped to 1–6. |
| `setAutoRetryOnConnectionError` | A single-profile plan already retries forever once connected. Map `false` to "stop after the first failed round". |
| `setServerCertValidationUserAcceptanceCriteria` / FIPS | Return false at first. The SRG allow/deny dialog is the only new UI. FIPS isn't possible: OpenSSL 4.1 isn't built in FIPS mode and wireguard-go isn't FIPS. |
| `vpn_route_type` 1 | Knox picks the apps. Our own per-app split tunnel must then stay out of the way (no `addAllowedApplication`). |
| `uidpid_search_enabled` | Say "not supported" in Samsung's checklist. If a device sets it anyway, `PacketPipeline` strips the 8 bytes. That path could also give the firewall the uid for free. |

Code changes:

- A new `integrations/knox` module (design section 3), with `knoxsdk.jar` as `compileOnly`; the classes are in Samsung's framework on the device.
- An exported `KnoxVpnBinderService` with action `com.pathfinder.vpn.BIND_SERVICE`. It refuses any caller whose uid isn't `Process.SYSTEM_UID`. It isn't enabled on non-Samsung devices.
- Pure mapper, done 2026-11-27 and unit-tested: `KnoxVpnProfiles.parse` (config/format) and `knoxVpnState` (core/model). A later `ProfileSource.KNOX` replaces the `MANAGED_CONFIG` the caller passes for now.
- In `AppVpnService`, `Builder.setSession` must equal the Knox profile name when it's a KNOX profile. Knox matches its profile to the tun by that name. Pass a `GenericVpnContext` to `prepare` for that session.
- Limits:
  - One VPN at a time: our service runs one tunnel, so a second active Knox profile from us fails.
  - WireGuard, OpenVPN, IKEv2 and SSL VPN fit this model. Mesh protocols (NetBird, Tailscale, ZeroTier) don't fit Knox per-app routing well; refuse them in `createConnection` at first.

Blockers (none of them is code):

1. **SDK download.** `knoxsdk.jar` needs a free Samsung developer account and acceptance of the SDK agreement. Nothing can be compiled without it.
2. **Licence.**
   - The FAQ says Knox Partner Program licences are needed "for both the VPN service and" MDM policies. The vendor overview says the vendor side needs no licence. Ask Samsung.
   - A free development KPE key is enough for `tools/testdpc`.
3. **Reaching admins.**
   - Knox Service Plugin's vendor list is fixed (Cisco, Pulse, NetMotion, ...). Knox Manage and Headwind can't target us.
   - Only an MDM that calls `getGenericVpnPolicy("com.pathfinder.vpn", 0)` with a free package name can. BlackBerry UEM has a vendor JSON field; SOTI is to check.
   - Getting into KSP means going through Samsung: send the 17-question checklist to `knoxvpn@sisa.samsung.com`, plus the Knox Partner Program.
4. **What it gains over managed configurations:**
   - Knox per-app routing into the work container.
   - VPN chaining.
   - A Knox-driven restart after network changes.
   - Nothing yet shows it restarts a force-stopped app (open question 1).

## Open questions

1. Nothing documented says Knox rebinds or restarts a force-stopped client. First confirm on a device what restarts AnyConnect: logcat `ActivityManager` "Start proc ... caller=" right after a force stop.
2. Spike: give `tools/testdpc` the `knoxsdk.jar` and a DEVELOPMENT license key. Call `getGenericVpnPolicy("com.pathfinder.vpn", 0)` with a Knox profile. Check that `VPN_BIND_RESULT` is true for us, then force stop and watch for a rebind.
3. Does the KSP dropdown ever accept other vendors, or would Samsung add one on request (Knox Partner Program)?

## Sources

- https://docs.samsungknox.com/dev/knox-sdk/features/vpn-providers/overview/
- https://docs.samsungknox.com/dev/knox-sdk/features/vpn-providers/implementation/
- https://docs.samsungknox.com/dev/knox-sdk/features/mdm-providers/vpn/about-knox-vpns/
- https://docs.samsungknox.com/dev/knox-sdk/features/mdm-providers/vpn/vpn-profile-configuration/
- https://docs.samsungknox.com/dev/knox-sdk/features/mdm-providers/vpn/knox-vpn-json-message-definition/
- https://docs.samsungknox.com/dev/knox-sdk/get-started/install-the-sdk/
- https://docs.samsungknox.com/admin/knox-platform-for-enterprise/knox-service-plugin/configure-advanced-policies/vpn-policies/
- https://docs.samsungknox.com/admin/knox-platform-for-enterprise/knox-service-plugin/policies/
- https://www.cisco.com/c/en/us/support/docs/security/anyconnect-secure-mobility-client/214488-anyconnect-samsung-knox-vpn-mdm-integrat.html
- https://docs.samsungknox.com/dev/knox-sdk/kbas/isv-vpn-client-app-requirements-for-communicating-with-the-knox-sdk/
- https://docs.samsungknox.com/dev/knox-sdk/faq/vpn-provider/
- https://docs.samsungknox.com/dev/knox-sdk/features/vpn-providers/security-requirements/
- https://docs.samsungknox.com/dev/knox-sdk/assets/IKnoxVpnService_Description.pdf
