# Known limitations

Where Pathfinder VPN can still let traffic out, or misbehave, as of 1.18.1. Most of it was measured
on a Samsung S23 (Android 17) with `tools/leaktest`, which reads the kernel's own per-app traffic
counters, so "no leak" below means no byte counted outside the VPN interface. Other phones and
Android versions may differ.

## Traffic and DNS outside the VPN

### 1. Each new VPN interface opens a gap of about 15 ms

Android can only change a VPN's addresses, routes or DNS servers by creating a new interface
(`VpnService.Builder.establish()`). While it replaces the old one, it removes the old routes,
sets DNS, then adds the new routes; in between, packets fall through to Wi-Fi or mobile data.
With **Block connections without VPN** on, apps are still blocked, but a DNS query can escape:
Android's resolver sends it from its own system process, which lockdown doesn't block.

- 1.18.0 replaces the interface once per switch or reconnect instead of twice (the running
  tunnel becomes the blocking one). Measured: no leak over 11 switches.
- Replacements the app can't avoid still open the gap: the first connect, an engine that rebuilds
  its interface by itself (for example IKEv2 re-authentication, NetBird and ZeroTier network
  changes), and turning ad blocking, the firewall or a DNS setting on or off
  (that restarts the session).
- Rare: 1–2 DNS packets per dozen switches in 1.17.2; none measured since. That is a sample, not
  proof.

### 2. With the kill switch and lockdown both off, reconnects leak for their whole duration

This is what those settings mean, but it lasts longer than it sounds. After a lost connection the
app releases the VPN interface and tries each member of the group in turn; traffic goes out
unprotected until one connects. Measured with a three-profile group on a Wi-Fi to mobile data
move: 28 s of every app's traffic and DNS on the open network.

Turn on **Settings → Kill switch** or Android's **Block connections without VPN** (both measured
leak-free on network changes and switches).

### 3. Under lockdown, DNS still works whenever no VPN interface exists

With **Block connections without VPN** on and no VPN interface, Android blocks apps' traffic but
its resolver still answers their lookups over Wi-Fi or mobile data (seen in the system log as
`isBlocked=false`). The names an app looks up are visible to the network's resolver. The app now
keeps an interface during reconnects under lockdown, so this remains only when there is none:

- after tapping **Disconnect** (the service stops),
- after a force stop or a crash, until the app starts again (Android never restarts a force-stopped
  always-on VPN; see [settings](settings.md#kill-switch)),
- before the first connection after boot, and while the app has nothing to connect to yet.

### 4. System traffic always bypasses the VPN

Android's own network checks (captive portal and validation probes) and other system traffic for
the networks themselves go outside the VPN even in lockdown. The tests saw them as
system uids 0, 1000, 1051 and 1073. Apps can't change this.

### 5. Some tunnels can't be held in place

A held tunnel needs the app's packet pipeline between the engine and the interface. Without it the
engine owned the interface and may have closed it, so the app falls back to a new blocking
interface (two replacements again, see 1). That is the case for:

- NetBird (it needs a real tun device, so the pipeline, firewall and ad blocking are off),
- any profile while **Settings → Connection → Packet size** is off and no firewall or ad
  blocking is on,
- a tunnel whose engine had just rebuilt its interface without DNS (IKEv2 re-authentication).

## Connection behavior

### 6. A connection could be reported up before it worked (fixed)

Seen once with 1.18.1: just after moving to mobile data, WireGuard (its server reachable only from
the home network) was reported **Connected** within a second, although nothing could get through,
until the health check failed 28 s later. The first check most likely ran before Android applied the
new tunnel's routes, so it went out over mobile data and passed. Since then the app waits until Android
reports the new routes (measured 0 to 60 ms) before the first check; in the same test WireGuard now
fails its first check and the group moves on. Mullvad uses the same wait (GrapheneOS issue 5273).

### 7. WebSocket relay

- On mobile data the relay's server name needs a public DNS record. With split-horizon DNS only
  at home, the relay keeps retrying until Wi-Fi returns.
- Right after Wi-Fi drops, mobile data's DNS may not answer yet. 1.18.1 asks again for up to 5 s
  before using the last address; before that, one move took 16 s instead of 2. The retry is
  unit-tested only: no failed lookup happened during the retest.
- Outages measured with a public server: about 2 s from Wi-Fi to mobile data, 3 s back. The
  IKEv2 session survived every move without reconnecting.

### 8. Stale details in Android's own screens

After an interface is replaced in place, `dumpsys` (and some system screens) can keep the old
session name, such as "Reconnecting (traffic blocked)".

## Android-level leaks the app can't fix

These are flaws in Android itself. Pathfinder VPN can't prevent them; they are listed so the risk
is known. Both were checked on the S23 (Android 17, patch 2026-10-05).

### 9. Private DNS (DNS-over-TLS) leaks to its provider under lockdown

With Android's **Private DNS** set to a provider hostname (**Settings → Network → Private DNS**),
the system resolver speaks DNS-over-TLS (port 853) to that fixed provider for every app's lookups.
Measured with Private DNS set to Cloudflare (`one.one.one.one`):

- **Healthy tunnel: no leak.** Every app lookup and the DoT itself went through the tunnel; only
  the app's own encrypted WireGuard packets and a small system connectivity check were on Wi-Fi.
- **Reconnect, kill switch and lockdown both off:** the resolver's DoT leaked to the underlying
  network like all other traffic — this is flaw 2, not specific to Private DNS.
- **Reconnect, under lockdown: the resolver still leaks.** Ordinary apps were blocked (no app
  traffic escaped), but the resolver (a system uid, which lockdown exempts) re-opened its DoT
  connection to the configured provider on Wi-Fi and mobile data while the tunnel was rebuilding:
  about 42 KB over one Wi-Fi↔mobile cycle. This is flaw 3 amplified: a persistent TLS connection
  to a fixed external resolver, larger and more revealing than the stray UDP/53 packets plain DNS
  leaks, and it tells that provider your real IP and the names you resolve.

No app can stop it: the resolver runs as a system uid outside the VPN's per-app rules. To avoid
it, set **Private DNS** to **Off** (the tunnel's own DNS is then used), or to the VPN resolver's
own DoT hostname if it has one.

### 10. QUIC connection-close VPN bypass (CVE-2026-45182)

A system-process code path ("close QUIC connection", the "Tiny UDP Cannon") lets an ordinary app
have `system_server` send a small UDP payload to an address of its choosing on the physical
network, outside the VPN, even with **Block connections without VPN** on — because system uids are
exempt from the VPN's routing rules. It reveals the device's real IP to a chosen server. Reported
on Android 16, [closed by Google as won't-fix](https://cyberinsider.com/grapheneos-fixes-android-vpn-leak-google-refused-to-patch/),
patched in GrapheneOS.

On the S23, `adb shell dumpsys connectivity | grep "Close QUIC"` reads `Close QUIC connection:
true`, so the code path is active and the device is exposed. (We confirmed the flag state only; we
did not run the proof-of-concept.) No app-side mitigation exists. A user can pin the flag off with
`adb shell device_config put tethering close_quic_connection -1` then reboot, or run GrapheneOS.

## What has not been tested

Untested on a real phone or server so far:

- no real SSL VPN server (sign-in forms, SAML, certificates) and no real ZeroTier network,
- Tailscale and NetBird not on the S23; Tailscale auth keys, Headscale, exit nodes,
- IKEv2 KeyChain certificate sign-in, a server that accepts ML-KEM,
- Android 11/12 route handling, armeabi-v7a phones (not built),
- browsers actually falling back when DNS-over-HTTPS is blocked.

## How to measure

`tools/leaktest/README.md` describes the kit: two scripts run on the phone (traffic counters
about 20 times a second, lookups and pings as the shell user) and helpers on the computer drive
the app and switch Wi-Fi off and on. Any shell byte outside the VPN interface is a leak.
