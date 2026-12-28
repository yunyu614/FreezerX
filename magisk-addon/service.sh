#!/system/bin/sh
# Runs late in boot. Writes a short description of the kernel environment, which helps when
# checking whether the kernel wake-up channel can work on this device.

export PATH="/data/adb/ksu/bin:/data/adb/ap/bin:/data/adb/magisk:/sbin:/system/bin:/system/xbin:/vendor/bin:${PATH}"

DIR=/data/adb/freezerx
mkdir -p "$DIR"
{
  echo "kernel=$(uname -r 2>/dev/null)"
  echo "android=$(getprop ro.build.version.release 2>/dev/null) (API $(getprop ro.build.version.sdk 2>/dev/null))"
  echo "vendor_freezer_off=$([ -f "$DIR/vendor_freezer_off" ] && echo yes || echo no)"
  if [ -r /proc/net/netlink ]; then
    echo "netlink_sockets=$(wc -l < /proc/net/netlink)"
  fi
  echo "selinux=$(getenforce 2>/dev/null)"
} > "$DIR/environment.txt" 2>/dev/null

# Optional: start the userspace eBPF binder wake-up daemon if installed.
if [ -x "$DIR/freezerd" ]; then
  mkdir -p /dev/socket/freezerd /dev/socket/freezerx
  chmod 0755 /dev/socket/freezerd /dev/socket/freezerx
  if command -v setsid >/dev/null 2>&1; then
    setsid "$DIR/freezerd" </dev/null >"$DIR/freezerd.log" 2>&1 &
  elif command -v nohup >/dev/null 2>&1; then
    nohup "$DIR/freezerd" </dev/null >"$DIR/freezerd.log" 2>&1 &
  else
    "$DIR/freezerd" </dev/null >"$DIR/freezerd.log" 2>&1 &
  fi
  sleep 1
  if [ -S /dev/socket/freezerd/notify ]; then
    chown root:system /dev/socket/freezerd/notify 2>/dev/null
    chmod 0660 /dev/socket/freezerd/notify 2>/dev/null
  fi
fi
