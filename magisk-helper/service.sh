#!/system/bin/sh
# Wait until Android boot completes, then launch freezerx-daemon with a lightweight watchdog.
# Automatically thaws leftover frozen cgroups on unexpected daemon death or app uninstall.

export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/system/xbin:/vendor/bin:${PATH}"

WAITED=0
while [ "$(getprop sys.boot_completed 2>/dev/null)" != "1" ] && [ "$WAITED" -lt 120 ]; do
  sleep 2
  WAITED=$((WAITED + 2))
done
sleep 3

DIR=/data/adb/freezerx
mkdir -p "$DIR"

thaw_persisted() {
  if [ -f "$DIR/frozen_paths.txt" ]; then
    while IFS= read -r cg; do
      [ -n "$cg" ] && [ -w "$cg/cgroup.freeze" ] && echo 0 > "$cg/cgroup.freeze" 2>/dev/null
    done < "$DIR/frozen_paths.txt"
    rm -f "$DIR/frozen_paths.txt"
  fi
}

is_app_installed() {
  [ -d /data/user/0/dev.freezerx.app ] || [ -d /data/data/dev.freezerx.app ]
}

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

start_daemon() {
  chmod 0755 "$DIR/freezerx-daemon" 2>/dev/null
  if command -v setsid >/dev/null 2>&1; then
    setsid "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
  elif command -v nohup >/dev/null 2>&1; then
    nohup "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
  else
    "$DIR/freezerx-daemon" </dev/null >"$DIR/daemon.log" 2>&1 &
  fi
}

if ! is_app_installed; then
  thaw_persisted
  exit 0
fi

# Re-apply Doze / background keep-alive exemptions on boot so strict Chinese OEMs don't kill the service
dumpsys deviceidle whitelist +dev.freezerx.app >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true

if [ -f "$DIR/freezerx-daemon" ] && ! is_daemon_running; then
  thaw_persisted
  start_daemon
fi

# Lightweight background watchdog: recover from unexpected SIGKILL/OOM and stop if app is uninstalled
(
  while true; do
    sleep 60
    if ! is_app_installed; then
      pkill -TERM -f freezerx-daemon 2>/dev/null || true
      sleep 1
      thaw_persisted
      exit 0
    fi
    if [ -f "$DIR/freezerx-daemon" ] && ! is_daemon_running; then
      thaw_persisted
      start_daemon
    fi
  done
) </dev/null >/dev/null 2>&1 &
