# Importing configurations

There are four ways to get a VPN configuration into Pathfinder VPN:

| Way | Best for | Profiles can be edited by the user |
|---|---|---|
| Import a file in the wizard (`.conf`, `.ovpn`, `.sswan`) | One profile from a VPN provider | Yes |
| Scan a WireGuard QR code | Phones set up from a WireGuard server's QR | Yes |
| Provisioning file (`*.vpnconf.json`) | Several profiles, groups and settings at once | Yes, but they can't be deleted while `locked` |
| Managed configuration (MDM) | Company devices | No: locked and owned by the organization |

When the same profile `id` comes from several sources, the organization's version wins over a
provisioning file's, which wins over what the user created. Imports never touch profiles the
user created on the device.

## Single files in the wizard

Tap **Add profile** on Home, then pick the protocol.

### WireGuard `.conf`

Choose **Import a .conf file** and pick a standard `wg-quick` file:

```ini
[Interface]
PrivateKey = <base64 key>
Address = 10.8.0.2/32
DNS = 10.0.0.1

[Peer]
PublicKey = <server base64 key>
Endpoint = vpn.example.com:51820
AllowedIPs = 0.0.0.0/0, ::/0
PersistentKeepalive = 25
```

`PreSharedKey`, `MTU`, `ListenPort` and several `[Peer]` sections are supported. wg-quick
scripts (`PostUp`, `PreDown`…) and `Table` are ignored.

### WireGuard QR code

Choose **Scan a QR code** and scan the code your server shows (for example `qrencode -t ansiutf8 < client.conf`).
The camera is used only for scanning; the QR holds the same text as a `.conf` file.

### OpenVPN `.ovpn`

Choose **Import a .ovpn file**. The file must be a client configuration for a `tun` device with
its certificates and keys **inline**:

```text
client
dev tun
proto udp
remote vpn.example.com 1194
auth-user-pass
<ca>
-----BEGIN CERTIFICATE-----
...
</ca>
<tls-crypt>
...
</tls-crypt>
```

- Supported inline blocks: `<ca>`, `<cert>`, `<key>`, `<tls-auth>`, `<tls-crypt>`, `<tls-crypt-v2>`, `<pkcs12>`, `<extra-certs>`.
- Rejected: `dev tap`, server configs, and references to other files (`ca ca.crt`). Paste the
  file contents inside the matching `<…>` block instead.
- Removed for safety: scripts (`up`, `down`, `script-security`…) and `management` lines.
- A warning appears when nothing checks that the server certificate belongs to a server
  (`remote-cert-tls server`, `verify-x509-name` or `peer-fingerprint`): any other client of the
  same VPN could then pose as the server and collect passwords. Ask your administrator to add one.
- If the file has `auth-user-pass` without credentials, the wizard asks for them. You can change
  them later with **⋮ → Sign-in details** on Home.
- If the file has no `<cert>`, you can use a certificate from Android's credential store with
  **⋮ → Certificate** (install it first in Android Settings → Security → Encryption &
  credentials → Install a certificate).

### strongSwan `.sswan` (IKEv2)

Choose **IPsec / IKEv2 → Import a .sswan file**. This is the JSON profile format of the strongSwan
Android app. It fills the IKEv2 form: server, identities, authentication type, CA certificate.
If it contains a PKCS#12 client certificate, the wizard opens Android's certificate installer;
pick the installed certificate on the form afterwards.

## Provisioning folder

For several profiles at once, failover groups and settings, write a provisioning file (see the
[provisioning file reference](provisioning-file.md)) and put it on the device:

```text
/storage/emulated/0/Documents/VpnProvisioning/<anything>.vpnconf.json
```

Open **Home → Import** to set up access to that folder once:

- **Allow all files access** (recommended). The app watches the folder and picks up new files a few
  seconds after they appear. An MDM can grant this permission in advance (SOTI:
  `appops set com.example.pathfinder_vpn MANAGE_EXTERNAL_STORAGE allow`).
- **Pick the folder** (no special permission). The app checks it every 15 minutes, at app start,
  and when you open the Import screen or tap **Scan now**.

**Import a file** on the same screen imports one file from anywhere, once.

**Approval.** Any app can create files in `Documents/` without a permission, so a file that
appears in the folder is never applied unseen. It waits on the Import screen (with a notification)
and lists what it would change: profiles, the default connection, the kill switch, ad blocking DNS,
firewall rules. Tap **Apply**, or **Don't apply** to move it to `failed/`. When your organization
sets a signing key (`provisioning_signing_key`), files signed with it apply on their own and
unsigned ones are refused (see [Signing](provisioning-file.md#signing)). Files encrypted for your
organization's key (`provisioning_decryption_key`) open without a password but still wait for
Apply unless signed; a password-protected file
asks for its password on the card. With `provisioning_require_encryption`, clear-text files are
refused, here and in **Import a file**.

What happens to a file:

1. A file with the same contents as an earlier import is skipped (shown as *duplicate*).
2. Each profile is checked on its own: one bad profile is reported but doesn't block the others.
3. Keys and passwords go into Android Keystore-encrypted storage.
4. The file is then **deleted** (default) or moved to `processed/`, because it holds
   clear-text secrets. Turn off **Delete files after import** to keep it in `processed/`.
5. The **History** list shows what was imported, unchanged or removed, with errors and warnings.

`"mode": "merge"` adds and updates by `id`. `"mode": "replace"` also removes profiles and groups that
earlier files imported and this file no longer lists.

**Password-protected files**: **Import a file** asks for the password. In the folder, the file's
card shows **Enter password**; once it's unlocked, the card lists what the file changes and you
apply it as usual. A wrong password asks again. See
[Password protection](provisioning-file.md#password-protection).

## Exporting (moving to another device)

**Home → Import → Export to a file** writes a provisioning file (`pathfinder-<date>.vpnconf.json`)
that **Import a file** or the provisioning folder reads on another device. First it offers a
**password** (8 characters or more, typed twice): the file is then encrypted, and the other device
asks for the password. Without one, the keys are in clear text. A forgotten password can't be
recovered. The file contains:

- your profiles, with their keys and passwords (keep the file private and delete it once
  imported);
- your failover groups (members that weren't exported are dropped);
- your firewall rules, your ad blocking settings, the default connection and the kill switch.

Left out: locked profiles and groups (from your organization's file or MDM) and firewall rules that
came from a file or the MDM. The screen lists what was left out and what needs attention:

- Client and CA certificates stay in Android's credential store: only their alias is exported, so
  install the same certificate on the other device.
- Disabled profiles come back enabled.
- Imported firewall rules are locked on the other device, like any rule from a file.

Don't save the export in the provisioning folder of the same device: it would be imported again,
and profiles created on this device are never overwritten by a file.

## Managed configuration

An MDM can push the same JSON document in the hidden `provisioning_payload` key, with no file on the
device. Those profiles are locked, and clearing the key removes them. See
[Managed configuration](managed-configuration.md).

## Validating a file before sending it

The JSON Schema is in [`config/format/schema/vpn-provisioning.schema.json`](../config/format/schema/vpn-provisioning.schema.json),
with a complete example in [`example.vpnconf.json`](../config/format/schema/example.vpnconf.json).
Any JSON Schema 2020-12 validator works, for example:

```sh
npx ajv-cli validate --spec=draft2020 -s config/format/schema/vpn-provisioning.schema.json -d my.vpnconf.json
```

The app runs the same checks, and also checks key formats, unique ids and group references.
