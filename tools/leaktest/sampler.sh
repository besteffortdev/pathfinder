#!/system/bin/sh
# sampler.sh OUT SECONDS: raw kernel per-uid counters for physical interfaces (and tun for shell),
# about 20 samples a second, until SECONDS have passed or /data/local/tmp/stop exists.
out=$1; end=$(( $(date +%s) + $2 ))
while [ $(date +%s) -lt $end ] && [ ! -e /data/local/tmp/stop ]; do
  t=$(date +%s%N)
  dumpsys netstats | awk -v t=$t '
    /^  mStatsMapA:/ {m="A"; next} /^  mStatsMapB:/ {m="B"; next} /^  mIfaceStatsMap:/ {m=""; next}
    m != "" && ($2 ~ /^(wlan|rmnet)/ || ($2 ~ /^tun/ && $4 == 2000)) {print t, m, $0}'
  echo "$t mark"
done >> $out
dumpsys netstats | sed -n '/Recent poll events/,/Stats Providers/p' > $out.polls
