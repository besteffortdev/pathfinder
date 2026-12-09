# Managed configuration (MDM)

Pathfinder VPN reads Android **managed configurations** (app restrictions). Any EMM that
supports them can configure it remotely: SOTI MobiControl, Samsung Knox Manage / Knox Service
Plugin, Microsoft Intune, VMware Workspace ONE, and others. Changes apply live, without
restarting the app.

Application ID (package name): `com.pathfinder.vpn`. Versions up to 1.18.1 were
`com.example.pathfinder_vpn`, which Android treats as a different app: install the new one, point
always-on, managed configuration and any allow lists at the new ID, provision it again, then remove
the old app.

Precedence: **managed configuration > provisioning file > user setting**.

## Keys

Keys whose default is `user` leave the choice to the user (or to a provisioning file).

| Key | Type | Values / default | Effect |
|---|---|---|---|
| `provisioning_payload` | hidden string | a complete `*.vpnconf.json` document | Desired state: its profiles and groups are imported **locked**, replacing the previous payload's. Clearing it removes them. See [Provisioning file reference](provisioning-file.md); a profile's `network.transport` (WebSocket relay to a wstunnel server) comes through here too. |
| `provisioning_directory` | string | default `Documents/VpnProvisioning` | Absolute path of the watched folder. |
| `provisioning_signing_key` | string | PEM public key (EC P-256, RSA or Ed25519) | Folder files apply on their own only with a matching `<file>.sig`; others are refused. Without it, the user approves each folder file. See [Signing](provisioning-file.md#signing). |
| `provisioning_decryption_key` | string | one or more PEM X25519 private keys | Files encrypted for one of these keys open without a password (folder and **Import a file**). Several blocks while rotating. See [Organization key](provisioning-file.md#organization-key). |
| `provisioning_require_encryption` | bool | `false` | Refuse folder files and picked files that are not encrypted (organization key or password). `provisioning_payload` is not affected. |
| `delete_after_import` | bool | `true` | Delete provisioning files after import (else move to `processed/`). |
| `default_connect_target` | string | a profile or group id or name, optionally after `profile:` or `group:` | Default connection, used by Home, the tile, always-on VPN and auto-connect. Names ignore case; ids win over names; without a prefix, profiles are tried before groups. Pushed once, as soon as it matches a profile or group; combine with `allow_profile_switch = false` to keep it. |
| `auto_connect_on_boot` | bool | `false` | Connect the default target after the device starts. Always-on VPN is more reliable. |
| `auto_connect_untrusted_wifi` | choice | `user`, `on`, `off` | Locks "Connect on Wi-Fi networks you don't trust": connects the default target when the device joins such a network. Needs the location permission "Allow all the time" (Android hides Wi-Fi names otherwise); grant it in your device policy. |
| `auto_connect_mobile_data` | choice | `user`, `on`, `off` | Locks "Connect on mobile data". |
| `disconnect_on_trusted_wifi` | choice | `user`, `on`, `off` | Locks "Disconnect on trusted Wi-Fi". Never disconnects while *Block connections without VPN* is on. Set here, it disconnects even when `allow_user_disconnect` is `false` (the user's own switch doesn't). |
| `trusted_wifi_ssids` | string | network names, comma or newline separated | Replaces the user's trusted networks. Names longer than 32 bytes are ignored. |
| `allow_user_profiles` | bool | `true` | Let the user add, clone and edit profiles. |
| `allow_profile_switch` | bool | `true` | Let the user choose another profile or group (app and large widget). |
| `allow_user_disconnect` | bool | `true` | Let the user disconnect from the app, notification, widgets and tile. |
| `allowed_protocols` | multi-select | `wireguard`, `openvpn`, `ikev2`, `sslvpn`, `netbird`, `tailscale`, `zerotier`; none = all | Profiles of other protocols can't be used or added. |
| `theme` | choice | `user`, `system`, `light`, `dark` | Force the theme. |
| `kill_switch` | choice | `user`, `off`, `on`, `on_locked` | `off`/`on` set the user's switch once; `on_locked` forces it on. |
| `block_on_stop` | choice | `user`, `on`, `off` | Locks "Stay blocked when no profile works, until you disconnect". It only acts while the kill switch is on, so pair `on` with `kill_switch` = `on_locked`. |
| `always_reconnect` | choice | `user`, `on`, `off` | Locks "Always reconnect": after a failure the app tries the default connection again every 10 s, reading changed profiles each time, until the user disconnects. With `allow_user_disconnect` = false the tunnel never stops by itself, so a profile that only works once the MDM agent resolves its variables connects as soon as the corrected payload arrives. Keep the kill switch off (or exclude the MDM agent) if the agent needs the network meanwhile. |
| `split_tunnel_app_mode` | choice | `user`, `all`, `include_only`, `exclude` | Replaces every profile's app selection. |
| `split_tunnel_packages` | string | package names, comma or newline separated | Apps for the mode above. |
| `excluded_routes` | string | CIDRs, comma separated | Ranges that bypass the VPN for every profile. |
| `allow_lan` | bool | `false` | `true`: local networks bypass the VPN for every profile. |
| `health_check_url` | string | URL answering `204` | Replaces every group's health check. |
| `failover_connect_timeout_sec` | integer | `0` = keep each group's | Seconds per connection attempt. |
| `app_icon` | choice | `user`, `default`, `calculator`, `notes`, `weather`, `plain` | Force the launcher icon; a discreet one also neutralizes the notification. |
| `hide_launcher_icon` | choice | `user`, `hide`, `show` | Locks "Hide from the home screen and app list". `hide` removes every launcher icon, even with `app_icon` set; `show` keeps one. A hidden app opens from App info, the Quick Settings tile or the notification. |
| `app_lock` | choice | `user`, `off`, `changes`, `open` | Locks **Settings → App lock**. `changes` asks for the device's fingerprint, face or screen lock before settings, profiles and sign-in details (connecting and switching stay free); `open` before opening the app. Needs a device screen lock: require a passcode in your device policy, or nothing is locked. |
| `dns_filter_mode` | choice | `user`, `off`, `upstream`, `local` | Force ad blocking off, through a filtering DNS, or with local blocklists. |
| `dns_filter_upstream` | string | IPs, or one `https://` DoH URL | Filtering resolver for `upstream`. |
| `dns_blocklist_urls` | string | `https://` URLs, comma or space separated | Blocklists for `local`. |
| `dns_block_doh` | choice | `user`, `on`, `off` | Locks "Block DNS-over-HTTPS servers": with ad blocking on, well-known DoH servers are blocked by name and by address (HTTPS to them is refused) so apps fall back to DNS the filter sees. |
| `firewall_rules` | string | JSON array of [firewall rules](provisioning-file.md#firewall-rules) | Evaluated before all other rules; the user can't change them. |
| `firewall_default` | choice | `user` (default), `block`, `allow` | What happens to traffic no rule matches. `block`: only what an *Allow* rule matches gets through (DNS lookups to the VPN's DNS servers and the app's own connections excepted). `block` and `allow` lock the user's switch. |

The user sees what is in force in **Settings → Managed by your organization**. Values the app
couldn't use (a bad CIDR, invalid JSON…) are listed there as *Ignored*.

## Recommended device policies

- **Always-on VPN with lockdown** for Pathfinder VPN (`setAlwaysOnVpnPackage(…, lockdown = true)`;
  SOTI and Knox expose it). No traffic leaves the device without the VPN, even before the app
  starts.
- **Block force stop.** Android never restarts a force-stopped app, not even the always-on VPN:
  it stays down (with lockdown, the device is offline) until the user opens it (it then
  reconnects by itself), the device restarts or the app is updated. Prevent it with `setUserControlDisabledPackages` (Android 11+,
  device owner; also blocks Clear data) or Knox `ApplicationPolicy.addPackagesToForceStopBlackList`.
- **Keep the VPN settings locked**: the `DISALLOW_CONFIG_VPN` restriction stops the user turning
  always-on off, and `setUninstallBlocked` stops removing the app.
- **Pre-grant VPN consent** by making it the always-on VPN, so the user never sees Android's
  VPN request. Android then starts the VPN by itself, with no tap in the app: right after
  installing, the app waits for the profiles from `provisioning_payload` and connects to the
  default connection (`default_connect_target`) as soon as it exists, and as always-on VPN it
  keeps retrying instead of giving up (Android would not restart it).
- **Install client certificates** into the credential store and reference them by alias
  (`keyChainAlias`). On managed devices, grant the alias to the app
  (`DevicePolicyManager.grantKeyPairToApp`) to skip the certificate prompt.
- **All files access** (`MANAGE_EXTERNAL_STORAGE`) if you use the provisioning folder instead of
  `provisioning_payload`.

## Example: SOTI or any EMM with a JSON field

Paste the provisioning document into `provisioning_payload`. Some consoles don't show hidden
keys. In that case, use the provisioning folder with a file-sync policy.

## Testing without an MDM

`tools/testdpc` is a minimal device-owner app for testing on an emulator or a spare device
**without accounts**:

```sh
adb install tools/testdpc/build/outputs/apk/debug/testdpc-debug.apk
adb shell dpm set-device-owner com.pathfinder.vpn.testdpc/.AdminReceiver
# The JSON object replaces the whole configuration; {} clears it.
adb shell am broadcast -a com.pathfinder.vpn.testdpc.SET \
  -n com.pathfinder.vpn.testdpc/.SetRestrictionsReceiver \
  --es json "$(printf '%s' '{"allow_user_disconnect":false,"theme":"dark"}' | base64 -w0)"
```

It is a test tool only, never ship it.
