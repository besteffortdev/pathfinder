# Creating and managing profiles

A **profile** is one VPN connection (one server, one protocol). A **failover group** is an ordered
list of profiles tried one after the other.

## Adding a profile

On Home, tap **Add profile**, then answer **Which kind of VPN?** The button is hidden when your
organization doesn't allow user profiles (`allow_user_profiles`), and protocols it doesn't allow
are not offered.

The last step always asks for a **name** and offers **Connect after saving**. The first profile you
add becomes the default connection.

### WireGuard

**Where is the configuration?**

- **Import a .conf file** or **Scan a QR code**: see [Importing configurations](importing.md).
- **Enter it manually**:
  - *This device*: paste the private key, or tap **Generate key pair**. Send the **public key**
    shown to the server's administrator so they can add this device as a peer.
  - Address(es) of this device in the tunnel, e.g. `10.8.0.2/32`, and optional DNS servers.
  - *Server*: its public key, endpoint (`host:port`), allowed IPs (`0.0.0.0/0, ::/0` to send
    everything through the VPN), optional pre-shared key and keepalive (25 s helps behind NAT).

### OpenVPN

**Import a .ovpn file** from your provider or administrator. If the file asks for a user name and
password, the wizard asks for them. If it needs a client certificate that isn't inside the file,
pick one from Android's credential store. See [Importing configurations](importing.md#openvpn-ovpn)
for what a file must contain.

### IPsec / IKEv2

**Enter the settings** or **Import a .sswan file**. The form has:

| Field | Notes |
|---|---|
| Server address, Port | Host name or IP address; port 500 by default. |
| Server identity | Optional. Leave empty to use the server address. |
| Server CA | **Use system CAs** (includes CAs you or your MDM installed), or a **CA certificate file** (PEM). |
| Local identity | Optional, e.g. `device@example.com` for a pre-shared key. |
| Authentication | Pre-shared key, EAP-MSCHAPv2, EAP-MD5 (user name and password), EAP-TLS, certificate, or certificate + EAP. |
| Client certificate | For the certificate types: picked from Android's credential store. **Install the profile's certificate** opens Android's installer for a `.p12` that came with a `.sswan`. |
| MOBIKE | Keeps the connection when the device switches between Wi-Fi and mobile data. On by default. |
| IKE / ESP proposal | Optional cipher suites in strongSwan syntax, e.g. `aes256-sha256-modp2048` and `aes256gcm16`. Leave empty for strongSwan's defaults. |

### SSL VPN

| Field | Notes |
|---|---|
| Server type | Cisco AnyConnect / ocserv, Fortinet, Palo Alto GlobalProtect, Pulse / Ivanti Connect Secure, F5, Array. |
| Server | Host name, `host:port`, or a URL with a path (an AnyConnect group URL). |
| Group | AnyConnect group, GlobalProtect gateway or realm. Optional; picked automatically at sign-in. |
| User name / password | Can also be set later with **⋮ → Sign-in details**. |
| Server certificate pin | Optional. When set, only that exact certificate is trusted (`pin-sha256:…`, `sha256:…` or `sha1:…`); a wrong pin's error message shows the server's real one. |

Not supported yet: one-time passwords (OTP), a second password, SAML / single sign-on, and client
certificates. Those servers fail with a message saying which one is needed.

## The profile menu (⋮)

Each row on Home has a **⋮** menu. Options depend on the profile:

| Item | What it does |
|---|---|
| **Edit** | Opens the wizard filled in with the profile. Saving keeps its place in groups, its split-tunnel settings and whether it's enabled. Not available while a VPN is connected. |
| **Clone** | Makes "Name (copy)" with its own copy of the keys and passwords. |
| **Split tunneling** | Which apps and addresses use the VPN for this profile. See [Settings](settings.md#split-tunneling). |
| **Sign-in details** | User name and password for OpenVPN and SSL VPN. |
| **Certificate** | Pick the client certificate from Android's credential store. |
| **Disable / Enable** | A disabled profile is dimmed and never connects, including from groups, widgets and the tile. |
| **Delete** | Removes the profile and its keys from the device. |

Profiles set by your organization show **managed** and can't be edited, cloned, disabled or
deleted. Profiles from a provisioning file show **provisioned**.

Editing a WireGuard profile with several peers lets you rename it or import a new file, but
not use the manual form, which holds one peer.

### Several profiles at once

Tap **Select** next to *Profiles*, tick the profiles (or **Select all**), then use **Enable**,
**Disable** or **Delete** at the top. Back or **Cancel** leaves selection mode.

## The default connection

Tap a profile or group on Home to make it the **default**: it gets an amber outline. The round
button on Home, the Quick Settings tile, the widgets and Android's always-on VPN all connect to
the default. Your organization can set it (`default_connect_target`) or stop you changing it
(`allow_profile_switch`).

## Failover groups

With two profiles or more, tap **New group** on Home:

- **Profiles, tried in this order**: add profiles and order them with **Up** and **Down**.
- **How to tell a profile works**:
  - *The server answers*: the WireGuard handshake. Other protocols use their own connection
    state.
  - *A web address answers through the VPN*: the address must answer `204 No Content`.
  - *A name resolves through the VPN*: for example an intranet name.
- **Seconds per attempt**: the time each profile has to connect and pass the check (default 15).
- **When a connected profile stops working**: try the next profile, reconnect the same one first,
  or stop.
- **Return to a higher profile**: every 5 minutes, try the profiles above the current one again.
  Traffic pauses briefly while it does.

When every profile has failed, the group starts over after a pause that grows each time. Without
a network the app waits instead of failing over. Turn on the [kill switch](settings.md#kill-switch)
so nothing leaks between attempts.

A single profile behaves like a group of one: if its first connection fails it stops. Once it
has connected, it keeps retrying when it drops.
