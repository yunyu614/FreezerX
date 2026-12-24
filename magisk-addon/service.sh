#!/system/bin/sh
# Runs late in boot. Writes a short description of the kernel environment, which helps when
# checking whether the kernel wake-up channel can work on this device.

DIR=/data/adb/freezerx
mkdir -p "$DIR"
{
  echo "kernel=$(uname -r)"
  echo "android=$(getprop ro.build.version.release) (API $(getprop ro.build.version.sdk))"
  echo "vendor_freezer_off=$([ -f "$DIR/vendor_freezer_off" ] && echo yes || echo no)"
  # The kernel channel needs a ReKernel-style generic-netlink family. Its presence is
  # easiest to see from the family list, when the kernel exposes it.
  if [ -r /proc/net/netlink ]; then
    echo "netlink_sockets=$(wc -l < /proc/net/netlink)"
  fi
  echo "selinux=$(getenforce 2>/dev/null)"
} > "$DIR/environment.txt" 2>/dev/null

# Optional: start the userspace eBPF binder wake-up daemon if installed.
if [ -x "$DIR/freezerd" ]; then
  mkdir -p /dev/socket/freezerd /dev/socket/freezerx
  chmod 0755 /dev/socket/freezerd /dev/socket/freezerx
  nohup "$DIR/freezerd" >"$DIR/freezerd.log" 2>&1 &
  sleep 1
  if [ -S /dev/socket/freezerd/notify ]; then
    chown root:system /dev/socket/freezerd/notify
    chmod 0660 /dev/socket/freezerd/notify
  fi
fi
