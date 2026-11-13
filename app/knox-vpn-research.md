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

## Open questions

1. Nothing documented says Knox rebinds or restarts a force-stopped client. First confirm on a device what restarts AnyConnect: logcat `ActivityManager` "Start proc ... caller=" right after a force stop.
2. Spike: give `tools/testdpc` the `knoxsdk.jar` and a DEVELOPMENT license key. Call `getGenericVpnPolicy("com.example.pathfinder_vpn", 0)` with a Knox profile. Check that `VPN_BIND_RESULT` is true for us, then force stop and watch for a rebind.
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
