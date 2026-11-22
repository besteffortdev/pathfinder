# Leak test (S23, no root)

Proves whether traffic leaves the phone outside the VPN, from the kernel's own per-app counters.

- `sampler.sh` (on the phone) reads the raw eBPF stats maps (`dumpsys netstats`, `mStatsMapA/B`) about
  20 times a second: bytes per interface, uid and tag. Android drains these maps at every network
  change, and its history moves VPN traffic onto wlan0 for data-usage accounting, so only the raw
  maps prove anything. DNS sent for an app is tagged `0xffffff82` with that app's uid.
- `lookups.sh` (on the phone) looks up never-seen names (`tNNNN-1-2-3-4.nip.io`) and pings 1.1.1.1
  as the shell user (uid 2000), which the VPN covers like any app.
- `lib.sh` (on the PC): `start NAME`, `ev TEXT`, `sw PROFILE` (switch from Home), `finish`. It also
  captures `NetdEventListenerService` ("DNS Requested by <netId>, <uid>"): the network Android
  picked for every lookup of every app.
- `analyze.awk NAME.s`: bytes per (iface, uid, tag) and, per second, the shell's bytes off the tunnel.

Any uid 2000 byte on wlan0/rmnet is a leak; other uids: Pathfinder itself (engines), and system
uids below 10000 (validation probes, DHCP, the resolver) are expected.

Example: `. tools/leaktest/lib.sh; start A; sleep 20; ev "wifi off"; sh_ svc wifi disable; sleep 40;
sh_ svc wifi enable; sleep 40; finish; awk -f tools/leaktest/analyze.awk tools/leaktest/out/A.s`
(push `sampler.sh` and `lookups.sh` to /data/local/tmp and chmod 755 first).
