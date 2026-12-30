#!/system/bin/sh
# Wait until Android boot completes, then launch freezerx-daemon so freezing and power curve
# sampling run continuously even before the management app is opened.
# Compatible with Magisk (Official/Alpha/Kitsune), KernelSU (Official/Next/SukiSU/Zayu/MKSU/RKSU), and APatch.

export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/system/xbin:/vendor/bin:${PATH}"

WAITED=0
while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "$WAITED" -lt 120 ]; do
  sleep 2
  WAITED=$((WAITED + 2))
done
sleep 3

DIR=/data/adb/freezerx
mkdir -p "$DIR"

is_daemon_running() {
  if command -v pidof >/dev/null 2>&1; then
    pidof freezerx-daemon >/dev/null 2>&1 && return 0
  fi
  for p in /proc/[0-9]*/comm; do
    [ -r "$p" ] || continue
    if [ "$(cat "$p" 2>/dev/null)" = "freezerx-daemon" ]; then
      return 0
    fi
  done
  return 1
}

# Re-apply Doze / background keep-alive exemptions on boot so strict Chinese OEMs don't kill the service
dumpsys deviceidle whitelist +dev.freezerx.app >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true

if [ -f "$DIR/freezerx-daemon" ]; then
  chmod 0755 "$DIR/freezerx-daemon" 2>/dev/null
  if ! is_daemon_running; then
    if command -v setsid >/dev/null 2>&1; then
      setsid "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
    elif command -v nohup >/dev/null 2>&1; then
      nohup "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
    else
      "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
    fi
  fi
fi
