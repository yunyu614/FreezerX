#!/system/bin/sh
DIR=/data/adb/freezerx
pkill -TERM -f freezerx-daemon 2>/dev/null || true
sleep 1
if [ -f "$DIR/frozen_paths.txt" ]; then
  while IFS= read -r cg; do
    [ -n "$cg" ] && [ -w "$cg/cgroup.freeze" ] && echo 0 > "$cg/cgroup.freeze" 2>/dev/null
  done < "$DIR/frozen_paths.txt"
fi
rm -rf "$DIR"
