#!/system/bin/sh
DIR=/data/adb/freezerx
pkill -TERM -f freezerx-daemon 2>/dev/null || true
sleep 1
if [ -f "$DIR/frozen_paths.txt" ]; then
  while IFS= read -r cg; do
    [ -n "$cg" ] && [ -w "$cg/cgroup.freeze" ] && echo 0 > "$cg/cgroup.freeze" 2>/dev/null
  done < "$DIR/frozen_paths.txt"
fi
if [ -f "$DIR/isolated_appops.txt" ]; then
  while IFS= read -r pkg; do
    [ -n "$pkg" ] && cmd appops set "$pkg" RUN_ANY_IN_BACKGROUND allow >/dev/null 2>&1 || true
  done < "$DIR/isolated_appops.txt"
fi
rm -rf "$DIR"
