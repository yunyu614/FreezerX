#!/system/bin/sh
# FreezerX Helper v2.4.3
# Wait until Android boot completes, then supervise freezerx-daemon in blocking mode:
# - Zero polling overhead while daemon is alive (parent sleeps in wait())
# - Millisecond-level cgroup thaw immediately if daemon is killed by OOM/SIGKILL/crash
# - Exponential backoff restart & clean exit if app is uninstalled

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

restore_isolated_appops() {
  if [ -f "$DIR/isolated_appops.txt" ]; then
    while IFS= read -r pkg; do
      [ -n "$pkg" ] && cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
    done < "$DIR/isolated_appops.txt"
    rm -f "$DIR/isolated_appops.txt"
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

if ! is_app_installed; then
  thaw_persisted
  restore_isolated_appops
  exit 0
fi

# Re-apply Doze / background keep-alive exemptions on boot so strict OEMs don't kill the service
dumpsys deviceidle whitelist +dev.freezerx.app >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
cmd appops set dev.freezerx.app RUN_IN_BACKGROUND allow >/dev/null 2>&1 || true

# Blocking supervisor in a detached subshell so service.sh returns cleanly to Magisk/KSU/APatch
(
  BACKOFF=2
  while true; do
    if ! is_app_installed; then
      pkill -TERM -f freezerx-daemon 2>/dev/null || true
      sleep 1
      thaw_persisted
      restore_isolated_appops
      exit 0
    fi

    if [ ! -f "$DIR/freezerx-daemon" ]; then
      sleep 15
      continue
    fi

    # If an external instance (e.g. freshly deployed by the App) is already running, wait quietly
    if is_daemon_running; then
      sleep 10
      continue
    fi

    thaw_persisted
    chmod 0755 "$DIR/freezerx-daemon" 2>/dev/null
    START_TS=$(date +%s 2>/dev/null || echo 0)
    "$DIR/freezerx-daemon" </dev/null >>"$DIR/daemon.log" 2>&1
    END_TS=$(date +%s 2>/dev/null || echo 0)

    # Immediately thaw any leftover frozen cgroups the instant daemon exits/dies
    thaw_persisted

    if ! is_app_installed; then
      exit 0
    fi

    # Reset backoff if daemon stayed healthy for >= 30s; otherwise back off up to 30s
    ELAPSED=$((END_TS - START_TS))
    if [ "$ELAPSED" -ge 30 ]; then
      BACKOFF=2
    else
      BACKOFF=$((BACKOFF * 2))
      [ "$BACKOFF" -gt 30 ] && BACKOFF=30
    fi
    sleep "$BACKOFF"
  done
) </dev/null >/dev/null 2>&1 &
