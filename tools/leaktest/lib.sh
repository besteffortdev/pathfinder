# Source me. Leak-test helpers for a phone over adb.
A="$LOCALAPPDATA/Android/Sdk/platform-tools/adb.exe"; export MSYS_NO_PATHCONV=1
T="${LEAKTEST_OUT:-$(dirname "${BASH_SOURCE[0]}")/out}"; mkdir -p "$T"
sh_() { "$A" shell "$@" | tr -d '\r'; }
now() { sh_ date +%s; }
ev() { echo "$(now) $*" >> "$T/$RUN.events"; echo "[$(date +%T)] $*"; }
ui() { sh_ uiautomator dump /sdcard/ui.xml >/dev/null; sh_ cat /sdcard/ui.xml | tr '>' '\n' | grep -o 'text="[^"]\+"[^/]*bounds="[^"]*"' | sed 's/" .*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]"/" \1 \2 \3 \4/'; }
# tap TEXT [N]: the Nth (default last) element whose text is exactly TEXT
tap() { local l; l=$(ui | grep "^text=\"$1\" " | tail -n ${2:-1} | head -1); [ -z "$l" ] && { echo "no '$1' on screen"; return 1; }; set -- $(echo "$l" | awk '{print $(NF-3), $(NF-2), $(NF-1), $NF}'); sh_ input tap $(( ($1+$3)/2 )) $(( ($2+$4)/2 )); }
start() {
  RUN=$1; : > "$T/$RUN.events"
  sh_ "rm -f /data/local/tmp/stop /data/local/tmp/$RUN.*; cd /data/local/tmp; setsid nohup ./sampler.sh $RUN.s 900 >/dev/null 2>&1 & setsid nohup ./lookups.sh $RUN.l 900 >/dev/null 2>&1 &"
  sh_ logcat -c; sh_ "setsid nohup logcat -v epoch -s NetdEventListenerService:D ConnectionLog:I BlockingTun:I > /data/local/tmp/$RUN.dns 2>/dev/null &"; ev start
}
finish() {
  ev stop; sh_ touch /data/local/tmp/stop; sh_ "pkill -f \"logcat -v epoch -s Netd\""; sleep 3
  for f in s s.polls l dns; do "$A" pull /data/local/tmp/$RUN.$f "$T/$RUN.$f" >/dev/null; done
  sh_ logcat -d -v epoch -s ConnectionLog:* WebSocket:I charon:E > "$T/$RUN.log"
}
home() { local i; for i in 1 2 3 4; do ui > "$T/ui.txt"; grep -q "^text=\"Import\"" "$T/ui.txt" && grep -q "^text=\"Settings\"" "$T/ui.txt" && return 0; [ $i -gt 1 ] && ! grep -q "^text=" "$T/ui.txt" && { sh_ monkey -p com.pathfinder.vpn -c android.intent.category.LAUNCHER 1 >/dev/null 2>&1; sleep 3; continue; }; sh_ input keyevent KEYCODE_BACK; sleep 1; done; return 1; }
top() { sh_ input swipe 540 700 540 2000 200; sh_ input swipe 540 700 540 2000 200; sleep 1; }
# sw NAME: make NAME the target and connect (Connect on the row while a tunnel runs, else the big button)
sw() {
  home || { echo "not on Home"; return 1; }
  top; tap "$1" >/dev/null || { sh_ input swipe 540 1900 540 900 300; sleep 1; tap "$1" >/dev/null; } || { echo "no row $1"; return 1; }
  sleep 1
  if ui | grep -q '^text="Connect" '; then tap Connect; else top; tap "Tap to connect" >/dev/null || echo "no connect button"; fi
  ev "switch to $1"
}
state() { top; ui | sed -n 2p; }
