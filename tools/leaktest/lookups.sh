#!/system/bin/sh
# lookups.sh OUT SECONDS: three loops of lookups of never-seen names (no cache can answer) plus a
# ping by address, each logged with its outcome, as the shell user (covered by the VPN).
out=$1; end=$(( $(date +%s) + $2 ))
names() {
  while [ $(date +%s) -lt $end ] && [ ! -e /data/local/tmp/stop ]; do
    n=t$RANDOM$RANDOM$1
    r=$(ping -c1 -W1 $n-1-2-3-4.nip.io 2>&1 | head -1 | cut -c1-70)
    echo "$(date +%s%N) dns $n $r"
  done
}
direct() {
  while [ $(date +%s) -lt $end ] && [ ! -e /data/local/tmp/stop ]; do
    r=$(ping -c1 -W1 1.1.1.1 2>&1 | grep -c "bytes from")
    echo "$(date +%s%N) ip 1.1.1.1 $r"
    sleep 0.3
  done
}
names a >> $out & names b >> $out & names c >> $out & direct >> $out & wait
