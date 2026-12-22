# Enterprise VPN assurance

Assessment of the 1.24.0 codebase, 16 December 2026. This is an engineering and deployment
plan. Pathfinder has no demonstrated FIPS validation or Cisco performance equivalence.
The ordinary build continues to support all seven engines.

## Enterprise Pilot build

The [separate pilot APK](building.md#enterprise-pilot) is for interoperability testing.
It has **no verified FIPS provider or approved-mode guarantee**. Keep regulated traffic
off the pilot until the evidence and release gates below have been satisfied.
The readiness checks remain in the source tree. Neither edition exposes a readiness page in Settings.

The pilot packages the strongSwan engine only. Deploy a managed configuration to
`com.pathfinder.vpn.enterprise` with a locked IKEv2 profile in `provisioning_payload`.
Grant this package access to the client key through Android KeyChain. The standard
package's key grants and profiles are separate. A policy excluding IKEv2 leaves no
usable protocols. User-created profiles and relay transports are unavailable. The app
kill switch and blocking after failure are enforced. Android lockdown remains a
separate device policy.

This example shows the required `ikev2` object inside a [provisioning profile](provisioning-file.md).
Use your gateway identity and assigned certificate alias.

```json
{
  "server": "vpn.example.org",
  "remoteId": "vpn.example.org",
  "auth": { "type": "certificate", "keyChainAlias": "pilot-client" },
  "ikeProposal": "aes256gcm16-prfsha384-ecp384",
  "espProposal": "aes256gcm16-ecp384"
}
```

`remoteId` must name the gateway: values that match any server (`%any`, `*`, `0.0.0.0`, `::`)
are refused. Both proposals must be explicit and exact. Leave `postQuantum` at its default (off).
This [strongSwan proposal pair](https://docs.strongswan.org/docs/latest/config/proposals.html)
limits negotiation to AES-256-GCM with a 128-bit tag, ECP-384 and the SHA-384 IKE PRF.
The pilot rejects alternative proposals at import and connection time. The Android
bridge stops negotiation if the parser requests defaults. The policy does not establish
the validation status of cryptographic implementations, certificate signatures,
entropy, provisioning, storage or the gateway.

## Choose the claim before changing the app

For a new US or Canadian federal deployment, plan around active **FIPS 140-3** modules.
FIPS 140-2 modules moved to Historical on 22 September 2026. Existing systems have separate
transition rules. Confirm the required level, agency profile, device fleet, gateway and
protected data flows with the customer. See [NIST CMVP FAQ, CL-4 and P-15–18](https://csrc.nist.gov/projects/cryptographic-module-validation-program/faqs).

* **Use validated modules.** Obtain the module certificate, Security Policy, supported
  operating environments and signed supplier mapping. Verify that the shipped module is
  unchanged as required and that every in-scope operation actually uses an approved service
  under its stated conditions. An algorithm test or AES setting alone is insufficient.
  Describe the exact scope of use. [NIST procurement guidance](https://csrc.nist.gov/projects/cryptographic-module-validation-program/validated-modules)
* **Validate a Pathfinder cryptographic module.** If the customer requires a certificate
  for a new boundary, engage an accredited cryptographic testing laboratory before
  implementation. Agree on the boundary, interfaces, roles, key handling, entropy,
  integrity, self-tests, error states, builds and maintenance plan. Budget for laboratory
  testing and CMVP review. Embedding a module grants no validation to the app.
  [CMVP program](https://csrc.nist.gov/projects/cryptographic-module-validation-program)

For example, [Samsung certificate 5521](https://csrc.nist.gov/projects/cryptographic-module-validation-program/certificate/5521)
and its [Security Policy](https://csrc.nist.gov/CSRC/media/projects/cryptographic-module-validation-program/documents/security-policies/140sp5521.pdf)
describe a specific Android 14 module and its operating conditions. A matching phone model,
Android version or hardware-backed key alone cannot establish which implementation a
Pathfinder operation used. No coverage from that certificate is assumed.

## Candidate for a validated deployment

Start with a separate managed build for one supported device and OS combination, one
gateway and one certificate-authenticated IKEv2/IPsec profile. Use
[NIST SP 800-77 Rev. 1](https://nvlpubs.nist.gov/nistpubs/SpecialPublications/NIST.SP.800-77r1.pdf)
for IPsec design. This inventory is a starting point for the lab.

| Path in this repository | Evidence or engineering needed |
|---|---|
| [strongSwan build](../tunnel/ikev2/src/main/jni/Android.mk) | Trace charon, libipsec, OpenSSL and plugin selection. Cover random generation, certificate operations, IKE key agreement and derivation, ESP, rekey and key destruction. Verify both control and data planes against the chosen module policy. |
| [OpenVPN](../tunnel/openvpn/src/main/cpp/CMakeLists.txt) and [OpenConnect](../tunnel/openconnect/src/main/cpp/CMakeLists.txt) | Separate native builds use bundled OpenSSL sources. Exclude initially. For later support, verify provider builds, integrity, initialization, approved services, negotiation and data channel coverage independently. |
| [Go engines](../tunnel/golib/src/main/go/go.mod) and ZeroTier | Omit initially. Standard [WireGuard](https://www.wireguard.com/protocol/) uses ChaCha20-Poly1305, outside the [approved security functions](https://csrc.nist.gov/projects/cryptographic-module-validation-program/sp-800-140-series-supplemental-information/sp800-140c). A Go build option cannot change that protocol. Assess other mesh implementations separately. |
| [Secret storage](../core/secrets/src/main/kotlin/com/pathfinder/vpn/core/secrets/SecretStore.kt) and Android KeyChain | Trace AES-GCM key generation, nonce handling, storage, certificate signing and credential provisioning to the actual providers. Obtain OEM evidence for each supported device and update. |
| [Password protection](../config/format/src/main/kotlin/com/pathfinder/vpn/config/format/ProvisioningCrypto.kt), [organization encryption](../config/format/src/main/kotlin/com/pathfinder/vpn/config/format/ProvisioningKeys.kt) and file signatures | Scope PBKDF2, AES-GCM, Tink HPKE, signature verification, exports and the administrator utility separately. Disable unsupported flows. Document the MDM delivery channel and who protects the payload. |
| Optional transports and supporting services | Include relay TLS, SSO, health checks, DNS over HTTPS, list downloads and update verification in the inventory. Remove optional paths until classified or covered. Review the gateway separately. |

### Release gates

1. Keep an evidence row per operation with the APK hash, ABI, device and OS build, linked
   binary or provider, version, CMVP number, status and expiry, Security Policy section,
   approved service, constraints, initialization checks, indicators where required, test
   result and review owner.
2. Obtain vendor and lab confirmation before changing or porting a module. Preserve required
   initialization, self-tests and error handling. Stop on failure, unsupported services or
   unverified environments. Provide a local reason without exposing key material.
3. Enforce the restricted set at build, import and connection time. Cover existing data,
   defaults, widgets, managed updates, failover members, reconnect and rekey. Prevent
   fallback to another provider or suite. Verify negotiated results at both ends.
4. Recheck certificate status, supported environments and binary provenance for each app,
   dependency, OS and device update. Require a documented decision before rollout.

## Managed pilots with today's build

Use [Android Enterprise always-on and lockdown](https://developer.android.com/work/dpc/network-telephony.html)
for covered apps. Android maintains the service lifecycle while Pathfinder manages the
gateway connection. See [Android VPN guidance](https://developer.android.com/develop/connectivity/vpn).
Pilot on recoverable devices. Deliver trust anchors, the client certificate and a working
profile before enforcing lockdown. Prove the MDM can recover from an expired certificate
or unavailable gateway before expanding deployment.

For an IKEv2 pilot, use an explicit `allowed_protocols` list containing only `ikev2`
(an empty list permits all), a managed default, full routes, no LAN or app exclusions,
`allow_user_profiles=false` and `allow_profile_switch=false`. Consider `kill_switch=on_locked`,
`block_on_stop=on` and `always_reconnect=on` after proving recovery. Require device screen
lock. Disable user disconnect only after the recovery drill succeeds. For folder delivery,
require encryption and the configured signing key. The encryption requirement does not
apply to the managed payload. These settings do not establish FIPS compliance.
See [managed configuration](managed-configuration.md) and [known limitations](known-limitations.md).

## Compare reliability with Cisco Secure Client

Cisco's [mobile matrix](https://www.cisco.com/c/en/us/td/docs/security/vpn_client/anyconnect/Cisco-Secure-Client-5/feature/guide/AnyConnect_Mobile_Platforms_and_Features_Guide.html)
lists Android roaming, backup servers, dead-peer detection, keepalives, rekey and FIPS
140-2 Level 1. Its [mobile administrator guide](https://www.cisco.com/c/en/us/td/docs/security/vpn_client/anyconnect/Cisco-Secure-Client-5/admin/guide/b-cisco-secure-client-admin-guide-5-1/b_AnyConnect_Administrator_Guide_4-4_chapter_01101.html)
describes strict certificate trust and revocation controls. The VPN 140-3 statement in
the [5.1 release notes](https://www.cisco.com/c/en/us/td/docs/security/vpn_client/anyconnect/Cisco-Secure-Client-5/release/notes/release-notes-cisco-secure-client-5-1.html)
specifies desktop. Obtain independent Android evidence for a procurement comparison.

Use the same managed phones, policy, compatible gateway, protocol, server location,
DNS and network conditions. Record exact versions and negotiated settings. Alternate
clients between paired trials. Measure recovery from network availability to the first
successful private application request alongside the time the UI reports connected.
Record success rate, median, p95, worst time, battery use, crashes and manual interventions.
Keep failures in the denominator. Cisco's feature list provides no recovery-time guarantee.

| Scenario | Required observation |
|---|---|
| Boot, upgrade, service restart and delayed MDM delivery | Correct profile applied, policy respected, recovery without opening the UI |
| Wi-Fi to cellular and back, airplane mode, captive portal, sleep and wake | Accurate status, no offline server rotation, recovery after connectivity returns |
| Gateway outage, rekey, fail-back, failed preferred and current servers | Continuous health checks, ordered backups, bounded attempts, cancellation on disconnect |
| Certificate expiry, renewal, revoked trust and unavailable revocation service | Expected trust decision under written policy, clear remediation, no unauthorized override |
| Lockdown and split policy on IPv4, IPv6 and dual stack | Confirm expected app and DNS routing during connection changes, record platform exceptions separately |
| Diagnostics, low storage and canceled sharing | Limited default report, no crash, explicit consent for detail |

Treat a policy violation, crash or unrecoverable session as a release blocker. Agree
on recovery and battery thresholds before the pilot. Include Android 11, representative
fleet builds and current target devices. Run sustained tests spanning multiple rekeys.

### Automated coverage

The project uses Hilt, Compose, JUnit Jupiter, coroutine virtual time and hand-written
fakes. The targeted suites cover connection orchestration, callback ordering, report
contents and redaction. Run them with
`./gradlew :tunnel:orchestrator:testDebugUnitTest :tunnel:service:testDebugUnitTest :feature:diagnostics:testDebugUnitTest`.
See [building](building.md) for the wider suite. JVM tests cannot establish gateway
interoperability, on-device traffic behavior, cryptographic validation or Cisco parity.
