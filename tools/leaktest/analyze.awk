# awk -f analyze.awk samples.txt : bytes per (iface, uid, tag) seen in the raw kernel maps.
# A key missing from a sample was drained (Android reads and clears the map at each poll):
# its last value restarts at 0. Output: totals, then per second the shell's bytes off the tunnel.
function flush(   k) {
  for (k in last) if (!(k in seen)) { last[k] = 0 }
  delete seen
}
$2 == "mark" { flush(); next }
{
  k = $2 SUBSEP $3 SUBSEP $5 SUBSEP $6 SUBSEP $7
  b = $8 + $10; p = $9 + $11
  d = b - last[k]; dp = p - lastp[k]
  if (d < 0) { d = b; dp = p }
  last[k] = b; lastp[k] = p; seen[k] = 1
  if (d > 0) {
    id = $4 " uid=" $6 " tag=" $5
    bytes[id] += d; pkts[id] += dp
    if ($6 == 2000 && $4 !~ /^tun/) {
      s = int($1 / 1000000000)
      leak[s] += d
      kind = ($5 == "0xffffff82") ? "dns" : "other"
      leakk[s] = leakk[s] " " kind ":" d
    }
  }
}
END {
  print "== bytes seen (iface uid tag: bytes packets)"
  for (id in bytes) printf "%s: %d %d\n", id, bytes[id], pkts[id] | "sort"
  close("sort")
  print "== shell bytes outside the tunnel, per second"
  n = 0
  for (s in leak) { printf "%s %d%s\n", s, leak[s], leakk[s] | "sort -n"; n++ }
  close("sort -n")
  if (n == 0) print "(none)"
}
