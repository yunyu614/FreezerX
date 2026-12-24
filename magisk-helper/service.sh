#!/system/bin/sh
# Wait until Android boot completes, then launch freezerx-daemon so freezing and power curve
# sampling run continuously even before the management app is opened.
while [ "$(getprop sys.boot_completed)" != "1" ]; do
  sleep 2
done
sleep 3

DIR=/data/adb/freezerx
mkdir -p "$DIR"
if [ -x "$DIR/freezerx-daemon" ] && ! pidof freezerx-daemon >/dev/null 2>&1; then
  nohup "$DIR/freezerx-daemon" >"$DIR/daemon.log" 2>&1 &
fi
