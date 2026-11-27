# Known limitations

Where Pathfinder VPN can still let traffic out or misbehave, and what Android doesn't let it
control. Leaks were measured on a phone from the kernel's own per-app traffic counters, so "no
leak" below means no byte counted outside the VPN interface. Other phones and Android versions
may differ.

## Traffic and DNS outside the VPN

### 1. Each new VPN interface opens a gap of about 15 ms

Android can only change a VPN's addresses, routes or DNS servers by creating a new interface
(`VpnService.Builder.establish()`). While it replaces the old one, it removes the old routes,
sets DNS, then adds the new routes; in between, packets fall through to Wi-Fi or mobile data.
With **Block connections without VPN** on, apps are still blocked, but a DNS query can escape:
Android's resolver sends it from its own system process, which lockdown doesn't block.

- The app replaces the interface once per switch or reconnect (the running tunnel becomes the
  blocking one). Measured: no leak over 11 switches.
- Replacements the app can't avoid still open the gap: the first connect, an engine that rebuilds
  its interface by itself (for example IKEv2 re-authentication, NetBird and ZeroTier network
  changes), and turning ad blocking, the firewall or a DNS setting on or off (that restarts the
  session).

### 2. With the kill switch and lockdown both off, reconnects leak for their whole duration

This is what those settings mean, but it lasts longer than it sounds. After a lost connection the
app releases the VPN interface and tries each member of the group in turn; traffic goes out
unprotected until one connects. Measured with a three-profile group on a Wi-Fi to mobile data
move: 28 s of every app's traffic and DNS on the open network.

Turn on **Settings → Kill switch** or Android's **Block connections without VPN** (both measured
leak-free on network changes and switches).

### 3. Under lockdown, DNS still works whenever no VPN interface exists

With **Block connections without VPN** on and no VPN interface, Android blocks apps' traffic but
its resolver still answers their lookups over Wi-Fi or mobile data. The names an app looks up are
visible to the network's resolver. The app keeps an interface during reconnects under lockdown,
so this remains only when there is none:

- after tapping **Disconnect** (the service stops),
- after a force stop or a crash, until the app starts again (Android never restarts a force-stopped
  always-on VPN; see [settings](settings.md#kill-switch)),
- before the first connection after boot, and while the app has nothing to connect to yet.

### 4. Some tunnels can't be held in place

A held tunnel needs the app's packet pipeline between the engine and the interface. Without it the
engine owned the interface and may have closed it, so the app falls back to a new blocking
interface (two replacements again, see 1). That is the case for:

- NetBird (it needs a real tun device, so the pipeline, firewall and ad blocking are off),
- any profile while **Settings → Connection → Packet size** is off and no firewall or ad
  blocking is on,
- a tunnel whose engine had just rebuilt its interface without DNS (IKEv2 re-authentication).

## Connection behavior

### 5. WebSocket relay

- On mobile data the relay's server name needs a public DNS record. With split-horizon DNS only
  at home, the relay keeps retrying until Wi-Fi returns.
- Right after Wi-Fi drops, mobile data's DNS may not answer yet; the app asks again for up to 5 s
  before using the last address.
- Outages measured: about 2 s from Wi-Fi to mobile data, 3 s back. The IKEv2 session survived
  every move without reconnecting.

### 6. Stale details in Android's own screens

After an interface is replaced in place, `dumpsys` (and some system screens) can keep the old
session name, such as "Reconnecting (traffic blocked)".

## Android limits the app can't fix

### 7. System traffic always bypasses the VPN

Android's own network checks (captive portal and validation probes) and other system traffic for
the networks themselves go outside the VPN even in lockdown.

### 8. Private DNS (DNS-over-TLS) leaks to its provider under lockdown

With Android's **Private DNS** set to a provider hostname (**Settings → Network → Private DNS**),
the system resolver speaks DNS-over-TLS (port 853) to that fixed provider for every app's lookups.

- **Healthy tunnel: no leak.** Every app lookup and the DNS-over-TLS itself go through the tunnel.
- **Reconnect, kill switch and lockdown both off:** the resolver's DNS-over-TLS leaks like all
  other traffic (limit 2).
- **Reconnect, under lockdown: the resolver still leaks.** Apps stay blocked, but the resolver (a
  system process, which lockdown exempts) reopens its connection to the provider on Wi-Fi or
  mobile data while the tunnel is rebuilt: about 42 KB measured over one Wi-Fi↔mobile cycle. It
  tells that provider your real IP and the names you resolve.

To avoid it, set **Private DNS** to **Off** (the tunnel's own DNS is then used), or to the VPN
resolver's own DNS-over-TLS hostname if it has one.

### 9. QUIC connection close can send a packet outside the VPN

On Android 16 and later, an ordinary app can have the system send a small UDP packet to an address
of its choice on the physical network, outside the VPN, even with **Block connections without
VPN** on. It reveals the device's real IP to that server.

## What has not been tested

Untested on a real phone or server so far:

- no real SSL VPN server (sign-in forms, SAML, certificates) and no real ZeroTier network,
- Tailscale and NetBird on a phone; Tailscale auth keys, Headscale, exit nodes,
- IKEv2 KeyChain certificate sign-in, a server that accepts ML-KEM,
- Android 11/12 route handling, armeabi-v7a phones (not built),
- browsers actually falling back when DNS-over-HTTPS is blocked.
