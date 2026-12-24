#!/system/bin/sh
# Runs in post-fs-data, before zygote and system_server start.
#
# Optional: switch off the device vendor's own background freezer so that it does not
# compete with FreezerX. Two freezers fighting over the same processes leaves both with a
# wrong picture of which app is frozen.
#
# This is OFF unless the user creates the marker file
#     /data/adb/freezerx/vendor_freezer_off
# Values are changed in memory only (resetprop -n): nothing persistent is written, and
# the original values return on the next boot without this add-on.
#
# TODO(handoff): every property below is taken from public device knowledge and must be
# confirmed on a real device before release. Unknown devices are left untouched. Add other
# vendors here as optional extensions; keep the core module free of vendor specifics.

MODDIR=${0%/*}
FLAG=/data/adb/freezerx/vendor_freezer_off

has_prop() { getprop "$1" 2>/dev/null | grep -q .; }

if [ ! -f "$FLAG" ]; then
  exit 0
fi

# --- Xiaomi / Redmi (MIUI, HyperOS): Hans and Millet background managers -----------------
if has_prop persist.vendor.enable.hans || has_prop ro.miui.ui.version.name; then
  resetprop -n persist.vendor.enable.hans false
  resetprop -n persist.sys.millet.handshake true
fi

# --- Other vendors: add a block per vendor, guarded by a property that only that vendor sets ---
# if has_prop ro.build.version.opporom; then
#   ...
# fi

exit 0
